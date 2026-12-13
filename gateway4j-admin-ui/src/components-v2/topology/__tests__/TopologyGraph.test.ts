/**
 * S26-F1-T：拓扑展示组件抽取（views-v2/overview/Overview.vue 模板 L29–102 + 缩放适配 +
 * 样式 L813–997 原样搬进 components-v2/topology/TopologyGraph.vue；本文件 = 新组件契约测试，
 * 先红为预期 —— 模块不存在）。
 *
 * 契约（票面钉死，S26-F2 按此使用）：
 * - props：nodes / edges / canvasW / canvasH / selectedRouteId / chainText / chainTitle /
 *   pluginsDegraded / nodeHint；可选 refitKey（变化 → nextTick 后清 latch 重新量宽一次）、
 *   showLifecycle（缺省 false；true = 生命周期角标 topo-status-tag + data-state，文案由
 *   lifecycleText 函数 prop 提供，草稿与离线降饱和；缺省/PUBLISHED 不显示）。
 * - emits：nodeClick / nodeDblclick / nodeEnter / nodeSpace（载荷 LaidNode；Space 带 prevent）。
 * - DOM / class / testid 与 Overview 现状一致（根元素 .topo-scroll；缩放适配一次性 latch）。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import fs from 'fs'
import path from 'path'
import { nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import type { LaidNode, LaidEdge } from '@/components-v2/topology/useTopologyLayout'
import type { NodePosition } from '@/utils/topologyLayoutStore'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

const dig = (obj: unknown, dotPath: string): unknown => dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
const zh = (key: string) => String(dig(zhCN, key))

/** LaidNode 夹具工厂（缺省即固定虚拟节点形状；路由节点传 routeId/kind） */
function ln(over: Partial<LaidNode> & Pick<LaidNode, 'key' | 'eid' | 'kind'>): LaidNode {
  return {
    routeId: null, name: '', typeLabel: '', icon: 'ri-global-line', meta: '', showStats: false,
    qpsText: '', p95Text: '', up: null, plugins: null, draft: false, routeStatus: null,
    x: 0, y: 0, w: 120, h: 40, ...over
  }
}
/** S28-U2：夹具带新字段缺省（from/to 自 key 简单拆；拖动/标签层用例按需覆写） */
const le = (key: string, label = ''): LaidEdge => {
  const body = key.slice('topo-edge-'.length)
  const cut = body.indexOf('-')
  return {
    key, from: body.slice(0, cut), to: body.slice(cut + 1),
    d: 'M 0 0 C 0 0, 0 0, 0 0', mx: 0, my: 0, label, fullLabel: label,
    overlap: false, lx: 0, ly: 0, lw: 0, t: 0.5
  }
}

/** 固定 3 节点（合成期形状）+ 可选路由节点 */
function syntheticNodes(): LaidNode[] {
  return [
    ln({ key: 'client', eid: 'client', kind: 'client', name: '客户端' }),
    ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关集群' }),
    ln({ key: 'chain-global', eid: 'chain', kind: 'chain', name: '插件链（共享段）' })
  ]
}
function routeNodes(): LaidNode[] {
  return [
    ...syntheticNodes(),
    ln({ key: 'dispatch-d1', eid: 'd1', kind: 'dispatch', name: 'api_gateway', typeLabel: '分发', icon: 'ri-git-merge-line', meta: '/api/**', routeId: 'd1', showStats: true, qpsText: '221', p95Text: '—', x: 568, y: 20, w: 168, h: 84 }),
    ln({ key: 'backend-b1', eid: 'b1', kind: 'backend', name: 'user_service', typeLabel: '后置', icon: 'ri-git-branch-line', meta: '/api/user/**', routeId: 'b1', showStats: true, qpsText: '118', p95Text: '31 ms', up: { reachable: true, latency_ms: 8 }, x: 788, y: 156, w: 188, h: 118 })
  ]
}
function baseEdges(): LaidEdge[] {
  return [
    le('topo-edge-client-gw'),
    le('topo-edge-gw-chain'),
    le('topo-edge-chain-d1', '/api/**'),
    le('topo-edge-d1-b1', '/api/user/**')
  ]
}

interface MountOpts {
  nodes?: LaidNode[]
  edges?: LaidEdge[]
  canvasW?: number
  canvasH?: number
  selectedRouteId?: string
  chainText?: string
  chainTitle?: string
  pluginsDegraded?: boolean
  nodeHint?: string
  refitKey?: string | number
  showLifecycle?: boolean
  lifecycleText?: (status: string) => string
  panZoom?: boolean
  zoomLabels?: { zoomIn: string; zoomOut: string; zoomFit: string; hint: string; autoLayout?: string; autoLayoutIdle?: string; addNode?: string }
  // ── S27-F1a 新增可选 props ──
  nodeDrag?: boolean
  positions?: Record<string, NodePosition>
  selectedNodeKey?: string
  focusKey?: string
  showAddButton?: boolean
  contextMenu?: boolean
  attach?: boolean
}

function mountGraph(opts: MountOpts = {}): VueWrapper<any> {
  const wrapper = mount(TopologyGraph, {
    props: {
      nodes: opts.nodes ?? syntheticNodes(),
      edges: opts.edges ?? baseEdges(),
      canvasW: opts.canvasW ?? 1000,
      canvasH: opts.canvasH ?? 520,
      selectedRouteId: opts.selectedRouteId ?? '',
      chainText: opts.chainText ?? '插件 2：日志插件 › 跟踪插件',
      chainTitle: opts.chainTitle ?? '日志插件 › 跟踪插件',
      pluginsDegraded: opts.pluginsDegraded ?? false,
      nodeHint: opts.nodeHint ?? 'hint-text',
      refitKey: opts.refitKey,
      showLifecycle: opts.showLifecycle ?? false,
      lifecycleText: opts.lifecycleText,
      panZoom: opts.panZoom ?? false,
      zoomLabels: opts.zoomLabels,
      // S27-F1a：新可选 props 缺省不传 = 现状一字不变
      nodeDrag: opts.nodeDrag,
      positions: opts.positions,
      selectedNodeKey: opts.selectedNodeKey,
      focusKey: opts.focusKey,
      showAddButton: opts.showAddButton,
      contextMenu: opts.contextMenu
    },
    // S26-F3：panzoom 手势的 window 指针监听依赖事件冒泡到 window —— 游离挂载（默认）不冒泡，
    // 必须真挂 document（Topology.test.ts 同款做法）；统一在 afterEach 卸载防 DOM 泄漏
    attachTo: opts.attach ? document.body : undefined,
    global: { plugins: [i18n] }
  })
  if (opts.attach) pzAttached.push(wrapper)
  return wrapper
}

/** attachTo 挂载的 wrapper 统一卸载（CommandPalette.test.ts / Topology.test.ts 先例） */
const pzAttached: Array<ReturnType<typeof mount>> = []

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

// jsdom clientWidth 恒 0：按 Overview.fit-draft.test.ts 同款补丁量宽（fit 度量通道）
// S26-F3：panzoom 适配还要量容器高 → clientHeight 同款补丁（旧路径不读它，既有用例零影响）
let patchedWidth: number | null = null
let patchedHeight: number | null = null
beforeEach(() => {
  patchedWidth = null
  patchedHeight = null
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', {
    configurable: true,
    get() { return patchedWidth ?? 0 }
  })
  Object.defineProperty(HTMLElement.prototype, 'clientHeight', {
    configurable: true,
    get() { return patchedHeight ?? 0 }
  })
})
afterEach(() => {
  // @ts-expect-error 测试夹具清理（clientWidth 是本文件在原型上定义的 own property）
  delete HTMLElement.prototype.clientWidth
  // @ts-expect-error 测试夹具清理（clientHeight 同上）
  delete HTMLElement.prototype.clientHeight
  // S26-F3：attachTo 挂载的 panzoom 用例统一卸载，防 document 泄漏串扰
  for (const w of pzAttached) w.unmount()
  pzAttached.length = 0
})

// ── S26-F3 测试辅助：指针 / 滚轮事件（jsdom 无 PointerEvent；WheelEvent 兜底）───────
function firePointer(el: Element, type: string, x: number, y: number, id = 1): void {
  const ev = new MouseEvent(type, { bubbles: true, cancelable: true, clientX: x, clientY: y, button: 0 })
  Object.defineProperty(ev, 'pointerId', { value: id })
  Object.defineProperty(ev, 'pointerType', { value: 'mouse' })
  el.dispatchEvent(ev)
}

function fireWheel(el: Element, o: { x: number; y: number; dy: number; ctrl?: boolean }): { defaultPrevented: boolean } {
  let ev: Event
  if (typeof WheelEvent === 'function') {
    ev = new WheelEvent('wheel', { bubbles: true, cancelable: true, clientX: o.x, clientY: o.y, deltaY: o.dy, ctrlKey: o.ctrl ?? false })
  } else {
    ev = new MouseEvent('wheel', { bubbles: true, cancelable: true, clientX: o.x, clientY: o.y })
    Object.defineProperty(ev, 'deltaY', { value: o.dy })
    Object.defineProperty(ev, 'ctrlKey', { value: o.ctrl ?? false })
  }
  el.dispatchEvent(ev)
  return { defaultPrevented: (ev as WheelEvent).defaultPrevented }
}

/** 从 stage 的 style 串解析 translate(tx,ty) scale(s)（jsdom style 序列化稳定） */
function readStage(w: VueWrapper<any>): { tx: number; ty: number; s: number } {
  const style = w.find('.topo-stage').attributes('style') ?? ''
  const m = style.match(/translate\((-?[\d.]+)px, (-?[\d.]+)px\) scale\((-?[\d.]+)\)/)
  expect(m, `stage 应有 panzoom 变换：${style}`).toBeTruthy()
  return { tx: parseFloat(m![1]), ty: parseFloat(m![2]), s: parseFloat(m![3]) }
}

const FZ = { zoomIn: '放大', zoomOut: '缩小', zoomFit: '适应', hint: '拖动平移 · Ctrl/⌘ + 滚轮缩放' }

/** panzoom 用例统一入口：合成期挂载 → 容器 600×480 → 真实拓扑到达 → fit（0.568 / 居中） */
async function mountPanzoomFitted(opts: MountOpts = {}): Promise<VueWrapper<any>> {
  patchedWidth = 600
  patchedHeight = 480
  const w = mountGraph({ ...opts, panZoom: true, zoomLabels: opts.zoomLabels ?? FZ, attach: true })
  await flushPromises()
  await w.setProps({ nodes: routeNodes() })
  await flushPromises()
  await nextTick()
  return w
}

describe('TopologyGraph — 节点 / 边渲染（testid 与 DOM 契约）', () => {
  it('根元素 .topo-scroll；节点 topo-node-{key} 与边 topo-edge-{from}-{to} testid 渲染；边标签显示', () => {
    const w = mountGraph({ nodes: routeNodes() })
    expect(w.find('.topo-scroll').exists()).toBe(true)
    expect(w.find('.topo-viewport').exists()).toBe(true)
    expect(w.find('.topo-stage').exists()).toBe(true)
    expect(w.find('.topo-dots').exists()).toBe(true)
    for (const tid of ['topo-node-client', 'topo-node-gateway', 'topo-node-chain-global', 'topo-node-dispatch-d1', 'topo-node-backend-b1']) {
      expect(one(w, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    for (const tid of ['topo-edge-client-gw', 'topo-edge-gw-chain', 'topo-edge-chain-d1', 'topo-edge-d1-b1']) {
      expect(one(w, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    expect(one(w, 'topo-edge-d1-b1').text()).toBe('')
    expect(one(w, 'topo-edge-client-gw').text()).toBe('')
    expect(one(w, 'topo-node-backend-b1').find('[data-testid="topo-qps"]').text()).toContain('118')
    expect(one(w, 'topo-node-backend-b1').find('[data-testid="topo-up-b1"]').exists()).toBe(true)
    expect(one(w, 'topo-node-backend-b1').find('[data-testid="topo-dot"]').attributes('data-state')).toBe('ok')
  })

  it('节点内联几何样式按 LaidNode x/y/w/h 输出', () => {
    const w = mountGraph({ nodes: routeNodes() })
    const style = one(w, 'topo-node-backend-b1').attributes('style')
    expect(style).toContain('left: 788px')
    expect(style).toContain('top: 156px')
    expect(style).toContain('width: 188px')
    expect(style).toContain('height: 118px')
  })

  it('网关节点统计（showStats）与 svg 画布尺寸按 props', () => {
    const w = mountGraph({
      nodes: [ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关集群', showStats: true, qpsText: '473', p95Text: '60 ms' })],
      edges: [], canvasW: 800, canvasH: 600
    })
    expect(one(w, 'topo-node-gateway').find('[data-testid="topo-p95"]').text()).toContain('60 ms')
    expect(w.find('svg.topo-edges').attributes('width')).toBe('800')
    expect(w.find('svg.topo-edges').attributes('height')).toBe('600')
  })
})

describe('TopologyGraph — 四个节点事件（载荷 LaidNode；Space prevent）', () => {
  it('click / dblclick / keydown.enter / keydown.space 分别触发 nodeClick / nodeDblclick / nodeEnter / nodeSpace，载荷是该节点', async () => {
    const w = mountGraph({ nodes: routeNodes() })
    const node = one(w, 'topo-node-backend-b1')
    await node.trigger('click')
    await node.trigger('dblclick')
    await node.trigger('keydown.enter')
    await node.trigger('keydown.space')
    await flushPromises()
    expect((w.emitted('nodeClick')?.[0]?.[0] as LaidNode).eid).toBe('b1')
    expect((w.emitted('nodeDblclick')?.[0]?.[0] as LaidNode).eid).toBe('b1')
    expect((w.emitted('nodeEnter')?.[0]?.[0] as LaidNode).eid).toBe('b1')
    expect((w.emitted('nodeSpace')?.[0]?.[0] as LaidNode).eid).toBe('b1')
    // Space 带 .prevent 防页面滚动（真实 KeyboardEvent 走 Vue 修饰符通道验证 defaultPrevented）
    const spaceEv = new KeyboardEvent('keydown', { key: ' ', bubbles: true, cancelable: true })
    node.element.dispatchEvent(spaceEv)
    expect(spaceEv.defaultPrevented, 'Space 带 .prevent 防页面滚动').toBe(true)
  })

  it('固定节点 client：click 照常上抛（父层决定不处理），aria-label 不设、title 不设、无 tabindex', async () => {
    const w = mountGraph()
    const client = one(w, 'topo-node-client')
    await client.trigger('click')
    expect(w.emitted('nodeClick')?.length).toBe(1)
    expect(client.attributes('aria-label')).toBeUndefined()
    expect(client.attributes('title')).toBeUndefined()
    expect(client.attributes('tabindex')).toBeUndefined()
  })
})

describe('TopologyGraph — 选中态与可访问名（Overview 现状契约随迁）', () => {
  it('selectedRouteId 命中 → is-selected 类 + data-selected="true"；未命中不设 data-selected', () => {
    const w = mountGraph({ nodes: routeNodes(), selectedRouteId: 'b1' })
    const b1 = one(w, 'topo-node-backend-b1')
    expect(b1.classes()).toContain('is-selected')
    expect(b1.attributes('data-selected')).toBe('true')
    expect(one(w, 'topo-node-dispatch-d1').attributes('data-selected')).toBeUndefined()
    expect(one(w, 'topo-node-client').classes()).not.toContain('is-selected')
  })

  it('路由节点 title = nodeHint prop；可访问名 = viewDetail 命名插值（不写死在组件）', () => {
    const w = mountGraph({ nodes: routeNodes(), nodeHint: 'hint-text' })
    const b1 = one(w, 'topo-node-backend-b1')
    expect(b1.attributes('title')).toBe('hint-text')
    expect(b1.attributes('aria-label')).toBe(zh('v2.routes.viewDetail').replace('{name}', 'user_service'))
    expect(b1.attributes('tabindex')).toBe('0')
  })

  it('链节点 role=link + aria-label=chainAria + tabindex=0；链正文 chainText / 悬停 chainTitle', () => {
    const w = mountGraph({ chainText: '插件 2：日志插件 › 跟踪插件', chainTitle: '日志插件 › 跟踪插件' })
    const chain = one(w, 'topo-node-chain-global')
    expect(chain.attributes('role')).toBe('link')
    expect(chain.attributes('aria-label')).toBe(zh('v2.overview.chainAria'))
    expect(chain.attributes('tabindex')).toBe('0')
    const line = one(w, 'topo-chain-line')
    expect(line.exists()).toBe(true)
    expect(line.text()).toBe('插件 2：日志插件 › 跟踪插件')
    expect(line.attributes('title')).toBe('日志插件 › 跟踪插件')
  })

  it('pluginsDegraded=true → topo-chain-degraded 可见、topo-chain-line 不渲染', () => {
    const w = mountGraph({ pluginsDegraded: true })
    expect(one(w, 'topo-chain-degraded').exists()).toBe(true)
    expect(one(w, 'topo-chain-degraded').text()).toContain(zh('v2.overview.chainDegraded'))
    expect(one(w, 'topo-chain-line').exists()).toBe(false)
  })
})

// ── S17-U3 S-1 缩放适配随迁：一次性 latch + refitKey 重量 ─────────────────
describe('TopologyGraph — 缩放适配（首图就绪量一次 latch；refitKey 变化重新量）', () => {
  it('容器 600px < canvasW 1000 → stage scale(0.6) + 根 is-fitted；viewport 高度同步缩放', async () => {
    patchedWidth = 600
    const w = mountGraph()
    // 合成节点期不 fit（真实路由节点未到）：与 Overview 既有 latch 语义一致
    await flushPromises()
    expect(w.find('.topo-stage').attributes('style') ?? '').not.toMatch(/scale\(0\.\d+\)/)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-fitted')
    // 真实拓扑到达（含路由节点）→ 此时才量宽 fit
    await w.setProps({ nodes: routeNodes() })
    await flushPromises()
    await nextTick()
    const style = w.find('.topo-stage').attributes('style')
    expect(style).toMatch(/scale\(0\.6\)/)
    expect(w.find('.topo-scroll').classes()).toContain('is-fitted')
    expect(w.find('.topo-viewport').attributes('style')).toContain('height: 312px') // 520 * 0.6
  })

  it('一次性 latch：fit 后 nodes 再变（画布变宽）不重算缩放比', async () => {
    patchedWidth = 600
    const w = mountGraph()
    await w.setProps({ nodes: routeNodes() })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style')).toMatch(/scale\(0\.6\)/)
    // 画布变宽后若重算应得 scale(0.375)；latch 生效则保持 0.6（width/height 随 props 正常流动）
    await w.setProps({ canvasW: 1600, canvasH: 700 })
    await flushPromises()
    await nextTick()
    const style = w.find('.topo-stage').attributes('style')
    expect(style, 'latch：刷新不重算缩放比').toMatch(/scale\(0\.6\)/)
    expect(style).toContain('width: 1600px')
    await w.setProps({ nodes: [...routeNodes(), ln({ key: 'backend-b9', eid: 'b9', kind: 'backend', name: 'x', routeId: 'b9', x: 788, y: 292, w: 188, h: 84 })] })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style'), 'nodes 变化同样不重算').toMatch(/scale\(0\.6\)/)
  })

  it('画布放得下（容器 2000px）→ 不缩放（无 is-fitted、无 scale 变换）', async () => {
    patchedWidth = 2000
    const w = mountGraph()
    await w.setProps({ nodes: routeNodes() })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style') ?? '').not.toMatch(/scale\(0\.\d+\)/)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-fitted')
  })

  it('refitKey 变化 → nextTick 后清 latch 重量宽一次（变宽解除缩放；再变窄重新降比；后续 nodes 变化不再重算）', async () => {
    patchedWidth = 600
    const w = mountGraph()
    await w.setProps({ nodes: routeNodes() })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style')).toMatch(/scale\(0\.6\)/)
    // 容器变宽 + refitKey 变化 → 重新量：放得下 → 解除缩放
    patchedWidth = 1200
    await w.setProps({ refitKey: 'refit-1' })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style') ?? '').not.toMatch(/scale\(0\.\d+\)/)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-fitted')
    // 再次 refit + 容器变窄 → 重新降比（500/1000=0.5）
    patchedWidth = 500
    await w.setProps({ refitKey: 'refit-2' })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style')).toMatch(/scale\(0\.5\)/)
    expect(w.find('.topo-scroll').classes()).toContain('is-fitted')
    // refit 后恢复一次性 latch：nodes 再变不重算
    await w.setProps({ nodes: routeNodes(), canvasW: 1600 })
    await flushPromises()
    await nextTick()
    expect(w.find('.topo-stage').attributes('style')).toMatch(/scale\(0\.5\)/)
  })
})

// ── showLifecycle（S26-F2 用；总览不开，缺省行为不变）─────────────────────
describe('TopologyGraph — showLifecycle 生命周期角标（S26-F1 新增能力，缺省关）', () => {
  it('缺省（showLifecycle=false）：草稿节点只有 topo-draft-tag（现状），无 topo-status-tag', () => {
    const nodes = routeNodes().map((n) => (n.key === 'backend-b1' ? { ...n, draft: true, routeStatus: 'DRAFT' } : n))
    const w = mountGraph({ nodes })
    expect(one(w, 'topo-draft-tag').exists()).toBe(true)
    expect(one(w, 'topo-draft-tag').text()).toContain(zh('v2.routes.statusDraft'))
    expect(one(w, 'topo-status-tag').exists()).toBe(false)
    expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-draft')
  })

  it('showLifecycle=true：DRAFT → topo-status-tag data-state=DRAFT、文案来自 lifecycleText、降饱和、不再出 topo-draft-tag', () => {
    const nodes = routeNodes().map((n) => (n.key === 'backend-b1' ? { ...n, draft: true, routeStatus: 'DRAFT' } : n))
    const w = mountGraph({ nodes, showLifecycle: true, lifecycleText: (s) => ({ DRAFT: '草稿', OFFLINE: '已离线', CHANGING: '变更中' }[s] ?? s) })
    const tag = one(w, 'topo-status-tag')
    expect(tag.exists()).toBe(true)
    expect(tag.attributes('data-state')).toBe('DRAFT')
    expect(tag.text()).toBe('草稿')
    expect(one(w, 'topo-draft-tag').exists()).toBe(false)
    expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-draft')
  })

  it('showLifecycle=true：OFFLINE 降饱和；CHANGING 有角标不降饱和；PUBLISHED / 缺省无角标', () => {
    const mk = (routeStatus: string | null) => routeNodes().map((n) => (n.key === 'backend-b1' ? { ...n, routeStatus } : n))
    const mount2 = (routeStatus: string | null) => mountGraph({ nodes: mk(routeStatus), showLifecycle: true, lifecycleText: (s) => s })
    const offline = mount2('OFFLINE')
    expect(one(offline, 'topo-status-tag').attributes('data-state')).toBe('OFFLINE')
    expect(one(offline, 'topo-node-backend-b1').classes()).toContain('is-draft')
    offline.unmount()

    const changing = mount2('CHANGING')
    expect(one(changing, 'topo-status-tag').exists()).toBe(true)
    expect(one(changing, 'topo-node-backend-b1').classes()).not.toContain('is-draft')
    changing.unmount()

    const published = mount2('PUBLISHED')
    expect(one(published, 'topo-status-tag').exists()).toBe(false)
    expect(one(published, 'topo-draft-tag').exists()).toBe(false)
    published.unmount()

    const missing = mount2(null)
    expect(one(missing, 'topo-status-tag').exists()).toBe(false)
    missing.unmount()
  })
})

// ══ S26-F3：放大缩小与平移（panZoom 可选 prop；只有路由拓扑页开启）══════════════
// 契约：false = 现状一字不变；true = 容器 overflow hidden + translate/scale 舞台 +
// 工具条（－/百分比/＋/适应，文案经 zoomLabels prop 传入）+ ctrl/⌘ 滚轮以光标为中心缩放 +
// 空白处指针拖动平移（限位 120px）+ refitKey/resize 重新适应 + 初始视图 = 适应（宽高取较小
// 比例，下限 0.2、留 16px 内边距、上限 1 只缩小不放大）。
describe('TopologyGraph — panZoom=false（缺省）现状不变（S26-F3）', () => {
  it('不渲染工具条、根无 is-panzoom；ctrl+wheel 不拦截不缩放；指针拖动不平移', async () => {
    patchedWidth = 600
    const w = mountGraph()
    await flushPromises()
    await w.setProps({ nodes: routeNodes() })
    await flushPromises()
    await nextTick()
    expect(one(w, 'topo-zoom-toolbar').exists()).toBe(false)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-panzoom')
    const styleBefore = w.find('.topo-stage').attributes('style')
    const vp = w.find('.topo-viewport').element
    const r1 = fireWheel(vp, { x: 300, y: 200, dy: -120, ctrl: true })
    expect(r1.defaultPrevented).toBe(false)
    expect(w.find('.topo-stage').attributes('style')).toBe(styleBefore)
    firePointer(vp, 'pointerdown', 300, 200)
    firePointer(vp, 'pointermove', 340, 240)
    firePointer(vp, 'pointerup', 340, 240)
    await flushPromises()
    expect(w.find('.topo-stage').attributes('style')).toBe(styleBefore)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-panning')
  })
})

describe('TopologyGraph — panZoom=true 工具条与初始适应（S26-F3）', () => {
  it('工具条 testid / 可访问名 / 提示全部来自 zoomLabels prop（组件不写死文案）；根有 is-panzoom', () => {
    const w = mountGraph({ panZoom: true, zoomLabels: FZ })
    expect(one(w, 'topo-zoom-toolbar').exists()).toBe(true)
    expect(one(w, 'topo-zoom-hint').text()).toBe(FZ.hint)
    expect(one(w, 'topo-zoom-level').text()).toBe('100%')
    expect(one(w, 'topo-zoom-in').attributes('aria-label')).toBe(FZ.zoomIn)
    expect(one(w, 'topo-zoom-out').attributes('aria-label')).toBe(FZ.zoomOut)
    expect(one(w, 'topo-zoom-fit').attributes('aria-label')).toBe(FZ.zoomFit)
    expect(one(w, 'topo-zoom-in').attributes('title')).toBe(FZ.zoomIn)
    expect(w.find('.topo-scroll').classes()).toContain('is-panzoom')
    expect(w.find('.topo-scroll').classes()).not.toContain('is-fitted')
    // legacy fitScale 路径不得在 panzoom 模式生效（viewport 高度不来自 canvasH×fitScale）
    expect(w.find('.topo-viewport').attributes('style') ?? '').not.toContain('height: 27')
  })

  it('初始适应：容器 600×480 / 画布 1000×400 → scale 0.568、tx=16 / ty=126.4 居中、百分比 57%、视口钉在量到的容器高', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const { tx, ty, s } = readStage(w)
    expect(s).toBeCloseTo(0.568, 5)
    expect(tx).toBeCloseTo(16, 5)
    expect(ty).toBeCloseTo(126.4, 5)
    expect(one(w, 'topo-zoom-level').text()).toBe('57%')
    expect(w.find('.topo-viewport').attributes('style')).toContain('height: 480px')
    expect(w.find('.topo-scroll').classes()).not.toContain('is-fitted')
  })

  it('＋/－ 每步 ×1.25 以视口中心缩放；到 400% / 20% 按钮 disabled', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    await one(w, 'topo-zoom-in').trigger('click')
    const z1 = readStage(w)
    expect(z1.s).toBeCloseTo(0.71, 5)
    expect(one(w, 'topo-zoom-level').text()).toBe('71%')
    // 以视口中心 (300,240) 为缩放中心：tx=300-(300-16)/0.568*0.71=-55
    expect(z1.tx).toBeCloseTo(-55, 3)
    expect(z1.ty).toBeCloseTo(240 - ((240 - 126.4) / 0.568) * 0.71, 3)
    await one(w, 'topo-zoom-out').trigger('click')
    expect(readStage(w).s).toBeCloseTo(0.568, 5)
    expect(one(w, 'topo-zoom-level').text()).toBe('57%')
    // 连点 ＋ 到上限 400% → disabled
    for (let i = 0; i < 30 && one(w, 'topo-zoom-in').attributes('disabled') == null; i++) {
      await one(w, 'topo-zoom-in').trigger('click')
    }
    expect(one(w, 'topo-zoom-in').attributes('disabled')).toBeDefined()
    expect(one(w, 'topo-zoom-level').text()).toBe('400%')
    // 连点 － 到下限 20% → disabled
    for (let i = 0; i < 60 && one(w, 'topo-zoom-out').attributes('disabled') == null; i++) {
      await one(w, 'topo-zoom-out').trigger('click')
    }
    expect(one(w, 'topo-zoom-out').attributes('disabled')).toBeDefined()
    expect(one(w, 'topo-zoom-level').text()).toBe('20%')
    expect(one(w, 'topo-zoom-in').attributes('disabled')).toBeUndefined()
  })

  it('「适应」复位到初始适应比例与居中；refitKey 变化重新适应；selectedRouteId 变化不重适应（S26-F3 追加 A）', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const initial = readStage(w)
    await one(w, 'topo-zoom-in').trigger('click')
    await one(w, 'topo-zoom-in').trigger('click')
    await one(w, 'topo-zoom-fit').trigger('click')
    const after = readStage(w)
    expect(after.s).toBeCloseTo(initial.s, 5)
    expect(after.tx).toBeCloseTo(initial.tx, 5)
    expect(after.ty).toBeCloseTo(initial.ty, 5)
    // refitKey 变化：容器变窄 500 → 重新量宽重适应（0.468、居中）
    patchedWidth = 500
    await w.setProps({ refitKey: 'refit-1' })
    await flushPromises()
    await nextTick()
    const refit = readStage(w)
    expect(refit.s).toBeCloseTo(0.468, 5)
    expect(refit.tx).toBeCloseTo(16, 5)
    expect(refit.ty).toBeCloseTo((480 - 400 * 0.468) / 2, 5)
    // 选中路由（selectedRouteId 变化）不得触发重新适应
    await w.setProps({ selectedRouteId: 'b1' })
    await flushPromises()
    await nextTick()
    const afterSel = readStage(w)
    expect(afterSel.s).toBeCloseTo(0.468, 5)
    expect(afterSel.tx).toBeCloseTo(refit.tx, 5)
    expect(afterSel.ty).toBeCloseTo(refit.ty, 5)
  })

  it('ctrl+wheel 以光标为缩放中心（光标下的点不动）且 preventDefault；普通滚轮放行不缩放', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const vp = w.find('.topo-viewport').element
    const r = fireWheel(vp, { x: 300, y: 120, dy: -120, ctrl: true })
    expect(r.defaultPrevented).toBe(true)
    await nextTick()
    const z = readStage(w)
    expect(z.s).toBeCloseTo(0.71, 5)
    expect(z.tx).toBeCloseTo(300 - ((300 - 16) / 0.568) * 0.71, 3)
    // ty 光标锚定后立即被限位收回：缩放后舞台高 284 < 480（小轴）→ 居中
    expect(z.ty).toBeCloseTo((480 - 400 * 0.71) / 2, 3)
    const before = readStage(w)
    const r2 = fireWheel(vp, { x: 300, y: 120, dy: -240 })
    expect(r2.defaultPrevented).toBe(false)
    await nextTick()
    const after = readStage(w)
    expect(after.s).toBeCloseTo(before.s, 5)
    expect(after.tx).toBeCloseTo(before.tx, 5)
    expect(after.ty).toBeCloseTo(before.ty, 5)
  })

  it('窗口 resize → 重新量容器并回到适应（panzoom 专有）', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    patchedWidth = 800
    patchedHeight = 600
    window.dispatchEvent(new Event('resize'))
    await flushPromises()
    await nextTick()
    const st = readStage(w)
    expect(st.s).toBeCloseTo(0.768, 5)
    expect(st.tx).toBeCloseTo(16, 5)
    expect(st.ty).toBeCloseTo((600 - 400 * 0.768) / 2, 5)
  })
})

describe('TopologyGraph — panZoom=true 指针平移与限位（S26-F3）', () => {
  it('空白处按住拖动 → 平移（位移超 4px 才算拖动、拖动中 is-panning、松手复位）；限位 120px；小轴居中', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const vp = w.find('.topo-viewport').element
    // 位移 ≤4px：不算拖动、不平移、无 is-panning（fit 下舞台小于视口 → 两轴居中，拖动无从位移）
    firePointer(vp, 'pointerdown', 300, 200)
    firePointer(vp, 'pointermove', 302, 202)
    firePointer(vp, 'pointerup', 302, 202)
    await flushPromises()
    expect(readStage(w).tx).toBeCloseTo(16, 5)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-panning')
    // fit 下舞台 568×227 两轴都小于视口 → 平移被居中钳住；先 ＋ 一次放大（0.71 → 舞台 710×284，
    // 宽轴超视口），此时拖动才有可平移空间：中心锚定后 tx=-55、ty 居中 98
    await one(w, 'topo-zoom-in').trigger('click')
    await nextTick()
    expect(readStage(w).tx).toBeCloseTo(-55, 3)
    // 拖动 -1000px：tx 钳到下限 120-710=-590；ty 小轴（284<480）保持居中
    firePointer(vp, 'pointerdown', 300, 200)
    for (let i = 1; i <= 10; i++) firePointer(vp, 'pointermove', 300 - i * 100, 200)
    firePointer(vp, 'pointerup', -700, 200)
    await flushPromises()
    await nextTick()
    const st = readStage(w)
    expect(st.tx).toBeCloseTo(-590, 5)
    expect(st.ty).toBeCloseTo(98, 5)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-panning')
    // 反向拖 +2000：钳到 vw-120=480
    firePointer(vp, 'pointerdown', 300, 200)
    for (let i = 1; i <= 20; i++) firePointer(vp, 'pointermove', 300 + i * 100, 200)
    firePointer(vp, 'pointerup', 2300, 200)
    await flushPromises()
    await nextTick()
    expect(readStage(w).tx).toBeCloseTo(480, 5)
  })

  it('从节点上起拖超阈值：不平移（S26-F3 手势修正，节点拖动归后续票）、松手 click 不触发 nodeClick；简单单击照常', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    // 先 ＋ 一次放大（可平移空间下）再从节点起拖：若误走平移分支 tx 必变
    await one(w, 'topo-zoom-in').trigger('click')
    await nextTick()
    const before = readStage(w).tx
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 150)
    for (let i = 1; i <= 5; i++) firePointer(nodeEl, 'pointermove', 800 + i * 20, 150 + i * 10)
    firePointer(nodeEl, 'pointerup', 900, 200)
    await flushPromises()
    await nextTick()
    expect(readStage(w).tx).toBeCloseTo(before, 5)
    expect(w.find('.topo-scroll').classes()).not.toContain('is-panning')
    // 拖动后的那次 click 不得触发节点选中
    await one(w, 'topo-node-backend-b1').trigger('click')
    expect(w.emitted('nodeClick')).toBeUndefined()
    // 没超过阈值的单击照常 emit
    firePointer(nodeEl, 'pointerdown', 800, 150)
    firePointer(nodeEl, 'pointerup', 800, 150)
    await flushPromises()
    await one(w, 'topo-node-backend-b1').trigger('click')
    expect((w.emitted('nodeClick')?.[0]?.[0] as LaidNode).eid).toBe('b1')
  })

  it('缩放后越界自动收回：光标锚定缩小到舞台小于视口 → 两轴收回居中（120px 规则）', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const vp = w.find('.topo-viewport').element
    for (let i = 0; i < 4; i++) fireWheel(vp, { x: 50, y: 50, dy: 120, ctrl: true })
    await nextTick()
    const s4 = 0.568 * 0.8 ** 4
    const st = readStage(w)
    expect(st.s).toBeCloseTo(s4, 5)
    expect(st.tx).toBeCloseTo((600 - 1000 * s4) / 2, 5)
    expect(st.ty).toBeCloseTo((480 - 400 * s4) / 2, 5)
  })

  it('LaidNode.compact → 节点带 is-compact 修饰类；缺省不带（总览零变化，S26-F3 追加 C）', () => {
    const nodes = routeNodes().map((n) => (n.key === 'backend-b1' ? { ...n, compact: true } : n))
    const w = mountGraph({ nodes })
    expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-compact')
    expect(one(w, 'topo-node-dispatch-d1').classes()).not.toContain('is-compact')
  })
})

// ══ S27-F1a：节点拖动 / 位置覆盖 / 按 key 选中 / 聚焦 / 重置布局 / 「＋」/ 右键 / 遮蔽预警 ══
// 契约：全部走可选 props，缺省（不传）DOM / class / testid / 行为与现状一字不变；
// nodeDrag 手势 = 从节点起拖、位移 >4px 进入拖动、位移 ÷ 当前总缩放、松手 emit nodeMove（舞台坐标、
// 取整）、拖动后那次 click 不选中、节点内按钮起拖不拖节点；positions 缺 key 的节点保持传入位置。
// S29-U1：resetLayout 退役 → autoLayout（图标 + 文字钮）+ autoLayoutIdle（置灰提示）
const FZ27 = { ...FZ, addNode: '新建路由', autoLayout: '自动排版', autoLayoutIdle: '当前已是自动排版' }

describe('TopologyGraph — nodeDrag 节点拖动（S27-F1a，仅 panzoom 模式）', () => {
  it('真实指针序列 down→move 超阈值→up：节点跟随（位移÷缩放、取整）、is-dragging、连线实时跟随；松手 emit nodeMove、复位、拖后 click 不选中', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend-b1').element
    // down (800,200) → move (850,230)：位移 (50,30)，÷0.568 → (88.03,52.82)，基准 (788,156) → (876,209)
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointermove', 850, 230)
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').classes(), '拖动中带 is-dragging').toContain('is-dragging')
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 876px')
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('top: 209px')
    // 连线实时跟随：d1(736,62) → b1 临时 (876,209+59=268)，dx=max(36,70)=70
    expect(one(w, 'topo-edge-d1-b1').find('path').attributes('d')).toBe('M 736 62 C 806 62, 806 268, 876 268')
    // 无关节点连线不动
    expect(one(w, 'topo-edge-client-gw').find('path').attributes('d')).toBe('M 0 0 C 0 0, 0 0, 0 0')
    firePointer(nodeEl, 'pointerup', 850, 230)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'backend-b1', x: 876, y: 209 })
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-dragging')
    // 松手后以父组件传入为准：本用例未回写 positions → 回到 laid 基准位置
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 788px')
    // 拖动后的那次 click 不触发选中
    await one(w, 'topo-node-backend-b1').trigger('click')
    expect(w.emitted('nodeClick')).toBeUndefined()
    // S27-FV-b（独立评审）：抑制只吃紧随其后的一次 —— 之后的单击恢复选中
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointerup', 800, 200)
    await flushPromises()
    await one(w, 'topo-node-backend-b1').trigger('click')
    expect((w.emitted('nodeClick')?.[0]?.[0] as LaidNode).eid).toBe('b1')
  })

  // S27-FV-b（独立评审）：中断路径收尾 —— pointercancel 与窗口失焦都不残留 is-dragging，
  // 且按最后临时位置上抛 nodeMove（与松手同一收尾路径 finalizePzGesture）
  it('pointercancel 中断拖动：不残留 is-dragging、按最后位置 emit nodeMove', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointermove', 850, 230)
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').classes(), '拖动中带 is-dragging').toContain('is-dragging')
    firePointer(nodeEl, 'pointercancel', 850, 230)
    await flushPromises()
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-dragging')
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'backend-b1', x: 876, y: 209 })
  })

  it('拖动中窗口失焦（blur）：同一收尾路径清 is-dragging 并上抛 nodeMove', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointermove', 850, 230)
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-dragging')
    window.dispatchEvent(new Event('blur'))
    await flushPromises()
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-dragging')
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'backend-b1', x: 876, y: 209 })
    // 失焦收尾后同一指针的 pointerup 不再重复 emit / 残留状态
    firePointer(nodeEl, 'pointerup', 850, 230)
    await flushPromises()
    expect(w.emitted('nodeMove')?.length).toBe(1)
  })

  it('位移未超 4px：不 emit nodeMove、节点不动，click 照常触发 nodeClick', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointermove', 802, 201)
    firePointer(nodeEl, 'pointerup', 802, 201)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')).toBeUndefined()
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 788px')
    await one(w, 'topo-node-backend-b1').trigger('click')
    expect((w.emitted('nodeClick')?.[0]?.[0] as LaidNode).eid).toBe('b1')
  })

  it('网关节点同样可拖（key=gateway）；空白处起拖仍走平移（nodeDrag 不改变平移手势）', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true })
    const gwEl = one(w, 'topo-node-gateway').element
    // gateway 夹具 x=0,y=0：位移 (50,5) ÷0.568 → (88.03,8.80) → (88,9)
    firePointer(gwEl, 'pointerdown', 10, 10)
    firePointer(gwEl, 'pointermove', 60, 15)
    firePointer(gwEl, 'pointerup', 60, 15)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'gateway', x: 88, y: 9 })
    // 空白处拖动照旧平移（fit 下小轴居中、宽轴被钳；放大后才有平移空间）
    const vp = w.find('.topo-viewport').element
    await one(w, 'topo-zoom-in').trigger('click')
    await nextTick()
    const txBefore = readStage(w).tx
    firePointer(vp, 'pointerdown', 300, 200)
    firePointer(vp, 'pointermove', 200, 200)
    firePointer(vp, 'pointerup', 200, 200)
    await flushPromises()
    await nextTick()
    expect(readStage(w).tx).not.toBeCloseTo(txBefore, 3)
    expect(w.emitted('nodeMove')?.length).toBe(1)
  })

  it('nodeDrag + 选中节点：Shift+方向键微调 10px 并 emit nodeMove（preventDefault；无 Shift / 未选中不触发）', async () => {
    const w = mountGraph({ nodes: routeNodes(), nodeDrag: true, selectedNodeKey: 'gateway' })
    const gw = one(w, 'topo-node-gateway').element
    const fire = (el: Element, key: string, shift: boolean) => {
      const ev = new KeyboardEvent('keydown', { key, shiftKey: shift, bubbles: true, cancelable: true })
      el.dispatchEvent(ev)
      return ev
    }
    const r = fire(gw, 'ArrowRight', true)
    await flushPromises()
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'gateway', x: 10, y: 0 })
    expect(r.defaultPrevented).toBe(true)
    fire(gw, 'ArrowLeft', true)
    fire(gw, 'ArrowUp', true)
    fire(gw, 'ArrowDown', true)
    await flushPromises()
    expect(w.emitted('nodeMove')?.[1]?.[0]).toEqual({ key: 'gateway', x: -10, y: 0 })
    expect(w.emitted('nodeMove')?.[2]?.[0]).toEqual({ key: 'gateway', x: 0, y: -10 })
    expect(w.emitted('nodeMove')?.[3]?.[0]).toEqual({ key: 'gateway', x: 0, y: 10 })
    // 无 Shift：不触发
    fire(gw, 'ArrowRight', false)
    await flushPromises()
    expect(w.emitted('nodeMove')?.length).toBe(4)
    // 未选中的节点：不触发
    fire(one(w, 'topo-node-backend-b1').element, 'ArrowRight', true)
    await flushPromises()
    expect(w.emitted('nodeMove')?.length).toBe(4)
    // nodeDrag 缺省（false）：Shift+方向键不触发
    const w2 = mountGraph({ nodes: routeNodes(), selectedNodeKey: 'gateway' })
    fire(one(w2, 'topo-node-gateway').element, 'ArrowRight', true)
    await flushPromises()
    expect(w2.emitted('nodeMove')).toBeUndefined()
  })

  it('缺省（nodeDrag 不传）：从节点起拖超阈值不平移不拖动（S26-F3 现状不变）', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const before = readStage(w)
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 150)
    firePointer(nodeEl, 'pointermove', 900, 250)
    firePointer(nodeEl, 'pointerup', 900, 250)
    await flushPromises()
    await nextTick()
    expect(readStage(w).tx).toBeCloseTo(before.tx, 5)
    expect(readStage(w).ty).toBeCloseTo(before.ty, 5)
    expect(w.emitted('nodeMove')).toBeUndefined()
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-dragging')
  })
})

describe('TopologyGraph — positions 位置覆盖（S27-F1a）', () => {
  it('positions 按 key 覆盖渲染位置；未覆盖节点保持 laid 位置', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, positions: { 'backend-b1': { x: 400, y: 300 } } })
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 400px')
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('top: 300px')
    expect(one(w, 'topo-node-dispatch-d1').attributes('style')).toContain('left: 568px')
  })

  it('拖动以覆盖位置为基准；松手未回写回到覆盖位置；父组件回写 positions 后停留在新位置', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true, positions: { 'backend-b1': { x: 400, y: 300 } } })
    const nodeEl = one(w, 'topo-node-backend-b1').element
    firePointer(nodeEl, 'pointerdown', 800, 200)
    firePointer(nodeEl, 'pointermove', 850, 230)
    await nextTick()
    // 临时位置 = 400+88.03 / 300+52.82 → (488,353)；连线跟随（ty = 353+118/2 = 412）
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 488px')
    expect(one(w, 'topo-edge-d1-b1').find('path').attributes('d')).toBe('M 736 62 C 772 62, 452 412, 488 412')
    firePointer(nodeEl, 'pointerup', 850, 230)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'backend-b1', x: 488, y: 353 })
    // 未回写 → 以传入 positions 为准
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 400px')
    // 父组件回写 → 停在新位置
    await w.setProps({ positions: { 'backend-b1': { x: 488, y: 353 } } })
    await nextTick()
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('left: 488px')
    expect(one(w, 'topo-node-backend-b1').attributes('style')).toContain('top: 353px')
  })
})

describe('TopologyGraph — selectedNodeKey 按 key 选中高亮（S27-F1a）', () => {
  it('selectedNodeKey 命中 → is-selected + data-selected="true"（网关 routeId=null 也能选中）', () => {
    const w = mountGraph({ nodes: routeNodes(), selectedNodeKey: 'gateway' })
    expect(one(w, 'topo-node-gateway').classes()).toContain('is-selected')
    expect(one(w, 'topo-node-gateway').attributes('data-selected')).toBe('true')
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-selected')
  })

  it('selectedNodeKey 优先于 selectedRouteId；缺省不传时行为不变（routeId 口径）', () => {
    const w = mountGraph({ nodes: routeNodes(), selectedRouteId: 'b1', selectedNodeKey: 'gateway' })
    expect(one(w, 'topo-node-gateway').classes()).toContain('is-selected')
    expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-selected')
    const w2 = mountGraph({ nodes: routeNodes(), selectedRouteId: 'b1' })
    expect(one(w2, 'topo-node-backend-b1').classes()).toContain('is-selected')
    expect(one(w2, 'topo-node-gateway').classes()).not.toContain('is-selected')
  })
})

describe('TopologyGraph — focusKey 聚焦（S27-F1a）', () => {
  it('panzoom：视野外的节点平移进视野（缩放不变）+ is-focused 约 2 秒后移除', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    await one(w, 'topo-zoom-in').trigger('click')
    await nextTick()
    const before = readStage(w)
    expect(before.s).toBeCloseTo(0.71, 5)
    vi.useFakeTimers()
    try {
      await w.setProps({ focusKey: 'backend-b1' })
      await nextTick()
      expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-focused')
      const { tx, ty, s } = readStage(w)
      expect(s).toBeCloseTo(0.71, 5)
      expect(ty).toBeCloseTo(before.ty, 5)
      // 平移后节点整体落在视口内（24px 内边距）
      const nx = 788 * s + tx
      const nr = (788 + 188) * s + tx
      expect(nx).toBeGreaterThanOrEqual(24 - 1e-6)
      expect(nr).toBeLessThanOrEqual(600 - 24 + 1e-6)
      vi.advanceTimersByTime(2100)
      await nextTick()
      expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-focused')
    } finally {
      vi.useRealTimers()
    }
  })

  it('panzoom：节点已在视野内 → 不平移，只加 is-focused', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    const before = readStage(w)
    vi.useFakeTimers()
    try {
      await w.setProps({ focusKey: 'backend-b1' })
      await nextTick()
      const after = readStage(w)
      expect(after.tx).toBeCloseTo(before.tx, 5)
      expect(after.ty).toBeCloseTo(before.ty, 5)
      expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-focused')
    } finally {
      vi.useRealTimers()
    }
  })

  it('非 panzoom（总览）：focusKey 只加 is-focused（2 秒后移除），变换不动', async () => {
    const w = mountGraph()
    const styleBefore = w.find('.topo-stage').attributes('style')
    vi.useFakeTimers()
    try {
      await w.setProps({ focusKey: 'client' })
      await nextTick()
      expect(one(w, 'topo-node-client').classes()).toContain('is-focused')
      expect(w.find('.topo-stage').attributes('style')).toBe(styleBefore)
      vi.advanceTimersByTime(2100)
      await nextTick()
      expect(one(w, 'topo-node-client').classes()).not.toContain('is-focused')
    } finally {
      vi.useRealTimers()
    }
  })

  // S27-FV-b（独立评审）钉结论：focusKey 连续两次同一 key 不重复触发（Vue watch 值未变化不跑）；
  // 父组件要重脉冲需先清空再设；换 key 正常触发。
  it('focusKey 同一 key 连续设两次：不重复触发脉冲；换 key 再触发', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400 })
    vi.useFakeTimers()
    try {
      await w.setProps({ focusKey: 'backend-b1' })
      await nextTick()
      expect(one(w, 'topo-node-backend-b1').classes()).toContain('is-focused')
      vi.advanceTimersByTime(2100)
      await nextTick()
      expect(one(w, 'topo-node-backend-b1').classes()).not.toContain('is-focused')
      await w.setProps({ focusKey: 'backend-b1' })
      await nextTick()
      expect(one(w, 'topo-node-backend-b1').classes(), '同一 key 不重复触发').not.toContain('is-focused')
      await w.setProps({ focusKey: 'dispatch-d1' })
      await nextTick()
      expect(one(w, 'topo-node-dispatch-d1').classes(), '换 key 正常触发').toContain('is-focused')
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('TopologyGraph — 工具条「自动排版」（S29-U1，取代重置布局图标钮）', () => {
  it('zoomLabels.autoLayout 有值 → topo-auto-layout 图标+文字钮（可访问名/标题来自 prop、位于缩放按钮组左侧）；点击 emit autoLayout', async () => {
    const w = mountGraph({ panZoom: true, zoomLabels: FZ27, positions: { 'backend-b1': { x: 100, y: 200 } } })
    const btn = one(w, 'topo-auto-layout')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('aria-label')).toBe('自动排版')
    expect(btn.attributes('title')).toBe('自动排版')
    expect(btn.attributes('disabled'), '有手动位置 → 可用').toBeUndefined()
    expect(btn.text(), '带文字（非纯图标）').toContain('自动排版')
    // 位置在缩放按钮组左侧：.pz-bar 内第一个按钮即自动排版
    const ids = w.findAll('.pz-bar button').map((b) => b.attributes('data-testid'))
    expect(ids[0]).toBe('topo-auto-layout')
    await btn.trigger('click')
    expect(w.emitted('autoLayout')?.length).toBe(1)
  })

  it('无手动位置（positions 空 / 未传）→ 置灰 + 可访问名/标题 = autoLayoutIdle 提示（不发请求的口径在页面层钉）', () => {
    const w = mountGraph({ panZoom: true, zoomLabels: FZ27 })
    const btn = one(w, 'topo-auto-layout')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('disabled')).toBeDefined()
    expect(btn.attributes('aria-label')).toBe('当前已是自动排版')
    expect(btn.attributes('title')).toBe('当前已是自动排版')
    const w2 = mountGraph({ panZoom: true, zoomLabels: FZ27, positions: {} })
    expect(one(w2, 'topo-auto-layout').attributes('disabled')).toBeDefined()
  })

  it('zoomLabels.autoLayout 缺省 → 不渲染按钮（无 route:edit 时页面不传，现状口径）；工具条单行 fs 契约（flex 未开 wrap + 文字钮 nowrap）', () => {
    const w = mountGraph({ panZoom: true, zoomLabels: FZ })
    expect(one(w, 'topo-auto-layout').exists()).toBe(false)
    const w2 = mountGraph()
    expect(one(w2, 'topo-auto-layout').exists()).toBe(false)
    const source = fs.readFileSync(path.resolve(__dirname, '../TopologyGraph.vue'), 'utf-8')
    expect(source, 'pz-ui 保持单行').toMatch(/\.pz-ui\s*\{[^}]*white-space:\s*nowrap/s)
    expect(source, '自动排版文字钮 nowrap').toMatch(/\.pz-auto\s*\{[^}]*white-space:\s*nowrap/s)
  })
})

describe('TopologyGraph — 选中节点「＋」（showAddButton，S27-F1a）', () => {
  it('仅选中的网关 / 分发节点显示 topo-node-add-{key}（后置与未选中不显示；可访问名 = zoomLabels.addNode）', async () => {
    const w = mountGraph({ nodes: routeNodes(), showAddButton: true, selectedNodeKey: 'gateway', zoomLabels: FZ27 })
    expect(one(w, 'topo-node-add-gateway').exists()).toBe(true)
    expect(one(w, 'topo-node-add-gateway').attributes('aria-label')).toBe('新建路由')
    expect(one(w, 'topo-node-add-dispatch-d1').exists()).toBe(false)
    await w.setProps({ selectedNodeKey: 'dispatch-d1' })
    expect(one(w, 'topo-node-add-dispatch-d1').exists()).toBe(true)
    expect(one(w, 'topo-node-add-gateway').exists()).toBe(false)
    // 后置节点选中也不显示
    await w.setProps({ selectedNodeKey: 'backend-b1' })
    expect(one(w, 'topo-node-add-backend-b1').exists()).toBe(false)
    expect(one(w, 'topo-node-add-dispatch-d1').exists()).toBe(false)
  })

  it('selectedRouteId 口径同样生效；点击「＋」emit nodeAdd 且不触发选中（nodeClick）', async () => {
    const w = mountGraph({ nodes: routeNodes(), showAddButton: true, selectedRouteId: 'd1', zoomLabels: FZ27 })
    expect(one(w, 'topo-node-add-dispatch-d1').exists()).toBe(true)
    await one(w, 'topo-node-add-dispatch-d1').trigger('click')
    const payload = w.emitted('nodeAdd')?.[0]?.[0] as LaidNode
    expect(payload.key).toBe('dispatch-d1')
    expect(payload.eid).toBe('d1')
    expect(w.emitted('nodeClick')).toBeUndefined()
  })

  it('「＋」上起拖不拖动节点（pointerdown 不进入拖动会话），click 照常 emit nodeAdd', async () => {
    const w = await mountPanzoomFitted({ canvasH: 400, nodeDrag: true, showAddButton: true, selectedNodeKey: 'gateway', zoomLabels: FZ27 })
    const btnEl = one(w, 'topo-node-add-gateway').element
    firePointer(btnEl, 'pointerdown', 30, 30)
    firePointer(btnEl, 'pointermove', 200, 200)
    firePointer(btnEl, 'pointerup', 200, 200)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')).toBeUndefined()
    expect(one(w, 'topo-node-gateway').classes()).not.toContain('is-dragging')
    expect(one(w, 'topo-node-gateway').attributes('style')).not.toContain('left: 88px')
    await one(w, 'topo-node-add-gateway').trigger('click')
    expect(w.emitted('nodeAdd')?.length).toBe(1)
    expect(w.emitted('nodeClick')).toBeUndefined()
  })

  it('showAddButton 缺省（false）：任何节点无「＋」（现状不变）', () => {
    const w = mountGraph({ nodes: routeNodes(), selectedRouteId: 'd1', zoomLabels: FZ27 })
    expect(one(w, 'topo-node-add-dispatch-d1').exists()).toBe(false)
    expect(one(w, 'topo-node-add-gateway').exists()).toBe(false)
  })

  // S27-FV-b（独立评审）：可访问名强制 —— showAddButton=true 但 zoomLabels.addNode 缺失时
  // 不渲染无名的纯图标按钮（axe button-name）
  it('showAddButton=true 但 zoomLabels.addNode 缺失：不渲染无名图标按钮', () => {
    const w = mountGraph({ nodes: routeNodes(), showAddButton: true, selectedNodeKey: 'gateway' })
    expect(one(w, 'topo-node-add-gateway').exists()).toBe(false)
  })
})

describe('TopologyGraph — 「＋」菜单锚点（nodeAdd 双参，S28-U4b）', () => {
  /** 给「＋」钮钉一个已知视口矩形（左下角 = (40,50)，20×20）——jsdom getBoundingClientRect 恒 0 */
  function pinAddRect(w: VueWrapper<any>, tid: string): void {
    const btn = one(w, tid).element as HTMLElement
    btn.getBoundingClientRect = () =>
      ({ x: 40, y: 30, left: 40, top: 30, right: 60, bottom: 50, width: 20, height: 20 } as DOMRect)
  }

  it('点「＋」上抛 nodeAdd(n, 锚点)：锚点 = 按钮左下角下方 4px 的视口坐标；不上抛 nodeClick', async () => {
    const w = mountGraph({ nodes: routeNodes(), showAddButton: true, selectedRouteId: 'd1', zoomLabels: FZ27 })
    pinAddRect(w, 'topo-node-add-dispatch-d1')
    await one(w, 'topo-node-add-dispatch-d1').trigger('click')
    const args = w.emitted('nodeAdd')?.[0] as unknown[]
    expect((args[0] as LaidNode).key).toBe('dispatch-d1')
    expect(args[1], '锚点 = 左下角 (40,50) 再往下 4px').toEqual({ x: 40, y: 54 })
    expect(w.emitted('nodeClick')).toBeUndefined()
  })

  it('聚焦「＋」后 Enter / Space 同样上抛 nodeAdd（带锚点）；不冒泡进节点键盘语义（nodeEnter / nodeSpace 不发）', async () => {
    const w = mountGraph({ nodes: routeNodes(), showAddButton: true, selectedRouteId: 'd1', zoomLabels: FZ27 })
    pinAddRect(w, 'topo-node-add-dispatch-d1')
    const btn = one(w, 'topo-node-add-dispatch-d1')
    await btn.trigger('keydown.enter')
    await btn.trigger('keydown.space')
    const calls = w.emitted('nodeAdd')
    expect(calls?.length, 'Enter 与 Space 各一次').toBe(2)
    expect((calls![0] as unknown[])[1]).toEqual({ x: 40, y: 54 })
    expect((calls![1] as unknown[])[1]).toEqual({ x: 40, y: 54 })
    expect(w.emitted('nodeEnter')).toBeUndefined()
    expect(w.emitted('nodeSpace')).toBeUndefined()
  })
})

describe('TopologyGraph — 右键 contextmenu（contextMenu，S27-F1a）', () => {
  it('contextMenu=true：节点上 contextmenu → preventDefault + emit nodeContextmenu(n, 视口坐标)', async () => {
    const w = mountGraph({ nodes: routeNodes(), contextMenu: true })
    const ev = new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: 44, clientY: 55 })
    one(w, 'topo-node-dispatch-d1').element.dispatchEvent(ev)
    await flushPromises()
    expect(ev.defaultPrevented).toBe(true)
    const args = w.emitted('nodeContextmenu')?.[0] as unknown[]
    expect((args[0] as LaidNode).key).toBe('dispatch-d1')
    expect(args[1]).toEqual({ x: 44, y: 55 })
  })

  it('contextMenu 缺省（false）：不 preventDefault、不上抛（浏览器默认菜单不受影响）', async () => {
    const w = mountGraph({ nodes: routeNodes() })
    const ev = new MouseEvent('contextmenu', { bubbles: true, cancelable: true, clientX: 1, clientY: 2 })
    one(w, 'topo-node-dispatch-d1').element.dispatchEvent(ev)
    await flushPromises()
    expect(ev.defaultPrevented).toBe(false)
    expect(w.emitted('nodeContextmenu')).toBeUndefined()
  })
})

describe('TopologyGraph — 遮蔽预警标记（S27-F1a）', () => {
  it('shadowLevel=certain → topo-shadow-{key} 红色（is-certain）、title=逐条消息；possible → is-possible', () => {
    const nodes = routeNodes().map((n) =>
      n.key === 'backend-b1'
        ? { ...n, shadowLevel: 'certain' as const, shadowMessages: ['b1 完全遮蔽 b2', '条件永远命中 b1'] }
        : n.key === 'dispatch-d1'
          ? { ...n, shadowLevel: 'possible' as const }
          : n
    )
    const w = mountGraph({ nodes })
    const m1 = one(w, 'topo-shadow-backend-b1')
    expect(m1.exists()).toBe(true)
    expect(m1.attributes('data-level')).toBe('certain')
    expect(m1.classes()).toContain('is-certain')
    expect(m1.attributes('title')).toContain('b1 完全遮蔽 b2')
    expect(m1.attributes('title')).toContain('条件永远命中 b1')
    const m2 = one(w, 'topo-shadow-dispatch-d1')
    expect(m2.attributes('data-level')).toBe('possible')
    expect(m2.classes()).toContain('is-possible')
    expect(m2.attributes('title')).toBe('')
    // 无预警节点不渲染
    expect(one(w, 'topo-shadow-backend-b2').exists()).toBe(false)
  })

  it('缺省（无 shadowLevel）：不渲染任何预警标记（现状不变）', () => {
    const w = mountGraph({ nodes: routeNodes() })
    expect(one(w, 'topo-shadow-backend-b1').exists()).toBe(false)
    expect(one(w, 'topo-shadow-dispatch-d1').exists()).toBe(false)
  })
})

// ══ S28-U2：连线标签独立顶层（R2）+ 挪位锚点渲染（R3）════════════════════
// 契约：标签 <text> 不再画在 .topo-edges（节点之前渲染会被节点盖住），改画在节点之后的
// 独立顶层 SVG（.topo-edge-labels，整层 pointer-events:none 不影响点节点 / 拖节点）；
// text 锚点 = 布局侧给的 lx/ly（渲染 y = ly − 7，与旧中点约定同源）、class topo-edge-label
// 不变、新增 data-testid="topo-edge-label-<from>-<to>"；overlap=true 的标签带 data-overlap
// 与不透明底板（卡片底色 + 细边框，3px 内边距）；完整文字 fullLabel 进 <title>；空标签不出 text。
describe('TopologyGraph — 连线标签顶层（S28-U2 R2/R3）', () => {
  it('标签画在节点之后的独立 .topo-edge-labels SVG 层（DOM 序在所有节点后）+ 整层 pointer-events:none', () => {
    const w = mountGraph({ nodes: routeNodes() })
    const layer = w.find('.topo-edge-labels')
    expect(layer.exists(), '缺 .topo-edge-labels 顶层').toBe(true)
    expect(layer.attributes('style')).toContain('pointer-events: none')
    const stageChildren = Array.from(w.find('.topo-stage').element.children)
    const lastNodeIdx = stageChildren.map((el) => el.classList.contains('topo-node')).lastIndexOf(true)
    const layerIdx = stageChildren.findIndex((el) => el.classList.contains('topo-edge-labels'))
    expect(layerIdx, '标签层必须渲染在最后一个节点之后').toBeGreaterThan(lastNodeIdx)
    // 旧 .topo-edges 层不再承载 text（节点盖标签的根源移除）
    expect(w.find('svg.topo-edges text').exists()).toBe(false)
  })

  it('text 锚点 = lx/ly（y = ly − 7）+ data-testid=topo-edge-label-<from>-<to>，class topo-edge-label 不变', () => {
    const edges = [
      le('topo-edge-client-gw'),
      { ...le('topo-edge-chain-d1', '/api/**'), lx: 552, ly: 80, lw: 44.8 },
      { ...le('topo-edge-d1-b1', '/api/user/**'), lx: 825, ly: 90, lw: 76.8 }
    ]
    const w = mountGraph({ nodes: routeNodes(), edges })
    const t1 = one(w, 'topo-edge-label-chain-d1')
    expect(t1.exists()).toBe(true)
    expect(t1.classes()).toContain('topo-edge-label')
    expect(t1.attributes('x')).toBe('552')
    expect(t1.attributes('y')).toBe('73') // ly − 7
    expect(one(w, 'topo-edge-label-d1-b1').attributes('y')).toBe('83')
    // 空标签不出 text
    expect(one(w, 'topo-edge-label-client-gw').exists()).toBe(false)
  })

  it('overlap=true → data-overlap="true" + 不透明底板 rect（lx/ly/lw 外扩 3px）；无重叠无底板无标记', () => {
    const edges = [
      { ...le('topo-edge-chain-d1', '/api/**'), lx: 552, ly: 80, lw: 44.8, overlap: true },
      { ...le('topo-edge-d1-b1', '/api/user/**'), lx: 825, ly: 90, lw: 76.8, overlap: false }
    ]
    const w = mountGraph({ nodes: routeNodes(), edges })
    expect(one(w, 'topo-edge-label-chain-d1').attributes('data-overlap')).toBe('true')
    expect(one(w, 'topo-edge-label-d1-b1').attributes('data-overlap')).toBeUndefined()
    const plate = w.find('.topo-edge-label-plate')
    expect(plate.exists(), '重叠标签应带底板').toBe(true)
    expect(plate.attributes('x')).toBe('526.6') // 552 − 44.8/2 − 3
    expect(plate.attributes('y')).toBe('59') // ly − 7 − 14 → 上缘再外扩 3
    expect(plate.attributes('width')).toBe('50.8') // 44.8 + 6
    expect(plate.attributes('height')).toBe('20') // 14 + 6
  })

  it('完整文字进 <title>（截断时 label ≠ fullLabel；未截断两者一致）', () => {
    const edges = [{ ...le('topo-edge-d1-b1', '/api/use…'), fullLabel: '/api/user/**', lx: 825, ly: 90, lw: 60 }]
    const w = mountGraph({ nodes: routeNodes(), edges })
    const t = one(w, 'topo-edge-label-d1-b1')
    expect(t.find('title').exists(), '标签应带 <title>').toBe(true)
    expect(t.find('title').text()).toBe('/api/user/**')
    expect(t.text()).toContain('/api/use…')
  })
})

// ══ S28-U3：拖节点连线跟随（连字符 id）══════════════════════════════════
// 契约：patchEdgeAt 不再从 key 正则反拆两端（贪婪匹配把 topo-edge--100--104 拆成
// from='-100-' / to='104'，两端都对不上被拖节点 → 开发库负数 id 拖动连线纹丝不动）；
// LaidEdge 带显式 from/to；拖动中与静止共用同一套 连线 + 标签 算法；拖动中被拖节点按
// 临时位置当障碍参与标签避让；非被拖节点的连线保持原引用；松手回到静止布局。
const gw = { zoomIn: '放大', zoomOut: '缩小', zoomFit: '适应', hint: 'hint' }

/** 连字符 id 夹具：gw(20,20) → 分发 -100(348,20, 168×52) → 后置 -104(609,20, 188×52)；canvasW=1136 → fit 恰 0.5 */
function dashedNodes(): LaidNode[] {
  return [
    ln({ key: 'gateway', eid: 'gw', kind: 'gateway', name: '网关集群', x: 20, y: 20, w: 148, h: 40 }),
    ln({ key: 'dispatch--100', eid: '-100', kind: 'dispatch', name: 'api_gateway', typeLabel: '分发', icon: 'ri-git-merge-line', meta: '/api/**', routeId: '-100', x: 348, y: 20, w: 168, h: 52, compact: true }),
    ln({ key: 'backend--104', eid: '-104', kind: 'backend', name: 'order_service', typeLabel: '后置', icon: 'ri-git-branch-line', meta: '/api/order/**', routeId: '-104', x: 609, y: 20, w: 188, h: 52, compact: true })
  ]
}
function dashedEdges(): LaidEdge[] {
  return [
    { ...le('topo-edge-gw--100'), from: 'gw', to: '-100', d: 'M 168 40 C 258 40, 258 46, 348 46' },
    { ...le('topo-edge--100--104', '/api/order/**'), from: '-100', to: '-104', d: 'M 516 46 C 562.5 46, 562.5 46, 609 46', lx: 562.5, ly: 46, lw: 83.2 }
  ]
}

/** 合成期挂载 → 600×480 容器 → 连字符 id 拓扑到达 → fit 0.5（(600−32)/1136） */
async function mountDashedFitted(opts: MountOpts = {}): Promise<VueWrapper<any>> {
  patchedWidth = 600
  patchedHeight = 480
  const w = mountGraph({ canvasW: 1136, canvasH: 400, ...opts, panZoom: true, zoomLabels: opts.zoomLabels ?? gw, attach: true })
  await flushPromises()
  await w.setProps({ nodes: dashedNodes(), edges: dashedEdges() })
  await flushPromises()
  await nextTick()
  return w
}

describe('TopologyGraph — 拖动连线跟随（S28-U3，连字符 id）', () => {
  it('拖 -104：以它为端点的连线 d 端点落在临时位置、标签锚点随同一 t 跟随；无关节点连线不动；松手回到静止布局', async () => {
    const w = await mountDashedFitted({ nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend--104').element
    // down (700,46) → move (750,76)：位移 (50,30) ÷0.5 → 舞台 (100,60) → 临时位置 (709,80)
    firePointer(nodeEl, 'pointerdown', 700, 46)
    firePointer(nodeEl, 'pointermove', 750, 76)
    await nextTick()
    expect(one(w, 'topo-node-backend--104').attributes('style')).toContain('left: 709px')
    // 连线终点 = 临时位置左缘中点 (709, 80+52/2=106)，控制点水平外推 dx=96.5
    expect(one(w, 'topo-edge--100--104').find('path').attributes('d')).toBe('M 516 46 C 612.5 46, 612.5 106, 709 106')
    // 标签锚点随同一 t（0.5）落在 (612.5,76) → text y = 69
    const lbl = one(w, 'topo-edge-label--100--104')
    expect(lbl.attributes('x')).toBe('612.5')
    expect(lbl.attributes('y')).toBe('69')
    // 以被拖节点为端点的连线重算了；无关节点的连线原样
    expect(one(w, 'topo-edge-gw--100').find('path').attributes('d')).toBe('M 168 40 C 258 40, 258 46, 348 46')
    // 松手：nodeMove 上抛后未回写 → 回到 laid 位置与静止几何（与拖前逐字符一致）
    firePointer(nodeEl, 'pointerup', 750, 76)
    await flushPromises()
    await nextTick()
    expect(w.emitted('nodeMove')?.[0]?.[0]).toEqual({ key: 'backend--104', x: 709, y: 80 })
    expect(one(w, 'topo-node-backend--104').attributes('style')).toContain('left: 609px')
    expect(one(w, 'topo-edge--100--104').find('path').attributes('d')).toBe('M 516 46 C 562.5 46, 562.5 46, 609 46')
    expect(one(w, 'topo-edge-label--100--104').attributes('x')).toBe('562.5')
  })

  it('拖 -104 盖住标签锚点：拖动中按临时位置重新判定 → 挪不开标 overlap + 底板；松手恢复无底板', async () => {
    const w = await mountDashedFitted({ nodeDrag: true })
    const nodeEl = one(w, 'topo-node-backend--104').element
    // down (700,46) → move (675.5,46)：位移 −24.5 ÷0.5 → 舞台 −49 → 临时位置 (560,20)，盖住标签锚点带
    firePointer(nodeEl, 'pointerdown', 700, 46)
    firePointer(nodeEl, 'pointermove', 675.5, 46)
    await nextTick()
    expect(one(w, 'topo-node-backend--104').attributes('style')).toContain('left: 560px')
    // 全程 t ∈ [0.15,0.85] 都被 -100 或临时 -104 压住 → overlap=true、锚点回落中点 (538,46)
    const lbl = one(w, 'topo-edge-label--100--104')
    expect(lbl.attributes('data-overlap'), '拖动中重新判定重叠').toBe('true')
    expect(lbl.attributes('x')).toBe('538')
    expect(w.find('.topo-edge-label-plate').exists(), '拖动中出底板').toBe(true)
    // 松手：回写前以 laid 位置为准 → 恢复无重叠、无底板
    firePointer(nodeEl, 'pointerup', 675.5, 46)
    await flushPromises()
    await nextTick()
    expect(one(w, 'topo-edge-label--100--104').attributes('data-overlap')).toBeUndefined()
    expect(w.find('.topo-edge-label-plate').exists()).toBe(false)
  })
})
