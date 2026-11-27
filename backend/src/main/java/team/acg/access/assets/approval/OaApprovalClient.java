package team.acg.access.assets.approval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class OaApprovalClient {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OaApprovalClient.class);
    public static final String USER_INFO_PATH = "/oaApproval/getOaUserInfo";
    public static final String CREATE_WITH_DETAIL_PATH = "/createProcessWithDetailTable";
    public static final String STATUS_PATH = "/getOaMessageApprovalRecordByRequestId";
    public static final String CURRENT_OPERATORS_PATH = "/getProcessOperatorListByOaIds";
    public static final String PROCESS_NUMBERS_PATH = "/getProcessNumberListByOaIds";
    private final OaApprovalProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public OaApprovalClient(OaApprovalProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        Duration timeout = properties.getRequestTimeout() == null
            ? Duration.ofSeconds(10) : properties.getRequestTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public OaUser resolveUser(String employeeCode) {
        String code = required(employeeCode, "OA approval employee code is required");
        JsonNode response = post(USER_INFO_PATH, code, "text/plain; charset=UTF-8");
        JsonNode data = response.path("data");
        String id = required(data.path("id").asText(""), "OA user lookup returned no user id");
        return new OaUser(id, text(data.path("workcode").asText(code)),
            text(data.path("departmentid").asText("")), text(data.path("name").asText("")));
    }

    public String createProcessWithDetailTable(ObjectNode payload) {
        if (payload == null || !payload.path("detailData").isObject()) {
            throw new IllegalArgumentException("OA approval detailData must be a JSON object");
        }
        long workflowId = payload.path("workflowId").asLong(0);
        if (workflowId <= 0) throw new IllegalArgumentException("OA approval workflowId is required");
        JsonNode response = post(CREATE_WITH_DETAIL_PATH, payload.toString(),
            "application/json; charset=UTF-8");
        String requestId = required(response.path("data").asText(""),
            "OA approval creation returned no requestId");
        // The gateway can answer success=true with a sentinel such as -4 when OA
        // rejects the form (for example an over-long detail field). Treat only a
        // positive numeric id as a created process so the local order rolls back.
        if (!requestId.matches("[1-9]\\d*")) {
            throw new OaApprovalException("OA approval creation returned an invalid requestId: " + requestId
                + " (workflowId=" + workflowId + ", msg=" + abbreviate(response.path("msg").asText("")) + ")");
        }
        return requestId;
    }

    public OaStatus getStatus(String requestId) {
        String id = required(requestId, "OA approval requestId is required");
        JsonNode response = post(STATUS_PATH + "?requestId="
            + java.net.URLEncoder.encode(id, StandardCharsets.UTF_8), null, null);
        JsonNode data = response.path("data");
        String returnedId = required(data.path("requestId").asText(""),
            "OA approval status returned no requestId");
        if (!id.equals(returnedId)) {
            throw new IllegalStateException("OA approval status requestId mismatch: " + returnedId);
        }
        int oaStatus = data.path("oaStatus").asInt(-1);
        if (oaStatus < 0 || oaStatus > 3) {
            throw new IllegalStateException("OA approval status is outside the documented range: " + oaStatus);
        }
        return new OaStatus(returnedId, oaStatus, data.path("createId").asLong(0),
            text(data.path("workFlowId").asText("")), text(data.path("messageJson").asText("")),
            data.path("id").asLong(0), data.path("createTime").asLong(0), data.path("updateTime").asLong(0));
    }

    /**
     * Reads the authoritative workflow state from OA itself. The gateway's
     * message-approval record is only updated when someone acts on the DingTalk
     * card; an approver working inside OA leaves that record at oaStatus=0.
     * The OA WebService is read-only and does not require an OA session for this
     * request, so it is safe to use as the reconciliation source.
     */
    public OaWorkflowStatus workflowStatus(String requestId, long oaUserId) {
        String id = required(requestId, "OA approval requestId is required");
        if (oaUserId <= 0) throw new IllegalArgumentException("OA user id is required to read the workflow");
        String endpoint = text(properties.getWorkflowServiceUrl());
        if (endpoint.isEmpty()) throw new IllegalStateException("OA workflow service URL is not configured");

        String soap = "<soapenv:Envelope xmlns:soapenv=\"http://schemas.xmlsoap.org/soap/envelope/\""
            + " xmlns:web=\"webservices.services.weaver.com.cn\"><soapenv:Body>"
            + "<web:getWorkflowRequest><web:in0>" + id + "</web:in0><web:in1>" + oaUserId
            + "</web:in1><web:in2>0</web:in2></web:getWorkflowRequest>"
            + "</soapenv:Body></soapenv:Envelope>";
        String xml = postXml(endpoint, soap);
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            Document document = factory.newDocumentBuilder()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            NodeList outNodes = document.getElementsByTagNameNS("*", "out");
            if (outNodes.getLength() == 0) {
                throw new OaApprovalException("OA workflow returned no request node");
            }
            Element out = (Element) outNodes.item(0);
            String returnedId = childText(out, "requestId");
            if (!id.equals(returnedId)) {
                throw new OaApprovalException("OA workflow requestId mismatch: " + returnedId);
            }
            String currentNodeName = childText(out, "currentNodeName");
            String currentNodeId = childText(out, "currentNodeId");
            String statusText = childText(out, "status");
            String lastOperateTime = childText(out, "lastOperateTime");
            String lastOperatorName = childText(out, "lastOperatorName");
            WorkflowLog latest = latestLog(out);
            String operateType = latest == null ? "" : latest.operateType();
            if (!latest.operatorName().isBlank()) lastOperatorName = latest.operatorName();
            String normalizedNode = currentNodeName == null ? "" : currentNodeName.trim();
            String normalizedStatus = statusText == null ? "" : statusText.trim();
            boolean archived = normalizedNode.contains("结束") || normalizedNode.contains("归档")
                || normalizedStatus.endsWith("结束");
            boolean approved = containsAny(operateType, "批准", "同意", "通过");
            boolean rejected = containsAny(operateType, "退回", "不同意", "拒绝", "驳回", "撤销", "作废");
            return new OaWorkflowStatus(returnedId, currentNodeName, currentNodeId, statusText,
                lastOperateTime, operateType, lastOperatorName, archived, approved, rejected);
        } catch (OaApprovalException error) {
            throw error;
        } catch (Exception error) {
            throw new OaApprovalException("OA workflow returned invalid XML: " + abbreviate(xml), error);
        }
    }

    private String postXml(String url, String body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(properties.getRequestTimeout() == null ? Duration.ofSeconds(10) : properties.getRequestTimeout())
            .header("Accept", "*/*")
            .header("Content-Type", "text/xml; charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new OaApprovalException("OA workflow HTTP " + response.statusCode()
                    + ": " + abbreviate(response.body()));
            }
            return response.body();
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new OaApprovalException("OA workflow request was interrupted", error);
        } catch (OaApprovalException error) {
            throw error;
        } catch (Exception error) {
            throw new OaApprovalException("OA workflow request failed: " + error.getMessage(), error);
        }
    }

    private static String childText(Element parent, String localName) {
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node child = children.item(index);
            if (child.getNodeType() != Node.ELEMENT_NODE) continue;
            String name = child.getLocalName() == null ? child.getNodeName() : child.getLocalName();
            if (localName.equals(name)) return text(child.getTextContent());
        }
        return "";
    }

    private static WorkflowLog latestLog(Element out) {
        NodeList logs = out.getElementsByTagNameNS("*", "WorkflowRequestLog");
        WorkflowLog latest = null;
        for (int index = 0; index < logs.getLength(); index++) {
            Element log = (Element) logs.item(index);
            String date = childText(log, "operateDate");
            String time = childText(log, "operateTime");
            String stamp = (date + " " + time).trim();
            WorkflowLog candidate = new WorkflowLog(stamp, childText(log, "operateType"),
                childText(log, "operatorName"), childText(log, "nodeName"));
            if (latest == null || candidate.stamp().compareTo(latest.stamp()) > 0) latest = candidate;
        }
        return latest;
    }

    private static boolean containsAny(String value, String... needles) {
        if (value == null) return false;
        for (String needle : needles) if (value.contains(needle)) return true;
        return false;
    }

    /**
     * Reads the OA process number (requestMark, the OA 流程编号) per requestId.
     * The gateway endpoint is not on the whitelist yet, so a rejected lookup falls
     * back to the OA workflow endpoint when configured; callers still treat a total
     * failure as best-effort and keep the requestId as the displayed identifier.
     */
    public Map<String, String> processNumbers(Collection<String> requestIds) {
        List<Long> ids = numericIds(requestIds);
        if (ids.isEmpty()) return Map.of();
        try {
            return gatewayProcessNumbers(ids);
        } catch (RuntimeException gatewayError) {
            Map<String, String> fallback = oaProcessNumbers(ids);
            if (fallback.isEmpty()) throw gatewayError;
            return fallback;
        }
    }

    private Map<String, String> gatewayProcessNumbers(List<Long> ids) {
        ObjectNode payload = mapper.createObjectNode();
        var array = payload.putArray("requestIdList");
        ids.forEach(array::add);
        JsonNode response = post(PROCESS_NUMBERS_PATH, payload.toString(), "application/json; charset=UTF-8");
        JsonNode data = response.path("data");
        if (!data.isArray()) throw new IllegalStateException("OA approval process number response is not an array");

        Map<String, String> result = new LinkedHashMap<>();
        data.forEach(item -> {
            String requestId = text(item.path("requestId").asText(""));
            String requestMark = text(item.path("requestMark").asText(""));
            if (!requestId.isEmpty() && !requestMark.isEmpty()) result.put(requestId, requestMark);
        });
        return Map.copyOf(result);
    }

    /**
     * Falls back to the OA workflow endpoint approve-dingding itself calls. It answers with
     * {"requestMark":"...","isSuccess":"0"} and is queried one requestId at a time, so a
     * single failure only skips that request.
     */
    private Map<String, String> oaProcessNumbers(List<Long> ids) {
        String endpoint = text(properties.getProcessNumberUrl());
        if (endpoint.isEmpty()) return Map.of();
        Map<String, String> result = new LinkedHashMap<>();
        for (Long id : ids) {
            try {
                JsonNode response = postDirect(endpoint + "?requestId=" + id, null, null);
                String requestMark = text(response.path("requestMark").asText(""));
                if (!requestMark.isEmpty()) result.put(String.valueOf(id), requestMark);
            } catch (RuntimeException error) {
                // 单个 requestId 查询失败不影响其余流程编号
                log.debug("OA process number fallback failed for {}: {}", id, error.getMessage());
            }
        }
        return Map.copyOf(result);
    }

    private JsonNode postDirect(String url, String body, String contentType) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(properties.getRequestTimeout() == null ? Duration.ofSeconds(10) : properties.getRequestTimeout())
            // OA 的 workflow 接口对 Accept: application/json 返回 406，只放过通配符
            .header("Accept", "*/*")
            .POST(body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (contentType != null) builder.header("Content-Type", contentType);

        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new OaApprovalException("OA process number request was interrupted", error);
        } catch (Exception error) {
            throw new OaApprovalException("OA process number request failed: " + error.getMessage(), error);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new OaApprovalException("OA process number HTTP " + response.statusCode()
                + ": " + abbreviate(response.body()));
        }
        try {
            return mapper.readTree(response.body());
        } catch (Exception error) {
            throw new OaApprovalException("OA process number returned invalid JSON: "
                + abbreviate(response.body()), error);
        }
    }

    public Map<String, List<String>> currentOperators(Collection<String> requestIds) {
        List<Long> ids = numericIds(requestIds);
        if (ids.isEmpty()) return Map.of();

        ObjectNode payload = mapper.createObjectNode();
        var array = payload.putArray("requestIdList");
        ids.forEach(array::add);
        JsonNode response = post(CURRENT_OPERATORS_PATH, payload.toString(),
            "application/json; charset=UTF-8");
        JsonNode data = response.path("data");
        if (!data.isArray()) throw new IllegalStateException("OA approval operators response is not an array");

        Map<String, List<String>> grouped = new LinkedHashMap<>();
        data.forEach(item -> {
            String requestId = text(item.path("requestId").asText(""));
            String userName = text(item.path("userName").asText(""));
            if (!requestId.isEmpty() && !userName.isEmpty()) {
                grouped.computeIfAbsent(requestId, ignored -> new ArrayList<>()).add(userName);
            }
        });
        Map<String, List<String>> result = new LinkedHashMap<>();
        grouped.forEach((key, value) -> result.put(key, List.copyOf(value)));
        return Map.copyOf(result);
    }

    private List<Long> numericIds(Collection<String> requestIds) {
        List<Long> ids = new ArrayList<>();
        if (requestIds != null) {
            for (String value : requestIds) {
                String id = text(value);
                if (id.isEmpty()) continue;
                try {
                    long numeric = Long.parseLong(id);
                    if (numeric > 0) ids.add(numeric);
                } catch (NumberFormatException error) {
                    throw new IllegalArgumentException("OA approval requestId must be numeric: " + id, error);
                }
            }
        }
        return ids;
    }

    private JsonNode post(String path, String body, String contentType) {
        String token = properties.getToken() == null ? "" : properties.getToken().trim();
        String baseUrl = properties.normalizedBaseUrl();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(properties.getRequestTimeout() == null ? Duration.ofSeconds(10) : properties.getRequestTimeout())
            .header("Accept", "application/json")
            .POST(body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (!token.isEmpty()) builder.header("token", token);
        if (contentType != null) builder.header("Content-Type", contentType);

        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new OaApprovalException("OA approval request was interrupted", error);
        } catch (Exception error) {
            throw new OaApprovalException("OA approval request failed: " + error.getMessage(), error);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new OaApprovalException("OA approval HTTP " + response.statusCode()
                + ": " + abbreviate(response.body()));
        }

        JsonNode envelope;
        try {
            envelope = mapper.readTree(response.body());
        } catch (Exception error) {
            throw new OaApprovalException("OA approval returned invalid JSON: " + abbreviate(response.body()), error);
        }
        String code = envelope.path("code").asText("");
        if (!"0".equals(code) || !envelope.path("success").asBoolean(false)) {
            throw new OaApprovalException("OA approval rejected the request: code=" + code
                + ", msg=" + abbreviate(envelope.path("msg").asText("")));
        }
        return envelope;
    }

    private static String abbreviate(String value) {
        String text = text(value);
        return text.length() <= 500 ? text : text.substring(0, 500) + "...";
    }

    private static String required(String value, String message) {
        String normalized = text(value);
        if (normalized.isEmpty()) throw new IllegalArgumentException(message);
        return normalized;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    public record OaUser(String id, String workcode, String departmentId, String name) {}

    public record OaStatus(String requestId, int oaStatus, long createId, String workflowId,
                           String messageJson, long recordId, long createTime, long updateTime) {
        public OaStatus(String requestId, int oaStatus, long createId, String workflowId, String messageJson) {
            this(requestId, oaStatus, createId, workflowId, messageJson, 0L, 0L, 0L);
        }
    }

    public record OaWorkflowStatus(String requestId, String currentNodeName, String currentNodeId,
                                   String statusText, String lastOperateTime, String lastOperateType,
                                   String lastOperatorName, boolean archived, boolean approved,
                                   boolean rejected) {}

    private record WorkflowLog(String stamp, String operateType, String operatorName, String nodeName) {}

    public static class OaApprovalException extends RuntimeException {
        public OaApprovalException(String message) {
            super(message);
        }

        public OaApprovalException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
