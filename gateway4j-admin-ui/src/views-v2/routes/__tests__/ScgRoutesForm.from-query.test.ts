/**
 * S27-P4：新建页（/v2/routes/new）支持「创建后回到来源页」。
 *
 * 契约（钉死，接线票按此拼 URL）：
 *   ?from=<返回路径> —— 只接受站内 /v2/ 开头相对路径，其它值忽略（含 . / .. 穿越段）；创建成功后
 *       router.push(`<from>?select=<首条新路由 id>`，select 拼在 #fragment 前、hash 保留）
 *       （「创建并发布」全部发布成功时同样回来源页；存在发布失败行时留在本页结果卡，
 *       可单条重试，不吞失败）。无 / 非法 from → 原行为
 *       （停在 /v2/routes/new 出成功引导条，不自动跳转，ScgRoutesForm.test.ts 已钉）。
 *   新路由 id 来源 = createRoutesBatch 响应 data.created[0].route_id（多条取首条；
 *   created 为空 / 无 id → 回 from 不带 select）。
 *   ?parent=<routeId> —— 本页【不支持】：提交走 POST /v1/routes/batch，该接口无 parent_route_id
 *   （RouteBulkController.BatchRouteRequest 契约实锤，建不了分发父子关系，S13-U10 头注同口径）
 *   → 参数被忽略、无提示、不崩，走原流程。建分发子路由请走 /v2/routes/wizard（S27-P4 向导侧）。
 *
 * 独立文件原因：发布用例需要 @/api/routes mock 携带 publishRoute，不动 ScgRoutesForm.test.ts
 * 的冻结 mock（既有用例零改动）。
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
  createRoutesBatch: vi.fn(),
  publishRoute: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  createRoutesBatch: mocks.createRoutesBatch,
  publishRoute: mocks.publishRoute
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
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

import Form from '@/views-v2/routes/ScgRoutesForm.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)
const inputEl = (w: VueWrapper<any>, id: string) => {
  const el = w.find(`input[data-testid="${id}"]`)
  return el.exists() ? el : w.find(`textarea[data-testid="${id}"]`)
}
const setInput = async (w: VueWrapper<any>, id: string, value: string) => {
  await inputEl(w, id).setValue(value)
}
/** 填一份最小可用表单（name/uri 齐，谓词带 Path=） */
async function fillValid(w: VueWrapper<any>) {
  await setInput(w, 'scg-name-0', 'api_gateway')
  await setInput(w, 'scg-uri-0', 'http://user-service:8080')
  await tid(w, 'scg-add-pred-0').trigger('click')
  await setInput(w, 'scg-pred-0-0', 'Path=/api/**')
}
async function submit(w: VueWrapper<any>, testid = 'scg-submit') {
  await tid(w, testid).trigger('click')
  await flushPromises()
}

async function factory(query: Record<string, string> = {}): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/new', component: Form as any },
      { path: '/v2/routes', component: stub },
      // from 的接线目标（拓扑页桩）
      { path: '/v2/routes/topology', component: stub }
    ]
  })
  await router.push({ path: '/v2/routes/new', query })
  await router.isReady()
  const wrapper = mount(Form, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.createRoutesBatch.mockReset().mockResolvedValue({
    created: [
      { route_id: '1', route_name: 'api_gateway', uri: 'http://user-service:8080', path: '/api/**', predicates_count: 1, filters_count: 0 },
      { route_id: '2', route_name: 'order_route', uri: 'http://order-service:9090', path: '/order/**', predicates_count: 1, filters_count: 0 }
    ]
  })
  mocks.publishRoute.mockReset().mockResolvedValue({ id: '1', status: 'PUBLISHED' })
  Object.values(mocks.toast).forEach((fn) => (fn as any).mockClear())
  mocks.canEdit.mockReturnValue(true)
})

describe('S27-P4 — ?from=<返回路径>：创建成功回来源页', () => {
  it('创建成功 → push(<from>?select=<首条新 id>)；多条 created 取第一条', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await fillValid(wrapper)
    await submit(wrapper)
    expect(mocks.createRoutesBatch).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('1')
  })

  it('from 非 /v2/ 开头 → 忽略：停在 /v2/routes/new 出成功引导条（原行为）', async () => {
    const { wrapper, router } = await factory({ from: 'https://evil.example/x' })
    await fillValid(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/new')
    expect(tid(wrapper, 'scg-success').exists()).toBe(true)
  })

  it('created 无可回传 id（route_id 空）→ 回 from 不带 select（不崩）', async () => {
    mocks.createRoutesBatch.mockResolvedValue({ created: [{ route_id: '', route_name: 'x', path: null }] })
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await fillValid(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('创建并发布全部成功 → 回 <from>?select=<首条新 id>（既有动作同样回来源页）', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await fillValid(wrapper)
    await submit(wrapper, 'scg-submit-publish')
    expect(mocks.publishRoute).toHaveBeenCalledTimes(2)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('1')
  })

  it('创建并发布存在失败行 → 留在本页结果卡（失败如实展示 + 可重试），不跳转', async () => {
    mocks.publishRoute.mockRejectedValue(new Error('publish exploded'))
    const { wrapper, router } = await factory({ from: '/v2/routes/topology' })
    await fillValid(wrapper)
    await submit(wrapper, 'scg-submit-publish')
    expect(router.currentRoute.value.path, '有发布失败必须留在本页').toBe('/v2/routes/new')
    const banner = tid(wrapper, 'scg-success')
    expect(banner.exists()).toBe(true)
    expect(tid(wrapper, 'scg-success-route-0-status').exists()).toBe(true)
    // 失败行保留重试入口（scg-success-route-<i>-retry）
    expect(tid(wrapper, 'scg-success-route-0-retry').exists()).toBe(true)
  })

  // S27-FV-e：/v2/../../x 类穿越写法必须被忽略（vue-router 会把路径原样落成未匹配路由）
  it.each([['/v2/../../x'], ['/v2/routes/../topology'], ['/v2/./topology']])(
    'from 带穿越路径段（%s）→ 忽略：停在本页出成功结果卡（原行为）',
    async (badFrom) => {
      const { wrapper, router } = await factory({ from: badFrom })
      await fillValid(wrapper)
      await submit(wrapper)
      expect(router.currentRoute.value.path).toBe('/v2/routes/new')
      expect(tid(wrapper, 'scg-success').exists()).toBe(true)
      expect(router.currentRoute.value.query.select).toBeUndefined()
    }
  )

  // S27-FV-e：select 必须落在 query（fragment 之前），hash 原样保留
  it('from 带 #fragment → select 拼在 query 上、hash 保留（不被吞进 fragment）', async () => {
    const { wrapper, router } = await factory({ from: '/v2/routes/topology#tab-a' })
    await fillValid(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(router.currentRoute.value.hash).toBe('#tab-a')
    expect(String(router.currentRoute.value.query.select)).toBe('1')
  })
})

describe('S27-P4 — ?parent=<routeId>：本页 batch 接口建不了父子 → 参数被忽略', () => {
  it('带 parent 进入 → 无提示不崩，提交仍走 batch（payload 无 parent 概念），无 from 时停在原页', async () => {
    const { wrapper, router } = await factory({ parent: '-150' })
    expect(wrapper.text(), '本页不渲染父路由提示（不支持 parent）').not.toContain('vip_dispatch')
    await fillValid(wrapper)
    await submit(wrapper)
    expect(mocks.createRoutesBatch).toHaveBeenCalledTimes(1)
    const payloadRoutes = (mocks.createRoutesBatch.mock.calls[0][0] as { routes: Array<Record<string, unknown>> }).routes
    for (const r of payloadRoutes) expect(r.parent_route_id).toBeUndefined()
    expect(router.currentRoute.value.path).toBe('/v2/routes/new')
    expect(tid(wrapper, 'scg-success').exists()).toBe(true)
  })

  it('parent + from 组合 → from 生效（parent 被忽略）', async () => {
    const { wrapper, router } = await factory({ parent: '-150', from: '/v2/routes/topology' })
    await fillValid(wrapper)
    await submit(wrapper)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(String(router.currentRoute.value.query.select)).toBe('1')
  })
})
