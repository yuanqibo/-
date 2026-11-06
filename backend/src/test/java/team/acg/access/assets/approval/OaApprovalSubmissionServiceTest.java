package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OaApprovalSubmissionServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private ApprovalRequestRepository repository;
    private OaApprovalSubmissionService service;

    @BeforeEach
    void setUp() {
        repository = mock(ApprovalRequestRepository.class);
        service = new OaApprovalSubmissionService(repository);
        when(repository.update(any(), any())).thenAnswer(call -> {
            ApprovalRequestRepository.RequestRecord current = call.getArgument(0);
            ObjectNode document = call.getArgument(1);
            return new ApprovalRequestRepository.RequestRecord(document.deepCopy(), current.version() + 1,
                current.createdAt(), Instant.now());
        });
    }

    @Test
    void writesTheReturnedOaRequestIdToTheLocalRecord() {
        ObjectNode item = item();
        stubRecord(item);

        ApprovalRequestRepository.RequestRecord result = service.markSubmitted(item, started());

        assertThat(result.document().path("approvalNo").asText()).isEqualTo("5235999");
        assertThat(result.document().path("externalApprovalId").asText()).isEqualTo("5235999");
        assertThat(result.document().path("submitStatus").asText()).isEqualTo("SUBMITTED");
        assertThat(result.document().path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(item.path("approvalNo").asText()).isEqualTo("5235999");
    }

    @Test
    void recoversTheRemoteRequestIdWhenTheFirstLocalWriteFails() {
        ObjectNode item = item();
        stubRecord(item);

        ApprovalRequestRepository.RequestRecord result = service.markSubmittedRecovered(
            item, started(), new IllegalStateException("version conflict"));

        assertThat(result.document().path("approvalNo").asText()).isEqualTo("5235999");
        assertThat(result.document().path("submitStatus").asText()).isEqualTo("SUBMITTED");
        assertThat(result.document().path("manualReviewRequired").asBoolean()).isTrue();
        assertThat(result.document().path("approvalSyncError").asText())
            .contains("已自动补偿").contains("version conflict");
        assertThat(item.path("approvalNo").asText()).isEqualTo("5235999");
    }

    private void stubRecord(ObjectNode item) {
        ApprovalRequestRepository.RequestRecord record = new ApprovalRequestRepository.RequestRecord(
            item.deepCopy(), 1L, Instant.now(), Instant.now());
        when(repository.findForUpdate(item.path("id").asText())).thenReturn(Optional.of(record));
    }

    private ObjectNode item() {
        ObjectNode item = mapper.createObjectNode();
        item.put("id", "REQ-1");
        item.put("type", "资产领用");
        item.put("submitStatus", "SUBMITTING");
        return item;
    }

    private OaApprovalService.StartResult started() {
        return new OaApprovalService.StartResult("5235999",
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"), "固定资产领用申请");
    }
}
