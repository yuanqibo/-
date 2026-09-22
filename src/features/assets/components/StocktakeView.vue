<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { usePortalSession } from '../../../core/auth/portal-session'
import { useAssets } from '../composables/useAssets'
import { searchDirectoryPeople } from '../api/assets.api'
import type { BusinessRecord, DirectoryPerson, StocktakeItem, StocktakeScope } from '../types/assets'

const {
  state, assets, business, load, createStocktake, withdrawStocktake, countStocktakeAsset,
  addStocktakeGain, resolveStocktakeException, reviewStocktakeAsset, reviewStocktakeAssets,
  submitEmployeeStocktake, completeStocktake, settleStocktake
} = useAssets()
const { user } = usePortalSession()
const detailId = ref('')
const createOpen = ref(false)
const createStep = ref<1 | 2>(1)
const countOpen = ref(false)
const submitting = ref(false)
const resultFilter = ref('ALL')
const detailTab = ref<'items' | 'employees' | 'exceptions' | 'settlement'>('items')
const employeeFilter = ref('')
const taskQuery = ref('')
const taskProgressFilter = ref('ALL')
const countTarget = ref<StocktakeItem | null>(null)
const gainMode = ref(false)
const scanCode = ref('')
const selectedReviewIds = ref<string[]>([])

const permissions = computed(() => new Set(user.value?.permissionCodes || []))
const can = (code: string): boolean => permissions.value.has(code)
const rows = computed(() => business.value.stocktakes || [])
const isEmployeeWorkspace = computed(() => !can('asset:stocktake:update'))
const filteredRows = computed(() => rows.value.filter(item => {
  const query = taskQuery.value.trim().toLowerCase()
  const textMatches = !query || [item.id, item.name, item.manager, item.reviewer, item.scopeSummary]
    .some(value => String(value || '').toLowerCase().includes(query))
  return textMatches && (taskProgressFilter.value === 'ALL' || item.progress === taskProgressFilter.value)
}))
const detail = computed<BusinessRecord | null>(() => rows.value.find(item => item.id === detailId.value) || null)
const detailItems = computed(() => (detail.value?.items || []).filter(item => {
  const resultMatches = resultFilter.value === 'ALL' || item.result === resultFilter.value
  const employeeMatches = !employeeFilter.value || item.ownerSubject === employeeFilter.value
  return resultMatches && employeeMatches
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
type PersonSuggestion = DirectoryPerson & { value: string }

const createForm = reactive({
  name: '', type: 'NORMAL' as 'NORMAL' | 'EMPLOYEE', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '', plannedStart: '', plannedEnd: '',
  scope: emptyScope(), allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false,
  employeeScanOnly: false, employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true,
  hideHistoricalImages: false, overwriteAssetImage: false,
  employeeFields: emptyEmployeeFields()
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

function scopeContains(values: string[] | undefined, value: unknown): boolean {
  return !values?.length || values.includes(String(value || '').trim())
}
function scopeMatchesAsset(asset: Record<string, unknown>, scope: StocktakeScope): boolean {
  const purchaseDate = String(asset.purchaseDate || '')
  return scopeContains(scope.companies, asset.company)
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
  return [scope.companies, scope.departments, scope.ownerCompanies, scope.categories, scope.locations, scope.administrators,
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
  return typeof scope === 'string' ? scope : scope && typeof scope === 'object' ? '条件交集' : '全部资产'
}
function isEditable(progress: string | undefined): boolean {
  return !['待盈亏处理', '已完成', '已归档', '已撤回'].includes(String(progress))
}
function openDetail(item: BusinessRecord, tab: 'items' | 'employees' | 'exceptions' | 'settlement' = 'items'): void {
  selectedReviewIds.value = []
  employeeFilter.value = ''
  resultFilter.value = 'ALL'
  detailTab.value = tab
  detailId.value = item.id
}
function showEmployeeAssets(subject: string): void {
  employeeFilter.value = subject
  resultFilter.value = 'ALL'
  detailTab.value = 'items'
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
  Object.assign(createForm, {
    name: '', type: 'NORMAL', manager: '', managerSubject: '', reviewer: '', reviewerSubject: '',
    plannedStart: new Date().toISOString().slice(0, 10), plannedEnd: '', scope: emptyScope(),
    allowUnassignedEmployee: false, adminScanOnly: false, adminPhotoOnly: false, employeeScanOnly: false,
    employeePhotoOnly: false, allowEmployeeAdd: false, remindEmployee: true, hideHistoricalImages: false, overwriteAssetImage: false,
    employeeFields: emptyEmployeeFields()
  })
  createStep.value = 1
  createOpen.value = true
}

function nextCreateStep(): void {
  if (!createForm.name.trim() || !createForm.manager.trim() || !createForm.managerSubject || !createForm.reviewer.trim() || !createForm.reviewerSubject) {
    ElMessage.warning('请填写盘点名称，并从通讯录中选择盘点管理员和审核人')
    return
  }
  createStep.value = 2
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
      <div class="toolbar stocktake-toolbar">
        <div><span class="eyebrow">资产 / 盘点管理</span><h2>盘点任务</h2></div>
        <div class="stocktake-toolbar-actions"><el-select v-model="taskProgressFilter" aria-label="按进度筛选" style="width: 116px"><el-option label="全部进度" value="ALL" /><el-option label="未开始" value="未开始" /><el-option label="盘点中" value="盘点中" /><el-option label="待审核" value="待审核" /><el-option label="待盈亏处理" value="待盈亏处理" /><el-option label="已归档" value="已归档" /></el-select><el-input v-model="taskQuery" clearable placeholder="搜索任务、管理员" aria-label="搜索盘点任务" style="width: 188px" /><button v-if="can('asset:stocktake:create')" class="btn primary" type="button" @click="openCreate">新建盘点</button></div>
      </div>
      <div v-loading="state.loading" class="table-wrap">
        <table v-resizable-columns="'assets:stocktake'">
          <thead><tr><th>任务编号</th><th>盘点任务</th><th>类型</th><th>范围</th><th>管理员 / 审核人</th><th>进度</th><th>差异 / 异常</th><th>计划时间</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="item in filteredRows" :key="item.id">
              <td class="mono">{{ item.id }}</td>
              <td><strong>{{ item.name }}</strong><div class="panel-subtitle">{{ item.total || 0 }} 项资产</div></td>
              <td>{{ item.type === 'EMPLOYEE' ? '员工盘点' : '普通盘点' }}</td>
              <td>{{ item.scopeSummary || scopeLabel(item.scope) }}</td>
              <td>{{ item.manager || item.owner || '-' }}<div class="panel-subtitle">审核：{{ item.reviewer || '-' }}</div></td>
              <td><span class="tag" :class="item.progress === '已归档' ? 'success' : item.progress === '待审核' ? 'warning' : 'blue'">{{ labelProgress(item.progress) }}</span><div class="panel-subtitle">{{ item.checked || 0 }}/{{ item.total || 0 }} · {{ item.total ? Math.round(Number(item.checked || 0) * 100 / Number(item.total)) : 0 }}%</div></td>
              <td>{{ item.diff || 0 }} / {{ item.exceptions || 0 }}</td>
              <td>{{ item.plannedStart || item.date || '-' }}<span v-if="item.plannedEnd"> 至 {{ item.plannedEnd }}</span></td>
              <td><button class="btn" type="button" @click="openDetail(item)">查看明细</button> <button v-if="item.progress === '待盈亏处理'" class="btn" type="button" @click="openDetail(item, 'settlement')">盈亏处理</button> <button v-if="can('asset:stocktake:update') && isEditable(item.progress)" class="btn stocktake-withdraw-btn" type="button" @click="withdraw(item)">撤回</button></td>
            </tr>
            <tr v-if="!filteredRows.length" class="empty-row"><td colspan="9">当前筛选条件下没有盘点任务。</td></tr>
          </tbody>
        </table>
      </div>
    </section>

    <el-drawer :model-value="Boolean(detail)" size="min(1080px, 96vw)" append-to-body @close="detailId = ''">
      <template #header><div><span class="eyebrow">{{ isEmployeeWorkspace ? '员工自助盘点' : '盘点明细' }}</span><h2>{{ detail?.name }}</h2><div class="panel-subtitle">{{ detail?.scopeSummary || scopeLabel(detail?.scope) }} · {{ detail?.manager || detail?.owner }}</div></div></template>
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
            <button v-if="isEmployeeWorkspace && isEditable(detail.progress) && !detail.employeeSubmission" class="btn primary" type="button" @click="submitEmployeeResult">提交盘点结果</button>
            <span v-if="isEmployeeWorkspace && detail.employeeSubmission" class="tag success">已提交</span>
            <button v-if="can('asset:stocktake:update') && isEditable(detail.progress)" class="btn primary" type="button" @click="complete">整单完成</button>
            <button v-if="can('asset:stocktake:update') && detail.progress === '待盈亏处理'" class="btn danger" type="button" @click="settle">进入盈亏处理</button>
          </div>
        </div>
        <nav v-if="!isEmployeeWorkspace" class="stocktake-detail-tabs" aria-label="盘点详情视图"><button type="button" :class="{ active: detailTab === 'items' }" @click="detailTab = 'items'">盘点资产清单</button><button v-if="detail.type === 'EMPLOYEE'" type="button" :class="{ active: detailTab === 'employees' }" @click="detailTab = 'employees'">使用人盘点情况</button><button type="button" :class="{ active: detailTab === 'exceptions' }" @click="detailTab = 'exceptions'">异常处理<span v-if="detail.exceptions">{{ detail.exceptions }}</span></button><button v-if="detail.progress === '待盈亏处理' || detail.settlementStatus === 'APPLIED'" type="button" :class="{ active: detailTab === 'settlement' }" @click="detailTab = 'settlement'">盈亏处理</button></nav>
        <div v-if="detailTab === 'items' || isEmployeeWorkspace" class="table-wrap stocktake-items">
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
      <el-steps :active="createStep - 1" simple class="stocktake-create-steps"><el-step title="盘点单设置" /><el-step title="员工盘点信息设置" /></el-steps>
      <template v-if="createStep === 1">
        <section class="stocktake-form-section"><h3>基础信息</h3><el-form label-position="top" class="form-grid business-form"><el-form-item label="盘点名称" required><el-input v-model="createForm.name" maxlength="128" placeholder="请输入盘点名称" /></el-form-item><el-form-item label="盘点类型"><el-radio-group v-model="createForm.type"><el-radio-button label="NORMAL">普通盘点</el-radio-button><el-radio-button label="EMPLOYEE">员工盘点</el-radio-button></el-radio-group></el-form-item><el-form-item label="盘点管理员" required><el-autocomplete v-model="createForm.manager" clearable :fetch-suggestions="findPeople" :trigger-on-focus="false" placeholder="搜索姓名、工号、邮箱或手机号" @input="clearManager" @select="selectManager"><template #default="{ item }"><div class="standard-person-option"><strong>{{ item.name }}</strong><span>{{ item.account }} · {{ item.department }}</span></div></template></el-autocomplete></el-form-item><el-form-item label="审核人" required><el-autocomplete v-model="createForm.reviewer" clearable :fetch-suggestions="findPeople" :trigger-on-focus="false" placeholder="搜索姓名、工号、邮箱或手机号" @input="clearReviewer" @select="selectReviewer"><template #default="{ item }"><div class="standard-person-option"><strong>{{ item.name }}</strong><span>{{ item.account }} · {{ item.department }}</span></div></template></el-autocomplete></el-form-item><el-form-item label="计划开始"><el-date-picker v-model="createForm.plannedStart" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item><el-form-item label="计划结束"><el-date-picker v-model="createForm.plannedEnd" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item></el-form></section>
        <section class="stocktake-form-section"><div class="stocktake-section-heading"><h3>盘点范围</h3><span>多个条件同时设置时，取全部条件的交集</span></div><el-form label-position="top" class="form-grid business-form"><el-form-item label="使用公司"><el-select v-model="createForm.scope.companies" multiple filterable style="width: 100%"><el-option v-for="option in companies" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="部门"><el-select v-model="createForm.scope.departments" multiple filterable style="width: 100%"><el-option v-for="option in departments" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="所属/承租公司"><el-select v-model="createForm.scope.ownerCompanies" multiple filterable style="width: 100%"><el-option v-for="option in ownerCompanies" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产分类"><el-select v-model="createForm.scope.categories" multiple filterable style="width: 100%"><el-option v-for="option in categories" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="所在位置"><el-select v-model="createForm.scope.locations" multiple filterable style="width: 100%"><el-option v-for="option in locations" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="管理员"><el-select v-model="createForm.scope.administrators" multiple filterable style="width: 100%"><el-option v-for="option in administrators" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="使用人"><el-select v-model="createForm.scope.users" multiple filterable style="width: 100%"><el-option v-for="option in users" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="购置方式"><el-select v-model="createForm.scope.purchaseMethods" multiple style="width: 100%"><el-option v-for="option in purchaseMethods" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="资产状态"><el-select v-model="createForm.scope.statuses" multiple style="width: 100%"><el-option v-for="option in statuses" :key="option" :label="option" :value="option" /></el-select></el-form-item><el-form-item label="购置日期"><div class="date-range"><el-date-picker v-model="createForm.scope.purchaseStart" value-format="YYYY-MM-DD" /><span>至</span><el-date-picker v-model="createForm.scope.purchaseEnd" value-format="YYYY-MM-DD" /></div></el-form-item></el-form><div class="stocktake-scope-preview"><span>已设置 {{ scopeFilterCount }} 个范围条件</span><strong>预计纳入 {{ scopePreviewCount }} 项当前可见资产</strong></div></section>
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
