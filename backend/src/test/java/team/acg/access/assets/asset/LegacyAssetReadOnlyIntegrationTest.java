package team.acg.access.assets.asset;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:legacy-read-only-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "asset-portal.legacy-asset-sync.enabled=true",
    "asset-portal.legacy-asset-sync.read-only=true"
})
class LegacyAssetReadOnlyIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test
    void blocksNewAssetWritesWhileLegacyAmsIsAuthoritative() throws Exception {
        mvc.perform(post("/api/assets")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"item":{"id":"PC-001","name":"开发电脑","category":"电脑","location":"总部"}}
                    """))
            .andExpect(status().isLocked());
    }

    @Test
    void blocksLifecycleCommandsWhileLegacyAmsIsAuthoritative() throws Exception {
        mvc.perform(post("/api/assets/commands/receive")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"assetIds":["PC-001"],"fields":{"receiver":"李雷"}}
                    """))
            .andExpect(status().isLocked());
    }

    @Test
    void exposesOperationalStatusAndAllowsDeadLetterRetry() throws Exception {
        mvc.perform(get("/api/system/legacy-asset-sync/status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sourceOfTruth").value("legacy-ams"))
            .andExpect(jsonPath("$.readOnly").value(true))
            .andExpect(jsonPath("$.schedule").value("0 0/30 * * * *"))
            .andExpect(jsonPath("$.timeZone").value("Asia/Shanghai"));

        Instant completedAt = Instant.now();
        jdbc.update("INSERT INTO legacy_asset_sync_run (run_id, sync_code, window_start, window_end, status, fetched_count, applied_count, failed_count, error_message, started_at, completed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "run-001", "legacy-asset", Timestamp.from(completedAt.minusSeconds(600)), Timestamp.from(completedAt.minusSeconds(300)),
            "SUCCESS", 12, 11, 0, null, Timestamp.from(completedAt.minusSeconds(300)), Timestamp.from(completedAt));

        mvc.perform(get("/api/system/legacy-asset-sync/history").param("page", "1").param("pageSize", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(10))
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value("run-001"))
            .andExpect(jsonPath("$.items[0].status").value("SUCCESS"))
            .andExpect(jsonPath("$.items[0].fetchedCount").value(12))
            .andExpect(jsonPath("$.items[0].appliedCount").value(11));

        jdbc.update("INSERT INTO legacy_asset_sync_run_item (run_id, source_asset_id, asset_code, asset_name, owner_name, department_name, asset_category, brand, model, serial_no, company_name, owner_company_name, location_name, asset_status, operation, result, error_message, source_payload, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "run-001", "7", "PC-007", "研发笔记本", "张三", "研发部", "笔记本", "Lenovo", "ThinkBook 14+", "SN-007", "Access", "Access", "上海办公室", "领用", "UPSERT", "WRITTEN", null, "{\"assetId\":7,\"employeeName\":\"张三\"}", Timestamp.from(completedAt));

        mvc.perform(get("/api/system/legacy-asset-sync/history/{runId}/items", "run-001").param("page", "1").param("pageSize", "20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.page").value(1))
            .andExpect(jsonPath("$.pageSize").value(20))
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].assetCode").value("PC-007"))
            .andExpect(jsonPath("$.items[0].assetName").value("研发笔记本"))
            .andExpect(jsonPath("$.items[0].ownerName").value("张三"))
            .andExpect(jsonPath("$.items[0].assetStatus").value("领用"))
            .andExpect(jsonPath("$.items[0].result").value("WRITTEN"))
            .andExpect(jsonPath("$.items[0].sourcePayload").value("{\"assetId\":7,\"employeeName\":\"张三\"}"));

        mvc.perform(get("/api/system/legacy-asset-sync/history/{runId}/items", "missing-run"))
            .andExpect(status().isNotFound());

        String id = "dlq-001";
        Instant now = Instant.now();
        jdbc.update("INSERT INTO legacy_asset_sync_dead_letter (dead_letter_id, event_key, source_asset_id, error_message, retry_count, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            id, "7:1:hash", "7", "temporary failure", 0, "PENDING", Timestamp.from(now), Timestamp.from(now));

        mvc.perform(get("/api/system/legacy-asset-sync/dead-letters"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].id").value(id));
        mvc.perform(post("/api/system/legacy-asset-sync/dead-letters/{id}/retry", id))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.retried").value(true));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
            "SELECT retry_count FROM legacy_asset_sync_dead_letter WHERE dead_letter_id = ?", Integer.class, id))
            .isEqualTo(1);
    }
}
