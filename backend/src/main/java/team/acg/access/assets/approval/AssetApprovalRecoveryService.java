package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Closes local approval orders when an administrator recovers an asset from a
 * signature or approval workflow. The approval order is marked terminal before
 * the asset catalog lock is taken, both to prevent a later approval callback
 * from replaying the original operation and to preserve the approval-then-asset
 * lock order used by approval execution.
 */
@Service
public class AssetApprovalRecoveryService {
    private final ApprovalRequestRepository repository;

    public AssetApprovalRecoveryService(ApprovalRequestRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Map<String, Integer> cancelOpenForAssets(Collection<String> assetIds, String operator, String reason) {
        Set<String> requested = assetIds == null ? Set.of() : assetIds.stream()
            .filter(value -> value != null && !value.isBlank())
            .map(String::trim)
            .collect(Collectors.toUnmodifiableSet());
        if (requested.isEmpty()) return Map.of();
        List<ApprovalRequestRepository.RequestRecord> records = repository.findOpenContainingAssets(requested);
        if (records.isEmpty()) return Map.of();
        String actor = text(operator);
        if (actor.isEmpty()) actor = "管理员";
        String note = text(reason);
        if (note.isEmpty()) note = "管理员已直接处理资产";
        Instant now = Instant.now();
        Map<String, Integer> cancelledByAsset = new LinkedHashMap<>();
        for (ApprovalRequestRepository.RequestRecord record : records) {
            ObjectNode target = record.document().deepCopy();
            target.put("status", "已取消");
            target.put("currentNode", "管理员调整资产状态");
            target.put("approvalStatus", "CANCELED");
            target.put("executionStatus", "NOT_REQUIRED");
            target.put("adminCancelled", true);
            target.put("adminCancelledAt", now.toString());
            target.put("adminCancelledBy", actor);
            target.put("adminCancelledReason", note);
            target.put("decisionOperator", actor);
            target.put("decisionReason", note);
            target.put("decisionAt", now.toString());
            if ("OA".equalsIgnoreCase(text(target.path("approvalProvider").asText("")))) {
                target.put("adminCancellationNotice", "OA 审批流程需在 OA 侧撤回");
            }
            try {
                repository.update(record, target);
            } catch (IllegalStateException conflict) {
                // A reviewer decided the same request concurrently. Abort the asset
                // command so the administrator can refresh and retry instead of
                // reporting an opaque 500.
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "关联审批单状态已变化，请刷新后重试");
            }
            target.path("assetIds").forEach(value -> {
                String assetId = text(value.asText(""));
                if (requested.contains(assetId)) cancelledByAsset.merge(assetId, 1, Integer::sum);
            });
        }
        return Map.copyOf(cancelledByAsset);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
