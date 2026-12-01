import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { BusinessError } from '@/api/http'

/**
 * S13-U1-T：设置页审计日志分区加载失败要显式（契约 §11 S13-U1）。
 * 现状：loadAuditPage 失败静默 auditRows=[] → 渲染成 set-audit-empty「暂无日志」空态。
 * 裁决：失败 → set-audit-error 错误条 + 重试钮；set-audit-empty 不得同显；点击重试重拉。
 */

const mocks = vi.hoisted(() => ({
  getConfig: vi.fn(),
  saveConfig: vi.fn(),
  getDict: vi.fn(),
  listChanges: vi.fn(),
  listAuditLogs: vi.fn(),
  mapFieldErrors: vi.fn(() => ({}) as Record<string, string>),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/misc', () => ({
  getConfig: mocks.getConfig,
  saveConfig: mocks.saveConfig,
  getDict: mocks.getDict,
  listChanges: mocks.listChanges,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/api/http', async (importOriginal) => {
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, mapFieldErrors: mocks.mapFieldErrors }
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

import Settings from '@/views-v2/system/Settings.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeAudit(id: string) {
  return { id, action: 'ROUTE_PUBLISH', target_type: 'ROUTE', target_id: 'r1', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-03T10:00:00Z' }
}

async function factory(): Promise<VueWrapper<any>> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/settings', name: 'V2Settings', component: Settings as any },
      { path: '/v2/nowhere', component: { template: '<div />' } }
    ]
  })
  await router.push('/v2/settings')
  await router.isReady()
  const wrapper = mount(Settings, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return wrapper
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
/** 切分区：set-section-nav 内 .fc-tab 按文案定位（Settings.test.ts 同款） */
async function gotoAudit(w: VueWrapper<any>) {
  const tab = one(w, 'set-section-nav').findAll('.fc-tab').find((b) => b.text().includes(t('v2.settings.tabAudit')))
  await tab!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.getConfig.mockReset().mockResolvedValue({ site_name: 'gw', language: 'zh-CN', token_expiry_hours: 2 })
  mocks.getDict.mockReset().mockResolvedValue([])
  mocks.listChanges.mockReset().mockResolvedValue([])
  mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [makeAudit('9201')], total: 1, size: 20, current: 1, pages: 1 })
  mocks.mapFieldErrors.mockReset().mockReturnValue({})
  mocks.canEdit.mockReturnValue(true)
})

describe('v2 settings — 审计日志分区加载失败要显式（不再渲染成「暂无日志」）', () => {
  it('listAuditLogs reject → set-audit-error 错误条 + 重试钮；set-audit-empty 不得同显', async () => {
    mocks.listAuditLogs.mockRejectedValue(new Error('audit down'))
    const wrapper = await factory()
    await gotoAudit(wrapper)
    const err = one(wrapper, 'set-audit-error')
    expect(err.exists(), '审计日志加载失败应有 set-audit-error').toBe(true)
    expect(err.text()).toContain(t('v2.settings.auditLoadFailed'))
    expect(err.attributes('role')).toBe('alert')
    expect(one(wrapper, 'set-audit-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(one(wrapper, 'set-audit-empty').exists(), '失败时不得渲染「暂无日志」空态').toBe(false)
  })

  it('点击 set-audit-retry 重新拉取：成功后错误条退场、审计行恢复', async () => {
    mocks.listAuditLogs.mockRejectedValueOnce(new Error('audit down'))
    const wrapper = await factory()
    await gotoAudit(wrapper)
    expect(one(wrapper, 'set-audit-error').exists()).toBe(true)
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(1)
    await one(wrapper, 'set-audit-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'set-audit-error').exists()).toBe(false)
    expect(one(wrapper, 'set-audit-row-9201').exists()).toBe(true)
  })

  it('i18n key v2.settings.auditLoadFailed 双语存在', () => {
    expect(dig(zhCN, 'v2.settings.auditLoadFailed'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.settings.auditLoadFailed'), 'en-US 缺 key').toBeDefined()
  })
})

// ══ S14-U4-T：瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）先退避重试至多 2 次，
// 耗尽仍出 set-audit-error；非瞬时失败（上方 describe 的普通 Error）保持「1 次即错误条」。
describe('v2 settings — 审计分区瞬时重试（S14-U4）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('listAuditLogs 信封 10001 失败 2 次 → 自动重试第 3 次成功：set-audit-error 全程不出现、审计行恢复', async () => {
    mocks.listAuditLogs
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce({ records: [makeAudit('9201')], total: 1, size: 20, current: 1, pages: 1 })
    const wrapper = await factory()
    await vi.advanceTimersByTimeAsync(0)
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'set-audit-error').exists(), '仍在退避重试窗口内，不得先出错误条').toBe(false)
    await vi.advanceTimersByTimeAsync(800)
    expect(mocks.listAuditLogs).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1600)
    await flushPromises()
    expect(mocks.listAuditLogs, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'set-audit-error').exists(), '重试成功后不得出错误条').toBe(false)
    expect(one(wrapper, 'set-audit-row-9201').exists(), '重试成功后审计行恢复').toBe(true)
  })
})
