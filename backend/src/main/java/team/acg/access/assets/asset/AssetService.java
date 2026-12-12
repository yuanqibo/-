package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.approval.AssetApprovalRecoveryService;
import team.acg.access.assets.store.PortalReferenceCatalog;
import team.acg.access.assets.business.SelfServiceAssetScopeService;
import team.acg.access.assets.sync.LegacyAssetOperationGateway;

@Service
public class AssetService {
    private static final ZoneId OPERATION_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter OPERATION_TIME_FORMATTER =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(OPERATION_ZONE);
    /** Actions that add or delete catalog rows still need the full snapshot. */
    private static final Set<String> NEEDS_FULL_SNAPSHOT_ACTIONS = Set.of("delete", "cancel-inbound");
    /** Catalog-wide cap. A single import stays bounded by {@link #MAX_IMPORT_ROWS}. */
    private static final int MAX_ASSETS = 10_000;
    private static final int MAX_IMPORT_ROWS = 5_000;
    private static final Set<String> ALLOWED_STATUS = Set.of(
        "空闲", "闲置", "上架", "待验收", "领用", "借用", "借用中", "维修中", "审批中",
        "领用审批中", "借用审批中", "交接审批中", "退库审批中", "归还审批中", "维修审批中", "调拨中",
        "领用待签字", "借用待签字", "交接待签字", "流程中", "状态待确认",
        "处置中", "已处置", "已报废");
    private static final Set<String> UNASSIGNED = Set.of("空闲", "闲置", "上架", "待验收");
    private static final Set<String> ASSIGNABLE = Set.of("空闲");
    private static final Set<String> LOCAL_DISPOSAL_ACTIONS = Set.of(
        "disposal-start", "disposal-complete", "disposal-cancel");
    private static final Set<String> ADMIN_ADJUSTABLE_WORKFLOW_STATUSES = Set.of(
        "领用待签字", "借用待签字", "交接待签字",
        "审批中", "领用审批中", "借用审批中", "交接审批中", "退库审批中", "归还审批中", "维修审批中");
    private static final Set<String> PENDING_SIGNATURE_STATUSES = Set.of("领用待签字", "借用待签字", "交接待签字");
    /**
     * Commands that change who holds an asset. A pending approval for the same
     * asset is no longer actionable once one of these succeeds directly from the
     * asset page, so the related requests are closed in the same transaction.
     * Approval execution suppresses this hook to keep its request-then-asset lock
     * order and to avoid closing the request it is currently executing.
     */
    private static final Set<String> APPROVAL_RECOVERY_ACTIONS = Set.of(
        "receive", "borrow", "return", "borrow-return", "handover", "admin-status", "receive-import");
    private static final Set<String> OPEN_OPERATION_STATUSES = Set.of(
        "待签字", "待归还", "审批中", "待审批", "待执行", "待确认");
    private static final Set<String> CURRENT_USAGE_FIELDS = Set.of(
        "ownerSubject", "company", "companyUnionId", "department", "departmentUnionId",
        "employeeCode", "phone", "email", "receiveDate", "borrowDate", "expectedReturnDate",
        "handoverDate", "handoverType");
    private final AssetRepository repository;
    private final ObjectMapper mapper;
    private final PortalReferenceCatalog referenceCatalog;
    private final AssetCodeGenerator codeGenerator;
    private final AssetWorkflowPolicy workflowPolicy;
    private final AssetOperationRepository operationRepository;
    private final SelfServiceAssetScopeService selfServiceAssetScope;
    private final AssetApprovalRecoveryService approvalRecovery;

    @Autowired(required = false)
    private AssetChangeStream assetChangeStream;
    /**
     * During the overlap period the legacy system remains the only write authority.
     * Keeping this as configuration rather than a compile-time switch allows a
     * controlled rollback while the integration is being verified in production.
     */
    @Value("${asset-portal.legacy-asset-sync.enabled:false}")
    private boolean legacySyncEnabled;
    @Value("${asset-portal.legacy-asset-sync.read-only:true}")
    private boolean legacySyncReadOnly;
    private final LegacyAssetOperationGateway legacyOperationGateway;
    public static final Actor SYSTEM = Actor.SYSTEM;

    @Autowired
    public AssetService(AssetRepository repository, ObjectMapper mapper, PortalReferenceCatalog referenceCatalog,
                        AssetCodeGenerator codeGenerator, AssetWorkflowPolicy workflowPolicy,
                        AssetOperationRepository operationRepository, SelfServiceAssetScopeService selfServiceAssetScope,
                        ObjectProvider<LegacyAssetOperationGateway> legacyOperationGateway,
                        AssetApprovalRecoveryService approvalRecovery) {
        this.repository = repository;
        this.mapper = mapper;
        this.referenceCatalog = referenceCatalog;
        this.codeGenerator = codeGenerator;
        this.workflowPolicy = workflowPolicy;
        this.operationRepository = operationRepository;
        this.selfServiceAssetScope = selfServiceAssetScope;
        this.legacyOperationGateway = legacyOperationGateway == null ? null : legacyOperationGateway.getIfAvailable();
        this.approvalRecovery = approvalRecovery;
    }

    public AssetService(AssetRepository repository, ObjectMapper mapper, PortalReferenceCatalog referenceCatalog,
                        AssetCodeGenerator codeGenerator, AssetWorkflowPolicy workflowPolicy,
                        AssetOperationRepository operationRepository, SelfServiceAssetScopeService selfServiceAssetScope,
                        ObjectProvider<LegacyAssetOperationGateway> legacyOperationGateway) {
        this(repository, mapper, referenceCatalog, codeGenerator, workflowPolicy, operationRepository,
            selfServiceAssetScope, legacyOperationGateway, null);
    }

    public AssetService(AssetRepository repository, ObjectMapper mapper, PortalReferenceCatalog referenceCatalog,
                        AssetCodeGenerator codeGenerator, AssetWorkflowPolicy workflowPolicy,
                        AssetOperationRepository operationRepository, SelfServiceAssetScopeService selfServiceAssetScope) {
        this(repository, mapper, referenceCatalog, codeGenerator, workflowPolicy, operationRepository,
            selfServiceAssetScope, null, null);
    }

    public AssetService(AssetRepository repository, ObjectMapper mapper, PortalReferenceCatalog referenceCatalog,
                        AssetCodeGenerator codeGenerator, AssetWorkflowPolicy workflowPolicy,
                        AssetOperationRepository operationRepository) {
        this(repository, mapper, referenceCatalog, codeGenerator, workflowPolicy, operationRepository,
            null, null, null);
    }

    public List<JsonNode> list() {
        return repository.findActive().stream()
            .map(this::normalizeStatusAliases)
            .toList();
    }

    /** Rows changed since the client's last revision, bounded by one read window. */
    public AssetChanges changesSince(Instant since, int limit) {
        Instant revision = Instant.now();
        int bounded = Math.max(1, Math.min(limit, 500));
        List<JsonNode> items = repository.findActiveUpdatedBetween(since, revision, bounded).stream()
            .map(this::normalizeStatusAliases)
            .toList();
        return new AssetChanges(items, repository.countActive(), revision, items.size() >= bounded);
    }

    public record AssetChanges(List<JsonNode> items, long total, Instant revision, boolean hasMore) {}

    /**
     * The former borrow label is migrated once at startup. Running the table-wide update on
     * every list request took a write lock that collided with inbound writes and produced
     * request timeouts under concurrent refreshes; live reads still normalize the label
     * in memory so an unmigrated row never leaks to the UI.
     */
    @PostConstruct
    void normalizeLegacyBorrowStatusesOnStartup() {
        try {
            repository.normalizeLegacyBorrowStatuses(Instant.now());
        } catch (RuntimeException ignored) {
            // The list path normalizes the label in memory, so startup must not fail here.
        }
    }

    /** Keep legacy persisted labels from leaking into API responses and UI filters. */
    private JsonNode normalizeStatusAliases(JsonNode asset) {
        if (!asset.isObject()) return asset;
        String status = asset.path("status").asText("");
        if (!"借用中".equals(status)) return asset;
        ObjectNode normalized = asset.deepCopy();
        normalized.put("status", "借用");
        return normalized;
    }

    public long disposedCount() {
        return repository.countByStatus("已处置");
    }

    public List<JsonNode> listFor(RequestIdentityService.Identity identity) {
        if (identity.manager()) return list();
        boolean canCreateRequest = identity.hasPermission("asset:request:create");
        List<JsonNode> visible = list().stream().filter(asset -> {
            boolean owned = isOwnedBy(asset, identity);
            return owned || canCreateRequest && UNASSIGNED.contains(asset.path("status").asText());
        }).toList();
        if (!canCreateRequest || selfServiceAssetScope == null) return visible;
        JsonNode settings = selfServiceAssetScope.loadSettings();
        Set<String> ownedIds = visible.stream().filter(asset -> {
            return isOwnedBy(asset, identity);
        }).map(asset -> asset.path("id").asText()).collect(java.util.stream.Collectors.toSet());
        Set<String> scopedIds = selfServiceAssetScope.filterForList(visible, identity, settings).stream()
            .map(asset -> asset.path("id").asText()).collect(java.util.stream.Collectors.toSet());
        return visible.stream().filter(asset -> ownedIds.contains(asset.path("id").asText())
            || scopedIds.contains(asset.path("id").asText())).toList();
    }

    /**
     * Legacy AMS rows predate ECP subjects. Their owner is still unambiguous when
     * the retained source payload contains the employee code or email, so use
     * those exact identifiers instead of exposing the row to everyone. Name-only
     * rows remain hidden because names are not unique.
     */
    private boolean isOwnedBy(JsonNode asset, RequestIdentityService.Identity identity) {
        String ownerSubject = asset.path("ownerSubject").asText("").trim();
        if (!ownerSubject.isEmpty()) {
            if ((!identity.subject().isBlank() && identity.subject().equals(ownerSubject))
                || (!identity.directorySubject().isBlank() && identity.directorySubject().equals(ownerSubject))) {
                return true;
            }
            // A few legacy rows stored the HR code or email in ownerSubject
            // instead of the AMS account id. Those are still exact identifiers.
            if ((!identity.employeeCode().isBlank() && identity.employeeCode().equalsIgnoreCase(ownerSubject))
                || (!identity.account().isBlank() && identity.account().equalsIgnoreCase(ownerSubject))
                || (!identity.email().isBlank() && identity.email().equalsIgnoreCase(ownerSubject))) {
                return true;
            }
        }
        // Older AMS rows often keep an AMS account id in ownerSubject while the
        // ECP subject differs. The retained source employee code/email is the
        // only reliable bridge for those rows; do not require ownerSubject to
        // be empty before checking it.
        JsonNode legacy = asset.path("legacySourcePayload");
        String employeeCode = legacy.path("employeeCode").asText("").trim();
        String email = legacy.path("email").asText("").trim();
        if (!employeeCode.isEmpty()
            && (employeeCode.equalsIgnoreCase(identity.employeeCode())
                || employeeCode.equalsIgnoreCase(identity.account())
                || employeeCode.equalsIgnoreCase(identity.email()))) {
            return true;
        }
        return !email.isEmpty() && email.equalsIgnoreCase(identity.email());
    }

    public List<JsonNode> findAccessibleByIds(RequestIdentityService.Identity identity, Collection<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) return List.of();
        Set<String> requested = Set.copyOf(assetIds);
        return listFor(identity).stream()
            .filter(asset -> requested.contains(asset.path("id").asText()))
            .toList();
    }

    /** Returns the synchronized asset read model without applying user visibility rules. */
    public List<JsonNode> findByIds(Collection<String> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) return List.of();
        return repository.findByIds(assetIds).stream()
            .map(this::normalizeStatusAliases)
            .toList();
    }

    public List<JsonNode> listAvailableFor(RequestIdentityService.Identity identity, String type) {
        List<JsonNode> active = list();
        if (selfServiceAssetScope == null) return active.stream().filter(this::isAvailable).toList();
        String settingKey = "borrow".equalsIgnoreCase(type) ? "borrowAsset" : "receiveAsset";
        return selfServiceAssetScope.filterAvailable(active, identity,
            selfServiceAssetScope.loadSettings(), settingKey);
    }

    public boolean isAvailable(JsonNode asset) {
        return asset != null && ASSIGNABLE.contains(asset.path("status").asText());
    }

    public boolean isSelfServiceAvailable(JsonNode asset) {
        return isAvailable(asset) && (selfServiceAssetScope == null || selfServiceAssetScope.isDomesticLocation(asset));
    }

    public List<JsonNode> listSelfServiceCandidates() {
        List<JsonNode> active = list();
        if (selfServiceAssetScope == null) return active.stream().filter(this::isAvailable).toList();
        return selfServiceAssetScope.filterDomesticAvailable(active);
    }

    @Transactional
    public void requireOwnedForApprovedRequest(Collection<String> assetIds, Collection<String> ownerSubjects,
                                               Set<String> allowedStatuses) {
        Set<String> stableOwnerSubjects = ownerSubjects == null ? Set.of() : ownerSubjects.stream()
            .filter(java.util.Objects::nonNull)
            .map(String::trim)
            .filter(value -> !value.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
        if (stableOwnerSubjects.isEmpty()) {
            throw new IllegalArgumentException("Approved request has no stable applicant subject");
        }
        repository.lockForWrite();
        Map<String, JsonNode> assets = repository.findAll().stream().collect(java.util.stream.Collectors.toMap(
            asset -> asset.path("id").asText(), asset -> asset));
        for (String assetId : assetIds) {
            JsonNode asset = assets.get(assetId);
            if (asset == null) throw new IllegalArgumentException("审批单中的资产不存在或已被删除：" + assetId);
            if (!stableOwnerSubjects.contains(asset.path("ownerSubject").asText())) {
                throw approvalConflict(asset,
                    "的使用人已变更，无法按原申请执行；请驳回该申请后重新提交");
            }
            if (!allowedStatuses.contains(asset.path("status").asText())) {
                throw approvalConflict(asset,
                    "当前状态为「" + asset.path("status").asText() + "」，无法按原申请执行；请驳回该申请后重新提交");
            }
        }
    }

    @Transactional
    public void requireStatusForApprovedRequest(Collection<String> assetIds, Set<String> allowedStatuses) {
        repository.lockForWrite();
        Map<String, JsonNode> assets = repository.findAll().stream().collect(java.util.stream.Collectors.toMap(
            asset -> asset.path("id").asText(), asset -> asset));
        for (String assetId : assetIds) {
            JsonNode asset = assets.get(assetId);
            if (asset == null) throw new IllegalArgumentException("审批单中的资产不存在或已被删除：" + assetId);
            if (!allowedStatuses.contains(asset.path("status").asText())) {
                throw approvalConflict(asset,
                    "当前状态为「" + asset.path("status").asText() + "」，无法按原申请执行；请驳回该申请后重新提交");
            }
        }
    }

    /**
     * Reserves idle assets for a receive/borrow request that still needs approval.
     * The catalog must show the pending state immediately, and a second request must
     * not be able to select the same asset while the first one waits for a decision.
     */
    @Transactional
    public void reserveForApproval(Collection<String> assetIds, String requestId, String requestType,
                                   String operator) {
        if (assetIds == null || assetIds.isEmpty()) return;
        String type = requestType == null ? "" : requestType.trim();
        String pendingStatus = switch (type) {
            case "资产领用" -> "领用审批中";
            case "资产借用" -> "借用审批中";
            default -> throw new IllegalArgumentException(
                "Unsupported request type for asset reservation: " + type);
        };
        String reservationId = requestId == null ? "" : requestId.trim();
        if (reservationId.isEmpty()) throw new IllegalArgumentException("Request id is required to reserve assets");
        Set<String> requested = collectAssetIds(assetIds);
        assertWritable();
        repository.lockForWrite();
        List<JsonNode> assets = repository.findByIds(requested);
        if (assets.size() != requested.size()) throw new IllegalArgumentException("One or more assets were not found");
        ObjectNode fields = mapper.createObjectNode();
        fields.put("operator", operator == null ? "" : operator.trim());
        List<ObjectNode> updates = new ArrayList<>();
        for (JsonNode value : assets) {
            ObjectNode asset = (ObjectNode) value.deepCopy();
            String assetId = asset.path("id").asText();
            String reservedFor = asset.path("approvalRequestId").asText("").trim();
            if (!reservedFor.isEmpty() && !reservedFor.equals(reservationId)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "资产「" + assetLabel(asset) + "」已被其他申请占用，请刷新后重新选择");
            }
            if (!ASSIGNABLE.contains(asset.path("status").asText())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "资产「" + assetLabel(asset) + "」当前不可申请，请刷新后重新选择");
            }
            asset.put("status", pendingStatus);
            asset.put("approvalRequestId", reservationId);
            asset.put("approvalRequestType", type);
            lifecycle(asset, fields, "资产领用".equals(type) ? "提交资产领用申请" : "提交资产借用申请",
                asset.path("name").asText() + " 等待审批");
            updates.add(asset);
        }
        persistApprovalReservation(updates);
    }

    /**
     * Records the employee's submission in the asset lifecycle before approval.
     * Unlike receive/borrow reservations this leaves the asset status untouched:
     * the asset is still in use until the return, give-back, or handover has
     * actually been approved. The request id in the description keeps the entry
     * idempotent when a submission is retried.
     */
    @Transactional
    public void recordApprovalSubmission(Collection<String> assetIds, String requestId, String requestType,
                                         String operator, String operatorSubject) {
        if (assetIds == null || assetIds.isEmpty()) return;
        String type = requestType == null ? "" : requestType.trim();
        String action = switch (type) {
            case "资产退还" -> "提交资产退库申请";
            case "资产归还" -> "提交资产借用归还申请";
            case "资产交接" -> "提交资产交接申请";
            default -> "";
        };
        if (action.isEmpty()) return;
        String reservationId = requestId == null ? "" : requestId.trim();
        if (reservationId.isEmpty()) throw new IllegalArgumentException("Request id is required to record a submission");
        Set<String> requested = collectAssetIds(assetIds);
        assertWritable();
        repository.lockForWrite();
        List<JsonNode> assets = repository.findByIds(requested);
        if (assets.size() != requested.size()) throw new IllegalArgumentException("One or more assets were not found");
        ObjectNode fields = mapper.createObjectNode();
        fields.put("operator", operator == null ? "" : operator.trim());
        fields.put("operatorSubject", operatorSubject == null ? "" : operatorSubject.trim());
        String marker = "（" + reservationId + "）";
        List<ObjectNode> updates = new ArrayList<>();
        for (JsonNode value : assets) {
            ObjectNode asset = (ObjectNode) value.deepCopy();
            boolean recorded = false;
            for (JsonNode entry : asset.path("lifecycle")) {
                if (entry.isArray() && entry.size() >= 3
                    && action.equals(entry.path(1).asText(""))
                    && entry.path(2).asText("").contains(marker)) {
                    recorded = true;
                    break;
                }
            }
            if (recorded) continue;
            String name = asset.path("name").asText("").trim();
            lifecycle(asset, fields, action, (name.isEmpty() ? "该资产" : name) + " 等待审批" + marker);
            updates.add(asset);
        }
        persistApprovalReservation(updates);
    }

    /** Releases the reservation held by one request and restores idle assets. */
    @Transactional
    public void releaseApprovalReservation(Collection<String> assetIds, String requestId) {
        releaseApprovalReservation(assetIds, requestId, true);
    }

    /**
     * Startup repair for requests created before reservations were introduced.
     * Only untouched idle rows are adopted; anything assigned or already reserved
     * is left exactly as it is.
     */
    @Transactional
    public int backfillApprovalReservation(Collection<String> assetIds, String requestId, String requestType) {
        if (assetIds == null || assetIds.isEmpty()) return 0;
        String type = requestType == null ? "" : requestType.trim();
        String pendingStatus = switch (type) {
            case "资产领用" -> "领用审批中";
            case "资产借用" -> "借用审批中";
            default -> null;
        };
        String reservationId = requestId == null ? "" : requestId.trim();
        if (pendingStatus == null || reservationId.isEmpty()) return 0;
        Set<String> requested = collectAssetIds(assetIds);
        assertWritable();
        repository.lockForWrite();
        List<JsonNode> assets = repository.findByIds(requested);
        List<ObjectNode> updates = new ArrayList<>();
        for (JsonNode value : assets) {
            ObjectNode asset = (ObjectNode) value.deepCopy();
            if (!"空闲".equals(asset.path("status").asText())) continue;
            if (!asset.path("approvalRequestId").asText("").isBlank()) continue;
            asset.put("status", pendingStatus);
            asset.put("approvalRequestId", reservationId);
            asset.put("approvalRequestType", type);
            updates.add(asset);
        }
        persistApprovalReservation(updates);
        return updates.size();
    }

    @Transactional
    public void releaseApprovalReservation(Collection<String> assetIds, String requestId, boolean restoreIdle) {
        if (assetIds == null || assetIds.isEmpty()) return;
        String reservationId = requestId == null ? "" : requestId.trim();
        if (reservationId.isEmpty()) return;
        Set<String> requested = collectAssetIds(assetIds);
        assertWritable();
        repository.lockForWrite();
        List<JsonNode> assets = repository.findByIds(requested);
        List<ObjectNode> updates = new ArrayList<>();
        for (JsonNode value : assets) {
            ObjectNode asset = (ObjectNode) value.deepCopy();
            if (!reservationId.equals(asset.path("approvalRequestId").asText("").trim())) continue;
            if (restoreIdle && Set.of("领用审批中", "借用审批中").contains(asset.path("status").asText())) {
                asset.put("status", "空闲");
            }
            asset.remove(List.of("approvalRequestId", "approvalRequestType"));
            updates.add(asset);
        }
        persistApprovalReservation(updates);
    }

    /**
     * Approval may execute only the assets that this request reserved. Rows that
     * still sit in the legacy idle state are accepted so requests created before
     * reservations were introduced remain decidable.
     */
    public void requireApprovalReservationForApprovedRequest(Collection<String> assetIds, String requestId,
                                                             Set<String> allowedStatuses) {
        String reservationId = requestId == null ? "" : requestId.trim();
        repository.lockForWrite();
        Map<String, JsonNode> assets = repository.findByIds(assetIds).stream()
            .collect(Collectors.toMap(asset -> asset.path("id").asText(), asset -> asset));
        for (String assetId : assetIds) {
            JsonNode asset = assets.get(assetId);
            if (asset == null) throw new IllegalArgumentException("审批单中的资产不存在或已被删除：" + assetId);
            String status = asset.path("status").asText();
            if (!allowedStatuses.contains(status)) {
                throw approvalConflict(asset,
                    "当前状态为「" + status + "」，无法按原申请执行；请驳回该申请后重新提交");
            }
            if (Set.of("领用审批中", "借用审批中").contains(status)
                && !reservationId.equals(asset.path("approvalRequestId").asText("").trim())) {
                throw approvalConflict(asset, "已被其他审批单占用，无法重复审批");
            }
        }
    }

    private ResponseStatusException approvalConflict(JsonNode asset, String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "资产「" + assetLabel(asset) + "」" + detail);
    }

    private String assetLabel(JsonNode asset) {
        String name = asset.path("name").asText("").trim();
        String code = asset.path("assetCode").asText("").trim();
        if (!name.isEmpty() && !code.isEmpty()) return name + "（" + code + "）";
        if (!name.isEmpty()) return name;
        if (!code.isEmpty()) return code;
        return asset.path("id").asText("").trim();
    }

    private Set<String> collectAssetIds(Collection<String> assetIds) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String value : assetIds) {
            String id = value == null ? "" : value.trim();
            if (id.isEmpty()) throw new IllegalArgumentException("Asset id must not be blank");
            if (!ids.add(id)) throw new IllegalArgumentException("Duplicate asset id: " + id);
        }
        return ids;
    }

    /**
     * Reservation writes touch only workflow fields. Avoid the full create/edit
     * validation here so a legacy row with optional fields missing cannot block an
     * approval from starting or being released.
     */
    private void persistApprovalReservation(List<ObjectNode> updates) {
        if (updates == null || updates.isEmpty()) return;
        Set<String> ids = updates.stream().map(asset -> asset.path("id").asText())
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, AssetRepository.AssetRecord> existingRecords = repository.findRecordsByIds(ids);
        if (existingRecords == null || !existingRecords.keySet().containsAll(ids)) {
            throw new IllegalArgumentException("One or more assets were not found");
        }
        Map<String, JsonNode> existing = new LinkedHashMap<>();
        existingRecords.forEach((id, record) -> existing.put(id, record.document()));
        Instant now = Instant.now();
        List<JsonNode> documents = new ArrayList<JsonNode>(updates);
        repository.replaceAll(documents, existingRecords, now);
        auditChanges(existing, documents, now);
        publishCatalogChanged();
    }

    @Transactional
    public void requireSelfServiceScopeForApprovedRequest(Collection<String> assetIds, JsonNode request) {
        if (selfServiceAssetScope == null || request == null || !request.path("selfServiceRequest").asBoolean(false)) return;
        String settingKey = "资产借用".equals(request.path("type").asText()) ? "borrowAsset" : "receiveAsset";
        Set<String> departmentIds = request.path("applicantDepartmentIds").isArray()
            ? java.util.stream.StreamSupport.stream(request.path("applicantDepartmentIds").spliterator(), false)
                .map(JsonNode::asText).collect(Collectors.toSet()) : Set.of();
        RequestIdentityService.Identity applicant = new RequestIdentityService.Identity(
            request.path("applicant").asText(""), request.path("applicant").asText(""),
            request.path("applicantSubject").asText(""), request.path("applicantDirectorySubject").asText(""),
            "", request.path("department").asText(""), request.path("company").asText(""), departmentIds,
            request.path("applicantRoleCode").asText(""), Set.of("asset:request:create"));
        JsonNode settings = selfServiceAssetScope.loadSettings();
        JsonNode policy = settings == null ? null : settings.path(settingKey);
        Map<String, JsonNode> assets = repository.findAll().stream().collect(Collectors.toMap(
            asset -> asset.path("id").asText(), asset -> asset));
        for (String assetId : assetIds) {
            JsonNode asset = assets.get(assetId);
            if (!selfServiceAssetScope.allows(asset, applicant, policy, settingKey)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "资产「" + assetLabel(asset) + "」不在当前自助申请范围内，请刷新后重新选择");
            }
        }
    }

    @Transactional
    public Instant replaceAll(List<JsonNode> assets) {
        return replaceAll(assets, true);
    }

    /**
     * Persists an asset snapshot after a lifecycle command. Disposal is a local
     * business workflow while the legacy operation proxy is enabled: AMS does
     * not expose a disposal command, so the catalog guard must not reject the
     * workflow state transition itself.
     */
    private Instant replaceAll(List<JsonNode> assets, boolean enforceWritable) {
        return replaceAll(assets, enforceWritable, null);
    }

    /**
     * Local disposal only changes the selected asset status. Legacy AMS rows
     * outside that selection may use historical catalog or identity values,
     * so unchanged rows must not block this local status transition.
     */
    private Instant replaceAll(List<JsonNode> assets, boolean enforceWritable, Set<String> validationScope) {
        if (enforceWritable) assertWritable();
        if (assets == null || assets.size() > MAX_ASSETS) {
            throw new IllegalArgumentException("Asset snapshot exceeds the " + MAX_ASSETS + " record limit");
        }
        repository.lockForWrite();
        Map<String, AssetRepository.AssetRecord> existingRecords = repository.findAllRecords();
        Map<String, JsonNode> existing = new HashMap<>();
        existingRecords.forEach((id, record) -> existing.put(id, record.document()));
        Set<String> allowedCategories = referenceCatalog.categories();
        Set<String> allowedLocations = referenceCatalog.locationNames();
        Set<String> ids = new HashSet<>();
        assets.forEach(this::normalizeUnassignedUsage);
        assets.forEach(asset -> {
            String id = asset.path("id").asText();
            JsonNode previous = existing.get(id);
            boolean changed = previous == null || !previous.equals(asset);
            boolean validated = validationScope == null || validationScope.contains(id);
            if (changed && validated) {
                validate(asset, existing.get(id), ids, allowedCategories, allowedLocations);
            } else if (!ids.add(id)) {
                throw new IllegalArgumentException("Duplicate asset id: " + id);
            }
        });
        existing.forEach((id, asset) -> {
            if (!ids.contains(id) && !UNASSIGNED.contains(asset.path("status").asText())) {
                throw new IllegalArgumentException("Only available assets can be deleted: " + id);
            }
        });
        Instant now = Instant.now();
        repository.replaceAll(assets, existingRecords, now);
        auditChanges(existing, assets, now);
        publishCatalogChanged();
        return now;
    }

    @Transactional
    public List<JsonNode> replaceCatalog(List<JsonNode> drafts, Actor actor) {
        return replaceCatalog(drafts, actor, false);
    }

    @Transactional
    public List<JsonNode> replaceCatalog(List<JsonNode> drafts, Actor actor, boolean resetHistory) {
        assertWritable();
        if (drafts == null || drafts.isEmpty() || drafts.size() > MAX_IMPORT_ROWS) {
            throw new IllegalArgumentException("Asset replacement requires between 1 and " + MAX_IMPORT_ROWS + " rows");
        }
        Actor trustedActor = actor == null ? Actor.SYSTEM : actor;
        repository.lockForWrite();
        Map<String, AssetRepository.AssetRecord> existingRecords = repository.findAllRecords();
        Map<String, JsonNode> existing = new LinkedHashMap<>();
        existingRecords.forEach((id, record) -> existing.put(id, record.document()));
        Map<String, Set<String>> codeOwners = assetCodeOwners(existing.values());
        Set<String> ids = new LinkedHashSet<>();
        List<JsonNode> replacement = new ArrayList<>();
        Set<String> allowedCategories = referenceCatalog.categories();
        Set<String> allowedLocations = referenceCatalog.locationNames();
        String defaultLocation = allowedLocations.contains("杭州公司") ? "杭州公司"
            : allowedLocations.stream().sorted().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Asset location catalog is empty"));
        Set<String> copyFields = Set.of(
            "brand", "model", "sn", "owner", "ownerSubject", "department", "departmentUnionId",
            "company", "companyUnionId", "ownerCompany", "location", "custodian", "supplier",
            "price", "rent", "purchaseDate", "receiveDate", "phone", "email", "purchaseMethod",
            "orderNo", "unit", "financeCode", "note");
        String today = java.time.LocalDate.now(OPERATION_ZONE).toString();

        for (JsonNode draft : drafts) {
            if (draft == null || !draft.isObject()) {
                throw new IllegalArgumentException("Every replacement asset must be an object");
            }
            String id = requiredText(draft, "id", 191);
            if (!ids.add(id)) throw new IllegalArgumentException("Duplicate asset id: " + id);
            JsonNode previous = existing.get(id);
            if (previous == null && assetCodeConflicts(codeOwners, id)) {
                throw new IllegalArgumentException("资产编码已存在: " + id);
            }
            addAssetCodeOwner(codeOwners, id, id);
            ObjectNode asset = !resetHistory && previous != null && previous.isObject()
                ? (ObjectNode) previous.deepCopy() : mapper.createObjectNode();
            asset.put("id", id);
            String category = requiredText(draft, "category", 128);
            String name = draft.path("name").asText("").trim();
            if (name.isEmpty()) name = resetHistory || previous == null
                ? category + "资产" : previous.path("name").asText(category + "资产");
            asset.put("name", name);
            asset.put("category", category);
            asset.put("type", category);
            copyFields.forEach(field -> {
                JsonNode value = draft.get(field);
                if (value == null) return;
                // The administrator is master data, not a workflow field. A blank
                // spreadsheet cell must not erase the administrator already stored
                // on the asset (or replace it with the importer).
                if ("custodian".equals(field) && value.asText("").trim().isEmpty()) return;
                asset.set(field, value);
            });

            String owner = asset.path("owner").asText("").trim();
            if (owner.isEmpty() || "未分配".equals(owner)) {
                asset.put("owner", "未分配");
                asset.put("ownerSubject", "");
            }
            String location = asset.path("location").asText("").trim();
            asset.put("location", location.isEmpty() ? defaultLocation : location);
            if (resetHistory || previous == null) {
                if (!asset.has("price")) asset.put("price", 0);
                if (!asset.has("rent")) asset.put("rent", 0);
                if (!asset.has("purchaseMethod")) asset.put("purchaseMethod", "采购");
                if (!asset.has("purchaseDate")) asset.put("purchaseDate", today);
                if (!asset.has("receiveDate")) asset.put("receiveDate", asset.path("ownerSubject").asText("").isBlank() ? "" : today);
                if (asset.path("custodian").asText("").trim().isEmpty()) {
                    String previousCustodian = previous == null ? "" : previous.path("custodian").asText("").trim();
                    asset.put("custodian", previousCustodian.isEmpty() ? trustedActor.name() : previousCustodian);
                }
                ArrayNode lifecycle = mapper.createArrayNode();
                lifecycle.add(lifecycleEntry(operationTimestamp(), "资产清单替换", "通过完整资产清单导入", trustedActor));
                asset.set("lifecycle", lifecycle);
            }
            String status = normalizeReplacementStatus(requiredText(draft, "status", 32));
            asset.put("status", status);
            if (!resetHistory) rejectWorkflowChangesDuringPendingSignature(previous, asset);
            clearStaleWorkflowFields(asset, status);
            normalizeUnassignedUsage(asset);
            replacement.add(asset);
        }

        Set<String> validatedIds = new HashSet<>();
        replacement.forEach(asset -> {
            String id = asset.path("id").asText();
            JsonNode previous = existing.get(id);
            if (previous == null || !previous.equals(asset)) {
                validate(asset, previous, validatedIds, allowedCategories, allowedLocations);
            } else if (!validatedIds.add(id)) {
                throw new IllegalArgumentException("Duplicate asset id: " + id);
            }
        });
        Instant now = Instant.now();
        repository.replaceAll(replacement, existingRecords, now);
        auditChanges(existing, replacement, now);
        recordInitialOperations(replacement.stream()
            .filter(asset -> !existing.containsKey(asset.path("id").asText()))
            .toList(), trustedActor);
        return replacement;
    }

    /**
     * Persists only the rows touched by a command. The catalog-wide replacement path is
     * reserved for actions that genuinely add or remove records.
     */
    private void replaceSelected(List<ObjectNode> updates, boolean enforceWritable, Set<String> validationScope) {
        if (enforceWritable) assertWritable();
        if (updates == null || updates.isEmpty()) return;
        repository.lockForWrite();
        Set<String> ids = updates.stream()
            .map(asset -> asset.path("id").asText())
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, AssetRepository.AssetRecord> existingRecords = repository.findRecordsByIds(ids);
        if (existingRecords == null || !existingRecords.keySet().containsAll(ids)) {
            throw new IllegalArgumentException("One or more assets were not found");
        }
        Map<String, JsonNode> existing = new LinkedHashMap<>();
        existingRecords.forEach((id, record) -> existing.put(id, record.document()));
        Set<String> allowedCategories = referenceCatalog.categories();
        Set<String> allowedLocations = referenceCatalog.locationNames();
        updates.forEach(this::normalizeUnassignedUsage);
        updates.forEach(asset -> {
            String id = asset.path("id").asText();
            JsonNode previous = existing.get(id);
            boolean changed = previous == null || !previous.equals(asset);
            boolean validated = validationScope == null || validationScope.contains(id);
            if (changed && validated) {
                validate(asset, previous, new HashSet<>(), allowedCategories, allowedLocations);
            }
        });
        Instant now = Instant.now();
        List<JsonNode> documents = new ArrayList<JsonNode>(updates);
        repository.replaceAll(documents, existingRecords, now);
        auditChanges(existing, documents, now);
        publishCatalogChanged();
    }

    private void publishCatalogChanged() {
        if (assetChangeStream != null) assetChangeStream.publishAfterCommit();
    }

    @Transactional
    public List<JsonNode> execute(String action, List<String> assetIds, JsonNode fields) {
        return execute(action, assetIds, fields, false);
    }

    /**
     * @param suppressApprovalRecovery approval execution passes {@code true}: it
     *        already holds the request row lock and must not close the request it
     *        is executing or take another request lock in the opposite order.
     */
    @Transactional
    public List<JsonNode> execute(String action, List<String> assetIds, JsonNode fields,
                                  boolean suppressApprovalRecovery) {
        if (action == null || action.isBlank()) throw new IllegalArgumentException("Asset action is required");
        boolean delegated = legacyOperationGateway != null && legacyOperationGateway.supports(action);
        boolean localDisposalWorkflow = isLocalDisposalWorkflow(action);
        if (!delegated && !localDisposalWorkflow) assertWritable();
        int maximum = isImportAction(action) ? MAX_IMPORT_ROWS : 500;
        if (assetIds == null || assetIds.isEmpty() || assetIds.size() > maximum) {
            throw new IllegalArgumentException("Asset command requires between 1 and " + maximum + " asset ids");
        }
        Set<String> requestedIds = new LinkedHashSet<>(assetIds);
        if (requestedIds.size() != assetIds.size()) throw new IllegalArgumentException("Asset command contains duplicate asset ids");
        if ("edit".equals(action) && requestedIds.size() != 1) {
            throw new IllegalArgumentException("单条编辑一次只能修改一个资产，多选请使用批量修改");
        }
        Map<String, JsonNode> importOperations = isImportAction(action)
            ? importOperations(requestedIds, fields)
            : Map.of();
        Map<String, Integer> cancellationResult = Map.of();
        if (!delegated && !suppressApprovalRecovery && approvalRecovery != null
            && APPROVAL_RECOVERY_ACTIONS.contains(action)) {
            String operator = fields == null ? "" : fields.path("operator").asText("").trim();
            String note = fields == null ? "" : fields.path("note").asText("").trim();
            // Approval execution locks the request first and the asset second. Close
            // associated requests before taking the asset write lock to keep the same
            // order and avoid a lock-order inversion with an in-flight approval.
            cancellationResult = approvalRecovery.cancelOpenForAssets(requestedIds, operator, note);
        }
        final Map<String, Integer> adminApprovalCancellations = cancellationResult;
        if (!delegated) repository.lockForWrite();
        // Only catalog-wide actions need every row. Status commands must stay on the
        // requested ids: loading the full 6 MB catalog three times per write is what
        // made simple returns take seconds under production data volume.
        boolean needsFullSnapshot = !delegated && NEEDS_FULL_SNAPSHOT_ACTIONS.contains(action);
        List<JsonNode> assets = needsFullSnapshot ? repository.findAll() : repository.findByIds(requestedIds);
        Map<String, ObjectNode> selected = new LinkedHashMap<>();
        assets.forEach(asset -> {
            if (requestedIds.contains(asset.path("id").asText())) selected.put(asset.path("id").asText(), (ObjectNode) asset.deepCopy());
        });
        if (selected.size() != requestedIds.size()) throw new IllegalArgumentException("One or more assets were not found");
        Map<String, ObjectNode> before = new LinkedHashMap<>();
        selected.forEach((id, asset) -> before.put(id, asset.deepCopy()));
        ObjectNode commandFields = fields != null && fields.isObject()
            ? (ObjectNode) fields.deepCopy() : mapper.createObjectNode();
        if (delegated) {
            List<JsonNode> refreshed = legacyOperationGateway.execute(action, requestedIds, commandFields);
            Map<String, ObjectNode> after = refreshed.stream()
                .filter(JsonNode::isObject)
                .map(value -> (ObjectNode) value)
                .collect(Collectors.toMap(value -> value.path("id").asText(), value -> value,
                    (left, right) -> left, LinkedHashMap::new));
            if (after.size() != requestedIds.size()) {
                throw new IllegalStateException("AMS operation did not return every requested asset");
            }
            recordCommandOperations(action, after, before, commandFields, Map.of());
            return refreshed;
        }
        if ("delete".equals(action)) {
            selected.values().forEach(asset -> requireStatus(asset, UNASSIGNED));
            List<JsonNode> retained = assets.stream().filter(asset -> !selected.containsKey(asset.path("id").asText())).toList();
            replaceAll(retained);
            return List.of();
        }
        if (isImportAction(action)) {
            String itemAction = "update-import".equals(action) ? "edit" : "receive";
            selected.forEach((assetId, asset) -> applyCommand(itemAction, asset, importOperations.get(assetId)));
        } else if ("admin-status".equals(action)) {
            selected.forEach((assetId, asset) -> applyCommand(action, asset, commandFields,
                adminApprovalCancellations.getOrDefault(assetId, 0)));
        } else {
            selected.values().forEach(asset -> applyCommand(action, asset, commandFields));
        }
        selected.forEach((assetId, asset) -> {
            JsonNode previous = before.get(assetId);
            if (previous == null || !previous.path("status").asText().equals(asset.path("status").asText())) {
                clearLegacyStatusState(asset);
            }
        });
        if (needsFullSnapshot) {
            List<JsonNode> updated = assets.stream()
                .filter(asset -> !"cancel-inbound".equals(action) || !selected.containsKey(asset.path("id").asText()))
                .map(asset -> (JsonNode) selected.getOrDefault(asset.path("id").asText(), (ObjectNode) asset))
                .toList();
            replaceAll(updated, !localDisposalWorkflow, localDisposalWorkflow ? requestedIds : null);
        } else {
            replaceSelected(new ArrayList<>(selected.values()), !localDisposalWorkflow,
                localDisposalWorkflow ? requestedIds : null);
        }
        recordCommandOperations(action, selected, before, fields, importOperations);
        return selected.values().stream().map(JsonNode.class::cast).toList();
    }

    /** The legacy AMS integration owns asset writes while the local catalog is read-only. */
    public boolean isLegacyAssetCatalogReadOnly() {
        return legacySyncEnabled && legacySyncReadOnly;
    }

    /** Marks assets as disposed when an approved stocktake confirms a loss. */
    @Transactional
    public void markDisposedForStocktake(Collection<String> assetIds, String stocktakeName, Actor actor) {
        if (assetIds == null || assetIds.isEmpty()) return;
        assertWritable();
        Set<String> requested = new LinkedHashSet<>(assetIds);
        if (requested.size() != assetIds.size()) throw new IllegalArgumentException("Stocktake loss list contains duplicate asset ids");
        repository.lockForWrite();
        List<JsonNode> assets = repository.findAll();
        Instant now = Instant.now();
        List<JsonNode> updated = assets.stream().map(value -> {
            if (!requested.contains(value.path("id").asText())) return value;
            ObjectNode asset = (ObjectNode) value.deepCopy();
            asset.put("disposalPreviousStatus", asset.path("status").asText());
            asset.put("disposalId", "STOCKTAKE-" + java.util.UUID.randomUUID());
            asset.put("status", "处置中");
            asset.put("stocktakeLoss", true);
            asset.put("stocktakeLossName", stocktakeName == null ? "" : stocktakeName.trim());
            asset.put("stocktakeLossAt", operationTimestamp());
            ArrayNode lifecycle = asset.path("lifecycle").isArray()
                ? (ArrayNode) asset.path("lifecycle").deepCopy() : mapper.createArrayNode();
            Actor trusted = actor == null ? Actor.SYSTEM : actor;
            lifecycle.add(lifecycleEntry(operationTimestamp(), "盘点盘亏",
                trusted.name() + " 在盘点“" + (stocktakeName == null ? "" : stocktakeName.trim()) + "”中确认盘亏",
                trusted));
            asset.set("lifecycle", lifecycle);
            return asset;
        }).toList();
        Set<String> found = assets.stream().filter(value -> requested.contains(value.path("id").asText()))
            .map(value -> value.path("id").asText()).collect(Collectors.toSet());
        if (!found.equals(requested)) throw new IllegalArgumentException("One or more stocktake loss assets were not found");
        replaceAll(updated, true, requested);
        repository.lockForWrite();
        List<JsonNode> completed = repository.findAll().stream().map(value -> {
            if (!requested.contains(value.path("id").asText())) return value;
            ObjectNode asset = (ObjectNode) value.deepCopy();
            asset.put("status", "已处置");
            asset.remove(List.of("disposalPreviousStatus", "disposalId"));
            return asset;
        }).toList();
        replaceAll(completed, true, requested);
    }

    private boolean isLocalDisposalWorkflow(String action) {
        return legacySyncEnabled && legacySyncReadOnly && LOCAL_DISPOSAL_ACTIONS.contains(action);
    }

    @Transactional
    public JsonNode create(JsonNode draft) {
        return create(draft, Actor.SYSTEM);
    }

    @Transactional
    public JsonNode create(JsonNode draft, Actor actor) {
        assertWritable();
        if (draft == null) throw new IllegalArgumentException("Asset draft is required");
        return createMany(List.of(draft), actor).get(0);
    }

    @Transactional
    public JsonNode copy(String sourceAssetId, JsonNode requestedCopy) {
        return copy(sourceAssetId, requestedCopy, Actor.SYSTEM);
    }

    @Transactional
    public JsonNode copy(String sourceAssetId, JsonNode requestedCopy, Actor actor) {
        assertWritable();
        repository.lockForWrite();
        JsonNode source = repository.find(sourceAssetId);
        if (source == null) throw new IllegalArgumentException("Source asset was not found: " + sourceAssetId);
        if (requestedCopy == null || !requestedCopy.isObject()) {
            throw new IllegalArgumentException("Asset copy request must contain an item object");
        }
        ObjectNode draft = (ObjectNode) source.deepCopy();
        draft.put("id", "");
        draft.put("name", requiredText(requestedCopy, "name", 255));
        draft.put("owner", "未分配");
        draft.put("ownerSubject", "");
        draft.put("condition", "");
        draft.put("receiveDate", "");
        return createMany(List.of(draft), actor).get(0);
    }

    @Transactional
    public List<JsonNode> createMany(List<JsonNode> drafts) {
        return createMany(drafts, Actor.SYSTEM);
    }

    @Transactional
    public List<JsonNode> createMany(List<JsonNode> drafts, Actor actor) {
        assertWritable();
        if (drafts == null || drafts.isEmpty() || drafts.size() > MAX_IMPORT_ROWS) {
            throw new IllegalArgumentException("Asset import requires between 1 and " + MAX_IMPORT_ROWS + " rows");
        }
        repository.lockForWrite();
        List<JsonNode> assets = repository.findAll();
        Set<String> ids = new HashSet<>();
        Map<String, Set<String>> codeOwners = assetCodeOwners(assets);
        assets.forEach(item -> ids.add(item.path("id").asText()));
        List<JsonNode> prepared = new ArrayList<>();
        for (JsonNode draft : drafts) {
            if (draft == null || !draft.isObject()) throw new IllegalArgumentException("Asset draft must be an object");
            ObjectNode item = (ObjectNode) draft.deepCopy();
            String id = item.path("id").asText("").trim();
            if (id.isEmpty()) {
                Set<String> occupied = new HashSet<>(ids);
                occupied.addAll(codeOwners.keySet());
                id = codeGenerator.nextCode(item, occupied);
            }
            item.put("id", id);
            if (ids.contains(id)) throw new IllegalArgumentException("Asset id already exists: " + id);
            if (assetCodeConflicts(codeOwners, id)) throw new IllegalArgumentException("资产编码已存在: " + id);
            ids.add(id);
            addAssetCodeOwner(codeOwners, id, id);
            prepared.add(item);
        }
        Actor trustedActor = actor == null ? Actor.SYSTEM : actor;
        List<JsonNode> created = prepared.stream()
            .map(draft -> (JsonNode) buildAsset(draft, trustedActor))
            .toList();
        assets.addAll(0, created);
        replaceAll(assets);
        recordInitialOperations(created, trustedActor);
        return created;
    }

    private void assertWritable() {
        if (legacySyncEnabled && legacySyncReadOnly) {
            throw new ResponseStatusException(HttpStatus.LOCKED,
                "Asset catalog is read-only while legacy AMS is the source of truth");
        }
    }

    private ObjectNode buildAsset(JsonNode draft, Actor actor) {
        if (draft == null || !draft.isObject()) throw new IllegalArgumentException("Asset draft must be an object");
        Actor trustedActor = actor == null ? Actor.SYSTEM : actor;
        ObjectNode asset = mapper.createObjectNode();
        Set<String> allowed = Set.of("id", "name", "category", "type", "model", "sn", "assetTag", "image",
            "owner", "ownerSubject", "custodian", "department", "departmentUnionId", "location", "supplier",
            "supplierContact", "supplierPhone", "warrantyDate", "warrantyNote", "price", "rent", "purchaseDate",
            "receiveDate", "phone", "email", "purchaseMethod", "orderNo", "unit", "note", "brand", "company",
            "companyUnionId", "ownerCompany", "condition", "usageMonths", "financeCode");
        allowed.forEach(field -> { if (draft.has(field)) asset.set(field, draft.get(field)); });
        if (asset.path("custodian").asText("").trim().isEmpty()) {
            asset.put("custodian", trustedActor.name());
        }
        String category = requiredText(asset, "category", 128);
        String location = requiredText(asset, "location", 255);
        asset.put("category", category);
        asset.put("type", category);
        asset.put("location", location);
        String owner = asset.path("owner").asText("").trim();
        String condition = asset.path("condition").asText("").trim();
        boolean assigned = !owner.isBlank() && !"未分配".equals(owner);
        if (assigned) requiredText(asset, "ownerSubject", 191);
        asset.put("owner", assigned ? owner : "未分配");
        asset.put("status", Set.of("故障", "维修", "维修中").contains(condition) ? "维修中" : assigned ? "领用" : "空闲");
        ArrayNode lifecycle = mapper.createArrayNode();
        String operationTime = operationTimestamp();
        lifecycle.add(lifecycleEntry(operationTime, "资产入库", "通过新增资产表单录入", trustedActor));
        if (assigned) {
            lifecycle.add(lifecycleEntry(operationTime, "资产领用",
                owner + " 领用 " + asset.path("name").asText(), trustedActor));
        }
        asset.set("lifecycle", lifecycle);
        return asset;
    }

    private void applyCommand(String action, ObjectNode asset, JsonNode fields) {
        applyCommand(action, asset, fields, 0);
    }

    private void applyCommand(String action, ObjectNode asset, JsonNode fields, int cancelledApprovals) {
        String name = asset.path("name").asText();
        switch (action) {
            case "receive" -> {
                requireStatus(asset, ASSIGNABLE);
                boolean publicReceive = isPublicReceive(fields);
                String receiver = requiredField(fields, "receiver");
                String receiverSubject = requiredField(fields, "receiverSubject");
                String location = requiredField(fields, "location");
                boolean requiresSignature = workflowPolicy.requiresEmployeeSignature(
                    "RECEIVE", fields.path("selfServiceRequest").asBoolean(false));
                if (requiresSignature) {
                    // Nothing changes hands until the receiver signs: keep the asset idle
                    // and stage the assignment for receipt-sign.
                    snapshotReceipt(asset);
                    stagePendingReceipt(asset, "receive", fields, receiver, receiverSubject);
                    asset.put("status", "领用待签字");
                    lifecycle(asset, fields, "发起资产领用", name + " 待 " + receiver + " 签字确认");
                } else {
                    copyText(fields, asset, "department", "departmentUnionId", "company", "companyUnionId", "email", "note");
                    asset.put("location", location);
                    copyNonBlankText(fields, asset, "custodian");
                    asset.put("owner", receiver); asset.put("ownerSubject", receiverSubject);
                    clearLegacyOwnerState(asset);
                    asset.put("receiveType", publicReceive ? "公共领用" : "个人领用");
                    asset.put("publicReceive", publicReceive);
                    asset.put("legacyUseType", publicReceive ? 2 : 1);
                    asset.put("status", "领用");
                    asset.put("receiveDate", date(requiredField(fields, "date")));
                    lifecycle(asset, fields, "资产领用", receiver + " 领用 " + name);
                    clearReceiptSnapshot(asset);
                }
            }
            case "return" -> {
                requireStatus(asset, Set.of("领用"));
                String location = requiredField(fields, "location");
                copyText(fields, asset, "note");
                asset.put("location", location);
                asset.put("owner", "未分配"); asset.put("ownerSubject", ""); asset.put("status", "空闲");
                clearLegacyOwnerState(asset);
                asset.put("receiveDate", ""); asset.put("returnDate", date(requiredField(fields, "date")));
                lifecycle(asset, fields, "资产退库", requiredField(fields, "operator") + " 办理 " + name + " 退库");
            }
            case "borrow" -> {
                requireStatus(asset, ASSIGNABLE);
                String borrower = requiredField(fields, "borrower");
                String borrowerSubject = requiredField(fields, "borrowerSubject");
                String location = requiredField(fields, "location");
                boolean requiresSignature = workflowPolicy.requiresEmployeeSignature(
                    "BORROW", fields.path("selfServiceRequest").asBoolean(false));
                if (requiresSignature) {
                    snapshotReceipt(asset);
                    stagePendingReceipt(asset, "borrow", fields, borrower, borrowerSubject);
                    asset.put("status", "借用待签字");
                    lifecycle(asset, fields, "发起资产借用", name + " 待 " + borrower + " 签字确认");
                } else {
                    copyText(fields, asset, "department", "departmentUnionId", "company", "companyUnionId", "note");
                    asset.put("location", location);
                    copyNonBlankText(fields, asset, "custodian");
                    asset.put("owner", borrower); asset.put("ownerSubject", borrowerSubject);
                    clearLegacyOwnerState(asset);
                    asset.put("status", "借用");
                    asset.put("borrowDate", date(requiredField(fields, "date")));
                    String expected = fields.path("expectedReturnDates").path(asset.path("id").asText()).asText(fields.path("expectedReturnDate").asText());
                    asset.put("expectedReturnDate", date(expected));
                    lifecycle(asset, fields, "资产借用", borrower + " 借用 " + name);
                    clearReceiptSnapshot(asset);
                }
            }
            case "borrow-return" -> {
                requireStatus(asset, Set.of("借用", "借用中"));
                String location = requiredField(fields, "location");
                copyText(fields, asset, "note");
                asset.put("location", location);
                asset.put("owner", "未分配"); asset.put("ownerSubject", ""); asset.put("status", "空闲");
                clearLegacyOwnerState(asset);
                asset.put("borrowDate", ""); asset.put("expectedReturnDate", ""); asset.put("returnDate", date(requiredField(fields, "date")));
                lifecycle(asset, fields, "借用归还", requiredField(fields, "operator") + " 办理 " + name + " 归还");
            }
            case "handover" -> {
                requireStatus(asset, Set.of("领用", "借用", "借用中"));
                String receiver = requiredField(fields, "receiver");
                String receiverSubject = requiredField(fields, "receiverSubject");
                String location = requiredField(fields, "location");
                boolean publicArea = AssetPartyResolver.PUBLIC_AREA_SUBJECT.equals(receiverSubject);
                boolean requiresSignature = !publicArea && workflowPolicy.requiresEmployeeSignature(
                    "HANDOVER", fields.path("selfServiceRequest").asBoolean(false));
                snapshotReceipt(asset);
                if (requiresSignature) {
                    // The receiver becomes the owner only after signing; until then the
                    // original holder keeps the asset and the row shows 交接待签字.
                    stagePendingReceipt(asset, "handover", fields, receiver, receiverSubject);
                    asset.put("status", "交接待签字");
                    lifecycle(asset, fields, "发起资产交接", name + " 待 " + receiver + " 签字确认");
                } else {
                    copyText(fields, asset, "company", "companyUnionId", "department", "departmentUnionId", "note");
                    if (publicArea) {
                        asset.put("email", "");
                        asset.put("employeeCode", "");
                    } else {
                        asset.put("email", fields.path("email").asText(""));
                        asset.put("employeeCode", fields.path("employeeCode").asText(""));
                    }
                    asset.put("location", location);
                    asset.put("owner", receiver); asset.put("ownerSubject", receiverSubject);
                    clearLegacyOwnerState(asset);
                    asset.put("handoverDate", date(requiredField(fields, "date")));
                    asset.put("handoverType", fields.path("handoverType").asText("员工交接"));
                    asset.put("status", "领用");
                    lifecycle(asset, fields, publicArea ? "公共区域交接" : "资产交接", name + " 已交接至 " + receiver);
                    clearReceiptSnapshot(asset);
                }
            }
            case "handover-sign" -> {
                requireStatus(asset, Set.of("交接待签字"));
                String receiverSubject = asset.path("pendingReceipt").path("ownerSubject").asText("").trim();
                if (receiverSubject.isBlank()) receiverSubject = asset.path("ownerSubject").asText("").trim();
                String operatorSubject = fields.path("operatorSubject").asText("").trim();
                if (receiverSubject.isBlank() || operatorSubject.isBlank() || !receiverSubject.equals(operatorSubject)) {
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Only the designated handover receiver can sign this asset");
                }
                requiredSignatureImage(fields);
                applyPendingReceipt(asset);
                clearLegacyOwnerState(asset);
                asset.put("status", "领用");
                lifecycle(asset, fields, "交接签字", asset.path("owner").asText("接收人") + " 已确认交接");
                clearReceiptSnapshot(asset);
            }
            case "handover-cancel" -> {
                cancelPendingHandover(asset, fields, false);
            }
            case "handover-reject" -> {
                requiredField(fields, "reason");
                cancelPendingHandover(asset, fields, true);
            }
            case "admin-status" -> applyAdminStatus(asset, fields, cancelledApprovals);
            case "receipt-sign" -> completeReceipt(asset, fields);
            case "receipt-reject" -> rejectReceipt(asset, fields, false);
            case "receipt-cancel" -> rejectReceipt(asset, fields, true);
            case "borrow-delay" -> {
                requireStatus(asset, Set.of("借用", "借用中"));
                String expected = date(requiredField(fields, "expectedReturnDate"));
                asset.put("expectedReturnDate", expected);
                lifecycle(asset, fields, "借用延期", requiredField(fields, "operator") + " 延期 " + name + " 至 " + expected);
            }
            case "repair-start" -> {
                requireStatus(asset, Set.of("空闲", "闲置", "上架", "待验收", "领用", "借用", "借用中"));
                asset.put("repairPreviousStatus", asset.path("status").asText());
                asset.put("status", "维修中");
                asset.put("repairStartedAt", date(fields.path("date").asText()));
                lifecycle(asset, fields, "资产报修", requiredField(fields, "operator") + " 提交 " + name + " 维修");
            }
            case "repair-complete" -> {
                requireStatus(asset, Set.of("维修中"));
                String nextStatus = fields.path("restoreStatus").asText(asset.path("repairPreviousStatus").asText("空闲")).trim();
                if (nextStatus.isBlank() || "维修中".equals(nextStatus) || !ALLOWED_STATUS.contains(nextStatus)) {
                    nextStatus = "空闲";
                }
                asset.put("status", nextStatus);
                asset.remove(List.of("repairPreviousStatus", "repairStartedAt"));
                lifecycle(asset, fields, "维修归档", requiredField(fields, "operator") + " 完成 " + name + " 维修");
            }
            case "disposal-start" -> {
                requireStatus(asset, ASSIGNABLE);
                // Legacy AMS may retain an employee name on an idle asset
                // without an ECP owner subject. Normalize it before the
                // status changes to disposal-in-progress so validation does
                // not reject the disposal workflow.
                normalizeUnassignedUsage(asset);
                asset.put("disposalPreviousStatus", asset.path("status").asText("空闲"));
                asset.put("disposalId", requiredField(fields, "disposalId"));
                asset.put("status", "处置中");
                asset.put("disposalStartedAt", date(fields.path("date").asText()));
                lifecycle(asset, fields, "发起资产处置", requiredField(fields, "operator") + " 提交 " + name + " 处置");
            }
            case "disposal-complete" -> {
                requireStatus(asset, Set.of("处置中"));
                if (!requiredField(fields, "disposalId").equals(asset.path("disposalId").asText())) {
                    throw new IllegalArgumentException("Asset belongs to another disposal order: " + asset.path("id").asText());
                }
                asset.put("status", "已处置");
                asset.put("disposedAt", date(fields.path("date").asText()));
                lifecycle(asset, fields, "完成资产处置", requiredField(fields, "operator") + " 完成 " + name + " 处置");
            }
            case "disposal-cancel" -> {
                requireStatus(asset, Set.of("处置中", "已处置"));
                if (!requiredField(fields, "disposalId").equals(asset.path("disposalId").asText())) {
                    throw new IllegalArgumentException("Asset belongs to another disposal order: " + asset.path("id").asText());
                }
                String restored = asset.path("disposalPreviousStatus").asText("空闲");
                if (!ALLOWED_STATUS.contains(restored) || Set.of("处置中", "已处置").contains(restored)) restored = "空闲";
                asset.put("status", restored);
                asset.remove(List.of("disposalPreviousStatus", "disposalId", "disposalStartedAt", "disposedAt"));
                lifecycle(asset, fields, "取消资产处置", requiredField(fields, "operator") + " 取消 " + name + " 处置");
            }
            case "cancel-inbound" -> {
                requireStatus(asset, UNASSIGNED);
                String owner = asset.path("owner").asText("").trim();
                String ownerSubject = asset.path("ownerSubject").asText("").trim();
                if ((!owner.isBlank() && !"未分配".equals(owner)) || !ownerSubject.isBlank()) {
                    throw new IllegalArgumentException("Only unassigned assets can have inbound cancelled: " + asset.path("id").asText());
                }
                if ("已取消".equals(asset.path("inboundStatus").asText())) throw new IllegalArgumentException("Inbound order is already cancelled");
                asset.put("inboundStatus", "已取消");
                lifecycle(asset, fields, "取消入库", requiredField(fields, "operator") + " 取消资产入库单");
            }
            case "reference-edit" -> {
                boolean changed = false;
                if (fields.has("category")) {
                    String category = requiredField(fields, "category");
                    if (!category.equals(asset.path("category").asText())) {
                        asset.put("category", category);
                        asset.put("type", category);
                        changed = true;
                    }
                }
                if (fields.has("location")) {
                    String location = requiredField(fields, "location");
                    if (!location.equals(asset.path("location").asText())) {
                        asset.put("location", location);
                        changed = true;
                    }
                }
                if (changed) lifecycle(asset, fields, "基础数据联动", requiredField(fields, "description"));
            }
            case "edit", "batch-edit" -> {
                Set<String> forbiddenWorkflowFields = Set.of(
                    "owner", "ownerSubject", "receiveDate", "borrowDate", "returnDate", "expectedReturnDate",
                    "handoverDate", "handoverType", "status", "condition", "lifecycle", "operationHistory");
                Set<String> suppliedForbiddenFields = forbiddenWorkflowFields.stream()
                    .filter(fields::has)
                    .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
                if (!suppliedForbiddenFields.isEmpty()) {
                    throw new IllegalArgumentException(
                        "Workflow fields must be changed through a dedicated asset command: " + suppliedForbiddenFields);
                }
                Set<String> allowed;
                if ("batch-edit".equals(action)) {
                    allowed = new java.util.LinkedHashSet<>(Set.of(
                        "company", "department", "location", "custodian", "category", "brand", "ownerCompany",
                        "purchaseDate", "purchaseMethod", "unit", "orderNo", "note"));
                    Set<String> unsupported = new java.util.LinkedHashSet<>();
                    fields.fieldNames().forEachRemaining(field -> {
                        if (!"date".equals(field) && !allowed.contains(field)) unsupported.add(field);
                    });
                    if (!unsupported.isEmpty()) {
                        throw new IllegalArgumentException("批量修改不支持字段: " + unsupported);
                    }
                } else {
                    allowed = new java.util.LinkedHashSet<>(Set.of("company", "companyUnionId",
                        "department", "departmentUnionId", "name", "category", "type", "custodian", "brand", "model",
                        "ownerCompany", "location", "price", "purchaseDate", "purchaseMethod", "orderNo", "unit", "rent",
                        "financeCode", "note", "sn", "image"));
                    if (fields.has("image")) validateAssetImage(fields);
                }
                allowed.forEach(field -> {
                    if (!fields.has(field)) return;
                    if ("custodian".equals(field) && fields.path(field).asText("").trim().isEmpty()) return;
                    asset.set(field, fields.get(field));
                });
                if (fields.has("category")) {
                    String category = requiredField(fields, "category");
                    asset.put("category", category);
                    asset.put("type", category);
                }
                if (fields.has("location")) asset.put("location", requiredField(fields, "location"));
                lifecycle(asset, fields, "batch-edit".equals(action) ? "批量修改" : "资产编辑", "通过管理端更新资产信息");
            }
            case "stocktake-correction" -> {
                Set<String> allowed = Set.of("company", "department", "name", "category", "type", "custodian", "brand",
                    "model", "sn", "assetTag", "ownerCompany", "location", "price", "purchaseDate", "purchaseMethod", "rent", "note",
                    "condition", "image");
                allowed.forEach(field -> {
                    if (!fields.has(field)) return;
                    if ("custodian".equals(field) && fields.path(field).asText("").trim().isEmpty()) return;
                    asset.set(field, fields.get(field));
                });
                if (fields.has("category")) {
                    String category = requiredField(fields, "category");
                    asset.put("category", category);
                    asset.put("type", category);
                }
                if (fields.has("location")) asset.put("location", requiredField(fields, "location"));
                lifecycle(asset, fields, "盘点审核", fields.path("description").asText("盘点结果审核通过"));
            }
            default -> throw new IllegalArgumentException("Unsupported asset action: " + action);
        }
    }

    private boolean isPublicReceive(JsonNode fields) {
        return fields.path("publicReceive").asBoolean(false)
            || "公共领用".equals(fields.path("receiveType").asText())
            || AssetPartyResolver.PUBLIC_AREA_SUBJECT.equals(fields.path("receiverSubject").asText());
    }

    /**
     * AMS offboarding flags describe the owner that was synchronized from the
     * legacy system. Once a local command assigns the asset to someone else
     * they are stale, and would otherwise label the new owner as offboarded.
     */
    private void clearLegacyOwnerState(ObjectNode asset) {
        asset.remove("legacyOwnerJobStatus");
        asset.remove("ownerIsOffboarded");
        clearLegacyStatusState(asset);
    }

    /**
     * Once a local command changes the lifecycle state the AMS status snapshot
     * is stale. Dropping it keeps the catalog from showing the legacy label
     * (for example "领用中") after a local return or handover.
     */
    private void clearLegacyStatusState(ObjectNode asset) {
        asset.remove("legacyStatusDisplay");
        asset.remove("legacyStatusKind");
        asset.remove("legacyAssetStatus");
        asset.remove("legacyQuoteStatus");
        asset.remove("legacyStatusVerified");
    }

    private boolean isImportAction(String action) {
        return "update-import".equals(action) || "receive-import".equals(action);
    }

    private void recordInitialOperations(JsonNode created, Actor actor) {
        operationRepository.createMany(initialOperations(created, actor));
    }

    private void recordInitialOperations(List<JsonNode> created, Actor actor) {
        if (created == null || created.isEmpty()) return;
        List<ObjectNode> operations = new ArrayList<>();
        for (JsonNode asset : created) operations.addAll(initialOperations(asset, actor));
        operationRepository.createMany(operations);
    }

    private List<ObjectNode> initialOperations(JsonNode created, Actor actor) {
        ObjectNode asset = (ObjectNode) created;
        ObjectNode inboundFields = mapper.createObjectNode();
        inboundFields.put("date", date(asset.path("purchaseDate").asText()));
        putActor(inboundFields, actor);
        inboundFields.put("note", asset.path("note").asText(""));
        List<ObjectNode> operations = new ArrayList<>();
        operations.add(buildOperation(asset, null, inboundFields, "INBOUND", "ZCRK", "已完成"));
        if (!asset.path("ownerSubject").asText("").isBlank()) {
            ObjectNode assignmentFields = inboundFields.deepCopy();
            assignmentFields.put("receiver", asset.path("owner").asText());
            assignmentFields.put("receiverSubject", asset.path("ownerSubject").asText());
            String status = asset.path("status").asText();
            if (Set.of("借用", "借用中").contains(status)) {
                assignmentFields.put("date", date(asset.path("borrowDate").asText()));
                ObjectNode operation = buildOperation(asset, null, assignmentFields,
                    "BORROW", "JY", "待归还");
                operation.put("returnOrderId", operationId("GH", operation.path("date").asText()));
                operations.add(operation);
            } else if ("交接待签字".equals(status)) {
                assignmentFields.put("date", date(asset.path("handoverDate").asText()));
                operations.add(buildOperation(asset, null, assignmentFields, "HANDOVER", "JJ", "待签字"));
            } else {
                assignmentFields.put("date", date(asset.path("receiveDate").asText()));
                operations.add(buildOperation(asset, null, assignmentFields, "RECEIVE", "LY", "已完成"));
            }
        }
        return operations;
    }

    @Transactional
    public int backfillMissingOperationHistory() {
        int migrated = 0;
        for (JsonNode asset : repository.findAll()) {
            String assetId = asset.path("id").asText("").trim();
            if (!assetId.isEmpty() && !operationRepository.existsForAsset(assetId)) {
                recordInitialOperations(asset, Actor.SYSTEM);
                migrated++;
            }
        }
        return migrated;
    }

    private void recordCommandOperations(String action, Map<String, ObjectNode> after,
                                         Map<String, ObjectNode> before, JsonNode fields,
                                         Map<String, JsonNode> importOperations) {
        after.forEach((assetId, asset) -> {
            JsonNode commandFields = isImportAction(action)
                ? importOperations.get(assetId)
                : fields == null ? mapper.createObjectNode() : fields;
            String effectiveAction = "receive-import".equals(action) ? "receive" : action;
            ObjectNode previous = before.get(assetId);
            switch (effectiveAction) {
                case "receive" -> operationRepository.create(buildOperation(
                    asset, previous, commandFields, "RECEIVE", "LY",
                    "领用待签字".equals(asset.path("status").asText()) ? "待签字" : "已完成"));
                case "return" -> operationRepository.create(buildOperation(
                    asset, previous, commandFields, "RETURN", "TK", "已完成"));
                case "borrow" -> {
                    ObjectNode operation = buildOperation(asset, previous, commandFields, "BORROW", "JY",
                        "借用待签字".equals(asset.path("status").asText()) ? "待签字" : "待归还");
                    operation.put("returnOrderId", operationId("GH", operation.path("date").asText()));
                    operationRepository.create(operation);
                }
                case "borrow-return" -> {
                    ObjectNode borrowOperation = operationRepository.updateLatest(assetId, "BORROW", Set.of("待归还"), operation -> {
                        operation.put("status", "已归还");
                        operation.put("returnedAt", operationTimestamp());
                    });
                    ObjectNode returnOperation = buildOperation(
                        asset, previous, commandFields, "BORROW_RETURN", "GH", "已完成");
                    returnOperation.put("id", borrowOperation.path("returnOrderId").asText(returnOperation.path("id").asText()));
                    operationRepository.create(returnOperation);
                }
                case "handover" -> operationRepository.create(buildOperation(
                    asset, previous, commandFields, "HANDOVER", "JJ",
                    "交接待签字".equals(asset.path("status").asText()) ? "待签字" : "已完成"));
                case "handover-sign" -> {
                    String signatureImage = requiredSignatureImage(commandFields);
                    operationRepository.updateLatest(assetId, "HANDOVER", Set.of("待签字"), operation -> {
                        operation.put("status", "已完成");
                        operation.put("signedAt", operationTimestamp());
                        operation.put("signer", commandFields.path("operator").asText());
                        operation.put("signerSubject", commandFields.path("operatorSubject").asText());
                        operation.put("signatureImage", signatureImage);
                        operation.put("lastEventPreviousStatus", previous.path("status").asText());
                        operation.put("lastEventStatus", asset.path("status").asText());
                        operation.put("lastEventAt", operationTimestamp());
                    });
                }
                case "handover-cancel" -> updatePendingHandoverOperation(
                    assetId, commandFields, operation -> {
                        operation.put("status", "已取消");
                        operation.put("cancelledAt", operationTimestamp());
                        operation.put("cancelledBy", commandFields.path("operator").asText());
                        operation.put("lastEventPreviousStatus", previous.path("status").asText());
                        operation.put("lastEventStatus", asset.path("status").asText());
                        operation.put("lastEventAt", operationTimestamp());
                    });
                case "handover-reject" -> updatePendingHandoverOperation(
                    assetId, commandFields, operation -> {
                        operation.put("status", "已打回");
                        operation.put("rejectedAt", operationTimestamp());
                        operation.put("rejectedBy", commandFields.path("operator").asText());
                        operation.put("rejectionReason", commandFields.path("reason").asText());
                        operation.put("lastEventPreviousStatus", previous.path("status").asText());
                        operation.put("lastEventStatus", asset.path("status").asText());
                        operation.put("lastEventAt", operationTimestamp());
                    });
                case "receipt-sign" -> updateReceiptOperation(assetId, previous.path("status").asText(), Set.of("待签字"), operation -> {
                    operation.put("status", "BORROW".equals(operation.path("type").asText()) ? "待归还" : "已签字");
                    operation.put("signedAt", java.time.Instant.now().toString());
                    operation.put("signer", commandFields.path("operator").asText());
                    operation.put("signerSubject", commandFields.path("operatorSubject").asText());
                    operation.put("signatureImage", commandFields.path("signatureImage").asText());
                    operation.put("lastEventPreviousStatus", previous.path("status").asText());
                    operation.put("lastEventStatus", asset.path("status").asText());
                    operation.put("lastEventAt", operationTimestamp());
                });
                case "receipt-reject" -> updateReceiptOperation(assetId, previous.path("status").asText(), Set.of("待签字"), operation -> {
                    operation.put("status", "已打回");
                    operation.put("rejectedAt", java.time.Instant.now().toString());
                    operation.put("rejectedBy", commandFields.path("operator").asText());
                    operation.put("rejectionReason", commandFields.path("reason").asText());
                    operation.put("lastEventPreviousStatus", previous.path("status").asText());
                    operation.put("lastEventStatus", asset.path("status").asText());
                    operation.put("lastEventAt", operationTimestamp());
                });
                case "receipt-cancel" -> updateReceiptOperation(assetId, previous.path("status").asText(), Set.of("待签字"), operation -> {
                    operation.put("status", "已终止");
                    operation.put("cancelledAt", java.time.Instant.now().toString());
                    operation.put("cancelledBy", commandFields.path("operator").asText());
                    operation.put("lastEventPreviousStatus", previous.path("status").asText());
                    operation.put("lastEventStatus", asset.path("status").asText());
                    operation.put("lastEventAt", operationTimestamp());
                });
                case "borrow-delay" -> operationRepository.updateLatest(
                    assetId, "BORROW", Set.of("待归还"), operation -> {
                        operation.put("expectedReturnDate", asset.path("expectedReturnDate").asText());
                        operation.put("updatedAt", java.time.Instant.now().toString());
                    });
                case "repair-start", "repair-complete", "disposal-start", "disposal-complete", "disposal-cancel" -> {
                    // Repair state is represented by the repair business record and asset audit log.
                }
                case "cancel-inbound" -> operationRepository.updateLatest(
                    assetId, "INBOUND", Set.of("已完成"), operation -> {
                        operation.put("status", "已取消");
                        operation.put("cancelledAt", operationTimestamp());
                    });
                default -> {
                    // Metadata edits do not create lifecycle orders.
                }
            }
        });
    }

    private ObjectNode buildOperation(ObjectNode asset, ObjectNode previous, JsonNode fields,
                                      String type, String prefix, String status) {
        String operationDate = date(fields.path("date").asText(asset.path("purchaseDate").asText()));
        ObjectNode operation = mapper.createObjectNode();
        operation.put("id", operationId(prefix, operationDate));
        operation.put("createdAt", java.time.Instant.now().toString());
        operation.put("assetId", asset.path("id").asText());
        operation.put("type", type);
        operation.put("status", status);
        operation.put("initialStatus", status);
        operation.put("date", operationDate);
        operation.put("assetStatusBefore", previous == null ? "" : previous.path("status").asText());
        operation.put("assetStatusAfter", asset.path("status").asText());
        operation.put("operator", fields.path("operator").asText("未提供操作人"));
        operation.put("operatorSubject", fields.path("operatorSubject").asText(""));
        operation.put("approver", fields.path("approver").asText(""));
        operation.put("approverSubject", fields.path("approverSubject").asText(""));
        operation.put("requestOperator", fields.path("requestOperator").asText(""));
        operation.put("requestOperatorSubject", fields.path("requestOperatorSubject").asText(""));
        operation.put("party", operationParty(type, asset, previous));
        operation.put("partySubject", operationPartySubject(type, asset, previous));
        operation.put("previousParty", previous == null ? "" : previous.path("owner").asText(""));
        operation.put("previousPartySubject", previous == null ? "" : previous.path("ownerSubject").asText(""));
        operation.put("previousEmail", previous == null ? "" : previous.path("email").asText(""));
        operation.put("previousCompany", previous == null ? "" : previous.path("company").asText(""));
        operation.put("previousDepartment", previous == null ? "" : previous.path("department").asText(""));
        if ("HANDOVER".equals(type)) {
            operation.put("handoverType", fields.path("handoverType").asText(asset.path("handoverType").asText("")));
            operation.put("previousCompany", previous == null ? "" : previous.path("company").asText(""));
            operation.put("previousDepartment", previous == null ? "" : previous.path("department").asText(""));
            operation.put("previousLocation", previous == null ? "" : previous.path("location").asText(""));
            operation.put("assetOwnerCompany", asset.path("ownerCompany").asText(asset.path("company").asText("")));
        }
        JsonNode usageSource = Set.of("RETURN", "BORROW_RETURN").contains(type) && previous != null
            ? previous : asset;
        operation.put("company", usageSource.path("company").asText(""));
        operation.put("department", usageSource.path("department").asText(""));
        operation.put("employeeCode", usageSource.path("employeeCode").asText(""));
        operation.put("phone", usageSource.path("phone").asText(""));
        // Signature-blocked assignments keep the previous owner's mailbox on the asset,
        // so the operation must read the staged receiver's contact details.
        String email = usageSource.path("email").asText("");
        if (PENDING_SIGNATURE_STATUSES.contains(asset.path("status").asText())) {
            String pendingEmail = asset.path("pendingReceipt").path("email").asText("").trim();
            if (!pendingEmail.isEmpty()) email = pendingEmail;
        }
        operation.put("email", email);
        operation.put("location", asset.path("location").asText(""));
        operation.put("previousLocation", previous == null ? "" : previous.path("location").asText(""));
        operation.put("assetCode", asset.path("assetCode").asText(asset.path("legacyAssetCode").asText("")));
        operation.put("note", fields.path("note").asText(asset.path("note").asText("")));
        operation.put("expectedReturnDate", asset.path("expectedReturnDate").asText(""));
        operation.put("assetName", asset.path("name").asText(""));
        operation.put("assetCategory", asset.path("category").asText(""));
        operation.put("assetBrand", asset.path("brand").asText(""));
        operation.put("assetModel", asset.path("model").asText(""));
        operation.put("assetSn", asset.path("sn").asText(""));
        operation.put("assetPrice", asset.path("price").asDouble(0));
        operation.put("noticeContent", workflowPolicy.noticeContent(
            type, fields.path("selfServiceRequest").asBoolean(false)));
        return operation;
    }

    private void updateReceiptOperation(String assetId, String pendingStatus, Set<String> statuses,
                                        java.util.function.Consumer<ObjectNode> mutation) {
        operationRepository.updateLatest(assetId, receiptType(pendingStatus), statuses, mutation);
    }

    private void updatePendingHandoverOperation(String assetId, JsonNode fields,
                                                java.util.function.Consumer<ObjectNode> mutation) {
        String operationId = fields.path("operationId").asText("").trim();
        if (operationId.isBlank()) {
            operationRepository.updateLatest(assetId, "HANDOVER", Set.of("待签字"), mutation);
        } else {
            operationRepository.update(operationId, assetId, "HANDOVER", Set.of("待签字"), mutation);
        }
    }

    private String receiptType(String status) {
        return switch (status) {
            case "领用待签字" -> "RECEIVE";
            case "借用待签字" -> "BORROW";
            case "交接待签字" -> "HANDOVER";
            default -> throw new IllegalArgumentException("Asset is not waiting for employee signature");
        };
    }

    private void completeReceipt(ObjectNode asset, JsonNode fields) {
        String type = receiptType(asset.path("status").asText());
        requireDesignatedRecipient(asset, fields);
        requiredSignatureImage(fields);
        applyPendingReceipt(asset);
        clearLegacyOwnerState(asset);
        asset.put("status", "BORROW".equals(type) ? "借用" : "领用");
        lifecycle(asset, fields, "员工签收", asset.path("owner").asText("接收人") + " 已签字确认");
        clearReceiptSnapshot(asset);
    }

    private String requiredSignatureImage(JsonNode fields) {
        String signatureImage = fields.path("signatureImage").asText("").trim();
        if (!signatureImage.matches("^data:image/(png|jpeg);base64,[A-Za-z0-9+/=]+$") || signatureImage.length() > 700_000) {
            throw new IllegalArgumentException("A valid PNG or JPEG signature image is required");
        }
        return signatureImage;
    }

    private void rejectReceipt(ObjectNode asset, JsonNode fields, boolean cancelledByAdministrator) {
        receiptType(asset.path("status").asText());
        if (!cancelledByAdministrator) {
            requireDesignatedRecipient(asset, fields);
            requiredField(fields, "reason");
        }
        restoreReceiptSnapshot(asset);
        lifecycle(asset, fields, cancelledByAdministrator ? "终止签收" : "签收打回",
            cancelledByAdministrator
                ? requiredField(fields, "operator") + " 终止待签收单"
                : requiredField(fields, "operator") + " 打回待签收单");
        clearReceiptSnapshot(asset);
    }

    private void cancelPendingHandover(ObjectNode asset, JsonNode fields, boolean rejectedByReceiver) {
        ObjectNode operation = pendingHandoverOperation(asset, fields);
        if (rejectedByReceiver) {
            String receiverSubject = operation.path("partySubject").asText("").trim();
            String operatorSubject = fields.path("operatorSubject").asText("").trim();
            if (receiverSubject.isBlank() || operatorSubject.isBlank() || !receiverSubject.equals(operatorSubject)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Only the designated handover receiver can reject this handover");
            }
        }
        if (!isCurrentPendingHandover(asset, operation)) return;

        restoreReceiptSnapshot(asset);
        lifecycle(asset, fields, rejectedByReceiver ? "交接打回" : "取消交接",
            rejectedByReceiver
                ? requiredField(fields, "operator") + " 打回交接单"
                : requiredField(fields, "operator") + " 取消交接单");
        clearReceiptSnapshot(asset);
    }

    /**
     * Administrator recovery for an asset blocked in a signature or approval
     * workflow. Open approval requests and operations are terminated before the
     * requested target status is applied without replaying the original
     * workflow.
     */
    private void applyAdminStatus(ObjectNode asset, JsonNode fields, int cancelledApprovals) {
        String previousStatus = asset.path("status").asText().trim();
        if (!ADMIN_ADJUSTABLE_WORKFLOW_STATUSES.contains(previousStatus)) {
            throw new IllegalArgumentException(
                "Only assets waiting for signature or approval can be adjusted by an administrator: "
                    + asset.path("id").asText());
        }
        String targetStatus = fields.path("targetStatus").asText("").trim();
        if (!Set.of("空闲", "领用", "借用").contains(targetStatus)) {
            throw new IllegalArgumentException("Unsupported administrator status: " + targetStatus);
        }
        String operator = requiredField(fields, "operator");
        String note = requiredField(fields, "note");
        String owner = asset.path("owner").asText("").trim();
        String ownerSubject = asset.path("ownerSubject").asText("").trim();
        boolean ownerOverride = fields.has("owner") || fields.has("ownerSubject");
        // A signature-blocked assignment kept the asset with its previous owner, so the
        // staged receiver is the only usable owner when an administrator completes it.
        if (!ownerOverride && PENDING_SIGNATURE_STATUSES.contains(previousStatus)) {
            String pendingOwner = asset.path("pendingReceipt").path("owner").asText("").trim();
            String pendingSubject = asset.path("pendingReceipt").path("ownerSubject").asText("").trim();
            if (!pendingOwner.isBlank() && !pendingSubject.isBlank()) {
                owner = pendingOwner;
                ownerSubject = pendingSubject;
            }
        }
        if (!"空闲".equals(targetStatus)) {
            if (ownerOverride) {
                owner = fields.path("owner").asText("").trim();
                ownerSubject = fields.path("ownerSubject").asText("").trim();
                if (owner.isBlank() || ownerSubject.isBlank()) {
                    throw new IllegalArgumentException("使用人和 ECP 人员标识必须同时提供");
                }
            }
            if (owner.isBlank() || ownerSubject.isBlank()) {
                throw new IllegalArgumentException("资产缺少当前接收人，无法调整为" + targetStatus + "，请选择空闲或重新选择使用人");
            }
        }
        String previousOwner = asset.path("owner").asText("").trim();

        terminateOpenOperations(asset, previousStatus, targetStatus, operator, note);

        if ("空闲".equals(targetStatus)) {
            asset.put("status", "空闲");
            asset.put("owner", "未分配");
            asset.put("ownerSubject", "");
            normalizeUnassignedUsage(asset);
        } else {
            asset.put("owner", owner);
            asset.put("ownerSubject", ownerSubject);
            copyText(fields, asset, "company", "companyUnionId", "department", "departmentUnionId", "employeeCode", "email");
            asset.put("status", targetStatus);
            if ("领用".equals(targetStatus)) {
                asset.put("receiveDate", date(fields.path("date").asText()));
                asset.put("borrowDate", "");
                asset.put("expectedReturnDate", "");
            } else {
                asset.put("borrowDate", date(fields.path("date").asText()));
                asset.put("receiveDate", "");
                asset.put("expectedReturnDate", date(requiredField(fields, "expectedReturnDate")));
            }
        }
        clearReceiptSnapshot(asset);
        clearStaleWorkflowFields(asset, targetStatus);
        // The administrator command is authoritative for the new owner. Drop
        // the previous AMS offboarding snapshot together with its status labels;
        // otherwise a healthy employee can inherit the previous owner's 离职 badge.
        clearLegacyOwnerState(asset);
        String ownerChange = !"空闲".equals(targetStatus) && !previousOwner.equals(owner)
            ? "，使用人 " + (previousOwner.isBlank() ? "未分配" : previousOwner) + " → " + owner : "";
        String approvalChange = cancelledApprovals > 0
            ? "，终止 " + cancelledApprovals + " 个关联审批单" : "";
        lifecycle(asset, fields, "管理员状态调整",
            operator + " 将 " + asset.path("name").asText() + " 从 " + previousStatus + " 调整为 " + targetStatus
                + ownerChange + approvalChange + (note.isBlank() ? "" : "：" + note));
    }

    private void terminateOpenOperations(ObjectNode asset, String previousStatus, String targetStatus,
                                         String operator, String note) {
        if (operationRepository == null) return;
        try {
            operationRepository.terminateOpenForAsset(asset.path("id").asText(), OPEN_OPERATION_STATUSES,
                operation -> {
                    operation.put("status", "已终止");
                    operation.put("cancelledAt", operationTimestamp());
                    operation.put("cancelledBy", operator);
                    operation.put("cancellationReason", note.isBlank() ? "管理员调整资产状态" : note);
                    operation.put("lastEventPreviousStatus", previousStatus);
                    operation.put("lastEventStatus", targetStatus);
                    operation.put("lastEventAt", operationTimestamp());
                });
        } catch (IllegalStateException ignored) {
            // Legacy workflow rows can be missing an open operation record.
        }
    }

    private ObjectNode pendingHandoverOperation(ObjectNode asset, JsonNode fields) {
        String operationId = fields.path("operationId").asText("").trim();
        ObjectNode operation = operationId.isBlank()
            ? operationRepository.findLatest(asset.path("id").asText(), "HANDOVER", Set.of("待签字"))
            : operationRepository.find(operationId);
        if (!asset.path("id").asText().equals(operation.path("assetId").asText())
            || !"HANDOVER".equals(operation.path("type").asText())
            || !"待签字".equals(operation.path("status").asText())) {
            throw new IllegalStateException("Asset handover is no longer waiting for signature");
        }
        return operation;
    }

    private boolean isCurrentPendingHandover(ObjectNode asset, ObjectNode operation) {
        String receiverSubject = asset.path("pendingReceipt").path("ownerSubject").asText("").trim();
        if (receiverSubject.isBlank()) receiverSubject = asset.path("ownerSubject").asText("").trim();
        return "交接待签字".equals(asset.path("status").asText())
            && receiverSubject.equals(operation.path("partySubject").asText(""))
            && asset.has("handoverPreviousStatus")
            && asset.has("handoverPreviousOwner")
            && asset.has("handoverPreviousOwnerSubject");
    }

    private void rejectWorkflowChangesDuringPendingSignature(JsonNode previous, ObjectNode replacement) {
        if (previous == null || !PENDING_SIGNATURE_STATUSES.contains(previous.path("status").asText())) return;
        Set<String> protectedFields = Set.of("owner", "ownerSubject", "company", "companyUnionId", "department",
            "departmentUnionId", "location", "status", "receiveDate", "borrowDate", "expectedReturnDate",
            "handoverDate", "handoverType");
        boolean changed = protectedFields.stream()
            .anyMatch(field -> !previous.path(field).asText("").equals(replacement.path(field).asText("")));
        if (changed) {
            throw new IllegalArgumentException("Asset is waiting for employee signature and cannot be changed by catalog replacement: "
                + previous.path("id").asText());
        }
    }

    private void requireDesignatedRecipient(ObjectNode asset, JsonNode fields) {
        String receiverSubject = asset.path("pendingReceipt").path("ownerSubject").asText("").trim();
        if (receiverSubject.isBlank()) receiverSubject = asset.path("ownerSubject").asText("").trim();
        String operatorSubject = fields.path("operatorSubject").asText("").trim();
        if (receiverSubject.isBlank() || operatorSubject.isBlank() || !receiverSubject.equals(operatorSubject)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Only the designated recipient can process this receipt");
        }
    }

    private String operationParty(String type, ObjectNode asset, ObjectNode previous) {
        String pending = asset.path("pendingReceipt").path("owner").asText("").trim();
        if (!pending.isEmpty() && PENDING_SIGNATURE_STATUSES.contains(asset.path("status").asText())) return pending;
        return switch (type) {
            case "RETURN", "BORROW_RETURN" -> previous == null ? "" : previous.path("owner").asText("");
            default -> asset.path("owner").asText("");
        };
    }

    private String operationPartySubject(String type, ObjectNode asset, ObjectNode previous) {
        String pending = asset.path("pendingReceipt").path("ownerSubject").asText("").trim();
        if (!pending.isEmpty() && PENDING_SIGNATURE_STATUSES.contains(asset.path("status").asText())) return pending;
        return switch (type) {
            case "RETURN", "BORROW_RETURN" -> previous == null ? "" : previous.path("ownerSubject").asText("");
            default -> asset.path("ownerSubject").asText("");
        };
    }

    private String operationId(String prefix, String value) {
        String compactDate = date(value).replace("-", "");
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
        return prefix + compactDate + suffix;
    }

    private Map<String, JsonNode> importOperations(Set<String> assetIds, JsonNode fields) {
        JsonNode operations = fields == null ? null : fields.get("operations");
        if (operations == null || !operations.isObject()) {
            throw new IllegalArgumentException("Asset import command requires an operations object");
        }
        Set<String> operationIds = new LinkedHashSet<>();
        operations.fieldNames().forEachRemaining(operationIds::add);
        if (!operationIds.equals(assetIds)) {
            Set<String> missing = new LinkedHashSet<>(assetIds);
            missing.removeAll(operationIds);
            Set<String> extra = new LinkedHashSet<>(operationIds);
            extra.removeAll(assetIds);
            throw new IllegalArgumentException("Asset import operations must exactly match asset ids; missing="
                + missing + ", extra=" + extra);
        }
        Actor actor = actorFrom(fields);
        Map<String, JsonNode> result = new LinkedHashMap<>();
        assetIds.forEach(assetId -> {
            JsonNode operation = operations.get(assetId);
            if (operation == null || !operation.isObject()) {
                throw new IllegalArgumentException("Asset import operation must be an object: " + assetId);
            }
            ObjectNode normalized = (ObjectNode) operation.deepCopy();
            putActor(normalized, actor);
            result.put(assetId, normalized);
        });
        return result;
    }

    @Transactional
    public int applyReferenceChanges(PortalReferenceCatalog.ReferenceChange change) {
        return applyReferenceChanges(change, Actor.SYSTEM);
    }

    @Transactional
    public int applyReferenceChanges(PortalReferenceCatalog.ReferenceChange change, Actor actor) {
        if (change == null || !change.applies()) return 0;
        boolean location = "location".equals(change.field());
        Set<String> allowedLocationNames = location ? referenceCatalog.locationNames() : Set.of();
        repository.lockForWrite();
        List<JsonNode> assets = repository.findAll();
        int changed = 0;
        for (int index = 0; index < assets.size(); index++) {
            JsonNode source = assets.get(index);
            String current = source.path(change.field()).asText("").trim();
            String currentPath = location ? referenceCatalog.locationPath(current).orElse(current) : current;
            String replacement = change.replacements().get(currentPath);
            if (replacement == null) replacement = change.replacements().get(current);
            if (replacement == null && location) {
                replacement = uniqueReplacementByLeaf(current, change);
            }
            String currentLeaf = PortalReferenceCatalog.leafName(current);
            boolean removed = change.removed().contains(currentPath)
                || change.removed().contains(current)
                || (location && change.removed().stream()
                    .anyMatch(value -> PortalReferenceCatalog.leafName(value).equals(currentLeaf)));
            if (removed) {
                throw new IllegalArgumentException("Cannot remove server catalog value referenced by asset "
                    + source.path("id").asText() + ": " + current);
            }
            ObjectNode asset = (ObjectNode) source.deepCopy();
            String nextValue = replacement == null ? current
                : location ? PortalReferenceCatalog.leafName(replacement) : replacement;
            if (replacement != null && !nextValue.equals(current)) {
                asset.put(change.field(), nextValue);
                if ("category".equals(change.field())) asset.put("type", replacement);
                ObjectNode fields = mapper.createObjectNode();
                fields.put("date", java.time.LocalDate.now().toString());
                putActor(fields, actor);
                lifecycle(asset, fields, "基础数据联动", ("category".equals(change.field()) ? "资产分类" : "所在位置")
                    + "由 " + current + " 更新为 " + nextValue);
                assets.set(index, asset);
                current = nextValue;
                changed++;
            }
            boolean valid = location
                ? allowedLocationNames.contains(current)
                : change.allowedValues().contains(current);
            if (current.isBlank() || !valid) {
                throw new IllegalArgumentException("Asset " + source.path("id").asText()
                    + " references a value outside the server catalog: " + current);
            }
        }
        if (changed > 0) replaceAll(assets);
        return changed;
    }

    private String uniqueReplacementByLeaf(String current, PortalReferenceCatalog.ReferenceChange change) {
        String leaf = PortalReferenceCatalog.leafName(current);
        List<String> matches = change.replacements().entrySet().stream()
            .filter(entry -> PortalReferenceCatalog.leafName(entry.getKey()).equals(leaf))
            .map(Map.Entry::getValue)
            .distinct()
            .toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private void requireStatus(ObjectNode asset, Set<String> allowed) {
        if (!allowed.contains(asset.path("status").asText())) throw new IllegalArgumentException("Asset is not eligible for this operation: " + asset.path("id").asText());
    }

    private void normalizeUnassignedUsage(JsonNode source) {
        if (source == null || !source.isObject()) return;
        String status = source.path("status").asText();
        boolean disposalAsset = Set.of("处置中", "已处置").contains(status);
        if (!UNASSIGNED.contains(status) && !disposalAsset) return;
        ObjectNode asset = (ObjectNode) source;
        asset.put("owner", "未分配");
        CURRENT_USAGE_FIELDS.forEach(field -> asset.put(field, ""));
        clearReceiptSnapshot(asset);
    }

    private void clearStaleWorkflowFields(ObjectNode asset, String status) {
        if (!"维修中".equals(status)) {
            asset.remove(List.of("repairPreviousStatus", "repairStartedAt"));
        }
        if (!Set.of("处置中", "已处置").contains(status)) {
            asset.remove(List.of("disposalPreviousStatus", "disposalId", "disposalStartedAt", "disposedAt"));
        }
        if (!Set.of("领用待签字", "借用待签字", "交接待签字").contains(status)) {
            clearReceiptSnapshot(asset);
        }
        if (!Set.of("审批中", "领用审批中", "借用审批中", "交接审批中", "退库审批中", "归还审批中", "维修审批中")
            .contains(status)) {
            asset.remove(List.of("approvalRequestId", "approvalRequestType"));
        }
    }

    private void snapshotReceipt(ObjectNode asset) {
        snapshot(asset, "owner");
        snapshot(asset, "ownerSubject");
        snapshot(asset, "company");
        snapshot(asset, "companyUnionId");
        snapshot(asset, "department");
        snapshot(asset, "departmentUnionId");
        snapshot(asset, "location");
        snapshot(asset, "status");
        snapshot(asset, "receiveDate");
        snapshot(asset, "borrowDate");
        snapshot(asset, "expectedReturnDate");
    }

    private static final List<String> PENDING_RECEIPT_FIELDS = List.of(
        "email", "employeeCode", "company", "companyUnionId", "department", "departmentUnionId",
        "location", "note", "receiveType", "publicReceive", "legacyUseType",
        "receiveDate", "borrowDate", "expectedReturnDate", "handoverDate", "handoverType");

    /**
     * Records the assignment that takes effect on signature. The asset keeps its
     * current owner until then, so a half-finished workflow never moves the asset.
     */
    private void stagePendingReceipt(ObjectNode asset, String action, JsonNode fields,
                                     String owner, String ownerSubject) {
        ObjectNode pending = mapper.createObjectNode();
        pending.put("action", action);
        pending.put("owner", owner);
        pending.put("ownerSubject", ownerSubject);
        for (String field : PENDING_RECEIPT_FIELDS) {
            if (fields.has(field)) pending.set(field, fields.get(field).deepCopy());
        }
        // Receiving or borrowing may assign the category administrator. A handover
        // changes the user, not the asset administrator, and must keep the original.
        if (Set.of("receive", "borrow").contains(action)) {
            String custodian = fields.path("custodian").asText("").trim();
            if (!custodian.isEmpty()) pending.put("custodian", custodian);
        }
        String operationDate = date(fields.path("date").asText(""));
        switch (action) {
            case "receive" -> {
                pending.put("receiveDate", operationDate);
                boolean publicReceive = isPublicReceive(fields);
                pending.put("receiveType", publicReceive ? "公共领用" : "个人领用");
                pending.put("publicReceive", publicReceive);
                pending.put("legacyUseType", publicReceive ? 2 : 1);
            }
            case "borrow" -> {
                pending.put("borrowDate", operationDate);
                String expected = fields.path("expectedReturnDates").path(asset.path("id").asText(""))
                    .asText(fields.path("expectedReturnDate").asText());
                pending.put("expectedReturnDate", date(expected));
            }
            case "handover" -> {
                pending.put("handoverDate", operationDate);
                pending.put("handoverType", fields.path("handoverType").asText("员工交接"));
            }
            default -> {
            }
        }
        asset.set("pendingReceipt", pending);
    }

    private void applyPendingReceipt(ObjectNode asset) {
        JsonNode pending = asset.get("pendingReceipt");
        if (pending == null || !pending.isObject()) return;
        pending.fields().forEachRemaining(entry -> {
            if ("action".equals(entry.getKey())) return;
            asset.set(entry.getKey(), entry.getValue().deepCopy());
        });
        asset.remove("pendingReceipt");
    }

    private void snapshot(ObjectNode asset, String field) {
        asset.put("handoverPrevious" + Character.toUpperCase(field.charAt(0)) + field.substring(1),
            asset.path(field).asText(""));
    }

    private void restoreReceiptSnapshot(ObjectNode asset) {
        restore(asset, "owner", true);
        restore(asset, "ownerSubject", true);
        restore(asset, "company", false);
        restore(asset, "companyUnionId", false);
        restore(asset, "department", false);
        restore(asset, "departmentUnionId", false);
        restore(asset, "location", true);
        restore(asset, "status", true);
        restore(asset, "receiveDate", false);
        restore(asset, "borrowDate", false);
        restore(asset, "expectedReturnDate", false);
    }

    private void restore(ObjectNode asset, String field, boolean required) {
        String snapshotField = "handoverPrevious" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
        if (required && !asset.has(snapshotField)) {
            throw new IllegalStateException("Handover snapshot is incomplete: " + snapshotField);
        }
        asset.put(field, asset.path(snapshotField).asText(""));
    }

    private void clearReceiptSnapshot(ObjectNode asset) {
        Set.of("Owner", "OwnerSubject", "Company", "CompanyUnionId", "Department", "DepartmentUnionId", "Location", "Status",
                "ReceiveDate", "BorrowDate", "ExpectedReturnDate")
            .forEach(field -> asset.remove("handoverPrevious" + field));
        asset.remove("pendingReceipt");
    }

    private String requiredField(JsonNode fields, String name) {
        String value = fields.path(name).asText("").trim();
        if (value.isBlank()) throw new IllegalArgumentException("Asset command field is required: " + name);
        return value;
    }

    private void copyText(JsonNode fields, ObjectNode asset, String... names) {
        for (String name : names) if (fields.has(name)) asset.put(name, fields.path(name).asText());
    }

    private void copyNonBlankText(JsonNode fields, ObjectNode asset, String name) {
        String value = fields.path(name).asText("").trim();
        if (!value.isEmpty()) asset.put(name, value);
    }

    private String date(String value) {
        if (value == null || value.isBlank()) return java.time.LocalDate.now().toString();
        try {
            return java.time.LocalDate.parse(value).toString();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("日期格式不正确，请使用 YYYY-MM-DD：" + value);
        }
    }

    private String normalizeReplacementStatus(String value) {
        return switch (value) {
            case "在用", "领用中" -> "领用";
            case "借用中" -> "借用";
            case "领用审批中", "借用审批中", "交接审批中", "退库审批中", "归还审批中", "维修审批中" -> value;
            default -> value;
        };
    }

    private void lifecycle(ObjectNode asset, JsonNode fields, String action, String description) {
        ArrayNode history = asset.path("lifecycle").isArray() ? (ArrayNode) asset.path("lifecycle") : mapper.createArrayNode();
        history.add(lifecycleEntry(operationTimestamp(), action, description, actorFrom(fields)));
        asset.set("lifecycle", history);
    }

    private ArrayNode lifecycleEntry(String time, String action, String description, Actor actor) {
        Actor value = actor == null ? Actor.SYSTEM : actor;
        return mapper.createArrayNode().add(time).add(action).add(description)
            .add(value.name()).add(value.subject()).add(value.account());
    }

    private Actor actorFrom(JsonNode fields) {
        if (fields == null) return new Actor("未提供操作人", "", "");
        String name = fields.path("operator").asText("").trim();
        if (name.isBlank()) return new Actor("未提供操作人", "", "");
        return new Actor(name, fields.path("operatorAccount").asText(""),
            fields.path("operatorSubject").asText(""));
    }

    private String operationTimestamp() {
        return OPERATION_TIME_FORMATTER.format(Instant.now());
    }

    private void validate(JsonNode asset, JsonNode existing, Set<String> ids,
                          Set<String> allowedCategories, Set<String> allowedLocations) {
        if (asset == null || !asset.isObject()) throw new IllegalArgumentException("Every asset must be an object");
        ObjectNode assetNode = (ObjectNode) asset;
        String id = requiredText(asset, "id", 191);
        requiredText(asset, "name", 255);
        String category = requiredText(asset, "category", 128);
        String location = requiredText(asset, "location", 255);
        if (!allowedCategories.contains(category)) {
            String previousCategory = existing == null ? "" : existing.path("category").asText("").trim();
            if (!category.equals(previousCategory)) {
                throw new IllegalArgumentException("Asset category is not present in the server catalog: " + category);
            }
        }
        assetNode.put("location", normalizeLocation(location, existing, allowedLocations));
        String status = requiredText(asset, "status", 32);
        String owner = asset.path("owner").asText("").trim();
        boolean usageStatus = !UNASSIGNED.contains(status) && !Set.of("处置中", "已处置").contains(status);
        if (usageStatus && !owner.isBlank() && !"未分配".equals(owner)) requiredText(asset, "ownerSubject", 191);
        if (!ids.add(id)) throw new IllegalArgumentException("Duplicate asset id: " + id);
        if (!id.matches("[A-Za-z0-9._:/-]+")) throw new IllegalArgumentException("Invalid asset id: " + id);
        if (!ALLOWED_STATUS.contains(status)) throw new IllegalArgumentException("Unsupported asset status: " + status);
        validateMoney(asset, "price");
        validateMoney(asset, "rent");
        validateAssetImage(asset);

        JsonNode lifecycle = asset.path("lifecycle");
        if (!lifecycle.isMissingNode() && !lifecycle.isArray()) {
            throw new IllegalArgumentException("Asset lifecycle must be an array: " + id);
        }
        if (lifecycle.size() > 500) throw new IllegalArgumentException("Asset lifecycle is too large: " + id);
        if (existing != null && lifecycle.size() < existing.path("lifecycle").size()) {
            throw new IllegalArgumentException("Asset lifecycle cannot be truncated: " + id);
        }
        if (existing != null) validateStatusTransition(id, existing.path("status").asText(), status);
    }

    private String normalizeLocation(String location, JsonNode existing, Set<String> allowedLocations) {
        String normalized = PortalReferenceCatalog.normalizeLocation(location);
        if (allowedLocations.contains(normalized)) return normalized;
        String leaf = PortalReferenceCatalog.leafName(normalized);
        if (!leaf.equals(normalized)) {
            if (allowedLocations.contains(leaf) && referenceCatalog.locationPath(normalized).isPresent()) return leaf;
            throw new IllegalArgumentException("Asset location is not present in the server catalog: " + location);
        }
        if (existing != null) {
            String previous = PortalReferenceCatalog.leafName(existing.path("location").asText(""));
            if (!previous.isEmpty() && previous.equals(normalized)) return previous;
        }
        throw new IllegalArgumentException("Asset location is not present in the server catalog: " + location);
    }

    private void validateStatusTransition(String id, String before, String after) {
        if (before.equals(after)) return;
        boolean allowed = switch (before) {
            case "空闲", "闲置", "上架", "待验收" -> Set.of(
                "领用", "借用", "借用中", "领用待签字", "借用待签字", "维修中", "审批中",
                "领用审批中", "交接审批中", "退库审批中", "处置中", "已报废").contains(after);
            case "领用" -> Set.of("空闲", "闲置", "维修中", "审批中", "领用审批中", "交接审批中", "退库审批中", "交接待签字", "已报废").contains(after);
            case "借用", "借用中" -> Set.of("空闲", "闲置", "维修中", "审批中", "领用审批中", "交接审批中", "退库审批中", "交接待签字").contains(after);
            case "维修中" -> Set.of("空闲", "闲置", "领用", "借用", "借用中", "已报废").contains(after);
            case "审批中", "领用审批中", "借用审批中", "交接审批中", "退库审批中", "归还审批中", "维修审批中" ->
                Set.of("空闲", "闲置", "领用", "借用", "借用中", "已报废").contains(after);
            case "交接待签字" -> Set.of("空闲", "领用", "借用", "借用中").contains(after);
            case "领用待签字" -> Set.of("空闲", "闲置", "上架", "待验收", "领用", "借用").contains(after);
            case "借用待签字" -> Set.of("空闲", "闲置", "上架", "待验收", "领用", "借用", "借用中").contains(after);
            case "流程中", "状态待确认" -> Set.of("空闲", "领用", "借用", "借用中", "调拨中", "维修中", "处置中", "已处置").contains(after);
            case "处置中" -> Set.of("空闲", "已处置").contains(after);
            case "已处置" -> "空闲".equals(after);
            case "已报废" -> false;
            default -> false;
        };
        if (!allowed) throw new IllegalArgumentException("Invalid asset status transition for " + id + ": " + before + " -> " + after);
    }

    private static String normalizeAssetCode(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static Map<String, Set<String>> assetCodeOwners(Collection<JsonNode> assets) {
        Map<String, Set<String>> owners = new HashMap<>();
        for (JsonNode asset : assets) {
            String id = asset.path("id").asText("").trim();
            addAssetCodeOwner(owners, id, id);
            addAssetCodeOwner(owners, asset.path("assetCode").asText(""), id);
            addAssetCodeOwner(owners, asset.path("legacyAssetCode").asText(""), id);
        }
        return owners;
    }

    private static void addAssetCodeOwner(Map<String, Set<String>> owners, String code, String assetId) {
        String normalized = normalizeAssetCode(code);
        if (normalized.isEmpty() || assetId.isBlank()) return;
        owners.computeIfAbsent(normalized, key -> new LinkedHashSet<>()).add(assetId);
    }

    private static boolean assetCodeConflicts(Map<String, Set<String>> owners, String code) {
        String normalized = normalizeAssetCode(code);
        if (normalized.isEmpty()) return false;
        Set<String> assetIds = owners.get(normalized);
        return assetIds != null && !assetIds.isEmpty();
    }

    private void auditChanges(Map<String, JsonNode> existing, List<JsonNode> assets, Instant now) {
        Map<String, JsonNode> current = new HashMap<>();
        assets.forEach(asset -> current.put(asset.path("id").asText(), asset));
        List<AssetRepository.AuditEntry> entries = new ArrayList<>();
        current.forEach((id, asset) -> {
            JsonNode before = existing.get(id);
            String afterStatus = asset.path("status").asText();
            if (before == null) entries.add(new AssetRepository.AuditEntry(id, "CREATE", null, afterStatus));
            else if (!before.path("status").asText().equals(afterStatus)) {
                entries.add(new AssetRepository.AuditEntry(id, "STATUS_CHANGE",
                    before.path("status").asText(), afterStatus));
            }
        });
        existing.forEach((id, asset) -> {
            if (!current.containsKey(id)) {
                entries.add(new AssetRepository.AuditEntry(id, "DELETE", asset.path("status").asText(), null));
            }
        });
        repository.appendAudits(entries, now);
    }

    private String requiredText(JsonNode asset, String field, int maxLength) {
        String value = asset.path(field).asText("").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Asset field is required: " + field);
        if (value.length() > maxLength) throw new IllegalArgumentException("Asset field is too long: " + field);
        return value;
    }

    private void validateMoney(JsonNode asset, String field) {
        JsonNode value = asset.path(field);
        if (value.isMissingNode() || value.isNull()) return;
        try {
            BigDecimal amount = value.decimalValue();
            if (amount.signum() < 0 || amount.compareTo(new BigDecimal("999999999999.99")) > 0) {
                throw new IllegalArgumentException("Asset amount is out of range: " + field);
            }
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Asset amount is invalid: " + field);
        }
    }

    private void validateAssetImage(JsonNode asset) {
        String image = asset.path("image").asText("").trim();
        if (image.isEmpty()) return;
        if (!image.matches("^data:image/(png|jpeg);base64,[A-Za-z0-9+/=]+$") || image.length() > 700_000) {
            throw new IllegalArgumentException("Asset image must be a PNG or JPEG smaller than 700KB");
        }
    }

    private void putActor(ObjectNode fields, Actor actor) {
        Actor value = actor == null ? Actor.SYSTEM : actor;
        fields.put("operator", value.name());
        fields.put("operatorAccount", value.account());
        fields.put("operatorSubject", value.subject());
    }

    public record Actor(String name, String account, String subject) {
        public static final Actor SYSTEM = new Actor("系统", "", "");

        public Actor {
            name = name == null || name.isBlank() ? "系统" : name.trim();
            account = account == null ? "" : account.trim();
            subject = subject == null ? "" : subject.trim();
        }
    }
}
