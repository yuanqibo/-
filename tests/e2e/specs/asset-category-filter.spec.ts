import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test('分类树点击后右侧表格按节点过滤', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '桌面分类设置页')
  await installApiMocks(page)
  await page.goto('/assets/settings/categories')
  await expect(page.locator('.standard-portal-shell')).toBeVisible()
  const rows = page.locator('.asset-category-settings-table tbody tr')
  await expect(rows).toHaveCount(3)
  await page.locator('.asset-category-tree-list .el-tree-node__expand-icon').first().click()
  const laptop = page.locator('.asset-category-tree-list .el-tree-node__content', { hasText: '笔记本电脑' })
  await expect(laptop).toBeVisible()
  await laptop.click()
  await expect(rows).toHaveCount(1)
  await expect(rows.first()).toContainText('0101')
  await page.locator('.asset-category-tree-list .el-tree-node__content', { hasText: 'IT设备' }).first().click()
  await expect(rows).toHaveCount(3)
})
