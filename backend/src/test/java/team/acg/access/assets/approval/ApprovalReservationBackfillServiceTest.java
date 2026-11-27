package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:approval-backfill-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class ApprovalReservationBackfillServiceTest {
    @Autowired ApprovalReservationBackfillService backfill;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM approval_request_record");
        jdbc.update("DELETE FROM asset_record");
        jdbc.update("DELETE FROM asset_audit_log");
    }

    @Test
    void reservesIdleAssetsForAnOpenOaRequestAndStaysIdempotent() throws Exception {
        insertAsset("BACKFILL-1", "空闲");
        insertRequest("REQ-BACKFILL-1", "资产领用", "待审批", "OA", "SUBMITTED", "PENDING", "BACKFILL-1");

        backfill.run(null);

        assertThat(assetField("BACKFILL-1", "status")).isEqualTo("领用审批中");
        assertThat(assetField("BACKFILL-1", "approvalRequestId")).isEqualTo("REQ-BACKFILL-1");
        assertThat(assetField("BACKFILL-1", "approvalRequestType")).isEqualTo("资产领用");

        backfill.run(null);

        assertThat(assetField("BACKFILL-1", "status")).isEqualTo("领用审批中");
    }

    @Test
    void skipsFailedSubmissionsAssignedAssetsAndFinishedExecutions() throws Exception {
        insertAsset("BACKFILL-FAILED", "空闲");
        insertAsset("BACKFILL-DONE", "空闲");
        insertAsset("BACKFILL-ASSIGNED", "领用");
        insertRequest("REQ-FAILED", "资产领用", "待审批", "OA", "FAILED", "PENDING", "BACKFILL-FAILED");
        insertRequest("REQ-DONE", "资产领用", "待执行", "ECP", "", "SUCCEEDED", "BACKFILL-DONE");
        insertRequest("REQ-ASSIGNED", "资产领用", "审批中", "LOCAL", "", "PENDING", "BACKFILL-ASSIGNED");

        backfill.run(null);

        assertThat(assetField("BACKFILL-FAILED", "status")).isEqualTo("空闲");
        assertThat(assetField("BACKFILL-DONE", "status")).isEqualTo("空闲");
        assertThat(assetField("BACKFILL-ASSIGNED", "status")).isEqualTo("领用");
    }

    private void insertAsset(String id, String status) throws Exception {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("name", id);
        asset.put("category", "笔记本电脑");
        asset.put("type", "笔记本电脑");
        asset.put("location", "杭州公司 / 19幢1楼");
        asset.put("owner", "领用".equals(status) ? "张三" : "未分配");
        asset.put("ownerSubject", "领用".equals(status) ? "user-zhang" : "");
        asset.put("status", status);
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, status, mapper.writeValueAsString(asset), 1L, Timestamp.from(Instant.now()));
    }

    private void insertRequest(String id, String type, String status, String provider, String submitStatus,
                               String executionStatus, String assetId) throws Exception {
        ObjectNode document = mapper.createObjectNode();
        document.put("id", id);
        document.put("type", type);
        document.put("status", status);
        document.put("selfServiceRequest", true);
        document.put("approvalProvider", provider);
        document.put("submitStatus", submitStatus);
        document.put("executionStatus", executionStatus);
        document.set("assetIds", mapper.valueToTree(List.of(assetId)));
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("INSERT INTO approval_request_record (request_id, request_type, request_status, "
                + "applicant_subject, applicant_directory_subject, approval_no, biz_no, approval_provider, "
                + "execution_status, document, version, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            id, type, status, "", "", "OA".equals(provider) ? "OA-" + id : "",
            id, provider, executionStatus, mapper.writeValueAsString(document), 1L, now, now);
    }

    private String assetField(String id, String field) throws Exception {
        String document = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, id);
        return mapper.readTree(document).path(field).asText();
    }
}
