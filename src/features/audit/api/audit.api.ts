import { apiDownload, apiRequest, type ApiDownloadResult } from '../../../shared/api/http'
import type { AuditLogPageResult, AuditLogQuery } from '../types/audit'

export type AuditLogExportQuery = Omit<AuditLogQuery, 'page' | 'pageSize'>

const filterParams = (query: AuditLogExportQuery): URLSearchParams => {
  const params = new URLSearchParams()
  if (query.from) params.set('from', query.from)
  if (query.to) params.set('to', query.to)
  if (query.module) params.set('module', query.module)
  if (query.operator) params.set('operator', query.operator)
  if (query.keyword) params.set('keyword', query.keyword)
  if (query.success !== undefined) params.set('success', String(query.success))
  return params
}

export const fetchAuditLogs = (query: AuditLogQuery): Promise<AuditLogPageResult> => {
  const params = filterParams(query)
  params.set('page', String(query.page))
  params.set('pageSize', String(query.pageSize))
  return apiRequest<AuditLogPageResult>(`/api/system/audit-logs?${params.toString()}`)
}

export const exportAuditLogs = (query: AuditLogExportQuery): Promise<ApiDownloadResult> =>
  apiDownload(`/api/system/audit-logs/export?${filterParams(query).toString()}`)
