import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：编辑页路径映射段（DISPATCH）加载失败补「重试」钮（契约 §11 S13-U1）。
 * 现状：listRouteChildren 失败 → ref-paths-error 警告条无重试入口，路径映射行空转。
 * 裁决：警告条内加重试钮，点击重拉子路由；成功后警告条退场、行恢复。
 */

const mocks = vi.hoisted(() => ({
  getRoute: vi.fn(),
  listRoutes: vi.fn(),
  updateRoute: vi.fn(),
  validateRoute: vi.fn(),
  listBindings: vi.fn(),
  getPluginChain: vi.fn(),
  listBuiltinTypes: vi.fn(),
  listRouteChildren: vi.fn(),
  createRoute: vi.fn(),
  deleteRoute: vi.fn(),
  mapFieldErrors: vi.fn(() => ({}) as Record<string, string>),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  getRoute: mocks.getRoute,
  listRoutes: mocks.listRoutes,
  updateRoute: mocks.updateRoute,
  validateRoute: mocks.validateRoute,
  listBindings: mocks.listBindings,
  getPluginChain: mocks.getPluginChain,
  listRouteChildren: mocks.listRouteChildren,
  createRoute: mocks.createRoute,
  deleteRoute: mocks.deleteRoute
}))
vi.mock('@/api/plugins', () => ({ listBuiltinTypes: mocks.listBuiltinTypes }))
vi.mock('@/api/http', async (importOriginal) => {
  const actual = await importOriginal<Record<string, unknown>>()
  return { ...actual, mapFieldErrors: mocks.mapFieldErrors }
})
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.canEdit,
    hasAnyPermission: mocks.canEdit,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/store/environment', () => ({
  useEnvironments: () => envState
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<Record<string, unknown>>()
  return { ...actual, toast: mocks.toast }
})

import RouteEditForm from '@/views-v2/routes/RouteEditForm.vue'

const envState = vi.hoisted(() => ({
  available: true,
  current: 'prod',
  options: [
    { value: 'prod', label: 'prod' },
    { value: 'dev', label: 'dev' }
  ]
}))

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function makeRoute(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', sort_order: 1, remark: '',
    parent_route_id: null, tags: '', environment: 'prod',
    status: 'DRAFT', config_version: '42', conditions: [] as unknown[], children: [], ...over
  }
}
function makeDispatch() {
  return makeRoute('rp', {
    route_type: 'DISPATCH', path: '/api/dispatch/**', upstream_url: '',
    conditions: [{ condition_type: 'QUERY', operator: 'EQ', condition_key: 'version', condition_value: 'v2', target_route_id: '', priority: 1 }],
    config_version: '9'
  })
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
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
    props: { routeId: 'rp' },
    global: { plugins: [ElementPlus, createPinia(), i18n, router] }
  })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.getRoute.mockReset().mockResolvedValue(makeDispatch())
  mocks.listRouteChildren.mockReset().mockResolvedValue([makeRoute('c1', { path: '/api/dispatch/v1/**' })])
})

describe('v2 edit — 路径映射段加载失败补重试（S13-U1）', () => {
  it('listRouteChildren reject → ref-paths-error 带重试钮；点击重拉成功后警告条退场、行恢复', async () => {
    mocks.listRouteChildren.mockRejectedValueOnce(new Error('children down'))
    const { wrapper } = await factory()
    const err = one(wrapper, 'ref-paths-error')
    expect(err.exists(), '子路由装载失败应有 ref-paths-error').toBe(true)
    expect(one(wrapper, 'ref-paths-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(mocks.listRouteChildren).toHaveBeenCalledTimes(1)
    await one(wrapper, 'ref-paths-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRouteChildren).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'ref-paths-error').exists()).toBe(false)
    expect(one(wrapper, 'ref-path-row-0').exists()).toBe(true)
  })
})
