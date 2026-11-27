package team.acg.access.assets.approval;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@ConfigurationProperties(prefix = "asset-portal.oa-approval")
public class OaApprovalProperties {
    private boolean enabled;
    private String baseUrl = "https://gate.danchuangglobal.com/api/approval-dingding";
    private String token = "";
    /**
     * OA 侧的流程编号直查地址。网关的 /getProcessNumberListByOaIds 未放行时作为
     * 兜底通道，留空表示只走网关。
     */
    private String processNumberUrl = "";
    /**
     * OA 自己的流程查询 WebService。网关的“消息审批记录”不会随 OA 客户端审批
     * 更新，因此归档状态以这里返回的 currentNodeName / 审批日志为准。
     */
    private String workflowServiceUrl = "https://oa.accesscorporate.com.cn/services/WorkflowService";
    private long workflowId = 602;
    private String detailTable = "formtable_main_38_dt1";
    private List<Workflow> workflows = new ArrayList<>();
    private Duration requestTimeout = Duration.ofSeconds(10);
    private long reconciliationDelayMs = 30_000;
    private long reconciliationIntervalMs = 60_000;
    private int batchSize = 50;
    private int maxExecutionAttempts = 5;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getProcessNumberUrl() {
        return processNumberUrl;
    }

    public void setProcessNumberUrl(String processNumberUrl) {
        this.processNumberUrl = processNumberUrl;
    }

    public String getWorkflowServiceUrl() {
        return workflowServiceUrl;
    }

    public void setWorkflowServiceUrl(String workflowServiceUrl) {
        this.workflowServiceUrl = workflowServiceUrl;
    }

    public long getWorkflowId() {
        return workflowId;
    }

    public void setWorkflowId(long workflowId) {
        this.workflowId = workflowId;
    }

    public String getDetailTable() {
        return detailTable;
    }

    public void setDetailTable(String detailTable) {
        this.detailTable = detailTable;
    }

    public List<Workflow> getWorkflows() {
        return workflows;
    }

    public void setWorkflows(List<Workflow> workflows) {
        this.workflows = workflows == null ? new ArrayList<>() : new ArrayList<>(workflows);
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public long getReconciliationDelayMs() {
        return reconciliationDelayMs;
    }

    public void setReconciliationDelayMs(long reconciliationDelayMs) {
        this.reconciliationDelayMs = reconciliationDelayMs;
    }

    public long getReconciliationIntervalMs() {
        return reconciliationIntervalMs;
    }

    public void setReconciliationIntervalMs(long reconciliationIntervalMs) {
        this.reconciliationIntervalMs = reconciliationIntervalMs;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public int getMaxExecutionAttempts() {
        return maxExecutionAttempts;
    }

    public void setMaxExecutionAttempts(int maxExecutionAttempts) {
        this.maxExecutionAttempts = maxExecutionAttempts;
    }

    public String normalizedBaseUrl() {
        String value = text(baseUrl);
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.isEmpty()) throw new IllegalStateException("OA approval base URL is required");
        return value;
    }

    public int effectiveBatchSize() {
        return Math.max(1, Math.min(batchSize, 200));
    }

    public int effectiveMaxExecutionAttempts() {
        return Math.max(1, Math.min(maxExecutionAttempts, 20));
    }

    /**
     * Returns the OA workflow for a request type. The legacy single workflow-id
     * remains the default for asset receive only; every other type must be
     * explicitly configured so a new form can never accidentally use 602.
     */
    public Workflow workflowFor(String requestType) {
        String type = text(requestType);
        Workflow configured = workflows.stream()
            .filter(value -> value != null && type.equals(text(value.getRequestType())))
            .findFirst()
            .orElse(null);
        if (configured != null) return configured.validated(type);
        if ("资产领用".equals(type) && workflowId > 0 && !text(detailTable).isEmpty()) {
            return new Workflow(type, workflowId, text(detailTable)).validated(type);
        }
        return null;
    }

    public void validateWorkflows() {
        Set<String> types = new HashSet<>();
        for (Workflow workflow : workflows) {
            if (workflow == null || text(workflow.getRequestType()).isEmpty()) {
                throw new IllegalStateException("OA approval workflow request type is required");
            }
            if (!types.add(text(workflow.getRequestType()))) {
                throw new IllegalStateException("Duplicate OA approval workflow request type: "
                    + workflow.getRequestType());
            }
            workflow.validated(workflow.getRequestType());
        }
    }

    public static class Workflow {
        private String requestType = "";
        private long workflowId;
        private String detailTable = "";

        public Workflow() {
        }

        public Workflow(String requestType, long workflowId, String detailTable) {
            this.requestType = text(requestType);
            this.workflowId = workflowId;
            this.detailTable = text(detailTable);
        }

        public String getRequestType() {
            return requestType;
        }

        public void setRequestType(String requestType) {
            this.requestType = requestType;
        }

        public long getWorkflowId() {
            return workflowId;
        }

        public void setWorkflowId(long workflowId) {
            this.workflowId = workflowId;
        }

        public String getDetailTable() {
            return detailTable;
        }

        public void setDetailTable(String detailTable) {
            this.detailTable = detailTable;
        }

        private Workflow validated(String requestType) {
            if (workflowId <= 0) {
                throw new IllegalStateException("OA approval workflowId is required for " + requestType);
            }
            if (text(detailTable).isEmpty()) {
                throw new IllegalStateException("OA approval detail table is required for " + requestType);
            }
            return new Workflow(requestType, workflowId, text(detailTable));
        }
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
