<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  BarChart3,
  BookOpen,
  CheckSquare,
  Inbox,
  KeyRound,
  Layers,
  LogOut,
  Sparkles,
  Users,
  X,
} from 'lucide-vue-next'
import { changePasswordApi, listApprovalsApi, listKbDraftsApi } from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import { avatarColor, avatarInitial, formatAclTag, ROLE_LABELS } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const pendingApprovalCount = ref(0)
const pendingDraftCount = ref(0)

const showProfileModal = ref(false)
const profileDisplayName = ref('')
const currentPassword = ref('')
const newPassword = ref('')
const confirmNewPassword = ref('')
const savingProfile = ref(false)

function openProfileModal() {
  profileDisplayName.value = auth.user?.displayName || ''
  currentPassword.value = ''
  newPassword.value = ''
  confirmNewPassword.value = ''
  showProfileModal.value = true
}

async function saveProfilePassword() {
  if (newPassword.value !== confirmNewPassword.value) {
    toast.push('两次输入的新密码不一致', 'warn')
    return
  }
  savingProfile.value = true
  try {
    await changePasswordApi({
      oldPassword: currentPassword.value,
      newPassword: newPassword.value,
      displayName: profileDisplayName.value.trim() || undefined,
    })
    await auth.refreshMe()
    toast.push('账号信息与登录密码已更新', 'ok')
    showProfileModal.value = false
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '修改失败', 'danger')
  } finally {
    savingProfile.value = false
  }
}

const navItems = computed(() => {
  const items = [
    { path: '/tickets', label: '工单中心', icon: Inbox, badge: 0, visible: true },
    {
      path: '/approvals',
      label: '审批中心',
      icon: CheckSquare,
      badge: pendingApprovalCount.value,
      visible: auth.isStaff,
    },
    {
      path: '/knowledge/drafts',
      label: '知识沉淀',
      icon: Sparkles,
      badge: pendingDraftCount.value,
      visible: auth.isStaff,
    },
    { path: '/knowledge', label: '知识库', icon: BookOpen, badge: 0, visible: auth.isStaff },
    { path: '/analytics', label: '服务效能', icon: BarChart3, badge: 0, visible: auth.isStaff },
    { path: '/team', label: '团队管理', icon: Users, badge: 0, visible: auth.isAdmin },
  ]
  return items.filter((item) => item.visible)
})

const userTeamText = computed(() => {
  const codes = auth.user?.skillGroupCodes || []
  if (!codes.length) return ROLE_LABELS[auth.user?.role || ''] || '服务成员'
  const first = formatAclTag(`GROUP:${codes[0]}`)
  return codes.length > 1 ? `${first} 等${codes.length}个组` : first
})

function isActive(path: string): boolean {
  if (path === '/tickets') return route.path === '/tickets' || route.path.startsWith('/tickets/')
  if (path === '/knowledge') return route.path === '/knowledge'
  return route.path.startsWith(path)
}

function handleLogout() {
  auth.logout()
  router.push('/login')
}

async function refreshBadges() {
  if (!auth.isStaff) return
  try {
    const [approvals, drafts] = await Promise.all([
      listApprovalsApi('PENDING'),
      listKbDraftsApi('PENDING'),
    ])
    pendingApprovalCount.value = approvals.length
    pendingDraftCount.value = drafts.length
  } catch {
    // 静默忽略侧栏角标刷新失败
  }
}

onMounted(refreshBadges)
</script>

<template>
  <div class="shell">
    <aside class="rail">
      <div class="brand" @click="router.push('/tickets')">
        <div class="brand-mark">
          <Layers :size="17" :stroke-width="2.2" />
        </div>
        <div>
          <div class="brand-name">ResolveFlow</div>
          <div class="brand-sub">Acme 客户服务台</div>
        </div>
      </div>

      <nav class="nav">
        <button
          v-for="item in navItems"
          :key="item.path"
          class="nav-item"
          :class="{ active: isActive(item.path) }"
          @click="router.push(item.path)"
        >
          <component :is="item.icon" :size="16" :stroke-width="1.9" />
          <span class="nav-label">{{ item.label }}</span>
          <span v-if="item.badge > 0" class="nav-badge">{{ item.badge }}</span>
        </button>
      </nav>

      <div v-if="auth.user" class="rail-footer">
        <div class="user-card">
          <button type="button" class="user-profile-btn" title="个人设置与修改密码" @click="openProfileModal">
            <div class="avatar" :style="{ background: avatarColor(auth.user.displayName) }">
              {{ avatarInitial(auth.user.displayName) }}
            </div>
            <div class="user-meta">
              <div class="user-name">{{ auth.user.displayName }}</div>
              <div class="user-sub">{{ userTeamText }}</div>
            </div>
          </button>
          <button class="btn btn-ghost btn-sm" title="修改密码" @click="openProfileModal">
            <KeyRound :size="14" />
          </button>
          <button class="btn btn-ghost btn-sm" title="退出登录" @click="handleLogout">
            <LogOut :size="15" />
          </button>
        </div>
      </div>
    </aside>

    <main class="main">
      <div class="main-inner">
        <router-view />
      </div>
    </main>

    <Teleport to="body">
      <div v-if="showProfileModal" class="modal-backdrop" @click.self="showProfileModal = false">
        <div class="modal-panel profile-modal">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">个人设置与密码修改</h3>
              <p class="modal-sub">
                账号：{{ auth.user?.username }} · {{ ROLE_LABELS[auth.user?.role || ''] || '成员' }}
              </p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showProfileModal = false">
              <X :size="16" />
            </button>
          </div>
          <form class="profile-form" @submit.prevent="saveProfilePassword">
            <label class="field">
              <span>显示名称</span>
              <input v-model="profileDisplayName" class="input" maxlength="40" required />
            </label>
            <label class="field">
              <span>当前密码</span>
              <input
                v-model="currentPassword"
                type="password"
                class="input"
                placeholder="请输入当前登录密码"
                required
              />
            </label>
            <label class="field">
              <span>新密码</span>
              <input
                v-model="newPassword"
                type="password"
                class="input"
                placeholder="至少 6 位新密码"
                minlength="6"
                required
              />
            </label>
            <label class="field">
              <span>确认新密码</span>
              <input
                v-model="confirmNewPassword"
                type="password"
                class="input"
                placeholder="请再次输入新密码"
                minlength="6"
                required
              />
            </label>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showProfileModal = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="savingProfile">
                {{ savingProfile ? '保存中...' : '保存修改' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.shell {
  display: grid;
  grid-template-columns: 228px minmax(0, 1fr);
  min-height: 100vh;
}

.rail {
  background: var(--bg-surface);
  border-right: 1px solid var(--border-hairline);
  display: flex;
  flex-direction: column;
  padding: 16px 12px;
  position: sticky;
  top: 0;
  height: 100vh;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 8px 16px;
  border-bottom: 1px solid var(--border-hairline);
  cursor: pointer;
}

.brand-mark {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  background: var(--accent-primary);
  color: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
}

.brand-name {
  font-weight: 700;
  font-size: 15px;
  letter-spacing: -0.02em;
  line-height: 1.25;
}

.brand-sub {
  font-size: 11px;
  color: var(--ink-muted);
}

.nav {
  flex: 1;
  padding-top: 14px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.nav-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 11px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-family: var(--font-sans);
  font-size: 13.5px;
  font-weight: 500;
  cursor: pointer;
  text-align: left;
  transition: all 0.14s ease;
}

.nav-item:hover {
  background: var(--bg-subtle);
  color: var(--ink-primary);
}

.nav-item.active {
  background: var(--accent-primary-soft);
  color: var(--accent-primary);
  font-weight: 600;
}

.nav-label {
  flex: 1;
}

.nav-badge {
  min-width: 20px;
  height: 18px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--signal-danger);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.rail-footer {
  border-top: 1px solid var(--border-hairline);
  padding-top: 12px;
}

.user-card {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 2px;
}

.user-profile-btn {
  display: flex;
  align-items: center;
  gap: 9px;
  flex: 1;
  min-width: 0;
  padding: 5px 6px;
  border-radius: var(--radius-sm);
  border: none;
  background: transparent;
  cursor: pointer;
  text-align: left;
  transition: background 0.14s ease;
}

.user-profile-btn:hover {
  background: var(--bg-subtle);
}

.profile-modal {
  max-width: 460px;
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

.profile-form {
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
  margin-top: 6px;
}

.user-meta {
  min-width: 0;
  flex: 1;
}

.user-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-sub {
  font-size: 11px;
  color: var(--ink-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.main {
  min-width: 0;
  padding: 24px 30px 40px;
}

.main-inner {
  max-width: 1380px;
  margin: 0 auto;
}
</style>
