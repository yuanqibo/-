import { beforeEach, describe, expect, it, vi } from 'vitest'

const { getAuthzSessionToken } = vi.hoisted(() => ({ getAuthzSessionToken: vi.fn(() => 'token-1') }))
vi.mock('@acg/ecp-auth', () => ({ getAuthzSessionToken }))

import { connectAssetChangeStream } from '../../../src/features/assets/composables/asset-change-stream'

describe('asset change stream', () => {
  beforeEach(() => {
    getAuthzSessionToken.mockReturnValue('token-1')
  })

  it('emits only when the server sends the assets-changed event', async () => {
    const encoder = new TextEncoder()
    let push!: (chunk: string) => void
    const body = new ReadableStream({
      start(controller) {
        push = (chunk: string) => controller.enqueue(encoder.encode(chunk))
      }
    })
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(body, { status: 200 }))
    const onChange = vi.fn()

    const handle = connectAssetChangeStream(onChange)
    await new Promise((resolve) => setTimeout(resolve, 0))
    push(': connected\n\n')
    push('event: heartbeat\ndata: x\n\n')
    // One pull happens when the stream connects, to cover events emitted while
    // the client was disconnected; heartbeat comments must not add more.
    const pullsOnConnect = onChange.mock.calls.length
    push('event: assets-changed\ndata: changed\n\n')
    await new Promise((resolve) => setTimeout(resolve, 0))
    expect(onChange).toHaveBeenCalledTimes(pullsOnConnect + 1)

    handle.close()
    fetchMock.mockRestore()
  })

  it('sends the bearer token and retries after 401 once the session can refresh', async () => {
    vi.useFakeTimers()
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response('', { status: 401 }))
    const handle = connectAssetChangeStream(() => undefined)
    await vi.advanceTimersByTimeAsync(0)
    expect(fetchMock).toHaveBeenCalledWith('/api/assets/events', expect.objectContaining({
      headers: expect.objectContaining({ authorization: 'Bearer token-1' })
    }))
    const attempts = fetchMock.mock.calls.length
    await vi.advanceTimersByTimeAsync(1_100)
    expect(fetchMock.mock.calls.length).toBeGreaterThan(attempts)
    handle.close()
    vi.useRealTimers()
    fetchMock.mockRestore()
  })
})
