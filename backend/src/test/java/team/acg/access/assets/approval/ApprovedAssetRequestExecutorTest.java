package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import team.acg.access.assets.asset.AssetPartyResolver;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.feishu.AssetActionNotificationService;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApprovedAssetRequestExecutorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void reusesTheAuthenticatedApplicantForReceiveWithoutAnotherDirectoryLookup() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).requireApprovalReservationForApprovedRequest(
            List.of("A-1"), "", Set.of("空闲", "领用审批中"));
        verify(assets).releaseApprovalReservation(List.of("A-1"), "");
        verify(assets).execute(eq("receive"), eq(List.of("A-1")), fields.capture(), eq(true));
        verifyNoInteractions(parties);
        assertThat(fields.getValue().path("receiver").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("receiverSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("receiverEmployeeCode").asText()).isEqualTo("E001");
        assertThat(fields.getValue().path("receiverEmail").asText()).isEqualTo("lilei@example.com");
        assertThat(fields.getValue().path("department").asText()).isEqualTo("销售部");
    }

    @Test
    void keepsTheRequestOperatorAsCustodianAndTheApplicantAsLifecycleActorForOaReceives() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("approvalProvider", "OA");
        request.put("operator", "资产管理员甲");
        request.put("operatorSubject", "operator-oa");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.oa());

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("receive"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("operatorSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("approver").asText()).isEqualTo("OA审批");
        assertThat(fields.getValue().path("requestOperator").asText()).isEqualTo("资产管理员甲");
        assertThat(fields.getValue().path("requestOperatorSubject").asText()).isEqualTo("operator-oa");
        assertThat(fields.getValue().path("custodian").asText()).isEqualTo("资产管理员甲");
    }

    @Test
    void usesTheApplicantAsOperatorForSelfServiceReceives() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("operator", "马宇丹");
        request.put("operatorSubject", "operator-1");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");

        executor.execute(request, new ApprovedAssetRequestExecutor.Operator(
            "费翔", "feixiang", "applicant-sub", "applicant-sub"));

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("receive"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("operatorSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("approver").asText()).isEqualTo("费翔");
        assertThat(fields.getValue().path("requestOperator").asText()).isEqualTo("马宇丹");
        assertThat(fields.getValue().path("requestOperatorSubject").asText()).isEqualTo("operator-1");
        assertThat(fields.getValue().path("custodian").asText()).isEqualTo("马宇丹");
    }

    @Test
    void marksImmediateSelfServiceExecutionAsSystemApproved() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("operator", "马宇丹");
        request.put("operatorSubject", "operator-1");
        request.put("autoApproved", true);
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");

        executor.execute(request, new ApprovedAssetRequestExecutor.Operator(
            "李雷", "lilei", "user-1", "account-1"));

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("receive"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("approver").asText()).isEqualTo("系统自动审批");
        assertThat(fields.getValue().path("approverSubject").asText()).isEmpty();
        assertThat(fields.getValue().path("requestOperator").asText()).isEqualTo("马宇丹");
    }

    @Test
    void handoverUsesTheApplicantAsOperatorWithoutOverwritingTheAssetCustodian() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产交接", "A-1");
        request.put("operator", "陈波");
        request.put("operatorSubject", "operator-2");
        request.put("receiverSubject", "user-2");
        request.put("receiverName", "韩梅梅");
        request.put("handoverLocation", "二楼");
        request.put("handoverDate", "2026-07-21");
        request.put("handoverType", "员工交接");

        executor.execute(request, new ApprovedAssetRequestExecutor.Operator(
            "郁嘉诚", "yujiacheng", "applicant-sub", "applicant-sub"));

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("handover"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("operatorSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("approver").asText()).isEqualTo("郁嘉诚");
        assertThat(fields.getValue().path("requestOperator").asText()).isEqualTo("陈波");
        assertThat(fields.getValue().path("requestOperatorSubject").asText()).isEqualTo("operator-2");
        assertThat(fields.getValue().has("custodian")).isFalse();
    }

    @Test
    void returnUsesTheApplicantAsOperatorWithoutChangingTheAssetCustodian() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产退还", "A-1");
        request.put("operator", "袁其博");
        request.put("operatorSubject", "operator-3");
        request.put("returnLocation", "一楼");
        request.put("returnDate", "2026-07-21");

        executor.execute(request, new ApprovedAssetRequestExecutor.Operator(
            "宋晓青", "songxiaoqing", "applicant-sub", "applicant-sub"));

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("return"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("operatorSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("approver").asText()).isEqualTo("宋晓青");
        assertThat(fields.getValue().path("requestOperator").asText()).isEqualTo("袁其博");
        assertThat(fields.getValue().path("requestOperatorSubject").asText()).isEqualTo("operator-3");
        assertThat(fields.getValue().has("custodian")).isFalse();
    }

    @Test
    void executesBorrowWithTheConfiguredDatesAndAuthenticatedApplicant() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产借用", "A-1");
        request.put("borrowLocation", "二楼");
        request.put("borrowDate", "2026-07-22");
        request.put("expectedReturnDate", "2026-08-22");

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).requireApprovalReservationForApprovedRequest(
            List.of("A-1"), "", Set.of("空闲", "借用审批中"));
        verify(assets).releaseApprovalReservation(List.of("A-1"), "");
        verify(assets).execute(eq("borrow"), eq(List.of("A-1")), fields.capture(), eq(true));
        verifyNoInteractions(parties);
        assertThat(fields.getValue().path("borrower").asText()).isEqualTo("李雷");
        assertThat(fields.getValue().path("borrowerSubject").asText()).isEqualTo("user-1");
        assertThat(fields.getValue().path("borrowerEmployeeCode").asText()).isEqualTo("E001");
        assertThat(fields.getValue().path("borrowerEmail").asText()).isEqualTo("lilei@example.com");
        assertThat(fields.getValue().path("expectedReturnDate").asText()).isEqualTo("2026-08-22");
    }

    @Test
    void stillValidatesAnEmployeeHandoverTargetAgainstTheDirectory() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产交接", "A-1");
        request.put("receiverSubject", "user-2");
        request.put("receiverName", "韩梅梅");
        request.put("handoverLocation", "二楼");
        request.put("handoverDate", "2026-07-21");
        request.put("handoverType", "员工交接");

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets).requireOwnedForApprovedRequest(List.of("A-1"), Set.of("account-1", "user-1"),
            Set.of("领用", "借用", "借用中"));
        verify(parties).normalizeCommand(eq("handover"), any(ObjectNode.class));
        verify(assets).execute(eq("handover"), eq(List.of("A-1")), any(ObjectNode.class), eq(true));
    }

    @Test
    void notifiesTheHandoverReceiverAfterApprovalExecution() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        AssetActionNotificationService notifications = mock(AssetActionNotificationService.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper,
            notifications);
        ObjectNode request = baseRequest("资产交接", "A-1");
        request.put("receiverSubject", "user-2");
        request.put("receiverName", "韩梅梅");
        request.put("handoverLocation", "二楼");
        request.put("handoverDate", "2026-07-21");
        request.put("handoverType", "员工交接");
        ObjectNode executed = mapper.createObjectNode().put("id", "A-1").put("assetCode", "ACG-001");
        when(assets.execute(eq("handover"), eq(List.of("A-1")), any(ObjectNode.class), eq(true)))
            .thenReturn(List.of(executed));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(notifications).notifyCommand(eq("handover"), any(ObjectNode.class), eq(List.of("A-1")),
            eq(List.of(executed)), isNull());
    }

    @Test
    void defersTheHandoverNotificationUntilAfterCommit() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        AssetActionNotificationService notifications = mock(AssetActionNotificationService.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper,
            notifications);
        ObjectNode request = baseRequest("资产交接", "A-1");
        request.put("receiverSubject", "user-2");
        request.put("receiverName", "韩梅梅");
        request.put("handoverLocation", "二楼");
        request.put("handoverDate", "2026-07-21");
        request.put("handoverType", "员工交接");
        ObjectNode executed = mapper.createObjectNode().put("id", "A-1").put("assetCode", "ACG-001");
        when(assets.execute(eq("handover"), eq(List.of("A-1")), any(ObjectNode.class), eq(true)))
            .thenReturn(List.of(executed));

        TransactionSynchronizationManager.initSynchronization();
        try {
            executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

            verifyNoInteractions(notifications);
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            verify(notifications).notifyCommandNow(eq("handover"), any(ObjectNode.class), eq(List.of("A-1")),
                eq(List.of(executed)), isNull());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void acceptsEitherTrustedApplicantIdentifierWhenApprovingAReturn() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产退还", "A-1");
        request.put("applicantSubject", "account-1");
        request.put("returnLocation", "一楼");
        request.put("returnDate", "2026-07-21");

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets).requireOwnedForApprovedRequest(List.of("A-1"), Set.of("account-1", "user-1"), Set.of("领用"));
        verify(assets).execute(eq("return"), eq(List.of("A-1")), any(ObjectNode.class), eq(true));
    }

    @Test
    void restoresAnExecutedReceiveToTheAvailablePool() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("receiveLocation", "一楼");
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", "A-1");
        asset.put("status", "领用");
        asset.put("owner", "李雷");
        asset.put("ownerSubject", "user-1");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.restoreRejectedReceive(request, ApprovedAssetRequestExecutor.Operator.oa());

        ArgumentCaptor<ObjectNode> fields = ArgumentCaptor.forClass(ObjectNode.class);
        verify(assets).execute(eq("return"), eq(List.of("A-1")), fields.capture(), eq(true));
        assertThat(fields.getValue().path("operator").asText()).isEqualTo("OA审批");
        assertThat(fields.getValue().path("location").asText()).isEqualTo("一楼");
        assertThat(fields.getValue().path("note").asText()).contains("审批驳回");
    }

    @Test
    void cancelsAPendingReceiptWhenTheReceiveIsRejected() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", "A-1");
        asset.put("status", "领用待签字");
        asset.put("owner", "李雷");
        asset.put("ownerSubject", "user-1");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.restoreRejectedReceive(request, ApprovedAssetRequestExecutor.Operator.oa());

        verify(assets).execute(eq("receipt-cancel"), eq(List.of("A-1")), any(ObjectNode.class), eq(true));
    }

    @Test
    void archivesAReturnThatWasAlreadyCompletedDirectlyFromTheAssetPage() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产退还", "A-1");
        request.put("returnLocation", "一楼");
        request.put("returnDate", "2026-07-21");
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("status", "空闲").put("owner", "未分配").put("ownerSubject", "");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets, never()).requireOwnedForApprovedRequest(anyList(), any(), any());
        verify(assets, never()).execute(anyString(), anyList(), any(ObjectNode.class), anyBoolean());
    }

    @Test
    void executesOnlyTheAssetsThatHaveNotBeenReturnedYet() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产退还", "A-1");
        request.putArray("assetIds").add("A-2");
        request.put("returnLocation", "一楼");
        request.put("returnDate", "2026-07-21");
        ObjectNode returned = mapper.createObjectNode()
            .put("id", "A-1").put("status", "空闲").put("owner", "未分配").put("ownerSubject", "");
        ObjectNode stillOwned = mapper.createObjectNode()
            .put("id", "A-2").put("status", "领用").put("owner", "李雷").put("ownerSubject", "user-1");
        when(assets.findByIds(List.of("A-1", "A-2"))).thenReturn(List.of(returned, stillOwned));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets).requireOwnedForApprovedRequest(List.of("A-2"), Set.of("account-1", "user-1"),
            Set.of("领用"));
        verify(assets).execute(eq("return"), eq(List.of("A-2")), any(ObjectNode.class), eq(true));
    }

    @Test
    void skipsAReceiveThatTheApplicantAlreadyCompleted() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("status", "领用").put("owner", "李雷").put("ownerSubject", "user-1");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets, never()).requireApprovalReservationForApprovedRequest(anyList(), anyString(), any());
        verify(assets, never()).execute(anyString(), anyList(), any(ObjectNode.class), anyBoolean());
    }

    @Test
    void skipsAReceiveThatIsWaitingForTheApplicantSignature() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("status", "领用待签字").put("owner", "未分配").put("ownerSubject", "");
        asset.set("pendingReceipt", mapper.createObjectNode()
            .put("action", "receive").put("owner", "李雷").put("ownerSubject", "user-1"));
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets, never()).execute(anyString(), anyList(), any(ObjectNode.class), anyBoolean());
    }

    @Test
    void stillExecutesAReceiveWhenAnotherUserOwnsTheAsset() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产领用", "A-1");
        request.put("receiveLocation", "一楼");
        request.put("receiveDate", "2026-07-21");
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("status", "领用").put("owner", "王五").put("ownerSubject", "user-2");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets).requireApprovalReservationForApprovedRequest(List.of("A-1"), "", Set.of("空闲", "领用审批中"));
        verify(assets).execute(eq("receive"), eq(List.of("A-1")), any(ObjectNode.class), eq(true));
    }

    @Test
    void skipsAHandoverWhenTheReceiverAlreadyOwnsTheAsset() {
        AssetService assets = mock(AssetService.class);
        AssetPartyResolver parties = mock(AssetPartyResolver.class);
        ApprovedAssetRequestExecutor executor = new ApprovedAssetRequestExecutor(assets, parties, mapper);
        ObjectNode request = baseRequest("资产交接", "A-1");
        request.put("receiverSubject", "user-2");
        request.put("receiverName", "韩梅梅");
        request.put("handoverLocation", "二楼");
        request.put("handoverDate", "2026-07-21");
        request.put("handoverType", "员工交接");
        ObjectNode asset = mapper.createObjectNode()
            .put("id", "A-1").put("status", "领用").put("owner", "韩梅梅").put("ownerSubject", "user-2");
        when(assets.findByIds(List.of("A-1"))).thenReturn(List.of(asset));

        executor.execute(request, ApprovedAssetRequestExecutor.Operator.ecp());

        verify(assets, never()).requireOwnedForApprovedRequest(anyList(), any(), any());
        verify(assets, never()).execute(anyString(), anyList(), any(ObjectNode.class), anyBoolean());
        verifyNoInteractions(parties);
    }

    private ObjectNode baseRequest(String type, String assetId) {
        ObjectNode request = mapper.createObjectNode();
        request.put("type", type);
        request.put("applicant", "李雷");
        request.put("applicantSubject", "account-1");
        request.put("applicantDirectorySubject", "user-1");
        request.put("applicantEmployeeCode", "E001");
        request.put("applicantEmail", "lilei@example.com");
        request.put("department", "销售部");
        request.put("reason", "测试");
        request.putArray("assetIds").add(assetId);
        return request;
    }
}
