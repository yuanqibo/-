import { onBeforeUnmount, onMounted, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { useHistoryOverlay } from './useHistoryOverlay'

const MESSAGE_BOX_SELECTOR = '.el-message-box'

const touchesMessageBox = (records: MutationRecord[]): boolean => records.some((record) => (
  [...record.addedNodes, ...record.removedNodes].some((node) => (
    node instanceof Element
    && (node.matches(MESSAGE_BOX_SELECTOR) || Boolean(node.querySelector(MESSAGE_BOX_SELECTOR)))
  ))
))

/**
 * Element Plus message boxes are imperative and do not participate in the
 * component overlay registry. Observe their teleported DOM so Back closes the
 * confirmation instead of navigating away from the page behind it.
 */
export function useMessageBoxHistory(enabled: () => boolean = () => true): void {
  const open = ref(false)
  let observer: MutationObserver | null = null

  const sync = (records?: MutationRecord[]): void => {
    if (records && !touchesMessageBox(records)) return
    open.value = Boolean(document.querySelector(MESSAGE_BOX_SELECTOR))
  }

  useHistoryOverlay({
    key: 'element-message-box',
    enabled,
    isOpen: () => open.value,
    close: () => {
      open.value = false
      ElMessageBox.close()
    }
  })

  onMounted(() => {
    sync()
    observer = new MutationObserver((records) => sync(records))
    observer.observe(document.body, { childList: true, subtree: true })
  })

  onBeforeUnmount(() => {
    observer?.disconnect()
    observer = null
  })
}
