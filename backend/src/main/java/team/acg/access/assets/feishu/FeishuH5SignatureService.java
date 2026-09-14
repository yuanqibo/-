package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Service
public class FeishuH5SignatureService {
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final List<String> SCAN_JS_API_LIST = List.of("scanCode");

    private final ObjectMapper mapper;
    private final FeishuH5Properties properties;
    private final String publicBaseUrl;
    private final HttpClient http;
    private final SecureRandom random = new SecureRandom();
    private final Object tenantTokenLock = new Object();
    private final Object ticketLock = new Object();
    private volatile CachedValue tenantToken;
    private volatile CachedValue jsapiTicket;

    FeishuH5SignatureService(ObjectMapper mapper, FeishuH5Properties properties,
                             @Value("${asset-portal.public-base-url}") String publicBaseUrl) {
        this.mapper = mapper;
        this.properties = properties;
        this.publicBaseUrl = text(publicBaseUrl);
        this.http = HttpClient.newBuilder()
            .connectTimeout(requestTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    public H5Config signForPage(String pageUrl) {
        requireConfigured();
        String url = allowedPageUrl(pageUrl);
        long timestamp = Instant.now().toEpochMilli();
        String nonceStr = nonce();
        String signature = sha1("jsapi_ticket=" + ticket() + "&noncestr=" + nonceStr
            + "&timestamp=" + timestamp + "&url=" + url);
        return new H5Config(text(properties.getAppId()), timestamp, nonceStr, signature, SCAN_JS_API_LIST);
    }

    private String ticket() {
        CachedValue cached = jsapiTicket;
        if (usable(cached)) return cached.value();
        synchronized (ticketLock) {
            cached = jsapiTicket;
            if (usable(cached)) return cached.value();
            URI endpoint = URI.create(openApiBaseUrl() + "/open-apis/jssdk/ticket/get");
            JsonNode response = send(HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout())
                .header("Authorization", "Bearer " + tenantAccessToken())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(), "jssdk ticket");
            JsonNode data = requireSuccess(response, "jssdk ticket");
            String value = requiredField(data, response, "ticket", "jssdk ticket");
            jsapiTicket = new CachedValue(value, expiresAt(data, response));
            return value;
        }
    }

    private String tenantAccessToken() {
        CachedValue cached = tenantToken;
        if (usable(cached)) return cached.value();
        synchronized (tenantTokenLock) {
            cached = tenantToken;
            if (usable(cached)) return cached.value();
            ObjectNode body = mapper.createObjectNode()
                .put("app_id", text(properties.getAppId()))
                .put("app_secret", text(properties.getAppSecret()));
            JsonNode response = send(HttpRequest.newBuilder(URI.create(openApiBaseUrl()
                    + "/open-apis/auth/v3/tenant_access_token/internal"))
                .timeout(requestTimeout())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8))
                .build(), "tenant access token");
            JsonNode data = requireSuccess(response, "tenant access token");
            String value = requiredField(data, response, "tenant_access_token", "tenant access token");
            tenantToken = new CachedValue(value, expiresAt(data, response));
            return value;
        }
    }

    private JsonNode send(HttpRequest request, String operation) {
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw unavailable("Feishu H5 scan configuration request failed");
            }
            if (response.body().length > MAX_RESPONSE_BYTES) {
                throw unavailable("Feishu H5 scan configuration response is invalid");
            }
            JsonNode payload = mapper.readTree(response.body());
            if (payload == null || !payload.isObject()) {
                throw unavailable("Feishu H5 scan configuration response is invalid");
            }
            return payload;
        } catch (IOException error) {
            throw unavailable("Feishu H5 scan configuration request failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw unavailable("Feishu H5 scan configuration request was interrupted", error);
        }
    }

    private JsonNode requireSuccess(JsonNode response, String operation) {
        if (response.has("code") && response.path("code").asInt(Integer.MIN_VALUE) != 0) {
            throw unavailable("Feishu H5 " + operation + " request was rejected");
        }
        JsonNode data = response.get("data");
        return data == null || data.isNull() ? response : data;
    }

    private String requiredField(JsonNode data, JsonNode response, String field, String operation) {
        String value = text(data.path(field).asText());
        if (value.isEmpty()) value = text(response.path(field).asText());
        if (value.isEmpty()) throw unavailable("Feishu H5 " + operation + " response is invalid");
        return value;
    }

    private Instant expiresAt(JsonNode data, JsonNode response) {
        long seconds = expirationSeconds(data);
        if (seconds <= 0) seconds = expirationSeconds(response);
        if (seconds <= 0) seconds = 7_200;
        long safetyWindow = Math.min(60, Math.max(1, seconds / 10));
        return Instant.now().plusSeconds(Math.max(1, seconds - safetyWindow));
    }

    private long expirationSeconds(JsonNode value) {
        for (String field : List.of("expire", "expire_in", "expires_in")) {
            long seconds = value.path(field).asLong(0);
            if (seconds > 0) return seconds;
        }
        return 0;
    }

    private String allowedPageUrl(String rawPageUrl) {
        String value = text(rawPageUrl);
        if (value.isEmpty() || value.length() > 4_096) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page URL");
        }
        final URI page;
        final URI configuredBase;
        try {
            page = URI.create(value);
            configuredBase = URI.create(publicBaseUrl);
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page URL", error);
        }
        if (!isHttpUrl(page) || !isHttpUrl(configuredBase) || page.getRawUserInfo() != null
            || page.getRawFragment() != null || configuredBase.getRawQuery() != null || configuredBase.getRawFragment() != null
            || !sameOrigin(page, configuredBase) || !withinPublicBasePath(page, configuredBase)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page URL is not served by this portal");
        }
        return page.toASCIIString();
    }

    private boolean sameOrigin(URI first, URI second) {
        return first.getScheme().equalsIgnoreCase(second.getScheme())
            && host(first).equals(host(second))
            && effectivePort(first) == effectivePort(second);
    }

    private boolean withinPublicBasePath(URI page, URI base) {
        String basePath = trimTrailingSlash(base.getPath());
        if (basePath.isEmpty()) return true;
        String pagePath = page.getPath() == null ? "" : page.getPath();
        return pagePath.equals(basePath) || pagePath.startsWith(basePath + "/");
    }

    private boolean isHttpUrl(URI uri) {
        return uri.isAbsolute() && uri.getHost() != null
            && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()));
    }

    private int effectivePort(URI uri) {
        if (uri.getPort() >= 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private String host(URI uri) {
        return uri.getHost().toLowerCase(Locale.ROOT);
    }

    private String openApiBaseUrl() {
        String value = trimTrailingSlash(text(properties.getOpenApiBaseUrl()));
        final URI uri;
        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException error) {
            throw unavailable("Feishu H5 scan service URL is invalid", error);
        }
        if (!isHttpUrl(uri) || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw unavailable("Feishu H5 scan service URL is invalid");
        }
        return value;
    }

    private void requireConfigured() {
        if (!properties.isEnabled() || text(properties.getAppId()).isEmpty() || text(properties.getAppSecret()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Feishu H5 scan is not configured");
        }
    }

    private Duration requestTimeout() {
        Duration timeout = properties.getRequestTimeout();
        return timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(10) : timeout;
    }

    private boolean usable(CachedValue value) {
        return value != null && value.expiresAt().isAfter(Instant.now());
    }

    private String nonce() {
        byte[] bytes = new byte[18];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha1(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-1 is unavailable", error);
        }
    }

    private String write(ObjectNode body) {
        try {
            return mapper.writeValueAsString(body);
        } catch (IOException error) {
            throw new IllegalStateException("Unable to serialize Feishu H5 request", error);
        }
    }

    private ResponseStatusException unavailable(String message) {
        return unavailable(message, null);
    }

    private ResponseStatusException unavailable(String message, Throwable cause) {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, message, cause);
    }

    private static String trimTrailingSlash(String value) {
        return value == null ? "" : value.replaceAll("/+$", "");
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record H5Config(String appId, long timestamp, String nonceStr, String signature, List<String> jsApiList) {}

    private record CachedValue(String value, Instant expiresAt) {}
}
