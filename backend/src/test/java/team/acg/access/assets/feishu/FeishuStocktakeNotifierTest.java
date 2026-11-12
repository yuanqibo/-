package team.acg.access.assets.feishu;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import team.acg.access.assets.ecp.EcpDirectoryUserService;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FeishuStocktakeNotifierTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> messageBodies = new ArrayList<>();
    private HttpServer server;
    private FeishuStocktakeNotifier notifier;
    private volatile int messageCode = 0;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/open-apis/auth/v3/tenant_access_token/internal", exchange -> {
            byte[] body = "{\"code\":0,\"tenant_access_token\":\"test-token\",\"expire\":7200}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/open-apis/im/v1/messages", exchange -> {
            synchronized (messageBodies) {
                messageBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            String body = "{\"code\":" + messageCode + ",\"msg\":\"test\",\"data\":{\"message_id\":\"om_test\"}}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        notifier = notifier(properties(true));
    }

    @AfterEach
    void tearDown() {
        notifier.shutdown();
        server.stop(0);
    }

    @Test
    void sendsOneInteractiveCardPerRecipient() throws Exception {
        FeishuStocktakeNotifier.DeliveryResult result = notifier.deliver(
            new FeishuStocktakeNotifier.Notification("2026 Q4 盘点", "NORMAL", "2026-11-20",
                List.of(new FeishuStocktakeNotifier.Recipient("s1", "张三")),
                List.of(new FeishuStocktakeNotifier.Recipient("s2", "李四")),
                List.of()),
            List.of("zhang@example.com", "li@example.com"));

        assertThat(result.sent()).isEqualTo(2);
        assertThat(result.failed()).isZero();
        assertThat(messageBodies).hasSize(2);
        JsonNode body = mapper.readTree(messageBodies.get(0));
        assertThat(body.path("receive_id").asText()).isEqualTo("zhang@example.com");
        assertThat(body.path("msg_type").asText()).isEqualTo("interactive");
        JsonNode card = mapper.readTree(body.path("content").asText());
        assertThat(card.path("header").path("title").path("content").asText()).isEqualTo("盘点待办");
        assertThat(card.path("elements").get(0).path("text").path("content").asText())
            .contains("2026 Q4 盘点");
        assertThat(card.path("elements").get(2).path("actions").get(0).path("url").asText())
            .isEqualTo("https://asset.acg.team/assets/stocktake");
    }

    @Test
    void reportsFailureWithoutThrowing() {
        messageCode = 999;
        FeishuStocktakeNotifier.DeliveryResult result = notifier.deliver(
            new FeishuStocktakeNotifier.Notification("盘点", "NORMAL", "",
                List.of(), List.of(), List.of()),
            List.of("zhang@example.com"));

        assertThat(result.sent()).isZero();
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.failures()).hasSize(1);
    }

    @Test
    void doesNothingWhenDisabled() {
        FeishuStocktakeNotifier disabled = notifier(properties(false));
        try {
            FeishuStocktakeNotifier.DeliveryResult result = disabled.deliver(
                new FeishuStocktakeNotifier.Notification("盘点", "NORMAL", "",
                    List.of(), List.of(), List.of()),
                List.of("zhang@example.com"));
            assertThat(result.sent()).isZero();
            assertThat(messageBodies).isEmpty();
        } finally {
            disabled.shutdown();
        }
    }

    private FeishuStocktakeProperties properties(boolean enabled) {
        FeishuStocktakeProperties properties = new FeishuStocktakeProperties();
        properties.setEnabled(enabled);
        properties.setAppId("cli_test");
        properties.setAppSecret("secret");
        properties.setOpenApiBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return properties;
    }

    private FeishuStocktakeNotifier notifier(FeishuStocktakeProperties properties) {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        ObjectProvider<EcpDirectoryUserService> directory = beanFactory.getBeanProvider(EcpDirectoryUserService.class);
        return new FeishuStocktakeNotifier(mapper, properties, new FeishuH5Properties(), directory,
            "https://asset.acg.team");
    }
}
