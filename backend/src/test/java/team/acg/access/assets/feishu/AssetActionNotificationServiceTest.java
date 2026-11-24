package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.ecp.EcpRequestOperatorService;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AssetActionNotificationServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Mock ObjectProvider<FeishuActionNotifier> notifierProvider;
    @Mock FeishuActionNotifier notifier;
    @Mock AssetOperationRepository operations;
    @Mock ObjectProvider<EcpDirectoryUserService> directoryProvider;
    @Mock ObjectProvider<EcpRequestOperatorService> operatorProvider;
    @Mock EcpDirectoryUserService directory;
    @Mock EcpRequestOperatorService operatorService;

    private AssetActionNotificationService service;
    private RequestIdentityService.Identity admin;

    @BeforeEach
    void setUp() {
        when(notifierProvider.getIfAvailable()).thenReturn(notifier);
        when(notifier.enabled()).thenReturn(true);
        when(directoryProvider.getIfAvailable()).thenReturn(directory);
        when(operatorProvider.getIfAvailable()).thenReturn(operatorService);
        FeishuActionProperties properties = new FeishuActionProperties();
        properties.setRequestsPath("/requests");
        service = new AssetActionNotificationService(notifierProvider, properties, operations,
            directoryProvider, operatorProvider);
        admin = new RequestIdentityService.Identity("资产管理员", "admin", "admin-subject", "admin-directory",
            "tenant", "IT", "ACG", Set.of(), "admin", Set.of(), "admin@example.com");
    }

    @Test
    void notifiesBorrowerForBorrow() {
        when(directory.requireBySubject("borrower-subject")).thenReturn(party("borrower-subject", "张三",
            "zhang@example.com"));
        when(operations.findLatest("asset-1", "BORROW", Set.of("待签字", "待归还")))
            .thenReturn(operation("JY20261118001"));
        ObjectNode fields = mapper.createObjectNode()
            .put("operator", "资产管理员")
            .put("borrower", "张三")
            .put("borrowerSubject", "borrower-subject");
        ObjectNode asset = mapper.createObjectNode().put("id", "asset-1").put("assetCode", "ACG-001");

        service.notifyCommand("borrow", fields, List.of("asset-1"), List.of(asset), admin);

        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier).sendAsync(captor.capture());
        FeishuActionNotifier.Notification notification = captor.getValue();
        assertThat(notification.title()).isEqualTo("借用提醒");
        assertThat(notification.emails()).containsExactly("zhang@example.com");
        assertThat(notification.content()).contains("资产借用").contains("JY20261118001");
        assertThat(notification.actionPath()).isEqualTo("/assets/borrow-return");
    }

    @Test
    void notifiesReturnerForReturnCompletion() {
        when(directory.requireBySubject("returner-subject")).thenReturn(party("returner-subject", "李四",
            "li@example.com"));
        when(operations.findLatest("asset-1", "RETURN", Set.of("已完成")))
            .thenReturn(operation("TK20261118001").put("partySubject", "returner-subject")
                .put("party", "李四").put("email", "li@example.com"));
        ObjectNode fields = mapper.createObjectNode().put("operator", "资产管理员").put("selfServiceRequest", true);

        service.notifyCommand("return", fields, List.of("asset-1"),
            List.of(mapper.createObjectNode().put("id", "asset-1").put("assetCode", "ACG-001")), admin);

        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier).sendAsync(captor.capture());
        assertThat(captor.getValue().title()).isEqualTo("退库提醒");
        assertThat(captor.getValue().emails()).containsExactly("li@example.com");
        assertThat(captor.getValue().content()).contains("资产退库").contains("请知悉")
            .contains("TK20261118001");
    }

    @Test
    void prefersHandoverReceiverSubjectOverAStaleEmail() {
        when(directory.requireBySubject("receiver-sub")).thenReturn(party("receiver-sub", "王五",
            "wang@example.com"));
        when(operations.findLatest("asset-1", "HANDOVER", Set.of("待签字", "已完成")))
            .thenReturn(operation("JJ20261118001"));
        ObjectNode fields = mapper.createObjectNode()
            .put("operator", "资产管理员")
            .put("receiver", "王五")
            .put("receiverSubject", "receiver-sub")
            .put("email", "old-owner@example.com");

        service.notifyCommand("handover", fields, List.of("asset-1"),
            List.of(mapper.createObjectNode().put("id", "asset-1").put("assetCode", "ACG-001")), admin);

        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier).sendAsync(captor.capture());
        assertThat(captor.getValue().title()).isEqualTo("交接提醒");
        assertThat(captor.getValue().emails()).containsExactly("wang@example.com");
    }

    @Test
    void notifiesHandoverAdministratorAfterSignatureUsingLegacySignedStatus() {
        // Older clients completed a handover through receipt-sign, which stores
        // the record as 已签字 rather than 已完成.
        when(operations.findLatest("asset-1", "HANDOVER", Set.of("已完成", "已签字")))
            .thenReturn(operation("JJ20261118002").put("partySubject", "receiver-sub")
                .put("party", "王五").put("email", "old-owner@example.com"));

        service.notifyCommand("handover-sign", mapper.createObjectNode(), List.of("asset-1"),
            List.of(mapper.createObjectNode().put("id", "asset-1").put("assetCode", "ACG-001")), admin);

        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier).sendAsync(captor.capture());
        assertThat(captor.getValue().title()).isEqualTo("交接完成提醒");
        assertThat(captor.getValue().emails()).containsExactly("admin@example.com");
        assertThat(captor.getValue().content()).contains("交接签字").contains("JJ20261118002")
            .contains("请知悉");
    }

    @Test
    void skipsReceiveAndDisposal() {
        service.notifyCommand("receive", mapper.createObjectNode(), List.of("asset-1"),
            List.of(mapper.createObjectNode().put("id", "asset-1")), admin);
        service.notifyCommand("disposal-start", mapper.createObjectNode(), List.of("asset-1"),
            List.of(mapper.createObjectNode().put("id", "asset-1")), admin);

        verify(notifier, never()).sendAsync(any());
    }

    @Test
    void skipsOaOnlyRequestTypesAndNotifiesBorrowRequest() {
        ObjectNode receive = mapper.createObjectNode()
            .put("id", "REQ-RECEIVE").put("type", "资产领用").put("approvalProvider", "OA");
        service.notifyRequestCreated(receive, admin);
        verify(notifier, never()).sendAsync(any());

        when(operatorService.list()).thenReturn(List.of(
            new EcpRequestOperatorService.RequestOperator("admin-subject", "资产管理员", "ACG", "IT")));
        when(directory.requireBySubject("admin-subject")).thenReturn(party("admin-subject", "资产管理员",
            "admin@example.com"));
        ObjectNode borrow = mapper.createObjectNode()
            .put("id", "REQ-BORROW").put("type", "资产借用").put("applicant", "张三")
            .put("approvalProvider", "LOCAL");

        service.notifyRequestCreated(borrow, admin);

        ArgumentCaptor<FeishuActionNotifier.Notification> captor =
            ArgumentCaptor.forClass(FeishuActionNotifier.Notification.class);
        verify(notifier).sendAsync(captor.capture());
        assertThat(captor.getValue().title()).isEqualTo("借用申请提醒");
        assertThat(captor.getValue().content()).contains("张三").contains("REQ-BORROW");
    }

    private static ObjectNode operation(String id) {
        return new ObjectMapper().createObjectNode().put("id", id);
    }

    private static EcpDirectoryUserService.DirectoryParty party(String subject, String name, String email) {
        return new EcpDirectoryUserService.DirectoryParty(subject, name, "", "", "", "", "", email);
    }
}
