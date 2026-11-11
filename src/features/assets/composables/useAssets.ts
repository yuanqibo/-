import {
  computed,
  getCurrentInstance,
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  reactive,
  readonly
} from 'vue'
import {
  createAsset as createAssetRequest,
  copyAsset as copyAssetRequest,
  createStocktake as createStocktakeRequest,
  addStocktakeGain as addStocktakeGainRequest,
  countStocktakeAsset as countStocktakeAssetRequest,
  resolveStocktakeException as resolveStocktakeExceptionRequest,
  reviewStocktakeAsset as reviewStocktakeAssetRequest,
  reviewStocktakeAssets as reviewStocktakeAssetsRequest,
  submitEmployeeStocktake as submitEmployeeStocktakeRequest,
  completeStocktake as completeStocktakeRequest,
  settleStocktake as settleStocktakeRequest,
  fetchAssetOperations,
  fetchAssetCatalog,
  fetchBusinessData,
  fetchPortalStore,
  importAssets as importAssetsRequest,
  replaceAssets as replaceAssetsRequest,
  runAssetCommand as runAssetCommandRequest,
  saveAssetCodeSettings,
  saveCatalog,
  saveLabelSettings,
  withdrawStocktake as withdrawStocktakeRequest,
  updateStocktake as updateStocktakeRequest
} from '../api/assets.api'
import type { AssetCommand, AssetDraft, AssetOperationRecord, AssetRecord, BusinessRecord, PortalStoreValues } from '../types/assets'

const isObjectRecord = (value: unknown): value is Record<string, unknown> => Boolean(
  value && typeof value === 'object' && !Array.isArray(value)
)

const asAssetRecords = (value: unknown): AssetRecord[] => Array.isArray(value)
  ? value.filter(isObjectRecord) as AssetRecord[]
  : []

const asOperationRecords = (value: unknown): AssetOperationRecord[] => Array.isArray(value)
  ? value.filter(isObjectRecord) as AssetOperationRecord[]
  : []

type AssetState = {
  assets: AssetRecord[]
  disposedCount: number
  operations: AssetOperationRecord[]
  business: Record<string, BusinessRecord[]>
  store: PortalStoreValues
  loading: boolean
  initialized: boolean
  errorMessage: string
  assetsLoaded: boolean
  operationsLoaded: boolean
  businessLoaded: boolean
  storeLoaded: boolean
}

const state = reactive<AssetState>({
  assets: [],
  disposedCount: 0,
  operations: [],
  business: {},
  store: {},
  loading: false,
  initialized: false,
  errorMessage: '',
  assetsLoaded: false,
  operationsLoaded: false,
  businessLoaded: false,
  storeLoaded: false
})

let pendingRequests = 0
let assetsPending: Promise<void> | null = null
let assetsRequestVersion = 0
let operationsPending: Promise<void> | null = null
let operationsRequestVersion = 0
let businessPending: Promise<void> | null = null
let businessRequestVersion = 0
let storePending: Promise<void> | null = null

// The asset list is edited by explicit commands and refreshed after every
// write, so the background poll only needs to pick up changes made elsewhere.
const AUTO_REFRESH_INTERVAL_MS = 30_000
let autoRefreshTimer: number | null = null
let autoRefreshConsumers = 0
let autoRefreshInFlight = false
let autoRefreshListenersAttached = false

type AssetCommandOptions = {
  /** Update the visible asset immediately while the authoritative write settles. */
  optimistic?: boolean
  onError?: (error: unknown) => void
}

const commandVersions = new Map<string, number>()
let nextCommandVersion = 0
// A poll that lands while a write is still pending would paint the previous
// server state back over the optimistic row, so hold auto-refresh until the
// authoritative response has been merged.
let pendingOptimisticCommands = 0

const syncInitialized = (): void => {
  state.initialized = state.assetsLoaded && state.operationsLoaded && state.businessLoaded && state.storeLoaded
}

const beginRequest = (): void => {
  pendingRequests += 1
  state.loading = pendingRequests > 0
}

const endRequest = (): void => {
  pendingRequests = Math.max(0, pendingRequests - 1)
  state.loading = pendingRequests > 0
}

const loadAssets = async (force = false, silent = false): Promise<void> => {
  if (state.assetsLoaded && !force) return
  if (assetsPending && !force) return assetsPending
  const requestVersion = ++assetsRequestVersion
  let request: Promise<void> = Promise.resolve()
  request = (async () => {
    if (!silent) {
      beginRequest()
      state.errorMessage = ''
    }
    try {
      const catalog = await fetchAssetCatalog(force)
      if (requestVersion === assetsRequestVersion) {
        updateAssetState(asAssetRecords(catalog.items))
        state.disposedCount = Math.max(0, Number(catalog.disposedCount || 0))
        state.assetsLoaded = true
        syncInitialized()
      }
    } catch (error) {
      if (!silent) state.errorMessage = error instanceof Error ? error.message : '资产数据加载失败'
    } finally {
      if (assetsPending === request) assetsPending = null
      if (!silent) endRequest()
    }
  })()
  assetsPending = request
  return request
}

const loadOperations = async (force = false, silent = false): Promise<void> => {
  if (state.operationsLoaded && !force) return
  if (operationsPending && !force) return operationsPending
  const requestVersion = ++operationsRequestVersion
  let request: Promise<void> = Promise.resolve()
  request = (async () => {
    if (!silent) beginRequest()
    try {
      const records = asOperationRecords(await fetchAssetOperations(force))
      if (requestVersion === operationsRequestVersion) {
        state.operations = records
        state.operationsLoaded = true
        syncInitialized()
      }
    } catch {
      // Retain the last successful history while the service is unavailable.
    } finally {
      if (operationsPending === request) operationsPending = null
      if (!silent) endRequest()
    }
  })()
  operationsPending = request
  return request
}

const loadBusiness = async (force = false, silent = false): Promise<void> => {
  if (state.businessLoaded && !force) return
  if (businessPending && !force) return businessPending
  const requestVersion = ++businessRequestVersion
  let request: Promise<void> = Promise.resolve()
  request = (async () => {
    if (!silent) beginRequest()
    try {
      const business = await fetchBusinessData(force)
      if (requestVersion === businessRequestVersion) {
        state.business = isObjectRecord(business.values) ? business.values as Record<string, BusinessRecord[]> : {}
        state.businessLoaded = true
        syncInitialized()
      }
    } catch {
      state.business = state.business || {}
    } finally {
      if (businessPending === request) businessPending = null
      if (!silent) endRequest()
    }
  })()
  businessPending = request
  return request
}

const loadStore = async (force = false): Promise<void> => {
  if (state.storeLoaded && !force) return
  if (storePending && !force) return storePending
  storePending = (async () => {
    beginRequest()
    try {
      const store = await fetchPortalStore()
      state.store = isObjectRecord(store) ? store as PortalStoreValues : {}
      state.storeLoaded = true
      syncInitialized()
    } catch {
      state.store = state.store || {}
    } finally {
      storePending = null
      endRequest()
    }
  })()
  return storePending
}

const load = async (force = false): Promise<void> => {
  await Promise.all([loadAssets(force), loadOperations(force), loadBusiness(force), loadStore(force)])
}

const updateAssetState = (items: AssetRecord[]): void => {
  const currentById = new Map(state.assets.map((item) => [item.id, item]))
  state.assets = items.map((item) => {
    const current = currentById.get(item.id)
    if (!current) return item
    Object.assign(current, item)
    return current
  })
}

const replaceAssets = (items: AssetRecord[]): void => {
  const byId = new Map(state.assets.map((item) => [item.id, item]))
  items.forEach((item) => {
    const current = byId.get(item.id)
    if (current) Object.assign(current, item)
    else byId.set(item.id, item)
  })
  state.assets = Array.from(byId.values())
}

const reloadOperations = async (): Promise<void> => {
  const requestVersion = ++operationsRequestVersion
  try {
    const records = asOperationRecords(await fetchAssetOperations(true))
    if (requestVersion === operationsRequestVersion) {
      state.operations = records
      state.operationsLoaded = true
      syncInitialized()
    }
  } catch {
    // A background failure must not erase the visible history.
  }
}

const create = async (draft: AssetDraft): Promise<AssetRecord> => {
  const item = await createAssetRequest(draft)
  state.assets = [item, ...state.assets]
  await reloadOperations()
  return item
}

const importMany = async (drafts: AssetDraft[]): Promise<number> => {
  const items = await importAssetsRequest(drafts)
  state.assets = [...items, ...state.assets]
  await reloadOperations()
  return items.length
}

const replaceAll = async (drafts: AssetDraft[]): Promise<number> => {
  state.assets = await replaceAssetsRequest(drafts)
  await reloadOperations()
  state.business = {}
  state.businessLoaded = false
  return state.assets.length
}

const copy = async (sourceAssetId: string, draft: AssetDraft): Promise<AssetRecord> => {
  const item = await copyAssetRequest(sourceAssetId, draft)
  state.assets = [item, ...state.assets]
  await reloadOperations()
  return item
}

/**
 * Mirrors AssetWorkflowPolicy on the server so the pending row already shows
 * the status the write will settle on instead of flipping five seconds later.
 */
const commandRequiresSignature = (action: AssetCommand, fields: Record<string, unknown>): boolean => {
  const key = action === 'receive'
    ? 'assetReceive'
    : action === 'handover' && fields.handoverType !== '公共交接'
      ? 'assetHandover'
      : ''
  if (!key) return false
  const settings = state.store.assetPortalSelfServiceSettingsV9
  if (!settings || typeof settings !== 'object') return false
  const signSettings = (settings as Record<string, unknown>).signSettings
  if (!signSettings || typeof signSettings !== 'object' || Array.isArray(signSettings)) return false
  const policy = (signSettings as Record<string, unknown>)[key]
  return Boolean(policy && typeof policy === 'object' && (policy as Record<string, unknown>).employeeSign === true)
}

const optimisticCommandItems = (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): AssetRecord[] => {
  if (!['receive', 'return', 'borrow-return', 'handover'].includes(action)) return []
  const selected = new Set(assetIds)
  const location = String(fields.location || '').trim()
  const date = String(fields.date || '').trim()
  if (action === 'receive') {
    const publicReceive = fields.publicReceive === true
    const status = commandRequiresSignature(action, fields) ? '领用待签字' : '领用'
    return state.assets
      .filter((item) => selected.has(item.id))
      .map((item) => ({
        ...item,
        status,
        legacyStatusDisplay: status,
        owner: publicReceive ? '公共领用' : String(fields.receiver || item.owner || ''),
        ownerSubject: publicReceive ? 'asset:public-area' : String(fields.receiverSubject || item.ownerSubject || ''),
        company: String(fields.company || item.company || ''),
        department: String(fields.department || item.department || ''),
        location: location || item.location,
        receiveDate: date,
        receiveType: publicReceive ? '公共领用' : '个人领用',
        publicReceive,
        legacyUseType: publicReceive ? 2 : 1,
        email: String(fields.email || item.email || ''),
        note: String(fields.note || item.note || '')
      }))
  }
  if (action === 'handover') {
    const publicHandover = fields.handoverType === '公共交接'
    const status = publicHandover || !commandRequiresSignature(action, fields) ? '领用' : '交接待签字'
    return state.assets
      .filter((item) => selected.has(item.id))
      .map((item) => ({
        ...item,
        status,
        legacyStatusDisplay: status,
        owner: publicHandover ? '公共区域' : String(fields.receiver || item.owner || ''),
        ownerSubject: publicHandover ? 'asset:public-area' : String(fields.receiverSubject || item.ownerSubject || ''),
        company: String(fields.company || item.company || ''),
        department: String(fields.department || item.department || ''),
        location: location || item.location,
        handoverDate: date,
        handoverType: String(fields.handoverType || '员工交接')
      }))
  }
  return state.assets
    .filter((item) => selected.has(item.id))
    .map((item) => ({
      ...item,
      status: '空闲',
      // AMS fields take precedence in the status/owner renderers. Clear them
      // too so the optimistic state is visible in every portal surface.
      legacyStatusDisplay: '空闲',
      owner: '未分配',
      ownerSubject: '',
      department: '',
      location: location || item.location,
      receiveDate: '',
      borrowDate: '',
      expectedReturnDate: '',
      returnDate: date || item.returnDate
    }))
}

const optimisticOperationType = (action: AssetCommand): AssetOperationRecord['type'] | null => {
  switch (action) {
    case 'receive': return 'RECEIVE'
    case 'return': return 'RETURN'
    case 'borrow-return': return 'BORROW_RETURN'
    case 'handover': return 'HANDOVER'
    default: return null
  }
}

const operationPrefix: Record<string, string> = { RECEIVE: 'LY', RETURN: 'TK', BORROW_RETURN: 'GH', HANDOVER: 'JJ' }

/** Same shape as the server's 10-char operation suffix, kept only until the write settles. */
const localOperationSuffix = (): string => {
  const bytes = new Uint8Array(5)
  if (typeof crypto !== 'undefined' && typeof crypto.getRandomValues === 'function') crypto.getRandomValues(bytes)
  else for (let index = 0; index < bytes.length; index += 1) bytes[index] = Math.floor(Math.random() * 256)
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('').toUpperCase()
}

const optimisticOperationRecords = (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): AssetOperationRecord[] => {
  const type = optimisticOperationType(action)
  if (!type) return []
  const selected = new Set(assetIds)
  const date = String(fields.date || new Date().toISOString().slice(0, 10))
  const compactDate = date.replace(/\D/g, '').slice(0, 8)
  const prefix = operationPrefix[type] || 'CZ'
  const now = new Date().toISOString()
  const publicReceive = action === 'receive' && fields.publicReceive === true
  const publicHandover = action === 'handover' && fields.handoverType === '公共交接'
  const needsSignature = commandRequiresSignature(action, fields)
  const operationStatus = needsSignature ? '待签字' : '已完成'
  const keepsPreviousParty = action === 'return' || action === 'borrow-return'
  const nextParty = publicReceive ? '公共领用' : publicHandover ? '公共区域' : String(fields.receiver || '')
  const nextPartySubject = publicReceive || publicHandover ? 'asset:public-area' : String(fields.receiverSubject || '')
  const nextStatus = needsSignature ? (action === 'receive' ? '领用待签字' : '交接待签字') : '领用'
  return state.assets
    .filter((item) => selected.has(item.id))
    .map((item) => ({
      id: `${prefix}${compactDate}${localOperationSuffix()}`,
      type,
      assetId: item.id,
      assetName: item.name,
      assetCategory: item.category,
      assetBrand: item.brand,
      assetModel: item.model,
      assetSn: item.sn,
      assetPrice: item.price,
      assetCode: item.assetCode || item.legacyAssetCode || '',
      status: operationStatus,
      initialStatus: operationStatus,
      date,
      createdAt: now,
      operator: String(fields.operator || item.custodian || ''),
      party: keepsPreviousParty ? String(item.owner || '') : nextParty || String(item.owner || ''),
      partySubject: keepsPreviousParty ? String(item.ownerSubject || '') : nextPartySubject || String(item.ownerSubject || ''),
      company: keepsPreviousParty ? String(item.company || '') : String(fields.company || item.company || ''),
      department: keepsPreviousParty ? String(item.department || '') : String(fields.department || item.department || ''),
      location: String(fields.location || item.location || ''),
      note: String(fields.note || ''),
      expectedReturnDate: keepsPreviousParty ? '' : String(item.expectedReturnDate || ''),
      assetStatusBefore: String(item.status || ''),
      assetStatusAfter: keepsPreviousParty ? '空闲' : nextStatus,
      previousParty: String(item.owner || ''),
      previousPartySubject: String(item.ownerSubject || ''),
      previousCompany: String(item.company || ''),
      previousDepartment: String(item.department || ''),
      previousLocation: String(item.location || '')
    })) as AssetOperationRecord[]
}

const removeOperations = (records: AssetOperationRecord[]): void => {
  if (!records.length) return
  const ids = new Set(records.map((record) => record.id))
  state.operations = state.operations.filter((record) => !ids.has(record.id))
}

const command = async (
  action: AssetCommand,
  assetIds: string[],
  fields: Record<string, unknown>,
  options: AssetCommandOptions = {}
): Promise<void> => {
  const commandVersion = ++nextCommandVersion
  assetIds.forEach((id) => commandVersions.set(id, commandVersion))
  const previous = options.optimistic
    ? state.assets.filter((item) => assetIds.includes(item.id)).map((item) => ({ ...item }))
    : []
  const optimisticOperations = options.optimistic ? optimisticOperationRecords(action, assetIds, fields) : []
  const optimistic = options.optimistic ? optimisticCommandItems(action, assetIds, fields) : []
  if (optimisticOperations.length) state.operations = [...optimisticOperations, ...state.operations]
  if (optimistic.length) replaceAssets(optimistic)
  if (options.optimistic) pendingOptimisticCommands += 1

  const request = (async (): Promise<void> => {
    try {
      const items = await runAssetCommandRequest(action, assetIds, fields)
      // A newer command for the same asset owns the visible state. This keeps a
      // slow AMS response from reverting a later user action.
      const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
      if (!current) {
        removeOperations(optimisticOperations)
        return
      }
      if (action === 'delete' || action === 'cancel-inbound') {
        const removed = new Set(assetIds)
        state.assets = state.assets.filter((item) => !removed.has(item.id))
      } else {
        replaceAssets(items)
      }

      // The command response contains every affected asset. Do not block the
      // operation completion on reloading the full catalog; that request also
      // performs directory enrichment for every asset. Refresh history in the
      // background so the current list is immediately usable.
      void reloadOperations()
    } finally {
      if (options.optimistic) pendingOptimisticCommands = Math.max(0, pendingOptimisticCommands - 1)
    }
  })()

  if (!options.optimistic) return request

  // Resolve the caller immediately after the local state changes. The write
  // continues in the background and reconciles with the authoritative AMS
  // response when it completes.
  void request.catch((error: unknown) => {
    const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
    if (current && previous.length) replaceAssets(previous)
    removeOperations(optimisticOperations)
    options.onError?.(error)
  })
}

const saveCatalogValue = async (domain: 'categories' | 'locations', value: unknown): Promise<void> => {
  await saveCatalog(domain, value)
  if (domain === 'categories') state.store.assetCategoryTree = value as PortalStoreValues['assetCategoryTree']
  else state.store.assetLocationTree = value as PortalStoreValues['assetLocationTree']
}

const saveCodeRules = async (value: Record<string, unknown>): Promise<void> => {
  await saveAssetCodeSettings(value)
  state.store.assetPortalAssetCodeRuleSettingsV1 = value
}

const saveLabels = async (key: string, value: unknown, operation: 'save' | 'reset' | 'create' | 'update' | 'delete'): Promise<void> => {
  await saveLabelSettings({ [key]: value }, operation)
  state.store[key] = value
}

const createStocktake = async (value: Parameters<typeof createStocktakeRequest>[0]): Promise<BusinessRecord> => {
  const item = await createStocktakeRequest(value)
  state.business.stocktakes = [item, ...(state.business.stocktakes || [])]
  return item
}

const updateStocktake = async (id: string, value: Pick<BusinessRecord, 'checked' | 'diff'>): Promise<void> => {
  state.business.stocktakes = await updateStocktakeRequest(id, value)
}

const withdrawStocktake = async (id: string): Promise<void> => {
  state.business.stocktakes = await withdrawStocktakeRequest(id)
}

const countStocktakeAsset = async (stocktakeId: string, assetId: string, value: Parameters<typeof countStocktakeAssetRequest>[2]): Promise<void> => {
  state.business.stocktakes = await countStocktakeAssetRequest(stocktakeId, assetId, value)
}

const addStocktakeGain = async (stocktakeId: string, value: Parameters<typeof addStocktakeGainRequest>[1]): Promise<void> => {
  state.business.stocktakes = await addStocktakeGainRequest(stocktakeId, value)
}

const resolveStocktakeException = async (stocktakeId: string, assetId: string, note: string): Promise<void> => {
  state.business.stocktakes = await resolveStocktakeExceptionRequest(stocktakeId, assetId, note)
}

const reviewStocktakeAsset = async (stocktakeId: string, assetId: string, decision: 'APPROVED' | 'REJECTED', reason?: string): Promise<void> => {
  state.business.stocktakes = await reviewStocktakeAssetRequest(stocktakeId, assetId, decision, reason)
  if (decision === 'APPROVED') await loadAssets(true)
}

const reviewStocktakeAssets = async (stocktakeId: string, assetIds: string[], decision: 'APPROVED' | 'REJECTED', reason?: string): Promise<void> => {
  state.business.stocktakes = await reviewStocktakeAssetsRequest(stocktakeId, assetIds, decision, reason)
  if (decision === 'APPROVED') await loadAssets(true)
}

const submitEmployeeStocktake = async (stocktakeId: string): Promise<void> => {
  state.business.stocktakes = await submitEmployeeStocktakeRequest(stocktakeId)
}

const completeStocktake = async (stocktakeId: string): Promise<void> => {
  state.business.stocktakes = await completeStocktakeRequest(stocktakeId)
}

const settleStocktake = async (stocktakeId: string): Promise<void> => {
  state.business.stocktakes = await settleStocktakeRequest(stocktakeId)
  await loadAssets(true)
}

const refreshAssetData = async (): Promise<void> => {
  if (autoRefreshInFlight || pendingOptimisticCommands > 0 || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  autoRefreshInFlight = true
  try {
    // A background refresh must always bypass the short read cache. This is
    // what lets a web tab see changes submitted from Feishu, and vice versa.
    await Promise.all([loadAssets(true, true), loadOperations(true, true), loadBusiness(true, true)])
  } finally {
    autoRefreshInFlight = false
  }
}

const stopAutoRefresh = (): void => {
  if (autoRefreshTimer !== null) {
    clearInterval(autoRefreshTimer)
    autoRefreshTimer = null
  }
  if (autoRefreshListenersAttached && typeof window !== 'undefined') {
    document.removeEventListener('visibilitychange', handleVisibilityChange)
    window.removeEventListener('focus', handleWindowFocus)
    autoRefreshListenersAttached = false
  }
}

const startAutoRefresh = (): void => {
  if (autoRefreshTimer !== null || typeof window === 'undefined') return
  autoRefreshTimer = window.setInterval(() => { void refreshAssetData() }, AUTO_REFRESH_INTERVAL_MS)
  document.addEventListener('visibilitychange', handleVisibilityChange)
  window.addEventListener('focus', handleWindowFocus)
  autoRefreshListenersAttached = true
}

function handleVisibilityChange(): void {
  if (document.visibilityState === 'visible') void refreshAssetData()
}

function handleWindowFocus(): void {
  void refreshAssetData()
}

const registerAutoRefresh = (): void => {
  autoRefreshConsumers += 1
  startAutoRefresh()
}

const unregisterAutoRefresh = (): void => {
  autoRefreshConsumers = Math.max(0, autoRefreshConsumers - 1)
  if (autoRefreshConsumers === 0) stopAutoRefresh()
}

export const useAssets = (options: { autoRefresh?: boolean } = {}) => {
  // useAssets is also used by tests and plain utility code. Only register a
  // lifecycle-bound poll when called from a Vue component setup function.
  if (getCurrentInstance() && options.autoRefresh !== false) {
    let registered = false
    const activate = (): void => {
      if (registered) return
      registered = true
      registerAutoRefresh()
      if (state.assetsLoaded || state.operationsLoaded || state.businessLoaded) void refreshAssetData()
    }
    const deactivate = (): void => {
      if (!registered) return
      registered = false
      unregisterAutoRefresh()
    }
    onMounted(activate)
    onActivated(activate)
    onDeactivated(deactivate)
    onBeforeUnmount(deactivate)
  }

  return {
    state: readonly(state),
    assets: computed(() => state.assets),
    disposedCount: computed(() => state.disposedCount),
    operations: computed(() => state.operations),
    business: computed(() => state.business),
    store: computed(() => state.store),
    load,
    loadAssets,
    loadOperations,
    loadBusiness,
    loadStore,
    create,
    copy,
    importMany,
    replaceAll,
    command,
    saveCatalogValue,
    saveCodeRules,
    saveLabels,
    createStocktake,
    updateStocktake,
    withdrawStocktake,
    countStocktakeAsset,
    addStocktakeGain,
    resolveStocktakeException,
    reviewStocktakeAsset,
    reviewStocktakeAssets,
    submitEmployeeStocktake,
    completeStocktake,
    settleStocktake
  }
}
