package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.server.ResponseStatusException;
import team.acg.access.assets.auth.RequestIdentityService;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:stocktake-service-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class StocktakeServiceTest {
    @Autowired StocktakeService stocktakes;
    @Autowired BusinessDataRepository businessData;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;

    private final RequestIdentityService.Identity manager = identity("盘点管理员", "manager-subject");
    private final RequestIdentityService.Identity reviewer = identity("审核管理员", "reviewer-subject");
    private final RequestIdentityService.Identity employee = new RequestIdentityService.Identity(
        "盘点员工", "employee-subject", "employee-subject", "employee-subject", "tenant", "资产部", "示例公司",
        Set.of("assets"), "employee", Set.of("asset:stocktake:count"));

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM asset_stocktake_record");
        jdbc.update("DELETE FROM asset_operation_record");
        jdbc.update("DELETE FROM asset_audit_log");
        jdbc.update("DELETE FROM asset_record");
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", "STK-ENFORCED-1");
        asset.put("assetCode", "ASSET-1001");
        asset.put("name", "测试笔记本");
        asset.put("category", "笔记本电脑");
        asset.put("type", "笔记本电脑");
        asset.put("location", "杭州公司 / 19幢1楼");
        asset.put("status", "空闲");
        asset.put("condition", "待确认");
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "STK-ENFORCED-1", "空闲", asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    @Test
    void enforcesAssignedParticipantsScanAndPhotoAndSyncsApprovedCorrections() throws Exception {
        ObjectNode settings = mapper.createObjectNode();
        settings.put("adminScanOnly", true);
        settings.put("adminPhotoOnly", true);
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "受控盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), settings), manager);
        String taskId = task.path("id").asText();
        assertThat(task.path("settings").path("adminScanOnly").asBoolean()).isTrue();
        assertThat(task.path("managerSubject").asText()).isEqualTo(manager.subject());
        assertThat(task.path("createdBy").asText()).isEqualTo(manager.name());
        assertThat(task.path("createdAt").asText()).isNotBlank();

        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "data:image/png;base64,AA==", "", mapper.createObjectNode()), manager))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("matching asset scan");
        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "ASSET-1001", mapper.createObjectNode()), manager))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("photo is required");

        ObjectNode corrections = mapper.createObjectNode();
        corrections.put("condition", "正常");
        stocktakes.count(taskId, "STK-ENFORCED-1", new StocktakeService.CountCommand(
            "FOUND", "现场确认", "data:image/png;base64,AA==", "ASSET-1001", corrections), manager);

        assertThatThrownBy(() -> stocktakes.review(taskId,
            new StocktakeService.ReviewCommand("STK-ENFORCED-1", "APPROVED", ""), manager))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(error -> ((ResponseStatusException) error).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);

        var reviewed = stocktakes.review(taskId,
            new StocktakeService.ReviewCommand("STK-ENFORCED-1", "APPROVED", ""), reviewer);
        assertThat(reviewed.item().path("items").get(0).path("assetAppliedAt").asText()).isNotBlank();
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        assertThat(mapper.readTree(asset).path("condition").asText()).isEqualTo("正常");
    }

    @Test
    void enforcesEmployeeFieldPoliciesAndRejectsUnconfiguredAssetEdits() {
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        try {
            ObjectNode updated = (ObjectNode) mapper.readTree(asset);
            updated.put("owner", employee.name());
            updated.put("ownerSubject", employee.subject());
            jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", updated.toString(), "STK-ENFORCED-1");
        } catch (Exception error) {
            throw new AssertionError(error);
        }
        ObjectNode settings = mapper.createObjectNode();
        ObjectNode employeeFields = settings.putObject("employeeFields");
        employeeFields.putObject("condition").put("required", true).put("editable", true);
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "员工盘点", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), settings), manager);
        String taskId = task.path("id").asText();

        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "", mapper.createObjectNode()), employee))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("must provide stocktake field: condition");
        ObjectNode unconfiguredEdit = mapper.createObjectNode();
        unconfiguredEdit.put("condition", "正常");
        unconfiguredEdit.put("assetTag", "NOT-ALLOWED");
        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "", unconfiguredEdit), employee))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Employee cannot modify stocktake fields");
    }

    @Test
    void batchReviewIsAllOrNothingAndAppliesApprovedRows() {
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "批量审核", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager);
        String taskId = task.path("id").asText();
        stocktakes.count(taskId, "STK-ENFORCED-1", new StocktakeService.CountCommand(
            "FOUND", "", "", "", mapper.createObjectNode()), manager);

        assertThatThrownBy(() -> stocktakes.reviewBatch(taskId,
            new StocktakeService.BatchReviewCommand(List.of("STK-ENFORCED-1", "MISSING"), "APPROVED", ""), reviewer))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("outside this stocktake");
        assertThat(businessData.find("stocktakes").orElseThrow().document().path(0).path("items").get(0)
            .path("reviewStatus").asText()).isEqualTo("PENDING");

        var reviewed = stocktakes.reviewBatch(taskId,
            new StocktakeService.BatchReviewCommand(List.of("STK-ENFORCED-1"), "APPROVED", ""), reviewer);
        assertThat(reviewed.item().path("items").get(0).path("reviewStatus").asText()).isEqualTo("APPROVED");
        assertThat(reviewed.item().path("items").get(0).path("assetAppliedAt").asText()).isNotBlank();
    }

    @Test
    void employeeCanSubmitOnlyAfterCountingAssignedAssets() throws Exception {
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        ObjectNode assigned = (ObjectNode) mapper.readTree(asset);
        assigned.put("owner", employee.name());
        assigned.put("ownerSubject", employee.subject());
        jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", assigned.toString(), "STK-ENFORCED-1");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "员工提交", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager);
        String taskId = task.path("id").asText();

        assertThatThrownBy(() -> stocktakes.submitEmployee(taskId, employee))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Count every assigned asset");
        stocktakes.count(taskId, "STK-ENFORCED-1", new StocktakeService.CountCommand(
            "FOUND", "", "", "", mapper.createObjectNode()), employee);

        var submitted = stocktakes.submitEmployee(taskId, employee);
        assertThat(submitted.item().path("employeeSubmissions").path(employee.subject()).path("submittedAt").asText()).isNotBlank();
    }

    private static RequestIdentityService.Identity identity(String name, String subject) {
        return new RequestIdentityService.Identity(name, subject, subject, subject, "tenant", "资产部", "示例公司",
            Set.of("assets"), "admin", Set.of("asset:stocktake:update", "asset:stocktake:count"));
    }
}
