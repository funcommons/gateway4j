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

/** 主动护栏诊断单条告警（后端 /v1/routes/diagnostics 返回） */
export interface DiagnosticItem {
  code?: string
  severity: 'ERROR' | 'WARN' | 'INFO' | string
  route_id?: string | null
  plugin_id?: string | null
  title?: string | null
  detail?: string | null
  message?: string | null
  suggestion?: string | null
}

/** S26-F2 配置模式数据源：listRoutes() 展平后的路由信息索引 */
export interface TopologyRouteInfo {
  name?: string
  path?: string
  /** 匹配域名（Host 谓词或分发路由 HEADER Host EQ 条件） */
  host?: string
  /** 服务上游地址（游离服务无 path 时在节点副标题展示） */
  upstreamUrl?: string
  /** 节点备注（可空；非空时在拓扑节点卡片上展示） */
  remark?: string
  /** 四层节点角色：domain（域名）/ rule（路径/条件）/ service（服务） */
  nodeRole?: 'domain' | 'rule' | 'service'
  /** 过滤器数量与悬停详情 */
  filterCount?: number
  filterTitle?: string
  /** 谓词数量与悬停详情（不含 Host=/Path= 一等公民字段） */
  predicateCount?: number
  predicateTitle?: string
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
  /** 四层角色细分：域名 / 路径条件 / 服务 */
  nodeRole?: 'domain' | 'rule' | 'service'
  name: string
  typeLabel: string
  icon: string
  /** 路由匹配域名（Host 谓词或分发路由 Host 条件；缺省空串不渲染） */
  host?: string
  /** 节点备注（可空；非空时在拓扑节点上显示） */
  remark?: string
  meta: string
  showStats: boolean
  qpsText: string
  p95Text: string
  up: RouteTrafficUpstream | null
  /** S14-U2：路由绑定插件名（S23-U2 单列表 string[]；route_plugins 任一非空才有行）；固定节点与全空路由为 null 不渲染 */
  plugins: string[] | null
  /** 当前节点插件数（仅 > 0 时在节点展示） */
  pluginCount?: number
  /** 当前节点插件名列表提示（悬停展示） */
  pluginTitle?: string
  /** 当前节点过滤器数（仅 > 0 时在节点展示） */
  filterCount?: number
  filterTitle?: string
  /** 当前节点谓词数（仅 > 0 时在节点展示） */
  predicateCount?: number
  predicateTitle?: string
  /** 当前节点启用放行规则数（全插件聚合，仅 > 0 时在节点显性展示） */
  bypassCount?: number
  bypassTitle?: string
  /** 主动护栏诊断告警数（仅 > 0 时在节点展示） */
  diagnosticCount?: number
  /** 主动护栏诊断最高严重级 */
  diagnosticSeverity?: 'ERROR' | 'WARN'
  /** 主动护栏诊断悬停明细（多行：[title] detail -> suggestion） */
  diagnosticTitle?: string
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
  /** S28-U3：显式两端 eid（旧实现从 key 正则反拆，id 含连字符时贪婪拆错 → 拖动跟随失效） */
  from: string
  to: string
  d: string
  mx: number
  my: number
  label: string
  /** S28-U2：完整标签文字（截断前的原文；组件放 <title>，未截断 = label） */
  fullLabel: string
  /** S28-U2：挪位后仍压节点 / 其它标签 → true（组件画底板 + data-overlap） */
  overlap: boolean
  /** S28-U2：标签锚点（曲线上 t 处的点；组件渲染 text y = ly − 7） */
  lx: number
  ly: number
  /** S28-U2：展示文字估宽（R6 公式，≥ 真实宽度 − 1px；组件底板按它定宽） */
  lw: number
  /** S28-U2：锚点参数 t ∈ [0.15, 0.85]（0.5 = 端点中点，无遮挡时保持旧几何） */
  t: number
  /** 分发条件元信息（点击连线弹窗编辑规则时使用；合成网关边为 undefined） */
  conditionId?: string
  conditionType?: string
  operator?: string
  conditionKey?: string | null
  conditionValue?: string | null
  priority?: number
  editable?: boolean
}

// ── S28-U2：标签估宽 / 截断 / 放置（纯函数，jsdom 可测，不量 DOM）────────────
/** R6 估宽常量 —— 10.5px 等宽字体（.topo-edge-label 的 font）。ASCII 步进 6.4px ≈ 0.61em，
 *  覆盖最宽常见等宽 DejaVu Sans Mono（0.602em）；Menlo/SFMono 0.6em、Consolas 0.55em 更窄。
 *  非 ASCII（CJK / 全角 / 省略号）按 1em=10.5px 圆整到 11px 保守。整体保证：估宽 ≥ 真实宽度 − 1px。 */
export const LABEL_ASCII_W = 6.4
export const LABEL_WIDE_W = 11
/** R4：标签底宽上限（px）；列间距最多按此上限加宽 */
export const LABEL_MAX_W = 180
/** 标签渲染基线偏移与估盒高（组件 text y = 锚点 y − 7；盒 = 基线上 11px / 下 3px） */
export const LABEL_BASELINE_DY = 7
export const LABEL_BOX_H = 14
/** R3：挪位搜索范围与步长（优先离中点最近） */
const T_MIN = 0.15
const T_MAX = 0.85
const T_STEP = 0.0125
/** 放置判定安全距：标签盒外扩 4px 仍不相交才算放得下（吸收估宽 ±1px 误差） */
const LABEL_CLEAR = 4

export interface LabelBox { x: number; y: number; w: number; h: number }

/** R6：标签估宽 —— 逐字符：codePoint < 0x80 走 ASCII 步进，其余（CJK/全角/省略号）走保守宽 */
export function estimateLabelWidth(s: string): number {
  let w = 0
  for (const ch of s) w += (ch.codePointAt(0) ?? 0) < 0x80 ? LABEL_ASCII_W : LABEL_WIDE_W
  return w
}

/** R4：超上限截断加省略号（省略号按非 ASCII 保守计宽）；未超上限原样返回 */
export function capLabel(full: string): string {
  if (estimateLabelWidth(full) <= LABEL_MAX_W) return full
  let kept = ''
  for (const ch of full) {
    if (estimateLabelWidth(kept + ch) + LABEL_WIDE_W > LABEL_MAX_W) break
    kept += ch
  }
  return `${kept}…`
}

/** S28-U2：标签盒（渲染盒，供放置判定与测试；估宽已含保守余量） */
export function edgeLabelBox(e: Pick<LaidEdge, 'lx' | 'ly' | 'lw'>): LabelBox {
  return { x: e.lx - e.lw / 2, y: e.ly - LABEL_BASELINE_DY - 11, w: e.lw, h: LABEL_BOX_H }
}

/** 水平外推贝塞尔取点（源右缘中点 → 目标左缘中点；edges 与组件拖动跟随共用同一公式） */
export function edgePointAt(sx: number, sy: number, tx: number, ty: number, dx: number, t: number): { x: number; y: number } {
  const u = 1 - t
  const a = u * u * u
  const b = 3 * u * u * t
  const c = 3 * u * t * t
  const d = t * t * t
  return { x: a * sx + b * (sx + dx) + c * (tx - dx) + d * tx, y: a * sy + b * sy + c * ty + d * ty }
}

interface EdgeEndShape { x: number; y: number; w: number; h: number }

/** S28-U2：单条连线几何 + 标签放置（布局侧 edges 与拖动跟随共用同一入口）。
 *  障碍 = obstacles（节点盒）与 occupied（已放标签盒）；锚点从端点中点（t=0.5）起，
 *  被遮挡则沿曲线在 [0.15, 0.85] 内找离中点最近的空位（盒外扩 LABEL_CLEAR 不相交），
 *  全占则回落中点并标 overlap（R2：组件画底板保证可读）。空标签不参与放置。 */
export function buildEdgeGeom(p: { key: string; from: string; to: string; s: EdgeEndShape; t: EdgeEndShape; fullLabel: string; obstacles: LabelBox[]; occupied: LabelBox[] }): LaidEdge {
  const sx = p.s.x + p.s.w
  const sy = p.s.y + p.s.h / 2
  const tx = p.t.x
  const ty = p.t.y + p.t.h / 2
  const dx = Math.max(36, (tx - sx) / 2)
  const mx = (sx + tx) / 2
  const my = (sy + ty) / 2
  const fullLabel = p.fullLabel
  const label = capLabel(fullLabel)
  const lw = estimateLabelWidth(label)
  const mid = { x: mx, y: my, t: 0.5 }
  if (!label) return { key: p.key, from: p.from, to: p.to, d: `M ${sx} ${sy} C ${sx + dx} ${sy}, ${tx - dx} ${ty}, ${tx} ${ty}`, mx, my, label: '', fullLabel, overlap: false, lx: mx, ly: my, lw: 0, t: 0.5 }

  const free = (pt: { x: number; y: number }): boolean => {
    const box: LabelBox = { x: pt.x - lw / 2, y: pt.y - LABEL_BASELINE_DY - 11, w: lw, h: LABEL_BOX_H }
    // 盒外扩 LABEL_CLEAR 后与障碍仍不相交才算空位（x 或 y 轴至少一侧留出安全距）
    const clear = (o: LabelBox): boolean =>
      box.x - LABEL_CLEAR >= o.x + o.w || box.x + box.w + LABEL_CLEAR <= o.x ||
      box.y - LABEL_CLEAR >= o.y + o.h || box.y + box.h + LABEL_CLEAR <= o.y
    return !p.obstacles.some((o) => !clear(o)) && !p.occupied.some((o) => !clear(o))
  }

  let anchor: { x: number; y: number; t: number } | null = free(mid) ? mid : null
  if (!anchor) {
    const cands: number[] = []
    for (let k = 1; 0.5 - k * T_STEP >= T_MIN && 0.5 + k * T_STEP <= T_MAX; k++) cands.push(0.5 - k * T_STEP, 0.5 + k * T_STEP)
    for (const tc of cands) {
      const pt = edgePointAt(sx, sy, tx, ty, dx, tc)
      if (free(pt)) {
        anchor = { x: pt.x, y: pt.y, t: tc }
        break
      }
    }
  }
  const a = anchor ?? mid
  return {
    key: p.key,
    from: p.from,
    to: p.to,
    d: `M ${sx} ${sy} C ${sx + dx} ${sy}, ${tx - dx} ${ty}, ${tx} ${ty}`,
    mx, my,
    label, fullLabel,
    overlap: anchor == null,
    lx: a.x, ly: a.y, lw, t: a.t
  }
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

// ── S29-U1：分层树布局的行带常量（y 方向）────────────────────────────────
// 行带（band）= 一片叶子占的竖直区带：带高 = 该模式最高节点（指标 140 = 84 基础 + 34 上游
// chip + 22 插件行；compact 74 = 52 + 22），行距 = max(既有行距, 带高 + 间隙)。叶子按子树
// DFS 序各占一条行带（中心 = TOP_PAD + k·行距 + 带高/2）；旧「同层按出现顺序各占一行」退役。
const TOP_PAD = 20
const LEAF_GAP = 12
const BAND_H_METRIC = 140
const BAND_H_COMPACT = 74
/** 列横坐标：client 第 0 列 / gateway 第 1 列 / chain 第 2 列（S14-U2 动态列整体右移一层）/ 动态根从第 3 列起逐层推进 */
const colX = (depth: number) => (depth === 0 ? 20 : depth === 1 ? 176 : 348 + (depth - 2) * 276)
const KIND_W: Record<LaidNode['kind'], number> = { client: 112, gateway: 148, chain: 188, dispatch: 228, backend: 220 }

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
  /** 网关全局插件链（仅 gateway 起点传入时在网关节点展示插件数） */
  globalChain?: Ref<string[]>
  /** 网关全局插件链启用的放行规则总数（仅 > 0 时在网关节点显性展示） */
  globalBypassCount?: Ref<number>
  /** 网关全局插件链启用的放行规则名称列表（悬停提示） */
  globalBypassNames?: Ref<string[]>
  /** 按路由 ID 分组的主动护栏诊断告警 */
  diagnosticsByRoute?: Ref<Record<string, DiagnosticItem[]>>
  /** 全局（共享段 / 网关级）主动护栏诊断告警 */
  globalDiagnostics?: Ref<DiagnosticItem[]>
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

    // 固定节点缺省字段工厂
    const base = (p: Partial<LaidNode> & Pick<LaidNode, 'key' | 'eid' | 'kind' | 'name' | 'icon'>): LaidNode =>
      ({ typeLabel: '', meta: '', showStats: false, qpsText: '', p95Text: '', up: null, routeId: null, plugins: null, draft: false, routeStatus: null, x: colX(0), y: TOP_PAD, w: KIND_W.client, h: 40, ...p })

    const summarizeDiagnostics = (
      items?: DiagnosticItem[] | null
    ): Pick<LaidNode, 'diagnosticCount' | 'diagnosticSeverity' | 'diagnosticTitle'> => {
      if (!Array.isArray(items) || items.length === 0) return {}
      const hasError = items.some((d) => String(d.severity ?? '').toUpperCase() === 'ERROR')
      const lines = items.map((d) => {
        const title = (d.title ?? d.code ?? '').trim()
        const detail = (d.detail ?? d.message ?? '').trim()
        const suggestion = (d.suggestion ?? '').trim()
        const head = title ? `[${title}] ${detail}` : detail
        return suggestion ? `${head} -> ${suggestion}` : head
      })
      return {
        diagnosticCount: items.length,
        diagnosticSeverity: hasError ? 'ERROR' : 'WARN',
        diagnosticTitle: lines.join('\n')
      }
    }

    const gwChain = options.globalChain?.value
    const gwBypassCount = Number(options.globalBypassCount?.value ?? 0)
    const gwBypassNames: string[] = Array.isArray(options.globalBypassNames?.value)
      ? options.globalBypassNames.value
      : []
    const gwDiag = summarizeDiagnostics(options.globalDiagnostics?.value)
    const diagMap = options.diagnosticsByRoute?.value
    const laid: LaidNode[] = gwOrigin
      // S26-F3 追加 B：gateway 起点 —— 唯一固定节点「网关集群」（传入 globalChain 时展示插件数，h=52 紧凑对齐）
      ? [
          base({
            key: 'gateway', eid: 'gw', kind: 'gateway', name: text('v2.overview.nodeGateway'), icon: 'ri-cpu-line',
            x: colX(0), w: KIND_W.gateway, h: (gwChain != null || gwBypassCount > 0 || (gwDiag.diagnosticCount ?? 0) > 0) ? 52 : 40,
            ...(gwChain != null
              ? { compact: true, pluginCount: gwChain.length, pluginTitle: gwChain.join(' → ') }
              : {}),
            ...(gwBypassCount > 0
              ? { compact: true, bypassCount: gwBypassCount, bypassTitle: gwBypassNames.join('\n') }
              : {}),
            ...((gwDiag.diagnosticCount ?? 0) > 0 ? { compact: true, ...gwDiag } : {})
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

    // S28-U2：两遍装配 —— 先记下每个动态节点的深度（列 x 要按标签宽度加宽后再赋值）。
    // S29-U1：行号退役（y 改由下方分层树布局给出）
    const dyn: Array<{ raw: TopologyNode; depth: number }> = []
    for (const raw of topoNodes.value) {
      if (raw.type !== 'DISPATCH' && raw.type !== 'BACKEND') continue
      dyn.push({ raw, depth: depthOf(raw.id) })
    }

    // ── S29-U1：分层树布局（y 方向）——父对准子中点 / 子树打包 / 起点居中 ──────────
    // 叶子按「子树 DFS 序」占全局行带（slot）；有子节点的节点 y 中心 = 首尾子节点中心的平均
    //（父对准子组中间，递归成立）；每个子树的 slot 区间连续且互不交错（打包不重叠）→ 同层
    // 任意两节点中心距 ≥ 行距 → 包围盒（≤ 带高）两两不相交。确定性：子序 = topology.nodes
    // 原序（orderOf），无随机数 / 时钟；环成员（无从根可达）按剩余 slot 兜底占行，不死循环。
    const BAND_H = compact ? BAND_H_COMPACT : BAND_H_METRIC
    const PITCH = Math.max(compact ? 92 : 136, BAND_H + LEAF_GAP)
    const slotCenter = (k: number): number => TOP_PAD + k * PITCH + BAND_H / 2

    const dynIds = new Set(dyn.map((it) => it.raw.id))
    const kidsOf = new Map<string, string[]>() // 父 eid → 子 eid[]（每节点至多一个父 → 树林）
    for (const it of dyn) {
      const p = parentOf.get(it.raw.id)
      if (p == null || !dynIds.has(p)) continue // 无父 / 父不是图内节点 → 根（不建树边）
      const list = kidsOf.get(p)
      if (list) list.push(it.raw.id)
      else kidsOf.set(p, [it.raw.id])
    }
    const orderOf = new Map(dyn.map((it, i) => [it.raw.id, i] as const))
    for (const list of kidsOf.values()) list.sort((a, b) => orderOf.get(a)! - orderOf.get(b)!)

    const centerBy = new Map<string, number>()
    const placed = new Set<string>()
    const place = (rootId: string): void => {
      // 显式栈后序 DFS（业务树深 ≤5，仍不递归防极端深链爆栈）；placed 在入栈时置位防环重入
      const stack: Array<{ id: string; expanded: boolean }> = [{ id: rootId, expanded: false }]
      placed.add(rootId)
      while (stack.length > 0) {
        const top = stack[stack.length - 1]
        if (!top.expanded) {
          top.expanded = true
          const kids = kidsOf.get(top.id) ?? []
          // 逆序入栈 → 出栈（处理）仍按 topology.nodes 原序，行带 slot 分配不反向
          for (let i = kids.length - 1; i >= 0; i--) {
            const k = kids[i]
            if (placed.has(k)) continue // 环防护：已在栈 / 已处理的子不再下钻（该节点仍有兜底落位）
            placed.add(k)
            stack.push({ id: k, expanded: false })
          }
          continue
        }
        stack.pop()
        const kids = (kidsOf.get(top.id) ?? []).filter((k) => centerBy.has(k))
        if (kids.length === 0) {
          centerBy.set(top.id, slotCenter(slotCursor++)) // 叶子（或环截断后的末端）依次占行带
        } else {
          const first = centerBy.get(kids[0])!
          const last = centerBy.get(kids[kids.length - 1])!
          centerBy.set(top.id, (first + last) / 2) // 父中心 = 首尾子中心平均
        }
      }
    }
    let slotCursor = 0
    for (const it of dyn) {
      const p = parentOf.get(it.raw.id)
      if ((p == null || !dynIds.has(p)) && !placed.has(it.raw.id)) place(it.raw.id)
    }
    for (const it of dyn) if (!placed.has(it.raw.id)) place(it.raw.id) // 成环 / 孤儿兜底（每次至少收编 1 个新节点，必收敛）

    // S28-U2 R5：动态列 x = max(基线公式, 上一列最宽节点右缘 + 该列间最宽标签(截断后估宽) + 两侧留白)。
    // 固定列（总览 client/gateway/chain；gateway 起点的网关与根路由列）不动；只在放不下时加大、
    // 从不缩小。只统计相邻列间的标签（源深度 = 目标深度 − 1 且目标列 ≥ 3）；跨固定列的合成边
    // （gateway→根）与被用户拖乱（positions 覆盖）的布局靠标签沿曲线挪位让位（R3）。
    const widestByDepth = new Map<number, number>()
    const noteLabel = (targetId: string, fallback: string, sourceDepth: number, targetDepth: number): void => {
      if (targetDepth < 3 || sourceDepth !== targetDepth - 1) return
      const info = infoOf(targetId)
      const basePath = isMetric ? (trafficById.get(targetId)?.path || fallback) : (info?.path || fallback)
      const host = isMetric ? '' : (info?.host || topoNodes.value.find((n) => n.id === targetId)?.host || '')
      const label = host && basePath ? `${host}${basePath}` : host || basePath
      const w = estimateLabelWidth(capLabel(label))
      if (w > (widestByDepth.get(targetDepth) ?? 0)) widestByDepth.set(targetDepth, w)
    }
    for (const e of topoEdges.value) noteLabel(e.target_id, e.condition || '', depthOf(e.source_id), depthOf(e.target_id))
    if (!gwOrigin) {
      for (const it of dyn) {
        if (!parentOf.has(it.raw.id)) noteLabel(it.raw.id, '', 2, it.depth) // chain(col2)→根 合成边
      }
    }

    const GAP_PAD = 8
    const colW = (d: number) => Math.max(0, ...dyn.filter((it) => it.depth === d).map((it) => KIND_W[it.raw.type === 'DISPATCH' ? 'dispatch' : 'backend']))
    const colXs = new Map<number, number>()
    colXs.set(2, 348) // gateway 起点的根路由列固定 348（R5；full 模式无动态节点落第 2 列）
    let prevRight = gwOrigin ? 348 + colW(2) : 348 + KIND_W.chain
    const maxDepth = dyn.length ? Math.max(...dyn.map((it) => it.depth)) : 2
    for (let d = 3; d <= maxDepth; d++) {
      const need = Math.min(widestByDepth.get(d) ?? 0, LABEL_MAX_W) + GAP_PAD * 2
      colXs.set(d, Math.ceil(Math.max(348 + (d - 2) * 276, prevRight + need)))
      prevRight = colXs.get(d)! + colW(d)
    }

    for (const it of dyn) {
      const raw = it.raw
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
      const rawRole = String(raw.node_role ?? '').toUpperCase()
      const infoRole = infoOf(raw.id)?.nodeRole
      const nodeRole: 'domain' | 'rule' | 'service' = !isDispatch
        ? 'service'
        : rawRole === 'DOMAIN' || infoRole === 'domain'
          ? 'domain'
          : rawRole === 'RULE' || infoRole === 'rule'
            ? 'rule'
            : parentOf.has(raw.id)
              ? 'rule'
              : 'domain'
      // 域名（配置模式优先 routeInfo.host，回退 topology.node.host）；域名节点标题直接显示域名，不再重复渲染 host 行
      const host = (isMetric ? '' : (infoOf(raw.id)?.host || raw.host || '')).trim()
      const showHostRow = host !== '' && nodeRole !== 'domain'
      const remark = (isMetric ? '' : (infoOf(raw.id)?.remark || (raw as { remark?: string }).remark || '')).trim()
      // S26-F3 追加 C / S29-U1：高度照旧（52/84 基础 + 域名 18 + 备注 18 + 上游 34 + 插件 22）；y = 树布局中心 − h/2
      const nodeH = compact
        ? 52 + (showHostRow ? 18 : 0) + (remark ? 18 : 0) + (hasPlugins ? 22 : 0)
        : 84 + (showHostRow ? 18 : 0) + (remark ? 18 : 0) + (up ? 34 : 0) + (hasPlugins ? 22 : 0)
      const center = centerBy.get(raw.id)
      const info = infoOf(raw.id)
      const nodeIcon =
        nodeRole === 'domain'
          ? 'ri-global-line'
          : nodeRole === 'rule'
            ? 'ri-git-branch-line'
            : 'ri-server-line'
      const rawPath = isMetric ? s?.path : info?.path
      const displayName =
        nodeRole === 'domain'
          ? host || raw.name || info?.name || raw.id
          : nodeRole === 'rule'
            ? rawPath || raw.name || info?.name || raw.id
            : raw.name || (isMetric ? s?.route_name : info?.name) || raw.id
      const displayMeta =
        nodeRole === 'domain' || nodeRole === 'rule'
          ? ''
          : (isMetric ? s?.path : (info?.upstreamUrl || raw.upstream_url || info?.path)) || text('v2.routes.placeholder')
      laid.push({
        key: isDispatch ? `dispatch-${raw.id}` : `backend-${raw.id}`, eid: raw.id, kind, nodeRole, routeId: raw.id,
        name: displayName,
        typeLabel: '',
        icon: nodeIcon,
        ...(showHostRow ? { host } : {}),
        ...(remark ? { remark } : {}),
        meta: displayMeta,
        showStats: isMetric,
        qpsText: isMetric ? formatQps(s) : '',
        p95Text: isMetric ? formatMs(toNum(s?.p95_latency_ms)) : '',
        up,
        plugins: hasPlugins ? rp : null,
        pluginCount: rp.length,
        pluginTitle: hasPlugins ? rp.join(' → ') : '',
        ...(info?.filterCount ? { filterCount: info.filterCount, filterTitle: info.filterTitle } : {}),
        ...(info?.predicateCount ? { predicateCount: info.predicateCount, predicateTitle: info.predicateTitle } : {}),
        ...(Number((raw as any).bypass_count ?? 0) > 0
          ? {
              bypassCount: Number((raw as any).bypass_count),
              bypassTitle: Array.isArray((raw as any).bypass_names) ? (raw as any).bypass_names.join('\n') : ''
            }
          : {}),
        ...summarizeDiagnostics(diagMap?.[raw.id]),
        draft,
        routeStatus,
        // S27-F1a：遮蔽预警透传（配置模式 routeInfo 条目；无预警 / 指标模式 → undefined 不渲染）
        shadowLevel: infoOf(raw.id)?.shadowLevel,
        shadowMessages: infoOf(raw.id)?.shadowMessages,
        // S28-U2：x = 加宽后的列坐标；S29-U1：y = 分层树布局（父对准子中点 / 叶子占行带）
        x: colXs.get(it.depth)!,
        y: center != null ? center - nodeH / 2 : TOP_PAD,
        w: KIND_W[kind],
        h: nodeH,
        ...(compact ? { compact: true } : {}) // 指标模式不带该字段（逐字段不变）
      })
    }
    // ── S29-U1：起点节点居中（只动 y，x 不动）────────────────────────────
    // gateway 起点（路由拓扑页）：网关中心 = 根路由组（树林根）首尾中心的平均；
    // 总览（full）：插件链对准根组中点，网关对准插件链，客户端对准网关（依次对准右侧，
    // 三者中心汇于同一点）。无动态节点（空图）保持 TOP_PAD 原位。
    const rootCenters = dyn
      .filter((it) => {
        const p = parentOf.get(it.raw.id)
        return p == null || !dynIds.has(p)
      })
      .map((it) => centerBy.get(it.raw.id))
      .filter((c): c is number => c != null && Number.isFinite(c))
    if (rootCenters.length > 0) {
      const mid = (Math.min(...rootCenters) + Math.max(...rootCenters)) / 2
      for (const n of laid) {
        if (gwOrigin && n.kind === 'gateway') n.y = mid - n.h / 2
        else if (!gwOrigin && (n.kind === 'client' || n.kind === 'gateway' || n.kind === 'chain')) n.y = mid - n.h / 2
      }
    }
    // S27-F1a：位置与尺寸覆盖 —— 按 key 覆盖 x/y/w/h（拖动与缩放）；canvasW/H 与连线锚点随之更新
    const posMap = options.positions?.value
    if (posMap) {
      for (const n of laid) {
        const p = posMap[n.key]
        if (p) {
          n.x = p.x
          n.y = p.y
          if (typeof p.w === 'number' && Number.isFinite(p.w) && p.w >= 140) n.w = p.w
          if (typeof p.h === 'number' && Number.isFinite(p.h) && p.h >= 44) n.h = p.h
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
    // 边标签：指标模式优先流量 path，配置模式优先「域名+路径」；都缺省回退 condition 原文
    const labelOf = (eid: string, fallback: string) => {
      if (isMetric) return trafficById.get(eid)?.path || fallback
      const info = infoOf(eid)
      const host = (info?.host || nodeByEid.get(eid)?.host || '').trim()
      const path = info?.path || ''
      if (host && path) return `${host}${path}`
      if (host) return host
      return path || fallback
    }
    const parented = new Set(topoEdges.value.map((e) => e.target_id))
    const out: LaidEdge[] = []

    // S28-U2：几何 + 标签放置走 buildEdgeGeom —— 障碍 = 全部节点盒（含 positions 覆盖后的
    // 实际位置），occupied = 已放标签盒（按创建序贪心，后放的避让先放的）；锚点缺省保持
    // 旧中点几何（无遮挡时逐字段与旧实现一致）
    const obstacles: LabelBox[] = nodes.value.map((n) => ({ x: n.x, y: n.y, w: n.w, h: n.h }))
    const occupied: LabelBox[] = []
    const push = (from: LaidNode, to: LaidNode, label: string, meta?: Partial<LaidEdge>, keyOverride?: string) => {
      const e = buildEdgeGeom({
        key: keyOverride || `topo-edge-${from.eid}-${to.eid}`,
        from: from.eid,
        to: to.eid,
        s: from,
        t: to,
        fullLabel: label,
        obstacles,
        occupied
      })
      if (meta) Object.assign(e, meta)
      if (e.lw > 0) occupied.push(edgeLabelBox(e))
      out.push(e)
    }

    const client = nodeByEid.get('client')
    const gw = nodeByEid.get('gw')
    const chain = nodeByEid.get('chain')

    if (gwOrigin) {
      // S26-F3 追加 B：gateway → 域名根节点画合成边；游离路径节点（nodeRole=rule 且未挂载）
      // 和游离服务节点（nodeRole=service 无 path 且未挂载）不画 gateway 边，等待用户拖线连接
      if (gw) {
        for (const n of nodes.value) {
          if (n.kind === 'gateway' || parented.has(n.eid)) continue
          if (n.nodeRole === 'rule') continue
          if (n.kind === 'backend' && !infoOf(n.eid)?.path) continue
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

    // 分发→后置条件边（嵌套分发同样按 edges 走），优先展示真实规则条件，附带 condition 元信息支持点击编辑
    const pairCount = new Map<string, number>()
    for (const e of topoEdges.value) {
      const pair = `${e.source_id}-${e.target_id}`
      pairCount.set(pair, (pairCount.get(pair) ?? 0) + 1)
    }
    for (const e of topoEdges.value) {
      const from = nodeByEid.get(e.source_id)
      const to = nodeByEid.get(e.target_id)
      if (!from || !to) continue
      const pair = `${e.source_id}-${e.target_id}`
      const multi = (pairCount.get(pair) ?? 0) > 1
      const keyOverride = multi && e.id ? `topo-edge-${from.eid}-${to.eid}-${e.id}` : undefined
      const edgeLabel = labelOf(e.target_id, e.condition || '')
      push(from, to, edgeLabel, {
        conditionId: e.id,
        conditionType: e.condition_type,
        operator: e.operator,
        conditionKey: e.condition_key,
        conditionValue: e.condition_value,
        priority: e.priority,
        editable: true
      }, keyOverride)
    }
    return out
  })

  return { nodes, edges, canvasW, canvasH }
}
