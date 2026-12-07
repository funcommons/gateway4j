/**
 * S13-U7-T：详情页「路由定义可见 + 链路真实顺序可点 + 遮蔽横幅 + 操作记录人话化」契约测试
 * （契约 §11 S13-U7 行 A/B/D/E；C=编辑接 PATCH 归 RouteEditForm.scg-edit.test.ts）。
 *
 * ── A 路由定义卡 dtl-scg ────────────────────────────────────────────────────
 * 三组：谓词 dtl-pred-{i}（首项 Path=<path> 由 path 字段派生、其余按 predicates[]；
 *   无谓词显示「无」）；过滤器 dtl-filter-{i}（{i}=filters 行号，按方向打标签：
 *   请求方向 / 响应方向 / 终止（SetStatus/RedirectTo），依据 partitionFiltersByDirection
 *   + 目录 phase）；元数据 dtl-meta（JSON 对象逐键值等宽；空对象显示「无」；坏 JSON
 *   显示原串 + dtl-meta-invalid 警示）。每枚 chip title = 定义串原文（逃生口）。
 * 数据面：predicates/filters/shadow_warnings 来自 listRoutes() 树节点（S13-B1/B3 已下发）；
 *   metadata 仅 GET /v1/routes/{id} 下发 → 详情页加第六源 getRoute（独立 try/catch，
 *   旧 mock 缺该成员时 TypeError 被吞 → scg 明细置 null 不崩，loadSyncBadge 先例）。
 *
 * ── B 链路条真实顺序 + 节点可点 ─────────────────────────────────────────────
 * 顺序（契约侦察事实 1：请求方向 SCG 过滤器先于一切插件、响应方向晚于一切插件）：
 *   client › match › filter-{行号}…（请求方向，行序=执行序）› plugin-{id}…（PRE，
 *   沿用）› forward › plugin-{id}…（POST）› upstream › resp-filter-{行号}…（响应方向）›
 *   response。dtl-chain-dur-* 的「—」占位与 responseP95 原样保留。
 * 节点可点：RouteChainStrip 加 activeKey prop + @select（U2 的 dtl-chain-* 契约不变）；
 *   点击 → 该节点 is-active + 条下详情行 dtl-node-detail（匹配：path+其余谓词逐条；
 *   过滤器：定义串+目录一句说明；插件：名称/id/阶段；上游：地址；client/forward/
 *   response：一句说明）；再点取消。
 *
 * ── D 操作记录人话化 ───────────────────────────────────────────────────────
 * dtl-audit 行经 auditActionLabel / auditActorLabel 映射（src/utils/auditLabels.ts）；
 * 原始 action 保留在 title 属性；未知 action 回落原文（既有 fixture ROUTE_PUBLISH 即未知，
 * 既有 Detail.test.ts V9 的原文断言因此零改动仍绿）。
 *
 * ── E 遮蔽横幅 ─────────────────────────────────────────────────────────────
 * shadow_warnings 非空 → 页头下 dtl-shadow 横幅：每条 dtl-shadow-{k}（data-level
 * certain 红 / possible 琥珀，message 原文）+ 总结「发布后被 N 条路由先接走」；
 * 空数组 / 缺键不渲染。
 *
 * 既有 54 例（Detail.test.ts）零改动：链路顺序变化只影响带 predicates/filters 的节点，
 * 其 fixture 无 SCG 定义、插件全 PRE → 新旧 DOM 序逐字一致。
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
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn(),
  getRoute: vi.fn(),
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
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff,
  getRouteSyncStatus: mocks.getRouteSyncStatus,
  getRoute: mocks.getRoute
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/api/misc', () => ({ listAuditLogs: mocks.listAuditLogs }))
// S23-U4：Detail 本体已不查目录（徽章读项内联 stages）——mock 仅为组件树可能挂载的
// RouteEditForm 依赖保留
vi.mock('@/api/plugins', () => ({ listBuiltinTypes: mocks.listBuiltinTypes }))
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
import { SCG_FILTER_CATALOG } from '@/views-v2/routes/scgCatalog'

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
    predicates: [] as string[], filters: [] as string[], shadow_warnings: [] as unknown[],
    plugins: [], children: [], ...over
  }
}

/** S13-U7 fixture：谓词 2 + 过滤器 3（请求 2 条其中 1 终止 + 响应 1 条）+ PRE×2/POST×1 插件 */
function scgNode(id: string, over: Record<string, unknown> = {}) {
  return makeNode(id, {
    path: '/api/user/**',
    predicates: ['Host=api.example.com', 'Method=GET,POST'],
    filters: [
      'AddRequestHeader=X-Debug, 1',      // 行 0：请求方向
      'SetStatus=404',                    // 行 1：终止
      'AddResponseHeader=X-Trace, abc'    // 行 2：响应方向
    ],
    plugins: [
      { plugin_id: 'p2', plugin_name: 'rate-limit', sort_order: 2 },
      { plugin_id: 'p1', plugin_name: 'signature', sort_order: 1, stages: ['PRE'] },
      { plugin_id: 'p9', plugin_name: 'audit', sort_order: 0 }
    ],
    ...over
  })
}

function defaultNodes() {
  return [scgNode('r1')]
}

/** GET /v1/routes/{id}（Route 实体 + S13-B1/B3 瞬态字段；metadata 为 JSON 文本） */
function makeRouteDetail(over: Record<string, unknown> = {}) {
  return {
    id: 'r1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**',
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '3', environment: 'default',
    predicates: ['Host=api.example.com', 'Method=GET,POST'],
    filters: ['AddRequestHeader=X-Debug, 1', 'SetStatus=404', 'AddResponseHeader=X-Trace, abc'],
    metadata: '{"team":"core","v":2}',
    shadow_warnings: [],
    ...over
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

function makeAudit(id: string, over: Record<string, unknown> = {}) {
  return {
    id, action: 'CREATE_ROUTE', target_type: 'ROUTE', target_id: 'r1',
    actor: 'admin', result: 'SUCCESS', created_at: '2026-11-03T10:00:00Z', ...over
  }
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
  mocks.getRoute.mockReset().mockResolvedValue(makeRouteDetail())
  mocks.getRouteVersions.mockReset().mockResolvedValue([])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([])
  mocks.getRouteSyncStatus.mockReset().mockRejectedValue(new Error('down'))
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([makeTraffic('r1')])
  mocks.fetchRouteTimeseries.mockReset().mockResolvedValue(makeTimeseries())
  mocks.listAuditLogs.mockReset().mockResolvedValue({
    records: [
      makeAudit('1001', { action: 'CREATE_ROUTE', actor: 'admin' }),
      makeAudit('1002', { action: 'ROUTE_PUBLISH', actor: 'anonymous' })
    ],
    total: 2, size: 5, current: 1, pages: 1
  })
  // S23-U4：目录不再是阶段徽章数据源（组件不查目录，徽章读树节点项内联 stages）——
  // mock 仅为组件树可能挂载的 RouteEditForm 依赖保留；键故意用目录型 id（signature/cache），
  // 不匹配树节点行主键（p1/p2/p9）：旧「拿项 plugin_id 查目录」join 若回潮，徽章用例立刻红
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([
    { plugin_id: 'signature', plugin_name: 'signature', stages: ['PRE'], description: '', config_schema: {} },
    { plugin_id: 'cache', plugin_name: '缓存插件', stages: ['PRE', 'POST'], description: '', config_schema: {} }
  ])
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n key 双语存在（铁律 6）──────────────────────────────────────────────

const KEYS = [
  'scgTitle', 'scgPredicates', 'scgFilters', 'scgMeta', 'scgNone', 'scgMetaInvalid',
  'filterDirRequest', 'filterDirResponse', 'filterDirTerminal',
  'shadowSummary', 'nodeClientDesc', 'nodeForwardDesc', 'nodeResponseDesc',
  'nodeUpstreamAddr', 'nodeNoPredicates', 'nodeClickTip',
  'pluginNodeName', 'pluginNodeId', 'pluginNodeStage',
  'metaErrorTitle'
].map((k) => `v2.detail.${k}`)

describe('S13-U7 — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── A 路由定义卡 dtl-scg ───────────────────────────────────────────────────

describe('S13-U7-A — 路由定义卡 dtl-scg（谓词/过滤器/元数据三组）', () => {
  it('卡片在链路卡之后；谓词首项 Path=/api/user/**（path 派生）+ 其余按 predicates[]，title=定义串原文', async () => {
    const { wrapper } = await factory()
    const scg = byTestid(wrapper, 'dtl-scg')
    expect(scg.exists()).toBe(true)
    expect(scg.text()).toContain(t('v2.detail.scgTitle'))
    const preds = wrapper.findAll('[data-testid^="dtl-pred-"]')
    expect(preds.map((p) => p.text())).toEqual([
      'Path=/api/user/**',
      'Host=api.example.com',
      'Method=GET,POST'
    ])
    expect(preds[0].attributes('title')).toBe('Path=/api/user/**')
    expect(preds[2].attributes('title')).toBe('Method=GET,POST')
  })

  it('过滤器 chips 按行号 dtl-filter-{i}，方向标签：请求方向 / 终止 / 响应方向（目录 phase + partition）', async () => {
    const { wrapper } = await factory()
    const f0 = byTestid(wrapper, 'dtl-filter-0')
    const f1 = byTestid(wrapper, 'dtl-filter-1')
    const f2 = byTestid(wrapper, 'dtl-filter-2')
    expect(f0.exists() && f1.exists() && f2.exists()).toBe(true)
    expect(f0.text()).toContain('AddRequestHeader=X-Debug, 1')
    expect(f0.text()).toContain(t('v2.detail.filterDirRequest'))
    expect(f1.text()).toContain('SetStatus=404')
    expect(f1.text()).toContain(t('v2.detail.filterDirTerminal'))
    expect(f2.text()).toContain('AddResponseHeader=X-Trace, abc')
    expect(f2.text()).toContain(t('v2.detail.filterDirResponse'))
    for (const f of [f0, f1, f2]) expect(f.attributes('title')).toBeTruthy()
  })

  it('元数据：JSON 对象逐键值等宽渲染（team=core / v=2）；容器 dtl-meta', async () => {
    const { wrapper } = await factory()
    const meta = byTestid(wrapper, 'dtl-meta')
    expect(meta.exists()).toBe(true)
    expect(meta.text()).toContain('team')
    expect(meta.text()).toContain('core')
    expect(meta.text()).toContain('v')
    expect(meta.text()).toContain('2')
    expect(byTestid(wrapper, 'dtl-meta-invalid').exists()).toBe(false)
  })

  it('空对象 metadata {} → 「无」；无谓词（无 path 无 predicates）→ 谓词组「无」', async () => {
    mocks.getRoute.mockResolvedValue(makeRouteDetail({ metadata: '{}', path: null, predicates: [] }))
    mocks.listRoutes.mockResolvedValue([makeNode('r1', { path: '', predicates: [], filters: [] })])
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'dtl-meta').text()).toContain(t('v2.detail.scgNone'))
    expect(byTestid(wrapper, 'dtl-meta-invalid').exists()).toBe(false)
    expect(wrapper.findAll('[data-testid^="dtl-pred-"]').length).toBe(0)
    expect(byTestid(wrapper, 'dtl-scg').text()).toContain(t('v2.detail.scgNone'))
  })

  it('坏 JSON metadata → 原串照显 + dtl-meta-invalid 警示（失败要显式，不吞不崩）', async () => {
    mocks.getRoute.mockResolvedValue(makeRouteDetail({ metadata: '{"team": "core' }))
    const { wrapper } = await factory()
    const bad = byTestid(wrapper, 'dtl-meta-invalid')
    expect(bad.exists()).toBe(true)
    expect(bad.text()).toContain(t('v2.detail.scgMetaInvalid'))
    expect(byTestid(wrapper, 'dtl-meta').text()).toContain('{"team": "core')
  })

  it('getRoute 失败 / 旧 mock 缺成员 → 定义卡不崩（metadata 落「无」），谓词/过滤器回退树节点', async () => {
    mocks.getRoute.mockRejectedValue(new Error('detail down'))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'dtl-scg').exists()).toBe(true)
    expect(byTestid(wrapper, 'dtl-meta').text()).toContain(t('v2.detail.scgNone'))
    expect(byTestid(wrapper, 'dtl-pred-0').exists()).toBe(true)
    expect(byTestid(wrapper, 'dtl-page').exists()).toBe(true)
  })
})

// ── B 链路条真实顺序 + 节点可点 ────────────────────────────────────────────

describe('S13-U7-B — 链路条真实顺序（S23-U2 单链：SCG 请求过滤器先于一切插件、响应方向晚于一切插件；插件全部在转发前按绑定序）', () => {
  it('S23-U2③: client › match › filter-0 › filter-1(终止) › plugin-p9(0) › plugin-p1(1) › plugin-p2(2) › forward › upstream › resp-filter-2 › response —— 绑定 sort_order 升序 = 执行外→内序，插件不再按相位拆前/后两组', async () => {
    const { wrapper } = await factory()
    const nodes = wrapper.findAll('[data-testid^="dtl-chain-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'dtl-chain-node-client',
      'dtl-chain-node-match',
      'dtl-chain-node-filter-0',
      'dtl-chain-node-filter-1',
      'dtl-chain-node-plugin-p9',
      'dtl-chain-node-plugin-p1',
      'dtl-chain-node-plugin-p2',
      'dtl-chain-node-forward',
      'dtl-chain-node-upstream',
      'dtl-chain-node-resp-filter-2',
      'dtl-chain-node-response'
    ])
    expect(byTestid(wrapper, 'dtl-chain-node-filter-0').text()).toContain('AddRequestHeader')
    expect(byTestid(wrapper, 'dtl-chain-node-resp-filter-2').text()).toContain('AddResponseHeader')
  })

  it('无 SCG 过滤器时不出 filter 节点；dur 位「—」占位与响应节点 P95 原样保留（Detail V4 契约不回退）；全部插件在 forward 前（S23-U2 单链）', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('r1', {
      path: '/api/user/**',
      plugins: [
        { plugin_id: 'p1', plugin_name: 'signature', sort_order: 1 },
        { plugin_id: 'p9', plugin_name: 'audit', sort_order: 0 }
      ]
    })])
    const { wrapper } = await factory()
    expect(wrapper.findAll('[data-testid^="dtl-chain-node-filter-"]').length).toBe(0)
    expect(wrapper.findAll('[data-testid^="dtl-chain-node-resp-filter-"]').length).toBe(0)
    const durs = wrapper.findAll('[data-testid^="dtl-chain-dur-"]')
    for (const dur of durs) expect(dur.text()).toContain('—')
    expect(byTestid(wrapper, 'dtl-chain-node-response').text()).toContain('P95 31 ms')
    // 单链：绑定序 p9(0) → p1(1)，全部在 forward 前
    const order = wrapper.findAll('[data-testid^="dtl-chain-node-"]').map((n) => n.attributes('data-testid'))
    expect(order.indexOf('dtl-chain-node-plugin-p9')).toBeLessThan(order.indexOf('dtl-chain-node-plugin-p1'))
    expect(order.indexOf('dtl-chain-node-plugin-p1')).toBeLessThan(order.indexOf('dtl-chain-node-forward'))
  })
})

describe('S13-U7-B — 节点可点：is-active + dtl-node-detail（再点取消）', () => {
  const docOf = (name: string) =>
    SCG_FILTER_CATALOG.find((e) => e.name === name)?.doc ?? ''

  it('点 filter-0 → 节点 is-active + 详情行含定义串原文与目录一句说明；再点取消', async () => {
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'dtl-node-detail').exists()).toBe(false)
    const node = byTestid(wrapper, 'dtl-chain-node-filter-0')
    await node.trigger('click')
    await flushPromises()
    const active = byTestid(wrapper, 'dtl-chain-node-filter-0')
    expect(active.classes()).toContain('is-active')
    const detail = byTestid(wrapper, 'dtl-node-detail')
    expect(detail.exists()).toBe(true)
    expect(detail.text()).toContain('AddRequestHeader=X-Debug, 1')
    expect(detail.text()).toContain(docOf('AddRequestHeader'))
    // 再点同一节点 → 取消选中，详情行退场
    await active.trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-detail').exists()).toBe(false)
    expect(byTestid(wrapper, 'dtl-chain-node-filter-0').classes()).not.toContain('is-active')
  })

  it('点 match → 详情行含 path + 其余谓词逐条（Host=… / Method=…）', async () => {
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-match').trigger('click')
    await flushPromises()
    const detail = byTestid(wrapper, 'dtl-node-detail')
    expect(detail.exists()).toBe(true)
    expect(detail.text()).toContain('/api/user/**')
    expect(detail.text()).toContain('Host=api.example.com')
    expect(detail.text()).toContain('Method=GET,POST')
  })

  it('点 client / forward / response → 一句说明；点 plugin-p1 → 名称+id+项内联 stages 阶段徽章（S23-U4）', async () => {
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-client').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-detail').text()).toContain(t('v2.detail.nodeClientDesc'))

    await byTestid(wrapper, 'dtl-chain-node-forward').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-detail').text()).toContain(t('v2.detail.nodeForwardDesc'))

    await byTestid(wrapper, 'dtl-chain-node-response').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-detail').text()).toContain(t('v2.detail.nodeResponseDesc'))

    await byTestid(wrapper, 'dtl-chain-node-plugin-p1').trigger('click')
    await flushPromises()
    const detail = byTestid(wrapper, 'dtl-node-detail')
    expect(detail.text()).toContain('signature')
    expect(detail.text()).toContain('p1')
    // S23-U4：阶段行读项内联 stages（fixture p1 带 stages=['PRE']），不再查目录
    const stage = byTestid(wrapper, 'dtl-node-stage')
    expect(stage.exists()).toBe(true)
    expect(stage.text()).toBe(t('v2.chain.stagePre'))
  })

  it('点 upstream → 详情行含上游地址；切换节点 = 选中迁移（同时仅一个 is-active）', async () => {
    const { wrapper } = await factory()
    await byTestid(wrapper, 'dtl-chain-node-upstream').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-node-detail').text()).toContain('http://10.0.0.11:9001')
    await byTestid(wrapper, 'dtl-chain-node-match').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-chain-node-upstream').classes()).not.toContain('is-active')
    expect(byTestid(wrapper, 'dtl-chain-node-match').classes()).toContain('is-active')
    expect(wrapper.findAll('.dtl-chain-node.is-active').length).toBe(1)
  })
})

// ── D 操作记录人话化 ───────────────────────────────────────────────────────

describe('S13-U7-D — 操作记录人话化（auditLabels；原文保留在 title）', () => {
  it('已知 action CREATE_ROUTE → 「创建路由」；title 属性保留原文 CREATE_ROUTE', async () => {
    const { wrapper } = await factory()
    const row = byTestid(wrapper, 'dtl-audit-row-1001')
    expect(row.exists()).toBe(true)
    expect(row.text()).toContain('创建路由')
    expect(row.find('.dtl-audit-action').attributes('title')).toBe('CREATE_ROUTE')
    expect(row.text()).not.toContain('CREATE_ROUTE')
  })

  it('actor anonymous → 「系统 / 未登录」；未知 action（ROUTE_PUBLISH）回落原文', async () => {
    const { wrapper } = await factory()
    const row = byTestid(wrapper, 'dtl-audit-row-1002')
    expect(row.text()).toContain('系统 / 未登录')
    expect(row.text()).toContain('ROUTE_PUBLISH')
    expect(row.find('.dtl-audit-action').attributes('title')).toBe('ROUTE_PUBLISH')
  })
})

// ── V 实播必修：已发布路由编辑门禁前置显式化（按钮保留位置 + disabled + title）──

describe('S13-U7-必修 — 已发布路由 dtl-action-edit 禁用前置（不隐藏）', () => {
  it("status=PUBLISHED → dtl-action-edit disabled + title「已发布路由不可修改，请先下线」（按钮保留位置）", async () => {
    const { wrapper } = await factory()
    const btn = byTestid(wrapper, 'dtl-action-edit')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('disabled')).toBeDefined()
    expect(btn.attributes('title')).toBe('已发布路由不可修改，请先下线')
    // 点击被门禁拦住：编辑面板不打开（前置显式化，而不是保存才被 10605 拒）
    await btn.trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-edit-panel').exists()).toBe(false)
  })

  it('status=DRAFT → dtl-action-edit 可点（无 disabled / title），点击照常打开编辑面板', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('r1', {
      id: 'r1', route_name: 'user_service', route_type: 'BACKEND', status: 'DRAFT', path: '/api/user/**'
    })])
    const { wrapper } = await factory()
    const btn = byTestid(wrapper, 'dtl-action-edit')
    expect(btn.exists()).toBe(true)
    expect(btn.attributes('disabled')).toBeUndefined()
    await btn.trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'dtl-edit-panel').exists()).toBe(true)
  })

  it('v2.detail.editDisabledTip 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.detail.editDisabledTip'), 'zh-CN 缺少 editDisabledTip').toBeDefined()
    expect(dig(enUS, 'v2.detail.editDisabledTip'), 'en-US 缺少 editDisabledTip').toBeDefined()
  })
})

// ── E 遮蔽横幅 ─────────────────────────────────────────────────────────────

describe('S13-U7-E — 遮蔽横幅 dtl-shadow（certain 红 / possible 琥珀；空数组不渲染）', () => {
  const warnings = [
    { route_id: '9', route_name: 'user_main', path: '/api/user/**', route_type: 'BACKEND', level: 'certain', message: '请求会被路由 user_main 先接走' },
    { route_id: '8', route_name: 'user_wild', path: '/api/user/**', route_type: 'BACKEND', level: 'possible', message: '路径与路由 user_wild 重叠' }
  ]

  it('shadow_warnings 非空 → dtl-shadow 渲染：逐条 dtl-shadow-{k} 带 data-level + message 原文 + 总结句（N=2）', async () => {
    mocks.listRoutes.mockResolvedValue([scgNode('r1', { shadow_warnings: warnings })])
    mocks.getRoute.mockResolvedValue(makeRouteDetail({ shadow_warnings: warnings }))
    const { wrapper } = await factory()
    const banner = byTestid(wrapper, 'dtl-shadow')
    expect(banner.exists()).toBe(true)
    const items = wrapper.findAll('[data-testid^="dtl-shadow-"]')
    expect(items.length).toBeGreaterThanOrEqual(2)
    expect(byTestid(wrapper, 'dtl-shadow-0').attributes('data-level')).toBe('certain')
    expect(byTestid(wrapper, 'dtl-shadow-0').text()).toContain('请求会被路由 user_main 先接走')
    expect(byTestid(wrapper, 'dtl-shadow-1').attributes('data-level')).toBe('possible')
    expect(byTestid(wrapper, 'dtl-shadow-1').text()).toContain('路径与路由 user_wild 重叠')
    expect(banner.text()).toContain('2')
    expect(banner.text()).toContain('先接走')
  })

  it('shadow_warnings 空数组 → dtl-shadow 不渲染（零渲染，不摆假警报）', async () => {
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'dtl-shadow').exists()).toBe(false)
  })
})
