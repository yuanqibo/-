package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import team.acg.access.assets.asset.AssetPartyResolver;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.feishu.AssetActionNotificationService;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class ApprovedAssetRequestExecutor {
    private static final Set<String> SUPPORTED_TYPES = Set.of(
        "资产领用", "资产借用", "资产归还", "资产退还", "资产交接");
    private final AssetService assetService;
    private final AssetPartyResolver assetPartyResolver;
    private final ObjectMapper mapper;
    private final AssetActionNotificationService actionNotifications;

    @Autowired
    public ApprovedAssetRequestExecutor(AssetService assetService, AssetPartyResolver assetPartyResolver,
                                        ObjectMapper mapper,
                                        AssetActionNotificationService actionNotifications) {
        this.assetService = assetService;
        this.assetPartyResolver = assetPartyResolver;
        this.mapper = mapper;
        this.actionNotifications = actionNotifications;
    }

    ApprovedAssetRequestExecutor(AssetService assetService, AssetPartyResolver assetPartyResolver,
                                 ObjectMapper mapper) {
        this(assetService, assetPartyResolver, mapper, null);
    }

    public boolean supports(String requestType) {
        return SUPPORTED_TYPES.contains(requestType);
    }

    public void execute(ObjectNode item, Operator operator) {
        String action = switch (item.path("type").asText()) {
            case "资产领用" -> "receive";
            case "资产借用" -> "borrow";
            case "资产归还" -> "borrow-return";
            case "资产退还" -> "return";
            case "资产交接" -> "handover";
            default -> throw new IllegalArgumentException(
                "Unsupported executable request type: " + item.path("type").asText());
        };
        ObjectNode fields = mapper.createObjectNode();
        List<String> assetIds = requestAssetIds(item);
        // An administrator can complete the same move directly (for example return
        // the asset from the asset page) while the approval is still pending. When
        // the approver later confirms it, the command has already run and replaying
        // it fails with a 409 even though the business result is exactly what was
        // requested. Drop those assets and archive the request without a duplicate
        // lifecycle entry or notification. Genuinely conflicting assets stay in the
        // list so the existing ownership/status checks still reject them.
        List<String> executableIds = excludeCompletedAssets(action, item, assetIds);
        if (executableIds.isEmpty()) return;
        if (Set.of("receive", "borrow").contains(action)) {
            String requestId = text(item.path("id").asText());
            Set<String> allowedStatuses = "receive".equals(action)
                ? Set.of("空闲", "领用审批中") : Set.of("空闲", "借用审批中");
            assetService.requireApprovalReservationForApprovedRequest(executableIds, requestId, allowedStatuses);
            // Execution itself moves the asset into its final state, so drop the
            // reservation before the scope check: self-service scope is defined for
            // idle assets, and the reservation is part of this same transaction.
            assetService.releaseApprovalReservation(executableIds, requestId);
            assetService.requireSelfServiceScopeForApprovedRequest(executableIds, item);
        }
        // The lifecycle actor is the employee who initiated the request. The
        // handling operator chosen by the administrator and the approver who
        // authorized the move are recorded separately: neither of them clicked
        // the asset action, so neither may replace the applicant here.
        String applicant = text(item.path("applicant").asText());
        String applicantSubject = text(item.path("applicantDirectorySubject").asText());
        String requestOperator = text(item.path("operator").asText());
        String requestOperatorSubject = text(item.path("operatorSubject").asText());
        fields.put("operator", applicant.isEmpty() ? operator.name() : applicant);
        fields.put("operatorSubject", applicantSubject.isEmpty() ? operator.subject() : applicantSubject);
        fields.put("operatorAccount", applicantSubject.isEmpty() ? operator.account() : "");
        boolean autoApproved = item.path("autoApproved").asBoolean(false);
        fields.put("approver", autoApproved ? "系统自动审批" : operator.name());
        fields.put("approverSubject", autoApproved ? "" : operator.subject());
        if (!requestOperator.isEmpty()) {
            fields.put("requestOperator", requestOperator);
            fields.put("requestOperatorSubject", requestOperatorSubject);
        }
        if (Set.of("receive", "borrow").contains(action)) {
            fields.put("custodian", custodian(item, operator, requestOperator));
        }
        fields.put("note", item.path("reason").asText(""));
        fields.put("company", item.path("company").asText(""));
        fields.put("department", item.path("department").asText(""));
        fields.put("selfServiceRequest", item.path("selfServiceRequest").asBoolean(false));
        switch (action) {
            case "receive" -> {
                fields.put("receiver", item.path("applicant").asText());
                fields.put("receiverSubject", requiredField(item, "applicantDirectorySubject"));
                copyIfPresent(item, fields, "applicantEmployeeCode", "receiverEmployeeCode");
                copyIfPresent(item, fields, "applicantEmail", "receiverEmail");
                fields.put("location", requiredField(item, "receiveLocation"));
                fields.put("date", requestDate(item, "receiveDate"));
            }
            case "borrow" -> {
                fields.put("borrower", item.path("applicant").asText());
                fields.put("borrowerSubject", requiredField(item, "applicantDirectorySubject"));
                copyIfPresent(item, fields, "applicantEmployeeCode", "borrowerEmployeeCode");
                copyIfPresent(item, fields, "applicantEmail", "borrowerEmail");
                fields.put("location", requiredField(item, "borrowLocation"));
                fields.put("date", requestDate(item, "borrowDate"));
                fields.put("expectedReturnDate", requiredField(item, "expectedReturnDate"));
            }
            case "borrow-return", "return" -> {
                assetService.requireOwnedForApprovedRequest(executableIds,
                    applicantSubjects(item),
                    "borrow-return".equals(action) ? Set.of("借用", "借用中") : Set.of("领用"));
                fields.put("location", requiredField(item, "returnLocation"));
                fields.put("date", requestDate(item, "returnDate"));
            }
            case "handover" -> {
                assetService.requireOwnedForApprovedRequest(executableIds,
                    applicantSubjects(item), Set.of("领用", "借用", "借用中"));
                String handoverType = item.path("handoverType").asText("员工交接");
                if (!"公共交接".equals(handoverType)) {
                    fields.put("receiverSubject", requiredField(item, "receiverSubject"));
                    fields.put("receiver", item.path("receiverName").asText(item.path("receiverSubject").asText()));
                }
                fields.put("location", requiredField(item, "handoverLocation"));
                fields.put("date", requestDate(item, "handoverDate"));
                fields.put("handoverType", handoverType);
            }
            default -> throw new IllegalStateException("Unsupported asset action: " + action);
        }
        // The applicant identity on receive/borrow requests was populated from the
        // authenticated ECP session. Only handover targets originate in request input
        // and therefore require a second directory lookup before asset assignment.
        if ("handover".equals(action)) assetPartyResolver.normalizeCommand(action, fields);
        List<JsonNode> items = assetService.execute(action, executableIds, fields, true);
        if (("handover".equals(action) || "return".equals(action)) && actionNotifications != null) {
            notifyCommandAfterCommit(action, fields, executableIds, items);
        }
    }

    /**
     * Returns only the asset ids whose requested move has not happened yet. An
     * empty result means the whole request is already satisfied. If the catalog
     * read does not return an asset, keep it in the list so the normal validation
     * reports the missing row instead of silently archiving the request.
     */
    private List<String> excludeCompletedAssets(String action, ObjectNode item, List<String> assetIds) {
        List<JsonNode> assets = assetService.findByIds(assetIds);
        if (assets == null || assets.isEmpty()) return assetIds;
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode asset : assets) {
            if (asset == null || !asset.isObject()) continue;
            byId.put(text(asset.path("id").asText("")), asset);
        }
        List<String> pending = new ArrayList<>();
        for (String assetId : assetIds) {
            JsonNode asset = byId.get(assetId);
            if (asset == null || !isRequestedMoveCompleted(action, item, asset)) pending.add(assetId);
        }
        return List.copyOf(pending);
    }

    private boolean isRequestedMoveCompleted(String action, ObjectNode item, JsonNode asset) {
        String status = text(asset.path("status").asText(""));
        return switch (action) {
            case "receive" -> Set.of("领用", "领用待签字").contains(status)
                && applicantOwns(item, asset);
            case "borrow" -> Set.of("借用", "借用中", "借用待签字").contains(status)
                && applicantOwns(item, asset);
            case "return", "borrow-return" -> Set.of("空闲", "闲置", "上架", "待验收").contains(status)
                && isUnassigned(asset);
            case "handover" -> handoverAlreadyCompleted(item, asset);
            default -> false;
        };
    }

    /** The applicant is the current holder or the holder of a pending signature. */
    private boolean applicantOwns(ObjectNode item, JsonNode asset) {
        Set<String> subjects = applicantSubjects(item);
        String applicantName = text(item.path("applicant").asText(""));
        if (heldBy(asset, subjects, applicantName)) return true;
        JsonNode pending = asset.path("pendingReceipt");
        return pending.isObject() && heldBy(pending, subjects, applicantName);
    }

    private boolean heldBy(JsonNode holder, Set<String> subjects, String applicantName) {
        String subject = text(holder.path("ownerSubject").asText(""));
        if (!subject.isBlank()) return subjects.contains(subject);
        String owner = text(holder.path("owner").asText(""));
        return !applicantName.isBlank() && applicantName.equals(owner) && !"未分配".equals(owner);
    }

    private boolean isUnassigned(JsonNode asset) {
        String subject = text(asset.path("ownerSubject").asText(""));
        String owner = text(asset.path("owner").asText(""));
        return subject.isBlank() && (owner.isBlank() || "未分配".equals(owner));
    }

    private boolean handoverAlreadyCompleted(ObjectNode item, JsonNode asset) {
        String target = "公共交接".equals(text(item.path("handoverType").asText("员工交接")))
            ? AssetPartyResolver.PUBLIC_AREA_SUBJECT
            : text(item.path("receiverSubject").asText(""));
        if (target.isBlank()) return false;
        if (target.equals(text(asset.path("ownerSubject").asText("")))) return true;
        JsonNode pending = asset.path("pendingReceipt");
        return pending.isObject()
            && "handover".equals(text(pending.path("action").asText("")))
            && target.equals(text(pending.path("ownerSubject").asText("")));
    }

    /**
     * Directory lookups for the notification can take seconds. Keep them out of
     * the approval transaction so the request row lock is not held during ECP
     * calls, and send only after the asset command has actually committed.
     */
    private void notifyCommandAfterCommit(String action, ObjectNode fields, List<String> assetIds, List<JsonNode> items) {
        ObjectNode fieldsSnapshot = fields.deepCopy();
        List<JsonNode> itemSnapshot = items == null ? List.of() : items.stream()
            .map(node -> (JsonNode) node.deepCopy())
            .toList();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    actionNotifications.notifyCommandNow(action, fieldsSnapshot, assetIds, itemSnapshot, null);
                }
            });
            return;
        }
        actionNotifications.notifyCommand(action, fieldsSnapshot, assetIds, itemSnapshot, null);
    }

    /**
     * An OA approval can be returned after its asset command already ran. Restore
     * only receives that still belong to the original applicant, and never touch
     * assets that have since been handed over or otherwise changed.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void restoreRejectedReceive(ObjectNode item, Operator operator) {
        List<String> assetIds = requestAssetIds(item);
        List<JsonNode> assets = assetService.findByIds(assetIds);
        if (assets.size() != assetIds.size()) {
            throw new IllegalStateException("One or more assets were not found while reverting the receive request");
        }

        String applicantSubject = text(item.path("applicantDirectorySubject").asText(""));
        String applicantName = text(item.path("applicant").asText(""));
        List<String> returnIds = new ArrayList<>();
        List<String> cancelReceiptIds = new ArrayList<>();
        for (JsonNode asset : assets) {
            String assetId = text(asset.path("id").asText(""));
            String status = text(asset.path("status").asText(""));
            if ("空闲".equals(status)) continue;
            if (!ownedByApplicant(asset, applicantSubject, applicantName)) {
                throw new IllegalStateException("Asset " + assetId + " is no longer owned by the applicant");
            }
            if ("领用".equals(status)) {
                returnIds.add(assetId);
            } else if ("领用待签字".equals(status)) {
                cancelReceiptIds.add(assetId);
            } else {
                throw new IllegalStateException(
                    "Asset " + assetId + " cannot be reverted automatically from status " + status);
            }
        }

        if (!cancelReceiptIds.isEmpty()) {
            ObjectNode fields = mapper.createObjectNode();
            fields.put("operator", operator.name());
            fields.put("reason", "领用审批驳回");
            fields.put("note", "领用审批驳回自动恢复");
            assetService.execute("receipt-cancel", cancelReceiptIds, fields, true);
        }
        if (!returnIds.isEmpty()) {
            ObjectNode fields = mapper.createObjectNode();
            fields.put("operator", operator.name());
            fields.put("date", LocalDate.now().toString());
            String location = text(item.path("receiveLocation").asText(""));
            fields.put("location", location.isBlank() ? "库房" : location);
            fields.put("reason", "领用审批驳回");
            fields.put("note", "领用审批驳回自动恢复");
            assetService.execute("return", returnIds, fields, true);
        }
    }

    private boolean ownedByApplicant(JsonNode asset, String applicantSubject, String applicantName) {
        String ownerSubject = text(asset.path("ownerSubject").asText(""));
        String owner = text(asset.path("owner").asText(""));
        if (!applicantSubject.isBlank() && !ownerSubject.isBlank()) {
            return applicantSubject.equals(ownerSubject);
        }
        if (!applicantName.isBlank() && !owner.isBlank() && !"未分配".equals(owner)) {
            return applicantName.equals(owner);
        }
        return true;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private List<String> requestAssetIds(JsonNode item) {
        JsonNode values = item.path("assetIds");
        if (!values.isArray() || values.isEmpty() || values.size() > 100) {
            throw new IllegalArgumentException("Executable request must contain between 1 and 100 asset ids");
        }
        List<String> ids = new ArrayList<>();
        values.forEach(value -> {
            String id = value.asText("").trim();
            if (id.isEmpty() || ids.contains(id)) {
                throw new IllegalArgumentException("Executable request contains invalid asset ids");
            }
            ids.add(id);
        });
        return List.copyOf(ids);
    }

    private String requestDate(JsonNode item, String field) {
        String value = item.path(field).asText("").trim();
        return value.isEmpty() ? LocalDate.now().toString() : LocalDate.parse(value).toString();
    }

    private String requiredField(JsonNode item, String field) {
        String value = item.path(field).asText("").trim();
        if (value.isEmpty()) throw new IllegalArgumentException("Executable request field is required: " + field);
        return value;
    }

    private Set<String> applicantSubjects(JsonNode item) {
        Set<String> subjects = new LinkedHashSet<>();
        for (String field : List.of("applicantSubject", "applicantDirectorySubject")) {
            String value = item.path(field).asText("").trim();
            if (!value.isEmpty()) subjects.add(value);
        }
        if (subjects.isEmpty()) throw new IllegalArgumentException("Approved request has no stable applicant subject");
        return Set.copyOf(subjects);
    }

    private void copyIfPresent(JsonNode source, ObjectNode target, String sourceField, String targetField) {
        String value = source.path(sourceField).asText("").trim();
        if (!value.isEmpty()) target.put(targetField, value);
    }

    private String custodian(JsonNode item, Operator operator, String requestOperator) {
        String selected = text(item.path("operator").asText());
        if (!selected.isEmpty()) return selected;
        if ("OA".equals(item.path("approvalProvider").asText("").trim())) {
            String applicant = text(item.path("applicant").asText());
            if (!applicant.isEmpty()) return applicant;
        }
        return requestOperator;
    }

    public record Operator(String name, String account, String subject, String identitySubject) {
        public Operator {
            name = text(name);
            account = text(account);
            subject = text(subject);
            identitySubject = text(identitySubject);
            if (name.isEmpty()) name = "ECP审批";
        }

        public Operator(String name, String account, String subject) {
            this(name, account, subject, subject);
        }

        public static Operator ecp() {
            return new Operator("ECP审批", "ecp-approval", "ecp-approval", "ecp-approval");
        }

        public static Operator oa() {
            return new Operator("OA审批", "oa-approval", "oa-approval", "oa-approval");
        }

        private static String text(String value) {
            return value == null ? "" : value.trim();
        }
    }
}
