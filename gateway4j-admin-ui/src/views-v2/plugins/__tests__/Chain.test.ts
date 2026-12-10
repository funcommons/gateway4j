/**
 * S10a-T：v2 插件链页测试。S24-U2（契约 §16.7 插件位置模型）按「共享段 = 位置」目标模型
 * 改写本文件：行 = 定义；位置 = 共享段（route_id IS NULL 的绑定行，GET /v1/plugins/global-chain）
 * 或路由段（绑定到某条路由）；一条链 = 共享段 → 路由段 → 转发；同一插件在路由段出现就覆盖
 * 共享段里的同名位置（配置与位置都以路由段为准）。历史脉络：S10a-C 建页 → S14-1 作用域隔离
 * → S23-U1 单链洋葱 → S24-U2 位置模型。
 *
 * ══════════ S24-U2-T 改写清单（旧行为不再成立，逐条列出）══════════
 * 契约：docs/ui-v2/实施契约.md §16.7「目标模型」2/3/4/8 +「线上契约」表「共享段」/
 * 「GET /v1/routes/{id}/plugins」两行 +「链页」段。
 *   1. 全局泳道取数 = listGlobalChain()（共享段位置行），不再是 listPlugins({scope:'GLOBAL'})；
 *      卡片从 SharedChainItem 派生：卡片 testid = 定义行主键（item.plugin_id），写接口参数
 *      = 位置行 binding_id —— 两者刻意错位，传错即红
 *   2. 阶段徽章改直接用位置行内联 stages（B2b 下发；自定义 → [] 不渲染），共享段卡不再查目录；
 *      路由段卡仍按底层行 plugin_id 查目录（GET /v1/routes/{id}/plugins 不下发 stages）
 *   3. 排序提交新契约：共享段 sortGlobalChain(binding_ids 全量)；路由段 sortRoutePlugins 不变；
 *      旧 sortGlobalPlugins（Deprecated 别名）前端导出随本票拆除
 *   4. 新增：位置配置弹窗 chn-placecfg-*（覆盖配置 JSON + 生效配置只读；共享段
 *      updateGlobalPlacement / 路由段 updateBinding）、移出共享段 chn-remove-*（只删位置不动定义）、
 *      被覆盖标记 chn-overridden-* + data-overridden（路由视图下共享段卡被同名路由段绑定覆盖）
 *   5. 选择器四态改写：废除 chn-pick-global-（原「全局生效不可绑」）与 chn-pick-route-
 *      （原「ROUTE 行不可加全局」）；共享段选择器对已绑路由的定义仍可「添加」= placeGlobal；
 *      路由段选择器对共享段定义显示「绑定即覆盖」态 chn-pick-override-*（可点，文案
 *      「绑定（覆盖共享段）」= bindPlugin）；createPlugin 请求体不带 scope/sort_order
 *   6. 文案改位置模型口径：laneGlobal=共享段（所有路由）/laneRoute=路由段/badgeGlobal=共享段/
 *      badgeRoute=路由段/scopeGlobal=共享段/scopeRoute=按路由；onionHint/joinHint/
 *      laneLockedNote/scopeRouteHint/pickScopeNote 同步；删 pickGlobalTag/pickGlobalNote/
 *      pickRouteTag/pickRouteNote/routeScopeWip
 *   7. GET /v1/routes/{id}/plugins 行新增 effective_config（位置配置弹窗回显用）
 * 既有用例除上述点外一字未动（含 P4a-1 / S12 / S17 段的断言本体）。
 *
 * ── 数据源（现行事实，S24 位置模型）────────────────────────────────────────
 * ① 共享段泳道数据 = listGlobalChain()（含 DISABLED 定义，sort 升序）。
 * ② 路由泳道数据 = listBindings(routeId)（绑定行 {binding_id, route_id, plugin_id, plugin_name,
 *    sort_order, binding_config, effective_config}；plugin_id = gw_plugin 行主键）。
 * ③ 全量定义行 = listPlugins()（无 scope；市场区自定义行 / 已装判定 / 配置弹窗 / 选择器判态
 *    / runtime 徽标与 stats 的类型 join 共用这一份）。
 * ④ 缺口不造数：stats 仅引擎上报计数（Long→String 原样字符串）；位置行 stages=[] 不渲染徽章。
 * ⑤ 无「保存编排」两段式：启停 + 排序 + 位置写操作即时落库并经配置同步生效。
 * ⑥ 拖拽 = 手写 HTML5 DnD（jsdom 直接 trigger dragstart/drop）。
 *
 * ── API mock 面（vi.mock('@/api/plugins') / '@/api/routes'）──
 * listGlobalChain / listPlugins / listBuiltinTypes / enablePlugin / disablePlugin /
 * sortGlobalChain / placeGlobal / updateGlobalPlacement / removeGlobalPlacement /
 * createPlugin / getRuntimeStatus / updatePlugin / deletePlugin / validateConfig /
 * getBuiltinSchema ＋ listRoutes / listBindings / bindPlugin / unbindPlugin /
 * updateBinding / sortRoutePlugins
 *
 * ── DOM 契约（data-testid 前缀 chn-，全表）────────────────────────────────
 * chn-page / chn-error / chn-retry / chn-action-error
 * chn-scope-tabs / chn-scope-global / chn-scope-route / chn-scope-route-count
 * chn-scope-route-hint（全局视图作用域提示句）
 * chn-onion-hint（位置模型单链洋葱一句话，泳道图上方）
 * chn-scroll（横滚容器，包住洋葱提示 + SCG 细条 + 泳道 grid）
 * chn-lane-global / chn-lane-route / chn-lane-forward（三泳道，DOM 序 = 执行序；
 *   路由泳道仅路由视图渲染；路由视图下共享段泳道锁定：根 data-locked="true" +
 *   泳道头 chn-lane-locked-global）
 * chn-forward-card（静态转发卡）
 * chn-card-<定义行主键|binding_id> / chn-switch-<定义行主键>（定义总开关）/
 *   chn-unbind-<binding_id> / chn-enable-<binding_id> / chn-runtime-<定义行主键> /
 *   chn-stats-<定义行主键> / chn-stage-<定义行主键|binding_id>
 * chn-placecfg-<定义行主键|binding_id> / chn-placecfg-dialog / chn-placecfg-input /
 *   chn-placecfg-error / chn-placecfg-effective / chn-placecfg-cancel / chn-placecfg-save
 * chn-remove-<定义行主键>（移出共享段）
 * chn-overridden-<定义行主键>（路由视图共享段卡被覆盖标签；卡片 data-overridden="true"）
 * chn-add-global / chn-add-route（「从市场添加」，锁定泳道无）
 * chn-add-picker / chn-pick-<plugin_id> / chn-pick-override-<plugin_id> /
 *   chn-pick-added-<plugin_id>（chn-pick-global- / chn-pick-route- 已废除）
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

// dig: 按点路径取 locale 值；undefined = key 缺失（参照 Publish.test.ts / DecisionTree.test.ts）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// S24-U3b：字面 {} 按 vue-i18n 字面量插值转义为 {'{}'}；本助手把转义还原成运行时渲染
// 结果，供「文案在场」断言继续拿 zh 源文案对照（裸 dig 直比会撞上转义语法本身）
const renderedZh = (key: string) => String(dig(zhCN, key)).replace(/\{'([^']*)'\}/g, '$1')

function readSource(): string {
  return fs.readFileSync(path.resolve(__dirname, '../Chain.vue'), 'utf-8')
}
function readTemplate(): string {
  return readSource().match(/<template>[\s\S]*<\/template>/)?.[0] ?? ''
}

// ── fixtures（S24 位置模型：行 = 定义；共享段位置行 plugin_id = 定义行主键）─────────

type DefFixture = {
  plugin_id: string
  id?: string
  plugin_name?: string
  status?: 'ENABLED' | 'DISABLED'
  plugin_type?: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
  config?: string
}

/** gw_plugin 定义行（PluginItem，S24 行模型：无 scope / sort_order；id = 行主键） */
function makeDef(f: DefFixture) {
  return {
    id: f.id ?? f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_id: f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    status: f.status ?? 'ENABLED',
    config: f.config ?? '{}',
    remark: ''
  }
}

/** listPlugins 分页返回形状（Page<PluginItem>，全量定义行） */
function pageOf(records: ReturnType<typeof makeDef>[]) {
  return { records, total: records.length, size: 20, current: 1, pages: 1 }
}

type SharedFixture = {
  binding_id: string
  plugin_id: string
  plugin_name?: string
  plugin_status?: 'ENABLED' | 'DISABLED'
  plugin_type?: string
  sort_order?: number
  binding_config?: string
  effective_config?: string
  stages?: string[]
}

/** 共享段位置行（GET /v1/plugins/global-chain 的 chain 项；plugin_id = 定义行主键） */
function makeShared(f: SharedFixture) {
  return {
    binding_id: f.binding_id,
    route_id: null,
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    plugin_status: f.plugin_status ?? 'ENABLED',
    sort_order: f.sort_order ?? 1,
    binding_config: f.binding_config ?? '{}',
    effective_config: f.effective_config ?? '{}',
    stages: f.stages ?? []
  }
}

/**
 * 默认全量定义行：7 个共享段定义 + 路由段绑定行的定义（81/82/83，行主键即 id）。
 * id 默认取 plugin_id，便于断言；错位防传参由 binding_id（90x/b-*）承担。
 */
function defaultDefs() {
  return [
    makeDef({ plugin_id: 'sign', plugin_name: '签名校验' }),
    makeDef({ plugin_id: 'logging', plugin_name: '日志采样' }),
    makeDef({ plugin_id: 'tracing', plugin_name: '链路追踪' }),
    makeDef({ plugin_id: 'groovy-split', plugin_name: 'channel-split.groovy', plugin_type: 'GROOVY' }),
    makeDef({ plugin_id: 'member-group', plugin_name: '聚合分组', plugin_type: 'GROUP' }),
    makeDef({ plugin_id: 'jar-retry', plugin_name: 'upstream-retry.jar', plugin_type: 'JAR' }),
    makeDef({ plugin_id: 'security', plugin_name: 'IP 黑名单', status: 'DISABLED' }),
    makeDef({ plugin_id: '81', plugin_name: '路由JWT校验' }),
    makeDef({ plugin_id: '82', plugin_name: '路由日志采样' }),
    makeDef({ plugin_id: '83', plugin_name: '路由重试(停用)', status: 'DISABLED' })
  ]
}

/**
 * 默认共享段（单链共享段泳道，全状态含 DISABLED）：
 * ENABLED 按 sort_order 升序在前 = b-sign(1) → b-logging(2) → b-tracing(3) → b-groovy(4) →
 * b-group(5) → b-jar(6)；security（DISABLED，sort_order=0 更小）置灰排尾 —— 证明
 * 「停用排尾」是状态分桶而非 sort_order 数值序。stages 内联（B2b 契约）；tracing 不带 stages
 * → 徽章缺口；groovy/group/jar 自定义 stages=[] 不渲染。
 */
function defaultSharedChain() {
  return [
    makeShared({ binding_id: 'b-sign', plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1, stages: ['PRE'] }),
    makeShared({ binding_id: 'b-logging', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 2, stages: ['PRE', 'POST'] }),
    makeShared({ binding_id: 'b-tracing', plugin_id: 'tracing', plugin_name: '链路追踪', sort_order: 3 }),
    makeShared({ binding_id: 'b-groovy', plugin_id: 'groovy-split', plugin_name: 'channel-split.groovy', plugin_type: 'GROOVY', sort_order: 4 }),
    makeShared({ binding_id: 'b-group', plugin_id: 'member-group', plugin_name: '聚合分组', plugin_type: 'GROUP', sort_order: 5 }),
    makeShared({ binding_id: 'b-jar', plugin_id: 'jar-retry', plugin_name: 'upstream-retry.jar', plugin_type: 'JAR', sort_order: 6 }),
    makeShared({ binding_id: 'b-security', plugin_id: 'security', plugin_name: 'IP 黑名单', plugin_status: 'DISABLED', sort_order: 0, stages: ['POST'] })
  ]
}

/** BuiltinTypeMeta（目录项：stages 数组） */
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

/** 默认内置类型（三态齐备）：security 组 jwt/sign/security、observability logging、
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
  mocks.listGlobalChain.mockReset().mockImplementation(() => Promise.resolve({ chain: defaultSharedChain().map((r) => ({ ...r })) }))
  mocks.listPlugins.mockReset().mockImplementation(() => Promise.resolve(pageOf(defaultDefs().map((r) => ({ ...r })))))
  mocks.listBuiltinTypes.mockReset().mockImplementation(() => Promise.resolve(defaultBuiltinTypes()))
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalChain.mockReset().mockResolvedValue({})
  mocks.placeGlobal.mockReset().mockResolvedValue({})
  mocks.updateGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.removeGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.getRuntimeStatus.mockReset().mockImplementation(() => Promise.resolve(makeRuntimeStatus()))
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

beforeEach(() => {
  mocks.listRoutes.mockReset().mockImplementation(() => Promise.resolve(defaultRoutes().map((r) => ({ ...r }))))
  mocks.listBindings.mockReset().mockImplementation(() => Promise.resolve(defaultBindings().map((b) => ({ ...b }))))
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.updateBinding.mockReset().mockResolvedValue({})
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.deletePlugin.mockReset().mockResolvedValue({})
  mocks.validateConfig.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue({})
})

const KEYS = ['subtitle', 'scopeGlobal', 'scopeRoute',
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

// ═══════════════ S24-U2：i18n 位置模型口径钉（双语语义）═══════════════════════

const S24_KEYS = ['overriddenTag', 'overriddenNote', 'placeCfg', 'placeCfgTitle', 'placeCfgHint', 'placeCfgInput',
  'placeCfgEffective', 'placeCfgInvalid', 'removeShared', 'removeSharedConfirmTitle',
  'removeSharedConfirmText', 'pickOverrideTag', 'pickOverrideAdd'].map((k) => `v2.chain.${k}`)

describe('S24-U2-i18n — 位置模型新增 key 双语存在（铁律 6）', () => {
  it.each(S24_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('位置模型口径：laneGlobal=共享段（所有路由）/laneRoute=路由段/页签=共享段·按路由/徽章=共享段·路由段（zh/en）', () => {
    expect(String(dig(zhCN, 'v2.chain.laneGlobal'))).toContain('共享段（所有路由）')
    expect(String(dig(enUS, 'v2.chain.laneGlobal'))).toContain('Shared segment (all routes)')
    expect(String(dig(zhCN, 'v2.chain.laneRoute'))).toContain('路由段')
    expect(String(dig(enUS, 'v2.chain.laneRoute'))).toContain('Route segment')
    expect(String(dig(zhCN, 'v2.chain.scopeGlobal'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.chain.scopeRoute'))).toContain('按路由')
    expect(String(dig(zhCN, 'v2.chain.badgeGlobal'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.chain.badgeRoute'))).toContain('路由段')
    expect(String(dig(zhCN, 'v2.chain.subtitle'))).toContain('共享段')
    // 旧 scope 口径绝迹
    expect(String(dig(zhCN, 'v2.chain.laneGlobal'))).not.toContain('全局插件')
    expect(dig(zhCN, 'v2.chain.pickGlobalTag')).toBeUndefined()
    expect(dig(zhCN, 'v2.chain.pickRouteTag')).toBeUndefined()
    expect(dig(zhCN, 'v2.chain.routeScopeWip')).toBeUndefined()
    expect(dig(enUS, 'v2.chain.pickGlobalTag')).toBeUndefined()
    expect(dig(enUS, 'v2.chain.routeScopeWip')).toBeUndefined()
  })

  it('placeCfgTitle 带 {name} 插值（zh/en 同构）', () => {
    expect(String(dig(zhCN, 'v2.chain.placeCfgTitle'))).toContain('{name}')
    expect(String(dig(enUS, 'v2.chain.placeCfgTitle'))).toContain('{name}')
  })
})

// ── H2（S24-U2 改写：共享段取数 = listGlobalChain，卡片 testid = 定义行主键）────
describe('H2 — 泳道列序（DOM 顺序 = 执行顺序；S24 位置模型三泳道）', () => {
  it('S24-U2: 全局视图两条固定顺序 共享段 → 转发；取数走 listGlobalChain（不再 listPlugins scope=GLOBAL）；卡片 testid = 定义行主键', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // 数据源 = listGlobalChain()；listPlugins 全量定义行不带 scope
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledWith({ page: 1, pageSize: 200 })
    const scopeArg = mocks.listPlugins.mock.calls[0][0] as Record<string, unknown>
    expect('scope' in scopeArg, 'listPlugins 不再带 scope 形参').toBe(false)
    const lanes = wrapper.findAll('.chain-grid > [data-testid^="chn-lane-"]').map((l) => l.attributes('data-testid'))
    expect(lanes).toEqual(['chn-lane-global', 'chn-lane-forward'])
    // 泳道头标签走 i18n（共享段（所有路由） / 转发）
    expect(one(wrapper, 'chn-lane-global').text()).toContain(t('v2.chain.laneGlobal'))
    expect(one(wrapper, 'chn-lane-forward').text()).toContain(t('v2.chain.laneForward'))
    // 路由泳道在全局视图不渲染
    expect(one(wrapper, 'chn-lane-route').exists()).toBe(false)
    // 卡片 testid = 定义行主键（SharedChainItem.plugin_id）
    expect(one(wrapper, 'chn-card-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-card-sign').text()).toContain('签名校验')
    // 作用域切换器下的提示句
    const hint = one(wrapper, 'chn-scope-route-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.scopeRouteHint'))
    // 无「保存编排」两段式，只有一句如实 syncHint
    expect(one(wrapper, 'chn-page').text()).toContain(t('v2.chain.syncHint'))
  })
})

// ── H3（共享段泳道单链顺序 = ENABLED sort 升序在前）─────────────────────────
describe('H3 — 共享段泳道单链顺序（ENABLED sort 升序在前）', () => {
  it('全部共享段位置落同一条泳道（testid = 定义行主键），ENABLED 按 sort_order 升序（DISABLED 沉尾属 H4 断言）', async () => {
    const { wrapper } = await factory()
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
  it('共享段泳道 ×7（含停用卡）；泳道区无 p95 / 无耗时数字', async () => {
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
    // 已装内置（sign 有定义行）→「已安装」tag；未装（jwt）无 tag
    const tag = one(wrapper, 'chn-mkt-installed-sign')
    expect(tag.exists()).toBe(true)
    expect(tag.text()).toContain(t('v2.chain.installedTag'))
    expect(one(wrapper, 'chn-mkt-installed-jwt').exists()).toBe(false)
    // 「配置」保留（defaultDefs 里 sign 行 id='sign'，openBuiltinConfig 可命中）
    expect(one(wrapper, 'chn-mkt-config-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-config-sign').text()).toContain(t('v2.chain.marketConfig'))
  })
})

// ── H9 ────────────────────────────────────────────────────────────────────
describe('H9 — 市场·自定义（listPlugins 全量定义行的 JAR/GROOVY/GROUP 行）', () => {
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

// ── H10（S24-U2：启停仍是定义总开关，reload 走 listGlobalChain）─────────────
describe('H10 — 启停（FcSwitch = 定义总开关，disable 需 confirm）', () => {
  it('ENABLED 卡点击 → confirm({ variant:\'danger\' }) + disablePlugin(定义行主键) + 重拉共享段；DISABLED 卡点击 → enablePlugin(定义行主键) 无 confirm', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'chn-switch-sign').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.disablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.disablePlugin).toHaveBeenCalledWith('sign')
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    // 成功后重拉：listGlobalChain（初始 1 + reload 1）+ listPlugins 同步
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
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

// ── H11（S24-U2 改写：拖拽提交 sortGlobalChain(binding_ids)，非行主键）──────
describe('H11 — 拖拽排序（chn-card 自带 @dragstart/@drop 可编程入口）', () => {
  it('共享段同 lane reorder：卡 0 拖到卡 1 → sortGlobalChain([新序 binding_ids]) 单参全量提交 + 成功重拉；绝不提交行主键', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).toHaveBeenCalledTimes(1)
    // binding_ids = 全 lane 新序（含置尾的停用卡，后端全量提交）；错交行主键（'sign'…）即红
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith([
      'b-logging', 'b-sign', 'b-tracing', 'b-groovy', 'b-group', 'b-jar', 'b-security'
    ])
    expect(mocks.sortGlobalChain.mock.calls[0]).toHaveLength(1)
    // 成功后重拉共享段 + 定义行
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    // 路由段排序接口不被误调
    expect(mocks.sortRoutePlugins).not.toHaveBeenCalled()
  })

  it('排序失败 → 重拉回滚（服务端序恢复）+ chn-action-error', async () => {
    mocks.sortGlobalChain.mockRejectedValueOnce(new Error('sort rejected'))
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').text()).toContain('sort rejected')
    // 回滚 = 重新拉取服务端全量（initial + rollback reload）
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
  })
})

// ── S25-F1（拖拽落点粗横线：chn-drop-line-{id}；data-pos 与 onDrop 真实落点一致）──
describe('S25-F1 — 拖拽落点粗横线（拖动时可见落点；静止页面无此元素）', () => {
  /** 全局泳道容器 .lane-b（间隙 dragover / 间隙 drop / dragleave 判定的入口） */
  const laneBody = (w: VueWrapper<any>) => one(w, 'chn-lane-global').find('.lane-b')
  /** 页面上任意落点线（「DOM 里不存在这个元素」用整页查，不锚具体卡） */
  const anyLine = (w: VueWrapper<any>) => w.find('[data-testid^="chn-drop-line-"]')

  it('下拖 0→2：线挂目标卡（tracing）下沿 data-pos=after + 原卡 data-dragging/is-dragging；drop 提交新序与线一致（sign 落在 tracing 后）；drop 后线与变淡清除', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[2].trigger('dragover')
    const line = one(wrapper, 'chn-drop-line-tracing')
    expect(line.exists(), '落点线应挂在 tracing 卡内').toBe(true)
    expect(line.attributes('data-pos'), '下拖 0→2 = 目标卡下沿').toBe('after')
    expect(line.attributes('aria-hidden')).toBe('true')
    const src = one(wrapper, 'chn-card-sign')
    expect(src.attributes('data-dragging')).toBe('true')
    expect(src.classes(), '原卡拖拽中变淡').toContain('is-dragging')
    await cards[2].trigger('drop')
    await flushPromises()
    // 线在哪落哪：after tracing = sign 插到 tracing 之后
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith([
      'b-logging', 'b-tracing', 'b-sign', 'b-groovy', 'b-group', 'b-jar', 'b-security'
    ])
    expect(anyLine(wrapper).exists(), 'drop 后线清除').toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBeUndefined()
    expect(one(wrapper, 'chn-card-sign').classes()).not.toContain('is-dragging')
  })

  it('上拖 3→1：线挂目标卡（logging）上沿 data-pos=before；drop 提交新序与线一致（groovy-split 落在 logging 前）', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[3].trigger('dragstart')
    await cards[1].trigger('dragover')
    const line = one(wrapper, 'chn-drop-line-logging')
    expect(line.exists(), '落点线应挂在 logging 卡内').toBe(true)
    expect(line.attributes('data-pos'), '上拖 3→1 = 目标卡上沿').toBe('before')
    await cards[1].trigger('drop')
    await flushPromises()
    // 线在哪落哪：before logging = groovy-split 插到 logging 之前
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith([
      'b-sign', 'b-groovy', 'b-logging', 'b-tracing', 'b-group', 'b-jar', 'b-security'
    ])
    expect(anyLine(wrapper).exists(), 'drop 后线清除').toBe(false)
  })

  it('拖起未悬停 / 悬停自己：线不存在；落点跟手（悬停别卡出现、回到自己又消失）', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    expect(anyLine(wrapper).exists(), 'dragover 之前无落点 → 线不存在').toBe(false)
    await cards[0].trigger('dragover')
    expect(anyLine(wrapper).exists(), '悬停自己 → 无线').toBe(false)
    expect(one(wrapper, 'chn-drop-line-sign').exists()).toBe(false)
    await cards[2].trigger('dragover')
    expect(one(wrapper, 'chn-drop-line-tracing').exists(), '悬停别卡 → 线跟到该卡').toBe(true)
    await cards[0].trigger('dragover')
    expect(anyLine(wrapper).exists(), '回到自己 → 线消失').toBe(false)
  })

  it('dragend（含 Esc 取消）清除：线消失、原卡不再变淡；之后的 drop 兜底不再触发排序', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('dragover')
    expect(one(wrapper, 'chn-drop-line-logging').exists()).toBe(true)
    await cards[0].trigger('dragend')
    expect(anyLine(wrapper).exists(), 'dragend 后线清除').toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBeUndefined()
    expect(one(wrapper, 'chn-card-sign').classes()).not.toContain('is-dragging')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
  })

  it('间隙 dragover 保持上一个落点（线不闪、不换位）；间隙 drop 落在该落点', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('dragover')
    expect(one(wrapper, 'chn-drop-line-logging').attributes('data-pos')).toBe('after')
    // 卡片之间的间隙 = .lane-b 自身收到 dragover：落点保持（不消失）
    await laneBody(wrapper).trigger('dragover')
    const line = one(wrapper, 'chn-drop-line-logging')
    expect(line.exists(), '间隙里线保持上一个落点').toBe(true)
    expect(line.attributes('data-pos'), '保持的不只是「有线」，方位也不变').toBe('after')
    // 间隙里松手 = 落在该落点（sign 落在 logging 后）
    await laneBody(wrapper).trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith([
      'b-logging', 'b-sign', 'b-tracing', 'b-groovy', 'b-group', 'b-jar', 'b-security'
    ])
    expect(anyLine(wrapper).exists()).toBe(false)
  })

  it('dragleave：relatedTarget 仍在泳道容器内（卡片子元素进出）不清落点；真离开只清落点（S25-F1-FV2：来源态保留，原卡仍淡）', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('dragover')
    const body = laneBody(wrapper)
    // 经典坑：光标在卡间 / 卡内子元素间移动都会先冒 dragleave —— relatedTarget 在容器内 = 内部移动
    await body.trigger('dragleave', { relatedTarget: one(wrapper, 'chn-card-tracing').element })
    expect(one(wrapper, 'chn-drop-line-logging').exists(), '容器内移动不闪').toBe(true)
    // relatedTarget 为空（离开窗口 / 落到容器外元素）= 真离开 → 只清落点（线消失）；
    // 来源态（dragFrom/dragLane）保留到 drop/dragend 才清 —— 拖拽还在进行，原卡保持变淡
    await body.trigger('dragleave')
    expect(one(wrapper, 'chn-drop-line-logging').exists(), '离开泳道线消失').toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging'), '原卡保持变淡（拖拽未结束）').toBe('true')
    expect(one(wrapper, 'chn-card-sign').classes(), 'is-dragging 同步保留').toContain('is-dragging')
  })

  it('S25-F1-FV2 越界往返：离开泳道（线消失、原卡仍淡）→ 回来悬停卡线复活 → 松手按复活线提交', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[2].trigger('dragover')
    expect(one(wrapper, 'chn-drop-line-tracing').exists()).toBe(true)
    const body = laneBody(wrapper)
    // 越界：真离开 → 线消失，拖拽态保留（不是「越界即拖拽报废」的回归口径）
    await body.trigger('dragleave')
    expect(anyLine(wrapper).exists(), '离开泳道线消失').toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBe('true')
    // 回到来源泳道悬停别的卡 → 线复活，方位按新落点（0→1 下拖 = after logging）
    await cards[1].trigger('dragover')
    const revived = one(wrapper, 'chn-drop-line-logging')
    expect(revived.exists(), '回来悬停卡线复活').toBe(true)
    expect(revived.attributes('data-pos'), '复活线的方位 = 新落点方位').toBe('after')
    // 松手按复活线提交（sign 落在 logging 后），提交后线与变淡全清
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain, '松手按线所指提交').toHaveBeenCalledTimes(1)
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith([
      'b-logging', 'b-sign', 'b-tracing', 'b-groovy', 'b-group', 'b-jar', 'b-security'
    ])
    expect(anyLine(wrapper).exists()).toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBeUndefined()
  })

  it('S25-F1-FV2 离开后回到间隙：无落点无线，间隙松手不提交且拖拽态全清（drop 终结拖拽）', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('dragover')
    const body = laneBody(wrapper)
    await body.trigger('dragleave') // 真离开：落点清、来源态保留
    await body.trigger('dragover') // 回到间隙：泳道 preventDefault 可落，但无落点 → 线不出现
    expect(anyLine(wrapper).exists(), '间隙无落点无线').toBe(false)
    await body.trigger('drop') // 间隙松手：dropAt=-1 → 不提交；drop 本身终结拖拽 → 全清
    await flushPromises()
    expect(mocks.sortGlobalChain, '无落点松手不提交').not.toHaveBeenCalled()
    expect(anyLine(wrapper).exists()).toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBeUndefined()
  })

  it('S25-F1-FV2 卡片级 dragover 只对来源泳道 preventDefault：锁定泳道卡不 preventDefault 且无线', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const routeCards = one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]')
    await routeCards[0].trigger('dragstart')
    // 路由视图下共享段锁定：其卡上 dragover → handler 早退，不 preventDefault（浏览器示不可落）且无线
    const lockedCard = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')[1].element
    const evtLocked = new Event('dragover', { bubbles: true, cancelable: true })
    lockedCard.dispatchEvent(evtLocked)
    expect(evtLocked.defaultPrevented, '锁定泳道卡不 preventDefault').toBe(false)
    expect(anyLine(wrapper).exists(), '锁定泳道不显示线').toBe(false)
    // 来源泳道（路由段）卡：preventDefault（drop 被允许）且线挂上
    const srcCards = one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]')
    const evtSrc = new Event('dragover', { bubbles: true, cancelable: true })
    srcCards[1].element.dispatchEvent(evtSrc)
    expect(evtSrc.defaultPrevented, '来源泳道卡 preventDefault（可落）').toBe(true)
    await flushPromises() // 裸 dispatch 不像 trigger 自带 nextTick，等 Vue 渲染落点线
    expect(anyLine(wrapper).exists(), '来源泳道卡显示落点线').toBe(true)
    await routeCards[0].trigger('dragend')
    expect(anyLine(wrapper).exists(), 'dragend 后清除').toBe(false)
  })

  it('跨泳道不显示：路由卡拖动悬停共享段（锁定）泳道卡无线；锁定泳道自身 dragstart 被 guard 拦下无线无排序', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const routeCards = one(wrapper, 'chn-lane-route').findAll('[data-testid^="chn-card-"]')
    await routeCards[0].trigger('dragstart')
    // 悬停别的泳道（共享段，路由视图下锁定）的卡 → 不显示线
    await one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')[1].trigger('dragover')
    expect(anyLine(wrapper).exists(), '跨泳道悬停不显示线').toBe(false)
    await routeCards[0].trigger('dragend')
    // 锁定泳道自身：dragstart guard 直接拦下（dragFrom 不落）→ 悬停 / 松手无线无排序
    const lockedCards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await lockedCards[0].trigger('dragstart')
    await lockedCards[1].trigger('dragover')
    expect(anyLine(wrapper).exists(), '锁定泳道拖起无线').toBe(false)
    await lockedCards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
  })

  it('无写权限不显示：canEdit=false 时 dragstart/dragover/drop 全程无线', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('dragover')
    expect(anyLine(wrapper).exists(), '只读用户无线').toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-dragging')).toBeUndefined()
    await laneBody(wrapper).trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
  })
})

// ── H12 ───────────────────────────────────────────────────────────────────
describe('H12 — loadEpoch 竞态', () => {
  it('慢 retry 挂起期间再点 retry（快）→ 快的生效；慢的后到不覆盖最新数据', async () => {
    // call#1 失败 → 错误态；call#2 慢（挂起）；call#3 快
    mocks.listGlobalChain.mockRejectedValueOnce(new Error('first down'))
    let resolveSlow!: (v: unknown) => void
    mocks.listGlobalChain.mockImplementationOnce(() => new Promise((r) => { resolveSlow = r }))
    mocks.listGlobalChain.mockImplementationOnce(() =>
      Promise.resolve({ chain: [makeShared({ binding_id: 'b-fresh', plugin_id: 'fresh-one', plugin_name: '新数据', sort_order: 1 })] })
    )
    const { wrapper } = await factory()
    await flushPromises()
    expect(one(wrapper, 'chn-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(false)

    await one(wrapper, 'chn-retry').trigger('click') // load#2 慢，挂起
    await flushPromises()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    // retry 挂起期间保持可点（契约见头注 chn-retry 行）
    expect(one(wrapper, 'chn-retry').exists()).toBe(true)

    await one(wrapper, 'chn-retry').trigger('click') // load#3 快，立即生效
    await flushPromises()
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual(['fresh-one'])

    resolveSlow({ chain: [makeShared({ binding_id: 'b-stale', plugin_id: 'stale-one', plugin_name: '陈旧数据', sort_order: 1 })] })
    await flushPromises()
    // 陈旧响应后到，不得覆盖最新数据
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual(['fresh-one'])
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
  })
})

// ── H13 ───────────────────────────────────────────────────────────────────
describe('H13 — 只读权限（canEdit(\'plugin\')=false）', () => {
  it('启停开关 / 位置配置 / 移出共享段钮不渲染；卡片不可拖（draggable≠true），dragstart/drop 不触发排序；市场与管理入口只读保留', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-placecfg-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-remove-"]').exists()).toBe(false)
    const card = one(wrapper, 'chn-card-sign')
    expect(card.exists()).toBe(true)
    expect(card.attributes('draggable')).not.toBe('true')
    await card.trigger('dragstart')
    await one(wrapper, 'chn-card-tracing').trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
    // 只读视图保留：泳道 + 市场 + 管理跳转（只读导航不受 canEdit 限制）
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
    expect(one(wrapper, 'chn-mkt-jwt').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-manage-jar-retry').exists()).toBe(true)
  })
})

// ── H14 ───────────────────────────────────────────────────────────────────
describe('H14 — 泳道「从市场添加」可点占位', () => {
  it('全局视图可编辑泳道（global）渲染可点占位 chn-add-global；路由泳道（不渲染）无占位', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-add-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-add-global').text()).toContain(t('v2.chain.addFromMarket'))
    expect(one(wrapper, 'chn-add-route').exists()).toBe(false)
  })
})

// ── H15（S24-U2 改写：失败源 = listGlobalChain）────────────────────────────
describe('H15 — 加载失败与重试', () => {
  it('listGlobalChain reject → chn-error（loadFailed）+ chn-retry + 泳道不渲染；点重试重发成功后恢复', async () => {
    mocks.listGlobalChain.mockRejectedValueOnce(new Error('global chain down'))
    const { wrapper } = await factory()
    const err = one(wrapper, 'chn-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.chain.loadFailed'))
    expect(one(wrapper, 'chn-retry').text()).toContain(t('v2.chain.retry'))
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(false)
    await one(wrapper, 'chn-retry').trigger('click')
    await flushPromises()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-global').exists()).toBe(true)
  })

  it('S24-U2: listPlugins（定义行）失败不拖垮链路——泳道照常渲染、无错误条、市场自定义区空（rows 状态未知不造数）', async () => {
    mocks.listPlugins.mockRejectedValueOnce(new Error('defs down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
    expect(one(wrapper, 'chn-market-custom').exists()).toBe(false)
    // 定义行缺失 → runtime 徽标 / stats 的 join 无源，缺口不渲染、不崩
    expect(wrapper.find('[data-testid^="chn-runtime-"]').exists()).toBe(false)
  })
})

// ── H16 ───────────────────────────────────────────────────────────────────
describe('H16 — scope tab（路由级视图三泳道）', () => {
  it('共享段 tab 激活（data-active="true"）+ 按路由 tab 存在未激活；点击按路由后 chn-lane-global 在场且锁定（chn-lane-locked-global）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-tabs').exists()).toBe(true)
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').text()).toContain(t('v2.chain.scopeGlobal'))
    expect(one(wrapper, 'chn-scope-global').text()).toContain('共享段')
    const routeTab = one(wrapper, 'chn-scope-route')
    expect(routeTab.exists()).toBe(true)
    expect(routeTab.text()).toContain('按路由')
    expect(routeTab.attributes('data-active')).not.toBe('true')
    await routeTab.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // 路由视图下共享段泳道根 testid 仍为 chn-lane-global，锁定 testid 挂泳道头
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

// ═══════════════ S23-U1 承接段：阶段徽章（S24 改内联 stages）/ 洋葱提示 ═══════════════

describe('S24-U2-G — 卡片阶段徽章（共享段卡用位置行内联 stages；目录缺失/自定义不渲染）', () => {
  it('["PRE"]→前置（sign）、["POST"]→后置（security）、["PRE","POST"]→前后（logging）；无 stages（tracing）与自定义（groovy/group/jar）无徽章', async () => {
    const { wrapper } = await factory()
    const badge = (id: string) => one(wrapper, `chn-stage-${id}`)
    // 徽章 testid 与卡片 testid 同源（id = 定义行主键）；数据 = 位置行内联 stages（不再查目录）
    expect(badge('sign').exists()).toBe(true)
    expect(badge('sign').text()).toContain(t('v2.chain.stagePre'))
    expect(badge('security').exists()).toBe(true)
    expect(badge('security').text()).toContain(t('v2.chain.stagePost'))
    expect(badge('logging').exists()).toBe(true)
    expect(badge('logging').text()).toContain(t('v2.chain.stageAround'))
    // 位置行 stages 缺失 → 缺口不造数
    expect(badge('tracing').exists()).toBe(false)
    // 自定义位置行 stages=[] → 无徽章
    expect(badge('groovy-split').exists()).toBe(false)
    expect(badge('member-group').exists()).toBe(false)
    expect(badge('jar-retry').exists()).toBe(false)
  })

  it('目录 stages 与位置行不一致时以位置行为准（位置行 [] 不渲染，即便目录有 stages）', async () => {
    // tracing 不在目录（旧用例的缺口）；此处再加：目录给 sign 配 stages，位置行 ['PRE'] → 前置
    // （内联优先的证据已由 logging/sign 覆盖，本例钉「stages=[] 不查目录兜底」）
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('tracing', { plugin_name: '链路追踪', stages: ['PRE', 'POST'], description: 'tracing' })
    ])
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-stage-tracing').exists()).toBe(false)
  })

  it('绑定卡徽章：testid = binding_id（与卡片同源），仍按底层行 plugin_id 查目录（绑定行不下发 stages）；目录缺失的绑定无徽章', async () => {
    // 910 → 底层行 820（plugin_id rt-jwt，目录 ["PRE","POST"] → 前后）；911 → 底层行 82（不在目录 → 无）
    mocks.listPlugins.mockResolvedValue(pageOf([
      ...defaultDefs(),
      makeDef({ plugin_id: 'rt-jwt', plugin_name: '路由JWT校验', id: '820' })
    ]))
    mocks.listBindings.mockResolvedValue([
      { binding_id: '910', route_id: '5001', plugin_id: '820', plugin_name: '路由JWT校验', sort_order: 1, binding_config: '{}', effective_config: '{}' },
      { binding_id: '911', route_id: '5001', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 2, binding_config: '{}', effective_config: '{}' }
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

describe('S24-U2-H — 单链洋葱提示（chn-onion-hint，位置模型口径）', () => {
  it('存在且渲染 locale 原文；zh 钉住「共享段在前/路由段在后/覆盖 + 自上而下/自下而上/先处理请求、后处理响应」，en 同义（top-down/bottom-up）', async () => {
    const { wrapper } = await factory()
    const hint = one(wrapper, 'chn-onion-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(String(dig(zhCN, 'v2.chain.onionHint')))
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('共享段在前')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('路由段在后')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('覆盖')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('自上而下')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('自下而上')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('先处理请求')
    expect(String(dig(zhCN, 'v2.chain.onionHint'))).toContain('后处理响应')
    expect(String(dig(enUS, 'v2.chain.onionHint'))).toMatch(/top-down/i)
    expect(String(dig(enUS, 'v2.chain.onionHint'))).toMatch(/bottom-up/i)
    expect(String(dig(enUS, 'v2.chain.onionHint'))).toMatch(/shared segment first/i)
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

describe('S24-U2-J — 旧行为绝迹（源码 grep：无相位字段、无 scope 写入、无废弃导出与废除态）', () => {
  it('Chain.vue 不再出现相位泳道 / plugin_phase / sortGlobalPlugins / chn-pick-global- / chn-pick-route- / scope 写入', () => {
    const src = readSource()
    expect(src).not.toMatch(/chn-lane-(pre|post)-/)
    expect(src).not.toMatch(new RegExp('plugin' + '_phase'))
    expect(src).not.toMatch(/sortGlobalPlugins/)
    expect(src).not.toMatch(/chn-pick-global-/)
    expect(src).not.toMatch(/chn-pick-route-/)
    expect(src).not.toMatch(/scope:\s*'(GLOBAL|ROUTE)'/)
    // 共享段取数走 global-chain 端点封装（listGlobalChain），不再以 scope 过滤 listPlugins
    expect(src).toMatch(/listGlobalChain/)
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

/** 绑定行（S24 契约：{binding_id, route_id, plugin_id, plugin_name, sort_order, binding_config,
 *  effective_config}；plugin_id = gw_plugin 行主键） */
function makeBinding(f: { binding_id: string; plugin_id: string; plugin_name: string; sort_order: number }) {
  return {
    binding_id: f.binding_id,
    route_id: '5001',
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name,
    sort_order: f.sort_order,
    binding_config: '{}',
    effective_config: '{}'
  }
}

/** 5001 的绑定集（路由段一条泳道）：901(sort 1) → 903(sort 2，底层定义停用) → 902(sort 3)。
 *  903 停用仍居中（不沉尾）——绑定 sort_order 即权威序，状态分桶会与 sortRoutePlugins
 *  全量提交打架（与共享段泳道状态分桶规则刻意相反）。
 *  binding_id 用 90x、定义行主键用 8x —— 写接口参数一旦传错（binding_id 当行 id）立刻红。 */
function defaultBindings() {
  return [
    makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1 }),
    makeBinding({ binding_id: '903', plugin_id: '83', plugin_name: '路由重试(停用)', sort_order: 2 }),
    makeBinding({ binding_id: '902', plugin_id: '82', plugin_name: '路由日志采样', sort_order: 3 })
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
  it('进入路由级：激活态翻转 + 选择器/join 提示渲染 + listRoutes 惰性首拉；切回共享段：全局 tab 复活 + 选择器退场 + 泳道内容保持', async () => {
    const { wrapper } = await factory()
    // 共享段 scope：选择器不渲染、路由清单不拉
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(true)
    expect(one(wrapper, 'chn-join-hint').exists()).toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)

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
    // 绑定全落一条路由泳道（绑定 sort_order 升序）
    expect(laneCards(wrapper, 'chn-lane-route')).toEqual(['901', '903', '902'])
  })
})

// ── S10b-B3 ───────────────────────────────────────────────────────────────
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

  it('S23-U4: 悬空绑定（底层定义行已物理删除 → 后端 plugin_name="" 空串非 null）→ 卡名出「已删除插件 (#<行主键>)」占位，不留空白卡', async () => {
    mocks.listBindings.mockResolvedValue([
      makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1 }),
      // 904：底层行 84 已被物理删除（不在 listPlugins 全量行里），plugin_name = 空串
      { binding_id: '904', route_id: '5001', plugin_id: '84', plugin_name: '', sort_order: 2, binding_config: '{}', effective_config: '{}' }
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

  it('绑定卡徽标 = badgeRoute（路由段，不带 badgeGlobal）；泳道 ×N 计数含停用；chn-add-route 占位沿用', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const card = one(wrapper, 'chn-card-901')
    expect(card.text()).toContain(t('v2.chain.badgeRoute'))
    expect(card.text()).not.toContain(t('v2.chain.badgeGlobal'))
    expect(one(wrapper, 'chn-lane-route').text()).toMatch(/×3/)
    expect(one(wrapper, 'chn-add-route').exists()).toBe(true)
  })
})

// ── S10b-B4 ───────────────────────────────────────────────────────────────
describe('S10b-B4 — 路由卡「解绑」（confirm(danger) → unbindPlugin → 重拉绑定）', () => {
  it('路由级视图共享段泳道锁定（无 chn-switch-*）；路由卡有 chn-unbind-{binding_id}；点击 → confirm(danger) → unbindPlugin(\'5001\',\'902\')（binding_id）→ 绑定重拉；绝不调 enable/disablePlugin', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    // 共享段泳道锁定：定义开关全退场（启停 = 全局性变更，归共享段视图）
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
    // 铁律：解绑绝不触碰底层定义行启停
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    // 成功后重拉绑定
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
  })

  it('confirm 拒绝 → unbindPlugin 不调；解绑失败 → chn-action-error 文案取 e?.message', async () => {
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

// ── S10b-B5 ───────────────────────────────────────────────────────────────
describe('S10b-B5 — 绑定拖拽排序（sortRoutePlugins，失败回滚）', () => {
  it('卡 903 拖到首位 → sortRoutePlugins(\'5001\', 新序 binding_ids) 双参全量提交 + 成功重拉；不误调共享段排序', async () => {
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
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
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

// ── S10b-B6（S24-U2 改写：join 语义改位置模型——共享段在前、路由段在后，同名覆盖）──
describe('S10b-B6 — join 语义与单链 DOM 序', () => {
  it('chn-join-hint 钉住「共享段在前、路由段在后 + 响应按相反顺序返回」；路由视图三泳道 DOM 序 共享段 → 路由段 → 转发', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const hint = one(wrapper, 'chn-join-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.routeJoinHint'))
    // join 语义本体钉在文案里（位置模型：共享段在前、路由段在后；响应反向）
    expect(String(dig(zhCN, 'v2.chain.routeJoinHint'))).toContain('共享段在前')
    expect(String(dig(zhCN, 'v2.chain.routeJoinHint'))).toContain('相反顺序')
    expect(String(dig(enUS, 'v2.chain.routeJoinHint'))).toMatch(/opposite order/i)
    // 三泳道 DOM 序 = 执行外→内序；取 grid 直接子节点（排除泳道头嵌套 testid）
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
  it('未拉取（共享段 scope）→ 徽标不渲染且按路由 tab 文本无数字（不新增前置请求）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(false)
    expect(one(wrapper, 'chn-scope-route').text()).not.toMatch(/\d/)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
  })

  it('惰性拉取成功（3 条路由）→ 徽标 = 路由总数 3；切回共享段徽标保留（routesLoaded 不回退）', async () => {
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
function p4aDefs() {
  return [
    { ...makeDef({ plugin_id: 'sign', plugin_name: '签名校验' }), id: '7001', config: '{"mode":"strict"}' },
    { ...makeDef({ plugin_id: 'groovy-x', plugin_name: 'channel-split.groovy', plugin_type: 'GROOVY' }), id: '7002' },
    { ...makeDef({ plugin_id: 'jar-y', plugin_name: 'upstream-retry.jar', plugin_type: 'JAR' }), id: '7003' }
  ]
}

/** P4a-1 取数分支：全量定义行换成错位 fixture（S24 起单份全量行，无 scope 分支） */
function mockP4aListPlugins() {
  mocks.listPlugins.mockImplementation(() => Promise.resolve(pageOf(p4aDefs().map((r) => ({ ...r })))))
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

describe('P4a-1-H — 自定义卡删除（confirm(danger) → deletePlugin 行主键 → 重拉）', () => {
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
    // reload（初始 1 次 + 删除成功 1 次）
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

// ═══════════════ S14-1 承接段：锁定泳道 / 路由卡启用 ═══════════════

const S14_KEYS = ['scopeRouteHint', 'laneLockedNote', 'unbind', 'unbindConfirm', 'addPickerTitle',
  'pickAdd', 'pickAdded', 'installedTag', 'pickerEmpty', 'pickScopeNote'].map((k) => `v2.chain.${k}`)

describe('S14-1 — i18n 承接 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S14_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('addPickerTitle 带命名插值 {lane}（zh/en 同构）', () => {
    expect(String(dig(zhCN, 'v2.chain.addPickerTitle'))).toContain('{lane}')
    expect(String(dig(enUS, 'v2.chain.addPickerTitle'))).toContain('{lane}')
  })
})

// ── S14-L（S24-U2 改写：路由级视图锁定的只有共享段泳道；路由泳道可编辑）───────
describe('S14-1-L — 路由级视图共享段泳道锁定（根 data-locked=true，泳道头 chn-lane-locked-global）', () => {
  it('泳道根恒为 chn-lane-global 且 data-locked=true；chn-lane-locked-global 挂在泳道头（锁标旁）；卡片无把手/无开关/无位置配置/无移出/不可拖，无「从市场添加」', async () => {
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
    // 只读卡：无把手 / 无开关 / 无位置配置 / 无移出共享段
    const card = lane.find('[data-testid^="chn-card-"]')
    expect(card.exists(), '锁定泳道仍展示共享段位置卡（只读）').toBe(true)
    expect(card.attributes('draggable')).not.toBe('true')
    expect(lane.find('.pg-grip').exists()).toBe(false)
    expect(lane.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(lane.find('[data-testid^="chn-placecfg-"]').exists()).toBe(false)
    expect(lane.find('[data-testid^="chn-remove-"]').exists()).toBe(false)
    // 共享段卡只读展示（defaultSharedChain 的 sign 在共享段泳道）
    expect(lane.find('[data-testid="chn-card-sign"]').exists()).toBe(true)
  })

  it('路由泳道不锁定（有把手可拖、有 chn-add-route 添加槽）；锁定泳道卡片 dragstart/drop 不触发排序（guard 双保险）', async () => {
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
    expect(mocks.sortGlobalChain).not.toHaveBeenCalled()
  })
})

// ── S14-E：路由卡「启用」（V-fix：新定义落 DISABLED 且路由卡无开关 → 单侧启用入口）──
describe('S14-1-E — 路由卡「启用」（chn-enable-{binding_id} → enablePlugin(定义行主键) → 重拉）', () => {
  it('底层 DISABLED 的绑定卡（903 → 定义 83）有「已停用」tag + chn-enable-903；点击 → enablePlugin(\'83\') → 重拉绑定与定义行；不调 bind/unbind/disablePlugin', async () => {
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
    mocks.listPlugins.mockClear()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('83') // 定义行主键 targetId，非 binding_id 903
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()
    expect(mocks.disablePlugin).not.toHaveBeenCalled() // 无「停用」侧
    expect(mocks.listBindings).toHaveBeenCalledTimes(1) // refreshRouteData 重拉
    expect(mocks.listPlugins).toHaveBeenCalledTimes(1)
  })

  it('启用失败 → chn-action-error（e.message）', async () => {
    mocks.enablePlugin.mockRejectedValueOnce(new Error('enable rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-enable-903').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('enable rejected')
  })
})

// ═══════════════ S24-U2 新增段：位置配置 / 移出共享段 / 被覆盖标记 ═══════════════

describe('S24-U2-A — 位置配置弹窗（共享段卡：chn-placecfg-{定义行主键} → chn-placecfg-dialog）', () => {
  async function openPlaceCfg(w: VueWrapper<any>, tid: string) {
    expect(one(w, tid).exists(), `应有位置配置钮 ${tid}`).toBe(true)
    await one(w, tid).trigger('click')
    await flushPromises()
    expect(one(w, 'chn-placecfg-dialog').exists(), '应渲染 chn-placecfg-dialog').toBe(true)
  }

  it('打开：标题「位置配置 · {name}」+ 覆盖配置回填 binding_config + 说明句 + 生效配置只读区（effective_config）', async () => {
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    expect(wrapper.find('.fc-dialog__title').text())
      .toContain(String(dig(zhCN, 'v2.chain.placeCfgTitle')).replace('{name}', '签名校验'))
    expect(one(wrapper, 'chn-placecfg-dialog').text()).toContain(renderedZh('v2.chain.placeCfgHint'))
    const input = wrapper.find('textarea[data-testid="chn-placecfg-input"], input[data-testid="chn-placecfg-input"]')
    expect(input.exists()).toBe(true)
    // 覆盖配置回填 = 位置行 binding_config（b-sign 为 '{}'）
    expect((input.element as HTMLInputElement).value).toBe('{}')
    // 生效配置只读区 = 位置行 effective_config
    expect(one(wrapper, 'chn-placecfg-effective').text()).toContain('{}')
    expect(one(wrapper, 'chn-placecfg-cancel').exists()).toBe(true)
    expect(one(wrapper, 'chn-placecfg-save').exists()).toBe(true)
  })

  it('S24-U3b 校验时机：非 JSON 对象（数组 / 标量 / 坏串）输入即报 chn-placecfg-error（不点保存也报）+ 改合法即清除', async () => {
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    for (const bad of ['[1,2]', '"str"', '42', '{broken']) {
      await wrapper.find('[data-testid="chn-placecfg-input"]').setValue(bad)
      await flushPromises()
      // S24-U3b：输入即校验 —— 实播打回点（输入 [] 后不点保存没有任何提示）
      expect(one(wrapper, 'chn-placecfg-error').exists(), `非法输入 ${bad} 应输入即报错`).toBe(true)
      expect(one(wrapper, 'chn-placecfg-error').text()).toContain(t('v2.chain.placeCfgInvalid'))
    }
    // 合法即清除
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('{"rate":5}')
    await flushPromises()
    expect(one(wrapper, 'chn-placecfg-error').exists(), '改合法后错误位应清除').toBe(false)
    // 全程未点保存：写接口一次都不发
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    expect(mocks.updateBinding).not.toHaveBeenCalled()
  })

  it('S24-U3b 保存守卫保留：非法输入点保存 → chn-placecfg-error（placeCfgInvalid）+ 不发写接口 + 弹窗保持', async () => {
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('{broken')
    await flushPromises()
    await one(wrapper, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-placecfg-error').exists(), '非法输入点保存应报错').toBe(true)
    expect(one(wrapper, 'chn-placecfg-error').text()).toContain(t('v2.chain.placeCfgInvalid'))
    expect(one(wrapper, 'chn-placecfg-dialog').exists()).toBe(true)
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    expect(mocks.updateBinding).not.toHaveBeenCalled()
  })

  it('保存：合法对象 → updateGlobalPlacement(\'b-sign\', { binding_config })（binding_id 非行主键）→ 重拉后生效配置刷新、弹窗保持', async () => {
    const { wrapper } = await factory()
    // mount 已消费基础实现；下一次（保存成功后的重拉）返回更新后的生效配置
    mocks.listGlobalChain.mockImplementationOnce(() => Promise.resolve({
      chain: defaultSharedChain().map((i) => i.plugin_id === 'sign'
        ? { ...i, binding_config: '{"rate":5}', effective_config: '{"mode":"strict","rate":5}' }
        : i)
    }))
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('{"rate":5}')
    await one(wrapper, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledTimes(1)
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledWith('b-sign', { binding_config: '{"rate":5}' })
    expect(mocks.updateBinding).not.toHaveBeenCalled()
    // 保存成功后弹窗保持 + 生效配置刷新为后端合并结果
    expect(one(wrapper, 'chn-placecfg-dialog').exists()).toBe(true)
    expect(one(wrapper, 'chn-placecfg-effective').text()).toContain('{"mode":"strict","rate":5}')
    expect(one(wrapper, 'chn-placecfg-error').exists()).toBe(false)
  })

  it('保存留空 → 提交 \'{}\'（全用定义配置）', async () => {
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('   ')
    await one(wrapper, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledWith('b-sign', { binding_config: '{}' })
  })

  it('写接口失败 → chn-placecfg-error（e.message）+ 弹窗保持 + 不重拉', async () => {
    mocks.updateGlobalPlacement.mockRejectedValueOnce(new Error('placement rejected'))
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('{"rate":5}')
    await one(wrapper, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-placecfg-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-placecfg-error').text()).toContain('placement rejected')
    expect(one(wrapper, 'chn-placecfg-dialog').exists()).toBe(true)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1) // 失败不重拉
  })

  it('取消 → 不发写接口、弹窗退场', async () => {
    const { wrapper } = await factory()
    await openPlaceCfg(wrapper, 'chn-placecfg-sign')
    await one(wrapper, 'chn-placecfg-cancel').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-placecfg-dialog').exists()).toBe(false)
  })
})

describe('S24-U2-B — 位置配置弹窗（路由段卡：chn-placecfg-{binding_id} → updateBinding）', () => {
  it('路由卡 chn-placecfg-901 打开 → 保存 → updateBinding(\'5001\',\'901\', { binding_config })（routeId+binding_id）→ 绑定重拉；不误调共享段写接口', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expect(one(wrapper, 'chn-placecfg-901').exists()).toBe(true)
    // 901 是 binding_id —— chn-placecfg-<定义行主键 '81'> 不存在，错传即红
    expect(one(wrapper, 'chn-placecfg-81').exists()).toBe(false)
    mocks.listBindings.mockClear()
    mocks.listBindings.mockResolvedValue([
      { binding_id: '901', route_id: '5001', plugin_id: '81', plugin_name: '路由JWT校验', sort_order: 1, binding_config: '{"rate":5}', effective_config: '{"mode":"strict","rate":5}' }
    ])
    await one(wrapper, 'chn-placecfg-901').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-placecfg-dialog').exists()).toBe(true)
    await wrapper.find('[data-testid="chn-placecfg-input"]').setValue('{"rate":5}')
    await one(wrapper, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateBinding).toHaveBeenCalledTimes(1)
    expect(mocks.updateBinding).toHaveBeenCalledWith('5001', '901', { binding_config: '{"rate":5}' })
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    // 绑定重拉 + 生效配置刷新
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'chn-placecfg-effective').text()).toContain('{"mode":"strict","rate":5}')
  })

  it('共享段选择器视角之外：路由视图锁定泳道无位置配置钮（渲染 gating 归 S14-1-L，此处钉路由卡钮只在锁定泳道缺席）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    // 锁定的共享段泳道：位置配置钮缺席；路由泳道：在场
    const lockedLane = one(wrapper, 'chn-lane-global')
    expect(lockedLane.find('[data-testid^="chn-placecfg-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-route').find('[data-testid^="chn-placecfg-"]').exists()).toBe(true)
  })
})

describe('S24-U2-A2 — 移出共享段（chn-remove-{定义行主键}：confirm(danger) → removeGlobalPlacement(binding_id) → 重拉）', () => {
  it('点击 → confirm(danger，文案说明只移出位置定义保留) → removeGlobalPlacement(\'b-sign\')（binding_id 非行主键）→ 重拉共享段', async () => {
    const { wrapper } = await factory()
    const btn = one(wrapper, 'chn-remove-sign')
    expect(btn.exists()).toBe(true)
    expect(btn.text()).toContain(t('v2.chain.removeShared'))
    mocks.listGlobalChain.mockClear()
    mocks.listPlugins.mockClear()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.removeGlobalPlacement).toHaveBeenCalledTimes(1)
    expect(mocks.removeGlobalPlacement).toHaveBeenCalledWith('b-sign')
    expect(mocks.deletePlugin).not.toHaveBeenCalled()
    // 成功后重拉（共享段 + 定义行）
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(1)
  })

  it('confirm 拒绝 → removeGlobalPlacement 不调；失败 → chn-action-error + 回滚重拉', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper } = await factory()
    await one(wrapper, 'chn-remove-sign').trigger('click')
    await flushPromises()
    expect(mocks.removeGlobalPlacement).not.toHaveBeenCalled()

    mocks.fcConfirm.mockResolvedValue(true)
    mocks.removeGlobalPlacement.mockRejectedValueOnce(new Error('remove rejected'))
    const { wrapper: w2 } = await factory()
    await one(w2, 'chn-remove-sign').trigger('click')
    await flushPromises()
    expect(one(w2, 'chn-action-error').exists()).toBe(true)
    expect(one(w2, 'chn-action-error').text()).toContain('remove rejected')
    // w1 mount(1) + w2 mount(2) + w2 回滚 reload(3)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(3)
  })
})

describe('S24-U2-C — 被覆盖标记（路由视图：共享段卡被本路由同名绑定覆盖 → chn-overridden-{定义行主键}）', () => {
  /** 共享段 logging 同时被 5001 绑定（905 → plugin_id 'logging'）：绑定即覆盖 */
  function mockOverrideBindings() {
    mocks.listBindings.mockResolvedValue([
      ...defaultBindings(),
      makeBinding({ binding_id: '905', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 4 })
    ])
  }

  it('共享段泳道（锁定）：被覆盖卡带 chn-overridden-{rowId} 警告标签 + data-overridden="true" + 说明行；其余共享段卡不变', async () => {
    mockOverrideBindings()
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const overridden = one(wrapper, 'chn-overridden-logging')
    expect(overridden.exists(), '同名绑定的共享段卡应有被覆盖标签').toBe(true)
    expect(overridden.text()).toContain(t('v2.chain.overriddenTag'))
    const card = one(wrapper, 'chn-card-logging')
    expect(card.attributes('data-overridden')).toBe('true')
    expect(card.text()).toContain(t('v2.chain.overriddenNote'))
    // 未被覆盖的共享段卡（sign）无标签、无 data-overridden
    expect(one(wrapper, 'chn-overridden-sign').exists()).toBe(false)
    expect(one(wrapper, 'chn-card-sign').attributes('data-overridden')).toBeUndefined()
    // 泳道仍是锁定的只读视图
    expect(one(wrapper, 'chn-lane-global').attributes('data-locked')).toBe('true')
    expect(one(wrapper, 'chn-lane-global').find('[data-testid^="chn-switch-"]').exists()).toBe(false)
  })

  it('共享段视图（全局视图）不出现任何被覆盖标记（路由绑定不装载数据也不误标）', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-overridden-"]').exists()).toBe(false)
    expect(wrapper.find('[data-overridden="true"]').exists()).toBe(false)
  })

  it('未选路由（路由视图空态）：共享段泳道无被覆盖标记（bindings 空 → 无覆盖）', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(wrapper.find('[data-testid^="chn-overridden-"]').exists()).toBe(false)
  })
})

// ═══════════════ S24-U3b：卡片两行布局（实播打回：路由段卡名称被标签+按钮挤成「限…」）═══════════════════

describe('S24-U3b — 卡片两行布局：第一行 .pg-top 只放把手 + 名称，标签 / 开关 / 操作全部折到第二行 .pg-meta', () => {
  /** 断言一张卡的两行布局：名称行无任何标签 / 开关 / 按钮；标签与操作都在 .pg-meta 行 */
  function expectTwoRowCard(w: VueWrapper<any>, cardTid: string, expectInMeta: string[]) {
    const card = one(w, cardTid)
    expect(card.exists(), `应有卡片 ${cardTid}`).toBe(true)
    const top = card.find('.pg-top')
    expect(top.exists(), `${cardTid} 应有名称行 .pg-top`).toBe(true)
    expect(top.find('.pg-name').exists(), '名称行应含 .pg-name').toBe(true)
    // 第一行不放任何交互 / 标签元素（名称不被挤：把宽让给名称）
    expect(top.findAll('button').length, '名称行不得有按钮').toBe(0)
    expect(top.find('[data-testid^="chn-stage-"]').exists(), '阶段徽章不在名称行').toBe(false)
    expect(top.find('[data-testid^="chn-switch-"]').exists(), '开关不在名称行').toBe(false)
    expect(top.find('[data-testid^="chn-placecfg-"]').exists(), '位置配置钮不在名称行').toBe(false)
    expect(top.find('[data-testid^="chn-unbind-"]').exists(), '解绑钮不在名称行').toBe(false)
    expect(top.find('[data-testid^="chn-remove-"]').exists(), '移出钮不在名称行').toBe(false)
    // 第二行 .pg-meta 承载标签 + 开关 + 操作
    const meta = card.find('.pg-meta')
    expect(meta.exists(), `${cardTid} 应有标签 / 操作行 .pg-meta`).toBe(true)
    for (const tid of expectInMeta) {
      expect(meta.find(`[data-testid="${tid}"]`).exists(), `${tid} 应在 .pg-meta 行`).toBe(true)
    }
  }

  it('路由段卡（901：标签 + 位置配置 + 解绑）两行布局；名称行只剩把手 + 名称', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expectTwoRowCard(wrapper, 'chn-card-901', ['chn-placecfg-901', 'chn-unbind-901'])
    expect(one(wrapper, 'chn-card-901').find('.pg-name').text()).toBe('路由JWT校验')
  })

  it('共享段卡（sign：标签 + 开关 + 位置配置 + 移出共享段）同规则两行布局', async () => {
    const { wrapper } = await factory()
    expectTwoRowCard(wrapper, 'chn-card-sign', ['chn-switch-sign', 'chn-placecfg-sign', 'chn-remove-sign'])
  })

  it('源码契约：名称最小可读宽度 min-width: 4em（限流插件四字完整可见）+ .pg-meta 折行容器（样式 token 沿 Settings 源码钉先例）', () => {
    const source = readSource()
    expect(source, '.pg-name 须保留最小可读宽度（min-width: 4em）').toMatch(/\.pg-name\s*\{[^}]*min-width:\s*4em/)
    expect(source, '.pg-meta 须为可折行 flex 容器（空间不足折到下一行）').toMatch(/\.pg-meta\s*\{[^}]*flex-wrap:\s*wrap/)
  })
})

// ═══════════════ S24-U2-D：泳道选择器四态改写 ═══════════════

describe('S24-U2-D1 — 共享段泳道选择器：已在共享段置灰 / 定义存在仍可「添加」（已绑路由不再拦） / 无定义建定义再放置', () => {
  it('点 chn-add-global → 选择器列目录全量；已在共享段（sign）→ 置灰 chn-pick-added-sign「已添加」无添加钮；定义存在未放置（81，尽管已绑路由 901）→「添加」= placeGlobal(行主键 \'81\') 不建定义', async () => {
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('sign', { plugin_name: '签名校验', stages: ['PRE'], description: 'HMAC 签名' }),
      makeBuiltinType('81', { plugin_name: '路由JWT校验', stages: ['PRE'], description: 'route jwt' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists(), '选择器弹窗 chn-add-picker').toBe(true)
    expect(one(wrapper, 'chn-page').text())
      .toContain(String(dig(zhCN, 'v2.chain.addPickerTitle')).replace('{lane}', t('v2.chain.laneGlobal')))
    // 已在共享段 → 置灰「已添加」，无添加钮
    const grey = one(wrapper, 'chn-pick-added-sign')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickAdded'))
    expect(one(wrapper, 'chn-pick-sign').exists()).toBe(false)
    // 定义存在但不在共享段（81 已绑路由 901 也不拦）→「添加」= placeGlobal('81')（行主键）
    mocks.placeGlobal.mockClear()
    await one(wrapper, 'chn-pick-81').trigger('click')
    await flushPromises()
    expect(mocks.placeGlobal).toHaveBeenCalledTimes(1)
    expect(mocks.placeGlobal).toHaveBeenCalledWith('81')
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    // 成功后重拉共享段 + 弹窗关闭
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })

  it('无定义项（cache）点「添加」→ createPlugin（payload 恰五键：plugin_id/plugin_name/plugin_type/status/config，无 scope/sort_order）→ placeGlobal(新行主键 \'95\')', async () => {
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    mocks.placeGlobal.mockClear()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'cache', plugin_name: '缓存', plugin_type: 'BUILTIN', status: 'ENABLED', config: '{}' })
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'status'])
    expect(mocks.placeGlobal).toHaveBeenCalledTimes(1)
    expect(mocks.placeGlobal).toHaveBeenCalledWith('95')
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })

  it('createPlugin 失败 → placeGlobal 不调 + chn-action-error + 弹窗保持', async () => {
    mocks.createPlugin.mockRejectedValueOnce(new Error('plugin id taken'))
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.placeGlobal).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-action-error').text()).toContain('plugin id taken')
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(true)
  })

  it('placeGlobal 失败 → chn-action-error + 弹窗保持', async () => {
    // 定义行创建成功（返回行主键 95）后才走到 placeGlobal —— placeGlobal 独立失败
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    mocks.placeGlobal.mockRejectedValueOnce(new Error('already placed'))
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').text()).toContain('already placed')
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(true)
  })
})

describe('S24-U2-D2 — 路由段泳道选择器：已绑置灰 / 共享段定义「绑定即覆盖」/ 定义存在直绑 / 无定义建定义再绑', () => {
  /** 定义行 fixture：84 未绑未放置（直绑分支）；共享段 sign 未绑（覆盖分支） */
  function mockRoutePickerDefs() {
    mocks.listPlugins.mockResolvedValue(pageOf([
      ...defaultDefs(),
      makeDef({ plugin_id: '84', plugin_name: '路由独立插件' })
    ]))
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('sign', { plugin_name: '签名校验', stages: ['PRE'], description: 'HMAC 签名' }),
      makeBuiltinType('81', { plugin_name: '路由JWT校验', stages: ['PRE'], description: 'route jwt' }),
      makeBuiltinType('84', { plugin_name: '路由独立插件', stages: ['POST'], description: 'route only' }),
      makeBuiltinType('cache', { plugin_name: '缓存', stages: ['PRE', 'POST'], description: '响应缓存' })
    ])
  }

  it('已绑本路由（81 → 绑定 901）→ 置灰 chn-pick-added-81；共享段定义（sign）未绑 → chn-pick-override-sign + 按钮文案「绑定（覆盖共享段）」→ bindPlugin(\'5001\',{plugin_id:\'sign\',binding_config:\'{}\'})', async () => {
    mockRoutePickerDefs()
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    // 已绑 → 置灰「已添加」
    const grey = one(wrapper, 'chn-pick-added-81')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickAdded'))
    expect(one(wrapper, 'chn-pick-81').exists()).toBe(false)
    // 共享段定义未绑 → 「绑定即覆盖」态（可点）
    const flag = one(wrapper, 'chn-pick-override-sign')
    expect(flag.exists(), '共享段定义应有 chn-pick-override-* 覆盖标记').toBe(true)
    expect(flag.text()).toContain(t('v2.chain.pickOverrideTag'))
    const btn = one(wrapper, 'chn-pick-sign')
    expect(btn.exists(), '覆盖态仍可点（chn-pick-sign 在场）').toBe(true)
    expect(btn.text()).toContain(t('v2.chain.pickOverrideAdd'))
    mocks.bindPlugin.mockClear()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: 'sign', binding_config: '{}' })
    expect(mocks.placeGlobal).not.toHaveBeenCalled()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    // 成功后绑定重拉 + 弹窗关闭
    expect(mocks.listBindings).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })

  it('定义存在未绑未放置（84）→「添加」= bindPlugin 直绑该行主键，不 createPlugin；无定义（cache）→ createPlugin（五键无 scope）→ bindPlugin(新行主键)', async () => {
    mockRoutePickerDefs()
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    // 直绑分支
    await one(wrapper, 'chn-pick-84').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '84', binding_config: '{}' })
    // 无定义分支（弹窗在上一分支已关闭，重开）
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'cache', plugin_type: 'BUILTIN', status: 'ENABLED', config: '{}' })
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'status'])
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(2)
    expect(mocks.bindPlugin).toHaveBeenLastCalledWith('5001', { plugin_id: '95', binding_config: '{}' })
  })

  it('bindPlugin 失败 → chn-action-error + 弹窗保持', async () => {
    mockRoutePickerDefs()
    mocks.bindPlugin.mockRejectedValueOnce(new Error('bind rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-sign').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').text()).toContain('bind rejected')
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(true)
  })

  it('废除态绝迹：两视图选择器均无 chn-pick-global-* / chn-pick-route-*；pickScopeNote 已改位置模型口径', async () => {
    mockRoutePickerDefs()
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-global').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid^="chn-pick-global-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-pick-route-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-add-picker').text()).toContain(t('v2.chain.pickScopeNote'))
    expect(String(dig(zhCN, 'v2.chain.pickScopeNote'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.chain.pickScopeNote'))).toContain('覆盖')
    await one(wrapper, 'chn-picker-cancel').trigger('click')
    await flushPromises()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-route').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid^="chn-pick-global-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-pick-route-"]').exists()).toBe(false)
  })
})

// ── S14-1-P5 ──────────────────────────────────────────────────────────────
describe('S14-1-P5 — 选择器空目录', () => {
  it('目录为空 → pickerEmpty 空态，无任何 pick 行', async () => {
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

// ═══════════════ S25-F2b：深链 query（?scope=route&route=<id>）═══════════════
// 拓扑侧栏「在插件链页打开」→ /v2/plugins/chain?scope=route&route=<id>：进页即路由视图
// 并选中该路由拉绑定。无参数时行为与从前完全一致（落共享段页签）。route mock 提供 query =
// 进页前把 router 推到带 query 的地址再 mount。
describe('S25-F2b — 深链：?scope=route 进路由视图；&route=<id> 选中并拉绑定；无参数行为不变', () => {
  /** 与 factory 同款装配，但初始地址带 query */
  async function factoryAt(url: string): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/v2/plugins/chain', component: Chain as any },
        { path: '/v2/plugins/editor/:id?', component: stub }
      ]
    })
    await router.push(url)
    await router.isReady()
    const wrapper = mount(Chain, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
    await flushPromises()
    return { wrapper, router }
  }

  it('scope=route（不带 route）→ 路由视图页签激活 + 路由清单惰性拉取 + 选择器渲染；不拉任何绑定', async () => {
    const { wrapper } = await factoryAt('/v2/plugins/chain?scope=route')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-route-picker').exists(), '路由视图选择器应渲染').toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings, '未带 route 参数不拉绑定').not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-route-empty').exists(), '未选路由出空态指引').toBe(true)
    wrapper.unmount()
  })

  it('scope=route&route=5001 → 页签激活 + chn-route-opt-5001 data-selected + listBindings(\'5001\') 拉绑定 + 绑定卡渲染（等效手点页签 + 选项）', async () => {
    const { wrapper } = await factoryAt('/v2/plugins/chain?scope=route&route=5001')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-route-opt-5001').attributes('data-selected')).toBe('true')
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledWith('5001')
    expect(laneCards(wrapper, 'chn-lane-route'), '绑定卡应随深链直接装配').toEqual(['901', '903', '902'])
    wrapper.unmount()
  })

  it('route 指向不存在 id → 路由视图打开但不选中、不拉绑定（不造数）', async () => {
    const { wrapper } = await factoryAt('/v2/plugins/chain?scope=route&route=999999')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(mocks.listBindings).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="chn-route-opt-999999"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(true)
    wrapper.unmount()
  })

  it('无 query → 共享段视图（行为不变）：chn-scope-global 激活、listRoutes 不发、选择器不渲染', async () => {
    const { wrapper } = await factoryAt('/v2/plugins/chain')
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
    expect(mocks.listBindings).not.toHaveBeenCalled()
    expect(laneCards(wrapper, 'chn-lane-global')).toEqual([
      'sign', 'logging', 'tracing', 'groovy-split', 'member-group', 'jar-retry', 'security'
    ])
    wrapper.unmount()
  })
})
