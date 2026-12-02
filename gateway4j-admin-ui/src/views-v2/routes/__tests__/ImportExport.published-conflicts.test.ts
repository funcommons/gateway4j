import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S16-U3-T：导入预检报告显示 published_conflicts（后端 a66ee05：OVERWRITE 命中已发布路由
 * 改为拒绝；契约 §14 S16-B3/U3 表 U3-3）。
 *
 * 口径：
 *  - 预检报告 imp-report 仿 conflicts 行加 `imp-report-published-conflicts` 行：
 *    「已发布、需先下线才能覆盖：a, b」（键恒在、空数组不渲染）；
 *  - 预检 diff 表 importDiffRows：published_conflicts 条目从泛化「同名冲突」改为精确
 *    「已发布需先下线」（动作列）+ 精确 detail（已发布路由需先下线后才能覆盖导入）；
 *    与普通 conflicts 同名时以 published（更精确）优先；
 *  - 导入结果表 imp-result-table 已能渲 errors[]（含「路由已发布，请先下线再导入覆盖」），
 *    不改实现，补一例钉住。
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
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, toast: mocks.toast }
})

import ImportExport from '@/views-v2/routes/ImportExport.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

interface PkgNodeLike {
  route_name: string
  route_type: string
  path: string
  upstream_url: string
  sort_order: number
  remark: string
  conditions: unknown[]
  plugins: unknown[]
  children: PkgNodeLike[]
}

function pkgNode(over: { route_name: string; children?: PkgNodeLike[] }): PkgNodeLike {
  return {
    route_name: over.route_name,
    route_type: 'BACKEND',
    path: `/${over.route_name}`,
    upstream_url: 'http://up',
    sort_order: 1,
    remark: '',
    conditions: [],
    plugins: [],
    children: over.children ?? []
  }
}

/** 包内 3 名：pkg-alpha / pkg-beta / pkg-beta-child（嵌套 children 供拍平走查） */
const PKG = {
  version: '1.0',
  exported_at: 1700000000000,
  environment: 'default',
  routes: [
    pkgNode({ route_name: 'pkg-alpha' }),
    pkgNode({ route_name: 'pkg-beta', children: [pkgNode({ route_name: 'pkg-beta-child' })] })
  ]
}
const PKG_TEXT = JSON.stringify(PKG)

async function factory(): Promise<VueWrapper<any>> {
  const wrapper = mount(ImportExport, { global: { plugins: [ElementPlus, createPinia(), i18n] } })
  await flushPromises()
  return wrapper
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const need = (w: VueWrapper<any>, tid: string, why = tid) => {
  const el = one(w, tid)
  expect(el.exists(), `缺少 data-testid=${tid}（${why}）`).toBe(true)
  return el
}
/** 填包 JSON 并点预检，validateImport 回 report */
async function precheckWith(wrapper: VueWrapper<any>, report: Record<string, unknown>) {
  mocks.validateImport.mockReset().mockResolvedValue(report as never)
  ;(wrapper.vm as any).jsonText = PKG_TEXT
  await need(wrapper, 'imp-precheck-btn', '预检钮').trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([])
  mocks.listEnvironments.mockReset().mockResolvedValue({ environments: ['default'] })
  mocks.getEnvironmentDiff.mockReset().mockResolvedValue({ from: 'default', to: 'staging', only_in_from: [], only_in_to: [], changed: [] })
  mocks.exportRoutes.mockReset().mockResolvedValue({ version: '1.0', exported_at: 1, environment: 'default', routes: [] })
  mocks.validateImport.mockReset().mockResolvedValue({ is_valid: true })
  mocks.importRoutes.mockReset().mockResolvedValue({ total: 3, created: 3, updated: 0, skipped: 0, errors: [] })
  mocks.createImportSnapshot.mockReset().mockRejectedValue(new Error('Not Found'))
  mocks.canEdit.mockReturnValue(true)
})

describe('v2 ImportExport — S16-U3 published_conflicts（已发布冲突）', () => {
  it('i18n key 双语存在（reportPublishedConflicts / actionPublishedConflict / diffPublishedConflictDetail）', () => {
    for (const key of ['reportPublishedConflicts', 'actionPublishedConflict', 'diffPublishedConflictDetail']) {
      expect(dig(zhCN, `v2.importExport.${key}`), `zh-CN 缺 ${key}`).toBeDefined()
      expect(dig(enUS, `v2.importExport.${key}`), `en-US 缺 ${key}`).toBeDefined()
    }
  })

  it('报告行：published_conflicts 非空 → imp-report-published-conflicts 渲染「已发布、需先下线才能覆盖：pkg-alpha」', async () => {
    const wrapper = await factory()
    await precheckWith(wrapper, { is_valid: false, conflicts: ['pkg-beta'], published_conflicts: ['pkg-alpha'], reason: '已发布路由不可覆盖' })
    const row = need(wrapper, 'imp-report-published-conflicts', '已发布冲突行')
    expect(row.text()).toContain('已发布、需先下线才能覆盖')
    expect(row.text()).toContain('pkg-alpha')
    // 既有 conflicts 行不受影响
    expect(need(wrapper, 'imp-report-conflicts', '同名冲突行').text()).toContain('pkg-beta')
  })

  it('键恒在空数组 → 不渲染该行（与其它问题行同款 v-if 门）', async () => {
    const wrapper = await factory()
    await precheckWith(wrapper, { is_valid: true, conflicts: [], published_conflicts: [], missing_plugins: [], missing_targets: [], cycle_warnings: [] })
    expect(one(wrapper, 'imp-report-published-conflicts').exists()).toBe(false)
  })

  it('diff 表：published_conflicts 条目动作列「已发布需先下线」+ 精确 detail；普通 conflicts 行保持泛化文案；同名双中时 published 优先', async () => {
    const wrapper = await factory()
    // pkg-dup 同时在 conflicts 与 published_conflicts：published（更精确）优先
    await precheckWith(wrapper, { is_valid: false, conflicts: ['pkg-beta', 'pkg-dup'], published_conflicts: ['pkg-alpha', 'pkg-dup'], reason: 'x' })
    const table = need(wrapper, 'imp-diff-table', '预检 diff 表')
    const rows = table.findAll('[data-testid="imp-diff-row"]')
    const rowOf = (name: string) => rows.find((r) => r.text().includes(name))
    const published = rowOf('pkg-alpha')
    expect(published, 'published 条目应有 diff 行').toBeTruthy()
    expect(published!.text()).toContain(t('v2.importExport.actionPublishedConflict'))
    expect(published!.text()).toContain(t('v2.importExport.diffPublishedConflictDetail'))
    const plain = rowOf('pkg-beta')
    expect(plain!.text(), '普通冲突行保持既有泛化文案').toContain(t('v2.importExport.diffConflictDetail'))
    const dup = rowOf('pkg-dup')
    expect(dup!.text(), '同名双中时 published 优先（不再显示泛化冲突）').not.toContain(t('v2.importExport.diffConflictDetail'))
    expect(dup!.text()).toContain(t('v2.importExport.actionPublishedConflict'))
  })

  it('包外 published 条目也进 diff 表（对齐 conflicts 包外补行先例）', async () => {
    const wrapper = await factory()
    await precheckWith(wrapper, { is_valid: false, conflicts: [], published_conflicts: ['ghost-route'], reason: 'x' })
    const rows = need(wrapper, 'imp-diff-table', 'diff 表').findAll('[data-testid="imp-diff-row"]')
    const ghost = rows.find((r) => r.text().includes('ghost-route'))
    expect(ghost, '包外 published 条目补行').toBeTruthy()
    expect(ghost!.text()).toContain(t('v2.importExport.actionPublishedConflict'))
  })

  it('导入结果表 errors[] 含「路由已发布，请先下线再导入覆盖」→ 逐条渲染（既有能力钉住，防回归）', async () => {
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    mocks.importRoutes.mockResolvedValue({
      total: 3, created: 0, updated: 0, skipped: 0,
      errors: [{ route_name: 'pkg-alpha', message: '路由已发布，请先下线再导入覆盖' }]
    })
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    const rows = wrapper.findAll('[data-testid="imp-result-row"]')
    expect(rows.length).toBe(1)
    expect(rows[0].text()).toContain('pkg-alpha')
    expect(rows[0].text()).toContain('路由已发布，请先下线再导入覆盖')
  })
})
