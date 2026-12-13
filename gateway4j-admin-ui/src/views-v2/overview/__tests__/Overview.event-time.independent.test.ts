import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises, type DOMWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S28-F1-T：S28-U1 事件时间口径的独立验证（不依赖实现者的 Overview.event-time.test.ts）。
 * 覆盖实现者测试没钉死的角：零点边界 / 跨月 / 组内跨天逐条 / 乱码 / 0 / 缺失 / en-US 同格式。
 * 「现在」钉死（只 fake Date），事件时刻用本地墙钟构造再 toISOString() 往返——结果与机器时区无关。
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

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const PLACEHOLDER_ZH = String(dig(zhCN, 'v2.routes.placeholder'))
const PLACEHOLDER_EN = String(dig(enUS, 'v2.routes.placeholder'))

/** 本地墙钟 → ISO 字符串（往返不丢时刻，本地渲染回同一墙钟） */
function iso(y: number, m: number, d: number, hh: number, mm: number, ss = 0): string {
  return new Date(y, m - 1, d, hh, mm, ss).toISOString()
}
function ev(id: string, createdAt: string | number | undefined, over: Record<string, unknown> = {}) {
  return { id, action: 'CREATE_ROUTE', target_type: 'ROUTE', target_id: id, actor: 'admin', result: 'SUCCESS', created_at: createdAt, ...over }
}
const auditPage = (records: unknown[]) => ({ records, total: records.length, size: 5, current: 1, pages: 1 })

async function factory(locale: 'zh-CN' | 'en-US' = 'zh-CN') {
  const i18n = createI18n({
    legacy: false,
    locale,
    fallbackLocale: 'en-US',
    messages: { 'zh-CN': zhCN, 'en-US': enUS }
  })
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

/** 单行的时间元素（S28-U1 落点） */
const timeOf = (root: { find: (s: string) => DOMWrapper<Element> }) => root.find('.event-time')
const rowAt = (w: ReturnType<typeof mount>, i: number) => w.findAll('[data-testid="event-item"]')[i]

beforeEach(() => {
  setActivePinia(createPinia())
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date(2026, 11, 13, 15, 0, 0)) // 本地 2026-12-13 15:00:00（个别用例自行改钉）
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
  mocks.getTopology.mockReset().mockResolvedValue({ nodes: [], edges: [] })
  mocks.listAuditLogs.mockReset()
})
afterEach(() => {
  vi.useRealTimers()
})

describe('S28-F1 — 零点边界（钉「现在」= 00:00:30）', () => {
  it('事件今天 00:00:10 → 不带日期；昨天 23:59:50 → 带日期', async () => {
    vi.setSystemTime(new Date(2026, 11, 13, 0, 0, 30)) // 本地 2026-12-13 00:00:30
    mocks.listAuditLogs.mockResolvedValue(
      auditPage([
        ev('mid', iso(2026, 12, 13, 0, 0, 10)), // 今天 00:00:10（更新 → 排第一）
        ev('pre', iso(2026, 12, 12, 23, 59, 50), { action: 'ROUTE_DELETE' }) // 昨天
      ])
    )
    const wrapper = await factory()
    const today = timeOf(rowAt(wrapper, 0))
    const yesterday = timeOf(rowAt(wrapper, 1))
    expect(today.text()).toBe('00:00')
    expect(today.text()).not.toContain('2026-12-13')
    expect(today.attributes('title')).toBe('2026-12-13 00:00:10')
    expect(yesterday.text()).toBe('2026-12-12 23:59')
    expect(yesterday.attributes('title')).toBe('2026-12-12 23:59:50')
  })
})

describe('S28-F1 — 跨月 / 跨年', () => {
  it('跨月（昨天 = 上月最后一天）→ 带日期', async () => {
    vi.setSystemTime(new Date(2026, 11, 1, 8, 0, 0)) // 本地 2026-12-01 08:00
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 11, 30, 23, 58))]))
    const wrapper = await factory()
    expect(timeOf(rowAt(wrapper, 0)).text()).toBe('2026-11-30 23:58')
    expect(timeOf(rowAt(wrapper, 0)).attributes('title')).toBe('2026-11-30 23:58:00')
  })

  it('跨年（旧年事件 + 新年「现在」）→ 带日期且年份正确', async () => {
    vi.setSystemTime(new Date(2027, 0, 1, 0, 5, 0)) // 本地 2027-01-01 00:05
    mocks.listAuditLogs.mockResolvedValue(auditPage([ev('e1', iso(2026, 12, 31, 23, 59))]))
    const wrapper = await factory()
    expect(timeOf(rowAt(wrapper, 0)).text()).toBe('2026-12-31 23:59')
    expect(timeOf(rowAt(wrapper, 0)).text()).not.toContain('2027')
    expect(timeOf(rowAt(wrapper, 0)).attributes('title')).toBe('2026-12-31 23:59:00')
  })
})

describe('S28-F1 — 聚合组跨天：组头用最新一条，展开逐条各显各的', () => {
  const crossDayGroup = () =>
    auditPage([
      ev('a1', iso(2026, 12, 13, 8, 0, 5), { action: 'ROUTE_DELETE' }), // 今天
      ev('a2', iso(2026, 12, 12, 20, 30, 25), { action: 'ROUTE_DELETE' }), // 昨天
      ev('a3', iso(2026, 12, 11, 9, 15, 45), { action: 'ROUTE_DELETE' }) // 前天
    ])

  it('组头 = 组内最新一条（今天 08:00，HH:mm 不带日期）+ 秒级 title', async () => {
    mocks.listAuditLogs.mockResolvedValue(crossDayGroup())
    const wrapper = await factory()
    const head = wrapper.find('[data-testid="topo-evt-group-ROUTE_DELETE-ROUTE-0"]')
    expect(head.exists()).toBe(true)
    const t0 = timeOf(head)
    expect(t0.text()).toBe('08:00')
    expect(t0.text()).not.toContain('2026-12-13')
    expect(t0.attributes('title')).toBe('2026-12-13 08:00:05')
  })

  it('展开逐条：昨天 / 前天各带各自日期 + 秒级 title', async () => {
    mocks.listAuditLogs.mockResolvedValue(crossDayGroup())
    const wrapper = await factory()
    await wrapper.find('[data-testid="topo-evt-group-ROUTE_DELETE-ROUTE-0"]').trigger('click')
    await flushPromises()
    const t2 = timeOf(wrapper.find('[data-testid="topo-evt-item-a2"]'))
    expect(t2.text()).toBe('2026-12-12 20:30')
    expect(t2.attributes('title')).toBe('2026-12-12 20:30:25')
    const t3 = timeOf(wrapper.find('[data-testid="topo-evt-item-a3"]'))
    expect(t3.text()).toBe('2026-12-11 09:15')
    expect(t3.attributes('title')).toBe('2026-12-11 09:15:45')
  })
})

describe('S28-F1 — created_at 乱码 / 0 / 缺失 → 占位且无 title', () => {
  it('乱码字符串 / 数字 0 / 字段缺失 三态都是「—」且 title 为空', async () => {
    mocks.listAuditLogs.mockResolvedValue(
      auditPage([
        ev('g1', 'not-a-timestamp', { action: 'ROUTE_CREATE' }), // 乱码
        ev('z1', 0, { action: 'ROUTE_UPDATE' }), // 数字 0
        ev('m1', undefined, { action: 'ROUTE_DELETE' }) // 缺失
      ])
    )
    const wrapper = await factory()
    const rows = wrapper.findAll('[data-testid="event-item"]')
    expect(rows.length).toBe(3)
    for (const row of rows) {
      expect(timeOf(row).text()).toBe(PLACEHOLDER_ZH)
      expect(timeOf(row).attributes('title')).toBe('')
    }
  })
})

describe('S28-F1 — en-US 下格式与 zh-CN 相同（数字口径不本地化）', () => {
  it('昨天事件 → 同样的 YYYY-MM-DD HH:mm 与秒级 title；缺失 → en 占位', async () => {
    mocks.listAuditLogs.mockResolvedValue(
      auditPage([
        ev('y1', iso(2026, 12, 12, 10, 30, 7)),
        ev('m1', undefined, { action: 'ROUTE_DELETE' })
      ])
    )
    const wrapper = await factory('en-US')
    const t0 = timeOf(rowAt(wrapper, 0))
    expect(t0.text()).toBe('2026-12-12 10:30')
    expect(t0.attributes('title')).toBe('2026-12-12 10:30:07')
    const t1 = timeOf(rowAt(wrapper, 1))
    expect(t1.text()).toBe(PLACEHOLDER_EN)
    expect(t1.attributes('title')).toBe('')
  })
})
