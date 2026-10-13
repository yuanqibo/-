package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegacyAmsClientHttpTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger tokenRequests = new AtomicInteger();
    private final AtomicInteger authTokenRequests = new AtomicInteger();
    private final AtomicInteger changeRequests = new AtomicInteger();
    private final AtomicInteger detailRequests = new AtomicInteger();
    private final AtomicInteger pageRequests = new AtomicInteger();
    private final AtomicInteger useAssetRequests = new AtomicInteger();
    private final List<String> authTokenUsernames = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private LegacyAssetSyncProperties properties;
    private LegacyAmsClient client;
    private volatile boolean expireFirstChange;
    private volatile boolean rejectNextPageRequest;
    private volatile JsonNode pageItems;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/openApi/getOpenToken", exchange -> respond(exchange,
            envelope(mapper.valueToTree("token-" + tokenRequests.incrementAndGet()))));
        server.createContext("/openApi/getAuthOpenToken", exchange -> {
            String username = readBody(exchange).path("userName").asText();
            authTokenUsernames.add(username);
            if (username.equals(unavailableOperatorAccount)) {
                respond(exchange, error("J40401", "legacy account was not found"));
                return;
            }
            respond(exchange, envelope(mapper.valueToTree("auth-token-" + authTokenRequests.incrementAndGet())));
        });
        server.createContext("/openApi/asset/queryAssetChange", exchange -> {
            JsonNode body = readBody(exchange);
            if (changeRequests.incrementAndGet() == 1 && expireFirstChange) {
                respond(exchange, error("J30002", "token expired"));
                return;
            }
            ObjectNode data = mapper.createObjectNode();
            data.putArray("assetChangeApiDataList").addObject()
                .put("assetId", "7").put("assetCode", "PC-007").put("changeType", 1);
            lastChangeBody = body;
            respond(exchange, envelope(data));
        });
        server.createContext("/openApi/asset/queryAssetDetail", exchange -> {
            detailRequests.incrementAndGet();
            ObjectNode data = mapper.createObjectNode().put("assetId", 7).put("assetCode", "PC-007");
            respond(exchange, envelope(data));
        });
        server.createContext("/openApi/asset/pageAsset", exchange -> {
            pageRequests.incrementAndGet();
            if (rejectNextPageRequest) {
                rejectNextPageRequest = false;
                respond(exchange, 468, "rate limited");
                return;
            }
            ObjectNode data = mapper.createObjectNode().put("hasNextPage", false);
            data.set("list", pageItems);
            lastPageBody = readBody(exchange);
            respond(exchange, envelope(data));
        });
        server.createContext("/openApi/asset/useAsset", exchange -> {
            useAssetRequests.incrementAndGet();
            respond(exchange, envelope(mapper.nullNode()));
        });
        server.start();
        properties = new LegacyAssetSyncProperties();
        properties.setBaseUrl("http://localhost:" + server.getAddress().getPort());
        properties.setAppId("app-id");
        properties.setAppSecret("app-secret");
        properties.setRequestTimeout(Duration.ofSeconds(3));
        properties.setRequestInterval(Duration.ZERO);
        client = new LegacyAmsClient(mapper, properties);
        lastChangeBody = null;
        lastPageBody = null;
        expireFirstChange = false;
        rejectNextPageRequest = false;
        pageItems = mapper.createArrayNode().add(mapper.createObjectNode().put("assetId", 7).put("quoteStatus", 1));
        unavailableOperatorAccount = "";
        authTokenUsernames.clear();
    }

    private JsonNode lastChangeBody;
    private JsonNode lastPageBody;
    private volatile String unavailableOperatorAccount;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void cachesTokenAndSignsJsonParamUsingShanghaiApiTime() throws Exception {
        Instant start = Instant.parse("2026-08-24T00:00:00Z");
        Instant end = Instant.parse("2026-08-24T01:00:00Z");

        assertThat(client.queryAssetChanges(start, end)).hasSize(1);
        assertThat(client.queryAssetDetail(7).path("assetId").asInt()).isEqualTo(7);
        assertThat(client.queryAssetSnapshot(7).path("quoteStatus").asInt()).isEqualTo(1);
        assertThat(client.queryAssetChanges(start, end)).hasSize(1);
        assertThat(tokenRequests).hasValue(1);
        assertThat(detailRequests).hasValue(1);
        assertThat(pageRequests).hasValue(1);
        assertThat(mapper.readTree(lastPageBody.path("param").asText()).path("assetIdList").get(0).asInt()).isEqualTo(7);

        String param = lastChangeBody.path("param").asText();
        assertThat(mapper.readTree(param).path("startTime").asText()).isEqualTo("2026-08-24 08:00:00");
        assertThat(mapper.readTree(param).path("endTime").asText()).isEqualTo("2026-08-24 09:00:00");
        long timestamp = lastChangeBody.path("timestamp").asLong();
        assertThat(lastChangeBody.path("sign").asText())
            .isEqualTo(LegacyAmsSigner.sign("token-1", timestamp, param));
    }

    @Test
    void queriesAllSelectedSnapshotsInOneRequestAndMatchesThemById() throws Exception {
        pageItems = mapper.createArrayNode()
            .add(mapper.createObjectNode().put("assetId", 8).put("quoteStatus", 2))
            .add(mapper.createObjectNode().put("assetId", 99))
            .add(mapper.createObjectNode().put("assetId", 7).put("quoteStatus", 1));

        var snapshots = client.queryAssetSnapshots(List.of(7L, 8L, 7L));

        assertThat(snapshots).containsOnlyKeys(7L, 8L);
        assertThat(snapshots.get(8L).path("quoteStatus").asInt()).isEqualTo(2);
        assertThat(pageRequests).hasValue(1);
        assertThat(detailRequests).hasValue(0);
        JsonNode param = mapper.readTree(lastPageBody.path("param").asText());
        assertThat(param.path("assetIdList")).isEqualTo(mapper.createArrayNode().add(7).add(8));
        assertThat(param.path("pageSize").asInt()).isEqualTo(2);
        assertThat(param.path("isDispose").asInt()).isEqualTo(1);
    }

    @Test
    void rejectsAnIncompleteBatchSnapshotWithoutQueryingAssetsIndividually() {
        assertThatThrownBy(() -> client.queryAssetSnapshots(List.of(7L, 8L)))
            .hasMessageContaining("no requested asset: 8");
        assertThat(pageRequests).hasValue(1);
        assertThat(detailRequests).hasValue(0);
    }

    @Test
    void refreshesTokenOnceWhenLegacyApiReturnsTokenExpired() {
        expireFirstChange = true;

        assertThat(client.queryAssetChanges(Instant.now().minusSeconds(60), Instant.now())).hasSize(1);
        assertThat(tokenRequests).hasValue(2);
        assertThat(changeRequests).hasValue(2);
    }

    @Test
    void usesAccountScopedTokenWhenUsernameIsConfigured() {
        properties.setUsername("legacy-user");
        client = new LegacyAmsClient(mapper, properties);

        assertThat(client.queryAssetChanges(Instant.now().minusSeconds(60), Instant.now())).hasSize(1);
        assertThat(authTokenRequests).hasValue(1);
        assertThat(tokenRequests).hasValue(0);
    }

    @Test
    void usesTheCurrentOperatorAccountForAssetCommands() {
        ObjectNode command = mapper.createObjectNode();
        command.putArray("assetIdList").add(7);
        client.useAssets(command, "zhouzhou");
        client.useAssets(command, "zhouzhou");

        assertThat(authTokenUsernames).containsExactly("zhouzhou");
        assertThat(tokenRequests).hasValue(0);
        assertThat(useAssetRequests).hasValue(2);
    }

    @Test
    void fallsBackToTheConfiguredAccountWhenTheOperatorDoesNotExistInAms() {
        properties.setUsername("fallback-admin");
        unavailableOperatorAccount = "missing-user";
        client = new LegacyAmsClient(mapper, properties);

        ObjectNode command = mapper.createObjectNode();
        command.putArray("assetIdList").add(7);
        client.useAssets(command, "missing-user");

        assertThat(authTokenUsernames).containsExactly("missing-user", "fallback-admin");
        assertThat(useAssetRequests).hasValue(1);
    }

    @Test
    void stopsImmediatelyWhenVendorSafeLineReturns468() {
        rejectNextPageRequest = true;

        assertThatThrownBy(() -> client.pageAssets(1, 1, true))
            .hasMessageContaining("SafeLine blocked this run");
        assertThat(pageRequests).hasValue(1);
    }

    @Test
    void filtersOffboardedOwnerRefreshesAtTheLegacyApi() throws Exception {
        assertThat(client.pageOffboardedAssets(1, 500)).isNotNull();

        JsonNode param = mapper.readTree(lastPageBody.path("param").asText());
        assertThat(param.path("pageNum").asInt()).isEqualTo(1);
        assertThat(param.path("pageSize").asInt()).isEqualTo(500);
        assertThat(param.path("isDispose").asInt()).isEqualTo(1);
        assertThat(param.path("jobStatus").asInt()).isEqualTo(2);
    }

    private JsonNode readBody(HttpExchange exchange) throws IOException {
        return mapper.readTree(exchange.getRequestBody().readAllBytes());
    }

    private String envelope(JsonNode data) {
        ObjectNode body = mapper.createObjectNode().put("success", true).put("code", "J00000");
        body.set("data", data);
        return body.toString();
    }

    private String error(String code, String message) {
        return mapper.createObjectNode().put("success", false).put("code", code).put("message", message).toString();
    }

    private void respond(HttpExchange exchange, String body) throws IOException {
        respond(exchange, 200, body);
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
