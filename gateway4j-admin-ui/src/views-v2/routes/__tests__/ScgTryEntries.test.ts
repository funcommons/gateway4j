/**
 * S13-U6-T：「试一试」三处入口（契约 docs/ui-v2/实施契约.md §11 票拆 S13-U6 行 B 件）。
 * 先红是预期：C 步落 ScgRouteEditor.vue（scg-try-<ri>）/ Detail.vue（dtl-action-try）/ List.vue（act-try-<id>）。
 *
 * - 新建页每卡卡头「试一试」scg-try-<ri>（删除钮 scg-rm-route-<ri> 左侧）：由卡模型构造
 *   candidate（route_name / route_type:'BACKEND' / path = 首个 Path= 的 pattern /
 *   predicates 去掉 Path= / filters / order / upstream_url = uri），请求 path 用候选 path
 *   把 ** 换成 x 作示例；卡没填 Path= 时禁用 + title「先填 Path=」。
 * - 详情页头部 dtl-action-try → /v2/debug?mode=sim&route_id={id}&path={route.path}。
 * - 列表页 act-try-{id}（act-debug 旁）→ 同详情；act-debug 保留原行为（/v2/debug 无参）。
 *
 * 挂载基座 = ScgRoutesForm.enhance.test.ts（Form）+ List.test.ts（List）+ Detail.test.ts（Detail）
 * 三套 mock 面的并集；冻结五文件零改动（它们的 mock 只有 createRoutesBatch —— 本页新
 * 增调用一律动态 import + try/catch 降级，与本文件无关：入口按钮不发请求，只 router.push）。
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
  // routes（三页并集）
  listRoutes: vi.fn(),
  createRoutesBatch: vi.fn(),
  getScgCapabilities: vi.fn(),
  scgValidate: vi.fn(),
  scgShadowCheck: vi.fn(),
  publishRoute: vi.fn(),
  duplicateRoute: vi.fn(),
  offlineRoute: vi.fn(),
  deleteRoute: vi.fn(),
  bulkPublishRoutes: vi.fn(),
  bulkOfflineRoutes: vi.fn(),
  bulkDeleteRoutes: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn(),
  // v2（List/Detail 流量）
  fetchTrafficSummary: vi.fn(),
  fetchRouteTimeseries: vi.fn(),
  // misc（Detail 操作记录）
  listAuditLogs: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  confirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  createRoutesBatch: mocks.createRoutesBatch,
  getScgCapabilities: mocks.getScgCapabilities,
  scgValidate: mocks.scgValidate,
  scgShadowCheck: mocks.scgShadowCheck,
  publishRoute: mocks.publishRoute,
  duplicateRoute: mocks.duplicateRoute,
  offlineRoute: mocks.offlineRoute,
  deleteRoute: mocks.deleteRoute,
  bulkPublishRoutes: mocks.bulkPublishRoutes,
  bulkOfflineRoutes: mocks.bulkOfflineRoutes,
  bulkDeleteRoutes: mocks.bulkDeleteRoutes,
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff,
  getRouteSyncStatus: mocks.getRouteSyncStatus
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary,
  fetchRouteTimeseries: mocks.fetchRouteTimeseries
}))
vi.mock('@/api/misc', () => ({
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.confirm })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})
vi.mock('@/components-v2/editor/FcYamlEditor.vue', () => ({
  default: {
    name: 'FcYamlEditor',
    props: ['modelValue', 'disabled', 'maxlength', 'rows'],
    emits: ['update:modelValue'],
    template: `<textarea data-testid="yde-content" :value="modelValue"
      @input="$emit('update:modelValue', $event.target.value)"></textarea>`
  }
}))
vi.mock('@/views-v2/routes/RouteEditForm.vue', () => ({
  default: { name: 'RouteEditForm', template: '<div data-testid="ref-edit-form-stub" />' }
}))

import ScgRoutesForm from '@/views-v2/routes/ScgRoutesForm.vue'
import Detail from '@/views-v2/routes/Detail.vue'
import List from '@/views-v2/routes/List.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)
const inputEl = (w: VueWrapper<any>, id: string) => {
  const el = w.find(`input[data-testid="${id}"]`)
  return el.exists() ? el : w.find(`textarea[data-testid="${id}"]`)
}
async function setInput(w: VueWrapper<any>, id: string, value: string) {
  await inputEl(w, id).setValue(value)
}

function makeRouteNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '1', created_at: 0, updated_at: 0, plugins: [], children: [], ...over
  }
}

/* ═══ 新建页卡头「试一试」═══ */
describe('S13-U6-B — 新建页 scg-try-<ri>', () => {
  async function formFactory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/v2/routes/new', component: ScgRoutesForm as any },
        { path: '/v2/debug', component: stub }
      ]
    })
    await router.push('/v2/routes/new')
    await router.isReady()
    const wrapper = mount(ScgRoutesForm, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
    await flushPromises()
    return { wrapper, router }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.createRoutesBatch.mockReset().mockResolvedValue({ created: [] })
    mocks.scgShadowCheck.mockReset().mockResolvedValue({ warnings: [] })
    mocks.scgValidate.mockReset().mockResolvedValue({ degraded: false, results: [] })
    mocks.getScgCapabilities.mockReset().mockResolvedValue({
      degraded: false,
      predicates: [{ name: 'Path', supported: true }],
      filters: [{ name: 'StripPrefix', supported: true }]
    })
    mocks.canEdit.mockReturnValue(true)
  })

  it('卡头渲染 scg-try-0（删除钮左侧）；未填 Path= 时禁用且 title 提示先填 Path=', async () => {
    const { wrapper } = await formFactory()
    expect(tid(wrapper, 'scg-try-0').exists()).toBe(true)
    expect(tid(wrapper, 'scg-try-0').attributes('disabled')).toBeDefined()
    expect(tid(wrapper, 'scg-try-0').attributes('title')).toContain('Path=')
  })

  it('填 name/uri/Path=/api/** + Method=GET + StripPrefix=1 → 点 scg-try-0 跳 /v2/debug?mode=sim，candidate 与示例 path 如票面', async () => {
    const { wrapper, router } = await formFactory()
    await setInput(wrapper, 'scg-name-0', 'api_gateway')
    await setInput(wrapper, 'scg-uri-0', 'http://user-service:8080')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-1', 'Method=GET')
    await tid(wrapper, 'scg-add-filter-0').trigger('click')
    await setInput(wrapper, 'scg-filter-0-0', 'StripPrefix=1')
    await tid(wrapper, 'scg-try-0').trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.path).toBe('/v2/debug')
    expect(router.currentRoute.value.query.mode).toBe('sim')
    expect(router.currentRoute.value.query.path).toBe('/api/x')
    const candidate = JSON.parse(String(router.currentRoute.value.query.candidate))
    expect(candidate).toEqual({
      route_name: 'api_gateway',
      route_type: 'BACKEND',
      path: '/api/**',
      predicates: ['Method=GET'],
      filters: ['StripPrefix=1'],
      order: 0,
      upstream_url: 'http://user-service:8080'
    })
  })

  it('试一试入口不发任何请求（纯跳转；shadow/validate 只随输入照常，不因本按钮加调用）', async () => {
    const { wrapper } = await formFactory()
    await setInput(wrapper, 'scg-name-0', 'api_gateway')
    await setInput(wrapper, 'scg-uri-0', 'http://user-service:8080')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    const callsBefore = mocks.scgShadowCheck.mock.calls.length
    await tid(wrapper, 'scg-try-0').trigger('click')
    await flushPromises()
    expect(mocks.scgShadowCheck.mock.calls.length).toBeLessThanOrEqual(callsBefore + 1)
  })
})

/* ═══ 详情页 dtl-action-try ═══ */
describe('S13-U6-B — 详情页 dtl-action-try', () => {
  async function detailFactory(routeId = 'r1'): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/v2/routes/:id/detail', component: Detail as any },
        { path: '/v2/debug', component: stub },
        { path: '/v2/routes', component: stub }
      ]
    })
    await router.push(`/v2/routes/${routeId}/detail`)
    await router.isReady()
    const wrapper = mount(Detail, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
    await flushPromises()
    return { wrapper, router }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.listRoutes.mockReset().mockResolvedValue([
      makeRouteNode('r1', { route_name: 'user_service', path: '/api/u/**' })
    ])
    mocks.getRouteVersions.mockReset().mockResolvedValue({ records: [], total: 0 })
    mocks.getRouteVersionDiff.mockReset().mockResolvedValue({})
    mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
    mocks.fetchRouteTimeseries.mockReset().mockResolvedValue({ source: 'prometheus', data_points: [] })
    mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [], total: 0, size: 10, current: 1, pages: 0 })
    mocks.canEdit.mockReturnValue(true)
  })

  it('头部动作渲染 dtl-action-try → /v2/debug?mode=sim&route_id=r1&path=/api/u/**', async () => {
    const { wrapper, router } = await detailFactory()
    expect(tid(wrapper, 'dtl-action-try').exists()).toBe(true)
    await tid(wrapper, 'dtl-action-try').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/debug')
    expect(router.currentRoute.value.query).toMatchObject({ mode: 'sim', route_id: 'r1', path: '/api/u/**' })
    // 既有动作零变化
    expect(tid(wrapper, 'dtl-action-publish').exists()).toBe(true)
    expect(tid(wrapper, 'dtl-action-edit').exists()).toBe(true)
  })
})

/* ═══ 列表页 act-try-{id} ═══ */
describe('S13-U6-B — 列表页 act-try-{id}', () => {
  async function listFactory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/v2/routes', component: List as any },
        { path: '/v2/debug', component: stub }
      ]
    })
    await router.push('/v2/routes')
    await router.isReady()
    const wrapper = mount(List, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
    await flushPromises()
    return { wrapper, router }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.listRoutes.mockReset().mockResolvedValue([
      makeRouteNode('r1', { route_name: 'user_service', path: '/api/u/**' })
    ])
    mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
    mocks.fetchRouteTimeseries.mockReset().mockResolvedValue({ source: 'prometheus', data_points: [] })
    mocks.canEdit.mockReturnValue(true)
  })

  it('act-try-r1 在 act-debug 旁，点击 → /v2/debug?mode=sim&route_id=r1&path=/api/u/**；act-debug 保留无参跳转', async () => {
    const { wrapper, router } = await listFactory()
    await wrapper.find('[data-testid="route-expand-r1"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="act-try-r1"]').exists()).toBe(true)
    await wrapper.find('[data-testid="act-try-r1"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/debug')
    expect(router.currentRoute.value.query).toMatchObject({ mode: 'sim', route_id: 'r1', path: '/api/u/**' })

    // act-debug 原行为不变：无参跳 /v2/debug（票面「保留原行为」）
    await wrapper.find('[data-testid="act-debug"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/debug')
    expect(router.currentRoute.value.query.mode).toBeUndefined()
  })
})
