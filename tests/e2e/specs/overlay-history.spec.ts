import { expect, test } from '@playwright/test'
import { assets, installApiMocks } from '../fixtures/api'

test.describe('桌面弹窗历史返回', () => {
  test('浏览器后退先关闭盘点详情抽屉并留在资产盘点页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/assets/stocktake')
    await expect(page.locator('.stocktake-list-table')).toContainText('季度盘点')

    await page.getByRole('button', { name: '季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await expect(drawer).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())

    await expect(drawer).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.stocktake-list-table')).toBeVisible()
  })

  test('浏览器后退先关闭盘点资产详情弹窗，再关闭外层盘点详情', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    const task = {
      id: 'STK-HISTORY-DETAIL',
      name: '历史层盘点',
      type: 'NORMAL',
      manager: '测试管理员',
      reviewer: '测试管理员',
      progress: '盘点中',
      total: 1,
      checked: 1,
      items: [{
        assetId: 'AST-HISTORY-001',
        assetCode: '010100999',
        name: '历史层盘点电脑',
        category: '电脑',
        owner: '张三',
        location: '杭州公司',
        result: 'FOUND',
        reviewStatus: 'PENDING',
        assetSnapshot: { name: '历史层盘点电脑', location: '杭州公司' }
      }]
    }
    await page.route(url => url.pathname === '/api/business-data', async route => {
      if (route.request().method() !== 'GET') return route.fallback()
      return route.fulfill({
        contentType: 'application/json',
        body: JSON.stringify({ values: { stocktakes: [task], requests: [], consumables: [], repairs: [], contracts: [] }, versions: {} })
      })
    })

    await page.goto('/assets/stocktake')
    await page.getByRole('button', { name: '历史层盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await expect(drawer).toBeVisible()
    await drawer.locator('.stocktake-asset-code-link').click()
    const assetDialog = page.locator('.stocktake-asset-detail-dialog:visible')
    await expect(assetDialog).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())
    await expect(assetDialog).toBeHidden()
    await expect(drawer).toBeVisible()
    expect(page.url()).toBe(url)

    await page.evaluate(() => window.history.back())
    await expect(drawer).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.stocktake-list-table')).toBeVisible()
  })

  test('浏览器后退先关闭流程资产状态调整弹窗并留在资产列表页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')
    const pending = {
      ...assets[0],
      id: 'AST-HISTORY-ADMIN',
      assetCode: '010600101',
      name: '返回关闭弹窗测试电脑',
      status: '领用待签字',
      owner: '待签收人',
      ownerSubject: 'sub-pending'
    }
    await installApiMocks(page, { assets: [pending] })

    await page.goto('/assets')
    await page.getByLabel(`选择${pending.id}`).check()
    await page.locator('.asset-list-actions').getByRole('button', { name: '操作', exact: true }).click()
    await page.locator('.el-dropdown-menu:visible').getByText('状态调整', { exact: true }).click()

    const dialog = page.getByRole('dialog', { name: '流程资产状态调整' })
    await expect(dialog).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())

    await expect(dialog).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.asset-list-page')).toBeVisible()
  })

  test('浏览器后退先关闭资产详情抽屉并留在资产列表页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/assets')
    const table = page.locator('.asset-list-table')
    await expect(table).toContainText('AST-0001')
    await table.locator('button.asset-code-text').first().click()

    const drawer = page.getByRole('dialog', { name: '资产详情' })
    await expect(drawer).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())

    await expect(drawer).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(table).toBeVisible()
  })

  test('浏览器后退先关闭审批详情抽屉并留在审批页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/requests')
    const row = page.locator('.approval-workspace tbody tr').filter({ hasText: 'REQ-001' })
    await row.getByRole('button', { name: 'REQ-001', exact: true }).click()

    const drawer = page.locator('.approval-detail-drawer:visible')
    await expect(drawer).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())

    await expect(drawer).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.approval-workspace')).toBeVisible()
  })

  test('浏览器后退先关闭新增盘点单弹窗并留在盘点页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/assets/stocktake')
    await page.getByRole('button', { name: '新建盘点', exact: true }).click()

    const dialog = page.getByRole('dialog', { name: '新增盘点单' })
    await expect(dialog).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())

    await expect(dialog).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.stocktake-list-table')).toBeVisible()
  })

  test('浏览器后退先关闭审批处理弹窗，再关闭审批详情抽屉', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/requests')
    const row = page.locator('.approval-workspace tbody tr').filter({ hasText: 'REQ-001' })
    await row.getByRole('button', { name: '同意', exact: true }).click()

    const decision = page.getByRole('dialog', { name: '通过审批' })
    const drawer = page.locator('.approval-detail-drawer:visible')
    await expect(decision).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())
    await expect(decision).toBeHidden()
    await expect(drawer).toBeVisible()
    expect(page.url()).toBe(url)

    await page.evaluate(() => window.history.back())
    await expect(drawer).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.approval-workspace')).toBeVisible()
  })

  test('从审批详情打开处理弹窗后仍能提交决定', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端审批详情与处理弹窗')

    const state = await installApiMocks(page)
    await page.goto('/requests')
    const row = page.locator('.approval-workspace tbody tr').filter({ hasText: 'REQ-001' })
    await row.getByRole('button', { name: 'REQ-001', exact: true }).click()

    const drawer = page.locator('.approval-detail-drawer:visible')
    await expect(drawer).toBeVisible()
    await drawer.getByRole('button', { name: '同意', exact: true }).click()

    const decision = page.getByRole('dialog', { name: '通过审批' })
    await expect(decision).toBeVisible()
    await expect(drawer).toBeHidden()

    await decision.getByRole('button', { name: '确认', exact: true }).click()
    await expect.poll(() => state.requests.filter((request) => request.path.endsWith('/decision')).length).toBe(1)
  })

  test('从审批详情打开驳回弹窗后仍能提交决定', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端审批详情与处理弹窗')

    const state = await installApiMocks(page)
    await page.goto('/requests')
    const row = page.locator('.approval-workspace tbody tr').filter({ hasText: 'REQ-001' })
    await row.getByRole('button', { name: 'REQ-001', exact: true }).click()

    const drawer = page.locator('.approval-detail-drawer:visible')
    await expect(drawer).toBeVisible()
    await drawer.getByRole('button', { name: '驳回', exact: true }).click()

    const decision = page.getByRole('dialog', { name: '拒绝审批' })
    await expect(decision).toBeVisible()
    await expect(drawer).toBeHidden()

    await decision.getByRole('button', { name: '确认', exact: true }).click()
    await expect.poll(() => state.requests.filter((request) => request.path.endsWith('/decision')).length).toBe(1)
    expect(state.requests.find((request) => request.path.endsWith('/decision'))?.body).toMatchObject({ decision: 'reject' })
  })

  test('浏览器后退先关闭消息通知弹窗并留在当前页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/')
    const bell = page.getByRole('button', { name: '审批消息，1 条待处理', exact: true })
    await expect(bell).toBeVisible()
    await bell.click()

    const dialog = page.getByRole('dialog', { name: '消息通知' })
    await expect(dialog).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())
    await expect(dialog).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.standard-portal-shell')).toBeVisible()
  })

  test('浏览器后退先关闭命令式确认框并留在当前页', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '桌面端弹窗历史行为')

    await installApiMocks(page)
    await page.goto('/assets/settings/locations')
    const row = page.locator('.location-settings-table tbody tr').filter({ hasText: '杭州仓库' })
    await row.getByRole('button', { name: '删除', exact: true }).click()

    const messageBox = page.locator('.el-message-box')
    await expect(messageBox).toBeVisible()
    const url = page.url()

    await page.evaluate(() => window.history.back())
    await expect(messageBox).toBeHidden()
    expect(page.url()).toBe(url)
    await expect(page.locator('.location-settings-table')).toBeVisible()
  })
})
