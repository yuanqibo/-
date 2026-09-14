import { afterEach, describe, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => {
  class MockApiError extends Error {
    status: number
    constructor(status: number, message: string, _payload: unknown) {
      super(message)
      this.status = status
    }
  }
  return { apiRequest: vi.fn(), ApiError: MockApiError }
})

vi.mock('../../../src/shared/api/http', () => ({
  ApiError: mocks.ApiError,
  apiRequest: mocks.apiRequest
}))

import {
  FeishuScanCancelledError,
  FeishuScanConfigurationError,
  FeishuScanUnavailableError,
  scanWithFeishu
} from '../../../src/features/assets/composables/feishuScan'

afterEach(() => {
  Object.defineProperty(window, 'tt', { configurable: true, value: undefined })
  Object.defineProperty(window, 'h5sdk', { configurable: true, value: undefined })
})

describe('Feishu native scan', () => {
  it('uses the Feishu tt.scanCode API and returns its result', async () => {
    const scanCode = vi.fn(({ success }: { success: (value: { result: string }) => void }) => success({ result: '资产编码:AST-001' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })

    await expect(scanWithFeishu()).resolves.toBe('资产编码:AST-001')
    expect(scanCode).toHaveBeenCalledWith(expect.objectContaining({ scanType: ['qrCode', 'barCode'] }))
  })

  it('waits for h5sdk.ready when the Feishu bridge is loaded asynchronously', async () => {
    let readyCallback: (() => void) | undefined
    const scanCode = vi.fn(({ success }: { success: (value: { code: string }) => void }) => success({ code: 'AST-002' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: undefined })
    Object.defineProperty(window, 'h5sdk', { configurable: true, value: { ready: (callback: () => void) => { readyCallback = callback } } })

    const pending = scanWithFeishu()
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })
    readyCallback?.()

    await expect(pending).resolves.toBe('AST-002')
  })

  it('waits for h5sdk.ready before using an already exposed scan bridge', async () => {
    let readyCallback: (() => void) | undefined
    const scanCode = vi.fn(({ success }: { success: (value: { result: string }) => void }) => success({ result: 'AST-READY' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })
    Object.defineProperty(window, 'h5sdk', { configurable: true, value: { ready: (callback: () => void) => { readyCallback = callback } } })

    const pending = scanWithFeishu()
    expect(scanCode).not.toHaveBeenCalled()
    readyCallback?.()

    await expect(pending).resolves.toBe('AST-READY')
  })

  it('loads the server-side signature before configuring and starting the Feishu scan', async () => {
    const config = vi.fn(() => Promise.resolve())
    const scanCode = vi.fn(({ success }: { success: (value: { result: string }) => void }) => success({ result: 'AST-SIGNED' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })
    Object.defineProperty(window, 'h5sdk', {
      configurable: true,
      value: { config, ready: (callback: () => void) => callback() }
    })
    mocks.apiRequest.mockResolvedValueOnce({
      appId: 'cli_asset_portal', timestamp: 1_789_000_000, nonceStr: 'nonce', signature: 'signature', jsApiList: ['scanCode']
    })

    await expect(scanWithFeishu()).resolves.toBe('AST-SIGNED')

    expect(mocks.apiRequest).toHaveBeenCalledWith(expect.stringContaining('/api/integrations/feishu/h5-config?url='))
    expect(config).toHaveBeenCalledWith({
      appId: 'cli_asset_portal', timestamp: 1_789_000_000, nonceStr: 'nonce', signature: 'signature', jsApiList: ['scanCode']
    })
    expect(scanCode).toHaveBeenCalledTimes(1)
  })

  it('does not start scanning when the H5 configuration cannot be loaded', async () => {
    const config = vi.fn()
    const scanCode = vi.fn()
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })
    Object.defineProperty(window, 'h5sdk', { configurable: true, value: { config, ready: vi.fn() } })
    mocks.apiRequest.mockRejectedValueOnce(new mocks.ApiError(503, 'unavailable', null))

    await expect(scanWithFeishu()).rejects.toBeInstanceOf(FeishuScanConfigurationError)
    expect(config).not.toHaveBeenCalled()
    expect(scanCode).not.toHaveBeenCalled()
  })

  it('uses a result returned by Promise-based Feishu bridges', async () => {
    const scanCode = vi.fn(() => Promise.resolve({ result: 'AST-PROMISE' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })
    Object.defineProperty(window, 'h5sdk', { configurable: true, value: undefined })

    await expect(scanWithFeishu()).resolves.toBe('AST-PROMISE')
  })

  it('reports unsupported environments so the page can offer manual lookup', async () => {
    Object.defineProperty(window, 'tt', { configurable: true, value: undefined })
    Object.defineProperty(window, 'h5sdk', { configurable: true, value: undefined })
    await expect(scanWithFeishu()).rejects.toBeInstanceOf(FeishuScanUnavailableError)
  })

  it('normalizes a cancelled native scan as a cancellation error', async () => {
    const scanCode = vi.fn(({ fail }: { fail: (value: { errMsg: string }) => void }) => fail({ errMsg: 'scanCode:fail cancel' }))
    Object.defineProperty(window, 'tt', { configurable: true, value: { scanCode } })

    await expect(scanWithFeishu()).rejects.toBeInstanceOf(FeishuScanCancelledError)
  })
})
