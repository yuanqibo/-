<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Box, Check, Close, DocumentChecked, Refresh, Search, Tickets, User } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import type { PortalUser } from '../core/auth/portal-context'
import { useAssets } from '../features/assets/composables/useAssets'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetRecord } from '../features/assets/types/assets'
import type { ApprovalDecision, ApprovalRecord } from '../features/approvals/types/approval'

type ManagerTab = 'home' | 'assets' | 'approvals'
type ManagerUser = Omit<PortalUser, 'permissionCodes'> & { permissionCodes: readonly string[] }

const props = defineProps<{ user: ManagerUser }>()
const emit = defineEmits<{ switchToEmployee: [] }>()
const { state, assets, loadAssets } = useAssets()
const { rows: approvals, load: loadApprovals, decide } = useApprovals()
const activeTab = ref<ManagerTab>('home')
const query = ref('')
const detail = ref<AssetRecord | null>(null)
const decisionItem = ref<ApprovalRecord | null>(null)
const decision = ref<ApprovalDecision>('approve')
const decisionReason = ref('')
const deciding = ref(false)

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
const reviewedApprovals = computed(() => approvals.value.filter((item) => !pendingStatuses.has(String(item.status || ''))))

const loadManagerData = async (): Promise<void> => {
  await Promise.all([loadAssets(true), loadApprovals()])
}
const statusClass = (status: string): string => {
  if (['空闲', '上架', '闲置'].includes(status)) return 'is-idle'
  if (['领用', '借用', '借用中'].includes(status)) return 'is-used'
  if (pendingStatuses.has(status)) return 'is-pending'
  return 'is-other'
}
const openDecision = (item: ApprovalRecord, nextDecision: ApprovalDecision): void => {
  if (!canReview.value) return
  decisionItem.value = item
  decision.value = nextDecision
  decisionReason.value = ''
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
</script>

<template>
  <main class="manager-mobile-app">
    <header class="manager-mobile-header">
      <div><span>资产管理 · 管理端</span><h1>{{ activeTab === 'assets' ? '资产台账' : activeTab === 'approvals' ? '审批中心' : '管理工作台' }}</h1></div>
      <div class="manager-mobile-header-actions"><button class="manager-mobile-switch" type="button" @click="emit('switchToEmployee')"><el-icon><User /></el-icon>员工端</button><button type="button" aria-label="刷新数据" @click="loadManagerData"><el-icon><Refresh /></el-icon></button></div>
    </header>

    <section v-if="activeTab === 'home'" class="manager-mobile-home">
      <div class="manager-mobile-intro"><strong>{{ user.name || '管理员' }}</strong><span>{{ user.managerRoleName || '资产管理权限' }}</span></div>
      <div class="manager-mobile-stats">
        <button type="button" @click="activeTab = 'assets'"><strong>{{ assets.length }}</strong><span>资产台账</span></button>
        <button type="button" @click="activeTab = 'approvals'"><strong>{{ pendingApprovals.length }}</strong><span>待审批</span></button>
        <span><strong>{{ reviewedApprovals.length }}</strong><span>已处理</span></span>
      </div>
      <section class="manager-mobile-section"><div><h2>待审批</h2><p>{{ pendingApprovals.length ? '需要及时处理的资产申请' : '当前没有待处理申请' }}</p></div><button type="button" @click="activeTab = 'approvals'">进入审批</button></section>
      <div v-if="pendingApprovals.length" class="manager-mobile-approval-preview"><article v-for="item in pendingApprovals.slice(0, 3)" :key="item.id"><div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.asset || '未关联资产' }}</small></div><span>{{ item.status || '待审批' }}</span></article></div>
      <div v-else class="manager-mobile-empty"><el-icon><DocumentChecked /></el-icon><span>待审批队列为空</span></div>
      <section class="manager-mobile-section manager-mobile-section-spaced"><div><h2>资产台账</h2><p>按现有 ECP 数据范围加载</p></div><button type="button" @click="activeTab = 'assets'">查看台账</button></section>
      <div class="manager-mobile-asset-preview"><article v-for="asset in assets.slice(0, 3)" :key="asset.id" @click="detail = asset"><span><el-icon><Box /></el-icon></span><div><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ displayAssetOwner(asset) || '未分配' }}</small></div><em :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></article></div>
    </section>

    <section v-else-if="activeTab === 'assets'" class="manager-mobile-content">
      <label class="manager-mobile-search"><el-icon><Search /></el-icon><input v-model="query" type="search" inputmode="search" autocomplete="off" placeholder="资产编码、名称、使用人或位置"></label>
      <p class="manager-mobile-count">共 {{ filteredAssets.length }} 项资产</p>
      <div v-if="filteredAssets.length" class="manager-mobile-asset-list"><button v-for="asset in filteredAssets" :key="asset.id" type="button" @click="detail = asset"><span><el-icon><Box /></el-icon></span><div><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small><small>使用人：{{ displayAssetOwner(asset) || '未分配' }}</small></div><em :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</em></button></div>
      <div v-else class="manager-mobile-empty"><el-icon><Box /></el-icon><span>未找到匹配资产</span></div>
    </section>

    <section v-else class="manager-mobile-content">
      <p v-if="!canReview" class="manager-mobile-notice">当前 ECP 账号没有审批权限，仅可查看当前范围内的申请。</p>
      <div v-if="pendingApprovals.length" class="manager-mobile-approval-list"><article v-for="item in pendingApprovals" :key="item.id"><div class="manager-mobile-approval-main"><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.date || '-' }}</small><small>{{ item.id }} · {{ item.asset || '未关联资产' }}</small></div><span class="manager-mobile-status is-pending">{{ item.status || '待审批' }}</span><div v-if="canReview" class="mobile-approval-actions"><button type="button" class="mobile-approval-actions__reject" @click="openDecision(item, 'reject')"><el-icon><Close /></el-icon>驳回</button><button type="button" class="mobile-approval-actions__approve" @click="openDecision(item, 'approve')"><el-icon><Check /></el-icon>同意</button></div></article></div>
      <div v-else class="manager-mobile-empty"><el-icon><Tickets /></el-icon><span>暂无待审批申请</span></div>
    </section>

    <nav class="manager-mobile-nav" aria-label="管理端导航"><button type="button" :class="{ active: activeTab === 'home' }" @click="activeTab = 'home'"><el-icon><DocumentChecked /></el-icon><span>工作台</span></button><button type="button" :class="{ active: activeTab === 'assets' }" @click="activeTab = 'assets'"><el-icon><Box /></el-icon><span>资产台账</span></button><button type="button" :class="{ active: activeTab === 'approvals' }" @click="activeTab = 'approvals'"><el-icon><Tickets /></el-icon><span>待审批</span><b v-if="pendingApprovals.length">{{ pendingApprovals.length > 9 ? '9+' : pendingApprovals.length }}</b></button></nav>

    <div v-if="detail" class="manager-mobile-backdrop" @click.self="detail = null"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><header><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="detail = null">×</button></header><div class="manager-mobile-code">{{ displayAssetCode(detail) }}<span :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div></dl></section></div>
    <div v-if="decisionItem" class="manager-mobile-backdrop" @click.self="closeDecision"><section class="manager-mobile-sheet" role="dialog" aria-modal="true" aria-label="处理审批"><header><h2>{{ decision === 'approve' ? '同意申请' : '驳回申请' }}</h2><button type="button" aria-label="关闭" :disabled="deciding" @click="closeDecision">×</button></header><p>{{ decisionItem.type || '资产申请' }} · {{ decisionItem.applicant || '未填写申请人' }}</p><label for="mobile-decision-reason">处理意见（可选）</label><textarea id="mobile-decision-reason" v-model="decisionReason" rows="3" maxlength="200" placeholder="填写审批意见"></textarea><button class="manager-mobile-submit" type="button" :disabled="deciding" @click="submitDecision">{{ deciding ? '正在提交' : decision === 'approve' ? '确认同意' : '确认驳回' }}</button></section></div>
    <div v-if="state.loading" class="manager-mobile-loading" aria-live="polite">正在加载</div>
  </main>
</template>

<style>
.manager-mobile-app { min-height: 100dvh; padding: 18px 16px calc(82px + env(safe-area-inset-bottom)); color: #172033; background: #f4f7fb; overflow: auto; }.manager-mobile-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 18px; }.manager-mobile-header span { color: #668199; font-size: 12px; }.manager-mobile-header h1 { margin: 5px 0 0; color: #182941; font-size: 24px; line-height: 1.2; letter-spacing: 0; }.manager-mobile-header-actions { display: flex; gap: 7px; }.manager-mobile-header-actions > button { height: 40px; border: 1px solid #d7e2ed; border-radius: 8px; display: flex; align-items: center; justify-content: center; gap: 4px; color: #0b638d; background: #fff; font-size: 13px; }.manager-mobile-header-actions > button:last-child { width: 40px; font-size: 18px; }.manager-mobile-switch { padding: 0 9px; }.manager-mobile-intro { display: flex; align-items: baseline; gap: 9px; margin: 0 2px 12px; }.manager-mobile-intro strong { color: #243d5b; font-size: 15px; }.manager-mobile-intro span { color: #7a8b9c; font-size: 12px; }.manager-mobile-stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }.manager-mobile-stats > * { min-height: 82px; border: 1px solid #dce6ef; border-radius: 8px; padding: 12px; display: grid; align-content: center; gap: 5px; color: #38536e; background: #fff; text-align: left; }.manager-mobile-stats button { cursor: pointer; }.manager-mobile-stats strong { color: #126a91; font-size: 24px; line-height: 1; }.manager-mobile-stats span { font-size: 12px; }.manager-mobile-section { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin: 26px 0 10px; }.manager-mobile-section-spaced { margin-top: 28px; }.manager-mobile-section h2 { margin: 0; color: #233750; font-size: 17px; }.manager-mobile-section p { margin: 4px 0 0; color: #8292a5; font-size: 12px; }.manager-mobile-section button { border: 0; padding: 8px 0; color: #0d719d; background: transparent; font-size: 13px; }.manager-mobile-approval-preview, .manager-mobile-asset-preview, .manager-mobile-asset-list, .manager-mobile-approval-list { display: grid; gap: 8px; }.manager-mobile-approval-preview article, .manager-mobile-asset-preview article, .manager-mobile-asset-list button, .manager-mobile-approval-list article { width: 100%; box-sizing: border-box; border: 1px solid #dce6ef; border-radius: 8px; padding: 11px 12px; display: grid; color: #263b54; background: #fff; text-align: left; }.manager-mobile-approval-preview article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-approval-preview div, .manager-mobile-approval-main { min-width: 0; display: grid; gap: 5px; }.manager-mobile-approval-preview small, .manager-mobile-approval-main small, .manager-mobile-asset-preview small, .manager-mobile-asset-list small { overflow: hidden; color: #8292a5; text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }.manager-mobile-approval-preview article > span, .manager-mobile-status { border-radius: 5px; padding: 4px 7px; color: #2265ae; background: #eaf3ff; font-size: 11px; white-space: nowrap; }.manager-mobile-asset-preview article, .manager-mobile-asset-list button { grid-template-columns: auto minmax(0, 1fr) auto; gap: 10px; align-items: center; }.manager-mobile-asset-preview article > span, .manager-mobile-asset-list button > span { width: 35px; height: 35px; border-radius: 8px; display: grid; place-items: center; color: #0b6b95; background: #e8f4f8; }.manager-mobile-asset-preview div, .manager-mobile-asset-list button > div { min-width: 0; display: grid; gap: 4px; }.manager-mobile-asset-preview strong, .manager-mobile-asset-list strong, .manager-mobile-approval-list strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; }.manager-mobile-asset-preview em, .manager-mobile-asset-list em, .manager-mobile-code span { border-radius: 5px; padding: 4px 7px; font-style: normal; font-size: 11px; white-space: nowrap; }.is-idle { color: #16815c; background: #eaf8f2; }.is-used { color: #8b5c0b; background: #fff5df; }.is-pending { color: #2265ae; background: #eaf3ff; }.is-other { color: #64748b; background: #f0f2f5; }.manager-mobile-content { display: grid; gap: 10px; }.manager-mobile-search { height: 48px; border: 1px solid #cddce8; border-radius: 8px; padding: 0 12px; display: flex; align-items: center; gap: 8px; color: #6b849a; background: #fff; }.manager-mobile-search input { min-width: 0; flex: 1; border: 0; outline: 0; color: #24394f; font-size: 14px; }.manager-mobile-count { margin: 0 2px; color: #7f90a2; font-size: 12px; }.manager-mobile-empty { min-height: 130px; border: 1px dashed #c9d7e4; border-radius: 8px; display: grid; place-items: center; align-content: center; gap: 8px; color: #91a0b1; background: rgba(255, 255, 255, .55); font-size: 13px; }.manager-mobile-empty .el-icon { font-size: 26px; }.manager-mobile-notice { margin: 0; border-left: 3px solid #d49b24; padding: 9px 11px; color: #80621f; background: #fff7e5; font-size: 12px; line-height: 1.5; }.manager-mobile-approval-list article { grid-template-columns: minmax(0, 1fr) auto; gap: 10px; align-items: start; }.mobile-approval-actions { grid-column: 1 / -1; display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 2px; }.mobile-approval-actions button { min-height: 38px; border-radius: 7px; display: flex; align-items: center; justify-content: center; gap: 4px; font-size: 13px; }.mobile-approval-actions__reject { border: 1px solid #e8b3b3; color: #bd4545; background: #fff; }.mobile-approval-actions__approve { border: 1px solid #0d719d; color: #fff; background: #0d719d; }.manager-mobile-nav { position: fixed; z-index: 20; right: 0; bottom: 0; left: 0; min-height: 66px; padding: 7px 8px calc(7px + env(safe-area-inset-bottom)); border-top: 1px solid #d9e4ed; display: grid; grid-template-columns: repeat(3, 1fr); background: rgba(255, 255, 255, .97); box-shadow: 0 -5px 18px rgba(32, 62, 92, .07); }.manager-mobile-nav button { position: relative; border: 0; display: grid; place-items: center; gap: 3px; color: #8a98a8; background: transparent; font-size: 11px; }.manager-mobile-nav button.active { color: #0d719d; font-weight: 600; }.manager-mobile-nav .el-icon { font-size: 19px; }.manager-mobile-nav b { position: absolute; top: 0; left: calc(50% + 4px); min-width: 16px; border-radius: 8px; padding: 1px 4px; color: #fff; background: #d95b55; font-size: 10px; }.manager-mobile-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.manager-mobile-sheet { width: 100%; max-height: min(80dvh, 650px); box-sizing: border-box; overflow: auto; border-radius: 14px 14px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: #fff; }.manager-mobile-sheet header { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.manager-mobile-sheet h2 { margin: 0; font-size: 19px; }.manager-mobile-sheet header button { width: 32px; height: 32px; border: 0; border-radius: 7px; color: #6c7b8e; background: #f1f4f7; font-size: 22px; line-height: 1; }.manager-mobile-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: #54718d; font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.manager-mobile-sheet dl { margin: 20px 0 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.manager-mobile-sheet dl div { min-width: 0; }.manager-mobile-sheet dt { margin-bottom: 4px; color: #8997a7; font-size: 11px; }.manager-mobile-sheet dd { margin: 0; overflow-wrap: anywhere; color: #26384f; font-size: 14px; }.manager-mobile-sheet p { margin: 0 0 14px; color: #77899c; font-size: 13px; }.manager-mobile-sheet label { display: block; margin-bottom: 7px; color: #5b6d82; font-size: 13px; }.manager-mobile-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid #cddbe7; border-radius: 8px; padding: 10px; color: #24344d; font: inherit; line-height: 1.5; }.manager-mobile-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 8px; color: #fff; background: #0d719d; font-weight: 600; }.manager-mobile-submit:disabled, .manager-mobile-sheet header button:disabled { opacity: .6; }.manager-mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: #52708c; background: #fff; box-shadow: 0 5px 20px rgba(31, 60, 88, .12); font-size: 12px; }
@media (min-width: 761px) { .manager-mobile-app { max-width: 560px; min-height: 100vh; margin: 0 auto; border-right: 1px solid #e1e8ef; border-left: 1px solid #e1e8ef; } }
body:has(.manager-mobile-app) { overflow: auto; background: #f4f7fb; } body:has(.manager-mobile-app) #app { min-height: 100dvh; }
</style>
