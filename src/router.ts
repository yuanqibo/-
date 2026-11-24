import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppRouteLayout from './components/AppRouteLayout.vue'
import { releaseAllHistoryOverlays } from './shared/useHistoryOverlay'
import { mobileLandingPath } from './shared/mobileLanding'

const routes: RouteRecordRaw[] = [
  {
    path: '/__asset_portal_layout',
    name: 'app-shell',
    component: AppRouteLayout,
    children: [
      {
        path: '/__ecp_workspace_layout',
        name: 'system-workspace-shell',
        component: () => import('./components/SystemWorkspaceRouteLayout.vue'),
        children: []
      },
      {
        path: '/m',
        name: 'mobile-workspace',
        component: () => import('./views/MobilePage.vue'),
        meta: { title: '移动资产工作台' }
      },
      {
        // Keep links saved before the mobile entry was renamed to /m working.
        path: '/mobile',
        redirect: { name: 'mobile-workspace' }
      }
    ]
  }
]

export const router = createRouter({
  history: createWebHistory(),
  routes
})

const MOBILE_WORKSPACE_PATH = '/m'

const isMobileViewport = (): boolean => {
  if (typeof window === 'undefined') return false
  return window.matchMedia?.('(max-width: 760px)').matches ?? window.innerWidth <= 760
}

/** ECP processes the Feishu result on the callback route before returning to /m. */
export const isEcpLoginPath = (path: string): boolean => {
  const pathname = String(path || '').split(/[?#]/)[0] || '/'
  return pathname === '/login' || pathname.startsWith('/login/')
}

// Mobile users enter through the same application URL as desktop users. Keep
// the ECP login endpoints untouched, but send portal pages to the mobile shell
// before a desktop workspace can consume the narrow viewport.
router.beforeEach((to, from) => {
  if (to.path !== from.path) releaseAllHistoryOverlays()
  if (!isMobileViewport() || to.path === MOBILE_WORKSPACE_PATH || isEcpLoginPath(to.path) || to.path === '/no-permission') return true
  const landing = mobileLandingPath(to.fullPath)
  return landing
    ? { name: 'mobile-workspace', query: { from: landing }, replace: true }
    : { name: 'mobile-workspace', replace: true }
})

// A tab can keep an older immutable entry chunk while the server has already
// deployed a new build. Recover from a missing lazy route chunk by loading the
// no-store HTML entry once, instead of leaving the shell with an empty slot.
let chunkReloadScheduled = false
router.onError((error) => {
  const message = error instanceof Error ? error.message : String(error)
  const isChunkLoadFailure = /(?:dynamically imported module|Loading chunk|Importing a module script failed|module script failed)/i.test(message)
  if (!isChunkLoadFailure || chunkReloadScheduled) return
  chunkReloadScheduled = true
  try {
    const key = `asset-portal:chunk-reload:${window.location.pathname}`
    if (sessionStorage.getItem(key)) {
      sessionStorage.removeItem(key)
      return
    }
    sessionStorage.setItem(key, '1')
  } catch {
    // Reloading remains useful when storage is unavailable.
  }
  window.location.reload()
})
