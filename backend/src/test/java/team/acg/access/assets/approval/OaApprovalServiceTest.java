package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OaApprovalServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private OaApprovalProperties properties;
    private OaApprovalClient client;
    private AssetService assetService;
    private OaApprovalService service;

    @BeforeEach
    void setUp() {
        properties = new OaApprovalProperties();
        properties.setEnabled(true);
        properties.setWorkflowId(602);
        properties.setDetailTable("formtable_main_38_dt1");
        client = mock(OaApprovalClient.class);
        assetService = mock(AssetService.class);
        service = new OaApprovalService(properties, client, assetService, mapper,
            List.of(new AssetReceiveOaFormMapper("https://assets.example")));
    }

    @Test
    void mapsAssetReceiveRequestToMainTableAndOneDetailRowPerAsset() {
        when(client.resolveUser("AG02101")).thenReturn(
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"));
        when(client.createProcessWithDetailTable(any())).thenReturn("5235999");
        JsonNode second = mapper.createObjectNode()
            .put("id", "asset-2").put("name", "显示器").put("assetCode", "IT-002")
            .put("brand", "Dell").put("model", "U2723QE").put("category", "显示设备")
            .put("sn", "SN-2").put("status", "空闲").put("assetTag", "TAG-2");
        JsonNode first = mapper.createObjectNode()
            .put("id", "asset-1").put("name", "MacBook Pro 14").put("assetCode", "")
            .put("legacyAssetCode", "LEGACY-001").put("brand", "Apple").put("model", "M4 Pro")
            .put("category", "笔记本").put("sn", "SN-1").put("status", "空闲");
        when(assetService.findByIds(anyCollection())).thenReturn(List.of(second, first));

        OaApprovalService.StartResult result = service.start(request(), identity());

        assertThat(result.requestId()).isEqualTo("5235999");
        var captor = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).createProcessWithDetailTable(captor.capture());
        ObjectNode payload = captor.getValue();
        assertThat(payload.path("workflowId").asLong()).isEqualTo(602L);
        assertThat(payload.path("detailData").isObject()).isTrue();
        assertThat(payload.path("detailData").isTextual()).isFalse();

        Map<String, JsonNode> main = fields(payload.path("mainData").path("root"));
        assertThat(main.get("sqr").path("fieldValue").asText()).isEqualTo("1437");
        assertThat(main.get("sqr").path("typeIsNumber").asBoolean()).isTrue();
        assertThat(main.get("gh").path("fieldValue").asText()).isEqualTo("AG02101");
        assertThat(main.get("bm").path("fieldValue").asText()).isEqualTo("39");
        assertThat(main.get("bm").path("typeIsNumber").asBoolean()).isTrue();
        assertThat(main.get("gdzclx").path("fieldValue").asText()).isEqualTo("2");
        assertThat(main.get("lyzcmc").path("fieldValue").asText()).isEqualTo("共 2 项，见明细");
        assertThat(main.get("sqrq").path("fieldValue").asText()).isEqualTo("2026-10-20");
        assertThat(main.get("sqsy").path("fieldValue").asText())
            .contains("研发测试用机").contains("申请单号：REQ-OA-1")
            .contains("领用数量：2 项").contains("领用日期：2026-10-26")
            .contains("领用位置：上海办公室").contains("https://assets.example/?approvalRequest=REQ-OA-1");
        assertThat(main).doesNotContainKeys("gw", "zj", "zllx", "sfgwxy", "sfykc", "sfzybzn");

        JsonNode detailRoot = payload.path("detailData").path("root");
        assertThat(detailRoot).hasSize(1);
        assertThat(detailRoot.get(0).path("tableDBName").asText())
            .isEqualTo("formtable_main_38_dt1");
        JsonNode rows = detailRoot.get(0).path("workflowRequestTableRecords");
        assertThat(rows).hasSize(2);
        Map<String, JsonNode> firstRow = fields(rows.get(0));
        assertThat(firstRow.get("zcmc").path("fieldValue").asText()).isEqualTo("MacBook Pro 14");
        assertThat(firstRow.get("zcbh").path("fieldValue").asText()).isEqualTo("LEGACY-001");
        assertThat(firstRow.get("ggxh").path("fieldValue").asText()).isEqualTo("Apple M4 Pro");
        assertThat(firstRow.get("cfdd").path("fieldValue").asText()).isEqualTo("上海办公室");
        assertThat(firstRow.get("bz").path("fieldValue").asText())
            .contains("分类：笔记本").contains("序列号：SN-1");
        assertThat(firstRow.get("syr").path("typeIsNumber").asBoolean()).isTrue();
        assertThat(firstRow.get("sl").path("fieldValue").asText()).isEqualTo("1");
        assertThat(fields(rows.get(1)).get("zcmc").path("fieldValue").asText()).isEqualTo("显示器");
    }

    @Test
    void rejectsAnAssetWithoutAnyAssetCode() {
        when(client.resolveUser("AG02101")).thenReturn(
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"));
        when(assetService.findByIds(anyCollection())).thenReturn(List.of(
            mapper.createObjectNode().put("id", "asset-1").put("name", "无编码资产"),
            mapper.createObjectNode().put("id", "asset-2").put("name", "显示器")));

        assertThatThrownBy(() -> service.start(request(), identity()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("资产缺少资产编码");
    }

    @Test
    void requiresTheApplicantEmployeeCode() {
        ObjectNode request = request();
        request.remove("applicantEmployeeCode");

        assertThatThrownBy(() -> service.start(request, identity()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("缺少工号");
    }

    @Test
    void onlySupportsAssetReceiveInThisPhase() {
        assertThat(service.supports("资产领用")).isTrue();
        assertThat(service.supports("资产借用")).isFalse();
    }

    @Test
    void usesTheWorkflowConfiguredForEachRequestType() {
        OaApprovalProperties perFlow = new OaApprovalProperties();
        perFlow.setEnabled(true);
        perFlow.setWorkflows(List.of(
            new OaApprovalProperties.Workflow("资产借用", 701, "formtable_main_99_dt1")));
        OaApprovalFormMapper borrowMapper = new OaApprovalFormMapper() {
            @Override
            public boolean supports(String requestType) {
                return "资产借用".equals(requestType);
            }

            @Override
            public OaApprovalForm map(ObjectNode request, RequestIdentityService.Identity identity,
                                      OaApprovalClient.OaUser oaUser, List<JsonNode> assets) {
                return new OaApprovalForm("固定资产借用申请", List.of(
                    new OaApprovalForm.OaField("sqr", oaUser.id(), true)),
                    List.of(List.of(new OaApprovalForm.OaField("zcbh", "A-1", false))));
            }
        };
        OaApprovalService perFlowService = new OaApprovalService(perFlow, client, assetService, mapper,
            List.of(borrowMapper));
        when(client.resolveUser("AG02101")).thenReturn(
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"));
        when(client.createProcessWithDetailTable(any())).thenReturn("7001");
        when(assetService.findByIds(anyCollection())).thenReturn(List.of(
            mapper.createObjectNode().put("id", "asset-1").put("name", "显示器"),
            mapper.createObjectNode().put("id", "asset-2").put("name", "键盘")));
        ObjectNode request = request();
        request.put("type", "资产借用");

        perFlowService.start(request, identity());

        var captor = org.mockito.ArgumentCaptor.forClass(ObjectNode.class);
        verify(client).createProcessWithDetailTable(captor.capture());
        ObjectNode payload = captor.getValue();
        assertThat(payload.path("workflowId").asLong()).isEqualTo(701L);
        assertThat(payload.path("detailData").path("root").get(0).path("tableDBName").asText())
            .isEqualTo("formtable_main_99_dt1");
    }

    @Test
    void doesNotRouteAnUnconfiguredWorkflowToTheAssetReceiveForm() {
        OaApprovalProperties perFlow = new OaApprovalProperties();
        perFlow.setEnabled(true);
        OaApprovalFormMapper borrowMapper = new OaApprovalFormMapper() {
            @Override
            public boolean supports(String requestType) {
                return "资产借用".equals(requestType);
            }

            @Override
            public OaApprovalForm map(ObjectNode request, RequestIdentityService.Identity identity,
                                      OaApprovalClient.OaUser oaUser, List<JsonNode> assets) {
                return new OaApprovalForm("借用", List.of(), List.of());
            }
        };
        OaApprovalService perFlowService = new OaApprovalService(perFlow, client, assetService, mapper,
            List.of(borrowMapper));
        ObjectNode request = request();
        request.put("type", "资产借用");

        assertThat(perFlowService.supports("资产借用")).isFalse();
        assertThatThrownBy(() -> perFlowService.start(request, identity()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("workflow is not configured");
    }

    private ObjectNode request() {
        ObjectNode request = mapper.createObjectNode();
        request.put("id", "REQ-OA-1");
        request.put("type", "资产领用");
        request.put("applicant", "王振普");
        request.put("applicantEmployeeCode", "AG02101");
        request.put("reason", "研发测试用机");
        request.put("date", "2026-10-20");
        request.put("receiveLocation", "上海办公室");
        request.put("receiveDate", "2026-10-26");
        request.putArray("assetIds").add("asset-1").add("asset-2");
        return request;
    }

    private RequestIdentityService.Identity identity() {
        return new RequestIdentityService.Identity("王振普", "wangzhenpu", "subject-1", "directory-1",
            "tenant-1", "研发部", "示例公司", Set.of("dept-1"), "employee",
            Set.of("asset:request:create"), "wangzhenpu@example.com");
    }

    private Map<String, JsonNode> fields(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false)
            .collect(Collectors.toMap(value -> value.path("fieldName").asText(), value -> value));
    }
}
