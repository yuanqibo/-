import { computed, reactive, readonly } from 'vue'
import { confirmOaArchived, createApproval, decideApproval, fetchApprovals, syncOaApproval } from '../api/approvals.api'
import type { ApprovalDecision, ApprovalRecord } from '../types/approval'

const state = reactive({ rows: [] as ApprovalRecord[], loading: false, errorMessage: '' })
let pending: Promise<void> | null = null
let pendingStartedAt = 0
let requestVersion = 0

// A suspended WebView can leave the fetch promise pending past its HTTP
// timeout. Do not let that stale request block every later approval refresh.
const PENDING_STALE_MS = 45_000

const load = async (force = false): Promise<void> => {
  if (pending && !force && Date.now() - pendingStartedAt < PENDING_STALE_MS) return pending
  const version = ++requestVersion
  pendingStartedAt = Date.now()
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
  const rows = await decideApproval(id, decision, reason, operator)
  // An older list read must not overwrite the decision result when it lands
  // after this mutation.
  requestVersion += 1
  state.rows = rows
}

const syncOa = async (id: string): Promise<boolean> => {
  const result = await syncOaApproval(id)
  requestVersion += 1
  state.rows = result.items
  return result.executed
}

const confirmOa = async (id: string, reason: string, operator: string): Promise<boolean> => {
  const result = await confirmOaArchived(id, reason, operator)
  requestVersion += 1
  state.rows = result.items
  return result.executed
}

const create = async (draft: Pick<ApprovalRecord, 'type' | 'applicant' | 'asset' | 'reason'> & { details?: Record<string, unknown> }): Promise<ApprovalRecord> => {
  const item = await createApproval(draft)
  // The dialog closes immediately after this call. Invalidate any list read
  // that started before the request so it cannot remove the new row from view.
  requestVersion += 1
  state.rows = [item, ...state.rows]
  return item
}

export const useApprovals = () => ({ state: readonly(state), rows: computed(() => state.rows), load, decide, create, syncOa, confirmOa })
