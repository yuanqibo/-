package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.feishu.FeishuStocktakeNotifier;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:stocktake-notification-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class StocktakeNotificationTest {
    @Autowired StocktakeService stocktakes;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean FeishuStocktakeNotifier notifier;
    @MockitoBean EcpDirectoryUserService directoryUsers;

    private final RequestIdentityService.Identity manager = identity("盘点管理员", "manager-subject");
    private final RequestIdentityService.Identity reviewer = identity("审核管理员", "reviewer-subject");

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM asset_stocktake_record");
        jdbc.update("DELETE FROM asset_operation_record");
        jdbc.update("DELETE FROM asset_audit_log");
        jdbc.update("DELETE FROM asset_record");
        asset("STK-NOTIFY-1", "员工A", "employee-a");
        asset("STK-NOTIFY-2", "员工A", "employee-a");
        asset("STK-NOTIFY-3", "员工B", "employee-b");
        when(notifier.enabled()).thenReturn(true);
        when(directoryUsers.requireBySubject(anyString())).thenAnswer(invocation -> {
            String subject = invocation.getArgument(0);
            return new EcpDirectoryUserService.DirectoryParty(subject, subject, "", "", "", "", "",
                subject + "@example.com");
        });
    }

    @Test
    void notifiesManagerAndReviewerForNormalStocktake() {
        ObjectNode task = stocktakes.create(command("普通盘点", "NORMAL", false), manager);

        FeishuStocktakeNotifier.Notification notification = capture();
        assertThat(notification.stocktakeName()).isEqualTo(task.path("name").asText());
        assertThat(notification.emails()).containsExactly(
            "manager-subject@example.com", "reviewer-subject@example.com");
    }

    @Test
    void addsAssetOwnersForEmployeeStocktakeAndDeduplicatesThem() {
        stocktakes.create(command("员工盘点", "EMPLOYEE", true), manager);

        FeishuStocktakeNotifier.Notification notification = capture();
        assertThat(notification.emails()).containsExactlyInAnyOrder(
            "manager-subject@example.com", "reviewer-subject@example.com",
            "employee-a@example.com", "employee-b@example.com");
    }

    @Test
    void doesNotAddAssetOwnersWhenEmployeeReminderIsOff() {
        stocktakes.create(command("员工盘点不提醒", "EMPLOYEE", false), manager);

        assertThat(capture().emails()).containsExactly(
            "manager-subject@example.com", "reviewer-subject@example.com");
    }

    private FeishuStocktakeNotifier.Notification capture() {
        ArgumentCaptor<FeishuStocktakeNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuStocktakeNotifier.Notification.class);
        verify(notifier).notifyCreatedAsync(captor.capture());
        return captor.getValue();
    }

    private StocktakeService.CreateCommand command(String name, String type, boolean remindEmployee) {
        ObjectNode settings = mapper.createObjectNode();
        settings.put("remindEmployee", remindEmployee);
        return new StocktakeService.CreateCommand(name, type, manager.name(), manager.subject(),
            reviewer.name(), reviewer.subject(), "2026-11-20", "", null,
            mapper.createObjectNode(), settings);
    }

    private void asset(String id, String owner, String ownerSubject) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("assetCode", id);
        asset.put("name", "测试资产-" + id);
        asset.put("category", "笔记本电脑");
        asset.put("brand", "联想");
        asset.put("type", "笔记本电脑");
        asset.put("location", "杭州公司 / 19幢1楼");
        asset.put("status", "使用中");
        asset.put("owner", owner);
        asset.put("ownerSubject", ownerSubject);
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "使用中", asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    private RequestIdentityService.Identity identity(String name, String subject) {
        return new RequestIdentityService.Identity(name, subject, subject, subject, "tenant", "资产部", "示例公司",
            Set.of(), "admin", Set.of("asset:stocktake:create"));
    }
}
