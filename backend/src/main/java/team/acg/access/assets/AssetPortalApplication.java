package team.acg.access.assets;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import team.acg.access.assets.feishu.FeishuH5Properties;
import team.acg.access.assets.feishu.FeishuStocktakeProperties;
import team.acg.access.assets.feishu.FeishuActionProperties;
import team.acg.access.assets.approval.OaApprovalProperties;
import team.acg.access.assets.sync.LegacyAssetSyncProperties;

@SpringBootApplication
@EnableConfigurationProperties({LegacyAssetSyncProperties.class, FeishuH5Properties.class, FeishuStocktakeProperties.class,
    FeishuActionProperties.class, OaApprovalProperties.class})
public class AssetPortalApplication {
    public static void main(String[] args) {
        SpringApplication.run(AssetPortalApplication.class, args);
    }
}
