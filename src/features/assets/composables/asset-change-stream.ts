import { getAuthzSessionToken } from '@acg/ecp-auth'

export type AssetChangeStreamHandle = { close: () => void }

/**
 * Subscribes to the server's asset change signal.
 *
 * Native EventSource cannot send an Authorization header, so this uses a
 * streaming fetch instead. Only the event name is consumed; the caller then
 * pulls /api/assets/changes with its own permissions.
 */
export const connectAssetChangeStream = (onChange: () => void): AssetChangeStreamHandle => {
  // Browser tests stub every API route; a real event stream would reconnect on
  // each stubbed response and add noise to their request assertions.
  if ((import.meta.env as Record<string, unknown>).VITE_DISABLE_ASSET_STREAM === '1') {
    return { close: () => undefined }
  }
  const controller = new AbortController()
  let closed = false
  let retry = 0

  const handleBlock = (block: string): void => {
    const eventLine = block.split('\n')
      .map((line) => line.trim())
      .find((line) => line.startsWith('event:'))
    if (eventLine && eventLine.slice(6).trim() === 'assets-changed') onChange()
  }

  const run = async (): Promise<void> => {
    while (!closed) {
      try {
        const token = String(getAuthzSessionToken() ?? '').trim()
        const headers: Record<string, string> = { accept: 'text/event-stream' }
        if (token) headers.authorization = `Bearer ${token}`
        const response = await fetch('/api/assets/events', {
          headers,
          signal: controller.signal,
          cache: 'no-store'
        })
        // The token can expire while the stream is open. Back off and retry so a
        // refreshed session reconnects instead of silently falling back to polling.
        if (response.status === 401) throw new Error('asset events unauthorized')
        if (!response.ok || !response.body) throw new Error(`asset events ${response.status}`)
        retry = 0
        // Events emitted while we were disconnected are not replayed by the
        // server, so pull once on every (re)connect.
        onChange()
        const reader = response.body.getReader()
        const decoder = new TextDecoder()
        let buffer = ''
        while (!closed) {
          const { value, done } = await reader.read()
          if (done) break
          buffer += decoder.decode(value, { stream: true })
          let boundary = buffer.indexOf('\n\n')
          while (boundary >= 0) {
            handleBlock(buffer.slice(0, boundary))
            buffer = buffer.slice(boundary + 2)
            boundary = buffer.indexOf('\n\n')
          }
        }
      } catch {
        if (closed) return
      }
      if (closed) return
      const delay = Math.min(30_000, 1_000 * 2 ** retry)
      retry = Math.min(retry + 1, 5)
      await new Promise((resolve) => setTimeout(resolve, delay))
    }
  }

  void run()
  return {
    close: () => {
      closed = true
      controller.abort()
    }
  }
}
