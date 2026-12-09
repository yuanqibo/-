/** Standard acquisition channels supported by the asset system. */
export const ASSET_PURCHASE_METHOD_OPTIONS = ['采购', '租赁', '自购', '调拨', '其他'] as const

export type AssetLifecycleEntry = [string, string, string, string?, string?, string?]

export type AssetRecord = {
  id: string
  /** Stable target primary key; assetCode is the human-readable source code when available. */
  assetCode?: string
  legacyAssetCode?: string
  sourceSystem?: string
  legacyAssetStatus?: number
  legacyUseStatus?: number
  legacyUseType?: number
  receiveType?: string
  publicReceive?: boolean
  legacyQuoteStatus?: number | null
  legacyOwnerJobStatus?: number | null
  ownerIsOffboarded?: boolean
  legacyStatusDisplay?: string
  legacyStatusKind?: 'STABLE' | 'WORKFLOW' | 'UNMAPPED' | 'SOURCE_DELETED' | string
  legacyStatusVerified?: boolean
  name: string
  status: string
  category: string
  type: string
  owner: string
  ownerSubject?: string
  department: string
  company: string
  location: string
  custodian: string
  model: string
  brand: string
  sn: string
  assetTag: string
  supplier: string
  supplierContact?: string
  supplierPhone?: string
  warrantyNote?: string
  ownerCompany?: string
  purchaseMethod?: string
  orderNo?: string
  usageMonths?: string
  rent?: number
  financeCode?: string
  price: number
  purchaseDate: string
  warrantyDate: string
  receiveDate?: string
  borrowDate?: string
  expectedReturnDate?: string
  condition?: string
  unit?: string
  note?: string
  image?: string
  tags?: string[]
  lifecycle?: AssetLifecycleEntry[]
  [key: string]: unknown
}

/** Use the source asset code for display while retaining id for internal relations and commands. */
export const displayAssetCode = (asset: Pick<AssetRecord, 'id' | 'assetCode' | 'legacyAssetCode'> | null | undefined): string => {
  const code = String(asset?.assetCode || asset?.legacyAssetCode || '').trim()
  return code || String(asset?.id || '').trim() || '-'
}

/** The source label takes precedence when a synced asset is in an external workflow. */
export const displayAssetStatus = (asset: Pick<AssetRecord, 'status' | 'legacyStatusDisplay'> | null | undefined): string => {
  const status = String(asset?.status || '').trim()
  // The local catalog is the source of truth after the AMS integration is
  // disabled; the legacy label is only a fallback for rows without a status.
  if (status) return status === '借用中' ? '借用' : status
  return String(asset?.legacyStatusDisplay || '').trim() || '-'
}

/** The legacy AMS asset payload uses jobStatus=2 for an offboarded owner. */
export const isOffboardedAssetOwner = (asset: Pick<AssetRecord, 'ownerIsOffboarded' | 'legacyOwnerJobStatus'> | null | undefined): boolean => {
  // A server response may explicitly clear the flag while an older legacy
  // snapshot still carries jobStatus=2. The explicit boolean wins.
  if (asset?.ownerIsOffboarded === false) return false
  return asset?.ownerIsOffboarded === true || Number(asset?.legacyOwnerJobStatus) === 2
}

export const displayAssetOwner = (asset: Pick<AssetRecord, 'owner' | 'ownerIsOffboarded' | 'legacyOwnerJobStatus'> | null | undefined): string => {
  const owner = String(asset?.owner || '').trim()
  if (!owner || owner === '未分配') return ''
  if (!isOffboardedAssetOwner(asset) || /[（(]离职[）)]$/.test(owner)) return owner
  return `${owner}（离职）`
}

/** Legacy AMS counts active return and handover workflows as claimed assets. */
export const isClaimedAssetStatus = (value: unknown): boolean => [
  '领用', '退库审批中', '交接审批中', '交接待签字'
].includes(String(value ?? '').trim())

export type BusinessRecord = {
  id: string
  type?: string
  name?: string
  applicant?: string
  asset?: string
  status?: string
  currentNode?: string
  date?: string
  owner?: string
  scope?: string | StocktakeScope
  total?: number
  checked?: number
  diff?: number
  reason?: string
  progress?: string
  manager?: string
  reviewer?: string
  plannedStart?: string
  plannedEnd?: string
  scopeSummary?: string
  settings?: Record<string, unknown>
  settlementStatus?: string
  pendingReview?: number
  exceptions?: number
  approved?: number
  items?: StocktakeItem[]
  [key: string]: unknown
}

export type StocktakeOrganizationScope = {
  type: 'company' | 'department'
  name?: string
  companyUnionId?: string
  companyName?: string
  departmentUnionIds?: string[]
  departmentNames?: string[]
}

export type StocktakeCategoryScope = {
  name: string
  categoryIds?: string[]
  categoryNames?: string[]
}

export type StocktakeLocationScope = {
  name: string
  locationIds?: string[]
  locationNames?: string[]
}

export type StocktakeScope = {
  organizationScopes?: StocktakeOrganizationScope[]
  categoryScopes?: StocktakeCategoryScope[]
  locationScopes?: StocktakeLocationScope[]
  companies?: string[]
  departments?: string[]
  ownerCompanies?: string[]
  categories?: string[]
  locations?: string[]
  administrators?: string[]
  users?: string[]
  purchaseMethods?: string[]
  statuses?: string[]
  purchaseStart?: string
  purchaseEnd?: string
}

export type StocktakeItem = {
  assetId: string
  assetCode?: string
  name?: string
  category?: string
  owner?: string
  ownerSubject?: string
  department?: string
  company?: string
  location?: string
  status?: string
  result?: 'PENDING' | 'FOUND' | 'SUSPECT' | 'LOSS' | 'GAIN' | string
  reviewStatus?: 'PENDING' | 'APPROVED' | 'REJECTED' | string
  exceptionResolved?: boolean
  note?: string
  photo?: string
  changes?: Record<string, unknown>
  assetDraft?: AssetDraft
  materializedAssetId?: string
  createdAsGain?: boolean
  [key: string]: unknown
}

export type AssetOperationRecord = {
  id: string
  type: 'INBOUND' | 'RECEIVE' | 'RETURN' | 'BORROW' | 'BORROW_RETURN' | 'HANDOVER'
  assetId: string
  /** Temporary row shown until the authoritative ledger refresh replaces it. */
  optimistic?: boolean
  /** Server rows that already existed when this temporary row was created. */
  optimisticBaselineIds?: string[]
  assetName?: string
  assetCategory?: string
  assetBrand?: string
  assetModel?: string
  assetSn?: string
  assetPrice?: number
  assetCode?: string
  status?: string
  initialStatus?: string
  assetStatusBefore?: string
  assetStatusAfter?: string
  lastEventPreviousStatus?: string
  lastEventStatus?: string
  lastEventAt?: string
  date?: string
  operator?: string
  operatorSubject?: string
  approver?: string
  approverSubject?: string
  requestOperator?: string
  requestOperatorSubject?: string
  party?: string
  partySubject?: string
  company?: string
  department?: string
  employeeCode?: string
  phone?: string
  email?: string
  location?: string
  note?: string
  sourceType?: string
  expectedReturnDate?: string
  returnOrderId?: string
  canSign?: boolean
  createdAt?: string
  signedAt?: string
  signer?: string
  signerSubject?: string
  signatureImage?: string
  handoverType?: string
  previousParty?: string
  previousPartySubject?: string
  previousEmail?: string
  previousCompany?: string
  previousDepartment?: string
  previousLocation?: string
  assetOwnerCompany?: string
  noticeContent?: string
  rejectionReason?: string
  rejectedBy?: string
  cancelledBy?: string
  [key: string]: unknown
}

export type CatalogNode = {
  id: string
  code?: string
  name: string
  enabled?: boolean
  unit?: string
  usefulLife?: string
  children: CatalogNode[]
}

export type CategoryNotifyRecipient = {
  subject: string
  name: string
  email?: string
}

export type CategoryNotifyRule = {
  categoryIds: string[]
  categoryNames: string[]
  recipients: CategoryNotifyRecipient[]
  notifyTypes: string[]
  inheritChildren: boolean
}

export type CategoryNotifyConfig = {
  version: number
  rules: CategoryNotifyRule[]
}

export type PortalStoreValues = {
  assetCategoryTree?: CatalogNode[]
  assetLocationTree?: CatalogNode[]
  assetPortalAssetCodeRuleSettingsV1?: Record<string, unknown>
  assetLabelPrintSettingsV2?: Record<string, unknown>
  assetLabelCustomTemplatesV1?: Array<Record<string, unknown>>
  assetPortalSelfServiceSettingsV9?: Record<string, unknown>
  assetCategoryNotifyConfigV1?: CategoryNotifyConfig
  [key: string]: unknown
}

export type DirectoryPerson = {
  subject: string
  name: string
  account: string
  email: string
  department: string
  company: string
}

export type AssetCommand =
  | 'receive'
  | 'return'
  | 'borrow'
  | 'borrow-return'
  | 'borrow-delay'
  | 'handover'
  | 'handover-sign'
  | 'handover-cancel'
  | 'handover-reject'
  | 'receipt-sign'
  | 'receipt-reject'
  | 'receipt-cancel'
  | 'admin-status'
  | 'delete'
  | 'edit'
  | 'batch-edit'
  | 'cancel-inbound'
  | 'repair-start'
  | 'repair-complete'
  | 'update-import'
  | 'receive-import'

export type AssetDraft = Partial<AssetRecord> & { name: string; category: string; location: string }

export type AssetImportRow = { rowNumber: number; draft: AssetDraft | null; errors: string[] }
