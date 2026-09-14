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

type ScanResponse = { result?: unknown; code?: unknown; content?: unknown }
type ScanOptions = {
  scanType: string[]
  success: (response: ScanResponse) => void
  fail: (error: unknown) => void
}
type FeishuScanApi = { scanCode: (options: ScanOptions) => void | Promise<void> }
type FeishuWindow = Window & {
  tt?: FeishuScanApi
  h5sdk?: { ready?: (callback: () => void) => void }
}

const responseValue = (response: ScanResponse): string => String(response.result ?? response.code ?? response.content ?? '').trim()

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

const invokeScan = (api: FeishuScanApi): Promise<string> => new Promise((resolve, reject) => {
  let settled = false
  const success = (response: ScanResponse): void => {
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
    if (result instanceof Promise) void result.catch(fail)
  } catch (error) {
    fail(error)
  }
})

export const scanWithFeishu = (): Promise<string> => {
  const runtime = window as FeishuWindow
  if (runtime.tt?.scanCode) return invokeScan(runtime.tt)
  if (runtime.h5sdk?.ready) {
    return new Promise((resolve, reject) => {
      runtime.h5sdk?.ready?.(() => {
        if (!runtime.tt?.scanCode) {
          reject(new FeishuScanUnavailableError())
          return
        }
        void invokeScan(runtime.tt).then(resolve, reject)
      })
    })
  }
  return Promise.reject(new FeishuScanUnavailableError())
}
