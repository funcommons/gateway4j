import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { http, getToken, setToken, setOnTokenRefresh, BusinessError } from './http'

/**
 * S13-U1-T：刷新 token 的瞬时故障重试（契约 docs/archive/ui-v2/实施契约.md §11 S13-U1）。
 *
 * 背景（实拍 2026-11-25）：本机后端偶发瞬时故障（刷新接口 HTTP 500 或信封 code:10001
 * 系统繁忙）时，用户被直接登出、表单内容全丢。票面裁决：
 *  - 瞬时故障（HTTP 5xx / 网络错误与超时 / 信封 10001 等非鉴权业务码）→ 重试刷新，
 *    最多再加 2 次，退避约 800ms / 1600ms；期间保持单飞（并发请求等待同一次刷新）。
 *  - 确定性鉴权失败（刷新请求本身 401 / 10200 / 10201 / 10205）→ 维持现状立即登出。
 *  - 重试耗尽才登出；登出前不在登录页 → 置 gw4j_kicked 旗标（Login 页可见提示）。
 *  - 既有死锁护栏不回归：refresh 请求自身的 401 绝不再进 tryRefreshToken。
 *
 * 本文件用真实拦截器 + 自定义 adapter 驱动；刷新回调为受控桩（同 store/auth.ts 的
 * 新契约：失败抛错、成功返回新 token），刷新端点调用次数 = 桩调用次数。
 */

// 本项目 jsdom 环境不提供可用 localStorage（同 http.refresh-deadlock.test.ts 惯例），装 Map 桩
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

const REFRESH_PATH = '/v1/auth/refresh'
const KICKED_KEY = 'gw4j_kicked'

let refreshCalls = 0
let refreshBehavior: () => Promise<string> = async () => 'tok2'

/** 安装刷新回调桩：契约 = 失败抛错 / 成功返回新 token（store/auth.ts 同构） */
function installRefresh(fn?: () => Promise<string>) {
  refreshCalls = 0
  if (fn) refreshBehavior = fn
  setOnTokenRefresh(async () => {
    refreshCalls++
    const tok = await refreshBehavior()
    if (tok) setToken(tok) // 同 store/auth.ts 真实回调：成功即持久化新 token
    return tok
  })
}

function axios401(config: InternalAxiosRequestConfig) {
  return new AxiosError('Request failed with status code 401', undefined, config, undefined, {
    data: { code: 10201, message: '登录已过期，请重新登录' },
    status: 401,
    statusText: 'Unauthorized',
    headers: {},
    config,
  } as never)
}

/** 业务请求首攻一律 401；带 _retried 的重放请求返回成功信封 */
function installAdapter() {
  http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
    if ((config as { _retried?: boolean })._retried) {
      return {
        data: { code: 0, message: 'ok', data: `ok:${config.url}` },
        status: 200,
        statusText: 'OK',
        headers: {},
        config,
      } as never
    }
    throw axios401(config)
  }
}

const settled = (p: Promise<unknown>) => p.then(() => 'ok' as const, (e) => e)
const passthrough = (p: Promise<unknown>) => p.then((v) => v, (e) => e)

beforeEach(() => {
  localStorageMock.clear()
  sessionStorageMock.clear()
  setToken('tok1')
  localStorage.setItem('gw4j_refresh', 'r1')
  refreshBehavior = async () => 'tok2'
  installAdapter()
  // 默认落在非登录页：登出路径才会置 kicked 旗标
  window.history.replaceState({}, '', '/v2/overview')
})

afterEach(() => {
  vi.useRealTimers()
  setOnTokenRefresh(null)
})

describe('http.ts — 刷新瞬时故障重试（S13-U1）', () => {
  it('瞬时失败 1 次（普通 Error）→ 自动重试成功：原请求以新 token 重发，不登出', async () => {
    let first = true
    installRefresh(async () => {
      if (first) { first = false; throw new Error('HTTP 500') }
      return 'tok2'
    })
    const r = await passthrough(http.get('/v1/routes'))
    expect(refreshCalls).toBe(2) // 1 失败 + 1 成功，无多余刷新
    expect(r).toEqual({ code: 0, message: 'ok', data: 'ok:/v1/routes' })
    expect(getToken()).toBe('tok2') // 新 token 落库，未被登出
    expect(sessionStorage.getItem(KICKED_KEY)).toBeNull()
  })

  it('信封 code=10001（系统繁忙）→ 同样瞬时重试后成功', async () => {
    let first = true
    installRefresh(async () => {
      if (first) { first = false; throw new BusinessError(10001, '系统繁忙') }
      return 'tok2'
    })
    const r = await passthrough(http.get('/v1/routes'))
    expect(refreshCalls).toBe(2)
    expect(r).toEqual({ code: 0, message: 'ok', data: 'ok:/v1/routes' })
    expect(getToken()).toBe('tok2')
  })

  it('网络错误（AxiosError 无 response）→ 重试后成功', async () => {
    let first = true
    installRefresh(async () => {
      if (first) { first = false; throw new AxiosError('Network Error') }
      return 'tok2'
    })
    await passthrough(http.get('/v1/routes'))
    expect(refreshCalls).toBe(2)
    expect(getToken()).toBe('tok2')
  })

  it('重试耗尽（连续瞬时失败 3 次）→ 才登出：token 清空 + kicked 旗标置位', async () => {
    vi.useFakeTimers()
    installRefresh(async () => { throw new Error('HTTP 500') })
    const p = settled(http.get('/v1/routes'))
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await p
    expect(refreshCalls).toBe(3) // 1 首发 + 2 重试，耗尽即止
    expect(getToken()).toBeNull()
    expect(sessionStorage.getItem(KICKED_KEY)).toBe('1')
  })

  it('退避节奏：约 800ms 后第 2 次尝试、再约 1600ms 后第 3 次尝试', async () => {
    vi.useFakeTimers()
    installRefresh(async () => { throw new Error('HTTP 500') })
    const p = settled(http.get('/v1/routes'))
    await vi.advanceTimersByTimeAsync(0)
    expect(refreshCalls).toBe(1)
    await vi.advanceTimersByTimeAsync(799)
    expect(refreshCalls).toBe(1) // 800ms 退避未到，不提前重试
    await vi.advanceTimersByTimeAsync(1)
    expect(refreshCalls).toBe(2)
    await vi.advanceTimersByTimeAsync(1599)
    expect(refreshCalls).toBe(2) // 1600ms 退避未到，不提前重试
    await vi.advanceTimersByTimeAsync(1)
    expect(refreshCalls).toBe(3)
    await vi.advanceTimersByTimeAsync(50)
    await p
    expect(getToken()).toBeNull()
  })
})

describe('http.ts — 确定性鉴权失败立即登出（不重试）', () => {
  it.each([10200, 10201, 10205])('信封 code=%i → 仅刷新 1 次即登出 + kicked 旗标', async (code) => {
    installRefresh(async () => { throw new BusinessError(code, '鉴权失败') })
    await settled(http.get('/v1/routes'))
    expect(refreshCalls).toBe(1)
    expect(getToken()).toBeNull()
    expect(sessionStorage.getItem(KICKED_KEY)).toBe('1')
  })

  it('无信封裸 401（Error.status=401）→ 立即登出不重试', async () => {
    installRefresh(async () => {
      throw Object.assign(new Error('Request failed with status code 401'), { status: 401 })
    })
    await settled(http.get('/v1/routes'))
    expect(refreshCalls).toBe(1)
    expect(getToken()).toBeNull()
  })

  it('回调返回 null（无存量 refresh token）→ 不重试直接登出', async () => {
    installRefresh(async () => null as unknown as string)
    await settled(http.get('/v1/routes'))
    expect(refreshCalls).toBe(1)
    expect(getToken()).toBeNull()
  })

  it('已在 /login 时登出：token 清空但不置 kicked 旗标（不重复打扰）', async () => {
    window.history.replaceState({}, '', '/login')
    installRefresh(async () => { throw new BusinessError(10201, '登录已过期') })
    await settled(http.get('/v1/routes'))
    expect(getToken()).toBeNull()
    expect(sessionStorage.getItem(KICKED_KEY)).toBeNull()
  })
})

describe('http.ts — 单飞：并发 401 等待同一次刷新周期', () => {
  it('三请求并发 401 + 刷新瞬时失败一次 → 刷新共 2 次（非 6），三请求全部恢复', async () => {
    let first = true
    installRefresh(async () => {
      if (first) { first = false; throw new Error('HTTP 500') }
      return 'tok2'
    })
    const [a, b, c] = await Promise.all([
      passthrough(http.get('/v1/a')),
      passthrough(http.get('/v1/b')),
      passthrough(http.get('/v1/c')),
    ])
    expect(refreshCalls).toBe(2)
    expect(a).toEqual({ code: 0, message: 'ok', data: 'ok:/v1/a' })
    expect(b).toEqual({ code: 0, message: 'ok', data: 'ok:/v1/b' })
    expect(c).toEqual({ code: 0, message: 'ok', data: 'ok:/v1/c' })
    expect(getToken()).toBe('tok2')
  })

  it('并发 + 耗尽：整组共享同一次刷新周期（3 次尝试而非 9），登出一次到位', async () => {
    vi.useFakeTimers()
    installRefresh(async () => { throw new Error('HTTP 500') })
    const ps = Promise.all([
      settled(http.get('/v1/a')),
      passthrough(http.get('/v1/b')),
      passthrough(http.get('/v1/c')),
    ])
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await ps
    expect(refreshCalls).toBe(3)
    expect(getToken()).toBeNull()
    expect(sessionStorage.getItem(KICKED_KEY)).toBe('1')
  })
})

describe('http.ts — 死锁护栏不回归（S13-U1 改动不得破坏既有修复）', () => {
  it('refresh 端点自身 401 → 不进刷新流程（回调零调用），promise 落定 reject', async () => {
    installRefresh(async () => 'tok2')
    // refresh 端点适配为 401（带信封 10201）——isRefreshCall 守卫必须拦住重入
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      throw axios401(config)
    }
    const err = await settled(http.post(REFRESH_PATH, { refresh_token: 'stale' }))
    expect(refreshCalls).toBe(0) // 重入即死锁：回调一次都不许被调
    expect(err).toBeInstanceOf(BusinessError)
    // 注：isRefreshCall 路径不触发拦截器登出（token 清理发生在 store/auth.ts init() 的
    // catch → logout()），拦截器只负责「不重入 + reject」，与既有死锁修复契约一致
  })
})

// ══ S14-U3 追补：10207 令牌格式错误（framework4j accesstoken 运行时码，admin 2026-11-30
// 日志实拍 `[认证异常] code=10207, message=令牌格式错误`）是确定性鉴权失败，加入码表后
// 刷新链必须「仅 1 次即登出、零退避」——不得当瞬时故障白等 800/1600ms 再登出。
describe('http.ts — 10207 令牌格式错误：确定性鉴权失败立即登出（S14-U3 追补）', () => {
  it('刷新桩抛 BusinessError(10207) → 恰 1 次刷新即登出 + kicked 旗标（不推进退避时钟即落定 = 零重试）', async () => {
    vi.useFakeTimers()
    installRefresh(async () => { throw new BusinessError(10207, '令牌格式错误') })
    const p = settled(http.get('/v1/routes'))
    // 若 10207 被误判瞬时，此处会卡在 800ms 退避上永不落定（用例超时失败）
    await p
    expect(refreshCalls).toBe(1)
    expect(getToken()).toBeNull()
    expect(sessionStorage.getItem(KICKED_KEY)).toBe('1')
    // 时钟零推进兜底断言：耗尽型瞬时失败需要 2400ms+，这里连 1ms 都没走
    await vi.advanceTimersByTimeAsync(0)
    expect(refreshCalls).toBe(1)
  })
})
