/**
 * S26-F1-T：拓扑布局 composable 抽取（从 views-v2/overview/Overview.vue L439–707 原样搬到
 * components-v2/topology/useTopologyLayout.ts；本文件 = 新模块契约测试，先红为预期 —— 模块不存在）。
 *
 * 契约（票面钉死，S26-F2 按此使用）：
 * - 指标模式（总览用）：traffic + trafficFailed —— 行为与 Overview 原实现逐字段一致：
 *   列坐标 colX / 行带距（S29-U1 分层树布局：指标 152 / compact 92）/ 高度公式（基础 84，上游 chip +34，插件行 +22）、
 *   网关节点统计（Σqps 取整 / P95 均值，trafficFailed → —）、meta 取流量 path、
 *   边标签优先流量 path、回退 edge.condition。
 * - 配置模式（S26-F2 新页用）：routeInfo: Ref<Map<string, { name?, path? }>> ——
 *   showStats 全 false / up 全 null / 网关不带统计 / meta = 配置 path（缺省同一占位文案）/
 *   边标签 = 配置 path ‖ condition。
 * - 纯函数 toNum / formatMs / formatQps 在本模块导出（总览页 import 复用，不复制两份）。
 * - 出参 nodes / edges / canvasW / canvasH；类型 LaidNode / LaidEdge 导出。
 */
import { describe, it, expect } from 'vitest'
import { ref } from 'vue'
import { createI18n } from 'vue-i18n'
import { useTopologyLayout, toNum, formatMs, formatQps, edgeLabelBox, estimateLabelWidth, capLabel, edgePointAt, LABEL_ASCII_W, LABEL_WIDE_W, LABEL_MAX_W, type LaidNode, type LaidEdge, type TopologyRouteInfo } from '@/components-v2/topology/useTopologyLayout'
import type { NodePosition } from '@/utils/topologyLayoutStore'
import type { TopologyNode, TopologyEdge } from '@/api/misc'
import type { RouteTrafficSummaryItem } from '@/api/v2'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
/** text 入参 = vue-i18n Composer t 同形（总览页传 useI18n().t；本文件传 global.t 同源） */
const text = (key: string, named?: Record<string, unknown>) => i18n.global.t(key, named ?? {})

const dig = (obj: unknown, dotPath: string): unknown => dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
const zh = (key: string) => String(dig(zhCN, key))

function makeTraffic(routeId: string, over: Record<string, unknown> = {}): RouteTrafficSummaryItem {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 1000, qps: 10, p95_latency_ms: 20, avg_latency_ms: 10,
    status_codes: { c2xx: 900, c4xx: 60, c5xx: 40 },
    upstream: null, source: 'prometheus', quantile_fallback: false, ...over
  } as RouteTrafficSummaryItem
}

/** 4 条流量：d1 无上游 p95 null / b1 可达 8ms / b2 不可达 / b3 仅流量无拓扑节点。
 *  预置聚合：Σqps=473.4→'473'；非 null p95=[31,112,37]→均值 60→'60 ms' */
function metricTraffic() {
  return [
    makeTraffic('d1', { route_name: 'api_gateway', path: '/api/**', qps: 221, p95_latency_ms: null }),
    makeTraffic('b1', { route_name: 'user_service', path: '/api/user/**', qps: 118, p95_latency_ms: 31, upstream: { reachable: true, latency_ms: 8 } }),
    makeTraffic('b2', { route_name: 'order_service', path: '/api/order/**', qps: 85, p95_latency_ms: 112, upstream: { reachable: false, latency_ms: null } }),
    makeTraffic('b3', { route_name: 'product_service', path: '/api/product/**', qps: 49.4, p95_latency_ms: 37 })
  ]
}

/** 拓扑：d1 分发 + b1（带 2 插件）/ b2 后置；边 d1→b1 / d1→b2 */
function topoNodes(): TopologyNode[] {
  return [
    { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
    { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY', route_plugins: ['日志插件', '跟踪插件'] },
    { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'ERROR' }
  ]
}
function topoEdges(): TopologyEdge[] {
  return [
    { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' },
    { source_id: 'd1', target_id: 'b2', condition: 'PATH CONTAINS /api/order' }
  ]
}

function byKey(nodes: LaidNode[], key: string): LaidNode {
  const n = nodes.find((x) => x.key === key)
  expect(n, `缺节点 ${key}`).toBeDefined()
  return n as LaidNode
}
const edge = (edges: LaidEdge[], key: string): LaidEdge => {
  const e = edges.find((x) => x.key === key)
  expect(e, `缺边 ${key}`).toBeDefined()
  return e as LaidEdge
}

// ── 指标模式（总览现状逐字段一致）────────────────────────────────────────
describe('useTopologyLayout 指标模式 — 列坐标 / 行距 / 高度公式', () => {
  it('固定节点列坐标：client 20 / gateway 176 / chain 348 不变；动态根 d1 597、子层 b1/b2 865（S28-U2：列距按最宽标签加宽，基线 568/788 只增不减）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'client').x).toBe(20)
    expect(byKey(nodes.value, 'gateway').x).toBe(176)
    expect(byKey(nodes.value, 'chain-global').x).toBe(348)
    // S28-U2：旧钉 568/788 编码固定 220 列距 —— '/api/**' 估宽 44.8 放不进 chain 右缘(536)到 568
    // 的 32px 空当（这正是标签压节点的根因），列距按标签加宽：col3 = ceil(536+44.8+16)=597、
    // col4 = ceil(765+83.2+16)=865。固定列 client/gateway/chain 不动。
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(597)
    expect(byKey(nodes.value, 'backend-b1').x).toBe(865)
    expect(byKey(nodes.value, 'backend-b2').x).toBe(865)
  })

  it('S29-U1 分层树布局：叶子 b1 占首行带 y=20、b2 次行带 y=183（行距 152 = 指标最高节点 140 + 间隙 12）；父 d1 对准子组中点 y=124 —— 旧「同层按顺序占行 / 父与首子同排」退役（本票有意改变）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'backend-b1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b2').y).toBe(183)
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(124)
    // 起点节点居中（S29-U1 B3）：client/gateway/chain 中心对齐根组中点 166
    expect(byKey(nodes.value, 'client').y).toBe(146)
    expect(byKey(nodes.value, 'gateway').y).toBe(128)
    expect(byKey(nodes.value, 'chain-global').y).toBe(130)
  })

  it('高度公式：基础 84；上游 chip +34；插件行 +22（b1=84+34+22=140，b2=84+34=118，d1=84）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'backend-b1').h).toBe(140)
    expect(byKey(nodes.value, 'backend-b2').h).toBe(118)
    expect(byKey(nodes.value, 'dispatch-d1').h).toBe(84)
    expect(byKey(nodes.value, 'client').h).toBe(40)
    expect(byKey(nodes.value, 'gateway').h).toBe(76)
    expect(byKey(nodes.value, 'chain-global').h).toBe(72)
  })

  it('宽度按 kind：client 112 / gateway 148 / chain 188 / dispatch 168 / backend 188', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'client').w).toBe(112)
    expect(byKey(nodes.value, 'gateway').w).toBe(148)
    expect(byKey(nodes.value, 'chain-global').w).toBe(188)
    expect(byKey(nodes.value, 'dispatch-d1').w).toBe(168)
    expect(byKey(nodes.value, 'backend-b1').w).toBe(188)
  })
})

describe('useTopologyLayout 指标模式 — 网关统计 / meta / 上游 chip / 插件行', () => {
  it('网关节点 showStats=true：qpsText=Σqps 取整 473、p95Text=P95 均值 60 ms；b3 仅流量无拓扑节点不入图', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    const gw = byKey(nodes.value, 'gateway')
    expect(gw.showStats).toBe(true)
    expect(gw.qpsText).toBe('473')
    expect(gw.p95Text).toBe('60 ms')
    expect(nodes.value.find((n) => n.eid === 'b3')).toBeUndefined()
  })

  it('trafficFailed=true → 网关统计双 —；路由节点统计仍取流量数据（原实现口径）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(true) })
    expect(byKey(nodes.value, 'gateway').qpsText).toBe('—')
    expect(byKey(nodes.value, 'gateway').p95Text).toBe('—')
    expect(byKey(nodes.value, 'backend-b1').qpsText).toBe('118')
  })

  it('meta 取流量 path；p95 null → —；上游 chip up 随 traffic（b1 可达 / b2 不可达）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    const d1 = byKey(nodes.value, 'dispatch-d1')
    const b1 = byKey(nodes.value, 'backend-b1')
    const b2 = byKey(nodes.value, 'backend-b2')
    expect(d1.meta).toBe('/api/**')
    expect(b1.meta).toBe('/api/user/**')
    expect(d1.qpsText).toBe('221')
    expect(d1.p95Text).toBe('—')
    expect(b1.up).toEqual({ reachable: true, latency_ms: 8 })
    expect(b2.up).toEqual({ reachable: false, latency_ms: null })
    expect(d1.up).toBeNull()
    expect(b1.plugins).toEqual(['日志插件', '跟踪插件'])
    expect(d1.plugins).toBeNull()
    expect(d1.routeId).toBe('d1')
    expect(b1.routeId).toBe('b1')
    expect(byKey(nodes.value, 'client').routeId).toBeNull()
  })
})

describe('useTopologyLayout 指标模式 — 边几何与标签', () => {
  it('连线 5 条：client→gw、gw→chain、chain→d1、d1→b1、d1→b2；边标签优先流量 path', () => {
    const { edges } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(edges.value.map((e) => e.key)).toEqual([
      'topo-edge-client-gw', 'topo-edge-gw-chain', 'topo-edge-chain-d1', 'topo-edge-d1-b1', 'topo-edge-d1-b2'
    ])
    expect(edge(edges.value, 'topo-edge-chain-d1').label).toBe('/api/**')
    expect(edge(edges.value, 'topo-edge-d1-b1').label).toBe('/api/user/**')
    expect(edge(edges.value, 'topo-edge-d1-b2').label).toBe('/api/order/**')
  })

  it('流量无该路由 → 边标签回退 edge.condition；固定边无标签', () => {
    const { edges } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref([]), trafficFailed: ref(false) })
    expect(edge(edges.value, 'topo-edge-d1-b1').label).toBe('PATH CONTAINS /api/user')
    expect(edge(edges.value, 'topo-edge-d1-b2').label).toBe('PATH CONTAINS /api/order')
    expect(edge(edges.value, 'topo-edge-chain-d1').label).toBe('')
    expect(edge(edges.value, 'topo-edge-client-gw').label).toBe('')
  })

  it('水平贝塞尔公式不变（端点随列距 / 树布局平移）：d1(765,166)→b1(865, 20+140/2=90) = M 765 166 C 815 166, 815 90, 865 90，中点 (815,128)（S28-U2 几何公式不变；端点 y 随 S29-U1 树布局变化）', () => {
    const { edges } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    const e = edge(edges.value, 'topo-edge-d1-b1')
    expect(e.d).toBe('M 765 166 C 815 166, 815 90, 865 90')
    expect(e.mx).toBe(815)
    expect(e.my).toBe(128)
  })

  it('画布尺寸：canvasW = max(620, 最右 x+w+24)=1077（S28-U2：列距按标签加宽后右缘 865+188+24）；canvasH = max(480, 最下 y+h+20)=480', () => {
    const { canvasW, canvasH } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(canvasW.value).toBe(1077)
    expect(canvasH.value).toBe(480)
  })
})

// ── 配置模式（S26-F2 新页数据源）────────────────────────────────────────
describe('useTopologyLayout 配置模式 — 无指标：showStats 全 false / up 全 null / 网关不带统计', () => {
  const routeInfo = ref(new Map([
    ['d1', { name: 'api-gw', path: '/cfg/**' }],
    ['b1', { path: '/cfg/user/**' }]
  ]))
  const layout = () => useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, routeInfo })

  it('全部节点 showStats=false、up=null、qpsText/p95Text 空串；网关也无统计', () => {
    const { nodes } = layout()
    for (const n of nodes.value) {
      expect(n.showStats, `${n.key} showStats 应为 false`).toBe(false)
      expect(n.up, `${n.key} up 应为 null`).toBeNull()
      expect(n.qpsText, `${n.key} qpsText 应为空`).toBe('')
      expect(n.p95Text, `${n.key} p95Text 应为空`).toBe('')
    }
    expect(byKey(nodes.value, 'gateway').showStats).toBe(false)
  })

  it('S26-F2 裁决①：配置模式网关不带统计行 → 高度与 client 同为 40（指标模式仍 76，见上方高度公式用例）', () => {
    const { nodes, edges } = layout()
    expect(byKey(nodes.value, 'gateway').h).toBe(40)
    expect(byKey(nodes.value, 'client').h).toBe(40)
    // 网关矮了 36 → gw→chain 边几何随之收紧：S29-U1 起三固定节点中心对齐根组中点 166
    //（client y=146 / gateway y=146 / chain y=130）→ sy=146+20=166、ty=130+36=166、中点 my=166
    expect(edge(edges.value, 'topo-edge-gw-chain').my).toBe(166)
  })

  it('meta = 路由配置 path；无配置的路由用同一占位文案；高度不含上游 +34（b1=84+22=106、b2=84）', () => {
    const { nodes } = layout()
    expect(byKey(nodes.value, 'dispatch-d1').meta).toBe('/cfg/**')
    expect(byKey(nodes.value, 'backend-b1').meta).toBe('/cfg/user/**')
    expect(byKey(nodes.value, 'backend-b2').meta).toBe(zh('v2.routes.placeholder'))
    expect(byKey(nodes.value, 'backend-b1').h).toBe(106)
    expect(byKey(nodes.value, 'backend-b2').h).toBe(84)
  })

  it('节点名：topology.name 优先，其次配置 name，兜底 id（b9 空名取配置名）', () => {
    const nodes = ref<TopologyNode[]>([
      ...topoNodes(),
      { id: 'b9', name: '', type: 'BACKEND', status: 'HEALTHY' }
    ])
    const info = ref(new Map([
      ['b9', { name: '配置名', path: '/cfg/x' }]
    ]))
    const { nodes: laid } = useTopologyLayout({ topoNodes: nodes, topoEdges: ref(topoEdges()), text, routeInfo: info })
    expect(byKey(laid.value, 'backend-b9').name).toBe('配置名')
  })

  it('边标签 = 配置 path ‖ condition：配置 path 优先，缺配置回退 condition 原文', () => {
    const { edges } = layout()
    expect(edge(edges.value, 'topo-edge-chain-d1').label).toBe('/cfg/**')
    expect(edge(edges.value, 'topo-edge-d1-b1').label).toBe('/cfg/user/**')
    expect(edge(edges.value, 'topo-edge-d1-b2').label).toBe('PATH CONTAINS /api/order')
  })

  it('几何与指标模式同源：列坐标 / 行带公式一致（b1 h=106 → 占首行带 y=37、中心 90；S28-U2 列距按本模式标签加宽：condition 24 字符 153.6 → col4 = ceil(765+153.6+16)=935）', () => {
    const { nodes, edges, canvasW } = layout()
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(597)
    expect(byKey(nodes.value, 'backend-b1').y).toBe(37) // S29-U1：y = 行带中心 90 − h/2 = 37（旧首行 y=20 退役）
    expect(edge(edges.value, 'topo-edge-d1-b1').d).toBe('M 765 166 C 850 166, 850 90, 935 90')
    expect(canvasW.value).toBe(1147) // 935 + 188 + 24
  })
})

// ── S26-F3 追加 B/C：路由拓扑页专用 gateway 起点模式（origin='gateway'）+ 紧凑尺寸 ──
// 契约：缺省（不传 origin / compact）= 既有 full 模式逐字段不变（上方两组用例零改动即证）；
// gateway 起点 = 去掉 client 与插件链固定节点、网关在第 0 列（x=20）、根路由从第 2 列
// （x=colX(2)=348）起排（紧贴网关会只剩 8px 空隙，边标签会压节点 —— 放第 2 列保边与标签空间）、
// 网关→每个根路由一条合成边（标签 = 根路由配置 path，缺省不显示）；compact = 路由节点高度
// 52（插件 chips +22）、行距 92、节点带 compact 标记（组件转 is-compact 修饰类）；指标模式忽略。
describe('useTopologyLayout gateway 起点（origin=gateway）+ 紧凑尺寸（S26-F3 追加 B/C）', () => {
  /** 两根 d1/r9 + 各一后置；d1 带插件 chips；r9 无配置 path（合成边无标签） */
  function gwTopo(): { topoNodes: TopologyNode[]; topoEdges: TopologyEdge[] } {
    return {
      topoNodes: [
        { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY', route_plugins: ['日志插件'] },
        { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY', route_plugins: ['日志插件', '跟踪插件'] },
        { id: 'r9', name: 'legacy_api', type: 'DISPATCH', status: 'HEALTHY' },
        { id: 'b9', name: 'legacy_service', type: 'BACKEND', status: 'HEALTHY' }
      ],
      topoEdges: [
        { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' },
        { source_id: 'r9', target_id: 'b9', condition: 'PATH CONTAINS /legacy' }
      ]
    }
  }
  const gwInfo = () =>
    ref(
      new Map<string, TopologyRouteInfo>([
        ['d1', { name: 'api-gw', path: '/cfg/**' }],
        ['b1', { path: '/cfg/user/**' }],
        ['b9', { path: '/cfg/b9/**' }]
      ])
    )
  const layoutGw = () =>
    useTopologyLayout({ topoNodes: ref(gwTopo().topoNodes), topoEdges: ref(gwTopo().topoEdges), text, routeInfo: gwInfo(), origin: 'gateway', compact: true })

  it('去掉 client 与插件链节点：只剩 gateway + 动态路由节点（计数 = 接口节点数 + 1）', () => {
    const { nodes } = layoutGw()
    expect(nodes.value.find((n) => n.kind === 'client')).toBeUndefined()
    expect(nodes.value.find((n) => n.kind === 'chain')).toBeUndefined()
    expect(nodes.value.filter((n) => n.kind === 'gateway').length).toBe(1)
    expect(nodes.value.length).toBe(5) // gateway + d1/b1/r9/b9
    expect(byKey(nodes.value, 'gateway').routeId).toBeNull()
  })

  it('列位置：gateway 第 0 列 x=20；根路由从第 2 列 x=348（固定不动）；子层 x=609（S28-U2：基线 568 按标签 /cfg/user/** 估宽 76.8 加宽 = ceil(516+76.8+16)）', () => {
    const { nodes } = layoutGw()
    expect(byKey(nodes.value, 'gateway').x).toBe(20)
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(348)
    expect(byKey(nodes.value, 'dispatch-r9').x).toBe(348)
    expect(byKey(nodes.value, 'backend-b1').x).toBe(609)
    expect(byKey(nodes.value, 'backend-b9').x).toBe(609)
  })

  it('紧凑尺寸：行带 92（b9/r9 占次行带 y=123 = 20+92+(74−52)/2，短节点居行带中线）；路由节点 h=52、插件行 +22（d1=74、b1=74、r9=52）；网关 h=40；compact 标记只挂在路由节点', () => {
    const { nodes } = layoutGw()
    expect(byKey(nodes.value, 'dispatch-r9').y).toBe(123)
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b9').y).toBe(123)
    expect(byKey(nodes.value, 'dispatch-d1').h).toBe(74)
    expect(byKey(nodes.value, 'backend-b1').h).toBe(74)
    expect(byKey(nodes.value, 'dispatch-r9').h).toBe(52)
    expect(byKey(nodes.value, 'backend-b9').h).toBe(52)
    expect(byKey(nodes.value, 'gateway').h).toBe(40)
    for (const key of ['dispatch-d1', 'dispatch-r9', 'backend-b1', 'backend-b9']) {
      expect(byKey(nodes.value, key).compact, `${key} 应带 compact 标记`).toBe(true)
    }
    expect(byKey(nodes.value, 'gateway').compact).toBeUndefined()
  })

  it('合成边：gateway→每个根路由各一条（标签 = 配置 path，无配置不显示）；分发→后置条件边照常', () => {
    const { edges } = layoutGw()
    expect(edges.value.map((e) => e.key)).toEqual([
      'topo-edge-gw-d1', 'topo-edge-gw-r9', 'topo-edge-d1-b1', 'topo-edge-r9-b9'
    ])
    expect(edge(edges.value, 'topo-edge-gw-d1').label).toBe('/cfg/**')
    expect(edge(edges.value, 'topo-edge-gw-r9').label).toBe('')
    expect(edge(edges.value, 'topo-edge-d1-b1').label).toBe('/cfg/user/**')
    expect(edge(edges.value, 'topo-edge-r9-b9').label).toBe('/cfg/b9/**')
  })

  it('合成边几何走同一条水平贝塞尔公式：S29-U1 起网关对准根组中点（y=83）→ gw(168,103)→d1(348,57) = M 168 103 C 258 103, 258 57, 348 57', () => {
    const { edges } = layoutGw()
    const e = edge(edges.value, 'topo-edge-gw-d1')
    expect(e.d).toBe('M 168 103 C 258 103, 258 57, 348 57')
    expect(e.mx).toBe(258)
    expect(e.my).toBe(80)
  })

  it('画布尺寸随 gateway 起点收紧：canvasW = 609+188+24 = 821（S28-U2 子列加宽后）；canvasH 仍兜底 480', () => {
    const { canvasW, canvasH } = layoutGw()
    expect(canvasW.value).toBe(821)
    expect(canvasH.value).toBe(480)
  })
})

// ── S27-F1a：位置覆盖（positions 可选入参）+ 遮蔽预警透传 ─────────────────
// 契约：自动布局算完后按节点 key 覆盖 x/y；画布宽高按覆盖后的实际位置求包围盒；
// 未覆盖的节点保持自动布局位置；响应式（ref 变化即重算）；缺省（不传）= 现状一字不变。
describe('useTopologyLayout positions 位置覆盖 + shadow 透传（S27-F1a）', () => {
  const metricOpts = () => ({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })

  it('positions 按 key 覆盖 x/y；未覆盖节点保持自动布局位置', () => {
    const positions = ref<Record<string, NodePosition>>({ 'backend-b1': { x: 500, y: 300 } })
    const { nodes } = useTopologyLayout({ ...metricOpts(), positions })
    expect(byKey(nodes.value, 'backend-b1').x).toBe(500)
    expect(byKey(nodes.value, 'backend-b1').y).toBe(300)
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(597) // S28-U2：自动布局列距按标签加宽
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(124) // S29-U1：未覆盖节点保持树布局位置（父对准子中点）
    expect(byKey(nodes.value, 'client').x).toBe(20)
  })

  it('画布宽高按覆盖后的实际位置求包围盒：b1 → (2000,1200) → canvasW 2212 / canvasH 1360', () => {
    const positions = ref<Record<string, NodePosition>>({ 'backend-b1': { x: 2000, y: 1200 } })
    const { canvasW, canvasH } = useTopologyLayout({ ...metricOpts(), positions })
    expect(canvasW.value).toBe(2212) // 2000 + w188 + 24
    expect(canvasH.value).toBe(1360) // 1200 + h140 + 20
  })

  it('positions 响应式：覆盖 → 节点与画布重算；清空 → 回到自动布局位置（S28-U2：自动布局列距按标签加宽 865/1077）', () => {
    const positions = ref<Record<string, NodePosition>>({})
    const { nodes, canvasW } = useTopologyLayout({ ...metricOpts(), positions })
    expect(byKey(nodes.value, 'backend-b1').x).toBe(865)
    positions.value = { 'backend-b1': { x: 1200, y: 40 } }
    expect(byKey(nodes.value, 'backend-b1').x).toBe(1200)
    expect(canvasW.value).toBe(1412) // 1200 + 188 + 24
    positions.value = {}
    expect(byKey(nodes.value, 'backend-b1').x).toBe(865)
    expect(canvasW.value).toBe(1077) // 865 + 188 + 24
  })

  it('空 positions 与不传等价：全部节点逐字段一致', () => {
    const a = useTopologyLayout(metricOpts())
    const b = useTopologyLayout({ ...metricOpts(), positions: ref({}) })
    expect(b.nodes.value).toEqual(a.nodes.value)
    expect(b.edges.value).toEqual(a.edges.value)
    expect(b.canvasW.value).toBe(a.canvasW.value)
    expect(b.canvasH.value).toBe(a.canvasH.value)
  })

  it('routeInfo shadowLevel / shadowMessages 透传到 LaidNode；无预警条目与固定节点不带', () => {
    const routeInfo = ref(
      new Map<string, TopologyRouteInfo>([
        ['d1', { name: 'api-gw', path: '/cfg/**', shadowLevel: 'certain', shadowMessages: ['被 b1 完全遮蔽', '命中时永远走 b1'] }],
        ['b1', { path: '/cfg/user/**', shadowLevel: 'possible' }]
      ])
    )
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, routeInfo })
    expect(byKey(nodes.value, 'dispatch-d1').shadowLevel).toBe('certain')
    expect(byKey(nodes.value, 'dispatch-d1').shadowMessages).toEqual(['被 b1 完全遮蔽', '命中时永远走 b1'])
    expect(byKey(nodes.value, 'backend-b1').shadowLevel).toBe('possible')
    expect(byKey(nodes.value, 'backend-b1').shadowMessages).toBeUndefined()
    expect(byKey(nodes.value, 'backend-b2').shadowLevel).toBeUndefined()
    expect(byKey(nodes.value, 'gateway').shadowLevel).toBeUndefined()
  })

  it('指标模式（traffic）不透传 shadow 字段（总览零影响）', () => {
    const { nodes } = useTopologyLayout(metricOpts())
    expect(byKey(nodes.value, 'dispatch-d1').shadowLevel).toBeUndefined()
    expect(byKey(nodes.value, 'gateway').shadowLevel).toBeUndefined()
    expect(byKey(nodes.value, 'client').shadowMessages).toBeUndefined()
  })
})

// ── 纯函数（总览页 import 复用，不复制两份）──────────────────────────────
describe('useTopologyLayout 导出纯函数 toNum / formatMs / formatQps', () => {
  it('toNum：数值原样 / 数值字符串归一 / null·undefined·非数 → NaN', () => {
    expect(toNum(12)).toBe(12)
    expect(toNum('12.5')).toBe(12.5)
    expect(toNum(null)).toBeNaN()
    expect(toNum(undefined)).toBeNaN()
    expect(toNum('abc')).toBeNaN()
  })
  it('formatMs：有限数 → N ms；NaN → —', () => {
    expect(formatMs(31)).toBe('31 ms')
    expect(formatMs(Number.NaN)).toBe('—')
  })
  it('formatQps：四舍五入取整；缺失/非数 → —', () => {
    expect(formatQps({ ...makeTraffic('x'), qps: 118.4 })).toBe('118')
    expect(formatQps(undefined)).toBe('—')
    expect(formatQps({ ...makeTraffic('x'), qps: null as unknown as number })).toBe('—')
  })
})

// ══ S28-U2：连线标签防遮挡 ═══════════════════════════════════════════════
// 契约（票面 R1–R6）：R1 缺省布局（无位置覆盖）下每条有标签的连线，其标签渲染盒与任何
// 节点盒都不相交（指标 / 配置两模式 + 合成夹具 + 固定种子随机树）；R3 拖动过的布局沿曲线
// 挪位（优先离中点最近，t ∈ [0.15, 0.85]），挪不开标 overlap；R4 标签底宽上限 180px、
// 超出截断加省略号、完整文字进 fullLabel（组件放 <title>）、列距最多按上限加宽；R5 固定列
// 不动、只在放不下时加大间距、从不缩小、画布仍按节点包围盒；R6 估宽纯函数且对真实渲染
// 偏保守（估宽 ≥ 真实宽度 − 1px）。

/** 标签盒与节点盒不相交（贴合边即算相交，判等用 ≤） */
const boxesDisjoint = (a: { x: number; y: number; w: number; h: number }, b: { x: number; y: number; w: number; h: number }): boolean =>
  a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y

/** R1 断言：所有有标签连线的标签盒与所有节点盒两两不相交；标签锚点必落在自己的贝塞尔曲线上 */
function assertLabelsClear(nodes: LaidNode[], edges: LaidEdge[], scenario: string): void {
  for (const e of edges) {
    if (!e.label) continue
    const lb = edgeLabelBox(e)
    for (const n of nodes) {
      const nb = { x: n.x, y: n.y, w: n.w, h: n.h }
      expect(boxesDisjoint(lb, nb), `[${scenario}] 标签 ${e.key}「${e.label}」盒(${lb.x},${lb.y} ${lb.w}×${lb.h}) 压节点 ${n.key}(${n.x},${n.y} ${n.w}×${n.h})`).toBe(true)
    }
    // 标签必须还在自己的连线上：锚点 = 该边贝塞尔在 t 处的点（d 串反推端点）
    const m = /M ([\d.-]+) ([\d.-]+) C ([\d.-]+) ([\d.-]+), ([\d.-]+) ([\d.-]+), ([\d.-]+) ([\d.-]+)/.exec(e.d)
    expect(m, `[${scenario}] 边 ${e.key} 的 d 串可解析`).toBeTruthy()
    const [, sx, sy, , , , , tx, ty] = m!.map(Number) as unknown as number[]
    const dx = Math.max(36, (tx - sx) / 2)
    const pt = edgePointAt(sx, sy, tx, ty, dx, e.t)
    expect(e.lx, `[${scenario}] ${e.key} 标签锚点 x 在曲线上`).toBeCloseTo(pt.x, 6)
    expect(e.ly, `[${scenario}] ${e.key} 标签锚点 y 在曲线上`).toBeCloseTo(pt.y, 6)
  }
}

/** 开发库这棵树（票面 §开发库这棵树）：internal_api(-106, 草稿根) / api_gateway(-100, 根) →
 *  user(-101) / order(-102) / product(-103) / payment(-104, 草稿)；static_assets(-105, 根) */
function devDbTopo(): { topoNodes: TopologyNode[]; topoEdges: TopologyEdge[] } {
  return {
    topoNodes: [
      { id: '-106', name: 'internal_api', type: 'DISPATCH', status: 'HEALTHY', route_status: 'DRAFT' },
      { id: '-100', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
      { id: '-101', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: '-102', name: 'order_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: '-103', name: 'product_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: '-104', name: 'payment_service', type: 'BACKEND', status: 'HEALTHY', route_status: 'DRAFT' },
      { id: '-105', name: 'static_assets', type: 'BACKEND', status: 'HEALTHY' }
    ],
    topoEdges: [
      { source_id: '-100', target_id: '-101', condition: 'PATH CONTAINS /api/user' },
      { source_id: '-100', target_id: '-102', condition: 'PATH CONTAINS /api/order' },
      { source_id: '-100', target_id: '-103', condition: 'PATH CONTAINS /api/product' },
      { source_id: '-100', target_id: '-104', condition: 'PATH CONTAINS /api/pay' }
    ]
  }
}
function devDbTraffic(): RouteTrafficSummaryItem[] {
  const paths: Record<string, string> = {
    '-106': '/internal/**', '-100': '/api/**', '-101': '/api/user/**', '-102': '/api/order/**',
    '-103': '/api/product/**', '-104': '/api/pay/**', '-105': '/static/**'
  }
  return Object.entries(paths).map(([id, path]) => makeTraffic(id, { path, route_name: id }))
}

// ── R1 缺省布局零遮挡 ────────────────────────────────────────────────────
describe('S28-U2 R1 缺省布局零遮挡 — 标签盒与节点盒不相交', () => {
  it('开发库这棵树（指标模式）', () => {
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, traffic: ref(devDbTraffic()), trafficFailed: ref(false) })
    assertLabelsClear(nodes.value, edges.value, '开发库-指标')
  })

  it('开发库这棵树（配置模式 gateway 起点 + compact，路由拓扑页形状）', () => {
    const info = ref(new Map(devDbTraffic().map((s) => [s.route_id, { name: s.route_name, path: s.path } as TopologyRouteInfo])))
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, routeInfo: info, origin: 'gateway', compact: true })
    assertLabelsClear(nodes.value, edges.value, '开发库-配置')
  })

  it('合成：40 字符超长路径（截断到上限后仍不压节点）', () => {
    const longPath = `/${'p'.repeat(35)}/**`
    const topoNodes: TopologyNode[] = [
      { id: 'r1', name: 'big_root', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'c1', name: 'child', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [{ source_id: 'r1', target_id: 'c1', condition: '' }]
    const traffic = [makeTraffic('r1', { path: longPath }), makeTraffic('c1', { path: longPath })]
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false) })
    assertLabelsClear(nodes.value, edges.value, '超长路径')
    const e = edges.value.find((x) => x.key === 'topo-edge-r1-c1')
    expect(e, '缺 r1→c1 边').toBeDefined()
    expect(e!.label.endsWith('…'), '超长标签截断加省略号').toBe(true)
    expect(estimateLabelWidth(e!.label)).toBeLessThanOrEqual(LABEL_MAX_W)
    expect(e!.fullLabel).toBe(longPath)
  })

  it('合成：嵌套 5 层分发链（每层一条条件边）', () => {
    const topoNodes: TopologyNode[] = [
      { id: 'd1', name: 'lv1', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'd2', name: 'lv2', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'd3', name: 'lv3', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'd4', name: 'lv4', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'd5', name: 'lv5', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b1', name: 'leaf', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [
      { source_id: 'd1', target_id: 'd2', condition: 'PATH CONTAINS /lv2' },
      { source_id: 'd2', target_id: 'd3', condition: 'PATH CONTAINS /lv3' },
      { source_id: 'd3', target_id: 'd4', condition: 'PATH CONTAINS /lv4' },
      { source_id: 'd4', target_id: 'd5', condition: 'PATH CONTAINS /lv5' },
      { source_id: 'd5', target_id: 'b1', condition: 'PATH CONTAINS /leaf' }
    ]
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref([]), trafficFailed: ref(false) })
    assertLabelsClear(nodes.value, edges.value, '嵌套5层')
  })

  it('合成：同父 8 个子节点（compact 配置模式含同排水平连线）', () => {
    const topoNodes: TopologyNode[] = [{ id: 'p1', name: 'parent', type: 'DISPATCH', status: 'HEALTHY' }]
    const topoEdges: TopologyEdge[] = []
    for (let i = 1; i <= 8; i++) {
      topoNodes.push({ id: `c${i}`, name: `child_${i}`, type: 'BACKEND', status: 'HEALTHY' })
      topoEdges.push({ source_id: 'p1', target_id: `c${i}`, condition: `PATH CONTAINS /c${i}` })
    }
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref([]), trafficFailed: ref(false), origin: 'gateway', compact: true })
    assertLabelsClear(nodes.value, edges.value, '同父8子')
    // S29-U1：父对准子组首尾中点（旧「父与首个子同排」退役——父 y = 首尾子节点中心的平均）
    const p1 = nodes.value.find((n) => n.key === 'dispatch-p1')
    const c1 = nodes.value.find((n) => n.key === 'backend-c1')
    const c8 = nodes.value.find((n) => n.key === 'backend-c8')
    expect(p1 && c1 && c8 && p1.y + p1.h / 2 === (c1.y + c1.h / 2 + c8.y + c8.h / 2) / 2, '父中心 = 首尾子中心平均').toBe(true)
  })

  it('固定种子随机树 ×20（含中文路径与超上限标签）同样零遮挡', () => {
    const rnd = mulberry32(20261213)
    const CHARS = ['a', 'b', 'x', '9', '/', '*', '-', '_', '中', '文']
    for (let round = 0; round < 20; round++) {
      const topoNodes: TopologyNode[] = []
      const topoEdges: TopologyEdge[] = []
      const depths = new Map<string, number>()
      const paths = new Map<string, string>()
      const count = 4 + Math.floor(rnd() * 10)
      for (let i = 0; i < count; i++) {
        const id = `n${i}`
        let depth = 3
        if (i > 0) {
          const pid = `n${Math.floor(rnd() * i)}`
          depth = Math.min(depths.get(pid)! + 1, 7)
          topoEdges.push({ source_id: pid, target_id: id, condition: '' })
        }
        depths.set(id, depth)
        const len = 3 + Math.floor(rnd() * 38)
        let path = '/'
        for (let k = 0; k < len; k++) path += CHARS[Math.floor(rnd() * CHARS.length)]
        paths.set(id, path)
        topoNodes.push({ id, name: id, type: rnd() < 0.4 ? 'DISPATCH' : 'BACKEND', status: 'HEALTHY' })
      }
      const traffic = topoNodes.map((n) => makeTraffic(n.id, { path: paths.get(n.id) ?? `/${n.id}/**` }))
      const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false) })
      assertLabelsClear(nodes.value, edges.value, `随机树#${round}`)
    }
  })
})

/** mulberry32 固定种子 PRNG（可复现随机树，避免测试抖动） */
function mulberry32(seed: number): () => number {
  let a = seed >>> 0
  return () => {
    a |= 0
    a = (a + 0x6d2b79f5) | 0
    let t = Math.imul(a ^ (a >>> 15), 1 | a)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

// ── R3 拖动过的布局 ──────────────────────────────────────────────────────
describe('S28-U2 R3 拖动过的布局 — 沿曲线挪位或标 overlap', () => {
  it('internal_api 拖到 (377,33)（开发库保存的布局）：每条标签要么挪到不压任何节点、要么标 overlap=true', () => {
    const positions = ref<Record<string, NodePosition>>({ 'dispatch--106': { x: 377, y: 33 } })
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, traffic: ref(devDbTraffic()), trafficFailed: ref(false), positions })
    for (const e of edges.value) {
      if (!e.label) continue
      const lb = edgeLabelBox(e)
      const hitsAny = nodes.value.some((n) => !boxesDisjoint(lb, { x: n.x, y: n.y, w: n.w, h: n.h }))
      if (hitsAny) expect(e.overlap, `[R3] ${e.key} 挪不开必须标 overlap`).toBe(true)
      // 锚点仍在自己连线上（挪位沿曲线，不脱离）
      const m = /M ([\d.-]+) ([\d.-]+) C ([\d.-]+) ([\d.-]+), ([\d.-]+) ([\d.-]+), ([\d.-]+) ([\d.-]+)/.exec(e.d)!
      const [, sx, sy, , , , , tx, ty] = m.map(Number) as unknown as number[]
      const pt = edgePointAt(sx, sy, tx, ty, Math.max(36, (tx - sx) / 2), e.t)
      expect(e.lx).toBeCloseTo(pt.x, 6)
      expect(e.ly).toBeCloseTo(pt.y, 6)
    }
    // 被 /api/user/** 压住的用户布局：该标签要么已挪开、要么带底板标记（不许无声重叠）
    const lbl = edges.value.find((e) => e.key === 'topo-edge--100--101')
    expect(lbl, '缺 api_gateway→user_service 边').toBeDefined()
    const lb = edgeLabelBox(lbl!)
    const internal = nodes.value.find((n) => n.key === 'dispatch--106')!
    const cleared = boxesDisjoint(lb, { x: internal.x, y: internal.y, w: internal.w, h: internal.h })
    expect(cleared || lbl!.overlap, '/api/user/** 标签要么挪开要么标 overlap').toBe(true)
  })

  it('挪位优先离中点最近：无遮挡时锚点就在中点（t=0.5），有遮挡时 |t−0.5| ∈ [0, 0.35]', () => {
    const positions = ref<Record<string, NodePosition>>({ 'dispatch--106': { x: 377, y: 33 } })
    const { edges } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, traffic: ref(devDbTraffic()), trafficFailed: ref(false), positions })
    for (const e of edges.value) {
      if (!e.label) continue
      expect(Math.abs(e.t - 0.5), `${e.key} t=${e.t} 应在 [0.15, 0.85]`).toBeLessThanOrEqual(0.35 + 1e-9)
    }
  })
})

// ── R4 超长标签截断与列距上限 ────────────────────────────────────────────
describe('S28-U2 R4 标签底宽上限与列距加宽上限', () => {
  it('capLabel：≤ 上限原样；超上限截断加省略号、估宽 ≤ 上限、fullLabel 保留原文', () => {
    expect(capLabel('/api/**')).toBe('/api/**')
    expect(capLabel('中文/**')).toBe('中文/**')
    const long = `/${'p'.repeat(35)}/**`
    const capped = capLabel(long)
    expect(capped.endsWith('…')).toBe(true)
    expect(estimateLabelWidth(capped)).toBeLessThanOrEqual(LABEL_MAX_W)
    expect(long.startsWith(capped.slice(0, -1)), '截断保留原文前缀').toBe(true)
  })

  it('列距最多按上限加宽：300px 级标签列间空当 ≤ 上一列右缘 + 上限 + 两侧留白，且 ≥ 基线 220', () => {
    const longPath = `/${'p'.repeat(45)}/**`
    const topoNodes: TopologyNode[] = [
      { id: 'r1', name: 'big_root', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'c1', name: 'child', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [{ source_id: 'r1', target_id: 'c1', condition: '' }]
    const traffic = [makeTraffic('r1', { path: longPath }), makeTraffic('c1', { path: longPath })]
    const { nodes, canvasW } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false) })
    const root = nodes.value.find((n) => n.key === 'dispatch-r1')!
    const chainRight = 348 + 188
    // 截断后标签 '/ppp…'（26 字符 + 省略号）估宽 177.4 → 列 x = ceil(536 + 177.4 + 16) = 730
    expect(root.x, '根列 = 上一列右缘 + 截断后最宽标签 + 两侧留白').toBe(730)
    expect(root.x, '列距加宽有界：≤ 上一列右缘 + 上限 + 两侧留白').toBeLessThanOrEqual(chainRight + LABEL_MAX_W + 16)
    expect(root.x, '从不缩小基线间距').toBeGreaterThanOrEqual(568)
    const child = nodes.value.find((n) => n.key === 'backend-c1')!
    expect(child.x, '子列随截断后标签加宽 = ceil(898+177.4+16)=1092').toBe(1092)
    expect(canvasW.value, '画布仍按节点包围盒').toBe(child.x + 188 + 24)
  })
})

// ── R5 不回退（固定列 / 间距只增不减 / 画布口径）──────────────────────────
describe('S28-U2 R5 固定列不动、间距只增不减', () => {
  it('总览固定列：client 20 / gateway 176 / chain 348 在任何标签宽度下不变', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, traffic: ref(devDbTraffic()), trafficFailed: ref(false) })
    expect(nodes.value.find((n) => n.key === 'client')!.x).toBe(20)
    expect(nodes.value.find((n) => n.key === 'gateway')!.x).toBe(176)
    expect(nodes.value.find((n) => n.key === 'chain-global')!.x).toBe(348)
  })

  it('路由拓扑页固定列：网关 x=20、根路由列 x=348 不因超长标签移动（标签靠挪位让位）', () => {
    const longInfo = ref(new Map(devDbTraffic().map((s) => [s.route_id, { path: `/${'p'.repeat(40)}/**` } as TopologyRouteInfo])))
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, routeInfo: longInfo, origin: 'gateway', compact: true })
    expect(nodes.value.find((n) => n.key === 'gateway')!.x).toBe(20)
    for (const n of nodes.value) {
      // S29-U1：根路由 y 改由树布局给出（不再恒 20），按 kind 判定（分发 = 根路由列的节点型）
      if (n.kind === 'dispatch') expect(n.x, '根路由列固定 348').toBe(348)
    }
    // 固定列间放不下的 gw→根标签：挪位或标 overlap（不许无声压节点）
    const gwEdge = edges.value.find((e) => e.key.startsWith('topo-edge-gw-') && e.label)
    expect(gwEdge, '应有 gw→根带标签合成边').toBeDefined()
    const lb = edgeLabelBox(gwEdge!)
    const hitsAny = nodes.value.some((n) => !boxesDisjoint(lb, { x: n.x, y: n.y, w: n.w, h: n.h }))
    expect(!hitsAny || gwEdge!.overlap, 'gw→根标签要么挪开要么标 overlap').toBe(true)
  })

  it('动态列从不缩小：dev 库树根列（depth3）x ≥ 568、子列（depth4）x ≥ 788；短标签树保持基线原值', () => {
    const dev = useTopologyLayout({ topoNodes: ref(devDbTopo().topoNodes), topoEdges: ref(devDbTopo().topoEdges), text, traffic: ref(devDbTraffic()), trafficFailed: ref(false) })
    for (const key of ['dispatch--106', 'dispatch--100', 'backend--105']) {
      expect(dev.nodes.value.find((n) => n.key === key)!.x, `${key} 根列 x ≥ 568`).toBeGreaterThanOrEqual(568)
    }
    for (const key of ['backend--101', 'backend--102', 'backend--103', 'backend--104']) {
      expect(dev.nodes.value.find((n) => n.key === key)!.x, `${key} 子列 x ≥ 788`).toBeGreaterThanOrEqual(788)
    }
    // 短标签树按公式精确加宽：col3 = ceil(536 + 44.8('/api/**') + 16) = 597；
    // col4 = max(788, col3+dispatch168 + 83.2('/api/order/**') + 16) = ceil(864.2) = 865
    const short = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(short.nodes.value.find((n) => n.key === 'dispatch-d1')!.x).toBe(597)
    expect(short.nodes.value.find((n) => n.key === 'backend-b1')!.x).toBe(865)
  })
})

// ── S28-U3：LaidEdge 显式两端（不再从 key 反拆；id 含连字符时正则贪婪拆错）──
describe('S28-U3 LaidEdge.from/to 显式两端', () => {
  /** gw → -100（分发根）→ -104（后置）；-106（分发根）→ 正数雪花 id（后置） */
  function dashedTopo(): { topoNodes: TopologyNode[]; topoEdges: TopologyEdge[] } {
    return {
      topoNodes: [
        { id: '-100', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
        { id: '-104', name: 'order_service', type: 'BACKEND', status: 'HEALTHY' },
        { id: '-106', name: 'internal_api', type: 'DISPATCH', status: 'HEALTHY' },
        { id: '1809384712345678901', name: 'static_assets', type: 'BACKEND', status: 'HEALTHY' }
      ],
      topoEdges: [
        { source_id: '-100', target_id: '-104', condition: '' },
        { source_id: '-106', target_id: '1809384712345678901', condition: '' }
      ]
    }
  }
  const dashedInfo = () =>
    ref(new Map<string, TopologyRouteInfo>([
      ['-100', { path: '/api/**' }],
      ['-104', { path: '/api/order/**' }],
      ['-106', { path: '/internal/**' }],
      ['1809384712345678901', { path: '/static/**' }]
    ]))
  const layoutDashed = () =>
    useTopologyLayout({ topoNodes: ref(dashedTopo().topoNodes), topoEdges: ref(dashedTopo().topoEdges), text, routeInfo: dashedInfo(), origin: 'gateway', compact: true })

  it('开发库负数 id 与正数雪花 id：from/to = eid 显式可读，key 格式不变', () => {
    const { edges } = layoutDashed()
    const byKey = (k: string) => edges.value.find((e) => e.key === k)
    const g2r = byKey('topo-edge-gw--100')
    expect(g2r, '缺 gw→-100 合成边').toBeDefined()
    expect(g2r!.from).toBe('gw')
    expect(g2r!.to).toBe('-100')
    const cond1 = byKey('topo-edge--100--104')
    expect(cond1, '缺 -100→-104 条件边').toBeDefined()
    expect(cond1!.from).toBe('-100')
    expect(cond1!.to).toBe('-104')
    const cond2 = byKey('topo-edge--106-1809384712345678901')
    expect(cond2, '缺 -106→正数雪花 id 条件边').toBeDefined()
    expect(cond2!.from).toBe('-106')
    expect(cond2!.to).toBe('1809384712345678901')
    // 三种端点形态的 key 格式与既有 testid 约定一致（topo-edge-<from>-<to>）
    expect(cond2!.key).toBe('topo-edge--106-1809384712345678901')
  })

  it('全部边都有非空 from/to，且指向真实节点 eid', () => {
    const { edges, nodes } = layoutDashed()
    const eids = new Set(nodes.value.map((n) => n.eid))
    expect(edges.value.length).toBeGreaterThan(0)
    for (const e of edges.value) {
      expect(e.from, `${e.key} from 非空`).toBeTruthy()
      expect(e.to, `${e.key} to 非空`).toBeTruthy()
      expect(eids.has(e.from), `${e.key} from 是真实节点`).toBe(true)
      expect(eids.has(e.to), `${e.key} to 是真实节点`).toBe(true)
    }
  })
})

// ══ S29-U1：自动排版（分层树布局）══════════════════════════════════════════
// 契约（票面 B）：y 从「同层按出现顺序各占一行」换成分层树布局——
//  B1 父节点 y = 首尾子节点中心的平均；叶子按子树 DFS 序依次占行带；
//  B2 同层相邻留固定间距、不同父的子树间距更大、任意两节点包围盒不相交；
//  B3 起点节点居中（gateway 起点 = 网关对准根路由组中点；总览 = client/gateway/chain 依次
//     对准右侧，只动 y）；B4 确定性（同输入逐字段相等，序以 topology.nodes 原序为准）；
//  B5 x 与列距规则不变（R5 组照过）；B6 画布仍按节点包围盒；B7 环 / 缺父不死循环、无 NaN /
//     负坐标；B8 positions 覆盖优先（既有 positions 组照过）。
/** 节点包围盒不相交（贴边判等用 ≤） */
const nodeBoxesDisjoint = (a: LaidNode, b: LaidNode): boolean =>
  a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y

describe('S29-U1 分层树布局 — 父对准子中点 / 叶子占行 / 子树打包 / 起点居中', () => {
  const metricOptsU1 = () => ({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })

  it('B1 父节点中心 = 首尾子节点中心的平均：d1 中心 = (b1 中心 90 + b2 中心 242)/2 = 166', () => {
    const { nodes } = useTopologyLayout(metricOptsU1())
    const d1 = byKey(nodes.value, 'dispatch-d1')
    const b1 = byKey(nodes.value, 'backend-b1')
    const b2 = byKey(nodes.value, 'backend-b2')
    expect(d1.y + d1.h / 2, '父中心 = 首尾子中心平均').toBe((b1.y + b1.h / 2 + b2.y + b2.h / 2) / 2)
    expect(d1.y + d1.h / 2).toBe(166) // 行带 slotCenter(k) = 20 + 152k + 70 → b1=90、b2=242
  })

  it('B2 叶子按 DFS 序占行带：b1 y=20、b2 y=20+152+(140−118)/2=183（行距 152 = 指标最高节点 140 + 间隙 12）', () => {
    const { nodes } = useTopologyLayout(metricOptsU1())
    expect(byKey(nodes.value, 'backend-b1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b2').y).toBe(183)
  })

  it('B2 子树打包：两个根的子树各占连续行带——后一子树的最小中心 ≥ 前一子树的最大中心 + 行距 152', () => {
    const topoNodes: TopologyNode[] = [
      { id: 'r1', name: 'r1', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'r2', name: 'r2', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'a1', name: 'a1', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'a2', name: 'a2', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'c1', name: 'c1', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'c2', name: 'c2', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [
      { source_id: 'r1', target_id: 'a1', condition: '' },
      { source_id: 'r1', target_id: 'a2', condition: '' },
      { source_id: 'r2', target_id: 'c1', condition: '' },
      { source_id: 'r2', target_id: 'c2', condition: '' }
    ]
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref([]), trafficFailed: ref(false) })
    const sub1 = ['dispatch-r1', 'backend-a1', 'backend-a2'].map((k) => byKey(nodes.value, k))
    const sub2 = ['dispatch-r2', 'backend-c1', 'backend-c2'].map((k) => byKey(nodes.value, k))
    const max1 = Math.max(...sub1.map((n) => n.y + n.h / 2))
    const min2 = Math.min(...sub2.map((n) => n.y + n.h / 2))
    expect(min2 - max1, '不同父子树间距（≥ 行带高 + 间隙）').toBeGreaterThanOrEqual(152)
  })

  it('B3 起点居中（gateway 起点）：网关中心 = 根路由组首尾中心的平均（d1 57 / r9 149 → 网关 y=83）', () => {
    function gwTopo2() {
      return {
        topoNodes: [
          { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
          { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' },
          { id: 'r9', name: 'legacy_api', type: 'DISPATCH', status: 'HEALTHY' },
          { id: 'b9', name: 'legacy_service', type: 'BACKEND', status: 'HEALTHY' }
        ],
        topoEdges: [
          { source_id: 'd1', target_id: 'b1', condition: '' },
          { source_id: 'r9', target_id: 'b9', condition: '' }
        ]
      }
    }
    const { nodes } = useTopologyLayout({ topoNodes: ref(gwTopo2().topoNodes), topoEdges: ref(gwTopo2().topoEdges), text, routeInfo: ref(new Map()), origin: 'gateway', compact: true })
    const gw = byKey(nodes.value, 'gateway')
    const d1 = byKey(nodes.value, 'dispatch-d1')
    const r9 = byKey(nodes.value, 'dispatch-r9')
    expect(gw.y + gw.h / 2, '网关中心 = 根组首尾中心平均').toBe((d1.y + d1.h / 2 + r9.y + r9.h / 2) / 2)
    expect(gw.y).toBe(83)
  })

  it('B3 起点居中（总览 full）：client/gateway/chain 三节点中心对齐根组中点，x 不动（只动 y）', () => {
    const { nodes } = useTopologyLayout(metricOptsU1())
    const mid = byKey(nodes.value, 'dispatch-d1').y + byKey(nodes.value, 'dispatch-d1').h / 2
    for (const key of ['client', 'gateway', 'chain-global']) {
      const n = byKey(nodes.value, key)
      expect(n.y + n.h / 2, `${key} 中心对准根组中点`).toBe(mid)
    }
    expect(byKey(nodes.value, 'client').x).toBe(20)
    expect(byKey(nodes.value, 'gateway').x).toBe(176)
    expect(byKey(nodes.value, 'chain-global').x).toBe(348)
  })

  it('B4 确定性：同一输入两次计算，nodes / edges / canvas 逐字段相等（序以 topology.nodes 原序为准）', () => {
    const a = useTopologyLayout(metricOptsU1())
    const b = useTopologyLayout(metricOptsU1())
    expect(b.nodes.value).toEqual(a.nodes.value)
    expect(b.edges.value).toEqual(a.edges.value)
    expect(b.canvasW.value).toBe(a.canvasW.value)
    expect(b.canvasH.value).toBe(a.canvasH.value)
  })

  it('B7 环（a↔b 无根可达）与缺父（父不在图内）：不死循环、全部节点有限坐标且 y ≥ 0', () => {
    const cycNodes: TopologyNode[] = [
      { id: 'a', name: 'a', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b', name: 'b', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const cycEdges: TopologyEdge[] = [
      { source_id: 'a', target_id: 'b', condition: '' },
      { source_id: 'b', target_id: 'a', condition: '' }
    ]
    const cyc = useTopologyLayout({ topoNodes: ref(cycNodes), topoEdges: ref(cycEdges), text, traffic: ref([]), trafficFailed: ref(false) })
    expect(cyc.nodes.value.length).toBe(5) // full 模式 3 固定节点 + 成环 2 节点（RED 时误写 2，见报告 §5①）
    for (const n of cyc.nodes.value) {
      expect(Number.isFinite(n.x) && Number.isFinite(n.y), `${n.key} 有限坐标`).toBe(true)
      expect(n.y, `${n.key} 非负`).toBeGreaterThanOrEqual(0)
    }
    const orphanNodes: TopologyNode[] = [
      { id: 'r', name: 'r', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'c', name: 'c', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const orphanEdges: TopologyEdge[] = [{ source_id: 'ghost', target_id: 'c', condition: '' }]
    const orphan = useTopologyLayout({ topoNodes: ref(orphanNodes), topoEdges: ref(orphanEdges), text, traffic: ref([]), trafficFailed: ref(false) })
    for (const n of orphan.nodes.value) expect(Number.isFinite(n.y), `${n.key} 有限坐标`).toBe(true)
  })

  it('B2/B4/B7 随机树性质 ×24（固定种子：深 5 / 扇出 8 / 单链 / 混合，指标与 compact 双模式）：任意两节点包围盒不相交 + 无 NaN / 负坐标 + 两次计算逐字段相等', () => {
    for (let round = 0; round < 24; round++) {
      const rnd = mulberry32(291300 + round)
      const compactMode = round % 2 === 1
      const topoNodes: TopologyNode[] = []
      const topoEdges: TopologyEdge[] = []
      const count = 5 + Math.floor(rnd() * 12)
      const depths = new Map<string, number>([['n0', 2]])
      topoNodes.push({ id: 'n0', name: 'n0', type: 'DISPATCH', status: 'HEALTHY' })
      for (let i = 1; i < count; i++) {
        const id = `n${i}`
        const roll = rnd()
        if (roll < 0.12) {
          depths.set(id, 2) // 新根（多树森林）
        } else {
          const pid = roll < 0.42 ? `n${i - 1}` : `n${Math.floor(rnd() * i)}` // 单链 / 随机挂
          const d = Math.min((depths.get(pid) ?? 2) + 1, 7)
          depths.set(id, d)
          topoEdges.push({ source_id: pid, target_id: id, condition: '' })
        }
        topoNodes.push({ id, name: id, type: rnd() < 0.4 ? 'DISPATCH' : 'BACKEND', status: 'HEALTHY' })
      }
      const traffic = topoNodes.map((n) => makeTraffic(n.id, { path: `/${n.id}-${'x'.repeat(Math.floor(rnd() * 20))}/**` }))
      const opts = compactMode
        ? { topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo: ref(new Map(topoNodes.map((n) => [n.id, { path: `/${n.id}/**` } as TopologyRouteInfo]))), origin: 'gateway' as const, compact: true }
        : { topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false) }
      const a = useTopologyLayout(opts)
      const b = useTopologyLayout(opts)
      expect(b.nodes.value, `随机树#${round} 两次计算逐字段相等`).toEqual(a.nodes.value)
      for (const n of a.nodes.value) {
        expect(Number.isFinite(n.x) && Number.isFinite(n.y), `随机树#${round} ${n.key} 有限坐标`).toBe(true)
        expect(n.y, `随机树#${round} ${n.key} 非负`).toBeGreaterThanOrEqual(0)
      }
      for (let i = 0; i < a.nodes.value.length; i++) {
        for (let j = i + 1; j < a.nodes.value.length; j++) {
          expect(nodeBoxesDisjoint(a.nodes.value[i], a.nodes.value[j]), `随机树#${round} ${a.nodes.value[i].key} 与 ${a.nodes.value[j].key} 包围盒不相交`).toBe(true)
        }
      }
    }
  })
})

// ── R6 估宽不依赖 DOM 且偏保守 ──────────────────────────────────────────
describe('S28-U2 R6 估宽纯函数（公式写明、对真实渲染保守）', () => {
  it('估宽公式：ASCII 6.4px/字符、非 ASCII（CJK/全角/省略号）11px/字符', () => {
    expect(estimateLabelWidth('/api/**')).toBeCloseTo(7 * LABEL_ASCII_W, 10)
    expect(estimateLabelWidth('/中文/**')).toBeCloseTo(4 * LABEL_ASCII_W + 2 * LABEL_WIDE_W, 10)
    expect(estimateLabelWidth('a…')).toBe(LABEL_ASCII_W + LABEL_WIDE_W)
  })

  it('估宽偏保守：常量 ≥ 10.5px 字体度量上界（等宽 ASCII ≤ 0.605em、CJK ≤ 1em）', () => {
    expect(LABEL_ASCII_W).toBeGreaterThanOrEqual(10.5 * 0.605) // DejaVu Sans Mono 0.602em 为最宽常见等宽
    expect(LABEL_WIDE_W).toBeGreaterThanOrEqual(10.5) // CJK/全角至多 1em
  })
})
