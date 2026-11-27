/**
 * S13-U3 返工-T（V 实播追加，2026-11-27）：编辑页取消/离开的守卫覆盖面。
 * 既有缺陷（实播复现）：cancel() 用 router.back() —— 跨文档历史场景（刷新后的自己/直达链接/
 * 站外）里 back() = history.go(-1) 跨文档遍历，vue-router beforeEach 守卫根本不执行 →
 * 脏改动静默丢失（无任何确认直接离开）。站内点击侧栏链接则守卫正常（同文档 pushState 导航）。
 * 修法：①cancel() 改站内 push（有站内来路 state.back 回了路；来路仍是编辑器或无来路 →
 * 插件列表 /v2/plugins），不再调 back()；②beforeunload 兜底（脏时 preventDefault，覆盖
 * 刷新/关标签/站外跳转；handler 动态读 dirty/domDrifted，保存成功/重拉后自动放行）。
 * 本文件四类断言：cancel 的 push 语义、无来路兜底、beforeunload 脏/不脏分挡、保存后放行。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  getPlugin: vi.fn(),
  createPlugin: vi.fn(),
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  validateGroovy: vi.fn(),
  getBuiltinSchema: vi.fn(),
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  listGlobalPlugins: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalPlugins: vi.fn(),
  getRuntimeStatus: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/plugins', () => ({
  getPlugin: mocks.getPlugin,
  createPlugin: mocks.createPlugin,
  updatePlugin: mocks.updatePlugin,
  deletePlugin: mocks.deletePlugin,
  validateConfig: mocks.validateConfig,
  validateGroovy: mocks.validateGroovy,
  getBuiltinSchema: mocks.getBuiltinSchema,
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  listGlobalPlugins: mocks.listGlobalPlugins,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalPlugins: mocks.sortGlobalPlugins,
  getRuntimeStatus: mocks.getRuntimeStatus
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: vi.fn(() => true),
    hasAnyPermission: vi.fn(() => true),
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, toast: mocks.toast }
})
vi.mock('@/components-v2/editor/FcCodeEditor.vue', async () => {
  const { cdeStub } = await import('@/components-v2/editor/__tests__/cdeStub')
  return { default: cdeStub }
})

import Editor from '@/views-v2/plugins/Editor.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function makeRow() {
  return {
    id: '7001', plugin_id: 'my-plugin', plugin_name: '插件甲', plugin_type: 'GROOVY',
    plugin_phase: 'PRE', scope: 'ROUTE', status: 'ENABLED', sort_order: 3,
    config: '{"limit":10}', remark: '', script_content: 'def x = 1', group_member_ids: []
  }
}

/** 站内导航路由表（memory history 的 state 是 push 透传的空对象，`{back,...}` 信封只有
 *  web history 会写 —— 生产环境 createWebHistory 的 history.state.back 已核实存在）。
 *  测试用 getter spy 模拟 web-history 的 state 形态。 */
function routerAtEditor(): Router {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins', name: 'V2PluginList', component: stub },
      { path: '/v2/plugins/editor/:id?', name: 'V2PluginEditor', component: Editor as any },
      { path: '/v2/plugins/chain', component: stub }
    ]
  })
  return router
}

/** 模拟 web-history 的 history.state（cancel() 读的就是这个对象） */
function mockBack(router: Router, back: string | null) {
  vi.spyOn(router.options.history, 'state', 'get').mockReturnValue({ back } as never)
}

/** 本文件 beforeunload 断言直接打 window —— 必须在 afterEach 卸载全部实例，否则上一例
 *  脏实例的监听会拦住下一例的事件（监听随组件挂载/卸载增删，真实应用单路由实例无此问题） */
const liveWrappers: VueWrapper<any>[] = []

async function factory(router: Router): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  await router.isReady()
  const wrapper = mount(Editor, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  liveWrappers.push(wrapper)
  await flushPromises()
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const need = (w: VueWrapper<any>, tid: string, why = tid) => {
  const el = one(w, tid)
  expect(el.exists(), `缺少 data-testid=${tid}（${why}）`).toBe(true)
  return el
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.getPlugin.mockReset().mockImplementation(() => Promise.resolve(makeRow()))
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.validateGroovy.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue({})
  mocks.listPlugins.mockReset().mockResolvedValue({ records: [], total: 0, size: 200, current: 1, pages: 0 })
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
  mocks.toast.success.mockReset()
})

afterEach(() => {
  while (liveWrappers.length) liveWrappers.pop()?.unmount()
})

describe('S13-U3 返工 — 取消（cancel）= 站内导航，守卫照常跑', () => {
  it('脏时点取消：走 push（不调 back）、守卫确认后回站内来路 state.back', async () => {
    mocks.fcConfirm.mockResolvedValue(true)
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    mockBack(router, '/v2/plugins')
    const { wrapper, router: r } = await factory(router)
    const backSpy = vi.spyOn(r, 'back')
    // 置脏走【备注】（可编辑字段；名称在 edit 模式 disabled，用户本就改不了）
    await need(wrapper, 'ped-f-remark', '备注输入').setValue('x')
    await need(wrapper, 'ped-cancel', '取消钮').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(r.currentRoute.value.path, '回到站内来路').toBe('/v2/plugins')
    expect(backSpy, '不再调 router.back()（跨文档遍历会绕过守卫）').not.toHaveBeenCalled()
  })

  it('confirm=false → 留在编辑页（守卫拦下 push）', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    mockBack(router, '/v2/plugins')
    const { wrapper, router: r } = await factory(router)
    await need(wrapper, 'ped-f-remark').setValue('x')
    await need(wrapper, 'ped-cancel').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(r.currentRoute.value.path).toBe('/v2/plugins/editor/7001')
  })

  it('无站内来路（直达/刷新形态，state.back 空）→ 取消去插件列表', async () => {
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    mockBack(router, null)
    const { wrapper, router: r } = await factory(router)
    await need(wrapper, 'ped-cancel').trigger('click')
    await flushPromises()
    expect(r.currentRoute.value.path, '无来路兜底去插件列表').toBe('/v2/plugins')
  })

  it('来路是编辑器自己（编辑器之间跳转的 back 指向）→ 取消同样去插件列表', async () => {
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    mockBack(router, '/v2/plugins/editor/7001')
    const { wrapper, router: r } = await factory(router)
    await need(wrapper, 'ped-cancel').trigger('click')
    await flushPromises()
    expect(r.currentRoute.value.path).toBe('/v2/plugins')
  })
})

describe('S13-U3 返工 — beforeunload 兜底（刷新/关标签/站外跳转）', () => {
  function dispatchBeforeUnload(): boolean {
    const ev = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(ev)
    return ev.defaultPrevented
  }

  it('脏（响应式通道）→ beforeunload 被拦（defaultPrevented=true）', async () => {
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    const { wrapper } = await factory(router)
    await need(wrapper, 'ped-f-remark').setValue('x')
    expect(dispatchBeforeUnload()).toBe(true)
  })

  it('不脏（DOM 基线通道干净）→ beforeunload 不拦（零打扰）', async () => {
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    const { wrapper } = await factory(router)
    const nameInput = wrapper.find('input[data-testid="ped-f-name"]').element as HTMLInputElement
    expect(nameInput.value).toBe('插件甲')
    expect(dispatchBeforeUnload()).toBe(false)
  })

  it('保存成功重拉后 dirty 归零 → beforeunload 不再拦（handler 动态读脏）', async () => {
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    const { wrapper } = await factory(router)
    await need(wrapper, 'ped-f-remark', '备注').setValue('改过的备注')
    expect(dispatchBeforeUnload()).toBe(true)
    await need(wrapper, 'ped-save', '保存钮').trigger('click')
    await flushPromises()
    expect(mocks.updatePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.toast.success).toHaveBeenCalled()
    expect(dispatchBeforeUnload(), '保存成功后放行').toBe(false)
  })

  it('守卫与 beforeunload 并存：站内导航仍走 confirm（beforeunload 只对真 unload 生效）', async () => {
    mocks.fcConfirm.mockResolvedValue(true)
    const router = routerAtEditor()
    await router.push('/v2/plugins/editor/7001')
    mockBack(router, '/v2/plugins')
    const { wrapper, router: r } = await factory(router)
    await need(wrapper, 'ped-f-remark').setValue('x')
    expect(dispatchBeforeUnload()).toBe(true)
    await need(wrapper, 'ped-cancel').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(r.currentRoute.value.path).toBe('/v2/plugins')
  })
})
