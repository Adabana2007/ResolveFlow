<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  Activity,
  BookOpen,
  CheckCircle2,
  ExternalLink,
  RefreshCw,
  Sparkles,
  Star,
} from 'lucide-vue-next'
import { getDashboardOverviewApi } from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useToastStore } from '@/stores/auth'
import type { DashboardOverviewVO } from '@/types/api'
import { formatDateTime, PRIORITY_LABELS, SCENE_LABELS } from '@/utils/format'

const toast = useToastStore()
const loading = ref(false)
const overview = ref<DashboardOverviewVO | null>(null)

const quotaPercent = computed(() => {
  if (!overview.value || overview.value.dailyTokenQuota <= 0) return 0
  return Math.min(100, Math.round((overview.value.todayTokensUsed / overview.value.dailyTokenQuota) * 100))
})

const maxSceneCalls = computed(() => {
  if (!overview.value?.aiSceneBreakdown.length) return 1
  return Math.max(1, ...overview.value.aiSceneBreakdown.map((s) => s.callCount))
})

async function fetchOverview() {
  loading.value = true
  try {
    overview.value = await getDashboardOverviewApi()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载服务效能数据失败', 'danger')
  } finally {
    loading.value = false
  }
}

onMounted(fetchOverview)
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">服务效能</h1>
        <p class="page-subtitle">实时掌握团队工单 SLA 达标情况、知识沉淀进展与智能助手服务质量。</p>
      </div>
      <div class="header-actions">
        <a
          v-if="overview"
          :href="overview.langfuseBaseUrl"
          target="_blank"
          rel="noopener noreferrer"
          class="btn"
        >
          <ExternalLink :size="14" />
          <span>诊断链路监控</span>
        </a>
        <button class="btn" :disabled="loading" @click="fetchOverview">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
      </div>
    </div>

    <div v-if="overview" class="kpi-grid">
      <div class="card kpi-card">
        <div class="kpi-head">
          <CheckCircle2 :size="15" class="icon-ok" />
          <span>SLA 按时履约率</span>
        </div>
        <div class="kpi-val">{{ Number(overview.slaComplianceRate).toFixed(1) }}%</div>
        <div class="kpi-sub">
          总计 {{ overview.totalTickets }} 单 · 进行中 {{ overview.openTickets }} 单 · 超时升级 {{ overview.slaEscalatedTickets }} 单
        </div>
      </div>

      <div class="card kpi-card">
        <div class="kpi-head">
          <BookOpen :size="15" class="icon-accent" />
          <span>知识沉淀与待办</span>
        </div>
        <div class="kpi-val">{{ overview.activeKbArticles }} <span class="unit">篇手册</span></div>
        <div class="kpi-sub">
          待审经验 {{ overview.pendingKbDrafts }} 篇 · 待批审批 {{ overview.pendingApprovals }} 项
        </div>
      </div>

      <div class="card kpi-card">
        <div class="kpi-head">
          <Sparkles :size="15" class="icon-accent" />
          <span>智能助手服务质量</span>
        </div>
        <div class="kpi-val">{{ Number(overview.aiSuccessRate).toFixed(1) }}%</div>
        <div class="kpi-sub">
          累计辅助 {{ overview.totalAiCalls }} 次 · 平均响应 {{ (overview.avgLatencyMs / 1000).toFixed(2) }} 秒
        </div>
      </div>

      <div class="card kpi-card">
        <div class="kpi-head">
          <Star :size="15" class="icon-warn" />
          <span>客户满意度</span>
        </div>
        <div class="kpi-val">
          <template v-if="overview.avgSatisfactionScore != null && overview.ratedTicketCount > 0">
            {{ Number(overview.avgSatisfactionScore).toFixed(1) }}
            <span class="unit">/ 5.0</span>
          </template>
          <template v-else>
            <span class="unit" style="font-size: 18px">暂无评价</span>
          </template>
        </div>
        <div class="kpi-sub">
          已收到 {{ overview.ratedTicketCount }} 条客户结单评分
        </div>
      </div>

      <div class="card kpi-card">
        <div class="kpi-head">
          <Activity :size="15" class="icon-warn" />
          <span>今日智能服务额度</span>
        </div>
        <div class="kpi-val">
          {{ quotaPercent }}%
          <span class="unit">已使用</span>
        </div>
        <div class="bar-track">
          <div class="bar-fill" :style="{ width: `${Math.max(2, quotaPercent)}%` }" />
        </div>
        <div class="kpi-sub">
          今日消耗 {{ overview.todayTokensUsed.toLocaleString() }} / {{ overview.dailyTokenQuota.toLocaleString() }}
        </div>
      </div>
    </div>

    <div v-if="overview" class="mid-grid">
      <!-- 业务场景分布 -->
      <section class="card panel">
        <h3 class="panel-title">智能助手业务场景分布</h3>
        <div v-if="overview.aiSceneBreakdown.length === 0" class="muted-empty">暂无统计数据</div>
        <div v-else class="scene-list">
          <div v-for="s in overview.aiSceneBreakdown" :key="s.scene" class="scene-item">
            <div class="scene-row">
              <span class="scene-name">{{ SCENE_LABELS[s.scene] || s.scene }}</span>
              <span class="scene-meta">
                {{ s.callCount }} 次 · 平均 {{ s.avgLatencyMs }} ms
              </span>
            </div>
            <div class="bar-track">
              <div
                class="bar-fill"
                :style="{ width: `${Math.max(8, Math.round((s.callCount / maxSceneCalls) * 100))}%` }"
              />
            </div>
          </div>
        </div>

        <div class="priority-block">
          <div class="sub-head">工单紧急程度分布</div>
          <div class="prio-chips">
            <span v-for="(cnt, prio) in overview.ticketsByPriority" :key="prio" class="prio-chip">
              {{ PRIORITY_LABELS[prio] || prio }}：<strong>{{ cnt }}</strong> 单
            </span>
          </div>
        </div>
      </section>

      <!-- 最近辅助记录 -->
      <section class="card panel">
        <h3 class="panel-title">近期智能助手服务记录</h3>
        <div class="table-wrap">
          <table class="mini-table">
            <thead>
              <tr>
                <th>服务环节</th>
                <th>响应耗时</th>
                <th>状态</th>
                <th>时间</th>
                <th style="text-align: right">追踪</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="overview.recentAiCalls.length === 0">
                <td colspan="5" class="muted-empty">暂无服务记录</td>
              </tr>
              <tr v-for="c in overview.recentAiCalls" :key="c.id">
                <td style="font-weight: 500">{{ SCENE_LABELS[c.scene] || c.scene }}</td>
                <td class="muted-cell">{{ c.latencyMs }} ms</td>
                <td>
                  <span
                    class="badge"
                    :class="c.status === 'SUCCESS' ? 'badge-ok' : c.status === 'DEGRADED' ? 'badge-warn' : 'badge-danger'"
                  >
                    {{ c.status === 'SUCCESS' ? '正常' : c.status === 'DEGRADED' ? '已降级' : '异常' }}
                  </span>
                </td>
                <td class="muted-cell">{{ formatDateTime(c.createTime) }}</td>
                <td style="text-align: right">
                  <a
                    :href="c.langfuseTraceUrl"
                    target="_blank"
                    rel="noopener noreferrer"
                    class="trace-link"
                  >
                    <span>链路详情</span>
                    <ExternalLink :size="11" />
                  </a>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}

.kpi-card {
  padding: 18px 20px;
}

.kpi-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--ink-secondary);
  font-weight: 500;
  margin-bottom: 10px;
}

.icon-ok {
  color: var(--signal-ok);
}

.icon-accent {
  color: var(--accent-primary);
}

.icon-warn {
  color: var(--signal-warn);
}

.kpi-val {
  font-size: 26px;
  font-weight: 700;
  letter-spacing: -0.02em;
}

.unit {
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-muted);
}

.kpi-sub {
  margin-top: 8px;
  font-size: 12px;
  color: var(--ink-muted);
}

.bar-track {
  height: 7px;
  border-radius: 999px;
  background: var(--bg-subtle);
  overflow: hidden;
  margin-top: 8px;
}

.bar-fill {
  height: 100%;
  border-radius: 999px;
  background: var(--accent-primary);
}

.mid-grid {
  display: grid;
  grid-template-columns: 0.9fr 1.1fr;
  gap: 16px;
}

.panel {
  padding: 20px 22px;
}

.panel-title {
  margin: 0 0 16px;
  font-size: 15px;
  font-weight: 700;
}

.scene-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.scene-row {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  margin-bottom: 6px;
}

.scene-name {
  font-weight: 600;
}

.scene-meta {
  font-size: 12px;
  color: var(--ink-secondary);
}

.priority-block {
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px solid var(--border-hairline);
}

.sub-head {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 10px;
}

.prio-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.prio-chip {
  font-size: 12.5px;
  padding: 5px 10px;
  border-radius: 6px;
  background: var(--bg-canvas);
  border: 1px solid var(--border-hairline);
}

.table-wrap {
  overflow-x: auto;
}

.mini-table {
  width: 100%;
  border-collapse: collapse;
}

.mini-table th {
  text-align: left;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-secondary);
  padding: 9px 10px;
  border-bottom: 1px solid var(--border-hairline);
  background: var(--bg-canvas);
}

.mini-table td {
  padding: 10px;
  border-bottom: 1px solid var(--border-hairline);
  font-size: 13px;
}

.muted-cell {
  color: var(--ink-secondary);
  font-size: 12.5px;
}

.trace-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--accent-primary);
  text-decoration: none;
  font-size: 12px;
  font-weight: 500;
}

.trace-link:hover {
  text-decoration: underline;
}

.muted-empty {
  text-align: center;
  padding: 30px;
  color: var(--ink-muted);
}

@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .mid-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 680px) {
  .kpi-grid {
    grid-template-columns: 1fr;
  }
}
</style>
