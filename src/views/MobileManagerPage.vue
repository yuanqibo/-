<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { Box, Check, Close, Connection, DataAnalysis, DocumentAdd, FullScreen, House, Picture, RefreshLeft, Search, Switch, Tickets, User } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { PortalUser } from '../core/auth/portal-context'
import { useAssets } from '../features/assets/composables/useAssets'
import StocktakeView from '../features/assets/components/StocktakeView.vue'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import AssetRequestDialog from '../features/approvals/components/AssetRequestDialog.vue'
import { searchDirectoryPeople } from '../features/assets/api/assets.api'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetCommand, type AssetOperationRecord, type AssetRecord, type DirectoryPerson } from '../features/assets/types/assets'
import type { ApprovalDecision, ApprovalRecord } from '../features/approvals/types/approval'
import { useDisposals } from '../features/disposals/composables/useDisposals'
import { buildDashboardStatusRows } from '../features/dashboard/dashboard-status'
import { extractScannedAssetCode, matchesAssetScan } from '../features/assets/composables/assetScan'
import { FeishuScanConfigurationError, FeishuScanUnavailableError, isFeishuScanCancelled, scanWithFeishu } from '../features/assets/composables/feishuScan'
import { useMobilePageTitle } from '../shared/mobilePageTitle'
import { managerLandingTarget } from '../shared/mobileLanding'

type ManagerTab = 'home' | 'workspace' | 'messages' | 'profile'
type ManagerWorkspacePanel = 'menu' | 'assets' | 'inbound' | 'receive-return' | 'borrow' | 'borrow-return' | 'handover' | 'stocktake' | 'disposals' | 'approvals'
type ManagerAssetOperation = 'receive' | 'return' | 'borrow' | 'borrow-return' | 'handover' | 'borrow-delay'
type ManagerOperationPanel = 'receive-return' | 'borrow' | 'borrow-return' | 'handover'
type ManagerUser = Omit<PortalUser, 'permissionCodes'> & { permissionCodes: readonly string[] }
type ManagerDashboardStat = { key: string; label: string; value: number; statuses: readonly string[] }
type ManagerHistoryState = {
  mobileManagerPortal: true
  activeTab: ManagerTab
  workspacePanel: ManagerWorkspacePanel
  query: string
  assetStatusFilter: string[]
  assetStatusFilterLabel: string
  detailId: string
  decisionItemId: string
  decision: ApprovalDecision
  decisionReason: string
  operation: ManagerAssetOperation
  operationAssetId: string
  receiveRequestOpen: boolean
  receiveRequestAssetPickerOpen: boolean
  borrowRequestOpen: boolean
  borrowRequestAssetPickerOpen: boolean
  giveBackRequestOpen: boolean
  giveBackRequestAssetPickerOpen: boolean
  returnRequestOpen: boolean
  returnRequestAssetPickerOpen: boolean
  handoverRequestOpen: boolean
  handoverRequestAssetPickerOpen: boolean
}

const props = defineProps<{ user: ManagerUser; landingPath?: string }>()
const emit = defineEmits<{ switchToEmployee: []; landingApplied: [] }>()
const { state, assets, disposedCount, operations, loadAssets, loadOperations, loadStore, create, command, patchAssets } = useAssets()
const { rows: approvals, load: loadApprovals, decide } = useApprovals()
const { items: disposals, load: loadDisposals, create: createDisposal, complete: completeDisposal, cancel: cancelDisposal } = useDisposals()
const activeTab = ref<ManagerTab>('home')
const workspacePanel = ref<ManagerWorkspacePanel>('menu')
const query = ref('')
const assetStatusFilter = ref<string[]>([])
const assetStatusFilterLabel = ref('')
const managerScanBusy = ref(false)
const detail = ref<AssetRecord | null>(null)
const decisionItem = ref<ApprovalRecord | null>(null)
const decision = ref<ApprovalDecision>('approve')
const decisionReason = ref('')
const deciding = ref(false)
const operation = ref<ManagerAssetOperation>('receive')
const operationAsset = ref<AssetRecord | null>(null)
const operationQuery = ref('')
const operationPeople = ref<DirectoryPerson[]>([])
const operationPeopleLoading = ref(false)
const inboundPeople = ref<DirectoryPerson[]>([])
const inboundPeopleLoading = ref(false)
const inboundImageInput = ref<HTMLInputElement | null>(null)
const operationSubmitting = ref(false)
const receiveRequestOpen = ref(false)
const receiveRequestAssetPickerOpen = ref(false)
const borrowRequestOpen = ref(false)
const borrowRequestAssetPickerOpen = ref(false)
const giveBackRequestOpen = ref(false)
const giveBackRequestAssetPickerOpen = ref(false)
const returnRequestOpen = ref(false)
const returnRequestAssetPickerOpen = ref(false)
const handoverRequestOpen = ref(false)
const handoverRequestAssetPickerOpen = ref(false)
const inboundSubmitting = ref(false)
const disposalSubmitting = ref(false)
const selectedDisposalAssetIds = ref<string[]>([])
const newInboundDraft = () => ({
  id: '', name: '', category: '', location: '', brand: '', model: '', sn: '', assetTag: '',
  owner: '', ownerSubject: '', company: props.user.company || '', department: '', receiveDate: new Date().toISOString().slice(0, 10),
  custodian: props.user.name || '', ownerCompany: props.user.company || '', condition: '正常',
  purchaseMethod: '采购', purchaseDate: new Date().toISOString().slice(0, 10), orderNo: '', unit: '台', usageMonths: '',
  price: '', rent: '', note: '', image: '', supplier: '', supplierContact: '', supplierPhone: '', warrantyDate: '', warrantyNote: ''
})
const inboundDraft = reactive(newInboundDraft())
const operationDraft = reactive({ person: '', personSubject: '', company: '', department: '', location: '', date: new Date().toISOString().slice(0, 10), expectedReturnDate: new Date().toISOString().slice(0, 10), note: '', handoverType: 'personal' as 'personal' | 'public' })
const disposalDraft = reactive({ disposalType: '报废', company: '', amount: '', fee: '', description: '', returnDate: new Date().toISOString().slice(0, 10) })
const historyReady = ref(false)
const restoringHistory = ref(false)

const pendingStatuses = new Set(['审批中', '待审批', '待执行'])
const isOaApproval = (item: ApprovalRecord): boolean => item.approvalProvider === 'OA'
const oaProcessNumber = (item: ApprovalRecord): string => {
  const number = String(item.oaProcessNumber || '').trim()
  if (number) return number
  const fallback = String(item.externalApprovalId || item.approvalNo || '').trim()
  return fallback ? `${fallback}（单号）` : '-'
}
const oaMobileStatus = (item: ApprovalRecord): string => {
  if (item.submitStatus === 'FAILED') return 'OA 提交失败，需人工核对'
  if (item.executionStatus === 'DEAD') return 'OA 已通过，资产执行失败，需人工处理'
  if (item.executionStatus === 'FAILED') return 'OA 已通过，资产执行重试中'
  if (item.oaStatus === 1) return 'OA 已通过'
  if (item.oaStatus === 2) return 'OA 已驳回'
  if (item.oaStatus === 3) return 'OA 状态未知'
  if (item.oaStatus === 0) return 'OA 待审批'
  if (item.approvalStatus === 'APPROVED' || item.status === '待执行') return 'OA 已通过，待执行'
  return item.submitStatus === 'SUBMITTED' ? '已提交 OA，待同步' : 'OA 提交中'
}
const permissions = computed(() => new Set(props.user.permissionCodes || []))
const can = (permission: string): boolean => permissions.value.has(permission)
const canAny = (...codes: string[]): boolean => codes.some(can)
const canReview = computed(() => can('asset:request:review'))
const normalizedQuery = computed(() => query.value.trim().toLowerCase())
const filteredAssets = computed(() => {
  const value = normalizedQuery.value
  return assets.value.filter((asset) => {
    if (assetStatusFilter.value.length && !assetStatusFilter.value.includes(String(asset.status || '').trim())) return false
    return !value || matchesAssetScan(asset, query.value) || [
      asset.id, displayAssetCode(asset), asset.name, asset.brand, asset.model, asset.category,
      asset.location, displayAssetOwner(asset), asset.sn, asset.assetTag
    ].some((field) => String(field || '').toLowerCase().includes(value))
  })
})
const matchesScannedAsset = (asset: AssetRecord, value: string): boolean => {
  return matchesAssetScan(asset, value)
}
const pendingApprovals = computed(() => approvals.value.filter((item) => pendingStatuses.has(String(item.status || ''))))
const locationOptions = computed(() => Array.from(new Set(assets.value.map((asset) => asset.location).filter(Boolean))).sort())
const categoryOptions = computed(() => Array.from(new Set(assets.value.map((asset) => asset.category).filter(Boolean))).sort())
const inboundCompanyOptions = computed(() => Array.from(new Set([
  props.user.company,
  ...assets.value.flatMap((asset) => [asset.company, asset.ownerCompany])
].filter((value): value is string => Boolean(value?.trim())))).sort())
const inboundCustodianOptions = computed(() => Array.from(new Set([
  props.user.name,
  ...assets.value.map((asset) => asset.custodian)
].filter((value): value is string => Boolean(value?.trim())))).sort())
const isOperationPanel = computed(() => workspacePanel.value === 'borrow-return')
const isAllocationListPage = computed(() => activeTab.value === 'workspace' && ['receive-return', 'borrow', 'borrow-return', 'handover'].includes(workspacePanel.value))
const operationLabel = computed(() => ({
  receive: '资产领用', return: '资产退库', borrow: '资产借用', 'borrow-return': '借用归还', handover: '资产交接', 'borrow-delay': '借用延期'
} as Record<ManagerAssetOperation, string>)[operation.value])
const operationStatuses: Record<ManagerAssetOperation, readonly string[]> = {
  receive: ['空闲', '闲置', '上架', '待验收'], return: ['领用'], borrow: ['空闲', '闲置', '上架', '待验收'],
  'borrow-return': ['借用', '借用中'], handover: ['领用', '借用', '借用中'], 'borrow-delay': ['借用', '借用中']
}
const operationAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return assets.value.filter((asset) => operationStatuses[operation.value].includes(displayAssetStatus(asset).trim()) && (!value || [
    asset.id, displayAssetCode(asset), asset.name, asset.category, asset.location, displayAssetOwner(asset)
  ].some((field) => String(field || '').toLowerCase().includes(value))))
})
const availableDisposalAssets = computed(() => assets.value.filter((asset) => ['空闲', '闲置', '上架', '待验收'].includes(displayAssetStatus(asset).trim())))
const dashboardStats = computed<ManagerDashboardStat[]>(() => [
  { key: 'all', label: '资产总数', value: assets.value.length, statuses: [] },
  ...buildDashboardStatusRows(assets.value, disposedCount.value).map(({ key, label, count, status, groupedStatuses }) => ({
    key,
    label,
    value: count,
    statuses: groupedStatuses || [status]
  }))
])
const receivedAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return assets.value.filter((asset) => displayAssetStatus(asset).trim() === '领用' && (!value || [
    asset.id, displayAssetCode(asset), asset.name, asset.category, asset.location, displayAssetOwner(asset)
  ].some((field) => String(field || '').toLowerCase().includes(value))))
})
const borrowedAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return assets.value.filter((asset) => displayAssetStatus(asset).trim() === '借用' && (!value || [
    asset.id, displayAssetCode(asset), asset.name, asset.category, asset.location, displayAssetOwner(asset)
  ].some((field) => String(field || '').toLowerCase().includes(value))))
})
const returnedAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return (operations?.value || [])
    .filter((record): record is AssetOperationRecord => record.type === 'RETURN')
    .filter((record) => !value || [
      record.id, record.assetId, record.assetCode, record.assetName, record.assetCategory,
      record.party, record.company, record.department, record.location, record.operator, record.date
    ].some((field) => String(field || '').toLowerCase().includes(value)))
    .sort((left, right) => String(right.createdAt || right.date || '').localeCompare(String(left.createdAt || left.date || '')))
})
const returnedBorrowAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return (operations?.value || [])
    .filter((record): record is AssetOperationRecord => record.type === 'BORROW_RETURN' && record.status === '已完成')
    .filter((record) => !value || [
      record.id, record.assetId, record.assetCode, record.assetName, record.assetCategory,
      record.party, record.company, record.department, record.location, record.operator, record.date
    ].some((field) => String(field || '').toLowerCase().includes(value)))
    .sort((left, right) => String(right.createdAt || right.date || '').localeCompare(String(left.createdAt || left.date || '')))
})
const returnRecordAsset = (record: AssetOperationRecord): AssetRecord | undefined => assets.value.find((asset) => asset.id === record.assetId)
const returnRecordName = (record: AssetOperationRecord): string => record.assetName || returnRecordAsset(record)?.name || `资产 ${record.assetId}`
const returnRecordCode = (record: AssetOperationRecord): string => record.assetCode || (returnRecordAsset(record) ? displayAssetCode(returnRecordAsset(record)) : '') || record.assetId || '-'
const displayCompanyDepartment = (company?: string, department?: string): string => [company, department].filter((value): value is string => Boolean(value?.trim())).join(' - ') || '未填写'
const handoverAssets = computed(() => {
  const value = operationQuery.value.trim().toLowerCase()
  return (operations?.value || [])
    .filter((record): record is AssetOperationRecord => record.type === 'HANDOVER')
    .filter((record) => !value || [
      record.id, record.assetId, record.assetCode, record.assetName, record.assetCategory,
      record.party, record.company, record.department, record.location, record.operator, record.date
    ].some((field) => String(field || '').toLowerCase().includes(value)))
    .sort((left, right) => String(right.createdAt || right.date || '').localeCompare(String(left.createdAt || left.date || '')))
})
const handoverRecordName = (record: AssetOperationRecord): string => record.assetName || returnRecordAsset(record)?.name || `资产 ${record.assetId}`
const handoverRecordCode = (record: AssetOperationRecord): string => record.assetCode || (returnRecordAsset(record) ? displayAssetCode(returnRecordAsset(record)) : '') || record.assetId || '-'
const managerHeader = computed(() => {
  if (activeTab.value === 'profile') return '我的'
  return ({
    assets: '资产台账', inbound: '资产入库', 'receive-return': '领用退库', borrow: '资产借用', 'borrow-return': '借用归还',
    handover: '资产交接', stocktake: '资产盘点', disposals: '资产处置', approvals: '审批中心'
  } as Partial<Record<ManagerWorkspacePanel, string>>)[workspacePanel.value] || ''
})

const managerPageTitle = computed(() => {
  if (activeTab.value === 'home') return '首页'
  if (activeTab.value === 'messages') return '消息'
  if (activeTab.value === 'profile') return '我的'
  if (workspacePanel.value === 'menu') return '工作台'
  if (workspacePanel.value === 'receive-return') return operation.value === 'return' ? '领用退库' : '领用'
  if (workspacePanel.value === 'borrow-return') return operation.value === 'borrow-delay' ? '借用延期' : '借用归还'
  return ({
    assets: '资产清单', inbound: '资产入库', borrow: '借用', handover: '交接',
    stocktake: '资产盘点', disposals: '资产处置', approvals: '审批处理'
  } as Partial<Record<ManagerWorkspacePanel, string>>)[workspacePanel.value] || '工作台'
})
useMobilePageTitle(managerPageTitle)

const managerHistoryState = (): ManagerHistoryState => ({
  mobileManagerPortal: true,
  activeTab: activeTab.value,
  workspacePanel: workspacePanel.value,
  query: query.value,
  assetStatusFilter: [...assetStatusFilter.value],
  assetStatusFilterLabel: assetStatusFilterLabel.value,
  detailId: detail.value?.id || '',
  decisionItemId: decisionItem.value?.id || '',
  decision: decision.value,
  decisionReason: decisionReason.value,
  operation: operation.value,
  operationAssetId: operationAsset.value?.id || '',
  receiveRequestOpen: receiveRequestOpen.value,
  receiveRequestAssetPickerOpen: receiveRequestAssetPickerOpen.value,
  borrowRequestOpen: borrowRequestOpen.value,
  borrowRequestAssetPickerOpen: borrowRequestAssetPickerOpen.value,
  giveBackRequestOpen: giveBackRequestOpen.value,
  giveBackRequestAssetPickerOpen: giveBackRequestAssetPickerOpen.value,
  returnRequestOpen: returnRequestOpen.value,
  returnRequestAssetPickerOpen: returnRequestAssetPickerOpen.value,
  handoverRequestOpen: handoverRequestOpen.value,
  handoverRequestAssetPickerOpen: handoverRequestAssetPickerOpen.value
})
const isManagerHistoryState = (value: unknown): value is ManagerHistoryState => {
  return Boolean(value && typeof value === 'object' && (value as { mobileManagerPortal?: unknown }).mobileManagerPortal === true)
}
const replaceManagerHistory = (): void => {
  if (!historyReady.value || typeof window === 'undefined') return
  window.history.replaceState(managerHistoryState(), '')
}
const navigateManager = (action: () => void): void => {
  if (!historyReady.value || typeof window === 'undefined') {
    action()
    return
  }
  replaceManagerHistory()
  action()
  window.history.pushState(managerHistoryState(), '')
}
const restoreManagerHistory = async (state: ManagerHistoryState): Promise<void> => {
  restoringHistory.value = true
  activeTab.value = state.activeTab
  workspacePanel.value = state.workspacePanel
  query.value = state.query
  assetStatusFilter.value = Array.isArray(state.assetStatusFilter) ? state.assetStatusFilter.filter((status): status is string => typeof status === 'string') : []
  assetStatusFilterLabel.value = typeof state.assetStatusFilterLabel === 'string' ? state.assetStatusFilterLabel : ''
  detail.value = state.detailId ? assets.value.find((asset) => asset.id === state.detailId) || null : null
  decisionItem.value = state.decisionItemId ? approvals.value.find((item) => item.id === state.decisionItemId) || null : null
  decision.value = state.decision
  decisionReason.value = state.decisionReason
  operation.value = state.operation
  operationAsset.value = state.operationAssetId ? assets.value.find((asset) => asset.id === state.operationAssetId) || null : null
  receiveRequestOpen.value = Boolean(state.receiveRequestOpen)
  receiveRequestAssetPickerOpen.value = Boolean(state.receiveRequestAssetPickerOpen)
  borrowRequestOpen.value = Boolean(state.borrowRequestOpen)
  borrowRequestAssetPickerOpen.value = Boolean(state.borrowRequestAssetPickerOpen)
  giveBackRequestOpen.value = Boolean(state.giveBackRequestOpen)
  giveBackRequestAssetPickerOpen.value = Boolean(state.giveBackRequestAssetPickerOpen)
  returnRequestOpen.value = Boolean(state.returnRequestOpen)
  returnRequestAssetPickerOpen.value = Boolean(state.returnRequestAssetPickerOpen)
  handoverRequestOpen.value = Boolean(state.handoverRequestOpen)
  handoverRequestAssetPickerOpen.value = Boolean(state.handoverRequestAssetPickerOpen)
  await nextTick()
  restoringHistory.value = false
}
const handleManagerPopState = (event: PopStateEvent): void => {
  if (isManagerHistoryState(event.state)) void restoreManagerHistory(event.state)
}
const closeCurrentLayer = (): void => {
  if (historyReady.value && typeof window !== 'undefined' && isManagerHistoryState(window.history.state)) {
    window.history.back()
    return
  }
  detail.value = null
  operationAsset.value = null
  receiveRequestAssetPickerOpen.value = false
  receiveRequestOpen.value = false
  borrowRequestAssetPickerOpen.value = false
  borrowRequestOpen.value = false
  giveBackRequestAssetPickerOpen.value = false
  giveBackRequestOpen.value = false
  returnRequestAssetPickerOpen.value = false
  returnRequestOpen.value = false
  handoverRequestAssetPickerOpen.value = false
  handoverRequestOpen.value = false
  closeDecision()
}

const loadManagerData = async (): Promise<void> => {
  await Promise.all([loadAssets(true), loadOperations?.(true), loadStore?.(), loadApprovals()])
}
const openManagerTab = (tab: ManagerTab): void => {
  if (activeTab.value === tab && (tab !== 'workspace' || workspacePanel.value === 'menu')) return
  navigateManager(() => {
    activeTab.value = tab
    operationAsset.value = null
    if (tab === 'workspace') workspacePanel.value = 'menu'
  })
}
const openWorkspacePanel = (panel: Exclude<ManagerWorkspacePanel, 'menu'>): void => {
  navigateManager(() => {
    activeTab.value = 'workspace'
    workspacePanel.value = panel
    operationAsset.value = null
    operationQuery.value = ''
    if (panel === 'assets') {
      query.value = ''
      assetStatusFilter.value = []
      assetStatusFilterLabel.value = ''
    }
    if (panel === 'receive-return') operation.value = 'receive'
    if (panel === 'borrow') operation.value = 'borrow'
    if (panel === 'borrow-return') operation.value = 'borrow-return'
    if (panel === 'handover') operation.value = 'handover'
  })
  if (panel === 'disposals') void loadDisposals(true).catch(() => undefined)
}
const applyLandingPath = (): void => {
  if (!props.landingPath) return
  const target = managerLandingTarget(props.landingPath)
  emit('landingApplied')
  if (!target) return
  openWorkspacePanel(target.panel)
  if (target.operation) operation.value = target.operation
}
watch(() => props.landingPath, (value) => { if (value) applyLandingPath() })
const operationPanels: Record<ManagerAssetOperation, ManagerOperationPanel> = {
  receive: 'receive-return',
  return: 'receive-return',
  borrow: 'borrow',
  'borrow-return': 'borrow-return',
  handover: 'handover',
  'borrow-delay': 'borrow-return'
}
const operationPanel = (next: ManagerAssetOperation): ManagerOperationPanel => operationPanels[next]
const openWorkspaceOperation = (next: ManagerAssetOperation): void => {
  if (!canRunOperation(next)) {
    ElMessage.warning('当前 ECP 账号没有该资产操作权限')
    return
  }
  navigateManager(() => {
    activeTab.value = 'workspace'
    workspacePanel.value = operationPanel(next)
    operation.value = next
    operationAsset.value = null
    operationQuery.value = ''
  })
  if (next === 'return' || next === 'borrow-return' || next === 'handover') void loadOperations?.(true)
}
const openReceiveRequest = (): void => {
  if (!can('asset:request:create')) {
    ElMessage.warning('当前 ECP 账号没有新增领用单权限')
    return
  }
  detail.value = null
  navigateManager(() => {
    receiveRequestOpen.value = true
    receiveRequestAssetPickerOpen.value = false
  })
}
const openReturnForAsset = (asset: AssetRecord): void => {
  if (!canRunOperation('return')) return
  navigateManager(() => {
    operation.value = 'return'
    resetOperationDraft(asset)
    operationAsset.value = asset
  })
}
const setReceiveRequestOpen = (value: boolean): void => {
  if (value) {
    receiveRequestOpen.value = true
    return
  }
  if (receiveRequestOpen.value) closeCurrentLayer()
}
const setReceiveRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateManager(() => { receiveRequestAssetPickerOpen.value = true })
    return
  }
  if (receiveRequestAssetPickerOpen.value) closeCurrentLayer()
}
const reloadAfterReceiveRequest = (): void => {
  detail.value = null
  void loadManagerData()
}
const openBorrowRequest = (): void => {
  if (!can('asset:request:create')) {
    ElMessage.warning('当前 ECP 账号没有新增借用单权限')
    return
  }
  detail.value = null
  navigateManager(() => {
    borrowRequestOpen.value = true
    borrowRequestAssetPickerOpen.value = false
  })
}
const setBorrowRequestOpen = (value: boolean): void => {
  if (value) {
    borrowRequestOpen.value = true
    return
  }
  if (borrowRequestOpen.value) closeCurrentLayer()
}
const setBorrowRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateManager(() => { borrowRequestAssetPickerOpen.value = true })
    return
  }
  if (borrowRequestAssetPickerOpen.value) closeCurrentLayer()
}
const reloadAfterBorrowRequest = (): void => {
  detail.value = null
  void loadManagerData()
}
const openGiveBackRequest = (): void => {
  if (!can('asset:request:create')) {
    ElMessage.warning('当前 ECP 账号没有新增归还单权限')
    return
  }
  detail.value = null
  navigateManager(() => {
    giveBackRequestOpen.value = true
    giveBackRequestAssetPickerOpen.value = false
  })
}
const setGiveBackRequestOpen = (value: boolean): void => {
  if (value) {
    giveBackRequestOpen.value = true
    return
  }
  if (giveBackRequestOpen.value) closeCurrentLayer()
}
const setGiveBackRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateManager(() => { giveBackRequestAssetPickerOpen.value = true })
    return
  }
  if (giveBackRequestAssetPickerOpen.value) closeCurrentLayer()
}
const reloadAfterGiveBackRequest = (): void => {
  detail.value = null
  void loadManagerData()
}
const openReturnRequest = (): void => {
  if (!can('asset:request:create')) {
    ElMessage.warning('当前 ECP 账号没有新增退库单权限')
    return
  }
  detail.value = null
  navigateManager(() => {
    returnRequestOpen.value = true
    returnRequestAssetPickerOpen.value = false
  })
}
const setReturnRequestOpen = (value: boolean): void => {
  if (value) {
    returnRequestOpen.value = true
    return
  }
  if (returnRequestOpen.value) closeCurrentLayer()
}
const setReturnRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateManager(() => { returnRequestAssetPickerOpen.value = true })
    return
  }
  if (returnRequestAssetPickerOpen.value) closeCurrentLayer()
}
const reloadAfterReturnRequest = (): void => {
  detail.value = null
  void loadManagerData()
}
const openHandoverRequest = (): void => {
  if (!can('asset:request:create')) {
    ElMessage.warning('当前 ECP 账号没有新增交接单权限')
    return
  }
  detail.value = null
  navigateManager(() => {
    handoverRequestOpen.value = true
    handoverRequestAssetPickerOpen.value = false
  })
}
const setHandoverRequestOpen = (value: boolean): void => {
  if (value) {
    handoverRequestOpen.value = true
    return
  }
  if (handoverRequestOpen.value) closeCurrentLayer()
}
const setHandoverRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateManager(() => { handoverRequestAssetPickerOpen.value = true })
    return
  }
  if (handoverRequestAssetPickerOpen.value) closeCurrentLayer()
}
const reloadAfterHandoverRequest = (): void => {
  detail.value = null
  void loadManagerData()
}
const openAssetLedgerForStatus = (item: ManagerDashboardStat): void => {
  if (!can('asset:item:view')) {
    ElMessage.warning('当前 ECP 账号没有资产台账查看权限')
    return
  }
  navigateManager(() => {
    activeTab.value = 'workspace'
    workspacePanel.value = 'assets'
    query.value = ''
    assetStatusFilter.value = [...item.statuses]
    assetStatusFilterLabel.value = item.label === '资产总数' ? '' : item.label
    detail.value = null
    operationAsset.value = null
  })
}
const clearAssetStatusFilter = (): void => {
  assetStatusFilter.value = []
  assetStatusFilterLabel.value = ''
}
const openDetail = (asset: AssetRecord): void => {
  navigateManager(() => { detail.value = asset })
}
const scanAssetLedger = async (): Promise<void> => {
  if (managerScanBusy.value) return
  managerScanBusy.value = true
  try {
    const value = await scanWithFeishu()
    const code = extractScannedAssetCode(value)
    if (!code) {
      ElMessage.info('飞书没有返回扫码内容')
      return
    }
    clearAssetStatusFilter()
    query.value = code
    const matches = assets.value.filter((asset) => matchesScannedAsset(asset, code))
    if (matches.length === 1) openDetail(matches[0])
    else if (matches.length > 1) ElMessage.warning('扫码内容匹配多项资产，请检查资产编码')
    else ElMessage.warning('未找到匹配的资产，请检查编码')
  } catch (error) {
    if (error instanceof FeishuScanUnavailableError) ElMessage.warning('请在飞书客户端中使用扫一扫')
    else if (error instanceof FeishuScanConfigurationError) ElMessage.warning('飞书扫码服务未配置完成，请联系管理员')
    else if (!isFeishuScanCancelled(error)) ElMessage.warning('扫码失败，请重试')
  } finally {
    managerScanBusy.value = false
  }
}
const statusClass = (status: string): string => {
  if (['退还中', '退库审批中', '退库'].includes(status)) return 'is-returning'
  if (['交接中', '交接审批中', '交接待签字'].includes(status)) return 'is-handover'
  if (['报修中', '维修中', '维修'].includes(status)) return 'is-repairing'
  if (['归还中', '借用归还中', '归还审批中'].includes(status)) return 'is-borrow-returning'
  if (['空闲', '上架', '闲置'].includes(status)) return 'is-idle'
  if (['领用', '借用', '借用中'].includes(status)) return 'is-used'
  if (pendingStatuses.has(status)) return 'is-pending'
  return 'is-other'
}
const canRunOperation = (action: ManagerAssetOperation): boolean => ({
  receive: canAny('asset:receive_return:receive', 'asset:item:receive'),
  return: canAny('asset:receive_return:return', 'asset:item:return'),
  borrow: canAny('asset:borrow_return:borrow', 'asset:item:borrow'),
  'borrow-return': canAny('asset:borrow_return:return', 'asset:item:borrowReturn'),
  handover: canAny('asset:receive_return:handover', 'asset:item:handover'),
  'borrow-delay': can('asset:borrow_return:extend')
}[action])
const selectOperation = (next: ManagerAssetOperation): void => {
  if (!canRunOperation(next)) return
  operation.value = next
  operationQuery.value = ''
}
const needsOperationPerson = computed(() => ['receive', 'borrow', 'handover'].includes(operation.value)
  && !(operation.value === 'handover' && operationDraft.handoverType === 'public'))
const resetOperationDraft = (asset: AssetRecord): void => {
  Object.assign(operationDraft, {
    person: '', personSubject: '', company: asset.company || props.user.company || '', department: '', location: asset.location || '',
    date: new Date().toISOString().slice(0, 10), expectedReturnDate: asset.expectedReturnDate || new Date().toISOString().slice(0, 10), note: '', handoverType: 'personal'
  })
  operationPeople.value = []
}
const openOperation = (asset: AssetRecord): void => {
  if (!canRunOperation(operation.value)) return
  navigateManager(() => {
    resetOperationDraft(asset)
    operationAsset.value = asset
  })
}
const lookupOperationPeople = async (): Promise<void> => {
  operationDraft.personSubject = ''
  const keyword = operationDraft.person.trim()
  if (keyword.length < 2) {
    operationPeople.value = []
    return
  }
  operationPeopleLoading.value = true
  try { operationPeople.value = await searchDirectoryPeople(keyword) }
  catch { operationPeople.value = [] }
  finally { operationPeopleLoading.value = false }
}
const selectOperationPerson = (person: DirectoryPerson): void => {
  operationDraft.person = person.name
  operationDraft.personSubject = person.subject
  operationDraft.company = person.company || operationDraft.company
  operationDraft.department = person.department || ''
  operationPeople.value = []
}
const lookupInboundPeople = async (): Promise<void> => {
  inboundDraft.ownerSubject = ''
  const keyword = inboundDraft.owner.trim()
  if (keyword.length < 2) {
    inboundPeople.value = []
    return
  }
  inboundPeopleLoading.value = true
  try { inboundPeople.value = await searchDirectoryPeople(keyword) }
  catch { inboundPeople.value = [] }
  finally { inboundPeopleLoading.value = false }
}
const selectInboundPerson = (person: DirectoryPerson): void => {
  inboundDraft.owner = person.name
  inboundDraft.ownerSubject = person.subject
  inboundDraft.company = person.company || inboundDraft.company
  inboundDraft.department = person.department || ''
  inboundPeople.value = []
}
const openInboundImagePicker = (): void => inboundImageInput.value?.click()
const readInboundImage = (event: Event): void => {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!['image/jpeg', 'image/png'].includes(file.type)) {
    ElMessage.warning('请选择 PNG 或 JPEG 图片')
    return
  }
  if (file.size > 500 * 1024) {
    ElMessage.warning('资产图片不能超过 500KB')
    return
  }
  const reader = new FileReader()
  reader.onload = () => { inboundDraft.image = String(reader.result || '') }
  reader.onerror = () => { ElMessage.error('资产图片读取失败') }
  reader.readAsDataURL(file)
}
const clearInboundImage = (): void => { inboundDraft.image = '' }
const submitOperation = async (): Promise<void> => {
  const asset = operationAsset.value
  if (!asset || operationSubmitting.value || !canRunOperation(operation.value)) return
  if (needsOperationPerson.value && !operationDraft.personSubject) {
    ElMessage.warning('请搜索并选择 ECP 人员')
    return
  }
  if (!operationDraft.location.trim()) {
    ElMessage.warning('请填写资产位置')
    return
  }
  if (operation.value === 'borrow' && !operationDraft.expectedReturnDate) {
    ElMessage.warning('请填写预计归还日期')
    return
  }
  operationSubmitting.value = true
  try {
    const fields: Record<string, unknown> = {
      location: operationDraft.location.trim(), date: operationDraft.date, note: operationDraft.note.trim(), operator: props.user.name || ''
    }
    if (operation.value === 'receive') Object.assign(fields, { receiver: operationDraft.person, receiverSubject: operationDraft.personSubject, company: operationDraft.company, department: operationDraft.department })
    if (operation.value === 'borrow') Object.assign(fields, { borrower: operationDraft.person, borrowerSubject: operationDraft.personSubject, company: operationDraft.company, department: operationDraft.department, expectedReturnDate: operationDraft.expectedReturnDate })
    if (operation.value === 'borrow-delay') Object.assign(fields, { expectedReturnDate: operationDraft.expectedReturnDate })
    if (operation.value === 'handover') Object.assign(fields, {
      receiver: operationDraft.handoverType === 'public' ? '公共区域' : operationDraft.person,
      receiverSubject: operationDraft.handoverType === 'public' ? '' : operationDraft.personSubject,
      handoverType: operationDraft.handoverType === 'public' ? '公共交接' : '员工交接', company: operationDraft.company, department: operationDraft.department
    })
    await command(operation.value as AssetCommand, [asset.id], fields, {
      optimistic: true,
      onError: (error: unknown) => ElMessage.error(error instanceof Error ? error.message : `${operationLabel.value}失败，已恢复原状态`)
    })
    if (detail.value?.id === asset.id) detail.value = null
    operationAsset.value = null
    // The visible row is updated locally; the authoritative write reconciles
    // in the background without reloading the full asset catalog.
    ElMessage.success(`${operationLabel.value}已完成`)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : `${operationLabel.value}失败`)
  } finally {
    operationSubmitting.value = false
  }
}
const submitInbound = async (): Promise<void> => {
  if (inboundSubmitting.value || !can('asset:item:create')) return
  if (!inboundDraft.name.trim() || !inboundDraft.category.trim() || !inboundDraft.location.trim()
    || !inboundDraft.custodian.trim() || !inboundDraft.brand.trim() || !inboundDraft.ownerCompany.trim()
    || !inboundDraft.condition || !inboundDraft.purchaseDate || !inboundDraft.purchaseMethod) {
    ElMessage.warning('请完成基本信息中的必填项')
    return
  }
  if (inboundDraft.owner.trim() && !inboundDraft.ownerSubject) {
    ElMessage.warning('请从 ECP 人员列表中选择使用人')
    return
  }
  const price = inboundDraft.price.trim() ? Number(inboundDraft.price) : undefined
  const rent = inboundDraft.rent.trim() ? Number(inboundDraft.rent) : undefined
  if ((price !== undefined && (!Number.isFinite(price) || price < 0)) || (rent !== undefined && (!Number.isFinite(rent) || rent < 0))) {
    ElMessage.warning('金额和租金必须是大于等于 0 的数字')
    return
  }
  inboundSubmitting.value = true
  try {
    await create({
      id: inboundDraft.id.trim(), name: inboundDraft.name.trim(), category: inboundDraft.category.trim(), location: inboundDraft.location.trim(),
      owner: inboundDraft.owner.trim() || '未分配', ownerSubject: inboundDraft.ownerSubject, company: inboundDraft.company.trim(),
      department: inboundDraft.department.trim(), receiveDate: inboundDraft.ownerSubject ? inboundDraft.receiveDate : '',
      custodian: inboundDraft.custodian.trim(), ownerCompany: inboundDraft.ownerCompany.trim(), condition: inboundDraft.condition,
      brand: inboundDraft.brand.trim(), model: inboundDraft.model.trim(), sn: inboundDraft.sn.trim(), assetTag: inboundDraft.assetTag.trim(),
      purchaseMethod: inboundDraft.purchaseMethod, purchaseDate: inboundDraft.purchaseDate, orderNo: inboundDraft.orderNo.trim(),
      unit: inboundDraft.unit.trim(), usageMonths: inboundDraft.usageMonths.trim(), price, rent, note: inboundDraft.note.trim(),
      image: inboundDraft.image, supplier: inboundDraft.supplier.trim(), supplierContact: inboundDraft.supplierContact.trim(),
      supplierPhone: inboundDraft.supplierPhone.trim(), warrantyDate: inboundDraft.warrantyDate, warrantyNote: inboundDraft.warrantyNote.trim()
    })
    Object.assign(inboundDraft, newInboundDraft())
    inboundPeople.value = []
    ElMessage.success('资产已入库')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '资产入库失败')
  } finally {
    inboundSubmitting.value = false
  }
}
const toggleDisposalAsset = (assetId: string, checked: boolean): void => {
  selectedDisposalAssetIds.value = checked ? [...new Set([...selectedDisposalAssetIds.value, assetId])] : selectedDisposalAssetIds.value.filter((id) => id !== assetId)
}
const submitDisposal = async (): Promise<void> => {
  if (disposalSubmitting.value || !can('asset:disposal:create')) return
  if (!disposalDraft.description.trim() || !selectedDisposalAssetIds.value.length) {
    ElMessage.warning('请填写处置说明并选择空闲资产')
    return
  }
  disposalSubmitting.value = true
  let rollback = (): void => undefined
  try {
    rollback = patchAssets([...selectedDisposalAssetIds.value], { status: '处置中', legacyStatusDisplay: '处置中' })
    await createDisposal({ disposalType: disposalDraft.disposalType, company: disposalDraft.company.trim() || props.user.company || '', operator: props.user.name || '', amount: disposalDraft.amount ? Number(disposalDraft.amount) : null, fee: disposalDraft.fee ? Number(disposalDraft.fee) : null, description: disposalDraft.description.trim(), returnDate: disposalDraft.disposalType === '退租' ? disposalDraft.returnDate : '', assetIds: selectedDisposalAssetIds.value })
    Object.assign(disposalDraft, { disposalType: '报废', company: '', amount: '', fee: '', description: '', returnDate: new Date().toISOString().slice(0, 10) })
    selectedDisposalAssetIds.value = []
    void loadDisposals(true)
    ElMessage.success('处置单已提交')
  } catch (error) {
    rollback()
    ElMessage.error(error instanceof Error ? error.message : '处置单提交失败')
  } finally {
    disposalSubmitting.value = false
  }
}
const completeMobileDisposal = async (item: { readonly id: string; readonly assets: readonly { readonly assetId: string; readonly status: string }[] }): Promise<void> => {
  const confirmed = await ElMessageBox.confirm(`确认完成处置单“${item.id}”吗？`, '完成处置', { confirmButtonText: '确认完成', cancelButtonText: '取消', type: 'warning' }).then(() => true).catch(() => false)
  if (!confirmed) return
  const assetIds = item.assets.filter((line) => line.status === '待处置').map((line) => line.assetId)
  const rollback = patchAssets(assetIds, { status: '已处置', legacyStatusDisplay: '已处置' })
  try { await completeDisposal(item.id); void loadDisposals(true); ElMessage.success('处置已完成') }
  catch (error) { rollback(); ElMessage.error(error instanceof Error ? error.message : '完成处置失败') }
}
const cancelMobileDisposal = async (item: { readonly id: string; readonly assets: readonly { readonly assetId: string; readonly status: string }[] }): Promise<void> => {
  const confirmed = await ElMessageBox.confirm(`确认取消处置单“${item.id}”吗？`, '取消处置', { confirmButtonText: '确认取消', cancelButtonText: '取消', type: 'warning' }).then(() => true).catch(() => false)
  if (!confirmed) return
  const assetIds = item.assets.filter((line) => line.status !== '已取消').map((line) => line.assetId)
  const rollbacks = assetIds.map((assetId) => {
    const asset = assets.value.find((row) => row.id === assetId)
    const restoredStatus = String(asset?.disposalPreviousStatus || '空闲')
    return patchAssets([assetId], {
      status: restoredStatus,
      legacyStatusDisplay: restoredStatus,
      owner: '未分配',
      ownerSubject: '',
      department: '',
      email: ''
    })
  })
  try { await cancelDisposal(item.id, [], '移动端取消处置'); void loadDisposals(true); ElMessage.success('处置已取消') }
  catch (error) { rollbacks.forEach((rollback) => rollback()); ElMessage.error(error instanceof Error ? error.message : '取消处置失败') }
}
const openDecision = (item: ApprovalRecord, nextDecision: ApprovalDecision): void => {
  if (!canReview.value || isOaApproval(item)) return
  navigateManager(() => {
    decisionItem.value = item
    decision.value = nextDecision
    decisionReason.value = ''
  })
}
const closeDecision = (): void => {
  if (deciding.value) return
  decisionItem.value = null
  decisionReason.value = ''
}
const submitDecision = async (): Promise<void> => {
  if (!decisionItem.value || !canReview.value || isOaApproval(decisionItem.value) || deciding.value) return
  deciding.value = true
  try {
    await decide(decisionItem.value.id, decision.value, decisionReason.value.trim(), props.user.name || '')
    decisionItem.value = null
    decisionReason.value = ''
    await Promise.all([loadAssets(true), loadOperations(true)])
    ElMessage.success('审批已处理')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '审批处理失败')
  } finally {
    deciding.value = false
  }
}

watch(() => props.user.account, () => { void loadManagerData() }, { immediate: true })
watch([activeTab, workspacePanel, query, assetStatusFilter, assetStatusFilterLabel, detail, decisionItem, decision, decisionReason, operation, operationAsset, receiveRequestOpen, receiveRequestAssetPickerOpen, borrowRequestOpen, borrowRequestAssetPickerOpen, giveBackRequestOpen, giveBackRequestAssetPickerOpen, returnRequestOpen, returnRequestAssetPickerOpen, handoverRequestOpen, handoverRequestAssetPickerOpen], () => {
  if (!restoringHistory.value) replaceManagerHistory()
})
onMounted(() => {
  if (typeof window === 'undefined') return
  historyReady.value = true
  replaceManagerHistory()
  applyLandingPath()
  window.addEventListener('popstate', handleManagerPopState)
})
onBeforeUnmount(() => {
  if (typeof window !== 'undefined') window.removeEventListener('popstate', handleManagerPopState)
})
</script>

<template>
  <main class="manager-mobile-app" :class="{ 'manager-mobile-app--allocation': isAllocationListPage }">
    <header v-if="activeTab === 'profile'" class="manager-mobile-header">
      <h1>{{ managerHeader }}</h1>
    </header>

    <section v-if="activeTab === 'home'" class="manager-mobile-home">
      <section class="manager-mobile-home-approvals" aria-labelledby="manager-home-approvals">
        <div class="manager-mobile-home-section-heading"><h2 id="manager-home-approvals">待处理审批</h2><button type="button" @click="openWorkspacePanel('approvals')">查看全部</button></div>
        <div v-if="pendingApprovals.length" class="manager-mobile-home-approval-list"><button v-for="item in pendingApprovals.slice(0, 2)" :key="item.id" type="button" @click="openWorkspacePanel('approvals')"><div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.date || '-' }}</small><small>{{ item.id }} · {{ item.asset || '未关联资产' }}</small></div><span class="manager-mobile-status is-pending">{{ item.status || '待审批' }}</span></button></div>
        <div v-if="!pendingApprovals.length" class="manager-mobile-home-approval-empty">暂无待处理审批</div>
      </section>
      <h2>我的数据</h2>
      <div class="manager-mobile-data-grid">
        <button v-for="item in dashboardStats" :key="item.label" type="button" class="manager-mobile-data-card" :class="`manager-mobile-data-card--${item.key}`" :disabled="!can('asset:item:view')" @click="openAssetLedgerForStatus(item)"><span>{{ item.label }}</span><strong>{{ item.value }}</strong></button>
      </div>
    </section>

    <section v-else-if="activeTab === 'workspace'" class="manager-mobile-workspace">
      <template v-if="workspacePanel === 'menu'">
        <section class="manager-mobile-workspace-section" aria-labelledby="manager-workspace-assets">
          <h2 id="manager-workspace-assets">资产管理</h2>
          <div class="manager-mobile-workspace-grid">
            <button v-if="can('asset:item:view')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--blue" @click="openWorkspacePanel('assets')"><span><el-icon><Box /></el-icon></span><strong>资产清单</strong></button>
            <button v-if="can('asset:inbound:view')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--teal" @click="openWorkspacePanel('inbound')"><span><el-icon><DocumentAdd /></el-icon></span><strong>资产入库</strong></button>
            <button v-if="can('asset:stocktake:view')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--sky" @click="openWorkspacePanel('stocktake')"><span><el-icon><DataAnalysis /></el-icon></span><strong>资产盘点</strong></button>
            <button v-if="can('asset:disposal:view')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--slate" @click="openWorkspacePanel('disposals')"><span><el-icon><Close /></el-icon></span><strong>资产处置</strong></button>
          </div>
        </section>
        <section v-if="canRunOperation('receive') || canRunOperation('return') || canRunOperation('handover') || canRunOperation('borrow') || canRunOperation('borrow-return')" class="manager-mobile-workspace-section manager-mobile-workspace-section--spaced" aria-labelledby="manager-workspace-allocation">
          <h2 id="manager-workspace-allocation">资产分配</h2>
          <div class="manager-mobile-workspace-grid">
            <button v-if="canRunOperation('receive')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--amber" @click="openWorkspaceOperation('receive')"><span><el-icon><DocumentAdd /></el-icon></span><strong>领用</strong></button>
            <button v-if="canRunOperation('return')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--teal" @click="openWorkspaceOperation('return')"><span><el-icon><RefreshLeft /></el-icon></span><strong>领用退库</strong></button>
            <button v-if="canRunOperation('handover')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--coral" @click="openWorkspaceOperation('handover')"><span><el-icon><Connection /></el-icon></span><strong>交接</strong></button>
            <button v-if="canRunOperation('borrow')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--violet" @click="openWorkspaceOperation('borrow')"><span><el-icon><Switch /></el-icon></span><strong>借用</strong></button>
            <button v-if="canRunOperation('borrow-return')" type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--blue" @click="openWorkspaceOperation('borrow-return')"><span><el-icon><RefreshLeft /></el-icon></span><strong>借用归还</strong></button>
          </div>
        </section>
        <section v-if="can('asset:request:view') || canReview" class="manager-mobile-workspace-section manager-mobile-workspace-section--spaced" aria-labelledby="manager-workspace-approvals"><h2 id="manager-workspace-approvals">业务处理</h2><div class="manager-mobile-workspace-grid"><button type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--amber" @click="openWorkspacePanel('approvals')"><span><el-icon><Tickets /></el-icon></span><strong>审批处理</strong><b v-if="pendingApprovals.length">{{ pendingApprovals.length > 9 ? '9+' : pendingApprovals.length }}</b></button></div></section>
      </template>
      <section v-else-if="workspacePanel === 'assets'" class="manager-mobile-content">
        <div class="manager-mobile-assets-toolbar"><label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="query" type="text" inputmode="search" autocomplete="off" placeholder="资产编码、名称、使用人或位置"></label><button type="button" class="manager-mobile-asset-scan" aria-label="飞书扫码查资产" :disabled="managerScanBusy" @click="scanAssetLedger"><el-icon><FullScreen /></el-icon></button></div>
        <p class="manager-mobile-count"><span>共 {{ filteredAssets.length }} 项{{ assetStatusFilterLabel }}资产</span><button v-if="assetStatusFilter.length" type="button" @click="clearAssetStatusFilter">清除筛选</button></p>
        <div v-if="filteredAssets.length" class="manager-mobile-asset-list"><button v-for="asset in filteredAssets" :key="asset.id" type="button" @click="openDetail(asset)"><span><el-icon><Box /></el-icon></span><div><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small><small>使用人：{{ displayAssetOwner(asset) || '未分配' }}</small></div><em :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></button></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>未找到匹配资产</span></div>
      </section>
      <section v-else-if="workspacePanel === 'inbound'" class="manager-mobile-content manager-mobile-inbound-page">
        <p v-if="!can('asset:item:create')" class="manager-mobile-notice">当前 ECP 账号可查看入库台账，没有新建资产权限。</p>
        <form v-else class="manager-mobile-inbound-form" @submit.prevent="submitInbound">
          <section class="manager-mobile-inbound-section" aria-labelledby="manager-mobile-inbound-usage">
            <h2 id="manager-mobile-inbound-usage"><span aria-hidden="true"></span>使用信息</h2>
            <div class="manager-mobile-inbound-fields">
              <label>使用人<input v-model="inboundDraft.owner" type="search" autocomplete="off" maxlength="128" placeholder="搜索姓名、工号、邮箱或手机号" @input="lookupInboundPeople"></label>
              <div v-if="inboundPeopleLoading || inboundPeople.length" class="manager-mobile-person-options"><small v-if="inboundPeopleLoading">正在搜索人员</small><button v-for="person in inboundPeople" :key="person.subject" type="button" @click="selectInboundPerson(person)"><strong>{{ person.name }}</strong><span>{{ person.account }} · {{ person.department || person.company || '-' }}</span></button></div>
              <div class="manager-mobile-form-grid"><label class="required">使用公司*<input v-model="inboundDraft.company" list="manager-inbound-company-options" maxlength="128" placeholder="请选择或输入使用公司"></label><label>使用部门<input v-model="inboundDraft.department" maxlength="128" placeholder="选择使用人后自动带入"></label></div>
              <label>领用/借用日期<input v-model="inboundDraft.receiveDate" type="date" :disabled="!inboundDraft.ownerSubject"></label>
            </div>
          </section>

          <section class="manager-mobile-inbound-section" aria-labelledby="manager-mobile-inbound-basic">
            <h2 id="manager-mobile-inbound-basic"><span aria-hidden="true"></span>基本信息</h2>
            <div class="manager-mobile-inbound-fields">
              <label>资产编码<input v-model="inboundDraft.id" maxlength="191" placeholder="未填写按自动编码规则生成"></label>
              <div class="manager-mobile-form-grid"><label class="required">资产分类*<input v-model="inboundDraft.category" list="manager-category-options" maxlength="128" placeholder="请选择已有分类"></label><label class="required">资产名称*<input v-model="inboundDraft.name" maxlength="255" placeholder="请输入资产名称"></label></div>
              <div class="manager-mobile-form-grid"><label class="required">管理员*<input v-model="inboundDraft.custodian" list="manager-inbound-custodian-options" maxlength="128" placeholder="请选择管理员"></label><label class="required">品牌*<input v-model="inboundDraft.brand" maxlength="128" placeholder="请输入品牌"></label></div>
              <div class="manager-mobile-form-grid"><label>型号<input v-model="inboundDraft.model" maxlength="128" placeholder="请输入型号"></label><label class="required">所属/承租公司*<input v-model="inboundDraft.ownerCompany" list="manager-inbound-company-options" maxlength="128" placeholder="请选择或输入公司"></label></div>
              <div class="manager-mobile-form-grid"><label class="required">资产状况*<select v-model="inboundDraft.condition"><option value="正常">正常</option><option value="故障">故障</option><option value="维修">维修</option></select></label><label class="required">所在位置*<input v-model="inboundDraft.location" list="manager-location-options" maxlength="255" placeholder="请选择已有位置"></label></div>
              <div class="manager-mobile-form-grid"><label>使用期限<input v-model="inboundDraft.usageMonths" type="number" min="0" step="1" inputmode="numeric" placeholder="月"></label><label>金额<input v-model="inboundDraft.price" type="number" min="0" step="0.01" inputmode="decimal" placeholder="元"></label></div>
              <div class="manager-mobile-form-grid"><label class="required">购置/起租日期*<input v-model="inboundDraft.purchaseDate" type="date"></label><label>订单号<input v-model="inboundDraft.orderNo" maxlength="128" placeholder="请输入订单号"></label></div>
              <div class="manager-mobile-form-grid"><label>计量单位<input v-model="inboundDraft.unit" maxlength="32" placeholder="例如：台"></label><label class="required">购置方式*<select v-model="inboundDraft.purchaseMethod"><option value="采购">采购</option><option value="租赁">租赁</option><option value="自购">自购</option><option value="调拨">调拨</option><option value="其他">其他</option></select></label></div>
              <label>租金<input v-model="inboundDraft.rent" type="number" min="0" step="0.01" inputmode="decimal" placeholder="元"></label>
              <label>备注<textarea v-model="inboundDraft.note" rows="3" maxlength="1000" placeholder="请输入备注"></textarea></label>
            </div>
          </section>

          <section class="manager-mobile-inbound-section" aria-labelledby="manager-mobile-inbound-extension">
            <h2 id="manager-mobile-inbound-extension"><span aria-hidden="true"></span>扩展信息</h2>
            <div class="manager-mobile-inbound-fields">
              <div class="manager-mobile-form-grid"><label>设备序列号<input v-model="inboundDraft.sn" maxlength="128" placeholder="请输入或扫描设备序列号"></label><label>资产标签<input v-model="inboundDraft.assetTag" maxlength="128" placeholder="请输入资产标签"></label></div>
              <div class="manager-mobile-inbound-image-field"><span>资产图片</span><input ref="inboundImageInput" type="file" accept="image/png,image/jpeg" hidden @change="readInboundImage"><div class="manager-mobile-inbound-image-actions"><img v-if="inboundDraft.image" :src="inboundDraft.image" alt="资产图片预览"><button v-else type="button" class="manager-mobile-inbound-image-picker" aria-label="选择资产图片" title="选择资产图片" @click="openInboundImagePicker"><el-icon><Picture /></el-icon></button><button v-if="inboundDraft.image" type="button" class="manager-mobile-inbound-image-remove" aria-label="移除资产图片" title="移除资产图片" @click="clearInboundImage"><el-icon><Close /></el-icon></button><button v-if="inboundDraft.image" type="button" class="manager-mobile-inbound-image-change" @click="openInboundImagePicker">更换图片</button></div></div>
            </div>
          </section>

          <section class="manager-mobile-inbound-section" aria-labelledby="manager-mobile-inbound-maintenance">
            <h2 id="manager-mobile-inbound-maintenance"><span aria-hidden="true"></span>维保信息</h2>
            <div class="manager-mobile-inbound-fields">
              <label>供应商<input v-model="inboundDraft.supplier" maxlength="255" placeholder="请输入供应商"></label>
              <div class="manager-mobile-form-grid"><label>联系人<input v-model="inboundDraft.supplierContact" maxlength="128" placeholder="请输入联系人"></label><label>联系方式<input v-model="inboundDraft.supplierPhone" maxlength="128" inputmode="tel" placeholder="请输入联系方式"></label></div>
              <label>维保到期时间<input v-model="inboundDraft.warrantyDate" type="date"></label>
              <label>维保说明<textarea v-model="inboundDraft.warrantyNote" rows="3" maxlength="1000" placeholder="请输入维保说明"></textarea></label>
            </div>
          </section>

          <datalist id="manager-category-options"><option v-for="item in categoryOptions" :key="item" :value="item" /></datalist>
          <datalist id="manager-location-options"><option v-for="item in locationOptions" :key="item" :value="item" /></datalist>
          <datalist id="manager-inbound-company-options"><option v-for="item in inboundCompanyOptions" :key="item" :value="item" /></datalist>
          <datalist id="manager-inbound-custodian-options"><option v-for="item in inboundCustodianOptions" :key="item" :value="item" /></datalist>
          <button class="manager-mobile-submit manager-mobile-inbound-submit" type="submit" :disabled="inboundSubmitting">{{ inboundSubmitting ? '正在入库' : '确认入库' }}</button>
        </form>
      </section>
      <section v-else-if="workspacePanel === 'receive-return' && operation === 'receive'" class="manager-mobile-content manager-mobile-receive-page">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索已领用资产"></label>
        <p class="manager-mobile-count">当前已领用 {{ receivedAssets.length }} 项资产</p>
        <div v-if="receivedAssets.length" class="manager-mobile-received-list"><article v-for="asset in receivedAssets" :key="asset.id" class="manager-mobile-allocation-card manager-mobile-received-card"><header><button type="button" @click="openDetail(asset)">{{ displayAssetCode(asset) || asset.id }}</button><span class="manager-mobile-allocation-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</span></header><button type="button" class="manager-mobile-allocation-card__body" @click="openDetail(asset)"><p>资产名称：{{ asset.name || '未命名资产' }}</p><p>领用人：{{ displayAssetOwner(asset) || '未分配' }}</p><p>领用后所在位置：{{ asset.location || '未设置位置' }}</p><p>领用后使用公司-部门：{{ displayCompanyDepartment(asset.company, asset.department) }}</p></button><footer v-if="canRunOperation('return')"><button type="button" class="manager-mobile-received-return" @click="openReturnForAsset(asset)">退库</button></footer></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>{{ operationQuery ? '未找到匹配的已领用资产' : '暂无已领用资产' }}</span></div>
        <div v-if="can('asset:request:create')" class="manager-mobile-allocation-create-bar"><button type="button" class="manager-mobile-receive-create" @click="openReceiveRequest">新增</button></div>
      </section>
      <section v-else-if="workspacePanel === 'receive-return' && operation === 'return'" class="manager-mobile-content manager-mobile-return-page">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索已退库资产"></label>
        <p class="manager-mobile-count">当前已退库 {{ returnedAssets.length }} 项资产</p>
        <div v-if="returnedAssets.length" class="manager-mobile-returned-list"><article v-for="record in returnedAssets" :key="record.id" class="manager-mobile-allocation-card manager-mobile-returned-card"><header><strong>{{ record.id }}</strong><span class="manager-mobile-allocation-status" :class="statusClass(record.status || '已退库')">{{ record.status || '已退库' }}</span></header><div class="manager-mobile-allocation-card__body"><p>退库资产：{{ returnRecordName(record) }}</p><p>资产编码：{{ returnRecordCode(record) }}</p><p>退库日期：{{ record.date || record.createdAt || '-' }}</p><p>退库人：{{ record.party || '未填写' }}</p><p>所属公司-部门：{{ displayCompanyDepartment(record.company, record.department) }}</p></div></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>{{ operationQuery ? '未找到匹配的已退库资产' : '暂无已退库资产' }}</span></div>
        <div v-if="can('asset:request:create')" class="manager-mobile-allocation-create-bar"><button type="button" class="manager-mobile-return-create" @click="openReturnRequest">新增</button></div>
      </section>
      <section v-else-if="workspacePanel === 'borrow' && operation === 'borrow'" class="manager-mobile-content manager-mobile-borrow-page">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索已借用资产"></label>
        <p class="manager-mobile-count">当前已借用 {{ borrowedAssets.length }} 项资产</p>
        <div v-if="borrowedAssets.length" class="manager-mobile-borrowed-list"><article v-for="asset in borrowedAssets" :key="asset.id" class="manager-mobile-allocation-card manager-mobile-borrowed-card"><header><button type="button" @click="openDetail(asset)">{{ displayAssetCode(asset) || asset.id }}</button><span class="manager-mobile-allocation-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</span></header><button type="button" class="manager-mobile-allocation-card__body" @click="openDetail(asset)"><p>资产名称：{{ asset.name || '未命名资产' }}</p><p>借用人：{{ displayAssetOwner(asset) || '未分配' }}</p><p>借用后所在位置：{{ asset.location || '未设置位置' }}</p><p>借用后使用公司-部门：{{ displayCompanyDepartment(asset.company, asset.department) }}</p></button></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>{{ operationQuery ? '未找到匹配的已借用资产' : '暂无已借用资产' }}</span></div>
        <div v-if="can('asset:request:create')" class="manager-mobile-allocation-create-bar"><button type="button" class="manager-mobile-borrow-create" @click="openBorrowRequest">新增</button></div>
      </section>
      <section v-else-if="workspacePanel === 'borrow-return' && operation === 'borrow-return'" class="manager-mobile-content manager-mobile-borrow-return-page">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索已归还资产"></label>
        <p class="manager-mobile-count">已归还 {{ returnedBorrowAssets.length }} 项资产</p>
        <div v-if="returnedBorrowAssets.length" class="manager-mobile-borrow-return-list"><article v-for="record in returnedBorrowAssets" :key="record.id" class="manager-mobile-allocation-card manager-mobile-borrow-return-card"><header><strong>{{ record.id }}</strong><span class="manager-mobile-allocation-status" :class="statusClass(record.status || '已归还')">{{ record.status || '已归还' }}</span></header><div class="manager-mobile-allocation-card__body"><p>归还资产：{{ returnRecordName(record) }}</p><p>资产编码：{{ returnRecordCode(record) }}</p><p>归还日期：{{ record.date || record.createdAt || '-' }}</p><p>归还人：{{ record.party || '未填写' }}</p><p>所属公司-部门：{{ displayCompanyDepartment(record.company, record.department) }}</p></div></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>{{ operationQuery ? '未找到匹配的已归还资产' : '暂无已归还资产' }}</span></div>
        <div v-if="can('asset:request:create')" class="manager-mobile-allocation-create-bar"><button type="button" class="manager-mobile-borrow-return-create" @click="openGiveBackRequest">新增</button></div>
      </section>
      <section v-else-if="workspacePanel === 'handover' && operation === 'handover'" class="manager-mobile-content manager-mobile-handover-page">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索交接资产"></label>
        <p class="manager-mobile-count">交接记录 {{ handoverAssets.length }} 项资产</p>
        <div v-if="handoverAssets.length" class="manager-mobile-handover-list"><article v-for="record in handoverAssets" :key="record.id" class="manager-mobile-allocation-card manager-mobile-handover-card"><header><strong>{{ record.id }}</strong><span class="manager-mobile-allocation-status" :class="statusClass(record.status || '已交接')">{{ record.status || '已交接' }}</span></header><div class="manager-mobile-allocation-card__body"><p>交接资产：{{ handoverRecordName(record) }}</p><p>资产编码：{{ handoverRecordCode(record) }}</p><p>交接日期：{{ record.date || record.createdAt || '-' }}</p><p>接收人：{{ record.party || '未填写' }}</p><p>接收公司-部门：{{ displayCompanyDepartment(record.company, record.department) }}</p></div></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>{{ operationQuery ? '未找到匹配的交接记录' : '暂无交接记录' }}</span></div>
        <div v-if="can('asset:request:create')" class="manager-mobile-allocation-create-bar"><button type="button" class="manager-mobile-handover-create" @click="openHandoverRequest">新增</button></div>
      </section>
      <section v-else-if="isOperationPanel" class="manager-mobile-content manager-mobile-operation-page">
        <div class="manager-mobile-operation-tabs" role="tablist" :aria-label="`${managerHeader}操作`"><button v-if="workspacePanel === 'borrow-return' && canRunOperation('borrow-return')" type="button" :class="{ active: operation === 'borrow-return' }" @click="selectOperation('borrow-return')">归还</button><button v-if="workspacePanel === 'borrow-return' && canRunOperation('borrow-delay')" type="button" :class="{ active: operation === 'borrow-delay' }" @click="selectOperation('borrow-delay')">延期</button></div>
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="operationQuery" type="search" inputmode="search" autocomplete="off" :placeholder="`搜索可${operationLabel}的资产`"></label>
        <p class="manager-mobile-count">共 {{ operationAssets.length }} 项可操作资产</p>
        <div v-if="operationAssets.length" class="manager-mobile-operation-list"><button v-for="asset in operationAssets" :key="asset.id" type="button" @click="openOperation(asset)"><span><el-icon><Box /></el-icon></span><div><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small><small>当前使用人：{{ displayAssetOwner(asset) || '未分配' }}</small></div><em>{{ operationLabel }}</em></button></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>暂无可{{ operationLabel }}资产</span></div>
      </section>
      <section v-else-if="workspacePanel === 'stocktake'" class="manager-mobile-content manager-mobile-stocktake-page">
        <StocktakeView mobile />
      </section>
      <section v-else-if="workspacePanel === 'disposals'" class="manager-mobile-content manager-mobile-disposals-page">
        <form v-if="can('asset:disposal:create')" class="manager-mobile-workspace-form" @submit.prevent="submitDisposal"><label>处置类型<select v-model="disposalDraft.disposalType"><option value="报废">报废</option><option value="退租">退租</option><option value="捐赠">捐赠</option><option value="变卖">变卖</option><option value="其他">其他</option></select></label><label>所属公司<input v-model="disposalDraft.company" maxlength="128" :placeholder="user.company || '请输入所属公司'"></label><div class="manager-mobile-form-grid"><label>处置金额<input v-model="disposalDraft.amount" type="number" min="0" step="0.01" placeholder="选填"></label><label>处置费用<input v-model="disposalDraft.fee" type="number" min="0" step="0.01" placeholder="选填"></label></div><label v-if="disposalDraft.disposalType === '退租'">退租日期<input v-model="disposalDraft.returnDate" type="date"></label><label>处置说明<textarea v-model="disposalDraft.description" rows="3" maxlength="4000" placeholder="记录处置原因或处理方式"></textarea></label><fieldset><legend>选择空闲资产</legend><label v-for="asset in availableDisposalAssets" :key="asset.id" class="manager-mobile-disposal-asset"><input type="checkbox" :checked="selectedDisposalAssetIds.includes(asset.id)" @change="toggleDisposalAsset(asset.id, ($event.target as HTMLInputElement).checked)"><span><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small></span></label><small v-if="!availableDisposalAssets.length">暂无可处置的空闲资产</small></fieldset><button class="manager-mobile-submit" type="submit" :disabled="disposalSubmitting">{{ disposalSubmitting ? '正在提交' : `提交处置（${selectedDisposalAssetIds.length}）` }}</button></form>
        <div v-if="disposals.length" class="manager-mobile-disposal-list"><article v-for="item in disposals" :key="item.id"><div><strong>{{ item.id }}</strong><small>{{ item.disposalType }} · {{ item.assetCount }} 项资产</small><small>{{ item.operator || '-' }} · {{ item.createdDate || '-' }}</small><small v-if="item.approvalProvider === 'OA'">{{ item.currentNode || 'OA审批中' }} · {{ item.approvalNo || '-' }}</small></div><span :class="statusClass(item.status)">{{ item.status }}</span><div v-if="item.status === '待处置' && item.approvalProvider !== 'OA'" class="manager-mobile-disposal-actions"><button v-if="can('asset:disposal:complete')" type="button" @click="completeMobileDisposal(item)">完成处置</button><button v-if="can('asset:disposal:cancel')" type="button" @click="cancelMobileDisposal(item)">取消处置</button></div></article></div>
        <div v-else-if="!can('asset:disposal:create')" class="manager-mobile-empty"><el-icon><Close /></el-icon><span>暂无处置单</span></div>
      </section>
      <section v-else class="manager-mobile-content">
        <p v-if="!canReview" class="manager-mobile-notice">当前 ECP 账号没有审批权限，仅可查看当前范围内的申请。</p>
        <div v-if="pendingApprovals.length" class="manager-mobile-approval-list"><article v-for="item in pendingApprovals" :key="item.id"><div class="manager-mobile-approval-main"><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.date || '-' }}</small><small>{{ item.id }} · {{ item.asset || '未关联资产' }}</small><small v-if="isOaApproval(item)">{{ oaMobileStatus(item) }} · OA 流程编号 {{ oaProcessNumber(item) }}</small><small v-if="isOaApproval(item)">当前审批人：{{ (item.oaCurrentOperators || []).join('、') || '-' }}</small></div><span class="manager-mobile-status is-pending">{{ item.status || '待审批' }}</span><div v-if="canReview && !isOaApproval(item)" class="mobile-approval-actions"><button type="button" class="mobile-approval-actions__reject" @click="openDecision(item, 'reject')"><el-icon><Close /></el-icon>驳回</button><button type="button" class="mobile-approval-actions__approve" @click="openDecision(item, 'approve')"><el-icon><Check /></el-icon>同意</button></div></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Tickets /></el-icon><span>暂无待审批申请</span></div>
      </section>
    </section>

    <section v-else-if="activeTab === 'messages'" class="manager-mobile-message-page"><article class="manager-mobile-system-message"><span><el-icon><Tickets /></el-icon></span><div><strong>系统信息</strong><p>资产管理和审批处理可在工作台使用。</p></div></article></section>

    <section v-else class="manager-mobile-profile-page"><section class="manager-mobile-profile-card"><span><el-icon><User /></el-icon></span><div><strong>{{ user.name || '管理员' }}</strong><small>{{ user.managerRoleName || user.department || user.company || 'ECP 统一账号' }}</small></div></section><button type="button" class="manager-mobile-profile-switch" @click="emit('switchToEmployee')"><el-icon><User /></el-icon>切换至员工端</button></section>

    <nav v-if="!isAllocationListPage" class="manager-mobile-nav" aria-label="管理端导航"><button type="button" :class="{ active: activeTab === 'home' }" @click="openManagerTab('home')"><el-icon><House /></el-icon><span>首页</span></button><button type="button" :class="{ active: activeTab === 'workspace' }" @click="openManagerTab('workspace')"><el-icon><Box /></el-icon><span>工作台</span></button><button type="button" :class="{ active: activeTab === 'messages' }" @click="openManagerTab('messages')"><el-icon><Tickets /></el-icon><span>消息</span></button><button type="button" :class="{ active: activeTab === 'profile' }" @click="openManagerTab('profile')"><el-icon><User /></el-icon><span>我的</span></button></nav>

    <AssetRequestDialog :model-value="receiveRequestOpen" type="资产领用" mobile :asset-picker-open="receiveRequestAssetPickerOpen" @update:model-value="setReceiveRequestOpen" @update:asset-picker-open="setReceiveRequestAssetPickerOpen" @submitted="reloadAfterReceiveRequest" />
    <AssetRequestDialog :model-value="borrowRequestOpen" type="资产借用" mobile :asset-picker-open="borrowRequestAssetPickerOpen" @update:model-value="setBorrowRequestOpen" @update:asset-picker-open="setBorrowRequestAssetPickerOpen" @submitted="reloadAfterBorrowRequest" />
    <AssetRequestDialog :model-value="giveBackRequestOpen" type="资产归还" mobile manager-give-back :asset-picker-open="giveBackRequestAssetPickerOpen" @update:model-value="setGiveBackRequestOpen" @update:asset-picker-open="setGiveBackRequestAssetPickerOpen" @submitted="reloadAfterGiveBackRequest" />
    <AssetRequestDialog :model-value="returnRequestOpen" type="资产退还" mobile mobile-title="新增退库单" manager-return :asset-picker-open="returnRequestAssetPickerOpen" @update:model-value="setReturnRequestOpen" @update:asset-picker-open="setReturnRequestAssetPickerOpen" @submitted="reloadAfterReturnRequest" />
    <AssetRequestDialog :model-value="handoverRequestOpen" type="资产交接" mobile mobile-title="新增交接单" manager-handover :asset-picker-open="handoverRequestAssetPickerOpen" @update:model-value="setHandoverRequestOpen" @update:asset-picker-open="setHandoverRequestAssetPickerOpen" @submitted="reloadAfterHandoverRequest" />
    <div v-if="detail" class="manager-mobile-backdrop" @click.self="closeCurrentLayer"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><header><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="closeCurrentLayer">×</button></header><div class="manager-mobile-code">{{ displayAssetCode(detail) }}<span :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div></dl></section></div>
    <div v-if="operationAsset" class="manager-mobile-backdrop" @click.self="closeCurrentLayer"><section class="manager-mobile-sheet manager-mobile-operation-sheet" role="dialog" aria-modal="true" :aria-label="operationLabel"><header><h2>{{ operationLabel }}</h2><button type="button" aria-label="关闭" @click="closeCurrentLayer">×</button></header><p>{{ operationAsset.name || '未命名资产' }} · {{ displayAssetCode(operationAsset) }}</p><div v-if="operation === 'handover'" class="manager-mobile-operation-tabs"><button type="button" :class="{ active: operationDraft.handoverType === 'personal' }" @click="operationDraft.handoverType = 'personal'">员工交接</button><button type="button" :class="{ active: operationDraft.handoverType === 'public' }" @click="operationDraft.handoverType = 'public'">公共交接</button></div><label v-if="needsOperationPerson">接收人<input v-model="operationDraft.person" type="search" autocomplete="off" placeholder="搜索姓名、工号、邮箱或手机号" @input="lookupOperationPeople"></label><div v-if="operationPeopleLoading || operationPeople.length" class="manager-mobile-person-options"><small v-if="operationPeopleLoading">正在搜索人员</small><button v-for="person in operationPeople" :key="person.subject" type="button" @click="selectOperationPerson(person)"><strong>{{ person.name }}</strong><span>{{ person.account }} · {{ person.department || person.company || '-' }}</span></button></div><label v-if="needsOperationPerson">所属公司<input v-model="operationDraft.company" maxlength="128" placeholder="请选择人员后自动带入"></label><label v-if="needsOperationPerson">所属部门<input v-model="operationDraft.department" maxlength="128" placeholder="请选择人员后自动带入"></label><label>资产位置<input v-model="operationDraft.location" list="manager-operation-location-options" maxlength="255" placeholder="请输入资产位置"></label><datalist id="manager-operation-location-options"><option v-for="item in locationOptions" :key="item" :value="item" /></datalist><label>办理日期<input v-model="operationDraft.date" type="date"></label><label v-if="operation === 'borrow' || operation === 'borrow-delay'">预计归还日期<input v-model="operationDraft.expectedReturnDate" type="date"></label><label>备注<textarea v-model="operationDraft.note" rows="3" maxlength="1000" placeholder="选填"></textarea></label><button class="manager-mobile-submit" type="button" :disabled="operationSubmitting" @click="submitOperation">{{ operationSubmitting ? '正在提交' : `确认${operationLabel}` }}</button></section></div>
    <div v-if="decisionItem" class="manager-mobile-backdrop" @click.self="closeCurrentLayer"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="处理审批"><header><h2>{{ decision === 'approve' ? '同意申请' : '驳回申请' }}</h2><button type="button" aria-label="关闭" :disabled="deciding" @click="closeCurrentLayer">×</button></header><p>{{ decisionItem.type || '资产申请' }} · {{ decisionItem.applicant || '未填写申请人' }}</p><label for="mobile-decision-reason">处理意见（可选）</label><textarea id="mobile-decision-reason" v-model="decisionReason" rows="3" maxlength="200" placeholder="填写审批意见"></textarea><button class="manager-mobile-submit" type="button" :disabled="deciding" @click="submitDecision">{{ deciding ? '正在提交' : decision === 'approve' ? '确认同意' : '确认驳回' }}</button></section></div>
    <div v-if="state.loading" class="manager-mobile-loading" aria-live="polite">正在加载</div>
  </main>
</template>

<style>
.manager-mobile-app {
  /* Shared mobile palette; keep in sync with MobileEmployeePage.vue. */
  --m-brand: #1d6fb8;
  --m-brand-strong: #17589a;
  --m-brand-tint: #eaf3ff;
  --m-teal: #0e7490;
  --m-teal-tint: #e7f6f4;
  --m-violet: #6d5bd0;
  --m-violet-tint: #f2effe;
  --m-amber: #b95c00;
  --m-amber-tint: #fff4e5;
  --m-coral: #c2412f;
  --m-coral-tint: #fdeeeb;
  --m-green: #16815c;
  --m-green-tint: #e9f7ef;
  --m-ink: #0f172a;
  --m-ink-2: #475569;
  --m-ink-3: #64748b;
  --m-bg: #f5f7fa;
  --m-surface: #ffffff;
  --m-line: #e4eaf2;
  --m-line-soft: #edf1f6;
}
.manager-mobile-app { min-height: 100dvh; padding: 18px 16px calc(82px + env(safe-area-inset-bottom)); color: var(--m-ink); background: var(--m-bg); overflow: auto; touch-action: manipulation; -webkit-text-size-adjust: 100%; text-size-adjust: 100%; }.manager-mobile-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 18px; }.manager-mobile-header span { color: var(--m-ink-3); font-size: 12px; }.manager-mobile-header h1 { margin: 5px 0 0; color: var(--m-ink); font-size: 24px; line-height: 1.2; letter-spacing: 0; }.manager-mobile-header-actions { display: flex; gap: 7px; }.manager-mobile-header-actions > button { height: 40px; border: 1px solid var(--m-line); border-radius: 8px; display: flex; align-items: center; justify-content: center; gap: 4px; color: var(--m-brand); background: var(--m-surface); font-size: 13px; }.manager-mobile-header-actions > button:last-child { width: 40px; font-size: 18px; }.manager-mobile-switch { padding: 0 9px; }.manager-mobile-intro { display: flex; align-items: baseline; gap: 9px; margin: 0 2px 12px; }.manager-mobile-intro strong { color: var(--m-ink); font-size: 15px; }.manager-mobile-intro span { color: var(--m-ink-3); font-size: 12px; }.manager-mobile-stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }.manager-mobile-stats > * { min-height: 82px; border: 1px solid var(--m-line); border-radius: 8px; padding: 12px; display: grid; align-content: center; gap: 5px; color: var(--m-ink-2); background: var(--m-surface); text-align: left; }.manager-mobile-stats button { cursor: pointer; }.manager-mobile-stats strong { color: var(--m-brand); font-size: 24px; line-height: 1; }.manager-mobile-stats span { font-size: 12px; }.manager-mobile-section { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 26px 0 10px; }.manager-mobile-section-spaced { margin-top: 28px; }.manager-mobile-section h2 { margin: 0; color: var(--m-ink); font-size: 17px; }.manager-mobile-section p { margin: 4px 0 0; color: var(--m-ink-3); font-size: 12px; }.manager-mobile-section button { border: 0; padding: 8px 0; color: var(--m-brand); background: transparent; font-size: 13px; }.manager-mobile-approval-preview, .manager-mobile-asset-preview, .manager-mobile-asset-list, .manager-mobile-approval-list { display: grid; gap: 8px; }.manager-mobile-approval-preview article, .manager-mobile-asset-preview article, .manager-mobile-asset-list button, .manager-mobile-approval-list article { width: 100%; box-sizing: border-box; border: 1px solid var(--m-line); border-radius: 8px; padding: 11px 12px; display: grid; color: var(--m-ink); background: var(--m-surface); text-align: left; }.manager-mobile-approval-preview article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-approval-preview div, .manager-mobile-approval-main { min-width: 0; display: grid; gap: 5px; }.manager-mobile-approval-preview small, .manager-mobile-approval-main small, .manager-mobile-asset-preview small, .manager-mobile-asset-list small { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }.manager-mobile-approval-preview article > span, .manager-mobile-status { border-radius: 5px; padding: 4px 7px; color: var(--m-brand); background: var(--m-brand-tint); font-size: 11px; white-space: nowrap; }.manager-mobile-asset-preview article, .manager-mobile-asset-list button { grid-template-columns: auto minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-asset-preview article > span, .manager-mobile-asset-list button > span { width: 35px; height: 35px; border-radius: 8px; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); }.manager-mobile-asset-preview div, .manager-mobile-asset-list button > div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-asset-preview strong, .manager-mobile-asset-list strong, .manager-mobile-approval-list strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }.manager-mobile-asset-preview em, .manager-mobile-asset-list em, .manager-mobile-code span { border-radius: 5px; padding: 4px 7px; font-style: normal; font-size: 11px; white-space: nowrap; }.is-idle { color: var(--m-green); background: var(--m-green-tint); }.is-used { color: var(--m-amber); background: var(--m-amber-tint); }.is-pending { color: var(--m-brand); background: var(--m-brand-tint); }.is-other { color: var(--m-ink-3); background: #f0f2f5; }.is-returning { color: var(--m-coral); background: var(--m-coral-tint); }.is-handover { color: var(--m-violet); background: var(--m-violet-tint); }.is-repairing { color: var(--m-amber); background: var(--m-amber-tint); }.is-borrow-returning { color: var(--m-teal); background: var(--m-teal-tint); }.manager-mobile-content { display: grid; gap: 10px; }.manager-mobile-search { height: 48px; border: 1px solid var(--m-line); border-radius: 8px; padding: 0 12px; display: flex; align-items: center; gap: 8px; color: var(--m-ink-2); background: var(--m-surface); }.manager-mobile-search input { min-width: 0; flex: 1; border: 0; outline: 0; color: var(--m-ink); font-size: 14px; }.manager-mobile-count { margin: 0 2px; color: var(--m-ink-3); font-size: 12px; }.manager-mobile-empty { min-height: 130px; border: 1px dashed var(--m-line); border-radius: 8px; display: grid; place-items: center; align-content: center; gap: 8px; color: var(--m-ink-3); background: rgba(255, 255, 255, .55); font-size: 13px; }.manager-mobile-empty .el-icon { font-size: 26px; }.manager-mobile-notice { margin: 0; border-left: 3px solid var(--m-amber); padding: 9px 11px; color: var(--m-amber); background: var(--m-amber-tint); font-size: 12px; line-height: 1.5; }.manager-mobile-approval-list article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: start; }.mobile-approval-actions { grid-column: 1 / -1; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 2px; }.mobile-approval-actions button { min-height: 38px; border-radius: 7px; display: flex; align-items: center; justify-content: center; gap: 4px; font-size: 13px; }.mobile-approval-actions__reject { border: 1px solid var(--m-coral); color: var(--m-coral); background: var(--m-surface); }.mobile-approval-actions__approve { border: 1px solid var(--m-brand); color: #fff; background: var(--m-brand); }.manager-mobile-nav { position: fixed; z-index: 20; right: 0; bottom: 0; left: 0; min-height: 66px; padding: 7px 8px calc(7px + env(safe-area-inset-bottom)); border-top: 1px solid var(--m-line); display: grid; grid-template-columns: repeat(3, 1fr); background: rgba(255, 255, 255, .97); box-shadow: 0 -5px 18px rgba(32, 62, 92, .07); }.manager-mobile-nav button { position: relative; border: 0; display: grid; place-items: center; gap: 3px; color: var(--m-ink-3); background: transparent; font-size: 11px; }.manager-mobile-nav button.active { color: var(--m-brand); font-weight: 600; }.manager-mobile-nav .el-icon { font-size: 19px; }.manager-mobile-nav b { position: absolute; top: 0; left: calc(50% + 4px); min-width: 16px; border-radius: 8px; padding: 1px 4px; color: #fff; background: var(--m-coral); font-size: 10px; }.manager-mobile-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.manager-mobile-sheet { width: 100%; max-height: min(80dvh, 650px); box-sizing: border-box; overflow: auto; border-radius: 14px 14px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: var(--m-surface); }.manager-mobile-sheet header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.manager-mobile-sheet h2 { margin: 0; font-size: 19px; }.manager-mobile-sheet header button { width: 32px; height: 32px; border: 0; border-radius: 7px; color: var(--m-ink-3); background: var(--m-line-soft); font-size: 22px; line-height: 1; }.manager-mobile-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: var(--m-ink-2); font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.manager-mobile-sheet dl { margin: 20px 0 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.manager-mobile-sheet dl div { min-width: 0; }.manager-mobile-sheet dt { margin-bottom: 4px; color: var(--m-ink-3); font-size: 11px; }.manager-mobile-sheet dd { margin: 0; overflow-wrap: anywhere; color: var(--m-ink); font-size: 14px; }.manager-mobile-sheet p { margin: 0 0 14px; color: var(--m-ink-2); font-size: 13px; }.manager-mobile-sheet label { display: block; margin-bottom: 7px; color: var(--m-ink-2); font-size: 13px; }.manager-mobile-sheet dl + label { margin-top: 18px; }.manager-mobile-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid var(--m-line); border-radius: 8px; padding: 10px; color: var(--m-ink); font: inherit; line-height: 1.5; }.manager-mobile-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 8px; color: #fff; background: var(--m-brand); font-weight: 600; }.manager-mobile-submit:disabled, .manager-mobile-sheet header button:disabled { opacity: .6; }.manager-mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: var(--m-ink-2); background: var(--m-surface); box-shadow: 0 5px 20px rgba(31, 60, 88, .12); font-size: 12px; }
@media (min-width: 761px) { .manager-mobile-app { max-width: 560px; min-height: 100vh; margin: 0 auto; border-right: 1px solid var(--m-line); border-left: 1px solid var(--m-line); } }
body:has(.manager-mobile-app) { overflow: auto; background: #f5f7fa; } body:has(.manager-mobile-app) #app { min-height: 100dvh; }

/* Compact manager home: status data remains immediately scannable on mobile. */
.manager-mobile-app { box-sizing: border-box; max-width: 560px; padding: 0 16px calc(82px + env(safe-area-inset-bottom)); overflow-x: hidden; background: var(--m-bg); }
.manager-mobile-header { min-height: 64px; margin: 0 -16px 14px; padding: 14px 16px 10px; box-sizing: border-box; display: flex; align-items: center; background: var(--m-surface); border-bottom: 1px solid var(--m-line-soft); }
.manager-mobile-header h1 { margin: 0; color: var(--m-ink); font-size: 20px; }
.manager-mobile-assets-toolbar { display: flex; align-items: stretch; gap: 8px; }
.manager-mobile-assets-toolbar .manager-mobile-search { min-width: 0; flex: 1; }
.manager-mobile-asset-scan { box-sizing: border-box; width: 48px; height: 48px; flex: 0 0 48px; margin: 0; border: 1px solid var(--m-line); border-radius: 8px; padding: 0; display: flex; align-items: center; justify-content: center; color: var(--m-brand); background: var(--m-surface); font-size: 20px; line-height: 1; }
.manager-mobile-asset-scan .el-icon { width: 20px; height: 20px; display: flex; align-items: center; justify-content: center; line-height: 1; }
.manager-mobile-asset-scan:disabled { opacity: .6; }
.manager-mobile-home { margin: 0 -16px; padding: 20px 16px 22px; background: var(--m-surface); }
.manager-mobile-home h2 { margin: 0 0 14px; color: var(--m-ink); font-size: 18px; }
.manager-mobile-home-approvals { margin-bottom: 22px; display: grid; gap: 9px; }
.manager-mobile-home-section-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.manager-mobile-home-section-heading h2 { margin-bottom: 0; }
.manager-mobile-home-section-heading button { border: 0; padding: 4px 0; color: var(--m-brand); background: transparent; font: inherit; font-size: 13px; }
.manager-mobile-home-approval-list { display: grid; gap: 8px; }
.manager-mobile-home-approval-list > button { width: 100%; box-sizing: border-box; border: 1px solid var(--m-line); border-radius: 8px; padding: 11px 12px; display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: center; gap: 10px; color: var(--m-ink); background: var(--m-surface); font: inherit; text-align: left; }
.manager-mobile-home-approval-list > button > div { min-width: 0; display: grid; gap: 4px; }
.manager-mobile-home-approval-list strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }
.manager-mobile-home-approval-list small { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }
.manager-mobile-home-approval-empty { min-height: 50px; border: 1px solid var(--m-line); border-radius: 8px; display: flex; align-items: center; justify-content: center; color: var(--m-ink-3); background: #fbfcfe; font-size: 13px; }
.manager-mobile-data-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.manager-mobile-data-card { --data-accent: var(--m-brand); --data-tint: var(--m-brand-tint); min-height: 88px; border: 1px solid var(--m-line-soft); border-radius: 8px; padding: 10px 5px; display: grid; align-content: center; justify-items: center; gap: 9px; color: var(--m-ink-3); background: #fbfcfe; font: inherit; text-align: center; }
.manager-mobile-data-card:not(:disabled) { cursor: pointer; }
.manager-mobile-data-card:disabled { cursor: default; }
.manager-mobile-data-card span { font-size: 12px; white-space: nowrap; }.manager-mobile-data-card strong { color: var(--data-accent); font-size: 22px; font-weight: 500; line-height: 1; }.manager-mobile-data-card--receive { --data-accent: var(--m-violet); --data-tint: var(--m-violet-tint); }.manager-mobile-data-card--idle { --data-accent: var(--m-green); --data-tint: var(--m-green-tint); }.manager-mobile-data-card--borrow, .manager-mobile-data-card--repair, .manager-mobile-data-card--unconfirmed { --data-accent: var(--m-amber); --data-tint: var(--m-amber-tint); }.manager-mobile-data-card--transfer { --data-accent: var(--m-teal); --data-tint: var(--m-teal-tint); }.manager-mobile-data-card--disposing, .manager-mobile-data-card--disposed { --data-accent: var(--m-coral); --data-tint: var(--m-coral-tint); }.manager-mobile-data-card--workflow, .manager-mobile-data-card--scrapped { --data-accent: var(--m-ink-3); --data-tint: #f0f2f5; }
.manager-mobile-profile-page { display: grid; gap: 12px; padding-top: 14px; }.manager-mobile-profile-card, .manager-mobile-profile-switch { border: 1px solid var(--m-line); border-radius: 9px; padding: 14px; display: flex; align-items: center; gap: 11px; color: var(--m-ink); background: var(--m-surface); text-align: left; }.manager-mobile-profile-card > span { width: 40px; height: 40px; border-radius: 50%; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); font-size: 21px; }.manager-mobile-profile-card div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-profile-card strong { font-size: 15px; }.manager-mobile-profile-card small { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 12px; }.manager-mobile-profile-switch { justify-content: flex-start; border: 0; width: 100%; font: inherit; }.manager-mobile-profile-switch .el-icon { color: var(--m-brand); font-size: 19px; }
.manager-mobile-nav { grid-template-columns: repeat(4, minmax(0, 1fr)); min-height: 60px; padding-top: 6px; border-top-color: var(--m-line); box-shadow: 0 -3px 12px rgba(35,63,92,.06); }.manager-mobile-nav button { font-size: 11px; }.manager-mobile-nav button.active { color: var(--m-brand); }.manager-mobile-nav .el-icon { font-size: 21px; }
.manager-mobile-workspace { margin: 0 -16px; padding-top: 8px; background: var(--m-bg); }.manager-mobile-workspace-section { padding: 15px 16px 18px; background: var(--m-surface); }.manager-mobile-workspace-section h2 { margin: 0 0 14px; color: var(--m-ink); font-size: 18px; }.manager-mobile-workspace-section--spaced { margin-top: 8px; }.manager-mobile-workspace-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px 8px; }.manager-mobile-workspace-action { min-height: 92px; position: relative; border: 0; border-radius: 0; padding: 0; display: grid; grid-template-rows: 54px minmax(20px, auto); align-content: start; justify-items: center; gap: 8px; color: var(--m-ink); background: transparent; text-align: center; }.manager-mobile-workspace-action > span { width: 54px; height: 54px; border-radius: 12px; display: grid; place-items: center; color: #fff; font-size: 27px; box-shadow: 0 3px 7px rgba(35, 76, 115, .14); }.manager-mobile-workspace-action strong { min-width: 0; overflow-wrap: anywhere; font-size: 13px; font-weight: 500; line-height: 1.35; }.manager-mobile-workspace-action b { position: absolute; top: -5px; right: 1px; min-width: 16px; border-radius: 8px; padding: 1px 4px; color: #fff; background: var(--m-coral); font-size: 10px; text-align: center; }.manager-mobile-workspace-action--blue > span { background: var(--m-brand); }.manager-mobile-workspace-action--amber > span { background: var(--m-amber); }.manager-mobile-workspace-action--teal > span { background: var(--m-teal); }.manager-mobile-workspace-action--violet > span { background: var(--m-violet); }.manager-mobile-workspace-action--coral > span { background: var(--m-coral); }.manager-mobile-workspace-action--sky > span { background: var(--m-brand-strong); }.manager-mobile-workspace-action--slate > span { background: var(--m-ink-3); }.manager-mobile-message-page { margin: 0 -16px; padding: 12px 16px; background: var(--m-surface); }.manager-mobile-system-message { min-height: 58px; padding: 4px 0; display: flex; align-items: center; gap: 12px; color: var(--m-ink); }.manager-mobile-system-message > span { width: 38px; height: 38px; flex: 0 0 auto; border-radius: 8px; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); font-size: 21px; }.manager-mobile-system-message div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-system-message strong { font-size: 14px; }.manager-mobile-system-message p { margin: 0; color: var(--m-ink-3); font-size: 12px; line-height: 1.45; }
.manager-mobile-workspace-form { display: grid; gap: 12px; }.manager-mobile-workspace-form label, .manager-mobile-operation-sheet label, .manager-mobile-stocktake-sheet label { display: grid; gap: 6px; margin: 0; color: var(--m-ink-2); font-size: 13px; }.manager-mobile-workspace-form input, .manager-mobile-workspace-form select, .manager-mobile-workspace-form textarea, .manager-mobile-operation-sheet input, .manager-mobile-operation-sheet textarea, .manager-mobile-stocktake-sheet input { min-width: 0; box-sizing: border-box; width: 100%; border: 1px solid var(--m-line); border-radius: 7px; padding: 10px; color: var(--m-ink); background: var(--m-surface); font: inherit; }.manager-mobile-workspace-form textarea, .manager-mobile-operation-sheet textarea { resize: vertical; line-height: 1.5; }.manager-mobile-form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }.manager-mobile-operation-page { margin: 0 -16px; padding: 12px 16px; background: var(--m-surface); }.manager-mobile-operation-tabs { display: grid; grid-auto-flow: column; grid-auto-columns: 1fr; overflow-x: auto; border-bottom: 1px solid var(--m-line); }.manager-mobile-operation-tabs button { min-height: 40px; border: 0; border-bottom: 2px solid transparent; color: var(--m-ink-3); background: transparent; white-space: nowrap; font-size: 13px; }.manager-mobile-operation-tabs button.active { border-bottom-color: var(--m-brand); color: var(--m-brand); font-weight: 600; }.manager-mobile-operation-list, .manager-mobile-stocktake-list, .manager-mobile-disposal-list { display: grid; gap: 9px; }.manager-mobile-operation-list > button, .manager-mobile-stocktake-list article, .manager-mobile-disposal-list article { width: 100%; box-sizing: border-box; border: 1px solid var(--m-line); border-radius: 8px; padding: 12px; display: grid; color: var(--m-ink); background: var(--m-surface); text-align: left; }.manager-mobile-operation-list > button { grid-template-columns: auto minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-operation-list > button > span { width: 35px; height: 35px; border-radius: 8px; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); }.manager-mobile-operation-list > button > div, .manager-mobile-stocktake-list article > div:first-child, .manager-mobile-disposal-list article > div:first-child { min-width: 0; display: grid; gap: 4px; }.manager-mobile-operation-list strong, .manager-mobile-stocktake-list strong, .manager-mobile-disposal-list strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }.manager-mobile-operation-list small, .manager-mobile-stocktake-list small, .manager-mobile-disposal-list small { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }.manager-mobile-operation-list em { border-radius: 5px; padding: 4px 7px; color: var(--m-brand); background: var(--m-brand-tint); font-style: normal; font-size: 11px; white-space: nowrap; }.manager-mobile-inline-primary { min-height: 42px; border: 0; border-radius: 7px; color: #fff; background: var(--m-brand); font-size: 14px; }.manager-mobile-stocktake-list article, .manager-mobile-disposal-list article { grid-template-columns: minmax(0, 1fr) auto; gap: 9px; align-items: start; }.manager-mobile-stocktake-list article > span, .manager-mobile-disposal-list article > span { border-radius: 5px; padding: 4px 7px; color: var(--m-brand); background: var(--m-brand-tint); font-size: 11px; white-space: nowrap; }.manager-mobile-stocktake-actions, .manager-mobile-disposal-actions { grid-column: 1 / -1; display: flex; gap: 9px; }.manager-mobile-stocktake-actions button, .manager-mobile-disposal-actions button { min-height: 34px; border: 1px solid var(--m-line); border-radius: 6px; padding: 0 10px; color: var(--m-brand); background: var(--m-surface); font-size: 12px; }.manager-mobile-disposal-actions button:last-child, .manager-mobile-stocktake-actions button:last-child { color: var(--m-coral); border-color: var(--m-coral); }.manager-mobile-disposals-page { margin: 0 -16px; padding: 12px 16px; background: var(--m-surface); }.manager-mobile-disposals-page form { margin-bottom: 14px; }.manager-mobile-workspace-form fieldset { min-width: 0; margin: 0; border: 1px solid var(--m-line); border-radius: 8px; padding: 10px; }.manager-mobile-workspace-form legend { padding: 0 4px; color: var(--m-ink-2); font-size: 12px; }.manager-mobile-disposal-asset { grid-template-columns: auto minmax(0, 1fr); align-items: center; padding: 8px 0; border-bottom: 1px solid var(--m-line-soft); }.manager-mobile-disposal-asset:last-of-type { border-bottom: 0; }.manager-mobile-disposal-asset input { width: auto; }.manager-mobile-disposal-asset span { min-width: 0; display: grid; gap: 3px; }.manager-mobile-disposal-asset strong { overflow: hidden; color: var(--m-ink); text-overflow: ellipsis; white-space: nowrap; font-size: 13px; }.manager-mobile-disposal-asset small { color: var(--m-ink-3); font-size: 11px; }.manager-mobile-person-options { max-height: 150px; overflow: auto; border: 1px solid var(--m-line); border-radius: 7px; background: var(--m-surface); }.manager-mobile-person-options small { display: block; padding: 9px 10px; color: var(--m-ink-3); font-size: 12px; }.manager-mobile-person-options button { width: 100%; border: 0; border-bottom: 1px solid var(--m-line-soft); padding: 9px 10px; display: grid; gap: 3px; color: var(--m-ink); background: var(--m-surface); text-align: left; }.manager-mobile-person-options button:last-child { border-bottom: 0; }.manager-mobile-person-options strong { font-size: 13px; }.manager-mobile-person-options span { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }.manager-mobile-operation-sheet, .manager-mobile-stocktake-sheet { display: grid; gap: 12px; }.manager-mobile-operation-sheet header, .manager-mobile-stocktake-sheet header { margin-bottom: 0; }.manager-mobile-operation-sheet p, .manager-mobile-stocktake-sheet p { margin: 0; }.manager-mobile-operation-sheet .manager-mobile-operation-tabs { margin: 0 -2px; }.manager-mobile-operation-sheet .manager-mobile-operation-tabs button { min-height: 37px; }.manager-mobile-operation-sheet .manager-mobile-submit, .manager-mobile-stocktake-sheet .manager-mobile-submit { margin-top: 2px; }
.manager-mobile-inbound-page { margin: 0 -16px; padding: 0 16px 16px; background: var(--m-bg); }
.manager-mobile-inbound-form { display: grid; gap: 0; }
.manager-mobile-inbound-section { margin: 0 -16px; border-bottom: 10px solid var(--m-bg); padding: 20px 16px; background: var(--m-surface); }
.manager-mobile-inbound-section h2 { margin: 0 0 16px; display: flex; align-items: center; gap: 8px; color: var(--m-ink); font-size: 16px; line-height: 1.25; }
.manager-mobile-inbound-section h2 > span { width: 3px; height: 18px; background: var(--m-brand); }
.manager-mobile-inbound-fields { display: grid; gap: 13px; }
.manager-mobile-inbound-fields label { min-width: 0; display: grid; gap: 6px; margin: 0; color: var(--m-ink-2); font-size: 13px; }
.manager-mobile-inbound-fields input, .manager-mobile-inbound-fields select, .manager-mobile-inbound-fields textarea { min-width: 0; box-sizing: border-box; width: 100%; border: 1px solid var(--m-line); border-radius: 7px; padding: 10px; color: var(--m-ink); background: var(--m-surface); font: inherit; }
.manager-mobile-inbound-fields input:disabled { color: var(--m-ink); background: var(--m-bg); }
.manager-mobile-inbound-fields textarea { resize: vertical; line-height: 1.5; }
.manager-mobile-inbound-fields select { min-height: 41px; }
.manager-mobile-inbound-image-field { display: grid; gap: 8px; color: var(--m-ink-2); font-size: 13px; }
.manager-mobile-inbound-image-actions { min-height: 88px; display: flex; align-items: center; gap: 10px; }
.manager-mobile-inbound-image-actions img, .manager-mobile-inbound-image-picker { width: 88px; height: 88px; box-sizing: border-box; border-radius: 7px; object-fit: cover; }
.manager-mobile-inbound-image-picker { border: 1px dashed var(--m-line); display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); font-size: 28px; }
.manager-mobile-inbound-image-remove { width: 32px; height: 32px; border: 0; border-radius: 6px; display: grid; place-items: center; color: var(--m-coral); background: var(--m-coral-tint); font-size: 16px; }
.manager-mobile-inbound-image-change { min-height: 32px; border: 1px solid var(--m-line); border-radius: 6px; padding: 0 10px; color: var(--m-brand); background: var(--m-surface); font-size: 12px; }
.manager-mobile-inbound-submit { min-height: 48px; margin: 16px 0 0; }
.manager-mobile-count { min-height: 20px; display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.manager-mobile-count button { border: 0; padding: 2px 0; color: var(--m-brand); background: transparent; font: inherit; font-size: 12px; white-space: nowrap; }
.manager-mobile-app--allocation { padding-bottom: 0; }
.manager-mobile-receive-page, .manager-mobile-return-page, .manager-mobile-borrow-page, .manager-mobile-borrow-return-page, .manager-mobile-handover-page { min-height: calc(100dvh - 70px); padding-bottom: 76px; }
.manager-mobile-received-list, .manager-mobile-returned-list, .manager-mobile-borrowed-list, .manager-mobile-borrow-return-list, .manager-mobile-handover-list { display: grid; gap: 10px; }
.manager-mobile-allocation-card { box-sizing: border-box; overflow: hidden; border: 0; border-radius: 8px; color: var(--m-ink-2); background: var(--m-surface); }
.manager-mobile-allocation-card header { min-height: 52px; box-sizing: border-box; border-bottom: 1px solid var(--m-line-soft); padding: 0 14px; display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.manager-mobile-allocation-card header strong, .manager-mobile-allocation-card header button { min-width: 0; overflow: hidden; border: 0; padding: 0; color: var(--m-ink); background: transparent; font: inherit; font-size: 16px; font-weight: 700; line-height: 1.3; text-align: left; text-overflow: ellipsis; white-space: nowrap; }
.manager-mobile-allocation-card header button { cursor: pointer; }
.manager-mobile-allocation-status { flex: 0 0 auto; border-radius: 3px; padding: 5px 9px; color: var(--m-ink-3); background: #f0f2f5; font-size: 12px; line-height: 1; white-space: nowrap; }
.manager-mobile-allocation-status.is-used { color: var(--m-amber); background: var(--m-amber-tint); }.manager-mobile-allocation-status.is-idle { color: var(--m-green); background: var(--m-green-tint); }.manager-mobile-allocation-status.is-pending { color: var(--m-brand); background: var(--m-brand-tint); }.manager-mobile-allocation-status.is-returning { color: var(--m-coral); background: var(--m-coral-tint); }.manager-mobile-allocation-status.is-handover { color: var(--m-violet); background: var(--m-violet-tint); }.manager-mobile-allocation-status.is-repairing { color: var(--m-amber); background: var(--m-amber-tint); }.manager-mobile-allocation-status.is-borrow-returning { color: var(--m-teal); background: var(--m-teal-tint); }.manager-mobile-allocation-status.is-other { color: var(--m-ink-3); background: #f0f2f5; }
.manager-mobile-allocation-card__body { width: 100%; box-sizing: border-box; border: 0; padding: 14px; display: grid; gap: 11px; color: var(--m-ink-2); background: var(--m-surface); font: inherit; text-align: left; }
.manager-mobile-allocation-card__body:where(button) { cursor: pointer; }
.manager-mobile-allocation-card__body p { margin: 0; overflow-wrap: anywhere; font-size: 14px; line-height: 1.45; }
.manager-mobile-allocation-card footer { min-height: 42px; border-top: 1px solid var(--m-line-soft); padding: 0 14px; display: flex; align-items: center; justify-content: flex-end; }
.manager-mobile-received-return { min-width: 54px; min-height: 28px; border: 0; border-radius: 4px; padding: 0 9px; color: var(--m-brand); background: var(--m-brand-tint); font: inherit; font-size: 12px; }
.manager-mobile-allocation-create-bar { position: fixed; z-index: 15; right: 0; bottom: 0; left: 0; box-sizing: border-box; border-top: 1px solid var(--m-line-soft); padding: 8px 24px calc(8px + env(safe-area-inset-bottom)); display: flex; justify-content: center; background: rgba(255, 255, 255, .98); box-shadow: 0 -3px 10px rgba(28, 44, 64, .06); }
.manager-mobile-receive-create, .manager-mobile-borrow-create, .manager-mobile-return-create, .manager-mobile-borrow-return-create, .manager-mobile-handover-create { width: min(528px, 100%); min-height: 48px; border: 0; border-radius: 10px; color: #fff; background: var(--m-brand); font: inherit; font-size: 16px; font-weight: 600; }
</style>
