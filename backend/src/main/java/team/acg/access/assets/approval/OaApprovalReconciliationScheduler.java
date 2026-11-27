package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class OaApprovalReconciliationScheduler {
    private static final Logger log = LoggerFactory.getLogger(OaApprovalReconciliationScheduler.class);
    private final ApprovalRequestRepository repository;
    private final OaApprovalClient client;
    private final OaApprovalStateService state;
    private final OaApprovalProperties properties;

    public OaApprovalReconciliationScheduler(ApprovalRequestRepository repository, OaApprovalClient client,
                                             OaApprovalStateService state, OaApprovalProperties properties) {
        this.repository = repository;
        this.client = client;
        this.state = state;
        this.properties = properties;
    }

    @Scheduled(initialDelayString = "${asset-portal.oa-approval.reconciliation-delay-ms:30000}",
               fixedDelayString = "${asset-portal.oa-approval.reconciliation-interval-ms:60000}")
    public void reconcilePendingRequests() {
        List<ApprovalRequestRepository.RequestRecord> records =
            repository.findOaPending(properties.effectiveBatchSize());
        if (records.isEmpty()) return;

        List<String> requestIds = records.stream()
            .map(record -> record.document().path("approvalNo").asText(""))
            .filter(value -> !value.isBlank())
            .toList();
        Map<String, List<String>> operators = Map.of();
        try {
            Map<String, List<String>> resolved = client.currentOperators(requestIds);
            if (resolved != null) operators = resolved;
        } catch (Exception error) {
            log.warn("OA current operator lookup failed: {}", error.getMessage());
        }
        Map<String, String> processNumbers = Map.of();
        try {
            Map<String, String> resolved = client.processNumbers(requestIds);
            if (resolved != null) processNumbers = resolved;
        } catch (Exception error) {
            log.warn("OA process number lookup failed: {}", error.getMessage());
        }

        for (ApprovalRequestRepository.RequestRecord record : records) {
            reconcileRecord(record.document(), operators, processNumbers, false);
        }
    }

    /**
     * Refreshes one OA request immediately. The scheduled reconciler remains the
     * normal path; this exists for operators who have just archived a process and
     * do not want to wait for the next poll.
     */
    public boolean reconcileOne(String localRequestId) {
        String id = localRequestId == null ? "" : localRequestId.trim();
        if (id.isEmpty()) throw new IllegalArgumentException("Business request id is required");
        ObjectNode document = repository.find(id)
            .orElseThrow(() -> new IllegalArgumentException("Business request was not found: " + id));
        String requestId = document.path("approvalNo").asText("").trim();
        if (requestId.isEmpty()) throw new IllegalStateException("OA approval number is missing for " + id);

        Map<String, List<String>> operators = Map.of();
        try {
            Map<String, List<String>> resolved = client.currentOperators(List.of(requestId));
            if (resolved != null) operators = resolved;
        } catch (Exception error) {
            log.warn("OA current operator lookup failed for {}: {}", requestId, error.getMessage());
        }
        Map<String, String> processNumbers = Map.of();
        try {
            Map<String, String> resolved = client.processNumbers(List.of(requestId));
            if (resolved != null) processNumbers = resolved;
        } catch (Exception error) {
            log.warn("OA process number lookup failed for {}: {}", requestId, error.getMessage());
        }
        return reconcileRecord(document, operators, processNumbers, true);
    }

    private boolean reconcileRecord(ObjectNode document,
                                    Map<String, List<String>> operators,
                                    Map<String, String> processNumbers,
                                    boolean throwOnError) {
        String localRequestId = document.path("id").asText("").trim();
        String requestId = document.path("approvalNo").asText("").trim();
        if (localRequestId.isEmpty() || requestId.isEmpty()) return false;
        try {
            OaApprovalClient.OaStatus status = client.getStatus(requestId);
            status = applyOaWorkflowStatus(document, requestId, status);
            boolean execute = state.applyStatus(localRequestId, status,
                operators.getOrDefault(requestId, List.of()),
                processNumbers.getOrDefault(requestId, ""));
            if (!execute) return false;
            try {
                state.executeApproved(localRequestId);
            } catch (Exception error) {
                state.recordExecutionFailure(localRequestId, error);
                log.error("OA approval {} passed but asset execution failed: {}", requestId, error.getMessage());
            }
            return true;
        } catch (Exception error) {
            try {
                state.recordSyncFailure(localRequestId, error);
            } catch (Exception persistenceError) {
                log.warn("Could not persist OA approval sync error for {}: {}", requestId,
                    persistenceError.getMessage());
            }
            log.warn("OA approval reconciliation failed for {}: {}", requestId, error.getMessage());
            if (!throwOnError) return false;
            throw error instanceof RuntimeException runtime ? runtime
                : new IllegalStateException(error.getMessage(), error);
        }
    }

    private OaApprovalClient.OaStatus applyOaWorkflowStatus(ObjectNode document, String requestId,
                                                            OaApprovalClient.OaStatus gatewayStatus) {
        long oaUserId = document.path("oaCreateId").asLong(gatewayStatus.createId());
        if (oaUserId <= 0) return gatewayStatus;
        try {
            OaApprovalClient.OaWorkflowStatus workflow = client.workflowStatus(requestId, oaUserId);
            if (workflow == null) return gatewayStatus;
            if (!workflow.archived() || (!workflow.approved() && !workflow.rejected())) return gatewayStatus;
            long updatedAt = workflowUpdatedAt(workflow.lastOperateTime(), gatewayStatus.updateTime());
            return new OaApprovalClient.OaStatus(requestId, workflow.approved() ? 1 : 2,
                gatewayStatus.createId(), gatewayStatus.workflowId(), gatewayStatus.messageJson(),
                gatewayStatus.recordId(), gatewayStatus.createTime(), updatedAt);
        } catch (Exception error) {
            log.warn("OA workflow status lookup failed for {}: {}", requestId, error.getMessage());
            return gatewayStatus;
        }
    }

    private static long workflowUpdatedAt(String value, long fallback) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) return fallback;
        try {
            return java.time.LocalDateTime.parse(text,
                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                .atZone(java.time.ZoneId.of("Asia/Shanghai")).toEpochSecond();
        } catch (Exception ignored) {
            return fallback;
        }
    }
}
