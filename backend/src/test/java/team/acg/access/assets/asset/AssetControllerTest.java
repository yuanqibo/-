package team.acg.access.assets.asset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import team.acg.access.assets.store.AppStoreRepository;

import java.util.Map;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.matchesPattern;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:asset-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class AssetControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppStoreRepository storeRepository;
    @Autowired ObjectMapper mapper;
    @Autowired AssetService assetService;

    @BeforeEach
    void clearAssets() {
        jdbc.update("DELETE FROM asset_audit_log");
        jdbc.update("DELETE FROM asset_operation_record");
        jdbc.update("DELETE FROM approval_request_record");
        jdbc.update("DELETE FROM asset_record");
        var signSettings = mapper.createObjectNode();
        signSettings.set("assetReceive", mapper.createObjectNode().put("employeeSign", false));
        signSettings.set("assetBorrow", mapper.createObjectNode().put("employeeSign", false));
        signSettings.set("assetHandover", mapper.createObjectNode().put("employeeSign", true));
        var selfService = mapper.createObjectNode();
        selfService.set("signSettings", signSettings);
        var locationChildren = mapper.createArrayNode().add(mapper.createObjectNode()
            .put("id", "loc-5").put("name", "5楼").set("children", mapper.createArrayNode()));
        storeRepository.saveAll(Map.of(
            "assetCategoryTree", mapper.createArrayNode().add(mapper.createObjectNode()
                .put("id", "cat-computer").put("name", "电脑").put("code", "PC").set("children", mapper.createArrayNode())),
            "assetLocationTree", mapper.createArrayNode().add(mapper.createObjectNode()
                .put("id", "loc-hq").put("name", "总部").set("children", locationChildren)),
            "assetPortalSelfServiceSettingsV9", selfService));
    }

    @Test
    void persistsAValidatedAsset() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-001","name":"开发电脑","category":"电脑","location":"总部","price":5000}}
            """))
            .andExpect(status().isOk()).andExpect(jsonPath("$.item.status").value("空闲"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value("PC-001"));
    }

    @Test
    void reportsOnlyRowsChangedAfterTheCatalogRevision() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-DELTA-001","name":"增量测试电脑","category":"电脑","location":"总部","price":5000}}
            """))
            .andExpect(status().isOk());

        String catalog = mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andReturn().getResponse().getContentAsString();
        String version = mapper.readTree(catalog).path("version").asText();
        assertThat(version).isNotBlank();

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-DELTA-001"],"fields":{"note":"刚改过"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(get("/api/assets/changes").param("since", version))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-DELTA-001"))
            .andExpect(jsonPath("$.resetRequired").doesNotExist());

        mvc.perform(get("/api/assets/changes").param("since", "not-a-revision"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.resetRequired").value(true));
    }

    @Test
    void persistsTheCompleteInboundAssetProfile() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-INBOUND-001","name":"研发笔记本","category":"电脑","location":"总部",
              "custodian":"资产管理员","brand":"Lenovo","model":"ThinkBook 14","ownerCompany":"示例公司",
              "condition":"全新","purchaseMethod":"采购","purchaseDate":"2026-09-15","orderNo":"PO-20260915",
              "unit":"台","usageMonths":"36","price":6899,"rent":0,"note":"移动端完整入库",
              "sn":"SN-INBOUND-001","assetTag":"TAG-INBOUND-001","supplier":"供应商A","supplierContact":"王经理",
              "supplierPhone":"13800000000","warrantyDate":"2029-09-15","warrantyNote":"三年上门维保",
              "image":"data:image/png;base64,iVBORw0KGgo="}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.sn").value("SN-INBOUND-001"))
            .andExpect(jsonPath("$.item.assetTag").value("TAG-INBOUND-001"))
            .andExpect(jsonPath("$.item.supplierContact").value("王经理"))
            .andExpect(jsonPath("$.item.warrantyDate").value("2029-09-15"))
            .andExpect(jsonPath("$.item.warrantyNote").value("三年上门维保"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].orderNo").value("PO-20260915"))
            .andExpect(jsonPath("$.items[0].image").value("data:image/png;base64,iVBORw0KGgo="));
    }

    @Test
    void selfServiceCandidatesOnlyExposeIdleAssets() throws Exception {
        var idle = mapper.createObjectNode().put("id", "PC-IDLE").put("name", "空闲电脑")
            .put("category", "电脑").put("location", "总部").put("status", "空闲");
        var claimed = idle.deepCopy().put("id", "PC-CLAIMED").put("name", "已领用电脑").put("status", "领用");
        var overseas = idle.deepCopy().put("id", "PC-OVERSEAS").put("name", "境外电脑")
            .put("location", "东南亚 / 新加坡");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-IDLE", "空闲", idle.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-CLAIMED", "领用", claimed.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-OVERSEAS", "空闲", overseas.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(get("/api/assets/self-service/candidates"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-IDLE"));
    }

    @Test
    void excludesDisposedAssetsFromTheAssetCatalogAndItsTotal() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-ACTIVE","name":"在册电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());

        var disposed = mapper.createObjectNode()
            .put("id", "PC-DISPOSED").put("name", "已处置电脑").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("status", "已处置");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-DISPOSED", "已处置", disposed.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-ACTIVE"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-DISPOSED')]").isEmpty())
            .andExpect(jsonPath("$.disposedCount").value(1));
    }

    @Test
    void replacesOnlyTheAssetCatalogAndNormalizesImportedStatuses() throws Exception {
        mvc.perform(post("/api/assets/import").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"id":"PC-KEEP","name":"保留资产","category":"电脑","location":"总部","supplier":"原供应商"},
              {"id":"PC-REMOVE","name":"移除资产","category":"电脑","location":"总部"}
            ]}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"id":"PC-KEEP","name":"更新资产","category":"电脑","status":"领用","owner":"未分配","brand":"新品牌"},
              {"id":"PC-NEW","name":"","category":"电脑","status":"借用","owner":"未分配"},
              {"id":"PC-IDLE","name":"空闲资产","category":"电脑","status":"空闲","owner":"未分配",
                "ownerSubject":"stale-user","company":"历史使用公司","companyUnionId":"stale-company",
                "department":"历史使用部门","departmentUnionId":"stale-department","email":"stale@example.com",
                "receiveDate":"2026-07-01","ownerCompany":"资产所属公司"}
            ]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(3))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-KEEP')].status").value("领用"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-KEEP')].location").value("总部"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-KEEP')].supplier").value("原供应商"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-NEW')].status").value("借用"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-NEW')].name").value("电脑资产"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].ownerSubject").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].company").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].department").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].email").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].receiveDate").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IDLE')].ownerCompany").value("资产所属公司"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-REMOVE')]").isEmpty());
    }

    @Test
    void fullCatalogReplacementResetsOldBusinessHistoryWithoutCreatingSyntheticOperations() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-OLD","name":"旧资产","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());
        java.sql.Timestamp now = java.sql.Timestamp.from(java.time.Instant.now());
        jdbc.update("INSERT INTO approval_request_record (request_id, request_type, request_status, applicant_subject, "
                + "applicant_directory_subject, approval_no, biz_no, document, version, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "REQ-OLD", "资产领用", "已同意", "user-old", "user-old", "", "REQ-OLD",
            "{\"id\":\"REQ-OLD\",\"type\":\"资产领用\",\"status\":\"已同意\"}", 1L, now, now);
        jdbc.update("INSERT INTO asset_stocktake_record (record_id, document, version, created_at, updated_at) VALUES (?, ?, ?, ?, ?)",
            "STOCK-OLD", "{\"id\":\"STOCK-OLD\"}", 1L, now, now);

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"resetHistory":true,"items":[
              {"id":"PC-NEW","name":"新资产","category":"电脑","location":"总部","status":"空闲","owner":"未分配"}
            ]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.historyReset").value(true))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-NEW"));

        org.assertj.core.api.Assertions.assertThat(count("asset_record")).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(count("asset_operation_record")).isZero();
        org.assertj.core.api.Assertions.assertThat(count("approval_request_record")).isZero();
        org.assertj.core.api.Assertions.assertThat(count("asset_stocktake_record")).isZero();
        org.assertj.core.api.Assertions.assertThat(count("asset_audit_log")).isZero();
        Integer oldOperations = jdbc.queryForObject("SELECT COUNT(*) FROM asset_operation_record WHERE asset_id = ?", Integer.class, "PC-OLD");
        org.assertj.core.api.Assertions.assertThat(oldOperations).isZero();
    }

    @Test
    void replacementRemovesDisposedAssetsMissingFromTheNewCatalog() throws Exception {
        var disposed = mapper.createObjectNode()
            .put("id", "PC-DISPOSED").put("name", "已处置电脑").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("status", "已处置");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-DISPOSED", "已处置", disposed.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"id":"PC-ACTIVE","name":"在册电脑","category":"电脑","status":"空闲","owner":"未分配"}
            ]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.count").value(1))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-ACTIVE"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].id").value("PC-ACTIVE"))
            .andExpect(jsonPath("$.disposedCount").value(0));

        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM asset_record WHERE asset_id = ?", Integer.class, "PC-DISPOSED"))
            .isZero();
    }

    @Test
    void replacementReactivatesDisposedCodesWithoutStaleWorkflowFields() throws Exception {
        var disposed = mapper.createObjectNode()
            .put("id", "PC-DISPOSED").put("name", "已处置电脑").put("category", "电脑")
            .put("location", "总部").put("owner", "未分配").put("status", "已处置")
            .put("disposalPreviousStatus", "空闲").put("disposalId", "DSP-OLD")
            .put("disposalStartedAt", "2026-08-01").put("disposedAt", "2026-08-02");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-DISPOSED", "已处置", disposed.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"id":"PC-DISPOSED","name":"重新入册电脑","category":"电脑","status":"空闲","owner":"未分配"}
            ]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].name").value("重新入册电脑"));

        String persisted = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "PC-DISPOSED");
        org.assertj.core.api.Assertions.assertThat(persisted)
            .doesNotContain("disposalPreviousStatus", "disposalId", "disposalStartedAt", "disposedAt");
    }

    @Test
    void executesLifecycleCommandsWithServerControlledStatusAndHistory() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-CMD","name":"命令电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-CMD"],"fields":{"receiver":"李雷","receiverSubject":"user-1","department":"研发部","company":"默认公司","email":"lilei@example.com","location":"总部","date":"2026-07-10","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("李雷"))
            .andExpect(jsonPath("$.items[0].email").value("lilei@example.com"))
            .andExpect(jsonPath("$.items[0].lifecycle[1][0]").value(matchesPattern("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}")))
            .andExpect(jsonPath("$.items[0].lifecycle[1][1]").value("资产领用"))
            .andExpect(jsonPath("$.items[0].lifecycle[1][3]").value("管理员"));

        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-CMD"],"fields":{"borrower":"韩梅梅","location":"总部","date":"2026-07-10","expectedReturnDate":"2026-07-20"}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(post("/api/assets/commands/return").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-CMD"],"fields":{"company":"不应保留的公司","department":"不应保留的部门",
              "location":"总部","date":"2026-07-11","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].owner").value("未分配"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value(""))
            .andExpect(jsonPath("$.items[0].company").value(""))
            .andExpect(jsonPath("$.items[0].department").value(""))
            .andExpect(jsonPath("$.items[0].receiveDate").value(""));

        mvc.perform(get("/api/asset-operations").param("type", "RETURN"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].company").value("默认公司"))
            .andExpect(jsonPath("$.items[0].department").value("研发部"));
    }

    @Test
    void receiveAndBorrowCanOnlyStartFromAnIdleAsset() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-RECEIVED","name":"已领用电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-RECEIVED"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-RECEIVED"],"fields":{"borrower":"韩梅梅","borrowerSubject":"user-2",
              "location":"总部","date":"2026-07-11","expectedReturnDate":"2026-07-20"}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Asset is not eligible for this operation: PC-RECEIVED"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-BORROWED","name":"已借用电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-BORROWED"],"fields":{"borrower":"韩梅梅","borrowerSubject":"user-2",
              "location":"总部","date":"2026-07-11","expectedReturnDate":"2026-07-20"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-BORROWED"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-07-12"}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Asset is not eligible for this operation: PC-BORROWED"));

        String document = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "PC-BORROWED");
        var nonIdle = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(document);
        nonIdle.put("status", "闲置");
        nonIdle.put("owner", "未分配");
        nonIdle.put("ownerSubject", "");
        jdbc.update("UPDATE asset_record SET status = ?, document = ? WHERE asset_id = ?",
            "闲置", mapper.writeValueAsString(nonIdle), "PC-BORROWED");
        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-BORROWED"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-07-12"}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Asset is not eligible for this operation: PC-BORROWED"));
    }

    @Test
    void createsAssetWithoutTrustingClientStatusOrLifecycle() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-NEW","name":"新电脑","category":"电脑","location":"总部","owner":"",
              "company":"历史使用公司","department":"历史使用部门","receiveDate":"2026-07-01",
              "status":"已报废","lifecycle":[["x","伪造","伪造"]]}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.status").value("空闲"))
            .andExpect(jsonPath("$.item.company").value(""))
            .andExpect(jsonPath("$.item.department").value(""))
            .andExpect(jsonPath("$.item.receiveDate").value(""))
            .andExpect(jsonPath("$.item.lifecycle[0][1]").value("资产入库"))
            .andExpect(jsonPath("$.item.lifecycle[0][3]").value("系统"));
    }

    @Test
    void rejectsReferencesOutsideTheServerCatalog() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-BAD-CATEGORY","name":"未知资产","category":"不存在","location":"总部"}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-BAD-LOCATION","name":"未知位置资产","category":"电脑","location":"不存在"}}
            """))
            .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsPersonAssignmentsWithoutAStableSubject() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-NO-SUBJECT","name":"人员校验资产","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-NO-SUBJECT"],"fields":{"receiver":"伪造姓名","location":"总部","date":"2026-07-10"}}
            """))
            .andExpect(status().isBadRequest());
    }

    @Test
    void handoverRequiresSignatureAndCancellationRestoresThePreviousOwner() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-HANDOVER","name":"交接资产","category":"电脑","location":"总部",
              "owner":"原责任人","ownerSubject":"user-old","company":"原公司","department":"原部门",
              "ownerCompany":"资产所属公司"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"receiver":"新责任人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("交接待签字"))
            .andExpect(jsonPath("$.items[0].owner").value("原责任人"))
            .andExpect(jsonPath("$.items[0].pendingReceipt.owner").value("新责任人"));
        String firstHandoverId = operationId("PC-HANDOVER", "HANDOVER");

        mvc.perform(get("/api/asset-operations").param("type", "HANDOVER"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].handoverType").value("员工交接"))
            .andExpect(jsonPath("$.items[0].previousParty").value("原责任人"))
            .andExpect(jsonPath("$.items[0].previousCompany").value("原公司"))
            .andExpect(jsonPath("$.items[0].previousDepartment").value("原部门"))
            .andExpect(jsonPath("$.items[0].previousLocation").value("总部"))
            .andExpect(jsonPath("$.items[0].assetOwnerCompany").value("资产所属公司"));

        mvc.perform(post("/api/assets/commands/handover-cancel").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"operationId":"%s","operator":"管理员","date":"2026-07-11"}}
            """.formatted(firstHandoverId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("原责任人"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-old"))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"receiver":"新责任人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","date":"2026-07-12"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/handover-sign").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"operatorSubject":"user-admin","date":"2026-07-13"}}
            """))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.error").value("Only the designated handover receiver can sign this asset"));
        mvc.perform(post("/api/assets/commands/handover-sign").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"operatorSubject":"user-new","date":"2026-07-13"}}
            """))
            .andExpect(status().isBadRequest());
        mvc.perform(post("/api/assets/commands/handover-sign").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER"],"fields":{"operator":"新责任人","operatorSubject":"user-new",
              "signatureImage":"data:image/png;base64,AA==","date":"2026-07-13"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("新责任人"))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());
        mvc.perform(get("/api/asset-operations").param("type", "HANDOVER"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("已完成"))
            .andExpect(jsonPath("$.items[0].signer").value("新责任人"))
            .andExpect(jsonPath("$.items[0].signatureImage").value("data:image/png;base64,AA=="));
    }

    @Test
    void handoverSignatureKeepsTheAssetCustodian() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-HANDOVER-CUSTODIAN","name":"交接资产","category":"电脑","location":"总部",
              "owner":"原责任人","ownerSubject":"user-old","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-CUSTODIAN"],"fields":{"receiver":"新责任人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","operator":"郁嘉诚","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"))
            .andExpect(jsonPath("$.items[0].pendingReceipt.custodian").doesNotExist());

        mvc.perform(post("/api/assets/commands/handover-sign").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-CUSTODIAN"],"fields":{"operator":"新责任人","operatorSubject":"user-new",
              "signatureImage":"data:image/png;base64,AA==","date":"2026-07-13"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].owner").value("新责任人"))
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));
    }

    @Test
    void receiveOnlyWritesANonBlankAssetCustodian() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-RECEIVE-CUSTODIAN","name":"领用资产一","category":"电脑","location":"总部","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-RECEIVE-NO-CUSTODIAN","name":"领用资产二","category":"电脑","location":"总部","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-RECEIVE-CUSTODIAN"],"fields":{"receiver":"使用人甲","receiverSubject":"user-a",
              "location":"总部","custodian":"马宇丹","operator":"马宇丹","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("马宇丹"));

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-RECEIVE-NO-CUSTODIAN"],"fields":{"receiver":"使用人乙","receiverSubject":"user-b",
              "location":"总部","operator":"马宇丹","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));
    }

    @Test
    void returnAndBorrowReturnKeepTheAssetCustodian() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-RETURN-CUSTODIAN","name":"退库资产","category":"电脑","location":"总部",
              "owner":"使用人甲","ownerSubject":"user-a","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/return").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-RETURN-CUSTODIAN"],"fields":{"location":"总部","operator":"陈波","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-BORROW-CUSTODIAN","name":"借用资产","category":"电脑","location":"总部","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-BORROW-CUSTODIAN"],"fields":{"borrower":"使用人乙","borrowerSubject":"user-b",
              "location":"总部","expectedReturnDate":"2026-08-10","operator":"陈波","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));
        mvc.perform(post("/api/assets/commands/borrow-return").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-BORROW-CUSTODIAN"],"fields":{"location":"总部","operator":"陈波","date":"2026-08-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));
    }

    @Test
    void importAndCatalogReplacementDoNotEraseOrReplaceTheCustodianWithBlankCells() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-IMPORT-CUSTODIAN","name":"导入资产","category":"电脑","location":"总部","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/import").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[{"id":"PC-IMPORT-NEW","name":"新导入资产","category":"电脑","location":"总部","custodian":""}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("系统"));

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[{"id":"PC-IMPORT-CUSTODIAN","name":"导入资产改名","category":"电脑","location":"总部",
              "status":"空闲","owner":"未分配","custodian":""}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-CUSTODIAN')].custodian").value("周洲"));

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"resetHistory":true,"items":[{"id":"PC-IMPORT-CUSTODIAN","name":"导入资产再次改名","category":"电脑",
              "location":"总部","status":"空闲","owner":"未分配","custodian":""}]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));
    }

    @Test
    void editAndStocktakeCorrectionIgnoreBlankCustodian() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-EDIT-CUSTODIAN","name":"编辑资产","category":"电脑","location":"总部","custodian":"周洲"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-EDIT-CUSTODIAN"],"fields":{"name":"编辑资产改名","custodian":"","operator":"测试管理员","date":"2026-11-24"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].custodian").value("周洲"));

        ObjectNode correction = (ObjectNode) mapper.readTree("""
            {"name":"盘点修正改名","custodian":"","operator":"测试管理员","description":"盘点审核","date":"2026-11-24"}
            """);
        assetService.execute("stocktake-correction", List.of("PC-EDIT-CUSTODIAN"), correction);
        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-CUSTODIAN')].custodian").value("周洲"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-CUSTODIAN')].name").value("盘点修正改名"));
    }

    @Test
    void editAllowsBlankPurchaseDateAndUpdatesSnAndImage() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-EDIT-OPTIONAL","name":"可选日期资产","category":"电脑","location":"总部",
              "purchaseDate":"2026-09-15","sn":"SN-OLD"}}
            """))
            .andExpect(status().isOk());

        String image = "data:image/png;base64,iVBORw0KGgo=";
        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-EDIT-OPTIONAL"],"fields":{"purchaseDate":"","sn":"SN-EDITED","image":"%s"}}
            """.formatted(image)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].purchaseDate").value(""))
            .andExpect(jsonPath("$.items[0].sn").value("SN-EDITED"))
            .andExpect(jsonPath("$.items[0].image").value(image));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-OPTIONAL')].purchaseDate").value(""))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-OPTIONAL')].sn").value("SN-EDITED"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-OPTIONAL')].image").value(image));

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-EDIT-OPTIONAL"],"fields":{"image":"not-an-image"}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-EDIT-OPTIONAL')].image").value(image));
    }

    @Test
    void handoverReceiverCanRejectOnlyTheirOwnPendingHandover() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-HANDOVER-REJECT","name":"交接资产","category":"电脑","location":"总部",
              "owner":"原责任人","ownerSubject":"user-old"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-REJECT"],"fields":{"receiver":"新责任人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk());
        String handoverId = operationId("PC-HANDOVER-REJECT", "HANDOVER");

        mvc.perform(post("/api/assets/commands/handover-reject").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-REJECT"],"fields":{"operationId":"%s","operator":"其他员工",
              "operatorSubject":"user-other","reason":"非本人资产","date":"2026-07-11"}}
            """.formatted(handoverId)))
            .andExpect(status().isForbidden());

        mvc.perform(post("/api/assets/commands/handover-reject").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-REJECT"],"fields":{"operationId":"%s","operator":"新责任人",
              "operatorSubject":"user-new","reason":"设备信息不符","date":"2026-07-11"}}
            """.formatted(handoverId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("原责任人"));

        Integer rejected = jdbc.queryForObject(
            "SELECT COUNT(*) FROM asset_operation_record WHERE operation_id = ? AND operation_status = ?",
            Integer.class, handoverId, "已打回");
        org.assertj.core.api.Assertions.assertThat(rejected).isEqualTo(1);
    }

    @Test
    void administratorCanRecoverAssetsBlockedByPendingSignature() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-ADMIN-STATUS","name":"流程资产","category":"电脑","location":"总部",
              "owner":"原使用人","ownerSubject":"user-old","company":"原公司","department":"原部门"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-STATUS"],"fields":{"receiver":"新使用人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("交接待签字"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-STATUS"],"fields":{"targetStatus":"领用","note":"交接流程由管理员回收","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("新使用人"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-new"))
            .andExpect(jsonPath("$.items[0].lifecycle[3][3]").value("管理员"))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-STATUS"],"fields":{"receiver":"最终使用人","receiverSubject":"user-final",
              "location":"总部","handoverType":"员工交接","date":"2026-07-11"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("交接待签字"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-STATUS"],"fields":{"targetStatus":"空闲","note":"交接卡住，管理员处理","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].owner").value("未分配"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value(""))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());

        mvc.perform(get("/api/asset-operations").param("type", "HANDOVER"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("已终止"))
            .andExpect(jsonPath("$.items[0].cancellationReason").value("交接卡住，管理员处理"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-STATUS"],"fields":{"targetStatus":"空闲","operator":"管理员"}}
            """))
            .andExpect(status().isBadRequest());
    }

    @Test
    void administratorReassignmentClearsStaleOffboardingFlags() throws Exception {
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-OFFBOARD-RECEIVE", "交接待签字",
            """
            {"id":"PC-OFFBOARD-RECEIVE","name":"离职标记回归电脑","category":"电脑","location":"总部",
             "status":"交接待签字","owner":"原使用人","ownerSubject":"user-old","company":"示例公司","department":"原部门",
             "ownerIsOffboarded":true,"legacyOwnerJobStatus":2,"legacyStatusDisplay":"领用中",
             "pendingReceipt":{"owner":"新使用人","ownerSubject":"user-new","location":"总部","department":"新部门"}}
            """,
            1L, java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-OFFBOARD-RECEIVE"],"fields":{"targetStatus":"领用","owner":"王鸣成",
              "ownerSubject":"user-wang","operator":"管理员","note":"重新领用给在职员工","date":"2026-12-07"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].owner").value("王鸣成"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-wang"))
            .andExpect(jsonPath("$.items[0].ownerIsOffboarded").doesNotExist())
            .andExpect(jsonPath("$.items[0].legacyOwnerJobStatus").doesNotExist())
            .andExpect(jsonPath("$.items[0].legacyStatusDisplay").doesNotExist());
    }

    @Test
    void administratorCanReassignOwnerWhileRecoveringPendingSignature() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-ADMIN-OWNER","name":"待签交接资产","category":"电脑","location":"总部",
              "owner":"原使用人","ownerSubject":"user-old","company":"原公司","department":"原部门"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-OWNER"],"fields":{"receiver":"待签接收人","receiverSubject":"user-pending",
              "location":"总部","handoverType":"员工交接","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("交接待签字"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-OWNER"],"fields":{"targetStatus":"领用","note":"管理员改派使用人",
              "owner":"最终使用人","ownerSubject":"user-final","email":"final@example.com",
              "department":"财务部","company":"示例公司","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("最终使用人"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-final"))
            .andExpect(jsonPath("$.items[0].email").value("final@example.com"))
            .andExpect(jsonPath("$.items[0].department").value("财务部"))
            .andExpect(jsonPath("$.items[0].company").value("示例公司"))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());
    }

    @Test
    void administratorCanMoveReceiveAndBorrowSignatureBlockedAssetsToAnotherUsageState() throws Exception {
        var signSettings = mapper.createObjectNode();
        signSettings.set("assetReceive", mapper.createObjectNode().put("employeeSign", true));
        signSettings.set("assetBorrow", mapper.createObjectNode().put("employeeSign", true));
        var settings = mapper.createObjectNode();
        settings.set("signSettings", signSettings);
        storeRepository.saveAll(Map.of("assetPortalSelfServiceSettingsV9", settings));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-ADMIN-RECEIVE","name":"待签领用资产","category":"电脑","location":"总部"}}
            """)).andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-RECEIVE"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用待签字"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-RECEIVE"],"fields":{"targetStatus":"借用","note":"领用流程卡住","operator":"管理员","date":"2026-07-12","expectedReturnDate":"2026-08-12"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("借用"))
            .andExpect(jsonPath("$.items[0].owner").value("李雷"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-1"))
            .andExpect(jsonPath("$.items[0].receiveDate").value(""))
            .andExpect(jsonPath("$.items[0].borrowDate").value("2026-07-12"))
            .andExpect(jsonPath("$.items[0].expectedReturnDate").value("2026-08-12"));
        mvc.perform(get("/api/asset-operations").param("type", "RECEIVE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("已终止"))
            .andExpect(jsonPath("$.items[0].cancellationReason").value("领用流程卡住"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-ADMIN-BORROW","name":"待签借用资产","category":"电脑","location":"总部"}}
            """)).andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-BORROW"],"fields":{"borrower":"韩梅梅","borrowerSubject":"user-2",
              "location":"总部","date":"2026-07-10","expectedReturnDate":"2026-07-20"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("借用待签字"));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-ADMIN-BORROW"],"fields":{"targetStatus":"领用","note":"借用流程卡住","operator":"管理员","date":"2026-07-12"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("韩梅梅"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("user-2"))
            .andExpect(jsonPath("$.items[0].borrowDate").value(""))
            .andExpect(jsonPath("$.items[0].expectedReturnDate").value(""));
        mvc.perform(get("/api/asset-operations").param("type", "BORROW"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("已终止"))
            .andExpect(jsonPath("$.items[0].cancellationReason").value("借用流程卡住"));
    }

    @Test
    void administratorCanRecoverApprovalBlockedAssetAndCloseItsApprovalOrder() throws Exception {
        var asset = mapper.createObjectNode()
            .put("id", "PC-APPROVAL-STATUS").put("name", "交接审批资产").put("category", "电脑")
            .put("location", "总部").put("status", "交接审批中")
            .put("owner", "原使用人").put("ownerSubject", "user-old")
            .put("company", "示例公司").put("department", "研发部");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-APPROVAL-STATUS", "交接审批中", asset.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));

        var request = mapper.createObjectNode()
            .put("id", "REQ-APPROVAL-STATUS").put("type", "资产交接").put("status", "审批中")
            .put("applicant", "原使用人").put("applicantSubject", "user-old")
            .put("applicantDirectorySubject", "user-old").put("approvalNo", "AP-APPROVAL-STATUS")
            .put("bizNo", "REQ-APPROVAL-STATUS").put("approvalProvider", "LOCAL")
            .put("executionStatus", "PENDING");
        request.putArray("assetIds").add("PC-APPROVAL-STATUS");
        jdbc.update("INSERT INTO approval_request_record (request_id, request_type, request_status, "
                + "applicant_subject, applicant_directory_subject, approval_no, biz_no, approval_provider, "
                + "execution_status, document, version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "REQ-APPROVAL-STATUS", "资产交接", "审批中", "user-old", "user-old", "AP-APPROVAL-STATUS",
            "REQ-APPROVAL-STATUS", "LOCAL", "PENDING", request.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()), java.sql.Timestamp.from(java.time.Instant.now()));

        var operation = mapper.createObjectNode()
            .put("id", "OP-APPROVAL-STATUS").put("assetId", "PC-APPROVAL-STATUS")
            .put("type", "HANDOVER").put("status", "待签字");
        jdbc.update("INSERT INTO asset_operation_record (operation_id, asset_id, operation_type, operation_status, "
                + "party_subject, previous_party_subject, document, version, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "OP-APPROVAL-STATUS", "PC-APPROVAL-STATUS", "HANDOVER", "待签字", "", "",
            operation.toString(), 1L, java.sql.Timestamp.from(java.time.Instant.now()),
            java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-APPROVAL-STATUS"],"fields":{"targetStatus":"借用","note":"交接审批长期未处理","operator":"管理员","date":"2026-11-18","expectedReturnDate":"2026-12-31"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("借用"))
            .andExpect(jsonPath("$.items[0].owner").value("原使用人"))
            .andExpect(jsonPath("$.items[0].borrowDate").value("2026-11-18"))
            .andExpect(jsonPath("$.items[0].expectedReturnDate").value("2026-12-31"));

        var persistedRequest = mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM approval_request_record WHERE request_id = ?", String.class, "REQ-APPROVAL-STATUS"));
        org.assertj.core.api.Assertions.assertThat(persistedRequest.path("status").asText()).isEqualTo("已取消");
        org.assertj.core.api.Assertions.assertThat(persistedRequest.path("executionStatus").asText()).isEqualTo("NOT_REQUIRED");
        org.assertj.core.api.Assertions.assertThat(persistedRequest.path("adminCancelled").asBoolean()).isTrue();
        org.assertj.core.api.Assertions.assertThat(persistedRequest.path("adminCancelledReason").asText())
            .isEqualTo("交接审批长期未处理");

        var persistedOperation = mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM asset_operation_record WHERE operation_id = ?", String.class, "OP-APPROVAL-STATUS"));
        org.assertj.core.api.Assertions.assertThat(persistedOperation.path("status").asText()).isEqualTo("已终止");
    }

    @Test
    void administratorCanMoveApprovalBlockedAssetToIdleWithoutStableOwnerSubject() throws Exception {
        var asset = mapper.createObjectNode()
            .put("id", "PC-APPROVAL-IDLE").put("name", "审批中无人员标识资产").put("category", "电脑")
            .put("location", "总部").put("status", "领用审批中").put("owner", "历史使用人");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "PC-APPROVAL-IDLE", "领用审批中", asset.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/commands/admin-status").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-APPROVAL-IDLE"],"fields":{"targetStatus":"空闲","note":"历史审批无人员标识，回收空闲","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].owner").value("未分配"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value(""));
    }

    @Test
    void cancellingAStaleHandoverClosesOnlyTheOrderAndCatalogReplacementCannotCreateAnother() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-HANDOVER-STALE","name":"交接资产","category":"电脑","location":"总部",
              "owner":"原责任人","ownerSubject":"user-old"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-STALE"],"fields":{"receiver":"新责任人","receiverSubject":"user-new",
              "location":"总部","handoverType":"员工交接","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[{"id":"PC-HANDOVER-STALE","name":"交接资产","category":"电脑","location":"总部",
              "status":"空闲","owner":"未分配"}]}
            """))
            .andExpect(status().isBadRequest());

        String handoverId = operationId("PC-HANDOVER-STALE", "HANDOVER");
        String document = jdbc.queryForObject("SELECT document FROM asset_record WHERE asset_id = ?", String.class, "PC-HANDOVER-STALE");
        var staleAsset = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(document);
        staleAsset.put("status", "空闲");
        staleAsset.put("owner", "未分配");
        staleAsset.put("ownerSubject", "");
        staleAsset.remove("handoverPreviousStatus");
        staleAsset.remove("handoverPreviousOwner");
        staleAsset.remove("handoverPreviousOwnerSubject");
        jdbc.update("UPDATE asset_record SET status = ?, document = ? WHERE asset_id = ?", "空闲", staleAsset.toString(), "PC-HANDOVER-STALE");

        mvc.perform(post("/api/assets/commands/handover-cancel").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-HANDOVER-STALE"],"fields":{"operationId":"%s","operator":"管理员","date":"2026-07-11"}}
            """.formatted(handoverId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].owner").value("未分配"));

        Integer cancelled = jdbc.queryForObject(
            "SELECT COUNT(*) FROM asset_operation_record WHERE operation_id = ? AND operation_status = ?",
            Integer.class, handoverId, "已取消");
        org.assertj.core.api.Assertions.assertThat(cancelled).isEqualTo(1);
    }

    private String operationId(String assetId, String type) {
        return jdbc.queryForObject("SELECT operation_id FROM asset_operation_record WHERE asset_id = ? AND operation_type = ? "
            + "ORDER BY created_at DESC, operation_id DESC LIMIT 1", String.class, assetId, type);
    }

    private int count(String table) {
        Integer value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    @Test
    void receiveSignaturePersistsTheImageAndRejectRestoresTheAsset() throws Exception {
        var signSettings = mapper.createObjectNode();
        signSettings.set("assetReceive", mapper.createObjectNode().put("employeeSign", true)
            .put("noticeEnabled", true).put("noticeContent", "请核对资产"));
        signSettings.set("assetBorrow", mapper.createObjectNode().put("employeeSign", true));
        var settings = mapper.createObjectNode();
        settings.set("signSettings", signSettings);
        storeRepository.saveAll(Map.of("assetPortalSelfServiceSettingsV9", settings));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-SIGN","name":"签收资产","category":"电脑","location":"总部"}}
            """)).andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-SIGN"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-07-10"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用待签字"));

        mvc.perform(post("/api/assets/commands/receipt-sign").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-SIGN"],"fields":{"operator":"李雷","operatorSubject":"user-1",
              "signatureImage":"data:image/png;base64,AA==","date":"2026-07-11"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"));

        mvc.perform(get("/api/asset-operations").param("type", "RECEIVE"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("已签字"))
            .andExpect(jsonPath("$.items[0].signatureImage").value("data:image/png;base64,AA=="))
            .andExpect(jsonPath("$.items[0].noticeContent").value("请核对资产"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-REJECT","name":"打回资产","category":"电脑","location":"总部"}}
            """)).andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/borrow").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-REJECT"],"fields":{"borrower":"韩梅梅","borrowerSubject":"user-2",
              "location":"总部","date":"2026-07-10","expectedReturnDate":"2026-07-20"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("借用待签字"));
        mvc.perform(post("/api/assets/commands/receipt-reject").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-REJECT"],"fields":{"operator":"韩梅梅","operatorSubject":"user-2",
              "reason":"设备与单据不符","date":"2026-07-11"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"))
            .andExpect(jsonPath("$.items[0].owner").value("未分配"));
    }

    @Test
    void publicAreaHandoverCompletesWithoutAnImpossibleUserSignature() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-PUBLIC","name":"公共区域资产","category":"电脑","location":"总部",
              "owner":"原责任人","ownerSubject":"user-old"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/handover").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-PUBLIC"],"fields":{"receiver":"公共区域","receiverSubject":"asset:public-area",
              "location":"总部","handoverType":"公共交接","date":"2026-07-13"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("asset:public-area"))
            .andExpect(jsonPath("$.items[0].handoverPreviousOwner").doesNotExist());
    }

    @Test
    void publicReceiveDoesNotRequireAnEmployeeAndMarksTheAssetAsPublic() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-PUBLIC-RECEIVE","name":"公共电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-PUBLIC-RECEIVE"],"fields":{"publicReceive":true,"receiveType":"公共领用",
              "location":"总部","company":"示例公司","department":"IT与信息安全组","date":"2026-09-22"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"))
            .andExpect(jsonPath("$.items[0].owner").value("公共领用"))
            .andExpect(jsonPath("$.items[0].ownerSubject").value("asset:public-area"))
            .andExpect(jsonPath("$.items[0].receiveType").value("公共领用"))
            .andExpect(jsonPath("$.items[0].publicReceive").value(true));
    }

    @Test
    void generatesUniqueCodesAndCopiesOnlyFromTheServerSource() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"name":"自动编码一","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.id").value("PC00001"));
        mvc.perform(post("/api/assets/import").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"name":"自动编码二","category":"电脑","location":"总部"},
              {"name":"自动编码三","category":"电脑","location":"总部"}
            ]}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].id").value("PC00002"))
            .andExpect(jsonPath("$.items[1].id").value("PC00003"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"sourceAssetId":"PC00001","item":{"id":"CLIENT-CONTROLLED","name":"服务端复制"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.id").value("PC00004"))
            .andExpect(jsonPath("$.item.name").value("服务端复制"))
            .andExpect(jsonPath("$.item.owner").value("未分配"));
    }

    @Test
    void rejectsCodesOccupiedByLegacyLabelsAndSkipsThemWhenGenerating() throws Exception {
        var legacy = mapper.createObjectNode()
            .put("id", "legacy-asset-code-1")
            .put("assetCode", "PC00001")
            .put("legacyAssetCode", "PC00001")
            .put("name", "旧标签电脑")
            .put("category", "电脑")
            .put("location", "总部")
            .put("owner", "未分配")
            .put("status", "空闲")
            .put("sourceSystem", "bear-rental-ams");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "legacy-asset-code-1", "空闲", legacy.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC00001","name":"重复编码电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"pc00001","name":"大小写重复编码电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"name":"自动避让编码电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.id").value("PC00002"));
    }

    @Test
    void rejectsReplacementRowsThatReuseLegacyLabels() throws Exception {
        var legacy = mapper.createObjectNode()
            .put("id", "legacy-asset-code-2")
            .put("assetCode", "PC00100")
            .put("legacyAssetCode", "PC00100")
            .put("name", "旧标签显示器")
            .put("category", "电脑")
            .put("location", "总部")
            .put("owner", "未分配")
            .put("status", "空闲")
            .put("sourceSystem", "bear-rental-ams");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            "legacy-asset-code-2", "空闲", legacy.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/replace").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[{"id":"PC00100","name":"重复编码显示器","category":"电脑",
              "location":"总部","owner":"未分配","status":"空闲"}]}
            """))
            .andExpect(status().isBadRequest());
    }

    @Test
    void cancelInboundRequiresAnAvailableUnassignedAsset() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-INBOUND-OK","name":"待取消入库资产","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/cancel-inbound").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-INBOUND-OK"],"fields":{"operator":"管理员","date":"2026-07-13"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].inboundStatus").value("已取消"));

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-INBOUND-ASSIGNED","name":"已分配资产","category":"电脑","location":"总部",
              "owner":"李雷","ownerSubject":"user-1"}}
            """))
            .andExpect(status().isOk());
        String document = jdbc.queryForObject(
            "SELECT document FROM asset_record WHERE asset_id = ?", String.class, "PC-INBOUND-ASSIGNED");
        var corrupted = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(document);
        corrupted.put("status", "空闲");
        jdbc.update("UPDATE asset_record SET status = ?, document = ? WHERE asset_id = ?",
            "空闲", mapper.writeValueAsString(corrupted), "PC-INBOUND-ASSIGNED");

        mvc.perform(post("/api/assets/commands/cancel-inbound").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-INBOUND-ASSIGNED"],"fields":{"operator":"管理员","date":"2026-07-13"}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Only unassigned assets can have inbound cancelled: PC-INBOUND-ASSIGNED"));
    }

    @Test
    void importCommandsUsePerAssetOperationsAndAreAtomic() throws Exception {
        mvc.perform(post("/api/assets/import").contentType(MediaType.APPLICATION_JSON).content("""
            {"items":[
              {"id":"PC-IMPORT-1","name":"导入一","category":"电脑","location":"总部"},
              {"id":"PC-IMPORT-2","name":"导入二","category":"电脑","location":"总部"}
            ]}
            """))
            .andExpect(status().isOk());

        mvc.perform(post("/api/assets/commands/update-import").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-IMPORT-1","PC-IMPORT-2"],"fields":{"operations":{
              "PC-IMPORT-1":{"name":"更新一","date":"2026-07-13"},
              "PC-IMPORT-2":{"name":"更新二","date":"2026-07-13"}
            }}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-1')].name").value("更新一"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-2')].name").value("更新二"));

        mvc.perform(post("/api/assets/commands/update-import").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-IMPORT-1","PC-IMPORT-2"],"fields":{"operations":{
              "PC-IMPORT-1":{"name":"不应写入"},
              "PC-EXTRA":{"name":"多余记录"}
            }}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("must exactly match asset ids")));

        mvc.perform(post("/api/assets/commands/receive-import").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-IMPORT-1","PC-IMPORT-2"],"fields":{"operations":{
              "PC-IMPORT-1":{"receiver":"李雷","receiverSubject":"user-1","location":"总部","date":"2026-07-13"},
              "PC-IMPORT-2":{"receiver":"韩梅梅","receiverSubject":"user-2","location":"不存在","date":"2026-07-13"}
            }}}
            """))
            .andExpect(status().isBadRequest());

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-1')].status").value("空闲"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-2')].status").value("空闲"));

        mvc.perform(post("/api/assets/commands/receive-import").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-IMPORT-1","PC-IMPORT-2"],"fields":{"operations":{
              "PC-IMPORT-1":{"receiver":"李雷","receiverSubject":"user-1","location":"总部","date":"2026-07-13"},
              "PC-IMPORT-2":{"receiver":"韩梅梅","receiverSubject":"user-2","location":"总部","date":"2026-07-13"}
            }}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-1')].ownerSubject").value("user-1"))
            .andExpect(jsonPath("$.items[?(@.id == 'PC-IMPORT-2')].ownerSubject").value("user-2"));
    }

    @Test
    void createsAssetWhenAnUnrelatedLegacyLocationIsOutsideTheCatalog() throws Exception {
        insertAsset("LEGACY-1", "历史资产", "5楼", "空闲");

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-NEW","name":"新电脑","category":"电脑","location":"总部","custodian":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.location").value("总部"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void createsAssetWhenAnUnrelatedLegacyCategoryIsOutsideTheCatalog() throws Exception {
        insertAsset("LEGACY-CATEGORY", "历史分类资产", "总部", "空闲", "历史分类");

        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-NEW-CATEGORY","name":"新电脑","category":"电脑","location":"总部","custodian":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.category").value("电脑"));
    }

    @Test
    void resolvesAUniqueLeafLocationToItsShortName() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-FLOOR","name":"五楼电脑","category":"电脑","location":"5楼","custodian":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.item.location").value("5楼"));

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].location").value("5楼"));
    }

    @Test
    void keepsALegacyLeafLocationWhenTheAssetIsEdited() throws Exception {
        insertAsset("LEGACY-EDIT", "历史电脑", "5楼", "空闲");

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["LEGACY-EDIT"],"fields":{
              "name":"历史电脑改名","category":"电脑","location":"5楼","custodian":"管理员",
              "brand":"Lenovo","ownerCompany":"示例公司","purchaseDate":"2026-01-01",
              "purchaseMethod":"采购","date":"2026-11-11"}}
            """))
            .andExpect(status().isOk());

        mvc.perform(get("/api/assets"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].name").value("历史电脑改名"))
            .andExpect(jsonPath("$.items[0].location").value("5楼"));
    }

    @Test
    void recordsDetailedAuditSummaryForAssetEdit() throws Exception {
        insertAsset("AUDIT-EDIT", "审计电脑", "总部", "空闲");

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["AUDIT-EDIT"],"fields":{"name":"审计电脑改名","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());

        assertThat(awaitAuditValue("SELECT summary FROM portal_audit_log "
                + "WHERE request_path = '/api/assets/commands/edit' ORDER BY occurred_at DESC LIMIT 1", "审计电脑（AUDIT-EDIT）"))
            .contains("编辑资产").contains("审计电脑（AUDIT-EDIT）").contains("成功");
    }

    @Test
    void recordsFailureReasonWhenAssetEditIsRejected() throws Exception {
        insertAsset("AUDIT-REJECT", "审计驳回电脑", "总部", "空闲");

        mvc.perform(post("/api/assets/commands/edit").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["AUDIT-REJECT"],"fields":{"name":"审计驳回电脑","owner":"他人"}}
            """))
            .andExpect(status().isBadRequest());

        assertThat(awaitAuditValue("SELECT summary FROM portal_audit_log "
                + "WHERE request_path = '/api/assets/commands/edit' ORDER BY occurred_at DESC LIMIT 1", "审计驳回电脑（AUDIT-REJECT）"))
            .contains("编辑资产").contains("审计驳回电脑（AUDIT-REJECT）")
            .contains("失败：").contains("Workflow fields must be changed");
    }

    @Test
    void rejectsAnUnknownLocationForANewAsset() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-UNKNOWN","name":"未知位置电脑","category":"电脑","location":"不存在的位置"}}
            """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("Asset location is not present in the server catalog: 不存在的位置"));
    }

    @Test
    void closesPendingReturnApprovalWhenAnAdministratorReturnsTheAssetDirectly() throws Exception {
        mvc.perform(post("/api/assets").contentType(MediaType.APPLICATION_JSON).content("""
            {"item":{"id":"PC-APPROVAL-RETURN","name":"待审批退库电脑","category":"电脑","location":"总部"}}
            """))
            .andExpect(status().isOk());
        mvc.perform(post("/api/assets/commands/receive").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-APPROVAL-RETURN"],"fields":{"receiver":"李雷","receiverSubject":"user-1",
              "location":"总部","date":"2026-12-01"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("领用"));

        var request = mapper.createObjectNode()
            .put("id", "REQ-APPROVAL-RETURN").put("type", "资产退还").put("status", "待审批")
            .put("applicant", "李雷").put("applicantSubject", "user-1")
            .put("applicantDirectorySubject", "user-1").put("approvalNo", "AP-APPROVAL-RETURN")
            .put("bizNo", "REQ-APPROVAL-RETURN").put("approvalProvider", "LOCAL")
            .put("executionStatus", "PENDING");
        request.putArray("assetIds").add("PC-APPROVAL-RETURN");
        request.put("returnLocation", "总部").put("returnDate", "2026-12-12");
        jdbc.update("INSERT INTO approval_request_record (request_id, request_type, request_status, "
                + "applicant_subject, applicant_directory_subject, approval_no, biz_no, approval_provider, "
                + "execution_status, document, version, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "REQ-APPROVAL-RETURN", "资产退还", "待审批", "user-1", "user-1", "AP-APPROVAL-RETURN",
            "REQ-APPROVAL-RETURN", "LOCAL", "PENDING", request.toString(), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()), java.sql.Timestamp.from(java.time.Instant.now()));

        mvc.perform(post("/api/assets/commands/return").contentType(MediaType.APPLICATION_JSON).content("""
            {"assetIds":["PC-APPROVAL-RETURN"],"fields":{"location":"总部","date":"2026-12-12","operator":"管理员"}}
            """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items[0].status").value("空闲"));

        var persisted = mapper.readTree(jdbc.queryForObject(
            "SELECT document FROM approval_request_record WHERE request_id = ?", String.class, "REQ-APPROVAL-RETURN"));
        assertThat(persisted.path("status").asText()).isEqualTo("已取消");
        assertThat(persisted.path("executionStatus").asText()).isEqualTo("NOT_REQUIRED");
        assertThat(persisted.path("adminCancelled").asBoolean()).isTrue();
        assertThat(persisted.path("adminCancelledReason").asText()).isEqualTo("管理员已直接处理资产");
    }

    private void insertAsset(String id, String name, String location, String status) throws Exception {
        insertAsset(id, name, location, status, "电脑");
    }

    private void insertAsset(String id, String name, String location, String status, String category) throws Exception {
        var asset = mapper.createObjectNode()
            .put("id", id).put("name", name).put("category", category).put("location", location)
            .put("status", status).put("owner", "未分配");
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) VALUES (?, ?, ?, ?, ?)",
            id, status, mapper.writeValueAsString(asset), 1L,
            java.sql.Timestamp.from(java.time.Instant.now()));
    }

    private String awaitAuditValue(String sql, String expected) throws InterruptedException {
        for (int attempt = 0; attempt < 40; attempt++) {
            List<String> values = jdbc.queryForList(sql, String.class);
            if (!values.isEmpty() && values.get(0).contains(expected)) return values.get(0);
            Thread.sleep(50);
        }
        return "";
    }
}
