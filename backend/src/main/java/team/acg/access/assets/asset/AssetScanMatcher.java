package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.regex.Pattern;

/** Resolves label identifiers without following links or changing asset identity. */
public final class AssetScanMatcher {
    private static final Pattern LABELED_CODE = Pattern.compile(
        "(?:^|\\r?\\n)\\s*(?:资产编码|资产编号)\\s*[:：]\\s*([^\\r\\n]+)");
    private static final List<String> CODE_KEYS = List.of("assetcode", "legacyassetcode", "资产编码", "资产编号", "code");
    private static final List<String> ID_KEYS = List.of("legacyassetid", "assetid", "id");

    private AssetScanMatcher() {}

    public static boolean matches(JsonNode asset, String scan, ObjectMapper mapper) {
        String code = extract(scan, mapper);
        if (code.isBlank() || asset == null) return false;
        for (JsonNode source : List.of(asset, asset.path("assetSnapshot"))) {
            for (String key : List.of("id", "assetId", "assetCode", "legacyAssetCode", "sn", "assetTag")) {
                if (code.equalsIgnoreCase(scalar(source.path(key)))) return true;
            }
            JsonNode legacy = source.path("legacySourcePayload");
            if (code.equalsIgnoreCase(scalar(legacy.path("assetCode")))
                || code.equalsIgnoreCase(legacyId(scalar(source.path("legacyAssetId"))))
                || code.equalsIgnoreCase(legacyId(scalar(legacy.path("assetId"))))) return true;
        }
        return false;
    }

    static String extract(String scan, ObjectMapper mapper) {
        String value = scan == null ? "" : scan.trim();
        if (value.isBlank()) return "";
        var labeled = LABELED_CODE.matcher(value);
        if (labeled.find()) return labeled.group(1).trim();
        try {
            JsonNode payload = mapper.readTree(value);
            if (payload != null && payload.isObject()) {
                Map<String, String> values = new LinkedHashMap<>();
                payload.fields().forEachRemaining(field ->
                    values.put(field.getKey().toLowerCase(Locale.ROOT), scalar(field.getValue())));
                String code = identifier(values);
                if (!code.isBlank()) return code;
            }
        } catch (java.io.IOException ignored) {
            // Plain codes and links are not JSON.
        }
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (scheme == null || "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                String code = identifier(query(uri.getRawQuery()));
                if (!code.isBlank()) return code;
                String hash = uri.getRawFragment();
                if (hash != null) {
                    code = identifier(query(hash.contains("?") ? hash.substring(hash.indexOf('?') + 1) : hash));
                    if (!code.isBlank()) return code;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Unknown formats must not silently resolve to another asset.
        }
        return value;
    }

    private static Map<String, String> query(String rawQuery) {
        Map<String, String> values = new LinkedHashMap<>();
        if (rawQuery == null) return values;
        for (String pair : rawQuery.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            if ("id".equals(key) || "code".equals(key)) continue;
            values.put(key, parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8).trim() : "");
        }
        return values;
    }

    private static String identifier(Map<String, String> values) {
        for (String key : CODE_KEYS) {
            String code = values.getOrDefault(key, "");
            if (!code.isBlank()) return code;
        }
        for (String key : ID_KEYS) {
            String id = values.getOrDefault(key, "");
            if (!id.isBlank()) {
                String legacy = legacyId(id);
                return legacy.isBlank() ? id : legacy;
            }
        }
        return "";
    }

    private static String legacyId(String value) {
        if (!value.matches("[0-9]+") || !value.matches(".*[1-9].*")) return "";
        return "legacy-asset-" + value.replaceFirst("^0+", "");
    }

    private static String scalar(JsonNode value) {
        if (value.isTextual()) return value.asText().trim();
        if (value.isNumber() && value.canConvertToLong()
            && Math.abs(value.asDouble()) <= 9_007_199_254_740_991d && value.asDouble() == value.asLong()) {
            return Long.toString(value.asLong());
        }
        return "";
    }
}
