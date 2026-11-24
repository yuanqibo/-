import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AssetLabelPrintPreview from '../../../src/features/assets/components/AssetLabelPrintPreview.vue'
import { matchesAssetScan } from '../../../src/features/assets/composables/assetScan'
import type { AssetRecord } from '../../../src/features/assets/types/assets'

describe('asset labels shared with AMS', () => {
  beforeEach(() => { vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null) })
  it.each(['standard', 'compact', 'full', 'access'])('uses the Access layout and original codes for saved selection %s', (templateKey) => {
    const assets = [
      { id: 'legacy-asset-4564706', assetCode: 'NEW-123', legacyAssetCode: '010100123', name: '笔记本', sn: 'SN-2024-0001', location: '杭州仓库' },
      { id: 'legacy-asset-8', assetCode: 'NEW-008', legacySourcePayload: { assetCode: '000008' }, name: '显示器' },
      { id: 'LOCAL-1', assetCode: '000009', name: '新建资产' }
    ] as AssetRecord[]
    const wrapper = mount(AssetLabelPrintPreview, {
      props: {
        assets, customTemplates: [],
        settings: { templateKey, labelWidth: 40, labelHeight: 30, scanFields: ['name'], customFields: '管理员=张三' }
      }
    })
    const labels = wrapper.findAll('.asset-print-label')
    expect(labels.every(label => label.classes().includes('is-access-template'))).toBe(true)
    expect(wrapper.get('.asset-label-sheet').attributes('style')).toContain('--label-width: 40mm')
    expect(wrapper.get('.asset-label-sheet').attributes('style')).toContain('--label-height: 30mm')
    for (const [index, code] of ['010100123', '000008', '000009'].entries()) {
      const qr = labels[index].find('svg.asset-label-qr')
      expect(qr.exists()).toBe(true)
      expect(qr.find('path').attributes('d')).toBeTruthy()
      const scanText = qr.attributes('aria-label') || ''
      expect(scanText).toContain(`资产编码：${code}`)
      expect(matchesAssetScan(assets[index], scanText)).toBe(true)
    }
    expect(labels[0].find('.access-template-svg-code').text()).toBe('010100123')
    expect(labels[0].find('svg.asset-label-qr').attributes('aria-label')).toContain('资产名称：笔记本')
    expect(labels[0].find('svg.asset-label-qr').attributes('aria-label')).toContain('序列号：SN-2024-0001')
    expect(labels[0].find('svg.asset-label-qr').attributes('aria-label')).toContain('资产位置：杭州仓库')
    expect(wrapper.text()).toContain('笔记本')
    expect(wrapper.text()).toContain('此资产归Access集团所有')
    wrapper.unmount()
  })
})
