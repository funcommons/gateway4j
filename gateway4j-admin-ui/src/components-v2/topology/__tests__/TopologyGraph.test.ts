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
import { describe, it, expect, beforeEach, afterEach } from 'vitest'
import { nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import type { LaidNode, LaidEdge } from '@/components-v2/topology/useTopologyLayout'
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
const le = (key: string, label = ''): LaidEdge => ({ key, d: 'M 0 0 C 0 0, 0 0, 0 0', mx: 0, my: 0, label })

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
  zoomLabels?: { zoomIn: string; zoomOut: string; zoomFit: string; hint: string }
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
      zoomLabels: opts.zoomLabels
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
    expect(one(w, 'topo-edge-d1-b1').text()).toContain('/api/user/**')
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
