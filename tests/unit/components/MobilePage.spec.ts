import { mount } from '@vue/test-utils'
import { ref } from 'vue'
import { describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({
  usePortalSession: vi.fn(),
  useAssets: vi.fn(),
  useApprovals: vi.fn(),
  push: vi.fn()
}))

vi.mock('../../../src/core/auth/portal-session', () => ({ usePortalSession: mocks.usePortalSession }))
vi.mock('../../../src/features/assets/composables/useAssets', () => ({ useAssets: mocks.useAssets }))
vi.mock('../../../src/features/approvals/composables/useApprovals', () => ({ useApprovals: mocks.useApprovals }))
vi.mock('../../../src/features/approvals/components/AssetRequestDialog.vue', () => ({ default: { template: '<div />' } }))
vi.mock('../../../src/features/assets/composables/assetScan', () => ({ extractScannedAssetCode: (value: unknown) => String(value || '').trim() }))
vi.mock('element-plus', () => ({ ElMessage: { info: vi.fn(), warning: vi.fn() } }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: mocks.push }) }))

import MobilePage from '../../../src/views/MobilePage.vue'

const mountPage = () => mount(MobilePage, {
  global: { stubs: { 'el-icon': true, AssetRequestDialog: true } }
})

describe('MobilePage ECP session gate', () => {
  it('does not render or load business data before ECP authentication is ready', () => {
    const loadAssets = vi.fn()
    const loadApprovals = vi.fn()
    mocks.usePortalSession.mockReturnValue({ ready: ref(false), user: ref(null), errorMessage: ref('') })
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), loadAssets })
    mocks.useApprovals.mockReturnValue({ rows: ref([]), load: loadApprovals })

    const wrapper = mountPage()

    expect(wrapper.find('.mobile-auth-gate').exists()).toBe(true)
    expect(wrapper.find('.mobile-app').exists()).toBe(false)
    expect(loadAssets).not.toHaveBeenCalled()
    expect(loadApprovals).not.toHaveBeenCalled()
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
    mocks.useAssets.mockReturnValue({ state: { loading: false }, assets: ref([]), loadAssets })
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

    expect(wrapper.text()).toContain('当前用户资产')
    expect(wrapper.text()).not.toContain('同名他人资产')
    wrapper.unmount()
  })
})
