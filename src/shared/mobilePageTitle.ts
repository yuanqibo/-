import { onBeforeUnmount, watch, type Ref } from 'vue'

const DEFAULT_TITLE = '资产管理'
type FeishuTitleHost = Window & {
  tt?: { setNavigationBarTitle?: (options: { title: string }) => unknown }
  h5sdk?: { ready?: (callback: () => void) => unknown }
}

const applyFeishuTitle = (host: FeishuTitleHost, title: string): void => {
  try {
    host.tt?.setNavigationBarTitle?.({ title })
  } catch {
    // Plain browsers do not expose the Feishu navigation API.
  }
}

export const setMobilePageTitle = (title: string): void => {
  if (typeof document === 'undefined') return
  const next = title.trim() || DEFAULT_TITLE
  if (document.title !== next) document.title = next
  if (typeof window === 'undefined') return
  const host = window as FeishuTitleHost
  applyFeishuTitle(host, next)
  try {
    host.h5sdk?.ready?.(() => applyFeishuTitle(host, next))
  } catch {
    // The direct bridge call above already covered hosts without a ready hook.
  }
}

export const useMobilePageTitle = (title: Ref<string>): void => {
  let applied = ''
  watch(title, (value) => {
    applied = value.trim() || DEFAULT_TITLE
    setMobilePageTitle(applied)
  }, { immediate: true })
  onBeforeUnmount(() => {
    if (typeof document !== 'undefined' && document.title === applied) setMobilePageTitle(DEFAULT_TITLE)
  })
}
