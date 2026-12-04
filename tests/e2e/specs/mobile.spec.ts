import { expect, test } from '@playwright/test'
import { installApiMocks } from '../fixtures/api'

test.describe('移动资产工作台', () => {
  test('顶部标题跟随当前模块并在返回后恢复', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page)
    const expectTitle = (title: string) => expect.poll(() => page.title()).toBe(title)

    await page.goto('/')
    await expectTitle('首页')
    const managerNav = page.getByRole('navigation', { name: '管理端导航' })
    await managerNav.getByRole('button', { name: '工作台', exact: true }).click()
    await expectTitle('工作台')
    await page.getByRole('button', { name: '资产盘点', exact: true }).click()
    await expectTitle('资产盘点')
    await page.goBack()
    await expectTitle('工作台')
    await page.getByRole('button', { name: '领用', exact: true }).click()
    await expectTitle('领用')
    await page.goBack()
    await expectTitle('工作台')

    await managerNav.getByRole('button', { name: '我的', exact: true }).click()
    await expectTitle('我的')
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await expectTitle('首页')
    const employeeNav = page.getByRole('navigation', { name: '移动端导航' })
    await employeeNav.getByRole('button', { name: '工作台', exact: true }).click()
    await expectTitle('工作台')
    await page.getByRole('button', { name: '资产退还', exact: true }).click()
    await expectTitle('资产退还')
    await page.goBack()
    await expectTitle('工作台')
    await page.getByRole('button', { name: /^我的签字/ }).click()
    await expectTitle('我的签字')
  })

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

  test('员工自助借用自动带出经办人且不可手动选择', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      borrowCategories: ['IT设备'],
      assets: [{
        id: 'MOB-BORROW-001', name: '移动端可借用笔记本', status: '空闲', category: 'IT设备', type: '设备',
        owner: '', ownerSubject: '', department: '', company: '示例公司', location: '杭州仓库', custodian: '管理员',
        model: 'M-B1', brand: '测试品牌', sn: 'MOB-SN-BORROW', assetTag: '', supplier: '测试供应商',
        price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
      }]
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '资产借用', exact: true }).click()

    const requestPage = page.locator('.mobile-self-service-page')
    await expect(requestPage).toBeVisible()
    const operatorRow = requestPage.locator('.mobile-self-service-row-static').filter({ hasText: '经办人' })
    await expect(operatorRow).toContainText('选择资产后自动带出')
    await expect(requestPage.getByRole('button', { name: /经办人/ })).toHaveCount(0)

    const addAsset = requestPage.getByRole('button', { name: '添加资产', exact: true })
    await expect(addAsset).toBeEnabled()
    await addAsset.click()
    await expect(requestPage.locator('.mobile-request-asset-page')).toBeVisible()
    await requestPage.getByLabel('选择资产 MOB-BORROW-001').click()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(requestPage.locator('.mobile-self-service-form')).toBeVisible()
    await expect(operatorRow).toContainText('周洲')
    await expect(requestPage.getByRole('button', { name: /经办人/ })).toHaveCount(0)
  })

  test('退还和交接沿用全页表单，并各自限制本人可操作资产', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assets: [
        {
          id: 'MOB-RETURN-MINE', name: '本人领用笔记本', status: '领用', category: 'IT设备', type: '设备',
          owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', company: '示例公司', location: '杭州仓库', custodian: '管理员',
          model: 'M-1', brand: '测试品牌', sn: 'MOB-SN-RETURN-MINE', assetTag: '', supplier: '测试供应商',
          price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
        },
        {
          id: 'MOB-RETURN-OTHER', name: '他人领用笔记本', status: '领用', category: 'IT设备', type: '设备',
          owner: '其他员工', ownerSubject: 'E2E002', department: '研发部', company: '示例公司', location: '杭州仓库', custodian: '管理员',
          model: 'M-2', brand: '测试品牌', sn: 'MOB-SN-RETURN-OTHER', assetTag: '', supplier: '测试供应商',
          price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
        },
        {
          id: 'MOB-HANDOVER-MINE', name: '本人借用显示器', status: '借用中', category: 'IT设备', type: '设备',
          owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', company: '示例公司', location: '杭州仓库', custodian: '管理员',
          model: 'M-3', brand: '测试品牌', sn: 'MOB-SN-HANDOVER-MINE', assetTag: '', supplier: '测试供应商',
          price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
        }
      ]
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '工作台', exact: true }).click()

    await page.getByRole('button', { name: '资产退还', exact: true }).click()
    const returnPage = page.locator('.mobile-self-service-page')
    await expect(returnPage).toBeVisible()
    await expect(returnPage.locator('.el-dialog')).toHaveCount(0)
    await expect(returnPage.locator('.mobile-self-service-row-static').filter({ hasText: '退库人' })).toContainText('测试管理员')
    const returnOperator = returnPage.locator('.mobile-self-service-row-static').filter({ hasText: '经办人' })
    await expect(returnOperator).toContainText('选择资产后自动带出')
    await expect(returnPage.getByRole('button', { name: /经办人/ })).toHaveCount(0)
    await returnPage.getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(returnPage.getByText('资产编码：MOB-RETURN-MINE', { exact: true })).toBeVisible()
    await expect(returnPage.getByText('资产编码：MOB-RETURN-OTHER', { exact: true })).toHaveCount(0)
    await returnPage.getByLabel('选择资产 MOB-RETURN-MINE').click()
    await returnPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(returnPage.locator('.mobile-self-service-form')).toBeVisible()
    await expect(returnOperator).toContainText('周洲')

    await page.goBack()
    await expect(page.getByRole('button', { name: '资产交接', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '资产交接', exact: true }).click()
    const handoverPage = page.locator('.mobile-self-service-page')
    await expect(handoverPage).toBeVisible()
    const handoverOperator = handoverPage.locator('.mobile-self-service-row-static').filter({ hasText: '经办人' })
    await expect(handoverOperator).toContainText('选择资产后自动带出')
    await expect(handoverPage.getByRole('button', { name: /经办人/ })).toHaveCount(0)
    await handoverPage.getByRole('button', { name: /接收人/ }).click()
    const receiverPicker = page.getByRole('dialog', { name: '选择接收人' })
    await receiverPicker.getByPlaceholder('搜索姓名、工号或邮箱').fill('员工2')
    await receiverPicker.getByRole('button', { name: /^员工2\s/ }).click()
    await expect(handoverPage.getByText('员工2', { exact: true })).toBeVisible()
    await expect(handoverPage.locator('.mobile-self-service-row-static').filter({ hasText: '接收公司' })).toContainText('示例公司')
    await expect(handoverPage.locator('.mobile-self-service-row-static').filter({ hasText: '接收部门' })).toContainText('综合部')
    await handoverPage.getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(handoverPage.getByText('资产编码：MOB-RETURN-MINE', { exact: true })).toBeVisible()
    await expect(handoverPage.getByText('资产编码：MOB-HANDOVER-MINE', { exact: true })).toBeVisible()
    await expect(handoverPage.getByText('资产编码：MOB-RETURN-OTHER', { exact: true })).toHaveCount(0)
    await handoverPage.getByLabel('选择资产 MOB-HANDOVER-MINE').click()
    await handoverPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(handoverPage.locator('.mobile-self-service-form')).toBeVisible()
    await expect(handoverOperator).toContainText('周洲')
  })

  test('没有本人借用资产时，借用归还不提供资产选择', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assets: [{
        id: 'MOB-BORROW-OTHER', name: '他人借用设备', status: '借用中', category: 'IT设备', type: '设备',
        owner: '其他员工', ownerSubject: 'E2E002', department: '研发部', company: '示例公司', location: '杭州仓库', custodian: '管理员',
        model: 'M-1', brand: '测试品牌', sn: 'MOB-SN-BORROW-OTHER', assetTag: '', supplier: '测试供应商',
        price: 5000, purchaseDate: '2026-07-01', warrantyDate: '', note: '', lifecycle: []
      }]
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '借用归还', exact: true }).click()

    const requestPage = page.locator('.mobile-self-service-page')
    const addAsset = requestPage.getByRole('button', { name: '添加资产', exact: true })
    await expect(requestPage).toBeVisible()
    await expect(requestPage.locator('.el-dialog')).toHaveCount(0)
    await expect(addAsset).toBeDisabled()
    await expect(requestPage.locator('.mobile-self-service-row-static').filter({ hasText: '归还人' })).toContainText('测试管理员')
  })

  test('手机入口进入已认证的管理工作台并保持内容可见', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assets: [{
        id: 'MOB-001', name: '移动端测试笔记本', status: '领用', category: 'IT设备', type: '设备',
        owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', company: '示例公司',
        location: '杭州仓库', custodian: '管理员', model: 'M-1', brand: '测试品牌', sn: 'MOB-SN-001',
        assetTag: '', supplier: '测试供应商', price: 5000, purchaseDate: '2026-07-01',
        warrantyDate: '2029-07-01', note: '', lifecycle: []
      }, {
        id: 'MOB-RETURN-OTHER', name: '同事领用显示器', status: '领用', category: '显示器', type: '设备',
        owner: '其他同事', ownerSubject: 'E2E002', department: '产品部', company: '示例公司',
        location: '上海办公室', custodian: '管理员', model: 'M-2', brand: '测试品牌', sn: 'MOB-SN-RETURN-OTHER',
        assetTag: '', supplier: '测试供应商', price: 2400, purchaseDate: '2026-07-02',
        warrantyDate: '2029-07-02', note: '', lifecycle: []
      }, {
        id: 'MOB-BORROWED-001', name: '移动端借用投影仪', status: '借用中', category: '投影仪', type: '设备',
        owner: '借用员工', ownerSubject: 'E2E003', department: '产品部', company: '示例公司',
        location: '上海办公室', custodian: '管理员', model: 'P-1', brand: '测试品牌', sn: 'MOB-SN-BORROWED',
        assetTag: '', supplier: '测试供应商', price: 3800, purchaseDate: '2026-07-03',
        warrantyDate: '2029-07-03', note: '', lifecycle: []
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
    const approvalHeading = page.getByRole('heading', { name: '待处理审批', exact: true })
    const dataHeading = page.getByRole('heading', { name: '我的数据', exact: true })
    await expect(approvalHeading).toBeVisible()
    await expect(page.getByRole('heading', { name: '我的数据', exact: true })).toBeVisible()
    const [approvalBox, dataBox] = await Promise.all([approvalHeading.boundingBox(), dataHeading.boundingBox()])
    expect(approvalBox?.y).toBeLessThan(dataBox?.y || Number.POSITIVE_INFINITY)
    await expect(page.locator('.manager-mobile-home-approval-list')).toContainText('MOB-REQ-001')
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '资产总数' })).toContainText('3')
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '领用' })).toContainText('2')
    await expect(page.locator('.manager-mobile-data-card').filter({ hasText: '已处置' })).toContainText('2')
    await page.locator('.manager-mobile-data-card').filter({ hasText: '领用' }).click()
    await expect(page.locator('.manager-mobile-asset-list')).toContainText('移动端测试笔记本')
    await expect(page.locator('.manager-mobile-count')).toContainText('共 2 项领用资产')
    await page.getByRole('button', { name: '清除筛选', exact: true }).click()
    await expect(page.locator('.manager-mobile-count')).toContainText('共 3 项资产')
    const scanAlignment = await page.getByRole('button', { name: '飞书扫码查资产', exact: true }).evaluate((button) => {
      const buttonBox = button.getBoundingClientRect()
      const iconBox = button.querySelector('.el-icon')?.getBoundingClientRect()
      return iconBox ? {
        horizontal: Math.abs((iconBox.left + iconBox.width / 2) - (buttonBox.left + buttonBox.width / 2)),
        vertical: Math.abs((iconBox.top + iconBox.height / 2) - (buttonBox.top + buttonBox.height / 2))
      } : null
    })
    expect(scanAlignment?.horizontal).toBeLessThanOrEqual(0.5)
    expect(scanAlignment?.vertical).toBeLessThanOrEqual(0.5)
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await expect(page.locator('.mobile-app')).toBeVisible()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至管理端', exact: true }).click()
    await expect(page.locator('.manager-mobile-app')).toBeVisible()
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await expect(page.getByRole('heading', { name: '资产分配', exact: true })).toBeVisible()
    for (const label of ['资产清单', '资产入库', '资产盘点', '资产处置', '领用', '领用退库', '交接', '借用', '借用归还', '审批处理']) {
      await expect(page.getByRole('button', { name: label === '审批处理' ? /^审批处理\s*\d*$/ : label, exact: true })).toBeVisible()
    }
    await page.getByRole('button', { name: '领用', exact: true }).click()
    await expect(page.locator('.manager-mobile-receive-page')).toContainText('移动端测试笔记本')
    await expect(page.locator('.manager-mobile-received-return').first()).toBeVisible()
    await page.getByRole('button', { name: '新增', exact: true }).click()
    await expect(page.locator('.mobile-self-service-page')).toBeVisible()
    await expect(page.locator('.mobile-self-service-page').getByText('领用人', { exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '新增', exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '资产清单', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '领用退库', exact: true }).click()
    await expect(page.locator('.manager-mobile-return-page')).toContainText('当前已退库 1 项资产')
    await expect(page.locator('.manager-mobile-returned-list')).toContainText('TK-001')
    await expect(page.locator('.manager-mobile-operation-tabs')).toHaveCount(0)
    await page.getByRole('button', { name: '新增', exact: true }).click()
    await expect(page.locator('.mobile-self-service-page')).toBeVisible()
    await expect(page.locator('.mobile-self-service-page')).toHaveAttribute('aria-label', '新增退库单')
    await expect(page.locator('.mobile-self-service-page').getByText('退库人', { exact: true })).toBeVisible()
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(page.getByText('资产编码：MOB-001', { exact: true })).toBeVisible()
    await expect(page.getByText('资产编码：MOB-RETURN-OTHER', { exact: true })).toBeVisible()
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '确定', exact: true }).click()
    await page.goBack()
    await expect(page.getByRole('button', { name: '新增', exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '资产清单', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '交接', exact: true }).click()
    await expect(page.locator('.manager-mobile-handover-page')).toContainText('交接记录 1 项资产')
    await expect(page.locator('.manager-mobile-handover-list')).toContainText('JJ-001')
    await expect(page.locator('.manager-mobile-operation-tabs')).toHaveCount(0)
    await page.getByRole('button', { name: '新增', exact: true }).click()
    await expect(page.locator('.mobile-self-service-page')).toHaveAttribute('aria-label', '新增交接单')
    await expect(page.locator('.mobile-self-service-page').getByText('可交接资产', { exact: true })).toBeVisible()
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(page.locator('.mobile-request-asset-page')).toHaveAttribute('aria-label', '选择可交接资产')
    await expect(page.getByText('可交接资产：3', { exact: true })).toBeVisible()
    await expect(page.getByText('资产编码：MOB-001', { exact: true })).toBeVisible()
    await expect(page.getByText('资产编码：MOB-RETURN-OTHER', { exact: true })).toBeVisible()
    await expect(page.getByText('资产编码：MOB-BORROWED-001', { exact: true })).toBeVisible()
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '确定', exact: true }).click()
    await page.goBack()
    await expect(page.getByRole('button', { name: '新增', exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '资产清单', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '借用', exact: true }).click()
    await expect(page.locator('.manager-mobile-borrow-page')).toContainText('当前已借用 1 项资产')
    await expect(page.locator('.manager-mobile-borrowed-list')).toContainText('移动端借用投影仪')
    await expect(page.locator('.manager-mobile-borrow-create')).toBeVisible()
    await page.getByRole('button', { name: '新增', exact: true }).click()
    await expect(page.locator('.mobile-self-service-page')).toHaveAttribute('aria-label', '资产借用')
    await expect(page.locator('.mobile-self-service-page').getByText('借用人', { exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '新增', exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '资产清单', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '借用归还', exact: true }).click()
    await expect(page.locator('.manager-mobile-borrow-return-page')).toContainText('已归还 1 项资产')
    await expect(page.locator('.manager-mobile-borrow-return-list')).toContainText('GH-002')
    await expect(page.locator('.manager-mobile-operation-tabs')).toHaveCount(0)
    await page.getByRole('button', { name: '新增', exact: true }).click()
    await expect(page.locator('.mobile-self-service-page')).toHaveAttribute('aria-label', '资产归还')
    await expect(page.locator('.mobile-self-service-page').getByText('归还人', { exact: true })).toBeVisible()
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '添加资产', exact: true }).click()
    await expect(page.getByText('资产编码：MOB-BORROWED-001', { exact: true })).toBeVisible()
    await expect(page.getByText('资产编码：MOB-001', { exact: true })).toHaveCount(0)
    await expect(page.getByText('资产编码：MOB-RETURN-OTHER', { exact: true })).toHaveCount(0)
    await page.locator('.mobile-self-service-page').getByRole('button', { name: '确定', exact: true }).click()
    await page.goBack()
    await expect(page.getByRole('button', { name: '新增', exact: true })).toBeVisible()
    await page.goBack()
    await expect(page.getByRole('button', { name: '资产清单', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '资产清单', exact: true }).click()
    await expect(page.getByText('移动端测试笔记本', { exact: true })).toBeVisible()
    await expect(page.getByRole('navigation', { name: '管理端导航' })).toBeVisible()
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: /^审批处理\s*\d*$/ }).click()
    await expect(page.locator('.manager-mobile-approval-list')).toBeVisible()
    await expect(page.locator('.manager-mobile-approval-list')).toContainText('MOB-REQ-001')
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

  test('签字详情返回时先关闭详情并留在签字页', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assetOperations: [{
        id: 'JJ-MOBILE-SIGN', type: 'HANDOVER', assetId: 'AST-0001', assetName: '测试笔记本',
        assetCode: 'AST-0001', status: '待签字', date: '2026-11-20',
        operator: '管理员', party: '张三', partySubject: 'sub-1', canSign: true
      }]
    })
    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '我的', exact: true }).click()
    await page.getByRole('button', { name: '切换至员工端', exact: true }).click()
    await page.getByRole('navigation', { name: '移动端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: /^我的签字/ }).click()

    const card = page.locator('.employee-signature-mobile-card').first()
    await expect(card).toBeVisible()
    await card.getByRole('button', { name: '查看详情', exact: true }).click()
    const drawer = page.locator('.el-drawer:visible')
    await expect(drawer).toContainText('JJ-MOBILE-SIGN')

    await page.goBack()
    await expect(drawer).toBeHidden()
    await expect(page.locator('.employee-signature-page--mobile')).toBeVisible()

    await page.goBack()
    await expect(page.locator('.employee-signature-page--mobile')).toBeHidden()
    await expect(page.getByRole('navigation', { name: '移动端导航' })).toBeVisible()
  })

  test('飞书交接通知直达移动端交接记录并显示未完成单据', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      assetOperations: [
        { id: 'JJ-CARD-PENDING', type: 'HANDOVER', assetId: 'AST-0001', assetName: '测试笔记本', assetCode: 'AST-0001', status: '待签字', date: '2026-11-24', operator: '管理员', party: '李四', company: '示例公司', department: '研发部', location: '研发办公室' },
        { id: 'JJ-CARD-REJECTED', type: 'HANDOVER', assetId: 'AST-0002', assetName: '测试显示器', assetCode: 'AST-0002', status: '已打回', date: '2026-11-23', operator: '管理员', party: '王五', company: '示例公司', department: '研发部', location: '研发办公室' },
        { id: 'JJ-CARD-DONE', type: 'HANDOVER', assetId: 'AST-0003', assetName: '测试显示器', assetCode: 'AST-0003', status: '已完成', date: '2026-11-22', operator: '管理员', party: '赵六', company: '示例公司', department: '研发部', location: '研发办公室' }
      ]
    })
    await page.goto('/assets/handover')
    await expect(page.locator('.manager-mobile-handover-page')).toBeVisible()
    await expect(page.locator('.manager-mobile-count')).toContainText('交接记录 3 项资产')
    const list = page.locator('.manager-mobile-handover-list')
    await expect(list).toContainText('JJ-CARD-PENDING')
    await expect(list).toContainText('待签字')
    await expect(list).toContainText('JJ-CARD-REJECTED')
    await expect(list).toContainText('已打回')
    await expect(list).toContainText('JJ-CARD-DONE')
    await expect(page).toHaveURL(/\/m$/)
  })

  test('飞书申请通知直达移动端审批处理', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await installApiMocks(page, {
      approvals: [{ id: 'REQ-CARD-001', type: '资产交接', applicant: '李四', asset: '测试笔记本', status: '待审批', date: '2026-11-24' }]
    })
    await page.goto('/requests')
    await expect(page.locator('.manager-mobile-approval-list')).toContainText('REQ-CARD-001')
    await expect(page).toHaveTitle('审批处理')
    await expect(page).toHaveURL(/\/m$/)
  })

  test('经理端领用提交后无需刷新即显示在已领用列表', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await page.addInitScript(() => {
      ;(window as Window & { __assetPortalReloadMarker?: string }).__assetPortalReloadMarker = 'kept'
    })
    const available = {
      id: 'MOB-RECEIVE-001', name: '移动端领用回归笔记本', status: '空闲', category: 'IT设备', type: '设备',
      owner: '', ownerSubject: '', department: '', company: '示例公司', location: '杭州仓库', custodian: '管理员',
      assetCode: 'MOB-RECEIVE-001', brand: '测试品牌', model: 'R-1', sn: 'MOB-RECEIVE-SN', assetTag: '',
      supplier: '测试供应商', price: 5200, purchaseDate: '2026-12-01', warrantyDate: '', note: '', lifecycle: []
    }
    const received = {
      ...available, status: '领用', owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', receiveDate: '2026-12-04'
    }
    await installApiMocks(page, { assets: [available] })
    let receivedCreated = false
    await page.route((url) => url.pathname === '/api/business-data/requests', async (route) => {
      if (route.request().method() !== 'POST') return route.fallback()
      receivedCreated = true
      await route.fulfill({ status: 201, json: {
        item: { id: 'REQ-MOB-RECEIVE', type: '资产领用', status: '已同意', applicant: '测试管理员', asset: available.name, details: { assetIds: [available.id] } }
      } })
    })
    await page.route((url) => url.pathname === '/api/assets', async (route) => {
      if (route.request().method() !== 'GET' || !receivedCreated) return route.fallback()
      await route.fulfill({ json: { items: [received], total: 1, version: '2026-12-04T00:00:00Z' } })
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '领用', exact: true }).click()
    await expect(page.locator('.manager-mobile-receive-page')).toBeVisible()
    await expect(page.locator('.manager-mobile-count')).toContainText('当前已领用 0 项资产')
    await page.locator('.manager-mobile-receive-create').click()

    const requestPage = page.locator('.mobile-self-service-page')
    await expect(requestPage).toHaveAttribute('aria-label', '资产领用')
    await requestPage.getByRole('button', { name: /所在位置/ }).click()
    await page.getByRole('dialog', { name: '选择所在位置' }).getByRole('button', { name: '杭州仓库', exact: true }).click()
    await requestPage.getByRole('button', { name: '添加资产', exact: true }).click()
    await requestPage.getByLabel(`选择资产 ${available.id}`).click()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(requestPage.locator('.mobile-self-service-form')).toBeVisible()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()

    await expect(requestPage).toBeHidden()
    await expect(page.locator('.manager-mobile-count')).toContainText('当前已领用 1 项资产')
    await expect(page.locator('.manager-mobile-received-list')).toContainText(available.id)
    await expect(page.locator('.manager-mobile-received-list')).toContainText(available.name)
    await expect(page.locator('.manager-mobile-received-list')).toContainText('测试管理员')
    expect(await page.evaluate(() => (window as Window & { __assetPortalReloadMarker?: string }).__assetPortalReloadMarker)).toBe('kept')
  })

  test('经理端退库提交后无需刷新即显示在已退库列表', async ({ page, isMobile }) => {
    test.skip(!isMobile, '仅在移动端项目执行')
    await page.addInitScript(() => {
      ;(window as Window & { __assetPortalReloadMarker?: string }).__assetPortalReloadMarker = 'kept'
    })
    const assigned = {
      id: 'MOB-RETURN-001', name: '移动端退库回归笔记本', status: '领用', category: 'IT设备', type: '设备',
      owner: '测试管理员', ownerSubject: 'E2E001', department: '研发部', company: '示例公司', location: '研发办公室',
      custodian: '管理员', assetCode: 'MOB-RETURN-001', brand: '测试品牌', model: 'T-1', sn: 'MOB-RETURN-SN',
      assetTag: '', supplier: '测试供应商', price: 4800, purchaseDate: '2026-12-01', warrantyDate: '', note: '', lifecycle: []
    }
    await installApiMocks(page, { assets: [assigned], assetOperations: [] })
    let returned = false
    const returnRecord = {
      id: 'TK-MOB-RETURN', type: 'RETURN', assetId: assigned.id, assetName: assigned.name, assetCode: assigned.assetCode,
      assetCategory: assigned.category, status: '已完成', date: '2026-12-04', operator: '测试管理员',
      party: '测试管理员', company: '示例公司', department: '研发部', location: '杭州仓库'
    }
    await page.route((url) => url.pathname === '/api/business-data/requests', async (route) => {
      if (route.request().method() !== 'POST') return route.fallback()
      returned = true
      await route.fulfill({ status: 201, json: {
        item: { id: 'REQ-MOB-RETURN', type: '资产退还', status: '已同意', applicant: '测试管理员', asset: assigned.name, details: { assetIds: [assigned.id] } }
      } })
    })
    await page.route((url) => url.pathname === '/api/assets', async (route) => {
      if (route.request().method() !== 'GET' || !returned) return route.fallback()
      await route.fulfill({ json: {
        items: [{ ...assigned, status: '空闲', owner: '未分配', ownerSubject: '', department: '', location: '杭州仓库' }],
        total: 1,
        version: '2026-12-04T00:00:00Z'
      } })
    })
    await page.route((url) => url.pathname === '/api/asset-operations', async (route) => {
      if (route.request().method() !== 'GET' || !returned) return route.fallback()
      await route.fulfill({ json: { items: [returnRecord], total: 1, page: 1, size: 500 } })
    })

    await page.goto('/')
    await page.getByRole('navigation', { name: '管理端导航' }).getByRole('button', { name: '工作台', exact: true }).click()
    await page.getByRole('button', { name: '领用退库', exact: true }).click()
    await expect(page.locator('.manager-mobile-return-page')).toBeVisible()
    await expect(page.locator('.manager-mobile-count')).toContainText('当前已退库 0 项资产')
    await page.locator('.manager-mobile-return-create').click()

    const requestPage = page.locator('.mobile-self-service-page')
    await expect(requestPage).toHaveAttribute('aria-label', '新增退库单')
    await requestPage.getByRole('button', { name: /退库后位置/ }).click()
    await page.getByRole('dialog', { name: '选择所在位置' }).getByRole('button', { name: '杭州仓库', exact: true }).click()
    await requestPage.getByRole('button', { name: '添加资产', exact: true }).click()
    await requestPage.getByLabel(`选择资产 ${assigned.id}`).click()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()
    await expect(requestPage.locator('.mobile-self-service-form')).toBeVisible()
    await requestPage.getByRole('button', { name: '确定', exact: true }).click()

    await expect(requestPage).toBeHidden()
    await expect(page.locator('.manager-mobile-count')).toContainText('当前已退库 1 项资产')
    await expect(page.locator('.manager-mobile-returned-list')).toContainText(returnRecord.id)
    await expect(page.locator('.manager-mobile-returned-list')).toContainText(assigned.name)
    expect(await page.evaluate(() => (window as Window & { __assetPortalReloadMarker?: string }).__assetPortalReloadMarker)).toBe('kept')
  })
})
