package team.acg.access.assets.feishu;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "asset-portal.feishu-action")
public class FeishuActionProperties {
    private boolean enabled;
    private String appId = "";
    private String appSecret = "";
    private String openApiBaseUrl = "https://open.feishu.cn";
    private Duration requestTimeout = Duration.ofSeconds(10);
    private String receiveReturnPath = "/assets/receive-return";
    private String borrowReturnPath = "/assets/borrow-return";
    private String handoverPath = "/assets/handover";
    private String requestsPath = "/requests";

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getAppId() { return appId; }
    public void setAppId(String appId) { this.appId = appId; }
    public String getAppSecret() { return appSecret; }
    public void setAppSecret(String appSecret) { this.appSecret = appSecret; }
    public String getOpenApiBaseUrl() { return openApiBaseUrl; }
    public void setOpenApiBaseUrl(String openApiBaseUrl) { this.openApiBaseUrl = openApiBaseUrl; }
    public Duration getRequestTimeout() { return requestTimeout; }
    public void setRequestTimeout(Duration requestTimeout) { this.requestTimeout = requestTimeout; }
    public String getReceiveReturnPath() { return receiveReturnPath; }
    public void setReceiveReturnPath(String receiveReturnPath) { this.receiveReturnPath = receiveReturnPath; }
    public String getBorrowReturnPath() { return borrowReturnPath; }
    public void setBorrowReturnPath(String borrowReturnPath) { this.borrowReturnPath = borrowReturnPath; }
    public String getHandoverPath() { return handoverPath; }
    public void setHandoverPath(String handoverPath) { this.handoverPath = handoverPath; }
    public String getRequestsPath() { return requestsPath; }
    public void setRequestsPath(String requestsPath) { this.requestsPath = requestsPath; }
}
