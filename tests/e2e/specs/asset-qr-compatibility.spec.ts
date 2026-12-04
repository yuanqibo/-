import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

const asset = {
  id: 'legacy-asset-4564706', assetCode: 'PORTAL-123', legacyAssetCode: '010100123',
  name: '新旧标签共用的笔记本', status: '领用', category: 'IT设备', type: '设备',
  owner: '其他员工', ownerSubject: 'E2E002', department: '研发部', company: '示例公司',
  location: '杭州仓库', custodian: '管理员', model: 'M-1', brand: '测试品牌', sn: '', assetTag: '',
  supplier: '', price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
}

for (const role of ['管理端', '员工端']) {
  test(`${role}扫码新旧标签直接打开同一资产并可返回列表`, async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, { assets: [asset] })
    await page.addInitScript(() => {
      (window as any).tt = { scanCode: (options: any) => options.success({ result: (window as any).assetScanPayload }) }
    })
    await page.goto('/')
    if (role === '员工端') {
      await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
      await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
      await page.getByRole('button', { name: /^我的资产/ }).click()
    } else {
      await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
      await page.getByRole('button', { name: '资产清单', exact: true }).click()
    }
    for (const payload of [
      '010100123',
      '资产编码:PORTAL-123\n资产名称:新旧标签共用的笔记本',
      // Real legacy AMS labels encoded the source row id in the hash route.
      'https://m-ams.bearrental.com/#/asset?token=opaque&assetId=4564706&s=label-template',
      'https://m-ams.bearrental.com/#/assetsInfo?a=4564706&token=opaque&s=label-template'
    ]) {
      await page.evaluate(value => { (window as any).assetScanPayload = value }, payload)
      await page.getByRole('button', { name: '飞书扫码查资产', exact: true }).click()
      const detail = page.getByRole('dialog', { name: '资产详情', exact: true })
      await expect(detail).toBeVisible()
      await expect(detail).toContainText(asset.name)
      await expect(detail).toContainText(asset.assetCode)
      if (role === '员工端') await expect(detail.getByRole('button', { name: '申请退还', exact: true })).toHaveCount(0)
      await page.goBack()
      await expect(detail).toBeHidden()
    }
  })
}

test('打印标签使用老系统原编码', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '标签打印在桌面项目执行')
  await installApiMocks(page, { assets: [asset] })
  await page.goto('/assets')
  await page.getByRole('checkbox', { name: '选择legacy-asset-4564706', exact: true }).check()
  await page.getByRole('button', { name: '打印标签', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '打印标签', exact: true })
  const qr = dialog.locator('svg[aria-label^="资产编码：010100123"]')
  await expect(qr).toBeVisible()
  await expect(dialog).toContainText(asset.name)
  await expect(dialog).toContainText('010100123')
  await expect(dialog).not.toContainText('PORTAL-123')
  await qr.screenshot({ path: 'outputs/qr-compatibility/printed-qr-010100123.png' })
})
