/**
 * S26-F1：拓扑布局 composable —— 自 views-v2/overview/Overview.vue 原样抽出（公式逐字段一致；总览改用，S26-F2 复用）。
 * 数据源二选一：指标模式（总览）= traffic + trafficFailed，meta/网关统计/上游 chip/边标签取流量 path；
 * 配置模式（新页）= routeInfo，meta = 配置 path（缺省同一占位）、showStats 全 false / up 全 null /
 * 网关不带统计、边标签 = 配置 path ‖ condition。纯函数 toNum / formatMs / formatQps 在此导出复用。
 */
import { computed, ref, type ComputedRef, type Ref } from 'vue'
import type { TopologyNode, TopologyEdge } from '@/api/misc'
import type { RouteTrafficSummaryItem, RouteTrafficUpstream } from '@/api/v2'
import type { NodePosition } from '@/utils/topologyLayoutStore'

/** i18n 文案函数（vue-i18n Composer t 同形；不新增文案 key） */
export type TopologyText = (key: string, named?: Record<string, unknown>) => string

/** S26-F2 配置模式数据源：listRoutes() 展平后的路由信息索引 */
export interface TopologyRouteInfo {
  name?: string
  path?: string
  /** S27-F1a：遮蔽预警级别（certain = 确定遮蔽 / possible = 可能遮蔽）；缺省 = 无预警 */
  shadowLevel?: 'certain' | 'possible'
  /** S27-F1a：预警明细（节点标记 title 逐条展示） */
  shadowMessages?: string[]
}

export interface LaidNode {
  key: string // 节点 testid 后缀：client / gateway / chain-global / dispatch-<id> / backend-<id>
  eid: string // 边端点与上游 chip 名：client / gw / chain / <routeId>（gw 与 gateway testid 故意不同名）
  routeId: string | null // 下钻参数（OPT-1）：路由节点 = eid；client/gateway/chain 固定虚拟节点为 null 不走路由下钻
  kind: 'client' | 'gateway' | 'chain' | 'dispatch' | 'backend'
  name: string
  typeLabel: string
  icon: string
  meta: string
  showStats: boolean
  qpsText: string
  p95Text: string
  up: RouteTrafficUpstream | null
  /** S14-U2：路由绑定插件名（S23-U2 单列表 string[]；route_plugins 任一非空才有行）；固定节点与全空路由为 null 不渲染 */
  plugins: string[] | null
  /** S17-U3 S-10：草稿路由（topology.route_status==='DRAFT'，可选字段旧后端缺省 → false）
   *  —— 节点降饱和 + 「草稿」角标；草稿未注册到网关，画成同样执行节点会误导 */
  draft: boolean
  /** S26-F1 新增：路由生命周期原文（route_status 可选字段，缺省 → null）；总览渲染不用，
   *  S26-F2 showLifecycle=true 时由 TopologyGraph 作角标数据源 */
  routeStatus: string | null
  /** S26-F3 追加 C：紧凑节点标记（组件转 is-compact 修饰类收内边距/行距）；
   *  仅布局 compact 选项下的路由节点带，指标模式与固定节点不带（逐字段不变） */
  compact?: boolean
  /** S27-F1a：遮蔽预警级别与明细（配置模式 routeInfo 透传；指标模式与固定节点不带） */
  shadowLevel?: 'certain' | 'possible'
  shadowMessages?: string[]
  x: number
  y: number
  w: number
  h: number
}

export interface LaidEdge {
  key: string
  d: string
  mx: number
  my: number
  label: string
}

/** Long→String 契约兜底：数值/数值字符串归一，null/undefined → NaN（展示为 —） */
export function toNum(v: unknown): number {
  if (v == null) return NaN
  if (typeof v === 'number') return v
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

export function formatMs(v: number): string {
  return Number.isFinite(v) ? `${v} ms` : '—'
}

export function formatQps(s?: RouteTrafficSummaryItem): string {
  const n = toNum(s?.qps)
  return Number.isFinite(n) ? String(Math.round(n)) : '—'
}

const ROW_PITCH = 136
const TOP_PAD = 20
/** 列横坐标：client 第 0 列 / gateway 第 1 列 / chain 第 2 列（S14-U2 动态列整体右移一层）/ 动态根从第 3 列起逐层推进 */
const colX = (depth: number) => (depth === 0 ? 20 : depth === 1 ? 176 : 348 + (depth - 2) * 220)
const KIND_W: Record<LaidNode['kind'], number> = { client: 112, gateway: 148, chain: 188, dispatch: 168, backend: 188 }

interface TopologyLayoutOptions {
  topoNodes: Ref<TopologyNode[]>
  topoEdges: Ref<TopologyEdge[]>
  text: TopologyText
  /**
   * S26-F3 追加 B：起点模式。缺省 'full' = 总览现状（client→gateway→chain→路由，根路由第 3 列起）；
   * 'gateway' = 路由拓扑页专用：去掉「客户端」「插件链（共享段）」固定节点，网关集群为起点
   * （第 0 列 x=20），根路由从第 2 列（x=colX(2)=348）起排，并新增 网关→每个根路由 的合成边
   * （标签 = 根路由配置 path，缺省不显示）。仅配置模式使用；指标模式必须传缺省（逐字段不变）。
   * 根路由不放第 1 列（x=176）：与网关右缘（168）只剩 8px，边与路径标签会压节点。
   */
  origin?: 'full' | 'gateway'
  /**
   * S26-F3 追加 C：紧凑尺寸（仅配置模式消费）：路由节点高度 52（插件 chips 行 +22）、
   * 行距 92；节点带 compact 标记（组件转 is-compact 修饰类收内边距）。指标模式忽略。
   */
  compact?: boolean
  /**
   * S27-F1a：位置覆盖（路由拓扑页拖动布局，NodePosition 来自 utils/topologyLayoutStore）。
   * 自动布局算完后按节点 key 覆盖 x/y；画布宽高按覆盖后的实际位置求包围盒；没有覆盖的
   * 节点（如新建路由）保持自动布局位置。可选；缺省（不传）= 现状一字不变。
   */
  positions?: Ref<Record<string, NodePosition>>
}
interface TopologyLayoutResult { nodes: ComputedRef<LaidNode[]>; edges: ComputedRef<LaidEdge[]>; canvasW: ComputedRef<number>; canvasH: ComputedRef<number> }

/** 固定 client/gateway/chain + 动态节点分层（列=拓扑深度，行=同层序号）；两模式仅数据源分支不同，公式全共享 */
export function useTopologyLayout(
  options: TopologyLayoutOptions & (
    | { traffic: Ref<RouteTrafficSummaryItem[]>; trafficFailed: Ref<boolean>; routeInfo?: undefined }
    | { routeInfo: Ref<Map<string, TopologyRouteInfo>>; traffic?: undefined; trafficFailed?: undefined }
  )
): TopologyLayoutResult {
  const { topoNodes, topoEdges, text } = options
  // 模式判定：传 routeInfo = 配置模式；否则指标模式（原总览实现路径）
  const isMetric = !options.routeInfo
  // S26-F3 追加 B/C：gateway 起点模式（仅路由拓扑页）与紧凑尺寸；缺省 = 现状逐字段不变
  const gwOrigin = options.origin === 'gateway'
  const compact = options.compact === true
  const traffic: Ref<RouteTrafficSummaryItem[]> = options.traffic ?? (ref([]) as Ref<RouteTrafficSummaryItem[]>)
  const trafficFailed: Ref<boolean> = options.trafficFailed ?? (ref(false) as Ref<boolean>)
  const routeInfo = options.routeInfo

  // 网关节点统计（原 Overview sumQps / meanP95 同口径，仅指标模式消费）
  const sumQps = computed(() => traffic.value.reduce((acc, s) => acc + (toNum(s.qps) || 0), 0))
  const meanP95 = computed(() => {
    const vals = traffic.value.map((s) => toNum(s.p95_latency_ms)).filter(Number.isFinite)
    return vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : NaN
  })

  const nodes = computed<LaidNode[]>(() => {
    const trafficById = new Map(traffic.value.map((s) => [s.route_id, s]))
    const infoOf = (id: string) => routeInfo?.value.get(id)
    const parentOf = new Map<string, string>()
    for (const e of topoEdges.value) parentOf.set(e.target_id, e.source_id)

    // 深度 = 沿 parent 链逐跳 +1（无父 → full 模式第 3 列（第 2 列让给 S14-U2 插件链节点）/
    // gateway 起点第 2 列（紧贴网关只剩 8px 会压边标签，见 options.origin 注释）；seen 防环）
    const depthOf = (id: string): number => {
      let d = gwOrigin ? 2 : 3
      let p = parentOf.get(id)
      const seen = new Set([id])
      while (p != null && !seen.has(p)) { seen.add(p); d += 1; p = parentOf.get(p) }
      return d
    }

    // 行号：固定节点先占各自列第 0 行，动态层独立计数，同层按 topology.nodes 原序
    const layerRows = new Map<number, number>()
    const nextRow = (depth: number) => { const r = layerRows.get(depth) ?? 0; layerRows.set(depth, r + 1); return r }
    nextRow(0)
    if (!gwOrigin) {
      nextRow(1)
      nextRow(2)
    }

    // 固定节点缺省字段工厂
    const base = (p: Partial<LaidNode> & Pick<LaidNode, 'key' | 'eid' | 'kind' | 'name' | 'icon'>): LaidNode =>
      ({ typeLabel: '', meta: '', showStats: false, qpsText: '', p95Text: '', up: null, routeId: null, plugins: null, draft: false, routeStatus: null, x: colX(0), y: TOP_PAD, w: KIND_W.client, h: 40, ...p })

    const laid: LaidNode[] = gwOrigin
      // S26-F3 追加 B：gateway 起点 —— 唯一固定节点「网关集群」（配置模式无统计，h=40，第 0 列）
      ? [
          base({
            key: 'gateway', eid: 'gw', kind: 'gateway', name: text('v2.overview.nodeGateway'), icon: 'ri-cpu-line',
            x: colX(0), w: KIND_W.gateway, h: 40
          })
        ]
      : [
          base({ key: 'client', eid: 'client', kind: 'client', name: text('v2.overview.clientLabel'), icon: 'ri-global-line' }),
          // 指标模式带统计（trafficFailed → —）；配置模式网关不带统计（S26-F2 裁决①：
          // 无统计行 → 高度与 client 同为 40，不留指标模式的 76；其余形状不变）
          base({
            key: 'gateway', eid: 'gw', kind: 'gateway', name: text('v2.overview.nodeGateway'), icon: 'ri-cpu-line',
            showStats: isMetric, x: colX(1), w: KIND_W.gateway, h: isMetric ? 76 : 40,
            qpsText: isMetric ? (trafficFailed.value ? '—' : String(Math.round(sumQps.value))) : '',
            p95Text: isMetric ? (trafficFailed.value ? '—' : formatMs(Math.round(meanP95.value))) : ''
          }),
          // S14-U2：全局插件链节点，位于网关集群与路由根之间；正文两行/降级一行在模板按 chainInfo 渲染
          base({
            key: 'chain-global', eid: 'chain', kind: 'chain', name: text('v2.overview.nodeChain'), icon: 'ri-plug-line',
            x: colX(2), w: KIND_W.chain, h: 72
          })
        ]

    for (const raw of topoNodes.value) {
      if (raw.type !== 'DISPATCH' && raw.type !== 'BACKEND') continue
      const isDispatch = raw.type === 'DISPATCH'
      const kind = isDispatch ? 'dispatch' : 'backend'
      const s = trafficById.get(raw.id)
      const up = isMetric ? (s?.upstream ?? null) : null
      // S14-U2 / S23-U2：路由绑定插件（旧后端 route_plugins 缺省 → 按空，全空不渲染行不涨高）
      const rp = Array.isArray(raw.route_plugins) ? raw.route_plugins : []
      const hasPlugins = rp.length > 0
      // S17-U3 S-10：草稿视觉态（route_status 为后端待补可选字段；status 是流量健康位勿混用）
      const draft = String((raw as { route_status?: unknown }).route_status ?? '') === 'DRAFT'
      // S26-F1：生命周期原文随节点透传（S26-F2 角标数据源；总览不消费）
      const rawStatus = (raw as { route_status?: unknown }).route_status
      const routeStatus = typeof rawStatus === 'string' && rawStatus !== '' ? rawStatus : null
      laid.push({
        key: isDispatch ? `dispatch-${raw.id}` : `backend-${raw.id}`, eid: raw.id, kind, routeId: raw.id,
        name: raw.name || (isMetric ? s?.route_name : infoOf(raw.id)?.name) || raw.id,
        typeLabel: isDispatch ? text('v2.overview.nodeDispatch') : text('v2.overview.nodeBackend'),
        icon: isDispatch ? 'ri-git-merge-line' : 'ri-git-branch-line',
        meta: (isMetric ? s?.path : infoOf(raw.id)?.path) || text('v2.routes.placeholder'),
        showStats: isMetric,
        qpsText: isMetric ? formatQps(s) : '',
        p95Text: isMetric ? formatMs(toNum(s?.p95_latency_ms)) : '',
        up,
        plugins: hasPlugins ? rp : null,
        draft,
        routeStatus,
        // S27-F1a：遮蔽预警透传（配置模式 routeInfo 条目；无预警 / 指标模式 → undefined 不渲染）
        shadowLevel: infoOf(raw.id)?.shadowLevel,
        shadowMessages: infoOf(raw.id)?.shadowMessages,
        x: colX(depthOf(raw.id)),
        // S26-F3 追加 C：紧凑模式行距 92（原 136）；高度 52 + 插件行 22（原 84 基础）
        y: TOP_PAD + nextRow(depthOf(raw.id)) * (compact ? 92 : ROW_PITCH),
        w: KIND_W[kind],
        h: compact ? 52 + (hasPlugins ? 22 : 0) : 84 + (up ? 34 : 0) + (hasPlugins ? 22 : 0),
        ...(compact ? { compact: true } : {}) // 指标模式不带该字段（逐字段不变）
      })
    }
    // S27-F1a：位置覆盖 —— 按 key 覆盖 x/y（拖动布局）；canvasW/H 按覆盖后的实际位置求包围盒
    const posMap = options.positions?.value
    if (posMap) {
      for (const n of laid) {
        const p = posMap[n.key]
        if (p) {
          n.x = p.x
          n.y = p.y
        }
      }
    }
    return laid
  })

  const canvasH = computed(() => Math.max(480, nodes.value.reduce((m, n) => Math.max(m, n.y + n.h), 0) + TOP_PAD))
  const canvasW = computed(() => Math.max(620, nodes.value.reduce((m, n) => Math.max(m, n.x + n.w), 0) + 24))

  // ── 连线 derivation ──────────────────────────────────────────────────────
  const edges = computed<LaidEdge[]>(() => {
    const nodeByEid = new Map(nodes.value.map((n) => [n.eid, n]))
    const trafficById = new Map(traffic.value.map((s) => [s.route_id, s]))
    const infoOf = (id: string) => routeInfo?.value.get(id)
    // 边标签：指标模式优先流量 path，配置模式优先配置 path；都缺省回退 condition 原文
    const labelOf = (eid: string, fallback: string) =>
      isMetric ? (trafficById.get(eid)?.path || fallback) : (infoOf(eid)?.path || fallback)
    const parented = new Set(topoEdges.value.map((e) => e.target_id))
    const out: LaidEdge[] = []

    // 水平贝塞尔：源右缘中点 → 目标左缘中点，控制点水平外推
    const push = (from: LaidNode, to: LaidNode, label: string) => {
      const sx = from.x + from.w
      const sy = from.y + from.h / 2
      const tx = to.x
      const ty = to.y + to.h / 2
      const dx = Math.max(36, (tx - sx) / 2)
      out.push({
        key: `topo-edge-${from.eid}-${to.eid}`,
        d: `M ${sx} ${sy} C ${sx + dx} ${sy}, ${tx - dx} ${ty}, ${tx} ${ty}`,
        mx: (sx + tx) / 2,
        my: (sy + ty) / 2,
        label
      })
    }

    const client = nodeByEid.get('client')
    const gw = nodeByEid.get('gw')
    const chain = nodeByEid.get('chain')

    if (gwOrigin) {
      // S26-F3 追加 B：gateway → 每个根路由各一条合成边，标签 = 根路由配置 path（缺省不显示）
      if (gw) {
        for (const n of nodes.value) {
          if (n.kind === 'gateway' || parented.has(n.eid)) continue
          push(gw, n, labelOf(n.eid, ''))
        }
      }
    } else {
      if (client && gw) push(client, gw, '')
      // S14-U2：gw → 插件链（无标签）
      if (gw && chain) push(gw, chain, '')

      // chain → 每个根节点（无父的 DISPATCH / 无父直连 BACKEND），标签契约不变
      for (const n of nodes.value) {
        if (n.kind === 'client' || n.kind === 'gateway' || n.kind === 'chain' || parented.has(n.eid)) continue
        if (chain) push(chain, n, labelOf(n.eid, ''))
      }
    }

    // 分发→后置条件边（嵌套分发同样按 edges 走），标签优先 path，回退 condition 原文
    for (const e of topoEdges.value) {
      const from = nodeByEid.get(e.source_id)
      const to = nodeByEid.get(e.target_id)
      if (!from || !to) continue
      push(from, to, labelOf(e.target_id, e.condition || ''))
    }
    return out
  })

  return { nodes, edges, canvasW, canvasH }
}
