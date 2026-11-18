import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import AssetOrderPrintPreview from '../../../src/features/assets/components/AssetOrderPrintPreview.vue'
import type { AssetRecord } from '../../../src/features/assets/types/assets'

const row = (operator: string): AssetRecord => ({
  id: 'asset-1',
  name: '笔记本',
  status: '已完成',
  category: 'IT设备',
  type: '设备',
  owner: '使用人',
  department: '',
  company: '示例公司',
  location: '仓库',
  custodian: '周洲',
  model: '',
  brand: '',
  sn: '',
  assetTag: '',
  supplier: '',
  price: 0,
  purchaseDate: '2026-11-18',
  warrantyDate: '',
  operator
})

describe('AssetOrderPrintPreview', () => {
  it('prints the real operator and never falls back to the asset administrator', () => {
    const wrapper = mount(AssetOrderPrintPreview, { props: { kind: 'receive', rows: [row('袁其博')] } })
    expect(wrapper.text()).toContain('袁其博')
    expect(wrapper.text()).not.toContain('周洲')
    wrapper.unmount()
  })

  it('prints a dash when a historical order has no operator', () => {
    const wrapper = mount(AssetOrderPrintPreview, { props: { kind: 'receive', rows: [row('')] } })
    expect(wrapper.text()).not.toContain('周洲')
    wrapper.unmount()
  })
})
