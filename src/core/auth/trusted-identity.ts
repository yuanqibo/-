import type { AuthzSessionContext } from '@acg/ecp-sdk'
import { apiRequest } from '../../shared/api/http'

export type TrustedPortalIdentity = {
  directorySubject?: string
  department?: string
  departmentUnionIds?: string[]
  roleCode?: string
  permissionCodes?: string[]
  featureCodes?: string[]
}

const merge = (left: string[] | undefined, right: string[] | undefined): string[] =>
  Array.from(new Set([...(left || []), ...(right || [])].filter(Boolean)))

const trustedRole = (roleCode: string) => roleCode === 'super_admin'
  ? { code: 'APP_ADMIN', name: '应用管理员', type: 'APP_ADMIN' }
  : roleCode === 'auditor'
    ? { code: 'APP_AUDITOR', name: '应用审计员', type: 'AUDITOR' }
    : roleCode === 'admin'
      ? { code: 'OPERATOR', name: '资产运营', type: 'OPERATOR' }
      : null

export const loadTrustedPortalIdentity = (): Promise<TrustedPortalIdentity | null> =>
  apiRequest<{ user?: TrustedPortalIdentity }>('/api/auth/ecp/me')
    .then((payload) => payload.user || null)
    .catch((error) => {
      console.warn('[asset-portal] trusted ECP identity unavailable', error)
      return null
    })

export const applyTrustedPortalIdentity = (
  session: AuthzSessionContext,
  identity: TrustedPortalIdentity | null | undefined
): AuthzSessionContext => {
  const roleCode = String(identity?.roleCode || '').trim().toLowerCase()
  const role = trustedRole(roleCode)
  const department = String(identity?.department || '').trim()
  const trustedUser = department
    ? {
        ...session.user,
        departments: [
          {
            ...session.user.departments[0],
            id: String(identity?.departmentUnionIds?.[0] || session.user.departments[0]?.id || '').trim(),
            name: department
          },
          ...session.user.departments.slice(1)
        ]
      }
    : session.user
  if (!role && trustedUser === session.user) return session

  return {
    ...session,
    user: trustedUser,
    ...(role
      ? {
          roles: [...session.roles.filter((item) => item.code !== role.code), role],
          permissionCodes: merge(session.permissionCodes, identity?.permissionCodes),
          featureCodes: merge(session.featureCodes, identity?.featureCodes)
        }
      : {})
  }
}
