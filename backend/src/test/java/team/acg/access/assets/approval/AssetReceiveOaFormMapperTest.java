package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AssetReceiveOaFormMapperTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AssetReceiveOaFormMapper formMapper =
        new AssetReceiveOaFormMapper("https://asset.acg.team");

    @Test
    void writesTheOperatorIntoTheOaSummary() {
        ObjectNode request = mapper.createObjectNode();
        request.put("id", "REQ-TEST-1");
        request.put("applicant", "王振普");
        request.put("date", "2026-10-26");
        request.put("receiveDate", "2026-10-26");
        request.put("receiveLocation", "杭州公司");
        request.put("reason", "测试");
        request.put("operator", "袁其博");

        OaApprovalForm form = formMapper.map(request, null,
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"),
            List.of(asset("010400002", "Wacom数位板")));

        String summary = field(form, "sqsy");
        assertThat(summary).contains("经办人：袁其博");
        assertThat(summary).contains("申请单号：REQ-TEST-1");
        assertThat(summary).contains("领用数量：1 项");
        assertThat(summary).contains("领用日期：2026-10-26");
        assertThat(summary).contains("领用位置：杭州公司");
    }

    @Test
    void stillMapsTheMainAndDetailFieldsForTheReceiveWorkflow() {
        ObjectNode request = mapper.createObjectNode();
        request.put("id", "REQ-TEST-2");
        request.put("applicant", "王振普");
        request.put("date", "2026-10-26");
        request.put("receiveDate", "2026-10-26");
        request.put("receiveLocation", "杭州公司");
        request.put("reason", "测试");

        ArrayNode assets = mapper.createArrayNode();
        assets.add(asset("010400002", "Wacom数位板"));
        assets.add(asset("010500117", "AOC 24寸"));

        OaApprovalForm form = formMapper.map(request, null,
            new OaApprovalClient.OaUser("1437", "AG02101", "39", "王振普"), List.of(assets.get(0), assets.get(1)));

        assertThat(field(form, "sqr")).isEqualTo("1437");
        assertThat(field(form, "bm")).isEqualTo("39");
        assertThat(field(form, "lcbh")).isEmpty();
        assertThat(form.detailRows()).hasSize(2);
        assertThat(form.detailRows().get(0))
            .anySatisfy(field -> {
                assertThat(field.fieldName()).isEqualTo("zcmc");
                assertThat(field.fieldValue()).isEqualTo("010400002");
            });
        assertThat(form.detailRows().get(0))
            .anySatisfy(field -> {
                assertThat(field.fieldName()).isEqualTo("zcbh");
                assertThat(field.fieldValue()).isEqualTo("010400002");
            });
        assertThat(form.detailRows().get(1))
            .anySatisfy(field -> {
                assertThat(field.fieldName()).isEqualTo("zcmc");
                assertThat(field.fieldValue()).isEqualTo("010500117");
            });
        assertThat(form.detailRows().get(1))
            .anySatisfy(field -> {
                assertThat(field.fieldName()).isEqualTo("zcbh");
                assertThat(field.fieldValue()).isEqualTo("010500117");
            });
    }

    private JsonNode asset(String code, String name) {
        ObjectNode asset = mapper.createObjectNode();
        asset.put("id", "legacy-asset-" + code);
        asset.put("name", name);
        asset.put("assetCode", code);
        asset.put("legacyAssetCode", code);
        asset.put("brand", "测试品牌");
        asset.put("model", name);
        asset.put("category", "数位板");
        asset.put("status", "空闲");
        return asset;
    }

    private String field(OaApprovalForm form, String name) {
        return form.mainFields().stream()
            .filter(item -> name.equals(item.fieldName()))
            .map(OaApprovalForm.OaField::fieldValue)
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing OA field: " + name));
    }
}
