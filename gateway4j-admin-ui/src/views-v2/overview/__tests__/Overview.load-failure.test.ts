import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：总览页首屏主数据加载失败要显式（契约 §11 S13-U1）。
 *
 * 现状（实拍 2026-11-25）：后端抖动时总览页渲染成「拓扑只剩客户端→网关、
 * 待处理：暂无待处理事项、实时事件：暂无事件」——用户误以为没有路由。
 * 裁决：三个加载器（traffic / topology / audit）失败时：
 *  - 出行内错误提示（role=alert）+ 「重试」按钮；
 *  - 不得同时渲染「暂无待处理事项 / 暂无事件」类空态文案；
 *  - 点击重试重新加载，成功后错误条退场、数据恢复。
 */

const mocks = vi.hoisted(() => ({
  fetchTrafficSummary: vi.fn(),
  getTopology: vi.fn(),
  listAuditLogs: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/v2', () => ({ fetchTrafficSummary: mocks.fetchTrafficSummary }))
vi.mock('@/api/misc', () => ({
  getTopology: mocks.getTopology,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Overview from '@/views-v2/overview/Overview.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 312000, qps: 118, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 300000, c4xx: 9000, c5xx: 3000 },
    upstream: null, source: 'prometheus', quantile_fallback: false, ...over
  }
}
function defaultTraffic() {
  return [
    makeTraffic('d1', { route_name: 'api_gateway', path: '/api/**', hits_24h: 1200000, qps: 221, p95_latency_ms: null }),
    makeTraffic('b1', { route_name: 'user_service', path: '/api/user/**', upstream: { reachable: true, latency_ms: 8 } }),
    makeTraffic('b2', { route_name: 'order_service', path: '/api/order/**', status: 'CHANGING', upstream: { reachable: false, latency_ms: null } })
  ]
}
function defaultTopology() {
  return {
    nodes: [
      { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' }
    ],
    edges: [{ source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' }]
  }
}
function defaultAuditPage() {
  return {
    records: [
      { id: '9001', action: 'CREATE_ROUTE', target_type: 'ROUTE', target_id: '30', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T13:47:00+08:00' }
    ],
    total: 1, size: 5, current: 1, pages: 1
  }
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/v2/overview', component: Overview as any }]
  })
  await router.push('/v2/overview')
  await router.isReady()
  const wrapper = mount(Overview, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return wrapper
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(defaultTraffic())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listAuditLogs.mockReset().mockResolvedValue(defaultAuditPage())
})

describe('v2 overview — 新增 i18n key（S13-U1：topoLoadFailed / eventsLoadFailed）', () => {
  it.each(['v2.overview.topoLoadFailed', 'v2.overview.eventsLoadFailed', 'common.retry'])('%s 双语存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('v2 overview — 拓扑加载失败要显式（不再静默吞错）', () => {
  it('getTopology reject → topo-canvas 卡内出 topo-error（role=alert）+ 重试钮，画布不崩', async () => {
    mocks.getTopology.mockRejectedValue(new Error('topology down'))
    const wrapper = await factory()
    const err = one(wrapper, 'topo-error')
    expect(err.exists(), '拓扑加载失败应有 topo-error 错误条').toBe(true)
    expect(err.text()).toContain(t('v2.overview.topoLoadFailed'))
    expect(err.attributes('role')).toBe('alert')
    expect(one(wrapper, 'topo-error-retry').exists(), '应有重试按钮').toBe(true)
    // 固定节点仍在（页面不崩），但没有「一切正常」的假象
    expect(one(wrapper, 'topo-node-client').exists()).toBe(true)
  })

  it('点击 topo-error-retry 重新拉取拓扑：成功后错误条退场 + 路由节点恢复', async () => {
    mocks.getTopology.mockRejectedValueOnce(new Error('topology down'))
    const wrapper = await factory()
    expect(one(wrapper, 'topo-error').exists()).toBe(true)
    expect(mocks.getTopology).toHaveBeenCalledTimes(1)
    await one(wrapper, 'topo-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.getTopology).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'topo-error').exists()).toBe(false)
    expect(one(wrapper, 'topo-node-dispatch-d1').exists()).toBe(true)
  })
})

describe('v2 overview — 实时事件加载失败要显式（不再渲染成「暂无事件」）', () => {
  it('listAuditLogs reject → events 卡内出 events-error + 重试钮，且不出现 eventsEmpty 空态文案', async () => {
    mocks.listAuditLogs.mockRejectedValue(new Error('audit down'))
    const wrapper = await factory()
    const err = one(wrapper, 'events-error')
    expect(err.exists(), '事件加载失败应有 events-error 错误条').toBe(true)
    expect(err.text()).toContain(t('v2.overview.eventsLoadFailed'))
    expect(one(wrapper, 'events-error-retry').exists()).toBe(true)
    expect(one(wrapper, 'events-card').text(), '失败时不得渲染「暂无事件」空态')
      .not.toContain(t('v2.overview.eventsEmpty'))
  })

  it('点击 events-error-retry 重新拉取事件：成功后错误条退场 + 事件行恢复', async () => {
    mocks.listAuditLogs.mockRejectedValueOnce(new Error('audit down'))
    const wrapper = await factory()
    expect(one(wrapper, 'events-error').exists()).toBe(true)
    await one(wrapper, 'events-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'events-error').exists()).toBe(false)
    expect(one(wrapper, 'event-item').exists()).toBe(true)
  })
})

describe('v2 overview — 流量加载失败（既有 overview-error）：补重试钮 + 空态不得同显', () => {
  it('fetchTrafficSummary reject → overview-error 带重试钮；待处理/上游健康不渲染「暂无」空态', async () => {
    mocks.fetchTrafficSummary.mockRejectedValue(new Error('traffic down'))
    const wrapper = await factory()
    const err = one(wrapper, 'overview-error')
    expect(err.exists()).toBe(true)
    expect(one(wrapper, 'overview-error-retry').exists(), 'overview-error 应带重试按钮').toBe(true)
    expect(one(wrapper, 'pending-card').text(), '失败时不得渲染「暂无待处理事项」')
      .not.toContain(t('v2.overview.pendingEmpty'))
    expect(one(wrapper, 'upstream-card').text(), '失败时不得渲染上游空态占位')
      .not.toContain(t('v2.routes.placeholder'))
  })

  it('点击 overview-error-retry 重拉成功：错误条退场，空态语义恢复（无待处理 → pendingEmpty）', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('traffic down'))
    mocks.getTopology.mockResolvedValue({ nodes: [], edges: [] })
    const wrapper = await factory()
    expect(one(wrapper, 'overview-error').exists()).toBe(true)
    expect(one(wrapper, 'pending-count').exists()).toBe(false)
    await one(wrapper, 'overview-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'overview-error').exists()).toBe(false)
    // 数据恢复：CHANGING 行回到待发布计数，不再显示错误/空态混合
    expect(one(wrapper, 'pending-publish').exists()).toBe(true)
  })
})
