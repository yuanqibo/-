package team.acg.access.assets.approval;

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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OaApprovalClientTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private OaApprovalClient client;
    private final AtomicReference<String> path = new AtomicReference<>("");
    private final AtomicReference<String> body = new AtomicReference<>("");
    private final AtomicReference<String> contentType = new AtomicReference<>("");
    private final AtomicReference<String> token = new AtomicReference<>("");
    private final AtomicBoolean tokenHeaderPresent = new AtomicBoolean(false);
    private final AtomicReference<String> query = new AtomicReference<>("");
    private final AtomicBoolean failUserLookup = new AtomicBoolean(false);
    private final AtomicBoolean failProcessNumbers = new AtomicBoolean(false);
    private final AtomicBoolean invalidRequestId = new AtomicBoolean(false);

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        OaApprovalProperties properties = new OaApprovalProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setWorkflowServiceUrl("http://127.0.0.1:" + server.getAddress().getPort()
            + "/services/WorkflowService");
        properties.setRequestTimeout(Duration.ofSeconds(5));
        client = new OaApprovalClient(properties, mapper);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void resolvesOaUserWithRawTextEmployeeCode() {
        OaApprovalClient.OaUser user = client.resolveUser("AG02101");

        assertThat(user.id()).isEqualTo("1437");
        assertThat(user.workcode()).isEqualTo("AG02101");
        assertThat(user.departmentId()).isEqualTo("39");
        assertThat(path.get()).isEqualTo("/oaApproval/getOaUserInfo");
        assertThat(body.get()).isEqualTo("AG02101");
        assertThat(contentType.get()).startsWith("text/plain");
        assertThat(tokenHeaderPresent).isFalse();
    }

    @Test
    void sendsTheTokenHeaderOnlyWhenATokenIsConfigured() throws IOException {
        OaApprovalProperties properties = new OaApprovalProperties();
        properties.setEnabled(true);
        properties.setToken(" configured-token ");
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setRequestTimeout(Duration.ofSeconds(5));
        OaApprovalClient withToken = new OaApprovalClient(properties, mapper);

        withToken.resolveUser("AG02101");

        assertThat(tokenHeaderPresent).isTrue();
        assertThat(token.get()).isEqualTo("configured-token");
    }

    @Test
    void sendsDetailDataAsAnObjectAndReturnsRequestId() {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("workflowId", 602);
        payload.put("requestName", "固定资产领用申请");
        payload.putObject("detailData").putArray("root");

        String requestId = client.createProcessWithDetailTable(payload);

        assertThat(requestId).isEqualTo("5235999");
        assertThat(path.get()).isEqualTo("/createProcessWithDetailTable");
        assertThat(contentType.get()).startsWith("application/json");
        JsonNode sent = read(body.get());
        assertThat(sent.path("detailData").isObject()).isTrue();
        assertThat(sent.path("detailData").isTextual()).isFalse();
    }

    @Test
    void rejectsSentinelRequestIdReturnedWithSuccessTrue() {
        invalidRequestId.set(true);
        ObjectNode payload = mapper.createObjectNode();
        payload.put("workflowId", 1028);
        payload.putObject("detailData").putArray("root");

        assertThatThrownBy(() -> client.createProcessWithDetailTable(payload))
            .isInstanceOf(OaApprovalClient.OaApprovalException.class)
            .hasMessageContaining("invalid requestId: -4")
            .hasMessageContaining("workflowId=1028");
    }

    @Test
    void queriesStatusWithRequestIdInQueryAndNoBody() {
        OaApprovalClient.OaStatus status = client.getStatus("5235954");

        assertThat(status.requestId()).isEqualTo("5235954");
        assertThat(status.oaStatus()).isEqualTo(1);
        assertThat(status.createId()).isEqualTo(1437L);
        assertThat(status.workflowId()).isEqualTo("602");
        assertThat(status.recordId()).isEqualTo(4295443L);
        assertThat(status.createTime()).isEqualTo(1792993869L);
        assertThat(status.updateTime()).isEqualTo(1792993869L);
        assertThat(path.get()).isEqualTo("/getOaMessageApprovalRecordByRequestId");
        assertThat(query.get()).isEqualTo("requestId=5235954");
        assertThat(body.get()).isEmpty();
    }

    @Test
    void groupsCurrentOperatorsByRequestId() {
        Map<String, List<String>> operators = client.currentOperators(List.of("5235954", "5235955"));

        assertThat(operators).containsEntry("5235954", List.of("王振普"));
        assertThat(path.get()).isEqualTo("/getProcessOperatorListByOaIds");
        assertThat(read(body.get()).path("requestIdList")).hasSize(2);
    }

    @Test
    void rejectsANonZeroGatewayCodeWithoutLeakingTheToken() {
        failUserLookup.set(true);

        assertThatThrownBy(() -> client.resolveUser("AG02101"))
            .isInstanceOf(OaApprovalClient.OaApprovalException.class)
            .hasMessageContaining("code=9001")
            .hasMessageNotContaining("test-token");
    }

    @Test
    void readsTheOaProcessNumberFromRequestMark() {
        Map<String, String> numbers = client.processNumbers(List.of("5235954"));

        assertThat(numbers).containsEntry("5235954", "Access-gz-001");
        assertThat(path.get()).isEqualTo("/getProcessNumberListByOaIds");
        assertThat(read(body.get()).path("requestIdList")).hasSize(1);
    }

    @Test
    void readsTheAuthoritativeArchivedStateFromTheOaWorkflowService() {
        OaApprovalClient.OaWorkflowStatus status = client.workflowStatus("5244674", 1163L);

        assertThat(status.requestId()).isEqualTo("5244674");
        assertThat(status.currentNodeName()).isEqualTo("04.结束");
        assertThat(status.currentNodeId()).isEqualTo("5354");
        assertThat(status.statusText()).isEqualTo("03.固定资产管理员 至 04.结束");
        assertThat(status.lastOperateTime()).isEqualTo("2026-11-27 16:15:24");
        assertThat(status.lastOperateType()).isEqualTo("批准");
        assertThat(status.lastOperatorName()).isEqualTo("袁其博");
        assertThat(status.archived()).isTrue();
        assertThat(status.approved()).isTrue();
        assertThat(status.rejected()).isFalse();
        assertThat(body.get()).contains("<web:in0>5244674</web:in0><web:in1>1163</web:in1>");
    }

    @Test
    void surfacesAnUnauthorizedProcessNumberLookupAsAFailure() {
        failProcessNumbers.set(true);

        assertThatThrownBy(() -> client.processNumbers(List.of("5235954")))
            .isInstanceOf(OaApprovalClient.OaApprovalException.class)
            .hasMessageContaining("HTTP 401");
    }

    @Test
    void fallsBackToTheOaEndpointWhenTheGatewayRejectsTheProcessNumberLookup() {
        failProcessNumbers.set(true);
        OaApprovalProperties properties = new OaApprovalProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setProcessNumberUrl("http://127.0.0.1:" + server.getAddress().getPort()
            + "/api/access/workflow4/getProcessNumber");
        properties.setRequestTimeout(Duration.ofSeconds(5));
        OaApprovalClient withFallback = new OaApprovalClient(properties, mapper);

        Map<String, String> numbers = withFallback.processNumbers(List.of("5235954"));

        assertThat(numbers).containsEntry("5235954", "Access-gz-00120261026004");
        assertThat(query.get()).isEqualTo("requestId=5235954");
    }

    @Test
    void skipsTheFallbackWhenTheOaEndpointIsNotConfigured() {
        failProcessNumbers.set(true);

        assertThatThrownBy(() -> client.processNumbers(List.of("5235954")))
            .isInstanceOf(OaApprovalClient.OaApprovalException.class)
            .hasMessageContaining("HTTP 401");
    }

    private void handle(HttpExchange exchange) throws IOException {
        path.set(exchange.getRequestURI().getPath());
        query.set(exchange.getRequestURI().getQuery() == null ? "" : exchange.getRequestURI().getQuery());
        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        contentType.set(String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")));
        token.set(String.valueOf(exchange.getRequestHeaders().getFirst("token")));
        tokenHeaderPresent.set(exchange.getRequestHeaders().getFirst("token") != null);
        String currentPath = path.get();
        if ("/oaApproval/getOaUserInfo".equals(currentPath) && failUserLookup.get()) {
            respond(exchange, 200, "{\"code\":9001,\"msg\":\"登入失效\",\"success\":false}");
        } else if ("/oaApproval/getOaUserInfo".equals(currentPath)) {
            respond(exchange, 200, "{\"code\":0,\"msg\":\"ok\",\"data\":{\"id\":\"1437\","
                + "\"workcode\":\"AG02101\",\"departmentid\":\"39\",\"name\":\"王振普\"},\"success\":true}");
        } else if ("/createProcessWithDetailTable".equals(currentPath)) {
            respond(exchange, 200, invalidRequestId.get()
                ? "{\"code\":0,\"msg\":\"创建oa审批流程成功 , 对应审批实例id已返回\",\"data\":\"-4\",\"success\":true}"
                : "{\"code\":0,\"msg\":\"ok\",\"data\":\"5235999\",\"success\":true}");
        } else if ("/getOaMessageApprovalRecordByRequestId".equals(currentPath)) {
            respond(exchange, 200, "{\"code\":0,\"data\":{\"id\":4295443,\"requestId\":\"5235954\","
                + "\"oaStatus\":1,\"createId\":1437,\"workFlowId\":\"602\",\"createTime\":1792993869,"
                + "\"updateTime\":1792993869,\"messageJson\":\"{}\"},\"success\":true}");
        } else if ("/getProcessOperatorListByOaIds".equals(currentPath)) {
            respond(exchange, 200, "{\"code\":0,\"data\":[{\"requestId\":5235954,"
                + "\"userName\":\"王振普\"}],\"success\":true}");
        } else if ("/getProcessNumberListByOaIds".equals(currentPath) && failProcessNumbers.get()) {
            respond(exchange, 401, "{\"code\":9001,\"msg\":\"token不能为空\",\"success\":false}");
        } else if ("/getProcessNumberListByOaIds".equals(currentPath)) {
            respond(exchange, 200, "{\"code\":0,\"data\":[{\"requestId\":5235954,"
                + "\"requestMark\":\"Access-gz-001\"}],\"success\":true}");
        } else if ("/services/WorkflowService".equals(currentPath)) {
            respond(exchange, 200, "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " xmlns:ns1=\"webservices.services.weaver.com.cn\">"
                + "<soap:Body><ns1:getWorkflowRequestResponse><ns1:out>"
                + "<requestId xmlns=\"http://webservices.workflow.weaver\">5244674</requestId>"
                + "<currentNodeId xmlns=\"http://webservices.workflow.weaver\">5354</currentNodeId>"
                + "<currentNodeName xmlns=\"http://webservices.workflow.weaver\">04.结束</currentNodeName>"
                + "<status xmlns=\"http://webservices.workflow.weaver\">03.固定资产管理员 至 04.结束</status>"
                + "<lastOperateTime xmlns=\"http://webservices.workflow.weaver\">2026-11-27 16:15:24</lastOperateTime>"
                + "<lastOperatorName xmlns=\"http://webservices.workflow.weaver\"></lastOperatorName>"
                + "<workflowRequestLogs><WorkflowRequestLog>"
                + "<operateDate xmlns=\"http://webservices.workflow.weaver\">2026-11-27</operateDate>"
                + "<operateTime xmlns=\"http://webservices.workflow.weaver\">16:15:24</operateTime>"
                + "<operateType xmlns=\"http://webservices.workflow.weaver\">批准</operateType>"
                + "<operatorName xmlns=\"http://webservices.workflow.weaver\">袁其博</operatorName>"
                + "<nodeName xmlns=\"http://webservices.workflow.weaver\">03.固定资产管理员</nodeName>"
                + "</WorkflowRequestLog></workflowRequestLogs>"
                + "</ns1:out></ns1:getWorkflowRequestResponse></soap:Body></soap:Envelope>");
        } else if ("/api/access/workflow4/getProcessNumber".equals(currentPath)
            && String.valueOf(exchange.getRequestHeaders().getFirst("Accept")).contains("application/json")) {
            respond(exchange, 406, "");
        } else if ("/api/access/workflow4/getProcessNumber".equals(currentPath)) {
            respond(exchange, 200, "{\"requestMark\":\"Access-gz-00120261026004\","
                + "\"message\":\"流程编号获取成功\",\"isSuccess\":\"0\"}");
        } else {
            respond(exchange, 404, "{\"code\":404,\"msg\":\"not found\",\"success\":false}");
        }
    }

    private void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] value = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, value.length);
        exchange.getResponseBody().write(value);
        exchange.close();
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }
}
