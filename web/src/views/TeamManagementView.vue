<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { Edit3, FolderPlus, RefreshCw, Shield, UserPlus, Users, X } from 'lucide-vue-next'
import {
  createSkillGroupApi,
  createUserApi,
  listSkillGroupsApi,
  listUsersApi,
  updateUserApi,
} from '@/api/endpoints'
import { ApiError } from '@/api/client'
import { useAuthStore, useToastStore } from '@/stores/auth'
import type { SkillGroupVO, UserRole, UserSummaryVO } from '@/types/api'
import { avatarColor, avatarInitial, formatDateTime, ROLE_LABELS } from '@/utils/format'

const auth = useAuthStore()
const toast = useToastStore()

const activeTab = ref<'members' | 'groups'>('members')
const loading = ref(false)
const users = ref<UserSummaryVO[]>([])
const skillGroups = ref<SkillGroupVO[]>([])
const roleFilter = ref('')
const keyword = ref('')

// 新增成员弹窗
const showCreateUser = ref(false)
const creatingUser = ref(false)
const createForm = reactive({
  username: '',
  displayName: '',
  password: '',
  role: 'L1_AGENT' as UserRole,
  skillGroupIds: [] as number[],
})

// 编辑成员弹窗
const editingUser = ref<UserSummaryVO | null>(null)
const savingUser = ref(false)
const editForm = reactive({
  displayName: '',
  role: 'L1_AGENT' as UserRole,
  status: 'ACTIVE' as 'ACTIVE' | 'DISABLED',
  skillGroupIds: [] as number[],
})

// 新增业务组弹窗
const showCreateGroup = ref(false)
const creatingGroup = ref(false)
const groupForm = reactive({
  groupCode: '',
  groupName: '',
  description: '',
})

const filteredUsers = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return users.value.filter((u) => {
    if (roleFilter.value && u.role !== roleFilter.value) return false
    if (kw && !u.displayName.toLowerCase().includes(kw) && !u.username.toLowerCase().includes(kw)) {
      return false
    }
    return true
  })
})

const staffCount = computed(() => users.value.filter((u) => u.role !== 'CUSTOMER').length)
const customerCount = computed(() => users.value.filter((u) => u.role === 'CUSTOMER').length)

function roleBadgeClass(role: UserRole): string {
  if (role === 'ADMIN') return 'badge-danger'
  if (role === 'L2_EXPERT') return 'badge-accent'
  if (role === 'L1_AGENT') return 'badge-info'
  return 'badge-neutral'
}

function toggleSkillGroup(list: number[], groupId: number) {
  const idx = list.indexOf(groupId)
  if (idx >= 0) list.splice(idx, 1)
  else list.push(groupId)
}

async function loadData() {
  loading.value = true
  try {
    const [uList, gList] = await Promise.all([listUsersApi(false), listSkillGroupsApi()])
    users.value = uList
    skillGroups.value = gList
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '加载团队数据失败', 'danger')
  } finally {
    loading.value = false
  }
}

function openCreateUserModal() {
  createForm.username = ''
  createForm.displayName = ''
  createForm.password = ''
  createForm.role = 'L1_AGENT'
  createForm.skillGroupIds = []
  showCreateUser.value = true
}

async function submitCreateUser() {
  creatingUser.value = true
  try {
    await createUserApi({
      username: createForm.username.trim(),
      displayName: createForm.displayName.trim(),
      password: createForm.password,
      role: createForm.role,
      skillGroupIds: createForm.role === 'CUSTOMER' ? [] : [...createForm.skillGroupIds],
    })
    toast.push('成员账号创建成功', 'ok')
    showCreateUser.value = false
    await loadData()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '创建成员失败', 'danger')
  } finally {
    creatingUser.value = false
  }
}

function openEditUserModal(user: UserSummaryVO) {
  editingUser.value = user
  editForm.displayName = user.displayName
  editForm.role = user.role
  editForm.status = user.status
  editForm.skillGroupIds = [...user.skillGroupIds]
}

async function submitEditUser() {
  if (!editingUser.value) return
  savingUser.value = true
  try {
    await updateUserApi(editingUser.value.id, {
      displayName: editForm.displayName.trim(),
      role: editForm.role,
      status: editForm.status,
      skillGroupIds: editForm.role === 'CUSTOMER' ? [] : [...editForm.skillGroupIds],
    })
    toast.push(`已更新成员「${editForm.displayName.trim()}」的配置`, 'ok')
    editingUser.value = null
    await loadData()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '保存成员配置失败', 'danger')
  } finally {
    savingUser.value = false
  }
}

function openCreateGroupModal() {
  groupForm.groupCode = ''
  groupForm.groupName = ''
  groupForm.description = ''
  showCreateGroup.value = true
}

async function submitCreateGroup() {
  creatingGroup.value = true
  try {
    await createSkillGroupApi({
      groupCode: groupForm.groupCode.trim().toUpperCase(),
      groupName: groupForm.groupName.trim(),
      description: groupForm.description.trim() || undefined,
    })
    toast.push(`业务组「${groupForm.groupName.trim()}」已创建`, 'ok')
    showCreateGroup.value = false
    await loadData()
  } catch (err) {
    toast.push(err instanceof ApiError ? err.userMessage || err.message : '创建业务组失败', 'danger')
  } finally {
    creatingGroup.value = false
  }
}

onMounted(loadData)
</script>

<template>
  <div class="animate-in">
    <div class="page-header">
      <div>
        <h1 class="page-title">团队与组织管理</h1>
        <p class="page-subtitle">
          维护客服专员、二线专家与企业客户账号，配置各业务组排班归属与可见范围。
        </p>
      </div>
      <div class="header-actions">
        <button class="btn" :disabled="loading" @click="loadData">
          <RefreshCw :size="14" :class="{ spin: loading }" />
          <span>刷新</span>
        </button>
        <button v-if="activeTab === 'members'" class="btn btn-primary" @click="openCreateUserModal">
          <UserPlus :size="15" />
          <span>新增成员</span>
        </button>
        <button v-else class="btn btn-primary" @click="openCreateGroupModal">
          <FolderPlus :size="15" />
          <span>新建业务组</span>
        </button>
      </div>
    </div>

    <div class="stats-row">
      <div class="card stat-card">
        <div class="stat-label">团队总账号</div>
        <div class="stat-val">{{ users.length }}</div>
      </div>
      <div class="card stat-card">
        <div class="stat-label">服务团队成员</div>
        <div class="stat-val">{{ staffCount }}</div>
      </div>
      <div class="card stat-card">
        <div class="stat-label">企业客户账号</div>
        <div class="stat-val">{{ customerCount }}</div>
      </div>
      <div class="card stat-card">
        <div class="stat-label">业务支持组</div>
        <div class="stat-val">{{ skillGroups.length }}</div>
      </div>
    </div>

    <div class="tab-bar">
      <button
        class="tab-btn"
        :class="{ active: activeTab === 'members' }"
        @click="activeTab = 'members'"
      >
        <Users :size="15" />
        <span>成员管理</span>
        <span class="tab-count">{{ users.length }}</span>
      </button>
      <button
        class="tab-btn"
        :class="{ active: activeTab === 'groups' }"
        @click="activeTab = 'groups'"
      >
        <Shield :size="15" />
        <span>业务组管理</span>
        <span class="tab-count">{{ skillGroups.length }}</span>
      </button>
    </div>

    <div v-if="activeTab === 'members'" class="card table-card">
      <div class="filter-bar">
        <input
          v-model="keyword"
          class="input search-input"
          placeholder="搜索成员姓名或登录账号..."
        />
        <select v-model="roleFilter" class="select role-select">
          <option value="">全部角色</option>
          <option value="ADMIN">团队管理员</option>
          <option value="L2_EXPERT">二线专家</option>
          <option value="L1_AGENT">一线客服</option>
          <option value="CUSTOMER">企业客户</option>
        </select>
      </div>

      <div class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>成员</th>
              <th>角色权限</th>
              <th>所属业务组</th>
              <th>账号状态</th>
              <th>创建时间</th>
              <th class="col-actions">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="u in filteredUsers" :key="u.id">
              <td>
                <div class="user-cell">
                  <span class="avatar" :style="{ background: avatarColor(u.displayName) }">
                    {{ avatarInitial(u.displayName) }}
                  </span>
                  <div>
                    <div class="user-name">
                      {{ u.displayName }}
                      <span v-if="u.id === auth.user?.userId" class="self-tag">当前账号</span>
                    </div>
                    <div class="user-handle mono">@{{ u.username }}</div>
                  </div>
                </div>
              </td>
              <td>
                <span class="badge" :class="roleBadgeClass(u.role)">
                  {{ ROLE_LABELS[u.role] || u.role }}
                </span>
              </td>
              <td>
                <div v-if="u.skillGroupNames.length" class="group-pills">
                  <span v-for="g in u.skillGroupNames" :key="g" class="group-pill">{{ g }}</span>
                </div>
                <span v-else class="muted-text">{{ u.role === 'CUSTOMER' ? '客户方' : '未分配' }}</span>
              </td>
              <td>
                <span class="badge" :class="u.status === 'ACTIVE' ? 'badge-ok' : 'badge-neutral'">
                  {{ u.status === 'ACTIVE' ? '正常' : '已停用' }}
                </span>
              </td>
              <td class="muted-text">{{ formatDateTime(u.createTime) }}</td>
              <td class="col-actions">
                <button class="btn btn-sm" @click="openEditUserModal(u)">
                  <Edit3 :size="13" />
                  <span>编辑</span>
                </button>
              </td>
            </tr>
            <tr v-if="!filteredUsers.length">
              <td colspan="6" class="empty-cell">暂无匹配的成员账号</td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <div v-else class="groups-grid">
      <div v-for="g in skillGroups" :key="g.id" class="card group-card">
        <div class="group-top">
          <div>
            <div class="group-name">{{ g.groupName }}</div>
            <div class="group-code mono">{{ g.groupCode }}</div>
          </div>
          <span class="badge badge-ok">启用中</span>
        </div>
        <p class="group-desc">{{ g.description || '负责对应业务线的客户工单受理与专业排查支持。' }}</p>
        <div class="group-meta">
          成员数：{{ users.filter((u) => u.skillGroupIds.includes(g.id)).length }} 人
        </div>
      </div>
    </div>

    <!-- 新增成员弹窗 -->
    <Teleport to="body">
      <div v-if="showCreateUser" class="modal-backdrop" @click.self="showCreateUser = false">
        <div class="modal-panel">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">新增团队成员</h3>
              <p class="modal-sub">创建客服专员、二线专家或管理员账号，并分配负责的业务组。</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showCreateUser = false">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitCreateUser">
            <div class="form-grid">
              <label class="field">
                <span>登录账号 *</span>
                <input
                  v-model="createForm.username"
                  class="input"
                  placeholder="例如：l1_wang"
                  minlength="3"
                  maxlength="32"
                  required
                />
              </label>
              <label class="field">
                <span>成员姓名 *</span>
                <input
                  v-model="createForm.displayName"
                  class="input"
                  placeholder="例如：王思远"
                  maxlength="40"
                  required
                />
              </label>
            </div>
            <div class="form-grid">
              <label class="field">
                <span>初始密码 *</span>
                <input
                  v-model="createForm.password"
                  type="password"
                  class="input"
                  placeholder="至少 6 位"
                  minlength="6"
                  required
                />
              </label>
              <label class="field">
                <span>角色权限 *</span>
                <select v-model="createForm.role" class="select">
                  <option value="L1_AGENT">一线客服（受理与常规排查）</option>
                  <option value="L2_EXPERT">二线专家（审批、深度排障与发布知识）</option>
                  <option value="ADMIN">团队管理员（全权限与团队配置）</option>
                  <option value="CUSTOMER">企业客户（提单与进度跟踪）</option>
                </select>
              </label>
            </div>
            <div v-if="createForm.role !== 'CUSTOMER'" class="field">
              <span>归属业务组（可多选）</span>
              <div class="check-grid">
                <label
                  v-for="g in skillGroups"
                  :key="g.id"
                  class="check-card"
                  :class="{ checked: createForm.skillGroupIds.includes(g.id) }"
                >
                  <input
                    type="checkbox"
                    :checked="createForm.skillGroupIds.includes(g.id)"
                    @change="toggleSkillGroup(createForm.skillGroupIds, g.id)"
                  />
                  <span>{{ g.groupName }}</span>
                </label>
              </div>
            </div>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showCreateUser = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="creatingUser">
                {{ creatingUser ? '创建中...' : '确认创建' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>

    <!-- 编辑成员弹窗 -->
    <Teleport to="body">
      <div v-if="editingUser" class="modal-backdrop" @click.self="editingUser = null">
        <div class="modal-panel">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">编辑成员配置</h3>
              <p class="modal-sub">账号：@{{ editingUser.username }}</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="editingUser = null">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitEditUser">
            <label class="field">
              <span>成员姓名</span>
              <input v-model="editForm.displayName" class="input" maxlength="40" required />
            </label>
            <div class="form-grid">
              <label class="field">
                <span>角色权限</span>
                <select v-model="editForm.role" class="select">
                  <option value="L1_AGENT">一线客服</option>
                  <option value="L2_EXPERT">二线专家</option>
                  <option value="ADMIN">团队管理员</option>
                  <option value="CUSTOMER">企业客户</option>
                </select>
              </label>
              <label class="field">
                <span>账号状态</span>
                <select
                  v-model="editForm.status"
                  class="select"
                  :disabled="editingUser.id === auth.user?.userId"
                >
                  <option value="ACTIVE">正常启用</option>
                  <option value="DISABLED">已停用</option>
                </select>
              </label>
            </div>
            <div v-if="editForm.role !== 'CUSTOMER'" class="field">
              <span>归属业务组</span>
              <div class="check-grid">
                <label
                  v-for="g in skillGroups"
                  :key="g.id"
                  class="check-card"
                  :class="{ checked: editForm.skillGroupIds.includes(g.id) }"
                >
                  <input
                    type="checkbox"
                    :checked="editForm.skillGroupIds.includes(g.id)"
                    @change="toggleSkillGroup(editForm.skillGroupIds, g.id)"
                  />
                  <span>{{ g.groupName }}</span>
                </label>
              </div>
            </div>
            <div class="modal-foot">
              <button type="button" class="btn" @click="editingUser = null">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="savingUser">
                {{ savingUser ? '保存中...' : '保存变更' }}
              </button>
            </div>
          </form>
        </div>
      </div>
    </Teleport>

    <!-- 新建业务组弹窗 -->
    <Teleport to="body">
      <div v-if="showCreateGroup" class="modal-backdrop" @click.self="showCreateGroup = false">
        <div class="modal-panel small-modal">
          <div class="modal-head">
            <div>
              <h3 class="modal-title">新建业务支持组</h3>
              <p class="modal-sub">用于工单按业务线自动分派与知识库分群查阅。</p>
            </div>
            <button class="btn btn-ghost btn-sm" @click="showCreateGroup = false">
              <X :size="16" />
            </button>
          </div>
          <form class="form-stack" @submit.prevent="submitCreateGroup">
            <label class="field">
              <span>业务组编码 *</span>
              <input
                v-model="groupForm.groupCode"
                class="input mono"
                placeholder="大写字母与下划线，如 DATA_ANALYTICS"
                required
              />
            </label>
            <label class="field">
              <span>业务组名称 *</span>
              <input
                v-model="groupForm.groupName"
                class="input"
                placeholder="例如：数据报表与分析组"
                required
              />
            </label>
            <label class="field">
              <span>职责说明</span>
              <textarea
                v-model="groupForm.description"
                class="textarea"
                placeholder="简要描述该业务组负责承接的工单范围..."
              />
            </label>
            <div class="modal-foot">
              <button type="button" class="btn" @click="showCreateGroup = false">取消</button>
              <button type="submit" class="btn btn-primary" :disabled="creatingGroup">
                {{ creatingGroup ? '创建中...' : '创建业务组' }}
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

.stats-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 18px;
}

.stat-card {
  padding: 14px 18px;
}

.stat-label {
  font-size: 12px;
  color: var(--ink-secondary);
}

.stat-val {
  margin-top: 4px;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.02em;
}

.tab-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 14px;
}

.tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 8px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-hairline);
  background: var(--bg-surface);
  color: var(--ink-secondary);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
}

.tab-btn.active {
  border-color: var(--accent-primary);
  background: var(--accent-primary-soft);
  color: var(--accent-primary);
  font-weight: 600;
}

.tab-count {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.06);
}

.table-card {
  overflow: hidden;
}

.filter-bar {
  display: flex;
  gap: 10px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--border-hairline);
}

.search-input {
  max-width: 300px;
}

.role-select {
  max-width: 170px;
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
  background: var(--bg-hover);
  padding: 11px 16px;
  border-bottom: 1px solid var(--border-hairline);
}

.data-table td {
  padding: 12px 16px;
  border-bottom: 1px solid var(--border-hairline);
  vertical-align: middle;
}

.data-table tbody tr:last-child td {
  border-bottom: none;
}

.user-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.user-name {
  font-size: 13.5px;
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 6px;
}

.self-tag {
  font-size: 11px;
  font-weight: 500;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--accent-primary-soft);
  color: var(--accent-primary);
}

.user-handle {
  font-size: 12px;
  color: var(--ink-muted);
}

.group-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.group-pill {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--bg-subtle);
  color: var(--ink-secondary);
}

.muted-text {
  font-size: 12.5px;
  color: var(--ink-muted);
}

.col-actions {
  text-align: right;
  white-space: nowrap;
}

.empty-cell {
  text-align: center;
  color: var(--ink-muted);
  padding: 32px !important;
}

.groups-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(290px, 1fr));
  gap: 14px;
}

.group-card {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.group-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.group-name {
  font-size: 15px;
  font-weight: 700;
}

.group-code {
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 2px;
}

.group-desc {
  margin: 0;
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.55;
  flex: 1;
}

.group-meta {
  font-size: 12px;
  color: var(--ink-muted);
  padding-top: 8px;
  border-top: 1px solid var(--border-hairline);
}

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
  gap: 14px;
}

.form-grid {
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

.check-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.check-card {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border-hairline);
  border-radius: var(--radius-sm);
  cursor: pointer;
  font-size: 13px;
  color: var(--ink-primary);
  background: var(--bg-canvas);
}

.check-card.checked {
  border-color: var(--accent-primary);
  background: var(--accent-primary-soft);
}

.modal-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}
</style>
