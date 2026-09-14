package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FeishuH5SignatureServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger tenantTokenRequests = new AtomicInteger();
    private final AtomicInteger ticketRequests = new AtomicInteger();
    private final AtomicReference<JsonNode> tenantTokenRequest = new AtomicReference<>();
    private final AtomicReference<String> ticketAuthorization = new AtomicReference<>();
    private final AtomicReference<String> ticketMethod = new AtomicReference<>();
    private final AtomicReference<String> ticketQuery = new AtomicReference<>();
    private final AtomicReference<String> ticketContentType = new AtomicReference<>();
    private HttpServer server;
    private FeishuH5SignatureService service;

    @BeforeEach
    void startFeishuStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/open-apis/auth/v3/tenant_access_token/internal", exchange -> {
            tenantTokenRequests.incrementAndGet();
            tenantTokenRequest.set(readJson(exchange));
            respond(exchange, "{\"code\":0,\"tenant_access_token\":\"tenant-token\",\"expire\":7200}");
        });
        server.createContext("/open-apis/jssdk/ticket/get", exchange -> {
            ticketRequests.incrementAndGet();
            ticketAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            ticketMethod.set(exchange.getRequestMethod());
            ticketQuery.set(exchange.getRequestURI().getRawQuery());
            ticketContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            respond(exchange, "{\"code\":0,\"data\":{\"ticket\":\"jsapi-ticket\",\"expire_in\":7200}}");
        });
        server.start();

        FeishuH5Properties properties = new FeishuH5Properties();
        properties.setEnabled(true);
        properties.setAppId("cli_asset_portal");
        properties.setAppSecret("server-only-secret");
        properties.setOpenApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setRequestTimeout(Duration.ofSeconds(3));
        service = new FeishuH5SignatureService(mapper, properties, "https://assets.example.test");
    }

    @AfterEach
    void stopFeishuStub() {
        if (server != null) server.stop(0);
    }

    @Test
    void createsTheDocumentedSignatureAndCachesTheFeishuCredentials() throws Exception {
        String pageUrl = "https://assets.example.test/m?from=feishu";

        FeishuH5SignatureService.H5Config first = service.signForPage(pageUrl);
        FeishuH5SignatureService.H5Config second = service.signForPage(pageUrl);

        assertThat(first.appId()).isEqualTo("cli_asset_portal");
        assertThat(first.timestamp()).isGreaterThan(1_000_000_000_000L);
        assertThat(first.jsApiList()).containsExactly("scanCode");
        assertThat(first.nonceStr()).isNotBlank();
        assertThat(first.signature()).isEqualTo(sha1("jsapi_ticket=jsapi-ticket&noncestr=" + first.nonceStr()
            + "&timestamp=" + first.timestamp() + "&url=" + pageUrl));
        assertThat(second.nonceStr()).isNotEqualTo(first.nonceStr());
        assertThat(tenantTokenRequests).hasValue(1);
        assertThat(ticketRequests).hasValue(1);
        assertThat(tenantTokenRequest.get().path("app_id").asText()).isEqualTo("cli_asset_portal");
        assertThat(tenantTokenRequest.get().path("app_secret").asText()).isEqualTo("server-only-secret");
        assertThat(ticketAuthorization).hasValue("Bearer tenant-token");
        assertThat(ticketMethod).hasValue("POST");
        assertThat(ticketQuery).hasValue(null);
        assertThat(ticketContentType).hasValue("application/json; charset=utf-8");
    }

    @Test
    void refusesToSignAnyUrlOutsideTheConfiguredPortalOrigin() {
        assertThatThrownBy(() -> service.signForPage("https://outside.example.test/m"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThat(tenantTokenRequests).hasValue(0);
        assertThat(ticketRequests).hasValue(0);
    }

    @Test
    void reportsADisabledIntegrationWithoutCallingFeishu() {
        FeishuH5Properties disabled = new FeishuH5Properties();
        disabled.setEnabled(false);
        FeishuH5SignatureService disabledService = new FeishuH5SignatureService(mapper, disabled, "https://assets.example.test");

        assertThatThrownBy(() -> disabledService.signForPage("https://assets.example.test/m"))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(error -> assertThat(((ResponseStatusException) error).getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(tenantTokenRequests).hasValue(0);
        assertThat(ticketRequests).hasValue(0);
    }

    private JsonNode readJson(HttpExchange exchange) throws IOException {
        return mapper.readTree(exchange.getRequestBody());
    }

    private void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private String sha1(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
