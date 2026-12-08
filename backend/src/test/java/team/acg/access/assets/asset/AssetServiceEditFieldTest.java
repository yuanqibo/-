package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssetServiceEditFieldTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void persistsFinanceCodeWhenEditingAsset() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locationNames()).thenReturn(Set.of("总部"));
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("name", "笔记本").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("ownerSubject", "")
            .put("status", "空闲");
        asset.putArray("lifecycle");
        when(repository.findByIds(any())).thenReturn(List.of(asset));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "A-1", new AssetRepository.AssetRecord(asset, 1L)));
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        List<JsonNode> updated = service.execute("edit", List.of("A-1"),
            mapper.createObjectNode().put("financeCode", "FIN-001"));

        assertThat(updated).singleElement()
            .satisfies(item -> assertThat(item.path("financeCode").asText()).isEqualTo("FIN-001"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JsonNode>> persisted = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAll(persisted.capture(), any(), any());
        assertThat(persisted.getValue()).singleElement()
            .satisfies(item -> assertThat(item.path("financeCode").asText()).isEqualTo("FIN-001"));
    }

    @Test
    void persistsFinanceCodeWhenCreatingAsset() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locationNames()).thenReturn(Set.of("总部"));
        when(repository.findAll()).thenReturn(new ArrayList<>());
        when(repository.findAllRecords()).thenReturn(new LinkedHashMap<>());
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));
        ObjectNode draft = mapper.createObjectNode()
            .put("id", "NEW-1").put("name", "新资产").put("category", "电脑")
            .put("location", "总部").put("financeCode", "FIN-NEW");

        List<JsonNode> created = service.createMany(List.of(draft));

        assertThat(created).singleElement()
            .satisfies(item -> assertThat(item.path("financeCode").asText()).isEqualTo("FIN-NEW"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JsonNode>> persisted = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAll(persisted.capture(), any(), any());
        assertThat(persisted.getValue()).singleElement()
            .satisfies(item -> assertThat(item.path("financeCode").asText()).isEqualTo("FIN-NEW"));
    }
}
