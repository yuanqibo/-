import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test.describe('操作日志', () => {
  test('管理端菜单可见并展示日志记录', async ({ page, isMobile }) => {
    test.skip(Boolean(isMobile), '操作日志页面在桌面项目执行')
    await installApiMocks(page)
    await page.goto('/system/audit-logs')
    await expect(page.locator('.standard-portal-shell')).toBeVisible()
    await expect(page.locator('.audit-log-title')).toHaveText('操作日志')
    await expect(page.locator('.asset-subnav').getByRole('button', { name: '操作日志' })).toBeVisible()
    await expect(page.locator('.audit-stat')).toHaveCount(3)
    await expect(page.locator('.audit-operator').filter({ hasText: '测试管理员' })).toBeVisible()
    await expect(page.locator('.el-table__body').getByText('领用', { exact: true })).toBeVisible()
    await expect(page.locator('.el-table__body').getByText('资产 · ThinkPad E14（AST-001）', { exact: true })).toBeVisible()
    await expect(page.locator('.el-table__body').getByText('测试管理员 领用 ThinkPad E14（AST-001）成功', { exact: true })).toBeVisible()
    await expect(page.locator('.el-table__body').getByText('失败 403', { exact: true })).toBeVisible()
    await expect(page.locator('.el-table__body').getByText('审计员 审批申请 REQ-1 失败：无权审批该申请', { exact: true })).toBeVisible()

    const downloadPromise = page.waitForEvent('download')
    await page.getByRole('button', { name: '导出 CSV' }).click()
    const download = await downloadPromise
    expect(download.suggestedFilename()).toBe('audit-logs.csv')
    await expect(page.getByText('操作日志已导出')).toBeVisible()

    await page.getByRole('button', { name: '详情' }).first().click()
    await expect(page.getByText('操作日志详情')).toBeVisible()
    await expect(page.getByText('/api/assets/commands/receive')).toBeVisible()
  })
})
