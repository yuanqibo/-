export type AuditLogDetail = Record<string, string> | null

export type AuditLogItem = {
  id: string
  occurredAt: string
  operatorSubject: string
  operatorAccount: string
  operatorName: string
  operatorRole: string
  httpMethod: string
  requestPath: string
  module: string
  action: string
  targetType: string
  targetId: string
  summary: string
  statusCode: number
  success: boolean
  durationMs: number
  clientIp: string
  userAgent: string
  detail: AuditLogDetail
}

export type AuditLogStats = {
  since: string
  total: number
  operators: number
  failed: number
}

export type AuditLogPageResult = {
  items: AuditLogItem[]
  total: number
  page: number
  pageSize: number
  modules: string[]
  stats: AuditLogStats
}

export type AuditLogQuery = {
  page: number
  pageSize: number
  from?: string
  to?: string
  module?: string
  operator?: string
  keyword?: string
  success?: boolean
}
