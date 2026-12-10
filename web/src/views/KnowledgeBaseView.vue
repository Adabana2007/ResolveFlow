<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import {
  Archive,
  BookOpen,
  Edit3,
  Plus,
  RefreshCw,
  Search,
  X,
} from 'lucide-vue-next'
import {
  archiveKbArticleApi,
  createKbArticleApi,
  listKbArticlesApi,
  listSkillGroupsApi,
  updateKbArticleApi,
} from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type { KbArticleVO, SkillGroupVO } from '@/types/api'
import { formatAclTag, formatDateTime, formatScope } from '@/utils/format'

const auth = useAuthStore()
const toast = useToastStore()

const loading = ref(false)
const articles = ref<KbArticleVO[]>([])
const skillGroups = ref<SkillGroupVO[]>([])
const scopeFilter = ref('')
const keyword = ref('')

// 阅读抽屉 & 归档确认
const readingArticle = ref<KbArticleVO | null>(null)
const archiveTarget = ref<KbArticleVO | null>(null)
const archiving = ref(false)

async function confirmArchive() {
  if (!archiveTarget.value) return
  archiving.value = true
  try {
    await archiveKbArticleApi(archiveTarget.value.id)
    toast.push(`已下架归档「${archiveTarget.value.title}」，智能助手将不再引用该文档`, 'ok')
    archiveTarget.value = null
    readingArticle.value = null
    await fetchArticles()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '归档失败', 'danger')
  } finally {
    archiving.value = false
  }
}

// 新建 / 编辑弹窗
const showEditor = ref(false)
const editingId = ref<number | null>(null)
const saving = ref(false)
const editorForm = reactive({
  title: '',
  contentMd: '',
  visibilityScope: 'GROUP' as 'PUBLIC' | 'GROUP' | 'EXPERT',
  selectedGroupCodes: [] as string[],
})

const filteredArticles = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return articles.value
  return articles.value.filter(
    (a) => a.title.toLowerCase().includes(kw) || a.contentMd.toLowerCase().includes(kw),
  )
})

function excerpt(md: string): string {
  return md.replace(/[#>*`-]/g, '').replace(/\s+/g, ' ').trim().slice(0, 120)
}

function openCreate() {
  editingId.value = null
  editorForm.title = ''
  editorForm.contentMd = ''
  editorForm.visibilityScope = 'PUBLIC'
  editorForm.selectedGroupCodes = skillGroups.value.length ? [skillGroups.value[0].groupCode] : []
  showEditor.value = true
}

function openEdit(art: KbArticleVO) {
  readingArticle.value = null
  editingId.value = art.id
  editorForm.title = art.title
  editorForm.contentMd = art.contentMd
  editorForm.visibilityScope = art.visibilityScope
  editorForm.selectedGroupCodes = art.aclTags
    .filter((t) => t.startsWith('GROUP:'))
    .map((t) => t.replace('GROUP:', ''))
  showEditor.value = true
}

function buildTags(): string[] {
  if (editorForm.visibilityScope === 'PUBLIC') return ['PUBLIC']
  if (editorForm.visibilityScope === 'EXPERT') return ['EXPERT']
  if (!editorForm.selectedGroupCodes.length && skillGroups.value.length) {
    return [`GROUP:${skillGroups.value[0].groupCode}`]
  }
  return editorForm.selectedGroupCodes.map((c) => `GROUP:${c}`)
}

async function submitEditor() {
  if (!editorForm.title.trim() || !editorForm.contentMd.trim()) {
    toast.push('请填写文档标题和正文内容', 'warn')
    return
  }
  saving.value = true
  try {
    const payload = {
      title: editorForm.title.trim(),
      contentMd: editorForm.contentMd.trim(),
      visibilityScope: editorForm.visibilityScope,
      aclTags: buildTags(),
    }
    if (editingId.value == null) {
      await createKbArticleApi(payload)
      toast.push('知识文档已发布，智能排查助手可立即引用', 'ok')
    } else {
      await updateKbArticleApi(editingId.value, payload)
      toast.push('文档内容与可见范围已更新生效', 'ok')
    }
    showEditor.value = false
    await fetchArticles()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '保存文档失败', 'danger')
  } finally {
    saving.value = false
  }
}

async function fetchArticles() {
  loading.value = true
  try {
    articles.value = await listKbArticlesApi(scopeFilter.value || undefined)
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载知识库失败', 'danger')
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try {
    skillGroups.value = await listSkillGroupsApi()
  } catch {
    // 忽略
  }
  await fetchArticles()
})
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">团队知识库</h1>
        <p class="page-subtitle">维护标准排障手册与内部处理规范，按业务组隔离可见范围，赋能一线快速定位。</p>
      </div>
      <div class="header-actions">
        <button class="btn" :disabled="loading" @click="fetchArticles">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
        <button v-if="auth.canApproveAndPublish" class="btn btn-primary" @click="openCreate">
          <Plus :size="15" />
          <span>新建文档</span>
        </button>
      </div>
    </div>

    <div class="card toolbar">
      <div class="search-box">
        <Search :size="14" class="search-icon" />
        <input v-model="keyword" class="input search-input" placeholder="搜索手册标题或报错关键字..." />
      </div>
      <select v-model="scopeFilter" class="select" style="width: 170px" @change="fetchArticles">
        <option value="">全部可见范围</option>
        <option value="PUBLIC">全员可见</option>
        <option value="GROUP">指定业务组可见</option>
        <option value="EXPERT">仅专家与主管可见</option>
      </select>
    </div>

    <div v-if="!loading && filteredArticles.length === 0" class="card empty-box">
      <BookOpen :size="20" />
      <span>暂无匹配的知识文档</span>
    </div>

    <div v-else class="kb-grid">
      <article
        v-for="art in filteredArticles"
        :key="art.id"
        class="card kb-card"
        @click="readingArticle = art"
      >
        <div class="kb-top">
          <span
            class="badge"
            :class="
              art.visibilityScope === 'PUBLIC'
                ? 'badge-ok'
                : art.visibilityScope === 'GROUP'
                  ? 'badge-info'
                  : 'badge-danger'
            "
          >
            {{ formatScope(art.visibilityScope) }}
          </span>
          <span class="ver-tag">第 {{ art.activeVersion }} 版</span>
        </div>

        <h3 class="kb-title">{{ art.title }}</h3>
        <p class="kb-excerpt">{{ excerpt(art.contentMd) }}...</p>

        <div class="kb-foot">
          <div class="tag-list">
            <span v-for="t in art.aclTags" :key="t" class="tag-chip">{{ formatAclTag(t) }}</span>
          </div>
          <span class="kb-time">{{ formatDateTime(art.updateTime) }}</span>
        </div>
      </article>
    </div>

    <!-- 文档阅读抽屉 -->
    <Teleport to="body">
      <div v-if="readingArticle" class="drawer-backdrop" @click.self="readingArticle = null">
        <div class="drawer-panel">
          <div class="drawer-head">
            <div>
              <div class="drawer-meta">
                <span class="badge badge-info">{{ formatScope(readingArticle.visibilityScope) }}</span>
                <span class="ver-tag">第 {{ readingArticle.activeVersion }} 版 · 更新于 {{ formatDateTime(readingArticle.updateTime) }}</span>
              </div>
              <h2 class="drawer-title">{{ readingArticle.title }}</h2>
            </div>
            <div style="display: flex; gap: 6px">
              <button
                v-if="auth.canApproveAndPublish"
                class="btn btn-sm"
                @click="openEdit(readingArticle)"
              >
                <Edit3 :size="13" />
                <span>编辑</span>
              </button>
              <button
                v-if="auth.canApproveAndPublish"
                class="btn btn-sm archive-btn"
                @click="archiveTarget = readingArticle"
              >
                <Archive :size="13" />
                <span>下架归档</span>
              </button>
              <button class="btn btn-ghost btn-sm" aria-label="关闭" @click="readingArticle = null">
                <X :size="16" />
              </button>
            </div>
          </div>

          <div class="drawer-body">
            <div class="drawer-tags">
              <span v-for="t in readingArticle.aclTags" :key="t" class="tag-chip">{{ formatAclTag(t) }}</span>
            </div>
            <div class="doc-content">{{ readingArticle.contentMd }}</div>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- 新建 / 编辑文档弹窗 -->
    <Teleport to="body">
      <div v-if="showEditor" class="modal-backdrop" @click.self="showEditor = false">
        <div class="modal-panel">
        <div class="modal-head">
          <h3>{{ editingId == null ? '新建知识文档' : '编辑知识文档' }}</h3>
          <button class="btn btn-ghost btn-sm" @click="showEditor = false">关闭</button>
        </div>
        <form class="modal-form" @submit.prevent="submitEditor">
          <label class="field">
            <span>文档标题 *</span>
            <input v-model="editorForm.title" class="input" placeholder="输入清晰的问题标题与关键词" required />
          </label>
          <label class="field">
            <span>可见范围</span>
            <select v-model="editorForm.visibilityScope" class="select">
              <option value="PUBLIC">全员可见</option>
              <option value="GROUP">仅指定业务组可见</option>
              <option value="EXPERT">仅二线专家与管理员可见</option>
            </select>
          </label>
          <div v-if="editorForm.visibilityScope === 'GROUP'" class="group-box">
            <span class="group-hint">勾选允许查看的业务组：</span>
            <label v-for="g in skillGroups" :key="g.id" class="group-check">
              <input v-model="editorForm.selectedGroupCodes" type="checkbox" :value="g.groupCode" />
              <span>{{ g.groupName }}</span>
            </label>
          </div>
          <label class="field">
            <span>文档正文（支持 Markdown）*</span>
            <textarea
              v-model="editorForm.contentMd"
              class="textarea"
              style="min-height: 220px"
              placeholder="# 问题现象&#10;...&#10;&#10;## 排查步骤&#10;1. ...&#10;&#10;## 解决方案&#10;..."
              required
            />
          </label>
          <div class="modal-actions">
            <button type="button" class="btn" @click="showEditor = false">取消</button>
            <button type="submit" class="btn btn-primary" :disabled="saving">
              {{ saving ? '保存中...' : '保存并发布' }}
            </button>
          </div>
        </form>
        </div>
      </div>
    </Teleport>

    <!-- 归档下架确认弹窗 -->
    <Teleport to="body">
      <div v-if="archiveTarget" class="modal-backdrop" @click.self="archiveTarget = null">
        <div class="modal-panel archive-modal">
          <div class="modal-head">
            <h3>确认下架归档文档？</h3>
            <button class="btn btn-ghost btn-sm" @click="archiveTarget = null">关闭</button>
          </div>
          <p class="archive-desc">
            下架「<strong>{{ archiveTarget.title }}</strong>」后，该文档将从团队知识库列表中隐藏，且智能排查助手将立刻停止引用其内容。
          </p>
          <div class="modal-actions">
            <button type="button" class="btn" @click="archiveTarget = null">取消</button>
            <button type="button" class="btn btn-danger" :disabled="archiving" @click="confirmArchive">
              {{ archiving ? '归档中...' : '确认下架' }}
            </button>
          </div>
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

.toolbar {
  padding: 12px 16px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.search-box {
  position: relative;
  flex: 1;
  min-width: 240px;
  max-width: 420px;
}

.search-icon {
  position: absolute;
  left: 11px;
  top: 50%;
  transform: translateY(-50%);
  color: var(--ink-muted);
}

.search-input {
  padding-left: 32px;
}

.kb-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(340px, 1fr));
  gap: 14px;
}

.kb-card {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: border-color 0.15s ease, transform 0.15s ease;
}

.kb-card:hover {
  border-color: var(--accent-primary);
  transform: translateY(-1px);
}

.kb-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ver-tag {
  font-size: 12px;
  color: var(--ink-muted);
}

.kb-title {
  margin: 0;
  font-size: 15.5px;
  font-weight: 700;
  line-height: 1.4;
  color: var(--ink-primary);
}

.kb-excerpt {
  margin: 0;
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.6;
  flex: 1;
}

.kb-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-top: 10px;
  border-top: 1px solid var(--border-hairline);
}

.tag-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.tag-chip {
  font-size: 11.5px;
  color: var(--ink-secondary);
  background: var(--bg-subtle);
  padding: 2px 8px;
  border-radius: 5px;
}

.kb-time {
  font-size: 11.5px;
  color: var(--ink-muted);
  white-space: nowrap;
}

.drawer-head {
  padding: 20px 24px;
  border-bottom: 1px solid var(--border-hairline);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.drawer-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.drawer-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
}

.drawer-body {
  padding: 20px 24px;
  overflow-y: auto;
  flex: 1;
}

.drawer-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 16px;
}

.doc-content {
  font-size: 14px;
  line-height: 1.8;
  white-space: pre-wrap;
  color: var(--ink-primary);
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

.field {
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--ink-secondary);
}

.group-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  background: var(--bg-canvas);
  border-radius: var(--radius-sm);
  font-size: 12.5px;
}

.group-hint {
  color: var(--ink-secondary);
}

.group-check {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}

.archive-btn {
  color: var(--signal-danger);
  border-color: #fecaca;
}

.archive-btn:hover {
  background: var(--signal-danger-soft) !important;
  border-color: var(--signal-danger) !important;
}

.archive-modal {
  max-width: 440px;
}

.archive-desc {
  margin: 0 0 18px;
  font-size: 13.5px;
  color: var(--ink-secondary);
  line-height: 1.65;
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
