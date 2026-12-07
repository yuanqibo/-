package team.acg.access.assets.asset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:asset-version-test;MODE=MySQL;DB_CLOSE_DELAY=-1")
class AssetRepositoryVersionTest {
    @Autowired AssetRepository repository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void clear() {
        jdbc.update("DELETE FROM asset_record");
    }

    @Test
    void incrementsChangedRowsAndRejectsAStaleVersion() throws Exception {
        var first = mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\",\"name\":\"初始\"}");
        repository.replaceAll(List.of(first), Map.of(), Instant.now());
        Map<String, AssetRepository.AssetRecord> versionOne = repository.findAllRecords();
        assertThat(versionOne.get("A-1").version()).isEqualTo(1);

        var second = mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\",\"name\":\"更新\"}");
        repository.replaceAll(List.of(second), versionOne, Instant.now());
        assertThat(repository.findAllRecords().get("A-1").version()).isEqualTo(2);

        var stale = mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\",\"name\":\"过期覆盖\"}");
        assertThatThrownBy(() -> repository.replaceAll(List.of(stale), versionOne, Instant.now()))
            .isInstanceOf(AssetVersionConflictException.class);
        assertThat(repository.findAllRecords().get("A-1").document().path("name").asText()).isEqualTo("更新");
    }

    @Test
    void leavesUnchangedRowsAtTheirCurrentVersion() throws Exception {
        var asset = mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\"}");
        repository.replaceAll(List.of(asset), Map.of(), Instant.now());
        Map<String, AssetRepository.AssetRecord> current = repository.findAllRecords();

        repository.replaceAll(List.of(asset.deepCopy()), current, Instant.now());

        assertThat(repository.findAllRecords().get("A-1").version()).isEqualTo(1);
    }

    @Test
    void returnsChangedRowsNewestFirstLikeTheFullList() throws Exception {
        Instant base = Instant.parse("2026-12-07T00:00:00Z");
        for (int index = 1; index <= 3; index++) {
            String id = "A-" + index;
            jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?)",
                id, "空闲", "{\"id\":\"" + id + "\",\"status\":\"空闲\"}", 1L,
                java.sql.Timestamp.from(base.plusMillis(index * 1000L)));
        }

        List<JsonNode> changes = repository.findActiveUpdatedBetween(
            base.minusSeconds(1), base.plusSeconds(10), 10);
        List<JsonNode> full = repository.findActive();

        assertThat(changes).extracting(value -> value.path("id").asText())
            .containsExactly("A-3", "A-2", "A-1");
        assertThat(full).extracting(value -> value.path("id").asText())
            .containsExactly("A-3", "A-2", "A-1");
    }

    @Test
    void batchesLargeInsertsAndAuditRows() throws Exception {
        List<JsonNode> assets = new ArrayList<>();
        for (int index = 0; index < 1200; index++) {
            assets.add(mapper.readTree("{\"id\":\"B-" + index + "\",\"status\":\"空闲\"}"));
        }
        repository.replaceAll(assets, Map.of(), Instant.now());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_record", Integer.class)).isEqualTo(1200);
        Map<String, AssetRepository.AssetRecord> current = repository.findAllRecords();
        assertThat(current).hasSize(1200);

        List<AssetRepository.AuditEntry> entries = current.keySet().stream()
            .map(id -> new AssetRepository.AuditEntry(id, "CREATE", null, "空闲"))
            .toList();
        repository.appendAudits(entries, Instant.now());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM asset_audit_log", Integer.class)).isEqualTo(1200);
    }

    @Test
    void loadsOnlyRequestedAssetDocumentsAndHandlesAnEmptySelection() throws Exception {
        var first = mapper.readTree("{\"id\":\"A-1\",\"status\":\"空闲\"}");
        var second = mapper.readTree("{\"id\":\"A-2\",\"status\":\"领用\"}");
        repository.replaceAll(List.of(first, second), Map.of(), Instant.now());
        // An unrelated invalid document must not be read during a targeted command.
        jdbc.update("INSERT INTO asset_record (asset_id, status, document, version, updated_at) "
            + "VALUES (?, ?, ?, ?, ?)", "UNRELATED", "空闲", "invalid-json", 1L, java.sql.Timestamp.from(Instant.now()));

        assertThat(repository.findByIds(Set.of("A-1", "A-2", "MISSING")))
            .containsExactlyInAnyOrder(first, second);
        assertThat(repository.findByIds(Set.of())).isEmpty();
        assertThat(repository.findByIds(Set.of("MISSING' OR '1'='1"))).isEmpty();
    }

    @Test
    void sourceSnapshotRemovesLocalAndStaleSourceRows() throws Exception {
        var local = mapper.readTree("{\"id\":\"LOCAL-1\",\"status\":\"空闲\"}");
        var currentLegacy = mapper.readTree("{\"id\":\"legacy-asset-1\",\"sourceSystem\":\"bear-rental-ams\",\"status\":\"空闲\"}");
        var staleLegacy = mapper.readTree("{\"id\":\"legacy-asset-2\",\"sourceSystem\":\"bear-rental-ams\",\"status\":\"已处置\"}");
        repository.replaceAll(List.of(local, currentLegacy, staleLegacy), Map.of(), Instant.now());

        assertThat(repository.reconcileSourceSnapshot("bear-rental-ams", Set.of("legacy-asset-1"))).isEqualTo(2);
        assertThat(repository.findAllRecords()).containsKey("legacy-asset-1").doesNotContainKeys("LOCAL-1", "legacy-asset-2");
    }

    @Test
    void backfillsStandardAssetCodesFromEarlierLegacySyncRecords() throws Exception {
        var legacy = mapper.readTree("{\"id\":\"legacy-asset-1\",\"sourceSystem\":\"bear-rental-ams\",\"status\":\"领用\",\"legacyAssetCode\":\"PC-001\"}");
        var local = mapper.readTree("{\"id\":\"LOCAL-1\",\"status\":\"空闲\",\"legacyAssetCode\":\"LOCAL-CODE\"}");
        repository.replaceAll(List.of(legacy, local), Map.of(), Instant.now());

        assertThat(repository.backfillLegacyAssetCodes("bear-rental-ams", Instant.now())).isEqualTo(1);
        assertThat(repository.find("legacy-asset-1").path("assetCode").asText()).isEqualTo("PC-001");
        assertThat(repository.find("LOCAL-1").path("assetCode").asText()).isEmpty();
        assertThat(repository.backfillLegacyAssetCodes("bear-rental-ams", Instant.now())).isZero();
    }
}
