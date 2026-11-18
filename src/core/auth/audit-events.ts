import { apiRequest } from '../../shared/api/http'

export const recordLoginEvent = async (): Promise<void> => {
  await apiRequest('/api/system/audit-logs/events/login', { method: 'POST' })
}

export const recordLogoutEvent = async (): Promise<void> => {
  await apiRequest('/api/system/audit-logs/events/logout', { method: 'POST' })
}
