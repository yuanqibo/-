import { apiRequest } from '../../../shared/api/http'
import type { ApprovalDecision, ApprovalRecord } from '../types/approval'

type BusinessDataPayload = { values?: { requests?: ApprovalRecord[] }; versions?: { requests?: number } }

export type RequestOperator = {
  subject: string
  name: string
  company: string
  department: string
}

export const fetchApprovals = async (): Promise<ApprovalRecord[]> =>
  (await apiRequest<BusinessDataPayload>('/api/business-data/requests')).values?.requests || []

export const decideApproval = async (id: string, decision: ApprovalDecision, reason: string, operator: string): Promise<ApprovalRecord[]> =>
  (await apiRequest<{ items: ApprovalRecord[] }>(`/api/business-data/requests/${encodeURIComponent(id)}/decision`, {
    method: 'POST', body: { decision, reason, operator }
  })).items || []

export const syncOaApproval = async (id: string): Promise<{ items: ApprovalRecord[]; executed: boolean }> =>
  apiRequest<{ items: ApprovalRecord[]; executed: boolean }>(`/api/business-data/requests/${encodeURIComponent(id)}/oa-sync`, {
    method: 'POST'
  })

export const confirmOaArchived = async (id: string, reason: string, operator: string): Promise<{ items: ApprovalRecord[]; executed: boolean }> =>
  apiRequest<{ items: ApprovalRecord[]; executed: boolean }>(`/api/business-data/requests/${encodeURIComponent(id)}/oa-confirm`, {
    method: 'POST', body: { decision: 'approve', reason, operator }
  })

export const createApproval = async (draft: Pick<ApprovalRecord, 'type' | 'applicant' | 'asset' | 'reason'> & { details?: Record<string, unknown> }): Promise<ApprovalRecord> =>
  (await apiRequest<{ item: ApprovalRecord }>('/api/business-data/requests', { method: 'POST', body: draft })).item

export const fetchRequestOperators = async (): Promise<RequestOperator[]> =>
  (await apiRequest<{ items?: RequestOperator[] }>('/api/ecp/request-operators')).items || []
