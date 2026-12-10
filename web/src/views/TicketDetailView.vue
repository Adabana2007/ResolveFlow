<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AlertTriangle,
  ArrowLeft,
  ArrowLeftRight,
  BookOpen,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Clock,
  Flag,
  Lock,
  RotateCcw,
  Send,
  ShieldAlert,
  Sparkles,
  Square,
  Star,
  UserCheck,
  X,
} from 'lucide-vue-next'
import {
  addTicketCommentApi,
  claimTicketApi,
  createApprovalApi,
  getTicketDetailApi,
  listSkillGroupsApi,
  listUsersApi,
  rateTicketApi,
  reassignTicketApi,
  streamTicketDiagnosisApi,
  transitionTicketApi,
  updateTicketPriorityApi,
} from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type {
  SkillGroupVO,
  SseCitationEvent,
  SseDoneEvent,
  SseInterruptEvent,
  SseStepEvent,
  SseToolEvent,
  TicketDetailVO,
  TicketPriority,
  UserSummaryVO,
} from '@/types/api'
import {
  avatarColor,
  avatarInitial,
  formatAclTag,
  formatActionType,
  formatDateTime,
  formatEventType,
  formatSlaCountdown,
  PRIORITY_LABELS,
  priorityBadgeClass,
  ROLE_LABELS,
  STATUS_LABELS,
  statusBadgeClass,
  STEP_LABELS,
  TOOL_LABELS,
} from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const ticketId = computed(() => Number(route.params.id))
const ticket = ref<TicketDetailVO | null>(null)
const loading = ref(false)
const actionLoading = ref(false)
const nowMs = ref(Date.now())
let timerHandle: number | null = null

const commentVisibility = ref<'PUBLIC' | 'INTERNAL'>('PUBLIC')
const commentContent = ref('')
const submittingComment = ref(false)
const showLog = ref(true)
const showHistory = ref(false)

// 转派 / 调整紧急度 / 人工发起审批 / 客户满意度评价
const staffList = ref<UserSummaryVO[]>([])
const skillGroups = ref<SkillGroupVO[]>([])

const showReassignModal = ref(false)
const reassignForm = reactive({
  assigneeId: '' as string | number,
  skillGroupId: '' as string | number,
  reason: '',
})

const showPriorityModal = ref(false)
const priorityForm = reactive({
  priority: 'P1' as TicketPriority,
  reason: '',
})

const showApprovalModal = ref(false)
const approvalForm = reactive({
  actionType: 'ESCALATE_P0' as 'ESCALATE_P0' | 'COMPENSATION' | 'BATCH_CLOSE',
  reason: '',
  amount: '',
  affectedOrders: '' as string | number,
})

const ratingScore = ref(5)
const ratingHover = ref(0)
const ratingComment = ref('')
const submittingRating = ref(false)

const RATING_LABELS: Record<number, string> = {
  1: '非常不满意',
  2: '不太满意',
  3: '一般',
  4: '比较满意',
  5: '非常满意',
}

const PROGRESS_STEPS = [
  { key: 'CREATED', label: '已提交' },
  { key: 'PENDING_CLAIM', label: '待受理' },
  { key: 'IN_PROGRESS', label: '处理中' },
  { key: 'RESOLVED', label: '已解决' },
  { key: 'CLOSED', label: '已关闭' },
]

const currentStepIndex = computed(() => {
  const s = ticket.value?.status
  if (!s) return 0
  if (s === 'CREATED' || s === 'TRIAGING') return 0
  if (s === 'PENDING_CLAIM') return 1
  if (s === 'IN_PROGRESS' || s === 'WAITING_APPROVAL') return 2
  if (s === 'RESOLVED') return 3
  return 4
})

const canCustomerRate = computed(() => {
  if (!ticket.value) return false
  const settled = ticket.value.status === 'RESOLVED' || ticket.value.status === 'CLOSED'
  const isCreator = ticket.value.creatorId === auth.user?.userId
  return settled && isCreator && ticket.value.satisfactionScore == null
})

async function ensureStaffAndGroupsLoaded() {
  if (!auth.isStaff) return
  try {
    if (!staffList.value.length) {
      staffList.value = await listUsersApi(true)
    }
    if (!skillGroups.value.length) {
      skillGroups.value = await listSkillGroupsApi()
    }
  } catch {
    // 忽略加载异常
  }
}

async function openReassignModal() {
  if (!ticket.value) return
  await ensureStaffAndGroupsLoaded()
  reassignForm.assigneeId = ticket.value.assigneeId ?? ''
  reassignForm.skillGroupId = ticket.value.skillGroupId ?? ''
  reassignForm.reason = ''
  showReassignModal.value = true
}

async function submitReassign() {
  if (!ticket.value) return
  if (!reassignForm.assigneeId && !reassignForm.skillGroupId) {
    toast.push('请至少选择一个目标负责人或目标业务组', 'warn')
    return
  }
  actionLoading.value = true
  try {
    ticket.value = await reassignTicketApi(ticket.value.id, {
      assigneeId: reassignForm.assigneeId ? Number(reassignForm.assigneeId) : undefined,
      skillGroupId: reassignForm.skillGroupId ? Number(reassignForm.skillGroupId) : undefined,
      reason: reassignForm.reason.trim() || undefined,
    })
    toast.push('工单转派成功', 'ok')
    showReassignModal.value = false
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '转派失败', 'danger')
  } finally {
    actionLoading.value = false
  }
}

function openPriorityModal() {
  if (!ticket.value) return
  priorityForm.priority = ticket.value.priority
  priorityForm.reason = ''
  showPriorityModal.value = true
}

async function submitPriority() {
  if (!ticket.value) return
  actionLoading.value = true
  try {
    ticket.value = await updateTicketPriorityApi(ticket.value.id, {
      priority: priorityForm.priority,
      reason: priorityForm.reason.trim() || undefined,
    })
    toast.push(`已将紧急度调整为 ${PRIORITY_LABELS[priorityForm.priority]}，处理时效已自动重算`, 'ok')
    showPriorityModal.value = false
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '调整紧急度失败', 'danger')
  } finally {
    actionLoading.value = false
  }
}

function openApprovalModal() {
  approvalForm.actionType = 'ESCALATE_P0'
  approvalForm.reason = ''
  approvalForm.amount = ''
  approvalForm.affectedOrders = ''
  showApprovalModal.value = true
}

async function submitManualApproval() {
  if (!ticket.value || !approvalForm.reason.trim()) return
  actionLoading.value = true
  try {
    await createApprovalApi({
      ticketId: ticket.value.id,
      actionType: approvalForm.actionType,
      reason: approvalForm.reason.trim(),
      targetPriority: approvalForm.actionType === 'ESCALATE_P0' ? 'P0' : undefined,
      amount: approvalForm.actionType === 'COMPENSATION' ? approvalForm.amount.trim() || undefined : undefined,
      affectedOrders: approvalForm.affectedOrders ? Number(approvalForm.affectedOrders) : undefined,
    })
    toast.push('审批申请已提交，主管可在「审批中心」即时处理', 'ok', 4200)
    showApprovalModal.value = false
    await fetchDetail()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '提交审批失败', 'danger')
  } finally {
    actionLoading.value = false
  }
}

async function submitRating() {
  if (!ticket.value) return
  submittingRating.value = true
  try {
    ticket.value = await rateTicketApi(ticket.value.id, {
      score: ratingScore.value,
      comment: ratingComment.value.trim() || undefined,
    })
    toast.push('感谢您的评价，我们已收到您的服务反馈', 'ok')
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '提交评价失败', 'danger')
  } finally {
    submittingRating.value = false
  }
}

// 智能排查助手状态
const userQuestion = ref('')
const streaming = ref(false)
const showSteps = ref(false)
const steps = ref<SseStepEvent[]>([])
const tools = ref<SseToolEvent[]>([])
const citations = ref<SseCitationEvent[]>([])
const diagnosisText = ref('')
const interruptEvent = ref<SseInterruptEvent | null>(null)
const doneEvent = ref<SseDoneEvent | null>(null)
const streamError = ref('')
const activeCitation = ref<SseCitationEvent | null>(null)
let activeAbortController: AbortController | null = null

const parsedTriage = computed(() => {
  if (!ticket.value?.triagePayload) return null
  try {
    return JSON.parse(ticket.value.triagePayload) as { summary?: string; suspectedErrorCodes?: string[] }
  } catch {
    return null
  }
})

interface TextSegment {
  kind: 'text' | 'cite'
  value: string
  num?: number
}

const diagnosisSegments = computed<TextSegment[]>(() => {
  const raw = diagnosisText.value
  if (!raw) return []
  const parts: TextSegment[] = []
  const regex = /\[(S(\d+))\]/g
  let lastIdx = 0
  let match: RegExpExecArray | null
  while ((match = regex.exec(raw)) !== null) {
    if (match.index > lastIdx) {
      parts.push({ kind: 'text', value: raw.slice(lastIdx, match.index) })
    }
    parts.push({ kind: 'cite', value: match[1], num: Number(match[2]) })
    lastIdx = regex.lastIndex
  }
  if (lastIdx < raw.length) {
    parts.push({ kind: 'text', value: raw.slice(lastIdx) })
  }
  return parts
})

function citeCircle(num?: number): string {
  const circles = ['①', '②', '③', '④', '⑤', '⑥', '⑦', '⑧', '⑨']
  if (num && num >= 1 && num <= circles.length) return circles[num - 1]
  return `[${num ?? '?'}]`
}

function openCitationByRef(refId: string) {
  const found = citations.value.find((c) => c.refId === refId)
  if (found) activeCitation.value = found
}

async function fetchDetail() {
  loading.value = true
  try {
    ticket.value = await getTicketDetailApi(ticketId.value)
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载工单详情失败', 'danger')
  } finally {
    loading.value = false
  }
}

async function handleClaim() {
  if (!ticket.value) return
  actionLoading.value = true
  try {
    ticket.value = await claimTicketApi(ticket.value.id)
    toast.push('已受理该工单，现在可以开始排查处理', 'ok')
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '受理失败', 'warn')
    await fetchDetail()
  } finally {
    actionLoading.value = false
  }
}

async function handleTransition(targetStatus: string, reason: string) {
  if (!ticket.value) return
  actionLoading.value = true
  try {
    ticket.value = await transitionTicketApi(ticket.value.id, { targetStatus, reason })
    if (targetStatus === 'CLOSED') {
      toast.push('工单已关闭，系统正在后台整理本次排查经验供知识沉淀', 'ok', 4200)
    } else {
      toast.push(`工单状态已更新为「${STATUS_LABELS[targetStatus as keyof typeof STATUS_LABELS] || targetStatus}」`, 'ok')
    }
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '状态更新失败', 'danger')
  } finally {
    actionLoading.value = false
  }
}

async function submitComment() {
  if (!ticket.value || !commentContent.value.trim()) return
  submittingComment.value = true
  try {
    await addTicketCommentApi(ticket.value.id, {
      visibility: auth.isStaff ? commentVisibility.value : 'PUBLIC',
      content: commentContent.value.trim(),
    })
    commentContent.value = ''
    toast.push('消息已发送', 'ok')
    await fetchDetail()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '发送失败', 'danger')
  } finally {
    submittingComment.value = false
  }
}

async function startDiagnose() {
  if (!ticket.value || streaming.value) return
  steps.value = []
  tools.value = []
  citations.value = []
  diagnosisText.value = ''
  interruptEvent.value = null
  doneEvent.value = null
  streamError.value = ''
  streaming.value = true

  activeAbortController = new AbortController()
  try {
    await streamTicketDiagnosisApi(
      ticket.value.id,
      { userQuestion: userQuestion.value.trim() || undefined },
      activeAbortController.signal,
      {
        onStep: (evt) => {
          const idx = steps.value.findIndex((s) => s.step === evt.step)
          if (idx >= 0) steps.value[idx] = evt
          else steps.value.push(evt)
        },
        onTool: (evt) => {
          tools.value.push(evt)
        },
        onCitation: (evt) => {
          if (!citations.value.some((c) => c.refId === evt.refId)) {
            citations.value.push(evt)
          }
        },
        onToken: (delta) => {
          diagnosisText.value += delta
        },
        onInterrupt: (evt) => {
          interruptEvent.value = evt
          toast.push('检测到敏感操作，已自动提交审批单等待专家确认', 'warn', 4500)
        },
        onDone: (evt) => {
          doneEvent.value = evt
        },
        onError: (msg) => {
          streamError.value = msg
        },
      },
    )
    await fetchDetail()
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') {
      toast.push('已停止排查生成', 'info')
    } else {
      streamError.value = err instanceof Error ? err.message : '智能排查暂时不可用，请稍后重试'
    }
  } finally {
    streaming.value = false
    activeAbortController = null
  }
}

function stopDiagnose() {
  if (activeAbortController) activeAbortController.abort()
}

function applyReplyDraft() {
  if (!doneEvent.value?.replyDraft) return
  commentVisibility.value = 'PUBLIC'
  commentContent.value = doneEvent.value.replyDraft
  toast.push('已填入客户回复框，您可以修改后发送', 'ok')
}

onMounted(() => {
  timerHandle = window.setInterval(() => {
    nowMs.value = Date.now()
  }, 1000)
  fetchDetail()
})

onUnmounted(() => {
  stopDiagnose()
  if (timerHandle !== null) window.clearInterval(timerHandle)
})
</script>

<template>
  <div class="animate-in">
    <div class="top-bar">
      <button class="btn btn-ghost btn-sm" @click="router.push('/tickets')">
        <ArrowLeft :size="14" />
        <span>返回工单中心</span>
      </button>

      <div v-if="ticket" class="top-actions">
        <button
          v-if="auth.isStaff && ticket.status !== 'CLOSED'"
          class="btn btn-sm"
          :disabled="actionLoading"
          @click="openReassignModal"
        >
          <ArrowLeftRight :size="13" />
          <span>转派</span>
        </button>
        <button
          v-if="auth.isStaff && ticket.status !== 'CLOSED'"
          class="btn btn-sm"
          :disabled="actionLoading"
          @click="openPriorityModal"
        >
          <Flag :size="13" />
          <span>调整紧急度</span>
        </button>
        <button
          v-if="auth.isStaff && (ticket.status === 'IN_PROGRESS' || ticket.status === 'PENDING_CLAIM')"
          class="btn btn-sm"
          :disabled="actionLoading"
          @click="openApprovalModal"
        >
          <ShieldAlert :size="13" />
          <span>发起审批</span>
        </button>
        <button
          v-if="auth.isStaff && ticket.status === 'PENDING_CLAIM'"
          class="btn btn-primary btn-sm"
          :disabled="actionLoading"
          @click="handleClaim"
        >
          <UserCheck :size="14" />
          <span>受理此工单</span>
        </button>
        <button
          v-if="auth.isStaff && ticket.status === 'IN_PROGRESS'"
          class="btn btn-ok btn-sm"
          :disabled="actionLoading"
          @click="handleTransition('RESOLVED', '已完成问题定位与修复验证')"
        >
          <CheckCircle2 :size="14" />
          <span>标记已解决</span>
        </button>
        <button
          v-if="ticket.status === 'RESOLVED'"
          class="btn btn-sm"
          :disabled="actionLoading"
          @click="handleTransition('IN_PROGRESS', '问题仍需进一步核实，重新打开工单')"
        >
          <RotateCcw :size="13" />
          <span>重新打开</span>
        </button>
        <button
          v-if="ticket.status === 'RESOLVED'"
          class="btn btn-primary btn-sm"
          :disabled="actionLoading"
          @click="handleTransition('CLOSED', '客户确认问题已解决，关闭工单')"
        >
          <span>确认结单</span>
        </button>
      </div>
    </div>

    <div v-if="loading && !ticket" class="card empty-state">正在加载工单信息...</div>

    <div v-else-if="ticket" class="detail-grid" :class="{ 'single-col': !auth.isStaff }">
      <!-- 左侧：工单正文、日志、沟通记录 -->
      <div class="left-col">
        <section class="card section-pad">
          <!-- 工单进度步骤条 -->
          <div class="stepper" role="list" aria-label="工单处理进度">
            <div
              v-for="(step, idx) in PROGRESS_STEPS"
              :key="step.key"
              class="stepper-item"
              :class="{
                done: idx < currentStepIndex,
                active: idx === currentStepIndex,
              }"
            >
              <div class="stepper-node">
                <span class="stepper-dot">{{ idx < currentStepIndex ? '✓' : idx + 1 }}</span>
                <span class="stepper-label">
                  {{ idx === 2 && ticket.status === 'WAITING_APPROVAL' ? '审批中' : step.label }}
                </span>
              </div>
              <div v-if="idx < PROGRESS_STEPS.length - 1" class="stepper-line" />
            </div>
          </div>

          <div class="meta-badges">
            <span class="mono ticket-no">{{ ticket.ticketNo }}</span>
            <span class="badge" :class="priorityBadgeClass(ticket.priority)">
              {{ PRIORITY_LABELS[ticket.priority] || ticket.priority }}
            </span>
            <span class="badge" :class="statusBadgeClass(ticket.status)">
              {{ STATUS_LABELS[ticket.status] || ticket.status }}
            </span>
            <span
              class="sla-tag"
              :class="
                `sla-${
                  formatSlaCountdown(
                    ticket.slaResolveDue,
                    nowMs,
                    ticket.status === 'RESOLVED' || ticket.status === 'CLOSED',
                  ).tone
                }`
              "
            >
              <Clock :size="12" />
              {{
                formatSlaCountdown(
                  ticket.slaResolveDue,
                  nowMs,
                  ticket.status === 'RESOLVED' || ticket.status === 'CLOSED',
                ).text
              }}
            </span>
          </div>

          <h1 class="detail-title">{{ ticket.title }}</h1>

          <div class="people-row">
            <div class="person">
              <span class="avatar sm" :style="{ background: avatarColor(ticket.creatorName) }">
                {{ avatarInitial(ticket.creatorName) }}
              </span>
              <span>提交人：<strong>{{ ticket.creatorName || '企业客户' }}</strong></span>
            </div>
            <div class="person">
              <span>处理组：<strong>{{ ticket.skillGroupName || '待分配' }}</strong></span>
            </div>
            <div class="person">
              <span>负责人：<strong>{{ ticket.assigneeName || '暂未受理' }}</strong></span>
            </div>
          </div>

          <p class="detail-desc">{{ ticket.description }}</p>

          <div v-if="parsedTriage?.summary" class="triage-note">
            <Sparkles :size="14" class="triage-icon" />
            <div>
              <strong>智能初判：</strong>{{ parsedTriage.summary }}
            </div>
          </div>

          <div v-if="ticket.errorLog" class="log-wrap">
            <button class="log-toggle" @click="showLog = !showLog">
              <component :is="showLog ? ChevronDown : ChevronRight" :size="14" />
              <span>客户附带的报错日志</span>
            </button>
            <pre v-if="showLog" class="log-pre mono">{{ ticket.errorLog }}</pre>
          </div>
        </section>

        <!-- 客户满意度评价卡片（已解决 / 已关闭工单） -->
        <section
          v-if="ticket.satisfactionScore != null || canCustomerRate"
          class="card section-pad csat-card"
        >
          <div class="csat-head">
            <h3 class="sec-title" style="margin: 0">服务满意度评价</h3>
            <span v-if="ticket.ratedTime" class="muted-note">
              评价于 {{ formatDateTime(ticket.ratedTime) }}
            </span>
          </div>

          <div v-if="ticket.satisfactionScore != null" class="csat-result">
            <div class="star-row">
              <Star
                v-for="n in 5"
                :key="n"
                :size="20"
                class="star-icon"
                :class="{ filled: n <= ticket.satisfactionScore }"
                :fill="n <= ticket.satisfactionScore ? '#f59e0b' : 'none'"
              />
              <span class="csat-score-text">
                {{ ticket.satisfactionScore }}.0 分 · {{ RATING_LABELS[ticket.satisfactionScore] || '' }}
              </span>
            </div>
            <p v-if="ticket.satisfactionComment" class="csat-comment">{{ ticket.satisfactionComment }}</p>
          </div>

          <form v-else class="csat-form" @submit.prevent="submitRating">
            <p class="csat-tip">问题已处理完成，欢迎为本次技术支持服务打分：</p>
            <div class="star-picker">
              <button
                v-for="n in 5"
                :key="n"
                type="button"
                class="star-btn"
                :aria-label="`${n}星`"
                @mouseenter="ratingHover = n"
                @mouseleave="ratingHover = 0"
                @click="ratingScore = n"
              >
                <Star
                  :size="24"
                  class="star-icon"
                  :class="{ filled: n <= (ratingHover || ratingScore) }"
                  :fill="n <= (ratingHover || ratingScore) ? '#f59e0b' : 'none'"
                />
              </button>
              <span class="csat-score-text">{{ RATING_LABELS[ratingHover || ratingScore] }}</span>
            </div>
            <textarea
              v-model="ratingComment"
              class="textarea"
              style="min-height: 72px"
              placeholder="补充您对本次服务响应速度与处理结果的建议（选填）..."
            />
            <div class="composer-foot">
              <button type="submit" class="btn btn-primary btn-sm" :disabled="submittingRating">
                {{ submittingRating ? '提交中...' : '提交服务评价' }}
              </button>
            </div>
          </form>
        </section>

        <!-- 沟通记录 -->
        <section class="card section-pad">
          <h3 class="sec-title">处理沟通与排查记录（{{ ticket.comments.length }}）</h3>

          <div class="comment-list">
            <div v-if="ticket.comments.length === 0" class="muted-note">暂无沟通记录，请在下方回复客户或记录内部排查结论。</div>
            <div
              v-for="c in ticket.comments"
              :key="c.id"
              class="comment-card"
              :class="{ internal: c.visibility === 'INTERNAL' }"
            >
              <div class="comment-head">
                <span class="avatar sm" :style="{ background: avatarColor(c.authorName) }">
                  {{ avatarInitial(c.authorName) }}
                </span>
                <strong>{{ c.authorName || '服务成员' }}</strong>
                <span v-if="c.authorRole" class="role-pill">{{ ROLE_LABELS[c.authorRole] || c.authorRole }}</span>
                <span v-if="c.visibility === 'INTERNAL'" class="badge badge-warn">
                  <Lock :size="11" />
                  内部备注
                </span>
                <span class="comment-time">{{ formatDateTime(c.createTime) }}</span>
              </div>
              <div class="comment-body">{{ c.content }}</div>
            </div>
          </div>

          <form class="composer" @submit.prevent="submitComment">
            <div class="composer-bar">
              <div v-if="auth.isStaff" class="vis-tabs">
                <button
                  type="button"
                  class="vis-tab"
                  :class="{ active: commentVisibility === 'PUBLIC' }"
                  @click="commentVisibility = 'PUBLIC'"
                >
                  回复客户
                </button>
                <button
                  type="button"
                  class="vis-tab"
                  :class="{ active: commentVisibility === 'INTERNAL' }"
                  @click="commentVisibility = 'INTERNAL'"
                >
                  <Lock :size="12" />
                  仅团队内部可见
                </button>
              </div>
              <span v-else class="composer-hint">补充说明问题现象</span>
            </div>
            <textarea
              v-model="commentContent"
              class="textarea"
              :placeholder="
                commentVisibility === 'INTERNAL'
                  ? '记录内部排查过程与解决方案，结单后可沉淀为团队知识...'
                  : '输入要发送给客户的回复内容...'
              "
              required
            />
            <div class="composer-foot">
              <button type="submit" class="btn btn-primary btn-sm" :disabled="submittingComment">
                <Send :size="13" />
                <span>{{ submittingComment ? '发送中...' : commentVisibility === 'INTERNAL' ? '保存内部备注' : '发送回复' }}</span>
              </button>
            </div>
          </form>
        </section>

        <!-- 处理动态 -->
        <section class="card section-pad">
          <button class="collapse-trigger" @click="showHistory = !showHistory">
            <component :is="showHistory ? ChevronDown : ChevronRight" :size="15" />
            <span>工单流转记录（{{ ticket.eventLogs.length }}）</span>
          </button>
          <div v-if="showHistory" class="history-list">
            <div v-for="evt in ticket.eventLogs" :key="evt.id" class="history-row">
              <span class="history-time">{{ formatDateTime(evt.createTime) }}</span>
              <span class="history-label">{{ formatEventType(evt.eventType) }}</span>
              <span v-if="evt.toStatus" class="badge badge-neutral">
                {{ STATUS_LABELS[evt.toStatus as keyof typeof STATUS_LABELS] || evt.toStatus }}
              </span>
            </div>
          </div>
        </section>
      </div>

      <!-- 右侧：智能排查助手（自然、克制、零技术黑话） -->
      <aside v-if="auth.isStaff" class="assistant-col">
        <div class="card assistant-card">
          <div class="assistant-head">
            <div class="assistant-title">
              <Sparkles :size="16" class="assistant-icon" />
              <span>智能排查助手</span>
            </div>
            <span class="assistant-tag">结合团队手册与客户记录</span>
          </div>

          <div class="assistant-controls">
            <input
              v-model="userQuestion"
              class="input"
              placeholder="输入想重点排查的问题（留空则自动全面分析）"
              :disabled="streaming"
              @keyup.enter="startDiagnose"
            />
            <button v-if="!streaming" class="btn btn-primary" style="width: 100%" @click="startDiagnose">
              <Sparkles :size="14" />
              <span>开始智能排查</span>
            </button>
            <button v-else class="btn btn-danger" style="width: 100%" @click="stopDiagnose">
              <Square :size="13" />
              <span>停止生成</span>
            </button>
          </div>

          <!-- 折叠展示排查过程 -->
          <div v-if="steps.length || tools.length" class="steps-wrap">
            <button class="steps-toggle" @click="showSteps = !showSteps">
              <component :is="showSteps ? ChevronDown : ChevronRight" :size="14" />
              <span>
                {{
                  streaming
                    ? '正在为您检索手册并核对客户状态...'
                    : `已完成排查（查阅 ${citations.length} 篇文档 · ${tools.length} 项服务核验）`
                }}
              </span>
            </button>
            <div v-if="showSteps" class="steps-body">
              <div v-for="s in steps" :key="s.step" class="step-row">
                <span class="step-dot" :class="`dot-${s.status}`" />
                <span>{{ STEP_LABELS[s.step] || s.message }}</span>
              </div>
              <div v-for="(t, i) in tools" :key="i" class="step-row tool-row">
                <span class="step-dot dot-completed" />
                <span>{{ TOOL_LABELS[t.toolName] || t.toolName }}</span>
              </div>
            </div>
          </div>

          <div v-if="streamError" class="stream-err">
            <AlertTriangle :size="15" />
            <span>{{ streamError }}</span>
          </div>

          <!-- 需要主管审批提示卡 -->
          <div v-if="interruptEvent" class="approval-alert">
            <div class="aa-head">
              <ShieldAlert :size="15" />
              <span>已发起审批：{{ formatActionType(interruptEvent.actionType) }}</span>
            </div>
            <p class="aa-desc">{{ interruptEvent.reason }}</p>
            <button class="btn btn-primary btn-sm" @click="router.push('/approvals')">前往审批中心处理</button>
          </div>

          <!-- 排查正文 -->
          <div class="assistant-body">
            <div v-if="!diagnosisText && !streaming" class="assistant-empty">
              点击上方按钮，助手会自动结合您所在业务组有权限查看的排障手册、客户历史工单和实时服务状态，给出排查思路与建议回复。
            </div>
            <div v-else class="diagnosis-text">
              <template v-for="(seg, idx) in diagnosisSegments" :key="idx">
                <button
                  v-if="seg.kind === 'cite'"
                  type="button"
                  class="cite-pill"
                  :title="`查看参考依据 ${seg.num}`"
                  @click="openCitationByRef(seg.value)"
                >
                  {{ citeCircle(seg.num) }}
                </button>
                <span v-else>{{ seg.value }}</span>
              </template>
              <span v-if="streaming" class="cursor-blink" />
            </div>
          </div>

          <!-- 参考依据列表 -->
          <div v-if="citations.length" class="refs-box">
            <div class="refs-head">
              <BookOpen :size="13" />
              <span>参考依据（点击阅读全文片段）</span>
            </div>
            <div class="refs-list">
              <button
                v-for="(cit, idx) in citations"
                :key="cit.refId"
                type="button"
                class="ref-item"
                @click="activeCitation = cit"
              >
                <span class="ref-num">{{ citeCircle(idx + 1) }}</span>
                <span class="ref-title">{{ cit.title }}</span>
              </button>
            </div>
          </div>

          <!-- 建议客户回复 -->
          <div v-if="doneEvent?.replyDraft" class="reply-draft-box">
            <div class="rd-head">
              <span>建议回复客户</span>
              <button class="btn btn-sm" @click="applyReplyDraft">一键填入回复框</button>
            </div>
            <p class="rd-text">{{ doneEvent.replyDraft }}</p>
          </div>
        </div>
      </aside>
    </div>

    <!-- 参考依据阅读抽屉（Teleport 至 body，避免被外层动画容器影响 fixed 定位） -->
    <Teleport to="body">
      <div v-if="activeCitation" class="drawer-backdrop" @click.self="activeCitation = null">
        <div class="drawer-panel">
          <div class="drawer-head">
            <div>
              <div class="drawer-sub">参考知识文档</div>
              <h3 class="drawer-title">{{ activeCitation.title }}</h3>
            </div>
            <button class="btn btn-ghost btn-sm" aria-label="关闭" @click="activeCitation = null">
              <X :size="16" />
            </button>
          </div>
          <div class="drawer-body">
            <div class="drawer-tags">
              <span v-for="t in activeCitation.aclTags" :key="t" class="badge badge-info">
                {{ formatAclTag(t) }}
              </span>
            </div>
            <div class="drawer-content">{{ activeCitation.snippet }}</div>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- 转派工单弹窗 -->
    <Teleport to="body">
      <div v-if="showReassignModal" class="modal-backdrop" @click.self="showReassignModal = false">
        <div class="modal-panel small-modal">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">转派工单</h3>
              <p class="modal-sub">将此工单转交给其他客服同事，或跨业务组移交处理。</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showReassignModal = false">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitReassign">
            <label class="field">
              <span>转交至处理人</span>
              <select v-model="reassignForm.assigneeId" class="select">
                <option value="">不指定个人（退回业务组待受理池）</option>
                <option v-for="u in staffList" :key="u.id" :value="u.id">
                  {{ u.displayName }}（{{ ROLE_LABELS[u.role] || u.role }}）
                </option>
              </select>
            </label>
            <label class="field">
              <span>所属业务组</span>
              <select v-model="reassignForm.skillGroupId" class="select">
                <option value="">保持原业务组不变</option>
                <option v-for="g in skillGroups" :key="g.id" :value="g.id">
                  {{ g.groupName }}
                </option>
              </select>
            </label>
            <label class="field">
              <span>转派说明</span>
              <textarea
                v-model="reassignForm.reason"
                class="textarea"
                placeholder="简述当前已排查进展与需要同事协助定位的要点..."
              />
            </label>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showReassignModal = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="actionLoading">
                {{ actionLoading ? '处理中...' : '确认转派' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>

    <!-- 调整紧急度弹窗 -->
    <Teleport to="body">
      <div v-if="showPriorityModal" class="modal-backdrop" @click.self="showPriorityModal = false">
        <div class="modal-panel small-modal">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">调整工单紧急度</h3>
              <p class="modal-sub">修改后系统将按新等级自动重新计算服务承诺时效。</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showPriorityModal = false">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitPriority">
            <label class="field">
              <span>目标紧急度</span>
              <select v-model="priorityForm.priority" class="select">
                <option value="P0">P0 紧急（15 分钟响应 / 2 小时解决）</option>
                <option value="P1">P1 高优（30 分钟响应 / 4 小时解决）</option>
                <option value="P2">P2 普通（2 小时响应 / 24 小时解决）</option>
                <option value="P3">P3 低优（8 小时响应 / 48 小时解决）</option>
              </select>
            </label>
            <label class="field">
              <span>调整原因</span>
              <input
                v-model="priorityForm.reason"
                class="input"
                placeholder="例如：影响大客户线上结算链路，需升级加急处理"
              />
            </label>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showPriorityModal = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="actionLoading">
                {{ actionLoading ? '保存中...' : '保存调整' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>

    <!-- 手动发起主管审批弹窗 -->
    <Teleport to="body">
      <div v-if="showApprovalModal" class="modal-backdrop" @click.self="showApprovalModal = false">
        <div class="modal-panel small-modal">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">发起主管审批</h3>
              <p class="modal-sub">提交至审批中心，待二线专家或管理员批准后生效。</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showApprovalModal = false">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitManualApproval">
            <label class="field">
              <span>审批事项 *</span>
              <select v-model="approvalForm.actionType" class="select">
                <option value="ESCALATE_P0">升级为 P0 紧急事故</option>
                <option value="COMPENSATION">客户服务赔付申请</option>
                <option value="BATCH_CLOSE">批量关闭关联工单</option>
              </select>
            </label>
            <label v-if="approvalForm.actionType === 'COMPENSATION'" class="field">
              <span>申请赔付金额 / 方案</span>
              <input v-model="approvalForm.amount" class="input" placeholder="例如：¥500 服务代金券" />
            </label>
            <label class="field">
              <span>受影响订单 / 客户数（选填）</span>
              <input
                v-model="approvalForm.affectedOrders"
                type="number"
                min="1"
                class="input"
                placeholder="例如：12"
              />
            </label>
            <label class="field">
              <span>申请事由 *</span>
              <textarea
                v-model="approvalForm.reason"
                class="textarea"
                placeholder="请说明业务影响范围与审批依据..."
                required
              />
            </label>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showApprovalModal = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="actionLoading">
                {{ actionLoading ? '提交中...' : '提交审批单' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.top-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.top-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.detail-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(350px, 0.95fr);
  gap: 18px;
  align-items: start;
}

.detail-grid.single-col {
  grid-template-columns: 1fr;
}

.left-col {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.section-pad {
  padding: 20px 22px;
}

.meta-badges {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.ticket-no {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.sla-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 500;
  padding: 2px 9px;
  border-radius: 6px;
}

.sla-ok {
  background: var(--signal-ok-soft);
  color: var(--signal-ok);
}

.sla-warn {
  background: var(--signal-warn-soft);
  color: var(--signal-warn);
}

.sla-danger {
  background: var(--signal-danger-soft);
  color: var(--signal-danger);
}

.sla-neutral {
  background: var(--bg-subtle);
  color: var(--ink-secondary);
}

.detail-title {
  margin: 0 0 12px;
  font-size: 20px;
  font-weight: 700;
  line-height: 1.38;
}

.people-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 18px;
  padding: 10px 14px;
  background: var(--bg-canvas);
  border-radius: var(--radius-sm);
  font-size: 12.5px;
  color: var(--ink-secondary);
  margin-bottom: 14px;
}

.person {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.sm {
  width: 22px;
  height: 22px;
  font-size: 11px;
}

.detail-desc {
  margin: 0;
  color: var(--ink-primary);
  white-space: pre-wrap;
  line-height: 1.7;
}

.triage-note {
  margin-top: 14px;
  padding: 11px 14px;
  border-radius: var(--radius-sm);
  background: var(--accent-primary-soft);
  color: var(--ink-primary);
  font-size: 13px;
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.triage-icon {
  color: var(--accent-primary);
  margin-top: 2px;
  flex-shrink: 0;
}

.log-wrap {
  margin-top: 14px;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-sm);
  overflow: hidden;
}

.log-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 12px;
  border: none;
  background: var(--bg-canvas);
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
  cursor: pointer;
}

.log-pre {
  margin: 0;
  padding: 12px 14px;
  background: #1e293b;
  color: #f1f5f9;
  font-size: 12px;
  overflow-x: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.sec-title {
  margin: 0 0 14px;
  font-size: 15px;
  font-weight: 600;
}

.comment-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 16px;
}

.comment-card {
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-hairline);
  background: var(--bg-surface);
}

.comment-card.internal {
  background: var(--signal-warn-soft);
  border-color: #fde68a;
}

.comment-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  margin-bottom: 6px;
}

.role-pill {
  font-size: 11px;
  color: var(--ink-muted);
}

.comment-time {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--ink-muted);
}

.comment-body {
  white-space: pre-wrap;
  font-size: 13.5px;
  line-height: 1.65;
}

.composer {
  display: flex;
  flex-direction: column;
  gap: 9px;
  border-top: 1px solid var(--border-hairline);
  padding-top: 14px;
}

.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.vis-tabs {
  display: inline-flex;
  background: var(--bg-subtle);
  padding: 3px;
  border-radius: var(--radius-sm);
  gap: 3px;
}

.vis-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
}

.vis-tab.active {
  background: var(--bg-surface);
  color: var(--ink-primary);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.composer-hint {
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.composer-foot {
  display: flex;
  justify-content: flex-end;
}

.collapse-trigger {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  background: transparent;
  border: none;
  padding: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-secondary);
  cursor: pointer;
}

.history-list {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.history-row {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.history-time {
  color: var(--ink-muted);
  font-size: 12px;
  width: 105px;
}

.history-label {
  font-weight: 500;
  color: var(--ink-primary);
}

/* 右侧智能排查助手 */
.assistant-col {
  position: sticky;
  top: 20px;
}

.assistant-card {
  overflow: hidden;
}

.assistant-head {
  padding: 15px 18px;
  border-bottom: 1px solid var(--border-hairline);
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: linear-gradient(90deg, #eff6ff 0%, #ffffff 100%);
}

.assistant-title {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--ink-primary);
}

.assistant-icon {
  color: var(--accent-primary);
}

.assistant-tag {
  font-size: 11.5px;
  color: var(--ink-muted);
}

.assistant-controls {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 9px;
  border-bottom: 1px solid var(--border-hairline);
}

.steps-wrap {
  border-bottom: 1px solid var(--border-hairline);
  background: var(--bg-canvas);
}

.steps-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 9px 14px;
  border: none;
  background: transparent;
  font-size: 12px;
  color: var(--ink-secondary);
  cursor: pointer;
}

.steps-body {
  padding: 0 16px 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.step-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--ink-secondary);
}

.step-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.dot-running {
  background: var(--signal-warn);
}

.dot-completed {
  background: var(--signal-ok);
}

.dot-failed {
  background: var(--signal-danger);
}

.stream-err {
  margin: 12px 16px 0;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--signal-danger-soft);
  color: var(--signal-danger);
  font-size: 12.5px;
  display: flex;
  align-items: center;
  gap: 7px;
}

.approval-alert {
  margin: 12px 16px 0;
  padding: 13px 14px;
  border-radius: var(--radius-sm);
  background: var(--signal-warn-soft);
  border: 1px solid #fde68a;
}

.aa-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--signal-warn);
}

.aa-desc {
  margin: 6px 0 10px;
  font-size: 12.5px;
  color: var(--ink-primary);
}

.assistant-body {
  padding: 16px 18px;
  min-height: 180px;
  max-height: 400px;
  overflow-y: auto;
}

.assistant-empty {
  font-size: 13px;
  color: var(--ink-muted);
  line-height: 1.7;
}

.diagnosis-text {
  font-size: 13.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  word-break: break-word;
}

.cite-pill {
  border: none;
  background: var(--accent-primary-soft);
  color: var(--accent-primary);
  font-size: 12px;
  font-weight: 600;
  padding: 0 5px;
  margin: 0 2px;
  border-radius: 4px;
  cursor: pointer;
}

.cite-pill:hover {
  background: var(--accent-primary);
  color: #ffffff;
}

.cursor-blink {
  display: inline-block;
  width: 6px;
  height: 14px;
  margin-left: 3px;
  vertical-align: middle;
  background: var(--accent-primary);
  animation: blink 0.8s steps(2) infinite;
}

@keyframes blink {
  50% {
    opacity: 0;
  }
}

.refs-box {
  padding: 12px 16px;
  border-top: 1px solid var(--border-hairline);
  background: var(--bg-canvas);
}

.refs-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-secondary);
  margin-bottom: 8px;
}

.refs-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ref-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-hairline);
  background: var(--bg-surface);
  cursor: pointer;
  text-align: left;
  font-size: 12.5px;
}

.ref-item:hover {
  border-color: var(--accent-primary);
}

.ref-num {
  color: var(--accent-primary);
  font-weight: 700;
}

.ref-title {
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.reply-draft-box {
  padding: 13px 16px;
  border-top: 1px solid var(--border-hairline);
  background: var(--signal-ok-soft);
}

.rd-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--signal-ok);
  margin-bottom: 6px;
}

.rd-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  white-space: pre-wrap;
}

/* 抽屉 */
.drawer-head {
  padding: 18px 22px;
  border-bottom: 1px solid var(--border-hairline);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.drawer-sub {
  font-size: 12px;
  color: var(--ink-muted);
  margin-bottom: 4px;
}

.drawer-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
}

.drawer-body {
  padding: 18px 22px;
  overflow-y: auto;
  flex: 1;
}

.drawer-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 14px;
}

.drawer-content {
  font-size: 13.5px;
  line-height: 1.75;
  white-space: pre-wrap;
  color: var(--ink-primary);
}

.empty-state {
  padding: 40px;
  text-align: center;
  color: var(--ink-muted);
}

.muted-note {
  font-size: 13px;
  color: var(--ink-muted);
}

/* 工单进度步骤条 */
.stepper {
  display: flex;
  align-items: center;
  padding-bottom: 16px;
  margin-bottom: 16px;
  border-bottom: 1px solid var(--border-hairline);
}

.stepper-item {
  display: flex;
  align-items: center;
  flex: 1;
}

.stepper-item:last-child {
  flex: 0 0 auto;
}

.stepper-node {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.stepper-dot {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 1.5px solid var(--border-strong);
  background: var(--bg-surface);
  color: var(--ink-muted);
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.stepper-label {
  font-size: 12.5px;
  color: var(--ink-muted);
  font-weight: 500;
}

.stepper-item.done .stepper-dot {
  border-color: var(--signal-ok);
  background: var(--signal-ok);
  color: #ffffff;
}

.stepper-item.done .stepper-label {
  color: var(--ink-secondary);
}

.stepper-item.active .stepper-dot {
  border-color: var(--accent-primary);
  background: var(--accent-primary);
  color: #ffffff;
}

.stepper-item.active .stepper-label {
  color: var(--accent-primary);
  font-weight: 600;
}

.stepper-line {
  flex: 1;
  height: 2px;
  margin: 0 10px;
  background: var(--border-hairline);
  border-radius: 2px;
}

.stepper-item.done .stepper-line {
  background: var(--signal-ok);
}

/* 客户满意度评价 */
.csat-card {
  border-color: #fde68a;
  background: linear-gradient(180deg, #fffdf5 0%, #ffffff 100%);
}

.csat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.csat-tip {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.star-row,
.star-picker {
  display: flex;
  align-items: center;
  gap: 6px;
}

.star-btn {
  border: none;
  background: transparent;
  padding: 2px;
  cursor: pointer;
  display: inline-flex;
  transition: transform 0.12s ease;
}

.star-btn:hover {
  transform: scale(1.12);
}

.star-icon {
  color: #cbd5e1;
}

.star-icon.filled {
  color: #f59e0b;
}

.csat-score-text {
  margin-left: 6px;
  font-size: 13px;
  font-weight: 600;
  color: #b45309;
}

.csat-comment {
  margin: 10px 0 0;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-canvas);
  font-size: 13px;
  color: var(--ink-primary);
}

.csat-form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

/* 弹窗表单样式 */
.small-modal {
  max-width: 480px;
}

.modal-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.modal-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
}

.modal-sub {
  margin: 3px 0 0;
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.form-stack {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
}

.modal-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}

@media (max-width: 1140px) {
  .detail-grid {
    grid-template-columns: 1fr;
  }

  .assistant-col {
    position: static;
  }
}
</style>
