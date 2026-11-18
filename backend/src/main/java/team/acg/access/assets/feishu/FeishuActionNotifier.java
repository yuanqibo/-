package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

@Service
public class FeishuActionNotifier {
    private static final Logger log = LoggerFactory.getLogger(FeishuActionNotifier.class);
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_RECIPIENTS = 200;

    private final ObjectMapper mapper;
    private final FeishuActionProperties properties;
    private final FeishuH5Properties h5Properties;
    private final String publicBaseUrl;
    private final HttpClient http;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "feishu-action-notify");
        thread.setDaemon(true);
        return thread;
    });
    private final Object tokenLock = new Object();
    private volatile CachedToken tenantToken;

    FeishuActionNotifier(ObjectMapper mapper,
                         FeishuActionProperties properties,
                         FeishuH5Properties h5Properties,
                         @Value("${asset-portal.public-base-url:}") String publicBaseUrl) {
        this.mapper = mapper;
        this.properties = properties;
        this.h5Properties = h5Properties;
        this.publicBaseUrl = trimTrailingSlash(text(publicBaseUrl));
        this.http = HttpClient.newBuilder()
            .connectTimeout(requestTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    public boolean enabled() {
        return configured();
    }

    public void sendAsync(Notification notification) {
        if (!configured() || notification == null || notification.emails().isEmpty()) return;
        try {
            executor.execute(() -> {
                try {
                    DeliveryResult result = deliver(notification, notification.emails());
                    if (result.failed() > 0) {
                        log.warn("Feishu action notification partially failed: title={}, sent={}, failed={}, firstError={}",
                            notification.title(), result.sent(), result.failed(),
                            result.failures().isEmpty() ? "" : result.failures().get(0));
                    } else {
                        log.info("Feishu action notification sent: title={}, recipients={}",
                            notification.title(), result.sent());
                    }
                } catch (RuntimeException error) {
                    log.warn("Feishu action notification failed: title={}, error={}",
                        notification.title(), error.getMessage());
                }
            });
        } catch (RejectedExecutionException error) {
            log.warn("Feishu action notification skipped: notifier is shutting down");
        }
    }

    DeliveryResult deliver(Notification notification, List<String> emails) {
        if (!configured() || emails == null || emails.isEmpty()) return new DeliveryResult(0, 0, List.of());
        String card = card(notification);
        String token = tenantAccessToken();
        int sent = 0;
        List<String> failures = new ArrayList<>();
        for (String email : emails.stream().limit(MAX_RECIPIENTS).toList()) {
            try {
                sendCard(token, email, card);
                sent++;
            } catch (RuntimeException error) {
                failures.add(email + ": " + text(error.getMessage()));
            }
        }
        return new DeliveryResult(sent, failures.size(), List.copyOf(failures));
    }

    private void sendCard(String token, String email, String card) {
        ObjectNode body = mapper.createObjectNode();
        body.put("receive_id", email);
        body.put("msg_type", "interactive");
        body.put("content", card);
        URI endpoint = URI.create(openApiBaseUrl() + "/open-apis/im/v1/messages?receive_id_type=email");
        JsonNode response = send(HttpRequest.newBuilder(endpoint)
            .timeout(requestTimeout())
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8))
            .build(), "send message");
        requireSuccess(response, "send message");
    }

    private String tenantAccessToken() {
        CachedToken cached = tenantToken;
        if (usable(cached)) return cached.value();
        synchronized (tokenLock) {
            cached = tenantToken;
            if (usable(cached)) return cached.value();
            ObjectNode body = mapper.createObjectNode()
                .put("app_id", appId())
                .put("app_secret", appSecret());
            URI endpoint = URI.create(openApiBaseUrl() + "/open-apis/auth/v3/tenant_access_token/internal");
            JsonNode response = send(HttpRequest.newBuilder(endpoint)
                .timeout(requestTimeout())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(write(body), StandardCharsets.UTF_8))
                .build(), "tenant access token");
            JsonNode data = requireSuccess(response, "tenant access token");
            String value = text(data.path("tenant_access_token").asText());
            if (value.isEmpty()) value = text(response.path("tenant_access_token").asText());
            if (value.isEmpty()) throw new DeliveryException("Feishu tenant access token response is invalid");
            long seconds = response.path("expire").asLong(0);
            if (seconds <= 0) seconds = response.path("expires_in").asLong(0);
            if (seconds <= 0) seconds = 7_200;
            long safetyWindow = Math.min(60, Math.max(1, seconds / 10));
            tenantToken = new CachedToken(value, Instant.now().plusSeconds(Math.max(1, seconds - safetyWindow)));
            return value;
        }
    }

    private JsonNode send(HttpRequest request, String operation) {
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new DeliveryException("Feishu " + operation + " request failed with HTTP " + response.statusCode());
            }
            if (response.body().length > MAX_RESPONSE_BYTES) {
                throw new DeliveryException("Feishu " + operation + " response is too large");
            }
            return mapper.readTree(response.body());
        } catch (IOException error) {
            throw new DeliveryException("Feishu " + operation + " request failed", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("Feishu " + operation + " request was interrupted", error);
        }
    }

    private JsonNode requireSuccess(JsonNode response, String operation) {
        int code = response.path("code").asInt(-1);
        if (code != 0) {
            throw new DeliveryException("Feishu " + operation + " failed: code=" + code
                + ", message=" + text(response.path("msg").asText()));
        }
        JsonNode data = response.path("data");
        return data.isObject() ? data : response;
    }

    private String card(Notification notification) {
        ObjectNode card = mapper.createObjectNode();
        card.putObject("config").put("wide_screen_mode", true);
        ObjectNode header = card.putObject("header");
        header.putObject("title").put("tag", "plain_text").put("content", notification.title());
        header.put("template", "blue");
        ArrayNode elements = card.putArray("elements");
        ObjectNode summary = elements.addObject().put("tag", "div");
        summary.putObject("text").put("tag", "lark_md").put("content", notification.content());
        if (!text(notification.detail()).isEmpty()) {
            ObjectNode detail = elements.addObject().put("tag", "div");
            detail.putObject("text").put("tag", "lark_md").put("content", notification.detail());
        }
        String actionUrl = actionUrl(notification.actionPath());
        if (!actionUrl.isEmpty()) {
            ObjectNode action = elements.addObject().put("tag", "action");
            ObjectNode button = action.putArray("actions").addObject();
            button.put("tag", "button");
            button.putObject("text").put("tag", "plain_text").put("content", "立即处理");
            button.put("type", "primary");
            button.put("url", actionUrl);
        }
        return write(card);
    }

    private String actionUrl(String actionPath) {
        if (publicBaseUrl.isEmpty()) return "";
        String path = text(actionPath);
        if (path.isEmpty()) return "";
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        if (!path.startsWith("/")) path = "/" + path;
        return publicBaseUrl + path;
    }

    private boolean configured() {
        return properties.isEnabled() && !appId().isEmpty() && !appSecret().isEmpty();
    }

    private String appId() {
        String value = text(properties.getAppId());
        return value.isEmpty() ? text(h5Properties.getAppId()) : value;
    }

    private String appSecret() {
        String value = text(properties.getAppSecret());
        return value.isEmpty() ? text(h5Properties.getAppSecret()) : value;
    }

    private String openApiBaseUrl() {
        String value = trimTrailingSlash(text(properties.getOpenApiBaseUrl()));
        try {
            URI uri = URI.create(value);
            if (!uri.isAbsolute() || uri.getHost() == null
                || !("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new DeliveryException("Feishu action open API URL is invalid");
            }
            return value;
        } catch (IllegalArgumentException error) {
            throw new DeliveryException("Feishu action open API URL is invalid", error);
        }
    }

    private Duration requestTimeout() {
        Duration timeout = properties.getRequestTimeout();
        return timeout == null || timeout.isZero() || timeout.isNegative() ? Duration.ofSeconds(10) : timeout;
    }

    private String write(JsonNode value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (IOException error) {
            throw new DeliveryException("Feishu action payload is invalid", error);
        }
    }

    private static boolean usable(CachedToken token) {
        return token != null && token.expiresAt().isAfter(Instant.now());
    }

    private static String trimTrailingSlash(String value) {
        String result = text(value);
        while (result.endsWith("/")) result = result.substring(0, result.length() - 1);
        return result;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    public record Notification(String title, String content, String detail, String actionPath, List<String> emails) {
        public Notification {
            emails = emails == null ? List.of() : List.copyOf(emails);
        }
    }

    record DeliveryResult(int sent, int failed, List<String> failures) {}

    private record CachedToken(String value, Instant expiresAt) {}

    private static class DeliveryException extends RuntimeException {
        DeliveryException(String message) { super(message); }
        DeliveryException(String message, Throwable cause) { super(message, cause); }
    }
}
