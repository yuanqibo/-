package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.idanchuang.ecp.sdk.spring.annotation.PermissionSpec;
import com.idanchuang.ecp.sdk.spring.annotation.RequireAnyPermission;
import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import team.acg.access.assets.approval.ApprovalIntegrationService;
import team.acg.access.assets.approval.OaApprovalService;
import team.acg.access.assets.approval.OaApprovalSubmissionService;
import team.acg.access.assets.approval.OaApprovalClient;
import team.acg.access.assets.approval.OaApprovalReconciliationScheduler;
import team.acg.access.assets.approval.OaApprovalStateService;
import team.acg.access.assets.approval.ApprovalRequestRepository;
import team.acg.access.assets.approval.ApprovalRequestStateService;
import team.acg.access.assets.approval.ApprovedAssetRequestExecutor;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.asset.AssetChangeStream;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.ecp.EcpRequestOperatorService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.feishu.AssetActionNotificationService;
import team.acg.access.assets.store.PortalReferenceCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;

@RestController
@RequestMapping("/api/business-data")
public class BusinessDataController {
    private static final Logger log = LoggerFactory.getLogger(BusinessDataController.class);

    @Autowired(required = false)
    private AssetChangeStream assetChangeStream;
    /**
     * Backfilling a legacy applicant email is a write. It must never run inside the
     * list request: the poll and the decision transaction used to deadlock on the
     * approval row lock.
     */
    private static final ExecutorService APPLICANT_EMAIL_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "applicant-email-backfill");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<String> applicantEmailBackfills = ConcurrentHashMap.newKeySet();
    private static final int MAX_BUSINESS_ITEMS = 10_000;
    private static final int MAX_BUSINESS_SNAPSHOT_BYTES = 10 * 1024 * 1024;
    private static final int MAX_REQUEST_DETAILS_BYTES = 256 * 1024;
    private static final Set<String> TYPES = Set.of("requests", "stocktakes", "consumables", "repairs", "contracts");
    private static final Set<String> EMPLOYEE_SELF_SERVICE_TYPES = Set.of(
        "资产领用", "资产借用", "资产归还", "资产退还", "资产交接", "办公设备申领");
    private static final Map<String, String> VIEW_PERMISSIONS = Map.of(
        "requests", "asset:request:view",
        "stocktakes", "asset:stocktake:view",
        "consumables", "asset:consumable:view",
        "repairs", "asset:repair:view",
        "contracts", "asset:contract:view");
    private static final Map<String, String> REQUEST_LOCATION_FIELDS = Map.of(
        "资产领用", "receiveLocation",
        "资产借用", "borrowLocation",
        "资产归还", "returnLocation",
        "资产退还", "returnLocation",
        "资产交接", "handoverLocation");
    private final BusinessDataRepository repository;
    private final ApprovalRequestRepository approvalRequests;
    private final ObjectMapper mapper;
    private final RequestIdentityService identityService;
    private final SelfServiceRequestPolicy selfServiceRequestPolicy;
    private final AssetService assetService;
    private final ApprovalIntegrationService approvalIntegration;
    private final OaApprovalService oaApproval;
    private final OaApprovalSubmissionService oaSubmissions;
    private final OaApprovalReconciliationScheduler oaReconciliation;
    private final OaApprovalStateService oaState;
    private final ApprovalRequestStateService approvalState;
    private final ApprovedAssetRequestExecutor requestExecutor;
    private final PortalReferenceCatalog referenceCatalog;
    private final ObjectProvider<EcpRequestOperatorService> requestOperators;
    private final ObjectProvider<EcpDirectoryUserService> directoryUsers;
    private final StocktakeService stocktakeService;
    private final AssetActionNotificationService actionNotifications;

    public BusinessDataController(BusinessDataRepository repository, ApprovalRequestRepository approvalRequests,
                                  ObjectMapper mapper,
                                  RequestIdentityService identityService,
                                  SelfServiceRequestPolicy selfServiceRequestPolicy,
                                  AssetService assetService,
                                  ApprovalIntegrationService approvalIntegration,
                                  OaApprovalService oaApproval,
                                  OaApprovalSubmissionService oaSubmissions,
                                  OaApprovalReconciliationScheduler oaReconciliation,
                                  OaApprovalStateService oaState,
                                  ApprovalRequestStateService approvalState,
                                  ApprovedAssetRequestExecutor requestExecutor,
                                  PortalReferenceCatalog referenceCatalog,
                                  ObjectProvider<EcpRequestOperatorService> requestOperators,
                                  ObjectProvider<EcpDirectoryUserService> directoryUsers,
                                  StocktakeService stocktakeService,
                                  AssetActionNotificationService actionNotifications) {
        this.repository = repository;
        this.approvalRequests = approvalRequests;
        this.mapper = mapper;
        this.identityService = identityService;
        this.selfServiceRequestPolicy = selfServiceRequestPolicy;
        this.assetService = assetService;
        this.approvalIntegration = approvalIntegration;
        this.oaApproval = oaApproval;
        this.oaSubmissions = oaSubmissions;
        this.oaReconciliation = oaReconciliation;
        this.oaState = oaState;
        this.approvalState = approvalState;
        this.requestExecutor = requestExecutor;
        this.referenceCatalog = referenceCatalog;
        this.requestOperators = requestOperators;
        this.directoryUsers = directoryUsers;
        this.stocktakeService = stocktakeService;
        this.actionNotifications = actionNotifications;
    }

    @GetMapping
    @RequireAnyPermission({
        @PermissionSpec("asset:request:view"),
        @PermissionSpec("asset:stocktake:view"),
        @PermissionSpec("asset:consumable:view"),
        @PermissionSpec("asset:repair:view"),
        @PermissionSpec("asset:contract:view")
    })
    public Map<String, Object> list(HttpServletRequest request) {
        Map<String, JsonNode> values = new LinkedHashMap<>();
        Map<String, Long> versions = new LinkedHashMap<>();
        var identity = identityService.current(request);
        identity.ifPresent(this::backfillApplicantEmail);
        Set<String> visibleTypes = identity
            .map(value -> VIEW_PERMISSIONS.entrySet().stream()
                .filter(entry -> value.hasPermission(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet()))
            .orElse(TYPES);
        visibleTypes.forEach(type -> {
            values.put(type, mapper.createArrayNode());
            versions.put(type, 0L);
        });
        repository.findAll().forEach((type, snapshot) -> {
            if (visibleTypes.contains(type) && !"requests".equals(type)) {
                JsonNode document = snapshot.document();
                if ("stocktakes".equals(type) && identity.isPresent()
                    && !identity.get().manager() && !identity.get().hasPermission("asset:stocktake:update")) {
                    document = stocktakeService.visibleForEmployee(document, identity.get());
                }
                values.put(type, document);
                versions.put(type, snapshot.version());
            }
        });
        if (visibleTypes.contains("requests")) {
            values.put("requests", visibleRequests(identity));
            versions.put("requests", approvalRequests.revision());
        }
        return Map.of("values", values, "versions", versions);
    }

    /** Lightweight endpoint used by the header notification poll. */
    @GetMapping("/requests")
    @RequirePermission(permissions = "asset:request:view")
    public Map<String, Object> listRequests(HttpServletRequest request) {
        var identity = identityService.current(request);
        identity.ifPresent(this::backfillApplicantEmail);
        return Map.of(
            "values", Map.of("requests", visibleRequests(identity)),
            "versions", Map.of("requests", approvalRequests.revision()));
    }

    private ArrayNode visibleRequests(Optional<RequestIdentityService.Identity> identity) {
        ArrayNode requests = mapper.createArrayNode();
        approvalRequests.findAll().forEach(item -> {
            boolean scopedEmployee = identity.isPresent() && !identity.get().manager()
                && !"auditor".equals(identity.get().roleCode());
            boolean sameSubject = identity.isPresent() && !identity.get().subject().isBlank()
                && identity.get().subject().equals(item.path("applicantSubject").asText());
            if (!scopedEmployee || sameSubject) requests.add(item);
        });
        return requests;
    }

    @PostMapping("/requests")
    @RequirePermission(permissions = "asset:request:create")
    @Transactional
    public ResponseEntity<?> createRequest(@RequestBody CreateRequest command, HttpServletRequest request) {
        requireText(command.type(), 64, "Request type is required");
        requireText(command.asset(), 4_000, "Request asset is required");
        requireOptionalText(command.reason(), 4_000, "Request reason is too long");
        validateRequestDetails(command.details());
        validateRequestLocation(command.type(), command.details());
        var identity = identityService.current(request);
        boolean employeeSelfServiceType = EMPLOYEE_SELF_SERVICE_TYPES.contains(command.type().trim());
        boolean explicitlySelfService = command.details() != null
            && command.details().path("selfServiceRequest").asBoolean(false);
        boolean selfServicePolicyApplies = identity
            .map(value -> !value.manager() || explicitlySelfService)
            .orElse(false);
        identity.filter(value -> selfServicePolicyApplies).ifPresent(value ->
            selfServiceRequestPolicy.enforce(command.type(), command.reason(), command.details(), value));
        boolean selfServiceRequest = identity
            .map(value -> employeeSelfServiceType && selfServicePolicyApplies)
            .orElse(false);
        boolean oaApprovalRequest = oaApproval.enabled() && oaApproval.supports(command.type().trim());
        boolean immediateSelfService = selfServiceRequest
            && !oaApprovalRequest
            && !selfServiceRequestPolicy.requiresApproval(command.type());
        String applicant = identityService.trustedName(request, command.applicant());
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id("REQ"));
        item.put("type", command.type().trim());
        item.put("applicant", applicant);
        identity.ifPresent(value -> {
            item.put("applicantSubject", value.subject());
            item.put("applicantDirectorySubject", value.directorySubject());
            item.put("department", value.department());
            item.put("company", value.company());
            item.put("applicantRoleCode", value.roleCode());
            item.set("applicantDepartmentIds", mapper.valueToTree(value.departmentIds()));
        });
        item.put("asset", command.asset().trim());
        item.put("reason", command.reason() == null ? "" : command.reason().trim());
        item.put("selfServiceRequest", selfServiceRequest);
        if (selfServiceRequest) {
            EcpRequestOperatorService requestOperatorService = requestOperators.getIfAvailable();
            List<EcpRequestOperatorService.RequestOperator> assignedOperators = requestOperatorService == null
                ? List.of() : requestOperatorService.list(request);
            String requestedOperatorSubject = command.details() == null
                ? "" : command.details().path("operatorSubject").asText("").trim();
            if (requestedOperatorSubject.isBlank()) {
                throw new IllegalArgumentException("Request operator is required");
            }
            EcpRequestOperatorService.RequestOperator selectedOperator = assignedOperators.stream()
                .filter(operator -> operator.subject().equalsIgnoreCase(requestedOperatorSubject))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Selected request operator is not authorized"));
            item.put("operator", selectedOperator.name());
            item.put("operatorSubject", selectedOperator.subject());
            item.put("operatorCompany", selectedOperator.company());
            item.put("operatorDepartment", selectedOperator.department());
            item.set("operatorCandidates", mapper.valueToTree(assignedOperators));
        }
        item.put("status", selfServiceRequest ? "待审批" : "审批中");
        item.put("system", selfServiceRequest ? "资产管理员审批" : "ECP审批");
        item.put("date", java.time.LocalDate.now().toString());
        item.put("currentNode", selfServiceRequest ? "管理员审批" : "直属主管");
        if (command.details() != null && command.details().isObject()) {
            Set.of("assetCount", "assetIds", "receiveType", "receiveLocation", "receiveDate", "borrowLocation", "borrowDate",
                    "returnLocation", "returnDate", "expectedReturnDate", "handoverLocation", "handoverDate",
                    "receiverSubject", "receiverName", "receiverCompany", "receiverDepartment",
                    "handoverType", "approvalDate", "signatureImage", "signatureNotice", "noticeAcknowledged",
                    "deviceItems", "requestDate")
                .forEach(field -> {
                    JsonNode value = command.details().get(field);
                    if (value != null) item.set(field, value);
                });
        }
        item.put("bizNo", item.path("id").asText());
        if (oaApprovalRequest) {
            String applicantEmployeeCode = identity.map(this::resolveEmployeeCode).orElse("");
            if (!applicantEmployeeCode.isBlank()) item.put("applicantEmployeeCode", applicantEmployeeCode);
        }
        boolean reserveAssetApproval = !immediateSelfService
            && Set.of("资产领用", "资产借用").contains(item.path("type").asText());
        if (reserveAssetApproval) {
            List<String> requestAssetIds = requestAssetIds(command.details());
            if (!requestAssetIds.isEmpty()) {
                assetService.reserveForApproval(requestAssetIds, item.path("id").asText(),
                    item.path("type").asText(), applicant);
            }
        }
        boolean recordAssetSubmission = selfServiceRequest && !immediateSelfService
            && Set.of("资产退还", "资产归还", "资产交接").contains(item.path("type").asText());
        if (recordAssetSubmission) {
            List<String> requestAssetIds = requestAssetIds(command.details());
            if (!requestAssetIds.isEmpty()) {
                assetService.recordApprovalSubmission(requestAssetIds, item.path("id").asText(),
                    item.path("type").asText(), applicant, item.path("applicantDirectorySubject").asText());
            }
        }
        if (immediateSelfService) {
            RequestIdentityService.Identity initiator = identity.orElseThrow();
            putApplicantEmail(item, initiator.email());
            item.put("approvalProvider", "LOCAL");
            item.put("autoApproved", true);
            requestExecutor.execute(item, new ApprovedAssetRequestExecutor.Operator(
                initiator.name(), initiator.account(), initiator.directorySubject(), initiator.subject()));
            item.put("status", "已同意");
            item.put("system", "系统自动审批");
            item.put("currentNode", "已归档");
            item.put("approvalStatus", "APPROVED");
            item.put("approvalProvider", "LOCAL");
            item.put("executionStatus", "SUCCEEDED");
            item.put("approvalDate", java.time.LocalDate.now().toString());
            item.put("approvalExecutedAt", java.time.Instant.now().toString());
        } else if (oaApprovalRequest) {
            item.put("system", "OA审批");
            item.put("approvalProvider", "OA");
            item.put("submitStatus", "SUBMITTING");
            item.put("executionStatus", "PENDING");
            item.put("currentNode", "提交 OA 审批");
        } else if (approvalIntegration.enabled()) {
            item.put("system", "ECP审批");
            item.put("approvalProvider", "ECP");
            RequestIdentityService.Identity initiator = identity.orElseThrow(() ->
                new IllegalStateException("ECP identity is required to start an approval"));
            ApprovalIntegrationService.StartResult started = approvalIntegration.start(item, initiator);
            item.put("approvalNo", started.approvalNo());
            item.put("bizNo", started.bizNo());
            item.put("templateCode", started.templateCode());
            item.put("approvalStatus", started.status().isBlank() ? "PENDING" : started.status());
            item.put("currentNodeKey", started.currentNodeKey());
            item.put("currentNode", started.currentNodeName().isBlank() ? item.path("status").asText("审批中") : started.currentNodeName());
            item.put("approvalCreatedAt", started.createdAt());
        } else {
            item.put("approvalProvider", "LOCAL");
        }
        identity.ifPresent(value -> putApplicantEmail(item, value.email()));

        if (approvalRequests.count() >= MAX_BUSINESS_ITEMS) {
            throw new IllegalStateException("Business request storage has reached its item limit");
        }
        validateSnapshot("requests", mapper.createArrayNode().add(item));
        ApprovalRequestRepository.RequestRecord created;
        if (oaApprovalRequest) {
            RequestIdentityService.Identity initiator = identity.orElseThrow(() ->
                new IllegalStateException("ECP identity is required to start an OA approval"));
            oaSubmissions.begin(item);
            OaApprovalService.StartResult started;
            try {
                started = oaApproval.start(item, initiator);
            } catch (RuntimeException error) {
                try {
                    oaSubmissions.markSubmitFailed(item.path("id").asText(), error);
                } catch (RuntimeException persistenceError) {
                    error.addSuppressed(persistenceError);
                }
                throw error;
            }
            try {
                created = oaSubmissions.markSubmitted(item, started);
            } catch (RuntimeException error) {
                created = oaSubmissions.markSubmittedRecovered(item, started, error);
            }
        } else {
            created = approvalRequests.create(item);
        }
        if (actionNotifications != null) {
            actionNotifications.notifyRequestCreated(item, identity.orElse(null));
        }
        publishDataChanged();
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("item", item, "version", created.version()));
    }

    /**
     * Request and operation rows are not part of the asset delta, so the same
     * signal also tells open clients to refresh those lists.
     */
    private void publishDataChanged() {
        if (assetChangeStream != null) assetChangeStream.publishAfterCommit();
    }

    private void putApplicantEmail(ObjectNode item, String email) {
        if (email != null && !email.isBlank()) item.put("applicantEmail", email.trim());
    }

    /**
     * Legacy requests may predate applicantEmail. Restore it off the request thread so
     * the three-second list poll never competes with an approval decision for row locks.
     */
    private void backfillApplicantEmail(RequestIdentityService.Identity identity) {
        String key = identity.subject() + "|" + identity.directorySubject();
        if (!applicantEmailBackfills.add(key)) return;
        try {
            APPLICANT_EMAIL_EXECUTOR.execute(() -> {
                try {
                    approvalState.captureApplicantEmail(identity);
                } catch (RuntimeException error) {
                    log.debug("Applicant email backfill skipped: {}", error.getMessage());
                } finally {
                    applicantEmailBackfills.remove(key);
                }
            });
        } catch (RejectedExecutionException error) {
            applicantEmailBackfills.remove(key);
        }
    }

    private String resolveEmployeeCode(RequestIdentityService.Identity identity) {
        if (identity == null || identity.directorySubject().isBlank()) return "";
        EcpDirectoryUserService service = directoryUsers.getIfAvailable();
        if (service == null) return "";
        try {
            return service.requireBySubject(identity.directorySubject()).employeeCode();
        } catch (Exception ignored) {
            return "";
        }
    }

    @PostMapping("/requests/{id}/decision")
    @RequirePermission(permissions = "asset:request:review")
    public ResponseEntity<?> decideRequest(@PathVariable String id, @RequestBody RequestDecision command,
                                           HttpServletRequest request) {
        if (!Set.of("approve", "reject", "cancel").contains(command.decision())) throw new IllegalArgumentException("Unsupported request decision");
        var identity = identityService.current(request);
        String operator = identityService.trustedName(request, command.operator());
        RequestIdentityService.Identity currentIdentity = identity.orElse(null);
        ApprovedAssetRequestExecutor.Operator actor = new ApprovedAssetRequestExecutor.Operator(operator,
            currentIdentity == null ? "" : currentIdentity.account(),
            currentIdentity == null ? "" : currentIdentity.directorySubject(),
            currentIdentity == null ? "" : currentIdentity.subject());
        ObjectNode target = approvalRequests.find(id)
            .orElseThrow(() -> new IllegalArgumentException("Business item not found: " + id));
        if ("OA".equals(target.path("approvalProvider").asText(""))) {
            throw new IllegalArgumentException("OA approval requests can only be decided in OA");
        }
        if (approvalIntegration.enabled() && !target.path("approvalNo").asText("").isBlank()) {
            if (currentIdentity == null) throw new IllegalStateException("ECP identity is required to decide an approval");
            if (!Set.of("审批中", "待审批", "待执行").contains(target.path("status").asText())) {
                throw new IllegalArgumentException("Request is already finalized");
            }
            approvalIntegration.decide(target.path("approvalNo").asText(), command.decision(),
                currentIdentity.directorySubject(), command.reason());
            JsonNode items = approvalState.markExternalDecisionSubmitted(id, command.decision(), actor, command.reason());
            publishDataChanged();
            return ResponseEntity.ok(Map.of("items", items));
        }
        JsonNode items = approvalState.decideLocally(id, command.decision(), actor, command.reason());
        publishDataChanged();
        return ResponseEntity.ok(Map.of("items", items));
    }

    /**
     * Immediate refresh for one OA-backed request. This still uses the gateway
     * status, so it is useful when the gateway has caught up but the scheduled
     * poll has not run yet.
     */
    @PostMapping("/requests/{id}/oa-sync")
    @RequirePermission(permissions = "asset:request:review")
    public ResponseEntity<?> syncOaRequest(@PathVariable String id, HttpServletRequest request) {
        var identity = identityService.current(request);
        ObjectNode target = approvalRequests.find(id)
            .orElseThrow(() -> new IllegalArgumentException("Business item not found: " + id));
        requireOaRequest(target);
        boolean executed;
        try {
            executed = oaReconciliation.reconcileOne(id);
        } catch (RuntimeException error) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "同步 OA 状态失败：" + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage())));
        }
        publishDataChanged();
        return ResponseEntity.ok(Map.of(
            "items", visibleRequests(identity),
            "executed", executed));
    }

    /**
     * Explicit operator confirmation that the OA process is archived. The
     * gateway's message-approval record can stay at oaStatus=0 forever when an
     * approver works from the OA client, so this is the auditable fallback that
     * actually executes the asset command. Once confirmed, later stale polls do
     * not put the request back into "待审批".
     */
    @PostMapping("/requests/{id}/oa-confirm")
    @RequirePermission(permissions = "asset:request:review")
    public ResponseEntity<?> confirmOaArchived(@PathVariable String id, @RequestBody RequestDecision command,
                                               HttpServletRequest request) {
        var identity = identityService.current(request);
        ObjectNode target = approvalRequests.find(id)
            .orElseThrow(() -> new IllegalArgumentException("Business item not found: " + id));
        requireOaRequest(target);
        String decision = command == null || command.decision() == null ? "" : command.decision().trim();
        if (!"approve".equals(decision)) {
            throw new IllegalArgumentException("Only approve is supported when confirming an archived OA process");
        }
        String localStatus = target.path("status").asText("").trim();
        if (!Set.of("待审批", "审批中", "待执行").contains(localStatus)) {
            throw new IllegalArgumentException("Request is already finalized: " + localStatus);
        }
        String executionStatus = target.path("executionStatus").asText("").trim();
        if (Set.of("SUCCEEDED", "REVERTED", "NOT_REQUIRED").contains(executionStatus)) {
            throw new IllegalArgumentException("Asset command has already been executed");
        }
        String reason = command.reason() == null ? "" : command.reason().trim();
        if (reason.isEmpty()) throw new IllegalArgumentException("请填写确认归档的依据或备注");

        String operator = identityService.trustedName(request, command.operator());
        String approvalNo = target.path("approvalNo").asText("").trim();
        OaApprovalClient.OaStatus approved = new OaApprovalClient.OaStatus(
            approvalNo, 1, 0L, "", "");
        boolean execute = oaState.applyStatus(id, approved, List.<String>of(), "", operator, reason);
        if (execute) {
            try {
                oaState.executeApproved(id);
            } catch (RuntimeException error) {
                oaState.recordExecutionFailure(id, error);
                publishDataChanged();
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                    "error", "OA 已确认归档，但资产执行失败：" + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()),
                    "items", visibleRequests(identity)));
            }
        }
        publishDataChanged();
        return ResponseEntity.ok(Map.of("items", visibleRequests(identity), "executed", execute));
    }

    private void requireOaRequest(ObjectNode target) {
        if (!"OA".equals(target.path("approvalProvider").asText(""))) {
            throw new IllegalArgumentException("Only OA approval requests can use this operation");
        }
        if (target.path("approvalNo").asText("").isBlank()) {
            throw new IllegalStateException("OA approval number is missing");
        }
    }

    @PostMapping("/stocktakes")
    @RequirePermission(permissions = "asset:stocktake:create")
    public ResponseEntity<?> createStocktake(@RequestBody CreateStocktake command, HttpServletRequest request) {
        RequestIdentityService.Identity actor = identityService.current(request).orElse(null);
        ObjectNode item = stocktakeService.create(new StocktakeService.CreateCommand(
            command.name(), command.type(), command.manager() == null ? command.owner() : command.manager(), command.managerSubject(),
            command.reviewer(), command.reviewerSubject(), command.plannedStart() == null ? command.date() : command.plannedStart(),
            command.plannedEnd(), command.total(), command.scope(), command.settings()), actor);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("item", item));
    }

    @PatchMapping("/stocktakes/{id}")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> updateStocktake(@PathVariable String id, @RequestBody UpdateStocktake command,
                                             HttpServletRequest request) {
        if (command.name() != null) {
            var mutation = stocktakeService.update(id, new StocktakeService.UpdateCommand(
                command.name(), command.type(), command.manager(), command.managerSubject(), command.reviewer(),
                command.reviewerSubject(), command.plannedStart(), command.plannedEnd(),
                command.scope(), command.settings()), identityService.current(request).orElse(null));
            return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
        }
        return updateItem("stocktakes", id, item -> {
            if (Set.of("待盈亏处理", "已完成", "已归档", "已撤回").contains(item.path("progress").asText())) {
                throw new IllegalArgumentException("Completed or withdrawn stocktake cannot be updated");
            }
            if (item.path("items").isArray() && item.path("items").size() > 0) {
                throw new IllegalArgumentException("Detailed stocktakes must be updated through asset count, review, and settlement actions");
            }
            int total = item.path("total").asInt();
            int checked = command.checked() == null ? item.path("checked").asInt() : command.checked();
            int diff = command.diff() == null ? item.path("diff").asInt() : command.diff();
            if (checked < 0 || checked > total) throw new IllegalArgumentException("Checked count must be between zero and total");
            if (diff < 0 || diff > checked) throw new IllegalArgumentException("Difference count must be between zero and checked");
            item.put("checked", checked);
            item.put("diff", diff);
            item.put("progress", total > 0 && checked >= total ? "已完成" : "盘点中");
            return item;
        });
    }

    @DeleteMapping("/stocktakes/{id}")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> deleteStocktake(@PathVariable String id) {
        return ResponseEntity.ok(Map.of("items", stocktakeService.remove(id).items()));
    }

    @PostMapping("/stocktakes/{id}/withdraw")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> withdrawStocktake(@PathVariable String id, HttpServletRequest request) {
        return updateItem("stocktakes", id, item -> {
            String progress = item.path("progress").asText("未开始");
            if (Set.of("待盈亏处理", "已完成", "已归档", "已撤回").contains(progress)) {
                throw new IllegalArgumentException("Completed or withdrawn stocktake cannot be withdrawn");
            }
            item.put("progress", "已撤回");
            item.put("withdrawnAt", java.time.Instant.now().toString());
            ObjectNode actor = commandFields(request);
            item.put("withdrawnBy", actor.path("operator").asText("系统"));
            if (!actor.path("operatorAccount").asText().isBlank()) item.put("withdrawnByAccount", actor.path("operatorAccount").asText());
            if (!actor.path("operatorSubject").asText().isBlank()) item.put("withdrawnBySubject", actor.path("operatorSubject").asText());
            return item;
        });
    }

    @PostMapping("/stocktakes/{id}/items/{assetId}/count")
    @RequirePermission(permissions = "asset:stocktake:count")
    public ResponseEntity<?> countStocktakeAsset(@PathVariable String id, @PathVariable String assetId,
                                                  @RequestBody StocktakeCount command, HttpServletRequest request) {
        var mutation = stocktakeService.count(id, assetId,
            new StocktakeService.CountCommand(command.result(), command.note(), command.photo(), command.scanCode(), command.fields()),
            identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/items/{assetId}/exception/resolve")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> resolveStocktakeException(@PathVariable String id, @PathVariable String assetId,
                                                        @RequestBody StocktakeException command, HttpServletRequest request) {
        var mutation = stocktakeService.resolveException(id, assetId, command.note(), identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/gains")
    @RequirePermission(permissions = "asset:stocktake:count")
    public ResponseEntity<?> addStocktakeGain(@PathVariable String id, @RequestBody StocktakeGain command,
                                               HttpServletRequest request) {
        var mutation = stocktakeService.addGain(id,
            new StocktakeService.GainCommand(command.note(), command.fields()),
            identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/items/{assetId}/review")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> reviewStocktakeAsset(@PathVariable String id, @PathVariable String assetId,
                                                   @RequestBody StocktakeReview command, HttpServletRequest request) {
        var mutation = stocktakeService.review(id,
            new StocktakeService.ReviewCommand(assetId, command.decision(), command.reason()),
            identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/items/review")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> reviewStocktakeAssets(@PathVariable String id, @RequestBody StocktakeBatchReview command,
                                                    HttpServletRequest request) {
        var mutation = stocktakeService.reviewBatch(id,
            new StocktakeService.BatchReviewCommand(command.assetIds(), command.decision(), command.reason()),
            identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/employee-submit")
    @RequirePermission(permissions = "asset:stocktake:count")
    public ResponseEntity<?> submitEmployeeStocktake(@PathVariable String id, HttpServletRequest request) {
        var mutation = stocktakeService.submitEmployee(id, identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/complete")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> completeStocktake(@PathVariable String id, HttpServletRequest request) {
        var mutation = stocktakeService.complete(id, identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/stocktakes/{id}/settle")
    @RequirePermission(permissions = "asset:stocktake:update")
    public ResponseEntity<?> settleStocktake(@PathVariable String id, HttpServletRequest request) {
        var mutation = stocktakeService.settle(id, identityService.current(request).orElse(null));
        return ResponseEntity.ok(Map.of("item", mutation.item(), "items", mutation.items()));
    }

    @PostMapping("/consumables")
    @RequirePermission(permissions = "asset:consumable:create")
    public ResponseEntity<?> createConsumable(@RequestBody CreateConsumable command) {
        requireText(command.name(), "Consumable name is required");
        requireText(command.model(), "Consumable model is required");
        requireText(command.warehouse(), "Consumable warehouse is required");
        if (command.quantity() < 0 || command.minimum() < 0) throw new IllegalArgumentException("Consumable quantities cannot be negative");
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id("CON"));
        item.put("name", command.name().trim());
        item.put("model", command.model().trim());
        item.put("stock", command.quantity());
        item.put("min", command.minimum());
        item.put("warehouse", command.warehouse().trim());
        return append("consumables", item);
    }

    @PostMapping("/consumables/{id}/adjust")
    @RequirePermission(permissions = "asset:consumable:adjust")
    public ResponseEntity<?> adjustConsumable(@PathVariable String id, @RequestBody AdjustStock command) {
        if (command.quantity() == 0) throw new IllegalArgumentException("Adjustment quantity cannot be zero");
        requireText(command.reason(), "Adjustment reason is required");
        return updateItem("consumables", id, item -> {
            int stock = item.path("stock").asInt() + command.quantity();
            if (stock < 0) throw new IllegalArgumentException("Consumable stock cannot be negative");
            item.put("stock", stock);
            item.put("lastReason", command.reason().trim());
            item.put("updatedAt", java.time.Instant.now().toString());
            return item;
        });
    }

    @PostMapping("/repairs")
    @RequirePermission(permissions = "asset:repair:create")
    @Transactional
    public ResponseEntity<?> createRepair(@RequestBody CreateRepair command, HttpServletRequest request) {
        requireText(command.asset(), "Repair asset is required");
        requireText(command.description(), "Repair description is required");
        String assetId = command.asset().trim();
        identityService.current(request).ifPresent(identity -> {
            if (assetService.findAccessibleByIds(identity, List.of(assetId)).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Repair asset is not accessible");
            }
        });
        ObjectNode fields = commandFields(request);
        fields.put("date", java.time.LocalDate.now().toString());
        fields.put("note", command.description().trim());
        List<JsonNode> repairedAssets = assetService.execute("repair-start", List.of(assetId), fields);
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id("RPR"));
        item.put("asset", assetId);
        item.put("assetName", repairedAssets.isEmpty() ? "" : repairedAssets.get(0).path("name").asText(""));
        item.put("description", command.description().trim());
        item.put("reporter", identityService.trustedName(request, command.reporter()));
        identityService.current(request).ifPresent(identity -> item.put("reporterSubject", identity.subject()));
        item.put("status", "维修中");
        item.put("handler", "-");
        item.put("previousAssetStatus", repairedAssets.isEmpty() ? "" : repairedAssets.get(0).path("repairPreviousStatus").asText(""));
        item.put("date", java.time.LocalDate.now().toString());
        return append("repairs", item);
    }

    @PatchMapping("/repairs/{id}")
    @RequirePermission(permissions = "asset:repair:update")
    @Transactional
    public ResponseEntity<?> updateRepair(@PathVariable String id, @RequestBody UpdateRepair command,
                                          HttpServletRequest request) {
        Set<String> statuses = Set.of("待处理", "维修中", "已完成", "已取消");
        if (!statuses.contains(command.status())) throw new IllegalArgumentException("Unsupported repair status");
        return updateItem("repairs", id, item -> {
            String beforeStatus = item.path("status").asText();
            if (Set.of("已完成", "已取消").contains(command.status())
                && !Set.of("已完成", "已取消").contains(beforeStatus)) {
                ObjectNode fields = commandFields(request);
                fields.put("date", java.time.LocalDate.now().toString());
                fields.put("restoreStatus", item.path("previousAssetStatus").asText("空闲"));
                fields.put("note", "维修单" + command.status());
                assetService.execute("repair-complete", List.of(item.path("asset").asText()), fields);
            }
            item.put("status", command.status());
            if (command.handler() != null && !command.handler().isBlank()) item.put("handler", command.handler().trim());
            item.put("updatedAt", java.time.Instant.now().toString());
            return item;
        });
    }

    @PostMapping("/contracts")
    @RequirePermission(permissions = "asset:contract:create")
    public ResponseEntity<?> createContract(@RequestBody CreateContract command) {
        requireText(command.supplier(), "Contract supplier is required");
        requireText(command.name(), "Contract name is required");
        requireText(command.endDate(), "Contract end date is required");
        ObjectNode item = mapper.createObjectNode();
        item.put("id", id("CTR"));
        item.put("supplier", command.supplier().trim());
        item.put("name", command.name().trim());
        item.put("endDate", command.endDate().trim());
        item.put("amount", Math.max(0, command.amount()));
        item.put("status", "领用");
        return append("contracts", item);
    }

    private ResponseEntity<?> append(String type, ObjectNode item) {
        return mutate(type, items -> items.insert(0, item), item);
    }

    private ObjectNode commandFields(HttpServletRequest request) {
        ObjectNode fields = mapper.createObjectNode();
        identityService.current(request).ifPresent(identity -> {
            fields.put("operator", identity.name());
            fields.put("operatorAccount", identity.account());
            fields.put("operatorSubject", identity.directorySubject());
        });
        if (!fields.has("operator")) fields.put("operator", identityService.trustedName(request, "系统"));
        return fields;
    }

    private ResponseEntity<?> updateItem(String type, String id, Function<ObjectNode, ObjectNode> change) {
        return mutate(type, items -> {
            for (int index = 0; index < items.size(); index++) {
                JsonNode candidate = items.get(index);
                if (candidate.isObject() && id.equals(candidate.path("id").asText())) {
                    items.set(index, change.apply((ObjectNode) candidate));
                    return items;
                }
            }
            throw new IllegalArgumentException("Business item not found: " + id);
        }, null);
    }

    private ResponseEntity<?> mutate(String type, Function<ArrayNode, ArrayNode> mutation, ObjectNode createdItem) {
        for (int attempt = 0; attempt < 3; attempt++) {
            BusinessDataRepository.Snapshot current = repository.find(type).orElse(null);
            ArrayNode items = current == null || !current.document().isArray() ? mapper.createArrayNode() : (ArrayNode) current.document().deepCopy();
            mutation.apply(items);
            validateSnapshot(type, items);
            try {
                BusinessDataRepository.Snapshot saved = current == null ? repository.create(type, items) : repository.update(type, items, current.version()).orElse(null);
                if (saved != null) {
                    Map<String, Object> body = new LinkedHashMap<>();
                    if (createdItem != null) body.put("item", createdItem);
                    else body.put("items", saved.document());
                    body.put("version", saved.version());
                    return ResponseEntity.status(createdItem == null ? HttpStatus.OK : HttpStatus.CREATED).body(body);
                }
            } catch (DuplicateKeyException ignored) {
                // Retry an optimistic create race.
            }
        }
        return conflict(type);
    }

    private String id(String prefix) {
        return prefix + "-" + java.util.UUID.randomUUID();
    }

    private void requireText(String value, String message) {
        requireText(value, 4_000, message);
    }

    private void requireText(String value, int maxLength, String message) {
        if (value == null || value.isBlank() || value.trim().length() > maxLength) {
            throw new IllegalArgumentException(message);
        }
    }

    private void requireOptionalText(String value, int maxLength, String message) {
        if (value != null && value.trim().length() > maxLength) throw new IllegalArgumentException(message);
    }

    private void validateRequestDetails(JsonNode details) {
        if (details == null || details.isNull()) return;
        if (!details.isObject()) throw new IllegalArgumentException("Request details must be an object");
        if (details.toString().getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST_DETAILS_BYTES) {
            throw new IllegalArgumentException("Request details are too large");
        }
    }

    private List<String> requestAssetIds(JsonNode details) {
        JsonNode values = details == null ? null : details.get("assetIds");
        if (values == null || !values.isArray() || values.isEmpty()) return List.of();
        List<String> ids = new java.util.ArrayList<>();
        values.forEach(value -> {
            if (!value.isTextual() || value.asText().isBlank()) {
                throw new IllegalArgumentException("Asset ids must be non-empty strings");
            }
            String id = value.asText().trim();
            if (ids.contains(id)) throw new IllegalArgumentException("Duplicate asset id: " + id);
            if (ids.size() >= 100) throw new IllegalArgumentException("A request cannot contain more than 100 assets");
            ids.add(id);
        });
        return List.copyOf(ids);
    }

    private void validateRequestLocation(String requestType, JsonNode details) {
        String field = REQUEST_LOCATION_FIELDS.get(requestType == null ? "" : requestType.trim());
        if (field == null || details == null || !details.isObject()) return;
        String location = details.path(field).asText("").trim();
        if (location.isEmpty()) return;
        var resolved = referenceCatalog.resolveLocation(location);
        if (resolved.isEmpty()) {
            throw new IllegalArgumentException("Request location is not present in the server catalog: " + location);
        }
        if (details instanceof ObjectNode object) object.put(field, resolved.get());
    }

    private void validateSnapshot(String type, ArrayNode items) {
        if (items.size() > MAX_BUSINESS_ITEMS) {
            throw new IllegalStateException("Business data item limit exceeded: " + type);
        }
        if (items.toString().getBytes(StandardCharsets.UTF_8).length > MAX_BUSINESS_SNAPSHOT_BYTES) {
            throw new IllegalStateException("Business data snapshot is too large: " + type);
        }
    }

    private ResponseEntity<?> conflict(String type) {
        long version = repository.find(type).map(BusinessDataRepository.Snapshot::version).orElse(0L);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "Business data version conflict", "type", type, "version", version));
    }

    public record CreateRequest(String type, String applicant, String asset, String reason, JsonNode details) {}
    public record RequestDecision(String decision, String operator, String reason) {}
    public record CreateStocktake(String name, String type, String owner, String manager, String managerSubject, String reviewer,
                                  String reviewerSubject, Integer total,
                                  String date, String plannedStart, String plannedEnd, JsonNode scope, JsonNode settings) {}
    public record UpdateStocktake(Integer checked, Integer diff, String name, String type, String manager,
                                  String managerSubject, String reviewer, String reviewerSubject,
                                  String plannedStart, String plannedEnd, JsonNode scope, JsonNode settings) {}
    public record StocktakeCount(String result, String note, String photo, String scanCode, JsonNode fields) {}
    public record StocktakeGain(String note, JsonNode fields) {}
    public record StocktakeException(String note) {}
    public record StocktakeReview(String decision, String reason) {}
    public record StocktakeBatchReview(List<String> assetIds, String decision, String reason) {}
    public record CreateConsumable(String name, String model, int quantity, int minimum, String warehouse) {}
    public record AdjustStock(int quantity, String reason) {}
    public record CreateRepair(String asset, String description, String reporter) {}
    public record UpdateRepair(String status, String handler) {}
    public record CreateContract(String supplier, String name, String endDate, double amount) {}
}
