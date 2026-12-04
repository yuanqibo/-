package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.store.PortalReferenceCatalog;
import team.acg.access.assets.business.SelfServiceAssetScopeService;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AssetServiceScopeTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetService service = new AssetService(
        repository, mapper, mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class),
        mock(AssetWorkflowPolicy.class), mock(AssetOperationRepository.class));

    @Test
    void employeeOnlySeesOwnedAssets() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"A-1\",\"owner\":\"李雷\",\"ownerSubject\":\"user-1\",\"department\":\"销售部\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"owner\":\"韩梅梅\",\"department\":\"研发部\"}"),
            mapper.readTree("{\"id\":\"A-3\",\"owner\":\"韩梅梅\",\"department\":\"销售部\"}"),
            mapper.readTree("{\"id\":\"A-4\",\"owner\":\"李雷\",\"ownerSubject\":\"\",\"department\":\"销售部\"}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "lilei", "account-1", "user-1", "tenant-1", "销售部", "示例公司", Set.of("dept-sales"), "employee", Set.of("asset:item:view"));

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("A-1");
    }

    @Test
    void managerSeesAllAssets() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"A-1\"}"), mapper.readTree("{\"id\":\"A-2\"}")));

        var identity = new RequestIdentityService.Identity(
            "管理员", "admin", "account-admin", "user-admin", "tenant-1", "信息部", "示例公司", Set.of("dept-it"), "admin",
            Set.of("asset:item:view", "asset:request:review"));

        assertThat(service.listFor(identity)).hasSize(2);
    }

    @Test
    void employeeWithRequestPermissionSeesOwnAndAvailableAssetsButNotOtherAssignedAssets() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"A-1\",\"owner\":\"李雷\",\"ownerSubject\":\"user-1\",\"status\":\"领用\"}"),
            mapper.readTree("{\"id\":\"A-2\",\"owner\":\"未分配\",\"ownerSubject\":\"\",\"status\":\"空闲\"}"),
            mapper.readTree("{\"id\":\"A-3\",\"owner\":\"韩梅梅\",\"ownerSubject\":\"user-2\",\"status\":\"领用\"}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "lilei", "account-1", "user-1", "tenant-1", "销售部", "示例公司", Set.of("dept-sales"), "employee",
            Set.of("asset:item:view", "asset:request:create"));

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("A-1", "A-2");
    }

    @Test
    void employeeSeesLegacyAssetsWhoseSourcePayloadMatchesTheEmployeeCode() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"A-1\",\"owner\":\"李雷\",\"ownerSubject\":\"user-1\",\"status\":\"领用\"}"),
            mapper.readTree("{\"id\":\"OLD-1\",\"owner\":\"李雷\",\"ownerSubject\":\"\",\"status\":\"领用\"," +
                "\"legacySourcePayload\":{\"employeeCode\":\"lilei\",\"email\":\"lilei@example.com\"}}"),
            mapper.readTree("{\"id\":\"OLD-2\",\"owner\":\"李雷\",\"ownerSubject\":\"\",\"status\":\"领用\"," +
                "\"legacySourcePayload\":{\"employeeCode\":\"AG09999\",\"email\":\"other@example.com\"}}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "lilei", "account-1", "user-1", "tenant-1", "销售部", "示例公司", Set.of("dept-sales"), "employee",
            Set.of("asset:item:view"));

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("A-1", "OLD-1");
    }

    @Test
    void employeeSeesLegacyAssetsWhoseSourcePayloadEmailMatchesTheEcpEmail() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"OLD-1\",\"owner\":\"李雷\",\"ownerSubject\":\"\",\"status\":\"领用\"," +
                "\"legacySourcePayload\":{\"employeeCode\":\"AG09999\",\"email\":\"lilei@example.com\"}}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "lilei@example.com", "account-1", "user-1", "tenant-1", "销售部", "示例公司",
            Set.of("dept-sales"), "employee", Set.of("asset:item:view"), "lilei@example.com");

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("OLD-1");
    }

    @Test
    void employeeSeesLegacyAssetsWhoseSourcePayloadEmployeeCodeMatchesTheEcpEmployeeNo() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"OLD-1\",\"owner\":\"李雷\",\"ownerSubject\":\"\",\"status\":\"领用\"," +
                "\"legacySourcePayload\":{\"employeeCode\":\"AG03730\",\"email\":\"other@example.com\"}}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "liyuxiang@example.com", "account-1", "user-1", "tenant-1", "销售部", "示例公司",
            Set.of("dept-sales"), "employee", Set.of("asset:item:view"), "liyuxiang@example.com", "AG03730");

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("OLD-1");
    }

    @Test
    void employeeSeesLegacyAssetEvenWhenOwnerSubjectIsAnAmsAccountId() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"legacy-asset-4563837\",\"owner\":\"李雷\",\"ownerSubject\":\"irl93samd1t747uu\"," +
                "\"status\":\"领用\",\"legacySourcePayload\":{\"employeeCode\":\"AG03730\"," +
                "\"email\":\"liyuxiang@accesscorporate.com.cn\",\"assetId\":4563837}}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "liyuxiang@accesscorporate.com.cn", "account-1", "user-1", "tenant-1", "销售部", "示例公司",
            Set.of("dept-sales"), "employee", Set.of("asset:item:view"), "liyuxiang@accesscorporate.com.cn", "AG03730");

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("legacy-asset-4563837");
    }

    @Test
    void employeeSeesLegacyAssetWhenOwnerSubjectStoresTheEmployeeCodeDirectly() throws Exception {
        when(repository.findActive()).thenReturn(List.of(
            mapper.readTree("{\"id\":\"OLD-CODE\",\"owner\":\"李雷\",\"ownerSubject\":\"ag03730\"," +
                "\"status\":\"领用\",\"legacySourcePayload\":{\"employeeCode\":\"AG03730\"}}")));

        var identity = new RequestIdentityService.Identity(
            "李雷", "liyuxiang@accesscorporate.com.cn", "account-1", "user-1", "tenant-1", "销售部", "示例公司",
            Set.of("dept-sales"), "employee", Set.of("asset:item:view"), "liyuxiang@accesscorporate.com.cn", "AG03730");

        assertThat(service.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("OLD-CODE");
    }

    @Test
    void employeeListUsesTheConfiguredSelfServiceScopeForUnassignedAssets() throws Exception {
        var scope = mock(SelfServiceAssetScopeService.class);
        var scopedService = new AssetService(
            repository, mapper, mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), mock(AssetOperationRepository.class), scope);
        var owned = mapper.readTree("{\"id\":\"A-1\",\"ownerSubject\":\"user-1\",\"status\":\"领用\"}");
        var allowed = mapper.readTree("{\"id\":\"A-2\",\"status\":\"空闲\"}");
        var hidden = mapper.readTree("{\"id\":\"A-3\",\"status\":\"空闲\"}");
        when(repository.findActive()).thenReturn(List.of(owned, allowed, hidden));
        when(scope.filterForList(org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
            .thenReturn(List.of(allowed));
        var identity = new RequestIdentityService.Identity(
            "李雷", "lilei", "account-1", "user-1", "tenant-1", "销售部", "示例公司", Set.of("dept-sales"), "employee",
            Set.of("asset:item:view", "asset:request:create"));

        assertThat(scopedService.listFor(identity)).extracting(item -> item.path("id").asText())
            .containsExactly("A-1", "A-2");
    }

    @Test
    void managerSelfServicePickerUsesTheConfiguredScope() throws Exception {
        var scope = mock(SelfServiceAssetScopeService.class);
        var scopedService = new AssetService(
            repository, mapper, mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), mock(AssetOperationRepository.class), scope);
        var allowed = mapper.readTree("{\"id\":\"A-1\",\"category\":\"移动设备\",\"status\":\"空闲\"}");
        var hidden = mapper.readTree("{\"id\":\"A-2\",\"category\":\"显示器\",\"status\":\"空闲\"}");
        when(repository.findActive()).thenReturn(List.of(allowed, hidden));
        var settings = mapper.readTree("{\"receiveAsset\":{\"enabled\":true,\"categories\":[\"移动设备\"]}}");
        when(scope.loadSettings()).thenReturn(settings);
        when(scope.filterAvailable(org.mockito.ArgumentMatchers.eq(List.of(allowed, hidden)), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.same(settings), org.mockito.ArgumentMatchers.eq("receiveAsset")))
            .thenReturn(List.of(allowed));
        var identity = new RequestIdentityService.Identity(
            "管理员", "admin", "account-admin", "user-admin", "tenant-1", "信息部", "示例公司", Set.of("dept-it"), "admin",
            Set.of("asset:item:view", "asset:request:create"));

        assertThat(scopedService.listAvailableFor(identity, "receive"))
            .extracting(item -> item.path("id").asText()).containsExactly("A-1");
    }

    @Test
    void onlyTheIdleStatusIsAssignable() throws Exception {
        assertThat(service.isAvailable(mapper.readTree("{\"status\":\"空闲\"}"))).isTrue();
        assertThat(service.isAvailable(mapper.readTree("{\"status\":\"闲置\"}"))).isFalse();
        assertThat(service.isAvailable(mapper.readTree("{\"status\":\"领用\"}"))).isFalse();
        assertThat(service.isAvailable(mapper.readTree("{\"status\":\"借用中\"}"))).isFalse();
    }
}
