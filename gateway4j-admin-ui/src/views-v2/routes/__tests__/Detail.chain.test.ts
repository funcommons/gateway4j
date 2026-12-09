/**
 * S24-U3-T（契约 docs/ui-v2/实施契约.md §16.7）：路由详情页跟随插件位置模型。
 *
 * 数据源切换：请求链路新增第七源 GET /v1/routes/{id}/plugin-chain（line = 有效链：
 * 共享段未被覆盖的在前、路由段在后，各按 sort 升序；项含 binding_config / effective_config /
 * stages；scope 在此只表示位置所在段 GLOBAL=共享段 / ROUTE=路由段）。顶层新增
 * overridden = 被本路由同名路由段位置覆盖掉的共享段位置（S24-U4 起带 sort_order =
 * 共享段位置序：{plugin_id, plugin_name, binding_id, sort_order}）。
 *
 * 用例（先红是预期：C 步落 Detail.vue + src/api/routes.ts 类型）：
 * ① chain 源在场 → 链路节点来自有效链（dtl-chain-node-plugin-{id} 形状不变；树节点
 *    plugins[] 只是 getPluginChain 失败/旧后端缺成员时的回退源，不再是主源）。
 * ② overridden 渲染：被覆盖的共享段位置以「被覆盖」态显示——节点仍渲染（不排除）、
 *    灰显 + 标签（dtl-chain-overridden-{plugin_id}，title 启示），插入位置 = 共享段块内
 *    （最后一个 scope=GLOBAL 项之后、第一个 ROUTE 项之前）。
 * ③ 节点详情配置区：有效链项点开 → dtl-node-config（binding_config）与
 *    dtl-node-effective（effective_config）两行；阶段徽章沿用项内 stages（dtl-node-stage）。
 * ④ 被覆盖节点详情：只有名称/ID/说明行，无配置区（overridden 项无 binding_config 契约）。
 * ⑤ 回退：getPluginChain 失败（含旧测试 mock 缺成员的 TypeError）→ 链路照旧按树节点
 *    plugins 渲染、无被覆盖标签（页面绝不崩）。
 *
 * mock 基座 = Detail.test.ts（@/api/routes 白名单多一个 getPluginChain；@/api/v2、
 * @/api/misc、@/api/plugins、usePermission、RouteEditForm stub 同款）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  getRoute: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn(),
  getPluginChain: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  fetchRouteTimeseries: vi.fn(),
  listAuditLogs: vi.fn(),
  listBuiltinTypes: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  getRoute: mocks.getRoute,
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff,
  getRouteSyncStatus: mocks.getRouteSyncStatus,
  getPluginChain: mocks.getPluginChain
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/api/misc', () => ({
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/api/plugins', () => ({
  listBuiltinTypes: mocks.listBuiltinTypes
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/views-v2/routes/RouteEditForm.vue', () => ({
  default: { name: 'RouteEditFormStub', template: '<div data-testid="ref-form" />' }
}))

import Detail from '@/views-v2/routes/Detail.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// ── fixtures ───────────────────────────────────────────────────────────────

function makeNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    environment: 'default', config_version: '1', created_at: 0, updated_at: 0,
    plugins: [], children: [], ...over
  }
}

function makeTraffic(routeId: string) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 84000, qps: 12, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 8000, c4xx: 1500, c5xx: 500 },
    upstream: { reachable: true, latency_ms: 8 }, source: 'prometheus', quantile_fallback: false
  }
}

function makeTimeseries() {
  return {
    source: 'prometheus',
    data_points: [1, 2, 3, 4, 5, 6].map((i) => ({
      timestamp: `2026-11-03T0${i}:00:00Z`,
      total_requests: 1200 + i * 100,
      error_count: 20 + i,
      error_rate: 0.02 + i * 0.005,
      p50_latency_ms: 20 + i,
      p95_latency_ms: 40 + i
    }))
  }
}

/**
 * GET /v1/routes/{id}/plugin-chain（契约 §16.7 线上契约表）：
 * chain = 有效链（共享段 g1 在前、路由段 p1/p2 在后）；overridden = 被本路由路由段
 * 位置覆盖掉的共享段位置 g2（不在 chain 里；S24-U4 起带 sort_order = 共享段位置序）。
 */
function defaultPluginChain() {
  return {
    route_id: 'r1',
    route_name: 'user_service',
    chain: [
      { plugin_id: 'g1', plugin_name: 'trace', scope: 'GLOBAL', sort_order: 1, binding_config: '{}', effective_config: '{"sample":1}', stages: ['PRE'] },
      { plugin_id: 'p1', plugin_name: 'signature', scope: 'ROUTE', sort_order: 1, binding_config: '{"mode":"strict"}', effective_config: '{"mode":"strict","limit":9}', stages: ['PRE', 'POST'] },
      { plugin_id: 'p2', plugin_name: 'rate-limit', scope: 'ROUTE', sort_order: 2, binding_config: '{}', effective_config: '{"q":5}', stages: [] }
    ],
    overridden: [
      { plugin_id: 'g2', plugin_name: 'audit', binding_id: '97', sort_order: 9 }
    ]
  }
}

/** 树节点仍带 plugins[]（旧形状）：主链路源在场时它不参与链路渲染 */
function defaultNodes() {
  return [
    makeNode('r1', {
      route_name: 'user_service', route_type: 'BACKEND',
      plugins: [
        { plugin_id: 'p2', plugin_name: 'rate-limit', sort_order: 2 },
        { plugin_id: 'p1', plugin_name: 'signature', sort_order: 1, stages: ['PRE', 'POST'] }
      ]
    })
  ]
}

async function factory(routeId = 'r1'): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/:id/detail', component: Detail as any },
      { path: '/v2/routes', component: stub }
    ]
  })
  await router.push(`/v2/routes/${routeId}/detail`)
  await router.isReady()
  const wrapper = mount(Detail, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const byTestid = (w: VueWrapper<any>, sel: string) => w.find(`[data-testid="${sel}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue(defaultNodes())
  mocks.getRoute.mockReset().mockRejectedValue(new Error('detail endpoint down (fixture keeps fallback)'))
  mocks.getRouteVersions.mockReset().mockResolvedValue([])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([])
  mocks.getRouteSyncStatus.mockReset().mockRejectedValue(new Error('down'))
  mocks.getPluginChain.mockReset().mockResolvedValue(defaultPluginChain())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([makeTraffic('r1')])
  mocks.fetchRouteTimeseries.mockReset().mockResolvedValue(makeTimeseries())
  mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [], total: 0, size: 5, current: 1, pages: 0 })
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([])
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n：本票新 key 双语存在 ──────────────────────────────────────────────

const NEW_KEYS = ['pluginNodeBindingConfig', 'pluginNodeEffectiveConfig', 'chainOverriddenTag', 'chainOverriddenTip']
  .map((k) => `v2.detail.${k}`)

describe('S24-U3 — i18n key 双语存在（铁律 6）', () => {
  it.each(NEW_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── ① 有效链成为链路主源（dtl-chain-node-plugin-{id} 形状不变）─────────────

describe('S24-U3① — 链路读 plugin-chain：有效链（共享段在前、路由段在后）', () => {
  it('节点序 = client › match › plugin-g1(共享段) › plugin-g2(被覆盖) › plugin-p1 › plugin-p2 › forward › upstream › response；被覆盖项插在共享段块内（最后一个 GLOBAL 之后）', async () => {
    const { wrapper } = await factory()
    const chain = byTestid(wrapper, 'dtl-chain')
    expect(chain.exists()).toBe(true)
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client', 'dtl-chain-node-match',
      'dtl-chain-node-plugin-g1', 'dtl-chain-node-plugin-g2',
      'dtl-chain-node-plugin-p1', 'dtl-chain-node-plugin-p2',
      'dtl-chain-node-forward', 'dtl-chain-node-upstream', 'dtl-chain-node-response'
    ])
    expect(byTestid(wrapper, 'dtl-chain-node-plugin-g1').text()).toContain('trace')
    expect(byTestid(wrapper, 'dtl-chain-node-plugin-p1').text()).toContain('signature')
    expect(byTestid(wrapper, 'dtl-chain-node-plugin-p2').text()).toContain('rate-limit')
    // getPluginChain 在场 = 主源：树节点 plugins[] 不再重复渲染（fixture 里 p1/p2 只出现一次）
    expect(wrapper.findAll('[data-testid="dtl-chain-node-plugin-p1"]')).toHaveLength(1)
  })
})

// ── ② overridden 被覆盖态（灰 + 标签 dtl-chain-overridden-{plugin_id}）─────

describe('S24-U3② — 被本路由覆盖的共享段位置：不排除、灰显 + 标签', () => {
  it('g2 仍在链上（共享段原位置块内）+ 节点灰显 + dtl-chain-overridden-g2「被本路由覆盖」+ title 说明；未被覆盖项无标签', async () => {
    const { wrapper } = await factory()
    const node = byTestid(wrapper, 'dtl-chain-node-plugin-g2')
    expect(node.exists(), '被覆盖位置不排除，仍渲染').toBe(true)
    expect(node.text()).toContain('audit')
    expect(node.find('.dtl-chain-chip').classes(), '被覆盖 = 灰显（复用停用档配方）').toContain('is-disabled')
    const tag = byTestid(wrapper, 'dtl-chain-overridden-g2')
    expect(tag.exists()).toBe(true)
    expect(tag.text()).toContain(t('v2.detail.chainOverriddenTag'))
    expect(tag.attributes('title')).toContain(t('v2.detail.chainOverriddenTip'))
    // 未被覆盖的共享段/路由段项没有标签
    expect(byTestid(wrapper, 'dtl-chain-overridden-g1').exists()).toBe(false)
    expect(byTestid(wrapper, 'dtl-chain-overridden-p1').exists()).toBe(false)
  })
})

// ── ③ 节点详情配置区（dtl-node-config / dtl-node-effective）────────────────

describe('S24-U3③ — 节点详情：位置配置 + 生效配置只读两行', () => {
  it('点有效链项 p1 → dtl-node-config = binding_config、dtl-node-effective = effective_config、阶段徽章沿用项内 stages', async () => {
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-plugin-p1').trigger('click')
    await flushPromises()
    const detail = byTestid(wrapper, 'dtl-node-detail')
    expect(detail.exists()).toBe(true)
    expect(detail.text()).toContain('signature')
    const cfg = byTestid(wrapper, 'dtl-node-config')
    expect(cfg.exists(), '位置配置行（binding_config）缺失').toBe(true)
    expect(cfg.text()).toContain('{"mode":"strict"}')
    const eff = byTestid(wrapper, 'dtl-node-effective')
    expect(eff.exists(), '生效配置行（effective_config）缺失').toBe(true)
    expect(eff.text()).toContain('{"mode":"strict","limit":9}')
    const stage = byTestid(wrapper, 'dtl-node-stage')
    expect(stage.exists()).toBe(true)
    expect(stage.text()).toBe(t('v2.chain.stageAround'))
  })

  it('binding_config 缺省（旧后端）→ 位置配置行落 {}；effective_config 缺省 → 生效配置行落 —（缺口不造数）', async () => {
    mocks.getPluginChain.mockResolvedValue({
      route_id: 'r1', route_name: 'user_service',
      chain: [{ plugin_id: 'p1', plugin_name: 'signature', scope: 'ROUTE', sort_order: 1, stages: [] }],
      overridden: []
    })
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-plugin-p1').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-config').text()).toContain('{}')
    expect(byTestid(wrapper, 'dtl-node-effective').text()).toContain('—')
    expect(byTestid(wrapper, 'dtl-node-stage').exists()).toBe(false)
  })

  it('点被覆盖项 g2 → 只有名称/ID/说明行，无配置区（overridden 项无 binding_config 契约，缺口不造数）', async () => {
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-plugin-g2').trigger('click')
    await flushPromises()
    const detail = byTestid(wrapper, 'dtl-node-detail')
    expect(detail.exists()).toBe(true)
    expect(detail.text()).toContain('audit')
    expect(detail.text()).toContain(t('v2.detail.chainOverriddenTip'))
    expect(byTestid(wrapper, 'dtl-node-config').exists()).toBe(false)
    expect(byTestid(wrapper, 'dtl-node-effective').exists()).toBe(false)
  })
})

// ── ⑤ 回退：getPluginChain 失败 → 树节点链路照旧（页面不崩）────────────────

describe('S24-U3⑤ — 回退：plugin-chain 源失败（含旧 mock 缺成员）→ 树节点链路照旧', () => {
  it('getPluginChain reject → 链路按树节点 plugins[]（p1→p2）渲染、无被覆盖标签，页面不崩', async () => {
    mocks.getPluginChain.mockRejectedValue(new Error('plugin-chain down'))
    const { wrapper } = await factory()
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client', 'dtl-chain-node-match',
      'dtl-chain-node-plugin-p1', 'dtl-chain-node-plugin-p2',
      'dtl-chain-node-forward', 'dtl-chain-node-upstream', 'dtl-chain-node-response'
    ])
    expect(wrapper.findAll('[data-testid^="dtl-chain-overridden-"]')).toHaveLength(0)
    expect(byTestid(wrapper, 'dtl-page').exists()).toBe(true)
  })
})

// ── S24-U4：overridden 按 sort_order 插回共享段原位（S24-U3「块尾」口径退役）──

/**
 * S24-U4（契约 §16.7）：overridden 项带 sort_order（共享段位置序）后段内原位可考——
 * 与共享段有效位置一起按 sort_order 升序归并；同值时有效位置在前。
 *
 * 基座 fixture：共享段三条位置 sort 0 / 2 / 5，其中 sort 2 的定义被本路由路由段位置
 * 覆盖（不进 chain、列 overridden）→ 渲染序应插回原位 = 共享段第二条（s0 › ov2 › s5）。
 */
function sharedChainFixture() {
  return {
    route_id: 'r1',
    route_name: 'user_service',
    chain: [
      { plugin_id: 's0', plugin_name: 'trace', scope: 'GLOBAL', sort_order: 0, binding_config: '{}', effective_config: '{}', stages: ['PRE'] },
      { plugin_id: 's5', plugin_name: 'metrics', scope: 'GLOBAL', sort_order: 5, binding_config: '{}', effective_config: '{}', stages: ['POST'] },
      { plugin_id: 'r9', plugin_name: 'signature', scope: 'ROUTE', sort_order: 1, binding_config: '{"m":"route"}', effective_config: '{"m":"route"}', stages: [] }
    ],
    overridden: [
      { plugin_id: 'ov2', plugin_name: 'audit', binding_id: '31', sort_order: 2 }
    ]
  }
}

describe('S24-U4 — overridden 按 sort_order 插回共享段原位', () => {
  it('共享段三条 sort 0/2/5、sort 2 被覆盖 → 原位插在第二条（s0 › ov2 › s5 › 路由段），被覆盖态标签照旧', async () => {
    mocks.getPluginChain.mockResolvedValue(sharedChainFixture())
    const { wrapper } = await factory()
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client', 'dtl-chain-node-match',
      'dtl-chain-node-plugin-s0', 'dtl-chain-node-plugin-ov2', 'dtl-chain-node-plugin-s5',
      'dtl-chain-node-plugin-r9',
      'dtl-chain-node-forward', 'dtl-chain-node-upstream', 'dtl-chain-node-response'
    ])
    // 原位渲染 = 「被覆盖」态不丢（灰显 + 标签），只是位置不再统一钉在共享段块尾
    const node = byTestid(wrapper, 'dtl-chain-node-plugin-ov2')
    expect(node.find('.dtl-chain-chip').classes()).toContain('is-disabled')
    expect(byTestid(wrapper, 'dtl-chain-overridden-ov2').exists()).toBe(true)
  })

  it('同值 sort_order（有效 s2 与被覆盖 ov2 同为 2）→ 有效位置在前（s0 › s2 › ov2 › 路由段）', async () => {
    mocks.getPluginChain.mockResolvedValue({
      ...sharedChainFixture(),
      chain: [
        { plugin_id: 's0', plugin_name: 'trace', scope: 'GLOBAL', sort_order: 0, binding_config: '{}', effective_config: '{}', stages: [] },
        { plugin_id: 's2', plugin_name: 'waf', scope: 'GLOBAL', sort_order: 2, binding_config: '{}', effective_config: '{}', stages: [] },
        { plugin_id: 'r9', plugin_name: 'signature', scope: 'ROUTE', sort_order: 1, binding_config: '{"m":"route"}', effective_config: '{"m":"route"}', stages: [] }
      ]
    })
    const { wrapper } = await factory()
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client', 'dtl-chain-node-match',
      'dtl-chain-node-plugin-s0', 'dtl-chain-node-plugin-s2', 'dtl-chain-node-plugin-ov2',
      'dtl-chain-node-plugin-r9',
      'dtl-chain-node-forward', 'dtl-chain-node-upstream', 'dtl-chain-node-response'
    ])
  })

  it('旧形状缺 sort_order → 落共享段块尾（原 S24-U3 口径兜底），页面不崩', async () => {
    mocks.getPluginChain.mockResolvedValue({
      ...sharedChainFixture(),
      overridden: [{ plugin_id: 'ov9', plugin_name: 'audit', binding_id: '31' }]
    })
    const { wrapper } = await factory()
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client', 'dtl-chain-node-match',
      'dtl-chain-node-plugin-s0', 'dtl-chain-node-plugin-s5', 'dtl-chain-node-plugin-ov9',
      'dtl-chain-node-plugin-r9',
      'dtl-chain-node-forward', 'dtl-chain-node-upstream', 'dtl-chain-node-response'
    ])
  })
})
