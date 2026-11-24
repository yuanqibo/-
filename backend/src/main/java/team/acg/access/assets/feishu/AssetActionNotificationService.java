package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import team.acg.access.assets.asset.AssetOperationRepository;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.ecp.EcpRequestOperatorService;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class AssetActionNotificationService {
    private static final Logger log = LoggerFactory.getLogger(AssetActionNotificationService.class);
    private static final int MAX_ASSET_CODES = 3;
    private static final Set<String> REQUEST_TYPES = Set.of("资产借用", "资产归还", "资产退还", "资产交接");
    private static final Set<String> OA_ONLY_TYPES = Set.of("资产领用", "办公设备申领");

    private static final ExecutorService NOTIFY_EXECUTOR = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "asset-action-notify");
        thread.setDaemon(true);
        return thread;
    });

    private final ObjectProvider<FeishuActionNotifier> notifier;
    private final FeishuActionProperties properties;
    private final AssetOperationRepository operations;
    private final ObjectProvider<EcpDirectoryUserService> directoryUsers;
    private final ObjectProvider<EcpRequestOperatorService> requestOperators;

    public AssetActionNotificationService(ObjectProvider<FeishuActionNotifier> notifier,
                                          FeishuActionProperties properties,
                                          AssetOperationRepository operations,
                                          ObjectProvider<EcpDirectoryUserService> directoryUsers,
                                          ObjectProvider<EcpRequestOperatorService> requestOperators) {
        this.notifier = notifier;
        this.properties = properties;
        this.operations = operations;
        this.directoryUsers = directoryUsers;
        this.requestOperators = requestOperators;
    }

    /**
     * Directory lookups needed to resolve recipients are remote calls. Preparing them on
     * the request thread delayed every asset command (returns took seconds even though the
     * write itself was fast), so the command path only enqueues the notification.
     */
    public void notifyCommandAsync(String action, ObjectNode fields, List<String> assetIds,
                                   List<JsonNode> items, RequestIdentityService.Identity operator) {
        try {
            NOTIFY_EXECUTOR.execute(() -> notifyCommand(action, fields, assetIds, items, operator));
        } catch (RuntimeException error) {
            log.warn("Feishu action notification dispatch failed: action={}, error={}",
                action, error.getMessage());
        }
    }

    public void notifyCommand(String action, ObjectNode fields, List<String> assetIds,
                              List<JsonNode> items, RequestIdentityService.Identity operator) {
        try {
            doNotifyCommand(action, fields, assetIds, items, operator, false);
        } catch (RuntimeException error) {
            log.warn("Feishu action notification preparation failed: action={}, error={}",
                action, error.getMessage());
        }
    }

    /**
     * Like {@link #notifyCommand}, but sends immediately. Call this from a
     * transaction afterCommit callback: the transaction is already committed, so
     * registering another synchronization here would silently drop the message.
     */
    public void notifyCommandNow(String action, ObjectNode fields, List<String> assetIds,
                                 List<JsonNode> items, RequestIdentityService.Identity operator) {
        try {
            doNotifyCommand(action, fields, assetIds, items, operator, true);
        } catch (RuntimeException error) {
            log.warn("Feishu action notification preparation failed: action={}, error={}",
                action, error.getMessage());
        }
    }

    private void doNotifyCommand(String action, ObjectNode fields, List<String> assetIds,
                                 List<JsonNode> items, RequestIdentityService.Identity operator,
                                 boolean sendImmediately) {
        ActionSpec spec = spec(action);
        FeishuActionNotifier feishu = notifier.getIfAvailable();
        if (spec == null || feishu == null || !feishu.enabled()) return;
        // Returns executed directly from the asset list are administrator bookkeeping,
        // not an employee request. Only self-service returns notify the owner.
        if ("return".equals(text(action))
            && (fields == null || !fields.path("selfServiceRequest").asBoolean(false))) return;

        String operatorName = first(fields == null ? "" : fields.path("operator").asText(),
            operator == null ? "" : operator.name(), "资产管理员");
        String date = LocalDate.now().toString();
        int count = items == null ? 0 : items.size();
        if (count == 0 && assetIds != null) count = assetIds.size();
        JsonNode operation = latestOperation(assetIds, spec.operationType(), spec.operationStatuses());
        String orderId = operation == null ? "" : text(operation.path("id").asText());

        List<Recipient> recipients;
        if (spec.operationParty()) {
            recipients = List.of(new Recipient(
                operation == null ? "" : operation.path("partySubject").asText(),
                operation == null ? "" : operation.path("party").asText(),
                operation == null ? "" : first(operation.path("email").asText(),
                    operation.path("previousEmail").asText())));
        } else if (spec.adminRecipient()) {
            recipients = adminRecipients(operator);
        } else {
            recipients = List.of(new Recipient(
                fields == null ? "" : fields.path(spec.subjectField()).asText(),
                fields == null ? "" : fields.path(spec.nameField()).asText(),
                fields == null ? "" : recipientEmail(fields, spec)));
        }
        List<String> emails = resolveEmails(recipients);
        if (emails.isEmpty() && !spec.adminRecipient()) {
            Recipient intended = recipients.isEmpty() ? new Recipient("", "", "") : recipients.get(0);
            log.warn("Feishu action notification recipient unresolved; falling back to administrators: "
                    + "action={}, order={}, subject={}, name={}",
                action, orderId, intended.subject(), intended.name());
            emails = resolveEmails(adminRecipients(operator));
        }
        if (emails.isEmpty()) {
            log.info("Feishu action notification skipped: no resolvable recipient emails, action={}, order={}",
                action, orderId);
            return;
        }

        String content = spec.adminRecipient()
            ? operatorName + " 于 " + date + " 办理了" + spec.label()
                + "，共 " + count + " 项资产" + orderSuffix(orderId) + "，请知悉。"
            : "您有 " + operatorName + " 于 " + date + " 办理的" + spec.label()
                + orderSuffix(orderId) + (spec.completion() ? "，请知悉。" : "，请及时处理。");
        String detail = detail(count, items);
        sendAfterCommit(feishu, new FeishuActionNotifier.Notification(
            spec.title(), content, detail, spec.path(), emails), sendImmediately);
    }

    public void notifyRequestCreated(ObjectNode item, RequestIdentityService.Identity operator) {
        try {
            doNotifyRequestCreated(item, operator);
        } catch (RuntimeException error) {
            log.warn("Feishu request notification preparation failed: request={}, error={}",
                item == null ? "" : item.path("id").asText(), error.getMessage());
        }
    }

    private void doNotifyRequestCreated(ObjectNode item, RequestIdentityService.Identity operator) {
        FeishuActionNotifier feishu = notifier.getIfAvailable();
        if (feishu == null || !feishu.enabled() || item == null) return;
        String type = text(item.path("type").asText());
        if (OA_ONLY_TYPES.contains(type) || !REQUEST_TYPES.contains(type)) return;
        if ("OA".equalsIgnoreCase(text(item.path("approvalProvider").asText()))) return;

        List<String> emails = resolveEmails(adminRecipients(operator));
        if (emails.isEmpty()) {
            log.info("Feishu request notification skipped: no resolvable recipient emails, request={}",
                item.path("id").asText());
            return;
        }
        String applicant = first(item.path("applicant").asText(),
            operator == null ? "" : operator.name(), "员工");
        String date = LocalDate.now().toString();
        String content = applicant + " 于 " + date + " 提交的" + type
            + "，申请单号：" + text(item.path("id").asText()) + "，请及时处理。";
        String detail = "";
        String department = text(item.path("department").asText());
        if (!department.isEmpty()) detail = "**申请部门**：" + safe(department);
        sendAfterCommit(feishu, new FeishuActionNotifier.Notification(
            requestTitle(type), content, detail, text(properties.getRequestsPath()), emails));
    }

    private void sendAfterCommit(FeishuActionNotifier feishu, FeishuActionNotifier.Notification notification) {
        sendAfterCommit(feishu, notification, false);
    }

    private void sendAfterCommit(FeishuActionNotifier feishu, FeishuActionNotifier.Notification notification,
                                 boolean sendImmediately) {
        if (!sendImmediately && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    feishu.sendAsync(notification);
                }
            });
        } else {
            feishu.sendAsync(notification);
        }
    }

    private ActionSpec spec(String action) {
        return switch (text(action)) {
            case "return" -> new ActionSpec("退库提醒", "资产退库", "RETURN", Set.of("已完成"),
                false, true, true, "", "", text(properties.getReceiveReturnPath()));
            case "borrow" -> new ActionSpec("借用提醒", "资产借用", "BORROW", Set.of("待签字", "待归还"),
                false, false, false, "borrowerSubject", "borrower", text(properties.getBorrowReturnPath()));
            case "borrow-return" -> new ActionSpec("借用归还提醒", "借用归还", "BORROW_RETURN", Set.of("已完成"),
                false, true, true, "", "", text(properties.getBorrowReturnPath()));
            case "handover" -> new ActionSpec("交接提醒", "资产交接", "HANDOVER", Set.of("待签字", "已完成"),
                false, false, false, "receiverSubject", "receiver", text(properties.getHandoverPath()));
            // receipt-sign was used by older clients to sign a handover and
            // persisted the record as 已签字. Accept both states so the
            // receiver is still resolved instead of falling back to admins.
            case "handover-sign" -> new ActionSpec("交接完成提醒", "交接签字", "HANDOVER", Set.of("已完成", "已签字"),
                true, false, true, "", "", text(properties.getHandoverPath()));
            case "handover-reject" -> new ActionSpec("交接退回提醒", "交接退回", "HANDOVER", Set.of("已打回"),
                true, false, true, "", "", text(properties.getHandoverPath()));
            case "handover-cancel" -> new ActionSpec("交接取消提醒", "交接取消", "HANDOVER", Set.of("已取消", "已终止"),
                true, false, true, "", "", text(properties.getHandoverPath()));
            default -> null;
        };
    }

    private List<Recipient> adminRecipients(RequestIdentityService.Identity operator) {
        List<Recipient> recipients = new ArrayList<>();
        EcpRequestOperatorService operators = requestOperators.getIfAvailable();
        if (operators != null) {
            for (EcpRequestOperatorService.RequestOperator item : operators.list()) {
                recipients.add(new Recipient(item.subject(), item.name(), ""));
            }
        }
        if (recipients.isEmpty() && operator != null && validEmail(operator.email())) {
            recipients.add(new Recipient(operator.directorySubject(), operator.name(), operator.email()));
        }
        return recipients;
    }

    private List<String> resolveEmails(List<Recipient> recipients) {
        if (recipients == null || recipients.isEmpty()) return List.of();
        EcpDirectoryUserService directory = directoryUsers.getIfAvailable();
        Set<String> emails = new LinkedHashSet<>();
        for (Recipient recipient : recipients) {
            String email = resolveEmail(directory, recipient);
            if (validEmail(email)) emails.add(email.toLowerCase(Locale.ROOT));
        }
        return List.copyOf(emails);
    }

    private String resolveEmail(EcpDirectoryUserService directory, Recipient recipient) {
        String subject = text(recipient.subject());
        if (directory != null && !subject.isEmpty()) {
            try {
                String email = text(directory.requireBySubject(subject).email());
                if (validEmail(email)) return email;
            } catch (RuntimeException error) {
                log.debug("Action notification subject did not resolve: subject={}", subject);
            }
        }
        String email = text(recipient.email());
        if (validEmail(email)) return email;
        if (directory == null) return "";
        String name = text(recipient.name());
        if (!name.isEmpty()) {
            try {
                EcpDirectoryUserService.DirectoryParty party = directory.requireByNames(List.of(name)).get(name);
                if (party != null && validEmail(party.email())) return party.email();
            } catch (RuntimeException error) {
                log.debug("Action notification name did not resolve uniquely: name={}", name);
            }
        }
        return "";
    }

    private JsonNode latestOperation(List<String> assetIds, String type, Set<String> statuses) {
        if (assetIds == null || assetIds.isEmpty()) return null;
        for (String assetId : assetIds) {
            if (assetId == null || assetId.isBlank()) continue;
            try {
                return operations.findLatest(assetId, type, statuses);
            } catch (RuntimeException ignored) {
                // The operation may already have moved to another status; try the next asset.
            }
        }
        return null;
    }

    private String detail(int count, List<JsonNode> items) {
        List<String> lines = new ArrayList<>();
        lines.add("**资产数量**：" + count);
        List<String> codes = new ArrayList<>();
        if (items != null) {
            for (JsonNode item : items) {
                String code = first(item.path("assetCode").asText(), item.path("legacyAssetCode").asText(),
                    item.path("id").asText());
                if (!code.isEmpty() && !codes.contains(code)) codes.add(code);
                if (codes.size() >= MAX_ASSET_CODES) break;
            }
        }
        if (!codes.isEmpty()) lines.add("**资产编码**：" + safe(String.join("、", codes)));
        return String.join("\n", lines);
    }

    private String requestTitle(String type) {
        return switch (type) {
            case "资产借用" -> "借用申请提醒";
            case "资产归还" -> "归还申请提醒";
            case "资产退还" -> "退库申请提醒";
            case "资产交接" -> "交接申请提醒";
            default -> type + "提醒";
        };
    }

    private String recipientEmail(ObjectNode fields, ActionSpec spec) {
        return switch (spec.subjectField()) {
            case "borrowerSubject" -> first(fields.path("borrowerEmail").asText(), fields.path("email").asText());
            case "receiverSubject" -> first(fields.path("receiverEmail").asText(), fields.path("email").asText());
            default -> fields.path("email").asText();
        };
    }

    private String orderSuffix(String orderId) {
        return orderId.isEmpty() ? "" : "，单号：" + orderId;
    }

    private static boolean validEmail(String value) {
        String email = text(value);
        int at = email.indexOf('@');
        int dot = email.lastIndexOf('.');
        return at > 0 && dot > at + 1 && dot < email.length() - 1 && !email.contains(" ");
    }

    private static String safe(String value) {
        return text(value).replace("\r", " ").replace("\n", " ").replace("*", "\\*");
    }

    private static String first(String... values) {
        if (values == null) return "";
        for (String value : values) {
            String normalized = text(value);
            if (!normalized.isEmpty()) return normalized;
        }
        return "";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private record Recipient(String subject, String name, String email) {}

    private record ActionSpec(String title, String label, String operationType, Set<String> operationStatuses,
                              boolean adminRecipient, boolean operationParty, boolean completion,
                              String subjectField, String nameField, String path) {}
}
