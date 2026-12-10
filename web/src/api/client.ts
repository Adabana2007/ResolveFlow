import type { ApiResponse } from '@/types/api'

const TOKEN_STORAGE_KEY = 'resolveflow_access_token'
const USER_STORAGE_KEY = 'resolveflow_current_user'

export class ApiError extends Error {
  status: number
  errorCode?: string
  userMessage?: string
  traceId?: string

  constructor(
    message: string,
    status: number,
    errorCode?: string,
    userMessage?: string,
    traceId?: string,
  ) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.errorCode = errorCode
    this.userMessage = userMessage
    this.traceId = traceId
  }
}

export function getStoredToken(): string | null {
  return localStorage.getItem(TOKEN_STORAGE_KEY)
}

export function setStoredSession(token: string, userJson: string): void {
  localStorage.setItem(TOKEN_STORAGE_KEY, token)
  localStorage.setItem(USER_STORAGE_KEY, userJson)
}

export function getStoredUserJson(): string | null {
  return localStorage.getItem(USER_STORAGE_KEY)
}

export function clearStoredSession(): void {
  localStorage.removeItem(TOKEN_STORAGE_KEY)
  localStorage.removeItem(USER_STORAGE_KEY)
}

export async function apiRequest<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = getStoredToken()
  const headers = new Headers(init.headers)
  if (!headers.has('Content-Type') && init.body) {
    headers.set('Content-Type', 'application/json')
  }
  if (token) {
    headers.set('Authorization', `Bearer ${token}`)
  }

  const response = await fetch(path, { ...init, headers })

  if (response.status === 401 && !path.includes('/api/v1/auth/login')) {
    clearStoredSession()
    if (window.location.pathname !== '/login') {
      window.location.href = '/login'
    }
    throw new ApiError('登录态已过期，请重新登录', 401, 'UNAUTHORIZED', '登录态已过期，请重新登录')
  }

  const payload = (await response.json().catch(() => null)) as ApiResponse<T> | null
  if (!response.ok || !payload || !payload.success) {
    const userMsg =
      payload?.userMessage ||
      payload?.errorMessage ||
      (response.status === 403
        ? '当前角色无权执行该操作'
        : response.status === 409
          ? '操作冲突，请刷新最新状态后重试'
          : `请求失败 (${response.status})`)
    throw new ApiError(
      payload?.errorMessage || userMsg,
      response.status,
      payload?.errorCode,
      userMsg,
      payload?.traceId,
    )
  }

  return payload.data
}
