export type ManagerLandingTarget = {
  panel: 'approvals' | 'receive-return' | 'borrow-return' | 'handover'
  operation?: 'return' | 'borrow-return' | 'handover'
}

export type EmployeeLandingTarget = 'signatures' | 'messages'

const landingPath = (value: unknown): string => {
  const token = typeof value === 'string' ? value : ''
  return token.split(/[?#]/, 1)[0] || ''
}

/** Feishu action cards deep-link to desktop paths; narrow screens open /m instead. */
export const managerLandingTarget = (value: unknown): ManagerLandingTarget | null => {
  switch (landingPath(value)) {
    case '/requests': return { panel: 'approvals' }
    case '/assets/receive-return': return { panel: 'receive-return', operation: 'return' }
    case '/assets/borrow-return': return { panel: 'borrow-return', operation: 'borrow-return' }
    case '/assets/handover': return { panel: 'handover', operation: 'handover' }
    default: return null
  }
}

export const employeeLandingTarget = (value: unknown): EmployeeLandingTarget | null => {
  switch (landingPath(value)) {
    case '/assets/handover': return 'signatures'
    case '/requests': return 'messages'
    default: return null
  }
}

/** Only notification targets keep a from= entry intent, so the plain /m entry stays clean. */
export const mobileLandingPath = (value: unknown): string => {
  const target = managerLandingTarget(value)
  if (!target) return ''
  const token = typeof value === 'string' ? value : ''
  return token.split('#', 1)[0]
}
