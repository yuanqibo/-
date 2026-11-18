<script setup lang="ts">
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Bell, QuestionFilled } from '@element-plus/icons-vue'
import { ElNotification } from 'element-plus'
import { usePortalSession } from '../auth/portal-session'
import { useTerminalMode, type PortalTerminalMode } from '../auth/terminal-mode'
import type { PortalMenuItem } from '../auth/portal-context'
import ApprovalNotificationDialog from '../../features/approvals/components/ApprovalNotificationDialog.vue'
import SystemManualDialog from '../../features/help/SystemManualDialog.vue'
import { useApprovals } from '../../features/approvals/composables/useApprovals'
import { useAssets } from '../../features/assets/composables/useAssets'
import type { ApprovalRecord } from '../../features/approvals/types/approval'
import PortalNavIcon from './PortalNavIcon.vue'
import { subnavScrollState } from './subnav-scroll-state'

type LayoutSection = 'auto' | 'assets' | 'system' | 'none'

const knownPendingApprovalIds = new Set<string>()
let approvalNotificationBaselineReady = false
const knownPendingStocktakeIds = new Set<string>()
let stocktakeNotificationBaselineReady = false

const props = withDefaults(defineProps<{ pageTitle?: string; section?: LayoutSection }>(), {
  pageTitle: '',
  section: 'auto'
})

const route = useRoute()
const router = useRouter()
const { ready, loading, errorMessage, user, menuItems } = usePortalSession()
const { isEmployeeTerminal, canSwitchTerminal, setTerminalMode } = useTerminalMode()
const { rows: approvalRows, load: loadApprovals } = useApprovals()
const { business: stocktakeBusiness, loadBusiness: loadStocktakeBusiness } = useAssets({ autoRefresh: false })
const openAssetGroups = ref(new Set<string>())
const assetSubnav = ref<HTMLElement>()
const systemSubnav = ref<HTMLElement>()
const layoutActive = ref(true)
const approvalNotificationOpen = ref(false)
const systemManualOpen = ref(false)
const routePreloads = new Map<string, Promise<void>>()
let approvalRefreshTimer: ReturnType<typeof setInterval> | null = null
let stocktakeRefreshTimer: ReturnType<typeof setInterval> | null = null
let menuPreloadHandle: number | null = null
const notificationRefreshIntervalMs = 3_000

const pendingStatuses = new Set(['审批中', '待审批', '待执行'])
const canReviewApprovals = computed(() => !isEmployeeTerminal.value
  && (user.value?.permissionCodes || []).includes('asset:request:review'))
const pendingApprovals = computed(() => approvalRows.value.filter((item) =>
  pendingStatuses.has(item.status) && !item.decisionSubmitted))
const canViewEmployeeStocktakes = computed(() => isEmployeeTerminal.value
  && (user.value?.permissionCodes || []).includes('asset:stocktake:view'))
const pendingEmployeeStocktakes = computed(() => (canViewEmployeeStocktakes.value
  ? stocktakeBusiness.value.stocktakes || [] : []).filter((item) => {
  const reminder = item.reminderDelivery
  const reminderAvailable = reminder && typeof reminder === 'object'
    && String((reminder as Record<string, unknown>).status || '') === 'AVAILABLE'
  return item.type === 'EMPLOYEE' && reminderAvailable && !item.employeeSubmission
    && !['待盈亏处理', '已完成', '已归档', '已撤回'].includes(String(item.progress || ''))
}))
const pendingNotificationCount = computed(() => pendingApprovals.value.length + pendingEmployeeStocktakes.value.length)
const approvalNotificationLabel = computed(() => pendingApprovals.value.length
  ? `审批消息，${pendingApprovals.value.length} 条待处理`
  : '审批消息，暂无待处理')
const stocktakeNotificationLabel = computed(() => pendingEmployeeStocktakes.value.length
  ? `盘点待办，${pendingEmployeeStocktakes.value.length} 条待处理`
  : '盘点待办，暂无待处理')
const notificationLabel = computed(() => isEmployeeTerminal.value ? stocktakeNotificationLabel.value : approvalNotificationLabel.value)

const resolvedSection = computed<Exclude<LayoutSection, 'auto'>>(() => {
  if (ready.value && isEmployeeTerminal.value && (props.section === 'assets' || route.path.startsWith('/assets'))) return 'none'
  if (props.section !== 'auto') return props.section
  if (route.path.startsWith('/assets')) return 'assets'
  if (route.path.startsWith('/system')) return 'system'
  return 'none'
})

const primaryMenuIds = ['home', 'assets', 'requests', 'settings']
const employeePrimaryMenuIds = ['home', 'requests', 'signatures', 'stocktake']
const employeePortalPaths = new Set(['/', '/signatures', '/requests', '/assets/stocktake'])
const primaryMenus = computed(() => (isEmployeeTerminal.value ? employeePrimaryMenuIds : primaryMenuIds)
  .map((id) => menuItems.value.find((item) => item.id === id))
  .filter((item): item is PortalMenuItem => Boolean(item)))
const systemMenus = computed(() => menuItems.value
  .filter((item) => item.parentId === 'settings')
  .sort((left, right) => left.order - right.order))
const assetMenus = computed(() => {
  const items = menuItems.value
    .filter((item) => item.parentId === 'assets')
    .sort((left, right) => left.order - right.order)
  const stocktakeIndex = items.findIndex((item) => item.id === 'stocktake')
  const settingsIndex = items.findIndex((item) => item.id === 'assetSettings')
  if (stocktakeIndex > settingsIndex && settingsIndex >= 0) {
    const [stocktake] = items.splice(stocktakeIndex, 1)
    items.splice(settingsIndex, 0, stocktake)
  }
  return items
})
const assetMenuTitle = (item: PortalMenuItem): string => item.id === 'stocktake' ? '资产盘点' : item.title
const assetRootMenu = computed(() => menuItems.value.find((item) => item.id === 'assets') || null)

const assetChildren = (parentId: string): PortalMenuItem[] => menuItems.value
  .filter((item) => item.parentId === parentId)
  .sort((left, right) => left.order - right.order)

const primaryActive = (item: PortalMenuItem): boolean => {
  if (item.id === 'assets') return route.path.startsWith('/assets')
  if (item.id === 'settings') {
    return route.path.startsWith('/system') || systemMenus.value.some((menu) => menu.path === route.path)
  }
  return route.path === item.path
}

const routePathForMenu = (item: PortalMenuItem): string => item.path

const preloadPath = (path: string): Promise<void> => {
  const existing = routePreloads.get(path)
  if (existing) return existing
  const loaders = router.resolve(path).matched.flatMap((record) => Object.values(record.components || {}))
    .filter((component): component is () => Promise<unknown> => typeof component === 'function')
  const preload = Promise.all(loaders.map((loader) => Promise.resolve(loader()))).then(() => undefined).catch(() => {
    routePreloads.delete(path)
  })
  routePreloads.set(path, preload)
  return preload
}
const preloadMenuRoute = (item: PortalMenuItem): void => { void preloadPath(routePathForMenu(item)) }
const primaryTarget = (item: PortalMenuItem): PortalMenuItem =>
  item.id === 'settings' ? systemMenus.value[0] || item : item
const preloadPrimaryMenuRoute = (item: PortalMenuItem): void => preloadMenuRoute(primaryTarget(item))
const deferRoutePreload = (callback: () => void): number => {
  const requestIdle = window.requestIdleCallback
  if (typeof requestIdle === 'function') return requestIdle(callback, { timeout: 1_200 })
  return window.setTimeout(callback, 300)
}
const cancelRoutePreload = (handle: number): void => {
  const cancelIdle = window.cancelIdleCallback
  if (typeof cancelIdle === 'function') {
    cancelIdle(handle)
    return
  }
  window.clearTimeout(handle)
}
const isPreloadablePath = (path: string): boolean =>
  Boolean(path) && path !== route.path && path !== '/workspace' && !path.startsWith('/workspace/')
const collectSectionPreloadPaths = (): string[] => {
  const items = [
    ...primaryMenus.value.map(primaryTarget),
    ...(resolvedSection.value === 'assets'
      ? [
          assetRootMenu.value,
          ...assetMenus.value,
          ...assetMenus.value.flatMap((item) => assetChildren(item.id))
        ]
      : []),
    ...(resolvedSection.value === 'system' ? systemMenus.value : [])
  ].filter((item): item is PortalMenuItem => Boolean(item))
  return Array.from(new Set(items.map(routePathForMenu).filter(isPreloadablePath)))
}
const scheduleMenuRoutePreloads = (): void => {
  if (menuPreloadHandle !== null) {
    cancelRoutePreload(menuPreloadHandle)
    menuPreloadHandle = null
  }
  if (!ready.value) return
  const paths = collectSectionPreloadPaths().slice(0, 12)
  if (!paths.length) return
  menuPreloadHandle = deferRoutePreload(() => {
    menuPreloadHandle = null
    paths.forEach((path) => { void preloadPath(path) })
  })
}
const rememberSubnavScroll = (force = false): void => {
  if (subnavScrollState.navigationPending && !force) return
  if (assetSubnav.value) subnavScrollState.asset = assetSubnav.value.scrollTop
  if (systemSubnav.value) subnavScrollState.system = systemSubnav.value.scrollTop
}
const handleSubnavScroll = (): void => rememberSubnavScroll()

const restoreSubnavScroll = async (): Promise<void> => {
  await nextTick()
  if (assetSubnav.value) assetSubnav.value.scrollTop = subnavScrollState.asset
  if (systemSubnav.value) systemSubnav.value.scrollTop = subnavScrollState.system
}

const navigate = (item: PortalMenuItem): void => {
  const target = routePathForMenu(item)
  if (target === route.path) return
  rememberSubnavScroll(true)
  subnavScrollState.navigationPending = true
  void preloadPath(target)
  void router.push(target).finally(async () => {
    await restoreSubnavScroll()
    subnavScrollState.navigationPending = false
  })
}

const navigatePrimary = (item: PortalMenuItem): void => {
  if (primaryActive(item)) return
  navigate(primaryTarget(item))
}

const openApprovalNotifications = (): void => {
  approvalNotificationOpen.value = true
  void loadApprovals()
}

const openNotifications = (): void => {
  if (isEmployeeTerminal.value) {
    void loadStocktakeBusiness(true)
    void router.push('/assets/stocktake')
    return
  }
  openApprovalNotifications()
}

const openApprovalRequest = (item: ApprovalRecord): void => {
  void router.push({ path: '/requests', query: { request: item.id } }).finally(() => {
    approvalNotificationOpen.value = false
  })
}

const refreshApprovalNotifications = async (): Promise<void> => {
  if (!layoutActive.value || !canReviewApprovals.value
    || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  await loadApprovals()
  if (!approvalNotificationBaselineReady) {
    pendingApprovals.value.forEach((item) => knownPendingApprovalIds.add(item.id))
    approvalNotificationBaselineReady = true
  }
}

const stopApprovalRefresh = (): void => {
  if (!approvalRefreshTimer) return
  clearInterval(approvalRefreshTimer)
  approvalRefreshTimer = null
}

const startApprovalRefresh = (): void => {
  stopApprovalRefresh()
  if (!canReviewApprovals.value) return
  void refreshApprovalNotifications()
  approvalRefreshTimer = setInterval(() => { void refreshApprovalNotifications() }, notificationRefreshIntervalMs)
}

const refreshStocktakeNotifications = async (): Promise<void> => {
  if (!layoutActive.value || !canViewEmployeeStocktakes.value
    || (typeof document !== 'undefined' && document.visibilityState === 'hidden')) return
  await loadStocktakeBusiness(true)
  if (!stocktakeNotificationBaselineReady) {
    pendingEmployeeStocktakes.value.forEach((item) => knownPendingStocktakeIds.add(item.id))
    stocktakeNotificationBaselineReady = true
  }
}

const stopStocktakeRefresh = (): void => {
  if (!stocktakeRefreshTimer) return
  clearInterval(stocktakeRefreshTimer)
  stocktakeRefreshTimer = null
}

const startStocktakeRefresh = (): void => {
  stopStocktakeRefresh()
  if (!canViewEmployeeStocktakes.value) return
  void refreshStocktakeNotifications()
  stocktakeRefreshTimer = setInterval(() => { void refreshStocktakeNotifications() }, notificationRefreshIntervalMs)
}

const refreshNotificationsWhenVisible = (): void => {
  if (typeof document === 'undefined' || document.visibilityState !== 'visible') return
  void refreshApprovalNotifications()
  void refreshStocktakeNotifications()
}

const logout = (): void => { void window.__ASSET_PORTAL_ECP_CONTEXT__?.logout() }
const handleAccountCommand = (command: string | number | object): void => {
  if (command === 'logout') logout()
  if (command === 'management' || command === 'employee') switchTerminal(command)
}
const switchTerminal = (mode: PortalTerminalMode): void => {
  if (!setTerminalMode(mode)) return
  // A terminal switch must also leave employee-only routes. Otherwise a cached
  // signature page remains visible after returning to the management terminal.
  if (route.path !== '/') void router.replace('/')
}
const reload = (): void => window.location.reload()
const avatarText = computed(() => String(user.value?.name || user.value?.account || '用').trim().slice(0, 1))
const syncActiveLayout = (): void => {
  document.body.classList.remove('auth-view', 'has-secondary-nav', 'self-service-view')
  document.body.classList.add('standard-vue-route')
  document.body.classList.toggle('employee-terminal-view', ready.value && isEmployeeTerminal.value)
  document.title = '资产管理'
  void restoreSubnavScroll()
}

// Navigation groups follow menu ownership, not path prefixes: ECP menus can
// contain duplicated or broad paths that made unrelated modules expand the
// settings group.
const activeAssetMenuItem = computed<PortalMenuItem | null>(() => {
  const exact = menuItems.value.filter((item) => item.path === route.path)
  // ECP menus can duplicate a page under a settings group. The item under the
  // asset root is authoritative; otherwise an unrelated duplicate decides the
  // navigation state.
  return exact.find((item) => !item.parentId)
    || exact.find((item) => item.parentId === 'assets')
    || exact[0] || null
})

const activeAssetGroupId = computed<string>(() => {
  const active = activeAssetMenuItem.value
  if (!active) return ''
  if (assetMenus.value.some((item) => item.id === active.id && assetChildren(item.id).length)) return active.id
  const parent = assetMenus.value.find((item) => item.id === active.parentId)
  return parent && assetChildren(parent.id).length ? parent.id : ''
})

const hasActiveAssetChild = (item: PortalMenuItem): boolean =>
  activeAssetGroupId.value === item.id

const toggleAssetGroup = (id: string): void => {
  const next = new Set(openAssetGroups.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  openAssetGroups.value = next
}

const sameGroupSet = (left: Set<string>, right: Set<string>): boolean =>
  left.size === right.size && [...left].every((id) => right.has(id))

const syncOpenAssetGroups = (): void => {
  // A group belongs to exactly one module. Leaving that module closes it,
  // even when the user opened it manually, so state never leaks across pages.
  const next = new Set<string>()
  if (activeAssetGroupId.value) next.add(activeAssetGroupId.value)
  if (!sameGroupSet(next, openAssetGroups.value)) openAssetGroups.value = next
}

watch([() => route.path, assetMenus], syncOpenAssetGroups, { immediate: true })

watch([() => route.path, openAssetGroups], () => { void restoreSubnavScroll() }, { flush: 'post' })

watch([ready, resolvedSection, primaryMenus, assetMenus, systemMenus, () => route.path], () => {
  scheduleMenuRoutePreloads()
}, { flush: 'post', immediate: true })

watch([ready, isEmployeeTerminal, () => route.path], ([sessionReady, employee, path]) => {
  if (sessionReady && employee && !employeePortalPaths.has(path)) void router.replace('/')
}, { immediate: true })

watch(
  [() => pendingApprovals.value.map((item) => item.id).join('|'), canReviewApprovals],
  () => {
    if (!approvalNotificationBaselineReady || !layoutActive.value || !canReviewApprovals.value) return
    const newItems = pendingApprovals.value.filter((item) => !knownPendingApprovalIds.has(item.id))
    if (!newItems.length) return
    newItems.forEach((item) => knownPendingApprovalIds.add(item.id))
    ElNotification({
      title: '新增审批待办',
      message: newItems.length === 1
        ? `${newItems[0].applicant}提交了${newItems[0].type}申请`
        : `新增 ${newItems.length} 条审批申请，请及时处理`,
      type: 'info',
      position: 'bottom-left',
      duration: 5_000,
      onClick: () => { approvalNotificationOpen.value = true }
    })
  }
)

watch(
  [() => pendingEmployeeStocktakes.value.map((item) => item.id).join('|'), canViewEmployeeStocktakes],
  () => {
    if (!stocktakeNotificationBaselineReady || !layoutActive.value || !canViewEmployeeStocktakes.value) return
    const newItems = pendingEmployeeStocktakes.value.filter((item) => !knownPendingStocktakeIds.has(item.id))
    if (!newItems.length) return
    newItems.forEach((item) => knownPendingStocktakeIds.add(item.id))
    ElNotification({
      title: '新增盘点待办',
      message: newItems.length === 1
        ? `请完成“${newItems[0].name || '未命名盘点任务'}”`
        : `新增 ${newItems.length} 条盘点待办，请及时处理`,
      type: 'info',
      position: 'bottom-left',
      duration: 5_000,
      onClick: () => { void router.push('/assets/stocktake') }
    })
  }
)

watch(canReviewApprovals, () => {
  if (layoutActive.value) startApprovalRefresh()
  if (!canReviewApprovals.value) approvalNotificationOpen.value = false
})

watch(canViewEmployeeStocktakes, () => {
  if (layoutActive.value) startStocktakeRefresh()
})

onMounted(() => {
  syncActiveLayout()
  startApprovalRefresh()
  startStocktakeRefresh()
  document.addEventListener('visibilitychange', refreshNotificationsWhenVisible)
})

onActivated(() => {
  layoutActive.value = true
  syncActiveLayout()
  syncOpenAssetGroups()
  startApprovalRefresh()
  startStocktakeRefresh()
})
onDeactivated(() => {
  layoutActive.value = false
  stopApprovalRefresh()
  stopStocktakeRefresh()
  approvalNotificationOpen.value = false
  systemManualOpen.value = false
  document.body.classList.remove('standard-vue-route', 'employee-terminal-view')
})

watch([ready, isEmployeeTerminal], ([sessionReady, employee]) => {
  if (layoutActive.value) document.body.classList.toggle('employee-terminal-view', sessionReady && employee)
})

onBeforeUnmount(() => { if (layoutActive.value) rememberSubnavScroll() })

onUnmounted(() => {
  stopApprovalRefresh()
  stopStocktakeRefresh()
  document.removeEventListener('visibilitychange', refreshNotificationsWhenVisible)
  if (menuPreloadHandle !== null) {
    cancelRoutePreload(menuPreloadHandle)
    menuPreloadHandle = null
  }
  if (!layoutActive.value) return
  document.body.classList.remove('standard-vue-route')
  document.body.classList.remove('employee-terminal-view')
})
</script>

<template>
  <div v-if="errorMessage" class="standard-route-state">
    <el-result icon="error" title="页面加载失败" :sub-title="errorMessage">
      <template #extra><el-button type="primary" @click="reload">重新加载</el-button></template>
    </el-result>
  </div>
  <div v-else-if="loading || !ready" class="standard-route-state" aria-busy="true">
    <el-skeleton :rows="8" animated />
  </div>
  <div v-else class="app-shell standard-portal-shell" :class="`standard-section-${resolvedSection}`">
    <aside class="sidebar">
      <div class="sidebar-account-host">
        <el-dropdown trigger="click" @command="handleAccountCommand">
          <button class="standard-account-entry" type="button" :title="user?.name || '账号管理'" :aria-label="user?.name || '账号管理'">
            <el-avatar :size="42" :src="user?.avatar">{{ avatarText }}</el-avatar>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item disabled>{{ user?.name }} · {{ user?.roleName }}</el-dropdown-item>
              <el-dropdown-item v-if="canSwitchTerminal" :command="isEmployeeTerminal ? 'management' : 'employee'">{{ isEmployeeTerminal ? '切换管理端' : '切换员工端' }}</el-dropdown-item>
              <el-dropdown-item divided command="logout">退出登录</el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>

      <nav class="nav" aria-label="主导航">
        <div class="nav-content"><div class="nav-section">
          <div v-for="item in primaryMenus" :key="item.id" class="nav-group" :class="{ 'has-children': item.id === 'assets' }">
            <button class="nav-item" :class="{ active: primaryActive(item) }" type="button"
              :title="item.id === 'requests' ? (isEmployeeTerminal ? '申请' : '审批') : item.title"
              :aria-current="primaryActive(item) ? 'page' : undefined" :disabled="primaryActive(item)"
              @pointerenter="preloadPrimaryMenuRoute(item)" @focus="preloadPrimaryMenuRoute(item)" @click="navigatePrimary(item)">
              <span class="nav-icon"><PortalNavIcon :kind="item.id" /></span>
              <span class="nav-label">{{ item.id === 'requests' ? (isEmployeeTerminal ? '申请' : '审批') : item.title }}</span>
            </button>
          </div>
        </div></div>
      </nav>

      <div class="sidebar-tools">
        <el-tooltip v-if="canReviewApprovals" content="审批消息" placement="right">
          <button
            class="sidebar-tool sidebar-notification-tool"
            type="button"
            :aria-label="notificationLabel"
            @click="openNotifications"
          >
            <span class="sidebar-tool-icon"><el-icon><Bell /></el-icon></span>
            <span v-if="pendingNotificationCount" class="sidebar-notification-badge" aria-hidden="true">
              {{ pendingNotificationCount > 99 ? '99+' : pendingNotificationCount }}
            </span>
          </button>
        </el-tooltip>
        <el-tooltip content="系统使用说明" placement="right">
          <button class="sidebar-tool" type="button" aria-label="系统使用说明" @click="systemManualOpen = true">
            <span class="sidebar-tool-icon"><el-icon><QuestionFilled /></el-icon></span>
          </button>
        </el-tooltip>
      </div>
    </aside>

    <main class="workspace">
      <section class="page">
        <section v-if="resolvedSection === 'system'" class="system-page">
          <aside class="system-menu-shell">
            <div ref="systemSubnav" class="asset-subnav system-menu" @scroll="handleSubnavScroll">
              <div class="asset-subnav-heading"><span class="asset-subnav-accent" aria-hidden="true"></span><h2>系统</h2></div>
              <div class="asset-subnav-rule" aria-hidden="true"></div>
              <div class="asset-subnav-list">
                <button v-for="item in systemMenus" :key="item.id" class="asset-subnav-item"
                  :class="{ active: route.path === routePathForMenu(item) }" type="button"
                  :aria-current="route.path === routePathForMenu(item) ? 'page' : undefined" @pointerenter="preloadMenuRoute(item)" @focus="preloadMenuRoute(item)" @click="navigate(item)">
                  <span class="asset-subnav-dot" aria-hidden="true"></span>
                  <span class="asset-subnav-label">{{ item.id === 'authz.workspace' ? '成员授权' : item.title }}</span>
                </button>
              </div>
            </div>
          </aside>
          <div class="system-content standard-system-content"><slot /></div>
        </section>

        <section v-else-if="resolvedSection === 'assets'" class="system-page standard-assets-page">
          <aside class="system-menu-shell">
            <div ref="assetSubnav" class="asset-subnav" @scroll="handleSubnavScroll">
              <div class="asset-subnav-heading"><span class="asset-subnav-accent" aria-hidden="true"></span><h2>资产</h2></div>
              <div class="asset-subnav-rule" aria-hidden="true"></div>
              <div class="asset-subnav-list">
                <button v-if="assetRootMenu" class="asset-subnav-item" :class="{ active: route.path === assetRootMenu.path }" type="button" @pointerenter="preloadMenuRoute(assetRootMenu)" @focus="preloadMenuRoute(assetRootMenu)" @click="navigate(assetRootMenu)">
                  <span class="asset-subnav-dot" aria-hidden="true"></span><span class="asset-subnav-label">资产列表</span>
                </button>
                <template v-for="item in assetMenus" :key="item.id">
                  <div v-if="assetChildren(item.id).length" class="asset-subnav-group" :class="{ open: openAssetGroups.has(item.id) }">
                    <button class="asset-subnav-item asset-subnav-parent" :class="{ active: route.path === item.path || hasActiveAssetChild(item) }"
                      type="button" :aria-expanded="openAssetGroups.has(item.id)" @pointerenter="preloadMenuRoute(item)" @focus="preloadMenuRoute(item)" @click="toggleAssetGroup(item.id)">
                      <span class="asset-subnav-dot" aria-hidden="true"></span><span class="asset-subnav-label">{{ assetMenuTitle(item) }}</span>
                      <span class="asset-subnav-caret" aria-hidden="true"></span>
                    </button>
                    <div class="asset-subnav-children" :aria-hidden="!openAssetGroups.has(item.id)" :inert="!openAssetGroups.has(item.id)">
                      <div class="asset-subnav-children-inner">
                        <button v-for="child in assetChildren(item.id)" :key="child.id" class="asset-subnav-child"
                          :class="{ active: route.path === child.path }" type="button" @pointerenter="preloadMenuRoute(child)" @focus="preloadMenuRoute(child)" @click="navigate(child)">{{ child.title }}</button>
                      </div>
                    </div>
                  </div>
                  <button v-else class="asset-subnav-item" :class="{ active: route.path === item.path }" type="button" @pointerenter="preloadMenuRoute(item)" @focus="preloadMenuRoute(item)" @click="navigate(item)">
                    <span class="asset-subnav-dot" aria-hidden="true"></span><span class="asset-subnav-label">{{ assetMenuTitle(item) }}</span>
                  </button>
                </template>
              </div>
            </div>
          </aside>
          <div class="system-content standard-system-content"><slot /></div>
        </section>

        <template v-else><slot /></template>
      </section>
    </main>

    <ApprovalNotificationDialog
      v-if="canReviewApprovals"
      v-model="approvalNotificationOpen"
      :items="pendingApprovals"
      @select="openApprovalRequest"
    />
    <SystemManualDialog v-model="systemManualOpen" />
  </div>
</template>
