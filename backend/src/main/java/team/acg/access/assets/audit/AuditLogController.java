package team.acg.access.assets.audit;

import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/system/audit-logs")
public class AuditLogController {
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final AuditLogRepository repository;

    public AuditLogController(AuditLogRepository repository) {
        this.repository = repository;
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
        AuditLogRepository.Filter filter = new AuditLogRepository.Filter(
            parseInstant(from, false), parseInstant(to, true), module, operator, keyword, success);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", repository.findPage(filter, page, pageSize));
        result.put("total", repository.count(filter));
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("modules", repository.modules());
        result.put("stats", repository.stats(Instant.now().minus(Duration.ofHours(24))));
        return result;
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
