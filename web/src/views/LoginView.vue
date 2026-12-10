<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Layers } from 'lucide-vue-next'
import { useAuthStore, useToastStore } from '@/stores/auth'
import { ApiError } from '@/api/client'
import { avatarColor, avatarInitial } from '@/utils/format'

const router = useRouter()
const auth = useAuthStore()
const toast = useToastStore()

const mode = ref<'login' | 'register'>('login')
const tenantCode = ref('acme')
const username = ref('l2_expert')
const displayName = ref('')
const password = ref('Pass1234!')
const confirmPassword = ref('')
const loading = ref(false)
const errorMsg = ref('')

function switchMode(next: 'login' | 'register') {
  mode.value = next
  errorMsg.value = ''
  if (next === 'register') {
    username.value = ''
    displayName.value = ''
    password.value = ''
    confirmPassword.value = ''
  } else {
    username.value = 'l2_expert'
    password.value = 'Pass1234!'
  }
}

const demoAccounts = [
  { name: '陆远航', role: '二线专家', dept: '全业务线 · 可审批与发布知识', username: 'l2_expert' },
  { name: '陈佳宁', role: '一线客服', dept: '支付与清结算组', username: 'l1_pay' },
  { name: '周子涵', role: '一线客服', dept: '认证与账号安全组', username: 'l1_auth' },
  { name: '系统管理员', role: '团队管理员', dept: '团队配置与服务效能', username: 'admin' },
  { name: '林晓明', role: '企业客户', dept: '提交工单与跟踪进度', username: 'customer' },
]

async function submitLogin() {
  errorMsg.value = ''
  loading.value = true
  try {
    await auth.login(tenantCode.value.trim(), username.value.trim(), password.value)
    toast.push(`欢迎回来，${auth.user?.displayName || username.value}`, 'ok')
    await router.push('/tickets')
  } catch (err) {
    errorMsg.value = err instanceof ApiError ? err.userMessage || err.message : '登录失败，请确认后端服务已启动'
  } finally {
    loading.value = false
  }
}

async function submitRegister() {
  errorMsg.value = ''
  if (password.value !== confirmPassword.value) {
    errorMsg.value = '两次输入的密码不一致，请核对后再提交'
    return
  }
  loading.value = true
  try {
    await auth.registerCustomer({
      tenantCode: tenantCode.value.trim(),
      username: username.value.trim(),
      displayName: displayName.value.trim(),
      password: password.value,
    })
    toast.push(`注册成功，欢迎使用 ResolveFlow，${auth.user?.displayName || username.value}`, 'ok')
    await router.push('/tickets')
  } catch (err) {
    errorMsg.value = err instanceof ApiError ? err.userMessage || err.message : '注册失败，请稍后重试'
  } finally {
    loading.value = false
  }
}

async function quickLogin(user: string) {
  mode.value = 'login'
  tenantCode.value = 'acme'
  username.value = user
  password.value = 'Pass1234!'
  await submitLogin()
}
</script>

<template>
  <div class="login-page">
    <div class="login-wrap animate-in">
      <div class="login-brand">
        <div class="brand-logo">
          <Layers :size="20" :stroke-width="2.2" />
        </div>
        <div>
          <div class="brand-title">ResolveFlow</div>
          <div class="brand-sub">企业客户服务台与技术支持协作平台</div>
        </div>
      </div>

      <div class="card login-card">
        <div class="mode-tabs" role="tablist">
          <button
            type="button"
            class="mode-tab"
            :class="{ active: mode === 'login' }"
            @click="switchMode('login')"
          >
            账号登录
          </button>
          <button
            type="button"
            class="mode-tab"
            :class="{ active: mode === 'register' }"
            @click="switchMode('register')"
          >
            注册客户账号
          </button>
        </div>

        <template v-if="mode === 'login'">
          <h1 class="card-title">登录工作台</h1>
          <p class="card-desc">使用您的企业工作区账号登录，处理客户工单与协同排障。</p>

          <form class="login-form" @submit.prevent="submitLogin">
            <label class="field">
              <span>企业空间</span>
              <input v-model="tenantCode" class="input" placeholder="输入企业空间标识，如 acme" required />
            </label>
            <label class="field">
              <span>账号</span>
              <input v-model="username" class="input" placeholder="输入用户名" required />
            </label>
            <label class="field">
              <span>密码</span>
              <input v-model="password" type="password" class="input" placeholder="输入登录密码" required />
            </label>

            <div v-if="errorMsg" class="err-box">{{ errorMsg }}</div>

            <button type="submit" class="btn btn-primary submit-btn" :disabled="loading">
              <span>{{ loading ? '正在登录...' : '登录' }}</span>
              <ArrowRight :size="15" />
            </button>
          </form>
        </template>

        <template v-else>
          <h1 class="card-title">注册客户账号</h1>
          <p class="card-desc">自助开通客户服务台账号，即可随时提交工单、实时跟踪处理进度与评价服务。</p>

          <form class="login-form" @submit.prevent="submitRegister">
            <label class="field">
              <span>企业空间</span>
              <input v-model="tenantCode" class="input" placeholder="输入企业空间标识，如 acme" required />
            </label>
            <label class="field">
              <span>登录账号</span>
              <input
                v-model="username"
                class="input"
                placeholder="3-32位字母、数字、下划线或短横线"
                minlength="3"
                maxlength="32"
                required
              />
            </label>
            <label class="field">
              <span>您的姓名 / 称呼</span>
              <input
                v-model="displayName"
                class="input"
                placeholder="例如：张明（财务部）"
                minlength="1"
                maxlength="40"
                required
              />
            </label>
            <label class="field">
              <span>设置密码</span>
              <input
                v-model="password"
                type="password"
                class="input"
                placeholder="至少 6 位密码"
                minlength="6"
                required
              />
            </label>
            <label class="field">
              <span>确认密码</span>
              <input
                v-model="confirmPassword"
                type="password"
                class="input"
                placeholder="请再次输入密码"
                minlength="6"
                required
              />
            </label>

            <div v-if="errorMsg" class="err-box">{{ errorMsg }}</div>

            <button type="submit" class="btn btn-primary submit-btn" :disabled="loading">
              <span>{{ loading ? '正在创建账号...' : '立即注册并进入服务台' }}</span>
              <ArrowRight :size="15" />
            </button>
          </form>
        </template>

        <div class="demo-section">
          <div class="demo-head">体验环境快捷登录（不同角色视角）</div>
          <div class="demo-list">
            <button
              v-for="acc in demoAccounts"
              :key="acc.username"
              type="button"
              class="demo-item"
              :disabled="loading"
              @click="quickLogin(acc.username)"
            >
              <span class="avatar" :style="{ background: avatarColor(acc.name) }">
                {{ avatarInitial(acc.name) }}
              </span>
              <span class="demo-info">
                <span class="demo-name">
                  {{ acc.name }}
                  <span class="demo-role">{{ acc.role }}</span>
                </span>
                <span class="demo-dept">{{ acc.dept }}</span>
              </span>
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 28px 16px;
  background: linear-gradient(180deg, #f8fafc 0%, #f1f5f9 100%);
}

.login-wrap {
  width: 100%;
  max-width: 440px;
}

.login-brand {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 11px;
  margin-bottom: 22px;
}

.brand-logo {
  width: 38px;
  height: 38px;
  border-radius: 10px;
  background: var(--accent-primary);
  color: #ffffff;
  display: flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 4px 12px rgba(37, 99, 235, 0.24);
}

.brand-title {
  font-size: 19px;
  font-weight: 700;
  letter-spacing: -0.02em;
}

.brand-sub {
  font-size: 12px;
  color: var(--ink-secondary);
}

.login-card {
  padding: 24px 28px 24px;
}

.mode-tabs {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px;
  padding: 4px;
  background: var(--bg-subtle);
  border-radius: var(--radius-sm);
  margin-bottom: 18px;
}

.mode-tab {
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-family: var(--font-sans);
  font-size: 13px;
  font-weight: 500;
  padding: 7px 10px;
  border-radius: 6px;
  cursor: pointer;
  transition: all 0.14s ease;
}

.mode-tab.active {
  background: var(--bg-surface);
  color: var(--ink-primary);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.06);
}

.card-title {
  margin: 0;
  font-size: 19px;
  font-weight: 700;
}

.card-desc {
  margin: 5px 0 18px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.login-form {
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

.err-box {
  padding: 9px 12px;
  border-radius: var(--radius-sm);
  background: var(--signal-danger-soft);
  color: var(--signal-danger);
  font-size: 12.5px;
}

.submit-btn {
  width: 100%;
  padding: 10px;
  margin-top: 2px;
  font-size: 14px;
}

.demo-section {
  margin-top: 22px;
  padding-top: 18px;
  border-top: 1px solid var(--border-hairline);
}

.demo-head {
  font-size: 12px;
  font-weight: 500;
  color: var(--ink-muted);
  margin-bottom: 10px;
}

.demo-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.demo-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--border-hairline);
  background: var(--bg-canvas);
  cursor: pointer;
  text-align: left;
  transition: all 0.14s ease;
}

.demo-item:hover:not(:disabled) {
  border-color: var(--accent-primary);
  background: var(--accent-primary-soft);
}

.demo-info {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.demo-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
  display: flex;
  align-items: center;
  gap: 6px;
}

.demo-role {
  font-size: 11px;
  font-weight: 500;
  color: var(--accent-primary);
  background: var(--accent-primary-soft);
  padding: 1px 6px;
  border-radius: 4px;
}

.demo-dept {
  font-size: 11.5px;
  color: var(--ink-secondary);
}
</style>
