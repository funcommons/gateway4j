import { defineStore } from 'pinia'
import { getToken, setToken, setOnTokenRefresh, withTransientRetry, markKickedIfNotOnLogin, tryRefreshToken, BusinessError } from '@/api/http'
import { login, refreshToken as doRefresh } from '@/api/auth'
import type { LoginResponse } from '@/api/auth'

let _sentRefreshUnknown: string | null = null

function getRefreshToken(): string | null {
  return localStorage.getItem('gw4j_refresh') ?? sessionStorage.getItem('gw4j_refresh')
}

function setRefreshToken(token: string, remember: boolean) {
  _sentRefreshUnknown = null
  localStorage.removeItem('gw4j_refresh')
  sessionStorage.removeItem('gw4j_refresh')
  if (remember) localStorage.setItem('gw4j_refresh', token)
  else sessionStorage.setItem('gw4j_refresh', token)
}

function removeRefreshToken() {
  _sentRefreshUnknown = null
  localStorage.removeItem('gw4j_refresh')
  sessionStorage.removeItem('gw4j_refresh')
}

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: getToken() ?? '',
    user: null as null | { id: string; username: string; real_name?: string; roles: string[] },
    remember: true
  }),
  getters: {
    isLogin: (s) => !!s.token,
    hasRole: (s) => (code: string) => (s.user?.roles ?? []).includes(code)
  },
  actions: {
    async init() {
      if (!this.token || this.user) return
      if (!getRefreshToken()) { this.logout(); return }
      this.remember = !!localStorage.getItem('gw4j_refresh')
      const r = (await tryRefreshToken()) as unknown as LoginResponse | null
      if (!r) {
        this.logout()
        markKickedIfNotOnLogin()
        return
      }
      try {
        this.token = r.access_token
        this.user = { id: r.user_id, username: r.username, real_name: r.real_name, roles: r.roles ?? ['ROLE_ADMIN'] }
        setToken(r.access_token)
        setRefreshToken(r.refresh_token, this.remember)
      } catch {
        this.logout()
      }
    },
    async doLogin(username: string, password: string, remember = true) {
      const r = (await withTransientRetry(() => login(username, password))) as unknown as LoginResponse
      this.token = r.access_token
      this.user = { id: r.user_id, username: r.username, real_name: r.real_name, roles: r.roles ?? ['ROLE_ADMIN'] }
      this.remember = remember
      setToken(r.access_token)
      setRefreshToken(r.refresh_token, remember)
    },
    logout() {
      this.token = ''
      this.user = null
      setToken(null)
      removeRefreshToken()
    }
  }
})

setOnTokenRefresh(async () => {
  const refresh = getRefreshToken()
  if (!refresh) return null
  if (refresh === _sentRefreshUnknown) return null
  _sentRefreshUnknown = refresh
  try {
    const r = (await doRefresh(refresh)) as unknown as LoginResponse
    _sentRefreshUnknown = null
    const auth = useAuthStore()
    auth.token = r.access_token
    setToken(r.access_token)
    setRefreshToken(r.refresh_token, auth.remember)
    return r
  } catch (e) {
    if (e instanceof BusinessError) _sentRefreshUnknown = null
    throw e
  }
})
