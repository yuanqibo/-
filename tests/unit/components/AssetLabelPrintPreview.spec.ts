import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AssetLabelPrintPreview from '../../../src/features/assets/components/AssetLabelPrintPreview.vue'
import { matchesAssetScan } from '../../../src/features/assets/composables/assetScan'
import type { AssetRecord } from '../../../src/features/assets/types/assets'

describe('asset labels shared with AMS', () => {
  beforeEach(() => { vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null) })
  it.each(['standard', 'compact', 'full', 'access'])('prints only the original code with the %s template', (templateKey) => {
    const assets = [
      { id: 'legacy-asset-4564706', assetCode: 'NEW-123', legacyAssetCode: '010100123', name: '笔记本' },
      { id: 'legacy-asset-8', assetCode: 'NEW-008', legacySourcePayload: { assetCode: '000008' }, name: '显示器' },
      { id: 'LOCAL-1', assetCode: '000009', name: '新建资产' }
    ] as AssetRecord[]
    const wrapper = mount(AssetLabelPrintPreview, {
      props: {
        assets, customTemplates: [],
        settings: { templateKey, scanFields: ['name'], customFields: '管理员=张三' }
      }
    })
    const labels = wrapper.findAll('.asset-print-label')
    for (const [index, code] of ['010100123', '000008', '000009'].entries()) {
      const qr = labels[index].find('svg[aria-label="' + code + '"]')
      expect(qr.exists()).toBe(true)
      expect(qr.find('path').attributes('d')).toBeTruthy()
      expect(matchesAssetScan(assets[index], qr.attributes('aria-label'))).toBe(true)
    }
    expect(wrapper.text()).toContain('笔记本')
    if (templateKey === 'access') expect(wrapper.text()).toContain('此资产归Access集团所有')
    wrapper.unmount()
  })
})
