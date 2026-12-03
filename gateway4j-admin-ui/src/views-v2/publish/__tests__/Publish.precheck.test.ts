/**
 * S13-U9-T：发布页——标题显示路由名 + 禁用原因可见 + 发布前检查（契约 §11 S13-U9）。
 *
 * 现状（侦察结论，固化）：
 * - pub-head-route 显示裸路由 id（无路由名/元信息）；
 * - pub-publish-btn 在 !hasDesc || publishing 时 disabled，但按钮旁无任何可见原因；
 * - 无发布前检查：定义串合法性 / 生效条件 / 遮蔽 / 上游可达性全靠发布后踩坑。
 *
 * ── mock 面 ─────────────────────────────────────────────────────────────
 * 本文件完整 mock getRoute / scgValidate / scgShadowCheck（S13-B3/U4/U5 数据面）。
 * 既有 3 个 Publish 测试（Publish.test.ts / Publish.sync.test.ts / Publish.load-failure.test.ts）
 * 的 @/api/routes mock 只有 4 个成员、不含上述三个——Publish.vue 静态 import 这三个名字，
 * 调用即抛「No 'getRoute' export is defined on the mock」，必须全部落在调用点的 try/catch 里
 * （与 Detail.vue loadScgDetail「旧 mock 缺成员 TypeError 被吞」同法），保证旧 mock 面零改动。
 *
 * ── A) 页头 ─────────────────────────────────────────────────────────────
 * pub-head-route：路由名（route_name）；旁边等宽小字 pub-head-id 显示 id；
 * 元信息胶囊 pub-head-meta：pub-head-type / pub-head-env / pub-head-status / pub-head-path。
 * getRoute 404（BusinessError 10601/10400，Detail.vue isRouteNotFound 同口径）→ 沿用既有
 * not-found 口径：不出错误条，页头回落显示 id（版本区行为不变）。
 * getRoute 其它失败 → 页头回落显示 id + pub-head-error（LoadErrorBar，可重试），
 * 只影响页头，不影响下方版本/表单区。
 *
 * ── B) 禁用原因 ─────────────────────────────────────────────────────────
 * 容器 pub-publish-disabled-reason（有原因才渲染），逐条 pub-publish-disabled-reason-{i}：
 * 无变更说明 →「须填写变更说明」（已填则消失）；路由状态非 DRAFT/OFFLINE →
 * 「当前状态不可发布（{状态}）」（可发布集以后端口径为准：RouteService.publishRoute
 * !DRAFT && !OFFLINE → 10605，实播裁决——OFFLINE 可重发布、CHANGING/PUBLISHED 禁）；
 * 检查有失败项 →「有 {n} 项检查未通过，见下方发布前检查」；
 * 检查进行中 →「发布前检查进行中…」（仅说明，不阻止）。多原因并列、按序索引。
 *
 * ── C) 发布前检查 pub-precheck ───────────────────────────────────────────
 * 四项 pub-precheck-{definitions|effective|shadow|upstream}，data-state ∈
 * pass|warn|fail|skipped|error；总结 pub-precheck-summary「X 项通过，Y 项提醒，Z 项未通过」
 * （接口失败另有「{n} 项检查不可用」）；重新检查 pub-precheck-refresh；error 项行内重试
 * pub-precheck-{key}-retry。裁决两处（固化）：
 * ① 「无路径且无谓词 → 失败」只作用于 BACKEND——DISPATCH 的匹配条件是分发条件（不在
 *    SCG 谓词里），无 path 无谓词属常态，按「DISPATCH 无任何条件」走提醒级（children+谓词
 *    都为空才提醒；树节点拿不到 → skipped 不造数）；
 * ② 任一接口失败 → 该项 error：诊断不可用 ≠ 配置有问题，不阻止发布（总结行如实计不可用数）。
 * 任一 fail → 发布按钮 disabled；只有 warn/pass → 可发布（变更说明仍必填）。
 *
 * ── i18n key 全表（v2.publish.*，zh/en 同步加，铁律 6；34 个）────────────
 * errorRouteLoad / reasonNeedDesc / reasonStatus / reasonChecks / precheckTitle /
 * precheckRefresh / precheckRunning / precheckSummary / precheckUnavailable /
 * precheckItemDefs / precheckItemEffective / precheckItemShadow / precheckItemUpstream /
 * precheckSkippedNoMeta / precheckDefsEmpty / precheckDefAllOk / precheckDefInvalid /
 * precheckDefUnknown / precheckDefUnsupported / precheckDefMsg / precheckDefSuggestion /
 * precheckDefAlternative / precheckEffNoMatch / precheckEffNoUpstream / precheckEffPass /
 * precheckEffDispatchNoCond / precheckEffDispatchOk / precheckEffDispatchUnknown /
 * precheckShadowPass / precheckUpstreamOk / precheckUpstreamUnreachable /
 * precheckUpstreamUnknown / precheckItemError / metaTypeBackend / metaTypeDispatch
 * （共 35）+ 沿用 common.retry 与 v2.routes 的 status 既有 key（不重列）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { BusinessError } from '@/api/http'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  publishRoute: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRoute: vi.fn(),
  scgValidate: vi.fn(),
  scgShadowCheck: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  publishRoute: mocks.publishRoute,
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff,
  getRoute: mocks.getRoute,
  scgValidate: mocks.scgValidate,
  scgShadowCheck: mocks.scgShadowCheck
}))
vi.mock('@/api/v2', () => ({ fetchTrafficSummary: mocks.fetchTrafficSummary }))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Publish from '@/views-v2/publish/Publish.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
/** 与 vue-i18n named 插值同口径：t('key', { n: 1 }) → 模板里 {n} 替换 */
const t = (key: string, params?: Record<string, unknown>) => {
  let s = String(dig(zhCN, key))
  if (params) {
    for (const [k, v] of Object.entries(params)) s = s.replaceAll(`{${k}}`, String(v))
  }
  return s
}

const NOW = 1793750400000

/** GET /v1/routes/{id} 实体（RouteDetail，S13-B1 起带 predicates/filters/environment） */
function makeDetail(over: Record<string, unknown> = {}) {
  return {
    id: 'r1', route_name: 'api_gateway', route_type: 'BACKEND', path: '/api/**',
    upstream_url: 'http://10.0.0.11:9001', status: 'DRAFT', sort_order: 0,
    environment: 'default', predicates: ['Header=X,1'], filters: ['StripPrefix=1'],
    metadata: '{}', shadow_warnings: [], config_version: '3', ...over
  }
}

/** scg-validate 合法回包：对入参逐条回 OK（顺序同入参谓词在前过滤器在后） */
function okValidate(payload: { predicates: string[]; filters: string[] }) {
  return {
    degraded: false,
    results: [
      ...payload.predicates.map((d) => ({ kind: 'predicate', definition: d, name: d.split('=')[0], status: 'OK' })),
      ...payload.filters.map((d) => ({ kind: 'filter', definition: d, name: d.split('=')[0], status: 'OK' }))
    ]
  }
}

function makeNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '1', created_at: 0, updated_at: 0, plugins: [], children: [], ...over
  }
}

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 84000, qps: 12, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 80000, c4xx: 3000, c5xx: 1000 },
    upstream: { reachable: true, latency_ms: 8 }, source: 'prometheus', quantile_fallback: false, ...over
  }
}

function makeVersion(v: string) {
  return {
    id: `ver-${v}`, route_id: 'r1', config_version: v,
    change_type: v === 'v1' ? 'CREATE' : 'PUBLISH',
    snapshot_data: {}, change_description: null, actor: 'admin', published_at: NOW
  }
}

function defaultNodes() {
  return [
    makeNode('r1', { route_type: 'DISPATCH', upstream_url: '', path: '', predicates: [], filters: [] })
  ]
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/publish/:id', component: Publish as any },
      { path: '/v2/routes', component: stub },
      { path: '/v2/routes/:id/detail', component: stub },
      { path: '/v2/routes/tree/:id', component: stub }
    ]
  })
  await router.push('/v2/publish/r1')
  await router.isReady()
  const wrapper = mount(Publish, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const byTestid = (w: VueWrapper<any>, sel: string) => w.find(`[data-testid="${sel}"]`)
const stateOf = (w: VueWrapper<any>, key: string) => byTestid(w, `pub-precheck-${key}`).attributes('data-state')

/** 填变更说明（避开「须填写变更说明」原因，专测其它原因/放行语义） */
async function fillDesc(wrapper: VueWrapper<any>) {
  await byTestid(wrapper, 'pub-desc-input').setValue('灰度全量')
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue(defaultNodes())
  mocks.publishRoute.mockReset().mockResolvedValue({})
  mocks.getRouteVersions.mockReset().mockResolvedValue([makeVersion('v3'), makeVersion('v1')])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([])
  mocks.getRoute.mockReset().mockResolvedValue(makeDetail())
  mocks.scgValidate.mockReset().mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okValidate(payload))
  mocks.scgShadowCheck.mockReset().mockResolvedValue({ warnings: [] })
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([makeTraffic('r1')])
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n key 全表双语存在（铁律 6）─────────────────────────────────────────

const KEYS = ['errorRouteLoad', 'metaTypeBackend', 'metaTypeDispatch', 'reasonNeedDesc', 'reasonStatus', 'reasonChecks', 'precheckTitle',
  'precheckRefresh', 'precheckRunning', 'precheckSummary', 'precheckUnavailable',
  'precheckItemDefs', 'precheckItemEffective', 'precheckItemShadow', 'precheckItemUpstream',
  'precheckSkippedNoMeta', 'precheckDefsEmpty', 'precheckDefAllOk', 'precheckDefInvalid',
  'precheckDefUnknown', 'precheckDefUnsupported', 'precheckDefMsg', 'precheckDefSuggestion',
  'precheckDefAlternative', 'precheckEffNoMatch', 'precheckEffNoUpstream', 'precheckEffPass',
  'precheckEffDispatchNoCond', 'precheckEffDispatchOk', 'precheckEffDispatchUnknown',
  'precheckShadowPass', 'precheckUpstreamOk', 'precheckUpstreamUnreachable',
  'precheckUpstreamUnknown', 'precheckItemError']
  .map((k) => `v2.publish.${k}`)

describe('v2 publish precheck — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── A) 页头：路由名 + id + 元信息 ─────────────────────────────────────────

describe('S13-U9 A — 页头显示路由名与元信息', () => {
  it('getRoute 成功 → pub-head-route 显示路由名、pub-head-id 显示 id、pub-head-meta 四胶囊（类型/环境/状态/path）', async () => {
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-head-route').text()).toBe('api_gateway')
    expect(byTestid(wrapper, 'pub-head-id').text()).toBe('r1')
    const meta = byTestid(wrapper, 'pub-head-meta')
    expect(meta.exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-head-type').text()).toBe(t('v2.publish.metaTypeBackend'))
    expect(byTestid(wrapper, 'pub-head-env').text()).toBe('default')
    expect(byTestid(wrapper, 'pub-head-status').text()).toBe(t('v2.routes.statusDraft'))
    expect(byTestid(wrapper, 'pub-head-path').text()).toBe('/api/**')
  })

  it('getRoute 失败（非 404）→ 页头回落显示 id + pub-head-error 可重试；重试成功恢复路由名与检查；下方表单区不受影响', async () => {
    mocks.getRoute.mockRejectedValueOnce(new Error('network down'))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-head-route').text()).toBe('r1')
    expect(byTestid(wrapper, 'pub-head-id').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-head-meta').exists()).toBe(false)
    const err = byTestid(wrapper, 'pub-head-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.publish.errorRouteLoad'))
    expect(err.attributes('role')).toBe('alert')
    expect(byTestid(wrapper, 'pub-publish-form').exists(), '页头失败不影响下方表单区').toBe(true)
    // meta 缺失期间 definitions/effective 显式 skipped（路由信息不可用）
    expect(stateOf(wrapper, 'definitions')).toBe('skipped')
    expect(stateOf(wrapper, 'effective')).toBe('skipped')
    mocks.getRoute.mockResolvedValueOnce(makeDetail())
    await byTestid(wrapper, 'pub-head-error-retry').trigger('click')
    await flushPromises()
    expect(byTestid(wrapper, 'pub-head-error').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-head-route').text()).toBe('api_gateway')
    // meta 恢复后检查自动补跑：skip 的两项转 pass
    expect(stateOf(wrapper, 'definitions')).toBe('pass')
    expect(stateOf(wrapper, 'effective')).toBe('pass')
  })

  it('getRoute 404（BusinessError 10601）→ 沿用 not-found 口径：页头回落显示 id，不出 pub-head-error', async () => {
    mocks.getRoute.mockRejectedValueOnce(new BusinessError(10601, 'route not found'))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-head-route').text()).toBe('r1')
    expect(byTestid(wrapper, 'pub-head-error').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-publish-form').exists()).toBe(true)
  })
})

// ── B) 禁用原因可见 ────────────────────────────────────────────────────────

describe('S13-U9 B — 发布按钮禁用原因可见', () => {
  it('无变更说明 → reason-0「须填写变更说明」；填了之后该原因消失', async () => {
    const { wrapper } = await factory()
    const reasons = byTestid(wrapper, 'pub-publish-disabled-reason')
    expect(reasons.exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-publish-disabled-reason-0').text()).toContain(t('v2.publish.reasonNeedDesc'))
    await fillDesc(wrapper)
    const left = wrapper.findAll('[data-testid^="pub-publish-disabled-reason-"]')
      .filter((r) => r.text().includes(t('v2.publish.reasonNeedDesc')))
    expect(left.length, '已填变更说明后「须填写变更说明」应消失').toBe(0)
  })

  it('OFFLINE 可发布（后端口径）：无状态原因、desc 已填按钮可点', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ status: 'OFFLINE' }))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    await flushPromises()
    const match = wrapper.findAll('[data-testid^="pub-publish-disabled-reason-"]')
      .find((r) => r.text().includes(t('v2.publish.reasonStatus', { status: t('v2.routes.statusOffline') })))
    expect(match, 'OFFLINE 不应出现状态原因').toBeUndefined()
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
    await byTestid(wrapper, 'pub-publish-btn').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).toHaveBeenCalledWith('r1', '灰度全量')
  })

  it('状态非 DRAFT/OFFLINE（CHANGING）→「当前状态不可发布（变更中）」且按钮 disabled', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ status: 'CHANGING' }))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    const match = wrapper.findAll('[data-testid^="pub-publish-disabled-reason-"]')
      .find((r) => r.text().includes(t('v2.publish.reasonStatus', { status: t('v2.routes.statusChanging') })))
    expect(match, '应出现状态原因').toBeTruthy()
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeDefined()
  })

  it('检查有失败项（INVALID）→「有 1 项检查未通过…」且按钮 disabled', async () => {
    mocks.scgValidate.mockImplementationOnce(async (p: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: okValidate(p).results.map((r, i) => (i === 0 ? { ...r, status: 'INVALID', message: '参数个数不符' } : r))
    }))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    const match = wrapper.findAll('[data-testid^="pub-publish-disabled-reason-"]')
      .find((r) => r.text().includes(t('v2.publish.reasonChecks', { n: 1 })))
    expect(match, '应出现检查未通过原因').toBeTruthy()
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeDefined()
  })

  it('检查进行中 →「发布前检查进行中…」只说明不阻止（desc 已填按钮可点）', async () => {
    mocks.scgValidate.mockImplementation(() => new Promise(() => {}))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    const match = wrapper.findAll('[data-testid^="pub-publish-disabled-reason-"]')
      .find((r) => r.text().includes(t('v2.publish.precheckRunning')))
    expect(match, '进行中说明应出现').toBeTruthy()
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
  })

  it('多原因并列：无说明 + CHANGING → reason-0=说明、reason-1=状态', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ status: 'CHANGING' }))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-publish-disabled-reason-0').text()).toContain(t('v2.publish.reasonNeedDesc'))
    expect(byTestid(wrapper, 'pub-publish-disabled-reason-1').text())
      .toContain(t('v2.publish.reasonStatus', { status: t('v2.routes.statusChanging') }))
  })

  it('全部就绪：desc 已填 + 检查全 pass → 无任何原因、按钮可点', async () => {
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    await flushPromises()
    expect(byTestid(wrapper, 'pub-publish-disabled-reason').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
  })
})

// ── C) 发布前检查四项 ──────────────────────────────────────────────────────

describe('S13-U9 C1 — 定义串校验', () => {
  it('入参合成 Path= + 实体谓词/过滤器；全部 OK → pass「{n} 条定义串全部合法」', async () => {
    const { wrapper } = await factory()
    expect(mocks.scgValidate).toHaveBeenCalled()
    const payload = mocks.scgValidate.mock.calls[0][0] as { predicates: string[]; filters: string[] }
    expect(payload.predicates).toEqual(['Path=/api/**', 'Header=X,1'])
    expect(payload.filters).toEqual(['StripPrefix=1'])
    expect(stateOf(wrapper, 'definitions')).toBe('pass')
    expect(byTestid(wrapper, 'pub-precheck-definitions').text())
      .toContain(t('v2.publish.precheckDefAllOk', { n: 3 }))
  })

  it('INVALID + UNSUPPORTED → fail；def-0/def-1 逐条列出（含 message/suggestion/alternative）', async () => {
    mocks.scgValidate.mockImplementationOnce(async (p: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: okValidate(p).results.map((r, i) => {
        if (i === 0) return { ...r, status: 'INVALID', message: '参数个数不符', suggestion: 'Header' }
        if (i === 2) return { ...r, status: 'UNSUPPORTED', alternative: '限流插件（rate-limit）' }
        return r
      })
    }))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'definitions')).toBe('fail')
    const def0 = byTestid(wrapper, 'pub-precheck-def-0')
    expect(def0.exists()).toBe(true)
    expect(def0.text()).toContain('Path=/api/**')
    expect(def0.text()).toContain(t('v2.publish.precheckDefInvalid', { definition: 'Path=/api/**' }))
    expect(def0.text()).toContain('参数个数不符')
    expect(def0.text()).toContain(t('v2.publish.precheckDefSuggestion', { name: 'Header' }))
    const def1 = byTestid(wrapper, 'pub-precheck-def-1')
    expect(def1.text()).toContain('StripPrefix=1')
    expect(def1.text()).toContain(t('v2.publish.precheckDefUnsupported', { definition: 'StripPrefix=1' }))
    expect(def1.text()).toContain('限流插件（rate-limit）')
    expect(byTestid(wrapper, 'pub-precheck-summary').text())
      .toContain(t('v2.publish.precheckSummary', { pass: 3, warn: 0, fail: 1 }))
  })

  it('只有 UNSUPPORTED → warn（提醒级，不阻止发布）', async () => {
    mocks.scgValidate.mockImplementationOnce(async (p: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: okValidate(p).results.map((r, i) => (i === 1 ? { ...r, status: 'UNSUPPORTED', alternative: '熔断插件' } : r))
    }))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    expect(stateOf(wrapper, 'definitions')).toBe('warn')
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
    expect(byTestid(wrapper, 'pub-precheck-summary').text())
      .toContain(t('v2.publish.precheckSummary', { pass: 3, warn: 1, fail: 0 }))
  })

  it('无任何定义串（无 path 无谓词无过滤器）→ skipped「没有可校验的定义串」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ path: '', predicates: [], filters: [] }))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'definitions')).toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-definitions').text()).toContain(t('v2.publish.precheckDefsEmpty'))
    expect(mocks.scgValidate).not.toHaveBeenCalled()
  })

  it('scgValidate 失败 → error + 行内重试；不阻止发布', async () => {
    mocks.scgValidate.mockRejectedValueOnce(new Error('diagnose down'))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    expect(stateOf(wrapper, 'definitions')).toBe('error')
    expect(byTestid(wrapper, 'pub-precheck-definitions-retry').exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-precheck-unavailable').text()).toContain(t('v2.publish.precheckUnavailable', { n: 1 }))
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
    await byTestid(wrapper, 'pub-precheck-definitions-retry').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'definitions')).toBe('pass')
  })
})

describe('S13-U9 C2 — 生效条件', () => {
  it('BACKEND 无路径无谓词 → fail「发布后该路由不会生效」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ path: '', predicates: [] }))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('fail')
    expect(byTestid(wrapper, 'pub-precheck-effective').text()).toContain(t('v2.publish.precheckEffNoMatch'))
  })

  it('BACKEND 缺 upstream_url → fail「缺少上游地址」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ upstream_url: '' }))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('fail')
    expect(byTestid(wrapper, 'pub-precheck-effective').text()).toContain(t('v2.publish.precheckEffNoUpstream'))
  })

  it('DISPATCH 有条件（children 2）→ pass「分发路由有 2 条后置路由」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', path: '', upstream_url: '', predicates: [], filters: [] }))
    mocks.listRoutes.mockResolvedValue([
      makeNode('r1', {
        route_type: 'DISPATCH', upstream_url: '', path: '',
        children: [makeNode('c1'), makeNode('c2')]
      })
    ])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('pass')
    expect(byTestid(wrapper, 'pub-precheck-effective').text())
      .toContain(t('v2.publish.precheckEffDispatchOk', { n: 2 }))
  })

  it('DISPATCH 无任何条件（children 0 且无谓词）→ warn「分发路由没有任何条件」（不阻止）', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', path: '', upstream_url: '', predicates: [], filters: [] }))
    mocks.listRoutes.mockResolvedValue([
      makeNode('r1', { route_type: 'DISPATCH', upstream_url: '', path: '', children: [] })
    ])
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    expect(stateOf(wrapper, 'effective')).toBe('warn')
    expect(byTestid(wrapper, 'pub-precheck-effective').text()).toContain(t('v2.publish.precheckEffDispatchNoCond'))
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
  })

  it('DISPATCH 树不可用（listRoutes 空）→ skipped「无法确定分发条件」不造数', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', path: '', upstream_url: '', predicates: [], filters: [] }))
    mocks.listRoutes.mockResolvedValue([])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-effective').text()).toContain(t('v2.publish.precheckEffDispatchUnknown'))
  })

  it('BACKEND 有路径 → pass「有生效条件」', async () => {
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('pass')
    expect(byTestid(wrapper, 'pub-precheck-effective').text()).toContain(t('v2.publish.precheckEffPass'))
  })
})

describe('S13-U9 C3 — 遮蔽检查', () => {
  it('certain + possible 告警 → warn，shadow-0/1 逐条（data-level + 后端 message 原文）', async () => {
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [
        { route_id: 'r0', route_name: 'wide', path: '/api/**', route_type: 'BACKEND', level: 'certain', message: '被 wide 遮蔽' },
        { route_id: 'r2', route_name: 'near', path: '/api/v2', route_type: 'BACKEND', level: 'possible', message: '与 near 重叠' }
      ]
    })
    const { wrapper } = await factory()
    expect(mocks.scgShadowCheck).toHaveBeenCalledWith({ route_id: 'r1' })
    expect(stateOf(wrapper, 'shadow')).toBe('warn')
    const s0 = byTestid(wrapper, 'pub-precheck-shadow-0')
    expect(s0.attributes('data-level')).toBe('certain')
    expect(s0.text()).toContain(t('v2.scg.u5ShadowCertain'))
    expect(s0.text()).toContain('被 wide 遮蔽')
    const s1 = byTestid(wrapper, 'pub-precheck-shadow-1')
    expect(s1.attributes('data-level')).toBe('possible')
    expect(s1.text()).toContain('与 near 重叠')
  })

  it('无告警 → pass「不会被其它路由遮蔽」', async () => {
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'shadow')).toBe('pass')
    expect(byTestid(wrapper, 'pub-precheck-shadow').text()).toContain(t('v2.publish.precheckShadowPass'))
  })

  it('scgShadowCheck 失败 → error + 行内重试；重试成功恢复 pass', async () => {
    mocks.scgShadowCheck.mockRejectedValueOnce(new Error('shadow down'))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'shadow')).toBe('error')
    expect(byTestid(wrapper, 'pub-precheck-shadow-retry').exists()).toBe(true)
    await byTestid(wrapper, 'pub-precheck-shadow-retry').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'shadow')).toBe('pass')
  })
})

describe('S13-U9 C4 — 上游可达性', () => {
  it('upstream.reachable=false → warn「上游当前不可达」', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue([makeTraffic('r1', { upstream: { reachable: false, latency_ms: null } })])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('warn')
    expect(byTestid(wrapper, 'pub-precheck-upstream').text()).toContain(t('v2.publish.precheckUpstreamUnreachable'))
  })

  it('行缺失 / degraded / upstream 缺 → skipped「未知」不提醒不阻止', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue([])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-upstream').text()).toContain(t('v2.publish.precheckUpstreamUnknown'))

    mocks.fetchTrafficSummary.mockResolvedValue([makeTraffic('r1', { degraded: true })])
    const w2 = await factory()
    expect(stateOf(w2.wrapper, 'upstream')).toBe('skipped')

    mocks.fetchTrafficSummary.mockResolvedValue([makeTraffic('r1', { upstream: null })])
    const w3 = await factory()
    expect(stateOf(w3.wrapper, 'upstream')).toBe('skipped')
  })

  it('traffic-summary 失败 → error + 行内重试，重试成功恢复', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('monitor down'))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('error')
    expect(byTestid(wrapper, 'pub-precheck-upstream-retry').exists()).toBe(true)
    await byTestid(wrapper, 'pub-precheck-upstream-retry').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'upstream')).toBe('pass')
  })
})

// ── D) 阻止语义 + 重新检查 ────────────────────────────────────────────────

describe('S13-U9 D — fail 阻止发布 / warn·error 不阻止 / 重新检查', () => {
  it('fail → desc 已填仍 disabled；「重新检查」后变 pass → 恢复可点', async () => {
    mocks.scgValidate.mockImplementation(async (p: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: okValidate(p).results.map((r, i) => (i === 0 ? { ...r, status: 'INVALID' } : r))
    }))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    expect(stateOf(wrapper, 'definitions')).toBe('fail')
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeDefined()
    mocks.scgValidate.mockImplementation(async (p: { predicates: string[]; filters: string[] }) => okValidate(p))
    await byTestid(wrapper, 'pub-precheck-refresh').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'definitions')).toBe('pass')
    expect(byTestid(wrapper, 'pub-publish-btn').attributes('disabled')).toBeUndefined()
  })

  it('warn（UNSUPPORTED + 遮蔽）不阻止：desc 已填可点，可正常走 publishRoute', async () => {
    mocks.scgValidate.mockImplementationOnce(async (p: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: okValidate(p).results.map((r, i) => (i === 1 ? { ...r, status: 'UNSUPPORTED' } : r))
    }))
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [{ route_id: 'r0', route_name: 'wide', path: '/api/**', level: 'possible', message: '重叠' }]
    })
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    await byTestid(wrapper, 'pub-publish-btn').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).toHaveBeenCalledWith('r1', '灰度全量')
  })

  it('error（诊断接口全挂）不阻止：仍可发布', async () => {
    mocks.scgValidate.mockRejectedValue(new Error('down'))
    mocks.scgShadowCheck.mockRejectedValue(new Error('down'))
    mocks.fetchTrafficSummary.mockRejectedValue(new Error('down'))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    expect(stateOf(wrapper, 'shadow')).toBe('error')
    expect(stateOf(wrapper, 'upstream')).toBe('error')
    await byTestid(wrapper, 'pub-publish-btn').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).toHaveBeenCalledWith('r1', '灰度全量')
  })
})

// ── S17-U1 D-3：发布页「生效条件」竞态（runPrecheck 须等影响面两源都落定）────────
// 缺陷（第四轮巡检 D-3）：runPrecheck 只等 loadTrafficRow，不等 loadImpact 的路由树装载；
// DISPATCH 首跑时 treeNode 还是 null → effective 恒 skipped「路由树不可用」，同屏「影响面
// 分析」稍后却显示「N 条后置」——同页自相矛盾。裁决：runPrecheck 等两个在途 promise 都
// 落定再跑四项检查；loadImpact 失败（树侧）时 effective 保持 skipped 但原因改
// 「影响面加载失败，无法确定分发条件」（不再说「路由树不可用」）。
describe('S17-U1 D-3 — 生效条件竞态（runPrecheck 等影响面落定再判）', () => {
  it('treeNode 装载悬停时 runPrecheck 不出结果（running 中、无总结）；resolve 后 effective 直接 pass「4 条后置」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', path: '', upstream_url: '', predicates: [], filters: [] }))
    let resolveTree!: (nodes: unknown[]) => void
    mocks.listRoutes.mockImplementation(
      () => new Promise((resolve) => { resolveTree = resolve })
    )
    const { wrapper } = await factory()
    // 其余各源（getRoute / traffic）已落定，但树未到 → 检查一轮整体未出（running 中、无总结）
    expect(byTestid(wrapper, 'pub-precheck-running').exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-precheck-summary').exists()).toBe(false)
    resolveTree([
      makeNode('r1', {
        route_type: 'DISPATCH', upstream_url: '', path: '',
        children: [makeNode('c1'), makeNode('c2'), makeNode('c3'), makeNode('c4')]
      })
    ])
    await flushPromises()
    // 树到位后一轮直出：effective pass「分发路由有 4 条后置路由」（不再需要「重新检查」）
    expect(byTestid(wrapper, 'pub-precheck-running').exists()).toBe(false)
    expect(stateOf(wrapper, 'effective')).toBe('pass')
    expect(byTestid(wrapper, 'pub-precheck-effective').text())
      .toContain(t('v2.publish.precheckEffDispatchOk', { n: 4 }))
    expect(byTestid(wrapper, 'pub-precheck-summary').exists()).toBe(true)
  })

  it('listRoutes reject（树侧失败）→ effective 保持 skipped，原因「影响面加载失败，无法确定分发条件」', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', path: '', upstream_url: '', predicates: [], filters: [] }))
    mocks.listRoutes.mockRejectedValue(new Error('tree down'))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'effective')).toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-effective').text())
      .toContain(t('v2.publish.precheckEffImpactFailed'))
    expect(byTestid(wrapper, 'pub-precheck-effective').text())
      .not.toContain(t('v2.publish.precheckEffDispatchUnknown'))
  })
})

// ── S21-F8 R5-4：发布成功 → 重拉路由元信息，头部状态徽标即时翻「已发布」─────────
// 旧实现 onPublish 成功后只 loadVersions()，routeMeta 不刷 → pub-head-status 仍「草稿」，
// 手动刷新页面才对。修法契约：publishRoute 成功后重拉 getRoute（复用 loadRouteMeta，
// 404/失败降级口径不变）；publish 失败分支不重拉。

describe('S21-F8 R5-4 — 发布成功后头部状态徽标刷新', () => {
  it('publish 成功 → getRoute 重拉（第二次调用），pub-head-status 草稿 → 已发布（不刷新页面）', async () => {
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-head-status').text()).toBe(t('v2.routes.statusDraft'))
    expect(mocks.getRoute).toHaveBeenCalledTimes(1)
    mocks.getRoute.mockResolvedValueOnce(makeDetail({ status: 'PUBLISHED' }))
    await fillDesc(wrapper)
    await byTestid(wrapper, 'pub-publish-btn').trigger('click')
    await flushPromises()
    expect(mocks.getRoute, '发布成功后应重拉路由元信息').toHaveBeenCalledTimes(2)
    expect(byTestid(wrapper, 'pub-head-status').text()).toBe(t('v2.routes.statusPublished'))
    wrapper.unmount()
  })

  it('publish 失败 → 不重拉元信息（getRoute 仍 1 次，徽标保持原状态）', async () => {
    mocks.publishRoute.mockRejectedValueOnce(new Error('downstream 500'))
    const { wrapper } = await factory()
    await fillDesc(wrapper)
    await byTestid(wrapper, 'pub-publish-btn').trigger('click')
    await flushPromises()
    expect(mocks.getRoute).toHaveBeenCalledTimes(1)
    expect(byTestid(wrapper, 'pub-head-status').text()).toBe(t('v2.routes.statusDraft'))
    wrapper.unmount()
  })
})
