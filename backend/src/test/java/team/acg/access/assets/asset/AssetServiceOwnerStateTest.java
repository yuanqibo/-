package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import team.acg.access.assets.business.SelfServiceAssetScopeService;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssetServiceOwnerStateTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AssetRepository repository = mock(AssetRepository.class);
    private final PortalReferenceCatalog referenceCatalog = mock(PortalReferenceCatalog.class);
    private final AssetOperationRepository operations = mock(AssetOperationRepository.class);
    private final AssetService service = new AssetService(repository, mapper, referenceCatalog,
        mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class), operations,
        mock(SelfServiceAssetScopeService.class));

    @Test
    void localHandoverClearsLegacyOffboardingFlags() throws Exception {
        ObjectNode asset = (ObjectNode) mapper.readTree("""
            {"id":"A-1","name":"笔记本","category":"电脑","status":"领用",
             "owner":"沈宇","ownerSubject":"u-old","legacyOwnerJobStatus":2,"ownerIsOffboarded":true,
             "legacyStatusDisplay":"领用中","legacyAssetStatus":24,"legacyStatusVerified":true,
             "location":"总部","department":"达人服务商部"}
            """);
        when(repository.findAll()).thenReturn(List.of(asset));
        when(repository.findAllRecords()).thenReturn(Map.of());
        when(repository.findByIds(any())).thenReturn(List.of(asset));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of("A-1", new AssetRepository.AssetRecord(asset, 1L)));
        when(referenceCatalog.categories()).thenReturn(Set.of("电脑"));
        when(referenceCatalog.locations()).thenReturn(Set.of("总部"));
        when(referenceCatalog.locationNames()).thenReturn(Set.of("总部"));

        ObjectNode fields = mapper.createObjectNode()
            .put("receiver", "李雷").put("receiverSubject", "u-new")
            .put("location", "总部").put("date", "2026-11-10");
        service.execute("handover", List.of("A-1"), fields);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JsonNode>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAll(captor.capture(), any(), any());
        JsonNode updated = captor.getValue().get(0);
        assertThat(updated.path("owner").asText()).isEqualTo("李雷");
        assertThat(updated.path("ownerSubject").asText()).isEqualTo("u-new");
        assertThat(updated.has("legacyOwnerJobStatus")).isFalse();
        assertThat(updated.has("ownerIsOffboarded")).isFalse();
        assertThat(updated.has("legacyStatusDisplay")).isFalse();
        assertThat(updated.has("legacyAssetStatus")).isFalse();
    }
}
