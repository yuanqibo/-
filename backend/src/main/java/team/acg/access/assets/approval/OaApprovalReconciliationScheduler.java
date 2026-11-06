package team.acg.access.assets.approval;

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
            String localRequestId = record.document().path("id").asText("").trim();
            String requestId = record.document().path("approvalNo").asText("").trim();
            if (localRequestId.isEmpty() || requestId.isEmpty()) continue;
            try {
                OaApprovalClient.OaStatus status = client.getStatus(requestId);
                boolean execute = state.applyStatus(localRequestId, status,
                    operators.getOrDefault(requestId, List.of()),
                    processNumbers.getOrDefault(requestId, ""));
                if (!execute) continue;
                try {
                    state.executeApproved(localRequestId);
                } catch (Exception error) {
                    state.recordExecutionFailure(localRequestId, error);
                    log.error("OA approval {} passed but asset execution failed: {}", requestId, error.getMessage());
                }
            } catch (Exception error) {
                try {
                    state.recordSyncFailure(localRequestId, error);
                } catch (Exception persistenceError) {
                    log.warn("Could not persist OA approval sync error for {}: {}", requestId,
                        persistenceError.getMessage());
                }
                log.warn("OA approval reconciliation failed for {}: {}", requestId, error.getMessage());
            }
        }
    }
}
