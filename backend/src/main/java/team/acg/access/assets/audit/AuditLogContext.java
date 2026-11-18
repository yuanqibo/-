package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Request-scoped details that make audit entries describe the actual business operation. */
public final class AuditLogContext {
    private static final String ATTRIBUTE = AuditLogContext.class.getName();
    private static final String FAILURE_ATTRIBUTE = AuditLogContext.class.getName() + ".failure";
    private static final Set<String> INTERNAL_FIELDS = Set.of("operator", "operatorAccount", "operatorSubject");

    private final String action;
    private final String targetType;
    private final String targetId;
    private final String targetLabel;
    private final String detail;

    private AuditLogContext(String action, String targetType, String targetId, String targetLabel, String detail) {
        this.action = action;
        this.targetType = targetType;
        this.targetId = targetId;
        this.targetLabel = targetLabel;
        this.detail = detail;
    }

    public static void attachAssets(HttpServletRequest request, String command, List<JsonNode> assets,
                                    Collection<String> requestedIds, Collection<String> fieldNames) {
        List<String> ids = requestedIds == null ? List.of() : requestedIds.stream()
            .map(AuditLogContext::text).filter(value -> !value.isBlank()).toList();
        List<String> labels = new ArrayList<>();
        for (JsonNode asset : assets == null ? List.<JsonNode>of() : assets) {
            String label = assetLabel(asset);
            if (!label.isBlank() && !labels.contains(label)) labels.add(label);
        }
        int count = Math.max(labels.size(), ids.size());
        String targetId = targetLabel(labels, ids, count);
        ObjectNode details = JsonNodeFactory.instance.objectNode();
        details.put("command", text(command));
        ArrayNode assetIds = details.putArray("assetIds");
        ids.forEach(assetIds::add);
        if (fieldNames != null && !fieldNames.isEmpty()) {
            ArrayNode fields = details.putArray("fieldNames");
            fieldNames.stream().map(AuditLogContext::text).filter(value -> !value.isBlank())
                .filter(value -> !INTERNAL_FIELDS.contains(value))
                .sorted().forEach(fields::add);
        }
        request.setAttribute(ATTRIBUTE, new AuditLogContext(
            AuditActionCatalog.commandLabel(command), "资产", targetId, targetId, details.toString()));
    }

    public static void attachFailure(HttpServletRequest request, String reason) {
        String value = text(reason);
        if (!value.isBlank()) request.setAttribute(FAILURE_ATTRIBUTE, truncate(value, 300));
    }

    public static AuditLogContext current(HttpServletRequest request) {
        Object value = request.getAttribute(ATTRIBUTE);
        return value instanceof AuditLogContext context ? context : null;
    }

    public static String failureReason(HttpServletRequest request) {
        Object value = request.getAttribute(FAILURE_ATTRIBUTE);
        return value == null ? "" : text(value.toString());
    }

    public String action() {
        return action;
    }

    public String targetType() {
        return targetType;
    }

    public String targetId() {
        return targetId;
    }

    public String targetLabel() {
        return targetLabel;
    }

    public String detail() {
        return detail;
    }

    private static String assetLabel(JsonNode asset) {
        String name = text(asset.path("name").asText(""));
        String id = text(asset.path("id").asText(""));
        String code = text(asset.path("assetCode").asText(""));
        if (code.isBlank()) code = text(asset.path("legacyAssetCode").asText(""));
        if (code.isBlank()) code = id;
        if (!name.isBlank() && !code.isBlank()) return name + "（" + code + "）";
        if (!name.isBlank()) return name;
        return !code.isBlank() ? code : id;
    }

    private static String targetLabel(List<String> labels, List<String> ids, int count) {
        if (count == 0) return "";
        String first = !labels.isEmpty() ? labels.get(0) : ids.get(0);
        return count == 1 ? first : first + " 等 " + count + " 项资产";
    }

    private static String truncate(String value, int maxLength) {
        String text = text(value);
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
