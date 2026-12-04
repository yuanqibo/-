import { createApp } from 'vue'
import {
  ElAlert,
  ElAutocomplete,
  ElAvatar,
  ElButton,
  ElCheckbox,
  ElCheckboxGroup,
  ElConfigProvider,
  ElDatePicker,
  ElDescriptions,
  ElDescriptionsItem,
  ElDialog,
  ElDrawer,
  ElDropdown,
  ElDropdownItem,
  ElDropdownMenu,
  ElEmpty,
  ElForm,
  ElFormItem,
  ElIcon,
  ElInput,
  ElInputNumber,
  ElLoading,
  ElOption,
  ElPagination,
  ElPopover,
  ElProgress,
  ElRadio,
  ElRadioButton,
  ElRadioGroup,
  ElResult,
  ElSelect,
  ElSkeleton,
  ElSwitch,
  ElTabPane,
  ElTable,
  ElTableColumn,
  ElTabs,
  ElTag,
  ElTimeline,
  ElTimelineItem,
  ElTooltip,
  ElTree,
  ElTreeSelect
} from 'element-plus'
import 'element-plus/dist/index.css'
import './styles/app.css'
import './styles/portal.css'
import App from './App.vue'
import { router } from './router'
import { resizableColumns } from './shared/directives/resizable-columns'

const app = createApp(App)
app.directive('resizable-columns', resizableColumns)

// Keep every select menu below its trigger so opening it never covers the parent field.
const selectProps = (ElSelect as unknown as { props: Record<string, { default?: unknown }> }).props
selectProps.placement.default = 'bottom-start'
selectProps.fallbackPlacements.default = []
selectProps.fitInputWidth.default = true
selectProps.offset.default = 6
selectProps.showArrow.default = false
selectProps.popperClass.default = 'portal-downward-select-popper'
selectProps.popperOptions.default = () => ({
  modifiers: [
    { name: 'flip', enabled: false },
    { name: 'preventOverflow', options: { mainAxis: true, altAxis: false, tether: false } }
  ]
})

const fitSelectMenuToViewport = (select: Element, combobox: Element): void => {
  requestAnimationFrame(() => requestAnimationFrame(() => {
    const listboxId = combobox.getAttribute('aria-controls')
    const popper = listboxId ? document.getElementById(listboxId)?.closest<HTMLElement>('.el-popper') : null
    if (!popper) return
    const selectRect = select.getBoundingClientRect()
    const menu = popper.querySelector<HTMLElement>('.el-select-dropdown__wrap')
    const popperRect = popper.getBoundingClientRect()
    const menuRect = menu?.getBoundingClientRect()
    const popperChrome = menuRect ? Math.max(0, popperRect.height - menuRect.height) : 0
    const availableHeight = select.classList.contains('asset-page-size-select')
      ? selectRect.top - 18
      : window.innerHeight - popperRect.top - popperChrome - 8
    popper.style.setProperty('--portal-select-max-height', `${Math.min(240, Math.max(34, availableHeight))}px`)
  }))
}

const closeExpandedSelectOnSecondClick = (event: MouseEvent): void => {
  const target = event.target instanceof Element ? event.target : null
  if (target?.closest('.el-select__clear')) return
  const select = target?.closest('.el-select')
  const combobox = select?.querySelector<HTMLElement>('[role="combobox"]')
  if (!select || !combobox) return
  if (combobox.getAttribute('aria-expanded') !== 'true') {
    fitSelectMenuToViewport(select, combobox)
    return
  }
  event.preventDefault()
  event.stopImmediatePropagation()
  combobox.dispatchEvent(new KeyboardEvent('keydown', {
    key: 'Escape',
    code: 'Escape',
    bubbles: true,
    cancelable: true
  }))
}

const elementComponents = [
  ElAlert, ElAutocomplete, ElAvatar, ElButton, ElCheckbox, ElCheckboxGroup, ElConfigProvider,
  ElDatePicker, ElDescriptions, ElDescriptionsItem, ElDialog, ElDrawer, ElDropdown, ElDropdownItem,
  ElDropdownMenu, ElEmpty, ElForm, ElFormItem, ElIcon, ElInput, ElInputNumber, ElOption, ElPagination,
  ElPopover, ElProgress, ElRadio, ElRadioButton, ElRadioGroup, ElResult, ElSelect, ElSkeleton, ElSwitch, ElTabPane, ElTable, ElTableColumn,
  ElTabs, ElTag, ElTimeline, ElTimelineItem, ElTooltip, ElTree, ElTreeSelect
]

const bootstrap = (): void => {
  document.addEventListener('click', closeExpandedSelectOnSecondClick, true)
  elementComponents.forEach((component) => app.use(component))
  app.use(ElLoading)
  app.use(router)
  app.mount('#app')

  // An embedded WebView keeps the JavaScript it loaded until the page is
  // recreated. After a deployment that means the operator can still see an old
  // build for days and report the same bug as "fixed then broken again". Check
  // the served entry chunk when the page becomes visible and reload once when a
  // new build is available. Never interrupt an open form or signature.
  const currentEntry = document.querySelector<HTMLScriptElement>('script[type="module"][src]')?.getAttribute('src') || ''
  const reloadMarker = 'asset-portal:reloaded-build'
  const hasOpenWork = (): boolean => Boolean(document.querySelector(
    '.el-overlay, .mobile-self-service-page, .manager-mobile-backdrop, .employee-signature-page'))
  const checkForNewBuild = async (): Promise<void> => {
    if (!currentEntry || document.visibilityState === 'hidden' || hasOpenWork()) return
    try {
      const response = await fetch('/', { cache: 'no-store' })
      if (!response.ok) return
      const html = await response.text()
      const entry = html.match(/<script[^>]+type="module"[^>]+src="([^"]+)"/i)?.[1] || ''
      if (!entry || entry === currentEntry) return
      if (window.sessionStorage.getItem(reloadMarker) === entry) return
      window.sessionStorage.setItem(reloadMarker, entry)
      window.location.reload()
    } catch {
      // Version probing is best-effort; the active page keeps working offline.
    }
  }
  window.addEventListener('focus', () => { void checkForNewBuild() })
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') void checkForNewBuild()
  })
  window.setTimeout(() => { void checkForNewBuild() }, 15_000)
  window.setInterval(() => { void checkForNewBuild() }, 5 * 60_000)

  // Keep the ECP SDK out of the initial module graph. Its optional workspace
  // dependency is large and can take far longer than an embedded WebView's
  // startup watchdog allows. The mounted shell remains responsive meanwhile.
  void import('./ecp')
    .then(async (module) => {
      try {
        await module.configureEcp(router)
        module.installPortalRoutes(router)
        const current = `${window.location.pathname}${window.location.search}${window.location.hash}`
        await router.replace(current || '/')
      } catch (error) {
        // The portal shell is already mounted. Reject the readiness gate so the
        // mobile auth screen can show an actionable ECP login button instead of
        // an endless "authenticating" state when ECP setup fails.
        module.failEcpReady(error)
        throw error
      }
    })
    .catch((error) => {
      console.error('[asset-portal] ECP setup failed', error)
    })
}

bootstrap()
