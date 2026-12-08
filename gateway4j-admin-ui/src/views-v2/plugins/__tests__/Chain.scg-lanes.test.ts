/**
 * S13-U3-T：插件链泳道标出 SCG 过滤器真实位置（契约 docs/ui-v2/实施契约.md §11
 * S13-U3 票面 B + 侦察事实 1）。先红是预期（RED 类型：行为缺失）。
 *
 * 引擎事实（侦察事实 1，源码常量）：请求方向 SCG 路由过滤器先于一切插件执行，
 * 响应方向晚于一切插件。现有五泳道图（pre-global → pre-route → forward → post-route
 * → post-global）漏了这一层 —— 本票补两条不可拖入的细条：
 * ① chn-scg-req 在第一条泳道（pre-global）之前、chn-scg-res 在最后一条泳道
 *    （post-global）之后；横向滚动容器（chn-scroll overflow-x:auto）与 375 断点行为不破坏。
 * ② 路由级 scope 且已选中路由：细条内列出该路由真实 SCG 过滤器（RouteNode.filters[]，
 *    partitionFiltersByDirection 拆方向），胶囊 testid chn-scg-req-{i} / chn-scg-res-{i}
 *    （方向内序），显示 definitionName + 参数小字；对应方向无过滤器 → 「本路由没有该
 *    方向的 SCG 过滤器」；选中路由变化同步刷新；旧后端不下发 filters（undefined）不崩。
 * ③ 全局 scope（或路由级未选中）→ 细条只显示通用说明（SCG 过滤器是路由级的）。
 *
 * mock 基座 = Chain.test.ts（vi.hoisted 全量插件/路由 API mock + useFcConfirm +
 * usePermission）；scgModel.partitionFiltersByDirection 为真实模块（纯函数，不 mock）。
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
  listGlobalChain: vi.fn(),
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalChain: vi.fn(),
  placeGlobal: vi.fn(),
  updateGlobalPlacement: vi.fn(),
  removeGlobalPlacement: vi.fn(),
  createPlugin: vi.fn(),
  getRuntimeStatus: vi.fn(),
  listRoutes: vi.fn(),
  listBindings: vi.fn(),
  sortRoutePlugins: vi.fn(),
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  updateBinding: vi.fn(),
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  getBuiltinSchema: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

// S24-U2（契约 §16.7 位置模型）：Chain.vue 取数改 listGlobalChain（共享段位置行），
// mock 面随之补齐 global-chain 五端点与路由段写接口
vi.mock('@/api/plugins', () => ({
  listGlobalChain: mocks.listGlobalChain,
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalChain: mocks.sortGlobalChain,
  placeGlobal: mocks.placeGlobal,
  updateGlobalPlacement: mocks.updateGlobalPlacement,
  removeGlobalPlacement: mocks.removeGlobalPlacement,
  createPlugin: mocks.createPlugin,
  getRuntimeStatus: mocks.getRuntimeStatus,
  updatePlugin: mocks.updatePlugin,
  deletePlugin: mocks.deletePlugin,
  validateConfig: mocks.validateConfig,
  getBuiltinSchema: mocks.getBuiltinSchema
}))
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  listBindings: mocks.listBindings,
  bindPlugin: mocks.bindPlugin,
  unbindPlugin: mocks.unbindPlugin,
  updateBinding: mocks.updateBinding,
  sortRoutePlugins: mocks.sortRoutePlugins
}))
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

import Chain from '@/views-v2/plugins/Chain.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makePlugin(id: string, over: Record<string, unknown> = {}) {
  return {
    id, plugin_id: `pid-${id}`, plugin_name: `plug_${id}`, plugin_type: 'GROOVY',
    scope: 'GLOBAL', status: 'ENABLED', sort_order: 0, config: '{}', ...over
  }
}

/** RouteNode fixture；filters 可选（undefined = 旧后端不下发，不得崩） */
function makeRouteNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '1', created_at: 0, updated_at: 0, plugins: [], children: [], ...over
  }
}

/** 5001：混合方向过滤器（请求×2 + 响应×1）；5002：filters 空数组；5003：不下发 filters */
function routeRowsWithFilters() {
  return [
    makeRouteNode('5001', {
      filters: ['StripPrefix=1', 'AddResponseHeader=X-Trace, abc', 'AddRequestHeader=X-Foo, bar']
    }),
    makeRouteNode('5002', { filters: [] }),
    makeRouteNode('5003')
  ]
}

function pageOf(records: ReturnType<typeof makePlugin>[]) {
  return { records, total: records.length, size: 20, current: 1, pages: 1 }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins/chain', component: Chain as any },
      { path: '/v2/plugins/editor/:id?', component: stub }
    ]
  })
  await router.push('/v2/plugins/chain')
  await router.isReady()
  const wrapper = mount(Chain, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

/** 进路由级 scope 并选中路由（listRoutes 惰性首拉 + selectRoute 拉绑定） */
async function enterRouteScope(wrapper: VueWrapper<any>, routeId: string) {
  await wrapper.find('[data-testid="chn-scope-route"]').trigger('click')
  await flushPromises()
  await wrapper.find(`[data-testid="chn-route-opt-${routeId}"]`).trigger('click')
  await flushPromises()
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const need = (w: VueWrapper<any>, tid: string, why = tid) => {
  const el = one(w, tid)
  expect(el.exists(), `缺少 data-testid=${tid}（${why}）`).toBe(true)
  return el
}

beforeEach(() => {
  setActivePinia(createPinia())
  // S24-U2：共享段泳道取数 = listGlobalChain（本文件只关心 SCG 细条，给最小 chain）
  mocks.listGlobalChain.mockReset().mockResolvedValue({
    chain: [{ binding_id: 'b1', route_id: null, plugin_id: 'sign', plugin_name: '签名校验', plugin_type: 'BUILTIN', plugin_status: 'ENABLED', sort_order: 1, binding_config: '{}', effective_config: '{}', stages: [] }]
  })
  mocks.listPlugins.mockReset().mockResolvedValue(pageOf([makePlugin('sign')]))
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([])
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalChain.mockReset().mockResolvedValue({})
  mocks.placeGlobal.mockReset().mockResolvedValue({})
  mocks.updateGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.removeGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.getRuntimeStatus.mockReset().mockResolvedValue({ available: false, items: [] })
  mocks.listRoutes.mockReset().mockImplementation(() => Promise.resolve(routeRowsWithFilters()))
  mocks.listBindings.mockReset().mockResolvedValue([])
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.updateBinding.mockReset().mockResolvedValue({})
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.deletePlugin.mockReset().mockResolvedValue({})
  mocks.validateConfig.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue({})
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

// ── B1 两条细条存在且位置正确 ─────────────────────────────────────────────
describe('S13-U3-B — SCG 细条存在与位置（首/尾泳道之外）', () => {
  it('全局 scope：chn-scg-req / chn-scg-res 渲染，DOM 位置分别在首泳道之前、尾泳道之后', async () => {
    const { wrapper } = await factory()
    const req = need(wrapper, 'chn-scg-req', '请求方向细条')
    const res = need(wrapper, 'chn-scg-res', '响应方向细条')
    const scroll = need(wrapper, 'chn-scroll', '横滚容器')
    const children = Array.from((scroll.element as HTMLElement).children)
    // S23-U1：单链三泳道，全局泳道根 testid = chn-lane-global（旧 chn-lane-pre-global 退场）
    const grid = children.find((el) => el.querySelector('[data-testid="chn-lane-global"]')) as HTMLElement
    expect(grid, '泳道 grid 是 chn-scroll 中间子元素').toBeDefined()
    expect(children.indexOf(req.element)).toBeLessThan(children.indexOf(grid))
    expect(children.indexOf(res.element)).toBeGreaterThan(children.indexOf(grid))
    // 请求方向文案钉住引擎事实（先于所有插件 / 晚于所有插件）
    expect(req.text()).toContain(t('v2.chain.scgLaneReq'))
    expect(res.text()).toContain(t('v2.chain.scgLaneRes'))
  })

  it('细条不可拖入：无 draggable 属性、无拖拽事件入口', async () => {
    const { wrapper } = await factory()
    expect(need(wrapper, 'chn-scg-req').attributes('draggable')).toBeUndefined()
    expect(need(wrapper, 'chn-scg-res').attributes('draggable')).toBeUndefined()
  })
})

// ── B3 全局 scope / 未选路由通用说明 ──────────────────────────────────────
describe('S13-U3-B — 全局 scope 与未选路由只显示通用说明', () => {
  it('全局 scope：两条细条均为通用说明、无任何胶囊', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneGeneric'))
    expect(one(wrapper, 'chn-scg-res').text()).toContain(t('v2.chain.scgLaneGeneric'))
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(0)
    expect(wrapper.findAll('[data-testid^="chn-scg-res-"]').length).toBe(0)
  })

  it('路由级 scope 未选路由：仍是通用说明', async () => {
    const { wrapper } = await factory()
    await wrapper.find('[data-testid="chn-scope-route"]').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-route-empty').exists(), '未选路由空态在场').toBe(true)
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneGeneric'))
    expect(one(wrapper, 'chn-scg-res').text()).toContain(t('v2.chain.scgLaneGeneric'))
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(0)
  })
})

// ── B2 选中路由：方向拆分胶囊 ─────────────────────────────────────────────
describe('S13-U3-B — 选中路由后列出真实 SCG 过滤器（方向拆分）', () => {
  it('5001：请求方向 StripPrefix/AddRequestHeader 两枚胶囊（definitionName + 参数小字），响应方向 AddResponseHeader 一枚', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper, '5001')
    const reqBar = one(wrapper, 'chn-scg-req')
    expect(reqBar.text()).toContain('StripPrefix')
    expect(reqBar.text()).toContain('AddRequestHeader')
    expect(reqBar.text()).toContain('1')
    expect(reqBar.text()).toContain('X-Foo, bar')
    const reqChips = wrapper.findAll('[data-testid^="chn-scg-req-"]')
    expect(reqChips.length).toBe(2)
    expect(reqChips[0].attributes('data-testid')).toBe('chn-scg-req-0')
    expect(reqChips[1].attributes('data-testid')).toBe('chn-scg-req-1')
    // 响应方向：AddResponseHeader 拆到响应细条，不在请求条
    expect(one(wrapper, 'chn-scg-res').text()).toContain('AddResponseHeader')
    expect(wrapper.findAll('[data-testid^="chn-scg-res-"]').length).toBe(1)
    expect(reqBar.text()).not.toContain('AddResponseHeader')
  })

  it('5002 filters=[]：两个方向各显示「本路由没有该方向的 SCG 过滤器」', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper, '5002')
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneNone'))
    expect(one(wrapper, 'chn-scg-res').text()).toContain(t('v2.chain.scgLaneNone'))
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(0)
    expect(wrapper.findAll('[data-testid^="chn-scg-res-"]').length).toBe(0)
  })

  it('旧后端不下发 filters（undefined）不崩：按「没有该方向的过滤器」处理', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper, '5003')
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneNone'))
    expect(one(wrapper, 'chn-scg-res').text()).toContain(t('v2.chain.scgLaneNone'))
  })

  it('选中路由变化同步刷新：5001 → 5002 胶囊退场、无过滤器文案出现', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper, '5001')
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(2)
    await enterRouteScope(wrapper, '5002')
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(0)
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneNone'))
  })

  it('切回全局 scope：胶囊退场、回到通用说明', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper, '5001')
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(2)
    await wrapper.find('[data-testid="chn-scope-global"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('[data-testid^="chn-scg-req-"]').length).toBe(0)
    expect(one(wrapper, 'chn-scg-req').text()).toContain(t('v2.chain.scgLaneGeneric'))
  })
})

// ── i18n ──────────────────────────────────────────────────────────────────
describe('S13-U3 — i18n key 双语存在（v2.chain.* 新增）', () => {
  it.each(['scgLaneReq', 'scgLaneRes', 'scgLaneGeneric', 'scgLaneNone'])('v2.chain.%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, `v2.chain.${key}`), `zh-CN 缺少 v2.chain.${key}`).toBeDefined()
    expect(dig(enUS, `v2.chain.${key}`), `en-US 缺少 v2.chain.${key}`).toBeDefined()
  })

  it('细条文案钉住执行顺序事实：请求先于插件 / 响应晚于插件', () => {
    expect(String(dig(zhCN, 'v2.chain.scgLaneReq'))).toContain('先于')
    expect(String(dig(zhCN, 'v2.chain.scgLaneRes'))).toContain('晚于')
    expect(String(dig(enUS, 'v2.chain.scgLaneReq'))).toMatch(/before/i)
    expect(String(dig(enUS, 'v2.chain.scgLaneRes'))).toMatch(/after/i)
  })
})
