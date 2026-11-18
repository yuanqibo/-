<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Download, Refresh, RefreshLeft, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { exportAuditLogs, fetchAuditLogs } from '../api/audit.api'
import type { AuditLogItem, AuditLogQuery, AuditLogStats } from '../types/audit'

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
const selected = ref<AuditLogItem | null>(null)

const filters = (): Omit<AuditLogQuery, 'page' | 'pageSize'> => ({
  from: dateRange.value?.[0] ? `${dateRange.value[0]}T00:00:00+08:00` : undefined,
  to: dateRange.value?.[1] ? `${dateRange.value[1]}T23:59:59+08:00` : undefined,
  module: moduleFilter.value || undefined,
  operator: operatorFilter.value.trim() || undefined,
  keyword: keywordFilter.value.trim() || undefined,
  success: resultFilter.value === 'all' ? undefined : resultFilter.value === 'success'
})

const load = async (): Promise<void> => {
  loading.value = true
  errorMessage.value = ''
  try {
    const data = await fetchAuditLogs({
      page: page.value,
      pageSize: pageSize.value,
      ...filters()
    })
    items.value = data.items || []
    total.value = data.total || 0
    modules.value = data.modules || []
    stats.value = data.stats || stats.value
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '操作日志加载失败'
  } finally {
    loading.value = false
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

onMounted(() => void load())
</script>

<template>
  <section class="audit-log-view" aria-labelledby="audit-log-title">
    <header class="audit-log-header">
      <div>
        <h2 id="audit-log-title" class="audit-log-title">操作日志</h2>
        <p class="audit-log-subtitle">记录管理端资产、审批、盘点、处置、系统配置写操作以及登录/退出事件，成功与失败都会留痕；日志保留 30 天。</p>
      </div>
      <div class="audit-log-header-actions">
        <el-button :icon="Download" :loading="exporting" :disabled="loading" @click="exportLogs">导出 CSV</el-button>
        <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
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
      <el-form-item>
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          range-separator="至"
          style="width: 260px"
        />
      </el-form-item>
      <el-form-item>
        <el-select v-model="moduleFilter" clearable placeholder="全部模块" style="width: 140px">
          <el-option v-for="item in modules" :key="item" :label="item" :value="item" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-select v-model="resultFilter" style="width: 120px">
          <el-option label="全部结果" value="all" />
          <el-option label="成功" value="success" />
          <el-option label="失败" value="failed" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-input v-model="operatorFilter" clearable placeholder="操作人" style="width: 160px" @keyup.enter="search" />
      </el-form-item>
      <el-form-item>
        <el-input v-model="keywordFilter" clearable placeholder="关键词、单号或路径" style="width: 200px" :prefix-icon="Search" @keyup.enter="search" />
      </el-form-item>
      <el-form-item>
        <el-button type="primary" :icon="Search" :loading="loading" native-type="submit">查询</el-button>
        <el-button :icon="RefreshLeft" :disabled="loading" @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="errorMessage" :title="errorMessage" type="error" show-icon :closable="false" />

    <div class="audit-table-wrap">
      <el-table v-loading="loading" :data="items" height="100%" stripe empty-text="当前筛选条件下没有操作日志">
        <el-table-column label="操作时间" width="170">
          <template #default="{ row }">{{ formatTime(row.occurredAt) }}</template>
        </el-table-column>
        <el-table-column label="操作人" min-width="170">
          <template #default="{ row }">
            <div class="audit-operator">
              <strong>{{ row.operatorName || '未识别用户' }}</strong>
              <span>{{ [row.operatorRole, row.operatorAccount].filter(Boolean).join(' · ') || '-' }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="模块" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="moduleTagType(row.module)">{{ row.module || '其他' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="action" label="操作" min-width="150" />
        <el-table-column label="对象" min-width="170">
          <template #default="{ row }">{{ targetLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="结果" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.success ? 'success' : 'danger'">
              {{ row.success ? '成功' : `失败 ${row.statusCode}` }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="耗时" width="90">
          <template #default="{ row }">{{ row.durationMs }} ms</template>
        </el-table-column>
        <el-table-column prop="clientIp" label="来源 IP" width="140" />
        <el-table-column label="操作" width="80" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">详情</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <footer v-if="!errorMessage && total > 0" class="audit-pagination">
      <el-pagination
        background
        small
        layout="total, sizes, prev, pager, next"
        :current-page="page"
        :page-size="pageSize"
        :page-sizes="[10, 20, 50, 100]"
        :total="total"
        :disabled="loading"
        @current-change="changePage"
        @size-change="changePageSize"
      />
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
  gap: 16px;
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
  gap: 8px;
  flex-shrink: 0;
}

.audit-log-title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.audit-log-subtitle {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.audit-stats {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.audit-stat {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 18px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  background: var(--el-fill-color-lighter);
}

.audit-stat span {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.audit-stat strong {
  font-size: 24px;
  font-weight: 600;
  color: var(--el-text-color-primary);
}

.audit-stat-danger {
  color: var(--el-color-danger) !important;
}

.audit-toolbar {
  margin: 0;
}

.audit-table-wrap {
  flex: 1;
  min-height: 420px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  overflow: hidden;
}

.audit-operator {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.audit-operator span {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.audit-pagination {
  display: flex;
  justify-content: flex-end;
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
}
</style>
