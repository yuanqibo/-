package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

@Repository
public class LegacyAssetSyncRepository {
    private static final String SYNC_CODE = "legacy-asset";
    private final JdbcTemplate jdbc;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    LegacyAssetSyncRepository(JdbcTemplate jdbc, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void initialize() {
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_state (
              sync_code VARCHAR(64) PRIMARY KEY,
              cursor_time TIMESTAMP(3) NULL,
              updated_at TIMESTAMP(3) NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_run (
              run_id VARCHAR(36) PRIMARY KEY,
              sync_code VARCHAR(64) NOT NULL,
              window_start TIMESTAMP(3) NOT NULL,
              window_end TIMESTAMP(3) NOT NULL,
              status VARCHAR(16) NOT NULL,
              fetched_count INT NOT NULL,
              applied_count INT NOT NULL,
              failed_count INT NOT NULL,
              error_message VARCHAR(2048),
              started_at TIMESTAMP(3) NOT NULL,
              completed_at TIMESTAMP(3) NULL,
              INDEX idx_legacy_sync_run_started (sync_code, started_at)
            )
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_event (
              event_key VARCHAR(191) PRIMARY KEY,
              source_asset_id VARCHAR(64) NOT NULL,
              change_type INT NOT NULL,
              payload_hash VARCHAR(64) NOT NULL,
              run_id VARCHAR(36) NOT NULL,
              processed_at TIMESTAMP(3) NOT NULL
            )
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_run_item (
              run_item_id BIGINT AUTO_INCREMENT PRIMARY KEY,
              run_id VARCHAR(36) NOT NULL,
              source_asset_id VARCHAR(64),
              asset_code VARCHAR(128),
              asset_name VARCHAR(512),
              owner_name VARCHAR(256),
              department_name VARCHAR(256),
              asset_category VARCHAR(256),
              brand VARCHAR(256),
              model VARCHAR(512),
              serial_no VARCHAR(512),
              company_name VARCHAR(256),
              owner_company_name VARCHAR(256),
              location_name VARCHAR(256),
              asset_status VARCHAR(512),
              operation VARCHAR(32) NOT NULL,
              result VARCHAR(16) NOT NULL,
              error_message VARCHAR(2048),
              source_payload LONGTEXT,
              historical_inferred BOOLEAN NOT NULL DEFAULT FALSE,
              recorded_at TIMESTAMP(3) NOT NULL,
              INDEX idx_legacy_sync_run_item_run (run_id, run_item_id)
            )
            """);
        ensureHistoricalInferredColumn();
        backfillHistoricalRunItems();
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_dead_letter (
              dead_letter_id VARCHAR(36) PRIMARY KEY,
              event_key VARCHAR(191) NOT NULL,
              source_asset_id VARCHAR(64) NOT NULL,
              error_message VARCHAR(2048) NOT NULL,
              retry_count INT NOT NULL,
              status VARCHAR(16) NOT NULL,
              created_at TIMESTAMP(3) NOT NULL,
              updated_at TIMESTAMP(3) NOT NULL,
              INDEX idx_legacy_sync_dlq_status (status, updated_at)
            )
            """);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS legacy_asset_sync_lock (
              lock_id VARCHAR(64) PRIMARY KEY,
              owner_id VARCHAR(64) NOT NULL,
              locked_until TIMESTAMP(3) NOT NULL
            )
            """);
        recoverInterruptedRuns();
    }

    /**
     * A process stop can leave a run and its distributed lock behind. Mark the
     * abandoned run explicitly so the UI does not report a permanent RUNNING
     * state and allow the next scheduled run to acquire the lock normally.
     */
    private void recoverInterruptedRuns() {
        Instant now = Instant.now();
        jdbc.update("UPDATE legacy_asset_sync_run SET status = ?, failed_count = CASE WHEN failed_count = 0 THEN 1 ELSE failed_count END, "
                + "error_message = ?, completed_at = ? WHERE sync_code = ? AND status = ?",
            "FAILED", "同步因服务重启中断，未重复写入；下一次调度将继续", Timestamp.from(now), SYNC_CODE, "RUNNING");
        jdbc.update("UPDATE legacy_asset_sync_lock SET locked_until = ? WHERE lock_id = ? AND locked_until > ?",
            Timestamp.from(now.minusSeconds(1)), SYNC_CODE, Timestamp.from(now));
    }

    private void ensureHistoricalInferredColumn() {
        Integer columnCount = jdbc.queryForObject(
            "SELECT COUNT(*) FROM information_schema.columns "
                + "WHERE UPPER(table_name) = UPPER(?) AND UPPER(column_name) = UPPER(?)",
            Integer.class,
            "legacy_asset_sync_run_item",
            "historical_inferred"
        );
        if (columnCount == null || columnCount == 0) {
            jdbc.execute("ALTER TABLE legacy_asset_sync_run_item "
                + "ADD COLUMN historical_inferred BOOLEAN NOT NULL DEFAULT FALSE");
        }
    }

    boolean tryAcquireLock(String ownerId, Instant expiresAt) {
        Instant now = Instant.now();
        int updated = jdbc.update("UPDATE legacy_asset_sync_lock SET owner_id = ?, locked_until = ? WHERE lock_id = ? AND (locked_until < ? OR owner_id = ?)",
            ownerId, Timestamp.from(expiresAt), SYNC_CODE, Timestamp.from(now), ownerId);
        if (updated == 1) return true;
        try {
            jdbc.update("INSERT INTO legacy_asset_sync_lock (lock_id, owner_id, locked_until) VALUES (?, ?, ?)",
                SYNC_CODE, ownerId, Timestamp.from(expiresAt));
            return true;
        } catch (org.springframework.dao.DuplicateKeyException ignored) {
            return false;
        }
    }

    void releaseLock(String ownerId) {
        jdbc.update("UPDATE legacy_asset_sync_lock SET locked_until = ? WHERE lock_id = ? AND owner_id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)), SYNC_CODE, ownerId);
    }

    Optional<Instant> cursor() {
        return jdbc.query("SELECT cursor_time FROM legacy_asset_sync_state WHERE sync_code = ?",
            rs -> rs.next() && rs.getTimestamp(1) != null
                ? Optional.of(rs.getTimestamp(1).toInstant()) : Optional.empty(), SYNC_CODE);
    }

    Map<String, Object> status() {
        Map<String, Object> value = new LinkedHashMap<>();
        cursor().ifPresent(item -> value.put("cursorTime", item.toString()));
        jdbc.query("SELECT run_id, status, fetched_count, applied_count, failed_count, window_start, window_end, started_at, completed_at, error_message "
                + "FROM legacy_asset_sync_run WHERE sync_code = ? ORDER BY started_at DESC LIMIT 1",
            rs -> {
                if (!rs.next()) return;
                value.put("runId", rs.getString("run_id"));
                value.put("status", rs.getString("status"));
                value.put("fetchedCount", rs.getInt("fetched_count"));
                value.put("appliedCount", rs.getInt("applied_count"));
                value.put("failedCount", rs.getInt("failed_count"));
                value.put("windowStart", rs.getTimestamp("window_start").toInstant().toString());
                value.put("windowEnd", rs.getTimestamp("window_end").toInstant().toString());
                value.put("startedAt", rs.getTimestamp("started_at").toInstant().toString());
                if (rs.getTimestamp("completed_at") != null) value.put("completedAt", rs.getTimestamp("completed_at").toInstant().toString());
                if (rs.getString("error_message") != null) value.put("errorMessage", rs.getString("error_message"));
            }, SYNC_CODE);
        return value;
    }

    int historyCount() {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM legacy_asset_sync_run WHERE sync_code = ?", Integer.class, SYNC_CODE);
        return total == null ? 0 : total;
    }

    List<Map<String, Object>> history(int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return jdbc.query("SELECT run_id, status, fetched_count, applied_count, failed_count, window_start, window_end, started_at, completed_at, error_message "
                + "FROM legacy_asset_sync_run WHERE sync_code = ? ORDER BY started_at DESC, run_id DESC LIMIT ? OFFSET ?",
            (rs, row) -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", rs.getString("run_id"));
                item.put("status", rs.getString("status"));
                item.put("fetchedCount", rs.getInt("fetched_count"));
                item.put("appliedCount", rs.getInt("applied_count"));
                item.put("failedCount", rs.getInt("failed_count"));
                item.put("windowStart", rs.getTimestamp("window_start").toInstant().toString());
                item.put("windowEnd", rs.getTimestamp("window_end").toInstant().toString());
                item.put("startedAt", rs.getTimestamp("started_at").toInstant().toString());
                if (rs.getTimestamp("completed_at") != null) item.put("completedAt", rs.getTimestamp("completed_at").toInstant().toString());
                if (rs.getString("error_message") != null) item.put("errorMessage", rs.getString("error_message"));
                return item;
            }, SYNC_CODE, pageSize, offset);
    }

    boolean runExists(String runId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM legacy_asset_sync_run WHERE sync_code = ? AND run_id = ?",
            Integer.class, SYNC_CODE, runId);
        return count != null && count > 0;
    }

    int runItemCount(String runId) {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM legacy_asset_sync_run_item WHERE run_id = ?", Integer.class, runId);
        return total == null ? 0 : total;
    }

    List<Map<String, Object>> runItems(String runId, int page, int pageSize) {
        int offset = (page - 1) * pageSize;
        return jdbc.query("SELECT run_item_id, source_asset_id, asset_code, asset_name, owner_name, department_name, asset_category, brand, model, serial_no, "
                + "company_name, owner_company_name, location_name, asset_status, operation, result, error_message, source_payload, historical_inferred, recorded_at "
                + "FROM legacy_asset_sync_run_item WHERE run_id = ? ORDER BY run_item_id ASC LIMIT ? OFFSET ?",
            (rs, row) -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", rs.getLong("run_item_id"));
                item.put("sourceAssetId", rs.getString("source_asset_id"));
                item.put("assetCode", rs.getString("asset_code"));
                item.put("assetName", rs.getString("asset_name"));
                item.put("ownerName", rs.getString("owner_name"));
                item.put("departmentName", rs.getString("department_name"));
                item.put("assetCategory", rs.getString("asset_category"));
                item.put("brand", rs.getString("brand"));
                item.put("model", rs.getString("model"));
                item.put("serialNo", rs.getString("serial_no"));
                item.put("companyName", rs.getString("company_name"));
                item.put("ownerCompanyName", rs.getString("owner_company_name"));
                item.put("locationName", rs.getString("location_name"));
                item.put("assetStatus", rs.getString("asset_status"));
                item.put("operation", rs.getString("operation"));
                item.put("result", rs.getString("result"));
                if (rs.getString("error_message") != null) item.put("errorMessage", rs.getString("error_message"));
                if (rs.getString("source_payload") != null) item.put("sourcePayload", rs.getString("source_payload"));
                item.put("historicalInferred", rs.getBoolean("historical_inferred"));
                item.put("recordedAt", rs.getTimestamp("recorded_at").toInstant().toString());
                return item;
            }, runId, pageSize, offset);
    }

    List<Map<String, Object>> deadLetters(int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 200));
        return jdbc.query("SELECT dead_letter_id, event_key, source_asset_id, error_message, retry_count, status, created_at, updated_at "
                + "FROM legacy_asset_sync_dead_letter WHERE status <> ? ORDER BY updated_at DESC LIMIT ?",
            (rs, row) -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", rs.getString("dead_letter_id"));
                item.put("eventKey", rs.getString("event_key"));
                item.put("sourceAssetId", rs.getString("source_asset_id"));
                item.put("errorMessage", rs.getString("error_message"));
                item.put("retryCount", rs.getInt("retry_count"));
                item.put("status", rs.getString("status"));
                item.put("createdAt", rs.getTimestamp("created_at").toInstant().toString());
                item.put("updatedAt", rs.getTimestamp("updated_at").toInstant().toString());
                return item;
            }, "RESOLVED", boundedLimit);
    }

    boolean retryDeadLetter(String deadLetterId) {
        int updated = jdbc.update("UPDATE legacy_asset_sync_dead_letter SET status = ?, retry_count = retry_count + 1, updated_at = ? "
                + "WHERE dead_letter_id = ? AND status <> ?",
            "PENDING", Timestamp.from(Instant.now()), deadLetterId, "RESOLVED");
        return updated == 1;
    }

    String startRun(Instant start, Instant end) {
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO legacy_asset_sync_run (run_id, sync_code, window_start, window_end, status, fetched_count, applied_count, failed_count, started_at) VALUES (?, ?, ?, ?, ?, 0, 0, 0, ?)",
            id, SYNC_CODE, Timestamp.from(start), Timestamp.from(end), "RUNNING", Timestamp.from(now));
        return id;
    }

    boolean eventExists(String eventKey) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM legacy_asset_sync_event WHERE event_key = ?", Integer.class, eventKey);
        return count != null && count > 0;
    }

    void recordEvent(String eventKey, String sourceAssetId, int changeType, String payloadHash, String runId) {
        Instant now = Instant.now();
        jdbc.update("INSERT INTO legacy_asset_sync_event (event_key, source_asset_id, change_type, payload_hash, run_id, processed_at) VALUES (?, ?, ?, ?, ?, ?)",
            eventKey, sourceAssetId, changeType, payloadHash, runId, Timestamp.from(now));
        resolveDeadLetters(eventKey, now);
    }

    void recordRunItem(String runId, JsonNode source, String operation, String result, String assetStatus, String error) {
        recordRunItem(runId, source, operation, result, assetStatus, error, false);
    }

    void recordRunItem(String runId, JsonNode source, String operation, String result, String assetStatus, String error, boolean historicalInferred) {
        Instant now = Instant.now();
        JsonNode values = source != null && source.path("legacySourcePayload").isObject()
            ? source.path("legacySourcePayload") : source;
        jdbc.update("INSERT INTO legacy_asset_sync_run_item (run_id, source_asset_id, asset_code, asset_name, owner_name, department_name, asset_category, brand, model, serial_no, "
                + "company_name, owner_company_name, location_name, asset_status, operation, result, error_message, source_payload, historical_inferred, recorded_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            runId,
            sourceText(values, "assetId", "legacyAssetId", 64),
            sourceText(values, "assetCode", "legacyAssetCode", 128),
            sourceText(values, "assetName", "name", 512),
            sourceText(values, "employeeName", "owner", 256),
            sourceText(values, "departmentName", "department", 256),
            sourceText(values, "assetsCategoryName", "category", 256),
            sourceText(values, "brand", "brand", 256),
            sourceText(values, "model", "model", 512),
            sourceText(values, "assetSequenceNo", "sn", 512),
            sourceText(values, "useCompanyName", "company", 256),
            sourceText(values, "belongCompanyName", "ownerCompany", 256),
            sourceText(values, "placeName", "location", 256),
            truncateField(assetStatus == null || assetStatus.isBlank() ? sourceText(values, "legacyStatusDisplay", "status", 512) : assetStatus, 512),
            truncateField(operation, 32),
            truncateField(result, 16),
            error == null || error.isBlank() ? null : truncate(error),
            values == null ? null : values.toString(),
            historicalInferred,
            Timestamp.from(now));
    }

    void resolveDeadLetters(String eventKey) {
        resolveDeadLetters(eventKey, Instant.now());
    }

    private void resolveDeadLetters(String eventKey, Instant now) {
        jdbc.update("UPDATE legacy_asset_sync_dead_letter SET status = ?, updated_at = ? WHERE event_key = ? AND status <> ?",
            "RESOLVED", Timestamp.from(now), eventKey, "RESOLVED");
    }

    void recordDeadLetter(String eventKey, String sourceAssetId, String error) {
        Instant now = Instant.now();
        int updated = jdbc.update("UPDATE legacy_asset_sync_dead_letter SET error_message = ?, updated_at = ? "
                + "WHERE event_key = ? AND status <> ?",
            truncate(error), Timestamp.from(now), eventKey, "RESOLVED");
        if (updated == 1) return;
        jdbc.update("INSERT INTO legacy_asset_sync_dead_letter (dead_letter_id, event_key, source_asset_id, error_message, retry_count, status, created_at, updated_at) VALUES (?, ?, ?, ?, 0, ?, ?, ?)",
            UUID.randomUUID().toString(), eventKey, sourceAssetId, truncate(error), "PENDING", Timestamp.from(now), Timestamp.from(now));
    }

    void complete(String runId, Instant cursor, int fetched, int applied, int failed) {
        Instant now = Instant.now();
        jdbc.update("UPDATE legacy_asset_sync_run SET status = ?, fetched_count = ?, applied_count = ?, failed_count = ?, completed_at = ? WHERE run_id = ?",
            failed == 0 ? "SUCCESS" : "FAILED", fetched, applied, failed, Timestamp.from(now), runId);
        if (failed != 0) return;
        if (jdbc.update("UPDATE legacy_asset_sync_state SET cursor_time = ?, updated_at = ? WHERE sync_code = ?",
            Timestamp.from(cursor), Timestamp.from(now), SYNC_CODE) == 0) {
            jdbc.update("INSERT INTO legacy_asset_sync_state (sync_code, cursor_time, updated_at) VALUES (?, ?, ?)",
                SYNC_CODE, Timestamp.from(cursor), Timestamp.from(now));
        }
    }

    void fail(String runId, String error, int fetched, int applied, int failed) {
        jdbc.update("UPDATE legacy_asset_sync_run SET status = ?, fetched_count = ?, applied_count = ?, failed_count = ?, error_message = ?, completed_at = ? WHERE run_id = ?",
            "FAILED", fetched, applied, failed, truncate(error), Timestamp.from(Instant.now()), runId);
    }

    private String truncate(String value) {
        String text = value == null ? "Unknown error" : value;
        return text.length() <= 2_048 ? text : text.substring(0, 2_048);
    }

    private String sourceText(JsonNode source, String field, String fallbackField, int maxLength) {
        if (source == null) return "";
        String value = source.path(field).asText("");
        if (value.isBlank() && fallbackField != null) value = source.path(fallbackField).asText("");
        return truncateField(value, maxLength);
    }

    private String truncateField(String value, int maxLength) {
        String text = value == null ? "" : value.trim();
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    /** Populate detail rows for runs created before per-asset audit logging existed. */
    private void backfillHistoricalRunItems() {
        List<String> runIds = jdbc.query("SELECT r.run_id FROM legacy_asset_sync_run r "
                + "WHERE r.sync_code = ? AND r.status <> 'RUNNING' "
                + "AND r.fetched_count > 0 AND NOT EXISTS (SELECT 1 FROM legacy_asset_sync_run_item i WHERE i.run_id = r.run_id) "
                + "ORDER BY r.started_at", (rs, row) -> rs.getString(1), SYNC_CODE);
        if (runIds.isEmpty()) return;
        List<JsonNode> assets = jdbc.query("SELECT document FROM asset_record", (rs, row) -> read(rs.getString(1)));
        String sql = "INSERT INTO legacy_asset_sync_run_item (run_id, source_asset_id, asset_code, asset_name, owner_name, department_name, asset_category, brand, model, serial_no, "
            + "company_name, owner_company_name, location_name, asset_status, operation, result, error_message, source_payload, historical_inferred, recorded_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.execute((Connection connection) -> {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                int pending = 0;
                for (String runId : runIds) {
                    Integer fetchedCount = jdbc.queryForObject(
                        "SELECT fetched_count FROM legacy_asset_sync_run WHERE run_id = ?",
                        Integer.class,
                        runId
                    );
                    Set<String> eventAssetIds = new HashSet<>(jdbc.query(
                        "SELECT DISTINCT source_asset_id FROM legacy_asset_sync_event WHERE run_id = ?",
                        (rs, row) -> rs.getString(1), runId));
                    // A run without events is only safe to infer when it was a full snapshot.
                    // Small event batches created before audit logging must remain explicitly empty.
                    boolean fullSnapshot = fetchedCount != null && fetchedCount >= assets.size();
                    if (eventAssetIds.isEmpty() && !fullSnapshot) continue;
                    for (JsonNode asset : assets) {
                        if (!"bear-rental-ams".equals(asset.path("sourceSystem").asText())) continue;
                        String sourceId = asset.path("legacyAssetId").asText("");
                        if (!eventAssetIds.isEmpty() && !eventAssetIds.contains(sourceId)) continue;
                        Object[] values = runItemParameters(runId, asset, "UPSERT", "WRITTEN", "", null, true);
                        for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
                        statement.addBatch();
                        pending++;
                        if (pending >= 500) {
                            statement.executeBatch();
                            connection.commit();
                            pending = 0;
                        }
                    }
                }
                if (pending > 0) {
                    statement.executeBatch();
                    connection.commit();
                }
            } catch (Exception error) {
                connection.rollback();
                throw error;
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
            return null;
        });
    }

    private Object[] runItemParameters(String runId, JsonNode source, String operation, String result,
                                       String assetStatus, String error, boolean historicalInferred) {
        Instant now = Instant.now();
        JsonNode values = source != null && source.path("legacySourcePayload").isObject()
            ? source.path("legacySourcePayload") : source;
        return new Object[]{
            runId,
            sourceText(values, "assetId", "legacyAssetId", 64),
            sourceText(values, "assetCode", "legacyAssetCode", 128),
            sourceText(values, "assetName", "name", 512),
            sourceText(values, "employeeName", "owner", 256),
            sourceText(values, "departmentName", "department", 256),
            sourceText(values, "assetsCategoryName", "category", 256),
            sourceText(values, "brand", "brand", 256),
            sourceText(values, "model", "model", 512),
            sourceText(values, "assetSequenceNo", "sn", 512),
            sourceText(values, "useCompanyName", "company", 256),
            sourceText(values, "belongCompanyName", "ownerCompany", 256),
            sourceText(values, "placeName", "location", 256),
            truncateField(assetStatus == null || assetStatus.isBlank() ? sourceText(values, "legacyStatusDisplay", "status", 512) : assetStatus, 512),
            truncateField(operation, 32),
            truncateField(result, 16),
            error == null || error.isBlank() ? null : truncate(error),
            values == null ? null : values.toString(),
            historicalInferred,
            Timestamp.from(now)
        };
    }

    private JsonNode read(String value) {
        try {
            return mapper.readTree(value);
        } catch (Exception error) {
            throw new IllegalStateException("Asset document is invalid", error);
        }
    }
}
