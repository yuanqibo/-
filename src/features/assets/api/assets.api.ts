import { apiRequest } from '../../../shared/api/http'
import { matchesPinyinSearch } from '../../../shared/search/pinyin-search'
import type { AssetCommand, AssetDraft, AssetOperationRecord, AssetRecord, BusinessRecord, CategoryNotifyConfig, DirectoryPerson, PortalStoreValues, StocktakeScope } from '../types/assets'

export type AssetCatalogResponse = {
  items: AssetRecord[]
  disposedCount: number
  total: number
  version: string
}
export type AssetChangesResponse = {
  items: AssetRecord[]
  total: number
  version: string
  hasMore?: boolean
  resetRequired?: boolean
  skipDelta?: boolean
}
type AssetListResponse = { items: AssetRecord[] }
type BusinessDataResponse = {
  values?: Record<string, BusinessRecord[]>
  versions?: Record<string, number>
}
type StoreResponse = { values?: PortalStoreValues }
type DirectoryResponse = { items?: Array<Record<string, unknown>> }
type StocktakeManagerResponse = { items?: Array<{ subject?: unknown; name?: unknown; company?: unknown; department?: unknown }> }

const isObjectRecord = (value: unknown): value is Record<string, unknown> => Boolean(
  value && typeof value === 'object' && !Array.isArray(value)
)

const arrayValue = <T>(value: unknown): T[] => Array.isArray(value) ? value as T[] : []

const READ_CACHE_TTL_MS = 15_000
const readCache = new Map<string, { expiresAt: number; request: Promise<unknown> }>()

const cachedRead = <T>(key: string, loader: () => Promise<T>, refresh = false): Promise<T> => {
  const now = Date.now()
  const cached = readCache.get(key)
  if (!refresh && cached && cached.expiresAt > now) return cached.request as Promise<T>
  const request = loader().catch((error) => {
    readCache.delete(key)
    throw error
  })
  readCache.set(key, { expiresAt: now + READ_CACHE_TTL_MS, request })
  return request
}

const invalidateReads = (...keys: string[]): void => {
  keys.forEach((key) => readCache.delete(key))
}

export const invalidateAssetDataCache = (): void => {
  invalidateReads('assets', 'operations', 'business')
}

export const fetchAssetCatalog = (refresh = false): Promise<AssetCatalogResponse> => cachedRead('assets', async () => {
  const payload = await apiRequest<Partial<AssetCatalogResponse> | null>('/api/assets')
  const catalog = payload && typeof payload === 'object' ? payload : {}
  return {
    items: arrayValue<AssetRecord>(catalog.items).filter(isObjectRecord) as AssetRecord[],
    disposedCount: Math.max(0, Number(catalog.disposedCount || 0)),
    total: Math.max(0, Number(catalog.total || 0)),
    version: String(catalog.version || '')
  }
}, refresh)

const OPERATION_PAGE_SIZE = 500

type AssetOperationPage = { items: AssetOperationRecord[]; total: number }

const fetchAssetOperationPage = async (page: number, size = OPERATION_PAGE_SIZE): Promise<AssetOperationPage> => {
  const payload = await apiRequest<{ items?: AssetOperationRecord[]; total?: number }>(
    `/api/asset-operations?page=${page}&size=${size}`)
  const response = isObjectRecord(payload) ? payload : {}
  return {
    items: arrayValue<AssetOperationRecord>(response.items).filter(isObjectRecord) as AssetOperationRecord[],
    total: Math.max(0, Number(response.total || 0))
  }
}

/** Delta poll: only rows changed after the revision returned by the full catalog read. */
export const fetchAssetChanges = async (since: string, limit = 500): Promise<AssetChangesResponse> => {
  const payload = await apiRequest<Partial<AssetChangesResponse> | null>(
    `/api/assets/changes?since=${encodeURIComponent(since)}&limit=${limit}`)
  const changes = isObjectRecord(payload) ? payload : {}
  return {
    items: arrayValue<AssetRecord>(changes.items).filter(isObjectRecord) as AssetRecord[],
    total: Math.max(0, Number(changes.total || 0)),
    version: String(changes.version || ''),
    hasMore: changes.hasMore === true,
    resetRequired: changes.resetRequired === true,
    skipDelta: changes.skipDelta === true
  }
}

export const fetchAssets = async (): Promise<AssetRecord[]> => (await fetchAssetCatalog()).items

export const fetchSelfServiceAssets = async (type: 'receive' | 'borrow'): Promise<AssetRecord[]> => {
  const payload = await apiRequest<{ items?: AssetRecord[] }>(`/api/assets/self-service/available?type=${type}`)
  return arrayValue<AssetRecord>(payload?.items).filter(isObjectRecord) as AssetRecord[]
}

export const fetchSelfServiceCandidates = async (): Promise<AssetRecord[]> => {
  const payload = await apiRequest<{ items?: AssetRecord[] }>('/api/assets/self-service/candidates')
  return arrayValue<AssetRecord>(payload?.items).filter(isObjectRecord) as AssetRecord[]
}

export const fetchAssetOperations = (refresh = false): Promise<AssetOperationRecord[]> => cachedRead('operations', async () => {
  const first = await fetchAssetOperationPage(1)
  const records = [...first.items]
  if (first.items.length < OPERATION_PAGE_SIZE || records.length >= first.total) return records
  const pageCount = Math.ceil(first.total / OPERATION_PAGE_SIZE)
  const remaining = await Promise.all(
    Array.from({ length: pageCount - 1 }, (_, index) => fetchAssetOperationPage(index + 2))
  )
  remaining.forEach((page) => records.push(...page.items))
  return records
}, refresh)

/**
 * Latest ledger page only. Background refreshes and post-command reads must not
 * re-download the complete history: production history is ~1.1 MB and a slow
 * mobile read is what made a committed receive/return appear only after a
 * manual reload.
 */
export const fetchRecentAssetOperations = async (size = OPERATION_PAGE_SIZE): Promise<AssetOperationRecord[]> =>
  (await fetchAssetOperationPage(1, size)).items

export const createAsset = async (item: AssetDraft): Promise<AssetRecord> => {
  const created = (await apiRequest<{ item: AssetRecord }>('/api/assets', { method: 'POST', body: { item } })).item
  invalidateAssetDataCache()
  return created
}

export const copyAsset = async (sourceAssetId: string, item: AssetDraft): Promise<AssetRecord> => {
  const copied = (await apiRequest<{ item: AssetRecord }>('/api/assets', { method: 'POST', body: { sourceAssetId, item } })).item
  invalidateAssetDataCache()
  return copied
}

export const importAssets = async (items: AssetDraft[]): Promise<AssetRecord[]> => {
  const imported = (await apiRequest<{ items: AssetRecord[] }>('/api/assets/import', { method: 'POST', body: { items } })).items || []
  invalidateAssetDataCache()
  return imported
}

export const replaceAssets = async (items: AssetDraft[]): Promise<AssetRecord[]> => {
  const replaced = (await apiRequest<{ items: AssetRecord[] }>('/api/assets/replace', { method: 'POST', body: { items, resetHistory: true } })).items || []
  invalidateAssetDataCache()
  return replaced
}

export const runAssetCommand = async (action: AssetCommand, assetIds: string[], fields: Record<string, unknown>): Promise<AssetRecord[]> => {
  // Invalidate before the write too: a list read started while the command is
  // in flight must not reuse the pre-command catalog for the full 15s TTL.
  invalidateAssetDataCache()
  try {
    const updated = (await apiRequest<AssetListResponse>(`/api/assets/commands/${encodeURIComponent(action)}`, {
      method: 'POST',
      body: { assetIds, fields }
    })).items || []
    return updated
  } finally {
    invalidateAssetDataCache()
  }
}

export const fetchBusinessData = (refresh = false): Promise<BusinessDataResponse> =>
  cachedRead('business', async () => {
    const payload = await apiRequest<BusinessDataResponse | null>('/api/business-data')
    if (!isObjectRecord(payload)) return {}
    const rawValues = isObjectRecord(payload.values) ? payload.values : {}
    const values = Object.fromEntries(Object.entries(rawValues)
      .map(([key, value]) => [key, Array.isArray(value) ? value.filter(isObjectRecord) as BusinessRecord[] : []]))
    return {
      values,
      versions: isObjectRecord(payload.versions) ? payload.versions as Record<string, number> : {}
    }
  }, refresh)

export type StocktakeCreateInput = {
  name: string
  type: 'NORMAL' | 'EMPLOYEE'
  manager: string
  managerSubject?: string
  reviewer: string
  reviewerSubject?: string
  plannedStart?: string
  plannedEnd?: string
  scope: StocktakeScope
  settings?: Record<string, unknown>
}

export type StocktakeCountInput = {
  result: 'FOUND' | 'SUSPECT' | 'LOSS'
  note?: string
  photo?: string
  scanCode?: string
  fields?: Record<string, unknown>
}

export type StocktakeGainInput = {
  note?: string
  fields: Record<string, unknown>
}

export type LegacyStocktakeCreateInput = Pick<BusinessRecord, 'name' | 'scope' | 'owner' | 'total' | 'date'>

export const createStocktake = async (item: StocktakeCreateInput | LegacyStocktakeCreateInput): Promise<BusinessRecord> => {
  const created = (await apiRequest<{ item: BusinessRecord }>('/api/business-data/stocktakes', { method: 'POST', body: item })).item
  invalidateReads('business')
  return created
}

export const updateStocktake = async (id: string, value: Pick<BusinessRecord, 'checked' | 'diff'>): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(id)}`, { method: 'PATCH', body: value })).items || []
  invalidateReads('business')
  return updated
}

export const updateStocktakeDetail = async (id: string, value: StocktakeCreateInput): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(id)}`, { method: 'PATCH', body: value })).items || []
  invalidateReads('business')
  return updated
}

export const deleteStocktake = async (id: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(id)}`, { method: 'DELETE' })).items || []
  invalidateReads('business')
  return updated
}

export const withdrawStocktake = async (id: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(id)}/withdraw`, { method: 'POST' })).items || []
  invalidateReads('business')
  return updated
}

export const countStocktakeAsset = async (stocktakeId: string, assetId: string, value: StocktakeCountInput): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/items/${encodeURIComponent(assetId)}/count`, { method: 'POST', body: value })).items || []
  invalidateReads('business')
  return updated
}

export const addStocktakeGain = async (stocktakeId: string, value: StocktakeGainInput): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/gains`, { method: 'POST', body: value })).items || []
  invalidateReads('business')
  return updated
}

export const resolveStocktakeException = async (stocktakeId: string, assetId: string, note: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/items/${encodeURIComponent(assetId)}/exception/resolve`, { method: 'POST', body: { note } })).items || []
  invalidateReads('business')
  return updated
}

export const reviewStocktakeAsset = async (stocktakeId: string, assetId: string, decision: 'APPROVED' | 'REJECTED', reason?: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/items/${encodeURIComponent(assetId)}/review`, { method: 'POST', body: { decision, reason } })).items || []
  invalidateReads('business')
  return updated
}

export const reviewStocktakeAssets = async (stocktakeId: string, assetIds: string[], decision: 'APPROVED' | 'REJECTED' | 'PENDING', reason?: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/items/review`, { method: 'POST', body: { assetIds, decision, reason } })).items || []
  invalidateReads('business')
  return updated
}

export const submitEmployeeStocktake = async (stocktakeId: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/employee-submit`, { method: 'POST' })).items || []
  invalidateReads('business')
  return updated
}

export const completeStocktake = async (stocktakeId: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/complete`, { method: 'POST' })).items || []
  invalidateReads('business')
  return updated
}

export const settleStocktake = async (stocktakeId: string): Promise<BusinessRecord[]> => {
  const updated = (await apiRequest<{ items: BusinessRecord[] }>(`/api/business-data/stocktakes/${encodeURIComponent(stocktakeId)}/settle`, { method: 'POST' })).items || []
  invalidateReads('business')
  invalidateReads('assets', 'operations')
  return updated
}

export const fetchPortalStore = async (): Promise<PortalStoreValues> =>
  cachedRead('store', async () => {
    const payload = await apiRequest<StoreResponse | null>('/api/store')
    return isObjectRecord(payload?.values) ? payload.values as PortalStoreValues : {}
  })

export const saveCatalog = async (domain: 'categories' | 'locations', value: unknown): Promise<unknown> => {
  const saved = await apiRequest(`/api/config/catalog/${domain}`, { method: 'PUT', body: { value } })
  invalidateReads('store')
  return saved
}

export const saveAssetCodeSettings = async (value: unknown): Promise<unknown> => {
  const saved = await apiRequest('/api/config/settings/asset-code', { method: 'PUT', body: { value } })
  invalidateReads('store')
  return saved
}

export const saveCategoryNotifySettings = async (value: CategoryNotifyConfig): Promise<unknown> => {
  const saved = await apiRequest('/api/config/settings/category-notify', { method: 'PUT', body: { value } })
  invalidateReads('store')
  return saved
}

export const saveLabelSettings = async (entries: Record<string, unknown>, operation: 'save' | 'reset' | 'create' | 'update' | 'delete'): Promise<unknown> => {
  const pairs = Object.entries(entries)
  if (pairs.length !== 1) throw new Error('标签设置一次只能保存一个配置项')
  const [key, value] = pairs[0]
  const saved = await apiRequest('/api/store', { method: 'POST', body: { key, value, operation } })
  invalidateReads('store')
  return saved
}

const relatedName = (value: unknown): string => {
  if (typeof value === 'string') return value
  if (value && typeof value === 'object') return String((value as Record<string, unknown>).name || '')
  return ''
}

const personFromPayload = (item: Record<string, unknown>): DirectoryPerson => {
  const departments = Array.isArray(item.departments) ? item.departments as Array<Record<string, unknown>> : []
  return {
    subject: String(item.subject || item.directorySubject || item.externalId || item.account || ''),
    name: String(item.name || item.displayName || item.account || ''),
    account: String(item.account || item.employeeNo || ''),
    email: String(item.email || ''),
    department: String(item.departmentName || relatedName(item.department) || relatedName(departments[0])),
    company: String(item.companyName || relatedName(item.company))
  }
}

export const searchDirectoryPeople = async (keyword: string): Promise<DirectoryPerson[]> => {
  const load = async (queryValue: string): Promise<DirectoryPerson[]> => {
    const query = new URLSearchParams({ page: '1', size: '100', query: queryValue })
    const payload = await apiRequest<DirectoryResponse>(`/api/ecp/directory/users?${query}`)
    return (payload.items || []).map(personFromPayload).filter((item) => item.subject && item.name && (
      matchesPinyinSearch([item.name, item.account, item.email, item.department], keyword)
    ))
  }

  const matched = await load(keyword)
  const compactKeyword = keyword.trim().replace(/\s+/g, '')
  const isPinyinLookup = /^[a-z]+$/i.test(compactKeyword) && compactKeyword.length >= 2
  return matched.length || !isPinyinLookup ? matched : load('')
}

export const fetchStocktakeManagers = async (): Promise<DirectoryPerson[]> => {
  const payload = await apiRequest<StocktakeManagerResponse>('/api/ecp/request-operators/stocktake-managers')
  return (payload.items || []).map((item) => ({
    subject: String(item.subject || '').trim(),
    name: String(item.name || '').trim(),
    account: '',
    email: '',
    company: String(item.company || '').trim(),
    department: String(item.department || '').trim()
  })).filter((item) => item.subject && item.name)
}
