package team.acg.access.assets.audit;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class AuditActionCatalog {
    private static final List<Rule> RULES = List.of(
        rule("POST", "/api/assets/commands/([^/]+)", "资产", "$1", "资产", 0),
        rule("POST", "/api/assets/import", "资产", "导入资产", "资产", 0),
        rule("POST", "/api/assets/replace", "资产", "替换资产", "资产", 0),
        rule("POST", "/api/assets", "资产", "新增资产", "资产", 0),
        rule("PUT", "/api/assets/([^/]+)", "资产", "编辑资产", "资产", 1),
        rule("PATCH", "/api/assets/([^/]+)", "资产", "编辑资产", "资产", 1),
        rule("DELETE", "/api/assets/([^/]+)", "资产", "删除资产", "资产", 1),
        rule("POST", "/api/business-data/requests", "审批", "提交申请", "申请单", 0),
        rule("POST", "/api/business-data/requests/([^/]+)/decision", "审批", "审批申请", "申请单", 1),
        rule("POST", "/api/business-data/stocktakes", "盘点", "新增盘点单", "盘点单", 0),
        rule("PATCH", "/api/business-data/stocktakes/([^/]+)", "盘点", "修改盘点单", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/withdraw", "盘点", "撤回盘点单", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/items/([^/]+)/count", "盘点", "盘点计数", "资产", 2),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/items/([^/]+)/exception/resolve", "盘点", "处理盘点异常", "资产", 2),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/gains", "盘点", "登记盘盈", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/items/([^/]+)/review", "盘点", "盘点复核", "资产", 2),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/items/review", "盘点", "批量盘点复核", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/employee-submit", "盘点", "员工提交盘点", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/complete", "盘点", "完成盘点", "盘点单", 1),
        rule("POST", "/api/business-data/stocktakes/([^/]+)/settle", "盘点", "盘点结算", "盘点单", 1),
        rule("POST", "/api/asset-disposals", "处置", "新增处置单", "处置单", 0),
        rule("POST", "/api/asset-disposals/([^/]+)/sync", "处置", "同步处置", "处置单", 1),
        rule("PATCH", "/api/asset-disposals/([^/]+)/complete", "处置", "完成处置", "处置单", 1),
        rule("POST", "/api/asset-disposals/([^/]+)/cancel", "处置", "取消处置", "处置单", 1),
        rule("POST", "/api/asset-disposals/([^/]+)/confirm-return", "处置", "确认退租", "处置单", 1),
        rule("POST", "/api/business-data/consumables", "耗材", "新增耗材", "耗材", 0),
        rule("POST", "/api/business-data/consumables/([^/]+)/adjust", "耗材", "调整耗材", "耗材", 1),
        rule("POST", "/api/business-data/repairs", "维修", "新增维修单", "维修单", 0),
        rule("PATCH", "/api/business-data/repairs/([^/]+)", "维修", "更新维修单", "维修单", 1),
        rule("POST", "/api/business-data/contracts", "合同", "新增合同", "合同", 0),
        rule("POST", "/api/system/integrations", "系统设置", "新增系统对接", "对接配置", 0),
        rule("PUT", "/api/system/integrations/([^/]+)", "系统设置", "修改系统对接", "对接配置", 1),
        rule("POST", "/api/system/forms", "系统设置", "新增表单", "表单", 0),
        rule("PUT", "/api/system/forms/([^/]+)", "系统设置", "修改表单", "表单", 1),
        rule("DELETE", "/api/system/forms/([^/]+)", "系统设置", "删除表单", "表单", 1),
        rule("POST", "/api/system/legacy-asset-sync/full-sync", "系统设置", "触发 AMS 全量复核", "同步任务", 0),
        rule("PUT", "/api/config/catalog/([^/]+)", "系统设置", "修改目录配置", "配置", 1),
        rule("PUT", "/api/config/settings/([^/]+)", "系统设置", "修改系统设置", "配置", 1),
        rule("POST", "/api/store", "系统设置", "修改应用数据", "配置", 0)
    );

    private AuditActionCatalog() {}

    static Action resolve(String method, String path) {
        String normalizedMethod = text(method).toUpperCase();
        String normalizedPath = normalizePath(path);
        for (Rule rule : RULES) {
            if (!rule.method().equals(normalizedMethod)) continue;
            Matcher matcher = rule.pattern().matcher(normalizedPath);
            if (!matcher.matches()) continue;
            String action = rule.action();
            if (action.contains("$1") && matcher.groupCount() >= 1) {
                action = action.replace("$1", commandLabel(matcher.group(1)));
            }
            String targetId = rule.targetGroup() > 0 ? text(matcher.group(rule.targetGroup())) : "";
            return new Action(rule.module(), action, rule.targetType(), targetId);
        }
        return new Action(fallbackModule(normalizedPath), methodLabel(normalizedMethod), "请求", "");
    }

    private static Rule rule(String method, String pattern, String module, String action, String targetType, int targetGroup) {
        return new Rule(method, Pattern.compile(pattern), module, action, targetType, targetGroup);
    }

    private static String normalizePath(String path) {
        String value = text(path);
        int query = value.indexOf('?');
        if (query >= 0) value = value.substring(0, query);
        while (value.length() > 1 && value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    private static String commandLabel(String command) {
        return switch (text(command)) {
            case "receive" -> "领用";
            case "return" -> "退库";
            case "borrow" -> "借用";
            case "borrow-return" -> "借用归还";
            case "handover" -> "交接";
            case "admin-status" -> "管理员状态调整";
            case "inbound" -> "入库";
            case "disposal" -> "处置";
            case "cancel" -> "取消";
            case "sign" -> "签字";
            case "extend" -> "延期";
            default -> "资产操作（" + text(command) + "）";
        };
    }

    private static String fallbackModule(String path) {
        if (path.startsWith("/api/assets")) return "资产";
        if (path.startsWith("/api/business-data")) return "业务";
        if (path.startsWith("/api/asset-disposals")) return "处置";
        if (path.startsWith("/api/system")) return "系统设置";
        if (path.startsWith("/api/config") || path.startsWith("/api/store")) return "系统设置";
        return "其他";
    }

    private static String methodLabel(String method) {
        return switch (method) {
            case "POST" -> "新增";
            case "PUT" -> "修改";
            case "PATCH" -> "更新";
            case "DELETE" -> "删除";
            default -> method;
        };
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    record Action(String module, String action, String targetType, String targetId) {}

    private record Rule(String method, Pattern pattern, String module, String action, String targetType, int targetGroup) {}
}
