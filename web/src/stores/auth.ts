import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { clearStoredSession, getStoredToken, getStoredUserJson, setStoredSession } from '@/api/client'
import { fetchMeApi, loginApi, registerCustomerApi } from '@/api/endpoints'
import type { CurrentUserVO } from '@/types/api'

export interface ToastItem {
  id: number
  kind: 'ok' | 'warn' | 'danger' | 'info'
  message: string
}

export const useToastStore = defineStore('toast', () => {
  const items = ref<ToastItem[]>([])
  let seq = 1

  function push(message: string, kind: ToastItem['kind'] = 'info', durationMs = 3400) {
    const id = seq++
    items.value.push({ id, kind, message })
    window.setTimeout(() => {
      items.value = items.value.filter((item) => item.id !== id)
    }, durationMs)
  }

  return { items, push }
})

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(getStoredToken())
  const user = ref<CurrentUserVO | null>(parseStoredUser())

  const isAuthenticated = computed(() => Boolean(token.value && user.value))
  const isStaff = computed(() => {
    const role = user.value?.role
    return role === 'L1_AGENT' || role === 'L2_EXPERT' || role === 'ADMIN'
  })
  const canApproveAndPublish = computed(() => {
    const role = user.value?.role
    return role === 'L2_EXPERT' || role === 'ADMIN'
  })
  const isAdmin = computed(() => user.value?.role === 'ADMIN')

  async function login(tenantCode: string, username: string, password: string) {
    const res = await loginApi({ tenantCode, username, password })
    token.value = res.accessToken
    user.value = res.user
    setStoredSession(res.accessToken, JSON.stringify(res.user))
    return res
  }

  async function registerCustomer(payload: {
    tenantCode: string
    username: string
    displayName: string
    password: string
  }) {
    const res = await registerCustomerApi(payload)
    token.value = res.accessToken
    user.value = res.user
    setStoredSession(res.accessToken, JSON.stringify(res.user))
    return res
  }

  async function refreshMe() {
    if (!token.value) return
    const me = await fetchMeApi()
    user.value = me
    setStoredSession(token.value, JSON.stringify(me))
  }

  function logout() {
    token.value = null
    user.value = null
    clearStoredSession()
  }

  return {
    token,
    user,
    isAuthenticated,
    isStaff,
    canApproveAndPublish,
    isAdmin,
    login,
    registerCustomer,
    refreshMe,
    logout,
  }
})

function parseStoredUser(): CurrentUserVO | null {
  const raw = getStoredUserJson()
  if (!raw) return null
  try {
    return JSON.parse(raw) as CurrentUserVO
  } catch {
    return null
  }
}
