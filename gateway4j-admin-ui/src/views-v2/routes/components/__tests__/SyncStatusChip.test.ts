/**
 * S27-X1【T/RED】：路由拓扑页「配置同步」chip 独立组件 SyncStatusChip——自 TopologyToolbar
 * 迁出（S27-X1 用户裁决：同步状态挪到地图卡卡头右端，工具条任何状态下单行）。
 * 场景自 TopologyToolbar.test.ts 同步 chip 段原样迁移（三态渲染 + 重试 + expose），行为零变化：
 * 三态与迁移前完全一致（polling「同步中」/ synced「已生效」即停 / delayed「同步延迟」+ 重试）。
 *
 * ── 组件契约（本文件即契约，C 步按此实现）────────────────────────────────
 * props: 无（自包含）
 * emits: 无
 * expose: restartSync()（页面在发布类动作成功后调用，重启一轮同步轮询）
 * 内部：usePublishSync 挂载即 start()（列表页 OPT-6 同口径，整组件恰一枚——S27-X1 起本组件
 *       是路由拓扑页的唯一 usePublishSync 实例）。
 *
 * ── testid ─────────────────────────────────────────────────────────────
 * rt-sync-chip（data-phase ∈ polling|synced|delayed）/ rt-sync-retry（仅 delayed）
 * ——testid 与迁移前逐字相同（E2E 钉与核验脚本依赖，S27-X1 不改名）。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import fs from 'fs'
import path from 'path'
import { createI18n } from 'vue-i18n'
import { mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  getSyncStatus: vi.fn()
}))

// 真品 usePublishSync 的依赖：只 mock getSyncStatus（usePublishSync.test.ts 同款惯例）
vi.mock('@/api/misc', () => ({ getSyncStatus: mocks.getSyncStatus }))

import SyncStatusChip from '@/views-v2/routes/components/SyncStatusChip.vue'

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

async function factory(): Promise<VueWrapper<any>> {
  // i18n 实例每 mount 一份（共用实例会重复安装全局组件，刷「already registered」警告）
  const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
  return mount(SyncStatusChip, { global: { plugins: [ElementPlus, i18n] } })
}

/** 全局同步状态（GET /v1/config/sync-status 契约，List.sync.test.ts 同款夹具） */
function inSync(v: boolean) {
  return {
    available: true,
    gateway: { version: v ? 42 : 41, fingerprint: 'fp', updated_at: 1, instance: 'gw-1' },
    db_version: 42,
    in_sync: v
  }
}
/** 永不 resolve 的查询（卡在 polling 态观察「同步中」） */
const pending = () => new Promise(() => {})

// dig: 按点路径取 locale 值；undefined = key 缺失（List.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

beforeEach(() => {
  vi.useFakeTimers()
  mocks.getSyncStatus.mockReset().mockImplementation(pending)
})

afterEach(() => {
  vi.useRealTimers()
})

// ── i18n（复用 v2.routeToolbar 既有 sync* key，S27-X1 零新 key）──────────────

const KEYS = ['syncSyncing', 'syncSynced', 'syncDelayed', 'syncRetry'].map((k) => `v2.routeToolbar.${k}`)

describe('S27-X1 — i18n key 双语存在（复用既有 key，零新增）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 以下五段 = TopologyToolbar.test.ts 同步 chip 段原样迁移（S27-X1，行为零变化）────

describe('S27-X1 同步 chip — 挂载即启动 + polling 态（自工具条测试迁入）', () => {
  it('挂载后 getSyncStatus 首查即时发出，chip 出现 data-phase=polling「同步中」', async () => {
    const wrapper = await factory()
    expect(mocks.getSyncStatus, '挂载应立即发出第一次同步查询').toHaveBeenCalledTimes(1)
    const chip = one(wrapper, 'rt-sync-chip')
    expect(chip.exists(), 'chip 应渲染 rt-sync-chip').toBe(true)
    expect(chip.attributes('data-phase')).toBe('polling')
    expect(chip.text()).toContain(t('v2.routeToolbar.syncSyncing'))
  })
})

describe('S27-X1 同步 chip — synced 即停（自工具条测试迁入）', () => {
  it('in_sync=true → synced「已生效」即停；再推进 5s 不产生新查询', async () => {
    mocks.getSyncStatus.mockResolvedValue(inSync(true))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    const chip = one(wrapper, 'rt-sync-chip')
    expect(chip.attributes('data-phase')).toBe('synced')
    expect(chip.text()).toContain(t('v2.routeToolbar.syncSynced'))
    expect(one(wrapper, 'rt-sync-retry').exists(), 'synced 无重试钮').toBe(false)
    await vi.advanceTimersByTimeAsync(5000)
    expect(mocks.getSyncStatus).toHaveBeenCalledTimes(1)
  })
})

describe('S27-X1 同步 chip — 15s 超时 delayed + 重试（自工具条测试迁入）', () => {
  it('持续 in_sync=false → 15s 封顶转 delayed 并停止；重试钮出现，点击回 polling 并重启查询', async () => {
    mocks.getSyncStatus.mockResolvedValue(inSync(false))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(16000)
    const chip = one(wrapper, 'rt-sync-chip')
    expect(chip.attributes('data-phase'), '15s 超时应转 delayed').toBe('delayed')
    expect(chip.text()).toContain(t('v2.routeToolbar.syncDelayed'))
    const calls = mocks.getSyncStatus.mock.calls.length
    await vi.advanceTimersByTimeAsync(5000)
    expect(mocks.getSyncStatus.mock.calls.length, 'delayed 后不再续查').toBe(calls)
    const retry = one(wrapper, 'rt-sync-retry')
    expect(retry.exists(), 'delayed 应出现重试入口').toBe(true)
    expect(retry.text()).toContain(t('v2.routeToolbar.syncRetry'))
    mocks.getSyncStatus.mockImplementation(pending)
    await retry.trigger('click')
    expect(one(wrapper, 'rt-sync-chip').attributes('data-phase')).toBe('polling')
    expect(mocks.getSyncStatus.mock.calls.length, '重试应立即重启查询').toBeGreaterThan(calls)
  })
})

describe('S27-X1 同步 chip — 接口不可用降级（自工具条测试迁入）', () => {
  it('getSyncStatus reject → 立即 delayed + 重试，仅一次调用不再续查（不空转 15s）', async () => {
    mocks.getSyncStatus.mockRejectedValue(new Error('404'))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(one(wrapper, 'rt-sync-chip').attributes('data-phase')).toBe('delayed')
    expect(one(wrapper, 'rt-sync-chip').text()).toContain(t('v2.routeToolbar.syncDelayed'))
    expect(one(wrapper, 'rt-sync-retry').exists()).toBe(true)
    expect(mocks.getSyncStatus).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(15000)
    expect(mocks.getSyncStatus).toHaveBeenCalledTimes(1)
  })
})

describe('S27-X1 同步 chip — restartSync expose（页面发布成功后经 ref 调用）', () => {
  it('restartSync() 重启一轮：phase 回 polling 且新查询发出', async () => {
    mocks.getSyncStatus.mockResolvedValueOnce(inSync(true))
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(one(wrapper, 'rt-sync-chip').attributes('data-phase')).toBe('synced')
    expect(mocks.getSyncStatus).toHaveBeenCalledTimes(1)
    mocks.getSyncStatus.mockImplementation(pending)
    ;(wrapper.vm as unknown as { restartSync: () => void }).restartSync()
    await vi.advanceTimersByTimeAsync(0)
    expect(one(wrapper, 'rt-sync-chip').attributes('data-phase')).toBe('polling')
    expect(mocks.getSyncStatus, 'expose 的 restartSync 应重启查询').toHaveBeenCalledTimes(2)
  })
})

// ── S27-X1-F（评审收尾）：卡头恒高契约 ────────────────────────────────────
// 真浏览器实测（CDP matched rules）：品牌层 html[data-brand] .el-button { min-height:32px }
// （_apple.scss HIG 触达高，特异性 (0,2,1)，该层明说要压过 scoped CSS）把重试钮钳到 32px →
// delayed chip 25→40px → 地图卡卡头 50→65px、下方整体 +15px 跳动——违反用户「不让地图跳 /
// 卡头三态同高」口径。修复 = .rt-sync .rt-sync-retry 提一级特异性（scoped 后 (0,3,0)）+
// min-height:0 + height:17px（chip 内容行高），1440 实测三态卡头 Δ=0。jsdom 无布局，只能以
// 源码契约钉选择器与关键声明（Topology.test.ts fs 契约同款惯例）。
describe('S27-X1-F — 卡头恒高契约（重试钮不得顶高 chip）', () => {
  it('样式源码钉死：.rt-sync .rt-sync-retry（特异性须压过 html[data-brand] .el-button 的 (0,2,1)）必须 min-height:0 + height:17px', () => {
    const src = fs.readFileSync(path.resolve(__dirname, '../SyncStatusChip.vue'), 'utf-8')
    const rule = src.match(/\.rt-sync \.rt-sync-retry\s*\{[^}]*\}/)
    expect(rule, '应存在 .rt-sync .rt-sync-retry 规则（裸 .rt-sync-retry 压不过品牌层 min-height:32px）').toBeTruthy()
    expect(rule![0], 'min-height:0 压过品牌层 min-height:32px（flex 钳制，height/inline 都赢不了它）').toContain('min-height: 0')
    expect(rule![0], '17px = chip 内容行高（icon 12 / 文案 17），delayed chip 与 synced 同为 25px').toContain('height: 17px')
  })
})
