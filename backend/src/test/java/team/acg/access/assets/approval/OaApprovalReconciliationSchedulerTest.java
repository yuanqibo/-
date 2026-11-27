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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:oa-scheduler-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "asset-portal.oa-approval.enabled=true",
    "asset-portal.oa-approval.reconciliation-delay-ms=3600000",
    "asset-portal.oa-approval.reconciliation-interval-ms=3600000"
})
class OaApprovalReconciliationSchedulerTest {
    @Autowired OaApprovalReconciliationScheduler scheduler;
    @Autowired ApprovalRequestRepository repository;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean OaApprovalClient client;
    @MockitoBean ApprovedAssetRequestExecutor executor;

    @BeforeEach
    void resetState() {
        reset(client, executor);
        jdbc.update("DELETE FROM approval_request_record");
    }

    @Test
    void pollsByLocalRequestIdAndExecutesOnlyOnce() {
        createOaRequest();
        when(client.currentOperators(List.of("5235954")))
            .thenReturn(Map.of("5235954", List.of("王振普")));
        when(client.processNumbers(List.of("5235954")))
            .thenReturn(Map.of("5235954", "Access-gz-001"));
        when(client.getStatus("5235954"))
            .thenReturn(new OaApprovalClient.OaStatus("5235954", 1, 1437, "602", "{}"));
        when(executor.supports("资产领用")).thenReturn(true);

        scheduler.reconcilePendingRequests();
        scheduler.reconcilePendingRequests();

        ObjectNode item = repository.find("REQ-OA").orElseThrow();
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.path("status").asText()).isEqualTo("已同意");
        assertThat(item.path("oaCurrentOperators").get(0).asText()).isEqualTo("王振普");
        assertThat(item.path("oaProcessNumber").asText()).isEqualTo("Access-gz-001");
        verify(executor, times(1)).execute(any(ObjectNode.class),
            org.mockito.ArgumentMatchers.eq(ApprovedAssetRequestExecutor.Operator.oa()));
        verify(client, times(1)).getStatus("5235954");
    }

    @Test
    void keepsSyncingTheStatusWhenTheProcessNumberLookupIsRejected() {
        createOaRequest();
        when(client.currentOperators(List.of("5235954"))).thenReturn(Map.of());
        when(client.processNumbers(List.of("5235954")))
            .thenThrow(new IllegalStateException("OA approval HTTP 401: token required"));
        when(client.getStatus("5235954"))
            .thenReturn(new OaApprovalClient.OaStatus("5235954", 0, 1437, "602", "{}"));

        scheduler.reconcilePendingRequests();

        ObjectNode item = repository.find("REQ-OA").orElseThrow();
        assertThat(item.path("oaStatus").asInt()).isZero();
        assertThat(item.path("oaProcessNumber")).isEmpty();
        assertThat(item.path("approvalSyncError").asText()).isEmpty();
    }

    @Test
    void recordsATransportFailureWithoutChangingTheApprovalDecision() {
        createOaRequest();
        when(client.currentOperators(List.of("5235954"))).thenReturn(Map.of());
        when(client.getStatus("5235954")).thenThrow(new IllegalStateException("gateway timeout"));

        scheduler.reconcilePendingRequests();

        ObjectNode item = repository.find("REQ-OA").orElseThrow();
        assertThat(item.path("approvalSyncError").asText()).contains("gateway timeout");
        assertThat(item.path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(item.path("status").asText()).isEqualTo("待审批");
        verify(executor, never()).execute(any(), any());
    }

    @Test
    void reconcileOneRefreshesTheRequestImmediately() {
        createOaRequest();
        when(client.currentOperators(List.of("5235954"))).thenReturn(Map.of());
        when(client.processNumbers(List.of("5235954"))).thenReturn(Map.of());
        when(client.getStatus("5235954"))
            .thenReturn(new OaApprovalClient.OaStatus("5235954", 1, 1437, "602", "{}"));
        when(executor.supports("资产领用")).thenReturn(true);

        boolean executed = scheduler.reconcileOne("REQ-OA");

        ObjectNode item = repository.find("REQ-OA").orElseThrow();
        assertThat(executed).isTrue();
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void usesTheDirectOaWorkflowWhenTheGatewayStatusIsStale() {
        createOaRequest();
        when(client.currentOperators(List.of("5235954"))).thenReturn(Map.of());
        when(client.processNumbers(List.of("5235954"))).thenReturn(Map.of());
        when(client.getStatus("5235954"))
            .thenReturn(new OaApprovalClient.OaStatus("5235954", 0, 1437, "602", "{}"));
        when(client.workflowStatus("5235954", 1437L)).thenReturn(new OaApprovalClient.OaWorkflowStatus(
            "5235954", "04.结束", "5354", "03.固定资产管理员 至 04.结束",
            "2026-11-27 16:15:24", "批准", "袁其博", true, true, false));
        when(executor.supports("资产领用")).thenReturn(true);

        scheduler.reconcilePendingRequests();

        ObjectNode item = repository.find("REQ-OA").orElseThrow();
        assertThat(item.path("oaStatus").asInt()).isEqualTo(1);
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.path("status").asText()).isEqualTo("已同意");
    }

    private void createOaRequest() {
        ObjectNode item = mapper.createObjectNode();
        item.put("id", "REQ-OA");
        item.put("type", "资产领用");
        item.put("status", "待审批");
        item.put("applicant", "王振普");
        item.put("applicantSubject", "subject-1");
        item.put("applicantDirectorySubject", "directory-1");
        item.put("approvalProvider", "OA");
        item.put("approvalNo", "5235954");
        item.put("externalApprovalId", "5235954");
        item.put("bizNo", "REQ-OA");
        item.put("approvalStatus", "PENDING");
        item.put("executionStatus", "PENDING");
        item.put("selfServiceRequest", true);
        item.putArray("assetIds").add("asset-1");
        repository.create(item);
    }
}
