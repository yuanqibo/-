package team.acg.access.assets.audit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AuditActionCatalogTest {
    @Test
    void mapsAssetCommandsToBusinessActions() {
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/receive"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "领用", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/borrow-return"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "借用归还", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/handover"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "交接", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/edit"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "编辑资产", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/batch-edit"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "批量修改资产", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/commands/admin-status"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "调整资产状态", "资产", ""));
    }

    @Test
    void extractsTargetIdsFromPaths() {
        assertThat(AuditActionCatalog.resolve("POST", "/api/business-data/requests/REQ-1/decision"))
            .isEqualTo(new AuditActionCatalog.Action("审批", "审批申请", "申请单", "REQ-1"));
        assertThat(AuditActionCatalog.resolve("POST", "/api/business-data/stocktakes/ST-9/items/A-7/count"))
            .isEqualTo(new AuditActionCatalog.Action("盘点", "盘点计数", "资产", "A-7"));
        assertThat(AuditActionCatalog.resolve("DELETE", "/api/system/forms/FORM-3"))
            .isEqualTo(new AuditActionCatalog.Action("系统设置", "删除表单", "表单", "FORM-3"));
    }

    @Test
    void fallsBackToModuleAndHttpMethod() {
        assertThat(AuditActionCatalog.resolve("POST", "/api/unknown/action"))
            .isEqualTo(new AuditActionCatalog.Action("其他", "新增", "请求", ""));
        assertThat(AuditActionCatalog.resolve("PUT", "/api/config/custom"))
            .isEqualTo(new AuditActionCatalog.Action("系统设置", "修改", "请求", ""));
    }

    @Test
    void resolvesActionsWithoutPathParameters() {
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets/import"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "导入资产", "资产", ""));
        assertThat(AuditActionCatalog.resolve("POST", "/api/assets"))
            .isEqualTo(new AuditActionCatalog.Action("资产", "新增资产", "资产", ""));
    }
}
