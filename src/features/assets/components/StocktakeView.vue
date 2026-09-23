<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, MoreFilled, Search, Setting } from '@element-plus/icons-vue'
import { usePortalSession } from '../../../core/auth/portal-session'
import { useAssets } from '../composables/useAssets'
import { fetchStocktakeManagers } from '../api/assets.api'
import { getStocktakeOrganizationConsole } from '../../organization/api/organization-directory.api'
import type { OrganizationNode } from '../../organization/types/organization-directory'
import { ASSET_PURCHASE_METHOD_OPTIONS } from '../types/assets'
import type { BusinessRecord, CatalogNode, DirectoryPerson, StocktakeCategoryScope, StocktakeItem, StocktakeLocationScope, StocktakeOrganizationScope, StocktakeScope } from '../types/assets'

const {
  state, assets, business, store, load, createStocktake, withdrawStocktake, countStocktakeAsset,
  addStocktakeGain, resolveStocktakeException, reviewStocktakeAsset, reviewStocktakeAssets,
  submitEmployeeStocktake, completeStocktake, settleStocktake
} = useAssets()
const { user } = usePortalSession()
const detailId = ref('')
const createOpen = ref(false)
const createStep = ref<1 | 2>(1)
const countOpen = ref(false)
const submitting = ref(false)
const advancedOpen = ref(false)
const detailAdvancedOpen = ref(false)
const advancedTab = ref<'search' | 'columns'>('search')
const resultFilter = ref('ALL')
const reviewFilter = ref('ALL')
const detailKeyword = ref('')
const detailTab = ref<'items' | 'employees' | 'exceptions' | 'settlement'>('items')
const employeeFilter = ref('')
const countTarget = ref<StocktakeItem | null>(null)
const gainMode = ref(false)
const scanCode = ref('')
const selectedReviewIds = ref<string[]>([])
const selectedTaskIds = ref<string[]>([])

type StocktakeColumnKey = 'order' | 'status' | 'name' | 'type' | 'manager' | 'reviewer' | 'plannedAt' | 'creator' | 'createdAt' | 'actions'
type StocktakeColumn = { key: StocktakeColumnKey; label: string; width: number; required?: boolean; defaultVisible?: boolean }
type StocktakeAdvancedSearch = { order: string; progress: string; name: string; type: string; createdRange: [string, string] | null }
type StocktakeDetailAdvancedSearch = { assetCode: string; assetName: string; owner: string; location: string; result: string; review: string; countedRange: [string, string] | null }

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
  { key: 'actions', label: '操作', width: 156, required: true, defaultVisible: true }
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
const defaultStocktakeAdvancedSearch = (): StocktakeAdvancedSearch => ({ order: '', progress: '', name: '', type: '', createdRange: null })
const stocktakeAdvanced = reactive<StocktakeAdvancedSearch>(defaultStocktakeAdvancedSearch())
const stocktakeAdvancedDraft = reactive<StocktakeAdvancedSearch>(defaultStocktakeAdvancedSearch())
const defaultStocktakeDetailAdvancedSearch = (): StocktakeDetailAdvancedSearch => ({ assetCode: '', assetName: '', owner: '', location: '', result: '', review: '', countedRange: null })
const detailAdvanced = reactive<StocktakeDetailAdvancedSearch>(defaultStocktakeDetailAdvancedSearch())
const detailAdvancedDraft = reactive<StocktakeDetailAdvancedSearch>(defaultStocktakeDetailAdvancedSearch())

const permissions = computed(() => new Set(user.value?.permissionCodes || []))
const can = (code: string): boolean => permissions.value.has(code)
const rows = computed(() => business.value.stocktakes || [])
const isEmployeeWorkspace = computed(() => !can('asset:stocktake:update'))
const stocktakeProgresses = computed(() => Array.from(new Set([
  '未开始', '盘点中', '待审核', '待盈亏处理', '已完成', '已归档', '已撤回',
  ...rows.value.map((item) => stocktakeProgress(item))
].filter(Boolean))))
const filteredRows = computed(() => rows.value.filter((item) => {
  const filter = stocktakeAdvanced
  const createdAt = stocktakeCreatedAt(item).slice(0, 10)
  return stocktakeTextMatches(item.id, filter.order)
    && (!filter.progress || stocktakeProgress(item) === filter.progress)
    && stocktakeTextMatches(item.name, filter.name)
    && stocktakeTextMatches(`${item.type || ''} ${stocktakeType(item)}`, filter.type)
    && (!filter.createdRange?.[0] || createdAt >= filter.createdRange[0])
    && (!filter.createdRange?.[1] || createdAt <= filter.createdRange[1])
}))
const allVisibleTasksSelected = computed(() => filteredRows.value.length > 0
  && filteredRows.value.every((item) => selectedTaskIds.value.includes(item.id)))
const detail = computed<BusinessRecord | null>(() => rows.value.find(item => item.id === detailId.value) || null)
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
function detailAdvancedMatches(item: StocktakeItem): boolean {
  const countedAt = String(item.countedAt || '').slice(0, 10)
  return stocktakeTextMatches(item.assetCode || item.assetId, detailAdvanced.assetCode)
    && stocktakeTextMatches(item.name, detailAdvanced.assetName)
    && stocktakeTextMatches(item.owner, detailAdvanced.owner)
    && stocktakeTextMatches(item.location, detailAdvanced.location)
    && (!detailAdvanced.result || String(item.result || 'PENDING') === detailAdvanced.result)
    && (!detailAdvanced.review || String(item.reviewStatus || 'PENDING') === detailAdvanced.review)
    && (!detailAdvanced.countedRange?.[0] || countedAt >= detailAdvanced.countedRange[0])
    && (!detailAdvanced.countedRange?.[1] || countedAt <= detailAdvanced.countedRange[1])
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
  ['name', '资产名称'], ['category', '资产分类'], ['brand', '品牌'], ['model', '规格型号'], ['sn', '设备序列号'],
  ['assetTag', '资产标签'], ['location', '所在位置'], ['company', '使用公司'], ['department', '使用部门'],
  ['ownerCompany', '所属/承租公司'], ['custodian', '管理员'], ['condition', '资产状态说明'], ['note', '盘点说明']
] as const
type EmployeeFieldKey = typeof employeeFieldDefinitions[number][0]
type EmployeeFieldPolicy = { required: boolean, editable: boolean }
const employeeFieldLabels = Object.fromEntries(employeeFieldDefinitions) as Record<EmployeeFieldKey, string>
const editableEmployeeCountFields = employeeFieldDefinitions.filter(([field]) => field !== 'note').map(([field]) => field) as EmployeeFieldKey[]
function emptyEmployeeFields(): Record<EmployeeFieldKey, EmployeeFieldPolicy> {
  return Object.fromEntries(employeeFieldDefinitions.map(([field]) => [field, { required: false, editable: field === 'location' || field === 'condition' || field === 'note' }])) as Record<EmployeeFieldKey, EmployeeFieldPolicy>
}
const createForm = reactive({
  name: '', type: 'NORMAL' as 'NORMAL' | 'EMPLOYEE', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '', plannedStart: '', plannedEnd: '',
  scope: emptyScope(), allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false,
  employeeScanOnly: false, employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true,
  hideHistoricalImages: false, overwriteAssetImage: false,
  employeeFields: emptyEmployeeFields()
})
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
function buildStocktakeCatalogTree(nodes: CatalogNode[], prefix: 'category' | 'location'): StocktakeCatalogTreeNode[] {
  return nodes.flatMap((node) => {
    const catalogId = stocktakeCatalogNodeId(node)
    const name = String(node.name || '').trim()
    if (!catalogId || !name) return []
    const children = buildStocktakeCatalogTree(node.children || [], prefix)
    return [{ value: `${prefix}:${catalogId}`, label: name, catalogId, ...(children.length ? { children } : {}) }]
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
function stocktakeProgress(item: BusinessRecord): string { return String(item.progress || item.status || '未开始') }
function stocktakeType(item: BusinessRecord): string {
  return item.type === 'EMPLOYEE' ? '员工盘点' : item.type === 'NORMAL' ? '普通盘点' : String(item.type || '-')
}
function stocktakeCreator(item: BusinessRecord): string {
  return String(item.createdBy || item.creator || item.createdByName || item.manager || item.owner || '-')
}
function stocktakeCreatedAt(item: BusinessRecord): string {
  return String(item.createdAt || item.createdTime || item.date || '')
}
function formatStocktakeDateTime(value: unknown): string {
  const text = String(value || '')
  return text ? text.replace('T', ' ').slice(0, 16) : '-'
}
function stocktakePlanAt(item: BusinessRecord): string {
  const start = String(item.plannedStart || item.date || '')
  const end = String(item.plannedEnd || '')
  return start ? `${start}${end ? ` 至 ${end}` : ''}` : '-'
}
function stocktakeProgressClass(progress: string): string {
  if (progress === '已归档' || progress === '已完成') return 'success'
  if (progress === '待审核' || progress === '待盈亏处理') return 'warning'
  if (progress === '已撤回') return 'muted'
  return 'blue'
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
function openDetailAdvancedSearch(): void {
  Object.assign(detailAdvancedDraft, detailAdvanced, {
    countedRange: detailAdvanced.countedRange ? [...detailAdvanced.countedRange] as [string, string] : null
  })
  detailAdvancedOpen.value = true
}
function applyDetailAdvancedSearch(): void {
  Object.assign(detailAdvanced, detailAdvancedDraft, {
    countedRange: detailAdvancedDraft.countedRange ? [...detailAdvancedDraft.countedRange] as [string, string] : null
  })
  detailAdvancedOpen.value = false
}
function resetDetailAdvancedSearch(): void {
  Object.assign(detailAdvanced, defaultStocktakeDetailAdvancedSearch())
  Object.assign(detailAdvancedDraft, defaultStocktakeDetailAdvancedSearch())
  detailAdvancedOpen.value = false
}
function toggleAllVisibleTasks(checked: boolean): void {
  const visible = filteredRows.value.map((item) => item.id)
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

function labelProgress(progress: string | undefined): string { return progress || '未开始' }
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
  employeeFilter.value = ''
  resultFilter.value = 'ALL'
  reviewFilter.value = 'ALL'
  detailKeyword.value = ''
  Object.assign(detailAdvanced, defaultStocktakeDetailAdvancedSearch())
  Object.assign(detailAdvancedDraft, defaultStocktakeDetailAdvancedSearch())
  detailTab.value = tab
  detailId.value = item.id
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
function requiresScan(): boolean { return taskSetting(can('asset:stocktake:update') ? 'adminScanOnly' : 'employeeScanOnly') }
function requiresPhoto(): boolean { return taskSetting(can('asset:stocktake:update') ? 'adminPhotoOnly' : 'employeePhotoOnly') }
function isEmployeeCount(): boolean { return detail.value?.type === 'EMPLOYEE' && !can('asset:stocktake:update') }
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
function canAddGain(): boolean { return !isEmployeeCount() || taskSetting('allowEmployeeAdd') }
function scanMatches(item: StocktakeItem, code: string): boolean {
  const snapshot = item.assetSnapshot as Record<string, unknown> | undefined
  const scanned = code.trim()
  return Boolean(scanned) && [item.assetId, item.assetCode, snapshot?.sn, snapshot?.assetTag]
    .map(value => String(value || '').trim()).filter(Boolean).includes(scanned)
}
function openScannedAsset(): void {
  const code = scanCode.value.trim()
  const item = detail.value?.items?.find(candidate => scanMatches(candidate, code))
  if (!item) { ElMessage.warning('未找到匹配的盘点资产，请检查扫码内容'); return }
  openCount(item)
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
  organizationScopeSelection.value = []
  categoryScopeSelection.value = []
  locationScopeSelection.value = []
  Object.assign(createForm, {
    name: '', type: 'NORMAL', manager: defaultAdministrator?.name || '', managerSubject: defaultAdministrator?.subject || '', reviewer: defaultAdministrator?.name || '', reviewerSubject: defaultAdministrator?.subject || '',
    plannedStart: new Date().toISOString().slice(0, 10), plannedEnd: '', scope: emptyScope(),
    allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false, employeeScanOnly: false,
    employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true, hideHistoricalImages: false, overwriteAssetImage: false,
    employeeFields: emptyEmployeeFields()
  })
  createStep.value = 1
  createOpen.value = true
  void loadStocktakeAdministrators()
  void loadStocktakeOrganization()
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
    const created = await createStocktake({
      name: createForm.name.trim(), type: createForm.type, manager: createForm.manager.trim(), managerSubject: createForm.managerSubject,
      reviewer: createForm.reviewer.trim(), reviewerSubject: createForm.reviewerSubject, plannedStart: createForm.plannedStart, plannedEnd: createForm.plannedEnd,
      scope: createForm.scope,
      settings: {
        allowUnassignedEmployee: createForm.allowUnassignedEmployee, adminScanOnly: createForm.adminScanOnly,
        adminPhotoOnly: createForm.adminPhotoOnly, employeeScanOnly: createForm.employeeScanOnly,
        employeePhotoOnly: createForm.employeePhotoOnly, allowEmployeeAdd: createForm.allowEmployeeAdd,
        remindEmployee: createForm.remindEmployee, hideHistoricalImages: createForm.hideHistoricalImages,
        overwriteAssetImage: createForm.overwriteAssetImage,
        employeeFields: createForm.employeeFields
      }
    })
    createOpen.value = false
    openDetail(created)
    ElMessage.success(`盘点任务已创建，共纳入 ${created.total || 0} 项资产`)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '创建盘点任务失败')
  } finally {
    submitting.value = false
  }
}

function resetCountForm(item?: StocktakeItem): void {
  Object.assign(countForm, {
    result: item?.result === 'PENDING' || !item ? (gainMode.value ? 'GAIN' : 'FOUND') : item.result as typeof countForm.result,
    note: item?.note || '', photo: '', scanCode: scanCode.value,
    fields: {
      location: String(item?.location || ''),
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
  if (requiresPhoto() && !countForm.photo) { ElMessage.warning('此任务要求上传盘点照片'); return }
  const requiredEmployeeFields = employeeFieldDefinitions.map(([field]) => [field,
    field === 'note' ? countForm.note : countForm.fields[field]] as [EmployeeFieldKey, string])
  const missingEmployeeField = requiredEmployeeFields.find(([field, value]) => employeeFieldRequired(field) && !value.trim())
  if (missingEmployeeField) { ElMessage.warning(`请填写${employeeFieldLabels[missingEmployeeField[0]]}`); return }
  if (isGainForm.value && (!countForm.fields.name.trim() || !countForm.fields.category.trim() || !countForm.fields.location.trim())) {
    ElMessage.warning('盘盈资产需要填写名称、分类和位置')
    return
  }
  submitting.value = true
  try {
    const fields = isGainForm.value
      ? { name: countForm.fields.name, category: countForm.fields.category, location: countForm.fields.location, note: countForm.fields.note }
      : countCorrectionFields()
    const note = !isEmployeeCount() || employeeFieldEditable('note') ? countForm.note : ''
    if (gainMode.value) await addStocktakeGain(detail.value.id, { note, fields })
    else await countStocktakeAsset(detail.value.id, countTarget.value!.assetId, {
      result: countForm.result === 'GAIN' ? 'FOUND' : countForm.result,
      note, photo: countForm.photo || undefined, scanCode: countForm.scanCode, fields
    })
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
    ElMessage.success(decision === 'APPROVED' ? '审核已通过' : '已驳回，待重新盘点')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '审核失败')
  }
}

async function reviewSelected(decision: 'APPROVED' | 'REJECTED'): Promise<void> {
  if (!detail.value || !selectedReviewIds.value.length) return
  let reason = ''
  if (decision === 'REJECTED') {
    const result = await ElMessageBox.prompt('请输入批量驳回原因', '批量驳回盘点结果', {
      confirmButtonText: '驳回', cancelButtonText: '取消', inputValidator: value => Boolean(value?.trim()) || '驳回原因不能为空'
    }).catch(() => null)
    if (!result) return
    reason = result.value
  }
  submitting.value = true
  try {
    await reviewStocktakeAssets(detail.value.id, selectedReviewIds.value, decision, reason)
    selectedReviewIds.value = []
    ElMessage.success(decision === 'APPROVED' ? '已批量审核通过' : '已批量驳回')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '批量审核失败')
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

onMounted(() => void load())
</script>

<template>
  <section class="stocktake-view">
    <section v-if="isEmployeeWorkspace" class="stocktake-employee-page">
      <header class="stocktake-employee-header"><div><span class="eyebrow">员工自助 / 资产盘点</span><h2>我的盘点任务</h2></div><span class="panel-subtitle">请逐项确认名下资产信息</span></header>
      <div v-loading="state.loading" class="stocktake-task-cards">
        <article v-for="item in filteredRows" :key="item.id" class="stocktake-task-card">
          <div class="stocktake-task-card-head"><div><strong>{{ item.name || '未命名盘点任务' }}</strong><span>{{ item.plannedStart || item.date || '未设计划日期' }}<template v-if="item.plannedEnd"> 至 {{ item.plannedEnd }}</template></span></div><span class="tag" :class="item.progress === '已归档' ? 'success' : item.progress === '待审核' ? 'warning' : 'blue'">{{ labelProgress(item.progress) }}</span></div>
          <div class="stocktake-task-card-stats"><span>应盘 <b>{{ item.total || 0 }}</b></span><span>已盘 <b>{{ item.checked || 0 }}</b></span><span>异常 <b>{{ item.exceptions || 0 }}</b></span></div>
          <footer><span>{{ item.scopeSummary || scopeLabel(item.scope) }}</span><button class="btn primary" type="button" @click="openDetail(item)">进入盘点</button></footer>
        </article>
        <div v-if="!filteredRows.length" class="stocktake-empty">当前没有需要处理的盘点任务。</div>
      </div>
    </section>

    <section v-else class="panel stocktake-panel">
      <div class="toolbar stocktake-toolbar stocktake-create-only-toolbar">
        <div class="stocktake-toolbar-actions"><button v-if="can('asset:stocktake:create')" class="btn primary" type="button" @click="openCreate">新建盘点</button></div>
      </div>
      <div v-loading="state.loading" class="asset-table-shell stocktake-table-shell">
        <div class="asset-table-actions stocktake-table-actions">
          <button class="link" type="button" @click="openStocktakeAdvanced('search')">高级搜索</button>
          <el-tooltip content="列表设置" placement="top"><button class="list-settings-button" type="button" aria-label="列表设置" @click="openStocktakeAdvanced('columns')"><el-icon><Setting /></el-icon></button></el-tooltip>
        </div>
        <div class="asset-table-scroll stocktake-table-scroll">
          <table v-resizable-columns="'assets:stocktake:custom-v1'" class="asset-list-table stocktake-list-table" :style="{ minWidth: `${stocktakeTableMinWidth}px` }">
            <thead><tr><th class="stocktake-select-cell"><input type="checkbox" aria-label="全选盘点单" :checked="allVisibleTasksSelected" :disabled="!filteredRows.length" @change="toggleAllVisibleTasks(($event.target as HTMLInputElement).checked)"></th><th v-for="column in displayedStocktakeColumns" :key="column.key" :data-column-key="column.key" :style="{ width: `${column.width}px` }">{{ column.label }}</th></tr></thead>
            <tbody>
              <tr v-for="item in filteredRows" :key="item.id">
                <td class="stocktake-select-cell"><input type="checkbox" :aria-label="`选择${item.id}`" :checked="selectedTaskIds.includes(item.id)" @change="toggleTaskSelection(item.id, ($event.target as HTMLInputElement).checked)"></td>
                <td v-for="column in displayedStocktakeColumns" :key="column.key">
                  <button v-if="column.key === 'order'" class="link stocktake-order-link" type="button" @click="openDetail(item)">{{ item.id }}</button>
                  <span v-else-if="column.key === 'status'" class="tag" :class="stocktakeProgressClass(stocktakeProgress(item))">{{ stocktakeProgress(item) }}</span>
                  <button v-else-if="column.key === 'name'" class="link stocktake-name-link" type="button" @click="openDetail(item)">{{ item.name || '-' }}</button>
                  <span v-else-if="column.key === 'type'">{{ stocktakeType(item) }}</span>
                  <span v-else-if="column.key === 'manager'">{{ item.manager || item.owner || '-' }}</span>
                  <span v-else-if="column.key === 'reviewer'">{{ item.reviewer || '-' }}</span>
                  <span v-else-if="column.key === 'plannedAt'">{{ stocktakePlanAt(item) }}</span>
                  <span v-else-if="column.key === 'creator'">{{ stocktakeCreator(item) }}</span>
                  <span v-else-if="column.key === 'createdAt'">{{ formatStocktakeDateTime(stocktakeCreatedAt(item)) }}</span>
                  <div v-else class="stocktake-row-actions"><button class="link" type="button" @click="openDetail(item)">查看</button><button v-if="item.progress === '待盈亏处理'" class="link" type="button" @click="openDetail(item, 'settlement')">盈亏处理</button><button v-if="can('asset:stocktake:update') && isEditable(item.progress)" class="link danger-link" type="button" @click="withdraw(item)">撤回</button></div>
                </td>
              </tr>
              <tr v-if="!filteredRows.length" class="empty-row"><td :colspan="displayedStocktakeColumns.length + 1">当前筛选条件下没有盘点任务。</td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </section>

    <el-drawer v-model="advancedOpen" class="asset-advanced-search-drawer stocktake-advanced-drawer" size="min(520px, 94vw)" :show-close="false" append-to-body>
      <template #header="{ close, titleId, titleClass }"><div class="asset-advanced-drawer-title"><h2 :id="titleId" :class="titleClass">列表操作</h2></div><button class="asset-advanced-drawer-close" type="button" aria-label="关闭" @click="close">×</button></template>
      <form class="advanced-search-form" @submit.prevent="applyStocktakeAdvanced">
        <div class="advanced-search-tabs"><button type="button" :class="{ active: advancedTab === 'search' }" @click="openStocktakeAdvanced('search')">高级搜索</button><button type="button" :class="{ active: advancedTab === 'columns' }" @click="advancedTab = 'columns'">自定义列</button></div>
        <template v-if="advancedTab === 'search'">
          <div class="advanced-filter-section stocktake-advanced-fields">
            <label class="advanced-filter-field"><span>盘点单号</span><input v-model="stocktakeAdvancedDraft.order" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点状态</span><el-select v-model="stocktakeAdvancedDraft.progress" class="advanced-filter-default-select" aria-label="盘点状态" clearable placeholder="盘点状态"><el-option v-for="status in stocktakeProgresses" :key="status" :label="status" :value="status" /></el-select></label>
            <label class="advanced-filter-field"><span>盘点单名称</span><input v-model="stocktakeAdvancedDraft.name" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>盘点类型</span><input v-model="stocktakeAdvancedDraft.type" placeholder="请输入"></label>
            <label class="advanced-filter-field"><span>创建时间</span><el-date-picker v-model="stocktakeAdvancedDraft.createdRange" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" range-separator="→" style="width: 100%" /></label>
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

    <el-drawer v-model="detailAdvancedOpen" class="asset-advanced-search-drawer stocktake-detail-advanced-drawer" size="min(520px, 94vw)" :show-close="false" append-to-body>
      <template #header="{ close, titleId, titleClass }"><div class="asset-advanced-drawer-title"><h2 :id="titleId" :class="titleClass">高级搜索</h2></div><button class="asset-advanced-drawer-close" type="button" aria-label="关闭" @click="close">×</button></template>
      <form class="advanced-search-form" @submit.prevent="applyDetailAdvancedSearch">
        <div class="advanced-filter-section stocktake-detail-advanced-fields">
          <label class="advanced-filter-field"><span>资产编码</span><input v-model="detailAdvancedDraft.assetCode" placeholder="请输入"></label>
          <label class="advanced-filter-field"><span>资产名称</span><input v-model="detailAdvancedDraft.assetName" placeholder="请输入"></label>
          <label class="advanced-filter-field"><span>使用人</span><input v-model="detailAdvancedDraft.owner" placeholder="请输入"></label>
          <label class="advanced-filter-field"><span>所在位置</span><input v-model="detailAdvancedDraft.location" placeholder="请输入"></label>
          <label class="advanced-filter-field"><span>盘点结果</span><el-select v-model="detailAdvancedDraft.result" class="advanced-filter-default-select" clearable placeholder="全部"><el-option label="未盘" value="PENDING" /><el-option label="正常" value="FOUND" /><el-option label="存疑" value="SUSPECT" /><el-option label="盘亏" value="LOSS" /><el-option label="盘盈" value="GAIN" /></el-select></label>
          <label class="advanced-filter-field"><span>审核状态</span><el-select v-model="detailAdvancedDraft.review" class="advanced-filter-default-select" clearable placeholder="全部"><el-option label="未审核" value="PENDING" /><el-option label="已审核" value="APPROVED" /><el-option label="已驳回" value="REJECTED" /></el-select></label>
          <label class="advanced-filter-field"><span>盘点时间</span><el-date-picker v-model="detailAdvancedDraft.countedRange" type="daterange" value-format="YYYY-MM-DD" start-placeholder="开始日期" end-placeholder="结束日期" range-separator="→" style="width: 100%" /></label>
        </div>
        <div class="advanced-search-actions"><button class="btn primary" type="submit">查询</button><button class="btn" type="button" @click="resetDetailAdvancedSearch">重置</button></div>
      </form>
    </el-drawer>

    <el-drawer :model-value="Boolean(detail)" :class="{ 'stocktake-detail-drawer': !isEmployeeWorkspace }" size="min(1120px, 96vw)" append-to-body @close="detailId = ''">
      <template #header>
        <div v-if="isEmployeeWorkspace"><span class="eyebrow">员工自助盘点</span><h2>{{ detail?.name }}</h2><div class="panel-subtitle">{{ detail?.scopeSummary || scopeLabel(detail?.scope) }} · {{ detail?.manager || detail?.owner }}</div></div>
        <div v-else class="stocktake-detail-drawer-title"><button class="stocktake-back-list" type="button" @click="detailId = ''">返回列表</button><h2>{{ detail?.name || '盘点单' }}</h2></div>
      </template>
      <template v-if="detail">
        <section v-if="!isEmployeeWorkspace" class="stocktake-detail-workbench-toolbar">
          <div class="stocktake-detail-filters">
            <div class="stocktake-filter-group"><span>盘点情况：</span><div class="stocktake-filter-options" role="group" aria-label="盘点情况"><button v-for="filter in detailResultFilters" :key="filter.value" type="button" :class="{ active: resultFilter === filter.value }" @click="selectDetailResultFilter(filter.value)">{{ filter.label }} {{ detailResultCount(filter.value) }}</button></div></div>
            <div class="stocktake-filter-group"><span>审核情况：</span><div class="stocktake-filter-options" role="group" aria-label="审核情况"><button v-for="filter in detailReviewFilters" :key="filter.value" type="button" :class="{ active: reviewFilter === filter.value }" @click="selectDetailReviewFilter(filter.value)">{{ filter.label }} {{ detailReviewCount(filter.value) }}</button></div></div>
          </div>
          <div class="stocktake-detail-actionbar">
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <el-dropdown v-if="can('asset:stocktake:update')" trigger="click">
              <button class="btn" type="button">审核<el-icon><ArrowDown /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item :disabled="!selectedReviewIds.length || submitting" @click="reviewSelected('APPROVED')">批量通过（{{ selectedReviewIds.length }}）</el-dropdown-item><el-dropdown-item :disabled="!selectedReviewIds.length || submitting" @click="reviewSelected('REJECTED')">批量驳回</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
            <el-dropdown v-if="can('asset:stocktake:count') && canAddGain() && isEditable(detail.progress)" trigger="click">
              <button class="btn" type="button">编辑<el-icon><ArrowDown /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item @click="openGain">新增盘盈</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
            <button v-if="detail.type === 'EMPLOYEE'" class="btn" type="button" @click="detailTab = 'employees'">员工盘点查询</button>
            <button class="btn" type="button" @click="detailTab = 'exceptions'">异常情况</button>
            <el-dropdown trigger="click">
              <button class="stocktake-more-button" type="button" aria-label="更多操作"><el-icon><MoreFilled /></el-icon></button>
              <template #dropdown><el-dropdown-menu><el-dropdown-item @click="detailTab = 'items'">盘点资产清单</el-dropdown-item><el-dropdown-item v-if="detail.type === 'EMPLOYEE'" @click="detailTab = 'employees'">员工盘点查询</el-dropdown-item><el-dropdown-item @click="detailTab = 'exceptions'">异常处理</el-dropdown-item><el-dropdown-item v-if="detail.progress === '待盈亏处理' || detail.settlementStatus === 'APPLIED'" @click="detailTab = 'settlement'">盈亏处理</el-dropdown-item></el-dropdown-menu></template>
            </el-dropdown>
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
            <button v-if="can('asset:stocktake:update') && selectedReviewIds.length" class="btn" type="button" :disabled="submitting" @click="reviewSelected('APPROVED')">批量通过（{{ selectedReviewIds.length }}）</button>
            <button v-if="can('asset:stocktake:update') && selectedReviewIds.length" class="btn" type="button" :disabled="submitting" @click="reviewSelected('REJECTED')">批量驳回</button>
            <button v-if="can('asset:stocktake:count') && canAddGain() && isEditable(detail.progress)" class="btn" type="button" @click="openGain">新增盘盈</button>
            <button v-if="isEmployeeWorkspace && isEditable(detail.progress) && !detail.employeeSubmission" class="btn primary" type="button" @click="submitEmployeeResult">提交盘点结果</button>
            <span v-if="isEmployeeWorkspace && detail.employeeSubmission" class="tag success">已提交</span>
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <button v-if="can('asset:stocktake:update') && detail.progress === '待盈亏处理'" class="btn danger" type="button" @click="settle">进入盈亏处理</button>
          </div>
        </div>
        <div v-if="detailTab === 'items' || isEmployeeWorkspace" :class="isEmployeeWorkspace ? 'table-wrap stocktake-items' : 'asset-table-shell stocktake-detail-table-shell'">
          <div v-if="!isEmployeeWorkspace" class="asset-table-actions"><button class="link" type="button" @click="openDetailAdvancedSearch">高级搜索</button></div>
          <div :class="isEmployeeWorkspace ? '' : 'asset-table-scroll'">
          <table :class="{ 'asset-list-table': !isEmployeeWorkspace, 'stocktake-detail-list-table': !isEmployeeWorkspace }">
            <thead><tr><th>资产</th><th>归属</th><th>当前位置</th><th>盘点结果</th><th>审核</th><th>盘点时间</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="item in detailItems" :key="item.assetId">
                <td><strong>{{ item.name }}</strong><div class="panel-subtitle mono">{{ item.assetCode || item.assetId }} · {{ item.category }}</div></td>
                <td>{{ item.owner || '未分配' }}<div class="panel-subtitle">{{ item.department || item.company || '-' }}</div></td>
                <td>{{ item.location || '-' }}</td>
                <td><span class="tag" :class="resultClass(item.result)">{{ labelResult(item.result) }}</span><div v-if="item.note" class="panel-subtitle">{{ item.note }}</div></td>
                <td><span class="tag" :class="item.reviewStatus === 'APPROVED' ? 'success' : item.reviewStatus === 'REJECTED' ? 'danger' : 'warning'">{{ reviewLabel(item.reviewStatus) }}</span></td>
                <td>{{ item.countedAt ? String(item.countedAt).replace('T', ' ').slice(0, 16) : '-' }}</td>
                <td>
                  <el-checkbox v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" v-model="selectedReviewIds" :label="item.assetId" aria-label="选择批量审核资产" />
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress)" class="btn" type="button" @click="openCount(item)">{{ item.result === 'PENDING' || item.reviewStatus === 'REJECTED' ? '盘点' : '重盘' }}</button>
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result !== 'LOSS'" class="btn" type="button" @click="openCountAs(item, 'LOSS')">标记盘亏</button>
                  <button v-if="can('asset:stocktake:count') && isEditable(detail.progress) && item.result === 'LOSS'" class="btn" type="button" @click="cancelLoss(item)">取消盘亏</button>
                  <button v-if="isEmployeeWorkspace && isEditable(detail.progress) && item.result !== 'SUSPECT'" class="btn" type="button" @click="openCountAs(item, 'SUSPECT')">上报异常</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result === 'SUSPECT' && !item.exceptionResolved" class="btn" type="button" @click="resolveException(item)">处理异常</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'APPROVED')">通过</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'REJECTED')">驳回</button>
                </td>
              </tr>
              <tr v-if="!detailItems.length" class="empty-row"><td colspan="7">当前筛选条件下没有资产。</td></tr>
            </tbody>
          </table>
          </div>
        </div>
        <div v-if="detailTab === 'employees' && !isEmployeeWorkspace" class="table-wrap stocktake-items">
          <table><thead><tr><th>使用人</th><th>部门</th><th>已盘 / 应盘</th><th>未盘</th><th>存疑</th><th>盘盈 / 盘亏</th><th>提交时间</th><th>操作</th></tr></thead><tbody>
            <tr v-for="person in employeeProgressRows" :key="person.subject"><td><strong>{{ person.name }}</strong></td><td>{{ person.department }}</td><td>{{ person.counted }} / {{ person.total }}</td><td>{{ person.pending }}</td><td>{{ person.suspect }}</td><td>{{ person.gain }} / {{ person.loss }}</td><td>{{ person.submittedAt ? person.submittedAt.replace('T', ' ').slice(0, 16) : '未提交' }}</td><td><button class="btn" type="button" @click="showEmployeeAssets(person.subject)">查看资产</button></td></tr>
            <tr v-if="!employeeProgressRows.length" class="empty-row"><td colspan="8">暂无使用人盘点记录。</td></tr>
          </tbody></table>
        </div>
        <div v-if="detailTab === 'exceptions' && !isEmployeeWorkspace" class="table-wrap stocktake-items">
          <table><thead><tr><th>资产</th><th>使用人</th><th>异常说明</th><th>上报时间</th><th>处理状态</th><th>操作</th></tr></thead><tbody>
            <tr v-for="item in exceptionItems" :key="item.assetId"><td><strong>{{ item.name }}</strong><div class="panel-subtitle mono">{{ item.assetCode || item.assetId }}</div></td><td>{{ item.owner || '未分配' }}</td><td>{{ item.note || '-' }}</td><td>{{ item.countedAt ? String(item.countedAt).replace('T', ' ').slice(0, 16) : '-' }}</td><td><span class="tag" :class="item.exceptionResolved ? 'success' : 'warning'">{{ item.exceptionResolved ? '已处理' : '待处理' }}</span><div v-if="item.exceptionNote" class="panel-subtitle">{{ item.exceptionNote }}</div></td><td><button v-if="!item.exceptionResolved && isEditable(detail.progress)" class="btn" type="button" @click="resolveException(item)">异常处理</button><button class="btn" type="button" @click="openCount(item)">查看资产</button></td></tr>
            <tr v-if="!exceptionItems.length" class="empty-row"><td colspan="6">没有待处理的异常。</td></tr>
          </tbody></table>
        </div>
        <section v-if="detailTab === 'settlement' && !isEmployeeWorkspace" class="stocktake-settlement">
          <div class="stocktake-settlement-summary"><div><span>盘盈</span><strong>{{ settlementItems.filter(item => item.result === 'GAIN').length }}</strong></div><div><span>盘亏</span><strong>{{ settlementItems.filter(item => item.result === 'LOSS').length }}</strong></div><div><span>待审核</span><strong>{{ detail.pendingReview || 0 }}</strong></div></div>
          <div class="table-wrap stocktake-items"><table><thead><tr><th>资产</th><th>盈亏结果</th><th>审核状态</th><th>处理状态</th></tr></thead><tbody><tr v-for="item in settlementItems" :key="item.assetId"><td><strong>{{ item.name }}</strong><div class="panel-subtitle mono">{{ item.assetCode || item.assetId }}</div></td><td><span class="tag" :class="resultClass(item.result)">{{ labelResult(item.result) }}</span></td><td>{{ reviewLabel(item.reviewStatus) }}</td><td>{{ item.settlementStatus || detail.settlementStatus || '待处理' }}</td></tr><tr v-if="!settlementItems.length" class="empty-row"><td colspan="4">当前没有盘盈或盘亏资产。</td></tr></tbody></table></div>
          <div v-if="detail.progress === '待盈亏处理'" class="stocktake-settlement-actions"><span>所有结果审核通过后，确认执行盘盈入账和盘亏处置。</span><button class="btn danger" type="button" @click="settle">确认盈亏处理</button></div>
        </section>
      </template>
    </el-drawer>

    <el-dialog v-model="createOpen" class="stocktake-create-dialog" title="新增盘点单" width="min(960px, 96vw)" append-to-body>
      <template v-if="createStep === 1">
        <section class="stocktake-form-section"><h3>基础信息</h3><el-form label-position="top" class="form-grid business-form"><el-form-item label="盘点名称" required><el-input v-model="createForm.name" maxlength="128" placeholder="请输入盘点名称" /></el-form-item><el-form-item label="盘点类型"><el-radio-group v-model="createForm.type"><el-radio-button label="NORMAL">普通盘点</el-radio-button><el-radio-button label="EMPLOYEE">员工盘点</el-radio-button></el-radio-group></el-form-item><el-form-item label="盘点管理员" required><el-select v-model="createForm.managerSubject" clearable filterable :loading="stocktakeAdministratorsLoading" placeholder="请选择系统管理员" @change="selectManagerSubject" @clear="clearManager"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.subject"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="审核人" required><el-select v-model="createForm.reviewerSubject" clearable filterable :loading="stocktakeAdministratorsLoading" placeholder="请选择系统管理员" @change="selectReviewerSubject" @clear="clearReviewer"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.subject"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="计划盘点日期"><el-date-picker v-model="plannedDateRange" class="stocktake-planned-date-range" type="daterange" value-format="YYYY-MM-DD" range-separator="→" start-placeholder="开始日期" end-placeholder="结束日期" style="width: 100%" /></el-form-item></el-form></section>
        <section class="stocktake-form-section"><div class="stocktake-section-heading"><h3>盘点范围</h3></div><el-form label-position="top" class="form-grid business-form"><el-form-item label="使用公司/部门" class="stocktake-organization-scope"><el-tree-select v-model="organizationScopeSelection" :data="stocktakeOrganizationOptions" node-key="value" multiple show-checkbox check-on-click-node filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" :loading="stocktakeOrganizationLoading" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateOrganizationScope" /><span v-if="stocktakeOrganizationError" class="stocktake-organization-error">{{ stocktakeOrganizationError }}</span></el-form-item><el-form-item label="所属/承租公司"><el-select v-model="createForm.scope.ownerCompanies" multiple filterable placeholder="所属/承租公司" style="width: 100%"><el-option v-for="option in ownerCompanies" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产分类" class="stocktake-category-scope"><el-tree-select v-model="categoryScopeSelection" :data="stocktakeCategoryOptions" node-key="value" multiple show-checkbox check-on-click-node check-strictly filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateCategoryScope" /></el-form-item><el-form-item label="所在位置" class="stocktake-location-scope"><el-tree-select v-model="locationScopeSelection" :data="stocktakeLocationOptions" node-key="value" multiple show-checkbox check-on-click-node check-strictly filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="请选择" style="width: 100%" @change="updateLocationScope" /></el-form-item><el-form-item label="管理员" class="stocktake-administrator-scope"><el-select v-model="createForm.scope.administrators" multiple filterable :loading="stocktakeAdministratorsLoading" placeholder="管理员" style="width: 100%"><el-option v-for="person in stocktakeAdministratorOptions" :key="person.subject" :label="person.name" :value="person.name"><div class="standard-person-option"><strong>{{ person.name }}</strong><span>{{ person.department || person.company || person.account }}</span></div></el-option></el-select></el-form-item><el-form-item label="使用人"><el-select v-model="createForm.scope.users" multiple filterable placeholder="模糊搜索" style="width: 100%"><el-option v-for="option in users" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="购置方式"><el-select v-model="createForm.scope.purchaseMethods" multiple placeholder="请选择" style="width: 100%"><el-option v-for="option in purchaseMethods" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产状态"><el-select v-model="createForm.scope.statuses" multiple placeholder="请选择" style="width: 100%"><el-option v-for="option in statuses" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="购置/起租日期"><el-date-picker v-model="purchaseDateRange" class="stocktake-purchase-date-range" type="daterange" value-format="YYYY-MM-DD" range-separator="→" start-placeholder="开始日期" end-placeholder="结束日期" style="width: 100%" /></el-form-item></el-form><div class="stocktake-scope-preview"><span>已设置 {{ scopeFilterCount }} 个范围条件</span><strong>预计纳入 {{ scopePreviewCount }} 项当前可见资产</strong></div></section>
        <section class="stocktake-settings-grid"><div><h3>管理员端设置</h3><el-checkbox v-model="createForm.adminScanOnly">盘点管理员仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.adminPhotoOnly">盘点管理员仅允许拍照上传图片</el-checkbox></div><div><h3>图片设置</h3><el-checkbox v-model="createForm.hideHistoricalImages">不展示历史图片</el-checkbox><el-checkbox v-model="createForm.overwriteAssetImage">本次盘点上传图片覆盖原资产图片</el-checkbox></div><div v-if="createForm.type === 'EMPLOYEE'" class="stocktake-settings-wide"><h3>员工端设置</h3><el-checkbox v-model="createForm.employeeScanOnly">盘点仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.employeePhotoOnly">资产图片仅允许拍照上传图片</el-checkbox><el-checkbox v-model="createForm.allowEmployeeAdd">允许员工添加资产</el-checkbox><el-checkbox v-model="createForm.allowUnassignedEmployee">允许盘点范围内无领用资产员工参与盘点</el-checkbox><el-checkbox v-model="createForm.remindEmployee">发送盘点站内提醒</el-checkbox></div></section>
      </template>
      <section v-else class="stocktake-field-policy-step"><div class="stocktake-section-heading"><div><h3>员工盘点信息设置</h3><span>为员工端字段设置必填和修改权限</span></div><span v-if="createForm.type === 'NORMAL'" class="panel-subtitle">普通盘点无需配置，仍可直接创建。</span></div><table><thead><tr><th>盘点字段</th><th>必填</th><th>允许修改</th></tr></thead><tbody><tr v-for="[field, label] in employeeFieldDefinitions" :key="field"><td>{{ label }}</td><td><el-checkbox v-model="createForm.employeeFields[field].required" :disabled="createForm.type === 'NORMAL'" aria-label="设为必填" /></td><td><el-checkbox v-model="createForm.employeeFields[field].editable" :disabled="createForm.type === 'NORMAL'" aria-label="允许修改" /></td></tr></tbody></table></section>
      <template #footer><el-button @click="createOpen = false">取消</el-button><el-button v-if="createStep === 2" @click="createStep = 1">上一步</el-button><el-button v-if="createStep === 1" type="primary" @click="nextCreateStep">下一步</el-button><el-button v-else type="primary" :loading="submitting" @click="submitCreate">创建盘点单</el-button></template>
    </el-dialog>

    <el-dialog v-model="countOpen" :title="isGainForm ? '新增盘盈资产' : '登记盘点结果'" width="min(620px, 94vw)" append-to-body>
      <el-form label-position="top">
        <el-form-item label="盘点结果"><el-radio-group v-model="countForm.result"><template v-if="!isGainForm"><el-radio-button label="FOUND">正常</el-radio-button><el-radio-button label="SUSPECT">存疑</el-radio-button><el-radio-button label="LOSS">盘亏</el-radio-button></template><el-radio-button v-else label="GAIN">盘盈</el-radio-button></el-radio-group></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产名称" required><el-input v-model="countForm.fields.name" /></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产分类" required><el-input v-model="countForm.fields.category" /></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产位置" required><el-input v-model="countForm.fields.location" /></el-form-item>
        <template v-if="!isGainForm && isEmployeeCount()"><el-form-item v-for="[field, label] in employeeFieldDefinitions.filter(([field]) => field !== 'note')" :key="field" :label="label" :required="employeeFieldRequired(field)"><el-input v-model="countForm.fields[field]" :disabled="!employeeFieldEditable(field)" /></el-form-item></template>
        <template v-else-if="!isGainForm"><el-form-item label="盘点后位置"><el-input v-model="countForm.fields.location" /></el-form-item><el-form-item label="资产状态说明"><el-input v-model="countForm.fields.condition" /></el-form-item></template>
        <template v-if="!isGainForm && !isEmployeeCount()">
          <el-divider content-position="left">资产信息更正</el-divider>
          <div class="form-grid">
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
        <el-form-item v-if="!isGainForm && historicalImage(countTarget)" label="历史图片"><img class="stocktake-historical-image" :src="historicalImage(countTarget)" alt="资产历史图片"></el-form-item>
        <el-form-item v-if="!isGainForm" label="盘点照片" :required="requiresPhoto()"><input type="file" accept="image/png,image/jpeg" capture="environment" @change="readPhoto"></el-form-item>
        <el-form-item label="说明" :required="countForm.result === 'SUSPECT' || countForm.result === 'LOSS' || employeeFieldRequired('note')"><el-input v-model="countForm.note" type="textarea" :rows="3" :disabled="isEmployeeCount() && !employeeFieldEditable('note') && countForm.result !== 'SUSPECT' && countForm.result !== 'LOSS'" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="countOpen = false">取消</el-button><el-button type="primary" :loading="submitting" @click="submitCount">保存结果</el-button></template>
    </el-dialog>
  </section>
</template>
