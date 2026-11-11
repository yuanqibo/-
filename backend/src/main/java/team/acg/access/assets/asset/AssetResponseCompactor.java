package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * Keeps the large AMS source snapshot in the database without sending it to
 * every browser list request. Only the aliases used by scanning and public
 * receive detection remain in API responses.
 */
final class AssetResponseCompactor {
    private static final List<String> LEGACY_LIST_FIELDS = List.of("assetCode", "assetId", "useType");

    private AssetResponseCompactor() {
    }

    static List<JsonNode> compact(List<JsonNode> assets) {
        if (assets == null || assets.isEmpty()) return assets;
        return assets.stream().map(AssetResponseCompactor::compact).toList();
    }

    static JsonNode compact(JsonNode asset) {
        if (asset == null || !asset.isObject()) return asset;
        JsonNode legacy = asset.path("legacySourcePayload");
        if (!legacy.isObject()) return asset;

        ObjectNode compacted = (ObjectNode) asset.deepCopy();
        ObjectNode retained = compacted.putObject("legacySourcePayload");
        boolean anyRetained = false;
        for (String field : LEGACY_LIST_FIELDS) {
            if (!legacy.has(field)) continue;
            retained.set(field, legacy.get(field).deepCopy());
            anyRetained = true;
        }
        if (!anyRetained) compacted.remove("legacySourcePayload");
        promote(compacted, legacy, "legacyAssetCode", "assetCode");
        promote(compacted, legacy, "legacyAssetId", "assetId");
        promote(compacted, legacy, "legacyUseType", "useType");
        return compacted;
    }

    private static void promote(ObjectNode target, JsonNode legacy, String targetField, String legacyField) {
        if (!legacy.has(legacyField)) return;
        if (!target.path(targetField).asText("").isBlank()) return;
        target.set(targetField, legacy.get(legacyField).deepCopy());
    }
}
