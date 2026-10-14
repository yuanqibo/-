package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AssetScanMatcherTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void matchesTheSamePayloadContractAsTheFrontendForBothAssetsAndStocktakeSnapshots() throws Exception {
        var resource = getClass().getResourceAsStream("/asset-scan-cases.json");
        assertThat(resource).isNotNull();
        try (resource) {
            var contract = mapper.readTree(resource);
            var asset = contract.path("asset");
            var row = mapper.createObjectNode().put("assetId", asset.path("id").asText());
            row.set("assetSnapshot", asset);
            for (var example : contract.path("cases")) {
                String input = example.path("input").asText();
                assertThat(AssetScanMatcher.extract(input, mapper)).as(input).isEqualTo(example.path("code").asText());
                assertThat(AssetScanMatcher.matches(asset, input, mapper)).as(input).isEqualTo(example.path("matches").asBoolean());
                assertThat(AssetScanMatcher.matches(row, input, mapper)).as(input).isEqualTo(example.path("matches").asBoolean());
            }
        }
    }

    @Test
    void doesNotConfuseASourceIdWithAnotherAssetsCode() {
        var asset = mapper.createObjectNode().put("id", "LOCAL-1").put("assetCode", "7");
        assertThat(AssetScanMatcher.matches(asset, "https://legacy.example/scan?assetId=7", mapper)).isFalse();
    }
}
