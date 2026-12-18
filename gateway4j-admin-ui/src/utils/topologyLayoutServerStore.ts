/**
 * S27-P3：路由拓扑节点布局的「服务端为主、本机缓存」存储实现（S27-F4 的替换点）。
 *
 * 背景与裁决（plan.md 关键裁决 / docs/reference/api-contract.md §22）：布局多用户共用一份；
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
 *  - 乱序防护：每个 GET 有序号，更新的 GET、飞行中的本地变更、以及与在飞 PATCH 竞态的
 *    响应都会作废（S27-FV-c：GET 只在「无写活动整个窗口」时才允许落地覆盖）。
 *  - S27-FV-c 欠账保护：GET 落地时把队列里未发出的本地改动压在服务端快照之上（flush 失败
 *    留队后 refresh 拉回旧服务端数据不得冲掉刚拖的位置）；欠账时 syncState 落 pending 并
 *    重排补传，不谎报 synced。refresh / save / reset 都先等在飞 PATCH 落地再动手。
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
  /** 立即补传待发队列（有在飞 PATCH 先等它落地；无队列 / 不可写时空操作） */
  flush(): Promise<void>
  /**
   * 整份替换：DELETE 后把非空 positions 一次 PATCH；返回最终记录，失败 / 不可写返回 null。
   * S27-FV-c 评审注：DELETE 与 PATCH 两步【非原子】——PATCH 失败时服务端已被清空（本机
   * 仍保留数据）。页面日常保存请用 patch（合并语义，失败留队补传）/ reset；只在确需
   * 「整份替换」且能接受该风险时用 save，失败后应提示用户重试。
   */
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
  let flushPromise: Promise<void> | null = null // 当前在飞的 PATCH（S27-FV-c：refresh / save / reset 先等它落地再动手）
  let disposed = false // S27-FV-c：dispose 后不再排任何自动定时器（best-effort 那一次除外）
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
    if (disposed) return // S27-FV-c：dispose 后不再排自动定时器
    if (debounceTimer) clearTimeout(debounceTimer)
    if (backoffTimer) return // S27-P3：退避重试已在排程，会带上新条目，不再叠一层去抖
    debounceTimer = setTimeout(() => {
      debounceTimer = null
      void flush()
    }, debounceMs)
  }

  /** S27-FV-c：等在飞的写请求落地（flush / save / reset 的共同前置） */
  async function waitForFlight(): Promise<void> {
    while (flushPromise) await flushPromise.catch(() => {})
  }

  /** 429 识别：信封 10500（BusinessError，可能带 retryAfter）或裸 HTTP 429（拦截器挂 status） */
  function isRateLimited(err: unknown): boolean {
    if (err instanceof BusinessError) return err.code === ERR_RATE_LIMITED || typeof err.retryAfter === 'number'
    return (err as { status?: number } | null)?.status === 429
  }

  /**
   * retry_after 单位是秒（useBusinessErrorHandler 同口径）；拿不到退避 2 秒。
   * S27-FV-c 评审核实（读 framework4j RateLimitInterceptor / ApiResponse 源码，勿凭猜测）：
   * 后端 429 的 Retry-After 只在【HTTP 响应头】（秒），信封体没有 retry_after 字段，而
   * http.ts 拦截器构造 BusinessError 时未透传响应头 —— 生产路径 err.retryAfter 目前恒为
   * undefined，实际总是走 2s 兜底（useBusinessErrorHandler 显示 "?" 同一现状）。本函数
   * 仍按「有值就用」实现：一旦 http.ts 把 Retry-After 头透传进 BusinessError（或信封未来
   * 带字段），退避即自动变准，无需改这里。
   */
  function retryAfterMs(err: unknown): number {
    const seconds = err instanceof BusinessError ? err.retryAfter : undefined
    return typeof seconds === 'number' && seconds > 0 ? seconds * 1000 : 2000
  }

  /** 服务端记录落地：positions 胜出 + 写回本机缓存 + 记版本（飞行中变更 / 与写竞态的响应到不了这里） */
  function applyGet(record: UiLayoutRecord): void {
    version.value = record.version
    const positions = sanitizePositions(record.layout.positions)
    // S27-FV-c：队列里【未发出】的本地改动压在服务端快照之上 —— flush 失败留队后 refresh
    // 拉回的可能是旧服务端数据，不得把刚拖的位置冲掉（评审点 3）
    for (const [key, pos] of pending) {
      if (pos === null) delete positions[key]
      else positions[key] = pos
    }
    if (Object.keys(positions).length === 0) local.reset() // 服务端无位置且队列也无 → 缓存清空、current 归 null
    else local.save(positions)
    // S27-FV-c：仍有欠账 → pending + 重排补传；欠账时不得谎报 synced
    if (pending.size > 0) {
      syncState.value = 'pending'
      scheduleDebounce()
    } else {
      syncState.value = 'synced'
    }
  }

  async function load(): Promise<TopologyLayout | null> {
    // 1) 本机缓存先行：首个 await 之前的同步段就写进 current，调用方立即可见
    local.load()
    // 2) 再拉服务端覆盖
    const id = ++getSeq
    const seqAtStart = mutationSeq
    const flightAtStart = flushing // S27-FV-c：起飞时已有写在飞 → 响应可能与该写竞态（读到写前快照）
    syncState.value = 'loading'
    try {
      const record = await api.getUiLayout(opts.layoutKey)
      if (id !== getSeq) return local.current.value // 已有更新的 GET，状态归它管
      if (seqAtStart !== mutationSeq || flightAtStart || flushing) {
        // S27-P3：飞行中本地已变更（如拖动）→ 响应作废；S27-FV-c：GET 与在飞写竞态 → 同样作废
        //（响应可能是写前快照）。只在仍是本 GET 的 loading 态时落状态（reset 等已落的新状态不被回退）。
        if (id === getSeq && syncState.value === 'loading') {
          syncState.value = flushing || pending.size > 0 ? 'pending' : 'offline'
        }
        return local.current.value
      }
      applyGet(record)
      return local.current.value
    } catch {
      if (id === getSeq && syncState.value === 'loading') syncState.value = 'offline' // 被更新 GET 取代时不动状态
      // S27-P3：失败保留本机不抛；S27-FV-c 回 current（缓存快照可能已被飞行中的拖动更新）
      return local.current.value
    }
  }

  /** 发一次 PATCH（队列原子换出）；本函数假定队列非空且当前无在飞 */
  function runFlight(): Promise<void> {
    const snapshot = new Map(pending) // 原子换出：飞行中入队的新条目不会混进本次载荷
    pending.clear()
    clearTimers()
    flushing = true
    syncState.value = 'pending'
    const flight = (async () => {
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
        // S27-P3：429 按 Retry-After（拿不到 2s）退避一次，限流期不 ping-pong；
        // S27-FV-c：dispose 后不再排自动重试定时器
        if (isRateLimited(err) && backoffArmed && !disposed) {
          backoffArmed = false
          backoffTimer = setTimeout(() => {
            backoffTimer = null
            void flush()
          }, retryAfterMs(err))
        }
      } finally {
        flushing = false
        flushPromise = null
      }
    })()
    flushPromise = flight
    return flight
  }

  async function flush(): Promise<void> {
    if (!writable()) return
    if (flushPromise) await flushPromise.catch(() => {}) // S27-FV-c：在飞先等它落地，补传 / refresh 不与写竞态
    if (disposed || flushing || pending.size === 0) return
    await runFlight()
  }

  function patch(nodeKey: string, pos: NodePosition): TopologyLayout | null {
    const saved = local.patch(nodeKey, pos) // 立即更新内存副本 + 本机缓存（拖拽零延迟可见）
    mutationSeq++
    if (!writable()) return saved // S27-P3：无写权限 → 只改本机，不发请求、不入队
    backoffArmed = true // S27-FV-c：新拖动重新上膛（每个用户驱动的 429 回合仍只自动退避一次）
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
      await waitForFlight() // S27-FV-c：等在飞 PATCH 落地再 DELETE，防它晚于 DELETE 落库复活旧位置
      pending.clear() // 等待期间新入队的拖动同样作废（整份替换语义）
      clearTimers()
      const fresh = sanitizePositions(local.current.value?.positions ?? {}) // S27-FV-c：等待期间的拖动一并整份带上
      // 空布局只 DELETE（DELETE 响应即最终空记录）；非空再补一次全量 PATCH（与 DELETE 两步非原子，见接口注释）
      const deleted = await api.resetUiLayout(opts.layoutKey)
      const record = Object.keys(fresh).length === 0 ? deleted : await api.patchUiLayout(opts.layoutKey, fresh)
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
      await waitForFlight() // S27-FV-c：等在飞 PATCH 落地再 DELETE，防旧位置复活
      pending.clear() // 等待期间新入队的拖动作废（重置语义）
      clearTimers()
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
    disposed = true // S27-FV-c：此后不再排任何自动定时器（补传失败也不排 429 退避）
  }

  return { current, syncState, version, load, refresh, flush, save, patch, reset, dispose }
}
