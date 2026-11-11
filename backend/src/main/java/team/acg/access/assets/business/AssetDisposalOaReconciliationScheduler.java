package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import team.acg.access.assets.approval.OaApprovalClient;
import team.acg.access.assets.asset.AssetService;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class AssetDisposalOaReconciliationScheduler {
    private static final Logger log = LoggerFactory.getLogger(AssetDisposalOaReconciliationScheduler.class);
    private static final String SNAPSHOT_TYPE = "disposals";

    private final BusinessDataRepository repository;
    private final OaApprovalClient client;
    private final AssetService assetService;
    private final ObjectMapper mapper;

    public AssetDisposalOaReconciliationScheduler(BusinessDataRepository repository, OaApprovalClient client,
                                                  AssetService assetService, ObjectMapper mapper) {
        this.repository = repository;
        this.client = client;
        this.assetService = assetService;
        this.mapper = mapper;
    }

    @Scheduled(initialDelayString = "${asset-portal.oa-approval.reconciliation-delay-ms:30000}",
               fixedDelayString = "${asset-portal.oa-approval.reconciliation-interval-ms:60000}")
    public void reconcilePendingDisposals() {
        BusinessDataRepository.Snapshot snapshot = repository.find(SNAPSHOT_TYPE).orElse(null);
        if (snapshot == null || !snapshot.document().isArray()) return;
        ArrayNode items = (ArrayNode) snapshot.document().deepCopy();
        List<String> requestIds = pendingRequestIds(items);
        if (requestIds.isEmpty()) return;

        Map<String, List<String>> operators = Map.of();
        try {
            operators = client.currentOperators(requestIds);
        } catch (Exception error) {
            log.warn("OA disposal operator lookup failed: {}", error.getMessage());
        }
        Map<String, String> processNumbers = Map.of();
        try {
            Map<String, String> resolved = client.processNumbers(requestIds);
            if (resolved != null) processNumbers = resolved;
        } catch (Exception error) {
            log.warn("OA disposal process number lookup failed: {}", error.getMessage());
        }

        boolean changed = false;
        for (JsonNode node : items) {
            if (!node.isObject()) continue;
            ObjectNode item = (ObjectNode) node;
            if (!"OA".equals(text(item.path("approvalProvider").asText("")))) continue;
            if (item.path("oaStatus").asInt(-1) != 0) continue;
            if (isReleased(item)) continue;
            String requestId = text(item.path("approvalNo").asText(""));
            if (requestId.isEmpty()) continue;
            changed |= reconcileItem(item, requestId, operators, processNumbers);
        }
        if (!changed) return;
        if (repository.update(SNAPSHOT_TYPE, items, snapshot.version()).isEmpty()) {
            log.warn("OA disposal reconciliation skipped because the disposal snapshot changed concurrently");
        }
    }

    /**
     * Refreshes one disposal order on demand. The scheduled reconciler remains
     * the background safety net; this method only exposes the same result to
     * the detail drawer so an operator does not have to wait for the next poll.
     */
    public boolean reconcileOne(String disposalId) {
        BusinessDataRepository.Snapshot snapshot = repository.find(SNAPSHOT_TYPE).orElse(null);
        if (snapshot == null || !snapshot.document().isArray()) {
            throw new IllegalArgumentException("Disposal order not found: " + disposalId);
        }
        ArrayNode items = (ArrayNode) snapshot.document().deepCopy();
        ObjectNode target = null;
        for (JsonNode node : items) {
            if (node.isObject() && disposalId.equals(node.path("id").asText())) {
                target = (ObjectNode) node;
                break;
            }
        }
        if (target == null) throw new IllegalArgumentException("Disposal order not found: " + disposalId);
        if (!"OA".equals(text(target.path("approvalProvider").asText("")))
            || target.path("oaStatus").asInt(-1) != 0) return false;
        if (isReleased(target)) return false;

        String requestId = text(target.path("approvalNo").asText(""));
        if (requestId.isEmpty()) return false;
        Map<String, List<String>> operators = Map.of();
        try {
            operators = client.currentOperators(List.of(requestId));
        } catch (Exception error) {
            log.warn("OA disposal operator lookup failed: {}", error.getMessage());
        }
        Map<String, String> processNumbers = Map.of();
        try {
            Map<String, String> resolved = client.processNumbers(List.of(requestId));
            if (resolved != null) processNumbers = resolved;
        } catch (Exception error) {
            log.warn("OA disposal process number lookup failed: {}", error.getMessage());
        }

        if (!reconcileItem(target, requestId, operators, processNumbers)) return false;
        if (repository.update(SNAPSHOT_TYPE, items, snapshot.version()).isEmpty()) {
            throw new IllegalStateException("处置单已被其他操作更新，请刷新后重试");
        }
        return true;
    }

    private boolean reconcileItem(ObjectNode item, String requestId,
                                  Map<String, List<String>> operators, Map<String, String> processNumbers) {
        try {
            OaApprovalClient.OaStatus status = client.getStatus(requestId);
            item.put("oaStatus", status.oaStatus());
            item.put("oaSyncedAt", Instant.now().toString());
            if (!status.workflowId().isBlank()) item.put("oaWorkflowId", status.workflowId());
            if (status.recordId() > 0) item.put("oaRecordId", status.recordId());
            ArrayNode operatorArray = item.putArray("oaCurrentOperators");
            operators.getOrDefault(requestId, List.of()).forEach(operatorArray::add);
            String processNumber = text(processNumbers.getOrDefault(requestId, ""));
            if (!processNumber.isEmpty()) item.put("oaProcessNumber", processNumber);
            item.remove("oaSyncError");

            switch (status.oaStatus()) {
                case 0 -> {
                    item.put("approvalStatus", "PENDING");
                    item.put("currentNode", "OA审批中");
                }
                case 1 -> complete(item, requestId);
                case 2 -> reject(item);
                case 3 -> {
                    item.put("approvalStatus", "UNKNOWN");
                    item.put("oaSyncError", "OA 审批状态为未知值 3，未执行处置");
                }
                default -> throw new IllegalStateException("Unsupported OA approval status: " + status.oaStatus());
            }
            return true;
        } catch (Exception error) {
            item.put("oaSyncError", errorMessage(error));
            item.put("oaSyncFailedAt", Instant.now().toString());
            log.warn("OA disposal reconciliation failed for {}: {}", requestId, error.getMessage());
            return true;
        }
    }

    private List<String> pendingRequestIds(ArrayNode items) {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode node : items) {
            if (!node.isObject()) continue;
            JsonNode item = node;
            if (!"OA".equals(text(item.path("approvalProvider").asText("")))) continue;
            if (item.path("oaStatus").asInt(-1) != 0) continue;
            if (isReleased(item)) continue;
            String requestId = text(item.path("approvalNo").asText(""));
            if (!requestId.isEmpty()) ids.add(requestId);
        }
        return List.copyOf(ids);
    }

    private boolean isReleased(JsonNode item) {
        return item.hasNonNull("releasedAt") || "RETURNED".equals(text(item.path("approvalStatus").asText("")));
    }

    private void complete(ObjectNode item, String requestId) {
        List<String> assetIds = pendingAssetIds(item);
        if (!assetIds.isEmpty()) {
            ObjectNode fields = actorFields(item, "OA审批通过");
            assetService.execute("disposal-complete", assetIds, fields);
            updateLines(item, new HashSet<>(assetIds), "已处置");
        }
        item.put("approvalStatus", "APPROVED");
        item.put("status", deriveStatus(item));
        item.put("currentNode", "已归档");
        item.put("completedAt", Instant.now().toString());
        if (text(item.path("oaProcessNumber").asText("")).isEmpty()) item.put("oaProcessNumber", requestId);
    }

    private void reject(ObjectNode item) {
        List<String> assetIds = pendingAssetIds(item);
        if (!assetIds.isEmpty()) {
            ObjectNode fields = actorFields(item, "OA审批驳回");
            assetService.execute("disposal-cancel", assetIds, fields);
            updateLines(item, new HashSet<>(assetIds), "已取消");
        }
        item.put("approvalStatus", "REJECTED");
        item.put("status", deriveStatus(item));
        item.put("currentNode", "已驳回");
        item.put("updatedAt", Instant.now().toString());
    }

    private ObjectNode actorFields(ObjectNode item, String note) {
        ObjectNode fields = mapper.createObjectNode();
        fields.put("operator", "OA审批");
        fields.put("date", LocalDate.now().toString());
        fields.put("disposalId", text(item.path("id").asText("")));
        fields.put("reason", note);
        fields.put("note", note);
        return fields;
    }

    private List<String> pendingAssetIds(ObjectNode item) {
        List<String> ids = new ArrayList<>();
        item.path("assets").forEach(line -> {
            if (line.isObject() && "待处置".equals(text(line.path("status").asText("")))) {
                String assetId = text(line.path("assetId").asText(""));
                if (!assetId.isEmpty()) ids.add(assetId);
            }
        });
        return List.copyOf(ids);
    }

    private void updateLines(ObjectNode item, Set<String> assetIds, String status) {
        item.withArray("assets").forEach(line -> {
            if (line.isObject() && assetIds.contains(text(line.path("assetId").asText("")))) {
                ((ObjectNode) line).put("status", status);
            }
        });
    }

    private String deriveStatus(ObjectNode item) {
        Set<String> statuses = new HashSet<>();
        item.path("assets").forEach(line -> statuses.add(text(line.path("status").asText(""))));
        if (statuses.equals(Set.of("已取消"))) return "已取消";
        if (statuses.equals(Set.of("已处置"))) return "已处置";
        if (statuses.contains("已取消")) return "部分取消";
        return "待处置";
    }

    private String errorMessage(Throwable error) {
        String message = error == null || error.getMessage() == null ? "" : error.getMessage().trim();
        if (message.isEmpty() && error != null) message = error.getClass().getSimpleName();
        return message.length() <= 1_000 ? message : message.substring(0, 1_000);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
