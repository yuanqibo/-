<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Box, ChatLineRound, Download, EditPen, Files, FullScreen, House, Memo, RefreshLeft, Search, Switch, TakeawayBox, Tickets, User } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { redirectToEcpLogin, usePortalSession } from '../core/auth/portal-session'
import { useAssets } from '../features/assets/composables/useAssets'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import AssetRequestDialog from '../features/approvals/components/AssetRequestDialog.vue'
import EmployeeSignatureView from '../features/signatures/components/EmployeeSignatureView.vue'
import type { ApprovalRecord } from '../features/approvals/types/approval'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetRecord } from '../features/assets/types/assets'
import { extractScannedAssetCode, matchesAssetScan } from '../features/assets/composables/assetScan'
import { FeishuScanConfigurationError, FeishuScanUnavailableError, isFeishuScanCancelled, scanWithFeishu } from '../features/assets/composables/feishuScan'
import { useMobilePageTitle } from '../shared/mobilePageTitle'
import { employeeLandingTarget } from '../shared/mobileLanding'

type MobileTab = 'home' | 'workspace' | 'signatures' | 'messages' | 'profile'
type AssetStatusFilter = 'all' | 'repairing' | 'returning' | 'handover' | 'borrowReturning'
type MobileHistoryState = {
  mobileAssetPortal: true
  activeTab: MobileTab
  assetPageOpen: boolean
  assetQuery: string
  scannedAssetCode: string
  assetStatusFilter: AssetStatusFilter
  detailId: string
  requestDetailId: string
  requestOpen: boolean
  requestAssetPickerOpen: boolean
  requestType: string
  requestAssetId: string
}

const { ready, user, errorMessage } = usePortalSession()
const { state, assets, store, operations: assetOperations, loadAssets, loadOperations: loadAssetOperations, loadStore: loadAssetStore } = useAssets()
const operations = computed(() => assetOperations?.value || [])
const loadOperations = loadAssetOperations || (() => Promise.resolve())
const loadStore = loadAssetStore || (() => Promise.resolve())
const { rows: approvalRows, load: loadApprovals } = useApprovals()
const props = defineProps<{ landingPath?: string }>()
const emit = defineEmits<{ (event: 'switch-to-manager'): void; (event: 'landingApplied'): void }>()
const activeTab = ref<MobileTab>('home')
const assetPageOpen = ref(false)
const assetQuery = ref('')
const scannedAssetCode = ref('')
const assetStatusFilter = ref<AssetStatusFilter>('all')
const scanBusy = ref(false)
const detail = ref<AssetRecord | null>(null)
const requestDetail = ref<ApprovalRecord | null>(null)
const requestOpen = ref(false)
const requestAssetPickerOpen = ref(false)
const requestType = ref('资产领用')
const requestAssetId = ref('')
const selfServiceActions = [
  { label: '资产领用', type: '资产领用', tone: 'blue', settingKey: 'receiveAsset', icon: TakeawayBox },
  { label: '资产借用', type: '资产借用', tone: 'sky', settingKey: 'borrowAsset', icon: Switch },
  { label: '资产退还', type: '资产退还', tone: 'coral', settingKey: 'returnAsset', icon: RefreshLeft },
  { label: '借用归还', type: '资产归还', tone: 'teal', settingKey: 'giveBackAsset', icon: Download },
  { label: '资产交接', type: '资产交接', tone: 'violet', settingKey: 'handoverAsset', icon: User }
]
const selfServiceSettingKeys = new Map(selfServiceActions.map((action) => [action.type, action.settingKey]))
const selfServiceSettings = computed<Record<string, unknown>>(() => {
  const settings = store?.value?.assetPortalSelfServiceSettingsV9
  return settings && typeof settings === 'object' && !Array.isArray(settings) ? settings : {}
})
const selfServiceEnabled = (key: string): boolean => {
  const setting = selfServiceSettings.value[key]
  return Boolean(setting && typeof setting === 'object' && (setting as { enabled?: boolean }).enabled === true)
}
const selfServiceEnabledFor = (type: string): boolean => {
  const key = selfServiceSettingKeys.get(type)
  return Boolean(key && selfServiceEnabled(key))
}
const enabledSelfServiceActions = computed(() => selfServiceActions.filter((action) => selfServiceEnabled(action.settingKey)))
const selfServiceSettingsReady = ref(false)
const selfServiceNotice = computed(() => {
  if (!selfServiceSettingsReady.value) return '正在加载资产自助配置…'
  if (!enabledSelfServiceActions.value.length) return '资产自助申请暂未开放，如需办理请联系资产管理员。'
  const labels = enabledSelfServiceActions.value.map((action) => action.label)
  return `${labels.join('、')}申请可在工作台发起。`
})
const historyReady = ref(false)
const restoringHistory = ref(false)
const normalize = (value: unknown): string => String(value || '').trim().toLowerCase()
const matchesCurrentSubject = (value: unknown): boolean => {
  const candidate = normalize(value)
  if (!candidate) return false
  const subjects = [user.value?.externalSubject, user.value?.directorySubject]
    .map(normalize)
    .filter(Boolean)
    .flatMap((subject) => [subject, subject.replace(/^ecp:/, '')])
  return subjects.includes(candidate)
}
const matchesAsset = (asset: AssetRecord, value: string): boolean => {
  return matchesAssetScan(asset, value)
}
const filteredAssets = computed(() => {
  const value = assetQuery.value.trim()
  return assets.value.filter((asset) => !value || matchesAsset(asset, value)
    || [asset.name, asset.brand, asset.model, asset.category, asset.location].some((item) => normalize(item).includes(normalize(value))))
})
const isMine = (asset: AssetRecord): boolean => {
  const ownerSubject = normalize(asset.ownerSubject)
  if (ownerSubject) return matchesCurrentSubject(ownerSubject)
  return !ownerSubject && normalize(asset.owner) === normalize(user.value?.name)
}
const myAssets = computed(() => assets.value.filter(isMine))
const scannedAsset = computed(() => {
  const value = scannedAssetCode.value
  const matches = value ? assets.value.filter((asset) => matchesAsset(asset, value)) : []
  return matches.length === 1 ? matches[0] : null
})
const canSwitchToManager = computed(() => Boolean(user.value?.managerRoleCode))
const myRequests = computed(() => approvalRows.value.filter((item) => {
  const applicantSubject = normalize(item.applicantSubject)
  if (applicantSubject) return matchesCurrentSubject(applicantSubject)
  return !applicantSubject && normalize(item.applicant) === normalize(user.value?.name)
}))
const pendingStatuses = new Set(['审批中', '待审批', '待执行'])
const pendingRequests = computed(() => myRequests.value.filter((item) => pendingStatuses.has(String(item.status || ''))))
const oaStatusText = (item: ApprovalRecord): string => {
  if (item.oaStatus === 0) return '待审批'
  if (item.oaStatus === 1) return '已通过'
  if (item.oaStatus === 2) return '已驳回'
  if (item.oaStatus === 3) return '状态未知'
  if (item.approvalStatus === 'APPROVED') return '已通过'
  if (item.approvalStatus === 'REJECTED') return '已驳回'
  return item.approvalProvider === 'OA' ? '待同步' : '-'
}
const oaSubmitText = (item: ApprovalRecord): string => {
  if (item.submitStatus === 'SUBMITTING') return '提交中'
  if (item.submitStatus === 'SUBMITTED') return item.manualReviewRequired ? '已提交，需人工核对' : '已提交'
  if (item.submitStatus === 'FAILED') return '提交失败，需人工核对'
  if (item.submitStatus === 'UNKNOWN') return '提交状态未知'
  return '-'
}
const oaExecutionText = (item: ApprovalRecord): string => {
  if (item.executionStatus === 'SUCCEEDED') return '已完成'
  if (item.executionStatus === 'FAILED') return '执行失败，等待重试'
  if (item.executionStatus === 'DEAD') return '执行失败，需人工处理'
  if (item.executionStatus === 'NOT_REQUIRED') return '无需执行'
  if (item.executionStatus === 'SKIPPED') return '无需执行'
  return '待执行'
}
const oaProcessNumberText = (item: ApprovalRecord): string => {
  if (item.approvalProvider !== 'OA') return '-'
  const number = String(item.oaProcessNumber || '').trim()
  if (number) return number
  const fallback = String(item.externalApprovalId || item.approvalNo || '').trim()
  return fallback ? `${fallback}（单号）` : '-'
}
const formatOaTime = (value: unknown): string => {
  const raw = String(value || '').trim()
  if (!raw) return '-'
  // 后端 Instant 带微秒/纳秒小数，JS Date 只认毫秒，先截断到 3 位
  const date = new Date(raw.replace(/(\.\d{3})\d+/, '$1'))
  return Number.isNaN(date.getTime()) ? raw : date.toLocaleString('zh-CN', { hour12: false })
}
const requestAssetList = computed(() => {
  if (!requestDetail.value) return []
  const ids = Array.isArray(requestDetail.value.assetIds) ? requestDetail.value.assetIds : []
  const byId = new Map(assets.value.map((asset) => [asset.id, asset]))
  return ids.map((id) => byId.get(id)).filter((asset): asset is AssetRecord => Boolean(asset))
})
const signatureTypes = new Set(['RECEIVE', 'BORROW', 'HANDOVER'])
const pendingSignatureCount = computed(() => operations.value.filter((item) => signatureTypes.has(item.type) && item.status === '待签字' && item.canSign).length)
const statusText = (asset: AssetRecord): string => displayAssetStatus(asset).trim()
const statusMatches = (asset: AssetRecord, filter: AssetStatusFilter): boolean => {
  if (filter === 'all') return true
  const status = statusText(asset)
  if (filter === 'repairing') return ['报修中', '维修中', '维修'].includes(status)
  if (filter === 'returning') return ['退还中', '退库审批中', '退库'].includes(status)
  if (filter === 'handover') return ['交接中', '交接审批中', '交接待签字'].includes(status)
  return ['归还中', '借用归还中', '归还审批中'].includes(status)
}
const statusCount = (filter: AssetStatusFilter): number => myAssets.value.filter((asset) => statusMatches(asset, filter)).length
const visibleAssets = computed(() => {
  // A successful scan is a one-item lookup within the ECP-authorized asset catalog.
  // Manual search keeps the existing "我的资产" scope.
  if (scannedAsset.value) return [scannedAsset.value]
  return filteredAssets.value.filter((asset) => isMine(asset) && statusMatches(asset, assetStatusFilter.value))
})
const assetStatusTabs: Array<{ key: AssetStatusFilter; label: string }> = [
  { key: 'all', label: '全部' },
  { key: 'repairing', label: '报修中' },
  { key: 'returning', label: '退还中' },
  { key: 'handover', label: '交接中' },
  { key: 'borrowReturning', label: '归还中' }
]

const employeePageTitle = computed(() => {
  if (requestOpen.value) return ({ 资产归还: '借用归还' } as Record<string, string>)[requestType.value] || requestType.value || '资产申请'
  if (assetPageOpen.value) return '我的资产'
  if (activeTab.value === 'workspace') return '工作台'
  if (activeTab.value === 'signatures') return '我的签字'
  if (activeTab.value === 'messages') return '消息'
  if (activeTab.value === 'profile') return '我的'
  return '首页'
})
useMobilePageTitle(employeePageTitle)

const mobileHistoryState = (): MobileHistoryState => ({
  mobileAssetPortal: true,
  activeTab: activeTab.value,
  assetPageOpen: assetPageOpen.value,
  assetQuery: assetQuery.value,
  scannedAssetCode: scannedAssetCode.value,
  assetStatusFilter: assetStatusFilter.value,
  detailId: detail.value?.id || '',
  requestDetailId: requestDetail.value?.id || '',
  requestOpen: requestOpen.value,
  requestAssetPickerOpen: requestAssetPickerOpen.value,
  requestType: requestType.value,
  requestAssetId: requestAssetId.value
})
const isMobileHistoryState = (value: unknown): value is MobileHistoryState => {
  return Boolean(value && typeof value === 'object' && (value as { mobileAssetPortal?: unknown }).mobileAssetPortal === true)
}
const replaceMobileHistory = (): void => {
  if (!historyReady.value || typeof window === 'undefined') return
  window.history.replaceState(mobileHistoryState(), '')
}
const navigateMobile = (action: () => void): void => {
  if (!historyReady.value || typeof window === 'undefined') {
    action()
    return
  }
  replaceMobileHistory()
  action()
  window.history.pushState(mobileHistoryState(), '')
}
const restoreMobileHistory = async (state: MobileHistoryState): Promise<void> => {
  restoringHistory.value = true
  activeTab.value = state.activeTab
  assetPageOpen.value = state.assetPageOpen
  assetQuery.value = state.assetQuery
  scannedAssetCode.value = state.scannedAssetCode || ''
  assetStatusFilter.value = state.assetStatusFilter
  detail.value = state.detailId ? assets.value.find((asset) => asset.id === state.detailId) || null : null
  requestDetail.value = state.requestDetailId
    ? approvalRows.value.find((item) => item.id === state.requestDetailId) || null
    : null
  requestOpen.value = state.requestOpen
  requestAssetPickerOpen.value = Boolean(state.requestAssetPickerOpen)
  requestType.value = state.requestType
  requestAssetId.value = state.requestAssetId
  await nextTick()
  restoringHistory.value = false
}
const handleMobilePopState = (event: PopStateEvent): void => {
  if (isMobileHistoryState(event.state)) void restoreMobileHistory(event.state)
}
const openTab = (tab: MobileTab): void => {
  if (activeTab.value === tab && !assetPageOpen.value) return
  navigateMobile(() => {
    activeTab.value = tab
    assetPageOpen.value = false
  })
}
const applyLandingPath = (): void => {
  if (!props.landingPath) return
  const target = employeeLandingTarget(props.landingPath)
  emit('landingApplied')
  if (target) openTab(target)
}
watch(() => props.landingPath, (value) => { if (value) applyLandingPath() })
const openDetail = (asset: AssetRecord): void => {
  navigateMobile(() => { detail.value = asset })
}
const openRequestDetail = (item: ApprovalRecord): void => {
  navigateMobile(() => { requestDetail.value = item })
}
const closeCurrentLayer = (): void => {
  if (historyReady.value && typeof window !== 'undefined' && isMobileHistoryState(window.history.state)) {
    window.history.back()
    return
  }
  detail.value = null
  requestDetail.value = null
  requestAssetPickerOpen.value = false
  requestOpen.value = false
}
const setRequestOpen = (value: boolean): void => {
  if (value) {
    requestOpen.value = true
    return
  }
  if (requestOpen.value) closeCurrentLayer()
}
const setRequestAssetPickerOpen = (value: boolean): void => {
  if (value) {
    navigateMobile(() => { requestAssetPickerOpen.value = true })
    return
  }
  if (requestAssetPickerOpen.value) closeCurrentLayer()
}

const loadMobileData = async (): Promise<void> => {
  try {
    await Promise.all([loadAssets(true), loadApprovals(), loadOperations(true), loadStore()])
  } finally {
    selfServiceSettingsReady.value = true
  }
}
const handleRequestSubmitted = async (): Promise<void> => {
  // The detail sheet stores the asset row that was visible before the request.
  // Reload the catalog and close that snapshot so Feishu/mobile users do not
  // continue seeing the old status after a successful self-service request.
  detail.value = null
  requestAssetId.value = ''
  await loadMobileData()
}
const openScanner = async (): Promise<void> => {
  if (scanBusy.value) return
  scanBusy.value = true
  try {
    const value = extractScannedAssetCode(await scanWithFeishu())
    if (value) {
      assetQuery.value = value
      scannedAssetCode.value = value
      assetStatusFilter.value = 'all'
      const matches = assets.value.filter((item) => matchesAsset(item, value))
      if (matches.length === 1) openDetail(matches[0])
      else if (matches.length > 1) ElMessage.warning('扫码内容匹配多项资产，请检查资产编码')
      else ElMessage.warning('未找到匹配的资产，请检查编码')
    } else {
      ElMessage.info('飞书没有返回扫码内容')
    }
  } catch (error) {
    if (error instanceof FeishuScanUnavailableError) {
      ElMessage.warning('请在飞书客户端中使用扫一扫')
    } else if (error instanceof FeishuScanConfigurationError) {
      ElMessage.warning('飞书扫码服务未配置完成，请联系管理员')
    } else if (isFeishuScanCancelled(error)) {
      return
    } else {
      ElMessage.warning('扫码失败，请重试')
    }
  } finally {
    scanBusy.value = false
  }
}
const clearScanResult = (): void => {
  scannedAssetCode.value = ''
}
const showAssets = (filter: AssetStatusFilter = 'all'): void => {
  navigateMobile(() => {
    assetStatusFilter.value = filter
    assetPageOpen.value = true
  })
}
const openRequest = (type: string, asset?: AssetRecord): void => {
  if (!selfServiceEnabledFor(type)) {
    ElMessage.info('该资产自助功能暂未开放，请联系资产管理员')
    return
  }
  // Do not keep an asset snapshot in the history state behind the request
  // layer: closing the request would otherwise restore the pre-request status.
  detail.value = null
  navigateMobile(() => {
    requestType.value = type
    requestAssetId.value = asset?.id || ''
    requestAssetPickerOpen.value = false
    requestOpen.value = true
  })
}
const detailReturnRequestType = computed(() => detail.value && ['借用', '借用中'].includes(String(detail.value.status || ''))
  ? '资产归还'
  : '资产退还')
const showDetailReturnAction = computed(() => Boolean(detail.value && isMine(detail.value) && selfServiceEnabledFor(detailReturnRequestType.value)))
const showDetailHandoverAction = computed(() => Boolean(detail.value && isMine(detail.value) && selfServiceEnabled('handoverAsset')))
const statusClass = (status: string): string => {
  if (['退还中', '退库审批中', '退库'].includes(status)) return 'is-returning'
  if (['交接中', '交接审批中', '交接待签字'].includes(status)) return 'is-handover'
  if (['报修中', '维修中', '维修'].includes(status)) return 'is-repairing'
  if (['归还中', '借用归还中', '归还审批中'].includes(status)) return 'is-borrow-returning'
  if (['空闲', '上架'].includes(status)) return 'is-idle'
  if (['领用', '借用', '借用中'].includes(status)) return 'is-used'
  if (['审批中', '待审批', '待执行'].includes(status)) return 'is-pending'
  return 'is-other'
}
const assetAccentClass = (status: string): string => statusClass(status).replace(/^is-/, 'mobile-asset-accent--')
watch(ready, (value) => { if (value) void loadMobileData() }, { immediate: true })
watch([activeTab, assetPageOpen, assetQuery, scannedAssetCode, assetStatusFilter, detail, requestDetail, requestOpen, requestAssetPickerOpen, requestType, requestAssetId], () => {
  if (!restoringHistory.value) replaceMobileHistory()
})
onMounted(() => {
  if (typeof window === 'undefined') return
  historyReady.value = true
  replaceMobileHistory()
  applyLandingPath()
  window.addEventListener('popstate', handleMobilePopState)
})
onBeforeUnmount(() => {
  if (typeof window !== 'undefined') window.removeEventListener('popstate', handleMobilePopState)
})
</script>

<template>
  <main v-if="!ready || !user" class="mobile-auth-gate" aria-busy="true" aria-label="正在加载移动资产工作台">
    <template v-if="errorMessage">
      <div class="mobile-auth-gate__mark"><el-icon><User /></el-icon></div>
      <strong>{{ errorMessage }}</strong>
      <span>ECP 登录未完成，请在当前设备重新登录</span>
      <button type="button" class="mobile-auth-gate__login" @click="redirectToEcpLogin">使用 ECP 重新登录</button>
    </template>
  </main>
  <main v-else class="mobile-app">
    <header v-if="!assetPageOpen && activeTab !== 'workspace' && activeTab !== 'signatures'" class="mobile-header">
      <div>
        <span v-if="activeTab === 'home'" class="mobile-eyebrow">资产管理</span>
        <h1>{{ activeTab === 'messages' ? '消息' : activeTab === 'profile' ? '我的' : `你好，${user?.name || '同事'}` }}</h1>
      </div>
    </header>

    <section v-if="assetPageOpen" class="mobile-assets-page">
      <div class="mobile-assets-toolbar"><label class="mobile-assets-search"><el-icon><Search /></el-icon><input v-model="assetQuery" type="text" inputmode="search" autocomplete="off" placeholder="请输入关键字搜索" @input="clearScanResult"></label><button type="button" class="mobile-assets-scan" aria-label="飞书扫码查资产" :disabled="scanBusy" @click="openScanner"><el-icon><FullScreen /></el-icon></button></div>
      <div class="mobile-status-tabs" role="tablist" aria-label="资产状态筛选"><button v-for="tab in assetStatusTabs" :key="tab.key" type="button" role="tab" :aria-selected="assetStatusFilter === tab.key" :class="[`mobile-status-tab--${tab.key}`, { active: assetStatusFilter === tab.key }]" @click="assetStatusFilter = tab.key">{{ tab.label }}</button></div>
      <div class="mobile-assets-count">共 {{ visibleAssets.length }} 项资产</div>
      <div v-if="visibleAssets.length" class="mobile-asset-list mobile-asset-list-wide"><button v-for="asset in visibleAssets" :key="asset.id" class="mobile-asset-card mobile-asset-card-detail" :class="assetAccentClass(displayAssetStatus(asset))" type="button" @click="openDetail(asset)"><div class="mobile-asset-code-row"><span>资产编码：{{ displayAssetCode(asset) }}</span><em class="mobile-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></div><div class="mobile-asset-detail-body"><span class="mobile-asset-image"><img v-if="asset.image" :src="asset.image" alt=""><el-icon v-else><Box /></el-icon></span><span class="mobile-asset-copy"><strong>{{ asset.name || '未命名资产' }}</strong><small>领用时间：{{ asset.receiveDate || asset.borrowDate || asset.purchaseDate || '-' }}</small><small>品牌-型号：{{ [asset.brand, asset.model].filter(Boolean).join(' ') || '-' }}</small><small>管理员：{{ asset.custodian || '-' }}</small></span></div></button></div>
      <div v-else class="mobile-empty"><el-icon><Box /></el-icon><span>{{ assetQuery ? '未找到匹配资产' : '暂无资产' }}</span></div>
    </section>

    <section v-else-if="activeTab === 'home'" class="mobile-home">
      <section class="mobile-summary-grid" aria-label="工作摘要">
        <button type="button" class="mobile-summary--assets" @click="showAssets('all')"><span>我的资产</span><strong>{{ myAssets.length }}</strong><el-icon><Files /></el-icon></button>
        <button type="button" class="mobile-summary--approvals" @click="openTab('messages')"><span>审批任务</span><strong>{{ pendingRequests.length }}</strong><el-icon><Memo /></el-icon></button>
      </section>

      <section class="mobile-data-section"><h2>我的数据</h2><div class="mobile-data-grid">
        <button type="button" class="mobile-data--all" :class="{ active: assetStatusFilter === 'all' }" @click="showAssets('all')"><span>全部资产</span><strong>{{ statusCount('all') }}</strong></button>
        <button type="button" class="mobile-data--repairing" :class="{ active: assetStatusFilter === 'repairing' }" @click="showAssets('repairing')"><span>报修中</span><strong>{{ statusCount('repairing') }}</strong></button>
        <button type="button" class="mobile-data--returning" :class="{ active: assetStatusFilter === 'returning' }" @click="showAssets('returning')"><span>退还中</span><strong>{{ statusCount('returning') }}</strong></button>
        <button type="button" class="mobile-data--handover" :class="{ active: assetStatusFilter === 'handover' }" @click="showAssets('handover')"><span>交接中</span><strong>{{ statusCount('handover') }}</strong></button>
        <button type="button" class="mobile-data--borrow-returning" :class="{ active: assetStatusFilter === 'borrowReturning' }" @click="showAssets('borrowReturning')"><span>归还中</span><strong>{{ statusCount('borrowReturning') }}</strong></button>
      </div></section>
    </section>

    <section v-else-if="activeTab === 'workspace'" class="mobile-workspace-page">
      <section class="mobile-workspace-section" aria-labelledby="mobile-workspace-self-service">
        <h2 id="mobile-workspace-self-service">资产自助</h2>
        <div v-if="enabledSelfServiceActions.length" class="mobile-workspace-grid">
          <button v-for="action in enabledSelfServiceActions" :key="action.type" type="button" class="mobile-workspace-action" :class="`mobile-workspace-action--${action.tone}`" @click="openRequest(action.type)"><span><el-icon><component :is="action.icon" /></el-icon></span><strong>{{ action.label }}</strong></button>
        </div>
        <div v-else-if="selfServiceSettingsReady" class="mobile-empty"><el-icon><TakeawayBox /></el-icon><span>资产自助暂未开放</span></div>
        <div v-else class="mobile-empty"><span>正在加载</span></div>
      </section>
      <section class="mobile-workspace-section" aria-labelledby="mobile-workspace-tasks">
        <h2 id="mobile-workspace-tasks">我的任务</h2>
        <div class="mobile-workspace-grid mobile-workspace-grid--tasks">
          <button type="button" class="mobile-workspace-action mobile-workspace-action--blue" @click="openTab('signatures')"><span><el-icon><EditPen /></el-icon></span><strong>我的签字</strong><em v-if="pendingSignatureCount" class="mobile-workspace-badge">{{ pendingSignatureCount > 9 ? '9+' : pendingSignatureCount }}</em></button>
          <button type="button" class="mobile-workspace-action mobile-workspace-action--blue" @click="openTab('messages')"><span><el-icon><Tickets /></el-icon></span><strong>我的申请</strong></button>
          <button type="button" class="mobile-workspace-action mobile-workspace-action--amber" @click="openTab('messages')"><span><el-icon><Memo /></el-icon></span><strong>审批中</strong></button>
          <button type="button" class="mobile-workspace-action mobile-workspace-action--coral" @click="showAssets('returning')"><span><el-icon><RefreshLeft /></el-icon></span><strong>退还中</strong></button>
          <button type="button" class="mobile-workspace-action mobile-workspace-action--violet" @click="showAssets('handover')"><span><el-icon><User /></el-icon></span><strong>交接中</strong></button>
        </div>
      </section>
    </section>

    <section v-else-if="activeTab === 'signatures'" class="mobile-signature-page">
      <EmployeeSignatureView mobile @back="openTab('workspace')" />
    </section>

    <section v-else-if="activeTab === 'messages'" class="mobile-message-page">
      <article class="mobile-system-message"><span class="mobile-system-message__icon"><el-icon><Memo /></el-icon></span><div><strong>系统信息</strong><p>{{ selfServiceNotice }}</p></div></article>
      <div class="mobile-message-section-head"><strong>我的申请</strong><span>{{ myRequests.length }} 条</span></div>
      <div v-if="myRequests.length" class="mobile-request-list">
        <button v-for="item in myRequests" :key="item.id" type="button" class="mobile-request-item" @click="openRequestDetail(item)">
          <span class="mobile-request-item__head"><strong>{{ item.type || '资产申请' }}</strong><em class="mobile-status" :class="statusClass(item.status)">{{ item.status || '-' }}</em></span>
          <span class="mobile-request-item__no">{{ item.id }}</span>
          <span class="mobile-request-item__meta"><span>{{ item.date || '-' }}</span><span v-if="item.approvalProvider === 'OA'">OA · {{ oaStatusText(item) }}</span><span v-if="item.oaCurrentOperators?.length">审批人：{{ item.oaCurrentOperators.join('、') }}</span></span>
        </button>
      </div>
      <div v-else class="mobile-empty"><el-icon><Tickets /></el-icon><span>暂无申请记录</span></div>
    </section>

    <section v-else class="mobile-profile-page"><section class="mobile-profile-card"><span class="mobile-profile-avatar"><el-icon><User /></el-icon></span><div><strong>{{ user?.name || '同事' }}</strong><small>{{ user?.department || user?.company || 'ECP 统一账号' }}</small></div></section><button v-if="canSwitchToManager" class="mobile-profile-link mobile-profile-switch" type="button" @click="emit('switch-to-manager')"><span><el-icon><Switch /></el-icon>切换至管理端</span></button></section>

    <nav v-if="!assetPageOpen" class="mobile-bottom-nav" aria-label="移动端导航">
      <button type="button" :class="{ active: activeTab === 'home' }" @click="openTab('home')"><el-icon><House /></el-icon><span>首页</span></button>
      <button type="button" :class="{ active: activeTab === 'workspace' || activeTab === 'signatures' }" @click="openTab('workspace')"><el-icon><Memo /></el-icon><span>工作台</span></button>
      <button type="button" :class="{ active: activeTab === 'messages' }" @click="openTab('messages')"><el-icon><ChatLineRound /></el-icon><span>消息</span><b v-if="pendingRequests.length">{{ pendingRequests.length > 9 ? '9+' : pendingRequests.length }}</b></button>
      <button type="button" :class="{ active: activeTab === 'profile' }" @click="openTab('profile')"><el-icon><User /></el-icon><span>我的</span></button>
    </nav>

    <div v-if="detail" class="mobile-sheet-backdrop" @click.self="closeCurrentLayer"><section class="mobile-sheet mobile-detail-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><div class="mobile-sheet-head"><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="closeCurrentLayer">×</button></div><div class="mobile-detail-code">{{ displayAssetCode(detail) }}<span class="mobile-status" :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl class="mobile-detail-grid"><div><dt>分类</dt><dd>{{ detail.category || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>管理员</dt><dd>{{ detail.custodian || '-' }}</dd></div></dl><div v-if="showDetailReturnAction || showDetailHandoverAction" class="mobile-detail-actions"><button v-if="showDetailReturnAction" type="button" @click="openRequest(detailReturnRequestType, detail)">{{ detailReturnRequestType === '资产归还' ? '申请归还' : '申请退还' }}</button><button v-if="showDetailHandoverAction" type="button" @click="openRequest('资产交接', detail)">发起交接</button></div></section></div>

    <div v-if="requestDetail" class="mobile-sheet-backdrop" @click.self="closeCurrentLayer"><section class="mobile-sheet mobile-detail-sheet" role="dialog" aria-modal="true" aria-label="申请详情"><div class="mobile-sheet-head"><h2>申请详情</h2><button type="button" aria-label="关闭" @click="closeCurrentLayer">×</button></div><div class="mobile-detail-code">{{ requestDetail.id }}<span class="mobile-status" :class="statusClass(requestDetail.status)">{{ requestDetail.status || '-' }}</span></div><dl class="mobile-detail-grid"><div><dt>申请类型</dt><dd>{{ requestDetail.type || '-' }}</dd></div><div><dt>申请人</dt><dd>{{ requestDetail.applicant || '-' }}</dd></div><div><dt>申请日期</dt><dd>{{ requestDetail.date || '-' }}</dd></div><div><dt>审批平台</dt><dd>{{ requestDetail.approvalProvider === 'OA' ? 'OA' : requestDetail.system || '-' }}</dd></div><div><dt>OA 流程编号</dt><dd>{{ oaProcessNumberText(requestDetail) }}</dd></div><div><dt>OA 单号</dt><dd>{{ requestDetail.externalApprovalId || requestDetail.approvalNo || '-' }}</dd></div><div><dt>OA 状态</dt><dd>{{ oaStatusText(requestDetail) }}</dd></div><div><dt>当前节点</dt><dd>{{ requestDetail.currentNode || '-' }}</dd></div><div><dt>当前审批人</dt><dd>{{ (requestDetail.oaCurrentOperators || []).join('、') || '-' }}</dd></div><div><dt>提交状态</dt><dd>{{ requestDetail.approvalProvider === 'OA' ? oaSubmitText(requestDetail) : '-' }}</dd></div><div><dt>OA 发起时间</dt><dd>{{ formatOaTime(requestDetail.oaCreatedAt) }}</dd></div><div><dt>最后同步</dt><dd>{{ formatOaTime(requestDetail.oaSyncedAt) }}</dd></div><div><dt>资产执行</dt><dd>{{ requestDetail.approvalProvider === 'OA' ? oaExecutionText(requestDetail) : '-' }}</dd></div><div><dt>申请说明</dt><dd>{{ requestDetail.reason || '-' }}</dd></div></dl><section class="mobile-request-assets"><h3>申请明细 <span>{{ requestAssetList.length }} 项</span></h3><ul v-if="requestAssetList.length"><li v-for="asset in requestAssetList" :key="asset.id"><strong>{{ asset.name || '资产' }}</strong><span>{{ displayAssetCode(asset) }}</span><small>{{ [asset.brand, asset.model].filter(Boolean).join(' ') || '-' }} · {{ asset.location || '-' }}</small></li></ul><p v-else class="mobile-request-assets__empty">{{ requestDetail.asset || '暂无关联资产明细' }}</p></section><div v-if="requestDetail.approvalProvider === 'OA' && (requestDetail.approvalSyncError || requestDetail.executionError)" class="mobile-request-warning"><strong>同步/执行异常</strong><p>{{ requestDetail.approvalSyncError || requestDetail.executionError }}</p></div></section></div>

    <AssetRequestDialog :model-value="requestOpen" :type="requestType" :preselected-asset-id="requestAssetId" mobile :asset-picker-open="requestAssetPickerOpen" @update:model-value="setRequestOpen" @update:asset-picker-open="setRequestAssetPickerOpen" @submitted="handleRequestSubmitted" />
    <div v-if="state.loading" class="mobile-loading" aria-live="polite">正在加载</div>
  </main>
</template>

<style>
/* Employee mobile semantic palette. One colour per business meaning. */
:root {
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
.mobile-auth-gate { display: grid; place-items: center; align-content: center; gap: 9px; padding: 24px; color: var(--m-ink-3); text-align: center; background: var(--m-bg); }.mobile-auth-gate strong { color: var(--m-ink); font-size: 16px; }.mobile-auth-gate span { font-size: 12px; }.mobile-auth-gate__mark { width: 50px; height: 50px; margin-bottom: 5px; border-radius: 14px; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); font-size: 24px; }
.mobile-auth-gate__login { margin-top: 8px; min-height: 38px; padding: 0 18px; border: 0; border-radius: 8px; color: #fff; background: var(--m-brand); font-size: 13px; }
.mobile-app { min-height: 100dvh; padding: 18px 16px calc(86px + env(safe-area-inset-bottom)); color: var(--m-ink); background: var(--m-bg); overflow: auto; }
.mobile-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 20px; }
.mobile-eyebrow { color: var(--m-brand); font-size: 12px; }
.mobile-header h1 { margin: 5px 0 0; font-size: 24px; line-height: 1.2; letter-spacing: 0; }
.mobile-asset-list, .mobile-request-list { display: grid; gap: 8px; }
.mobile-asset-card, .mobile-request-card { width: 100%; min-height: 68px; border: 1px solid var(--m-line); border-left: 3px solid var(--card-accent, var(--m-line)); border-radius: 11px; padding: 11px 12px; display: flex; align-items: center; gap: 10px; color: var(--m-ink); background: var(--m-surface); text-align: left; }
.mobile-asset-mark { width: 35px; height: 35px; flex: 0 0 auto; border-radius: 9px; display: grid; place-items: center; color: var(--m-brand); background: var(--m-brand-tint); }
.mobile-asset-copy { min-width: 0; flex: 1; display: grid; gap: 4px; }
.mobile-asset-copy strong { overflow: hidden; font-size: 14px; text-overflow: ellipsis; white-space: nowrap; }
.mobile-asset-copy small, .mobile-request-card small { overflow: hidden; color: var(--m-ink-3); font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
.mobile-status { flex: 0 0 auto; padding: 4px 7px; border-radius: 5px; font-size: 11px; white-space: nowrap; }
.mobile-status.is-idle { color: var(--m-green); background: var(--m-green-tint); }.mobile-status.is-used { color: var(--m-amber); background: var(--m-amber-tint); }.mobile-status.is-pending { color: var(--m-brand); background: var(--m-brand-tint); }.mobile-status.is-other { color: var(--m-ink-3); background: #f0f2f5; }
.mobile-status.is-returning { color: var(--m-coral); background: var(--m-coral-tint); }
.mobile-status.is-handover { color: var(--m-violet); background: var(--m-violet-tint); }
.mobile-status.is-repairing { color: var(--m-amber); background: var(--m-amber-tint); }
.mobile-status.is-borrow-returning { color: var(--m-teal); background: var(--m-teal-tint); }
.mobile-asset-accent--returning { --card-accent: var(--m-coral); }
.mobile-asset-accent--handover { --card-accent: var(--m-violet); }
.mobile-asset-accent--repairing { --card-accent: var(--m-amber); }
.mobile-asset-accent--borrow-returning { --card-accent: var(--m-teal); }
.mobile-asset-accent--idle { --card-accent: var(--m-green); }
.mobile-asset-accent--used { --card-accent: var(--m-amber); }
.mobile-asset-accent--pending { --card-accent: var(--m-brand); }
.mobile-empty { min-height: 120px; border: 1px dashed #ccd8e4; border-radius: 11px; display: grid; place-items: center; align-content: center; gap: 8px; color: var(--m-ink-3); font-size: 13px; background: rgba(255,255,255,.58); }
.mobile-empty .el-icon { font-size: 26px; }
.mobile-tab-content { display: grid; gap: 14px; }.mobile-asset-list-wide { margin-top: 2px; }.mobile-request-card { justify-content: space-between; }.mobile-request-card > div { min-width: 0; display: grid; gap: 5px; }.mobile-primary-button { min-height: 46px; border: 0; border-radius: 10px; display: flex; align-items: center; justify-content: center; gap: 7px; color: #fff; background: var(--m-brand); font-weight: 600; }
.mobile-approval-card { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: start; }.mobile-approval-card .mobile-status { grid-column: 2; grid-row: 1; }.mobile-approval-actions { grid-column: 1 / -1; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 11px; }.mobile-approval-actions button { min-height: 38px; border-radius: 8px; display: flex; align-items: center; justify-content: center; gap: 4px; font-size: 13px; }.mobile-approval-actions__reject { border: 1px solid #e8c6c1; color: var(--m-coral); background: var(--m-coral-tint); }.mobile-approval-actions__approve { border: 1px solid var(--m-brand); color: #fff; background: var(--m-brand); }
.mobile-bottom-nav { position: fixed; z-index: 20; right: 0; bottom: 0; left: 0; min-height: 66px; padding: 7px 8px calc(7px + env(safe-area-inset-bottom)); border-top: 1px solid var(--m-line); display: grid; grid-template-columns: repeat(3, 1fr); background: rgba(255,255,255,.96); box-shadow: 0 -5px 18px rgba(32, 62, 92, .07); }.mobile-bottom-nav--manager { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.mobile-bottom-nav button { position: relative; border: 0; display: grid; place-items: center; gap: 3px; color: var(--m-ink-3); background: transparent; font-size: 11px; }.mobile-bottom-nav button.active { color: var(--m-brand); font-weight: 600; }.mobile-bottom-nav .el-icon { font-size: 19px; }.mobile-bottom-nav b { position: absolute; top: 0; left: calc(50% + 4px); min-width: 16px; padding: 1px 4px; border-radius: 8px; color: #fff; background: #e55757; font-size: 10px; }
.mobile-sheet-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.mobile-sheet { width: 100%; max-height: min(82dvh, 680px); overflow: auto; border-radius: 18px 18px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: var(--m-surface); box-shadow: 0 -10px 30px rgba(15, 23, 42, .2); }.mobile-sheet-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.mobile-sheet-head h2 { margin: 0; color: var(--m-ink); font-size: 19px; }.mobile-sheet-head button { width: 32px; height: 32px; border: 0; border-radius: 8px; color: var(--m-ink-3); background: #f1f4f7; font-size: 22px; line-height: 1; }.mobile-decision-sheet p { margin: 0 0 14px; color: var(--m-ink-3); font-size: 13px; }.mobile-detail-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: var(--m-ink-2); font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.mobile-detail-grid { margin: 20px 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.mobile-detail-grid div { min-width: 0; }.mobile-detail-grid dt { margin-bottom: 4px; color: var(--m-ink-3); font-size: 11px; }.mobile-detail-grid dd { margin: 0; overflow-wrap: anywhere; color: var(--m-ink); font-size: 14px; }.mobile-detail-actions { display: grid; grid-template-columns: 1fr 1fr; gap: 9px; }.mobile-detail-actions button { min-height: 44px; border: 1px solid var(--m-brand); border-radius: 9px; color: var(--m-brand); background: var(--m-surface); }.mobile-detail-actions button:last-child { color: #fff; background: var(--m-brand); }.mobile-decision-sheet label { display: block; margin-bottom: 7px; color: var(--m-ink-2); font-size: 13px; }.mobile-decision-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid #cddbe7; border-radius: 9px; padding: 10px; color: var(--m-ink); font: inherit; line-height: 1.5; }.mobile-decision-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 9px; color: #fff; background: var(--m-brand); font-weight: 600; }.mobile-decision-submit:disabled, .mobile-sheet-head button:disabled { opacity: .6; }.mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: var(--m-ink-2); background: var(--m-surface); box-shadow: 0 5px 20px rgba(15, 23, 42, .14); font-size: 12px; }
@media (min-width: 761px) { .mobile-app { max-width: 520px; min-height: 100vh; margin: 0 auto; border-right: 1px solid var(--m-line); border-left: 1px solid var(--m-line); } }
body:has(.mobile-app) { overflow: auto; background: var(--m-bg); }
body:has(.mobile-app) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) { overflow: auto; background: var(--m-bg); }
body:has(.mobile-auth-gate) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) .mobile-auth-gate { min-height: 100dvh; }
body:has(.mobile-app) .asset-request-dialog.el-dialog { width: min(96vw, 560px) !important; max-height: calc(100dvh - 20px); margin: 10px auto; border-radius: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__body { max-height: calc(100dvh - 150px); overflow: auto; padding: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__footer { padding: 10px 14px; }

/* Employee mobile workspace visual system. */
.mobile-app { box-sizing: border-box; max-width: 560px; padding: 0 16px calc(82px + env(safe-area-inset-bottom)); overflow-x: hidden; color: var(--m-ink); background: var(--m-bg); }
.mobile-header { min-height: 64px; margin: 0 -16px; padding: 14px 16px 10px; box-sizing: border-box; background: var(--m-surface); border-bottom: 1px solid var(--m-line-soft); }
.mobile-app::before { content: ''; position: fixed; z-index: 40; top: 0; right: 0; left: 0; height: 3px; background: linear-gradient(90deg, var(--m-brand) 0 28%, var(--m-teal) 28% 50%, var(--m-violet) 50% 72%, var(--m-coral) 72% 100%); }
.mobile-app:has(.mobile-assets-page)::before { display: none; }
.mobile-eyebrow { color: var(--m-brand); font-weight: 600; font-size: 11px; letter-spacing: .02em; }
.mobile-header h1 { margin-top: 3px; color: var(--m-ink); font-size: 20px; }
.mobile-summary-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin: 12px 0 18px; }
.mobile-summary-grid button { --summary-accent: var(--m-brand); --summary-tint: var(--m-brand-tint); min-height: 88px; position: relative; overflow: hidden; border: 1px solid var(--m-line); border-radius: 9px; padding: 14px; display: grid; justify-items: center; align-content: center; gap: 8px; color: var(--m-ink-2); background: var(--m-surface); text-align: center; }
.mobile-summary-grid button::before { content: ''; position: absolute; top: 0; right: 0; left: 0; height: 3px; background: var(--summary-accent); }
.mobile-summary-grid button.mobile-summary--assets { --summary-accent: var(--m-brand); --summary-tint: var(--m-brand-tint); }
.mobile-summary-grid button.mobile-summary--approvals { --summary-accent: var(--m-amber); --summary-tint: var(--m-amber-tint); }
.mobile-summary-grid span { font-size: 13px; }
.mobile-summary-grid strong { color: var(--summary-accent); font-size: 27px; font-weight: 500; line-height: 1; }
.mobile-summary-grid .el-icon { width: 34px; height: 34px; order: -1; border-radius: 50%; display: grid; place-items: center; color: var(--summary-accent); background: var(--summary-tint); font-size: 20px; }
.mobile-data-section { margin: 0 -16px; padding: 18px 16px 22px; border-top: 8px solid var(--m-bg); background: var(--m-surface); }
.mobile-data-section h2 { margin: 0 0 13px; color: var(--m-ink); font-size: 18px; }
.mobile-data-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.mobile-data-grid button { --data-accent: var(--m-brand); --data-tint: var(--m-brand-tint); min-height: 82px; border: 1px solid var(--m-line-soft); border-radius: 8px; padding: 10px 6px; display: grid; align-content: center; gap: 8px; color: var(--m-ink-3); background: #fbfcfe; text-align: center; }
.mobile-data-grid button.active { border-color: var(--data-accent); color: var(--data-accent); background: var(--data-tint); }
.mobile-data-grid span { font-size: 12px; white-space: nowrap; }
.mobile-data-grid strong { color: var(--data-accent); font-size: 22px; font-weight: 500; line-height: 1; }
.mobile-data-grid button.active strong { color: var(--data-accent); }
.mobile-data-grid button.mobile-data--all { --data-accent: var(--m-brand); --data-tint: var(--m-brand-tint); }
.mobile-data-grid button.mobile-data--repairing { --data-accent: var(--m-amber); --data-tint: var(--m-amber-tint); }
.mobile-data-grid button.mobile-data--returning { --data-accent: var(--m-coral); --data-tint: var(--m-coral-tint); }
.mobile-data-grid button.mobile-data--handover { --data-accent: var(--m-violet); --data-tint: var(--m-violet-tint); }
.mobile-data-grid button.mobile-data--borrow-returning { --data-accent: var(--m-teal); --data-tint: var(--m-teal-tint); }
.mobile-workspace-page { margin: 0 -16px; display: grid; gap: 8px; padding-top: 8px; background: var(--m-bg); }
.mobile-tab-content { display: grid; gap: 14px; padding-top: 14px; }
.mobile-workspace-section { padding: 15px 16px 17px; background: var(--m-surface); }
.mobile-workspace-section h2 { margin: 0 0 14px; color: var(--m-ink); font-size: 18px; line-height: 1.2; }
.mobile-workspace-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 15px 6px; }
.mobile-workspace-action { --action-accent: var(--m-brand); min-height: 76px; border: 0; padding: 0 2px; display: grid; grid-template-rows: 46px minmax(24px, auto); justify-items: center; align-content: start; gap: 6px; color: var(--m-ink); background: transparent; text-align: center; }
.mobile-workspace-action > span { width: 46px; height: 46px; border-radius: 8px; display: grid; place-items: center; color: #fff; font-size: 24px; }
.mobile-workspace-action > span { background: var(--action-accent); box-shadow: 0 3px 8px rgba(15, 23, 42, .14); }
.mobile-workspace-action strong { width: 100%; overflow-wrap: anywhere; font-size: 12px; font-weight: 500; line-height: 1.3; }
.mobile-workspace-action:disabled { opacity: .55; }
.mobile-workspace-action--blue { --action-accent: var(--m-brand); }
.mobile-workspace-action--cyan { --action-accent: var(--m-teal); }
.mobile-workspace-action--amber { --action-accent: var(--m-amber); }
.mobile-workspace-action--violet { --action-accent: var(--m-violet); }
.mobile-workspace-action--teal { --action-accent: var(--m-teal); }
.mobile-workspace-action--sky { --action-accent: var(--m-brand-strong); }
.mobile-workspace-action--coral { --action-accent: var(--m-coral); }
.mobile-message-page { margin: 0 -16px; padding: 12px 16px calc(18px + env(safe-area-inset-bottom)); display: grid; gap: 12px; align-content: start; background: var(--m-surface); }
.mobile-message-section-head { padding-top: 14px; border-top: 1px solid var(--m-line-soft); display: flex; align-items: center; justify-content: space-between; gap: 10px; }.mobile-message-section-head strong { color: var(--m-ink); font-size: 15px; }.mobile-message-section-head span { color: var(--m-ink-3); font-size: 12px; }
.mobile-request-list { display: grid; gap: 9px; }.mobile-request-item { width: 100%; border: 1px solid var(--m-line); border-radius: 10px; padding: 12px; display: grid; gap: 7px; color: var(--m-ink); background: #fff; text-align: left; }.mobile-request-item__head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }.mobile-request-item__head strong { min-width: 0; overflow-wrap: anywhere; font-size: 14px; }.mobile-request-item__head em { font-style: normal; }.mobile-request-item__no { color: var(--m-ink-3); font: 11px ui-monospace, SFMono-Regular, Menlo, monospace; overflow-wrap: anywhere; }.mobile-request-item__meta { display: flex; flex-wrap: wrap; gap: 4px 10px; color: var(--m-ink-3); font-size: 12px; line-height: 1.45; }
.mobile-request-assets { margin-top: 4px; padding-top: 14px; border-top: 1px solid var(--m-line-soft); }.mobile-request-assets h3 { margin: 0 0 10px; display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--m-ink); font-size: 14px; }.mobile-request-assets h3 span { color: var(--m-ink-3); font-size: 12px; font-weight: 400; }.mobile-request-assets ul { margin: 0; padding: 0; display: grid; gap: 8px; list-style: none; }.mobile-request-assets li { padding: 10px; border: 1px solid var(--m-line-soft); border-radius: 9px; display: grid; gap: 4px; background: #f8fafc; }.mobile-request-assets li strong { color: var(--m-ink); font-size: 13px; }.mobile-request-assets li span { color: var(--m-ink-2); font: 12px ui-monospace, SFMono-Regular, Menlo, monospace; overflow-wrap: anywhere; }.mobile-request-assets li small { color: var(--m-ink-3); font-size: 11px; line-height: 1.45; }.mobile-request-assets__empty { margin: 0; color: var(--m-ink-3); font-size: 12px; line-height: 1.5; }
.mobile-request-warning { margin-top: 14px; padding: 11px; border: 1px solid #f0d5cf; border-radius: 9px; color: var(--m-coral); background: var(--m-coral-tint); }.mobile-request-warning strong { font-size: 12px; }.mobile-request-warning p { margin: 4px 0 0; overflow-wrap: anywhere; font-size: 12px; line-height: 1.5; }
.mobile-system-message { min-height: 58px; padding: 4px 0; display: flex; align-items: center; gap: 12px; color: var(--m-ink); }
.mobile-system-message__icon { width: 38px; height: 38px; flex: 0 0 auto; border-radius: 10px; display: grid; place-items: center; color: var(--m-amber); background: var(--m-amber-tint); font-size: 21px; }
.mobile-system-message div { min-width: 0; display: grid; gap: 4px; }.mobile-system-message strong { font-size: 14px; }.mobile-system-message p { margin: 0; color: var(--m-ink-3); font-size: 12px; line-height: 1.45; }
.mobile-assets-page { min-height: 100dvh; margin: 0 -16px; padding-bottom: 18px; background: var(--m-bg); }
.mobile-assets-toolbar { padding: 12px 16px; display: flex; gap: 8px; background: linear-gradient(135deg, var(--m-brand-strong), var(--m-brand)); }
.mobile-assets-search { height: 44px; min-width: 0; flex: 1; box-sizing: border-box; border-radius: 7px; padding: 0 12px; display: flex; align-items: center; gap: 8px; color: var(--m-ink-3); background: #fff; }
.mobile-assets-search input { min-width: 0; flex: 1; border: 0; outline: 0; appearance: none; -webkit-appearance: none; color: var(--m-ink); background: transparent; font-size: 14px; }
.mobile-assets-scan { width: 44px; height: 44px; flex: 0 0 44px; border: 1px solid rgba(255,255,255,.65); border-radius: 7px; padding: 0; display: grid; place-items: center; color: #fff; background: transparent; font-size: 22px; }
.mobile-status-tabs { display: flex; gap: 0; overflow-x: auto; padding: 0 16px; background: var(--m-surface); border-bottom: 1px solid var(--m-line); scrollbar-width: none; }
.mobile-status-tabs::-webkit-scrollbar { display: none; }
.mobile-status-tabs button { --tab-accent: var(--m-brand); min-width: 68px; height: 48px; position: relative; border: 0; padding: 0 8px; color: var(--m-ink-3); background: transparent; font-size: 13px; white-space: nowrap; }
.mobile-status-tabs button.active { color: var(--tab-accent); font-weight: 600; }
.mobile-status-tabs button.active::after { content: ''; position: absolute; right: 8px; bottom: 0; left: 8px; height: 3px; border-radius: 3px 3px 0 0; background: var(--tab-accent); }
.mobile-status-tabs button.mobile-status-tab--all { --tab-accent: var(--m-brand); }
.mobile-status-tabs button.mobile-status-tab--repairing { --tab-accent: var(--m-amber); }
.mobile-status-tabs button.mobile-status-tab--returning { --tab-accent: var(--m-coral); }
.mobile-status-tabs button.mobile-status-tab--handover { --tab-accent: var(--m-violet); }
.mobile-status-tabs button.mobile-status-tab--borrowReturning { --tab-accent: var(--m-teal); }
.mobile-assets-count { padding: 12px 16px 7px; color: var(--m-ink-3); font-size: 11px; }
.mobile-asset-list-wide { padding: 0 16px; }
.mobile-asset-card-detail { min-height: 0; box-sizing: border-box; display: block; padding: 14px 12px 13px; border-color: var(--m-line); border-left-color: var(--card-accent, var(--m-line)); border-radius: 10px; box-shadow: 0 2px 8px rgba(15, 23, 42, .05); }
.mobile-asset-code-row { padding-bottom: 11px; border-bottom: 1px solid var(--m-line-soft); display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--m-ink-2); font-size: 12px; }
.mobile-asset-code-row > span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mobile-asset-code-row .mobile-status { margin-left: auto; }
.mobile-asset-detail-body { display: flex; align-items: center; gap: 12px; padding-top: 13px; }
.mobile-asset-image { width: 104px; height: 104px; flex: 0 0 auto; border-radius: 5px; display: grid; place-items: center; overflow: hidden; color: var(--m-brand); background: var(--m-brand-tint); font-size: 38px; }
.mobile-asset-image img { width: 100%; height: 100%; object-fit: cover; }
.mobile-asset-detail-body .mobile-asset-copy { gap: 7px; }
.mobile-asset-detail-body .mobile-asset-copy strong { color: var(--m-ink); font-size: 17px; }
.mobile-asset-detail-body .mobile-asset-copy small { color: var(--m-ink-3); font-size: 12px; }
.mobile-bottom-nav { grid-template-columns: repeat(4, minmax(0, 1fr)); min-height: 60px; padding-top: 6px; border-top-color: var(--m-line); box-shadow: 0 -3px 12px rgba(15, 23, 42, .07); }
.mobile-bottom-nav button { font-size: 11px; }
.mobile-bottom-nav button .el-icon { transition: background-color .2s ease, color .2s ease; border-radius: 10px; width: 32px; height: 26px; }
.mobile-bottom-nav button.active { color: var(--m-brand); }
.mobile-bottom-nav button.active .el-icon { background: var(--m-brand-tint); }
.mobile-bottom-nav .el-icon { font-size: 21px; }
.mobile-sheet-backdrop { z-index: 100; }
.mobile-app:has(.mobile-assets-page) { padding-bottom: 0; }
.mobile-profile-page { display: grid; gap: 12px; padding-top: 14px; }
.mobile-profile-card, .mobile-profile-link { border: 1px solid var(--m-line); border-radius: 9px; padding: 14px; display: flex; align-items: center; gap: 11px; color: var(--m-ink); background: var(--m-surface); text-align: left; }
.mobile-profile-avatar { width: 42px; height: 42px; flex: 0 0 auto; border-radius: 50%; display: grid; place-items: center; color: #fff; background: linear-gradient(135deg, var(--m-brand-strong) 0%, var(--m-brand) 48%, var(--m-teal) 100%); box-shadow: 0 3px 10px rgba(29, 111, 184, .28); font-size: 21px; }
.mobile-profile-card div { min-width: 0; display: grid; gap: 4px; }.mobile-profile-card strong { font-size: 15px; }.mobile-profile-card small { overflow: hidden; color: var(--m-ink-3); text-overflow: ellipsis; white-space: nowrap; font-size: 12px; }
.mobile-profile-link { justify-content: space-between; }.mobile-profile-link span { display: inline-flex; align-items: center; gap: 8px; }.mobile-profile-link .el-icon { color: var(--m-brand); font-size: 19px; }.mobile-profile-link strong { color: var(--m-brand); font-size: 18px; }
.mobile-profile-switch { justify-content: flex-start; }
@media (max-width: 360px) { .mobile-asset-image { width: 86px; height: 86px; } .mobile-app .mobile-data-grid span { font-size: 10px; } .mobile-app .mobile-data-grid strong { font-size: 19px; } .mobile-app .mobile-workspace-section:first-child .mobile-workspace-grid { gap: 14px 2px; } .mobile-app .mobile-workspace-section:first-child .mobile-workspace-action { grid-template-rows: 44px minmax(24px, auto); } .mobile-app .mobile-workspace-section:first-child .mobile-workspace-action > span { width: 44px; height: 44px; } .mobile-app .mobile-workspace-section:first-child .mobile-workspace-action strong { font-size: 11px; } }

/* Employee mobile minimal refresh: one brand colour, neutral surfaces, semantic dots only. */
.mobile-app {
  --m-brand: #2f86cf;
  --m-brand-ink: #1e70b0;
  --m-brand-strong: #2a7dbe;
  --m-brand-tint: #edf4fc;
  --m-teal: #1d6fb8;
  --m-teal-tint: #edf4fc;
  --m-violet: #1d6fb8;
  --m-violet-tint: #edf4fc;
  --m-amber: #9a5b00;
  --m-amber-tint: #fdf4e6;
  --m-coral: #b23a2a;
  --m-coral-tint: #fbeeeb;
  --m-green: #1a7a5a;
  --m-green-tint: #ecf7f1;
  --m-ink: #17212e;
  --m-ink-2: #435466;
  --m-ink-3: #5f7083;
  --m-bg: #f4f6f9;
  --m-surface: #ffffff;
  --m-line: #e1e8f0;
  --m-line-soft: #edf2f7;
  --m-shadow: 0 1px 2px rgba(23, 33, 46, .04), 0 6px 18px rgba(23, 33, 46, .05);
}
body:has(.mobile-app) { background: #f4f6f9; }
.mobile-app { -webkit-font-smoothing: antialiased; }
.mobile-app::before { height: 2px; background: var(--m-brand); }
.mobile-app .mobile-header { padding-bottom: 12px; }
.mobile-app .mobile-header h1 { font-weight: 600; letter-spacing: -.01em; }

.mobile-app .mobile-summary-grid { gap: 10px; margin: 16px 0 18px; }
.mobile-app .mobile-summary-grid button { min-height: 96px; border-radius: 13px; padding: 16px; display: grid; justify-items: start; align-content: center; gap: 7px; text-align: left; }
.mobile-app .mobile-summary-grid button::before { display: none; }
.mobile-app .mobile-summary-grid span { font-size: 12px; }
.mobile-app .mobile-summary-grid strong { font-size: 30px; font-weight: 600; letter-spacing: -.02em; }
.mobile-app .mobile-summary-grid .el-icon { position: absolute; top: 14px; right: 14px; width: 34px; height: 34px; border-radius: 10px; font-size: 18px; }
.mobile-app .mobile-summary-grid button.mobile-summary--assets { border-color: transparent; color: #fff; background: linear-gradient(145deg, #2674b0 0%, #2f86cf 100%); box-shadow: 0 10px 24px rgba(47, 134, 207, .16); }
.mobile-app .mobile-summary-grid button.mobile-summary--assets strong { color: #fff; }
.mobile-app .mobile-summary-grid button.mobile-summary--assets .el-icon { color: #fff; background: rgba(255,255,255,.16); }
.mobile-app .mobile-summary-grid button.mobile-summary--approvals strong { color: var(--m-brand); }
.mobile-app .mobile-summary-grid button.mobile-summary--approvals .el-icon { color: var(--m-brand); background: var(--m-brand-tint); }

.mobile-app .mobile-data-section { padding: 19px 16px 21px; }
.mobile-app .mobile-data-section h2 { margin-bottom: 14px; font-size: 17px; font-weight: 600; }
.mobile-app .mobile-data-grid { grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 8px; }
.mobile-app .mobile-data-grid button { min-height: 80px; border: 1px solid var(--m-line); border-radius: 10px; padding: 11px 4px; gap: 7px; color: var(--m-ink-3); background: var(--m-surface); box-shadow: none; }
.mobile-app .mobile-data-grid span { font-size: 11px; }
.mobile-app .mobile-data-grid strong { color: var(--m-ink); font-size: 22px; font-weight: 600; }
.mobile-app .mobile-data-grid button.active { border-color: var(--m-brand); color: var(--m-brand-ink); background: var(--m-brand-tint); box-shadow: none; }
.mobile-app .mobile-data-grid button.active strong { color: var(--m-brand-ink); }

.mobile-app .mobile-workspace-section { padding: 17px 16px 19px; }
.mobile-app .mobile-workspace-section h2 { margin-bottom: 15px; font-size: 17px; font-weight: 600; }
.mobile-app .mobile-workspace-grid { gap: 16px 6px; }
.mobile-app .mobile-workspace-section:first-child .mobile-workspace-grid { grid-template-columns: repeat(5, minmax(0, 1fr)); }
.mobile-app .mobile-workspace-grid--tasks { grid-template-columns: repeat(5, minmax(0, 1fr)); }
.mobile-app .mobile-workspace-grid--tasks .mobile-workspace-action strong { white-space: nowrap; }
.mobile-app .mobile-workspace-action { min-height: 78px; grid-template-rows: 48px minmax(24px, auto); gap: 7px; }
.mobile-app .mobile-workspace-action > span { width: 48px; height: 48px; border-radius: 12px; color: var(--m-brand); background: var(--m-brand-tint); box-shadow: none; }
.mobile-app .mobile-workspace-action strong { color: var(--m-ink-2); font-size: 12px; }
.mobile-app .mobile-workspace-action--blue > span { color: var(--m-brand); background: var(--m-brand-tint); }
.mobile-app .mobile-workspace-section:first-child .mobile-workspace-action--blue > span { color: #fff; background: var(--m-brand); box-shadow: 0 6px 14px rgba(47, 134, 207, .2); }
.mobile-app .mobile-workspace-section:first-child .mobile-workspace-action--blue strong { color: var(--m-ink); font-weight: 600; }
.mobile-app .mobile-workspace-action--amber > span { color: var(--m-amber); background: var(--m-amber-tint); }
.mobile-app .mobile-workspace-action--cyan > span,
.mobile-app .mobile-workspace-action--violet > span,
.mobile-app .mobile-workspace-action--teal > span,
.mobile-app .mobile-workspace-action--sky > span,
.mobile-app .mobile-workspace-action--coral > span { color: var(--m-brand); background: var(--m-brand-tint); }

.mobile-app .mobile-workspace-action { position: relative; }
.mobile-workspace-badge { position: absolute; top: -4px; right: calc(50% - 31px); min-width: 16px; height: 16px; border: 2px solid var(--m-surface); border-radius: 999px; padding: 0 3px; display: grid; place-items: center; color: #ffffff; background: var(--m-coral); font-size: 9px; font-style: normal; line-height: 1; }

.mobile-app .mobile-signature-page { min-height: calc(100dvh - 60px); margin: 0 -16px; padding: 12px 16px 22px; background: var(--m-surface); }

@media (max-width: 360px) {
  .mobile-app .mobile-workspace-grid--tasks { gap: 14px 2px; }
  .mobile-app .mobile-workspace-grid--tasks .mobile-workspace-action { grid-template-rows: 44px minmax(24px, auto); }
  .mobile-app .mobile-workspace-grid--tasks .mobile-workspace-action > span { width: 44px; height: 44px; }
  .mobile-app .mobile-workspace-grid--tasks .mobile-workspace-action strong { font-size: 11px; }
  .employee-signature-page--mobile .employee-signature-tabs button { padding-inline: 1px; font-size: 12px; }
}

.mobile-app .mobile-status { display: inline-flex; align-items: center; gap: 5px; padding: 3px 8px; border: 1px solid var(--m-line); border-radius: 999px; color: var(--m-ink-2); background: #f7f9fb; font-size: 11px; line-height: 1.4; }
.mobile-app .mobile-status::before { content: ''; width: 5px; height: 5px; flex: 0 0 auto; border-radius: 50%; background: var(--m-ink-3); }
.mobile-app .mobile-status.is-idle::before { background: var(--m-green); }
.mobile-app .mobile-status.is-used::before { background: var(--m-brand); }
.mobile-app .mobile-status.is-pending::before,
.mobile-app .mobile-status.is-repairing::before { background: var(--m-amber); }
.mobile-app .mobile-status.is-returning::before { background: var(--m-coral); }
.mobile-app .mobile-status.is-borrow-returning::before { background: var(--m-teal); }
.mobile-app .mobile-status.is-handover::before { background: var(--m-brand); }
.mobile-app .mobile-status.is-idle,
.mobile-app .mobile-status.is-used,
.mobile-app .mobile-status.is-pending,
.mobile-app .mobile-status.is-repairing,
.mobile-app .mobile-status.is-returning,
.mobile-app .mobile-status.is-borrow-returning,
.mobile-app .mobile-status.is-handover,
.mobile-app .mobile-status.is-other { color: var(--m-ink-2); background: #f7f9fb; border-color: var(--m-line); }

.mobile-app .mobile-asset-card,
.mobile-app .mobile-request-card { border: 1px solid var(--m-line); border-radius: 12px; box-shadow: var(--m-shadow); }
.mobile-app .mobile-asset-card-detail { border: 1px solid var(--m-line); border-radius: 12px; box-shadow: var(--m-shadow); }
.mobile-app .mobile-asset-image { border-radius: 10px; }
.mobile-app .mobile-empty { border-color: var(--m-line); background: var(--m-surface); }
.mobile-app .mobile-assets-toolbar { background: linear-gradient(135deg, #2a7dbe 0%, #2f86cf 100%); }
.mobile-app .mobile-assets-search { border-radius: 10px; box-shadow: 0 2px 8px rgba(15, 35, 55, .12); }
.mobile-app .mobile-assets-scan { border-color: rgba(255,255,255,.3); border-radius: 10px; background: rgba(255,255,255,.12); }
.mobile-app .mobile-status-tabs button { min-width: 64px; height: 46px; color: var(--m-ink-3); }
.mobile-app .mobile-status-tabs button.active { color: var(--m-brand-ink); }
.mobile-app .mobile-status-tabs button.active::after { right: 12px; bottom: 0; left: 12px; height: 2px; background: var(--m-brand); }
.mobile-app .mobile-assets-count { font-size: 12px; }

.mobile-app .mobile-profile-avatar { background: linear-gradient(135deg, #2a7dbe 0%, #2f86cf 100%); box-shadow: 0 4px 12px rgba(47, 134, 207, .2); }
.mobile-app .mobile-system-message__icon { color: var(--m-brand); background: var(--m-brand-tint); }
.mobile-app .mobile-bottom-nav button.active { color: var(--m-brand-ink); }
.mobile-app .mobile-bottom-nav b { background: var(--m-coral); }
</style>
