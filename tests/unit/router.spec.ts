import { describe, expect, it } from 'vitest'
import { isEcpLoginPath } from '../../src/router'

describe('mobile route ECP login handling', () => {
  it('keeps the ECP login page and callback public on mobile', () => {
    expect(isEcpLoginPath('/login')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu')).toBe(true)
    expect(isEcpLoginPath('/login/callback/feishu?code=opaque')).toBe(true)
    expect(isEcpLoginPath('/login-history')).toBe(false)
    expect(isEcpLoginPath('/m')).toBe(false)
  })
})
