<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowRight, Box, Camera, Check, Close, DocumentAdd, Refresh, Search, Tickets, User } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { usePortalSession } from '../core/auth/portal-session'
import { useAssets } from '../features/assets/composables/useAssets'
import { useApprovals } from '../features/approvals/composables/useApprovals'
import AssetRequestDialog from '../features/approvals/components/AssetRequestDialog.vue'
import { displayAssetCode, displayAssetOwner, displayAssetStatus, type AssetRecord } from '../features/assets/types/assets'
import { extractScannedAssetCode } from '../features/assets/composables/assetScan'
import type { ApprovalDecision, ApprovalRecord } from '../features/approvals/types/approval'

type MobileTab = 'home' | 'assets' | 'approvals' | 'requests'

const { ready, user, errorMessage } = usePortalSession()
const { state, assets, loadAssets } = useAssets()
const { rows: approvalRows, load: loadApprovals, decide } = useApprovals()
const activeTab = ref<MobileTab>('home')
const query = ref('')
const scanOpen = ref(false)
const scanInput = ref<HTMLInputElement>()
const scanVideo = ref<HTMLVideoElement>()
const scanCameraActive = ref(false)
let scanStream: MediaStream | null = null
let scanTimer: number | null = null
let cameraStartToken = 0
const detail = ref<AssetRecord | null>(null)
const requestOpen = ref(false)
const requestType = ref('资产领用')
const requestAssetId = ref('')
const decisionItem = ref<ApprovalRecord | null>(null)
const decision = ref<ApprovalDecision>('approve')
const decisionReason = ref('')
const deciding = ref(false)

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
  const value = query.value.trim()
  if (!value) return assets.value
  return assets.value.filter((asset) => matchesAsset(asset, value)
    || [asset.name, asset.brand, asset.model, asset.category, asset.location].some((item) => normalize(item).includes(normalize(value))))
})
const isManager = computed(() => Boolean(user.value?.managerRoleCode))
const canReview = computed(() => isManager.value && new Set(user.value?.permissionCodes || []).has('asset:request:review'))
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
const pendingApprovals = computed(() => approvalRows.value.filter((item) => pendingStatuses.has(String(item.status || ''))))
const pendingRequests = computed(() => (isManager.value ? pendingApprovals.value : myRequests.value.filter((item) => pendingStatuses.has(String(item.status || '')))))
const searchableAssets = computed(() => isManager.value ? filteredAssets.value : filteredAssets.value.filter(isMine))
const visibleAssets = computed(() => isManager.value ? filteredAssets.value : myAssets.value)
const homeAssets = computed(() => isManager.value ? filteredAssets.value : myAssets.value)

const loadMobileData = async (): Promise<void> => {
  await Promise.all([loadAssets(true), loadApprovals()])
}
type Detector = { detect: (source: HTMLVideoElement) => Promise<Array<{ rawValue?: string }>> }
type DetectorWindow = Window & { BarcodeDetector?: new () => Detector }
const stopCamera = (): void => {
  cameraStartToken += 1
  if (scanTimer !== null) window.clearTimeout(scanTimer)
  scanTimer = null
  scanStream?.getTracks().forEach((track) => track.stop())
  scanStream = null
  if (scanVideo.value) scanVideo.value.srcObject = null
  scanCameraActive.value = false
}
const scanFrame = async (detector: Detector): Promise<void> => {
  if (!scanCameraActive.value || !scanVideo.value) return
  try {
    const result = await detector.detect(scanVideo.value)
    const value = result.find((item) => String(item.rawValue || '').trim())?.rawValue || ''
    if (value) {
      query.value = value
      lookup()
      return
    }
  } catch {
    // Keep the camera open while a frame is not decodable.
  }
  if (scanCameraActive.value) scanTimer = window.setTimeout(() => { void scanFrame(detector) }, 220)
}
const startCamera = async (): Promise<void> => {
  const DetectorConstructor = (window as DetectorWindow).BarcodeDetector
  if (!DetectorConstructor || !navigator.mediaDevices?.getUserMedia) {
    ElMessage.info('当前浏览器不支持相机识别，请手工输入资产编码')
    return
  }
  try {
    stopCamera()
    const startToken = cameraStartToken
    const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false })
    if (startToken !== cameraStartToken || !scanOpen.value) {
      stream.getTracks().forEach((track) => track.stop())
      return
    }
    scanStream = stream
    scanCameraActive.value = true
    await nextTick()
    if (!scanVideo.value) { stopCamera(); return }
    scanVideo.value.srcObject = scanStream
    await scanVideo.value.play()
    void scanFrame(new DetectorConstructor())
  } catch {
    stopCamera()
    ElMessage.warning('无法打开相机，请检查浏览器权限或手工输入资产编码')
  }
}
const openScanner = async (): Promise<void> => {
  scanOpen.value = true
  await nextTick()
  scanInput.value?.focus()
}
const closeScanner = (): void => { stopCamera(); scanOpen.value = false; query.value = '' }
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
    await decide(decisionItem.value.id, decision.value, decisionReason.value.trim(), user.value?.name || '')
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
watch(ready, (value) => { if (value) void loadMobileData() }, { immediate: true })
onBeforeUnmount(stopCamera)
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
        <h1>{{ activeTab === 'assets' ? (isManager ? '资产台账' : '我的资产') : activeTab === 'approvals' ? '待审批' : activeTab === 'requests' ? '我的申请' : `你好，${user?.name || '同事'}` }}</h1>
      </div>
      <button class="mobile-icon-button" type="button" aria-label="刷新数据" @click="loadMobileData"><el-icon><Refresh /></el-icon></button>
    </header>

    <section v-if="activeTab === 'home'" class="mobile-home">
      <button class="mobile-search" type="button" @click="openScanner"><el-icon><Search /></el-icon><span>扫码或输入资产编码、名称</span><el-icon><ArrowRight /></el-icon></button>
      <section class="mobile-quick-actions" aria-label="常用操作">
        <button type="button" class="mobile-action mobile-action-primary" @click="openScanner"><span><el-icon><Camera /></el-icon></span><strong>扫码查资产</strong><small>现场快速查询</small></button>
        <button type="button" class="mobile-action" @click="openRequest('资产领用')"><span><el-icon><DocumentAdd /></el-icon></span><strong>申请领用</strong><small>提交领用申请</small></button>
        <button type="button" class="mobile-action" @click="openRequest('资产借用')"><span><el-icon><Box /></el-icon></span><strong>申请借用</strong><small>填写归还日期</small></button>
      </section>

      <section class="mobile-section-head"><div><h2>{{ isManager ? '资产台账' : '我的资产' }}</h2><p>{{ homeAssets.length ? (isManager ? `当前可查看 ${homeAssets.length} 项资产` : `当前有 ${homeAssets.length} 项资产`) : (isManager ? '当前范围内暂无资产' : '暂无领用或借用资产') }}</p></div><button type="button" @click="activeTab = 'assets'">查看全部</button></section>
      <div v-if="homeAssets.length" class="mobile-asset-list">
        <button v-for="asset in homeAssets.slice(0, 4)" :key="asset.id" class="mobile-asset-card" type="button" @click="detail = asset">
          <span class="mobile-asset-mark"><el-icon><Box /></el-icon></span><span class="mobile-asset-copy"><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.model || asset.category || '未设置型号' }}</small></span><span class="mobile-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</span>
        </button>
      </div>
      <div v-else class="mobile-empty"><el-icon><Box /></el-icon><span>{{ isManager ? '当前范围内暂无资产' : '当前没有分配给你的资产' }}</span></div>

      <section class="mobile-section-head mobile-section-head-spaced"><div><h2>{{ isManager ? '待审批' : '待处理申请' }}</h2><p>{{ pendingRequests.length ? `${pendingRequests.length} 条申请等待处理` : (isManager ? '暂无待审批申请' : '暂无待处理申请') }}</p></div><button type="button" @click="activeTab = isManager ? 'approvals' : 'requests'">{{ isManager ? '查看待审批' : '查看记录' }}</button></section>
    </section>

    <section v-else-if="activeTab === 'assets'" class="mobile-tab-content">
      <button class="mobile-search" type="button" @click="openScanner"><el-icon><Search /></el-icon><span>{{ isManager ? '搜索资产台账' : '搜索我的资产' }}</span><el-icon><ArrowRight /></el-icon></button>
      <div v-if="visibleAssets.length" class="mobile-asset-list mobile-asset-list-wide"><button v-for="asset in visibleAssets" :key="asset.id" class="mobile-asset-card" type="button" @click="detail = asset"><span class="mobile-asset-mark"><el-icon><Box /></el-icon></span><span class="mobile-asset-copy"><strong>{{ asset.name || '未命名资产' }}</strong><small>{{ displayAssetCode(asset) }} · {{ asset.location || '未设置位置' }}</small></span><span class="mobile-status" :class="statusClass(displayAssetStatus(asset))">{{ displayAssetStatus(asset) }}</span></button></div>
      <div v-else class="mobile-empty"><el-icon><Box /></el-icon><span>暂无资产</span></div>
    </section>

    <section v-else-if="activeTab === 'approvals'" class="mobile-tab-content">
      <div v-if="pendingApprovals.length" class="mobile-request-list">
        <article v-for="item in pendingApprovals" :key="item.id" class="mobile-request-card mobile-approval-card">
          <div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.applicant || '未填写申请人' }} · {{ item.date || '-' }}</small><small>{{ item.id }} · {{ item.asset || '未关联资产' }}</small></div>
          <span class="mobile-status" :class="statusClass(item.status || '')">{{ item.status || '待审批' }}</span>
          <div v-if="canReview" class="mobile-approval-actions"><button type="button" class="mobile-approval-actions__reject" @click="openDecision(item, 'reject')"><el-icon><Close /></el-icon>驳回</button><button type="button" class="mobile-approval-actions__approve" @click="openDecision(item, 'approve')"><el-icon><Check /></el-icon>同意</button></div>
        </article>
      </div>
      <div v-else class="mobile-empty"><el-icon><Tickets /></el-icon><span>暂无待审批申请</span></div>
    </section>

    <section v-else class="mobile-tab-content">
      <div v-if="myRequests.length" class="mobile-request-list"><article v-for="item in myRequests" :key="item.id" class="mobile-request-card"><div><strong>{{ item.type || '资产申请' }}</strong><small>{{ item.date || '-' }} · {{ item.asset || '未关联资产' }}</small></div><span class="mobile-status is-pending">{{ item.status || '处理中' }}</span></article></div><div v-else class="mobile-empty"><el-icon><Tickets /></el-icon><span>暂无申请记录</span></div>
      <button class="mobile-primary-button" type="button" @click="openRequest('资产领用')"><el-icon><DocumentAdd /></el-icon>发起新申请</button>
    </section>

    <nav class="mobile-bottom-nav" :class="{ 'mobile-bottom-nav--manager': isManager }" aria-label="移动端导航">
      <button type="button" :class="{ active: activeTab === 'home' }" @click="activeTab = 'home'"><el-icon><Box /></el-icon><span>工作台</span></button>
      <button type="button" :class="{ active: activeTab === 'assets' }" @click="activeTab = 'assets'"><el-icon><User /></el-icon><span>{{ isManager ? '资产台账' : '我的资产' }}</span></button>
      <button v-if="isManager" type="button" :class="{ active: activeTab === 'approvals' }" @click="activeTab = 'approvals'"><el-icon><Tickets /></el-icon><span>待审批</span><b v-if="pendingRequests.length">{{ pendingRequests.length > 9 ? '9+' : pendingRequests.length }}</b></button>
      <button type="button" :class="{ active: activeTab === 'requests' }" @click="activeTab = 'requests'"><el-icon><DocumentAdd /></el-icon><span>{{ isManager ? '我的申请' : '申请记录' }}</span><b v-if="!isManager && pendingRequests.length">{{ pendingRequests.length > 9 ? '9+' : pendingRequests.length }}</b></button>
    </nav>

    <div v-if="scanOpen" class="mobile-sheet-backdrop" @click.self="closeScanner">
      <section class="mobile-sheet mobile-scan-sheet" role="dialog" aria-modal="true" aria-label="查找资产"><div class="mobile-sheet-head"><h2>扫码查资产</h2><button type="button" aria-label="关闭" @click="closeScanner">×</button></div><p>打开相机扫描标签二维码，也可以输入资产编码或序列号。</p><div v-if="scanCameraActive" class="mobile-camera"><video ref="scanVideo" muted autoplay playsinline></video><span>将二维码放入框内</span></div><button v-else class="mobile-camera-button" type="button" @click="startCamera"><el-icon><Camera /></el-icon>打开相机扫描</button><div class="mobile-scan-input"><el-icon><Search /></el-icon><input ref="scanInput" v-model="query" inputmode="text" autocomplete="off" placeholder="资产编码 / 序列号" @keyup.enter="lookup"><button type="button" @click="lookup">查找</button></div><div v-if="query && searchableAssets.length" class="mobile-scan-results"><button v-for="asset in searchableAssets.slice(0, 5)" :key="asset.id" type="button" @click="detail = asset; closeScanner()"><strong>{{ displayAssetCode(asset) }}</strong><span>{{ asset.name }}</span></button></div></section>
    </div>

    <div v-if="detail" class="mobile-sheet-backdrop" @click.self="detail = null"><section class="mobile-sheet mobile-detail-sheet" role="dialog" aria-modal="true" aria-label="资产详情"><div class="mobile-sheet-head"><h2>{{ detail.name || '资产详情' }}</h2><button type="button" aria-label="关闭" @click="detail = null">×</button></div><div class="mobile-detail-code">{{ displayAssetCode(detail) }}<span class="mobile-status" :class="statusClass(displayAssetStatus(detail))">{{ displayAssetStatus(detail) }}</span></div><dl class="mobile-detail-grid"><div><dt>分类</dt><dd>{{ detail.category || '-' }}</dd></div><div><dt>品牌/型号</dt><dd>{{ [detail.brand, detail.model].filter(Boolean).join(' ') || '-' }}</dd></div><div><dt>序列号</dt><dd>{{ detail.sn || '-' }}</dd></div><div><dt>所在位置</dt><dd>{{ detail.location || '-' }}</dd></div><div><dt>使用人</dt><dd>{{ displayAssetOwner(detail) || '未分配' }}</dd></div><div><dt>管理员</dt><dd>{{ detail.custodian || '-' }}</dd></div></dl><div v-if="isMine(detail)" class="mobile-detail-actions"><button type="button" @click="openRequest(['借用', '借用中'].includes(detail.status) ? '资产归还' : '资产退还', detail)">申请退还</button><button type="button" @click="openRequest('资产交接', detail)">发起交接</button></div></section></div>

    <div v-if="decisionItem" class="mobile-sheet-backdrop" @click.self="closeDecision">
      <section class="mobile-sheet mobile-decision-sheet" role="dialog" aria-modal="true" aria-label="处理审批"><div class="mobile-sheet-head"><h2>{{ decision === 'approve' ? '同意申请' : '驳回申请' }}</h2><button type="button" aria-label="关闭" :disabled="deciding" @click="closeDecision">×</button></div><p>{{ decisionItem.type || '资产申请' }} · {{ decisionItem.applicant || '未填写申请人' }}</p><label for="mobile-decision-reason">处理意见（可选）</label><textarea id="mobile-decision-reason" v-model="decisionReason" rows="3" maxlength="200" placeholder="填写审批意见"></textarea><button class="mobile-decision-submit" type="button" :disabled="deciding" @click="submitDecision">{{ deciding ? '正在提交' : decision === 'approve' ? '确认同意' : '确认驳回' }}</button></section>
    </div>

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
.mobile-icon-button { width: 40px; height: 40px; border: 1px solid #dbe4ee; border-radius: 10px; display: grid; place-items: center; color: #2167ad; background: #fff; font-size: 18px; }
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
.mobile-sheet-backdrop { position: fixed; z-index: 100; inset: 0; display: flex; align-items: flex-end; background: rgba(16, 30, 48, .42); }.mobile-sheet { width: 100%; max-height: min(82dvh, 680px); overflow: auto; border-radius: 18px 18px 0 0; padding: 18px 16px calc(24px + env(safe-area-inset-bottom)); background: #fff; box-shadow: 0 -10px 30px rgba(15, 35, 58, .18); }.mobile-sheet-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }.mobile-sheet-head h2 { margin: 0; font-size: 19px; }.mobile-sheet-head button { width: 32px; height: 32px; border: 0; border-radius: 8px; color: #6c7b8e; background: #f1f4f7; font-size: 22px; line-height: 1; }.mobile-scan-sheet p, .mobile-decision-sheet p { margin: 0 0 14px; color: #7c8b9d; font-size: 13px; }.mobile-camera { position: relative; overflow: hidden; height: min(48vw, 240px); margin: 0 0 12px; border-radius: 12px; background: #12253a; }.mobile-camera video { width: 100%; height: 100%; object-fit: cover; }.mobile-camera span { position: absolute; right: 0; bottom: 10px; left: 0; color: #fff; text-align: center; text-shadow: 0 1px 3px #000; font-size: 12px; }.mobile-camera-button { width: 100%; min-height: 44px; margin-bottom: 12px; border: 1px dashed #9ebbd0; border-radius: 10px; display: flex; align-items: center; justify-content: center; gap: 7px; color: #1d73ae; background: #f5fbff; }.mobile-scan-input { height: 48px; border: 1px solid #cddbe7; border-radius: 10px; padding-left: 12px; display: flex; align-items: center; gap: 8px; }.mobile-scan-input input { min-width: 0; flex: 1; border: 0; outline: 0; color: #172033; font-size: 15px; }.mobile-scan-input button { height: 34px; margin-right: 6px; border: 0; border-radius: 7px; padding: 0 12px; color: #fff; background: #1d83c6; }.mobile-scan-results { display: grid; gap: 6px; margin-top: 12px; }.mobile-scan-results button { border: 1px solid #e3eaf2; border-radius: 9px; padding: 11px; display: flex; justify-content: space-between; gap: 12px; color: #24344d; background: #fff; text-align: left; }.mobile-scan-results span { overflow: hidden; color: #8291a4; text-overflow: ellipsis; white-space: nowrap; }.mobile-detail-code { display: flex; align-items: center; justify-content: space-between; gap: 10px; color: #57708d; font: 13px ui-monospace, SFMono-Regular, Menlo, monospace; }.mobile-detail-grid { margin: 20px 0; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 15px 12px; }.mobile-detail-grid div { min-width: 0; }.mobile-detail-grid dt { margin-bottom: 4px; color: #8896a6; font-size: 11px; }.mobile-detail-grid dd { margin: 0; overflow-wrap: anywhere; color: #26384f; font-size: 14px; }.mobile-detail-actions { display: grid; grid-template-columns: 1fr 1fr; gap: 9px; }.mobile-detail-actions button { min-height: 44px; border: 1px solid #1d83c6; border-radius: 9px; color: #1d73ae; background: #fff; }.mobile-detail-actions button:last-child { color: #fff; background: #1d83c6; }.mobile-decision-sheet label { display: block; margin-bottom: 7px; color: #5b6d82; font-size: 13px; }.mobile-decision-sheet textarea { box-sizing: border-box; width: 100%; resize: vertical; border: 1px solid #cddbe7; border-radius: 9px; padding: 10px; color: #24344d; font: inherit; line-height: 1.5; }.mobile-decision-submit { width: 100%; min-height: 44px; margin-top: 14px; border: 0; border-radius: 9px; color: #fff; background: #1d83c6; font-weight: 600; }.mobile-decision-submit:disabled, .mobile-sheet-head button:disabled { opacity: .6; }.mobile-loading { position: fixed; z-index: 200; top: 12px; left: 50%; transform: translateX(-50%); border-radius: 15px; padding: 6px 12px; color: #52708c; background: #fff; box-shadow: 0 5px 20px rgba(31, 60, 88, .12); font-size: 12px; }
@media (min-width: 761px) { .mobile-app { max-width: 520px; min-height: 100vh; margin: 0 auto; border-right: 1px solid #e1e8ef; border-left: 1px solid #e1e8ef; } }
body:has(.mobile-app) { overflow: auto; background: #f6f8fb; }
body:has(.mobile-app) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) { overflow: auto; background: #f6f8fb; }
body:has(.mobile-auth-gate) #app { min-height: 100dvh; }
body:has(.mobile-auth-gate) .mobile-auth-gate { min-height: 100dvh; }
body:has(.mobile-app) .asset-request-dialog.el-dialog { width: min(96vw, 560px) !important; max-height: calc(100dvh - 20px); margin: 10px auto; border-radius: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__body { max-height: calc(100dvh - 150px); overflow: auto; padding: 14px; }
body:has(.mobile-app) .asset-request-dialog .el-dialog__footer { padding: 10px 14px; }
</style>
