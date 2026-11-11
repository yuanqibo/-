import { describe, expect, it } from 'vitest'
import { assetGroupOwnsPath } from '../../src/core/layout/asset-subnav'

describe('assetGroupOwnsPath', () => {
  it('matches only the group page and its descendants', () => {
    expect(assetGroupOwnsPath('/assets/settings', '/assets/settings')).toBe(true)
    expect(assetGroupOwnsPath('/assets/settings', '/assets/settings/locations')).toBe(true)
    expect(assetGroupOwnsPath('/assets/settings/', '/assets/settings/categories')).toBe(true)
    expect(assetGroupOwnsPath('/assets/settings', '/assets/stocktake')).toBe(false)
    expect(assetGroupOwnsPath('/assets/settings', '/assets/settings-other')).toBe(false)
    expect(assetGroupOwnsPath('/', '/assets')).toBe(false)
    expect(assetGroupOwnsPath('', '/assets')).toBe(false)
  })
})
