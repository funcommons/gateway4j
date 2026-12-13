import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S28-U1-T：总览「实时事件」时间口径（与全站 formatDate 同式：YYYY-MM-DD HH:mm）。
 *
 * 现状（实拍 /tmp/s27/show-02-overview.png，2026-12-13）：fmtTime 恒显 HH:mm，
 * 12-11 的事件显示成「admin · 17:44」——比当前时间还晚，读起来像今天刚发生。
 * 裁决：今天（浏览器本地日）→ HH:mm 不变；非今天 → YYYY-MM-DD HH:mm；
 * 时间元素悬停 title 一律精确到秒（YYYY-MM-DD HH:mm:ss）；聚合组头用组内最新一条、
 * 展开逐条同规则；时间缺失 / 解析失败维持「—」占位；不引入「昨天 / N 天前」相对文案。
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
const PLACEHOLDER = String(dig(zhCN, 'v2.routes.placeholder'))

/** 本地墙钟 → created_at（ISO 往返不丢时刻，本地渲染回同一墙钟，与测试机时区无关） */
function iso(y: number, m: number, d: number, hh: number, mm: number, ss = 0): string {
  return new Date(y, m - 1, d, hh, mm, ss).toISOString()
}
function ev(id: string, createdAt: string, over: Record<string, unknown> = {}) {
  return { id, action: 'CREATE_ROUTE', target_type: 'ROUTE', target_id: id, actor: 'admin', result: 'SUCCESS', created_at: createdAt, ...over }
}
function auditPage(records: unknown[]) {
  return { records, total: records.length, size: 5, current: 1, pages: 1 }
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
/** 事件行的时间元素（S28-U1 新增：显示口径 + 悬停秒级 title 的落点） */
const timeOf = (row: ReturnType<typeof one>) => row.find('.event-time')

beforeEach(() => {
  setActivePinia(createPinia())
  // 只钉 Date（「现在」固定，不依赖真实时钟）；setTimeout 等真定时器不受影响
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date(2026, 11, 13, 15, 0, 0)) // 本地 2026-12-13 15:00
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
  mocks.getTopology.mockReset().mockResolvedValue({ nodes: [], edges: [] })
  mocks.listAuditLogs.mockReset()
})
afterEach(() => {
  vi.useRealTimers()
})

describe('S28-U1 — 事件时间口径（今天 HH:mm / 非今天 YYYY-MM-DD HH:mm）', () => {
  it('今天的事件 → 只显 HH:mm，不含日期', async () => {
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 13, 10, 30))]))
    const wrapper = await factory()
    const t0 = timeOf(one(wrapper, 'event-item'))
    expect(t0.exists(), '事件行应有时间元素').toBe(true)
    expect(t0.text()).toBe('10:30')
    expect(t0.text()).not.toContain('2026-12-13')
  })

  it('昨天的事件 → YYYY-MM-DD HH:mm（带日期）', async () => {
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 12, 10, 30))]))
    const wrapper = await factory()
    expect(timeOf(one(wrapper, 'event-item')).text()).toBe('2026-12-12 10:30')
  })

  it('跨年的事件 → 同样带日期', async () => {
    vi.setSystemTime(new Date(2027, 0, 2, 9, 0, 0)) // 本地 2027-01-02 09:00
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 30, 22, 10))]))
    const wrapper = await factory()
    expect(timeOf(one(wrapper, 'event-item')).text()).toBe('2026-12-30 22:10')
  })
})

describe('S28-U1 — 悬停 title 精确到秒（今天与非今天都加）', () => {
  it('今天的事件 title = YYYY-MM-DD HH:mm:ss', async () => {
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 13, 10, 30, 45))]))
    const wrapper = await factory()
    expect(timeOf(one(wrapper, 'event-item')).attributes('title')).toBe('2026-12-13 10:30:45')
  })

  it('非今天的事件 title 同样精确到秒', async () => {
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 11, 17, 44, 5))]))
    const wrapper = await factory()
    expect(timeOf(one(wrapper, 'event-item')).attributes('title')).toBe('2026-12-11 17:44:05')
  })
})

describe('S28-U1 — 聚合组：组头用组内最新一条、展开逐条同规则', () => {
  /** 同动作同目标类别连续 3 条（昨天的 12-11，描述序即倒序：最新在前） */
  const grouped = () =>
    auditPage([
      ev('g1', iso(2026, 12, 11, 14, 41, 10), { action: 'ROUTE_DELETE' }),
      ev('g2', iso(2026, 12, 11, 14, 40, 20), { action: 'ROUTE_DELETE' }),
      ev('g3', iso(2026, 12, 11, 14, 39, 30), { action: 'ROUTE_DELETE' })
    ])

  it('组行时间 = 组内最新一条（14:41），带日期 + 秒级 title', async () => {
    mocks.listAuditLogs.mockResolvedValue(grouped())
    const wrapper = await factory()
    const group = one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-0')
    expect(group.exists(), '连续同质段应聚合为组行').toBe(true)
    expect(timeOf(group).text()).toBe('2026-12-11 14:41')
    expect(timeOf(group).attributes('title')).toBe('2026-12-11 14:41:10')
  })

  it('展开逐条：每条各显自己的日期时间 + 秒级 title', async () => {
    mocks.listAuditLogs.mockResolvedValue(grouped())
    const wrapper = await factory()
    await one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-0').trigger('click')
    await flushPromises()
    expect(timeOf(one(wrapper, 'topo-evt-item-g1')).text()).toBe('2026-12-11 14:41')
    expect(timeOf(one(wrapper, 'topo-evt-item-g1')).attributes('title')).toBe('2026-12-11 14:41:10')
    expect(timeOf(one(wrapper, 'topo-evt-item-g3')).text()).toBe('2026-12-11 14:39')
    expect(timeOf(one(wrapper, 'topo-evt-item-g3')).attributes('title')).toBe('2026-12-11 14:39:30')
  })

  it('今天与非今天混排：各行按自己的日期口径（今天 HH:mm、昨天带日期）', async () => {
    mocks.listAuditLogs.mockResolvedValue(
      auditPage([
        ev('t1', iso(2026, 12, 13, 12, 5)),
        ev('y1', iso(2026, 12, 12, 23, 59), { action: 'ROUTE_DELETE' })
      ])
    )
    const wrapper = await factory()
    expect(timeOf(one(wrapper, 'event-item')).text()).toBe('12:05')
    expect(timeOf(one(wrapper, 'event-item')).attributes('title')).toBe('2026-12-13 12:05:00')
  })
})

describe('S28-U1 — 时间缺失 / 解析失败维持占位', () => {
  it('created_at 空串 → 「—」占位，不出秒级 title', async () => {
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', '')]))
    const wrapper = await factory()
    const t0 = timeOf(one(wrapper, 'event-item'))
    expect(t0.text(), '解析失败维持现有占位').toBe(PLACEHOLDER)
    expect(t0.attributes('title')).toBe('')
  })
})
