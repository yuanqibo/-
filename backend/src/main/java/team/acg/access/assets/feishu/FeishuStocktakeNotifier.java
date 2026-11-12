package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import team.acg.access.assets.ecp.EcpDirectoryUserService;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

@Service
public class FeishuStocktakeNotifier {
    private static final Logger log = LoggerFactory.getLogger(FeishuStocktakeNotifier.class);
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_RECIPIENTS = 200;

    private final ObjectMapper mapper;
    private final FeishuStocktakeProperties properties;
    private final FeishuH5Properties h5Properties;
    private final ObjectProvider<EcpDirectoryUserService> directoryUsers;
    private final String publicBaseUrl;
    private final HttpClient http;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "feishu-stocktake-notify");
        thread.setDaemon(true);
        return thread;
    });
    private final Object tokenLock = new Object();
    private volatile CachedToken tenantToken;

    FeishuStocktakeNotifier(ObjectMapper mapper,
                            FeishuStocktakeProperties properties,
                            FeishuH5Properties h5Properties,
                            ObjectProvider<EcpDirectoryUserService> directoryUsers,
                            @Value("${asset-portal.public-base-url:}") String publicBaseUrl) {
        this.mapper = mapper;
        this.properties = properties;
        this.h5Properties = h5Properties;
        this.directoryUsers = directoryUsers;
        this.publicBaseUrl = trimTrailingSlash(text(publicBaseUrl));
        this.http = HttpClient.newBuilder()
            .connectTimeout(requestTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    public void notifyCreatedAsync(Notification notification) {
        if (!configured()) return;
        try {
            executor.execute(() -> {
                try {
                    notifyCreated(notification);
                } catch (RuntimeException error) {
                    log.warn("Feishu stocktake notification failed: stocktake={}, error={}",
                        notification.stocktakeName(), error.getMessage());
                }
            });
        } catch (RejectedExecutionException error) {
            log.warn("Feishu stocktake notification skipped: notifier is shutting down");
        }
    }

    void notifyCreated(Notification notification) {
        if (!configured()) return;
        List<String> emails = resolveEmails(notification);
        if (emails.isEmpty()) {
            log.info("Feishu stocktake notification skipped: no resolvable recipients, stocktake={}",
                notification.stocktakeName());
            return;
        }
        DeliveryResult result = deliver(notification, emails);
        if (result.failed() > 0) {
            log.warn("Feishu stocktake notification partially failed: stocktake={}, sent={}, failed={}, firstError={}",
                notification.stocktakeName(), result.sent(), result.failed(),
                result.failures().isEmpty() ? "" : result.failures().get(0));
        } else {
            log.info("Feishu stocktake notification sent: stocktake={}, recipients={}",
                notification.stocktakeName(), result.sent());
        }
    }

    DeliveryResult deliver(Notification notification, List<String> emails) {
        if (!configured() || emails.isEmpty()) return new DeliveryResult(0, 0, List.of());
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

    private List<String> resolveEmails(Notification notification) {
        EcpDirectoryUserService directory = directoryUsers.getIfAvailable();
        if (directory == null) {
            log.warn("Feishu stocktake notification skipped: ECP directory service is unavailable");
            return List.of();
        }
        LinkedHashSet<String> emails = new LinkedHashSet<>();
        addEmails(directory, emails, notification.managers());
        addEmails(directory, emails, notification.reviewers());
        addEmails(directory, emails, notification.employees());
        return List.copyOf(emails);
    }

    private void addEmails(EcpDirectoryUserService directory, LinkedHashSet<String> emails, List<Recipient> recipients) {
        for (Recipient recipient : recipients) {
            if (emails.size() >= MAX_RECIPIENTS) return;
            String email = resolveEmail(directory, recipient);
            if (validEmail(email)) emails.add(email.toLowerCase(Locale.ROOT));
        }
    }

    private String resolveEmail(EcpDirectoryUserService directory, Recipient recipient) {
        String subject = text(recipient.subject());
        if (!subject.isEmpty()) {
            try {
                String email = text(directory.requireBySubject(subject).email());
                if (!email.isEmpty()) return email;
            } catch (RuntimeException error) {
                log.debug("Feishu stocktake recipient subject did not resolve: subject={}", subject);
            }
        }
        String name = text(recipient.name());
        if (!name.isEmpty()) {
            try {
                EcpDirectoryUserService.DirectoryParty party = directory.requireByNames(List.of(name)).get(name);
                if (party != null) return text(party.email());
            } catch (RuntimeException error) {
                log.debug("Feishu stocktake recipient name did not resolve uniquely: name={}", name);
            }
        }
        return "";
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
        header.putObject("title").put("tag", "plain_text").put("content", "盘点待办");
        header.put("template", "blue");
        ArrayNode elements = card.putArray("elements");
        ObjectNode summary = elements.addObject().put("tag", "div");
        summary.putObject("text")
            .put("tag", "lark_md")
            .put("content", "您有盘点任务待处理，盘点单：**" + markdown(notification.stocktakeName()) + "**，请及时处理。");
        String details = details(notification);
        if (!details.isEmpty()) {
            ObjectNode detail = elements.addObject().put("tag", "div");
            detail.putObject("text").put("tag", "lark_md").put("content", details);
        }
        String actionUrl = actionUrl();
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

    private String details(Notification notification) {
        List<String> lines = new ArrayList<>();
        String type = typeLabel(notification.type());
        if (!type.isEmpty()) lines.add("**盘点类型**：" + type);
        String plannedStart = text(notification.plannedStart());
        if (!plannedStart.isEmpty()) lines.add("**计划日期**：" + plannedStart);
        return String.join("\n", lines);
    }

    private String actionUrl() {
        if (publicBaseUrl.isEmpty()) return "";
        String path = text(properties.getPath());
        if (path.isEmpty()) path = "/assets/stocktake";
        if (!path.startsWith("/")) path = "/" + path;
        return publicBaseUrl + path;
    }

    private String typeLabel(String type) {
        return switch (text(type)) {
            case "EMPLOYEE" -> "员工盘点";
            case "NORMAL" -> "普通盘点";
            default -> text(type);
        };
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
                throw new DeliveryException("Feishu stocktake open API URL is invalid");
            }
            return value;
        } catch (IllegalArgumentException error) {
            throw new DeliveryException("Feishu stocktake open API URL is invalid", error);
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
            throw new DeliveryException("Feishu stocktake payload is invalid", error);
        }
    }

    private static boolean validEmail(String value) {
        String email = text(value);
        int at = email.indexOf('@');
        int dot = email.lastIndexOf('.');
        return at > 0 && dot > at + 1 && dot < email.length() - 1 && !email.contains(" ");
    }

    private static boolean usable(CachedToken token) {
        return token != null && token.expiresAt().isAfter(Instant.now());
    }

    private static String markdown(String value) {
        return text(value).replace("\r", " ").replace("\n", " ").replace("*", "\\*");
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

    public record Notification(String stocktakeName, String type, String plannedStart,
                               List<Recipient> managers, List<Recipient> reviewers,
                               List<Recipient> employees) {
        public Notification {
            managers = managers == null ? List.of() : List.copyOf(managers);
            reviewers = reviewers == null ? List.of() : List.copyOf(reviewers);
            employees = employees == null ? List.of() : List.copyOf(employees);
        }
    }

    public record Recipient(String subject, String name) {}

    record DeliveryResult(int sent, int failed, List<String> failures) {}

    private record CachedToken(String value, Instant expiresAt) {}

    private static class DeliveryException extends RuntimeException {
        DeliveryException(String message) { super(message); }
        DeliveryException(String message, Throwable cause) { super(message, cause); }
    }
}
