package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class OaApprovalSubmissionService {
    private final ApprovalRequestRepository repository;

    public OaApprovalSubmissionService(ApprovalRequestRepository repository) {
        this.repository = repository;
    }

    /**
     * Persists the local request before the non-idempotent OA create call. If the
     * remote call times out, the local SUBMITTING record still identifies the attempt.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void begin(ObjectNode item) {
        item.put("submitStatus", "SUBMITTING");
        item.put("executionStatus", "PENDING");
        item.put("currentNode", "提交 OA 审批");
        repository.create(item);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ApprovalRequestRepository.RequestRecord markSubmitted(
        ObjectNode item, OaApprovalService.StartResult started) {
        String requestId = item.path("id").asText("");
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(requestId)
            .orElseThrow(() -> new IllegalStateException("OA approval submission record was not found: " + requestId));
        ObjectNode target = record.document().deepCopy();
        applySubmitted(target, started);
        ApprovalRequestRepository.RequestRecord updated = repository.update(record, target);
        item.removeAll();
        item.setAll(target);
        return updated;
    }

    /**
     * The OA create call has already succeeded, so a local write failure must not
     * discard the remote requestId. Re-read the latest version and retry once.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ApprovalRequestRepository.RequestRecord markSubmittedRecovered(
        ObjectNode item, OaApprovalService.StartResult started, RuntimeException firstError) {
        String requestId = item.path("id").asText("");
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(requestId)
            .orElseThrow(() -> new IllegalStateException("OA approval submission record was not found: " + requestId));
        ObjectNode target = record.document().deepCopy();
        applySubmitted(target, started);
        target.put("approvalSyncError", "OA 已创建审批单，但本地首次状态写入失败，已自动补偿：" + errorMessage(firstError));
        target.put("manualReviewRequired", true);
        try {
            ApprovalRequestRepository.RequestRecord updated = repository.update(record, target);
            item.removeAll();
            item.setAll(target);
            return updated;
        } catch (RuntimeException secondError) {
            secondError.addSuppressed(firstError);
            throw secondError;
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markSubmitFailed(String requestId, Throwable error) {
        ApprovalRequestRepository.RequestRecord record = repository.findForUpdate(requestId).orElse(null);
        if (record == null) return;
        ObjectNode target = record.document().deepCopy();
        target.put("submitStatus", "FAILED");
        target.put("approvalSyncError", errorMessage(error));
        target.put("oaSubmitFailedAt", Instant.now().toString());
        target.put("currentNode", "OA 提交失败，需人工核对");
        repository.update(record, target);
    }

    private String errorMessage(Throwable error) {
        String message = error == null || error.getMessage() == null ? "" : error.getMessage().trim();
        if (message.isEmpty() && error != null) message = error.getClass().getSimpleName();
        return message.length() <= 1_000 ? message : message.substring(0, 1_000);
    }

    private void applySubmitted(ObjectNode target, OaApprovalService.StartResult started) {
        target.put("approvalNo", started.requestId());
        target.put("externalApprovalId", started.requestId());
        target.put("oaUserId", started.oaUser().id());
        target.put("oaDepartmentId", started.oaUser().departmentId());
        target.put("oaRequestName", started.requestName());
        target.put("approvalStatus", "PENDING");
        target.put("submitStatus", "SUBMITTED");
        target.put("executionStatus", "PENDING");
        target.put("oaSubmittedAt", Instant.now().toString());
        target.put("currentNode", "OA审批中");
        target.remove("approvalSyncError");
    }
}
