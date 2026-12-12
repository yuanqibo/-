import { afterEach, vi } from 'vitest'
import { ReadableStream as NodeReadableStream } from 'node:stream/web'

class ResizeObserverStub {
  observe(): void {}
  unobserve(): void {}
  disconnect(): void {}
}

vi.stubGlobal('ResizeObserver', ResizeObserverStub)

class HeadersStub {
  private store = new Map<string, string>()

  constructor(init?: HeadersInit) {
    if (!init) return
    if (init instanceof HeadersStub) {
      init.forEach((value, key) => this.set(key, value))
      return
    }
    if (Array.isArray(init)) {
      init.forEach(([key, value]) => this.set(key, value))
      return
    }
    Object.entries(init).forEach(([key, value]) => this.set(key, String(value)))
  }

  append(name: string, value: string): void {
    const key = name.toLowerCase()
    const previous = this.store.get(key)
    this.store.set(key, previous ? `${previous}, ${value}` : value)
  }

  delete(name: string): void { this.store.delete(name.toLowerCase()) }

  get(name: string): string | null { return this.store.get(name.toLowerCase()) ?? null }

  has(name: string): boolean { return this.store.has(name.toLowerCase()) }

  set(name: string, value: string): void { this.store.set(name.toLowerCase(), value) }

  forEach(callback: (value: string, key: string) => void): void {
    this.store.forEach((value, key) => callback(value, key))
  }

  entries(): IterableIterator<[string, string]> { return this.store.entries() }

  keys(): IterableIterator<string> { return this.store.keys() }

  values(): IterableIterator<string> { return this.store.values() }

  [Symbol.iterator](): IterableIterator<[string, string]> { return this.store.entries() }
}

class ResponseStub {
  readonly status: number
  readonly ok: boolean
  readonly headers: HeadersStub
  readonly body: unknown

  constructor(body: unknown = null, init: { status?: number; headers?: HeadersInit } = {}) {
    this.body = body
    this.status = init.status ?? 200
    this.ok = this.status >= 200 && this.status < 300
    this.headers = new HeadersStub(init.headers)
  }

  async text(): Promise<string> {
    return typeof this.body === 'string' ? this.body : ''
  }

  async json(): Promise<unknown> {
    const text = await this.text()
    if (!text) throw new SyntaxError('Unexpected end of JSON input')
    return JSON.parse(text) as unknown
  }
}

// Node 16 does not expose the web streams and fetch globals that the browser
// build relies on. Provide the real ReadableStream from stream/web and a
// spy-able fetch placeholder so the same unit tests run under the project's
// pinned Node version.
if (typeof globalThis.ReadableStream === 'undefined') {
  vi.stubGlobal('ReadableStream', NodeReadableStream)
}

if (typeof globalThis.fetch === 'undefined') {
  vi.stubGlobal('fetch', vi.fn(() => Promise.reject(new Error('fetch is not mocked'))))
}

if (typeof globalThis.Headers === 'undefined') {
  vi.stubGlobal('Headers', HeadersStub)
}

if (typeof globalThis.Response === 'undefined') {
  vi.stubGlobal('Response', ResponseStub)
}

const readBlob = <T extends string | ArrayBuffer>(blob: Blob, method: 'readAsText' | 'readAsArrayBuffer'): Promise<T> => new Promise((resolve, reject) => {
  const reader = new FileReader()
  reader.onload = () => resolve(reader.result as T)
  reader.onerror = () => reject(reader.error)
  reader[method](blob)
})

if (!File.prototype.text) {
  Object.defineProperty(File.prototype, 'text', {
    configurable: true,
    value(this: File): Promise<string> { return readBlob<string>(this, 'readAsText') }
  })
}

if (!File.prototype.arrayBuffer) {
  Object.defineProperty(File.prototype, 'arrayBuffer', {
    configurable: true,
    value(this: File): Promise<ArrayBuffer> { return readBlob<ArrayBuffer>(this, 'readAsArrayBuffer') }
  })
}

Object.defineProperty(window, 'matchMedia', {
  configurable: true,
  value: (query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    addListener: vi.fn(),
    removeListener: vi.fn(),
    dispatchEvent: vi.fn()
  })
})

afterEach(() => {
  document.body.replaceChildren()
  window.__ASSET_PORTAL_ECP_CONTEXT__ = undefined
})
