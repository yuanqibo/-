import { describe, expect, it } from 'vitest'
import { extractScannedAssetCode, matchesAssetScan } from '../../../src/features/assets/composables/assetScan'
import contract from '../../../backend/src/test/resources/asset-scan-cases.json'

describe('asset QR scan payloads', () => {
  it('extracts the code from an Access label payload', () => {
    expect(extractScannedAssetCode('资产编码:19818534569\n资产名称:手机号码\n资产归属:此资产归Access集团所有')).toBe('19818534569')
  })

  it('keeps plain and JSON scanner values compatible', () => {
    expect(extractScannedAssetCode('AST-0001')).toBe('AST-0001')
    expect(extractScannedAssetCode('{"assetCode":"AST-0002"}')).toBe('AST-0002')
  })

  it.each(contract.cases)('decodes and matches $input', ({ input, code, matches }) => {
    expect(extractScannedAssetCode(input)).toBe(code)
    expect(matchesAssetScan(contract.asset, input)).toBe(matches)
    expect(matchesAssetScan({ assetId: contract.asset.id, assetSnapshot: contract.asset }, input)).toBe(matches)
  })

  it('does not confuse a numeric source ID with another asset code', () => {
    expect(matchesAssetScan({ id: 'LOCAL-1', assetCode: '7' }, 'https://legacy.example/scan?assetId=7')).toBe(false)
    expect(matchesAssetScan(contract.asset, 'https://legacy.example/scan?assetId=7')).toBe(true)
  })

  it('preserves source IDs larger than the JavaScript integer limit when encoded as strings', () => {
    expect(extractScannedAssetCode('{"assetId":"9007199254740993"}')).toBe('legacy-asset-9007199254740993')
    expect(extractScannedAssetCode('https://legacy.example/scan?assetId=9007199254740993')).toBe('legacy-asset-9007199254740993')
  })
})
