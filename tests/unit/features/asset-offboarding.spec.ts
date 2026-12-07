import { describe, expect, it } from 'vitest'
import { displayAssetCode, displayAssetOwner, isOffboardedAssetOwner } from '../../../src/features/assets/types/assets'

describe('legacy asset owner offboarding', () => {
  it('uses the source asset code instead of the stable internal id', () => {
    expect(displayAssetCode({ id: 'legacy-asset-45', assetCode: '010100391', legacyAssetCode: '010100391' })).toBe('010100391')
    expect(displayAssetCode({ id: 'legacy-asset-46', legacyAssetCode: '010100392' })).toBe('010100392')
    expect(displayAssetCode({ id: 'AST-LOCAL-1' })).toBe('AST-LOCAL-1')
  })

  it('uses legacy jobStatus=2 as the authoritative offboarding marker', () => {
    expect(isOffboardedAssetOwner({ legacyOwnerJobStatus: 2 })).toBe(true)
    expect(isOffboardedAssetOwner({ legacyOwnerJobStatus: 1 })).toBe(false)
    expect(isOffboardedAssetOwner({ ownerIsOffboarded: true, legacyOwnerJobStatus: 1 })).toBe(true)
    expect(isOffboardedAssetOwner({ ownerIsOffboarded: false, legacyOwnerJobStatus: 2 })).toBe(false)
  })

  it('displays a single offboarding suffix for the asset owner', () => {
    expect(displayAssetOwner({ owner: '吴伟强', legacyOwnerJobStatus: 2 })).toBe('吴伟强（离职）')
    expect(displayAssetOwner({ owner: '吴伟强（离职）', ownerIsOffboarded: true })).toBe('吴伟强（离职）')
    expect(displayAssetOwner({ owner: '王鸣成', ownerIsOffboarded: false, legacyOwnerJobStatus: 2 })).toBe('王鸣成')
    expect(displayAssetOwner({ owner: '未分配', ownerIsOffboarded: true })).toBe('')
  })
})
