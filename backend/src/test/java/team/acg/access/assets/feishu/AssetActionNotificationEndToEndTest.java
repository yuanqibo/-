package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.ecp.EcpRequestOperatorService;
import team.acg.access.assets.store.AppStoreRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:action-notification-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class AssetActionNotificationEndToEndTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired AppStoreRepository storeRepository;
    @MockitoBean FeishuActionNotifier notifier;
    @MockitoBean EcpDirectoryUserService directoryUsers;
    @MockitoBean EcpRequestOperatorService requestOperators;

    private final List<FeishuActionNotifier.Notification> sent = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM asset_operation_record");
        jdbc.update("DELETE FROM asset_audit_log");
        jdbc.update("DELETE FROM asset_record");
        jdbc.update("DELETE FROM approval_request_record");
        sent.clear();

        when(notifier.enabled()).thenReturn(true);
        doAnswer(invocation -> {
            sent.add(invocation.getArgument(0));
            return null;
        }).when(notifier).sendAsync(any());
        when(directoryUsers.requireBySubject(anyString())).thenAnswer(invocation -> {
            String subject = invocation.getArgument(0);
            return new EcpDirectoryUserService.DirectoryParty(subject, name(subject), "", "", "", "", "",
                email(subject));
        });
        when(directoryUsers.requireByNames(any())).thenReturn(Map.of());
        when(requestOperators.list()).thenReturn(List.of(
            new EcpRequestOperatorService.RequestOperator("admin-sub", "资产管理员", "ACG", "IT")));

        ObjectNode settings = mapper.createObjectNode();
        settings.putObject("signSettings").putObject("assetHandover").put("employeeSign", true);
        ObjectNode location = mapper.createObjectNode().put("id", "loc-hq").put("name", "总部");
        location.set("children", mapper.createArrayNode());
        storeRepository.saveAll(Map.of(
            "assetPortalSelfServiceSettingsV9", settings,
            "assetLocationTree", mapper.createArrayNode().add(location)));
    }

    @Test
    void notifiesBorrowerAndBorrowReturnCompletion() throws Exception {
        asset("A-BORROW", "空闲", "未分配", "", "");

        command("borrow", "A-BORROW", """
            {"borrower":"张三","borrowerSubject":"borrower-sub","location":"总部","date":"2026-11-18","operator":"资产管理员"}
            """);

        FeishuActionNotifier.Notification borrow = last();
        assertThat(borrow.title()).isEqualTo("借用提醒");
        assertThat(borrow.emails()).containsExactly("zhang@example.com");
        assertThat(borrow.content()).contains("资产借用").contains("JY");
        assertThat(borrow.actionPath()).isEqualTo("/assets/borrow-return");

        sent.clear();
        command("borrow-return", "A-BORROW", """
            {"location":"总部","date":"2026-11-18","operator":"资产管理员"}
            """);

        FeishuActionNotifier.Notification returned = last();
        assertThat(returned.title()).isEqualTo("借用归还提醒");
        assertThat(returned.emails()).containsExactly("zhang@example.com");
        assertThat(returned.content()).contains("请知悉").contains("GH");
        assertThat(returned.actionPath()).isEqualTo("/assets/borrow-return");
    }

    @Test
    void notifiesReturnerWhenReturnCompletes() throws Exception {
        asset("A-RETURN", "领用", "李四", "returner-sub", "li@example.com");

        command("return", "A-RETURN", """
            {"location":"总部","date":"2026-11-18","operator":"资产管理员","selfServiceRequest":true}
            """);

        FeishuActionNotifier.Notification notification = last();
        assertThat(notification.title()).isEqualTo("退库提醒");
        assertThat(notification.emails()).containsExactly("li@example.com");
        assertThat(notification.content()).contains("资产退库").contains("请知悉").contains("TK");
        assertThat(notification.actionPath()).isEqualTo("/assets/receive-return");
    }

    @Test
    void skipsReturnNotificationForAdministratorCatalogReturn() throws Exception {
        asset("A-RETURN-ADMIN", "领用", "李四", "returner-sub", "li@example.com");

        command("return", "A-RETURN-ADMIN", """
            {"location":"总部","date":"2026-11-18","operator":"资产管理员"}
            """);

        Thread.sleep(800);
        assertThat(sent).isEmpty();
    }

    @Test
    void notifiesHandoverReceiverThenAdministratorAfterSignature() throws Exception {
        asset("A-HANDOVER", "领用", "李四", "returner-sub", "li@example.com");

        command("handover", "A-HANDOVER", """
            {"receiver":"王五","receiverSubject":"receiver-sub","location":"总部","date":"2026-11-18",
             "operator":"资产管理员","handoverType":"员工交接","email":"wang@example.com"}
            """);

        FeishuActionNotifier.Notification handover = last();
        assertThat(handover.title()).isEqualTo("交接提醒");
        assertThat(handover.emails()).containsExactly("wang@example.com");
        assertThat(handover.content()).contains("资产交接").contains("JJ");
        assertThat(handover.actionPath()).isEqualTo("/assets/handover");
        assertThat(storedAsset("A-HANDOVER").path("email").asText()).isEqualTo("li@example.com");
        assertThat(storedAsset("A-HANDOVER").path("pendingReceipt").path("email").asText())
            .isEqualTo("wang@example.com");
        assertThat(storedOperation("A-HANDOVER").path("email").asText()).isEqualTo("wang@example.com");

        sent.clear();
        command("handover-sign", "A-HANDOVER", """
            {"operator":"王五","operatorSubject":"receiver-sub",
             "signatureImage":"data:image/png;base64,AA=="}
            """);

        FeishuActionNotifier.Notification signed = last();
        assertThat(signed.title()).isEqualTo("交接完成提醒");
        assertThat(signed.emails()).containsExactly("admin@example.com");
        assertThat(signed.content()).contains("交接签字").contains("请知悉");
    }

    @Test
    void notifiesAdministratorWhenHandoverIsRejectedOrCancelled() throws Exception {
        asset("A-REJECT", "领用", "李四", "returner-sub", "li@example.com");
        command("handover", "A-REJECT", """
            {"receiver":"王五","receiverSubject":"receiver-sub","location":"总部","date":"2026-11-18",
             "operator":"资产管理员","handoverType":"员工交接"}
            """);
        sent.clear();
        command("handover-reject", "A-REJECT", """
            {"operator":"王五","operatorSubject":"receiver-sub","reason":"测试退回"}
            """);
        FeishuActionNotifier.Notification rejected = awaitTitle("交接退回提醒");
        assertThat(rejected.emails()).containsExactly("admin@example.com");

        asset("A-CANCEL", "领用", "李四", "returner-sub", "li@example.com");
        command("handover", "A-CANCEL", """
            {"receiver":"王五","receiverSubject":"receiver-sub","location":"总部","date":"2026-11-18",
             "operator":"资产管理员","handoverType":"员工交接"}
            """);
        sent.clear();
        command("handover-cancel", "A-CANCEL", """
            {"operator":"资产管理员"}
            """);
        FeishuActionNotifier.Notification cancelled = awaitTitle("交接取消提醒");
        assertThat(cancelled.emails()).containsExactly("admin@example.com");
    }

    @Test
    void notifiesAdministratorForBorrowReturnRefundAndHandoverRequests() throws Exception {
        assertRequest("资产借用", "borrowLocation", "借用申请提醒");
        assertRequest("资产归还", "returnLocation", "归还申请提醒");
        assertRequest("资产退还", "returnLocation", "退库申请提醒");
        assertRequest("资产交接", "handoverLocation", "交接申请提醒");
    }

    @Test
    void doesNotNotifyForReceiveOrRepair() throws Exception {
        asset("A-RECEIVE", "空闲", "未分配", "", "");
        command("receive", "A-RECEIVE", """
            {"receiver":"王五","receiverSubject":"receiver-sub","location":"总部","date":"2026-11-18","operator":"资产管理员"}
            """);
        Thread.sleep(300);
        assertThat(sent).isEmpty();

        asset("A-REPAIR", "领用", "李四", "returner-sub", "li@example.com");
        command("repair-start", "A-REPAIR", """
            {"operator":"资产管理员","reason":"测试维修"}
            """);
        Thread.sleep(300);
        assertThat(sent).isEmpty();
    }

    private void assertRequest(String type, String locationField, String expectedTitle) throws Exception {
        sent.clear();
        String body = "{\"type\":\"" + type + "\",\"asset\":\"测试资产\",\"reason\":\"测试\","
            + "\"applicant\":\"测试员工\",\"details\":{\"" + locationField + "\":\"总部\"}}";
        mvc.perform(post("/api/business-data/requests")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated());
        FeishuActionNotifier.Notification notification = last();
        assertThat(notification.title()).isEqualTo(expectedTitle);
        assertThat(notification.emails()).containsExactly("admin@example.com");
        assertThat(notification.actionPath()).isEqualTo("/requests");
    }

    private void command(String action, String assetId, String fields) throws Exception {
        mvc.perform(post("/api/assets/commands/" + action)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"assetIds\":[\"" + assetId + "\"],\"fields\":" + fields + "}"))
            .andExpect(status().isOk());
    }

    private FeishuActionNotifier.Notification last() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (sent.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
        assertThat(sent).isNotEmpty();
        return sent.get(sent.size() - 1);
    }

    /** Notifications are dispatched on a background executor and may land out of order. */
    private FeishuActionNotifier.Notification awaitTitle(String title) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            List<FeishuActionNotifier.Notification> snapshot = List.copyOf(sent);
            for (int index = snapshot.size() - 1; index >= 0; index--) {
                if (title.equals(snapshot.get(index).title())) return snapshot.get(index);
            }
            Thread.sleep(20);
        }
        assertThat(sent).extracting(FeishuActionNotifier.Notification::title).contains(title);
        return sent.get(sent.size() - 1);
    }

    private void asset(String id, String status, String owner, String ownerSubject, String email) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("assetCode", id);
        asset.put("name", "测试资产-" + id);
        asset.put("category", "电脑");
        asset.put("type", "电脑");
        asset.put("status", status);
        asset.put("owner", owner);
        asset.put("ownerSubject", ownerSubject);
        asset.put("email", email);
        asset.put("location", "总部");
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, status, asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    private JsonNode storedAsset(String id) throws Exception {
        String document = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, id);
        return mapper.readTree(document);
    }

    private JsonNode storedOperation(String assetId) throws Exception {
        String document = jdbc.queryForObject(
            "SELECT document FROM asset_operation_record WHERE asset_id = ? AND operation_type = 'HANDOVER'",
            String.class, assetId);
        return mapper.readTree(document);
    }

    private static String name(String subject) {
        return switch (subject) {
            case "borrower-sub" -> "张三";
            case "returner-sub" -> "李四";
            case "receiver-sub" -> "王五";
            default -> "资产管理员";
        };
    }

    private static String email(String subject) {
        return switch (subject) {
            case "borrower-sub" -> "zhang@example.com";
            case "returner-sub" -> "li@example.com";
            case "receiver-sub" -> "wang@example.com";
            default -> "admin@example.com";
        };
    }
}
