package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

final class AuditLogCsv {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(BUSINESS_ZONE);
    private static final String[] HEADERS = {
        "操作时间", "操作人", "账号", "角色", "模块", "操作", "对象类型", "对象编号",
        "结果", "HTTP状态", "耗时(ms)", "来源IP", "请求方法", "请求路径", "摘要", "请求参数", "User-Agent"
    };

    private AuditLogCsv() {}

    static byte[] write(List<ObjectNode> rows) {
        StringBuilder csv = new StringBuilder("\uFEFF");
        appendRow(csv, HEADERS);
        for (ObjectNode row : rows) {
            appendRow(csv, new String[] {
                time(row.path("occurredAt").asText()),
                row.path("operatorName").asText(),
                row.path("operatorAccount").asText(),
                row.path("operatorRole").asText(),
                row.path("module").asText(),
                row.path("action").asText(),
                row.path("targetType").asText(),
                row.path("targetId").asText(),
                row.path("success").asBoolean() ? "成功" : "失败",
                row.path("statusCode").asText(),
                row.path("durationMs").asText(),
                row.path("clientIp").asText(),
                row.path("httpMethod").asText(),
                row.path("requestPath").asText(),
                row.path("summary").asText(),
                detail(row.path("detail")),
                row.path("userAgent").asText()
            });
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String time(String value) {
        try {
            return TIME_FORMAT.format(Instant.parse(value));
        } catch (RuntimeException ignored) {
            return value;
        }
    }

    private static String detail(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? "" : node.toString();
    }

    private static void appendRow(StringBuilder csv, String[] values) {
        for (int index = 0; index < values.length; index += 1) {
            if (index > 0) csv.append(',');
            csv.append(cell(values[index]));
        }
        csv.append("\r\n");
    }

    private static String cell(String value) {
        String text = value == null ? "" : value;
        if (!text.isEmpty() && "=+-@".indexOf(text.charAt(0)) >= 0) {
            text = "'" + text;
        }
        return '"' + text.replace("\"", "\"\"") + '"';
    }
}
