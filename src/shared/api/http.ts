import { getAuthzSessionToken, handleAuthzUnauthorized } from '@acg/ecp-auth'

type ApiErrorPayload = {
  error?: string
  message?: string
  detail?: string
  title?: string
}

const DEFAULT_REQUEST_TIMEOUT_MS = 30_000

export class ApiError extends Error {
  readonly status: number
  readonly payload: unknown

  constructor(status: number, message: string, payload: unknown) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.payload = payload
  }
}

export class ApiTimeoutError extends Error {
  constructor(path: string) {
    super(`请求超时，请检查网络后重试（${path}）`)
    this.name = 'ApiTimeoutError'
  }
}

export type ApiRequestOptions = Omit<RequestInit, 'body' | 'headers'> & {
  body?: unknown
  headers?: HeadersInit
}

const responseMessage = (payload: unknown, status: number): string => {
  if (payload && typeof payload === 'object') {
    const value = payload as ApiErrorPayload
    // The gateway wraps vendor failures with a stable top-level error while
    // the actionable reason (AMS code/message) is kept in `detail`.
    // Surface both so operators can correct the actual field or location.
    const primary = value.error || value.message || value.title
    const detail = value.detail && value.detail !== primary ? value.detail : ''
    const message = primary && detail ? `${primary}：${detail}` : primary || detail
    if (message) return message
  }
  return `请求失败（HTTP ${status}）`
}

export async function apiRequest<T>(path: string, options: ApiRequestOptions = {}): Promise<T> {
  const method = String(options.method || 'GET').toUpperCase()
  const token = String(getAuthzSessionToken() ?? '').trim()
  const headers = new Headers(options.headers)
  if (token) headers.set('authorization', `Bearer ${token}`)
  if (options.body !== undefined) headers.set('content-type', 'application/json; charset=utf-8')

  const controller = new AbortController()
  let timedOut = false
  const abortFromCaller = (): void => controller.abort(options.signal?.reason)
  options.signal?.addEventListener('abort', abortFromCaller, { once: true })
  const timeout = window.setTimeout(() => {
    timedOut = true
    controller.abort()
  }, DEFAULT_REQUEST_TIMEOUT_MS)

  try {
    const response = await fetch(path, {
      ...options,
      signal: controller.signal,
      method,
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      cache: method === 'GET' ? 'no-store' : options.cache
    })
    const payload = response.status === 204
      ? null
      : await response.json().catch(() => null)

    if (response.status === 401) handleAuthzUnauthorized()
    if (!response.ok) {
      throw new ApiError(response.status, responseMessage(payload, response.status), payload)
    }
    return payload as T
  } catch (error) {
    if (timedOut) throw new ApiTimeoutError(path)
    throw error
  } finally {
    window.clearTimeout(timeout)
    options.signal?.removeEventListener('abort', abortFromCaller)
  }
}

export type ApiDownloadResult = {
  blob: Blob
  filename: string
}

export async function apiDownload(path: string, options: ApiRequestOptions = {}): Promise<ApiDownloadResult> {
  const method = String(options.method || 'GET').toUpperCase()
  const token = String(getAuthzSessionToken() ?? '').trim()
  const headers = new Headers(options.headers)
  if (token) headers.set('authorization', `Bearer ${token}`)
  if (options.body !== undefined) headers.set('content-type', 'application/json; charset=utf-8')

  const controller = new AbortController()
  let timedOut = false
  const abortFromCaller = (): void => controller.abort(options.signal?.reason)
  options.signal?.addEventListener('abort', abortFromCaller, { once: true })
  const timeout = window.setTimeout(() => {
    timedOut = true
    controller.abort()
  }, DEFAULT_REQUEST_TIMEOUT_MS)

  try {
    const response = await fetch(path, {
      ...options,
      signal: controller.signal,
      method,
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      cache: 'no-store'
    })
    if (response.status === 401) handleAuthzUnauthorized()
    if (!response.ok) {
      const payload = await response.json().catch(() => null)
      throw new ApiError(response.status, responseMessage(payload, response.status), payload)
    }
    return {
      blob: await response.blob(),
      filename: filenameFromHeader(response.headers.get('content-disposition')) || 'audit-logs.csv'
    }
  } catch (error) {
    if (timedOut) throw new ApiTimeoutError(path)
    throw error
  } finally {
    window.clearTimeout(timeout)
    options.signal?.removeEventListener('abort', abortFromCaller)
  }
}

const filenameFromHeader = (header: string | null): string => {
  const value = String(header || '')
  const encoded = value.match(/filename\*=UTF-8''([^;]+)/i)?.[1]?.replace(/^"|"$/g, '')
  if (encoded) {
    try {
      return decodeURIComponent(encoded)
    } catch {
      return encoded
    }
  }
  return value.match(/filename="?([^";]+)"?/i)?.[1]?.trim() || ''
}
