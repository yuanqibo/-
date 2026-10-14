import { describe, expect, it } from 'vitest'
import { isEcpLoginPath, router } from '../../src/router'

describe('mobile route ECP login handling', () => {
  it('keeps the ECP login page and callback public on mobile', () => {
    expect(isEcpLoginPath('/login')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu?code=opaque')).toBe(true)
    expect(isEcpLoginPath('/login-history')).toBe(false)
    expect(isEcpLoginPath('/m')).toBe(false)
  })

  it('keeps the legacy mobile entry mapped to the mobile workspace', () => {
    const legacyRoute = router.resolve('/mobile').matched.find((record) => record.path === '/mobile')
    expect(legacyRoute?.redirect).toEqual({ name: 'mobile-workspace' })
  })
})
