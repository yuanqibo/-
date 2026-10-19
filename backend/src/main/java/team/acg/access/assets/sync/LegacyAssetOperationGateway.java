package team.acg.access.assets.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import team.acg.access.assets.asset.AssetRepository;
import team.acg.access.assets.asset.AssetPartyResolver;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * Executes lifecycle changes in AMS and refreshes the local asset read model.
 * The local database remains the owner of approvals and operation history, but
 * never becomes the source of truth for the asset lifecycle when this gateway is enabled.
 */
@Service
@ConditionalOnProperty(prefix = "asset-portal.legacy-asset-sync",
    name = {"enabled", "operation-proxy-enabled"}, havingValue = "true")
public class LegacyAssetOperationGateway {
    private final LegacyAmsClient client;
    private final LegacyAssetSyncWriter writer;
    private final AssetRepository assets;
    private final AssetPartyResolver parties;
    private final ObjectMapper mapper;

    public LegacyAssetOperationGateway(LegacyAmsClient client, LegacyAssetSyncWriter writer,
                                       AssetRepository assets, AssetPartyResolver parties, ObjectMapper mapper) {
        this.client = client;
        this.writer = writer;
        this.assets = assets;
        this.parties = parties;
        this.mapper = mapper;
    }

    public boolean supports(String action) {
        return switch (action) {
            case "receive", "borrow", "return", "borrow-return", "handover" -> true;
            default -> false;
        };
    }

    public List<JsonNode> execute(String action, Collection<String> assetIds, ObjectNode fields) {
        List<Long> sourceIds = assetIds.stream().map(this::sourceId).toList();
        if ("handover".equals(action) && "公共交接".equals(fields.path("handoverType").asText())) {
            throw new IllegalArgumentException("AMS API does not support assigning an asset to a public area");
        }
        if (requiresPartyResolution(action, fields)) {
            // Direct asset commands are validated before they reach this gateway.
            // Approved requests carry the applicant's ECP-session email, which is
            // sufficient for AMS and does not require a privileged directory lookup.
            parties.normalizeCommand(action, fields);
        }
        ObjectNode param = mapper.createObjectNode();
        ArrayNode ids = param.putArray("assetIdList");
        sourceIds.forEach(ids::add);
        String date = required(fields, "date");
        String location = required(fields, "location");
        param.put("placeName", location);
        JsonNode placeId = fields.get("placeId");
        long resolvedPlaceId = placeId == null || placeId.isNull() ? 0
            : placeId.isNumber() ? placeId.asLong() : parseLong(placeId.asText());
        if (resolvedPlaceId <= 0) resolvedPlaceId = placeIdFromAssetSnapshot(assetIds, location);
        if (resolvedPlaceId > 0) param.put("placeId", resolvedPlaceId);
        if (requiresPlaceId(action) && resolvedPlaceId <= 0) {
            throw new IllegalArgumentException("AMS operation requires a placeId for the selected return location");
        }
        boolean publicReceive = "receive".equals(action) && isPublicReceive(fields);
        if ("receive".equals(action) || "borrow".equals(action) || "handover".equals(action)) {
            if (publicReceive) putPublicReceive(param, fields);
            else putEmployee(param, fields, action);
        }
        putIfPresent(param, "remark", fields.path("note").asText(""));
        String operatorAccount = fields.path("operatorAccount").asText("").trim();

        switch (action) {
            case "receive" -> {
                param.put("lastClaimTime", date);
                client.useAssets(param, operatorAccount);
            }
            case "borrow" -> {
                param.put("lastClaimTime", date);
                param.put("expectedReturnTime", required(fields, "expectedReturnDate"));
                client.borrowAssets(param, operatorAccount);
            }
            case "return" -> {
                param.put("returnTime", date);
                param.put("isSubmit", 1);
                param.put("isLeaveEmployee", fields.path("isLeaveEmployee").asInt(0));
                putReturnCompany(param, fields, assetIds);
                client.returnUsedAssets(param, operatorAccount);
            }
            case "borrow-return" -> {
                param.remove("assetIdList");
                ArrayNode returns = param.putArray("assetReturnTimeList");
                sourceIds.forEach(id -> returns.addObject().put("assetId", id).put("returnTime", date));
                param.put("isLeaveEmployee", fields.path("isLeaveEmployee").asInt(0));
                client.returnBorrowedAssets(param, operatorAccount);
            }
            case "handover" -> {
                param.put("lastClaimTime", date);
                param.put("isLeaveEmployee", fields.path("isLeaveEmployee").asInt(0));
                client.changeAssetUser(param, operatorAccount);
            }
            default -> throw new IllegalArgumentException("Unsupported AMS asset operation: " + action);
        }

        Map<Long, JsonNode> snapshots = sourceIds.size() == 1
            ? Map.of(sourceIds.get(0), client.queryAssetSnapshot(sourceIds.get(0)))
            : client.queryAssetSnapshots(sourceIds);
        assets.lockForWrite();
        Instant refreshedAt = Instant.now();
        List<JsonNode> refreshed = new ArrayList<>();
        for (long sourceId : sourceIds) {
            JsonNode snapshot = snapshots.get(sourceId);
            if (snapshot == null) {
                throw new IllegalStateException("AMS operation did not return the requested asset snapshot: " + sourceId);
            }
            writer.upsert(snapshot, refreshedAt);
            JsonNode current = assets.find("legacy-asset-" + sourceId);
            if (current == null) {
                throw new IllegalStateException("AMS operation succeeded but the local asset snapshot could not be refreshed: " + sourceId);
            }
            current = attachVerifiedPartySubject(current, fields, action, refreshedAt);
            refreshed.add(current);
        }
        return List.copyOf(refreshed);
    }

    private long sourceId(String targetId) {
        String value = targetId == null ? "" : targetId.trim();
        if (!value.startsWith("legacy-asset-")) {
            throw new IllegalArgumentException("Only AMS assets can be operated through the legacy gateway: " + targetId);
        }
        try {
            return Long.parseLong(value.substring("legacy-asset-".length()));
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid AMS asset id: " + targetId, error);
        }
    }

    private void putEmployee(ObjectNode target, ObjectNode fields, String action) {
        String prefix = "receive".equals(action) ? "receiver" : "borrow".equals(action) ? "borrower" : "receiver";
        String employeeCode = fields.path(prefix + "EmployeeCode").asText("").trim();
        String email = fields.path(prefix + "Email").asText("").trim();
        if (employeeCode.isBlank()) employeeCode = fields.path("employeeCode").asText("").trim();
        if (email.isBlank()) email = fields.path("email").asText("").trim();
        if (employeeCode.isBlank() && email.isBlank()) {
            throw new IllegalArgumentException("AMS operation requires the target employee code or email");
        }
        if (!employeeCode.isBlank()) target.put("employeeCode", employeeCode);
        else target.put("email", email);
        // AMS resolves an employee within the company directory.  The portal
        // already validated this identity against ECP, so preserve the
        // selected company/department when the legacy endpoint needs the
        // additional organization context (especially for receive).
        putIfPresent(target, "useCompanyName", fields.path("company").asText(""));
        putIfPresent(target, "departmentName", fields.path("department").asText(""));
    }

    private boolean requiresPartyResolution(String action, ObjectNode fields) {
        if ("handover".equals(action)) return true;
        if (!"receive".equals(action) && !"borrow".equals(action)) return false;
        if (isPublicReceive(fields)) return false;
        String prefix = "receive".equals(action) ? "receiver" : "borrower";
        return employeeCode(fields, prefix).isBlank() && email(fields, prefix).isBlank();
    }

    private boolean isPublicReceive(ObjectNode fields) {
        return fields.path("publicReceive").asBoolean(false)
            || "公共领用".equals(fields.path("receiveType").asText())
            || AssetPartyResolver.PUBLIC_AREA_SUBJECT.equals(fields.path("receiverSubject").asText());
    }

    private void putPublicReceive(ObjectNode target, ObjectNode fields) {
        target.put("useType", 2);
        putIfPresent(target, "departmentName", fields.path("department").asText(""));
        putIfPresent(target, "useCompanyName", fields.path("company").asText(""));
    }

    private String employeeCode(ObjectNode fields, String prefix) {
        String value = fields.path(prefix + "EmployeeCode").asText("").trim();
        return value.isBlank() ? fields.path("employeeCode").asText("").trim() : value;
    }

    private String email(ObjectNode fields, String prefix) {
        String value = fields.path(prefix + "Email").asText("").trim();
        return value.isBlank() ? fields.path("email").asText("").trim() : value;
    }

    private void putIfPresent(ObjectNode target, String name, String value) {
        if (value != null && !value.isBlank()) target.put(name, value.trim());
    }

    private void putReturnCompany(ObjectNode target, ObjectNode fields, Collection<String> assetIds) {
        String company = returnCompanyFromAssetSnapshot(assetIds);
        String companyId = returnCompanyIdFromAssetSnapshot(assetIds);
        if (company.isBlank()) company = fields.path("company").asText("").trim();
        if (company.isBlank()) company = fields.path("companyName").asText("").trim();
        if (!companyId.isBlank()) target.put("useCompany", companyId);
        if (!company.isBlank()) {
            target.put("useCompanyName", company);
            target.put("companyName", company);
        }
    }

    private String returnCompanyFromAssetSnapshot(Collection<String> assetIds) {
        for (String assetId : assetIds) {
            JsonNode asset = assets.find(assetId);
            if (asset == null || !asset.isObject()) continue;
            String company = asset.path("company").asText("").trim();
            if (company.isBlank()) company = asset.path("legacySourcePayload").path("useCompanyName").asText("").trim();
            if (company.isBlank()) company = asset.path("legacySourcePayload").path("companyName").asText("").trim();
            if (!company.isBlank()) return company;
        }
        return "";
    }

    private String returnCompanyIdFromAssetSnapshot(Collection<String> assetIds) {
        for (String assetId : assetIds) {
            JsonNode asset = assets.find(assetId);
            if (asset == null || !asset.isObject()) continue;
            String companyId = asset.path("companyId").asText("").trim();
            if (companyId.isBlank()) companyId = asset.path("legacySourcePayload").path("useCompanyId").asText("").trim();
            if (companyId.isBlank()) companyId = asset.path("legacySourcePayload").path("companyId").asText("").trim();
            if (!companyId.isBlank()) return companyId;
        }
        return "";
    }

    private JsonNode attachVerifiedPartySubject(JsonNode current, ObjectNode fields,
                                                String action, Instant syncedAt) {
        String subjectField = "borrow".equals(action) ? "borrowerSubject" : "receiverSubject";
        if (!Set.of("receive", "borrow", "handover").contains(action)
            || fields.path(subjectField).asText("").isBlank() || !current.isObject()) return current;
        String subject = fields.path(subjectField).asText("").trim();
        String targetName = "borrow".equals(action)
            ? fields.path("borrower").asText("").trim() : fields.path("receiver").asText("").trim();
        String currentOwner = current.path("owner").asText("").trim();
        if (!targetName.isBlank() && !currentOwner.isBlank() && !"未分配".equals(currentOwner)
            && !targetName.equals(currentOwner)) return current;
        if (subject.equals(current.path("ownerSubject").asText("").trim())) return current;
        ObjectNode enriched = (ObjectNode) current.deepCopy();
        enriched.put("ownerSubject", subject);
        assets.upsertFromSync(enriched, syncedAt);
        return enriched;
    }

    private String required(ObjectNode fields, String name) {
        String value = fields.path(name).asText("").trim();
        if (value.isBlank()) throw new IllegalArgumentException("AMS operation field is required: " + name);
        return value;
    }

    private boolean requiresPlaceId(String action) {
        return "return".equals(action) || "borrow-return".equals(action);
    }

    private long placeIdFromAssetSnapshot(Collection<String> assetIds, String location) {
        long fallback = 0;
        for (String assetId : assetIds) {
            JsonNode asset = assets.find(assetId);
            if (asset == null || !asset.isObject()) continue;
            long value = placeIdFromAsset(asset);
            if (value <= 0) continue;
            // Prefer an ID explicitly associated with the selected location.
            // Older AMS snapshots may only retain the asset's current location;
            // keep that verified ID as a compatibility fallback when the portal
            // location tree uses a broader parent path.
            String currentLocation = asset.path("location").asText("").trim();
            if (location.equals(currentLocation)) return value;
            if (fallback <= 0 && relatedLocationBranch(location, currentLocation)) fallback = value;
        }
        return fallback;
    }

    private boolean relatedLocationBranch(String selected, String current) {
        if (selected.isBlank() || current.isBlank()) return false;
        return selected.startsWith(current + " /") || current.startsWith(selected + " /");
    }

    private long placeIdFromAsset(JsonNode asset) {
        long value = positiveLong(asset.path("placeId"));
        if (value <= 0) value = positiveLong(asset.path("legacyPlaceId"));
        if (value <= 0) value = positiveLong(asset.path("legacySourcePayload").path("placeId"));
        if (value <= 0) value = positiveLong(asset.path("legacySourcePayload").path("placeID"));
        if (value <= 0) value = positiveLong(asset.path("legacySourcePayload").path("locationId"));
        return value;
    }

    private long positiveLong(JsonNode value) {
        if (value == null || value.isNull()) return 0;
        long parsed = value.isNumber() ? value.asLong() : parseLong(value.asText());
        return parsed > 0 ? parsed : 0;
    }

    private long parseLong(String value) {
        try {
            return Long.parseLong(value == null ? "" : value.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
