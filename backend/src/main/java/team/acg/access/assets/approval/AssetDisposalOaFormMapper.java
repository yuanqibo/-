package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import team.acg.access.assets.auth.RequestIdentityService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

@Component
public class AssetDisposalOaFormMapper implements OaApprovalFormMapper {
    private static final String REQUEST_TYPE = "资产处置";

    @Override
    public boolean supports(String requestType) {
        return REQUEST_TYPE.equals(text(requestType));
    }

    @Override
    public OaApprovalForm map(ObjectNode request, RequestIdentityService.Identity identity,
                              OaApprovalClient.OaUser oaUser, List<JsonNode> assets) {
        if (assets == null || assets.isEmpty()) {
            throw new IllegalArgumentException("资产处置申请必须包含至少一项资产");
        }
        String oaUserId = numeric(oaUser.id(), "OA 用户 ID");
        String oaDepartmentId = numeric(oaUser.departmentId(), "OA 部门 ID");
        String applicantName = text(request.path("applicant").asText(""));
        if (applicantName.isEmpty() && identity != null) applicantName = text(identity.name());

        List<OaApprovalForm.OaField> main = new ArrayList<>();
        main.add(field("czzt", company(request, assets), false));
        main.add(field("zclx", "2", false));
        main.add(field("sqr", oaUserId, true));
        main.add(field("gh", text(oaUser.workcode()), false));
        main.add(field("sqrq", applicationDate(request), false));
        main.add(field("bm", oaDepartmentId, true));
        main.add(field("lcbh", "", false));
        main.add(field("sqsy", purpose(request, assets.size()), false));
        main.add(field("yzczjz", originalValue(assets), true));
        main.add(field("zjzcjz", "0", true));

        List<List<OaApprovalForm.OaField>> details = new ArrayList<>();
        for (JsonNode asset : assets) {
            String name = required(asset.path("name").asText(""), "资产名称");
            String assetCode = assetCode(asset);
            List<OaApprovalForm.OaField> row = new ArrayList<>();
            row.add(field("bfzcmc", name, false));
            row.add(field("bz", assetNote(asset), false));
            row.add(field("zcbh", assetCode, false));
            row.add(field("zcmc", assetCode, false));
            row.add(field("dj", price(asset), true));
            row.add(field("zjfy", "0", true));
            row.add(field("sl", "1", true));
            details.add(List.copyOf(row));
        }

        String requestName = "固定资产处置申请-" + (applicantName.isEmpty() ? "员工" : applicantName)
            + "-" + assets.size() + "项";
        return new OaApprovalForm(requestName, List.copyOf(main), List.copyOf(details));
    }

    private String company(ObjectNode request, List<JsonNode> assets) {
        String company = text(request.path("company").asText(""));
        if (!company.isEmpty()) return company;
        for (JsonNode asset : assets) {
            String value = text(asset.path("ownerCompany").asText(""));
            if (!value.isEmpty()) return value;
            value = text(asset.path("company").asText(""));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private String purpose(ObjectNode request, int assetCount) {
        List<String> lines = new ArrayList<>();
        String description = text(request.path("description").asText(""));
        if (!description.isEmpty()) lines.add(description);
        lines.add("申请单号：" + text(request.path("id").asText("")));
        lines.add("处置类型：" + text(request.path("disposalType").asText("")));
        lines.add("处置数量：" + assetCount + " 项");
        String returnDate = text(request.path("returnDate").asText(""));
        if (!returnDate.isEmpty()) lines.add("退租日期：" + returnDate);
        return String.join("\n", lines);
    }

    private String applicationDate(ObjectNode request) {
        String value = text(request.path("date").asText(""));
        if (value.isEmpty()) return LocalDate.now().toString();
        try {
            return LocalDate.parse(value).toString();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("处置申请日期格式必须为 yyyy-MM-dd: " + value, error);
        }
    }

    private String originalValue(List<JsonNode> assets) {
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode asset : assets) {
            total = total.add(new BigDecimal(price(asset)));
        }
        return total.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String price(JsonNode asset) {
        String value = text(asset.path("price").asText(""));
        if (value.isEmpty()) return "0";
        try {
            return new BigDecimal(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
        } catch (NumberFormatException error) {
            return "0";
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

    private String assetNote(JsonNode asset) {
        List<String> parts = new ArrayList<>();
        addPart(parts, "分类", asset.path("category").asText(""));
        addPart(parts, "序列号", asset.path("sn").asText(""));
        String applicationStatus = text(asset.path("disposalPreviousStatus").asText(""));
        if (applicationStatus.isEmpty()) applicationStatus = asset.path("status").asText("");
        addPart(parts, "申请时状态", applicationStatus);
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

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
