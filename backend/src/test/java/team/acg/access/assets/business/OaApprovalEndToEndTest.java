package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import team.acg.access.assets.approval.OaApprovalReconciliationScheduler;
import team.acg.access.assets.approval.OaApprovalClient;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Exercises the full asset-receive path against a local OA stub: submit the
 * detail form, poll the OA status as the scheduler does, and read the same
 * fields the approval page renders.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:oa-e2e-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "asset-portal.oa-approval.enabled=true",
    "asset-portal.oa-approval.reconciliation-delay-ms=3600000",
    "asset-portal.oa-approval.reconciliation-interval-ms=3600000"
})
class OaApprovalEndToEndTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpServer OA_SERVER;
    private static final int OA_PORT;
    private static final AtomicInteger OA_STATUS = new AtomicInteger(0);
    private static final AtomicReference<String> CREATE_BODY = new AtomicReference<>("");
    private static final AtomicReference<String> STATUS_REQUEST_ID = new AtomicReference<>("");

    static {
        try {
            OA_SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            OA_PORT = OA_SERVER.getAddress().getPort();
            OA_SERVER.createContext("/", OaApprovalEndToEndTest::handleOaRequest);
            OA_SERVER.start();
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired OaApprovalReconciliationScheduler scheduler;
    @MockitoBean RequestIdentityService identityService;
    @MockitoBean EcpDirectoryUserService directoryUsers;

    private final RequestIdentityService.Identity identity = new RequestIdentityService.Identity(
        "王振普", "wangzhenpu", "subject-1", "directory-1", "tenant-1", "研发部", "示例公司",
        Set.of("dept-1"), "admin", Set.of("asset:request:create", "asset:request:review", "asset:request:view"),
        "wangzhenpu@example.com");

    @DynamicPropertySource
    static void oaProperties(DynamicPropertyRegistry registry) {
        registry.add("asset-portal.oa-approval.base-url",
            () -> "http://127.0.0.1:" + OA_PORT);
        registry.add("asset-portal.oa-approval.workflow-service-url",
            () -> "http://127.0.0.1:" + OA_PORT + "/services/WorkflowService");
    }

    @AfterAll
    static void stopOaServer() {
        OA_SERVER.stop(0);
    }

    @BeforeEach
    void setUp() throws Exception {
        reset(identityService, directoryUsers);
        jdbc.update("DELETE FROM approval_request_record");
        jdbc.update("DELETE FROM asset_record");
        OA_STATUS.set(0);
        CREATE_BODY.set("");
        STATUS_REQUEST_ID.set("");
        when(identityService.current(any(HttpServletRequest.class))).thenReturn(Optional.of(identity));
        when(identityService.trustedName(any(HttpServletRequest.class), any())).thenReturn(identity.name());
        when(directoryUsers.requireBySubject("directory-1")).thenReturn(new EcpDirectoryUserService.DirectoryParty(
            "directory-1", "王振普", "dept-1", "研发部", "company-1", "示例公司",
            "AG02101", "wangzhenpu@example.com"));
        insertAsset("A-OA-1", "MacBook Pro 14", "IT-0001", "Apple", "M4 Pro");
        insertAsset("A-OA-2", "显示器", "IT-0002", "Dell", "U2723QE");
    }

    @Test
    void submitsDetailRowsAndExposesOaStatusAndCurrentOperator() throws Exception {
        String requestId = createRequest();

        JsonNode payload = JSON.readTree(CREATE_BODY.get());
        assertThat(payload.path("workflowId").asLong()).isEqualTo(602L);
        assertThat(payload.path("detailData").isObject()).isTrue();
        JsonNode table = payload.path("detailData").path("root").get(0);
        assertThat(table.path("tableDBName").asText()).isEqualTo("formtable_main_38_dt1");
        JsonNode rows = table.path("workflowRequestTableRecords");
        assertThat(rows).hasSize(2);
        assertThat(fields(rows.get(0)).get("zcbh").path("fieldValue").asText()).isEqualTo("IT-0001");
        assertThat(fields(rows.get(0)).get("zcmc").path("fieldValue").asText()).isEqualTo("IT-0001");
        assertThat(fields(rows.get(0)).get("sl").path("fieldValue").asText()).isEqualTo("1");
        assertThat(fields(rows.get(1)).get("zcbh").path("fieldValue").asText()).isEqualTo("IT-0002");

        JsonNode beforePoll = findRequest(requestId);
        assertThat(beforePoll.path("approvalProvider").asText()).isEqualTo("OA");
        assertThat(beforePoll.path("approvalNo").asText()).isEqualTo("5235999");
        assertThat(beforePoll.path("submitStatus").asText()).isEqualTo("SUBMITTED");
        assertThat(beforePoll.path("currentNode").asText()).isEqualTo("OA审批中");
        assertThat(beforePoll.path("oaCurrentOperators")).isEmpty();

        scheduler.reconcilePendingRequests();

        JsonNode afterPoll = findRequest(requestId);
        assertThat(STATUS_REQUEST_ID.get()).isEqualTo("5235999");
        assertThat(afterPoll.path("oaStatus").asInt()).isZero();
        assertThat(afterPoll.path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(afterPoll.path("oaCurrentOperators").get(0).asText()).isEqualTo("王振普");
        assertThat(afterPoll.path("oaProcessNumber").asText()).isEqualTo("Access-gz-001");
        assertThat(afterPoll.path("oaRecordId").asLong()).isEqualTo(4295443L);
        assertThat(afterPoll.path("oaCreatedAt").asText()).startsWith("2026-10-26T");
        assertThat(afterPoll.path("oaSyncedAt").asText()).isNotBlank();
        assertThat(afterPoll.path("currentNode").asText()).isEqualTo("OA审批中");
    }

    @Test
    void executesTheAssetOnlyAfterOaReportsApproved() throws Exception {
        String requestId = createRequest();
        OA_STATUS.set(1);

        scheduler.reconcilePendingRequests();

        JsonNode item = findRequest(requestId);
        assertThat(item.path("oaStatus").asInt()).isEqualTo(1);
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.path("status").asText()).isEqualTo("已完成");
        JsonNode asset = asset("A-OA-1");
        assertThat(asset.path("status").asText()).isEqualTo("领用");
        assertThat(asset.path("owner").asText()).isEqualTo("王振普");
        assertThat(asset.path("ownerSubject").asText()).isEqualTo("directory-1");
    }

    @Test
    void confirmsAnArchivedOaProcessEvenWhenTheGatewayStillReportsPending() throws Exception {
        String requestId = createRequest();
        OA_STATUS.set(0);

        mvc.perform(post("/api/business-data/requests/{id}/oa-confirm", requestId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"approve\",\"reason\":\"OA 流程已归档\"}"))
            .andExpect(status().isOk());

        JsonNode item = findRequest(requestId);
        assertThat(item.path("oaStatus").asInt()).isEqualTo(1);
        assertThat(item.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(item.path("executionStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.path("status").asText()).isEqualTo("已完成");
        assertThat(item.path("oaManualConfirmedBy").asText()).isEqualTo("王振普");
        assertThat(asset("A-OA-1").path("status").asText()).isEqualTo("领用");
        assertThat(asset("A-OA-1").path("owner").asText()).isEqualTo("王振普");

        scheduler.reconcilePendingRequests();
        assertThat(findRequest(requestId).path("status").asText()).isEqualTo("已完成");
    }

    private String createRequest() throws Exception {
        ObjectNode request = mapper.createObjectNode();
        request.put("type", "资产领用");
        request.put("applicant", "王振普");
        request.put("asset", "MacBook Pro 14、显示器");
        request.put("reason", "研发测试用机");
        ObjectNode details = request.putObject("details");
        details.putArray("assetIds").add("A-OA-1").add("A-OA-2");
        details.put("receiveType", "个人领用");
        details.put("receiveLocation", "杭州公司 / 19幢1楼");
        details.put("receiveDate", "2026-10-30");

        String response = mvc.perform(post("/api/business-data/requests")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(request)))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).path("item").path("id").asText();
    }

    private JsonNode findRequest(String requestId) throws Exception {
        String response = mvc.perform(get("/api/business-data"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        for (JsonNode item : mapper.readTree(response).path("values").path("requests")) {
            if (requestId.equals(item.path("id").asText())) return item;
        }
        throw new AssertionError("Request was not returned: " + requestId);
    }

    private JsonNode asset(String assetId) throws Exception {
        String document = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, assetId);
        return mapper.readTree(document);
    }

    private void insertAsset(String id, String name, String assetCode, String brand, String model) throws Exception {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("name", name);
        asset.put("assetCode", assetCode);
        asset.put("brand", brand);
        asset.put("model", model);
        asset.put("category", "笔记本电脑");
        asset.put("sn", "SN-" + id);
        asset.put("status", "空闲");
        asset.put("owner", "未分配");
        asset.put("ownerSubject", "");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", mapper.writeValueAsString(asset), 1L, Timestamp.from(Instant.now()));
    }

    private java.util.Map<String, JsonNode> fields(JsonNode array) {
        var result = new java.util.LinkedHashMap<String, JsonNode>();
        for (JsonNode field : array) result.put(field.path("fieldName").asText(), field);
        return result;
    }

    private static void handleOaRequest(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String response;
        if (OaApprovalClient.USER_INFO_PATH.equals(path)) {
            response = "{\"code\":0,\"msg\":\"ok\",\"data\":{\"id\":\"1437\","
                + "\"workcode\":\"AG02101\",\"departmentid\":\"39\",\"name\":\"王振普\"},\"success\":true}";
        } else if (OaApprovalClient.CREATE_WITH_DETAIL_PATH.equals(path)) {
            CREATE_BODY.set(body);
            response = "{\"code\":0,\"msg\":\"ok\",\"data\":\"5235999\",\"success\":true}";
        } else if (OaApprovalClient.STATUS_PATH.equals(path)) {
            String query = exchange.getRequestURI().getQuery();
            String requestId = query == null ? "" : query.substring(query.indexOf('=') + 1);
            STATUS_REQUEST_ID.set(requestId);
            response = "{\"code\":0,\"data\":{\"id\":4295443,\"requestId\":\"" + requestId + "\",\"oaStatus\":"
                + OA_STATUS.get() + ",\"createId\":1437,\"workFlowId\":\"602\",\"createTime\":1792993869,"
                + "\"updateTime\":1792993869,\"messageJson\":\"{}\"},"
                + "\"success\":true}";
        } else if (OaApprovalClient.CURRENT_OPERATORS_PATH.equals(path)) {
            response = "{\"code\":0,\"data\":[{\"requestId\":5235999,\"userName\":\"王振普\"}],\"success\":true}";
        } else if (OaApprovalClient.PROCESS_NUMBERS_PATH.equals(path)) {
            response = "{\"code\":0,\"data\":[{\"requestId\":5235999,"
                + "\"requestMark\":\"Access-gz-001\"}],\"success\":true}";
        } else if ("/services/WorkflowService".equals(path)) {
            response = workflowResponse();
        } else {
            respond(exchange, 404, "{\"code\":404,\"msg\":\"not found\",\"success\":false}");
            return;
        }
        respond(exchange, 200, response);
    }

    private static String workflowResponse() {
        int status = OA_STATUS.get();
        String node = status == 0 ? "03.固定资产管理员" : "04.结束";
        String statusText = status == 0 ? "02.直接上级 至 03.固定资产管理员" : "03.固定资产管理员 至 04.结束";
        String operateType = status == 1 ? "批准" : status == 2 ? "退回" : "转办";
        String operateTime = status == 0 ? "2026-10-30 10:00:00" : "2026-10-30 11:00:00";
        return "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\""
            + " xmlns:ns1=\"webservices.services.weaver.com.cn\"><soap:Body>"
            + "<ns1:getWorkflowRequestResponse><ns1:out>"
            + "<requestId xmlns=\"http://webservices.workflow.weaver\">5235999</requestId>"
            + "<currentNodeId xmlns=\"http://webservices.workflow.weaver\">5354</currentNodeId>"
            + "<currentNodeName xmlns=\"http://webservices.workflow.weaver\">" + node + "</currentNodeName>"
            + "<status xmlns=\"http://webservices.workflow.weaver\">" + statusText + "</status>"
            + "<lastOperateTime xmlns=\"http://webservices.workflow.weaver\">" + operateTime + "</lastOperateTime>"
            + "<lastOperatorName xmlns=\"http://webservices.workflow.weaver\">袁其博</lastOperatorName>"
            + "<workflowRequestLogs><WorkflowRequestLog>"
            + "<operateDate xmlns=\"http://webservices.workflow.weaver\">2026-10-30</operateDate>"
            + "<operateTime xmlns=\"http://webservices.workflow.weaver\">11:00:00</operateTime>"
            + "<operateType xmlns=\"http://webservices.workflow.weaver\">" + operateType + "</operateType>"
            + "<operatorName xmlns=\"http://webservices.workflow.weaver\">袁其博</operatorName>"
            + "<nodeName xmlns=\"http://webservices.workflow.weaver\">" + node + "</nodeName>"
            + "</WorkflowRequestLog></workflowRequestLogs>"
            + "</ns1:out></ns1:getWorkflowRequestResponse></soap:Body></soap:Envelope>";
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
