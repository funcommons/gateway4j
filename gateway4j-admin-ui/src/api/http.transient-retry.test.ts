import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { http, envelope, withTransientRetry, isTransientFailure, getToken, setToken, setOnTokenRefresh, BusinessError } from './http'

/**
 * S14-U3-T：只读首屏/搜索加载的瞬时故障重试（契约 docs/archive/ui-v2/实施契约.md §11 S14-U3）。
 *
 * 背景（实拍 2026-11-29）：本机 Docker 端口转发抖动 → 后端 Redis/PG 间歇超时，
 * framework4j 兜底成「未知系统异常」。控制台大量 `GET /v1/routes 500`，axios 对非 2xx
 * 必打一行 console error（这行去不掉），要兜住的是【之后 UI 的行为】。后端正在把这类
 * 异常改成 HTTP 200 + 10001（另一 agent），前端两种形态都要兜：
 *   形态 A：HTTP 500 + 信封 {code:10001}（现行后端）→ 响应拦截器把 data.code 透传给
 *           分类器 → BusinessError(10001)（不是只看得到 response.status 的 AxiosError）；
 *   形态 B：HTTP 200 + 信封 {code:10001}（改造后）→ 成功链 envelope() → BusinessError(10001)。
 * 两种形态在 BusinessError(10001) 汇合，isTransientFailure 按码识别 → withTransientRetry
 * 复用 withRefreshRetry 引擎退避重试至多 2 次（800/1600ms），耗尽上抛最后错误，绝不登出。
 *
 * 本文件用真实拦截器 + 自定义 adapter 实驱两形态；加载调用次数 = adapter 命中次数。
 */

// 本项目 jsdom 环境不提供可用 localStorage（同 http.refresh-retry.test.ts 惯例），装 Map 桩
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

const KICKED_KEY = 'gw4j_kicked'

let httpCalls = 0

/** 形态 A 剧本片：HTTP 500 + 信封 {code:10001}（现行后端的「未知系统异常」兜底） */
function throw500Envelope(config: InternalAxiosRequestConfig, code = 10001) {
  return new AxiosError('Request failed with status code 500', undefined, config, undefined, {
    data: { code, message: '系统繁忙', data: null },
    status: 500,
    statusText: 'Internal Server Error',
    headers: {},
    config,
  } as never)
}

/** 200 成功信封响应 */
function okEnvelope(config: InternalAxiosRequestConfig, data: unknown) {
  return { data: { code: 0, message: 'ok', data }, status: 200, statusText: 'OK', headers: {}, config } as never
}

const settled = (p: Promise<unknown>) => p.then(() => 'ok' as const, (e) => e)

beforeEach(() => {
  localStorageMock.clear()
  sessionStorageMock.clear()
  setToken('tok1')
  httpCalls = 0
  // 非登录页：若误登出会置 kicked 旗标，据此断言「绝不登出」
  window.history.replaceState({}, '', '/v2/overview')
})

afterEach(() => {
  vi.useRealTimers()
  setOnTokenRefresh(null)
})

describe('http.ts — 只读加载瞬时重试：两种失败形态都重试（S14-U3）', () => {
  it('形态 A：HTTP 500 + 信封 10001 → 重试 2 次后成功（恰 3 次调用，退避 800/1600ms）', async () => {
    vi.useFakeTimers()
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      const call = ++httpCalls
      if (call <= 2) throw throw500Envelope(config)
      return okEnvelope(config, 'payload-a')
    }
    const p = withTransientRetry(() => envelope<string>(http.get('/v1/routes')))
    await vi.advanceTimersByTimeAsync(0)
    expect(httpCalls).toBe(1)
    await vi.advanceTimersByTimeAsync(799)
    expect(httpCalls, '800ms 退避未到不提前重试').toBe(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(httpCalls).toBe(2)
    await vi.advanceTimersByTimeAsync(1599)
    expect(httpCalls, '1600ms 退避未到不提前重试').toBe(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(await p).toBe('payload-a')
    expect(httpCalls).toBe(3)
  })

  it('形态 B：HTTP 200 + 信封 10001 → 同样重试后成功（envelope 抛出的 BusinessError 同码同判）', async () => {
    vi.useFakeTimers()
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      const call = ++httpCalls
      if (call <= 2) {
        return {
          data: { code: 10001, message: '系统繁忙', data: null },
          status: 200, statusText: 'OK', headers: {}, config,
        } as never
      }
      return okEnvelope(config, 'payload-b')
    }
    const p = withTransientRetry(() => envelope<string>(http.get('/v1/routes')))
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    expect(await p).toBe('payload-b')
    expect(httpCalls).toBe(3)
  })

  it('形态 A 耗尽 → 上抛 BusinessError(10001)：恰 3 次调用、token 保留、无 kicked 旗标（绝不登出）', async () => {
    vi.useFakeTimers()
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      httpCalls++
      throw throw500Envelope(config)
    }
    const p = settled(withTransientRetry(() => envelope(http.get('/v1/routes'))) as Promise<unknown>)
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    const err = await p
    expect(err).toBeInstanceOf(BusinessError)
    expect((err as BusinessError).code).toBe(10001)
    expect(httpCalls, '1 首发 + 2 重试，耗尽即止').toBe(3)
    expect(getToken(), '耗尽是加载失败不是会话失效：token 不得清').toBe('tok1')
    expect(sessionStorageMock.getItem(KICKED_KEY), '绝不登出：kicked 旗标不得置位').toBeNull()
  })

  it('裸 HTTP 5xx（无信封）→ 同为瞬时：重试后成功', async () => {
    vi.useFakeTimers()
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      const call = ++httpCalls
      if (call === 1) {
        throw new AxiosError('Request failed with status code 502', undefined, config, undefined, {
          data: 'Bad Gateway', status: 502, statusText: 'Bad Gateway', headers: {}, config,
        } as never)
      }
      return okEnvelope(config, 'ok')
    }
    const p = settled(withTransientRetry(() => envelope(http.get('/v1/routes'))))
    await vi.advanceTimersByTimeAsync(800 + 50)
    await p
    expect(httpCalls).toBe(2)
  })

  it.each([
    ['超时 ECONNABORTED', 'ECONNABORTED'],
    ['连接失败 ERR_NETWORK', 'ERR_NETWORK'],
  ])('网络错误（%s）→ 瞬时：重试后成功，且拦截器把 code 透传到 plain Error', async (_label, code) => {
    vi.useFakeTimers()
    // 先单发一次全失败请求，钉「拦截器透传 code」这一分类器依赖
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      httpCalls++
      throw new AxiosError('Network Error', code, config, undefined, undefined)
    }
    const probe = await settled(http.get('/v1/routes'))
    const probeCode = (probe as { code?: string }).code ?? ''
    expect(probeCode, '无响应失败的 axios code 必须透传到 plain Error（isTransientFailure 的输入）').toBe(code)
    // 再跑重试剧本
    httpCalls = 0
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      const call = ++httpCalls
      if (call === 1) throw new AxiosError('Network Error', code, config, undefined, undefined)
      return okEnvelope(config, 'ok')
    }
    const p = settled(withTransientRetry(() => envelope(http.get('/v1/routes'))))
    await vi.advanceTimersByTimeAsync(800 + 50)
    await p
    expect(httpCalls).toBe(2)
  })
})

describe('http.ts — 非瞬时失败不重试（首次失败即显式失败态，不被退避拖慢）', () => {
  it('普通无形态 Error（既有用例的 new Error("db down") 族）→ 恰 1 次，原样上抛', async () => {
    const probe = vi.fn(async () => { throw new Error('db down') })
    const err = await settled(withTransientRetry(probe))
    expect(err).toBeInstanceOf(Error)
    expect((err as Error).message).toBe('db down')
    expect(probe).toHaveBeenCalledTimes(1)
  })

  it.each([
    ['信封校验类 10100', 10100],
    ['信封权限类 10300', 10300],
  ])('%s → 非 10001 业务码不重试（1 次）', async (_label, code) => {
    const probe = vi.fn(async () => { throw new BusinessError(code, 'biz') })
    const err = await settled(withTransientRetry(probe))
    expect((err as BusinessError).code).toBe(code)
    expect(probe).toHaveBeenCalledTimes(1)
  })

  it('确定性鉴权失败（10200）→ 立即上抛不重试（登出交给拦截器/守卫）', async () => {
    const probe = vi.fn(async () => { throw new BusinessError(10200, '未登录') })
    await settled(withTransientRetry(probe))
    expect(probe).toHaveBeenCalledTimes(1)
  })

  it('裸 401（Error.status=401）→ 立即上抛不重试', async () => {
    const probe = vi.fn(async () => { throw Object.assign(new Error('401'), { status: 401 }) })
    await settled(withTransientRetry(probe))
    expect(probe).toHaveBeenCalledTimes(1)
  })

  it('确定性鉴权失败 10207（令牌格式错误，admin 2026-11-30 日志实拍）→ 恰 1 次不重试；经拦截器 401+10207 实驱立即登出（kicked 置位、零退避）', async () => {
    vi.useFakeTimers()
    // 加载路径：withTransientRetry 对 10207 恰 1 次、原样上抛，无退避
    http.defaults.adapter = async (config: InternalAxiosRequestConfig) => {
      httpCalls++
      throw new AxiosError('Request failed with status code 401', undefined, config, undefined, {
        data: { code: 10207, message: '令牌格式错误', data: null },
        status: 401, statusText: 'Unauthorized', headers: {}, config,
      } as never)
    }
    const p = settled(withTransientRetry(() => envelope(http.get('/v1/routes'))) as Promise<unknown>)
    // 关键钉子：不推进任何退避时钟，promise 必须已落定（若被当瞬时重试，sleep(800) 未决会挂死本用例）
    const err = await p
    expect(err).toBeInstanceOf(BusinessError)
    expect((err as BusinessError).code).toBe(10207)
    expect(httpCalls, '10207 是确定性鉴权失败：不重试').toBe(1)
    // 登出路径：拦截器 401 → 刷新回调缺位 → 立即登出（token 清空 + kicked 旗标）
    expect(getToken(), '10207 走登出：token 清空').toBeNull()
    expect(sessionStorageMock.getItem(KICKED_KEY), '非登录页登出必须置可见提示旗标').toBe('1')
  })
})

describe('http.ts — isTransientFailure 分类器（两形态汇合点单测）', () => {
  it('BusinessError(10001) = 瞬时（形态 A 拦截器 / 形态 B envelope 的共同产物）', () => {
    expect(isTransientFailure(new BusinessError(10001, '系统繁忙'))).toBe(true)
  })
  it.each([10200, 10201, 10205, 10207, 10100, 10300])('BusinessError(%i) = 非瞬时', (code) => {
    expect(isTransientFailure(new BusinessError(code, 'x'))).toBe(false)
  })
  it('status>=500 = 瞬时；status 4xx/401 = 非瞬时', () => {
    expect(isTransientFailure(Object.assign(new Error('x'), { status: 500 }))).toBe(true)
    expect(isTransientFailure(Object.assign(new Error('x'), { status: 503 }))).toBe(true)
    expect(isTransientFailure(Object.assign(new Error('x'), { status: 401 }))).toBe(false)
    expect(isTransientFailure(Object.assign(new Error('x'), { status: 404 }))).toBe(false)
  })
  it.each(['ECONNABORTED', 'ETIMEDOUT', 'ERR_NETWORK'])('网络层 code=%s = 瞬时', (code) => {
    expect(isTransientFailure(Object.assign(new Error('x'), { code }))).toBe(true)
  })
  it('ERR_CANCELED（主动取消）= 非瞬时；无形态普通 Error = 非瞬时', () => {
    expect(isTransientFailure(Object.assign(new Error('x'), { code: 'ERR_CANCELED' }))).toBe(false)
    expect(isTransientFailure(new Error('db down'))).toBe(false)
  })
})
