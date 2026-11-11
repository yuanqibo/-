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
import team.acg.access.assets.approval.OaApprovalClient;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.ecp.EcpDirectoryUserService;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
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

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:disposal-oa-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "asset-portal.oa-approval.enabled=true",
    "asset-portal.oa-approval.reconciliation-delay-ms=3600000",
    "asset-portal.oa-approval.reconciliation-interval-ms=3600000"
})
class AssetDisposalOaEndToEndTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpServer OA_SERVER;
    private static final int OA_PORT;
    private static final AtomicInteger OA_STATUS = new AtomicInteger(0);
    private static final AtomicReference<String> CREATE_BODY = new AtomicReference<>("");

    static {
        try {
            OA_SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            OA_PORT = OA_SERVER.getAddress().getPort();
            OA_SERVER.createContext("/", AssetDisposalOaEndToEndTest::handleOaRequest);
            OA_SERVER.start();
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired AssetDisposalOaReconciliationScheduler scheduler;
    @MockitoBean RequestIdentityService identityService;
    @MockitoBean EcpDirectoryUserService directoryUsers;

    private final RequestIdentityService.Identity identity = new RequestIdentityService.Identity(
        "王振普", "wangzhenpu", "subject-1", "directory-1", "tenant-1", "研发部", "示例公司",
        Set.of("dept-1"), "admin", Set.of("asset:disposal:view", "asset:disposal:create",
            "asset:disposal:complete", "asset:disposal:cancel"), "wangzhenpu@example.com");

    @DynamicPropertySource
    static void oaProperties(DynamicPropertyRegistry registry) {
        registry.add("asset-portal.oa-approval.base-url", () -> "http://127.0.0.1:" + OA_PORT);
    }

    @AfterAll
    static void stopOaServer() {
        OA_SERVER.stop(0);
    }

    @BeforeEach
    void setUp() throws Exception {
        reset(identityService, directoryUsers);
        jdbc.update("DELETE FROM asset_disposal_record");
        jdbc.update("DELETE FROM asset_record");
        OA_STATUS.set(0);
        CREATE_BODY.set("");
        when(identityService.current(any(HttpServletRequest.class))).thenReturn(Optional.of(identity));
        when(identityService.trustedName(any(HttpServletRequest.class), any())).thenReturn(identity.name());
        when(directoryUsers.requireBySubject("directory-1")).thenReturn(
            new EcpDirectoryUserService.DirectoryParty("directory-1", "王振普", "dept-1", "研发部",
                "company-1", "示例公司", "AG02101", "wangzhenpu@example.com"));
        insertAsset("D-OA-1", "测试电脑", "IT-1028-1");
    }

    @Test
    void submitsTheDisposalFormAndCompletesItAfterOaApproval() throws Exception {
        ObjectNode created = createDisposal();
        JsonNode payload = JSON.readTree(CREATE_BODY.get());

        assertThat(payload.path("workflowId").asLong()).isEqualTo(1028L);
        JsonNode table = payload.path("detailData").path("root").get(0);
        assertThat(table.path("tableDBName").asText()).isEqualTo("formtable_main_40_dt1");

        Map<String, JsonNode> main = fields(payload.path("mainData").path("root"));
        assertThat(main).containsKeys("czzt", "zclx", "sqr", "gh", "sqrq", "bm", "lcbh", "sqsy", "yzczjz", "zjzcjz");
        assertThat(main).doesNotContainKey("gw");
        assertThat(main.get("czzt").path("fieldValue").asText()).isEqualTo("示例公司");
        assertThat(main.get("zclx").path("fieldValue").asText()).isEqualTo("2");
        assertThat(main.get("sqr").path("fieldValue").asText()).isEqualTo("2970");
        assertThat(main.get("gh").path("fieldValue").asText()).isEqualTo("AG02101");
        assertThat(main.get("bm").path("fieldValue").asText()).isEqualTo("1178");
        assertThat(main.get("yzczjz").path("fieldValue").asText()).isEqualTo("1999.50");

        Map<String, JsonNode> detail = fields(table.path("workflowRequestTableRecords").get(0));
        assertThat(detail).containsKeys("bfzcmc", "bz", "zcbh", "zcmc", "dj", "zjfy", "sl");
        assertThat(detail.get("bfzcmc").path("fieldValue").asText()).isEqualTo("测试电脑");
        assertThat(detail.get("zcbh").path("fieldValue").asText()).isEqualTo("IT-1028-1");
        assertThat(detail.get("zcmc").path("fieldValue").asText()).isEqualTo("IT-1028-1");
        assertThat(detail.get("dj").path("fieldValue").asText()).isEqualTo("1999.50");
        assertThat(detail.get("zjfy").path("fieldValue").asText()).isEqualTo("0");
        assertThat(detail.get("sl").path("fieldValue").asText()).isEqualTo("1");
        assertThat(detail.get("bz").path("fieldValue").asText()).contains("申请时状态：空闲");

        JsonNode submitted = findDisposal(created.path("item").path("id").asText());
        assertThat(submitted.path("approvalProvider").asText()).isEqualTo("OA");
        assertThat(submitted.path("approvalNo").asText()).isEqualTo("6001028");
        assertThat(submitted.path("oaStatus").asInt()).isZero();
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("处置中");

        OA_STATUS.set(1);
        scheduler.reconcilePendingDisposals();

        JsonNode approved = findDisposal(created.path("item").path("id").asText());
        assertThat(approved.path("oaStatus").asInt()).isEqualTo(1);
        assertThat(approved.path("approvalStatus").asText()).isEqualTo("APPROVED");
        assertThat(approved.path("status").asText()).isEqualTo("已处置");
        assertThat(approved.path("assets").get(0).path("status").asText()).isEqualTo("已处置");
        assertThat(approved.path("oaProcessNumber").asText()).isEqualTo("access-xz-test");
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("已处置");
    }

    @Test
    void restoresTheAssetAfterOaRejection() throws Exception {
        ObjectNode created = createDisposal();
        OA_STATUS.set(2);
        scheduler.reconcilePendingDisposals();

        JsonNode rejected = findDisposal(created.path("item").path("id").asText());
        assertThat(rejected.path("oaStatus").asInt()).isEqualTo(2);
        assertThat(rejected.path("approvalStatus").asText()).isEqualTo("REJECTED");
        assertThat(rejected.path("status").asText()).isEqualTo("已取消");
        assertThat(rejected.path("assets").get(0).path("status").asText()).isEqualTo("已取消");
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("空闲");
    }

    @Test
    void syncsTheOaRejectionFromTheDisposalDetail() throws Exception {
        ObjectNode created = createDisposal();
        String disposalId = created.path("item").path("id").asText();
        OA_STATUS.set(2);

        String response = mvc.perform(post("/api/asset-disposals/{id}/sync", disposalId))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        JsonNode rejected = findDisposal(disposalId);
        assertThat(mapper.readTree(response).path("items").isArray()).isTrue();
        assertThat(rejected.path("oaStatus").asInt()).isEqualTo(2);
        assertThat(rejected.path("approvalStatus").asText()).isEqualTo("REJECTED");
        assertThat(rejected.path("status").asText()).isEqualTo("已取消");
        assertThat(rejected.path("assets").get(0).path("status").asText()).isEqualTo("已取消");
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("空闲");
    }

    @Test
    void recordsTheOriginalAssetStatusOnTheDisposalLine() throws Exception {
        ObjectNode created = createDisposal();

        JsonNode line = findDisposal(created.path("item").path("id").asText()).path("assets").get(0);
        assertThat(line.path("previousStatus").asText()).isEqualTo("空闲");
        assertThat(line.path("disposalPreviousStatus").asText()).isEqualTo("空闲");
    }

    @Test
    void doesNotReleaseWhileOaStillReportsPending() throws Exception {
        ObjectNode created = createDisposal();

        scheduler.reconcilePendingDisposals();

        JsonNode pending = findDisposal(created.path("item").path("id").asText());
        assertThat(pending.path("approvalStatus").asText()).isEqualTo("PENDING");
        assertThat(pending.path("oaStatus").asInt()).isZero();
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("处置中");
    }

    @Test
    void releasesTheAssetAfterExplicitOaReturnConfirmation() throws Exception {
        ObjectNode created = createDisposal();
        String disposalId = created.path("item").path("id").asText();

        String response = mvc.perform(post("/api/asset-disposals/{id}/confirm-return", disposalId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"OA 已退回\"}"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();

        JsonNode released = findDisposal(disposalId);
        assertThat(mapper.readTree(response).path("items").isArray()).isTrue();
        assertThat(released.path("oaStatus").asInt()).isZero();
        assertThat(released.path("approvalStatus").asText()).isEqualTo("RETURNED");
        assertThat(released.path("status").asText()).isEqualTo("已取消");
        assertThat(released.path("assets").get(0).path("status").asText()).isEqualTo("已取消");
        assertThat(released.path("releasedAt").asText()).isNotBlank();
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("空闲");
        assertThat(asset("D-OA-1").path("disposalId").asText()).isEmpty();

        scheduler.reconcilePendingDisposals();
        JsonNode afterReconcile = findDisposal(disposalId);
        assertThat(afterReconcile.path("approvalStatus").asText()).isEqualTo("RETURNED");
        assertThat(afterReconcile.path("oaStatus").asInt()).isZero();
        assertThat(asset("D-OA-1").path("status").asText()).isEqualTo("空闲");

        mvc.perform(post("/api/asset-disposals/{id}/confirm-return", disposalId)
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isBadRequest());
    }

    private ObjectNode createDisposal() throws Exception {
        ObjectNode command = mapper.createObjectNode();
        command.put("disposalType", "报废");
        command.put("company", "示例公司");
        command.put("operator", "王振普");
        command.put("amount", 1999.5);
        command.put("fee", 0);
        command.put("description", "测试处置 OA 接入");
        command.putArray("assetIds").add("D-OA-1");
        String response = mvc.perform(post("/api/asset-disposals")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(command)))
            .andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return (ObjectNode) mapper.readTree(response);
    }

    private JsonNode findDisposal(String id) throws Exception {
        String response = mvc.perform(get("/api/asset-disposals"))
            .andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        for (JsonNode item : mapper.readTree(response).path("items")) {
            if (id.equals(item.path("id").asText())) return item;
        }
        throw new AssertionError("Disposal was not returned: " + id);
    }

    private JsonNode asset(String assetId) throws Exception {
        String document = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, assetId);
        return mapper.readTree(document);
    }

    private void insertAsset(String id, String name, String assetCode) throws Exception {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("name", name);
        asset.put("assetCode", assetCode);
        asset.put("category", "笔记本电脑");
        asset.put("brand", "Lenovo");
        asset.put("model", "ThinkPad");
        asset.put("sn", "SN-" + id);
        asset.put("price", 1999.5);
        asset.put("location", "杭州公司");
        asset.put("status", "空闲");
        asset.put("owner", "未分配");
        asset.put("ownerSubject", "");
        asset.put("ownerCompany", "示例公司");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", mapper.writeValueAsString(asset), 1L, Timestamp.from(Instant.now()));
    }

    private Map<String, JsonNode> fields(JsonNode array) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        for (JsonNode field : array) result.put(field.path("fieldName").asText(), field);
        return result;
    }

    private static void handleOaRequest(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String response;
        if (OaApprovalClient.USER_INFO_PATH.equals(path)) {
            response = "{\"code\":0,\"msg\":\"ok\",\"data\":{\"id\":\"2970\","
                + "\"workcode\":\"AG02101\",\"departmentid\":\"1178\",\"name\":\"王振普\"},\"success\":true}";
        } else if (OaApprovalClient.CREATE_WITH_DETAIL_PATH.equals(path)) {
            CREATE_BODY.set(body);
            response = "{\"code\":0,\"msg\":\"ok\",\"data\":\"6001028\",\"success\":true}";
        } else if (OaApprovalClient.STATUS_PATH.equals(path)) {
            String query = exchange.getRequestURI().getQuery();
            String requestId = query == null ? "" : query.substring(query.indexOf('=') + 1);
            response = "{\"code\":0,\"data\":{\"id\":4295443,\"requestId\":\"" + requestId
                + "\",\"oaStatus\":" + OA_STATUS.get() + ",\"createId\":2970,\"workFlowId\":\"1028\","
                + "\"createTime\":1792993869,\"updateTime\":1792993869,\"messageJson\":\"{}\"},"
                + "\"success\":true}";
        } else if (OaApprovalClient.CURRENT_OPERATORS_PATH.equals(path)) {
            response = "{\"code\":0,\"data\":[{\"requestId\":6001028,\"userName\":\"王振普\"}],\"success\":true}";
        } else if (OaApprovalClient.PROCESS_NUMBERS_PATH.equals(path)) {
            response = "{\"code\":0,\"data\":[{\"requestId\":6001028,\"requestMark\":\"access-xz-test\"}],\"success\":true}";
        } else {
            respond(exchange, 404, "{\"code\":404,\"msg\":\"not found\",\"success\":false}");
            return;
        }
        respond(exchange, 200, response);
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
