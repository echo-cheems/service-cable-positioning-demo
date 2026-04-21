package com.demo.nanwang;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Repository
public class EpcMappingRepository {

    private static final String TABLE_NAME = "CABLE_EPC_MAPPING";

    private final JdbcTemplate jdbcTemplate;
    private final NativeDbBridge nativeDbBridge;

    public EpcMappingRepository(ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
                                NativeDbBridge nativeDbBridge) {
        this.jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        this.nativeDbBridge = nativeDbBridge;
    }

    public boolean isConfigured() {
        return jdbcTemplate != null && jdbcTemplate.getDataSource() != null;
    }

    public Map<String, Object> fetchGroupedMappings() {
        ensureConfigured();
        ensureSchema();

        List<Map<String, Object>> rows = nativeDbBridge.fetchEpcRows();
        if (rows == null) {
            rows = jdbcTemplate.query(
                "SELECT SOURCE_NAME, SHEET_NAME, COLUMN_INDEX, CABLE_NAME, EPC_CODE, SORT_INDEX "
                    + "FROM " + TABLE_NAME + " "
                    + "ORDER BY CABLE_NAME, SHEET_NAME, COLUMN_INDEX, SORT_INDEX",
                mappingRowMapper()
            );
        }

        String sourceName = "";
        int totalTagCount = 0;
        Map<String, Map<String, Object>> grouped = new LinkedHashMap<String, Map<String, Object>>();
        for (Map<String, Object> row : rows) {
            if (sourceName.isEmpty()) {
                sourceName = stringValue(row.get("source_name"));
            }
            String cableName = stringValue(row.get("cable_name"));
            String groupKey = cableName + "|" + stringValue(row.get("sheet_name")) + "|" + row.get("column_index");
            Map<String, Object> group = grouped.get(groupKey);
            if (group == null) {
                group = new LinkedHashMap<String, Object>();
                group.put("cable_name", cableName);
                group.put("sheet_name", row.get("sheet_name"));
                group.put("column_index", row.get("column_index"));
                group.put("epcs", new ArrayList<String>());
                grouped.put(groupKey, group);
            }
            @SuppressWarnings("unchecked")
            List<String> epcs = (List<String>) group.get("epcs");
            epcs.add(stringValue(row.get("epc_code")));
            totalTagCount++;
        }

        List<Map<String, Object>> cables = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> group : grouped.values()) {
            @SuppressWarnings("unchecked")
            List<String> epcs = (List<String>) group.get("epcs");
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("cable_name", group.get("cable_name"));
            item.put("sheet_name", group.get("sheet_name"));
            item.put("column_index", group.get("column_index"));
            item.put("tag_count", Integer.valueOf(epcs.size()));
            item.put("epcs", epcs);
            cables.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("ok", Boolean.TRUE);
        result.put("source_name", sourceName);
        result.put("cable_count", Integer.valueOf(cables.size()));
        result.put("tag_count", Integer.valueOf(totalTagCount));
        result.put("cables", cables);
        return result;
    }

    public Map<String, Integer> fetchOrderIndexMap() {
        Map<String, Integer> nativeResult = nativeDbBridge.fetchOrderIndexMap();
        if (nativeResult != null) {
            return nativeResult;
        }
        Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        try {
            ensureConfigured();
            ensureSchema();
            jdbcTemplate.query(
                "SELECT CABLE_NAME, EPC_CODE, SORT_INDEX FROM " + TABLE_NAME,
                rs -> {
                    String cableName = rs.getString("CABLE_NAME");
                    String epcCode = rs.getString("EPC_CODE");
                    int sortIndex = rs.getInt("SORT_INDEX");
                    result.put(stringValue(cableName) + "||" + stringValue(epcCode), Integer.valueOf(sortIndex));
                }
            );
        } catch (Exception ex) {
            return Collections.emptyMap();
        }
        return result;
    }

    public Integer findSortIndex(String cableName, String epcCode) {
        Integer nativeResult = nativeDbBridge.findSortIndex(cableName, epcCode);
        if (nativeResult != null) {
            return nativeResult;
        }
        try {
            ensureConfigured();
            ensureSchema();
            List<Integer> rows = jdbcTemplate.query(
                "SELECT SORT_INDEX FROM " + TABLE_NAME + " WHERE CABLE_NAME = ? AND EPC_CODE = ?",
                (rs, rowNum) -> Integer.valueOf(rs.getInt("SORT_INDEX")),
                cableName,
                epcCode
            );
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception ex) {
            return null;
        }
    }

    @Transactional
    public void replaceAllMappings(String sourceName, List<Map<String, Object>> mappings) {
        ensureConfigured();
        ensureSchema();

        if (nativeDbBridge.replaceAllMappings(sourceName, mappings)) {
            return;
        }

        jdbcTemplate.update("DELETE FROM " + TABLE_NAME);
        Timestamp uploadedAt = new Timestamp(System.currentTimeMillis());
        for (Map<String, Object> mapping : mappings) {
            String cableName = stringValue(mapping.get("cable_name"));
            String sheetName = stringValue(mapping.get("sheet_name"));
            Integer columnIndex = (Integer) mapping.get("column_index");
            @SuppressWarnings("unchecked")
            List<String> epcs = (List<String>) mapping.get("epcs");
            if (epcs == null) {
                epcs = Collections.emptyList();
            }
            for (int i = 0; i < epcs.size(); i++) {
                jdbcTemplate.update(
                    "INSERT INTO " + TABLE_NAME
                        + " (SOURCE_NAME, SHEET_NAME, COLUMN_INDEX, CABLE_NAME, EPC_CODE, SORT_INDEX, UPLOADED_AT)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    sourceName,
                    sheetName,
                    columnIndex,
                    cableName,
                    epcs.get(i),
                    Integer.valueOf(i + 1),
                    uploadedAt
                );
            }
        }
    }

    @Transactional
    public void renameCable(String oldName, String newName) {
        ensureConfigured();
        ensureSchema();
        if (nativeDbBridge.renameEpcCable(oldName, newName)) {
            return;
        }
        jdbcTemplate.update(
            "UPDATE " + TABLE_NAME + " SET CABLE_NAME = ? WHERE CABLE_NAME = ?",
            newName, oldName
        );
    }

    private void ensureConfigured() {
        if (!isConfigured()) {
            throw new IllegalStateException("Dameng datasource is not configured");
        }
    }

    private void ensureSchema() {
        DataSource dataSource = jdbcTemplate.getDataSource();
        if (dataSource == null) {
            throw new IllegalStateException("Datasource is unavailable");
        }

        Connection connection = null;
        ResultSet resultSet = null;
        try {
            connection = dataSource.getConnection();
            DatabaseMetaData metaData = connection.getMetaData();
            resultSet = metaData.getTables(null, null, TABLE_NAME, null);
            if (resultSet.next()) {
                return;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect EPC mapping table", ex);
        } finally {
            closeQuietly(resultSet);
            closeQuietly(connection);
        }

        try {
            jdbcTemplate.execute(
                "CREATE TABLE " + TABLE_NAME + " ("
                    + "SOURCE_NAME VARCHAR(255), "
                    + "SHEET_NAME VARCHAR(128), "
                    + "COLUMN_INDEX INTEGER, "
                    + "CABLE_NAME VARCHAR(500), "
                    + "EPC_CODE VARCHAR(255), "
                    + "SORT_INDEX INTEGER, "
                    + "UPLOADED_AT TIMESTAMP)"
            );
        } catch (DataAccessException ex) {
            throw new IllegalStateException("Failed to create EPC mapping table", ex);
        }
    }

    private RowMapper<Map<String, Object>> mappingRowMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("source_name", rs.getString("SOURCE_NAME"));
            row.put("sheet_name", rs.getString("SHEET_NAME"));
            row.put("column_index", Integer.valueOf(rs.getInt("COLUMN_INDEX")));
            row.put("cable_name", rs.getString("CABLE_NAME"));
            row.put("epc_code", rs.getString("EPC_CODE"));
            row.put("sort_index", Integer.valueOf(rs.getInt("SORT_INDEX")));
            return row;
        };
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }
}
