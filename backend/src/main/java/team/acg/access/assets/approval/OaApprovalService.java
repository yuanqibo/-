package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;
import team.acg.access.assets.asset.AssetService;
import team.acg.access.assets.auth.RequestIdentityService;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OaApprovalService {
    private final OaApprovalProperties properties;
    private final OaApprovalClient client;
    private final AssetService assetService;
    private final ObjectMapper mapper;
    private final List<OaApprovalFormMapper> formMappers;

    public OaApprovalService(OaApprovalProperties properties, OaApprovalClient client,
                             AssetService assetService, ObjectMapper mapper,
                             List<OaApprovalFormMapper> formMappers) {
        this.properties = properties;
        this.client = client;
        this.assetService = assetService;
        this.mapper = mapper;
        this.formMappers = List.copyOf(formMappers);
    }

    @PostConstruct
    void validateConfiguration() {
        if (!properties.isEnabled()) return;
        properties.normalizedBaseUrl();
        properties.validateWorkflows();
        if (properties.getWorkflows().isEmpty()) {
            if (properties.getWorkflowId() <= 0) {
                throw new IllegalStateException("OA_APPROVAL_WORKFLOW_ID must be a positive workflow id");
            }
            if (text(properties.getDetailTable()).isEmpty()) {
                throw new IllegalStateException("OA approval detail table is required");
            }
        }
        if (formMappers.isEmpty()) {
            throw new IllegalStateException("No OA approval form mapper is available");
        }
    }

    public boolean enabled() {
        return properties.isEnabled();
    }

    public boolean supports(String requestType) {
        return properties.workflowFor(requestType) != null
            && formMappers.stream().anyMatch(value -> value.supports(requestType));
    }

    public StartResult start(ObjectNode request, RequestIdentityService.Identity identity) {
        if (!enabled()) throw new IllegalStateException("OA approval integration is disabled");
        String requestType = text(request.path("type").asText(""));
        OaApprovalFormMapper formMapper = formMappers.stream()
            .filter(value -> value.supports(requestType))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException(
                "OA approval is not configured for request type: " + requestType));
        OaApprovalProperties.Workflow workflow = properties.workflowFor(requestType);
        if (workflow == null) {
            throw new IllegalStateException("OA approval workflow is not configured for request type: " + requestType);
        }
        String employeeCode = text(request.path("applicantEmployeeCode").asText(""));
        if (employeeCode.isEmpty()) {
            throw new IllegalStateException("申请人缺少工号，无法发起 OA 审批");
        }

        OaApprovalClient.OaUser oaUser = client.resolveUser(employeeCode);
        List<String> assetIds = requestAssetIds(request);
        List<JsonNode> assets = orderedAssets(assetIds);
        OaApprovalForm form = formMapper.map(request, identity, oaUser, assets);
        ObjectNode payload = payload(form, oaUser, workflow);
        String requestId = client.createProcessWithDetailTable(payload);
        return new StartResult(requestId, oaUser, form.requestName());
    }

    private ObjectNode payload(OaApprovalForm form, OaApprovalClient.OaUser oaUser,
                               OaApprovalProperties.Workflow workflow) {
        String detailTable = workflow.getDetailTable();
        ObjectNode payload = mapper.createObjectNode();
        payload.put("workflowId", workflow.getWorkflowId());
        payload.put("requestName", form.requestName());
        payload.put("requestLevel", "0");
        payload.put("oaUserCode", oaUser.id());
        payload.put("adminCreate", false);
        payload.put("stayAtTheCurrentNode", false);

        ArrayNode mainRoot = payload.putObject("mainData").putArray("root");
        form.mainFields().forEach(field -> mainRoot.add(field(field)));

        ObjectNode detailData = payload.putObject("detailData");
        ObjectNode table = detailData.putArray("root").addObject();
        table.put("tableDBName", detailTable);
        ArrayNode records = table.putArray("workflowRequestTableRecords");
        for (List<OaApprovalForm.OaField> row : form.detailRows()) {
            ArrayNode fields = records.addArray();
            row.forEach(field -> fields.add(field(field)));
        }
        return payload;
    }

    private ObjectNode field(OaApprovalForm.OaField field) {
        ObjectNode value = mapper.createObjectNode();
        value.put("fieldName", field.fieldName());
        value.put("fieldValue", field.fieldValue());
        value.put("typeIsNumber", field.typeIsNumber());
        return value;
    }

    private List<String> requestAssetIds(ObjectNode request) {
        String requestType = text(request.path("type").asText(""));
        int maxAssets = "资产处置".equals(requestType) ? 500 : 100;
        JsonNode values = request.path("assetIds");
        if (!values.isArray() || values.isEmpty() || values.size() > maxAssets) {
            throw new IllegalArgumentException(requestType + "申请必须包含 1 到 " + maxAssets + " 项资产");
        }
        List<String> ids = new ArrayList<>();
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        values.forEach(value -> {
            String id = text(value.asText(""));
            if (id.isEmpty() || !unique.add(id)) {
                throw new IllegalArgumentException(requestType + "申请包含无效或重复的资产 ID");
            }
            ids.add(id);
        });
        return List.copyOf(ids);
    }

    private List<JsonNode> orderedAssets(List<String> assetIds) {
        Map<String, JsonNode> assetsById = assetService.findByIds(assetIds).stream()
            .collect(Collectors.toMap(value -> value.path("id").asText(""), Function.identity(),
                (left, right) -> left));
        List<JsonNode> ordered = new ArrayList<>();
        for (String id : assetIds) {
            JsonNode asset = assetsById.get(id);
            if (asset == null) {
                throw new IllegalArgumentException("资产不存在或不可读取，无法发起 OA 审批: " + id);
            }
            ordered.add(asset);
        }
        return List.copyOf(ordered);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record StartResult(String requestId, OaApprovalClient.OaUser oaUser, String requestName) {}
}
