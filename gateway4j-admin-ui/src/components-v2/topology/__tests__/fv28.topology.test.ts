/**
 * S28-FV：独立评审方测试（另起文件，不改实现者断言）——U2/U3 的补充钉。
 *
 * 覆盖（票面「二、独立测试」）：
 * - 布局：比实现者更多样的固定种子随机树（深 5 层、同父 8 扇出、长路径、同父同行水平连线、
 *   混合 DISPATCH/BACKEND 同列）上「缺省布局标签盒 ∩ 任一节点盒 = 空」；带位置覆盖时
 *   要么挪开、要么带 overlap 标记。
 * - gw→根固定列间放不下的超长标签：挪位 / overlap 底板标记（R1∩R5 张力的既定兜底，不无声重叠）。
 * - 标签顶层 svg 必须显式绝对定位（FV 发现 F2：当前只靠「所有兄弟都 absolute + 自己是唯一
 *   文档流元素」碰巧对齐 —— 钉 inline position:absolute/top:0/left:0，防后续回流漂移）。
 * - 拖动：含连字符 id 的多种组合（gw→-100、-100→-104、-106→雪花 id 同图）；拖动中标签重新
 *   判定；松手（及拖回原位的悬停态）与静止布局逐字段一致。
 */
import { describe, it, expect, beforeEach, afterEach } from 'vitest'
import { nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import { useTopologyLayout, edgeLabelBox, buildEdgeGeom, type LabelBox, type LaidNode, type LaidEdge, type TopologyRouteInfo } from '@/components-v2/topology/useTopologyLayout'
import type { TopologyNode, TopologyEdge } from '@/api/misc'
import type { RouteTrafficSummaryItem } from '@/api/v2'
import type { NodePosition } from '@/utils/topologyLayoutStore'
import { ref } from 'vue'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const text = (key: string) => String(dig(zhCN, key))
const dig = (obj: unknown, dotPath: string): unknown => dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)

function makeTraffic(id: string, over: Partial<RouteTrafficSummaryItem> = {}): RouteTrafficSummaryItem {
  return { route_id: id, route_name: id, path: `/${id}/**`, qps: 1, p95_latency_ms: 1, status: 'HEALTHY', upstream: null, ...(over as object) } as RouteTrafficSummaryItem
}

/** 标签盒与节点盒不相交（贴边判等用 ≤） */
const boxesDisjoint = (a: { x: number; y: number; w: number; h: number }, b: { x: number; y: number; w: number; h: number }): boolean =>
  a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y

function assertDefaultClear(nodes: LaidNode[], edges: LaidEdge[], scenario: string): void {
  for (const e of edges) {
    if (!e.label) continue
    const lb = edgeLabelBox(e)
    for (const n of nodes) {
      expect(boxesDisjoint(lb, { x: n.x, y: n.y, w: n.w, h: n.h }), `[${scenario}] 标签 ${e.key}「${e.label}」压节点 ${n.key}`).toBe(true)
    }
  }
}

describe('S28-FV 布局独立钉 — 缺省布局零遮挡（比实现者更多样的树形）', () => {
  it('深 5 层 + 同父 8 子（含同排水平连线）+ 混合 DISPATCH/BACKEND 同列 + 子级长路径（指标模式）', () => {
    const topoNodes: TopologyNode[] = [{ id: 'r0', name: 'root', type: 'DISPATCH', status: 'HEALTHY' }]
    const topoEdges: TopologyEdge[] = []
    const longPath = `/${'lo'.repeat(40)}/segment/**`
    // 同父 8 子：r0 → c0..c7（BACKEND / DISPATCH 混合 = 同列混型），首个子与父同行
    for (let i = 0; i < 8; i++) {
      const id = `c${i}`
      topoNodes.push({ id, name: id, type: i % 2 === 0 ? 'BACKEND' : 'DISPATCH', status: 'HEALTHY' })
      topoEdges.push({ source_id: 'r0', target_id: id, condition: '' })
    }
    // 深 5 层链：r0 → d1 → d2 → d3 → leaf（4 跳 = 第 5 层），路径一条超长（截断后仍须不压节点）
    let prev = 'r0'
    for (const [i, id] of ['k1', 'k2', 'k3', 'leaf'].entries()) {
      topoNodes.push({ id, name: id, type: i === 3 ? 'BACKEND' : 'DISPATCH', status: 'HEALTHY' })
      topoEdges.push({ source_id: prev, target_id: id, condition: '' })
      prev = id
    }
    const traffic = topoNodes.map((n, i) =>
      makeTraffic(n.id, { path: i === 1 ? longPath : `/${n.id}${i > 1 && i < 6 ? '/' + 'x'.repeat(20 + i) : ''}/**` })
    )
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false) })
    // S29-U1：父对准子组首尾中点（旧「父与首个子同排」退役）——r0 的子 = c0..c7 + k1 深链，
    // 首子中心 = c0 中心、尾子中心 = k1 中心（单链逐级传递到 leaf 的中心）
    const r0 = nodes.value.find((n) => n.key === 'dispatch-r0')!
    const c0 = nodes.value.find((n) => n.key === 'backend-c0')!
    const k1 = nodes.value.find((n) => n.key === 'dispatch-k1')!
    expect(r0.y + r0.h / 2, '父中心 = 首尾子中心平均（S29-U1 分层树布局）').toBe((c0.y + c0.h / 2 + k1.y + k1.h / 2) / 2)
    // 混型同列：c1（DISPATCH）与 c0（BACKEND）同 depth 同列
    expect(c0.x, '同列混型 x 相同').toBe(nodes.value.find((n) => n.key === 'dispatch-c1')!.x)
    assertDefaultClear(nodes.value, edges.value, 'FV-多样树')
    // 超长标签截断
    const longEdge = edges.value.find((e) => e.fullLabel === longPath)
    expect(longEdge, '缺超长路径边').toBeDefined()
    expect(longEdge!.lw).toBeLessThanOrEqual(180)
    expect(longEdge!.label.endsWith('…')).toBe(true)
  })

  it('同款树形（gateway 起点 + compact，路由拓扑页形状）：根路由短路径，子级长路径 — 缺省零遮挡', () => {
    const topoNodes: TopologyNode[] = [
      { id: 'r0', name: 'root', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'c1', name: 'child', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [{ source_id: 'r0', target_id: 'c1', condition: '' }]
    const longChild = `/${'q'.repeat(60)}/**`
    const info = ref(new Map<string, TopologyRouteInfo>([
      ['r0', { path: '/api/**' }],
      ['c1', { path: longChild }]
    ]))
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo: info, origin: 'gateway', compact: true })
    assertDefaultClear(nodes.value, edges.value, 'FV-gw起点')
    // 子列按截断后标签加宽（≥ 基线 568）
    expect(nodes.value.find((n) => n.key === 'backend-c1')!.x).toBeGreaterThanOrEqual(568)
  })

  it('位置覆盖布局：每条有标签连线要么已挪开（盒与节点两两不相交）、要么 overlap=true（不许无声重叠）', () => {
    const positions = ref<Record<string, NodePosition>>({
      'dispatch-r0': { x: 500, y: 300 },
      'backend-c0': { x: 900, y: 40 },
      'backend-c2': { x: 300, y: 30 }
    })
    const topoNodes: TopologyNode[] = [
      { id: 'r0', name: 'root', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'c0', name: 'c0', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'c2', name: 'c2', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [
      { source_id: 'r0', target_id: 'c0', condition: '' },
      { source_id: 'r0', target_id: 'c2', condition: '' }
    ]
    const traffic = topoNodes.map((n) => makeTraffic(n.id, { path: `/api/${n.id}/**` }))
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, traffic: ref(traffic), trafficFailed: ref(false), positions })
    for (const e of edges.value) {
      if (!e.label) continue
      const lb = edgeLabelBox(e)
      const hits = nodes.value.some((n) => !boxesDisjoint(lb, { x: n.x, y: n.y, w: n.w, h: n.h }))
      if (hits) expect(e.overlap, `[覆盖布局] ${e.key} 压节点必须标 overlap`).toBe(true)
      expect(e.t, `${e.key} 挪位范围 t`).toBeGreaterThanOrEqual(0.15 - 1e-9)
      expect(e.t, `${e.key} 挪位范围 t`).toBeLessThanOrEqual(0.85 + 1e-9)
    }
  })

  it('gw→根固定列间放不下的超长根路径标签：挪位后仍压节点 → 必须 overlap=true（不许无声重叠）——R1∩R5 张力的既定兜底', () => {
    const longRoot = `/${'p'.repeat(40)}/**` // 截断后约 177px > 网关列到根列(348) 的 180px 空当 − 两侧安全距
    const topoNodes: TopologyNode[] = [{ id: 'r0', name: 'root', type: 'DISPATCH', status: 'HEALTHY' }]
    const info = ref(new Map<string, TopologyRouteInfo>([['r0', { path: longRoot }]]))
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref([]), text, routeInfo: info, origin: 'gateway', compact: true })
    const gwEdge = edges.value.find((e) => e.key === 'topo-edge-gw-r0')
    expect(gwEdge, '缺 gw→根合成边').toBeDefined()
    expect(gwEdge!.label.length, '超长根路径截断').toBeLessThan(longRoot.length)
    const lb = edgeLabelBox(gwEdge!)
    const hits = nodes.value.some((n) => !boxesDisjoint(lb, { x: n.x, y: n.y, w: n.w, h: n.h }))
    if (hits) expect(gwEdge!.overlap, '挪不开的 gw→根标签必须标 overlap（组件画底板）').toBe(true)
  })
})

// ── 组件侧：标签顶层显式绝对定位（FV-F2）+ 拖动逐字段一致 ─────────────────
function ln(over: Partial<LaidNode> & Pick<LaidNode, 'key' | 'eid' | 'kind'>): LaidNode {
  return {
    routeId: null, name: '', typeLabel: '', icon: 'ri-global-line', meta: '', showStats: false,
    qpsText: '', p95Text: '', up: null, plugins: null, draft: false, routeStatus: null,
    x: 0, y: 0, w: 120, h: 40, ...over
  }
}
const le = (key: string, label = ''): LaidEdge => {
  const body = key.slice('topo-edge-'.length)
  const cut = body.indexOf('-')
  return {
    key, from: body.slice(0, cut), to: body.slice(cut + 1),
    d: 'M 0 0 C 0 0, 0 0, 0 0', mx: 0, my: 0, label, fullLabel: label,
    overlap: false, lx: 0, ly: 0, lw: 0, t: 0.5
  }
}

const pzAttached: Array<ReturnType<typeof mount>> = []
let patchedWidth: number | null = null
let patchedHeight: number | null = null
beforeEach(() => {
  patchedWidth = null
  patchedHeight = null
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', { configurable: true, get() { return patchedWidth ?? 0 } })
  Object.defineProperty(HTMLElement.prototype, 'clientHeight', { configurable: true, get() { return patchedHeight ?? 0 } })
})
afterEach(() => {
  // @ts-expect-error 测试夹具清理
  delete HTMLElement.prototype.clientWidth
  // @ts-expect-error 测试夹具清理
  delete HTMLElement.prototype.clientHeight
  for (const w of pzAttached) w.unmount()
  pzAttached.length = 0
})

function firePointer(el: Element, type: string, x: number, y: number, id = 1): void {
  const ev = new MouseEvent(type, { bubbles: true, cancelable: true, clientX: x, clientY: y, button: 0 })
  Object.defineProperty(ev, 'pointerId', { value: id })
  Object.defineProperty(ev, 'pointerType', { value: 'mouse' })
  el.dispatchEvent(ev)
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

describe('S28-FV 组件独立钉 — 标签顶层显式绝对定位', () => {
  it('FV-F2：.topo-edge-labels 层 inline style 显式 position:absolute/top:0/left:0（与 .topo-edges 同基准，不靠文档流巧合对齐）', () => {
    const w = mount(TopologyGraph, {
      props: { nodes: [ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关' })], edges: [le('topo-edge-gw-x')], canvasW: 800, canvasH: 400 },
      global: { plugins: [i18n] }
    })
    const edgesSvg = w.find('svg.topo-edges')
    const labelSvg = w.find('svg.topo-edge-labels')
    expect(labelSvg.exists()).toBe(true)
    expect(labelSvg.attributes('style'), '标签层应 inline 绝对定位').toContain('position: absolute')
    expect(labelSvg.attributes('style')).toContain('top: 0')
    expect(labelSvg.attributes('style')).toContain('left: 0')
    expect(edgesSvg.attributes('width')).toBe(labelSvg.attributes('width'))
    w.unmount()
  })
})

// ── 拖动独立钉：多种连字符组合同图 + 松手逐字段一致 ─────────────────────────
/** gw(20,20) → -100(348,20) → -104(609,20)；-106(348,112) → 雪花 id(609,112)。canvasW=1136 → fit 0.5 */
function dashedNodes(): LaidNode[] {
  return [
    ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关集群', x: 20, y: 20, w: 148, h: 40 }),
    ln({ key: 'dispatch--100', eid: '-100', kind: 'dispatch', name: 'api_gateway', typeLabel: '分发', icon: 'ri-git-merge-line', meta: '/api/**', routeId: '-100', x: 348, y: 20, w: 168, h: 52, compact: true }),
    ln({ key: 'backend--104', eid: '-104', kind: 'backend', name: 'order_service', typeLabel: '后置', icon: 'ri-git-branch-line', meta: '/api/order/**', routeId: '-104', x: 609, y: 20, w: 188, h: 52, compact: true }),
    ln({ key: 'dispatch--106', eid: '-106', kind: 'dispatch', name: 'internal_api', typeLabel: '分发', icon: 'ri-git-merge-line', meta: '/internal/**', routeId: '-106', x: 348, y: 112, w: 168, h: 52, compact: true }),
    ln({ key: 'backend-1809384712345678901', eid: '1809384712345678901', kind: 'backend', name: 'static_assets', typeLabel: '后置', icon: 'ri-git-branch-line', meta: '/static/**', routeId: '1809384712345678901', x: 609, y: 112, w: 188, h: 52, compact: true })
  ]
}

/** 静止夹具边直接用 buildEdgeGeom 生成（与拖动重算同一入口）——「拖回原位 = 静止逐字段一致」
 *  的等价性由此构造保证，不手写 lx/lw 等字段。occupied 按创建序贪心，与布局侧 edges 同口径。 */
function dashedEdges(nodesArr: LaidNode[]): LaidEdge[] {
  const obstacles: LabelBox[] = nodesArr.map((n) => ({ x: n.x, y: n.y, w: n.w, h: n.h }))
  const occupied: LabelBox[] = []
  const mk = (from: LaidNode, to: LaidNode, label = ''): LaidEdge => {
    const e = buildEdgeGeom({ key: `topo-edge-${from.eid}-${to.eid}`, from: from.eid, to: to.eid, s: from, t: to, fullLabel: label, obstacles, occupied })
    if (e.lw > 0) occupied.push(edgeLabelBox(e))
    return e
  }
  const byEid = (eid: string) => nodesArr.find((n) => n.eid === eid)!
  return [
    mk(byEid('gw'), byEid('-100')),
    mk(byEid('gw'), byEid('-106')),
    mk(byEid('-100'), byEid('-104'), '/api/order/**'),
    mk(byEid('-106'), byEid('1809384712345678901'), '/static/**')
  ]
}

async function mountDashedFitted(): Promise<VueWrapper<any>> {
  patchedWidth = 600
  patchedHeight = 480
  const w = mount(TopologyGraph, {
    props: { nodes: dashedNodes(), edges: dashedEdges(dashedNodes()), canvasW: 1136, canvasH: 400, panZoom: true, nodeDrag: true, zoomLabels: { zoomIn: '放大', zoomOut: '缩小', zoomFit: '适应', hint: 'hint' } },
    attachTo: document.body,
    global: { plugins: [i18n] }
  })
  pzAttached.push(w)
  await flushPromises()
  await w.setProps({ nodes: dashedNodes(), edges: dashedEdges(dashedNodes()) })
  await flushPromises()
  await nextTick()
  return w
}

describe('S28-FV 拖动独立钉 — 连字符 id 多组合 + 松手逐字段一致', () => {
  it('拖 -104：以它为端点的连线随临时位置重算，其余三条（gw→-100 / gw→-106 / -106→雪花）原引用原样；松手逐字段回到静止布局', async () => {
    const w = await mountDashedFitted()
    const before = dashedEdges(dashedNodes())
    const nodeEl = one(w, 'topo-node-backend--104').element
    firePointer(nodeEl, 'pointerdown', 700, 46)
    firePointer(nodeEl, 'pointermove', 770, 106) // ÷0.5 → 舞台 (140,120) → 临时 (749,140)
    await nextTick()
    expect(one(w, 'topo-node-backend--104').attributes('style')).toContain('left: 749px')
    // 本端点连线重算（终点 = 749, 20+26=46 → 竖移后 140+26=166）
    const movedD = one(w, 'topo-edge--100--104').find('path').attributes('d')
    expect(movedD).not.toBe(before[2].d)
    expect(movedD).toContain('749 166')
    // 无关三条逐字段原样（引用不变 → DOM 逐字符一致）
    expect(one(w, 'topo-edge-gw--100').find('path').attributes('d')).toBe(before[0].d)
    expect(one(w, 'topo-edge-gw--106').find('path').attributes('d')).toBe(before[1].d)
    expect(one(w, 'topo-edge--106-1809384712345678901').find('path').attributes('d')).toBe(before[3].d)
    // 松手 → 逐字段与静止布局一致
    firePointer(nodeEl, 'pointerup', 770, 106)
    await flushPromises()
    await nextTick()
    const rendered = (w.vm as unknown as { $: { setupState: { edgesRendered: LaidEdge[] } } }).$.setupState.edgesRendered
    expect(rendered).toEqual(before)
    expect(one(w, 'topo-edge--100--104').find('path').attributes('d')).toBe(before[2].d)
  })

  it('拖 -106（第二个分发）：连线与标签随动；拖回原位悬停态与静止布局逐字段一致（重算路径 = 静止口径）', async () => {
    const w = await mountDashedFitted()
    const before = dashedEdges(dashedNodes())
    const nodeEl = one(w, 'topo-node-dispatch--106').element
    firePointer(nodeEl, 'pointerdown', 400, 138)
    firePointer(nodeEl, 'pointermove', 460, 168) // ÷0.5 → (120,60) → 临时 (468,172)
    await nextTick()
    expect(one(w, 'topo-node-dispatch--106').attributes('style')).toContain('left: 468px')
    // 以 -106 为端点的两条都重算；另两条不动
    expect(one(w, 'topo-edge-gw--106').find('path').attributes('d')).not.toBe(before[1].d)
    expect(one(w, 'topo-edge--106-1809384712345678901').find('path').attributes('d')).not.toBe(before[3].d)
    expect(one(w, 'topo-edge--100--104').find('path').attributes('d')).toBe(before[2].d)
    // 拖回原位 → 临时位置 = laid 位置 → 渲染与静止逐字段一致
    firePointer(nodeEl, 'pointermove', 400, 138)
    await nextTick()
    const rendered = (w.vm as unknown as { $: { setupState: { edgesRendered: LaidEdge[] } } }).$.setupState.edgesRendered
    expect(rendered).toEqual(before)
    // 松手
    firePointer(nodeEl, 'pointerup', 400, 138)
    await flushPromises()
    await nextTick()
    expect(((w.vm as unknown as { $: { setupState: { edgesRendered: LaidEdge[] } } }).$.setupState.edgesRendered)).toEqual(before)
  })
})

// ══ S28-P：拖动中被拖节点压住连线标签（主 agent 看 mid-drag 截图发现）══════════
// 现象：拖动节点时 .topo-node.is-dragging { z-index: 2 } 把被拖节点（连同选中光圈）抬到
// 标签层之上 —— U2 R2 的「标签永不被盖住」在这一瞬被破坏。修法口径：标签层恒在节点
//（含拖动中节点）之上，但仍低于浮动工具条（.pz-ui z-index:5）。jsdom 读不到 SCSS 计算
// 值，本钉经 inline style 钉数值关系：标签层 z-index ∈ (2, 5) —— 2 = is-dragging 样式值、
// 5 = pz-ui 样式值（两处 SCSS 若改值，必须同步本钉与组件内注释的层级表）。
describe('S28-P 组件独立钉 — 标签层恒在拖动节点之上', () => {
  it('FV-P：.topo-edge-labels 层显式 z-index，高于拖动节点（is-dragging=2）且低于浮动工具条（pz-ui=5）', () => {
    const w = mount(TopologyGraph, {
      props: { nodes: [ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关' })], edges: [le('topo-edge-gw-x')], canvasW: 800, canvasH: 400 },
      global: { plugins: [i18n] }
    })
    const style = w.find('svg.topo-edge-labels').attributes('style') ?? ''
    const m = /(?:^|;)\s*z-index:\s*(\d+)\s*(?:;|$)/.exec(style)
    expect(m, `标签层应显式声明 z-index（现 style="${style}"）`).toBeTruthy()
    const z = Number(m![1])
    expect(z, `标签层 z-index=${z} 必须高于拖动节点 is-dragging 的 2`).toBeGreaterThan(2)
    expect(z, `标签层 z-index=${z} 必须低于浮动工具条 pz-ui 的 5`).toBeLessThan(5)
    w.unmount()
  })
})
