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

const AUTO_REFRESH_INTERVAL_MS = 10_000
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

const optimisticReturnItems = (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): AssetRecord[] => {
  if (action !== 'return' && action !== 'borrow-return') return []
  const selected = new Set(assetIds)
  const location = String(fields.location || '').trim()
  const date = String(fields.date || '').trim()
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
  const optimistic = options.optimistic ? optimisticReturnItems(action, assetIds, fields) : []
  if (optimistic.length) replaceAssets(optimistic)

  const request = (async (): Promise<void> => {
    const items = await runAssetCommandRequest(action, assetIds, fields)
    // A newer command for the same asset owns the visible state. This keeps a
    // slow AMS response from reverting a later user action.
    const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
    if (!current) return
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
  })()

  if (!options.optimistic) return request

  // Resolve the caller immediately after the local state changes. The write
  // continues in the background and reconciles with the authoritative AMS
  // response when it completes.
  void request.catch((error: unknown) => {
    const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
    if (current && previous.length) replaceAssets(previous)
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
  if (autoRefreshInFlight || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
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

export const useAssets = () => {
  // useAssets is also used by tests and plain utility code. Only register a
  // lifecycle-bound poll when called from a Vue component setup function.
  if (getCurrentInstance()) {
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
