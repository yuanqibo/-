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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:oa-state-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "asset-portal.oa-approval.max-execution-attempts=2"
})
class OaApprovalStateServiceTest {
    @Autowired OaApprovalStateService state;
    @Autowired ApprovalRequestRepository repository;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean ApprovedAssetRequestExecutor executor;

    @BeforeEach
    void resetState() {
        reset(executor);
        jdbc.update("DELETE FROM approval_request_record");
    }

    @Test
    void recordsPendingStatusAndCurrentOperators() {
        createOaRequest("REQ-1", "5235954");

        boolean execute = state.applyStatus("REQ-1", status("5235954", 0), List.of("王振普"));

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(item.path("status").asText()).isEqualTo("待审批");
        assertThat(item.path("currentNode").asText()).isEqualTo("OA审批中");
        assertThat(item.path("oaStatus").asInt()).isZero();
        assertThat(item.path("oaCurrentOperators").get(0).asText()).isEqualTo("王振普");
        verify(executor, never()).execute(any(), any());
    }

    @Test
    void manualArchiveConfirmationSurvivesAStaleGatewayPoll() {
        createOaRequest("REQ-1", "5235954");

        boolean first = state.applyStatus("REQ-1", status("5235954", 0), List.of(), "",
            "袁其博", "OA 流程已归档");
        assertThat(first).isTrue();
        assertThat(request("REQ-1").path("oaStatus").asInt()).isEqualTo(1);
        assertThat(request("REQ-1").path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(request("REQ-1").path("status").asText()).isEqualTo("待执行");
        assertThat(request("REQ-1").path("oaManualConfirmedBy").asText()).isEqualTo("袁其博");

        state.applyStatus("REQ-1", status("5235954", 0), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(item.path("oaStatus").asInt()).isEqualTo(1);
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("status").asText()).isEqualTo("待执行");
        assertThat(item.path("oaManualConfirmReason").asText()).isEqualTo("OA 流程已归档");
    }

    @Test
    void executesAnApprovedOaRequestOnlyOnce() {
        createOaRequest("REQ-1", "5235954");
        when(executor.supports("资产领用")).thenReturn(true);

        boolean execute = state.applyStatus("REQ-1", status("5235954", 1), List.of());
        assertThat(execute).isTrue();
        assertThat(request("REQ-1").path("status").asText()).isEqualTo("待执行");

        state.executeApproved("REQ-1");
        state.executeApproved("REQ-1");

        ObjectNode item = request("REQ-1");
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.path("status").asText()).isEqualTo("已同意");
        assertThat(item.path("currentNode").asText()).isEqualTo("已归档");
        verify(executor, times(1)).execute(any(ObjectNode.class),
            org.mockito.ArgumentMatchers.eq(ApprovedAssetRequestExecutor.Operator.oa()));
    }

    @Test
    void rejectedOaRequestNeverExecutesTheAssetCommand() {
        createOaRequest("REQ-1", "5235954");

        boolean execute = state.applyStatus("REQ-1", status("5235954", 2), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("approvalStatus").asText()).isEqualTo("REJECTED");
        assertThat(item.path("status").asText()).isEqualTo("已驳回");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SKIPPED");
        verify(executor, never()).execute(any(), any());
    }

    @Test
    void unknownOaStatusKeepsTheLocalDecisionUnchanged() {
        createOaRequest("REQ-1", "5235954");

        boolean execute = state.applyStatus("REQ-1", status("5235954", 3), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("approvalStatus").asText()).isEqualTo("UNKNOWN");
        assertThat(item.path("status").asText()).isEqualTo("待审批");
        assertThat(item.path("approvalSyncError").asText()).contains("未知值 3");
        verify(executor, never()).execute(any(), any());
    }

    @Test
    void doesNotApproveALocallyRejectedRequestWhenOaReportsApproved() {
        createOaRequest("REQ-1", "5235954");
        updateDocument("REQ-1", item -> item.put("status", "已驳回"));
        when(executor.supports("资产领用")).thenReturn(true);

        boolean execute = state.applyStatus("REQ-1", status("5235954", 1), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("status").asText()).isEqualTo("已驳回");
        assertThat(item.path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(item.path("approvalSyncError").asText()).contains("本地申请已是终态").contains("需人工核对");
        verify(executor, never()).execute(any(), any());
    }

    @Test
    void restoresTheAssetWhenOaRejectsAnAlreadyExecutedReceive() {
        createOaRequest("REQ-1", "5235954");
        updateDocument("REQ-1", item -> {
            item.put("status", "已同意");
            item.put("approvalStatus", "APPROVED");
            item.put("executionStatus", "SUCCEEDED");
        });

        boolean execute = state.applyStatus("REQ-1", status("5235954", 2), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("status").asText()).isEqualTo("已驳回");
        assertThat(item.path("approvalStatus").asText()).isEqualTo("REJECTED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("REVERTED");
        assertThat(item.path("currentNode").asText()).isEqualTo("已归档");
        assertThat(item.path("approvalSyncError").asText()).isEmpty();
        verify(executor).restoreRejectedReceive(any(ObjectNode.class),
            eq(ApprovedAssetRequestExecutor.Operator.oa()));
    }

    @Test
    void keepsTheRequestOpenForRetryWhenAssetRestorationFails() {
        createOaRequest("REQ-1", "5235954");
        updateDocument("REQ-1", item -> {
            item.put("status", "已同意");
            item.put("approvalStatus", "APPROVED");
            item.put("executionStatus", "SUCCEEDED");
        });
        doThrow(new IllegalStateException("asset changed"))
            .when(executor).restoreRejectedReceive(any(ObjectNode.class),
                eq(ApprovedAssetRequestExecutor.Operator.oa()));

        boolean execute = state.applyStatus("REQ-1", status("5235954", 2), List.of());

        ObjectNode item = request("REQ-1");
        assertThat(execute).isFalse();
        assertThat(item.path("status").asText()).isEqualTo("待执行");
        assertThat(item.path("approvalStatus").asText()).isEqualTo("REJECTED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("REVERT_FAILED");
        assertThat(item.path("currentNode").asText()).contains("等待重试");
        assertThat(item.path("approvalSyncError").asText()).contains("资产恢复失败");
    }

    @Test
    void recordsExecutionFailuresWithBackoffAndStopsAfterTheConfiguredLimit() {
        createOaRequest("REQ-1", "5235954");
        when(executor.supports("资产领用")).thenReturn(true);
        doThrow(new IllegalStateException("asset status changed")).when(executor).execute(any(), any());
        state.applyStatus("REQ-1", status("5235954", 1), List.of());

        assertThatThrownByExecution(() -> state.executeApproved("REQ-1"));
        state.recordExecutionFailure("REQ-1", new IllegalStateException("asset status changed"));
        ObjectNode first = request("REQ-1");
        assertThat(first.path("executionStatus").asText()).isEqualTo("FAILED");
        assertThat(first.path("executionAttempts").asInt()).isEqualTo(1);
        assertThat(first.path("executionNextRetryAt").asText()).isNotBlank();
        assertThat(first.path("status").asText()).isEqualTo("待执行");

        assertThatThrownByExecution(() -> state.executeApproved("REQ-1"));
        state.recordExecutionFailure("REQ-1", new IllegalStateException("asset status changed"));
        ObjectNode second = request("REQ-1");
        assertThat(second.path("executionStatus").asText()).isEqualTo("DEAD");
        assertThat(second.path("executionAttempts").asInt()).isEqualTo(2);
        assertThat(second.path("currentNode").asText()).contains("需人工处理");
    }

    @Test
    void storesTheOaIdentifiersAndTimestampsForDisplay() {
        createOaRequest("REQ-1", "5235954");

        state.applyStatus("REQ-1", status("5235954", 0), List.of(), "Access-gz-001");

        ObjectNode item = request("REQ-1");
        assertThat(item.path("oaProcessNumber").asText()).isEqualTo("Access-gz-001");
        assertThat(item.path("oaRecordId").asLong()).isEqualTo(4295443L);
        assertThat(item.path("oaCreateId").asLong()).isEqualTo(1437L);
        assertThat(item.path("oaWorkflowId").asText()).isEqualTo("602");
        assertThat(item.path("oaCreatedAt").asText()).startsWith("2026-10-26T");
        assertThat(item.path("oaUpdatedAt").asText()).startsWith("2026-10-26T");
    }

    @Test
    void isolatesOaRequestsFromTheEcpPendingQuery() {
        createOaRequest("REQ-OA", "5235954");
        ObjectNode ecp = mapper.createObjectNode();
        ecp.put("id", "REQ-ECP");
        ecp.put("type", "资产借用");
        ecp.put("status", "审批中");
        ecp.put("approvalNo", "ECP-123");
        ecp.put("bizNo", "REQ-ECP");
        ecp.put("approvalProvider", "ECP");
        repository.create(ecp);

        assertThat(repository.pendingApprovalNos(10)).containsExactly("ECP-123");
        assertThat(repository.findOaPending(10))
            .extracting(record -> record.document().path("id").asText())
            .containsExactly("REQ-OA");
    }

    private void createOaRequest(String id, String approvalNo) {
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id);
        item.put("type", "资产领用");
        item.put("status", "待审批");
        item.put("applicant", "王振普");
        item.put("applicantSubject", "subject-1");
        item.put("applicantDirectorySubject", "directory-1");
        item.put("approvalProvider", "OA");
        item.put("approvalNo", approvalNo);
        item.put("externalApprovalId", approvalNo);
        item.put("bizNo", id);
        item.put("approvalStatus", "PENDING");
        item.put("executionStatus", "PENDING");
        item.put("selfServiceRequest", true);
        item.putArray("assetIds").add("asset-1");
        repository.create(item);
    }

    private ObjectNode request(String id) {
        return repository.find(id).orElseThrow();
    }

    private void updateDocument(String id, java.util.function.Consumer<ObjectNode> change) {
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(id).orElseThrow();
        ObjectNode document = record.document().deepCopy();
        change.accept(document);
        repository.update(record, document);
    }

    private OaApprovalClient.OaStatus status(String requestId, int oaStatus) {
        return new OaApprovalClient.OaStatus(requestId, oaStatus, 1437, "602", "{}",
            4295443L, 1792993869L, 1792993869L);
    }

    private void assertThatThrownByExecution(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected execution to fail");
        } catch (IllegalStateException expected) {
            assertThat(expected.getMessage()).contains("asset status changed");
        }
    }
}
