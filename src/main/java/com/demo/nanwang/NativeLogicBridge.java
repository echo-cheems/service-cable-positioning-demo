package com.demo.nanwang;

import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class NativeLogicBridge {

    private static final String ENV_KEY = "SERVICE_CABLE_NATIVE_EXE";

    private final String executablePath;

    public NativeLogicBridge() {
        this.executablePath = trim(System.getenv(ENV_KEY));
    }

    public boolean isAvailable() {
        if (executablePath.isEmpty()) {
            return false;
        }
        return new File(executablePath).isFile();
    }

    public Double polylineLength(List<Map<String, Object>> points) {
        String output = runCommand("polyline-length", encodePoints(points));
        if (output == null || output.isEmpty()) {
            return null;
        }
        try {
            return Double.valueOf(Double.parseDouble(output));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public List<Map<String, Object>> buildSegmentPolyline(List<Map<String, Object>> points, List<Map<String, Object>> tags) {
        String output = runCommand("segment-polyline", encodePoints(points), encodePoints(tags));
        if (output == null) {
            return null;
        }
        return decodePoints(output);
    }

    public Boolean isIncomingTimestampNewer(String incoming, String existing) {
        String output = runCommand("is-newer", trim(incoming), trim(existing));
        if (output == null) {
            return null;
        }
        if ("1".equals(output)) {
            return Boolean.TRUE;
        }
        if ("0".equals(output)) {
            return Boolean.FALSE;
        }
        return null;
    }

    private String runCommand(String... args) {
        if (!isAvailable()) {
            return null;
        }
        List<String> command = new ArrayList<String>();
        command.add(executablePath);
        for (int i = 0; i < args.length; i++) {
            command.add(args[i] == null ? "" : args[i]);
        }
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = readAll(process);
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                return null;
            }
            return trim(output);
        } catch (Exception ex) {
            return null;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    private String readAll(Process process) throws IOException {
        StringBuilder builder = new StringBuilder();
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)
        );
        try {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (!first) {
                    builder.append('\n');
                }
                builder.append(line);
                first = false;
            }
        } finally {
            reader.close();
        }
        return builder.toString();
    }

    private String encodePoints(List<Map<String, Object>> points) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < points.size(); i++) {
            Map<String, Object> point = points.get(i);
            if (i > 0) {
                builder.append(';');
            }
            builder.append(toDouble(point.get("lat")));
            builder.append(',');
            builder.append(toDouble(point.get("lng")));
        }
        return builder.toString();
    }

    private List<Map<String, Object>> decodePoints(String value) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        String text = trim(value);
        if (text.isEmpty()) {
            return result;
        }
        String[] pairs = text.split(";");
        for (int i = 0; i < pairs.length; i++) {
            String pair = trim(pairs[i]);
            if (pair.isEmpty()) {
                continue;
            }
            String[] items = pair.split(",", 2);
            if (items.length != 2) {
                continue;
            }
            try {
                double lat = Double.parseDouble(items[0]);
                double lng = Double.parseDouble(items[1]);
                Map<String, Object> point = new LinkedHashMap<String, Object>();
                point.put("lat", Double.valueOf(lat));
                point.put("lng", Double.valueOf(lng));
                result.add(point);
            } catch (NumberFormatException ignored) {
            }
        }
        return result;
    }

    private double toDouble(Object value) {
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ex) {
            return 0.0d;
        }
    }

    private String trim(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
