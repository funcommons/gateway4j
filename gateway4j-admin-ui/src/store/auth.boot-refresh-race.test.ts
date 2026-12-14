import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { setToken, getToken, setOnTokenRefresh, BusinessError, http } from '@/api/http'

/**
 * S30-U2-T：登录态启动刷新竞态（整页 F5 偶发被踢「登录状态已失效」）。
 *
 * 服务端口径（framework4j-accesstoken RefreshTokenService）：refresh token 一次性轮转
 * （Lua 原子 consumed+新 jti），重用即 poisonFamily+revokeFamily → 10211「全族撤销」，无宽限窗口。
 * 旧前端缺陷：
 *  (A) init() 闭包捕获调用时的 refresh token，瞬时失败重试时重发同一个已发值（可能已被消费）→ 重放；
 *  (B) init() 直调 doRefresh，不经拦截器的 tryRefreshToken 单飞 → boot 刷新与并发 401 刷新
 *      各发一次同一个旧 token（s28 trace：refresh ×2 一次过一次被踢）；
 *  (C) 拦截器通道自身重试同样可能重发「已发出但结果未确认」的旧 token。
 * 新契约：
 *  - 网络层失败（无信封，服务端是否已消费不可知）→ 本次页面生命周期内绝不再发同一个值；
 *  - 信封类失败（BusinessError，服务端已明确应答 = 轮转未完成）→ 允许原 token 重试（S13-U1 不回退）；
 *  - boot 刷新与拦截器 401 刷新共用同一条单飞通道（tryRefreshToken）；
 *  - 10211/10212/10210 属确定性死码（重试无益），恰 1 次即登出。
 * 每用例用不同的 refresh token 值（RT_x）：生命周期 guard 是 auth.ts 模块级状态，跨用例不重置。
 */

const storageMock = () => {
  const store = new Map<string, string>()
  return {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, String(v)),
    removeItem: (k: string) => void store.delete(k),
    clear: () => void store.clear(),
  }
}
const localStorageMock = storageMock()
const sessionStorageMock = storageMock()
Object.defineProperty(globalThis, 'localStorage', { value: localStorageMock, configurable: true })
Object.defineProperty(globalThis, 'sessionStorage', { value: sessionStorageMock, configurable: true })

const mocks = vi.hoisted(() => ({
  refreshToken: vi.fn(),
  listPermissions: vi.fn(),
  login: vi.fn()
}))

vi.mock('@/api/auth', () => ({
  refreshToken: mocks.refreshToken,
  listPermissions: mocks.listPermissions,
  login: mocks.login
}))

import { useAuthStore } from '@/store/auth'

const LOGIN_RESPONSE = {
  user_id: '1', username: 'admin', real_name: '管理员', roles: ['ROLE_ADMIN'],
  access_token: 'NEW_T', refresh_token: 'NEW_RT', expires_in: 7200
}

function deferred() {
  let ok!: () => void
  const p = new Promise<void>((res) => { ok = res })
  return { p, ok }
}

/** adapter 里读 Authorization（AxiosHeaders 兼容属性访问兜底） */
function readAuth(config: InternalAxiosRequestConfig): string {
  const h = config.headers as unknown as { get?: (k: string) => string; Authorization?: string }
  return h?.get?.('Authorization') ?? h?.Authorization ?? ''
}

/** 安装 /v1/probe 首攻 401、带 _retried 重放成功的 adapter；回显首攻/重放各自携带的 Bearer */
function installProbeAdapter() {
  const seen = { first: '', retry: '' }
  http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
    if ((config as { _retried?: boolean })._retried) {
      seen.retry = readAuth(config)
      return {
        data: { code: 0, message: 'ok', data: 'ok' }, status: 200, statusText: 'OK', headers: {}, config,
      } as never
    }
    seen.first = readAuth(config)
    throw new AxiosError('Request failed with status code 401', undefined, config, undefined, {
      data: { code: 10201, message: '登录已过期，请重新登录' }, status: 401, statusText: 'Unauthorized',
      headers: {}, config,
    } as never)
  }
  return seen
}

function bootStore(token: string) {
  const s = useAuthStore()
  s.token = token
  return s
}

beforeEach(() => {
  localStorageMock.clear()
  sessionStorageMock.clear()
  setActivePinia(createPinia())
  mocks.refreshToken.mockReset()
  mocks.listPermissions.mockReset().mockResolvedValue([])
  mocks.login.mockReset()
  window.history.replaceState({}, '', '/v2/overview')
})

afterEach(() => {
  vi.useRealTimers()
  delete (http.defaults as { adapter?: unknown }).adapter
  void setOnTokenRefresh // 保持真实回调（auth.ts 模块导入时注册），不做卸载
})

describe('S30-U2 — (a) boot 刷新网络层失败：绝不重发已发出的 refresh token', () => {
  it('第 1 发网络层失败（响应丢失，是否已消费不可知）→ 不重试重发，宁可登出（kicked 旗标置位）', async () => {
    localStorageMock.setItem('gw4j_refresh', 'RT_A')
    setToken('OLD_T_A')
    mocks.refreshToken
      .mockRejectedValueOnce(new Error('network error: response lost'))
      .mockResolvedValueOnce(LOGIN_RESPONSE) // 证明「哪怕重试能成功也不许重发」
    const s = bootStore('OLD_T_A')
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(mocks.refreshToken.mock.calls[0][0]).toBe('RT_A')
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })

  it('信封 10001（服务端已明确应答 = 轮转未完成）→ 允许原 token 重试并恢复（S13-U1 不回退）', async () => {
    localStorageMock.setItem('gw4j_refresh', 'RT_A2')
    setToken('OLD_T_A2')
    mocks.refreshToken
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(LOGIN_RESPONSE)
    const s = bootStore('OLD_T_A2')
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(2)
    expect(mocks.refreshToken.mock.calls[1][0]).toBe('RT_A2')
    expect(s.isLogin).toBe(true)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })
})

describe('S30-U2 — (b) boot 刷新与并发 401 共单飞：只刷一次、重试用新 token', () => {
  it('init 刷新在飞 + /v1/probe 401 → 同一刷新周期（恰 1 次调用），probe 以新 access token 重放', async () => {
    localStorageMock.setItem('gw4j_refresh', 'RT_B')
    setToken('OLD_T_B')
    const gate = deferred()
    mocks.refreshToken.mockImplementation(async () => {
      await gate.p
      return LOGIN_RESPONSE
    })
    const seen = installProbeAdapter()
    const s = bootStore('OLD_T_B')
    const pInit = s.init()
    const pProbe = http.get('/v1/probe').then((r) => r, (e) => e)
    // 等 probe 的 401 链路走到 join / 第二通道（几个宏任务足够，本地纯内存无真实 I/O）
    for (let i = 0; i < 5; i++) await new Promise((r) => setTimeout(r, 0))
    gate.ok()
    await Promise.all([pInit, pProbe])
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(mocks.refreshToken.mock.calls[0][0]).toBe('RT_B')
    expect(getToken()).toBe('NEW_T')
    expect(seen.retry).toBe('Bearer NEW_T')
    expect(s.isLogin).toBe(true)
    expect(s.user?.username).toBe('admin')
  })
})

describe('S30-U2 — (c) boot 刷新失败进退避期，期间并发 401 不得重发旧 token', () => {
  it('第 1 发网络层失败 → 800ms 退避窗口内 probe 401：全程只许发出一次 RT_C', async () => {
    vi.useFakeTimers()
    localStorageMock.setItem('gw4j_refresh', 'RT_C')
    setToken('OLD_T_C')
    mocks.refreshToken
      .mockRejectedValueOnce(new Error('network error: response lost'))
      .mockResolvedValueOnce(LOGIN_RESPONSE) // 修复前：probe 通道会立刻重发 RT_C
    installProbeAdapter()
    const s = bootStore('OLD_T_C')
    const pInit = s.init()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    const pProbe = http.get('/v1/probe').then((r) => r, (e) => e)
    await vi.advanceTimersByTimeAsync(799)
    // 800ms 退避未到：任何通道都不得已发出第二次 RT_C（旧实现 = probe 通道重发 → RED）
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    await Promise.all([pInit, pProbe])
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(mocks.refreshToken.mock.calls[0][0]).toBe('RT_C')
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })
})

describe('S30-U2 — (d) 服务端重放判定 10211（全族撤销）= 确定性死码，恰 1 次即登出', () => {
  it('信封 10211 → 零退避零重试直接登出 + kicked（重试只会再吃一发毒丸）', async () => {
    vi.useFakeTimers()
    localStorageMock.setItem('gw4j_refresh', 'RT_D')
    setToken('OLD_T_D')
    mocks.refreshToken.mockRejectedValue(new BusinessError(10211, 'refresh 已被使用，全族撤销'))
    const s = bootStore('OLD_T_D')
    // 不推进退避时钟即必须落定；若 10211 被当瞬时，sleep(800) 未决会挂死本用例
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
  })
})

describe('S30-U2 — (f) boot 成功后 permissions 被 abort：不触发额外刷新（回归钉）', () => {
  it('listPermissions 以 abort 形态失败 → init 静默容忍，refresh 恰 1 次、会话保持', async () => {
    localStorageMock.setItem('gw4j_refresh', 'RT_F')
    setToken('OLD_T_F')
    mocks.refreshToken.mockResolvedValue(LOGIN_RESPONSE)
    mocks.listPermissions.mockRejectedValue(
      Object.assign(new Error('request canceled'), { code: 'ERR_CANCELED' })
    )
    const s = bootStore('OLD_T_F')
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(true)
    expect(s.user?.username).toBe('admin')
    expect(getToken()).toBe('NEW_T')
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })
})
