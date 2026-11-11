package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AssetResponseCompactorTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void keepsOnlyTheLegacyAliasesUsedByTheBrowser() {
        ObjectNode legacy = mapper.createObjectNode()
            .put("assetCode", "OLD-1")
            .put("assetId", "LEGACY-1")
            .put("useType", 2)
            .put("employeeName", "历史员工")
            .put("email", "old@example.com")
            .put("largeField", "x".repeat(1_000));
        ObjectNode asset = mapper.createObjectNode().put("id", "A-1");
        asset.set("legacySourcePayload", legacy);

        JsonNode compacted = AssetResponseCompactor.compact(asset);

        assertThat(compacted.path("legacySourcePayload").size()).isEqualTo(3);
        assertThat(compacted.path("legacySourcePayload").has("employeeName")).isFalse();
        assertThat(compacted.path("legacySourcePayload").has("email")).isFalse();
        assertThat(compacted.path("legacyAssetCode").asText()).isEqualTo("OLD-1");
        assertThat(compacted.path("legacyAssetId").asText()).isEqualTo("LEGACY-1");
        assertThat(compacted.path("legacyUseType").asInt()).isEqualTo(2);
        assertThat(compacted.path("legacySourcePayload").path("useType").asInt()).isEqualTo(2);
    }

    @Test
    void leavesAssetsWithoutALegacySnapshotUnchanged() {
        ObjectNode asset = mapper.createObjectNode().put("id", "A-2").put("assetCode", "NEW-1");

        assertThat(AssetResponseCompactor.compact(asset)).isSameAs(asset);
    }
}
