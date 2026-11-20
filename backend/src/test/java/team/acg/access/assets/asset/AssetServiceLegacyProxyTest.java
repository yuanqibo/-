package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import team.acg.access.assets.business.SelfServiceAssetScopeService;
import team.acg.access.assets.store.PortalReferenceCatalog;
import team.acg.access.assets.sync.LegacyAssetOperationGateway;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
        when(repository.findByIds(Set.of("legacy-asset-7"))).thenReturn(List.of(before));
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
        verify(repository, never()).findAll();
        verify(repository, never()).lockForWrite();
        verify(operations).create(any());
    }

    @Test
    void rejectsMissingSelectedAssetsBeforeCallingAms() {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        LegacyAssetOperationGateway gateway = mock(LegacyAssetOperationGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        when(gateway.supports("return")).thenReturn(true);
        when(repository.findByIds(Set.of("legacy-asset-7", "legacy-asset-8")))
            .thenReturn(List.of(mapper.createObjectNode().put("id", "legacy-asset-7")));
        AssetService service = new AssetService(repository, mapper, mock(PortalReferenceCatalog.class),
            mock(AssetCodeGenerator.class), mock(AssetWorkflowPolicy.class), operations,
            mock(SelfServiceAssetScopeService.class), provider);

        assertThatThrownBy(() -> service.execute("return", List.of("legacy-asset-7", "legacy-asset-8"),
                mapper.createObjectNode().put("date", "2026-09-07").put("location", "总部")))
            .hasMessageContaining("not found");
        verify(gateway, never()).execute(any(), any(), any());
        verify(operations, never()).create(any());
    }

    @Test
    void allowsLocalDisposalStartWhenLegacyAmsOwnsTheCatalogButDoesNotExposeDisposalOperations() throws Exception {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        LegacyAssetOperationGateway gateway = mock(LegacyAssetOperationGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        when(gateway.supports(any())).thenReturn(false);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locations()).thenReturn(Set.of("总部"));

        ObjectNode before = mapper.createObjectNode().put("id", "legacy-asset-8")
            .put("name", "待处置电脑").put("category", "电脑").put("location", "总部")
            .put("owner", "周洲").put("ownerSubject", "").put("status", "空闲");
        before.putArray("lifecycle");
        when(repository.findAll()).thenReturn(List.of(before));
        when(repository.findAllRecords()).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));
        when(repository.findByIds(any())).thenReturn(List.of(before));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));

        AssetService service = new AssetService(repository, mapper, references, mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), operations, mock(SelfServiceAssetScopeService.class), provider);
        setBoolean(service, "legacySyncEnabled", true);
        setBoolean(service, "legacySyncReadOnly", true);

        List<JsonNode> started = service.execute("disposal-start", List.of("legacy-asset-8"),
            mapper.createObjectNode().put("date", "2026-09-18")
                .put("disposalId", "CZ202609180001").put("operator", "管理员"));
        assertThat(started).singleElement().extracting(asset -> asset.path("status").asText())
            .isEqualTo("处置中");
        assertThat(started.get(0).path("disposalId").asText()).isEqualTo("CZ202609180001");
        verify(repository).replaceAll(any(), any(), any());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.execute("receive",
                List.of("legacy-asset-8"), mapper.createObjectNode()))
            .hasMessageContaining("Asset catalog is read-only while legacy AMS is the source of truth");
    }

    @Test
    void allowsLocalDisposalCompletionWhenLegacyAmsOwnsTheCatalogButDoesNotExposeDisposalOperations() throws Exception {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        LegacyAssetOperationGateway gateway = mock(LegacyAssetOperationGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        when(gateway.supports(any())).thenReturn(false);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locations()).thenReturn(Set.of("总部"));

        ObjectNode before = mapper.createObjectNode().put("id", "legacy-asset-8")
            .put("name", "待处置电脑").put("category", "电脑").put("location", "总部")
            .put("owner", "未分配").put("ownerSubject", "").put("status", "处置中")
            .put("disposalPreviousStatus", "空闲").put("disposalId", "CZ202609180001");
        before.putArray("lifecycle");
        when(repository.findAll()).thenReturn(List.of(before));
        when(repository.findAllRecords()).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));
        when(repository.findByIds(any())).thenReturn(List.of(before));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));

        AssetService service = new AssetService(repository, mapper, references, mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), operations, mock(SelfServiceAssetScopeService.class), provider);
        setBoolean(service, "legacySyncEnabled", true);
        setBoolean(service, "legacySyncReadOnly", true);

        List<JsonNode> completed = service.execute("disposal-complete", List.of("legacy-asset-8"),
            mapper.createObjectNode().put("date", "2026-09-19")
                .put("disposalId", "CZ202609180001").put("operator", "OA审批"));
        assertThat(completed).singleElement().extracting(asset -> asset.path("status").asText())
            .isEqualTo("已处置");
        verify(repository).replaceAll(any(), any(), any());
    }

    @Test
    void allowsLocalDisposalWhenTheAmsOperationProxyIsNotLoaded() throws Exception {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locations()).thenReturn(Set.of("总部"));

        ObjectNode before = mapper.createObjectNode().put("id", "legacy-asset-8")
            .put("name", "待处置电脑").put("category", "电脑").put("location", "总部")
            .put("owner", "未分配").put("ownerSubject", "").put("status", "空闲");
        before.putArray("lifecycle");
        when(repository.findAll()).thenReturn(List.of(before));
        when(repository.findAllRecords()).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));
        when(repository.findByIds(any())).thenReturn(List.of(before));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "legacy-asset-8", new AssetRepository.AssetRecord(before, 1L)));

        AssetService service = new AssetService(repository, mapper, references, mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), operations, mock(SelfServiceAssetScopeService.class), provider);
        setBoolean(service, "legacySyncEnabled", true);
        setBoolean(service, "legacySyncReadOnly", true);

        List<JsonNode> started = service.execute("disposal-start", List.of("legacy-asset-8"),
            mapper.createObjectNode().put("date", "2026-09-18")
                .put("disposalId", "CZ202609180001").put("operator", "管理员"));
        assertThat(started).singleElement().extracting(asset -> asset.path("status").asText())
            .isEqualTo("处置中");
    }

    @Test
    void cancellationDoesNotValidateOwnerSubjectsOnUnrelatedLegacyAssets() throws Exception {
        AssetRepository repository = mock(AssetRepository.class);
        AssetOperationRepository operations = mock(AssetOperationRepository.class);
        PortalReferenceCatalog references = mock(PortalReferenceCatalog.class);
        LegacyAssetOperationGateway gateway = mock(LegacyAssetOperationGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<LegacyAssetOperationGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        when(gateway.supports(any())).thenReturn(false);
        when(references.categories()).thenReturn(Set.of("电脑"));
        when(references.locations()).thenReturn(Set.of("总部"));

        ObjectNode disposalTarget = mapper.createObjectNode().put("id", "legacy-asset-9")
            .put("name", "待处置电脑").put("category", "电脑").put("location", "总部")
            .put("owner", "历史责任人").put("ownerSubject", "").put("status", "处置中")
            .put("disposalPreviousStatus", "空闲").put("disposalId", "CZ202609180002");
        disposalTarget.putArray("lifecycle");
        ObjectNode unrelatedLegacyAsset = mapper.createObjectNode().put("id", "legacy-asset-10")
            .put("name", "历史领用电脑").put("category", "电脑").put("location", "新加坡")
            .put("owner", "历史用户").put("ownerSubject", "").put("status", "领用");
        unrelatedLegacyAsset.putArray("lifecycle");
        when(repository.findAll()).thenReturn(List.of(disposalTarget, unrelatedLegacyAsset));
        when(repository.findAllRecords()).thenReturn(Map.of(
            "legacy-asset-9", new AssetRepository.AssetRecord(disposalTarget, 1L),
            "legacy-asset-10", new AssetRepository.AssetRecord(unrelatedLegacyAsset, 1L)));
        when(repository.findByIds(any())).thenReturn(List.of(disposalTarget, unrelatedLegacyAsset));
        when(repository.findRecordsByIds(any())).thenReturn(Map.of(
            "legacy-asset-9", new AssetRepository.AssetRecord(disposalTarget, 1L),
            "legacy-asset-10", new AssetRepository.AssetRecord(unrelatedLegacyAsset, 1L)));

        AssetService service = new AssetService(repository, mapper, references, mock(AssetCodeGenerator.class),
            mock(AssetWorkflowPolicy.class), operations, mock(SelfServiceAssetScopeService.class), provider);
        setBoolean(service, "legacySyncEnabled", true);
        setBoolean(service, "legacySyncReadOnly", true);

        List<JsonNode> result = service.execute("disposal-cancel", List.of("legacy-asset-9"),
            mapper.createObjectNode().put("date", "2026-09-18")
                .put("disposalId", "CZ202609180002").put("operator", "管理员"));

        assertThat(result).singleElement().extracting(asset -> asset.path("status").asText())
            .isEqualTo("空闲");
        verify(repository).replaceAll(any(), any(), any());
    }

    private void setBoolean(AssetService service, String fieldName, boolean value) throws Exception {
        Field field = AssetService.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.setBoolean(service, value);
    }
}
