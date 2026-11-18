import { apiRequest } from '../../../shared/api/http'
import type { AuditLogPageResult, AuditLogQuery } from '../types/audit'

export const fetchAuditLogs = (query: AuditLogQuery): Promise<AuditLogPageResult> => {
  const params = new URLSearchParams()
  params.set('page', String(query.page))
  params.set('pageSize', String(query.pageSize))
  if (query.from) params.set('from', query.from)
  if (query.to) params.set('to', query.to)
  if (query.module) params.set('module', query.module)
  if (query.operator) params.set('operator', query.operator)
  if (query.keyword) params.set('keyword', query.keyword)
  if (query.success !== undefined) params.set('success', String(query.success))
  return apiRequest<AuditLogPageResult>(`/api/system/audit-logs?${params.toString()}`)
}
