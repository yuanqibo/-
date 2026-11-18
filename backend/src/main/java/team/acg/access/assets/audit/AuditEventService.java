package team.acg.access.assets.audit;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import team.acg.access.assets.auth.RequestIdentityService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuditEventService {
    private static final Logger log = LoggerFactory.getLogger(AuditEventService.class);
    private static final Duration LOGIN_DEDUPE_WINDOW = Duration.ofHours(24);

    private final AuditLogRepository repository;
    private final Map<String, Instant> recordedLoginSessions = new ConcurrentHashMap<>();

    public AuditEventService(AuditLogRepository repository) {
        this.repository = repository;
    }

    public boolean recordLogin(RequestIdentityService.Identity identity, String sessionToken,
                               HttpServletRequest request) {
        Instant now = Instant.now();
        recordedLoginSessions.entrySet().removeIf(entry ->
            entry.getValue().isBefore(now.minus(LOGIN_DEDUPE_WINDOW)));
        String key = sessionKey(identity, sessionToken);
        if (recordedLoginSessions.putIfAbsent(key, now) != null) return false;
        try {
            record(identity, request, "账号", "登录系统", "账号", identity.account(),
                identity.name() + " 登录了资产管理系统", "{\"loginType\":\"ECP统一认证\"}", "POST");
            return true;
        } catch (RuntimeException error) {
            recordedLoginSessions.remove(key, now);
            log.warn("Portal login audit event failed: account={}, error={}", identity.account(), error.getMessage());
            return false;
        }
    }

    public boolean recordLogout(RequestIdentityService.Identity identity, String sessionToken,
                                HttpServletRequest request) {
        if (!text(sessionToken).isBlank()) recordedLoginSessions.remove(sessionKey(identity, sessionToken));
        try {
            record(identity, request, "账号", "退出登录", "账号", identity.account(),
                identity.name() + " 退出了资产管理系统", null, "POST");
            return true;
        } catch (RuntimeException error) {
            log.warn("Portal logout audit event failed: account={}, error={}", identity.account(), error.getMessage());
            return false;
        }
    }

    public void recordAction(RequestIdentityService.Identity identity, HttpServletRequest request,
                             String module, String action, String targetType, String targetId,
                             String summary, String detail, String httpMethod) {
        try {
            record(identity, request, module, action, targetType, targetId, summary, detail, httpMethod);
        } catch (RuntimeException error) {
            log.warn("Portal audit event failed: action={}, error={}", action, error.getMessage());
        }
    }

    private void record(RequestIdentityService.Identity identity, HttpServletRequest request,
                        String module, String action, String targetType, String targetId,
                        String summary, String detail, String httpMethod) {
        repository.record(new AuditLogRepository.Entry(
            UUID.randomUUID().toString(),
            Instant.now(),
            truncate(identity.subject(), 191),
            truncate(identity.account(), 191),
            truncate(identity.name(), 191),
            truncate(roleLabel(identity.roleCode()), 64),
            truncate(httpMethod, 16),
            truncate(request.getRequestURI(), 512),
            truncate(module, 64),
            truncate(action, 128),
            truncate(targetType, 64),
            truncate(targetId, 191),
            truncate(summary, 512),
            200,
            true,
            0,
            truncate(clientIp(request), 64),
            truncate(text(request.getHeader("User-Agent")), 512),
            detail
        ));
    }

    private String sessionKey(RequestIdentityService.Identity identity, String sessionToken) {
        String token = text(sessionToken);
        if (token.regionMatches(true, 0, "Bearer ", 0, 7)) token = token.substring(7).trim();
        if (token.isBlank()) return "unidentified:" + identity.subject() + ":" + UUID.randomUUID();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception error) {
            return "unhashed:" + identity.subject() + ":" + token.hashCode();
        }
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
}
