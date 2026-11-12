package team.acg.access.assets.feishu;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "asset-portal.feishu-stocktake")
public class FeishuStocktakeProperties {
    private boolean enabled;
    private String appId = "";
    private String appSecret = "";
    private String openApiBaseUrl = "https://open.feishu.cn";
    private String path = "/assets/stocktake";
    private Duration requestTimeout = Duration.ofSeconds(10);

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    public String getAppSecret() { return appSecret; }
    public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
    public String getOpenApiBaseUrl() { return openApiBaseUrl; }
    public void setOpenApiBaseUrl(String openApiBaseUrl) { this.openApiBaseUrl = openApiBaseUrl; }
    public String getPath() { return path; }
    public void setPath(String path) { this.path = path; }
    public Duration getRequestTimeout() { return requestTimeout; }
    public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
}
