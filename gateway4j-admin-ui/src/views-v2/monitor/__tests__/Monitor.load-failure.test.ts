import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：监控大盘 — 三条既有错误条（mon-error / mon-upstream-error / mon-ts-error）补
 * 「重试」钮 + 失败时「暂无」类空态不得同显（契约 §11 S13-U1）。
 * 现状：traffic 失败时 mon-error 与 mon-slow-empty/mon-donut-empty 同屏；
 * ts 失败时 mon-ts-error 与「暂无时序数据」同屏。裁决：失败 → 错误条+重试，空态退位；
 * 点击重试重新加载，成功后错误条退场、数据恢复。
 */

const mocks = vi.hoisted(() => ({
  fetchTrafficSummary: vi.fn(),
  fetchGatewayTimeseries: vi.fn(),
  listRouteStatus: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchGatewayTimeseries: mocks.fetchGatewayTimeseries
}))
vi.mock('@/api/misc', () => ({ listRouteStatus: mocks.listRouteStatus }))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Monitor from '@/views-v2/monitor/Monitor.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 1200000, qps: 221, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 300000, c4xx: 9000, c5xx: 3000 },
    upstream: { reachable: true, latency_ms: 8 }, source: 'prometheus', quantile_fallback: false, ...over
  }
}
function defaultTraffic() {
  return [
    makeTraffic('s1', { route_name: 'user_service', p95_latency_ms: 320 }),
    makeTraffic('s2', { route_name: 'order_service', p95_latency_ms: 120 })
  ]
}
function makeStatus(id: string, over: Record<string, unknown> = {}) {
  return { route_id: id, route_name: `${id}_svc`, upstream: { reachable: true, latency_ms: 8 }, active_connections: 100, ...over }
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/v2/monitor', component: Monitor as any }]
  })
  await router.push('/v2/monitor')
  await router.isReady()
  const wrapper = mount(Monitor, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return wrapper
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(defaultTraffic())
  mocks.listRouteStatus.mockReset().mockResolvedValue([makeStatus('s1'), makeStatus('s2'), makeStatus('s3')])
  mocks.fetchGatewayTimeseries.mockReset().mockResolvedValue({
    source: 'prometheus',
    data_points: [{ timestamp: new Date().toISOString(), total_requests: 100, error_count: 1, error_rate: 0.01, p50_latency_ms: 10, p95_latency_ms: 20 }]
  })
})

describe('v2 monitor — mon-error（traffic 失败）补重试钮 + 空态退位', () => {
  it('fetchTrafficSummary reject → mon-error 带重试钮；mon-slow-empty / mon-donut-empty 不得同显', async () => {
    mocks.fetchTrafficSummary.mockRejectedValue(new Error('traffic down'))
    const wrapper = await factory()
    const err = one(wrapper, 'mon-error')
    expect(err.exists()).toBe(true)
    expect(one(wrapper, 'mon-error-retry').exists(), 'mon-error 应带重试按钮').toBe(true)
    expect(one(wrapper, 'mon-slow-empty').exists(), '失败时不得渲染「暂无慢路由」').toBe(false)
    expect(one(wrapper, 'mon-donut-empty').exists(), '失败时不得渲染「暂无状态码分布」').toBe(false)
  })

  it('点击 mon-error-retry 重拉成功：错误条退场、慢路由行恢复', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('traffic down'))
    const wrapper = await factory()
    expect(one(wrapper, 'mon-slow-row-s1').exists()).toBe(false)
    await one(wrapper, 'mon-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'mon-error').exists()).toBe(false)
    expect(one(wrapper, 'mon-slow-row-s1').exists()).toBe(true)
  })
})

describe('v2 monitor — mon-upstream-error（上游状态失败）补重试钮', () => {
  it('listRouteStatus reject → mon-upstream-error 带重试钮；mon-upstream-empty 不得同显', async () => {
    mocks.listRouteStatus.mockRejectedValueOnce(new Error('status down'))
    const wrapper = await factory()
    expect(one(wrapper, 'mon-upstream-error').exists()).toBe(true)
    expect(one(wrapper, 'mon-upstream-error-retry').exists(), 'upstream 错误条应带重试按钮').toBe(true)
    expect(one(wrapper, 'mon-upstream-empty').exists(), '失败时不得渲染上游空态').toBe(false)
    // 点击重试：成功后错误条退场、上行恢复
    await one(wrapper, 'mon-upstream-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRouteStatus).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'mon-upstream-error').exists()).toBe(false)
    expect(one(wrapper, 'mon-up-row-s1').exists()).toBe(true)
  })
})

describe('v2 monitor — mon-ts-error（时序失败）补重试钮 + 图区空态退位', () => {
  it('fetchGatewayTimeseries reject → mon-ts-error 带重试钮；图卡不得渲染「暂无时序数据」', async () => {
    mocks.fetchGatewayTimeseries.mockRejectedValueOnce(new Error('ts down'))
    const wrapper = await factory()
    expect(one(wrapper, 'mon-ts-error').exists()).toBe(true)
    expect(one(wrapper, 'mon-ts-error-retry').exists(), 'ts 错误条应带重试按钮').toBe(true)
    expect(one(wrapper, 'mon-chart-qps').text(), '失败时不得渲染「暂无时序数据」')
      .not.toContain(t('v2.monitor.chartEmpty'))
    expect(one(wrapper, 'mon-chart-latency').text())
      .not.toContain(t('v2.monitor.chartEmpty'))
    // 点击重试：成功后错误条退场
    await one(wrapper, 'mon-ts-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchGatewayTimeseries).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'mon-ts-error').exists()).toBe(false)
  })
})
