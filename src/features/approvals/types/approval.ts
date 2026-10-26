export type ApprovalRecord = {
  id: string
  type: string
  applicant: string
  applicantSubject?: string
  company?: string
  department?: string
  operator?: string
  asset: string
  assetIds?: string[]
  assetCount?: number
  reason: string
  status: string
  system: string
  date: string
  currentNode: string
  approvalNo?: string
  approvalProvider?: string
  externalApprovalId?: string
  bizNo?: string
  templateCode?: string
  approvalStatus?: string
  approvalSyncedAt?: string
  oaStatus?: number
  oaUserId?: string
  oaDepartmentId?: string
  oaWorkflowId?: string
  oaProcessNumber?: string
  oaRecordId?: number
  oaCreateId?: number
  oaCreatedAt?: string
  oaUpdatedAt?: string
  oaRequestName?: string
  oaSubmittedAt?: string
  oaCurrentOperators?: string[]
  oaSyncedAt?: string
  oaSyncFailedAt?: string
  oaSyncAttempts?: number
  approvalSyncError?: string
  submitStatus?: string
  executionStatus?: string
  executionError?: string
  executionAttempts?: number
  executionNextRetryAt?: string
  executionFailedAt?: string
  approvalExecutedAt?: string
  manualReviewRequired?: boolean
  approvalDate?: string
  decisionAt?: string
  decisionSubmitted?: ApprovalDecision
  decisionSubmittedAt?: string
  decisionReason?: string
  decisionOperator?: string
  [key: string]: unknown
}

export type ApprovalDecision = 'approve' | 'reject' | 'cancel'
