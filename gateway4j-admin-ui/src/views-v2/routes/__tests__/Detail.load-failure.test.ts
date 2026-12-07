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
 * S13-U1-T：路由详情页 — 各分区失败条补「重试」钮 + diff 懒加载失败要显式（契约 §11 S13-U1）。
 * 既有 dtl-error / dtl-charts-error / dtl-history-error / dtl-audit-error 已如实降级，
 * 但都没有重试入口（dtl-refresh 只重发 traffic+timeseries 两源）；diff 懒加载失败静默 diff=null，
 * 点「查看 diff」无任何反馈。裁决：四条既有错误条补分区级重试；diff 失败出 dtl-diff-error + 重试。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn(),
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
  getRouteSyncStatus: mocks.getRouteSyncStatus
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/api/misc', () => ({ listAuditLogs: mocks.listAuditLogs }))
// S23-U2：链路节点阶段徽章数据源（目录 stages）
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

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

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
function makeVersion(v: string, over: Record<string, unknown> = {}) {
  return {
    id: `ver-${v}`, route_id: 'r1', config_version: v,
    change_type: v === 'v1' ? 'CREATE' : 'PUBLISH',
    snapshot_data: {}, change_description: null,
    actor: 'admin', published_at: 1793750400000, ...over
  }
}
function makeTimeseries() {
  return {
    source: 'prometheus',
    data_points: [1, 2, 3, 4].map((i) => ({
      timestamp: `2026-11-03T0${i}:00:00Z`, total_requests: 1000 + i, error_count: 10,
      error_rate: 0.01, p50_latency_ms: 20 + i, p95_latency_ms: 40 + i
    }))
  }
}
function makeAudit(id: string) {
  return { id, action: 'ROUTE_PUBLISH', target_type: 'ROUTE', target_id: 'r1', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-03T10:00:00Z' }
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/v2/routes/:id/detail', component: Detail as any }]
  })
  await router.push('/v2/routes/r1/detail')
  await router.isReady()
  const wrapper = mount(Detail, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return wrapper
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([makeNode('r1')])
  mocks.getRouteVersions.mockReset().mockResolvedValue([makeVersion('v2'), makeVersion('v1')])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([{ field: 'timeout', from: '3s', to: '5s' }])
  mocks.getRouteSyncStatus.mockReset().mockResolvedValue(null)
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
  mocks.fetchRouteTimeseries.mockReset().mockResolvedValue(makeTimeseries())
  mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [makeAudit('9001')], total: 1, size: 5, current: 1, pages: 1 })
})

describe('v2 detail — dtl-error（路由本体加载失败）补重试钮', () => {
  it('listRoutes reject → dtl-error 带重试钮；点击重试成功后错误条退场、页头恢复', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('db down'))
    const wrapper = await factory()
    const err = one(wrapper, 'dtl-error')
    expect(err.exists()).toBe(true)
    expect(one(wrapper, 'dtl-error-retry').exists(), 'dtl-error 应带重试按钮').toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dtl-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dtl-error').exists()).toBe(false)
    expect(one(wrapper, 'dtl-header').exists()).toBe(true)
  })
})

describe('v2 detail — 分区错误条补重试钮（history / audit / charts）', () => {
  it('getRouteVersions reject → dtl-history-error 带重试钮；点击重拉版本', async () => {
    mocks.getRouteVersions.mockRejectedValueOnce(new Error('versions down'))
    const wrapper = await factory()
    expect(one(wrapper, 'dtl-history-error').exists()).toBe(true)
    expect(one(wrapper, 'dtl-history-error-retry').exists(), 'history 错误条应带重试按钮').toBe(true)
    expect(mocks.getRouteVersions).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dtl-history-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.getRouteVersions).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dtl-history-error').exists()).toBe(false)
    expect(one(wrapper, 'dtl-version-row-v2').exists()).toBe(true)
  })

  it('listAuditLogs reject → dtl-audit-error 带重试钮；点击重拉操作记录', async () => {
    mocks.listAuditLogs.mockRejectedValueOnce(new Error('audit down'))
    const wrapper = await factory()
    expect(one(wrapper, 'dtl-audit-error').exists()).toBe(true)
    expect(one(wrapper, 'dtl-audit-error-retry').exists(), 'audit 错误条应带重试按钮').toBe(true)
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dtl-audit-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dtl-audit-error').exists()).toBe(false)
    expect(one(wrapper, 'dtl-audit-row-9001').exists()).toBe(true)
  })

  it('fetchRouteTimeseries reject → dtl-charts-error 带重试钮；点击重拉时序', async () => {
    mocks.fetchRouteTimeseries.mockRejectedValueOnce(new Error('ts down'))
    const wrapper = await factory()
    expect(one(wrapper, 'dtl-charts-error').exists()).toBe(true)
    expect(one(wrapper, 'dtl-charts-error-retry').exists(), 'charts 错误条应带重试按钮').toBe(true)
    expect(mocks.fetchRouteTimeseries).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dtl-charts-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchRouteTimeseries).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dtl-charts-error').exists()).toBe(false)
  })
})

describe('v2 detail — diff 懒加载失败要显式（不再静默 diff=null）', () => {
  it('getRouteVersionDiff reject → dtl-diff-error + 重试钮；点击重拉成功后出 diff 表', async () => {
    mocks.getRouteVersionDiff.mockRejectedValueOnce(new Error('diff down'))
    const wrapper = await factory()
    await one(wrapper, 'dtl-diff-btn-v2').trigger('click')
    await flushPromises()
    const err = one(wrapper, 'dtl-diff-error')
    expect(err.exists(), 'diff 拉取失败应有 dtl-diff-error').toBe(true)
    expect(err.text()).toContain(t('v2.detail.errorDiff'))
    expect(one(wrapper, 'dtl-diff-error-retry').exists(), 'diff 错误条应带重试按钮').toBe(true)
    expect(mocks.getRouteVersionDiff).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dtl-diff-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.getRouteVersionDiff).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dtl-diff-error').exists()).toBe(false)
    expect(one(wrapper, 'dtl-diff').exists()).toBe(true)
  })

  it('i18n key v2.detail.errorDiff 双语存在', () => {
    expect(dig(zhCN, 'v2.detail.errorDiff'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.detail.errorDiff'), 'en-US 缺 key').toBeDefined()
  })
})

// ══ S14-U4-T：瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）先退避重试至多 2 次，
// 耗尽仍走既有显式失败条；非瞬时失败（上方 describe 的普通 Error）保持「1 次即错误条」零改动。
// 另钉 not-found 确定性分流不被重试拖慢：BusinessError(10601/10400) 与裸 404 均非瞬时
// （isTransientFailure 分类器，http.transient-retry.test.ts 钉死）→ 树源恰 1 次即落 dtl-not-found。
// 判定与退避引擎本身由 src/api/http.transient-retry.test.ts 以真实拦截器+adapter 实驱钉死。
describe('v2 detail — 首屏五源瞬时重试（S14-U4）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('listRoutes 信封 10001 失败 2 次 → 自动重试第 3 次成功：dtl-error 全程不出现、页头恢复', async () => {
    mocks.listRoutes
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce([makeNode('r1')])
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'dtl-error').exists(), '仍在退避重试窗口内，不得先出错误条').toBe(false)
    expect(one(wrapper, 'dtl-not-found').exists(), '瞬时失败不得误判 not-found').toBe(false)
    await vi.advanceTimersByTimeAsync(800)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1600)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'dtl-error').exists(), '重试成功后不得出错误条').toBe(false)
    expect(one(wrapper, 'dtl-header').exists(), '重试成功后页头恢复').toBe(true)
  })

  it('listRoutes 瞬时耗尽（连续 10001）→ dtl-error 可见且带重试钮；dtl-not-found 不得误显；不登出', async () => {
    localStorage.setItem('gw4j_token', 't1')
    sessionStorage.removeItem('gw4j_kicked')
    mocks.listRoutes.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    const err = one(wrapper, 'dtl-error')
    expect(err.exists(), '耗尽后必须出显式失败条').toBe(true)
    expect(one(wrapper, 'dtl-error-retry').exists(), '失败条必须可点重试').toBe(true)
    expect(one(wrapper, 'dtl-not-found').exists(), '加载失败不是不存在：不得误判 not-found').toBe(false)
    expect(sessionStorage.getItem('gw4j_kicked'), '绝不登出：耗尽只落失败条').toBeNull()
    expect(localStorage.getItem('gw4j_token'), 'token 不得被清').toBe('t1')
  })

  it('not-found 确定性失败不被重试拖慢：listRoutes reject BusinessError(10601) → 恰 1 次即落 dtl-not-found', async () => {
    mocks.listRoutes.mockRejectedValue(new BusinessError(10601, '目标资源不存在或已被删除'))
    const wrapper = await factory()
    await flushPromises()
    expect(mocks.listRoutes, '确定性 404 类失败：isTransientFailure 判非瞬时，恰 1 次').toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'dtl-not-found').exists()).toBe(true)
    expect(one(wrapper, 'dtl-error').exists()).toBe(false)
  })
})
