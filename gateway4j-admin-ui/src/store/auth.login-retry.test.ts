import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import fs from 'fs'
import path from 'path'
import { BusinessError } from '@/api/http'

/**
 * S15-U4-3-T：登录瞬时失败自动重试（契约 §13 S15-B4/U4-3；S13 遗留池「登录接口瞬时失败
 * （10001）自动重试」收口）。
 *
 * 口径：
 *  - store.doLogin 内完成重试（withTransientRetry，800/1600ms 既有引擎）——视图（Login.vue）
 *    只 await，失败条只在重试耗尽后才可能出现；
 *  - 瞬时失败（信封 10001 两形态 / 裸 5xx / 网络错误）重试至多 2 次，成功即正常登录；
 *  - 确定性码（10201 密码/过期、10200/10205/10207 等 isTransientFailure 判非瞬时的业务码）
 *    不重试，首次失败立即上抛。
 */

const storageMock = () => {
  const store = new Map<string, string>()
  return {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, String(v)),
    removeItem: (k: string) => void store.delete(k),
    clear: () => void store.clear()
  }
}
const localStorageMock = storageMock()
Object.defineProperty(globalThis, 'localStorage', { value: localStorageMock, configurable: true })
Object.defineProperty(globalThis, 'sessionStorage', { value: storageMock(), configurable: true })

const mocks = vi.hoisted(() => ({
  login: vi.fn(),
  listPermissions: vi.fn(),
  refreshToken: vi.fn()
}))

vi.mock('@/api/auth', () => ({
  login: mocks.login,
  listPermissions: mocks.listPermissions,
  refreshToken: mocks.refreshToken
}))

// Lazy import the store AFTER vi.mock so the mock applies.
import { useAuthStore } from '@/store/auth'

const LOGIN_OK = {
  user_id: '1', username: 'admin', roles: ['ROLE_ADMIN'],
  access_token: 'T_OK', refresh_token: 'RT_OK', expires_in: 7200
}

beforeEach(() => {
  localStorageMock.clear()
  setActivePinia(createPinia())
  mocks.login.mockReset()
  mocks.listPermissions.mockReset().mockResolvedValue([])
  mocks.refreshToken.mockReset()
})

afterEach(() => {
  vi.useRealTimers()
})

describe('auth.doLogin — 登录瞬时失败自动重试（S15-U4-3）', () => {
  it('复用 api/http.ts 的 withTransientRetry（源码复用，不自带退避常量/码表，S13-U1 守卫先例）', () => {
    const raw = fs.readFileSync(path.resolve(__dirname, 'auth.ts'), 'utf-8')
    const src = raw.replace(/\/\*[\s\S]*?\*\//g, '').split('\n').filter((l) => !l.trim().startsWith('//')).join('\n')
    expect(src).toMatch(/withTransientRetry\(/)
    expect(src).not.toMatch(/1600/) // 退避常量不得复制第二份
    expect(src).not.toMatch(/TRANSIENT_SYSTEM_BUSY|10205/) // 瞬时判定码表不得复制第二份
  })

  it('信封 10001 失败 2 次 → 自动重试第 3 次成功：拿到 token、login 恰调用 3 次（800/1600ms 退避）', async () => {
    vi.useFakeTimers()
    mocks.login
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(LOGIN_OK as any)
    const s = useAuthStore()
    const p = s.doLogin('admin', 'pw')
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.login, '首发').toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(799)
    expect(mocks.login, '800ms 退避未到不重试').toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(mocks.login, '第 1 次重试').toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1599)
    expect(mocks.login, '1600ms 退避未到不重试').toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(mocks.login, '第 2 次重试').toHaveBeenCalledTimes(3)
    await p
    expect(s.token).toBe('T_OK')
    expect(s.isLogin).toBe(true)
    expect(localStorageMock.getItem('gw4j_refresh')).toBe('RT_OK')
  })

  it('确定性码 10201 → 立即 reject、login 恰调用 1 次（不进退避）', async () => {
    mocks.login.mockRejectedValue(new BusinessError(10201, '用户名或密码错误'))
    const s = useAuthStore()
    await expect(s.doLogin('admin', 'wrong')).rejects.toThrow()
    expect(mocks.login).toHaveBeenCalledTimes(1)
    expect(s.isLogin).toBe(false)
  })

  it('瞬时耗尽（连续 3 次 10001）→ 抛最后一次错误（视图失败条只在耗尽后出现）', async () => {
    vi.useFakeTimers()
    mocks.login.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const s = useAuthStore()
    const p = s.doLogin('admin', 'pw')
    const assertion = expect(p).rejects.toMatchObject({ code: 10001 })
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    expect(mocks.login, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    await assertion
    expect(s.isLogin).toBe(false)
  })
})
