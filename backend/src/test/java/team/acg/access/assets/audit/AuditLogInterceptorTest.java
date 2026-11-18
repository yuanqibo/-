package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuditLogInterceptorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final RequestIdentityService identityService = mock(RequestIdentityService.class);
    private final AuditLogInterceptor interceptor = new AuditLogInterceptor(identityService, repository, mapper);
    private final RequestIdentityService.Identity identity = new RequestIdentityService.Identity(
        "马宇丹", "mayudan", "sub-1", "dir-1", "tenant-1", "研发部", "示例公司",
        Set.of(), "super_admin", Set.of(), "mayudan@example.com");

    @Test
    void recordsAssetNameCodeAndSuccessInSummary() {
        MockHttpServletRequest request = assetEditRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), null);

        AuditLogRepository.Entry entry = recordedEntry();
        assertThat(entry.action()).isEqualTo("编辑资产");
        assertThat(entry.targetType()).isEqualTo("资产");
        assertThat(entry.targetId()).isEqualTo("ThinkPad E14（AST-001）");
        assertThat(entry.summary()).isEqualTo("马宇丹 编辑资产 ThinkPad E14（AST-001）成功");
        assertThat(entry.success()).isTrue();
        assertThat(entry.detail()).contains("\"command\":\"edit\"").contains("\"assetIds\":[\"AST-001\"]");
    }

    @Test
    void recordsAssetNameCodeAndFailureReasonInSummary() {
        MockHttpServletRequest request = assetEditRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(400);
        String reason = "Workflow fields must be changed through a dedicated asset command: [owner]";

        interceptor.preHandle(request, response, new Object());
        AuditLogContext.attachFailure(request, reason);
        interceptor.afterCompletion(request, response, new Object(), new IllegalArgumentException(reason));

        AuditLogRepository.Entry entry = recordedEntry();
        assertThat(entry.action()).isEqualTo("编辑资产");
        assertThat(entry.targetId()).isEqualTo("ThinkPad E14（AST-001）");
        assertThat(entry.summary()).isEqualTo("马宇丹 编辑资产 ThinkPad E14（AST-001）失败：" + reason);
        assertThat(entry.success()).isFalse();
        assertThat(entry.statusCode()).isEqualTo(400);
    }

    private MockHttpServletRequest assetEditRequest() {
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "AST-001")
            .put("name", "ThinkPad E14")
            .put("assetCode", "AST-001");
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/assets/commands/edit");
        when(identityService.current(any())).thenReturn(Optional.of(identity));
        AuditLogContext.attachAssets(request, "edit", List.of(asset), List.of("AST-001"),
            List.of("name", "category", "location"));
        return request;
    }

    private AuditLogRepository.Entry recordedEntry() {
        ArgumentCaptor<AuditLogRepository.Entry> captor =
            ArgumentCaptor.forClass(AuditLogRepository.Entry.class);
        verify(repository, timeout(1000)).record(captor.capture());
        return captor.getValue();
    }
}
