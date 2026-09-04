import type { AssetRecord } from '../assets/types/assets'

export type DashboardStatusDefinition = {
  status: string
  groupedStatuses?: readonly string[]
  key: string
  label: string
  color: string
}

export type DashboardStatusRow = DashboardStatusDefinition & { count: number }

export const dashboardStatusDefinitions: readonly DashboardStatusDefinition[] = [
  { status: '领用', groupedStatuses: ['领用', '交接审批中', '交接待签字', '退库审批中'], key: 'receive', label: '领用', color: '#7c5cf6' },
  { status: '空闲', key: 'idle', label: '空闲', color: '#20a7dc' },
  { status: '借用', key: 'borrow', label: '借用', color: '#f59e0b' },
  { status: '维修中', key: 'repair', label: '维修中', color: '#e1a235' },
  { status: '调拨中', key: 'transfer', label: '调拨中', color: '#2e9f99' },
  { status: '流程中', key: 'workflow', label: '流程中', color: '#6f7d8c' },
  { status: '状态待确认', key: 'unconfirmed', label: '状态待确认', color: '#a66a3f' },
  { status: '处置中', key: 'disposing', label: '处置中', color: '#df7b45' },
  { status: '已处置', key: 'disposed', label: '已处置', color: '#f45f63' },
  { status: '已报废', key: 'scrapped', label: '已报废', color: '#8d99ae' }
]

export const buildDashboardStatusRows = (
  assets: readonly AssetRecord[],
  disposedCount: number
): DashboardStatusRow[] => {
  const knownStatuses = new Set(dashboardStatusDefinitions.flatMap((item) => item.groupedStatuses || [item.status]))
  const extraDefinitions: DashboardStatusDefinition[] = Array.from(new Set(assets.map((item) => item.status).filter((status) => !knownStatuses.has(status))))
    .map((status, index) => ({ status, key: `other-${index}`, label: status || '未标注', color: '#6f7d8c' }))
  return [...dashboardStatusDefinitions, ...extraDefinitions].map((definition) => ({
    ...definition,
    count: definition.status === '已处置'
      ? Math.max(0, disposedCount)
      : assets.filter((item) => (definition.groupedStatuses || [definition.status]).includes(item.status)).length
  })).filter((item) => item.count > 0)
}
