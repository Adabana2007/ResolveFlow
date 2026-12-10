<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Check, CheckSquare, ExternalLink, RefreshCw, X } from 'lucide-vue-next'
import { decideApprovalApi, listApprovalsApi } from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type { ApprovalTicketVO } from '@/types/api'
import { avatarColor, avatarInitial, formatActionType, formatDateTime } from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const loading = ref(false)
const statusFilter = ref('PENDING')
const approvals = ref<ApprovalTicketVO[]>([])
const comments = reactive<Record<number, string>>({})
const actingId = ref<number | null>(null)

interface ParsedDetail {
  reason?: string
  targetPriority?: string
  affectedOrders?: number
  amount?: number | string
  extra: Array<{ key: string; value: string }>
}

function parsePayload(raw: string): ParsedDetail {
  try {
    const obj = JSON.parse(raw) as Record<string, unknown>
    const extra: Array<{ key: string; value: string }> = []
    for (const [k, v] of Object.entries(obj)) {
      if (['reason', 'targetPriority', 'affectedOrders', 'amount'].includes(k)) continue
      extra.push({ key: k, value: String(v) })
    }
    return {
      reason: obj.reason ? String(obj.reason) : undefined,
      targetPriority: obj.targetPriority ? String(obj.targetPriority) : undefined,
      affectedOrders: typeof obj.affectedOrders === 'number' ? obj.affectedOrders : undefined,
      amount: obj.amount != null ? String(obj.amount) : undefined,
      extra,
    }
  } catch {
    return { reason: raw, extra: [] }
  }
}

async function fetchApprovals() {
  loading.value = true
  try {
    approvals.value = await listApprovalsApi(statusFilter.value || undefined)
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载审批列表失败', 'danger')
  } finally {
    loading.value = false
  }
}

async function handleDecide(item: ApprovalTicketVO, decision: 'APPROVED' | 'REJECTED') {
  actingId.value = item.id
  try {
    await decideApprovalApi(item.id, {
      decision,
      decisionComment:
        comments[item.id]?.trim() || (decision === 'APPROVED' ? '核实情况属实，同意执行' : '暂不符合升级/补偿条件，已驳回'),
    })
    toast.push(
      decision === 'APPROVED' ? '已同意该申请，系统正在自动推进工单处理' : '已驳回该审批申请',
      'ok',
    )
    await fetchApprovals()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '审批失败', 'danger')
    await fetchApprovals()
  } finally {
    actingId.value = null
  }
}

onMounted(fetchApprovals)
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">审批中心</h1>
        <p class="page-subtitle">处理事故升级、客户赔付等敏感服务操作审批，保障流程合规与可追溯。</p>
      </div>
      <div class="header-actions">
        <select v-model="statusFilter" class="select" style="width: 140px" @change="fetchApprovals">
          <option value="PENDING">待我审批</option>
          <option value="APPROVED">已同意</option>
          <option value="REJECTED">已驳回</option>
          <option value="">全部记录</option>
        </select>
        <button class="btn" :disabled="loading" @click="fetchApprovals">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
      </div>
    </div>

    <div v-if="!loading && approvals.length === 0" class="card empty-box">
      <CheckSquare :size="20" />
      <span>当前没有待处理的审批事项</span>
    </div>

    <div v-else class="approval-list">
      <article v-for="item in approvals" :key="item.id" class="card approval-card">
        <div class="card-top">
          <div class="top-left">
            <span class="badge badge-danger">{{ formatActionType(item.actionType) }}</span>
            <span
              class="badge"
              :class="
                item.status === 'PENDING'
                  ? 'badge-warn'
                  : item.status === 'APPROVED'
                    ? 'badge-ok'
                    : 'badge-neutral'
              "
            >
              {{ item.status === 'PENDING' ? '待审批' : item.status === 'APPROVED' ? '已同意' : '已驳回' }}
            </span>
          </div>
          <button class="btn btn-ghost btn-sm" @click="router.push(`/tickets/${item.ticketId}`)">
            <span>查看关联工单 {{ item.ticketNo || `#${item.ticketId}` }}</span>
            <ExternalLink :size="13" />
          </button>
        </div>

        <h3 class="ticket-title">{{ item.ticketTitle || `关联工单 #${item.ticketId}` }}</h3>

        <div class="meta-row">
          <div class="person">
            <span class="avatar sm" :style="{ background: avatarColor(item.requesterName) }">
              {{ avatarInitial(item.requesterName) }}
            </span>
            <span>申请人：<strong>{{ item.requesterName || '一线客服' }}</strong></span>
          </div>
          <span class="time-text">提交时间：{{ formatDateTime(item.createTime) }}</span>
        </div>

        <div class="detail-box">
          <div v-if="parsePayload(item.actionPayload).reason" class="kv">
            <span class="k">申请事由</span>
            <span class="v">{{ parsePayload(item.actionPayload).reason }}</span>
          </div>
          <div v-if="parsePayload(item.actionPayload).targetPriority" class="kv">
            <span class="k">目标级别</span>
            <span class="v"><span class="badge badge-p0">{{ parsePayload(item.actionPayload).targetPriority }}</span></span>
          </div>
          <div v-if="parsePayload(item.actionPayload).affectedOrders != null" class="kv">
            <span class="k">影响范围</span>
            <span class="v">涉及 {{ parsePayload(item.actionPayload).affectedOrders }} 笔订单</span>
          </div>
          <div v-if="parsePayload(item.actionPayload).amount" class="kv">
            <span class="k">涉及金额</span>
            <span class="v">¥ {{ parsePayload(item.actionPayload).amount }}</span>
          </div>
        </div>

        <div v-if="item.status === 'PENDING'" class="action-area">
          <template v-if="auth.canApproveAndPublish">
            <input
              v-model="comments[item.id]"
              class="input"
              placeholder="填写审批备注（选填）..."
            />
            <div class="btn-row">
              <button
                class="btn btn-ok"
                :disabled="actingId === item.id"
                @click="handleDecide(item, 'APPROVED')"
              >
                <Check :size="14" />
                <span>同意并执行</span>
              </button>
              <button
                class="btn btn-danger"
                :disabled="actingId === item.id"
                @click="handleDecide(item, 'REJECTED')"
              >
                <X :size="14" />
                <span>驳回</span>
              </button>
            </div>
          </template>
          <div v-else class="perm-note">当前账号为一线客服，需由二线专家或团队管理员进行审批。</div>
        </div>

        <div v-else class="decided-bar">
          <span>
            审批人：<strong>{{ item.approverName || '专家' }}</strong> · 意见：{{ item.decisionComment || '无' }}
          </span>
          <span class="time-text">{{ formatDateTime(item.decidedTime) }}</span>
        </div>
      </article>
    </div>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.approval-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.approval-card {
  padding: 20px 22px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.top-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ticket-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
}

.meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.person {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.sm {
  width: 22px;
  height: 22px;
  font-size: 11px;
}

.time-text {
  font-size: 12px;
  color: var(--ink-muted);
}

.detail-box {
  background: var(--bg-canvas);
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-sm);
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.kv {
  display: flex;
  align-items: baseline;
  gap: 12px;
  font-size: 13px;
}

.k {
  width: 72px;
  color: var(--ink-muted);
  flex-shrink: 0;
}

.v {
  color: var(--ink-primary);
  font-weight: 500;
}

.action-area {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--border-hairline);
}

.btn-row {
  display: flex;
  gap: 8px;
}

.perm-note {
  font-size: 12.5px;
  color: var(--signal-warn);
  background: var(--signal-warn-soft);
  padding: 9px 12px;
  border-radius: var(--radius-sm);
}

.decided-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12.5px;
  color: var(--ink-secondary);
  padding-top: 10px;
  border-top: 1px solid var(--border-hairline);
}

.empty-box {
  padding: 56px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--ink-muted);
}
</style>
