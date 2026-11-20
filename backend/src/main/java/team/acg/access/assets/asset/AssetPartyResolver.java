package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.idanchuang.ecp.api.common.model.directory.EcpUserProfile;
import com.idanchuang.ecp.sdk.client.exception.EcpPermissionDeniedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import team.acg.access.assets.ecp.EcpDirectoryUserService;
import team.acg.access.assets.ecp.EcpSecurityPolicy;
import team.acg.access.assets.ecp.EcpSelectableDirectoryService;
import team.acg.access.assets.ecp.EcpSelectableDirectoryService.DirectorySnapshot;

import java.util.ArrayList;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class AssetPartyResolver {
    public static final String PUBLIC_AREA_SUBJECT = "asset:public-area";
    static final String LEGACY_OWNER_SUBJECT_PREFIX = "asset:legacy-owner:";
    private static final Set<String> NO_CURRENT_OWNER_STATUSES = Set.of(
        "空闲", "闲置", "上架", "待验收", "处置中", "已处置", "已报废");
    private final ObjectProvider<EcpDirectoryUserService> directoryUsers;
    private final ObjectProvider<EcpSelectableDirectoryService> selectableDirectory;
    private final EcpSecurityPolicy securityPolicy;

    public AssetPartyResolver(ObjectProvider<EcpDirectoryUserService> directoryUsers,
                              ObjectProvider<EcpSelectableDirectoryService> selectableDirectory,
                              EcpSecurityPolicy securityPolicy) {
        this.directoryUsers = directoryUsers;
        this.selectableDirectory = selectableDirectory;
        this.securityPolicy = securityPolicy;
    }

    public JsonNode normalizeDraft(JsonNode draft) {
        if (draft == null || !draft.isObject()) return draft;
        ObjectNode normalized = (ObjectNode) draft.deepCopy();
        String owner = normalized.path("owner").asText("").trim();
        if (owner.isEmpty() || "未分配".equals(owner)) {
            normalized.put("owner", "未分配");
            normalized.put("ownerSubject", "");
            return normalized;
        }
        normalizeParty(normalized, "ownerSubject", "owner");
        return normalized;
    }

    public List<JsonNode> normalizeReplacementDrafts(List<JsonNode> drafts, String authorization) {
        if (drafts == null) return null;
        List<ObjectNode> normalized = new ArrayList<>();
        Set<String> namesToResolve = new LinkedHashSet<>();
        Set<String> emailsToResolve = new LinkedHashSet<>();
        for (JsonNode draft : drafts) {
            if (draft == null || !draft.isObject()) {
                throw new IllegalArgumentException("Every replacement asset must be an object");
            }
            ObjectNode item = (ObjectNode) draft.deepCopy();
            String owner = item.path("owner").asText("").trim();
            if (owner.isEmpty() || "未分配".equals(owner)) {
                item.put("owner", "未分配");
                item.put("ownerSubject", "");
            } else if (item.path("ownerSubject").asText("").isBlank()) {
                String email = normalizedEmail(item.path("email").asText(""));
                if (email.isBlank()) namesToResolve.add(owner);
                else emailsToResolve.add(email);
            }
            normalized.add(item);
        }
        if (!namesToResolve.isEmpty() || !emailsToResolve.isEmpty()) {
            if (securityPolicy.testBypassEnabled()) {
                throw new IllegalArgumentException("Replacement assets with owners require ECP directory validation");
            }
            if (!securityPolicy.enabled()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "ECP directory validation is unavailable");
            }
            EcpDirectoryUserService service = directoryUsers.getIfAvailable();
            if (service == null) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "ECP directory validation is unavailable");
            }
            Map<String, EcpDirectoryUserService.DirectoryParty> partiesByName;
            Map<String, EcpDirectoryUserService.DirectoryParty> partiesByEmail;
            try {
                partiesByName = namesToResolve.isEmpty() ? Map.of() : service.requireByNames(namesToResolve);
                partiesByEmail = emailsToResolve.isEmpty() ? Map.of() : service.requireByEmails(emailsToResolve);
            } catch (EcpPermissionDeniedException denied) {
                EcpSelectableDirectoryService selectable = selectableDirectory.getIfAvailable();
                if (selectable == null) throw denied;
                List<EcpUserProfile> candidates = new ArrayList<>(selectable.snapshot(authorization).users());
                Set<String> unresolvedNames = service.namesWithoutUniqueMatch(namesToResolve, candidates);
                if (!unresolvedNames.isEmpty()) {
                    candidates.removeIf(profile -> unresolvedNames.contains(profile.name() == null ? "" : profile.name().trim()));
                    candidates.addAll(selectable.exactNameMatches(unresolvedNames, authorization));
                }
                Set<String> unresolvedEmails = service.emailsWithoutUniqueMatch(emailsToResolve, candidates);
                if (!unresolvedEmails.isEmpty()) {
                    candidates.removeIf(profile -> unresolvedEmails.contains(normalizedEmail(profile.email())));
                    candidates.addAll(selectable.exactEmailMatches(unresolvedEmails, authorization));
                }
                Set<String> unresolvedAfterSearch = service.namesWithoutUniqueMatch(namesToResolve, candidates);
                Set<String> unresolvedEmailsAfterSearch = service.emailsWithoutUniqueMatch(emailsToResolve, candidates);
                if (!unresolvedEmailsAfterSearch.isEmpty()) {
                    throw new IllegalArgumentException("电子邮箱无法唯一匹配 ECP 账号目录："
                        + String.join("、", unresolvedEmailsAfterSearch));
                }
                Set<String> resolvedNames = new LinkedHashSet<>(namesToResolve);
                resolvedNames.removeAll(unresolvedAfterSearch);
                Map<String, EcpDirectoryUserService.DirectoryParty> selectableParties = new LinkedHashMap<>();
                if (!resolvedNames.isEmpty()) {
                    selectableParties.putAll(service.requireByNames(resolvedNames, candidates));
                }
                unresolvedAfterSearch.forEach(name -> selectableParties.put(name,
                    new EcpDirectoryUserService.DirectoryParty(legacyOwnerSubject(name), name, "", "", "", "")));
                partiesByName = Map.copyOf(selectableParties);
                partiesByEmail = emailsToResolve.isEmpty()
                    ? Map.of() : service.requireByEmails(emailsToResolve, candidates);
            }
            Map<String, EcpDirectoryUserService.DirectoryParty> resolvedPartiesByName = partiesByName;
            Map<String, EcpDirectoryUserService.DirectoryParty> resolvedPartiesByEmail = partiesByEmail;
            normalized.forEach(item -> {
                String owner = item.path("owner").asText("").trim();
                String email = normalizedEmail(item.path("email").asText(""));
                EcpDirectoryUserService.DirectoryParty party = email.isBlank()
                    ? resolvedPartiesByName.get(owner) : resolvedPartiesByEmail.get(email);
                if (party != null) {
                    if (!email.isBlank() && !owner.equals(party.name())) {
                        throw new IllegalArgumentException("电子邮箱“" + email + "”对应的 ECP 姓名与使用人“" + owner + "”不一致");
                    }
                    applyParty(item, "ownerSubject", "owner", party);
                }
            });
        }
        return normalized.stream().map(JsonNode.class::cast).toList();
    }

    public void normalizeCommand(String action, ObjectNode fields) {
        switch (action) {
            case "receive" -> {
                if (isPublicReceive(fields)) {
                    fields.put("receiver", "公共领用");
                    fields.put("receiverSubject", PUBLIC_AREA_SUBJECT);
                } else {
                    normalizeParty(fields, "receiverSubject", "receiver");
                }
            }
            case "receive-import" -> normalizeImportOperations(fields, "receive");
            case "update-import" -> normalizeImportOperations(fields, "edit");
            case "borrow" -> normalizeParty(fields, "borrowerSubject", "borrower");
            case "handover" -> {
                if ("公共交接".equals(fields.path("handoverType").asText())) {
                    fields.put("receiver", "公共区域");
                    fields.put("receiverSubject", PUBLIC_AREA_SUBJECT);
                    fields.put("departmentUnionId", "");
                } else {
                    normalizeParty(fields, "receiverSubject", "receiver");
                }
            }
            case "edit", "batch-edit" -> {
                if (fields.has("owner")) {
                    String owner = fields.path("owner").asText("").trim();
                    if (owner.isEmpty() || "未分配".equals(owner)) {
                        fields.put("owner", "未分配");
                        fields.put("ownerSubject", "");
                    } else {
                        normalizeParty(fields, "ownerSubject", "owner");
                    }
                }
            }
            case "admin-status" -> {
                if ("空闲".equals(fields.path("targetStatus").asText())) {
                    fields.put("owner", "未分配");
                    fields.put("ownerSubject", "");
                } else if (fields.has("owner") || fields.has("ownerSubject")) {
                    normalizeParty(fields, "ownerSubject", "owner");
                }
            }
            default -> {
                // This command does not assign an asset to a person.
            }
        }
    }

    private boolean isPublicReceive(ObjectNode fields) {
        return fields.path("publicReceive").asBoolean(false)
            || "公共领用".equals(fields.path("receiveType").asText())
            || PUBLIC_AREA_SUBJECT.equals(fields.path("receiverSubject").asText());
    }

    /** Enrich legacy asset rows with identity fields from the ECP directory. */
    private static final Logger log = LoggerFactory.getLogger(AssetPartyResolver.class);
    private static final long DIRECTORY_BUDGET_MS = 2_500;
    private static final ExecutorService DIRECTORY_EXECUTOR = new ThreadPoolExecutor(
        1, 2, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
        runnable -> {
            Thread thread = new Thread(runnable, "asset-directory-enrich");
            thread.setDaemon(true);
            return thread;
        },
        new ThreadPoolExecutor.AbortPolicy());

    /**
     * Directory lookups are remote and can take seconds on a cold cache. The asset list
     * must not hang on them: return the assets first and let the next refresh pick up
     * the resolved emails once the snapshot is cached.
     */
    public List<JsonNode> enrichOwnerEmails(List<JsonNode> assets, String authorization) {
        if (assets == null || assets.isEmpty()) return assets;
        try {
            return DIRECTORY_EXECUTOR.submit(() -> enrichOwnerEmailsBlocking(assets, authorization))
                .get(DIRECTORY_BUDGET_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException error) {
            log.warn("Owner email enrichment exceeded {} ms; returning the asset list without directory data",
                DIRECTORY_BUDGET_MS);
            return assets;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return assets;
        } catch (ExecutionException | RejectedExecutionException error) {
            log.warn("Owner email enrichment failed: {}", error.getMessage());
            return assets;
        }
    }

    private List<JsonNode> enrichOwnerEmailsBlocking(List<JsonNode> assets, String authorization) {
        boolean hasBearer = authorization != null && authorization.trim().startsWith("Bearer ");

        Map<String, EcpUserProfile> bySubject = new LinkedHashMap<>();
        Map<String, List<EcpUserProfile>> byEmail = new LinkedHashMap<>();
        Map<String, List<EcpUserProfile>> byEmployeeCode = new LinkedHashMap<>();
        Map<String, List<EcpUserProfile>> byName = new LinkedHashMap<>();
        EcpSelectableDirectoryService directory = selectableDirectory.getIfAvailable();
        if (hasBearer && directory != null) {
            DirectorySnapshot snapshot = null;
            try {
                snapshot = directory.cachedSnapshot(authorization);
            } catch (RuntimeException ignored) {
                // Fall through: the list must render without directory data.
            }
            if (snapshot == null) {
                // Cold cache: warm it in the background instead of blocking the page.
                try {
                    directory.prefetch(authorization);
                } catch (RuntimeException ignored) {
                    // Nothing to do; the list still renders.
                }
                return assets;
            }
            snapshot.users().forEach(profile -> indexProfile(
                profile, bySubject, byEmail, byEmployeeCode, byName));
        }

        List<OwnerIdentity> identities = assets.stream().map(this::ownerIdentity).toList();
        Set<String> unresolvedNames = identities.stream()
            .filter(identity -> !identity.name().isEmpty() && !"未分配".equals(identity.name()))
            .filter(identity -> identity.email().isEmpty())
            .filter(identity -> findProfile(identity, bySubject, byEmail, byEmployeeCode, byName) == null)
            .map(OwnerIdentity::name)
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Set<String> unresolvedEmails = identities.stream()
            .filter(identity -> !identity.email().isEmpty())
            .filter(identity -> findProfile(identity, bySubject, byEmail, byEmployeeCode, byName) == null)
            .map(identity -> normalizedEmail(identity.email()))
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));

        Map<String, EcpDirectoryUserService.DirectoryParty> byApplicationName = Map.of();
        Map<String, EcpDirectoryUserService.DirectoryParty> byApplicationEmail = Map.of();
        EcpDirectoryUserService applicationDirectory = directoryUsers.getIfAvailable();
        if (hasBearer && applicationDirectory != null) {
            try {
                if (!unresolvedNames.isEmpty()) byApplicationName = applicationDirectory.requireByNames(unresolvedNames);
            } catch (RuntimeException ignored) {
                // Ambiguous names must remain unresolved rather than being guessed.
            }
            try {
                if (!unresolvedEmails.isEmpty()) byApplicationEmail = applicationDirectory.requireByEmails(unresolvedEmails);
            } catch (RuntimeException ignored) {
                // An unavailable directory must not hide the asset list.
            }
        }

        Map<String, EcpDirectoryUserService.DirectoryParty> applicationNames = byApplicationName;
        Map<String, EcpDirectoryUserService.DirectoryParty> applicationEmails = byApplicationEmail;
        return assets.stream().map(asset -> enrichOwnerFields(asset, bySubject, byEmail, byEmployeeCode, byName,
            applicationNames, applicationEmails)).toList();
    }

    private void indexProfile(EcpUserProfile profile, Map<String, EcpUserProfile> bySubject,
                              Map<String, List<EcpUserProfile>> byEmail,
                              Map<String, List<EcpUserProfile>> byEmployeeCode,
                              Map<String, List<EcpUserProfile>> byName) {
        if (profile == null) return;
        String subject = text(profile.unionId());
        String email = normalizedEmail(profile.email());
        String employeeCode = normalizedKey(profile.employeeNo());
        String name = text(profile.name());
        if (!subject.isEmpty()) bySubject.putIfAbsent(subject, profile);
        if (!email.isEmpty()) byEmail.computeIfAbsent(email, ignored -> new ArrayList<>()).add(profile);
        if (!employeeCode.isEmpty()) byEmployeeCode.computeIfAbsent(employeeCode, ignored -> new ArrayList<>()).add(profile);
        if (!name.isEmpty()) byName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(profile);
    }

    private JsonNode enrichOwnerFields(JsonNode asset, Map<String, EcpUserProfile> bySubject,
                                       Map<String, List<EcpUserProfile>> byEmail,
                                       Map<String, List<EcpUserProfile>> byEmployeeCode,
                                       Map<String, List<EcpUserProfile>> byName,
                                       Map<String, EcpDirectoryUserService.DirectoryParty> byApplicationName,
                                       Map<String, EcpDirectoryUserService.DirectoryParty> byApplicationEmail) {
        if (asset == null || !asset.isObject()) return asset;
        OwnerIdentity identity = ownerIdentity(asset);
        if (identity.name().isEmpty() || "未分配".equals(identity.name())) return asset;
        EcpUserProfile profile = findProfile(identity, bySubject, byEmail, byEmployeeCode, byName);
        EcpDirectoryUserService.DirectoryParty party = profile == null
            ? byApplicationEmail.get(normalizedEmail(identity.email()))
            : null;
        if (party == null && profile == null) party = byApplicationName.get(identity.name());

        ObjectNode enriched = (ObjectNode) asset.deepCopy();
        if (legacyMatchesOwner(asset, identity.name())) {
            copyLegacyValue(enriched, "email", "email");
            copyLegacyValue(enriched, "employeeCode", "employeeCode", "employeeNo");
            copyLegacyValue(enriched, "department", "departmentName", "department");
            copyLegacyValue(enriched, "departmentUnionId", "departmentUnionId", "departmentId");
        }
        if (profile != null) applyProfile(enriched, profile);
        else if (party != null) applyPartyFields(enriched, party);
        return enriched.equals(asset) ? asset : enriched;
    }

    private EcpUserProfile findProfile(OwnerIdentity identity, Map<String, EcpUserProfile> bySubject,
                                       Map<String, List<EcpUserProfile>> byEmail,
                                       Map<String, List<EcpUserProfile>> byEmployeeCode,
                                       Map<String, List<EcpUserProfile>> byName) {
        EcpUserProfile profile = bySubject.get(identity.subject());
        if (profile != null) return profile;
        profile = unique(byEmail.get(normalizedEmail(identity.email())));
        if (profile != null) return profile;
        profile = unique(byEmployeeCode.get(normalizedKey(identity.employeeCode())));
        if (profile != null) return profile;
        return unique(byName.get(identity.name()));
    }

    private EcpUserProfile unique(List<EcpUserProfile> profiles) {
        return profiles == null || profiles.size() != 1 ? null : profiles.get(0);
    }

    private OwnerIdentity ownerIdentity(JsonNode asset) {
        if (NO_CURRENT_OWNER_STATUSES.contains(assetText(asset, "status"))) {
            return new OwnerIdentity("", "", "", "");
        }
        String name = assetText(asset, "owner");
        // A legacy employeeName describes the last historical user, not the
        // current one. Never use it to populate the current owner's identity:
        // idle assets have owner=未分配 and must not inherit an old mailbox.
        if (name.isEmpty() || "未分配".equals(name)) return new OwnerIdentity("", "", "", "");
        JsonNode source = asset != null && asset.path("legacySourcePayload").isObject()
            ? asset.path("legacySourcePayload") : null;
        boolean legacyNameMatches = legacyMatchesOwner(asset, name);
        String email = assetText(asset, "email");
        String employeeCode = assetText(asset, "employeeCode", "employeeNo");
        if (legacyNameMatches) {
            if (email.isEmpty()) email = sourceText(source, "email");
            if (employeeCode.isEmpty()) employeeCode = sourceText(source, "employeeCode", "employeeNo");
        }
        return new OwnerIdentity(
            name,
            assetText(asset, "ownerSubject"),
            email,
            employeeCode);
    }

    private String assetText(JsonNode asset, String... fields) {
        for (String field : fields) {
            String value = text(asset == null ? "" : asset.path(field).asText(""));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private boolean legacyMatchesOwner(JsonNode asset, String ownerName) {
        JsonNode source = asset == null ? null : asset.path("legacySourcePayload");
        if (source == null || !source.isObject()) return false;
        return ownerName != null && !ownerName.isEmpty() && ownerName.equals(sourceText(source, "employeeName"));
    }

    private void copyLegacyValue(ObjectNode target, String targetField, String... sourceFields) {
        if (!text(target.path(targetField).asText("")).isEmpty()) return;
        JsonNode source = target.path("legacySourcePayload");
        if (!source.isObject()) return;
        String value = sourceText(source, sourceFields);
        if (!value.isEmpty()) target.put(targetField, value);
    }

    private String sourceText(JsonNode source, String... fields) {
        if (source == null) return "";
        for (String field : fields) {
            String value = text(source.path(field).asText(""));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private void applyProfile(ObjectNode target, EcpUserProfile profile) {
        if (!text(profile.unionId()).isEmpty()) target.put("ownerSubject", profile.unionId());
        if (!text(profile.email()).isEmpty()) target.put("email", profile.email());
        if (!text(profile.employeeNo()).isEmpty()) target.put("employeeCode", profile.employeeNo());
        String department = profile.departments() == null || profile.departments().isEmpty()
            ? text(profile.orgNodeName()) : text(profile.departments().get(0).name());
        String departmentId = profile.departments() == null || profile.departments().isEmpty()
            ? text(profile.orgNodeUnionId()) : text(profile.departments().get(0).unionId());
        if (!department.isEmpty()) target.put("department", department);
        if (!departmentId.isEmpty()) target.put("departmentUnionId", departmentId);
    }

    private void applyPartyFields(ObjectNode target, EcpDirectoryUserService.DirectoryParty party) {
        if (!text(party.subject()).isEmpty()) target.put("ownerSubject", party.subject());
        if (!text(party.email()).isEmpty()) target.put("email", party.email());
        if (!text(party.employeeCode()).isEmpty()) target.put("employeeCode", party.employeeCode());
        if (!text(party.department()).isEmpty()) target.put("department", party.department());
        if (!text(party.departmentUnionId()).isEmpty()) target.put("departmentUnionId", party.departmentUnionId());
    }

    private record OwnerIdentity(String name, String subject, String email, String employeeCode) {}

    private void normalizeImportOperations(ObjectNode fields, String itemAction) {
        JsonNode operations = fields.get("operations");
        if (operations == null || !operations.isObject()) return;
        operations.fields().forEachRemaining(entry -> {
            if (entry.getValue().isObject()) normalizeCommand(itemAction, (ObjectNode) entry.getValue());
        });
    }

    private void normalizeParty(ObjectNode target, String subjectField, String nameField) {
        if (securityPolicy.testBypassEnabled()) return;
        if (!securityPolicy.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "ECP directory validation is unavailable");
        }
        EcpDirectoryUserService service = directoryUsers.getIfAvailable();
        if (service == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "ECP directory validation is unavailable");
        }
        EcpDirectoryUserService.DirectoryParty party = service.requireBySubject(target.path(subjectField).asText());
        applyParty(target, subjectField, nameField, party);
    }

    private void applyParty(ObjectNode target, String subjectField, String nameField,
                            EcpDirectoryUserService.DirectoryParty party) {
        target.put(subjectField, party.subject());
        target.put(nameField, party.name());
        target.put("departmentUnionId", party.departmentUnionId());
        target.put("department", party.department());
        target.put("companyUnionId", party.companyUnionId());
        target.put("company", party.company());
        if (!party.employeeCode().isBlank()) target.put("employeeCode", party.employeeCode());
        if (!party.email().isBlank()) target.put("email", party.email());
    }

    private String legacyOwnerSubject(String name) {
        return LEGACY_OWNER_SUBJECT_PREFIX
            + java.util.UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    private String text(String value) {
        return value == null ? "" : value.trim();
    }

    private String normalizedKey(String value) {
        return text(value).toLowerCase(Locale.ROOT);
    }

    private String normalizedEmail(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
