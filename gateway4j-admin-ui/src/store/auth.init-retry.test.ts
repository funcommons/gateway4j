import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import fs from 'fs'
import path from 'path'
import { BusinessError } from '@/api/http'

/**
 * S13-U1-T（主 agent 审查补充）：会话恢复路径 auth.init() 的刷新重试。
 *
 * 现状：init() 里 doRefresh 失败 → catch { this.logout() } —— 后端瞬时故障恰好最爱
 * 发生在「空闲后第一次加载」，用户按 F5 就被静默登出，与拦截器路径是同一个用户症状。
 * 裁决：
 *  - init 的会话恢复调用复用 api/http.ts 的刷新重试外壳（同一套分类与退避，不复制第二份）：
 *    瞬时故障（5xx / 网络错误与超时 / 非鉴权类业务码如 10001）重试最多再加 2 次
 *    （约 800ms / 1600ms）；确定性鉴权失败（刷新请求本身 401 / 10200 / 10201 / 10205）
 *    立即登出；重试耗尽才登出。
 *  - 耗尽登出与拦截器口径一致：不在登录页就置 KICKED_KEY，登录页给出「登录状态已失效」
 *    可见提示。
 *  - listPermissions() 维持原样（已有静默容忍）。
 *  - 无存量 refresh token：维持现状直接登出且【不置旗标】——它是「未记住登录」的正常
 *    会话终点（浏览器关闭即失效的会话），不是故障或异常踢出，提示反而是噪音。
 * S30-U2 追记：init 改走 tryRefreshToken 单飞（与拦截器同通道）；网络层无信封失败
 * 因 refresh token 一次性轮转（重用 = 全族撤销）不再重发旧 token，只发一次即放弃——
 * 瞬时重试语义保留给信封类失败（服务端已明确应答 = 轮转未完成）。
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

beforeEach(() => {
  localStorageMock.clear()
  sessionStorageMock.clear()
  setActivePinia(createPinia())
  mocks.refreshToken.mockReset().mockResolvedValue(LOGIN_RESPONSE)
  mocks.listPermissions.mockReset().mockResolvedValue([])
  localStorageMock.setItem('gw4j_refresh', 'RT')
  // 默认非登录页：耗尽登出才置 kicked 旗标
  window.history.replaceState({}, '', '/v2/overview')
})

afterEach(() => {
  vi.useRealTimers()
})

describe('auth.init — 刷新重试复用契约（S13-U1，判定与退避不复制第二份）', () => {
  it('init 的恢复调用走 api/http.ts 的 tryRefreshToken 单飞（S30-U2 起与拦截器同一通道；不自带退避常量/鉴权码表）', () => {
    const raw = fs.readFileSync(path.resolve(__dirname, 'auth.ts'), 'utf-8')
    // 剥掉注释（块 + 行）再断言：文档注释里提及码表不算复制实现
    const src = raw.replace(/\/\*[\s\S]*?\*\//g, '').split('\n').filter((l) => !l.trim().startsWith('//')).join('\n')
    expect(src).toMatch(/tryRefreshToken\(/)
    expect(src).not.toMatch(/withRefreshRetry\(/) // S30-U2：重试引擎只在 http.ts 通道内，init 不再自包一层
    expect(src).not.toMatch(/1600/) // 退避常量不得复制第二份
    expect(src).not.toMatch(/10200|10205/) // 鉴权分类码表不得复制第二份
    expect(src).not.toMatch(/isDeterministicAuthFailure/) // 分类函数不得复制第二份
  })
})

describe('auth.init — 瞬时故障重试后恢复成功（不登出）', () => {
  it('无信封网络层失败（响应丢失，是否已消费不可知）→ S30-U2 生命周期 guard：恰 1 次即登出 + kicked，绝不重发旧 token', async () => {
    // 旧行为（S13-U1 时点）：普通 Error 也退避重试（重发同一个 refresh token）。
    // S30-U2 有意改变：refresh token 一次性轮转 + 重用即全族撤销，网络层失败后
    // 「服务端是否已消费」不可知，重发 = 赌命 —— 改为只发一次、放弃本次恢复；
    // 信封类失败（服务端已明确应答 = 轮转未完成）仍按瞬时重试（见下一用例）。
    localStorageMock.setItem('gw4j_refresh', 'RT')
    mocks.refreshToken
      .mockRejectedValueOnce(new Error('network error: response lost'))
      .mockResolvedValueOnce(LOGIN_RESPONSE) // 哪怕重试能成功也不许重发
    const s = useAuthStore()
    s.token = 'OLD_T'
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(mocks.refreshToken.mock.calls[0][0]).toBe('RT')
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })

  it('信封 code=10001（系统繁忙）瞬时失败 → 同样重试后恢复', async () => {
    let first = true
    mocks.refreshToken.mockImplementation(async () => {
      if (first) { first = false; throw new BusinessError(10001, '系统繁忙') }
      return LOGIN_RESPONSE
    })
    const s = useAuthStore()
    s.token = 'OLD_T'
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(2)
    expect(s.isLogin).toBe(true)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })
})

describe('auth.init — 瞬时耗尽才登出 + 与拦截器同口径置旗标', () => {
  it('连续瞬时失败 3 次 → 登出（token/refresh token 清空）+ kicked 旗标置位', async () => {
    vi.useFakeTimers()
    // S30-U2：耗尽型用例改用信封 10001（服务端明确应答 = 轮转未完成，允许原 token 重试）——
    // 网络层无信封失败在生命周期 guard 下只发一次，进不了耗尽路径
    mocks.refreshToken.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const s = useAuthStore()
    s.token = 'OLD_T'
    localStorageMock.setItem('gw4j_refresh', 'RT')
    const p = s.init()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(799)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1) // 800ms 退避未到
    await vi.advanceTimersByTimeAsync(1)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1599)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(2) // 1600ms 退避未到
    await vi.advanceTimersByTimeAsync(1)
    expect(mocks.refreshToken).toHaveBeenCalledTimes(3)
    await vi.advanceTimersByTimeAsync(50)
    await p
    expect(s.token).toBe('')
    expect(s.isLogin).toBe(false)
    expect(localStorageMock.getItem('gw4j_refresh')).toBeNull()
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })

  it('已在 /login 时耗尽登出：清会话但不置旗标（与拦截器口径一致）', async () => {
    vi.useFakeTimers()
    window.history.replaceState({}, '', '/login')
    mocks.refreshToken.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const s = useAuthStore()
    s.token = 'OLD_T'
    localStorageMock.setItem('gw4j_refresh', 'RT')
    const p = s.init()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await p
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })
})

describe('auth.init — 确定性鉴权失败立即登出（不重试）', () => {
  it.each([10201, 10200, 10205])('信封 code=%i → 恰 1 次刷新即登出 + kicked 旗标', async (code) => {
    mocks.refreshToken.mockRejectedValue(new BusinessError(code, '鉴权失败'))
    const s = useAuthStore()
    s.token = 'OLD_T'
    localStorageMock.setItem('gw4j_refresh', 'RT')
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })

  it('无信封裸 401（Error.status=401）→ 恰 1 次刷新即登出', async () => {
    mocks.refreshToken.mockRejectedValue(Object.assign(new Error('Request failed with status code 401'), { status: 401 }))
    const s = useAuthStore()
    s.token = 'OLD_T'
    localStorageMock.setItem('gw4j_refresh', 'RT')
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })
})

describe('auth.init — 无存量 refresh token：维持现状（直接登出、不置旗标）', () => {
  it('无 gw4j_refresh → 不发刷新请求直接登出、零旗标（未记住登录的正常会话终点，非故障踢出）', async () => {
    localStorageMock.removeItem('gw4j_refresh')
    const s = useAuthStore()
    s.token = 'ORPHAN_T'
    await s.init()
    expect(mocks.refreshToken).not.toHaveBeenCalled()
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })
})

// ══ S14-U3-T：信封 10001（系统繁忙）全周期钉死 —— 后端瞬时故障有 HTTP 500+信封（形态 A，
// 拦截器把 code 透传成 BusinessError）与 HTTP 200+信封（形态 B，envelope() 抛 BusinessError）
// 两种形态，经 api/auth.refreshToken（envelope）后在 store 层汇合为同一 BusinessError(10001)
// —— 两形态的汇合由 src/api/http.transient-retry.test.ts 以真实拦截器+adapter 实驱钉死。
describe('auth.init — 信封 10001 全周期（S14-U3）：重试 2 次后恢复 / 耗尽才登出', () => {
  it('10001 连续失败 2 次 → 第 3 次成功：会话恢复、无 kicked 旗标（约 800+1600ms 退避）', async () => {
    vi.useFakeTimers()
    mocks.refreshToken
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(LOGIN_RESPONSE)
    const s = useAuthStore()
    s.token = 'OLD_T'
    const p = s.init()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await p
    expect(mocks.refreshToken, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(s.token).toBe('NEW_T')
    expect(s.user?.username).toBe('admin')
    expect(s.isLogin).toBe(true)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBeNull()
  })

  it('10001 连续 3 次 → 耗尽登出 + kicked 旗标（10001 全程按瞬时，绝不提前放弃/误判鉴权失败）', async () => {
    vi.useFakeTimers()
    mocks.refreshToken.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const s = useAuthStore()
    s.token = 'OLD_T'
    const p = s.init()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await p
    expect(mocks.refreshToken).toHaveBeenCalledTimes(3)
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })
})

// ══ S14-U3 追补：10207 令牌格式错误入确定性码表（见 http.ts AUTH_REFRESH_FAILURE_CODES）。
describe('auth.init — 10207 令牌格式错误：确定性鉴权失败立即登出（S14-U3 追补）', () => {
  it('信封 code=10207 → 恰 1 次刷新即登出 + kicked 旗标（不重试、零退避）', async () => {
    vi.useFakeTimers()
    mocks.refreshToken.mockRejectedValue(new BusinessError(10207, '令牌格式错误'))
    const s = useAuthStore()
    s.token = 'OLD_T'
    localStorageMock.setItem('gw4j_refresh', 'RT')
    // 不推进退避时钟即必须落定；若 10207 被当瞬时，sleep(800) 未决会挂死本用例
    await s.init()
    expect(mocks.refreshToken).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(false)
    expect(sessionStorageMock.getItem('gw4j_kicked')).toBe('1')
  })
})
