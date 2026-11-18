package team.acg.access.assets.audit;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class AuditEventServiceTest {
    private final AuditLogRepository repository = mock(AuditLogRepository.class);
    private final AuditEventService service = new AuditEventService(repository);
    private final RequestIdentityService.Identity identity = new RequestIdentityService.Identity(
        "张三", "zhangsan", "sub-1", "dir-1", "tenant-1", "研发部", "示例公司",
        Set.of(), "super_admin", Set.of(), "zhangsan@example.com");

    @Test
    void recordsOneLoginPerSessionAndAllowsLoginAgainAfterLogout() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/system/audit-logs/events/login");
        request.addHeader("X-Forwarded-For", "10.0.0.8, 10.0.0.1");
        request.addHeader("User-Agent", "JUnit");

        assertThat(service.recordLogin(identity, "Bearer token-1", request)).isTrue();
        assertThat(service.recordLogin(identity, "token-1", request)).isFalse();
        service.recordLogout(identity, "token-1", request);
        assertThat(service.recordLogin(identity, "token-1", request)).isTrue();

        ArgumentCaptor<AuditLogRepository.Entry> captor =
            ArgumentCaptor.forClass(AuditLogRepository.Entry.class);
        verify(repository, times(3)).record(captor.capture());
        AuditLogRepository.Entry login = captor.getAllValues().get(0);
        assertThat(login.module()).isEqualTo("账号");
        assertThat(login.action()).isEqualTo("登录系统");
        assertThat(login.operatorName()).isEqualTo("张三");
        assertThat(login.operatorRole()).isEqualTo("应用管理员");
        assertThat(login.clientIp()).isEqualTo("10.0.0.8");
        assertThat(login.userAgent()).isEqualTo("JUnit");
        assertThat(login.success()).isTrue();
        assertThat(captor.getAllValues().get(1).action()).isEqualTo("退出登录");
    }

    @Test
    void recordsExportActionsWithDetail() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/system/audit-logs/export");
        service.recordAction(identity, request, "系统设置", "导出操作日志", "日志", "",
            "张三 导出了 2 条操作日志", "{\"count\":2}", "GET");

        ArgumentCaptor<AuditLogRepository.Entry> captor =
            ArgumentCaptor.forClass(AuditLogRepository.Entry.class);
        verify(repository).record(captor.capture());
        assertThat(captor.getValue().requestPath()).isEqualTo("/api/system/audit-logs/export");
        assertThat(captor.getValue().detail()).contains("\"count\":2");
    }
}
