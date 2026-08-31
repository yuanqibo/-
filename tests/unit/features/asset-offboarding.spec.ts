import { describe, expect, it } from 'vitest'
import { displayAssetOwner, isOffboardedAssetOwner } from '../../../src/features/assets/types/assets'

describe('legacy asset owner offboarding', () => {
  it('uses legacy jobStatus=2 as the authoritative offboarding marker', () => {
    expect(isOffboardedAssetOwner({ legacyOwnerJobStatus: 2 })).toBe(true)
    expect(isOffboardedAssetOwner({ legacyOwnerJobStatus: 1 })).toBe(false)
    expect(isOffboardedAssetOwner({ ownerIsOffboarded: true, legacyOwnerJobStatus: 1 })).toBe(true)
  })

  it('displays a single offboarding suffix for the asset owner', () => {
    expect(displayAssetOwner({ owner: '吴伟强', legacyOwnerJobStatus: 2 })).toBe('吴伟强（离职）')
    expect(displayAssetOwner({ owner: '吴伟强（离职）', ownerIsOffboarded: true })).toBe('吴伟强（离职）')
    expect(displayAssetOwner({ owner: '未分配', ownerIsOffboarded: true })).toBe('')
  })
})
