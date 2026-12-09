import { defineConfig, type Plugin } from 'vite'
import vue from '@vitejs/plugin-vue'

const browserQaApi = (): Plugin => {
  const assets: Array<Record<string, unknown>> = [
    { id: 'QA-LX-001', name: '凌雄租赁笔记本', status: '空闲', category: 'IT设备', type: '设备', owner: '未分配', ownerSubject: '', department: '研发部', departmentUnionId: 'dep-rd', company: '示例公司', companyUnionId: 'company-1', ownerCompany: '示例公司', location: '杭州仓库', custodian: '测试管理员', model: 'ThinkBook 14+', brand: 'Lenovo', sn: 'LX-QA-001', assetTag: '', supplier: '凌雄租赁', price: 6800, purchaseDate: '2026-07-01', warrantyDate: '', note: '' },
    { id: 'QA-OWN-002', name: '自有显示器', status: '空闲', category: '显示器', type: '设备', owner: '未分配', ownerSubject: '', department: '前端组', departmentUnionId: 'dep-fe', company: '示例公司', companyUnionId: 'company-1', ownerCompany: '示例公司', location: '杭州仓库', custodian: '测试管理员', model: 'U2724D', brand: 'Dell', sn: 'QA-OWN-002', assetTag: '', supplier: '普通供应商', price: 3200, purchaseDate: '2026-07-01', warrantyDate: '', note: '' }
  ]
  const stocktakeOrganization = {
    accountSets: [],
    roots: [{ key: 'company-1', unionId: 'company-1', externalId: null, name: '示例公司', nodeType: 'company', path: '/', fullPath: '/示例公司', status: 'enabled', sourceType: 'ECP', accountSetUnionId: null, companyUnionId: 'company-1', parentUnionId: null, leaderName: '', level: 0, directSubjects: [], memberSubjects: [], children: [{ key: 'dep-rd', unionId: 'dep-rd', externalId: null, name: '研发部', nodeType: 'department', path: '/示例公司', fullPath: '/示例公司/研发部', status: 'enabled', sourceType: 'ECP', accountSetUnionId: null, companyUnionId: 'company-1', parentUnionId: 'company-1', leaderName: '', level: 1, directSubjects: [], memberSubjects: [], children: [{ key: 'dep-fe', unionId: 'dep-fe', externalId: null, name: '前端组', nodeType: 'department', path: '/示例公司/研发部', fullPath: '/示例公司/研发部/前端组', status: 'enabled', sourceType: 'ECP', accountSetUnionId: null, companyUnionId: 'company-1', parentUnionId: 'dep-rd', leaderName: '', level: 2, directSubjects: [], memberSubjects: [], children: [] }] }] }],
    users: [], capabilities: { sync: false, syncConfiguration: false, accountSetSettings: false, unavailableReason: null }, warnings: [], fetchedAt: null
  }
  const disposals: Array<Record<string, unknown>> = []
  const qaCategoryNotify: { value?: unknown } = {}
  const qaDirectoryUsers = [
    { subject: 'qa-zhang', name: '张三', employeeNo: 'QA0001', email: 'zhangsan@example.com', departments: [{ name: '研发部' }], company: { name: '示例公司' } },
    { subject: 'qa-li', name: '李四', employeeNo: 'QA0007', email: 'lisi@example.com', departments: [{ name: '前端组' }], company: { name: '示例公司' } },
    { subject: 'qa-wang', name: '王五', employeeNo: 'QA0008', email: 'wangwu@example.com', departments: [{ name: '后端组' }], company: { name: '示例公司' } },
    { subject: 'qa-employee-2', name: '员工2', employeeNo: 'QA0002', email: 'employee2@example.com', departments: [{ name: '综合部' }], company: { name: '示例公司' } },
    { subject: 'qa-employee-3', name: '员工3', employeeNo: 'QA0003', email: 'employee3@example.com', departments: [{ name: '研发部' }], company: { name: '示例公司' } },
    { subject: 'qa-zhou', name: '周洲', employeeNo: 'QA0004', email: 'zhouzhou@example.com', departments: [{ name: '运维技术部' }], company: { name: '示例公司' } },
    { subject: 'qa-chen', name: '陈红琴', employeeNo: 'QA0005', email: 'chenhongqin@example.com', departments: [{ name: 'OA运维部' }], company: { name: '示例公司' } },
    { subject: 'qa-ma', name: '马宇丹', employeeNo: 'QA0006', email: 'mayudan@example.com', departments: [{ name: '行政管理' }], company: { name: '示例公司' } },
    { subject: 'qa-liu', name: '刘洋', employeeNo: 'QA0009', email: 'liuyang@example.com', departments: [{ name: '财务部' }], company: { name: '示例公司' } },
    { subject: 'qa-zhao', name: '赵敏', employeeNo: 'QA0010', email: 'zhaomin@example.com', departments: [{ name: '人力资源部' }], company: { name: '示例公司' } },
    { subject: 'qa-sun', name: '孙磊', employeeNo: 'QA0011', email: 'sunlei@example.com', departments: [{ name: '信息安全部' }], company: { name: '示例公司' } },
    { subject: 'qa-wu', name: '吴倩', employeeNo: 'QA0012', email: 'wuqian@example.com', departments: [{ name: '采购部' }], company: { name: '示例公司' } }
  ]
  const json = (response: import('node:http').ServerResponse, value: unknown, status = 200): void => {
    response.statusCode = status
    response.setHeader('Content-Type', 'application/json; charset=utf-8')
    response.end(JSON.stringify(value))
  }
  const body = (request: import('node:http').IncomingMessage): Promise<Record<string, unknown>> => new Promise((resolve) => {
    let value = ''
    request.on('data', (chunk) => { value += String(chunk) })
    request.on('end', () => { try { resolve(JSON.parse(value || '{}')) } catch { resolve({}) } })
  })

  return {
    name: 'browser-qa-api',
    configureServer(server) {
      server.middlewares.use(async (request, response, next) => {
        const path = String(request.url || '').split('?')[0]
        if (path === '/api/system/legacy-asset-sync/status' && request.method === 'GET') return json(response, {
          sourceSystem: 'bear-rental-ams', sourceOfTruth: 'legacy-ams', baseUrl: 'https://ams.example.com', readOnly: true,
          schedule: '0 0/30 * * * *', timeZone: 'Asia/Shanghai', status: 'SUCCESS', fetchedCount: 1,
          appliedCount: 1, failedCount: 0, startedAt: '2026-08-31T08:00:00Z', completedAt: '2026-08-31T08:00:02Z'
        })
        if (path === '/api/system/legacy-asset-sync/history' && request.method === 'GET') return json(response, {
          items: [{ id: 'ams-sync-run-001', status: 'SUCCESS', fetchedCount: 1, appliedCount: 1, failedCount: 0, windowStart: '2026-08-31T08:00:00Z', windowEnd: '2026-08-31T08:00:02Z', startedAt: '2026-08-31T08:00:00Z', completedAt: '2026-08-31T08:00:02Z' }],
          page: 1, pageSize: 10, total: 1
        })
        if (path === '/api/system/legacy-asset-sync/history/ams-sync-run-001/items' && request.method === 'GET') return json(response, {
          items: [{ id: 1, sourceAssetId: '7', assetCode: 'PC-007', assetName: '研发笔记本', ownerName: '张三', departmentName: '研发部', assetCategory: '笔记本', brand: 'Lenovo', model: 'ThinkBook 14+', serialNo: 'SN-007', companyName: 'Access', ownerCompanyName: 'Access', locationName: '上海办公室', assetStatus: '领用', operation: 'UPSERT', result: 'WRITTEN', sourcePayload: '{"assetId":7,"assetCode":"PC-007","employeeName":"张三"}', recordedAt: '2026-08-31T08:00:02Z' }],
          page: 1, pageSize: 20, total: 1
        })
        if (path === '/api/system/integrations' && request.method === 'GET') return json(response, {
          items: [{ id: 'int-1', code: 'ECP', name: 'ECP平台', provider: 'ECP', baseUrl: 'https://ecp.example.com', enabled: true, config: {}, secretConfigured: true, version: 1, updatedAt: '2026-07-19T10:00:00Z' }]
        })
        if (path === '/api/auth/ecp/me' && request.method === 'GET') return json(response, {
          user: { directorySubject: 'qa-admin', roleCode: 'super_admin', department: '信息部', departmentUnionIds: ['dep-it'], permissionCodes: [], featureCodes: [] }
        })
        if (path === '/api/assets' && request.method === 'GET') return json(response, { items: assets, disposedCount: 1 })
        if (path === '/api/assets/self-service/available' && request.method === 'GET') return json(response, { items: assets.filter((asset) => asset.status === '空闲') })
        if (path === '/api/asset-operations') return json(response, { items: [], total: 0 })
        if (path === '/api/business-data') return json(response, { values: { requests: [], stocktakes: [] }, versions: {} })
        if (path === '/api/store') return json(response, { values: {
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
          assetPortalSelfServiceSettingsV9: {
            receiveAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '', categories: ['IT设备'] },
            borrowAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '', categories: ['IT设备'] },
            returnAsset: { enabled: true, remarkRequired: false, remarkPrompt: '' },
            giveBackAsset: { enabled: true, remarkRequired: false, remarkPrompt: '' },
            handoverAsset: { enabled: true, approvalRequired: true, remarkRequired: false, remarkPrompt: '' },
            deviceRequest: { enabled: false, remarkRequired: false, remarkPrompt: '', allowEmployeeAddDevice: true },
            signSettings: {}
          },
          ...(qaCategoryNotify.value ? { assetCategoryNotifyConfigV1: qaCategoryNotify.value } : {})
        } })
        if (path === '/api/config/settings/category-notify') {
          if (request.method !== 'PUT') return next()
          const draft = await body(request)
          qaCategoryNotify.value = draft.value
          return json(response, { ok: true })
        }
        if (path === '/api/ecp/directory/users' && request.method === 'GET') {
          const url = new URL(String(request.url || '/'), 'http://127.0.0.1')
          const query = (url.searchParams.get('query') || '').trim().toLowerCase()
          const current = Number(url.searchParams.get('page') || 1)
          const size = Number(url.searchParams.get('size') || 50)
          const filtered = qaDirectoryUsers.filter((item) => !query
            || [item.name, item.employeeNo, item.email, item.departments[0]?.name || '']
              .some((value) => value.toLowerCase().includes(query)))
          const start = (current - 1) * size
          return json(response, {
            items: filtered.slice(start, start + size), current, size, total: filtered.length,
            totalPages: Math.ceil(filtered.length / size), hasNext: start + size < filtered.length
          })
        }
        if (path === '/api/ecp/request-operators/stocktake-managers' && request.method === 'GET') return json(response, {
          items: [
            { subject: 'qa-admin', name: '测试管理员', company: '示例公司', department: '信息部' },
            { subject: 'qa-admin-2', name: '测试资产管理员', company: '示例公司', department: '信息部' }
          ]
        })
        if (path === '/api/ecp/organization/stocktake-scope' && request.method === 'GET') return json(response, stocktakeOrganization)
        if (path === '/api/ecp/request-operators' && request.method === 'GET') return json(response, {
          items: [
            { subject: 'qa-admin', name: '测试资产管理员', company: '示例公司', department: '信息部' },
            { subject: 'qa-zhou', name: '周洲', company: '示例公司', department: '运维技术部' },
            { subject: 'qa-chen', name: '陈红琴', company: '示例公司', department: 'OA运维部' },
            { subject: 'qa-ma', name: '马宇丹', company: '示例公司', department: '行政管理' }
          ]
        })
        if (path === '/api/asset-disposals' && request.method === 'GET') return json(response, { items: disposals })
        if (path === '/api/asset-disposals' && request.method === 'POST') {
          const draft = await body(request)
          const ids = new Set(Array.isArray(draft.assetIds) ? draft.assetIds.map(String) : [])
          const lines: Array<Record<string, unknown>> = assets.filter((asset) => ids.has(String(asset.id))).map((asset) => ({ ...asset, assetId: asset.id, previousStatus: '空闲', status: '待处置' }))
          const lingxiongAssetIds = lines.filter((line) => String(line.supplier).includes('凌雄')).map((line) => String(line.assetId))
          const item = { ...draft, id: 'CZ202607310001', status: '待处置', createdAt: new Date().toISOString(), createdDate: '2026-07-31', assetCount: lines.length, assets: lines, lingxiongAssetIds, integrationRequired: lingxiongAssetIds.length > 0, syncStatus: lingxiongAssetIds.length ? '待推送' : '无需同步', managerReminderStatus: lingxiongAssetIds.length ? '待提醒' : '无需提醒' }
          disposals.unshift(item)
          assets.forEach((asset) => { if (ids.has(String(asset.id))) asset.status = '处置中' })
          return json(response, { item }, 201)
        }
        if (path.startsWith('/api/asset-disposals/') && path.endsWith('/complete')) {
          const id = path.split('/')[3]
          const item = disposals.find((candidate) => candidate.id === id) as { assets?: Array<Record<string, unknown>>; status?: string; completedAt?: string } | undefined
          item?.assets?.forEach((line) => { if (line.status === '待处置') line.status = '已处置' })
          if (item) {
            const statuses = new Set(item.assets?.map((line) => String(line.status)) || [])
            item.status = statuses.has('已取消') ? '部分取消' : '已处置'
            item.completedAt = new Date().toISOString()
          }
          return json(response, { items: disposals })
        }
        if (path.startsWith('/api/asset-disposals/') && path.endsWith('/cancel')) {
          const command = await body(request)
          const id = path.split('/')[3]
          const item = disposals.find((candidate) => candidate.id === id) as { assets?: Array<Record<string, unknown>>; status?: string } | undefined
          const ids = new Set(Array.isArray(command.assetIds) ? command.assetIds.map(String) : [])
          item?.assets?.forEach((line) => { if (ids.has(String(line.assetId))) line.status = '已取消' })
          const statuses = new Set(item?.assets?.map((line) => String(line.status)) || [])
          if (item) item.status = statuses.size === 1 && statuses.has('已取消') ? '已取消' : '部分取消'
          return json(response, { items: disposals })
        }
        next()
      })
    }
  }
}

export default defineConfig({
  plugins: [vue(), browserQaApi()],
  define: {
    'import.meta.env.VITE_DISABLE_ASSET_STREAM': JSON.stringify('1')
  },
  resolve: {
    alias: [
      { find: './ecp', replacement: new URL('./tests/e2e/mocks/ecp.ts', import.meta.url).pathname },
      { find: '../../ecp', replacement: new URL('./tests/e2e/mocks/ecp.ts', import.meta.url).pathname },
      { find: '@acg/ecp-auth-vue/workspace/vue', replacement: new URL('./tests/e2e/mocks/AuthzWorkspaceHost.vue', import.meta.url).pathname }
    ]
  },
  server: {
    host: '127.0.0.1',
    port: 4174,
    strictPort: true
  }
})
