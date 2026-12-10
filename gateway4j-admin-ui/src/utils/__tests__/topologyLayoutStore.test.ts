/**
 * S27-P1-T：拓扑布局存储层（本机实现）契约测试（RED 先行，C 步落 src/utils/topologyLayoutStore.ts）。
 *
 * 契约（/tmp/s27/ticket-p1-layout-store.md，后续票按它使用，勿私改）：
 *   - createTopologyLayoutStore({ layoutKey, scope?, storage? })：
 *     存储键 = `gw4j:ui-layout:<layoutKey>[:<scope>]`；缺省取 window.localStorage，
 *     拿不到（undefined / 访问抛异常）→ 仅内存。
 *   - save：整份保存（版本化 `{ v: 1, positions, savedAt }`）；持久化失败（配额、
 *     隐私模式、无 storage）→ 仍更新内存副本并返回 null。
 *   - load：读持久化数据；版本不符、JSON 损坏、形状不对 → null 且不抛异常。
 *   - patch：只更新一个节点位置，与其余现存位置合并后保存。
 *   - reset：清掉持久化数据与内存副本。
 *   - sanitizePositions：只保留 x / y 都是有限数字的条目，其余丢弃；非对象 → {}。
 *   - save 失败后 load 仍能从内存拿到（内存副本兜底）。
 *
 * 本仓库 jsdom 测试环境默认无 localStorage（H7b，见 src/test-utils/memory-storage.ts），
 * 用例一律显式传入 MemoryStorage 保证确定性；「无 storage」用例临时摘掉 window.localStorage。
 */
import { describe, it, expect } from 'vitest'
import { MemoryStorage } from '@/test-utils/memory-storage'
import {
  createTopologyLayoutStore,
  sanitizePositions,
  type NodePosition
} from '@/utils/topologyLayoutStore'

const KEY = 'gw4j:ui-layout:route-topology'

/** 临时摘掉 / 还原 window.localStorage（模拟隐私模式或无 storage 环境） */
function withoutWindowLocalStorage<T>(fn: () => T): T {
  const w = window as { localStorage?: unknown }
  const desc = Object.getOwnPropertyDescriptor(w, 'localStorage')
  delete w.localStorage
  try {
    return fn()
  } finally {
    if (desc) Object.defineProperty(w, 'localStorage', desc)
  }
}

describe('save → load 往返一致（版本化 JSON）', () => {
  it('保存后从同一 storage 读回，v=1、positions 一致、current 同步', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    const saved = store.save({ a: { x: 1, y: 2 }, b: { x: 3.5, y: -4 } })
    expect(saved).not.toBeNull()
    expect(saved?.v).toBe(1)
    expect(saved?.positions).toEqual({ a: { x: 1, y: 2 }, b: { x: 3.5, y: -4 } })
    expect(typeof saved?.savedAt).toBe('number')

    expect(store.load()).toEqual(saved)
    expect(store.current.value).toEqual(saved)
  })

  it('落盘内容 = 「gw4j:ui-layout:<layoutKey>」键下的版本化 JSON', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    store.save({ a: { x: 1, y: 2 } })
    const raw = storage.getItem(KEY)
    expect(raw).not.toBeNull()
    expect(JSON.parse(raw as string)).toMatchObject({
      v: 1,
      positions: { a: { x: 1, y: 2 } }
    })
  })

  it('save 会先过 sanitizePositions（脏条目不落盘）', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    // 故意塞坏条目（bad.x 是字符串）：先声明为 Record<string, unknown> 再断言传入，
    // 直写 NodePosition 断言会 TS2352（类型不重叠）——脏数据本就该走 unknown 通道
    const dirty: Record<string, unknown> = { ok: { x: 1, y: 2 }, bad: { x: '1', y: 2 } }
    store.save(dirty as Record<string, NodePosition>)
    expect(JSON.parse(storage.getItem(KEY) as string).positions).toEqual({
      ok: { x: 1, y: 2 }
    })
  })
})

describe('scope — 拼进存储键、作用域互不干扰', () => {
  it('scope 拼进存储键，且不落无 scope 的键', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({
      layoutKey: 'route-topology',
      scope: 'u1',
      storage
    })
    store.save({ a: { x: 1, y: 1 } })
    expect(storage.getItem('gw4j:ui-layout:route-topology:u1')).not.toBeNull()
    expect(storage.getItem(KEY)).toBeNull()
  })

  it('同 layoutKey 不同 scope 互不干扰', () => {
    const storage = new MemoryStorage()
    const u1 = createTopologyLayoutStore({ layoutKey: 'route-topology', scope: 'u1', storage })
    const u2 = createTopologyLayoutStore({ layoutKey: 'route-topology', scope: 'u2', storage })
    u1.save({ a: { x: 1, y: 1 } })
    u2.save({ a: { x: 2, y: 2 } })
    expect(u1.load()?.positions).toEqual({ a: { x: 1, y: 1 } })
    expect(u2.load()?.positions).toEqual({ a: { x: 2, y: 2 } })
  })
})

describe('load 容错 — 坏数据一律 null 且不抛', () => {
  it('v 不是 1 → null', () => {
    const storage = new MemoryStorage()
    storage.setItem(KEY, JSON.stringify({ v: 2, positions: { a: { x: 1, y: 1 } }, savedAt: 1 }))
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    expect(store.load()).toBeNull()
  })

  it('形状不对（顶层非对象 / v 或 positions 或 savedAt 缺失）→ null', () => {
    const storage = new MemoryStorage()
    const bads = [
      '42',
      '"str"',
      'null',
      '[{"v":1}]',
      JSON.stringify({ positions: {}, savedAt: 1 }),
      JSON.stringify({ v: 1, savedAt: 1 }),
      JSON.stringify({ v: 1, positions: {} }),
      JSON.stringify({ v: 1, positions: 'nope', savedAt: 1 }),
      JSON.stringify({ v: 1, positions: {}, savedAt: 'yesterday' })
    ]
    for (const raw of bads) {
      storage.setItem(KEY, raw)
      const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
      expect(store.load(), `raw=${raw} 应判 null`).toBeNull()
    }
  })

  it('JSON 损坏 → null 且不抛', () => {
    const storage = new MemoryStorage()
    storage.setItem(KEY, '{"v":1,"positions":')
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    expect(() => store.load()).not.toThrow()
    expect(store.load()).toBeNull()
  })
})

describe('sanitizePositions — 白名单式清洗', () => {
  it('非对象（null / undefined / 标量 / 数组）→ {}', () => {
    for (const raw of [null, undefined, 'x', 42, true, [{ x: 1, y: 2 }]]) {
      expect(sanitizePositions(raw), `raw=${String(raw)} 应得 {}`).toEqual({})
    }
  })

  it('只保留 x / y 都是有限数字的条目，其余丢弃', () => {
    expect(
      sanitizePositions({
        ok: { x: 1, y: 2 },
        neg: { x: -3.5, y: 0 },
        nanX: { x: Number.NaN, y: 0 },
        infY: { x: 0, y: Number.POSITIVE_INFINITY },
        strX: { x: '1', y: 2 },
        missingY: { x: 1 },
        nullEntry: null,
        scalarEntry: 7
      })
    ).toEqual({ ok: { x: 1, y: 2 }, neg: { x: -3.5, y: 0 } })
  })

  it('输出条目只带 x / y（多余字段丢弃）', () => {
    expect(
      sanitizePositions({ a: { x: 1, y: 2, extra: 'keep-out' } })
    ).toEqual({ a: { x: 1, y: 2 } })
  })
})

describe('持久化失败 — 内存副本兜底', () => {
  it('setItem 抛异常 → save 返回 null，current 已更新，load 仍从内存拿到', () => {
    const storage = new MemoryStorage()
    storage.setItem = () => {
      throw new Error('QuotaExceededError')
    }
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    const saved = store.save({ a: { x: 1, y: 2 } })
    expect(saved).toBeNull()
    expect(store.current.value?.positions).toEqual({ a: { x: 1, y: 2 } })
    expect(store.load()?.positions).toEqual({ a: { x: 1, y: 2 } })
  })

  it('无 storage（storage: undefined 且 window.localStorage 缺失）→ 仅内存可用', () => {
    withoutWindowLocalStorage(() => {
      const store = createTopologyLayoutStore({ layoutKey: 'route-topology' })
      const saved = store.save({ a: { x: 1, y: 2 } })
      expect(saved).toBeNull()
      expect(store.current.value?.positions).toEqual({ a: { x: 1, y: 2 } })
      expect(store.load()?.positions).toEqual({ a: { x: 1, y: 2 } })
      store.reset()
      expect(store.current.value).toBeNull()
      expect(store.load()).toBeNull()
    })
  })

  it('window.localStorage 访问即抛（隐私模式 SecurityError）→ 仅内存、不外抛', () => {
    const w = window as { localStorage?: unknown }
    Object.defineProperty(w, 'localStorage', {
      configurable: true,
      get() {
        throw new Error('SecurityError')
      }
    })
    try {
      const store = createTopologyLayoutStore({ layoutKey: 'route-topology' })
      expect(() => store.save({ a: { x: 1, y: 2 } })).not.toThrow()
      expect(store.save({ a: { x: 1, y: 2 } })).toBeNull()
      expect(store.load()?.positions).toEqual({ a: { x: 1, y: 2 } })
    } finally {
      delete w.localStorage
    }
  })
})

describe('patch — 单点合并且写盘', () => {
  it('与其余现存位置合并后落盘（绕过内存副本核对存储内容）', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    store.save({ a: { x: 1, y: 2 }, b: { x: 3, y: 4 } })
    const out = store.patch('b', { x: 9, y: 9 })
    expect(out).not.toBeNull()
    expect(out?.positions).toEqual({ a: { x: 1, y: 2 }, b: { x: 9, y: 9 } })
    expect(JSON.parse(storage.getItem(KEY) as string).positions).toEqual({
      a: { x: 1, y: 2 },
      b: { x: 9, y: 9 }
    })
    expect(store.load()?.positions).toEqual({ a: { x: 1, y: 2 }, b: { x: 9, y: 9 } })
  })

  it('内存为空时 patch 直接建一份并写盘', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    const out = store.patch('only', { x: 5, y: 6 })
    expect(out?.positions).toEqual({ only: { x: 5, y: 6 } })
    expect(storage.getItem(KEY)).not.toBeNull()
  })
})

describe('reset — 清键清内存', () => {
  it('清掉持久化数据与内存副本，load 归 null', () => {
    const storage = new MemoryStorage()
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    store.save({ a: { x: 1, y: 2 } })
    expect(storage.getItem(KEY)).not.toBeNull()
    store.reset()
    expect(storage.getItem(KEY)).toBeNull()
    expect(store.current.value).toBeNull()
    expect(store.load()).toBeNull()
  })

  it('removeItem 抛异常也不外抛，内存副本照清', () => {
    const storage = new MemoryStorage()
    storage.removeItem = () => {
      throw new Error('SecurityError')
    }
    const store = createTopologyLayoutStore({ layoutKey: 'route-topology', storage })
    store.save({ a: { x: 1, y: 2 } })
    expect(() => store.reset()).not.toThrow()
    expect(store.current.value).toBeNull()
  })
})
