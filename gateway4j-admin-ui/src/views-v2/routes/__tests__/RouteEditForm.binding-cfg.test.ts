/**
 * S24-U3-T（契约 docs/archive/ui-v2/实施契约.md §16.7）：路由表单「路由段位置」跟随位置模型。
 *
 * 票面 A 件（先红是预期：C 步落 RouteEditForm.vue + src/api/routes.ts BindingDto）：
 * - 绑定弹窗配置项 label 改「位置配置（覆盖定义配置）」（v2.edit.bindingConfig 改口径）+
 *   帮助文案（只写要覆盖的键；{} = 全用定义配置；此处配置现在真正生效）。
 * - 表单旁只读显示生效配置 ref-binding-effective（编辑既有绑定 = listBindings 行下发的
 *   effective_config；新绑定后端尚未计算 → '—'，缺口不造数）。
 * - 行内校验 ref-f-binding-config-error：保存（弹窗确定）前必须是 JSON 对象（空串 = '{}'
 *   放行，既有 payload 归一口径）；非对象（数组/标量/语法错）→ 行内错误 + 弹窗不关 + 绑定行不变。
 * - 保存守卫：任一绑定行 binding_config 不是 JSON 对象 → ref-save-error + 不发 updateRoute
 *   （后端也会 10100，前端先拦）。
 * - 候选覆盖标签 ref-pick-override-{plugin_id}：弹窗内选中的候选定义已在共享段
 *   （plugin-chain 的 scope=GLOBAL 项 + overridden 项 = 共享段成员全集）→
 *   「共享段 · 绑定即覆盖」小标签；非共享段候选无标签。
 *
 * mock 基座 = RouteEditForm.test.ts（@/api/routes 六成员 + @/api/plugins 一成员 + http/
 * confirm/permission/environment/toast 同款；vm 通道 ⑥ 驱动 FcSelect）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  getRoute: vi.fn(),
  listRoutes: vi.fn(),
  updateRoute: vi.fn(),
  validateRoute: vi.fn(),
  listBindings: vi.fn(),
  getPluginChain: vi.fn(),
  listBuiltinTypes: vi.fn(),
  mapFieldErrors: vi.fn(() => ({}) as Record<string, string>),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  getRoute: mocks.getRoute,
  listRoutes: mocks.listRoutes,
  updateRoute: mocks.updateRoute,
  validateRoute: mocks.validateRoute,
  listBindings: mocks.listBindings,
  getPluginChain: mocks.getPluginChain
}))
vi.mock('@/api/plugins', () => ({
  listBuiltinTypes: mocks.listBuiltinTypes
}))
vi.mock('@/api/http', async (importOriginal) => {
  const actual = await importOriginal<Record<string, unknown>>()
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
const envState = vi.hoisted(() => ({
  available: true,
  current: 'prod',
  options: [
    { value: 'prod', label: 'prod' },
    { value: 'dev', label: 'dev' }
  ]
}))
vi.mock('@/store/environment', () => ({
  useEnvironments: () => envState
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<Record<string, unknown>>()
  return { ...actual, toast: mocks.toast }
})

import RouteEditForm from '@/views-v2/routes/RouteEditForm.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// S24-U3b：字面 {} 按 vue-i18n 字面量插值转义为 {'{}'}；本助手把转义还原成运行时渲染
// 结果，供「文案在场」断言继续拿 zh 源文案对照（裸 dig 直比会撞上转义语法本身）
const renderedZh = (key: string) => String(dig(zhCN, key)).replace(/\{'([^']*)'\}/g, '$1')

// ── fixtures ───────────────────────────────────────────────────────────────

function makeRoute(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', sort_order: 1, remark: '',
    parent_route_id: null, tags: '', environment: 'prod',
    status: 'DRAFT', config_version: '42',
    conditions: [], children: [], ...over
  }
}

function makeBinding(id: string, over: Record<string, unknown> = {}) {
  return {
    binding_id: id, plugin_id: 'p1', plugin_name: 'rate-limit',
    binding_config: '{"limit":10}',
    effective_config: '{"limit":10}', // S24 契约：GET /v1/routes/{id}/plugins 行必带
    sort_order: 0, ...over
  }
}

function defaultBindings() {
  return [
    makeBinding('b1'),
    makeBinding('b2', { plugin_id: 'p2', plugin_name: 'signature', binding_config: '{"mode":"strict"}', effective_config: '{"mode":"strict"}', sort_order: 1 })
  ]
}

/** plugin-chain：p1 在共享段（GLOBAL）、g2 被本路由路由段覆盖、p9 本路由路由段 */
function defaultChain() {
  return {
    route_id: 'r1',
    route_name: 'r1_svc',
    chain: [
      { plugin_id: 'p1', plugin_name: 'rate-limit', scope: 'GLOBAL', sort_order: 1, binding_config: '{}', effective_config: '{"limit":10}', stages: [] },
      { plugin_id: 'p9', plugin_name: 'audit', scope: 'ROUTE', sort_order: 2, binding_config: '{"k":"v"}', effective_config: '{"k":"v"}', stages: [] }
    ],
    overridden: [{ plugin_id: 'g2', plugin_name: 'ip-filter', binding_id: '97' }]
  }
}

async function factory(routeId = 'r1'): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/:id/detail', component: { template: '<div />' } },
      { path: '/v2/nowhere', component: { template: '<div />' } }
    ]
  })
  await router.push('/v2/routes/x/detail')
  await router.isReady()
  const wrapper = mount(RouteEditForm, {
    props: { routeId },
    global: { plugins: [ElementPlus, createPinia(), i18n, router] }
  })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const need = (w: VueWrapper<any>, tid: string, why = tid) => {
  const el = one(w, tid)
  expect(el.exists(), `缺少 data-testid=${tid}（${why}）`).toBe(true)
  return el
}
const vmOf = (w: VueWrapper<any>) => w.vm as any

beforeEach(() => {
  setActivePinia(createPinia())
  envState.available = true
  envState.current = 'prod'
  mocks.getRoute.mockReset().mockImplementation(async (id: string) => makeRoute(id))
  mocks.listRoutes.mockReset().mockResolvedValue([])
  mocks.updateRoute.mockReset().mockResolvedValue(makeRoute('r1'))
  mocks.validateRoute.mockReset().mockResolvedValue({})
  mocks.listBindings.mockReset().mockResolvedValue(defaultBindings())
  mocks.getPluginChain.mockReset().mockResolvedValue(defaultChain())
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([
    { plugin_id: 'rate-limit', plugin_name: 'rate-limit', stages: [] },
    { plugin_id: 'signature', plugin_name: 'signature', stages: [] },
    { plugin_id: 'groovy-demo', plugin_name: 'groovy-demo', stages: [] }
  ])
  mocks.mapFieldErrors.mockReset().mockReturnValue({})
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReset().mockReturnValue(true)
})

// ── i18n：本票新 key 双语存在 + bindingConfig 改口径 ───────────────────────

const NEW_KEYS = ['bindingConfigHint', 'bindingConfigInvalid', 'bindingEffective', 'bindingOverrideTag']
  .map((k) => `v2.edit.${k}`)

describe('S24-U3 — i18n key 双语存在（铁律 6）', () => {
  it.each(NEW_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('bindingConfig 改位置口径：「位置配置（覆盖定义配置）」，不再叫「插件配置/路由级配置」（zh/en）', () => {
    expect(String(dig(zhCN, 'v2.edit.bindingConfig'))).toContain('位置配置')
    expect(String(dig(zhCN, 'v2.edit.bindingConfig'))).toContain('覆盖')
    expect(String(dig(enUS, 'v2.edit.bindingConfig'))).toContain('Placement')
  })
})

// ── 弹窗：label / 帮助文案 / 生效配置只读 ──────────────────────────────────

describe('S24-U3-A — 绑定弹窗：位置配置 label + 帮助文案 + 生效配置只读', () => {
  it('编辑既有绑定：label = bindingConfig 新口径 + 帮助文案在场 + ref-binding-effective = 行下发的 effective_config', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'ref-binding-edit-b1').trigger('click')
    await flushPromises()
    const dialog = need(wrapper, 'ref-binding-dialog')
    expect(dialog.text()).toContain(t('v2.edit.bindingConfig'))
    expect(dialog.text()).toContain(renderedZh('v2.edit.bindingConfigHint'))
    const eff = need(wrapper, 'ref-binding-effective')
    expect(eff.text()).toContain('{"limit":10}')
  })

  it('新建绑定（后端尚未计算生效配置）→ ref-binding-effective 落 —（缺口不造数）', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'ref-binding-add').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'ref-binding-effective').text()).toContain('—')
  })
})

// ── 行内校验：binding_config 必须是 JSON 对象（空串 = {} 放行；S24-U3b 起输入即校验）──

/** 打开新建绑定弹窗并选好候选（不动配置） */
async function openNewBindingDialog(wrapper: VueWrapper<any>) {
  await one(wrapper, 'ref-binding-add').trigger('click')
  await flushPromises()
  vmOf(wrapper).bindingForm.plugin_id = 'groovy-demo'
  await flushPromises()
}

/** 改位置配置（S24-U3b：输入即校验，flush 后错误位即时反映） */
async function setBindingConfig(wrapper: VueWrapper<any>, config: string) {
  vmOf(wrapper).bindingForm.binding_config = config
  await flushPromises()
}

/** 旧路径：配置 + 点确定（保存守卫用例沿用） */
async function openNewDialogAndSetConfig(wrapper: VueWrapper<any>, config: string) {
  await openNewBindingDialog(wrapper)
  await setBindingConfig(wrapper, config)
  await one(wrapper, 'ref-binding-dialog-save').trigger('click')
  await flushPromises()
}

describe('S24-U3-A — 位置配置行内校验（ref-f-binding-config-error，前端先拦 10100）', () => {
  it('S24-U3b 校验时机：非法 JSON（语法错）输入即报行内错误（不点确定也报），绑定行不变', async () => {
    const { wrapper } = await factory()
    const before = vmOf(wrapper).bindings.length
    await openNewBindingDialog(wrapper)
    await setBindingConfig(wrapper, '{"a":')
    const err = need(wrapper, 'ref-f-binding-config-error')
    expect(err.text()).toContain(t('v2.edit.bindingConfigInvalid'))
    expect(vmOf(wrapper).bindings.length).toBe(before)
  })

  it('S24-U3b 合法 JSON 但不是对象（数组 / 标量）→ 输入即拦下', async () => {
    const { wrapper } = await factory()
    await openNewBindingDialog(wrapper)
    await setBindingConfig(wrapper, '[1,2]')
    expect(need(wrapper, 'ref-f-binding-config-error').exists()).toBe(true)
    await setBindingConfig(wrapper, '"str"')
    expect(need(wrapper, 'ref-f-binding-config-error').exists()).toBe(true)
  })

  it('S24-U3b 改合法（对象 / 空串）→ 错误位立即清除', async () => {
    const { wrapper } = await factory()
    await openNewBindingDialog(wrapper)
    await setBindingConfig(wrapper, '[1,2]')
    expect(need(wrapper, 'ref-f-binding-config-error').exists()).toBe(true)
    await setBindingConfig(wrapper, '{"k":"v"}')
    expect(one(wrapper, 'ref-f-binding-config-error').exists()).toBe(false)
    await setBindingConfig(wrapper, '')
    expect(one(wrapper, 'ref-f-binding-config-error').exists()).toBe(false)
  })

  it('保存守卫保留：非法输入点确定 → 行内错误 + 弹窗不关 + 绑定行不变', async () => {
    const { wrapper } = await factory()
    const before = vmOf(wrapper).bindings.length
    await openNewDialogAndSetConfig(wrapper, '{"a":')
    expect(need(wrapper, 'ref-f-binding-config-error').exists()).toBe(true)
    expect(one(wrapper, 'ref-binding-dialog').exists(), '校验失败弹窗不得关闭').toBe(true)
    expect(vmOf(wrapper).bindings.length).toBe(before)
  })

  it('合法对象 / 空串（= {}）→ 放行关弹窗，错误位清空', async () => {
    const { wrapper } = await factory()
    await openNewDialogAndSetConfig(wrapper, '{"k":"v"}')
    expect(one(wrapper, 'ref-f-binding-config-error').exists()).toBe(false)
    expect(one(wrapper, 'ref-binding-dialog').exists()).toBe(false)
    await openNewDialogAndSetConfig(wrapper, '')
    expect(one(wrapper, 'ref-f-binding-config-error').exists()).toBe(false)
    expect(one(wrapper, 'ref-binding-dialog').exists()).toBe(false)
  })
})

// ── 保存守卫：绑定行里有非 JSON 对象 → 阻断不发 PATCH ─────────────────────

describe('S24-U3-A — 保存守卫：绑定行位置配置非法 → ref-save-error + 不发 updateRoute', () => {
  it('listBindings 回来坏配置行 → 保存被前端拦下（后端 10100 前置）', async () => {
    mocks.listBindings.mockResolvedValue([
      makeBinding('b1', { binding_config: 'not-json', effective_config: '{"limit":10}' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    const err = one(wrapper, 'ref-save-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.edit.bindingConfigInvalid'))
    expect(mocks.updateRoute).not.toHaveBeenCalled()
  })
})

// ── 候选覆盖标签：ref-pick-override-{plugin_id} ───────────────────────────

describe('S24-U3-A — 候选覆盖标签（已在共享段的定义：绑定即覆盖）', () => {
  it('选中共享段定义（p1=GLOBAL / g2=overridden 成员）→ ref-pick-override-{id}「共享段 · 绑定即覆盖」；非共享段候选无标签', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'ref-binding-add').trigger('click')
    await flushPromises()

    vmOf(wrapper).bindingForm.plugin_id = 'p1'
    await flushPromises()
    const tag = need(wrapper, 'ref-pick-override-p1')
    expect(tag.text()).toContain(t('v2.edit.bindingOverrideTag'))

    vmOf(wrapper).bindingForm.plugin_id = 'g2'
    await flushPromises()
    expect(need(wrapper, 'ref-pick-override-g2').exists()).toBe(true)

    vmOf(wrapper).bindingForm.plugin_id = 'groovy-demo'
    await flushPromises()
    expect(one(wrapper, 'ref-pick-override-groovy-demo').exists()).toBe(false)
  })
})
