import type { AssetOperationRecord } from '../types/assets'

export type AssetLifecycleEvent = {
  time: string
  action: string
  description: string
  operator: string
  operatorSubject: string
  operatorAccount: string
}

const text = (value: unknown): string => {
  const normalized = String(value ?? '').trim()
  return normalized === '-' ? '' : normalized
}

export const parseLifecycleEvent = (entry: unknown): AssetLifecycleEvent | null => {
  if (!Array.isArray(entry) || entry.length < 3) return null
  return {
    time: text(entry[0]),
    action: text(entry[1]),
    description: text(entry[2]),
    operator: text(entry[3]),
    operatorSubject: text(entry[4]),
    operatorAccount: text(entry[5])
  }
}

/** Submission events describe a request, not an asset action that already ran. */
export const isSubmissionLifecycleAction = (action: string): boolean => /^提交.*申请$/.test(action)

export const operationEventTime = (record: AssetOperationRecord, action: string): unknown => {
  if (action.includes('打回')) return record.rejectedAt
  if (action.includes('取消') || action.includes('终止')) return record.cancelledAt
  if (action.includes('签收') || action.includes('签字')) return record.signedAt
  return record.createdAt || record.date
}

export const operationEventActor = (record: AssetOperationRecord | undefined, action: string): string => {
  if (!record) return ''
  if (action.includes('打回')) return text(record.rejectedBy) || text(record.operator)
  if (action.includes('取消') || action.includes('终止')) return text(record.cancelledBy) || text(record.operator)
  if (action.includes('签收') || action.includes('签字')) return text(record.signer) || text(record.operator)
  return text(record.operator)
}

export const legacyLifecycleActor = (action: string, description: string): string => {
  const content = text(description)
  if (!content) return ''
  if (action.includes('管理员状态调整')) {
    const [actor] = content.split(' 将 ', 1)
    return actor && actor !== content ? text(actor) : ''
  }
  if (!/(员工签收|交接签字|盘点盘亏|资产退库|借用归还|借用延期|资产报修|维修归档|发起资产处置|完成资产处置|取消资产处置|取消入库|终止签收|签收打回|交接打回|取消交接)/.test(action)) {
    return ''
  }
  const matched = content.match(/^(.+?) (?:已签字确认|已确认交接|在盘点|办理|延期|提交|完成|取消|终止|打回)/)
  return matched ? text(matched[1]) : ''
}
