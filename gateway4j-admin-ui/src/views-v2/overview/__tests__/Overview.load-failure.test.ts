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

// ══ S14-U4-T：瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）先退避重试至多 2 次，
// 耗尽仍走既有显式失败条；非瞬时失败（上方 describe 的普通 Error）保持「1 次即错误条」零改动。
// 判定与退避引擎本身由 src/api/http.transient-retry.test.ts 以真实拦截器+adapter 实驱钉死。
describe('v2 overview — 首屏三源瞬时重试（S14-U4）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('getTopology 信封 10001 失败 2 次 → 自动重试第 3 次成功：topo-error 全程不出现、节点恢复', async () => {
    mocks.getTopology
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(defaultTopology())
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.getTopology).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'topo-error').exists(), '仍在退避重试窗口内，不得先出错误条').toBe(false)
    await vi.advanceTimersByTimeAsync(800)
    expect(mocks.getTopology).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1600)
    await flushPromises()
    expect(mocks.getTopology, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'topo-error').exists(), '重试成功后不得出错误条').toBe(false)
    expect(one(wrapper, 'topo-node-dispatch-d1').exists(), '重试成功后拓扑节点恢复').toBe(true)
  })

  it('三源瞬时耗尽（连续 10001）→ 三条既有错误条可见且带重试钮；不登出（token 保留、无 kicked 旗标）', async () => {
    localStorage.setItem('gw4j_token', 't1')
    sessionStorage.removeItem('gw4j_kicked')
    mocks.fetchTrafficSummary.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    mocks.getTopology.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    mocks.listAuditLogs.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.fetchTrafficSummary, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    expect(mocks.getTopology, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    expect(mocks.listAuditLogs, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'overview-error').exists(), 'traffic 耗尽落 overview-error').toBe(true)
    expect(one(wrapper, 'overview-error-retry').exists()).toBe(true)
    expect(one(wrapper, 'topo-error').exists(), 'topology 耗尽落 topo-error').toBe(true)
    expect(one(wrapper, 'topo-error-retry').exists()).toBe(true)
    expect(one(wrapper, 'events-error').exists(), 'audit 耗尽落 events-error').toBe(true)
    expect(one(wrapper, 'events-error-retry').exists()).toBe(true)
    expect(sessionStorage.getItem('gw4j_kicked'), '绝不登出：耗尽只落失败条').toBeNull()
    expect(localStorage.getItem('gw4j_token'), 'token 不得被清').toBe('t1')
  })
})
