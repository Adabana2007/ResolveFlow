<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  Check,
  ExternalLink,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  X,
} from 'lucide-vue-next'
import { listKbDraftsApi, listSkillGroupsApi, reviewKbDraftApi } from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type { KbDraftVO, SkillGroupVO } from '@/types/api'
import { computeLineDiff, formatDateTime } from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const loading = ref(false)
const statusFilter = ref('PENDING')
const drafts = ref<KbDraftVO[]>([])
const skillGroups = ref<SkillGroupVO[]>([])
const selected = ref<KbDraftVO | null>(null)
const submitting = ref(false)

const form = reactive({
  titleOverride: '',
  visibilityScope: 'GROUP' as 'PUBLIC' | 'GROUP' | 'EXPERT',
  selectedGroupCodes: [] as string[],
  reviewComment: '',
})

const diffResult = computed(() => {
  if (!selected.value) return { left: [], right: [] }
  return computeLineDiff(
    selected.value.matchedArticleContentMd || '（全新排障经验，知识库中暂无历史文档）',
    selected.value.renderedMarkdown || '',
  )
})

function similarityLabel(draft: KbDraftVO): string {
  const pct = draft.similarityScore != null ? Math.round(Number(draft.similarityScore) * 100) : null
  if (draft.dedupAction === 'NEW') return '全新排查经验 · 建议新增文档'
  if (draft.dedupAction === 'UPDATE') {
    return pct ? `与现有手册相似度 ${pct}% · 建议合并更新` : '与现有手册高度相关 · 建议合并更新'
  }
  return pct ? `与现有手册高度重复 (${pct}%) · 请确认是否跳过` : '疑似重复文档'
}

function selectDraft(d: KbDraftVO) {
  selected.value = d
  form.titleOverride = d.title
  form.reviewComment = ''
  try {
    const parsed = JSON.parse(d.structuredSop) as { suggestedAclTags?: string[] }
    const tags = parsed.suggestedAclTags || ['PUBLIC']
    if (tags.includes('EXPERT')) {
      form.visibilityScope = 'EXPERT'
      form.selectedGroupCodes = []
    } else if (tags.some((t) => t.startsWith('GROUP:'))) {
      form.visibilityScope = 'GROUP'
      form.selectedGroupCodes = tags
        .filter((t) => t.startsWith('GROUP:'))
        .map((t) => t.replace('GROUP:', ''))
    } else {
      form.visibilityScope = 'PUBLIC'
      form.selectedGroupCodes = []
    }
  } catch {
    form.visibilityScope = 'PUBLIC'
    form.selectedGroupCodes = []
  }
}

function buildAclTags(): string[] {
  if (form.visibilityScope === 'PUBLIC') return ['PUBLIC']
  if (form.visibilityScope === 'EXPERT') return ['EXPERT']
  if (form.selectedGroupCodes.length === 0 && skillGroups.value.length > 0) {
    return [`GROUP:${skillGroups.value[0].groupCode}`]
  }
  return form.selectedGroupCodes.map((code) => `GROUP:${code}`)
}

async function fetchDrafts() {
  loading.value = true
  try {
    drafts.value = await listKbDraftsApi(statusFilter.value || undefined)
    if (drafts.value.length > 0) {
      const keep = drafts.value.find((d) => d.id === selected.value?.id)
      selectDraft(keep || drafts.value[0])
    } else {
      selected.value = null
    }
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载待审经验失败', 'danger')
  } finally {
    loading.value = false
  }
}

async function handleReview(action: 'PUBLISH' | 'REJECT') {
  if (!selected.value) return
  submitting.value = true
  try {
    await reviewKbDraftApi(selected.value.id, {
      action,
      titleOverride: form.titleOverride.trim() || undefined,
      visibilityScope: form.visibilityScope,
      aclTags: buildAclTags(),
      reviewComment:
        form.reviewComment.trim() ||
        (action === 'PUBLISH' ? '已核对脱敏与排障步骤，发布至团队知识库' : '暂不需要沉淀，已忽略'),
    })
    toast.push(
      action === 'PUBLISH' ? '已发布到团队知识库，后续工单可立即引用该方案' : '已忽略该草稿',
      'ok',
    )
    await fetchDrafts()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '操作失败', 'danger')
    await fetchDrafts()
  } finally {
    submitting.value = false
  }
}

onMounted(async () => {
  try {
    skillGroups.value = await listSkillGroupsApi()
  } catch {
    // 忽略分组加载失败
  }
  await fetchDrafts()
})
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">知识沉淀</h1>
        <p class="page-subtitle">工单关闭后自动去除客户隐私并提炼排障经验，经专家复核后一键沉淀为团队知识库。</p>
      </div>
      <div class="header-actions">
        <select v-model="statusFilter" class="select" style="width: 140px" @change="fetchDrafts">
          <option value="PENDING">待审核</option>
          <option value="PUBLISHED">已发布</option>
          <option value="REJECTED">已忽略</option>
          <option value="">全部记录</option>
        </select>
        <button class="btn" :disabled="loading" @click="fetchDrafts">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
      </div>
    </div>

    <div class="draft-layout">
      <aside class="card list-panel">
        <div class="list-head">待审核经验（{{ drafts.length }}）</div>
        <div v-if="!loading && drafts.length === 0" class="empty-small">暂无待审核的排查经验</div>
        <button
          v-for="d in drafts"
          :key="d.id"
          type="button"
          class="draft-row"
          :class="{ active: selected?.id === d.id }"
          @click="selectDraft(d)"
        >
          <div class="row-top">
            <span
              class="badge"
              :class="
                d.dedupAction === 'NEW'
                  ? 'badge-ok'
                  : d.dedupAction === 'UPDATE'
                    ? 'badge-warn'
                    : 'badge-neutral'
              "
            >
              {{ d.dedupAction === 'NEW' ? '建议新增' : d.dedupAction === 'UPDATE' ? '建议更新' : '疑似重复' }}
            </span>
            <span class="row-time">{{ formatDateTime(d.createTime) }}</span>
          </div>
          <div class="row-title">{{ d.title }}</div>
          <div class="row-sub">来源：{{ d.sourceTicketNo || `工单 #${d.sourceTicketId}` }}</div>
        </button>
      </aside>

      <section v-if="selected" class="card detail-panel">
        <div class="detail-head">
          <div>
            <div class="tip-row">
              <span class="badge badge-ok">
                <ShieldCheck :size="12" />
                已完成客户隐私脱敏
              </span>
              <span class="badge badge-info">{{ similarityLabel(selected) }}</span>
            </div>
            <h2 class="draft-title">{{ selected.title }}</h2>
          </div>
          <button class="btn btn-sm" @click="router.push(`/tickets/${selected.sourceTicketId}`)">
            <span>来源工单 {{ selected.sourceTicketNo || `#${selected.sourceTicketId}` }}</span>
            <ExternalLink :size="12" />
          </button>
        </div>

        <!-- 清爽浅色左右内容对比 -->
        <div class="diff-grid">
          <div class="diff-col">
            <div class="diff-col-head">
              当前知识库版本 · {{ selected.matchedArticleTitle || '无历史文档' }}
            </div>
            <div class="diff-body">
              <div
                v-for="(line, i) in diffResult.left"
                :key="`l-${i}`"
                class="diff-line"
                :class="`line-${line.type}`"
              >
                <span class="mark">{{ line.type === 'remove' ? '−' : '' }}</span>
                <span>{{ line.text || ' ' }}</span>
              </div>
            </div>
          </div>

          <div class="diff-col">
            <div class="diff-col-head new-head">
              <Sparkles :size="13" />
              <span>本次结单提炼的新版本</span>
            </div>
            <div class="diff-body">
              <div
                v-for="(line, i) in diffResult.right"
                :key="`r-${i}`"
                class="diff-line"
                :class="`line-${line.type}`"
              >
                <span class="mark">{{ line.type === 'add' ? '+' : '' }}</span>
                <span>{{ line.text || ' ' }}</span>
              </div>
            </div>
          </div>
        </div>

        <!-- 审核发布区 -->
        <div v-if="selected.reviewStatus === 'PENDING'" class="publish-box">
          <template v-if="auth.canApproveAndPublish">
            <div class="pub-grid">
              <label class="field">
                <span>文档标题</span>
                <input v-model="form.titleOverride" class="input" />
              </label>
              <label class="field">
                <span>知识可见范围</span>
                <select v-model="form.visibilityScope" class="select">
                  <option value="PUBLIC">全员可见</option>
                  <option value="GROUP">仅指定业务组可见</option>
                  <option value="EXPERT">仅二线专家与管理员可见</option>
                </select>
              </label>
            </div>

            <div v-if="form.visibilityScope === 'GROUP'" class="group-picker">
              <span class="picker-label">选择可查看此手册的业务组：</span>
              <label v-for="g in skillGroups" :key="g.id" class="group-check">
                <input v-model="form.selectedGroupCodes" type="checkbox" :value="g.groupCode" />
                <span>{{ g.groupName }}</span>
              </label>
            </div>

            <div class="pub-actions">
              <input v-model="form.reviewComment" class="input" placeholder="审核备注（选填）..." />
              <button class="btn btn-ok" :disabled="submitting" @click="handleReview('PUBLISH')">
                <Check :size="14" />
                <span>{{ selected.dedupAction === 'UPDATE' ? '合并更新到知识库' : '发布为新知识文档' }}</span>
              </button>
              <button class="btn" :disabled="submitting" @click="handleReview('REJECT')">
                <X :size="14" />
                <span>忽略</span>
              </button>
            </div>
          </template>
          <div v-else class="perm-note">仅二线专家或团队管理员可将排障经验发布到正式知识库。</div>
        </div>

        <div v-else class="reviewed-foot">
          审核人：<strong>{{ selected.reviewerName || '专家' }}</strong> ·
          {{ selected.reviewStatus === 'PUBLISHED' ? '已发布' : '已忽略' }} ·
          {{ selected.reviewComment || '无备注' }}
        </div>
      </section>

      <div v-else class="card empty-main">选择左侧待审经验查看内容变更对比</div>
    </div>
  </div>
</template>

<style scoped>
.header-actions {
  display: flex;
  gap: 8px;
}

.draft-layout {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.list-panel {
  overflow: hidden;
}

.list-head {
  padding: 12px 15px;
  font-size: 13px;
  font-weight: 600;
  background: var(--bg-canvas);
  border-bottom: 1px solid var(--border-hairline);
}

.draft-row {
  width: 100%;
  text-align: left;
  padding: 13px 15px;
  border: none;
  border-bottom: 1px solid var(--border-hairline);
  background: var(--bg-surface);
  cursor: pointer;
}

.draft-row:hover {
  background: var(--bg-hover);
}

.draft-row.active {
  background: var(--accent-primary-soft);
  border-left: 3px solid var(--accent-primary);
}

.row-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.row-time {
  font-size: 11px;
  color: var(--ink-muted);
}

.row-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--ink-primary);
  margin-bottom: 4px;
}

.row-sub {
  font-size: 12px;
  color: var(--ink-muted);
}

.detail-panel {
  padding: 20px 22px;
}

.detail-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.tip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin-bottom: 8px;
}

.draft-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
}

.diff-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin-bottom: 18px;
}

.diff-col {
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-sm);
  overflow: hidden;
  background: var(--bg-surface);
}

.diff-col-head {
  padding: 9px 12px;
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-secondary);
  background: var(--bg-canvas);
  border-bottom: 1px solid var(--border-hairline);
  display: flex;
  align-items: center;
  gap: 5px;
}

.new-head {
  background: var(--signal-ok-soft);
  color: var(--signal-ok);
}

.diff-body {
  padding: 10px 0;
  max-height: 360px;
  overflow: auto;
  font-size: 13px;
  line-height: 1.65;
}

.diff-line {
  display: flex;
  padding: 1px 12px;
  white-space: pre-wrap;
  word-break: break-word;
}

.line-remove {
  background: #fef2f2;
  color: #991b1b;
}

.line-add {
  background: #ecfdf5;
  color: #065f46;
}

.mark {
  width: 16px;
  flex-shrink: 0;
  font-weight: 700;
  opacity: 0.7;
}

.publish-box {
  border-top: 1px solid var(--border-hairline);
  padding-top: 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pub-grid {
  display: grid;
  grid-template-columns: 1.3fr 0.7fr;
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

.group-picker {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border-radius: var(--radius-sm);
  background: var(--bg-canvas);
  font-size: 12.5px;
}

.picker-label {
  color: var(--ink-secondary);
  font-weight: 500;
}

.group-check {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.pub-actions {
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

.reviewed-foot {
  padding-top: 12px;
  border-top: 1px solid var(--border-hairline);
  font-size: 13px;
  color: var(--ink-secondary);
}

.empty-small {
  padding: 28px 14px;
  text-align: center;
  font-size: 12.5px;
  color: var(--ink-muted);
}

.empty-main {
  padding: 56px;
  text-align: center;
  color: var(--ink-muted);
}

@media (max-width: 1120px) {
  .draft-layout,
  .diff-grid,
  .pub-grid {
    grid-template-columns: 1fr;
  }
}
</style>
