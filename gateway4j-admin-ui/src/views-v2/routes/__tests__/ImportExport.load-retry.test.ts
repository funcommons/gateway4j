import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：导入导出页 imp-load-error（listRoutes 失败）补「重试」钮（契约 §11 S13-U1）。
 * 现状：imp-load-error 已如实显示（错误态不是空态，契约 v2 ruling 3 落过），但无重试
 * 入口——用户只能整页刷新。裁决：错误条内加重试钮，点击重拉；成功后错误条退场、表区恢复。
 */

const mocks = vi.hoisted(() => ({
  exportRoutes: vi.fn(),
  validateImport: vi.fn(),
  importRoutes: vi.fn(),
  listRoutes: vi.fn(),
  createImportSnapshot: vi.fn(),
  listEnvironments: vi.fn(),
  getEnvironmentDiff: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  exportRoutes: mocks.exportRoutes,
  validateImport: mocks.validateImport,
  importRoutes: mocks.importRoutes,
  listRoutes: mocks.listRoutes,
  createImportSnapshot: mocks.createImportSnapshot
}))
vi.mock('@/api/environment', () => ({
  listEnvironments: mocks.listEnvironments,
  getEnvironmentDiff: mocks.getEnvironmentDiff
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})

import ImportExport from '@/views-v2/routes/ImportExport.vue'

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

async function factory(): Promise<VueWrapper<any>> {
  const wrapper = mount(ImportExport, { global: { plugins: [ElementPlus, createPinia(), i18n] } })
  await flushPromises()
  return wrapper
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
/** 切 Tab：默认 tab 是 import，导出表区在 export tab 下（FcTabsPanel 仅渲染激活 tab 槽） */
async function openExportTab(w: VueWrapper<any>) {
  const tab = one(w, 'imp-tabs').findAll('.fc-tab').find((b) => b.text().includes(t('v2.importExport.tabExport')))
  await tab!.trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([makeNode('r1')])
  mocks.listEnvironments.mockReset().mockResolvedValue(['default', 'prod'])
})

describe('v2 importExport — imp-load-error 补重试（S13-U1）', () => {
  it('listRoutes reject → imp-load-error 带重试钮；点击重拉成功后错误条退场、表区恢复', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('db down'))
    const wrapper = await factory()
    await openExportTab(wrapper)
    const err = one(wrapper, 'imp-load-error')
    expect(err.exists(), '加载失败应有 imp-load-error').toBe(true)
    expect(one(wrapper, 'imp-load-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(one(wrapper, 'imp-export-table').exists(), '错误态不得渲染表区').toBe(false)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    await one(wrapper, 'imp-load-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'imp-load-error').exists()).toBe(false)
    expect(one(wrapper, 'imp-export-table').exists()).toBe(true)
  })
})
