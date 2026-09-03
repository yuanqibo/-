package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.store.AppStoreRepository;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Resolves the employee self-service asset scope. Rules are intentionally
 * data-driven so the same decision is used by list, picker and submit paths.
 */
@Service
public class SelfServiceAssetScopeService {
    public static final String SETTINGS_KEY = "assetPortalSelfServiceSettingsV9";
    private static final Set<String> AVAILABLE_SETTING_KEYS = Set.of("receiveAsset", "borrowAsset");
    private static final Set<String> AUDIENCE_TYPES = Set.of("all", "company", "department", "role", "employee");
    private static final Set<String> ASSET_SELECTOR_TYPES = Set.of("assetIds", "categories", "locations", "tags");
    private final AppStoreRepository storeRepository;
    private final PortalReferenceCatalog referenceCatalog;

    @org.springframework.beans.factory.annotation.Autowired
    public SelfServiceAssetScopeService(AppStoreRepository storeRepository, PortalReferenceCatalog referenceCatalog) {
        this.storeRepository = storeRepository;
        this.referenceCatalog = referenceCatalog;
    }

    /** Lightweight constructor retained for isolated unit tests. */
    public SelfServiceAssetScopeService(AppStoreRepository storeRepository) {
        this(storeRepository, null);
    }

    public JsonNode loadSettings() {
        return storeRepository.find(SETTINGS_KEY).map(AppStoreRepository.StoreValue::value).orElse(null);
    }

    public List<JsonNode> filterForList(List<JsonNode> assets, RequestIdentityService.Identity identity,
                                        JsonNode settings) {
        if (assets == null || assets.isEmpty()) return List.of();
        Set<String> allowed = new LinkedHashSet<>();
        for (String settingKey : AVAILABLE_SETTING_KEYS) {
            allowed.addAll(filterAvailable(assets, identity, settings, settingKey).stream()
                .map(asset -> asset.path("id").asText())
                .collect(Collectors.toSet()));
        }
        return assets.stream().filter(asset -> allowed.contains(asset.path("id").asText())).toList();
    }

    public List<JsonNode> filterAvailable(List<JsonNode> assets, RequestIdentityService.Identity identity,
                                          JsonNode settings, String settingKey) {
        if (assets == null || assets.isEmpty()) return List.of();
        java.util.Map<String, Boolean> domesticByLocation = domesticLocationCache(assets);
        JsonNode policy = scopePolicy(settings, settingKey);
        Predicate<JsonNode> predicate = availablePredicate(identity, policy, settingKey);
        return assets.stream().filter(asset -> "空闲".equals(asset.path("status").asText()))
            .filter(asset -> domesticByLocation.getOrDefault(asset.path("location").asText(""), true))
            .filter(predicate).toList();
    }

    public List<JsonNode> filterDomesticAvailable(List<JsonNode> assets) {
        if (assets == null || assets.isEmpty()) return List.of();
        java.util.Map<String, Boolean> domesticByLocation = domesticLocationCache(assets);
        return assets.stream().filter(asset -> "空闲".equals(asset.path("status").asText()))
            .filter(asset -> domesticByLocation.getOrDefault(asset.path("location").asText(""), true)).toList();
    }

    private java.util.Map<String, Boolean> domesticLocationCache(List<JsonNode> assets) {
        if (referenceCatalog == null) return java.util.Map.of();
        return assets.stream().map(asset -> asset.path("location").asText(""))
            .distinct().collect(Collectors.toMap(value -> value, referenceCatalog::isDomesticLocation));
    }

    public boolean allows(JsonNode asset, RequestIdentityService.Identity identity, JsonNode policy,
                          String settingKey) {
        return asset != null && "空闲".equals(asset.path("status").asText())
            && isDomesticLocation(asset)
            && availablePredicate(identity, policy, settingKey).test(asset);
    }

    public boolean isDomesticLocation(JsonNode asset) {
        return referenceCatalog == null
            || referenceCatalog.isDomesticLocation(asset == null ? "" : asset.path("location").asText(""));
    }

    public boolean hasEnabledRules(JsonNode policy) {
        return !enabledRules(policy).isEmpty();
    }

    /**
     * Asset scope is configured once for both employee receive and borrow.
     * Borrow retains its own enablement and approval settings, while category
     * and asset-pool selection always follow receive.
     */
    public JsonNode scopePolicy(JsonNode settings, String settingKey) {
        if (settings == null || !settings.isObject()) return null;
        JsonNode requested = settings.path(settingKey);
        if (!"borrowAsset".equals(settingKey)) return requested;
        JsonNode receive = settings.path("receiveAsset");
        if (!receive.isObject()) return requested;

        ObjectNode effective = requested.isObject()
            ? ((ObjectNode) requested).deepCopy()
            : JsonNodeFactory.instance.objectNode();
        copyScopeField(receive, effective, "categories");
        copyScopeField(receive, effective, "scopeRules");
        return effective;
    }

    private void copyScopeField(JsonNode source, ObjectNode target, String field) {
        JsonNode value = source.get(field);
        if (value == null) target.remove(field);
        else target.set(field, value);
    }

    private Predicate<JsonNode> availablePredicate(RequestIdentityService.Identity identity, JsonNode policy,
                                                   String settingKey) {
        if (!AVAILABLE_SETTING_KEYS.contains(settingKey)) return asset -> false;
        if (policy == null || !policy.isObject() || !policy.path("enabled").asBoolean(false)) return asset -> false;
        Set<String> categories = expandedCategories(values(policy.get("categories")));
        List<JsonNode> rules = enabledRules(policy);
        if (!rules.isEmpty()) {
            List<PreparedRule> preparedRules = rules.stream()
                .map(rule -> new PreparedRule(rule, "categories".equals(rule.path("assetSelectorType").asText("assetIds").trim())
                    ? expandedCategories(values(rule.get("assetValues"))) : values(rule.get("assetValues"))))
                .toList();
            // The category pool is the common asset boundary; audience rules further
            // narrow it by department and the selected asset id/location.
            return asset -> (categories.isEmpty() || categories.contains(asset.path("category").asText("")))
                && preparedRules.stream().anyMatch(rule -> matchesRule(asset, identity, rule));
        }
        // Backwards compatibility: existing installations only configured categories.
        return asset -> !categories.isEmpty() && categories.contains(asset.path("category").asText(""));
    }

    private List<JsonNode> enabledRules(JsonNode policy) {
        JsonNode rules = policy == null ? null : policy.get("scopeRules");
        if (rules == null || !rules.isArray()) return List.of();
        List<JsonNode> enabled = new ArrayList<>();
        rules.forEach(rule -> {
            // A configured rule is active. Rule removal is the only way to
            // disable it; the former per-rule switch is ignored for compatibility.
            if (rule != null && rule.isObject()) enabled.add(rule);
        });
        return enabled;
    }

    private boolean matchesRule(JsonNode asset, RequestIdentityService.Identity identity, PreparedRule prepared) {
        JsonNode rule = prepared.rule();
        String audienceType = rule.path("audienceType").asText("all").trim().toLowerCase(Locale.ROOT);
        if (!AUDIENCE_TYPES.contains(audienceType) || !matchesAudience(identity, audienceType, values(rule.get("audienceValues")))) {
            return false;
        }
        String selectorType = rule.path("assetSelectorType").asText("assetIds").trim();
        Set<String> selectorValues = prepared.assetValues();
        if (!ASSET_SELECTOR_TYPES.contains(selectorType)) return false;
        // Asset-id rules are a whitelist. An empty pool deliberately exposes
        // nothing, even when an upper category boundary is configured.
        if (selectorValues.isEmpty()) return false;
        return switch (selectorType) {
            case "assetIds" -> selectorValues.contains(asset.path("id").asText(""))
                || selectorValues.contains(asset.path("assetCode").asText(""));
            case "categories" -> selectorValues.contains(asset.path("category").asText(""));
            case "locations" -> selectorValues.contains(asset.path("location").asText(""));
            case "tags" -> asset.path("tags").isArray() && values(asset.get("tags")).stream().anyMatch(selectorValues::contains);
            default -> false;
        };
    }

    private boolean matchesAudience(RequestIdentityService.Identity identity, String type, Set<String> values) {
        if (identity == null || "all".equals(type)) return identity != null;
        if (values.isEmpty()) return false;
        return switch (type) {
            case "company" -> containsIgnoreCase(values, identity.company());
            case "department" -> containsIgnoreCase(values, identity.department())
                || identity.departmentIds().stream().anyMatch(value -> containsIgnoreCase(values, value));
            case "role" -> containsIgnoreCase(values, identity.roleCode());
            case "employee" -> containsIgnoreCase(values, identity.subject())
                || containsIgnoreCase(values, identity.directorySubject())
                || containsIgnoreCase(values, identity.account())
                || containsIgnoreCase(values, identity.name());
            default -> false;
        };
    }

    private boolean containsIgnoreCase(Collection<String> values, String expected) {
        String normalized = expected == null ? "" : expected.trim();
        return !normalized.isEmpty() && values.stream().anyMatch(value -> value.equalsIgnoreCase(normalized));
    }

    private Set<String> expandedCategories(Set<String> categories) {
        if (categories.isEmpty() || referenceCatalog == null) return categories;
        Set<String> expanded = new LinkedHashSet<>(categories);
        Set<String> descendants = referenceCatalog.expandCategories(categories);
        if (descendants != null) expanded.addAll(descendants);
        return expanded;
    }

    private Set<String> values(JsonNode node) {
        if (node == null || !node.isArray()) return Set.of();
        Set<String> result = new LinkedHashSet<>();
        node.forEach(value -> {
            if (value != null && value.isValueNode()) {
                String text = value.asText("").trim();
                if (!text.isEmpty()) result.add(text);
            }
        });
        return result;
    }

    private record PreparedRule(JsonNode rule, Set<String> assetValues) {}
}
