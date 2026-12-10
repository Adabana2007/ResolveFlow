<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  AlertCircle,
  Clock,
  Download,
  Plus,
  RefreshCw,
  Search,
  UserCheck,
} from 'lucide-vue-next'
import {
  claimTicketApi,
  createTicketApi,
  listSkillGroupsApi,
  listTicketsApi,
} from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type { SkillGroupVO, TicketSummaryVO } from '@/types/api'
import {
  avatarColor,
  avatarInitial,
  formatDateTime,
  formatSlaCountdown,
  PRIORITY_LABELS,
  priorityBadgeClass,
  STATUS_LABELS,
  statusBadgeClass,
} from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const loading = ref(false)
const claimingId = ref<number | null>(null)
const tickets = ref<TicketSummaryVO[]>([])
const total = ref(0)
const skillGroups = ref<SkillGroupVO[]>([])
const nowMs = ref(Date.now())
let timerHandle: number | null = null

const filters = reactive({
  status: '',
  priority: '',
  skillGroupId: '' as string | number,
  mineOnly: false,
  keyword: '',
  pageNum: 1,
  pageSize: 20,
})

const showCreateModal = ref(false)
const creating = ref(false)
const createForm = reactive({
  title: '',
  description: '',
  errorLog: '',
  priority: 'P1',
  skillGroupId: '' as string | number,
})

const statusTabs = [
  { key: '', label: '全部工单' },
  { key: 'PENDING_CLAIM', label: '待受理' },
  { key: 'IN_PROGRESS', label: '处理中' },
  { key: 'WAITING_APPROVAL', label: '审批中' },
  { key: 'RESOLVED', label: '已解决' },
  { key: 'CLOSED', label: '已关闭' },
]

const pendingCount = computed(() => tickets.value.filter((t) => t.status === 'PENDING_CLAIM').length)
const activeCount = computed(() => tickets.value.filter((t) => t.status === 'IN_PROGRESS').length)
const approvalCount = computed(() => tickets.value.filter((t) => t.status === 'WAITING_APPROVAL').length)

async function fetchTickets() {
  loading.value = true
  try {
    const res = await listTicketsApi({
      status: filters.status || undefined,
      priority: filters.priority || undefined,
      skillGroupId: filters.skillGroupId ? Number(filters.skillGroupId) : undefined,
      mineOnly: filters.mineOnly,
      keyword: filters.keyword.trim() || undefined,
      pageNum: filters.pageNum,
      pageSize: filters.pageSize,
    })
    tickets.value = res.records
    total.value = res.total
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载工单列表失败', 'danger')
  } finally {
    loading.value = false
  }
}

async function exportCsv() {
  if (!tickets.value.length) {
    toast.push('当前筛选条件下暂无可导出的工单', 'warn')
    return
  }
  const escapeCell = (val: string) => `"${val.replace(/"/g, '""')}"`
  const header = ['工单编号', '标题', '紧急度', '状态', '提交客户', '处理组', '负责人', '创建时间']
  const rows = tickets.value.map((t) => [
    t.ticketNo,
    t.title,
    PRIORITY_LABELS[t.priority] || t.priority,
    STATUS_LABELS[t.status] || t.status,
    t.creatorName || '企业客户',
    t.skillGroupName || '待分配',
    t.assigneeName || '待接单',
    formatDateTime(t.createTime),
  ])
  const csvBody = [header, ...rows].map((r) => r.map(escapeCell).join(',')).join('\r\n')
  const blob = new Blob([`\uFEFF${csvBody}`], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  const stamp = new Date().toISOString().slice(0, 10)
  link.download = `resolveflow-tickets-${stamp}.csv`
  document.body.appendChild(link)
  link.click()
  document.body.removeChild(link)
  URL.revokeObjectURL(url)
  toast.push(`已导出当前 ${tickets.value.length} 条工单明细（CSV）`, 'ok')
}

async function handleClaim(ticket: TicketSummaryVO) {
  claimingId.value = ticket.id
  try {
    await claimTicketApi(ticket.id)
    toast.push(`已受理 ${ticket.ticketNo}，正在为您打开工单`, 'ok')
    await router.push(`/tickets/${ticket.id}`)
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '该工单已被其他同事受理', 'warn')
    await fetchTickets()
  } finally {
    claimingId.value = null
  }
}

async function submitCreate() {
  if (!createForm.title.trim() || !createForm.description.trim()) {
    toast.push('请填写问题标题与详细描述', 'warn')
    return
  }
  creating.value = true
  try {
    const created = await createTicketApi({
      title: createForm.title.trim(),
      description: createForm.description.trim(),
      errorLog: createForm.errorLog.trim() || undefined,
      priority: createForm.priority,
      skillGroupId: createForm.skillGroupId ? Number(createForm.skillGroupId) : undefined,
    })
    toast.push(`工单 ${created.ticketNo} 已提交，系统正在自动分配处理组`, 'ok')
    showCreateModal.value = false
    createForm.title = ''
    createForm.description = ''
    createForm.errorLog = ''
    await fetchTickets()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '提交工单失败', 'danger')
  } finally {
    creating.value = false
  }
}

onMounted(async () => {
  timerHandle = window.setInterval(() => {
    nowMs.value = Date.now()
  }, 1000)
  try {
    skillGroups.value = await listSkillGroupsApi()
  } catch {
    // 忽略分组加载失败
  }
  await fetchTickets()
})

onUnmounted(() => {
  if (timerHandle !== null) window.clearInterval(timerHandle)
})
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">工单中心</h1>
        <p class="page-subtitle">统一受理客户反馈与线上故障，实时跟踪处理时效与服务进度。</p>
      </div>
      <div class="header-actions">
        <button v-if="auth.isStaff" class="btn" :disabled="!tickets.length" @click="exportCsv">
          <Download :size="14" />
          <span>导出 CSV</span>
        </button>
        <button class="btn" :disabled="loading" @click="fetchTickets">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
        <button class="btn btn-primary" @click="showCreateModal = true">
          <Plus :size="15" />
          <span>新建工单</span>
        </button>
      </div>
    </div>

    <!-- 顶部轻量概览条 -->
    <div v-if="auth.isStaff && !filters.status" class="summary-strip">
      <div class="summary-item card">
        <span class="s-label">当前页工单</span>
        <strong class="s-val">{{ total }}</strong>
      </div>
      <div class="summary-item card">
        <span class="s-label">待受理</span>
        <strong class="s-val warn">{{ pendingCount }}</strong>
      </div>
      <div class="summary-item card">
        <span class="s-label">处理中</span>
        <strong class="s-val accent">{{ activeCount }}</strong>
      </div>
      <div class="summary-item card">
        <span class="s-label">审批中</span>
        <strong class="s-val danger">{{ approvalCount }}</strong>
      </div>
    </div>

    <!-- 筛选工具栏 -->
    <div class="card filter-bar">
      <div class="tabs">
        <button
          v-for="tab in statusTabs"
          :key="tab.key"
          class="tab-btn"
          :class="{ active: filters.status === tab.key }"
          @click="
            () => {
              filters.status = tab.key
              filters.pageNum = 1
              fetchTickets()
            }
          "
        >
          {{ tab.label }}
        </button>
      </div>

      <div class="filter-controls">
        <div class="search-wrap">
          <Search :size="14" class="search-icon" />
          <input
            v-model="filters.keyword"
            class="input search-input"
            placeholder="搜索工单编号或标题..."
            @keyup.enter="fetchTickets"
          />
        </div>

        <select v-model="filters.priority" class="select filter-select" @change="fetchTickets">
          <option value="">全部紧急度</option>
          <option value="P0">P0 紧急</option>
          <option value="P1">P1 高优</option>
          <option value="P2">P2 普通</option>
          <option value="P3">P3 低优</option>
        </select>

        <select v-model="filters.skillGroupId" class="select filter-select" @change="fetchTickets">
          <option value="">全部处理组</option>
          <option v-for="g in skillGroups" :key="g.id" :value="g.id">
            {{ g.groupName }}
          </option>
        </select>

        <label v-if="auth.isStaff" class="checkbox-pill">
          <input v-model="filters.mineOnly" type="checkbox" @change="fetchTickets" />
          <span>仅看我负责</span>
        </label>
      </div>
    </div>

    <!-- 工单列表 -->
    <div class="card table-card">
      <div class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>工单信息</th>
              <th>紧急度</th>
              <th>状态</th>
              <th>客户 / 负责组</th>
              <th>负责人</th>
              <th>响应时效</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="!loading && tickets.length === 0">
              <td colspan="7" class="empty-cell">暂无符合条件的工单</td>
            </tr>
            <tr v-for="row in tickets" :key="row.id" class="ticket-row">
              <td>
                <div class="ticket-main" @click="router.push(`/tickets/${row.id}`)">
                  <div class="ticket-title">{{ row.title }}</div>
                  <div class="ticket-sub">
                    <span class="mono">{{ row.ticketNo }}</span>
                    <span>·</span>
                    <span>{{ formatDateTime(row.createTime) }}</span>
                    <span v-if="row.slaEscalated" class="badge badge-danger">
                      <AlertCircle :size="11" />
                      已超时升级
                    </span>
                  </div>
                </div>
              </td>
              <td>
                <span class="badge" :class="priorityBadgeClass(row.priority)">
                  {{ PRIORITY_LABELS[row.priority] || row.priority }}
                </span>
              </td>
              <td>
                <span class="badge" :class="statusBadgeClass(row.status)">
                  {{ STATUS_LABELS[row.status] || row.status }}
                </span>
              </td>
              <td>
                <div class="meta-stack">
                  <span class="meta-main">{{ row.creatorName || '企业客户' }}</span>
                  <span class="meta-sub">{{ row.skillGroupName || '自动分配中' }}</span>
                </div>
              </td>
              <td>
                <div v-if="row.assigneeName" class="owner-cell">
                  <span class="avatar sm-avatar" :style="{ background: avatarColor(row.assigneeName) }">
                    {{ avatarInitial(row.assigneeName) }}
                  </span>
                  <span>{{ row.assigneeName }}</span>
                </div>
                <span v-else class="unassigned">待接单</span>
              </td>
              <td>
                <span
                  class="sla-pill"
                  :class="
                    `sla-${
                      formatSlaCountdown(
                        row.slaResolveDue,
                        nowMs,
                        row.status === 'RESOLVED' || row.status === 'CLOSED',
                      ).tone
                    }`
                  "
                >
                  <Clock :size="12" />
                  {{
                    formatSlaCountdown(
                      row.slaResolveDue,
                      nowMs,
                      row.status === 'RESOLVED' || row.status === 'CLOSED',
                    ).text
                  }}
                </span>
              </td>
              <td class="col-actions">
                <div class="row-actions">
                  <button
                    v-if="auth.isStaff && row.status === 'PENDING_CLAIM'"
                    class="btn btn-primary btn-sm"
                    :disabled="claimingId === row.id"
                    @click="handleClaim(row)"
                  >
                    <UserCheck :size="13" />
                    <span>{{ claimingId === row.id ? '受理中...' : '受理' }}</span>
                  </button>
                  <button class="btn btn-sm" @click="router.push(`/tickets/${row.id}`)">查看</button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <div class="table-footer">
        <span class="meta-sub">共 {{ total }} 条工单</span>
        <div class="pager">
          <button
            class="btn btn-sm"
            :disabled="filters.pageNum <= 1"
            @click="
              () => {
                filters.pageNum--
                fetchTickets()
              }
            "
          >
            上一页
          </button>
          <button
            class="btn btn-sm"
            :disabled="filters.pageNum * filters.pageSize >= total"
            @click="
              () => {
                filters.pageNum++
                fetchTickets()
              }
            "
          >
            下一页
          </button>
        </div>
      </div>
    </div>

    <!-- 新建工单弹窗 -->
    <Teleport to="body">
      <div v-if="showCreateModal" class="modal-backdrop" @click.self="showCreateModal = false">
        <div class="modal-panel">
        <div class="modal-head">
          <h3>提交新工单</h3>
          <button class="btn btn-ghost btn-sm" @click="showCreateModal = false">关闭</button>
        </div>
        <form class="modal-form" @submit.prevent="submitCreate">
          <label class="field">
            <span>问题标题 *</span>
            <input
              v-model="createForm.title"
              class="input"
              placeholder="简要概括遇到的问题，例如：支付异步回调超时导致订单状态未更新"
              required
            />
          </label>
          <div class="field-row">
            <label class="field">
              <span>紧急程度</span>
              <select v-model="createForm.priority" class="select">
                <option value="P0">P0 紧急（业务中断）</option>
                <option value="P1">P1 高优（核心功能受影响）</option>
                <option value="P2">P2 普通（一般问题）</option>
                <option value="P3">P3 低优（使用咨询）</option>
              </select>
            </label>
            <label class="field">
              <span>处理组（选填）</span>
              <select v-model="createForm.skillGroupId" class="select">
                <option value="">由系统自动分配</option>
                <option v-for="g in skillGroups" :key="g.id" :value="g.id">
                  {{ g.groupName }}
                </option>
              </select>
            </label>
          </div>
          <label class="field">
            <span>问题描述 *</span>
            <textarea
              v-model="createForm.description"
              class="textarea"
              placeholder="请描述出现时间、影响范围及复现步骤..."
              required
            />
          </label>
          <label class="field">
            <span>报错信息或日志（选填）</span>
            <textarea
              v-model="createForm.errorLog"
              class="textarea mono"
              placeholder="如有具体报错码或日志片段，可粘贴在此处加速定位"
            />
          </label>
          <div class="modal-actions">
            <button type="button" class="btn" @click="showCreateModal = false">取消</button>
            <button type="submit" class="btn btn-primary" :disabled="creating">
              {{ creating ? '提交中...' : '提交工单' }}
            </button>
          </div>
        </form>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.summary-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}

.summary-item {
  padding: 13px 16px;
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.s-label {
  font-size: 12.5px;
  color: var(--ink-secondary);
}

.s-val {
  font-size: 22px;
  font-weight: 700;
}

.s-val.warn {
  color: var(--signal-warn);
}

.s-val.accent {
  color: var(--accent-primary);
}

.s-val.danger {
  color: var(--signal-danger);
}

.filter-bar {
  padding: 12px 16px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.tab-btn {
  padding: 6px 12px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.tab-btn:hover {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

.tab-btn.active {
  background: var(--accent-primary-soft);
  color: var(--accent-primary);
  font-weight: 600;
}

.filter-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.search-wrap {
  position: relative;
  width: 210px;
}

.search-icon {
  position: absolute;
  left: 10px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--ink-muted);
}

.search-input {
  padding-left: 30px;
}

.filter-select {
  width: auto;
  min-width: 132px;
}

.checkbox-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border: 1px solid var(--border-strong);
  border-radius: var(--radius-sm);
  font-size: 12.5px;
  color: var(--ink-secondary);
  cursor: pointer;
  white-space: nowrap;
}

.table-card {
  overflow: hidden;
}

.table-wrap {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
}

.data-table th {
  text-align: left;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-secondary);
  padding: 11px 16px;
  border-bottom: 1px solid var(--border-hairline);
  background: var(--bg-canvas);
}

.data-table td {
  padding: 13px 16px;
  border-bottom: 1px solid var(--border-hairline);
  vertical-align: middle;
}

.ticket-row:hover {
  background: var(--bg-hover);
}

.ticket-main {
  cursor: pointer;
}

.ticket-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--ink-primary);
  margin-bottom: 3px;
}

.ticket-main:hover .ticket-title {
  color: var(--accent-primary);
}

.ticket-sub {
  font-size: 12px;
  color: var(--ink-muted);
  display: flex;
  align-items: center;
  gap: 6px;
}

.meta-stack {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.meta-main {
  font-size: 13px;
  font-weight: 500;
}

.meta-sub {
  font-size: 12px;
  color: var(--ink-muted);
}

.owner-cell {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
}

.sm-avatar {
  width: 22px;
  height: 22px;
  font-size: 11px;
}

.unassigned {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.sla-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 500;
  padding: 3px 9px;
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

.col-actions {
  text-align: right;
  white-space: nowrap;
}

.row-actions {
  display: inline-flex;
  gap: 6px;
}

.empty-cell {
  text-align: center;
  padding: 46px 16px !important;
  color: var(--ink-muted);
}

.table-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  background: var(--bg-canvas);
}

.pager {
  display: flex;
  gap: 6px;
}

.modal-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.modal-head h3 {
  margin: 0;
  font-size: 17px;
}

.modal-form {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.field-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
}

.modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}

@media (max-width: 960px) {
  .summary-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
