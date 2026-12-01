import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { BusinessError } from '@/api/http'

/**
 * S13-U1-T：路由列表页首屏主数据加载失败要显式（契约 §11 S13-U1）。
 * 现状：reload() 里 listRoutes 失败 → rows=[] 静默 → FcEmpty「暂无路由」——
 * 用户误以为没有路由。裁决：
 *  - 树加载失败 → routes-error 错误条 + 重试钮；route-empty 空态不得同显；
 *  - 点击重试重新加载，成功后错误条退场、行恢复；
 *  - 既有 traffic-error（流量聚合失败）补重试钮。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  duplicateRoute: vi.fn(),
  offlineRoute: vi.fn(),
  deleteRoute: vi.fn(),
  publishRoute: vi.fn(),
  bulkPublishRoutes: vi.fn(),
  bulkOfflineRoutes: vi.fn(),
  bulkDeleteRoutes: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  fetchRouteTimeseries: vi.fn(),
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
  bulkDeleteRoutes: mocks.bulkDeleteRoutes
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})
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

import List from '@/views-v2/routes/List.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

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
    hits_24h: 312000, qps: 118, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 300000, c4xx: 9000, c5xx: 3000 },
    upstream: { reachable: true, latency_ms: 8 }, source: 'prometheus', quantile_fallback: false, ...over
  }
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/v2/routes', component: List as any }]
  })
  await router.push('/v2/routes')
  await router.isReady()
  const wrapper = mount(List, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return wrapper
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([makeNode('r1')])
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([makeTraffic('r1')])
})

describe('v2 routes/List — 路由树加载失败要显式（不再渲染成「暂无路由」）', () => {
  it('i18n key v2.routes.routeLoadFailed 双语存在', () => {
    expect(dig(zhCN, 'v2.routes.routeLoadFailed'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.routes.routeLoadFailed'), 'en-US 缺 key').toBeDefined()
  })

  it('listRoutes reject → routes-error 错误条 + 重试钮；route-empty 空态不得同显', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('db down'))
    const wrapper = await factory()
    const err = one(wrapper, 'routes-error')
    expect(err.exists(), '树加载失败应有 routes-error 错误条').toBe(true)
    expect(err.text()).toContain(t('v2.routes.routeLoadFailed'))
    expect(err.attributes('role')).toBe('alert')
    expect(one(wrapper, 'routes-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(one(wrapper, 'route-empty').exists(), '失败时不得渲染「暂无路由」空态').toBe(false)
  })

  it('点击 routes-error-retry 重新加载：成功后错误条退场、行恢复', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('db down'))
    const wrapper = await factory()
    expect(one(wrapper, 'routes-error').exists()).toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    await one(wrapper, 'routes-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'routes-error').exists()).toBe(false)
    expect(one(wrapper, 'route-row-r1').exists()).toBe(true)
  })
})

describe('v2 routes/List — 既有 traffic-error 补重试钮', () => {
  it('fetchTrafficSummary reject → traffic-error 出现且带重试钮；点击重试重拉流量', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('traffic down'))
    const wrapper = await factory()
    const err = one(wrapper, 'traffic-error')
    expect(err.exists()).toBe(true)
    expect(one(wrapper, 'traffic-error-retry').exists(), 'traffic-error 应带重试按钮').toBe(true)
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(1)
    await one(wrapper, 'traffic-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'traffic-error').exists()).toBe(false)
  })
})

// ══ S14-U3-T：瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）先退避重试至多 2 次，
// 耗尽才出 LoadErrorBar；非瞬时失败（上方 describe 的普通 Error）保持「1 次即错误条」零改动。
// 形态 A（HTTP 500+信封）与形态 B（HTTP 200+信封）在 BusinessError(10001) 汇合后才到视图层
// —— 两形态的汇合本身由 src/api/http.transient-retry.test.ts 以真实拦截器+adapter 实驱钉死。
describe('v2 routes/List — 瞬时故障退避重试（S14-U3）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('信封 10001 失败 2 次 → 自动重试第 3 次成功：行恢复、错误条全程不出现', async () => {
    mocks.listRoutes
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce([makeNode('r1')])
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'routes-error').exists(), '仍在退避重试窗口内，不得先出错误条').toBe(false)
    await vi.advanceTimersByTimeAsync(800)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1600)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'routes-error').exists(), '重试成功后不得出错误条').toBe(false)
    expect(one(wrapper, 'route-row-r1').exists(), '重试成功后行恢复').toBe(true)
  })

  it('HTTP 500 型瞬时耗尽（连续 10001）→ routes-error LoadErrorBar 可见且带重试钮；route-empty 空态不得同显', async () => {
    mocks.listRoutes.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    const err = one(wrapper, 'routes-error')
    expect(err.exists(), '耗尽后必须出显式失败条').toBe(true)
    expect(err.text()).toContain(t('v2.routes.routeLoadFailed'))
    expect(one(wrapper, 'routes-error-retry').exists(), '失败条必须可点重试').toBe(true)
    expect(one(wrapper, 'route-empty').exists(), '失败不得渲染成「暂无路由」空态').toBe(false)
    expect(one(wrapper, 'route-row-r1').exists()).toBe(false)
  })

  it('瞬时耗尽不登出：kicked 旗标不置位、token 保留（加载失败 ≠ 会话失效）', async () => {
    localStorage.setItem('gw4j_token', 't1')
    sessionStorage.removeItem('gw4j_kicked')
    mocks.listRoutes.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(one(wrapper, 'routes-error').exists()).toBe(true)
    expect(sessionStorage.getItem('gw4j_kicked'), '绝不登出：耗尽只落失败条').toBeNull()
    expect(localStorage.getItem('gw4j_token'), 'token 不得被清').toBe('t1')
  })

  it('流量聚合 10001 同口径：退避重试 2 次仍失败 → traffic-error 显式（与树加载互不拖垮）', async () => {
    mocks.listRoutes.mockResolvedValue([makeNode('r1')])
    mocks.fetchTrafficSummary.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.fetchTrafficSummary, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'traffic-error').exists(), '流量耗尽后出显式失败条').toBe(true)
    expect(one(wrapper, 'traffic-error-retry').exists(), '失败条必须可点重试').toBe(true)
    expect(one(wrapper, 'routes-error').exists(), '树成功侧不受拖垮').toBe(false)
    expect(one(wrapper, 'route-row-r1').exists()).toBe(true)
  })
})
