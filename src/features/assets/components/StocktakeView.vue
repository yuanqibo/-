<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { usePortalSession } from '../../../core/auth/portal-session'
import { useAssets } from '../composables/useAssets'
import { searchDirectoryPeople } from '../api/assets.api'
import type { BusinessRecord, DirectoryPerson, StocktakeItem, StocktakeScope } from '../types/assets'

const {
  state, assets, business, load, createStocktake, withdrawStocktake, countStocktakeAsset,
  addStocktakeGain, resolveStocktakeException, reviewStocktakeAsset, completeStocktake, settleStocktake
} = useAssets()
const { user } = usePortalSession()
const detailId = ref('')
const createOpen = ref(false)
const countOpen = ref(false)
const submitting = ref(false)
const resultFilter = ref('ALL')
const countTarget = ref<StocktakeItem | null>(null)
const gainMode = ref(false)
const scanCode = ref('')
const selectedReviewIds = ref<string[]>([])

const permissions = computed(() => new Set(user.value?.permissionCodes || []))
const can = (code: string): boolean => permissions.value.has(code)
const rows = computed(() => business.value.stocktakes || [])
const detail = computed<BusinessRecord | null>(() => rows.value.find(item => item.id === detailId.value) || null)
const detailItems = computed(() => (detail.value?.items || []).filter(item => resultFilter.value === 'ALL' || item.result === resultFilter.value))
const categories = computed(() => unique(assets.value.map(item => item.category)))
const companies = computed(() => unique(assets.value.map(item => item.company)))
const ownerCompanies = computed(() => unique(assets.value.map(item => item.ownerCompany)))
const departments = computed(() => unique(assets.value.map(item => item.department)))
const locations = computed(() => unique(assets.value.map(item => item.location)))
const users = computed(() => unique(assets.value.map(item => item.owner).filter(value => value && value !== '未分配')))
const administrators = computed(() => unique(assets.value.map(item => item.custodian)))
const statuses = computed(() => unique(assets.value.map(item => item.status)))
const purchaseMethods = computed(() => unique(assets.value.map(item => item.purchaseMethod || '采购')))
const isGainForm = computed(() => gainMode.value || Boolean(countTarget.value?.createdAsGain))
type PersonSuggestion = DirectoryPerson & { value: string }

const createForm = reactive({
  name: '', type: 'NORMAL' as 'NORMAL' | 'EMPLOYEE', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '', plannedStart: '', plannedEnd: '',
  scope: emptyScope(), allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false,
  employeeScanOnly: false, employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true,
  hideHistoricalImages: false, overwriteAssetImage: false,
  employeeLocationRequired: false, employeeLocationEditable: true,
  employeeConditionRequired: false, employeeConditionEditable: true,
  employeeNoteRequired: false, employeeNoteEditable: true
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
    companies: [], departments: [], ownerCompanies: [], categories: [], locations: [], administrators: [], users: [],
    purchaseMethods: [], statuses: [], purchaseStart: '', purchaseEnd: ''
  }
}

function unique(values: Array<string | undefined>): string[] {
  return Array.from(new Set(values.map(value => String(value || '').trim()).filter(Boolean))).sort()
}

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
  return typeof scope === 'string' ? scope : scope && typeof scope === 'object' ? '条件交集' : '全部资产'
}
function isEditable(progress: string | undefined): boolean {
  return !['待盈亏处理', '已完成', '已归档', '已撤回'].includes(String(progress))
}

async function findPeople(keyword: string, callback: (items: PersonSuggestion[]) => void): Promise<void> {
  try {
    const values = await searchDirectoryPeople(keyword.trim())
    callback(values.map(item => ({ ...item, value: `${item.name} · ${item.account || item.email}` })))
  } catch { callback([]) }
}
function selectManager(person: DirectoryPerson): void { createForm.manager = person.name; createForm.managerSubject = person.subject }
function selectReviewer(person: DirectoryPerson): void { createForm.reviewer = person.name; createForm.reviewerSubject = person.subject }
function clearManager(): void { createForm.managerSubject = '' }
function clearReviewer(): void { createForm.reviewerSubject = '' }
function taskSetting(key: string): boolean { return Boolean(detail.value?.settings?.[key]) }
function requiresScan(): boolean { return taskSetting(can('asset:stocktake:update') ? 'adminScanOnly' : 'employeeScanOnly') }
function requiresPhoto(): boolean { return taskSetting(can('asset:stocktake:update') ? 'adminPhotoOnly' : 'employeePhotoOnly') }
function isEmployeeCount(): boolean { return detail.value?.type === 'EMPLOYEE' && !can('asset:stocktake:update') }
function employeeFieldPolicy(field: 'location' | 'condition' | 'note'): { required: boolean, editable: boolean } {
  if (!isEmployeeCount() || isGainForm.value) return { required: false, editable: true }
  const settings = detail.value?.settings?.employeeFields
  const policy = settings && typeof settings === 'object'
    ? (settings as Record<string, unknown>)[field] : undefined
  if (!policy || typeof policy !== 'object') return { required: false, editable: true }
  const values = policy as Record<string, unknown>
  return { required: Boolean(values.required), editable: values.editable !== false }
}
function employeeFieldRequired(field: 'location' | 'condition' | 'note'): boolean { return employeeFieldPolicy(field).required }
function employeeFieldEditable(field: 'location' | 'condition' | 'note'): boolean { return employeeFieldPolicy(field).editable }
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
      if (field !== 'location' && field !== 'condition') return []
      return employeeFieldEditable(field) ? [[field, value]] : []
    }
    return value === snapshotField(item, field).trim() ? [] : [[field, value]]
  }))
}

function openCreate(): void {
  Object.assign(createForm, {
    name: '', type: 'NORMAL', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '',
    plannedStart: new Date().toISOString().slice(0, 10), plannedEnd: '', scope: emptyScope(),
    allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false, employeeScanOnly: false,
    employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true, hideHistoricalImages: false, overwriteAssetImage: false,
    employeeLocationRequired: false, employeeLocationEditable: true, employeeConditionRequired: false,
    employeeConditionEditable: true, employeeNoteRequired: false, employeeNoteEditable: true
  })
  createOpen.value = true
}

async function submitCreate(): Promise<void> {
  if (!createForm.name.trim() || !createForm.manager.trim() || !createForm.managerSubject || !createForm.reviewer.trim() || !createForm.reviewerSubject) {
    ElMessage.warning('请从通讯录中选择盘点管理员和审核人')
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
        employeeFields: {
          location: { required: createForm.employeeLocationRequired, editable: createForm.employeeLocationEditable },
          condition: { required: createForm.employeeConditionRequired, editable: createForm.employeeConditionEditable },
          note: { required: createForm.employeeNoteRequired, editable: createForm.employeeNoteEditable }
        }
      }
    })
    createOpen.value = false
    detailId.value = created.id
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
  const requiredEmployeeFields: Array<['location' | 'condition' | 'note', string]> = [
    ['location', countForm.fields.location], ['condition', countForm.fields.condition], ['note', countForm.note]
  ]
  const missingEmployeeField = requiredEmployeeFields.find(([field, value]) => employeeFieldRequired(field) && !value.trim())
  if (missingEmployeeField) { ElMessage.warning(`请填写${({ location: '位置', condition: '资产状态说明', note: '说明' } as Record<string, string>)[missingEmployeeField[0]]}`); return }
  if (isGainForm.value && (!countForm.fields.name.trim() || !countForm.fields.category.trim() || !countForm.fields.location.trim())) {
    ElMessage.warning('盘盈资产需要填写名称、分类和位置')
    return
  }
  submitting.value = true
  try {
    const fields = isGainForm.value
      ? { name: countForm.fields.name, category: countForm.fields.category, location: countForm.fields.location, note: countForm.fields.note }
      : countCorrectionFields()
    const note = employeeFieldEditable('note') ? countForm.note : ''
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
  const targets = detail.value.items?.filter(item => selectedReviewIds.value.includes(item.assetId)) || []
  submitting.value = true
  try {
    for (const item of targets) await reviewStocktakeAsset(detail.value.id, item.assetId, decision, reason)
    selectedReviewIds.value = []
    ElMessage.success(decision === 'APPROVED' ? '已批量审核通过' : '已批量驳回')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '批量审核失败')
  } finally {
    submitting.value = false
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
    <section class="panel stocktake-panel">
      <div class="toolbar stocktake-toolbar">
        <div><span class="eyebrow">资产 / 盘点管理</span><h2>盘点任务</h2></div>
        <button v-if="can('asset:stocktake:create')" class="btn primary" type="button" @click="openCreate">新建盘点</button>
      </div>
      <div v-loading="state.loading" class="table-wrap">
        <table v-resizable-columns="'assets:stocktake'">
          <thead><tr><th>任务编号</th><th>盘点任务</th><th>类型</th><th>范围</th><th>管理员 / 审核人</th><th>进度</th><th>差异 / 异常</th><th>计划时间</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="item in rows" :key="item.id">
              <td class="mono">{{ item.id }}</td>
              <td><strong>{{ item.name }}</strong><div class="panel-subtitle">{{ item.total || 0 }} 项资产</div></td>
              <td>{{ item.type === 'EMPLOYEE' ? '员工盘点' : '普通盘点' }}</td>
              <td>{{ item.scopeSummary || scopeLabel(item.scope) }}</td>
              <td>{{ item.manager || item.owner || '-' }}<div class="panel-subtitle">审核：{{ item.reviewer || '-' }}</div></td>
              <td><span class="tag" :class="item.progress === '已归档' ? 'success' : item.progress === '待审核' ? 'warning' : 'blue'">{{ labelProgress(item.progress) }}</span><div class="panel-subtitle">{{ item.checked || 0 }}/{{ item.total || 0 }} · {{ item.total ? Math.round(Number(item.checked || 0) * 100 / Number(item.total)) : 0 }}%</div></td>
              <td>{{ item.diff || 0 }} / {{ item.exceptions || 0 }}</td>
              <td>{{ item.plannedStart || item.date || '-' }}<span v-if="item.plannedEnd"> 至 {{ item.plannedEnd }}</span></td>
              <td><button class="btn" type="button" @click="detailId = item.id">查看明细</button> <button v-if="can('asset:stocktake:update') && isEditable(item.progress)" class="btn stocktake-withdraw-btn" type="button" @click="withdraw(item)">撤回</button></td>
            </tr>
            <tr v-if="!rows.length" class="empty-row"><td colspan="9">当前账号没有可查看的盘点任务。</td></tr>
          </tbody>
        </table>
      </div>
    </section>

    <el-drawer :model-value="Boolean(detail)" size="min(1080px, 96vw)" append-to-body @close="detailId = ''">
      <template #header><div><span class="eyebrow">盘点明细</span><h2>{{ detail?.name }}</h2><div class="panel-subtitle">{{ detail?.scopeSummary || scopeLabel(detail?.scope) }} · {{ detail?.manager || detail?.owner }}</div></div></template>
      <template v-if="detail">
        <div class="stocktake-detail-toolbar">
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
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <button v-if="can('asset:stocktake:update') && detail.progress === '待盈亏处理'" class="btn danger" type="button" @click="settle">进入盈亏处理</button>
          </div>
        </div>
        <div class="table-wrap stocktake-items">
          <table>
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
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result === 'SUSPECT' && !item.exceptionResolved" class="btn" type="button" @click="resolveException(item)">处理异常</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'APPROVED')">通过</button>
                  <button v-if="can('asset:stocktake:update') && isEditable(detail.progress) && item.result !== 'PENDING' && item.reviewStatus !== 'APPROVED' && (item.result !== 'SUSPECT' || item.exceptionResolved)" class="btn" type="button" @click="review(item, 'REJECTED')">驳回</button>
                </td>
              </tr>
              <tr v-if="!detailItems.length" class="empty-row"><td colspan="7">当前筛选条件下没有资产。</td></tr>
            </tbody>
          </table>
        </div>
      </template>
    </el-drawer>

    <el-dialog v-model="createOpen" title="新建盘点" width="min(980px, 96vw)" append-to-body>
      <el-form label-position="top" class="form-grid business-form">
        <el-form-item label="盘点名称" required><el-input v-model="createForm.name" /></el-form-item>
        <el-form-item label="盘点类型"><el-radio-group v-model="createForm.type"><el-radio-button label="NORMAL">普通盘点</el-radio-button><el-radio-button label="EMPLOYEE">员工盘点</el-radio-button></el-radio-group></el-form-item>
        <el-form-item label="盘点管理员" required><el-autocomplete v-model="createForm.manager" clearable :fetch-suggestions="findPeople" :trigger-on-focus="false" placeholder="搜索姓名、工号、邮箱或手机号" @input="clearManager" @select="selectManager"><template #default="{ item }"><div class="standard-person-option"><strong>{{ item.name }}</strong><span>{{ item.account }} · {{ item.department }}</span></div></template></el-autocomplete></el-form-item>
        <el-form-item label="审核人" required><el-autocomplete v-model="createForm.reviewer" clearable :fetch-suggestions="findPeople" :trigger-on-focus="false" placeholder="搜索姓名、工号、邮箱或手机号" @input="clearReviewer" @select="selectReviewer"><template #default="{ item }"><div class="standard-person-option"><strong>{{ item.name }}</strong><span>{{ item.account }} · {{ item.department }}</span></div></template></el-autocomplete></el-form-item>
        <el-form-item label="计划开始"><el-date-picker v-model="createForm.plannedStart" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
        <el-form-item label="计划结束"><el-date-picker v-model="createForm.plannedEnd" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
        <el-form-item label="使用公司"><el-select v-model="createForm.scope.companies" multiple filterable style="width: 100%"><el-option v-for="option in companies" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="部门"><el-select v-model="createForm.scope.departments" multiple filterable style="width: 100%"><el-option v-for="option in departments" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="所属/承租公司"><el-select v-model="createForm.scope.ownerCompanies" multiple filterable style="width: 100%"><el-option v-for="option in ownerCompanies" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="资产分类"><el-select v-model="createForm.scope.categories" multiple filterable style="width: 100%"><el-option v-for="option in categories" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="所在位置"><el-select v-model="createForm.scope.locations" multiple filterable style="width: 100%"><el-option v-for="option in locations" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="管理员"><el-select v-model="createForm.scope.administrators" multiple filterable style="width: 100%"><el-option v-for="option in administrators" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="使用人"><el-select v-model="createForm.scope.users" multiple filterable style="width: 100%"><el-option v-for="option in users" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="购置方式"><el-select v-model="createForm.scope.purchaseMethods" multiple style="width: 100%"><el-option v-for="option in purchaseMethods" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="资产状态"><el-select v-model="createForm.scope.statuses" multiple style="width: 100%"><el-option v-for="option in statuses" :key="option" :label="option" :value="option" /></el-select></el-form-item>
        <el-form-item label="购置日期"><div class="date-range"><el-date-picker v-model="createForm.scope.purchaseStart" value-format="YYYY-MM-DD" /><span>至</span><el-date-picker v-model="createForm.scope.purchaseEnd" value-format="YYYY-MM-DD" /></div></el-form-item>
        <el-form-item class="wide-field" label="盘点设置"><el-checkbox v-model="createForm.adminScanOnly">管理员仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.adminPhotoOnly">管理员盘点必须上传照片</el-checkbox><el-checkbox v-model="createForm.hideHistoricalImages">不展示历史图片</el-checkbox><el-checkbox v-model="createForm.overwriteAssetImage">本次图片覆盖资产图片</el-checkbox><el-checkbox v-model="createForm.employeeScanOnly">员工仅支持扫码盘点</el-checkbox><el-checkbox v-model="createForm.employeePhotoOnly">员工盘点必须上传照片</el-checkbox><el-checkbox v-model="createForm.allowEmployeeAdd">允许员工添加资产</el-checkbox><el-checkbox v-model="createForm.allowUnassignedEmployee">允许无领用资产员工参与</el-checkbox><el-checkbox v-model="createForm.remindEmployee">发送盘点提醒</el-checkbox></el-form-item>
        <el-form-item v-if="createForm.type === 'EMPLOYEE'" class="wide-field" label="员工盘点字段"><div class="stocktake-field-policy"><span>位置</span><el-checkbox v-model="createForm.employeeLocationRequired">必填</el-checkbox><el-checkbox v-model="createForm.employeeLocationEditable">可修改</el-checkbox><span>状态说明</span><el-checkbox v-model="createForm.employeeConditionRequired">必填</el-checkbox><el-checkbox v-model="createForm.employeeConditionEditable">可修改</el-checkbox><span>说明</span><el-checkbox v-model="createForm.employeeNoteRequired">必填</el-checkbox><el-checkbox v-model="createForm.employeeNoteEditable">可修改</el-checkbox></div></el-form-item>
      </el-form>
      <template #footer><el-button @click="createOpen = false">取消</el-button><el-button type="primary" :loading="submitting" @click="submitCreate">创建盘点</el-button></template>
    </el-dialog>

    <el-dialog v-model="countOpen" :title="isGainForm ? '新增盘盈资产' : '登记盘点结果'" width="min(620px, 94vw)" append-to-body>
      <el-form label-position="top">
        <el-form-item label="盘点结果"><el-radio-group v-model="countForm.result"><template v-if="!isGainForm"><el-radio-button label="FOUND">正常</el-radio-button><el-radio-button label="SUSPECT">存疑</el-radio-button><el-radio-button label="LOSS">盘亏</el-radio-button></template><el-radio-button v-else label="GAIN">盘盈</el-radio-button></el-radio-group></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产名称" required><el-input v-model="countForm.fields.name" /></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产分类" required><el-input v-model="countForm.fields.category" /></el-form-item>
        <el-form-item v-if="isGainForm" label="盘盈资产位置" required><el-input v-model="countForm.fields.location" /></el-form-item>
        <el-form-item v-else label="盘点后位置" :required="employeeFieldRequired('location')"><el-input v-model="countForm.fields.location" :disabled="!employeeFieldEditable('location')" /></el-form-item>
        <el-form-item v-if="!isGainForm" label="资产状态说明" :required="employeeFieldRequired('condition')"><el-input v-model="countForm.fields.condition" :disabled="!employeeFieldEditable('condition')" /></el-form-item>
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
        <el-form-item label="说明" :required="countForm.result === 'SUSPECT' || countForm.result === 'LOSS' || employeeFieldRequired('note')"><el-input v-model="countForm.note" type="textarea" :rows="3" :disabled="!employeeFieldEditable('note')" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="countOpen = false">取消</el-button><el-button type="primary" :loading="submitting" @click="submitCount">保存结果</el-button></template>
    </el-dialog>
  </section>
</template>
