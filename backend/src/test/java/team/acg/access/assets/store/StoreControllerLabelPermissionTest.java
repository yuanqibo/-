package team.acg.access.assets.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.idanchuang.ecp.sdk.spring.annotation.RequireAnyPermission;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.auth.RequestIdentityService;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StoreControllerLabelPermissionTest {
    private static final String CUSTOM_KEY = "assetLabelCustomTemplatesV1";
    private static final String PRINT_KEY = "assetLabelPrintSettingsV2";
    private final ObjectMapper mapper = new ObjectMapper();
    private final AppStoreRepository repository = mock(AppStoreRepository.class);
    private final PortalDocumentValidator validator = mock(PortalDocumentValidator.class);
    private final RequestIdentityService identity = mock(RequestIdentityService.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final StoreController controller = new StoreController(repository, mapper, validator, identity, 1_000_000);

    @Test
    void exposesAssetViewPermissionForBusinessReferenceCatalogs() throws Exception {
        RequireAnyPermission annotation = StoreController.class
            .getMethod("list", HttpServletRequest.class)
            .getAnnotation(RequireAnyPermission.class);

        assertThat(annotation).isNotNull();
        assertThat(Arrays.stream(annotation.value()).map(spec -> spec.value()).toList())
            .contains("asset:item:view");
    }

    @Test
    void assetViewersReceiveCatalogsWithoutAdministrativeSettings() {
        var viewer = new RequestIdentityService.Identity(
            "资产查看人", "viewer", "account-1", "directory-1", "tenant-1", "研发部", "示例公司",
            Set.of("department-1"), "employee", Set.of("asset:item:view"));
        when(identity.current(request)).thenReturn(Optional.of(viewer));
        when(repository.findAll()).thenReturn(Map.of(
            "assetCategoryTree", value(mapper.createArrayNode()),
            "assetLocationTree", value(mapper.createArrayNode()),
            "assetPortalAssetCodeRuleSettingsV1", value(mapper.createObjectNode()),
            PRINT_KEY, value(mapper.createObjectNode())));

        Map<String, Object> response = controller.list(request);

        @SuppressWarnings("unchecked")
        Map<String, JsonNode> values = (Map<String, JsonNode>) response.get("values");
        assertThat(values)
            .containsKeys("assetCategoryTree", "assetLocationTree")
            .doesNotContainKeys("assetPortalAssetCodeRuleSettingsV1", PRINT_KEY);
    }

    @Test
    void selfServiceEditorsReceiveTheConfiguredAssetPool() throws Exception {
        var editor = new RequestIdentityService.Identity(
            "自助配置员", "editor", "account-1", "directory-1", "tenant-1", "研发部", "示例公司",
            Set.of("department-1"), "employee", Set.of("asset:self_service:view", "asset:self_service:update"));
        var settings = mapper.readTree("""
            {"receiveAsset":{"scopeRules":[{"assetValues":["A-1"]}]}}
            """);
        when(identity.current(request)).thenReturn(Optional.of(editor));
        when(repository.findAll()).thenReturn(Map.of("assetPortalSelfServiceSettingsV9", value(settings)));

        Map<String, Object> response = controller.list(request);

        @SuppressWarnings("unchecked")
        Map<String, JsonNode> values = (Map<String, JsonNode>) response.get("values");
        assertThat(values.get("assetPortalSelfServiceSettingsV9").path("receiveAsset").path("scopeRules"))
            .hasSize(1);
    }

    @Test
    void selfServiceViewersDoNotReceiveTheAssetPool() throws Exception {
        var viewer = new RequestIdentityService.Identity(
            "普通员工", "viewer", "account-1", "directory-1", "tenant-1", "研发部", "示例公司",
            Set.of("department-1"), "employee", Set.of("asset:self_service:view"));
        var settings = mapper.readTree("""
            {"receiveAsset":{"scopeRules":[{"assetValues":["A-1"]}]}}
            """);
        when(identity.current(request)).thenReturn(Optional.of(viewer));
        when(repository.findAll()).thenReturn(Map.of("assetPortalSelfServiceSettingsV9", value(settings)));

        Map<String, Object> response = controller.list(request);

        @SuppressWarnings("unchecked")
        Map<String, JsonNode> values = (Map<String, JsonNode>) response.get("values");
        assertThat(values.get("assetPortalSelfServiceSettingsV9").path("receiveAsset").has("scopeRules"))
            .isFalse();
    }

    @Test
    void exposesAllLabelWritePermissionsAtTheEcpAnnotationBoundary() throws Exception {
        RequireAnyPermission annotation = StoreController.class
            .getMethod("save", StoreController.StoreWriteRequest.class, HttpServletRequest.class)
            .getAnnotation(RequireAnyPermission.class);

        assertThat(annotation).isNotNull();
        assertThat(Arrays.stream(annotation.value()).map(spec -> spec.value()).toList()).containsExactlyInAnyOrder(
            "asset:label_template_settings:create",
            "asset:label_template_settings:update",
            "asset:label_template_settings:delete",
            "asset:label_template_settings:save",
            "asset:label_template_settings:reset");
    }

    @Test
    void requiresTheExactPermissionForEveryDeclaredOperation() throws Exception {
        JsonNode empty = mapper.readTree("[]");
        JsonNode created = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"A\"}]");
        JsonNode updated = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"B\"}]");
        when(repository.findForUpdate(CUSTOM_KEY))
            .thenReturn(stored(empty))
            .thenReturn(stored(created))
            .thenReturn(stored(updated));
        when(repository.findForUpdate(PRINT_KEY)).thenReturn(Optional.empty());
        when(repository.saveAll(any())).thenReturn(Instant.EPOCH);

        controller.save(write("create", CUSTOM_KEY, created), request);
        controller.save(write("update", CUSTOM_KEY, updated), request);
        controller.save(write("delete", CUSTOM_KEY, empty), request);
        controller.save(write("save", PRINT_KEY, mapper.readTree("{\"columns\":2}")), request);
        controller.save(write("reset", PRINT_KEY, mapper.readTree("{\"columns\":1}")), request);

        verify(identity).requirePermission(request, "asset:label_template_settings:create");
        verify(identity).requirePermission(request, "asset:label_template_settings:update");
        verify(identity).requirePermission(request, "asset:label_template_settings:delete");
        verify(identity).requirePermission(request, "asset:label_template_settings:save");
        verify(identity).requirePermission(request, "asset:label_template_settings:reset");
    }

    @Test
    void rejectsAnOperationThatDoesNotMatchTheCustomTemplateDifference() throws Exception {
        JsonNode before = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"A\"}]");
        JsonNode added = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"A\"},{\"key\":\"custom_b\",\"name\":\"B\"}]");
        when(repository.findForUpdate(CUSTOM_KEY)).thenReturn(stored(before));

        assertThatThrownBy(() -> controller.save(write("update", CUSTOM_KEY, added), request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match");

        verify(repository, never()).saveAll(any());
    }

    @Test
    void rejectsMultipleTemplateChangesAndDocumentOperationMixing() throws Exception {
        JsonNode before = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"A\"},{\"key\":\"custom_b\",\"name\":\"B\"}]");
        JsonNode changedTwice = mapper.readTree("[{\"key\":\"custom_a\",\"name\":\"A2\"},{\"key\":\"custom_b\",\"name\":\"B2\"}]");
        when(repository.findForUpdate(CUSTOM_KEY)).thenReturn(stored(before));

        assertThatThrownBy(() -> controller.save(write("update", CUSTOM_KEY, changedTwice), request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match");
        assertThatThrownBy(() -> controller.save(write("save", CUSTOM_KEY, before), request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not allowed");
        assertThatThrownBy(() -> controller.save(write("create", PRINT_KEY, mapper.createObjectNode()), request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not allowed");
    }

    @Test
    void rejectsBatchWritesEvenWhenTheyOnlyContainLabelDocuments() {
        var batch = new StoreController.StoreWriteRequest("save", null, null, Map.of(
            PRINT_KEY, mapper.createObjectNode(),
            CUSTOM_KEY, mapper.createArrayNode()));

        assertThatThrownBy(() -> controller.save(batch, request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exactly one key");
    }

    private StoreController.StoreWriteRequest write(String operation, String key, JsonNode value) {
        return new StoreController.StoreWriteRequest(operation, key, value, null);
    }

    private Optional<AppStoreRepository.StoreValue> stored(JsonNode value) {
        return Optional.of(value(value));
    }

    private AppStoreRepository.StoreValue value(JsonNode value) {
        return new AppStoreRepository.StoreValue(value, Instant.EPOCH);
    }
}
