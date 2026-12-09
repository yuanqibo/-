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
  fetchRecentAssetOperations,
  fetchAssetCatalog,
  fetchAssetChanges,
  fetchBusinessData,
  fetchPortalStore,
  importAssets as importAssetsRequest,
  replaceAssets as replaceAssetsRequest,
  runAssetCommand as runAssetCommandRequest,
  saveAssetCodeSettings,
  saveCategoryNotifySettings,
  saveCatalog,
  saveLabelSettings,
  withdrawStocktake as withdrawStocktakeRequest,
  updateStocktake as updateStocktakeRequest,
  updateStocktakeDetail as updateStocktakeDetailRequest,
  deleteStocktake as deleteStocktakeRequest
} from '../api/assets.api'
import type { AssetCommand, AssetDraft, AssetOperationRecord, AssetRecord, BusinessRecord, CategoryNotifyConfig, PortalStoreValues } from '../types/assets'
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
let assetsPendingStartedAt = 0
let assetsRequestVersion = 0
let operationsPending: Promise<void> | null = null
let operationsPendingStartedAt = 0
let operationsRequestVersion = 0
let businessPending: Promise<void> | null = null
let businessPendingStartedAt = 0
let businessRequestVersion = 0
let storePending: Promise<void> | null = null
let storePendingStartedAt = 0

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
// An embedded WebView can suspend timers while a fetch is still pending. The
// HTTP timeout then never fires and the old promise never resolves. Treat a
// lock that has not moved for this long as abandoned so returning to the page
// does not require a full reload to resume refreshing.
const REQUEST_STALE_MS = 45_000
// Supporting-data polling reuses a request that is still this fresh instead of
// starting another one. On a slow mobile link, replacing every in-flight ledger
// read every 10s meant no response ever survived long enough to be applied.
const SUPPORT_PENDING_REUSE_MS = 12_000
// A mobile WebView can report `hidden` while it is actually the page the user
// is looking at. Do not stop background reads completely in that state; keep a
// slow fallback so a committed return still appears without reopening the page.
const HIDDEN_DELTA_INTERVAL_MS = 15_000
const HIDDEN_SUPPORT_REFRESH_INTERVAL_MS = 30_000
// Touching the page is the most reliable visibility signal in an embedded
// WebView, so refresh immediately on interaction instead of waiting for a poll.
const INTERACTION_REFRESH_MIN_INTERVAL_MS = 3_000
let autoRefreshTimer: number | null = null
let autoRefreshConsumers = 0
let autoRefreshInFlight = false
let autoRefreshStartedAt = 0
let autoRefreshGeneration = 0
// Supporting reads (ledger/business) are independent from the asset delta. They
// used to share `autoRefreshInFlight`, so a slow 10s ledger request suppressed
// every 3s asset poll and the return row stayed stale until a manual reload.
let supportRefreshInFlight = false
let supportRefreshStartedAt = 0
let supportRefreshGeneration = 0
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
let lastDeltaSyncFinishedAt = 0
let lastInteractionRefreshAt = 0
let deltaSyncInFlight = false
let deltaSyncStartedAt = 0
let deltaSyncGeneration = 0
// A command-triggered ledger refresh must stay authoritative while background
// polls are running. Without this, a later poll could win the request-version
// race and a slow response could drop the newly committed return row.
let operationsCommandRefresh: Promise<void> | null = null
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

const isLocallyProtected = (assetId: string): boolean =>
  pendingOptimisticAssetIds.has(assetId) || isLocallyMutated(assetId)

const isLocallyDeleted = (assetId: string): boolean => {
  const until = localDeletionUntil.get(assetId)
  if (!until) return false
  if (until > Date.now()) return true
  localDeletionUntil.delete(assetId)
  return false
}

/** Clears process-local overrides; useful for isolated tests. */
export const resetAssetLocalOverrides = (): void => {
  state.assets = []
  state.disposedCount = 0
  state.operations = []
  state.business = {}
  state.store = {}
  state.loading = false
  state.initialized = false
  state.errorMessage = ''
  state.assetsLoaded = false
  state.operationsLoaded = false
  state.businessLoaded = false
  state.storeLoaded = false
  pendingRequests = 0
  assetsPending = null
  operationsPending = null
  businessPending = null
  storePending = null
  localMutationUntil.clear()
  localDeletionUntil.clear()
  pendingOptimisticAssetIds.clear()
  lastLocalMutationAt = 0
  lastCatalogLoadedAt = 0
  catalogRevision = ''
  scopedCatalog = false
  lastScopedRefreshAt = 0
  lastSupportRefreshAt = 0
  lastDeltaSyncFinishedAt = 0
  lastInteractionRefreshAt = 0
  deltaSyncInFlight = false
  deltaSyncStartedAt = 0
  deltaSyncGeneration += 1
  autoRefreshInFlight = false
  autoRefreshStartedAt = 0
  autoRefreshGeneration += 1
  supportRefreshInFlight = false
  supportRefreshStartedAt = 0
  supportRefreshGeneration += 1
  assetsPendingStartedAt = 0
  operationsPendingStartedAt = 0
  businessPendingStartedAt = 0
  storePendingStartedAt = 0
  operationsFreshAfter = 0
  operationsCommandRefresh = null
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
// Protect only the rows owned by an in-flight optimistic command. Blocking the
// whole catalog while one write is pending made every other asset freeze for
// as long as the slowest command (up to the HTTP timeout).
const pendingOptimisticAssetIds = new Set<string>()
// A ledger read that started before a command committed can return the old
// operation list after the post-command refresh has already applied the new
// row. Track the commit barrier so such stale responses are discarded.
let operationsFreshAfter = 0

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
  // Catalog reads never wait for an unrelated in-flight command. Rows owned by
  // a pending optimistic command are protected one by one inside
  // updateAssetState, so the rest of the list keeps refreshing.
  if (state.assetsLoaded && !force) return
  if (assetsPending && !force && Date.now() - assetsPendingStartedAt < REQUEST_STALE_MS) return assetsPending
  const requestVersion = ++assetsRequestVersion
  assetsPendingStartedAt = Date.now()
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

const mergeOperationRecords = (
  current: AssetOperationRecord[],
  incoming: AssetOperationRecord[]
): AssetOperationRecord[] => {
  const sortRecords = (records: AssetOperationRecord[]): AssetOperationRecord[] => records.sort((left, right) =>
    String(right.createdAt || right.date || '').localeCompare(String(left.createdAt || left.date || ''))
    || String(right.id).localeCompare(String(left.id)))
  const byId = new Map<string, AssetOperationRecord>()
  // A temporary row is superseded only by a server row that was not already in
  // the ledger when the command started. Matching on asset/type alone was too
  // broad: an older receive/return of the same asset could delete the new
  // optimistic row before its committed row reached the latest page.
  const supersededOptimistic = (record: AssetOperationRecord): boolean => {
    if (record.optimistic !== true) return false
    const baseline = new Set(record.optimisticBaselineIds || [])
    return incoming.some((candidate) => candidate.optimistic !== true
      && candidate.assetId === record.assetId
      && candidate.type === record.type
      && !baseline.has(candidate.id))
  }
  incoming.forEach((record) => byId.set(record.id, record))
  current.forEach((record) => {
    // Keep the temporary row visible until the committed row actually arrives.
    // This also clears it when the explicit cleanup callback could not run
    // because an earlier command refresh failed.
    if (supersededOptimistic(record)) return
    if (!byId.has(record.id)) byId.set(record.id, record)
  })
  return sortRecords(Array.from(byId.values()))
}

/** Full ledger replacement that still preserves a just-submitted temporary row. */
const mergeFullOperationRecords = (
  server: AssetOperationRecord[],
  current: AssetOperationRecord[]
): AssetOperationRecord[] => {
  const byId = new Map(server.map((record) => [record.id, record]))
  const preserved: AssetOperationRecord[] = []
  current.forEach((record) => {
    if (record.optimistic !== true || byId.has(record.id)) return
    const baseline = new Set(record.optimisticBaselineIds || [])
    const committed = server.some((candidate) => candidate.optimistic !== true
      && candidate.assetId === record.assetId
      && candidate.type === record.type
      && !baseline.has(candidate.id))
    if (!committed) preserved.push(record)
  })
  // Keep the server's own ordering (newest first). Locally submitted rows are
  // newer than the full snapshot, so they stay in front until they settle.
  return [...preserved, ...Array.from(byId.values())]
}

const loadOperations = async (force = false, silent = false, reusePending = false, full = false): Promise<void> => {
  // A committed command owns the ledger until its own refresh settles. Let
  // background polls reuse that read instead of starting a competing request
  // that can bump the request version and discard the fresher response.
  if (operationsCommandRefresh) return operationsCommandRefresh
  if (state.operationsLoaded && !force) return
  const pendingMaxAge = reusePending ? SUPPORT_PENDING_REUSE_MS : REQUEST_STALE_MS
  if (operationsPending && (reusePending || !force) && Date.now() - operationsPendingStartedAt < pendingMaxAge) {
    return operationsPending
  }
  const mergeIntoExisting = state.operationsLoaded && !full
  const requestVersion = ++operationsRequestVersion
  const startedAt = Date.now()
  operationsPendingStartedAt = startedAt
  let request: Promise<void> = Promise.resolve()
  request = (async () => {
    if (!silent) beginRequest()
    try {
      const records = asOperationRecords(mergeIntoExisting
        ? await fetchRecentAssetOperations()
        : await fetchAssetOperations(force))
      if (requestVersion === operationsRequestVersion && startedAt >= operationsFreshAfter) {
        state.operations = mergeIntoExisting
          ? mergeOperationRecords(state.operations, records)
          : mergeFullOperationRecords(records, state.operations)
        state.operationsLoaded = true
        operationsFreshAfter = Math.max(operationsFreshAfter, startedAt)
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
  if (businessPending && !force && Date.now() - businessPendingStartedAt < REQUEST_STALE_MS) return businessPending
  const requestVersion = ++businessRequestVersion
  businessPendingStartedAt = Date.now()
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
  if (storePending && !force && Date.now() - storePendingStartedAt < REQUEST_STALE_MS) return storePending
  storePendingStartedAt = Date.now()
  let request: Promise<void> = Promise.resolve()
  request = (async () => {
    beginRequest()
    try {
      const store = await fetchPortalStore()
      state.store = isObjectRecord(store) ? store as PortalStoreValues : {}
      state.storeLoaded = true
      syncInitialized()
    } catch {
      state.store = state.store || {}
    } finally {
      if (storePending === request) storePending = null
      endRequest()
    }
  })()
  storePending = request
  return request
}

const load = async (force = false): Promise<void> => {
  await Promise.all([loadAssets(force), loadOperations(force), loadBusiness(force), loadStore(force)])
}

const updateAssetState = (items: AssetRecord[]): void => {
  const localById = new Map(state.assets.map((item) => [item.id, item]))
  const incomingIds = new Set(items.map((item) => item.id))
  const next = items.map((item) => {
    const current = localById.get(item.id)
    if (!current) return item
    // A catalog read that started before the command must not paint the
    // pre-command row back over the optimistic patch.
    if (isLocallyProtected(item.id)) return current
    // Replace the row instead of Object.assign(). The server removes stale
    // fields (for example ownerIsOffboarded and legacyOwnerJobStatus after a
    // local receive); assigning into the previous object would keep those
    // fields forever and the list would still show an active employee as
    // "离职" even after a full refresh.
    return item
  })
  // A scoped catalog can temporarily omit a row that a command just moved
  // into the user's scope. Keep locally owned rows until the authoritative
  // response or the next settled catalog read includes them again.
  const retained = state.assets.filter((item) => !incomingIds.has(item.id) && isLocallyProtected(item.id))
  state.assets = [...retained, ...next]
}

const replaceAssets = (items: AssetRecord[]): void => {
  if (!items.length) return
  // The full catalog is ordered by updated_at DESC. A delta carries the same
  // order, so a changed row must move to the front instead of only having its
  // fields overwritten in place. Otherwise a return/receive committed while the
  // operator is on page 1 is invisible until a manual reload re-sorts the list.
  const unique = Array.from(new Map(items.map((item) => [item.id, item])).values())
  // Replace the row instead of Object.assign() so fields removed by the
  // server disappear locally as well. This is what clears a stale "离职"
  // marker after a receive/return/handover.
  const incomingIds = new Set(unique.map((item) => item.id))
  const rest = state.assets.filter((item) => !incomingIds.has(item.id))
  state.assets = [...unique, ...rest]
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

const performOperationsCommandRefresh = async (): Promise<void> => {
  const mergeIntoExisting = state.operationsLoaded
  const requestVersion = ++operationsRequestVersion
  const startedAt = Date.now()
  try {
    const records = asOperationRecords(mergeIntoExisting
      ? await fetchRecentAssetOperations()
      : await fetchAssetOperations(true))
    // This refresh starts only after the command response committed, so it is
    // authoritative for the ledger. The freshness barrier exists for unrelated
    // background reads that may have started before the commit; applying it here
    // could drop the only refresh that contains the new row.
    if (requestVersion === operationsRequestVersion) {
      state.operations = mergeIntoExisting
        ? mergeOperationRecords(state.operations, records)
        : mergeFullOperationRecords(records, state.operations)
      state.operationsLoaded = true
      operationsFreshAfter = Math.max(operationsFreshAfter, startedAt)
      syncInitialized()
    }
  } catch {
    // A background failure must not erase the visible history.
  }
}

const reloadOperations = (): Promise<void> => {
  // Serialize command-triggered refreshes. Two fast receive/return commands
  // used to race each other; the slower response could win the version check
  // and hide the newest committed row until the next 10s poll.
  const previous = operationsCommandRefresh
  const request = (previous ? previous.catch(() => undefined) : Promise.resolve())
    .then(performOperationsCommandRefresh)
  operationsCommandRefresh = request
  void request.finally(() => {
    if (operationsCommandRefresh === request) operationsCommandRefresh = null
  })
  return request
}

const create = async (draft: AssetDraft): Promise<AssetRecord> => {
  const item = await createAssetRequest(draft)
  state.assets = [item, ...state.assets]
  markLocalMutation([item.id])
  await reloadOperations()
  return item
}

const importMany = async (drafts: AssetDraft[]): Promise<number> => {
  const items = await importAssetsRequest(drafts)
  state.assets = [...items, ...state.assets]
  markLocalMutation(items.map((item) => item.id))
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
  markLocalMutation([item.id])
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

// AMS offboarding flags belong to the previous owner. Once an optimistic
// command hands the asset to a new person (or releases it), clear them before
// painting the row so the new, active owner is never labelled "离职".
const withoutStaleOwnerOffboarding = (item: AssetRecord): AssetRecord => {
  if (item.ownerIsOffboarded === undefined && item.legacyOwnerJobStatus === undefined) return item
  const next = { ...item }
  delete next.ownerIsOffboarded
  delete next.legacyOwnerJobStatus
  return next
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
  return withoutStaleOwnerOffboarding({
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
  })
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
  return withoutStaleOwnerOffboarding({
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
  })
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
  return withoutStaleOwnerOffboarding({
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
  })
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
      return items.map((item) => withoutStaleOwnerOffboarding({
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
      return items.map((item) => withoutStaleOwnerOffboarding({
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
      return items.map((item) => withoutStaleOwnerOffboarding({ ...item, status: '领用', legacyStatusDisplay: '领用' }))
    case 'handover-cancel':
    case 'handover-reject':
    case 'receipt-reject':
    case 'receipt-cancel':
      return items.map((item) => ({ ...item, ...receiptRestorePatch(item) }))
    case 'receipt-sign':
      return items.map((item) => {
        const status = item.status === '借用待签字' ? '借用' : '领用'
        return withoutStaleOwnerOffboarding({ ...item, status, legacyStatusDisplay: status })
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
    const baselineByKey = new Map<string, string[]>()
    state.operations.forEach((record) => {
      if (record.optimistic === true) return
      const key = `${record.assetId}:${record.type}`
      const ids = baselineByKey.get(key) || []
      ids.push(record.id)
      baselineByKey.set(key, ids)
    })
    const added = state.assets
      .filter((item) => selected.has(item.id))
      .map((item) => ({
        optimistic: true,
        optimisticBaselineIds: baselineByKey.get(`${item.id}:${type}`) || [],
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
  if (options.optimistic) assetIds.forEach((id) => pendingOptimisticAssetIds.add(id))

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
      // Keep the temporary row until the ledger refresh returns the committed
      // row. Removing it here left a gap where the history table was empty on
      // desktop and mobile whenever the follow-up read was slow or failed.
      // mergeOperationRecords() removes it only after the server row arrives.
      // A slow write can outlive the grace period that started with the
      // optimistic patch. The response itself is authoritative, so release the
      // row instead of extending the guard: otherwise a catalog read that
      // arrives after the commit is ignored and the list keeps the old status
      // until the next full reconcile or a manual refresh.
      clearLocalMutation(assetIds)
      publishAssetMutation(assetIds)
      // Any ledger response started before this commit may still be holding the
      // pre-command list. Make the post-command refresh the new floor.
      operationsFreshAfter = Date.now()

      // The command response contains every affected asset. Do not reload the
      // full catalog here; that request also performs directory enrichment for
      // every asset. The operation ledger is the source of truth for the
      // receive/return history: callers that need to show the committed result
      // wait for it, while background optimistic callers keep their old
      // non-blocking behavior.
      if (options.awaitCommit) await reloadOperations()
      else void reloadOperations()
      // The command response is authoritative for the affected rows, but a
      // mobile WebView can still hold an older catalog snapshot. Pull the
      // delta once after commit so the list converges even when the response
      // arrived out of order with an in-flight full read.
      void syncAssetCatalogChanges(true, true)
    } finally {
      if (options.optimistic) assetIds.forEach((id) => pendingOptimisticAssetIds.delete(id))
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

const saveCategoryNotifyRules = async (value: CategoryNotifyConfig): Promise<void> => {
  await saveCategoryNotifySettings(value)
  state.store.assetCategoryNotifyConfigV1 = value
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

const releaseStaleRefreshLocks = (): void => {
  const now = Date.now()
  if (autoRefreshInFlight && now - autoRefreshStartedAt >= REQUEST_STALE_MS) {
    autoRefreshInFlight = false
    autoRefreshStartedAt = 0
    autoRefreshGeneration += 1
  }
  if (deltaSyncInFlight && now - deltaSyncStartedAt >= REQUEST_STALE_MS) {
    deltaSyncInFlight = false
    deltaSyncStartedAt = 0
    deltaSyncGeneration += 1
  }
  if (supportRefreshInFlight && now - supportRefreshStartedAt >= REQUEST_STALE_MS) {
    supportRefreshInFlight = false
    supportRefreshStartedAt = 0
    supportRefreshGeneration += 1
  }
}

const beginAutoRefresh = (): number | null => {
  releaseStaleRefreshLocks()
  if (autoRefreshInFlight) return null
  autoRefreshInFlight = true
  autoRefreshStartedAt = Date.now()
  return ++autoRefreshGeneration
}

const endAutoRefresh = (generation: number): void => {
  if (generation !== autoRefreshGeneration) return
  autoRefreshInFlight = false
  autoRefreshStartedAt = 0
}

const refreshAssetData = async (force = true, fullOperations = false): Promise<void> => {
  releaseStaleRefreshLocks()
  if (deltaSyncInFlight || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  // Activation and focus happen frequently while an operator is working. Only
  // dedupe the burst; do not wait for the 10s interval, otherwise a tab that
  // was hidden for a while still shows another operator's stale status.
  if (!force && (Date.now() - lastLocalMutationAt < LOCAL_MUTATION_GRACE_MS
    || Date.now() - lastCatalogLoadedAt < FOCUS_REFRESH_MIN_INTERVAL_MS)) return
  const generation = beginAutoRefresh()
  if (generation === null) return
  try {
    // A background refresh must always bypass the short read cache. This is
    // what lets a web tab see changes submitted from Feishu, and vice versa.
    await Promise.all([
      loadAssets(true, true),
      loadOperations(true, true, false, fullOperations),
      loadBusiness(true, true)
    ])
  } finally {
    endAutoRefresh(generation)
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
const syncAssetCatalogChanges = async (push = false, force = false): Promise<void> => {
  releaseStaleRefreshLocks()
  const pageHidden = typeof document !== 'undefined' && document.visibilityState === 'hidden'
  // A slow embedded WebView may keep reporting `hidden` even while the user is
  // watching the list. Keep a 15s fallback instead of disabling the delta poll.
  if (!force && pageHidden && Date.now() - lastDeltaSyncFinishedAt < HIDDEN_DELTA_INTERVAL_MS) return
  if (deltaSyncInFlight) return
  if (!state.assetsLoaded || !catalogRevision) return
  deltaSyncInFlight = true
  deltaSyncStartedAt = Date.now()
  const generation = ++deltaSyncGeneration
  try {
    if (scopedCatalog) {
      if (!push && Date.now() - lastScopedRefreshAt < SCOPED_REFRESH_MIN_INTERVAL_MS) return
      if (generation !== deltaSyncGeneration) return
      lastScopedRefreshAt = Date.now()
      await loadAssets(true, true)
      return
    }
    const changes = await fetchAssetChanges(revisionWithOverlap(catalogRevision))
    if (generation !== deltaSyncGeneration) return
    if (changes.skipDelta) {
      // Scoped catalog: its visible set is small, so a plain read is cheap and
      // correctly reflects rows that left the user's scope.
      scopedCatalog = true
      if (push) {
        if (generation !== deltaSyncGeneration) return
        lastScopedRefreshAt = Date.now()
        await loadAssets(true, true)
      }
      return
    }
    if (changes.resetRequired || changes.hasMore || !changes.version) {
      if (generation !== deltaSyncGeneration) return
      await loadAssets(true, true)
      return
    }
    const rawItems = asAssetRecords(changes.items)
    const items = rawItems
      .filter((item) => !isLocallyDeleted(item.id) && !isLocallyProtected(item.id))
    if (items.length) {
      // A full catalog read that started before this delta may still be in
      // flight. Invalidate it so its older snapshot cannot paint the returned
      // status back to the pre-command value.
      assetsRequestVersion += 1
      replaceAssets(items)
    }
    // If a row was skipped because its optimistic command is still in flight,
    // do not advance the revision past it. Otherwise the next poll starts after
    // the committed row and the authoritative status is lost until a manual
    // reload or the 60s full reconcile.
    if (items.length === rawItems.length) {
      // Rows disappear only through deletion or moving to 已处置. The delta cannot
      // express either, so reconcile with a full read when the count disagrees.
      if (Number(changes.total) !== state.assets.length) {
        if (generation !== deltaSyncGeneration) return
        await loadAssets(true, true)
        return
      }
      catalogRevision = changes.version
    }
    lastCatalogLoadedAt = Date.now()
  } catch {
    // Keep the previous revision; the next tick retries the same window.
  } finally {
    lastDeltaSyncFinishedAt = Date.now()
    if (generation === deltaSyncGeneration) {
      deltaSyncInFlight = false
      deltaSyncStartedAt = 0
    }
  }
}

const refreshSupportingData = async (force = false): Promise<void> => {
  releaseStaleRefreshLocks()
  const pageHidden = typeof document !== 'undefined' && document.visibilityState === 'hidden'
  if (pageHidden && Date.now() - lastSupportRefreshAt < HIDDEN_SUPPORT_REFRESH_INTERVAL_MS) return
  if (supportRefreshInFlight && Date.now() - supportRefreshStartedAt < REQUEST_STALE_MS) return
  // A push usually accompanies an asset delta, but it also refreshes request
  // and operation rows, which the delta cannot describe. Coalesce bursts only.
  if (force && Date.now() - lastSupportRefreshAt < 1_000) return
  lastSupportRefreshAt = Date.now()
  const generation = ++supportRefreshGeneration
  supportRefreshInFlight = true
  supportRefreshStartedAt = Date.now()
  try {
    await Promise.all([loadOperations(true, true, true), loadBusiness(true, true)])
  } finally {
    if (generation === supportRefreshGeneration) {
      supportRefreshInFlight = false
      supportRefreshStartedAt = 0
    }
  }
}

/** Lightweight refresh used when another tab reports an asset mutation. */
const refreshAssetSnapshot = async (): Promise<void> => {
  releaseStaleRefreshLocks()
  if (typeof document !== 'undefined' && document.visibilityState === 'hidden') return
  const generation = beginAutoRefresh()
  if (generation === null) return
  try {
    await loadAssets(true, true)
  } finally {
    endAutoRefresh(generation)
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
    document.removeEventListener('pointerdown', handleUserInteraction)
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
  document.addEventListener('pointerdown', handleUserInteraction, { passive: true })
  autoRefreshListenersAttached = true
}

const startAssetChangeStream = (): void => {
  if (assetChangeStream || typeof window === 'undefined') return
  // Any operator or Feishu write triggers this; the callback pulls the asset
  // delta plus the request/operation rows that the delta cannot describe.
  assetChangeStream = connectAssetChangeStream(() => {
    void syncAssetCatalogChanges(true, true)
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
    void syncAssetCatalogChanges(true, true)
    void refreshSupportingData(true)
    void refreshAssetData(false, false)
  } else {
    stopAssetChangeStream()
  }
}

function handleWindowFocus(): void {
  void syncAssetCatalogChanges(true, true)
  void refreshSupportingData(true)
  void refreshAssetData(false, false)
}

/** Embedded WebViews do not always fire `focus`; any tap is a reliable signal. */
function handleUserInteraction(): void {
  const now = Date.now()
  if (now - lastInteractionRefreshAt < INTERACTION_REFRESH_MIN_INTERVAL_MS) return
  lastInteractionRefreshAt = now
  void syncAssetCatalogChanges(true, true)
  void refreshSupportingData(true)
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
    saveCategoryNotifyRules,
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
