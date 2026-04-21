package com.demo.nanwang;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/service-cable-positioning")
public class ServiceCablePositioningController {

    private static final String PROJECT_DATA_PATH = "static/service-cable-positioning/project-data.js";

    private final ObjectMapper objectMapper;
    private final Object lock = new Object();
    private final Map<String, Object> projectData;
    private final DataFormatter dataFormatter = new DataFormatter();
    private final EpcMappingRepository epcMappingRepository;
    private final CableTagPositionRepository cableTagPositionRepository;
    private final NativeLogicBridge nativeLogicBridge;

    public ServiceCablePositioningController(ObjectMapper objectMapper,
                                            EpcMappingRepository epcMappingRepository,
                                            CableTagPositionRepository cableTagPositionRepository,
                                            NativeLogicBridge nativeLogicBridge) {
        this.objectMapper = objectMapper;
        this.epcMappingRepository = epcMappingRepository;
        this.cableTagPositionRepository = cableTagPositionRepository;
        this.nativeLogicBridge = nativeLogicBridge;
        this.projectData = loadInitialProjectData();
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("service", "service-cable-positioning");
        result.put("runtime", "java8");
        return result;
    }

    @GetMapping("/api/epc-mappings")
    public ResponseEntity<?> epcMappings() {
        synchronized (lock) {
            try {
                return ResponseEntity.ok(epcMappingRepository.fetchGroupedMappings());
            } catch (IllegalStateException ex) {
                return errorResponse(500, ex.getMessage());
            }
        }
    }

    @PostMapping("/api/epc-mappings/upload")
    public ResponseEntity<?> uploadEpcMappings(@RequestParam("file") MultipartFile file) {
        synchronized (lock) {
            if (file == null || file.isEmpty()) {
                return errorResponse(400, "excel file is required");
            }
            String fileName = trim(file.getOriginalFilename());
            if (!fileName.toLowerCase().endsWith(".xlsx")) {
                return errorResponse(400, "only .xlsx files are supported");
            }
            try {
                EpcWorkbookData workbookData = parseEpcWorkbook(file.getInputStream(), fileName);
                epcMappingRepository.replaceAllMappings(workbookData.sourceName, workbookData.mappings);
                return ResponseEntity.ok(epcMappingRepository.fetchGroupedMappings());
            } catch (IllegalStateException ex) {
                return errorResponse(500, ex.getMessage());
            } catch (IOException ex) {
                return errorResponse(400, "failed to read excel file");
            }
        }
    }

    @PostMapping("/api/tag-positions/upload")
    public ResponseEntity<?> uploadTagPositions(@RequestParam("file") MultipartFile file) {
        synchronized (lock) {
            if (file == null || file.isEmpty()) {
                return errorResponse(400, "excel file is required");
            }
            String fileName = trim(file.getOriginalFilename());
            if (!fileName.toLowerCase().endsWith(".xlsx")) {
                return errorResponse(400, "only .xlsx files are supported");
            }
            try {
                TagWorkbookData workbookData = parseTagWorkbookForUpload(file.getInputStream(), fileName);
                mergeTagRows(workbookData.sourceName, workbookData.rows);
                return ResponseEntity.ok(buildDbBootstrap());
            } catch (IllegalStateException ex) {
                return errorResponse(500, ex.getMessage());
            } catch (IOException ex) {
                return errorResponse(400, "failed to read excel file");
            } catch (Exception ex) {
                return errorResponse(500, ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        }
    }

    @GetMapping("/api/bootstrap")
    public Map<String, Object> bootstrap() {
        synchronized (lock) {
            return buildDbBootstrap();
        }
    }

    @GetMapping("/api/cables")
    public Map<String, Object> cables() {
        synchronized (lock) {
            return buildDbCableList();
        }
    }

    @GetMapping("/api/segment/{segmentId}")
    public ResponseEntity<?> segment(@PathVariable("segmentId") Integer segmentId) {
        synchronized (lock) {
            Map<String, Object> payload = buildDbSegmentPayload(segmentId);
            if (payload == null) {
                return errorResponse(404, "segment not found");
            }
            return ResponseEntity.ok(payload);
        }
    }

    @PostMapping("/api/segment/update_name")
    public ResponseEntity<?> updateSegmentName(@RequestBody Map<String, Object> payload) {
        synchronized (lock) {
            Integer segmentId = toNullableInt(payload.get("segment_id"));
            String name = trim(payload.get("name"));
            if (segmentId == null || name.isEmpty()) {
                return errorResponse(400, "segment_id and name required");
            }

            Map<String, Object> current = buildDbSegmentPayload(segmentId);
            if (current == null) {
                return errorResponse(404, "segment not found");
            }
            Map<String, Object> segment = asMap(current.get("segment"));
            Map<String, Object> cable = asMap(segment.get("cable"));
            String oldName = firstString(cable, "name");
            cableTagPositionRepository.renameCable(oldName, name);
            epcMappingRepository.renameCable(oldName, name);
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("ok", Boolean.TRUE);
            result.put("segment_id", segmentId);
            return ResponseEntity.ok(result);
        }
    }

    @PostMapping("/api/tag_location/update")
    public ResponseEntity<?> updateTagLocation(@RequestBody Map<String, Object> payload) {
        synchronized (lock) {
            Integer locationId = toNullableInt(payload.get("location_id"));
            String epc = trim(payload.get("epc"));
            String timeRead = trim(payload.get("time_read"));
            Double lat = toNullableDouble(payload.get("lat"));
            Double lng = toNullableDouble(payload.get("lng"));
            if (locationId == null || epc.isEmpty() || lat == null || lng == null) {
                return errorResponse(400, "location_id, epc, lat, lng are required");
            }

            Map<String, Object> tagRow = cableTagPositionRepository.findById(locationId.longValue());
            if (tagRow == null) {
                return errorResponse(404, "location not found");
            }
            String cableName = firstString(tagRow, "cable_name");
            Integer tagSeq = resolveTagSequence(cableName, epc, toNullableInt(tagRow.get("tag_seq")));
            cableTagPositionRepository.updateTag(
                locationId.longValue(),
                epc,
                timeRead,
                lat.doubleValue(),
                lng.doubleValue(),
                tagSeq
            );
            Map<String, Object> result = new LinkedHashMap<String, Object>();
            result.put("ok", Boolean.TRUE);
            result.put("location_id", locationId);
            return ResponseEntity.ok(result);
        }
    }

    @PostMapping("/api/segment/split")
    public ResponseEntity<?> splitSegment(@RequestBody Map<String, Object> payload) {
        synchronized (lock) {
            return errorResponse(400, "split is not supported when using upload database data");
        }
    }

    private Map<String, Object> buildSegmentPayload(Map<String, Object> cable, Map<String, Object> segment) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        Map<String, Object> segmentBody = new LinkedHashMap<String, Object>();
        segmentBody.put("id", segment.get("id"));
        segmentBody.put("name", segment.get("name"));
        segmentBody.put("status", segment.get("status"));
        segmentBody.put("order_index", Integer.valueOf(toInt(firstPresent(segment, "orderIndex", "order_index"))));
        segmentBody.put("length_m", Double.valueOf(segmentLength(segment)));

        Map<String, Object> cableBody = new LinkedHashMap<String, Object>();
        cableBody.put("id", cable.get("id"));
        cableBody.put("name", cable.get("name"));
        cableBody.put("code", cable.get("code"));
        cableBody.put("region", cable.get("region"));
        segmentBody.put("cable", cableBody);

        result.put("segment", segmentBody);
        result.put("points", buildSegmentPoints(segment));
        result.put("tags", buildSegmentTags(segment));
        return result;
    }

    private List<Map<String, Object>> buildBootstrapCables() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> cable : readCables()) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", cable.get("id"));
            item.put("name", cable.get("name"));
            item.put("code", cable.get("code"));
            item.put("status", cable.get("status"));
            item.put("region", cable.get("region"));
            item.put("type", cable.get("type"));
            item.put("geometry", buildCableGeometry(cable));
            item.put("segments", buildBootstrapSegments(cable));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> buildBootstrapTags() {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> cable : readCables()) {
            Integer cableId = Integer.valueOf(toInt(cable.get("id")));
            for (Map<String, Object> segment : readSegments(cable)) {
                Integer segmentId = Integer.valueOf(toInt(segment.get("id")));
                for (Map<String, Object> tag : readTags(segment)) {
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("locationId", Integer.valueOf(toInt(firstPresent(tag, "id", "location_id"))));
                    item.put("tagId", Integer.valueOf(toInt(firstPresent(tag, "tagId", "tag_id"))));
                    item.put("name", firstString(tag, "epc", "name"));
                    item.put("cableId", cableId);
                    item.put("segmentId", segmentId);
                    item.put("lat", Double.valueOf(toDouble(tag.get("lat"))));
                    item.put("lng", Double.valueOf(toDouble(tag.get("lng"))));
                    item.put("info", firstString(tag, "time", "time_read"));
                    result.add(item);
                }
            }
        }
        return result;
    }

    private List<List<Map<String, Object>>> buildCableGeometry(Map<String, Object> cable) {
        List<List<Map<String, Object>>> geometry = new ArrayList<List<Map<String, Object>>>();
        for (Map<String, Object> segment : sortedSegments(cable)) {
            List<Map<String, Object>> polyline = buildSegmentPolyline(segment);
            if (polyline.size() >= 2) {
                geometry.add(polyline);
            }
        }
        return geometry;
    }

    private List<Map<String, Object>> buildCableSegments(Map<String, Object> cable) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> segment : sortedSegments(cable)) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", segment.get("id"));
            item.put("name", segment.get("name"));
            item.put("status", segment.get("status"));
            item.put("order_index", Integer.valueOf(toInt(firstPresent(segment, "orderIndex", "order_index"))));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> buildBootstrapSegments(Map<String, Object> cable) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> segment : sortedSegments(cable)) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("id", segment.get("id"));
            item.put("name", segment.get("name"));
            item.put("status", segment.get("status"));
            item.put("order_index", Integer.valueOf(toInt(firstPresent(segment, "orderIndex", "order_index"))));
            item.put("geometry", buildSegmentPolyline(segment));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> buildSegmentPoints(Map<String, Object> segment) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        List<Map<String, Object>> points = readPoints(segment);
        for (int index = 0; index < points.size(); index++) {
            Map<String, Object> point = points.get(index);
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("seq", Integer.valueOf(index + 1));
            item.put("lat", Double.valueOf(toDouble(point.get("lat"))));
            item.put("lng", Double.valueOf(toDouble(point.get("lng"))));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> buildSegmentPolyline(Map<String, Object> segment) {
        List<Map<String, Object>> points = readPoints(segment);
        List<Map<String, Object>> tags = sortedTags(segment);
        List<Map<String, Object>> nativeResult = nativeLogicBridge.buildSegmentPolyline(points, tags);
        if (nativeResult != null) {
            return nativeResult;
        }
        return buildSegmentPolylineJava(points, tags);
    }

    private List<Map<String, Object>> buildSegmentPolylineJava(List<Map<String, Object>> points, List<Map<String, Object>> tags) {
        if (!points.isEmpty() && !tags.isEmpty()) {
            List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
            Map<String, Object> startPoint = points.get(0);
            result.add(latLngPoint(
                toDouble(startPoint.get("lat")),
                toDouble(startPoint.get("lng"))
            ));
            for (Map<String, Object> tag : tags) {
                result.add(latLngPoint(
                    toDouble(tag.get("lat")),
                    toDouble(tag.get("lng"))
                ));
            }
            Map<String, Object> endPoint = points.get(points.size() - 1);
            result.add(latLngPoint(
                toDouble(endPoint.get("lat")),
                toDouble(endPoint.get("lng"))
            ));
            return dedupePolyline(result);
        }

        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> point : points) {
            result.add(latLngPoint(
                toDouble(point.get("lat")),
                toDouble(point.get("lng"))
            ));
        }
        return dedupePolyline(result);
    }

    private void normalizeSegmentOrders(List<Map<String, Object>> segments) {
        for (int index = 0; index < segments.size(); index++) {
            Map<String, Object> segment = segments.get(index);
            segment.put("orderIndex", Integer.valueOf(index));
            segment.put("order_index", Integer.valueOf(index));
        }
    }

    private List<Map<String, Object>> buildSegmentTags(Map<String, Object> segment) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> tag : sortedTags(segment)) {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("location_id", Integer.valueOf(toInt(firstPresent(tag, "id", "location_id"))));
            item.put("tag_id", Integer.valueOf(toInt(firstPresent(tag, "tagId", "tag_id"))));
            item.put("epc", firstString(tag, "epc", "name"));
            item.put("lat", Double.valueOf(toDouble(tag.get("lat"))));
            item.put("lng", Double.valueOf(toDouble(tag.get("lng"))));
            item.put("time_read", firstString(tag, "time", "time_read"));
            item.put("position_ratio", Double.valueOf(toDouble(firstPresent(tag, "positionRatio", "position_ratio"))));
            result.add(item);
        }
        return result;
    }

    private List<Map<String, Object>> sortedTags(Map<String, Object> segment) {
        List<Map<String, Object>> tags = new ArrayList<Map<String, Object>>(readTags(segment));
        Collections.sort(tags, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                Double ratioA = toNullableDouble(firstPresent(a, "positionRatio", "position_ratio"));
                Double ratioB = toNullableDouble(firstPresent(b, "positionRatio", "position_ratio"));
                double valueA = ratioA == null ? Double.POSITIVE_INFINITY : ratioA.doubleValue();
                double valueB = ratioB == null ? Double.POSITIVE_INFINITY : ratioB.doubleValue();
                int ratioCompare = Double.compare(valueA, valueB);
                if (ratioCompare != 0) {
                    return ratioCompare;
                }
                return toInt(firstPresent(a, "id", "location_id"))
                    - toInt(firstPresent(b, "id", "location_id"));
            }
        });
        return tags;
    }

    private Object buildMapBounds() {
        Map<String, Object> map = asMap(projectData.get("map"));
        Map<String, Object> bounds = asMap(map.get("bounds"));
        if (bounds.isEmpty()) {
            return null;
        }

        List<List<Double>> result = new ArrayList<List<Double>>();
        List<Double> southWest = new ArrayList<Double>();
        southWest.add(Double.valueOf(toDouble(bounds.get("minLat"))));
        southWest.add(Double.valueOf(toDouble(bounds.get("minLng"))));
        result.add(southWest);

        List<Double> northEast = new ArrayList<Double>();
        northEast.add(Double.valueOf(toDouble(bounds.get("maxLat"))));
        northEast.add(Double.valueOf(toDouble(bounds.get("maxLng"))));
        result.add(northEast);
        return result;
    }

    private String readMapImage() {
        Map<String, Object> map = asMap(projectData.get("map"));
        Object image = map.get("image");
        return image == null ? "" : String.valueOf(image);
    }

    private boolean hasMapBounds() {
        Map<String, Object> map = asMap(projectData.get("map"));
        return !asMap(map.get("bounds")).isEmpty();
    }

    private List<Map<String, Object>> readCables() {
        return asListOfMap(projectData.get("cables"));
    }

    private List<Map<String, Object>> readSegments(Map<String, Object> cable) {
        Object value = cable.get("segments");
        if (!(value instanceof List)) {
            List<Map<String, Object>> segments = new ArrayList<Map<String, Object>>();
            cable.put("segments", segments);
            return segments;
        }
        return asListOfMap(value);
    }

    private List<Map<String, Object>> sortedSegments(Map<String, Object> cable) {
        List<Map<String, Object>> segments = new ArrayList<Map<String, Object>>(readSegments(cable));
        Collections.sort(segments, new Comparator<Map<String, Object>>() {
            @Override
            public int compare(Map<String, Object> a, Map<String, Object> b) {
                return toInt(firstPresent(a, "orderIndex", "order_index"))
                    - toInt(firstPresent(b, "orderIndex", "order_index"));
            }
        });
        return segments;
    }

    private List<Map<String, Object>> readPoints(Map<String, Object> segment) {
        Object value = segment.get("points");
        if (!(value instanceof List)) {
            List<Map<String, Object>> points = new ArrayList<Map<String, Object>>();
            segment.put("points", points);
            return points;
        }
        return asListOfMap(value);
    }

    private List<Map<String, Object>> readTags(Map<String, Object> segment) {
        Object value = segment.get("tags");
        if (!(value instanceof List)) {
            List<Map<String, Object>> tags = new ArrayList<Map<String, Object>>();
            segment.put("tags", tags);
            return tags;
        }
        return asListOfMap(value);
    }

    private SegmentRef findSegment(Integer segmentId) {
        for (Map<String, Object> cable : readCables()) {
            for (Map<String, Object> segment : readSegments(cable)) {
                if (toInt(segment.get("id")) == segmentId.intValue()) {
                    return new SegmentRef(cable, segment);
                }
            }
        }
        return null;
    }

    private TagRef findTag(Integer locationId) {
        for (Map<String, Object> cable : readCables()) {
            for (Map<String, Object> segment : readSegments(cable)) {
                for (Map<String, Object> tag : readTags(segment)) {
                    if (toInt(firstPresent(tag, "id", "location_id")) == locationId.intValue()) {
                        return new TagRef(segment, tag);
                    }
                }
            }
        }
        return null;
    }

    private int nextSegmentId() {
        int maxId = 0;
        for (Map<String, Object> cable : readCables()) {
            for (Map<String, Object> segment : readSegments(cable)) {
                maxId = Math.max(maxId, toInt(segment.get("id")));
            }
        }
        return maxId + 1;
    }

    private int nextLocationId() {
        int maxId = 0;
        for (Map<String, Object> cable : readCables()) {
            for (Map<String, Object> segment : readSegments(cable)) {
                for (Map<String, Object> tag : readTags(segment)) {
                    maxId = Math.max(maxId, toInt(firstPresent(tag, "id", "location_id")));
                }
            }
        }
        return maxId + 1;
    }

    private double segmentLength(Map<String, Object> segment) {
        double length = toDouble(firstPresent(segment, "lengthM", "length_m"));
        if (length > 0.0d) {
            return length;
        }
        double computed = computePolylineLength(readPoints(segment));
        segment.put("lengthM", Double.valueOf(computed));
        segment.put("length_m", Double.valueOf(computed));
        return computed;
    }

    private Map<String, Object> createSplitSegment(SegmentRef ref, int id, int orderIndex, double length,
                                                   List<Map<String, Object>> points, String suffix) {
        Map<String, Object> segment = new LinkedHashMap<String, Object>();
        segment.put("id", Integer.valueOf(id));
        segment.put("cableId", ref.cable.get("id"));
        segment.put("name", String.valueOf(ref.segment.get("name")) + suffix);
        segment.put("status", firstString(ref.segment, "status"));
        segment.put("orderIndex", Integer.valueOf(orderIndex));
        segment.put("order_index", Integer.valueOf(orderIndex));
        segment.put("lengthM", Double.valueOf(length));
        segment.put("length_m", Double.valueOf(length));
        segment.put("points", points);
        segment.put("tags", new ArrayList<Map<String, Object>>());
        return segment;
    }

    private Map<String, Object> copyTag(Map<String, Object> tag, int newLocationId, double newRatio) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        int tagId = toInt(firstPresent(tag, "tagId", "tag_id"));
        result.put("id", Integer.valueOf(newLocationId));
        result.put("location_id", Integer.valueOf(newLocationId));
        result.put("tagId", Integer.valueOf(tagId));
        result.put("tag_id", Integer.valueOf(tagId));
        result.put("epc", firstString(tag, "epc", "name"));
        result.put("time", firstString(tag, "time", "time_read"));
        result.put("time_read", firstString(tag, "time", "time_read"));
        result.put("lat", Double.valueOf(toDouble(tag.get("lat"))));
        result.put("lng", Double.valueOf(toDouble(tag.get("lng"))));
        result.put("positionRatio", Double.valueOf(newRatio));
        result.put("position_ratio", Double.valueOf(newRatio));
        return result;
    }

    private boolean isValidSplitSegment(Map<String, Object> segment) {
        return !readTags(segment).isEmpty() && buildSegmentPolyline(segment).size() >= 2;
    }

    private List<Map<String, Object>> buildLeftPoints(List<Map<String, Object>> points, Projection projection) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (int i = 0; i <= projection.segmentIndex; i++) {
            result.add(copyPoint(points.get(i)));
        }
        result.add(newPoint(projection.projectedLat, projection.projectedLng));
        normalizePointSeq(result);
        return result;
    }

    private List<Map<String, Object>> buildRightPoints(List<Map<String, Object>> points, Projection projection) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        result.add(newPoint(projection.projectedLat, projection.projectedLng));
        for (int i = projection.segmentIndex + 1; i < points.size(); i++) {
            result.add(copyPoint(points.get(i)));
        }
        normalizePointSeq(result);
        return result;
    }

    private void normalizePointSeq(List<Map<String, Object>> points) {
        for (int i = 0; i < points.size(); i++) {
            points.get(i).put("seq", Integer.valueOf(i + 1));
        }
    }

    private Map<String, Object> copyPoint(Map<String, Object> point) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("seq", Integer.valueOf(toInt(firstPresent(point, "seq"))));
        result.put("lat", Double.valueOf(toDouble(point.get("lat"))));
        result.put("lng", Double.valueOf(toDouble(point.get("lng"))));
        return result;
    }

    private Map<String, Object> newPoint(double lat, double lng) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("lat", Double.valueOf(lat));
        result.put("lng", Double.valueOf(lng));
        return result;
    }

    private Map<String, Object> latLngPoint(double lat, double lng) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("lat", Double.valueOf(lat));
        result.put("lng", Double.valueOf(lng));
        return result;
    }

    private List<Map<String, Object>> dedupePolyline(List<Map<String, Object>> points) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        Map<String, Object> previous = null;
        for (Map<String, Object> point : points) {
            if (previous == null
                || toDouble(previous.get("lat")) != toDouble(point.get("lat"))
                || toDouble(previous.get("lng")) != toDouble(point.get("lng"))) {
                result.add(point);
                previous = point;
            }
        }
        return result;
    }

    private Projection findNearestProjection(List<Map<String, Object>> points, double lat, double lng) {
        if (points.size() < 2) {
            return null;
        }
        Projection best = null;
        for (int i = 0; i < points.size() - 1; i++) {
            double ax = toDouble(points.get(i).get("lat"));
            double ay = toDouble(points.get(i).get("lng"));
            double bx = toDouble(points.get(i + 1).get("lat"));
            double by = toDouble(points.get(i + 1).get("lng"));
            double vx = bx - ax;
            double vy = by - ay;
            double segLen2 = vx * vx + vy * vy;
            double t = 0.0d;
            if (segLen2 > 0.0d) {
                t = clamp(((lat - ax) * vx + (lng - ay) * vy) / segLen2, 0.0d, 1.0d);
            }
            double projectedLat = ax + t * vx;
            double projectedLng = ay + t * vy;
            double dx = lat - projectedLat;
            double dy = lng - projectedLng;
            double dist2 = dx * dx + dy * dy;
            if (best == null || dist2 < best.dist2) {
                best = new Projection(i, t, projectedLat, projectedLng, dist2);
            }
        }
        return best;
    }

    private Double ratioOnPolyline(List<Map<String, Object>> points, double lat, double lng) {
        Projection projection = findNearestProjection(points, lat, lng);
        if (projection == null) {
            return null;
        }
        double totalLength = 0.0d;
        double lengthHere = 0.0d;
        for (int i = 0; i < points.size() - 1; i++) {
            double segmentLength = lineDistance(points.get(i), points.get(i + 1));
            totalLength += segmentLength;
            if (i < projection.segmentIndex) {
                lengthHere += segmentLength;
            } else if (i == projection.segmentIndex) {
                lengthHere += segmentLength * projection.t;
            }
        }
        if (totalLength <= 0.0d) {
            return null;
        }
        return Double.valueOf(clamp(lengthHere / totalLength, 0.0d, 1.0d));
    }

    private double polylineLength(List<Map<String, Object>> points) {
        if (points.size() < 2) {
            return 0.0d;
        }
        double total = 0.0d;
        for (int i = 0; i < points.size() - 1; i++) {
            total += lineDistance(points.get(i), points.get(i + 1));
        }
        return total;
    }

    private double lineDistance(Map<String, Object> a, Map<String, Object> b) {
        double dx = toDouble(b.get("lat")) - toDouble(a.get("lat"));
        double dy = toDouble(b.get("lng")) - toDouble(a.get("lng"));
        return Math.sqrt(dx * dx + dy * dy);
    }

    private double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private ResponseEntity<Map<String, Object>> errorResponse(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("ok", Boolean.FALSE);
        body.put("error", message);
        return ResponseEntity.status(status).body(body);
    }

    private boolean hasDbTagData() {
        try {
            return cableTagPositionRepository.isConfigured() && cableTagPositionRepository.hasData();
        } catch (Exception ex) {
            return false;
        }
    }

    private Map<String, Object> buildDbBootstrap() {
        DbSnapshot snapshot = buildDbSnapshot();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("prefix", "/service-cable-positioning");
        result.put("offline_zoom", Integer.valueOf(18));
        result.put("tile_url", "./tiles/{z}/{x}/{y}.png");
        result.put("use_image_overlay", Boolean.valueOf(hasMapBounds()));
        result.put("map_bounds", buildMapBounds());
        result.put("map_image_url", readMapImage());
        result.put("cables", snapshot.bootstrapCables);
        result.put("tags", snapshot.bootstrapTags);
        return result;
    }

    private Map<String, Object> buildDbCableList() {
        DbSnapshot snapshot = buildDbSnapshot();
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("cables", snapshot.cableList);
        return result;
    }

    private Map<String, Object> buildDbSegmentPayload(Integer segmentId) {
        if (segmentId == null) {
            return null;
        }
        DbSnapshot snapshot = buildDbSnapshot();
        return snapshot.segmentPayloadById.get(segmentId);
    }

    private DbSnapshot buildDbSnapshot() {
        List<Map<String, Object>> rows = cableTagPositionRepository.fetchAllOrdered();
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (Map<String, Object> row : rows) {
            String cableName = firstString(row, "cable_name");
            String epcCode = firstString(row, "epc_code");
            if (!isMappedEpc(cableName, epcCode)) {
                continue;
            }
            if (!grouped.containsKey(cableName)) {
                grouped.put(cableName, new ArrayList<Map<String, Object>>());
            }
            grouped.get(cableName).add(row);
        }

        DbSnapshot snapshot = new DbSnapshot();
        int index = 1;
        for (Map.Entry<String, List<Map<String, Object>>> entry : grouped.entrySet()) {
            String cableName = entry.getKey();
            List<Map<String, Object>> cableRows = entry.getValue();
            Collections.sort(cableRows, new Comparator<Map<String, Object>>() {
                @Override
                public int compare(Map<String, Object> a, Map<String, Object> b) {
                    int seqCompare = toInt(a.get("tag_seq")) - toInt(b.get("tag_seq"));
                    if (seqCompare != 0) {
                        return seqCompare;
                    }
                    return (int) (toLong(a.get("id")) - toLong(b.get("id")));
                }
            });

            Integer cableId = Integer.valueOf(index);
            Integer segmentId = Integer.valueOf(index);
            index++;

            List<Map<String, Object>> geometry = new ArrayList<Map<String, Object>>();
            List<Map<String, Object>> tags = new ArrayList<Map<String, Object>>();
            List<Map<String, Object>> points = new ArrayList<Map<String, Object>>();
            int totalCount = cableRows.size();
            for (int rowIndex = 0; rowIndex < cableRows.size(); rowIndex++) {
                Map<String, Object> row = cableRows.get(rowIndex);
                double lat = toDouble(row.get("lat"));
                double lng = toDouble(row.get("lng"));
                String epcCode = firstString(row, "epc_code");
                Integer displayTagId = epcMappingRepository.findSortIndex(cableName, epcCode);
                if (displayTagId == null) {
                    displayTagId = toNullableInt(row.get("tag_seq"));
                }
                if (displayTagId == null) {
                    displayTagId = Integer.valueOf(rowIndex + 1);
                }

                Map<String, Object> geoPoint = new LinkedHashMap<String, Object>();
                geoPoint.put("lat", Double.valueOf(lat));
                geoPoint.put("lng", Double.valueOf(lng));
                geometry.add(geoPoint);

                Map<String, Object> point = new LinkedHashMap<String, Object>();
                point.put("seq", Integer.valueOf(rowIndex + 1));
                point.put("lat", Double.valueOf(lat));
                point.put("lng", Double.valueOf(lng));
                points.add(point);

                Map<String, Object> tag = new LinkedHashMap<String, Object>();
                tag.put("location_id", Long.valueOf(toLong(row.get("id"))));
                tag.put("tag_id", displayTagId);
                tag.put("epc", epcCode);
                tag.put("lat", Double.valueOf(lat));
                tag.put("lng", Double.valueOf(lng));
                tag.put("time_read", firstString(row, "time_read"));
                tag.put("position_ratio", totalCount > 1
                    ? Double.valueOf((double) rowIndex / (double) (totalCount - 1))
                    : Double.valueOf(0.0d));
                tags.add(tag);

                Map<String, Object> bootTag = new LinkedHashMap<String, Object>();
                bootTag.put("locationId", Long.valueOf(toLong(row.get("id"))));
                bootTag.put("tagId", displayTagId);
                bootTag.put("name", epcCode);
                bootTag.put("cableId", cableId);
                bootTag.put("segmentId", segmentId);
                bootTag.put("lat", Double.valueOf(lat));
                bootTag.put("lng", Double.valueOf(lng));
                bootTag.put("info", firstString(row, "time_read"));
                snapshot.bootstrapTags.add(bootTag);
            }

            Map<String, Object> bootSegment = new LinkedHashMap<String, Object>();
            bootSegment.put("id", segmentId);
            bootSegment.put("name", cableName);
            bootSegment.put("status", "已上传");
            bootSegment.put("order_index", Integer.valueOf(0));
            bootSegment.put("geometry", geometry);

            Map<String, Object> bootCable = new LinkedHashMap<String, Object>();
            bootCable.put("id", cableId);
            bootCable.put("name", cableName);
            bootCable.put("code", "");
            bootCable.put("status", "已上传");
            bootCable.put("region", "");
            bootCable.put("type", "");
            List<List<Map<String, Object>>> cableGeometry = new ArrayList<List<Map<String, Object>>>();
            cableGeometry.add(geometry);
            bootCable.put("geometry", cableGeometry);
            List<Map<String, Object>> bootSegments = new ArrayList<Map<String, Object>>();
            bootSegments.add(bootSegment);
            bootCable.put("segments", bootSegments);
            snapshot.bootstrapCables.add(bootCable);

            Map<String, Object> cableListSegment = new LinkedHashMap<String, Object>();
            cableListSegment.put("id", segmentId);
            cableListSegment.put("name", cableName);
            cableListSegment.put("status", "已上传");
            cableListSegment.put("order_index", Integer.valueOf(0));

            Map<String, Object> cableListItem = new LinkedHashMap<String, Object>();
            cableListItem.put("id", cableId);
            cableListItem.put("name", cableName);
            cableListItem.put("code", "");
            cableListItem.put("status", "已上传");
            cableListItem.put("region", "");
            cableListItem.put("type", "");
            List<Map<String, Object>> cableListSegments = new ArrayList<Map<String, Object>>();
            cableListSegments.add(cableListSegment);
            cableListItem.put("segments", cableListSegments);
            snapshot.cableList.add(cableListItem);

            Map<String, Object> segmentBody = new LinkedHashMap<String, Object>();
            segmentBody.put("id", segmentId);
            segmentBody.put("name", cableName);
            segmentBody.put("status", "已上传");
            segmentBody.put("order_index", Integer.valueOf(0));
            segmentBody.put("length_m", Double.valueOf(polylineLength(points)));
            Map<String, Object> cableBody = new LinkedHashMap<String, Object>();
            cableBody.put("id", cableId);
            cableBody.put("name", cableName);
            cableBody.put("code", "");
            cableBody.put("region", "");
            segmentBody.put("cable", cableBody);

            Map<String, Object> segmentPayload = new LinkedHashMap<String, Object>();
            segmentPayload.put("segment", segmentBody);
            segmentPayload.put("points", points);
            segmentPayload.put("tags", tags);
            snapshot.segmentPayloadById.put(segmentId, segmentPayload);
        }
        return snapshot;
    }

    private Integer resolveTagSequence(String cableName, String epc, Integer currentTagSeq) {
        Map<String, Integer> orderMap = epcMappingRepository.fetchOrderIndexMap();
        String key = cableName + "||" + epc;
        Integer mapped = orderMap.get(key);
        if (mapped != null) {
            return mapped;
        }
        return currentTagSeq == null ? Integer.valueOf(0) : currentTagSeq;
    }

    private TagWorkbookData parseTagWorkbook(InputStream inputStream, String sourceName) throws IOException {
        Workbook workbook = new XSSFWorkbook(inputStream);
        try {
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            Map<String, Integer> orderMap = epcMappingRepository.fetchOrderIndexMap();
            for (int sheetIndex = 0; sheetIndex < workbook.getNumberOfSheets(); sheetIndex++) {
                Sheet sheet = workbook.getSheetAt(sheetIndex);
                if (sheet == null) {
                    continue;
                }
                Row headerRow = sheet.getRow(0);
                if (headerRow == null) {
                    continue;
                }
                Map<String, Integer> headerIndex = buildHeaderIndex(headerRow);
                if (headerIndex.isEmpty()) {
                    continue;
                }
                for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                    Row row = sheet.getRow(rowIndex);
                    if (row == null) {
                        continue;
                    }
                    String cableName = readMappedCell(row, headerIndex, "光缆名称", "光缆名", "cable_name");
                    String epcCode = readMappedCell(row, headerIndex, "EPC", "EPC码", "epc");
                    if (cableName.isEmpty() || epcCode.isEmpty()) {
                        continue;
                    }
                    Double lng = toNullableDouble(readMappedCell(row, headerIndex, "经度", "lng", "longitude"));
                    Double lat = toNullableDouble(readMappedCell(row, headerIndex, "纬度", "lat", "latitude"));
                    if (lat != null && lng != null && Math.abs(lat.doubleValue()) > 90.0d && Math.abs(lng.doubleValue()) <= 90.0d) {
                        Double temp = lat;
                        lat = lng;
                        lng = temp;
                    }
                    String timeRead = readMappedCell(row, headerIndex, "时间戳", "时间", "time", "time_read");
                    Integer tagSeq = orderMap.get(cableName + "||" + epcCode);
                    if (tagSeq == null) {
                        String directSeq = readMappedCell(row, headerIndex, "标签序号", "序号", "tag_seq");
                        tagSeq = toNullableInt(directSeq);
                    }
                    if (tagSeq == null) {
                        tagSeq = Integer.valueOf(rowIndex);
                    }
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("cable_name", cableName);
                    item.put("epc_code", epcCode);
                    item.put("tag_seq", tagSeq);
                    item.put("lat", lat == null ? Double.valueOf(0.0d) : lat);
                    item.put("lng", lng == null ? Double.valueOf(0.0d) : lng);
                    item.put("time_read", timeRead);
                    rows.add(item);
                }
            }
            return new TagWorkbookData(sourceName, rows);
        } finally {
            workbook.close();
        }
    }

    private Map<String, Integer> buildHeaderIndex(Row headerRow) {
        Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < headerRow.getLastCellNum(); i++) {
            String value = readCellString(headerRow.getCell(i));
            if (!value.isEmpty()) {
                result.put(normalizeHeader(value), Integer.valueOf(i));
            }
        }
        return result;
    }

    private TagWorkbookData parseTagWorkbookForUpload(InputStream inputStream, String sourceName) throws IOException {
        Workbook workbook = new XSSFWorkbook(inputStream);
        try {
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
            Map<String, Integer> orderMap = epcMappingRepository.fetchOrderIndexMap();
            Map<String, Integer> fallbackSequenceByCable = new LinkedHashMap<String, Integer>();

            for (int sheetIndex = 0; sheetIndex < workbook.getNumberOfSheets(); sheetIndex++) {
                Sheet sheet = workbook.getSheetAt(sheetIndex);
                if (sheet == null) {
                    continue;
                }
                Row headerRow = sheet.getRow(0);
                if (headerRow == null) {
                    continue;
                }
                Map<String, Integer> headerIndex = buildHeaderIndex(headerRow);
                if (headerIndex.isEmpty()) {
                    continue;
                }

                for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                    Row row = sheet.getRow(rowIndex);
                    if (row == null) {
                        continue;
                    }

                    String cableName = readMappedCell(row, headerIndex, "光缆名称", "光缆名", "cable_name");
                    String epcCode = readMappedCell(row, headerIndex, "EPC", "EPC码", "epc");
                    if (cableName.isEmpty() || epcCode.isEmpty()) {
                        continue;
                    }

                    Double lng = toNullableDouble(readMappedCell(row, headerIndex, "经度", "lng", "longitude"));
                    Double lat = toNullableDouble(readMappedCell(row, headerIndex, "纬度", "lat", "latitude"));
                    if (lat != null && lng != null && Math.abs(lat.doubleValue()) > 90.0d && Math.abs(lng.doubleValue()) <= 90.0d) {
                        Double temp = lat;
                        lat = lng;
                        lng = temp;
                    }

                    String timeRead = readMappedCell(row, headerIndex, "时间戳", "时间", "time", "time_read");
                    Integer tagSeq = orderMap.get(cableName + "||" + epcCode);
                    if (tagSeq == null) {
                        String directSeq = readMappedCell(row, headerIndex, "标签序号", "序号", "tag_seq");
                        tagSeq = toNullableInt(directSeq);
                    }
                    if (tagSeq == null) {
                        Integer currentSeq = fallbackSequenceByCable.get(cableName);
                        int nextSeq = currentSeq == null ? 1 : currentSeq.intValue() + 1;
                        fallbackSequenceByCable.put(cableName, Integer.valueOf(nextSeq));
                        tagSeq = Integer.valueOf(nextSeq);
                    }

                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("cable_name", cableName);
                    item.put("epc_code", epcCode);
                    item.put("tag_seq", tagSeq);
                    item.put("lat", lat == null ? Double.valueOf(0.0d) : lat);
                    item.put("lng", lng == null ? Double.valueOf(0.0d) : lng);
                    item.put("time_read", timeRead);
                    rows.add(item);
                }
            }
            return new TagWorkbookData(sourceName, rows);
        } finally {
            workbook.close();
        }
    }

    private void mergeTagRows(String sourceName, List<Map<String, Object>> rows) {
        long nextId = cableTagPositionRepository.nextId();
        Map<String, Integer> orderMap = epcMappingRepository.fetchOrderIndexMap();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            String cableName = firstString(row, "cable_name");
            String epcCode = firstString(row, "epc_code");
            if (!isMappedEpc(cableName, epcCode)) {
                continue;
            }
            Integer tagSeq = toNullableInt(row.get("tag_seq"));
            Integer mappedSeq = orderMap.get(cableName + "||" + epcCode);
            if (mappedSeq != null) {
                tagSeq = mappedSeq;
            }
            double lat = toDouble(row.get("lat"));
            double lng = toDouble(row.get("lng"));
            String timeRead = firstString(row, "time_read");

            Map<String, Object> existing = cableTagPositionRepository.findByCableAndEpc(cableName, epcCode);
            if (existing == null) {
                cableTagPositionRepository.insertTag(
                    nextId++,
                    sourceName,
                    cableName,
                    epcCode,
                    tagSeq,
                    lat,
                    lng,
                    timeRead
                );
                continue;
            }

            String existingTime = firstString(existing, "time_read");
            if (isIncomingTimestampNewer(timeRead, existingTime)) {
                cableTagPositionRepository.updateTag(
                    toLong(existing.get("id")),
                    epcCode,
                    timeRead,
                    lat,
                    lng,
                    tagSeq == null ? toNullableInt(existing.get("tag_seq")) : tagSeq
                );
            }
        }
    }

    private boolean isMappedEpc(String cableName, String epcCode) {
        return epcMappingRepository.findSortIndex(cableName, epcCode) != null;
    }

    private boolean isIncomingTimestampNewer(String incoming, String existing) {
        Boolean nativeResult = nativeLogicBridge.isIncomingTimestampNewer(incoming, existing);
        if (nativeResult != null) {
            return nativeResult.booleanValue();
        }
        if (trim(incoming).isEmpty()) {
            return false;
        }
        if (trim(existing).isEmpty()) {
            return true;
        }
        Date incomingDate = parseTimestampValue(incoming);
        Date existingDate = parseTimestampValue(existing);
        if (incomingDate != null && existingDate != null) {
            return incomingDate.after(existingDate) || incomingDate.equals(existingDate);
        }
        return incoming.compareTo(existing) >= 0;
    }

    private Date parseTimestampValue(String value) {
        try {
            return Timestamp.valueOf(value.trim());
        } catch (Exception ex) {
            return null;
        }
    }

    private String readMappedCell(Row row, Map<String, Integer> headerIndex, String... keys) {
        for (int i = 0; i < keys.length; i++) {
            Integer cellIndex = headerIndex.get(normalizeHeader(keys[i]));
            if (cellIndex != null) {
                return readCellString(row.getCell(cellIndex.intValue()));
            }
        }
        return "";
    }

    private String normalizeHeader(String value) {
        return trim(value).toLowerCase().replace(" ", "");
    }

    private EpcWorkbookData parseEpcWorkbook(InputStream inputStream, String sourceName) throws IOException {
        Workbook workbook = new XSSFWorkbook(inputStream);
        try {
            List<Map<String, Object>> mappings = new ArrayList<Map<String, Object>>();
            for (int sheetIndex = 0; sheetIndex < workbook.getNumberOfSheets(); sheetIndex++) {
                Sheet sheet = workbook.getSheetAt(sheetIndex);
                if (sheet == null) {
                    continue;
                }
                Row headerRow = sheet.getRow(0);
                if (headerRow == null) {
                    continue;
                }
                short lastCellNum = headerRow.getLastCellNum();
                if (lastCellNum < 0) {
                    continue;
                }
                for (int columnIndex = 0; columnIndex < lastCellNum; columnIndex++) {
                    String cableName = readCellString(headerRow.getCell(columnIndex));
                    if (cableName.isEmpty()) {
                        continue;
                    }
                    List<String> epcs = new ArrayList<String>();
                    for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++) {
                        Row row = sheet.getRow(rowIndex);
                        if (row == null) {
                            continue;
                        }
                        String epc = readCellString(row.getCell(columnIndex));
                        if (!epc.isEmpty()) {
                            epcs.add(epc);
                        }
                    }
                    Map<String, Object> item = new LinkedHashMap<String, Object>();
                    item.put("cable_name", cableName);
                    item.put("sheet_name", sheet.getSheetName());
                    item.put("column_index", Integer.valueOf(columnIndex + 1));
                    item.put("epcs", epcs);
                    mappings.add(item);
                }
            }
            return new EpcWorkbookData(sourceName, mappings);
        } finally {
            workbook.close();
        }
    }

    private String readCellString(Cell cell) {
        if (cell == null) {
            return "";
        }
        return trim(dataFormatter.formatCellValue(cell));
    }

    private Map<String, Object> loadInitialProjectData() {
        try {
            String raw = readClasspathFile(PROJECT_DATA_PATH);
            String json = raw.trim();
            if (!json.isEmpty() && json.charAt(0) == '\uFEFF') {
                json = json.substring(1).trim();
            }
            String prefix = "window.PROJECT_DATA =";
            if (json.startsWith(prefix)) {
                json = json.substring(prefix.length()).trim();
            }
            if (json.endsWith(";")) {
                json = json.substring(0, json.length() - 1).trim();
            }
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load project data", ex);
        }
    }

    private String readClasspathFile(String classpathLocation) throws IOException {
        ClassPathResource resource = new ClassPathResource(classpathLocation);
        InputStream inputStream = resource.getInputStream();
        try {
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, read);
            }
            return new String(outputStream.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            inputStream.close();
        }
    }

    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) value;
            return map;
        }
        return Collections.emptyMap();
    }

    private List<Map<String, Object>> asListOfMap(Object value) {
        if (!(value instanceof List)) {
            return Collections.emptyList();
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> result = (List<Map<String, Object>>) value;
        return result;
    }

    private Object firstPresent(Map<String, Object> map, String... keys) {
        for (int i = 0; i < keys.length; i++) {
            if (map.containsKey(keys[i])) {
                return map.get(keys[i]);
            }
        }
        return null;
    }

    private String firstString(Map<String, Object> map, String... keys) {
        Object value = firstPresent(map, keys);
        return value == null ? "" : String.valueOf(value);
    }

    private String trim(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private Integer toNullableInt(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value)));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private int toInt(Object value) {
        Integer integer = toNullableInt(value);
        return integer == null ? 0 : integer.intValue();
    }

    private long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private Double toNullableDouble(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number) {
            return Double.valueOf(((Number) value).doubleValue());
        }
        try {
            return Double.valueOf(Double.parseDouble(String.valueOf(value)));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private double toDouble(Object value) {
        Double number = toNullableDouble(value);
        return number == null ? 0.0d : number.doubleValue();
    }

    private double computePolylineLength(List<Map<String, Object>> points) {
        Double nativeLength = nativeLogicBridge.polylineLength(points);
        if (nativeLength != null) {
            return nativeLength.doubleValue();
        }
        return polylineLength(points);
    }

    private static class SegmentRef {
        final Map<String, Object> cable;
        final Map<String, Object> segment;

        SegmentRef(Map<String, Object> cable, Map<String, Object> segment) {
            this.cable = cable;
            this.segment = segment;
        }
    }

    private static class TagRef {
        final Map<String, Object> segment;
        final Map<String, Object> tag;

        TagRef(Map<String, Object> segment, Map<String, Object> tag) {
            this.segment = segment;
            this.tag = tag;
        }
    }

    private static class Projection {
        final int segmentIndex;
        final double t;
        final double projectedLat;
        final double projectedLng;
        final double dist2;

        Projection(int segmentIndex, double t, double projectedLat, double projectedLng, double dist2) {
            this.segmentIndex = segmentIndex;
            this.t = t;
            this.projectedLat = projectedLat;
            this.projectedLng = projectedLng;
            this.dist2 = dist2;
        }
    }

    private static class EpcWorkbookData {
        final String sourceName;
        final List<Map<String, Object>> mappings;

        EpcWorkbookData(String sourceName, List<Map<String, Object>> mappings) {
            this.sourceName = sourceName;
            this.mappings = mappings;
        }
    }

    private static class TagWorkbookData {
        final String sourceName;
        final List<Map<String, Object>> rows;

        TagWorkbookData(String sourceName, List<Map<String, Object>> rows) {
            this.sourceName = sourceName;
            this.rows = rows;
        }
    }

    private static class DbSnapshot {
        final List<Map<String, Object>> bootstrapCables = new ArrayList<Map<String, Object>>();
        final List<Map<String, Object>> bootstrapTags = new ArrayList<Map<String, Object>>();
        final List<Map<String, Object>> cableList = new ArrayList<Map<String, Object>>();
        final Map<Integer, Map<String, Object>> segmentPayloadById = new LinkedHashMap<Integer, Map<String, Object>>();
    }
}
