package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.beans.factory.ObjectProvider;
import team.acg.access.assets.asset.AssetOperationRepository;
import team.acg.access.assets.asset.AssetRepository;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.ecp.EcpRequestOperatorService;
import team.acg.access.assets.store.AppStoreRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AssetActionNotificationCategoryRoutingTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Mock ObjectProvider<FeishuActionNotifier> notifierProvider;
    @Mock FeishuActionNotifier notifier;
    @Mock AssetOperationRepository operations;
    @Mock ObjectProvider<EcpDirectoryUserService> directoryProvider;
    @Mock EcpDirectoryUserService directory;
    @Mock ObjectProvider<EcpRequestOperatorService> operatorProvider;
    @Mock EcpRequestOperatorService operatorService;
    @Mock AppStoreRepository store;
    @Mock AssetRepository assets;

    private AssetActionNotificationService service;
    private RequestIdentityService.Identity admin;

    @BeforeEach
    void setUp() {
        when(notifierProvider.getIfAvailable()).thenReturn(notifier);
        when(notifier.enabled()).thenReturn(true);
        when(directoryProvider.getIfAvailable()).thenReturn(directory);
        when(operatorProvider.getIfAvailable()).thenReturn(operatorService);
        when(operatorService.list()).thenReturn(List.of(
            new EcpRequestOperatorService.RequestOperator("ops-admin", "运营管理员", "ACG", "IT")));
        when(directory.requireBySubject("ops-admin")).thenReturn(party("ops-admin", "运营管理员",
            "ops@example.com"));
        when(store.find(AssetCategoryNotifyResolver.CATEGORY_KEY))
            .thenReturn(Optional.of(value(categoryTree())));

        FeishuActionProperties properties = new FeishuActionProperties();
        properties.setRequestsPath("/requests");
        AssetCategoryNotifyResolver resolver = new AssetCategoryNotifyResolver(store);
        service = new AssetActionNotificationService(notifierProvider, properties, operations,
            directoryProvider, operatorProvider, resolver, assets);
        admin = new RequestIdentityService.Identity("资产管理员", "admin", "admin-subject", "admin-directory",
            "tenant", "IT", "ACG", Set.of(), "admin", Set.of(), "admin@example.com");
    }

    @Test
    void routesHandoverCompletionToEachCategoryRecipient() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", true, "handover-complete"),
            rule("cat-mobile", "移动设备", "移动管理员", "mobile-admin", "mobile@example.com", true,
                "handover-complete")))));

        service.notifyCommand("handover-sign", mapper.createObjectNode().put("operator", "资产管理员"),
            List.of("asset-it", "asset-mobile"),
            List.of(asset("asset-it", "IT设备"), asset("asset-mobile", "移动设备")), admin);

        List<FeishuActionNotifier.Notification> notifications = capturedNotifications(2);
        assertThat(notifications).extracting(FeishuActionNotifier.Notification::emails)
            .containsExactlyInAnyOrder(List.of("it@example.com"), List.of("mobile@example.com"));
        assertThat(notifications).allSatisfy(notification -> {
            assertThat(notification.title()).isEqualTo("交接完成提醒");
            assertThat(notification.detail()).contains("**资产数量**：1");
        });
        assertThat(notifications).anySatisfy(notification -> assertThat(notification.detail()).contains("asset-it"));
        assertThat(notifications).anySatisfy(notification -> assertThat(notification.detail()).contains("asset-mobile"));
    }

    @Test
    void inheritsParentRuleForChildCategory() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", true, "handover-complete")))));

        service.notifyCommand("handover-sign", mapper.createObjectNode().put("operator", "资产管理员"),
            List.of("asset-child"), List.of(asset("asset-child", "笔记本电脑")), admin);

        FeishuActionNotifier.Notification notification = capturedNotifications(1).get(0);
        assertThat(notification.emails()).containsExactly("it@example.com");
        assertThat(notification.detail()).contains("asset-child");
    }

    @Test
    void fallsBackToAdministratorsWhenChildDoesNotInherit() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", false, "handover-complete")))));

        service.notifyCommand("handover-sign", mapper.createObjectNode().put("operator", "资产管理员"),
            List.of("asset-child"), List.of(asset("asset-child", "笔记本电脑")), admin);

        FeishuActionNotifier.Notification notification = capturedNotifications(1).get(0);
        assertThat(notification.emails()).containsExactly("ops@example.com");
        assertThat(notification.detail()).contains("asset-child");
    }

    @Test
    void suppressesAdministratorsWhenConfiguredRuleDoesNotIncludeTheEvent() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", true, "handover-reject")))));

        service.notifyCommand("handover-sign", mapper.createObjectNode().put("operator", "资产管理员"),
            List.of("asset-it"), List.of(asset("asset-it", "IT设备")), admin);

        verify(notifier, never()).sendAsync(any());
    }

    @Test
    void keepsAdministratorNoticeWhenNoCategoryRulesExist() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.empty());

        service.notifyCommand("handover-sign", mapper.createObjectNode().put("operator", "资产管理员"),
            List.of("asset-it"), List.of(asset("asset-it", "IT设备")), admin);

        FeishuActionNotifier.Notification notification = capturedNotifications(1).get(0);
        assertThat(notification.emails()).containsExactly("ops@example.com");
    }

    @Test
    void splitsMixedCategoryRequestNotificationsByRecipient() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", true, "request-handover"),
            rule("cat-mobile", "移动设备", "移动管理员", "mobile-admin", "mobile@example.com", true,
                "request-handover")))));
        when(assets.findByIds(List.of("asset-it", "asset-mobile")))
            .thenReturn(List.of(asset("asset-it", "IT设备"), asset("asset-mobile", "移动设备")));
        ObjectNode request = mapper.createObjectNode()
            .put("id", "REQ-1")
            .put("type", "资产交接")
            .put("applicant", "张三");
        request.putArray("assetIds").add("asset-it").add("asset-mobile");

        service.notifyRequestCreated(request, admin);

        List<FeishuActionNotifier.Notification> notifications = capturedNotifications(2);
        assertThat(notifications).extracting(FeishuActionNotifier.Notification::emails)
            .containsExactlyInAnyOrder(List.of("it@example.com"), List.of("mobile@example.com"));
        assertThat(notifications).allSatisfy(notification -> {
            assertThat(notification.title()).isEqualTo("交接申请提醒");
            assertThat(notification.content()).contains("REQ-1");
            assertThat(notification.detail()).contains("**资产数量**：1");
        });
    }

    @Test
    void sendsCategoryCopyForSelfServiceReturnWithoutReplacingOwnerNotice() {
        when(store.find(AssetCategoryNotifyResolver.CONFIG_KEY)).thenReturn(Optional.of(value(config(
            rule("cat-it", "IT设备", "IT管理员", "it-admin", "it@example.com", true, "return")))));
        when(operations.findLatest("asset-return", "RETURN", Set.of("已完成")))
            .thenReturn(operation("TK-1").put("partySubject", "returner-sub").put("party", "李四")
                .put("email", "li@example.com"));
        when(directory.requireBySubject("returner-sub"))
            .thenReturn(party("returner-sub", "李四", "li@example.com"));

        service.notifyCommand("return", mapper.createObjectNode()
                .put("operator", "资产管理员").put("selfServiceRequest", true),
            List.of("asset-return"), List.of(asset("asset-return", "IT设备")), admin);

        List<FeishuActionNotifier.Notification> notifications = capturedNotifications(2);
        assertThat(notifications).extracting(FeishuActionNotifier.Notification::emails)
            .containsExactlyInAnyOrder(List.of("li@example.com"), List.of("it@example.com"));
        assertThat(notifications).allSatisfy(notification -> {
            assertThat(notification.title()).isEqualTo("退库提醒");
            assertThat(notification.detail()).contains("asset-return");
        });
    }

    private List<FeishuActionNotifier.Notification> capturedNotifications(int count) {
        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier, times(count)).sendAsync(captor.capture());
        return captor.getAllValues();
    }

    private ObjectNode asset(String id, String category) {
        return mapper.createObjectNode().put("id", id).put("assetCode", id).put("category", category);
    }

    private ObjectNode operation(String id) {
        return mapper.createObjectNode().put("id", id);
    }

    private ObjectNode config(ObjectNode... rules) {
        ObjectNode root = mapper.createObjectNode().put("version", 1);
        ArrayNode items = root.putArray("rules");
        for (ObjectNode rule : rules) items.add(rule);
        return root;
    }

    private ObjectNode rule(String categoryId, String categoryName, String person, String subject, String email,
                             boolean inheritChildren, String... notifyTypes) {
        ObjectNode rule = mapper.createObjectNode()
            .put("categoryId", categoryId)
            .put("categoryName", categoryName)
            .put("inheritChildren", inheritChildren);
        ArrayNode types = rule.putArray("notifyTypes");
        for (String type : notifyTypes) types.add(type);
        ObjectNode recipient = rule.putArray("recipients").addObject();
        recipient.put("subject", subject);
        recipient.put("name", person);
        recipient.put("email", email);
        return rule;
    }

    private ArrayNode categoryTree() {
        ArrayNode tree = mapper.createArrayNode();
        ObjectNode it = tree.addObject().put("id", "cat-it").put("name", "IT设备");
        it.putArray("children").addObject().put("id", "cat-laptop").put("name", "笔记本电脑");
        tree.addObject().put("id", "cat-mobile").put("name", "移动设备").putArray("children");
        return tree;
    }

    private AppStoreRepository.StoreValue value(JsonNode node) {
        return new AppStoreRepository.StoreValue(node, Instant.now());
    }

    private static EcpDirectoryUserService.DirectoryParty party(String subject, String name, String email) {
        return new EcpDirectoryUserService.DirectoryParty(subject, name, "", "", "", "", "", email);
    }
}
