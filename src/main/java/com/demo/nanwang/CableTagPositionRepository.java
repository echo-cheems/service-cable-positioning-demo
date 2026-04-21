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
public class CableTagPositionRepository {

    private static final String TABLE_NAME = "CABLE_TAG_POSITION";

    private final JdbcTemplate jdbcTemplate;
    private final NativeDbBridge nativeDbBridge;

    public CableTagPositionRepository(ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
                                      NativeDbBridge nativeDbBridge) {
        this.jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        this.nativeDbBridge = nativeDbBridge;
    }

    public boolean isConfigured() {
        return jdbcTemplate != null && jdbcTemplate.getDataSource() != null;
    }

    public boolean hasData() {
        ensureConfigured();
        ensureSchema();
        Boolean nativeResult = nativeDbBridge.hasTagData();
        if (nativeResult != null) {
            return nativeResult.booleanValue();
        }
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + TABLE_NAME, Integer.class);
        return count != null && count.intValue() > 0;
    }

    public List<Map<String, Object>> fetchAllOrdered() {
        ensureConfigured();
        ensureSchema();
        List<Map<String, Object>> nativeRows = nativeDbBridge.fetchAllTagsOrdered();
        if (nativeRows != null) {
            return nativeRows;
        }
        return jdbcTemplate.query(
            "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT "
                + "FROM " + TABLE_NAME + " ORDER BY CABLE_NAME, TAG_SEQ, ID",
            tagRowMapper()
        );
    }

    public Map<String, Object> findById(long id) {
        ensureConfigured();
        ensureSchema();
        Map<String, Object> nativeRow = nativeDbBridge.findTagById(id);
        if (nativeRow != null) {
            return nativeRow;
        }
        List<Map<String, Object>> rows = jdbcTemplate.query(
            "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT "
                + "FROM " + TABLE_NAME + " WHERE ID = ?",
            tagRowMapper(),
            Long.valueOf(id)
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Transactional
    public void replaceAll(String sourceName, List<Map<String, Object>> rows) {
        ensureConfigured();
        ensureSchema();

        jdbcTemplate.update("DELETE FROM " + TABLE_NAME);
        Timestamp uploadedAt = new Timestamp(System.currentTimeMillis());
        long nextId = 1L;
        for (Map<String, Object> row : rows) {
            jdbcTemplate.update(
                "INSERT INTO " + TABLE_NAME
                    + " (ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Long.valueOf(nextId++),
                sourceName,
                stringValue(row.get("cable_name")),
                stringValue(row.get("epc_code")),
                integerValue(row.get("tag_seq")),
                decimalValue(row.get("lat")),
                decimalValue(row.get("lng")),
                stringValue(row.get("time_read")),
                uploadedAt
            );
        }
    }

    public Map<String, Object> findByCableAndEpc(String cableName, String epcCode) {
        ensureConfigured();
        ensureSchema();
        Map<String, Object> nativeRow = nativeDbBridge.findTagByCableAndEpc(cableName, epcCode);
        if (nativeRow != null) {
            return nativeRow;
        }
        List<Map<String, Object>> rows = jdbcTemplate.query(
            "SELECT ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT "
                + "FROM " + TABLE_NAME + " WHERE CABLE_NAME = ? AND EPC_CODE = ?",
            tagRowMapper(),
            cableName,
            epcCode
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public long nextId() {
        ensureConfigured();
        ensureSchema();
        Long nativeNextId = nativeDbBridge.nextTagId();
        if (nativeNextId != null) {
            return nativeNextId.longValue();
        }
        Long maxId = jdbcTemplate.queryForObject("SELECT COALESCE(MAX(ID), 0) FROM " + TABLE_NAME, Long.class);
        return maxId == null ? 1L : maxId.longValue() + 1L;
    }

    @Transactional
    public void insertTag(long id, String sourceName, String cableName, String epcCode,
                          Integer tagSeq, double lat, double lng, String timeRead) {
        ensureConfigured();
        ensureSchema();
        if (nativeDbBridge.insertTag(id, sourceName, cableName, epcCode, tagSeq, lat, lng, timeRead)) {
            return;
        }
        jdbcTemplate.update(
            "INSERT INTO " + TABLE_NAME
                + " (ID, SOURCE_NAME, CABLE_NAME, EPC_CODE, TAG_SEQ, LAT, LNG, TIME_READ, UPLOADED_AT)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            Long.valueOf(id),
            sourceName,
            cableName,
            epcCode,
            tagSeq,
            Double.valueOf(lat),
            Double.valueOf(lng),
            timeRead,
            new Timestamp(System.currentTimeMillis())
        );
    }

    @Transactional
    public void renameCable(String oldName, String newName) {
        ensureConfigured();
        ensureSchema();
        if (nativeDbBridge.renameTagCable(oldName, newName)) {
            return;
        }
        jdbcTemplate.update(
            "UPDATE " + TABLE_NAME + " SET CABLE_NAME = ? WHERE CABLE_NAME = ?",
            newName, oldName
        );
    }

    @Transactional
    public void updateTag(long id, String epcCode, String timeRead, double lat, double lng, Integer tagSeq) {
        ensureConfigured();
        ensureSchema();
        if (nativeDbBridge.updateTag(id, epcCode, timeRead, lat, lng, tagSeq)) {
            return;
        }
        jdbcTemplate.update(
            "UPDATE " + TABLE_NAME + " SET EPC_CODE = ?, TIME_READ = ?, LAT = ?, LNG = ?, TAG_SEQ = ? WHERE ID = ?",
            epcCode,
            timeRead,
            Double.valueOf(lat),
            Double.valueOf(lng),
            tagSeq,
            Long.valueOf(id)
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
                closeQuietly(resultSet);
                ensureColumn(metaData, "ID", "ALTER TABLE " + TABLE_NAME + " ADD ID BIGINT");
                ensureColumn(metaData, "SOURCE_NAME", "ALTER TABLE " + TABLE_NAME + " ADD SOURCE_NAME VARCHAR(255)");
                ensureColumn(metaData, "CABLE_NAME", "ALTER TABLE " + TABLE_NAME + " ADD CABLE_NAME VARCHAR(500)");
                ensureColumn(metaData, "EPC_CODE", "ALTER TABLE " + TABLE_NAME + " ADD EPC_CODE VARCHAR(255)");
                ensureColumn(metaData, "TAG_SEQ", "ALTER TABLE " + TABLE_NAME + " ADD TAG_SEQ INTEGER");
                ensureColumn(metaData, "LAT", "ALTER TABLE " + TABLE_NAME + " ADD LAT DECIMAL(18,10)");
                ensureColumn(metaData, "LNG", "ALTER TABLE " + TABLE_NAME + " ADD LNG DECIMAL(18,10)");
                ensureColumn(metaData, "TIME_READ", "ALTER TABLE " + TABLE_NAME + " ADD TIME_READ VARCHAR(64)");
                ensureColumn(metaData, "UPLOADED_AT", "ALTER TABLE " + TABLE_NAME + " ADD UPLOADED_AT TIMESTAMP");
                return;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to inspect tag position table", ex);
        } finally {
            closeQuietly(resultSet);
            closeQuietly(connection);
        }

        try {
            jdbcTemplate.execute(
                "CREATE TABLE " + TABLE_NAME + " ("
                    + "ID BIGINT, "
                    + "SOURCE_NAME VARCHAR(255), "
                    + "CABLE_NAME VARCHAR(500), "
                    + "EPC_CODE VARCHAR(255), "
                    + "TAG_SEQ INTEGER, "
                    + "LAT DECIMAL(18,10), "
                    + "LNG DECIMAL(18,10), "
                    + "TIME_READ VARCHAR(64), "
                    + "UPLOADED_AT TIMESTAMP)"
            );
        } catch (DataAccessException ex) {
            throw new IllegalStateException("Failed to create tag position table", ex);
        }
    }

    private void ensureColumn(DatabaseMetaData metaData, String columnName, String ddl) throws SQLException {
        ResultSet rs = null;
        try {
            rs = metaData.getColumns(null, null, TABLE_NAME, columnName);
            if (rs.next()) {
                return;
            }
        } finally {
            closeQuietly(rs);
        }
        jdbcTemplate.execute(ddl);
    }

    private RowMapper<Map<String, Object>> tagRowMapper() {
        return (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", Long.valueOf(rs.getLong("ID")));
            row.put("source_name", rs.getString("SOURCE_NAME"));
            row.put("cable_name", rs.getString("CABLE_NAME"));
            row.put("epc_code", rs.getString("EPC_CODE"));
            row.put("tag_seq", Integer.valueOf(rs.getInt("TAG_SEQ")));
            row.put("lat", rs.getDouble("LAT"));
            row.put("lng", rs.getDouble("LNG"));
            row.put("time_read", rs.getString("TIME_READ"));
            return row;
        };
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private Integer integerValue(Object value) {
        if (value instanceof Number) {
            return Integer.valueOf(((Number) value).intValue());
        }
        try {
            return Integer.valueOf(Integer.parseInt(String.valueOf(value)));
        } catch (Exception ex) {
            return Integer.valueOf(0);
        }
    }

    private Double decimalValue(Object value) {
        if (value instanceof Number) {
            return Double.valueOf(((Number) value).doubleValue());
        }
        try {
            return Double.valueOf(Double.parseDouble(String.valueOf(value)));
        } catch (Exception ex) {
            return Double.valueOf(0.0d);
        }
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
