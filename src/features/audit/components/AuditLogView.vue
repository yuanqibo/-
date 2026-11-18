<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { Download, RefreshLeft, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { exportAuditLogs, fetchAuditLogs } from '../api/audit.api'
import type { AuditLogItem, AuditLogQuery, AuditLogStats } from '../types/audit'
import { useHistoryOverlay } from '../../../shared/useHistoryOverlay'

const loading = ref(false)
const exporting = ref(false)
const errorMessage = ref('')
const items = ref<AuditLogItem[]>([])
const total = ref(0)
const modules = ref<string[]>([])
const stats = ref<AuditLogStats>({ since: '', total: 0, operators: 0, failed: 0 })
const page = ref(1)
const pageSize = ref(20)
const dateRange = ref<[string, string] | null>(null)
const moduleFilter = ref('')
const operatorFilter = ref('')
const keywordFilter = ref('')
const resultFilter = ref<'all' | 'success' | 'failed'>('all')
const detailOpen = ref(false)
useHistoryOverlay({ key: 'audit-log-detail', isOpen: () => detailOpen.value, close: () => { detailOpen.value = false } })
const selected = ref<AuditLogItem | null>(null)
const AUTO_REFRESH_MS = 10_000
let refreshTimer: number | undefined
let loadToken = 0

const filters = (): Omit<AuditLogQuery, 'page' | 'pageSize'> => ({
  from: dateRange.value?.[0] ? `${dateRange.value[0]}T00:00:00+08:00` : undefined,
  to: dateRange.value?.[1] ? `${dateRange.value[1]}T23:59:59+08:00` : undefined,
  module: moduleFilter.value || undefined,
  operator: operatorFilter.value.trim() || undefined,
  keyword: keywordFilter.value.trim() || undefined,
  success: resultFilter.value === 'all' ? undefined : resultFilter.value === 'success'
})

const load = async (silent = false): Promise<void> => {
  if (silent && loading.value) return
  const token = ++loadToken
  if (!silent) {
    loading.value = true
    errorMessage.value = ''
  }
  try {
    const data = await fetchAuditLogs({
      page: page.value,
      pageSize: pageSize.value,
      ...filters()
    })
    if (token !== loadToken) return
    items.value = data.items || []
    total.value = data.total || 0
    modules.value = data.modules || []
    stats.value = data.stats || stats.value
  } catch (error) {
    if (token !== loadToken) return
    if (!silent) {
      errorMessage.value = error instanceof Error ? error.message : '操作日志加载失败'
    }
  } finally {
    if (token === loadToken && !silent) loading.value = false
  }
}

const stopAutoRefresh = (): void => {
  if (refreshTimer !== undefined) {
    window.clearInterval(refreshTimer)
    refreshTimer = undefined
  }
}

const startAutoRefresh = (): void => {
  stopAutoRefresh()
  if (document.visibilityState === 'visible') {
    refreshTimer = window.setInterval(() => void load(true), AUTO_REFRESH_MS)
  }
}

const handleVisibilityChange = (): void => {
  if (document.visibilityState === 'visible') {
    void load(true)
    startAutoRefresh()
  } else {
    stopAutoRefresh()
  }
}

const search = (): void => {
  page.value = 1
  void load()
}

const reset = (): void => {
  dateRange.value = null
  moduleFilter.value = ''
  operatorFilter.value = ''
  keywordFilter.value = ''
  resultFilter.value = 'all'
  page.value = 1
  void load()
}

const changePage = (value: number): void => {
  page.value = value
  void load()
}

const changePageSize = (value: number): void => {
  pageSize.value = value
  page.value = 1
  void load()
}

const exportLogs = async (): Promise<void> => {
  if (!total.value) {
    ElMessage.warning('当前筛选条件下没有可导出的日志')
    return
  }
  exporting.value = true
  try {
    const result = await exportAuditLogs(filters())
    const url = URL.createObjectURL(result.blob)
    const link = document.createElement('a')
    link.href = url
    link.download = result.filename
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 0)
    ElMessage.success('操作日志已导出')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '操作日志导出失败')
  } finally {
    exporting.value = false
  }
}

const openDetail = (item: AuditLogItem): void => {
  selected.value = item
  detailOpen.value = true
}

const formatTime = (value: string): string => {
  if (!value) return '-'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return value
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false
  }).format(date).replace(/\//g, '-')
}

const moduleTagType = (value: string): 'success' | 'warning' | 'info' | 'danger' | 'primary' => {
  const types: Record<string, 'success' | 'warning' | 'info' | 'danger' | 'primary'> = {
    资产: 'primary',
    审批: 'warning',
    盘点: 'success',
    处置: 'danger',
    系统设置: 'info'
  }
  return types[value] || 'info'
}

const targetLabel = (item: AuditLogItem): string => {
  if (!item.targetType && !item.targetId) return '-'
  return [item.targetType, item.targetId].filter(Boolean).join(' · ')
}

const operatorTooltip = (item: AuditLogItem): string => {
  const name = item.operatorName || '未识别用户'
  const detail = [item.operatorRole, item.operatorAccount].filter(Boolean).join(' · ')
  return detail ? `${name} · ${detail}` : name
}

onMounted(() => {
  void load()
  startAutoRefresh()
  document.addEventListener('visibilitychange', handleVisibilityChange)
})

onBeforeUnmount(() => {
  stopAutoRefresh()
  document.removeEventListener('visibilitychange', handleVisibilityChange)
})
</script>

<template>
  <section class="audit-log-view" aria-labelledby="audit-log-title">
    <header class="audit-log-header">
      <div>
        <h2 id="audit-log-title" class="audit-log-title">操作日志</h2>
        <p class="audit-log-subtitle">记录管理端资产、审批、盘点、处置、系统配置写操作以及登录/退出事件，成功与失败都会留痕；日志保留 30 天。</p>
      </div>
      <div class="audit-log-header-actions">
        <el-button class="audit-export-button" :icon="Download" :loading="exporting" :disabled="loading" @click="exportLogs">导出 CSV</el-button>
      </div>
    </header>

    <div class="audit-stats">
      <article class="audit-stat">
        <span>近 24 小时操作</span>
        <strong>{{ stats.total }}</strong>
      </article>
      <article class="audit-stat">
        <span>活跃操作人</span>
        <strong>{{ stats.operators }}</strong>
      </article>
      <article class="audit-stat">
        <span>失败操作</span>
        <strong :class="{ 'audit-stat-danger': stats.failed > 0 }">{{ stats.failed }}</strong>
      </article>
    </div>

    <el-form class="audit-toolbar" inline role="search" @submit.prevent="search">
      <el-form-item class="audit-filter audit-filter-date">
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          range-separator="至"
        />
      </el-form-item>
      <el-form-item class="audit-filter audit-filter-module">
        <el-select v-model="moduleFilter" clearable placeholder="全部模块">
          <el-option v-for="item in modules" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item class="audit-filter audit-filter-result">
        <el-select v-model="resultFilter">
          <el-option label="全部结果" value="all" />
          <el-option label="成功" value="success" />
          <el-option label="失败" value="failed" />
        </el-select>
      </el-form-item>
      <el-form-item class="audit-filter audit-filter-operator">
        <el-input v-model="operatorFilter" clearable placeholder="操作人" @keyup.enter="search" />
      </el-form-item>
      <el-form-item class="audit-filter audit-filter-keyword">
        <el-input v-model="keywordFilter" clearable placeholder="关键词、单号或路径" :prefix-icon="Search" @keyup.enter="search" />
      </el-form-item>
      <el-form-item class="audit-filter audit-filter-actions">
        <el-button type="primary" :icon="Search" :loading="loading" native-type="submit">查询</el-button>
        <el-button :icon="RefreshLeft" :disabled="loading" @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="errorMessage" :title="errorMessage" type="error" show-icon :closable="false" />

    <div class="audit-table-wrap">
      <el-table v-loading="loading" :data="items" height="100%" size="small" stripe class="audit-table" empty-text="当前筛选条件下没有操作日志">
        <el-table-column label="操作时间" width="152">
          <template #default="{ row }">{{ formatTime(row.occurredAt) }}</template>
        </el-table-column>
        <el-table-column label="操作人" width="148">
          <template #default="{ row }">
            <el-tooltip :content="operatorTooltip(row)" placement="top" :show-after="300">
              <span class="audit-operator">
                <strong>{{ row.operatorName || '未识别用户' }}</strong>
                <span v-if="row.operatorRole"> · {{ row.operatorRole }}</span>
              </span>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="模块" width="86">
          <template #default="{ row }">
            <el-tag size="small" :type="moduleTagType(row.module)">{{ row.module || '其他' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="action" label="操作" width="118" show-overflow-tooltip />
        <el-table-column label="操作对象 / 说明" min-width="280">
          <template #default="{ row }">
            <div class="audit-target-cell">
              <el-tooltip :content="targetLabel(row)" placement="top" :show-after="300" :disabled="targetLabel(row) === '-'">
                <span class="audit-target-label">{{ targetLabel(row) }}</span>
              </el-tooltip>
              <el-tooltip :content="row.summary" placement="top" :show-after="300" :disabled="!row.summary">
                <span class="audit-target-summary">{{ row.summary }}</span>
              </el-tooltip>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="结果" width="92">
          <template #default="{ row }">
            <el-tooltip :content="row.summary" placement="top" :show-after="300" :disabled="!row.summary">
              <el-tag size="small" :type="row.success ? 'success' : 'danger'">
                {{ row.success ? '成功' : `失败 ${row.statusCode}` }}
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="72">
          <template #default="{ row }">{{ row.durationMs }} ms</template>
        </el-table-column>
        <el-table-column prop="clientIp" label="来源 IP" width="118" />
        <el-table-column label="操作" width="62" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <footer v-if="!errorMessage && total > 0" class="audit-pagination">
      <el-config-provider :locale="zhCn">
        <el-pagination
          background
          small
          :pager-count="5"
          layout="total, slot, prev, pager, next"
          :current-page="page"
          :page-size="pageSize"
          :total="total"
          :disabled="loading"
          @current-change="changePage"
        >
          <el-select
            v-model="pageSize"
            class="audit-page-size asset-page-size-select"
            aria-label="每页条数"
            placement="top-start"
            :fallback-placements="['top-start']"
            popper-class="portal-upward-select-popper"
            @change="changePageSize"
          >
            <el-option label="10 条/页" :value="10" />
            <el-option label="20 条/页" :value="20" />
            <el-option label="50 条/页" :value="50" />
            <el-option label="100 条/页" :value="100" />
          </el-select>
        </el-pagination>
      </el-config-provider>
    </footer>

    <el-drawer v-model="detailOpen" title="操作日志详情" size="520px">
      <template v-if="selected">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="操作时间">{{ formatTime(selected.occurredAt) }}</el-descriptions-item>
          <el-descriptions-item label="操作人">
            {{ selected.operatorName || '未识别用户' }}
            <span v-if="selected.operatorAccount">（{{ selected.operatorAccount }}）</span>
          </el-descriptions-item>
          <el-descriptions-item label="角色">{{ selected.operatorRole || '-' }}</el-descriptions-item>
          <el-descriptions-item label="模块">{{ selected.module }}</el-descriptions-item>
          <el-descriptions-item label="操作">{{ selected.action }}</el-descriptions-item>
          <el-descriptions-item label="操作摘要">{{ selected.summary || '-' }}</el-descriptions-item>
          <el-descriptions-item label="对象">{{ targetLabel(selected) }}</el-descriptions-item>
          <el-descriptions-item label="结果">
            {{ selected.success ? '成功' : '失败' }}（HTTP {{ selected.statusCode }}）
          </el-descriptions-item>
          <el-descriptions-item label="耗时">{{ selected.durationMs }} ms</el-descriptions-item>
          <el-descriptions-item label="请求">{{ selected.httpMethod }} {{ selected.requestPath }}</el-descriptions-item>
          <el-descriptions-item label="来源 IP">{{ selected.clientIp || '-' }}</el-descriptions-item>
          <el-descriptions-item label="User-Agent">{{ selected.userAgent || '-' }}</el-descriptions-item>
        </el-descriptions>
        <section v-if="selected.detail && Object.keys(selected.detail).length" class="audit-detail-params">
          <h4>请求参数</h4>
          <pre>{{ JSON.stringify(selected.detail, null, 2) }}</pre>
        </section>
      </template>
    </el-drawer>
  </section>
</template>

<style scoped>
.audit-log-view {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
}

.audit-log-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.audit-log-header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}

.audit-export-button {
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
}

.audit-export-button :deep(.el-icon) {
  font-size: 13px;
}

.audit-log-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.audit-log-subtitle {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.audit-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.audit-stat {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
}

.audit-stat span {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.audit-stat strong {
  font-size: 20px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.audit-stat-danger {
  color: var(--el-color-danger) !important;
}

.audit-toolbar {
  display: flex;
  flex-wrap: nowrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin: 0;
}

.audit-toolbar :deep(.el-form-item) {
  margin: 0;
  min-width: 0;
}

.audit-toolbar :deep(.el-form-item__content) {
  min-width: 0;
  flex-wrap: nowrap;
}

.audit-toolbar :deep(.el-input__wrapper),
.audit-toolbar :deep(.el-select__wrapper),
.audit-toolbar :deep(.el-range-editor.el-input__wrapper) {
  min-height: 30px;
  padding: 1px 10px;
}

.audit-toolbar :deep(.el-input__inner),
.audit-toolbar :deep(.el-range-input),
.audit-toolbar :deep(.el-select__selected-item) {
  font-size: 13px;
}

.audit-filter-date {
  flex: 1 1 220px;
  max-width: 280px;
}

.audit-filter-module,
.audit-filter-result {
  flex: 1 1 100px;
  max-width: 140px;
}

.audit-filter-operator {
  flex: 1 1 120px;
  max-width: 170px;
}

.audit-filter-keyword {
  flex: 0 0 240px;
  width: 240px;
}

.audit-filter-actions {
  flex: 0 0 auto;
}

.audit-filter :deep(.el-date-editor),
.audit-filter :deep(.el-select),
.audit-filter :deep(.el-input) {
  width: 100%;
}

.audit-filter-actions :deep(.el-form-item__content) {
  gap: 8px;
}

.audit-filter-actions :deep(.el-button) {
  height: 30px;
  padding: 0 12px;
  font-size: 13px;
}

.audit-filter-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.audit-filter-actions :deep(.el-button--primary) {
  --el-button-bg-color: #1296db;
  --el-button-border-color: #1296db;
  --el-button-text-color: #ffffff;
  --el-button-hover-bg-color: #087ec0;
  --el-button-hover-border-color: #087ec0;
  --el-button-active-bg-color: #087ec0;
  --el-button-active-border-color: #087ec0;
}

.audit-table-wrap {
  flex: 1;
  min-height: 0;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  overflow: hidden;
}

.audit-table {
  font-size: 12px;
}

.audit-table :deep(th.el-table__cell) {
  height: 38px;
  padding: 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.audit-table :deep(td.el-table__cell) {
  height: 40px;
  padding: 0;
  font-size: 12px;
}

.audit-table :deep(.cell) {
  padding: 0 10px;
  line-height: 18px;
}

.audit-operator {
  display: block;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
  font-size: 12px;
}

.audit-operator strong {
  font-weight: 600;
}

.audit-operator span {
  color: var(--el-text-color-secondary);
}

.audit-cell-ellipsis {
  display: block;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.audit-target-cell {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
  padding: 3px 0;
}

.audit-target-label,
.audit-target-summary {
  display: block;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.audit-target-label {
  font-weight: 600;
}

.audit-target-summary {
  color: var(--el-text-color-secondary);
  font-size: 11px;
  line-height: 15px;
}

.audit-pagination {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  min-height: 38px;
}

.audit-pagination :deep(.el-pagination) {
  --el-pagination-font-size: 13px;
  --el-pagination-button-width: 28px;
  --el-pagination-button-height: 28px;
  gap: 2px;
}

.audit-pagination :deep(.el-pagination .btn-prev),
.audit-pagination :deep(.el-pagination .btn-next),
.audit-pagination :deep(.el-pagination .el-pager li) {
  min-width: 28px;
  height: 28px;
  margin: 0 1px;
  font-size: 13px;
}

.audit-pagination :deep(.el-pagination__total) {
  margin-right: 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.audit-page-size {
  width: 104px;
  margin: 0 6px;
}

.audit-page-size :deep(.el-select__wrapper) {
  min-height: 28px;
  padding: 0 8px;
}

.audit-page-size :deep(.el-select__selected-item),
.audit-page-size :deep(.el-select__placeholder) {
  font-size: 13px;
}

.audit-detail-params {
  margin-top: 16px;
}

.audit-detail-params h4 {
  margin: 0 0 8px;
  font-size: 14px;
}

.audit-detail-params pre {
  margin: 0;
  padding: 12px;
  border-radius: 6px;
  background: var(--el-fill-color-light);
  font-size: 12px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-all;
}

@media (max-width: 1080px) {
  .audit-toolbar {
    flex-wrap: wrap;
  }

  .audit-filter-keyword {
    flex: 1 1 200px;
  }
}

@media (max-width: 760px) {
  .audit-stats {
    grid-template-columns: 1fr;
  }

  .audit-log-header {
    flex-direction: column;
  }

  .audit-log-header-actions {
    width: 100%;
  }

  .audit-toolbar {
    flex-wrap: wrap;
    align-items: stretch;
  }

  .audit-toolbar :deep(.el-form-item),
  .audit-filter-date,
  .audit-filter-module,
  .audit-filter-result,
  .audit-filter-operator,
  .audit-filter-keyword {
    flex: 1 1 100%;
    width: 100%;
  }

  .audit-filter-actions :deep(.el-form-item__content) {
    justify-content: flex-end;
  }
}
</style>
