import { describe, expect, it } from 'vitest'
import { buildDashboardStatusRows } from '../../../src/features/dashboard/dashboard-status'
import type { AssetRecord } from '../../../src/features/assets/types/assets'

const asset = (id: string, status: string): AssetRecord => ({
  id, status, name: id, category: '', type: '', owner: '', department: '', company: '', location: '', custodian: '', model: '', brand: '', sn: '', assetTag: '', supplier: '', price: 0, purchaseDate: '', warrantyDate: ''
})

describe('dashboard asset status rows', () => {
  it('uses the same workflow and disposed-asset rules for every dashboard', () => {
    const rows = buildDashboardStatusRows([
      asset('AST-1', '领用'),
      asset('AST-2', '退库审批中'),
      asset('AST-3', '交接待签字'),
      asset('AST-4', '空闲'),
      asset('AST-5', '流程中')
    ], 4)

    expect(rows.map(({ key, count }) => [key, count])).toEqual([
      ['receive', 3],
      ['idle', 1],
      ['workflow', 1],
      ['disposed', 4]
    ])
  })
})
