import { ApiError, apiRequest } from '../../../shared/api/http'

export class FeishuScanUnavailableError extends Error {
  constructor() {
    super('当前不在飞书客户端内')
    this.name = 'FeishuScanUnavailableError'
  }
}

export class FeishuScanCancelledError extends Error {
  constructor() {
    super('扫码已取消')
    this.name = 'FeishuScanCancelledError'
  }
}

export class FeishuScanConfigurationError extends Error {
  constructor() {
    super('飞书扫码服务未配置完成')
    this.name = 'FeishuScanConfigurationError'
  }
}

type ScanResponse = { result?: unknown; code?: unknown; content?: unknown }
type ScanOptions = {
  scanType: string[]
  success: (response: ScanResponse) => void
  fail: (error: unknown) => void
}
type FeishuScanApi = { scanCode: (options: ScanOptions) => unknown }
type FeishuH5Config = {
  appId: string
  timestamp: number
  nonceStr: string
  signature: string
  jsApiList: string[]
}
type FeishuH5Sdk = {
  config?: (options: FeishuH5Config) => unknown
  ready?: (callback: () => void) => unknown
}
type FeishuWindow = Window & {
  tt?: FeishuScanApi
  h5sdk?: FeishuH5Sdk
}

const responseValue = (response: unknown): string => {
  if (response && typeof response === 'object') {
    const value = response as ScanResponse
    return String(value.result ?? value.code ?? value.content ?? '').trim()
  }
  return String(response ?? '').trim()
}

const errorValue = (error: unknown): string => {
  if (error instanceof Error) return error.message
  if (error && typeof error === 'object') {
    const value = error as Record<string, unknown>
    return [value.errMsg, value.message, value.msg, value.code].map((item) => String(item ?? '')).join(' ')
  }
  return String(error ?? '')
}

export const isFeishuScanCancelled = (error: unknown): boolean =>
  error instanceof FeishuScanCancelledError
  || /\bcancel(?:led)?\b|\babort(?:ed)?\b|取消|(?:scan|扫码).*(?:close|closed)|(?:close|closed).*(?:scan|扫码)/i.test(errorValue(error))

const isPromiseLike = (value: unknown): value is PromiseLike<unknown> => Boolean(
  value && typeof value === 'object' && typeof (value as PromiseLike<unknown>).then === 'function'
)

const signingPageUrl = (): string => window.location.href.split('#', 1)[0]

const loadH5Config = async (): Promise<FeishuH5Config> => {
  try {
    const url = new URLSearchParams({ url: signingPageUrl() })
    return await apiRequest<FeishuH5Config>(`/api/integrations/feishu/h5-config?${url}`)
  } catch (error) {
    if (!(error instanceof ApiError) || ![401, 403].includes(error.status)) throw new FeishuScanConfigurationError()
    throw error
  }
}

const configureH5Sdk = async (sdk: FeishuH5Sdk): Promise<void> => {
  if (!sdk.config) throw new FeishuScanUnavailableError()
  const config = await loadH5Config()
  try {
    const result = sdk.config(config)
    if (isPromiseLike(result)) {
      await result
    }
  } catch {
    throw new FeishuScanConfigurationError()
  }
}

const invokeScan = (api: FeishuScanApi): Promise<string> => new Promise((resolve, reject) => {
  let settled = false
  const success = (response: unknown): void => {
    if (settled) return
    settled = true
    resolve(responseValue(response))
  }
  const fail = (error: unknown): void => {
    if (settled) return
    settled = true
    reject(isFeishuScanCancelled(error) ? new FeishuScanCancelledError() : error instanceof Error ? error : new Error('飞书扫码未完成'))
  }
  try {
    const result = api.scanCode({ scanType: ['qrCode', 'barCode'], success, fail })
    // Feishu bridges vary by host: older builds use callbacks while newer
    // H5 builds can resolve the scan result from a Promise.
    if (isPromiseLike(result)) void result.then((response) => {
      if (response !== undefined) success(response)
    }, fail)
  } catch (error) {
    fail(error)
  }
})

const scanWhenReady = (runtime: FeishuWindow): Promise<string> => {
  const ready = runtime.h5sdk?.ready
  if (ready) {
    return new Promise((resolve, reject) => {
      const startScan = (): void => {
        if (!runtime.tt?.scanCode) {
          reject(new FeishuScanUnavailableError())
          return
        }
        void invokeScan(runtime.tt).then(resolve, reject)
      }
      try {
        const result = ready(startScan)
        if (isPromiseLike(result)) void result.then(undefined, reject)
      } catch (error) {
        reject(error)
      }
    })
  }
  if (runtime.tt?.scanCode) return invokeScan(runtime.tt)
  return Promise.reject(new FeishuScanUnavailableError())
}

export const scanWithFeishu = async (): Promise<string> => {
  const runtime = window as FeishuWindow
  if (runtime.h5sdk?.config) await configureH5Sdk(runtime.h5sdk)
  return scanWhenReady(runtime)
}
