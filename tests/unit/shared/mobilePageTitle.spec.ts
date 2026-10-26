import { afterEach, describe, expect, it, vi } from 'vitest'
import { setMobilePageTitle } from '../../../src/shared/mobilePageTitle'

describe('setMobilePageTitle', () => {
  afterEach(() => {
    delete (window as Window & { tt?: unknown }).tt
    document.title = '资产管理'
  })

  it('syncs the document title and the Feishu navigation title', () => {
    const setNavigationBarTitle = vi.fn()
    ;(window as Window & { tt?: unknown }).tt = { setNavigationBarTitle }

    setMobilePageTitle('工作台')

    expect(document.title).toBe('工作台')
    expect(setNavigationBarTitle).toHaveBeenCalledWith({ title: '工作台' })
  })

  it('falls back to the portal title for blank values', () => {
    setMobilePageTitle('   ')

    expect(document.title).toBe('资产管理')
  })
})
