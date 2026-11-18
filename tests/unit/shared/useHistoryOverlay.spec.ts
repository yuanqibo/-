import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { releaseAllHistoryOverlays, useHistoryOverlay, useHistoryOverlays } from '../../../src/shared/useHistoryOverlay'

const OverlayHost = defineComponent({
  setup() {
    const open = ref(false)
    const closed = vi.fn(() => { open.value = false })
    useHistoryOverlay({
      key: 'history-overlay-test',
      isOpen: () => open.value,
      close: closed
    })
    return { open, closed }
  },
  template: '<div />'
})

const MultiOverlayHost = defineComponent({
  setup() {
    const first = ref(false)
    const second = ref(false)
    const closeFirst = vi.fn(() => { first.value = false })
    const closeSecond = vi.fn(() => { second.value = false })
    useHistoryOverlays([
      { key: 'first-overlay', isOpen: () => first.value, close: closeFirst },
      { key: 'second-overlay', isOpen: () => second.value, close: closeSecond }
    ])
    return { first, second, closeFirst, closeSecond }
  },
  template: '<div />'
})

const overlayToken = (): string => {
  const state = window.history.state as Record<string, unknown> | null
  return typeof state?.__assetPortalHistoryOverlay === 'string' ? state.__assetPortalHistoryOverlay : ''
}

const installHistoryStack = () => {
  const stack: Array<Record<string, unknown> | null> = [null]
  let index = 0
  vi.spyOn(window.history, 'state', 'get').mockImplementation(() => stack[index])
  vi.spyOn(window.history, 'pushState').mockImplementation((state) => {
    stack.splice(index + 1)
    stack.push(state as Record<string, unknown> | null)
    index += 1
  })
  vi.spyOn(window.history, 'replaceState').mockImplementation((state) => {
    stack[index] = state as Record<string, unknown> | null
  })
  vi.spyOn(window.history, 'back').mockImplementation(() => {
    if (index <= 0) return
    index -= 1
    const state = stack[index]
    window.setTimeout(() => window.dispatchEvent(new PopStateEvent('popstate', { state })), 0)
  })
  return { stack, index: () => index }
}

const settleHistory = async (): Promise<void> => {
  await new Promise((resolve) => window.setTimeout(resolve, 0))
  await new Promise((resolve) => window.setTimeout(resolve, 0))
}

afterEach(() => {
  window.history.replaceState(null, '')
  vi.restoreAllMocks()
})

describe('useHistoryOverlay', () => {
  it('关闭浏览器历史层时关闭弹窗，而不是继续离开当前页', async () => {
    const wrapper = mount(OverlayHost)
    const vm = wrapper.vm as unknown as { open: boolean; closed: ReturnType<typeof vi.fn> }

    vm.open = true
    await nextTick()
    expect(overlayToken()).not.toBe('')

    window.history.replaceState(null, '')
    window.dispatchEvent(new PopStateEvent('popstate', { state: null }))
    await nextTick()

    expect(vm.closed).toHaveBeenCalledTimes(1)
    expect(vm.open).toBe(false)
    expect(overlayToken()).toBe('')
    wrapper.unmount()
  })

  it('弹窗通过界面关闭时回退并回收自己压入的历史层', async () => {
    const wrapper = mount(OverlayHost)
    const vm = wrapper.vm as unknown as { open: boolean; closed: ReturnType<typeof vi.fn> }
    const back = vi.spyOn(window.history, 'back').mockImplementation(() => {
      window.history.replaceState(null, '')
      window.dispatchEvent(new PopStateEvent('popstate', { state: null }))
    })

    vm.open = true
    await nextTick()
    expect(overlayToken()).not.toBe('')

    vm.open = false
    await nextTick()
    await nextTick()

    expect(back).toHaveBeenCalledTimes(1)
    expect(overlayToken()).toBe('')
    expect(vm.closed).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('页面重新加载后清掉无法恢复的旧历史层标记', async () => {
    window.history.replaceState({ __assetPortalHistoryOverlay: 'stale-overlay' }, '')

    const wrapper = mount(OverlayHost)
    await nextTick()

    expect(overlayToken()).toBe('')
    wrapper.unmount()
  })

  it('同一时刻打开多个弹层时只压入一条共享历史记录', async () => {
    const history = installHistoryStack()
    const wrapper = mount(MultiOverlayHost)
    const vm = wrapper.vm as unknown as { first: boolean; second: boolean }

    vm.first = true
    await nextTick()
    expect(history.index()).toBe(1)
    vm.second = true
    await nextTick()

    expect(history.index()).toBe(1)
    expect(overlayToken()).not.toBe('')
    wrapper.unmount()
  })

  it('同时关闭多层弹窗时只回退一次并清理历史层', async () => {
    const history = installHistoryStack()
    const wrapper = mount(MultiOverlayHost)
    const vm = wrapper.vm as unknown as { first: boolean; second: boolean }

    vm.first = true
    await nextTick()
    vm.second = true
    await nextTick()

    vm.first = false
    vm.second = false
    await nextTick()
    await settleHistory()

    expect(history.index()).toBe(0)
    expect(overlayToken()).toBe('')
    wrapper.unmount()
  })

  it('导航前释放共享历史层但不执行后退', async () => {
    const history = installHistoryStack()
    const wrapper = mount(MultiOverlayHost)
    const vm = wrapper.vm as unknown as { first: boolean; second: boolean }

    vm.first = true
    await nextTick()
    vm.second = true
    await nextTick()

    releaseAllHistoryOverlays()
    expect(history.index()).toBe(1)
    expect(overlayToken()).toBe('')

    vm.first = false
    vm.second = false
    await nextTick()
    await settleHistory()
    expect(history.index()).toBe(1)
    wrapper.unmount()
  })

  it('浏览器后退逐层关闭共享弹层并保留剩余弹层的历史保护', async () => {
    const history = installHistoryStack()
    const wrapper = mount(MultiOverlayHost)
    const vm = wrapper.vm as unknown as { first: boolean; second: boolean }

    vm.first = true
    await nextTick()
    vm.second = true
    await nextTick()

    window.history.back()
    await settleHistory()
    expect(vm.second).toBe(false)
    expect(vm.first).toBe(true)
    expect(history.index()).toBe(1)

    window.history.back()
    await settleHistory()
    expect(vm.first).toBe(false)
    expect(history.index()).toBe(0)
    expect(overlayToken()).toBe('')
    wrapper.unmount()
  })
})
