import { describe, expect, it } from 'vitest'
import { extractScannedAssetCode } from '../../../src/features/assets/composables/assetScan'

describe('asset QR scan payloads', () => {
  it('extracts the code from an Access label payload', () => {
    expect(extractScannedAssetCode('资产编码:19818534569\n资产名称:手机号码\n资产归属:此资产归Access集团所有')).toBe('19818534569')
  })

  it('keeps plain and JSON scanner values compatible', () => {
    expect(extractScannedAssetCode('AST-0001')).toBe('AST-0001')
    expect(extractScannedAssetCode('{"assetCode":"AST-0002"}')).toBe('AST-0002')
  })
})
