package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.idanchuang.ecp.sdk.spring.annotation.PermissionSpec;
import com.idanchuang.ecp.sdk.spring.annotation.RequireAnyPermission;
import com.idanchuang.ecp.sdk.spring.annotation.RequirePermission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import team.acg.access.assets.audit.AuditLogContext;
import team.acg.access.assets.auth.RequestIdentityService;
import team.acg.access.assets.feishu.AssetActionNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.time.Instant;
import java.time.format.DateTimeParseException;

@RestController
@RequestMapping("/api/assets")
public class AssetController {
    private final AssetService service;
    private final AssetCatalogReplacementService replacementService;
    private final RequestIdentityService identityService;
    private final AssetPartyResolver partyResolver;
    private final AssetActionNotificationService actionNotifications;

    @Autowired(required = false)
    private AssetChangeStream assetChangeStream;

    public AssetController(AssetService service, AssetCatalogReplacementService replacementService,
                           RequestIdentityService identityService, AssetPartyResolver partyResolver) {
        this(service, replacementService, identityService, partyResolver, null);
    }

    @Autowired
    public AssetController(AssetService service, AssetCatalogReplacementService replacementService,
                           RequestIdentityService identityService, AssetPartyResolver partyResolver,
                           AssetActionNotificationService actionNotifications) {
        this.service = service;
        this.replacementService = replacementService;
        this.identityService = identityService;
        this.partyResolver = partyResolver;
        this.actionNotifications = actionNotifications;
    }

    @GetMapping
    @RequirePermission(permissions = "asset:item:view")
    public Map<String, Object> list(HttpServletRequest request) {
        // Read the revision before the snapshot: a write that lands during the read
        // then falls *after* the revision and is picked up by the next delta poll.
        Instant revision = Instant.now();
        var identity = identityService.current(request);
        long disposedCount = identity
            .map(value -> value.manager() ? service.disposedCount() : 0L)
            .orElseGet(service::disposedCount);
        List<JsonNode> items = AssetResponseCompactor.compact(
            identity.map(service::listFor).orElseGet(service::list));
        return Map.of(
            "items", partyResolver.enrichOwnerEmails(items, request.getHeader(HttpHeaders.AUTHORIZATION)),
            "disposedCount", disposedCount,
            "total", items.size(),
            "version", revision.toString());
    }

    /**
     * Delta poll for the asset list. Managers receive only the rows changed since the
     * caller's revision; other identities keep using the scoped full list because the
     * visibility rules (self-service scope, unassigned pool) are too costly to re-apply
     * per changed row, and their visible set is small.
     */
    @GetMapping("/changes")
    @RequirePermission(permissions = "asset:item:view")
    public Map<String, Object> changes(@RequestParam(required = false) String since,
                                       @RequestParam(defaultValue = "500") int limit,
                                       HttpServletRequest request) {
        var identity = identityService.current(request);
        Instant now = Instant.now();
        if (identity.isPresent() && !identity.get().manager()) {
            return Map.of("items", List.of(), "total", 0L, "version", now.toString(),
                "hasMore", false, "skipDelta", true);
        }
        Instant parsed = parseRevision(since);
        if (parsed == null) {
            return Map.of("items", List.of(), "total", 0L, "version", now.toString(),
                "hasMore", false, "resetRequired", true);
        }
        var changes = service.changesSince(parsed, limit);
        List<JsonNode> items = AssetResponseCompactor.compact(changes.items());
        return Map.of(
            "items", partyResolver.enrichOwnerEmails(items, request.getHeader(HttpHeaders.AUTHORIZATION)),
            "total", changes.total(),
            "version", changes.revision().toString(),
            "hasMore", changes.hasMore());
    }

    /**
     * Change signal stream. The payload is intentionally tiny: clients pull the
     * delta endpoint themselves, so asset visibility is still enforced per user.
     */
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequirePermission(permissions = "asset:item:view")
    public SseEmitter events(HttpServletResponse response) {
        if (assetChangeStream == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Asset event stream is not available");
        }
        // Ask the reverse proxy not to buffer; nginx honours X-Accel-Buffering.
        response.setHeader("X-Accel-Buffering", "no");
        response.setHeader("Cache-Control", "no-cache");
        return assetChangeStream.subscribe();
    }

    private Instant parseRevision(String value) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) return null;
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    @GetMapping("/self-service/available")
    @RequirePermission(permissions = "asset:item:view")
    public Map<String, Object> listSelfServiceAvailable(@RequestParam(defaultValue = "receive") String type,
                                                        HttpServletRequest request) {
        var identity = identityService.current(request);
        if (identity.isEmpty()) {
            // Local test/bypass mode has no ECP identity; production requests are
            // always resolved above and therefore use the scoped branch.
            return Map.of("items", AssetResponseCompactor.compact(service.listSelfServiceCandidates()));
        }
        return Map.of("items", AssetResponseCompactor.compact(service.listAvailableFor(identity.get(), type)));
    }

    /** Configuration candidates are intentionally independent of the current employee's scope. */
    @GetMapping("/self-service/candidates")
    @RequireAnyPermission({
        @PermissionSpec("asset:self_service:view"),
        @PermissionSpec("asset:self_service:update")
    })
    public Map<String, Object> listSelfServiceCandidates() {
        return Map.of("items", AssetResponseCompactor.compact(service.listSelfServiceCandidates()));
    }

    @PostMapping
    @RequireAnyPermission({
        @PermissionSpec("asset:item:create"),
        @PermissionSpec("asset:item:copy")
    })
    public Map<String, Object> create(@RequestBody CreateAssetRequest request, HttpServletRequest servletRequest) {
        String sourceAssetId = request == null ? "" : text(request.sourceAssetId());
        if (!sourceAssetId.isEmpty()) {
            identityService.requirePermission(servletRequest, "asset:item:copy");
            return Map.of("item", AssetResponseCompactor.compact(
                service.copy(sourceAssetId, request.item(), actor(servletRequest))));
        }
        identityService.requirePermission(servletRequest, "asset:item:create");
        return Map.of("item", AssetResponseCompactor.compact(
            service.create(partyResolver.normalizeDraft(request == null ? null : request.item()), actor(servletRequest))));
    }

    @PostMapping("/import")
    @RequirePermission(permissions = "asset:item:assetImport")
    public Map<String, Object> importAssets(@RequestBody AssetImportRequest request, HttpServletRequest servletRequest) {
        List<JsonNode> drafts = request == null || request.items() == null
            ? null : request.items().stream().map(partyResolver::normalizeDraft).toList();
        List<JsonNode> items = AssetResponseCompactor.compact(service.createMany(drafts, actor(servletRequest)));
        return Map.of("items", items, "count", items.size());
    }

    @PostMapping("/replace")
    @RequirePermission(permissions = "asset:item:assetImport")
    public Map<String, Object> replaceAssets(@RequestBody AssetImportRequest request, HttpServletRequest servletRequest) {
        List<JsonNode> drafts = request == null ? null : request.items();
        List<JsonNode> normalized = partyResolver.normalizeReplacementDrafts(
            drafts, servletRequest.getHeader(HttpHeaders.AUTHORIZATION));
        boolean resetHistory = request != null && Boolean.TRUE.equals(request.resetHistory());
        List<JsonNode> items = AssetResponseCompactor.compact(
            replacementService.replaceCatalog(normalized, actor(servletRequest), resetHistory));
        return Map.of("items", items, "count", items.size(), "historyReset", resetHistory);
    }

    @PostMapping("/commands/{action}")
    @RequirePermission(permissions = "asset:item:view")
    public Map<String, Object> command(@org.springframework.web.bind.annotation.PathVariable String action,
                                       @RequestBody AssetCommandRequest command,
                                       HttpServletRequest request) {
        identityService.requireAnyPermission(request, AssetActionPermissionContract.requiredPermissions(action));
        ObjectNode fields = command.fields() != null && command.fields().isObject()
            ? (ObjectNode) command.fields().deepCopy() : JsonNodeFactory.instance.objectNode();
        List<String> assetIds = command.assetIds() == null ? List.of() : command.assetIds();
        identityService.current(request).ifPresent(identity -> {
            fields.put("operator", identity.name());
            fields.put("operatorAccount", identity.account());
            fields.put("operatorSubject", identity.directorySubject());
        });
        List<String> fieldNames = new ArrayList<>();
        fields.fieldNames().forEachRemaining(fieldNames::add);
        AuditLogContext.attachAssets(request, action, service.findByIds(assetIds), assetIds, fieldNames);
        try {
            partyResolver.normalizeCommand(action, fields);
            List<JsonNode> items = service.execute(action, assetIds, fields);
            if (actionNotifications != null) {
                actionNotifications.notifyCommandAsync(action, fields, assetIds, items,
                    identityService.current(request).orElse(null));
            }
            return Map.of("items", AssetResponseCompactor.compact(items));
        } catch (RuntimeException error) {
            AuditLogContext.attachFailure(request, error.getMessage());
            throw error;
        }
    }

    private String text(String value) {
        return value == null ? "" : value.trim();
    }

    private AssetService.Actor actor(HttpServletRequest request) {
        return identityService.current(request)
            .map(identity -> new AssetService.Actor(identity.name(), identity.account(), identity.directorySubject()))
            .orElse(AssetService.Actor.SYSTEM);
    }

    public record CreateAssetRequest(JsonNode item, String sourceAssetId) {}
    public record AssetImportRequest(List<JsonNode> items, Boolean resetHistory) {}
    public record AssetCommandRequest(List<String> assetIds, JsonNode fields) {}
}
