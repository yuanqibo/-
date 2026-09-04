export class FeishuScanUnavailableError extends Error {
  constructor() {
    super('当前不在飞书客户端内')
    this.name = 'FeishuScanUnavailableError'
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
    reject(error instanceof Error ? error : new Error('飞书扫码未完成'))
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
