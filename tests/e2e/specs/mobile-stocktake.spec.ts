import { expect, test, type Page } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'
import type { BusinessRecord, StocktakeItem } from '../../../src/features/assets/types/assets'

const stocktakeItem = (overrides: Partial<StocktakeItem> = {}): StocktakeItem => ({
  assetId: 'MOB-STK-ASSET', assetCode: 'MOB-STK-CODE', name: '移动端盘点笔记本', category: 'IT设备',
  owner: '张三', ownerSubject: 'sub-1', company: '示例公司', department: '研发部', location: '杭州仓库',
  result: 'PENDING', reviewStatus: 'PENDING',
  assetSnapshot: { name: '移动端盘点笔记本', sn: 'MOB-STK-SN', brand: '测试品牌', location: '杭州仓库' },
  ...overrides
})

const installStocktakes = async (page: Page, overrides: Partial<BusinessRecord> = {}) => {
  await installApiMocks(page)
  const tasks: BusinessRecord[] = [{
    id: 'STK-MOBILE', name: '移动端季度盘点', type: 'NORMAL', manager: '测试管理员', reviewer: '资产管理员乙',
    progress: '盘点中', total: 1, checked: 0, diff: 0, items: [stocktakeItem()], ...overrides
  }]
  const actions: Array<{ path: string; body: Record<string, any> }> = []
  await page.route(url => url.pathname === '/api/business-data' || url.pathname.startsWith('/api/business-data/stocktakes'), async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const fulfill = (value: unknown) => route.fulfill({ contentType: 'application/json', body: JSON.stringify(value) })
    if (path === '/api/business-data' && request.method() === 'GET') {
      return fulfill({ values: { stocktakes: tasks, requests: [], consumables: [], repairs: [], contracts: [] }, versions: {} })
    }
    if (!path.startsWith('/api/business-data/stocktakes') || request.method() !== 'POST') return route.fallback()
    const body = request.postDataJSON() || {}
    actions.push({ path, body })
    if (path === '/api/business-data/stocktakes') {
      const created = { ...body, id: 'STK-CREATED', progress: '盘点中', total: 1, items: [stocktakeItem()] }
      tasks.push(created)
      return fulfill({ item: created })
    }
    const task = tasks.find(item => item.id === path.split('/')[4])!
    const item = task.items?.find(item => item.assetId === path.split('/')[6])
    if (path.endsWith('/count') && item) Object.assign(item, { result: body.result, note: body.note, reviewStatus: 'PENDING' })
    if (path.endsWith('/exception/resolve') && item) Object.assign(item, { exceptionResolved: true, exceptionNote: body.note })
    if (path.endsWith('/review')) {
      const selected = body.assetIds || [item?.assetId]
      task.items?.filter(item => selected.includes(item.assetId)).forEach(item => { item.reviewStatus = body.decision })
    }
    if (path.endsWith('/gains')) task.items?.push(stocktakeItem({ assetId: 'MOB-GAIN', assetCode: 'MOB-GAIN', name: body.fields.name, result: 'GAIN', createdAsGain: true }))
    if (path.endsWith('/complete')) task.progress = '待盈亏处理'
    if (path.endsWith('/settle')) Object.assign(task, { progress: '已完成', settlementStatus: 'APPLIED' })
    if (path.endsWith('/withdraw')) task.progress = '已撤回'
    return fulfill({ items: tasks })
  })
  return actions
}

const openStocktakes = async (page: Page) => {
  await page.goto('/')
  await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
  await page.getByRole('button', { name: '资产盘点', exact: true }).click()
  await expect(page.locator('.stocktake-view--mobile')).toBeVisible()
}

const expectFitsScreen = async (page: Page, selector: string) => {
  const dimensions = await page.locator(selector).evaluate(element => ({
    width: element.getBoundingClientRect().width, overflow: element.scrollWidth - element.clientWidth,
    viewport: window.innerWidth
  }))
  expect(dimensions.width).toBeLessThanOrEqual(dimensions.viewport + 0.5)
  expect(dimensions.overflow).toBeLessThanOrEqual(1)
}

test.describe('移动端管理盘点', () => {
  test.beforeEach(({ isMobile }) => test.skip(!isMobile, '仅在移动端项目执行'))

  for (const [label, scan, code] of [
    ['资产 ID 链接', 'https://legacy.example/#/assets/detail?assetId=7', 'legacy-asset-7'],
    ['老系统编码', '010100123', '010100123'],
    ['已打印的新系统文字标签', '资产编码:MOB-STK-CODE\n资产名称:移动端盘点笔记本', 'MOB-STK-CODE'],
    ['统一编码的新标签', 'MOB-STK-CODE', 'MOB-STK-CODE']
  ]) {
    test(`扫码兼容${label}并盘点同一资产`, async ({ page }) => {
      const actions = await installStocktakes(page, {
        settings: { adminScanOnly: true },
        items: [stocktakeItem({ assetSnapshot: { legacyAssetId: 7, legacyAssetCode: '010100123' } })]
      })
      await page.addInitScript((value) => {
        (window as any).tt = { scanCode: (options: any) => options.success({ result: value }) }
      }, scan)
      await openStocktakes(page)
      await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
      await page.locator('.stocktake-detail-drawer:visible').getByRole('button', { name: '扫码盘点', exact: true }).click()
      const count = page.getByRole('dialog', { name: '登记盘点结果', exact: true })
      await expect(count).toBeVisible()
      await count.getByRole('button', { name: '保存结果', exact: true }).click()
      await expect(count).toBeHidden()
      expect(actions.at(-1)?.path).toBe('/api/business-data/stocktakes/STK-MOBILE/items/MOB-STK-ASSET/count')
      expect(actions.at(-1)?.body).toMatchObject({ result: 'FOUND', scanCode: code })
    })
  }

  test('底部新建盘点、列表搜索、员工盘点设置和完整创建流程', async ({ page }) => {
    const actions = await installStocktakes(page)
    await openStocktakes(page)
    const view = page.locator('.stocktake-view--mobile')
    const create = page.getByRole('button', { name: '新建盘点', exact: true })
    await expect(create).toBeVisible()
    await expect(view.locator('.stocktake-toolbar button')).toHaveCount(0)
    await expect(view.getByRole('button', { name: '高级搜索', exact: true })).toHaveCount(0)
    await expect(view.getByRole('button', { name: '列表设置', exact: true })).toHaveCount(0)
    await expect(view.locator('.stocktake-mobile-search input')).toHaveAttribute('type', 'text')
    await expect(view.locator('.stocktake-mobile-search .el-icon')).toHaveCount(1)
    const buttonBox = await create.boundingBox()
    const navBox = await page.getByRole('navigation', { name: '管理端导航' }).boundingBox()
    expect(buttonBox!.y).toBeGreaterThan(page.viewportSize()!.height * .65)
    expect(buttonBox!.y + buttonBox!.height).toBeLessThanOrEqual(navBox!.y + 1)
    await page.mouse.wheel(0, 500)
    await page.waitForTimeout(100)
    expect((await create.boundingBox())!.y).toBe(buttonBox!.y)
    await expectFitsScreen(page, '.stocktake-list-table')
    await page.setViewportSize({ width: 851, height: 393 })
    await expect(create).toBeVisible()
    await page.setViewportSize({ width: 393, height: 851 })

    const search = view.locator('.stocktake-mobile-search input')
    await search.fill('不存在的任务')
    await expect(view.getByText('未找到匹配的盘点任务。')).toBeVisible()
    await search.fill('移动端季度')
    await expect(view.getByRole('button', { name: '移动端季度盘点', exact: true })).toBeVisible()
    await search.fill('')
    await create.click()
    const dialog = page.getByRole('dialog', { name: '新增盘点单', exact: true })
    await expectFitsScreen(page, '.stocktake-create-dialog')
    await dialog.locator('.el-form-item').filter({ hasText: '盘点名称' }).locator('input').fill('手机员工盘点')
    await dialog.locator('.stocktake-planned-date-range').click()
    await expectFitsScreen(page, '.stocktake-mobile-date-popper:visible')
    await expect(dialog.getByRole('radio', { name: '员工盘点' })).toBeChecked()
    await dialog.getByText('员工盘点', { exact: true }).click()
    for (const label of ['盘点管理员', '审核人']) {
      await dialog.locator('.el-form-item').filter({ hasText: label }).getByRole('combobox').click()
      await page.getByRole('option').filter({ hasText: '资产管理员乙' }).last().click()
    }
    await expect(dialog.locator('.stocktake-organization-scope')).toBeVisible()
    await dialog.getByRole('button', { name: '下一步', exact: true }).click()
    await expect(dialog.getByText('员工盘点信息设置', { exact: true })).toBeVisible()
    const policyTable = dialog.locator('.stocktake-field-policy-step table')
    await expect(policyTable.locator('tbody tr')).toHaveCount(10)
    const assetCodeRow = policyTable.locator('tbody tr').filter({ hasText: '资产编码' })
    await expect(assetCodeRow.locator('input[type="checkbox"]').first()).toBeChecked()
    await expect(assetCodeRow.locator('input[type="checkbox"]').first()).toBeDisabled()
    await expect(assetCodeRow.locator('input[type="checkbox"]').nth(1)).toBeDisabled()
    await expect(assetCodeRow.locator('input[type="checkbox"]').nth(1)).not.toBeChecked()
    const nameRow = policyTable.locator('tbody tr').filter({ hasText: '资产名称' })
    await expect(nameRow.locator('input[type="checkbox"]').first()).not.toBeChecked()
    await expect(nameRow.locator('input[type="checkbox"]').first()).toBeEnabled()
    await expect(nameRow.locator('input[type="checkbox"]').nth(1)).not.toBeChecked()
    await expect(nameRow.locator('input[type="checkbox"]').nth(1)).toBeEnabled()
    const brandRow = policyTable.locator('tbody tr').filter({ hasText: '品牌' })
    await expect(brandRow.locator('input[type="checkbox"]').nth(1)).not.toBeChecked()
    await expect(brandRow.locator('input[type="checkbox"]').nth(1)).toBeEnabled()
    const locationRow = policyTable.locator('tbody tr').filter({ hasText: '所在位置' })
    await expect(locationRow.locator('input[type="checkbox"]').nth(1)).not.toBeChecked()
    await expect(locationRow.locator('input[type="checkbox"]').nth(1)).toBeEnabled()
    const noteRow = policyTable.locator('tbody tr').filter({ hasText: '备注信息' })
    await expect(noteRow.locator('input[type="checkbox"]').nth(1)).toBeChecked()
    await expect(noteRow.locator('input[type="checkbox"]').nth(1)).toBeEnabled()
    const imageRow = policyTable.locator('tbody tr').filter({ hasText: '资产图片' })
    await expect(imageRow.locator('input[type="checkbox"]').nth(1)).not.toBeChecked()
    await expect(imageRow.locator('input[type="checkbox"]').nth(1)).toBeEnabled()
    await dialog.getByRole('button', { name: '创建盘点单', exact: true }).click()
    await expect(dialog).toBeHidden()
    await expect(page.locator('.stocktake-detail-drawer:visible')).toContainText('手机员工盘点')
    expect(actions.find(action => action.path === '/api/business-data/stocktakes')?.body).toMatchObject({
      name: '手机员工盘点', type: 'EMPLOYEE', managerSubject: 'admin-2', reviewerSubject: 'admin-2',
      scope: { organizationScopes: [], categoryScopes: [], locationScopes: [] }, settings: { employeeFields: expect.any(Object) }
    })
  })

  test('扫码盘点、盘亏取消、盘盈、批量审核和盈亏处理可在手机完成', async ({ page }) => {
    const actions = await installStocktakes(page, { settings: { adminScanOnly: true } })
    await page.addInitScript(() => {
      (window as any).tt = { scanCode: (options: any) => options.success({ result: '资产编码：MOB-STK-CODE\n资产名称：移动端盘点笔记本' }) }
    })
    await openStocktakes(page)
    await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await expectFitsScreen(page, '.stocktake-detail-drawer:visible')
    await expectFitsScreen(page, '.stocktake-detail-list-table')
    const row = drawer.locator('.stocktake-detail-list-table tbody tr').first()
    await expect(row.locator('[data-column-key="sn"]')).toBeHidden()
    await row.getByRole('button', { name: '完整信息', exact: true }).click()
    await expect(row.locator('[data-column-key="sn"]')).toBeVisible()
    await expect(row.locator('[data-column-key="sn"]')).toHaveText('MOB-STK-SN')
    await row.getByRole('button', { name: '收起信息', exact: true }).click()
    await row.getByRole('button', { name: '盘点', exact: true }).click()
    await expect(page.getByText('此任务仅支持扫码盘点，请先扫描该资产')).toBeVisible()
    await drawer.getByRole('button', { name: '扫码盘点', exact: true }).click()
    const count = page.getByRole('dialog', { name: '登记盘点结果', exact: true })
    await expect(count).toBeVisible()
    await expectFitsScreen(page, '.el-dialog.stocktake-mobile-layer:visible')
    await count.getByRole('button', { name: '保存结果', exact: true }).click()
    await expect(count).toBeHidden()
    expect(actions.at(-1)?.body).toMatchObject({ result: 'FOUND', scanCode: 'MOB-STK-CODE' })
    await row.getByRole('button', { name: '标记盘亏', exact: true }).click()
    await count.locator('.el-form-item').filter({ hasText: '说明' }).locator('textarea').fill('现场未找到')
    await count.getByRole('button', { name: '保存结果', exact: true }).click()
    await expect(row.getByRole('button', { name: '取消盘亏', exact: true })).toBeVisible()
    await row.getByRole('button', { name: '取消盘亏', exact: true }).click()
    await count.getByRole('button', { name: '保存结果', exact: true }).click()
    await expect(row.locator('[data-column-key="result"]')).toHaveText('正常')

    await drawer.getByRole('button', { name: '编辑', exact: true }).click()
    await page.getByRole('menuitem', { name: '新增盘盈', exact: true }).click()
    const gain = page.getByRole('dialog', { name: '新增盘盈资产', exact: true })
    for (const [label, value] of [['盘盈资产名称', '发现的显示器'], ['盘盈资产分类', 'IT设备'], ['盘盈资产位置', '杭州仓库']]) {
      await gain.locator('.el-form-item').filter({ hasText: label }).locator('input').fill(value)
    }
    await gain.getByRole('button', { name: '保存结果', exact: true }).click()
    await expect(gain).toBeHidden()
    await drawer.getByRole('checkbox', { name: '全选可审核资产', exact: true }).check()
    await drawer.getByRole('button', { name: '审核', exact: true }).click()
    await expect(page.getByRole('menuitem', { name: '审核通过', exact: true })).toBeVisible()
    await expect(page.getByRole('menuitem', { name: '审核驳回', exact: true })).toBeVisible()
    await expect(page.getByRole('menuitem', { name: '取消审核', exact: true })).toBeVisible()
    await page.getByRole('menuitem', { name: '审核通过', exact: true }).click()
    await expect(row.locator('[data-column-key="reviewStatus"]')).toHaveText('已通过')
    expect(actions.at(-1)?.body).toMatchObject({ assetIds: ['MOB-STK-ASSET', 'MOB-GAIN'], decision: 'APPROVED' })
    await drawer.getByRole('button', { name: '整单完成', exact: true }).click()
    await page.getByRole('button', { name: '确认完成', exact: true }).click()
    await drawer.getByRole('button', { name: '更多操作', exact: true }).click()
    await page.getByRole('menuitem', { name: '盈亏处理', exact: true }).click()
    await expect(drawer.locator('.stocktake-settlement')).toContainText('发现的显示器')
    await drawer.getByRole('button', { name: '确认盈亏处理', exact: true }).click()
    await page.getByRole('button', { name: '确认处理', exact: true }).click()
    await expect(drawer.locator('.stocktake-settlement-actions')).toHaveCount(0)
    expect(actions.at(-1)?.path).toBe('/api/business-data/stocktakes/STK-MOBILE/settle')
  })

  test('员工进度查询、异常处理、审核驳回和撤回沿用管理端操作', async ({ page }) => {
    const actions = await installStocktakes(page, { type: 'EMPLOYEE', items: [stocktakeItem({ result: 'SUSPECT', note: '位置存疑' })] })
    await openStocktakes(page)
    await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await drawer.getByRole('button', { name: '员工盘点查询', exact: true }).click()
    await expect(drawer.locator('.stocktake-items')).toContainText('张三')
    await expectFitsScreen(page, '.stocktake-items')
    await drawer.getByRole('button', { name: '查看资产', exact: true }).click()
    await expect(drawer.locator('.stocktake-detail-list-table')).toContainText('移动端盘点笔记本')
    await drawer.getByRole('button', { name: '异常情况', exact: true }).click()
    await expect(drawer.locator('.stocktake-items')).toContainText('位置存疑')
    await drawer.getByRole('button', { name: '异常处理', exact: true }).click()
    const prompt = page.locator('.el-message-box:visible')
    await prompt.locator('input').fill('已核实现场位置')
    await prompt.getByRole('button', { name: '确认处理', exact: true }).click()
    await expect(drawer.locator('.stocktake-items')).toContainText('已处理')
    expect(actions.at(-1)?.body).toEqual({ note: '已核实现场位置' })
    await drawer.getByRole('button', { name: '更多操作', exact: true }).click()
    await page.getByRole('menuitem', { name: '盘点资产清单', exact: true }).click()
    await drawer.getByRole('button', { name: '驳回', exact: true }).click()
    await prompt.locator('input').fill('请重新核对')
    await prompt.getByRole('button', { name: '驳回', exact: true }).click()
    await expect(drawer.locator('td[data-column-key="reviewStatus"]')).toHaveText('已驳回')
    expect(actions.at(-1)?.body).toMatchObject({ decision: 'REJECTED', reason: '请重新核对' })
    await drawer.locator('.stocktake-back-list').click()
    await page.getByRole('button', { name: '撤回', exact: true }).click()
    await page.getByRole('button', { name: '确定撤回', exact: true }).click()
    await page.getByRole('tab', { name: /已完成/ }).click()
    await expect(page.locator('.stocktake-list-table')).toContainText('已撤回')
  })

  test('盘点单列表以盘点中和已完成展示任务状态', async ({ page }) => {
    await installStocktakes(page, { progress: '待审核' })
    await openStocktakes(page)
    const table = page.locator('.stocktake-list-table')
    await expect(table).toContainText('盘点中')
    await expect(table).not.toContainText('待审核')
  })

  test('已完成盘点详情只保留顶部返回并隐藏底部操作层', async ({ page }) => {
    await installStocktakes(page, { progress: '已完成' })
    await openStocktakes(page)
    await page.getByRole('tab', { name: /已完成/ }).click()
    await expect(page.locator('.stocktake-list-table')).toContainText('已完成')
    await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    const back = drawer.locator('.stocktake-back-list')
    await expect(back).toHaveCount(1)
    await expect(back).toContainText('返回列表')
    await expect(drawer.locator('.el-drawer__close-btn')).toHaveCount(0)
    await expect(page.locator('.manager-mobile-nav')).toBeHidden()
    await expect(page.locator('.stocktake-mobile-create-bar')).toBeHidden()
    await back.click()
    await expect(page.locator('.manager-mobile-nav')).toBeVisible()
    await expect(page.locator('.stocktake-mobile-create-bar')).toBeVisible()
  })

  test('已结算的盘点单在移动端仍可查看盈亏处理', async ({ page }) => {
    await installStocktakes(page, { progress: '已完成', settlementStatus: 'APPLIED' })
    await openStocktakes(page)
    await page.getByRole('tab', { name: /已完成/ }).click()
    const action = page.locator('.stocktake-row-actions').getByRole('button', { name: '盈亏处理', exact: true })
    await expect(action).toBeVisible()
    await action.click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await expect(drawer.locator('.stocktake-settlement')).toBeVisible()
  })

  test('没有盘点管理权限时保留查看并隐藏创建、审核、撤回和异常处理操作', async ({ page }) => {
    await installStocktakes(page, { items: [stocktakeItem({ result: 'SUSPECT', note: '待核实' })] })
    await page.addInitScript(() => localStorage.setItem('e2e:permissions', JSON.stringify(['asset:item:view', 'asset:stocktake:view'])))
    await openStocktakes(page)
    await expect(page.getByRole('button', { name: '新建盘点', exact: true })).toHaveCount(0)
    await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    for (const name of ['通过', '驳回', '审核', '整单完成', '撤回']) {
      await expect(drawer.getByRole('button', { name, exact: true })).toHaveCount(0)
    }
    await drawer.getByRole('button', { name: '异常情况', exact: true }).click()
    await expect(drawer.locator('.stocktake-items')).toContainText('待核实')
    await expect(drawer.getByRole('button', { name: '异常处理', exact: true })).toHaveCount(0)
  })

  test('浏览器后退先关闭盘点资产详情再关闭盘点详情', async ({ page }) => {
    await installStocktakes(page)
    await openStocktakes(page)
    await page.getByRole('button', { name: '移动端季度盘点', exact: true }).click()
    const drawer = page.locator('.stocktake-detail-drawer:visible')
    await expect(drawer).toBeVisible()

    await drawer.locator('.stocktake-asset-code-link').first().click()
    const assetDetail = page.locator('.stocktake-asset-detail-dialog:visible')
    await expect(assetDetail).toBeVisible()

    await page.goBack()
    await expect(assetDetail).toBeHidden()
    await expect(drawer).toBeVisible()

    await page.goBack()
    await expect(drawer).toBeHidden()
    await expect(page.locator('.stocktake-view--mobile')).toBeVisible()
  })

})
