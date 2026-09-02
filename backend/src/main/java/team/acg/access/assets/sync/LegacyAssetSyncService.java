package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import team.acg.access.assets.asset.AssetRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
@ConditionalOnProperty(prefix = "asset-portal.legacy-asset-sync", name = "enabled", havingValue = "true")
public class LegacyAssetSyncService {
    private static final String SOURCE_SYSTEM = "bear-rental-ams";
    private final LegacyAmsClient client;
    private final LegacyAssetSyncProperties properties;
    private final LegacyAssetSyncRepository sync;
    private final LegacyAssetSyncWriter writer;
    private final ObjectMapper mapper;
    private final AssetRepository assets;
    private final AtomicBoolean running = new AtomicBoolean();
    private final String ownerId = UUID.randomUUID().toString();

    LegacyAssetSyncService(LegacyAmsClient client, LegacyAssetSyncProperties properties,
                           LegacyAssetSyncRepository sync, LegacyAssetSyncWriter writer,
                           ObjectMapper mapper, AssetRepository assets) {
        this.client = client;
        this.properties = properties;
        this.sync = sync;
        this.writer = writer;
        this.mapper = mapper;
        this.assets = assets;
    }

    void run() {
        run(false);
    }

    /** Re-reads every source asset after a mapping change without resetting the incremental cursor. */
    void runFullSnapshot() {
        run(true);
    }

    private void run(boolean fullSnapshot) {
        if (!running.compareAndSet(false, true)) return;
        if (!sync.tryAcquireLock(ownerId, Instant.now().plusSeconds(21_600))) {
            running.set(false);
            return;
        }
        try {
            assets.lockForWrite();
            assets.backfillLegacyAssetCodes(SOURCE_SYSTEM, Instant.now());
            Instant end = Instant.now().minus(properties.getSafetyDelay());
            if (fullSnapshot) {
                bootstrap(end, true);
                return;
            }
            Instant cursor = sync.cursor().orElse(properties.getInitialCursor());
            if (cursor == null) {
                if (!properties.isBootstrapEnabled()) {
                    throw new IllegalStateException("Legacy asset sync initial cursor is not configured");
                }
                bootstrap(end, false);
                return;
            }
            Instant start = cursor.minus(properties.getOverlap());
            String runId = sync.startRun(start, end);
            int fetched = 0;
            int applied = 0;
            int failed = 0;
            try {
                JsonNode changes = client.queryAssetChanges(start, end);
                for (JsonNode change : changes) {
                    fetched++;
                    String sourceId = change.path("assetId").asText("");
                    int changeType = change.path("changeType").asInt(0);
                    if (sourceId.isBlank() || changeType < 1 || changeType > 3) {
                        sync.recordRunItem(runId, change, operation(changeType), "SKIPPED", writer.displayStatus(change),
                            "源变更数据缺少有效的资产 ID 或变更类型");
                        continue;
                    }
                    String eventBaseKey = sourceId + ":" + changeType;
                    String eventKey = eventBaseKey;
                    JsonNode source = change;
                    try {
                        long sourceAssetId = Long.parseLong(sourceId);
                        assets.lockForWrite();
                        JsonNode detail = changeType == 3 ? null : client.queryAssetSnapshot(sourceAssetId);
                        source = detail == null ? change : detail;
                        String hash = hash(source);
                        eventKey = sourceId + ":" + changeType + ":" + hash;
                        if (sync.eventExists(eventKey)) {
                            sync.resolveDeadLetters(eventBaseKey);
                            sync.recordRunItem(runId, source, operation(changeType), "SKIPPED", status(changeType, source), null);
                            continue;
                        }
                        if (changeType == 3) writer.markDeleted(sourceAssetId, change.path("assetCode").asText(""), end);
                        else writer.upsert(detail, end);
                        sync.recordRunItem(runId, source, operation(changeType), "WRITTEN", status(changeType, source), null);
                        sync.recordEvent(eventKey, sourceId, changeType, hash, runId);
                        sync.resolveDeadLetters(eventBaseKey);
                        applied++;
                    } catch (RuntimeException error) {
                        failed++;
                        sync.recordRunItem(runId, source, operation(changeType), "FAILED", status(changeType, source), error.getMessage());
                        sync.recordDeadLetter(eventBaseKey, sourceId, error.getMessage());
                    }
                }
                if (failed == 0 && properties.isOwnerStatusRefreshEnabled()) {
                    OwnerStatusRefresh refresh = refreshOffboardedOwners(end, runId);
                    fetched += refresh.fetched();
                    applied += refresh.applied();
                }
                if (failed == 0) {
                    assets.lockForWrite();
                    assets.removeAssetsOutsideSource(SOURCE_SYSTEM);
                }
                sync.complete(runId, end, fetched, applied, failed);
            } catch (RuntimeException error) {
                sync.fail(runId, error.getMessage(), fetched, applied, failed + 1);
                throw error;
            }
        } finally {
            sync.releaseLock(ownerId);
            running.set(false);
        }
    }

    /**
     * AMS personnel status changes are not guaranteed to appear in
     * queryAssetChange. Re-read the paged asset index and apply only rows whose
     * current owner is explicitly marked as offboarded. The hash-keyed event
     * prevents the same row from being written and audited on every run.
     */
    private OwnerStatusRefresh refreshOffboardedOwners(Instant syncedAt, String runId) {
        int fetched = 0;
        int applied = 0;
        Set<String> seenAssetIds = new LinkedHashSet<>();
        for (int page = 1; ; page++) {
            JsonNode result = client.pageOffboardedAssets(page, Math.max(1, Math.min(properties.getPageSize(), 500)));
            JsonNode items = result == null ? null : result.path("list");
            if (items == null || !items.isArray()) {
                throw new IllegalStateException("Legacy AMS pageAsset response has no list");
            }
            for (JsonNode summary : items) {
                fetched++;
                String sourceId = summary.path("assetId").asText("").trim();
                if (sourceId.isBlank() || !seenAssetIds.add(sourceId)) {
                    throw new IllegalStateException("Legacy AMS pageAsset owner-status snapshot contains duplicate or invalid asset IDs");
                }
                if (!isOffboardedOwner(summary)) continue;
                String eventBaseKey = "owner-status:" + sourceId;
                String hash = hash(summary);
                String eventKey = eventBaseKey + ":" + hash;
                if (sync.eventExists(eventKey)) {
                    sync.resolveDeadLetters(eventBaseKey);
                    // Keep unchanged offboarded assets visible in this run's
                    // details without rewriting the asset or creating a new event.
                    sync.recordRunItem(runId, summary, "OWNER_STATUS_REFRESH", "SKIPPED",
                        writer.displayStatus(summary), null);
                    continue;
                }
                try {
                    assets.lockForWrite();
                    writer.upsert(summary, syncedAt);
                    sync.recordRunItem(runId, summary, "OWNER_STATUS_REFRESH", "WRITTEN",
                        writer.displayStatus(summary), null);
                    sync.recordEvent(eventKey, sourceId, 1, hash, runId);
                    sync.resolveDeadLetters(eventBaseKey);
                    applied++;
                } catch (RuntimeException error) {
                    sync.recordRunItem(runId, summary, "OWNER_STATUS_REFRESH", "FAILED",
                        writer.displayStatus(summary), error.getMessage());
                    sync.recordDeadLetter(eventBaseKey, sourceId, error.getMessage());
                    throw error;
                }
            }
            if (!result.path("hasNextPage").asBoolean(false)) break;
        }
        return new OwnerStatusRefresh(fetched, applied);
    }

    private boolean isOffboardedOwner(JsonNode source) {
        return source.path("jobStatus").asInt(0) == 2
            && !source.path("employeeName").asText("").trim().isBlank();
    }

    private void bootstrap(Instant syncedAt, boolean forceApply) {
        String runId = sync.startRun(syncedAt, syncedAt);
        int fetched = 0;
        int applied = 0;
        int failed = 0;
        Set<String> snapshotAssetIds = new LinkedHashSet<>();
        try {
            List<JsonNode> snapshot = new ArrayList<>();
            for (int page = 1; ; page++) {
                JsonNode result = client.pageAssets(page, Math.max(1, Math.min(properties.getPageSize(), 500)), true);
                JsonNode items = result.path("list");
                if (!items.isArray()) throw new IllegalStateException("Legacy AMS pageAsset response has no list");
                for (JsonNode summary : items) {
                    fetched++;
                    String sourceId = summary.path("assetId").asText("");
                    if (sourceId.isBlank()) throw new IllegalArgumentException("Legacy asset page item has no assetId");
                    snapshotAssetIds.add("legacy-asset-" + sourceId);
                    snapshot.add(summary);
                }
                if (!result.path("hasNextPage").asBoolean(false)) break;
            }
            if (snapshotAssetIds.size() != fetched) {
                throw new IllegalStateException("Legacy AMS pageAsset snapshot contains duplicate or invalid asset IDs");
            }
            for (JsonNode summary : snapshot) {
                String sourceId = summary.path("assetId").asText();
                String eventBaseKey = "bootstrap:" + sourceId;
                try {
                    String hash = hash(summary);
                    String eventKey = eventBaseKey + ":" + hash;
                    if (!forceApply && sync.eventExists(eventKey)) {
                        sync.resolveDeadLetters(eventBaseKey);
                        sync.recordRunItem(runId, summary, "UPSERT", "SKIPPED", writer.displayStatus(summary), null);
                        continue;
                    }
                    assets.lockForWrite();
                    writer.upsert(summary, syncedAt);
                    sync.recordRunItem(runId, summary, "UPSERT", "WRITTEN", writer.displayStatus(summary), null);
                    if (!forceApply) sync.recordEvent(eventKey, sourceId, 1, hash, runId);
                    sync.resolveDeadLetters(eventBaseKey);
                    applied++;
                } catch (RuntimeException error) {
                    failed++;
                    sync.recordRunItem(runId, summary, "UPSERT", "FAILED", writer.displayStatus(summary), error.getMessage());
                    sync.recordDeadLetter(eventBaseKey, sourceId, error.getMessage());
                }
            }
            if (failed == 0) {
                assets.lockForWrite();
                assets.reconcileSourceSnapshot(SOURCE_SYSTEM, snapshotAssetIds);
            }
            sync.complete(runId, syncedAt, fetched, applied, failed);
        } catch (RuntimeException error) {
            sync.fail(runId, error.getMessage(), fetched, applied, failed + 1);
            throw error;
        }
    }

    private String hash(JsonNode value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) {
            throw new IllegalStateException("Unable to hash legacy sync event", error);
        }
    }

    private String operation(int changeType) {
        return switch (changeType) {
            case 1, 2 -> "UPSERT";
            case 3 -> "DELETE";
            default -> "IGNORED";
        };
    }

    private String status(int changeType, JsonNode source) {
        return changeType == 3 ? "已处置（老系统已删除）" : writer.displayStatus(source);
    }

    private record OwnerStatusRefresh(int fetched, int applied) {}
}
