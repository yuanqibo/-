package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import team.acg.access.assets.auth.RequestIdentityService;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

@Component
public class AssetReceiveOaFormMapper implements OaApprovalFormMapper {
    private static final String REQUEST_TYPE = "资产领用";
    private final String publicBaseUrl;

    public AssetReceiveOaFormMapper(@Value("${asset-portal.public-base-url:}") String publicBaseUrl) {
        this.publicBaseUrl = stripTrailingSlash(publicBaseUrl);
    }

    @Override
    public boolean supports(String requestType) {
        return REQUEST_TYPE.equals(text(requestType));
    }

    @Override
    public OaApprovalForm map(ObjectNode request, RequestIdentityService.Identity identity,
                              OaApprovalClient.OaUser oaUser, List<JsonNode> assets) {
        if (assets == null || assets.isEmpty()) {
            throw new IllegalArgumentException("资产领用申请必须包含至少一项资产");
        }
        String oaUserId = numeric(oaUser.id(), "OA 用户 ID");
        String oaDepartmentId = numeric(oaUser.departmentId(), "OA 部门 ID");
        String applicantName = text(request.path("applicant").asText(""));
        if (applicantName.isEmpty() && identity != null) applicantName = text(identity.name());
        String applicationDate = applicationDate(request);
        String receiveDate = receiveDate(request);
        String location = text(request.path("receiveLocation").asText(""));
        String assetSummary = assets.size() == 1
            ? required(assets.get(0).path("name").asText(""), "资产名称")
            : "共 " + assets.size() + " 项，见明细";

        List<OaApprovalForm.OaField> main = new ArrayList<>();
        main.add(field("sqr", oaUserId, true));
        main.add(field("gh", text(oaUser.workcode()), false));
        main.add(field("bm", oaDepartmentId, true));
        main.add(field("sqrq", applicationDate, false));
        main.add(field("lcbh", "", false));
        main.add(field("sqsy", purpose(request, assets.size(), receiveDate, location), false));
        main.add(field("lyzcmc", assetSummary, false));
        main.add(field("gdzclx", "2", false));

        List<List<OaApprovalForm.OaField>> details = new ArrayList<>();
        for (JsonNode asset : assets) {
            String name = required(asset.path("name").asText(""), "资产名称");
            String assetCode = assetCode(asset);
            List<OaApprovalForm.OaField> row = new ArrayList<>();
            row.add(field("lyzcmc", name, false));
            row.add(field("syr", oaUserId, true));
            row.add(field("sybm", oaDepartmentId, true));
            // OA 602 明细表的“资产编号”列绑定 zcmc；zcbh 保留兼容。
            row.add(field("zcmc", assetCode, false));
            row.add(field("zcbh", assetCode, false));
            row.add(field("ggxh", specification(asset), false));
            row.add(field("cfdd", location, false));
            row.add(field("bz", assetNote(asset), false));
            row.add(field("sl", "1", false));
            details.add(List.copyOf(row));
        }

        String requestName = "固定资产领用申请-" + (applicantName.isEmpty() ? "员工" : applicantName)
            + "-" + assets.size() + "项";
        return new OaApprovalForm(requestName, List.copyOf(main), List.copyOf(details));
    }

    private String purpose(ObjectNode request, int assetCount, String receiveDate, String location) {
        List<String> lines = new ArrayList<>();
        String reason = text(request.path("reason").asText(""));
        if (!reason.isEmpty()) lines.add(reason);
        lines.add("申请单号：" + text(request.path("id").asText("")));
        String operator = text(request.path("operator").asText(""));
        if (!operator.isEmpty()) lines.add("经办人：" + operator);
        lines.add("领用数量：" + assetCount + " 项");
        lines.add("领用日期：" + receiveDate);
        if (!location.isEmpty()) lines.add("领用位置：" + location);
        String id = text(request.path("id").asText(""));
        if (!publicBaseUrl.isEmpty() && !id.isEmpty()) {
            lines.add("详情：" + publicBaseUrl + "/?approvalRequest="
                + URLEncoder.encode(id, StandardCharsets.UTF_8));
        }
        return String.join("\n", lines);
    }

    private String applicationDate(ObjectNode request) {
        String value = text(request.path("date").asText(""));
        if (value.isEmpty()) value = text(request.path("receiveDate").asText(""));
        return normalizeDate(value, "申请日期");
    }

    private String receiveDate(ObjectNode request) {
        String value = text(request.path("receiveDate").asText(""));
        if (value.isEmpty()) value = text(request.path("date").asText(""));
        return normalizeDate(value, "领用日期");
    }

    private String normalizeDate(String value, String label) {
        if (value.isEmpty()) return LocalDate.now().toString();
        try {
            return LocalDate.parse(value).toString();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("资产" + label + "格式必须为 yyyy-MM-dd: " + value, error);
        }
    }

    private String assetCode(JsonNode asset) {
        String code = text(asset.path("assetCode").asText(""));
        if (code.isEmpty()) code = text(asset.path("legacyAssetCode").asText(""));
        if (code.isEmpty()) {
            throw new IllegalArgumentException("资产缺少资产编码，无法发起 OA 审批: "
                + text(asset.path("id").asText("")));
        }
        return code;
    }

    private String specification(JsonNode asset) {
        String brand = text(asset.path("brand").asText(""));
        String model = text(asset.path("model").asText(""));
        if (brand.isEmpty()) return model;
        if (model.isEmpty()) return brand;
        return brand + " " + model;
    }

    private String assetNote(JsonNode asset) {
        List<String> parts = new ArrayList<>();
        addPart(parts, "分类", asset.path("category").asText(""));
        addPart(parts, "序列号", asset.path("sn").asText(""));
        addPart(parts, "申请时状态", asset.path("status").asText(""));
        addPart(parts, "资产标签", asset.path("assetTag").asText(""));
        return String.join("；", parts);
    }

    private void addPart(List<String> parts, String label, String value) {
        String normalized = text(value);
        if (!normalized.isEmpty()) parts.add(label + "：" + normalized);
    }

    private static OaApprovalForm.OaField field(String name, String value, boolean number) {
        return new OaApprovalForm.OaField(name, value == null ? "" : value, number);
    }

    private static String numeric(String value, String label) {
        String normalized = required(value, label);
        if (!normalized.matches("\\d+")) throw new IllegalArgumentException(label + " 必须为数字: " + normalized);
        return normalized;
    }

    private static String required(String value, String label) {
        String normalized = text(value);
        if (normalized.isEmpty()) throw new IllegalArgumentException(label + "不能为空");
        return normalized;
    }

    private static String stripTrailingSlash(String value) {
        String normalized = text(value);
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
