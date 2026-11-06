import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import type { AssetOperationRecord, AssetRecord } from '../../../src/features/assets/types/assets'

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
  createAsset: vi.fn(), copyAsset: vi.fn(), createStocktake: vi.fn(), fetchAssetCatalog: vi.fn(), fetchAssetOperations: vi.fn(), fetchBusinessData: vi.fn(), fetchPortalStore: vi.fn(), importAssets: vi.fn(), runAssetCommand: vi.fn(), saveAssetCodeSettings: vi.fn(), saveCatalog: vi.fn(), saveLabelSettings: vi.fn(), updateStocktake: vi.fn(), reviewStocktakeAssets: vi.fn(), submitEmployeeStocktake: vi.fn()
}))
vi.mock('../../../src/features/assets/api/assets.api', () => api)

import { useAssets } from '../../../src/features/assets/composables/useAssets'

describe('useAssets', () => {
  beforeEach(() => {
    Object.values(api).forEach((mock) => mock.mockReset())
    api.fetchAssetCatalog.mockResolvedValue({ items: [asset('AST-1', '笔记本')], disposedCount: 0 })
    api.fetchAssetOperations.mockResolvedValue([])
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

  it('completes a command while the history refresh is still pending', async () => {
    const assets = useAssets()
    await assets.load(true)
    const history = deferred<AssetOperationRecord[]>()
    api.fetchAssetOperations.mockReturnValueOnce(history.promise)
    api.runAssetCommand.mockResolvedValue([asset('AST-1', '笔记本', '领用')])

    await assets.command('receive', ['AST-1'], { receiver: '张三' })

    expect(assets.assets.value[0].status).toBe('领用')
    expect(api.fetchAssetCatalog).toHaveBeenCalledTimes(1)
    expect(assets.state.loading).toBe(false)
    history.resolve([operation('OP-1')])
    await flushPromises()
    expect(assets.operations.value.map((item) => item.id)).toEqual(['OP-1'])
  })

  it('keeps the newest history when consecutive command refreshes finish out of order', async () => {
    const assets = useAssets()
    await assets.load(true)
    const older = deferred<AssetOperationRecord[]>()
    const newer = deferred<AssetOperationRecord[]>()
    api.fetchAssetOperations.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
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
})
