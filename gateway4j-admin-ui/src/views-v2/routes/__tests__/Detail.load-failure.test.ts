import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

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
