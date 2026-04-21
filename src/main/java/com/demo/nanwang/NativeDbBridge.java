package com.demo.nanwang;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class NativeDbBridge {

    private static final String EXEC_ENV_KEY = "SERVICE_CABLE_NATIVE_EXE";

    private final String executablePath;
    private final String dbUrl;
    private final String dbUsername;
    private final String dbPassword;

    public NativeDbBridge(
        @Value("${spring.datasource.url:}") String dbUrl,
        @Value("${spring.datasource.username:}") String dbUsername,
        @Value("${spring.datasource.password:}") String dbPassword
    ) {
        this.executablePath = trim(System.getenv(EXEC_ENV_KEY));
        this.dbUrl = trim(dbUrl);
        this.dbUsername = trim(dbUsername);
        this.dbPassword = dbPassword == null ? "" : dbPassword;
    }

    public boolean isAvailable() {
        return !executablePath.isEmpty() && new File(executablePath).isFile();
    }

    public List<Map<String, Object>> fetchEpcRows() {
        String output = runCommand(null, "epc-select-all");
        return output == null ? null : parseTable(
            output,
            new String[]{"source_name", "sheet_name", "column_index", "cable_name", "epc_code", "sort_index"}
        );
    }

    public Map<String, Integer> fetchOrderIndexMap() {
        List<Map<String, Object>> rows = fetchEpcRows();
        if (rows == null) {
            return null;
        }
        Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        for (Map<String, Object> row : rows) {
            String key = stringValue(row.get("cable_name")) + "||" + stringValue(row.get("epc_code"));
            result.put(key, toNullableInt(row.get("sort_index")));
        }
        return result;
    }

    public Integer findSortIndex(String cableName, String epcCode) {
        String output = runCommand(null, "epc-find-sort-index", trim(cableName), trim(epcCode));
        if (output == null || output.isEmpty()) {
            return null;
        }
        return toNullableInt(output);
    }

    public boolean replaceAllMappings(String sourceName, List<Map<String, Object>> mappings) {
        List<String> lines = new ArrayList<String>();
        for (int i = 0; i < mappings.size(); i++) {
            Map<String, Object> mapping = mappings.get(i);
            String cableName = stringValue(mapping.get("cable_name"));
            String sheetName = stringValue(mapping.get("sheet_name"));
            Integer columnIndex = toNullableInt(mapping.get("column_index"));
            @SuppressWarnings("unchecked")
            List<String> epcs = (List<String>) mapping.get("epcs");
            if (epcs == null) {
                epcs = Collections.emptyList();
            }
            for (int j = 0; j < epcs.size(); j++) {
                lines.add(
                    sourceName + "\t"
                        + sheetName + "\t"
                        + nullableInt(columnIndex) + "\t"
                        + cableName + "\t"
                        + epcs.get(j) + "\t"
                        + (j + 1)
                );
            }
        }
        String output = runCommand(joinLines(lines), "epc-replace-all");
        return "OK".equals(output);
    }

    public boolean renameEpcCable(String oldName, String newName) {
        String output = runCommand(null, "epc-rename-cable", trim(oldName), trim(newName));
        return "OK".equals(output);
    }

    public Boolean hasTagData() {
        String output = runCommand(null, "tag-has-data");
        if ("1".equals(output)) {
            return Boolean.TRUE;
        }
        if ("0".equals(output)) {
            return Boolean.FALSE;
        }
        return null;
    }

    public List<Map<String, Object>> fetchAllTagsOrdered() {
        String output = runCommand(null, "tag-select-all");
        return output == null ? null : parseTable(
            output,
            new String[]{"id", "source_name", "cable_name", "epc_code", "tag_seq", "lat", "lng", "time_read"}
        );
    }

    public Map<String, Object> findTagById(long id) {
        String output = runCommand(null, "tag-find-by-id", String.valueOf(id));
        List<Map<String, Object>> rows = output == null ? null : parseTable(
            output,
            new String[]{"id", "source_name", "cable_name", "epc_code", "tag_seq", "lat", "lng", "time_read"}
        );
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    public Map<String, Object> findTagByCableAndEpc(String cableName, String epcCode) {
        String output = runCommand(null, "tag-find-by-cable-epc", trim(cableName), trim(epcCode));
        List<Map<String, Object>> rows = output == null ? null : parseTable(
            output,
            new String[]{"id", "source_name", "cable_name", "epc_code", "tag_seq", "lat", "lng", "time_read"}
        );
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    public Long nextTagId() {
        String output = runCommand(null, "tag-next-id");
        if (output == null || output.isEmpty()) {
            return null;
        }
        try {
            return Long.valueOf(Long.parseLong(output));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public boolean insertTag(long id, String sourceName, String cableName, String epcCode,
                             Integer tagSeq, double lat, double lng, String timeRead) {
        String output = runCommand(
            null,
            "tag-insert",
            String.valueOf(id),
            stringValue(sourceName),
            stringValue(cableName),
            stringValue(epcCode),
            nullableInt(tagSeq),
            String.valueOf(lat),
            String.valueOf(lng),
            stringValue(timeRead)
        );
        return "OK".equals(output);
    }

    public boolean renameTagCable(String oldName, String newName) {
        String output = runCommand(null, "tag-rename-cable", trim(oldName), trim(newName));
        return "OK".equals(output);
    }

    public boolean updateTag(long id, String epcCode, String timeRead, double lat, double lng, Integer tagSeq) {
        String output = runCommand(
            null,
            "tag-update",
            String.valueOf(id),
            stringValue(epcCode),
            stringValue(timeRead),
            String.valueOf(lat),
            String.valueOf(lng),
            nullableInt(tagSeq)
        );
        return "OK".equals(output);
    }

    private String runCommand(String stdin, String... args) {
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
            ProcessBuilder processBuilder = new ProcessBuilder(command).redirectErrorStream(true);
            Map<String, String> env = processBuilder.environment();
            env.put("DM_NATIVE_DB_URL", dbUrl);
            env.put("DM_NATIVE_DB_USERNAME", dbUsername);
            env.put("DM_NATIVE_DB_PASSWORD", dbPassword);
            process = processBuilder.start();
            if (stdin != null) {
                BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)
                );
                try {
                    writer.write(stdin);
                } finally {
                    writer.close();
                }
            } else {
                process.getOutputStream().close();
            }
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

    private List<Map<String, Object>> parseTable(String output, String[] columns) {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        String text = trim(output);
        if (text.isEmpty()) {
            return result;
        }
        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (trim(line).isEmpty()) {
                continue;
            }
            String[] values = line.split("\\t", -1);
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            for (int j = 0; j < columns.length; j++) {
                String value = j < values.length ? values[j] : "";
                row.put(columns[j], coerce(columns[j], value));
            }
            result.add(row);
        }
        return result;
    }

    private Object coerce(String column, String value) {
        if ("id".equals(column)) {
            try {
                return Long.valueOf(Long.parseLong(value));
            } catch (Exception ex) {
                return Long.valueOf(0L);
            }
        }
        if ("column_index".equals(column) || "sort_index".equals(column) || "tag_seq".equals(column)) {
            Integer parsed = toNullableInt(value);
            return parsed == null ? Integer.valueOf(0) : parsed;
        }
        if ("lat".equals(column) || "lng".equals(column)) {
            try {
                return Double.valueOf(Double.parseDouble(value));
            } catch (Exception ex) {
                return Double.valueOf(0.0d);
            }
        }
        return value;
    }

    private String joinLines(List<String> lines) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(lines.get(i));
        }
        return builder.toString();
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
        } catch (Exception ex) {
            return null;
        }
    }

    private String nullableInt(Integer value) {
        return value == null ? "" : String.valueOf(value.intValue());
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String trim(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
