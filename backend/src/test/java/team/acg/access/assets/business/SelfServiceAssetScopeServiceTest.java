package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.store.AppStoreRepository;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SelfServiceAssetScopeServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final SelfServiceAssetScopeService service = new SelfServiceAssetScopeService(mock(AppStoreRepository.class));
    private final RequestIdentityService.Identity salesEmployee = new RequestIdentityService.Identity(
        "李雷", "lilei", "user-1", "user-1", "tenant-1", "销售部", "示例公司",
        Set.of("dept-sales"), "employee", Set.of("asset:item:view", "asset:request:create"));
    private final RequestIdentityService.Identity assetManager = new RequestIdentityService.Identity(
        "管理员", "admin", "admin-1", "admin-1", "tenant-1", "信息部", "示例公司",
        Set.of("dept-it"), "admin", Set.of("asset:item:view", "asset:request:create"));

    @Test
    void departmentRuleOnlyExposesMatchingAssetPool() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"scopeRules":[
              {"enabled":true,"audienceType":"department","audienceValues":["dept-sales"],
               "assetSelectorType":"assetIds","assetValues":["A-1"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void commonCategoryPoolLimitsAudienceRules() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["笔记本电脑"],"scopeRules":[
              {"enabled":true,"audienceType":"department","audienceValues":["dept-sales"],
               "assetSelectorType":"locations","assetValues":["杭州仓库"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"笔记本电脑\",\"location\":\"杭州仓库\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"location\":\"杭州仓库\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void emptyAssetIdSelectorDoesNotExposeTheCommonCategoryPool() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["笔记本电脑"],"scopeRules":[
              {"enabled":true,"audienceType":"all","audienceValues":[],
               "assetSelectorType":"assetIds","assetValues":[]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"笔记本电脑\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset")).isEmpty();
    }

    @Test
    void configuredRuleRemainsActiveWhenLegacySwitchIsFalse() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"scopeRules":[
              {"enabled":false,"audienceType":"all","audienceValues":[],
               "assetSelectorType":"assetIds","assetValues":["A-1"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void explicitEmptyAssetIdSelectorDoesNotExposeTheCommonCategoryPool() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["笔记本电脑"],"scopeRules":[
              {"enabled":true,"audienceType":"all","audienceValues":[],
               "assetSelectorType":"assetIds","assetValues":[],"assetValuesMode":"explicit"}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"笔记本电脑\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset")).isEmpty();
    }

    @Test
    void managerSelfServiceDoesNotBypassAnEmptyAssetIdSelector() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["笔记本电脑"],"scopeRules":[
              {"enabled":true,"audienceType":"all","audienceValues":[],
               "assetSelectorType":"assetIds","assetValues":[],"assetValuesMode":"explicit"}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"笔记本电脑\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, assetManager, settings, "receiveAsset")).isEmpty();
        assertThat(service.allows(assets.get(1), assetManager, settings.path("receiveAsset"), "receiveAsset"))
            .isFalse();
    }

    @Test
    void legacyCategoriesRemainTheFallbackWhenNoScopeRulesExist() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["笔记本电脑"]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"笔记本电脑\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void parentCategoryMatchesDescendantAssetsWithoutChangingStoredSelection() throws Exception {
        var repository = mock(AppStoreRepository.class);
        when(repository.find(PortalReferenceCatalog.CATEGORY_KEY)).thenReturn(Optional.of(new AppStoreRepository.StoreValue(
            mapper.readTree("[{\"id\":\"it\",\"name\":\"IT设备\",\"children\":[{\"id\":\"monitor\",\"name\":\"显示器\",\"children\":[]},{\"id\":\"laptop\",\"name\":\"笔记本电脑\",\"children\":[]}]}]"),
            java.time.Instant.now())));
        var scopedService = new SelfServiceAssetScopeService(repository, new PortalReferenceCatalog(repository));
        var settings = mapper.readTree("{\"receiveAsset\":{\"enabled\":true,\"categories\":[\"IT设备\"]}}");
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"显示器\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"笔记本电脑\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-3\",\"category\":\"办公家具\",\"status\":\"空闲\"}"));

        assertThat(scopedService.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1", "A-2");
    }

    @Test
    void parentCategoryCanBoundAnExplicitAssetPool() throws Exception {
        var repository = mock(AppStoreRepository.class);
        when(repository.find(PortalReferenceCatalog.CATEGORY_KEY)).thenReturn(Optional.of(new AppStoreRepository.StoreValue(
            mapper.readTree("[{\"id\":\"it\",\"name\":\"IT设备\",\"children\":[{\"id\":\"monitor\",\"name\":\"显示器\",\"children\":[]},{\"id\":\"server\",\"name\":\"服务器\",\"children\":[]}]}]"),
            java.time.Instant.now())));
        var scopedService = new SelfServiceAssetScopeService(repository, new PortalReferenceCatalog(repository));
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"categories":["IT设备"],"scopeRules":[
              {"enabled":true,"audienceType":"all","assetSelectorType":"assetIds","assetValues":["A-1"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"category\":\"显示器\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"category\":\"服务器\",\"status\":\"空闲\"}"));

        assertThat(scopedService.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void employeeRuleMatchesStableSubjectOrAccount() throws Exception {
        var settings = mapper.readTree("""
            {"borrowAsset":{"enabled":true,"scopeRules":[
              {"enabled":true,"audienceType":"employee","audienceValues":["lilei"],
               "assetSelectorType":"categories","assetValues":["显示器"]}
            ]}}
            """);
        var asset = mapper.readTree("{\"id\":\"A-1\",\"category\":\"显示器\",\"status\":\"空闲\"}");

        assertThat(service.allows(asset, salesEmployee, settings.path("borrowAsset"), "borrowAsset")).isTrue();
    }

    @Test
    void receiveAndBorrowKeepIndependentAssetScopes() throws Exception {
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"scopeRules":[
              {"audienceType":"all","assetSelectorType":"assetIds","assetValues":["A-1"]}
            ]},"borrowAsset":{"enabled":true,"scopeRules":[
              {"audienceType":"all","assetSelectorType":"assetIds","assetValues":["A-2"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"status\":\"空闲\"}"));

        assertThat(service.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
        assertThat(service.filterAvailable(assets, salesEmployee, settings, "borrowAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-2");
    }

    @Test
    void excludesOverseasIdleAssetsWhenCatalogMarksTheLocationAsForeign() throws Exception {
        var catalog = mock(PortalReferenceCatalog.class);
        var scopedService = new SelfServiceAssetScopeService(mock(AppStoreRepository.class), catalog);
        when(catalog.isDomesticLocation("东南亚 / 新加坡")).thenReturn(false);
        when(catalog.isDomesticLocation("杭州公司 / 19幢1楼")).thenReturn(true);
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"scopeRules":[
              {"enabled":true,"audienceType":"all","assetSelectorType":"categories","assetValues":["笔记本电脑"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"CN-1\",\"category\":\"笔记本电脑\",\"location\":\"杭州公司 / 19幢1楼\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"OVERSEAS-1\",\"category\":\"笔记本电脑\",\"location\":\"东南亚 / 新加坡\",\"status\":\"空闲\"}"));

        assertThat(scopedService.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("CN-1");
        assertThat(scopedService.allows(assets.get(1), salesEmployee, settings.path("receiveAsset"), "receiveAsset"))
            .isFalse();
    }

    @Test
    void locationSelectorMatchesLegacyLeafNameAgainstCatalogPath() throws Exception {
        var catalog = mock(PortalReferenceCatalog.class);
        var scopedService = new SelfServiceAssetScopeService(mock(AppStoreRepository.class), catalog);
        when(catalog.isDomesticLocation("19幢5楼")).thenReturn(true);
        var settings = mapper.readTree("""
            {"receiveAsset":{"enabled":true,"scopeRules":[
              {"enabled":true,"audienceType":"all","assetSelectorType":"locations","assetValues":["杭州公司 / 19幢5楼"]}
            ]}}
            """);
        var assets = List.of(
            mapper.readTree("{\"id\":\"A-1\",\"location\":\"19幢5楼\",\"status\":\"空闲\"}"));

        assertThat(scopedService.filterAvailable(assets, salesEmployee, settings, "receiveAsset"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }
}
