package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import team.acg.access.assets.asset.AssetService;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Requests created before approval reservations were introduced already hold the
 * business workflow, but their assets still show as idle. This idempotent startup
 * repair adopts only untouched idle rows so existing pending orders look correct
 * immediately after deployment. Anything already assigned or reserved is skipped.
 */
@Component
public class ApprovalReservationBackfillService implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ApprovalReservationBackfillService.class);
    private static final Set<String> FINISHED_EXECUTION = Set.of(
        "SUCCEEDED", "REVERTED", "DEAD", "NOT_REQUIRED");

    private final ApprovalRequestRepository requests;
    private final AssetService assets;

    public ApprovalReservationBackfillService(ApprovalRequestRepository requests, AssetService assets) {
        this.requests = requests;
        this.assets = assets;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<ApprovalRequestRepository.RequestRecord> records;
        try {
            records = requests.findOpenAssetReservations();
        } catch (RuntimeException error) {
            log.warn("Approval reservation backfill could not read requests: {}", error.getMessage());
            return;
        }
        int reserved = 0;
        int repairedRequests = 0;
        for (ApprovalRequestRepository.RequestRecord record : records) {
            ObjectNode item = record.document();
            if (!eligible(item)) continue;
            List<String> assetIds = assetIds(item);
            if (assetIds.isEmpty()) continue;
            try {
                int count = assets.backfillApprovalReservation(assetIds,
                    item.path("id").asText(), item.path("type").asText());
                if (count > 0) {
                    reserved += count;
                    repairedRequests++;
                }
            } catch (RuntimeException error) {
                log.warn("Approval reservation backfill skipped request {}: {}",
                    item.path("id").asText(), error.getMessage());
            }
        }
        if (reserved > 0) {
            log.info("Reserved {} idle asset(s) for {} open approval request(s)",
                reserved, repairedRequests);
        }
    }

    private boolean eligible(ObjectNode item) {
        String type = item.path("type").asText("");
        if (!Set.of("资产领用", "资产借用").contains(type)) return false;
        if (item.path("adminCancelled").asBoolean(false)) return false;
        String submitStatus = item.path("submitStatus").asText("");
        if ("FAILED".equals(submitStatus)) return false;
        if (FINISHED_EXECUTION.contains(item.path("executionStatus").asText(""))) return false;
        String provider = item.path("approvalProvider").asText("");
        if ("OA".equalsIgnoreCase(provider)) {
            int oaStatus = item.path("oaStatus").asInt(-1);
            if (oaStatus == 2 || oaStatus == 3) return false;
            return "SUBMITTED".equals(submitStatus) || oaStatus == 0;
        }
        if ("ECP".equalsIgnoreCase(provider)) {
            return !item.path("approvalNo").asText("").isBlank();
        }
        return true;
    }

    private List<String> assetIds(ObjectNode item) {
        JsonNode values = item.path("assetIds");
        if (!values.isArray() || values.isEmpty()) return List.of();
        List<String> ids = new ArrayList<>();
        values.forEach(value -> {
            String id = value.asText("").trim();
            if (!id.isEmpty() && !ids.contains(id)) ids.add(id);
        });
        return List.copyOf(ids);
    }
}
