/**
 * S26-F2-T：新页「路由拓扑」/v2/routes/topology 契约测试。
 *
 * 页面 = 总览拓扑的「无指标」变体：拓扑与路由清单两份都成功才画图，任一失败 → 错误条 + 重试；
 * 去掉 KPI 四卡 / 节点 QPS·P95 / 上游健康点与延迟 / 待处理 / 实时事件 / 上游健康 / 数据来源徽章，
 * 不调用 traffic-summary 与审计接口；保留地图本体（client→gateway→chain→路由）、连线标签（配置 path）、
 * 路由段插件 chips、缩放适配；新增生命周期角标（show-lifecycle，文案复用 v2.routes.status*）。
 *
 * 交互（S25-F2b 编排随迁）：单击路由节点 → 选中 + RoutePluginPanel 侧栏（再点另一节点切换）；
 * 空格 = 单击；双击 / Enter → /v2/routes/{id}/detail；链节点单击 / Enter → /v2/plugins/chain；
 * 侧栏关闭（rpp-close / 面板内 Esc）→ 清选中 + 焦点回来源节点；面板 changed → 重拉拓扑与路由清单；
 * open-chain → /v2/plugins/chain?scope=route&route={id} 深链；≤1100px 单列选中后侧栏滚入视野。
 *
 * testid 契约（页面前缀 rt-；地图与侧栏内部复用既有 topo-node-* / rpp-*）：
 * rt-root（页面根）/ rt-canvas（画布卡）/ rt-error + rt-error-retry（错误条与重试钮）/ rt-side（侧栏容器）
 *
 * RoutePluginPanel 以 stub 替身注入（本页只测选中态编排；面板自身契约见其组件测试）。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { nextTick } from 'vue'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  getTopology: vi.fn(),
  listRoutes: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  listAuditLogs: vi.fn()
}))

vi.mock('@/api/misc', () => ({
  getTopology: mocks.getTopology,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary
}))
// S26-F2：面板替身 —— 只复刻 props/emits 接线（Esc / 关闭钮 / changed / openChain / 切换路由）
vi.mock('@/views-v2/plugins/components/RoutePluginPanel.vue', () => ({
  default: {
    name: 'RoutePluginPanelStub',
    props: { routeId: { type: String, required: true }, testidPrefix: { type: String, default: 'rpp' } },
    emits: ['update:routeId', 'close', 'changed', 'openChain'],
    template: `
      <div data-testid="rpp-panel" @keydown.esc="$emit('close')">
        <span data-testid="rpp-route-id">{{ routeId }}</span>
        <button data-testid="rpp-close" @click="$emit('close')">close</button>
        <button data-testid="rpp-emit-changed" @click="$emit('changed')">changed</button>
        <button data-testid="rpp-emit-open-chain" @click="$emit('openChain', '7001')">chain</button>
        <button data-testid="rpp-emit-switch" @click="$emit('update:routeId', 'b2')">switch</button>
      </div>
    `
  }
}))

import Topology from '@/views-v2/routes/Topology.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

/** 拓扑：d1 分发（已发布）+ b1 草稿 / b2 已下线 / b3 变更中 / dr1 无 route_status（旧后端缺省） */
function defaultTopology() {
  return {
    nodes: [
      { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY', route_status: 'PUBLISHED', route_plugins: ['日志插件'] },
      { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY', route_status: 'DRAFT' },
      { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'ERROR', route_status: 'OFFLINE' },
      { id: 'b3', name: 'product_service', type: 'BACKEND', status: 'HEALTHY', route_status: 'CHANGING' },
      { id: 'dr1', name: 'legacy_service', type: 'BACKEND', status: 'HEALTHY' }
    ],
    edges: [
      { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' },
      { source_id: 'd1', target_id: 'b2', condition: 'PATH CONTAINS /api/order' }
    ],
    global_chain: ['安全插件', '限流插件'],
    plugins_degraded: false
  }
}

/** 路由清单树（listRoutes）：匹配 path 的唯一来源（不来自流量） */
function defaultRoutes() {
  return [
    {
      id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED',
      children: [
        { id: 'b1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', status: 'DRAFT', children: [] },
        { id: 'b2', route_name: 'order_service', route_type: 'BACKEND', path: '/api/order/**', status: 'OFFLINE', children: [] }
      ]
    },
    { id: 'b3', route_name: 'product_service', route_type: 'BACKEND', path: '/api/product/**', status: 'CHANGING', children: [] }
  ]
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/topology', name: 'V2RouteTopology', component: Topology as any },
      { path: '/v2/routes/:id/detail', name: 'V2RouteDetail', component: { template: '<div />' } },
      { path: '/v2/plugins/chain', name: 'V2PluginChain', component: { template: '<div />' } }
    ]
  })
  await router.push('/v2/routes/topology')
  await router.isReady()
  // attachTo：焦点回送走 document.querySelector（页面真实路径），jsdom 下必须真挂 document
  const wrapper = mount(Topology, { attachTo: document.body, global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}

/** attachTo 挂载的 wrapper 统一卸载，防 DOM 泄漏串扰（CommandPalette.test.ts 先例） */
const wrappers: Array<ReturnType<typeof mount>> = []
afterEach(() => {
  for (const w of wrappers) w.unmount()
  wrappers.length = 0
})

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)
const node = (w: ReturnType<typeof mount>, key: string) => w.find(`[data-testid="topo-node-${key}"]`)
const nodesAll = (w: ReturnType<typeof mount>) => w.findAll('[data-testid^="topo-node-"]')

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listRoutes.mockReset().mockResolvedValue(defaultRoutes())
  mocks.fetchTrafficSummary.mockReset()
  mocks.listAuditLogs.mockReset()
})

// ── i18n key 双语存在（铁律 6）──────────────────────────────────────────
const KEYS = [
  'v2.nav.routeTopology', 'v2.page.routeTopology', 'v2.routeTopology.title', 'v2.routeTopology.hint', 'v2.routeTopology.loadFailed',
  // S26-F3：缩放工具条与右栏占位态文案
  'v2.routeTopology.zoomIn', 'v2.routeTopology.zoomOut', 'v2.routeTopology.zoomFit', 'v2.routeTopology.zoomHint', 'v2.routeTopology.sidePlaceholder'
]

describe('v2 route topology — i18n key 双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('v2 route topology — 无指标画图（节点数 + 不出现指标 / 健康 DOM + 不调流量审计接口）', () => {
  // S26-F3 追加 B：gateway 起点模式 → 固定合成只剩网关 1 个，计数 = 接口节点数 + 1
  it('节点数 = 接口节点数 5 + 固定合成 1（网关）= 6；卡片标题与副标题来自 v2.routeTopology.*', async () => {
    const { wrapper } = await factory()
    expect(nodesAll(wrapper).length).toBe(6)
    expect(wrapper.find('[data-testid="topo-node-gateway"]').exists()).toBe(true)
    expect(one(wrapper, 'rt-canvas').text()).toContain(t('v2.routeTopology.title'))
    expect(one(wrapper, 'rt-canvas').text()).toContain(t('v2.routeTopology.hint'))
  })

  it('不出现任何指标 / 健康 DOM：kpi-requests / topo-qps / topo-p95 / topo-up-* / pending-card / events-card / upstream-card / 来源徽章', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'kpi-requests').exists()).toBe(false)
    expect(one(wrapper, 'kpi-qps').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="kpi-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-qps"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-p95"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="topo-up-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="topo-dot"]').exists()).toBe(false)
    expect(one(wrapper, 'pending-card').exists()).toBe(false)
    expect(one(wrapper, 'events-card').exists()).toBe(false)
    expect(one(wrapper, 'upstream-card').exists()).toBe(false)
    expect(one(wrapper, 'overview-source-hint').exists()).toBe(false)
  })

  it('不调用 traffic-summary 与审计接口（fetchTrafficSummary / listAuditLogs 零调用）', async () => {
    await factory()
    expect(mocks.fetchTrafficSummary).not.toHaveBeenCalled()
    expect(mocks.listAuditLogs).not.toHaveBeenCalled()
  })

  it('源码契约（fs）：页面不引用流量 / 审计 / 指标源徽章，接线 show-lifecycle + pan-zoom + gateway 起点 + 配置模式 routeInfo；S26-F3 起不再用 refit-key（固定两列，选中不重适应）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../Topology.vue'), 'utf-8')
    expect(source).not.toContain('fetchTrafficSummary')
    expect(source).not.toContain('listAuditLogs')
    expect(source).not.toContain('MetricSourceBadge')
    expect(source).toContain('show-lifecycle')
    expect(source).toContain('pan-zoom')
    expect(source).toContain("origin: 'gateway'")
    expect(source).toContain('compact: true')
    expect(source).not.toContain('refit-key')
    // S26-FV3：is-full 下收掉 FcSection 自带底部 padding，卡片底边只留外壳 16px（高度用满收口）
    expect(source).toContain('padding-bottom: 0')
    expect(source).toContain('routeInfo')
  })

  // S26-F3 追加 B：只去掉「客户端」与「插件链」两个固定节点，起点 = 网关集群
  it('无 client / chain-global 节点（S26-F3 追加 B）；节点 path 仍来自 listRoutes（配置）：d1=/api/**、b1=/api/user/**；无配置的 dr1 用占位 —', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid="topo-node-client"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-node-chain-global"]').exists()).toBe(false)
    expect(node(wrapper, 'dispatch-d1').text()).toContain('/api/**')
    expect(node(wrapper, 'backend-b1').text()).toContain('/api/user/**')
    expect(node(wrapper, 'backend-dr1').text()).toContain(t('v2.routes.placeholder'))
  })

  it('生命周期角标（show-lifecycle）：草稿 / 已下线 / 变更中出 topo-status-tag，已发布与缺省不出；草稿与已下线降饱和（is-draft，grayscale 滤镜承担）', async () => {
    const { wrapper } = await factory()
    const tags = wrapper.findAll('[data-testid="topo-status-tag"]')
    expect(tags.length).toBe(3)
    expect(tags.map((x) => x.attributes('data-state'))).toEqual(['DRAFT', 'OFFLINE', 'CHANGING'])
    expect(tags[0].text()).toBe(t('v2.routes.statusDraft'))
    expect(tags[1].text()).toBe(t('v2.routes.statusOffline'))
    expect(tags[2].text()).toBe(t('v2.routes.statusChanging'))
    // 降饱和 = is-draft 类（isDraftDim：draft 或 showLifecycle 下的 OFFLINE；类名沿既有契约）
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-draft')
    expect(node(wrapper, 'backend-b2').classes()).toContain('is-draft')
    expect(node(wrapper, 'backend-b3').classes()).not.toContain('is-draft')
    expect(node(wrapper, 'dispatch-d1').classes()).not.toContain('is-draft')
    // 现状草稿角标被生命周期角标取代（showLifecycle=true 不出 topo-draft-tag）
    expect(wrapper.find('[data-testid="topo-draft-tag"]').exists()).toBe(false)
  })
})

describe('v2 route topology — 选中态与侧栏编排（S25-F2b 交互随迁）', () => {
  it('单击路由节点 → data-selected + is-selected + rpp-panel 打开（routeId 透传）；再点另一节点切换', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-selected')
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rpp-route-id').text()).toBe('b1')
    // 再点另一节点：选中切换，面板跟随
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'dispatch-d1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
    expect(one(wrapper, 'rpp-route-id').text()).toBe('d1')
  })

  it('路由节点空格 = 单击语义（选中开侧栏，不导航）', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('keydown.space')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  // S26-F3 追加 B：链节点不复存在（页面不再显示共享段泳道入口），双击 / Enter 只剩路由详情导航
  it('双击 / Enter → /v2/routes/{id}/detail', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('dblclick')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/b1/detail')
    await router.push('/v2/routes/topology')
    await flushPromises()
    await node(wrapper, 'dispatch-d1').trigger('keydown.enter')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/d1/detail')
  })

  // S26-F3 追加 A：网关节点不可选中（组件照常上抛 nodeClick，页面层忽略；S26-F4 共享段面板预留）
  it('网关集群节点单击无反应：不选中、不出面板、占位态保持', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'gateway').attributes('data-selected')).toBeUndefined()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    await node(wrapper, 'gateway').trigger('keydown.space')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
  })

  it('关闭（rpp-close）/ 面板内 Esc → 清选中并焦点回来源节点', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
    // Esc 路径：重开 → 面板根 keydown.esc → 同样清选中回焦点
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-panel').trigger('keydown.esc')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })

  it('面板 changed → 拓扑与路由清单各重拉一次；面板内切换路由（update:routeId）→ 画布选中跟随', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
    // 面板内切换路由：v-model:routeId 回写 → 选中态跟随
    await one(wrapper, 'rpp-emit-switch').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b2').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
  })

  it('面板 open-chain → 链页深链 /v2/plugins/chain?scope=route&route={id}', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-open-chain').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/v2/plugins/chain?scope=route&route=7001')
  })

  // S26-FV（A2.4 真浏览器核验发现）：≤1100px 单列时选中后侧栏滚入视野；面板五源并发取数
  // 异步撑高侧栏 → nextTick 一次『nearest』量的是骨架高度（不动），面板长高后必须补滚，
  // 否则侧栏大半仍落在折叠线下（真实浏览器 1000×800 实测 top=553 不动，总览同为场景 top=253）
  it('S26-FV：≤1100px 选中后侧栏滚入视野（nearest），面板异步撑高后补滚（ResizeObserver 期间）', async () => {
    const seen: unknown[] = []
    // jsdom 不实现 scrollIntoView：缺省先补 no-op 再 spy（finally 里若为本例补的则撤掉）
    const proto = HTMLElement.prototype as unknown as { scrollIntoView?: () => void }
    const added = !proto.scrollIntoView
    if (added) proto.scrollIntoView = () => {}
    const scrollSpy = vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (this: HTMLElement, arg: unknown) {
      if (this.getAttribute('data-testid') === 'rt-side') seen.push(arg)
    })
    const created: Array<{ cb: (entries: unknown[]) => void }> = []
    class RoStub {
      cb: (entries: unknown[]) => void
      constructor(cb: (entries: unknown[]) => void) { this.cb = cb; created.push(this) }
      observe(): void {}
      unobserve(): void {}
      disconnect(): void {}
    }
    ;(window as unknown as { ResizeObserver?: unknown }).ResizeObserver = RoStub as unknown as typeof ResizeObserver
    const realMatchMedia = window.matchMedia
    vi.spyOn(window, 'matchMedia').mockImplementation(((q: string) => ({
      matches: q === '(max-width: 1100px)', media: q, onchange: null,
      addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false
    })) as unknown as typeof window.matchMedia)
    try {
      const { wrapper } = await factory()
      await node(wrapper, 'backend-b1').trigger('click')
      await flushPromises()
      // 既有机制：选中即对 rt-side 滚一次（block: nearest，与总览 .ov-side 同款）
      expect(seen.length).toBeGreaterThanOrEqual(1)
      expect(seen[0]).toMatchObject({ block: 'nearest' })
      // 新增：面板异步撑高 → 观察器重滚（真实路径 = 面板取数回来把 rt-side 撑出折叠线）
      expect(created.length, '选中后应挂一个面板撑高观察器（窄视口限定）').toBe(1)
      created[0].cb([])
      expect(seen.length).toBeGreaterThanOrEqual(2)
      expect(seen[seen.length - 1]).toMatchObject({ block: 'nearest' })
    } finally {
      scrollSpy.mockRestore()
      if (added) delete proto.scrollIntoView
      vi.mocked(window.matchMedia).mockRestore()
      if (realMatchMedia) window.matchMedia = realMatchMedia
      delete (window as unknown as { ResizeObserver?: unknown }).ResizeObserver
    }
  })
})

describe('v2 route topology — 加载失败态（两份都成功才画图，任一失败 → 错误条 + 重试）', () => {
  it('拓扑失败 → rt-error 错误条 + rt-error-retry 重试钮；地图不渲染；重试成功后恢复', async () => {
    mocks.getTopology.mockRejectedValue(new Error('topo down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(one(wrapper, 'rt-error').text()).toContain(t('v2.routeTopology.loadFailed'))
    expect(one(wrapper, 'rt-error-retry').exists()).toBe(true)
    expect(nodesAll(wrapper).length).toBe(0)
    mocks.getTopology.mockResolvedValue(defaultTopology())
    await one(wrapper, 'rt-error-retry').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(false)
    // S26-F3 追加 B：gateway 起点模式 → 恢复后节点数 = 接口 5 + 固定 1（原 8 = 5 + 3）
    expect(nodesAll(wrapper).length).toBe(6)
  })

  it('路由清单失败（拓扑成功）→ 同样出错误条且不画图（两份都成功才画图）', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('routes down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(nodesAll(wrapper).length).toBe(0)
  })

  // S26-FV（A2.2）：失败后不得残留上一次成功时的半截地图与选中态 —— 路由被删 /
  // 选中路由不在新拓扑里时右栏回到占位态（S26-F3 追加 A：右栏固定两列常驻，无 data-selected 残留）
  it('S26-FV：重拉后选中路由不在新拓扑（路由被删）→ 右栏回占位态、选中清空、地图仍在', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    // changed → 重拉：新拓扑里 b1 已删（路由被删），拓扑整体仍成功
    const topo = defaultTopology()
    topo.nodes = topo.nodes.filter((n) => n.id !== 'b1')
    topo.edges = topo.edges.filter((e) => e.target_id !== 'b1' && e.source_id !== 'b1')
    mocks.getTopology.mockResolvedValue(topo)
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(false)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(node(wrapper, 'backend-b1').exists()).toBe(false)
    expect(node(wrapper, 'dispatch-d1').exists()).toBe(true)
  })

  it('S26-FV：重拉失败（拓扑由成功转失败）→ 错误条 + 选中态不残留（右栏回占位态）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    mocks.getTopology.mockRejectedValue(new Error('topo down again'))
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
  })

  // S26-F3 追加 A：地图容器不再随选中变化 → 选中 / 切换 / 取消都不改变地图变换（真浏览器缩放不变核验归 FV）
  it('选中 / 切换 / 取消不改变地图变换（不再 refit）', async () => {
    const { wrapper } = await factory()
    const stageStyle = () => wrapper.find('.topo-stage').attributes('style') ?? ''
    const s0 = stageStyle()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
  })
})

// ══ S26-F3：放大缩小与平移 + 右栏固定面板 + 高度用满 ══════════════════════════
describe('v2 route topology — S26-F3 缩放工具条（pan-zoom）', () => {
  it('工具条渲染：testid 齐、百分比初始 100%（jsdom 量不到容器不 fit）、文案与可访问名来自 i18n', async () => {
    const { wrapper } = await factory()
    for (const tid of ['topo-zoom-toolbar', 'topo-zoom-hint', 'topo-zoom-level', 'topo-zoom-in', 'topo-zoom-out', 'topo-zoom-fit']) {
      expect(one(wrapper, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    expect(one(wrapper, 'topo-zoom-level').text()).toBe('100%')
    expect(one(wrapper, 'topo-zoom-hint').text()).toBe(t('v2.routeTopology.zoomHint'))
    expect(one(wrapper, 'topo-zoom-in').attributes('aria-label')).toBe(t('v2.routeTopology.zoomIn'))
    expect(one(wrapper, 'topo-zoom-out').attributes('aria-label')).toBe(t('v2.routeTopology.zoomOut'))
    expect(one(wrapper, 'topo-zoom-fit').attributes('aria-label')).toBe(t('v2.routeTopology.zoomFit'))
  })

  it('总览页不开 pan-zoom（fs）：Overview 源码无 pan-zoom / topo-zoom（零变化由其既有用例另钉）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../../overview/Overview.vue'), 'utf-8')
    expect(source).not.toContain('pan-zoom')
    expect(source).not.toContain('topo-zoom')
  })
})

describe('v2 route topology — S26-F3 右栏固定面板（桌面常驻两列）', () => {
  it('未选中 → rt-side-placeholder 占位态；选中 → 面板替换占位；关闭 → 占位回、焦点回来源节点', async () => {
    const { wrapper } = await factory()
    const ph = one(wrapper, 'rt-side-placeholder')
    expect(ph.exists()).toBe(true)
    expect(ph.text()).toContain(t('v2.routeTopology.sidePlaceholder'))
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(false)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })
})

describe('v2 route topology — S26-F3 高度用满（追加 ②）', () => {
  it('桌面（>1100px）：根 is-full + 内联高度 = innerHeight - 根顶偏移 - 外壳下内边距（实测不写死魔数）；resize 重量', async () => {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      return { top: 120, bottom: 0, left: 0, right: 0, width: 0, height: 0, x: 0, y: 0, toJSON: () => ({}) } as DOMRect
    })
    const realInner = window.innerHeight
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 800 })
    try {
      const { wrapper } = await factory()
      const root = one(wrapper, 'rt-root')
      expect(root.classes()).toContain('is-full')
      // 800 - 120（根顶实测偏移）- 0（jsdom 无 .v2-page 外壳 → 下内边距 0）
      expect(root.attributes('style')).toContain('height: 680px')
      Object.defineProperty(window, 'innerHeight', { configurable: true, value: 900 })
      window.dispatchEvent(new Event('resize'))
      await flushPromises()
      await nextTick()
      expect(root.attributes('style')).toContain('height: 780px')
    } finally {
      vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockRestore()
      Object.defineProperty(window, 'innerHeight', { configurable: true, value: realInner })
    }
  })

  it('窄屏（≤1100px）保持自然流：无 is-full、无内联高度；占位态容器仍在（面板排在地图下方）', async () => {
    const realMatchMedia = window.matchMedia
    vi.spyOn(window, 'matchMedia').mockImplementation(((q: string) => ({
      matches: q === '(max-width: 1100px)', media: q, onchange: null,
      addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false
    })) as unknown as typeof window.matchMedia)
    try {
      const { wrapper } = await factory()
      const root = one(wrapper, 'rt-root')
      expect(root.classes()).not.toContain('is-full')
      expect(root.attributes('style')).toBeUndefined()
      expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    } finally {
      vi.mocked(window.matchMedia).mockRestore()
      if (realMatchMedia) window.matchMedia = realMatchMedia
    }
  })
})
