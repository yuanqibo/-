import { onActivated, onBeforeUnmount, onDeactivated, onMounted, watch } from 'vue'

const OVERLAY_STATE_KEY = '__assetPortalHistoryOverlay'

type HistoryOverlayController = {
  tokenPrefix: string
  token: string
  pushed: boolean
  disposed: boolean
  isOpen: () => boolean
  close: () => void
}

export type HistoryOverlayEntry = {
  key: string
  isOpen: () => boolean
  close: () => void
  enabled?: () => boolean
}

export type HistoryOverlayOptions = HistoryOverlayEntry

export type HistoryOverlaysOptions = {
  enabled?: () => boolean
}

const controllers = new Set<HistoryOverlayController>()
const activeOverlays: HistoryOverlayController[] = []
const pendingPushes: Array<() => void> = []
let listening = false
let pendingBacks = 0
let tokenSequence = 0
let sharedToken = ''

const isRecord = (value: unknown): value is Record<string, unknown> =>
  Boolean(value && typeof value === 'object')

const readToken = (state: unknown): string => {
  if (!isRecord(state)) return ''
  const token = state[OVERLAY_STATE_KEY]
  return typeof token === 'string' ? token : ''
}

const stripToken = (state: unknown): unknown => {
  if (!isRecord(state) || !(OVERLAY_STATE_KEY in state)) return state
  const next = { ...state }
  delete next[OVERLAY_STATE_KEY]
  return next
}

const syncActiveTokens = (): void => {
  activeOverlays.forEach((controller) => { controller.token = sharedToken })
}

const ensureOverlayHistory = (): void => {
  if (typeof window === 'undefined' || !activeOverlays.length) return
  if (sharedToken && readToken(window.history.state) === sharedToken) {
    syncActiveTokens()
    return
  }
  tokenSequence += 1
  sharedToken = `asset-overlay:${Date.now().toString(36)}:${tokenSequence}`
  syncActiveTokens()
  window.history.pushState({ [OVERLAY_STATE_KEY]: sharedToken }, '')
}

const flushPendingPushes = (): void => {
  while (pendingBacks === 0 && pendingPushes.length) pendingPushes.shift()?.()
}

const closeTopOverlay = (): void => {
  const controller = activeOverlays.pop()
  if (!controller) return
  controller.pushed = false
  if (controller.isOpen()) controller.close()
}

const handlePopState = (event: PopStateEvent): void => {
  const wasPendingBack = pendingBacks > 0
  if (wasPendingBack) pendingBacks -= 1
  if (!wasPendingBack) {
    if (activeOverlays.length) {
      closeTopOverlay()
      if (activeOverlays.length) {
        sharedToken = ''
        ensureOverlayHistory()
      } else {
        sharedToken = ''
      }
    } else {
      const token = readToken(event.state)
      if (token) window.history.replaceState(stripToken(event.state), '')
    }
  }
  flushPendingPushes()
}

const startListening = (): void => {
  if (listening || typeof window === 'undefined') return
  window.addEventListener('popstate', handlePopState)
  listening = true
}

const stopListening = (): void => {
  if (!listening || controllers.size > 0 || typeof window === 'undefined') return
  window.removeEventListener('popstate', handlePopState)
  listening = false
}

const pushOverlay = (controller: HistoryOverlayController): void => {
  if (controller.disposed || controller.pushed || !controller.isOpen()) return
  controller.pushed = true
  if (!activeOverlays.includes(controller)) activeOverlays.push(controller)
  if (pendingBacks > 0) {
    pendingPushes.push(() => {
      if (controller.pushed && controller.isOpen()) ensureOverlayHistory()
    })
    return
  }
  ensureOverlayHistory()
}

const popOverlay = (controller: HistoryOverlayController): void => {
  if (!controller.pushed) return
  controller.pushed = false
  const index = activeOverlays.indexOf(controller)
  if (index >= 0) activeOverlays.splice(index, 1)
  if (activeOverlays.length || typeof window === 'undefined' || pendingBacks > 0) return
  if (!sharedToken || readToken(window.history.state) !== sharedToken) {
    sharedToken = ''
    return
  }
  sharedToken = ''
  pendingBacks += 1
  window.history.back()
}

const releaseState = (controller: HistoryOverlayController): void => {
  if (!controller.pushed || typeof window === 'undefined') return
  if (sharedToken && readToken(window.history.state) === sharedToken) {
    window.history.replaceState(stripToken(window.history.state), '')
  }
  controller.pushed = false
}

const clearStaleState = (controller: HistoryOverlayController): void => {
  if (typeof window === 'undefined') return
  const token = readToken(window.history.state)
  if (!token) return
  if (sharedToken && token === sharedToken && activeOverlays.length) return
  window.history.replaceState(stripToken(window.history.state), '')
  controller.token = ''
}

/**
 * Makes desktop dialogs/drawers participate in browser history. All overlays
 * open at the same time share one history entry, so Back closes the top-most
 * overlay and never needs one entry per dialog.
 */
export function useHistoryOverlays(overlays: HistoryOverlayEntry[], options: HistoryOverlaysOptions = {}): void {
  const enabled = options.enabled || (() => true)
  const instances = overlays.map((entry) => {
    const controller: HistoryOverlayController = {
      tokenPrefix: entry.key,
      token: '',
      pushed: false,
      disposed: false,
      isOpen: entry.isOpen,
      close: entry.close
    }
    controllers.add(controller)
    watch(
      () => enabled() && (entry.enabled?.() ?? true) && entry.isOpen(),
      (active) => {
        if (active) pushOverlay(controller)
        else popOverlay(controller)
      },
      { immediate: true }
    )
    return { entry, controller }
  })
  startListening()

  const clearIfStale = (): void => instances.forEach(({ controller }) => clearStaleState(controller))

  onMounted(clearIfStale)
  onActivated(clearIfStale)

  onDeactivated(() => {
    instances.forEach(({ controller }) => {
      releaseState(controller)
      const index = activeOverlays.indexOf(controller)
      if (index >= 0) activeOverlays.splice(index, 1)
    })
    if (!activeOverlays.length) sharedToken = ''
    pendingPushes.length = 0
    instances.forEach(({ entry }) => {
      if (entry.isOpen()) entry.close()
    })
  })

  onBeforeUnmount(() => {
    instances.forEach(({ controller }) => {
      controller.disposed = true
      releaseState(controller)
      const index = activeOverlays.indexOf(controller)
      if (index >= 0) activeOverlays.splice(index, 1)
      controllers.delete(controller)
    })
    if (!activeOverlays.length) sharedToken = ''
    stopListening()
  })
}

/**
 * Drops the shared overlay entry without navigating. Route changes call this
 * before pushing the destination page so a dialog cannot leave its history
 * layer stranded under the next page.
 */
export function releaseAllHistoryOverlays(): void {
  if (typeof window === 'undefined') return
  pendingPushes.length = 0
  activeOverlays.forEach((controller) => { controller.pushed = false })
  activeOverlays.length = 0
  const token = readToken(window.history.state)
  if (token) window.history.replaceState(stripToken(window.history.state), '')
  sharedToken = ''
}

export function useHistoryOverlay(options: HistoryOverlayOptions): void {
  useHistoryOverlays([options], { enabled: options.enabled })
}
