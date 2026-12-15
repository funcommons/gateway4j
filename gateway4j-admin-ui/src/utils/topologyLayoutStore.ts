/**
 * S27-P1：路由拓扑节点位置的本机布局存储层（localStorage，版本化，异常降级到内存）。
 *
 * 背景（S27 用户裁决）：节点位置先本机持久化；本层是 S27-F4「服务端为主、本机缓存」的替换点
 * —— 接口刻意保持同步、简单，只做「键值存取 + 版本校验 + 内存副本」，不塞网络请求。
 * 契约要点：
 *   - 存储键 = `gw4j:ui-layout:<layoutKey>[:<scope>]`（scope 缺省 / 空串不拼后缀，作用域互不干扰）。
 *   - 落盘格式 = `{ v: 1, positions, savedAt }`；load 时版本不符 / JSON 损坏 / 形状不对 → null 不抛。
 *   - 持久化失败（配额 QuotaExceeded、隐私模式 SecurityError、无 storage）→ 内存副本照常更新、
 *     save 返回 null；随后 load 从内存副本兜底返回（本次拖动不丢）。
 *   - current = 最近一次已知布局的响应式副本，页面可直接 watch。
 */
import { shallowRef } from 'vue'
import type { ShallowRef } from 'vue'

/** 单个节点的画布坐标（可选自定义宽高 w/h，拖动节点角标缩放后持久化） */
export interface NodePosition { x: number; y: number; w?: number; h?: number }

/** 布局快照（v = 格式版本，当前写死 1；savedAt = 保存时刻毫秒） */
export interface TopologyLayout { v: 1; positions: Record<string, NodePosition>; savedAt: number }

/** 最小存储接口（与 localStorage 同形；测试用 MemoryStorage 替身即可） */
export interface LayoutStorage {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

export interface TopologyLayoutStore {
  /** 最近一次已知的布局（响应式，供页面直接 watch）；没有 / 损坏 = null */
  readonly current: ShallowRef<TopologyLayout | null>
  /** 读持久化数据；版本不符、JSON 损坏、形状不对 → null 且不抛异常 */
  load(): TopologyLayout | null
  /** 整份保存；持久化失败（配额、隐私模式 SecurityError、无 storage）→ 仍更新内存副本并返回 null */
  save(positions: Record<string, NodePosition>): TopologyLayout | null
  /** 只更新一个节点的位置（与其余现存位置合并后保存） */
  patch(nodeKey: string, pos: NodePosition): TopologyLayout | null
  /** 清掉持久化数据与内存副本 */
  reset(): void
}

/** 存储键前缀（gw4j 前端自留命名空间，同 gw4j_lang 一族） */
const KEY_PREFIX = 'gw4j:ui-layout'

/**
 * 白名单式清洗：只保留 x / y 都是有限数字的条目，其余丢弃；非对象（含数组）→ {}。
 * 输出条目只带 x / y，多余字段一律剥掉 —— 落盘内容保持最小形状。
 */
export function sanitizePositions(raw: unknown): Record<string, NodePosition> {
  if (raw === null || typeof raw !== 'object' || Array.isArray(raw)) return {}
  const out: Record<string, NodePosition> = {}
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    if (value === null || typeof value !== 'object' || Array.isArray(value)) continue
    const pos = value as Partial<NodePosition>
    if (Number.isFinite(pos.x) && Number.isFinite(pos.y)) {
      const next: NodePosition = { x: pos.x as number, y: pos.y as number }
      if (typeof pos.w === 'number' && Number.isFinite(pos.w) && pos.w >= 80 && pos.w <= 2000) {
        next.w = pos.w
      }
      if (typeof pos.h === 'number' && Number.isFinite(pos.h) && pos.h >= 36 && pos.h <= 1200) {
        next.h = pos.h
      }
      out[key] = next
    }
  }
  return out
}

/**
 * 缺省存储 = window.localStorage；拿不到（undefined / 访问即抛的隐私模式）→ null = 仅内存。
 * 访问 localStorage 属性本身在隐私模式下就可能抛 SecurityError，必须包 try。
 */
function resolveDefaultStorage(): LayoutStorage | null {
  try {
    const w = typeof window === 'undefined' ? null : (window as unknown as { localStorage?: unknown })
    const ls = w?.localStorage
    if (ls && typeof (ls as LayoutStorage).getItem === 'function') return ls as LayoutStorage
    return null
  } catch {
    return null
  }
}

/** 落盘 JSON → 布局快照；版本 / 形状不符 → null（不抛）。positions 过 sanitize 白名单。 */
function parseLayout(raw: string): TopologyLayout | null {
  let parsed: unknown
  try {
    parsed = JSON.parse(raw)
  } catch {
    return null
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return null
  const obj = parsed as { v?: unknown; positions?: unknown; savedAt?: unknown }
  if (obj.v !== 1) return null
  if (obj.positions === null || typeof obj.positions !== 'object' || Array.isArray(obj.positions)) return null
  if (typeof obj.savedAt !== 'number' || !Number.isFinite(obj.savedAt)) return null
  return { v: 1, positions: sanitizePositions(obj.positions), savedAt: obj.savedAt }
}

export function createTopologyLayoutStore(opts: {
  layoutKey: string // 如 'route-topology'
  scope?: string // 如用户 id；拼进存储键，不同用户 / 作用域互不干扰
  storage?: LayoutStorage // 缺省 window.localStorage；拿不到 → 仅内存
}): TopologyLayoutStore {
  const storageKey = `${KEY_PREFIX}:${opts.layoutKey}${opts.scope ? `:${opts.scope}` : ''}`
  const storage = opts.storage ?? resolveDefaultStorage()
  const current = shallowRef<TopologyLayout | null>(null)

  function load(): TopologyLayout | null {
    if (!storage) return current.value // S27-P1：无 storage → 内存副本兜底
    let raw: string | null
    try {
      raw = storage.getItem(storageKey)
    } catch {
      return current.value // S27-P1：读失败 → 内存副本兜底
    }
    if (raw === null) return current.value // S27-P1：键不存在（含保存失败过）→ 内存副本兜底
    const parsed = parseLayout(raw)
    if (!parsed) return null // S27-P1：持久化内容不可用 → null（内存副本不动，防误清）
    current.value = parsed
    return parsed
  }

  function save(positions: Record<string, NodePosition>): TopologyLayout | null {
    const layout: TopologyLayout = {
      v: 1,
      positions: sanitizePositions(positions),
      savedAt: Date.now()
    }
    current.value = layout // S27-P1：内存副本无条件更新（持久化失败也不丢本次拖动）
    if (!storage) return null // S27-P1：无处落盘 = 持久化失败（契约口径）
    try {
      storage.setItem(storageKey, JSON.stringify(layout))
    } catch {
      return null // S27-P1：配额 / 隐私模式 → null，内存已更新
    }
    return layout
  }

  function patch(nodeKey: string, pos: NodePosition): TopologyLayout | null {
    const merged = { ...(current.value?.positions ?? {}), [nodeKey]: pos }
    return save(merged)
  }

  function reset(): void {
    if (storage) {
      try {
        storage.removeItem(storageKey)
      } catch {
        // S27-P1：清不掉就留着（下次 save 会整份覆盖），内存副本照清
      }
    }
    current.value = null
  }

  return { current, load, save, patch, reset }
}
