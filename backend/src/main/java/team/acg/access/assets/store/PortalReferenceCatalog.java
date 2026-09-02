package team.acg.access.assets.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.Locale;
import java.util.Optional;

@Component
public class PortalReferenceCatalog {
    public static final String CATEGORY_KEY = "assetCategoryTree";
    public static final String LOCATION_KEY = "assetLocationTree";
    private static final Set<String> FOREIGN_LOCATION_NAMES = Set.of(
        "东南亚", "海外", "国外", "境外", "马来西亚", "新加坡", "日本", "韩国", "美国", "欧洲", "澳大利亚");

    private final AppStoreRepository repository;

    public PortalReferenceCatalog(AppStoreRepository repository) {
        this.repository = repository;
    }

    public Set<String> categories() {
        return configuredValues(CATEGORY_KEY, "category");
    }

    /**
     * Expands selected category names to include all descendants in the
     * configured category tree. The stored selection remains the original
     * parent or child name; expansion is only used when enforcing a scope.
     */
    public Set<String> expandCategories(Collection<String> selected) {
        Set<String> result = new LinkedHashSet<>();
        if (selected != null) {
            selected.stream().filter(Objects::nonNull).map(PortalReferenceCatalog::text)
                .filter(value -> !value.isEmpty()).forEach(result::add);
        }
        if (result.isEmpty()) return result;
        Optional<JsonNode> configured = repository.find(CATEGORY_KEY).map(AppStoreRepository.StoreValue::value);
        if (configured.isEmpty()) return result;
        Set<String> selectedNames = Set.copyOf(result);
        expandCategoryNodes(configured.get(), selectedNames, result);
        return Collections.unmodifiableSet(result);
    }

    private static void expandCategoryNodes(JsonNode nodes, Set<String> selected, Set<String> result) {
        if (nodes == null || !nodes.isArray()) return;
        for (JsonNode node : nodes) {
            if (!node.isObject()) continue;
            String name = text(node.path("name").asText());
            if (name.isEmpty()) continue;
            if (selected.contains(name)) collectCategoryNames(node, result);
            expandCategoryNodes(node.path("children"), selected, result);
        }
    }

    private static void collectCategoryNames(JsonNode node, Set<String> result) {
        if (node == null || !node.isObject()) return;
        String name = text(node.path("name").asText());
        if (!name.isEmpty()) result.add(name);
        JsonNode children = node.path("children");
        if (children.isArray()) children.forEach(child -> collectCategoryNames(child, result));
    }

    public Set<String> locations() {
        return configuredValues(LOCATION_KEY, "location");
    }

    /**
     * Returns whether an asset location is in the domestic location branch.
     * Explicit node metadata wins; older catalogs without metadata fall back to
     * the known foreign branch names so existing installations remain compatible.
     */
    public boolean isDomesticLocation(String location) {
        String normalized = text(location);
        if (normalized.isEmpty()) return true;
        Optional<JsonNode> configured = repository.find(LOCATION_KEY).map(AppStoreRepository.StoreValue::value);
        if (configured.isPresent()) {
            Boolean configuredResult = domesticLocation(configured.get(), normalized, "", null);
            if (configuredResult != null) return configuredResult;
        }
        return !containsForeignLocationName(normalized);
    }

    private static Boolean domesticLocation(JsonNode nodes, String target, String parentPath,
                                            Boolean inheritedDomestic) {
        if (nodes == null || !nodes.isArray()) return null;
        for (JsonNode node : nodes) {
            if (!node.isObject()) continue;
            String name = text(node.path("name").asText());
            if (name.isEmpty()) continue;
            String path = parentPath.isEmpty() ? name : parentPath + " / " + name;
            Boolean domestic = inheritedDomestic;
            if (node.has("domestic") && node.get("domestic").isBoolean()) {
                domestic = Boolean.valueOf(node.get("domestic").asBoolean());
            }
            if (domestic == null) domestic = !containsForeignLocationName(name);
            if (target.equals(path)) return domestic;
            Boolean childResult = domesticLocation(node.path("children"), target, path, domestic);
            if (childResult != null) return childResult;
        }
        return null;
    }

    private static boolean containsForeignLocationName(String value) {
        String normalized = value.toLowerCase(Locale.ROOT);
        return FOREIGN_LOCATION_NAMES.stream().anyMatch(name -> normalized.contains(name.toLowerCase(Locale.ROOT)));
    }

    public ReferenceChange changes(String key, JsonNode nextTree) {
        if (!Set.of(CATEGORY_KEY, LOCATION_KEY).contains(key)) return ReferenceChange.none();
        JsonNode previousTree = repository.find(key).map(AppStoreRepository.StoreValue::value).orElse(null);
        Map<String, String> previous = flatten(key, previousTree);
        Map<String, String> next = flatten(key, nextTree);
        Map<String, NodeState> previousNodes = indexNodes(previousTree);
        Map<String, NodeState> nextNodes = indexNodes(nextTree);
        Set<String> nextValues = Set.copyOf(next.values());
        Map<String, String> replacements = new LinkedHashMap<>();
        Set<String> removed = new LinkedHashSet<>();

        previous.forEach((id, oldValue) -> {
            String nextValue = next.get(id);
            if (nextValue == null) {
                if (!nextValues.contains(oldValue)) removed.add(oldValue);
            } else if (!oldValue.equals(nextValue) && !nextValues.contains(oldValue)) {
                replacements.put(oldValue, nextValue);
            }
        });
        boolean created = nextNodes.keySet().stream().anyMatch(id -> !previousNodes.containsKey(id));
        boolean deleted = previousNodes.keySet().stream().anyMatch(id -> !nextNodes.containsKey(id));
        boolean updated = previousNodes.entrySet().stream().anyMatch(entry -> {
            NodeState nextNode = nextNodes.get(entry.getKey());
            return nextNode != null && (!Objects.equals(entry.getValue().parentId(), nextNode.parentId())
                || entry.getValue().position() != nextNode.position()
                || !Objects.equals(entry.getValue().content(), nextNode.content()));
        });
        boolean toggled = previousNodes.entrySet().stream().anyMatch(entry -> {
            NodeState nextNode = nextNodes.get(entry.getKey());
            return nextNode != null && entry.getValue().enabled() != nextNode.enabled();
        });
        return new ReferenceChange(
            CATEGORY_KEY.equals(key) ? "category" : "location",
            Map.copyOf(replacements), Set.copyOf(removed), nextValues, created, deleted, updated, toggled);
    }

    private Set<String> configuredValues(String key, String label) {
        return repository.find(key)
            .map(record -> Set.copyOf(flatten(key, record.value()).values()))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Portal " + label + " catalog is not configured"));
    }

    static Map<String, String> flatten(String key, JsonNode tree) {
        Map<String, String> values = new LinkedHashMap<>();
        flattenNodes(key, tree, "", values);
        return values;
    }

    private static Map<String, NodeState> indexNodes(JsonNode tree) {
        Map<String, NodeState> nodes = new LinkedHashMap<>();
        indexNodes(tree, "", nodes);
        return nodes;
    }

    private static void indexNodes(JsonNode tree, String parentId, Map<String, NodeState> nodes) {
        if (tree == null || !tree.isArray()) return;
        for (int position = 0; position < tree.size(); position++) {
            JsonNode node = tree.get(position);
            if (!node.isObject()) continue;
            String id = text(node.path("id").asText());
            if (id.isEmpty()) continue;
            ObjectNode content = (ObjectNode) node.deepCopy();
            content.remove("children");
            boolean enabled = content.path("enabled").asBoolean(true);
            content.remove("enabled");
            nodes.put(id, new NodeState(parentId, position, content.toString(), enabled));
            indexNodes(node.path("children"), id, nodes);
        }
    }

    private static void flattenNodes(String key, JsonNode nodes, String parentPath, Map<String, String> values) {
        if (nodes == null || !nodes.isArray()) return;
        for (JsonNode node : nodes) {
            String id = text(node.path("id").asText());
            String name = text(node.path("name").asText());
            if (id.isEmpty() || name.isEmpty()) continue;
            String reference = LOCATION_KEY.equals(key) && !parentPath.isEmpty()
                ? parentPath + " / " + name : name;
            values.put(id, reference);
            flattenNodes(key, node.path("children"), LOCATION_KEY.equals(key) ? reference : "", values);
        }
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    private record NodeState(String parentId, int position, String content, boolean enabled) {}

    public record ReferenceChange(String field, Map<String, String> replacements, Set<String> removed,
                                  Set<String> allowedValues, boolean created, boolean deleted,
                                  boolean updated, boolean toggled) {
        static ReferenceChange none() {
            return new ReferenceChange("", Map.of(), Set.of(), Set.of(), false, false, false, false);
        }

        public boolean applies() {
            return !field.isEmpty();
        }
    }
}
