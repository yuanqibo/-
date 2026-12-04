import { describe, expect, it } from 'vitest'
import { isEcpLoginPath, router } from '../../src/router'

describe('mobile route ECP login handling', () => {
  const routeProps = (path: string): Record<string, unknown> => {
    const route = router.resolve(path)
    const record = route.matched[route.matched.length - 1]
    const props = record?.props && typeof record.props === 'object' && 'default' in record.props
      ? (record.props as { default: unknown }).default
      : record?.props
    if (typeof props !== 'function') return props && typeof props === 'object' ? props as Record<string, unknown> : {}
    return props(route) as Record<string, unknown>
  }

  it('keeps the ECP login page and callback public on mobile', () => {
    expect(isEcpLoginPath('/login')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu?code=opaque')).toBe(true)
    expect(isEcpLoginPath('/inner_login')).toBe(true)
    expect(isEcpLoginPath('/inner_login?appCode=WLY5YG')).toBe(true)
    expect(isEcpLoginPath('/login-history')).toBe(false)
    expect(isEcpLoginPath('/m')).toBe(false)
  })

  it('keeps the legacy mobile entry mapped to the mobile workspace', () => {
    const legacyRoute = router.resolve('/mobile').matched.find((record) => record.path === '/mobile')
    expect(legacyRoute?.redirect).toEqual({ name: 'mobile-workspace' })
  })

  it('registers the ECP login page and keeps the return path local', () => {
    expect(router.resolve('/login').name).toBe('ecp-login')
    expect(router.resolve('/login/callback/feishu').name).toBe('ecp-login-callback')
    expect(routeProps('/login/wly5yg')).toMatchObject({ appCode: 'wly5yg' })
    expect(routeProps('/login?returnTo=%2Fm')).toMatchObject({ returnTo: '/m', locale: 'zh-CN' })
    expect(routeProps('/login?returnTo=%2Flogin')).toMatchObject({ returnTo: '/' })
    expect(routeProps('/login?returnTo=%2F%2Fevil.example')).toMatchObject({ returnTo: '/' })
  })

  it('serves the ECP internal login entry instead of a mobile SPA 404', () => {
    expect(router.resolve('/inner_login').name).toBe('ecp-inner-login')
    expect(routeProps('/inner_login')).toMatchObject({ appCode: 'WLY5YG', returnTo: '/m' })
    expect(routeProps('/inner_login?returnTo=%2Fm')).toMatchObject({ returnTo: '/m' })
    expect(routeProps('/inner_login?returnTo=%2Flogin')).toMatchObject({ returnTo: '/' })
  })
})
