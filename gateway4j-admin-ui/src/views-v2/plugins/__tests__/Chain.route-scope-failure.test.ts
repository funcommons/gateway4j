import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：插件链路由级作用域的路由清单加载失败要显式（契约 §11 S13-U1）。
 * 现状：enterRouteScope 里 listRoutes 失败静默 routes=[] → 路由选择器空转，
 * 只剩「请选择路由」指引，用户无从得知失败。裁决：选择器内出 chn-routes-error
 * 错误条 + 重试钮，点击重拉；成功后错误条退场、选项行恢复。
 */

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
  getRuntimeStatus: mocks.getRuntimeStatus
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

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function makePlugin(id: string, over: Record<string, unknown> = {}) {
  return {
    id, plugin_id: `pid-${id}`, plugin_name: `plug_${id}`, plugin_type: 'GROOVY',
    scope: 'GLOBAL', status: 'ENABLED', sort_order: 0, config: '{}', ...over
  }
}
function makeRouteNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '1', created_at: 0, updated_at: 0, plugins: [], children: [], ...over
  }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins/chain', component: Chain as any },
      { path: '/plugins', component: stub },
      { path: '/plugins/new', component: stub },
      { path: '/plugins/:id/edit', component: stub },
      { path: '/v2/plugins/editor/:id?', component: stub }
    ]
  })
  await router.push('/v2/plugins/chain')
  await router.isReady()
  const wrapper = mount(Chain, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
async function enterRouteScope(w: VueWrapper<any>) {
  await one(w, 'chn-scope-route').trigger('click')
  await flushPromises()
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listGlobalChain.mockReset().mockResolvedValue({ chain: [] })
  mocks.listPlugins.mockReset().mockResolvedValue({ records: [makePlugin('80')], total: 1, size: 200, current: 1, pages: 1 })
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([])
  mocks.getRuntimeStatus.mockReset().mockResolvedValue({ available: false })
  mocks.listRoutes.mockReset().mockResolvedValue([makeRouteNode('5001', { route_name: '用户服务分发' })])
  mocks.listBindings.mockReset().mockResolvedValue([])
})

describe('v2 chain — 路由级作用域的路由清单加载失败要显式（S13-U1）', () => {
  it('i18n key v2.chain.routesLoadFailed 双语存在', () => {
    expect(dig(zhCN, 'v2.chain.routesLoadFailed'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.chain.routesLoadFailed'), 'en-US 缺 key').toBeDefined()
  })

  it('进入路由级 scope 且 listRoutes reject → chn-routes-error 错误条 + 重试钮', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('db down'))
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const err = one(wrapper, 'chn-routes-error')
    expect(err.exists(), '路由清单失败应有 chn-routes-error').toBe(true)
    expect(err.text()).toContain(t('v2.chain.routesLoadFailed'))
    expect(err.attributes('role')).toBe('alert')
    expect(one(wrapper, 'chn-routes-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(one(wrapper, 'chn-route-opt-5001').exists()).toBe(false)
  })

  it('点击 chn-routes-retry 重新拉取：成功后错误条退场、选项行恢复', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('db down'))
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-routes-error').exists()).toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    await one(wrapper, 'chn-routes-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-routes-error').exists()).toBe(false)
    expect(one(wrapper, 'chn-route-opt-5001').exists()).toBe(true)
  })
})
