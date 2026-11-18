package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Repository
public class AuditLogRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public AuditLogRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @PostConstruct
    void initialize() {
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS portal_audit_log (
              log_id VARCHAR(36) PRIMARY KEY,
              occurred_at TIMESTAMP(3) NOT NULL,
              operator_subject VARCHAR(191) NOT NULL,
              operator_account VARCHAR(191) NOT NULL,
              operator_name VARCHAR(191) NOT NULL,
              operator_role VARCHAR(64) NOT NULL,
              http_method VARCHAR(16) NOT NULL,
              request_path VARCHAR(512) NOT NULL,
              module VARCHAR(64) NOT NULL,
              action VARCHAR(128) NOT NULL,
              target_type VARCHAR(64) NOT NULL,
              target_id VARCHAR(191) NOT NULL,
              summary VARCHAR(512) NOT NULL,
              status_code INT NOT NULL,
              success BOOLEAN NOT NULL,
              duration_ms BIGINT NOT NULL,
              client_ip VARCHAR(64) NOT NULL,
              user_agent VARCHAR(512) NOT NULL,
              detail LONGTEXT,
              INDEX idx_portal_audit_occurred (occurred_at),
              INDEX idx_portal_audit_operator (operator_subject),
              INDEX idx_portal_audit_module (module)
            )
            """);
    }

    public void record(Entry entry) {
        jdbc.update("INSERT INTO portal_audit_log (log_id, occurred_at, operator_subject, operator_account, "
                + "operator_name, operator_role, http_method, request_path, module, action, target_type, target_id, "
                + "summary, status_code, success, duration_ms, client_ip, user_agent, detail) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            entry.logId(), Timestamp.from(entry.occurredAt()), entry.operatorSubject(), entry.operatorAccount(),
            entry.operatorName(), entry.operatorRole(), entry.httpMethod(), entry.requestPath(), entry.module(),
            entry.action(), entry.targetType(), entry.targetId(), entry.summary(), entry.statusCode(), entry.success(),
            entry.durationMs(), entry.clientIp(), entry.userAgent(), entry.detail());
    }

    public List<ObjectNode> findPage(Filter filter, int page, int size) {
        Where where = where(filter);
        List<Object> arguments = new ArrayList<>(where.arguments());
        arguments.add(size);
        arguments.add((page - 1) * size);
        return jdbc.query("SELECT log_id, occurred_at, operator_subject, operator_account, operator_name, "
                + "operator_role, http_method, request_path, module, action, target_type, target_id, summary, "
                + "status_code, success, duration_ms, client_ip, user_agent, detail FROM portal_audit_log"
                + where.sql() + " ORDER BY occurred_at DESC, log_id DESC LIMIT ? OFFSET ?",
            this::mapRow, arguments.toArray());
    }

    public List<ObjectNode> findForExport(Filter filter, int limit) {
        Where where = where(filter);
        List<Object> arguments = new ArrayList<>(where.arguments());
        arguments.add(limit);
        return jdbc.query("SELECT log_id, occurred_at, operator_subject, operator_account, operator_name, "
                + "operator_role, http_method, request_path, module, action, target_type, target_id, summary, "
                + "status_code, success, duration_ms, client_ip, user_agent, detail FROM portal_audit_log"
                + where.sql() + " ORDER BY occurred_at ASC, log_id ASC LIMIT ?",
            this::mapRow, arguments.toArray());
    }

    public long count(Filter filter) {
        Where where = where(filter);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM portal_audit_log" + where.sql(),
            Long.class, where.arguments().toArray());
        return total == null ? 0 : total;
    }

    public Map<String, Object> stats(Instant since) {
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM portal_audit_log WHERE occurred_at >= ?",
            Long.class, Timestamp.from(since));
        Long operators = jdbc.queryForObject("SELECT COUNT(DISTINCT operator_subject) FROM portal_audit_log "
            + "WHERE occurred_at >= ? AND operator_subject <> ''", Long.class, Timestamp.from(since));
        Long failed = jdbc.queryForObject("SELECT COUNT(*) FROM portal_audit_log "
            + "WHERE occurred_at >= ? AND success = FALSE", Long.class, Timestamp.from(since));
        return Map.of(
            "since", since.toString(),
            "total", total == null ? 0 : total,
            "operators", operators == null ? 0 : operators,
            "failed", failed == null ? 0 : failed
        );
    }

    public List<String> modules() {
        return jdbc.queryForList("SELECT DISTINCT module FROM portal_audit_log ORDER BY module", String.class);
    }

    public int deleteOlderThan(Instant cutoff) {
        return jdbc.update("DELETE FROM portal_audit_log WHERE occurred_at < ?", Timestamp.from(cutoff));
    }

    private ObjectNode mapRow(ResultSet rs, int row) throws SQLException {
        ObjectNode view = mapper.createObjectNode();
        view.put("id", rs.getString("log_id"));
        view.put("occurredAt", rs.getTimestamp("occurred_at").toInstant().toString());
        view.put("operatorSubject", rs.getString("operator_subject"));
        view.put("operatorAccount", rs.getString("operator_account"));
        view.put("operatorName", rs.getString("operator_name"));
        view.put("operatorRole", rs.getString("operator_role"));
        view.put("httpMethod", rs.getString("http_method"));
        view.put("requestPath", rs.getString("request_path"));
        view.put("module", rs.getString("module"));
        view.put("action", rs.getString("action"));
        view.put("targetType", rs.getString("target_type"));
        view.put("targetId", rs.getString("target_id"));
        view.put("summary", rs.getString("summary"));
        view.put("statusCode", rs.getInt("status_code"));
        view.put("success", rs.getBoolean("success"));
        view.put("durationMs", rs.getLong("duration_ms"));
        view.put("clientIp", rs.getString("client_ip"));
        view.put("userAgent", rs.getString("user_agent"));
        String detail = rs.getString("detail");
        if (detail != null && !detail.isBlank()) {
            try {
                view.set("detail", mapper.readTree(detail));
            } catch (Exception ignored) {
                view.put("detail", detail);
            }
        } else {
            view.putNull("detail");
        }
        return view;
    }

    private Where where(Filter filter) {
        List<String> clauses = new ArrayList<>();
        List<Object> arguments = new ArrayList<>();
        if (filter.from() != null) {
            clauses.add("occurred_at >= ?");
            arguments.add(Timestamp.from(filter.from()));
        }
        if (filter.to() != null) {
            clauses.add("occurred_at <= ?");
            arguments.add(Timestamp.from(filter.to()));
        }
        if (!text(filter.module()).isEmpty()) {
            clauses.add("module = ?");
            arguments.add(text(filter.module()));
        }
        if (!text(filter.operator()).isEmpty()) {
            String like = "%" + escapeLike(text(filter.operator())) + "%";
            clauses.add("(operator_name LIKE ? OR operator_account LIKE ? OR operator_subject LIKE ?)");
            arguments.add(like);
            arguments.add(like);
            arguments.add(like);
        }
        if (!text(filter.keyword()).isEmpty()) {
            String like = "%" + escapeLike(text(filter.keyword())) + "%";
            clauses.add("(summary LIKE ? OR target_id LIKE ? OR request_path LIKE ?)");
            arguments.add(like);
            arguments.add(like);
            arguments.add(like);
        }
        if (filter.success() != null) {
            clauses.add("success = ?");
            arguments.add(filter.success());
        }
        return new Where(clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses), arguments);
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record Entry(String logId, Instant occurredAt, String operatorSubject, String operatorAccount,
                        String operatorName, String operatorRole, String httpMethod, String requestPath,
                        String module, String action, String targetType, String targetId, String summary,
                        int statusCode, boolean success, long durationMs, String clientIp, String userAgent,
                        String detail) {}

    public record Filter(Instant from, Instant to, String module, String operator, String keyword, Boolean success) {}

    private record Where(String sql, List<Object> arguments) {}
}
