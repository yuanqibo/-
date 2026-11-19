package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.asset.AssetScanMatcher;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.feishu.FeishuStocktakeNotifier;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Domain rules for the stocktake lifecycle described by the operation manual. */
@Service
public class StocktakeService {
    private static final Logger log = LoggerFactory.getLogger(StocktakeService.class);
    private static final int MAX_NAME = 128;
    private static final int MAX_NOTE = 4_000;
    private static final Set<String> RESULTS = Set.of("FOUND", "SUSPECT", "LOSS");
    private static final Set<String> EMPLOYEE_CONFIGURABLE_FIELDS = Set.of(
        "assetCode", "category", "name", "brand", "model", "sn", "extendedInfo", "location", "note", "image");
    private static final Set<String> CORRECTABLE_FIELDS = Set.of(
        "name", "category", "type", "model", "brand", "sn", "assetTag", "location", "company", "department",
        "ownerCompany", "custodian", "condition", "note", "image", "purchaseMethod", "purchaseDate", "price", "rent");
    private static final Map<String, EmployeeFieldPolicy> DEFAULT_EMPLOYEE_FIELDS = new LinkedHashMap<>();
    private static final Set<String> LOCKED_EMPLOYEE_REQUIRED_FIELDS = Set.of("assetCode", "name");
    private static final Set<String> LOCKED_EMPLOYEE_READONLY_FIELDS = Set.of("assetCode", "category", "brand", "location");

    static {
        DEFAULT_EMPLOYEE_FIELDS.put("assetCode", new EmployeeFieldPolicy(true, false));
        DEFAULT_EMPLOYEE_FIELDS.put("category", new EmployeeFieldPolicy(true, false));
        DEFAULT_EMPLOYEE_FIELDS.put("name", new EmployeeFieldPolicy(true, true));
        DEFAULT_EMPLOYEE_FIELDS.put("brand", new EmployeeFieldPolicy(true, false));
        DEFAULT_EMPLOYEE_FIELDS.put("model", new EmployeeFieldPolicy(false, true));
        DEFAULT_EMPLOYEE_FIELDS.put("sn", new EmployeeFieldPolicy(false, true));
        DEFAULT_EMPLOYEE_FIELDS.put("extendedInfo", new EmployeeFieldPolicy(false, true));
        DEFAULT_EMPLOYEE_FIELDS.put("location", new EmployeeFieldPolicy(true, false));
        DEFAULT_EMPLOYEE_FIELDS.put("note", new EmployeeFieldPolicy(false, true));
        DEFAULT_EMPLOYEE_FIELDS.put("image", new EmployeeFieldPolicy(false, true));
    }

    private final BusinessDataRepository repository;
    private final ObjectMapper mapper;
    private final AssetService assetService;
    private final ObjectProvider<FeishuStocktakeNotifier> stocktakeNotifier;
    private final ObjectProvider<EcpDirectoryUserService> directoryUsers;

    public StocktakeService(BusinessDataRepository repository, ObjectMapper mapper, AssetService assetService,
                            ObjectProvider<FeishuStocktakeNotifier> stocktakeNotifier,
                            ObjectProvider<EcpDirectoryUserService> directoryUsers) {
        this.repository = repository;
        this.mapper = mapper;
        this.assetService = assetService;
        this.stocktakeNotifier = stocktakeNotifier;
        this.directoryUsers = directoryUsers;
    }

    @Transactional
    public ObjectNode create(CreateCommand command, RequestIdentityService.Identity actor) {
        String name = required(command.name(), MAX_NAME, "Stocktake name is required");
        String type = normalizeType(command.type());
        String manager = text(command.manager());
        if (manager.isBlank() && actor != null) manager = actor.name();
        manager = required(manager, 191, "Stocktake manager is required");
        String reviewer = text(command.reviewer());
        if (reviewer.isBlank()) reviewer = manager;
        reviewer = required(reviewer, 191, "Stocktake reviewer is required");
        String managerSubject = text(command.managerSubject());
        String reviewerSubject = text(command.reviewerSubject());
        JsonNode scope = command.scope() == null || !command.scope().isObject()
            ? mapper.createObjectNode() : command.scope().deepCopy();
        ObjectNode settings = command.settings() == null || !command.settings().isObject()
            ? mapper.createObjectNode() : (ObjectNode) command.settings().deepCopy();
        if ("EMPLOYEE".equals(type)) normalizeEmployeeFields(settings);
        // A string scope denotes the pre-snapshot mobile payload. Keep it on the
        // compatibility counter path; object scopes opt into the detailed rules.
        boolean detailed = command.scope() != null && command.scope().isObject();
        if (detailed && actor != null && (managerSubject.isBlank() || reviewerSubject.isBlank())) {
            throw new IllegalArgumentException("Stocktake manager and reviewer must be selected from the directory");
        }
        List<JsonNode> selected = detailed
            ? assetService.list().stream().filter(asset -> matchesScope(asset, scope)).toList()
            : List.of();
        ObjectNode item = mapper.createObjectNode();
        item.put("id", "STK-" + java.util.UUID.randomUUID());
        item.put("name", name);
        item.put("type", type);
        item.put("manager", manager);
        item.put("managerSubject", managerSubject);
        item.put("owner", manager); // backwards-compatible summary field
        item.put("reviewer", reviewer);
        item.put("reviewerSubject", reviewerSubject);
        item.put("createdBy", actor == null ? manager : actor.name());
        item.put("createdAt", Instant.now().toString());
        item.put("plannedStart", text(command.plannedStart()));
        item.put("plannedEnd", text(command.plannedEnd()));
        item.put("date", text(command.plannedStart()).isBlank() ? LocalDate.now().toString() : text(command.plannedStart()));
        item.set("scope", scope);
        item.put("scopeSummary", scopeSummary(scope));
        item.set("settings", settings);
        item.put("progress", "盘点中");
        item.put("settlementStatus", "PENDING");
        ArrayNode rows = mapper.createArrayNode();
        selected.forEach(asset -> rows.add(snapshot(asset)));
        if ("EMPLOYEE".equals(type)) validateEmployeeSnapshot(rows, settings);
        item.set("items", rows);
        if ("EMPLOYEE".equals(type) && settings.path("remindEmployee").asBoolean(false)) {
            Set<String> recipientSubjects = new LinkedHashSet<>();
            rows.forEach(row -> {
                String subject = text(row.path("ownerSubject").asText());
                if (!subject.isBlank()) recipientSubjects.add(subject);
            });
            ObjectNode reminder = item.putObject("reminderDelivery");
            reminder.put("channel", "IN_APP_TASK");
            reminder.put("status", "AVAILABLE");
            reminder.put("createdAt", Instant.now().toString());
            reminder.put("recipientCount", recipientSubjects.size());
        }
        item.put("total", rows.isEmpty() && command.total() != null && command.total() > 0 ? command.total() : rows.size());
        recalculate(item);
        validateSize(item);
        FeishuStocktakeNotifier notifier = stocktakeNotifier.getIfAvailable();
        FeishuStocktakeNotifier.Notification notification = notifier != null && notifier.enabled()
            ? stocktakeNotification(item, rows, type, settings) : null;
        repository.create("stocktakes", mapper.createArrayNode().add(item));
        if (notification != null) notifyAfterCommit(notifier, notification);
        return item;
    }

    @Transactional
    public Mutation update(String id, UpdateCommand command, RequestIdentityService.Identity actor) {
        String name = required(command.name(), MAX_NAME, "Stocktake name is required");
        String type = normalizeType(command.type());
        String manager = text(command.manager());
        if (manager.isBlank() && actor != null) manager = actor.name();
        manager = required(manager, 191, "Stocktake manager is required");
        String reviewer = text(command.reviewer());
        if (reviewer.isBlank()) reviewer = manager;
        reviewer = required(reviewer, 191, "Stocktake reviewer is required");
        ObjectNode settings = command.settings() == null || !command.settings().isObject()
            ? mapper.createObjectNode() : (ObjectNode) command.settings().deepCopy();
        if ("EMPLOYEE".equals(type)) normalizeEmployeeFields(settings);
        ObjectNode scope = command.scope() != null && command.scope().isObject()
            ? (ObjectNode) command.scope().deepCopy() : null;
        String managerName = manager;
        String reviewerName = reviewer;
        return mutate(id, task -> {
            ensureOpen(task);
            task.put("name", name);
            task.put("type", type);
            task.put("manager", managerName);
            task.put("managerSubject", text(command.managerSubject()));
            task.put("owner", managerName);
            task.put("reviewer", reviewerName);
            task.put("reviewerSubject", text(command.reviewerSubject()));
            task.put("plannedStart", text(command.plannedStart()));
            task.put("plannedEnd", text(command.plannedEnd()));
            if (!text(command.plannedStart()).isBlank()) task.put("date", text(command.plannedStart()));
            task.set("settings", settings);
            if (scope != null) {
                task.set("scope", scope);
                task.put("scopeSummary", scopeSummary(scope));
                rebuildRows(task, scope);
            }
            if ("EMPLOYEE".equals(type)) validateEmployeeSnapshot(rows(task), settings);
            return task;
        });
    }

    private void rebuildRows(ObjectNode task, ObjectNode scope) {
        Map<String, JsonNode> existing = new LinkedHashMap<>();
        rows(task).forEach(row -> existing.put(text(row.path("assetId").asText()), row));
        ArrayNode rebuilt = mapper.createArrayNode();
        assetService.list().stream()
            .filter(asset -> matchesScope(asset, scope))
            .forEach(asset -> {
                JsonNode kept = existing.get(text(asset.path("assetId").asText()));
                rebuilt.add(kept != null ? kept : snapshot(asset));
            });
        task.set("items", rebuilt);
    }

    @Transactional
    public Mutation remove(String id) {
        for (int attempt = 0; attempt < 3; attempt++) {
            BusinessDataRepository.Snapshot current = snapshot();
            if (current == null || !current.document().isArray()) throw new IllegalArgumentException("Stocktake not found: " + id);
            ArrayNode tasks = (ArrayNode) current.document().deepCopy();
            boolean removed = false;
            for (int index = 0; index < tasks.size(); index++) {
                if (id.equals(tasks.get(index).path("id").asText())) {
                    if (tasks.get(index).isObject()) ensureOpen((ObjectNode) tasks.get(index));
                    tasks.remove(index);
                    removed = true;
                    break;
                }
            }
            if (!removed) throw new IllegalArgumentException("Stocktake not found: " + id);
            BusinessDataRepository.Snapshot saved = repository.update("stocktakes", tasks, current.version()).orElse(null);
            if (saved != null) return new Mutation(null, saved.document());
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Stocktake was modified concurrently");
    }

    private FeishuStocktakeNotifier.Notification stocktakeNotification(ObjectNode item, ArrayNode rows, String type,
                                                                        JsonNode settings) {
        List<NotificationRecipient> recipients = new ArrayList<>();
        recipients.add(new NotificationRecipient(item.path("managerSubject").asText(), item.path("manager").asText()));
        recipients.add(new NotificationRecipient(item.path("reviewerSubject").asText(), item.path("reviewer").asText()));
        if ("EMPLOYEE".equals(type) && settings.path("remindEmployee").asBoolean(false)) {
            Map<String, NotificationRecipient> unique = new LinkedHashMap<>();
            rows.forEach(row -> {
                String subject = text(row.path("ownerSubject").asText());
                String owner = text(row.path("owner").asText());
                if (subject.isBlank()) return;
                unique.putIfAbsent("subject:" + subject, new NotificationRecipient(subject, owner));
            });
            recipients.addAll(unique.values());
        }
        return new FeishuStocktakeNotifier.Notification(item.path("name").asText(), type,
            item.path("plannedStart").asText(), resolveEmails(recipients));
    }

    private List<String> resolveEmails(List<NotificationRecipient> recipients) {
        EcpDirectoryUserService directory = directoryUsers.getIfAvailable();
        if (directory == null) return List.of();
        Set<String> emails = new LinkedHashSet<>();
        for (NotificationRecipient recipient : recipients) {
            String email = resolveEmail(directory, recipient);
            if (validEmail(email)) emails.add(email.toLowerCase(Locale.ROOT));
        }
        if (emails.isEmpty()) {
            log.info("No Feishu stocktake recipient emails resolved: recipientCount={}", recipients.size());
        }
        return List.copyOf(emails);
    }

    private String resolveEmail(EcpDirectoryUserService directory, NotificationRecipient recipient) {
        String subject = text(recipient.subject());
        if (!subject.isEmpty()) {
            try {
                String email = text(directory.requireBySubject(subject).email());
                if (!email.isEmpty()) return email;
            } catch (RuntimeException error) {
                log.debug("Stocktake recipient subject did not resolve: subject={}", subject);
            }
        }
        String name = text(recipient.name());
        if (!name.isEmpty()) {
            try {
                EcpDirectoryUserService.DirectoryParty party = directory.requireByNames(List.of(name)).get(name);
                if (party != null) return text(party.email());
            } catch (RuntimeException error) {
                log.debug("Stocktake recipient name did not resolve uniquely: name={}", name);
            }
        }
        return "";
    }

    private boolean validEmail(String value) {
        String email = text(value);
        int at = email.indexOf('@');
        int dot = email.lastIndexOf('.');
        return at > 0 && dot > at + 1 && dot < email.length() - 1 && !email.contains(" ");
    }

    private void notifyAfterCommit(FeishuStocktakeNotifier notifier, FeishuStocktakeNotifier.Notification notification) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifier.notifyCreatedAsync(notification);
                }
            });
        } else {
            notifier.notifyCreatedAsync(notification);
        }
    }

    private record NotificationRecipient(String subject, String name) {}

    /** Limits employee self-service reads to the assets assigned to the current employee. */
    public JsonNode visibleForEmployee(JsonNode document, RequestIdentityService.Identity actor) {
        if (document == null || !document.isArray() || actor == null) return mapper.createArrayNode();
        ArrayNode visible = mapper.createArrayNode();
        for (JsonNode value : document) {
            if (!value.isObject()) continue;
            ObjectNode task = (ObjectNode) value.deepCopy();
            ArrayNode filtered = mapper.createArrayNode();
            boolean allowUnassigned = task.path("settings").path("allowUnassignedEmployee").asBoolean(false);
            if (task.path("items").isArray()) {
                for (JsonNode row : task.path("items")) {
                    String subject = row.path("ownerSubject").asText();
                    boolean ownedByEmployee = !subject.isBlank()
                        && (subject.equals(actor.subject()) || subject.equals(actor.directorySubject()));
                    boolean legacyOwnerMatch = subject.isBlank() && employeeNameMatches(row.path("owner"), actor);
                    boolean addedByEmployee = row.path("createdAsGain").asBoolean(false)
                        && (row.path("createdBySubject").asText().equals(actor.subject())
                            || row.path("createdByDirectorySubject").asText().equals(actor.directorySubject()));
                    if (ownedByEmployee || legacyOwnerMatch || addedByEmployee || (subject.isBlank() && allowUnassigned)) filtered.add(row);
                }
            }
            // An employee who has no assigned snapshot may still need this task
            // when the manager allows surplus records or unassigned assets.
            if (filtered.isEmpty() && !allowUnassigned
                && !task.path("settings").path("allowEmployeeAdd").asBoolean(false)) continue;
            task.set("items", filtered);
            JsonNode submissions = task.path("employeeSubmissions");
            if (submissions.isObject()) {
                JsonNode submission = submissions.path(employeeSubmissionKey(actor));
                if (submission.isObject()) task.set("employeeSubmission", submission.deepCopy());
            }
            task.remove("employeeSubmissions");
            recalculate(task);
            visible.add(task);
        }
        return visible;
    }

    @Transactional
    public Mutation count(String id, String assetId, CountCommand command, RequestIdentityService.Identity actor) {
        String result = command.result() == null ? "FOUND" : command.result().trim().toUpperCase(Locale.ROOT);
        if (!RESULTS.contains(result)) throw new IllegalArgumentException("Unsupported stocktake result");
        String note = bounded(command.note(), MAX_NOTE, "Stocktake note is too long");
        return mutate(id, task -> {
            ensureOpen(task);
            ObjectNode row = findRow(task, assetId);
            enforceCountScope(task, row, actor);
            enforceScanRequirement(task, row, command.scanCode(), actor);
            enforcePhotoRequirement(task, command.photo(), actor);
            Instant countedAt = Instant.now();
            row.put("result", result);
            row.put("reviewStatus", "PENDING");
            row.put("exceptionResolved", false);
            row.put("countedAt", countedAt.toString());
            row.put("countedBy", actor == null ? "系统" : actor.name());
            if (!note.isBlank()) row.put("note", note); else row.remove("note");
            if (command.photo() != null && !command.photo().isBlank()) {
                if (command.photo().length() > 700_000 || !command.photo().matches("^data:image/(png|jpeg);base64,[A-Za-z0-9+/=]+$")) {
                    throw new IllegalArgumentException("Stocktake photo must be a PNG or JPEG smaller than 700KB");
                }
                row.put("photo", command.photo());
            }
            ObjectNode changes = mapper.createObjectNode();
            if (command.fields() != null && command.fields().isObject()) {
                command.fields().fields().forEachRemaining(entry -> {
                    if (CORRECTABLE_FIELDS.contains(entry.getKey())) changes.set(entry.getKey(), entry.getValue());
                });
            }
            // The count note belongs to the stocktake row and must not silently
            // become an asset-master-data change.
            changes.remove("note");
            // Asset images can only be changed from the validated photo payload.
            changes.remove("image");
            if (actor != null && "EMPLOYEE".equals(task.path("type").asText())
                && !isAssigned(task, "managerSubject", actor)) {
                List<String> unsupported = new ArrayList<>();
                JsonNode employeeFields = task.path("settings").path("employeeFields");
                changes.fieldNames().forEachRemaining(field -> {
                    JsonNode policy = employeeFields.path(field);
                    if (!EMPLOYEE_CONFIGURABLE_FIELDS.contains(field) || !policy.isObject() || !policy.path("editable").asBoolean(false)) {
                        unsupported.add(field);
                    }
                });
                if (!unsupported.isEmpty()) {
                    throw new IllegalArgumentException("Employee cannot modify stocktake fields: " + unsupported);
                }
            }
            enforceEmployeeFieldPolicy(task, changes, note, command.photo(), row, actor);
            boolean employeeActor = actor != null && "EMPLOYEE".equals(task.path("type").asText())
                && !isAssigned(task, "managerSubject", actor);
            boolean employeeImageEditable = task.path("settings").path("employeeFields").path("image")
                .path("editable").asBoolean(false);
            if (task.path("settings").path("overwriteAssetImage").asBoolean(false)
                && command.photo() != null && !command.photo().isBlank()
                && (!employeeActor || employeeImageEditable)) {
                changes.put("image", command.photo());
            }
            row.set("changes", changes);
            appendHistory(row, "盘点", "盘点结果：" + stocktakeResultLabel(result)
                + (note.isBlank() ? "" : "；说明：" + note), actor, countedAt);
            if ("GAIN".equals(result)) {
                if (!changes.hasNonNull("name") || !changes.hasNonNull("category") || !changes.hasNonNull("location")) {
                    throw new IllegalArgumentException("Gain asset details are required");
                }
                row.set("assetDraft", changes.deepCopy());
            }
            recalculate(task);
            return task;
        });
    }

    @Transactional
    public Mutation review(String id, ReviewCommand command, RequestIdentityService.Identity actor) {
        String decision = text(command.decision()).toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED").contains(decision)) throw new IllegalArgumentException("Unsupported stocktake review decision");
        Mutation mutation = mutate(id, task -> {
            ensureOpen(task);
            enforceReviewer(task, actor);
            ObjectNode row = findRow(task, command.assetId());
            if ("PENDING".equals(row.path("result").asText())) throw new IllegalArgumentException("Asset has not been counted");
            if ("SUSPECT".equals(row.path("result").asText()) && !row.path("exceptionResolved").asBoolean(false)) {
                throw new IllegalArgumentException("Stocktake exception must be resolved before review");
            }
            row.put("reviewStatus", decision);
            Instant reviewedAt = Instant.now();
            row.put("reviewedAt", reviewedAt.toString());
            row.put("reviewedBy", actor == null ? "系统" : actor.name());
            String reason = bounded(command.reason(), MAX_NOTE, "Review reason is too long");
            if (!reason.isBlank()) row.put("reviewReason", reason);
            appendHistory(row, "APPROVED".equals(decision) ? "审核通过" : "审核驳回",
                ("APPROVED".equals(decision) ? "审核通过" : "审核驳回") + (reason.isBlank() ? "" : "；原因：" + reason),
                actor, reviewedAt);
            recalculate(task);
            return task;
        });
        if (!"APPROVED".equals(decision)) return mutation;
        ObjectNode row = findRow(mutation.item(), command.assetId());
        if (Set.of("FOUND", "SUSPECT").contains(row.path("result").asText())) {
            boolean applied = applyAssetCorrection(mutation.item(), row, actor);
            return mutate(id, task -> {
                ObjectNode approved = findRow(task, command.assetId());
                if (applied) approved.put("assetAppliedAt", Instant.now().toString());
                else approved.put("assetCorrectionDeferred", true);
                return task;
            });
        }
        return mutation;
    }

    /** Reviews a selection as one stocktake mutation so a failed row cannot leave a partial batch behind. */
    @Transactional
    public Mutation reviewBatch(String id, BatchReviewCommand command, RequestIdentityService.Identity actor) {
        String decision = text(command.decision()).toUpperCase(Locale.ROOT);
        if (!Set.of("APPROVED", "REJECTED", "PENDING").contains(decision)) throw new IllegalArgumentException("Unsupported stocktake review decision");
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        if (command.assetIds() != null) {
            for (String assetId : command.assetIds()) {
                String normalized = text(assetId);
                if (normalized.isBlank() || !selected.add(normalized)) {
                    throw new IllegalArgumentException("Stocktake batch contains an invalid or duplicate asset id");
                }
            }
        }
        if (selected.isEmpty() || selected.size() > 500) throw new IllegalArgumentException("Select between 1 and 500 stocktake assets");
        String reason = bounded(command.reason(), MAX_NOTE, "Review reason is too long");
        Set<String> revertAssetIds = new LinkedHashSet<>();
        Mutation mutation = mutate(id, task -> {
            ensureOpen(task);
            enforceReviewer(task, actor);
            List<ObjectNode> reviewRows = selected.stream().map(assetId -> findRow(task, assetId)).toList();
            for (ObjectNode row : reviewRows) {
                if (!"PENDING".equals(decision) && "PENDING".equals(row.path("result").asText())) {
                    throw new IllegalArgumentException("Asset has not been counted");
                }
                if (!"PENDING".equals(decision) && "SUSPECT".equals(row.path("result").asText())
                    && !row.path("exceptionResolved").asBoolean(false)) {
                    throw new IllegalArgumentException("Stocktake exception must be resolved before review");
                }
                if ("APPROVED".equals(row.path("reviewStatus").asText())
                    && !row.path("assetAppliedAt").asText("").isBlank()) {
                    revertAssetIds.add(row.path("assetId").asText());
                }
            }
            Instant reviewedAt = Instant.now();
            for (ObjectNode row : reviewRows) {
                if ("PENDING".equals(decision)) {
                    row.put("reviewStatus", "PENDING");
                    row.remove("reviewedAt");
                    row.remove("reviewedBy");
                    row.remove("reviewReason");
                    row.remove("assetAppliedAt");
                    row.remove("assetCorrectionDeferred");
                    appendHistory(row, "取消审核", "取消审核", actor, reviewedAt);
                } else {
                    row.put("reviewStatus", decision);
                    row.put("reviewedAt", reviewedAt.toString());
                    row.put("reviewedBy", actor == null ? "系统" : actor.name());
                    if (!reason.isBlank()) row.put("reviewReason", reason); else row.remove("reviewReason");
                    appendHistory(row, "APPROVED".equals(decision) ? "审核通过" : "审核驳回",
                        ("APPROVED".equals(decision) ? "审核通过" : "审核驳回") + (reason.isBlank() ? "" : "；原因：" + reason),
                        actor, reviewedAt);
                    if ("REJECTED".equals(decision)) {
                        row.remove("assetAppliedAt");
                        row.remove("assetCorrectionDeferred");
                    }
                }
            }
            recalculate(task);
            return task;
        });
        if (!"APPROVED".equals(decision)) {
            for (String assetId : revertAssetIds) {
                revertAssetCorrection(mutation.item(), findRow(mutation.item(), assetId), actor);
            }
        }
        if (!"APPROVED".equals(decision)) return mutation;

        Set<String> appliedAssetIds = new LinkedHashSet<>();
        for (String assetId : selected) {
            ObjectNode row = findRow(mutation.item(), assetId);
            if (Set.of("FOUND", "SUSPECT").contains(row.path("result").asText())
                && applyAssetCorrection(mutation.item(), row, actor)) appliedAssetIds.add(assetId);
        }
        return mutate(id, task -> {
            for (String assetId : selected) {
                ObjectNode row = findRow(task, assetId);
                if (!Set.of("FOUND", "SUSPECT").contains(row.path("result").asText())) continue;
                if (appliedAssetIds.contains(assetId)) row.put("assetAppliedAt", Instant.now().toString());
                else row.put("assetCorrectionDeferred", true);
            }
            return task;
        });
    }

    @Transactional
    public Mutation resolveException(String id, String assetId, String note, RequestIdentityService.Identity actor) {
        return mutate(id, task -> {
            ensureOpen(task);
            enforceManager(task, actor);
            ObjectNode row = findRow(task, assetId);
            if (!"SUSPECT".equals(row.path("result").asText())) throw new IllegalArgumentException("Only suspect assets can be resolved");
            row.put("exceptionResolved", true);
            row.put("exceptionResolvedAt", Instant.now().toString());
            row.put("exceptionResolvedBy", actor == null ? "系统" : actor.name());
            String value = required(note, MAX_NOTE, "Exception resolution note is required");
            row.put("exceptionNote", value);
            return task;
        });
    }

    /** Adds a separately tracked surplus asset; it is not a mutation of a snapshot row. */
    @Transactional
    public Mutation addGain(String id, GainCommand command, RequestIdentityService.Identity actor) {
        return mutate(id, task -> {
            ensureOpen(task);
            enforceGainCreateScope(task, actor);
            JsonNode fields = command.fields();
            if (fields == null || !fields.isObject()) throw new IllegalArgumentException("Gain asset details are required");
            ObjectNode draft = mapper.createObjectNode();
            fields.fields().forEachRemaining(entry -> {
                if (CORRECTABLE_FIELDS.contains(entry.getKey())) draft.set(entry.getKey(), entry.getValue());
            });
            required(draft.path("name").asText(), 255, "Gain asset name is required");
            required(draft.path("category").asText(), 128, "Gain asset category is required");
            required(draft.path("location").asText(), 255, "Gain asset location is required");
            String note = bounded(command.note(), MAX_NOTE, "Stocktake note is too long");
            if (!note.isBlank()) draft.put("note", note);

            ObjectNode row = mapper.createObjectNode();
            row.put("assetId", "GAIN-" + java.util.UUID.randomUUID());
            row.put("assetCode", "待入账");
            row.put("name", draft.path("name").asText());
            row.put("category", draft.path("category").asText());
            row.put("owner", draft.path("owner").asText("未分配"));
            row.put("ownerSubject", draft.path("ownerSubject").asText());
            row.put("department", draft.path("department").asText());
            row.put("company", draft.path("company").asText());
            row.put("location", draft.path("location").asText());
            row.put("result", "GAIN");
            row.put("reviewStatus", "PENDING");
            row.put("exceptionResolved", false);
            row.put("createdAsGain", true);
            row.put("countedAt", Instant.now().toString());
            row.put("countedBy", actor == null ? "系统" : actor.name());
            if (actor != null) {
                row.put("createdBySubject", actor.subject());
                row.put("createdByDirectorySubject", actor.directorySubject());
            }
            if (!note.isBlank()) row.put("note", note);
            row.set("changes", draft.deepCopy());
            row.set("assetDraft", draft);
            rows(task).add(row);
            recalculate(task);
            return task;
        });
    }

    /** Records the assignee's final acknowledgement after all of their visible assets have been counted. */
    @Transactional
    public Mutation submitEmployee(String id, RequestIdentityService.Identity actor) {
        return mutate(id, task -> {
            ensureOpen(task);
            if (!"EMPLOYEE".equals(task.path("type").asText())) throw new IllegalArgumentException("Only employee stocktakes can be submitted by an employee");
            List<ObjectNode> employeeRows = rowsForEmployeeSubmission(task, actor);
            if (employeeRows.isEmpty()) throw new IllegalArgumentException("No stocktake assets are assigned to this employee");
            if (employeeRows.stream().anyMatch(row -> "PENDING".equals(row.path("result").asText()))) {
                throw new IllegalArgumentException("Count every assigned asset before submitting the stocktake");
            }
            String key = employeeSubmissionKey(actor);
            ObjectNode submission = task.with("employeeSubmissions").putObject(key);
            submission.put("subject", key);
            submission.put("name", actor == null ? "系统" : actor.name());
            submission.put("submittedAt", Instant.now().toString());
            submission.put("assetCount", employeeRows.size());
            return task;
        });
    }

    @Transactional
    public Mutation complete(String id, RequestIdentityService.Identity actor) {
        return mutate(id, task -> {
            if (Set.of("已归档", "已撤回", "待盈亏处理").contains(task.path("progress").asText())) throw new IllegalArgumentException("Stocktake is already finalized");
            enforceReviewer(task, actor);
            ArrayNode rows = rows(task);
            Instant completedAt = Instant.now();
            rows.forEach(value -> {
                ObjectNode row = (ObjectNode) value;
                if ("PENDING".equals(row.path("result").asText())) {
                    row.put("result", "LOSS");
                    row.put("reviewStatus", "PENDING");
                    row.put("countedAt", completedAt.toString());
                    row.put("countedBy", actor == null ? "系统" : actor.name());
                    row.put("note", "整单完成时未盘资产自动标记为盘亏");
                    appendHistory(row, "整单完成", "整单完成时未盘资产自动标记为盘亏", actor, completedAt);
                }
            });
            recalculate(task);
            if (task.path("pendingReview").asInt() > 0) {
                task.put("progress", "待审核");
                return task;
            }
            task.put("completedAt", Instant.now().toString());
            task.put("completedBy", actor == null ? "系统" : actor.name());
            task.put("progress", "待盈亏处理");
            return task;
        });
    }

    @Transactional
    public Mutation settle(String id, RequestIdentityService.Identity actor) {
        return mutateAndApply(id, task -> {
            if (!Set.of("待盈亏处理", "已完成").contains(task.path("progress").asText())) throw new IllegalArgumentException("Stocktake is not ready for settlement");
            enforceReviewer(task, actor);
            if ("APPLIED".equals(task.path("settlementStatus").asText())) throw new IllegalArgumentException("Stocktake settlement is already applied");
            ArrayNode rows = rows(task);
            boolean unapproved = false;
            for (JsonNode row : rows) {
                if (!"APPROVED".equals(row.path("reviewStatus").asText())) { unapproved = true; break; }
            }
            if (unapproved) throw new IllegalArgumentException("All stocktake results must be approved before settlement");
            AssetService.Actor operationActor = actor == null ? AssetService.Actor.SYSTEM : new AssetService.Actor(actor.name(), actor.account(), actor.subject());
            List<String> losses = new ArrayList<>();
            rows.forEach(value -> {
                ObjectNode row = (ObjectNode) value;
                String result = row.path("result").asText();
                String assetId = row.path("assetId").asText();
                if (Set.of("FOUND", "SUSPECT").contains(result) && !row.hasNonNull("assetAppliedAt")) {
                    if (applyAssetCorrection(task, row, actor)) row.put("assetAppliedAt", Instant.now().toString());
                    else row.put("assetCorrectionDeferred", true);
                } else if ("LOSS".equals(result)) {
                    losses.add(assetId);
                } else if ("GAIN".equals(result) && !row.hasNonNull("materializedAssetId")) {
                    JsonNode draft = row.path("assetDraft");
                    if (!draft.isObject()) throw new IllegalArgumentException("Gain asset details are required");
                    JsonNode created = assetService.create(draft, operationActor);
                    row.put("materializedAssetId", created.path("id").asText());
                }
                row.put("settlementStatus", "APPLIED");
                row.put("settledAt", Instant.now().toString());
            });
            if (!losses.isEmpty()) assetService.markDisposedForStocktake(losses, task.path("name").asText(), operationActor);
            task.put("settlementStatus", "APPLIED");
            task.put("progress", "已归档");
            task.put("settledAt", Instant.now().toString());
            return task;
        });
    }

    private boolean applyAssetCorrection(ObjectNode task, ObjectNode row, RequestIdentityService.Identity actor) {
        String assetId = row.path("assetId").asText();
        if (assetId.isBlank()) throw new IllegalArgumentException("Stocktake asset is missing");
        ObjectNode fields = row.path("changes").isObject()
            ? ((ObjectNode) row.path("changes")).deepCopy() : mapper.createObjectNode();
        if (fields.isEmpty()) return true;
        if (assetService.isLegacyAssetCatalogReadOnly()) return false;
        fields.put("operator", actor == null ? "系统" : actor.name());
        fields.put("operatorAccount", actor == null ? "" : actor.account());
        fields.put("operatorSubject", actor == null ? "" : actor.directorySubject());
        fields.put("description", "盘点单“" + task.path("name").asText() + "”审核通过");
        assetService.execute("stocktake-correction", List.of(assetId), fields);
        return true;
    }

    private void revertAssetCorrection(ObjectNode task, ObjectNode row, RequestIdentityService.Identity actor) {
        String assetId = row.path("assetId").asText();
        ObjectNode changes = row.path("changes").isObject() ? (ObjectNode) row.path("changes") : null;
        ObjectNode snapshot = row.path("assetSnapshot").isObject() ? (ObjectNode) row.path("assetSnapshot") : null;
        if (assetId.isBlank() || changes == null || changes.isEmpty() || snapshot == null) return;
        ObjectNode restore = mapper.createObjectNode();
        changes.fieldNames().forEachRemaining(field -> {
            if ("type".equals(field)) return;
            JsonNode original = snapshot.path(field);
            if (original.isMissingNode() || original.isNull()) {
                if (!"location".equals(field) && !"category".equals(field)) restore.put(field, "");
                return;
            }
            if (Set.of("location", "category").contains(field) && original.asText().isBlank()) return;
            restore.set(field, original.deepCopy());
        });
        if (restore.isEmpty()) return;
        restore.put("operator", actor == null ? "系统" : actor.name());
        restore.put("operatorAccount", actor == null ? "" : actor.account());
        restore.put("operatorSubject", actor == null ? "" : actor.directorySubject());
        restore.put("description", "盘点单“" + task.path("name").asText() + "”取消审核，恢复资产信息");
        assetService.execute("stocktake-correction", List.of(assetId), restore);
    }

    private Mutation mutate(String id, Function<ObjectNode, ObjectNode> change) {
        for (int attempt = 0; attempt < 3; attempt++) {
            BusinessDataRepository.Snapshot current = snapshot();
            ArrayNode tasks = current == null ? mapper.createArrayNode() : (ArrayNode) current.document().deepCopy();
            ObjectNode target = findTask(tasks, id);
            ObjectNode changed = change.apply(target);
            recalculate(changed);
            validateSize(changed);
            BusinessDataRepository.Snapshot saved = current == null
                ? repository.create("stocktakes", tasks)
                : repository.update("stocktakes", tasks, current.version()).orElse(null);
            if (saved != null) return new Mutation(changed, saved.document());
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Stocktake was modified concurrently");
    }

    private Mutation mutateAndApply(String id, Function<ObjectNode, ObjectNode> change) {
        // Settlement includes asset writes in the same transaction; the optimistic snapshot is persisted last.
        return mutate(id, change);
    }

    private BusinessDataRepository.Snapshot snapshot() { return repository.find("stocktakes").orElse(null); }

    private ObjectNode findTask(ArrayNode tasks, String id) {
        for (JsonNode value : tasks) if (id.equals(value.path("id").asText())) return (ObjectNode) value;
        throw new IllegalArgumentException("Stocktake not found: " + id);
    }

    private ObjectNode findRow(ObjectNode task, String assetId) {
        for (JsonNode value : rows(task)) if (assetId.equals(value.path("assetId").asText())) return (ObjectNode) value;
        throw new IllegalArgumentException("Asset is outside this stocktake: " + assetId);
    }

    private ArrayNode rows(ObjectNode task) {
        if (!task.path("items").isArray()) task.set("items", mapper.createArrayNode());
        return (ArrayNode) task.path("items");
    }

    private void ensureOpen(ObjectNode task) {
        if (Set.of("待盈亏处理", "已完成", "已归档", "已撤回").contains(task.path("progress").asText())) {
            throw new IllegalArgumentException("Stocktake is closed");
        }
    }

    private void enforceCountScope(ObjectNode task, ObjectNode row, RequestIdentityService.Identity actor) {
        if (actor == null) return;
        if (isAssigned(task, "managerSubject", actor)) return;
        if (!"EMPLOYEE".equals(task.path("type").asText())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only assigned managers can count a normal stocktake");
        }
        if (actor.hasPermission("asset:stocktake:update")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned manager can count this employee stocktake");
        }
        if (row.path("createdAsGain").asBoolean(false)
            && (row.path("createdBySubject").asText().equals(actor.subject())
                || row.path("createdByDirectorySubject").asText().equals(actor.directorySubject()))) {
            return;
        }
        String subject = row.path("ownerSubject").asText();
        if (!subject.isBlank() && !subject.equals(actor.subject()) && !subject.equals(actor.directorySubject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Employee can only count assets under their own name");
        }
        if (subject.isBlank() && !task.path("settings").path("allowUnassignedEmployee").asBoolean(false)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Unassigned assets are excluded from employee stocktake");
        }
    }

    private void enforceGainCreateScope(ObjectNode task, RequestIdentityService.Identity actor) {
        if (actor == null || isAssigned(task, "managerSubject", actor)) return;
        if (actor.hasPermission("asset:stocktake:update")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned manager can add a surplus asset");
        }
        if (!"EMPLOYEE".equals(task.path("type").asText())
            || !task.path("settings").path("allowEmployeeAdd").asBoolean(false)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Employee surplus records are not enabled for this stocktake");
        }
    }

    private List<ObjectNode> rowsForEmployeeSubmission(ObjectNode task, RequestIdentityService.Identity actor) {
        if (actor == null) return rows(task).valueStream().map(value -> (ObjectNode) value).toList();
        boolean allowUnassigned = task.path("settings").path("allowUnassignedEmployee").asBoolean(false);
        return rows(task).valueStream().map(value -> (ObjectNode) value).filter(row -> {
            String ownerSubject = row.path("ownerSubject").asText();
            boolean owned = !ownerSubject.isBlank()
                && (ownerSubject.equals(actor.subject()) || ownerSubject.equals(actor.directorySubject()));
            boolean legacyOwnerMatch = ownerSubject.isBlank() && employeeNameMatches(row.path("owner"), actor);
            boolean created = row.path("createdAsGain").asBoolean(false)
                && (row.path("createdBySubject").asText().equals(actor.subject())
                    || row.path("createdByDirectorySubject").asText().equals(actor.directorySubject()));
            return owned || legacyOwnerMatch || created || (allowUnassigned && ownerSubject.isBlank());
        }).toList();
    }

    private boolean employeeNameMatches(JsonNode owner, RequestIdentityService.Identity actor) {
        String value = text(owner == null ? "" : owner.asText());
        if (value.isBlank() || "未分配".equals(value)) return false;
        return value.equals(text(actor.name())) || value.equals(text(actor.account()));
    }

    private String employeeSubmissionKey(RequestIdentityService.Identity actor) {
        if (actor == null) return "SYSTEM";
        String directorySubject = text(actor.directorySubject());
        return directorySubject.isBlank() ? required(actor.subject(), 191, "Employee identity is required") : directorySubject;
    }

    private void enforceManager(ObjectNode task, RequestIdentityService.Identity actor) {
        if (actor == null) return;
        String assigned = task.path("managerSubject").asText();
        if (assigned.isBlank() && actor.hasPermission("asset:stocktake:update")) return; // legacy task
        if (!isAssigned(task, "managerSubject", actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned stocktake manager can process exceptions");
        }
    }

    private void enforceReviewer(ObjectNode task, RequestIdentityService.Identity actor) {
        if (actor == null) return;
        String assigned = task.path("reviewerSubject").asText();
        if (assigned.isBlank() && actor.hasPermission("asset:stocktake:update")) return; // legacy task
        if (!isAssigned(task, "reviewerSubject", actor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned reviewer can review this stocktake");
        }
    }

    private boolean isAssigned(ObjectNode task, String key, RequestIdentityService.Identity actor) {
        String assigned = task.path(key).asText();
        return !assigned.isBlank() && (assigned.equals(actor.subject()) || assigned.equals(actor.directorySubject()));
    }

    private void enforceScanRequirement(ObjectNode task, ObjectNode row, String scanCode, RequestIdentityService.Identity actor) {
        boolean manager = actor == null || isAssigned(task, "managerSubject", actor);
        boolean required = task.path("settings").path(manager ? "adminScanOnly" : "employeeScanOnly").asBoolean(false);
        if (!required) return;
        if (!AssetScanMatcher.matches(row, scanCode, mapper)) {
            throw new IllegalArgumentException("This stocktake requires a matching asset scan");
        }
    }

    private void enforcePhotoRequirement(ObjectNode task, String photo, RequestIdentityService.Identity actor) {
        boolean manager = actor == null || isAssigned(task, "managerSubject", actor);
        JsonNode imagePolicy = task.path("settings").path("employeeFields").path("image");
        boolean required = manager
            ? task.path("settings").path("adminPhotoOnly").asBoolean(false)
            : imagePolicy.isObject() ? imagePolicy.path("required").asBoolean(false)
                : task.path("settings").path("employeePhotoOnly").asBoolean(false);
        if (required && text(photo).isBlank()) throw new IllegalArgumentException("A stocktake photo is required for this task");
    }

    private void enforceEmployeeFieldPolicy(ObjectNode task, ObjectNode changes, String note, String photo,
                                            ObjectNode row, RequestIdentityService.Identity actor) {
        if (actor == null || !"EMPLOYEE".equals(task.path("type").asText()) || isAssigned(task, "managerSubject", actor)) return;
        JsonNode fields = task.path("settings").path("employeeFields");
        if (!fields.isObject()) return;
        EMPLOYEE_CONFIGURABLE_FIELDS.forEach(field -> {
            JsonNode policy = fields.path(field);
            if (!policy.isObject()) return;
            String value = switch (field) {
                case "note" -> text(note);
                case "image" -> text(photo);
                case "extendedInfo" -> employeeExtendedInfo(row.path("assetSnapshot"));
                default -> text(changes.path(field).asText());
            };
            boolean supplied = !value.isBlank();
            boolean editable = policy.path("editable").asBoolean(false);
            // The note is a stocktake record, not an asset-master-data edit. An
            // employee must still be able to describe a suspected or lost asset.
            // The photo is a stocktake attachment, not an asset-master-data edit.
            if (!"note".equals(field) && !"image".equals(field) && !editable && supplied) {
                throw new IllegalArgumentException("Employee cannot modify stocktake field: " + field);
            }
            if ("image".equals(field)) {
                if (policy.path("required").asBoolean(false) && !supplied) {
                    throw new IllegalArgumentException("Employee must upload a stocktake photo");
                }
                return;
            }
            String snapshotValue = switch (field) {
                case "note" -> text(row.path("note").asText());
                case "extendedInfo" -> employeeExtendedInfo(row.path("assetSnapshot"));
                case "assetCode" -> text(row.path("assetCode").asText());
                default -> text(row.path("assetSnapshot").path(field).asText());
            };
            // A required field is satisfied by the existing asset snapshot; the
            // employee only has to supply it when the asset has no value yet.
            if (policy.path("required").asBoolean(false) && !supplied && snapshotValue.isBlank()) {
                throw new IllegalArgumentException("Employee must provide stocktake field: " + field);
            }
        });
    }

    private void normalizeEmployeeFields(ObjectNode settings) {
        ObjectNode fields = settings.path("employeeFields").isObject()
            ? (ObjectNode) settings.get("employeeFields") : settings.putObject("employeeFields");
        List<String> obsolete = new ArrayList<>();
        fields.fieldNames().forEachRemaining(field -> {
            if (!DEFAULT_EMPLOYEE_FIELDS.containsKey(field)) obsolete.add(field);
        });
        obsolete.forEach(fields::remove);
        DEFAULT_EMPLOYEE_FIELDS.forEach((field, defaults) -> {
            ObjectNode policy = fields.path(field).isObject()
                ? (ObjectNode) fields.get(field) : fields.putObject(field);
            boolean required = policy.path("required").asBoolean(defaults.required());
            if (LOCKED_EMPLOYEE_REQUIRED_FIELDS.contains(field)) required = true;
            boolean editable = LOCKED_EMPLOYEE_READONLY_FIELDS.contains(field)
                ? false : policy.path("editable").asBoolean(defaults.editable());
            policy.put("required", required);
            policy.put("editable", editable);
        });
    }

    private void validateEmployeeSnapshot(ArrayNode rows, JsonNode settings) {
        JsonNode fields = settings.path("employeeFields");
        List<String> missingAssets = new ArrayList<>();
        for (JsonNode row : rows) {
            List<String> missing = new ArrayList<>();
            for (String field : List.of("name", "category", "brand", "location")) {
                if (fields.path(field).path("required").asBoolean(false)
                    && text(row.path("assetSnapshot").path(field).asText()).isBlank()) {
                    missing.add(employeeFieldLabel(field));
                }
            }
            if (!missing.isEmpty()) {
                missingAssets.add(text(row.path("assetCode").asText()) + "（缺少" + String.join("、", missing) + "）");
                if (missingAssets.size() >= 5) break;
            }
        }
        if (!missingAssets.isEmpty()) {
            throw new IllegalArgumentException("以下资产缺少员工盘点必填信息，请先在资产台账补全："
                + String.join("；", missingAssets));
        }
    }

    private String employeeFieldLabel(String field) {
        return switch (field) {
            case "name" -> "资产名称";
            case "category" -> "资产分类";
            case "brand" -> "品牌";
            case "location" -> "所在位置";
            default -> field;
        };
    }

    private String employeeExtendedInfo(JsonNode snapshot) {
        String assetTag = text(snapshot.path("assetTag").asText());
        if (!assetTag.isBlank()) return assetTag;
        JsonNode tags = snapshot.path("tags");
        if (!tags.isArray()) return "";
        List<String> values = new ArrayList<>();
        tags.forEach(tag -> {
            String value = text(tag.asText());
            if (!value.isBlank()) values.add(value);
        });
        return String.join("、", values);
    }

    private ObjectNode snapshot(JsonNode asset) {
        ObjectNode row = mapper.createObjectNode();
        row.put("assetId", asset.path("id").asText());
        String assetCode = text(asset.path("assetCode").asText());
        if (assetCode.isBlank()) assetCode = text(asset.path("legacyAssetCode").asText());
        row.put("assetCode", assetCode.isBlank() ? asset.path("id").asText() : assetCode);
        row.put("name", asset.path("name").asText());
        row.put("category", asset.path("category").asText());
        row.put("owner", asset.path("owner").asText());
        row.put("ownerSubject", asset.path("ownerSubject").asText());
        row.put("department", asset.path("department").asText());
        row.put("company", asset.path("company").asText());
        row.put("ownerCompany", asset.path("ownerCompany").asText());
        row.put("location", asset.path("location").asText());
        row.put("custodian", asset.path("custodian").asText());
        row.put("status", asset.path("status").asText());
        row.put("purchaseDate", asset.path("purchaseDate").asText());
        row.put("purchaseMethod", asset.path("purchaseMethod").asText());
        row.put("result", "PENDING");
        row.put("reviewStatus", "PENDING");
        row.put("exceptionResolved", false);
        row.set("assetSnapshot", asset.deepCopy());
        return row;
    }

    private boolean matchesScope(JsonNode asset, JsonNode scope) {
        return matchesOrganizationScopes(asset, scope)
            && matchesCategoryScopes(asset, scope)
            && matchesLocationScopes(asset, scope)
            && match(scope, "companies", asset.path("company").asText())
            && match(scope, "departments", asset.path("department").asText())
            && match(scope, "ownerCompanies", asset.path("ownerCompany").asText())
            && match(scope, "categories", asset.path("category").asText())
            && match(scope, "locations", asset.path("location").asText())
            && match(scope, "administrators", asset.path("custodian").asText())
            && match(scope, "users", asset.path("owner").asText())
            && match(scope, "purchaseMethods", asset.path("purchaseMethod").asText())
            && match(scope, "statuses", asset.path("status").asText())
            && dateBetween(asset.path("purchaseDate").asText(), scope.path("purchaseStart").asText(), scope.path("purchaseEnd").asText());
    }

    /** Organization selections are a union; every other scope condition still narrows that union. */
    private boolean matchesOrganizationScopes(JsonNode asset, JsonNode scope) {
        JsonNode selections = scope.path("organizationScopes");
        if (!selections.isArray() || selections.isEmpty()) return true;
        for (JsonNode selection : selections) {
            String type = text(selection.path("type").asText());
            String companyUnionId = text(selection.path("companyUnionId").asText());
            String companyName = text(selection.path("companyName").asText());
            if (companyName.isEmpty()) companyName = text(selection.path("name").asText());
            boolean sameCompany = matchesOrganizationIdentity(asset.path("companyUnionId").asText(), asset.path("company").asText(),
                companyUnionId, companyName);
            if ("company".equals(type) && sameCompany) return true;
            if ("department".equals(type) && sameCompany
                && matchesOrganizationAny(asset.path("departmentUnionId").asText(), asset.path("department").asText(),
                selection.path("departmentUnionIds"), selection.path("departmentNames"))) return true;
        }
        return false;
    }

    private boolean matchesCategoryScopes(JsonNode asset, JsonNode scope) {
        JsonNode selections = scope.path("categoryScopes");
        if (!selections.isArray() || selections.isEmpty()) return true;
        for (JsonNode selection : selections) {
            if (matchesOrganizationAny(asset.path("categoryId").asText(), asset.path("category").asText(),
                selection.path("categoryIds"), selection.path("categoryNames"))) return true;
        }
        return false;
    }

    private boolean matchesLocationScopes(JsonNode asset, JsonNode scope) {
        JsonNode selections = scope.path("locationScopes");
        if (!selections.isArray() || selections.isEmpty()) return true;
        for (JsonNode selection : selections) {
            if (matchesOrganizationAny(asset.path("locationId").asText(), asset.path("location").asText(),
                selection.path("locationIds"), selection.path("locationNames"))) return true;
            if (matchesLocationName(asset.path("location").asText(), selection.path("locationNames"))) return true;
        }
        return false;
    }

    private boolean matchesLocationName(String assetLocation, JsonNode selectedNames) {
        String normalizedAsset = text(assetLocation);
        if (normalizedAsset.isEmpty() || !selectedNames.isArray()) return false;
        String assetLeaf = PortalReferenceCatalog.leafName(normalizedAsset);
        for (JsonNode selected : selectedNames) {
            String name = text(selected.asText());
            if (name.equals(normalizedAsset)) return true;
            if (!name.isEmpty() && PortalReferenceCatalog.leafName(name).equals(assetLeaf)) return true;
        }
        return false;
    }

    private boolean matchesOrganizationIdentity(String assetUnionId, String assetName, String selectedUnionId, String selectedName) {
        String normalizedAssetUnionId = text(assetUnionId);
        String normalizedSelectedUnionId = text(selectedUnionId);
        if (!normalizedSelectedUnionId.isEmpty() && !normalizedAssetUnionId.isEmpty()) {
            return normalizedSelectedUnionId.equals(normalizedAssetUnionId);
        }
        return !text(selectedName).isEmpty() && text(selectedName).equals(text(assetName));
    }

    private boolean matchesOrganizationAny(String assetUnionId, String assetName, JsonNode selectedUnionIds, JsonNode selectedNames) {
        String normalizedAssetUnionId = text(assetUnionId);
        if (!normalizedAssetUnionId.isEmpty() && selectedUnionIds.isArray() && selectedUnionIds.size() > 0) {
            for (JsonNode selected : selectedUnionIds) {
                if (normalizedAssetUnionId.equals(text(selected.asText()))) return true;
            }
            return false;
        }
        String normalizedAssetName = text(assetName);
        if (normalizedAssetName.isEmpty() || !selectedNames.isArray()) return false;
        for (JsonNode selected : selectedNames) {
            if (normalizedAssetName.equals(text(selected.asText()))) return true;
        }
        return false;
    }

    private boolean match(JsonNode scope, String key, String value) {
        JsonNode node = scope.path(key);
        if (!node.isArray() || node.size() == 0) return true;
        String candidate = text(value);
        for (JsonNode option : node) if (option.asText().trim().equals(candidate)) return true;
        return false;
    }

    private boolean dateBetween(String value, String start, String end) {
        if (value.isBlank()) return start.isBlank() && end.isBlank();
        if (!start.isBlank() && value.compareTo(start) < 0) return false;
        return end.isBlank() || value.compareTo(end) <= 0;
    }

    private String scopeSummary(JsonNode scope) {
        List<String> parts = new ArrayList<>();
        JsonNode organizationScopes = scope.path("organizationScopes");
        if (organizationScopes.isArray() && !organizationScopes.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (JsonNode selection : organizationScopes) {
                String name = text(selection.path("name").asText());
                if (name.isEmpty()) name = text(selection.path("companyName").asText());
                if (!name.isEmpty()) names.add(name);
            }
            if (!names.isEmpty()) parts.add("使用公司/部门：" + String.join("、", names));
        }
        JsonNode categoryScopes = scope.path("categoryScopes");
        if (categoryScopes.isArray() && !categoryScopes.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (JsonNode selection : categoryScopes) {
                String name = text(selection.path("name").asText());
                if (!name.isEmpty()) names.add(name);
            }
            if (!names.isEmpty()) parts.add("资产分类：" + String.join("、", names));
        }
        JsonNode locationScopes = scope.path("locationScopes");
        if (locationScopes.isArray() && !locationScopes.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (JsonNode selection : locationScopes) {
                String name = text(selection.path("name").asText());
                if (!name.isEmpty()) names.add(name);
            }
            if (!names.isEmpty()) parts.add("所在位置：" + String.join("、", names));
        }
        Map<String, String> labels = Map.of("companies", "公司", "departments", "部门", "ownerCompanies", "所属公司",
            "categories", "分类", "locations", "位置", "administrators", "管理员", "users", "使用人", "purchaseMethods", "购置方式", "statuses", "状态");
        labels.forEach((key, label) -> {
            JsonNode value = scope.path(key);
            if (value.isArray() && value.size() > 0) parts.add(label + "：" + value.toString());
        });
        if (!scope.path("purchaseStart").asText().isBlank() || !scope.path("purchaseEnd").asText().isBlank()) parts.add("购置日期");
        return parts.isEmpty() ? "全部资产" : String.join("；", parts);
    }

    private void recalculate(ObjectNode task) {
        ArrayNode rows = rows(task);
        int checked = 0, diff = 0, pendingReview = 0, exceptions = 0, approved = 0;
        for (JsonNode row : rows) {
            String result = row.path("result").asText("PENDING");
            if (!"PENDING".equals(result)) checked++;
            if (Set.of("LOSS", "GAIN", "SUSPECT").contains(result)) diff++;
            if ("SUSPECT".equals(result) && !row.path("exceptionResolved").asBoolean(false)) exceptions++;
            if (!"PENDING".equals(result) && !"APPROVED".equals(row.path("reviewStatus").asText("PENDING"))) pendingReview++;
            if ("APPROVED".equals(row.path("reviewStatus").asText())) approved++;
        }
        int total = rows.size() == 0 ? Math.max(0, task.path("total").asInt()) : rows.size();
        task.put("total", total);
        task.put("checked", checked);
        task.put("diff", diff);
        task.put("pendingReview", pendingReview);
        task.put("exceptions", exceptions);
        task.put("approved", approved);
        String progress = task.path("progress").asText("未开始");
        if (Set.of("已归档", "已撤回", "待盈亏处理").contains(progress)) return;
        // A reviewed task is still open until the reviewer explicitly completes it.
        // That final action is what makes its gain/loss settlement available.
        task.put("progress", total > 0 && checked >= total ? "待审核" : "盘点中");
    }

    private void validateSize(ObjectNode task) {
        if (task.toString().getBytes(StandardCharsets.UTF_8).length > 10 * 1024 * 1024) throw new IllegalArgumentException("Stocktake is too large");
    }

    private String normalizeType(String value) {
        String result = text(value).toUpperCase(Locale.ROOT);
        if (result.isBlank() || "普通盘点".equals(result) || "NORMAL".equals(result)) return "NORMAL";
        if ("员工盘点".equals(result) || "EMPLOYEE".equals(result)) return "EMPLOYEE";
        throw new IllegalArgumentException("Unsupported stocktake type");
    }

    private String required(String value, int max, String message) {
        String result = text(value);
        if (result.isBlank() || result.length() > max) throw new IllegalArgumentException(message);
        return result;
    }

    private String bounded(String value, int max, String message) {
        String result = text(value);
        if (result.length() > max) throw new IllegalArgumentException(message);
        return result;
    }

    private void appendHistory(ObjectNode row, String action, String content,
                               RequestIdentityService.Identity actor, Instant at) {
        JsonNode existing = row.get("history");
        ArrayNode history = existing instanceof ArrayNode ? (ArrayNode) existing : row.putArray("history");
        ObjectNode entry = history.addObject();
        entry.put("at", at.toString());
        entry.put("by", actor == null ? "系统" : actor.name());
        entry.put("action", action);
        entry.put("content", content);
        while (history.size() > 50) history.remove(0);
    }

    private String stocktakeResultLabel(String result) {
        return switch (result) {
            case "FOUND" -> "正常";
            case "SUSPECT" -> "存疑";
            case "LOSS" -> "盘亏";
            case "GAIN" -> "盘盈";
            default -> result;
        };
    }

    private String text(String value) { return value == null ? "" : value.trim(); }

    private record EmployeeFieldPolicy(boolean required, boolean editable) {}

    public record CreateCommand(String name, String type, String manager, String managerSubject, String reviewer,
                                String reviewerSubject, String plannedStart, String plannedEnd, Integer total,
                                JsonNode scope, JsonNode settings) {}

    public record UpdateCommand(String name, String type, String manager, String managerSubject, String reviewer,
                                String reviewerSubject, String plannedStart, String plannedEnd,
                                JsonNode scope, JsonNode settings) {}
    public record CountCommand(String result, String note, String photo, String scanCode, JsonNode fields) {}
    public record GainCommand(String note, JsonNode fields) {}
    public record ReviewCommand(String assetId, String decision, String reason) {}
    public record BatchReviewCommand(List<String> assetIds, String decision, String reason) {}
    public record Mutation(ObjectNode item, JsonNode items) {}
}
