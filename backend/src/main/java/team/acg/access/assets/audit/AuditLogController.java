package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import com.idanchuang.ecp.sdk.spring.session.SessionTokenResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import team.acg.access.assets.auth.RequestIdentityService;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/system/audit-logs")
public class AuditLogController {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        .withZone(BUSINESS_ZONE);
    private static final int MAX_EXPORT_ROWS = 50_000;

    private final AuditLogRepository repository;
    private final AuditEventService auditEvents;
    private final RequestIdentityService identityService;
    private final ObjectProvider<SessionTokenResolver> sessionTokenResolver;

    public AuditLogController(AuditLogRepository repository, AuditEventService auditEvents,
                              RequestIdentityService identityService,
                              ObjectProvider<SessionTokenResolver> sessionTokenResolver) {
        this.repository = repository;
        this.auditEvents = auditEvents;
        this.identityService = identityService;
        this.sessionTokenResolver = sessionTokenResolver;
    }

    @GetMapping
    @RequirePermission(permissions = "asset:audit_log:view")
    public Map<String, Object> list(@RequestParam(defaultValue = "1") int page,
                                    @RequestParam(defaultValue = "20") int pageSize,
                                    @RequestParam(required = false) String from,
                                    @RequestParam(required = false) String to,
                                    @RequestParam(required = false) String module,
                                    @RequestParam(required = false) String operator,
                                    @RequestParam(required = false) String keyword,
                                    @RequestParam(required = false) Boolean success) {
        if (page < 1 || page > 100_000) {
            throw new IllegalArgumentException("Audit log page must be positive");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("Audit log page size cannot exceed 100");
        }
        AuditLogRepository.Filter filter = filter(from, to, module, operator, keyword, success);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", repository.findPage(filter, page, pageSize));
        result.put("total", repository.count(filter));
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("modules", repository.modules());
        result.put("stats", repository.stats(Instant.now().minus(Duration.ofHours(24))));
        return result;
    }

    @GetMapping("/export")
    @RequirePermission(permissions = "asset:audit_log:view")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to,
                                         @RequestParam(required = false) String module,
                                         @RequestParam(required = false) String operator,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) Boolean success,
                                         HttpServletRequest request) {
        AuditLogRepository.Filter filter = filter(from, to, module, operator, keyword, success);
        long total = repository.count(filter);
        if (total > MAX_EXPORT_ROWS) {
            throw new IllegalArgumentException("当前筛选结果超过 " + MAX_EXPORT_ROWS + " 条，请缩小日期范围后再导出");
        }
        List<ObjectNode> rows = repository.findForExport(filter, MAX_EXPORT_ROWS);
        byte[] body = AuditLogCsv.write(rows);
        identityService.current(request).ifPresent(identity -> auditEvents.recordAction(
            identity, request, "系统设置", "导出操作日志", "日志", "",
            identity.name() + " 导出了 " + rows.size() + " 条操作日志",
            "{\"count\":" + rows.size() + "}", "GET"));

        String filename = "操作日志_" + FILE_TIME.format(Instant.now()) + ".csv";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "csv", StandardCharsets.UTF_8));
        headers.set(HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"audit-logs.csv\"; filename*=UTF-8''"
                + URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20"));
        return new ResponseEntity<>(body, headers, HttpStatus.OK);
    }

    @PostMapping("/events/login")
    public Map<String, Object> loginEvent(HttpServletRequest request) {
        return identityService.current(request)
            .map(identity -> Map.<String, Object>of(
                "recorded", auditEvents.recordLogin(identity, sessionToken(request), request)))
            .orElseGet(() -> Map.of("recorded", false));
    }

    @PostMapping("/events/logout")
    public Map<String, Object> logoutEvent(HttpServletRequest request) {
        return identityService.current(request)
            .map(identity -> Map.<String, Object>of(
                "recorded", auditEvents.recordLogout(identity, sessionToken(request), request)))
            .orElseGet(() -> Map.of("recorded", false));
    }

    private AuditLogRepository.Filter filter(String from, String to, String module, String operator,
                                             String keyword, Boolean success) {
        return new AuditLogRepository.Filter(
            parseInstant(from, false), parseInstant(to, true), module, operator, keyword, success);
    }

    private String sessionToken(HttpServletRequest request) {
        SessionTokenResolver resolver = sessionTokenResolver.getIfAvailable();
        if (resolver == null) return "";
        try {
            String token = resolver.resolveSessionToken(request);
            return token == null ? "" : token.trim();
        } catch (RuntimeException error) {
            return "";
        }
    }

    private Instant parseInstant(String value, boolean endOfDay) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) return null;
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (DateTimeParseException ignored) {
            // Fall through to Instant and date-only formats.
        }
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            // Fall through to date-only format.
        }
        try {
            LocalDate date = LocalDate.parse(text);
            return (endOfDay ? date.plusDays(1).atStartOfDay(BUSINESS_ZONE).minusNanos(1) : date.atStartOfDay(BUSINESS_ZONE))
                .toInstant();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("Audit log time must be an ISO-8601 date or date-time");
        }
    }
}
