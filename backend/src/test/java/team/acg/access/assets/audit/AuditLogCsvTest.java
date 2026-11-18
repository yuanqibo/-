package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AuditLogCsvTest {
    @Test
    void writesUtf8BomAndEscapesSpreadsheetContent() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode row = mapper.createObjectNode();
        row.put("occurredAt", "2026-11-18T02:23:00Z");
        row.put("operatorName", "=测试用户");
        row.put("operatorAccount", "admin@example.com");
        row.put("operatorRole", "应用管理员");
        row.put("module", "资产");
        row.put("action", "领用");
        row.put("targetType", "资产");
        row.put("targetId", "AST-001");
        row.put("success", true);
        row.put("statusCode", 200);
        row.put("durationMs", 35);
        row.put("clientIp", "127.0.0.1");
        row.put("httpMethod", "POST");
        row.put("requestPath", "/api/assets/commands/receive");
        row.put("summary", "包含\"引号\"的摘要");
        row.set("detail", mapper.createObjectNode().put("assetId", "AST-001"));
        row.put("userAgent", "JUnit");

        String csv = new String(AuditLogCsv.write(List.of(row)), StandardCharsets.UTF_8);

        assertThat(csv).startsWith("\uFEFF\"操作时间\"");
        assertThat(csv).contains("\"'=测试用户\"");
        assertThat(csv).contains("\"包含\"\"引号\"\"的摘要\"");
        assertThat(csv).contains("\"{\"\"assetId\"\":\"\"AST-001\"\"}\"");
        assertThat(csv).contains("\"2026-11-18 10:23:00\"");
    }
}
