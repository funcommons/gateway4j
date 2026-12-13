/**
 * S28-U4a：向导 `?type` 预选模板 + 带 `?parent` 创建成功后自动挂到父分发（补 S27-P4 缺口）。
 *
 * 契约（钉死，接线票按此拼 URL）：
 *   ?type=DISPATCH|BACKEND —— 预选模板（DISPATCH → dispatch 模板、BACKEND → basic 模板）；
 *       非法/缺省 → 忽略，行为与 S27-P4 逐字节一致（含草稿恢复）；显式 ?type 压过草稿模板，
 *       草稿其它字段（step/name/path/upstream/plugins）照旧恢复。
 *   ?parent=<routeId> 命中且父路由是 DISPATCH —— createRoute 成功后追加「挂载」：
 *       先 GET /v1/v2/routes/{parent}/decision-tree 读父路由现有条件（幂等闸 + priority 依据）：
 *       已有 target_route_id=新路由 的条件 → 视为已挂上（不再 POST）；否则
 *       addCondition(parent, { PATH, CONTAINS, key=P, value=P, target_route_id=新路由,
 *       priority=现有最大 priority+1 })；读失败 → 不挂载（S28-F4a：不带 priority 会按后端
 *       缺省 0 排到已有分支前面抢流量，按挂载失败处理，可重试）。
 *       P = 新路由路径去掉末尾一段通配（/** 或 /*），无通配用路径本身；去完为空回退原路径。
 *       挂载失败 → 不跳转，wizard-attach-error 错误条（原因 + 重试挂载 + 离开出口）；
 *       挂载态下再点完成创建不得重复建路由。
 *       父路由是 BACKEND → 不挂载（分发条件挂在 BACKEND 上无语义，只写脏行）。
 *   不带 ?parent → addCondition / fetchDecisionTree 一次都不调。
 *   深度护栏：listRoutes 树中父路由层数 ≥ MAX_DISPATCH_DEPTH(5) → wizard-parent-depth-warn
 *   警示条（后端 create/addCondition 均不查深度，超深要等发布预检拒，故只警示不阻断）。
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
const ROUTE_PLUGINS = [plug('p0', '签名校验')]

const routeRow = (id: string, name: string, path: string, route_type = 'BACKEND', environment = 'default', children: unknown[] = []) =>
  ({ id, route_name: name, route_type, path, upstream_url: 'http://x:1', status: 'PUBLISHED', sort_order: 0, config_version: '1', environment, created_at: 0, updated_at: 0, plugins: [], children })
const TARGET_ROUTES = [
  routeRow('-101', 'user_api', '/api/user/**'),
  routeRow('-150', 'vip_dispatch', '/api/vip/**', 'DISPATCH')
]

/** 深度警示夹具：-1 → -2 → -3 → -4 → -150（父路由在第 5 层 = 最大深度） */
const TREE_AT_MAX = [
  routeRow('-1', 'root', '/r/**', 'DISPATCH', 'default', [
    routeRow('-2', 'l2', '/r2/**', 'DISPATCH', 'default', [
      routeRow('-3', 'l3', '/r3/**', 'DISPATCH', 'default', [
        routeRow('-4', 'l4', '/r4/**', 'DISPATCH', 'default', [
          routeRow('-150', 'vip_dispatch', '/api/vip/**', 'DISPATCH')
        ])
      ])
    ])
  ])
]

/** 父路由现有条件（priority 1..4 → 新挂载 priority = 5） */
const PARENT_TREE = {
  route_id: '-150', route_name: 'vip_dispatch', route_type: 'DISPATCH', max_depth: 5,
  children: [
    { target_route_id: '-90', target_route_name: 'a', priority: 1, condition: { condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/a', condition_value: '/a' }, children: [] },
    { target_route_id: '-91', target_route_name: 'b', priority: 4, condition: { condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/b', condition_value: '/b' }, children: [] }
  ]
}

function installStorage() {
  const s = new MemoryStorage()
  for (const g of [globalThis, window]) Object.defineProperty(g, 'sessionStorage', { configurable: true, value: s })
  return s
}

async function factory(query: Record<string, string> = {}): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/wizard', component: Wizard as any },
      { path: '/v2/routes', component: { template: '<div />' } },
      { path: '/v2/routes/canvas/:id', component: { template: '<div />' } },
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
  if (!w.vm.templateId) await w.find(`[data-testid="wizard-template-${id}"]`).trigger('click')
  await flushPromises()
  await clickNext(w)
}
/** BACKEND：走到第 5 步（path 可指定；合法 upstream + 勾 p0） */
async function gotoStep5Backend(w: VueWrapper<any>, path = '/api/order/**') {
  await selectTemplate(w)
  await setInput(w, 'route-name', 'user_service')
  await setInput(w, 'route-path', path)
  await clickNext(w)
  await setInput(w, 'route-upstream', 'http://demo:8080')
  await clickNext(w)
  await w.find('[data-testid="wizard-plugin-p0"]').trigger('click')
  await flushPromises()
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
  mocks.addCondition.mockReset().mockResolvedValue({ id: 'c-1' })
  mocks.fetchDecisionTree.mockReset().mockResolvedValue(structuredClone(PARENT_TREE))
  mocks.listPlugins.mockReset().mockResolvedValue({ records: ROUTE_PLUGINS, total: 1, size: 100, current: 1, pages: 1 })
  Object.values(mocks.toast).forEach((fn) => (fn as any).mockClear())
  mocks.canEdit.mockReturnValue(true)
})

const ATTACH_KEYS = ['parentAttachPlan', 'summaryAttach', 'attachFailed', 'attachRetry', 'attachSkip', 'parentDepthWarn']

describe('S28-U4a — i18n：新增 key 中英成对', () => {
  it.each(ATTACH_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, `v2.wizard.${key}`), `zh-CN 缺少 v2.wizard.${key}`).toBeDefined()
    expect(dig(enUS, `v2.wizard.${key}`), `en-US 缺少 v2.wizard.${key}`).toBeDefined()
  })
})

describe('S28-U4a — ?type 预选模板', () => {
  it('?type=DISPATCH → 第 1 步选中 dispatch 模板', async () => {
    const { wrapper } = await factory({ type: 'DISPATCH' })
    const card = wrapper.find('[data-testid="wizard-template-dispatch"]')
    expect(card.classes(), 'dispatch 卡应带 is-selected').toContain('is-selected')
    expect(card.attributes('aria-pressed')).toBe('true')
  })

  it('?type=BACKEND → 第 1 步选中 basic 模板', async () => {
    const { wrapper } = await factory({ type: 'BACKEND' })
    expect(wrapper.find('[data-testid="wizard-template-basic"]').classes()).toContain('is-selected')
  })

  it('?type=非法值 → 忽略：无预选（与缺省行为一致，下一步仍 disabled）', async () => {
    const { wrapper } = await factory({ type: 'BOGUS' })
    expect(wrapper.vm.templateId).toBeNull()
    expect(wrapper.find('[data-testid="wizard-next"]').attributes('disabled')).toBeDefined()
  })

  it('缺省 ?type → 无预选（原行为不变）', async () => {
    const { wrapper } = await factory()
    expect(wrapper.vm.templateId).toBeNull()
  })

  it('显式 ?type 压过草稿模板；草稿其它字段照旧恢复（step + 表单值）', async () => {
    const s = installStorage()
    s.setItem('v2-wizard-draft', JSON.stringify({ step: 2, template: 'basic', form: { route_name: 'draft_name', path: '/draft/path' } }))
    const { wrapper } = await factory({ type: 'DISPATCH' })
    expect(wrapper.vm.templateId, '?type 应压过草稿里的 basic').toBe('dispatch')
    expect(wrapper.find('[data-testid="wizard-step-2"]').classes(), '草稿 step 照旧恢复').toContain('is-cur')
    const nameInput = wrapper.find('input[data-testid="route-name"]')
    expect((nameInput.element as HTMLInputElement).value, '草稿名称照旧恢复').toBe('draft_name')
    const pathInput = wrapper.find('input[data-testid="route-path"]')
    expect((pathInput.element as HTMLInputElement).value, '草稿路径照旧恢复').toBe('/draft/path')
  })
})

describe('S28-U4a — 带父路由创建后自动挂载（addCondition 入参）', () => {
  it('parent(DISPATCH) + BACKEND 子路由 → 先读父条件再 addCondition：PATH/CONTAINS/key=value/target/priority=5', async () => {
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.fetchDecisionTree).toHaveBeenCalledWith('-150')
    expect(mocks.addCondition, '创建成功后必须自动挂载').toHaveBeenCalledTimes(1)
    expect(mocks.addCondition.mock.calls[0][0]).toBe('-150')
    expect(mocks.addCondition.mock.calls[0][1]).toEqual({
      condition_type: 'PATH', operator: 'CONTAINS',
      condition_key: '/api/order', condition_value: '/api/order',
      target_route_id: 'new-1', priority: 5
    })
  })

  it.each([
    ['/api/order/**', '/api/order'],
    ['/api/order/*', '/api/order'],
    ['/api/health', '/api/health'],
    ['/a/**/b/**', '/a/**/b'],
    ['/api/x?tab=1', '/api/x?tab=1'],
    ['/**', '/**']
  ])('P 推导（%s → %s）', async (path, expected) => {
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper, path)
    await submit(wrapper)
    const cond = mocks.addCondition.mock.calls[0][1] as Record<string, unknown>
    expect(cond.condition_key).toBe(expected)
    expect(cond.condition_value).toBe(expected)
  })

  // S28-F4a 改断言（有意改变旧行为，理由：读失败不带 priority 落库 = 后端缺省 0 = 排到所有
  // 已有分支前面抢流量）——读失败不挂载，走挂载失败态（独立核验见 Wizard.attach-fv.test.ts）
  it('父条件读失败（decision-tree reject）→ 不挂载（addCondition 不调）+ wizard-attach-error', async () => {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition, '读不到现有条件不许盲挂').not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="wizard-attach-error"]').exists(), '亮挂载失败错误条').toBe(true)
    expect(router.currentRoute.value.path, '不许跳转').toBe('/v2/routes/wizard')
  })

  it('父路由还没有任何条件（children 空）→ priority = 1', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ route_id: '-150', children: [] })
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition.mock.calls[0][1].priority).toBe(1)
  })

  it('父路由是 BACKEND → 不挂载（addCondition 不调），创建跳转照旧', async () => {
    mocks.getRoute.mockResolvedValue({ id: '-101', route_name: 'user_api', route_type: 'BACKEND', status: 'PUBLISHED' })
    const { wrapper, router } = await factory({ parent: '-101' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes')
  })
})

describe('S28-U4a — 挂载成功后跳转', () => {
  it('挂载成功 + ?from → 回来源页并带 select=<新路由 id>', async () => {
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
    expect(mocks.toast.success).toHaveBeenCalled()
  })

  it('挂载成功 + 无 ?from（BACKEND 模板）→ 回列表（原跳转不变）', async () => {
    const { wrapper, router } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes')
  })
})

describe('S28-U4a — 挂载失败：不跳转 + 错误条 + 重试幂等', () => {
  it('addCondition reject → 不跳转、wizard-attach-error 显示原因、不弹成功 toast', async () => {
    mocks.addCondition.mockRejectedValue(new Error('10605 attach boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path, '挂载失败不许跳转').toBe('/v2/routes/wizard')
    const bar = wrapper.find('[data-testid="wizard-attach-error"]')
    expect(bar.exists(), '缺挂载失败错误条').toBe(true)
    expect(bar.text()).toContain(t('v2.wizard.attachFailed').split('{reason}')[0])
    expect(bar.text()).toContain('10605 attach boom')
    expect(mocks.toast.success).not.toHaveBeenCalled()
  })

  it('挂载失败态再点完成创建 → 不重复建路由（createRoute 仍 1 次）', async () => {
    mocks.addCondition.mockRejectedValue(new Error('boom'))
    const { wrapper } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    await submit(wrapper)
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
  })

  it('重试幂等：父条件已指向新路由（重读发现）→ 不再 POST、视为成功并跳转', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    // 第一次挂载实际已落库：重读父条件应看到指向 new-1 的行
    mocks.fetchDecisionTree.mockResolvedValue({
      route_id: '-150', children: [{ target_route_id: 'new-1', priority: 5, condition: null, children: [] }]
    })
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    expect(mocks.addCondition, '已有指向新路由的条件 → 幂等，不再 POST').toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('重试成功：第二次 addCondition 通过 → 跳转（共调用 2 次）', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    expect(mocks.addCondition).toHaveBeenCalledTimes(2)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('离开出口：wizard-attach-skip → 按 ?from 规则回去并选中已创建的新路由', async () => {
    mocks.addCondition.mockRejectedValue(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    await wrapper.find('[data-testid="wizard-attach-skip"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })
})

describe('S28-U4a — 不带 ?parent：零新增请求', () => {
  it('addCondition 与 fetchDecisionTree 从未被调用，跳转走原流程', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition).not.toHaveBeenCalled()
    expect(mocks.fetchDecisionTree).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })
})

describe('S28-U4a — 页顶提示与第 5 步汇总', () => {
  it('parent(DISPATCH) 命中 → wizard-parent-hint 含挂载计划；填路径后条件值跟随', async () => {
    const { wrapper } = await factory({ parent: '-150' })
    const hint = wrapper.find('[data-testid="wizard-parent-hint"]')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain('vip_dispatch')
    expect(hint.text()).toContain('PATH CONTAINS')
    // 走到第 2 步填路径（hint 的条件值实时跟随表单）
    await wrapper.find('[data-testid="wizard-template-basic"]').trigger('click')
    await clickNext(wrapper)
    await setInput(wrapper, 'route-name', 'user_service')
    await setInput(wrapper, 'route-path', '/api/order/**')
    expect(wrapper.find('[data-testid="wizard-parent-hint"]').text()).toContain('/api/order')
  })

  it('第 5 步汇总出挂载行（wizard-summary-attach）：父名 + PATH CONTAINS + P', async () => {
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    const row = wrapper.find('[data-testid="wizard-summary-attach"]')
    expect(row.exists(), '汇总缺挂载行').toBe(true)
    expect(row.text()).toContain('vip_dispatch')
    expect(row.text()).toContain('PATH CONTAINS /api/order')
  })

  it('父路由是 BACKEND → 提示保持原 parentHint 文案、汇总无挂载行', async () => {
    mocks.getRoute.mockResolvedValue({ id: '-101', route_name: 'user_api', route_type: 'BACKEND', status: 'PUBLISHED' })
    const { wrapper } = await factory({ parent: '-101' })
    const hint = wrapper.find('[data-testid="wizard-parent-hint"]')
    expect(hint.text()).toContain(t('v2.wizard.parentHint').split('{name}')[0])
    expect(hint.text()).not.toContain('PATH CONTAINS')
    await gotoStep5Backend(wrapper)
    expect(wrapper.find('[data-testid="wizard-summary-attach"]').exists()).toBe(false)
  })
})

describe('S28-U4a — 父路由已在最大深度的警示（后端写路径不拒，界面明示）', () => {
  it('父路由在第 5 层（= MAX_DISPATCH_DEPTH）→ wizard-parent-depth-warn 出现', async () => {
    mocks.listRoutes.mockResolvedValue(structuredClone(TREE_AT_MAX))
    const { wrapper } = await factory({ parent: '-150' })
    expect(wrapper.find('[data-testid="wizard-parent-depth-warn"]').exists(), '缺深度警示条').toBe(true)
  })

  it('父路由在第 2 层 → 无警示条', async () => {
    mocks.listRoutes.mockResolvedValue([
      routeRow('-1', 'root', '/r/**', 'DISPATCH', 'default', [routeRow('-150', 'vip_dispatch', '/api/vip/**', 'DISPATCH')])
    ])
    const { wrapper } = await factory({ parent: '-150' })
    expect(wrapper.find('[data-testid="wizard-parent-depth-warn"]').exists()).toBe(false)
  })
})
