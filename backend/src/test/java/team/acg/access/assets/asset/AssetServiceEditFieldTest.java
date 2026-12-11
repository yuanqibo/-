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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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

    @Test
    void rejectsMultipleAssetsForSingleEdit() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        assertThatThrownBy(() -> service.execute("edit", List.of("A-1", "A-2"),
            mapper.createObjectNode().put("name", "不应提交")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("批量修改");
    }

    @Test
    void persistsOnlyBatchEditableFields() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑", "显示器"));
        when(references.locationNames()).thenReturn(Set.of("总部"));
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("name", "笔记本").put("category", "电脑")
            .put("location", "总部").put("owner", "张三").put("ownerSubject", "zhangsan")
            .put("status", "领用");
        asset.putArray("lifecycle");
        when(repository.findByIds(any())).thenReturn(List.of(asset));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "A-1", new AssetRepository.AssetRecord(asset, 1L)));
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        List<JsonNode> updated = service.execute("batch-edit", List.of("A-1"),
            mapper.createObjectNode().put("company", "新公司").put("department", "新部门")
                .put("category", "显示器").put("brand", "Dell").put("unit", "台").put("orderNo", "PO-2026-001")
                .put("purchaseDate", "2026-01-01").put("purchaseMethod", "租赁")
                .put("note", "批量更新").put("date", "2026-12-11"));

        assertThat(updated).singleElement().satisfies(item -> {
            assertThat(item.path("company").asText()).isEqualTo("新公司");
            assertThat(item.path("department").asText()).isEqualTo("新部门");
            assertThat(item.path("category").asText()).isEqualTo("显示器");
            assertThat(item.path("type").asText()).isEqualTo("显示器");
            assertThat(item.path("brand").asText()).isEqualTo("Dell");
            assertThat(item.path("unit").asText()).isEqualTo("台");
            assertThat(item.path("orderNo").asText()).isEqualTo("PO-2026-001");
            assertThat(item.path("purchaseDate").asText()).isEqualTo("2026-01-01");
            assertThat(item.path("purchaseMethod").asText()).isEqualTo("租赁");
            assertThat(item.path("note").asText()).isEqualTo("批量更新");
        });
    }

    @Test
    void rejectsNonBatchFieldForBatchEdit() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("name", "笔记本").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("ownerSubject", "")
            .put("status", "空闲");
        asset.putArray("lifecycle");
        when(repository.findByIds(any())).thenReturn(List.of(asset));
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        assertThatThrownBy(() -> service.execute("batch-edit", List.of("A-1"),
            mapper.createObjectNode().put("name", "不应批量修改")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("批量修改不支持字段");
    }
}
