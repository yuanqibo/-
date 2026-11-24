<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, FullScreen, MoreFilled, Search, Setting } from '@element-plus/icons-vue'
import { usePortalSession } from '../../../core/auth/portal-session'
import { useTerminalMode } from '../../../core/auth/terminal-mode'
import { useAssets } from '../composables/useAssets'
import { extractScannedAssetCode, matchesAssetScan } from '../composables/assetScan'
import { FeishuScanConfigurationError, FeishuScanUnavailableError, isFeishuScanCancelled, scanWithFeishu } from '../composables/feishuScan'
import { fetchStocktakeManagers } from '../api/assets.api'
import { getStocktakeOrganizationConsole } from '../../organization/api/organization-directory.api'
import { useHistoryOverlays } from '../../../shared/useHistoryOverlay'
import type { OrganizationNode } from '../../organization/types/organization-directory'
import { ASSET_PURCHASE_METHOD_OPTIONS } from '../types/assets'
import type { AssetOperationRecord, BusinessRecord, CatalogNode, DirectoryPerson, StocktakeCategoryScope, StocktakeItem, StocktakeLocationScope, StocktakeOrganizationScope, StocktakeScope } from '../types/assets'

const props = defineProps<{ mobile?: boolean }>()

const {
  state, assets, operations, business, store, load, createStocktake, withdrawStocktake, countStocktakeAsset,
  addStocktakeGain, resolveStocktakeException, reviewStocktakeAsset, reviewStocktakeAssets,
  submitEmployeeStocktake, completeStocktake, settleStocktake, updateStocktakeDetail, deleteStocktake
} = useAssets()
const { user } = usePortalSession()
const { isEmployeeTerminal } = useTerminalMode()
const detailId = ref('')
const createOpen = ref(false)
const editingId = ref('')
const isEditing = computed(() => Boolean(editingId.value))
const createStep = ref<1 | 2>(1)
const countOpen = ref(false)
const submitting = ref(false)
const advancedOpen = ref(false)
const detailAdvancedOpen = ref(false)
const advancedTab = ref<'search' | 'columns'>('search')
const detailAdvancedTab = ref<'search' | 'columns'>('search')
const resultFilter = ref('ALL')
const reviewFilter = ref('ALL')
const detailKeyword = ref('')
const detailTab = ref<'items' | 'employees' | 'exceptions' | 'settlement'>('items')
const employeeFilter = ref('')
const countTarget = ref<StocktakeItem | null>(null)
const gainMode = ref(false)
const scanCode = ref('')
const scanBusy = ref(false)
const expandedDetailIds = ref<string[]>([])
const selectedReviewIds = ref<string[]>([])
const selectedTaskIds = ref<string[]>([])
const employeeTaskTab = ref<'PENDING' | 'SUBMITTED'>('PENDING')
const expandedEmployeeTaskIds = ref<Set<string>>(new Set())
const employeeOwnership = ref<'MINE' | 'NOT_MINE'>('MINE')
const assetDetailOpen = ref(false)
const assetDetailTarget = ref<StocktakeItem | null>(null)
const assetDetailPhoto = ref('')
const assetDetailLogPage = ref(1)
const assetDetailLogPageSize = 20
const assetDetailForm = reactive<Record<string, string>>({})
const assetDetailEditableFields = [
  'name', 'category', 'brand', 'model', 'custodian', 'ownerCompany',
  'condition', 'location', 'purchaseMethod', 'purchaseDate', 'price', 'sn'
] as const

type StocktakeColumnKey = 'order' | 'status' | 'name' | 'type' | 'manager' | 'reviewer' | 'plannedAt' | 'creator' | 'createdAt' | 'actions'
type StocktakeColumn = { key: StocktakeColumnKey; label: string; width: number; required?: boolean; defaultVisible?: boolean }
type StocktakeAdvancedSearch = { order: string; progress: string; name: string; type: string; createdRange: [string, string] | null }
type StocktakeDetailColumnKey = 'reviewStatus' | 'assetCode' | 'result' | 'method' | 'counter' | 'countedAt' | 'reviewer' | 'reviewedAt' | 'employeeConfirmation' | 'suspectNote' | 'note' | 'changes' | 'company' | 'department' | 'owner' | 'assetStatus' | 'receiveBorrowAt' | 'sn' | 'category' | 'name' | 'brand' | 'model' | 'location' | 'custodian' | 'price' | 'purchaseMethod' | 'ownerCompany' | 'purchaseDate' | 'condition' | 'extendedInfo' | 'actions'
type StocktakeDetailColumn = { key: StocktakeDetailColumnKey; label: string; width: number; required?: boolean; defaultVisible?: boolean }
type StocktakeDetailAdvancedSearch = {
  assetCode: string; result: string; changed: string; method: string; counter: string; countedStart: string; countedEnd: string
  reviewer: string; reviewedStart: string; reviewedEnd: string; employeeConfirmation: string; company: string; department: string
  owner: string; assetStatus: string; receiveBorrowStart: string; receiveBorrowEnd: string; sn: string; category: string
  name: string; brand: string; model: string; location: string; custodian: string; purchaseMethod: string; ownerCompany: string
  purchaseStart: string; purchaseEnd: string; condition: string; publicReceive: string
}

const stocktakeDateTimeFormatter = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hourCycle: 'h23'
})

const stocktakeColumns: StocktakeColumn[] = [
  { key: 'order', label: '盘点单号', width: 190 },
  { key: 'status', label: '盘点状态', width: 110, required: true, defaultVisible: true },
  { key: 'name', label: '盘点单名称', width: 180, required: true, defaultVisible: true },
  { key: 'type', label: '盘点类型', width: 116, required: true, defaultVisible: true },
  { key: 'manager', label: '盘点人', width: 108, required: true, defaultVisible: true },
  { key: 'reviewer', label: '审核人', width: 108, required: true, defaultVisible: true },
  { key: 'plannedAt', label: '计划盘点时间', width: 184, required: true, defaultVisible: true },
  { key: 'creator', label: '创建人', width: 108, required: true, defaultVisible: true },
  { key: 'createdAt', label: '创建时间', width: 174, required: true, defaultVisible: true },
  { key: 'actions', label: '操作', width: 92, required: true, defaultVisible: true }
]
const stocktakeDetailColumns: StocktakeDetailColumn[] = [
  { key: 'reviewStatus', label: '审核状态', width: 94, required: true, defaultVisible: true },
  { key: 'assetCode', label: '资产编码', width: 128, defaultVisible: true },
  { key: 'result', label: '盘点状态', width: 94, required: true, defaultVisible: true },
  { key: 'method', label: '盘点方式', width: 106, defaultVisible: true },
  { key: 'counter', label: '盘点人', width: 96, defaultVisible: true },
  { key: 'countedAt', label: '盘点时间', width: 144, defaultVisible: true },
  { key: 'reviewer', label: '审核人', width: 96, defaultVisible: true },
  { key: 'reviewedAt', label: '审核时间', width: 144, defaultVisible: true },
  { key: 'employeeConfirmation', label: '员工确认标签', width: 122, defaultVisible: true },
  { key: 'suspectNote', label: '存疑备注', width: 160, defaultVisible: true },
  { key: 'note', label: '盘点备注', width: 160, defaultVisible: true },
  { key: 'changes', label: '盘点变更情况', width: 122, required: true, defaultVisible: true },
  { key: 'company', label: '使用公司', width: 132, defaultVisible: true },
  { key: 'department', label: '部门', width: 120, defaultVisible: true },
  { key: 'owner', label: '使用人', width: 96 },
  { key: 'assetStatus', label: '资产状态', width: 96, defaultVisible: true },
  { key: 'receiveBorrowAt', label: '领用/借用日期', width: 134, defaultVisible: true },
  { key: 'sn', label: '设备序列号', width: 142, defaultVisible: true },
  { key: 'category', label: '资产分类', width: 112, defaultVisible: true },
  { key: 'name', label: '资产名称', width: 142, defaultVisible: true },
  { key: 'brand', label: '品牌', width: 96, defaultVisible: true },
  { key: 'model', label: '型号', width: 124, defaultVisible: true },
  { key: 'location', label: '所在位置', width: 132, defaultVisible: true },
  { key: 'custodian', label: '管理员', width: 96, defaultVisible: true },
  { key: 'price', label: '金额', width: 96, defaultVisible: true },
  { key: 'purchaseMethod', label: '购置方式', width: 106, defaultVisible: true },
  { key: 'ownerCompany', label: '所属/承租公司', width: 142, defaultVisible: true },
  { key: 'purchaseDate', label: '购置/起租日期', width: 132, defaultVisible: true },
  { key: 'condition', label: '资产状况', width: 112 },
  { key: 'extendedInfo', label: '扩展信息', width: 142, defaultVisible: true },
  { key: 'actions', label: '操作', width: 96, required: true, defaultVisible: true }
]
const stocktakeColumnKeys = stocktakeColumns.map((item) => item.key)
const stocktakeRequiredColumnKeys = stocktakeColumns.filter((item) => item.required).map((item) => item.key)
const stocktakeDefaultColumnKeys = stocktakeColumns.filter((item) => item.defaultVisible || item.required).map((item) => item.key)
const parseStocktakeColumns = (): StocktakeColumnKey[] => {
  try {
    const value = JSON.parse(localStorage.getItem('assetStocktakeColumnSettingsV1') || 'null') as unknown
    const selected = Array.isArray(value)
      ? value.filter((item): item is StocktakeColumnKey => stocktakeColumnKeys.includes(item as StocktakeColumnKey))
      : stocktakeDefaultColumnKeys
    const normalized = new Set([...selected, ...stocktakeRequiredColumnKeys])
    return stocktakeColumnKeys.filter((item) => normalized.has(item))
  } catch { return [...stocktakeDefaultColumnKeys] }
}
const visibleStocktakeColumns = ref<StocktakeColumnKey[]>(parseStocktakeColumns())
const displayedStocktakeColumns = computed(() => stocktakeColumns.filter((item) => visibleStocktakeColumns.value.includes(item.key)))
const stocktakeTableMinWidth = computed(() => 38 + displayedStocktakeColumns.value.reduce((total, item) => total + item.width, 0))
const stocktakeColumnsAllSelected = computed(() => visibleStocktakeColumns.value.length === stocktakeColumnKeys.length)
const persistStocktakeColumns = (): void => localStorage.setItem('assetStocktakeColumnSettingsV1', JSON.stringify(visibleStocktakeColumns.value))
const setStocktakeColumn = (key: StocktakeColumnKey, checked: boolean): void => {
  if (stocktakeRequiredColumnKeys.includes(key)) return
  const visible = new Set(visibleStocktakeColumns.value)
  if (checked) visible.add(key)
  else visible.delete(key)
  visibleStocktakeColumns.value = stocktakeColumnKeys.filter((item) => visible.has(item) || stocktakeRequiredColumnKeys.includes(item))
  persistStocktakeColumns()
}
const setAllStocktakeColumns = (checked: boolean): void => {
  visibleStocktakeColumns.value = checked ? [...stocktakeColumnKeys] : [...stocktakeRequiredColumnKeys]
  persistStocktakeColumns()
}
const resetStocktakeColumns = (): void => {
  visibleStocktakeColumns.value = [...stocktakeDefaultColumnKeys]
  persistStocktakeColumns()
}
const stocktakeDetailColumnKeys = stocktakeDetailColumns.map((item) => item.key)
const stocktakeDetailRequiredColumnKeys = stocktakeDetailColumns.filter((item) => item.required).map((item) => item.key)
const stocktakeDetailDefaultColumnKeys = stocktakeDetailColumns.filter((item) => item.defaultVisible || item.required).map((item) => item.key)
const parseStocktakeDetailColumns = (): StocktakeDetailColumnKey[] => {
  try {
    const value = JSON.parse(localStorage.getItem('assetStocktakeDetailColumnSettingsV1') || 'null') as unknown
    const selected = Array.isArray(value)
      ? value.filter((item): item is StocktakeDetailColumnKey => stocktakeDetailColumnKeys.includes(item as StocktakeDetailColumnKey))
      : stocktakeDetailDefaultColumnKeys
    const normalized = new Set([...selected, ...stocktakeDetailRequiredColumnKeys])
    return stocktakeDetailColumnKeys.filter((item) => normalized.has(item))
  } catch { return [...stocktakeDetailDefaultColumnKeys] }
}
const visibleStocktakeDetailColumns = ref<StocktakeDetailColumnKey[]>(parseStocktakeDetailColumns())
const displayedStocktakeDetailColumns = computed(() => stocktakeDetailColumns.filter((item) => item.key !== 'actions' && visibleStocktakeDetailColumns.value.includes(item.key)))
const stocktakeDetailTableMinWidth = computed(() => 134 + displayedStocktakeDetailColumns.value.reduce((total, item) => total + item.width, 0))
const stocktakeDetailColumnsAllSelected = computed(() => visibleStocktakeDetailColumns.value.length === stocktakeDetailColumnKeys.length)
const persistStocktakeDetailColumns = (): void => localStorage.setItem('assetStocktakeDetailColumnSettingsV1', JSON.stringify(visibleStocktakeDetailColumns.value))
const setStocktakeDetailColumn = (key: StocktakeDetailColumnKey, checked: boolean): void => {
  if (stocktakeDetailRequiredColumnKeys.includes(key)) return
  const visible = new Set(visibleStocktakeDetailColumns.value)
  if (checked) visible.add(key)
  else visible.delete(key)
  visibleStocktakeDetailColumns.value = stocktakeDetailColumnKeys.filter((item) => visible.has(item) || stocktakeDetailRequiredColumnKeys.includes(item))
  persistStocktakeDetailColumns()
}
const setAllStocktakeDetailColumns = (checked: boolean): void => {
  visibleStocktakeDetailColumns.value = checked ? [...stocktakeDetailColumnKeys] : [...stocktakeDetailRequiredColumnKeys]
  persistStocktakeDetailColumns()
}
const resetStocktakeDetailColumns = (): void => {
  visibleStocktakeDetailColumns.value = [...stocktakeDetailDefaultColumnKeys]
  persistStocktakeDetailColumns()
}
const defaultStocktakeAdvancedSearch = (): StocktakeAdvancedSearch => ({ order: '', progress: '', name: '', type: '', createdRange: null })
const stocktakeAdvanced = reactive<StocktakeAdvancedSearch>(defaultStocktakeAdvancedSearch())
const stocktakeAdvancedDraft = reactive<StocktakeAdvancedSearch>(defaultStocktakeAdvancedSearch())
const defaultStocktakeDetailAdvancedSearch = (): StocktakeDetailAdvancedSearch => ({
  assetCode: '', result: '', changed: '', method: '', counter: '', countedStart: '', countedEnd: '', reviewer: '', reviewedStart: '', reviewedEnd: '', employeeConfirmation: '',
  company: '', department: '', owner: '', assetStatus: '', receiveBorrowStart: '', receiveBorrowEnd: '', sn: '', category: '', name: '', brand: '', model: '', location: '',
  custodian: '', purchaseMethod: '', ownerCompany: '', purchaseStart: '', purchaseEnd: '', condition: '', publicReceive: ''
})
const detailAdvanced = reactive<StocktakeDetailAdvancedSearch>(defaultStocktakeDetailAdvancedSearch())
const detailAdvancedDraft = reactive<StocktakeDetailAdvancedSearch>(defaultStocktakeDetailAdvancedSearch())

const permissions = computed(() => new Set(user.value?.permissionCodes || []))
const can = (code: string): boolean => permissions.value.has(code)
const rows = computed(() => business.value.stocktakes || [])
const isEmployeeWorkspace = computed(() => !props.mobile && (isEmployeeTerminal.value || !can('asset:stocktake:update')))
const stocktakeProgresses = computed(() => ['盘点中', '已完成', '已撤回'])
const filteredRows = computed(() => rows.value.filter((item) => {
  const filter = stocktakeAdvanced
  const createdAt = formatStocktakeDate(stocktakeCreatedAt(item))
  return stocktakeTextMatches(item.id, filter.order)
    && (!filter.progress || labelProgress(stocktakeProgress(item)) === filter.progress)
    && stocktakeTextMatches(item.name, filter.name)
    && stocktakeTextMatches(`${item.type || ''} ${stocktakeType(item)}`, filter.type)
    && (!filter.createdRange?.[0] || createdAt >= filter.createdRange[0])
    && (!filter.createdRange?.[1] || createdAt <= filter.createdRange[1])
}))
const mobileTaskQuery = ref('')
const mobileTaskTab = ref<'OPEN' | 'DONE'>('OPEN')
const stocktakeTaskGroup = (item: BusinessRecord): 'OPEN' | 'DONE' => ['已完成', '已撤回'].includes(labelProgress(stocktakeProgress(item))) ? 'DONE' : 'OPEN'
const mobileTaskRows = computed(() => {
  const query = mobileTaskQuery.value.trim()
  return filteredRows.value.filter((item) => {
    if (stocktakeTaskGroup(item) !== mobileTaskTab.value) return false
    if (!query) return true
    return [item.id, item.name, stocktakeType(item), item.manager, item.owner, item.reviewer]
      .some((value) => stocktakeTextMatches(value, query))
  })
})
const visibleTaskRows = computed(() => props.mobile ? mobileTaskRows.value : filteredRows.value)
const mobileOpenTaskCount = computed(() => filteredRows.value.filter((item) => stocktakeTaskGroup(item) === 'OPEN').length)
const mobileDoneTaskCount = computed(() => filteredRows.value.filter((item) => stocktakeTaskGroup(item) === 'DONE').length)
const allVisibleTasksSelected = computed(() => visibleTaskRows.value.length > 0
  && visibleTaskRows.value.every((item) => selectedTaskIds.value.includes(item.id)))
const detail = computed<BusinessRecord | null>(() => rows.value.find(item => item.id === detailId.value) || null)
useHistoryOverlays([
  { key: 'stocktake-detail', enabled: () => !isEmployeeWorkspace.value, isOpen: () => Boolean(detail.value), close: () => { detailId.value = '' } },
  { key: 'stocktake-asset-detail', isOpen: () => assetDetailOpen.value, close: () => { assetDetailOpen.value = false } },
  { key: 'stocktake-advanced', isOpen: () => advancedOpen.value, close: () => { advancedOpen.value = false } },
  { key: 'stocktake-detail-advanced', isOpen: () => detailAdvancedOpen.value, close: () => { detailAdvancedOpen.value = false } },
  { key: 'stocktake-create', isOpen: () => createOpen.value, close: () => { createOpen.value = false } },
  { key: 'stocktake-count', isOpen: () => countOpen.value, close: () => { countOpen.value = false } }
])
function employeeSubjectMatches(value: unknown): boolean {
  const subject = String(value || '').trim()
  return Boolean(subject) && [user.value?.directorySubject, user.value?.externalSubject].some((candidate) => String(candidate || '').trim() === subject)
}
function employeeNameMatches(value: unknown): boolean {
  const name = String(value || '').trim()
  return Boolean(name) && name !== '未分配' && name === String(user.value?.name || '').trim()
}
function employeeTaskItems(task: BusinessRecord): StocktakeItem[] {
  const items = task.items || []
  if (!isEmployeeTerminal.value || !can('asset:stocktake:update')) return items
  const settings = recordValue(task.settings)
  const allowUnassigned = Boolean(settings.allowUnassignedEmployee)
  return items.filter((item) => employeeSubjectMatches(item.ownerSubject)
    || !String(item.ownerSubject || '').trim() && employeeNameMatches(item.owner)
    || Boolean(item.createdAsGain) && (employeeSubjectMatches(item.createdBySubject) || employeeSubjectMatches(item.createdByDirectorySubject))
    || !String(item.ownerSubject || '').trim() && allowUnassigned)
}
function employeeTaskSubmitted(task: BusinessRecord): boolean {
  if (Object.keys(recordValue(task.employeeSubmission)).length > 0) return true
  if (Object.entries(recordValue(task.employeeSubmissions)).some(([subject, value]) => employeeSubjectMatches(subject) && Object.keys(recordValue(value)).length > 0)) return true
  return ['已完成', '已归档'].includes(stocktakeProgress(task))
}
function employeeTaskSubmittedAt(task: BusinessRecord): string {
  const submission = recordValue(task.employeeSubmission)
  return String(submission.submittedAt || task.settledAt || task.completedAt || task.updatedAt || '')
}
function employeeTaskIsOpen(task: BusinessRecord): boolean {
  return !employeeTaskSubmitted(task) && isEditable(stocktakeProgress(task))
}
const employeeTasks = computed(() => rows.value.filter((task) => employeeTaskItems(task).length > 0))
const employeeOpenTasks = computed(() => employeeTasks.value.filter(employeeTaskIsOpen))
const employeeSubmittedTasks = computed(() => employeeTasks.value.filter(employeeTaskSubmitted))
const employeeVisibleTasks = computed(() => employeeTaskTab.value === 'PENDING' ? employeeOpenTasks.value : employeeSubmittedTasks.value)
function employeeTaskPendingItems(task: BusinessRecord): StocktakeItem[] {
  return employeeTaskItems(task).filter((item) => String(item.result || 'PENDING') === 'PENDING')
}
function employeeTaskCanSubmit(task: BusinessRecord): boolean {
  return task.type === 'EMPLOYEE'
    && employeeTaskIsOpen(task)
    && employeeTaskItems(task).length > 0
    && !employeeTaskPendingItems(task).length
}
function employeeAssetValue(item: StocktakeItem, field: string): string {
  const value = stocktakeDetailAssetField(item, field)
  return value === undefined || value === null || value === '' ? '-' : String(value)
}
function employeeAssetImage(task: BusinessRecord, item: StocktakeItem): string {
  if (Boolean(recordValue(task.settings).hideHistoricalImages)) return ''
  const value = stocktakeDetailAssetField(item, 'image')
  return typeof value === 'string' ? value : ''
}
function employeeAssetBrandModel(item: StocktakeItem): string {
  return [employeeAssetValue(item, 'brand'), employeeAssetValue(item, 'model')].filter((value) => value !== '-').join(' / ') || '-'
}
function employeeTaskAssetSummary(task: BusinessRecord): string {
  const counts = new Map<string, number>()
  employeeTaskItems(task).forEach((item) => {
    const label = employeeAssetValue(item, 'category') !== '-' ? employeeAssetValue(item, 'category') : employeeAssetValue(item, 'name')
    if (label !== '-') counts.set(label, (counts.get(label) || 0) + 1)
  })
  const summary = [...counts.entries()].map(([label, count]) => `${label}*${count}`).join('；')
  return summary ? `领用资产：${summary}` : '暂无待盘资产'
}
function isEmployeeTaskExpanded(taskId: string): boolean {
  return expandedEmployeeTaskIds.value.has(taskId)
}
function toggleEmployeeTask(taskId: string): void {
  const next = new Set(expandedEmployeeTaskIds.value)
  if (next.has(taskId)) next.delete(taskId)
  else next.add(taskId)
  expandedEmployeeTaskIds.value = next
}
function employeeAssetResultLabel(item: StocktakeItem): string {
  return item.result === 'PENDING' ? '待确认' : labelResult(item.result)
}
function employeeCountAssetValue(field: string): string {
  return countTarget.value ? employeeAssetValue(countTarget.value, field) : '-'
}
const detailResultFilters = [
  { value: 'ALL', label: '全部' },
  { value: 'PENDING', label: '未盘' },
  { value: 'COUNTED', label: '已盘' },
  { value: 'GAIN', label: '盘盈' },
  { value: 'LOSS', label: '盘亏' },
  { value: 'SUSPECT', label: '存疑' }
] as const
const detailReviewFilters = [
  { value: 'ALL', label: '全部' },
  { value: 'PENDING', label: '未审核' },
  { value: 'APPROVED', label: '已审核' },
  { value: 'REJECTED', label: '已驳回' }
] as const
function detailResultMatches(item: StocktakeItem, filter: string): boolean {
  const result = String(item.result || 'PENDING')
  if (filter === 'ALL') return true
  if (filter === 'COUNTED') return result !== 'PENDING'
  return result === filter
}
function detailReviewMatches(item: StocktakeItem, filter: string): boolean {
  const status = String(item.reviewStatus || 'PENDING')
  if (filter === 'ALL') return true
  if (filter === 'APPROVED') return status === 'APPROVED'
  return status === filter
}
const detailResultCount = (filter: string): number => (detail.value?.items || [])
  .filter((item) => detailResultMatches(item, filter)).length
const detailReviewCount = (filter: string): number => (detail.value?.items || [])
  .filter((item) => detailReviewMatches(item, filter)).length
function recordValue(value: unknown): Record<string, unknown> {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}
}
function stocktakeDetailAssetField(item: StocktakeItem, field: string): unknown {
  const current = item[field]
  if (current !== undefined && current !== null && current !== '') return current
  const snapshot = recordValue(item.assetSnapshot)
  const captured = snapshot[field]
  if (captured !== undefined && captured !== null && captured !== '') return captured
  const asset = assets.value.find((value) => value.id === item.assetId || value.id === item.materializedAssetId)
  return asset?.[field]
}
function stocktakeDetailChanged(item: StocktakeItem): string {
  return Object.keys(recordValue(item.changes)).length ? '有变更' : '无变更'
}
function stocktakeDetailMethod(item: StocktakeItem): string {
  const configured = String(item.countMethod || item.countingMethod || item.method || '').trim()
  if (configured) return configured
  return detail.value?.settings?.adminScanOnly ? '扫码盘点' : '手工盘点'
}
function stocktakeDetailEmployeeConfirmation(item: StocktakeItem): string {
  if (detail.value?.type !== 'EMPLOYEE') return '-'
  const submissions = recordValue(detail.value?.employeeSubmissions)
  return item.ownerSubject && submissions[item.ownerSubject] ? '已确认' : '未确认'
}
function stocktakeDetailReceiveBorrowAt(item: StocktakeItem): string {
  return String(stocktakeDetailAssetField(item, 'receiveDate') || stocktakeDetailAssetField(item, 'borrowDate') || '')
}
function stocktakeDetailPublicReceive(item: StocktakeItem): string {
  const publicReceive = stocktakeDetailAssetField(item, 'publicReceive')
  const receiveType = String(stocktakeDetailAssetField(item, 'receiveType') || '').toUpperCase()
  return publicReceive === true || ['PUBLIC', 'PUBLIC_RECEIVE'].includes(receiveType) ? '公用' : '非公用'
}
function stocktakeDetailExtendedInfo(item: StocktakeItem): string {
  const tags = stocktakeDetailAssetField(item, 'tags')
  const assetTag = String(stocktakeDetailAssetField(item, 'assetTag') || '').trim()
  const tagText = Array.isArray(tags) ? tags.map((value) => String(value || '').trim()).filter(Boolean).join('、') : ''
  return assetTag || tagText || '-'
}
function stocktakeDetailCell(item: StocktakeItem, key: StocktakeDetailColumnKey): string {
  if (key === 'reviewStatus') return reviewLabel(item.reviewStatus)
  if (key === 'assetCode') return String(item.assetCode || stocktakeDetailAssetField(item, 'assetCode') || item.assetId || '-')
  if (key === 'result') return labelResult(item.result)
  if (key === 'method') return stocktakeDetailMethod(item)
  if (key === 'counter') return String(item.countedBy || '-')
  if (key === 'countedAt') return formatStocktakeDateTime(item.countedAt)
  if (key === 'reviewer') return String(item.reviewedBy || '-')
  if (key === 'reviewedAt') return formatStocktakeDateTime(item.reviewedAt)
  if (key === 'employeeConfirmation') return stocktakeDetailEmployeeConfirmation(item)
  if (key === 'suspectNote') return item.result === 'SUSPECT' ? String(item.exceptionNote || item.note || '-') : '-'
  if (key === 'note') return String(item.note || '-')
  if (key === 'changes') return stocktakeDetailChanged(item)
  if (key === 'receiveBorrowAt') return stocktakeDetailReceiveBorrowAt(item) || '-'
  if (key === 'extendedInfo') return stocktakeDetailExtendedInfo(item)
  const sourceKey = key === 'assetStatus' ? 'status' : key
  const value = stocktakeDetailAssetField(item, sourceKey)
  if (key === 'price' && value !== undefined && value !== null && value !== '') return Number(value).toLocaleString('zh-CN')
  return value === undefined || value === null || value === '' ? '-' : String(value)
}
function stocktakeDetailDateMatches(value: unknown, start: string, end: string): boolean {
  if (!start && !end) return true
  const date = String(value || '').slice(0, 10)
  return Boolean(date) && (!start || date >= start) && (!end || date <= end)
}
const stocktakeDetailAdvancedOptions = computed(() => {
  const items = detail.value?.items || []
  return {
    methods: unique(items.map((item) => stocktakeDetailMethod(item))),
    companies: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'company') || ''))),
    departments: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'department') || ''))),
    assetStatuses: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'status') || ''))),
    categories: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'category') || ''))),
    locations: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'location') || ''))),
    administrators: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'custodian') || ''))),
    purchaseMethods: unique([...ASSET_PURCHASE_METHOD_OPTIONS, ...items.map((item) => String(stocktakeDetailAssetField(item, 'purchaseMethod') || ''))]),
    ownerCompanies: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'ownerCompany') || ''))),
    conditions: unique(items.map((item) => String(stocktakeDetailAssetField(item, 'condition') || '')))
  }
})
function detailAdvancedMatches(item: StocktakeItem): boolean {
  return stocktakeTextMatches(item.assetCode || item.assetId, detailAdvanced.assetCode)
    && (!detailAdvanced.result || String(item.result || 'PENDING') === detailAdvanced.result)
    && (!detailAdvanced.changed || (detailAdvanced.changed === 'CHANGED' ? stocktakeDetailChanged(item) === '有变更' : stocktakeDetailChanged(item) === '无变更'))
    && (!detailAdvanced.method || stocktakeDetailMethod(item) === detailAdvanced.method)
    && stocktakeTextMatches(item.countedBy, detailAdvanced.counter)
    && stocktakeDetailDateMatches(item.countedAt, detailAdvanced.countedStart, detailAdvanced.countedEnd)
    && stocktakeTextMatches(item.reviewedBy, detailAdvanced.reviewer)
    && stocktakeDetailDateMatches(item.reviewedAt, detailAdvanced.reviewedStart, detailAdvanced.reviewedEnd)
    && (!detailAdvanced.employeeConfirmation || stocktakeDetailEmployeeConfirmation(item) === detailAdvanced.employeeConfirmation)
    && (!detailAdvanced.company || String(stocktakeDetailAssetField(item, 'company') || '') === detailAdvanced.company)
    && (!detailAdvanced.department || String(stocktakeDetailAssetField(item, 'department') || '') === detailAdvanced.department)
    && stocktakeTextMatches(item.owner, detailAdvanced.owner)
    && (!detailAdvanced.assetStatus || String(stocktakeDetailAssetField(item, 'status') || '') === detailAdvanced.assetStatus)
    && stocktakeDetailDateMatches(stocktakeDetailReceiveBorrowAt(item), detailAdvanced.receiveBorrowStart, detailAdvanced.receiveBorrowEnd)
    && stocktakeTextMatches(stocktakeDetailAssetField(item, 'sn'), detailAdvanced.sn)
    && (!detailAdvanced.category || String(stocktakeDetailAssetField(item, 'category') || '') === detailAdvanced.category)
    && stocktakeTextMatches(stocktakeDetailAssetField(item, 'name'), detailAdvanced.name)
    && stocktakeTextMatches(stocktakeDetailAssetField(item, 'brand'), detailAdvanced.brand)
    && stocktakeTextMatches(stocktakeDetailAssetField(item, 'model'), detailAdvanced.model)
    && (!detailAdvanced.location || String(stocktakeDetailAssetField(item, 'location') || '') === detailAdvanced.location)
    && (!detailAdvanced.custodian || String(stocktakeDetailAssetField(item, 'custodian') || '') === detailAdvanced.custodian)
    && (!detailAdvanced.purchaseMethod || String(stocktakeDetailAssetField(item, 'purchaseMethod') || '') === detailAdvanced.purchaseMethod)
    && (!detailAdvanced.ownerCompany || String(stocktakeDetailAssetField(item, 'ownerCompany') || '') === detailAdvanced.ownerCompany)
    && stocktakeDetailDateMatches(stocktakeDetailAssetField(item, 'purchaseDate'), detailAdvanced.purchaseStart, detailAdvanced.purchaseEnd)
    && (!detailAdvanced.condition || String(stocktakeDetailAssetField(item, 'condition') || '') === detailAdvanced.condition)
    && (!detailAdvanced.publicReceive || (detailAdvanced.publicReceive === 'PUBLIC' ? stocktakeDetailPublicReceive(item) === '公用' : stocktakeDetailPublicReceive(item) === '非公用'))
}
const detailItems = computed(() => (detail.value?.items || []).filter(item => {
  const resultMatches = detailResultMatches(item, resultFilter.value)
  const reviewMatches = detailReviewMatches(item, reviewFilter.value)
  const employeeMatches = !employeeFilter.value || item.ownerSubject === employeeFilter.value
  const keyword = detailKeyword.value.trim().toLocaleLowerCase()
  const keywordMatches = !keyword || [item.name, item.assetCode, item.assetId, item.owner, item.location]
    .some((value) => String(value || '').toLocaleLowerCase().includes(keyword))
  return resultMatches && reviewMatches && employeeMatches && keywordMatches && detailAdvancedMatches(item)
}))
function isReviewableStocktakeItem(item: StocktakeItem): boolean {
  return Boolean(detail.value && can('asset:stocktake:update') && isEditable(detail.value.progress))
    && item.result !== 'PENDING'
    && Boolean(item.result !== 'SUSPECT' || item.exceptionResolved)
}
const reviewableDetailItems = computed(() => detailItems.value.filter(isReviewableStocktakeItem))
const allReviewableSelected = computed(() => reviewableDetailItems.value.length > 0
  && reviewableDetailItems.value.every(item => selectedReviewIds.value.includes(item.assetId)))
function toggleAllReviewable(checked: boolean): void {
  const reviewableIds = new Set(reviewableDetailItems.value.map(item => item.assetId))
  selectedReviewIds.value = checked
    ? Array.from(new Set([...selectedReviewIds.value, ...reviewableIds]))
    : selectedReviewIds.value.filter(id => !reviewableIds.has(id))
}
const exceptionItems = computed(() => (detail.value?.items || []).filter(item => item.result === 'SUSPECT'))
const settlementItems = computed(() => (detail.value?.items || []).filter(item => ['GAIN', 'LOSS'].includes(String(item.result))))
const employeeProgressRows = computed(() => {
  const grouped = new Map<string, { subject: string, name: string, department: string, total: number, counted: number, pending: number, suspect: number, gain: number, loss: number, submittedAt: string }>()
  ;(detail.value?.items || []).forEach(item => {
    const subject = String(item.ownerSubject || '__unassigned__')
    const current = grouped.get(subject) || {
      subject, name: String(item.owner || '未领用资产'), department: String(item.department || '-'), total: 0,
      counted: 0, pending: 0, suspect: 0, gain: 0, loss: 0, submittedAt: ''
    }
    current.total += 1
    if (item.result === 'PENDING') current.pending += 1
    else current.counted += 1
    if (item.result === 'SUSPECT') current.suspect += 1
    if (item.result === 'GAIN') current.gain += 1
    if (item.result === 'LOSS') current.loss += 1
    grouped.set(subject, current)
  })
  const submissions = detail.value?.employeeSubmissions
  if (submissions && typeof submissions === 'object') {
    Object.entries(submissions as Record<string, unknown>).forEach(([subject, value]) => {
      const row = grouped.get(subject)
      if (row && value && typeof value === 'object') row.submittedAt = String((value as Record<string, unknown>).submittedAt || '')
    })
  }
  return Array.from(grouped.values()).sort((left, right) => left.name.localeCompare(right.name, 'zh-CN'))
})
const ownerCompanies = computed(() => unique(assets.value.map(item => item.ownerCompany)))
const users = computed(() => unique(assets.value.map(item => item.owner).filter(value => value && value !== '未分配')))
const statuses = computed(() => unique(assets.value.map(item => item.status)))
const purchaseMethods = computed(() => unique([
  ...ASSET_PURCHASE_METHOD_OPTIONS,
  ...assets.value.map(item => item.purchaseMethod)
]))
const isGainForm = computed(() => gainMode.value || Boolean(countTarget.value?.createdAsGain))

const employeeFieldDefinitions = [
  ['assetCode', '资产编码'], ['category', '资产分类'], ['name', '资产名称'], ['brand', '品牌'], ['model', '型号'],
  ['sn', '设备序列号'], ['extendedInfo', '扩展信息'], ['location', '所在位置'], ['note', '备注信息'], ['image', '资产图片']
] as const
type EmployeeFieldKey = typeof employeeFieldDefinitions[number][0]
type EmployeeFieldPolicy = { required: boolean, editable: boolean }
const employeeFieldLabels = Object.fromEntries(employeeFieldDefinitions) as Record<EmployeeFieldKey, string>
const editableEmployeeCountFields = employeeFieldDefinitions.filter(([field]) => field !== 'note').map(([field]) => field) as EmployeeFieldKey[]
const lockedRequiredEmployeeFields = new Set<EmployeeFieldKey>(['assetCode', 'category', 'brand', 'location'])
const lockedReadonlyEmployeeFields = new Set<EmployeeFieldKey>(['assetCode'])
function employeeFieldRequiredLocked(field: EmployeeFieldKey): boolean { return lockedRequiredEmployeeFields.has(field) }
function employeeFieldEditableFixed(field: EmployeeFieldKey): boolean { return lockedReadonlyEmployeeFields.has(field) }
function emptyEmployeeFields(): Record<EmployeeFieldKey, EmployeeFieldPolicy> {
  return {
    assetCode: { required: true, editable: false },
    category: { required: true, editable: false },
    name: { required: false, editable: false },
    brand: { required: true, editable: false },
    model: { required: false, editable: false },
    sn: { required: false, editable: false },
    extendedInfo: { required: false, editable: false },
    location: { required: true, editable: false },
    note: { required: false, editable: true },
    image: { required: false, editable: false }
  }
}
const createForm = reactive({
  name: '', type: 'EMPLOYEE' as 'NORMAL' | 'EMPLOYEE', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '', plannedStart: '', plannedEnd: '',
  scope: emptyScope(), allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false,
  employeeScanOnly: false, employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true,
  hideHistoricalImages: true, overwriteAssetImage: true,
  employeeFields: emptyEmployeeFields()
})
const USER_SCOPE_VISIBLE_LIMIT = 2
const userSearchQuery = ref('')
const userSearchFocused = ref(false)
const userSearchComposing = ref(false)
const userSearchInput = ref<HTMLInputElement | null>(null)
function selectedScopeUsers(): string[] {
  if (!createForm.scope.users) createForm.scope.users = []
  return createForm.scope.users
}
const visibleScopeUsers = computed(() => (createForm.scope.users || []).slice(0, USER_SCOPE_VISIBLE_LIMIT))
const hiddenScopeUserCount = computed(() => Math.max(0, (createForm.scope.users || []).length - USER_SCOPE_VISIBLE_LIMIT))
const USER_SUGGESTION_LIMIT = 8
const userSuggestions = computed(() => {
  const query = userSearchQuery.value.trim().toLowerCase()
  if (!query) return []
  const selected = new Set(createForm.scope.users || [])
  return users.value
    .filter(user => !selected.has(user) && user.toLowerCase().includes(query))
    .slice(0, USER_SUGGESTION_LIMIT)
})
const showUserSuggestions = computed(() => userSearchFocused.value
  && !userSearchComposing.value
  && Boolean(userSearchQuery.value.trim()))
function focusUserSearchInput(): void {
  userSearchInput.value?.focus()
}
function handleUserSearchBlur(): void {
  userSearchFocused.value = false
  userSearchQuery.value = ''
}
function addUserFromSearch(): void {
  const query = userSearchQuery.value.trim()
  if (!query) return
  const normalized = query.toLowerCase()
  const exact = users.value.find(item => item.toLowerCase() === normalized)
  const prefix = users.value.find(item => item.toLowerCase().startsWith(normalized))
  const contains = users.value.find(item => item.toLowerCase().includes(normalized))
  const matched = exact || prefix || contains
  if (!matched) {
    ElMessage.warning('未找到匹配的使用人')
    return
  }
  selectSuggestedUser(matched)
}
function selectSuggestedUser(user: string): void {
  const selected = selectedScopeUsers()
  if (!selected.includes(user)) selected.push(user)
  userSearchQuery.value = ''
  focusUserSearchInput()
}
function handleUserSearchEnter(event: KeyboardEvent): void {
  if (userSearchComposing.value || event.isComposing) return
  event.preventDefault()
  addUserFromSearch()
}
function removeScopeUser(user: string): void {
  createForm.scope.users = selectedScopeUsers().filter(item => item !== user)
  focusUserSearchInput()
}
function removeLastScopeUser(event: KeyboardEvent): void {
  if (userSearchQuery.value || !selectedScopeUsers().length) return
  event.preventDefault()
  selectedScopeUsers().pop()
}
const purchaseDateRange = computed<[string, string] | null>({
  get: (): [string, string] | null => createForm.scope.purchaseStart || createForm.scope.purchaseEnd
    ? [createForm.scope.purchaseStart || '', createForm.scope.purchaseEnd || '']
    : null,
  set: (value: [string, string] | null) => {
    createForm.scope.purchaseStart = value?.[0] || ''
    createForm.scope.purchaseEnd = value?.[1] || ''
  }
})
const plannedDateRange = computed<[string, string] | null>({
  get: (): [string, string] | null => createForm.plannedStart || createForm.plannedEnd
    ? [createForm.plannedStart || '', createForm.plannedEnd || '']
    : null,
  set: (value: [string, string] | null) => {
    createForm.plannedStart = value?.[0] || ''
    createForm.plannedEnd = value?.[1] || ''
  }
})
const stocktakeAdministrators = ref<DirectoryPerson[]>([])
const stocktakeAdministratorsLoading = ref(false)
let stocktakeAdministratorsPending: Promise<void> | null = null
type StocktakeOrganizationTreeNode = {
  value: string
  label: string
  type: 'company' | 'department'
  organizationUnionId: string
  companyUnionId: string
  companyName: string
  children?: StocktakeOrganizationTreeNode[]
}
type StocktakeCatalogTreeNode = {
  value: string
  label: string
  catalogId: string
  path: string
  children?: StocktakeCatalogTreeNode[]
}
const stocktakeOrganizationRoots = ref<OrganizationNode[]>([])
const stocktakeOrganizationLoading = ref(false)
const stocktakeOrganizationError = ref('')
const organizationScopeSelection = ref<string[]>([])
const categoryScopeSelection = ref<string[]>([])
const locationScopeSelection = ref<string[]>([])
let stocktakeOrganizationPending: Promise<void> | null = null
const currentStocktakeAdministrator = computed<DirectoryPerson | null>(() => {
  const current = user.value
  const subject = String(current?.directorySubject || '').trim()
  const name = String(current?.name || '').trim()
  if (!subject || !name) return null
  return {
    subject,
    name,
    account: String(current?.account || '').trim(),
    email: String(current?.email || '').trim(),
    department: String(current?.department || '').trim(),
    company: String(current?.company || '').trim()
  }
})
const stocktakeAdministratorOptions = computed<DirectoryPerson[]>(() => {
  const unique = new Map<string, DirectoryPerson>()
  const current = currentStocktakeAdministrator.value
  if (current) unique.set(current.subject, current)
  stocktakeAdministrators.value.forEach((item) => {
    if (!unique.has(item.subject)) unique.set(item.subject, item)
  })
  return [...unique.values()]
})
const countForm = reactive({
  result: 'FOUND' as 'FOUND' | 'SUSPECT' | 'LOSS' | 'GAIN', note: '', photo: '', scanCode: '',
  fields: {
    location: '', condition: '', note: '', name: '', category: '', company: '', department: '', ownerCompany: '',
    custodian: '', brand: '', model: '', sn: '', assetTag: ''
  }
})
const correctionFieldKeys = ['location', 'condition', 'name', 'category', 'company', 'department', 'ownerCompany', 'custodian', 'brand', 'model', 'sn', 'assetTag'] as const

function emptyScope(): StocktakeScope {
  return {
    organizationScopes: [], categoryScopes: [], locationScopes: [], companies: [], departments: [], ownerCompanies: [], categories: [], locations: [], administrators: [], users: [],
    purchaseMethods: [], statuses: [], purchaseStart: '', purchaseEnd: ''
  }
}

function unique(values: Array<string | undefined>): string[] {
  return Array.from(new Set(values.map(value => String(value || '').trim()).filter(Boolean))).sort()
}

function stocktakeOrganizationNodeType(node: OrganizationNode): 'company' | 'department' {
  return String(node.nodeType || '').trim().toLowerCase().includes('company') ? 'company' : 'department'
}
function stocktakeOrganizationNodeId(node: OrganizationNode, type: 'company' | 'department'): string {
  return String(type === 'company' ? node.companyUnionId || node.unionId || node.externalId : node.unionId || node.externalId || '').trim()
}
function buildStocktakeOrganizationTree(nodes: OrganizationNode[], inheritedCompanyUnionId = '', inheritedCompanyName = ''): StocktakeOrganizationTreeNode[] {
  return nodes.flatMap((node) => {
    const type = stocktakeOrganizationNodeType(node)
    const name = String(node.name || node.fullPath || '').trim()
    const organizationUnionId = stocktakeOrganizationNodeId(node, type)
    if (!organizationUnionId || !name) return []
    const companyUnionId = type === 'company'
      ? organizationUnionId
      : String(node.companyUnionId || inheritedCompanyUnionId || '').trim()
    const companyName = type === 'company' ? name : inheritedCompanyName
    const children = buildStocktakeOrganizationTree(node.children || [], companyUnionId, companyName)
    return [{
      value: `${type}:${organizationUnionId}`,
      label: name,
      type,
      organizationUnionId: type === 'department' ? organizationUnionId : '',
      companyUnionId,
      companyName,
      ...(children.length ? { children } : {})
    }]
  })
}
const stocktakeOrganizationOptions = computed(() => buildStocktakeOrganizationTree(stocktakeOrganizationRoots.value))
function stocktakeOrganizationTreeContains(nodes: StocktakeOrganizationTreeNode[], value: string): boolean {
  return nodes.some((node) => node.value === value || stocktakeOrganizationTreeContains(node.children || [], value))
}
function normalizeStocktakeOrganizationSelection(nodes: StocktakeOrganizationTreeNode[], values: string[]): string[] {
  const selected = new Set(values.map((value) => String(value || '').trim()).filter(Boolean))
  const isFullySelected = (node: StocktakeOrganizationTreeNode): boolean => {
    if (selected.has(node.value)) return true
    // A department may be the company's only branch. Selecting that department
    // must not silently broaden the stocktake to company-level assets.
    if (node.type === 'company') return false
    const children = node.children || []
    return children.length > 0 && children.every(isFullySelected)
  }
  const visit = (node: StocktakeOrganizationTreeNode): string[] => {
    if (selected.has(node.value) || isFullySelected(node)) return [node.value]
    return (node.children || []).flatMap(visit)
  }
  const normalized = nodes.flatMap(visit)
  selected.forEach((value) => {
    if (!normalized.includes(value) && !stocktakeOrganizationTreeContains(nodes, value)) normalized.push(value)
  })
  return [...new Set(normalized)]
}
function findStocktakeOrganizationNode(nodes: StocktakeOrganizationTreeNode[], value: string): StocktakeOrganizationTreeNode | null {
  for (const node of nodes) {
    if (node.value === value) return node
    const child = findStocktakeOrganizationNode(node.children || [], value)
    if (child) return child
  }
  return null
}
function collectStocktakeDepartmentNodes(node: StocktakeOrganizationTreeNode): StocktakeOrganizationTreeNode[] {
  return [node, ...(node.children || []).flatMap(collectStocktakeDepartmentNodes)].filter((item) => item.type === 'department')
}
function stocktakeOrganizationScope(node: StocktakeOrganizationTreeNode): StocktakeOrganizationScope {
  if (node.type === 'company') {
    return { type: 'company', name: node.label, companyUnionId: node.companyUnionId, companyName: node.companyName || node.label }
  }
  const departments = collectStocktakeDepartmentNodes(node)
  return {
    type: 'department',
    name: node.label,
    companyUnionId: node.companyUnionId,
    companyName: node.companyName,
    departmentUnionIds: unique(departments.map((item) => item.organizationUnionId)),
    departmentNames: unique(departments.map((item) => item.label))
  }
}
function updateOrganizationScope(): void {
  const selected = normalizeStocktakeOrganizationSelection(stocktakeOrganizationOptions.value, organizationScopeSelection.value)
  organizationScopeSelection.value = selected
  createForm.scope.organizationScopes = selected.flatMap((value) => {
    const node = findStocktakeOrganizationNode(stocktakeOrganizationOptions.value, value)
    return node ? [stocktakeOrganizationScope(node)] : []
  })
}
async function loadStocktakeOrganization(): Promise<void> {
  if (stocktakeOrganizationRoots.value.length) return
  if (stocktakeOrganizationPending) return stocktakeOrganizationPending
  stocktakeOrganizationPending = (async () => {
    stocktakeOrganizationLoading.value = true
    stocktakeOrganizationError.value = ''
    try {
      const organization = await getStocktakeOrganizationConsole()
      stocktakeOrganizationRoots.value = organization.roots || []
    } catch (error) {
      stocktakeOrganizationRoots.value = []
      stocktakeOrganizationError.value = 'ECP 组织架构暂时无法读取'
      console.error('[asset-portal] Unable to load ECP stocktake organization', error)
    } finally {
      stocktakeOrganizationLoading.value = false
      stocktakeOrganizationPending = null
    }
  })()
  return stocktakeOrganizationPending
}

function stocktakeCatalogNodeId(node: CatalogNode): string {
  return String(node.id || node.code || node.name || '').trim()
}
function buildStocktakeCatalogTree(nodes: CatalogNode[], prefix: 'category' | 'location', parentPath: string[] = []): StocktakeCatalogTreeNode[] {
  return nodes.flatMap((node) => {
    const catalogId = stocktakeCatalogNodeId(node)
    const name = String(node.name || '').trim()
    if (!catalogId || !name) return []
    const path = [...parentPath, name]
    const children = buildStocktakeCatalogTree(node.children || [], prefix, path)
    return [{ value: `${prefix}:${catalogId}`, label: name, catalogId, path: path.join(' / '), ...(children.length ? { children } : {}) }]
  })
}
const stocktakeCategoryOptions = computed(() => buildStocktakeCatalogTree(store.value.assetCategoryTree || [], 'category'))
const stocktakeLocationOptions = computed(() => buildStocktakeCatalogTree(store.value.assetLocationTree || [], 'location'))
function findStocktakeCatalogNode(nodes: StocktakeCatalogTreeNode[], value: string): StocktakeCatalogTreeNode | null {
  for (const node of nodes) {
    if (node.value === value) return node
    const child = findStocktakeCatalogNode(node.children || [], value)
    if (child) return child
  }
  return null
}
function collectStocktakeCatalogNodes(node: StocktakeCatalogTreeNode): StocktakeCatalogTreeNode[] {
  return [node, ...(node.children || []).flatMap(collectStocktakeCatalogNodes)]
}
function stocktakeCategoryScope(node: StocktakeCatalogTreeNode): StocktakeCategoryScope {
  const categories = collectStocktakeCatalogNodes(node)
  return {
    name: node.label,
    categoryIds: unique(categories.map((item) => item.catalogId)),
    categoryNames: unique(categories.map((item) => item.label))
  }
}
function updateCategoryScope(): void {
  const selected = [...new Set(categoryScopeSelection.value.map((value) => String(value || '').trim()).filter(Boolean))]
  categoryScopeSelection.value = selected
  createForm.scope.categoryScopes = selected.flatMap((value) => {
    const node = findStocktakeCatalogNode(stocktakeCategoryOptions.value, value)
    return node ? [stocktakeCategoryScope(node)] : []
  })
}
function stocktakeLocationScope(node: StocktakeCatalogTreeNode): StocktakeLocationScope {
  const locations = collectStocktakeCatalogNodes(node)
  return {
    name: node.label,
    locationIds: unique(locations.map((item) => item.catalogId)),
    locationNames: unique(locations.map((item) => item.label))
  }
}
function updateLocationScope(): void {
  const selected = [...new Set(locationScopeSelection.value.map((value) => String(value || '').trim()).filter(Boolean))]
  locationScopeSelection.value = selected
  createForm.scope.locationScopes = selected.flatMap((value) => {
    const node = findStocktakeCatalogNode(stocktakeLocationOptions.value, value)
    return node ? [stocktakeLocationScope(node)] : []
  })
}

function stocktakeTextMatches(value: unknown, query: string): boolean {
  return !query.trim() || String(value || '').toLocaleLowerCase().includes(query.trim().toLocaleLowerCase())
}
function stocktakeProgress(item: BusinessRecord): string { return String(item.progress || item.status || '盘点中') }
function stocktakeType(item: BusinessRecord): string {
  return item.type === 'EMPLOYEE' ? '员工盘点' : item.type === 'NORMAL' ? '普通盘点' : String(item.type || '-')
}
function stocktakeCreator(item: BusinessRecord): string {
  return String(item.createdBy || item.creator || item.createdByName || item.manager || item.owner || '-')
}
function stocktakeCreatedAt(item: BusinessRecord): string {
  return String(item.createdAt || item.createdTime || item.date || '')
}
function formatStocktakeDate(value: unknown): string {
  const formatted = formatStocktakeDateTime(value)
  return formatted === '-' ? '' : formatted.slice(0, 10)
}
function formatStocktakeDateTime(value: unknown): string {
  const text = String(value || '').trim()
  if (!text) return '-'
  if (/^\d{4}-\d{2}-\d{2}$/.test(text)) return text
  if (!/[T ]\d{2}:\d{2}/.test(text)) return text
  const normalized = text.includes('T') ? text : text.replace(' ', 'T')
  const date = new Date(normalized)
  if (Number.isNaN(date.getTime())) return text.replace('T', ' ').slice(0, 16)
  const parts = Object.fromEntries(stocktakeDateTimeFormatter.formatToParts(date).map(({ type, value: part }) => [type, part]))
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}`
}
function stocktakePlanAt(item: BusinessRecord): string {
  const start = String(item.plannedStart || item.date || '')
  const end = String(item.plannedEnd || '')
  return start ? `${start}${end ? ` 至 ${end}` : ''}` : '-'
}
function stocktakeProgressClass(progress: string): string {
  if (progress === '已完成') return 'stocktake-status-done'
  if (progress === '已撤回') return 'muted'
  return 'stocktake-status-progress'
}
function openStocktakeAdvanced(tab: 'search' | 'columns'): void {
  advancedTab.value = tab
  if (tab === 'search') Object.assign(stocktakeAdvancedDraft, stocktakeAdvanced, {
    createdRange: stocktakeAdvanced.createdRange ? [...stocktakeAdvanced.createdRange] as [string, string] : null
  })
  advancedOpen.value = true
}
function applyStocktakeAdvanced(): void {
  Object.assign(stocktakeAdvanced, stocktakeAdvancedDraft, {
    createdRange: stocktakeAdvancedDraft.createdRange ? [...stocktakeAdvancedDraft.createdRange] as [string, string] : null
  })
  selectedTaskIds.value = []
  advancedOpen.value = false
}
function resetStocktakeAdvanced(): void {
  Object.assign(stocktakeAdvanced, defaultStocktakeAdvancedSearch())
  Object.assign(stocktakeAdvancedDraft, defaultStocktakeAdvancedSearch())
  selectedTaskIds.value = []
  advancedOpen.value = false
}
function openDetailAdvanced(tab: 'search' | 'columns'): void {
  detailAdvancedTab.value = tab
  if (tab === 'search') Object.assign(detailAdvancedDraft, detailAdvanced)
  detailAdvancedOpen.value = true
}
function applyDetailAdvancedSearch(): void {
  Object.assign(detailAdvanced, detailAdvancedDraft)
  detailAdvancedOpen.value = false
}
function resetDetailAdvancedSearch(): void {
  Object.assign(detailAdvanced, defaultStocktakeDetailAdvancedSearch())
  Object.assign(detailAdvancedDraft, defaultStocktakeDetailAdvancedSearch())
  detailAdvancedOpen.value = false
}
function toggleAllVisibleTasks(checked: boolean): void {
  const visible = visibleTaskRows.value.map((item) => item.id)
  const selected = new Set(selectedTaskIds.value)
  if (checked) visible.forEach((id) => selected.add(id))
  else visible.forEach((id) => selected.delete(id))
  selectedTaskIds.value = [...selected]
}
function toggleTaskSelection(id: string, checked: boolean): void {
  const selected = new Set(selectedTaskIds.value)
  if (checked) selected.add(id)
  else selected.delete(id)
  selectedTaskIds.value = [...selected]
}

function scopeContains(values: string[] | undefined, value: unknown): boolean {
  return !values?.length || values.includes(String(value || '').trim())
}
function organizationIdentityMatches(assetUnionId: unknown, assetName: unknown, selectedUnionId: unknown, selectedName: unknown): boolean {
  const assetId = String(assetUnionId || '').trim()
  const selectedId = String(selectedUnionId || '').trim()
  if (assetId && selectedId) return assetId === selectedId
  const name = String(selectedName || '').trim()
  return Boolean(name) && name === String(assetName || '').trim()
}
function organizationScopeMatchesAsset(asset: Record<string, unknown>, scope: StocktakeOrganizationScope): boolean {
  const companyMatches = organizationIdentityMatches(asset.companyUnionId, asset.company, scope.companyUnionId, scope.companyName || scope.name)
  if (scope.type === 'company') return companyMatches
  const departmentUnionIds = scope.departmentUnionIds || []
  const departmentNames = scope.departmentNames || []
  const assetDepartmentUnionId = String(asset.departmentUnionId || '').trim()
  const departmentMatches = assetDepartmentUnionId && departmentUnionIds.length
    ? departmentUnionIds.includes(assetDepartmentUnionId)
    : departmentNames.includes(String(asset.department || '').trim())
  return companyMatches && departmentMatches
}
function organizationScopesMatchAsset(asset: Record<string, unknown>, scopes: StocktakeOrganizationScope[] | undefined): boolean {
  return !scopes?.length || scopes.some((scope) => organizationScopeMatchesAsset(asset, scope))
}
function categoryScopeMatchesAsset(asset: Record<string, unknown>, scope: StocktakeCategoryScope): boolean {
  const categoryIds = scope.categoryIds || []
  const assetCategoryId = String(asset.categoryId || '').trim()
  if (assetCategoryId && categoryIds.length) return categoryIds.includes(assetCategoryId)
  return (scope.categoryNames || []).includes(String(asset.category || '').trim())
}
function categoryScopesMatchAsset(asset: Record<string, unknown>, scopes: StocktakeCategoryScope[] | undefined): boolean {
  return !scopes?.length || scopes.some((scope) => categoryScopeMatchesAsset(asset, scope))
}
function locationScopeMatchesAsset(asset: Record<string, unknown>, scope: StocktakeLocationScope): boolean {
  const locationIds = scope.locationIds || []
  const assetLocationId = String(asset.locationId || '').trim()
  if (assetLocationId && locationIds.length) return locationIds.includes(assetLocationId)
  return (scope.locationNames || []).includes(String(asset.location || '').trim())
}
function locationScopesMatchAsset(asset: Record<string, unknown>, scopes: StocktakeLocationScope[] | undefined): boolean {
  return !scopes?.length || scopes.some((scope) => locationScopeMatchesAsset(asset, scope))
}
function scopeMatchesAsset(asset: Record<string, unknown>, scope: StocktakeScope): boolean {
  const purchaseDate = String(asset.purchaseDate || '')
  return organizationScopesMatchAsset(asset, scope.organizationScopes)
    && categoryScopesMatchAsset(asset, scope.categoryScopes)
    && locationScopesMatchAsset(asset, scope.locationScopes)
    && scopeContains(scope.companies, asset.company)
    && scopeContains(scope.departments, asset.department)
    && scopeContains(scope.ownerCompanies, asset.ownerCompany)
    && scopeContains(scope.categories, asset.category)
    && scopeContains(scope.locations, asset.location)
    && scopeContains(scope.administrators, asset.custodian)
    && scopeContains(scope.users, asset.owner)
    && scopeContains(scope.purchaseMethods, asset.purchaseMethod)
    && scopeContains(scope.statuses, asset.status)
    && (!scope.purchaseStart || Boolean(purchaseDate && purchaseDate >= scope.purchaseStart))
    && (!scope.purchaseEnd || Boolean(purchaseDate && purchaseDate <= scope.purchaseEnd))
}
const scopePreviewCount = computed(() => assets.value.filter(asset => scopeMatchesAsset(asset, createForm.scope)).length)
const scopeFilterCount = computed(() => {
  const scope = createForm.scope
  return [scope.organizationScopes, scope.categoryScopes, scope.locationScopes, scope.companies, scope.departments, scope.ownerCompanies, scope.categories, scope.locations, scope.administrators,
    scope.users, scope.purchaseMethods, scope.statuses].filter(values => values?.length).length
    + Number(Boolean(scope.purchaseStart || scope.purchaseEnd))
})

function labelResult(result: string | undefined): string {
  return ({ PENDING: '未盘', FOUND: '正常', SUSPECT: '存疑', LOSS: '盘亏', GAIN: '盘盈' } as Record<string, string>)[result || 'PENDING'] || result || '未盘'
}

function labelProgress(progress: string | undefined): string {
  const value = String(progress || '盘点中')
  if (value === '已撤回') return value
  return ['待盈亏处理', '已完成', '已归档'].includes(value) ? '已完成' : '盘点中'
}
function resultClass(result: string | undefined): string {
  return ({ PENDING: 'muted', FOUND: 'success', SUSPECT: 'warning', LOSS: 'danger', GAIN: 'info' } as Record<string, string>)[result || 'PENDING'] || 'muted'
}
function reviewLabel(status: string | undefined): string {
  return ({ PENDING: '待审核', APPROVED: '已通过', REJECTED: '已驳回' } as Record<string, string>)[status || 'PENDING'] || '待审核'
}
function scopeLabel(scope: unknown): string {
  if (typeof scope === 'string') return scope
  if (scope && typeof scope === 'object') {
    const organizationScopes = (scope as StocktakeScope).organizationScopes || []
    const categoryScopes = (scope as StocktakeScope).categoryScopes || []
    const locationScopes = (scope as StocktakeScope).locationScopes || []
    const labels = [
      organizationScopes.length && `使用公司/部门：${organizationScopes.map((item) => item.name || item.companyName).filter(Boolean).join('、')}`,
      categoryScopes.length && `资产分类：${categoryScopes.map((item) => item.name).filter(Boolean).join('、')}`,
      locationScopes.length && `所在位置：${locationScopes.map((item) => item.name).filter(Boolean).join('、')}`
    ].filter(Boolean)
    return labels.length ? labels.join('；') : '条件交集'
  }
  return '全部资产'
}
function isEditable(progress: string | undefined): boolean {
  return !['待盈亏处理', '已完成', '已归档', '已撤回'].includes(String(progress))
}
function openDetail(item: BusinessRecord, tab: 'items' | 'employees' | 'exceptions' | 'settlement' = 'items'): void {
  selectedReviewIds.value = []
  expandedDetailIds.value = []
  scanCode.value = ''
  employeeFilter.value = ''
  resultFilter.value = 'ALL'
  reviewFilter.value = 'ALL'
  detailKeyword.value = ''
  Object.assign(detailAdvanced, defaultStocktakeDetailAdvancedSearch())
  Object.assign(detailAdvancedDraft, defaultStocktakeDetailAdvancedSearch())
  detailTab.value = tab
  detailId.value = item.id
}
const assetDetailAsset = computed(() => {
  const target = assetDetailTarget.value
  if (!target) return null
  return assets.value.find(asset => asset.id === target.assetId)
    || assets.value.find(asset => Boolean(target.assetCode)
      && String(asset.assetCode || asset.legacyAssetCode || '') === String(target.assetCode))
    || null
})
const assetDetailSnapshot = computed(() => recordValue(assetDetailTarget.value?.assetSnapshot))
const assetDetailImages = computed(() => {
  const target = assetDetailTarget.value
  const primary = assetDetailPhoto.value || String(target?.photo || '')
  const master = String(assetDetailAsset.value?.image || assetDetailSnapshot.value.image || '')
  return Array.from(new Set([primary, master].filter(Boolean)))
})
type AssetDetailLogRow = { time: string; operator: string; channel: string; action: string; content: string }
const assetDetailLogs = computed<AssetDetailLogRow[]>(() => {
  const target = assetDetailTarget.value
  const task = detail.value
  if (!target) return []
  const prefix = task ? `【盘点单号】${task.id};` : ''
  const rows: AssetDetailLogRow[] = []
  const history = Array.isArray(target.history) ? target.history as Array<Record<string, unknown>> : []
  for (const entry of history) {
    rows.push({
      time: String(entry.at || ''),
      operator: String(entry.by || '-'),
      channel: '网页',
      action: String(entry.action || '-'),
      content: prefix + String(entry.content || entry.action || '')
    })
  }
  if (!history.length) {
    if (target.countedAt) {
      rows.push({
        time: String(target.countedAt), operator: String(target.countedBy || '-'), channel: '网页', action: '盘点',
        content: `${prefix}盘点结果：${labelResult(target.result)}`
      })
    }
    if (target.reviewedAt) {
      const action = target.reviewStatus === 'REJECTED' ? '审核驳回' : '审核通过'
      rows.push({ time: String(target.reviewedAt), operator: String(target.reviewedBy || '-'), channel: '网页', action, content: prefix + action })
    }
  }
  operations.value
    .filter(record => record.assetId === target.assetId
      || Boolean(target.assetCode) && record.assetCode === target.assetCode)
    .forEach(record => rows.push({
      time: String(record.date || record.createdAt || ''),
      operator: record.operator || '-',
      channel: record.sourceType || '系统',
      action: assetDetailOperationLabel(record),
      content: assetDetailOperationContent(record)
    }))
  return rows.sort((left, right) => right.time.localeCompare(left.time))
})
const assetDetailLogPageCount = computed(() => Math.max(1, Math.ceil(assetDetailLogs.value.length / assetDetailLogPageSize)))
const assetDetailLogRows = computed(() => assetDetailLogs.value.slice(
  (assetDetailLogPage.value - 1) * assetDetailLogPageSize,
  assetDetailLogPage.value * assetDetailLogPageSize
))
function assetDetailRaw(key: string): string {
  const record = assetDetailAsset.value as Record<string, unknown> | null
  const target = assetDetailTarget.value as Record<string, unknown> | null
  const changes = recordValue(target?.changes)
  const value = changes[key] ?? record?.[key] ?? assetDetailSnapshot.value[key] ?? target?.[key]
  return value === null || value === undefined ? '' : String(value)
}
function assetDetailValue(key: string): string {
  return assetDetailRaw(key) || '-'
}
function assetDetailOperationLabel(record: AssetOperationRecord): string {
  return ({
    INBOUND: '资产入库', RECEIVE: '资产领用', RETURN: '资产退库',
    BORROW: '资产借用', BORROW_RETURN: '借用归还', HANDOVER: '资产交接'
  } as Record<string, string>)[record.type] || record.type
}
function assetDetailOperationContent(record: AssetOperationRecord): string {
  const content = String(record.note || record.noticeContent || record.rejectionReason || '').trim()
  if (content) return content
  const status = String(record.assetStatusAfter || record.status || '').trim()
  return status ? `资产状态：${status}` : '-'
}
function openStocktakeAssetDetail(item: StocktakeItem): void {
  assetDetailTarget.value = item
  assetDetailPhoto.value = ''
  assetDetailLogPage.value = 1
  for (const key of assetDetailEditableFields) assetDetailForm[key] = assetDetailRaw(key)
  assetDetailOpen.value = true
}
function closeAssetDetailFor(assetId: string): void {
  if (assetDetailOpen.value && assetDetailTarget.value?.assetId === assetId) assetDetailOpen.value = false
}
function readAssetDetailPhoto(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  if (file.size > 700_000) { ElMessage.warning('图片不能超过 700KB'); input.value = ''; return }
  const reader = new FileReader()
  reader.onload = () => { assetDetailPhoto.value = String(reader.result || '') }
  reader.readAsDataURL(file)
}
async function saveAssetDetail(): Promise<void> {
  const target = assetDetailTarget.value
  const task = detail.value
  if (!target || !task || submitting.value) return
  const fields: Record<string, unknown> = {}
  for (const key of assetDetailEditableFields) {
    const value = String(assetDetailForm[key] ?? '').trim()
    if (value !== assetDetailRaw(key).trim()) fields[key] = value
  }
  submitting.value = true
  try {
    await countStocktakeAsset(task.id, target.assetId, {
      result: target.result && target.result !== 'PENDING' ? target.result as 'FOUND' | 'SUSPECT' | 'LOSS' : 'FOUND',
      note: String(target.note || ''),
      photo: assetDetailPhoto.value || (target.photo as string | undefined) || undefined,
      fields
    })
    ElMessage.success('资产信息已保存')
    assetDetailOpen.value = false
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存资产信息失败')
  } finally {
    submitting.value = false
  }
}
function openEmployeeCount(task: BusinessRecord, item: StocktakeItem): void {
  detailId.value = task.id
  openCount(item)
}
async function submitEmployeeTask(task: BusinessRecord): Promise<void> {
  detailId.value = task.id
  await submitEmployeeResult()
}
function showEmployeeAssets(subject: string): void {
  employeeFilter.value = subject
  resultFilter.value = 'ALL'
  reviewFilter.value = 'ALL'
  detailKeyword.value = ''
  detailTab.value = 'items'
}
function selectDetailResultFilter(filter: string): void {
  resultFilter.value = filter
  detailTab.value = 'items'
}
function selectDetailReviewFilter(filter: string): void {
  reviewFilter.value = filter
  detailTab.value = 'items'
}

async function loadStocktakeAdministrators(): Promise<void> {
  if (stocktakeAdministrators.value.length) return
  if (stocktakeAdministratorsPending) return stocktakeAdministratorsPending
  stocktakeAdministratorsPending = (async () => {
    stocktakeAdministratorsLoading.value = true
    try { stocktakeAdministrators.value = await fetchStocktakeManagers() }
    catch (error) {
      stocktakeAdministrators.value = []
      console.error('[asset-portal] Unable to load ECP stocktake managers', error)
    } finally {
      stocktakeAdministratorsLoading.value = false
      stocktakeAdministratorsPending = null
    }
  })()
  return stocktakeAdministratorsPending
}
function selectManagerSubject(subject: unknown): void {
  const selected = stocktakeAdministratorOptions.value.find((item) => item.subject === String(subject || '').trim())
  createForm.manager = selected?.name || ''
  createForm.managerSubject = selected?.subject || ''
}
function selectReviewerSubject(subject: unknown): void {
  const selected = stocktakeAdministratorOptions.value.find((item) => item.subject === String(subject || '').trim())
  createForm.reviewer = selected?.name || ''
  createForm.reviewerSubject = selected?.subject || ''
}
function clearManager(): void { createForm.manager = ''; createForm.managerSubject = '' }
function clearReviewer(): void { createForm.reviewer = ''; createForm.reviewerSubject = '' }
function taskSetting(key: string): boolean { return Boolean(detail.value?.settings?.[key]) }
function requiresScan(): boolean { return taskSetting(isEmployeeWorkspace.value ? 'employeeScanOnly' : 'adminScanOnly') }
function requiresPhoto(): boolean {
  if (!isEmployeeWorkspace.value) return taskSetting('adminPhotoOnly')
  const settings = detail.value?.settings?.employeeFields
  const image = settings && typeof settings === 'object' ? (settings as Record<string, unknown>).image : undefined
  if (image && typeof image === 'object') return Boolean((image as Record<string, unknown>).required)
  return taskSetting('employeePhotoOnly')
}
function isEmployeeCount(): boolean { return isEmployeeWorkspace.value }
function employeeFieldPolicy(field: EmployeeFieldKey): EmployeeFieldPolicy {
  if (!isEmployeeCount() || isGainForm.value) return { required: false, editable: true }
  const settings = detail.value?.settings?.employeeFields
  const policy = settings && typeof settings === 'object'
    ? (settings as Record<string, unknown>)[field] : undefined
  if (!policy || typeof policy !== 'object') return { required: false, editable: false }
  const values = policy as Record<string, unknown>
  return { required: Boolean(values.required), editable: values.editable !== false }
}
function employeeFieldRequired(field: EmployeeFieldKey): boolean { return employeeFieldPolicy(field).required }
function employeeFieldEditable(field: EmployeeFieldKey): boolean { return employeeFieldPolicy(field).editable }
function employeeCountExtendedInfo(): string {
  const snapshot = countTarget.value?.assetSnapshot as Record<string, unknown> | undefined
  const assetTag = String(snapshot?.assetTag ?? '').trim()
  if (assetTag) return assetTag
  const tags = snapshot?.tags
  const tagText = Array.isArray(tags) ? tags.map(value => String(value || '').trim()).filter(Boolean).join('、') : ''
  return tagText || '-'
}
function employeeCountFieldValue(field: EmployeeFieldKey): string {
  if (field === 'note') return countForm.note
  if (field === 'image') return countForm.photo
  if (field === 'assetCode') return employeeCountAssetValue('assetCode')
  if (field === 'extendedInfo') return employeeCountExtendedInfo()
  const value = (countForm.fields as Record<string, string>)[field]
  return value === undefined || value === null ? '' : String(value)
}
function canAddGain(): boolean { return !isEmployeeCount() || taskSetting('allowEmployeeAdd') }
function scanMatches(item: StocktakeItem, code: string): boolean {
  return matchesAssetScan(item, code)
}
function openScannedAsset(): void {
  const code = extractScannedAssetCode(scanCode.value)
  scanCode.value = code
  const matches = detail.value?.items?.filter(candidate => scanMatches(candidate, code)) || []
  if (matches.length > 1) { ElMessage.warning('扫码内容匹配多项资产，请检查资产编码'); return }
  const item = matches[0]
  if (!item) { ElMessage.warning('未找到匹配的盘点资产，请检查扫码内容'); return }
  openCount(item)
}
async function scanMobileAsset(): Promise<void> {
  if (scanBusy.value) return
  scanBusy.value = true
  try {
    const value = await scanWithFeishu()
    if (!value) { ElMessage.info('飞书没有返回扫码内容'); return }
    scanCode.value = extractScannedAssetCode(value)
    openScannedAsset()
  } catch (error) {
    if (isFeishuScanCancelled(error)) return
    ElMessage.warning(error instanceof FeishuScanUnavailableError ? '请在飞书客户端中使用扫一扫'
      : error instanceof FeishuScanConfigurationError ? '飞书扫码服务未配置完成，请联系管理员' : '扫码失败，请重试')
  } finally { scanBusy.value = false }
}
function toggleDetailFields(assetId: string): void {
  expandedDetailIds.value = expandedDetailIds.value.includes(assetId)
    ? expandedDetailIds.value.filter(id => id !== assetId) : [...expandedDetailIds.value, assetId]
}
function historicalImage(item: StocktakeItem | null): string {
  if (taskSetting('hideHistoricalImages')) return ''
  const snapshot = item?.assetSnapshot as Record<string, unknown> | undefined
  return String(snapshot?.image || '')
}
function snapshotField(item: StocktakeItem | null, field: string): string {
  const snapshot = item?.assetSnapshot as Record<string, unknown> | undefined
  return String(snapshot?.[field] ?? item?.[field] ?? '')
}
function countCorrectionFields(): Record<string, string> {
  const item = countTarget.value
  return Object.fromEntries(correctionFieldKeys.flatMap(field => {
    const value = countForm.fields[field].trim()
    if (!value) return []
    if (isEmployeeCount()) {
      if (!editableEmployeeCountFields.includes(field as EmployeeFieldKey)) return []
      return employeeFieldEditable(field as EmployeeFieldKey) ? [[field, value]] : []
    }
    return value === snapshotField(item, field).trim() ? [] : [[field, value]]
  }))
}

function openCreate(): void {
  const defaultAdministrator = currentStocktakeAdministrator.value
  editingId.value = ''
  organizationScopeSelection.value = []
  categoryScopeSelection.value = []
  locationScopeSelection.value = []
  Object.assign(createForm, {
    name: '', type: 'EMPLOYEE', manager: defaultAdministrator?.name || '', managerSubject: defaultAdministrator?.subject || '', reviewer: defaultAdministrator?.name || '', reviewerSubject: defaultAdministrator?.subject || '',
    plannedStart: new Date().toISOString().slice(0, 10), plannedEnd: '', scope: emptyScope(),
    allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false, employeeScanOnly: false,
    employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true, hideHistoricalImages: true, overwriteAssetImage: true,
    employeeFields: emptyEmployeeFields()
  })
  createStep.value = 1
  userSearchQuery.value = ''
  userSearchFocused.value = false
  userSearchComposing.value = false
  createOpen.value = true
  void loadStocktakeAdministrators()
  void loadStocktakeOrganization()
}

function openEdit(item: BusinessRecord): void {
  openCreate()
  editingId.value = item.id
  const scope = (item.scope && typeof item.scope === 'object' ? item.scope : {}) as unknown as Partial<StocktakeScope>
  const settings = recordValue(item.settings)
  const fields = recordValue(settings.employeeFields)
  const defaults = emptyEmployeeFields()
  const employeeFields = Object.fromEntries(employeeFieldDefinitions.map(([field]) => {
    const policy = recordValue(fields[field])
    return [field, {
      required: typeof policy.required === 'boolean' ? policy.required : defaults[field].required,
      editable: employeeFieldEditableFixed(field) ? false
        : typeof policy.editable === 'boolean' ? policy.editable : defaults[field].editable
    }]
  })) as Record<EmployeeFieldKey, EmployeeFieldPolicy>
  Object.assign(createForm, {
    name: String(item.name || ''), type: item.type === 'NORMAL' ? 'NORMAL' : 'EMPLOYEE',
    manager: String(item.manager || ''), managerSubject: String(item.managerSubject || ''),
    reviewer: String(item.reviewer || ''), reviewerSubject: String(item.reviewerSubject || ''),
    plannedStart: String(item.plannedStart || ''), plannedEnd: String(item.plannedEnd || ''),
    scope: { ...emptyScope(), ...scope },
    allowUnassignedEmployee: Boolean(settings.allowUnassignedEmployee), adminScanOnly: Boolean(settings.adminScanOnly),
    adminPhotoOnly: Boolean(settings.adminPhotoOnly), employeeScanOnly: Boolean(settings.employeeScanOnly),
    employeePhotoOnly: Boolean(settings.employeePhotoOnly), allowEmployeeAdd: Boolean(settings.allowEmployeeAdd),
    remindEmployee: Boolean(settings.remindEmployee), hideHistoricalImages: Boolean(settings.hideHistoricalImages),
    overwriteAssetImage: Boolean(settings.overwriteAssetImage), employeeFields
  })
  organizationScopeSelection.value = (scope.organizationScopes || []).map(value => value.type === 'company'
    ? `company:${value.companyUnionId || ''}`
    : `department:${(value.departmentUnionIds || [])[0] || ''}`).filter(value => !value.endsWith(':'))
  categoryScopeSelection.value = (scope.categoryScopes || [])
    .map(value => `category:${(value.categoryIds || [])[0] || ''}`).filter(value => !value.endsWith(':'))
  locationScopeSelection.value = (scope.locationScopes || [])
    .map(value => `location:${(value.locationIds || [])[0] || ''}`).filter(value => !value.endsWith(':'))
}

async function removeStocktake(item: BusinessRecord): Promise<void> {
  const confirmed = await ElMessageBox.confirm(`删除后不可恢复，确定删除“${item.name || item.id}”吗？`, '删除盘点单', {
    confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning'
  }).then(() => true).catch(() => false)
  if (!confirmed) return
  try {
    await deleteStocktake(item.id)
    ElMessage.success('盘点单已删除')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除盘点单失败')
  }
}

function nextCreateStep(): void {
  if (!createForm.name.trim() || !createForm.manager.trim() || !createForm.managerSubject || !createForm.reviewer.trim() || !createForm.reviewerSubject) {
    ElMessage.warning('请填写盘点名称，并从系统管理员中选择盘点管理员和审核人')
    return
  }
  createStep.value = 2
}

async function submitCreate(): Promise<void> {
  if (!createForm.name.trim() || !createForm.manager.trim() || !createForm.managerSubject || !createForm.reviewer.trim() || !createForm.reviewerSubject) {
    ElMessage.warning('请从系统管理员中选择盘点管理员和审核人')
    return
  }
  submitting.value = true
  try {
    const employeeFields = Object.fromEntries(employeeFieldDefinitions.map(([field]) => [field, {
      required: employeeFieldRequiredLocked(field) ? true : createForm.employeeFields[field].required,
      editable: employeeFieldEditableFixed(field) ? false : createForm.employeeFields[field].editable
    }])) as Record<EmployeeFieldKey, EmployeeFieldPolicy>
    const payload = {
      name: createForm.name.trim(), type: createForm.type, manager: createForm.manager.trim(), managerSubject: createForm.managerSubject,
      reviewer: createForm.reviewer.trim(), reviewerSubject: createForm.reviewerSubject, plannedStart: createForm.plannedStart, plannedEnd: createForm.plannedEnd,
      scope: createForm.scope,
      settings: {
        allowUnassignedEmployee: createForm.allowUnassignedEmployee, adminScanOnly: createForm.adminScanOnly,
        adminPhotoOnly: createForm.adminPhotoOnly, employeeScanOnly: createForm.employeeScanOnly,
        employeePhotoOnly: createForm.employeePhotoOnly, allowEmployeeAdd: createForm.allowEmployeeAdd,
        remindEmployee: createForm.remindEmployee, hideHistoricalImages: createForm.hideHistoricalImages,
        overwriteAssetImage: createForm.overwriteAssetImage,
        employeeFields
      }
    }
    if (editingId.value) {
      await updateStocktakeDetail(editingId.value, payload)
      editingId.value = ''
      createOpen.value = false
      ElMessage.success('盘点单已更新')
    } else {
      const created = await createStocktake(payload)
      createOpen.value = false
      openDetail(created)
      ElMessage.success(`盘点任务已创建，共纳入 ${created.total || 0} 项资产`)
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '创建盘点任务失败')
  } finally {
    submitting.value = false
  }
}

function resetCountForm(item?: StocktakeItem): void {
  employeeOwnership.value = 'MINE'
  Object.assign(countForm, {
    result: item?.result === 'PENDING' || !item ? (gainMode.value ? 'GAIN' : 'FOUND') : item.result as typeof countForm.result,
    note: item?.note || '', photo: '', scanCode: scanCode.value,
    fields: {
      location: snapshotField(item || null, 'location'),
      condition: String((item?.assetSnapshot as Record<string, unknown> | undefined)?.condition || ''),
      note: '', name: snapshotField(item || null, 'name'), category: snapshotField(item || null, 'category'),
      company: snapshotField(item || null, 'company'), department: snapshotField(item || null, 'department'),
      ownerCompany: snapshotField(item || null, 'ownerCompany'), custodian: snapshotField(item || null, 'custodian'),
      brand: snapshotField(item || null, 'brand'), model: snapshotField(item || null, 'model'),
      sn: snapshotField(item || null, 'sn'), assetTag: snapshotField(item || null, 'assetTag')
    }
  })
}

function openCount(item: StocktakeItem): void {
  if (requiresScan() && !scanMatches(item, scanCode.value)) { ElMessage.warning('此任务仅支持扫码盘点，请先扫描该资产'); return }
  gainMode.value = Boolean(item.createdAsGain)
  countTarget.value = item
  resetCountForm(item)
  countOpen.value = true
}

async function submitEmployeeCount(result: 'FOUND' | 'SUSPECT' | 'LOSS'): Promise<void> {
  countForm.result = result
  await submitCount()
}

function openCountAs(item: StocktakeItem, result: 'FOUND' | 'SUSPECT' | 'LOSS'): void {
  openCount(item)
  if (countOpen.value) countForm.result = result
}

function openGain(): void {
  gainMode.value = true
  countTarget.value = null
  resetCountForm()
  countOpen.value = true
}

function readPhoto(event: Event): void {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  if (!['image/png', 'image/jpeg'].includes(file.type) || file.size > 500_000) {
    ElMessage.warning('请上传 500KB 以内的 PNG 或 JPEG 图片')
    input.value = ''
    return
  }
  const reader = new FileReader()
  reader.onload = () => { countForm.photo = String(reader.result || '') }
  reader.readAsDataURL(file)
}

async function submitCount(): Promise<void> {
  if (!detail.value || (!countTarget.value && !gainMode.value)) return
  if ((countForm.result === 'SUSPECT' || countForm.result === 'LOSS') && !countForm.note.trim()) {
    ElMessage.warning('存疑或盘亏必须填写说明')
    return
  }
  if (requiresPhoto() && !countForm.photo) { ElMessage.warning('此任务要求上传资产图片'); return }
  const requiredEmployeeFields = employeeFieldDefinitions.map(([field]) =>
    [field, employeeCountFieldValue(field)] as [EmployeeFieldKey, string])
  const missingEmployeeField = requiredEmployeeFields.find(([field, value]) => employeeFieldRequired(field) && !value.trim())
  if (missingEmployeeField) {
    ElMessage.warning(missingEmployeeField[0] === 'image' ? '请上传资产图片' : `请填写${employeeFieldLabels[missingEmployeeField[0]]}`)
    return
  }
  if (isGainForm.value && (!countForm.fields.name.trim() || !countForm.fields.category.trim() || !countForm.fields.location.trim())) {
    ElMessage.warning('盘盈资产需要填写名称、分类和位置')
    return
  }
  submitting.value = true
  try {
    const countedAssetId = countTarget.value?.assetId || ''
    const fields = isGainForm.value
      ? { name: countForm.fields.name, category: countForm.fields.category, location: countForm.fields.location, note: countForm.fields.note }
      : countCorrectionFields()
    const note = !isEmployeeCount() || employeeFieldEditable('note') ? countForm.note : ''
    if (gainMode.value) await addStocktakeGain(detail.value.id, { note, fields })
    else await countStocktakeAsset(detail.value.id, countTarget.value!.assetId, {
      result: countForm.result === 'GAIN' ? 'FOUND' : countForm.result,
      note, photo: countForm.photo || undefined, scanCode: countForm.scanCode, fields
    })
    if (countedAssetId) closeAssetDetailFor(countedAssetId)
    countOpen.value = false
    ElMessage.success(gainMode.value ? '盘盈资产已加入待审核列表' : '资产盘点结果已保存')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存盘点结果失败')
  } finally {
    submitting.value = false
  }
}

async function resolveException(item: StocktakeItem): Promise<void> {
  if (!detail.value) return
  const result = await ElMessageBox.prompt('请输入线下处理说明', '处理存疑', {
    confirmButtonText: '确认处理', cancelButtonText: '取消', inputValidator: value => Boolean(value?.trim()) || '处理说明不能为空'
  }).catch(() => null)
  if (!result) return
  try {
    await resolveStocktakeException(detail.value.id, item.assetId, result.value)
    closeAssetDetailFor(item.assetId)
    ElMessage.success('异常已标记为已处理')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '处理异常失败')
  }
}

async function review(item: StocktakeItem, decision: 'APPROVED' | 'REJECTED'): Promise<void> {
  if (!detail.value) return
  let reason = ''
  if (decision === 'REJECTED') {
    const result = await ElMessageBox.prompt('请输入驳回原因', '驳回盘点结果', {
      confirmButtonText: '驳回', cancelButtonText: '取消', inputValidator: value => Boolean(value?.trim()) || '驳回原因不能为空'
    }).catch(() => null)
    if (!result) return
    reason = result.value
  }
  try {
    await reviewStocktakeAsset(detail.value.id, item.assetId, decision, reason)
    closeAssetDetailFor(item.assetId)
    ElMessage.success(decision === 'APPROVED' ? '审核已通过' : '已驳回，待重新盘点')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '审核失败')
  }
}

async function reviewSelected(decision: 'APPROVED' | 'REJECTED' | 'PENDING'): Promise<void> {
  if (!detail.value || !selectedReviewIds.value.length) return
  let reason = ''
  if (decision === 'REJECTED') {
    const result = await ElMessageBox.prompt('请输入批量驳回原因', '批量驳回盘点结果', {
      confirmButtonText: '驳回', cancelButtonText: '取消', inputValidator: value => Boolean(value?.trim()) || '驳回原因不能为空'
    }).catch(() => null)
    if (!result) return
    reason = result.value
  }
  if (decision === 'PENDING') {
    const confirmed = await ElMessageBox.confirm(`确定取消选中的 ${selectedReviewIds.value.length} 项资产的审核状态吗？`, '取消审核', {
      confirmButtonText: '取消审核', cancelButtonText: '返回', type: 'warning'
    }).catch(() => null)
    if (!confirmed) return
  }
  submitting.value = true
  try {
    await reviewStocktakeAssets(detail.value.id, selectedReviewIds.value, decision, reason)
    selectedReviewIds.value = []
    ElMessage.success(decision === 'APPROVED' ? '已审核通过' : decision === 'REJECTED' ? '已审核驳回' : '已取消审核')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '审核失败')
  } finally {
    submitting.value = false
  }
}

function cancelLoss(item: StocktakeItem): void { openCountAs(item, 'FOUND') }

async function submitEmployeeResult(): Promise<void> {
  if (!detail.value) return
  const pending = (detail.value.items || []).filter(item => item.result === 'PENDING').length
  if (pending) { ElMessage.warning(`还有 ${pending} 项资产未盘点，无法提交`); return }
  try {
    await submitEmployeeStocktake(detail.value.id)
    ElMessage.success('盘点结果已提交，等待管理员审核')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '提交盘点结果失败')
  }
}

async function complete(): Promise<void> {
  if (!detail.value) return
  const confirmed = await ElMessageBox.confirm('整单完成会把仍未盘点的资产自动标记为盘亏，并进入审核/盈亏处理。', '提交盘点结果', {
    confirmButtonText: '确认完成', cancelButtonText: '取消', type: 'warning'
  }).then(() => true).catch(() => false)
  if (!confirmed) return
  try {
    await completeStocktake(detail.value.id)
    ElMessage.success('盘点结果已提交')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '提交盘点结果失败')
  }
}

async function settle(): Promise<void> {
  if (!detail.value) return
  const confirmed = await ElMessageBox.confirm('确认后盘盈会新增资产，盘亏会从资产台账中减少，且不能撤销。', '确认盈亏处理', {
    confirmButtonText: '确认处理', cancelButtonText: '取消', type: 'warning'
  }).then(() => true).catch(() => false)
  if (!confirmed) return
  try {
    await settleStocktake(detail.value.id)
    ElMessage.success('盈亏处理已完成')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '盈亏处理失败')
  }
}

async function withdraw(item: BusinessRecord): Promise<void> {
  const confirmed = await ElMessageBox.confirm(`确定撤回“${item.name || item.id}”吗？`, '撤回盘点任务', {
    confirmButtonText: '确定撤回', cancelButtonText: '取消', type: 'warning'
  }).then(() => true).catch(() => false)
  if (!confirmed) return
  try {
    await withdrawStocktake(item.id)
    ElMessage.success('盘点任务已撤回')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '撤回盘点任务失败')
  }
}

function showStocktakeScope(item: BusinessRecord): void {
  const summary = String(item.scopeSummary || '').trim()
  const scope = scopeLabel(item.scope)
  void ElMessageBox.alert(summary || scope || '全部资产', `盘点范围 · ${item.name || item.id}`, {
    confirmButtonText: '知道了'
  })
}

function csvCell(value: unknown): string {
  const text = String(value ?? '')
  return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
}

function downloadStocktakeReport(item: BusinessRecord): void {
  const rows = (item.items || []).map(row => [
    item.id, item.name || '', stocktakeDetailCell(row, 'assetCode'), stocktakeDetailCell(row, 'name'),
    stocktakeDetailCell(row, 'category'), stocktakeDetailCell(row, 'owner'), stocktakeDetailCell(row, 'department'),
    stocktakeDetailCell(row, 'location'), labelResult(row.result), reviewLabel(row.reviewStatus),
    stocktakeDetailCell(row, 'counter'), formatStocktakeDateTime(row.countedAt),
    stocktakeDetailCell(row, 'reviewer'), formatStocktakeDateTime(row.reviewedAt), row.note || ''
  ])
  const header = ['盘点单号', '盘点单名称', '资产编码', '资产名称', '资产分类', '使用人', '部门', '所在位置',
    '盘点结果', '审核状态', '盘点人', '盘点时间', '审核人', '审核时间', '盘点备注']
  const csv = '\ufeff' + [header, ...rows].map(line => line.map(csvCell).join(',')).join('\r\n')
  const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }))
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = `${String(item.name || item.id).replace(/[\\/:*?"<>|]/g, '_')}-盘点报告.csv`
  anchor.click()
  URL.revokeObjectURL(url)
}

onMounted(() => void load())
</script>

<template>
  <section class="stocktake-view" :class="{ 'stocktake-view--mobile': props.mobile }">
    <section v-if="isEmployeeWorkspace" class="stocktake-employee-page">
      <header class="stocktake-employee-header"><div><h2>自助盘点</h2></div><span class="panel-subtitle">仅显示分配给您的待盘资产</span></header>
      <nav class="stocktake-employee-tabs" aria-label="自助盘点状态">
        <button type="button" :class="{ active: employeeTaskTab === 'PENDING' }" @click="employeeTaskTab = 'PENDING'">盘点中 <span>{{ employeeOpenTasks.length }}</span></button>
        <button type="button" :class="{ active: employeeTaskTab === 'SUBMITTED' }" @click="employeeTaskTab = 'SUBMITTED'">已提交 <span>{{ employeeSubmittedTasks.length }}</span></button>
      </nav>
      <div v-loading="state.loading" class="stocktake-employee-task-list">
        <section v-for="task in employeeVisibleTasks" :key="task.id" class="stocktake-employee-task">
          <header class="stocktake-employee-task-header">
            <div class="stocktake-employee-task-heading"><h3>{{ task.name || '未命名盘点任务' }}</h3><p>创建时间：{{ formatStocktakeDateTime(stocktakeCreatedAt(task)) }}</p></div>
            <div class="stocktake-employee-task-summary">{{ employeeTaskAssetSummary(task) }}</div>
            <div class="stocktake-employee-task-actions"><span v-if="employeeTaskTab === 'PENDING'">待盘 {{ employeeTaskPendingItems(task).length }} / {{ employeeTaskItems(task).length }}</span><span v-else>提交时间：{{ formatStocktakeDateTime(employeeTaskSubmittedAt(task)) }}</span><button v-if="employeeTaskCanSubmit(task)" class="btn primary" type="button" @click="submitEmployeeTask(task)">提交盘点结果</button><span v-else-if="employeeTaskTab === 'SUBMITTED'" class="tag success">已提交</span><button class="stocktake-employee-expand" type="button" :aria-expanded="isEmployeeTaskExpanded(task.id)" @click="toggleEmployeeTask(task.id)"><span>{{ isEmployeeTaskExpanded(task.id) ? '收起详情' : '展开详情' }}</span><el-icon><ArrowDown /></el-icon></button></div>
          </header>
          <div v-if="isEmployeeTaskExpanded(task.id) && employeeTaskItems(task).length" class="stocktake-employee-asset-grid">
            <article v-for="item in employeeTaskItems(task)" :key="item.assetId" class="stocktake-employee-asset-card">
              <div class="stocktake-employee-asset-main">
                <img v-if="employeeAssetImage(task, item)" class="stocktake-employee-asset-image" :src="employeeAssetImage(task, item)" :alt="employeeAssetValue(item, 'name')">
                <div v-else class="stocktake-employee-asset-placeholder">资产</div>
                <div class="stocktake-employee-asset-info"><div class="stocktake-employee-asset-title"><h4>{{ employeeAssetValue(item, 'name') }}</h4><span class="tag" :class="resultClass(item.result)">{{ employeeAssetResultLabel(item) }}</span></div><dl><div><dt>资产编码</dt><dd class="mono">{{ employeeAssetValue(item, 'assetCode') }}</dd></div><div><dt>品牌/型号</dt><dd>{{ employeeAssetBrandModel(item) }}</dd></div><div><dt>资产分类</dt><dd>{{ employeeAssetValue(item, 'category') }}</dd></div><div><dt>所在位置</dt><dd>{{ employeeAssetValue(item, 'location') }}</dd></div></dl></div>
              </div>
              <footer><button v-if="can('asset:stocktake:count') && isEditable(task.progress) && (item.result === 'PENDING' || item.reviewStatus === 'REJECTED')" class="btn primary" type="button" @click="openEmployeeCount(task, item)">{{ item.reviewStatus === 'REJECTED' ? '重盘' : '盘点' }}</button></footer>
            </article>
          </div>
          <div v-else-if="isEmployeeTaskExpanded(task.id) && employeeTaskTab === 'PENDING'" class="stocktake-employee-task-complete">您已完成该任务下的全部资产盘点，请提交盘点结果。</div>
          <div v-else-if="isEmployeeTaskExpanded(task.id)" class="stocktake-employee-submitted-summary">已提交 {{ employeeTaskItems(task).length }} 项资产，等待管理员审核。</div>
        </section>
        <div v-if="!employeeVisibleTasks.length" class="stocktake-empty">{{ employeeTaskTab === 'PENDING' ? '当前没有需要盘点的资产。' : '暂无已提交的盘点记录。' }}</div>
      </div>
    </section>

    <section v-else class="panel stocktake-panel">
      <div class="toolbar stocktake-toolbar stocktake-create-only-toolbar">
        <div class="stocktake-toolbar-actions"><button v-if="can('asset:stocktake:create') && !props.mobile" class="btn primary" type="button" @click="openCreate">新建盘点</button></div>
      </div>
      <div v-if="props.mobile" class="stocktake-mobile-list-toolbar">
        <label class="stocktake-mobile-search"><el-icon><Search /></el-icon><input v-model="mobileTaskQuery" type="text" inputmode="search" autocomplete="off" placeholder="搜索盘点单号或名称"></label>
      </div>
      <nav v-if="props.mobile" class="stocktake-mobile-task-tabs" role="tablist" aria-label="盘点状态">
        <button type="button" role="tab" :aria-selected="mobileTaskTab === 'OPEN'" :class="{ active: mobileTaskTab === 'OPEN' }" @click="mobileTaskTab = 'OPEN'">进行中 <span>{{ mobileOpenTaskCount }}</span></button>
        <button type="button" role="tab" :aria-selected="mobileTaskTab === 'DONE'" :class="{ active: mobileTaskTab === 'DONE' }" @click="mobileTaskTab = 'DONE'">已完成 <span>{{ mobileDoneTaskCount }}</span></button>
      </nav>
      <div v-loading="state.loading" class="asset-table-shell stocktake-table-shell">
        <div v-if="!props.mobile" class="asset-table-actions stocktake-table-actions">
          <button class="link" type="button" @click="openStocktakeAdvanced('search')">高级搜索</button>
          <el-tooltip content="列表设置" placement="top"><button class="list-settings-button" type="button" aria-label="列表设置" @click="openStocktakeAdvanced('columns')"><el-icon><Setting /></el-icon></button></el-tooltip>
        </div>
        <div class="asset-table-scroll stocktake-table-scroll">
          <table v-resizable-columns="'assets:stocktake:custom-v1'" class="asset-list-table stocktake-list-table" :style="props.mobile ? undefined : { minWidth: `${stocktakeTableMinWidth}px` }">
            <thead><tr><th class="stocktake-select-cell"><input type="checkbox" aria-label="全选盘点单" :checked="allVisibleTasksSelected" :disabled="!visibleTaskRows.length" @change="toggleAllVisibleTasks(($event.target as HTMLInputElement).checked)"></th><th v-for="column in displayedStocktakeColumns" :key="column.key" :data-column-key="column.key" :style="{ width: `${column.width}px` }">{{ column.label }}</th></tr></thead>
            <tbody>
              <tr v-for="item in visibleTaskRows" :key="item.id">
                <td class="stocktake-select-cell"><input type="checkbox" :aria-label="`选择${item.id}`" :checked="selectedTaskIds.includes(item.id)" @change="toggleTaskSelection(item.id, ($event.target as HTMLInputElement).checked)"></td>
                <td v-for="column in displayedStocktakeColumns" :key="column.key" :data-column-key="column.key" :data-label="column.label">
                  <button v-if="column.key === 'order'" class="link stocktake-order-link" type="button" @click="openDetail(item)">{{ item.id }}</button>
                  <span v-else-if="column.key === 'status'" class="tag" :class="stocktakeProgressClass(labelProgress(stocktakeProgress(item)))">{{ labelProgress(stocktakeProgress(item)) }}</span>
                  <button v-else-if="column.key === 'name'" class="link stocktake-name-link" type="button" @click="openDetail(item)">{{ item.name || '-' }}</button>
                  <span v-else-if="column.key === 'type'">{{ stocktakeType(item) }}</span>
                  <span v-else-if="column.key === 'manager'">{{ item.manager || item.owner || '-' }}</span>
                  <span v-else-if="column.key === 'reviewer'">{{ item.reviewer || '-' }}</span>
                  <span v-else-if="column.key === 'plannedAt'">{{ stocktakePlanAt(item) }}</span>
                  <span v-else-if="column.key === 'creator'">{{ stocktakeCreator(item) }}</span>
                  <span v-else-if="column.key === 'createdAt'">{{ formatStocktakeDateTime(stocktakeCreatedAt(item)) }}</span>
                  <div v-else class="stocktake-row-actions">
                    <template v-if="props.mobile">
                      <button class="link" type="button" @click="openDetail(item)">查看</button>
                      <button v-if="item.progress === '待盈亏处理' || item.settlementStatus === 'APPLIED'" class="link" type="button" @click="openDetail(item, 'settlement')">盈亏处理</button>
                      <button v-if="can('asset:stocktake:update') && isEditable(item.progress)" class="link danger-link" type="button" @click="withdraw(item)">撤回</button>
                    </template>
                    <button v-if="!props.mobile && can('asset:stocktake:update') && isEditable(item.progress)" class="link stocktake-row-edit" type="button" @click="openEdit(item)">编辑</button>
                    <el-dropdown v-if="!props.mobile" trigger="click">
                      <button class="link stocktake-row-more" type="button" aria-label="盘点单操作">...<el-icon><ArrowDown /></el-icon></button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item v-if="can('asset:stocktake:update') && isEditable(item.progress)" @click="removeStocktake(item)">删除</el-dropdown-item>
                        <el-dropdown-item @click="showStocktakeScope(item)">盘点范围</el-dropdown-item>
                        <el-dropdown-item v-if="item.progress === '待盈亏处理' || item.settlementStatus === 'APPLIED'" @click="openDetail(item, 'settlement')">盈亏处理</el-dropdown-item>
                        <el-dropdown-item @click="downloadStocktakeReport(item)">下载盘点报告</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                  </div>
                </td>
              </tr>
              <tr v-if="!visibleTaskRows.length" class="empty-row"><td :colspan="displayedStocktakeColumns.length + 1">{{ props.mobile ? (mobileTaskQuery.trim() ? '未找到匹配的盘点任务。' : mobileTaskTab === 'OPEN' ? '当前没有进行中的盘点任务。' : '暂无已完成的盘点任务。') : '当前筛选条件下没有盘点任务。' }}</td></tr>
            </tbody>
          </table>
        </div>
      </div>
      <Teleport to="body" :disabled="!props.mobile">
        <div v-if="props.mobile && can('asset:stocktake:create')" class="stocktake-mobile-create-bar">
          <button class="btn primary" type="button" @click="openCreate">新建盘点</button>
        </div>
      </Teleport>
    </section>

    <el-drawer v-model="advancedOpen" class="asset-advanced-search-drawer stocktake-advanced-drawer" :class="{ 'stocktake-mobile-layer': props.mobile }" :size="props.mobile ? '100%' : 'min(520px, 94vw)'" :show-close="false" append-to-body>
      <template #header="{ close, titleId, titleClass }"><div class="asset-advanced-drawer-title"><h2 :id="titleId" :class="titleClass">列表操作</h2></div><button class="asset-advanced-drawer-close" type="button" aria-label="关闭" @click="close">×</button></template>
      <form class="advanced-search-form" @submit.prevent="applyStocktakeAdvanced">
        <div class="advanced-search-tabs"><button type="button" :class="{ active: advancedTab === 'search' }" @click="openStocktakeAdvanced('search')">高级搜索</button><button type="button" :class="{ active: advancedTab === 'columns' }" @click="advancedTab = 'columns'">自定义列</button></div>
        <template v-if="advancedTab === 'search'">
          <div class="advanced-filter-section stocktake-advanced-fields">
            <label class="advanced-filter-field"><span>盘点单号</span><input v-model="stocktakeAdvancedDraft.order" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点状态</span><el-select v-model="stocktakeAdvancedDraft.progress" class="advanced-filter-default-select" aria-label="盘点状态" clearable placeholder="盘点状态"><el-option v-for="status in stocktakeProgresses" :key="status" :label="status" :value="status" /></el-select></label>
            <label class="advanced-filter-field"><span>盘点单名称</span><input v-model="stocktakeAdvancedDraft.name" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点类型</span><input v-model="stocktakeAdvancedDraft.type" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>创建时间</span><el-date-picker v-model="stocktakeAdvancedDraft.createdRange" :popper-class="props.mobile ? 'stocktake-mobile-date-popper' : undefined" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" range-separator="→" style="width: 100%" /></label>
          </div>
          <div class="advanced-search-actions"><button class="btn primary" type="submit">查询</button><button class="btn" type="button" @click="resetStocktakeAdvanced">重置</button></div>
        </template>
        <template v-else>
          <section class="stocktake-column-section">
            <div class="stocktake-column-section-title"><h3>单据字段</h3><button type="button" @click="resetStocktakeColumns">重置</button></div>
            <div class="custom-column-toolbar"><label><input type="checkbox" aria-label="全选单据字段" :checked="stocktakeColumnsAllSelected" :indeterminate.prop="visibleStocktakeColumns.length > 0 && !stocktakeColumnsAllSelected" @change="setAllStocktakeColumns(($event.target as HTMLInputElement).checked)"> 全选</label><span>({{ visibleStocktakeColumns.length }}/{{ stocktakeColumnKeys.length }})</span></div>
            <div class="custom-column-list"><label v-for="column in stocktakeColumns" :key="column.key"><input type="checkbox" :checked="visibleStocktakeColumns.includes(column.key)" :disabled="column.required" @change="setStocktakeColumn(column.key, ($event.target as HTMLInputElement).checked)"> {{ column.label }}</label></div>
          </section>
        </template>
      </form>
    </el-drawer>

    <el-drawer v-model="detailAdvancedOpen" class="asset-advanced-search-drawer stocktake-detail-advanced-drawer" :class="{ 'stocktake-mobile-layer': props.mobile }" :size="props.mobile ? '100%' : 'min(520px, 94vw)'" :show-close="false" append-to-body>
      <template #header="{ close, titleId, titleClass }"><div class="asset-advanced-drawer-title"><h2 :id="titleId" :class="titleClass">列表操作</h2></div><button class="asset-advanced-drawer-close" type="button" aria-label="关闭" @click="close">×</button></template>
      <form class="advanced-search-form" @submit.prevent="applyDetailAdvancedSearch">
        <div class="advanced-search-tabs"><button type="button" :class="{ active: detailAdvancedTab === 'search' }" @click="openDetailAdvanced('search')">高级搜索</button><button type="button" :class="{ active: detailAdvancedTab === 'columns' }" @click="detailAdvancedTab = 'columns'">自定义列</button></div>
        <template v-if="detailAdvancedTab === 'search'">
          <div class="advanced-filter-section stocktake-detail-advanced-fields">
            <label class="advanced-filter-field"><span>资产编码</span><input v-model="detailAdvancedDraft.assetCode" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点状态</span><el-select v-model="detailAdvancedDraft.result" class="advanced-filter-default-select" clearable placeholder="盘点状态"><el-option label="未盘" value="PENDING" /><el-option label="正常" value="FOUND" /><el-option label="存疑" value="SUSPECT" /><el-option label="盘亏" value="LOSS" /><el-option label="盘盈" value="GAIN" /></el-select></label>
            <label class="advanced-filter-field"><span>是否变更</span><el-select v-model="detailAdvancedDraft.changed" class="advanced-filter-default-select" clearable placeholder="是否变更"><el-option label="有变更" value="CHANGED" /><el-option label="无变更" value="UNCHANGED" /></el-select></label>
            <label class="advanced-filter-field"><span>盘点方式</span><el-select v-model="detailAdvancedDraft.method" class="advanced-filter-default-select" clearable placeholder="盘点方式"><el-option v-for="option in stocktakeDetailAdvancedOptions.methods" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>盘点人</span><input v-model="detailAdvancedDraft.counter" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点开始时间</span><el-date-picker v-model="detailAdvancedDraft.countedStart" type="date" value-format="YYYY-MM-DD" placeholder="盘点开始时间" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>盘点结束时间</span><el-date-picker v-model="detailAdvancedDraft.countedEnd" type="date" value-format="YYYY-MM-DD" placeholder="盘点结束时间" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>审核人</span><input v-model="detailAdvancedDraft.reviewer" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>审核开始时间</span><el-date-picker v-model="detailAdvancedDraft.reviewedStart" type="date" value-format="YYYY-MM-DD" placeholder="审核开始时间" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>审核结束时间</span><el-date-picker v-model="detailAdvancedDraft.reviewedEnd" type="date" value-format="YYYY-MM-DD" placeholder="审核结束时间" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>员工确认标签</span><el-select v-model="detailAdvancedDraft.employeeConfirmation" class="advanced-filter-default-select" clearable placeholder="员工确认标签"><el-option label="已确认" value="已确认" /><el-option label="未确认" value="未确认" /></el-select></label>
            <label class="advanced-filter-field"><span>使用公司</span><el-select v-model="detailAdvancedDraft.company" class="advanced-filter-default-select" clearable filterable placeholder="使用公司"><el-option v-for="option in stocktakeDetailAdvancedOptions.companies" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>部门</span><el-select v-model="detailAdvancedDraft.department" class="advanced-filter-default-select" clearable filterable placeholder="使用部门"><el-option v-for="option in stocktakeDetailAdvancedOptions.departments" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>使用人</span><input v-model="detailAdvancedDraft.owner" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>资产状态</span><el-select v-model="detailAdvancedDraft.assetStatus" class="advanced-filter-default-select" clearable placeholder="资产状态"><el-option v-for="option in stocktakeDetailAdvancedOptions.assetStatuses" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>领用/借用开始日期</span><el-date-picker v-model="detailAdvancedDraft.receiveBorrowStart" type="date" value-format="YYYY-MM-DD" placeholder="领用/借用开始日期" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>领用/借用结束日期</span><el-date-picker v-model="detailAdvancedDraft.receiveBorrowEnd" type="date" value-format="YYYY-MM-DD" placeholder="领用/借用结束日期" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>设备序列号</span><input v-model="detailAdvancedDraft.sn" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>资产分类</span><el-select v-model="detailAdvancedDraft.category" class="advanced-filter-default-select" clearable filterable placeholder="资产分类"><el-option v-for="option in stocktakeDetailAdvancedOptions.categories" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>资产名称</span><input v-model="detailAdvancedDraft.name" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>品牌</span><input v-model="detailAdvancedDraft.brand" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>型号</span><input v-model="detailAdvancedDraft.model" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>所在位置</span><el-select v-model="detailAdvancedDraft.location" class="advanced-filter-default-select" clearable filterable placeholder="所在位置"><el-option v-for="option in stocktakeDetailAdvancedOptions.locations" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>管理员</span><el-select v-model="detailAdvancedDraft.custodian" class="advanced-filter-default-select" clearable filterable placeholder="管理员"><el-option v-for="option in stocktakeDetailAdvancedOptions.administrators" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>购置方式</span><el-select v-model="detailAdvancedDraft.purchaseMethod" class="advanced-filter-default-select" clearable placeholder="购置方式"><el-option v-for="option in stocktakeDetailAdvancedOptions.purchaseMethods" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>所属/承租公司</span><el-select v-model="detailAdvancedDraft.ownerCompany" class="advanced-filter-default-select" clearable filterable placeholder="所属/承租公司"><el-option v-for="option in stocktakeDetailAdvancedOptions.ownerCompanies" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>购置/起租开始日期</span><el-date-picker v-model="detailAdvancedDraft.purchaseStart" type="date" value-format="YYYY-MM-DD" placeholder="购置/起租开始日期" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>购置/起租结束日期</span><el-date-picker v-model="detailAdvancedDraft.purchaseEnd" type="date" value-format="YYYY-MM-DD" placeholder="购置/起租结束日期" style="width: 100%" /></label>
            <label class="advanced-filter-field"><span>资产状况</span><el-select v-model="detailAdvancedDraft.condition" class="advanced-filter-default-select" clearable placeholder="资产状况"><el-option v-for="option in stocktakeDetailAdvancedOptions.conditions" :key="option" :label="option" :value="option" /></el-select></label>
            <label class="advanced-filter-field"><span>公用领用</span><el-select v-model="detailAdvancedDraft.publicReceive" class="advanced-filter-default-select" clearable placeholder="公用领用"><el-option label="公用" value="PUBLIC" /><el-option label="非公用" value="PRIVATE" /></el-select></label>
          </div>
          <div class="advanced-search-actions"><button class="btn primary" type="submit">查询</button><button class="btn" type="button" @click="resetDetailAdvancedSearch">重置</button></div>
        </template>
        <template v-else>
          <section class="stocktake-column-section">
            <div class="stocktake-column-section-title"><h3>单据字段</h3><button type="button" @click="resetStocktakeDetailColumns">重置</button></div>
            <div class="custom-column-toolbar"><label><input type="checkbox" aria-label="全选盘点资产字段" :checked="stocktakeDetailColumnsAllSelected" :indeterminate.prop="visibleStocktakeDetailColumns.length > 0 && !stocktakeDetailColumnsAllSelected" @change="setAllStocktakeDetailColumns(($event.target as HTMLInputElement).checked)"> 全选</label><span>({{ visibleStocktakeDetailColumns.length }}/{{ stocktakeDetailColumnKeys.length }})</span></div>
            <div class="custom-column-list"><label v-for="column in stocktakeDetailColumns" :key="column.key"><input type="checkbox" :checked="visibleStocktakeDetailColumns.includes(column.key)" :disabled="column.required" @change="setStocktakeDetailColumn(column.key, ($event.target as HTMLInputElement).checked)"> {{ column.label }}</label></div>
          </section>
        </template>
      </form>
    </el-drawer>

    <el-drawer v-if="!isEmployeeWorkspace" :model-value="Boolean(detail)" class="stocktake-detail-drawer" :class="{ 'stocktake-mobile-layer': props.mobile }" :size="props.mobile ? '100%' : 'min(1120px, 96vw)'" :show-close="!props.mobile" append-to-body @close="detailId = ''">
      <template #header>
        <div v-if="isEmployeeWorkspace"><span class="eyebrow">员工自助盘点</span><h2>{{ detail?.name }}</h2><div class="panel-subtitle">{{ detail?.scopeSummary || scopeLabel(detail?.scope) }} · {{ detail?.manager || detail?.owner }}</div></div>
        <div v-else class="stocktake-detail-drawer-title"><button class="stocktake-back-list" type="button" @click="detailId = ''">返回列表</button><h2>{{ detail?.name || '盘点单' }}</h2></div>
      </template>
      <template v-if="detail">
        <section v-if="!isEmployeeWorkspace" class="stocktake-detail-workbench-toolbar">
          <div class="stocktake-detail-filters">
            <div class="stocktake-filter-group"><span>盘点情况：</span><div class="stocktake-filter-options" role="group" aria-label="盘点情况"><button v-for="filter in detailResultFilters" :key="filter.value" type="button" :class="{ active: resultFilter === filter.value, 'all-active': filter.value === 'ALL' }" @click="selectDetailResultFilter(filter.value)">{{ filter.label }} {{ detailResultCount(filter.value) }}</button></div></div>
            <div class="stocktake-filter-group"><span>审核情况：</span><div class="stocktake-filter-options" role="group" aria-label="审核情况"><button v-for="filter in detailReviewFilters" :key="filter.value" type="button" :class="{ active: reviewFilter === filter.value, 'all-active': filter.value === 'ALL' }" @click="selectDetailReviewFilter(filter.value)">{{ filter.label }} {{ detailReviewCount(filter.value) }}</button></div></div>
          </div>
          <div class="stocktake-detail-actionbar">
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <el-dropdown v-if="can('asset:stocktake:update')" trigger="click">
              <button class="btn" type="button">审核<el-icon><ArrowDown /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item :disabled="!selectedReviewIds.length || submitting" @click="reviewSelected('APPROVED')">审核通过</el-dropdown-item><el-dropdown-item :disabled="!selectedReviewIds.length || submitting" @click="reviewSelected('REJECTED')">审核驳回</el-dropdown-item><el-dropdown-item :disabled="!selectedReviewIds.length || submitting" @click="reviewSelected('PENDING')">取消审核</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
            <el-dropdown v-if="can('asset:stocktake:count') && canAddGain() && isEditable(detail.progress)" trigger="click">
              <button class="btn" type="button">编辑<el-icon><ArrowDown /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item @click="openGain">新增盘盈</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
            <button v-if="detail.type === 'EMPLOYEE'" class="btn" type="button" @click="detailTab = 'employees'">员工盘点查询</button>
            <button class="btn" type="button" @click="detailTab = 'exceptions'">异常情况</button>
            <el-dropdown trigger="click">
              <button class="stocktake-more-button" type="button" aria-label="更多操作"><el-icon><MoreFilled /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item @click="detailTab = 'items'">盘点资产清单</el-dropdown-item><el-dropdown-item v-if="detail.type === 'EMPLOYEE'" @click="detailTab = 'employees'">员工盘点查询</el-dropdown-item><el-dropdown-item @click="detailTab = 'exceptions'">异常处理</el-dropdown-item><el-dropdown-item v-if="detail.progress === '待盈亏处理' || detail.progress === '已完成' || detail.settlementStatus === 'APPLIED'" @click="detailTab = 'settlement'">盈亏处理</el-dropdown-item><el-dropdown-item v-if="can('asset:stocktake:update') && isEditable(detail.progress)" @click="withdraw(detail)">撤回盘点</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
            <button v-if="props.mobile && can('asset:stocktake:count') && isEditable(detail.progress)" class="btn" type="button" :disabled="scanBusy" @click="scanMobileAsset"><el-icon><FullScreen /></el-icon>{{ scanBusy ? '正在扫码' : '扫码盘点' }}</button>
            <el-input v-model="detailKeyword" class="stocktake-detail-search" clearable placeholder="模糊查询" :prefix-icon="Search" />
            <el-input v-if="requiresScan()" v-model="scanCode" class="stocktake-detail-scan" placeholder="扫描资产编码" @keyup.enter="openScannedAsset" />
          </div>
        </section>
        <div v-else class="stocktake-detail-toolbar">
          <div class="detail-grid">
            <div class="detail-item"><span class="detail-label">状态</span><strong class="detail-value">{{ labelProgress(detail.progress) }}</strong></div>
            <div class="detail-item"><span class="detail-label">已盘 / 总数</span><strong class="detail-value">{{ detail.checked || 0 }} / {{ detail.total || 0 }}</strong></div>
            <div class="detail-item"><span class="detail-label">差异</span><strong class="detail-value">{{ detail.diff || 0 }}</strong></div>
            <div class="detail-item"><span class="detail-label">待审核</span><strong class="detail-value">{{ detail.pendingReview || 0 }}</strong></div>
            <div class="detail-item"><span class="detail-label">异常</span><strong class="detail-value">{{ detail.exceptions || 0 }}</strong></div>
          </div>
          <div class="toolbar compact">
            <el-select v-model="resultFilter" style="width: 130px"><el-option label="全部结果" value="ALL" /><el-option label="未盘" value="PENDING" /><el-option label="正常" value="FOUND" /><el-option label="存疑" value="SUSPECT" /><el-option label="盘亏" value="LOSS" /><el-option label="盘盈" value="GAIN" /></el-select>
            <el-input v-if="requiresScan()" v-model="scanCode" placeholder="扫描资产编码" style="width: 180px" @keyup.enter="openScannedAsset" />
            <button v-if="can('asset:stocktake:update') && selectedReviewIds.length" class="btn" type="button" :disabled="submitting" @click="reviewSelected('APPROVED')">审核通过（{{ selectedReviewIds.length }}）</button>
            <button v-if="can('asset:stocktake:update') && selectedReviewIds.length" class="btn" type="button" :disabled="submitting" @click="reviewSelected('REJECTED')">审核驳回</button>
            <button v-if="can('asset:stocktake:count') && canAddGain() && isEditable(detail.progress)" class="btn" type="button" @click="openGain">新增盘盈</button>
            <button v-if="isEmployeeWorkspace && isEditable(detail.progress) && !detail.employeeSubmission" class="btn primary" type="button" @click="submitEmployeeResult">提交盘点结果</button>
            <span v-if="isEmployeeWorkspace && detail.employeeSubmission" class="tag success">已提交</span>
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <button v-if="can('asset:stocktake:update') && detail.progress === '待盈亏处理'" class="btn danger" type="button" @click="settle">进入盈亏处理</button>
          </div>
        </div>
        <div v-if="detailTab === 'items' || isEmployeeWorkspace" :class="isEmployeeWorkspace ? 'table-wrap stocktake-items' : 'asset-table-shell stocktake-detail-table-shell'">
          <div v-if="!isEmployeeWorkspace" class="asset-table-actions"><button class="link" type="button" @click="openDetailAdvanced('search')">高级搜索</button><el-tooltip content="列表设置" placement="top"><button class="list-settings-button" type="button" aria-label="列表设置" @click="openDetailAdvanced('columns')"><el-icon><Setting /></el-icon></button></el-tooltip></div>
          <div :class="isEmployeeWorkspace ? '' : 'asset-table-scroll'">
          <table v-if="isEmployeeWorkspace" class="stocktake-detail-list-table">
            <thead><tr><th class="stocktake-select-cell"><input type="checkbox" aria-label="全选可审核资产" :checked="allReviewableSelected" :disabled="!reviewableDetailItems.length" @change="toggleAllReviewable(($event.target as HTMLInputElement).checked)"></th><th>资产</th><th>归属</th><th>当前位置</th><th>盘点结果</th><th>审核</th><th>盘点时间</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="item in detailItems" :key="item.assetId">
                <td class="stocktake-select-cell"><el-checkbox v-if="isReviewableStocktakeItem(item)" v-model="selectedReviewIds" :label="item.assetId" aria-label="选择批量审核资产" /></td>
                <td><strong>{{ item.name }}</strong><div class="panel-subtitle mono">{{ item.assetCode || item.assetId }} · {{ item.category }}</div></td>
                <td>{{ item.owner || '未分配' }}<div class="panel-subtitle">{{ item.department || item.company || '-' }}</div></td>
                <td>{{ item.location || '-' }}</td>
                <td><span class="tag" :class="resultClass(item.result)">{{ labelResult(item.result) }}</span><div v-if="item.note" class="panel-subtitle">{{ item.note }}</div></td>
                <td><span class="tag" :class="item.reviewStatus === 'APPROVED' ? 'success' : item.reviewStatus === 'REJECTED' ? 'danger' : 'warning'">{{ reviewLabel(item.reviewStatus) }}</span></td>
                <td>{{ formatStocktakeDateTime(item.countedAt) }}</td>
                <td>
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress)" class="btn" type="button" @click="openCount(item)">{{ item.result === 'PENDING' || item.reviewStatus === 'REJECTED' ? '盘点' : '重盘' }}</button>
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result !== 'LOSS'" class="btn" type="button" @click="openCountAs(item, 'LOSS')">标记盘亏</button>
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result === 'LOSS'" class="btn" type="button" @click="cancelLoss(item)">取消盘亏</button>
                  <button v-if="isEmployeeWorkspace && isEditable(detail.progress) && item.result !== 'SUSPECT'" class="btn" type="button" @click="openCountAs(item, 'SUSPECT')">上报异常</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result === 'SUSPECT' && !item.exceptionResolved" class="btn" type="button" @click="resolveException(item)">处理异常</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'APPROVED')">通过</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'REJECTED')">驳回</button>
                </td>
              </tr>
              <tr v-if="!detailItems.length" class="empty-row"><td colspan="8">当前筛选条件下没有资产。</td></tr>
            </tbody>
          </table>
          <table v-else v-resizable-columns="'assets:stocktake:detail-v1'" class="asset-list-table stocktake-detail-list-table" :style="props.mobile ? undefined : { minWidth: `${stocktakeDetailTableMinWidth}px` }">
            <colgroup><col style="width: 38px"><col v-for="column in displayedStocktakeDetailColumns" :key="column.key" :style="{ width: `${column.width}px` }"><col style="width: 96px"></colgroup>
            <thead><tr><th class="stocktake-select-cell"><input type="checkbox" aria-label="全选可审核资产" :checked="allReviewableSelected" :disabled="!reviewableDetailItems.length" @change="toggleAllReviewable(($event.target as HTMLInputElement).checked)"></th><th v-for="column in displayedStocktakeDetailColumns" :key="column.key" :data-column-key="column.key">{{ column.label }}</th><th :class="{ 'stocktake-actions-sticky': !props.mobile }" style="width: 96px">操作</th></tr></thead>
            <tbody>
              <tr v-for="item in detailItems" :key="item.assetId" :class="{ 'stocktake-fields-expanded': expandedDetailIds.includes(item.assetId) }">
                <td class="stocktake-select-cell"><el-checkbox v-if="isReviewableStocktakeItem(item)" v-model="selectedReviewIds" :label="item.assetId" aria-label="选择批量审核资产" /></td>
                <td v-for="column in displayedStocktakeDetailColumns" :key="column.key" :data-column-key="column.key" :data-label="column.label">
                  <span v-if="column.key === 'result'" class="tag" :class="resultClass(item.result)">{{ stocktakeDetailCell(item, column.key) }}</span>
                  <span v-else-if="column.key === 'reviewStatus'" class="tag" :class="item.reviewStatus === 'APPROVED' ? 'success' : item.reviewStatus === 'REJECTED' ? 'danger' : 'warning'">{{ stocktakeDetailCell(item, column.key) }}</span>
                  <button v-else-if="column.key === 'assetCode'" class="link stocktake-asset-code-link" type="button" @click="openStocktakeAssetDetail(item)">{{ stocktakeDetailCell(item, column.key) }}</button>
                  <span v-else>{{ stocktakeDetailCell(item, column.key) }}</span>
                </td>
                <td class="stocktake-item-actions" :class="{ 'stocktake-actions-sticky': !props.mobile }">
                  <button v-if="props.mobile" class="btn" type="button" :aria-expanded="expandedDetailIds.includes(item.assetId)" @click="toggleDetailFields(item.assetId)">{{ expandedDetailIds.includes(item.assetId) ? '收起信息' : '完整信息' }}</button>
                  <template v-if="props.mobile">
                    <button v-if="can('asset:stocktake:count') && isEditable(detail.progress)" class="btn" type="button" @click="openCount(item)">{{ item.result === 'PENDING' || item.reviewStatus === 'REJECTED' ? '盘点' : '重盘' }}</button>
                    <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result !== 'LOSS'" class="btn" type="button" @click="openCountAs(item, 'LOSS')">标记盘亏</button>
                    <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result === 'LOSS'" class="btn" type="button" @click="cancelLoss(item)">取消盘亏</button>
                    <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result === 'SUSPECT' && !item.exceptionResolved" class="btn" type="button" @click="resolveException(item)">处理异常</button>
                    <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'APPROVED')">通过</button>
                    <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'REJECTED')">驳回</button>
                  </template>
                  <template v-else>
                    <button v-if="can('asset:stocktake:count') && isEditable(detail.progress)" class="link stocktake-count-action" type="button" @click="openStocktakeAssetDetail(item)">盘点</button>
                    <el-dropdown v-if="can('asset:stocktake:count') && isEditable(detail.progress)" trigger="click">
                      <button class="link stocktake-more-action" type="button" aria-label="更多操作">...</button>
                      <template #dropdown><el-dropdown-menu>
                        <el-dropdown-item @click="openCountAs(item, 'SUSPECT')">存疑</el-dropdown-item>
                        <el-dropdown-item @click="openStocktakeAssetDetail(item)">审核</el-dropdown-item>
                      </el-dropdown-menu></template>
                    </el-dropdown>
                  </template>
                </td>
              </tr>
              <tr v-if="!detailItems.length" class="empty-row"><td :colspan="displayedStocktakeDetailColumns.length + 2">当前筛选条件下没有资产。</td></tr>
            </tbody>
          </table>
          </div>
        </div>
        <div v-if="detailTab === 'employees' && !isEmployeeWorkspace" class="table-wrap stocktake-items">
          <table><thead><tr><th>使用人</th><th>部门</th><th>已盘 / 应盘</th><th>未盘</th><th>存疑</th><th>盘盈 / 盘亏</th><th>提交时间</th><th>操作</th></tr></thead><tbody>
            <tr v-for="person in employeeProgressRows" :key="person.subject"><td data-label="使用人"><strong>{{ person.name }}</strong></td><td data-label="部门">{{ person.department }}</td><td data-label="已盘 / 应盘">{{ person.counted }} / {{ person.total }}</td><td data-label="未盘">{{ person.pending }}</td><td data-label="存疑">{{ person.suspect }}</td><td data-label="盘盈 / 盘亏">{{ person.gain }} / {{ person.loss }}</td><td data-label="提交时间">{{ person.submittedAt ? formatStocktakeDateTime(person.submittedAt) : '未提交' }}</td><td data-label="操作"><button class="btn" type="button" @click="showEmployeeAssets(person.subject)">查看资产</button></td></tr>
            <tr v-if="!employeeProgressRows.length" class="empty-row"><td colspan="8">暂无使用人盘点记录。</td></tr>
          </tbody></table>
        </div>
        <div v-if="detailTab === 'exceptions' && !isEmployeeWorkspace" class="table-wrap stocktake-items">
          <table class="stocktake-exception-table"><thead><tr><th>资产</th><th>使用人</th><th>异常说明</th><th>上报时间</th><th>处理状态</th><th>操作</th></tr></thead><tbody>
            <tr v-for="item in exceptionItems" :key="item.assetId"><td data-label="资产"><strong>{{ item.name }}</strong><span class="panel-subtitle mono">{{ item.assetCode || item.assetId }}</span></td><td data-label="使用人">{{ item.owner || '未分配' }}</td><td data-label="异常说明">{{ item.note || '-' }}</td><td data-label="上报时间">{{ formatStocktakeDateTime(item.countedAt) }}</td><td data-label="处理状态"><span class="tag" :class="item.exceptionResolved ? 'success' : 'warning'">{{ item.exceptionResolved ? '已处理' : '待处理' }}</span><span v-if="item.exceptionNote" class="panel-subtitle">{{ item.exceptionNote }}</span></td><td data-label="操作"><button v-if="can('asset:stocktake:update') && !item.exceptionResolved && isEditable(detail.progress)" class="btn" type="button" @click="resolveException(item)">异常处理</button><button class="btn" type="button" @click="openCount(item)">查看资产</button></td></tr>
            <tr v-if="!exceptionItems.length" class="empty-row"><td colspan="6">没有待处理的异常。</td></tr>
          </tbody></table>
        </div>
        <section v-if="detailTab === 'settlement' && !isEmployeeWorkspace" class="stocktake-settlement">
          <div class="stocktake-settlement-summary"><div><span>盘盈</span><strong>{{ settlementItems.filter(item => item.result === 'GAIN').length }}</strong></div><div><span>盘亏</span><strong>{{ settlementItems.filter(item => item.result === 'LOSS').length }}</strong></div><div><span>待审核</span><strong>{{ detail.pendingReview || 0 }}</strong></div></div>
          <div class="table-wrap stocktake-items"><table><thead><tr><th>资产</th><th>盈亏结果</th><th>审核状态</th><th>处理状态</th></tr></thead><tbody><tr v-for="item in settlementItems" :key="item.assetId"><td data-label="资产"><strong>{{ item.name }}</strong><div class="panel-subtitle mono">{{ item.assetCode || item.assetId }}</div></td><td data-label="盈亏结果"><span class="tag" :class="resultClass(item.result)">{{ labelResult(item.result) }}</span></td><td data-label="审核状态">{{ reviewLabel(item.reviewStatus) }}</td><td data-label="处理状态">{{ item.settlementStatus || detail.settlementStatus || '待处理' }}</td></tr><tr v-if="!settlementItems.length" class="empty-row"><td colspan="4">当前没有盘盈或盘亏资产。</td></tr></tbody></table></div>
          <div v-if="can('asset:stocktake:update') && detail.progress === '待盈亏处理'" class="stocktake-settlement-actions"><span>所有结果审核通过后，确认执行盘盈入账和盘亏处置。</span><button class="btn danger" type="button" @click="settle">确认盈亏处理</button></div>
        </section>
      </template>
    </el-drawer>

    <el-dialog v-model="createOpen" class="stocktake-create-dialog" :class="{ 'stocktake-mobile-layer': props.mobile }" :title="isEditing ? '编辑盘点单' : '新增盘点单'" :width="props.mobile ? '100%' : 'min(960px, 96vw)'" append-to-body>
      <template v-if="createStep === 1">
        <section class="stocktake-form-section"><h3>基础信息</h3><el-form label-position="top" class="form-grid business-form"><el-form-item label="盘点名称" required><el-input v-model="createForm.name" maxlength="128" placeholder="请输入盘点名称" /></el-form-item><el-form-item label="盘点类型"><el-radio-group v-model="createForm.type" class="stocktake-type-radio"><el-radio value="EMPLOYEE">员工盘点</el-radio><el-radio value="NORMAL">普通盘点</el-radio></el-radio-group></el-form-item><el-form-item label="盘点管理员" required><el-select v-model="createForm.managerSubject" clearable filterable :loading="stocktakeAdministratorsLoading" placeholder="请选择系统管理员" @change="selectManagerSubject" @clear="clearManager"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.subject"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="审核人" required><el-select v-model="createForm.reviewerSubject" clearable filterable :loading="stocktakeAdministratorsLoading" placeholder="请选择系统管理员" @change="selectReviewerSubject" @clear="clearReviewer"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.subject"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="计划盘点日期"><el-date-picker v-model="plannedDateRange" class="stocktake-planned-date-range" :popper-class="props.mobile ? 'stocktake-mobile-date-popper' : undefined" type="daterange" value-format="YYYY-MM-DD" range-separator="→" start-placeholder="开始日期" end-placeholder="结束日期" style="width: 100%" /></el-form-item></el-form></section>
        <section class="stocktake-form-section"><div class="stocktake-section-heading"><h3>盘点范围</h3></div><el-form label-position="top" class="form-grid business-form"><el-form-item label="使用公司/部门" class="stocktake-organization-scope"><el-tree-select v-model="organizationScopeSelection" :data="stocktakeOrganizationOptions" node-key="value" multiple show-checkbox check-on-click-node filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" :loading="stocktakeOrganizationLoading" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateOrganizationScope" /><span v-if="stocktakeOrganizationError" class="stocktake-organization-error">{{ stocktakeOrganizationError }}</span></el-form-item><el-form-item label="所属/承租公司"><el-select v-model="createForm.scope.ownerCompanies" multiple filterable collapse-tags :max-collapse-tags="2" collapse-tags-tooltip placeholder="所属/承租公司" style="width: 100%"><el-option v-for="option in ownerCompanies" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产分类" class="stocktake-category-scope"><el-tree-select v-model="categoryScopeSelection" :data="stocktakeCategoryOptions" node-key="value" multiple show-checkbox check-on-click-node check-strictly filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateCategoryScope" /></el-form-item><el-form-item label="所在位置" class="stocktake-location-scope"><el-tree-select v-model="locationScopeSelection" :data="stocktakeLocationOptions" node-key="value" multiple show-checkbox check-on-click-node check-strictly filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateLocationScope" /></el-form-item><el-form-item label="管理员" class="stocktake-administrator-scope"><el-select v-model="createForm.scope.administrators" multiple filterable collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :loading="stocktakeAdministratorsLoading" placeholder="管理员" style="width: 100%"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.name"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="使用人" class="stocktake-user-scope">
              <div class="stocktake-user-picker">
                <div class="stocktake-user-search" :class="{ 'is-focused': userSearchFocused }" @click="focusUserSearchInput">
                  <span v-for="user in visibleScopeUsers" :key="user" class="stocktake-user-chip">
                    <span class="stocktake-user-chip-text">{{ user }}</span>
                    <button type="button" class="stocktake-user-chip-close" :aria-label="`移除${user}`" @click.stop="removeScopeUser(user)">×</button>
                  </span>
                  <span v-if="hiddenScopeUserCount" class="stocktake-user-chip stocktake-user-chip-more" :title="(createForm.scope.users || []).slice(USER_SCOPE_VISIBLE_LIMIT).join('、')">+{{ hiddenScopeUserCount }}</span>
                  <input ref="userSearchInput" v-model="userSearchQuery" class="stocktake-user-search-input" type="text" autocomplete="off" aria-label="搜索使用人" placeholder="输入姓名搜索" @keydown.enter="handleUserSearchEnter" @keydown.backspace="removeLastScopeUser" @compositionstart="userSearchComposing = true" @compositionend="userSearchComposing = false" @focus="userSearchFocused = true" @blur="handleUserSearchBlur">
                </div>
                <ul v-if="showUserSuggestions" class="stocktake-user-suggestions" role="listbox" aria-label="使用人候选">
                  <li v-for="user in userSuggestions" :key="user">
                    <button type="button" role="option" @mousedown.prevent @click="selectSuggestedUser(user)">
                      <span class="stocktake-user-suggestion-name">{{ user }}</span>
                      <span class="stocktake-user-suggestion-hint">选择</span>
                    </button>
                  </li>
                  <li v-if="!userSuggestions.length" class="stocktake-user-suggestion-empty">未找到匹配的使用人</li>
                </ul>
              </div>
            </el-form-item><el-form-item label="购置方式"><el-select v-model="createForm.scope.purchaseMethods" multiple collapse-tags :max-collapse-tags="2" collapse-tags-tooltip placeholder="请选择" style="width: 100%"><el-option v-for="option in purchaseMethods" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产状态"><el-select v-model="createForm.scope.statuses" multiple collapse-tags :max-collapse-tags="2" collapse-tags-tooltip placeholder="请选择" style="width: 100%"><el-option v-for="option in statuses" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="购置/起租日期"><el-date-picker v-model="purchaseDateRange" class="stocktake-purchase-date-range" :popper-class="props.mobile ? 'stocktake-mobile-date-popper' : undefined" type="daterange" value-format="YYYY-MM-DD" range-separator="→" start-placeholder="开始日期" end-placeholder="结束日期" style="width: 100%" /></el-form-item></el-form><div class="stocktake-scope-preview"><span>已设置 {{ scopeFilterCount }} 个范围条件</span><strong>预计纳入 {{ scopePreviewCount }} 项当前可见资产</strong></div></section>
        <section class="stocktake-settings-grid"><div><h3>管理员端设置</h3><el-checkbox v-model="createForm.adminScanOnly">盘点管理员仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.adminPhotoOnly">盘点管理员仅允许拍照上传图片</el-checkbox></div><div><h3>图片设置</h3><el-checkbox v-model="createForm.hideHistoricalImages">不展示历史图片</el-checkbox><el-checkbox v-model="createForm.overwriteAssetImage">本次盘点上传图片覆盖原资产图片</el-checkbox></div><div v-if="createForm.type === 'EMPLOYEE'" class="stocktake-settings-wide"><h3>员工端设置</h3><el-checkbox v-model="createForm.employeeScanOnly">盘点仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.employeePhotoOnly">资产图片仅允许拍照上传图片</el-checkbox><el-checkbox v-model="createForm.allowEmployeeAdd">允许员工添加资产</el-checkbox><el-checkbox v-model="createForm.allowUnassignedEmployee">允许盘点范围内无领用资产员工参与盘点</el-checkbox><el-checkbox v-model="createForm.remindEmployee">发送盘点提醒（站内 + 飞书）</el-checkbox></div></section>
      </template>
      <section v-else class="stocktake-field-policy-step">
        <div class="stocktake-section-heading"><div><h3>员工盘点信息设置</h3><span>资产编码、资产分类、品牌、所在位置默认必填；仅资产编码不可修改，其余字段可按需开启</span></div><span v-if="createForm.type === 'NORMAL'" class="panel-subtitle">普通盘点无需配置，仍可直接创建。</span></div>
        <table>
          <thead><tr><th>盘点字段</th><th>必填</th><th>允许修改</th></tr></thead>
          <tbody>
            <tr v-for="[field, label] in employeeFieldDefinitions" :key="field">
              <td>{{ label }}</td>
              <td><el-checkbox v-model="createForm.employeeFields[field].required" :disabled="createForm.type === 'NORMAL' || employeeFieldRequiredLocked(field)" aria-label="设为必填" /></td>
              <td><el-checkbox v-model="createForm.employeeFields[field].editable" :disabled="createForm.type === 'NORMAL' || employeeFieldEditableFixed(field)" aria-label="允许修改" /></td>
            </tr>
          </tbody>
        </table>
      </section>
      <template #footer><el-button @click="createOpen = false">取消</el-button><el-button v-if="createStep === 2" @click="createStep = 1">上一步</el-button><el-button v-if="createStep === 1" type="primary" @click="nextCreateStep">下一步</el-button><el-button v-else type="primary" :loading="submitting" @click="submitCreate">{{ isEditing ? '保存' : '创建盘点单' }}</el-button></template>
    </el-dialog>

    <el-dialog v-model="assetDetailOpen" title="资产详情" width="min(1180px, 96vw)" class="stocktake-asset-detail-dialog" append-to-body>
      <div v-if="assetDetailTarget" class="stocktake-asset-detail">
        <section class="stocktake-asset-detail-section">
          <h3>使用信息</h3>
          <div class="stocktake-asset-detail-grid">
            <div><span>人员姓名</span><strong>{{ assetDetailValue('owner') }}</strong></div>
            <div><span>使用公司</span><strong>{{ assetDetailValue('company') }}</strong></div>
            <div><span>使用部门</span><strong>{{ assetDetailValue('department') }}</strong></div>
            <div><span>领用/借用日期</span><strong>{{ assetDetailValue('receiveDate') !== '-' ? assetDetailValue('receiveDate') : assetDetailValue('borrowDate') }}</strong></div>
          </div>
        </section>
        <section class="stocktake-asset-detail-section">
          <h3>基本信息</h3>
          <div class="stocktake-asset-detail-form">
            <label><span>资产编码</span><el-input :model-value="assetDetailValue('assetCode')" disabled /></label>
            <label><span>资产名称</span><el-input v-model="assetDetailForm.name" /></label>
            <label><span>资产分类</span><el-input v-model="assetDetailForm.category" /></label>
            <label><span>管理员</span><el-input v-model="assetDetailForm.custodian" /></label>
            <label><span>品牌</span><el-input v-model="assetDetailForm.brand" /></label>
            <label><span>型号</span><el-input v-model="assetDetailForm.model" /></label>
            <label><span>所属/承租公司</span><el-input v-model="assetDetailForm.ownerCompany" /></label>
            <label><span>资产状况</span><el-input v-model="assetDetailForm.condition" /></label>
            <label><span>所在位置</span><el-input v-model="assetDetailForm.location" /></label>
            <label><span>使用期限</span><el-input :model-value="assetDetailValue('usageMonths')" disabled /></label>
            <label><span>金额</span><el-input v-model="assetDetailForm.price" /></label>
            <label><span>购置/起租日期</span><el-date-picker v-model="assetDetailForm.purchaseDate" type="date" value-format="YYYY-MM-DD" placeholder="选择日期" style="width: 100%" /></label>
            <label><span>供应商</span><el-input :model-value="assetDetailValue('supplier')" disabled /></label>
            <label><span>订单号</span><el-input :model-value="assetDetailValue('orderNo')" disabled /></label>
            <label><span>计量单位</span><el-input :model-value="assetDetailValue('unit')" disabled /></label>
            <label><span>购置方式</span><el-input v-model="assetDetailForm.purchaseMethod" /></label>
            <label class="stocktake-asset-detail-form-wide"><span>盘点备注</span><el-input :model-value="assetDetailTarget?.note || assetDetailValue('note')" disabled /></label>
          </div>
        </section>
        <section class="stocktake-asset-detail-section">
          <h3>资产图片</h3>
          <div class="stocktake-asset-detail-images">
            <div v-for="(src, index) in assetDetailImages" :key="index" class="stocktake-asset-detail-thumb"><img :src="src" alt="资产图片"></div>
            <div v-if="!assetDetailImages.length" class="stocktake-asset-detail-empty">暂无图片</div>
            <label class="stocktake-asset-detail-upload">
              <input type="file" accept="image/png,image/jpeg" @change="readAssetDetailPhoto">
              <strong>+</strong><span>上传图片</span>
            </label>
          </div>
        </section>
        <section class="stocktake-asset-detail-section">
          <h3>扩展信息</h3>
          <div class="stocktake-asset-detail-form">
            <label><span>设备序列号</span><el-input v-model="assetDetailForm.sn" /></label>
          </div>
        </section>
        <section class="stocktake-asset-detail-section">
          <h3>操作记录</h3>
          <div class="stocktake-asset-detail-operations">
            <table><thead><tr><th>操作时间</th><th>操作人</th><th>渠道</th><th>操作类型</th><th>操作内容</th></tr></thead><tbody>
              <tr v-for="(record, index) in assetDetailLogRows" :key="index">
                <td>{{ formatStocktakeDateTime(record.time) }}</td>
                <td>{{ record.operator }}</td>
                <td>{{ record.channel }}</td>
                <td>{{ record.action }}</td>
                <td :title="record.content">{{ record.content }}</td>
              </tr>
              <tr v-if="!assetDetailLogRows.length"><td colspan="5" class="empty-row">暂无操作记录</td></tr>
            </tbody></table>
          </div>
          <div class="stocktake-asset-detail-log-footer">
            <span>共 {{ assetDetailLogs.length }} 条</span>
            <button type="button" :disabled="assetDetailLogPage <= 1" @click="assetDetailLogPage -= 1">‹</button>
            <button type="button" class="active">{{ assetDetailLogPage }}</button>
            <button type="button" :disabled="assetDetailLogPage >= assetDetailLogPageCount" @click="assetDetailLogPage += 1">›</button>
            <el-select :model-value="assetDetailLogPageSize" class="stocktake-asset-detail-page-size" aria-label="每页条数" disabled><el-option :label="`${assetDetailLogPageSize} 条/页`" :value="assetDetailLogPageSize" /></el-select>
          </div>
        </section>
      </div>
      <template #footer>
        <el-button @click="assetDetailOpen = false">关闭</el-button>
        <template v-if="detail && assetDetailTarget && isEditable(detail.progress)">
          <el-button v-if="can('asset:stocktake:count') && assetDetailTarget.result === 'LOSS'" type="danger" plain @click="cancelLoss(assetDetailTarget)">取消盘亏</el-button>
          <el-button v-else-if="can('asset:stocktake:count')" type="danger" plain @click="openCountAs(assetDetailTarget, 'LOSS')">标记盘亏</el-button>
          <el-button v-if="can('asset:stocktake:count')" @click="openCountAs(assetDetailTarget, 'SUSPECT')">存疑</el-button>
          <el-button v-if="can('asset:stocktake:count')" type="primary" plain :loading="submitting" @click="saveAssetDetail">保存</el-button>
          <el-button v-if="can('asset:stocktake:update') && assetDetailTarget.result === 'SUSPECT' && !assetDetailTarget.exceptionResolved" @click="resolveException(assetDetailTarget)">处理异常</el-button>
          <el-button v-if="can('asset:stocktake:update') && assetDetailTarget.result !== 'PENDING' && assetDetailTarget.reviewStatus !== 'APPROVED' && (assetDetailTarget.result !== 'SUSPECT' || assetDetailTarget.exceptionResolved)" type="danger" @click="review(assetDetailTarget, 'REJECTED')">审核驳回</el-button>
          <el-button v-if="can('asset:stocktake:update') && assetDetailTarget.result !== 'PENDING' && assetDetailTarget.reviewStatus !== 'APPROVED' && (assetDetailTarget.result !== 'SUSPECT' || assetDetailTarget.exceptionResolved)" type="primary" @click="review(assetDetailTarget, 'APPROVED')">审核通过</el-button>
        </template>
      </template>
    </el-dialog>

    <el-dialog v-model="countOpen" :class="{ 'stocktake-mobile-layer': props.mobile, 'stocktake-employee-count-dialog': isEmployeeCount() && !isGainForm, 'stocktake-count-dialog': !props.mobile && (!isEmployeeCount() || isGainForm) }" :modal-class="isEmployeeCount() && !isGainForm ? 'stocktake-employee-count-overlay' : undefined" :title="isEmployeeCount() && !isGainForm ? '确认盘点' : isGainForm ? '新增盘盈资产' : '登记盘点结果'" :width="props.mobile ? '100%' : isEmployeeCount() && !isGainForm ? 'min(980px, calc(100vw - 32px))' : 'min(920px, calc(100vw - 24px))'" append-to-body>
      <template v-if="isEmployeeCount() && !isGainForm">
        <div class="stocktake-employee-count-form">
          <div class="stocktake-employee-ownership" role="radiogroup" aria-label="资产确认"><span>资产确认：</span><el-radio-group v-model="employeeOwnership"><el-radio value="MINE">在我名下</el-radio><el-radio value="NOT_MINE">不在我名下</el-radio></el-radio-group></div>
          <section class="stocktake-employee-count-section">
            <h3>基本信息</h3>
            <div v-if="employeeOwnership === 'MINE'" class="stocktake-employee-count-grid">
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('assetCode') }"><span>资产编码</span><el-input :model-value="employeeCountAssetValue('assetCode')" disabled /></label>
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('category') }"><span>资产分类</span><el-select v-model="countForm.fields.category" :disabled="!employeeFieldEditable('category')" class="stocktake-employee-count-select"><el-option :label="countForm.fields.category || '-'" :value="countForm.fields.category" /></el-select></label>
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('name') }"><span>资产名称</span><el-input v-model="countForm.fields.name" :disabled="!employeeFieldEditable('name')" /></label>
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('brand') }"><span>品牌</span><el-input v-model="countForm.fields.brand" :disabled="!employeeFieldEditable('brand')" /></label>
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('model') }"><span>型号</span><el-input v-model="countForm.fields.model" :disabled="!employeeFieldEditable('model')" /></label>
              <label class="stocktake-employee-count-field" :class="{ required: employeeFieldRequired('location') }"><span>所在位置</span><el-select v-model="countForm.fields.location" :disabled="!employeeFieldEditable('location')" class="stocktake-employee-count-select"><el-option :label="countForm.fields.location || '-'" :value="countForm.fields.location" /></el-select></label>
              <label class="stocktake-employee-count-field stocktake-employee-count-note" :class="{ required: employeeFieldRequired('note') }"><span>备注信息</span><el-input v-model="countForm.note" type="textarea" :rows="3" :disabled="!employeeFieldEditable('note')" placeholder="请输入" /></label>
            </div>
            <div v-else class="stocktake-employee-count-grid stocktake-employee-count-grid-compact">
              <label class="stocktake-employee-count-field required"><span>资产编码</span><el-input :model-value="employeeCountAssetValue('assetCode')" disabled /></label>
              <label class="stocktake-employee-count-field stocktake-employee-count-note"><span>盘点备注</span><el-input v-model="countForm.note" type="textarea" :rows="3" placeholder="请输入" /></label>
            </div>
          </section>
          <section v-if="employeeOwnership === 'MINE'" class="stocktake-employee-count-section">
            <h3>资产图片</h3>
            <label class="stocktake-employee-upload" :class="{ required: employeeFieldRequired('image') }"><input type="file" accept="image/png,image/jpeg" :capture="taskSetting('employeePhotoOnly') ? 'environment' : undefined" @change="readPhoto"><template v-if="countForm.photo"><img :src="countForm.photo" alt="盘点照片"><span>重新上传</span></template><template v-else><strong>+</strong><span>上传图片</span></template></label>
          </section>
          <section class="stocktake-employee-count-section">
            <h3>扩展信息</h3>
            <label class="stocktake-employee-count-field stocktake-employee-serial"><span>设备序列号</span><el-input :model-value="employeeCountAssetValue('sn')" disabled /></label>
          </section>
        </div>
      </template>
      <el-form v-else label-position="top" class="stocktake-count-form">
        <div class="stocktake-count-basics">
          <el-form-item label="盘点结果"><el-radio-group v-model="countForm.result"><template v-if="!isGainForm"><el-radio-button label="FOUND">正常</el-radio-button><el-radio-button label="SUSPECT">存疑</el-radio-button><el-radio-button label="LOSS">盘亏</el-radio-button></template><el-radio-button v-else label="GAIN">盘盈</el-radio-button></el-radio-group></el-form-item>
          <template v-if="isGainForm">
            <el-form-item label="盘盈资产名称" required><el-input v-model="countForm.fields.name" /></el-form-item>
            <el-form-item label="盘盈资产分类" required><el-input v-model="countForm.fields.category" /></el-form-item>
            <el-form-item label="盘盈资产位置" required><el-input v-model="countForm.fields.location" /></el-form-item>
          </template>
          <template v-if="!isGainForm && !isEmployeeCount()">
            <el-form-item label="盘点后位置"><el-input v-model="countForm.fields.location" /></el-form-item>
            <el-form-item label="资产状态说明"><el-input v-model="countForm.fields.condition" /></el-form-item>
          </template>
        </div>
        <template v-if="!isGainForm && !isEmployeeCount()">
          <el-divider content-position="left">资产信息更正</el-divider>
          <div class="form-grid stocktake-count-grid">
            <el-form-item label="资产名称"><el-input v-model="countForm.fields.name" /></el-form-item>
            <el-form-item label="资产分类"><el-input v-model="countForm.fields.category" /></el-form-item>
            <el-form-item label="使用公司"><el-input v-model="countForm.fields.company" /></el-form-item>
            <el-form-item label="部门"><el-input v-model="countForm.fields.department" /></el-form-item>
            <el-form-item label="所属/承租公司"><el-input v-model="countForm.fields.ownerCompany" /></el-form-item>
            <el-form-item label="管理员"><el-input v-model="countForm.fields.custodian" /></el-form-item>
            <el-form-item label="品牌"><el-input v-model="countForm.fields.brand" /></el-form-item>
            <el-form-item label="型号"><el-input v-model="countForm.fields.model" /></el-form-item>
            <el-form-item label="序列号"><el-input v-model="countForm.fields.sn" /></el-form-item>
            <el-form-item label="资产标签"><el-input v-model="countForm.fields.assetTag" /></el-form-item>
          </div>
        </template>
        <div v-if="!isGainForm" class="stocktake-count-media" :class="{ 'is-single': !historicalImage(countTarget) }">
          <el-form-item v-if="historicalImage(countTarget)" label="历史图片"><img class="stocktake-historical-image" :src="historicalImage(countTarget)" alt="资产历史图片"></el-form-item>
          <el-form-item label="盘点照片" :required="requiresPhoto()"><input type="file" accept="image/png,image/jpeg" :capture="taskSetting('adminPhotoOnly') ? 'environment' : undefined" @change="readPhoto"></el-form-item>
        </div>
        <el-form-item label="说明" :required="countForm.result === 'SUSPECT' || countForm.result === 'LOSS' || employeeFieldRequired('note')"><el-input v-model="countForm.note" type="textarea" :rows="2" :disabled="isEmployeeCount() && !employeeFieldEditable('note') && countForm.result !== 'SUSPECT' && countForm.result !== 'LOSS'" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="countOpen = false">取消</el-button><template v-if="isEmployeeCount() && !isGainForm"><el-button type="danger" plain :loading="submitting" @click="submitEmployeeCount('SUSPECT')">异常上报</el-button><el-button type="primary" :loading="submitting" @click="submitEmployeeCount(employeeOwnership === 'MINE' ? 'FOUND' : 'LOSS')">确定</el-button></template><el-button v-else type="primary" :loading="submitting" @click="submitCount">保存结果</el-button></template>
    </el-dialog>
  </section>
</template>
