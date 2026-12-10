import type { TicketPriority, TicketStatus } from '@/types/api'

export const STATUS_LABELS: Record<TicketStatus, string> = {
  CREATED: '新建',
  TRIAGING: '智能分单中',
  PENDING_CLAIM: '待受理',
  IN_PROGRESS: '处理中',
  WAITING_APPROVAL: '审批中',
  RESOLVED: '已解决',
  CLOSED: '已关闭',
}

export const PRIORITY_LABELS: Record<string, string> = {
  P0: 'P0 紧急',
  P1: 'P1 高优',
  P2: 'P2 普通',
  P3: 'P3 低优',
}

export const ROLE_LABELS: Record<string, string> = {
  CUSTOMER: '企业客户',
  L1_AGENT: '一线客服',
  L2_EXPERT: '二线专家',
  ADMIN: '团队管理员',
}

export const SCENE_LABELS: Record<string, string> = {
  TRIAGE: '进单智能分派',
  DIAGNOSE: '智能辅助排查',
  EVOLVE: '结单经验提炼',
  KB_PUBLISH: '知识库同步',
}

export const ACTION_TYPE_LABELS: Record<string, string> = {
  ESCALATE_P0: '升级为 P0 紧急事故',
  COMPENSATION: '客户服务赔付申请',
  BATCH_CLOSE: '批量关闭关联工单',
}

export const SCOPE_LABELS: Record<string, string> = {
  PUBLIC: '全员可见',
  GROUP: '指定业务组可见',
  EXPERT: '仅专家与主管可见',
}

export const ACL_TAG_LABELS: Record<string, string> = {
  PUBLIC: '全员可见',
  EXPERT: '仅专家与主管',
  'GROUP:PAYMENT_BILLING': '支付与清结算组',
  'GROUP:AUTH_ACCOUNT': '认证与账号安全组',
  'GROUP:API_BACKEND': '核心接口与后端组',
  'GROUP:INFRA_DEPLOY': '基础设施与中间件组',
}

export const EVENT_TYPE_LABELS: Record<string, string> = {
  TICKET_CREATED: '提交工单',
  TICKET_TRIAGED: '完成智能分派',
  TICKET_CLAIMED: '客服受理接单',
  TICKET_REASSIGNED: '转派工单',
  PRIORITY_CHANGED: '调整紧急度',
  TICKET_STATUS_CHANGED: '状态更新',
  TICKET_RESOLVED: '标记已解决',
  TICKET_CLOSED: '确认结单',
  TICKET_RATED: '客户评价',
  SLA_ESCALATED: '超时自动升级',
  APPROVAL_CREATED: '发起主管审批',
  APPROVAL_DECIDED: '审批完成',
  SOP_DRAFT_GENERATED: '生成排查经验草稿',
  SOP_EVOLVE_SKIPPED: '跳过经验沉淀',
}

export const STEP_LABELS: Record<string, string> = {
  acl_rag: '查阅团队知识库与历史案例',
  mcp_tools: '核对客户资料与服务运行状态',
  synthesize: '整理排查建议与回复话术',
}

export const TOOL_LABELS: Record<string, string> = {
  get_customer_account: '查询客户账号与服务等级',
  get_customer_recent_tickets: '调阅该客户近期历史工单',
  get_service_health: '检查核心服务实时健康度',
}

export function formatAclTag(tag: string): string {
  return ACL_TAG_LABELS[tag] || tag.replace(/^GROUP:/, '业务组 · ')
}

export function formatScope(scope: string): string {
  return SCOPE_LABELS[scope] || scope
}

export function formatActionType(actionType: string): string {
  return ACTION_TYPE_LABELS[actionType] || actionType
}

export function formatEventType(eventType: string): string {
  return EVENT_TYPE_LABELS[eventType] || eventType
}

export function avatarInitial(name?: string): string {
  if (!name || !name.trim()) return '?'
  return name.trim().charAt(0).toUpperCase()
}

export function avatarColor(name?: string): string {
  const palette = ['#2563eb', '#0891b2', '#059669', '#d97706', '#7c3aed', '#e11d48']
  if (!name) return palette[0]
  let hash = 0
  for (let i = 0; i < name.length; i++) {
    hash = (hash * 31 + name.charCodeAt(i)) % palette.length
  }
  return palette[Math.abs(hash) % palette.length]
}

export function statusBadgeClass(status: string): string {
  switch (status) {
    case 'PENDING_CLAIM':
      return 'badge-warn'
    case 'IN_PROGRESS':
      return 'badge-accent'
    case 'WAITING_APPROVAL':
      return 'badge-danger'
    case 'RESOLVED':
    case 'CLOSED':
      return 'badge-ok'
    default:
      return 'badge-neutral'
  }
}

export function priorityBadgeClass(priority: TicketPriority | string): string {
  switch (priority) {
    case 'P0':
      return 'badge-p0'
    case 'P1':
      return 'badge-p1'
    case 'P2':
      return 'badge-p2'
    default:
      return 'badge-p3'
  }
}

export function formatDateTime(iso?: string): string {
  if (!iso) return '—'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  return date.toLocaleString('zh-CN', {
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  })
}

export function formatSlaCountdown(
  dueIso: string | undefined,
  nowMs: number,
  closedOrResolved: boolean,
): { text: string; tone: 'ok' | 'warn' | 'danger' | 'neutral' } {
  if (closedOrResolved) {
    return { text: '已按时完成', tone: 'ok' }
  }
  if (!dueIso) {
    return { text: '常规时效', tone: 'neutral' }
  }
  const diffSec = Math.floor((new Date(dueIso).getTime() - nowMs) / 1000)
  if (diffSec <= 0) {
    const overdue = Math.abs(diffSec)
    const h = Math.floor(overdue / 3600)
    const m = Math.floor((overdue % 3600) / 60)
    return {
      text: `已超时 ${h > 0 ? `${h}小时` : ''}${m}分`,
      tone: 'danger',
    }
  }
  const h = Math.floor(diffSec / 3600)
  const m = Math.floor((diffSec % 3600) / 60)
  const s = diffSec % 60
  const label = h > 0 ? `${h}时${String(m).padStart(2, '0')}分` : `${m}分${String(s).padStart(2, '0')}秒`
  if (diffSec < 1800) {
    return { text: `剩 ${label}`, tone: 'danger' }
  }
  if (diffSec < 7200) {
    return { text: `剩 ${label}`, tone: 'warn' }
  }
  return { text: `剩 ${label}`, tone: 'ok' }
}

export interface DiffLine {
  type: 'same' | 'add' | 'remove'
  text: string
}

/** 轻量行级 LCS Diff，用于结单经验与已有手册左右对比。 */
export function computeLineDiff(oldText: string, newText: string): { left: DiffLine[]; right: DiffLine[] } {
  const a = (oldText || '').split('\n')
  const b = (newText || '').split('\n')
  const m = a.length
  const n = b.length
  const dp: number[][] = Array.from({ length: m + 1 }, () => new Array<number>(n + 1).fill(0))

  for (let i = m - 1; i >= 0; i--) {
    for (let j = n - 1; j >= 0; j--) {
      if (a[i] === b[j]) {
        dp[i][j] = dp[i + 1][j + 1] + 1
      } else {
        dp[i][j] = Math.max(dp[i + 1][j], dp[i][j + 1])
      }
    }
  }

  const left: DiffLine[] = []
  const right: DiffLine[] = []
  let i = 0
  let j = 0
  while (i < m && j < n) {
    if (a[i] === b[j]) {
      left.push({ type: 'same', text: a[i] })
      right.push({ type: 'same', text: b[j] })
      i++
      j++
    } else if (dp[i + 1][j] >= dp[i][j + 1]) {
      left.push({ type: 'remove', text: a[i] })
      i++
    } else {
      right.push({ type: 'add', text: b[j] })
      j++
    }
  }
  while (i < m) left.push({ type: 'remove', text: a[i++] })
  while (j < n) right.push({ type: 'add', text: b[j++] })
  return { left, right }
}
