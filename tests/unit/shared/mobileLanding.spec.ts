import { describe, expect, it } from 'vitest'
import { employeeLandingTarget, managerLandingTarget, mobileLandingPath } from '../../../src/shared/mobileLanding'

describe('mobile landing targets', () => {
  it('maps Feishu notification paths to manager panels', () => {
    expect(managerLandingTarget('/requests')).toEqual({ panel: 'approvals' })
    expect(managerLandingTarget('/assets/receive-return?status=RETURN')).toEqual({ panel: 'receive-return', operation: 'return' })
    expect(managerLandingTarget('/assets/borrow-return')).toEqual({ panel: 'borrow-return', operation: 'borrow-return' })
    expect(managerLandingTarget('/assets/handover')).toEqual({ panel: 'handover', operation: 'handover' })
    expect(managerLandingTarget('/assets')).toBeNull()
  })

  it('maps handover and request links to employee tabs', () => {
    expect(employeeLandingTarget('/assets/handover')).toBe('signatures')
    expect(employeeLandingTarget('/requests')).toBe('messages')
    expect(employeeLandingTarget('/assets/receive-return')).toBeNull()
  })

  it('keeps entry intent only for notification targets', () => {
    expect(mobileLandingPath('/assets/handover')).toBe('/assets/handover')
    expect(mobileLandingPath('/requests?from=card#top')).toBe('/requests?from=card')
    expect(mobileLandingPath('/')).toBe('')
    expect(mobileLandingPath('/assets')).toBe('')
  })
})
