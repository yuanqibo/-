package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class LegacyAmsClient {
    private static final String SUCCESS_CODE = "J00000";
    private static final ZoneId API_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter API_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(API_ZONE);

    private final ObjectMapper mapper;
    private final LegacyAssetSyncProperties properties;
    private final HttpClient http;
    private final Object requestIntervalLock = new Object();
    private final Map<String, Token> operatorTokens = new ConcurrentHashMap<>();
    private volatile Token token;
    private Instant nextBusinessRequestAt = Instant.EPOCH;

    LegacyAmsClient(ObjectMapper mapper, LegacyAssetSyncProperties properties) {
        this.mapper = mapper;
        this.properties = properties;
        this.http = HttpClient.newBuilder()
            .connectTimeout(properties.getRequestTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    JsonNode queryAssetChanges(Instant start, Instant end) {
        ObjectNode param = mapper.createObjectNode()
            .put("startTime", API_TIME.format(start))
            .put("endTime", API_TIME.format(end));
        return post("/openApi/asset/queryAssetChange", param).path("assetChangeApiDataList");
    }

    JsonNode queryAssetDetail(long assetId) {
        return post("/openApi/asset/queryAssetDetail", mapper.createObjectNode().put("assetId", assetId));
    }

    /**
     * pageAsset is the documented source for quoteStatus, unlike queryAssetDetail.
     * Use it for changed rows as well as full snapshots so workflow markers do not disappear.
     */
    JsonNode queryAssetSnapshot(long assetId) {
        return queryAssetSnapshots(java.util.List.of(assetId)).get(assetId);
    }

    Map<Long, JsonNode> queryAssetSnapshots(Collection<Long> assetIds) {
        if (assetIds == null || assetIds.isEmpty()) return Map.of();
        var uniqueIds = assetIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        ObjectNode param = mapper.createObjectNode()
            .put("pageNum", 1)
            .put("pageSize", Math.min(Math.max(uniqueIds.size(), 1), 500))
            .put("isDispose", 1);
        var requested = param.putArray("assetIdList");
        uniqueIds.forEach(requested::add);
        JsonNode items = post("/openApi/asset/pageAsset", param).path("list");
        if (!items.isArray()) throw new LegacyAmsException("Legacy AMS pageAsset response has no list");
        Map<Long, JsonNode> snapshots = new LinkedHashMap<>();
        for (JsonNode item : items) {
            long id = item.path("assetId").asLong(0);
            if (id > 0 && uniqueIds.contains(id)) snapshots.putIfAbsent(id, item);
        }
        if (snapshots.size() != uniqueIds.size()) {
            long missing = uniqueIds.stream().filter(id -> !snapshots.containsKey(id)).findFirst().orElse(0L);
            throw new LegacyAmsException("Legacy AMS pageAsset response has no requested asset: " + missing);
        }
        return Map.copyOf(snapshots);
    }

    JsonNode pageAssets(int page, int size, boolean includeDisposed) {
        return pageAssets(page, size, includeDisposed, null);
    }

    /**
     * Pages assets with an optional owner employment-status filter. AMS uses
     * jobStatus=2 for offboarded owners; keeping the filter optional preserves
     * the existing full-snapshot behavior for bootstrap and manual refreshes.
     */
    JsonNode pageAssets(int page, int size, boolean includeDisposed, Integer jobStatus) {
        ObjectNode param = mapper.createObjectNode()
            .put("pageNum", page)
            .put("pageSize", size)
            .put("isDispose", includeDisposed ? 1 : 0);
        if (jobStatus != null) param.put("jobStatus", jobStatus);
        return post("/openApi/asset/pageAsset", param);
    }

    JsonNode pageOffboardedAssets(int page, int size) {
        return pageAssets(page, size, true, 2);
    }

    JsonNode useAssets(ObjectNode param) {
        return post("/openApi/asset/useAsset", param);
    }

    JsonNode useAssets(ObjectNode param, String operatorAccount) {
        return post("/openApi/asset/useAsset", param, operatorAccount);
    }

    JsonNode borrowAssets(ObjectNode param) {
        return post("/openApi/asset/borrowAsset", param);
    }

    JsonNode borrowAssets(ObjectNode param, String operatorAccount) {
        return post("/openApi/asset/borrowAsset", param, operatorAccount);
    }

    JsonNode returnUsedAssets(ObjectNode param) {
        return post("/openApi/asset/useReturnAsset", param);
    }

    JsonNode returnUsedAssets(ObjectNode param, String operatorAccount) {
        return post("/openApi/asset/useReturnAsset", param, operatorAccount);
    }

    JsonNode returnBorrowedAssets(ObjectNode param) {
        return post("/openApi/asset/borrowReturnAsset", param);
    }

    JsonNode returnBorrowedAssets(ObjectNode param, String operatorAccount) {
        return post("/openApi/asset/borrowReturnAsset", param, operatorAccount);
    }

    JsonNode changeAssetUser(ObjectNode param) {
        return post("/openApi/asset/changeUserAsset", param);
    }

    JsonNode changeAssetUser(ObjectNode param, String operatorAccount) {
        return post("/openApi/asset/changeUserAsset", param, operatorAccount);
    }

    private JsonNode post(String path, ObjectNode param) {
        return post(path, param, "");
    }

    private JsonNode post(String path, ObjectNode param, String operatorAccount) {
        String accessToken = accessToken(operatorAccount);
        try {
            return postWithToken(path, param, accessToken);
        } catch (LegacyAmsException error) {
            if (!"J30002".equals(error.code())) throw error;
            invalidateToken(accessToken);
            return postWithToken(path, param, accessToken(operatorAccount));
        }
    }

    private JsonNode postWithToken(String path, ObjectNode param, String accessToken) {
        final String paramText;
        try {
            paramText = mapper.writeValueAsString(param);
        } catch (IOException error) {
            throw new LegacyAmsException("Unable to serialize legacy API parameters", error);
        }
        long timestamp = System.currentTimeMillis();
        ObjectNode requestBody = mapper.createObjectNode()
            .put("param", paramText)
            .put("timestamp", Long.toString(timestamp))
            .put("token", accessToken);
        requestBody.put("sign", LegacyAmsSigner.sign(accessToken, timestamp, paramText));
        return send(path, requestBody);
    }

    private void invalidateToken(String failedToken) {
        synchronized (this) {
            if (token != null && token.value().equals(failedToken)) token = null;
            operatorTokens.entrySet().removeIf(entry -> entry.getValue().value().equals(failedToken));
        }
    }

    private String accessToken() {
        Token current = token;
        if (current != null && current.expiresAt().isAfter(Instant.now().plusSeconds(30))) return current.value();
        synchronized (this) {
            current = token;
            if (current != null && current.expiresAt().isAfter(Instant.now().plusSeconds(30))) return current.value();
            token = new Token(requestToken(text(properties.getUsername())), Instant.now().plus(Duration.ofHours(11)));
            return token.value();
        }
    }

    private String accessToken(String operatorAccount) {
        String operator = text(operatorAccount);
        String fallback = text(properties.getUsername());
        if (operator.isEmpty() || operator.equals(fallback)) return accessToken();
        Token current = operatorTokens.get(operator);
        if (current != null && current.expiresAt().isAfter(Instant.now().plusSeconds(30))) return current.value();
        try {
            synchronized (this) {
                current = operatorTokens.get(operator);
                if (current != null && current.expiresAt().isAfter(Instant.now().plusSeconds(30))) return current.value();
                Token refreshed = new Token(requestToken(operator), Instant.now().plus(Duration.ofHours(11)));
                operatorTokens.put(operator, refreshed);
                return refreshed.value();
            }
        } catch (LegacyAmsException error) {
            if (fallback.isEmpty()) throw error;
            return accessToken();
        }
    }

    private String requestToken(String username) {
        String appId = text(properties.getAppId());
        String appSecret = text(properties.getAppSecret());
        if (appId.isEmpty() || appSecret.isEmpty()) throw new LegacyAmsException("Legacy AMS appId/appSecret is not configured");
        ObjectNode body = mapper.createObjectNode().put("appId", appId).put("appSecret", appSecret);
        String tokenPath = "/openApi/getOpenToken";
        if (!username.isEmpty()) {
            tokenPath = "/openApi/getAuthOpenToken";
            body.put("userName", username);
        }
        JsonNode response = send(tokenPath, body);
        String value = response.asText("").trim();
        if (value.isEmpty()) throw new LegacyAmsException("Legacy AMS returned an empty token");
        return value;
    }

    private JsonNode send(String path, ObjectNode body) {
        for (int attempt = 0; ; attempt++) {
            try {
                waitForBusinessRequestSlot(path);
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                    .timeout(properties.getRequestTimeout())
                    .header("Content-Type", "application/json;charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), java.nio.charset.StandardCharsets.UTF_8))
                    .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8));
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    // SafeLine 468 is a frequency protection page, not a transient API response.
                    // Retrying it immediately extends the vendor's cooldown window.
                    if (response.statusCode() == 468) {
                        throw new LegacyAmsException("Legacy AMS SafeLine blocked this run for request frequency; wait for the next scheduled run");
                    }
                    if (isRetryableStatus(response.statusCode()) && attempt < 4) {
                        pauseBeforeRetry(attempt);
                        continue;
                    }
                    throw new LegacyAmsException("Legacy AMS HTTP status " + response.statusCode());
                }
                JsonNode envelope = mapper.readTree(response.body());
                String code = envelope.path("code").asText("UNKNOWN");
                if (!envelope.path("success").asBoolean(false) || !SUCCESS_CODE.equals(code)) {
                    throw new LegacyAmsException("Legacy AMS error " + code + ": "
                        + envelope.path("message").asText(""), code);
                }
                JsonNode data = envelope.get("data");
                if (data == null || data.isNull()) return mapper.nullNode();
                if (data.isTextual() && data.asText().trim().startsWith("{")) return mapper.readTree(data.asText());
                return data;
            } catch (IOException error) {
                throw new LegacyAmsException("Legacy AMS response could not be read", error);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new LegacyAmsException("Legacy AMS request was interrupted", error);
            }
        }
    }

    private void waitForBusinessRequestSlot(String path) throws InterruptedException {
        if (!path.startsWith("/openApi/asset/")) return;
        synchronized (requestIntervalLock) {
            Instant now = Instant.now();
            if (nextBusinessRequestAt.isAfter(now)) {
                Thread.sleep(Duration.between(now, nextBusinessRequestAt).toMillis());
            }
            nextBusinessRequestAt = Instant.now().plus(properties.getRequestInterval());
        }
    }

    private boolean isRetryableStatus(int status) { return status == 429 || status >= 500; }

    private void pauseBeforeRetry(int attempt) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(500L << attempt).toMillis());
    }

    private String baseUrl() {
        String value = text(properties.getBaseUrl());
        if (value.isEmpty()) throw new LegacyAmsException("Legacy AMS base URL is not configured");
        return value.replaceAll("/$", "");
    }

    private static String text(String value) { return value == null ? "" : value.trim(); }

    private record Token(String value, Instant expiresAt) {}

    public static final class LegacyAmsException extends RuntimeException {
        private final String code;

        LegacyAmsException(String message) { this(message, null, null); }
        LegacyAmsException(String message, Throwable cause) { this(message, null, cause); }
        LegacyAmsException(String message, String code) { this(message, code, null); }
        private LegacyAmsException(String message, String code, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
        String code() { return code; }
    }
}
