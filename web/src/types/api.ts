export interface ApiResponse<T> {
  success: boolean
  errorCode?: string
  errorMessage?: string
  userMessage?: string
  traceId?: string
  data: T
}

export interface PageResponse<T> {
  records: T[]
  total: number
  pageNum: number
  pageSize: number
}

export type UserRole = 'CUSTOMER' | 'L1_AGENT' | 'L2_EXPERT' | 'ADMIN'

export interface CurrentUserVO {
  userId: number
  tenantId: number
  username: string
  displayName: string
  role: UserRole
  skillGroupIds: number[]
  skillGroupCodes: string[]
  allowedAclTags: string[]
}

export interface LoginVO {
  accessToken: string
  tokenType: string
  expiresInSeconds: number
  user: CurrentUserVO
}

export interface SkillGroupVO {
  id: number
  groupCode: string
  groupName: string
  description?: string
  status: string
}

export interface UserSummaryVO {
  id: number
  username: string
  displayName: string
  role: UserRole
  status: 'ACTIVE' | 'DISABLED'
  skillGroupIds: number[]
  skillGroupNames: string[]
  createTime: string
}

export type TicketStatus =
  | 'CREATED'
  | 'TRIAGING'
  | 'PENDING_CLAIM'
  | 'IN_PROGRESS'
  | 'WAITING_APPROVAL'
  | 'RESOLVED'
  | 'CLOSED'

export type TicketPriority = 'P0' | 'P1' | 'P2' | 'P3'

export interface TicketSummaryVO {
  id: number
  ticketNo: string
  title: string
  status: TicketStatus
  priority: TicketPriority
  creatorId: number
  creatorName?: string
  assigneeId?: number
  assigneeName?: string
  skillGroupId?: number
  skillGroupName?: string
  slaResponseDue?: string
  slaResolveDue?: string
  slaEscalated?: boolean
  version: number
  createTime: string
  updateTime: string
}

export interface TicketCommentVO {
  id: number
  authorId: number
  authorName?: string
  authorRole?: string
  visibility: 'PUBLIC' | 'INTERNAL'
  content: string
  createTime: string
}

export interface TicketEventLogVO {
  id: number
  eventType: string
  fromStatus?: string
  toStatus?: string
  operatorId?: number
  operatorType: 'USER' | 'SYSTEM' | 'AI'
  detailPayload?: string
  traceId?: string
  createTime: string
}

export interface TicketDetailVO extends TicketSummaryVO {
  tenantId: number
  description: string
  errorLog?: string
  triagePayload?: string
  firstResponseTime?: string
  resolvedTime?: string
  closedTime?: string
  satisfactionScore?: number
  satisfactionComment?: string
  ratedTime?: string
  comments: TicketCommentVO[]
  eventLogs: TicketEventLogVO[]
}

export interface ApprovalTicketVO {
  id: number
  ticketId: number
  ticketNo?: string
  ticketTitle?: string
  actionType: 'ESCALATE_P0' | 'COMPENSATION' | 'BATCH_CLOSE'
  actionPayload: string
  langgraphThreadId: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED'
  requesterId: number
  requesterName?: string
  approverId?: number
  approverName?: string
  decisionComment?: string
  decidedTime?: string
  version: number
  createTime: string
}

export interface KbArticleVO {
  id: number
  title: string
  contentMd: string
  visibilityScope: 'PUBLIC' | 'GROUP' | 'EXPERT'
  aclTags: string[]
  activeVersion: number
  sourceTicketId?: number
  reuseCount: number
  status: string
  updateTime: string
}

export interface KbDraftVO {
  id: number
  sourceTicketId: number
  sourceTicketNo?: string
  sourceTicketTitle?: string
  title: string
  structuredSop: string
  renderedMarkdown: string
  dedupAction: 'NEW' | 'UPDATE' | 'DUPLICATE'
  matchedArticleId?: number
  matchedArticleTitle?: string
  matchedArticleContentMd?: string
  similarityScore?: number
  reviewStatus: 'PENDING' | 'PUBLISHED' | 'REJECTED'
  reviewerId?: number
  reviewerName?: string
  reviewComment?: string
  reviewedTime?: string
  version: number
  createTime: string
}

export interface DashboardSceneMetricVO {
  scene: string
  callCount: number
  successCount: number
  degradedOrFailedCount: number
  totalTokens: number
  avgLatencyMs: number
}

export interface DashboardRecentAiCallVO {
  id: number
  ticketId?: number
  traceId: string
  scene: string
  modelName: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
  latencyMs: number
  status: string
  errorCode?: string
  createTime: string
  langfuseTraceUrl: string
}

export interface DashboardOverviewVO {
  totalTickets: number
  openTickets: number
  resolvedOrClosedTickets: number
  slaEscalatedTickets: number
  slaComplianceRate: number
  ticketsByStatus: Record<string, number>
  ticketsByPriority: Record<string, number>
  activeKbArticles: number
  pendingKbDrafts: number
  publishedKbDrafts: number
  pendingApprovals: number
  ratedTicketCount: number
  avgSatisfactionScore?: number | null
  dailyTokenQuota: number
  todayTokensUsed: number
  totalTokensUsed: number
  totalAiCalls: number
  aiSuccessRate: number
  avgLatencyMs: number
  langfuseBaseUrl: string
  aiSceneBreakdown: DashboardSceneMetricVO[]
  recentAiCalls: DashboardRecentAiCallVO[]
}

export interface SseStepEvent {
  step: string
  status: 'running' | 'completed' | 'failed'
  message: string
  latencyMs?: number
}

export interface SseToolEvent {
  toolName: string
  status: string
  summary?: string
  latencyMs?: number
}

export interface SseCitationEvent {
  refId: string
  articleId: number
  title: string
  snippet: string
  score: number
  aclTags: string[]
}

export interface SseInterruptEvent {
  threadId: string
  actionType: string
  reason: string
  actionPayload: Record<string, unknown>
}

export interface SseDoneEvent {
  threadId: string
  interrupted: boolean
  replyDraft: string
  meta?: {
    modelName?: string
    promptTokens?: number
    completionTokens?: number
    totalTokens?: number
    latencyMs?: number
    traceId?: string
  }
}
