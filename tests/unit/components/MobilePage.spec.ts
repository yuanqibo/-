import { mount } from '@vue/test-utils'
import { ref } from 'vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  usePortalSession: vi.fn(),
  useAssets: vi.fn(),
  useApprovals: vi.fn(),
  scanWithFeishu: vi.fn(),
  redirectToEcpLogin: vi.fn(),
  push: vi.fn(),
  replace: vi.fn(),
  route: { query: {} as Record<string, string> }
}))

vi.mock('../../../src/core/auth/portal-session', () => ({
  usePortalSession: mocks.usePortalSession,
  redirectToEcpLogin: mocks.redirectToEcpLogin
}))
vi.mock('../../../src/features/assets/composables/useAssets', () => ({ useAssets: mocks.useAssets }))
vi.mock('../../../src/features/approvals/composables/useApprovals', () => ({ useApprovals: mocks.useApprovals }))
vi.mock('../../../src/features/approvals/components/AssetRequestDialog.vue', () => ({
  default: {
    props: { modelValue: Boolean },
    emits: ['update:modelValue', 'submitted'],
    template: '<div v-if="modelValue" class="request-dialog-stub"><button type="button" @click="$emit(\'update:modelValue\', false)">关闭申请</button><button type="button" class="request-dialog-submit" @click="$emit(\'submitted\')">提交申请</button></div>'
  }
}))
vi.mock('../../../src/features/assets/composables/feishuScan', () => ({
  FeishuScanConfigurationError: class FeishuScanConfigurationError extends Error {},
  FeishuScanUnavailableError: class FeishuScanUnavailableError extends Error {},
  isFeishuScanCancelled: (error: unknown) => error instanceof Error && /cancel|取消/i.test(error.message),
  scanWithFeishu: mocks.scanWithFeishu
}))
vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), info: vi.fn(), success: vi.fn(), warning: vi.fn() } }))
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: mocks.push, replace: mocks.replace }),
  useRoute: () => mocks.route
}))

import MobilePage from '../../../src/views/MobilePage.vue'
import { ElMessage } from 'element-plus'

const selfServiceStore = (enabled: Record<string, boolean> = {}) => ref({
  assetPortalSelfServiceSettingsV9: Object.fromEntries(
    Object.entries({
      receiveAsset: true,
      borrowAsset: true,
      returnAsset: true,
      giveBackAsset: true,
      handoverAsset: true,
      ...enabled
    }).map(([key, value]) => [key, { enabled: value }])
  )
})

const mountPage = () => mount(MobilePage, {
  global: {
    stubs: {
      'el-icon': true, 'el-tooltip': true, 'el-option': true, 'el-select': true, 'el-date-picker': true,
      'el-drawer': true, 'el-dropdown-item': true, 'el-dropdown-menu': true, 'el-dropdown': true, 'el-input': true,
      'el-checkbox': true, 'el-form-item': true, 'el-radio-button': true, 'el-radio-group': true, 'el-form': true,
      'el-tree-select': true, 'el-button': true, 'el-dialog': true, 'el-radio': true, 'el-divider': true,
      SignaturePad: true
    },
    directives: { loading: () => undefined, 'resizable-columns': () => undefined }
  }
})

describe('MobilePage ECP session gate', () => {
  beforeEach(() => {
    window.sessionStorage.clear()
    mocks.scanWithFeishu.mockReset()
    mocks.route.query = {}
    mocks.replace.mockReset()
  })

  it('does not render or load business data before ECP authentication is ready', () => {
    const loadAssets = vi.fn()
    const loadApprovals = vi.fn()
    mocks.usePortalSession.mockReturnValue({ ready: ref(false), user: ref(null), errorMessage: ref('') })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()

    expect(wrapper.find('.mobile-auth-gate').exists()).toBe(true)
    expect(wrapper.find('.mobile-auth-gate').text()).toBe('')
    expect(wrapper.find('.mobile-app').exists()).toBe(false)
    expect(loadAssets).not.toHaveBeenCalled()
    expect(loadApprovals).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('offers only ECP re-login when the session cannot be initialized', async () => {
    mocks.redirectToEcpLogin.mockReset()
    const loadAssets = vi.fn()
    mocks.usePortalSession.mockReturnValue({
      ready: ref(false), user: ref(null), errorMessage: ref('ECP 会话初始化失败')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })

    const wrapper = mountPage()
    expect(wrapper.find('.mobile-auth-gate').text()).toContain('ECP 登录未完成')
    const relogin = wrapper.find('.mobile-auth-gate__login')
    expect(relogin.text()).toBe('使用 ECP 重新登录')
    await relogin.trigger('click')
    expect(mocks.redirectToEcpLogin).toHaveBeenCalledTimes(1)
    expect(loadAssets).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('loads the existing ECP-authorized asset and approval data once after authentication', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.vm.$nextTick()

    expect(wrapper.find('.mobile-app').exists()).toBe(true)
    expect(loadAssets).toHaveBeenCalledTimes(1)
    expect(loadAssets).toHaveBeenCalledWith(true)
    expect(loadApprovals).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('uses ECP subject rather than a same-name owner when listing personal assets', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([
        { id: 'AST-OWNED', name: '当前用户资产', status: '领用', owner: '张三', ownerSubject: 'user-1', model: '', category: '电脑' },
        { id: 'AST-FOREIGN', name: '同名他人资产', status: '领用', owner: '张三', ownerSubject: 'ecp:user-2', model: '', category: '电脑' }
      ]),
      loadAssets
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.vm.$nextTick()

    expect(wrapper.find('.mobile-home-assets').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('当前用户资产')
    expect(wrapper.text()).not.toContain('同名他人资产')
    expect(wrapper.find('.mobile-welcome-band').exists()).toBe(false)
    expect(wrapper.find('.mobile-banner').exists()).toBe(false)
    expect(wrapper.find('[aria-label="刷新数据"]').exists()).toBe(false)
    expect(wrapper.findAll('button').some((button) => button.text().includes('管理端'))).toBe(false)
    const navigation = wrapper.find('nav[aria-label="移动端导航"]')
    expect(navigation.text()).toContain('首页')
    expect(navigation.text()).toContain('工作台')
    expect(navigation.text()).toContain('消息')
    expect(navigation.text()).toContain('我的')

    const assetsButton = wrapper.findAll('button').find((button) => button.text().trim().startsWith('我的资产'))
    await assetsButton?.trigger('click')
    expect(wrapper.find('.mobile-assets-page').exists()).toBe(true)
    expect(wrapper.find('.mobile-header').exists()).toBe(false)
    expect(wrapper.find('nav[aria-label="移动端导航"]').exists()).toBe(false)
    expect(wrapper.findAll('.mobile-assets-search input')).toHaveLength(1)
    expect(wrapper.find('.mobile-assets-search input').attributes('type')).toBe('text')
    expect(wrapper.find('.mobile-assets-scan').exists()).toBe(true)
    expect(wrapper.find('.mobile-assets-scan').attributes('aria-label')).toBe('飞书扫码查资产')
    expect(wrapper.find('[aria-label="返回首页"]').exists()).toBe(false)
    expect(wrapper.find('.mobile-asset-card-detail').text()).toContain('资产编码：AST-OWNED')
    expect(wrapper.text()).toContain('品牌-型号')
    expect(wrapper.text()).toContain('管理员')
    wrapper.unmount()
  })

  it('starts Feishu scan directly without showing a manual asset lookup sheet', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.scanWithFeishu.mockRejectedValueOnce(new Error('scan cancelled'))
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.findAll('button').find((button) => button.text().trim().startsWith('我的资产'))?.trigger('click')
    await wrapper.find('.mobile-assets-scan').trigger('click')
    await Promise.resolve()

    expect(mocks.scanWithFeishu).toHaveBeenCalledTimes(1)
    expect(wrapper.find('.mobile-scan-sheet').exists()).toBe(false)
    expect(wrapper.find('[aria-label="查找资产"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it.each(['010100123', '资产编码:AST-SCANNED\n资产名称:扫码命中的资产', '{"assetId":7}'])(
    'opens the ECP-authorized asset details after scanning %s', async (scan) => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.scanWithFeishu.mockResolvedValueOnce(scan)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([
        {
          id: 'AST-OWNED', assetCode: 'AST-OWNED', name: '我的资产', status: '领用', owner: '张三', ownerSubject: 'user-1',
          category: '电脑', brand: '', model: '', location: '', sn: '', assetTag: ''
        },
        {
          id: 'AST-SCANNED', assetCode: 'AST-SCANNED', legacyAssetCode: '010100123', legacyAssetId: 7,
          name: '扫码命中的资产', status: '领用', owner: '同事', ownerSubject: 'user-2',
          category: '电脑', brand: '', model: '', location: '', sn: '', assetTag: ''
        }
      ]),
      loadAssets
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.vm.$nextTick()
    await wrapper.findAll('button').find((button) => button.text().trim().startsWith('我的资产'))?.trigger('click')
    await wrapper.find('.mobile-assets-scan').trigger('click')
    await Promise.resolve()
    await wrapper.vm.$nextTick()

    expect(wrapper.find('.mobile-asset-card-detail').text()).toContain('扫码命中的资产')
    expect(wrapper.find('.mobile-asset-list').text()).not.toContain('我的资产')
    expect(wrapper.find('.mobile-detail-sheet').text()).toContain('扫码命中的资产')
    expect(wrapper.find('.mobile-detail-actions').exists()).toBe(false)
    expect(wrapper.find('.mobile-assets-count').text()).toContain('共 1 项资产')
    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(false))
    expect(wrapper.find('.mobile-assets-page').exists()).toBe(true)
    wrapper.unmount()
  })

  it('renders the employee workspace as asset self-service and task grids', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([]),
      store: selfServiceStore(),
      loadAssets,
      loadStore: vi.fn().mockResolvedValue(undefined)
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(2)').trigger('click')

    expect(wrapper.findAll('.mobile-workspace-section')).toHaveLength(2)
    expect(wrapper.find('.mobile-header').exists()).toBe(false)
    expect(wrapper.find('.mobile-workspace-section').text()).toContain('资产自助')
    expect(wrapper.text()).not.toContain('我的资产')
    expect(wrapper.text()).not.toContain('扫码查资产')
    expect(wrapper.text()).toContain('资产领用')
    expect(wrapper.text()).toContain('资产借用')
    expect(wrapper.text()).toContain('资产退还')
    expect(wrapper.text()).toContain('借用归还')
    expect(wrapper.text()).toContain('资产交接')
    expect(wrapper.text()).toContain('我的任务')
    expect(wrapper.text()).toContain('我的申请')
    expect(wrapper.findAll('.mobile-workspace-action')).toHaveLength(10)
    expect(wrapper.find('.mobile-workspace-page .mobile-request-list').exists()).toBe(false)
    wrapper.unmount()
  })

  it('hides self-service entries disabled by system settings', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([]),
      store: selfServiceStore({ borrowAsset: false, returnAsset: false, giveBackAsset: false, handoverAsset: false }),
      loadAssets,
      loadStore: vi.fn().mockResolvedValue(undefined)
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(2)').trigger('click')

    expect(wrapper.text()).toContain('资产领用')
    expect(wrapper.text()).not.toContain('资产借用')
    expect(wrapper.text()).not.toContain('资产退还')
    expect(wrapper.text()).not.toContain('借用归还')
    expect(wrapper.text()).not.toContain('资产交接')
    expect(wrapper.findAll('.mobile-workspace-action')).toHaveLength(6)
    wrapper.unmount()
  })

  it('hides disabled self-service actions in asset details', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([{
        id: 'AST-OWNED', name: '我的笔记本', status: '领用', owner: '张三', ownerSubject: 'user-1',
        category: '电脑', brand: '', model: '', location: '', sn: ''
      }]),
      store: selfServiceStore({ returnAsset: false, giveBackAsset: false, handoverAsset: false }),
      loadAssets,
      loadStore: vi.fn().mockResolvedValue(undefined)
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('.mobile-summary--assets').trigger('click')
    await wrapper.find('.mobile-asset-card-detail').trigger('click')

    expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(true)
    expect(wrapper.find('.mobile-detail-actions').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('申请退还')
    expect(wrapper.text()).not.toContain('发起交接')
    wrapper.unmount()
  })

  it('closes the asset detail before opening a self-service request from it', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    const loadOperations = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([{
        id: 'AST-OWNED', name: '我的笔记本', status: '领用', owner: '张三', ownerSubject: 'user-1',
        category: '电脑', brand: '', model: '', location: '', sn: ''
      }]),
      store: selfServiceStore(),
      loadAssets,
      loadOperations,
      loadStore: vi.fn().mockResolvedValue(undefined)
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('.mobile-summary--assets').trigger('click')
    await wrapper.find('.mobile-asset-card-detail').trigger('click')
    expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(true)
    await wrapper.findAll('button').find((button) => button.text().trim() === '申请退还')?.trigger('click')

    expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(false)
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-submit').trigger('click')
    await vi.waitFor(() => expect(loadAssets).toHaveBeenCalledTimes(2))
    expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(false)
    wrapper.unmount()
  })

  it('exposes my signatures to employees and opens the mobile signature list', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadOperations = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1', permissionCodes: ['asset:receive_return:sign'] }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([]),
      operations: ref([{ id: 'SIGN-MOBILE-001', type: 'RECEIVE', assetId: 'AST-1', assetName: '待签字笔记本', assetCode: 'AST-1', status: '待签字', canSign: true, date: '2026-10-23' }]),
      loadAssets,
      loadOperations
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(2)').trigger('click')
    const signatureEntry = wrapper.findAll('.mobile-workspace-action').find((button) => button.text().includes('我的签字'))
    expect(signatureEntry).toBeTruthy()
    expect(signatureEntry?.find('.mobile-workspace-badge').text()).toBe('1')
    await signatureEntry?.trigger('click')
    await wrapper.vm.$nextTick()

    expect(wrapper.find('.employee-signature-page--mobile').exists()).toBe(true)
    expect(wrapper.find('.employee-signature-mobile-card').text()).toContain('待签字笔记本')
    expect(wrapper.find('.employee-signature-mobile-sign').text()).toBe('签字')
    wrapper.unmount()
  })

  it('shows one system information message and restores the prior mobile layer on browser back', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(2)').trigger('click')
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(3)').trigger('click')

    expect(wrapper.find('.mobile-eyebrow').exists()).toBe(false)
    expect(wrapper.findAll('.mobile-system-message')).toHaveLength(1)
    expect(wrapper.find('.mobile-system-message').text()).toContain('系统信息')
    expect(wrapper.find('.mobile-request-list').exists()).toBe(false)
    expect(wrapper.find('.mobile-primary-button').exists()).toBe(false)

    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('.mobile-workspace-page').exists()).toBe(true))
    wrapper.unmount()
  })

  it('keeps the profile page clean and exposes the manager switch only to ECP managers', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '资产管理员', externalSubject: 'ecp:manager-1', managerRoleCode: 'admin' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    expect(wrapper.find('.manager-mobile-home-approvals').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-home-approval-empty').text()).toBe('暂无待处理审批')
    await wrapper.find('nav[aria-label="管理端导航"] button:nth-child(4)').trigger('click')
    await wrapper.findAll('button').find((button) => button.text().includes('切换至员工端'))?.trigger('click')
    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(4)').trigger('click')

    expect(wrapper.find('.mobile-eyebrow').exists()).toBe(false)
    expect(wrapper.findAll('button').some((button) => button.text().trim().startsWith('我的资产'))).toBe(false)
    const managerButton = wrapper.findAll('button').find((button) => button.text().includes('切换至管理端'))
    expect(managerButton?.exists()).toBe(true)
    await managerButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-app').exists()).toBe(true)
    wrapper.unmount()
  })

  it('restores an administrator to the employee view after a mobile page remount', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '资产管理员', externalSubject: 'ecp:manager-scan-1', managerRoleCode: 'admin' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const initial = mountPage()
    await initial.find('nav[aria-label="管理端导航"] button:nth-child(4)').trigger('click')
    await initial.findAll('button').find((button) => button.text().includes('切换至员工端'))?.trigger('click')
    await initial.vm.$nextTick()

    expect(initial.find('.mobile-app').exists()).toBe(true)
    expect(window.sessionStorage.getItem('asset-portal:mobile-view:ecp:manager-scan-1')).toBe('employee')
    initial.unmount()

    const restored = mountPage()
    await restored.vm.$nextTick()

    expect(restored.find('.mobile-app').exists()).toBe(true)
    expect(restored.find('.manager-mobile-app').exists()).toBe(false)
    restored.unmount()
  })

  it('restores assets, details, and application dialogs one layer at a time', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '张三', externalSubject: 'ecp:user-1' }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([{
        id: 'AST-OWNED', name: '当前用户资产', status: '领用', owner: '张三', ownerSubject: 'user-1',
        category: '电脑', brand: '测试品牌', model: 'M-1', sn: 'SN-001', location: '工位', custodian: '资产管理员'
      }]),
      store: selfServiceStore(),
      loadAssets,
      loadStore: vi.fn().mockResolvedValue(undefined)
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.findAll('button').find((button) => button.text().trim().startsWith('我的资产'))?.trigger('click')
    await wrapper.find('.mobile-asset-card-detail').trigger('click')
    expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(true)

    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('.mobile-detail-sheet').exists()).toBe(false))
    expect(wrapper.find('.mobile-assets-page').exists()).toBe(true)

    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('.mobile-home').exists()).toBe(true))

    await wrapper.find('nav[aria-label="移动端导航"] button:nth-child(2)').trigger('click')
    await wrapper.findAll('.mobile-workspace-action').find((button) => button.text().includes('资产领用'))?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    expect(wrapper.find('.mobile-workspace-page').exists()).toBe(true)
    wrapper.unmount()
  })

  it('shows the ECP-authorized asset ledger and pending approvals to a manager, then uses the existing decision action', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadOperations = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    const create = vi.fn().mockResolvedValue(undefined)
    const decide = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({
        name: '资产管理员', externalSubject: 'ecp:manager-1', roleCode: 'admin', managerRoleCode: 'admin',
        permissionCodes: [
          'asset:item:view', 'asset:item:create', 'asset:inbound:view', 'asset:receive_return:view', 'asset:borrow_return:view',
          'asset:stocktake:view', 'asset:stocktake:create', 'asset:stocktake:update', 'asset:stocktake:count', 'asset:disposal:view', 'asset:request:view', 'asset:request:create', 'asset:request:review',
          'asset:item:receive', 'asset:item:return', 'asset:item:handover', 'asset:item:borrow', 'asset:item:borrowReturn'
        ]
      }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([
        { id: 'AST-MINE', name: '管理员自己的资产', status: '领用', owner: '资产管理员', ownerSubject: 'manager-1', model: '', category: '电脑' },
        { id: 'AST-OTHER', name: '其他同事的资产', status: '空闲', owner: '李四', ownerSubject: 'user-2', model: '', category: '电脑' },
        { id: 'AST-BORROWED', name: '正在借用的投影仪', status: '借用中', owner: '王五', ownerSubject: 'user-3', model: '', category: '投影仪' }
      ]),
      operations: ref([
        { id: 'TK-MOBILE-001', type: 'RETURN', assetId: 'AST-OTHER', assetName: '已退库显示器', assetCode: 'RET-001', assetCategory: '电脑', status: '已完成', date: '2026-09-05', party: '李四', location: '杭州仓库' },
        { id: 'JJ-MOBILE-001', type: 'HANDOVER', assetId: 'AST-MINE', assetName: '已交接笔记本', assetCode: 'HANDOVER-001', assetCategory: '电脑', status: '已完成', date: '2026-09-06', party: '王五', location: '杭州仓库' },
        { id: 'JJ-PENDING-001', type: 'HANDOVER', assetId: 'AST-MINE', assetName: '待签字笔记本', assetCode: 'HANDOVER-PENDING', assetCategory: '电脑', status: '待签字', date: '2026-09-07', party: '赵六', location: '杭州仓库' },
        { id: 'GH-MOBILE-001', type: 'BORROW_RETURN', assetId: 'AST-BORROWED', assetName: '已归还投影仪', assetCode: 'BORROW-RETURN-001', assetCategory: '投影仪', status: '已完成', date: '2026-09-08', party: '王五', location: '杭州仓库' }
      ]),
      disposedCount: ref(3),
      business: ref({ stocktakes: [{ id: 'STK-MOBILE-001', name: '移动端季度盘点', type: 'NORMAL', progress: '盘点中', total: 3, checked: 1, diff: 0, items: [] }] }),
      store: ref({}),
      load: vi.fn().mockResolvedValue(undefined),
      loadAssets,
      loadOperations,
      create
    })
    mocks.useApprovals.mockReturnValue({
      rows: ref([{ id: 'REQ-MOBILE-001', type: '资产领用', applicant: '李四', asset: '其他同事的资产', status: '待审批', date: '2026-09-04' }]),
      load: loadApprovals,
      decide
    })

    const wrapper = mountPage()
    await wrapper.vm.$nextTick()
    const returnToWorkspaceMenu = async (): Promise<void> => {
      window.history.back()
      await vi.waitFor(() => expect(wrapper.findAll('.manager-mobile-workspace-action')).toHaveLength(10))
    }

    expect(wrapper.find('.manager-mobile-home').text()).toContain('我的数据')
    expect(wrapper.find('.manager-mobile-home-approvals').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-home').text().indexOf('待处理审批')).toBeLessThan(wrapper.find('.manager-mobile-home').text().indexOf('我的数据'))
    expect(wrapper.find('.manager-mobile-home-approval-list').text()).toContain('REQ-MOBILE-001')
    expect(wrapper.findAll('.manager-mobile-data-card')).toHaveLength(5)
    expect(wrapper.find('.manager-mobile-home').text()).toContain('资产总数')
    expect(wrapper.find('.manager-mobile-home').text()).toContain('领用')
    expect(wrapper.find('.manager-mobile-home').text()).toContain('已处置')
    const receiveStat = wrapper.findAll('.manager-mobile-data-card').find((button) => button.text().includes('领用'))
    expect(receiveStat?.element.tagName).toBe('BUTTON')
    await receiveStat?.trigger('click')
    expect(wrapper.find('.manager-mobile-count').text()).toContain('共 1 项领用资产')
    expect(wrapper.find('.manager-mobile-asset-list').text()).toContain('管理员自己的资产')
    expect(wrapper.find('.manager-mobile-asset-list').text()).not.toContain('其他同事的资产')
    await wrapper.find('.manager-mobile-count button').trigger('click')
    expect(wrapper.find('.manager-mobile-count').text()).toContain('共 3 项资产')
    const workspaceButton = wrapper.findAll('button').find((button) => button.text().trim() === '工作台')
    await workspaceButton?.trigger('click')
    expect(wrapper.findAll('.manager-mobile-workspace-action')).toHaveLength(10)
    const stocktakeButton = wrapper.findAll('button').find((button) => button.text().trim() === '资产盘点')
    await stocktakeButton?.trigger('click')
    await wrapper.vm.$nextTick()
    expect(wrapper.find('.stocktake-view--mobile').exists()).toBe(true)
    expect(wrapper.find('.stocktake-list-table').text()).toContain('移动端季度盘点')
    expect(wrapper.find('.stocktake-toolbar button').exists()).toBe(false)
    const stocktakePanel = wrapper.find('.stocktake-panel')
    expect(stocktakePanel.find('.stocktake-mobile-search').exists()).toBe(true)
    expect(stocktakePanel.find('.stocktake-mobile-task-tabs').text()).toContain('进行中')
    expect(stocktakePanel.find('.stocktake-mobile-task-tabs').text()).toContain('已完成')
    expect(stocktakePanel.find('.stocktake-table-actions').exists()).toBe(false)
    expect(document.body.querySelector('.stocktake-mobile-create-bar')).not.toBeNull()
    const stocktakeTabs = stocktakePanel.findAll('.stocktake-mobile-task-tabs button')
    await stocktakeTabs[1].trigger('click')
    expect(wrapper.find('.stocktake-list-table').text()).not.toContain('移动端季度盘点')
    expect(wrapper.find('.stocktake-list-table').text()).toContain('暂无已完成的盘点任务')
    await stocktakeTabs[0].trigger('click')
    await stocktakePanel.find('.stocktake-mobile-search input').setValue('不存在的盘点')
    expect(wrapper.find('.stocktake-list-table').text()).toContain('未找到匹配的盘点任务')
    await stocktakePanel.find('.stocktake-mobile-search input').setValue('移动端季度')
    expect(wrapper.find('.stocktake-list-table').text()).toContain('移动端季度盘点')
    await workspaceButton?.trigger('click')
    expect(wrapper.findAll('.manager-mobile-workspace-action')).toHaveLength(10)
    expect(wrapper.get('#manager-workspace-assets').text()).toBe('资产管理')
    expect(wrapper.get('#manager-workspace-allocation').text()).toBe('资产分配')
    for (const label of ['资产清单', '资产入库', '资产盘点', '资产处置', '领用', '领用退库', '交接', '借用', '借用归还', '审批处理']) {
      expect(wrapper.text()).toContain(label)
    }
    const inboundButton = wrapper.findAll('button').find((button) => button.text().trim() === '资产入库')
    await inboundButton?.trigger('click')
    const inboundForm = wrapper.get('.manager-mobile-inbound-form')
    for (const label of ['使用信息', '基本信息', '扩展信息', '维保信息', '资产编码', '管理员*', '设备序列号', '资产标签', '供应商', '维保到期时间']) {
      expect(inboundForm.text()).toContain(label)
    }
    expect(inboundForm.find('.manager-mobile-inbound-image-picker').exists()).toBe(true)
    expect(inboundForm.find('input[type="file"]').attributes('accept')).toBe('image/png,image/jpeg')
    await returnToWorkspaceMenu()
    const receiveButton = wrapper.findAll('button').find((button) => button.text().trim() === '领用')
    await receiveButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-receive-page').exists()).toBe(true)
    expect(wrapper.find('nav[aria-label="管理端导航"]').exists()).toBe(false)
    expect(wrapper.find('.manager-mobile-received-list').text()).toContain('管理员自己的资产')
    expect(wrapper.find('.manager-mobile-received-return').text()).toBe('退库')
    const receivePage = wrapper.get('.manager-mobile-receive-page')
    const receiveCreateBar = wrapper.get('.manager-mobile-allocation-create-bar')
    const receiveCreate = receiveCreateBar.get('.manager-mobile-receive-create')
    const receiveList = wrapper.get('.manager-mobile-received-list')
    const receivePageChildren = Array.from(receivePage.element.children)
    expect(receiveCreate.find('.el-icon').exists()).toBe(false)
    expect(receivePageChildren.indexOf(receiveCreateBar.element)).toBeGreaterThan(receivePageChildren.indexOf(receiveList.element))
    await wrapper.findAll('button').find((button) => button.text().trim() === '新增')?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    await returnToWorkspaceMenu()
    const returnButton = wrapper.findAll('button').find((button) => button.text().trim() === '领用退库')
    await returnButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-return-page').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-return-page').text()).toContain('当前已退库 1 项资产')
    expect(wrapper.find('.manager-mobile-returned-list').text()).toContain('已退库显示器')
    expect(wrapper.find('.manager-mobile-returned-list').text()).toContain('TK-MOBILE-001')
    expect(wrapper.find('.manager-mobile-operation-tabs').exists()).toBe(false)
    expect(wrapper.find('.manager-mobile-return-create').exists()).toBe(true)
    await wrapper.findAll('button').find((button) => button.text().trim() === '新增')?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    await returnToWorkspaceMenu()
    const handoverButton = wrapper.findAll('button').find((button) => button.text().trim() === '交接')
    await handoverButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-handover-page').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-handover-page').text()).toContain('交接记录 2 项资产')
    expect(wrapper.find('.manager-mobile-handover-list').text()).toContain('已交接笔记本')
    expect(wrapper.find('.manager-mobile-handover-list').text()).toContain('JJ-MOBILE-001')
    expect(wrapper.find('.manager-mobile-handover-list').text()).toContain('待签字笔记本')
    expect(wrapper.find('.manager-mobile-handover-list').text()).toContain('待签字')
    expect(wrapper.find('.manager-mobile-operation-tabs').exists()).toBe(false)
    expect(wrapper.find('.manager-mobile-handover-create').exists()).toBe(true)
    await wrapper.findAll('button').find((button) => button.text().trim() === '新增')?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    await returnToWorkspaceMenu()
    const borrowButton = wrapper.findAll('button').find((button) => button.text().trim() === '借用')
    await borrowButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-borrow-page').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-borrow-page').text()).toContain('当前已借用 1 项资产')
    expect(wrapper.find('.manager-mobile-borrowed-list').text()).toContain('正在借用的投影仪')
    expect(wrapper.find('.manager-mobile-borrow-create').exists()).toBe(true)
    await wrapper.findAll('button').find((button) => button.text().trim() === '新增')?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    await returnToWorkspaceMenu()
    const borrowReturnButton = wrapper.findAll('button').find((button) => button.text().trim() === '借用归还')
    await borrowReturnButton?.trigger('click')
    expect(wrapper.find('.manager-mobile-borrow-return-page').exists()).toBe(true)
    expect(wrapper.find('.manager-mobile-borrow-return-page').text()).toContain('已归还 1 项资产')
    expect(wrapper.find('.manager-mobile-borrow-return-list').text()).toContain('已归还投影仪')
    expect(wrapper.find('.manager-mobile-borrow-return-list').text()).toContain('GH-MOBILE-001')
    expect(wrapper.find('.manager-mobile-operation-tabs').exists()).toBe(false)
    expect(wrapper.find('.manager-mobile-borrow-return-create').exists()).toBe(true)
    await wrapper.findAll('button').find((button) => button.text().trim() === '新增')?.trigger('click')
    expect(wrapper.find('.request-dialog-stub').exists()).toBe(true)
    await wrapper.find('.request-dialog-stub button').trigger('click')
    await vi.waitFor(() => expect(wrapper.find('.request-dialog-stub').exists()).toBe(false))
    await returnToWorkspaceMenu()
    const ledgerButton = wrapper.findAll('button').find((button) => button.text().includes('资产清单'))
    await ledgerButton?.trigger('click')
    expect(wrapper.text()).toContain('其他同事的资产')
    await wrapper.find('.manager-mobile-asset-list button').trigger('click')
    expect(wrapper.find('[aria-label="资产详情"]').exists()).toBe(true)
    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('[aria-label="资产详情"]').exists()).toBe(false))
    expect(wrapper.find('.manager-mobile-asset-list').exists()).toBe(true)
    window.history.back()
    await vi.waitFor(() => expect(wrapper.findAll('.manager-mobile-workspace-action')).toHaveLength(10))

    await wrapper.findAll('button').find((button) => button.text().trim() === '工作台')?.trigger('click')
    const approvalsButton = wrapper.findAll('button').find((button) => button.text().includes('审批处理'))
    await approvalsButton?.trigger('click')
    expect(wrapper.text()).toContain('REQ-MOBILE-001')
    const approveButton = wrapper.findAll('button').find((button) => button.text().includes('同意'))
    await approveButton?.trigger('click')
    await wrapper.find('#mobile-decision-reason').setValue('同意发放')
    const confirmButton = wrapper.findAll('button').find((button) => button.text().includes('确认同意'))
    await confirmButton?.trigger('click')

    expect(decide).toHaveBeenCalledWith('REQ-MOBILE-001', 'approve', '同意发放', '资产管理员')
    await wrapper.find('nav[aria-label="管理端导航"] button:nth-child(4)').trigger('click')
    const employeeViewButton = wrapper.findAll('button').find((button) => button.text().includes('切换至员工端'))
    await employeeViewButton?.trigger('click')
    expect(wrapper.find('.mobile-app').exists()).toBe(true)
    expect(wrapper.findAll('button').some((button) => button.text().includes('管理端'))).toBe(false)
    wrapper.unmount()
  })

  it.each([
    ['010100123', '010100123'],
    ['LEGACY-001', 'LEGACY-001'],
    ['https://legacy.example/assets/detail?assetId=7', 'legacy-asset-7'],
    ['资产编码:LEGACY-001\n资产名称:旧系统资产', 'LEGACY-001']
  ])('opens the authorized asset from the ledger after scanning %s', async (scan, code) => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.scanWithFeishu.mockResolvedValueOnce(scan)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '资产管理员', externalSubject: 'ecp:manager-scan-ledger', managerRoleCode: 'admin', permissionCodes: ['asset:item:view'] }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([
        { id: 'asset-legacy-1', assetCode: 'LEGACY-001', legacyAssetCode: '010100123', legacyAssetId: 7, name: '旧系统资产', status: '空闲', owner: '', category: '电脑', brand: '', model: '', location: '杭州', sn: '', assetTag: '' },
        { id: 'asset-current-2', assetCode: 'CURRENT-002', name: '当前资产', status: '领用', owner: '同事', category: '电脑', brand: '', model: '', location: '上海', sn: '', assetTag: '' }
      ]),
      disposedCount: ref(0), loadAssets
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()
    await wrapper.findAll('button').find((button) => button.text().trim() === '工作台')?.trigger('click')
    await wrapper.findAll('button').find((button) => button.text().includes('资产清单'))?.trigger('click')
    await wrapper.vm.$nextTick()

    const toolbar = wrapper.find('.manager-mobile-assets-toolbar')
    expect(wrapper.find('.manager-mobile-header').exists()).toBe(false)
    expect(toolbar.findAll('input[type="text"]')).toHaveLength(1)
    expect(toolbar.find('[aria-label="飞书扫码查资产"]').exists()).toBe(true)

    await toolbar.find('[aria-label="飞书扫码查资产"]').trigger('click')
    await wrapper.vm.$nextTick()

    expect(mocks.scanWithFeishu).toHaveBeenCalledTimes(1)
    expect(toolbar.find('input').element.value).toBe(code)
    expect(wrapper.find('.manager-mobile-asset-list').text()).toContain('旧系统资产')
    expect(wrapper.find('.manager-mobile-asset-list').text()).not.toContain('当前资产')
    expect(wrapper.find('[aria-label="资产详情"]').text()).toContain('旧系统资产')
    window.history.back()
    await vi.waitFor(() => expect(wrapper.find('[aria-label="资产详情"]').exists()).toBe(false))
    expect(wrapper.find('.manager-mobile-asset-list').text()).toContain('旧系统资产')
    wrapper.unmount()
  })

  it.each(['employee', 'manager'])('does not open an ambiguous or missing scan in the %s view', async (role) => {
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true), errorMessage: ref(''),
      user: ref({ name: '测试用户', externalSubject: 'ecp:scan-boundary',
        managerRoleCode: role === 'manager' ? 'admin' : undefined, permissionCodes: ['asset:item:view'] })
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false }, disposedCount: ref(0), loadAssets: vi.fn().mockResolvedValue(undefined),
      assets: ref([
        { id: 'FIRST', assetCode: '010100123', name: '第一项资产', status: '空闲', category: '电脑' },
        { id: 'SECOND', legacyAssetCode: '010100123', name: '第二项资产', status: '空闲', category: '电脑' }
      ])
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: vi.fn().mockResolvedValue(undefined) })
    const wrapper = mountPage()
    if (role === 'manager') {
      await wrapper.findAll('button').find((button) => button.text().trim() === '工作台')?.trigger('click')
      await wrapper.findAll('button').find((button) => button.text().includes('资产清单'))?.trigger('click')
    } else {
      await wrapper.findAll('button').find((button) => button.text().trim().startsWith('我的资产'))?.trigger('click')
    }
    for (const [scan, warning] of [
      ['010100123', '扫码内容匹配多项资产，请检查资产编码'],
      ['https://login.example/?id=123', '未找到匹配的资产，请检查编码']
    ]) {
      mocks.scanWithFeishu.mockResolvedValueOnce(scan)
      await wrapper.find('[aria-label="飞书扫码查资产"]').trigger('click')
      await wrapper.vm.$nextTick()
      expect(wrapper.find('[aria-label="资产详情"]').exists()).toBe(false)
      expect(ElMessage.warning).toHaveBeenLastCalledWith(warning)
    }
    wrapper.unmount()
  })

  it('does not render approval controls for a manager without the ECP review permission', async () => {
    const loadAssets = vi.fn().mockResolvedValue(undefined)
    const loadApprovals = vi.fn().mockResolvedValue(undefined)
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({ name: '只读管理员', externalSubject: 'ecp:manager-2', managerRoleCode: 'admin', permissionCodes: ['asset:request:view'] }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), disposedCount: ref(0), loadAssets })
    mocks.useApprovals.mockReturnValue({
      rows: ref([{ id: 'REQ-MOBILE-002', type: '资产借用', applicant: '王五', asset: '会议设备', status: '待审批', date: '2026-09-04' }]),
      load: loadApprovals,
      decide: vi.fn()
    })

    const wrapper = mountPage()
    await wrapper.vm.$nextTick()
    await wrapper.findAll('button').find((button) => button.text().trim() === '工作台')?.trigger('click')
    const approvalsButton = wrapper.findAll('button').find((button) => button.text().includes('审批处理'))
    await approvalsButton?.trigger('click')

    expect(wrapper.text()).toContain('REQ-MOBILE-002')
    expect(wrapper.find('.mobile-approval-actions').exists()).toBe(false)
    wrapper.unmount()
  })

  it('opens the handover panel directly from a Feishu card entry', async () => {
    mocks.route.query = { from: '/assets/handover' }
    mocks.usePortalSession.mockReturnValue({
      ready: ref(true),
      user: ref({
        name: '资产管理员', externalSubject: 'ecp:manager-3', managerRoleCode: 'admin',
        permissionCodes: ['asset:item:view', 'asset:receive_return:view', 'asset:receive_return:handover']
      }),
      errorMessage: ref('')
    })
    mocks.useAssets.mockReturnValue({
      state: { loading: false },
      assets: ref([]),
      operations: ref([
        { id: 'JJ-CARD-001', type: 'HANDOVER', assetId: 'AST-1', assetName: '待签字笔记本', assetCode: '010100999', assetCategory: '电脑', status: '待签字', date: '2026-11-24', party: '王五', location: '杭州仓库' }
      ]),
      disposedCount: ref(0),
      store: ref({}),
      loadAssets: vi.fn().mockResolvedValue(undefined),
      loadOperations: vi.fn().mockResolvedValue(undefined),
      loadStore: vi.fn().mockResolvedValue(undefined),
      create: vi.fn(),
      command: vi.fn(),
      patchAssets: vi.fn()
    })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: vi.fn().mockResolvedValue(undefined), decide: vi.fn() })

    const wrapper = mountPage()
    await vi.waitFor(() => expect(wrapper.find('.manager-mobile-handover-page').exists()).toBe(true))
    expect(wrapper.find('.manager-mobile-handover-page').text()).toContain('交接记录 1 项资产')
    expect(wrapper.find('.manager-mobile-handover-list').text()).toContain('待签字笔记本')
    expect(mocks.replace).toHaveBeenCalled()
    wrapper.unmount()
  })
})
