/**
 * S28-F4a · 独立核验测试（评审票，实现者测试见 Wizard.attach.test.ts；本文件只增不削弱）。
 *
 * 钉的新契约（主 agent 评审发现的两个必修 + 补钉）：
 *   ① 父路由现有条件读取失败 → 不挂载（防「不带 priority 落库 = 缺省 0 = 排到所有已有分支
 *      前面抢流量」）：wizard-attach-error 原因含「读取父路由现有分发条件失败」，重试挂载 /
 *      不挂载离开两颗出口保留；重试时读成功 → 带 现有最大 priority+1 挂上。
 *   ② 重试挂载用创建成功那一刻冻结的前缀：失败态改路径输入框再重试，挂的还是建路由时的 P。
 *   ③ createRoute 响应缺 id → 不静默：toast.warning 明示「已建成但缺 id 未能自动挂载」，
 *      跳转照常（无 select 可带）。
 *   ④ 挂载失败态下「完成创建」按钮 disabled（不是可点外观）；重试挂载 in-flight 时 disabled。
 *   ⑤ 补钉：非法 ?type 不清草稿模板；非法 ?from + 挂载失败走离开出口 → 原跳转不带 select；
 *      双击完成创建只建一次；父路由在第 4 层无深度警示（>= 5 才警示，5/6 边界）；
 *      无 ?parent → getRoute 也不发；新增 i18n key（attachReadFailed / attachNoIdWarn）中英成对。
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
vi.mock('@/api/plugins', () => ({ listPlugins: mocks.listPlugins }))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({ hasPermission: mocks.hasPermission, hasAnyPermission: mocks.hasAnyPermission, canEdit: mocks.canEdit })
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

/** 父路由现有条件 priority 1..4 → 新挂载 priority = 5 */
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
async function clickPrev(w: VueWrapper<any>) {
  await w.find('[data-testid="wizard-prev"]').trigger('click')
  await flushPromises()
}
async function selectTemplate(w: VueWrapper<any>, id = 'basic') {
  if (!w.vm.templateId) await w.find(`[data-testid="wizard-template-${id}"]`).trigger('click')
  await flushPromises()
  await clickNext(w)
}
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

const NEW_I18N_KEYS = ['attachReadFailed', 'attachNoIdWarn']

describe('S28-F4a — i18n：评审新增 key 中英成对', () => {
  it.each(NEW_I18N_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, `v2.wizard.${key}`), `zh-CN 缺少 v2.wizard.${key}`).toBeDefined()
    expect(dig(enUS, `v2.wizard.${key}`), `en-US 缺少 v2.wizard.${key}`).toBeDefined()
  })
})

describe('S28-F4a ① — 读父条件失败不盲挂（防 priority 缺省 0 排到已有分支前面抢流量）', () => {
  it('decision-tree reject → addCondition 不调 + wizard-attach-error 出现且原因写明读取失败', async () => {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition, '读不到现有条件不许盲挂').not.toHaveBeenCalled()
    const bar = wrapper.find('[data-testid="wizard-attach-error"]')
    expect(bar.exists(), '读失败须亮挂载失败错误条').toBe(true)
    expect(bar.text()).toContain(t('v2.wizard.attachReadFailed'))
    expect(bar.text()).toContain(t('v2.wizard.attachFailed').split('{reason}')[0])
    expect(router.currentRoute.value.path, '不许跳转').toBe('/v2/routes/wizard')
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="wizard-attach-retry"]').exists(), '重试出口保留').toBe(true)
    expect(wrapper.find('[data-testid="wizard-attach-skip"]').exists(), '离开出口保留').toBe(true)
  })

  it('失败态重试、读成功 → 带 现有最大 priority+1 = 5 挂上并跳转', async () => {
    mocks.fetchDecisionTree.mockRejectedValueOnce(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition).not.toHaveBeenCalled()
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    expect(mocks.fetchDecisionTree, '重试先重读父条件').toHaveBeenCalledTimes(2)
    expect(mocks.addCondition, '重试读成功才挂').toHaveBeenCalledTimes(1)
    expect(mocks.addCondition.mock.calls[0][1]).toEqual({
      condition_type: 'PATH', operator: 'CONTAINS',
      condition_key: '/api/order', condition_value: '/api/order',
      target_route_id: 'new-1', priority: 5
    })
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })

  it('重试时读仍失败 → 继续不挂载、addCondition 一次都不调、错误条仍在', async () => {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    const { wrapper } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    expect(mocks.addCondition, '两次读都失败 → 从不 POST').not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="wizard-attach-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="wizard-attach-error"]').text()).toContain(t('v2.wizard.attachReadFailed'))
  })

  it('② 冻结前缀：失败态回到第 2 步改路径再重试 → 挂的是建路由时的 P，不是表单现值', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper, '/api/order/**')
    await submit(wrapper)
    // 失败态下用户回到第 2 步改路径（prev ×3 → step 2），再一路 next 回第 5 步
    await clickPrev(wrapper)
    await clickPrev(wrapper)
    await clickPrev(wrapper)
    await setInput(wrapper, 'route-path', '/evil/**')
    await clickNext(wrapper)
    await clickNext(wrapper)
    await clickNext(wrapper)
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    // 首挂 1 次（失败）+ 重试 1 次 = 2；关键断言：重试这次用的冻结前缀，不是改过的 /evil
    expect(mocks.addCondition).toHaveBeenCalledTimes(2)
    const cond = mocks.addCondition.mock.calls[1][1] as Record<string, unknown>
    expect(cond.condition_key, '重试必须用创建成功那一刻冻结的 /api/order').toBe('/api/order')
    expect(cond.condition_value).toBe('/api/order')
    expect(String(router.currentRoute.value.query.select)).toBe('new-1')
  })
})

describe('S28-F4a ③④ — 创建响应缺 id 不静默；挂载失败态按钮可用性', () => {
  it('createRoute 响应缺 id → toast.warning 明示（不静默、不误弹成功 toast）、不加条件、跳转不带 select', async () => {
    mocks.createRoute.mockResolvedValue({ route_name: 'user_service', route_type: 'BACKEND', status: 'DRAFT' })
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.addCondition, '缺 target id 无法挂载').not.toHaveBeenCalled()
    expect(mocks.toast.warning, '必须有明确提示').toHaveBeenCalledTimes(1)
    expect(mocks.toast.warning.mock.calls[0][0]).toBe(t('v2.wizard.attachNoIdWarn'))
    expect(mocks.toast.success, '不许误弹「创建成功」掩盖缺 id').not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('挂载失败态 → 完成创建按钮 disabled（函数有闸、界面也要可感知）', async () => {
    mocks.addCondition.mockRejectedValue(new Error('boom'))
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(wrapper.find('[data-testid="wizard-submit"]').attributes('disabled')).toBeDefined()
  })

  it('重试挂载 in-flight → 重试按钮 disabled（防连点重复 POST）', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('boom'))
    let resolveAttach!: () => void
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    mocks.addCondition.mockImplementation(() => new Promise<void>((res) => { resolveAttach = res as () => void }))
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="wizard-attach-retry"]').attributes('disabled')).toBeDefined()
    // in-flight 再点（trigger 会绕过 disabled，靠 attaching 闸兜底）→ 不追加 POST
    await wrapper.find('[data-testid="wizard-attach-retry"]').trigger('click')
    await flushPromises()
    resolveAttach()
    await flushPromises()
    // 首挂失败 1 次 + 重试 1 次 = 2；in-flight 连点不追加
    expect(mocks.addCondition, 'in-flight 一次只发一个条件请求').toHaveBeenCalledTimes(2)
  })

  it('双击完成创建（首次提交进行中）→ createRoute 只调一次', async () => {
    mocks.createRoute.mockImplementation(() => new Promise((res) => setTimeout(() => res({ id: 'new-1' }), 20)))
    const { wrapper } = await factory({ parent: '-150' })
    await gotoStep5Backend(wrapper)
    const btn = wrapper.find('[data-testid="wizard-submit"]')
    await Promise.all([btn.trigger('click'), btn.trigger('click')])
    await flushPromises()
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
  })
})

describe('S28-F4a ⑤ — 补钉（S27-P4 口径不回退 / 边界）', () => {
  it('非法 ?type + 有草稿 → 草稿模板存活（非法 type 不清草稿）', async () => {
    const s = installStorage()
    s.setItem('v2-wizard-draft', JSON.stringify({ step: 1, template: 'basic', form: { route_name: 'draft_name' } }))
    const { wrapper } = await factory({ type: 'BOGUS' })
    expect(wrapper.vm.templateId).toBe('basic')
  })

  it('挂载失败 + 非法 ?from → 离开出口按原跳转（不带穿越/外站 URL、无 select）', async () => {
    mocks.addCondition.mockRejectedValue(new Error('boom'))
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/../evil' })
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    await wrapper.find('[data-testid="wizard-attach-skip"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path, '非法 from 落回列表原跳转').toBe('/v2/routes')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('父路由在第 4 层（< MAX_DISPATCH_DEPTH）→ 无深度警示（5/6 边界下沿）', async () => {
    mocks.listRoutes.mockResolvedValue([
      routeRow('-1', 'root', '/r/**', 'DISPATCH', 'default', [
        routeRow('-2', 'l2', '/r2/**', 'DISPATCH', 'default', [
          routeRow('-3', 'l3', '/r3/**', 'DISPATCH', 'default', [routeRow('-150', 'vip_dispatch', '/api/vip/**', 'DISPATCH')])
        ])
      ])
    ])
    const { wrapper } = await factory({ parent: '-150' })
    expect(wrapper.find('[data-testid="wizard-parent-depth-warn"]').exists()).toBe(false)
  })

  it('无 ?parent → getRoute 也不发（零新增请求钉全）', async () => {
    const { wrapper } = await factory({})
    await gotoStep5Backend(wrapper)
    await submit(wrapper)
    expect(mocks.getRoute).not.toHaveBeenCalled()
    expect(mocks.addCondition).not.toHaveBeenCalled()
    expect(mocks.fetchDecisionTree).not.toHaveBeenCalled()
  })
})
