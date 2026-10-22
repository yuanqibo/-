import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test('退库不等待履历响应，也不重新读取整套资产目录', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端退库在桌面项目执行')
  // The portal refreshes the catalog when the window regains focus. That
  // background refresh is unrelated to the command under test, so keep the
  // page hidden to make the catalog-read assertion deterministic.
  await page.addInitScript(() => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'hidden' })
  })
  const assigned = {
    id: 'AST-LATENCY', name: '延迟回归电脑', status: '领用', category: 'IT设备', type: '设备',
    owner: '张三', ownerSubject: 'sub-1', department: '研发部', company: '示例公司',
    location: '杭州仓库', custodian: '管理员', brand: '测试品牌', model: 'T14', sn: 'LATENCY-SN',
    price: 5000, purchaseDate: '2026-07-01', lifecycle: []
  }
  const state = await installApiMocks(page, { assets: [assigned] })
  await page.goto('/assets')
  const mainTable = page.locator('.asset-table-shell')
  await expect(mainTable.getByText(assigned.name, { exact: true })).toBeVisible()
  const catalogReads = (): number => state.requests.filter((request) => request.path === '/api/assets'
    && request.method === 'GET').length
  const initialCatalogReads = catalogReads()
  expect(initialCatalogReads).toBeGreaterThan(0)

  let releaseHistory!: () => void
  const delayedHistory = new Promise<void>((resolve) => { releaseHistory = resolve })
  let releaseCommand!: () => void
  const delayedCommand = new Promise<void>((resolve) => { releaseCommand = resolve })
  let historyRequests = 0
  await page.route((url) => url.pathname === '/api/asset-operations', async (route) => {
    historyRequests += 1
    await delayedHistory
    await route.fallback()
  })
  await page.route((url) => url.pathname === '/api/assets/commands/return', async (route) => {
    expect(route.request().postDataJSON()).toMatchObject({ assetIds: [assigned.id] })
    await delayedCommand
    await route.fulfill({ json: {
      items: [{ ...assigned, status: '空闲', owner: '未分配', ownerSubject: '', department: '' }]
    } })
  })

  try {
    await mainTable.getByLabel(`选择${assigned.id}`, { exact: true }).check()
    await page.getByRole('button', { name: '操作', exact: true }).click()
    await page.getByRole('menuitem', { name: '领用退还', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '新增退库单' })
    await dialog.getByLabel(`选择${assigned.id}`, { exact: true }).check()
    await dialog.getByRole('button', { name: '保存并提交', exact: true }).click()

    // The AMS write is deliberately held open. The optimistic state must be
    // visible before the remote request returns.
    await expect(dialog).toBeHidden()
    await expect(mainTable.locator('tbody tr').filter({ hasText: assigned.name })).toContainText('空闲')
    await expect(page.locator('.el-message').filter({ hasText: '退库操作已完成' })).toBeVisible()
    releaseCommand()
    await expect.poll(() => historyRequests).toBe(1)
    expect(catalogReads()).toBe(initialCatalogReads)
    const resumedHistory = page.waitForResponse((response) =>
      new URL(response.url()).pathname === '/api/asset-operations')
    releaseHistory()
    await resumedHistory
  } finally {
    releaseCommand()
    releaseHistory()
  }
})
