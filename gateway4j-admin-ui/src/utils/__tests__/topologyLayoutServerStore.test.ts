/**
 * S27-P3-T：拓扑布局「服务端为主、本机缓存」存储层契约测试（RED 先行，C 步落
 * src/utils/topologyLayoutServerStore.ts）。
 *
 * 契约（/tmp/s27/ticket-p3-server-store.md + plan.md 关键裁决，勿私改）：
 *  - createServerTopologyLayoutStore({ layoutKey, writable?, api?, debounceMs?, storage? })。
 *  - 接口与 TopologyLayoutStore 同形（current / load / save / patch / reset；current 为
 *    ShallowRef），load/save/reset 因走网络为 async，patch 保持同步同签名。
 *  - load()：先读本机缓存立即渲染（同步段可见），随后 GET；成功 → 服务端 positions 胜出、
 *    写回本机缓存、synced、记 version（字符串）；失败 → 保留本机、offline、不抛。
 *  - patch()：立即更新 current 与本机缓存；可写时把 key 放进待发队列（同 key 后写覆盖），
 *    去抖 debounceMs（缺省 1000）后把队列合并成一次 PATCH（多 key 一次发）。
 *  - flush()：立即补传待发队列；失败条目留队 + offline；429 / 10500 按 Retry-After
 *    （单位秒；拿不到退避 2s）自动重试一次，不 ping-pong。
 *  - save()：整份替换 = DELETE 后把非空 positions 一次 PATCH，返回最终记录或 null；
 *    并清掉待发队列。reset()：DELETE + 清本机缓存 + 清队列。
 *  - writable()=false：patch / save / reset 只改本机（内存 + 缓存），零写请求；GET 不受限。
 *  - refresh()：先补传队列再重新 GET；乱序旧响应 / 飞行中本地已变更的响应不覆盖新状态。
 *  - dispose()：清定时器并尽力 flush 一次（best effort）。
 *
 * S27-FV-c 独立评审补钉（发现即修）：
 *  - flush 失败留队后 refresh 的 GET 不得用旧服务端数据冲掉队列里未发出的拖动（欠账压在
 *    服务端快照之上，syncState 落 pending 不谎报 synced）；
 *  - refresh / save / reset 在 PATCH 在飞时先等它落地（GET 不与写竞态、DELETE 不被旧 PATCH
 *    复活）；
 *  - dispose 后不再排任何自动重试定时器；patch 重新上膛 429 退避；裸 HTTP 429 也走兜底退避；
 *  - 只读用户同样「服务端为准」：服务端为空 → 本机缓存一并清掉。
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { MemoryStorage } from '@/test-utils/memory-storage'
import { BusinessError, ERR_RATE_LIMITED } from '@/api/http'
import { createTopologyLayoutStore } from '@/utils/topologyLayoutStore'
import type { NodePosition } from '@/utils/topologyLayoutStore'
import type { UiLayoutApi, UiLayoutRecord } from '@/api/uiLayout'
import { createServerTopologyLayoutStore } from '@/utils/topologyLayoutServerStore'
import type { ServerTopologyLayoutStore } from '@/utils/topologyLayoutServerStore'

const LAYOUT_KEY = 'route-topology'
const STORAGE_KEY = 'gw4j:ui-layout:route-topology'

/** 服务端记录夹具（§22.1 形状） */
function recordOf(positions: Record<string, NodePosition>, version = '1'): UiLayoutRecord {
  return {
    layout_key: LAYOUT_KEY,
    layout: { v: 1, positions },
    version,
    updated_by: 'alice',
    updated_at: '2026-12-10T00:00:00Z'
  }
}

interface FakeApi {
  getUiLayout: ReturnType<typeof vi.fn>
  patchUiLayout: ReturnType<typeof vi.fn>
  resetUiLayout: ReturnType<typeof vi.fn>
}

function makeApi(): FakeApi {
  return { getUiLayout: vi.fn(), patchUiLayout: vi.fn(), resetUiLayout: vi.fn() }
}

function makeStore(opts: { api: FakeApi; storage: MemoryStorage; writable?: () => boolean; debounceMs?: number }) {
  return createServerTopologyLayoutStore({
    layoutKey: LAYOUT_KEY,
    api: opts.api as unknown as UiLayoutApi,
    writable: opts.writable,
    debounceMs: opts.debounceMs,
    storage: opts.storage
  })
}

let storage: MemoryStorage
let api: FakeApi
let store: ServerTopologyLayoutStore

beforeEach(() => {
  vi.useFakeTimers()
  storage = new MemoryStorage()
  api = makeApi()
  api.getUiLayout.mockResolvedValue(recordOf({}))
  api.patchUiLayout.mockResolvedValue(recordOf({}, '2'))
  api.resetUiLayout.mockResolvedValue(recordOf({}, '0'))
  store = makeStore({ api, storage })
})

afterEach(() => {
  vi.useRealTimers()
})

describe('load — 本机缓存先行，服务端覆盖', () => {
  it('进页先用本机缓存立即渲染（同步段可见），GET 成功后服务端胜出、写回缓存、synced + version', async () => {
    // 预置本机缓存（模拟上一会话留下）
    createTopologyLayoutStore({ layoutKey: LAYOUT_KEY, storage }).save({ gw: { x: 1, y: 2 } })
    api.getUiLayout.mockResolvedValue(recordOf({ srv: { x: 9, y: 9 } }, '7'))

    const p = store.load()
    // 同步段：缓存内容已进 current，且处于 loading
    expect(store.current.value?.positions).toEqual({ gw: { x: 1, y: 2 } })
    expect(store.syncState.value).toBe('loading')
    expect(api.getUiLayout).toHaveBeenCalledWith(LAYOUT_KEY)

    await p
    // 服务端覆盖
    expect(store.current.value?.positions).toEqual({ srv: { x: 9, y: 9 } })
    // 写回本机缓存（绕过内存副本核对存储内容）
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string)).toMatchObject({
      v: 1,
      positions: { srv: { x: 9, y: 9 } }
    })
    expect(store.syncState.value).toBe('synced')
    expect(store.version.value).toBe('7')
  })

  it('服务端返回空 positions → current 归 null、缓存清空（服务端胜出含「无位置」）', async () => {
    createTopologyLayoutStore({ layoutKey: LAYOUT_KEY, storage }).save({ gw: { x: 1, y: 2 } })
    api.getUiLayout.mockResolvedValue(recordOf({}, '3'))
    await store.load()
    expect(store.current.value).toBeNull()
    expect(storage.getItem(STORAGE_KEY)).toBeNull()
    expect(store.version.value).toBe('3')
  })

  it('GET 失败 → 保留本机、offline、不抛', async () => {
    createTopologyLayoutStore({ layoutKey: LAYOUT_KEY, storage }).save({ gw: { x: 1, y: 2 } })
    api.getUiLayout.mockRejectedValue(new Error('network down'))
    await expect(store.load()).resolves.toMatchObject({ positions: { gw: { x: 1, y: 2 } } })
    expect(store.current.value?.positions).toEqual({ gw: { x: 1, y: 2 } })
    expect(store.syncState.value).toBe('offline')
    expect(store.version.value).toBeNull()
  })
})

describe('patch — 立即本机更新，去抖后恰一次 PATCH', () => {
  it('立即更新 current 与本机缓存；去抖满缺省 1000ms 才发一次 PATCH，载荷只含队列 key', async () => {
    store.patch('a', { x: 1, y: 1 })
    // 立即段
    expect(store.current.value?.positions).toEqual({ a: { x: 1, y: 1 } })
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string).positions).toEqual({ a: { x: 1, y: 1 } })
    expect(store.syncState.value).toBe('pending')
    expect(api.patchUiLayout).not.toHaveBeenCalled()

    await vi.advanceTimersByTimeAsync(999)
    expect(api.patchUiLayout).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).toHaveBeenCalledWith(LAYOUT_KEY, { a: { x: 1, y: 1 } })
  })

  it('多个 key 在去抖窗内合并成一次 PATCH', async () => {
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(500)
    store.patch('b', { x: 2, y: 2 }) // 重置去抖
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).toHaveBeenCalledWith(LAYOUT_KEY, { a: { x: 1, y: 1 }, b: { x: 2, y: 2 } })
  })

  it('连续拖同一 key 多次只发最后一次', async () => {
    store.patch('a', { x: 1, y: 1 })
    store.patch('a', { x: 2, y: 2 })
    store.patch('a', { x: 5, y: 5 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).toHaveBeenCalledWith(LAYOUT_KEY, { a: { x: 5, y: 5 } })
    expect(store.current.value?.positions).toEqual({ a: { x: 5, y: 5 } })
  })

  it('成功 → 更新 version 与 synced', async () => {
    api.patchUiLayout.mockResolvedValue(recordOf({ a: { x: 1, y: 1 } }, '8'))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(store.syncState.value).toBe('synced')
    expect(store.version.value).toBe('8')
  })

  it('失败 → 条目留队 + offline；下一次 flush 补传恰一次', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new Error('boom'))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(store.syncState.value).toBe('offline')

    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '6'))
    await store.flush()
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    expect(api.patchUiLayout).toHaveBeenLastCalledWith(LAYOUT_KEY, { a: { x: 1, y: 1 } })
    await vi.advanceTimersByTimeAsync(0)
    expect(store.syncState.value).toBe('synced')
    expect(store.version.value).toBe('6')
  })

  it('429（10500 + retryAfter 秒）按 Retry-After 退避一次自动重试', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 3))
    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '9'))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 PATCH → 429
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(store.syncState.value).toBe('offline')

    await vi.advanceTimersByTimeAsync(2999) // 还没到 3s
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1) // Retry-After 到点，自动重试一次
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    expect(api.patchUiLayout).toHaveBeenLastCalledWith(LAYOUT_KEY, { a: { x: 1, y: 1 } })
    await vi.advanceTimersByTimeAsync(0)
    expect(store.syncState.value).toBe('synced')
    expect(store.version.value).toBe('9')
  })

  it('Retry-After 拿不到 → 退避 2 秒', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited'))
    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '10'))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1999)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
  })

  it('第二次 429 不再自动重试（限流期不 ping-pong），等下次 patch / flush / refresh', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 2))
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 2))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 429
    await vi.advanceTimersByTimeAsync(2000) // 退避重试 → 又 429
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(10_000) // 不再自动重试
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    expect(store.syncState.value).toBe('offline')
    // 下一次显式 flush 仍可补传
    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '11'))
    await store.flush()
    expect(api.patchUiLayout).toHaveBeenCalledTimes(3)
  })

  // S27-FV-c：无信封的裸 HTTP 429（拦截器兜底 Error 上挂 status）也识别为限流 → 2s 兜底退避一次
  it('裸 HTTP 429（无信封）按 2 秒兜底退避一次', async () => {
    api.patchUiLayout.mockRejectedValueOnce(Object.assign(new Error('too many requests'), { status: 429 }))
    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '12'))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1999)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(0)
    expect(store.syncState.value).toBe('synced')
  })

  // S27-FV-c：退避上膛耗尽后，新拖动重新上膛 —— 每个用户驱动的 429 回合仍只自动退避一次
  it('退避耗尽后再次拖动 → 新 429 回合仍退避一次，之后不 ping-pong', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 2))
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 2))
    api.patchUiLayout.mockRejectedValueOnce(new BusinessError(ERR_RATE_LIMITED, 'limited', 2))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 429
    await vi.advanceTimersByTimeAsync(2000) // 退避重试又 429（上膛耗尽）
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    expect(store.syncState.value).toBe('offline')
    store.patch('a', { x: 2, y: 2 }) // 新拖动 → 重新上膛
    await vi.advanceTimersByTimeAsync(1000) // 去抖补传又 429
    expect(api.patchUiLayout).toHaveBeenCalledTimes(3)
    await vi.advanceTimersByTimeAsync(2000) // 新回合仍退避一次（这次放行成功）
    expect(api.patchUiLayout).toHaveBeenCalledTimes(4)
    expect(store.syncState.value).toBe('synced')
    await vi.advanceTimersByTimeAsync(10_000) // 之后不 ping-pong
    expect(api.patchUiLayout).toHaveBeenCalledTimes(4)
  })
})

describe('save / reset — 整份替换语义', () => {
  it('save = DELETE 后非空 positions 一次 PATCH，返回最终记录并写缓存', async () => {
    api.patchUiLayout.mockResolvedValue(recordOf({ a: { x: 3, y: 4 } }, '12'))
    const rec = await store.save({ a: { x: 3, y: 4 } })
    expect(rec?.version).toBe('12')
    expect(api.resetUiLayout).toHaveBeenCalledTimes(1)
    expect(api.resetUiLayout).toHaveBeenCalledWith(LAYOUT_KEY)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).toHaveBeenCalledWith(LAYOUT_KEY, { a: { x: 3, y: 4 } })
    expect(store.version.value).toBe('12')
    expect(store.syncState.value).toBe('synced')
    expect(store.current.value?.positions).toEqual({ a: { x: 3, y: 4 } })
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string).positions).toEqual({ a: { x: 3, y: 4 } })
  })

  it('save 空 positions = 只 DELETE，不 PATCH', async () => {
    await store.save({})
    expect(api.resetUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).not.toHaveBeenCalled()
    expect(store.syncState.value).toBe('synced')
  })

  it('save 清掉待发队列（旧补丁不再补传）', async () => {
    store.patch('stale', { x: 1, y: 1 })
    await store.save({})
    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.patchUiLayout).not.toHaveBeenCalled()
  })

  it('reset = DELETE + 清本机缓存 + 清队列（清后不再补传）', async () => {
    store.patch('a', { x: 1, y: 1 })
    await store.reset()
    expect(api.resetUiLayout).toHaveBeenCalledTimes(1)
    expect(api.resetUiLayout).toHaveBeenCalledWith(LAYOUT_KEY)
    expect(store.current.value).toBeNull()
    expect(storage.getItem(STORAGE_KEY)).toBeNull()
    expect(store.version.value).toBe('0')
    expect(store.syncState.value).toBe('synced')
    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.patchUiLayout).not.toHaveBeenCalled()
  })

  it('reset 服务端失败 → 本机已清、offline', async () => {
    store.patch('a', { x: 1, y: 1 })
    api.resetUiLayout.mockRejectedValueOnce(new Error('boom'))
    await store.reset()
    expect(store.current.value).toBeNull()
    expect(storage.getItem(STORAGE_KEY)).toBeNull()
    expect(store.syncState.value).toBe('offline')
  })

  // S27-FV-c：reset 在 PATCH 在飞时先等它落地再 DELETE（旧 PATCH 不得晚于 DELETE 落库复活旧位置）
  it('reset 在 PATCH 在飞时等它落地后才 DELETE，不再补发旧补丁', async () => {
    let resolvePatch!: (r: UiLayoutRecord) => void
    api.patchUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => (resolvePatch = r)))
    store.patch('old', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 PATCH 在飞
    const rp = store.reset()
    await vi.advanceTimersByTimeAsync(0)
    expect(api.resetUiLayout).not.toHaveBeenCalled() // PATCH 未落地前不 DELETE
    resolvePatch(recordOf({ old: { x: 1, y: 1 } }, '2'))
    await rp
    expect(api.resetUiLayout).toHaveBeenCalledTimes(1) // DELETE 是最后一个写
    expect(store.current.value).toBeNull()
    expect(store.syncState.value).toBe('synced')
    await vi.advanceTimersByTimeAsync(5000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1) // 清队列后不补发
  })

  // S27-FV-c（评审点 6 钉）：save 两步非原子 —— PATCH 失败时服务端已被清空、本机保留
  it('save 的 PATCH 失败 → 服务端已被清空、本机保留、offline、返回 null', async () => {
    store.patch('a', { x: 1, y: 1 })
    api.patchUiLayout.mockRejectedValueOnce(new Error('boom'))
    const rec = await store.save({ a: { x: 2, y: 2 } })
    expect(rec).toBeNull()
    expect(api.resetUiLayout).toHaveBeenCalledTimes(1) // DELETE 已成功 → 服务端已被清空
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1) // PATCH 失败
    expect(store.current.value?.positions).toEqual({ a: { x: 2, y: 2 } }) // 本机仍保留
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string).positions).toEqual({ a: { x: 2, y: 2 } })
    expect(store.syncState.value).toBe('offline')
    await vi.advanceTimersByTimeAsync(2000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1) // 失败不自动补发（等下一次 patch / flush / refresh）
  })
})

describe('writable=false — 零写请求', () => {
  it('patch 只改本机（内存 + 缓存），无队列无请求', async () => {
    const ro = makeStore({ api, storage, writable: () => false })
    ro.patch('a', { x: 1, y: 1 })
    expect(ro.current.value?.positions).toEqual({ a: { x: 1, y: 1 } })
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string).positions).toEqual({ a: { x: 1, y: 1 } })
    expect(ro.syncState.value).toBe('idle')
    await vi.advanceTimersByTimeAsync(10_000)
    expect(api.patchUiLayout).not.toHaveBeenCalled()
  })

  it('save / reset 不发任何写请求；save 返回 null', async () => {
    const ro = makeStore({ api, storage, writable: () => false })
    await expect(ro.save({ a: { x: 1, y: 1 } })).resolves.toBeNull()
    expect(api.patchUiLayout).not.toHaveBeenCalled()
    expect(api.resetUiLayout).not.toHaveBeenCalled()
    expect(ro.current.value?.positions).toEqual({ a: { x: 1, y: 1 } }) // save 仍改了本机
    await ro.reset()
    expect(api.resetUiLayout).not.toHaveBeenCalled()
    expect(ro.current.value).toBeNull() // reset 仍清了本机
  })

  it('load 的 GET 不受 writable 限制', async () => {
    const ro = makeStore({ api, storage, writable: () => false })
    await ro.load()
    expect(api.getUiLayout).toHaveBeenCalledTimes(1)
  })

  // S27-FV-c（评审点 2 结论钉）：服务端为准对只读用户同样成立 —— 服务端确实还没有布局
  // （首次上线 / 已被他人清空）时，本机缓存里的位置一并清掉；无权限用户的拖动只是临时视图
  it('只读用户：服务端为空 → 本机缓存里的布局也按服务端为准清掉', async () => {
    const ro = makeStore({ api, storage, writable: () => false })
    createTopologyLayoutStore({ layoutKey: LAYOUT_KEY, storage }).save({ gw: { x: 1, y: 2 } })
    api.getUiLayout.mockResolvedValue(recordOf({}, '0'))
    await ro.load()
    expect(ro.current.value).toBeNull()
    expect(storage.getItem(STORAGE_KEY)).toBeNull()
    expect(ro.syncState.value).toBe('synced')
    expect(ro.version.value).toBe('0')
  })
})

describe('refresh — 补传与乱序防护', () => {
  it('refresh 先补传待发队列，再重新 GET', async () => {
    store.patch('a', { x: 1, y: 1 })
    api.getUiLayout.mockResolvedValue(recordOf({ a: { x: 1, y: 1 } }, '5'))
    await store.refresh()
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.getUiLayout).toHaveBeenCalledTimes(1)
    // PATCH 先于 GET
    expect(api.patchUiLayout.mock.invocationCallOrder[0]).toBeLessThan(api.getUiLayout.mock.invocationCallOrder[0])
    expect(store.version.value).toBe('5')
    expect(store.syncState.value).toBe('synced')
  })

  it('乱序：先发后到的旧响应不覆盖新响应的结果', async () => {
    const resolvers: Array<(r: UiLayoutRecord) => void> = []
    api.getUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => resolvers.push(r)))
    const first = store.refresh()
    await vi.advanceTimersByTimeAsync(0)
    const second = store.refresh()
    await vi.advanceTimersByTimeAsync(0)

    resolvers[1](recordOf({ b: { x: 2, y: 2 } }, '5')) // 后发的先回
    await second
    expect(store.current.value?.positions).toEqual({ b: { x: 2, y: 2 } })
    expect(store.version.value).toBe('5')

    resolvers[0](recordOf({ old: { x: 0, y: 0 } }, '4')) // 先发的后到
    await first
    expect(store.current.value?.positions).toEqual({ b: { x: 2, y: 2 } })
    expect(store.version.value).toBe('5')
  })

  it('GET 飞行中发生本地 patch → 该响应作废，不覆盖本地状态', async () => {
    let resolveGet!: (r: UiLayoutRecord) => void
    api.getUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => (resolveGet = r)))
    const p = store.load()
    store.patch('drag', { x: 7, y: 7 }) // 飞行中本地变更
    resolveGet(recordOf({ srv: { x: 1, y: 1 } }, '3'))
    await p
    expect(store.current.value?.positions).toEqual({ drag: { x: 7, y: 7 } })
    expect(store.version.value).toBeNull()
    expect(store.syncState.value).toBe('pending')
  })

  // S27-FV-c（评审点 3 关键钉）：flush 失败留队后 refresh 拉回旧服务端数据，
  // 队列里未发出的本地改动必须保留，且不得谎报 synced
  it('flush 失败留队后 refresh：旧服务端数据不冲掉队列里的拖动，欠账落 pending 并重排补传', async () => {
    api.patchUiLayout.mockRejectedValueOnce(new Error('boom')) // 首发（去抖）PATCH 失败
    store.patch('drag', { x: 5, y: 5 })
    await vi.advanceTimersByTimeAsync(1000)
    expect(store.syncState.value).toBe('offline')

    api.getUiLayout.mockResolvedValue(recordOf({ srv: { x: 1, y: 1 } }, '4')) // 服务端还没有 drag
    api.patchUiLayout.mockRejectedValueOnce(new Error('boom')) // refresh 的补传再失败
    await store.refresh()
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    // 服务端快照 + 队列欠账合并可见：drag 不被旧服务端数据冲掉
    expect(store.current.value?.positions).toEqual({ srv: { x: 1, y: 1 }, drag: { x: 5, y: 5 } })
    expect(JSON.parse(storage.getItem(STORAGE_KEY) as string).positions).toEqual({
      srv: { x: 1, y: 1 },
      drag: { x: 5, y: 5 }
    })
    expect(store.version.value).toBe('4')
    expect(store.syncState.value).toBe('pending') // 欠账 → pending + 重排补传，不谎报 synced

    api.patchUiLayout.mockResolvedValueOnce(recordOf({}, '6'))
    await vi.advanceTimersByTimeAsync(1000) // 重排的补传发出并成功
    expect(api.patchUiLayout).toHaveBeenCalledTimes(3)
    expect(api.patchUiLayout).toHaveBeenLastCalledWith(LAYOUT_KEY, { drag: { x: 5, y: 5 } })
    expect(store.syncState.value).toBe('synced')
    expect(store.version.value).toBe('6')
  })

  // S27-FV-c：refresh 在 PATCH 在飞时先等它落地再 GET，GET 不会与写竞态读到写前快照
  it('refresh 在 PATCH 在飞时等它落地后才 GET', async () => {
    let resolvePatch!: (r: UiLayoutRecord) => void
    api.patchUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => (resolvePatch = r)))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 PATCH 在飞
    api.getUiLayout.mockResolvedValue(recordOf({ a: { x: 1, y: 1 } }, '5'))
    const rp = store.refresh()
    await vi.advanceTimersByTimeAsync(0)
    expect(api.getUiLayout).not.toHaveBeenCalled() // PATCH 未落地前不 GET
    resolvePatch(recordOf({}, '2'))
    await vi.advanceTimersByTimeAsync(0)
    expect(api.getUiLayout).toHaveBeenCalledTimes(1) // 落地后才 GET
    await rp
    expect(store.version.value).toBe('5')
    expect(store.syncState.value).toBe('synced')
  })

  // S27-FV-c：绕过 refresh 直接 load 的 GET 与在飞 PATCH 竞态 → 响应作废不覆盖
  it('load 的 GET 与在飞 PATCH 竞态 → 响应作废，不覆盖本地状态', async () => {
    let resolvePatch!: (r: UiLayoutRecord) => void
    api.patchUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => (resolvePatch = r)))
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // PATCH 在飞
    let resolveGet!: (r: UiLayoutRecord) => void
    api.getUiLayout.mockImplementation(() => new Promise<UiLayoutRecord>((r) => (resolveGet = r)))
    const lp = store.load()
    resolveGet(recordOf({ srv: { x: 9, y: 9 } }, '5')) // GET 回来了，PATCH 还在飞
    await lp
    expect(store.current.value?.positions).toEqual({ a: { x: 1, y: 1 } }) // 写前快照不覆盖本地
    expect(store.syncState.value).toBe('pending') // 写在飞 → pending
    expect(store.version.value).toBeNull()
    resolvePatch(recordOf({}, '2'))
    await vi.advanceTimersByTimeAsync(0)
    expect(store.version.value).toBe('2')
    expect(store.syncState.value).toBe('synced')
  })
})

describe('dispose — 尽力补传', () => {
  it('有待发队列时 dispose 清定时器并立即 flush 一次', async () => {
    store.patch('a', { x: 1, y: 1 })
    expect(api.patchUiLayout).not.toHaveBeenCalled()
    store.dispose()
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(api.patchUiLayout).toHaveBeenCalledWith(LAYOUT_KEY, { a: { x: 1, y: 1 } })
  })

  it('无队列时 dispose 不发请求', () => {
    store.dispose()
    expect(api.patchUiLayout).not.toHaveBeenCalled()
  })

  // S27-FV-c：dispose 后那次 best-effort 补传若失败，不得再排任何自动重试定时器
  it('dispose 后补传失败（429）不再排退避重试定时器', async () => {
    api.patchUiLayout.mockRejectedValue(new BusinessError(ERR_RATE_LIMITED, 'limited', 5))
    store.patch('a', { x: 1, y: 1 })
    store.dispose() // 清去抖定时器并立即 best-effort 补传一次
    await vi.advanceTimersByTimeAsync(0)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(store.syncState.value).toBe('offline')
    await vi.advanceTimersByTimeAsync(6000)
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1) // disposed → 不排 429 退避
  })
})

describe('flush — 边界', () => {
  it('队列为空时 flush 不发请求', async () => {
    await store.flush()
    expect(api.patchUiLayout).not.toHaveBeenCalled()
  })

  it('PATCH 飞行中新拖动 → 成功后队列非空回 pending 并再排一次补传', async () => {
    let resolvePatch!: (r: UiLayoutRecord) => void
    api.patchUiLayout.mockImplementation(
      () => new Promise<UiLayoutRecord>((r) => (resolvePatch = r))
    )
    store.patch('a', { x: 1, y: 1 })
    await vi.advanceTimersByTimeAsync(1000) // 首发 PATCH 在飞（promise 未决）
    store.patch('b', { x: 2, y: 2 }) // 飞行中新拖动
    resolvePatch(recordOf({}, '2'))
    await vi.advanceTimersByTimeAsync(0) // 让 flush 成功分支落地
    expect(api.patchUiLayout).toHaveBeenCalledTimes(1)
    expect(store.syncState.value).toBe('pending') // b 还在队里
    await vi.advanceTimersByTimeAsync(1000) // 再排的补传发出
    expect(api.patchUiLayout).toHaveBeenCalledTimes(2)
    expect(api.patchUiLayout).toHaveBeenLastCalledWith(LAYOUT_KEY, { b: { x: 2, y: 2 } })
  })
})
