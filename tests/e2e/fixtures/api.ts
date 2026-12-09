import type { Page, Request } from '@playwright/test'

export type ApiMockOptions = {
  approvals?: Array<Record<string, unknown>>
  assets?: Array<Record<string, unknown>>
  disposedCount?: number
  categoryTree?: Array<Record<string, unknown>>
  categoryNotifyConfig?: Record<string, unknown>
  permissionCodes?: string[]
  locationTree?: Array<Record<string, unknown>>
  failAssets?: boolean
  handoverApprovalRequired?: boolean
  borrowApprovalRequired?: boolean
  borrowCategories?: string[]
  borrowEnabled?: boolean
  deviceRequestEnabled?: boolean
  allowEmployeeAddDevice?: boolean
  giveBackEnabled?: boolean
  receiveApprovalRequired?: boolean
  receiveCategories?: string[]
  receiveEnabled?: boolean
  receiveRemarkPrompt?: string
  receiveRemarkRequired?: boolean
  returnEnabled?: boolean
  selfServiceEnabled?: boolean
  assetOperations?: Array<Record<string, unknown>>
}
export type ApiMockState = {
  requests: Array<{ method: string; path: string; body: unknown }>
  approvals: Array<Record<string, unknown>>
}

export const assets = Array.from({ length: 45 }, (_, index) => ({
  id: `AST-${String(index + 1).padStart(4, '0')}`,
  name: index === 0 ? '测试笔记本' : `测试显示器 ${index + 1}`,
  status: index % 5 === 0 ? '领用' : index % 7 === 0 ? '借用中' : '闲置',
  category: index % 2 === 0 ? 'IT设备' : '显示器',
  type: '设备', owner: index % 5 === 0 ? '张三' : '未分配', ownerSubject: index % 5 === 0 ? 'sub-1' : '',
  department: index % 5 === 0 ? '研发部' : index === 2 ? '前端组' : index === 1 ? '历史使用部门' : '',
  departmentUnionId: index % 5 === 0 ? 'dep-rd' : index === 2 ? 'dep-fe' : '', company: '示例公司', companyUnionId: 'company-1', location: '杭州仓库', custodian: '管理员',
  model: `M-${index + 1}`, brand: '测试品牌', sn: `SN-${index + 1}`, assetTag: '', supplier: '测试供应商',
  price: 5000 + index, purchaseDate: '2026-07-01', warrantyDate: '2029-07-01', note: '', lifecycle: [['2026-07-01', '资产入库', '管理员']]
}))

const requests = [
  { id: 'REQ-001', type: '资产领用', applicant: '张三', company: '示例公司', department: '研发部', operator: '管理员', asset: '测试笔记本', assetIds: ['AST-0001'], assetCount: 1, reason: '项目需要', status: '审批中', system: 'ECP审批', date: '2026-07-18', receiveDate: '2026-07-18', receiveLocation: '杭州仓库', approvalNo: 'APP-001', currentNode: '直属主管' },
  { id: 'REQ-002', type: '资产借用', applicant: '李四', company: '示例公司', department: '综合部', operator: '管理员', asset: '测试显示器', assetIds: ['AST-0002'], assetCount: 1, reason: '', status: '已完成', system: 'ECP审批', date: '2026-07-17', borrowDate: '2026-07-17', borrowLocation: '会议室', approvalNo: 'APP-002', currentNode: '已归档' }
]

const assetOperations = [
  { id: 'RK-001', type: 'INBOUND', assetId: 'AST-0001', status: '已入库', date: '2026-07-01', operator: '管理员', company: '示例公司', location: '杭州仓库', sourceType: '新增资产' },
  { id: 'LY-001', type: 'RECEIVE', assetId: 'AST-0001', status: '已完成', date: '2026-07-10', operator: '管理员', party: '张三', company: '示例公司', department: '研发部', location: '研发办公室' },
  { id: 'TK-001', type: 'RETURN', assetId: 'AST-0006', status: '已完成', date: '2026-07-16', operator: '管理员', party: '员工6', company: '示例公司', department: '综合部', location: '杭州仓库' },
  { id: 'JY-001', returnOrderId: 'GH-001', type: 'BORROW', assetId: 'AST-0008', status: '待归还', date: '2026-07-12', expectedReturnDate: '2026-07-22', operator: '管理员', party: '员工8', company: '示例公司', department: '综合部', location: '会议室' },
  { id: 'GH-002', type: 'BORROW_RETURN', assetId: 'AST-0015', status: '已完成', date: '2026-07-18', operator: '管理员', party: '员工15', company: '示例公司', department: '综合部', location: '杭州仓库' },
  { id: 'JJ-001', type: 'HANDOVER', assetId: 'AST-0001', status: '已完成', date: '2026-07-19', operator: '管理员', party: '李四', company: '示例公司', department: '研发部', location: '研发办公室', handoverType: '员工交接', note: '项目设备交接', previousParty: '张三', previousCompany: '示例公司', previousDepartment: '研发部', previousLocation: '杭州仓库', assetOwnerCompany: '示例公司', canSign: false }
]

const employees = Array.from({ length: 60 }, (_, index) => ({
  subject: `sub-${index + 1}`, unionId: `user-${index + 1}`, externalId: `ext-${index + 1}`, accountSetUnionId: 'set-1',
  name: index === 0 ? '张三' : `员工${index + 1}`, displayName: null, email: `user${index + 1}@example.com`, phone: '', employeeNo: `A${String(index + 1).padStart(4, '0')}`,
  jobTitle: index === 0 ? '工程师' : '员工', status: index === 2 ? 'disabled' : 'enabled',
  company: { unionId: 'company-1', externalId: null, name: '示例公司', accountSetUnionId: 'set-1' },
  departments: [{ unionId: 'dep-root', externalId: null, name: index === 0 ? '研发部' : '综合部', path: '/示例公司' }]
}))

const organization = {
  accountSets: [{ unionId: 'set-1', name: '飞书账号集', code: 'FS', status: 'enabled', sourceType: 'FEISHU', setType: 'internal', configStatus: 'ready', syncMode: 'auto', syncStatus: 'ok', syncVersion: 1, dataVersion: 1, lastSyncAt: '2026-07-19T10:00:00Z' }],
  roots: [{ key: 'root', unionId: 'company-1', externalId: null, name: '示例公司', nodeType: 'company', path: '/', fullPath: '/示例公司', status: 'enabled', sourceType: 'FEISHU', accountSetUnionId: 'set-1', companyUnionId: 'company-1', parentUnionId: null, leaderName: '管理员', level: 0, directSubjects: ['sub-1'], memberSubjects: employees.slice(0, 45).map((item) => item.subject), children: [{ key: 'dep-rd', unionId: 'dep-rd', externalId: null, name: '研发部', nodeType: 'department', path: '/示例公司', fullPath: '/示例公司/研发部', status: 'enabled', sourceType: 'FEISHU', accountSetUnionId: 'set-1', companyUnionId: 'company-1', parentUnionId: 'company-1', leaderName: '张三', level: 1, directSubjects: ['sub-1'], memberSubjects: ['sub-1'], children: [{ key: 'dep-fe', unionId: 'dep-fe', externalId: null, name: '前端组', nodeType: 'department', path: '/示例公司/研发部', fullPath: '/示例公司/研发部/前端组', status: 'enabled', sourceType: 'FEISHU', accountSetUnionId: 'set-1', companyUnionId: 'company-1', parentUnionId: 'dep-rd', leaderName: '张三', level: 2, directSubjects: ['sub-3'], memberSubjects: ['sub-3'], children: [] }] }, { key: 'dep-general', unionId: 'dep-general', externalId: null, name: '综合部', nodeType: 'department', path: '/示例公司', fullPath: '/示例公司/综合部', status: 'enabled', sourceType: 'FEISHU', accountSetUnionId: 'set-1', companyUnionId: 'company-1', parentUnionId: 'company-1', leaderName: '', level: 1, directSubjects: [], memberSubjects: [], children: [] }] }],
  users: employees.slice(0, 45).map((item) => ({ ...item, companyUnionId: 'company-1', companyName: '示例公司', departments: item.departments.map((department) => ({ ...department, nodeType: 'department', leaderName: '张三' })) })),
  capabilities: { sync: false, syncConfiguration: false, accountSetSettings: false, unavailableReason: null }, warnings: [], fetchedAt: '2026-07-19T10:00:00Z'
}

const storeValues = {
  assetCategoryTree: [
    { id: 'cat-it', code: '01', name: 'IT设备', enabled: true, unit: '台', usefulLife: '36', children: [
      { id: 'cat-laptop', code: '0101', name: '笔记本电脑', enabled: true, unit: '台', usefulLife: '36', children: [] },
      { id: 'cat-display', code: '0102', name: '显示器', enabled: true, unit: '台', usefulLife: '48', children: [] },
      { id: 'cat-network', code: '0103', name: '网络设备', enabled: true, unit: '台', usefulLife: '60', children: [] },
      { id: 'cat-printer', code: '0104', name: '打印复印设备', enabled: true, unit: '台', usefulLife: '48', children: [] },
      { id: 'cat-mobile', code: '0105', name: '移动设备', enabled: true, unit: '台', usefulLife: '24', children: [] }
    ] },
    { id: 'cat-admin', code: '08', name: '行政资产', enabled: true, unit: '个', usefulLife: '60', children: [
      { id: 'cat-furniture', code: '0801', name: '办公家具', enabled: true, unit: '件', usefulLife: '120', children: [] },
      { id: 'cat-supplies', code: '0802', name: '办公用品', enabled: true, unit: '个', usefulLife: '12', children: [] },
      { id: 'cat-appliance', code: '0803', name: '家电设备', enabled: true, unit: '台', usefulLife: '60', children: [] }
    ] },
    { id: 'cat-production', code: '09', name: '生产设备', enabled: true, unit: '台', usefulLife: '120', children: [
      { id: 'cat-instrument', code: '0901', name: '测试仪器', enabled: true, unit: '台', usefulLife: '60', children: [] },
      { id: 'cat-tooling', code: '0902', name: '生产工装', enabled: true, unit: '套', usefulLife: '84', children: [] }
    ] },
    { id: 'cat-vehicle', code: '10', name: '车辆资产', enabled: true, unit: '辆', usefulLife: '120', children: [
      { id: 'cat-business-car', code: '1001', name: '公务用车', enabled: true, unit: '辆', usefulLife: '120', children: [] },
      { id: 'cat-truck', code: '1002', name: '运输车辆', enabled: true, unit: '辆', usefulLife: '144', children: [] }
    ] },
    { id: 'cat-property', code: '11', name: '房产设施', enabled: true, unit: '处', usefulLife: '240', children: [
      { id: 'cat-office', code: '1101', name: '办公场地', enabled: true, unit: '处', usefulLife: '240', children: [] },
      { id: 'cat-warehouse', code: '1102', name: '仓储场地', enabled: true, unit: '处', usefulLife: '240', children: [] }
    ] },
    { id: 'cat-software', code: '12', name: '软件资产', enabled: true, unit: '套', usefulLife: '12', children: [
      { id: 'cat-commercial', code: '1201', name: '商业软件', enabled: true, unit: '套', usefulLife: '12', children: [] },
      { id: 'cat-inhouse', code: '1202', name: '自研系统', enabled: true, unit: '套', usefulLife: '36', children: [] }
    ] }
  ],
  assetLocationTree: [{ id: 'loc-campus', code: 'HZ', name: '杭州园区', enabled: true, children: [{ id: 'loc-hz', code: 'HZ-WH', name: '杭州仓库', enabled: true, children: [] }, { id: 'loc-rd', code: 'HZ-RD', name: '研发办公室', enabled: true, children: [] }] }],
  assetPortalAssetCodeRuleSettingsV1: { selectedFields: ['categoryCode'], serialLength: 5, customTexts: { customText: '' } },
  assetLabelPrintSettingsV2: { templateKey: 'standard', labelWidth: 40, labelHeight: 30, fields: ['name', 'id'], columns: 2, rows: 2, fontSize: 12, showLogo: false },
  assetLabelCustomTemplatesV1: [],
  assetPortalSelfServiceSettingsV9: { receiveAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '', categories: ['IT设备'] }, returnAsset: { enabled: true, remarkRequired: false, remarkPrompt: '' }, borrowAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '', categories: ['IT设备'] }, giveBackAsset: { enabled: true, remarkRequired: false, remarkPrompt: '' }, handoverAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '' }, deviceRequest: { enabled: false, remarkRequired: false, remarkPrompt: '', allowEmployeeAddDevice: true }, signSettings: {} }
}

const jsonBody = (request: Request): unknown => {
  try { return request.postDataJSON() }
  catch { return null }
}

export const installApiMocks = async (page: Page, options: ApiMockOptions = {}): Promise<ApiMockState> => {
  await page.route('https://lf-scm-cn.feishucdn.com/**', route => route.fulfill({ contentType: 'application/javascript', body: '' }))
  const currentAssets: Array<Record<string, unknown>> = (options.assets || assets).map((item) => ({ ...item }))
  const currentDisposals: Array<Record<string, unknown>> = []
  const businessRequests: Array<Record<string, unknown>> = (options.approvals || requests).map((item) => ({ ...item }))
  const state: ApiMockState = { requests: [], approvals: businessRequests }
  const approvalRequired = options.handoverApprovalRequired !== false
  const borrowApprovalRequired = options.borrowApprovalRequired !== false
  const receiveApprovalRequired = options.receiveApprovalRequired !== false
  const returnEnabled = options.returnEnabled !== false
  const selfServiceEnabled = options.selfServiceEnabled !== false
  const currentStoreValues = {
    ...storeValues,
    assetCategoryTree: options.categoryTree || storeValues.assetCategoryTree,
    ...(options.categoryNotifyConfig ? { assetCategoryNotifyConfigV1: options.categoryNotifyConfig } : {}),
    assetLocationTree: options.locationTree || storeValues.assetLocationTree,
    assetPortalSelfServiceSettingsV9: {
      ...storeValues.assetPortalSelfServiceSettingsV9,
      receiveAsset: {
        ...storeValues.assetPortalSelfServiceSettingsV9.receiveAsset,
        enabled: selfServiceEnabled && options.receiveEnabled !== false,
        approvalRequired: receiveApprovalRequired,
        remarkRequired: options.receiveRemarkRequired === true,
        remarkPrompt: options.receiveRemarkPrompt || '',
        categories: options.receiveCategories || storeValues.assetPortalSelfServiceSettingsV9.receiveAsset.categories
      },
      returnAsset: { ...storeValues.assetPortalSelfServiceSettingsV9.returnAsset, enabled: selfServiceEnabled && returnEnabled },
      borrowAsset: {
        ...storeValues.assetPortalSelfServiceSettingsV9.borrowAsset,
        enabled: selfServiceEnabled && options.borrowEnabled !== false,
        approvalRequired: borrowApprovalRequired,
        categories: options.borrowCategories || storeValues.assetPortalSelfServiceSettingsV9.borrowAsset.categories
      },
      giveBackAsset: { ...storeValues.assetPortalSelfServiceSettingsV9.giveBackAsset, enabled: selfServiceEnabled && options.giveBackEnabled !== false },
      handoverAsset: { ...storeValues.assetPortalSelfServiceSettingsV9.handoverAsset, enabled: selfServiceEnabled, approvalRequired },
      deviceRequest: {
        ...storeValues.assetPortalSelfServiceSettingsV9.deviceRequest,
        enabled: selfServiceEnabled && options.deviceRequestEnabled === true,
        allowEmployeeAddDevice: options.allowEmployeeAddDevice !== false
      }
    }
  }
  await page.route(url => url.pathname.startsWith('/api/'), async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const method = request.method()
    const path = `${url.pathname}${url.search}`
    const body = jsonBody(request)
    state.requests.push({ method, path, body })
    const fulfill = (value: unknown, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(value) })

    if (url.pathname === '/api/auth/ecp/me' && method === 'GET') {
      return fulfill({ user: { directorySubject: 'admin-1', roleCode: 'super_admin', department: '研发部', departmentUnionIds: ['dep-rd'], permissionCodes: options.permissionCodes || [], featureCodes: [] } })
    }
    if (url.pathname === '/api/assets' && method === 'GET') return options.failAssets
      ? fulfill({ error: '资产服务暂不可用' }, 503)
      : fulfill({
          items: currentAssets,
          disposedCount: options.disposedCount || 0,
          total: currentAssets.length,
          version: '2026-11-25T00:00:00Z'
        })
    if (url.pathname === '/api/assets/changes' && method === 'GET') {
      return fulfill({
        items: [],
        total: currentAssets.filter((asset) => asset.status !== '已处置').length,
        version: '2026-11-25T00:00:01Z',
        hasMore: false
      })
    }
    if (url.pathname === '/api/assets/events' && method === 'GET') {
      return route.fulfill({ status: 200, contentType: 'text/event-stream', body: ':connected\n\n' })
    }
    if (url.pathname === '/api/assets/self-service/candidates' && method === 'GET') {
      return fulfill({ items: currentAssets.filter((asset) => asset.status === '空闲') })
    }
    if (url.pathname === '/api/assets/self-service/available' && method === 'GET') {
      return fulfill({ items: currentAssets.filter((asset) => asset.status === '空闲') })
    }
    if (url.pathname === '/api/asset-operations' && method === 'GET') {
      const items = options.assetOperations || assetOperations
      return fulfill({ items, total: items.length, page: 1, size: 500 })
    }
    if (url.pathname === '/api/assets' && method === 'POST') return fulfill({ item: { ...assets[0], ...(body as { item?: object })?.item, id: 'AST-NEW' } }, 201)
    if (url.pathname === '/api/assets/import') return fulfill({ items: [] }, 201)
    if (url.pathname.startsWith('/api/assets/commands/')) return fulfill({ items: currentAssets.slice(0, 1) })
    if (url.pathname === '/api/asset-disposals' && method === 'GET') return fulfill({ items: currentDisposals, version: 1 })
    if (url.pathname === '/api/asset-disposals' && method === 'POST') {
      const draft = body as { disposalType?: string; company?: string; operator?: string; amount?: number; fee?: number; description?: string; returnDate?: string; assetIds?: string[] }
      const ids = new Set((draft.assetIds || []).map(String))
      const lines: Array<Record<string, unknown>> = currentAssets.filter((asset) => ids.has(String(asset.id))).map((asset) => {
        const previousStatus = String(asset.status || '空闲')
        asset.status = '处置中'
        return { ...asset, assetId: asset.id, status: '待处置', previousStatus }
      })
      const item = {
        id: 'CZ202607310001', status: '待处置', disposalType: draft.disposalType, company: draft.company,
        operator: draft.operator, amount: draft.amount || 0, fee: draft.fee || 0, description: draft.description,
        returnDate: draft.returnDate, createdAt: '2026-07-31T08:00:00Z', createdDate: '2026-07-31',
        assetCount: lines.length, assets: lines
      }
      currentDisposals.unshift(item)
      return fulfill({ item, version: 2 }, 201)
    }
    if (url.pathname.endsWith('/complete') && url.pathname.startsWith('/api/asset-disposals/') && method === 'PATCH') {
      const id = decodeURIComponent(url.pathname.split('/')[3] || '')
      const item = currentDisposals.find((row) => row.id === id) as { status?: string; completedAt?: string; assets?: Array<Record<string, unknown>> } | undefined
      item?.assets?.forEach((line) => {
        if (line.status !== '待处置') return
        line.status = '已处置'
        const asset = currentAssets.find((candidate) => candidate.id === line.assetId)
        if (asset) asset.status = '已处置'
      })
      if (item) {
        const statuses = new Set(item.assets?.map((line) => String(line.status)) || [])
        item.status = statuses.has('已取消') ? '部分取消' : '已处置'
        item.completedAt = '2026-07-31T09:00:00Z'
      }
      return fulfill({ items: currentDisposals, version: 3 })
    }
    if (url.pathname.endsWith('/cancel') && url.pathname.startsWith('/api/asset-disposals/') && method === 'POST') {
      const id = decodeURIComponent(url.pathname.split('/')[3] || '')
      const command = body as { assetIds?: string[] }
      const item = currentDisposals.find((row) => row.id === id) as { status?: string; assets?: Array<Record<string, unknown>> } | undefined
      const requested = new Set(command.assetIds?.length ? command.assetIds : item?.assets?.filter((line) => line.status !== '已取消').map((line) => String(line.assetId)))
      item?.assets?.forEach((line) => {
        if (!requested.has(String(line.assetId))) return
        line.status = '已取消'
        const asset = currentAssets.find((candidate) => candidate.id === line.assetId)
        if (asset) asset.status = line.previousStatus || '空闲'
      })
      const statuses = new Set(item?.assets?.map((line) => String(line.status)) || [])
      if (item) item.status = statuses.size === 1 && statuses.has('已取消') ? '已取消' : '部分取消'
      return fulfill({ items: currentDisposals, version: 4 })
    }
    if (url.pathname === '/api/business-data' && method === 'GET') return fulfill({ values: { requests: businessRequests, stocktakes: [{ id: 'STK-001', name: '季度盘点', scope: '全部资产', owner: '管理员', progress: '盘点中', total: 45, checked: 20, diff: 1, date: '2026-07-20' }], consumables: [], repairs: [], contracts: [] }, versions: {} })
    if (url.pathname === '/api/business-data/requests' && method === 'GET') return fulfill({ values: { requests: businessRequests }, versions: {} })
    if (url.pathname === '/api/business-data/requests' && method === 'POST') {
      const draft = body as { type?: string; applicant?: string; asset?: string; reason?: string; details?: Record<string, unknown> }
      const handover = draft.type === '资产交接'
      const selfServiceReturn = draft.type === '资产退还'
      const selfServiceGiveBack = draft.type === '资产归还'
      const selfServiceReceive = draft.type === '资产领用'
      const selfServiceBorrow = draft.type === '资产借用'
      const deviceRequest = draft.type === '办公设备申领'
      const immediate = handover && !approvalRequired || selfServiceReceive && !receiveApprovalRequired || selfServiceBorrow && !borrowApprovalRequired
      const selfServiceRequest = handover || selfServiceReturn || selfServiceGiveBack || selfServiceReceive || selfServiceBorrow || deviceRequest
      const item: Record<string, unknown> = {
        id: 'REQ-NEW',
        ...draft,
        ...(draft.details || {}),
        selfServiceRequest,
        status: selfServiceRequest ? immediate ? '已同意' : '待审批' : '审批中',
        system: immediate ? '系统自动审批' : selfServiceRequest ? '资产管理员审批' : 'ECP审批',
        currentNode: immediate ? '已归档' : selfServiceRequest ? '管理员审批' : '直属主管',
        date: '2026-07-22'
      }
      businessRequests.unshift(item)
      if (immediate) {
        const ids = new Set(Array.isArray(draft.details?.assetIds) ? draft.details.assetIds.map(String) : [])
        currentAssets.forEach((asset) => {
          if (!ids.has(String(asset.id))) return
          if (selfServiceReceive) {
            asset.owner = String(draft.applicant || '')
            asset.ownerSubject = 'E2E001'
            asset.status = '领用'
            asset.location = String(draft.details?.receiveLocation || asset.location || '')
            asset.receiveDate = String(draft.details?.receiveDate || '')
          } else if (selfServiceBorrow) {
            asset.owner = String(draft.applicant || '')
            asset.ownerSubject = 'E2E001'
            asset.status = '借用中'
            asset.location = String(draft.details?.borrowLocation || asset.location || '')
            asset.borrowDate = String(draft.details?.borrowDate || '')
            asset.expectedReturnDate = String(draft.details?.expectedReturnDate || '')
          } else {
            asset.owner = String(draft.details?.receiverName || '')
            asset.ownerSubject = String(draft.details?.receiverSubject || '')
            asset.location = String(draft.details?.handoverLocation || asset.location || '')
          }
        })
      }
      return fulfill({ item }, 201)
    }
    if (url.pathname.includes('/api/business-data/requests/') && url.pathname.endsWith('/decision')) return fulfill({ items: requests.map((item) => item.id === 'REQ-001' ? { ...item, status: '已完成', currentNode: '已归档' } : item) })
    if (url.pathname === '/api/business-data/stocktakes' && method === 'POST') return fulfill({ item: { id: 'STK-NEW', ...(body as object) } }, 201)
    if (url.pathname.startsWith('/api/business-data/stocktakes/') && method === 'PATCH') return fulfill({ items: [] })
    if (url.pathname === '/api/store' && method === 'GET') return fulfill({ values: currentStoreValues })
    if (url.pathname === '/api/store' && method === 'POST') return fulfill({ values: currentStoreValues })
    if (url.pathname === '/api/config/settings/category-notify' && method === 'PUT') {
      const value = (body as { value?: unknown } | null)?.value
      ;(currentStoreValues as Record<string, unknown>).assetCategoryNotifyConfigV1 = value
      return fulfill({ ok: true })
    }
    if (url.pathname.startsWith('/api/config/')) return fulfill({ ok: true })
    if (url.pathname === '/api/ecp/request-operators/stocktake-managers') return fulfill({ items: [
      { subject: 'admin-1', name: '测试管理员', company: '示例公司', department: '信息部' },
      { subject: 'admin-2', name: '资产管理员乙', company: '示例公司', department: '信息部' }
    ] })
    if (url.pathname === '/api/ecp/request-operators') return fulfill({ items: [
      { subject: 'admin-1', name: '资产管理员甲', company: '示例公司', department: '信息部' },
      { subject: 'admin-2', name: '资产管理员乙', company: '示例公司', department: '信息部' },
      { subject: 'admin-zhou', name: '周洲', company: '示例公司', department: '运维技术部' },
      { subject: 'admin-chen', name: '陈红琴', company: '示例公司', department: 'OA运维部' },
      { subject: 'admin-ma', name: '马宇丹', company: '示例公司', department: '行政管理' }
    ] })
    if (url.pathname === '/api/ecp/organization/stocktake-scope') return fulfill(organization)
    if (url.pathname === '/api/ecp/organization') return fulfill(organization)
    if (url.pathname.includes('/api/ecp/control-plane/iam/account-sets')) return fulfill({ items: organization.accountSets })
    if (url.pathname === '/api/ecp/directory/users') {
      const query = (url.searchParams.get('query') || '').toLowerCase()
      const current = Number(url.searchParams.get('page') || 1)
      const size = Number(url.searchParams.get('size') || 50)
      const filtered = employees.filter((item) => !query || [item.name, item.employeeNo, item.email].some((value) => value.toLowerCase().includes(query)))
      const start = (current - 1) * size
      return fulfill({ items: filtered.slice(start, start + size), current, size, total: filtered.length, totalPages: Math.ceil(filtered.length / size), hasNext: start + size < filtered.length })
    }
    if (url.pathname === '/api/system/integrations' && method === 'GET') return fulfill({ items: [{ id: 'int-1', code: 'ECP', name: 'ECP平台', provider: 'ECP', baseUrl: 'https://ecp.example.com', enabled: true, config: {}, secretConfigured: true, version: 1, updatedAt: '2026-07-19T10:00:00Z' }] })
    if (url.pathname === '/api/system/forms' && method === 'GET') return fulfill({ items: [{ id: 'form-1', code: 'ASSET_APPLY', name: '资产申请表', description: '资产申请', enabled: true, schema: {}, version: 1, updatedAt: '2026-07-19T10:00:00Z' }] })
    if (url.pathname === '/api/system/audit-logs/export' && method === 'GET') {
      return route.fulfill({
        status: 200,
        headers: {
          'content-type': 'text/csv; charset=utf-8',
          'content-disposition': 'attachment; filename="audit-logs.csv"'
        },
        body: '\uFEFF"操作时间","操作人","模块","操作"\r\n"2026-11-18 10:23:00","测试管理员","资产","领用"\r\n'
      })
    }
    if (url.pathname === '/api/system/audit-logs/events/login' && method === 'POST') return fulfill({ recorded: true })
    if (url.pathname === '/api/system/audit-logs/events/logout' && method === 'POST') return fulfill({ recorded: true })
    if (url.pathname === '/api/system/audit-logs' && method === 'GET') return fulfill({ items: [{ id: 'log-1', occurredAt: '2026-11-18T02:23:00Z', operatorSubject: 'sub-admin', operatorAccount: 'admin@example.com', operatorName: '测试管理员', operatorRole: '应用管理员', httpMethod: 'POST', requestPath: '/api/assets/commands/receive', module: '资产', action: '领用', targetType: '资产', targetId: 'ThinkPad E14（AST-001）', summary: '测试管理员 领用 ThinkPad E14（AST-001）成功', statusCode: 200, success: true, durationMs: 35, clientIp: '127.0.0.1', userAgent: 'E2E', detail: { command: 'receive', assetIds: ['AST-001'] } }, { id: 'log-2', occurredAt: '2026-11-18T02:20:00Z', operatorSubject: 'sub-auditor', operatorAccount: 'auditor@example.com', operatorName: '审计员', operatorRole: '审计员', httpMethod: 'POST', requestPath: '/api/business-data/requests/REQ-1/decision', module: '审批', action: '审批申请', targetType: '申请单', targetId: 'REQ-1', summary: '审计员 审批申请 REQ-1 失败：无权审批该申请', statusCode: 403, success: false, durationMs: 12, clientIp: '127.0.0.1', userAgent: 'E2E', detail: null }], total: 2, page: 1, pageSize: 20, modules: ['审批', '资产'], stats: { since: '2026-11-17T02:00:00Z', total: 2, operators: 2, failed: 1 } })
    return fulfill({ error: `Unhandled test API: ${method} ${path}` }, 501)
  })
  return state
}
