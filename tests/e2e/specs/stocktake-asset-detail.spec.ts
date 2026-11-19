import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

const image = 'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=='

test('盘点资产编码打开资产详情且操作列固定', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '桌面端交互')
  await installApiMocks(page)
  let savedBody: any = null
  const task = {
    id: 'STK-DETAIL', name: '桌面盘点', type: 'NORMAL', manager: '测试管理员', reviewer: '测试管理员',
    progress: '盘点中', total: 1, checked: 1,
    items: [{
      assetId: 'AST-0001', assetCode: '010100624', name: '测试笔记本', category: '笔记本电脑',
      owner: '张三', company: '默认公司', department: '行政管理', location: '杭州公司',
      result: 'FOUND', reviewStatus: 'PENDING', photo: image,
      history: [
        { at: '2026-11-19T14:56:00+08:00', by: '袁其博', action: '审核通过', content: '审核通过' },
        { at: '2026-11-19T14:36:00+08:00', by: '袁其博', action: '取消审核', content: '取消审核' }
      ],
      assetSnapshot: { image, brand: '联想', model: 'ThinkBook 14', sn: 'SN-001', location: '杭州公司' }
    }]
  }
  await page.route(url => url.pathname === '/api/business-data' || url.pathname.startsWith('/api/business-data/stocktakes'), async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/business-data' && request.method() === 'GET') {
      return route.fulfill({
        contentType: 'application/json',
        body: JSON.stringify({ values: { stocktakes: [task], requests: [], consumables: [], repairs: [], contracts: [] }, versions: {} })
      })
    }
    if (path.endsWith('/count') && request.method() === 'POST') {
      savedBody = request.postDataJSON()
      return route.fulfill({ contentType: 'application/json', body: JSON.stringify({ items: [task] }) })
    }
    return route.fallback()
  })

  await page.goto('/assets/stocktake')
  await expect(page.locator('.stocktake-list-table')).toContainText('桌面盘点')
  const listMore = page.locator('.stocktake-list-table .stocktake-row-more')
  await expect(listMore).toBeVisible()
  await expect(page.locator('.stocktake-list-table .stocktake-row-edit')).toBeVisible()
  expect(await page.locator('th[data-column-key="actions"]').evaluate(element => element.getBoundingClientRect().width)).toBeLessThanOrEqual(100)
  await listMore.click()
  await expect(page.getByRole('menuitem', { name: '删除', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '盘点范围', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '下载盘点报告', exact: true })).toBeVisible()
  const downloadPromise = page.waitForEvent('download')
  await page.getByRole('menuitem', { name: '下载盘点报告', exact: true }).click()
  const download = await downloadPromise
  expect(download.suggestedFilename()).toContain('盘点报告')

  await page.keyboard.press('Escape')
  await page.locator('.stocktake-list-table .stocktake-row-edit').click()
  const editDialog = page.getByRole('dialog', { name: '编辑盘点单', exact: true })
  await expect(editDialog).toBeVisible()
  await expect(editDialog.locator('input').first()).toHaveValue('桌面盘点')
  await editDialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(editDialog).toBeHidden()

  await page.getByRole('button', { name: '桌面盘点', exact: true }).click()

  const drawer = page.locator('.stocktake-detail-drawer:visible')
  const codeLink = drawer.locator('.stocktake-asset-code-link')
  await expect(codeLink).toHaveText('010100624')
  await codeLink.click()

  const dialog = page.locator('.stocktake-asset-detail-dialog:visible')
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('使用信息')
  await expect(dialog).toContainText('基本信息')
  await expect(dialog).toContainText('资产图片')
  await expect(dialog.locator('.stocktake-asset-detail-thumb img').first()).toHaveAttribute('src', image)
  await expect(dialog).toContainText('操作记录')
  await expect(dialog).toContainText('【盘点单号】STK-DETAIL')
  await expect(dialog).toContainText('取消审核')
  await expect(dialog.locator('.stocktake-asset-detail-log-footer')).toContainText(/共 \d+ 条/)
  await expect(dialog.locator('.stocktake-asset-detail-section').filter({ hasText: '扩展信息' }).locator('label')).toHaveCount(1)
  await expect(dialog.getByRole('button', { name: '保存', exact: true })).toBeVisible()
  await expect(dialog.locator('.stocktake-asset-detail-form input').first()).toBeVisible()
  const footerVisible = await dialog.locator('.el-dialog__footer').evaluate(element => {
    const rect = element.getBoundingClientRect()
    return rect.bottom <= window.innerHeight + 1 && rect.top >= 0
  })
  expect(footerVisible).toBe(true)

  const sticky = drawer.locator('td.stocktake-actions-sticky')
  expect(await sticky.evaluate(element => getComputedStyle(element).position)).toBe('sticky')
  expect(await drawer.locator('.stocktake-actions-sticky .stocktake-count-action').evaluate(element => getComputedStyle(element).fontWeight)).toBe('400')

  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await drawer.locator('.stocktake-actions-sticky .stocktake-count-action').click()
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText('资产详情')
  const brand = dialog.locator('label').filter({ hasText: '品牌' }).locator('input')
  await brand.fill('戴尔')
  await dialog.getByRole('button', { name: '保存', exact: true }).click()
  await expect(dialog).toBeHidden()
  expect(savedBody?.fields).toMatchObject({ brand: '戴尔' })

  await drawer.locator('.stocktake-actions-sticky .stocktake-more-action').click()
  await expect(page.getByRole('menuitem', { name: '存疑', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '审核', exact: true })).toBeVisible()
})

test('已完成盘点操作列只保留范围、盈亏处理和报告', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '桌面端交互')
  await installApiMocks(page)
  const doneTask = {
    id: 'STK-DONE', name: '已完成盘点', type: 'NORMAL', manager: '测试管理员', reviewer: '测试管理员',
    progress: '待盈亏处理', total: 1, checked: 1, settlementStatus: 'APPLIED',
    items: [{
      assetId: 'AST-0002', assetCode: '010100625', name: '已盘笔记本', category: '笔记本电脑',
      owner: '李四', company: '默认公司', department: '行政管理', location: '杭州公司',
      result: 'LOSS', reviewStatus: 'APPROVED', assetSnapshot: { name: '已盘笔记本' }
    }]
  }
  await page.route(url => url.pathname === '/api/business-data' || url.pathname.startsWith('/api/business-data/stocktakes'), async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path === '/api/business-data' && request.method() === 'GET') {
      return route.fulfill({
        contentType: 'application/json',
        body: JSON.stringify({ values: { stocktakes: [doneTask], requests: [], consumables: [], repairs: [], contracts: [] }, versions: {} })
      })
    }
    return route.fallback()
  })

  await page.goto('/assets/stocktake')
  const row = page.locator('.stocktake-list-table tbody tr').filter({ hasText: '已完成盘点' })
  await expect(row).toContainText('已完成')
  await expect(row.locator('.stocktake-row-edit')).toHaveCount(0)
  await row.locator('.stocktake-row-more').click()
  await expect(page.getByRole('menuitem', { name: '盘点范围', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '盈亏处理', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '下载盘点报告', exact: true })).toBeVisible()
  await expect(page.getByRole('menuitem', { name: '删除', exact: true })).toHaveCount(0)
  await page.getByRole('menuitem', { name: '盈亏处理', exact: true }).click()
  const drawer = page.locator('.stocktake-detail-drawer:visible')
  await expect(drawer).toContainText('已完成盘点')
  await expect(drawer.locator('.stocktake-settlement')).toBeVisible()
})
