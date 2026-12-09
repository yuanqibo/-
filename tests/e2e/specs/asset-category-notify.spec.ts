import { test, expect } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test('configures category notification recipients from the category settings page', async ({ page }) => {
  await installApiMocks(page, {
    permissionCodes: ['asset:category_settings:view', 'asset:category_settings:update'],
    categoryNotifyConfig: { version: 1, rules: [] }
  })
  await page.goto('/assets/settings/categories')
  await expect(page.getByRole('button', { name: '飞书提醒设置', exact: true })).toBeVisible()
  await page.screenshot({ path: '/tmp/category-notify-page.png' })

  await page.getByRole('button', { name: '飞书提醒设置', exact: true }).click()
  const drawer = page.locator('.category-notify-drawer')
  await expect(drawer.getByText('飞书提醒', { exact: true })).toBeVisible()
  await expect(drawer.getByText('还没有分类提醒规则')).toBeVisible()
  await page.screenshot({ path: '/tmp/category-notify-empty.png' })

  await drawer.getByRole('button', { name: '＋ 新增规则', exact: true }).click()
  const editor = page.locator('.cn-notify-editor')
  await expect(editor).toBeVisible()
  await editor.locator('.el-select').first().click()
  await page.locator('.el-select-dropdown:visible .el-tree-node__content', { hasText: 'IT设备' }).first().locator('.el-checkbox').click()
  await page.locator('.el-select-dropdown:visible .el-tree-node__content', { hasText: '行政资产' }).first().locator('.el-checkbox').click()
  await page.keyboard.press('Escape')
  await editor.locator('.el-select').nth(1).click()
  await page.keyboard.type('员工2')
  await page.locator('.el-select-dropdown:visible .el-select-dropdown__item', { hasText: '员工2' }).first().click()
  await expect(editor.locator('.el-select').nth(1).locator('.el-tag')).toHaveCount(1)
  await page.keyboard.type('张三')
  await expect(page.locator('.el-select-dropdown:visible .el-select-dropdown__item', { hasText: '张三' }).first()).toBeVisible()
  await page.locator('.el-select-dropdown:visible .el-select-dropdown__item', { hasText: '张三' }).first().click()
  await expect(editor.locator('.el-select').nth(1).locator('.el-tag')).toHaveCount(2)
  await page.keyboard.press('Escape')
  await page.screenshot({ path: '/tmp/category-notify-editor.png' })
  await editor.getByRole('button', { name: '保存', exact: true }).click()

  await expect(drawer).toContainText('IT设备')
  await expect(drawer).toContainText('行政资产')
  await expect(drawer).toContainText('员工2')
  await expect(drawer).toContainText('张三')
  await expect(drawer.locator('.el-table__header')).toContainText('子分类继承')
  await expect(drawer.locator('.el-table__header')).toContainText('操作')
  await expect(drawer.locator('.el-table__body')).toContainText('继承')
  await page.screenshot({ path: '/tmp/category-notify-table.png' })
  await drawer.getByRole('button', { name: '保存配置', exact: true }).click()
  await expect(page.getByText('提醒接收人已保存')).toBeVisible()

  await page.getByRole('button', { name: '飞书提醒设置', exact: true }).click()
  await expect(page.locator('.category-notify-drawer')).toContainText('IT设备')
  await expect(page.locator('.category-notify-drawer')).toContainText('行政资产')
  await expect(page.locator('.category-notify-drawer')).toContainText('员工2')
  await expect(page.locator('.category-notify-drawer')).toContainText('张三')
})
