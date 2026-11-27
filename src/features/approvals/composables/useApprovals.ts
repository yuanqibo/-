import { computed, reactive, readonly } from 'vue'
import { confirmOaArchived, createApproval, decideApproval, fetchApprovals, syncOaApproval } from '../api/approvals.api'
import type { ApprovalDecision, ApprovalRecord } from '../types/approval'

const state = reactive({ rows: [] as ApprovalRecord[], loading: false, errorMessage: '' })
let pending: Promise<void> | null = null

const load = async (): Promise<void> => {
  if (pending) return pending
  state.loading = true; state.errorMessage = ''
  pending = fetchApprovals().then((rows) => { state.rows = rows }).catch((error) => {
    state.errorMessage = error instanceof Error ? error.message : '审批数据加载失败'
  }).finally(() => { state.loading = false; pending = null })
  return pending
}

const decide = async (id: string, decision: ApprovalDecision, reason: string, operator: string): Promise<void> => {
  state.rows = await decideApproval(id, decision, reason, operator)
}

const syncOa = async (id: string): Promise<boolean> => {
  const result = await syncOaApproval(id)
  state.rows = result.items
  return result.executed
}

const confirmOa = async (id: string, reason: string, operator: string): Promise<boolean> => {
  const result = await confirmOaArchived(id, reason, operator)
  state.rows = result.items
  return result.executed
}

const create = async (draft: Pick<ApprovalRecord, 'type' | 'applicant' | 'asset' | 'reason'> & { details?: Record<string, unknown> }): Promise<ApprovalRecord> => {
  const item = await createApproval(draft)
  state.rows = [item, ...state.rows]
  return item
}

export const useApprovals = () => ({ state: readonly(state), rows: computed(() => state.rows), load, decide, create, syncOa, confirmOa })
