package team.acg.access.assets.business;

import com.fasterxml.jackson.databind.JsonNode;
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
        asset.put("brand", "联想");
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
    void acceptsLegacyAndNewLabelScansWithoutRebuildingAnExistingStocktake() throws Exception {
        ObjectNode asset = (ObjectNode) mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1"));
        asset.put("legacyAssetId", 7).put("legacyAssetCode", "010100123");
        jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", asset.toString(), "STK-ENFORCED-1");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "新旧标签混合盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode().put("adminScanOnly", true)), manager);
        String taskId = task.path("id").asText();

        for (String scan : List.of("010100123", "ASSET-1001", "https://legacy.example/assets/detail?assetId=7",
                "资产编码:ASSET-1001\n资产名称:测试笔记本")) {
            var counted = stocktakes.count(taskId, "STK-ENFORCED-1",
                new StocktakeService.CountCommand("FOUND", "", "", scan, mapper.createObjectNode()), manager);
            assertThat(counted.item().path("items").get(0).path("assetId").asText()).isEqualTo("STK-ENFORCED-1");
            assertThat(counted.item().path("items").get(0).path("result").asText()).isEqualTo("FOUND");
        }
        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "https://legacy.example/scan?assetId=8", mapper.createObjectNode()), manager))
            .hasMessageContaining("matching asset scan");
        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "10100123", mapper.createObjectNode()), manager))
            .hasMessageContaining("matching asset scan");
    }

    @Test
    void appliesLegacyEmployeeFieldDefaultsAndRejectsUnconfiguredAssetEdits() {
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
        settings.putObject("employeeFields").putObject("condition").put("required", true).put("editable", true);
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "员工盘点", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), settings), manager);
        String taskId = task.path("id").asText();
        JsonNode fields = task.path("settings").path("employeeFields");
        assertThat(fields.size()).isEqualTo(10);
        assertThat(fields.path("condition").isMissingNode()).isTrue();
        assertThat(fields.path("assetCode").path("required").asBoolean()).isTrue();
        assertThat(fields.path("assetCode").path("editable").asBoolean()).isFalse();
        assertThat(fields.path("name").path("required").asBoolean()).isFalse();
        assertThat(fields.path("name").path("editable").asBoolean()).isFalse();
        assertThat(fields.path("brand").path("required").asBoolean()).isTrue();
        assertThat(fields.path("brand").path("editable").asBoolean()).isFalse();
        assertThat(fields.path("model").path("required").asBoolean()).isFalse();
        assertThat(fields.path("model").path("editable").asBoolean()).isFalse();
        assertThat(fields.path("note").path("editable").asBoolean()).isTrue();
        assertThat(fields.path("image").path("editable").asBoolean()).isFalse();

        ObjectNode unconfiguredEdit = mapper.createObjectNode();
        unconfiguredEdit.put("brand", "被篡改的品牌");
        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "", unconfiguredEdit), employee))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Employee cannot modify stocktake fields");

        var counted = stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "现场确认", "", "", mapper.createObjectNode()), employee);
        assertThat(counted.item().path("items").get(0).path("note").asText()).isEqualTo("现场确认");
        assertThat(counted.item().path("items").get(0).path("changes").has("name")).isFalse();
    }

    @Test
    void employeePhotoRequirementFollowsImagePolicyAndNeverOverwritesAssetImage() throws Exception {
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        ObjectNode assigned = (ObjectNode) mapper.readTree(asset);
        assigned.put("owner", employee.name());
        assigned.put("ownerSubject", employee.subject());
        jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", assigned.toString(), "STK-ENFORCED-1");
        ObjectNode settings = mapper.createObjectNode();
        settings.put("overwriteAssetImage", true);
        settings.putObject("employeeFields").putObject("image").put("required", true).put("editable", false);
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "员工图片必填", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), settings), manager);
        String taskId = task.path("id").asText();

        assertThatThrownBy(() -> stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", "", "", mapper.createObjectNode()), employee))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("photo is required");

        String photo = "data:image/png;base64,AA==";
        var counted = stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", photo, "", mapper.createObjectNode()), employee);
        JsonNode row = counted.item().path("items").get(0);
        assertThat(row.path("photo").asText()).isEqualTo(photo);
        assertThat(row.path("changes").has("image")).isFalse();

        var managerCounted = stocktakes.count(taskId, "STK-ENFORCED-1",
            new StocktakeService.CountCommand("FOUND", "", photo, "", mapper.createObjectNode()), manager);
        assertThat(managerCounted.item().path("items").get(0).path("changes").path("image").asText()).isEqualTo(photo);
    }

    @Test
    void rejectsEmployeeStocktakeWhenSnapshotLacksLockedRequiredFields() throws Exception {
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        ObjectNode missingBrand = (ObjectNode) mapper.readTree(asset);
        missingBrand.remove("brand");
        jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", missingBrand.toString(), "STK-ENFORCED-1");

        assertThatThrownBy(() -> stocktakes.create(new StocktakeService.CreateCommand(
            "缺少品牌", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ASSET-1001")
            .hasMessageContaining("品牌");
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
    void cancellingReviewRestoresAssetFieldsAndReviewStatus() throws Exception {
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "取消审核", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager);
        String taskId = task.path("id").asText();
        ObjectNode changes = mapper.createObjectNode();
        changes.put("condition", "正常");
        stocktakes.count(taskId, "STK-ENFORCED-1", new StocktakeService.CountCommand(
            "FOUND", "", "", "", changes), manager);

        stocktakes.reviewBatch(taskId, new StocktakeService.BatchReviewCommand(
            List.of("STK-ENFORCED-1"), "APPROVED", ""), reviewer);
        ObjectNode approvedAsset = (ObjectNode) mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1"));
        assertThat(approvedAsset.path("condition").asText()).isEqualTo("正常");

        var cancelled = stocktakes.reviewBatch(taskId, new StocktakeService.BatchReviewCommand(
            List.of("STK-ENFORCED-1"), "PENDING", ""), reviewer);
        JsonNode row = cancelled.item().path("items").get(0);
        assertThat(row.path("reviewStatus").asText()).isEqualTo("PENDING");
        assertThat(row.path("assetAppliedAt").asText("")).isBlank();
        assertThat(row.path("history").findValuesAsText("action"))
            .containsExactly("盘点", "审核通过", "取消审核");
        ObjectNode restoredAsset = (ObjectNode) mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1"));
        assertThat(restoredAsset.path("condition").asText()).isEqualTo("待确认");

        var reapproved = stocktakes.reviewBatch(taskId, new StocktakeService.BatchReviewCommand(
            List.of("STK-ENFORCED-1"), "APPROVED", ""), reviewer);
        assertThat(reapproved.item().path("items").get(0).path("reviewStatus").asText()).isEqualTo("APPROVED");
        assertThat(reapproved.item().path("items").get(0).path("history").findValuesAsText("action"))
            .containsExactly("盘点", "审核通过", "取消审核", "审核通过");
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

    @Test
    void managerCanSubmitOwnEmployeeStocktake() throws Exception {
        String asset = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "STK-ENFORCED-1");
        ObjectNode assigned = (ObjectNode) mapper.readTree(asset);
        assigned.put("owner", manager.name());
        assigned.put("ownerSubject", manager.subject());
        jdbc.update("UPDATE asset_record SET document = ? WHERE asset_id = ?", assigned.toString(), "STK-ENFORCED-1");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "管理员员工盘点", "EMPLOYEE", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager);
        String taskId = task.path("id").asText();

        stocktakes.count(taskId, "STK-ENFORCED-1", new StocktakeService.CountCommand(
            "FOUND", "", "", "", mapper.createObjectNode()), manager);

        var submitted = stocktakes.submitEmployee(taskId, manager);
        assertThat(submitted.item().path("employeeSubmissions").path(manager.directorySubject()).path("submittedAt").asText()).isNotBlank();
    }

    @Test
    void employeeCanSeeLegacyAssignedNormalStocktakeAfterItIsArchived() {
        ObjectNode task = mapper.createObjectNode();
        task.put("id", "STK-LEGACY-ARCHIVED");
        task.put("type", "NORMAL");
        task.put("progress", "已归档");
        task.putObject("settings");
        task.putArray("items").addObject()
            .put("assetId", "ASSET-LEGACY-1")
            .put("owner", employee.name())
            .put("ownerSubject", "")
            .put("result", "FOUND");

        JsonNode visible = stocktakes.visibleForEmployee(mapper.createArrayNode().add(task), employee);

        assertThat(visible.size()).isEqualTo(1);
        assertThat(visible.path(0).path("id").asText()).isEqualTo("STK-LEGACY-ARCHIVED");
        assertThat(visible.path(0).path("items").size()).isEqualTo(1);
    }

    @Test
    void includesEveryEcpSubdepartmentAndUnionsSelectedOrganizationNodes() {
        insertOrganizationAsset("STK-ORG-PARENT", "company-1", "示例公司", "dep-rd", "研发部");
        insertOrganizationAsset("STK-ORG-CHILD", "company-1", "示例公司", "dep-fe", "前端组");
        insertOrganizationAsset("STK-ORG-OTHER", "company-2", "第二公司", "dep-sales", "销售部");

        ObjectNode departmentScope = mapper.createObjectNode();
        ObjectNode parentDepartment = departmentScope.putArray("organizationScopes").addObject();
        parentDepartment.put("type", "department");
        parentDepartment.put("name", "研发部");
        parentDepartment.put("companyUnionId", "company-1");
        parentDepartment.put("companyName", "示例公司");
        parentDepartment.putArray("departmentUnionIds").add("dep-rd").add("dep-fe");
        parentDepartment.putArray("departmentNames").add("研发部").add("前端组");
        ObjectNode departmentTask = stocktakes.create(new StocktakeService.CreateCommand(
            "研发部盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, departmentScope, mapper.createObjectNode()), manager);

        assertThat(departmentTask.path("total").asInt()).isEqualTo(2);
        assertThat(departmentTask.path("items")).extracting(item -> item.path("assetId").asText())
            .containsExactlyInAnyOrder("STK-ORG-PARENT", "STK-ORG-CHILD");
        assertThat(departmentTask.path("scopeSummary").asText()).isEqualTo("使用公司/部门：研发部");

        ObjectNode unionScope = mapper.createObjectNode();
        var selections = unionScope.putArray("organizationScopes");
        ObjectNode selectedDepartment = selections.addObject();
        selectedDepartment.put("type", "department");
        selectedDepartment.put("name", "研发部");
        selectedDepartment.put("companyUnionId", "company-1");
        selectedDepartment.put("companyName", "示例公司");
        selectedDepartment.putArray("departmentUnionIds").add("dep-rd").add("dep-fe");
        selectedDepartment.putArray("departmentNames").add("研发部").add("前端组");
        ObjectNode otherCompany = selections.addObject();
        otherCompany.put("type", "company");
        otherCompany.put("name", "第二公司");
        otherCompany.put("companyUnionId", "company-2");
        otherCompany.put("companyName", "第二公司");
        ObjectNode unionTask = stocktakes.create(new StocktakeService.CreateCommand(
            "跨公司盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, unionScope, mapper.createObjectNode()), manager);

        assertThat(unionTask.path("total").asInt()).isEqualTo(3);
        assertThat(unionTask.path("items")).extracting(item -> item.path("assetId").asText())
            .containsExactlyInAnyOrder("STK-ORG-PARENT", "STK-ORG-CHILD", "STK-ORG-OTHER");
    }

    @Test
    void includesEverySubcategoryWhenSelectingAParentCategory() {
        insertCategoryAsset("STK-CATEGORY-CHILD", "cat-display", "显示器");

        ObjectNode scope = mapper.createObjectNode();
        ObjectNode parentCategory = scope.putArray("categoryScopes").addObject();
        parentCategory.put("name", "IT设备");
        parentCategory.putArray("categoryIds").add("cat-it").add("cat-laptop").add("cat-display");
        parentCategory.putArray("categoryNames").add("IT设备").add("笔记本电脑").add("显示器");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "IT设备盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, scope, mapper.createObjectNode()), manager);

        assertThat(task.path("total").asInt()).isEqualTo(2);
        assertThat(task.path("items")).extracting(item -> item.path("assetId").asText())
            .containsExactlyInAnyOrder("STK-ENFORCED-1", "STK-CATEGORY-CHILD");
        assertThat(task.path("scopeSummary").asText()).isEqualTo("资产分类：IT设备");
    }

    @Test
    void includesEverySublocationWhenSelectingAParentLocation() {
        insertLocationAsset("STK-LOCATION-CHILD", "loc-hz-19-2", "杭州公司 / 19幢2楼");

        ObjectNode scope = mapper.createObjectNode();
        ObjectNode parentLocation = scope.putArray("locationScopes").addObject();
        parentLocation.put("name", "杭州公司");
        parentLocation.putArray("locationIds").add("loc-hz").add("loc-hz-19-1").add("loc-hz-19-2");
        parentLocation.putArray("locationNames").add("杭州公司").add("杭州公司 / 19幢1楼").add("杭州公司 / 19幢2楼");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "杭州公司盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, scope, mapper.createObjectNode()), manager);

        assertThat(task.path("total").asInt()).isEqualTo(2);
        assertThat(task.path("items")).extracting(item -> item.path("assetId").asText())
            .containsExactlyInAnyOrder("STK-ENFORCED-1", "STK-LOCATION-CHILD");
        assertThat(task.path("scopeSummary").asText()).isEqualTo("所在位置：杭州公司");
    }

    @Test
    void includesLegacyLeafLocationWhenTheScopeUsesTheFullCatalogPath() {
        insertLocationAsset("STK-LOCATION-LEGACY", "", "19幢2楼");

        ObjectNode scope = mapper.createObjectNode();
        ObjectNode selected = scope.putArray("locationScopes").addObject();
        selected.put("name", "19幢2楼");
        selected.putArray("locationIds").add("loc-hz-19-2");
        selected.putArray("locationNames").add("杭州公司 / 19幢2楼");
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "五楼旧数据盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-09-21", "", null, scope, mapper.createObjectNode()), manager);

        assertThat(task.path("total").asInt()).isEqualTo(1);
        assertThat(task.path("items")).extracting(item -> item.path("assetId").asText())
            .containsExactly("STK-LOCATION-LEGACY");
    }

    private void insertOrganizationAsset(String id, String companyUnionId, String company, String departmentUnionId, String department) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("assetCode", id);
        asset.put("name", id);
        asset.put("status", "空闲");
        asset.put("companyUnionId", companyUnionId);
        asset.put("company", company);
        asset.put("departmentUnionId", departmentUnionId);
        asset.put("department", department);
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    private void insertCategoryAsset(String id, String categoryId, String category) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("assetCode", id);
        asset.put("name", id);
        asset.put("status", "空闲");
        asset.put("categoryId", categoryId);
        asset.put("category", category);
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    @Test
    void updatesOpenStocktakeBasicsAndDeletesIt() {
        ObjectNode task = stocktakes.create(new StocktakeService.CreateCommand(
            "待编辑盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-11-19", "", null, mapper.createObjectNode(), mapper.createObjectNode()), manager);
        String id = task.path("id").asText();
        assertThat(task.path("progress").asText()).isEqualTo("盘点中");

        var updated = stocktakes.update(id, new StocktakeService.UpdateCommand(
            "已编辑盘点", "NORMAL", manager.name(), manager.subject(), reviewer.name(), reviewer.subject(),
            "2026-11-20", "", null, mapper.createObjectNode()), manager);
        assertThat(updated.item().path("name").asText()).isEqualTo("已编辑盘点");
        assertThat(updated.item().path("plannedStart").asText()).isEqualTo("2026-11-20");
        assertThat(updated.item().path("progress").asText()).isEqualTo("盘点中");

        BusinessDataRepository.Snapshot snapshot = businessData.find("stocktakes").orElseThrow();
        com.fasterxml.jackson.databind.node.ArrayNode tasks =
            (com.fasterxml.jackson.databind.node.ArrayNode) snapshot.document().deepCopy();
        tasks.forEach(value -> {
            if (id.equals(value.path("id").asText())) ((ObjectNode) value).put("progress", "已完成");
        });
        businessData.update("stocktakes", tasks, snapshot.version()).orElseThrow();
        assertThatThrownBy(() -> stocktakes.remove(id))
            .isInstanceOf(IllegalArgumentException.class);

        BusinessDataRepository.Snapshot restored = businessData.find("stocktakes").orElseThrow();
        com.fasterxml.jackson.databind.node.ArrayNode openTasks =
            (com.fasterxml.jackson.databind.node.ArrayNode) restored.document().deepCopy();
        openTasks.forEach(value -> {
            if (id.equals(value.path("id").asText())) ((ObjectNode) value).put("progress", "盘点中");
        });
        businessData.update("stocktakes", openTasks, restored.version()).orElseThrow();
        stocktakes.remove(id);
        businessData.find("stocktakes")
            .ifPresent(remaining -> assertThat(remaining.document().findValuesAsText("id")).doesNotContain(id));
    }

    private void insertLocationAsset(String id, String locationId, String location) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", id);
        asset.put("assetCode", id);
        asset.put("name", id);
        asset.put("status", "空闲");
        asset.put("locationId", locationId);
        asset.put("location", location);
        asset.set("lifecycle", mapper.createArrayNode());
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, "空闲", asset.toString(), 1L, Timestamp.from(Instant.now()));
    }

    private static RequestIdentityService.Identity identity(String name, String subject) {
        return new RequestIdentityService.Identity(name, subject, subject, subject, "tenant", "资产部", "示例公司",
            Set.of("assets"), "admin", Set.of("asset:stocktake:update", "asset:stocktake:count"));
    }
}
