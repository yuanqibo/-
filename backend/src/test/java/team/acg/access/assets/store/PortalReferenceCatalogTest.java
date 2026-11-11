package team.acg.access.assets.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PortalReferenceCatalogTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AppStoreRepository repository = mock(AppStoreRepository.class);
    private final PortalReferenceCatalog catalog = new PortalReferenceCatalog(repository);

    @Test
    void handlesLegacyLocationTreesWithoutDomesticMetadata() throws Exception {
        var locations = mapper.readTree("""
            [{"id":"cn","name":"杭州公司","children":[
              {"id":"cn-floor","name":"19幢1楼","children":[]}]},
             {"id":"sea","name":"东南亚","children":[
              {"id":"sg","name":"新加坡","children":[]}]}]
            """);
        when(repository.find(PortalReferenceCatalog.LOCATION_KEY)).thenReturn(
            Optional.of(new AppStoreRepository.StoreValue(locations, Instant.now())));

        assertThat(catalog.isDomesticLocation("杭州公司 / 19幢1楼")).isTrue();
        assertThat(catalog.isDomesticLocation("东南亚 / 新加坡")).isFalse();
    }

    @Test
    void resolvesUniqueLeafLocationsToShortNames() throws Exception {
        var locations = mapper.readTree("""
            [{"id":"cn","name":"杭州公司","children":[
              {"id":"cn-floor","name":"19幢5楼","children":[]},
              {"id":"cn-store","name":"仓库","children":[]}]},
             {"id":"nb","name":"宁波公司","children":[
              {"id":"nb-store","name":"仓库","children":[]}]}]
            """);
        when(repository.find(PortalReferenceCatalog.LOCATION_KEY)).thenReturn(
            Optional.of(new AppStoreRepository.StoreValue(locations, Instant.now())));

        assertThat(catalog.resolveLocation("19幢5楼")).contains("19幢5楼");
        assertThat(catalog.resolveLocation("杭州公司/19幢5楼")).contains("19幢5楼");
        assertThat(catalog.resolveLocation("杭州公司 / 19幢5楼")).contains("19幢5楼");
        assertThat(catalog.resolveLocation("杭州公司")).contains("杭州公司");
        assertThat(catalog.resolveLocation("仓库")).isEmpty();
        assertThat(catalog.resolveLocation("不存在的位置")).isEmpty();
    }
}
