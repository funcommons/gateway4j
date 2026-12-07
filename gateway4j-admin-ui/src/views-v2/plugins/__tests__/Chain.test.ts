/**
 * S10a-T：v2 插件链页测试 —— 契约 docs/ui-v2/实施契约.md §4 S10 行 + 视觉参照
 * prototype-v2/06-plugin-chain.html。S23-U1（契约 §16.6 插件链单链化批）按「单链洋葱」
 * 目标模型改写本文件：一条链 = 全局行（sort_order 升序）→ 路由绑定行（绑定 sort_order
 * 升序）→ 转发；排在前面的插件先处理请求、后处理响应。
 *
 * ══════════ S23-U1-T 改写清单（旧行为不再成立，逐条列出）══════════
 * 契约：docs/ui-v2/实施契约.md §16.6「目标模型」1/7 +「线上契约」表 +「链页」段。
 *   1. 五泳道 → 三泳道：chn-lane-global（全局插件）→ chn-lane-route（路由插件，仅路由视图）
 *      → chn-lane-forward；旧 chn-lane-pre-global / pre-route / post-route / post-global 全退场
 *      （H2/H3/H4/H6/H12/H13/H14/H15/H16/H17、S10b-B2/B3/B5/B6/B7、S14-1-L、S14-1-P1/P2/P3/P4/P5）
 *   2. 泳道不再按相位分桶：全局泳道 = 全部 GLOBAL 行（ENABLED sort 升序在前、DISABLED 置灰排尾）；
 *      路由泳道 = 全部绑定行（绑定 sort_order 升序，停用不沉尾）—— 行模型已无相位字段
 *   3. 卡片阶段徽章 chn-stage-{id}（id = 全局行 id / binding_id）：取目录 builtin-types 的
 *      stages（["PRE"]前置 / ["POST"]后置 / 双向前后）；目录缺失（JAR/Groovy 自定义）不渲染
 *   4. 选择器不再按相位过滤目录（原 S14-1-P1/P4「只列 PRE/POST」断言作废 → 目录全量在列）
 *   5. createPlugin 请求体不带相位字段（installBuiltin / 路由泳道新建两分支）
 *   6. 排序提交新契约：sortGlobalPlugins(pluginIds) / sortRoutePlugins(routeId, bindingIds)
 *      （api 层 body 同口径，见 src/api/plugins.test.ts / routes.test.ts）
 *   7. 泳道图上方新增 chn-onion-hint（单链洋葱一句话，zh/en）
 *   8. join 提示文案改单链语义（S10b-B6：路由插件接在全局插件之后、响应按相反顺序返回）
 *   9. KEYS 全表换键：去 lanePreGlobal/lanePreRoute/lanePostRoute/lanePostGlobal，增
 *      laneGlobal/laneRoute/onionHint/stagePre/stagePost/stageAround
 * 既有用例除上述点外一字未动（含 P4a-1 / S12 / S17 段）。
 *
 * ── 数据源（现行事实，S23 后端单链）────────────────────────────────────────
 * ① 全局泳道数据 = listPlugins({ scope:'GLOBAL' })（分页 records/total，全状态含 DISABLED）。
 * ② 路由泳道数据 = listBindings(routeId)（绑定行 {binding_id, route_id, plugin_id, plugin_name,
 *    sort_order, binding_config}；plugin_id = gw_plugin 行主键，与 PluginItem.id 同域）。
 * ③ 绑定卡状态 join = listPlugins 全量（不带 scope 的第二取数，路由级选中路由后发起）。
 * ④ 缺口不造数：stats 仅引擎上报计数（Long→String 原样字符串）；目录缺失 → 无阶段徽章。
 * ⑤ 无「保存编排」两段式：enable/disable + sort 即时落库并经配置同步生效。
 * ⑥ 拖拽 = 手写 HTML5 DnD（jsdom 直接 trigger dragstart/drop）。
 *
 * ── API mock 面（vi.mock('@/api/plugins') / '@/api/routes'）──
 * listPlugins / listBuiltinTypes / enablePlugin / disablePlugin / sortGlobalPlugins /
 * createPlugin / getRuntimeStatus / updatePlugin / deletePlugin / validateConfig /
 * getBuiltinSchema ＋ listRoutes / listBindings / bindPlugin / unbindPlugin / sortRoutePlugins
 * 禁用名单（页面 import 即红）：getPlugin / validateGroovy。
 *
 * ── DOM 契约（data-testid 前缀 chn-，全表）────────────────────────────────
 * chn-page / chn-error / chn-retry / chn-action-error
 * chn-scope-tabs / chn-scope-global / chn-scope-route / chn-scope-route-count
 * chn-scope-route-hint（全局视图作用域提示句）
 * chn-onion-hint（S23-U1 单链洋葱一句话，泳道图上方）
 * chn-scroll（横滚容器，包住洋葱提示 + SCG 细条 + 泳道 grid）
 * chn-lane-global / chn-lane-route / chn-lane-forward（三泳道，DOM 序 = 执行序；
 *   路由泳道仅路由视图渲染；路由视图下全局泳道锁定：根 data-locked="true" +
 *   泳道头 chn-lane-locked-global）
 * chn-forward-card（静态转发卡）
 * chn-card-<行 id|binding_id> / chn-switch-<行 id> / chn-unbind-<binding_id> /
 *   chn-enable-<binding_id> / chn-runtime-<行 id> / chn-stats-<行 id>
 * chn-stage-<行 id|binding_id>（S23-U1 阶段徽章）
 * chn-add-global / chn-add-route（「从市场添加」，锁定泳道无）
 * chn-add-picker / chn-pick-<plugin_id> / chn-pick-global-<plugin_id> /
 *   chn-pick-route-<plugin_id> / chn-pick-added-<plugin_id>
 * chn-market / chn-market-cat-<key> / chn-mkt-<plugin_id> / chn-mkt-installed-<plugin_id> /
 *   chn-mkt-config-<plugin_id> / chn-mkt-manage-<plugin_id> / chn-mkt-delete-<plugin_id>
 * chn-cfg-dialog / chn-cfg-save / chn-cfg-cancel / chn-cfg-error
 * chn-route-picker / chn-route-search / chn-route-opt-<route.id> / chn-route-empty /
 *   chn-join-hint / chn-routes-error / chn-routes-error-retry
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalPlugins: vi.fn(),
  createPlugin: vi.fn(),
  getRuntimeStatus: vi.fn(),
  listRoutes: vi.fn(),
  listBindings: vi.fn(),
  sortRoutePlugins: vi.fn(),
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  getBuiltinSchema: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/plugins', () => ({
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalPlugins: mocks.sortGlobalPlugins,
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

// dig: 按点路径取 locale 值；undefined = key 缺失（参照 Publish.test.ts / DecisionTree.test.ts）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function readSource(): string {
  return fs.readFileSync(path.resolve(__dirname, '../Chain.vue'), 'utf-8')
}
function readTemplate(): string {
  return readSource().match(/<template>[\s\S]*<\/template>/)?.[0] ?? ''
}

// ── fixtures（S23 行模型：gw_plugin 行无相位字段；目录项带 stages）─────────

type PluginFixture = {
  plugin_id: string
  plugin_name?: string
  scope?: 'GLOBAL' | 'ROUTE'
  status?: 'ENABLED' | 'DISABLED'
  plugin_type?: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
  sort_order?: number
}

/** gw_plugin 行（PluginItem，S23 起无相位字段）：id 默认取 plugin_id */
function makePlugin(f: PluginFixture) {
  return {
    id: f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_id: f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    scope: f.scope ?? 'GLOBAL',
    status: f.status ?? 'ENABLED',
    sort_order: f.sort_order ?? 1,
    config: '{}',
    remark: ''
  }
}

/** listPlugins 分页返回形状（Page<PluginItem>） */
function pageOf(records: ReturnType<typeof makePlugin>[]) {
  return { records, total: records.length, size: 20, current: 1, pages: 1 }
}

/**
 * 默认全局插件集（单链全局泳道，scope=GLOBAL 全状态）：
 * ENABLED 按 sort_order 升序在前 = sign(1) → logging(2) → tracing(3) → groovy-split(4) →
 * member-group(5) → jar-retry(6)；security（DISABLED，sort_order=0 更小）置灰排尾 ——
 * 证明「停用排尾」是状态分桶而非 sort_order 数值序。groovy-split / member-group / jar-retry
 * 同时是市场自定义行。
 */
function defaultGlobalRows() {
  return [
    makePlugin({ plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1 }),
    makePlugin({ plugin_id: 'logging', plugin_name: '日志采样', sort_order: 2 }),
    makePlugin({ plugin_id: 'tracing', plugin_name: '链路追踪', sort_order: 3 }),
    makePlugin({ plugin_id: 'groovy-split', plugin_name: 'channel-split.groovy', plugin_type: 'GROOVY', sort_order: 4 }),
    makePlugin({ plugin_id: 'member-group', plugin_name: '聚合分组', plugin_type: 'GROUP', sort_order: 5 }),
    makePlugin({ plugin_id: 'jar-retry', plugin_name: 'upstream-retry.jar', plugin_type: 'JAR', sort_order: 6 }),
    makePlugin({ plugin_id: 'security', plugin_name: 'IP 黑名单', status: 'DISABLED', sort_order: 0 })
  ]
}

/** BuiltinTypeMeta（S23 目录项：stages 数组替代相位字段） */
function makeBuiltinType(pluginId: string, over: { plugin_name?: string; stages?: Array<'PRE' | 'POST'>; description?: string; category?: string } = {}) {
  const f: Record<string, unknown> = {
    plugin_id: pluginId,
    plugin_name: over.plugin_name ?? pluginId,
    stages: over.stages ?? ['PRE'],
    description: over.description ?? '',
    config_schema: {}
  }
  if (over.category !== undefined) f.category = over.category
  return f
}

/** 默认内置类型（含 stages，三态齐备）：security 组 jwt/sign/security、observability logging、
 *  cache 不带 category → 兜底 traffic-control 组；tracing 故意不在目录（徽章缺口）。 */
function defaultBuiltinTypes() {
  return [
    makeBuiltinType('jwt', { plugin_name: 'JWT 鉴权', category: 'security', stages: ['PRE'], description: 'token 校验 + claims 注入' }),
    makeBuiltinType('sign', { plugin_name: '签名校验', category: 'security', stages: ['PRE'], description: 'HMAC 签名防重放' }),
    makeBuiltinType('security', { plugin_name: 'IP 黑名单', category: 'security', stages: ['POST'], description: 'IP 黑名单' }),
    makeBuiltinType('logging', { plugin_name: '日志采样', category: 'observability', stages: ['PRE', 'POST'], description: '访问日志记录' }),
    makeBuiltinType('cache', { plugin_name: '缓存', stages: ['PRE', 'POST'], description: '响应缓存' })
  ]
}

/** PluginRuntimeStatusResponse：stats 用字符串数字（Long→String 直通契约） */
function makeRuntimeStatus(over: { available?: boolean; items?: unknown[] } = {}) {
  return {
    available: over.available ?? true,
    items: over.items ?? [
      { plugin_id: 'sign', phase: 'PRE', registered: true, updated_at: 1793750400000, stats: { executed: '1234', skipped: '5678', error: '9' } },
      { plugin_id: 'tracing', phase: 'PRE', registered: false, updated_at: 1793750400000 }
    ]
  }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins/chain', component: Chain as any },
      { path: '/plugins/:id/edit', component: stub },
      { path: '/plugins/new', component: stub },
      { path: '/plugins', component: stub },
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
/** 泳道内插件卡（chn-card-*）按 DOM 顺序取 id */
const laneCards = (w: VueWrapper<any>, laneTid: string) =>
  w.find(`[data-testid="${laneTid}"]`).findAll('[data-testid^="chn-card-"]')
    .map((c) => (c.attributes('data-testid') ?? '').replace('chn-card-', ''))

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listPlugins.mockReset().mockImplementation(() => Promise.resolve(pageOf(defaultGlobalRows().map((r) => ({ ...r })))))
  mocks.listBuiltinTypes.mockReset().mockImplementation(() => Promise.resolve(defaultBuiltinTypes()))
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalPlugins.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.getRuntimeStatus.mockReset().mockImplementation(() => Promise.resolve(makeRuntimeStatus()))
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

// 取数分支：scope:'GLOBAL' → 全局泳道页；其余（无 scope 全量 / scope:'ROUTE'）→ 绑定 join 行页
beforeEach(() => {
  mocks.listRoutes.mockReset().mockImplementation(() => Promise.resolve(defaultRoutes().map((r) => ({ ...r }))))
  mocks.listBindings.mockReset().mockImplementation(() => Promise.resolve(defaultBindings().map((b) => ({ ...b }))))
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(defaultGlobalRows().map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(routeBoundRows().map((r) => ({ ...r }))))
  )
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.deletePlugin.mockReset().mockResolvedValue({})
  mocks.validateConfig.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue({})
})

const KEYS = ['subtitle', 'scopeGlobal', 'scopeRoute', 'routeScopeWip',
  'laneGlobal', 'laneRoute', 'laneForward',
  'onionHint', 'stagePre', 'stagePost', 'stageAround',
  'forwardCore', 'forwardNotPluggable', 'badgeGlobal', 'disabledLabel', 'addFromMarket',
  'marketTitle', 'marketBuiltin', 'marketInstall', 'marketInstalled', 'marketManage', 'marketCustom',
  'runtimeWired', 'runtimeUnwired', 'statsLabel', 'syncHint', 'loadFailed', 'retry', 'actionFailed',
  'catSecurity', 'catRateLimit', 'catTrafficRewrite', 'catObservability', 'catTrafficControl',
  'catResponse', 'catOther', 'deletedPlugin']
  .map((k) => `v2.chain.${k}`)

// ── i18n key 全表双语存在（铁律 6）────────────────────────────────────────
describe('v2 chain — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── H2（S23-U1 改写：全局视图 = 全局泳道 + 转发两条；旧相位泳道绝迹）──────────
describe('H2 — 泳道列序（DOM 顺序 = 执行顺序；S23-U1 单链三泳道）', () => {
  it('S23-U1: 全局视图两条固定顺序 全局插件 → 转发；路由泳道不渲染；旧 chn-lane-pre-*/post-* 绝迹；作用域提示句 + 全局取数', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // 数据源 = listPlugins({ scope:'GLOBAL' })
    expect(mocks.listPlugins).toHaveBeenCalledWith(expect.objectContaining({ scope: 'GLOBAL' }))
    const lanes = wrapper.findAll('.chain-grid > [data-testid^="chn-lane-"]').map((l) => l.attributes('data-testid'))
    expect(lanes).toEqual(['chn-lane-global', 'chn-lane-forward'])
    // 泳道头标签走 i18n（全局插件 / 转发）
    expect(one(wrapper, 'chn-lane-global').text()).toContain(t('v2.chain.laneGlobal'))
    expect(one(wrapper, 'chn-lane-forward').text()).toContain(t('v2.chain.laneForward'))
    // S23-U1：路由泳道在全局视图不渲染
    expect(one(wrapper, 'chn-lane-route').exists()).toBe(false)
    // S23-U1：旧相位泳道根（pre-global/pre-route/post-route/post-global）全部绝迹
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-pre-route').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-post-route').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-post-global').exists()).toBe(false)
    expect(readSource()).not.toMatch(/chn-lane-(pre|post)-/)
    // 作用域切换器下的提示句
    const hint = one(wrapper, 'chn-scope-route-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.scopeRouteHint'))
    // 无「保存编排」两段式，只有一句如实 syncHint
    expect(one(wrapper, 'chn-page').text()).toContain(t('v2.chain.syncHint'))
  })
})

// ── H3（S23-U1 改写：单泳道顺序 = ENABLED sort 升序在前）───────────────────
describe('H3 — 全局泳道单链顺序（ENABLED sort 升序在前）', () => {
  it('全部 GLOBAL 行落同一条泳道，ENABLED 按 sort_order 升序（DISABLED 沉尾属 H4 断言）', async () => {
    const { wrapper } = await factory()
    // 前缀 = ENABLED 按 sort_order 升序；末位的 security（DISABLED）归 H4
    expect(laneCards(wrapper, 'chn-lane-global').slice(0, 6)).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry'
    ])
  })
})

// ── H4 ────────────────────────────────────────────────────────────────────
describe('H4 — DISABLED 卡置灰并排后', () => {
  it('security（DISABLED，sort_order=0 仍排最后）：data-state=disabled + 置灰类；ENABLED 卡 data-state=enabled', async () => {
    const { wrapper } = await factory()
    const disabledCard = one(wrapper, 'chn-card-security')
    expect(disabledCard.exists()).toBe(true)
    expect(disabledCard.attributes('data-state')).toBe('disabled')
    expect(disabledCard.classes().some((c) => c.includes('disabled')), '停用卡需带置灰类（类名含 disabled）').toBe(true)
    expect(disabledCard.text()).toContain(t('v2.chain.disabledLabel'))
    // 排在 ENABLED 之后（fixture 的 sort_order=0 比谁都小 → 证明是状态分桶而非数值序）
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
    expect(one(wrapper, 'chn-card-sign').attributes('data-state')).toBe('enabled')
  })
})

// ── H5 ────────────────────────────────────────────────────────────────────
describe('H5 — 转发泳道（静态卡）', () => {
  it('转发泳道只有静态转发卡（网关核心 / 不可插拔），无插件卡、无「从市场添加」占位', async () => {
    const { wrapper } = await factory()
    const lane = one(wrapper, 'chn-lane-forward')
    expect(lane.exists()).toBe(true)
    expect(one(wrapper, 'chn-forward-card').exists()).toBe(true)
    expect(lane.text()).toContain(t('v2.chain.forwardCore'))
    expect(lane.text()).toContain(t('v2.chain.forwardNotPluggable'))
    expect(lane.findAll('[data-testid^="chn-card-"]').length).toBe(0)
    expect(lane.find('[data-testid^="chn-add-"]').exists()).toBe(false)
  })
})

// ── H6 ────────────────────────────────────────────────────────────────────
describe('H6 — 泳道头 ×N 计数与「缺口不造数」', () => {
  it('全局泳道 ×7（含停用卡）；泳道区无 p95 / 无耗时数字', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-lane-global').text()).toMatch(/×7/)
    const lanesText = one(wrapper, 'chn-scroll').text()
    expect(lanesText).not.toMatch(/p95/i)
    expect(lanesText).not.toMatch(/\d+(?:\.\d+)?\s*ms/)
  })
})

// ── H7 ────────────────────────────────────────────────────────────────────
describe('H7 — runtime 接线徽标与执行计数', () => {
  it('registered→已接线 / 未按 registered→未接线；JAR/GROOVY/GROUP 卡不渲染徽标', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-runtime-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-runtime-sign').text()).toContain(t('v2.chain.runtimeWired'))
    expect(one(wrapper, 'chn-runtime-tracing').exists()).toBe(true)
    expect(one(wrapper, 'chn-runtime-tracing').text()).toContain(t('v2.chain.runtimeUnwired'))
    // 自定义类型与数据面接线无关（Builtin.vue 先例）
    expect(one(wrapper, 'chn-card-groovy-split').find('[data-testid="chn-runtime-groovy-split"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-card-jar-retry').find('[data-testid="chn-runtime-jar-retry"]').exists()).toBe(false)
  })

  it('stats 计数按字符串原样渲染（Long→String：executed "1234"）；无 stats 的 item 不渲染', async () => {
    const { wrapper } = await factory()
    const stats = one(wrapper, 'chn-stats-sign')
    expect(stats.exists()).toBe(true)
    expect(stats.text()).toContain('1234')
    expect(stats.text()).toContain('5678')
    // tracing 的 runtime item 没有 stats 字段 → 不渲染计数位
    expect(one(wrapper, 'chn-stats-tracing').exists()).toBe(false)
  })

  it('available=false → 静默降级：无徽标无 stats、页面不崩（泳道照常渲染）', async () => {
    mocks.getRuntimeStatus.mockResolvedValue({ available: false, items: [] })
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-runtime-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-stats-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-card-sign').exists()).toBe(true)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
  })
})

// ── H8 ────────────────────────────────────────────────────────────────────
describe('H8 — 市场·内置（listBuiltinTypes 按 category 分组）', () => {
  it('按分组渲染：security 组含 jwt+sign+security、observability 组含 logging；cache 无 category → 兜底 traffic-control 组；内置徽标', async () => {
    const { wrapper } = await factory()
    const market = one(wrapper, 'chn-market')
    expect(market.exists()).toBe(true)
    expect(market.text()).toContain(t('v2.chain.marketTitle'))
    const sec = one(wrapper, 'chn-market-cat-security')
    expect(sec.exists()).toBe(true)
    expect(sec.text()).toContain(t('v2.chain.catSecurity'))
    expect(sec.find('[data-testid="chn-mkt-jwt"]').exists()).toBe(true)
    expect(sec.find('[data-testid="chn-mkt-sign"]').exists()).toBe(true)
    expect(sec.find('[data-testid="chn-mkt-security"]').exists()).toBe(true)
    const obs = one(wrapper, 'chn-market-cat-observability')
    expect(obs.exists()).toBe(true)
    expect(obs.text()).toContain(t('v2.chain.catObservability'))
    expect(obs.find('[data-testid="chn-mkt-logging"]').exists()).toBe(true)
    // server 不下发 category → getBuiltinCategory(plugin_id) 兜底（'cache' → traffic-control）
    const tc = one(wrapper, 'chn-market-cat-traffic-control')
    expect(tc.exists()).toBe(true)
    expect(tc.text()).toContain(t('v2.chain.catTrafficControl'))
    expect(tc.find('[data-testid="chn-mkt-cache"]').exists()).toBe(true)
    // 内置卡类型徽标 = marketBuiltin 文案
    expect(one(wrapper, 'chn-mkt-jwt').text()).toContain(t('v2.chain.marketBuiltin'))
  })

  it('S14-1: 市场是目录——无安装钮（chn-mkt-install-* 全退场）；已装内置带「已安装」tag（chn-mkt-installed-*）；「配置」保留', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-mkt-install-"]').exists()).toBe(false)
    // 已装内置（sign 有 GLOBAL 行）→「已安装」tag；未装（jwt）无 tag
    const tag = one(wrapper, 'chn-mkt-installed-sign')
    expect(tag.exists()).toBe(true)
    expect(tag.text()).toContain(t('v2.chain.installedTag'))
    expect(one(wrapper, 'chn-mkt-installed-jwt').exists()).toBe(false)
    // 「配置」保留（defaultGlobalRows 里 sign 行 id='sign'，openBuiltinConfig 可命中）
    expect(one(wrapper, 'chn-mkt-config-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-config-sign').text()).toContain(t('v2.chain.marketConfig'))
  })
})

// ── H9 ────────────────────────────────────────────────────────────────────
describe('H9 — 市场·自定义（listPlugins 的 JAR/GROOVY/GROUP 行）', () => {
  it('三行自定义卡带 plugin_type 原文徽标 + 「管理」跳 v2 编辑器深链 /v2/plugins/editor/{行主键}', async () => {
    const { wrapper, router } = await factory()
    for (const [id, type] of [['groovy-split', 'GROOVY'], ['member-group', 'GROUP'], ['jar-retry', 'JAR']] as const) {
      const card = one(wrapper, `chn-mkt-${id}`)
      expect(card.exists(), `自定义市场卡 chn-mkt-${id}`).toBe(true)
      expect(card.text()).toContain(type)
      expect(one(wrapper, `chn-mkt-manage-${id}`).exists()).toBe(true)
    }
    expect(one(wrapper, 'chn-market').text()).toContain(t('v2.chain.marketCustom'))
    await one(wrapper, 'chn-mkt-manage-groovy-split').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/groovy-split')
  })
})

// ── H10 ───────────────────────────────────────────────────────────────────
describe('H10 — 启停（FcSwitch，disable 需 confirm）', () => {
  it('ENABLED 卡点击 → confirm({ variant:\'danger\' }) + disablePlugin(id) + reload；DISABLED 卡点击 → enablePlugin(id) 无 confirm', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'chn-switch-sign').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.disablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.disablePlugin).toHaveBeenCalledWith('sign')
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)

    await one(wrapper, 'chn-switch-security').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('security')
  })

  it('启停失败 → chn-action-error 显示（文案取 e?.message）', async () => {
    mocks.disablePlugin.mockRejectedValueOnce(new Error('engine push failed'))
    const { wrapper } = await factory()
    await one(wrapper, 'chn-switch-sign').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('engine push failed')
  })
})

// ── H11（S23-U1 改写：排序提交新契约 sortGlobalPlugins(pluginIds)，无相位参）──
describe('H11 — 拖拽排序（chn-card 自带 @dragstart/@drop 可编程入口）', () => {
  it('同 lane reorder：卡 0 拖到卡 1 → sortGlobalPlugins([新序 ids]) 单参全量提交 + 成功 reload', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).toHaveBeenCalledTimes(1)
    // ids = 全 lane 新序（含置灰卡，后端全量提交）；S23-U1：不再有 phase 参数
    expect(mocks.sortGlobalPlugins).toHaveBeenCalledWith(['logging', 'sign', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'])
    expect(mocks.sortGlobalPlugins.mock.calls[0]).toHaveLength(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('排序失败 → reload 回滚（服务端序恢复）+ chn-action-error', async () => {
    mocks.sortGlobalPlugins.mockRejectedValueOnce(new Error('sort rejected'))
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').text()).toContain('sort rejected')
    // 回滚 = 重新拉取服务端全量（initial + rollback reload）
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
  })
})

// ── H12 ───────────────────────────────────────────────────────────────────
describe('H12 — loadEpoch 竞态', () => {
  it('慢 retry 挂起期间再点 retry（快）→ 快的生效；慢的后到不覆盖最新数据', async () => {
    // call#1 失败 → 错误态；call#2 慢（挂起）；call#3 快
    mocks.listPlugins.mockRejectedValueOnce(new Error('first down'))
    let resolveSlow!: (v: unknown) => void
    mocks.listPlugins.mockImplementationOnce(() => new Promise((r) => { resolveSlow = r }))
    const FAST_B = [makePlugin({ plugin_id: 'fresh-one', plugin_name: '新数据', sort_order: 1 })]
    mocks.listPlugins.mockImplementationOnce(() => Promise.resolve(pageOf(FAST_B.map((r) => ({ ...r })))))
    // 取数分支随迁：全局页/全量页都回 fresh-one / stale-one（mockImplementationOnce 逐次消费）
    const { wrapper } = await factory()
    await flushPromises()
    expect(one(wrapper, 'chn-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(false)

    await one(wrapper, 'chn-retry').trigger('click') // load#2 慢，挂起
    await flushPromises()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    // retry 挂起期间保持可点（契约见头注 chn-retry 行）
    expect(one(wrapper, 'chn-retry').exists()).toBe(true)

    await one(wrapper, 'chn-retry').trigger('click') // load#3 快，立即生效
    await flushPromises()
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual(['fresh-one'])

    resolveSlow(pageOf([makePlugin({ plugin_id: 'stale-one', plugin_name: '陈旧数据', sort_order: 1 })]))
    await flushPromises()
    // 陈旧响应后到，不得覆盖最新数据
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual(['fresh-one'])
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
  })
})

// ── H13 ───────────────────────────────────────────────────────────────────
describe('H13 — 只读权限（canEdit(\'plugin\')=false）', () => {
  it('启停开关与安装钮不渲染；卡片不可拖（draggable≠true），dragstart/drop 不触发排序；市场与管理入口只读保留', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-mkt-install-"]').exists()).toBe(false)
    const card = one(wrapper, 'chn-card-sign')
    expect(card.exists()).toBe(true)
    expect(card.attributes('draggable')).not.toBe('true')
    await card.trigger('dragstart')
    await one(wrapper, 'chn-card-tracing').trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
    // 只读视图保留：泳道 + 市场 + 管理跳转（只读导航不受 canEdit 限制）
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
    expect(one(wrapper, 'chn-mkt-jwt').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-manage-jar-retry').exists()).toBe(true)
  })
})

// ── H14（S23-U1 改写：全局视图只有全局泳道带可点占位）───────────────────────
describe('H14 — 泳道「从市场添加」可点占位（S14-1）', () => {
  it('S23-U1: 全局视图可编辑泳道（global）渲染可点占位 chn-add-global；路由泳道（不渲染）无占位', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-add-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-add-global').text()).toContain(t('v2.chain.addFromMarket'))
    // S23-U1：路由泳道在全局视图不渲染 → 无占位
    expect(one(wrapper, 'chn-add-route').exists()).toBe(false)
  })
})

// ── H15 ───────────────────────────────────────────────────────────────────
describe('H15 — 加载失败与重试', () => {
  it('listPlugins reject → chn-error（loadFailed）+ chn-retry + 泳道不渲染；点重试重发成功后恢复', async () => {
    mocks.listPlugins.mockRejectedValueOnce(new Error('plugins down'))
    const { wrapper } = await factory()
    const err = one(wrapper, 'chn-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.chain.loadFailed'))
    expect(one(wrapper, 'chn-retry').text()).toContain(t('v2.chain.retry'))
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(false)
    await one(wrapper, 'chn-retry').trigger('click')
    await flushPromises()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(true)
  })
})

// ── H16（S23-U1 改写：路由视图 = 全局（锁定）+ 路由 + 转发）─────────────────
describe('H16 — scope tab（路由级视图三泳道）', () => {
  it('全局 tab 激活（data-active="true"）+ 路由级 tab 存在未激活；点击路由级后 chn-lane-global 在场且锁定（chn-lane-locked-global）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-tabs').exists()).toBe(true)
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').text()).toContain(t('v2.chain.scopeGlobal'))
    const routeTab = one(wrapper, 'chn-scope-route')
    expect(routeTab.exists()).toBe(true)
    expect(routeTab.attributes('data-active')).not.toBe('true')
    await routeTab.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // S23-U1：路由视图下全局泳道根 testid 仍为 chn-lane-global，锁定 testid 挂泳道头
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-locked-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-route').exists()).toBe(true)
  })
})

// ── H17 ───────────────────────────────────────────────────────────────────
describe('H17 — SDK-only 与 375 横滚', () => {
  it('SDK-only：源码无 <el- 直用（铁律 2）；template 块无 CJK（文案一律 t()）', () => {
    expect(readSource()).not.toMatch(/<el-/)
    expect(readTemplate()).not.toMatch(/[\u4e00-\u9fff\u3000-\u303f\uff01-\uff5e]/)
  })

  it('chn-scroll 横滚容器包住泳道 + 源码 overflow-x:auto（jsdom 无法实测 scrollWidth）', async () => {
    const { wrapper } = await factory()
    const scroller = one(wrapper, 'chn-scroll')
    expect(scroller.exists()).toBe(true)
    expect(scroller.find('[data-testid="chn-lane-global"]').exists()).toBe(true)
    expect(scroller.find('[data-testid="chn-lane-forward"]').exists()).toBe(true)
    expect(readSource()).toMatch(/overflow-x:\s*auto/)
  })
})

// ── H18 ───────────────────────────────────────────────────────────────────
describe('H18 — 模板无造数文案（缺口不造数）', () => {
  it('template 块无 p95 / 实例 / QPS 剩余 / 合计开销 / 硬编码耗时数字', () => {
    const template = readTemplate()
    expect(template).not.toMatch(/p95/i)
    expect(template).not.toMatch(/实例/)
    expect(template).not.toMatch(/QPS\s*剩余/)
    expect(template).not.toMatch(/合计开销/)
    expect(template).not.toMatch(/\d+(?:\.\d+)?\s*ms/)
  })
})

// ═══════════════ S23-U1 新增段：阶段徽章 / 洋葱提示 / 旧行为绝迹 ═══════════════

describe('S23-U1-G — 卡片阶段徽章（目录 stages 派生：前置/后置/前后；目录缺失不渲染）', () => {
  it('["PRE"]→前置（sign）、["POST"]→后置（security）、["PRE","POST"]→前后（logging）；目录缺失（tracing）与自定义行（groovy-split/member-group/jar-retry）无徽章', async () => {
    const { wrapper } = await factory()
    const badge = (id: string) => one(wrapper, `chn-stage-${id}`)
    // 徽章 testid 与卡片 testid 同源（id = 全局行 id）
    expect(badge('sign').exists()).toBe(true)
    expect(badge('sign').text()).toContain(t('v2.chain.stagePre'))
    expect(badge('security').exists()).toBe(true)
    expect(badge('security').text()).toContain(t('v2.chain.stagePost'))
    expect(badge('logging').exists()).toBe(true)
    expect(badge('logging').text()).toContain(t('v2.chain.stageAround'))
    // tracing 不在目录 → 缺口不造数
    expect(badge('tracing').exists()).toBe(false)
    // 自定义（JAR/GROOVY/GROUP）不在目录 → 无徽章
    expect(badge('groovy-split').exists()).toBe(false)
    expect(badge('member-group').exists()).toBe(false)
    expect(badge('jar-retry').exists()).toBe(false)
  })

  it('非 PRE/POST 形态（如运行态目录异常下发 ["AROUND"]）不渲染徽章（缺口不造数，不误标后置）', async () => {
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('odd', { plugin_name: '异常阶段插件', stages: ['AROUND' as 'PRE'], description: 'bad stages' })
    ])
    mockS14ListPlugins(
      [makePlugin({ plugin_id: 'odd', plugin_name: '异常阶段插件', sort_order: 1 })],
      routeBoundRows()
    )
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-card-odd').exists()).toBe(true)
    expect(one(wrapper, 'chn-stage-odd').exists()).toBe(false)
  })

  it('绑定卡徽章：testid = binding_id（与卡片同源），按底层行 plugin_id 查目录；目录缺失的绑定无徽章', async () => {
    // 910 → 底层行 820（plugin_id rt-jwt，目录 ["PRE","POST"] → 前后）；911 → 底层行 82（不在目录 → 无）
    mockS14ListPlugins(defaultGlobalRows(), [
      { ...makePlugin({ plugin_id: 'rt-jwt', plugin_name: '路由JWT校验', scope: 'ROUTE', sort_order: 1 }), id: '820' },
      ...routeBoundRows().filter((r) => r.plugin_id !== '81')
    ])
    mocks.listBindings.mockResolvedValue([
      { binding_id: '910', route_id: '5001', plugin_id: '820', plugin_name: '路由JWT校验', sort_order: 1, binding_config: '{}' },
      { binding_id: '911', route_id: '5001', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 2, binding_config: '{}' }
    ])
    mocks.listBuiltinTypes.mockResolvedValue([
      ...defaultBuiltinTypes(),
      makeBuiltinType('rt-jwt', { plugin_name: '路由JWT校验', stages: ['PRE', 'POST'], description: 'route jwt' })
    ])
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expect(one(wrapper, 'chn-stage-910').exists()).toBe(true)
    expect(one(wrapper, 'chn-stage-910').text()).toContain(t('v2.chain.stageAround'))
    expect(one(wrapper, 'chn-stage-911').exists()).toBe(false)
  })
})

describe('S23-U1-H — 单链洋葱提示（chn-onion-hint，泳道图上方）', () => {
  it('存在且渲染 locale 原文；zh 钉住「自上而下/自下而上/先处理请求、后处理响应」，en 同义（top-down/bottom-up）', async () => {
    const { wrapper } = await factory()
    const hint = one(wrapper, 'chn-onion-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(String(dig(zhCN, 'v2.chain.onionHint')))
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('自上而下')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('自下而上')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('先处理请求')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('后处理响应')
    expect(String(dig(enUS, 'v2.chain.onionHint'))).toMatch(/top-down/i)
    expect(String(dig(enUS, 'v2.chain.onionHint'))).toMatch(/bottom-up/i)
  })

  it('位于泳道图上方：chn-scroll 内、SCG 请求方向细条之前', async () => {
    const { wrapper } = await factory()
    const scroll = one(wrapper, 'chn-scroll')
    expect(scroll.exists()).toBe(true)
    const children = Array.from((scroll.element as HTMLElement).children)
    const idxHint = children.findIndex((el) => (el as HTMLElement).getAttribute('data-testid') === 'chn-onion-hint')
    const idxReq = children.findIndex((el) => (el as HTMLElement).getAttribute('data-testid') === 'chn-scg-req')
    expect(idxHint).toBeGreaterThanOrEqual(0)
    expect(idxReq).toBeGreaterThan(idxHint)
  })
})

describe('S23-U1-J — 旧行为绝迹（源码 grep：无相位泳道、无相位字段引用）', () => {
  it('Chain.vue 不再出现 chn-lane-pre-*/chn-lane-post-* 与相位字段', () => {
    expect(readSource()).not.toMatch(/chn-lane-(pre|post)-/)
    expect(readSource()).not.toMatch(new RegExp('plugin' + '_phase'))
  })
})

// ═══════════════ S10b：路由级 scope（选择器/绑定泳道/排序/join）═══════════════

/** RouteNode fixture（Long→String 下 id 为字符串；嵌入 plugins/children 本步不用） */
function makeRouteNode(f: { id: string; route_name: string; route_type?: 'DISPATCH' | 'BACKEND'; path?: string }) {
  return {
    id: f.id,
    route_name: f.route_name,
    route_type: f.route_type ?? 'BACKEND',
    path: f.path,
    upstream_url: '',
    status: 'PUBLISHED',
    sort_order: 1,
    remark: '',
    tags: '',
    config_version: '7',
    created_at: 1793750400000,
    updated_at: 1793750400000,
    plugins: [] as unknown[],
    children: [] as unknown[]
  }
}

function defaultRoutes() {
  return [
    makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' }),
    makeRouteNode({ id: '5003', route_name: '商品服务', path: '/api/p/**' })
  ]
}

/** 绑定行（S23 契约：{binding_id, route_id, plugin_id, plugin_name, sort_order, binding_config}；
 *  plugin_id = gw_plugin 行主键，行模型无相位字段） */
function makeBinding(f: { binding_id: string; plugin_id: string; plugin_name: string; sort_order: number }) {
  return {
    binding_id: f.binding_id,
    route_id: '5001',
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name,
    sort_order: f.sort_order,
    binding_config: '{}'
  }
}

/** 5001 的绑定集（单链一条泳道）：901(sort 1) → 903(sort 2，底层行停用) → 902(sort 3)。
 *  903 停用仍居中（不沉尾）——绑定 sort_order 即权威序，状态分桶会与 sortRoutePlugins
 *  全量提交打架（与全局泳道状态分桶规则刻意相反）。
 *  binding_id 用 90x、底层行主键用 8x —— 启停参数一旦传错（binding_id 当行 id）立刻红。 */
function defaultBindings() {
  return [
    makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1 }),
    makeBinding({ binding_id: '903', plugin_id: '83', plugin_name: '路由重试(停用)', sort_order: 2 }),
    makeBinding({ binding_id: '902', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 3 })
  ]
}

/** 绑定卡启停状态 join 源：binding.plugin_id（gw_plugin 行主键）→ 全量 listPlugins（无 scope）行 */
function routeBoundRows() {
  return [
    makePlugin({ plugin_id: '81', plugin_name: '路由JWT校验', scope: 'ROUTE', sort_order: 1 }),
    makePlugin({ plugin_id: '82', plugin_name: '路由日志采样', scope: 'ROUTE', sort_order: 1 }),
    makePlugin({ plugin_id: '83', plugin_name: '路由重试(停用)', scope: 'ROUTE', status: 'DISABLED', sort_order: 0 })
  ]
}

async function enterRouteScope(w: VueWrapper<any>) {
  await one(w, 'chn-scope-route').trigger('click')
  await flushPromises()
}

async function selectRoute(w: VueWrapper<any>, id = '5001') {
  await enterRouteScope(w)
  await one(w, `chn-route-opt-${id}`).trigger('click')
  await flushPromises()
}

const S10B_KEYS = ['routePickerLabel', 'routeSearchPlaceholder', 'routeSelectEmpty', 'routeJoinHint', 'badgeRoute']
  .map((k) => `v2.chain.${k}`)

// ── S10b i18n ─────────────────────────────────────────────────────────────
describe('S10b-i18n — 路由级新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S10B_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── S10b-B1 ───────────────────────────────────────────────────────────────
describe('S10b-B1 — scope 切换与路由选择器（惰性拉取）', () => {
  it('进入路由级：激活态翻转 + 选择器/join 提示渲染 + WIP 占位退场 + listRoutes 惰性首拉', async () => {
    const { wrapper } = await factory()
    // 全局 scope：选择器不渲染、路由清单不拉
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(true)
    expect(one(wrapper, 'chn-join-hint').exists()).toBe(true)
    // S10a 的 routeScopeWip 占位在 S10b 实装后退场（key 留在 locale 供既有 it.each）
    expect(one(wrapper, 'chn-page').text()).not.toContain(t('v2.chain.routeScopeWip'))
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
  })

  it('路由级切回全局：全局 tab 复活 + 选择器退场 + 全局泳道保持全局内容', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    await one(wrapper, 'chn-scope-global').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
  })
})

// ── S10b-B2 ───────────────────────────────────────────────────────────────
describe('S10b-B2 — 路由搜索与选中', () => {
  it('搜索按 route_name/path 客户端过滤、清空恢复；选项行含名称与路径', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-5002', 'chn-route-opt-5003'])
    expect(one(wrapper, 'chn-route-opt-5001').text()).toContain('用户服务分发')
    expect(one(wrapper, 'chn-route-opt-5001').text()).toContain('/api/u/**')
    await one(wrapper, 'chn-route-search').setValue('订单')
    expect(optIds()).toEqual(['chn-route-opt-5002'])
    await one(wrapper, 'chn-route-search').setValue('')
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-5002', 'chn-route-opt-5003'])
  })

  it('选中路由：data-selected 标记 + listBindings(route.id) + 路由泳道出现绑定卡 + 空态退场', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(true)
    expect(mocks.listBindings).not.toHaveBeenCalled()
    await one(wrapper, 'chn-route-opt-5001').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-route-opt-5001').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'chn-route-opt-5002').attributes('data-selected')).not.toBe('true')
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledWith('5001')
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(false)
    // S23-U1：绑定全落一条路由泳道（绑定 sort_order 升序）
    expect(laneCards(wrapper, 'chn-lane-route')).toEqual(['901', '903', '902'])
  })
})

// ── S10b-B3（S23-U1 改写：停用绑定卡居中不沉尾，绑定 sort_order 即权威序）─────
describe('S10b-B3 — 绑定卡归位/卡序/徽标', () => {
  it('卡序 = binding sort_order 升序且停用卡不沉尾（903 停用仍居 901/902 之间）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expect(laneCards(wrapper, 'chn-lane-route')).toEqual(['901', '903', '902'])
    const disabled = one(wrapper, 'chn-card-903')
    expect(disabled.attributes('data-state')).toBe('disabled')
    expect(disabled.text()).toContain(t('v2.chain.disabledLabel'))
    expect(one(wrapper, 'chn-card-901').attributes('data-state')).toBe('enabled')
    expect(one(wrapper, 'chn-card-902').attributes('data-state')).toBe('enabled')
  })

  it('S23-U4: 悬空绑定（底层插件行已物理删除 → 后端 plugin_name="" 空串非 null）→ 卡名出「已删除插件 (#<行主键>)」占位，不留空白卡', async () => {
    mocks.listBindings.mockResolvedValue([
      makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1 }),
      // 904：底层行 84 已被物理删除（不在 routeBoundRows join 源里），plugin_name = 空串
      makeBinding({ binding_id: '904', plugin_id: '84', plugin_name: '', sort_order: 2 })
    ])
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expect(laneCards(wrapper, 'chn-lane-route')).toEqual(['901', '904'])
    const name = one(wrapper, 'chn-card-904').find('.pg-name')
    expect(name.exists()).toBe(true)
    expect(name.text(), '空串 plugin_name 必须回退占位文案').toBe(t('v2.chain.deletedPlugin').replace('{id}', '84'))
    // 正常绑定卡名不受影响
    expect(one(wrapper, 'chn-card-901').find('.pg-name').text()).toBe('路由JWT校验')
  })

  it('绑定卡徽标 = badgeRoute（不带 badgeGlobal）；泳道 ×N 计数含停用；chn-add-route 占位沿用', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const card = one(wrapper, 'chn-card-901')
    expect(card.text()).toContain(t('v2.chain.badgeRoute'))
    expect(card.text()).not.toContain(t('v2.chain.badgeGlobal'))
    expect(one(wrapper, 'chn-lane-route').text()).toMatch(/×3/)
    expect(one(wrapper, 'chn-add-route').exists()).toBe(true)
  })
})

// ── S10b-B4（S14-1：绑定卡无开关，「解绑」= confirm(danger) → unbindPlugin → 重拉绑定）──
describe('S10b-B4 — 路由卡「解绑」（S14-1：无开关，confirm(danger) → unbindPlugin → 重拉绑定）', () => {
  it('S14-1: 路由级视图无任何 chn-switch-*；路由卡有 chn-unbind-{binding_id}；点击 → confirm(danger) → unbindPlugin(\'5001\',\'902\')（binding_id）→ 绑定重拉；绝不调 enable/disablePlugin', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    // S14-1：开关全退场（路由卡 + 锁定的全局泳道卡都没有）
    expect(wrapper.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-unbind-902').exists()).toBe(true)
    expect(one(wrapper, 'chn-unbind-902').text()).toContain(t('v2.chain.unbind'))
    mocks.listBindings.mockClear()
    await one(wrapper, 'chn-unbind-902').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.unbindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.unbindPlugin).toHaveBeenCalledWith('5001', '902')
    // S14-1 铁律：解绑绝不触碰底层插件行启停
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    // 成功后重拉绑定
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
  })

  it('S14-1: confirm 拒绝 → unbindPlugin 不调；解绑失败 → chn-action-error 文案取 e?.message', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-unbind-901').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()

    mocks.fcConfirm.mockResolvedValue(true) // 恢复确认通过（同一 mock 供 w2 使用）
    const { wrapper: w2 } = await factory()
    await selectRoute(w2)
    mocks.unbindPlugin.mockRejectedValueOnce(new Error('binding locked'))
    await one(w2, 'chn-unbind-901').trigger('click')
    await flushPromises()
    expect(one(w2, 'chn-action-error').exists()).toBe(true)
    expect(one(w2, 'chn-action-error').text()).toContain('binding locked')
  })
})

// ── S10b-B5（S23-U1 改写：绑定排序提交新契约 sortRoutePlugins(routeId, bindingIds)）──
describe('S10b-B5 — 绑定拖拽排序（sortRoutePlugins，失败回滚）', () => {
  it('卡 903 拖到首位 → sortRoutePlugins(\'5001\', 新序 binding_ids) 双参全量提交 + 成功重拉；不误调 sortGlobalPlugins', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    mocks.listBindings.mockClear()
    const cards = one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]')
    await cards[1].trigger('dragstart')
    await cards[0].trigger('drop')
    await flushPromises()
    expect(mocks.sortRoutePlugins).toHaveBeenCalledTimes(1)
    expect(mocks.sortRoutePlugins).toHaveBeenCalledWith('5001', ['903', '901', '902'])
    expect(mocks.sortRoutePlugins.mock.calls[0]).toHaveLength(2)
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
  })

  it('排序失败 → 重拉回滚（卡序恢复 901→903→902）+ chn-action-error', async () => {
    mocks.sortRoutePlugins.mockRejectedValueOnce(new Error('binding sort rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const cards = one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]')
    await cards[1].trigger('dragstart')
    await cards[0].trigger('drop')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('binding sort rejected')
    expect(laneCards(wrapper, 'chn-lane-route')).toEqual(['901', '903', '902'])
  })
})

// ── S10b-B6（S23-U1 改写：join 语义改单链——路由插件接在全局插件之后，响应反向返回）──
describe('S10b-B6 — join 语义与单链 DOM 序', () => {
  it('chn-join-hint 钉住「响应按相反顺序返回」；路由视图三泳道 DOM 序 全局 → 路由 → 转发', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const hint = one(wrapper, 'chn-join-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.routeJoinHint'))
    // join 语义本体钉在文案里（S23 单链：全局行在前、绑定行在后；响应反向）
    expect(String(dig(zhCN, 'v2.chain.routeJoinHint'))).toContain('全局插件')
    expect(String(dig(zhCN, 'v2.chain.routeJoinHint'))).toContain('相反顺序')
    expect(String(dig(enUS, 'v2.chain.routeJoinHint'))).toMatch(/opposite order/i)
    // S23-U1：三泳道 DOM 序 = 执行外→内序；取 grid 直接子节点（排除泳道头嵌套 testid）
    const lanes = wrapper.findAll('.chain-grid > [data-testid^="chn-lane-"]').map((l) => l.attributes('data-testid'))
    expect(lanes).toEqual(['chn-lane-global', 'chn-lane-route', 'chn-lane-forward'])
  })
})

// ── S10b-B7 ───────────────────────────────────────────────────────────────
describe('S10b-B7 — 未选路由空态', () => {
  it('路由级已激活未选路由：chn-route-empty（routeSelectEmpty）+ 路由泳道无卡 + 不发 listBindings', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(true)
    expect(one(wrapper, 'chn-route-empty').text()).toContain(t('v2.chain.routeSelectEmpty'))
    expect(one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]').length).toBe(0)
    expect(mocks.listBindings).not.toHaveBeenCalled()
  })
})

// ═══════════════ S12：C-1 市场直达钮 + C-5 路由 tab 计数诚实化 ═══════════════

const S12_KEYS = ['marketUploadJar', 'marketNewGroovy'].map((k) => `v2.chain.${k}`)

describe('S12 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S12_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('S12-C1 — 市场头「上传 JAR / 编写 Groovy」直达 v2 编辑器', () => {
  it('两钮落市场区头（marketTitle 同排）+ 文案 i18n（marketUploadJar / marketNewGroovy）', async () => {
    const { wrapper } = await factory()
    const market = one(wrapper, 'chn-market')
    const jar = one(wrapper, 'chn-market-upload-jar')
    const groovy = one(wrapper, 'chn-market-new-groovy')
    expect(jar.exists()).toBe(true)
    expect(groovy.exists()).toBe(true)
    expect(jar.text()).toContain(t('v2.chain.marketUploadJar'))
    expect(groovy.text()).toContain(t('v2.chain.marketNewGroovy'))
    expect(market.find('[data-testid="chn-market-upload-jar"]').exists()).toBe(true)
    expect(market.find('[data-testid="chn-market-new-groovy"]').exists()).toBe(true)
  })

  it('点击 chn-market-upload-jar → /v2/plugins/editor/new?type=JAR', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-market-upload-jar').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/new')
    expect(router.currentRoute.value.query.type).toBe('JAR')
  })

  it('点击 chn-market-new-groovy → /v2/plugins/editor/new?type=GROOVY', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-market-new-groovy').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/new')
    expect(router.currentRoute.value.query.type).toBe('GROOVY')
  })

  it('只读（canEdit=false）恒渲染（只读导航，同 chn-mkt-manage-* 先例）', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-market-upload-jar').exists()).toBe(true)
    expect(one(wrapper, 'chn-market-new-groovy').exists()).toBe(true)
  })
})

describe('S12-C5 — 路由级 tab 计数徽标诚实化（chn-scope-route-count）', () => {
  it('未拉取（全局 scope）→ 徽标不渲染且路由级 tab 文本无数字（不新增前置请求）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(false)
    expect(one(wrapper, 'chn-scope-route').text()).not.toMatch(/\d/)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
  })

  it('惰性拉取成功（3 条路由）→ 徽标 = 路由总数 3；切回全局徽标保留（routesLoaded 不回退）', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const count = one(wrapper, 'chn-scope-route-count')
    expect(count.exists()).toBe(true)
    expect(count.text()).toBe('3')
    await one(wrapper, 'chn-scope-global').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(true)
    expect(one(wrapper, 'chn-scope-route-count').text()).toBe('3')
    // 诚实化不新增前置请求：整个往返只发这一次惰性拉取
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
  })

  it('listRoutes 失败 → 徽标不渲染（数量未知不造数，routesLoaded 仍 false）', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('routes down'))
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(false)
    expect(one(wrapper, 'chn-scope-route').text()).not.toMatch(/\d/)
  })
})

// ═══════════════ P4a-1：v2 编辑器深链反转 + 市场区配置/删除 ═══════════════
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'

/** P4a-1 深链 fixture：行主键（id）≠ plugin_id（S10b 90x/8x 错位先例）——
 *  sign 已装（行主键 7001，config 待配置）、groovy-x / jar-y 自定义卡（7002/7003）。
 *  深链/落库参数一旦错传 plugin_id（'sign'/'groovy-x'）而非行主键立刻红。 */
function p4aGlobalRows() {
  return [
    { ...makePlugin({ plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1 }), id: '7001', config: '{"mode":"strict"}' },
    { ...makePlugin({ plugin_id: 'groovy-x', plugin_name: 'channel-split.groovy', plugin_type: 'GROOVY', sort_order: 2 }), id: '7002' },
    { ...makePlugin({ plugin_id: 'jar-y', plugin_name: 'upstream-retry.jar', plugin_type: 'JAR', sort_order: 3 }), id: '7003' }
  ]
}

/** P4a-1 取数分支：全局页换错位 fixture，路由级 join 分支沿用既有 routeBoundRows */
function mockP4aListPlugins() {
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(p4aGlobalRows().map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(routeBoundRows().map((r) => ({ ...r }))))
  )
}

/** 打开 sign 的配置弹窗（先钉配置钮存在再点，RED 时错误信息可读） */
async function openCfgDialog(w: VueWrapper<any>) {
  expect(one(w, 'chn-mkt-config-sign').exists(), '已装内置卡需有配置钮 chn-mkt-config-sign').toBe(true)
  await one(w, 'chn-mkt-config-sign').trigger('click')
  await flushPromises()
  expect(one(w, 'chn-cfg-dialog').exists(), '点击配置后需渲染 chn-cfg-dialog').toBe(true)
}

const P4A_KEYS = ['marketConfig', 'marketDelete', 'configTitle', 'configInvalid', 'deleteConfirmTitle', 'deleteConfirmText']
  .map((k) => `v2.chain.${k}`)

describe('P4a-1 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(P4A_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('P4a-1-B — 已装内置卡配置钮（渲染边界）', () => {
  it('已装内置卡（sign）渲染 chn-mkt-config-sign；未装卡（jwt）不渲染；只读（canEdit=false）不渲染', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-config-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-config-sign').text()).toContain(t('v2.chain.marketConfig'))
    expect(one(wrapper, 'chn-mkt-config-jwt').exists()).toBe(false)
    mocks.canEdit.mockReturnValue(false)
    const { wrapper: w2 } = await factory()
    expect(one(w2, 'chn-mkt-config-sign').exists()).toBe(false)
  })
})

describe('P4a-1-C — 配置弹窗（FcDialog + PluginDynamicForm 纯 Fc）', () => {
  it('点击配置 → chn-cfg-dialog 渲染 + PluginDynamicForm(:plugin-id=类型 plugin_id, v-model=行 config 解析对象) + 标题 configTitle', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(false)
    await openCfgDialog(wrapper)
    const form = wrapper.findComponent(PluginDynamicForm)
    expect(form.exists()).toBe(true)
    expect(form.props('pluginId')).toBe('sign')
    expect(form.props('modelValue')).toEqual({ mode: 'strict' })
    expect(wrapper.find('.fc-dialog__title').text()).toContain(t('v2.chain.configTitle'))
  })
})

describe('P4a-1-D — 配置保存（validateConfig 先行 → updatePlugin 行主键）', () => {
  it('保存 → validateConfig(\'sign\', JSON 串) 先于 updatePlugin(\'7001\', { config })，成功后弹窗内容退场', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    expect(one(wrapper, 'chn-cfg-save').exists(), '配置弹窗需有保存钮 chn-cfg-save').toBe(true)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(mocks.validateConfig).toHaveBeenCalledTimes(1)
    expect(mocks.validateConfig).toHaveBeenCalledWith('sign', '{"mode":"strict"}')
    // 校验先行于落库（旧 Builtin.saveConfig 语义）
    expect(mocks.validateConfig.mock.invocationCallOrder[0]).toBeLessThan(mocks.updatePlugin.mock.invocationCallOrder[0])
    expect(mocks.updatePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.updatePlugin).toHaveBeenCalledWith('7001', { config: '{"mode":"strict"}' })
    // 成功 → 弹窗内容退场（内容根 v-if 绑选中行）
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(false)
    expect(wrapper.findComponent(PluginDynamicForm).exists()).toBe(false)
  })

  it('validateConfig is_valid=false → chn-cfg-error（error_message 优先）+ 不落库 + 弹窗保持', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockResolvedValue({ is_valid: false, error_message: 'limit 必须 > 0' })
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-cfg-error').text()).toContain('limit 必须 > 0')
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(true)
  })

  it('validateConfig is_valid=false 且无 error_message → 兜底 configInvalid 文案', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockResolvedValue({ is_valid: false })
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').text()).toContain(t('v2.chain.configInvalid'))
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })

  it('validateConfig reject → chn-cfg-error（e.message）+ 不落库', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockRejectedValue(new Error('validator down'))
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').text()).toContain('validator down')
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })

  it('取消（chn-cfg-cancel）→ 不发 validateConfig / updatePlugin', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    expect(one(wrapper, 'chn-cfg-cancel').exists(), '配置弹窗需有取消钮 chn-cfg-cancel').toBe(true)
    await one(wrapper, 'chn-cfg-cancel').trigger('click')
    await flushPromises()
    expect(mocks.validateConfig).not.toHaveBeenCalled()
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })
})

describe('P4a-1-H — 自定义卡删除（confirm(danger) → deletePlugin 行主键 → reload）', () => {
  it('删除钮渲染 + 点击 → confirm({ variant:danger, title:deleteConfirmTitle }) → deletePlugin(\'7002\') → listPlugins 重拉', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    const del = one(wrapper, 'chn-mkt-delete-groovy-x')
    expect(del.exists()).toBe(true)
    expect(del.text()).toContain(t('v2.chain.marketDelete'))
    await del.trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: expect.stringContaining(t('v2.chain.deleteConfirmTitle'))
    }))
    expect(mocks.deletePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.deletePlugin).toHaveBeenCalledWith('7002')
    // reload（全局泳道重拉；初始 1 次 + 删除成功 1 次）
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('confirm 拒绝 → deletePlugin 不调', async () => {
    mockP4aListPlugins()
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists(), '自定义卡需有删除钮 chn-mkt-delete-groovy-x').toBe(true)
    await one(wrapper, 'chn-mkt-delete-groovy-x').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.deletePlugin).not.toHaveBeenCalled()
  })

  it('删除失败 → chn-action-error（e.message）+ 回滚重拉', async () => {
    mockP4aListPlugins()
    mocks.deletePlugin.mockRejectedValueOnce(new Error('plugin in use'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists(), '自定义卡需有删除钮 chn-mkt-delete-groovy-x').toBe(true)
    await one(wrapper, 'chn-mkt-delete-groovy-x').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('plugin in use')
    expect(mocks.deletePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('只读（canEdit=false）删除钮不渲染', async () => {
    mockP4aListPlugins()
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists()).toBe(false)
  })
})

describe('P4a-1-K — 管理钮深链修正（/v2/plugins/editor/{行主键}，行主键≠plugin_id）', () => {
  it('点击 chn-mkt-manage-groovy-x → /v2/plugins/editor/7002（行主键；传 plugin_id \'groovy-x\' 即红）', async () => {
    mockP4aListPlugins()
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-mkt-manage-groovy-x').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/7002')
  })
})

// ═══════════════ S14-1：插件链作用域隔离（锁定泳道 + 单行模型四态选择器）═══════════════

const S14_KEYS = ['scopeRouteHint', 'laneLockedNote', 'unbind', 'unbindConfirm', 'addPickerTitle',
  'pickAdd', 'pickAdded', 'installedTag', 'pickerEmpty', 'pickGlobalTag', 'pickGlobalNote',
  'pickRouteTag', 'pickRouteNote', 'pickScopeNote'].map((k) => `v2.chain.${k}`)

describe('S14-1 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S14_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('addPickerTitle 带命名插值 {lane}（zh/en 同构）', () => {
    expect(String(dig(zhCN, 'v2.chain.addPickerTitle'))).toContain('{lane}')
    expect(String(dig(enUS, 'v2.chain.addPickerTitle'))).toContain('{lane}')
  })
})

// ── S14-L（S23-U1 改写：路由级视图锁定的只有全局泳道一条；路由泳道可编辑）─────
describe('S14-1-L — 路由级视图全局泳道锁定（根 data-locked=true，泳道头 chn-lane-locked-global）', () => {
  it('S23-U1②: 泳道根恒为 chn-lane-global 且 data-locked=true；chn-lane-locked-global 挂在泳道头（锁标旁）；卡片无把手/无开关/不可拖，无「从市场添加」', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    // 根：testid 稳定（换视图不换 testid），锁定语义走 data-locked
    const lane = one(wrapper, 'chn-lane-global')
    expect(lane.exists(), '泳道根 chn-lane-global').toBe(true)
    expect(lane.attributes('data-locked')).toBe('true')
    expect(lane.classes()).toContain('is-locked')
    expect(lane.text()).toContain(t('v2.chain.laneLockedNote'))
    expect(lane.find('[data-testid^="chn-add-"]').exists()).toBe(false)
    // 泳道头：chn-lane-locked-global 挂在 header.lane-h（锁图标旁）
    const head = lane.find('[data-testid="chn-lane-locked-global"]')
    expect(head.exists(), '泳道头 chn-lane-locked-global').toBe(true)
    expect(head.classes()).toContain('lane-h')
    expect(head.text()).toContain(t('v2.chain.laneGlobal'))
    // 只读卡
    const card = lane.find('[data-testid^="chn-card-"]')
    expect(card.exists(), '锁定泳道仍展示全局插件卡（只读）').toBe(true)
    expect(card.attributes('draggable')).not.toBe('true')
    expect(lane.find('.pg-grip').exists()).toBe(false)
    // 全局卡只读展示（defaultGlobalRows 的 sign 在全局泳道）
    expect(lane.find('[data-testid="chn-card-sign"]').exists()).toBe(true)
  })

  it('S23-U1②: 路由泳道不锁定（有把手可拖、有 chn-add-route 添加槽）；锁定全局泳道卡片 dragstart/drop 不触发排序（guard 双保险）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const routeLane = one(wrapper, 'chn-lane-route')
    expect(routeLane.attributes('data-locked')).toBeUndefined()
    expect(routeLane.classes()).not.toContain('is-locked')
    expect(routeLane.find('.pg-grip').exists()).toBe(true)
    expect(routeLane.find('[data-testid="chn-add-route"]').exists()).toBe(true)
    // 锁定泳道拖拽 guard
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
  })
})

// ── S14-E：路由卡「启用」（V-fix：新行落 DISABLED 且本页无开关 → 单侧启用入口）──
describe('S14-1-E — 路由卡「启用」（chn-enable-{binding_id} → enablePlugin(行 id) → 重拉绑定）', () => {
  it('S14-1/V-fix: 底层 DISABLED 的绑定卡（903 → 行 83）有「已停用」tag + chn-enable-903；点击 → enablePlugin(\'83\') → 绑定重拉；不调 bind/unbind/disablePlugin', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const card = one(wrapper, 'chn-card-903')
    expect(card.attributes('data-state')).toBe('disabled')
    expect(card.text()).toContain(t('v2.chain.disabledLabel'))
    const btn = one(wrapper, 'chn-enable-903')
    expect(btn.exists(), '底层停用的路由卡应有启用钮 chn-enable-903').toBe(true)
    expect(btn.text()).toContain(t('common.enable'))
    // ENABLED 底层的绑定卡（901/902）无启用钮
    expect(one(wrapper, 'chn-enable-901').exists()).toBe(false)
    expect(one(wrapper, 'chn-enable-902').exists()).toBe(false)
    mocks.listBindings.mockClear()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('83') // 行主键 targetId，非 binding_id 903
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()
    expect(mocks.disablePlugin).not.toHaveBeenCalled() // 无「停用」侧
    expect(mocks.listBindings).toHaveBeenCalledTimes(1) // refreshRouteData 重拉
  })

  it('S14-1/V-fix: 启用失败 → chn-action-error（e.message）', async () => {
    mocks.enablePlugin.mockRejectedValueOnce(new Error('enable rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-enable-903').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('enable rejected')
  })
})

// ── S14-P：泳道选择器（S23-U1 改写：目录全量不按相位过滤；单行模型四态保留）──
/** S14-P 取数分支：全局页/全量行页都可注入自定义行 */
function mockS14ListPlugins(globalRows: ReturnType<typeof makePlugin>[], allRows: ReturnType<typeof makePlugin>[]) {
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(globalRows.map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(allRows.map((r) => ({ ...r }))))
  )
}

describe('S14-1-P1 — 路由泳道选择器：目录全量（不按相位过滤）+ GLOBAL 行置灰 + 无行 create→bind', () => {
  it('S23-U1④: 点 chn-add-route → 选择器打开（标题带泳道名）列目录全量；GLOBAL 行置灰「全局生效」绝不入绑；无行项「添加」→ createPlugin（payload 六键恰为 plugin_id/plugin_name/plugin_type/scope/status/config）取新行 id → bindPlugin', async () => {
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists(), '选择器弹窗 chn-add-picker').toBe(true)
    // 标题带泳道名（t() helper 不插值，手工替换 {lane}）
    expect(one(wrapper, 'chn-page').text())
      .toContain(String(dig(zhCN, 'v2.chain.addPickerTitle')).replace('{lane}', t('v2.chain.laneRoute')))
    // V-fix：弹窗含作用域/默认停用说明句（pickScopeNote）
    expect(picker.text()).toContain(t('v2.chain.pickScopeNote'))
    // S23-U1④：目录全量（stages=PRE / 双向 / POST 全部在列，不再按相位过滤）
    for (const name of ['JWT 鉴权', '签名校验', 'IP 黑名单', '日志采样', '缓存']) {
      expect(picker.text()).toContain(name)
    }
    // GLOBAL 行（logging）置灰「全局生效」+ 说明句，无添加钮
    const grey = one(wrapper, 'chn-pick-global-logging')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickGlobalTag'))
    expect(picker.text()).toContain(t('v2.chain.pickGlobalNote'))
    expect(one(wrapper, 'chn-pick-logging').exists()).toBe(false)
    // 无行项（cache）点「添加」→ createPlugin（ROUTE 行）→ bindPlugin(新行 id)
    mocks.bindPlugin.mockClear()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'cache', plugin_type: 'BUILTIN', scope: 'ROUTE', status: 'ENABLED', config: '{}' })
    // S23-U1④：新建请求体恰为六键（无相位字段）
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'scope', 'status'])
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '95', binding_config: '{}' })
    // S14-1 铁律：绝不以 GLOBAL 行 id（logging 行）调 bindPlugin
    expect(mocks.bindPlugin).not.toHaveBeenCalledWith('5001', expect.objectContaining({ plugin_id: 'logging' }))
    // 成功后绑定重拉（refreshRouteData）+ 弹窗关闭
    expect(mocks.listBindings).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })

  it('S14-1④: createPlugin 失败 → bindPlugin 不调 + chn-action-error + 弹窗保持', async () => {
    mocks.createPlugin.mockRejectedValueOnce(new Error('plugin id taken'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-action-error').text()).toContain('plugin id taken')
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(true)
  })
})

describe('S14-1-P2/P3 — 路由泳道选择器：既有 ROUTE 行（未绑直绑 / 已绑置灰）', () => {
  /** ROUTE 行 fixture：行主键 820 ≠ plugin_id rt-post（错位防传参） */
  function rtRow(over: Record<string, unknown> = {}) {
    return { ...makePlugin({ plugin_id: 'rt-post', plugin_name: '路由后置插件', scope: 'ROUTE', sort_order: 1 }), id: '820', ...over }
  }
  function mockRtPost(bound: boolean) {
    mockS14ListPlugins(defaultGlobalRows(), [rtRow()])
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('rt-post', { plugin_name: '路由后置插件', stages: ['POST'], description: 'route-scoped post plugin' })
    ])
    mocks.listBindings.mockResolvedValue(bound
      ? [{ binding_id: '910', route_id: '5001', plugin_id: '820', plugin_name: '路由后置插件', sort_order: 1, binding_config: '{}' }]
      : [])
  }

  it('S14-1④: ROUTE 行未绑 →「添加」直接用该行 id（820）bindPlugin，不 createPlugin', async () => {
    mockRtPost(false)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-pick-rt-post').exists()).toBe(true)
    expect(one(wrapper, 'chn-pick-added-rt-post').exists()).toBe(false)
    await one(wrapper, 'chn-pick-rt-post').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '820', binding_config: '{}' })
  })

  it('S14-1④: ROUTE 行已绑当前路由 → 置灰 chn-pick-added-*「已添加」，无添加钮不重绑', async () => {
    mockRtPost(true)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    const grey = one(wrapper, 'chn-pick-added-rt-post')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickAdded'))
    expect(one(wrapper, 'chn-pick-rt-post').exists()).toBe(false)
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
  })
})

describe('S14-1-P4 — 全局泳道选择器：目录全量 + 无行安装 / GLOBAL 行置灰 / ROUTE 行置灰', () => {
  it('S23-U1④: 点 chn-add-global（全局视图）→ 选择器列目录全量（POST/前后也在列）；无行项「添加」= installBuiltin（createPlugin GLOBAL 行、payload 六键恰为 plugin_id/plugin_name/plugin_type/scope/status/config）；GLOBAL 行置灰「已安装」；ROUTE 行置灰「路由级插件」', async () => {
    mockS14ListPlugins(defaultGlobalRows(), [
      ...routeBoundRows(),
      // ROUTE 行的全局泳道形态（种子里即 ROUTE 行）
      makePlugin({ plugin_id: 'rt-pre', plugin_name: '路由级前置', scope: 'ROUTE', sort_order: 5 })
    ])
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('jwt', { plugin_name: 'JWT 鉴权', stages: ['PRE'], description: 'token 校验' }),
      makeBuiltinType('sign', { plugin_name: '签名校验', stages: ['PRE'], description: 'HMAC 签名' }),
      makeBuiltinType('rt-pre', { plugin_name: '路由级前置', stages: ['PRE'], description: 'route-scoped' }),
      makeBuiltinType('logging', { plugin_name: '日志采样', stages: ['PRE', 'POST'], description: '访问日志' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists()).toBe(true)
    // S23-U1④：目录全量（logging 双向半也在列，不再被相位过滤掉）
    expect(picker.text()).toContain('JWT 鉴权')
    expect(picker.text()).toContain('日志采样')
    // GLOBAL 行（sign）置灰「已安装」（installedTag）
    const greyAdded = one(wrapper, 'chn-pick-added-sign')
    expect(greyAdded.exists()).toBe(true)
    expect(greyAdded.text()).toContain(t('v2.chain.installedTag'))
    expect(one(wrapper, 'chn-pick-sign').exists()).toBe(false)
    // ROUTE 行（rt-pre）置灰「路由级插件」+ 说明句，无添加钮
    const greyRoute = one(wrapper, 'chn-pick-route-rt-pre')
    expect(greyRoute.exists()).toBe(true)
    expect(greyRoute.text()).toContain(t('v2.chain.pickRouteTag'))
    expect(picker.text()).toContain(t('v2.chain.pickRouteNote'))
    expect(one(wrapper, 'chn-pick-rt-pre').exists()).toBe(false)
    // 无行项（jwt）点「添加」= installBuiltin：createPlugin GLOBAL 行（payload 六键）+ reload 落泳道
    await one(wrapper, 'chn-pick-jwt').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'jwt', scope: 'GLOBAL' })
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'scope', 'status'])
    // listPlugins 次数 = 挂载全局取数 1 + 打开全局选择器补拉全量行 1（S14-1 判态）+ 安装成功 reload 1
    expect(mocks.listPlugins).toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })
})

describe('S14-1-P5 — 选择器空目录', () => {
  it('S14-1: 目录为空 → pickerEmpty 空态，无任何 pick 行', async () => {
    mocks.listBuiltinTypes.mockResolvedValue([])
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists()).toBe(true)
    expect(picker.text()).toContain(t('v2.chain.pickerEmpty'))
    expect(wrapper.find('[data-testid^="chn-pick-"]').exists()).toBe(false)
  })
})

// ═══════════════ S17-U1 D-4：路由选择器展平 children（子路由可达）═══════════════
/** 带 2 条子路由的路由树（5001 DISPATCH 下挂 6001/6002） */
function s17RoutesWithChildren() {
  return [
    {
      ...makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
      children: [
        makeRouteNode({ id: '6001', route_name: '用户下单', path: '/api/u/order/**' }),
        makeRouteNode({ id: '6002', route_name: '用户查询', path: '/api/u/query/**' })
      ]
    },
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' }),
    makeRouteNode({ id: '5003', route_name: '商品服务', path: '/api/p/**' })
  ]
}

describe('S17-U1 D-4 — 路由选择器含子路由（展平 children）', () => {
  it('有 children 时选项数 = 顶层 + 子（父在前、子紧随）；子 testid 用子路由 id、显示「父 › 子」；点子项拉子路由绑定', async () => {
    mocks.listRoutes.mockResolvedValue(s17RoutesWithChildren())
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    expect(optIds()).toEqual([
      'chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002',
      'chn-route-opt-5002', 'chn-route-opt-5003'
    ])
    expect(one(wrapper, 'chn-route-opt-6001').text()).toContain('用户服务分发 › 用户下单')
    expect(one(wrapper, 'chn-route-opt-6001').text()).toContain('/api/u/order/**')
    // 顶层选项保持原名直显（无「›」链名前缀）
    expect(one(wrapper, 'chn-route-opt-5001').text()).not.toContain('›')
    // 子路由可进路由级链视图：点击子项 → listBindings(子 id) + 选中标记
    await one(wrapper, 'chn-route-opt-6001').trigger('click')
    await flushPromises()
    expect(mocks.listBindings).toHaveBeenCalledWith('6001')
    expect(one(wrapper, 'chn-route-opt-6001').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'chn-route-opt-5001').attributes('data-selected')).not.toBe('true')
  })

  it('搜索同时匹配父名与子名：搜父名出父 + 全部子；搜子名只出该子；清空恢复', async () => {
    mocks.listRoutes.mockResolvedValue(s17RoutesWithChildren())
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    await one(wrapper, 'chn-route-search').setValue('用户服务分发')
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002'])
    await one(wrapper, 'chn-route-search').setValue('用户下单')
    expect(optIds()).toEqual(['chn-route-opt-6001'])
    await one(wrapper, 'chn-route-search').setValue('')
    expect(optIds()).toEqual([
      'chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002',
      'chn-route-opt-5002', 'chn-route-opt-5003'
    ])
  })
})
