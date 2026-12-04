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
  fetchAssetChanges,
  fetchBusinessData,
  fetchPortalStore,
  importAssets as importAssetsRequest,
  replaceAssets as replaceAssetsRequest,
  runAssetCommand as runAssetCommandRequest,
  saveAssetCodeSettings,
  saveCatalog,
  saveLabelSettings,
  withdrawStocktake as withdrawStocktakeRequest,
  updateStocktake as updateStocktakeRequest,
  updateStocktakeDetail as updateStocktakeDetailRequest,
  deleteStocktake as deleteStocktakeRequest
} from '../api/assets.api'
import type { AssetCommand, AssetDraft, AssetOperationRecord, AssetRecord, BusinessRecord, PortalStoreValues } from '../types/assets'
import { connectAssetChangeStream, type AssetChangeStreamHandle } from './asset-change-stream'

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

// The SSE stream is the fast path; this poll only covers a dropped stream or a
// browser that cannot read a streaming response. It fetches changed rows only,
// so it does not re-download the 2.3 MB catalog.
const ASSET_DELTA_INTERVAL_MS = 3_000
// History and business data still use a full read; they are cheaper than the
// catalog and only the receive/return and approval views need them.
const SUPPORT_REFRESH_INTERVAL_MS = 10_000
// Safety net: rebuild the whole catalog periodically in case a delta is missed
// (for example rows removed by a full replacement while the tab was hidden).
const FULL_RECONCILE_INTERVAL_MS = 60_000
// Focus and visibility events fire in bursts while an operator works. Dedupe
// them without delaying the first refresh after the page becomes visible.
const FOCUS_REFRESH_MIN_INTERVAL_MS = 2_000
// A catalog read can return a snapshot created before a completed command.
// Keep the local row authoritative for a short window so that a refresh
// cannot paint the old status back over it.
const LOCAL_MUTATION_GRACE_MS = 15_000
// A write commit can land just after the revision we polled. Re-reading a small
// overlap makes that row visible immediately instead of at the next reconcile;
// duplicate rows are merged by id, so the overlap is harmless. Keep the window
// wider than a slow command transaction: updated_at is taken before commit, so
// a 2s window can step past a row that commits a few seconds later.
const DELTA_OVERLAP_MS = 10_000
// Non-managers get a scoped catalog whose membership can shrink after a return.
// Re-read it on push, throttled only against bursts.
const SCOPED_REFRESH_MIN_INTERVAL_MS = 5_000
let autoRefreshTimer: number | null = null
let autoRefreshConsumers = 0
let autoRefreshInFlight = false
let autoRefreshListenersAttached = false
let assetMutationUnsubscribe: (() => void) | null = null
let lastCatalogLoadedAt = 0
let lastLocalMutationAt = 0
let catalogRevision = ''
// A non-manager's catalog is already filtered server-side, so it has no global
// row count to compare against and no way to learn about rows leaving its scope.
let scopedCatalog = false
let lastScopedRefreshAt = 0
let lastSupportRefreshAt = 0
let deltaSyncInFlight = false
let assetChangeStream: AssetChangeStreamHandle | null = null
let assetDeltaTimer: number | null = null
let supportRefreshTimer: number | null = null
let fullReconcileTimer: number | null = null
const localMutationUntil = new Map<string, number>()
const localDeletionUntil = new Map<string, number>()

const ASSET_MUTATION_CHANNEL = 'asset-portal:asset-data'
const assetMutationListeners = new Set<() => void>()
let assetMutationChannel: BroadcastChannel | null = null
let storageListenerAttached = false

type BroadcastChannelConstructor = typeof BroadcastChannel

const browserBroadcastChannel = (): BroadcastChannelConstructor | null => {
  if (typeof window === 'undefined') return null
  const ctor = (window as Window & { BroadcastChannel?: BroadcastChannelConstructor }).BroadcastChannel
  return typeof ctor === 'function' ? ctor : null
}

const ensureAssetMutationChannel = (): BroadcastChannel | null => {
  if (assetMutationChannel) return assetMutationChannel
  const Channel = browserBroadcastChannel()
  if (!Channel) return null
  assetMutationChannel = new Channel(ASSET_MUTATION_CHANNEL)
  assetMutationChannel.onmessage = (event: MessageEvent) => {
    const payload = event.data as { type?: string } | null
    if (payload?.type !== 'assets-changed') return
    assetMutationListeners.forEach((listener) => listener())
  }
  return assetMutationChannel
}

const notifyAssetMutationListeners = (): void => {
  assetMutationListeners.forEach((listener) => listener())
}

const handleAssetMutationStorage = (event: StorageEvent): void => {
  if (event.key !== ASSET_MUTATION_CHANNEL || !event.newValue) return
  notifyAssetMutationListeners()
}

const publishAssetMutation = (assetIds: string[]): void => {
  try {
    ensureAssetMutationChannel()?.postMessage({ type: 'assets-changed', assetIds, at: Date.now() })
    if (typeof window !== 'undefined') window.localStorage.setItem(ASSET_MUTATION_CHANNEL, String(Date.now()))
  } catch {
    // Cross-tab refresh is best-effort; the local state is already updated.
  }
}

const markLocalMutation = (assetIds: string[]): void => {
  const until = Date.now() + LOCAL_MUTATION_GRACE_MS
  lastLocalMutationAt = Date.now()
  assetIds.forEach((id) => localMutationUntil.set(id, until))
}

const markLocalDeletion = (assetIds: string[]): void => {
  const until = Date.now() + LOCAL_MUTATION_GRACE_MS
  assetIds.forEach((id) => localDeletionUntil.set(id, until))
}

const clearLocalDeletion = (assetIds: string[]): void => {
  assetIds.forEach((id) => localDeletionUntil.delete(id))
}

const clearLocalMutation = (assetIds: string[]): void => {
  assetIds.forEach((id) => localMutationUntil.delete(id))
}

const isLocallyMutated = (assetId: string): boolean => {
  const until = localMutationUntil.get(assetId)
  if (!until) return false
  if (until > Date.now()) return true
  localMutationUntil.delete(assetId)
  return false
}

const isLocallyDeleted = (assetId: string): boolean => {
  const until = localDeletionUntil.get(assetId)
  if (!until) return false
  if (until > Date.now()) return true
  localDeletionUntil.delete(assetId)
  return false
}

/** Clears process-local overrides; useful for isolated tests. */
export const resetAssetLocalOverrides = (): void => {
  localMutationUntil.clear()
  localDeletionUntil.clear()
  pendingOptimisticCommands = 0
  lastLocalMutationAt = 0
  lastCatalogLoadedAt = 0
  catalogRevision = ''
  scopedCatalog = false
  lastScopedRefreshAt = 0
  lastSupportRefreshAt = 0
  deltaSyncInFlight = false
}

const subscribeAssetMutation = (listener: () => void): (() => void) => {
  assetMutationListeners.add(listener)
  ensureAssetMutationChannel()
  if (!storageListenerAttached && typeof window !== 'undefined') {
    window.addEventListener('storage', handleAssetMutationStorage)
    storageListenerAttached = true
  }
  return () => {
    assetMutationListeners.delete(listener)
    if (assetMutationListeners.size === 0 && storageListenerAttached && typeof window !== 'undefined') {
      window.removeEventListener('storage', handleAssetMutationStorage)
      storageListenerAttached = false
    }
  }
}

type AssetCommandOptions = {
  /** Update the visible asset immediately while the authoritative write settles. */
  optimistic?: boolean
  /**
   * Keep the returned promise pending until the authoritative write and the
   * operation ledger refresh finish. Use this for explicit user submissions
   * where the success message and the closing dialog must describe a committed
   * write, not just the optimistic patch.
   */
  awaitCommit?: boolean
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
  // A catalog read that overlaps an optimistic command would paint the old
  // status back over the row. The command response updates the affected rows;
  // the next refresh can load the authoritative catalog once it settles. An
  // explicit force read is different: callers use it after approval/request
  // writes and must observe the server state instead of silently doing nothing.
  if (!force && pendingOptimisticCommands > 0 && state.assetsLoaded) return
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
        updateAssetState(asAssetRecords(catalog.items).filter((item) => !isLocallyDeleted(item.id)))
        state.disposedCount = Math.max(0, Number(catalog.disposedCount || 0))
        state.assetsLoaded = true
        lastCatalogLoadedAt = Date.now()
        catalogRevision = catalog.version || ''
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
    // A catalog read that started before the command must not paint the
    // pre-command row back over the optimistic patch.
    if (isLocallyMutated(item.id)) return current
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

/**
 * Applies an immediate local patch for operations owned by another feature
 * (for example asset disposal) and returns a rollback that restores the rows
 * if the authoritative request fails.
 */
const patchAssets = (assetIds: string[], patch: Record<string, unknown>): (() => void) => {
  const selected = new Set(assetIds)
  const previous = state.assets.filter((item) => selected.has(item.id)).map((item) => ({ ...item }))
  if (!previous.length) return () => undefined
  assetsRequestVersion += 1
  markLocalMutation(assetIds)
  replaceAssets(previous.map((item) => ({ ...item, ...patch })))
  return () => {
    assetsRequestVersion += 1
    replaceAssets(previous)
  }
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
    : action === 'borrow'
      ? 'assetBorrow'
      : action === 'handover'
        && fields.handoverType !== '公共交接'
        && fields.receiverSubject !== 'asset:public-area'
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

const editableAssetFields = new Set([
  'company', 'companyUnionId', 'department', 'departmentUnionId', 'name', 'category', 'type',
  'custodian', 'brand', 'model', 'ownerCompany', 'location', 'price', 'purchaseDate',
  'purchaseMethod', 'orderNo', 'unit', 'rent', 'note'
])

const receiptSnapshotFields = [
  'owner', 'ownerSubject', 'company', 'companyUnionId', 'department', 'departmentUnionId',
  'location', 'status', 'receiveDate', 'borrowDate', 'expectedReturnDate'
] as const

const snapshotKey = (field: string): string => `handoverPrevious${field.charAt(0).toUpperCase()}${field.slice(1)}`

const receiptSnapshotPatch = (item: AssetRecord): Record<string, unknown> => Object.fromEntries(
  receiptSnapshotFields.map((field) => [snapshotKey(field), String(item[field] ?? '')])
)

const receiptRestorePatch = (item: AssetRecord): Record<string, unknown> => {
  const patch = Object.fromEntries(
    receiptSnapshotFields
      .filter((field) => item[snapshotKey(field)] !== undefined)
      .map((field) => [field, String(item[snapshotKey(field)] ?? '')])
  )
  if (patch.status !== undefined) patch.legacyStatusDisplay = patch.status
  return patch
}

const fieldText = (fields: Record<string, unknown>, key: string, current: unknown): string =>
  fields[key] === undefined || fields[key] === null ? String(current ?? '') : String(fields[key] ?? '')

const perAssetField = (fields: Record<string, unknown>, key: string, assetId: string): unknown => {
  const values = fields[key]
  if (!values || typeof values !== 'object' || Array.isArray(values)) return undefined
  return (values as Record<string, unknown>)[assetId]
}

const optimisticReceiveItem = (item: AssetRecord, fields: Record<string, unknown>): AssetRecord => {
  const publicReceive = fields.publicReceive === true
    || fields.receiveType === '公共领用'
    || fields.receiverSubject === 'asset:public-area'
  const requiresSignature = commandRequiresSignature('receive', fields)
  if (requiresSignature) {
    // Ownership transfers on signature only; keep the row with its previous holder
    // and stage the assignment the way the backend does.
    return {
      ...item,
      ...receiptSnapshotPatch(item),
      status: '领用待签字',
      legacyStatusDisplay: '领用待签字',
      pendingReceipt: {
        action: 'receive',
        owner: publicReceive ? '公共领用' : fieldText(fields, 'receiver', item.owner),
        ownerSubject: publicReceive ? 'asset:public-area' : fieldText(fields, 'receiverSubject', item.ownerSubject),
        company: fieldText(fields, 'company', item.company),
        companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
        department: fieldText(fields, 'department', item.department),
        departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
        location: fieldText(fields, 'location', item.location).trim() || item.location,
        email: publicReceive ? '' : fieldText(fields, 'email', fieldText(fields, 'receiverEmail', item.email)),
        note: fieldText(fields, 'note', item.note),
        receiveDate: String(fields.date ?? ''),
        receiveType: publicReceive ? '公共领用' : '个人领用',
        publicReceive,
        legacyUseType: publicReceive ? 2 : 1
      }
    }
  }
  const status = '领用'
  return {
    ...item,
    status,
    legacyStatusDisplay: status,
    owner: publicReceive ? '公共领用' : fieldText(fields, 'receiver', item.owner),
    ownerSubject: publicReceive ? 'asset:public-area' : fieldText(fields, 'receiverSubject', item.ownerSubject),
    company: fieldText(fields, 'company', item.company),
    companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
    department: fieldText(fields, 'department', item.department),
    departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
    location: fieldText(fields, 'location', item.location).trim() || item.location,
    receiveDate: String(fields.date ?? ''),
    receiveType: publicReceive ? '公共领用' : '个人领用',
    publicReceive,
    legacyUseType: publicReceive ? 2 : 1,
    email: publicReceive ? '' : fieldText(fields, 'email', fieldText(fields, 'receiverEmail', item.email)),
    note: fieldText(fields, 'note', item.note)
  }
}

const optimisticBorrowItem = (item: AssetRecord, fields: Record<string, unknown>): AssetRecord => {
  const requiresSignature = commandRequiresSignature('borrow', fields)
  const expectedReturnDate = String(perAssetField(fields, 'expectedReturnDates', item.id)
    ?? fields.expectedReturnDate
    ?? item.expectedReturnDate
    ?? '')
  if (requiresSignature) {
    return {
      ...item,
      ...receiptSnapshotPatch(item),
      status: '借用待签字',
      legacyStatusDisplay: '借用待签字',
      pendingReceipt: {
        action: 'borrow',
        owner: fieldText(fields, 'borrower', item.owner),
        ownerSubject: fieldText(fields, 'borrowerSubject', item.ownerSubject),
        company: fieldText(fields, 'company', item.company),
        companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
        department: fieldText(fields, 'department', item.department),
        departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
        location: fieldText(fields, 'location', item.location).trim() || item.location,
        email: fieldText(fields, 'email', fieldText(fields, 'borrowerEmail', item.email)),
        note: fieldText(fields, 'note', item.note),
        borrowDate: String(fields.date ?? ''),
        expectedReturnDate
      }
    }
  }
  const status = '借用'
  return {
    ...item,
    status,
    legacyStatusDisplay: status,
    owner: fieldText(fields, 'borrower', item.owner),
    ownerSubject: fieldText(fields, 'borrowerSubject', item.ownerSubject),
    company: fieldText(fields, 'company', item.company),
    companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
    department: fieldText(fields, 'department', item.department),
    departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
    location: fieldText(fields, 'location', item.location).trim() || item.location,
    borrowDate: String(fields.date ?? ''),
    expectedReturnDate,
    email: fieldText(fields, 'email', fieldText(fields, 'borrowerEmail', item.email)),
    note: fieldText(fields, 'note', item.note)
  }
}

const optimisticHandoverItem = (item: AssetRecord, fields: Record<string, unknown>): AssetRecord => {
  const publicHandover = fields.handoverType === '公共交接' || fields.receiverSubject === 'asset:public-area'
  const requiresSignature = !publicHandover && commandRequiresSignature('handover', fields)
  if (requiresSignature) {
    return {
      ...item,
      ...receiptSnapshotPatch(item),
      status: '交接待签字',
      legacyStatusDisplay: '交接待签字',
      pendingReceipt: {
        action: 'handover',
        owner: fieldText(fields, 'receiver', item.owner),
        ownerSubject: fieldText(fields, 'receiverSubject', item.ownerSubject),
        company: fieldText(fields, 'company', item.company),
        companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
        department: fieldText(fields, 'department', item.department),
        departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
        location: fieldText(fields, 'location', item.location).trim() || item.location,
        email: fieldText(fields, 'email', ''),
        note: fieldText(fields, 'note', item.note),
        handoverDate: String(fields.date ?? ''),
        handoverType: String(fields.handoverType || '员工交接')
      }
    }
  }
  const status = '领用'
  return {
    ...item,
    status,
    legacyStatusDisplay: status,
    owner: publicHandover ? '公共区域' : fieldText(fields, 'receiver', item.owner),
    ownerSubject: publicHandover ? 'asset:public-area' : fieldText(fields, 'receiverSubject', item.ownerSubject),
    company: fieldText(fields, 'company', item.company),
    companyUnionId: fieldText(fields, 'companyUnionId', item.companyUnionId),
    department: fieldText(fields, 'department', item.department),
    departmentUnionId: fieldText(fields, 'departmentUnionId', item.departmentUnionId),
    location: fieldText(fields, 'location', item.location).trim() || item.location,
    handoverDate: String(fields.date ?? ''),
    handoverType: String(fields.handoverType || '员工交接')
  }
}

const optimisticEditPatch = (fields: Record<string, unknown>): Record<string, unknown> => {
  const patch = Object.fromEntries(
    Object.entries(fields).filter(([key, value]) => editableAssetFields.has(key) && value !== undefined)
  )
  if (Object.prototype.hasOwnProperty.call(patch, 'category')) patch.type = patch.category
  return patch
}

const optimisticCommandItems = (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): AssetRecord[] => {
  if (action === 'delete') return []
  const selected = new Set(assetIds)
  const items = state.assets.filter((item) => selected.has(item.id))
  const location = String(fields.location || '').trim()
  const date = String(fields.date || '').trim()
  switch (action) {
    case 'receive':
      return items.map((item) => optimisticReceiveItem(item, fields))
    case 'borrow':
      return items.map((item) => optimisticBorrowItem(item, fields))
    case 'handover':
      return items.map((item) => optimisticHandoverItem(item, fields))
    case 'return':
      return items.map((item) => ({
        ...item,
        status: '空闲',
        legacyStatusDisplay: '空闲',
        owner: '未分配',
        ownerSubject: '',
        department: '',
        email: '',
        location: location || item.location,
        receiveDate: '',
        returnDate: date || item.returnDate
      }))
    case 'borrow-return':
      return items.map((item) => ({
        ...item,
        status: '空闲',
        legacyStatusDisplay: '空闲',
        owner: '未分配',
        ownerSubject: '',
        department: '',
        email: '',
        location: location || item.location,
        borrowDate: '',
        expectedReturnDate: '',
        returnDate: date || item.returnDate
      }))
    case 'handover-sign':
      return items.map((item) => ({ ...item, status: '领用', legacyStatusDisplay: '领用' }))
    case 'handover-cancel':
    case 'handover-reject':
    case 'receipt-reject':
    case 'receipt-cancel':
      return items.map((item) => ({ ...item, ...receiptRestorePatch(item) }))
    case 'receipt-sign':
      return items.map((item) => {
        const status = item.status === '借用待签字' ? '借用' : '领用'
        return { ...item, status, legacyStatusDisplay: status }
      })
    case 'borrow-delay':
      return items.map((item) => ({
        ...item,
        expectedReturnDate: String(fields.expectedReturnDate || item.expectedReturnDate || '')
      }))
    case 'repair-start':
      return items.map((item) => ({
        ...item,
        status: '维修中',
        legacyStatusDisplay: '维修中',
        repairPreviousStatus: item.status,
        repairStartedAt: date
      }))
    case 'repair-complete':
      return items.map((item) => ({
        ...item,
        status: String(fields.restoreStatus || item.repairPreviousStatus || '空闲'),
        legacyStatusDisplay: String(fields.restoreStatus || item.repairPreviousStatus || '空闲'),
        repairPreviousStatus: undefined,
        repairStartedAt: undefined
      }))
    case 'cancel-inbound':
      return items.map((item) => ({ ...item, inboundStatus: '已取消' }))
    case 'edit':
    case 'batch-edit': {
      const patch = optimisticEditPatch(fields)
      return items.map((item) => ({ ...item, ...patch }))
    }
    case 'update-import': {
      const operations = fields.operations
      if (!operations || typeof operations !== 'object' || Array.isArray(operations)) return []
      return items.map((item) => {
        const perAsset = (operations as Record<string, unknown>)[item.id]
        const patch = perAsset && typeof perAsset === 'object' && !Array.isArray(perAsset)
          ? optimisticEditPatch(perAsset as Record<string, unknown>)
          : {}
        return { ...item, ...patch }
      })
    }
    case 'receive-import': {
      const operations = fields.operations
      if (!operations || typeof operations !== 'object' || Array.isArray(operations)) return []
      return items.map((item) => {
        const perAsset = (operations as Record<string, unknown>)[item.id]
        return perAsset && typeof perAsset === 'object' && !Array.isArray(perAsset)
          ? optimisticReceiveItem(item, perAsset as Record<string, unknown>)
          : item
      })
    }
    default:
      return []
  }
}

const optimisticOperationType = (action: AssetCommand): AssetOperationRecord['type'] | null => {
  switch (action) {
    case 'receive': return 'RECEIVE'
    case 'return': return 'RETURN'
    case 'borrow': return 'BORROW'
    case 'borrow-return': return 'BORROW_RETURN'
    case 'handover': return 'HANDOVER'
    default: return null
  }
}

const operationPrefix: Record<string, string> = { RECEIVE: 'LY', RETURN: 'TK', BORROW: 'JY', BORROW_RETURN: 'GH', HANDOVER: 'JJ' }

/** Same shape as the server's 10-char operation suffix, kept only until the write settles. */
const localOperationSuffix = (): string => {
  const bytes = new Uint8Array(5)
  if (typeof crypto !== 'undefined' && typeof crypto.getRandomValues === 'function') crypto.getRandomValues(bytes)
  else for (let index = 0; index < bytes.length; index += 1) bytes[index] = Math.floor(Math.random() * 256)
  return Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('').toUpperCase()
}

type OptimisticOperationMutation = {
  added: AssetOperationRecord[]
  updated: Array<{ id: string; previous: AssetOperationRecord; next: AssetOperationRecord }>
}

const optimisticOperationRecords = (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): OptimisticOperationMutation => {
  const type = optimisticOperationType(action)
  if (type) {
    const selected = new Set(assetIds)
    const date = String(fields.date || new Date().toISOString().slice(0, 10))
    const compactDate = date.replace(/\D/g, '').slice(0, 8)
    const prefix = operationPrefix[type] || 'CZ'
    const now = new Date().toISOString()
    const publicReceive = action === 'receive' && (fields.publicReceive === true || fields.receiveType === '公共领用')
    const publicHandover = action === 'handover' && (fields.handoverType === '公共交接' || fields.receiverSubject === 'asset:public-area')
    const needsSignature = commandRequiresSignature(action, fields)
    const keepsPreviousParty = action === 'return' || action === 'borrow-return'
    const nextParty = publicReceive ? '公共领用'
      : publicHandover ? '公共区域'
        : action === 'borrow' ? String(fields.borrower || '') : String(fields.receiver || '')
    const nextPartySubject = publicReceive || publicHandover ? 'asset:public-area'
      : action === 'borrow' ? String(fields.borrowerSubject || '') : String(fields.receiverSubject || '')
    const nextStatus = keepsPreviousParty ? '空闲'
      : action === 'receive' ? (needsSignature ? '领用待签字' : '领用')
        : action === 'borrow' ? (needsSignature ? '借用待签字' : '借用')
          : needsSignature ? '交接待签字' : '领用'
    const operationStatus = keepsPreviousParty ? '已完成'
      : needsSignature ? '待签字'
        : action === 'borrow' ? '待归还' : '已完成'
    const added = state.assets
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
        operator: String(fields.operator || ''),
        party: keepsPreviousParty ? String(item.owner || '') : nextParty || String(item.owner || ''),
        partySubject: keepsPreviousParty ? String(item.ownerSubject || '') : nextPartySubject || String(item.ownerSubject || ''),
        company: keepsPreviousParty ? String(item.company || '') : String(fields.company || item.company || ''),
        department: keepsPreviousParty ? String(item.department || '') : String(fields.department || item.department || ''),
        location: String(fields.location || item.location || ''),
        note: String(fields.note || ''),
        expectedReturnDate: action === 'borrow'
          ? String(perAssetField(fields, 'expectedReturnDates', item.id) ?? item.expectedReturnDate ?? '')
          : keepsPreviousParty ? '' : String(item.expectedReturnDate || ''),
        assetStatusBefore: String(item.status || ''),
        assetStatusAfter: nextStatus,
        previousParty: String(item.owner || ''),
        previousPartySubject: String(item.ownerSubject || ''),
        previousCompany: String(item.company || ''),
        previousDepartment: String(item.department || ''),
        previousLocation: String(item.location || '')
      })) as AssetOperationRecord[]
    return { added, updated: [] }
  }

  const updated: OptimisticOperationMutation['updated'] = []
  const now = new Date().toISOString()
  const operationId = String(fields.operationId || '')
  const patchLatest = (match: (record: AssetOperationRecord) => boolean, patch: (record: AssetOperationRecord) => Record<string, unknown>): void => {
    const record = state.operations.find(match)
    if (!record) return
    updated.push({ id: record.id, previous: { ...record }, next: { ...record, ...patch(record) } })
  }
  for (const assetId of assetIds) {
    switch (action) {
      case 'receipt-sign':
        patchLatest((record) => record.assetId === assetId && record.status === '待签字' && record.type !== 'HANDOVER',
          (record) => ({ status: record.type === 'BORROW' ? '待归还' : '已签字', signedAt: now }))
        break
      case 'receipt-reject':
        patchLatest((record) => record.assetId === assetId && record.status === '待签字' && record.type !== 'HANDOVER',
          () => ({ status: '已打回', rejectedAt: now, rejectionReason: String(fields.reason || '') }))
        break
      case 'receipt-cancel':
        patchLatest((record) => record.assetId === assetId && record.status === '待签字' && record.type !== 'HANDOVER'
          && (!operationId || record.id === operationId),
        () => ({ status: '已终止', cancelledAt: now }))
        break
      case 'handover-sign':
        patchLatest((record) => record.assetId === assetId && record.type === 'HANDOVER' && record.status === '待签字',
          () => ({ status: '已完成', signedAt: now }))
        break
      case 'handover-cancel':
        patchLatest((record) => record.assetId === assetId && record.type === 'HANDOVER' && record.status === '待签字'
          && (!operationId || record.id === operationId),
        () => ({ status: '已取消', cancelledAt: now }))
        break
      case 'handover-reject':
        patchLatest((record) => record.assetId === assetId && record.type === 'HANDOVER' && record.status === '待签字'
          && (!operationId || record.id === operationId),
        () => ({ status: '已打回', rejectedAt: now, rejectionReason: String(fields.reason || '') }))
        break
      case 'borrow-delay':
        patchLatest((record) => record.assetId === assetId && record.type === 'BORROW' && record.status === '待归还',
          () => ({ expectedReturnDate: String(fields.expectedReturnDate || '') }))
        break
      case 'cancel-inbound':
        patchLatest((record) => record.assetId === assetId && record.type === 'INBOUND' && record.status === '已完成',
          () => ({ status: '已取消', cancelledAt: now }))
        break
      default:
        break
    }
  }
  return { added: [], updated }
}

const applyOptimisticOperationMutation = (mutation: OptimisticOperationMutation): void => {
  if (mutation.added.length) state.operations = [...mutation.added, ...state.operations]
  if (!mutation.updated.length) return
  const nextById = new Map(mutation.updated.map((entry) => [entry.id, entry.next]))
  state.operations = state.operations.map((record) => nextById.get(record.id) || record)
}

const rollbackOptimisticOperationMutation = (mutation: OptimisticOperationMutation): void => {
  if (mutation.added.length) {
    const ids = new Set(mutation.added.map((record) => record.id))
    state.operations = state.operations.filter((record) => !ids.has(record.id))
  }
  if (!mutation.updated.length) return
  const previousById = new Map(mutation.updated.map((entry) => [entry.id, entry.previous]))
  state.operations = state.operations.map((record) => previousById.get(record.id) || record)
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
  // Discard catalog reads that started before this write; the optimistic row
  // below is newer than any response those requests can still deliver.
  assetsRequestVersion += 1
  assetIds.forEach((id) => commandVersions.set(id, commandVersion))
  const previous = options.optimistic
    ? state.assets.filter((item) => assetIds.includes(item.id)).map((item) => ({ ...item }))
    : []
  const optimisticOperations = options.optimistic
    ? optimisticOperationRecords(action, assetIds, fields)
    : { added: [], updated: [] }
  const optimistic = options.optimistic ? optimisticCommandItems(action, assetIds, fields) : []
  if (options.optimistic) applyOptimisticOperationMutation(optimisticOperations)
  if (options.optimistic) markLocalMutation(assetIds)
  if (action === 'delete' && options.optimistic) {
    markLocalDeletion(assetIds)
    const removed = new Set(assetIds)
    state.assets = state.assets.filter((item) => !removed.has(item.id))
  } else if (optimistic.length) {
    replaceAssets(optimistic)
  }
  if (options.optimistic) pendingOptimisticCommands += 1

  const request = (async (): Promise<void> => {
    try {
      const items = await runAssetCommandRequest(action, assetIds, fields)
      // A newer command for the same asset owns the visible state. This keeps a
      // slow AMS response from reverting a later user action.
      const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
      if (!current) {
        removeOperations(optimisticOperations.added)
        clearLocalDeletion(assetIds)
        return
      }
      assetsRequestVersion += 1
      if (action === 'delete') {
        const removed = new Set(assetIds)
        state.assets = state.assets.filter((item) => !removed.has(item.id))
      } else {
        replaceAssets(items)
      }
      // A slow write can outlive the grace period that started with the
      // optimistic patch. The response itself is authoritative, so release the
      // row instead of extending the guard: otherwise a catalog read that
      // arrives after the commit is ignored and the list keeps the old status
      // until the next full reconcile or a manual refresh.
      clearLocalMutation(assetIds)
      publishAssetMutation(assetIds)

      // The command response contains every affected asset. Do not reload the
      // full catalog here; that request also performs directory enrichment for
      // every asset. The operation ledger is the source of truth for the
      // receive/return history: callers that need to show the committed result
      // wait for it, while background optimistic callers keep their old
      // non-blocking behavior.
      if (options.awaitCommit) await reloadOperations()
      else void reloadOperations()
    } finally {
      if (options.optimistic) pendingOptimisticCommands = Math.max(0, pendingOptimisticCommands - 1)
    }
  })()

  const rollback = (error: unknown): void => {
    const current = assetIds.every((id) => commandVersions.get(id) === commandVersion)
    if (current && previous.length) {
      assetsRequestVersion += 1
      replaceAssets(previous)
      markLocalMutation(assetIds)
    }
    clearLocalDeletion(assetIds)
    rollbackOptimisticOperationMutation(optimisticOperations)
    options.onError?.(error)
  }

  if (!options.optimistic) return request

  if (options.awaitCommit) {
    try {
      await request
    } catch (error) {
      rollback(error)
      throw error
    }
    return
  }

  // Resolve the caller immediately after the local state changes. The write
  // continues in the background and reconciles with the authoritative AMS
  // response when it completes.
  void request.catch(rollback)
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

const updateStocktakeDetail = async (id: string, value: Parameters<typeof updateStocktakeDetailRequest>[1]): Promise<void> => {
  state.business.stocktakes = await updateStocktakeDetailRequest(id, value)
}

const deleteStocktake = async (id: string): Promise<void> => {
  state.business.stocktakes = await deleteStocktakeRequest(id)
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

const reviewStocktakeAssets = async (stocktakeId: string, assetIds: string[], decision: 'APPROVED' | 'REJECTED' | 'PENDING', reason?: string): Promise<void> => {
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

const refreshAssetData = async (force = true): Promise<void> => {
  if (autoRefreshInFlight || deltaSyncInFlight || pendingOptimisticCommands > 0 || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  // Activation and focus happen frequently while an operator is working. Only
  // dedupe the burst; do not wait for the 10s interval, otherwise a tab that
  // was hidden for a while still shows another operator's stale status.
  if (!force && (Date.now() - lastLocalMutationAt < LOCAL_MUTATION_GRACE_MS
    || Date.now() - lastCatalogLoadedAt < FOCUS_REFRESH_MIN_INTERVAL_MS)) return
  autoRefreshInFlight = true
  try {
    // A background refresh must always bypass the short read cache. This is
    // what lets a web tab see changes submitted from Feishu, and vice versa.
    await Promise.all([
      loadAssets(true, true),
      loadOperations(true, true),
      loadBusiness(true, true)
    ])
  } finally {
    autoRefreshInFlight = false
  }
}

const revisionWithOverlap = (revision: string): string => {
  const parsed = Date.parse(revision)
  return Number.isFinite(parsed) ? new Date(parsed - DELTA_OVERLAP_MS).toISOString() : revision
}

/**
 * Pulls the rows changed since the last revision. Push is the fast path (SSE);
 * the 3s poll is the fallback. Non-managers re-read their scoped list because a
 * return removes the row from their scope instead of updating it in place.
 */
const syncAssetCatalogChanges = async (push = false): Promise<void> => {
  if (deltaSyncInFlight || autoRefreshInFlight || pendingOptimisticCommands > 0) return
  if (!state.assetsLoaded || !catalogRevision) return
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  deltaSyncInFlight = true
  try {
    if (scopedCatalog) {
      if (!push && Date.now() - lastScopedRefreshAt < SCOPED_REFRESH_MIN_INTERVAL_MS) return
      lastScopedRefreshAt = Date.now()
      await loadAssets(true, true)
      return
    }
    const changes = await fetchAssetChanges(revisionWithOverlap(catalogRevision))
    if (changes.skipDelta) {
      // Scoped catalog: its visible set is small, so a plain read is cheap and
      // correctly reflects rows that left the user's scope.
      scopedCatalog = true
      if (push) {
        lastScopedRefreshAt = Date.now()
        await loadAssets(true, true)
      }
      return
    }
    if (changes.resetRequired || changes.hasMore || !changes.version) {
      await loadAssets(true, true)
      return
    }
    const items = asAssetRecords(changes.items).filter((item) => !isLocallyDeleted(item.id))
    if (items.length) replaceAssets(items)
    // Rows disappear only through deletion or moving to 已处置. The delta cannot
    // express either, so reconcile with a full read when the count disagrees.
    if (Number(changes.total) !== state.assets.length) {
      await loadAssets(true, true)
      return
    }
    catalogRevision = changes.version
    lastCatalogLoadedAt = Date.now()
  } catch {
    // Keep the previous revision; the next tick retries the same window.
  } finally {
    deltaSyncInFlight = false
  }
}

const refreshSupportingData = async (force = false): Promise<void> => {
  if (autoRefreshInFlight || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  if (!force && deltaSyncInFlight) return
  // A push usually accompanies an asset delta, but it also refreshes request
  // and operation rows, which the delta cannot describe. Coalesce bursts only.
  if (force && Date.now() - lastSupportRefreshAt < 1_000) return
  lastSupportRefreshAt = Date.now()
  autoRefreshInFlight = true
  try {
    await Promise.all([loadOperations(true, true), loadBusiness(true, true)])
  } finally {
    autoRefreshInFlight = false
  }
}

/** Lightweight refresh used when another tab reports an asset mutation. */
const refreshAssetSnapshot = async (): Promise<void> => {
  if (autoRefreshInFlight || pendingOptimisticCommands > 0 || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  autoRefreshInFlight = true
  try {
    await loadAssets(true, true)
  } finally {
    autoRefreshInFlight = false
  }
}

const stopAutoRefresh = (): void => {
  if (autoRefreshTimer !== null) {
    clearInterval(autoRefreshTimer)
    autoRefreshTimer = null
  }
  if (assetDeltaTimer !== null) {
    clearInterval(assetDeltaTimer)
    assetDeltaTimer = null
  }
  if (supportRefreshTimer !== null) {
    clearInterval(supportRefreshTimer)
    supportRefreshTimer = null
  }
  if (fullReconcileTimer !== null) {
    clearInterval(fullReconcileTimer)
    fullReconcileTimer = null
  }
  stopAssetChangeStream()
  if (autoRefreshListenersAttached && typeof window !== 'undefined') {
    document.removeEventListener('visibilitychange', handleVisibilityChange)
    window.removeEventListener('focus', handleWindowFocus)
    autoRefreshListenersAttached = false
  }
  assetMutationUnsubscribe?.()
  assetMutationUnsubscribe = null
  assetMutationChannel?.close()
  assetMutationChannel = null
}

const startAutoRefresh = (): void => {
  if (autoRefreshTimer !== null || typeof window === 'undefined') return
  assetMutationUnsubscribe = subscribeAssetMutation(() => { void refreshAssetSnapshot() })
  startAssetChangeStream()
  autoRefreshTimer = window.setInterval(() => { void syncAssetCatalogChanges() }, ASSET_DELTA_INTERVAL_MS)
  assetDeltaTimer = autoRefreshTimer
  supportRefreshTimer = window.setInterval(() => { void refreshSupportingData() }, SUPPORT_REFRESH_INTERVAL_MS)
  fullReconcileTimer = window.setInterval(() => { void refreshAssetData() }, FULL_RECONCILE_INTERVAL_MS)
  document.addEventListener('visibilitychange', handleVisibilityChange)
  window.addEventListener('focus', handleWindowFocus)
  autoRefreshListenersAttached = true
}

const startAssetChangeStream = (): void => {
  if (assetChangeStream || typeof window === 'undefined') return
  // Any operator or Feishu write triggers this; the callback pulls the asset
  // delta plus the request/operation rows that the delta cannot describe.
  assetChangeStream = connectAssetChangeStream(() => {
    void syncAssetCatalogChanges(true)
    void refreshSupportingData(true)
  })
}

const stopAssetChangeStream = (): void => {
  assetChangeStream?.close()
  assetChangeStream = null
}

function handleVisibilityChange(): void {
  if (document.visibilityState === 'visible') {
    startAssetChangeStream()
    void syncAssetCatalogChanges(true)
    void refreshAssetData(false)
  } else {
    stopAssetChangeStream()
  }
}

function handleWindowFocus(): void {
  void syncAssetCatalogChanges(true)
  void refreshAssetData(false)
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
      if (state.assetsLoaded || state.operationsLoaded || state.businessLoaded) void refreshAssetData(false)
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
    refreshAssetDelta: syncAssetCatalogChanges,
    create,
    copy,
    importMany,
    replaceAll,
    command,
    patchAssets,
    saveCatalogValue,
    saveCodeRules,
    saveLabels,
    createStocktake,
    updateStocktake,
    updateStocktakeDetail,
    deleteStocktake,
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
