/**
 * S13-U8【T/RED】：v2 路由列表页增强（契约 docs/ui-v2/实施契约.md §11 票拆 S13-U8 行）。
 * 先红是预期：五块能力均未实现，由 C 步落 List.vue（+ Detail.vue 的 ?edit=1 一行逻辑）后转绿。
 *
 * ── A 状态与健康拆列 ─────────────────────────────────────────────────────
 *   route-status 只显示生命周期状态（DRAFT/PUBLISHED/OFFLINE/CHANGING，既有徽标口径），
 *   不再被「上游不可达」盖住（侦察事实 5 缺陷修复：状态列不出现该文案）；
 *   route-health 四态：可达（绿，title=延迟 tooltip）/ 不可达（红）/ 降级（灰，
 *   title=degraded_reason，来自 traffic-summary 行级 degraded）/ 未知（无该行）。
 * DOM 契约：route-status / route-health（既有）不变；title 落 route-health 内的包裹 span。
 * ── B 谓词/过滤器标签 ───────────────────────────────────────────────────
 *   路径列下方一行小标签：route-pred-<id>（谓词名，definitionName 取名；Path 已在路径列
 *   不重复）/ route-filter-<id>（过滤器名）；title=定义串全文；各类超过 3 枚折成「+N」
 *   route-pred-more-<id> / route-filter-more-<id>；没有则整行不渲染；
 *   旧后端节点缺 predicates/filters 键按无处理。
 * ── C 遮蔽图标 ──────────────────────────────────────────────────────────
 *   shadow_warnings 非空的行在状态列旁出 route-shadow-<id>：data-level=certain|possible
 *   （certain 红 / possible 琥珀），title=各条 message 换行拼接；点击跳详情（横幅在那）。
 * ── D 悬停快捷操作 ──────────────────────────────────────────────────────
 *   行尾一组 qa-<action>-<id>：qa-detail / qa-try 恒在；qa-edit（仅 DRAFT|OFFLINE 且
 *   canEdit）→ /v2/routes/<id>/detail?edit=1；qa-publish（仅 DRAFT，复用发布链：confirm
 *   danger → bulkPublishRoutes([id]) → toast + 重拉）；qa-offline（仅 PUBLISHED，复用既有
 *   onOffline）。展开行行动卡保留不变（act-* 契约不回归，ScgTryEntries.test.ts 钉着）。
 * ── E「谁会接这个 URL」 ─────────────────────────────────────────────────
 *   表头上方工具条：lst-who-method（原生 select，jsdom 可驱动，缺省 GET）+ lst-who-input
 *   + lst-who-go → 动态 import routeSimulate({path,method})（裸 Map）：
 *   BACKEND 命中 → 结果条「{method} {path} → {route_name}」；DISPATCH 命中 → 点名解析
 *   resolved_target + 「经分发路由 {dispatch 名}」（resolved_target 缺失给显式文案）；
 *   未命中 → lst-who-none；接口失败 → lst-who-error + 重试（U1 口径：失败 ≠ 空态）；
 *   赢家行 route-row-<id> 加 data-winner="true" + 高亮样式，树折叠时展开其祖先并
 *   scrollIntoView（jsdom 无该 API，可选调用兜底）；输入变化即清结果与高亮。
 *   lst-who-debug → /v2/debug?mode=sim&path=…&method=…（U6 只预测模式）。
 * ── F Detail ?edit=1 ────────────────────────────────────────────────────
 *   Detail.vue 读 route.query.edit === '1' 且可编辑（canEdit + 非 PUBLISHED，openEdit 既有
 *   双保险）时自动 openEdit()；refresh 重拉不重复弹（仅首次装载落地一次）。
 *
 * i18n（v2.routes.* 追加，双语铁律 6）：healthDegraded / healthOkTip / whoTitle / whoMethod /
 *   whoPlaceholder / whoGo / whoError / whoNone / whoDebug / whoViaDispatch /
 *   whoDispatchNoTarget / shadowAria / qaPublishConfirm / qaPublishSuccess / qaPublishFailed
 * 既有 List 测试唯一改动：List.test.ts「上游不可达 → 状态徽章」一条（契约变化点，状态列
 *   不再显示该文案）；本文件外零改动。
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
  duplicateRoute: vi.fn(),
  offlineRoute: vi.fn(),
  deleteRoute: vi.fn(),
  publishRoute: vi.fn(),
  bulkPublishRoutes: vi.fn(),
  bulkOfflineRoutes: vi.fn(),
  bulkDeleteRoutes: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn(),
  getRoute: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  fetchRouteTimeseries: vi.fn(),
  getSyncStatus: vi.fn(),
  listAuditLogs: vi.fn(),
  routeSimulate: vi.fn(),
  // 真实链路集成用（V 实播修复①）：只桩 axios 实例，真 @/api/debug.routeSimulate + 真 envelope 跑通
  httpPost: vi.fn(),
  httpGet: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  duplicateRoute: mocks.duplicateRoute,
  offlineRoute: mocks.offlineRoute,
  deleteRoute: mocks.deleteRoute,
  publishRoute: mocks.publishRoute,
  bulkPublishRoutes: mocks.bulkPublishRoutes,
  bulkOfflineRoutes: mocks.bulkOfflineRoutes,
  bulkDeleteRoutes: mocks.bulkDeleteRoutes,
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff,
  getRouteSyncStatus: mocks.getRouteSyncStatus,
  getRoute: mocks.getRoute
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/api/misc', () => ({
  getSyncStatus: mocks.getSyncStatus,
  listAuditLogs: mocks.listAuditLogs
}))
// S13-U6 已封装的只预测接口（List 侧经动态 import 调用，U1 口径失败显式可重试）。
// 【陷阱记录】工厂里 importOriginal 会污染 List 的动态 import（首个动态 import 落到真模块、
// spy 零调用、真 routeSimulate 拿到刚 reset 的 httpPost=undefined → 假「未命中」）——
// 端到端用例改用 vi.importActual 在测试时取真模块（见 V 实播修复① 用例）。
vi.mock('@/api/debug', () => ({
  routeSimulate: mocks.routeSimulate
}))
// V 实播修复①：只替换 axios 实例（envelope/normalize/BusinessError 全保真）——
// 真实 route-simulate 是裸 Map 无信封，HTTP 层形状必须原样到位才能复现线上行为。
vi.mock('@/api/http', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/http')>()
  return {
    ...actual,
    // 只桩 post/get（route-simulate 仅用 post）；其余成员照抄真身，envelope 全保真
    http: { ...actual.http, post: mocks.httpPost, get: mocks.httpGet } as unknown as typeof actual.http
  }
})
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
// Detail 的 ?edit=1 用例：RouteEditForm stub（Detail.test.ts P4c-2 同款手法）
vi.mock('@/views-v2/routes/RouteEditForm.vue', () => ({
  default: { name: 'RouteEditFormStub', template: '<div data-testid="ref-form" />' }
}))

import List from '@/views-v2/routes/List.vue'
import Detail from '@/views-v2/routes/Detail.vue'
// 类型仅编译期使用（import type 运行时擦除，不触碰 vi.mock 工厂）
import type { BulkResult } from '@/api/routes'
import type { RouteSimulateResult } from '@/api/debug'
// 真 envelope（@/api/http mock 工厂保真透传）：端到端用例跑真信封/归一层
import { envelope as realEnvelope } from '@/api/http'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

// dig: 按点路径取 locale 值；undefined = key 缺失（List.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    environment: 'default', config_version: '1', created_at: 0, updated_at: 0,
    plugins: [], children: [], ...over
  }
}
function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 100, qps: 1, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 90, c4xx: 9, c5xx: 1 },
    upstream: { reachable: true, latency_ms: 8 },
    // S13-B5：降级标记（键恒在；读数据源失败 true + degraded_reason）
    degraded: false, degraded_reason: '',
    source: 'prometheus', quantile_fallback: false, ...over
  }
}

/** 默认夹具：健康四态四行 + 标签行 + 遮蔽两行 + 无装饰对照行 */
function enhNodes() {
  return [
    makeNode('r_ok', { route_name: 'ok_service' }),
    makeNode('r_bad', { route_name: 'bad_service' }),
    makeNode('r_deg', { route_name: 'deg_service' }),
    makeNode('r_draft', { route_name: 'draft_service', status: 'DRAFT' }),
    makeNode('r_defs', {
      route_name: 'def_service',
      predicates: ['Host=*.example.com', 'Method=GET,POST', 'Header=X-Req-ID,abc', 'Query=env,staging'],
      filters: ['StripPrefix=2', 'AddRequestHeader=X-Flag,true']
    }),
    makeNode('r_shadow', {
      route_name: 'shadow_service',
      shadow_warnings: [
        { route_id: 'r_shadow', route_name: 'shadow_service', path: '/api/shadow/**', route_type: 'BACKEND', level: 'certain', message: '被 api_gateway 的 /api/** 遮蔽，接不到流量' },
        { route_id: 'r_shadow', route_name: 'shadow_service', path: '/api/shadow/**', route_type: 'BACKEND', level: 'possible', message: '路径与 pay_gateway 可能重叠' }
      ]
    }),
    makeNode('r_shadow2', {
      route_name: 'shadow2_service',
      shadow_warnings: [
        { route_id: 'r_shadow2', route_name: 'shadow2_service', path: '/api/s2/**', route_type: 'BACKEND', level: 'possible', message: '路径与 api_gateway 可能重叠' }
      ]
    }),
    // 旧后端形态：节点不带 predicates/filters 键（undefined 按无处理）
    makeNode('r_plain', { route_name: 'plain_service' })
  ]
}
function enhTraffic() {
  return [
    makeTraffic('r_ok'),
    makeTraffic('r_bad', { upstream: { reachable: false, latency_ms: 0 } }),
    makeTraffic('r_deg', { upstream: null, degraded: true, degraded_reason: 'Prometheus 暂不可用，健康状态未探测' }),
    makeTraffic('r_draft', { upstream: null })
  ]
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes', component: List as any },
      { path: '/v2/debug', component: stub },
      { path: '/v2/publish/:id', component: stub },
      { path: '/v2/routes/canvas/:id', component: stub },
      { path: '/v2/routes/:id/detail', component: stub }
    ]
  })
  await router.push('/v2/routes')
  await router.isReady()
  const wrapper = mount(List, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

/** Detail ?edit=1 用例工厂（query 直接带在初始 push 上，Detail.test.ts factory 同构） */
async function detailFactory(query: Record<string, string>): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/:id/detail', component: Detail as any },
      { path: '/v2/routes', component: stub }
    ]
  })
  await router.push({ path: '/v2/routes/r1/detail', query })
  await router.isReady()
  const wrapper = mount(Detail, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const row = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="route-row-${id}"]`)
const cell = (w: VueWrapper<any>, id: string, name: string) => w.find(`[data-testid="route-row-${id}"] [data-testid="${name}"]`)
const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const rowDisplay = (w: VueWrapper<any>, id: string) => (row(w, id).element as HTMLElement).style.display

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue(enhNodes())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(enhTraffic())
  mocks.fetchRouteTimeseries.mockReset().mockResolvedValue({ source: 'prometheus', data_points: [] })
  mocks.canEdit.mockReturnValue(true)
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.toast.success.mockReset()
  mocks.toast.error.mockReset()
  mocks.toast.warning.mockReset()
  mocks.toast.info.mockReset()
  mocks.offlineRoute.mockReset().mockResolvedValue({ status: 'OFFLINE' })
  mocks.deleteRoute.mockReset().mockResolvedValue(undefined)
  const bulkEcho = (ids: string[]): BulkResult => ({ succeeded: ids.map((id) => ({ id })), failed: [] })
  mocks.bulkPublishRoutes.mockReset().mockImplementation(bulkEcho)
  mocks.bulkOfflineRoutes.mockReset().mockImplementation(bulkEcho)
  mocks.bulkDeleteRoutes.mockReset().mockImplementation(bulkEcho)
  mocks.routeSimulate.mockReset()
  mocks.httpPost.mockReset()
  mocks.httpGet.mockReset()
  // Detail 五源兜底（?edit=1 用例）
  mocks.getRouteVersions.mockReset().mockResolvedValue([])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([])
  mocks.getRouteSyncStatus.mockReset().mockResolvedValue(null)
  mocks.getRoute.mockReset().mockResolvedValue({ id: 'r1', route_name: 'r1_svc', status: 'DRAFT' })
  mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [], total: 0, size: 20, current: 1, pages: 1 })
})

// ═══════════ A 状态与健康拆列 ═══════════

const ENH_KEYS = ['healthDegraded', 'healthOkTip', 'whoTitle', 'whoMethod', 'whoPlaceholder', 'whoGo',
  'whoError', 'whoNone', 'whoDebug', 'whoViaDispatch', 'whoDispatchNoTarget', 'shadowAria',
  'qaPublishConfirm', 'qaPublishSuccess', 'qaPublishFailed'].map((k) => `v2.routes.${k}`)

describe('S13-U8 — i18n key 双语存在（铁律 6）', () => {
  it.each(ENH_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('S13-U8-A 状态与健康拆列', () => {
  it('上游不可达不再盖住状态列：route-status 只显示「已发布」，不可达信息只在健康列', async () => {
    const { wrapper } = await factory()
    const status = cell(wrapper, 'r_bad', 'route-status')
    expect(status.text()).toContain(t('v2.routes.statusPublished'))
    expect(status.text(), '状态列不得再出现「上游不可达」').not.toContain(t('v2.routes.upstreamUnreachable'))
    expect(cell(wrapper, 'r_bad', 'route-health').text()).toContain(t('v2.routes.healthBad'))
  })

  it('健康四态：可达带延迟 tooltip / 不可达 / 降级（title=degraded_reason）/ 未知', async () => {
    const { wrapper } = await factory()
    // 可达（绿）+ title 含探测延迟
    const ok = cell(wrapper, 'r_ok', 'route-health')
    expect(ok.text()).toContain(t('v2.routes.healthOk'))
    const okWrap = ok.find('span[title]')
    expect(okWrap.exists(), '可达健康应有 title tooltip').toBe(true)
    expect(okWrap.attributes('title')).toContain('8')
    // 不可达（红）
    expect(cell(wrapper, 'r_bad', 'route-health').text()).toContain(t('v2.routes.healthBad'))
    // 降级（灰）：label=降级，title=degraded_reason 原文
    const deg = cell(wrapper, 'r_deg', 'route-health')
    expect(deg.text()).toContain(t('v2.routes.healthDegraded'))
    const degWrap = deg.find('span[title]')
    expect(degWrap.exists(), '降级健康应有 title').toBe(true)
    expect(degWrap.attributes('title')).toContain('Prometheus 暂不可用')
    // 未知（traffic 无该行 → r_plain 无 summary）
    expect(cell(wrapper, 'r_plain', 'route-health').text()).toContain(t('v2.routes.healthUnknown'))
  })
})

// ═══════════ B 谓词/过滤器标签 ═══════════

describe('S13-U8-B 谓词/过滤器标签', () => {
  it('谓词名/过滤器名 chip + title=定义串全文；各类超过 3 枚折「+N」', async () => {
    const { wrapper } = await factory()
    // 谓词 4 枚 → 前 3 枚 route-pred-r_defs + route-pred-more-r_defs（+1）
    const preds = wrapper.findAll('[data-testid="route-pred-r_defs"]')
    expect(preds.length, '谓词只示前 3 枚').toBe(3)
    expect(preds[0].text()).toBe('Host')
    expect(preds[1].text()).toBe('Method')
    expect(preds[2].text()).toBe('Header')
    expect(preds[0].attributes('title'), 'chip title=定义串全文').toBe('Host=*.example.com')
    const more = one(wrapper, 'route-pred-more-r_defs')
    expect(more.exists()).toBe(true)
    expect(more.text()).toContain('+1')
    // 过滤器 2 枚 → 全示，无 more
    const filters = wrapper.findAll('[data-testid="route-filter-r_defs"]')
    expect(filters.length).toBe(2)
    expect(filters[0].text()).toBe('StripPrefix')
    expect(filters[0].attributes('title')).toBe('StripPrefix=2')
    expect(one(wrapper, 'route-filter-more-r_defs').exists()).toBe(false)
  })

  it('Path= 不重复出现在标签里（路径列已有）；无谓词/过滤器行整行不渲染', async () => {
    mocks.listRoutes.mockResolvedValue([
      makeNode('rp', { predicates: ['Path=/api/x/**', 'Method=POST'], filters: [] }),
      makeNode('rn', { predicates: [], filters: [] })
    ])
    const { wrapper } = await factory()
    const names = wrapper.findAll('[data-testid="route-pred-rp"]').map((c) => c.text())
    expect(names, 'Path 不重复').not.toContain('Path')
    expect(names).toEqual(['Method'])
    expect(one(wrapper, 'route-pred-more-rp').exists()).toBe(false)
    expect(one(wrapper, 'route-filter-rn').exists(), '空数组行不渲染过滤器 chip').toBe(false)
    expect(one(wrapper, 'route-pred-rn').exists()).toBe(false)
  })

  it('旧后端节点缺 predicates/filters 键 → 按无处理（不渲染、不报错）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'route-pred-r_plain').exists()).toBe(false)
    expect(one(wrapper, 'route-filter-r_plain').exists()).toBe(false)
    expect(row(wrapper, 'r_plain').exists()).toBe(true)
  })
})

// ═══════════ C 遮蔽图标 ═══════════

describe('S13-U8-C 遮蔽图标', () => {
  it('certain 优先：data-level=certain + title=各条 message 换行拼接', async () => {
    const { wrapper } = await factory()
    const icon = one(wrapper, 'route-shadow-r_shadow')
    expect(icon.exists()).toBe(true)
    expect(icon.attributes('data-level')).toBe('certain')
    expect(icon.attributes('title')).toContain('被 api_gateway 的 /api/** 遮蔽，接不到流量')
    expect(icon.attributes('title')).toContain('路径与 pay_gateway 可能重叠')
    expect(icon.attributes('title')).toContain('\n')
  })

  it('仅 possible → data-level=possible；无 shadow_warnings 行不渲染图标', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'route-shadow-r_shadow2').attributes('data-level')).toBe('possible')
    expect(one(wrapper, 'route-shadow-r_ok').exists()).toBe(false)
    expect(one(wrapper, 'route-shadow-r_plain').exists()).toBe(false)
  })

  it('点击遮蔽图标 → 跳详情页（横幅在那）且不触发行展开', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'route-shadow-r_shadow').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/r_shadow/detail')
    expect(one(wrapper, 'route-detail-r_shadow').exists(), '图标点击不得触发行详情展开').toBe(false)
  })
})

// ═══════════ D 悬停快捷操作 ═══════════

describe('S13-U8-D 悬停快捷操作（qa-* 按状态出现）', () => {
  it('DRAFT 行：detail/try/edit/publish 有，offline 无', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'qa-detail-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-try-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-edit-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-publish-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-offline-r_draft').exists()).toBe(false)
  })

  it('PUBLISHED 行：detail/try/offline 有，edit/publish 无', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'qa-detail-r_ok').exists()).toBe(true)
    expect(one(wrapper, 'qa-try-r_ok').exists()).toBe(true)
    expect(one(wrapper, 'qa-edit-r_ok').exists()).toBe(false)
    expect(one(wrapper, 'qa-publish-r_ok').exists()).toBe(false)
    expect(one(wrapper, 'qa-offline-r_ok').exists()).toBe(true)
  })

  it('OFFLINE 行：edit/publish 有（后端 publishRoute 允许 DRAFT/OFFLINE，下线可直接重发布），offline 无', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('o1', { route_name: 'off_svc', status: 'OFFLINE' })])
    const { wrapper } = await factory()
    expect(one(wrapper, 'qa-detail-o1').exists()).toBe(true)
    expect(one(wrapper, 'qa-try-o1').exists()).toBe(true)
    expect(one(wrapper, 'qa-edit-o1').exists()).toBe(true)
    expect(one(wrapper, 'qa-publish-o1').exists(), 'OFFLINE 应有悬停发布（重发布）').toBe(true)
    expect(one(wrapper, 'qa-offline-o1').exists()).toBe(false)
  })

  it('qa-publish 对 OFFLINE 复用发布链：confirm(danger) → bulkPublishRoutes([id]) → toast + 重拉', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('o1', { route_name: 'off_svc', status: 'OFFLINE' })])
    const { wrapper } = await factory()
    const before = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'qa-publish-o1').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: expect.stringContaining(t('v2.routes.qaPublishConfirm').split('{name}')[0])
    }))
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledWith(['o1'])
    expect(mocks.toast.success).toHaveBeenCalledWith(expect.stringContaining('off_svc'))
    expect(mocks.listRoutes.mock.calls.length).toBeGreaterThan(before)
  })

  it('CHANGING 行：仅 detail/try（写动作全不适用，与展开卡门禁同口径）', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('c1', { route_name: 'chg', status: 'CHANGING' })])
    const { wrapper } = await factory()
    expect(one(wrapper, 'qa-detail-c1').exists()).toBe(true)
    expect(one(wrapper, 'qa-try-c1').exists()).toBe(true)
    expect(one(wrapper, 'qa-edit-c1').exists()).toBe(false)
    expect(one(wrapper, 'qa-publish-c1').exists()).toBe(false)
    expect(one(wrapper, 'qa-offline-c1').exists()).toBe(false)
  })

  it('canEdit=false：写动作全不渲染（只读导航保留）', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'qa-detail-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-try-r_draft').exists()).toBe(true)
    expect(one(wrapper, 'qa-edit-r_draft').exists()).toBe(false)
    expect(one(wrapper, 'qa-publish-r_draft').exists()).toBe(false)
    expect(one(wrapper, 'qa-offline-r_ok').exists()).toBe(false)
  })

  it('qa-edit → /v2/routes/{id}/detail?edit=1', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'qa-edit-r_draft').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/r_draft/detail')
    expect(router.currentRoute.value.query.edit).toBe('1')
  })

  it('qa-offline 复用既有下线链：confirm(danger) → offlineRoute(id) → toast + 重拉', async () => {
    const { wrapper } = await factory()
    const before = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'qa-offline-r_ok').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.offlineRoute).toHaveBeenCalledTimes(1)
    expect(mocks.offlineRoute).toHaveBeenCalledWith('r_ok')
    expect(mocks.toast.success).toHaveBeenCalledWith(t('v2.routes.offlineSuccess'))
    expect(mocks.listRoutes.mock.calls.length).toBeGreaterThan(before)
  })

  it('qa-publish 复用发布链：confirm(danger) → bulkPublishRoutes([id]) → toast + 重拉', async () => {
    const { wrapper } = await factory()
    const before = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'qa-publish-r_draft').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: expect.stringContaining(t('v2.routes.qaPublishConfirm').split('{name}')[0])
    }))
    expect(mocks.bulkPublishRoutes, '悬停发布复用既有 bulk 端点').toHaveBeenCalledTimes(1)
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledWith(['r_draft'])
    expect(mocks.toast.success).toHaveBeenCalledWith(expect.stringContaining('draft_service'))
    expect(mocks.listRoutes.mock.calls.length).toBeGreaterThan(before)
  })
})

// ═══════════ E「谁会接这个 URL」 ═══════════

/** 只预测返回形状（RouteSimulateResult 最小面；plugins/request 恒在） */
function simResult(over: Record<string, unknown> = {}): RouteSimulateResult {
  return {
    matched: false,
    route: null,
    evaluated: [],
    plugins: { global_pre: [], route: [], global_post: [] },
    request: { path: '/api/user/1', method: 'GET' },
    ...over
  } as RouteSimulateResult
}

describe('S13-U8-E 谁会接这个 URL', () => {
  it('BACKEND 命中：结果条点名赢家 + 赢家行 data-winner="true"，其余行无', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**', upstream_url: 'http://10.0.0.11:9001' },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ path: '/api/user/1', method: 'GET' }))
    const res = one(wrapper, 'lst-who-result')
    expect(res.exists()).toBe(true)
    expect(res.text()).toContain('GET /api/user/1')
    expect(res.text()).toContain('ok_service')
    expect(one(wrapper, 'lst-who-none').exists()).toBe(false)
    expect(row(wrapper, 'r_ok').attributes('data-winner')).toBe('true')
    expect(row(wrapper, 'r_bad').attributes('data-winner')).toBeUndefined()
    // 调试台链接：U6 只预测模式 + 原样入参（编码形态不锁死，键必在）
    const dbg = one(wrapper, 'lst-who-debug')
    expect(dbg.exists()).toBe(true)
    expect(dbg.attributes('href')).toContain('/v2/debug')
    expect(dbg.attributes('href')).toContain('mode=sim')
    expect(dbg.attributes('href')).toContain('path=')
    expect(dbg.attributes('href')).toContain('method=GET')
  })

  it('DISPATCH 命中：点名解析目标 + 「经分发路由」+ 高亮分发路由行', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' } },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    mocks.listRoutes.mockResolvedValue([
      makeNode('r_disp', { route_name: 'api_gateway', route_type: 'DISPATCH', upstream_url: '' }),
      makeNode('r_ok', { route_name: 'ok_service' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    const res = one(wrapper, 'lst-who-result')
    expect(res.exists()).toBe(true)
    expect(res.text()).toContain('ok_service')
    expect(res.text()).toContain('api_gateway')
    expect(res.text()).toContain(t('v2.routes.whoViaDispatch').replace('{name}', 'api_gateway'))
    expect(row(wrapper, 'r_disp').attributes('data-winner')).toBe('true')
  })

  it('未命中：lst-who-none + 全行无 data-winner', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult())
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/nope/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'lst-who-result').exists()).toBe(true)
    expect(one(wrapper, 'lst-who-none').text()).toContain(t('v2.routes.whoNone'))
    expect(row(wrapper, 'r_ok').attributes('data-winner')).toBeUndefined()
  })

  it('未命中必须带调试台链接（当前 method/path 原样带上）', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult())
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-method').setValue('POST')
    await one(wrapper, 'lst-who-input').setValue('/nothing/here')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    const dbg = one(wrapper, 'lst-who-debug')
    expect(dbg.exists()).toBe(true)
    expect(dbg.attributes('href')).toContain('mode=sim')
    expect(dbg.attributes('href')).toContain('method=POST')
    expect(dbg.attributes('href')).toContain('path=')
  })

  it('V 实播修复① 真实返回形状端到端：真 routeSimulate + 真 envelope（仅桩 http.post）→ matched=false 渲染 lst-who-none', async () => {
    // 后端真身（RouteSimulateService.simulate，裸 Map 无信封；evaluated 每项带
    // predicates/filters/registered/note）——2026-11-27 实拍 POST /nothing/here：
    // {"matched":false,"route":null,"evaluated":[…],"plugins":{…},"request":{…}}
    mocks.httpPost.mockResolvedValue({
      matched: false,
      route: null,
      evaluated: [
        {
          route_id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', registered: true,
          matched: false, path_matched: false,
          predicates: [{ definition: 'Path=/api/r_ok/**', matched: false }], filters: ['StripPrefix=2']
        },
        {
          route_id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', registered: true,
          matched: false, predicates: [{ definition: 'Path=/api/**', matched: true }],
          note: 'DISPATCH 条件未命中'
        }
      ],
      plugins: { global_pre: [], route: [], global_post: [] },
      request: { path: '/nothing/here', method: 'POST' }
    })
    mocks.routeSimulate.mockImplementation((payload) => {
      // 真 envelope（真 http.ts 的信封/归一层），载荷落在桩 httpPost 上——
      // 与真 debug.routeSimulate(envelope(http.post(...))) 同链路（仅省 3 行包装）
      return realEnvelope(mocks.httpPost('/v1/monitor/route-simulate', payload))
    })
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-method').setValue('POST')
    await one(wrapper, 'lst-who-input').setValue('/nothing/here')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ path: '/nothing/here', method: 'POST' }))
    expect(mocks.httpPost).toHaveBeenCalledTimes(1)
    // 无信封裸 Map 不得误入错误分支——未命中必须落「没有路由会接住这个 URL」
    expect(one(wrapper, 'lst-who-error').exists()).toBe(false)
    expect(one(wrapper, 'lst-who-result').exists()).toBe(true)
    expect(one(wrapper, 'lst-who-none').text()).toContain(t('v2.routes.whoNone'))
    expect(one(wrapper, 'lst-who-debug').attributes('href')).toContain('method=POST')
    for (const r of await wrapper.findAll('[data-testid^="route-row-"]')) {
      expect(r.attributes('data-winner')).toBeUndefined()
    }
  })

  it('V 实播修复② DISPATCH 命中但 resolved_target=null：点名分发路由本身 + 显式说明，不渲染空白名', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: null, conditions: [] },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    mocks.listRoutes.mockResolvedValue([
      makeNode('r_disp', { route_name: 'api_gateway', route_type: 'DISPATCH', upstream_url: '' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    const res = one(wrapper, 'lst-who-result')
    expect(res.exists()).toBe(true)
    expect(res.text()).toContain('api_gateway')
    expect(res.text()).toContain(t('v2.routes.whoDispatchNoTarget'))
    expect(row(wrapper, 'r_disp').attributes('data-winner')).toBe('true')
  })

  it('路径为空：谁会接钮 disabled，点击不发请求（不静默无响应）', async () => {
    const { wrapper } = await factory()
    const go = one(wrapper, 'lst-who-go')
    expect(go.attributes('disabled')).toBeDefined()
    await go.trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).not.toHaveBeenCalled()
    expect(one(wrapper, 'lst-who-result').exists()).toBe(false)
    expect(one(wrapper, 'lst-who-error').exists()).toBe(false)
  })

  it('载荷异常（resolve 出 undefined/空）：落 lst-who-error 显式报错，不伪造「没有路由会接住」', async () => {
    mocks.routeSimulate.mockResolvedValue(undefined)
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'lst-who-error').exists()).toBe(true)
    expect(one(wrapper, 'lst-who-result').exists()).toBe(false)
    expect(one(wrapper, 'lst-who-none').exists()).toBe(false)
    expect(row(wrapper, 'r_ok').attributes('data-winner')).toBeUndefined()
  })

  it('接口失败：lst-who-error 显式出现，点重试成功出结果（U1 口径）', async () => {
    mocks.routeSimulate
      .mockRejectedValueOnce(new Error('网络抖动'))
      .mockResolvedValueOnce(simResult({
        matched: true,
        route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' },
        request: { path: '/api/user/1', method: 'GET' }
      }))
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'lst-who-error').exists(), '失败要显式').toBe(true)
    expect(one(wrapper, 'lst-who-result').exists()).toBe(false)
    await one(wrapper, 'lst-who-retry').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'lst-who-error').exists()).toBe(false)
    expect(one(wrapper, 'lst-who-result').text()).toContain('ok_service')
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(2)
  })

  it('输入变化即清结果与赢家高亮', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'lst-who-input').setValue('/api/user/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'lst-who-result').exists()).toBe(true)
    expect(row(wrapper, 'r_ok').attributes('data-winner')).toBe('true')
    await one(wrapper, 'lst-who-input').setValue('/other')
    expect(one(wrapper, 'lst-who-result').exists(), '输入变化清结果').toBe(false)
    expect(row(wrapper, 'r_ok').attributes('data-winner')).toBeUndefined()
  })

  it('树折叠时赢家祖先自动展开（scrollIntoView 在 jsdom 缺 API 下不炸）', async () => {
    mocks.listRoutes.mockResolvedValue([
      makeNode('rt', {
        route_name: 'dispatch_root', route_type: 'DISPATCH', upstream_url: '',
        children: [makeNode('rc', { route_name: 'child_backend' })]
      }),
      makeNode('solo', { route_name: 'solo_leaf' })
    ])
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'rc', route_name: 'child_backend', route_type: 'BACKEND', path: '/api/x/**' },
      request: { path: '/api/x/1', method: 'GET' }
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'tree-toggle-rt').trigger('click')
    expect(rowDisplay(wrapper, 'rc'), '前置：子行已被折叠隐藏').toBe('none')
    await one(wrapper, 'lst-who-input').setValue('/api/x/1')
    await one(wrapper, 'lst-who-go').trigger('click')
    await flushPromises()
    expect(row(wrapper, 'rc').exists()).toBe(true)
    expect(rowDisplay(wrapper, 'rc'), '赢家祖先应自动展开').not.toBe('none')
    expect(row(wrapper, 'rc').attributes('data-winner')).toBe('true')
  })
})

// ═══════════ F Detail ?edit=1 ═══════════

describe('S13-U8-F Detail ?edit=1 直达编辑态', () => {
  it('DRAFT + ?edit=1 → 装载完成自动进入编辑态（ref-form 渲染，无需点编辑钮）', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('r1', { route_name: 'draft_svc', status: 'DRAFT' })])
    const { wrapper } = await detailFactory({ edit: '1' })
    expect(wrapper.find('[data-testid="dtl-edit-panel"]').exists(), '编辑面板应已打开').toBe(true)
    expect(wrapper.find('[data-testid="ref-form"]').exists()).toBe(true)
  })

  it('PUBLISHED + ?edit=1 → 不自动进编辑（可编辑门禁，保持只读）', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('r1', { route_name: 'pub_svc', status: 'PUBLISHED' })])
    const { wrapper } = await detailFactory({ edit: '1' })
    expect(wrapper.find('[data-testid="dtl-edit-panel"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="ref-form"]').exists()).toBe(false)
  })
})

// ═══════════════ S17-U3 S-8：悬停快捷操作 FcTooltip ═══════════════
// 缺陷（第四轮巡检 S-8）：悬停快捷操作四个图标钮只有原生 title（延迟约 1s、无样式）。
// 裁决：按仓内惯例包 FcTooltip（content 与按钮 aria-label 同文案：详情/试一试/编辑/发布
// 或下线），原生 title 摘除避免双显（aria-label 保留给读屏）；testid 不变。
import FcTooltip from '@/components/overlay/FcTooltip.vue'

/** 取包住指定 testid 按钮的那个 FcTooltip 实例（按钮是 FcTooltip 的默认插槽） */
function tooltipOf(w: VueWrapper<any>, tid: string) {
  return w.findAllComponents(FcTooltip).find((tp) => tp.find(`[data-testid="${tid}"]`).exists())
}

describe('S17-U3 S-8 — 悬停快捷操作 FcTooltip（content 与 aria-label 同文案）', () => {
  it('DRAFT 行四个快捷钮（详情/试一试/编辑/发布）各自包 FcTooltip，content = aria-label 文案', async () => {
    const { wrapper } = await factory()
    for (const [tid, key] of [
      ['qa-detail-r_draft', 'v2.routes.actDetail'],
      ['qa-try-r_draft', 'v2.routes.actTry'],
      ['qa-edit-r_draft', 'common.edit'],
      ['qa-publish-r_draft', 'v2.routes.actPublish']
    ] as const) {
      const btn = one(wrapper, tid)
      expect(btn.exists(), `缺快捷钮 ${tid}`).toBe(true)
      const tip = tooltipOf(wrapper, tid)
      expect(tip, `${tid} 应包 FcTooltip`).toBeTruthy()
      expect(tip!.props('content')).toBe(t(key))
      // 原生 title 摘除（避免 FcTooltip + title 双显）；aria-label 保留
      expect(btn.attributes('title')).toBeUndefined()
      expect(btn.attributes('aria-label')).toBe(t(key))
    }
  })

  it('PUBLISHED 行的 qa-offline 同样包 FcTooltip（「发布或下线」第四钮按状态分流）', async () => {
    const { wrapper } = await factory()
    const btn = one(wrapper, 'qa-offline-r_ok')
    expect(btn.exists()).toBe(true)
    const tip = tooltipOf(wrapper, 'qa-offline-r_ok')
    expect(tip, 'qa-offline 应包 FcTooltip').toBeTruthy()
    expect(tip!.props('content')).toBe(t('v2.routes.actOffline'))
    expect(btn.attributes('title')).toBeUndefined()
  })
})
