package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import team.acg.access.assets.approval.ApprovalIntegrationService;
import team.acg.access.assets.approval.OaApprovalClient;
import team.acg.access.assets.approval.OaApprovalProperties;
import team.acg.access.assets.approval.OaApprovalService;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:business-oa-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class BusinessDataControllerOaTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean OaApprovalService oaApproval;
    @MockitoBean ApprovalIntegrationService approvalIntegration;
    @MockitoBean RequestIdentityService identityService;
    @MockitoBean SelfServiceRequestPolicy selfServiceRequestPolicy;
    @Autowired OaApprovalProperties oaProperties;

    private final RequestIdentityService.Identity identity = new RequestIdentityService.Identity(
        "王管理", "wangadmin", "subject-1", "directory-1", "tenant-1", "资产部", "示例公司",
        Set.of("dept-1"), "admin", Set.of("asset:request:create", "asset:request:review"), "admin@example.com");

    @BeforeEach
    void setUp() throws Exception {
        reset(oaApproval, approvalIntegration, identityService, selfServiceRequestPolicy);
        jdbc.update("DELETE FROM approval_request_record");
        jdbc.update("DELETE FROM asset_record");
        insertIdleAsset("asset-1");
        when(identityService.current(any(HttpServletRequest.class))).thenReturn(Optional.of(identity));
        when(identityService.trustedName(any(HttpServletRequest.class), any())).thenReturn(identity.name());
        when(oaApproval.enabled()).thenReturn(true);
        when(oaApproval.supports(anyString())).thenAnswer(invocation -> "资产领用".equals(invocation.getArgument(0)));
        when(oaApproval.start(any(), any())).thenReturn(new OaApprovalService.StartResult(
            "5235999", new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"),
            "固定资产领用申请-王管理-1项"));
        when(approvalIntegration.enabled()).thenReturn(true);
        when(approvalIntegration.start(any(), any())).thenReturn(new ApprovalIntegrationService.StartResult(
            "ECP-123", "REQ-ECP", "TPL-1", "PENDING", "manager", "直属主管", "2026-10-26T00:00:00Z"));
    }

    @Test
    void sendsAssetReceiveToOaAndKeepsTheLocalIdAsBizNo() throws Exception {
        String response = mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产领用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"入职\","
                    + "\"details\":{\"assetIds\":[\"asset-1\"]}}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.item.approvalProvider").value("OA"))
            .andExpect(jsonPath("$.item.system").value("OA审批"))
            .andExpect(jsonPath("$.item.approvalNo").value("5235999"))
            .andExpect(jsonPath("$.item.externalApprovalId").value("5235999"))
            .andExpect(jsonPath("$.item.approvalStatus").value("PENDING"))
            .andExpect(jsonPath("$.item.submitStatus").value("SUBMITTED"))
            .andExpect(jsonPath("$.item.executionStatus").value("PENDING"))
            .andExpect(jsonPath("$.item.status").value("审批中"))
            .andReturn().getResponse().getContentAsString();
        JsonNode item = mapper.readTree(response).path("item");
        org.assertj.core.api.Assertions.assertThat(item.path("bizNo").asText())
            .isEqualTo(item.path("id").asText());
        verify(oaApproval).start(any(), eq(identity));
        verify(approvalIntegration, never()).start(any(), any());
    }

    @Test
    void bindsTheAssetReceiveWorkflowFromConfiguration() {
        OaApprovalProperties.Workflow workflow = oaProperties.workflowFor("资产领用");
        org.assertj.core.api.Assertions.assertThat(workflow).isNotNull();
        org.assertj.core.api.Assertions.assertThat(workflow.getWorkflowId()).isEqualTo(602L);
        org.assertj.core.api.Assertions.assertThat(workflow.getDetailTable())
            .isEqualTo("formtable_main_38_dt1");
        org.assertj.core.api.Assertions.assertThat(oaProperties.workflowFor("资产借用")).isNull();
    }

    @Test
    void keepsOtherRequestTypesOnEcp() throws Exception {
        mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产借用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"外派\"}"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.item.approvalProvider").value("ECP"))
            .andExpect(jsonPath("$.item.system").value("ECP审批"))
            .andExpect(jsonPath("$.item.approvalNo").value("ECP-123"));
        verify(approvalIntegration).start(any(), eq(identity));
        verify(oaApproval, never()).start(any(), any());
    }

    @Test
    void requiresTheOperatorForAnOaSelfServiceReceiveRequest() throws Exception {
        mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产领用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"入职\","
                    + "\"details\":{\"selfServiceRequest\":true,\"assetIds\":[\"asset-1\"]}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Request operator is required"));
        verify(oaApproval, never()).start(any(), any());
    }

    @Test
    void requiresTheOperatorForAnEcpSelfServiceRequest() throws Exception {
        mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产借用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"外派\","
                    + "\"details\":{\"selfServiceRequest\":true,\"assetIds\":[\"asset-1\"]}}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Request operator is required"));
        verify(oaApproval, never()).start(any(), any());
    }

    @Test
    void blocksLocalDecisionsForOaRequests() throws Exception {
        String response = mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产领用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"入职\","
                    + "\"details\":{\"assetIds\":[\"asset-1\"]}}"))
            .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(response).path("item").path("id").asText();

        mvc.perform(post("/api/business-data/requests/" + id + "/decision").contentType(MediaType.APPLICATION_JSON)
                .content("{\"decision\":\"approve\",\"operator\":\"王管理\"}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("OA approval requests can only be decided in OA"));
    }

    @Test
    void keepsASubmissionFailureRecordWhenOaCreationFails() throws Exception {
        when(oaApproval.start(any(), any())).thenThrow(new IllegalStateException("OA gateway timeout"));

        mvc.perform(post("/api/business-data/requests").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"资产领用\",\"applicant\":\"王振普\",\"asset\":\"电脑\",\"reason\":\"入职\","
                    + "\"details\":{\"assetIds\":[\"asset-1\"]}}"))
            .andExpect(status().isInternalServerError());

        String document = jdbc.queryForObject(
            "SELECT document FROM approval_request_record ORDER BY created_at DESC LIMIT 1", String.class);
        JsonNode item = mapper.readTree(document);
        org.assertj.core.api.Assertions.assertThat(item.path("approvalProvider").asText()).isEqualTo("OA");
        org.assertj.core.api.Assertions.assertThat(item.path("submitStatus").asText()).isEqualTo("FAILED");
        org.assertj.core.api.Assertions.assertThat(item.path("approvalSyncError").asText())
            .contains("OA gateway timeout");
        org.assertj.core.api.Assertions.assertThat(item.path("approvalNo").asText()).isEmpty();
    }

    private void insertIdleAsset(String id) throws Exception {
        com.fasterxml.jackson.databind.node.ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("name", "测试资产");
        asset.put("category", "笔记本电脑");
        asset.put("type", "笔记本电脑");
        asset.put("location", "杭州公司 / 19幢1楼");
        asset.put("owner", "未分配");
        asset.put("ownerSubject", "");
        asset.put("status", "空闲");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", mapper.writeValueAsString(asset), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));
    }
}
