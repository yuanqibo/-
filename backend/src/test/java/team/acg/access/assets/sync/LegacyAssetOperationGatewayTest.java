package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.asset.AssetPartyResolver;
import team.acg.access.assets.asset.AssetRepository;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LegacyAssetOperationGatewayTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final LegacyAmsClient client = mock(LegacyAmsClient.class);
    private final LegacyAssetSyncWriter writer = mock(LegacyAssetSyncWriter.class);
    private final AssetRepository assets = mock(AssetRepository.class);
    private final AssetPartyResolver parties = mock(AssetPartyResolver.class);
    private final LegacyAssetOperationGateway gateway = new LegacyAssetOperationGateway(
        client, writer, assets, parties, mapper);

    @Test
    void refreshesABatchWithOneSnapshotRequestBeforeAcquiringTheWriteLock() {
        ObjectNode fields = mapper.createObjectNode().put("employeeCode", "E001")
            .put("location", "总部").put("placeId", 2468).put("date", "2026-09-07");
        ObjectNode firstSnapshot = mapper.createObjectNode().put("assetId", 7);
        ObjectNode secondSnapshot = mapper.createObjectNode().put("assetId", 8);
        ObjectNode first = mapper.createObjectNode().put("id", "legacy-asset-7").put("status", "领用");
        ObjectNode second = mapper.createObjectNode().put("id", "legacy-asset-8").put("status", "领用");
        when(client.queryAssetSnapshots(List.of(7L, 8L)))
            .thenReturn(Map.of(8L, secondSnapshot, 7L, firstSnapshot));
        when(assets.find("legacy-asset-7")).thenReturn(first);
        when(assets.find("legacy-asset-8")).thenReturn(second);

        assertThat(gateway.execute("receive", List.of("legacy-asset-7", "legacy-asset-8"), fields))
            .containsExactly(first, second);

        var ordered = inOrder(client, assets, writer);
        ordered.verify(client).useAssets(any(), eq(""));
        ordered.verify(client).queryAssetSnapshots(List.of(7L, 8L));
        ordered.verify(assets).lockForWrite();
        ordered.verify(writer).upsert(eq(firstSnapshot), any());
        ordered.verify(assets).find("legacy-asset-7");
        ordered.verify(writer).upsert(eq(secondSnapshot), any());
        verify(client, never()).queryAssetSnapshot(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void doesNotAcquireTheWriteLockWhenTheAmsSnapshotRequestFails() {
        ObjectNode fields = mapper.createObjectNode().put("employeeCode", "E001")
            .put("location", "总部").put("placeId", 2468).put("date", "2026-09-07");
        when(client.queryAssetSnapshots(List.of(7L, 8L)))
            .thenThrow(new IllegalStateException("AMS unavailable"));

        assertThatThrownBy(() -> gateway.execute("receive", List.of("legacy-asset-7", "legacy-asset-8"), fields))
            .hasMessage("AMS unavailable");

        verify(assets, never()).lockForWrite();
        verifyNoInteractions(writer);
    }

    @Test
    void mapsReceiveToTheAmsUseAssetContractAndRefreshesTheReadModel() {
        ObjectNode fields = mapper.createObjectNode()
            .put("receiver", "李雷").put("receiverSubject", "user-1")
            .put("employeeCode", "E001").put("location", "总部")
            .put("date", "2026-09-07").put("note", "入职领用").put("operatorAccount", "zhouzhou");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 7);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-7").put("status", "领用");
        when(client.queryAssetSnapshot(7)).thenReturn(snapshot);
        when(assets.find("legacy-asset-7")).thenReturn(refreshed);

        assertThat(gateway.execute("receive", List.of("legacy-asset-7"), fields))
            .singleElement().satisfies(asset ->
                assertThat(asset.path("ownerSubject").asText()).isEqualTo("user-1"));

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).useAssets(request.capture(), eq("zhouzhou"));
        assertThat(request.getValue().path("assetIdList").get(0).asLong()).isEqualTo(7);
        assertThat(request.getValue().path("employeeCode").asText()).isEqualTo("E001");
        assertThat(request.getValue().path("placeName").asText()).isEqualTo("总部");
        assertThat(request.getValue().path("useCompanyName").asText()).isEmpty();
        assertThat(request.getValue().path("departmentName").asText()).isEmpty();
        assertThat(request.getValue().path("lastClaimTime").asText()).isEqualTo("2026-09-07");
        verifyNoInteractions(parties);
        verify(writer).upsert(eq(snapshot), any());
        verify(assets).upsertFromSync(any(), any());
    }

    @Test
    void mapsPublicReceiveToAmsUseTypeTwoWithoutAnEmployeeIdentity() {
        ObjectNode fields = mapper.createObjectNode()
            .put("receiver", "公共领用").put("receiverSubject", AssetPartyResolver.PUBLIC_AREA_SUBJECT)
            .put("publicReceive", true).put("company", "示例公司").put("department", "IT与信息安全组")
            .put("location", "总部").put("date", "2026-09-07").put("operatorAccount", "zhouzhou");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 17);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-17").put("status", "领用");
        when(client.queryAssetSnapshot(17)).thenReturn(snapshot);
        when(assets.find("legacy-asset-17")).thenReturn(refreshed);

        gateway.execute("receive", List.of("legacy-asset-17"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).useAssets(request.capture(), eq("zhouzhou"));
        assertThat(request.getValue().path("useType").asInt()).isEqualTo(2);
        assertThat(request.getValue().path("departmentName").asText()).isEqualTo("IT与信息安全组");
        assertThat(request.getValue().path("employeeCode").asText()).isEmpty();
        verifyNoInteractions(parties);
    }

    @Test
    void preservesEmployeeOrganizationForLegacyReceive() {
        ObjectNode fields = mapper.createObjectNode()
            .put("receiver", "李雷").put("receiverSubject", "user-1")
            .put("employeeCode", "E001").put("company", "杭州公司")
            .put("department", "研发部").put("location", "11幢6楼")
            .put("date", "2026-09-07");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 7);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-7").put("status", "领用");
        when(client.queryAssetSnapshot(7)).thenReturn(snapshot);
        when(assets.find("legacy-asset-7")).thenReturn(refreshed);

        gateway.execute("receive", List.of("legacy-asset-7"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).useAssets(request.capture(), eq(""));
        assertThat(request.getValue().path("useCompanyName").asText()).isEqualTo("杭州公司");
        assertThat(request.getValue().path("departmentName").asText()).isEqualTo("研发部");
    }

    @Test
    void mapsBorrowReturnToTheAmsReturnContract() {
        ObjectNode fields = mapper.createObjectNode()
            .put("location", "会议室").put("date", "2026-09-08").put("note", "归还");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 8);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-8").put("status", "空闲")
            .put("location", "会议室");
        refreshed.putObject("legacySourcePayload").put("placeId", 2468);
        when(client.queryAssetSnapshot(8)).thenReturn(snapshot);
        when(assets.find("legacy-asset-8")).thenReturn(refreshed);

        gateway.execute("borrow-return", List.of("legacy-asset-8"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).returnBorrowedAssets(request.capture(), eq(""));
        assertThat(request.getValue().path("assetReturnTimeList").get(0).path("assetId").asLong()).isEqualTo(8);
        assertThat(request.getValue().path("assetReturnTimeList").get(0).path("returnTime").asText())
            .isEqualTo("2026-09-08");
        assertThat(request.getValue().path("placeName").asText()).isEqualTo("会议室");
        assertThat(request.getValue().path("placeId").asLong()).isEqualTo(2468);
    }

    @Test
    void fallsBackToTheSelectedAssetPlaceIdWhenReturningToAParentLocation() {
        ObjectNode fields = mapper.createObjectNode()
            .put("location", "杭州公司").put("date", "2026-09-08");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 8);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-8").put("status", "空闲")
            .put("location", "杭州公司 / 19幢1楼");
        refreshed.putObject("legacySourcePayload").put("placeId", 2468);
        when(client.queryAssetSnapshot(8)).thenReturn(snapshot);
        when(assets.find("legacy-asset-8")).thenReturn(refreshed);

        gateway.execute("return", List.of("legacy-asset-8"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).returnUsedAssets(request.capture(), eq(""));
        assertThat(request.getValue().path("placeName").asText()).isEqualTo("杭州公司");
        assertThat(request.getValue().path("placeId").asLong()).isEqualTo(2468);
    }

    @Test
    void rejectsReturnWhenTheSelectedLocationHasNoAmsPlaceId() {
        ObjectNode fields = mapper.createObjectNode()
            .put("location", "未知位置").put("date", "2026-09-08");
        when(assets.find("legacy-asset-10"))
            .thenReturn(mapper.createObjectNode().put("id", "legacy-asset-10").put("location", "原位置"));

        assertThatThrownBy(() -> gateway.execute("return", List.of("legacy-asset-10"), fields))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("placeId");
        verifyNoInteractions(client, writer);
    }

    @Test
    void mapsReturnCompanyToBothAmsCompanyFields() {
        ObjectNode fields = mapper.createObjectNode()
            .put("location", "会议室").put("date", "2026-09-08")
            .put("company", "示例公司");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 11);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-11")
            .put("location", "会议室").put("company", "默认公司");
        refreshed.putObject("legacySourcePayload").put("placeId", 2468).put("useCompanyId", 7659);
        when(client.queryAssetSnapshot(11)).thenReturn(snapshot);
        when(assets.find("legacy-asset-11")).thenReturn(refreshed);

        gateway.execute("return", List.of("legacy-asset-11"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).returnUsedAssets(request.capture(), eq(""));
        assertThat(request.getValue().path("useCompany").asText()).isEqualTo("7659");
        assertThat(request.getValue().path("useCompanyName").asText()).isEqualTo("默认公司");
        assertThat(request.getValue().path("companyName").asText()).isEqualTo("默认公司");
    }

    @Test
    void rejectsPublicAreaHandoverBecauseAmsRequiresAnEmployee() {
        ObjectNode fields = mapper.createObjectNode()
            .put("location", "公共区").put("date", "2026-09-08").put("handoverType", "公共交接");

        assertThatThrownBy(() -> gateway.execute("handover", List.of("legacy-asset-9"), fields))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("public area");
    }

    @Test
    void usesTheApprovedApplicantsEmailWithoutReadingTheEcpDirectory() {
        ObjectNode fields = mapper.createObjectNode()
            .put("receiver", "李雷").put("receiverSubject", "user-1")
            .put("receiverEmail", "lilei@example.com").put("location", "总部")
            .put("date", "2026-09-07");
        ObjectNode snapshot = mapper.createObjectNode().put("assetId", 7);
        ObjectNode refreshed = mapper.createObjectNode().put("id", "legacy-asset-7").put("status", "领用");
        when(client.queryAssetSnapshot(7)).thenReturn(snapshot);
        when(assets.find("legacy-asset-7")).thenReturn(refreshed);

        gateway.execute("receive", List.of("legacy-asset-7"), fields);

        var request = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).useAssets(request.capture(), eq(""));
        assertThat(request.getValue().path("email").asText()).isEqualTo("lilei@example.com");
        verifyNoInteractions(parties);
    }
}
