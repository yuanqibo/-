import { expect, test, type Locator, type Page } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

const choosePortalSelectOption = async (page: Page, select: Locator, option: string): Promise<void> => {
  await select.first().click()
  const optionLocator = page.getByRole('option', { name: option, exact: true })
  if (await optionLocator.count()) {
    await optionLocator.last().click()
    return
  }
  const treeOption = page.locator('.el-tree-node__content').filter({ hasText: option })
  const clickVisibleTreeNode = async (locator: Locator): Promise<boolean> => {
    const index = await locator.evaluateAll((elements) => elements.findIndex((element) => {
      const rect = element.getBoundingClientRect()
      return rect.width > 0 && rect.height > 0 && getComputedStyle(element).visibility !== 'hidden'
    }))
    if (index < 0) return false
    await locator.nth(index).evaluate((element) => (element as HTMLElement).click())
    return true
  }
  if (await clickVisibleTreeNode(treeOption)) return
  const parentText = page.getByText(/园区|公司/, { exact: false }).first()
  if (await parentText.count()) {
    await parentText.evaluate((element) => (element as HTMLElement).click())
    await expect.poll(() => treeOption.count()).toBeGreaterThan(0)
    await treeOption.last().evaluate((element) => (element as HTMLElement).click())
    return
  }
  await page.getByText(option, { exact: true }).last().click()
}

test('领用不等待写接口返回，提交后立即显示领用记录', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端领用在桌面项目执行')
  await page.addInitScript(() => {
    Object.defineProperty(document, 'visibilityState', { configurable: true, get: () => 'hidden' })
  })
  const available = {
    id: 'AST-RECEIVE-LATENCY', name: '领用延迟回归电脑', status: '空闲', category: 'IT设备', type: '设备',
    owner: '未分配', ownerSubject: '', department: '', company: '示例公司',
    location: '杭州仓库', custodian: '管理员', brand: '测试品牌', model: 'T14', sn: 'RECEIVE-LATENCY-SN',
    price: 5000, purchaseDate: '2026-07-01', lifecycle: []
  }
  await installApiMocks(page, { assets: [available] })
  await page.goto('/assets/receive-return')
  await expect(page.locator('.standard-portal-shell')).toBeVisible()

  let releaseCommand!: () => void
  const delayedCommand = new Promise<void>((resolve) => { releaseCommand = resolve })
  let submittedBody: Record<string, unknown> | null = null
  await page.route((url) => url.pathname === '/api/assets/commands/receive', async (route) => {
    submittedBody = route.request().postDataJSON() as Record<string, unknown>
    await delayedCommand
    await route.fulfill({ json: {
      items: [{ ...available, status: '领用', owner: '张三', ownerSubject: 'sub-1', department: '研发部' }]
    } })
  })

  try {
    await page.getByRole('button', { name: '＋ 新增', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '新增领用单' })
    await dialog.getByRole('button', { name: '选择资产', exact: true }).click()
    const picker = page.getByRole('dialog', { name: '选择领用资产' })
    await picker.locator('tbody tr').filter({ hasText: available.id }).locator('.el-checkbox').click()
    await picker.getByRole('button', { name: '下一步', exact: true }).click()

    const personField = dialog.locator('.el-form-item').filter({ hasText: '领用人' })
    await personField.locator('input').fill('张三')
    await page.locator('.el-autocomplete-suggestion li').filter({ hasText: '张三' }).first().click()
    await choosePortalSelectOption(page, dialog.locator('.asset-catalog-tree-select'), '杭州仓库')
    await dialog.getByLabel(`选择${available.id}`).check()
    await dialog.getByRole('button', { name: '保存并提交', exact: true }).click()

    // The AMS write is deliberately held open. The dialog closes and the new
    // ledger row is visible before the remote request returns.
    await expect(dialog).toBeHidden()
    const submittedRow = page.locator('.receive-return-table tbody tr').filter({ hasText: available.id })
    await expect(submittedRow).toContainText('已完成')
    await expect(submittedRow).toContainText('张三')
    await expect(submittedRow.locator('td').nth(2)).toContainText(/^LY\d{8}[0-9A-F]{10}$/)
    await expect(page.locator('.el-message').filter({ hasText: '领用操作已完成' })).toBeVisible()
    await expect.poll(() => submittedBody).not.toBeNull()
    expect(submittedBody).toMatchObject({
      assetIds: [available.id],
      fields: { receiver: '张三', receiverSubject: 'sub-1', department: '研发部' }
    })
  } finally {
    releaseCommand()
  }
})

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

test('桌面退库写返回后、履历刷新仍未返回时，退库记录不能消失', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端退库在桌面项目执行')
  const assigned = {
    id: 'AST-RETURN-STABLE', name: '退库稳定显示回归电脑', status: '领用', category: 'IT设备', type: '设备',
    owner: '张三', ownerSubject: 'sub-1', department: '研发部', company: '示例公司',
    location: '杭州仓库', custodian: '管理员', brand: '测试品牌', model: 'T15', sn: 'RETURN-STABLE-SN',
    price: 5000, purchaseDate: '2026-07-01', lifecycle: []
  }
  const committed = {
    id: 'TK202612070000000099', type: 'RETURN', assetId: assigned.id, assetName: assigned.name,
    assetCategory: assigned.category, status: '已完成', date: '2026-12-07', createdAt: new Date().toISOString(),
    operator: '测试管理员', party: '张三', company: '示例公司', department: '研发部', location: '杭州仓库'
  }
  await installApiMocks(page, { assets: [assigned], assetOperations: [] })
  await page.goto('/assets/receive-return')
  await page.getByRole('button', { name: '退库', exact: true }).click()

  await page.route((url) => url.pathname === '/api/assets/commands/return', async (route) => {
    await route.fulfill({ json: {
      items: [{ ...assigned, status: '空闲', owner: '未分配', ownerSubject: '', department: '', location: '杭州仓库' }]
    } })
  })

  let releaseHistory!: () => void
  const delayedHistory = new Promise<void>((resolve) => { releaseHistory = resolve })
  let historyRequests = 0
  await page.route((url) => url.pathname === '/api/asset-operations', async (route) => {
    if (route.request().method() !== 'GET') return route.fallback()
    historyRequests += 1
    await delayedHistory
    await route.fulfill({ json: { items: [committed], total: 1, page: 1, size: 500 } })
  })

  try {
    await page.getByRole('button', { name: '＋ 新增', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '新增退库单' })
    await dialog.getByRole('button', { name: '选择资产', exact: true }).click()
    const picker = page.getByRole('dialog', { name: '选择退库资产' })
    await picker.locator('tbody tr').filter({ hasText: assigned.id }).locator('.el-checkbox').click()
    await picker.getByRole('button', { name: '下一步', exact: true }).click()
    const locationField = dialog.locator('.el-form-item').filter({ hasText: '退库后位置' })
    await choosePortalSelectOption(page, locationField.locator('.asset-catalog-tree-select'), '杭州仓库')
    await dialog.getByLabel(`选择${assigned.id}`, { exact: true }).check()

    const commandResponse = page.waitForResponse((response) =>
      new URL(response.url()).pathname === '/api/assets/commands/return')
    await dialog.getByRole('button', { name: '保存并提交', exact: true }).click()
    await commandResponse
    await expect(dialog).toBeHidden()

    // The write has committed, but the ledger read is still deliberately held.
    // The temporary return row must stay on screen during that gap.
    await expect.poll(() => historyRequests).toBeGreaterThan(0)
    const row = page.locator('.receive-return-table tbody tr').filter({ hasText: assigned.id })
    await expect(row).toBeVisible()
    await expect(row).toContainText('已完成')
    await expect(row.locator('td').nth(2)).toContainText(/^TK\d{8}[0-9A-F]{10}$/)

    releaseHistory()
    await expect(row.getByRole('button', { name: committed.id, exact: true })).toBeVisible()
  } finally {
    releaseHistory()
  }
})

test('从资产详情退库后关闭抽屉，不保留退库前的状态快照', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端退库在桌面项目执行')
  const publicAsset = {
    id: 'AST-PUBLIC-RETURN-DETAIL', name: '公共领用退库详情电脑', status: '领用', category: 'IT设备', type: '设备',
    owner: '公共领用', ownerSubject: 'asset:public-area', department: '研发部', company: '示例公司',
    location: '杭州仓库', custodian: '管理员', brand: '测试品牌', model: 'T14', sn: 'PUBLIC-RETURN-DETAIL-SN',
    price: 5000, purchaseDate: '2026-07-01', publicReceive: true, receiveType: '公共领用', lifecycle: []
  }
  await installApiMocks(page, { assets: [publicAsset] })
  await page.route((url) => url.pathname === '/api/assets/commands/return', async (route) => {
    await route.fulfill({ json: {
      items: [{ ...publicAsset, status: '空闲', owner: '未分配', ownerSubject: '', department: '' }]
    } })
  })

  await page.goto('/assets/receive-return')
  await page.getByRole('button', { name: '公共领用', exact: true }).click()
  const row = page.locator('.receive-return-table tbody tr').filter({ hasText: publicAsset.name })
  await expect(row).toBeVisible()
  await row.getByRole('button', { name: '查看', exact: true }).click()
  const detail = page.getByRole('dialog', { name: '资产详情' })
  await expect(detail).toContainText('领用')
  await detail.getByRole('button', { name: '退库', exact: true }).click()

  const dialog = page.getByRole('dialog', { name: '新增退库单' })
  await dialog.getByLabel(`选择${publicAsset.id}`, { exact: true }).check()
  await dialog.getByRole('button', { name: '保存并提交', exact: true }).click()
  await expect(page.locator('.el-message').filter({ hasText: '退库操作已完成' })).toBeVisible()
  await expect(detail).toBeHidden()
  await expect(row).toBeHidden()
})

test('退库后变更行立即移到资产列表顶部，无需刷新', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端资产列表在桌面项目执行')
  const idle = (id: string, name: string) => ({
    id, name, status: '闲置', category: 'IT设备', type: '设备',
    owner: '未分配', ownerSubject: '', department: '', company: '示例公司',
    location: '杭州仓库', custodian: '管理员', brand: '测试品牌', model: 'T14', sn: `${id}-SN`,
    price: 5000, purchaseDate: '2026-07-01', lifecycle: []
  })
  const target = {
    ...idle('AST-RETURN-TOP', '退库置顶回归电脑'),
    status: '领用', owner: '张三', ownerSubject: 'sub-1', department: '研发部', model: 'T16'
  }
  await installApiMocks(page, {
    assets: [idle('AST-LIST-1', '列表第一台'), idle('AST-LIST-2', '列表第二台'), idle('AST-LIST-3', '列表第三台'), target]
  })
  await page.route((url) => url.pathname === '/api/assets/commands/return', async (route) => {
    await route.fulfill({ json: {
      items: [{ ...target, status: '空闲', owner: '未分配', ownerSubject: '', department: '' }]
    } })
  })

  await page.goto('/assets')
  const table = page.locator('.asset-table-shell')
  const rows = table.locator('.asset-list-table tbody tr')
  await expect(rows).toHaveCount(4)
  await expect(rows.nth(3)).toContainText(target.name)

  await table.getByLabel(`选择${target.id}`, { exact: true }).check()
  await page.getByRole('button', { name: '操作', exact: true }).click()
  await page.getByRole('menuitem', { name: '领用退还', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增退库单' })
  await dialog.getByLabel(`选择${target.id}`, { exact: true }).check()
  await dialog.getByRole('button', { name: '保存并提交', exact: true }).click()

  await expect(dialog).toBeHidden()
  await expect(page.locator('.el-message').filter({ hasText: '退库操作已完成' })).toBeVisible()
  // No page reload: the committed row must move to the first visible row.
  await expect(rows.first()).toContainText(target.name)
  await expect(rows.first()).toContainText('空闲')
})
