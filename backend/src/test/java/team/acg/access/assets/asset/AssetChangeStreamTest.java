package team.acg.access.assets.asset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AssetChangeStreamTest {

    @Test
    void tracksSubscribersAndClearsThemOnShutdown() {
        AssetChangeStream stream = new AssetChangeStream();
        assertThat(stream.subscribe()).isNotNull();
        assertThat(stream.connectionCount()).isEqualTo(1);

        stream.publishSoon();
        stream.shutdown();

        assertThat(stream.connectionCount()).isZero();
    }
}
