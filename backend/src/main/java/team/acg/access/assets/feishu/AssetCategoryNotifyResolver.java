package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import team.acg.access.assets.store.AppStoreRepository;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves the configured category recipients for a notification.
 *
 * <p>The category catalog stores only short names on assets, so a notification
 * is matched by name and then walks up the catalog tree to find the nearest
 * configured rule. A rule can opt out of inheriting to child categories. When
 * no rule exists the caller keeps the existing administrator fallback; when a
 * rule exists but does not include the notification type, the asset is
 * intentionally suppressed instead of being sent to administrators.</p>
 */
@Component
public class AssetCategoryNotifyResolver {
    private static final Logger log = LoggerFactory.getLogger(AssetCategoryNotifyResolver.class);
    public static final String CONFIG_KEY = "assetCategoryNotifyConfigV1";
    public static final String CATEGORY_KEY = "assetCategoryTree";

    private final AppStoreRepository repository;

    public AssetCategoryNotifyResolver(AppStoreRepository repository) {
        this.repository = repository;
    }

    public Resolution resolve(List<JsonNode> assets, String notifyType) {
        List<JsonNode> values = assets == null ? List.of() : assets.stream().filter(item -> item != null).toList();
        if (values.isEmpty()) return new Resolution(false, List.of(), List.of());
        try {
            Rules rules = loadRules();
            if (rules.byCategoryId().isEmpty()) {
                return new Resolution(false, List.of(), values);
            }
            CategoryIndex categories = loadCategories();
            Map<String, AssignmentBuilder> assignments = new LinkedHashMap<>();
            List<JsonNode> fallback = new ArrayList<>();
            for (JsonNode asset : values) {
                Decision decision = decide(categoryOf(asset), notifyType, rules, categories);
                if (decision.rule() == null) {
                    if (!decision.suppressed()) fallback.add(asset);
                    continue;
                }
                if (decision.rule().recipients().isEmpty()) {
                    fallback.add(asset);
                    continue;
                }
                for (Recipient recipient : decision.rule().recipients()) {
                    String key = recipient.subject() + "|" + recipient.email();
                    assignments.computeIfAbsent(key, ignored -> new AssignmentBuilder(recipient)).assets.add(asset);
                }
            }
            List<Assignment> resolved = assignments.values().stream()
                .map(builder -> new Assignment(builder.recipient, List.copyOf(builder.assets)))
                .toList();
            return new Resolution(true, resolved, List.copyOf(fallback));
        } catch (RuntimeException error) {
            log.warn("Category notification config could not be resolved; using administrator fallback: {}",
                error.getMessage());
            return new Resolution(false, List.of(), values);
        }
    }

    private Decision decide(CategoryRef category, String notifyType, Rules rules, CategoryIndex categories) {
        if (category.id().isBlank() && category.name().isBlank()) return Decision.unconfigured();
        List<CategoryNode> candidates = candidates(category, categories);
        boolean configured = false;
        for (CategoryNode candidate : candidates) {
            CategoryNode current = candidate;
            while (current != null) {
                Rule rule = rules.byCategoryId().get(current.id());
                if (rule != null && (current.id().equals(candidate.id()) || rule.inheritChildren())) {
                    configured = true;
                    if (rule.notifyTypes().isEmpty() || rule.notifyTypes().contains(notifyType)) {
                        return new Decision(rule, false);
                    }
                    break;
                }
                current = current.parentId().isBlank() ? null : categories.byId().get(current.parentId());
            }
        }
        return new Decision(null, configured);
    }

    private List<CategoryNode> candidates(CategoryRef category, CategoryIndex categories) {
        if (!category.id().isBlank()) {
            CategoryNode byId = categories.byId().get(category.id());
            if (byId != null) return List.of(byId);
        }
        String normalized = normalize(category.name());
        List<CategoryNode> direct = categories.byName().get(normalized);
        if (direct != null && !direct.isEmpty()) return direct;
        String leaf = leafName(category.name());
        return categories.byName().getOrDefault(normalize(leaf), List.of());
    }

    private Rules loadRules() {
        Optional<AppStoreRepository.StoreValue> stored = repository.find(CONFIG_KEY);
        if (stored.isEmpty()) return Rules.empty();
        JsonNode root = stored.get().value();
        JsonNode ruleNodes = root.path("rules");
        if (!ruleNodes.isArray()) return Rules.empty();
        Map<String, Rule> rules = new LinkedHashMap<>();
        for (JsonNode node : ruleNodes) {
            Set<String> categoryIds = new LinkedHashSet<>();
            JsonNode idNodes = node.path("categoryIds");
            if (idNodes.isArray()) {
                for (JsonNode idNode : idNodes) {
                    String categoryId = text(idNode.asText());
                    if (!categoryId.isBlank()) categoryIds.add(categoryId);
                }
            }
            if (categoryIds.isEmpty()) {
                String legacyCategoryId = text(node.path("categoryId").asText());
                if (!legacyCategoryId.isBlank()) categoryIds.add(legacyCategoryId);
            }
            if (categoryIds.isEmpty()) continue;
            List<Recipient> recipients = new ArrayList<>();
            JsonNode recipientNodes = node.path("recipients");
            if (recipientNodes.isArray()) {
                for (JsonNode recipient : recipientNodes) {
                    String subject = text(recipient.path("subject").asText());
                    String name = text(recipient.path("name").asText());
                    if (subject.isBlank() || name.isBlank()) continue;
                    recipients.add(new Recipient(subject, name, text(recipient.path("email").asText())));
                }
            }
            if (recipients.isEmpty()) continue;
            Set<String> notifyTypes = new LinkedHashSet<>();
            JsonNode typeNodes = node.path("notifyTypes");
            if (typeNodes.isArray()) {
                for (JsonNode type : typeNodes) {
                    String value = text(type.asText());
                    if (!value.isBlank()) notifyTypes.add(value);
                }
            }
            boolean inheritChildren = !node.has("inheritChildren") || node.path("inheritChildren").asBoolean(true);
            Rule rule = new Rule(List.copyOf(recipients), Set.copyOf(notifyTypes), inheritChildren);
            for (String categoryId : categoryIds) rules.put(categoryId, rule);
        }
        return new Rules(Map.copyOf(rules));
    }

    private CategoryIndex loadCategories() {
        Optional<AppStoreRepository.StoreValue> stored = repository.find(CATEGORY_KEY);
        if (stored.isEmpty()) return CategoryIndex.empty();
        Map<String, CategoryNode> byId = new LinkedHashMap<>();
        Map<String, List<CategoryNode>> byName = new LinkedHashMap<>();
        indexCategories(stored.get().value(), "", "", byId, byName);
        return new CategoryIndex(Map.copyOf(byId), Map.copyOf(byName));
    }

    private void indexCategories(JsonNode nodes, String parentPath, String parentId,
                                 Map<String, CategoryNode> byId, Map<String, List<CategoryNode>> byName) {
        if (nodes == null || !nodes.isArray()) return;
        for (JsonNode node : nodes) {
            String id = text(node.path("id").asText());
            String name = text(node.path("name").asText());
            if (id.isBlank() || name.isBlank()) continue;
            String path = parentPath.isBlank() ? name : parentPath + " / " + name;
            CategoryNode category = new CategoryNode(id, name, parentId);
            byId.put(id, category);
            addName(byName, name, category);
            addName(byName, path, category);
            indexCategories(node.path("children"), path, id, byId, byName);
        }
    }

    private void addName(Map<String, List<CategoryNode>> byName, String value, CategoryNode node) {
        byName.computeIfAbsent(normalize(value), ignored -> new ArrayList<>()).add(node);
    }

    private CategoryRef categoryOf(JsonNode asset) {
        return new CategoryRef(
            first(text(asset.path("categoryId").asText()), text(asset.path("catalogId").asText())),
            first(text(asset.path("category").asText()), text(asset.path("assetCategory").asText()),
                text(asset.path("categoryName").asText())));
    }

    private static String leafName(String value) {
        String normalized = text(value);
        int separator = normalized.lastIndexOf(" / ");
        return separator < 0 ? normalized : normalized.substring(separator + 3);
    }

    private static String normalize(String value) {
        return text(value).replace('\u00A0', ' ').replace('／', '/').replaceAll("\\s+", " ")
            .toLowerCase(Locale.ROOT);
    }

    private static String first(String... values) {
        for (String value : values) {
            String normalized = text(value);
            if (!normalized.isEmpty()) return normalized;
        }
        return "";
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record Recipient(String subject, String name, String email) {}

    public record Assignment(Recipient recipient, List<JsonNode> assets) {}

    public record Resolution(boolean configured, List<Assignment> assignments, List<JsonNode> fallbackAssets) {}

    private record Rule(List<Recipient> recipients, Set<String> notifyTypes,
                        boolean inheritChildren) {}

    private record CategoryNode(String id, String name, String parentId) {}

    private record CategoryRef(String id, String name) {}

    private record CategoryIndex(Map<String, CategoryNode> byId, Map<String, List<CategoryNode>> byName) {
        static CategoryIndex empty() { return new CategoryIndex(Map.of(), Map.of()); }
    }

    private record Rules(Map<String, Rule> byCategoryId) {
        static Rules empty() { return new Rules(Map.of()); }
    }

    private record Decision(Rule rule, boolean suppressed) {
        static Decision unconfigured() { return new Decision(null, false); }
    }

    private static final class AssignmentBuilder {
        private final Recipient recipient;
        private final List<JsonNode> assets = new ArrayList<>();

        private AssignmentBuilder(Recipient recipient) {
            this.recipient = recipient;
        }
    }
}
