<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Box, Check, Close, House, Search, Tickets, User } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import type { PortalUser } from '../core/auth/portal-context'
import { useAssets } from '../features/assets/composables/useAssets'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetRecord } from '../features/assets/types/assets'
import type { ApprovalDecision, ApprovalRecord } from '../features/approvals/types/approval'

type ManagerTab = 'home' | 'workspace' | 'messages' | 'profile'
type ManagerWorkspacePanel = 'menu' | 'assets' | 'approvals'
type ManagerUser = Omit<PortalUser, 'permissionCodes'> & { permissionCodes: readonly string[] }
type ManagerHistoryState = {
  mobileManagerPortal: true
  activeTab: ManagerTab
  workspacePanel: ManagerWorkspacePanel
  query: string
  detailId: string
  decisionItemId: string
  decision: ApprovalDecision
  decisionReason: string
}

const props = defineProps<{ user: ManagerUser }>()
const emit = defineEmits<{ switchToEmployee: [] }>()
const { state, assets, loadAssets } = useAssets()
const { rows: approvals, load: loadApprovals, decide } = useApprovals()
const activeTab = ref<ManagerTab>('home')
const workspacePanel = ref<ManagerWorkspacePanel>('menu')
const query = ref('')
const detail = ref<AssetRecord | null>(null)
const decisionItem = ref<ApprovalRecord | null>(null)
const decision = ref<ApprovalDecision>('approve')
const decisionReason = ref('')
const deciding = ref(false)
const historyReady = ref(false)
const restoringHistory = ref(false)

const pendingStatuses = new Set(['审批中', '待审批', '待执行'])
const canReview = computed(() => new Set(props.user.permissionCodes || []).has('asset:request:review'))
const normalizedQuery = computed(() => query.value.trim().toLowerCase())
const filteredAssets = computed(() => {
  const value = normalizedQuery.value
  if (!value) return assets.value
  return assets.value.filter((asset) => [
    asset.id, displayAssetCode(asset), asset.name, asset.brand, asset.model, asset.category,
    asset.location, displayAssetOwner(asset), asset.sn, asset.assetTag
  ].some((field) => String(field || '').toLowerCase().includes(value)))
})
const pendingApprovals = computed(() => approvals.value.filter((item) => pendingStatuses.has(String(item.status || ''))))
const dashboardStats = computed(() => {
  const countByStatus = (statuses: readonly string[]): number => assets.value.filter((asset) => statuses.includes(displayAssetStatus(asset).trim())).length
  return [
    { label: '全部资产', value: assets.value.length },
    { label: '已领用', value: countByStatus(['领用']) },
    { label: '空闲中', value: countByStatus(['空闲', '上架', '闲置']) },
    { label: '已借用', value: countByStatus(['借用', '借用中']) },
    { label: '调拨中', value: countByStatus(['调拨中', '调拨审批中']) },
    { label: '维修中', value: countByStatus(['报修中', '维修中', '维修']) },
    { label: '处置中', value: countByStatus(['处置中', '待处置']) },
    { label: '已处置', value: countByStatus(['已处置']) }
  ]
})
const managerHeader = computed(() => {
  if (activeTab.value === 'profile') return '我的'
  return workspacePanel.value === 'assets' ? '资产台账' : '审批中心'
})

const managerHistoryState = (): ManagerHistoryState => ({
  mobileManagerPortal: true,
  activeTab: activeTab.value,
  workspacePanel: workspacePanel.value,
  query: query.value,
  detailId: detail.value?.id || '',
  decisionItemId: decisionItem.value?.id || '',
  decision: decision.value,
  decisionReason: decisionReason.value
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
  detail.value = state.detailId ? assets.value.find((asset) => asset.id === state.detailId) || null : null
  decisionItem.value = state.decisionItemId ? approvals.value.find((item) => item.id === state.decisionItemId) || null : null
  decision.value = state.decision
  decisionReason.value = state.decisionReason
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
  closeDecision()
}

const loadManagerData = async (): Promise<void> => {
  await Promise.all([loadAssets(true), loadApprovals()])
}
const openManagerTab = (tab: ManagerTab): void => {
  if (activeTab.value === tab && (tab !== 'workspace' || workspacePanel.value === 'menu')) return
  navigateManager(() => {
    activeTab.value = tab
    if (tab === 'workspace') workspacePanel.value = 'menu'
  })
}
const openWorkspacePanel = (panel: Exclude<ManagerWorkspacePanel, 'menu'>): void => {
  navigateManager(() => {
    activeTab.value = 'workspace'
    workspacePanel.value = panel
  })
}
const openDetail = (asset: AssetRecord): void => {
  navigateManager(() => { detail.value = asset })
}
const statusClass = (status: string): string => {
  if (['空闲', '上架', '闲置'].includes(status)) return 'is-idle'
  if (['领用', '借用', '借用中'].includes(status)) return 'is-used'
  if (pendingStatuses.has(status)) return 'is-pending'
  return 'is-other'
}
const openDecision = (item: ApprovalRecord, nextDecision: ApprovalDecision): void => {
  if (!canReview.value) return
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
  if (!decisionItem.value || !canReview.value || deciding.value) return
  deciding.value = true
  try {
    await decide(decisionItem.value.id, decision.value, decisionReason.value.trim(), props.user.name || '')
    decisionItem.value = null
    decisionReason.value = ''
    await loadAssets(true)
    ElMessage.success('审批已处理')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '审批处理失败')
  } finally {
    deciding.value = false
  }
}

watch(() => props.user.account, () => { void loadManagerData() }, { immediate: true })
watch([activeTab, workspacePanel, query, detail, decisionItem, decision, decisionReason], () => {
  if (!restoringHistory.value) replaceManagerHistory()
})
onMounted(() => {
  if (typeof window === 'undefined') return
  historyReady.value = true
  replaceManagerHistory()
  window.addEventListener('popstate', handleManagerPopState)
})
onBeforeUnmount(() => {
  if (typeof window !== 'undefined') window.removeEventListener('popstate', handleManagerPopState)
})
</script>

<template>
  <main class="manager-mobile-app">
    <header v-if="activeTab === 'profile' || (activeTab === 'workspace' && workspacePanel !== 'menu')" class="manager-mobile-header">
      <h1>{{ managerHeader }}</h1>
    </header>

    <section v-if="activeTab === 'home'" class="manager-mobile-home">
      <h2>我的数据</h2>
      <div class="manager-mobile-data-grid">
        <article v-for="item in dashboardStats" :key="item.label" class="manager-mobile-data-card"><span>{{ item.label }}</span><strong>{{ item.value }}</strong></article>
      </div>
    </section>

    <section v-else-if="activeTab === 'workspace'" class="manager-mobile-workspace">
      <section v-if="workspacePanel === 'menu'" class="manager-mobile-workspace-section" aria-labelledby="manager-workspace-functions"><h2 id="manager-workspace-functions">管理功能</h2><div class="manager-mobile-workspace-grid"><button type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--blue" @click="openWorkspacePanel('assets')"><span><el-icon><Box /></el-icon></span><strong>资产台账</strong></button><button type="button" class="manager-mobile-workspace-action manager-mobile-workspace-action--amber" @click="openWorkspacePanel('approvals')"><span><el-icon><Tickets /></el-icon></span><strong>审批处理</strong><b v-if="pendingApprovals.length">{{ pendingApprovals.length > 9 ? '9+' : pendingApprovals.length }}</b></button></div></section>
      <section v-else-if="workspacePanel === 'assets'" class="manager-mobile-content">
        <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="query" type="search" inputmode="search" autocomplete="off" placeholder="资产编码、名称、使用人或位置"></label>
        <p class="manager-mobile-count">共 {{ filteredAssets.length }} 项资产</p>
        <div v-if="filteredAssets.length" class="manager-mobile-asset-list"><button v-for="asset in filteredAssets" :key="asset.id" type="button" @click="openDetail(asset)"><span><el-icon><Box /></el-icon></span><div><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small><small>使用人：{{ displayAssetOwner(asset) || '未分配' }}</small></div><em :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></button></div>
        <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>未找到匹配资产</span></div>
      </section>
      <section v-else class="manager-mobile-content">
        <p v-if="!canReview" class="manager-mobile-notice">当前 ECP 账号没有审批权限，仅可查看当前范围内的申请。</p>
        <div v-if="pendingApprovals.length" class="manager-mobile-approval-list"><article v-for="item in pendingApprovals" :key="item.id"><div class="manager-mobile-approval-main"><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.date || '-' }}</small><small>{{ item.id }} · {{ item.asset || '未关联资产' }}</small></div><span class="manager-mobile-status is-pending">{{ item.status || '待审批' }}</span><div v-if="canReview" class="mobile-approval-actions"><button type="button" class="mobile-approval-actions__reject" @click="openDecision(item, 'reject')"><el-icon><Close /></el-icon>驳回</button><button type="button" class="mobile-approval-actions__approve" @click="openDecision(item, 'approve')"><el-icon><Check /></el-icon>同意</button></div></article></div>
        <div v-else class="manager-mobile-empty"><el-icon><Tickets /></el-icon><span>暂无待审批申请</span></div>
      </section>
    </section>

    <section v-else-if="activeTab === 'messages'" class="manager-mobile-message-page"><article class="manager-mobile-system-message"><span><el-icon><Tickets /></el-icon></span><div><strong>系统信息</strong><p>资产台账和审批处理可在工作台使用。</p></div></article></section>

    <section v-else class="manager-mobile-profile-page"><section class="manager-mobile-profile-card"><span><el-icon><User /></el-icon></span><div><strong>{{ user.name || '管理员' }}</strong><small>{{ user.managerRoleName || user.department || user.company || 'ECP 统一账号' }}</small></div></section><button type="button" class="manager-mobile-profile-switch" @click="emit('switchToEmployee')"><el-icon><User /></el-icon>切换至员工端</button></section>

    <nav class="manager-mobile-nav" aria-label="管理端导航"><button type="button" :class="{ active: activeTab === 'home' }" @click="openManagerTab('home')"><el-icon><House /></el-icon><span>首页</span></button><button type="button" :class="{ active: activeTab === 'workspace' }" @click="openManagerTab('workspace')"><el-icon><Box /></el-icon><span>工作台</span></button><button type="button" :class="{ active: activeTab === 'messages' }" @click="openManagerTab('messages')"><el-icon><Tickets /></el-icon><span>消息</span></button><button type="button" :class="{ active: activeTab === 'profile' }" @click="openManagerTab('profile')"><el-icon><User /></el-icon><span>我的</span></button></nav>

    <div v-if="detail" class="manager-mobile-backdrop" @click.self="closeCurrentLayer"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><header><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="closeCurrentLayer">×</button></header><div class="manager-mobile-code">{{ displayAssetCode(detail) }}<span :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div></dl></section></div>
    <div v-if="decisionItem" class="manager-mobile-backdrop" @click.self="closeCurrentLayer"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="处理审批"><header><h2>{{ decision === 'approve' ? '同意申请' : '驳回申请' }}</h2><button type="button" aria-label="关闭" :disabled="deciding" @click="closeCurrentLayer">×</button></header><p>{{ decisionItem.type || '资产申请' }} · {{ decisionItem.applicant || '未填写申请人' }}</p><label for="mobile-decision-reason">处理意见（可选）</label><textarea id="mobile-decision-reason" v-model="decisionReason" rows="3" maxlength="200" placeholder="填写审批意见"></textarea><button class="manager-mobile-submit" type="button" :disabled="deciding" @click="submitDecision">{{ deciding ? '正在提交' : decision === 'approve' ? '确认同意' : '确认驳回' }}</button></section></div>
    <div v-if="state.loading" class="manager-mobile-loading" aria-live="polite">正在加载</div>
  </main>
</template>

<style>
.manager-mobile-app { min-height: 100dvh; padding: 18px 16px calc(82px + env(safe-area-inset-bottom)); color: #172033; background: #f4f7fb; overflow: auto; }.manager-mobile-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 18px; }.manager-mobile-header span { color: #668199; font-size: 12px; }.manager-mobile-header h1 { margin: 5px 0 0; color: #182941; font-size: 24px; line-height: 1.2; letter-spacing: 0; }.manager-mobile-header-actions { display: flex; gap: 7px; }.manager-mobile-header-actions > button { height: 40px; border: 1px solid #d7e2ed; border-radius: 8px; display: flex; align-items: center; justify-content: center; gap: 4px; color: #0b638d; background: #fff; font-size: 13px; }.manager-mobile-header-actions > button:last-child { width: 40px; font-size: 18px; }.manager-mobile-switch { padding: 0 9px; }.manager-mobile-intro { display: flex; align-items: baseline; gap: 9px; margin: 0 2px 12px; }.manager-mobile-intro strong { color: #243d5b; font-size: 15px; }.manager-mobile-intro span { color: #7a8b9c; font-size: 12px; }.manager-mobile-stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }.manager-mobile-stats > * { min-height: 82px; border: 1px solid #dce6ef; border-radius: 8px; padding: 12px; display: grid; align-content: center; gap: 5px; color: #38536e; background: #fff; text-align: left; }.manager-mobile-stats button { cursor: pointer; }.manager-mobile-stats strong { color: #126a91; font-size: 24px; line-height: 1; }.manager-mobile-stats span { font-size: 12px; }.manager-mobile-section { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 26px 0 10px; }.manager-mobile-section-spaced { margin-top: 28px; }.manager-mobile-section h2 { margin: 0; color: #233750; font-size: 17px; }.manager-mobile-section p { margin: 4px 0 0; color: #8292a5; font-size: 12px; }.manager-mobile-section button { border: 0; padding: 8px 0; color: #0d719d; background: transparent; font-size: 13px; }.manager-mobile-approval-preview, .manager-mobile-asset-preview, .manager-mobile-asset-list, .manager-mobile-approval-list { display: grid; gap: 8px; }.manager-mobile-approval-preview article, .manager-mobile-asset-preview article, .manager-mobile-asset-list button, .manager-mobile-approval-list article { width: 100%; box-sizing: border-box; border: 1px solid #dce6ef; border-radius: 8px; padding: 11px 12px; display: grid; color: #263b54; background: #fff; text-align: left; }.manager-mobile-approval-preview article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-approval-preview div, .manager-mobile-approval-main { min-width: 0; display: grid; gap: 5px; }.manager-mobile-approval-preview small, .manager-mobile-approval-main small, .manager-mobile-asset-preview small, .manager-mobile-asset-list small { overflow: hidden; color: #8292a5; text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }.manager-mobile-approval-preview article > span, .manager-mobile-status { border-radius: 5px; padding: 4px 7px; color: #2265ae; background: #eaf3ff; font-size: 11px; white-space: nowrap; }.manager-mobile-asset-preview article, .manager-mobile-asset-list button { grid-template-columns: auto minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-asset-preview article > span, .manager-mobile-asset-list button > span { width: 35px; height: 35px; border-radius: 8px; display: grid; place-items: center; color: #0b6b95; background: #e8f4f8; }.manager-mobile-asset-preview div, .manager-mobile-asset-list button > div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-asset-preview strong, .manager-mobile-asset-list strong, .manager-mobile-approval-list strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }.manager-mobile-asset-preview em, .manager-mobile-asset-list em, .manager-mobile-code span { border-radius: 5px; padding: 4px 7px; font-style: normal; font-size: 11px; white-space: nowrap; }.is-idle { color: #16815c; background: #eaf8f2; }.is-used { color: #8b5c0b; background: #fff5df; }.is-pending { color: #2265ae; background: #eaf3ff; }.is-other { color: #64748b; background: #f0f2f5; }.manager-mobile-content { display: grid; gap: 10px; }.manager-mobile-search { height: 48px; border: 1px solid #cddce8; border-radius: 8px; padding: 0 12px; display: flex; align-items: center; gap: 8px; color: #6b849a; background: #fff; }.manager-mobile-search input { min-width: 0; flex: 1; border: 0; outline: 0; color: #24394f; font-size: 14px; }.manager-mobile-count { margin: 0 2px; color: #7f90a2; font-size: 12px; }.manager-mobile-empty { min-height: 130px; border: 1px dashed #c9d7e4; border-radius: 8px; display: grid; place-items: center; align-content: center; gap: 8px; color: #91a0b1; background: rgba(255, 255, 255, .55); font-size: 13px; }.manager-mobile-empty .el-icon { font-size: 26px; }.manager-mobile-notice { margin: 0; border-left: 3px solid #d49b24; padding: 9px 11px; color: #80621f; background: #fff7e5; font-size: 12px; line-height: 1.5; }.manager-mobile-approval-list article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: start; }.mobile-approval-actions { grid-column: 1 / -1; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 2px; }.mobile-approval-actions button { min-height: 38px; border-radius: 7px; display: flex; align-items: center; justify-content: center; gap: 4px; font-size: 13px; }.mobile-approval-actions__reject { border: 1px solid #e8b3b3; color: #bd4545; background: #fff; }.mobile-approval-actions__approve { border: 1px solid #0d719d; color: #fff; background: #0d719d; }.manager-mobile-nav { position: fixed; z-index: 20; right: 0; bottom: 0; left: 0; min-height: 66px; padding: 7px 8px calc(7px + env(safe-area-inset-bottom)); border-top: 1px solid #d9e4ed; display: grid; grid-template-columns: repeat(3, 1fr); background: rgba(255, 255, 255, .97); box-shadow: 0 -5px 18px rgba(32, 62, 92, .07); }.manager-mobile-nav button { position: relative; border: 0; display: grid; place-items: center; gap: 3px; color: #8a98a8; background: transparent; font-size: 11px; }.manager-mobile-nav button.active { color: #0d719d; font-weight: 600; }.manager-mobile-nav .el-icon { font-size: 19px; }.manager-mobile-nav b { position: absolute; top: 0; left: calc(50% + 4px); min-width: 16px; border-radius: 8px; padding: 1px 4px; color: #fff; background: #d95b55; font-size: 10px; }.manager-mobile-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.manager-mobile-sheet { width: 100%; max-height: min(80dvh, 650px); box-sizing: border-box; overflow: auto; border-radius: 14px 14px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: #fff; }.manager-mobile-sheet header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.manager-mobile-sheet h2 { margin: 0; font-size: 19px; }.manager-mobile-sheet header button { width: 32px; height: 32px; border: 0; border-radius: 7px; color: #6c7b8e; background: #f1f4f7; font-size: 22px; line-height: 1; }.manager-mobile-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: #54718d; font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.manager-mobile-sheet dl { margin: 20px 0 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.manager-mobile-sheet dl div { min-width: 0; }.manager-mobile-sheet dt { margin-bottom: 4px; color: #8997a7; font-size: 11px; }.manager-mobile-sheet dd { margin: 0; overflow-wrap: anywhere; color: #26384f; font-size: 14px; }.manager-mobile-sheet p { margin: 0 0 14px; color: #77899c; font-size: 13px; }.manager-mobile-sheet label { display: block; margin-bottom: 7px; color: #5b6d82; font-size: 13px; }.manager-mobile-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid #cddbe7; border-radius: 8px; padding: 10px; color: #24344d; font: inherit; line-height: 1.5; }.manager-mobile-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 8px; color: #fff; background: #0d719d; font-weight: 600; }.manager-mobile-submit:disabled, .manager-mobile-sheet header button:disabled { opacity: .6; }.manager-mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: #52708c; background: #fff; box-shadow: 0 5px 20px rgba(31, 60, 88, .12); font-size: 12px; }
@media (min-width: 761px) { .manager-mobile-app { max-width: 560px; min-height: 100vh; margin: 0 auto; border-right: 1px solid #e1e8ef; border-left: 1px solid #e1e8ef; } }
body:has(.manager-mobile-app) { overflow: auto; background: #f4f7fb; } body:has(.manager-mobile-app) #app { min-height: 100dvh; }

/* Compact manager home: status data remains immediately scannable on mobile. */
.manager-mobile-app { box-sizing: border-box; max-width: 560px; padding: 0 16px calc(82px + env(safe-area-inset-bottom)); overflow-x: hidden; background: #f5f7fa; }
.manager-mobile-header { min-height: 64px; margin: 0 -16px 14px; padding: 14px 16px 10px; box-sizing: border-box; display: flex; align-items: center; background: #fff; border-bottom: 1px solid #edf0f4; }
.manager-mobile-header h1 { margin: 0; color: #182b46; font-size: 20px; }
.manager-mobile-home { margin: 0 -16px; padding: 20px 16px 22px; background: #fff; }
.manager-mobile-home h2 { margin: 0 0 14px; color: #1b2b42; font-size: 18px; }
.manager-mobile-data-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.manager-mobile-data-card { min-height: 88px; border: 1px solid #edf1f5; border-radius: 8px; padding: 10px 5px; display: grid; align-content: center; justify-items: center; gap: 9px; color: #97a1ad; background: #f8fbfd; text-align: center; }
.manager-mobile-data-card span { font-size: 12px; white-space: nowrap; }.manager-mobile-data-card strong { color: #182033; font-size: 22px; font-weight: 500; line-height: 1; }
.manager-mobile-profile-page { display: grid; gap: 12px; padding-top: 14px; }.manager-mobile-profile-card, .manager-mobile-profile-switch { border: 1px solid #e3eaf2; border-radius: 9px; padding: 14px; display: flex; align-items: center; gap: 11px; color: #243b55; background: #fff; text-align: left; }.manager-mobile-profile-card > span { width: 40px; height: 40px; border-radius: 50%; display: grid; place-items: center; color: #257ec1; background: #eaf5ff; font-size: 21px; }.manager-mobile-profile-card div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-profile-card strong { font-size: 15px; }.manager-mobile-profile-card small { overflow: hidden; color: #8796a7; text-overflow: ellipsis; white-space: nowrap; font-size: 12px; }.manager-mobile-profile-switch { justify-content: flex-start; border: 0; width: 100%; font: inherit; }.manager-mobile-profile-switch .el-icon { color: #2584cf; font-size: 19px; }
.manager-mobile-nav { grid-template-columns: repeat(4, minmax(0, 1fr)); min-height: 60px; padding-top: 6px; border-top-color: #e7ebef; box-shadow: 0 -3px 12px rgba(35,63,92,.06); }.manager-mobile-nav button { font-size: 11px; }.manager-mobile-nav button.active { color: #2b8bd7; }.manager-mobile-nav .el-icon { font-size: 21px; }
.manager-mobile-workspace { margin: 0 -16px; padding-top: 8px; background: #f1f3f6; }.manager-mobile-workspace-section { padding: 15px 16px 18px; background: #fff; }.manager-mobile-workspace-section h2 { margin: 0 0 14px; color: #1b2b42; font-size: 18px; }.manager-mobile-workspace-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }.manager-mobile-workspace-action { min-height: 94px; position: relative; border: 1px solid #e8eef4; border-radius: 8px; padding: 12px; display: grid; grid-template-columns: auto minmax(0, 1fr); align-items: center; justify-items: start; gap: 10px; color: #1c304a; background: #fff; text-align: left; }.manager-mobile-workspace-action > span { width: 40px; height: 40px; border-radius: 8px; display: grid; place-items: center; color: #fff; font-size: 21px; }.manager-mobile-workspace-action strong { overflow-wrap: anywhere; font-size: 14px; font-weight: 500; }.manager-mobile-workspace-action b { position: absolute; top: 8px; right: 8px; min-width: 16px; border-radius: 8px; padding: 1px 4px; color: #fff; background: #e55757; font-size: 10px; text-align: center; }.manager-mobile-workspace-action--blue > span { background: #358ee6; }.manager-mobile-workspace-action--amber > span { background: #f3a933; }.manager-mobile-message-page { margin: 0 -16px; padding: 12px 16px; background: #fff; }.manager-mobile-system-message { min-height: 58px; padding: 4px 0; display: flex; align-items: center; gap: 12px; color: #243b55; }.manager-mobile-system-message > span { width: 38px; height: 38px; flex: 0 0 auto; border-radius: 8px; display: grid; place-items: center; color: #2584cf; background: #eaf5ff; font-size: 21px; }.manager-mobile-system-message div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-system-message strong { font-size: 14px; }.manager-mobile-system-message p { margin: 0; color: #8190a1; font-size: 12px; line-height: 1.45; }
</style>
