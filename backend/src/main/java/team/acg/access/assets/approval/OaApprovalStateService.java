package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import team.acg.access.assets.asset.AssetService;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

@Service
public class OaApprovalStateService {
    private static final Set<String> TERMINAL_STATUSES = Set.of(
        "已完成", "已同意", "已拒绝", "已驳回", "已取消");
    private static final Set<String> EXECUTION_FINAL_STATUSES = Set.of(
        "SUCCEEDED", "DEAD", "NOT_REQUIRED", "REVERTED");
    private final ApprovalRequestRepository repository;
    private final ApprovedAssetRequestExecutor executor;
    private final OaApprovalProperties properties;
    private final AssetService assetService;

    public OaApprovalStateService(ApprovalRequestRepository repository, ApprovedAssetRequestExecutor executor,
                                  OaApprovalProperties properties, AssetService assetService) {
        this.repository = repository;
        this.executor = executor;
        this.properties = properties;
        this.assetService = assetService;
    }

    /**
     * Applies the polled OA status. Asset execution is deliberately left to a separate
     * transaction so a failed asset write cannot roll back the approval evidence.
     */
    @Transactional
    public boolean applyStatus(String requestId, OaApprovalClient.OaStatus status, List<String> operators) {
        return applyStatus(requestId, status, operators, "");
    }

    @Transactional
    public boolean applyStatus(String requestId, OaApprovalClient.OaStatus status, List<String> operators,
                               String processNumber) {
        ApprovalRequestRepository.RequestRecord record = lockedRequest(requestId);
        ObjectNode target = record.document().deepCopy();
        return applyStatus(record, target, status, operators, processNumber);
    }

    /**
     * Applies an operator-confirmed archived status. The confirmation fields are
     * written in the same transaction so a later stale gateway poll can keep the
     * approved state instead of flipping the request back to 待审批.
     */
    @Transactional
    public boolean applyStatus(String requestId, OaApprovalClient.OaStatus status, List<String> operators,
                               String processNumber, String manualConfirmedBy, String manualConfirmReason) {
        ApprovalRequestRepository.RequestRecord record = lockedRequest(requestId);
        ObjectNode target = record.document().deepCopy();
        if (manualConfirmedBy != null && !manualConfirmedBy.isBlank()) {
            target.put("oaManualConfirmedAt", Instant.now().toString());
            target.put("oaManualConfirmedBy", manualConfirmedBy.trim());
            target.put("oaManualConfirmReason", manualConfirmReason == null ? "" : manualConfirmReason.trim());
        }
        return applyStatus(record, target, status, operators, processNumber);
    }

    private boolean applyStatus(ApprovalRequestRepository.RequestRecord record, ObjectNode target,
                                OaApprovalClient.OaStatus status, List<String> operators, String processNumber) {
        requireOa(target);
        String externalApprovalId = text(target.path("externalApprovalId").asText(
            target.path("approvalNo").asText("")));
        if (!externalApprovalId.isEmpty() && !externalApprovalId.equals(status.requestId())) {
            throw new IllegalStateException("OA approval requestId mismatch for "
                + target.path("id").asText(""));
        }
        String executionStatus = text(target.path("executionStatus").asText(""));
        String localStatus = text(target.path("status").asText());
        // The OA message record used by the gateway is not updated when an
        // approver works from the OA client. Once an operator has explicitly
        // confirmed the archived process, a later poll that still reports the
        // stale status 0 must not put the request back into "待审批".
        boolean manuallyApproved = !text(target.path("oaManualConfirmedAt").asText("")).isEmpty();
        int appliedOaStatus = manuallyApproved && status.oaStatus() == 0 ? 1 : status.oaStatus();
        Instant now = Instant.now();
        boolean executeEligible = false;

        target.put("approvalNo", status.requestId());
        target.put("externalApprovalId", status.requestId());
        target.put("oaStatus", appliedOaStatus);
        target.put("oaSyncedAt", now.toString());
        if (!status.workflowId().isBlank()) target.put("oaWorkflowId", status.workflowId());
        if (status.recordId() > 0) target.put("oaRecordId", status.recordId());
        if (status.createId() > 0) target.put("oaCreateId", status.createId());
        if (status.createTime() > 0) target.put("oaCreatedAt", Instant.ofEpochSecond(status.createTime()).toString());
        if (status.updateTime() > 0) target.put("oaUpdatedAt", Instant.ofEpochSecond(status.updateTime()).toString());
        String processNumberValue = text(processNumber);
        if (!processNumberValue.isEmpty()) target.put("oaProcessNumber", processNumberValue);
        ArrayNode operatorArray = target.putArray("oaCurrentOperators");
        if (operators != null) operators.forEach(operatorArray::add);
        target.remove("approvalSyncError");

        if (target.path("adminCancelled").asBoolean(false)) {
            target.put("currentNode", "管理员调整资产状态");
            repository.update(record, target);
            return false;
        }

        switch (appliedOaStatus) {
            case 0 -> {
                target.put("approvalStatus", "PENDING");
                target.put("submitStatus", "SUBMITTED");
                if (!EXECUTION_FINAL_STATUSES.contains(executionStatus)
                    && (executionStatus.isEmpty() || "PENDING".equals(executionStatus))) {
                    if (!TERMINAL_STATUSES.contains(localStatus)) target.put("status", pendingStatus(target));
                    target.put("currentNode", "OA审批中");
                }
            }
            case 1 -> {
                if (Set.of("REVERTED", "REVERT_FAILED").contains(executionStatus)) {
                    target.put("approvalSyncError",
                        "OA 状态冲突：此前已驳回并恢复资产，当前又显示通过，需人工核对");
                } else if (Set.of("已拒绝", "已驳回", "已取消").contains(localStatus)) {
                    target.put("approvalSyncError", "OA 已通过，但本地申请已是终态 " + localStatus + "，需人工核对");
                } else {
                    target.put("approvalStatus", "APPROVED");
                    executeEligible = true;
                    if (!EXECUTION_FINAL_STATUSES.contains(executionStatus)
                        && (executionStatus.isEmpty() || "PENDING".equals(executionStatus))) {
                        target.put("status", "待执行");
                        target.put("currentNode", "OA审批通过，待执行");
                    }
                }
            }
            case 2 -> {
                target.put("approvalStatus", "REJECTED");
                target.put("status", rejectedStatus(target));
                target.put("currentNode", "已归档");
                if ("SUCCEEDED".equals(executionStatus) || "REVERT_FAILED".equals(executionStatus)) {
                    try {
                        executor.restoreRejectedReceive(target, ApprovedAssetRequestExecutor.Operator.oa());
                        target.put("executionStatus", "REVERTED");
                        target.put("revertedAt", now.toString());
                        target.remove("approvalSyncError");
                        target.remove("revertError");
                    } catch (Exception error) {
                        target.put("executionStatus", "REVERT_FAILED");
                        target.put("status", "待执行");
                        target.put("currentNode", "OA已驳回，资产恢复失败，等待重试");
                        target.put("approvalSyncError", "OA 已驳回，资产恢复失败：" + errorMessage(error));
                        target.put("revertError", errorMessage(error));
                    }
                } else if (!EXECUTION_FINAL_STATUSES.contains(executionStatus)) {
                    releaseApprovalReservation(target);
                    target.put("executionStatus", "SKIPPED");
                    target.remove("executionNextRetryAt");
                }
            }
            case 3 -> {
                target.put("approvalStatus", "UNKNOWN");
                target.put("approvalSyncError", "OA 审批状态为未知值 3，未执行资产命令");
            }
            default -> throw new IllegalArgumentException("Unsupported OA approval status: " + status.oaStatus());
        }
        repository.update(record, target);
        return executeEligible && shouldAttemptExecution(target, now);
    }

    @Transactional
    public void executeApproved(String requestId) {
        ApprovalRequestRepository.RequestRecord record = lockedRequest(requestId);
        ObjectNode target = record.document().deepCopy();
        requireOa(target);
        if (target.path("adminCancelled").asBoolean(false)) return;
        if (!"APPROVED".equals(text(target.path("approvalStatus").asText()))) return;
        String executionStatus = text(target.path("executionStatus").asText(""));
        if (EXECUTION_FINAL_STATUSES.contains(executionStatus)) return;
        if (!executor.supports(target.path("type").asText())) {
            target.put("executionStatus", "NOT_REQUIRED");
            target.put("status", "待执行");
            target.put("currentNode", "需普通管理员执行");
            repository.update(record, target);
            return;
        }

        executor.execute(target, ApprovedAssetRequestExecutor.Operator.oa());
        target.put("executionStatus", "SUCCEEDED");
        target.put("status", approvedStatus(target));
        target.put("currentNode", "已归档");
        target.put("approvalExecutedAt", Instant.now().toString());
        target.remove("executionError");
        target.remove("executionNextRetryAt");
        target.remove("executionFailedAt");
        repository.update(record, target);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordExecutionFailure(String requestId, Throwable error) {
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(requestId).orElse(null);
        if (record == null) return;
        ObjectNode target = record.document().deepCopy();
        String current = text(target.path("executionStatus").asText(""));
        if (EXECUTION_FINAL_STATUSES.contains(current)) return;

        int attempts = Math.max(0, target.path("executionAttempts").asInt(0)) + 1;
        boolean dead = attempts >= properties.effectiveMaxExecutionAttempts();
        target.put("executionAttempts", attempts);
        target.put("executionFailedAt", Instant.now().toString());
        target.put("executionError", errorMessage(error));
        target.put("status", "待执行");
        if (dead) {
            target.put("executionStatus", "DEAD");
            target.put("currentNode", "OA审批通过，资产执行失败，需人工处理");
            target.remove("executionNextRetryAt");
        } else {
            target.put("executionStatus", "FAILED");
            target.put("currentNode", "OA审批通过，等待重试资产执行");
            target.put("executionNextRetryAt", Instant.now()
                .plus(backoff(attempts)).toString());
        }
        repository.update(record, target);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSyncFailure(String requestId, Throwable error) {
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(requestId).orElse(null);
        if (record == null) return;
        ObjectNode target = record.document().deepCopy();
        target.put("approvalSyncError", errorMessage(error));
        target.put("oaSyncFailedAt", Instant.now().toString());
        target.put("oaSyncAttempts", Math.max(0, target.path("oaSyncAttempts").asInt(0)) + 1);
        repository.update(record, target);
    }

    private boolean shouldAttemptExecution(ObjectNode target, Instant now) {
        String executionStatus = text(target.path("executionStatus").asText(""));
        if (EXECUTION_FINAL_STATUSES.contains(executionStatus)) return false;
        String nextRetryAt = text(target.path("executionNextRetryAt").asText(""));
        if (nextRetryAt.isEmpty()) return true;
        try {
            return !Instant.parse(nextRetryAt).isAfter(now);
        } catch (Exception ignored) {
            return true;
        }
    }

    private ApprovalRequestRepository.RequestRecord lockedRequest(String requestId) {
        return repository.findForUpdate(requestId)
            .orElseThrow(() -> new IllegalArgumentException("Business request was not found: " + requestId));
    }

    private void requireOa(ObjectNode target) {
        if (!"OA".equals(text(target.path("approvalProvider").asText("")))) {
            throw new IllegalArgumentException("Business request is not an OA approval request");
        }
    }

    private void releaseApprovalReservation(ObjectNode item) {
        com.fasterxml.jackson.databind.JsonNode values = item.path("assetIds");
        if (!values.isArray() || values.isEmpty()) return;
        java.util.List<String> assetIds = new java.util.ArrayList<>();
        values.forEach(value -> {
            String id = text(value.asText(""));
            if (!id.isEmpty()) assetIds.add(id);
        });
        if (assetIds.isEmpty()) return;
        assetService.releaseApprovalReservation(assetIds, item.path("id").asText());
    }

    private String pendingStatus(ObjectNode item) {
        return item.path("selfServiceRequest").asBoolean(false) ? "待审批" : "审批中";
    }

    private String approvedStatus(ObjectNode item) {
        return item.path("selfServiceRequest").asBoolean(false) ? "已同意" : "已完成";
    }

    private String rejectedStatus(ObjectNode item) {
        return item.path("selfServiceRequest").asBoolean(false) ? "已驳回" : "已拒绝";
    }

    private Duration backoff(int attempts) {
        long seconds = Math.min(1_800L, 30L << Math.min(Math.max(attempts - 1, 0), 6));
        return Duration.ofSeconds(seconds);
    }

    private String errorMessage(Throwable error) {
        String message = error == null ? "" : text(error.getMessage());
        if (message.isEmpty() && error != null) message = error.getClass().getSimpleName();
        return message.length() <= 1_000 ? message : message.substring(0, 1_000);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
