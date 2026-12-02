import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S15-U3-T：发布前检查「上游可达性」行按需探测上游（契约 §13 S15-B3/U3 前端票）。
 *
 * 后端：POST /v1/routes/{id}/upstream-probe（读语义）→ 200 信封
 * {url, reachable, status_code, latency_ms, method:'HEAD'|'GET', checked_at, error}。
 * framework4j Long→String 约定：latency_ms / checked_at 是字符串，status_code 是数字 ——
 * 展示层必须 Number() 转（本文件②用 latency_ms:"12" 字符串钉）。
 *
 * 前端口径：
 *  - 仅「行缺失/降级 → skipped『未知』」（草稿、离线路由）时出钮 pub-probe-btn；不做自动探测；
 *  - 点 → 钮 disabled + aria-busy → 行 state running（枚举新增值）→ 结果容器 pub-probe-result：
 *    可达 pass「上游可达 · HEAD 200 · 12ms」；不可达 warn（不阻止发布）「上游不可达」+ error 原文；
 *  - 端点失败（网络/10001/10601/10100）→ 行 state error + 既有行内重试钮（pub-precheck-upstream-retry
 *    此时应重发探测而非重拉 traffic-summary）；
 *  - 结果出来后钮改文案「重新探测」可再点；已发布路由有 traffic 行不出钮（既有口径）；
 *  - 探测结果不影响「可发布」判定（upstream 永不 fail）。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  publishRoute: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRoute: vi.fn(),
  scgValidate: vi.fn(),
  scgShadowCheck: vi.fn(),
  probeRouteUpstream: vi.fn(),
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
  scgShadowCheck: mocks.scgShadowCheck,
  probeRouteUpstream: mocks.probeRouteUpstream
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
const t = (key: string, params?: Record<string, unknown>) => {
  let s = String(dig(zhCN, key))
  if (params) {
    for (const [k, v] of Object.entries(params)) s = s.replaceAll(`{${k}}`, String(v))
  }
  return s
}

function makeDetail(over: Record<string, unknown> = {}) {
  return {
    id: 'r1', route_name: 'api_gateway', route_type: 'BACKEND', path: '/api/**',
    upstream_url: 'http://10.0.0.11:9001', status: 'DRAFT', sort_order: 0,
    environment: 'default', predicates: ['Header=X,1'], filters: ['StripPrefix=1'],
    metadata: '{}', shadow_warnings: [], config_version: '3', ...over
  }
}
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
    snapshot_data: {}, change_description: null, actor: 'admin', published_at: 1793750400000
  }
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

/** 后端探测回包（Long→String 约定：latency_ms/checked_at 字符串、status_code 数字） */
function probePayload(over: Record<string, unknown> = {}) {
  return {
    url: 'http://10.0.0.11:9001/api/health', reachable: true, status_code: 200,
    latency_ms: '12', method: 'HEAD', checked_at: '1793750400000', error: null, ...over
  }
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([makeNode('r1')])
  mocks.publishRoute.mockReset().mockResolvedValue({})
  mocks.getRouteVersions.mockReset().mockResolvedValue([makeVersion('v3')])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([])
  mocks.getRoute.mockReset().mockResolvedValue(makeDetail())
  mocks.scgValidate.mockReset().mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okValidate(payload))
  mocks.scgShadowCheck.mockReset().mockResolvedValue({ warnings: [] })
  mocks.probeRouteUpstream.mockReset()
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
  mocks.canEdit.mockReturnValue(true)
})

describe('v2 publish — S15-U3 按需探测上游', () => {
  it('i18n key 双语存在（probeBtn / probeRetry / probeRunning / probeOk / probeUnreachable）', () => {
    for (const key of ['probeBtn', 'probeRetry', 'probeRunning', 'probeOk', 'probeUnreachable']) {
      expect(dig(zhCN, `v2.publish.${key}`), `zh-CN 缺 ${key}`).toBeDefined()
      expect(dig(enUS, `v2.publish.${key}`), `en-US 缺 ${key}`).toBeDefined()
    }
  })

  it('① 草稿（traffic 行缺失 → upstream skipped 未知）→ pub-probe-btn 可见；文案「探测上游」', async () => {
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('skipped')
    const btn = byTestid(wrapper, 'pub-probe-btn')
    expect(btn.exists(), 'skipped 未知时应出探测钮').toBe(true)
    expect(btn.text()).toContain(t('v2.publish.probeBtn'))
    expect(mocks.probeRouteUpstream, '不做自动探测：进页零调用').not.toHaveBeenCalled()
  })

  it('② 点探测 → 调 probeRouteUpstream(r1) 一次；可达 → pass + pub-probe-result 含「上游可达」与 12ms（latency_ms 字符串 Number 化）', async () => {
    mocks.probeRouteUpstream.mockResolvedValue(probePayload({ latency_ms: '12' }))
    const { wrapper } = await factory()
    await byTestid(wrapper, 'pub-probe-btn').trigger('click')
    await flushPromises()
    expect(mocks.probeRouteUpstream, '探测端点恰一次').toHaveBeenCalledTimes(1)
    expect(mocks.probeRouteUpstream).toHaveBeenCalledWith('r1')
    expect(stateOf(wrapper, 'upstream'), '可达 → pass').toBe('pass')
    const result = byTestid(wrapper, 'pub-probe-result')
    expect(result.exists(), '行内结果容器').toBe(true)
    expect(result.text()).toContain('上游可达')
    expect(result.text()).toContain('12ms')
    expect(result.text()).toContain('HEAD')
    expect(result.text()).toContain('200')
    // 结果出来后钮改「重新探测」可再点
    const btn = byTestid(wrapper, 'pub-probe-btn')
    expect(btn.text()).toContain(t('v2.publish.probeRetry'))
    expect(btn.attributes('disabled')).toBeUndefined()
  })

  it('③ 不可达 → warn（不阻止发布）+ pub-probe-result 含 error 原文 +「重新探测」', async () => {
    mocks.probeRouteUpstream.mockResolvedValue(probePayload({ reachable: false, status_code: null, error: 'Connection refused' }))
    const { wrapper } = await factory()
    await byTestid(wrapper, 'pub-probe-btn').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'upstream'), '不可达 → warn 口径（不 fail）').toBe('warn')
    expect(byTestid(wrapper, 'pub-probe-result').text()).toContain('上游不可达')
    expect(byTestid(wrapper, 'pub-probe-result').text()).toContain('Connection refused')
    expect(byTestid(wrapper, 'pub-probe-btn').text()).toContain(t('v2.publish.probeRetry'))
  })

  it('④ 端点 reject（10601）→ 行 state error + 既有行内重试钮；重试走探测（不重拉 traffic-summary）', async () => {
    mocks.probeRouteUpstream
      .mockRejectedValueOnce(new Error('route not found'))
      .mockResolvedValueOnce(probePayload())
    const { wrapper } = await factory()
    await byTestid(wrapper, 'pub-probe-btn').trigger('click')
    await flushPromises()
    expect(stateOf(wrapper, 'upstream'), '端点失败 → error').toBe('error')
    expect(byTestid(wrapper, 'pub-probe-btn').attributes('disabled'), '失败后钮回到可点态').toBeUndefined()
    // 既有行内重试钮（error 态样式）：此时点击应重发探测
    const calls = mocks.fetchTrafficSummary.mock.calls.length
    await byTestid(wrapper, 'pub-precheck-upstream-retry').trigger('click')
    await flushPromises()
    expect(mocks.probeRouteUpstream).toHaveBeenCalledTimes(2)
    expect(mocks.fetchTrafficSummary.mock.calls.length, '重试不重拉 traffic-summary').toBe(calls)
    expect(stateOf(wrapper, 'upstream')).toBe('pass')
  })

  it('⑤ 已发布路由有 traffic 行（upstream 数据在）→ 不出探测钮，既有口径不变', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue([makeTraffic('r1')])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('pass')
    expect(byTestid(wrapper, 'pub-probe-btn').exists(), '有真实监控数据不出钮').toBe(false)
    expect(byTestid(wrapper, 'pub-probe-result').exists()).toBe(false)
  })

  it('⑥ S16-U3-D7：DISPATCH 路由 → 上游行「不适用：分发路由不直接转发」（skipped、无探测钮）；已发布分发行在也不出钮', async () => {
    // api_gateway 形态：已发布分发路由有 traffic 行但无 upstream 字段（S15-U3 巡检 D-7 缺口：
    // 旧逻辑落「未知」+ 出探测钮；分发没有上游，探测无从谈起）
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', upstream_url: '' }))
    mocks.fetchTrafficSummary.mockResolvedValue([makeTraffic('r1', { upstream: null })])
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream'), '分发 → skipped（不适用）').toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-upstream').text()).toContain('不适用')
    expect(byTestid(wrapper, 'pub-precheck-upstream').text()).toContain('分发路由不直接转发')
    expect(byTestid(wrapper, 'pub-probe-btn').exists(), '分发路由不出发测钮').toBe(false)
  })

  it('⑥b DISPATCH + traffic 行缺失（草稿分发）→ 同样「不适用」，不进「未知」分支', async () => {
    mocks.getRoute.mockResolvedValue(makeDetail({ route_type: 'DISPATCH', upstream_url: '' }))
    const { wrapper } = await factory()
    expect(stateOf(wrapper, 'upstream')).toBe('skipped')
    expect(byTestid(wrapper, 'pub-precheck-upstream').text()).toContain('不适用')
    expect(byTestid(wrapper, 'pub-probe-btn').exists()).toBe(false)
    expect(mocks.probeRouteUpstream).not.toHaveBeenCalled()
  })
})
