/**
 * S27-P3：路由拓扑节点布局的「服务端为主、本机缓存」存储实现（S27-F4 的替换点）。
 *
 * 背景与裁决（plan.md 关键裁决 / docs/API_CONTRACT.md §22）：布局多用户共用一份；
 * 进页先用本机缓存立即渲染，再拉服务端覆盖；拖完防抖 ~1s 只 PATCH 被拖动的节点
 * （服务端合并语义，并发各改各的互不覆盖）；失败留在本机待发队列等下次补传。
 *
 * 契约要点：
 *  - 接口与 TopologyLayoutStore（src/utils/topologyLayoutStore.ts）同形：current（同一
 *    ShallowRef 语义）/ load / save / patch / reset；load / save / reset 因走网络是 async，
 *    patch 保持同步同签名（拖拽热路径不 await）。
 *  - 本机缓存直接复用 createTopologyLayoutStore（含 sanitize / 损坏降级）；current 别名
 *    它的响应式副本 —— 本机任何写入自动可见，无双份状态。
 *  - syncState：idle（未拉过）/ loading（GET 在途）/ pending（有待发补丁）/ synced（最近
 *    一次同步成功）/ offline（最近一次同步失败，等下次 patch / flush / refresh 补传）。
 *  - version：服务端乐观版本号（字符串，Long→String；缺记录 "0"），每次写成功后更新。
 *  - writable()=false（无 route:edit）：patch / save / reset 只改本机（内存 + 缓存），
 *    不发任何写请求；GET 不受限。
 *  - 乱序防护：每个 GET 有序号，更新的 GET 或飞行中的本地变更都会作废旧响应。
 */
import { ref } from 'vue'
import type { Ref, ShallowRef } from 'vue'
import { BusinessError, ERR_RATE_LIMITED } from '@/api/http'
import * as uiLayoutApi from '@/api/uiLayout'
import type { UiLayoutApi, UiLayoutRecord } from '@/api/uiLayout'
import { createTopologyLayoutStore, sanitizePositions } from './topologyLayoutStore'
import type { LayoutStorage, NodePosition, TopologyLayout } from './topologyLayoutStore'

/** 同步状态（页面据此显示「已保存 / 保存中 / 离线，稍后重试」） */
export type LayoutSyncState = 'idle' | 'loading' | 'pending' | 'synced' | 'offline'

export interface ServerTopologyLayoutStore {
  /** 最近一次已知布局（响应式；本机缓存与服务端覆盖共用这一份） */
  readonly current: ShallowRef<TopologyLayout | null>
  readonly syncState: Ref<LayoutSyncState>
  readonly version: Ref<string | null>
  /** 进页加载：先本机缓存（同步段可见），再 GET 服务端覆盖；失败保留本机，不抛 */
  load(): Promise<TopologyLayout | null>
  /** 刷新：先补传待发队列，再重新 GET（窗口重获焦点 / 拓扑重拉时调用） */
  refresh(): Promise<void>
  /** 立即补传待发队列（无队列 / 在飞时是空操作） */
  flush(): Promise<void>
  /** 整份替换：DELETE 后把非空 positions 一次 PATCH；返回最终记录，失败 / 不可写返回 null */
  save(positions: Record<string, NodePosition>): Promise<UiLayoutRecord | null>
  /** 单点更新：立即改本机；可写时入队，去抖后合并成一次 PATCH（同步，拖拽热路径） */
  patch(nodeKey: string, pos: NodePosition): TopologyLayout | null
  /** 重置：DELETE（清服务端）+ 清本机缓存 + 清待发队列 */
  reset(): Promise<void>
  /** 卸载 / 离页：清定时器并尽力补传一次（best effort，不保证送达） */
  dispose(): void
}

export function createServerTopologyLayoutStore(opts: {
  layoutKey: string
  /** 缺省恒 true；接线票按 canEdit('route') 传入（写布局影响所有用户） */
  writable?: () => boolean
  /** 缺省真实现（src/api/uiLayout.ts）；测试可注入替身 */
  api?: UiLayoutApi
  /** 拖拽防抖，缺省 1000ms */
  debounceMs?: number
  /** 本机缓存存储，缺省 window.localStorage（拿不到 → 仅内存）；测试注入 MemoryStorage */
  storage?: LayoutStorage
}): ServerTopologyLayoutStore {
  const api = opts.api ?? uiLayoutApi
  const writable = opts.writable ?? (() => true)
  const debounceMs = opts.debounceMs ?? 1000

  // 本机缓存层（S27-P1 复用）；current 别名它的副本，本机写入自动同步
  const local = createTopologyLayoutStore({ layoutKey: opts.layoutKey, storage: opts.storage })
  const current = local.current
  const syncState = ref<LayoutSyncState>('idle')
  const version = ref<string | null>(null)

  const pending = new Map<string, NodePosition | null>() // 待发补丁（同 key 后写覆盖前写）
  let debounceTimer: ReturnType<typeof setTimeout> | null = null
  let backoffTimer: ReturnType<typeof setTimeout> | null = null
  let flushing = false
  let getSeq = 0 // 乱序防护：新 GET 使旧 GET 响应作废
  let mutationSeq = 0 // 本地状态代次：GET 起飞后的本地变更使其响应作废
  let backoffArmed = true // 每 429 只自动退避重试一次；patch 或成功后重新上膛

  function clearTimers(): void {
    if (debounceTimer) clearTimeout(debounceTimer)
    if (backoffTimer) clearTimeout(backoffTimer)
    debounceTimer = null
    backoffTimer = null
  }

  function scheduleDebounce(): void {
    if (debounceTimer) clearTimeout(debounceTimer)
    if (backoffTimer) return // S27-P3：退避重试已在排程，会带上新条目，不再叠一层去抖
    debounceTimer = setTimeout(() => {
      debounceTimer = null
      void flush()
    }, debounceMs)
  }

  /** 429 识别：信封 10500（BusinessError，可能带 retryAfter）或裸 HTTP 429（拦截器挂 status） */
  function isRateLimited(err: unknown): boolean {
    if (err instanceof BusinessError) return err.code === ERR_RATE_LIMITED || typeof err.retryAfter === 'number'
    return (err as { status?: number } | null)?.status === 429
  }

  /** retry_after 单位是秒（useBusinessErrorHandler 同口径）；拿不到退避 2 秒 */
  function retryAfterMs(err: unknown): number {
    const seconds = err instanceof BusinessError ? err.retryAfter : undefined
    return typeof seconds === 'number' && seconds > 0 ? seconds * 1000 : 2000
  }

  /** 服务端记录落地：positions 胜出 + 写回本机缓存 + 记版本（飞行中变更的响应到不了这里） */
  function applyGet(record: UiLayoutRecord): void {
    version.value = record.version
    const positions = sanitizePositions(record.layout.positions)
    if (Object.keys(positions).length === 0) local.reset() // 服务端无位置 → 缓存清空、current 归 null
    else local.save(positions)
    syncState.value = 'synced'
  }

  async function load(): Promise<TopologyLayout | null> {
    // 1) 本机缓存先行：首个 await 之前的同步段就写进 current，调用方立即可见
    const cached = local.load()
    // 2) 再拉服务端覆盖
    const id = ++getSeq
    const seqAtStart = mutationSeq
    syncState.value = 'loading'
    try {
      const record = await api.getUiLayout(opts.layoutKey)
      if (id !== getSeq) return local.current.value // 已有更新的 GET，状态归它管
      if (seqAtStart !== mutationSeq) {
        // S27-P3：飞行中本地已变更（如拖动）→ 服务端响应作废，不覆盖更新的本地状态
        syncState.value = pending.size > 0 ? 'pending' : 'offline'
        return local.current.value
      }
      applyGet(record)
      return local.current.value
    } catch {
      if (id === getSeq) syncState.value = 'offline' // 被更新 GET 取代时不动状态
      return cached // S27-P3：失败保留本机，不抛
    }
  }

  async function flush(): Promise<void> {
    if (flushing || pending.size === 0 || !writable()) return
    const snapshot = new Map(pending) // 原子换出：飞行中入队的新条目不会混进本次载荷
    pending.clear()
    clearTimers()
    flushing = true
    syncState.value = 'pending'
    const payload: Record<string, NodePosition | null> = {}
    for (const [key, pos] of snapshot) payload[key] = pos
    try {
      const record = await api.patchUiLayout(opts.layoutKey, payload)
      version.value = record.version
      backoffArmed = true
      if (pending.size > 0) {
        syncState.value = 'pending'
        scheduleDebounce() // S27-P3：飞行中新拖动 → 再排一次补传
      } else {
        syncState.value = 'synced'
      }
    } catch (err) {
      // 条目放回（飞行中入队的新值优先，不回退成旧值）
      for (const [key, pos] of snapshot) if (!pending.has(key)) pending.set(key, pos)
      syncState.value = 'offline'
      // S27-P3：429 按 Retry-After（拿不到 2s）退避一次，限流期不 ping-pong
      if (isRateLimited(err) && backoffArmed) {
        backoffArmed = false
        backoffTimer = setTimeout(() => {
          backoffTimer = null
          void flush()
        }, retryAfterMs(err))
      }
    } finally {
      flushing = false
    }
  }

  function patch(nodeKey: string, pos: NodePosition): TopologyLayout | null {
    const saved = local.patch(nodeKey, pos) // 立即更新内存副本 + 本机缓存（拖拽零延迟可见）
    mutationSeq++
    if (!writable()) return saved // S27-P3：无写权限 → 只改本机，不发请求、不入队
    pending.set(nodeKey, pos)
    syncState.value = 'pending'
    scheduleDebounce()
    return saved
  }

  async function save(positions: Record<string, NodePosition>): Promise<UiLayoutRecord | null> {
    const clean = sanitizePositions(positions)
    local.save(clean) // 先落本机（服务端失败也不丢），并作废在途 GET 的覆盖
    mutationSeq++
    if (!writable()) return null
    pending.clear() // S27-P3：整份替换 → 旧补丁全部作废
    clearTimers()
    syncState.value = 'pending'
    try {
      const deleted = await api.resetUiLayout(opts.layoutKey)
      // 空布局只 DELETE（DELETE 响应即最终空记录）；非空再补一次全量 PATCH
      const record = Object.keys(clean).length === 0 ? deleted : await api.patchUiLayout(opts.layoutKey, clean)
      version.value = record.version
      syncState.value = 'synced'
      return record
    } catch {
      syncState.value = 'offline'
      return null
    }
  }

  async function reset(): Promise<void> {
    pending.clear()
    clearTimers()
    local.reset() // 清本机缓存 + 内存副本（无论服务端成败）
    mutationSeq++
    if (!writable()) return
    syncState.value = 'pending'
    try {
      const record = await api.resetUiLayout(opts.layoutKey)
      version.value = record.version
      syncState.value = 'synced'
    } catch {
      syncState.value = 'offline'
    }
  }

  async function refresh(): Promise<void> {
    await flush() // patch / flush / refresh 三补传入口之一：先把欠账发掉，再拉最新
    await load()
  }

  function dispose(): void {
    clearTimers()
    if (writable() && pending.size > 0) void flush() // best effort，不等待、不保证送达
  }

  return { current, syncState, version, load, refresh, flush, save, patch, reset, dispose }
}
