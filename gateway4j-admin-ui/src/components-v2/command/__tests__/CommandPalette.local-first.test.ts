import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { ref } from 'vue'
import { createI18n, type I18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type RouteRecordRaw, type Router } from 'vue-router'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S15-U4-1-T：⌘K 本地动作先出（契约 §13 S15-B4/U4-1；S13 诚实边界 4 收口）。
 *
 * 现状（被本票修掉）：cmd-loading 在 v-if/v-else-if 链首，服务端搜索未决期间整段
 * listbox 被它短路——页面/动作静态组（computed 层早已随 raw query 即时就绪）也要一起
 * 等服务端 keyword 往返，高负载下肉眼可见「搜索中…」挡住静态项。
 *
 * 目标口径：
 *  - 服务端 search promise 悬停不 resolve 时，静态组（pages / actions）已可见；
 *  - cmd-loading 只标服务端段（可与静态组并存）；
 *  - resolve 后合并：route/plugin 命中项追加渲染，且全量条目 id 无重复（去重守卫）。
 * E2E 11 线（cmd-keyword-server-filter）只断言搜索请求带 keyword 与 routes 组命中项，
 * 不涉及 loading 链；S13-Z / S14-U3 既有 vitest 语义（全空态标签过滤 / 瞬时退避）零改动。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  listPlugins: vi.fn(),
  logout: vi.fn(),
  setTheme: vi.fn(),
  setBrand: vi.fn(),
  hasPermission: vi.fn<(code: string) => boolean>(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({ listRoutes: mocks.listRoutes }))
vi.mock('@/api/plugins', () => ({ listPlugins: mocks.listPlugins }))
vi.mock('@/store/auth', () => ({
  useAuthStore: () => ({ logout: mocks.logout, permissions: [], isLogin: true })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

// RED 关键：非常量动态导入（与 CommandPalette.test.ts 同款，避免类型层耦合）
const PALETTE_PATH = '@/components-v2/command/CommandPalette.vue'
// eslint-disable-next-line @typescript-eslint/no-explicit-any
const CommandPalette: any = (await import(PALETTE_PATH)).default

function makeRoute(id: string, routeName: string, routePath: string) {
  return {
    id,
    route_name: routeName,
    route_type: 'BACKEND',
    path: routePath,
    upstream_url: 'http://10.0.0.11:9001',
    status: 'PUBLISHED',
    sort_order: 0,
    config_version: '1',
    created_at: 0,
    updated_at: 0,
    plugins: [],
    children: []
  }
}
/** query='user' 的服务端命中夹具：route_name 与 plugin_name 都含 'user' */
const ROUTES = [makeRoute('r1', 'user_service', '/api/user/**')]
const PLUGIN_PAGE = {
  records: [{ id: 'p1', plugin_id: 'user-auth', plugin_name: 'user_auth', plugin_type: 'BUILTIN', plugin_phase: 'PRE', scope: 'GLOBAL', status: 'ENABLED', sort_order: 0, config: '{}' }],
  total: 1, size: 20, current: 1, pages: 1
}

// —— 路由表桩：静态页组契约域（V2Users 命中 'user' 的本地页；同 CommandPalette.test.ts 域）——
const stub = { template: '<div />' }
function makeRouter(): Router {
  const rows: RouteRecordRaw[] = [
    { path: '/v2/overview', name: 'V2Overview', component: stub, meta: { permission: 'monitor:read' } },
    { path: '/v2/routes', name: 'V2Routes', component: stub, meta: { permission: 'route:read' } },
    { path: '/v2/users', name: 'V2Users', component: stub, meta: { permission: 'system:user' } },
    { path: '/login', name: 'Login', component: stub }
  ]
  return createRouter({ history: createMemoryHistory(), routes: rows })
}

const i18nBase = { legacy: false as const, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } }
function makeI18n(): I18n<typeof i18nBase['messages'], Record<string, unknown>, Record<string, unknown>, string, false> {
  return createI18n(i18nBase)
}

const themeContext = { brand: ref('ldx2'), theme: ref<'light' | 'dark'>('light'), setBrand: mocks.setBrand, setTheme: mocks.setTheme }

const wrappers: VueWrapper<any>[] = []

async function factory() {
  const router = makeRouter()
  await router.push('/v2/monitor')
  await router.isReady()
  const wrapper = mount(CommandPalette, {
    props: { open: true },
    global: { plugins: [ElementPlus, makeI18n(), router], provide: { 'fc-theme': themeContext } }
  }) as VueWrapper<any>
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.hasPermission.mockImplementation(() => true)
})

afterEach(() => {
  for (const w of wrappers) w.unmount()
  wrappers.length = 0
  mocks.listRoutes.mockReset()
  mocks.listPlugins.mockReset()
  vi.useRealTimers()
})

describe('CommandPalette — 本地动作先出（S15-U4-1）', () => {
  it('服务端 search promise 悬停不 resolve 时，pages 静态组已渲染、cmd-loading 与静态组并存', async () => {
    vi.useFakeTimers()
    // 恒悬停的 search promise（永不 resolve）：只验证未决期静态组不被挡，无需拿到 resolver
    mocks.listRoutes.mockImplementation(() => new Promise(() => {}))
    mocks.listPlugins.mockImplementation(() => new Promise(() => {}))

    const { wrapper } = await factory()
    await tid(wrapper, 'cmd-input').setValue('user')
    await flushPromises()
    vi.advanceTimersByTime(200)
    await flushPromises()

    // 服务端段未决：cmd-loading 在（只标服务端段），但不得再挡住静态组
    expect(tid(wrapper, 'cmd-loading').exists(), '服务端段未决时 cmd-loading 仍在').toBe(true)
    expect(tid(wrapper, 'cmd-group-pages').exists(), 'pages 静态组不被 loading 短路').toBe(true)
    expect(tid(wrapper, 'cmd-item-page-V2Users').exists(), '本地页命中项即时可见').toBe(true)
    expect(tid(wrapper, 'cmd-empty').exists(), '有静态命中时不得进空态').toBe(false)
  })

  it('resolve 后合并：route/plugin 命中项追加渲染、静态项仍在，全量条目 id 无重复（去重守卫）', async () => {
    vi.useFakeTimers()
    let resolveRoutes!: (v: unknown) => void
    let resolvePlugins!: (v: unknown) => void
    mocks.listRoutes.mockImplementation(() => new Promise((resolve) => { resolveRoutes = resolve }))
    mocks.listPlugins.mockImplementation(() => new Promise((resolve) => { resolvePlugins = resolve }))

    const { wrapper } = await factory()
    await tid(wrapper, 'cmd-input').setValue('user')
    await flushPromises()
    vi.advanceTimersByTime(200)
    await flushPromises()

    resolveRoutes(ROUTES)
    resolvePlugins(PLUGIN_PAGE)
    await flushPromises()

    expect(tid(wrapper, 'cmd-loading').exists(), '服务端段返回后 loading 退场').toBe(false)
    expect(tid(wrapper, 'cmd-item-page-V2Users').exists(), '静态项仍在（合并不清场）').toBe(true)
    expect(tid(wrapper, 'cmd-item-route-r1').exists(), '服务端路由命中项合并渲染').toBe(true)
    expect(tid(wrapper, 'cmd-item-plugin-p1').exists(), '服务端插件命中项合并渲染').toBe(true)
    const ids = wrapper.findAll('[role="option"]').map((o) => o.attributes('data-testid'))
    expect(ids.length, '合并后应有 page+route+plugin 三类条目').toBeGreaterThanOrEqual(3)
    expect(new Set(ids).size, '全量条目 id 不得重复').toBe(ids.length)
  })
})
