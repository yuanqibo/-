import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test.describe('移动资产工作台', () => {
  test('员工自助领用使用页面层并加载可领用资产', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assets: [{
        id: 'MOB-AVAILABLE-001', name: '移动端可领用笔记本', status: '空闲', category: 'IT设备', type: '设备',
        owner: '', ownerSubject: '', department: '', company: '示例公司', location: '杭州仓库', custodian: '管理员',
        model: 'M-1', brand: '测试品牌', sn: 'MOB-SN-AVAILABLE', assetTag: '', supplier: '测试供应商',
        price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
      }]
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '资产领用', exact: true }).click()

    const requestPage = page.locator('.mobile-self-service-page')
    await expect(requestPage).toBeVisible()
    await expect(requestPage.locator('.el-dialog')).toHaveCount(0)
    await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
    await expect(requestPage.locator('.mobile-self-service-row')).toHaveCount(6)
    await expect(requestPage.getByText('资产列表', { exact: true })).toBeVisible()
    await expect(requestPage.getByRole('button', { name: '添加资产', exact: true })).toBeVisible()
    const localToday = await page.evaluate(() => {
      const now = new Date()
      return new Date(now.getTime() - now.getTimezoneOffset() * 60_000).toISOString().slice(0, 10)
    })
    await expect(requestPage.getByText(localToday, { exact: true })).toBeVisible()
    await expect(requestPage.getByRole('button', { name: /领用日期/ })).toHaveCount(0)
    await expect(requestPage.getByRole('button', { name: /所属公司|所在部门/ })).toHaveCount(0)
    await expect(requestPage.locator('.mobile-self-service-row-static').filter({ hasText: '所属公司' })).toContainText('示例公司')
    const departmentRow = requestPage.locator('.mobile-self-service-row-static').filter({ hasText: '所在部门' })
    await expect(departmentRow).toContainText('研发部')
    await expect(departmentRow).not.toContainText('示例公司')

    await requestPage.getByRole('button', { name: /所在位置/ }).click()
    await page.getByRole('dialog', { name: '选择所在位置' }).getByRole('button', { name: '杭州仓库', exact: true }).click()
    await expect(requestPage.getByRole('button', { name: /所在位置/ })).toContainText('杭州仓库')

    await requestPage.getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(requestPage.locator('.mobile-request-asset-page')).toBeVisible()
    await expect(requestPage.getByText('资产编码：MOB-AVAILABLE-001', { exact: true })).toBeVisible()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(requestPage.locator('.mobile-self-service-form')).toBeVisible()
  })

  test('手机入口进入已认证的管理工作台并保持内容可见', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assets: [{
        id: 'MOB-001', name: '移动端测试笔记本', status: '退库审批中', category: 'IT设备', type: '设备',
        owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', company: '示例公司',
        location: '杭州仓库', custodian: '管理员', model: 'M-1', brand: '测试品牌', sn: 'MOB-SN-001',
        assetTag: '', supplier: '测试供应商', price: 5000, purchaseDate: '2026-07-01',
        warrantyDate: '2029-07-01', note: '', lifecycle: []
      }],
      disposedCount: 2,
      approvals: [{
        id: 'MOB-REQ-001', type: '资产领用', applicant: '测试管理员', applicantSubject: 'E2E001',
        asset: '移动端测试笔记本', status: '审批中', date: '2026-07-18'
      }]
    })

    await page.goto('/')
    await expect(page).toHaveURL(/\/m$/)
    await expect(page.locator('.manager-mobile-app')).toBeVisible()
    await expect(page.locator('.mobile-bottom-nav')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: '我的数据', exact: true })).toBeVisible()
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '资产总数' })).toContainText('1')
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '领用' })).toContainText('1')
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '已处置' })).toContainText('2')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await expect(page.locator('.mobile-app')).toBeVisible()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至管理端', exact: true }).click()
    await expect(page.locator('.manager-mobile-app')).toBeVisible()
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    for (const label of ['资产台账', '资产入库', '领用退库', '借用归还', '资产交接', '资产盘点', '资产处置', '审批处理']) {
      await expect(page.getByRole('button', { name: label, exact: true })).toBeVisible()
    }
    await page.getByRole('button', { name: '资产台账', exact: true }).click()
    await expect(page.getByText('移动端测试笔记本', { exact: true })).toBeVisible()
    await expect(page.getByRole('navigation', { name: '管理端导航' })).toBeVisible()
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '审批处理', exact: true }).click()
    await expect(page.getByRole('heading', { name: '审批中心', exact: true })).toBeVisible()
    await expect(page.getByText('MOB-REQ-001', { exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '同意', exact: true })).toBeVisible()
    await expect(page.getByRole('button', { name: '驳回', exact: true })).toBeVisible()

    const metrics = await page.evaluate(() => ({
      viewport: document.documentElement.clientWidth,
      scrollWidth: document.documentElement.scrollWidth,
      bodyScrollWidth: document.body.scrollWidth
    }))
    expect(metrics.scrollWidth, JSON.stringify(metrics)).toBeLessThanOrEqual(metrics.viewport + 1)
    expect(metrics.bodyScrollWidth, JSON.stringify(metrics)).toBeLessThanOrEqual(metrics.viewport + 1)
  })
})
