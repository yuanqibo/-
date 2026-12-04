<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { Close, Delete, FullScreen, Plus, Search } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import SignaturePad from '../../../shared/components/SignaturePad.vue'
import { usePortalSession } from '../../../core/auth/portal-session'
import { fetchSelfServiceAssets, searchDirectoryPeople } from '../../assets/api/assets.api'
import { useAssets } from '../../assets/composables/useAssets'
import { extractScannedAssetCode, matchesAssetScan } from '../../assets/composables/assetScan'
import type { ApprovalRecord } from '../types/approval'
import { displayAssetCode, displayAssetStatus, type AssetRecord, type CatalogNode, type DirectoryPerson } from '../../assets/types/assets'
import { operatorAssignmentWarning, summarizeOperatorAssignment } from '../../assets/utils/operatorAssignment'
import { fetchRequestOperators, type RequestOperator } from '../api/approvals.api'
import { useApprovals } from '../composables/useApprovals'
import { matchesPinyinSearch } from '../../../shared/search/pinyin-search'
import { FeishuScanConfigurationError, FeishuScanUnavailableError, isFeishuScanCancelled, scanWithFeishu } from '../../assets/composables/feishuScan'
import { useHistoryOverlay } from '../../../shared/useHistoryOverlay'

type ReceiverSuggestion = DirectoryPerson & { value: string }
type DeviceRequestItem = { name: string; specification: string; quantity: number }
type EmployeeCategoryTreeNode = {
  category: string
  label: string
  categoryValues: string[]
  children?: EmployeeCategoryTreeNode[]
}
type MobileFieldPicker = 'location' | 'operator' | 'date' | 'expectedDate' | 'receiver'

const currentLocalDate = (): string => {
  const now = new Date()
  const localTime = new Date(now.getTime() - now.getTimezoneOffset() * 60_000)
  return localTime.toISOString().slice(0, 10)
}

const props = withDefaults(defineProps<{
  modelValue: boolean
  type?: string
  preselectedAssetId?: string
  mobile?: boolean
  mobileTitle?: string
  managerReturn?: boolean
  managerGiveBack?: boolean
  managerHandover?: boolean
  assetPickerOpen?: boolean
}>(), { type: '资产领用', preselectedAssetId: '', mobile: false, mobileTitle: '', managerReturn: false, managerGiveBack: false, managerHandover: false, assetPickerOpen: false })
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'update:asset-picker-open': [value: boolean]
  submitted: [item: ApprovalRecord]
}>()

const { assets, store, loadAssets, loadBusiness, loadStore } = useAssets()
const { create } = useApprovals()
const { user } = usePortalSession()
const submitting = ref(false)
const assetQuery = ref('')
const selectedCategory = ref('')
const receiverQuery = ref('')
const mobileReceiverOptions = ref<ReceiverSuggestion[]>([])
const mobileReceiverLoading = ref(false)
const mobileReceiverError = ref(false)
let mobileReceiverSearchVersion = 0
const requestSignatureOpen = ref(false)
useHistoryOverlay({
  key: 'asset-request-signature',
  enabled: () => !props.mobile,
  isOpen: () => requestSignatureOpen.value,
  close: () => { requestSignatureOpen.value = false }
})
const mobileScanBusy = ref(false)
const requestSignatureImage = ref('')
const requestOperators = ref<RequestOperator[]>([])
const requestOperatorsLoading = ref(false)
const requestOperatorsError = ref(false)
const selfServiceAssets = ref<AssetRecord[]>([])
const selfServiceAssetsLoaded = ref(false)
const selfServiceAssetsError = ref('')
const mobileFieldPicker = ref<MobileFieldPicker | null>(null)
const mobilePickerValue = ref('')
const form = reactive({
  type: '资产领用',
  assetIds: [] as string[],
  operatorSubject: '',
  location: '',
  date: currentLocalDate(),
  expectedReturnDate: '',
  receiverSubject: '',
  receiverName: '',
  receiverCompany: '',
  receiverDepartment: '',
  reason: '',
  deviceItems: [{ name: '', specification: '', quantity: 1 }] as DeviceRequestItem[]
})

const isHandover = computed(() => form.type === '资产交接')
const isSelfReturn = computed(() => form.type === '资产退还')
const isSelfGiveBack = computed(() => form.type === '资产归还')
const isSelfReceive = computed(() => form.type === '资产领用')
const isSelfBorrow = computed(() => form.type === '资产借用')
const isDeviceRequest = computed(() => form.type === '办公设备申领')
const isAvailableSelfService = computed(() => isSelfReceive.value || isSelfBorrow.value)
const requestSettingKey = computed(() => ({
  '资产领用': 'receiveAsset',
  '资产借用': 'borrowAsset',
  '资产归还': 'giveBackAsset',
  '资产退还': 'returnAsset',
  '资产交接': 'handoverAsset',
  '办公设备申领': 'deviceRequest'
}[form.type] || ''))
const requestPolicy = computed<Record<string, unknown>>(() => {
  const settings = store.value.assetPortalSelfServiceSettingsV9
  if (!settings || !requestSettingKey.value) return {}
  const value = settings[requestSettingKey.value]
  return value && typeof value === 'object' ? value as Record<string, unknown> : {}
})
const requestEnabled = computed(() => requestPolicy.value.enabled === true)
const remarkRequired = computed(() => requestPolicy.value.remarkRequired === true)
const remarkPlaceholder = computed(() => String(requestPolicy.value.remarkPrompt || '').trim()
  || (isDeviceRequest.value ? '请补充使用场景或申领原因' : isHandover.value ? '请输入交接备注' : isSelfReturn.value ? '请输入退库备注' : isSelfGiveBack.value ? '请输入归还备注' : isSelfBorrow.value ? '请输入借用备注' : '请输入领用备注'))
const allowMultipleDeviceItems = computed(() => requestPolicy.value.allowEmployeeAddDevice === true)
const requestSignatureKey = computed(() => ({
  '资产领用': 'selfReceiveAsset',
  '资产借用': 'selfBorrowAsset',
  '资产归还': 'selfGiveBackAsset',
  '资产交接': 'selfHandoverAsset'
}[form.type] || ''))
const requestSignaturePolicy = computed<Record<string, unknown>>(() => {
  const settings = store.value.assetPortalSelfServiceSettingsV9?.signSettings
  if (!settings || typeof settings !== 'object' || !requestSignatureKey.value) return {}
  const value = (settings as Record<string, unknown>)[requestSignatureKey.value]
  return value && typeof value === 'object' ? value as Record<string, unknown> : {}
})
const requestNoticeEnabled = computed(() => requestSignaturePolicy.value.noticeEnabled === true)
const requestSignatureRequired = computed(() => {
  const timings = requestSignaturePolicy.value.timings
  if (!timings || typeof timings !== 'object') return false
  const timingKey = isSelfGiveBack.value ? 'return' : isSelfReceive.value || isSelfBorrow.value ? 'start' : ''
  return Boolean(timingKey && (timings as Record<string, unknown>)[timingKey])
})
const requestSignatureNotice = computed(() => requestNoticeEnabled.value
  ? String(requestSignaturePolicy.value.noticeContent || '') : '')
const requestConfirmationRequired = computed(() => requestSignatureRequired.value || requestNoticeEnabled.value)
const requestConfirmationTitle = computed(() => requestSignatureRequired.value ? '申请签字确认' : '申请须知')
const requestConfirmed = ref(false)
const usesAssetPicker = computed(() => isHandover.value || isSelfReturn.value || isSelfGiveBack.value || isAvailableSelfService.value)
const isMobileAssetRequest = computed(() => props.mobile && usesAssetPicker.value)
const flattenLocations = (nodes: CatalogNode[]): string[] => nodes.flatMap((node) => {
  if (node.enabled === false) return []
  return [node.name, ...flattenLocations(node.children || [])]
})
const locationOptions = computed(() => Array.from(new Set([
  ...flattenLocations(store.value.assetLocationTree || []),
  ...assets.value.map((item) => item.location),
  ...selfServiceAssets.value.map((item) => item.location)
].map((item) => String(item || '').trim()).filter(Boolean))))
type LocationTreeOption = { value: string; label: string; children?: LocationTreeOption[] }
const buildLocationTree = (nodes: CatalogNode[]): LocationTreeOption[] => nodes
  .filter((node) => node.enabled !== false)
  .map((node) => {
    const children = buildLocationTree(node.children || [])
    return {
      value: node.name,
      label: node.name,
      ...(children.length ? { children } : {})
    }
  })
const locationTreeOptions = computed(() => buildLocationTree(store.value.assetLocationTree || []))
const requestOperatorPlaceholder = computed(() => requestOperatorsLoading.value
  ? '正在加载经办人'
  : requestOperatorsError.value
    ? '经办人加载失败'
    : requestOperators.value.length ? '请选择经办人' : '暂未配置经办人')
const lockedOperatorPlaceholder = computed(() => requestOperatorsLoading.value
  ? '正在加载经办人'
  : requestOperatorsError.value
    ? '经办人加载失败'
    : form.assetIds.length ? '所选资产未匹配到默认经办人' : '选择资产后自动带出')
const availableCategories = computed(() => {
  return selfServiceAssetsLoaded.value
    ? [...new Set(selfServiceAssets.value.map((item) => item.category).filter(Boolean))]
    : []
})
const configuredCategories = computed(() => {
  const categories = requestPolicy.value.categories
  return Array.isArray(categories)
    ? new Set(categories.map((item) => String(item).trim()).filter(Boolean))
    : null
})
const buildEmployeeCategoryTree = (nodes: CatalogNode[], available: Set<string>): EmployeeCategoryTreeNode[] => nodes.flatMap((node) => {
  const category = String(node.name || '').trim()
  if (!category) return []
  const children = buildEmployeeCategoryTree(node.children || [], available)
  if (!available.has(category) && !children.length) return []
  const categoryValues = [category, ...children.flatMap((child) => child.categoryValues)]
  return [{ category, label: category, categoryValues, ...(children.length ? { children } : {}) }]
})
const employeeCategoryTree = computed(() => buildEmployeeCategoryTree(
  store.value.assetCategoryTree || [], new Set(availableCategories.value)
))
const findEmployeeCategoryNode = (nodes: EmployeeCategoryTreeNode[], category: string): EmployeeCategoryTreeNode | undefined => {
  for (const node of nodes) {
    if (node.category === category) return node
    const child = findEmployeeCategoryNode(node.children || [], category)
    if (child) return child
  }
  return undefined
}
const selectedCategoryValues = computed(() => {
  if (!selectedCategory.value) return new Set<string>()
  const selected = findEmployeeCategoryNode(employeeCategoryTree.value, selectedCategory.value)
  if (selected?.children?.length) return new Set<string>()
  return new Set(selected?.categoryValues || [selectedCategory.value])
})
const selectedCategoryIsParent = computed(() => Boolean(selectedCategory.value
  && findEmployeeCategoryNode(employeeCategoryTree.value, selectedCategory.value)?.children?.length))
const selectEmployeeCategory = (node: EmployeeCategoryTreeNode): void => { selectedCategory.value = node.category }
const isAvailableAssetStatus = (value: unknown): boolean => ['空闲', '闲置'].includes(String(value || '').trim())
const belongsToCurrentEmployee = (item: AssetRecord): boolean => {
  const assetSubject = String(item.ownerSubject || '').trim()
  const userSubject = String(user.value?.externalSubject || '').trim()
  if (assetSubject) return Boolean(userSubject && [userSubject, userSubject.replace(/^ecp:/, '')].includes(assetSubject))
  return Boolean(item.owner && item.owner === user.value?.name)
}
const requestAssets = computed(() => assets.value.filter((item) => {
  if (isAvailableSelfService.value) {
    return selfServiceAssets.value.some((candidate) => candidate.id === item.id)
      && item.status === '空闲'
  }
  if (isSelfGiveBack.value) return displayAssetStatus(item) === '借用'
    && (props.managerGiveBack || belongsToCurrentEmployee(item))
  if (isSelfReturn.value) return displayAssetStatus(item) === '领用' && (props.managerReturn || belongsToCurrentEmployee(item))
  if (isHandover.value) return ['领用', '借用'].includes(displayAssetStatus(item))
    && (props.managerHandover || belongsToCurrentEmployee(item))
  return isAvailableAssetStatus(item.status)
}))
const filteredRequestAssets = computed(() => {
  const query = assetQuery.value.trim().toLowerCase()
  return requestAssets.value.filter((item) => {
    const configuredCategoryMatch = !isAvailableSelfService.value || !configuredCategories.value?.size
      || configuredCategories.value.has(item.category.trim())
    const categoryMatch = !isAvailableSelfService.value
      || (selectedCategory.value
        ? selectedCategoryValues.value.has(item.category.trim()) || selectedCategoryIsParent.value && configuredCategoryMatch
        : configuredCategoryMatch)
    const keywordMatch = !query
      || matchesPinyinSearch([displayAssetCode(item), item.id, item.name, item.brand, item.model, item.sn, item.assetTag], assetQuery.value)
      || matchesAssetScan(item, assetQuery.value)
    return categoryMatch && keywordMatch
  })
})
const mobilePickerAssets = computed(() => {
  const query = assetQuery.value.trim()
  const eligibleAssets = isAvailableSelfService.value
    ? selfServiceAssets.value.filter((item) => item.status === '空闲')
    : requestAssets.value
  return eligibleAssets.filter((item) => !query
    || matchesPinyinSearch([displayAssetCode(item), item.id, item.name, item.brand, item.model, item.sn, item.assetTag], query)
    || matchesAssetScan(item, query))
})
const mobileEligibleAssetCount = computed(() => isAvailableSelfService.value
  ? selfServiceAssets.value.filter((item) => item.status === '空闲').length
  : requestAssets.value.length)
const mobileApplicantLabel = computed(() => isHandover.value
  ? '交接人'
  : isSelfReturn.value
    ? '退库人'
    : isSelfGiveBack.value
      ? '归还人'
      : isSelfBorrow.value
        ? '借用人'
        : '领用人')
const mobileLocationLabel = computed(() => isHandover.value
  ? '接收位置'
  : isSelfReturn.value
    ? '退库后位置'
    : isSelfGiveBack.value
      ? '归还后位置'
      : '所在位置')
const mobileDateLabel = computed(() => isHandover.value
  ? '交接日期'
  : isSelfReturn.value
    ? '退库日期'
    : isSelfGiveBack.value
      ? '归还日期'
      : isSelfBorrow.value
        ? '借用日期'
        : '领用日期')
const mobileAssetsEmptyMessage = computed(() => {
  if (assetQuery.value.trim()) return '未找到匹配资产'
  if (isSelfReceive.value) return '当前没有可领用的空闲资产'
  if (isSelfBorrow.value) return '当前没有可借用的空闲资产'
  if (isSelfReturn.value) return '没有可退还的本人领用资产'
  if (isSelfGiveBack.value) return props.managerGiveBack ? '当前没有可归还的借用资产' : '没有可归还的本人借用资产'
  return props.managerHandover ? '当前没有可交接的领用或借用资产' : '没有可交接的本人资产'
})
const mobileAssetListTitle = computed(() => isHandover.value ? '可交接资产' : '资产列表')
const mobileAssetPickerTitle = computed(() => isHandover.value ? '选择可交接资产' : '选择资产')
const mobileRequestTitle = computed(() => props.assetPickerOpen
  ? mobileAssetPickerTitle.value
  : props.mobileTitle.trim()
    || (isHandover.value
    ? '资产交接'
    : isSelfReturn.value
      ? '资产退还'
      : isSelfGiveBack.value
        ? '资产归还'
        : isSelfBorrow.value
          ? '资产借用'
          : '资产领用'))
const mobilePickerTitle = computed(() => ({
  location: '选择所在位置',
  operator: '选择经办人',
  date: `选择${mobileDateLabel.value}`,
  expectedDate: '选择预计归还日期',
  receiver: '选择接收人'
}[mobileFieldPicker.value as MobileFieldPicker] || '选择'))
const mobilePickerOptions = computed(() => {
  if (mobileFieldPicker.value === 'location') return locationOptions.value
  if (mobileFieldPicker.value === 'operator') return requestOperators.value.map((item) => item.subject)
  return []
})
const mobileOperatorName = computed(() => requestOperators.value.find((item) => item.subject === form.operatorSubject)?.name || '')
const selectedAssets = computed(() => form.assetIds
  .map((id) => assets.value.find((item) => item.id === id) || selfServiceAssets.value.find((item) => item.id === id))
  .filter((item): item is AssetRecord => Boolean(item)))
// Employee self-service locks the operator to the category default. A manager
// creating a return/give-back/handover order acts on their own behalf, so the
// dialog starts from the signed-in user and keeps the operator selectable.
const isManagerFlow = computed(() => Boolean(props.managerReturn || props.managerGiveBack || props.managerHandover))
const usesCategoryOperatorDefault = computed(() => !isManagerFlow.value
  && (isHandover.value || isSelfReturn.value || isSelfGiveBack.value || isSelfBorrow.value))
const operatorAssignment = computed(() => summarizeOperatorAssignment(
  store.value.assetCategoryTree || [],
  usesCategoryOperatorDefault.value ? selectedAssets.value.map((item) => item.category) : [],
  requestOperators.value
))
const operatorSplitRequired = computed(() => operatorAssignment.value.groups.length > 1)
const operatorAssignmentHint = computed(() => {
  if (!usesCategoryOperatorDefault.value) return ''
  const warning = operatorAssignmentWarning(operatorAssignment.value)
  return warning.replace('请手动确认本次经办人。', '请联系系统管理员处理。')
})
const autoOperator = computed(() => {
  const summary = operatorAssignment.value
  if (summary.groups.length !== 1 || summary.unmappedCategories.length || !summary.groups[0].operator) return null
  return summary.groups[0].operator
})
const operatorAuto = ref(false)
const operatorManuallySelected = ref(false)
let operatorAutoSubject = ''
const applyAutoOperator = (force = false): void => {
  if (!usesCategoryOperatorDefault.value) {
    operatorAuto.value = false
    operatorAutoSubject = ''
    if (isManagerFlow.value && !form.operatorSubject) {
      const me = requestOperators.value.find((operator) => operator.name === user.value?.name)
      form.operatorSubject = me?.subject || requestOperators.value[0]?.subject || ''
    }
    return
  }
  if (operatorSplitRequired.value) {
    form.operatorSubject = ''
    operatorAuto.value = false
    operatorAutoSubject = ''
    return
  }
  if (operatorAssignment.value.unmappedCategories.length && !operatorManuallySelected.value) {
    form.operatorSubject = ''
    operatorAuto.value = false
    operatorAutoSubject = ''
    return
  }
  if (operatorManuallySelected.value && !force) return
  const matched = autoOperator.value
  if (matched) {
    if (!operatorManuallySelected.value || force || !form.operatorSubject || form.operatorSubject === operatorAutoSubject || operatorAuto.value) {
      form.operatorSubject = matched.subject
      operatorAutoSubject = matched.subject
      operatorAuto.value = true
    }
    return
  }
  if (operatorAuto.value) {
    form.operatorSubject = ''
    operatorAuto.value = false
    operatorAutoSubject = ''
  }
}
watch([
  () => form.type,
  () => form.assetIds.join('|'),
  () => requestOperators.value.map((item) => item.subject).join('|')
], () => applyAutoOperator())

const close = (): void => emit('update:modelValue', false)
const openMobileFieldPicker = (field: MobileFieldPicker): void => {
  mobileFieldPicker.value = field
  if (field === 'receiver') {
    receiverQuery.value = form.receiverName
    void loadMobileReceivers(receiverQuery.value)
    return
  }
  mobilePickerValue.value = field === 'location'
    ? form.location
    : field === 'operator'
      ? form.operatorSubject
      : field === 'expectedDate'
        ? form.expectedReturnDate
        : form.date
}
const closeMobileFieldPicker = (): void => {
  mobileFieldPicker.value = null
  mobilePickerValue.value = ''
}
const mobilePickerOptionLabel = (value: string): string => {
  if (mobileFieldPicker.value !== 'operator') return value
  return requestOperators.value.find((item) => item.subject === value)?.name || value
}
const confirmMobileFieldPicker = (): void => {
  const field = mobileFieldPicker.value
  if (!field) return
  if (field === 'location') form.location = mobilePickerValue.value
  if (field === 'operator') {
    if (usesCategoryOperatorDefault.value) { closeMobileFieldPicker(); return }
    form.operatorSubject = mobilePickerValue.value
  }
  if (field === 'date') form.date = mobilePickerValue.value
  if (field === 'expectedDate') form.expectedReturnDate = mobilePickerValue.value
  closeMobileFieldPicker()
}
const selectMobileFieldPickerOption = (value: string): void => {
  mobilePickerValue.value = value
  confirmMobileFieldPicker()
}
const clearReceiver = (): void => {
  form.receiverSubject = ''
  form.receiverName = ''
  form.receiverCompany = ''
  form.receiverDepartment = ''
  receiverQuery.value = ''
  mobileReceiverOptions.value = []
  mobileReceiverError.value = false
  requestSignatureOpen.value = false
  requestSignatureImage.value = ''
}
const loadRequestOperators = async (): Promise<void> => {
  requestOperatorsLoading.value = true
  requestOperatorsError.value = false
  try {
    requestOperators.value = await fetchRequestOperators()
  } catch (error) {
    requestOperators.value = []
    requestOperatorsError.value = true
    console.error('[asset-portal] Unable to load ECP request operators', error)
  } finally {
    requestOperatorsLoading.value = false
  }
}
const prepare = async (): Promise<void> => {
  Object.assign(form, {
    type: props.type,
    assetIds: props.preselectedAssetId ? [props.preselectedAssetId] : [],
    operatorSubject: '',
    location: '',
    date: currentLocalDate(),
    expectedReturnDate: '',
    receiverSubject: '',
    receiverName: '',
    receiverCompany: '',
    receiverDepartment: '',
    reason: '',
    deviceItems: [{ name: '', specification: '', quantity: 1 }]
  })
  assetQuery.value = ''
  selectedCategory.value = ''
  receiverQuery.value = ''
  mobileReceiverOptions.value = []
  mobileReceiverError.value = false
  mobileReceiverSearchVersion += 1
  requestConfirmed.value = false
  requestSignatureImage.value = ''
  operatorManuallySelected.value = false
  operatorAuto.value = false
  operatorAutoSubject = ''
  selfServiceAssets.value = []
  selfServiceAssetsLoaded.value = false
  selfServiceAssetsError.value = ''
  await Promise.all([loadAssets(), loadStore(), loadRequestOperators(),
    isAvailableSelfService.value
      ? fetchSelfServiceAssets(isSelfBorrow.value ? 'borrow' : 'receive').then((items) => {
        selfServiceAssets.value = items
        selfServiceAssetsLoaded.value = true
      }).catch((error) => {
        selfServiceAssets.value = []
        selfServiceAssetsLoaded.value = true
        selfServiceAssetsError.value = error instanceof Error ? error.message : '资产范围加载失败，请刷新后重试'
      })
      : Promise.resolve()])
  if (!requestEnabled.value) {
    ElMessage.warning('该员工自助功能已关闭')
    close()
    return
  }
  const selected = assets.value.find((item) => item.id === props.preselectedAssetId)
  if (props.preselectedAssetId && !requestAssets.value.some((item) => item.id === props.preselectedAssetId)) form.assetIds = []
  if (selected && locationOptions.value.includes(selected.location)) form.location = selected.location
  applyAutoOperator(true)
}
const searchReceivers = async (query: string): Promise<ReceiverSuggestion[]> => {
  const currentSubject = String(user.value?.externalSubject || '').trim()
  const currentSubjects = new Set([currentSubject, currentSubject.replace(/^ecp:/, '')].filter(Boolean))
  const matches = await searchDirectoryPeople(query)
  return matches
    .filter((person) => person.name !== user.value?.name && !currentSubjects.has(person.subject))
    .slice(0, 30)
    .map((person) => ({ ...person, value: person.name }))
}
const findReceivers = async (query: string, callback: (items: ReceiverSuggestion[]) => void): Promise<void> => {
  try {
    callback(await searchReceivers(query))
  } catch {
    callback([])
  }
}
const loadMobileReceivers = async (query: string): Promise<void> => {
  const version = ++mobileReceiverSearchVersion
  mobileReceiverLoading.value = true
  mobileReceiverError.value = false
  try {
    const options = await searchReceivers(query)
    if (version === mobileReceiverSearchVersion) mobileReceiverOptions.value = options
  } catch {
    if (version === mobileReceiverSearchVersion) {
      mobileReceiverOptions.value = []
      mobileReceiverError.value = true
    }
  } finally {
    if (version === mobileReceiverSearchVersion) mobileReceiverLoading.value = false
  }
}
const selectReceiver = (person: ReceiverSuggestion): void => {
  form.receiverSubject = person.subject
  form.receiverName = person.name
  form.receiverCompany = person.company
  form.receiverDepartment = person.department
  receiverQuery.value = person.name
}
const selectMobileReceiver = (person: ReceiverSuggestion): void => {
  selectReceiver(person)
  closeMobileFieldPicker()
}
const onReceiverInput = (value: string): void => {
  receiverQuery.value = value
  if (form.receiverSubject && value !== form.receiverName) {
    form.receiverSubject = ''
    form.receiverName = ''
    form.receiverCompany = ''
    form.receiverDepartment = ''
  }
}
const onMobileReceiverInput = (): void => {
  onReceiverInput(receiverQuery.value)
  void loadMobileReceivers(receiverQuery.value)
}
const setAssetSelected = (id: string, selected: boolean): void => {
  if (selected && !form.assetIds.includes(id)) form.assetIds.push(id)
  if (!selected) form.assetIds = form.assetIds.filter((item) => item !== id)
}
const selectAssetFromSearch = (): void => {
  const code = extractScannedAssetCode(assetQuery.value).toLowerCase()
  if (!code) return
  const source = isMobileAssetRequest.value ? mobilePickerAssets.value : requestAssets.value
  const matches = source.filter((asset) => matchesAssetScan(asset, assetQuery.value))
  if (matches.length > 1) { ElMessage.warning('扫码内容匹配多项资产，请检查资产编码'); return }
  const item = matches[0]
  if (!item) return
  selectedCategory.value = item.category
  setAssetSelected(item.id, true)
  assetQuery.value = ''
  ElMessage.success(`已选择资产 ${displayAssetCode(item)}`)
}
const scanMobileAsset = async (): Promise<void> => {
  if (mobileScanBusy.value) return
  mobileScanBusy.value = true
  try {
    const value = await scanWithFeishu()
    if (!value) {
      ElMessage.info('飞书没有返回扫码内容')
      return
    }
    assetQuery.value = value
    selectAssetFromSearch()
  } catch (error) {
    if (error instanceof FeishuScanUnavailableError) ElMessage.warning('请在飞书客户端中使用扫一扫')
    else if (error instanceof FeishuScanConfigurationError) ElMessage.warning('飞书扫码服务未配置完成，请联系管理员')
    else if (!isFeishuScanCancelled(error)) ElMessage.warning('扫码失败，请重试')
  } finally {
    mobileScanBusy.value = false
  }
}
const assetModel = (item: AssetRecord): string => [item.brand, item.model].filter(Boolean).join(' ') || '-'
const assetMeta = (item: AssetRecord): string => isSelfGiveBack.value
  ? `序列号：${item.sn || '-'}　借用日期：${item.borrowDate || '-'}　预计归还日期：${item.expectedReturnDate || '-'}`
  : `序列号：${item.sn || '-'}　位置：${item.location || '-'}　品牌/型号：${assetModel(item)}`
const addDeviceItem = (): void => {
  if (!allowMultipleDeviceItems.value || form.deviceItems.length >= 20) return
  form.deviceItems.push({ name: '', specification: '', quantity: 1 })
}
const removeDeviceItem = (index: number): void => {
  if (form.deviceItems.length <= 1) return
  form.deviceItems.splice(index, 1)
}

const submit = async (): Promise<void> => {
  // The mobile receiving date is set from the current local date, not user input.
  if (props.mobile && isSelfReceive.value) form.date = currentLocalDate()
  if (!requestEnabled.value) { ElMessage.warning('该员工自助功能已关闭'); close(); return }
  if (requestOperatorsLoading.value) { ElMessage.warning('经办人正在加载，请稍候'); return }
  if (!requestOperators.value.length) { ElMessage.warning('未获取到已授权的资产管理员，请联系系统管理员'); return }
  if (usesCategoryOperatorDefault.value && operatorSplitRequired.value) { ElMessage.warning(operatorAssignmentHint.value); return }
  if (!usesCategoryOperatorDefault.value && !form.operatorSubject) form.operatorSubject = requestOperators.value[0]?.subject || ''
  if (usesCategoryOperatorDefault.value && !form.assetIds.length) { ElMessage.warning('请至少选择一项资产'); return }
  if (!form.operatorSubject) {
    ElMessage.warning(usesCategoryOperatorDefault.value ? '所选资产未匹配到默认经办人，请联系系统管理员' : '请选择经办人')
    return
  }
  if (!isDeviceRequest.value && !form.assetIds.length) { ElMessage.warning('请至少选择一项资产'); return }
  if (!isDeviceRequest.value && !form.location.trim()) { ElMessage.warning(isHandover.value ? '请选择接收位置' : isSelfReturn.value ? '请选择退库后位置' : isSelfGiveBack.value ? '请选择归还后位置' : isSelfBorrow.value ? '请选择借用后位置' : '请选择领用后位置'); return }
  if (form.type === '资产借用' && !form.expectedReturnDate) { ElMessage.warning('请选择预计归还日期'); return }
  if (isSelfBorrow.value && form.expectedReturnDate < form.date) { ElMessage.warning('预计归还日期不能早于借用日期'); return }
  if (isHandover.value && (!form.receiverSubject || !form.receiverName)) { ElMessage.warning('请从组织目录选择接收人'); return }
  if (remarkRequired.value && !form.reason.trim()) { ElMessage.warning('请填写备注'); return }
  if (isDeviceRequest.value) {
    if (!allowMultipleDeviceItems.value && form.deviceItems.length > 1) { ElMessage.warning('当前仅允许申领一项设备'); return }
    if (!form.deviceItems.length || form.deviceItems.some((item) => !item.name.trim() || item.quantity < 1 || item.quantity > 100)) {
      ElMessage.warning('请完整填写设备名称和数量')
      return
    }
  }
  if (requestConfirmationRequired.value && !requestConfirmed.value) {
    requestSignatureOpen.value = true
    return
  }
  const details: Record<string, unknown> = isDeviceRequest.value
    ? { deviceItems: form.deviceItems.map((item) => ({ name: item.name.trim(), specification: item.specification.trim(), quantity: item.quantity })), assetCount: form.deviceItems.length, requestDate: form.date, selfServiceRequest: true }
    : { assetIds: [...form.assetIds], assetCount: form.assetIds.length, selfServiceRequest: true }
  details.operatorSubject = form.operatorSubject
  if (!isDeviceRequest.value) {
    const fieldPrefix = form.type === '资产借用' ? 'borrow' : form.type === '资产归还' || form.type === '资产退还' ? 'return' : isHandover.value ? 'handover' : 'receive'
    details[`${fieldPrefix}Location`] = form.location
    details[`${fieldPrefix}Date`] = form.date
  }
  if (isSelfReceive.value) details.receiveType = '个人领用'
  if (form.expectedReturnDate) details.expectedReturnDate = form.expectedReturnDate
  if (requestSignatureImage.value) {
    details.signatureImage = requestSignatureImage.value
  }
  if (requestConfirmed.value && requestNoticeEnabled.value) {
    details.noticeAcknowledged = true
    details.signatureNotice = requestSignatureNotice.value
  }
  if (isHandover.value) Object.assign(details, {
    receiverSubject: form.receiverSubject,
    receiverName: form.receiverName,
    receiverCompany: form.receiverCompany,
    receiverDepartment: form.receiverDepartment,
    handoverType: '员工交接'
  })
  submitting.value = true
  try {
    const item = await create({
      type: form.type,
      applicant: user.value?.name || '',
      asset: isDeviceRequest.value
        ? form.deviceItems.map((item) => `${item.name.trim()} x${item.quantity}`).join('、')
    : selectedAssets.value.map((asset) => `${displayAssetCode(asset)} ${asset.name}`).join('、'),
      reason: form.reason,
      details
    })
    // The request may reserve the asset or move it into an approval status.
    // A non-forced load would return the already-cached catalog, and the
    // employee request ledger is cached separately in business data. Refresh
    // both before returning so the request appears without a page reload.
    await Promise.all([loadAssets(true), loadBusiness(true)])
    close()
    emit('submitted', item)
    const successMessage = isSelfReceive.value
      ? item.status === '已同意' ? '领用已生效' : '领用申请已提交，等待管理员审批'
      : isSelfBorrow.value
        ? item.status === '已同意' ? '借用已生效' : '借用申请已提交，等待管理员审批'
      : isDeviceRequest.value
        ? '办公设备申领已提交，等待管理员审批'
      : isSelfGiveBack.value
        ? '归还申请已提交，等待管理员审批'
      : isSelfReturn.value
        ? '退还申请已提交，等待管理员审批'
        : item.status === '已同意'
          ? '交接已生效'
          : item.status === '待审批'
            ? '交接申请已提交，等待管理员审批'
            : '资产申请已提交'
    ElMessage.success(successMessage)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '提交申请失败')
  } finally {
    submitting.value = false
  }
}

const confirmRequestSignature = (): void => {
  if (requestSignatureRequired.value && !requestSignatureImage.value) { ElMessage.warning('请先完成签字'); return }
  requestConfirmed.value = true
  requestSignatureOpen.value = false
  void submit()
}

watch(() => [props.modelValue, props.type, props.preselectedAssetId] as const, ([open]) => {
  if (open) void prepare()
}, { immediate: true })
</script>

<template>
  <template v-if="isMobileAssetRequest">
    <section v-if="modelValue" class="mobile-self-service-page" :class="{ 'mobile-self-service-page--picker': props.assetPickerOpen }" :aria-label="mobileRequestTitle">
      <template v-if="props.assetPickerOpen">
        <section class="mobile-request-asset-page" :aria-label="mobileAssetPickerTitle">
          <div class="mobile-request-asset-toolbar">
            <label class="mobile-request-asset-search"><el-icon><Search /></el-icon><input v-model="assetQuery" type="search" inputmode="search" autocomplete="off" placeholder="请输入关键词搜索" @keyup.enter="selectAssetFromSearch"></label>
            <button type="button" class="mobile-request-asset-scan" aria-label="飞书扫码选择资产" :disabled="mobileScanBusy" @click="scanMobileAsset"><el-icon><FullScreen /></el-icon></button>
          </div>
          <div class="mobile-request-asset-count">{{ isHandover ? '可交接资产' : '资产数量' }}：<strong>{{ mobilePickerAssets.length }}</strong></div>
          <div v-if="isAvailableSelfService && !selfServiceAssetsLoaded" class="mobile-request-asset-empty">正在加载可用资产</div>
          <div v-else-if="mobilePickerAssets.length" class="mobile-request-asset-list">
            <label v-for="item in mobilePickerAssets" :key="item.id" class="mobile-request-asset-card" :class="{ selected: form.assetIds.includes(item.id) }">
              <span class="mobile-request-asset-copy"><strong>资产编码：{{ displayAssetCode(item) }}</strong><span>资产名称：{{ item.name || '-' }}</span><span>资产分类：{{ item.category || '-' }}</span><span>设备序列号：{{ item.sn || '-' }}</span><span>品牌-型号：{{ assetModel(item) }}</span><span>所在位置：{{ item.location || '-' }}</span></span>
              <el-checkbox :model-value="form.assetIds.includes(item.id)" :aria-label="`选择资产 ${displayAssetCode(item)}`" @change="setAssetSelected(item.id, Boolean($event))" />
            </label>
          </div>
          <div v-else class="mobile-request-asset-empty">{{ selfServiceAssetsError || mobileAssetsEmptyMessage }}</div>
        </section>
        <footer class="mobile-self-service-footer mobile-self-service-picker-footer"><button type="button" class="mobile-self-service-confirm" @click="emit('update:asset-picker-open', false)">确定</button></footer>
      </template>
      <template v-else>
        <section class="mobile-self-service-form">
          <div class="mobile-self-service-row mobile-self-service-row-static">
            <span class="mobile-self-service-label">{{ mobileApplicantLabel }}</span>
            <strong class="mobile-self-service-value">{{ user?.name || '-' }}</strong>
          </div>
          <div class="mobile-self-service-row mobile-self-service-row-static">
            <span class="mobile-self-service-label">所属公司<em>*</em></span>
            <strong class="mobile-self-service-value">{{ user?.company || '-' }}</strong>
          </div>
          <div class="mobile-self-service-row mobile-self-service-row-static">
            <span class="mobile-self-service-label">所在部门</span>
            <strong class="mobile-self-service-value" :class="{ placeholder: !user?.department }">{{ user?.department || '未获取到部门' }}</strong>
          </div>
          <template v-if="isHandover">
            <button type="button" class="mobile-self-service-row" @click="openMobileFieldPicker('receiver')">
              <span class="mobile-self-service-label">接收人<em>*</em></span>
              <strong class="mobile-self-service-value" :class="{ placeholder: !form.receiverName }">{{ form.receiverName || '请选择' }}</strong>
              <span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span>
            </button>
            <div class="mobile-self-service-row mobile-self-service-row-static">
              <span class="mobile-self-service-label">接收公司</span>
              <strong class="mobile-self-service-value" :class="{ placeholder: !form.receiverCompany }">{{ form.receiverCompany || '选择接收人后自动带出' }}</strong>
            </div>
            <div class="mobile-self-service-row mobile-self-service-row-static">
              <span class="mobile-self-service-label">接收部门</span>
              <strong class="mobile-self-service-value" :class="{ placeholder: !form.receiverDepartment }">{{ form.receiverDepartment || '选择接收人后自动带出' }}</strong>
            </div>
          </template>
          <button type="button" class="mobile-self-service-row" @click="openMobileFieldPicker('location')">
            <span class="mobile-self-service-label">{{ mobileLocationLabel }}<em>*</em></span>
            <strong class="mobile-self-service-value" :class="{ placeholder: !form.location }">{{ form.location || '请选择' }}</strong>
            <span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span>
          </button>
          <div v-if="usesCategoryOperatorDefault" class="mobile-self-service-row mobile-self-service-row-static">
            <span class="mobile-self-service-label">经办人<em>*</em></span>
            <strong class="mobile-self-service-value" :class="{ placeholder: !mobileOperatorName, 'auto-selected': Boolean(mobileOperatorName) }">{{ mobileOperatorName || lockedOperatorPlaceholder }}</strong>
          </div>
          <button v-else type="button" class="mobile-self-service-row" @click="openMobileFieldPicker('operator')">
            <span class="mobile-self-service-label">经办人<em>*</em></span>
            <strong class="mobile-self-service-value" :class="{ placeholder: !mobileOperatorName, 'auto-selected': operatorAuto }">{{ mobileOperatorName || (requestOperatorsLoading ? '正在加载经办人' : '请选择') }}</strong>
            <span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span>
          </button>
          <p v-if="operatorAssignmentHint" class="mobile-self-service-warning" :class="{ 'is-blocking': operatorSplitRequired }">{{ operatorAssignmentHint }}</p>
          <div v-if="isSelfReceive" class="mobile-self-service-row mobile-self-service-row-static">
            <span class="mobile-self-service-label">{{ mobileDateLabel }}<em>*</em></span>
            <strong class="mobile-self-service-value">{{ form.date }}</strong>
          </div>
          <button v-else type="button" class="mobile-self-service-row" @click="openMobileFieldPicker('date')">
            <span class="mobile-self-service-label">{{ mobileDateLabel }}<em>*</em></span>
            <strong class="mobile-self-service-value">{{ form.date }}</strong>
            <span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span>
          </button>
          <button v-if="isSelfBorrow" type="button" class="mobile-self-service-row" @click="openMobileFieldPicker('expectedDate')">
            <span class="mobile-self-service-label">预计归还日期<em>*</em></span>
            <strong class="mobile-self-service-value" :class="{ placeholder: !form.expectedReturnDate }">{{ form.expectedReturnDate || '请选择' }}</strong>
            <span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span>
          </button>
          <label class="mobile-self-service-note">
            <span class="mobile-self-service-label">操作备注</span>
            <textarea v-model="form.reason" rows="2" maxlength="500" placeholder="请输入"></textarea>
          </label>
          <section class="mobile-request-selected-assets" :aria-label="mobileAssetListTitle">
            <div class="mobile-request-selected-assets-head"><strong>{{ mobileAssetListTitle }}</strong><button type="button" aria-label="添加资产" :disabled="!mobileEligibleAssetCount" @click="emit('update:asset-picker-open', true)"><el-icon><Plus /></el-icon></button></div>
            <div v-if="selectedAssets.length" class="mobile-request-selected-list">
              <article v-for="item in selectedAssets" :key="item.id" class="mobile-request-selected-card"><div><strong>{{ displayAssetCode(item) }}</strong><span>{{ item.name || '-' }}</span></div><button type="button" :aria-label="`移除资产 ${displayAssetCode(item)}`" @click="setAssetSelected(item.id, false)"><el-icon><Close /></el-icon></button></article>
            </div>
          </section>
        </section>
        <footer class="mobile-self-service-footer"><button type="button" class="mobile-self-service-delete" @click="close">删除</button><button type="button" class="mobile-self-service-confirm" :disabled="submitting || operatorSplitRequired" @click="submit">{{ submitting ? '提交中' : '确定' }}</button></footer>
      </template>
    </section>
  </template>
  <el-dialog
    v-else
    :model-value="modelValue"
    :title="mobile ? '' : form.type"
    :width="usesAssetPicker ? 'min(1080px, 96vw)' : 'min(820px, 94vw)'"
    append-to-body
    :show-close="!mobile"
    :class="['asset-request-dialog', { 'mobile-asset-request-dialog': mobile }]"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template v-if="usesAssetPicker">
      <el-form label-position="top" class="handover-request-form" :class="{ 'mobile-request-form': isMobileAssetRequest }">
        <div class="handover-request-fields">
          <template v-if="isHandover">
            <el-form-item label="接收人" required>
              <el-autocomplete
                v-model="receiverQuery"
                :fetch-suggestions="findReceivers"
                placeholder="搜索姓名、工号或邮箱"
                clearable
                aria-label="接收人"
                @input="onReceiverInput"
                @select="selectReceiver"
                @clear="clearReceiver"
              >
                <template #default="{ item }"><div class="handover-receiver-option"><strong>{{ item.name }}</strong><span>{{ [item.account, item.department].filter(Boolean).join(' · ') }}</span></div></template>
              </el-autocomplete>
            </el-form-item>
            <el-form-item label="接收公司"><el-input :model-value="form.receiverCompany" disabled placeholder="选择接收人后自动带出" /></el-form-item>
            <el-form-item label="接收部门"><el-input :model-value="form.receiverDepartment" disabled placeholder="选择接收人后自动带出" /></el-form-item>
            <el-form-item label="接收位置" required><el-tree-select v-model="form.location" :data="locationTreeOptions" filterable check-strictly :automatic-dropdown="false" :render-after-expand="false" :default-expanded-keys="[]" placeholder="选择接收位置" /></el-form-item>
            <el-form-item label="交接日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
            <el-form-item label="经办人" required><el-input v-if="usesCategoryOperatorDefault" :model-value="mobileOperatorName" disabled class="asset-operator-locked" :placeholder="lockedOperatorPlaceholder" /><el-select v-else v-model="form.operatorSubject" filterable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
          </template>
          <template v-else-if="isSelfReturn">
            <el-form-item label="退库人"><el-input :model-value="user?.name || ''" disabled /></el-form-item>
            <el-form-item label="所属公司"><el-input :model-value="user?.company || ''" disabled /></el-form-item>
            <el-form-item label="所在部门"><el-input :model-value="user?.department || ''" disabled /></el-form-item>
            <el-form-item label="退库后位置" required><el-tree-select v-model="form.location" :data="locationTreeOptions" filterable check-strictly :automatic-dropdown="false" :render-after-expand="false" :default-expanded-keys="[]" placeholder="选择退库后位置" /></el-form-item>
            <el-form-item label="经办人" required><el-input v-if="usesCategoryOperatorDefault" :model-value="mobileOperatorName" disabled class="asset-operator-locked" :placeholder="lockedOperatorPlaceholder" /><el-select v-else v-model="form.operatorSubject" filterable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
            <el-form-item label="退库日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
          </template>
          <template v-else-if="isSelfGiveBack">
            <el-form-item label="归还人"><el-input :model-value="user?.name || ''" disabled /></el-form-item>
            <el-form-item label="所属公司"><el-input :model-value="user?.company || ''" disabled /></el-form-item>
            <el-form-item label="所在部门"><el-input :model-value="user?.department || ''" disabled /></el-form-item>
            <el-form-item label="归还后位置" required><el-tree-select v-model="form.location" :data="locationTreeOptions" filterable check-strictly :automatic-dropdown="false" :render-after-expand="false" :default-expanded-keys="[]" placeholder="选择归还后位置" /></el-form-item>
            <el-form-item label="经办人" required><el-input v-if="usesCategoryOperatorDefault" :model-value="mobileOperatorName" disabled class="asset-operator-locked" :placeholder="lockedOperatorPlaceholder" /><el-select v-else v-model="form.operatorSubject" filterable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
            <el-form-item label="归还日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
          </template>
          <template v-else-if="isSelfBorrow">
            <el-form-item label="借用人"><el-input :model-value="user?.name || ''" disabled /></el-form-item>
            <el-form-item label="所属公司"><el-input :model-value="user?.company || ''" disabled /></el-form-item>
            <el-form-item label="所在部门"><el-input :model-value="user?.department || ''" disabled /></el-form-item>
            <el-form-item :label="mobile ? '所在位置' : '借用后位置'" required><el-tree-select v-model="form.location" :data="locationTreeOptions" filterable check-strictly :automatic-dropdown="false" :render-after-expand="false" :default-expanded-keys="[]" :placeholder="mobile ? '请选择' : '选择借用后位置'" /></el-form-item>
            <el-form-item label="经办人" required><el-input v-if="usesCategoryOperatorDefault" :model-value="mobileOperatorName" disabled class="asset-operator-locked" :placeholder="lockedOperatorPlaceholder" /><el-select v-else v-model="form.operatorSubject" filterable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
            <el-form-item label="借用日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" :editable="true" style="width: 100%" /></el-form-item>
            <el-form-item label="预计归还日期" required><el-date-picker v-model="form.expectedReturnDate" :disabled-date="(date: Date) => date.getTime() < new Date(`${form.date}T00:00:00`).getTime()" value-format="YYYY-MM-DD" :editable="true" style="width: 100%" /></el-form-item>
          </template>
          <template v-else>
            <el-form-item label="领用人"><el-input :model-value="user?.name || ''" disabled /></el-form-item>
            <el-form-item v-if="!mobile" label="领用类型"><el-input model-value="个人领用" disabled /></el-form-item>
            <el-form-item label="所属公司"><el-input :model-value="user?.company || ''" disabled /></el-form-item>
            <el-form-item label="所在部门"><el-input :model-value="user?.department || ''" disabled /></el-form-item>
            <el-form-item :label="mobile ? '所在位置' : '领用后位置'" required><el-tree-select v-model="form.location" :data="locationTreeOptions" filterable check-strictly :automatic-dropdown="false" :render-after-expand="false" :default-expanded-keys="[]" :placeholder="mobile ? '请选择' : '选择领用后位置'" /></el-form-item>
            <el-form-item label="经办人" required><el-select v-model="form.operatorSubject" filterable clearable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder" placement="bottom-start"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
            <el-form-item label="领用日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
          </template>
        </div>
        <p v-if="operatorAssignmentHint" class="asset-operator-assignment-warning" :class="{ 'is-blocking': operatorSplitRequired }">{{ operatorAssignmentHint }}</p>
        <el-form-item v-if="!mobile || remarkRequired" :label="mobile && isAvailableSelfService ? '操作备注' : isHandover ? '交接备注' : isSelfReturn ? '退库备注' : isSelfGiveBack ? '归还备注' : isSelfBorrow ? '借用备注' : '领用备注'" :required="remarkRequired"><el-input v-model="form.reason" type="textarea" :rows="3" maxlength="500" show-word-limit :placeholder="remarkPlaceholder" /></el-form-item>
      </el-form>

      <section class="handover-asset-picker" :class="{ 'self-receive-asset-picker': isAvailableSelfService }" :aria-label="isHandover ? '交接资产' : isSelfReturn ? '退还资产' : isSelfGiveBack ? '归还资产' : isSelfBorrow ? '借用资产' : '领用资产'">
        <aside v-if="isAvailableSelfService" class="self-receive-categories" :aria-label="isSelfBorrow ? '可借用资产分类' : '可领用资产分类'">
          <div class="self-receive-category-head"><strong>资产分类</strong><span>{{ availableCategories.length }}</span></div>
          <div class="self-receive-category-list">
            <div v-if="!selfServiceAssetsLoaded" class="handover-asset-empty">正在加载可用资产</div>
            <el-tree v-else-if="employeeCategoryTree.length" :data="employeeCategoryTree" node-key="category" :current-node-key="selectedCategory || null" :expand-on-click-node="false" :default-expand-all="false" highlight-current class="self-receive-category-tree" @node-click="selectEmployeeCategory">
              <template #default="{ data }"><span class="self-receive-category-node">{{ data.label }}</span></template>
            </el-tree>
            <template v-else>
              <button v-for="category in availableCategories" :key="category" type="button" :class="{ active: selectedCategory === category }" @click="selectedCategory = category"><span>{{ category }}</span><em>{{ requestAssets.filter((item) => item.category === category).length }}</em></button>
              <div v-if="!availableCategories.length" class="handover-asset-empty">{{ selfServiceAssetsError || '当前没有可用资产' }}</div>
            </template>
          </div>
        </aside>
        <div class="handover-asset-column">
          <div class="handover-asset-column-head">
            <strong>{{ isAvailableSelfService ? '请选择资产' : isHandover ? '选择资产' : isSelfReturn ? '选择退还资产' : isSelfGiveBack ? '选择归还资产' : isSelfBorrow ? '选择借用资产' : '选择领用资产' }}</strong>
            <div class="self-receive-search">
              <el-input v-model="assetQuery" clearable :placeholder="isAvailableSelfService ? '模糊搜索' : '按编码、名称或序列号筛选'" :prefix-icon="Search" @keyup.enter="isAvailableSelfService ? selectAssetFromSearch() : undefined" />
              <button v-if="isAvailableSelfService" class="portal-search-submit" type="button" title="搜索资产" aria-label="搜索资产" @click="selectAssetFromSearch"><span class="asset-search-icon" aria-hidden="true"></span></button>
            </div>
          </div>
          <div class="handover-asset-list">
            <label v-for="item in filteredRequestAssets" :key="item.id" class="handover-asset-card" :class="{ selected: form.assetIds.includes(item.id) }">
              <el-checkbox :model-value="form.assetIds.includes(item.id)" :aria-label="`选择资产 ${displayAssetCode(item)}`" @change="setAssetSelected(item.id, Boolean($event))" />
              <span><strong class="asset-code-text">{{ displayAssetCode(item) }}</strong><em>{{ item.name }}</em><small>{{ assetMeta(item) }}</small></span>
            </label>
            <div v-if="!filteredRequestAssets.length" class="handover-asset-empty">{{ selfServiceAssetsError || (isAvailableSelfService && (!selectedCategory || selectedCategoryIsParent) ? '请选择子分类查看资产' : isSelfReceive ? '当前分类没有可领用的空闲资产' : isSelfBorrow ? '当前分类没有可借用的空闲资产' : isSelfGiveBack ? (managerGiveBack ? '当前没有可归还的借用资产' : '没有可归还的本人借用资产') : isSelfReturn ? '没有可退还的本人领用资产' : '没有符合条件的本人资产') }}</div>
          </div>
        </div>
        <div class="handover-asset-column selected-column">
          <div class="handover-asset-column-head"><strong>已选择资产 {{ selectedAssets.length }}</strong><el-button v-if="selectedAssets.length" link type="danger" @click="form.assetIds = []">清空</el-button></div>
          <div class="handover-asset-list">
            <article v-for="item in selectedAssets" :key="item.id" class="handover-selected-card"><span><strong class="asset-code-text">{{ displayAssetCode(item) }}</strong><em>{{ item.name }}</em><small>{{ assetMeta(item) }}</small></span><el-button circle text :icon="Close" :aria-label="`移除资产 ${displayAssetCode(item)}`" @click="setAssetSelected(item.id, false)" /></article>
            <div v-if="!selectedAssets.length" class="handover-asset-empty">尚未选择资产</div>
          </div>
        </div>
      </section>
    </template>

    <el-form v-else-if="isDeviceRequest" label-position="top" class="device-request-form">
      <div class="handover-request-fields">
        <el-form-item label="申领人"><el-input :model-value="user?.name || ''" disabled /></el-form-item>
        <el-form-item label="所属公司"><el-input :model-value="user?.company || ''" disabled /></el-form-item>
        <el-form-item label="所在部门"><el-input :model-value="user?.department || ''" disabled /></el-form-item>
        <el-form-item label="经办人" required><el-select v-model="form.operatorSubject" filterable clearable :loading="requestOperatorsLoading" :disabled="requestOperatorsError || !requestOperators.length" :placeholder="requestOperatorPlaceholder"><el-option v-for="item in requestOperators" :key="item.subject" :label="item.name" :value="item.subject" /></el-select></el-form-item>
        <el-form-item label="申请日期" required><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
      </div>
      <section class="device-request-items">
        <div class="device-request-items-head"><strong>设备需求</strong><el-button v-if="allowMultipleDeviceItems" :icon="Plus" :disabled="form.deviceItems.length >= 20" @click="addDeviceItem">添加设备</el-button></div>
        <div class="device-request-item-list">
          <div v-for="(item, index) in form.deviceItems" :key="index" class="device-request-item">
            <el-form-item :label="`设备名称 ${index + 1}`" required><el-input v-model="item.name" maxlength="128" placeholder="例如：笔记本电脑" /></el-form-item>
            <el-form-item label="规格要求"><el-input v-model="item.specification" maxlength="500" placeholder="型号、配置或其他要求" /></el-form-item>
            <el-form-item label="数量" required><el-input-number v-model="item.quantity" :min="1" :max="100" /></el-form-item>
            <el-button v-if="form.deviceItems.length > 1" class="device-request-remove" text :icon="Delete" aria-label="删除设备" @click="removeDeviceItem(index)" />
          </div>
        </div>
        <p v-if="!allowMultipleDeviceItems" class="device-request-limit-note">管理员当前仅允许每张申请单填写一项设备。</p>
      </section>
      <el-form-item label="申领备注" :required="remarkRequired"><el-input v-model="form.reason" type="textarea" :rows="3" maxlength="500" show-word-limit :placeholder="remarkPlaceholder" /></el-form-item>
    </el-form>
    <el-form v-else label-position="top" class="standard-form-grid">
      <el-form-item label="选择资产" class="standard-form-span" required><el-select v-model="form.assetIds" multiple filterable collapse-tags placeholder="搜索并选择资产" style="width: 100%"><el-option v-for="item in requestAssets" :key="item.id" :label="`${displayAssetCode(item)} · ${item.name}`" :value="item.id" /></el-select></el-form-item>
      <el-form-item label="资产位置" required><el-select v-model="form.location" filterable placeholder="选择资产位置" style="width: 100%"><el-option v-for="location in locationOptions" :key="location" :label="location" :value="location" /></el-select></el-form-item>
      <el-form-item label="申请日期"><el-date-picker v-model="form.date" value-format="YYYY-MM-DD" style="width: 100%" /></el-form-item>
      <el-form-item v-if="form.type === '资产借用'" label="预计归还日期" required><el-date-picker v-model="form.expectedReturnDate" value-format="YYYY-MM-DD" :editable="true" style="width: 100%" /></el-form-item>
      <el-form-item label="申请原因" class="standard-form-span"><el-input v-model="form.reason" type="textarea" :rows="3" /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="close">取消</el-button>
      <el-button type="primary" :loading="submitting" :disabled="operatorSplitRequired" @click="submit">{{ isAvailableSelfService ? '确认提交' : usesAssetPicker ? '确认' : '提交申请' }}</el-button>
    </template>
  </el-dialog>
  <div v-if="isMobileAssetRequest && mobileFieldPicker" class="mobile-field-picker-backdrop" @click.self="closeMobileFieldPicker">
    <section class="mobile-field-picker" role="dialog" aria-modal="true" :aria-label="mobilePickerTitle">
      <header class="mobile-field-picker-head"><strong>{{ mobilePickerTitle }}</strong><button type="button" aria-label="关闭选择" @click="closeMobileFieldPicker"><el-icon><Close /></el-icon></button></header>
      <div v-if="mobileFieldPicker === 'date' || mobileFieldPicker === 'expectedDate'" class="mobile-field-picker-date"><input v-model="mobilePickerValue" type="date" :aria-label="mobilePickerTitle"></div>
      <template v-else-if="mobileFieldPicker === 'receiver'">
        <label class="mobile-field-picker-search"><el-icon><Search /></el-icon><input v-model="receiverQuery" type="search" inputmode="search" autocomplete="off" placeholder="搜索姓名、工号或邮箱" @input="onMobileReceiverInput"></label>
        <div class="mobile-field-picker-options mobile-field-picker-receivers">
          <div v-if="mobileReceiverLoading" class="mobile-field-picker-empty">正在加载组织目录</div>
          <template v-else-if="mobileReceiverOptions.length">
            <button v-for="person in mobileReceiverOptions" :key="person.subject" type="button" @click="selectMobileReceiver(person)"><span class="mobile-field-picker-receiver-copy"><strong>{{ person.name }}</strong><small>{{ [person.account, person.department, person.company].filter(Boolean).join(' · ') || 'ECP组织成员' }}</small></span><span class="mobile-self-service-arrow" aria-hidden="true">&gt;</span></button>
          </template>
          <p v-else class="mobile-field-picker-empty">{{ mobileReceiverError ? '组织目录加载失败，请重试' : receiverQuery ? '未找到匹配的组织成员' : '暂无可选择的组织成员' }}</p>
        </div>
      </template>
      <div v-else class="mobile-field-picker-options">
        <button v-for="option in mobilePickerOptions" :key="option" type="button" :class="{ selected: mobilePickerValue === option }" @click="selectMobileFieldPickerOption(option)"><span>{{ mobilePickerOptionLabel(option) }}</span><span v-if="mobilePickerValue === option" aria-hidden="true">✓</span></button>
        <p v-if="!mobilePickerOptions.length" class="mobile-field-picker-empty">暂无可选项</p>
      </div>
      <button v-if="mobileFieldPicker !== 'receiver'" type="button" class="mobile-field-picker-confirm" :disabled="!mobilePickerValue" @click="confirmMobileFieldPicker">确定</button>
    </section>
  </div>
  <el-dialog v-model="requestSignatureOpen" :title="requestConfirmationTitle" width="min(760px, 94vw)" append-to-body destroy-on-close>
    <p v-if="requestSignatureNotice" class="signature-notice">{{ requestSignatureNotice }}</p>
    <template v-if="requestSignatureRequired"><div class="signature-dialog-label">请签字确认后发起申请</div><SignaturePad v-model="requestSignatureImage" :height="280" /></template>
    <p v-else class="signature-confirm-hint">请阅读以上内容，确认后再提交申请。</p>
    <template #footer><el-button @click="requestSignatureOpen = false">取消</el-button><el-button type="primary" @click="confirmRequestSignature">确定</el-button></template>
  </el-dialog>
</template>
