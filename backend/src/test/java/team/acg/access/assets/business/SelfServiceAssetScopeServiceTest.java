package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.store.AppStoreRepository;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SelfServiceAssetScopeServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final SelfServiceAssetScopeService service = new SelfServiceAssetScopeService(mock(AppStoreRepository.class));
    private final RequestIdentityService.Identity salesEmployee = new RequestIdentityService.Identity(
        "李雷", "lilei", "user-1", "user-1", "tenant-1", "销售部", "示例公司",
        Set.of("dept-sales"), "employee", Set.of("asset:item:view", "asset:request:create"));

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
}
