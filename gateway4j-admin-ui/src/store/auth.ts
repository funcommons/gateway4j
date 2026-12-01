import { defineStore } from 'pinia'
import { getToken, setToken, setOnTokenRefresh, withRefreshRetry, withTransientRetry, markKickedIfNotOnLogin } from '@/api/http'
import { login, refreshToken as doRefresh, listPermissions } from '@/api/auth'
import type { LoginResponse } from '@/api/auth'

function getRefreshToken(): string | null {
  return localStorage.getItem('gw4j_refresh') ?? sessionStorage.getItem('gw4j_refresh')
}

function setRefreshToken(token: string, remember: boolean) {
  localStorage.removeItem('gw4j_refresh')
  sessionStorage.removeItem('gw4j_refresh')
  if (remember) localStorage.setItem('gw4j_refresh', token)
  else sessionStorage.setItem('gw4j_refresh', token)
}

function removeRefreshToken() {
  localStorage.removeItem('gw4j_refresh')
  sessionStorage.removeItem('gw4j_refresh')
}

/** P2-9：本会话「已改密」标记 key（横幅消除的本地记忆，下次登录以后端字段为准） */
const PWD_CHANGED_KEY = 'gw4j_pwd_changed'

export const useAuthStore = defineStore('auth', {
  state: () => ({
    token: getToken() ?? '',
    user: null as null | { id: string; username: string; real_name?: string; roles: string[] },
    permissions: [] as Array<{ permission_code: string; permission_name: string; resource_type: string }>,
    remember: true,
    /**
     * P2-9 弱口令横幅：登录响应 password_stale===true 时置位（缺省 false 非阻断）。
     * 本地改密成功后由 markPasswordChanged() 就地消除（sessionStorage 记忆本会话，
     * 下次登录以后端响应字段为准）。
     */
    passwordStale: false
  }),
  getters: {
    isLogin: (s) => !!s.token,
    hasRole: (s) => (code: string) => (s.user?.roles ?? []).includes(code),
    /** 横幅可见 = 响应声明弱口令 且 本会话未记录「已改密」 */
    showPasswordStaleBanner: (s) => s.passwordStale && sessionStorage.getItem(PWD_CHANGED_KEY) !== '1'
  },
  actions: {
    applyPasswordStale(v: unknown) {
      // 契约：缺省 false 非阻断。字段缺省（undefined）时保持现状（旧后端 refresh 不带该字段，
      // 不应清掉登录时已置位的横幅）；显式 true/false 才覆盖。
      if (typeof v === 'boolean') this.passwordStale = v
    },
    markPasswordChanged() {
      // 本地记录已改状态：横幅立即消失；sessionStorage 会话内防刷新复活
      this.passwordStale = false
      try { sessionStorage.setItem(PWD_CHANGED_KEY, '1') } catch { /* 隐私模式等场景静默 */ }
    },
    /**
     * S13-U1（主 agent 审查补充）：会话恢复的刷新调用复用 api/http.ts 的
     * withRefreshRetry（与拦截器刷新周期同一套分类与退避）—— 后端瞬时故障恰最爱发生在
     * 「空闲后第一次加载」，用户按 F5 不再被静默登出：瞬时（5xx / 网络错误 / 非鉴权业务码
     * 如 10001）退避重试至多再加 2 次；确定性鉴权失败（刷新请求本身 401 / 10200 / 10201 /
     * 10205）立即登出；重试耗尽才登出，且与拦截器同口径：不在登录页就置 KICKED_KEY，
     * 登录页给出「登录状态已失效」可见提示（守卫按 isLogin 走 SPA 重定向，无需硬跳）。
     * 无存量 refresh token：维持现状直接登出、不置旗标（未记住登录的正常会话终点，
     * 非故障踢出，提示反而噪音）。listPermissions 维持原有静默容忍。
     */
    async init() {
      if (!this.token || this.user) return
      const refresh = getRefreshToken()
      if (!refresh) { this.logout(); return }
      this.remember = !!localStorage.getItem('gw4j_refresh')
      const r = await withRefreshRetry(async () => (await doRefresh(refresh)) as unknown as LoginResponse)
      if (!r) {
        this.logout()
        markKickedIfNotOnLogin()
        return
      }
      try {
        this.token = r.access_token
        this.user = { id: r.user_id, username: r.username, real_name: r.real_name, roles: r.roles ?? [] }
        this.applyPasswordStale((r as any).password_stale)
        setToken(r.access_token)
        setRefreshToken(r.refresh_token, this.remember)
      } catch {
        // 刷新成功但本地落库失败（隐私模式等）：与旧口径一致按登出处理，不置旗标
        this.logout()
        return
      }
      try {
        this.permissions = await listPermissions()
      } catch { /* allow missing */ }
    },
    async doLogin(username: string, password: string, remember = true) {
      // S15-U4-3：登录瞬时失败自动重试 —— 信封 10001（两形态）/ 裸 5xx / 网络错误先退避重试
      // 至多 2 次（800/1600ms，withTransientRetry 同一引擎）；确定性码（10201 密码错误、
      // 10200/10205/10207 鉴权类等）不重试立即上抛。重试在 store action 内完成，Login.vue
      // 只 await —— 失败条只在重试耗尽后才可能出现。
      const r = (await withTransientRetry(() => login(username, password))) as unknown as LoginResponse
      this.token = r.access_token
      this.user = { id: r.user_id, username: r.username, real_name: r.real_name, roles: r.roles ?? [] }
      this.remember = remember
      this.applyPasswordStale((r as any).password_stale)
      setToken(r.access_token)
      setRefreshToken(r.refresh_token, remember)
      try {
        this.permissions = await listPermissions()
      } catch { /* allow missing */ }
    },
    // S15-U4-5：原 refresh() action 已删除 —— 全仓 grep（含 http.ts 拦截器 / 组件 / 测试）
    // 无生产调用方：拦截器刷新走模块级 setOnTokenRefresh 回调（文件尾），会话恢复走 init()
    // （内含 withRefreshRetry + applyPasswordStale），页面无一处引用。死代码勿再引回。
    async refreshPermissions() {
      try {
        this.permissions = await listPermissions()
      } catch { /* keep existing permissions on failure */ }
    },
    logout() {
      this.token = ''
      this.user = null
      this.permissions = []
      this.passwordStale = false
      try { sessionStorage.removeItem(PWD_CHANGED_KEY) } catch { /* 静默 */ }
      setToken(null)
      removeRefreshToken()
    }
  }
})

// S13-U1：刷新回调契约升级 —— 失败【上抛】而非吞成 null，api/http.ts 的刷新周期据此
// 区分「瞬时故障（5xx / 10001 等）→ 退避重试」与「确定性鉴权失败（401 / 10200 / 10201 /
// 10205）→ 立即登出」；无存量 refresh token 仍返回 null（确定性，不重试）。
setOnTokenRefresh(async () => {
  const refresh = getRefreshToken()
  if (!refresh) return null
  const r = (await doRefresh(refresh)) as unknown as LoginResponse
  const auth = useAuthStore()
  auth.token = r.access_token
  setToken(r.access_token)
  setRefreshToken(r.refresh_token, auth.remember)
  return r.access_token
})
