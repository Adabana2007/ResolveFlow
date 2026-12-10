import { apiRequest, getStoredToken } from './client'
import type {
  ApprovalTicketVO,
  CurrentUserVO,
  DashboardOverviewVO,
  KbArticleVO,
  KbDraftVO,
  LoginVO,
  PageResponse,
  SkillGroupVO,
  SseCitationEvent,
  SseDoneEvent,
  SseInterruptEvent,
  SseStepEvent,
  SseToolEvent,
  TicketCommentVO,
  TicketDetailVO,
  TicketSummaryVO,
  UserRole,
  UserSummaryVO,
} from '@/types/api'

export function loginApi(payload: { tenantCode: string; username: string; password: string }) {
  return apiRequest<LoginVO>('/api/v1/auth/login', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function registerCustomerApi(payload: {
  tenantCode: string
  username: string
  displayName: string
  password: string
}) {
  return apiRequest<LoginVO>('/api/v1/auth/register', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function changePasswordApi(payload: {
  oldPassword: string
  newPassword: string
  displayName?: string
}) {
  return apiRequest<void>('/api/v1/auth/password', {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function fetchMeApi() {
  return apiRequest<CurrentUserVO>('/api/v1/auth/me')
}

export function listUsersApi(staffOnly = false) {
  const qs = staffOnly ? '?staffOnly=true' : ''
  return apiRequest<UserSummaryVO[]>(`/api/v1/users${qs}`)
}

export function createUserApi(payload: {
  username: string
  displayName: string
  password: string
  role: UserRole
  skillGroupIds?: number[]
}) {
  return apiRequest<UserSummaryVO>('/api/v1/users', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function updateUserApi(
  userId: number,
  payload: {
    displayName?: string
    role?: UserRole
    status?: 'ACTIVE' | 'DISABLED'
    skillGroupIds?: number[]
  },
) {
  return apiRequest<UserSummaryVO>(`/api/v1/users/${userId}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function listSkillGroupsApi() {
  return apiRequest<SkillGroupVO[]>('/api/v1/skill-groups')
}

export function createSkillGroupApi(payload: {
  groupCode: string
  groupName: string
  description?: string
}) {
  return apiRequest<SkillGroupVO>('/api/v1/skill-groups', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function listTicketsApi(params: {
  status?: string
  priority?: string
  skillGroupId?: number
  mineOnly?: boolean
  keyword?: string
  pageNum?: number
  pageSize?: number
}) {
  const sp = new URLSearchParams()
  if (params.status) sp.set('status', params.status)
  if (params.priority) sp.set('priority', params.priority)
  if (params.skillGroupId) sp.set('skillGroupId', String(params.skillGroupId))
  if (params.mineOnly) sp.set('mineOnly', 'true')
  if (params.keyword) sp.set('keyword', params.keyword)
  sp.set('pageNum', String(params.pageNum ?? 1))
  sp.set('pageSize', String(params.pageSize ?? 20))
  return apiRequest<PageResponse<TicketSummaryVO>>(`/api/v1/tickets?${sp.toString()}`)
}

export function createTicketApi(payload: {
  title: string
  description: string
  errorLog?: string
  priority?: string
  skillGroupId?: number
}) {
  return apiRequest<TicketDetailVO>('/api/v1/tickets', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function getTicketDetailApi(ticketId: number) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}`)
}

export function claimTicketApi(ticketId: number) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}/claim`, { method: 'POST' })
}

export function transitionTicketApi(ticketId: number, payload: { targetStatus: string; reason?: string }) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}/transition`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function reassignTicketApi(
  ticketId: number,
  payload: { assigneeId?: number; skillGroupId?: number; reason?: string },
) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}/reassign`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function updateTicketPriorityApi(
  ticketId: number,
  payload: { priority: 'P0' | 'P1' | 'P2' | 'P3'; reason?: string },
) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}/priority`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function rateTicketApi(ticketId: number, payload: { score: number; comment?: string }) {
  return apiRequest<TicketDetailVO>(`/api/v1/tickets/${ticketId}/rate`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function addTicketCommentApi(
  ticketId: number,
  payload: { visibility: 'PUBLIC' | 'INTERNAL'; content: string },
) {
  return apiRequest<TicketCommentVO>(`/api/v1/tickets/${ticketId}/comments`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function listApprovalsApi(status?: string) {
  const qs = status ? `?status=${encodeURIComponent(status)}` : ''
  return apiRequest<ApprovalTicketVO[]>(`/api/v1/approvals${qs}`)
}

export function createApprovalApi(payload: {
  ticketId: number
  actionType: 'ESCALATE_P0' | 'COMPENSATION' | 'BATCH_CLOSE'
  reason: string
  targetPriority?: string
  affectedOrders?: number
  amount?: string
}) {
  return apiRequest<ApprovalTicketVO>('/api/v1/approvals', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function decideApprovalApi(
  approvalId: number,
  payload: { decision: 'APPROVED' | 'REJECTED'; decisionComment?: string },
) {
  return apiRequest<ApprovalTicketVO>(`/api/v1/approvals/${approvalId}/decide`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function listKbArticlesApi(visibilityScope?: string) {
  const qs = visibilityScope ? `?visibilityScope=${encodeURIComponent(visibilityScope)}` : ''
  return apiRequest<KbArticleVO[]>(`/api/v1/kb/articles${qs}`)
}

export function createKbArticleApi(payload: {
  title: string
  contentMd: string
  visibilityScope: 'PUBLIC' | 'GROUP' | 'EXPERT'
  aclTags: string[]
}) {
  return apiRequest<KbArticleVO>('/api/v1/kb/articles', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function updateKbArticleApi(
  articleId: number,
  payload: {
    title: string
    contentMd: string
    visibilityScope: 'PUBLIC' | 'GROUP' | 'EXPERT'
    aclTags: string[]
  },
) {
  return apiRequest<KbArticleVO>(`/api/v1/kb/articles/${articleId}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function updateKbArticleAclApi(
  articleId: number,
  payload: { visibilityScope: 'PUBLIC' | 'GROUP' | 'EXPERT'; aclTags: string[] },
) {
  return apiRequest<KbArticleVO>(`/api/v1/kb/articles/${articleId}/acl`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function reindexKbArticleApi(articleId: number) {
  return apiRequest<KbArticleVO>(`/api/v1/kb/articles/${articleId}/reindex`, { method: 'POST' })
}

export function archiveKbArticleApi(articleId: number) {
  return apiRequest<void>(`/api/v1/kb/articles/${articleId}/archive`, { method: 'POST' })
}

export function listKbDraftsApi(reviewStatus?: string) {
  const qs = reviewStatus ? `?reviewStatus=${encodeURIComponent(reviewStatus)}` : ''
  return apiRequest<KbDraftVO[]>(`/api/v1/kb/drafts${qs}`)
}

export function reviewKbDraftApi(
  draftId: number,
  payload: {
    action: 'PUBLISH' | 'REJECT'
    reviewComment?: string
    titleOverride?: string
    contentMdOverride?: string
    visibilityScope?: 'PUBLIC' | 'GROUP' | 'EXPERT'
    aclTags?: string[]
  },
) {
  return apiRequest<KbDraftVO>(`/api/v1/kb/drafts/${draftId}/review`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function getDashboardOverviewApi() {
  return apiRequest<DashboardOverviewVO>('/api/v1/dashboard/overview')
}

export interface DiagnoseSseCallbacks {
  onStep?: (evt: SseStepEvent) => void
  onTool?: (evt: SseToolEvent) => void
  onCitation?: (evt: SseCitationEvent) => void
  onToken?: (delta: string) => void
  onInterrupt?: (evt: SseInterruptEvent) => void
  onDone?: (evt: SseDoneEvent) => void
  onError?: (message: string) => void
}

/** 消费 Java SSE 流式诊断网关，透传 AbortSignal 实现前端点击停止后秒级断流止损。 */
export async function streamTicketDiagnosisApi(
  ticketId: number,
  payload: { threadId?: string; userQuestion?: string },
  signal: AbortSignal,
  callbacks: DiagnoseSseCallbacks,
): Promise<void> {
  const token = getStoredToken()
  const response = await fetch(`/api/v1/copilot/tickets/${ticketId}/diagnose/stream`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      Accept: 'text/event-stream',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: JSON.stringify(payload),
    signal,
  })

  if (!response.ok) {
    const errJson = (await response.json().catch(() => null)) as { userMessage?: string; errorMessage?: string } | null
    throw new Error(errJson?.userMessage || errJson?.errorMessage || `流式诊断启动失败 (${response.status})`)
  }

  if (!response.body) {
    throw new Error('浏览器不支持流式响应读取')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })

      const frames = buffer.split(/\r?\n\r?\n/)
      buffer = frames.pop() ?? ''

      for (const frame of frames) {
        if (!frame.trim()) continue
        let eventName = 'message'
        const dataLines: string[] = []
        for (const line of frame.split(/\r?\n/)) {
          if (line.startsWith('event:')) {
            eventName = line.slice(6).trim()
          } else if (line.startsWith('data:')) {
            dataLines.push(line.slice(5).trim())
          }
        }
        const rawData = dataLines.join('\n')
        if (!rawData) continue
        try {
          const parsed = JSON.parse(rawData) as Record<string, unknown>
          if (eventName === 'step') callbacks.onStep?.(parsed as unknown as SseStepEvent)
          else if (eventName === 'tool') callbacks.onTool?.(parsed as unknown as SseToolEvent)
          else if (eventName === 'citation') callbacks.onCitation?.(parsed as unknown as SseCitationEvent)
          else if (eventName === 'token') callbacks.onToken?.(String(parsed.delta ?? ''))
          else if (eventName === 'interrupt') callbacks.onInterrupt?.(parsed as unknown as SseInterruptEvent)
          else if (eventName === 'done') callbacks.onDone?.(parsed as unknown as SseDoneEvent)
          else if (eventName === 'error') {
            callbacks.onError?.(String(parsed.userMessage || parsed.errorMessage || 'AI 诊断异常'))
          }
        } catch {
          if (eventName === 'token') callbacks.onToken?.(rawData)
        }
      }
    }
  } finally {
    reader.releaseLock()
  }
}
