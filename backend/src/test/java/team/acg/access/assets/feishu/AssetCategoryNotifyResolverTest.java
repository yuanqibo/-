package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.store.AppStoreRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssetCategoryNotifyResolverTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private AppStoreRepository repository;
    private AssetCategoryNotifyResolver resolver;

    @BeforeEach
    void setUp() {
        repository = mock(AppStoreRepository.class);
        resolver = new AssetCategoryNotifyResolver(repository);
        when(repository.find(AssetCategoryNotifyResolver.CATEGORY_KEY))
            .thenReturn(Optional.of(value(categoryTree())));
    }

    @Test
    void inheritsTheNearestParentRuleForChildCategories() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(rule("cat-it", "IT设备", "周洲", true,
                "return", "borrow-return")))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("笔记本电脑")), "return");

        assertThat(resolution.configured()).isTrue();
        assertThat(resolution.fallbackAssets()).isEmpty();
        assertThat(resolution.assignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.recipient().name()).isEqualTo("周洲");
            assertThat(assignment.assets()).hasSize(1);
        });
    }

    @Test
    void respectsTheInheritanceSwitchAndFallsBackForChildren() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(rule("cat-it", "IT设备", "周洲", false, "return")))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("笔记本电脑")), "return");

        assertThat(resolution.configured()).isTrue();
        assertThat(resolution.assignments()).isEmpty();
        assertThat(resolution.fallbackAssets()).containsExactlyElementsOf(List.of(asset("笔记本电脑")));
    }

    @Test
    void suppressesAnAssetWhenTheNearestRuleDoesNotIncludeTheType() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(rule("cat-it", "IT设备", "周洲", true, "return")))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("IT设备")), "handover-complete");

        assertThat(resolution.configured()).isTrue();
        assertThat(resolution.assignments()).isEmpty();
        assertThat(resolution.fallbackAssets()).isEmpty();
    }

    @Test
    void groupsMixedCategoriesByRecipient() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(
                rule("cat-it", "IT设备", "周洲", true, "return"),
                rule("cat-admin", "行政资产", "马宇丹", true, "return")))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("IT设备"), asset("行政资产")), "return");

        assertThat(resolution.assignments()).hasSize(2);
        assertThat(resolution.assignments()).extracting(item -> item.recipient().name())
            .containsExactlyInAnyOrder("周洲", "马宇丹");
        assertThat(resolution.assignments()).allSatisfy(item -> assertThat(item.assets()).hasSize(1));
    }

    @Test
    void oneRuleCanCoverMultipleCategories() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(rule(
                List.of("cat-it", "cat-admin"), List.of("IT设备", "行政资产"), "周洲", true, "return")))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("笔记本电脑"), asset("行政资产")), "return");

        assertThat(resolution.configured()).isTrue();
        assertThat(resolution.fallbackAssets()).isEmpty();
        assertThat(resolution.assignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.recipient().name()).isEqualTo("周洲");
            assertThat(assignment.assets()).hasSize(2);
        });
    }

    @Test
    void acceptsLegacySingleCategoryRule() {
        ObjectNode legacy = rule("cat-it", "IT设备", "周洲", true, "return");
        legacy.remove("categoryIds");
        legacy.remove("categoryNames");
        legacy.put("categoryId", "cat-it").put("categoryName", "IT设备");
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(legacy))));

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("笔记本电脑")), "return");

        assertThat(resolution.assignments()).singleElement().satisfies(assignment ->
            assertThat(assignment.recipient().name()).isEqualTo("周洲"));
    }

    @Test
    void keepsTheExistingFallbackWhenNoRuleIsConfigured() {
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.empty());

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(
            List.of(asset("IT设备")), "return");

        assertThat(resolution.configured()).isFalse();
        assertThat(resolution.fallbackAssets()).hasSize(1);
    }

    @Test
    void prefersCategoryIdWhenDuplicateNamesExistInDifferentBranches() {
        when(repository.find(AssetCategoryNotifyResolver.CATEGORY_KEY))
            .thenReturn(Optional.of(value(duplicateNameCategoryTree())));
        when(repository.find(AssetCategoryNotifyResolver.CONFIG_KEY))
            .thenReturn(Optional.of(value(config(
                rule("cat-office", "办公设备", "马宇丹", true, "return"),
                rule("cat-lab", "办公设备", "周洲", true, "return")))));

        ObjectNode asset = asset("办公设备");
        asset.put("categoryId", "cat-lab");

        AssetCategoryNotifyResolver.Resolution resolution = resolver.resolve(List.of(asset), "return");

        assertThat(resolution.assignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.recipient().name()).isEqualTo("周洲");
            assertThat(assignment.assets()).containsExactly(asset);
        });
    }

    private ObjectNode asset(String category) {
        return mapper.createObjectNode().put("id", category).put("assetCode", category).put("category", category);
    }

    private ObjectNode config(ObjectNode... rules) {
        ObjectNode root = mapper.createObjectNode().put("version", 1);
        ArrayNode items = root.putArray("rules");
        for (ObjectNode rule : rules) items.add(rule);
        return root;
    }

    private ObjectNode rule(String categoryId, String categoryName, String person, boolean inheritChildren,
                            String... notifyTypes) {
        return rule(List.of(categoryId), List.of(categoryName), person, inheritChildren, notifyTypes);
    }

    private ObjectNode rule(List<String> categoryIds, List<String> categoryNames, String person,
                            boolean inheritChildren, String... notifyTypes) {
        ObjectNode rule = mapper.createObjectNode()
            .put("inheritChildren", inheritChildren);
        ArrayNode ids = rule.putArray("categoryIds");
        for (String categoryId : categoryIds) ids.add(categoryId);
        ArrayNode names = rule.putArray("categoryNames");
        for (String categoryName : categoryNames) names.add(categoryName);
        ArrayNode types = rule.putArray("notifyTypes");
        for (String type : notifyTypes) types.add(type);
        ObjectNode recipient = rule.putArray("recipients").addObject();
        recipient.put("subject", "subject-" + person);
        recipient.put("name", person);
        recipient.put("email", person + "@example.com");
        return rule;
    }

    private ArrayNode categoryTree() {
        ArrayNode tree = mapper.createArrayNode();
        ObjectNode it = tree.addObject().put("id", "cat-it").put("name", "IT设备");
        ObjectNode laptop = it.putArray("children").addObject().put("id", "cat-laptop").put("name", "笔记本电脑");
        laptop.putArray("children");
        tree.addObject().put("id", "cat-admin").put("name", "行政资产").putArray("children");
        return tree;
    }

    private ArrayNode duplicateNameCategoryTree() {
        ArrayNode tree = mapper.createArrayNode();
        ObjectNode office = tree.addObject().put("id", "cat-office").put("name", "办公设备");
        office.putArray("children");
        ObjectNode lab = tree.addObject().put("id", "cat-lab").put("name", "办公设备");
        lab.putArray("children");
        return tree;
    }

    private AppStoreRepository.StoreValue value(JsonNode node) {
        return new AppStoreRepository.StoreValue(node, Instant.now());
    }
}
