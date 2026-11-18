import { expect, test } from '@playwright/test'
import { assets, installApiMocks } from '../fixtures/api'

test('管理员可从交接流程行终止待签字并调整资产状态', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端流程资产调整在桌面项目执行')
  const pending = {
    ...assets[0],
    id: 'AST-ADMIN-STATUS',
    assetCode: '010600099',
    name: '流程状态回归电脑',
    status: '交接待签字',
    owner: '新使用人',
    ownerSubject: 'sub-new',
    location: '研发办公室',
    lifecycle: [['2026-11-18 09:00:00', '发起资产交接', '待新使用人签字']]
  }
  await installApiMocks(page, { assets: [pending] })
  await page.route((url) => url.pathname === '/api/asset-operations', (route) => route.fulfill({
    json: {
      items: [{
        id: 'JJ202611180001', type: 'HANDOVER', assetId: pending.id, status: '待签字', date: '2026-11-18',
        operator: '管理员', party: '新使用人', company: '示例公司', department: '研发部', location: '研发办公室',
        handoverType: '员工交接', previousParty: '原使用人', assetName: pending.name
      }],
      total: 1,
      page: 1,
      size: 500
    }
  }))
  let submitted: Record<string, unknown> | null = null
  await page.route((url) => url.pathname === '/api/assets/commands/admin-status', async (route) => {
    submitted = route.request().postDataJSON() as Record<string, unknown>
    await route.fulfill({ json: { items: [{ ...pending, status: '领用', owner: '新使用人', ownerSubject: 'sub-new' }] } })
  })

  await page.goto('/assets/handover')
  await expect.poll(() => page.evaluate(() =>
    (window as Window & { __ASSET_PORTAL_ECP_CONTEXT__?: { user?: { permissionCodes?: string[] } } })
      .__ASSET_PORTAL_ECP_CONTEXT__?.user?.permissionCodes || []
  )).toContain('asset:item:update')
  const row = page.locator('.receive-return-table tbody tr').filter({ hasText: 'JJ202611180001' })
  await expect(row).toContainText('待签字')
  await row.getByRole('button', { name: '状态调整', exact: true }).click()

  const dialog = page.getByRole('dialog', { name: '流程资产状态调整' })
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText(pending.assetCode)
  await expect(dialog).toContainText(pending.name)
  await expect(dialog).toContainText('交接待签字')
  await expect(dialog).toContainText('当前使用人')
  await expect(dialog).toContainText('新使用人')
  await expect(dialog.locator('.el-radio-group')).toHaveCount(0)
  const rowCells = (await dialog.locator('.el-table__body tr').first().locator('td').allTextContents()).map((text) => text.trim())
  expect(rowCells).toEqual([pending.assetCode, pending.name, '交接待签字', '新使用人'])
  const ownerHeader = dialog.locator('.el-table__header th').filter({ hasText: '当前使用人' })
  await expect(ownerHeader).toBeVisible()
  const ownerHeaderBox = await ownerHeader.boundingBox()
  const dialogBox = await dialog.boundingBox()
  expect(ownerHeaderBox && dialogBox && ownerHeaderBox.x + ownerHeaderBox.width <= dialogBox.x + dialogBox.width + 1).toBe(true)
  await dialog.getByRole('button', { name: '领用', exact: true }).click()
  const ownerInput = dialog.getByLabel('使用人')
  await expect(ownerInput).toHaveValue('新使用人')
  await ownerInput.fill('员工2')
  await page.getByRole('option', { name: '员工2 A0002 · 综合部', exact: true }).click()
  await expect(ownerInput).toHaveValue('员工2')
  await dialog.locator('textarea').fill('交接长期未签字，管理员确认终止流程')
  await dialog.getByRole('button', { name: '确认调整', exact: true }).click()

  await expect(dialog).toBeHidden()
  await expect(page.locator('.el-message').filter({ hasText: '已将 1 项资产调整为领用' })).toBeVisible()
  expect(submitted).toMatchObject({
    assetIds: [pending.id],
    fields: {
      targetStatus: '领用',
      note: '交接长期未签字，管理员确认终止流程',
      owner: '员工2',
      ownerSubject: 'sub-2',
      email: 'user2@example.com',
      department: '综合部',
      company: '示例公司'
    }
  })
})

test('管理员可从资产列表操作菜单进入流程资产状态调整', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端流程资产调整在桌面项目执行')
  const pending = {
    ...assets[0],
    id: 'AST-ADMIN-LIST',
    assetCode: '010600100',
    name: '列表入口回归电脑',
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
  await expect(dialog).toContainText(pending.assetCode)
  await expect(dialog).toContainText('领用待签字')
  await expect(dialog).toContainText('待签收人')
  await expect(dialog).toContainText('当前使用人')
  await expect(dialog.locator('.el-radio-group')).toHaveCount(0)
  const rowCells = (await dialog.locator('.el-table__body tr').first().locator('td').allTextContents()).map((text) => text.trim())
  expect(rowCells).toEqual([pending.assetCode, pending.name, '领用待签字', '待签收人'])
  await dialog.getByRole('button', { name: '借用', exact: true }).click()
  await expect(dialog.getByLabel('使用人')).toHaveValue('待签收人')
  await expect(dialog.getByLabel('预计归还日期')).toBeVisible()
  await page.mouse.click(10, 10)
  await expect(dialog).toBeVisible()
  await page.keyboard.press('Escape')
  await expect(dialog).toBeVisible()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).toBeHidden()
})

test('管理员可从资产列表调整审批中的资产', async ({ page, isMobile }) => {
  test.skip(Boolean(isMobile), '管理端流程资产调整在桌面项目执行')
  const pending = {
    ...assets[0],
    id: 'AST-ADMIN-APPROVAL',
    assetCode: '010600102',
    name: '审批中回归电脑',
    status: '交接审批中',
    owner: '审批使用人',
    ownerSubject: 'sub-approval'
  }
  await installApiMocks(page, { assets: [pending] })
  let submitted: Record<string, unknown> | null = null
  await page.route((url) => url.pathname === '/api/assets/commands/admin-status', async (route) => {
    submitted = route.request().postDataJSON() as Record<string, unknown>
    await route.fulfill({ json: { items: [{ ...pending, status: '空闲', owner: '未分配', ownerSubject: '' }] } })
  })

  await page.goto('/assets')
  await page.getByLabel(`选择${pending.id}`).check()
  await page.locator('.asset-list-actions').getByRole('button', { name: '操作', exact: true }).click()
  await page.locator('.el-dropdown-menu:visible').getByText('状态调整', { exact: true }).click()

  const dialog = page.getByRole('dialog', { name: '流程资产状态调整' })
  await expect(dialog).toBeVisible()
  await expect(dialog).toContainText(pending.assetCode)
  await expect(dialog).toContainText('交接审批中')
  await expect(dialog).toContainText('审批使用人')
  await dialog.getByRole('button', { name: '空闲', exact: true }).click()
  await dialog.locator('textarea').fill('历史交接审批长期未处理，管理员回收为空闲')
  await dialog.getByRole('button', { name: '确认调整', exact: true }).click()

  await expect(dialog).toBeHidden()
  await expect(page.locator('.el-message').filter({ hasText: '已将 1 项资产调整为空闲' })).toBeVisible()
  expect(submitted).toMatchObject({
    assetIds: [pending.id],
    fields: { targetStatus: '空闲', note: '历史交接审批长期未处理，管理员回收为空闲' }
  })
})
