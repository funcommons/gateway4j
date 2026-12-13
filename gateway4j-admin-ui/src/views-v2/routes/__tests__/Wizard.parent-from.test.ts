/**
 * S27-P4：向导支持「预选父路由」与「创建后回到来源页」（拓扑页「＋」接线的页面侧契约）。
 *
 * 契约（钉死，接线票按此拼 URL）：
 *   ?parent=<routeId>  —— getRoute(<routeId>) 命中 → 页顶 wizard-parent-hint 提示
 *       「在〈路由名〉下新建子路由」（v2.wizard.parentHint，{name} 插值），submit 的
 *       createRoute payload 追加 parent_route_id（建成分发路由的子路由；嵌套上限护栏在后端）；
 *       getRoute 失败 / id 不存在 → 静默忽略参数、走原流程（不报错不崩）。
 *   ?from=<返回路径>   —— 只接受站内 /v2/ 开头相对路径，其它值忽略（含 . / .. 穿越段）；
 *       创建成功后优先回 `<from>?select=<新路由 id>`（select 拼在 #fragment 前，hash 保留；
 *       高于原 DISPATCH→画布 / BACKEND→列表 的跳转）。
 *   新路由 id 来源 = createRoute 响应 data.id（Long→String 契约）。
 * 无 from / parent 时行为与本文件之外的原契约逐字节一致（Wizard.test.ts 钉住）。
 *
 * 本文件只增不改：Wizard.test.ts 既有用例零改动（mock 工厂含 getRoute，静态引入安全）。
 * S28-U4a 增补 mock（addCondition / fetchDecisionTree）：带 parent 的创建成功后多一步「自动
 * 挂载」（Wizard.attach.test.ts 钉新契约），mock 默认挂载成功 → 本文件既有导航断言原样成立，
 * 既有用例零改动。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { MemoryStorage } from '@/test-utils/memory-storage'

const mocks = vi.hoisted(() => ({
  createRoute: vi.fn(),
  listRoutes: vi.fn(),
  getRoute: vi.fn(),
  // S28-U4a：带 parent 创建成功后追加「挂载」（读父条件 + addCondition），本文件场景默认成功
  addCondition: vi.fn(),
  fetchDecisionTree: vi.fn(),
  listPlugins: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', async (importOriginal) => {
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, createRoute: mocks.createRoute, listRoutes: mocks.listRoutes, getRoute: mocks.getRoute, addCondition: mocks.addCondition }
})
vi.mock('@/api/v2', async (importOriginal) => {
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, fetchDecisionTree: mocks.fetchDecisionTree }
})
vi.mock('@/api/plugins', () => ({
  listPlugins: mocks.listPlugins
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

import Wizard from '@/views-v2/routes/Wizard.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const dig = (obj: unknown, dotPath: string) => dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
const t = (key: string) => String(dig(zhCN, key))

const plug = (pid: string, name: string, status = 'ENABLED') =>
  ({ id: pid, plugin_id: pid, plugin_name: name, plugin_type: 'BUILTIN', in_shared_chain: false, route_count: 0, status, config: '{}' })
const ROUTE_PLUGINS = [plug('p0', '签名校验'), plug('p1', '请求限流')]

// 目标候选夹具（BACKEND×default 两条；-150 = 分发父路由，作 parent 用）
const routeRow = (id: string, name: string, path: string, route_type = 'BACKEND', environment = 'default') =>
  ({ id, route_name: name, route_type, path, upstream_url: 'http://x:1', status: 'PUBLISHED', sort_order: 0, config_version: '1', environment, created_at: 0, updated_at: 0, plugins: [], children: [] })
const TARGET_ROUTES = [
  routeRow('-101', 'user_api', '/api/user/**'),
  routeRow('-102', 'order_api', '/api/order/**'),
  routeRow('-150', 'vip_dispatch', '/api/vip/**', 'DISPATCH')
]

function installStorage() {
  const s = new MemoryStorage()
  for (const g of [globalThis, window]) Object.defineProperty(g, 'sessionStorage', { configurable: true, value: s })
  return s
}

/** S27-P4：带 query 进页（parent / from 都是进页一次性读取） */
async function factory(query: Record<string, string> = {}): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/wizard', component: Wizard as any },
      { path: '/v2/routes', component: { template: '<div />' } },
      { path: '/v2/routes/canvas/:id', component: { template: '<div />' } },
      // from 的接线目标（拓扑页桩）
      { path: '/v2/routes/topology', component: { template: '<div />' } }
    ]
  })
  await router.push({ path: '/v2/routes/wizard', query })
  await router.isReady()
  const wrapper = mount(Wizard, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const setInput = async (w: VueWrapper<any>, id: string, v: string) => {
  await w.find(`input[data-testid="${id}"]`).setValue(v)
}
async function clickNext(w: VueWrapper<any>) {
  await w.find('[data-testid="wizard-next"]').trigger('click')
  await flushPromises()
}
async function selectTemplate(w: VueWrapper<any>, id = 'basic') {
  await w.find(`[data-testid="wizard-template-${id}"]`).trigger('click')
  await flushPromises()
  await clickNext(w)
}
// BACKEND：走到第 5 步（合法 upstream + 勾 p0）
async function gotoStep5Backend(w: VueWrapper<any>) {
  await selectTemplate(w)
  await setInput(w, 'route-name', 'user_service')
  await setInput(w, 'route-path', '/api/x/**')
  await clickNext(w)
  await setInput(w, 'route-upstream', 'http://demo:8080')
  await clickNext(w)
  await w.find('[data-testid="wizard-plugin-p0"]').trigger('click')
  await flushPromises()
  await clickNext(w)
}
// DISPATCH：走到第 5 步（首分支 value + target 经 vm 通道填，jsdom 驱不动 FcSelect）
async function gotoStep5Dispatch(w: VueWrapper<any>) {
  await selectTemplate(w, 'dispatch')
  await setInput(w, 'route-name', 'vip_dispatch')
  await setInput(w, 'route-path', '/api/vip/**')
  await clickNext(w)
  await setInput(w, 'wizard-branch-value', '/api/vip')
  w.vm.branchForm.target_route_id = '-101'
  await clickNext(w)
  await clickNext(w)
}
async function submit(w: VueWrapper<any>) {
  await w.find('[data-testid="wizard-submit"]').trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  installStorage()
  mocks.createRoute.mockReset().mockResolvedValue({ id: 'new-1', route_name: 'user_service', route_type: 'BACKEND', status: 'DRAFT' })
  mocks.listRoutes.mockReset().mockResolvedValue(TARGET_ROUTES)
  mocks.getRoute.mockReset().mockResolvedValue({ id: '-150', route_name: 'vip_dispatch', route_type: 'DISPATCH', status: 'PUBLISHED' })
  // S28-U4a：挂载默认成功（父条件无既有行 → priority 1），保持本文件「导航契约」用例原断言成立
  mocks.addCondition.mockReset().mockResolvedValue({ id: 'c-1' })
  mocks.fetchDecisionTree.mockReset().mockResolvedValue({ route_id: '-150', route_name: 'vip_dispatch', route_type: 'DISPATCH', children: [] })
  mocks.listPlugins.mockReset().mockResolvedValue({ records: ROUTE_PLUGINS, total: ROUTE_PLUGINS.length, size: 100, current: 1, pages: 1 })
  Object.values(mocks.toast).forEach((fn) => (fn as any).mockClear())
  mocks.canEdit.mockReturnValue(true)
})

describe('S27-P4 — i18n：v2.wizard.parentHint 双语存在', () => {
  it('parentHint 在 zh-CN 与 en-US 都存在（{name} 插值）', () => {
    expect(dig(zhCN, 'v2.wizard.parentHint'), 'zh-CN 缺少 v2.wizard.parentHint').toBeDefined()
    expect(dig(enUS, 'v2.wizard.parentHint'), 'en-US 缺少 v2.wizard.parentHint').toBeDefined()
  })
})

describe('S27-P4 — ?parent=<routeId>：预选父路由', () => {
  // S28-U4a 改断言：夹具父路由 -150 是 DISPATCH → 提示升级为「挂载计划」句（含父路由名），
  // 原「正在「{name}」下新建子路由」只在不挂载（父路由 BACKEND）时出现（Wizard.attach.test.ts 钉）
  it('parent 命中 → 页顶 wizard-parent-hint 出现且带父路由名', async () => {
    const { wrapper } = await factory({ parent: '-150' })
    const hint = wrapper.find('[data-testid="wizard-parent-hint"]')
    expect(hint.exists(), '缺父路由提示条').toBe(true)
    expect(hint.text()).toContain('vip_dispatch')
    expect(hint.text()).toContain(t('v2.wizard.parentAttachPlan').split('{name}')[0])
  })

  it('parent 命中 → submit payload 带 parent_route_id（BACKEND 模板同样携带）', async () => {
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
    const body = mocks.createRoute.mock.calls[0][0] as Record<string, unknown>
    expect(body.parent_route_id, 'payload 必须携带预选父路由').toBe('-150')
  })

  it('parent 指向的路由不存在（getRoute reject）→ 忽略参数：无提示、payload 不带 parent_route_id、跳转走原流程', async () => {
    mocks.getRoute.mockRejectedValue(new Error('10601 route not found'))
    const { wrapper, router } = await factory({ parent: '-999' })
    expect(wrapper.find('[data-testid="wizard-parent-hint"]').exists()).toBe(false)
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    const body = mocks.createRoute.mock.calls[0][0] as Record<string, unknown>
    expect(body.parent_route_id).toBeUndefined()
    expect(router.currentRoute.value.path).toBe('/v2/routes')
  })

  it('无 parent → 不出提示条（原流程零变化）', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid="wizard-parent-hint"]').exists()).toBe(false)
  })
})

describe('S27-P4 — ?from=<返回路径>：创建成功回来源页', () => {
  it('BACKEND 创建成功 → push(<from>?select=<新 id>)，不再回 /v2/routes', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.toast.success).toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('DISPATCH 模板创建成功 → 有 from 时同样回来源页（不再直达画布）', async () => {
    mocks.createRoute.mockResolvedValue({ id: 'disp-9', route_name: 'vip_dispatch', route_type: 'DISPATCH', status: 'DRAFT' })
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await gotoStep5Dispatch(wrapper)
    await submit(wrapper)
    expect(mocks.toast.success).toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('disp-9')
  })

  it('from 非 /v2/ 开头 → 忽略，走原跳转（BACKEND 回列表）', async () => {
    const { wrapper, router } = await factory({ from: 'https://evil.example/x' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('parent + from 组合：payload 带 parent_route_id 且回 <from>?select=<id>（拓扑「分发＋」接线场景）', async () => {
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    const body = mocks.createRoute.mock.calls[0][0] as Record<string, unknown>
    expect(body.parent_route_id).toBe('-150')
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('from 已带 query → 用 & 拼 select（不覆盖既有参数）', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology?tab=tree' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.tab)).toBe('tree')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('无 from → 原跳转不变（BACKEND 回 /v2/routes；本文件外 Wizard.test.ts 已钉 DISPATCH→画布）', async () => {
    const { wrapper, router } = await factory()
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  // S27-FV-e：/v2/../../x 类穿越写法必须被忽略（vue-router 会把路径原样落成未匹配路由）
  it.each([['/v2/../../x'], ['/v2/routes/../topology'], ['/v2/./topology']])(
    'from 带穿越路径段（%s）→ 忽略，走原跳转（BACKEND 回列表）',
    async (badFrom) => {
      const { wrapper, router } = await factory({ from: badFrom })
      await gotoStep5Backend(wrapper)
      await submit(wrapper)
      expect(router.currentRoute.value.path).toBe('/v2/routes')
      expect(router.currentRoute.value.query.select).toBeUndefined()
    }
  )

  // S27-FV-e：select 必须落在 query（fragment 之前），hash 原样保留
  it('from 带 #fragment → select 拼在 query 上、hash 保留（不被吞进 fragment）', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology#tab-a' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(router.currentRoute.value.hash).toBe('#tab-a')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  // S27-FV-e：契约「created 无 id → 回 from 不带 select」
  it('created 无 id → 回 from 不带 select（不崩）', async () => {
    mocks.createRoute.mockResolvedValue({ route_name: 'user_service', route_type: 'BACKEND', status: 'DRAFT' })
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })
})
