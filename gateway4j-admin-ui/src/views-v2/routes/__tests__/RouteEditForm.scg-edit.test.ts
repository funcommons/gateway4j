/**
 * S13-U7-C-T：RouteEditForm「SCG 谓词 / 过滤器 / 元数据」区 + PATCH 三键（RED 先行）。
 *
 * 契约（契约 §11 S13-U7 行 C + PATCH 接口契约）：
 * - 常驻区 ref-scg（三 tab 骨架零变化——RouteEditForm.test.ts/layout 钉死 .fc-tab × 3，
 *   SCG 区与 ref-chain 同列「常驻段」，不进 tab）：复用 ScgDefinitionRows 两张
 *   （谓词 ref-scg-pred-<i> / 过滤器 ref-scg-filter-<i>，定义串输入 = <prefix>-<行号>）
 *   + metadata JSON 文本框 ref-scg-metadata。
 * - 谓词行【不含 Path=】：区顶部一句说明「路径由上方 path 字段决定」（v2.edit.scgPathHint）。
 * - 回填：getRoute 的 predicates[]/filters[]/metadata（JSON 文本）逐项落行。
 * - 保存 payload：改动过的键才携带（后端 null=不改）——
 *     predicates（不含 Path=，行原文）/ filters / metadata（JSON 对象）；
 *   只改基础字段不动 SCG 区 → payload 不带这三个键。
 * - metadata 文本框须是合法 JSON 对象或空 → 否则前端拦截（ref-save-error），不发请求。
 * - DISPATCH 同样可配（去 Path= 护栏在后端 10100，前端把 message 原样显示——
 *   走既有 saveError 通道，本文件只钉 BACKEND 形态）。
 *
 * mount/fixture 惯例跟随 RouteEditForm.test.ts（mock 面 / factory / vm 通道一致）。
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
  getScgCapabilities: vi.fn(),
  scgValidate: vi.fn(),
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
  getScgCapabilities: mocks.getScgCapabilities,
  scgValidate: mocks.scgValidate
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
    hasPermission: vi.fn(() => true),
    hasAnyPermission: vi.fn(() => true),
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

// 必须 vi.hoisted：vi.mock 工厂引用它，工厂随 import 提升执行（RouteEditForm.test.ts 先例）
const envState = vi.hoisted(() => ({
  available: true,
  current: 'prod',
  options: [
    { value: 'prod', label: 'prod' },
    { value: 'dev', label: 'dev' }
  ]
}))

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// ── fixtures（RouteDetail 真实形状：S13-B1 起 getRoute 带 predicates/filters/metadata）──

function makeRoute(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', sort_order: 1, remark: '旧备注',
    parent_route_id: null, tags: 'edge', environment: 'prod',
    status: 'DRAFT', config_version: '42',
    predicates: [] as string[], filters: [] as string[], metadata: '{}',
    conditions: [] as unknown[], children: [], ...over
  }
}

function defaultNodes() {
  return [
    makeRoute('r1', { route_type: 'DISPATCH', upstream_url: '', children: [makeRoute('c1')] }),
    makeRoute('r2', { route_type: 'DISPATCH', upstream_url: '' }),
    makeRoute('r3')
  ]
}

/** RouteConditionDto（分发条件；DISPATCH 用例的 effectiveConds 预检需要非空条件） */
function makeCond(over: Record<string, unknown> = {}) {
  return {
    condition_type: 'HEADER', operator: 'EQ', condition_key: 'X-Canary',
    condition_value: 'on', target_route_id: 'r2', priority: 1, ...over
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
const inputVal = (w: VueWrapper<any>, tid: string) =>
  String((w.find(`input[data-testid="${tid}"]`).element as HTMLInputElement)?.value ?? '')
const areaVal = (w: VueWrapper<any>, tid: string) =>
  String((w.find(`textarea[data-testid="${tid}"]`).element as HTMLTextAreaElement)?.value ?? '')

beforeEach(() => {
  setActivePinia(createPinia())
  envState.available = true
  envState.current = 'prod'
  mocks.getRoute.mockReset().mockImplementation(async (id: string) => makeRoute(id))
  mocks.listRoutes.mockReset().mockResolvedValue(defaultNodes())
  mocks.updateRoute.mockReset().mockResolvedValue(makeRoute('r1'))
  mocks.validateRoute.mockReset().mockResolvedValue({})
  mocks.listBindings.mockReset().mockResolvedValue([])
  mocks.getPluginChain.mockReset().mockResolvedValue({ route_id: 'r1', route_name: 'x', chain: [] })
  mocks.listBuiltinTypes.mockReset().mockResolvedValue([{ plugin_id: 'p1', plugin_name: 'rate-limit' }])
  mocks.getScgCapabilities.mockReset().mockResolvedValue({ degraded: false, predicates: [], filters: [] })
  mocks.scgValidate.mockReset().mockResolvedValue({ degraded: false, results: [] })
  mocks.mapFieldErrors.mockReset().mockReturnValue({})
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReset().mockReturnValue(true)
})

// ── i18n（v2.edit 新增 key 双语存在）───────────────────────────────────────

describe('S13-U7-C — i18n key 双语存在（铁律 6）', () => {
  it.each(['scgTitle', 'scgPathHint'])('v2.edit.%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, `v2.edit.${key}`), `zh-CN 缺少 v2.edit.${key}`).toBeDefined()
    expect(dig(enUS, `v2.edit.${key}`), `en-US 缺少 v2.edit.${key}`).toBeDefined()
  })
})

// ── 常驻区结构与回填 ───────────────────────────────────────────────────────

describe('S13-U7-C — SCG 常驻区结构（不进 tab；谓词区不含 Path=）', () => {
  it('ref-scg 常驻区在；顶部说明「路径由上方 path 字段决定」；谓词/过滤器/元数据三块齐', async () => {
    const { wrapper } = await factory()
    const scg = one(wrapper, 'ref-scg')
    expect(scg.exists()).toBe(true)
    expect(scg.text()).toContain(t('v2.edit.scgTitle'))
    expect(scg.text()).toContain(t('v2.edit.scgPathHint'))
    expect(one(wrapper, 'ref-scg-add-pred').exists()).toBe(true)
    expect(one(wrapper, 'ref-scg-add-filter').exists()).toBe(true)
    expect(one(wrapper, 'ref-scg-metadata').exists()).toBe(true)
    // 三 tab 骨架零变化（RouteEditForm.layout.test.ts 同口径，此处不回退）
    expect(wrapper.findAll('.fc-tab')).toHaveLength(3)
  })

  it('回填：getRoute predicates/filters/metadata 落行（定义串输入值逐字）', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', {
      predicates: ['Header=X-Canary, 1', 'Query=color, red'],
      filters: ['AddRequestHeader=X-Foo, bar', 'StripPrefix=2'],
      metadata: '{"team":"core"}'
    }))
    const { wrapper } = await factory()
    await flushPromises()
    expect(inputVal(wrapper, 'ref-scg-pred-0')).toBe('Header=X-Canary, 1')
    expect(inputVal(wrapper, 'ref-scg-pred-1')).toBe('Query=color, red')
    expect(inputVal(wrapper, 'ref-scg-filter-0')).toBe('AddRequestHeader=X-Foo, bar')
    expect(inputVal(wrapper, 'ref-scg-filter-1')).toBe('StripPrefix=2')
    expect(areaVal(wrapper, 'ref-scg-metadata')).toBe('{"team":"core"}')
  })
})

// ── 保存 payload 三键 ─────────────────────────────────────────────────────

describe('S13-U7-C — 保存 payload：三键随改动携带（后端 null=不改）', () => {
  it('①动了 SCG 区且 path 非空 → predicates[0] === `Path=<path>`（path 派生首项）+ 行区紧随', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', {
      path: '/api/r1/**',
      predicates: ['Header=X-Canary, 1'],
      filters: ['AddRequestHeader=X-Foo, bar'],
      metadata: '{"team":"core"}'
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-scg-pred-0').setValue('Header=X-Canary, 2')
    await one(wrapper, 'ref-scg-metadata').setValue('{"team":"core","v":3}')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    const body = mocks.updateRoute.mock.calls[0][1] as Record<string, unknown>
    // V 实播二轮必修：提供 predicates 时 Path= 是 path 的唯一真相源（S13-B1 契约）——
    // 后端把「predicates 无 Path=」解读为 path 应为 null，与同时携带的 path 冲突 → 10100。
    // 修复：由 path 字段派生首项 Path= 拼进 predicates；path 照旧一起发，两边一致不报错。
    expect(body.predicates).toEqual(['Path=/api/r1/**', 'Header=X-Canary, 2'])
    expect((body.predicates as string[]).filter((p) => p.startsWith('Path='))).toHaveLength(1)
    expect(body.filters).toEqual(['AddRequestHeader=X-Foo, bar'])
    expect(body.metadata).toEqual({ team: 'core', v: 3 })
    expect(body.path).toBe('/api/r1/**')
  })

  it('②path 为空（DISPATCH 不校验 path）且动了 SCG 区 → predicates 不含 Path= 且 payload.path 为空串', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', {
      route_type: 'DISPATCH', path: '', upstream_url: '',
      predicates: ['Header=X-Canary, 1'], filters: [], metadata: '{}',
      conditions: [makeCond()]
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-scg-pred-0').setValue('Header=X-Canary, 2')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    const body = mocks.updateRoute.mock.calls[0][1] as Record<string, unknown>
    expect(body.path).toBe('')
    expect(body.predicates).toEqual(['Header=X-Canary, 2'])
    expect((body.predicates as string[]).some((p) => p.startsWith('Path='))).toBe(false)
  })

  it('③只改 path 不动 SCG 区 → payload.path 已更新但不带 predicates（维持「不动不带」）', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', {
      predicates: ['Header=X-Canary, 1'],
      filters: ['AddRequestHeader=X-Foo, bar'],
      metadata: '{"team":"core"}'
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-input-path').setValue('/api/changed/**')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    const body = mocks.updateRoute.mock.calls[0][1] as Record<string, unknown>
    expect(body.path).toBe('/api/changed/**')
    expect(body).not.toHaveProperty('predicates')
    expect(body).not.toHaveProperty('filters')
    expect(body).not.toHaveProperty('metadata')
  })

  it('只改基础字段（remark）不动 SCG 区 → payload 不带 predicates/filters/metadata 三个键', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', {
      predicates: ['Header=X-Canary, 1'],
      filters: ['AddRequestHeader=X-Foo, bar'],
      metadata: '{"team":"core"}'
    }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-input-remark').setValue('只改备注')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    const body = mocks.updateRoute.mock.calls[0][1] as Record<string, unknown>
    expect(body).not.toHaveProperty('predicates')
    expect(body).not.toHaveProperty('filters')
    expect(body).not.toHaveProperty('metadata')
  })

  it('metadata 改为空串（清空）→ payload.metadata = {}（合法空对象）', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', { metadata: '{"team":"core"}' }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-scg-metadata').setValue('')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    expect((mocks.updateRoute.mock.calls[0][1] as Record<string, unknown>).metadata).toEqual({})
  })
})

// ── V 实播必修：已发布路由防御门禁（其它入口打开 → 保存 disabled + 说明，不发 PATCH）──

describe('S13-U7-必修 — 已发布路由（防御）：保存 disabled + ref-published-hint，不发 PATCH', () => {
  it("getRoute status='PUBLISHED' → ref-action-save disabled + ref-published-hint 渲染；点击保存零调用", async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', { status: 'PUBLISHED', config_version: '7' }))
    const { wrapper } = await factory()
    const save = one(wrapper, 'ref-action-save')
    expect(save.exists()).toBe(true)
    expect(save.attributes('disabled')).toBeDefined()
    const hint = one(wrapper, 'ref-published-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain('已发布')
    expect(hint.text()).toContain('下线')
    // 防御双保险：即便 click 事件抵达（jsdom dispatchEvent 不被 disabled 拦），save() 守卫拦截
    await save.trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).not.toHaveBeenCalled()
  })

  it("status='DRAFT' → ref-action-save 可点（无 disabled），ref-published-hint 不渲染（既有行为不回退）", async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'ref-action-save').attributes('disabled')).toBeUndefined()
    expect(one(wrapper, 'ref-published-hint').exists()).toBe(false)
  })

  it('v2.edit.publishedHint 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.edit.publishedHint'), 'zh-CN 缺少 publishedHint').toBeDefined()
    expect(dig(enUS, 'v2.edit.publishedHint'), 'en-US 缺少 publishedHint').toBeDefined()
  })
})

// ── metadata 坏 JSON 前端拦截 ─────────────────────────────────────────────

describe('S13-U7-C — metadata 坏 JSON：前端拦截（ref-save-error），不发请求', () => {
  it.each(['{bad json', '[1,2]', '"str"'])('metadata=%s → ref-save-error 提示 + updateRoute 零调用', async (bad) => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', { metadata: '{"team":"core"}' }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-scg-metadata').setValue(bad)
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    const err = one(wrapper, 'ref-save-error')
    expect(err.exists()).toBe(true)
    expect(err.text().length).toBeGreaterThan(0)
    expect(err.text()).toContain('JSON')
    expect(mocks.updateRoute).not.toHaveBeenCalled()
  })

  it('metadata 回填即合法但未改动 → 保存不拦截（payload 不带 metadata 键）', async () => {
    mocks.getRoute.mockResolvedValue(makeRoute('r1', { metadata: '{"team":"core"}' }))
    const { wrapper } = await factory()
    await one(wrapper, 'ref-input-remark').setValue('改备注')
    await one(wrapper, 'ref-action-save').trigger('click')
    await flushPromises()
    expect(mocks.updateRoute).toHaveBeenCalledTimes(1)
    expect(mocks.updateRoute.mock.calls[0][1]).not.toHaveProperty('metadata')
  })
})
