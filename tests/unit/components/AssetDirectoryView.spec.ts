import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { ElMessageBox } from 'element-plus'

const useAssetsMock = vi.hoisted(() => vi.fn())
const usePortalSessionMock = vi.hoisted(() => vi.fn())
const useTerminalModeMock = vi.hoisted(() => vi.fn())
const searchDirectoryPeopleMock = vi.hoisted(() => vi.fn())
const routeMock = vi.hoisted(() => ({ path: '/assets', query: {} as Record<string, string | string[]> }))
const replaceMock = vi.hoisted(() => vi.fn(() => Promise.resolve()))

vi.mock('../../../src/features/assets/composables/useAssets', () => ({ useAssets: useAssetsMock }))
vi.mock('../../../src/core/auth/portal-session', () => ({ usePortalSession: usePortalSessionMock }))
vi.mock('../../../src/core/auth/terminal-mode', () => ({ useTerminalMode: useTerminalModeMock }))
vi.mock('../../../src/features/assets/api/assets.api', () => ({ searchDirectoryPeople: searchDirectoryPeopleMock }))
vi.mock('vue-router', () => ({
  useRoute: () => routeMock,
  useRouter: () => ({ push: vi.fn(), replace: replaceMock })
}))

import AssetDirectoryView from '../../../src/features/assets/components/AssetDirectoryView.vue'

beforeEach(() => {
  routeMock.path = '/assets'
  routeMock.query = {}
  replaceMock.mockClear()
})

const assets = Array.from({ length: 1832 }, (_, index) => ({
  id: `AST-${index + 1}`,
  name: `资产${index + 1}`,
  status: index % 5 === 0 ? '领用' : '空闲',
  category: 'IT设备', type: '设备', owner: index % 5 === 0 ? '张三' : '未分配', ownerSubject: '',
  department: index === 0 ? '研发部' : '', employeeCode: index === 0 ? 'A-001' : '', email: index === 0 ? 'zhangsan@example.com' : '', company: '示例公司', location: '仓库', custodian: '管理员', model: 'M1', brand: '品牌', sn: `SN-${index + 1}`,
  assetTag: '', supplier: '', price: 1, purchaseDate: '2026-08-01', warrantyDate: '', note: ''
}))

const operations = [
  { id: 'RK-1', type: 'INBOUND', assetId: 'AST-1', status: '已入库', date: '2026-08-01', operator: '管理员', company: '示例公司', location: '仓库', sourceType: '新增资产' },
  { id: 'LY-1', type: 'RECEIVE', assetId: 'AST-1', status: '已完成', date: '2026-08-02', operator: '管理员', party: '张三', company: '示例公司', location: '办公室' },
  { id: 'TK-1', type: 'RETURN', assetId: 'AST-1', status: '已完成', date: '2026-08-03', operator: '管理员', party: '张三', company: '示例公司', location: '仓库' }
]

const mountAssetList = async () => {
  const wrapper = mount(AssetDirectoryView, {
    props: { mode: 'list' },
    global: {
      stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
      directives: { loading: {}, 'resizable-columns': {} }
    }
  })
  await wrapper.vm.$nextTick()
  return wrapper
}

describe('asset directory render smoke', () => {
  it.each(['inbound', 'receive-return'] as const)('mounts %s with production-shaped data', async (mode) => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: operations },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:inbound:view', 'asset:receive_return:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const errors: unknown[] = []
    const original = console.error
    console.error = (...args: unknown[]) => { errors.push(args); original(...args) }
    try {
      const wrapper = mount(AssetDirectoryView, {
        props: { mode },
        global: {
          stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
          directives: { loading: {}, 'resizable-columns': {} }
        }
      })
      await wrapper.vm.$nextTick()
      expect(wrapper.find('section.asset-list-page').exists()).toBe(true)
      expect(wrapper.text()).toContain(mode === 'inbound' ? '入库状态' : '领用状态')
      wrapper.unmount()
    } finally {
      console.error = original
    }
    expect(errors.filter((args) => Array.isArray(args) && String(args[0]).includes('[Vue warn]')).length).toBe(0)
  })

  it('locks the nine default columns and shows optional columns only when selected', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const headers = wrapper.find('table.asset-list-table').findAll('thead th').map((header) => header.text()).slice(1)
    expect(headers).toEqual(['资产状态', '资产编码', '资产名称', '资产分类', '品牌', '型号', '设备序列号', '所在位置', '使用人'])
    const setupState = (wrapper.vm as unknown as { $: { setupState: {
      listVisibleColumns: string[]
      toggleListColumn: (key: string, checked: boolean) => void
      assetAdvanced: { status: string[], category: string[], type: string[] }
      clearAssetAdvancedMultiFilter: (key: 'status' | 'category' | 'type') => void
    } } }).$.setupState
    setupState.toggleListColumn('status', false)
    expect(setupState.listVisibleColumns).toEqual(['status', 'code', 'name', 'category', 'brand', 'model', 'sn', 'location', 'owner'])
    setupState.toggleListColumn('email', true)
    await wrapper.vm.$nextTick()
    await wrapper.find('input[aria-label="搜索资产"]').setValue('zhangsan@example.com')
    await wrapper.vm.$nextTick()
    const selectedHeaders = wrapper.find('table.asset-list-table').findAll('thead th').map((header) => header.text())
    expect(selectedHeaders).toContain('电子邮箱')
    expect(wrapper.text()).toContain('zhangsan@example.com')
    expect(wrapper.findAll('tbody tr')).toHaveLength(1)

    setupState.assetAdvanced.category = ['不存在的分类']
    await wrapper.vm.$nextTick()
    expect(wrapper.find('tbody tr.empty-row').exists()).toBe(true)
    setupState.assetAdvanced.category = ['不存在的分类', 'IT设备']
    setupState.assetAdvanced.type = ['不存在的类型', '设备']
    await wrapper.vm.$nextTick()
    expect(wrapper.find('tbody tr.empty-row').exists()).toBe(false)
    expect(wrapper.find('tbody').text()).toContain('资产1')
    setupState.assetAdvanced.type = ['不存在的类型']
    await wrapper.vm.$nextTick()
    expect(wrapper.find('tbody tr.empty-row').exists()).toBe(true)

    setupState.assetAdvanced.status = ['领用', '空闲']
    setupState.assetAdvanced.category = ['IT设备']
    setupState.assetAdvanced.type = ['设备']
    await wrapper.vm.$nextTick()
    const statusFilter = wrapper.get('[data-filter-kind="asset-status"]')
    expect(statusFilter.text()).toBe('资产状态：领用，空闲×')
    expect(statusFilter.get('button[aria-label="清除资产状态筛选"]').text()).toBe('×')
    expect(wrapper.get('[data-filter-kind="asset-category"]').text()).toBe('资产分类：IT设备×')
    expect(wrapper.get('[data-filter-kind="asset-type"]').text()).toBe('品牌/类型：设备×')
    setupState.clearAssetAdvancedMultiFilter('status')
    setupState.clearAssetAdvancedMultiFilter('category')
    setupState.clearAssetAdvancedMultiFilter('type')
    await wrapper.vm.$nextTick()
    expect(setupState.assetAdvanced.status).toEqual([])
    expect(setupState.assetAdvanced.category).toEqual([])
    expect(setupState.assetAdvanced.type).toEqual([])
    expect(wrapper.findAll('[data-filter-kind="asset-status"]')).toHaveLength(0)
    expect(wrapper.findAll('[data-filter-kind="asset-category"]')).toHaveLength(0)
    expect(wrapper.findAll('[data-filter-kind="asset-type"]')).toHaveLength(0)
    wrapper.unmount()
  })

  it('applies multi-select category and type filters with exact OR and AND semantics', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const filteredAssets = [
      ['A', '分类甲', 'IT设备', '设备', '空闲'],
      ['B', '分类乙', '后勤设备', '设备', '空闲'],
      ['C', '分类丙', 'IT设备', '办公设备', '空闲'],
      ['D', '分类丁', '后勤设备', '办公设备', '领用'],
      ['E', '分类戊', 'IT设备备份', '设备', '空闲'],
      ['F', '分类己', ' IT设备 ', '设备', '空闲']
    ].map(([suffix, name, category, type, status]) => ({
      ...assets[0], id: `MULTI-${suffix}`, name, category, type, status, owner: '未分配', email: '', sn: `MULTI-SN-${suffix}`
    }))
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: filteredAssets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: { template: '<div class="drawer-stub"><slot name="header" /><slot /></div>' }, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const setupState = (wrapper.vm as unknown as { $: { setupState: {
      assetAdvanced: { status: string[], category: string[], type: string[] }
      assetAdvancedDraft: { status: string[], category: string[], type: string[] }
      syncAdvancedDraft: () => void
      clearAssetAdvancedMultiFilter: (key: 'status' | 'category' | 'type') => void
    } } }).$.setupState

    setupState.assetAdvancedDraft.category = ['IT设备', '后勤设备']
    setupState.assetAdvancedDraft.type = ['设备']
    await wrapper.find('form.advanced-search-form').trigger('submit')
    await wrapper.vm.$nextTick()
    expect(setupState.assetAdvanced.category).toEqual(['IT设备', '后勤设备'])
    let tableText = wrapper.find('tbody').text()
    expect(tableText).toContain('分类甲')
    expect(tableText).toContain('分类乙')
    expect(tableText).toContain('分类己')
    expect(tableText).not.toContain('分类丙')
    expect(tableText).not.toContain('分类丁')
    expect(tableText).not.toContain('分类戊')

    setupState.assetAdvancedDraft.category.push('临时分类')
    expect(setupState.assetAdvanced.category).toEqual(['IT设备', '后勤设备'])
    setupState.syncAdvancedDraft()
    expect(setupState.assetAdvancedDraft.category).toEqual(['IT设备', '后勤设备'])
    setupState.assetAdvancedDraft.category = ['IT设备']
    setupState.assetAdvancedDraft.type = ['设备', '办公设备']
    await wrapper.find('form.advanced-search-form').trigger('submit')
    await wrapper.vm.$nextTick()
    tableText = wrapper.find('tbody').text()
    expect(tableText).toContain('分类甲')
    expect(tableText).toContain('分类丙')
    expect(tableText).toContain('分类己')
    expect(tableText).not.toContain('分类乙')
    expect(tableText).not.toContain('分类丁')
    expect(tableText).not.toContain('分类戊')

    setupState.assetAdvancedDraft.type = ['不存在的类型']
    await wrapper.find('form.advanced-search-form').trigger('submit')
    await wrapper.vm.$nextTick()
    expect(wrapper.find('tbody tr.empty-row').exists()).toBe(true)

    setupState.clearAssetAdvancedMultiFilter('category')
    setupState.clearAssetAdvancedMultiFilter('type')
    await wrapper.vm.$nextTick()
    tableText = wrapper.find('tbody').text()
    for (const name of ['分类甲', '分类乙', '分类丙', '分类丁', '分类戊', '分类己']) expect(tableText).toContain(name)
    wrapper.unmount()
  })

  it('clears prior selections when the asset search changes', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })

    await wrapper.get('input[aria-label="选择AST-2"]').setValue(true)
    await wrapper.get('input[aria-label="搜索资产"]').setValue('张三')
    await wrapper.vm.$nextTick()

    const selected = (wrapper.vm as unknown as { $: { setupState: { selected: unknown[] } } }).$.setupState.selected
    expect(selected).toEqual([])
    wrapper.unmount()
  })

  it('marks public receive assets in the asset list', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const publicAsset = { ...assets[0], id: 'PUBLIC-ASSET-LIST-1', status: '领用', legacySourcePayload: { useType: 2 } }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [publicAsset] }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    expect(wrapper.find('.asset-list-table .public-receive-status-cell .public-receive-corner').exists()).toBe(true)
    wrapper.unmount()
  })

  it('shows legacy public receive assets in the public receive tab', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const publicAsset = {
      ...assets[0], id: 'PUBLIC-ASSET-1', assetCode: '010600019', status: '领用', owner: '未分配', department: 'IT与信息安全组',
      legacySourcePayload: { useType: 2 }
    }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [publicAsset] }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'receive-return' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.get('.receive-return-tab:nth-child(2)').trigger('click')
    await wrapper.vm.$nextTick()
    expect(wrapper.text()).toContain('公共领用')
    expect(wrapper.text()).toContain('010600019')
    expect(wrapper.text()).toContain('公用')
    expect(wrapper.text()).toContain('IT与信息安全组')
    expect(wrapper.find('.public-receive-corner').exists()).toBe(true)
    wrapper.unmount()
  })

  it('never labels the asset administrator as the operator and does not invent receive history', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const historyAsset = {
      ...assets[0], id: 'HISTORY-ASSET', assetCode: '010100398', owner: '未分配', status: '空闲', custodian: '周洲',
      lifecycle: [
        ['2026-11-18 14:18', '管理员状态调整', '袁其博 将 ThinkPad E14 从 交接待签字 调整为 空闲：test'],
        ['2026-11-18 13:46', '基础数据联动', '资产分类由 器械设备 更新为 后勤设备']
      ]
    }
    const assignedAsset = {
      ...historyAsset, id: 'ASSIGNED-ASSET', assetCode: '080300001', owner: '曹晓文', status: '领用',
      lifecycle: [['2026-11-18 13:46', '基础数据联动', '资产分类由 器械设备 更新为 后勤设备']]
    }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [historyAsset, assignedAsset] }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: { detailOperationRows: (item: typeof historyAsset) => Array<{ operator: string; action: string }> } } }).$.setupState
    const historyRows = state.detailOperationRows(historyAsset)
    expect(historyRows.find((row) => row.action === '管理员状态调整')?.operator).toBe('袁其博')
    expect(historyRows.find((row) => row.action === '基础数据联动')?.operator).toBe('未提供操作人')
    expect(historyRows.some((row) => row.operator === '周洲')).toBe(false)
    const assignedRows = state.detailOperationRows(assignedAsset)
    expect(assignedRows.some((row) => row.action === '资产领用')).toBe(false)
    expect(assignedRows.every((row) => row.operator !== '周洲')).toBe(true)
    wrapper.unmount()
  })

  it('closes the stale detail snapshot after a flow status adjustment', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const pending = {
      ...assets[0], id: 'AST-ADMIN-DETAIL', assetCode: '010600201', name: '详情状态回归电脑',
      status: '交接待签字', owner: '待签收人', ownerSubject: 'sub-pending', location: '研发办公室'
    }
    const command = vi.fn().mockResolvedValue(undefined)
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [pending] }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:update'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'receive-return' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      detail: typeof pending | null
      beginAdminStatus: (items: Array<typeof pending>) => void
      adminStatusNote: string
      submitAdminStatus: () => Promise<void>
    } } }).$.setupState
    state.detail = pending
    state.beginAdminStatus([pending])
    state.adminStatusNote = '交接长期未签字，管理员确认调整'
    await state.submitAdminStatus()

    expect(state.detail).toBeNull()
    expect(command).toHaveBeenCalledWith('admin-status', [pending.id], expect.objectContaining({
      targetStatus: '空闲', note: '交接长期未签字，管理员确认调整'
    }))
    wrapper.unmount()
  })

  it('defaults the operator to the signed-in manager instead of the asset category', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const assigned = { ...assets[0], id: 'OPERATOR-ASSIGNED', status: '领用', category: '笔记本电脑', location: '研发办公室' }
    const idle = { ...assets[0], id: 'OPERATOR-IDLE', status: '空闲', category: '手机', location: '仓库' }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [assigned, idle] }, operations: { value: [] },
      business: { value: { requests: [] } },
      store: { value: {
        assetCategoryTree: [
          { id: 'it', name: 'IT设备', children: [{ id: 'laptop', name: '笔记本电脑', children: [] }] },
          { id: 'mobile', name: '移动设备', children: [{ id: 'phone', name: '手机', children: [] }] }
        ],
        assetLocationTree: []
      } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      authorizedAdministrators: Array<{ subject: string; name: string; company: string; department: string }>
      openAction: (item: typeof assigned, action: 'handover' | 'receive') => Promise<void>
      actionForm: { operator: string }
      actionOperatorAuto: boolean
      actionOperatorSelectable: boolean
    } } }).$.setupState
    state.authorizedAdministrators = [
      { subject: 'zhou', name: '周洲', company: '示例公司', department: '运维技术部' },
      { subject: 'chen', name: '陈红琴', company: '示例公司', department: 'OA运维部' }
    ]

    await state.openAction(assigned, 'handover')
    expect(state.actionOperatorSelectable).toBe(true)
    expect(state.actionForm.operator).toBe('管理员')
    expect(state.actionOperatorAuto).toBe(false)

    await state.openAction(idle, 'receive')
    expect(state.actionOperatorSelectable).toBe(false)
    expect(state.actionForm.operator).toBe('管理员')
    expect(state.actionOperatorAuto).toBe(false)
    wrapper.unmount()
  })

  it('keeps the signed-in manager for a handover that spans categories', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const itAsset = { ...assets[0], id: 'OP-IT-MIX', status: '领用', category: '笔记本电脑', location: '研发办公室' }
    const adminAsset = { ...assets[1], id: 'OP-ADMIN-MIX', status: '领用', category: '办公家具', location: '研发办公室' }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [itAsset, adminAsset] }, operations: { value: [] },
      business: { value: { requests: [] } },
      store: { value: {
        assetCategoryTree: [
          { id: 'it', name: 'IT设备', children: [{ id: 'laptop', name: '笔记本电脑', children: [] }] },
          { id: 'admin', name: '行政资产', children: [{ id: 'furniture', name: '办公家具', children: [] }] }
        ],
        assetLocationTree: []
      } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      authorizedAdministrators: Array<{ subject: string; name: string; company: string; department: string }>
      openActionForIds: (items: Array<typeof itAsset>, action: 'handover') => Promise<void>
      actionForm: { operator: string }
      actionOperatorSplitRequired: boolean
      actionOperatorWarning: string
    } } }).$.setupState
    state.authorizedAdministrators = [
      { subject: 'zhou', name: '周洲', company: '示例公司', department: '运维技术部' },
      { subject: 'ma', name: '马宇丹', company: '示例公司', department: '行政管理' }
    ]

    await state.openActionForIds([itAsset, adminAsset], 'handover')
    expect(state.actionOperatorSplitRequired).toBe(false)
    expect(state.actionForm.operator).toBe('管理员')
    wrapper.unmount()
  })

  it('shows the asset custodian in handover rows instead of the process operator', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const handoverAsset = { ...assets[0], id: 'JJ-CUST-1', status: '领用', custodian: '周洲' }
    const handoverOperation = {
      id: 'JJ-CUST-1', type: 'HANDOVER', assetId: 'JJ-CUST-1', status: '已完成', date: '2026-11-23',
      operator: '郁嘉诚', party: '李四', company: '示例公司', department: '研发部', location: '研发办公室'
    }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [handoverAsset] }, operations: { value: [handoverOperation] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:receive_return:view'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'handover' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      modeRows: Array<{ custodian: string; operator: string }>
    } } }).$.setupState
    expect(state.modeRows).toHaveLength(1)
    expect(state.modeRows[0].custodian).toBe('周洲')
    expect(state.modeRows[0].operator).toBe('郁嘉诚')
    wrapper.unmount()
  })

  it('submits an optional purchase date with the edited serial number and image', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const editAsset = {
      ...assets[0], id: 'AST-EDIT-1', name: '待编辑资产', category: 'IT设备', ownerCompany: '示例公司',
      custodian: '管理员', brand: '品牌', model: 'M1', sn: 'SN-OLD', location: '仓库', purchaseMethod: '采购',
      purchaseDate: '2026-08-01', financeCode: 'FIN-OLD'
    }
    const command = vi.fn().mockResolvedValue(undefined)
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: [editAsset] }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:update'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = mount(AssetDirectoryView, {
      props: { mode: 'list' },
      global: {
        stubs: { ElAlert: true, ElDropdown: true, ElDropdownMenu: true, ElDropdownItem: true, ElSelect: true, ElOption: true, ElDrawer: true, ElDialog: true, ElTable: true, ElTableColumn: true, ElPagination: true, ElForm: true, ElFormItem: true, ElInput: true, ElInputNumber: true, ElDatePicker: true, ElAutocomplete: true, ElButton: true, ElCheckbox: true, ElCheckboxGroup: true, ElRadio: true, ElRadioGroup: true, ElRadioButton: true, ElPopover: true, ElTreeSelect: true, ElTooltip: true, ElIcon: true, ElAvatar: true, ElEmpty: true, ElResult: true, ElProgress: true, ElSkeleton: true, ElSwitch: true, ElTabs: true, ElTabPane: true, ElTag: true },
        directives: { loading: {}, 'resizable-columns': {} }
      }
    })
    await wrapper.vm.$nextTick()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      authorizedAdministrators: Array<{ subject: string; name: string; company: string; department: string }>
      openEdit: (items: Array<typeof editAsset>) => Promise<void>
      submitEdit: () => Promise<void>
      editForm: { purchaseDate: string; sn: string; image?: string; financeCode: string }
      query: string
      status: string
      category: string
    } } }).$.setupState
    state.authorizedAdministrators = [{ subject: 'admin', name: '管理员', company: '示例公司', department: '运维技术部' }]
    state.query = '待编辑'
    state.status = '领用'
    state.category = 'IT设备'

    await state.openEdit([editAsset])
    expect(state.editForm.purchaseDate).toBe('2026-08-01')
    expect(state.editForm.sn).toBe('SN-OLD')
    expect(state.editForm.financeCode).toBe('FIN-OLD')
    expect(state.editForm.image).toBe('')

    state.editForm.purchaseDate = ''
    state.editForm.sn = 'SN-EDITED'
    state.editForm.financeCode = 'FIN-EDITED'
    state.editForm.image = 'data:image/png;base64,iVBORw0KGgo='
    await state.submitEdit()

    expect(command).toHaveBeenCalledWith('edit', ['AST-EDIT-1'], expect.objectContaining({
      purchaseDate: '', sn: 'SN-EDITED', financeCode: 'FIN-EDITED', image: 'data:image/png;base64,iVBORw0KGgo='
    }))
    expect(state.query).toBe('待编辑')
    expect(state.status).toBe('领用')
    expect(state.category).toBe('IT设备')
    expect(replaceMock).toHaveBeenLastCalledWith({
      path: '/assets',
      query: expect.objectContaining({ q: '待编辑' })
    })
    wrapper.unmount()
  })

  it('restores the list state from URL query parameters', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    routeMock.query = { q: '资产1', page: '2', size: '50', fcategory: ['IT设备'], fowner: '张三' }
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = await mountAssetList()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      query: string
      page: number
      pageSize: number
      assetAdvanced: { category: string[]; owner: string }
    } } }).$.setupState
    expect(state.query).toBe('资产1')
    expect(state.page).toBe(2)
    expect(state.pageSize).toBe(50)
    expect(state.assetAdvanced.category).toEqual(['IT设备'])
    expect(state.assetAdvanced.owner).toBe('张三')
    expect((wrapper.find('input[aria-label="搜索资产"]').element as HTMLInputElement).value).toBe('资产1')
    wrapper.unmount()
  })

  it('writes the active search and filters back to the URL', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:advancedSearch', 'asset:item:columnSettings'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = await mountAssetList()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      query: string
      assetAdvanced: { category: string[] }
      syncAssetListQuery: () => void
    } } }).$.setupState
    state.query = '显示器'
    state.assetAdvanced.category = ['IT设备']
    state.syncAssetListQuery()
    expect(replaceMock).toHaveBeenLastCalledWith({
      path: '/assets',
      query: expect.objectContaining({ q: '显示器', fcategory: ['IT设备'] })
    })
    wrapper.unmount()
  })

  it('keeps the original operation content when opening the detail dialog', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: assets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = await mountAssetList()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      openOperationContent: (row: { action: string; time: string; content: string }) => void
      operationContentDialogTitle: string
      operationContentDialogText: string
    } } }).$.setupState
    const content = '【资产编号】060100026；【资产名称】笔记本电脑；【所在位置】新加坡；资产进入资产台账'
    state.openOperationContent({ action: '资产编辑', time: '2026-12-09 20:52', content })
    expect(state.operationContentDialogTitle).toBe('资产编辑 2026-12-09 20:52')
    expect(state.operationContentDialogText).toBe(content)
    wrapper.unmount()
  })

  it('blocks single edit for multi-selection and opens batch edit separately', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const batchAssets = [assets[0], assets[1]]
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: batchAssets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command: vi.fn()
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:update', 'asset:item:batchUpdate'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = await mountAssetList()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      authorizedAdministrators: Array<{ subject: string; name: string; company: string; department: string }>
      openEdit: (items: Array<(typeof assets)[number]>, batch?: boolean) => Promise<void>
      editOpen: boolean
      editAction: 'edit' | 'batch-edit'
      editIds: string[]
      batchEditUsageCount: number
      batchEditUsageLockedCount: number
      batchEditUsageHint: string
    } } }).$.setupState
    state.authorizedAdministrators = [{ subject: 'admin', name: '管理员', company: '示例公司', department: '运维技术部' }]

    await state.openEdit(batchAssets)
    expect(state.editOpen).toBe(false)

    await state.openEdit(batchAssets, true)
    expect(state.editOpen).toBe(true)
    expect(state.editAction).toBe('batch-edit')
    expect(state.editIds).toEqual(['AST-1', 'AST-2'])
    expect(state.batchEditUsageCount).toBe(1)
    expect(state.batchEditUsageLockedCount).toBe(1)
    expect(state.batchEditUsageHint).toContain('只对 1 个在用资产生效')
    wrapper.unmount()
  })

  it('submits only supported fields for batch edit after confirmation', async () => {
    Object.defineProperty(window, 'localStorage', { configurable: true, value: { getItem: () => null, setItem: () => {}, removeItem: () => {} } })
    const command = vi.fn().mockResolvedValue(undefined)
    const batchAssets = [assets[0], assets[1]]
    useAssetsMock.mockReturnValue({
      state: { loading: false, errorMessage: '' }, assets: { value: batchAssets }, operations: { value: [] },
      business: { value: { requests: [] } }, store: { value: { assetCategoryTree: [], assetLocationTree: [] } },
      load: vi.fn(), loadAssets: vi.fn(), loadOperations: vi.fn(), loadStore: vi.fn(), create: vi.fn(), copy: vi.fn(), importMany: vi.fn(), replaceAll: vi.fn(), command
    })
    usePortalSessionMock.mockReturnValue({ user: { value: { name: '管理员', company: '示例公司', permissionCodes: ['asset:item:view', 'asset:item:update', 'asset:item:batchUpdate'] } } })
    useTerminalModeMock.mockReturnValue({ isEmployeeTerminal: { value: false } })
    const wrapper = await mountAssetList()
    const state = (wrapper.vm as unknown as { $: { setupState: {
      authorizedAdministrators: Array<{ subject: string; name: string; company: string; department: string }>
      openEdit: (items: Array<(typeof assets)[number]>, batch?: boolean) => Promise<void>
      submitEdit: () => Promise<void>
      editForm: { company: string; department: string; name: string; condition: string }
    } } }).$.setupState
    state.authorizedAdministrators = [{ subject: 'admin', name: '管理员', company: '示例公司', department: '运维技术部' }]
    await state.openEdit(batchAssets, true)
    state.editForm.company = '新公司'
    state.editForm.department = '新部门'
    state.editForm.name = '不应提交'
    state.editForm.condition = '故障'
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)

    await state.submitEdit()

    expect(confirm).toHaveBeenCalledWith(
      expect.stringContaining('已选 2 个资产'),
      '确认批量修改',
      expect.objectContaining({ confirmButtonText: '确认修改' })
    )
    expect(command).toHaveBeenCalledWith('batch-edit', ['AST-1', 'AST-2'], expect.objectContaining({
      company: '新公司', department: '新部门'
    }))
    const fields = command.mock.calls[0][2] as Record<string, unknown>
    expect(fields).not.toHaveProperty('name')
    expect(fields).not.toHaveProperty('condition')
    confirm.mockRestore()
    wrapper.unmount()
  })
})
