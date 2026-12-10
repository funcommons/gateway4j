/**
 * S25-F2b T（写测试，先红为预期）：拓扑总览侧栏「路由插件面板」——自包含组件
 * RoutePluginPanel.vue（自己取数、自己发写请求），链页路由段同款语义落进 336px 侧栏。
 * 历史脉络：S14-1 链页路由视图建语义 → S24-U2 位置模型（共享段只读 + 路由段可改 + 同名覆盖）
 * → S25-F2a 抽共用弹窗组件 → S25-F2b 本票把路由段管理搬进拓扑侧栏。
 *
 * ── 组件契约（本文件即契约，C 步按此实现）────────────────────────────────
 * props: { routeId: string; testidPrefix?: string（缺省 'rpp'） }
 * emits: update:routeId(id)（侧栏内切换路由）/ close / changed（任一写成功，父据此重拉拓扑）/
 *        openChain(routeId)
 * 取数：listRoutes()（首拉缓存）+ listGlobalChain() + listBindings(routeId) +
 *       listPlugins({page:1,pageSize:200}) + listBuiltinTypes()；epoch 丢弃过期响应；
 *       失败 → rpp-error + rpp-retry，不白屏。
 * 段隔离（契约 §16.7 目标模型 8）：共享段只读（零写操作；不 import / 调用 placeGlobal /
 * updateGlobalPlacement / removeGlobalPlacement / sortGlobalChain），被本路由覆盖的位置标
 * rpp-overridden-{plugin_id}；路由段可改：启用 / 上下移 / 位置配置 / 解绑 / 添加。
 * 链页同款语义：路由段 sort_order 升序停用【不】沉尾；添加 = ensureDefinitionRow →
 * bindPlugin(routeId,{plugin_id:行主键,binding_config:'{}'})；启用 = enablePlugin(定义行主键)
 * 单向；解绑 = confirm(danger)；位置配置 = updateBinding 后重拉回读生效配置（绑定被并发移出
 * → 弹窗关闭）；上下移 = sortRoutePlugins(routeId, 全量 binding_ids)，失败重拉回滚。
 * 每次写成功：重拉面板数据 + emit changed；写失败：错误条（e.message）。
 * 权限：canEdit('plugin') false → 无任何操作钮与添加入口（只读展示）。
 *
 * ── API mock 面 ──
 * @/api/plugins: listGlobalChain / listPlugins / listBuiltinTypes / enablePlugin /
 *   disablePlugin / sortGlobalChain / placeGlobal / updateGlobalPlacement /
 *   removeGlobalPlacement / createPlugin（useDefinitionRow 依赖，链页同款全 mock 面）
 * @/api/routes: listRoutes / listBindings / bindPlugin / unbindPlugin / updateBinding /
 *   sortRoutePlugins
 *
 * ── testid 全表（前缀缺省 rpp；弹窗内 testid 由共用组件按前缀派生）──────────
 * rpp-panel / rpp-close / rpp-error / rpp-retry / rpp-action-error / rpp-route-name /
 * rpp-route-select / rpp-open-chain
 * rpp-shared（共享段容器）/ rpp-shared-row-{binding_id}（只读行）/ rpp-stage-{binding_id}
 * （阶段徽章，两段同款）/ rpp-overridden-{plugin_id}（被本路由覆盖标记）
 * rpp-route-segment（路由段容器）/ rpp-route-empty（空态）/ rpp-card-{binding_id}
 * （绑定卡，data-state='enabled'|'disabled'）/ rpp-enable-{binding_id} / rpp-up-{binding_id} /
 * rpp-down-{binding_id} / rpp-placecfg-{binding_id} / rpp-unbind-{binding_id} / rpp-add
 * rpp-forward（段尾「→ 转发」收束行）
 * 弹窗：rpp-placecfg-dialog/input/error/effective/cancel/save、rpp-add-picker、
 * rpp-pick-{type_id} / rpp-pick-override-{type_id} / rpp-pick-added-{type_id}、rpp-picker-cancel
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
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
  listRoutes: vi.fn(),
  listBindings: vi.fn(),
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  updateBinding: vi.fn(),
  sortRoutePlugins: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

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
  createPlugin: mocks.createPlugin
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

// 段隔离哨兵：本组件对共享段必须零写操作——用 import 探测钉死（绿 = 组件源码没有引入这些名）
import { readFileSync } from 'fs'
import { resolve } from 'path'
import RoutePluginPanel from '@/views-v2/plugins/components/RoutePluginPanel.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

// dig: 按点路径取 locale 值；undefined = key 缺失（Chain.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// ── fixtures（Chain.test.ts 同构：定义行主键 8x、binding_id 90x 刻意错位）─────────

type DefFixture = {
  plugin_id: string
  id?: string
  plugin_name?: string
  status?: 'ENABLED' | 'DISABLED'
  plugin_type?: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
}

function makeDef(f: DefFixture) {
  return {
    id: f.id ?? f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_id: f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    status: f.status ?? 'ENABLED',
    config: '{}',
    remark: ''
  }
}

function pageOf(records: ReturnType<typeof makeDef>[]) {
  return { records, total: records.length, size: 200, current: 1, pages: 1 }
}

function defaultDefs() {
  return [
    makeDef({ plugin_id: 'sign', plugin_name: '签名校验' }),
    makeDef({ plugin_id: 'logging', plugin_name: '日志采样' }),
    makeDef({ plugin_id: 'tracing', plugin_name: '链路追踪', status: 'DISABLED' }),
    makeDef({ plugin_id: '81', plugin_name: '路由JWT校验' }),
    makeDef({ plugin_id: '82', plugin_name: '路由日志采样' }),
    makeDef({ plugin_id: '83', plugin_name: '路由重试(停用)', status: 'DISABLED' })
  ]
}

type SharedFixture = {
  binding_id: string
  plugin_id: string
  plugin_name?: string
  plugin_status?: 'ENABLED' | 'DISABLED'
  sort_order?: number
  stages?: string[]
}

function makeShared(f: SharedFixture) {
  return {
    binding_id: f.binding_id,
    route_id: null,
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_type: 'BUILTIN',
    plugin_status: f.plugin_status ?? 'ENABLED',
    sort_order: f.sort_order ?? 1,
    binding_config: '{}',
    effective_config: '{}',
    stages: f.stages ?? []
  }
}

/** 共享段：b-sign(1) → b-logging(2) ENABLED 在前；b-tracing(0, DISABLED) 更小 sort 也置灰排尾 */
function defaultSharedChain() {
  return [
    makeShared({ binding_id: 'b-sign', plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1, stages: ['PRE'] }),
    makeShared({ binding_id: 'b-logging', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 2, stages: ['PRE', 'POST'] }),
    makeShared({ binding_id: 'b-tracing', plugin_id: 'tracing', plugin_name: '链路追踪', plugin_status: 'DISABLED', sort_order: 0 })
  ]
}

function makeBinding(f: { binding_id: string; plugin_id: string; plugin_name: string; sort_order: number; route_id?: string; binding_config?: string; effective_config?: string }) {
  return {
    binding_id: f.binding_id,
    route_id: f.route_id ?? '5001',
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name,
    sort_order: f.sort_order,
    binding_config: f.binding_config ?? '{}',
    effective_config: f.effective_config ?? '{}'
  }
}

/** 5001 绑定集：901(sort1) → 903(sort2, 底层 83 停用不沉尾) → 902(sort3)——链页同构 */
function defaultBindings() {
  return [
    makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1 }),
    makeBinding({ binding_id: '903', plugin_id: '83', plugin_name: '路由重试(停用)', sort_order: 2 }),
    makeBinding({ binding_id: '902', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 3 })
  ]
}

/** 5002 绑定集（快速切换用例的「真」数据） */
function bindingsFor5002() {
  return [makeBinding({ binding_id: '911', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 1, route_id: '5002' })]
}

function makeRouteNode(f: { id: string; route_name: string; route_type?: 'DISPATCH' | 'BACKEND'; path?: string; children?: unknown[] }) {
  return {
    id: f.id,
    route_name: f.route_name,
    route_type: f.route_type ?? 'BACKEND',
    path: f.path ?? `/api/${f.id}/**`,
    status: 'PUBLISHED',
    sort_order: 1,
    config_version: '1',
    created_at: 1,
    updated_at: 1,
    plugins: [],
    children: (f.children ?? []) as unknown[]
  }
}

function defaultRoutes() {
  return [
    makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
    {
      ...makeRouteNode({ id: '5004', route_name: '用户下单', path: '/api/u/order/**' }),
      parent: '5001'
    },
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' }),
    makeRouteNode({ id: '5003', route_name: '商品服务', path: '/api/p/**' })
  ]
}

/** 带 children 的路由树（选择器展平规则 = Chain.routeOptions：父在前子紧随、「父 › 子」链名） */
function routesWithChildren() {
  return [
    {
      ...makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
      children: [
        makeRouteNode({ id: '6001', route_name: '用户下单', path: '/api/u/order/**' }),
        makeRouteNode({ id: '6002', route_name: '用户查询', path: '/api/u/query/**' })
      ]
    },
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' })
  ]
}

function makeBuiltinType(pluginId: string, over: { plugin_name?: string; stages?: Array<'PRE' | 'POST'>; description?: string } = {}) {
  return {
    plugin_id: pluginId,
    plugin_name: over.plugin_name ?? pluginId,
    stages: over.stages ?? ['PRE'],
    description: over.description ?? '',
    config_schema: {}
  }
}

/** 目录：sign（共享段已放）、81/82（路由段已绑）、cache（无定义 → 走 createPlugin 分支） */
function defaultBuiltinTypes() {
  return [
    makeBuiltinType('sign', { plugin_name: '签名校验', stages: ['PRE'], description: 'HMAC 签名' }),
    makeBuiltinType('81', { plugin_name: '路由JWT校验' }),
    makeBuiltinType('82', { plugin_name: '路由日志采样' }),
    makeBuiltinType('cache', { plugin_name: '缓存', stages: ['PRE', 'POST'], description: '响应缓存' })
  ]
}

async function factory(props: Record<string, unknown> = {}) {
  const wrapper = mount(RoutePluginPanel, {
    props: { routeId: '5001', ...props },
    global: { plugins: [ElementPlus, createPinia(), i18n] }
  })
  await flushPromises()
  return wrapper
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
/** 路由段卡序（rpp-card-* 的 binding_id 按 DOM 序） */
const cardIds = (w: VueWrapper<any>) =>
  w.findAll('[data-testid^="rpp-card-"]').map((c) => (c.attributes('data-testid') ?? '').replace('rpp-card-', ''))
/** 共享段行序（rpp-shared-row-* 的 binding_id 按 DOM 序） */
const sharedRowIds = (w: VueWrapper<any>) =>
  w.findAll('[data-testid^="rpp-shared-row-"]').map((c) => (c.attributes('data-testid') ?? '').replace('rpp-shared-row-', ''))

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockImplementation(() => Promise.resolve(defaultRoutes().map((r) => ({ ...r }))))
  mocks.listGlobalChain.mockReset().mockImplementation(() => Promise.resolve({ chain: defaultSharedChain().map((r) => ({ ...r })) }))
  mocks.listPlugins.mockReset().mockImplementation(() => Promise.resolve(pageOf(defaultDefs().map((r) => ({ ...r })))))
  mocks.listBuiltinTypes.mockReset().mockImplementation(() => Promise.resolve(defaultBuiltinTypes()))
  mocks.listBindings.mockReset().mockImplementation(() => Promise.resolve(defaultBindings().map((b) => ({ ...b }))))
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.updateBinding.mockReset().mockResolvedValue({})
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalChain.mockReset().mockResolvedValue({})
  mocks.placeGlobal.mockReset().mockResolvedValue({})
  mocks.updateGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.removeGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n：v2.routePanel.* 新 key 双语存在（铁律 6）────────────────────────
const KEYS = ['title', 'switchRoute', 'openChain', 'close', 'sharedTitle', 'sharedNote', 'routeTitle', 'routeEmpty', 'add', 'loadFailed', 'moveUp', 'moveDown']
  .map((k) => `v2.routePanel.${k}`)

describe('v2 routePanel — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 段隔离哨兵 ───────────────────────────────────────────────────────────
describe('S25-F2b — 段隔离（契约 §16.7 目标模型 8）：共享段零写操作', () => {
  it('组件源码不引入 placeGlobal / updateGlobalPlacement / removeGlobalPlacement / sortGlobalChain', () => {
    // 剥掉块注释与模板注释后再查（头注释里可能以文字提到被禁接口名，不算引用）
    const raw = readFileSync(resolve(__dirname, '../../components/RoutePluginPanel.vue'), 'utf-8')
    const source = raw.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '')
    for (const banned of ['placeGlobal', 'updateGlobalPlacement', 'removeGlobalPlacement', 'sortGlobalChain']) {
      expect(source.includes(banned), `面板源码不得引用共享段写接口 ${banned}`).toBe(false)
    }
  })

  it('运行时哨兵：任一渲染/写路径都绝不调用共享段写接口', async () => {
    const w = await factory()
    await one(w, 'rpp-add').trigger('click')
    await flushPromises()
    await one(w, 'rpp-unbind-902').trigger('click')
    await flushPromises()
    await one(w, 'rpp-placecfg-901').trigger('click')
    await flushPromises()
    expect(mocks.placeGlobal).not.toHaveBeenCalled()
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    expect(mocks.removeGlobalPlacement).not.toHaveBeenCalled()
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
    w.unmount()
  })
})

// ── 取数与三段渲染 ───────────────────────────────────────────────────────
describe('S25-F2b — 取数与三段渲染', () => {
  it('mount 即拉五源（routes 首拉 + global-chain + bindings(routeId) + plugins 全量 + builtin-types）；头部出路由名与根 testid rpp-panel', async () => {
    const w = await factory()
    expect(one(w, 'rpp-panel').exists(), '根元素应带 rpp-panel').toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledWith('5001')
    expect(mocks.listPlugins).toHaveBeenCalledWith({ page: 1, pageSize: 200 })
    expect(mocks.listBuiltinTypes).toHaveBeenCalledTimes(1)
    expect(one(w, 'rpp-route-name').text()).toContain('用户服务分发')
    w.unmount()
  })

  it('共享段只读：行序 = ENABLED 按 sort 升序在前、DISABLED 置灰排尾；行内名称 + 阶段徽章；无任何共享段写钮', async () => {
    const w = await factory()
    const seg = one(w, 'rpp-shared')
    expect(seg.exists(), '共享段容器 rpp-shared').toBe(true)
    expect(seg.text()).toContain(t('v2.routePanel.sharedTitle'))
    expect(seg.text()).toContain(t('v2.routePanel.sharedNote'))
    // 状态分桶：b-sign(1) → b-logging(2) → b-tracing(DISABLED, sort 0 也排尾)
    expect(sharedRowIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    expect(one(w, `rpp-shared-row-b-sign`).text()).toContain('签名校验')
    expect(one(w, 'rpp-stage-b-sign').text()).toContain(t('v2.chain.stagePre'))
    expect(one(w, 'rpp-stage-b-logging').text()).toContain(t('v2.chain.stageAround'))
    // tracing 目录无 stages → 缺口不渲染徽章
    expect(one(w, 'rpp-stage-b-tracing').exists()).toBe(false)
    // 停用共享位置带「已停用」标
    expect(one(w, 'rpp-shared-row-b-tracing').text()).toContain(t('v2.chain.disabledLabel'))
    // 段隔离：共享段内零操作钮
    expect(seg.find('button').exists()).toBe(false)
    w.unmount()
  })

  it('覆盖标记：本路由绑定了同一定义 → rpp-overridden-{plugin_id}；未绑定的共享位置无标记', async () => {
    const w = await factory()
    // defaultBindings 无 sign/logging → 无覆盖标记
    expect(one(w, 'rpp-overridden-sign').exists()).toBe(false)
    w.unmount()
    // 902 绑定 plugin_id '82'？不——覆盖按【定义行主键】比对：让 5001 绑定共享段定义 logging
    const withOverride = [makeBinding({ binding_id: '905', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 4 }), ...defaultBindings()]
    mocks.listBindings.mockResolvedValue(withOverride)
    const w2 = await factory()
    expect(one(w2, 'rpp-overridden-logging').exists(), '本路由绑定共享段定义 logging → 覆盖标记').toBe(true)
    expect(one(w2, 'rpp-overridden-logging').text()).toContain(t('v2.chain.overriddenTag'))
    expect(one(w2, 'rpp-overridden-sign').exists()).toBe(false)
    w2.unmount()
  })

  it('路由段：卡序 = binding sort_order 升序且停用不沉尾（903 居中）；卡名 / 阶段徽章查目录 / data-state；段尾「→ 转发」', async () => {
    const w = await factory()
    expect(one(w, 'rpp-route-segment').exists(), '路由段容器 rpp-route-segment').toBe(true)
    expect(cardIds(w)).toEqual(['901', '903', '902'])
    expect(one(w, 'rpp-card-901').text()).toContain('路由JWT校验')
    expect(one(w, 'rpp-card-901').attributes('data-state')).toBe('enabled')
    // 903 底层定义 83 停用 → data-state=disabled + 「已停用」标；位置不沉尾（sort 权威）
    const c903 = one(w, 'rpp-card-903')
    expect(c903.attributes('data-state')).toBe('disabled')
    expect(c903.text()).toContain(t('v2.chain.disabledLabel'))
    // 阶段徽章按底层定义行 plugin_id 查目录（81/82 目录 stages PRE）
    expect(one(w, 'rpp-stage-901').text()).toContain(t('v2.chain.stagePre'))
    // 段尾转发收束行
    expect(one(w, 'rpp-forward').exists()).toBe(true)
    expect(one(w, 'rpp-forward').text()).toContain(t('v2.chain.laneForward'))
    w.unmount()
  })

  it('空态：绑定集为空 → rpp-route-empty「这条路由还没有路由段插件」；共享段照常渲染', async () => {
    mocks.listBindings.mockResolvedValue([])
    const w = await factory()
    expect(one(w, 'rpp-route-empty').exists()).toBe(true)
    expect(one(w, 'rpp-route-empty').text()).toContain(t('v2.routePanel.routeEmpty'))
    expect(cardIds(w)).toEqual([])
    expect(sharedRowIds(w).length).toBe(3)
    w.unmount()
  })

  it('路由切换下拉（FcSelect）：选项 = 全部路由展平（父在前子紧随、子带「父 › 子」链名），选中项 = 当前 routeId；testid 挂外包 span（S25-F2-FV 换件）', async () => {
    mocks.listRoutes.mockResolvedValue(routesWithChildren())
    const w = await factory()
    // testid 在外包 span 上（FcSelect 把 attrs 透传进 el-select 内部，外挂才稳定——链页 FcSwitch 先例）
    expect(one(w, 'rpp-route-select').exists(), '路由切换下拉 rpp-route-select（外包 span）').toBe(true)
    const fc = w.findComponent({ name: 'FcSelect' })
    expect(fc.exists(), '切换路由应使用设计体系件 FcSelect（不用原生 <select>）').toBe(true)
    expect(fc.props('modelValue')).toBe('5001')
    const opts = fc.props('options') as Array<{ value: string; label: string }>
    expect(opts.map((o) => o.value)).toEqual(['5001', '6001', '6002', '5002'])
    expect(opts[1].label).toBe('用户服务分发 › 用户下单')
    expect(opts[0].label).not.toContain('›')
    w.unmount()
  })
})

// ── 头部交互：切换路由 / 打开链页 / 关闭 ──────────────────────────────────
describe('S25-F2b — 头部交互（切换 / 深链 / 关闭）', () => {
  it('切换路由（FcSelect update:modelValue）→ emit update:routeId；父传入新 routeId → 重拉 listBindings(new)', async () => {
    const w = await factory()
    const fc = w.findComponent({ name: 'FcSelect' })
    fc.vm.$emit('update:modelValue', '5002')
    await flushPromises()
    expect(w.emitted('update:routeId'), '切换路由应 emit update:routeId').toBeDefined()
    expect(w.emitted('update:routeId')![0]).toEqual(['5002'])
    await w.setProps({ routeId: '5002' })
    await flushPromises()
    expect(mocks.listBindings).toHaveBeenCalledWith('5002')
    expect(one(w, 'rpp-route-name').text()).toContain('订单服务')
    w.unmount()
  })

  it('「在插件链页打开」→ emit openChain(routeId)；关闭钮 / Esc → emit close', async () => {
    const w = await factory()
    await one(w, 'rpp-open-chain').trigger('click')
    expect(w.emitted('openChain'), 'openChain 应带 routeId').toBeDefined()
    expect(w.emitted('openChain')![0]).toEqual(['5001'])
    await one(w, 'rpp-close').trigger('click')
    expect(w.emitted('close')).toBeDefined()
    await one(w, 'rpp-panel').trigger('keydown.esc')
    expect(w.emitted('close')?.length).toBe(2)
    w.unmount()
  })
})

// ── 写操作：添加 ─────────────────────────────────────────────────────────
describe('S25-F2b — 添加插件（选择器判态 = 链页路由泳道同款）', () => {
  it('点 rpp-add → rpp-add-picker；已绑定义置灰（rpp-pick-added-81、无添加钮）；共享段未绑定义出「绑定即覆盖」态（rpp-pick-override-sign + 覆盖钮文案）', async () => {
    const w = await factory()
    await one(w, 'rpp-add').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-add-picker').exists(), '选择器应打开').toBe(true)
    expect(one(w, 'rpp-pick-added-81').exists(), '已绑本路由的目录项应置灰「已添加」').toBe(true)
    expect(one(w, 'rpp-pick-added-81').text()).toContain(t('v2.chain.pickAdded'))
    expect(one(w, 'rpp-pick-81').exists()).toBe(false)
    const flag = one(w, 'rpp-pick-override-sign')
    expect(flag.exists(), '共享段定义未绑本路由 → 「绑定即覆盖」标记').toBe(true)
    expect(flag.text()).toContain(t('v2.chain.pickOverrideTag'))
    const btn = one(w, 'rpp-pick-sign')
    expect(btn.exists(), '覆盖态仍可点').toBe(true)
    expect(btn.text()).toContain(t('v2.chain.pickOverrideAdd'))
    w.unmount()
  })

  it('共享段定义「绑定（覆盖共享段）」→ bindPlugin(routeId, {plugin_id: 行主键, binding_config: \'{}\'})；不建定义、不碰共享段写接口；成功后重拉 + 关选择器 + emit changed', async () => {
    const w = await factory()
    await one(w, 'rpp-add').trigger('click')
    await flushPromises()
    mocks.listBindings.mockClear()
    await one(w, 'rpp-pick-sign').trigger('click')
    await flushPromises()
    // sign 的定义行主键 = 'sign'（fixture id 默认取 plugin_id）
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: 'sign', binding_config: '{}' })
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.placeGlobal).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(one(w, 'rpp-add-picker').exists()).toBe(false)
    expect(w.emitted('changed'), '写成功应 emit changed').toBeDefined()
    w.unmount()
  })

  it('无定义目录项（cache）→ 先 createPlugin（恰五键、无 scope/sort_order）再 bindPlugin(新行主键)', async () => {
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const w = await factory()
    await one(w, 'rpp-add').trigger('click')
    await flushPromises()
    await one(w, 'rpp-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'cache', plugin_name: '缓存', plugin_type: 'BUILTIN', status: 'ENABLED', config: '{}' })
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'status'])
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '95', binding_config: '{}' })
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('bindPlugin 失败 → rpp-action-error（e.message）+ 选择器保持 + 不 emit changed', async () => {
    mocks.bindPlugin.mockRejectedValueOnce(new Error('bind rejected'))
    const w = await factory()
    await one(w, 'rpp-add').trigger('click')
    await flushPromises()
    await one(w, 'rpp-pick-sign').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-action-error').exists()).toBe(true)
    expect(one(w, 'rpp-action-error').text()).toContain('bind rejected')
    expect(one(w, 'rpp-add-picker').exists()).toBe(true)
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })
})

// ── 写操作：启用 / 解绑 ──────────────────────────────────────────────────
describe('S25-F2b — 启用与解绑（路由段）', () => {
  it('底层停用的绑定卡（903→定义83）带 rpp-enable-903；点击 → enablePlugin(\'83\')（定义行主键）→ 重拉 + emit changed；启用卡（901）无启用钮；绝不调 disablePlugin', async () => {
    const w = await factory()
    expect(one(w, 'rpp-enable-903').exists(), '停用绑定卡应有启用钮').toBe(true)
    expect(one(w, 'rpp-enable-901').exists()).toBe(false)
    expect(one(w, 'rpp-enable-902').exists()).toBe(false)
    mocks.listBindings.mockClear()
    mocks.listPlugins.mockClear()
    await one(w, 'rpp-enable-903').trigger('click')
    await flushPromises()
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('83')
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('启用失败 → rpp-action-error（e.message）', async () => {
    mocks.enablePlugin.mockRejectedValueOnce(new Error('enable rejected'))
    const w = await factory()
    await one(w, 'rpp-enable-903').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-action-error').text()).toContain('enable rejected')
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })

  it('解绑：confirm(danger) → unbindPlugin(routeId, binding_id) → 重拉 + emit changed；confirm 拒绝 → 不发请求', async () => {
    const w = await factory()
    mocks.listBindings.mockClear()
    await one(w, 'rpp-unbind-902').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.unbindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.unbindPlugin).toHaveBeenCalledWith('5001', '902')
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()

    const w2 = await factory()
    mocks.fcConfirm.mockResolvedValue(false)
    await one(w2, 'rpp-unbind-901').trigger('click')
    await flushPromises()
    expect(mocks.unbindPlugin, 'confirm 拒绝 → 不发请求').not.toHaveBeenCalledTimes(2)
    expect(w2.emitted('changed')).toBeUndefined()
    w2.unmount()
  })

  it('解绑失败 → rpp-action-error（e.message）', async () => {
    mocks.unbindPlugin.mockRejectedValueOnce(new Error('binding locked'))
    const w = await factory()
    await one(w, 'rpp-unbind-901').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-action-error').text()).toContain('binding locked')
    w.unmount()
  })
})

// ── 写操作：上下移排序 ───────────────────────────────────────────────────
describe('S25-F2b — 上下移排序（sortRoutePlugins 全量 binding_ids）', () => {
  it('down 901（首位）→ sortRoutePlugins(\'5001\', [\'903\',\'901\',\'902\']) 全量提交 → 重拉 + emit changed；首卡 up 禁用、尾卡 down 禁用', async () => {
    const w = await factory()
    expect(one(w, 'rpp-up-901').attributes('disabled'), '首卡 up 应禁用').toBeDefined()
    expect(one(w, 'rpp-down-902').attributes('disabled'), '尾卡 down 应禁用').toBeDefined()
    expect(one(w, 'rpp-down-901').attributes('disabled')).toBeUndefined()
    mocks.listBindings.mockClear()
    await one(w, 'rpp-down-901').trigger('click')
    await flushPromises()
    expect(mocks.sortRoutePlugins).toHaveBeenCalledTimes(1)
    expect(mocks.sortRoutePlugins).toHaveBeenCalledWith('5001', ['903', '901', '902'])
    expect(mocks.sortRoutePlugins.mock.calls[0]).toHaveLength(2)
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('up 902（末位）→ 新序 [\'901\',\'902\',\'903\']；排序失败 → 重拉回滚 + rpp-action-error（e.message）', async () => {
    const w = await factory()
    await one(w, 'rpp-up-902').trigger('click')
    await flushPromises()
    expect(mocks.sortRoutePlugins).toHaveBeenCalledWith('5001', ['901', '902', '903'])

    const w2 = await factory()
    mocks.sortRoutePlugins.mockRejectedValueOnce(new Error('sort rejected'))
    await one(w2, 'rpp-up-902').trigger('click')
    await flushPromises()
    expect(one(w2, 'rpp-action-error').text()).toContain('sort rejected')
    expect(cardIds(w2), '失败应回滚为重拉后的权威序').toEqual(['901', '903', '902'])
    expect(w2.emitted('changed')).toBeUndefined()
    w2.unmount()
  })
})

// ── 写操作：位置配置 ─────────────────────────────────────────────────────
describe('S25-F2b — 位置配置（PlacementConfigDialog，链页路由卡同款编排）', () => {
  async function openPlaceCfg(w: VueWrapper<any>, tid: string) {
    expect(one(w, tid).exists(), `应有位置配置钮 ${tid}`).toBe(true)
    await one(w, tid).trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-placecfg-dialog').exists(), '应渲染位置配置弹窗').toBe(true)
  }

  it('打开：回填 binding_config + 生效配置只读区；保存 → updateBinding(routeId, binding_id, {binding_config}) → 重拉回读生效配置、弹窗保持、emit changed', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'rpp-placecfg-901')
    const input = w.find('textarea[data-testid="rpp-placecfg-input"], input[data-testid="rpp-placecfg-input"]')
    expect((input.element as HTMLInputElement).value).toBe('{}')
    expect(one(w, 'rpp-placecfg-effective').text()).toContain('{}')
    // 保存成功后的重拉返回更新后的行（binding_config 落库 + 生效配置合并）
    mocks.listBindings.mockResolvedValue([
      makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1, binding_config: '{"rate":5}', effective_config: '{"mode":"strict","rate":5}' }),
      ...defaultBindings().filter((b) => b.binding_id !== '901')
    ])
    mocks.listBindings.mockClear()
    await input.setValue('{"rate":5}')
    await one(w, 'rpp-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateBinding).toHaveBeenCalledTimes(1)
    expect(mocks.updateBinding).toHaveBeenCalledWith('5001', '901', { binding_config: '{"rate":5}' })
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    // 弹窗保持打开 + 生效配置刷新 + 文本换成落库值
    expect(one(w, 'rpp-placecfg-dialog').exists()).toBe(true)
    expect(one(w, 'rpp-placecfg-effective').text()).toContain('{"mode":"strict","rate":5}')
    expect((w.find('textarea[data-testid="rpp-placecfg-input"], input[data-testid="rpp-placecfg-input"]').element as HTMLInputElement).value).toBe('{"rate":5}')
    expect(one(w, 'rpp-placecfg-error').exists()).toBe(false)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('保存成功但绑定已被并发移出（重拉无此 binding_id）→ 弹窗关闭 + emit changed', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'rpp-placecfg-901')
    mocks.listBindings.mockResolvedValue(defaultBindings().filter((b) => b.binding_id !== '901'))
    await one(w, 'rpp-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateBinding).toHaveBeenCalledTimes(1)
    expect(one(w, 'rpp-placecfg-dialog').exists(), '绑定已消失 → 弹窗应关闭').toBe(false)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('写接口失败 → rpp-placecfg-error（e.message）+ 弹窗保持 + 不重拉 + 不 emit changed', async () => {
    mocks.updateBinding.mockRejectedValueOnce(new Error('placement rejected'))
    const w = await factory()
    await openPlaceCfg(w, 'rpp-placecfg-901')
    await w.find('textarea[data-testid="rpp-placecfg-input"], input[data-testid="rpp-placecfg-input"]').setValue('{"rate":5}')
    mocks.listBindings.mockClear()
    await one(w, 'rpp-placecfg-save').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-placecfg-error').exists()).toBe(true)
    expect(one(w, 'rpp-placecfg-error').text()).toContain('placement rejected')
    expect(one(w, 'rpp-placecfg-dialog').exists()).toBe(true)
    expect(mocks.listBindings).not.toHaveBeenCalled()
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })

  it('取消 → 不发写接口、弹窗退场', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'rpp-placecfg-901')
    await one(w, 'rpp-placecfg-cancel').trigger('click')
    await flushPromises()
    expect(mocks.updateBinding).not.toHaveBeenCalled()
    expect(one(w, 'rpp-placecfg-dialog').exists()).toBe(false)
    w.unmount()
  })
})

// ── 加载失败 / 过期响应 / 权限 ────────────────────────────────────────────
describe('S25-F2b — 失败态、竞态与权限', () => {
  it('加载失败（listGlobalChain reject）→ rpp-error + rpp-retry，不白屏；重试成功 → 错误条退场、三段渲染', async () => {
    mocks.listGlobalChain.mockRejectedValueOnce(new Error('chain down'))
    const w = await factory()
    expect(one(w, 'rpp-error').exists(), '失败应出面板内错误条').toBe(true)
    expect(one(w, 'rpp-error').text()).toContain(t('v2.routePanel.loadFailed'))
    expect(one(w, 'rpp-retry').exists()).toBe(true)
    expect(one(w, 'rpp-shared').exists()).toBe(false)
    await one(w, 'rpp-retry').trigger('click')
    await flushPromises()
    expect(one(w, 'rpp-error').exists()).toBe(false)
    expect(sharedRowIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    w.unmount()
  })

  it('快速切换路由：旧路由的慢响应晚到 → 不覆盖新路由数据（loadEpoch 丢弃过期响应）', async () => {
    // 对象容器承载延迟 resolve（直接 let 变量会被 TS 收窄成 never 不可调）
    const slow: { resolve: ((v: unknown) => void) | null } = { resolve: null }
    mocks.listBindings.mockImplementation((rid: string) => {
      if (rid === '5001') {
        return new Promise((res) => {
          slow.resolve = res
        })
      }
      return Promise.resolve(bindingsFor5002())
    })
    const w = mount(RoutePluginPanel, {
      props: { routeId: '5001' },
      global: { plugins: [ElementPlus, createPinia(), i18n] }
    })
    await flushPromises()
    // 5001 的绑定还在飞行中 → 切到 5002
    await w.setProps({ routeId: '5002' })
    await flushPromises()
    expect(cardIds(w)).toEqual(['911'])
    // 慢的 5001 响应此刻才到 —— 不得覆盖 5002 的数据
    slow.resolve?.(defaultBindings())
    await flushPromises()
    expect(cardIds(w), '过期响应不得覆盖新路由的绑定数据').toEqual(['911'])
    w.unmount()
  })

  it('无权限（canEdit=false）→ 无任何操作钮与添加入口，卡片照常只读渲染', async () => {
    mocks.canEdit.mockReturnValue(false)
    const w = await factory()
    expect(one(w, 'rpp-add').exists()).toBe(false)
    expect(w.find('[data-testid^="rpp-unbind-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="rpp-placecfg-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="rpp-enable-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="rpp-up-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="rpp-down-"]').exists()).toBe(false)
    expect(one(w, 'rpp-open-chain').exists(), '只读导航不收（深链非写操作）').toBe(true)
    expect(cardIds(w)).toEqual(['901', '903', '902'])
    w.unmount()
  })
})

// ── S25-F2c：路由段卡三行排版（名称行 / 徽章行 / 操作行固定独立一行）────────
// 现状：操作钮自然折行 → 启用卡「解绑」孤行、停用卡两行排法又不同，卡与卡无规律。
// 目标：每卡统一三行——①名称 ②徽章行（阶段/已停用徽章靠左 + ↑↓ 靠右）③操作行
// （位置配置 →(启用)→ 解绑 固定独立一行、靠左）。行为 / testid / 文案一律不变。
describe('S25-F2c — 路由段卡三行排版（名称 / 徽章行 / 操作行）', () => {
  it('每张路由段卡都有独立操作行容器 .rpp-card-actions：按序含 位置配置 /(停用卡含启用)/ 解绑；↑ ↓ 留在徽章行 .rpp-card-meta、不进操作行', async () => {
    const w = await factory()
    for (const id of ['901', '903', '902']) {
      const card = one(w, `rpp-card-${id}`)
      // 操作行：独立容器，按钮序 = 位置配置 →（903 底层停用多一个启用）→ 解绑
      const actions = card.find('.rpp-card-actions')
      expect(actions.exists(), `卡 ${id} 应有独立操作行容器 .rpp-card-actions`).toBe(true)
      const actionTids = actions.findAll('button').map((b) => b.attributes('data-testid'))
      const expected = id === '903'
        ? [`rpp-placecfg-${id}`, `rpp-enable-${id}`, `rpp-unbind-${id}`]
        : [`rpp-placecfg-${id}`, `rpp-unbind-${id}`]
      expect(actionTids, `卡 ${id} 操作行按钮序`).toEqual(expected)
      // 徽章行：↑ ↓ 在 .rpp-card-meta 里，绝不下沉进操作行
      const meta = card.find('.rpp-card-meta')
      expect(meta.exists(), `卡 ${id} 应有徽章行容器 .rpp-card-meta`).toBe(true)
      expect(meta.find(`[data-testid="rpp-up-${id}"]`).exists(), `卡 ${id} ↑ 应在徽章行`).toBe(true)
      expect(meta.find(`[data-testid="rpp-down-${id}"]`).exists(), `卡 ${id} ↓ 应在徽章行`).toBe(true)
      expect(actions.find(`[data-testid="rpp-up-${id}"]`).exists()).toBe(false)
      expect(actions.find(`[data-testid="rpp-down-${id}"]`).exists()).toBe(false)
    }
    w.unmount()
  })

  it('行序固定：徽章行内徽章（阶段 / 已停用）排在 ↑ 之前（靠左 vs 靠右）；操作行是徽章行的紧邻兄弟（独立一行不折行）', async () => {
    const w = await factory()
    // 901：阶段徽章（rpp-stage-901）在 ↑ 之前；903：已停用徽章在 ↑ 之前（83 无目录 → 无阶段徽章）
    const meta901 = one(w, 'rpp-card-901').find('.rpp-card-meta')
    const html901 = meta901.html()
    expect(html901.indexOf('rpp-stage-901'), '901 徽章行应有阶段徽章').toBeGreaterThan(-1)
    expect(html901.indexOf('rpp-stage-901')).toBeLessThan(html901.indexOf('rpp-up-901'))
    const meta903 = one(w, 'rpp-card-903').find('.rpp-card-meta')
    const html903 = meta903.html()
    expect(html903.indexOf(t('v2.chain.disabledLabel')), '903 徽章行应有已停用徽章').toBeGreaterThan(-1)
    expect(html903.indexOf(t('v2.chain.disabledLabel'))).toBeLessThan(html903.indexOf('rpp-up-903'))
    // 操作行与徽章行是相邻兄弟节点 → 各占一行、不互相折行
    for (const id of ['901', '903', '902']) {
      const card = one(w, `rpp-card-${id}`)
      const metaEl = card.find('.rpp-card-meta').element as HTMLElement
      const actionsEl = card.find('.rpp-card-actions').element as HTMLElement
      expect(metaEl.nextElementSibling, `卡 ${id} 操作行应紧随徽章行独立成行`).toBe(actionsEl)
    }
    w.unmount()
  })
})
