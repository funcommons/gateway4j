/**
 * S25-F2b T（写测试，先红为预期）：拓扑总览单击路由节点 → 侧栏管理该路由的路由段插件
 * （原地侧栏，不离开地图；票据 = 用户反馈「拓扑总览也要可以管理路由级插件」+ 已批准示意）。
 *
 * ── 既有裁决的边界（C 步不许破坏）────────────────────────────────────────
 * - 双击 / Enter → /v2/routes/{id}/detail 不变（OPT-1 双击裁决，Overview.drilldown.test.ts 钉死）
 * - 路由节点单击从「无反应」变为「选中 + 打开侧栏」——这是本票有意的行为变化
 *   （当初 OPT-1 裁决「单击留给未来选中态」，本票兑现该空位）；单击仍然【不导航】
 * - 链节点单击仍 → /v2/plugins/chain（S14-U2 既有行为）
 * - aria-label 保持既有文案（P3-c viewDetail 命名插值，Overview.drilldown-aria.test.ts 钉死）；
 *   节点新增 title 提示（nodeHint：「单击管理插件 · 双击查看详情」）——title 是独立属性，
 *   可访问名不受影响
 * - 节点几何（left/top/width/height 内联样式）不得因选中态改变——被 Overview.test.ts
 *   ④height 断言与 ①列坐标断言钉着；选中态只走 box-shadow / outline（不占布局）
 * - 侧栏 = .ov-side 最前面插入 RoutePluginPanel（v-if 有选中路由）：三张原有卡片不删只是下移
 * - 选中态按 routeId 存（不依赖节点对象），loadTopology() 重拉后仍保持选中
 *
 * ── RED 口径 ─────────────────────────────────────────────────────────────
 * 拓扑节点 DOM 与既有交互均已存在；失败点只能是「行为未接」：单击路由节点后无 rpp-panel、
 * 无 data-selected、getTopology 未被再次调用、open-chain 未带参跳转等；i18n key
 * v2.overview.nodeHint 缺失（本文件顺带钉双语存在）。不得出现 import/语法级失败。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n, type I18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  fetchTrafficSummary: vi.fn(),
  getTopology: vi.fn(),
  listAuditLogs: vi.fn(),
  listGlobalChain: vi.fn(),
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  createPlugin: vi.fn(),
  listRoutes: vi.fn(),
  listBindings: vi.fn(),
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  updateBinding: vi.fn(),
  sortRoutePlugins: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary
}))
vi.mock('@/api/misc', () => ({
  getTopology: mocks.getTopology,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/api/plugins', () => ({
  listGlobalChain: mocks.listGlobalChain,
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalChain: vi.fn(),
  placeGlobal: vi.fn(),
  updateGlobalPlacement: vi.fn(),
  removeGlobalPlacement: vi.fn(),
  createPlugin: mocks.createPlugin,
  getRuntimeStatus: vi.fn(),
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  getBuiltinSchema: vi.fn()
}))
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  listBindings: mocks.listBindings,
  bindPlugin: mocks.bindPlugin,
  unbindPlugin: mocks.unbindPlugin,
  updateBinding: mocks.updateBinding,
  sortRoutePlugins: mocks.sortRoutePlugins
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Overview from '@/views-v2/overview/Overview.vue'

const i18nBase = { legacy: false as const, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } }
type TestI18n = I18n<typeof i18nBase['messages'], Record<string, unknown>, Record<string, unknown>, string, false>
function createTestI18n(): TestI18n {
  return createI18n(i18nBase)
}

// dig: 按点路径取 locale 值（Overview.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}

const stub = { template: '<div />' }

/** 侧栏面板的最小数据面（面板自身取数；本文件只钉 Overview 侧的接线，给最小可解析返回） */
function minimalPanelData() {
  mocks.listRoutes.mockResolvedValue([
    { id: 'b1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', status: 'PUBLISHED', sort_order: 1, config_version: '1', created_at: 1, updated_at: 1, plugins: [], children: [] }
  ])
  mocks.listGlobalChain.mockResolvedValue({ chain: [] })
  mocks.listPlugins.mockResolvedValue({ records: [], total: 0, size: 200, current: 1, pages: 1 })
  mocks.listBuiltinTypes.mockResolvedValue([])
  mocks.listBindings.mockResolvedValue([])
}

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 312000, qps: 118, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 300000, c4xx: 9000, c5xx: 3000 },
    upstream: null, source: 'prometheus', quantile_fallback: false, ...over
  }
}

/** 2 路由缩量拓扑：d1 分发 + b1/b2 后置（drilldown.test.ts 同构缩量） */
function defaultTraffic() {
  return [
    makeTraffic('d1', { route_name: 'api_gateway', path: '/api/**', hits_24h: 1200000, qps: 221, p95_latency_ms: null }),
    makeTraffic('b1', { route_name: 'user_service', path: '/api/user/**' }),
    makeTraffic('b2', { route_name: 'order_service', path: '/api/order/**' })
  ]
}

function defaultTopology() {
  return {
    nodes: [
      { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'HEALTHY' }
    ],
    edges: [
      { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' }
    ]
  }
}

function defaultAuditPage() {
  return { records: [], total: 0, size: 5, current: 1, pages: 1 }
}

async function factory(attach = false) {
  minimalPanelData()
  const i18n = createTestI18n()
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/overview', component: Overview as any },
      { path: '/v2/routes/:id/detail', name: 'V2RouteDetail', component: stub },
      { path: '/v2/plugins/chain', component: stub }
    ]
  })
  await router.push('/v2/overview')
  await router.isReady()
  const pushSpy = vi.spyOn(router, 'push')
  // attach：VTU 默认离树挂载，jsdom 对离树元素 focus() 不生效——焦点断言用例须挂进 document
  const wrapper = mount(Overview, { global: { plugins: [ElementPlus, createPinia(), i18n, router] }, attachTo: attach ? document.body : undefined })
  await flushPromises()
  return { wrapper, router, pushSpy }
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(defaultTraffic())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listAuditLogs.mockReset().mockResolvedValue(defaultAuditPage())
  mocks.canEdit.mockReturnValue(true)
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
})

// ── i18n（新 key 双语存在 + 画布副标题补单击/双击含义）────────────────────
describe('S25-F2b — i18n：nodeHint 双语存在（画布副标题 canvasHint 沿既有 key 改文案，不改 key）', () => {
  it('v2.overview.nodeHint 在 zh-CN 与 en-US 都存在，且双语文案同时点明单击与双击', () => {
    const zh = String(dig(zhCN, 'v2.overview.nodeHint') ?? '')
    const en = String(dig(enUS, 'v2.overview.nodeHint') ?? '')
    expect(dig(zhCN, 'v2.overview.nodeHint'), 'zh-CN 缺少 v2.overview.nodeHint').toBeDefined()
    expect(dig(enUS, 'v2.overview.nodeHint'), 'en-US 缺少 v2.overview.nodeHint').toBeDefined()
    expect(zh).toContain('单击')
    expect(zh).toContain('双击')
    expect(en.toLowerCase()).toContain('click')
    expect(en.toLowerCase()).toContain('double-click')
  })

  it('画布副标题 canvasHint 补单击 / 双击含义（既有 key 改文案，双语同步）', () => {
    const zh = String(dig(zhCN, 'v2.overview.canvasHint') ?? '')
    const en = String(dig(enUS, 'v2.overview.canvasHint') ?? '')
    expect(zh).toContain('单击')
    expect(zh).toContain('双击')
    expect(en.toLowerCase()).toContain('click')
  })
})

// ── 单击选中 + 侧栏 ─────────────────────────────────────────────────────
describe('S25-F2b — 单击路由节点 → 侧栏 RoutePluginPanel（原地侧栏，不离开地图）', () => {
  it('单击后置节点 topo-node-backend-b1 → 侧栏出现且 routeId=b1、节点 is-selected + data-selected="true"、仍留在 /v2/overview', async () => {
    const { wrapper, router } = await factory()
    const node = one(wrapper, 'topo-node-backend-b1')
    expect(node.exists()).toBe(true)
    await node.trigger('click')
    await flushPromises()
    const panel = one(wrapper, 'rpp-panel')
    expect(panel.exists(), '单击路由节点应打开侧栏面板 rpp-panel').toBe(true)
    const panelCmp = wrapper.findComponent({ name: 'V2RoutePluginPanel' })
    expect(panelCmp.exists()).toBe(true)
    expect(panelCmp.props('routeId'), '面板应拿到被点路由的 routeId').toBe('b1')
    expect(node.classes(), '被点节点应带 is-selected 选中态').toContain('is-selected')
    expect(node.attributes('data-selected')).toBe('true')
    expect(router.currentRoute.value.path, '单击不导航（本票有意变化 = 选中而非跳页）').toBe('/v2/overview')
    wrapper.unmount()
  })

  it('分发节点同样可单击选中（dispatch/backend 都是路由节点，OPT-1 下钻裁定口径一致）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-dispatch-d1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    expect(wrapper.findComponent({ name: 'V2RoutePluginPanel' }).props('routeId')).toBe('d1')
    expect(one(wrapper, 'topo-node-dispatch-d1').attributes('data-selected')).toBe('true')
    wrapper.unmount()
  })

  it('再点另一个节点 = 切换：routeId 跟随、旧节点取消选中、新节点选中', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'topo-node-backend-b2').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'V2RoutePluginPanel' }).props('routeId')).toBe('b2')
    expect(one(wrapper, 'topo-node-backend-b2').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'topo-node-backend-b1').attributes('data-selected')).toBeUndefined()
    wrapper.unmount()
  })

  it('client/gateway 固定节点单击不打开侧栏（无 routeId 不选中）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-client').trigger('click')
    await one(wrapper, 'topo-node-gateway').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(wrapper.findComponent({ name: 'V2RoutePluginPanel' }).exists()).toBe(false)
    wrapper.unmount()
  })

  it('键盘：路由节点 Space = 单击语义（打开侧栏）；aria-label 保持既有 viewDetail 文案（P3-c 钉不破）', async () => {
    const { wrapper } = await factory()
    const node = one(wrapper, 'topo-node-backend-b1')
    expect(node.attributes('aria-label')).toBe(String(dig(zhCN, 'v2.routes.viewDetail')).replace('{name}', 'user_service'))
    await node.trigger('keydown.space')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists(), 'Space 应等价单击（打开侧栏）').toBe(true)
    expect(wrapper.findComponent({ name: 'V2RoutePluginPanel' }).props('routeId')).toBe('b1')
    wrapper.unmount()
  })

  it('节点 title 提示 = nodeHint（「单击管理插件 · 双击查看详情」），aria-label 不变', async () => {
    const { wrapper } = await factory()
    const node = one(wrapper, 'topo-node-backend-b1')
    expect(node.attributes('title')).toBe(String(dig(zhCN, 'v2.overview.nodeHint')))
    expect(node.attributes('aria-label')).toBe(String(dig(zhCN, 'v2.routes.viewDetail')).replace('{name}', 'user_service'))
    // 固定节点不带提示（inert 一致性，P3-c 裁决随迁）
    expect(one(wrapper, 'topo-node-client').attributes('title')).toBeUndefined()
    wrapper.unmount()
  })
})

// ── 既有裁决不破：链页下钻 / 双击详情 / 单击不导航 ────────────────────────
describe('S25-F2b — 既有裁决不破（链节点单击 / 双击下钻 / 单击不导航）', () => {
  it('链节点单击仍 → /v2/plugins/chain（不带参，行为不变）', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'topo-node-chain-global').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/chain')
    wrapper.unmount()
  })

  it('路由节点双击仍进详情（选中态在场也不改双击语义）；Enter 键盘等价不变', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    await one(wrapper, 'topo-node-backend-b1').trigger('dblclick')
    await flushPromises()
    expect(router.currentRoute.value.path, '双击仍下钻详情').toBe('/v2/routes/b1/detail')
    wrapper.unmount()

    const { wrapper: w2, router: router2 } = await factory()
    await one(w2, 'topo-node-dispatch-d1').trigger('keydown.enter')
    await flushPromises()
    expect(router2.currentRoute.value.path, 'Enter 仍下钻详情').toBe('/v2/routes/d1/detail')
    w2.unmount()
  })

  it('路由节点单击不导航（既有钉的语义延续：单击 = 选中，不是跳页）', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/overview')
    wrapper.unmount()
  })
})

// ── 侧栏编排：关闭 / changed / open-chain / 原有三卡 ─────────────────────
describe('S25-F2b — 侧栏编排（关闭 / changed 重拉拓扑 / 深链 / 原有三卡不删）', () => {
  it('面板 rpp-close（或面板内 Esc）→ 侧栏消失 + 选中态清除', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists(), '关闭后侧栏应消失').toBe(false)
    expect(one(wrapper, 'topo-node-backend-b1').attributes('data-selected')).toBeUndefined()
    expect(one(wrapper, 'topo-node-backend-b1').classes(), '选中态类应清除').not.toContain('is-selected')
    wrapper.unmount()
  })

  it('面板内 Esc → 同 close 语义（侧栏消失 + 选中清除）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-panel').trigger('keydown.esc')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(one(wrapper, 'topo-node-backend-b1').attributes('data-selected')).toBeUndefined()
    wrapper.unmount()
  })

  it('关闭侧栏后焦点回到来源路由节点（不丢到 body，S25-F2-FV 补）', async () => {
    const { wrapper } = await factory(true)
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    // 模拟真实路径：焦点先落在面板内关闭钮上（键盘 / Esc 用户都会先有面板内焦点）
    ;(one(wrapper, 'rpp-close').element as HTMLElement).focus()
    expect(document.activeElement, '前置：焦点在面板关闭钮上').toBe(one(wrapper, 'rpp-close').element)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    const node = one(wrapper, 'topo-node-backend-b1')
    expect(node.element, '关闭后焦点应回到被选路由节点，不丢到 body').toBe(document.activeElement)
    wrapper.unmount()
  })

  it('@changed → getTopology 被再次调用（节点插件 chips 随之刷新）；选中态按 routeId 存、重拉后仍保持选中', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    expect(mocks.getTopology).toHaveBeenCalledTimes(1)
    // 面板写成功 → emit changed → Overview 重拉拓扑
    const panelCmp = wrapper.findComponent({ name: 'V2RoutePluginPanel' })
    panelCmp.vm.$emit('changed')
    await flushPromises()
    expect(mocks.getTopology, 'changed 应触发拓扑重拉').toHaveBeenCalledTimes(2)
    expect(wrapper.findComponent({ name: 'V2RoutePluginPanel' }).props('routeId'), '重拉后选中保持').toBe('b1')
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    wrapper.unmount()
  })

  it('@open-chain → 带参跳链页 /v2/plugins/chain?scope=route&route=<id>', async () => {
    const { wrapper, pushSpy } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    const panelCmp = wrapper.findComponent({ name: 'V2RoutePluginPanel' })
    panelCmp.vm.$emit('openChain', 'b1')
    await flushPromises()
    expect(pushSpy).toHaveBeenCalledWith('/v2/plugins/chain?scope=route&route=b1')
    wrapper.unmount()
  })

  it('选中后三张原有卡片仍在（pending/events/upstream 只是下移，不删除）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'pending-card').exists()).toBe(true)
    expect(one(wrapper, 'events-card').exists()).toBe(true)
    expect(one(wrapper, 'upstream-card').exists()).toBe(true)
    // 面板卡片在侧栏最前面
    const side = wrapper.find('.ov-side')
    expect(side.element.firstElementChild?.contains(one(wrapper, 'rpp-panel').element), '面板应是侧栏第一个卡片').toBe(true)
    wrapper.unmount()
  })

  it('侧栏切换路由（面板 update:routeId）→ 画布选中态跟随（b1 → b2）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    const panelCmp = wrapper.findComponent({ name: 'V2RoutePluginPanel' })
    panelCmp.vm.$emit('update:routeId', 'b2')
    await flushPromises()
    expect(panelCmp.props('routeId')).toBe('b2')
    expect(one(wrapper, 'topo-node-backend-b2').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'topo-node-backend-b1').attributes('data-selected')).toBeUndefined()
    wrapper.unmount()
  })

  it('拓扑重拉（loadTopology）后选中态保持（按 routeId 存，不依赖节点对象）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'topo-node-backend-b1').trigger('click')
    await flushPromises()
    // 节点对象随重拉整体重建，选中态存 routeId 不存对象 → 重拉后仍保持
    await (wrapper.findComponent(Overview).vm as any).loadTopology()
    await flushPromises()
    expect(one(wrapper, 'topo-node-backend-b1').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    wrapper.unmount()
  })
})
