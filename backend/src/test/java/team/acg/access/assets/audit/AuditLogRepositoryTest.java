package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuditLogRepositoryTest {
    private final JdbcDataSource dataSource = new JdbcDataSource();
    private AuditLogRepository repository;

    @BeforeEach
    void setUp() {
        dataSource.setURL("jdbc:h2:mem:audit-log-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        repository = new AuditLogRepository(jdbc, new ObjectMapper());
        repository.initialize();
    }

    @Test
    void recordsAndFiltersEntries() {
        Instant now = Instant.parse("2026-11-18T02:00:00Z");
        repository.record(entry("log-1", now, "张三", "admin", "资产", "领用", true, 200));
        repository.record(entry("log-2", now.plusSeconds(60), "李四", "auditor", "盘点", "完成盘点", false, 500));
        repository.record(entry("log-3", now.plusSeconds(120), "王五", "admin", "系统设置", "修改系统设置", true, 200));

        assertThat(repository.count(new AuditLogRepository.Filter(null, null, null, null, null, null))).isEqualTo(3);
        assertThat(repository.count(new AuditLogRepository.Filter(null, null, "资产", null, null, null))).isEqualTo(1);
        assertThat(repository.count(new AuditLogRepository.Filter(null, null, null, "李四", null, null))).isEqualTo(1);
        assertThat(repository.count(new AuditLogRepository.Filter(null, null, null, null, "盘点", null))).isEqualTo(1);
        assertThat(repository.count(new AuditLogRepository.Filter(null, null, null, null, null, false))).isEqualTo(1);

        var page = repository.findPage(new AuditLogRepository.Filter(null, null, null, null, null, null), 1, 2);
        assertThat(page).hasSize(2);
        assertThat(page.get(0).path("operatorName").asText()).isEqualTo("王五");
        assertThat(page.get(1).path("operatorName").asText()).isEqualTo("李四");
        assertThat(page.get(0).path("detail").path("assetId").asText()).isEqualTo("A-1");
    }

    @Test
    void exposesModulesAndStats() {
        Instant now = Instant.now();
        repository.record(entry("log-1", now, "张三", "admin", "资产", "领用", true, 200));
        repository.record(entry("log-2", now, "李四", "auditor", "盘点", "完成盘点", false, 500));

        assertThat(repository.modules()).containsExactly("盘点", "资产");
        Map<String, Object> stats = repository.stats(now.minusSeconds(3600));
        assertThat(stats.get("total")).isEqualTo(2L);
        assertThat(stats.get("operators")).isEqualTo(2L);
        assertThat(stats.get("failed")).isEqualTo(1L);
    }

    @Test
    void exportsFilteredRowsInChronologicalOrder() {
        Instant now = Instant.parse("2026-11-18T02:00:00Z");
        repository.record(entry("log-2", now.plusSeconds(60), "李四", "auditor", "盘点", "完成盘点", true, 200));
        repository.record(entry("log-1", now, "张三", "admin", "资产", "领用", true, 200));

        var rows = repository.findForExport(
            new AuditLogRepository.Filter(null, null, "资产", null, null, null), 100);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("operatorName").asText()).isEqualTo("张三");
        assertThat(rows.get(0).path("detail").path("assetId").asText()).isEqualTo("A-1");
    }

    @Test
    void deletesRowsOlderThanRetentionCutoff() {
        Instant now = Instant.parse("2026-11-18T02:00:00Z");
        repository.record(entry("old", now.minusSeconds(31L * 24 * 3600), "张三", "admin", "资产", "领用", true, 200));
        repository.record(entry("recent", now.minusSeconds(29L * 24 * 3600), "李四", "admin", "资产", "领用", true, 200));

        int deleted = repository.deleteOlderThan(now.minusSeconds(30L * 24 * 3600));

        assertThat(deleted).isEqualTo(1);
        assertThat(repository.count(new AuditLogRepository.Filter(null, null, null, null, null, null))).isEqualTo(1);
    }

    private AuditLogRepository.Entry entry(String id, Instant occurredAt, String name, String role,
                                           String module, String action, boolean success, int statusCode) {
        return new AuditLogRepository.Entry(
            id, occurredAt, "sub-" + id, name + "@example.com", name, role,
            "POST", "/api/business-data/requests", module, action, "申请单", "REQ-1",
            name + " 执行了 " + action, statusCode, success, 42, "127.0.0.1", "test-agent",
            "{\"assetId\":\"A-1\"}");
    }
}
