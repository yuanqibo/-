<script setup lang="ts">
import { computed, nextTick, onActivated, onBeforeUnmount, onMounted, reactive, ref, toRaw } from 'vue'
import { ElMessage } from 'element-plus'
import { useSystemSettings } from '../composables/useSystemSettings'
import { usePortalSession } from '../../../core/auth/portal-session'
import { fetchPortalStore, fetchSelfServiceCandidates } from '../../assets/api/assets.api'
import { displayAssetCode, type AssetRecord, type CatalogNode } from '../../assets/types/assets'
import { getOrganizationConsole } from '../../organization/api/organization-directory.api'
import type { OrganizationNode } from '../../organization/types/organization-directory'
import type { SelfServiceItem, SelfServiceScopeRule, SelfServiceSettings, SelfServiceSignItem } from '../types/system-settings'
import { ApiError } from '../../../shared/api/http'

type TimingDefinition = { key: string; label: string; defaultValue?: boolean; disabled?: boolean }
type SignDefinition = { key: string; title: string; help: string; noticeLabel: string; defaultNoticeContent: string; defaultNoticeEnabled?: boolean; timings?: TimingDefinition[] }
type SignPage = { key: string; title: string; items: SignDefinition[] }
type SelfServiceCategoryTreeOption = {
  value: string
  label: string
  children?: SelfServiceCategoryTreeOption[]
}
type SelfServiceDepartmentTreeOption = {
  value: string
  label: string
  children?: SelfServiceDepartmentTreeOption[]
  disabled?: boolean
}
type SelectableTreeOption = {
  value: string
  children?: SelectableTreeOption[]
  disabled?: boolean
}
type SelfServiceAssetTreeOption = {
  value: string
  label: string
  children?: SelfServiceAssetTreeOption[]
}
type SelfServiceTreeSelectInstance = {
  selectRef?: {
    dropdownMenuVisible?: unknown
    focus?: () => void
    toggleMenu?: (event?: Event) => void
  }
}
type SelfServiceAssetTreeInstance = {
  setCheckedKeys?: (keys: string[]) => void
}

const { state, selfService, loadSelfService, saveSelfService } = useSystemSettings()
const { user } = usePortalSession()
const form = reactive<SelfServiceSettings>({})
const saving = ref(false)
const assetOptions = ref<AssetRecord[]>([])
const catalogCategoryOptions = ref<string[]>([])
const catalogCategoryTree = ref<CatalogNode[]>([])
const organizationDepartmentTree = ref<OrganizationNode[]>([])
const assetOptionsError = ref('')
const departmentOptionsError = ref('')
const activeSection = ref('main')
const activeSignPage = ref('assetReceive')
const signExpanded = ref(false)
const savedSnapshot = ref('')
const pageInitialized = ref(false)
const treeSelectInstances = new Map<string, SelfServiceTreeSelectInstance>()
const treeSelectReopenTimers = new Map<string, ReturnType<typeof setTimeout>>()
const treeSelectRefBindings = new Map<string, (instance: unknown) => void>()
const scopeCategoryPickerElements = new Map<string, HTMLElement>()
const scopeCategoryPickerRefBindings = new Map<string, (element: unknown) => void>()
const scopeCategoryOverflow = reactive<Record<string, boolean>>({})
const assetPoolPickerElements = new Map<string, HTMLElement>()
const assetPoolPickerRefBindings = new Map<string, (element: unknown) => void>()
const assetPoolOverflow = reactive<Record<string, boolean>>({})
const assetPoolPickers = reactive<Record<string, boolean>>({})
const assetPoolTreeInstances = new Map<string, SelfServiceAssetTreeInstance>()
const assetPoolTreeCache = new Map<string, { signature: string; options: SelfServiceAssetTreeOption[] }>()
const assetPoolAvailableIds = new WeakMap<SelfServiceScopeRule, Set<string>>()
const canUpdate = computed(() => (user.value?.permissionCodes || []).includes('asset:self_service:update'))
const assetCategoryOptions = computed(() => [...new Set([
  ...catalogCategoryOptions.value,
  ...assetOptions.value.map((asset) => asset.category.trim()).filter(Boolean)
])].sort((left, right) => left.localeCompare(right, 'zh-CN')))
const selectedCategoryValuesForTree = computed(() => [
  'receiveAsset', 'borrowAsset',
].flatMap((key) => {
  const item = form[key] as SelfServiceItem | undefined
  return [
    ...(item?.categories || []),
    ...(item?.scopeRules || [])
      .filter((rule) => rule.assetSelectorType === 'categories')
      .flatMap((rule) => rule.assetValues || [])
  ]
}))
const buildCategoryTree = (nodes: CatalogNode[]): SelfServiceCategoryTreeOption[] => nodes.flatMap((node) => {
  const value = String(node.name || '').trim()
  if (!value) return []
  const children = buildCategoryTree(node.children || [])
  return [{ value, label: value, ...(children.length ? { children } : {}) }]
})
const categoryTreeContains = (nodes: SelfServiceCategoryTreeOption[], value: string): boolean => nodes.some((node) => (
  node.value === value || categoryTreeContains(node.children || [], value)
))
const categoryTreeOptions = computed<SelfServiceCategoryTreeOption[]>(() => {
  const configured = buildCategoryTree(catalogCategoryTree.value)
  const result = [...configured]
  const fallbackValues = [...assetCategoryOptions.value, ...selectedCategoryValuesForTree.value]
  fallbackValues.filter(Boolean).forEach((value) => {
    if (!categoryTreeContains(result, value)) result.push({ value, label: value })
  })
  return result
})
const selectedDepartmentValuesForTree = computed(() => ['receiveAsset', 'borrowAsset'].flatMap((key) => {
  const item = form[key] as SelfServiceItem | undefined
  return (item?.scopeRules || [])
    .filter((rule) => rule.audienceType === 'department')
    .flatMap((rule) => rule.audienceValues || [])
}))
const buildDepartmentTree = (nodes: OrganizationNode[]): SelfServiceDepartmentTreeOption[] => nodes.flatMap((node) => {
  const value = String(node.unionId || node.externalId || node.name || '').trim()
  const label = String(node.name || node.fullPath || value).trim()
  if (!value || !label) return []
  const children = buildDepartmentTree(node.children || [])
  const nodeType = String(node.nodeType || '').trim().toLowerCase()
  const isNonDepartmentLeaf = !children.length && nodeType && !nodeType.includes('department')
  return [{ value, label, ...(children.length ? { children } : {}), ...(isNonDepartmentLeaf ? { disabled: true } : {}) }]
})
const departmentTreeContains = (nodes: SelfServiceDepartmentTreeOption[], value: string): boolean => nodes.some((node) => (
  node.value === value || departmentTreeContains(node.children || [], value)
))
const departmentTreeOptions = computed<SelfServiceDepartmentTreeOption[]>(() => {
  const result = buildDepartmentTree(organizationDepartmentTree.value)
  selectedDepartmentValuesForTree.value.filter(Boolean).forEach((value) => {
    if (!departmentTreeContains(result, value)) result.push({ value, label: value })
  })
  return result
})
const normalizeTreeSelection = (nodes: SelectableTreeOption[], values: string[]): string[] => {
  const selected = new Set(values.map((value) => String(value || '').trim()).filter(Boolean))
  const isFullySelected = (node: SelectableTreeOption): boolean => {
    if (node.disabled) return true
    if (selected.has(node.value)) return true
    const children = node.children || []
    return children.length > 0 && children.every(isFullySelected)
  }
  const visit = (node: SelectableTreeOption): string[] => {
    if (node.disabled) return []
    if (selected.has(node.value) || isFullySelected(node)) return [node.value]
    return (node.children || []).flatMap(visit)
  }
  const normalized = nodes.flatMap(visit)
  selected.forEach((value) => {
    if (!normalized.includes(value) && !categoryTreeContains(nodes as SelfServiceCategoryTreeOption[], value)) normalized.push(value)
  })
  return [...new Set(normalized)]
}
const normalizeCategorySelection = (key: string): void => {
  const item = ensureItem(key)
  item.categories = normalizeTreeSelection(categoryTreeOptions.value, item.categories || [])
}
const normalizeDepartmentSelection = (rule: SelfServiceScopeRule): void => {
  rule.audienceValues = normalizeTreeSelection(departmentTreeOptions.value, rule.audienceValues || [])
}
const treeSelectKey = (kind: string, key: string, index?: number): string => `${kind}:${key}:${index ?? ''}`
const setTreeSelectRef = (key: string, instance: unknown): void => {
  if (instance && typeof instance === 'object') treeSelectInstances.set(key, instance as SelfServiceTreeSelectInstance)
  else {
    treeSelectInstances.delete(key)
    treeSelectRefBindings.delete(key)
  }
}
const bindTreeSelectRef = (key: string): ((instance: unknown) => void) => {
  const existing = treeSelectRefBindings.get(key)
  if (existing) return existing
  const binding = (instance: unknown): void => setTreeSelectRef(key, instance)
  treeSelectRefBindings.set(key, binding)
  return binding
}
const setScopeCategoryPickerRef = (key: string, element: unknown): void => {
  if (element instanceof HTMLElement) scopeCategoryPickerElements.set(key, element)
  else scopeCategoryPickerElements.delete(key)
}
const bindScopeCategoryPickerRef = (key: string): ((element: unknown) => void) => {
  const existing = scopeCategoryPickerRefBindings.get(key)
  if (existing) return existing
  const binding = (element: unknown): void => setScopeCategoryPickerRef(key, element)
  scopeCategoryPickerRefBindings.set(key, binding)
  return binding
}
const refreshScopeCategoryOverflow = (key: string): void => {
  void nextTick(() => {
    const selection = scopeCategoryPickerElements.get(key)?.querySelector<HTMLElement>('.el-select__selection')
    scopeCategoryOverflow[key] = Boolean(selection && selection.scrollHeight > selection.clientHeight + 1)
  })
}
const refreshAllScopeCategoryOverflows = (): void => {
  scopeDefinitions.value.forEach((definition) => refreshScopeCategoryOverflow(definition.key))
}
const scopeCategoryHasOverflow = (key: string): boolean => Boolean(scopeCategoryOverflow[key])
const openTreeSelectMenu = (key: string): void => {
  const select = treeSelectInstances.get(key)?.selectRef
  if (!select || treeSelectIsVisible(select.dropdownMenuVisible)) return
  select.focus?.()
  select.toggleMenu?.()
}
const setAssetPoolPickerRef = (key: string, element: unknown): void => {
  if (element instanceof HTMLElement) assetPoolPickerElements.set(key, element)
  else assetPoolPickerElements.delete(key)
}
const bindAssetPoolPickerRef = (key: string): ((element: unknown) => void) => {
  const existing = assetPoolPickerRefBindings.get(key)
  if (existing) return existing
  const binding = (element: unknown): void => setAssetPoolPickerRef(key, element)
  assetPoolPickerRefBindings.set(key, binding)
  return binding
}
const refreshAssetPoolOverflow = (key: string): void => {
  void nextTick(() => {
    const values = assetPoolPickerElements.get(key)?.querySelector<HTMLElement>('.self-service-asset-pool-values')
    assetPoolOverflow[key] = Boolean(values && values.scrollHeight > values.clientHeight + 1)
  })
}
const refreshAllAssetPoolOverflows = (): void => {
  scopeDefinitions.value.forEach((definition) => {
    ensureScopeRules(definition.key).forEach((_, index) => refreshAssetPoolOverflow(treeSelectKey('asset', definition.key, index)))
  })
}
const assetPoolHasOverflow = (key: string): boolean => Boolean(assetPoolOverflow[key])
const openAssetPoolPicker = (key: string): void => { assetPoolPickers[key] = true }
const setAssetPoolTreeRef = (key: string, instance: unknown): void => {
  if (instance && typeof instance === 'object') assetPoolTreeInstances.set(key, instance as SelfServiceAssetTreeInstance)
  else assetPoolTreeInstances.delete(key)
}
const bindAssetPoolTreeRef = (key: string) => (instance: unknown): void => setAssetPoolTreeRef(key, instance)
const assetPoolPickerVisible = (key: string): boolean => Boolean(assetPoolPickers[key])
const toggleAssetPoolPicker = (key: string): void => { assetPoolPickers[key] = !assetPoolPickerVisible(key) }
const treeSelectIsVisible = (value: unknown): boolean => {
  if (value && typeof value === 'object' && 'value' in value) return Boolean((value as { value?: unknown }).value)
  return value === true
}
const keepTreeSelectOpen = (key: string): void => {
  const previousTimer = treeSelectReopenTimers.get(key)
  if (previousTimer) clearTimeout(previousTimer)
  const timer = setTimeout(() => {
    treeSelectReopenTimers.delete(key)
    const select = treeSelectInstances.get(key)?.selectRef
    if (!select || treeSelectIsVisible(select.dropdownMenuVisible)) return
    select.focus?.()
    if (!treeSelectIsVisible(select.dropdownMenuVisible)) select.toggleMenu?.()
  }, 32)
  treeSelectReopenTimers.set(key, timer)
}
const formSnapshot = (): string => JSON.stringify(form)
const hasUnsavedChanges = computed(() => Boolean(savedSnapshot.value) && formSnapshot() !== savedSnapshot.value)

const definitions = [
  { key: 'receiveAsset', title: '自助资产领用', description: '员工可发起空闲资产领用申请。', categories: true },
  { key: 'returnAsset', title: '自助资产退还', description: '员工可选择名下领用资产进行退还。' },
  { key: 'borrowAsset', title: '自助资产借用', description: '员工可发起空闲资产借用申请。', categories: true },
  { key: 'giveBackAsset', title: '自助归还', description: '员工可选择名下借用资产进行归还。' },
  { key: 'handoverAsset', title: '自助资产交接', description: '员工可自行交接名下资产。' },
  { key: 'deviceRequest', title: '办公设备申领', description: '系统内没有满足条件的设备时发起申领。' }
]
const scopeDefinitions = computed(() => definitions.filter((item) => item.categories))

const signPages: SignPage[] = [
  { key: 'assetReceive', title: '资产领用', items: [
    { key: 'assetReceive', title: '资产领用', help: '管理员操作资产领用后，员工接收时需签字确认。', noticeLabel: '领用须知', defaultNoticeContent: '请核对资产名称、编号、配置和附件状态。确认无误后完成签字，系统将记录为本人领用。' },
    { key: 'selfReceiveAsset', title: '自助领用资产', help: '员工在申请领用资产时，可查阅领用须知。', noticeLabel: '领用须知', defaultNoticeContent: '请确认申请资产用于真实办公需要，并在接收时核对资产信息。领用后请妥善保管，按公司要求使用。', timings: [{ key: 'start', label: '发起时' }, { key: 'receive', label: '接收时' }] },
    { key: 'assetHandover', title: '资产交接', help: '管理员操作资产交接后，员工接收时需签字确认。', noticeLabel: '交接须知', defaultNoticeContent: '交接双方需确认资产状态、配件和使用责任。接收人签字后，资产责任人将同步变更。' },
    { key: 'selfHandoverAsset', title: '自助交接资产', help: '员工在交接资产时，接收员工可查阅交接须知。', noticeLabel: '交接须知', defaultNoticeContent: '请与接收员工确认资产实物、编号和状态。接收方确认后，系统将完成资产交接记录。', timings: [{ key: 'receive', label: '接收时' }] }
  ] },
  { key: 'assetBorrow', title: '资产借用', items: [
    { key: 'assetBorrow', title: '资产借用', help: '管理员操作资产借用后，员工接收时需签字确认。', noticeLabel: '借用须知', defaultNoticeContent: '请确认借用资产、预计归还日期和使用责任。借用期间请妥善保管，并按时归还。' },
    { key: 'selfBorrowAsset', title: '自助借用资产', help: '员工在申请借用资产时，可查阅借用须知。', noticeLabel: '借用须知', defaultNoticeContent: '请根据实际办公需要发起借用申请，填写预计归还时间。借用资产仅限本人使用，不得私自转借。', timings: [{ key: 'start', label: '发起时' }, { key: 'receive', label: '接收时' }] },
    { key: 'assetGiveBack', title: '资产归还', help: '管理员操作资产归还后，员工归还时需签字确认。', noticeLabel: '归还须知', defaultNoticeContent: '归还前请清点资产及配件，确认外观和功能状态。管理员确认后，资产将恢复为可用状态。' },
    { key: 'selfGiveBackAsset', title: '自助归还资产', help: '员工在归还资产时，可查阅归还须知。', noticeLabel: '归还须知', defaultNoticeContent: '请选择本人名下借用资产并确认归还信息。归还前请清理个人数据并交回相关配件。', timings: [{ key: 'return', label: '归还时' }] }
  ] },
  { key: 'materialReceive', title: '物料领用', items: [
    { key: 'materialReceive', title: '物料领用', help: '管理员操作物料领用后，员工接收时需签字确认。', noticeLabel: '领用须知', defaultNoticeContent: '请核对物料名称、规格和数量。确认无误后完成签字，系统将记录本次物料领用。' },
    { key: 'selfMaterialReceive', title: '自助领用物料', help: '员工在申请领用物料时，可查阅领用须知。', noticeLabel: '领用须知', defaultNoticeContent: '请按实际办公消耗申请物料，确认名称、规格和数量。领取后请合理使用，避免浪费。', timings: [{ key: 'start', label: '发起时' }, { key: 'receive', label: '领取时' }] }
  ] }
]

const ensureItem = (key: string): SelfServiceItem => {
  if (!form[key] || typeof form[key] !== 'object') form[key] = { enabled: false, remarkRequired: false, remarkPrompt: '' }
  const item = form[key] as SelfServiceItem
  if (['receiveAsset', 'borrowAsset', 'handoverAsset'].includes(key) && item.approvalRequired === undefined) item.approvalRequired = true
  return item
}
const audienceOptions = [
  { value: 'all', label: '全员' }, { value: 'department', label: '指定部门' }
] as const
const selectorOptions = [
  { value: 'assetIds', label: '指定资产编码' }, { value: 'locations', label: '资产位置' }
] as const
const ensureScopeRules = (key: string): SelfServiceScopeRule[] => {
  const item = ensureItem(key)
  if (!Array.isArray(item.scopeRules)) item.scopeRules = []
  return item.scopeRules
}
const scopeCategoryHint = (key: string): { tone: 'success' | 'info' | 'warning'; text: string } => {
  const item = ensureItem(key)
  const hasCategories = Boolean(item.categories?.length)
  const hasRules = ensureScopeRules(key).length > 0
  if (hasRules && hasCategories) return { tone: 'info', text: '员工需同时满足上方分类、适用人员和资产池；勾选父分类会批量勾选子分类和编码，可单独取消不需要的资产。' }
  if (hasRules) return { tone: 'info', text: '员工将按下方适用人员规则匹配资产，规则按并集生效。' }
  if (hasCategories) return { tone: 'success', text: '当前作为默认资产池生效，员工只能看到已勾选分类及其子分类的空闲资产。' }
  return { tone: 'warning', text: '当前没有资产分类，也没有范围规则，员工将看不到可领用或借用的空闲资产。请配置资产分类或范围规则。' }
}
const rememberScopeRuleAssetPool = (key: string, rule: SelfServiceScopeRule): void => {
  assetPoolAvailableIds.set(rule, new Set(assetOptionsForScope(key).map((asset) => asset.id)))
}
const selectAllScopeRuleAssets = (key: string, rule: SelfServiceScopeRule): void => {
  const availableAssetIds = new Set(assetOptionsForScope(key).map((asset) => asset.id))
  rule.assetValues = [...availableAssetIds]
  rule.assetValuesMode = 'explicit'
  assetPoolAvailableIds.set(rule, availableAssetIds)
}
const reconcileScopeRuleAssetPool = (key: string, rule: SelfServiceScopeRule): void => {
  if (rule.assetSelectorType !== 'assetIds') return
  const availableAssetIds = new Set(assetOptionsForScope(key).map((asset) => asset.id))
  const previousAvailableIds = assetPoolAvailableIds.get(rule) || new Set<string>()
  const selected = new Set((rule.assetValues || []).filter((assetId) => availableAssetIds.has(assetId)))
  // Selecting a category is a bulk action. Only assets introduced by the
  // newly selected category are added, so earlier individual cancellations stay cancelled.
  availableAssetIds.forEach((assetId) => {
    if (!previousAvailableIds.has(assetId)) selected.add(assetId)
  })
  rule.assetValues = [...selected]
  rule.assetValuesMode = 'explicit'
  assetPoolAvailableIds.set(rule, availableAssetIds)
}
const addScopeRule = (key: string): void => {
  const rule: SelfServiceScopeRule = { enabled: true, audienceType: 'all', audienceValues: [], assetSelectorType: 'assetIds', assetValues: [], assetValuesMode: 'explicit' }
  ensureScopeRules(key).push(rule)
  selectAllScopeRuleAssets(key, rule)
  refreshAssetPoolOverflow(treeSelectKey('asset', key, ensureScopeRules(key).length - 1))
}
const removeScopeRule = (key: string, index: number): void => { ensureScopeRules(key).splice(index, 1) }
const scopeCategories = (key: string): string[] => (ensureItem(key).categories || []).map((value) => value.trim()).filter(Boolean)
const isIdleAsset = (asset: AssetRecord): boolean => asset.status === '空闲'
const flattenCategoryNames = (nodes: CatalogNode[]): string[] => nodes.flatMap((node) => [
  String(node.name || '').trim(),
  ...flattenCategoryNames(node.children || [])
]).filter(Boolean)
const categorySelectionValues = (nodes: CatalogNode[], selected: Set<string>): Set<string> => {
  const result = new Set<string>()
  const visit = (items: CatalogNode[]): void => items.forEach((node) => {
    const name = String(node.name || '').trim()
    if (!name) return
    if (selected.has(name)) {
      result.add(name)
      flattenCategoryNames(node.children || []).forEach((value) => result.add(value))
    }
    visit(node.children || [])
  })
  visit(nodes)
  selected.forEach((value) => result.add(value))
  return result
}
const assetOptionsForScope = (key: string): AssetRecord[] => {
  const categories = categorySelectionValues(catalogCategoryTree.value, new Set(scopeCategories(key)))
  return categories.size
    ? assetOptions.value.filter((asset) => isIdleAsset(asset) && categories.has(asset.category))
    : []
}
const assetPoolCategoryKey = (category: string): string => `category:${category}`
const assetPoolTreeOptions = (key: string): SelfServiceAssetTreeOption[] => {
  const availableAssets = assetOptionsForScope(key)
  const signature = [
    JSON.stringify(catalogCategoryTree.value),
    scopeCategories(key).join('\u0001'),
    availableAssets.map((asset) => [asset.id, asset.category, displayAssetCode(asset), asset.name].join('\u0002')).join('\u0001')
  ].join('\u0003')
  const cached = assetPoolTreeCache.get(key)
  if (cached?.signature === signature) return cached.options
  if (!availableAssets.length) {
    const options: SelfServiceAssetTreeOption[] = []
    assetPoolTreeCache.set(key, { signature, options })
    return options
  }
  const assetsByCategory = new Map<string, AssetRecord[]>()
  availableAssets.forEach((asset) => {
    const category = asset.category.trim()
    if (!category) return
    const items = assetsByCategory.get(category) || []
    items.push(asset)
    assetsByCategory.set(category, items)
  })
  const seenCategories = new Set<string>()
  const selectedCategories = new Set(scopeCategories(key))
  const build = (nodes: CatalogNode[], inheritedSelection = false): SelfServiceAssetTreeOption[] => nodes.flatMap((node) => {
    const category = String(node.name || '').trim()
    if (!category) return []
    const selected = inheritedSelection || selectedCategories.has(category)
    const children = build(node.children || [], selected)
    const assets = (assetsByCategory.get(category) || []).map((asset) => ({
      value: asset.id,
      label: assetOptionLabel(asset)
    }))
    if (selected) {
      if (!children.length && !assets.length) return []
      seenCategories.add(category)
      return [{ value: assetPoolCategoryKey(category), label: category, children: [...children, ...assets] }]
    }
    return children
  })
  const tree = build(catalogCategoryTree.value)
  const unlistedCategories = [...assetsByCategory.keys()]
    .filter((category) => selectedCategories.has(category) && !seenCategories.has(category))
    .map((category) => ({
      value: assetPoolCategoryKey(category),
      label: category,
      children: (assetsByCategory.get(category) || []).map((asset) => ({
        value: asset.id,
        label: assetOptionLabel(asset)
      }))
    }))
  const options = [...tree, ...unlistedCategories]
  assetPoolTreeCache.set(key, { signature, options })
  return options
}
const assetPoolCategoryLeaves = (key: string): Map<string, string[]> => {
  const result = new Map<string, string[]>()
  const visit = (node: SelfServiceAssetTreeOption): string[] => {
    const leaves = node.children?.length
      ? node.children.flatMap(visit)
      : [node.value]
    if (node.children?.length) result.set(node.value, leaves)
    return leaves
  }
  assetPoolTreeOptions(key).forEach(visit)
  return result
}
const assetPoolTopCategoryLeaves = (key: string): Map<string, string[]> => {
  const allLeaves = assetPoolCategoryLeaves(key)
  return new Map(assetPoolTreeOptions(key).map((node) => [node.value, allLeaves.get(node.value) || []]))
}
const assetPoolTagGroups = (key: string, rule: SelfServiceScopeRule): Array<{ value: string; label: string }> => {
  const selected = new Set(rule.assetValues || [])
  return [...assetPoolTopCategoryLeaves(key)].flatMap(([value, leaves]) => {
    const selectedCount = leaves.filter((leaf) => selected.has(leaf)).length
    return selectedCount ? [{ value, label: `${value.replace(/^category:/, '')}（${selectedCount}）` }] : []
  })
}
const removeAssetPoolCategory = (key: string, rule: SelfServiceScopeRule, categoryKey: string): void => {
  const leaves = new Set(assetPoolTopCategoryLeaves(key).get(categoryKey) || [])
  rule.assetValuesMode = 'explicit'
  rule.assetValues = (rule.assetValues || []).filter((value) => !leaves.has(value))
}
const handleScopeAssetTreeChange = (key: string, rule: SelfServiceScopeRule, value: unknown): void => {
  const availableIds = new Set(assetOptionsForScope(key).flatMap((asset) => [asset.id, displayAssetCode(asset)]))
  rule.assetValuesMode = 'explicit'
  rule.assetValues = [...new Set((Array.isArray(value) ? value : []).flatMap((item) => {
    const normalized = String(item || '').trim()
    return availableIds.has(normalized) ? [normalized] : []
  }))]
  const ruleIndex = ensureScopeRules(key).indexOf(rule)
  if (ruleIndex >= 0) refreshAssetPoolOverflow(treeSelectKey('asset', key, ruleIndex))
}
const handleScopeAssetTreeCheck = (key: string, rule: SelfServiceScopeRule, checkedKeys: unknown): void => {
  handleScopeAssetTreeChange(key, rule, checkedKeys)
}
const createScopeAssetTreeCheckHandler = (key: string, rule: SelfServiceScopeRule) => (
  _: unknown,
  state: { checkedKeys?: unknown }
): void => handleScopeAssetTreeCheck(key, rule, state.checkedKeys)
const removeAssetPoolCategoryFromPicker = (definitionKey: string, rule: SelfServiceScopeRule, categoryKey: string, pickerKey: string): void => {
  removeAssetPoolCategory(definitionKey, rule, categoryKey)
  assetPoolTreeInstances.get(pickerKey)?.setCheckedKeys?.(rule.assetValues || [])
  refreshAssetPoolOverflow(pickerKey)
}
const scopeAssetPlaceholder = (key: string, _rule?: SelfServiceScopeRule): string => scopeCategories(key).length
  ? '勾选父分类默认开放全部资产，可取消子分类或单个编码'
  : '请先选择上方资产分类'
const handleScopeCategoriesChange = (key: string): void => {
  ensureScopeRules(key).forEach((rule) => reconcileScopeRuleAssetPool(key, rule))
  void nextTick(() => {
    ensureScopeRules(key).forEach((rule, index) => {
      assetPoolTreeInstances.get(treeSelectKey('asset', key, index))?.setCheckedKeys?.(rule.assetValues || [])
      refreshAssetPoolOverflow(treeSelectKey('asset', key, index))
    })
    refreshScopeCategoryOverflow(treeSelectKey('scope-category', key))
  })
}
const csv = (value: string): string[] => [...new Set(value.split(/[,，、\n]/).map((item) => item.trim()).filter(Boolean))]
const scopeValuesText = (values: string[] | undefined): string => (values || []).join(', ')
const updateScopeValues = (rule: SelfServiceScopeRule, field: 'audienceValues' | 'assetValues', value: string): void => {
  if (field === 'assetValues' && rule.assetSelectorType === 'assetIds') rule.assetValuesMode = 'explicit'
  rule[field] = csv(value)
}
const scopeAudiencePlaceholder = (type: SelfServiceScopeRule['audienceType']): string => type === 'all' ? '全员生效，无需填写' : '多个值用逗号分隔'
const scopeSelectorPlaceholder = (type: SelfServiceScopeRule['assetSelectorType']): string => type === 'assetIds'
  ? '输入资产编码，多个用逗号分隔'
  : type === 'locations' ? '输入资产位置，多个用逗号分隔' : '兼容历史配置，多个用逗号分隔'
const changeScopeSelectorType = (key: string, rule: SelfServiceScopeRule, value: unknown): void => {
  const nextType = String(value || '').trim() as SelfServiceScopeRule['assetSelectorType']
  rule.assetSelectorType = nextType
  rule.assetValues = []
  rule.assetValuesMode = nextType === 'assetIds' ? 'explicit' : undefined
  if (nextType === 'assetIds') selectAllScopeRuleAssets(key, rule)
  const ruleIndex = ensureScopeRules(key).indexOf(rule)
  if (ruleIndex >= 0) refreshAssetPoolOverflow(treeSelectKey('asset', key, ruleIndex))
}
const assetOptionLabel = (item: AssetRecord): string => `${displayAssetCode(item)} · ${item.name}`
const signDefinitions = computed(() => signPages.flatMap((page) => page.items))
const definitionFor = (key: string): SignDefinition => signDefinitions.value.find((item) => item.key === key) as SignDefinition
const ensureSignItem = (key: string): SelfServiceSignItem => {
  if (!form.signSettings) form.signSettings = {}
  const definition = definitionFor(key)
  const current = form.signSettings[key]
  if (!current) {
    form.signSettings[key] = {
      employeeSign: false,
      noticeEnabled: Boolean(definition.defaultNoticeEnabled),
      noticeContent: definition.defaultNoticeContent,
      timings: Object.fromEntries((definition.timings || []).map((item) => [item.key, Boolean(item.defaultValue)]))
    }
  }
  for (const timing of definition.timings || []) {
    if (timing.disabled) form.signSettings[key].timings[timing.key] = true
    else if (form.signSettings[key].timings[timing.key] === undefined) form.signSettings[key].timings[timing.key] = Boolean(timing.defaultValue)
  }
  return form.signSettings[key]
}
const setTiming = (itemKey: string, timingKey: string, checked: boolean): void => {
  ensureSignItem(itemKey).timings[timingKey] = checked
}
const openMainSection = (): void => {
  activeSection.value = 'main'
  signExpanded.value = false
}
const openScopeSection = (): void => {
  activeSection.value = 'scope'
  signExpanded.value = false
}
const toggleSignSection = (): void => {
  activeSection.value = 'sign'
  signExpanded.value = !signExpanded.value
}
const openSignPage = (key: string): void => {
  activeSection.value = 'sign'
  activeSignPage.value = key
  signExpanded.value = true
}
const sync = (): void => {
  Object.keys(form).forEach((key) => delete form[key])
  Object.assign(form, structuredClone(toRaw(selfService.value)))
  definitions.forEach((item) => ensureItem(item.key))
  signDefinitions.value.forEach((item) => ensureSignItem(item.key))
  ;['receiveAsset', 'borrowAsset'].forEach((key) => {
    ensureScopeRules(key).forEach((rule) => rememberScopeRuleAssetPool(key, rule))
  })
  savedSnapshot.value = formSnapshot()
}
const submit = async (): Promise<void> => {
  if (saving.value) return
  saving.value = true
  const submitted = structuredClone(toRaw(form))
  try {
    await saveSelfService(submitted)
    savedSnapshot.value = JSON.stringify(submitted)
    ElMessage.success(activeSection.value === 'scope' ? '资产范围配置已保存' : activeSection.value === 'main' ? '员工自助配置已保存' : '签字设置已保存')
  }
  catch (error) {
    ElMessage.error(error instanceof ApiError && error.status === 409
      ? '配置已被其他操作更新，请刷新页面后确认再保存。'
      : error instanceof Error ? error.message : '保存失败')
  }
  finally { saving.value = false }
}
const loadPageData = async (): Promise<void> => {
  await Promise.all([
    loadSelfService(),
    fetchSelfServiceCandidates().then((items) => { assetOptions.value = items; assetOptionsError.value = '' }).catch((error) => {
      assetOptions.value = []
      assetOptionsError.value = error instanceof Error ? error.message : '空闲资产加载失败，请刷新后重试'
    }),
    fetchPortalStore().then((store) => {
      catalogCategoryTree.value = store.assetCategoryTree || []
      catalogCategoryOptions.value = flattenCategoryNames(catalogCategoryTree.value)
    }).catch(() => { catalogCategoryTree.value = []; catalogCategoryOptions.value = [] }),
    getOrganizationConsole().then((organization) => {
      organizationDepartmentTree.value = organization.roots || []
      departmentOptionsError.value = ''
    }).catch((error) => {
      organizationDepartmentTree.value = []
      departmentOptionsError.value = error instanceof Error ? error.message : 'ECP部门加载失败，请确认部门权限后刷新'
    })
  ])
  sync()
  pageInitialized.value = true
  refreshAllScopeCategoryOverflows()
  refreshAllAssetPoolOverflows()
}
onMounted(() => {
  window.addEventListener('resize', refreshAllScopeCategoryOverflows)
  window.addEventListener('resize', refreshAllAssetPoolOverflows)
  void loadPageData()
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', refreshAllScopeCategoryOverflows)
  window.removeEventListener('resize', refreshAllAssetPoolOverflows)
  treeSelectReopenTimers.forEach((timer) => clearTimeout(timer))
  treeSelectReopenTimers.clear()
  treeSelectInstances.clear()
  treeSelectRefBindings.clear()
  scopeCategoryPickerElements.clear()
  scopeCategoryPickerRefBindings.clear()
  assetPoolPickerElements.clear()
  assetPoolPickerRefBindings.clear()
  assetPoolTreeInstances.clear()
})
onActivated(() => {
  if (pageInitialized.value) void loadPageData()
})
</script>

<template>
  <div class="system-content system-full-page self-service-management self-service-vue-view">
    <aside class="self-service-panel"><div class="self-service-heading"><h2>自助管理</h2></div><div class="self-service-rule" aria-hidden="true"></div><div class="self-service-list"><button class="self-service-item" :class="{ active: activeSection === 'main' }" type="button" @click="openMainSection"><span>员工自助管理</span></button><button class="self-service-item" :class="{ active: activeSection === 'scope' }" type="button" @click="openScopeSection"><span>资产范围配置</span><small>资产池与适用人员</small></button><div class="self-service-group" :class="{ open: signExpanded }"><button class="self-service-item self-service-parent" :class="{ active: activeSection === 'sign' }" type="button" :aria-expanded="signExpanded" @click="toggleSignSection"><span>签字设置</span><span class="self-service-caret" aria-hidden="true"></span></button><div class="self-service-children"><button v-for="page in signPages" :key="page.key" class="self-service-child" :class="{ active: activeSignPage === page.key }" type="button" @click="openSignPage(page.key)">{{ page.title }}</button></div></div></div></aside>
    <el-skeleton v-if="state.loading" :rows="8" animated />
    <section v-else-if="activeSection === 'main'" class="panel self-service-config-panel">
      <form class="self-service-config-form" @submit.prevent="submit">
        <div class="self-service-config-list">
          <div v-for="definition in definitions" :key="definition.key" class="self-service-config-block">
            <div class="self-service-config-title"><h2>{{ definition.title }} <button class="self-service-help" type="button" :aria-label="definition.description">i</button></h2></div>
            <div class="self-service-config-rule" aria-hidden="true"></div>
            <div class="self-service-config-rows">
              <div class="self-service-config-row compact"><label>启用</label><el-switch v-model="ensureItem(definition.key).enabled" :disabled="!canUpdate" /></div>
              <div v-if="['receiveAsset', 'borrowAsset', 'handoverAsset'].includes(definition.key)" class="self-service-config-row compact"><label>需要管理员审批</label><el-switch v-model="ensureItem(definition.key).approvalRequired" :disabled="!canUpdate" /></div>
              <div v-if="definition.categories" class="self-service-config-row category-row"><label>自助申请资产类别</label><el-tree-select :ref="bindTreeSelectRef(treeSelectKey('main-category', definition.key))" v-model="ensureItem(definition.key).categories" class="self-service-category-select" :data="categoryTreeOptions" node-key="value" multiple show-checkbox check-on-click-node filterable persistent collapse-tags :max-collapse-tags="3" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="展开分类并选择父类或子类" :disabled="!canUpdate" @change="normalizeCategorySelection(definition.key); keepTreeSelectOpen(treeSelectKey('main-category', definition.key))" /></div>
              <div v-if="definition.key === 'deviceRequest'" class="self-service-config-row compact"><label>允许员工添加设备</label><el-switch v-model="ensureItem(definition.key).allowEmployeeAddDevice" :disabled="!canUpdate" /></div>
              <div class="self-service-config-row compact"><label>备注必填</label><el-switch v-model="ensureItem(definition.key).remarkRequired" :disabled="!canUpdate" /></div>
              <div class="self-service-config-row textarea-row"><label>备注提示语</label><div class="self-service-textarea-wrap"><textarea v-model="ensureItem(definition.key).remarkPrompt" maxlength="300" rows="3" placeholder="请输入提示语" :disabled="!canUpdate"></textarea><div class="self-service-char-count">{{ ensureItem(definition.key).remarkPrompt.length }} / 300</div></div></div>
            </div>
          </div>
        </div>
        <div class="self-service-config-actions"><button v-if="canUpdate" class="btn primary" type="submit" :disabled="saving">{{ saving ? '保存中...' : '保存' }}</button></div>
      </form>
    </section>
    <section v-else-if="activeSection === 'scope'" class="panel self-service-scope-panel">
      <div class="self-service-scope-page-header"><div><h2>资产范围配置</h2><p>为领用和借用分别配置资产池及适用人员。员工只能看到规则匹配的空闲资产，多条规则按并集生效。</p></div><div class="self-service-scope-page-actions"><span v-if="hasUnsavedChanges" class="self-service-unsaved-hint">有未保存修改</span><span v-else class="self-service-saved-hint">已保存</span><button v-if="canUpdate" class="btn primary" type="button" :disabled="saving" @click="submit">{{ saving ? '保存中...' : '保存配置' }}</button></div></div>
      <div class="self-service-scope-page-list">
        <section v-for="definition in scopeDefinitions" :key="definition.key" class="self-service-scope-page-block">
          <div class="self-service-scope-page-title"><h3>{{ definition.title }}</h3><button v-if="canUpdate" class="self-service-add-scope-rule" type="button" aria-label="＋ 添加范围规则" @click="addScopeRule(definition.key)">添加范围规则</button></div>
          <div class="self-service-scope-page-default"><span>资产分类范围</span><div class="self-service-scope-page-default-control"><div :ref="bindScopeCategoryPickerRef(treeSelectKey('scope-category', definition.key))" class="self-service-scope-category-picker"><el-tree-select :ref="bindTreeSelectRef(treeSelectKey('scope-category', definition.key))" v-model="ensureItem(definition.key).categories" class="self-service-category-select" :data="categoryTreeOptions" node-key="value" multiple show-checkbox check-on-click-node filterable persistent :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="展开分类并选择父类或子类" :disabled="!canUpdate" :title="`已选择 ${scopeCategories(definition.key).length} 个分类，父类会包含其子分类`" @change="normalizeCategorySelection(definition.key); handleScopeCategoriesChange(definition.key); keepTreeSelectOpen(treeSelectKey('scope-category', definition.key))" /><button v-if="scopeCategoryHasOverflow(treeSelectKey('scope-category', definition.key))" class="self-service-scope-category-more" type="button" aria-label="查看全部已选分类" @mousedown.prevent @click.stop="openTreeSelectMenu(treeSelectKey('scope-category', definition.key))">...</button></div><p v-if="scopeCategories(definition.key).length > 3" class="self-service-scope-category-count">已选择 {{ scopeCategories(definition.key).length }} 个分类，父类会包含其子分类。</p><p :class="['self-service-scope-category-hint', `is-${scopeCategoryHint(definition.key).tone}`]">{{ scopeCategoryHint(definition.key).text }}</p></div></div>
          <div v-if="!ensureScopeRules(definition.key).length" class="self-service-scope-page-empty">暂未配置范围规则。点击“添加范围规则”开始配置。</div>
          <div v-for="(rule, index) in ensureScopeRules(definition.key)" :key="index" class="self-service-scope-page-rule">
            <div class="self-service-scope-page-rule-row"><span>适用人员</span><el-select v-model="rule.audienceType" :disabled="!canUpdate" class="self-service-scope-select"><el-option v-for="item in audienceOptions" :key="item.value" :label="item.label" :value="item.value" /></el-select><el-tree-select v-if="rule.audienceType === 'department' && departmentTreeOptions.length" :ref="bindTreeSelectRef(treeSelectKey('department', definition.key, index))" v-model="rule.audienceValues" class="self-service-scope-audience-select" :data="departmentTreeOptions" node-key="value" multiple show-checkbox check-on-click-node filterable persistent collapse-tags :max-collapse-tags="2" collapse-tags-tooltip :default-expand-all="false" :render-after-expand="false" placement="bottom-start" placeholder="展开组织架构并选择父部门或子部门" :disabled="!canUpdate" @change="normalizeDepartmentSelection(rule); keepTreeSelectOpen(treeSelectKey('department', definition.key, index))" /><el-input v-else :model-value="scopeValuesText(rule.audienceValues)" :disabled="!canUpdate || rule.audienceType === 'all'" :placeholder="rule.audienceType === 'department' && departmentOptionsError ? departmentOptionsError : scopeAudiencePlaceholder(rule.audienceType)" @input="updateScopeValues(rule, 'audienceValues', String($event))" /></div>
            <div class="self-service-scope-page-rule-row">
              <span>资产池</span>
              <el-select v-model="rule.assetSelectorType" :disabled="!canUpdate" class="self-service-scope-select" @change="changeScopeSelectorType(definition.key, rule, $event)"><el-option v-for="item in selectorOptions" :key="item.value" :label="item.label" :value="item.value" /></el-select>
              <el-popover v-if="rule.assetSelectorType === 'assetIds'" :visible="assetPoolPickerVisible(treeSelectKey('asset', definition.key, index))" trigger="manual" placement="bottom-start" :width="500" popper-class="self-service-asset-pool-popper">
                <template #reference>
                  <div :ref="bindAssetPoolPickerRef(treeSelectKey('asset', definition.key, index))" class="self-service-scope-asset-select self-service-asset-pool-trigger" :class="{ disabled: !canUpdate || !scopeCategories(definition.key).length }" role="button" tabindex="0" :aria-expanded="assetPoolPickerVisible(treeSelectKey('asset', definition.key, index))" @click="toggleAssetPoolPicker(treeSelectKey('asset', definition.key, index))" @keydown.enter.prevent="toggleAssetPoolPicker(treeSelectKey('asset', definition.key, index))" @keydown.space.prevent="toggleAssetPoolPicker(treeSelectKey('asset', definition.key, index))">
                    <div v-if="assetPoolTagGroups(definition.key, rule).length" class="self-service-asset-pool-values">
                      <el-tag v-for="tag in assetPoolTagGroups(definition.key, rule)" :key="tag.value" :closable="canUpdate" disable-transitions @close="removeAssetPoolCategoryFromPicker(definition.key, rule, tag.value, treeSelectKey('asset', definition.key, index))">{{ tag.label }}</el-tag>
                    </div>
                    <span v-else class="self-service-asset-pool-placeholder">{{ assetOptionsError || scopeAssetPlaceholder(definition.key, rule) }}</span>
                    <button v-if="assetPoolHasOverflow(treeSelectKey('asset', definition.key, index))" class="self-service-asset-pool-more" type="button" aria-label="查看完整资产池" @mousedown.prevent @click.stop="openAssetPoolPicker(treeSelectKey('asset', definition.key, index))">...</button>
                    <span class="self-service-asset-pool-caret" aria-hidden="true"></span>
                  </div>
                </template>
                <el-tree :ref="bindAssetPoolTreeRef(treeSelectKey('asset', definition.key, index))" :data="assetPoolTreeOptions(definition.key)" node-key="value" show-checkbox check-on-click-node :default-expand-all="false" :expand-on-click-node="false" :default-checked-keys="rule.assetValues" v-on="{ check: createScopeAssetTreeCheckHandler(definition.key, rule) }" />
              </el-popover>
              <el-input v-else :model-value="scopeValuesText(rule.assetValues)" :disabled="!canUpdate" :placeholder="scopeSelectorPlaceholder(rule.assetSelectorType)" @input="updateScopeValues(rule, 'assetValues', String($event))" />
              <button v-if="canUpdate" class="link danger" type="button" @click="removeScopeRule(definition.key, index)">删除规则</button>
            </div>
          </div>
        </section>
      </div>
    </section>
    <section v-else class="panel self-service-sign-panel"><form class="self-service-sign-form" @submit.prevent="submit"><div class="self-service-sign-list"><template v-for="page in signPages" :key="page.key"><template v-if="page.key === activeSignPage"><section v-for="item in page.items" :key="item.key" class="self-service-sign-block"><div class="self-service-sign-title"><h2>{{ item.title }} <button class="self-service-help" type="button" :aria-label="item.help">i</button></h2></div><div class="self-service-sign-row"><div class="self-service-sign-label">员工签字</div><el-switch v-if="!item.timings?.length" v-model="ensureSignItem(item.key).employeeSign" :disabled="!canUpdate" /><div v-else class="self-service-sign-inline"><el-checkbox v-for="timing in item.timings" :key="timing.key" :model-value="ensureSignItem(item.key).timings[timing.key]" :disabled="!canUpdate || timing.disabled" @change="setTiming(item.key, timing.key, Boolean($event))">{{ timing.label }}</el-checkbox></div></div><div class="self-service-sign-row"><div class="self-service-sign-label">展示须知内容</div><el-checkbox v-model="ensureSignItem(item.key).noticeEnabled" :disabled="!canUpdate">{{ item.noticeLabel }}</el-checkbox></div><div class="self-service-sign-row textarea-row"><label class="self-service-sign-label">须知内容</label><div class="self-service-textarea-wrap"><textarea v-model="ensureSignItem(item.key).noticeContent" maxlength="500" rows="3" :placeholder="`请输入${item.noticeLabel}`" :disabled="!canUpdate"></textarea><div class="self-service-char-count">{{ ensureSignItem(item.key).noticeContent.length }} / 500</div></div></div></section></template></template></div><div class="self-service-config-actions"><button v-if="canUpdate" class="btn primary" type="submit" :disabled="saving">{{ saving ? '保存中...' : '保存' }}</button></div></form></section>
  </div>
</template>
