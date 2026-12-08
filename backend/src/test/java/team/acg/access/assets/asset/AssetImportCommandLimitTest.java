package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssetImportCommandLimitTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void acceptsUpdateImportsAboveTheOrdinaryFiveHundredAssetLimit() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locations()).thenReturn(Set.of("总部"));
        List<JsonNode> assets = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        Map<String, AssetRepository.AssetRecord> records = new LinkedHashMap<>();
        ObjectNode fields = mapper.createObjectNode();
        ObjectNode operations = fields.putObject("operations");
        for (int index = 0; index < 501; index++) {
            String id = "A-" + index;
            ObjectNode asset = mapper.createObjectNode()
                .put("id", id).put("name", "资产" + index).put("category", "电脑")
                .put("location", "总部").put("owner", "未分配").put("ownerSubject", "")
                .put("status", "空闲");
            asset.putArray("lifecycle");
            assets.add(asset);
            ids.add(id);
            records.put(id, new AssetRepository.AssetRecord(asset, 1L));
            operations.putObject(id).put("name", "更新资产" + index).put("date", "2026-07-13");
        }
        when(repository.findAll()).thenReturn(assets);
        when(repository.findAllRecords()).thenReturn(records);
        when(repository.findByIds(any())).thenReturn(assets);
        when(repository.findRecordsByIds(any())).thenReturn(records);
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        List<JsonNode> updated = service.execute("update-import", ids, fields);

        assertThat(updated).hasSize(501);
        assertThat(updated).allMatch(asset -> asset.path("name").asText().startsWith("更新资产"));
    }

    @Test
    void rejectsImportsAboveFiveThousandAssets() {
        AssetService service = new AssetService(mock(AssetRepository.class), mapper,
            mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));

        List<String> ids = java.util.stream.IntStream.range(0, 5_001)
            .mapToObj(index -> "A-" + index).toList();

        assertThatThrownBy(() -> service.execute("update-import", ids, mapper.createObjectNode()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Asset command requires between 1 and 5000 asset ids");
    }

    @Test
    void acceptsImportWhenCatalogIsAtThePreviousFiveThousandAssetCap() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locationNames()).thenReturn(Set.of("总部"));
        List<JsonNode> assets = new ArrayList<>();
        Map<String, AssetRepository.AssetRecord> records = new LinkedHashMap<>();
        for (int index = 0; index < 5_000; index++) {
            String id = "OLD-" + index;
            ObjectNode asset = mapper.createObjectNode()
                .put("id", id).put("name", "资产" + index).put("category", "电脑")
                .put("location", "总部").put("owner", "未分配").put("ownerSubject", "")
                .put("status", "空闲");
            asset.putArray("lifecycle");
            assets.add(asset);
            records.put(id, new AssetRepository.AssetRecord(asset, 1L));
        }
        when(repository.findAll()).thenReturn(assets);
        when(repository.findAllRecords()).thenReturn(records);
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));
        ObjectNode draft = mapper.createObjectNode()
            .put("id", "NEW-1").put("name", "新增资产").put("category", "电脑").put("location", "总部");

        List<JsonNode> created = service.createMany(List.of(draft));

        assertThat(created).singleElement().satisfies(asset -> {
            assertThat(asset.path("id").asText()).isEqualTo("NEW-1");
            assertThat(asset.path("status").asText()).isEqualTo("空闲");
        });
        verify(repository).replaceAll(argThat(rows -> rows.size() == 5_001), any(), any());
    }

    @Test
    void rejectsImportThatWouldExceedTheTenThousandAssetCatalogCap() {
        AssetRepository repository = mock(AssetRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        when(references.categories()).thenReturn(Set.of("电脑"));
        ObjectNode existing = mapper.createObjectNode()
            .put("id", "OLD-0").put("name", "资产").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("ownerSubject", "")
            .put("status", "空闲");
        existing.putArray("lifecycle");
        List<JsonNode> assets = new ArrayList<>();
        for (int index = 0; index < 10_000; index++) assets.add(existing);
        when(repository.findAll()).thenReturn(assets);
        AssetService service = new AssetService(
            repository, mapper, references, mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));
        ObjectNode draft = mapper.createObjectNode()
            .put("id", "NEW-1").put("name", "新增资产").put("category", "电脑").put("location", "总部");

        assertThatThrownBy(() -> service.createMany(List.of(draft)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Asset snapshot exceeds the 10000 record limit");
    }

    @Test
    void rejectsSingleImportAboveFiveThousandRows() {
        AssetService service = new AssetService(mock(AssetRepository.class), mapper,
            mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class),
            mock(AssetOperationRepository.class));
        List<JsonNode> drafts = java.util.stream.IntStream.range(0, 5_001)
            .mapToObj(index -> (JsonNode) mapper.createObjectNode()
                .put("name", "资产" + index).put("category", "电脑").put("location", "总部"))
            .toList();

        assertThatThrownBy(() -> service.createMany(drafts))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Asset import requires between 1 and 5000 rows");
    }

    @Test
    void rejectsInvalidImportDateAsABusinessError() {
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
            .put("id", "NEW-1").put("name", "新增资产").put("category", "电脑")
            .put("location", "总部").put("purchaseDate", "2026/1//6");

        assertThatThrownBy(() -> service.createMany(List.of(draft)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("日期格式不正确");
    }
}
