package team.acg.access.assets.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import team.acg.access.assets.auth.RequestIdentityService;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

@Component
public class AuditLogInterceptor implements HandlerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(AuditLogInterceptor.class);
    private static final String START_ATTRIBUTE = AuditLogInterceptor.class.getName() + ".start";
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    private static final List<String> EXCLUDED_PREFIXES = List.of(
        "/api/ecp/", "/api/v1/", "/api/system/audit-logs", "/api/health", "/actuator", "/public/"
    );
    private static final Set<String> SENSITIVE_KEYS = Set.of(
        "token", "access_token", "secret", "password", "authorization", "cookie", "session"
    );

    private final RequestIdentityService identityService;
    private final AuditLogRepository repository;
    private final ObjectMapper mapper;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "portal-audit-log");
        thread.setDaemon(true);
        return thread;
    });

    public AuditLogInterceptor(RequestIdentityService identityService, AuditLogRepository repository, ObjectMapper mapper) {
        this.identityService = identityService;
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(START_ATTRIBUTE, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!WRITE_METHODS.contains(text(request.getMethod()).toUpperCase())) return;
        if (excluded(request.getRequestURI())) return;

        long startedAt = request.getAttribute(START_ATTRIBUTE) instanceof Long value ? value : System.nanoTime();
        long durationMs = Math.max(0, (System.nanoTime() - startedAt) / 1_000_000);
        RequestIdentityService.Identity identity = identity(request);
        AuditActionCatalog.Action action = AuditActionCatalog.resolve(request.getMethod(), request.getRequestURI());
        AuditLogContext context = AuditLogContext.current(request);
        String operatorName = identity == null ? "未识别用户" : identity.name();
        String actionLabel = context == null ? action.action() : context.action();
        String targetType = context == null ? action.targetType() : context.targetType();
        String targetId = context == null ? action.targetId() : context.targetId();
        String targetLabel = context == null ? targetId : context.targetLabel();
        boolean success = response.getStatus() < 400;
        String failure = success ? "" : AuditLogContext.failureReason(request);
        if (!success && failure.isBlank()) failure = failureReason(ex, response.getStatus());
        String summary = summary(operatorName, actionLabel, targetLabel, success, failure);

        AuditLogRepository.Entry entry = new AuditLogRepository.Entry(
            UUID.randomUUID().toString(),
            Instant.now(),
            identity == null ? "" : truncate(identity.subject(), 191),
            identity == null ? "" : truncate(identity.account(), 191),
            truncate(operatorName, 191),
            identity == null ? "" : roleLabel(identity.roleCode()),
            truncate(text(request.getMethod()).toUpperCase(), 16),
            truncate(text(request.getRequestURI()), 512),
            truncate(action.module(), 64),
            truncate(actionLabel, 128),
            truncate(targetType, 64),
            truncate(targetId, 191),
            summary,
            response.getStatus(),
            success,
            durationMs,
            truncate(clientIp(request), 64),
            truncate(text(request.getHeader("User-Agent")), 512),
            context != null && !text(context.detail()).isBlank() ? context.detail() : detail(request)
        );
        try {
            executor.execute(() -> {
                try {
                    repository.record(entry);
                } catch (RuntimeException error) {
                    log.warn("Portal audit log write failed: path={}, error={}",
                        entry.requestPath(), error.getMessage());
                }
            });
        } catch (RejectedExecutionException error) {
            log.warn("Portal audit log skipped: interceptor is shutting down");
        }
    }

    private RequestIdentityService.Identity identity(HttpServletRequest request) {
        try {
            return identityService.current(request).orElse(null);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private boolean excluded(String path) {
        String value = text(path);
        return EXCLUDED_PREFIXES.stream().anyMatch(value::startsWith);
    }

    private String summary(String operator, String action, String target, boolean success, String failure) {
        StringBuilder value = new StringBuilder(operator).append(' ').append(action);
        if (!text(target).isBlank()) value.append(' ').append(target);
        value.append(success ? "成功" : "失败");
        if (!success && !text(failure).isBlank()) value.append("：").append(text(failure));
        return truncate(value.toString(), 512);
    }

    private String failureReason(Exception exception, int status) {
        Throwable cause = exception;
        while (cause != null) {
            if (cause instanceof ResponseStatusException responseStatus
                && !text(responseStatus.getReason()).isBlank()) {
                return truncate(responseStatus.getReason(), 300);
            }
            if (!text(cause.getMessage()).isBlank()) return truncate(cause.getMessage(), 300);
            cause = cause.getCause();
        }
        return "HTTP " + status;
    }

    private String detail(HttpServletRequest request) {
        try {
            ObjectNode detail = mapper.createObjectNode();
            request.getParameterMap().forEach((key, values) -> {
                String value = values == null || values.length == 0 ? "" : values[0];
                detail.put(key, sensitive(key) ? "***" : truncate(text(value), 512));
            });
            return detail.isEmpty() ? null : mapper.writeValueAsString(detail);
        } catch (Exception error) {
            return null;
        }
    }

    private boolean sensitive(String key) {
        String value = text(key).toLowerCase();
        return SENSITIVE_KEYS.stream().anyMatch(value::contains);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = text(request.getHeader("X-Forwarded-For"));
        if (!forwarded.isEmpty()) {
            return text(Arrays.stream(forwarded.split(",")).findFirst().orElse(""));
        }
        String realIp = text(request.getHeader("X-Real-IP"));
        return realIp.isEmpty() ? text(request.getRemoteAddr()) : realIp;
    }

    private String roleLabel(String roleCode) {
        return switch (text(roleCode)) {
            case "super_admin" -> "应用管理员";
            case "admin" -> "资产运营";
            case "auditor" -> "审计员";
            case "" -> "";
            default -> roleCode;
        };
    }

    private static String truncate(String value, int maxLength) {
        String text = text(value);
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
