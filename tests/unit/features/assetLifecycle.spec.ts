import { describe, expect, it } from 'vitest'
import { isSubmissionLifecycleAction, legacyLifecycleActor, operationEventActor, operationEventTime, parseLifecycleEvent } from '../../../src/features/assets/utils/assetLifecycle'
import type { AssetOperationRecord } from '../../../src/features/assets/types/assets'

const operation = {
  id: 'JJ-1',
  type: 'HANDOVER',
  assetId: 'asset-1',
  operator: '发起人',
  signer: '签收人',
  rejectedBy: '打回人',
  cancelledBy: '终止人',
  createdAt: '2026-11-17T08:00:00Z',
  signedAt: '2026-11-17T08:10:00Z',
  rejectedAt: '2026-11-18T02:10:00Z',
  cancelledAt: '2026-11-18T06:10:00Z'
} satisfies AssetOperationRecord

describe('asset lifecycle operator mapping', () => {
  it('reads structured operator metadata while keeping legacy triples compatible', () => {
    expect(parseLifecycleEvent(['2026-11-18 14:18', '管理员状态调整', '调整为空闲', '袁其博', 'subject-1', 'yuanqibo']))
      .toEqual({
        time: '2026-11-18 14:18',
        action: '管理员状态调整',
        description: '调整为空闲',
        operator: '袁其博',
        operatorSubject: 'subject-1',
        operatorAccount: 'yuanqibo'
      })
    expect(parseLifecycleEvent(['2026-11-18', '资产入库', '历史记录'])?.operator).toBe('')
  })

  it('uses the actor of each follow-up event instead of the operation initiator', () => {
    expect(operationEventActor(operation, '员工签收')).toBe('签收人')
    expect(operationEventActor(operation, '交接打回')).toBe('打回人')
    expect(operationEventActor(operation, '终止交接')).toBe('终止人')
    expect(operationEventTime(operation, '员工签收')).toBe(operation.signedAt)
    expect(operationEventTime(operation, '交接打回')).toBe(operation.rejectedAt)
  })

  it('separates request submissions from the asset action they later trigger', () => {
    expect(isSubmissionLifecycleAction('提交资产领用申请')).toBe(true)
    expect(isSubmissionLifecycleAction('提交资产退库申请')).toBe(true)
    expect(isSubmissionLifecycleAction('提交资产借用归还申请')).toBe(true)
    expect(isSubmissionLifecycleAction('提交资产交接申请')).toBe(true)
    expect(isSubmissionLifecycleAction('资产领用')).toBe(false)
    expect(isSubmissionLifecycleAction('资产退库')).toBe(false)
  })

  it('recovers legacy actors only from descriptions that explicitly contain the actor', () => {
    expect(legacyLifecycleActor('管理员状态调整', '袁其博 将 ThinkPad 从 交接待签字 调整为 空闲：test'))
      .toBe('袁其博')
    expect(legacyLifecycleActor('交接打回', '袁其博 打回交接单')).toBe('袁其博')
    expect(legacyLifecycleActor('基础数据联动', '资产分类由 器械设备 更新为 后勤设备')).toBe('')
    expect(legacyLifecycleActor('资产领用', '曹晓文 领用 资产-4932241')).toBe('')
  })
})
