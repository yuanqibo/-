import { computed, reactive, readonly } from 'vue'
import { confirmOaArchived, createApproval, decideApproval, fetchApprovals, syncOaApproval } from '../api/approvals.api'
import type { ApprovalDecision, ApprovalRecord } from '../types/approval'

const state = reactive({ rows: [] as ApprovalRecord[], loading: false, errorMessage: '' })
let pending: Promise<void> | null = null
let requestVersion = 0

const load = async (force = false): Promise<void> => {
  if (pending && !force) return pending
  const version = ++requestVersion
  state.loading = true; state.errorMessage = ''
  const request = fetchApprovals().then((rows) => {
    if (version === requestVersion) state.rows = rows
  }).catch((error) => {
    if (version === requestVersion) {
      state.errorMessage = error instanceof Error ? error.message : '审批数据加载失败'
    }
  }).finally(() => {
    if (pending === request) {
      state.loading = false
      pending = null
    }
  })
  pending = request
  return request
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
