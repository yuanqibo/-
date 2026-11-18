package team.acg.access.assets.feishu;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FeishuAppLinkTest {
    @Test
    void opensWebAppInsideFeishu() {
        assertThat(FeishuAppLink.build("cli_test", "https://asset.acg.team", "/assets/borrow-return"))
            .isEqualTo("https://applink.feishu.cn/client/web_app/open?appId=cli_test&path=%2Fassets%2Fborrow-return");
    }

    @Test
    void encodesPathQueryAndSpaces() {
        assertThat(FeishuAppLink.build("cli_test", "https://asset.acg.team", "assets/requests?tab=my actions"))
            .isEqualTo("https://applink.feishu.cn/client/web_app/open?appId=cli_test&path=%2Fassets%2Frequests%3Ftab%3Dmy%20actions");
    }

    @Test
    void fallsBackToPublicUrlWithoutAppId() {
        assertThat(FeishuAppLink.build("", "https://asset.acg.team/", "/assets/stocktake"))
            .isEqualTo("https://asset.acg.team/assets/stocktake");
    }

    @Test
    void returnsAbsoluteUrlUnchanged() {
        assertThat(FeishuAppLink.build("cli_test", "https://asset.acg.team", "https://example.com/handle"))
            .isEqualTo("https://example.com/handle");
    }

    @Test
    void returnsEmptyWithoutActionPath() {
        assertThat(FeishuAppLink.build("cli_test", "https://asset.acg.team", "")).isEmpty();
    }
}
