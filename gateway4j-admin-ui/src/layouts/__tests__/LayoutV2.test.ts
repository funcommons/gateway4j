/**
 * S1-T：LayoutV2 骨架测试（契约 §2「LayoutV2 骨架」+ §1 侧栏切换入口）。
 * 断言的 i18n key（C-agent 必须在 zh-CN/en-US 同时添加，铁律 6）：
 *   分组（顺序 = 原型 01 侧栏）：v2.nav.group.overview / routes / plugins / observability / system
 *   S1 静态导航叶子：v2.nav.overview→/v2/overview  v2.nav.routes→/v2/routes
 *                    v2.nav.pluginChain→/v2/plugins/chain  v2.nav.monitor→/v2/monitor  v2.nav.debug→/v2/debug
 *   （P4f C2：侧栏底部「返回旧版」入口已随旧树摘除，v2.layout.backToLegacy 同步删除）
 * 约定：active 态走 route.name（§2），active 类名认 el-menu 的 is-active 或自定义 active；
 * 本文件 mount 时局部注册 ElementPlus（导航是 el-menu 子树，不注册不渲染；不影响其他 app 用例）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { h } from 'vue'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import LayoutV2 from '@/layouts/LayoutV2.vue'
import { FcThemeProvider } from '@/components'

// LayoutV2 可能按 MainLayout 同款做法用 meta.permission 过滤侧栏可见性 —— 给满权限账号。
// P4d-1：权限集改可变（navAuth 先例 = router/v2.routing.test.ts P4a-1 追加段），system:user
// 按用例动态注入/还原 —— system 组「零可见条目 ↔ systemEmpty 占位」互斥断言需要。
const navAuth = vi.hoisted(() => {
  const logoutCalls: number[] = []
  return {
    permissions: ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read'] as string[],
    /**
     * P4e-0：登出调用记录。mock 的 logout 复刻真 store（src/store/auth.ts logout()）
     * 的可观测副作用 —— setToken(null)=清 gw4j_token、removeRefreshToken()=清 gw4j_refresh；
     * 状态复位（token/user/permissions）对 Layout 断言不可见，mock 不复刻。
     */
    logoutCalls,
    logout() {
      logoutCalls.push(logoutCalls.length)
      try {
        localStorage.removeItem('gw4j_token')
        localStorage.removeItem('gw4j_refresh')
      } catch { /* 非浏览器环境静默 */ }
    }
  }
})
vi.mock('@/store/auth', () => ({
  useAuthStore: () => ({
    permissions: navAuth.permissions.map((c: string) => ({ permission_code: c })),
    logout: navAuth.logout
  })
}))

/** 按点路径取 locale 值（key 不存在返回 undefined） */
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}

/** 契约 §2 + §1：分组与叶子（顺序即断言顺序） */
const GROUP_KEYS = ['v2.nav.group.overview', 'v2.nav.group.routes', 'v2.nav.group.plugins', 'v2.nav.group.observability', 'v2.nav.group.system']
const LEAVES = [
  { key: 'v2.nav.overview', path: '/v2/overview', name: 'V2Overview' },
  { key: 'v2.nav.routes', path: '/v2/routes', name: 'V2Routes' },
  { key: 'v2.nav.pluginChain', path: '/v2/plugins/chain', name: 'V2PluginChain' },
  { key: 'v2.nav.monitor', path: '/v2/monitor', name: 'V2Monitor' },
  { key: 'v2.nav.debug', path: '/v2/debug', name: 'V2Debug' }
]
const ALL_KEYS = [...GROUP_KEYS, ...LEAVES.map((l) => l.key)]

const i18n = createI18n({
  legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US',
  messages: { 'zh-CN': zhCN, 'en-US': enUS }
})

const stub = { template: '<div />' }

function makeRouter(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/v2',
        component: LayoutV2,
        children: [...LEAVES.map((l) => ({ path: l.path.slice(4), name: l.name, component: stub }))]
      },
      { path: '/routes', name: 'Routes', component: stub }
    ]
  })
}

async function factory(initialPath = '/v2/overview') {
  const router = makeRouter()
  await router.push(initialPath)
  await router.isReady()
  const wrapper = mount(LayoutV2, { global: { plugins: [ElementPlus, i18n, router] } })
  await flushPromises()
  return { wrapper: wrapper as VueWrapper<any>, router }
}

/** 按显示文本找导航节点（el-menu 叶子 / 自定义导航锚点都覆盖） */
function findNavItem(wrapper: VueWrapper<any>, label: string) {
  return wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
}

/** active 类名：el-menu 的 is-active 或自定义 active（约定见文件头） */
function isActive(node: { classes(): string[] }) {
  return node.classes().some((c) => c === 'is-active' || c === 'active')
}

beforeEach(() => {
  setActivePinia(createPinia())
})

describe('LayoutV2 — i18n 双语 key 存在（契约 §0 铁律 6）', () => {
  it.each(ALL_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('LayoutV2 — 侧栏分组（契约 §2）', () => {
  it('渲染 5 个分组，顺序为 总览→路由→插件→可观测→系统（原型 01 侧栏）', async () => {
    const { wrapper } = await factory()
    const text = wrapper.text()
    const labels = GROUP_KEYS.map((k) => String(dig(zhCN, k)))
    let prev = -1
    for (const label of labels) {
      const at = text.indexOf(label)
      expect(at, `分组「${label}」(${GROUP_KEYS[labels.indexOf(label)]}) 未按顺序渲染`).toBeGreaterThan(prev)
      prev = at
    }
  })

  it.each(LEAVES)('导航叶子 $name 存在，点击后跳转 $path', async ({ key, path, name }) => {
    const { wrapper, router } = await factory()
    const label = String(dig(zhCN, key))
    const leaf = findNavItem(wrapper, label)
    expect(leaf, `找不到文案为「${label}」(${key}) 的导航项`).toBeDefined()
    await leaf!.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe(path)
    expect(router.currentRoute.value.name).toBe(name)
  })
})

describe('LayoutV2 — 侧栏 active 态（契约 §2：走 route.name）', () => {
  it('路由 name 变化时 active 类跟随（/v2/overview → /v2/routes）', async () => {
    const { wrapper, router } = await factory('/v2/overview')
    const overview = findNavItem(wrapper, String(dig(zhCN, 'v2.nav.overview')))
    expect(overview).toBeDefined()
    expect(isActive(overview!), '初始路由 /v2/overview 的导航项未高亮').toBe(true)
    await router.push('/v2/routes')
    await flushPromises()
    expect(isActive(findNavItem(wrapper, String(dig(zhCN, 'v2.nav.routes')))!)).toBe(true)
    expect(isActive(findNavItem(wrapper, String(dig(zhCN, 'v2.nav.overview')))!)).toBe(false)
  })

  it('active 态由 route.name 推导（源码契约，参照 MainLayout.sidebar-active.test.ts）', () => {
    // 用 $route.path 直推会在 /v2/routes/:id/detail 等嵌套页失配；契约要求按 name 归位
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    expect(source).toMatch(/route\.name|activePath|SIDEBAR_ROUTE_MAP|currentRoute/)
  })
})

// ═══════════ S11b-T 追加：调试台入口裁决（契约 §4 S11 行 S11b）═══════════
// 入口接线 S1 已落（上方 LEAVES 含 v2.nav.debug→/v2/debug，it.each 已断言点击跳转）：
// S11b 不新增入口、不动 NAV_GROUPS —— 页面实现原地替换 @/views-v2/debug/Debug.vue 占位
// （页面契约见 src/views-v2/debug/__tests__/DebugConsole.test.ts 头注「入口接线裁决」；
//   路由 meta/component 契约见 src/router/v2.routing.test.ts S11b 追加段）。
// 「该分组将在后续步骤开放」（v2.nav.systemEmpty）与调试台入口无关：它只挂在【零可见条目】
// 的分组（现为 system 组），随 system 组首个条目实装才退场 —— S11b 不动它，用例钉住边界。
describe('S11b 追加 — 调试台入口归组与占位文案边界', () => {
  it('「调试台」叶子归可观测分组，排监控大盘之后（IA 契约钉住，S11b 不改侧栏）', async () => {
    const { wrapper } = await factory()
    const text = wrapper.text()
    const monitorAt = text.indexOf(String(dig(zhCN, 'v2.nav.monitor')))
    const debugAt = text.indexOf(String(dig(zhCN, 'v2.nav.debug')))
    expect(debugAt, '调试台入口未渲染').toBeGreaterThan(-1)
    expect(debugAt, '调试台入口应排在监控大盘之后（可观测组内）').toBeGreaterThan(monitorAt)
  })

  it('v2.nav.systemEmpty 占位只属于零可见条目的分组：含调试台的 observability 组不渲染该文案', async () => {
    // P4d-2/P4d-3 更新前提：system 组已挂 V2Roles（user:read）与 V2Settings（system:read）
    // 叶子且两权限码都在种子集——动态摘除使 system 组归零可见（占位边界语义不变）
    navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'user:read' && c !== 'system:read')
    try {
      const { wrapper } = await factory()
      const emptyText = String(dig(zhCN, 'v2.nav.systemEmpty'))
      const side = wrapper.find('#v2-side')
      expect(side.exists()).toBe(true)
      // system 组零可见 → 占位文案全侧栏仍存在（observability 组有可见条目 → 不渲染该文案）
      expect(side.text()).toContain(emptyText)
      const groups = side.findAll('.v2-nav-group')
      const obs = groups.find((g) => g.text().includes(String(dig(zhCN, 'v2.nav.debug'))))
      expect(obs, '未找到含调试台条目的分组').toBeDefined()
      expect(obs!.text()).not.toContain(emptyText)
    } finally {
      navAuth.permissions = ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read']
    }
  })
})

// ═══════════ P4d-1-T 追加：系统组「用户管理」首叶子（契约 §4.5 P4d，L78）═══════════
// 契约：docs/ui-v2/实施契约.md §4.5 P4d（2026-11-09）。LayoutV2 system 组挂第一叶子
// = 本步交付（NAV_GROUPS system items [] → 1 项）。先红是预期：v2.nav.users key 与
// NAV_GROUPS system 组条目均未落（C 步实现）；无权限边界用例落成即绿、C 后仍绿（钉边界）。
// 交互写法沿上方 S11b 段与 router/v2.routing.test.ts P4a-2 追加段；auth mock 复用上方
// 可变 navAuth（system:user 动态注入，finally 还原）。页面本体契约见
// src/views-v2/system/__tests__/Users.test.ts。
function makeNavRouterP4d1(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2', component: LayoutV2, children: [
        { path: 'overview', name: 'V2Overview', component: stub },
        { path: 'users', name: 'V2Users', component: stub }
      ] },
      { path: '/routes', name: 'Routes', component: stub }
    ]
  })
}

async function mountNavP4d1() {
  const navRouter = makeNavRouterP4d1()
  await navRouter.push('/v2/overview')
  await navRouter.isReady()
  const wrapper = mount(LayoutV2, { global: { plugins: [ElementPlus, i18n, navRouter] } })
  await flushPromises()
  return { wrapper, navRouter }
}

describe('P4d-1 追加 — 系统组「用户管理」首叶子（systemEmpty 占位退场）', () => {
  it('v2.nav.users 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.nav.users'), 'zh-CN 缺少 v2.nav.users').toBeDefined()
    expect(dig(enUS, 'v2.nav.users'), 'en-US 缺少 v2.nav.users').toBeDefined()
  })

  it('NAV_GROUPS system 组 items 源码契约：首叶子 V2Users / /v2/users / v2.nav.users / 兜底 system:user（P4d-1-C 落行）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const at = source.indexOf("key: 'system'")
    expect(at, '未找到 NAV_GROUPS system 组').toBeGreaterThan(-1)
    const block = source.slice(at, at + 480)
    expect(block).toContain("name: 'V2Users'")
    expect(block).toContain("path: '/v2/users'")
    expect(block).toContain("labelKey: 'v2.nav.users'")
    expect(block).toContain("permission: 'system:user'")
  })

  it('有 system:user 权限 → system 组可见且渲染用户管理叶子（点击跳 /v2/users，name=V2Users），侧栏不再渲染 systemEmpty 占位（S11b 占位随首叶子退场）', async () => {
    navAuth.permissions.push('system:user')
    try {
      const { wrapper, navRouter } = await mountNavP4d1()
      const label = String(dig(zhCN, 'v2.nav.users'))
      const side = wrapper.find('#v2-side')
      expect(side.exists()).toBe(true)
      const groups = side.findAll('.v2-nav-group')
      const sys = groups.find((g) => g.text().includes(String(dig(zhCN, 'v2.nav.group.system'))))
      expect(sys, '未找到系统分组').toBeDefined()
      expect(sys!.text()).toContain(label)
      expect(side.text(), 'system 组有可见条目后 systemEmpty 占位必须退场')
        .not.toContain(String(dig(zhCN, 'v2.nav.systemEmpty')))
      const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
      expect(leaf, `找不到文案为「${label}」(v2.nav.users) 的导航项`).toBeDefined()
      await leaf!.trigger('click')
      await flushPromises()
      expect(navRouter.currentRoute.value.path).toBe('/v2/users')
      expect(navRouter.currentRoute.value.name).toBe('V2Users')
    } finally {
      navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'system:user')
    }
  })

  it('无 system:user / user:read / system:read 权限 → 三叶子均被 canAccess 隐藏且 systemEmpty 占位仍在（零可见条目边界钉住，沿 S11b 写法）', async () => {
    expect(navAuth.permissions.some((c: string) => c === 'system:user'), '前置：默认权限集不含 system:user').toBe(false)
    // P4d-2 更新前提：system 组还挂 V2Roles（user:read 在种子集）——归零可见需一并摘除
    // P4d-3 更新前提：system 组再挂 V2Settings（system:read 在种子集）——归零可见需一并摘除
    navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'user:read' && c !== 'system:read')
    try {
      const { wrapper } = await mountNavP4d1()
      const label = String(dig(zhCN, 'v2.nav.users'))
      const side = wrapper.find('#v2-side')
      const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
      expect(leaf, '无 system:user 权限时用户管理叶子不应渲染').toBeUndefined()
      const rolesLeaf = wrapper
        .findAll('.el-menu-item, [role="menuitem"], a')
        .find((n) => n.text().includes(String(dig(zhCN, 'v2.nav.roles'))))
      expect(rolesLeaf, '无 user:read 权限时角色权限叶子不应渲染').toBeUndefined()
      const settingsLeaf = wrapper
        .findAll('.el-menu-item, [role="menuitem"], a')
        .find((n) => n.text().includes(String(dig(zhCN, 'v2.nav.settings'))))
      expect(settingsLeaf, '无 system:read 权限时系统设置叶子不应渲染').toBeUndefined()
      expect(side.text()).toContain(String(dig(zhCN, 'v2.nav.systemEmpty')))
    } finally {
      navAuth.permissions = ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read']
    }
  })
})

// ═══════════ P4d-2-T 追加：系统组「角色权限」第二叶子（契约 §4.5 P4d 行，~L78）═══════════
// 契约：docs/ui-v2/实施契约.md §4.5 P4d（2026-11-09）。LayoutV2 system 组挂第二叶子
// = 本步交付（system items 1 项 → 2 项）。先红是预期：v2.nav.roles key 与 NAV_GROUPS
// system 组 V2Roles 条目均未落（C 步实现）。permission=user:read 在默认权限集内
// （见上方 navAuth 种子），正/负向用例均走动态改集 + finally 还原（P4d-1 先例反向）。
// fs 断言窗口取 at+900 容纳两叶子（P4d-1 段 at+480 只看首叶子，互不误伤）。
// 页面本体契约见 src/views-v2/system/__tests__/Roles.test.ts；路由行断言见
// src/router/v2.routing.test.ts P4d-2 追加段。
function makeNavRouterP4d2(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2', component: LayoutV2, children: [
        { path: 'overview', name: 'V2Overview', component: stub },
        { path: 'users', name: 'V2Users', component: stub },
        { path: 'roles', name: 'V2Roles', component: stub }
      ] },
      { path: '/routes', name: 'Routes', component: stub }
    ]
  })
}

async function mountNavP4d2() {
  const navRouter = makeNavRouterP4d2()
  await navRouter.push('/v2/overview')
  await navRouter.isReady()
  const wrapper = mount(LayoutV2, { global: { plugins: [ElementPlus, i18n, navRouter] } })
  await flushPromises()
  return { wrapper, navRouter }
}

describe('P4d-2 追加 — 系统组「角色权限」第二叶子', () => {
  it('v2.nav.roles 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.nav.roles'), 'zh-CN 缺少 v2.nav.roles').toBeDefined()
    expect(dig(enUS, 'v2.nav.roles'), 'en-US 缺少 v2.nav.roles').toBeDefined()
  })

  it('NAV_GROUPS system 组 items 源码契约：第二叶子 V2Roles / /v2/roles / v2.nav.roles / user:read（P4d-2-C 落行）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const at = source.indexOf("key: 'system'")
    expect(at, '未找到 NAV_GROUPS system 组').toBeGreaterThan(-1)
    const block = source.slice(at, at + 900)
    expect(block).toContain("name: 'V2Roles'")
    expect(block).toContain("path: '/v2/roles'")
    expect(block).toContain("labelKey: 'v2.nav.roles'")
    expect(block).toContain("permission: 'user:read'")
  })

  it('默认权限集含 user:read → system 组渲染角色权限叶子（点击跳 /v2/roles，name=V2Roles）', async () => {
    expect(navAuth.permissions.some((c: string) => c === 'user:read'), '前置：默认权限集含 user:read').toBe(true)
    const { wrapper, navRouter } = await mountNavP4d2()
    const label = String(dig(zhCN, 'v2.nav.roles'))
    const side = wrapper.find('#v2-side')
    expect(side.exists()).toBe(true)
    const groups = side.findAll('.v2-nav-group')
    const sys = groups.find((g) => g.text().includes(String(dig(zhCN, 'v2.nav.group.system'))))
    expect(sys, '未找到系统分组').toBeDefined()
    expect(sys!.text()).toContain(label)
    const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
    expect(leaf, `找不到文案为「${label}」(v2.nav.roles) 的导航项`).toBeDefined()
    await leaf!.trigger('click')
    await flushPromises()
    expect(navRouter.currentRoute.value.path).toBe('/v2/roles')
    expect(navRouter.currentRoute.value.name).toBe('V2Roles')
  })

  it('无 user:read 权限 → 角色权限叶子被 canAccess 隐藏（动态摘除 + finally 还原，P4d-1 先例反向）', async () => {
    navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'user:read')
    try {
      const { wrapper } = await mountNavP4d2()
      const label = String(dig(zhCN, 'v2.nav.roles'))
      const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
      expect(leaf, '无 user:read 权限时角色权限叶子不应渲染').toBeUndefined()
    } finally {
      navAuth.permissions = ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read']
    }
  })
})

// ═══════════ P4d-3-T 追加：系统组「系统设置」第三叶子（契约 §4.5 P4d 行 P4d-3 段）═══════════
// 契约：docs/ui-v2/实施契约.md §4.5 P4d（2026-11-09）。LayoutV2 system 组挂第三叶子
// = 本步交付（system items 2 项 → 3 项，系统组自此三叶齐——P4d 三步收官）。
// 先红是预期：v2.nav.settings key 与 NAV_GROUPS system 组 V2Settings 条目均未落（C 步实现）。
// permission=system:read 在默认权限集内（见上方 navAuth 种子），正/负向用例均走
// 动态改集 + finally 还原（P4d-1/P4d-2 先例）。fs 断言窗口取 at+1100 容纳三叶子
// （P4d-2 段 at+900 只看到第二叶子，互不误伤）。页面本体契约见
// src/views-v2/system/__tests__/Settings.test.ts；路由行断言见
// src/router/v2.routing.test.ts P4d-3 追加段。
function makeNavRouterP4d3(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2', component: LayoutV2, children: [
        { path: 'overview', name: 'V2Overview', component: stub },
        { path: 'users', name: 'V2Users', component: stub },
        { path: 'roles', name: 'V2Roles', component: stub },
        { path: 'settings', name: 'V2Settings', component: stub }
      ] },
      { path: '/routes', name: 'Routes', component: stub }
    ]
  })
}

async function mountNavP4d3() {
  const navRouter = makeNavRouterP4d3()
  await navRouter.push('/v2/overview')
  await navRouter.isReady()
  const wrapper = mount(LayoutV2, { global: { plugins: [ElementPlus, i18n, navRouter] } })
  await flushPromises()
  return { wrapper, navRouter }
}

describe('P4d-3 追加 — 系统组「系统设置」第三叶子', () => {
  it('v2.nav.settings 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.nav.settings'), 'zh-CN 缺少 v2.nav.settings').toBeDefined()
    expect(dig(enUS, 'v2.nav.settings'), 'en-US 缺少 v2.nav.settings').toBeDefined()
  })

  it('NAV_GROUPS system 组 items 源码契约：第三叶子 V2Settings / /v2/settings / v2.nav.settings / system:read（P4d-3-C 落行）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const at = source.indexOf("key: 'system'")
    expect(at, '未找到 NAV_GROUPS system 组').toBeGreaterThan(-1)
    const block = source.slice(at, at + 1100)
    expect(block).toContain("name: 'V2Settings'")
    expect(block).toContain("path: '/v2/settings'")
    expect(block).toContain("labelKey: 'v2.nav.settings'")
    expect(block).toContain("permission: 'system:read'")
  })

  it('默认权限集含 system:read → system 组渲染系统设置叶子（点击跳 /v2/settings，name=V2Settings）', async () => {
    expect(navAuth.permissions.some((c: string) => c === 'system:read'), '前置：默认权限集含 system:read').toBe(true)
    const { wrapper, navRouter } = await mountNavP4d3()
    const label = String(dig(zhCN, 'v2.nav.settings'))
    const side = wrapper.find('#v2-side')
    expect(side.exists()).toBe(true)
    const groups = side.findAll('.v2-nav-group')
    const sys = groups.find((g) => g.text().includes(String(dig(zhCN, 'v2.nav.group.system'))))
    expect(sys, '未找到系统分组').toBeDefined()
    expect(sys!.text()).toContain(label)
    const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
    expect(leaf, `找不到文案为「${label}」(v2.nav.settings) 的导航项`).toBeDefined()
    await leaf!.trigger('click')
    await flushPromises()
    expect(navRouter.currentRoute.value.path).toBe('/v2/settings')
    expect(navRouter.currentRoute.value.name).toBe('V2Settings')
  })

  it('无 system:read 权限 → 系统设置叶子被 canAccess 隐藏（动态摘除 + finally 还原，P4d-2 先例反向）', async () => {
    navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'system:read')
    try {
      const { wrapper } = await mountNavP4d3()
      const label = String(dig(zhCN, 'v2.nav.settings'))
      const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
      expect(leaf, '无 system:read 权限时系统设置叶子不应渲染').toBeUndefined()
    } finally {
      navAuth.permissions = ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read']
    }
  })
})

// ═══════════ S26-F2-T 追加：路由组「路由拓扑」第二叶子 ═══════════
// 票面 S26-F2（2026-12-10）。裁决：排「路由列表」之后、「新建路由」之前（路由组中间叶子 ——
// 拓扑是路由的只读视图、跟随列表；创建入口保持第二批次）。先红是预期：v2.nav.routeTopology
// key 与 NAV_GROUPS routes 组 V2RouteTopology 条目均未落（C 步实现）。permission=route:read
// 在默认权限集内（navAuth 种子），正/负向用例走动态改集 + finally 还原（P4d 先例）。
// 路由行断言见 src/router/v2.routing.test.ts S26-F2 追加段；⌘K 叶子断言见
// src/components-v2/command/__tests__/CommandPalette.test.ts S26-F2 追加段。
function makeNavRouterS26f2(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2', component: LayoutV2, children: [
        { path: 'overview', name: 'V2Overview', component: stub },
        { path: 'routes', name: 'V2Routes', component: stub },
        { path: 'routes/topology', name: 'V2RouteTopology', component: stub },
        { path: 'routes/new', name: 'V2RouteScg', component: stub },
        { path: 'import-export', name: 'V2ImportExport', component: stub }
      ] },
      { path: '/routes', name: 'Routes', component: stub }
    ]
  })
}

async function mountNavS26f2() {
  const navRouter = makeNavRouterS26f2()
  await navRouter.push('/v2/overview')
  await navRouter.isReady()
  const wrapper = mount(LayoutV2, { global: { plugins: [ElementPlus, i18n, navRouter] } })
  await flushPromises()
  return { wrapper, navRouter }
}

describe('S26-F2 追加 — 路由组「路由拓扑」第二叶子', () => {
  it('v2.nav.routeTopology 在 zh-CN 与 en-US 都存在（铁律 6）', () => {
    expect(dig(zhCN, 'v2.nav.routeTopology'), 'zh-CN 缺少 v2.nav.routeTopology').toBeDefined()
    expect(dig(enUS, 'v2.nav.routeTopology'), 'en-US 缺少 v2.nav.routeTopology').toBeDefined()
  })

  it('NAV_GROUPS routes 组 items 源码契约：第二叶子 V2RouteTopology / /v2/routes/topology / v2.nav.routeTopology / 兜底 route:read（S26-F2-C 落行）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const at = source.indexOf("key: 'routes'")
    expect(at, '未找到 NAV_GROUPS routes 组').toBeGreaterThan(-1)
    const block = source.slice(at, at + 900)
    expect(block).toContain("name: 'V2RouteTopology'")
    expect(block).toContain("path: '/v2/routes/topology'")
    expect(block).toContain("labelKey: 'v2.nav.routeTopology'")
    expect(block).toContain("permission: 'route:read'")
  })

  it('默认权限集含 route:read → 路由组渲染路由拓扑叶子（排路由列表之后、新建路由之前），点击跳 /v2/routes/topology 且 name=V2RouteTopology', async () => {
    expect(navAuth.permissions.some((c: string) => c === 'route:read'), '前置：默认权限集含 route:read').toBe(true)
    const { wrapper, navRouter } = await mountNavS26f2()
    const label = String(dig(zhCN, 'v2.nav.routeTopology'))
    const side = wrapper.find('#v2-side')
    expect(side.exists()).toBe(true)
    const groups = side.findAll('.v2-nav-group')
    const routesGroup = groups.find((g) => g.text().includes(String(dig(zhCN, 'v2.nav.group.routes'))))
    expect(routesGroup, '未找到路由分组').toBeDefined()
    const listAt = routesGroup!.text().indexOf(String(dig(zhCN, 'v2.nav.routes')))
    const topoAt = routesGroup!.text().indexOf(label)
    const createAt = routesGroup!.text().indexOf(String(dig(zhCN, 'v2.nav.routeScg')))
    expect(topoAt, '路由拓扑叶子未渲染').toBeGreaterThan(-1)
    expect(topoAt, '路由拓扑应排路由列表之后').toBeGreaterThan(listAt)
    expect(topoAt, '路由拓扑应排新建路由之前（路由组第二叶子）').toBeLessThan(createAt)
    const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
    expect(leaf, `找不到文案为「${label}」(v2.nav.routeTopology) 的导航项`).toBeDefined()
    await leaf!.trigger('click')
    await flushPromises()
    expect(navRouter.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(navRouter.currentRoute.value.name).toBe('V2RouteTopology')
  })

  it('无 route:read 权限 → 路由拓扑叶子被 canAccess 隐藏（动态摘除 + finally 还原，P4d 先例反向）', async () => {
    navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'route:read')
    try {
      const { wrapper } = await mountNavS26f2()
      const label = String(dig(zhCN, 'v2.nav.routeTopology'))
      const leaf = wrapper.findAll('.el-menu-item, [role="menuitem"], a').find((n) => n.text().includes(label))
      expect(leaf, '无 route:read 权限时路由拓扑叶子不应渲染').toBeUndefined()
    } finally {
      navAuth.permissions = ['monitor:read', 'route:read', 'route:edit', 'plugin:read', 'user:read', 'system:read']
    }
  })
})

// ═══════════ P4e-0-T 追加：顶栏三入口（登出/主题/语言）（契约 §4.5 P4e 行）═══════════
// 契约：docs/ui-v2/实施契约.md §4.5 P4e（2026-11-09）。产品级缺口：LayoutV2 顶栏只有
// 通知铃/头像占位，真实用户在 v2 无法登出、切主题、切语言 —— 本步补三入口。
// 侦察结论（语义随迁旧树 src/layouts/MainLayout.vue，不改旧树）：
// ① 登出 = auth store logout()（清 gw4j_token/gw4j_refresh + 复位状态；旧树无后端登出 API）
//    + router.push('/login')（MainLayout onLogout: auth.logout(); await router.push('/login')）。
//    mock 侧 navAuth.logout 复刻清 token 副作用（见文件顶部 hoisted 注释）。
// ② 主题 = FcThemeSwitcher（SDK，popover 变体）挂在 App.vue 的 FcThemeProvider 之下：
//    点触发钮开面板 → 点色板 → inject('fc-theme').setTheme → documentElement classList
//    'dark' 翻转 + localStorage['fc-theme-provider'] 持久化（FcThemeProvider applyToRoot）。
//    主题用例用 FcThemeProvider 包裹 LayoutV2 复刻 App.vue 结构；popover 弹层懒渲染进
//    body（已实测可达），色板断言走 document.body 查询。
// ③ 语言 = vue-i18n locale 翻转 + localStorage['gw4j_lang'] 持久化（src/i18n.ts 启动读 +
//    旧树 Settings.vue 先例；旧树无顶栏语言切换组件，v2 顶栏自建轻量切换钮）。
// testid 裁决：v2-logout / v2-theme-switch / v2-lang-switch。
// i18n key 裁决：v2.topbar.logout / v2.topbar.lang（主题切换器用 FcThemeSwitcher 内置
// 双语文案，无需 v2 key —— 精简不冗余）。
// 先红是预期：三 testid、两 key、登出/语言接线均未落（C 步实现）。语言用例改共享 i18n
// 实例 locale，finally 必须还原 zh-CN，否则污染同文件按 zh 文案断言的既有用例。
function makeNavRouterP4e0(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2', component: LayoutV2, children: [
        { path: 'overview', name: 'V2Overview', component: stub }
      ] },
      { path: '/routes', name: 'Routes', component: stub },
      { path: '/login', name: 'Login', component: stub }
    ]
  })
}

/** P4e-0 存储清底：三入口各自读写的 key 清零，防跨用例串态 */
function cleanP4e0Storage() {
  for (const k of ['gw4j_token', 'gw4j_refresh', 'gw4j_lang', 'fc-theme-provider']) {
    localStorage.removeItem(k)
  }
}

/** 主题用例收尾：FcThemeProvider 把品牌/主题写到 html 上，逐项清防外泄到其他用例 */
function cleanThemeDom() {
  document.documentElement.classList.remove('dark')
  document.documentElement.removeAttribute('data-brand')
  document.documentElement.removeAttribute('data-theme')
}

/** insideThemeProvider：主题用例复刻 App.vue 的 <FcThemeProvider><router-view/></…> 结构 */
async function mountP4e0(opts: { insideThemeProvider?: boolean } = {}) {
  const navRouter = makeNavRouterP4e0()
  await navRouter.push('/v2/overview')
  await navRouter.isReady()
  const global = { plugins: [ElementPlus, i18n, navRouter] }
  const wrapper = opts.insideThemeProvider
    ? mount(FcThemeProvider, { attachTo: document.body, global, slots: { default: () => h(LayoutV2) } })
    : mount(LayoutV2, { global })
  await flushPromises()
  return { wrapper: wrapper as VueWrapper<any>, navRouter }
}

describe('P4e-0 追加 — 顶栏三入口（登出/主题/语言）', () => {
  it.each(['v2.topbar.logout', 'v2.topbar.lang'])('%s 在 zh-CN 与 en-US 都存在（铁律 6）', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('三入口渲染于顶栏（system:user 登录态 mount）：登出钮文案走 v2.topbar.logout，主题/语言切换器各有 testid', async () => {
    navAuth.permissions.push('system:user')
    try {
      cleanP4e0Storage()
      const { wrapper } = await mountP4e0()
      const top = wrapper.find('.v2-top')
      expect(top.exists(), '顶栏 .v2-top 未渲染').toBe(true)
      const logoutBtn = top.find('[data-testid="v2-logout"]')
      expect(logoutBtn.exists(), '顶栏缺登出钮 v2-logout').toBe(true)
      expect(logoutBtn.text(), '登出钮文案应来自 v2.topbar.logout').toContain(String(dig(zhCN, 'v2.topbar.logout')))
      expect(top.find('[data-testid="v2-theme-switch"]').exists(), '顶栏缺主题切换器 v2-theme-switch').toBe(true)
      expect(top.find('[data-testid="v2-lang-switch"]').exists(), '顶栏缺语言切换器 v2-lang-switch').toBe(true)
    } finally {
      navAuth.permissions = navAuth.permissions.filter((c: string) => c !== 'system:user')
      cleanP4e0Storage()
    }
  })

  it('源码契约（fs 窗口，P4d-2 at+N 惯例）：三 testid 落在 .v2-top-actions 顶栏动作区', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const at = source.indexOf('class="v2-top-actions"')
    expect(at, '未找到顶栏动作区 .v2-top-actions').toBeGreaterThan(-1)
    const block = source.slice(at, at + 900)
    expect(block).toContain('data-testid="v2-logout"')
    expect(block).toContain('data-testid="v2-theme-switch"')
    expect(block).toContain('data-testid="v2-lang-switch"')
  })

  it('源码契约（fs 接线）：登出走 store.logout + push(/login)，主题挂 FcThemeSwitcher，语言持久化 gw4j_lang', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    expect(source, '主题切换器应挂 SDK FcThemeSwitcher（语义随迁旧树）').toContain('<FcThemeSwitcher')
    expect(source, '登出应调 auth store 的 logout()').toMatch(/\.logout\(\)/)
    expect(source, '登出后应跳 /login（旧树 onLogout 同款）').toMatch(/push\('\/login'\)/)
    expect(source, '语言切换应持久化到 gw4j_lang').toMatch(/setItem\('gw4j_lang'/)
  })
  it('点击登出 → store.logout 调用、gw4j_token/gw4j_refresh 清除、路由跳 /login（旧树 onLogout 语义随迁）', async () => {
    cleanP4e0Storage()
    localStorage.setItem('gw4j_token', 'p4e0-token')
    localStorage.setItem('gw4j_refresh', 'p4e0-refresh')
    try {
      const { wrapper, navRouter } = await mountP4e0()
      const callsBefore = navAuth.logoutCalls.length
      const btn = wrapper.find('[data-testid="v2-logout"]')
      expect(btn.exists(), 'RED 预期：顶栏缺登出钮 v2-logout').toBe(true)
      await btn.trigger('click')
      await flushPromises()
      expect(navAuth.logoutCalls.length, '登出钮点击未调 store.logout').toBe(callsBefore + 1)
      expect(localStorage.getItem('gw4j_token'), '登出后 gw4j_token 未清除').toBeNull()
      expect(localStorage.getItem('gw4j_refresh'), '登出后 gw4j_refresh 未清除').toBeNull()
      expect(navRouter.currentRoute.value.path, '登出后未跳 /login').toBe('/login')
    } finally {
      cleanP4e0Storage()
    }
  })

  it('主题切换：点触发钮开面板（面板含色板项）→ 点「深色」→ html.dark 翻转 + fc-theme-provider 持久化', async () => {
    cleanP4e0Storage()
    cleanThemeDom()
    let wrapper: VueWrapper<any> | null = null
    try {
      const mounted = await mountP4e0({ insideThemeProvider: true })
      wrapper = mounted.wrapper
      const host = wrapper.find('[data-testid="v2-theme-switch"]')
      expect(host.exists(), 'RED 预期：顶栏缺主题切换器 v2-theme-switch').toBe(true)
      const trigger = host.find('.fc-theme-switcher--trigger button')
      expect(trigger.exists(), 'v2-theme-switch 内缺 FcThemeSwitcher 触发钮').toBe(true)
      await trigger.trigger('click')
      await flushPromises()
      const swatches = Array.from(document.body.querySelectorAll('.fc-ts-swatch'))
      expect(swatches.length, '主题面板未弹出（弹层懒渲染进 body，色板须在 document.body 可见）').toBeGreaterThanOrEqual(2)
      const dark = swatches.find((s) => /深色|Dark/.test(s.textContent ?? ''))
      expect(dark, '主题面板缺「深色」色板').toBeDefined()
      ;(dark as HTMLElement).click()
      await flushPromises()
      expect(document.documentElement.classList.contains('dark'), '点深色后 html.dark 未翻转').toBe(true)
      const persisted = JSON.parse(localStorage.getItem('fc-theme-provider') ?? '{}') as { theme?: string }
      expect(persisted.theme, 'fc-theme-provider 未持久化 dark').toBe('dark')
    } finally {
      wrapper?.unmount()
      cleanP4e0Storage()
      cleanThemeDom()
    }
  })

  it('主题切换（反向）：持久化 dark 起步 → 点「浅色」→ html.dark 退场 + 持久化回 light', async () => {
    localStorage.setItem('fc-theme-provider', JSON.stringify({ v: 1, brand: 'ldx2', theme: 'dark' }))
    cleanThemeDom()
    let wrapper: VueWrapper<any> | null = null
    try {
      const mounted = await mountP4e0({ insideThemeProvider: true })
      wrapper = mounted.wrapper
      expect(document.documentElement.classList.contains('dark'), '前置：持久化 dark 时 Provider 启动即挂 html.dark').toBe(true)
      const trigger = wrapper.find('[data-testid="v2-theme-switch"] .fc-theme-switcher--trigger button')
      expect(trigger.exists(), 'RED 预期：顶栏缺主题切换器触发钮').toBe(true)
      await trigger.trigger('click')
      await flushPromises()
      const light = Array.from(document.body.querySelectorAll('.fc-ts-swatch')).find((s) => /浅色|Light/.test(s.textContent ?? ''))
      expect(light, '主题面板缺「浅色」色板').toBeDefined()
      ;(light as HTMLElement).click()
      await flushPromises()
      expect(document.documentElement.classList.contains('dark'), '点浅色后 html.dark 应退场').toBe(false)
      const persisted = JSON.parse(localStorage.getItem('fc-theme-provider') ?? '{}') as { theme?: string }
      expect(persisted.theme, 'fc-theme-provider 未持久化 light').toBe('light')
    } finally {
      wrapper?.unmount()
      cleanP4e0Storage()
      cleanThemeDom()
    }
  })

  it('语言切换：点击 → locale 翻到 en-US + gw4j_lang 持久化（旧树 Settings.vue 机制随迁）', async () => {
    cleanP4e0Storage()
    try {
      const { wrapper } = await mountP4e0()
      expect(String(i18n.global.locale.value), '前置：初始 locale 为 zh-CN').toBe('zh-CN')
      const btn = wrapper.find('[data-testid="v2-lang-switch"]')
      expect(btn.exists(), 'RED 预期：顶栏缺语言切换器 v2-lang-switch').toBe(true)
      await btn.trigger('click')
      await flushPromises()
      expect(String(i18n.global.locale.value), '点击后 locale 未翻到 en-US').toBe('en-US')
      expect(localStorage.getItem('gw4j_lang'), 'gw4j_lang 未持久化 en-US').toBe('en-US')
    } finally {
      i18n.global.locale.value = 'zh-CN'
      document.documentElement.lang = ''
      cleanP4e0Storage()
    }
  })

  it('语言切换（反向）：en-US 起步再点一次切回 zh-CN，gw4j_lang 跟随（双向 toggle）', async () => {
    cleanP4e0Storage()
    localStorage.setItem('gw4j_lang', 'en-US')
    i18n.global.locale.value = 'en-US'
    try {
      const { wrapper } = await mountP4e0()
      const btn = wrapper.find('[data-testid="v2-lang-switch"]')
      expect(btn.exists(), 'RED 预期：顶栏缺语言切换器 v2-lang-switch').toBe(true)
      await btn.trigger('click')
      await flushPromises()
      expect(String(i18n.global.locale.value), '再次点击后 locale 未切回 zh-CN').toBe('zh-CN')
      expect(localStorage.getItem('gw4j_lang'), 'gw4j_lang 未持久化 zh-CN').toBe('zh-CN')
    } finally {
      i18n.global.locale.value = 'zh-CN'
      document.documentElement.lang = ''
      cleanP4e0Storage()
    }
  })
})

// ═══════════ 375 壳层溢出收口钉（样式层源码契约，Settings.test.ts「375 防溢出源码契约」先例）═══════════
// V 轮 375 实测病灶：.v2-top-actions 内容宽 298px、右缘 x=388（settings/monitor/overview
// 三页 scrollWidth 同值 388，页面内容均在各自横滚容器内）—— 唯一溢出源是壳层顶栏，
// 病根是 P4e 三入口入列后动作区内容超预算。修法 = ≤480 media query 纯收紧（动作区 gap、
// EP 相邻钮 margin、按钮水平 padding、主题切换器外衬 padding、顶栏边距），零入口砍除。
// 本钉防两类回归：① 收紧规则被删/被挪出 ≤480 块；② 有人以「修溢出」为名动
// v2-top-search 的 ≤768 display:none 既有响应式决策（移动端搜索入口缺口已另记 P3）。
describe('375 壳层溢出收口钉 — 顶栏动作区 ≤480 收紧（样式层源码契约）', () => {
  /** 取源码中第一个完整 @media 块（至下一个 @media 或文件尾） */
  function mediaBlock(source: string, header: string): string {
    const at = source.indexOf(header)
    expect(at, `未找到 ${header}`).toBeGreaterThan(-1)
    const next = source.indexOf('@media', at + header.length)
    return next > -1 ? source.slice(at, next) : source.slice(at)
  }

  it('≤480 块存在且五路收紧齐全：动作区 gap、EP 相邻 margin、按钮水平 padding、主题外衬 padding、顶栏边距', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const css = mediaBlock(source, '@media (max-width: 480px)')
    expect(css, '动作区 gap 未收紧到 4px').toMatch(/\.v2-top-actions\s*\{[^}]*gap:\s*4px/)
    expect(css, 'EP 相邻钮 margin-left 未归零（与 gap 叠加 12px 是溢出主因之一）')
      .toMatch(/\.v2-top-actions\s+:deep\(\.el-button\s*\+\s*\.el-button\)\s*\{[^}]*margin-left:\s*0/)
    expect(css, '动作区按钮水平 padding 未收紧到 8px')
      .toMatch(/\.v2-top-actions\s+:deep\(\.el-button\)\s*\{[^}]*padding-right:\s*8px[^}]*padding-left:\s*8px/)
    expect(css, '主题切换器外衬 padding 未收平（FcThemeSwitcher 根基类自带 12px）')
      .toMatch(/\.v2-top-theme\s+:deep\(\.fc-theme-switcher\)\s*\{[^}]*padding:\s*0/)
    expect(css, '顶栏边距未收窄到 12px').toMatch(/\.v2-top\s*\{[^}]*padding:\s*0\s+12px/)
  })

  it('既有响应式决策不被回归：v2-top-search ≤768 display:none 仍在原块（移动端搜索入口缺口另记 P3，不在此票擅动）；三入口模板仍在动作区', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../LayoutV2.vue'), 'utf-8')
    const css = mediaBlock(source, '@media (max-width: 768px)')
    expect(css, 'v2-top-search 的 display:none 决策被挪动/删除').toMatch(/\.v2-top-search\s*\{[^}]*display:\s*none/)
    // 五入口零砍除：三 P4e 入口模板仍在 .v2-top-actions 内（P4e-0 行为用例钉存在性，此处钉「未挪出动作区」）
    const at = source.indexOf('class="v2-top-actions"')
    expect(at, '未找到顶栏动作区 .v2-top-actions').toBeGreaterThan(-1)
    const block = source.slice(at, at + 900)
    expect(block).toContain('data-testid="v2-logout"')
    expect(block).toContain('data-testid="v2-theme-switch"')
    expect(block).toContain('data-testid="v2-lang-switch"')
  })
})
