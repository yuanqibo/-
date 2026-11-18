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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:approval-workflow-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class ApprovalWorkflowIntegrationTest {
    @Autowired ApprovalRequestStateService state;
    @Autowired ApprovalCallbackRepository callbacks;
    @Autowired ApprovalRequestRepository approvalRequests;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ApprovedAssetRequestExecutor executor;

    @BeforeEach
    void resetState() {
        reset(executor);
        org.springframework.test.jdbc.JdbcTestUtils.deleteFromTables(
            jdbc, "approval_callback_event", "approval_request_record", "asset_stocktake_record",
            "consumable_record", "asset_repair_record", "asset_contract_record", "asset_disposal_record");
    }

    @Test
    void appliesApprovedStateAndExecutesTheAssetCommandOnlyOnce() throws Exception {
        createRequest("REQ-1", "APPROVAL-1", "资产领用");
        state.markExternalDecisionSubmitted("REQ-1", "approve",
            new ApprovedAssetRequestExecutor.Operator("王管理", "", "manager-1", "manager-1"), "同意");
        when(executor.supports("资产领用")).thenReturn(true);
        var detail = mapper.readTree("""
            {"approvalNo":"APPROVAL-1","bizNo":"REQ-1","instanceId":101,
             "process":{"status":"APPROVED","currentNode":{"name":"结束"}}}
            """);

        state.applyRemoteDetail(detail);
        state.applyRemoteDetail(detail);

        JsonNodeView item = request("REQ-1");
        assertThat(item.text("status")).isEqualTo("已完成");
        assertThat(item.text("approvalStatus")).isEqualTo("APPROVED");
        assertThat(item.number("instanceId")).isEqualTo(101L);
        verify(executor, times(1)).execute(
            org.mockito.ArgumentMatchers.any(ObjectNode.class),
            org.mockito.ArgumentMatchers.eq(new ApprovedAssetRequestExecutor.Operator(
                "王管理", "", "manager-1", "manager-1")));
    }

    @Test
    void mapsRejectedStateWithoutExecutingAnAssetCommand() throws Exception {
        createRequest("REQ-2", "APPROVAL-2", "资产借用");
        var detail = mapper.readTree("""
            {"approvalNo":"APPROVAL-2","bizNo":"REQ-2","process":{"status":"REJECTED"}}
            """);

        state.applyRemoteDetail(detail);

        assertThat(request("REQ-2").text("status")).isEqualTo("已拒绝");
        verify(executor, never()).execute(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void doesNotReplayAnApprovedRemoteStateAfterAdministratorCancelledTheRequest() throws Exception {
        createRequest("REQ-ADMIN-CANCEL", "APPROVAL-ADMIN-CANCEL", "资产领用");
        ApprovalRequestRepository.RequestRecord record = approvalRequests.findForUpdate("REQ-ADMIN-CANCEL").orElseThrow();
        ObjectNode cancelled = record.document().deepCopy();
        cancelled.put("status", "已取消");
        cancelled.put("executionStatus", "NOT_REQUIRED");
        cancelled.put("adminCancelled", true);
        approvalRequests.update(record, cancelled);

        var detail = mapper.readTree("""
            {"approvalNo":"APPROVAL-ADMIN-CANCEL","bizNo":"REQ-ADMIN-CANCEL",
             "process":{"status":"APPROVED","currentNode":{"name":"结束"}}}
            """);
        state.applyRemoteDetail(detail);

        assertThat(request("REQ-ADMIN-CANCEL").text("status")).isEqualTo("已取消");
        assertThat(request("REQ-ADMIN-CANCEL").text("currentNode")).isEqualTo("管理员调整资产状态");
        verify(executor, never()).execute(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void storesAndClaimsEachCallbackEventOnlyOnce() throws Exception {
        var payload = mapper.readTree("""
            {"eventId":"event-1","eventType":"APPROVAL_STATUS_CHANGED","ownerAppCode":"WLY5YG",
             "approvalNo":"APPROVAL-1","bizNo":"REQ-1"}
            """);

        assertThat(callbacks.accept("event-1", "APPROVAL-1", "REQ-1", "APPROVAL_STATUS_CHANGED", payload)).isTrue();
        assertThat(callbacks.accept("event-1", "APPROVAL-1", "REQ-1", "APPROVAL_STATUS_CHANGED", payload)).isFalse();
        var claimed = callbacks.claimBatch(10);
        assertThat(claimed).hasSize(1);
        callbacks.processed(claimed.get(0).eventId());
        assertThat(callbacks.claimBatch(10)).isEmpty();
    }

    @Test
    void restoresOnlyTheLoggedInApplicantsMissingEmailForALegacyOpenRequest() {
        ObjectNode legacy = mapper.createObjectNode();
        legacy.put("id", "REQ-LEGACY");
        legacy.put("bizNo", "REQ-LEGACY");
        legacy.put("approvalNo", "APPROVAL-LEGACY");
        legacy.put("type", "资产领用");
        legacy.put("status", "待审批");
        legacy.put("applicantSubject", "account-1");
        legacy.put("applicantDirectorySubject", "user-1");
        approvalRequests.create(legacy);

        int restored = state.captureApplicantEmail(new RequestIdentityService.Identity(
            "李雷", "lilei", "account-1", "user-1", "tenant-1", "销售部", "示例公司", Set.of("dept-1"),
            "employee", Set.of("asset:request:view"), "lilei@example.com"));

        assertThat(restored).isEqualTo(1);
        assertThat(request("REQ-LEGACY").text("applicantEmail")).isEqualTo("lilei@example.com");
    }

    private void createRequest(String id, String approvalNo, String type) {
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id);
        item.put("bizNo", id);
        item.put("approvalNo", approvalNo);
        item.put("type", type);
        item.put("status", "审批中");
        approvalRequests.create(item);
    }

    private JsonNodeView request(String id) {
        return new JsonNodeView(approvalRequests.find(id).orElseThrow());
    }

    private record JsonNodeView(com.fasterxml.jackson.databind.JsonNode value) {
        String text(String field) { return value.path(field).asText(); }
        long number(String field) { return value.path(field).asLong(); }
    }
}
