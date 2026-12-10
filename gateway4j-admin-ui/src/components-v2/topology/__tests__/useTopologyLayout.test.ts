/**
 * S26-F1-T：拓扑布局 composable 抽取（从 views-v2/overview/Overview.vue L439–707 原样搬到
 * components-v2/topology/useTopologyLayout.ts；本文件 = 新模块契约测试，先红为预期 —— 模块不存在）。
 *
 * 契约（票面钉死，S26-F2 按此使用）：
 * - 指标模式（总览用）：traffic + trafficFailed —— 行为与 Overview 原实现逐字段一致：
 *   列坐标 colX / 行距 ROW_PITCH=136 / 高度公式（基础 84，上游 chip +34，插件行 +22）、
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
import { useTopologyLayout, toNum, formatMs, formatQps, type LaidNode, type LaidEdge, type TopologyRouteInfo } from '@/components-v2/topology/useTopologyLayout'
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
  it('固定节点列坐标：client 20 / gateway 176 / chain 348；动态根 d1 568、子层 b1/b2 788（colX 原样）', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'client').x).toBe(20)
    expect(byKey(nodes.value, 'gateway').x).toBe(176)
    expect(byKey(nodes.value, 'chain-global').x).toBe(348)
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(568)
    expect(byKey(nodes.value, 'backend-b1').x).toBe(788)
    expect(byKey(nodes.value, 'backend-b2').x).toBe(788)
  })

  it('行距 136：同层序号从 0 起 —— depth4 首个 b1 y=20、第二个 b2 y=156；动态根 d1 与固定节点同排 20', () => {
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(byKey(nodes.value, 'client').y).toBe(20)
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b2').y).toBe(156)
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

  it('水平贝塞尔几何原样：d1(736,62)→b1(788, 20+140/2=90) = M 736 62 C 772 62, 752 90, 788 90，中点 (762,76)', () => {
    const { edges } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    const e = edge(edges.value, 'topo-edge-d1-b1')
    expect(e.d).toBe('M 736 62 C 772 62, 752 90, 788 90')
    expect(e.mx).toBe(762)
    expect(e.my).toBe(76)
  })

  it('画布尺寸：canvasW = max(620, 最右 x+w+24)=1000；canvasH = max(480, 最下 y+h+20)=480', () => {
    const { canvasW, canvasH } = useTopologyLayout({ topoNodes: ref(topoNodes()), topoEdges: ref(topoEdges()), text, traffic: ref(metricTraffic()), trafficFailed: ref(false) })
    expect(canvasW.value).toBe(1000)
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
    // 网关矮了 36 → gw→chain 边几何随之收紧：sy=20+40/2=40、ty=20+72/2=56、中点 my=48
    expect(edge(edges.value, 'topo-edge-gw-chain').my).toBe(48)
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

  it('几何与指标模式同源：列坐标 / 行距公式一致（b1 h=106 → 边终点 y=73）', () => {
    const { nodes, edges, canvasW } = layout()
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(568)
    expect(byKey(nodes.value, 'backend-b1').y).toBe(20)
    expect(edge(edges.value, 'topo-edge-d1-b1').d).toBe('M 736 62 C 772 62, 752 73, 788 73')
    expect(canvasW.value).toBe(1000)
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

  it('列位置：gateway 第 0 列 x=20；根路由从第 2 列 x=348；子层 x=568（colX 原样复用）', () => {
    const { nodes } = layoutGw()
    expect(byKey(nodes.value, 'gateway').x).toBe(20)
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(348)
    expect(byKey(nodes.value, 'dispatch-r9').x).toBe(348)
    expect(byKey(nodes.value, 'backend-b1').x).toBe(568)
    expect(byKey(nodes.value, 'backend-b9').x).toBe(568)
  })

  it('紧凑尺寸：行距 92（r9 y=112）；路由节点 h=52、插件行 +22（d1=74、b1=74、r9=52）；网关 h=40；compact 标记只挂在路由节点', () => {
    const { nodes } = layoutGw()
    expect(byKey(nodes.value, 'dispatch-r9').y).toBe(112)
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(20)
    expect(byKey(nodes.value, 'backend-b9').y).toBe(112)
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

  it('合成边几何走同一条水平贝塞尔公式：gw(168,40)→d1(348,57) = M 168 40 C 258 40, 258 57, 348 57', () => {
    const { edges } = layoutGw()
    const e = edge(edges.value, 'topo-edge-gw-d1')
    expect(e.d).toBe('M 168 40 C 258 40, 258 57, 348 57')
    expect(e.mx).toBe(258)
    expect(e.my).toBe(48.5)
  })

  it('画布尺寸随 gateway 起点收紧：canvasW = 756+24 = 780；canvasH 仍兜底 480', () => {
    const { canvasW, canvasH } = layoutGw()
    expect(canvasW.value).toBe(780)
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
    expect(byKey(nodes.value, 'dispatch-d1').x).toBe(568)
    expect(byKey(nodes.value, 'dispatch-d1').y).toBe(20)
    expect(byKey(nodes.value, 'client').x).toBe(20)
  })

  it('画布宽高按覆盖后的实际位置求包围盒：b1 → (2000,1200) → canvasW 2212 / canvasH 1360', () => {
    const positions = ref<Record<string, NodePosition>>({ 'backend-b1': { x: 2000, y: 1200 } })
    const { canvasW, canvasH } = useTopologyLayout({ ...metricOpts(), positions })
    expect(canvasW.value).toBe(2212) // 2000 + w188 + 24
    expect(canvasH.value).toBe(1360) // 1200 + h140 + 20
  })

  it('positions 响应式：覆盖 → 节点与画布重算；清空 → 回到自动布局位置', () => {
    const positions = ref<Record<string, NodePosition>>({})
    const { nodes, canvasW } = useTopologyLayout({ ...metricOpts(), positions })
    expect(byKey(nodes.value, 'backend-b1').x).toBe(788)
    positions.value = { 'backend-b1': { x: 1200, y: 40 } }
    expect(byKey(nodes.value, 'backend-b1').x).toBe(1200)
    expect(canvasW.value).toBe(1412) // 1200 + 188 + 24
    positions.value = {}
    expect(byKey(nodes.value, 'backend-b1').x).toBe(788)
    expect(canvasW.value).toBe(1000)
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
