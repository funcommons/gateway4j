import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { installMemoryStorage } from '@/test-utils/memory-storage'
import { BusinessError } from '@/api/http'

/**
 * S18-U1-T：导入页签名强制提示 + 快照/回滚 Tab（契约 §16.1 S18-U1 行）。
 *
 * 后端事实（S18-B4/B5 已落地，主 agent 实播核对）：
 *  - POST /v1/routes/import/rollback body {snapshot_id, dry_run:true} = 只读预览，
 *    裸对象响应 {snapshot, current_counts, will_delete, will_restore, diff}，
 *    数字字段多为字符串（framework4j Long→String）——展示层一律 Number() 归一；
 *  - 真回滚 body {snapshot_id, confirm_snapshot_id}，confirm 不等 → 10100；
 *  - 预览与执行共用 2/min/IP 额度，超额 → 10500「请求过于频繁，请 60 秒后重试」；
 *  - 快照不存在 → 10601「快照不存在: <id>」（ErrorCode.ROUTE_NOT_FOUND）；
 *  - 服务端配置 gateway4j.import.signing-key 后 import / import/validate 被拒 →
 *    10100 且 message 含「签名」；浏览器端不持有密钥，UI 只负责讲清楚并指路
 *    （带签名的 OpenAPI / 服务端处理），不做任何 HMAC 计算。
 *
 * 口径：
 *  - 回滚入口 = ImportExport 第 4 个 Tab「快照与回滚」，canEdit('route') 门控
 *    （只读不渲染 Tab，envdiff 只读可用语义不受影响）；
 *  - 预览面板 imp-rollback-preview：大数字计数（当前 N → 恢复为 M / 将删除 X =
 *    will_delete.routes，与摘要行/危险文案同源）+ 差异三栏着色（将新增 / 同名不变 /
 *    将丢失 = diff.to_delete_count「当前有、快照没有」，列下小字防混读，计数 + 前 8 个
 *    名字 + 超出提示）；
 *  - 执行回滚 = 危险按钮 → FcDialog 确认框要求输入完整快照 id，输入不等时执行钮禁用；
 *  - 限流：10500 → imp-rollback-error 显示服务端原话 + imp-rollback-rate-limit-hint
 *    「预览与执行共用每分钟 2 次额度」，且绝不触发真回滚；
 *  - 预览失败（10601）→ 错误可见且面板不残留上一次的旧数据；
 *  - 签名：10100 + message 含「签名」→ imp-action-error 显示服务端原话（预检失败
 *    平时走 imp-report-reason 报告区，签名拒绝改走动作错误条）+ imp-signature-hint 指路；
 *    普通失败不显示指路提示；下一次动作开始时提示清除；
 *  - 回滚成功 → toast 回执 + emit rolled-back（父页 loadRoutes 刷新路由列表）。
 *
 * 请求形状（body 恰为 {snapshot_id, dry_run:true} / {snapshot_id, confirm_snapshot_id}）
 * 在 src/api/routes.test.ts「S18-U1 import snapshot & rollback」段钉死，本文件不重复。
 */
const mocks = vi.hoisted(() => ({
  exportRoutes: vi.fn(),
  validateImport: vi.fn(),
  importRoutes: vi.fn(),
  listRoutes: vi.fn(),
  createImportSnapshot: vi.fn(),
  rollbackPreview: vi.fn(),
  rollbackImport: vi.fn(),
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
  createImportSnapshot: mocks.createImportSnapshot,
  rollbackPreview: mocks.rollbackPreview,
  rollbackImport: mocks.rollbackImport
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
// 只替换 toast；Fc* 组件保留真实实现（P4a-2 先例）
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
/** dig 版 t() 不做 {name} 插值；带参 key 用本 shim 逐个替换（对齐 zh 源文案） */
function ti(key: string, params: Record<string, unknown>): string {
  return Object.entries(params).reduce(
    (msg, [k, v]) => msg.split(`{${k}}`).join(String(v)),
    String(dig(zhCN, key))
  )
}

function readPanelSource(): string {
  return fs.readFileSync(path.resolve(__dirname, '../ImportRollbackPanel.vue'), 'utf-8')
}

// ── fixtures ──────────────────────────────────────────────────────────────
const SNAPSHOT_ID = '881'

/** dry-run 预览响应（RouteController→ImportSnapshotService.previewRollback 形状；
 * current_counts 数字按后端实态给字符串，钉住 Number() 归一口径） */
const PREVIEW = {
  snapshot: { snapshot_id: SNAPSHOT_ID, route_count: 5, created_at: '2026-12-01T10:00:00Z' },
  current_counts: { routes: '12', conditions: '30', bindings: '8', canvases: '4', scg_definitions: '9' },
  will_delete: { routes: '12', conditions: '30', bindings: '8', canvases: '4', scg_definitions: '9' },
  will_restore: { routes: 5 },
  diff: {
    to_add_count: 3,
    to_add: ['snap-alpha', 'snap-beta', 'snap-gamma'],
    unchanged_count: 2,
    unchanged: ['common-a', 'common-b'],
    to_delete_count: 10,
    to_delete: ['cur-1', 'cur-2', 'cur-3', 'cur-4', 'cur-5', 'cur-6', 'cur-7', 'cur-8', 'cur-9', 'cur-10']
  }
}

const PKG = {
  version: '1.0',
  exported_at: 1700000000000,
  routes: [{
    route_name: 'pkg-alpha', route_type: 'BACKEND', path: '/pkg-alpha', upstream_url: 'http://up',
    sort_order: 1, remark: '', conditions: [], plugins: [], children: []
  }]
}
const PKG_TEXT = JSON.stringify(PKG)

// ── 挂载与查找 ────────────────────────────────────────────────────────────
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
/** 切 Tab：FcTabsPanel 内 .fc-tab 按文案定位 */
async function openTab(w: VueWrapper<any>, label: string) {
  const tab = one(w, 'imp-tabs').findAll('.fc-tab').find((b) => b.text().includes(label))
  expect(tab, `缺少 Tab「${label}」`).toBeDefined()
  await tab!.trigger('click')
  await flushPromises()
}
async function openRollback(w: VueWrapper<any>) {
  await openTab(w, t('v2.importExport.tabRollback'))
}
/** 预览面板可达：填快照 id → 点预览 → PREVIEW resolve */
async function previewWith(wrapper: VueWrapper<any>, id = SNAPSHOT_ID) {
  mocks.rollbackPreview.mockReset().mockResolvedValue(PREVIEW)
  await need(wrapper, 'imp-rollback-id-input', '快照 id 输入').setValue(id)
  await need(wrapper, 'imp-rollback-preview-btn', '预览钮').trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  installMemoryStorage()
  mocks.listRoutes.mockReset().mockResolvedValue([])
  mocks.listEnvironments.mockReset().mockResolvedValue({ environments: ['default', 'staging'] })
  mocks.getEnvironmentDiff.mockReset().mockResolvedValue({ from: 'default', to: 'staging', only_in_from: [], only_in_to: [], changed: [] })
  mocks.exportRoutes.mockReset().mockResolvedValue({ version: '1.0', exported_at: 1, environment: 'default', routes: [] })
  mocks.validateImport.mockReset().mockResolvedValue({ is_valid: true })
  mocks.importRoutes.mockReset().mockResolvedValue({ total: 1, created: 1, updated: 0, skipped: 0, errors: [] })
  mocks.createImportSnapshot.mockReset().mockRejectedValue(new Error('Not Found'))
  mocks.rollbackPreview.mockReset().mockResolvedValue(PREVIEW)
  mocks.rollbackImport.mockReset().mockResolvedValue({ restored: 5 })
  mocks.canEdit.mockReturnValue(true)
  mocks.toast.success.mockReset()
  mocks.toast.error.mockReset()
})

// ── i18n ──────────────────────────────────────────────────────────────────
const KEYS = [
  'tabRollback',
  'rollbackCreateSnapshot', 'rollbackSnapshotCreated',
  'rollbackSnapshotIdLabel', 'rollbackSnapshotIdPlaceholder', 'rollbackPreviewBtn',
  'rollbackSnapshotMeta', 'rollbackSummaryLine', 'rollbackDeleteLine', 'rollbackPurgeDetail',
  'rollbackCurrentCap', 'rollbackRestoreCap', 'rollbackDeleteCap',
  'rollbackColAdd', 'rollbackColUnchanged', 'rollbackColLose', 'rollbackColLoseHint', 'rollbackMoreNames',
  'rollbackExecBtn', 'rollbackQuotaNote', 'rollbackRateLimitHint',
  'rollbackConfirmTitle', 'rollbackDangerNote', 'rollbackConfirmInputLabel',
  'rollbackCancel', 'rollbackSuccess', 'rollbackFailed',
  'signatureHint'
].map((k) => `v2.importExport.${k}`)

describe('S18-U1 — i18n key 全表双语存在（铁律 6，v2.importExport.* 追加段）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── Tab 门控 ──────────────────────────────────────────────────────────────
describe('S18-U1 — 快照与回滚 Tab（canEdit 门控，放最后不改既有 Tab 顺序）', () => {
  it('canEdit=true → 第 4 个 Tab「快照与回滚」；既有三 Tab 顺序不变（导出/导入/环境对比在前）', async () => {
    const wrapper = await factory()
    const tabs = one(wrapper, 'imp-tabs').findAll('.fc-tab')
    expect(tabs.length, '四 Tab').toBe(4)
    expect(tabs[3].text()).toBe(t('v2.importExport.tabRollback'))
    await openRollback(wrapper)
    expect(need(wrapper, 'imp-rollback-panel', '回滚面板').exists()).toBe(true)
    expect(one(wrapper, 'imp-import-panel').exists()).toBe(false)
  })

  it("canEdit=false → 不渲染回滚 Tab（仍 3 Tab）；imp-rollback-panel 与全部回滚入口退场", async () => {
    mocks.canEdit.mockReturnValue(false)
    const wrapper = await factory()
    const tabs = one(wrapper, 'imp-tabs').findAll('.fc-tab')
    expect(tabs.length, '只读仍三 Tab').toBe(3)
    expect(tabs.map((b) => b.text())).not.toContain(t('v2.importExport.tabRollback'))
    expect(one(wrapper, 'imp-rollback-panel').exists()).toBe(false)
    expect(one(wrapper, 'imp-snapshot-create-btn').exists()).toBe(false)
    expect(one(wrapper, 'imp-rollback-preview-btn').exists()).toBe(false)
    expect(one(wrapper, 'imp-rollback-exec-btn').exists()).toBe(false)
  })
})

// ── ① 创建快照 ────────────────────────────────────────────────────────────
describe('S18-U1 — 创建快照（POST /v1/routes/import/snapshot）', () => {
  it('点击创建 → createImportSnapshot 调用；成功后 imp-snapshot-created 显示 #id（N 条路由）', async () => {
    mocks.createImportSnapshot.mockResolvedValue({ snapshot_id: SNAPSHOT_ID, route_count: 5 })
    const wrapper = await factory()
    await openRollback(wrapper)
    await need(wrapper, 'imp-snapshot-create-btn', '创建快照钮').trigger('click')
    await flushPromises()
    expect(mocks.createImportSnapshot).toHaveBeenCalledTimes(1)
    const note = need(wrapper, 'imp-snapshot-created', '快照回执')
    expect(note.text()).toContain(`#${SNAPSHOT_ID}`)
    expect(note.text()).toContain('5 条路由')
    expect(one(wrapper, 'imp-rollback-error').exists()).toBe(false)
  })

  it('创建失败 → imp-rollback-error 含原因；成功回执不残留', async () => {
    mocks.createImportSnapshot.mockRejectedValue(new Error('snapshot boom'))
    const wrapper = await factory()
    await openRollback(wrapper)
    await need(wrapper, 'imp-snapshot-create-btn', '创建快照钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-rollback-error', '面板错误条').text()).toContain('snapshot boom')
    expect(one(wrapper, 'imp-snapshot-created').exists()).toBe(false)
  })
})

// ── ② dry-run 预览 ────────────────────────────────────────────────────────
describe('S18-U1 — 回滚预览（dry_run=true，计数 + 差异三栏）', () => {
  it('id 为空 → 预览钮禁用且点击不发请求', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    const btn = need(wrapper, 'imp-rollback-preview-btn', '预览钮')
    expect(btn.attributes('disabled')).toBeDefined()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.rollbackPreview).not.toHaveBeenCalled()
  })

  it('输入快照 id → 点预览 → rollbackPreview 收到该 id（body 形状在 api 层钉死）；面板渲染', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    expect(mocks.rollbackPreview).toHaveBeenCalledTimes(1)
    expect(mocks.rollbackPreview).toHaveBeenCalledWith(SNAPSHOT_ID)
    expect(need(wrapper, 'imp-rollback-preview', '预览面板').exists()).toBe(true)
    expect(one(wrapper, 'imp-rollback-error').exists()).toBe(false)
  })

  it('计数带 Phrase：「当前 12 条 → 恢复为 5 条」「将删除 12 条」；大数字三块按字符串数值归一', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    const summary = need(wrapper, 'imp-rollback-summary', '计数摘要')
    expect(summary.text()).toContain(ti('v2.importExport.rollbackSummaryLine', { current: 12, restore: 5 }))
    // 摘要「将删除 X 条」与大数字同源（will_delete.routes），非 diff.to_delete_count
    expect(summary.text()).toContain(ti('v2.importExport.rollbackDeleteLine', { count: 12 }))
    // current_counts.routes / will_delete.routes 后端实态是字符串（Long→String），展示层 Number() 归一
    expect(need(wrapper, 'imp-rollback-current-count', '当前大数字').text()).toContain('12')
    expect(need(wrapper, 'imp-rollback-restore-count', '恢复为大数字').text()).toContain('5')
    expect(need(wrapper, 'imp-rollback-will-delete-count', '将删除大数字').text()).toContain('12')
    // 快照 meta：#id 与快照路由数
    const meta = need(wrapper, 'imp-rollback-snapshot-meta', '快照信息')
    expect(meta.text()).toContain(`#${SNAPSHOT_ID}`)
    expect(meta.text()).toContain('5 条路由')
  })

  it('差异三栏着色：将新增 3 / 同名不变 2 / 将丢失 10（列下附「当前有、快照没有」小字）；各栏前 8 个名字 + 超出提示', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    expect(need(wrapper, 'imp-rollback-col-add', '新增栏').text()).toContain(t('v2.importExport.rollbackColAdd'))
    expect(need(wrapper, 'imp-rollback-add-count', '新增计数').text()).toContain('3')
    expect(need(wrapper, 'imp-rollback-col-unchanged', '不变栏').text()).toContain(t('v2.importExport.rollbackColUnchanged'))
    expect(need(wrapper, 'imp-rollback-unchanged-count', '不变计数').text()).toContain('2')
    expect(need(wrapper, 'imp-rollback-col-delete', '丢失栏').text()).toContain(t('v2.importExport.rollbackColLose'))
    expect(need(wrapper, 'imp-rollback-delete-count', '丢失计数').text()).toContain('10')
    expect(need(wrapper, 'imp-rollback-delete-hint', '防混读小字').text()).toContain(t('v2.importExport.rollbackColLoseHint'))
    const addLis = need(wrapper, 'imp-rollback-add-names', '新增名单').findAll('li')
    expect(addLis.map((li) => li.text())).toEqual(['snap-alpha', 'snap-beta', 'snap-gamma'])
    expect(need(wrapper, 'imp-rollback-unchanged-names', '不变名单').findAll('li').length).toBe(2)
    // to_delete 10 个名字 → 名单截前 8 个 + more 行
    const delLis = need(wrapper, 'imp-rollback-delete-names', '删除名单').findAll('li')
    expect(delLis.length, '名单截前 8 个').toBe(8)
    expect(delLis[0].text()).toBe('cur-1')
    expect(need(wrapper, 'imp-rollback-delete-more', '超出提示').text())
      .toContain(ti('v2.importExport.rollbackMoreNames', { n: 2 }))
    expect(one(wrapper, 'imp-rollback-add-more').exists()).toBe(false)
  })

  it('will_delete 四附表计数行渲染（条件/绑定/画布/SCG 定义随主路由一并清空）', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    const detail = need(wrapper, 'imp-rollback-purge-detail', '附表清空行')
    expect(detail.text()).toContain('30')
    expect(detail.text()).toContain('8')
    expect(detail.text()).toContain('4')
    expect(detail.text()).toContain('9')
  })

  it('反例钉（U1 实播打回项）：will_delete.routes 与 diff.to_delete_count 不等时各自显示各自值（7 vs 0，互不串源）', async () => {
    // 实播载荷形态：will_delete.routes="7"（清空重灌的当前全部路由）、
    // diff.to_delete_count=0（当前有、快照没有 = 真正会丢失的名单为空）
    mocks.rollbackPreview.mockReset().mockResolvedValue({
      ...PREVIEW,
      snapshot: { snapshot_id: '770', route_count: 5, created_at: '2026-12-01T10:00:00Z' },
      will_delete: { routes: '7', conditions: '30', bindings: '8', canvases: '4', scg_definitions: '9' },
      diff: { to_add_count: 3, to_add: ['snap-alpha'], unchanged_count: 2, unchanged: ['common-a'], to_delete_count: 0, to_delete: [] }
    })
    const wrapper = await factory()
    await openRollback(wrapper)
    await need(wrapper, 'imp-rollback-id-input', '快照 id 输入').setValue('770')
    await need(wrapper, 'imp-rollback-preview-btn', '预览钮').trigger('click')
    await flushPromises()
    // 大数字「将删除」= will_delete.routes，与摘要行同源
    expect(need(wrapper, 'imp-rollback-will-delete-count', '将删除大数字').text()).toContain('7')
    expect(need(wrapper, 'imp-rollback-summary', '计数摘要').text())
      .toContain(ti('v2.importExport.rollbackDeleteLine', { count: 7 }))
    // 差异列「将丢失」= diff.to_delete_count，列下小字防与大数字混读
    expect(need(wrapper, 'imp-rollback-delete-count', '丢失计数').text()).toContain('0')
    expect(need(wrapper, 'imp-rollback-col-delete', '丢失栏').text()).toContain(t('v2.importExport.rollbackColLose'))
    expect(need(wrapper, 'imp-rollback-delete-hint', '防混读小字').text()).toContain(t('v2.importExport.rollbackColLoseHint'))
    expect(one(wrapper, 'imp-rollback-delete-names').exists()).toBe(false)
  })
})

// ── ③ 确认框与执行 ────────────────────────────────────────────────────────
describe('S18-U1 — 执行回滚（危险按钮 → 确认框输入完整快照 id）', () => {
  it('危险钮初始不渲染确认框；点击 → imp-rollback-confirm-dialog + 危险文案（N/M 与不可撤销）', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    expect(one(wrapper, 'imp-rollback-confirm-dialog').exists()).toBe(false)
    await need(wrapper, 'imp-rollback-exec-btn', '执行回滚危险钮').trigger('click')
    await flushPromises()
    const dlg = need(wrapper, 'imp-rollback-confirm-dialog', '确认框')
    expect(dlg.text()).toContain(ti('v2.importExport.rollbackDangerNote', { current: 12, restore: 5 }))
    expect(wrapper.find('.fc-dialog__title').text()).toContain(t('v2.importExport.rollbackConfirmTitle'))
  })

  it('确认输入不等 → 执行钮禁用；输入完整快照 id → 解禁；点击 → rollbackImport(该 id) 且 dry_run 不为 true', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    await need(wrapper, 'imp-rollback-exec-btn', '执行回滚危险钮').trigger('click')
    await flushPromises()
    const execBtn = need(wrapper, 'imp-rollback-confirm-exec-btn', '确认执行钮')
    expect(execBtn.attributes('disabled'), '未输入时禁用').toBeDefined()
    await need(wrapper, 'imp-rollback-confirm-input', '确认输入').setValue('88')
    expect(one(wrapper, 'imp-rollback-confirm-exec-btn').attributes('disabled'), '输入不等时仍禁用').toBeDefined()
    await need(wrapper, 'imp-rollback-confirm-input', '确认输入').setValue(SNAPSHOT_ID)
    expect(one(wrapper, 'imp-rollback-confirm-exec-btn').attributes('disabled'), '完整 id 后解禁').toBeUndefined()
    await one(wrapper, 'imp-rollback-confirm-exec-btn').trigger('click')
    await flushPromises()
    expect(mocks.rollbackImport).toHaveBeenCalledTimes(1)
    expect(mocks.rollbackImport).toHaveBeenCalledWith(SNAPSHOT_ID)
    expect(one(wrapper, 'imp-rollback-confirm-dialog').exists()).toBe(false)
  })

  it('回滚成功 → toast 回执含快照 id + emit rolled-back（父页 loadRoutes 刷新，listRoutes 2 次）+ 预览面板清空', async () => {
    mocks.rollbackImport.mockResolvedValue({ restored: 5 })
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    await need(wrapper, 'imp-rollback-exec-btn', '执行回滚危险钮').trigger('click')
    await flushPromises()
    await need(wrapper, 'imp-rollback-confirm-input', '确认输入').setValue(SNAPSHOT_ID)
    await one(wrapper, 'imp-rollback-confirm-exec-btn').trigger('click')
    await flushPromises()
    expect(mocks.rollbackImport).toHaveBeenCalledTimes(1)
    expect(mocks.toast.success).toHaveBeenCalledWith(ti('v2.importExport.rollbackSuccess', { id: SNAPSHOT_ID, restored: 5 }))
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'imp-rollback-preview').exists()).toBe(false)
  })

  it('取消 → 关闭确认框、不发 rollbackImport、预览面板保留', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    await need(wrapper, 'imp-rollback-exec-btn', '执行回滚危险钮').trigger('click')
    await flushPromises()
    await need(wrapper, 'imp-rollback-cancel-btn', '取消钮').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'imp-rollback-confirm-dialog').exists()).toBe(false)
    expect(mocks.rollbackImport).not.toHaveBeenCalled()
    expect(one(wrapper, 'imp-rollback-preview').exists()).toBe(true)
  })
})

// ── ④ 限流（10500，预览/执行共用 2/min/IP）────────────────────────────────
describe('S18-U1 — 限流（10500 → 服务端原话 + 共用额度提示，绝不执行）', () => {
  it('预览遇 429/10500 → imp-rollback-error 显示原话 + imp-rollback-rate-limit-hint；预览面板不渲染、不触发执行', async () => {
    mocks.rollbackPreview.mockRejectedValue(new BusinessError(10500, '请求过于频繁，请 60 秒后重试'))
    const wrapper = await factory()
    await openRollback(wrapper)
    await need(wrapper, 'imp-rollback-id-input', '快照 id 输入').setValue(SNAPSHOT_ID)
    await need(wrapper, 'imp-rollback-preview-btn', '预览钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-rollback-error', '面板错误条').text()).toContain('请求过于频繁，请 60 秒后重试')
    expect(need(wrapper, 'imp-rollback-rate-limit-hint', '共用额度提示').text())
      .toContain(t('v2.importExport.rollbackRateLimitHint'))
    expect(one(wrapper, 'imp-rollback-preview').exists()).toBe(false)
    expect(mocks.rollbackImport).not.toHaveBeenCalled()
  })

  it('执行遇 10500 → 确认框关闭、错误与额度提示可见、rollbackImport 仅 1 次', async () => {
    mocks.rollbackImport.mockRejectedValue(new BusinessError(10500, '请求过于频繁，请 60 秒后重试'))
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper)
    await need(wrapper, 'imp-rollback-exec-btn', '执行回滚危险钮').trigger('click')
    await flushPromises()
    await need(wrapper, 'imp-rollback-confirm-input', '确认输入').setValue(SNAPSHOT_ID)
    await one(wrapper, 'imp-rollback-confirm-exec-btn').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'imp-rollback-confirm-dialog').exists()).toBe(false)
    expect(need(wrapper, 'imp-rollback-error', '面板错误条').text()).toContain('请求过于频繁')
    expect(one(wrapper, 'imp-rollback-rate-limit-hint').exists()).toBe(true)
    expect(mocks.rollbackImport).toHaveBeenCalledTimes(1)
    expect(mocks.toast.success).not.toHaveBeenCalled()
  })
})

// ── ⑤ 预览失败（10601）→ 错误可见、面板不残留旧数据 ────────────────────────
describe('S18-U1 — 预览失败（10601 快照不存在）', () => {
  it('10601 → imp-rollback-error 含「快照不存在」；此前成功渲染的旧预览面板整体退场', async () => {
    const wrapper = await factory()
    await openRollback(wrapper)
    await previewWith(wrapper, SNAPSHOT_ID)
    expect(one(wrapper, 'imp-rollback-preview').exists()).toBe(true)
    mocks.rollbackPreview.mockRejectedValue(new BusinessError(10601, '快照不存在: 999'))
    await need(wrapper, 'imp-rollback-id-input', '快照 id 输入').setValue('999')
    await need(wrapper, 'imp-rollback-preview-btn', '预览钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-rollback-error', '面板错误条').text()).toContain('快照不存在')
    expect(one(wrapper, 'imp-rollback-preview').exists()).toBe(false)
    expect(one(wrapper, 'imp-rollback-exec-btn').exists()).toBe(false)
  })

  it('非限流失败 → imp-rollback-rate-limit-hint 不渲染', async () => {
    mocks.rollbackPreview.mockRejectedValue(new BusinessError(10601, '快照不存在: 999'))
    const wrapper = await factory()
    await openRollback(wrapper)
    await need(wrapper, 'imp-rollback-id-input', '快照 id 输入').setValue('999')
    await need(wrapper, 'imp-rollback-preview-btn', '预览钮').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'imp-rollback-error').exists()).toBe(true)
    expect(one(wrapper, 'imp-rollback-rate-limit-hint').exists()).toBe(false)
  })
})

// ── ⑥ 签名强制（10100 + message 含「签名」）→ 指路提示 ────────────────────
describe('S18-U1 — 签名强制提示（imp-signature-hint，只在错误发生时展示）', () => {
  const SIGN_MSG = '服务端已启用接口签名校验，本次导入被拒绝（缺少签名）'

  it('平时不占位：未发生签名拒绝 → imp-signature-hint 不渲染', async () => {
    const wrapper = await factory()
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(false)
  })

  it('导入遇 10100+签名 → imp-action-error 显示服务端原话 + imp-signature-hint 指路；结果表不渲染', async () => {
    mocks.importRoutes.mockRejectedValue(new BusinessError(10100, SIGN_MSG))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain(SIGN_MSG)
    const hint = need(wrapper, 'imp-signature-hint', '签名指路提示')
    expect(hint.text()).toContain(t('v2.importExport.signatureHint'))
    expect(one(wrapper, 'imp-result-table').exists()).toBe(false)
    expect(mocks.toast.success).not.toHaveBeenCalled()
  })

  it('预检遇 10100+签名 → 改走 imp-action-error + 指路提示（不落 imp-report-reason 报告区）', async () => {
    mocks.validateImport.mockRejectedValue(new BusinessError(10100, SIGN_MSG))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-precheck-btn', '预检钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain(SIGN_MSG)
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(true)
    expect(one(wrapper, 'imp-report').exists()).toBe(false)
  })

  it('普通 10100（message 无「签名」）→ 不显示指路提示', async () => {
    mocks.importRoutes.mockRejectedValue(new BusinessError(10100, '路由包结构无效：缺少 routes 数组'))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain('路由包结构无效')
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(false)
  })

  it('下一次动作开始时提示清除：签名拒绝后再次导入成功 → imp-signature-hint 与 imp-action-error 都退场', async () => {
    mocks.importRoutes.mockRejectedValueOnce(new BusinessError(10100, SIGN_MSG))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(true)
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(false)
    expect(one(wrapper, 'imp-action-error').exists()).toBe(false)
    expect(mocks.toast.success).toHaveBeenCalledWith(t('v2.importExport.importSuccess'))
  })
})

// ── ⑥b 签名拒绝改按错误码分流：10610 IMPORT_PACKAGE_SIGNATURE_DENIED 为主 ──
// S20-B1（后端 b977c25）：导入预检/导入被签名拒绝从「10100 + message 含『签名』」
// 迁到专用码 10610（message「导入包签名校验失败: …」仍含「签名」）。前端判定改
// code === 10610 为主，保留 10100+「签名」message 分支作旧 jar 混跑期兼容。
describe('S20-B1 — 签名拒绝按 10610 分流（新码主分支，10100+文案兼容）', () => {
  const NEW_MSG = '导入包签名校验失败: 缺少 X-Signature 头'

  it('导入遇 10610（message 含「签名」）→ imp-signature-hint 指路 + imp-action-error 服务端原话', async () => {
    mocks.importRoutes.mockRejectedValue(new BusinessError(10610, NEW_MSG))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain(NEW_MSG)
    expect(need(wrapper, 'imp-signature-hint', '签名指路提示').exists()).toBe(true)
  })

  it('导入遇 10610 且 message 不含「签名」→ 码即语义，hint 仍渲染（旧文案判定下此例为红）', async () => {
    mocks.importRoutes.mockRejectedValue(new BusinessError(10610, 'signature verify failed: bad hmac'))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-import-btn', '导入钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-signature-hint', '签名指路提示').exists()).toBe(true)
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain('signature verify failed')
  })

  it('兼容：预检遇 10610 → 改走 imp-action-error + 指路提示（不落 imp-report-reason 报告区）', async () => {
    mocks.validateImport.mockRejectedValue(new BusinessError(10610, NEW_MSG))
    const wrapper = await factory()
    ;(wrapper.vm as any).jsonText = PKG_TEXT
    await need(wrapper, 'imp-precheck-btn', '预检钮').trigger('click')
    await flushPromises()
    expect(need(wrapper, 'imp-action-error', '动作错误条').text()).toContain(NEW_MSG)
    expect(one(wrapper, 'imp-signature-hint').exists()).toBe(true)
    expect(one(wrapper, 'imp-report').exists()).toBe(false)
  })
})

// ── 面板源码契约 ──────────────────────────────────────────────────────────
describe('S18-U1 — ImportRollbackPanel 源码契约', () => {
  it('无 <el- 直用；template 无 CJK（文案一律 t()）；不做任何前端 HMAC/签名计算', () => {
    const source = readPanelSource()
    expect(source).not.toMatch(/<el-/)
    expect(source.match(/<template>[\s\S]*<\/template>/)?.[0] ?? '').not.toMatch(/[一-鿿　-〿！-～]/)
    expect(source).not.toMatch(/hmac|HMAC|createHmac|sign\(/)
  })

  it('import 面钉死：@/api/routes 仅 3 成员；@/api/http 仅错误识别常量', () => {
    const source = readPanelSource()
    const routesBlock = source.match(/import\s*\{[^}]*\}\s*from\s*'@\/api\/routes'/)?.[0] ?? ''
    expect(routesBlock, '面板需从 @/api/routes 具名导入').toBeTruthy()
    for (const allowed of ['createImportSnapshot', 'rollbackPreview', 'rollbackImport']) {
      expect(routesBlock).toContain(allowed)
    }
    const httpBlock = source.match(/import\s*\{[^}]*\}\s*from\s*'@\/api\/http'/)?.[0] ?? ''
    expect(httpBlock, '面板需从 @/api/http 具名导入错误识别').toBeTruthy()
    expect(httpBlock).toContain('BusinessError')
    expect(httpBlock).toContain('ERR_RATE_LIMITED')
  })
})
