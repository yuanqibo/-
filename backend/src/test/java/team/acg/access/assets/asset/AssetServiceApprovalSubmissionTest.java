package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import team.acg.access.assets.store.PortalReferenceCatalog;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssetServiceApprovalSubmissionTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetService service = new AssetService(
        repository, mapper, mock(PortalReferenceCatalog.class), mock(AssetCodeGenerator.class),
        mock(AssetWorkflowPolicy.class), mock(AssetOperationRepository.class));

    @Test
    void recordsTheApplicantSubmissionWithoutChangingTheAssetStatus() throws Exception {
        JsonNode asset = mapper.readTree(
            "{\"id\":\"A-1\",\"name\":\"ThinkPad E14\",\"status\":\"领用\",\"owner\":\"汤恋\"}");
        when(repository.findByIds(Set.of("A-1"))).thenReturn(List.of(asset));
        when(repository.findRecordsByIds(Set.of("A-1")))
            .thenReturn(Map.of("A-1", new AssetRepository.AssetRecord(asset, 1L)));

        service.recordApprovalSubmission(List.of("A-1"), "REQ-1", "资产退还", "汤恋", "user-tang");

        ArgumentCaptor<List<JsonNode>> documents = ArgumentCaptor.forClass(List.class);
        verify(repository).replaceAll(documents.capture(), any(), any());
        JsonNode saved = documents.getValue().get(0);
        assertThat(saved.path("status").asText()).isEqualTo("领用");
        JsonNode entry = saved.path("lifecycle").get(0);
        assertThat(entry.get(1).asText()).isEqualTo("提交资产退库申请");
        assertThat(entry.get(2).asText()).contains("ThinkPad E14").contains("REQ-1");
        assertThat(entry.get(3).asText()).isEqualTo("汤恋");
        assertThat(entry.get(4).asText()).isEqualTo("user-tang");
    }

    @Test
    void doesNotDuplicateTheSubmissionWhenTheSameRequestIsRecordedTwice() throws Exception {
        JsonNode asset = mapper.readTree("""
            {"id":"A-1","name":"ThinkPad E14","status":"领用",
             "lifecycle":[["2026-12-07T07:34:00Z","提交资产退库申请","ThinkPad E14 等待审批（REQ-1）","汤恋","user-tang",""]]}
            """);
        when(repository.findByIds(Set.of("A-1"))).thenReturn(List.of(asset));

        service.recordApprovalSubmission(List.of("A-1"), "REQ-1", "资产退还", "汤恋", "user-tang");

        verify(repository, never()).replaceAll(any(), any(), any());
    }

    @Test
    void ignoresRequestTypesThatDoNotUseAnAdvanceSubmission() throws Exception {
        service.recordApprovalSubmission(List.of("A-1"), "REQ-1", "资产领用", "汤恋", "user-tang");

        verify(repository, never()).findByIds(any());
    }
}
