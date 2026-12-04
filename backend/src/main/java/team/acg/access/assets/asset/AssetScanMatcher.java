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
    private static final Pattern ASSET_PATH = Pattern.compile(
        "(?:^|/)(?:assets?|assets?[-_]?(?:detail|info)|labels?|scan|qr)(?:/|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ASSET_INFO_PATH = Pattern.compile(
        "(?:^|/)assets?[-_]?info(?:/|$)", Pattern.CASE_INSENSITIVE);
    private static final List<String> CODE_KEYS = List.of("assetcode", "legacyassetcode", "资产编码", "资产编号", "code");
    private static final List<String> ID_KEYS = List.of("legacyassetid", "assetid", "id");

    private AssetScanMatcher() {}

    public static boolean matches(JsonNode asset, String scan, ObjectMapper mapper) {
        String code = extract(scan, mapper);
        if (code.isBlank() || asset == null) return false;
        java.util.Set<String> candidates = new java.util.HashSet<>();
        candidates.add(code.toLowerCase(Locale.ROOT));
        if (numericSourceIdPayload(scan)) {
            String legacyAlias = legacyId(code);
            if (!legacyAlias.isBlank()) candidates.add(legacyAlias.toLowerCase(Locale.ROOT));
        }
        for (JsonNode source : List.of(asset, asset.path("assetSnapshot"))) {
            for (String key : List.of("id", "assetId", "assetCode", "legacyAssetCode", "sn", "assetTag")) {
                if (candidates.contains(scalar(source.path(key)).toLowerCase(Locale.ROOT))) return true;
            }
            JsonNode legacy = source.path("legacySourcePayload");
            if (candidates.contains(scalar(legacy.path("assetCode")).toLowerCase(Locale.ROOT))
                || candidates.contains(legacyId(scalar(source.path("legacyAssetId"))).toLowerCase(Locale.ROOT))
                || candidates.contains(legacyId(scalar(legacy.path("assetId"))).toLowerCase(Locale.ROOT))) return true;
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
                String path = uri.getPath() == null ? "" : uri.getPath();
                String hash = uri.getRawFragment();
                String shortId = assetInfoShortId(path, uri.getRawQuery(), hash);
                if (!shortId.isBlank()) return shortId;
                boolean assetLikePath = ASSET_PATH.matcher(path).find();
                String code = identifier(query(uri.getRawQuery(), assetLikePath));
                if (!code.isBlank()) return code;
                if (hash != null) {
                    code = identifier(query(hash.contains("?") ? hash.substring(hash.indexOf('?') + 1) : hash, assetLikePath));
                    if (!code.isBlank()) return code;
                    if (hash.startsWith("/")) {
                        code = numericPathIdentifier(hash.split("\\?", 2)[0]);
                        if (!code.isBlank()) return code;
                    }
                }
                code = numericPathIdentifier(path);
                if (!code.isBlank()) return code;
            }
        } catch (IllegalArgumentException ignored) {
            // Unknown formats must not silently resolve to another asset.
        }
        return value;
    }

    private static String assetInfoShortId(String path, String rawQuery, String rawHash) {
        String hashPath = rawHash != null && rawHash.startsWith("/") ? rawHash.split("\\?", 2)[0] : "";
        if (!ASSET_INFO_PATH.matcher(path).find() && !ASSET_INFO_PATH.matcher(hashPath).find()) return "";
        String hashQuery = rawHash != null && rawHash.contains("?") ? rawHash.substring(rawHash.indexOf('?') + 1) : "";
        for (String candidate : List.of(rawQuery == null ? "" : rawQuery, hashQuery)) {
            String value = query(candidate, true).getOrDefault("a", "");
            if (!value.isBlank()) {
                String legacy = legacyId(value);
                return legacy.isBlank() ? value : legacy;
            }
        }
        return "";
    }

    private static Map<String, String> query(String rawQuery, boolean assetLikePath) {
        Map<String, String> values = new LinkedHashMap<>();
        if (rawQuery == null) return values;
        for (String pair : rawQuery.split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            if (!assetLikePath && ("id".equals(key) || "code".equals(key))) continue;
            values.put(key, parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8).trim() : "");
        }
        return values;
    }

    private static String numericPathIdentifier(String path) {
        if (path == null || path.isBlank() || !ASSET_PATH.matcher(path).find()) return "";
        String[] segments = path.split("/");
        for (int index = segments.length - 1; index >= 0; index--) {
            String segment = segments[index].trim();
            if (segment.matches("[0-9]{1,19}")) return segment;
        }
        return "";
    }

    private static boolean numericSourceIdPayload(String value) {
        String text = value == null ? "" : value.trim();
        if (text.matches("[0-9]{1,19}")) return true;
        try {
            URI uri = URI.create(text);
            String scheme = uri.getScheme();
            String path = uri.getPath() == null ? "" : uri.getPath();
            String hash = uri.getRawFragment();
            String hashPath = hash != null && hash.startsWith("/") ? hash.split("\\?", 2)[0] : "";
            if (!(scheme == null || "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || (!ASSET_PATH.matcher(path).find() && !ASSET_PATH.matcher(hashPath).find())) return false;
            if (hasCodeField(uri.getRawQuery())) return false;
            if (hash != null && hasCodeField(hash.contains("?") ? hash.substring(hash.indexOf('?') + 1) : "")) return false;
            return !numericPathIdentifier(path).isBlank()
                || (!hashPath.isBlank() && !numericPathIdentifier(hashPath).isBlank());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static boolean hasCodeField(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) return false;
        for (String pair : rawQuery.split("&")) {
            String key = URLDecoder.decode(pair.split("=", 2)[0], StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            if (List.of("assetcode", "legacyassetcode", "资产编码", "资产编号").contains(key)) return true;
        }
        return false;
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
