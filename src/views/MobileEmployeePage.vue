<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { Box, Camera, ChatLineRound, DocumentAdd, Files, House, Memo, Refresh, Search, Tickets, User, UserFilled } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { usePortalSession } from '../core/auth/portal-session'
import { useAssets } from '../features/assets/composables/useAssets'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import AssetRequestDialog from '../features/approvals/components/AssetRequestDialog.vue'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetRecord } from '../features/assets/types/assets'
import { extractScannedAssetCode } from '../features/assets/composables/assetScan'
import { FeishuScanUnavailableError, scanWithFeishu } from '../features/assets/composables/feishuScan'

type MobileTab = 'home' | 'workspace' | 'messages' | 'assets'
type AssetStatusFilter = 'all' | 'repairing' | 'returning' | 'handover' | 'borrowReturning'

const { ready, user, errorMessage } = usePortalSession()
const emit = defineEmits<{ switchToManager: [] }>()
const { state, assets, loadAssets } = useAssets()
const { rows: approvalRows, load: loadApprovals } = useApprovals()
const activeTab = ref<MobileTab>('home')
const query = ref('')
const assetQuery = ref('')
const assetStatusFilter = ref<AssetStatusFilter>('all')
const scanOpen = ref(false)
const scanInput = ref<HTMLInputElement>()
const scanBusy = ref(false)
const detail = ref<AssetRecord | null>(null)
const requestOpen = ref(false)
const requestType = ref('资产领用')
const requestAssetId = ref('')
const canSwitchToManager = computed(() => Boolean(user.value?.managerRoleCode))

const normalize = (value: unknown): string => String(value || '').trim().toLowerCase()
const matchesCurrentSubject = (value: unknown): boolean => {
  const subject = normalize(user.value?.externalSubject)
  const candidate = normalize(value)
  return Boolean(subject && candidate && [subject, subject.replace(/^ecp:/, '')].includes(candidate))
}
const matchesAsset = (asset: AssetRecord, value: string): boolean => {
  const exact = normalize(extractScannedAssetCode(value))
  if (!exact) return false
  return [asset.id, displayAssetCode(asset), asset.sn, asset.assetTag].some((item) => normalize(item) === exact)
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
const myRequests = computed(() => approvalRows.value.filter((item) => {
  const applicantSubject = normalize(item.applicantSubject)
  if (applicantSubject) return matchesCurrentSubject(applicantSubject)
  return !applicantSubject && normalize(item.applicant) === normalize(user.value?.name)
}))
const pendingStatuses = new Set(['审批中', '待审批', '待执行'])
const pendingRequests = computed(() => myRequests.value.filter((item) => pendingStatuses.has(String(item.status || ''))))
const searchableAssets = computed(() => myAssets.value.filter((asset) => matchesAsset(asset, query.value)))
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
const visibleAssets = computed(() => filteredAssets.value.filter((asset) => isMine(asset) && statusMatches(asset, assetStatusFilter.value)))
const assetStatusTabs: Array<{ key: AssetStatusFilter; label: string }> = [
  { key: 'all', label: '全部' },
  { key: 'repairing', label: '报修中' },
  { key: 'returning', label: '退还中' },
  { key: 'handover', label: '交接中' },
  { key: 'borrowReturning', label: '归还中' }
]

const loadMobileData = async (): Promise<void> => {
  await Promise.all([loadAssets(true), loadApprovals()])
}
const openScanner = async (): Promise<void> => {
  if (scanBusy.value) return
  scanBusy.value = true
  try {
    const value = await scanWithFeishu()
    if (value) {
      query.value = value
      lookup()
    } else {
      ElMessage.info('飞书没有返回扫码内容')
    }
  } catch (error) {
    if (error instanceof FeishuScanUnavailableError) {
      scanOpen.value = true
      await nextTick()
      scanInput.value?.focus()
    } else {
      ElMessage.info('扫码已取消')
    }
  } finally {
    scanBusy.value = false
  }
}
const closeScanner = (): void => { scanOpen.value = false; query.value = '' }
const lookup = (): void => {
  const value = extractScannedAssetCode(query.value)
  if (!value) return
  const exact = searchableAssets.value.find((asset) => matchesAsset(asset, value))
  if (exact) {
    detail.value = exact
    closeScanner()
    return
  }
  if (!searchableAssets.value.length) ElMessage.warning('未找到匹配的资产，请检查编码')
}
const showAssets = (filter: AssetStatusFilter = 'all'): void => {
  assetStatusFilter.value = filter
  activeTab.value = 'assets'
}
const openRequest = (type: string, asset?: AssetRecord): void => {
  requestType.value = type
  requestAssetId.value = asset?.id || ''
  requestOpen.value = true
}
const statusClass = (status: string): string => {
  if (['空闲', '上架'].includes(status)) return 'is-idle'
  if (['领用', '借用', '借用中'].includes(status)) return 'is-used'
  if (['审批中', '待审批', '待执行'].includes(status)) return 'is-pending'
  return 'is-other'
}
watch(ready, (value) => { if (value) void loadMobileData() }, { immediate: true })
</script>

<template>
  <main v-if="!ready || !user" class="mobile-auth-gate" aria-busy="true">
    <div class="mobile-auth-gate__mark"><el-icon><User /></el-icon></div>
    <strong>{{ errorMessage || '正在通过 ECP 统一认证' }}</strong>
    <span>{{ errorMessage ? '请返回桌面端重新登录' : '认证完成后将进入移动资产工作台' }}</span>
  </main>
  <main v-else class="mobile-app">
    <header class="mobile-header">
      <div>
        <span class="mobile-eyebrow">资产管理</span>
        <h1>{{ activeTab === 'assets' ? '我的资产' : activeTab === 'workspace' ? '工作台' : activeTab === 'messages' ? '消息' : `你好，${user?.name || '同事'}` }}</h1>
      </div>
      <div class="mobile-header-actions"><button v-if="canSwitchToManager" class="mobile-view-switch" type="button" @click="emit('switchToManager')">管理端</button><button class="mobile-icon-button" type="button" aria-label="刷新数据" @click="loadMobileData"><el-icon><Refresh /></el-icon></button></div>
    </header>

    <section v-if="activeTab === 'home'" class="mobile-home">
      <section class="mobile-welcome-band">
        <div class="mobile-welcome-copy"><span class="mobile-avatar"><el-icon><UserFilled /></el-icon></span><div><p>资产管理平台</p><h2>{{ user?.name || '同事' }}，欢迎回来</h2></div></div>
        <button class="mobile-welcome-scan" type="button" :disabled="scanBusy" @click="openScanner"><el-icon><Camera /></el-icon><span>{{ scanBusy ? '正在打开飞书扫码' : '飞书扫码查资产' }}</span></button>
      </section>

      <section class="mobile-banner" aria-label="资产管理平台介绍"><div><strong>资产管理平台</strong><p>让管理更高效的固定资产云管家</p><small>统一管理资产全生命周期，信息清晰可追溯</small></div><span class="mobile-banner-mark"><el-icon><Box /></el-icon></span></section>

      <section class="mobile-summary-grid" aria-label="工作摘要">
        <button type="button" @click="showAssets('all')"><span>我的资产</span><strong>{{ myAssets.length }}</strong><el-icon><Files /></el-icon></button>
        <button type="button" @click="activeTab = 'messages'"><span>审批任务</span><strong>{{ pendingRequests.length }}</strong><el-icon><Memo /></el-icon></button>
      </section>

      <section class="mobile-data-section"><h2>我的数据</h2><div class="mobile-data-grid">
        <button type="button" :class="{ active: assetStatusFilter === 'all' }" @click="showAssets('all')"><span>全部资产</span><strong>{{ statusCount('all') }}</strong></button>
        <button type="button" @click="showAssets('repairing')"><span>报修中</span><strong>{{ statusCount('repairing') }}</strong></button>
        <button type="button" @click="showAssets('returning')"><span>退还中</span><strong>{{ statusCount('returning') }}</strong></button>
        <button type="button" @click="showAssets('handover')"><span>交接中</span><strong>{{ statusCount('handover') }}</strong></button>
        <button type="button" @click="showAssets('borrowReturning')"><span>归还中</span><strong>{{ statusCount('borrowReturning') }}</strong></button>
      </div></section>
      <section v-if="myAssets.length" class="mobile-home-assets"><div class="mobile-section-head"><div><h2>最近资产</h2><p>快速查看当前使用中的资产</p></div><button type="button" @click="showAssets('all')">查看全部</button></div><div class="mobile-asset-list"><button v-for="asset in myAssets.slice(0, 3)" :key="asset.id" class="mobile-asset-card" type="button" @click="detail = asset"><span class="mobile-asset-mark"><el-icon><Box /></el-icon></span><span class="mobile-asset-copy"><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.model || asset.category || '未设置型号' }}</small></span><span class="mobile-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</span></button></div></section>
    </section>

    <section v-else-if="activeTab === 'assets'" class="mobile-assets-page">
      <div class="mobile-assets-toolbar"><label class="mobile-assets-search"><el-icon><Search /></el-icon><input v-model="assetQuery" type="search" inputmode="search" autocomplete="off" placeholder="请输入关键字搜索"></label><button type="button" class="mobile-assets-scan" aria-label="飞书扫码查资产" :disabled="scanBusy" @click="openScanner"><el-icon><Camera /></el-icon></button></div>
      <div class="mobile-status-tabs" role="tablist" aria-label="资产状态筛选"><button v-for="tab in assetStatusTabs" :key="tab.key" type="button" role="tab" :aria-selected="assetStatusFilter === tab.key" :class="{ active: assetStatusFilter === tab.key }" @click="assetStatusFilter = tab.key">{{ tab.label }}</button></div>
      <div class="mobile-assets-count">共 {{ visibleAssets.length }} 项资产</div>
      <div v-if="visibleAssets.length" class="mobile-asset-list mobile-asset-list-wide"><button v-for="asset in visibleAssets" :key="asset.id" class="mobile-asset-card mobile-asset-card-detail" type="button" @click="detail = asset"><div class="mobile-asset-code-row"><span>资产编码：{{ displayAssetCode(asset) }}</span><em class="mobile-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></div><div class="mobile-asset-detail-body"><span class="mobile-asset-image"><img v-if="asset.image" :src="asset.image" alt=""><el-icon v-else><Box /></el-icon></span><span class="mobile-asset-copy"><strong>{{ asset.name || '未命名资产' }}</strong><small>领用时间：{{ asset.receiveDate || asset.borrowDate || asset.purchaseDate || '-' }}</small><small>品牌-型号：{{ [asset.brand, asset.model].filter(Boolean).join(' ') || '-' }}</small><small>管理员：{{ asset.custodian || '-' }}</small></span></div></button></div>
      <div v-else class="mobile-empty"><el-icon><Box /></el-icon><span>{{ assetQuery ? '未找到匹配资产' : '暂无资产' }}</span></div>
    </section>

    <section v-else-if="activeTab === 'workspace'" class="mobile-workspace-page">
      <section class="mobile-workspace-actions"><button type="button" class="mobile-action mobile-action-primary" :disabled="scanBusy" @click="openScanner"><span><el-icon><Camera /></el-icon></span><strong>飞书扫码查资产</strong><small>直接调用飞书扫码</small></button><button type="button" class="mobile-action" @click="openRequest('资产领用')"><span><el-icon><DocumentAdd /></el-icon></span><strong>申请领用</strong><small>提交领用申请</small></button><button type="button" class="mobile-action" @click="openRequest('资产借用')"><span><el-icon><Box /></el-icon></span><strong>申请借用</strong><small>填写归还日期</small></button></section>
      <section class="mobile-section-head"><div><h2>待处理申请</h2><p>{{ pendingRequests.length ? `${pendingRequests.length} 条申请等待处理` : '暂无待处理申请' }}</p></div><button type="button" @click="activeTab = 'messages'">查看记录</button></section>
      <div v-if="pendingRequests.length" class="mobile-request-list"><article v-for="item in pendingRequests.slice(0, 5)" :key="item.id" class="mobile-request-card"><div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.date || '-' }} · {{ item.asset || '未关联资产' }}</small></div><span class="mobile-status is-pending">{{ item.status || '处理中' }}</span></article></div><div v-else class="mobile-empty"><el-icon><Memo /></el-icon><span>暂无待处理申请</span></div>
    </section>

    <section v-else class="mobile-tab-content">
      <div v-if="myRequests.length" class="mobile-request-list"><article v-for="item in myRequests" :key="item.id" class="mobile-request-card"><div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.date || '-' }} · {{ item.asset || '未关联资产' }}</small></div><span class="mobile-status is-pending">{{ item.status || '处理中' }}</span></article></div><div v-else class="mobile-empty"><el-icon><Tickets /></el-icon><span>暂无申请记录</span></div>
      <button class="mobile-primary-button" type="button" @click="openRequest('资产领用')"><el-icon><DocumentAdd /></el-icon>发起新申请</button>
    </section>

    <nav class="mobile-bottom-nav" aria-label="移动端导航">
      <button type="button" :class="{ active: activeTab === 'home' }" @click="activeTab = 'home'"><el-icon><House /></el-icon><span>首页</span></button>
      <button type="button" :class="{ active: activeTab === 'workspace' }" @click="activeTab = 'workspace'"><el-icon><Memo /></el-icon><span>工作台</span></button>
      <button type="button" :class="{ active: activeTab === 'messages' }" @click="activeTab = 'messages'"><el-icon><ChatLineRound /></el-icon><span>消息</span><b v-if="pendingRequests.length">{{ pendingRequests.length > 9 ? '9+' : pendingRequests.length }}</b></button>
      <button type="button" :class="{ active: activeTab === 'assets' }" @click="showAssets('all')"><el-icon><User /></el-icon><span>我的</span></button>
    </nav>

    <div v-if="scanOpen" class="mobile-sheet-backdrop" @click.self="closeScanner">
      <section class="mobile-sheet mobile-scan-sheet" role="dialog" aria-modal="true" aria-label="查找资产"><div class="mobile-sheet-head"><h2>资产编码查询</h2><button type="button" aria-label="关闭" @click="closeScanner">×</button></div><p>请在飞书客户端点击“飞书扫码查资产”直接扫描标签；当前环境也可以手工输入资产编码。</p><div class="mobile-scan-input"><el-icon><Search /></el-icon><input ref="scanInput" v-model="query" inputmode="text" autocomplete="off" placeholder="资产编码 / 序列号" @keyup.enter="lookup"><button type="button" @click="lookup">查找</button></div><div v-if="query && searchableAssets.length" class="mobile-scan-results"><button v-for="asset in searchableAssets.slice(0, 5)" :key="asset.id" type="button" @click="detail = asset; closeScanner()"><strong>{{ displayAssetCode(asset) }}</strong><span>{{ asset.name }}</span></button></div></section>
    </div>

    <div v-if="detail" class="mobile-sheet-backdrop" @click.self="detail = null"><section class="mobile-sheet mobile-detail-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><div class="mobile-sheet-head"><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="detail = null">×</button></div><div class="mobile-detail-code">{{ displayAssetCode(detail) }}<span class="mobile-status" :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl class="mobile-detail-grid"><div><dt>分类</dt><dd>{{ detail.category || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>管理员</dt><dd>{{ detail.custodian || '-' }}</dd></div></dl><div v-if="isMine(detail)" class="mobile-detail-actions"><button type="button" @click="openRequest(['借用', '借用中'].includes(detail.status) ? '资产归还' : '资产退还', detail)">申请退还</button><button type="button" @click="openRequest('资产交接', detail)">发起交接</button></div></section></div>

    <AssetRequestDialog v-model="requestOpen" :type="requestType" :preselected-asset-id="requestAssetId" @submitted="loadMobileData" />
    <div v-if="state.loading" class="mobile-loading" aria-live="polite">正在加载</div>
  </main>
</template>

<style>
.mobile-auth-gate { display: grid; place-items: center; align-content: center; gap: 9px; padding: 24px; color: #61748a; text-align: center; background: #f6f8fb; }.mobile-auth-gate strong { color: #24344d; font-size: 16px; }.mobile-auth-gate span { font-size: 12px; }.mobile-auth-gate__mark { width: 50px; height: 50px; margin-bottom: 5px; border-radius: 14px; display: grid; place-items: center; color: #1776b9; background: #eaf5fb; font-size: 24px; }
.mobile-app { min-height: 100dvh; padding: 18px 16px calc(86px + env(safe-area-inset-bottom)); color: #172033; background: #f6f8fb; overflow: auto; }
.mobile-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 20px; }
.mobile-eyebrow { color: #64809a; font-size: 12px; }
.mobile-header h1 { margin: 5px 0 0; font-size: 24px; line-height: 1.2; letter-spacing: 0; }
.mobile-header-actions { display: flex; gap: 7px; }.mobile-icon-button { width: 40px; height: 40px; border: 1px solid #dbe4ee; border-radius: 10px; display: grid; place-items: center; color: #2167ad; background: #fff; font-size: 18px; }.mobile-view-switch { height: 40px; border: 1px solid #dbe4ee; border-radius: 10px; padding: 0 10px; color: #2167ad; background: #fff; font-size: 13px; }
.mobile-search { width: 100%; min-height: 48px; border: 1px solid #dce6ef; border-radius: 12px; padding: 0 14px; display: flex; align-items: center; gap: 9px; color: #8291a4; background: #fff; text-align: left; }
.mobile-search span { flex: 1; font-size: 14px; }
.mobile-quick-actions { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 9px; margin: 14px 0 26px; }
.mobile-action { min-height: 112px; border: 1px solid #e3eaf2; border-radius: 12px; padding: 13px 9px; display: flex; flex-direction: column; align-items: flex-start; gap: 6px; color: #24344d; background: #fff; text-align: left; }
.mobile-action > span { width: 32px; height: 32px; border-radius: 9px; display: grid; place-items: center; color: #1776b9; background: #eaf5fb; font-size: 17px; }
.mobile-action strong { font-size: 13px; }
.mobile-action small { color: #8391a3; font-size: 11px; }
.mobile-action-primary { color: #fff; border-color: #1d83c6; background: #1d83c6; }
.mobile-action-primary > span { color: #fff; background: rgba(255,255,255,.18); }
.mobile-action-primary small { color: rgba(255,255,255,.78); }
.mobile-section-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.mobile-section-head-spaced { margin-top: 28px; }
.mobile-section-head h2 { margin: 0; font-size: 18px; }
.mobile-section-head p { margin: 4px 0 0; color: #8291a4; font-size: 12px; }
.mobile-section-head button { border: 0; padding: 8px 0; color: #1674b6; background: transparent; font-size: 13px; }
.mobile-asset-list, .mobile-request-list { display: grid; gap: 8px; }
.mobile-asset-card, .mobile-request-card { width: 100%; min-height: 68px; border: 1px solid #e3eaf2; border-radius: 11px; padding: 11px 12px; display: flex; align-items: center; gap: 10px; color: #24344d; background: #fff; text-align: left; }
.mobile-asset-mark { width: 35px; height: 35px; flex: 0 0 auto; border-radius: 9px; display: grid; place-items: center; color: #1776b9; background: #edf6fb; }
.mobile-asset-copy { min-width: 0; flex: 1; display: grid; gap: 4px; }
.mobile-asset-copy strong { overflow: hidden; font-size: 14px; text-overflow: ellipsis; white-space: nowrap; }
.mobile-asset-copy small, .mobile-request-card small { overflow: hidden; color: #8291a4; font-size: 11px; text-overflow: ellipsis; white-space: nowrap; }
.mobile-status { flex: 0 0 auto; padding: 4px 7px; border-radius: 5px; font-size: 11px; white-space: nowrap; }
.mobile-status.is-idle { color: #16815c; background: #eaf8f2; }.mobile-status.is-used { color: #8b5c0b; background: #fff5df; }.mobile-status.is-pending { color: #2265ae; background: #eaf3ff; }.mobile-status.is-other { color: #64748b; background: #f0f2f5; }
.mobile-empty { min-height: 120px; border: 1px dashed #ccd8e4; border-radius: 11px; display: grid; place-items: center; align-content: center; gap: 8px; color: #91a0b1; font-size: 13px; background: rgba(255,255,255,.58); }
.mobile-empty .el-icon { font-size: 26px; }
.mobile-tab-content { display: grid; gap: 14px; }.mobile-asset-list-wide { margin-top: 2px; }.mobile-request-card { justify-content: space-between; }.mobile-request-card > div { min-width: 0; display: grid; gap: 5px; }.mobile-primary-button { min-height: 46px; border: 0; border-radius: 10px; display: flex; align-items: center; justify-content: center; gap: 7px; color: #fff; background: #1d83c6; font-weight: 600; }
.mobile-approval-card { display: grid; grid-template-columns: minmax(0, 1fr) auto; align-items: start; }.mobile-approval-card .mobile-status { grid-column: 2; grid-row: 1; }.mobile-approval-actions { grid-column: 1 / -1; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 11px; }.mobile-approval-actions button { min-height: 38px; border-radius: 8px; display: flex; align-items: center; justify-content: center; gap: 4px; font-size: 13px; }.mobile-approval-actions__reject { border: 1px solid #e8b3b3; color: #bd4545; background: #fff; }.mobile-approval-actions__approve { border: 1px solid #1d83c6; color: #fff; background: #1d83c6; }
.mobile-bottom-nav { position: fixed; z-index: 20; right: 0; bottom: 0; left: 0; min-height: 66px; padding: 7px 8px calc(7px + env(safe-area-inset-bottom)); border-top: 1px solid #e0e8f0; display: grid; grid-template-columns: repeat(3, 1fr); background: rgba(255,255,255,.96); box-shadow: 0 -5px 18px rgba(32, 62, 92, .07); }.mobile-bottom-nav--manager { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.mobile-bottom-nav button { position: relative; border: 0; display: grid; place-items: center; gap: 3px; color: #8a98a8; background: transparent; font-size: 11px; }.mobile-bottom-nav button.active { color: #1776b9; font-weight: 600; }.mobile-bottom-nav .el-icon { font-size: 19px; }.mobile-bottom-nav b { position: absolute; top: 0; left: calc(50% + 4px); min-width: 16px; padding: 1px 4px; border-radius: 8px; color: #fff; background: #e55757; font-size: 10px; }
.mobile-sheet-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.mobile-sheet { width: 100%; max-height: min(82dvh, 680px); overflow: auto; border-radius: 18px 18px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: #fff; box-shadow: 0 -10px 30px rgba(15, 35, 58, .18); }.mobile-sheet-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.mobile-sheet-head h2 { margin: 0; font-size: 19px; }.mobile-sheet-head button { width: 32px; height: 32px; border: 0; border-radius: 8px; color: #6c7b8e; background: #f1f4f7; font-size: 22px; line-height: 1; }.mobile-scan-sheet p, .mobile-decision-sheet p { margin: 0 0 14px; color: #7c8b9d; font-size: 13px; }.mobile-scan-input { height: 48px; border: 1px solid #cddbe7; border-radius: 10px; padding-left: 12px; display: flex; align-items: center; gap: 8px; }.mobile-scan-input input { min-width: 0; flex: 1; border: 0; outline: 0; color: #172033; font-size: 15px; }.mobile-scan-input button { height: 34px; margin-right: 6px; border: 0; border-radius: 7px; padding: 0 12px; color: #fff; background: #1d83c6; }.mobile-scan-results { display: grid; gap: 6px; margin-top: 12px; }.mobile-scan-results button { border: 1px solid #e3eaf2; border-radius: 9px; padding: 11px; display: flex; justify-content: space-between; gap: 12px; color: #24344d; background: #fff; text-align: left; }.mobile-scan-results span { overflow: hidden; color: #8291a4; text-overflow: ellipsis; white-space: nowrap; }.mobile-detail-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: #57708d; font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.mobile-detail-grid { margin: 20px 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.mobile-detail-grid div { min-width: 0; }.mobile-detail-grid dt { margin-bottom: 4px; color: #8896a6; font-size: 11px; }.mobile-detail-grid dd { margin: 0; overflow-wrap: anywhere; color: #26384f; font-size: 14px; }.mobile-detail-actions { display: grid; grid-template-columns: 1fr 1fr; gap: 9px; }.mobile-detail-actions button { min-height: 44px; border: 1px solid #1d83c6; border-radius: 9px; color: #1d73ae; background: #fff; }.mobile-detail-actions button:last-child { color: #fff; background: #1d83c6; }.mobile-decision-sheet label { display: block; margin-bottom: 7px; color: #5b6d82; font-size: 13px; }.mobile-decision-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid #cddbe7; border-radius: 9px; padding: 10px; color: #24344d; font: inherit; line-height: 1.5; }.mobile-decision-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 9px; color: #fff; background: #1d83c6; font-weight: 600; }.mobile-decision-submit:disabled, .mobile-sheet-head button:disabled { opacity: .6; }.mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: #52708c; background: #fff; box-shadow: 0 5px 20px rgba(31, 60, 88, .12); font-size: 12px; }
@media (min-width: 761px) { .mobile-app { max-width: 520px; min-height: 100vh; margin: 0 auto; border-right: 1px solid #e1e8ef; border-left: 1px solid #e1e8ef; } }
body:has(.mobile-app) { overflow: auto; background: #f6f8fb; }
body:has(.mobile-app) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) { overflow: auto; background: #f6f8fb; }
body:has(.mobile-auth-gate) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) .mobile-auth-gate { min-height: 100dvh; }
body:has(.mobile-app) .asset-request-dialog.el-dialog { width: min(96vw, 560px) !important; max-height: calc(100dvh - 20px); margin: 10px auto; border-radius: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__body { max-height: calc(100dvh - 150px); overflow: auto; padding: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__footer { padding: 10px 14px; }

/* Employee mobile workspace visual system. */
.mobile-app { box-sizing: border-box; max-width: 560px; padding: 0 16px calc(82px + env(safe-area-inset-bottom)); overflow-x: hidden; background: #f5f7fa; }
.mobile-header { min-height: 64px; margin: 0 -16px; padding: 14px 16px 10px; box-sizing: border-box; background: #fff; border-bottom: 1px solid #edf0f4; }
.mobile-eyebrow { color: #7d8b9b; font-size: 11px; }
.mobile-header h1 { margin-top: 3px; color: #182b46; font-size: 20px; }
.mobile-icon-button, .mobile-view-switch { height: 36px; border-radius: 8px; }
.mobile-welcome-band { margin: 0 -16px; padding: 18px 16px 20px; color: #fff; background: #168fe0; }
.mobile-welcome-copy { display: flex; align-items: center; gap: 10px; }
.mobile-avatar { width: 38px; height: 38px; border-radius: 50%; display: grid; place-items: center; color: #2789d8; background: #fff; font-size: 20px; }
.mobile-welcome-copy p { margin: 0 0 3px; color: rgba(255,255,255,.75); font-size: 11px; }
.mobile-welcome-copy h2 { margin: 0; color: #fff; font-size: 19px; font-weight: 600; }
.mobile-welcome-scan { min-height: 36px; margin-top: 15px; border: 1px solid rgba(255,255,255,.55); border-radius: 7px; padding: 0 12px; display: inline-flex; align-items: center; gap: 6px; color: #fff; background: rgba(0,70,140,.2); font-size: 12px; }
.mobile-banner { min-height: 132px; margin: 14px 0 16px; border-radius: 10px; padding: 18px 16px; box-sizing: border-box; display: flex; align-items: center; justify-content: space-between; gap: 12px; color: #fff; background: #14547d; overflow: hidden; }
.mobile-banner strong { display: block; margin-bottom: 12px; font-size: 22px; }
.mobile-banner p { margin: 0 0 9px; color: rgba(255,255,255,.88); font-size: 13px; }
.mobile-banner small { color: rgba(255,255,255,.62); font-size: 10px; }
.mobile-banner-mark { width: 72px; height: 72px; flex: 0 0 auto; border: 1px solid rgba(255,255,255,.25); border-radius: 50%; display: grid; place-items: center; color: #6de0e2; font-size: 38px; box-shadow: 0 0 0 10px rgba(110,220,224,.08), 0 0 0 20px rgba(110,220,224,.05); }
.mobile-summary-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-bottom: 18px; }
.mobile-summary-grid button { min-height: 88px; position: relative; border: 1px solid #e4eaf1; border-radius: 9px; padding: 14px; display: grid; align-content: center; gap: 8px; color: #455b74; background: #fff; text-align: left; }
.mobile-summary-grid span { font-size: 13px; }
.mobile-summary-grid strong { color: #172033; font-size: 27px; font-weight: 500; line-height: 1; }
.mobile-summary-grid .el-icon { position: absolute; right: 14px; top: 20px; width: 34px; height: 34px; border-radius: 50%; display: grid; place-items: center; color: #258ad8; background: #eaf5ff; font-size: 20px; }
.mobile-data-section { margin: 0 -16px; padding: 18px 16px 22px; border-top: 8px solid #f1f3f6; background: #fff; }
.mobile-data-section h2 { margin: 0 0 13px; color: #1b2b42; font-size: 18px; }
.mobile-data-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; }
.mobile-data-grid button { min-height: 82px; border: 1px solid #edf1f5; border-radius: 8px; padding: 10px 6px; display: grid; align-content: center; gap: 8px; color: #97a1ad; background: #f8fbfd; text-align: center; }
.mobile-data-grid button.active { border-color: #c9e5fb; color: #4b91c5; background: #eef8ff; }
.mobile-data-grid span { font-size: 12px; white-space: nowrap; }
.mobile-data-grid strong { color: #182033; font-size: 22px; font-weight: 500; line-height: 1; }
.mobile-workspace-page, .mobile-tab-content { display: grid; gap: 14px; padding-top: 14px; }
.mobile-workspace-actions { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.mobile-action { min-height: 106px; border-radius: 9px; padding: 12px 8px; }
.mobile-action strong { font-size: 12px; }
.mobile-action small { font-size: 10px; }
.mobile-section-head { margin: 2px 0 0; }
.mobile-assets-page { min-height: calc(100dvh - 64px); margin: 0 -16px; padding-bottom: 18px; background: #f5f6f8; }
.mobile-assets-toolbar { padding: 12px 16px; display: flex; gap: 8px; background: #2d8ce5; }
.mobile-assets-search { height: 44px; min-width: 0; flex: 1; box-sizing: border-box; border-radius: 7px; padding: 0 12px; display: flex; align-items: center; gap: 8px; color: #8595a5; background: #fff; }
.mobile-assets-search input { min-width: 0; flex: 1; border: 0; outline: 0; color: #273c55; font-size: 14px; }
.mobile-assets-scan { width: 44px; height: 44px; border: 1px solid rgba(255,255,255,.65); border-radius: 7px; display: grid; place-items: center; color: #fff; background: transparent; font-size: 22px; }
.mobile-status-tabs { display: flex; gap: 0; overflow-x: auto; padding: 0 16px; background: #fff; border-bottom: 1px solid #e2e7ed; scrollbar-width: none; }
.mobile-status-tabs::-webkit-scrollbar { display: none; }
.mobile-status-tabs button { min-width: 68px; height: 48px; position: relative; border: 0; padding: 0 8px; color: #687789; background: transparent; font-size: 13px; white-space: nowrap; }
.mobile-status-tabs button.active { color: #2688d3; font-weight: 600; }
.mobile-status-tabs button.active::after { content: ''; position: absolute; right: 8px; bottom: 0; left: 8px; height: 3px; border-radius: 3px 3px 0 0; background: #2688d3; }
.mobile-assets-count { padding: 12px 16px 7px; color: #8c98a7; font-size: 11px; }
.mobile-asset-list-wide { padding: 0 16px; }
.mobile-asset-card-detail { min-height: 0; box-sizing: border-box; display: block; padding: 14px 12px 13px; border-color: #e7ebef; border-radius: 10px; box-shadow: 0 2px 8px rgba(40,62,84,.04); }
.mobile-asset-code-row { padding-bottom: 11px; border-bottom: 1px solid #edf0f3; display: flex; align-items: center; justify-content: space-between; gap: 8px; color: #586879; font-size: 12px; }
.mobile-asset-code-row > span { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mobile-asset-code-row .mobile-status { margin-left: auto; }
.mobile-asset-detail-body { display: flex; align-items: center; gap: 12px; padding-top: 13px; }
.mobile-asset-image { width: 104px; height: 104px; flex: 0 0 auto; border-radius: 5px; display: grid; place-items: center; overflow: hidden; color: #fff; background: #dceefb; font-size: 38px; }
.mobile-asset-image img { width: 100%; height: 100%; object-fit: cover; }
.mobile-asset-detail-body .mobile-asset-copy { gap: 7px; }
.mobile-asset-detail-body .mobile-asset-copy strong { color: #213654; font-size: 17px; }
.mobile-asset-detail-body .mobile-asset-copy small { color: #8994a2; font-size: 12px; }
.mobile-bottom-nav { grid-template-columns: repeat(4, minmax(0, 1fr)); min-height: 60px; padding-top: 6px; border-top-color: #e7ebef; box-shadow: 0 -3px 12px rgba(35,63,92,.06); }
.mobile-bottom-nav button { font-size: 11px; }
.mobile-bottom-nav button.active { color: #2b8bd7; }
.mobile-bottom-nav .el-icon { font-size: 21px; }
.mobile-sheet-backdrop { z-index: 100; }
@media (max-width: 360px) { .mobile-data-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }.mobile-banner strong { font-size: 19px; }.mobile-asset-image { width: 86px; height: 86px; } }
</style>
