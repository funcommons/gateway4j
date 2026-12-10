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
}

function mountGraph(opts: MountOpts = {}): VueWrapper<any> {
  return mount(TopologyGraph, {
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
      lifecycleText: opts.lifecycleText
    },
    global: { plugins: [i18n] }
  })
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

// jsdom clientWidth 恒 0：按 Overview.fit-draft.test.ts 同款补丁量宽（fit 度量通道）
let patchedWidth: number | null = null
beforeEach(() => {
  patchedWidth = null
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', {
    configurable: true,
    get() { return patchedWidth ?? 0 }
  })
})
afterEach(() => {
  // @ts-expect-error 测试夹具清理（clientWidth 是本文件在原型上定义的 own property）
  delete HTMLElement.prototype.clientWidth
})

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
