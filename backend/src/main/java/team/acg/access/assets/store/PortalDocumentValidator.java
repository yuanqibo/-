package team.acg.access.assets.store;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
public class PortalDocumentValidator {
    private static final int MAX_TREE_DEPTH = 10;
    private static final int MAX_TREE_NODES = 5_000;
    private static final int MAX_DOCUMENT_DEPTH = 20;
    private static final int MAX_DOCUMENT_NODES = 20_000;
    private static final int MAX_TEXT_LENGTH = 65_536;
    private static final int MAX_DOCUMENT_BYTES = 10 * 1024 * 1024;
    private static final Set<String> CATEGORY_NOTIFY_TYPES = Set.of(
        "request-borrow", "request-return", "request-handover",
        "return", "borrow-return", "handover-complete", "handover-reject", "handover-cancel");

    public void validate(String key, JsonNode value) {
        validateComplexity(key, value);
        switch (key) {
            case "assetCategoryTree", "assetLocationTree" -> validateTree(key, value);
            case "assetLabelCustomTemplatesV1" -> validateArraySize(key, value, 5_000);
            case "assetLabelPrintSettingsV2", "assetPortalAssetCodeRuleSettingsV1" -> validateObjectSize(key, value);
            case "assetPortalSelfServiceSettingsV9" -> validateSelfServiceSettings(value);
            case "assetCategoryNotifyConfigV1" -> validateCategoryNotifyConfig(value);
            case "assetCategoryTreeVersion" -> validateVersion(value);
            default -> throw new IllegalArgumentException("Unsupported portal data document: " + key);
        }
    }

    private void validateComplexity(String key, JsonNode value) {
        if (value == null || value.isNull()) throw new IllegalArgumentException(key + " cannot be null");
        if (value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES) {
            throw new IllegalArgumentException(key + " exceeds the byte limit");
        }
        int nodes = countNodes(key, value, 0);
        if (nodes > MAX_DOCUMENT_NODES) throw new IllegalArgumentException(key + " exceeds the node limit");
    }

    private int countNodes(String key, JsonNode value, int depth) {
        if (depth > MAX_DOCUMENT_DEPTH) throw new IllegalArgumentException(key + " exceeds the depth limit");
        if (value.isTextual() && value.textValue().length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException(key + " contains an oversized text value");
        }
        int count = 1;
        if (value.isContainerNode()) {
            var children = value.elements();
            while (children.hasNext()) {
                count += countNodes(key, children.next(), depth + 1);
                if (count > MAX_DOCUMENT_NODES) return count;
            }
        }
        return count;
    }

    private void validateTree(String key, JsonNode tree) {
        Set<String> ids = new HashSet<>();
        Set<String> references = new HashSet<>();
        Set<String> names = new HashSet<>();
        int count = visitNodes(key, tree, 1, ids, references, names, "");
        if (count > MAX_TREE_NODES) throw new IllegalArgumentException(key + " exceeds the node limit");
    }

    private int visitNodes(String key, JsonNode nodes, int depth, Set<String> ids, Set<String> references,
                           Set<String> names,
                           String parentPath) {
        if (!nodes.isArray()) throw new IllegalArgumentException(key + " must be an array");
        if (depth > MAX_TREE_DEPTH) throw new IllegalArgumentException(key + " exceeds the depth limit");
        int count = 0;
        for (JsonNode node : nodes) {
            if (!node.isObject()) throw new IllegalArgumentException(key + " nodes must be objects");
            String id = required(node, "id", 191);
            String name = required(node, "name", 255);
            if (!ids.add(id)) throw new IllegalArgumentException(key + " contains duplicate id: " + id);
            if ("assetLocationTree".equals(key) && !names.add(name)) {
                throw new IllegalArgumentException(key + " contains duplicate name: " + name);
            }
            String reference = "assetLocationTree".equals(key) && !parentPath.isBlank()
                ? parentPath + " / " + name : name;
            if (!references.add(reference)) {
                throw new IllegalArgumentException(key + " contains duplicate asset reference: " + reference);
            }
            count++;
            JsonNode children = node.get("children");
            if (children != null && !children.isNull()) {
                count += visitNodes(key, children, depth + 1, ids, references, names,
                    "assetLocationTree".equals(key) ? reference : "");
            }
            if (count > MAX_TREE_NODES) return count;
        }
        return count;
    }

    private void validateArraySize(String key, JsonNode value, int max) {
        if (!value.isArray() || value.size() > max) throw new IllegalArgumentException(key + " exceeds the item limit");
    }

    private void validateObjectSize(String key, JsonNode value) {
        if (!value.isObject() || value.size() > 200) throw new IllegalArgumentException(key + " is invalid");
    }

    private void validateSelfServiceSettings(JsonNode value) {
        validateObjectSize("assetPortalSelfServiceSettingsV9", value);
        for (String key : new String[] {"receiveAsset", "borrowAsset"}) {
            JsonNode policy = value.path(key);
            if (!policy.isObject()) continue;
            JsonNode rules = policy.get("scopeRules");
            if (rules == null) continue;
            if (!rules.isArray() || rules.size() > 500) throw new IllegalArgumentException(key + ".scopeRules is invalid");
            for (JsonNode rule : rules) {
                if (!rule.isObject() || rule.size() > 12) throw new IllegalArgumentException("Invalid self-service scope rule");
                requireTextArray(rule, "audienceValues", 100);
                requireTextArray(rule, "assetValues", 5_000);
                String audienceType = rule.path("audienceType").asText("all");
                if (!Set.of("all", "company", "department", "role", "employee").contains(audienceType)) {
                    throw new IllegalArgumentException("Invalid self-service audience type");
                }
                String selectorType = rule.path("assetSelectorType").asText("");
                if (!Set.of("assetIds", "categories", "locations", "tags").contains(selectorType)) {
                    throw new IllegalArgumentException("Invalid self-service asset selector type");
                }
                String assetValuesMode = rule.path("assetValuesMode").asText("inherit").trim();
                if (!Set.of("inherit", "explicit").contains(assetValuesMode)) {
                    throw new IllegalArgumentException("Invalid self-service asset values mode");
                }
                if (!rule.path("assetValues").isArray()
                    || rule.path("assetValues").isEmpty() && !"assetIds".equals(selectorType)) {
                    throw new IllegalArgumentException("Self-service asset scope must select at least one asset value");
                }
                if (!"all".equals(audienceType)
                    && (!rule.path("audienceValues").isArray() || rule.path("audienceValues").isEmpty())) {
                    throw new IllegalArgumentException("Self-service audience must select at least one value");
                }
            }
        }
    }

    private void requireTextArray(JsonNode rule, String field, int max) {
        JsonNode values = rule.get(field);
        if (values == null) return;
        if (!values.isArray() || values.size() > max) throw new IllegalArgumentException("Invalid self-service scope values");
        for (JsonNode value : values) {
            if (!value.isTextual() || value.asText().trim().length() > 191) {
                throw new IllegalArgumentException("Invalid self-service scope value");
            }
        }
    }

    private void validateVersion(JsonNode value) {
        if (!(value.isTextual() || value.isIntegralNumber())) throw new IllegalArgumentException("Category version is invalid");
    }

    private void validateCategoryNotifyConfig(JsonNode value) {
        validateObjectSize("assetCategoryNotifyConfigV1", value);
        JsonNode rules = value.get("rules");
        if (rules == null || !rules.isArray() || rules.size() > 500) {
            throw new IllegalArgumentException("Category notification rules are invalid");
        }
        Set<String> seenCategoryIds = new HashSet<>();
        for (JsonNode rule : rules) {
            if (!rule.isObject() || rule.size() > 13) {
                throw new IllegalArgumentException("Invalid category notification rule");
            }
            List<String> ruleCategoryIds = new ArrayList<>();
            JsonNode categoryIdNodes = rule.get("categoryIds");
            if (categoryIdNodes != null) {
                if (!categoryIdNodes.isArray() || categoryIdNodes.isEmpty() || categoryIdNodes.size() > 50) {
                    throw new IllegalArgumentException("Category notification categoryIds are invalid");
                }
                for (JsonNode idNode : categoryIdNodes) {
                    if (!idNode.isTextual() || idNode.asText().trim().isBlank() || idNode.asText().trim().length() > 191) {
                        throw new IllegalArgumentException("Invalid category notification categoryId");
                    }
                    ruleCategoryIds.add(idNode.asText().trim());
                }
            } else {
                ruleCategoryIds.add(required(rule, "categoryId", 191));
            }
            for (String categoryId : ruleCategoryIds) {
                if (!seenCategoryIds.add(categoryId)) {
                    throw new IllegalArgumentException("Duplicate category notification rule: " + categoryId);
                }
            }
            JsonNode categoryNameNodes = rule.get("categoryNames");
            if (categoryNameNodes != null) {
                if (!categoryNameNodes.isArray() || categoryNameNodes.size() > ruleCategoryIds.size()) {
                    throw new IllegalArgumentException("Category notification categoryNames are invalid");
                }
                for (JsonNode nameNode : categoryNameNodes) {
                    if (!nameNode.isTextual() || nameNode.asText().trim().isBlank() || nameNode.asText().trim().length() > 255) {
                        throw new IllegalArgumentException("Invalid category notification categoryName");
                    }
                }
            }
            JsonNode recipients = rule.get("recipients");
            if (recipients == null || !recipients.isArray() || recipients.isEmpty() || recipients.size() > 50) {
                throw new IllegalArgumentException("Category notification recipients are invalid");
            }
            for (JsonNode recipient : recipients) {
                if (!recipient.isObject() || recipient.size() > 8) {
                    throw new IllegalArgumentException("Invalid category notification recipient");
                }
                required(recipient, "subject", 191);
                required(recipient, "name", 191);
                String email = recipient.path("email").asText("").trim();
                if (email.length() > 191) throw new IllegalArgumentException("Invalid category notification email");
            }
            JsonNode notifyTypes = rule.get("notifyTypes");
            if (notifyTypes == null || !notifyTypes.isArray() || notifyTypes.isEmpty() || notifyTypes.size() > 20) {
                throw new IllegalArgumentException("Category notification types are invalid");
            }
            for (JsonNode type : notifyTypes) {
                if (!type.isTextual() || !CATEGORY_NOTIFY_TYPES.contains(type.asText())) {
                    throw new IllegalArgumentException("Unsupported category notification type: " + type.asText());
                }
            }
            JsonNode inheritChildren = rule.get("inheritChildren");
            if (inheritChildren != null && !inheritChildren.isBoolean()) {
                throw new IllegalArgumentException("Category notification inheritChildren must be boolean");
            }
        }
    }

    private String required(JsonNode node, String field, int maxLength) {
        String value = node.path(field).asText("").trim();
        if (value.isBlank() || value.length() > maxLength) throw new IllegalArgumentException("Invalid required field: " + field);
        return value;
    }
}
