window.DEFAULT_BOOTSTRAP = {
  prefix: "",
  offline_zoom: 18,
  tile_url: "./tiles/{z}/{x}/{y}.png",
  use_image_overlay: false,
  map_bounds: null,
  map_image_url: "",
  cables: [],
  tags: []
};

function cloneJson(value) {
  return JSON.parse(JSON.stringify(value));
}

function toFiniteNumber(value, fallback = null) {
  const numberValue = Number(value);
  return Number.isFinite(numberValue) ? numberValue : fallback;
}

function clamp(value, min, max) {
  return Math.max(min, Math.min(max, value));
}

const _PI = Math.PI;
const _X_PI = (_PI * 3000.0) / 180.0;
const _A = 6378245.0;
const _EE = 0.00669342162296594323;

function outOfChina(lat, lng) {
  return !(73.66 < lng && lng < 135.05 && 3.86 < lat && lat < 53.55);
}

function transformLat(x, y) {
  return (
    -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y +
    0.2 * Math.sqrt(Math.abs(x)) +
    (20.0 * Math.sin(6.0 * x * _PI) + 20.0 * Math.sin(2.0 * x * _PI)) * 2.0 / 3.0 +
    (20.0 * Math.sin(y * _PI) + 40.0 * Math.sin(y / 3.0 * _PI)) * 2.0 / 3.0 +
    (160.0 * Math.sin(y / 12.0 * _PI) + 320.0 * Math.sin(y * _PI / 30.0)) * 2.0 / 3.0
  );
}

function transformLng(x, y) {
  return (
    300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y +
    0.1 * Math.sqrt(Math.abs(x)) +
    (20.0 * Math.sin(6.0 * x * _PI) + 20.0 * Math.sin(2.0 * x * _PI)) * 2.0 / 3.0 +
    (20.0 * Math.sin(x * _PI) + 40.0 * Math.sin(x / 3.0 * _PI)) * 2.0 / 3.0 +
    (150.0 * Math.sin(x / 12.0 * _PI) + 300.0 * Math.sin(x * _PI / 30.0)) * 2.0 / 3.0
  );
}

function wgs84ToGcj02(lat, lng) {
  if (outOfChina(lat, lng)) {
    return { lat, lng };
  }
  let dLat = transformLat(lng - 105.0, lat - 35.0);
  let dLng = transformLng(lng - 105.0, lat - 35.0);
  const radLat = lat / 180.0 * _PI;
  let magic = Math.sin(radLat);
  magic = 1 - _EE * magic * magic;
  const sqrtMagic = Math.sqrt(magic);
  dLat = (dLat * 180.0) / ((_A * (1 - _EE)) / (magic * sqrtMagic) * _PI);
  dLng = (dLng * 180.0) / (_A / sqrtMagic * Math.cos(radLat) * _PI);
  return { lat: lat + dLat, lng: lng + dLng };
}

function gcj02ToWgs84(lat, lng) {
  if (outOfChina(lat, lng)) {
    return { lat, lng };
  }
  const gcj = wgs84ToGcj02(lat, lng);
  return { lat: lat * 2 - gcj.lat, lng: lng * 2 - gcj.lng };
}

function gcj02ToBd09(lat, lng) {
  const x = lng;
  const y = lat;
  const z = Math.sqrt(x * x + y * y) + 0.00002 * Math.sin(y * _X_PI);
  const theta = Math.atan2(y, x) + 0.000003 * Math.cos(x * _X_PI);
  return {
    lat: z * Math.sin(theta) + 0.006,
    lng: z * Math.cos(theta) + 0.0065
  };
}

function bd09ToGcj02(lat, lng) {
  const x = lng - 0.0065;
  const y = lat - 0.006;
  const z = Math.sqrt(x * x + y * y) - 0.00002 * Math.sin(y * _X_PI);
  const theta = Math.atan2(y, x) - 0.000003 * Math.cos(x * _X_PI);
  return {
    lat: z * Math.sin(theta),
    lng: z * Math.cos(theta)
  };
}

function gpsToBd09(lat, lng) {
  const g = wgs84ToGcj02(toFiniteNumber(lat, 0), toFiniteNumber(lng, 0));
  return gcj02ToBd09(g.lat, g.lng);
}

function bd09ToGps(lat, lng) {
  const g = bd09ToGcj02(toFiniteNumber(lat, 0), toFiniteNumber(lng, 0));
  return gcj02ToWgs84(g.lat, g.lng);
}

function normalizeSegmentPoints(points) {
  return (points || []).map((point, index) => ({
    ...point,
    seq: index + 1,
    lat: toFiniteNumber(point.lat, 0),
    lng: toFiniteNumber(point.lng, 0)
  }));
}

function lineDistance(a, b) {
  const ax = toFiniteNumber(a.lat, 0);
  const ay = toFiniteNumber(a.lng, 0);
  const bx = toFiniteNumber(b.lat, 0);
  const by = toFiniteNumber(b.lng, 0);
  const dx = bx - ax;
  const dy = by - ay;
  return Math.sqrt(dx * dx + dy * dy);
}

function polylineLength(points) {
  if (!points || points.length < 2) {
    return 0;
  }
  let total = 0;
  for (let i = 0; i < points.length - 1; i += 1) {
    total += lineDistance(points[i], points[i + 1]);
  }
  return total;
}

function projectPointToSegment(point, start, end) {
  const ax = toFiniteNumber(start.lat, 0);
  const ay = toFiniteNumber(start.lng, 0);
  const bx = toFiniteNumber(end.lat, 0);
  const by = toFiniteNumber(end.lng, 0);
  const cx = toFiniteNumber(point.lat, 0);
  const cy = toFiniteNumber(point.lng, 0);

  const vx = bx - ax;
  const vy = by - ay;
  const segLen2 = vx * vx + vy * vy;
  if (segLen2 === 0) {
    const dx = cx - ax;
    const dy = cy - ay;
    return {
      t: 0,
      projected: { lat: ax, lng: ay },
      dist2: dx * dx + dy * dy
    };
  }

  const wx = cx - ax;
  const wy = cy - ay;
  const t = clamp((wx * vx + wy * vy) / segLen2, 0, 1);
  const fx = ax + t * vx;
  const fy = ay + t * vy;
  const dx = cx - fx;
  const dy = cy - fy;
  return {
    t,
    projected: { lat: fx, lng: fy },
    dist2: dx * dx + dy * dy
  };
}

function findNearestProjection(points, targetPoint) {
  if (!points || points.length < 2) {
    return null;
  }
  let best = null;
  for (let i = 0; i < points.length - 1; i += 1) {
    const projection = projectPointToSegment(targetPoint, points[i], points[i + 1]);
    if (!best || projection.dist2 < best.dist2) {
      best = {
        segmentIndex: i,
        t: projection.t,
        projected: projection.projected,
        dist2: projection.dist2
      };
    }
  }
  return best;
}

function ratioOnPolyline(points, targetPoint) {
  const normalized = normalizeSegmentPoints(points);
  if (normalized.length < 2) {
    return null;
  }
  const nearest = findNearestProjection(normalized, targetPoint);
  if (!nearest) {
    return null;
  }

  const segLengths = [];
  let totalLen = 0;
  for (let i = 0; i < normalized.length - 1; i += 1) {
    const len = lineDistance(normalized[i], normalized[i + 1]);
    segLengths.push(len);
    totalLen += len;
  }
  if (totalLen <= 0) {
    return null;
  }

  let lengthHere = 0;
  for (let i = 0; i < nearest.segmentIndex; i += 1) {
    lengthHere += segLengths[i];
  }
  lengthHere += segLengths[nearest.segmentIndex] * nearest.t;
  return clamp(lengthHere / totalLen, 0, 1);
}

function refreshSegmentGeometry(segment, recomputeTagRatio = false) {
  segment.points = normalizeSegmentPoints(segment.points || []);
  segment.tags = segment.tags || [];
  segment.lengthM = polylineLength(segment.points);
  if (recomputeTagRatio) {
    segment.tags.forEach((tag) => {
      const ratio = ratioOnPolyline(segment.points, { lat: tag.lat, lng: tag.lng });
      if (ratio !== null) {
        tag.positionRatio = ratio;
      }
    });
  }
}

function toBdPoint(point) {
  const bd = gpsToBd09(point.lat, point.lng);
  return { lat: bd.lat, lng: bd.lng };
}

function toBdTag(tag) {
  const bd = gpsToBd09(tag.lat, tag.lng);
  return {
    location_id: tag.id,
    tag_id: tag.tagId,
    epc: tag.epc,
    lat: bd.lat,
    lng: bd.lng,
    time_read: tag.time || "",
    position_ratio: tag.positionRatio
  };
}

function buildStaticStore(projectData) {
  const rawCables = cloneJson((projectData && projectData.cables) || []);
  const map = (projectData && projectData.map) || {};
  const bounds = map.bounds
    ? [
        [map.bounds.minLat, map.bounds.minLng],
        [map.bounds.maxLat, map.bounds.maxLng]
      ]
    : null;

  let maxLocationId = 0;
  const sourceCables = rawCables.map((rawCable) => {
    const cable = {
      id: rawCable.id,
      name: rawCable.name,
      code: rawCable.code,
      status: rawCable.status,
      region: rawCable.region,
      type: rawCable.type,
      segments: []
    };

    const rawSegments = Array.isArray(rawCable.segments) ? rawCable.segments.slice() : [];
    rawSegments.sort((a, b) => (toFiniteNumber(a.orderIndex ?? a.order_index, 0) - toFiniteNumber(b.orderIndex ?? b.order_index, 0)));

    rawSegments.forEach((rawSegment) => {
      const gpsPoints = normalizeSegmentPoints(rawSegment.points || []).map((point) => {
        const gps = bd09ToGps(point.lat, point.lng);
        return { ...point, lat: gps.lat, lng: gps.lng };
      });

      const tags = (rawSegment.tags || []).map((rawTag) => {
        const rawLocId = toFiniteNumber(rawTag.id ?? rawTag.location_id, null);
        const locationId = rawLocId === null ? (maxLocationId + 1) : rawLocId;
        maxLocationId = Math.max(maxLocationId, locationId);
        const gps = bd09ToGps(rawTag.lat, rawTag.lng);
        return {
          id: locationId,
          tagId: toFiniteNumber(rawTag.tagId ?? rawTag.tag_id, locationId),
          epc: rawTag.epc || rawTag.name || "",
          lat: gps.lat,
          lng: gps.lng,
          time: rawTag.time || rawTag.time_read || "",
          positionRatio: toFiniteNumber(rawTag.positionRatio ?? rawTag.position_ratio, null)
        };
      });

      const segment = {
        id: rawSegment.id,
        cableId: rawCable.id,
        name: rawSegment.name,
        status: rawSegment.status,
        orderIndex: toFiniteNumber(rawSegment.orderIndex ?? rawSegment.order_index, 0),
        parentSegmentId: rawSegment.parentSegmentId ?? rawSegment.parent_segment_id ?? null,
        lengthM: toFiniteNumber(rawSegment.lengthM ?? rawSegment.length_m, 0),
        points: gpsPoints,
        tags
      };

      if (!(segment.lengthM > 0)) {
        segment.lengthM = polylineLength(segment.points);
      }
      cable.segments.push(segment);
    });

    return cable;
  });

  const bootCables = [];
  const bootTags = [];
  const segmentsById = {};
  const cablesById = {};
  const locationsById = {};

  function getNextSegmentId() {
    let maxId = 0;
    sourceCables.forEach((cable) => {
      (cable.segments || []).forEach((segment) => {
        maxId = Math.max(maxId, toFiniteNumber(segment.id, 0));
      });
    });
    return maxId + 1;
  }

  function getNextLocationId() {
    let maxId = 0;
    sourceCables.forEach((cable) => {
      (cable.segments || []).forEach((segment) => {
        (segment.tags || []).forEach((tag) => {
          maxId = Math.max(maxId, toFiniteNumber(tag.id, 0));
        });
      });
    });
    return maxId + 1;
  }

  function refreshDerived() {
    bootCables.length = 0;
    bootTags.length = 0;
    Object.keys(segmentsById).forEach((key) => delete segmentsById[key]);
    Object.keys(cablesById).forEach((key) => delete cablesById[key]);
    Object.keys(locationsById).forEach((key) => delete locationsById[key]);

    sourceCables.forEach((cable) => {
      cablesById[cable.id] = cable;
      cable.segments = (cable.segments || []).sort((a, b) => (toFiniteNumber(a.orderIndex, 0) - toFiniteNumber(b.orderIndex, 0)));

      bootCables.push({
        id: cable.id,
        name: cable.name,
        code: cable.code,
        status: cable.status,
        region: cable.region,
        type: cable.type,
        geometry: cable.segments
          .map((segment) => (segment.points || []).map((point) => toBdPoint(point)))
          .filter((polyline) => polyline.length >= 2)
      });

      cable.segments.forEach((segment) => {
        segment.points = normalizeSegmentPoints(segment.points || []);
        segment.tags = segment.tags || [];
        if (!(segment.lengthM > 0)) {
          segment.lengthM = polylineLength(segment.points);
        }

        segmentsById[segment.id] = segment;
        segment.tags.forEach((tag) => {
          const bd = gpsToBd09(tag.lat, tag.lng);
          bootTags.push({
            locationId: tag.id,
            tagId: tag.tagId,
            name: tag.epc,
            cableId: cable.id,
            segmentId: segment.id,
            lat: bd.lat,
            lng: bd.lng,
            info: tag.time || ""
          });
          locationsById[tag.id] = { cable, segment, tag };
        });
      });
    });
  }

  function getCableListPayload() {
    return {
      cables: sourceCables.map((cable) => ({
        id: cable.id,
        name: cable.name,
        code: cable.code,
        status: cable.status,
        region: cable.region,
        type: cable.type,
        segments: (cable.segments || []).map((segment) => ({
          id: segment.id,
          name: segment.name,
          status: segment.status,
          order_index: toFiniteNumber(segment.orderIndex, 0)
        }))
      }))
    };
  }

  function getSegmentPayload(segmentId) {
    const segment = segmentsById[segmentId];
    if (!segment) {
      return null;
    }
    const cable = cablesById[segment.cableId];
    return {
      segment: {
        id: segment.id,
        name: segment.name,
        status: segment.status,
        order_index: toFiniteNumber(segment.orderIndex, 0),
        length_m: segment.lengthM,
        cable: {
          id: cable.id,
          name: cable.name,
          code: cable.code,
          region: cable.region
        }
      },
      points: (segment.points || []).map((point) => {
        const bd = gpsToBd09(point.lat, point.lng);
        return {
          seq: point.seq,
          lat: bd.lat,
          lng: bd.lng
        };
      }),
      tags: (segment.tags || []).map((tag) => toBdTag(tag))
    };
  }

  function jsonResponse(body, status = 200) {
    return Promise.resolve({
      ok: status >= 200 && status < 300,
      status,
      json: async () => cloneJson(body)
    });
  }

  async function apiFetch(url, options = {}) {
    const method = (options.method || "GET").toUpperCase();
    const pathname = String(url).replace(/^https?:\/\/[^/]+/i, "");
    const cleanPath = pathname
      .replace(/^\.?\//, "/")
      .replace(/^\/service-cable-positioning/, "");

    if (method === "GET" && cleanPath === "/api/bootstrap") {
      return jsonResponse({
        prefix: "",
        offline_zoom: 18,
        tile_url: "./tiles/{z}/{x}/{y}.png",
        use_image_overlay: !!bounds,
        map_bounds: bounds,
        map_image_url: map.image || "",
        cables: bootCables,
        tags: bootTags
      });
    }

    if (method === "GET" && cleanPath === "/api/cables") {
      return jsonResponse(getCableListPayload());
    }

    const segmentMatch = cleanPath.match(/^\/api\/segment\/(\d+)$/);
    if (method === "GET" && segmentMatch) {
      const payload = getSegmentPayload(Number(segmentMatch[1]));
      return payload ? jsonResponse(payload) : jsonResponse({ error: "segment not found" }, 404);
    }

    if (method === "POST" && cleanPath === "/api/segment/update_name") {
      const payload = JSON.parse(options.body || "{}");
      const segment = segmentsById[payload.segment_id];
      if (!segment || !payload.name) {
        return jsonResponse({ ok: false, error: "segment_id and name required" }, 400);
      }
      segment.name = payload.name;
      refreshDerived();
      return jsonResponse({ ok: true });
    }

    if (method === "POST" && cleanPath === "/api/tag_location/update") {
      const payload = JSON.parse(options.body || "{}");
      const hit = locationsById[payload.location_id];
      const epc = (payload.epc || "").trim();
      const bdLat = toFiniteNumber(payload.lat, null);
      const bdLng = toFiniteNumber(payload.lng, null);
      if (!hit || !epc || bdLat === null || bdLng === null) {
        return jsonResponse({ ok: false, error: "location_id, epc, lat, lng are required" }, 400);
      }

      hit.tag.epc = epc;
      hit.tag.time = (payload.time_read || "").trim();

      const gps = bd09ToGps(bdLat, bdLng);
      hit.tag.lat = gps.lat;
      hit.tag.lng = gps.lng;

      const ratio = ratioOnPolyline(hit.segment.points || [], { lat: hit.tag.lat, lng: hit.tag.lng });
      if (ratio !== null) {
        hit.tag.positionRatio = ratio;
      }

      refreshDerived();
      return jsonResponse({ ok: true, location_id: hit.tag.id });
    }

    if (method === "POST" && cleanPath === "/api/segment/split") {
      const payload = JSON.parse(options.body || "{}");
      const segment = segmentsById[payload.segment_id];
      const clickLat = toFiniteNumber(payload.lat, null);
      const clickLng = toFiniteNumber(payload.lng, null);

      if (!segment || !segment.points || segment.points.length < 2) {
        return jsonResponse({ ok: false, error: "segment cannot be split" }, 400);
      }
      if (clickLat === null || clickLng === null) {
        return jsonResponse({ ok: false, error: "segment_id, lat, lng are required" }, 400);
      }

      const points = normalizeSegmentPoints(segment.points);
      const n = points.length;
      const segLengths = [];
      let totalLen = 0;
      for (let i = 0; i < n - 1; i += 1) {
        const len = lineDistance(points[i], points[i + 1]);
        segLengths.push(len);
        totalLen += len;
      }
      if (totalLen === 0) {
        return jsonResponse({ ok: false, error: "segment total length is zero" }, 400);
      }

      const clickGps = bd09ToGps(clickLat, clickLng);
      const best = findNearestProjection(points, { lat: clickGps.lat, lng: clickGps.lng });
      if (!best) {
        return jsonResponse({ ok: false, error: "split projection failed" }, 400);
      }

      const cumLengths = [0];
      for (let i = 0; i < segLengths.length; i += 1) {
        cumLengths.push(cumLengths[cumLengths.length - 1] + segLengths[i]);
      }
      const lengthAC = cumLengths[best.segmentIndex] + segLengths[best.segmentIndex] * best.t;
      const ratioC = lengthAC / totalLen;

      const splitPoint = { lat: best.projected.lat, lng: best.projected.lng };
      const seg1Points = normalizeSegmentPoints(points.slice(0, best.segmentIndex + 1).concat([splitPoint]));
      const seg2Points = normalizeSegmentPoints([splitPoint].concat(points.slice(best.segmentIndex + 1)));

      const cable = cablesById[segment.cableId];
      if (!cable || !Array.isArray(cable.segments)) {
        return jsonResponse({ ok: false, error: "segment cable not found" }, 400);
      }
      const segmentIndex = cable.segments.findIndex((item) => item.id === segment.id);
      if (segmentIndex < 0) {
        return jsonResponse({ ok: false, error: "segment not found in cable" }, 400);
      }

      const seg1Id = getNextSegmentId();
      const seg2Id = seg1Id + 1;
      const baseOrder = toFiniteNumber(segment.orderIndex, 0);

      const seg1 = {
        id: seg1Id,
        cableId: cable.id,
        name: `${segment.name}_1`,
        orderIndex: baseOrder,
        parentSegmentId: segment.parentSegmentId || null,
        status: segment.status || "active",
        lengthM: lengthAC,
        points: seg1Points,
        tags: []
      };
      const seg2 = {
        id: seg2Id,
        cableId: cable.id,
        name: `${segment.name}_2`,
        orderIndex: baseOrder + 1,
        parentSegmentId: segment.parentSegmentId || null,
        status: segment.status || "active",
        lengthM: totalLen - lengthAC,
        points: seg2Points,
        tags: []
      };

      let nextLocationId = getNextLocationId();
      const oldTags = (segment.tags || []).slice().sort((a, b) => (toFiniteNumber(a.id, 0) - toFiniteNumber(b.id, 0)));
      const tagCount = oldTags.length;

      oldTags.forEach((tag, index) => {
        let ratio = toFiniteNumber(tag.positionRatio, null);
        if (ratio === null) {
          ratio = tagCount > 1 ? (index / (tagCount - 1)) : 0.5;
        }
        ratio = clamp(ratio, 0, 1);

        let newRatio = 0;
        let targetSegment = seg1;
        if (ratio <= ratioC) {
          newRatio = ratioC > 0 ? (ratio / ratioC) : 0;
          targetSegment = seg1;
        } else {
          newRatio = ratioC < 1 ? ((ratio - ratioC) / (1 - ratioC)) : 0;
          targetSegment = seg2;
        }

        targetSegment.tags.push({
          id: nextLocationId,
          tagId: tag.tagId,
          epc: tag.epc,
          lat: tag.lat,
          lng: tag.lng,
          time: tag.time,
          positionRatio: newRatio
        });
        nextLocationId += 1;
      });

      cable.segments.splice(segmentIndex, 1, seg1, seg2);
      refreshDerived();

      return jsonResponse({
        ok: true,
        ratio_C: ratioC,
        new_segments: [
          { id: seg1.id, name: seg1.name },
          { id: seg2.id, name: seg2.name }
        ]
      });
    }

    return null;
  }

  refreshDerived();

  return {
    bootstrap: {
      prefix: "",
      offline_zoom: 18,
      tile_url: "./tiles/{z}/{x}/{y}.png",
      use_image_overlay: !!bounds,
      map_bounds: bounds,
      map_image_url: map.image || "",
      cables: bootCables,
      tags: bootTags
    },
    apiFetch
  };
}

window.loadBootstrapData = async function loadBootstrapData() {
  const staticStore = buildStaticStore(window.PROJECT_DATA);
  const nativeFetch = window.fetch ? window.fetch.bind(window) : null;

  if (nativeFetch) {
    window.fetch = async function patchedFetch(url, options) {
      let nativeError = null;
      try {
        const nativeResponse = await nativeFetch(url, options);
        if (nativeResponse && nativeResponse.status !== 404 && nativeResponse.status !== 405) {
          return nativeResponse;
        }
      } catch (error) {
        nativeError = error;
      }

      const staticResponse = await staticStore.apiFetch(url, options);
      if (staticResponse) {
        return staticResponse;
      }

      if (nativeError) {
        throw nativeError;
      }

      return nativeFetch(url, options);
    };
  }

  try {
    const response = await window.fetch("/service-cable-positioning/api/bootstrap", {
      cache: "no-store",
      headers: { Accept: "application/json" }
    });
    if (!response.ok) {
      throw new Error("bootstrap request failed: " + response.status);
    }
    const data = await response.json();
    return { ...window.DEFAULT_BOOTSTRAP, ...data };
  } catch (error) {
    console.warn("Using local static bootstrap data.", error);
    return { ...window.DEFAULT_BOOTSTRAP, ...staticStore.bootstrap };
  }
};
