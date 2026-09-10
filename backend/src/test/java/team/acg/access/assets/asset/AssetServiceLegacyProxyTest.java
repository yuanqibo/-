package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import team.acg.access.assets.business.SelfServiceAssetScopeService;
import team.acg.access.assets.store.PortalReferenceCatalog;
import team.acg.access.assets.sync.LegacyAssetOperationGateway;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssetServiceLegacyProxyTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void delegatesSupportedLifecycleCommandsWithoutReplacingTheLocalAssetTable() {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        LegacyAssetOperationGateway gateway = mock(LegacyAssetOperationGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        when(gateway.supports("return")).thenReturn(true);

        ObjectNode before = mapper.createObjectNode().put("id", "legacy-asset-7")
            .put("owner", "李雷").put("ownerSubject", "user-1").put("status", "领用")
            .put("name", "办公电脑").put("category", "电脑").put("location", "总部");
        ObjectNode after = before.deepCopy().put("owner", "未分配").put("ownerSubject", "").put("status", "空闲");
        when(repository.findAll()).thenReturn(List.of(before));
        when(gateway.execute(eq("return"), eq(java.util.Set.of("legacy-asset-7")), any()))
            .thenReturn(List.of(after));

        AssetService service = new AssetService(repository, mapper, mock(PortalReferenceCatalog.class),
            mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class), operations,
            mock(SelfServiceAssetScopeService.class), provider);

        List<JsonNode> result = service.execute("return", List.of("legacy-asset-7"),
            mapper.createObjectNode().put("date", "2026-09-07").put("location", "总部").put("operator", "管理员"));

        assertThat(result).containsExactly(after);
        verify(gateway).execute(eq("return"), eq(java.util.Set.of("legacy-asset-7")), any());
        verify(repository, never()).replaceAll(any(), any(), any());
        verify(operations).create(any());
    }
}
