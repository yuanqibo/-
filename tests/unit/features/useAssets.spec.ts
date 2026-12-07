import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { displayAssetOwner, type AssetOperationRecord, type AssetRecord } from '../../../src/features/assets/types/assets'

const asset = (id: string, name: string, status = '闲置'): AssetRecord => ({
  id, name, status, category: 'IT设备', type: '设备', owner: '未分配', department: '', company: '示例公司', location: '仓库', custodian: '管理员', model: '', brand: '', sn: '', assetTag: '', supplier: '', price: 0, purchaseDate: '2026-07-19', warrantyDate: ''
})

const deferred = <T>() => {
  let resolve!: (value: T) => void
  let reject!: (error: unknown) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}

const operation = (id: string): AssetOperationRecord => ({ id, type: 'RECEIVE', assetId: 'AST-1' })

const api = vi.hoisted(() => ({
  createAsset: vi.fn(), copyAsset: vi.fn(), createStocktake: vi.fn(), fetchAssetCatalog: vi.fn(), fetchAssetChanges: vi.fn(), fetchAssetOperations: vi.fn(), fetchRecentAssetOperations: vi.fn(), fetchBusinessData: vi.fn(), fetchPortalStore: vi.fn(), importAssets: vi.fn(), runAssetCommand: vi.fn(), saveAssetCodeSettings: vi.fn(), saveCatalog: vi.fn(), saveLabelSettings: vi.fn(), updateStocktake: vi.fn(), reviewStocktakeAssets: vi.fn(), submitEmployeeStocktake: vi.fn()
}))
vi.mock('../../../src/features/assets/api/assets.api', () => api)

import { resetAssetLocalOverrides, useAssets } from '../../../src/features/assets/composables/useAssets'

describe('useAssets', () => {
  beforeEach(() => {
    resetAssetLocalOverrides()
    Object.values(api).forEach((mock) => mock.mockReset())
    api.fetchAssetCatalog.mockResolvedValue({ items: [asset('AST-1', '笔记本')], disposedCount: 0, total: 1, version: '2026-11-25T00:00:00Z' })
    api.fetchAssetChanges.mockResolvedValue({ items: [], total: 1, version: '2026-11-25T00:00:01Z' })
    api.fetchAssetOperations.mockResolvedValue([])
    api.fetchRecentAssetOperations.mockResolvedValue([])
    api.fetchBusinessData.mockResolvedValue({ values: { stocktakes: [] } })
    api.fetchPortalStore.mockResolvedValue({})
  })

  it('loads all feature sources and keeps command updates in sync', async () => {
    api.fetchAssetCatalog.mockReset()
    api.fetchAssetCatalog
      .mockResolvedValueOnce({ items: [asset('AST-1', '笔记本')], disposedCount: 2 })
    const assets = useAssets()
    await assets.load(true)
    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-1'])
    expect(assets.disposedCount.value).toBe(2)

    api.createAsset.mockResolvedValue(asset('AST-2', '显示器'))
    await assets.create({ name: '显示器', category: 'IT设备', location: '仓库' })
    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-2', 'AST-1'])

    api.runAssetCommand.mockResolvedValue([{ ...asset('AST-1', '笔记本', '领用'), owner: '张三' }])
    await assets.command('receive', ['AST-1'], { receiver: '张三' })
    expect(assets.assets.value.find((item) => item.id === 'AST-1')).toMatchObject({ status: '领用', owner: '张三' })
    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(1)

    api.runAssetCommand.mockResolvedValue([])
    await assets.command('delete', ['AST-2'], {})
    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-1'])
    expect(assets.disposedCount.value).toBe(2)
  })

  it('surfaces failed primary asset loading', async () => {
    api.fetchAssetCatalog.mockRejectedValue(new Error('资产接口失败'))
    const assets = useAssets()
    await assets.load(true)
    expect(assets.state.errorMessage).toBe('资产接口失败')
    expect(assets.state.loading).toBe(false)
  })

  it('downloads the full ledger once and refreshes only the latest page afterwards', async () => {
    const withDate = (id: string, createdAt: string): AssetOperationRecord =>
      ({ id, type: 'RECEIVE', assetId: 'AST-1', createdAt })
    api.fetchAssetOperations.mockResolvedValueOnce([
      withDate('OP-OLD', '2026-11-24T00:00:00Z'),
      withDate('OP-NEW', '2026-11-25T00:00:00Z')
    ])
    const assets = useAssets()
    await assets.load(true)
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-OLD', 'OP-NEW'])

    api.fetchRecentAssetOperations.mockResolvedValueOnce([withDate('OP-LATEST', '2026-11-26T00:00:00Z')])
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '领用')])
    await assets.command('receive', ['AST-1'], { receiver: '张三' }, { optimistic: true, awaitCommit: true })

    expect(api.fetchAssetOperations).toHaveBeenCalledTimes(1)
    expect(api.fetchRecentAssetOperations).toHaveBeenCalledTimes(1)
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-LATEST', 'OP-NEW', 'OP-OLD'])
  })

  it('reuses a fresh in-flight ledger refresh instead of replacing it on every poll', async () => {
    const assets = useAssets()
    await assets.load(true)
    const pending = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(pending.promise)

    const first = assets.loadOperations(true)
    const second = assets.loadOperations(true, true, true)
    expect(api.fetchRecentAssetOperations).toHaveBeenCalledTimes(1)

    pending.resolve([operation('OP-1')])
    await Promise.all([first, second])
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-1'])
  })

  it('replaces the temporary ledger row with the committed server row', async () => {
    const assets = useAssets()
    await assets.load(true)
    api.fetchRecentAssetOperations.mockResolvedValueOnce([
      { id: 'LY202612040000000001', type: 'RECEIVE', assetId: 'AST-1', status: '已完成' }
    ])
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '领用')])

    await assets.command('receive', ['AST-1'], { receiver: '张三' }, { optimistic: true, awaitCommit: true })

    expect(assets.operations.value.map((item) => item.id)).toEqual(['LY202612040000000001'])
  })

  it('keeps the temporary return row visible while the post-command ledger read is delayed', async () => {
    const assets = useAssets()
    await assets.load(true)
    const history = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(history.promise)
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '空闲')])

    await assets.command('return', ['AST-1'], { location: '杭州仓库', date: '2026-12-07' }, { optimistic: true })
    await flushPromises()

    // The write has completed, but the ledger response is still outstanding.
    // The row must not disappear between those two events.
    expect(assets.operations.value).toHaveLength(1)
    expect(assets.operations.value[0]).toMatchObject({ type: 'RETURN', assetId: 'AST-1', optimistic: true })
    expect(assets.operations.value[0].id).toMatch(/^TK\d{8}[0-9A-F]{10}$/)

    history.resolve([{
      id: 'TK202612070000000001', type: 'RETURN', assetId: 'AST-1', status: '已完成', createdAt: '2026-12-07T02:22:34Z'
    }])
    await flushPromises()

    expect(assets.operations.value.map((item) => item.id)).toEqual(['TK202612070000000001'])
  })

  it('does not let an older return of the same asset remove the new temporary row', async () => {
    const older: AssetOperationRecord = {
      id: 'TK202611010000000001', type: 'RETURN', assetId: 'AST-1', status: '已完成', createdAt: '2026-11-01T00:00:00Z'
    }
    api.fetchAssetOperations.mockResolvedValueOnce([older])
    const assets = useAssets()
    await assets.load(true)
    const history = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(history.promise)
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '空闲')])

    await assets.command('return', ['AST-1'], { location: '杭州仓库', date: '2026-12-07' }, { optimistic: true })
    await flushPromises()
    history.resolve([older])
    await flushPromises()

    // The latest page only contains the historical return. It must not be
    // treated as the committed result of the new command.
    expect(assets.operations.value.map((item) => item.id)).toContain(older.id)
    expect(assets.operations.value.some((item) => item.optimistic === true)).toBe(true)

    const committed: AssetOperationRecord = {
      id: 'TK202612070000000002', type: 'RETURN', assetId: 'AST-1', status: '已完成', createdAt: '2026-12-07T02:23:00Z'
    }
    api.fetchRecentAssetOperations.mockResolvedValueOnce([committed, older])
    await assets.loadOperations(true, true, true)

    expect(assets.operations.value.map((item) => item.id)).toEqual([committed.id, older.id])
  })

  it('completes a command while the history refresh is still pending', async () => {
    const assets = useAssets()
    await assets.load(true)
    const history = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(history.promise)
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '领用')])

    await assets.command('receive', ['AST-1'], { receiver: '张三' })

    expect(assets.assets.value[0].status).toBe('领用')
    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(1)
    expect(assets.state.loading).toBe(false)
    history.resolve([operation('OP-1')])
    await flushPromises()
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-1'])
  })

  it('keeps an explicit submission pending until the write and ledger refresh settle', async () => {
    const assets = useAssets()
    await assets.load(true)
    const history = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(history.promise)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    let settled = false
    const submission = assets.command('receive', ['AST-1'], { receiver: '张三' }, {
      optimistic: true,
      awaitCommit: true
    }).then(() => { settled = true })
    await flushPromises()

    expect(assets.assets.value[0].status).toBe('领用')
    expect(settled).toBe(false)

    request.resolve([asset('AST-1', '笔记本', '领用')])
    await flushPromises()
    expect(settled).toBe(false)

    history.resolve([operation('OP-1')])
    await submission
    expect(settled).toBe(true)
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-1'])
  })

  it('keeps the newest history when consecutive command refreshes finish out of order', async () => {
    const assets = useAssets()
    await assets.load(true)
    const older = deferred<AssetOperationRecord[]>()
    const newer = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
    api.runAssetCommand.mockResolvedValueOnce([asset('AST-1', '笔记本', '领用')])
      .mockResolvedValueOnce([asset('AST-1', '笔记本', '空闲')])

    await assets.command('receive', ['AST-1'], { receiver: '张三' })
    await assets.command('return', ['AST-1'], {})
    newer.resolve([operation('OP-2'), operation('OP-1')])
    await flushPromises()
    older.resolve([operation('OP-1')])
    await flushPromises()

    expect(assets.assets.value[0].status).toBe('空闲')
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-2', 'OP-1'])
  })

  it('shows a borrow immediately and tracks the borrow operation', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('borrow', ['AST-1'], {
      borrower: '李四', borrowerSubject: 'user:lisi', location: '杭州公司 / 五楼',
      date: '2026-11-13', expectedReturnDate: '2026-12-01', operator: '管理员'
    }, { optimistic: true })

    expect(assets.assets.value[0]).toMatchObject({
      status: '借用', owner: '李四', ownerSubject: 'user:lisi', expectedReturnDate: '2026-12-01'
    })
    expect(assets.operations.value[0]).toMatchObject({ type: 'BORROW', status: '待归还', party: '李四' })

    request.resolve([{ ...asset('AST-1', '笔记本', '借用'), owner: '李四', ownerSubject: 'user:lisi' }])
    await flushPromises()
  })

  it('extends a borrow immediately in both the asset and the operation history', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [{ ...asset('AST-1', '笔记本', '借用'), owner: '李四', expectedReturnDate: '2026-12-01' }], disposedCount: 0 })
    api.fetchAssetOperations.mockResolvedValueOnce([{ id: 'JY202611130000000001', type: 'BORROW', assetId: 'AST-1', status: '待归还', expectedReturnDate: '2026-12-01' }])
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('borrow-delay', ['AST-1'], { expectedReturnDate: '2026-12-31' }, { optimistic: true })

    expect(assets.assets.value[0].expectedReturnDate).toBe('2026-12-31')
    expect(assets.operations.value[0].expectedReturnDate).toBe('2026-12-31')
    request.resolve([])
    await flushPromises()
  })

  it('completes a signature immediately and moves the pending operation forward', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [{ ...asset('AST-1', '笔记本', '领用待签字'), owner: '王五' }], disposedCount: 0 })
    api.fetchAssetOperations.mockResolvedValueOnce([{ id: 'LY202611130000000001', type: 'RECEIVE', assetId: 'AST-1', status: '待签字' }])
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('receipt-sign', ['AST-1'], { signatureImage: 'data:image/png;base64,AA==' }, { optimistic: true })

    expect(assets.assets.value[0].status).toBe('领用')
    expect(assets.operations.value[0]).toMatchObject({ type: 'RECEIVE', status: '已签字' })
    request.resolve([{ ...asset('AST-1', '笔记本', '领用'), owner: '王五' }])
    await flushPromises()
  })

  it('restores the pre-receipt asset and operation when a signature is rejected', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [{
      ...asset('AST-1', '笔记本', '领用待签字'),
      owner: '王五', ownerSubject: 'user:wangwu', location: '杭州公司 / 五楼',
      handoverPreviousStatus: '空闲', handoverPreviousOwner: '未分配', handoverPreviousOwnerSubject: '',
      handoverPreviousLocation: '仓库'
    }], disposedCount: 0 })
    api.fetchAssetOperations.mockResolvedValueOnce([{ id: 'LY202611130000000001', type: 'RECEIVE', assetId: 'AST-1', status: '待签字' }])
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('receipt-reject', ['AST-1'], { reason: '信息有误', operationId: 'LY202611130000000001' }, { optimistic: true })

    expect(assets.assets.value[0]).toMatchObject({ status: '空闲', owner: '未分配', location: '仓库' })
    expect(assets.operations.value[0]).toMatchObject({ status: '已打回', rejectionReason: '信息有误' })
    request.resolve([])
    await flushPromises()
  })

  it('applies edits and removes a deleted row immediately', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    api.runAssetCommand.mockResolvedValueOnce([{ ...asset('AST-1', '新名称', '空闲'), category: '办公设备', location: '五楼' }])

    await assets.command('edit', ['AST-1'], { name: '新名称', category: '办公设备', type: '办公设备', location: '五楼' }, { optimistic: true })
    expect(assets.assets.value[0]).toMatchObject({ name: '新名称', category: '办公设备', location: '五楼' })

    api.runAssetCommand.mockResolvedValueOnce([])
    await assets.command('delete', ['AST-1'], {}, { optimistic: true })
    expect(assets.assets.value).toHaveLength(0)
    await flushPromises()
  })

  it('keeps a cancelled inbound asset in the catalog and updates its inbound order', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    api.fetchAssetOperations.mockResolvedValueOnce([{ id: 'ZCRK202611130000000001', type: 'INBOUND', assetId: 'AST-1', status: '已完成' }])
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('cancel-inbound', ['AST-1'], { operator: '管理员' }, { optimistic: true })

    expect(assets.assets.value).toHaveLength(1)
    expect(assets.assets.value[0].inboundStatus).toBe('已取消')
    expect(assets.operations.value[0].status).toBe('已取消')
    request.resolve([{ ...asset('AST-1', '笔记本', '空闲'), inboundStatus: '已取消' }])
    await flushPromises()
  })

  it('rolls back an optimistic edit when the authoritative write fails', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)
    const errors: unknown[] = []

    await assets.command('edit', ['AST-1'], { name: '临时名称', location: '五楼' }, {
      optimistic: true,
      onError: (error) => errors.push(error)
    })
    expect(assets.assets.value[0]).toMatchObject({ name: '临时名称', location: '五楼' })

    request.reject(new Error('保存失败'))
    await flushPromises()
    expect(assets.assets.value[0]).toMatchObject({ name: '笔记本', location: '仓库' })
    expect(errors).toHaveLength(1)
  })

  it('shows a return immediately and rolls it back when the authoritative write fails', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [{ ...asset('AST-1', '笔记本', '领用'), legacyStatusDisplay: '领用中', owner: '张三' }], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)
    const errors: unknown[] = []

    await assets.command('return', ['AST-1'], { location: '杭州公司', date: '2026-10-19' }, {
      optimistic: true,
      onError: (error) => errors.push(error)
    })

    expect(assets.assets.value[0]).toMatchObject({ status: '空闲', legacyStatusDisplay: '空闲', owner: '未分配', location: '杭州公司' })
    request.reject(new Error('AMS unavailable'))
    await flushPromises()
    expect(assets.assets.value[0]).toMatchObject({ status: '领用', legacyStatusDisplay: '领用中', owner: '张三' })
    expect(errors).toHaveLength(1)
  })

  it('does not let a catalog read during an optimistic return overwrite the visible row', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '领用'), legacyStatusDisplay: '领用中', owner: '张三' }],
      disposedCount: 0
    })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('return', ['AST-1'], { location: '杭州公司', date: '2026-11-13' }, { optimistic: true })
    expect(assets.assets.value[0].status).toBe('空闲')

    const readsBefore = api.fetchAssetCatalog.mock.calls.length
    await assets.loadAssets(true)
    // A forced read is allowed to reach the server, but the optimistic row
    // must still win until the authoritative command response arrives.
    expect(api.fetchAssetCatalog.mock.calls.length).toBe(readsBefore + 1)
    expect(assets.assets.value[0].status).toBe('空闲')

    request.resolve([{ ...asset('AST-1', '笔记本', '空闲'), owner: '未分配' }])
    await flushPromises()
    expect(assets.assets.value[0].status).toBe('空闲')
  })

  it('shows a receive and its ledger row immediately while the write is pending', async () => {
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)
    const errors: unknown[] = []

    await assets.command('receive', ['AST-1'], {
      receiver: '张三',
      receiverSubject: 'sub-1',
      company: '示例公司',
      department: '研发部',
      location: '杭州公司',
      date: '2026-11-06',
      note: '新领用'
    }, {
      optimistic: true,
      onError: (error) => errors.push(error)
    })

    expect(assets.assets.value[0]).toMatchObject({
      status: '领用',
      owner: '张三',
      ownerSubject: 'sub-1',
      department: '研发部',
      location: '杭州公司',
      receiveDate: '2026-11-06'
    })
    expect(assets.operations.value[0]).toMatchObject({
      type: 'RECEIVE',
      assetId: 'AST-1',
      status: '已完成',
      party: '张三',
      department: '研发部',
      location: '杭州公司'
    })

    request.reject(new Error('AMS unavailable'))
    await flushPromises()
    expect(assets.assets.value[0]).toMatchObject({ status: '闲置', owner: '未分配' })
    expect(assets.operations.value).toHaveLength(0)
    expect(errors).toHaveLength(1)
  })

  it('matches the server pending-signature status and operation id format for a receive', async () => {
    api.fetchPortalStore.mockResolvedValue({
      assetPortalSelfServiceSettingsV9: { signSettings: { assetReceive: { employeeSign: true } } }
    })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('receive', ['AST-1'], {
      receiver: '张三',
      receiverSubject: 'sub-1',
      company: '示例公司',
      department: '研发部',
      location: '杭州公司',
      date: '2026-11-06'
    }, { optimistic: true })

    expect(assets.assets.value[0]).toMatchObject({ status: '领用待签字', legacyStatusDisplay: '领用待签字' })
    expect(assets.operations.value[0]).toMatchObject({ type: 'RECEIVE', status: '待签字', party: '张三' })
    expect(assets.operations.value[0].id).toMatch(/^LY\d{8}[0-9A-F]{10}$/)

    request.resolve([])
    await flushPromises()
  })

  it('preserves existing history when a background refresh fails', async () => {
    const assets = useAssets()
    api.fetchAssetOperations.mockResolvedValueOnce([operation('OP-1')])
    await assets.load(true)
    api.fetchAssetOperations.mockRejectedValueOnce(new Error('履历接口暂时不可用'))
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '领用')])

    await assets.command('receive', ['AST-1'], { receiver: '张三' })
    await flushPromises()

    expect(assets.assets.value[0].status).toBe('领用')
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-1'])
  })

  it('applies the authoritative catalog after a command completes', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    api.runAssetCommand.mockResolvedValueOnce([{ ...asset('AST-1', '笔记本', '领用'), owner: '张三', location: '五楼' }])

    await assets.command('receive', ['AST-1'], { receiver: '张三', location: '五楼' }, { optimistic: true })
    await flushPromises()
    expect(assets.assets.value[0]).toMatchObject({ status: '领用', owner: '张三' })

    // Once the command has committed, a later full read is authoritative and
    // must be applied instead of being blocked by the optimistic grace guard.
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [{ ...asset('AST-1', '笔记本', '领用'), owner: '张三', location: '五楼' }], disposedCount: 0 })
    await assets.loadAssets(true)

    expect(assets.assets.value[0]).toMatchObject({ status: '领用', owner: '张三', location: '五楼' })
  })

  it('does not re-add a just-deleted asset from a stale catalog refresh', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    const assets = useAssets()
    await assets.load(true)
    api.runAssetCommand.mockResolvedValueOnce([])

    await assets.command('delete', ['AST-1'], {}, { optimistic: true })
    await flushPromises()
    expect(assets.assets.value).toHaveLength(0)

    api.fetchAssetCatalog.mockResolvedValueOnce({ items: [asset('AST-1', '笔记本', '空闲')], disposedCount: 0 })
    await assets.loadAssets(true)

    expect(assets.assets.value).toHaveLength(0)
  })

  it('applies only the rows returned by the delta poll', async () => {
    const assets = useAssets()
    await assets.load(true)
    expect(assets.assets.value[0]).toMatchObject({ status: '闲置' })

    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '领用'), owner: '张三' }],
      total: 1,
      version: '2026-11-25T00:00:02Z'
    })
    await assets.refreshAssetDelta()

    expect(assets.assets.value[0]).toMatchObject({ status: '领用', owner: '张三' })
    // The delta re-reads a short overlap so a write committing right after the
    // last revision is not skipped until the next full reconcile.
    expect(api.fetchAssetChanges).toHaveBeenCalledWith('2026-11-24T23:59:50.000Z')
    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(1)
  })

  it('moves a delta-updated row to the top so it is visible on the current page', async () => {
    api.fetchAssetCatalog.mockResolvedValue({
      items: [
        asset('AST-1', '笔记本', '闲置'),
        asset('AST-2', '显示器', '闲置'),
        asset('AST-3', 'ThinkPad', '领用')
      ],
      disposedCount: 0,
      total: 3,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)
    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-1', 'AST-2', 'AST-3'])

    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [{ ...asset('AST-3', 'ThinkPad', '空闲'), returnDate: '2026-12-07' }],
      total: 3,
      version: '2026-11-25T00:00:02Z'
    })
    await assets.refreshAssetDelta()

    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-3', 'AST-1', 'AST-2'])
    expect(assets.assets.value[0]).toMatchObject({ status: '空闲', returnDate: '2026-12-07' })
  })

  it('moves a committed return row to the top without waiting for a reload', async () => {
    api.fetchAssetCatalog.mockResolvedValue({
      items: [
        asset('AST-1', '笔记本', '闲置'),
        asset('AST-2', '显示器', '闲置'),
        asset('AST-3', 'ThinkPad', '领用')
      ],
      disposedCount: 0,
      total: 3,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)
    api.fetchAssetChanges.mockResolvedValue({ items: [], total: 3, version: '2026-11-25T00:00:03Z' })
    api.runAssetCommand.mockResolvedValue([
      { ...asset('AST-3', 'ThinkPad', '空闲'), returnDate: '2026-12-07' }
    ])

    await assets.command('return', ['AST-3'], { location: '杭州公司', date: '2026-12-07' })
    await flushPromises()

    expect(assets.assets.value.map((item) => item.id)).toEqual(['AST-3', 'AST-1', 'AST-2'])
    expect(assets.assets.value[0]).toMatchObject({ status: '空闲', returnDate: '2026-12-07' })
  })

  it('drops stale offboarding fields when a command response removes them', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{
        ...asset('AST-1', '笔记本', '领用'),
        owner: '沈宇', ownerSubject: 'u-old', ownerIsOffboarded: true, legacyOwnerJobStatus: 2
      }],
      disposedCount: 0,
      total: 1,
      version: '2026-11-25T00:00:00Z'
    })
    api.fetchAssetChanges.mockResolvedValue({ items: [], total: 1, version: '2026-11-25T00:00:01Z' })
    const assets = useAssets()
    await assets.load(true)
    expect(assets.assets.value[0]).toMatchObject({ ownerIsOffboarded: true, legacyOwnerJobStatus: 2 })

    api.runAssetCommand.mockResolvedValue([{
      ...asset('AST-1', '笔记本', '领用'),
      owner: '王鸣成', ownerSubject: 'u-new', department: '研发部'
    }])
    await assets.command('receive', ['AST-1'], {
      receiver: '王鸣成', receiverSubject: 'u-new', location: '杭州公司', date: '2026-12-07'
    })
    await flushPromises()

    expect(assets.assets.value[0].ownerIsOffboarded).toBeUndefined()
    expect(assets.assets.value[0].legacyOwnerJobStatus).toBeUndefined()
    expect(displayAssetOwner(assets.assets.value[0])).toBe('王鸣成')
  })

  it('drops the previous owner offboarding flags from the optimistic receive row', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{
        ...asset('AST-1', '笔记本', '领用'),
        owner: '沈宇', ownerSubject: 'u-old', ownerIsOffboarded: true, legacyOwnerJobStatus: 2
      }],
      disposedCount: 0,
      total: 1,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)

    const pending = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValueOnce(pending.promise)
    await assets.command('receive', ['AST-1'], {
      receiver: '王鸣成', receiverSubject: 'u-new', location: '杭州公司', date: '2026-12-07'
    }, { optimistic: true })

    const optimisticRow = assets.assets.value[0]
    expect(optimisticRow.owner).toBe('王鸣成')
    expect(optimisticRow.ownerIsOffboarded).toBeUndefined()
    expect(optimisticRow.legacyOwnerJobStatus).toBeUndefined()
    expect(displayAssetOwner(optimisticRow)).toBe('王鸣成')

    pending.resolve([{
      ...asset('AST-1', '笔记本', '领用'),
      owner: '王鸣成', ownerSubject: 'u-new', department: '研发部'
    }])
    await flushPromises()
  })

  it('drops stale offboarding fields after a full catalog refresh', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{
        ...asset('AST-1', '笔记本', '领用'),
        owner: '沈宇', ownerSubject: 'u-old', ownerIsOffboarded: true, legacyOwnerJobStatus: 2
      }],
      disposedCount: 0,
      total: 1,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)

    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{
        ...asset('AST-1', '笔记本', '领用'),
        owner: '王鸣成', ownerSubject: 'u-new', department: '研发部'
      }],
      disposedCount: 0,
      total: 1,
      version: '2026-11-25T00:00:02Z'
    })
    await assets.loadAssets(true)

    expect(assets.assets.value[0].ownerIsOffboarded).toBeUndefined()
    expect(assets.assets.value[0].legacyOwnerJobStatus).toBeUndefined()
    expect(displayAssetOwner(assets.assets.value[0])).toBe('王鸣成')
  })

  it('falls back to a full catalog read when the delta reports a different total', async () => {
    const assets = useAssets()
    await assets.load(true)
    api.fetchAssetChanges.mockResolvedValueOnce({ items: [], total: 2, version: '2026-11-25T00:00:03Z' })
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [asset('AST-1', '笔记本'), asset('AST-2', '显示器')],
      disposedCount: 0,
      total: 2,
      version: '2026-11-25T00:00:03Z'
    })
    await assets.refreshAssetDelta()

    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(2)
    expect(assets.assets.value).toHaveLength(2)
  })

  it('re-reads the scoped catalog when the server withholds deltas for a non-manager', async () => {
    const assets = useAssets()
    await assets.load(true)
    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [], total: 0, version: '2026-11-25T00:00:04Z', skipDelta: true
    })
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [asset('AST-1', '笔记本', '已退库')], disposedCount: 0, version: '2026-11-25T00:00:04Z'
    })

    await assets.refreshAssetDelta(true)

    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(2)
    expect(assets.assets.value[0]).toMatchObject({ status: '已退库' })
  })

  it('keeps refreshing other rows while an optimistic command is still pending', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [asset('AST-1', '笔记本', '空闲'), asset('AST-2', '显示器', '空闲')],
      disposedCount: 0,
      total: 2,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('receive', ['AST-1'], {
      receiver: '张三', receiverSubject: 'sub-1', location: '杭州公司', date: '2026-12-04'
    }, { optimistic: true })

    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [asset('AST-1', '笔记本', '空闲'), asset('AST-2', '显示器', '领用')],
      total: 2,
      version: '2026-11-25T00:00:01Z'
    })
    await assets.refreshAssetDelta()

    expect(assets.assets.value.find((item) => item.id === 'AST-1')).toMatchObject({ status: '领用', owner: '张三' })
    expect(assets.assets.value.find((item) => item.id === 'AST-2')).toMatchObject({ status: '领用' })

    request.resolve([{ ...asset('AST-1', '笔记本', '领用'), owner: '张三' }])
    await flushPromises()
  })

  it('keeps an in-flight optimistic row when a full catalog read omits it', async () => {
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('receive', ['AST-1'], {
      receiver: '张三', receiverSubject: 'sub-1', location: '杭州公司', date: '2026-12-04'
    }, { optimistic: true })

    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [asset('AST-2', '显示器', '空闲')],
      disposedCount: 0,
      total: 1,
      version: '2026-11-25T00:00:02Z'
    })
    await assets.loadAssets(true)

    expect(assets.assets.value.find((item) => item.id === 'AST-1')).toMatchObject({ status: '领用', owner: '张三' })
    expect(assets.assets.value.find((item) => item.id === 'AST-2')).toMatchObject({ status: '空闲' })

    request.resolve([{ ...asset('AST-1', '笔记本', '领用'), owner: '张三' }])
    await flushPromises()
  })

  it('resumes delta refresh after a suspended request leaves the lock stale', async () => {
    const assets = useAssets()
    await assets.load(true)
    const stuck = deferred<{ items: AssetRecord[]; total: number; version: string }>()
    api.fetchAssetChanges.mockReturnValueOnce(stuck.promise)

    const firstRefresh = assets.refreshAssetDelta()
    await Promise.resolve()

    const realNow = Date.now()
    const clock = vi.spyOn(Date, 'now').mockReturnValue(realNow + 46_000)
    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '领用') }],
      total: 1,
      version: '2026-11-25T00:01:00Z'
    })

    await assets.refreshAssetDelta()
    expect(assets.assets.value[0]).toMatchObject({ status: '领用' })

    stuck.resolve({ items: [], total: 1, version: '2026-11-25T00:00:59Z' })
    await firstRefresh
    clock.mockRestore()
  })

  it('keeps a delta fallback when an embedded WebView reports the page as hidden', async () => {
    const assets = useAssets()
    await assets.load(true)
    const visibility = vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')
    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '空闲') }],
      total: 1,
      version: '2026-11-25T00:00:05Z'
    })

    await assets.refreshAssetDelta()

    expect(api.fetchAssetChanges).toHaveBeenCalledTimes(1)
    expect(assets.assets.value[0]).toMatchObject({ status: '空闲' })
    visibility.mockRestore()
  })

  it('retries the same delta window when an optimistic row shields a committed change', async () => {
    api.fetchAssetCatalog.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '领用'), owner: '张三' }],
      disposedCount: 0,
      version: '2026-11-25T00:00:00Z'
    })
    const assets = useAssets()
    await assets.load(true)
    const request = deferred<AssetRecord[]>()
    api.runAssetCommand.mockReturnValue(request.promise)

    await assets.command('return', ['AST-1'], { location: '杭州公司', date: '2026-12-07' }, { optimistic: true })

    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [{ ...asset('AST-1', '笔记本', '退库中'), returnDate: '2026-12-07' }],
      total: 1,
      version: '2026-11-25T00:00:01Z'
    })
    await assets.refreshAssetDelta()
    // The optimistic row is still pending, so the delta must not paint the
    // server row over it yet.
    expect(assets.assets.value[0].status).toBe('空闲')

    // While the command is still in flight, a second poll must reuse the same
    // window instead of moving past the committed row.
    api.fetchAssetChanges.mockResolvedValueOnce({
      items: [],
      total: 1,
      version: '2026-11-25T00:00:01Z'
    })
    await assets.refreshAssetDelta()
    expect(api.fetchAssetChanges).toHaveBeenLastCalledWith('2026-11-24T23:59:50.000Z')

    request.resolve([{ ...asset('AST-1', '笔记本', '空闲'), returnDate: '2026-12-07' }])
    await flushPromises()
    expect(assets.assets.value[0].returnDate).toBe('2026-12-07')
  })

  it('lets a command-ledger refresh win over a concurrent background poll', async () => {
    const assets = useAssets()
    await assets.load(true)
    const ledger = deferred<AssetOperationRecord[]>()
    api.fetchRecentAssetOperations.mockReturnValueOnce(ledger.promise)
    api.runAssetCommand.mockResolvedValueOnce([{ ...asset('AST-1', '笔记本', '空闲') }])

    await assets.command('return', ['AST-1'], { location: '杭州公司', date: '2026-12-07' }, { optimistic: true })
    await flushPromises()
    expect(api.fetchRecentAssetOperations).toHaveBeenCalledTimes(1)

    // This is the 10s supporting poll arriving while the command refresh is
    // still in flight. It must reuse that read instead of starting a version
    // race that discards the committed RETURN row.
    const background = assets.loadOperations(true, true, true)
    expect(api.fetchRecentAssetOperations).toHaveBeenCalledTimes(1)

    ledger.resolve([{ id: 'TK202612070000000001', type: 'RETURN', assetId: 'AST-1' }])
    await Promise.all([background, flushPromises()])

    expect(assets.operations.value.map((item) => item.id)).toEqual(['TK202612070000000001'])
  })

  it('does not let a slow ledger read block the asset delta poll', async () => {
    vi.useFakeTimers()
    let assets!: ReturnType<typeof useAssets>
    const Harness = defineComponent({
      setup() {
        assets = useAssets()
        return () => h('div')
      }
    })
    const wrapper = mount(Harness)
    try {
      await assets.load(true)
      const ledger = deferred<AssetOperationRecord[]>()
      api.fetchRecentAssetOperations.mockReturnValueOnce(ledger.promise)

      // The 10s supporting poll starts and stays in flight.
      await vi.advanceTimersByTimeAsync(10_000)
      expect(api.fetchRecentAssetOperations).toHaveBeenCalledTimes(1)

      const before = api.fetchAssetChanges.mock.calls.length
      api.fetchAssetChanges.mockResolvedValueOnce({
        items: [{ ...asset('AST-1', '笔记本', '空闲') }],
        total: 1,
        version: '2026-11-25T00:00:06Z'
      })

      // The next 3s asset poll must run even though the ledger read is slow.
      await vi.advanceTimersByTimeAsync(2_000)
      expect(api.fetchAssetChanges.mock.calls.length).toBeGreaterThan(before)

      ledger.resolve([])
      await flushPromises()
    } finally {
      wrapper.unmount()
      vi.useRealTimers()
      resetAssetLocalOverrides()
    }
  })
})
