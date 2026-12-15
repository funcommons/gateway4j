/**
 * S26-F2-T → S27-W1-T：路由拓扑页 /v2/routes/topology 契约测试。
 *
 * 页面 = 总览拓扑的「无指标」变体：拓扑与路由清单两份都成功才画图，任一失败 → 错误条 + 重试；
 * 去掉 KPI 四卡 / 节点 QPS·P95 / 上游健康点与延迟 / 待处理 / 实时事件 / 上游健康 / 数据来源徽章，
 * 不调用 traffic-summary 与审计接口；保留地图本体（gateway 起点 + 路由树）、连线标签（配置 path）、
 * 生命周期角标；S26-F3 起固定两列 + pan-zoom。
 *
 * S27-W1（本批总接线，测试与实现同步落）：
 * - 布局存储：createServerTopologyLayoutStore（mock 替身）——挂载 load、positions 双传
 *   （布局 composable + 地图组件）、nodeMove → patch、autoLayout → reset（S29-U1 起无确认）+ 10s 撤销、
 *   writable 随 route:edit、syncState 两种提示、卸载 dispose、窗口重可见 refresh。
 * - 地图接线：node-drag / show-add-button（仅 route:edit）/ context-menu / selected-node-key
 *   （网关 = 'gateway'）/ focus-key（who 命中与 ?select= 深链）。
 * - 右栏标签页：路由选中 = 「概览（默认）/ 插件」两标签，切路由保持当前标签；网关 = 共享段面板。
 * - 节点右键菜单 + 概览操作区共用 onRouteAction：导航四件套与执行类（quickPublish / offline /
 *   copy / delete）走 useRouteActions；删除 = 节点先消失 + 撤销条（5s 倒计时）→ 撤销恢复 /
 *   超时真删；busy（isCommitting）期操作区禁用。
 * - 工具条（stub 替身）：can-edit 透传、create / createDispatch 导航、whoResolved 选中 + 聚焦。
 * - 「＋」创建入口（S28-U4b）：点「＋」先弹两项菜单（新建分发路由 / 新建路由）；选中后页内
 *   弹新建窗体（RouteCreateDialog，URL 不变），窗体 created → 刷新 + 选中新节点。
 * - 工具条两钮 / 空状态按钮（S30-U1）：同样页内新建窗体（URL 不变不跳页；BACKEND / DISPATCH
 *   均根路由不挂载），与「＋」入口共用同一份打开与收口逻辑。
 * - URL 选中 ?select=<id>：选中 + 聚焦 + query 摘除；不存在的 id 忽略。
 * - 空状态 rt-empty（含新建按钮）/ 首装骨架 rt-skeleton；遮蔽预警节点标记（List.vue 归纳口径）。
 *
 * testid 契约（页面前缀 rt-；地图内部 topo-node-* / topo-shadow-* / rt-menu-* / rpp-*）。
 * RoutePluginPanel / SharedChainPanel / TopologyToolbar 以 stub 替身注入（本页只测编排接线；
 * 零件自身契约见各自组件测试）。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { nextTick } from 'vue'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { useAuthStore } from '@/store/auth'

const mocks = vi.hoisted(() => ({
  getTopology: vi.fn(),
  listRoutes: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  listAuditLogs: vi.fn(),
  // S27-W1：路由单条操作 API（useRouteActions 走真件，API 层 mock）
  bulkPublishRoutes: vi.fn(),
  offlineRoute: vi.fn(),
  duplicateRoute: vi.fn(),
  deleteRoute: vi.fn(),
  // S27-W1：确认框与 toast 替身
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  // S27-W1：布局存储替身的可观测面 + 工具条 expose
  layoutLoad: vi.fn(),
  layoutPatch: vi.fn(),
  layoutReset: vi.fn(),
  layoutRefresh: vi.fn(),
  layoutFlush: vi.fn(),
  layoutDispose: vi.fn(),
  restartSync: vi.fn()
}))

vi.mock('@/api/misc', () => ({
  getTopology: mocks.getTopology,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  bulkPublishRoutes: mocks.bulkPublishRoutes,
  offlineRoute: mocks.offlineRoute,
  duplicateRoute: mocks.duplicateRoute,
  deleteRoute: mocks.deleteRoute
}))
vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary
}))
// S27-W1：确认框替身（布局重置 / 发布 / 下线 / 删除确认全走它）
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
// toast 替身（真组件全保留，只换 toast 壳）
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})

// S27-W1：布局存储替身 —— 额外导出 __layoutState（current / syncState / 构造 opts）供测试注入与断言
vi.mock('@/utils/topologyLayoutServerStore', async () => {
  const { shallowRef, ref } = await import('vue')
  const state = {
    current: shallowRef<unknown>(null),
    syncState: ref<string>('idle'),
    opts: null as null | { layoutKey: string; writable?: () => boolean }
  }
  return {
    __layoutState: state,
    createServerTopologyLayoutStore: (opts: { layoutKey: string; writable?: () => boolean }) => {
      state.opts = opts
      return {
        current: state.current,
        syncState: state.syncState,
        version: ref<string | null>(null),
        load: mocks.layoutLoad,
        patch: mocks.layoutPatch,
        reset: mocks.layoutReset,
        refresh: mocks.layoutRefresh,
        flush: mocks.layoutFlush,
        dispose: mocks.layoutDispose,
        save: vi.fn()
      }
    }
  }
})
import * as serverStoreModule from '@/utils/topologyLayoutServerStore'
const layoutState = (serverStoreModule as unknown as { __layoutState: {
  current: { value: unknown }
  syncState: { value: string }
  opts: { layoutKey: string; writable?: () => boolean } | null
} }).__layoutState

// S26-F2：面板替身 —— 只复刻 props/emits 接线（Esc / 关闭钮 / changed / openChain / 切换路由）
vi.mock('@/views-v2/plugins/components/RoutePluginPanel.vue', () => ({
  default: {
    name: 'RoutePluginPanelStub',
    props: { routeId: { type: String, required: true }, testidPrefix: { type: String, default: 'rpp' } },
    emits: ['update:routeId', 'close', 'changed', 'openChain'],
    template: `
      <div data-testid="rpp-panel" @keydown.esc="$emit('close')">
        <span data-testid="rpp-route-id">{{ routeId }}</span>
        <button data-testid="rpp-close" @click="$emit('close')">close</button>
        <button data-testid="rpp-emit-changed" @click="$emit('changed')">changed</button>
        <button data-testid="rpp-emit-open-chain" @click="$emit('openChain', '7001')">chain</button>
        <button data-testid="rpp-emit-switch" @click="$emit('update:routeId', 'b2')">switch</button>
      </div>
    `
  }
}))

// S26-F4b：共享段面板替身 —— 只复刻 props/emits 接线（changed / openChain）；面板组件自身
// 不处理 Esc（组件无 close emit），Esc 归页面层在 rt-side 容器上按 kind 分发处理
vi.mock('@/views-v2/plugins/components/SharedChainPanel.vue', () => ({
  default: {
    name: 'SharedChainPanelStub',
    props: { testidPrefix: { type: String, default: 'scp' } },
    emits: ['changed', 'openChain'],
    template: `
      <div data-testid="scp-panel" role="complementary">
        <button data-testid="scp-emit-changed" @click="$emit('changed')">changed</button>
        <button data-testid="scp-emit-open-chain" @click="$emit('openChain')">chain</button>
      </div>
    `
  }
}))

// S27-W1：工具条替身 —— 复刻 props/emits 契约（canEdit / create / createDispatch /
// whoResolved），页面接线断言全走它（真件契约见 TopologyToolbar.test.ts）。
// S27-X1：同步 chip 已挪出工具条（卡头的 SyncStatusChip 接管），替身不再 expose restartSync——
// quickPublish 的 restartSync 断言因此只能命中 chip 替身（下方 S27-X1 describe 钉这一接线）。
vi.mock('@/views-v2/routes/components/TopologyToolbar.vue', () => ({
  default: {
    name: 'TopologyToolbarStub',
    props: { canEdit: { type: Boolean, default: false } },
    emits: ['create', 'createDispatch', 'whoResolved'],
    template: `
      <div data-testid="rt-toolbar">
        <button data-testid="rt-emit-create" @click="$emit('create')">create</button>
        <button data-testid="rt-emit-create-dispatch" @click="$emit('createDispatch')">dispatch</button>
        <button data-testid="rt-emit-who-hit" @click="$emit('whoResolved', { routeId: 'b1', viaDispatch: false, noTarget: false })">who-hit</button>
        <button data-testid="rt-emit-who-miss-node" @click="$emit('whoResolved', { routeId: 'zz999', viaDispatch: false, noTarget: false })">who-off</button>
        <button data-testid="rt-emit-who-null" @click="$emit('whoResolved', { routeId: null, viaDispatch: false, noTarget: false })">who-null</button>
      </div>
    `
  }
}))

// S27-X1：同步 chip 替身 —— 卡头渲染 + expose 契约（restartSync），真件契约见 SyncStatusChip.test.ts
vi.mock('@/views-v2/routes/components/SyncStatusChip.vue', () => ({
  default: {
    name: 'SyncStatusChipStub',
    setup(_props: unknown, { expose }: { expose: (o: unknown) => void }) {
      expose({ restartSync: mocks.restartSync })
      return {}
    },
    template: `<span data-testid="rt-sync-chip" data-phase="stub" />`
  }
}))

// S28-U4b：新建窗体替身 —— 只复刻 props/emits 接线（open / kind / parent / parentAtMaxDepth；
// created 回传拓扑里已存在的 b1 供选中断言），窗体自身契约见 RouteCreateDialog.test.ts
vi.mock('@/views-v2/routes/components/RouteCreateDialog.vue', () => ({
  default: {
    name: 'RouteCreateDialogStub',
    props: {
      open: { type: Boolean, default: false },
      kind: { type: String, default: 'BACKEND' },
      parent: { type: Object, default: null },
      parentAtMaxDepth: { type: Boolean, default: false }
    },
    emits: ['update:open', 'created'],
    template: `
      <div v-if="open" data-testid="rcd-stub" :data-kind="kind">
        <span data-testid="rcd-stub-parent">{{ parent ? parent.id : '' }}</span>
        <button data-testid="rcd-emit-created" @click="$emit('created', { id: 'b1', attached: true })">created</button>
        <button data-testid="rcd-emit-close" @click="$emit('update:open', false)">close</button>
      </div>
    `
  }
}))

vi.mock('@/views-v2/routes/RouteEditForm.vue', () => ({
  default: {
    name: 'RouteEditFormStub',
    props: { routeId: { type: String, required: true } },
    emits: ['saved', 'close'],
    template: `
      <div data-testid="ref-stub" :data-route-id="routeId">
        <button data-testid="ref-emit-saved" @click="$emit('saved')">saved</button>
        <button data-testid="ref-emit-close" @click="$emit('close')">close</button>
      </div>
    `
  }
}))

import Topology from '@/views-v2/routes/Topology.vue'
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import RouteOverviewPanel from '@/views-v2/routes/components/RouteOverviewPanel.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

/** 拓扑：d1 分发（已发布）+ b1 草稿 / b2 已下线 / b3 变更中 / dr1 无 route_status（旧后端缺省） */
function defaultTopology() {
  return {
    nodes: [
      { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY', route_status: 'PUBLISHED', route_plugins: ['日志插件'] },
      { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY', route_status: 'DRAFT' },
      { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'ERROR', route_status: 'OFFLINE' },
      { id: 'b3', name: 'product_service', type: 'BACKEND', status: 'HEALTHY', route_status: 'CHANGING' },
      { id: 'dr1', name: 'legacy_service', type: 'BACKEND', status: 'HEALTHY' }
    ],
    edges: [
      { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' },
      { source_id: 'd1', target_id: 'b2', condition: 'PATH CONTAINS /api/order' }
    ],
    global_chain: ['安全插件', '限流插件'],
    plugins_degraded: false
  }
}

/** 路由清单树（listRoutes）：匹配 path 的唯一来源（不来自流量） */
function defaultRoutes() {
  return [
    {
      id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED',
      children: [
        { id: 'b1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', status: 'DRAFT', children: [] },
        { id: 'b2', route_name: 'order_service', route_type: 'BACKEND', path: '/api/order/**', status: 'OFFLINE', children: [] }
      ]
    },
    { id: 'b3', route_name: 'product_service', route_type: 'BACKEND', path: '/api/product/**', status: 'CHANGING', children: [] }
  ]
}

/** S27-W1：带遮蔽预警的路由清单（d1 = certain / b3 = possible；b1 无预警） */
function shadowRoutes() {
  const rows = defaultRoutes() as Array<Record<string, unknown>>
  const d1 = rows[0] as Record<string, unknown>
  d1.shadow_warnings = [{ level: 'certain', message: '遮蔽 /api/user（/api/** 超集）' }]
  const b3 = rows[1] as Record<string, unknown>
  b3.shadow_warnings = [{ level: 'possible', message: '疑似与 /api/** 重叠' }]
  return rows
}

/** S27-W1：工厂 —— opts.canEdit 给 auth store 预置 route:edit；opts.query 注入进页 query */
async function factory(opts: { query?: Record<string, string>; canEdit?: boolean } = {}) {
  const pinia = createPinia()
  setActivePinia(pinia)
  if (opts.canEdit) {
    const auth = useAuthStore()
    auth.token = 'test-admin-token'
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/topology', name: 'V2RouteTopology', component: Topology as any },
      { path: '/v2/routes/:id/detail', name: 'V2RouteDetail', component: { template: '<div />' } },
      { path: '/v2/plugins/chain', name: 'V2PluginChain', component: { template: '<div />' } },
      // S27-W1：创建 / 调试 / 发布 / 画布 / 决策树导航的接住路由（导航断言只看 path + query）
      { path: '/:pathMatch(.*)*', name: 'any', component: { template: '<div />' } }
    ]
  })
  await router.push(opts.query ? { path: '/v2/routes/topology', query: opts.query } : '/v2/routes/topology')
  await router.isReady()
  // attachTo：焦点回送走 document.querySelector（页面真实路径），jsdom 下必须真挂 document
  const wrapper = mount(Topology, { attachTo: document.body, global: { plugins: [ElementPlus, pinia, i18n, router] } })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}

/** attachTo 挂载的 wrapper 统一卸载，防 DOM 泄漏串扰（CommandPalette.test.ts 先例） */
const wrappers: Array<ReturnType<typeof mount>> = []
afterEach(() => {
  for (const w of wrappers) w.unmount()
  wrappers.length = 0
})

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)
const node = (w: ReturnType<typeof mount>, key: string) => w.find(`[data-testid="topo-node-${key}"]`)
const nodesAll = (w: ReturnType<typeof mount>) => w.findAll('[data-testid^="topo-node-"]')
/** S27-W1：右键菜单 Teleport 到 body —— 经 document 查询（wrapper.find 看不到） */
const menuEl = (tid: string) => document.body.querySelector(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listRoutes.mockReset().mockResolvedValue(defaultRoutes())
  mocks.fetchTrafficSummary.mockReset()
  mocks.listAuditLogs.mockReset()
  // S27-W1：路由操作 API 缺省全部成功。bulkPublishRoutes 在 useRouteActions 里直接消费
  // 返回值（http 层已解包），mock 必须给已解包数据形状；offline/delete 过 envelope，给信封形状
  mocks.bulkPublishRoutes.mockReset().mockResolvedValue({ ok: [], failed: [] })
  mocks.offlineRoute.mockReset().mockResolvedValue({ code: 0, data: null })
  mocks.duplicateRoute.mockReset().mockResolvedValue({ code: 0, data: { id: 'copy-1' } })
  mocks.deleteRoute.mockReset().mockResolvedValue({ code: 0, data: null })
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  // S27-W1：布局存储替身缺省行为（patch/reset 落到 state.current，便于位置断言）
  layoutState.current.value = null
  layoutState.syncState.value = 'idle'
  layoutState.opts = null
  mocks.layoutLoad.mockReset().mockResolvedValue(null)
  // S29-F1：mock 与真实 store / 契约 §22.3 对齐 —— patch null = 删键（sanitize 白名单丢 null）
  mocks.layoutPatch.mockReset().mockImplementation((key: string, pos: { x: number; y: number } | null) => {
    const merged = { ...((layoutState.current.value as { positions?: Record<string, unknown> } | null)?.positions ?? {}) } as Record<string, unknown>
    if (pos === null) delete merged[key]
    else merged[key] = pos
    layoutState.current.value = { v: 1, positions: merged, savedAt: 1 }
    return layoutState.current.value
  })
  mocks.layoutReset.mockReset().mockImplementation(() => {
    layoutState.current.value = null
  })
  mocks.layoutRefresh.mockReset().mockResolvedValue(undefined)
  mocks.layoutFlush.mockReset()
  mocks.layoutDispose.mockReset()
  mocks.restartSync.mockReset()
})

// ── i18n key 双语存在（铁律 6）──────────────────────────────────────────
const KEYS = [
  'v2.nav.routeTopology', 'v2.page.routeTopology', 'v2.routeTopology.title', 'v2.routeTopology.hint', 'v2.routeTopology.loadFailed',
  // S26-F3：缩放工具条与右栏占位态文案
  'v2.routeTopology.zoomIn', 'v2.routeTopology.zoomOut', 'v2.routeTopology.zoomFit', 'v2.routeTopology.zoomHint', 'v2.routeTopology.sidePlaceholder',
  // S26-F4b：占位态里的共享段面板入口按钮
  'v2.routeTopology.openShared',
  // S27-W1：布局（「＋」可访问名 / 保存状态）+ 右栏标签页 + 空状态
  'v2.routeTopology.addNode', 'v2.routeTopology.layoutSaving', 'v2.routeTopology.layoutOffline',
  'v2.routeTopology.tabOverview', 'v2.routeTopology.tabPlugins', 'v2.routeTopology.empty',
  // S29-U1：自动排版（按钮 / 置灰提示 / 撤销条文案 / 失败提示）
  'v2.routeTopology.autoLayout', 'v2.routeTopology.autoLayoutIdle', 'v2.routeTopology.autoLayoutDone', 'v2.routeTopology.autoLayoutFailed'
]

describe('v2 route topology — i18n key 双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('v2 route topology — 无指标画图（节点数 + 不出现指标 / 健康 DOM + 不调流量审计接口）', () => {
  // S26-F3 追加 B：gateway 起点模式 → 固定合成只剩网关 1 个，计数 = 接口节点数 + 1
  it('节点数 = 接口节点数 5 + 固定合成 1（网关）= 6；卡片标题与副标题来自 v2.routeTopology.*', async () => {
    const { wrapper } = await factory()
    expect(nodesAll(wrapper).length).toBe(6)
    expect(wrapper.find('[data-testid="topo-node-gateway"]').exists()).toBe(true)
    expect(one(wrapper, 'rt-canvas').text()).toContain(t('v2.routeTopology.title'))
    expect(one(wrapper, 'rt-canvas').text()).toContain(t('v2.routeTopology.hint'))
  })

  it('不出现任何指标 / 健康 DOM：kpi-requests / topo-qps / topo-p95 / topo-up-* / pending-card / events-card / upstream-card / 来源徽章', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'kpi-requests').exists()).toBe(false)
    expect(one(wrapper, 'kpi-qps').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="kpi-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-qps"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-p95"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="topo-up-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="topo-dot"]').exists()).toBe(false)
    expect(one(wrapper, 'pending-card').exists()).toBe(false)
    expect(one(wrapper, 'events-card').exists()).toBe(false)
    expect(one(wrapper, 'upstream-card').exists()).toBe(false)
    expect(one(wrapper, 'overview-source-hint').exists()).toBe(false)
  })

  it('不调用 traffic-summary 与审计接口（fetchTrafficSummary / listAuditLogs 零调用）', async () => {
    await factory()
    expect(mocks.fetchTrafficSummary).not.toHaveBeenCalled()
    expect(mocks.listAuditLogs).not.toHaveBeenCalled()
  })

  it('源码契约（fs）：页面不引用流量 / 审计 / 指标源徽章，接线 show-lifecycle + pan-zoom + gateway 起点 + 配置模式 routeInfo；refit-key 只承载布局落地补适应（选中仍不重适应，S27-W1-D1 收口）', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../Topology.vue'), 'utf-8')
    expect(source).not.toContain('fetchTrafficSummary')
    expect(source).not.toContain('listAuditLogs')
    expect(source).not.toContain('MetricSourceBadge')
    expect(source).toContain('show-lifecycle')
    expect(source).toContain('pan-zoom')
    expect(source).toContain("origin: 'gateway'")
    expect(source).toContain('compact: true')
    // S27-W1-D1（2b）：refit-key 语义从「选中重适应」改为「布局 load/refresh/reset 落地后补一次适应」——
    // 选中 / 切换 / 取消仍不得改变地图变换（由 799 行行为用例继续钉死）
    expect(source).toContain(':refit-key="layoutRefitKey"')
    // S26-FV3：is-full 下收掉 FcSection 自带底部 padding，卡片底边只留外壳 16px（高度用满收口）
    expect(source).toContain('padding-bottom: 0')
    expect(source).toContain('routeInfo')
  })

  // S26-F3 追加 B：只去掉「客户端」与「插件链」两个固定节点，起点 = 网关集群
  it('无 client / chain-global 节点（S26-F3 追加 B）；节点 path 仍来自 listRoutes（配置）：d1=/api/**、b1=/api/user/**；无配置的 dr1 用占位 —', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid="topo-node-client"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="topo-node-chain-global"]').exists()).toBe(false)
    expect(node(wrapper, 'dispatch-d1').text()).toContain('/api/**')
    expect(node(wrapper, 'backend-b1').text()).toContain('/api/user/**')
    expect(node(wrapper, 'backend-dr1').text()).toContain(t('v2.routes.placeholder'))
  })

  it('生命周期角标（show-lifecycle）：草稿 / 已下线 / 变更中出 topo-status-tag，已发布与缺省不出；草稿与已下线降饱和（is-draft，grayscale 滤镜承担）', async () => {
    const { wrapper } = await factory()
    const tags = wrapper.findAll('[data-testid="topo-status-tag"]')
    expect(tags.length).toBe(3)
    expect(tags.map((x) => x.attributes('data-state'))).toEqual(['DRAFT', 'OFFLINE', 'CHANGING'])
    expect(tags[0].text()).toBe(t('v2.routes.statusDraft'))
    expect(tags[1].text()).toBe(t('v2.routes.statusOffline'))
    expect(tags[2].text()).toBe(t('v2.routes.statusChanging'))
    // 降饱和 = is-draft 类（isDraftDim：draft 或 showLifecycle 下的 OFFLINE；类名沿既有契约）
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-draft')
    expect(node(wrapper, 'backend-b2').classes()).toContain('is-draft')
    expect(node(wrapper, 'backend-b3').classes()).not.toContain('is-draft')
    expect(node(wrapper, 'dispatch-d1').classes()).not.toContain('is-draft')
    // 现状草稿角标被生命周期角标取代（showLifecycle=true 不出 topo-draft-tag）
    expect(wrapper.find('[data-testid="topo-draft-tag"]').exists()).toBe(false)
  })
})

// ══ S27-W1：布局存储接线（服务端为主、本机缓存）══════════════════════════
describe('v2 route topology — S27-W1 布局存储接线', () => {
  it('挂载触发 layout.load 一次（与两源并行）；layoutKey=route-topology；syncState=idle 时无保存提示', async () => {
    const { wrapper } = await factory()
    expect(mocks.layoutLoad).toHaveBeenCalledTimes(1)
    expect(layoutState.opts?.layoutKey).toBe('route-topology')
    expect(one(wrapper, 'rt-layout-sync').exists()).toBe(false)
  })

  it('服务端 positions 同时进布局与组件：节点渲染位置用覆盖值（left/top 内联样式）', async () => {
    layoutState.current.value = { v: 1, positions: { 'backend-b1': { x: 333, y: 444 } }, savedAt: 1 }
    const { wrapper } = await factory()
    const style = node(wrapper, 'backend-b1').attributes('style') ?? ''
    expect(style).toContain('left: 333px')
    expect(style).toContain('top: 444px')
    // 未覆盖的节点保持自动布局位置
    expect(node(wrapper, 'dispatch-d1').attributes('style')).not.toContain('left: 333px')
  })

  it('nodeMove → layout.patch(key, pos)（拖动 / Shift+方向上抛同一出口）', async () => {
    const { wrapper } = await factory()
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-b1', x: 120, y: 80 })
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 120, y: 80 })
  })

  it('nodeMove 负坐标钳到 ≥ 0（画布包围盒只向右 / 下增长，负值会把节点拖出画布）', async () => {
    const { wrapper } = await factory()
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-b1', x: -30, y: -5 })
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 0, y: 0 })
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-b1', x: 10, y: -2 })
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenLastCalledWith('backend-b1', { x: 10, y: 0 })
  })

  // S29-U1：自动排版取代「重置布局 + 确认框」——完整执行 / 撤销 / 失败 / 防连点契约见下方
  // S29-U1 专组；这里只钉权限内通用接线（emit → 执行）。
  it('autoLayout → 不弹确认直接 layout.reset（S29-U1 起无确认框）', async () => {
    layoutState.current.value = { v: 1, positions: { 'backend-b1': { x: 333, y: 444 } }, savedAt: 1 }
    const { wrapper } = await factory({ canEdit: true })
    wrapper.findComponent(TopologyGraph).vm.$emit('autoLayout')
    await flushPromises()
    expect(mocks.fcConfirm, '不再弹确认框').not.toHaveBeenCalled()
    expect(mocks.layoutReset).toHaveBeenCalledTimes(1)
  })

  it('writable 随 canEdit(route)：有权限 true / 无权限 false（零写请求路径由存储层钉）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    expect(layoutState.opts?.writable?.()).toBe(true)
    await wrapper.unmount()
    wrappers.pop()
    await factory()
    expect(layoutState.opts?.writable?.()).toBe(false)
  })

  it('syncState 提示：pending=保存中 / offline=离线稍后重试 / loading 与 synced 不显示；提示是地图卡浮层（D-2：不在工具条行内）', async () => {
    const { wrapper } = await factory()
    layoutState.syncState.value = 'pending'
    await flushPromises()
    expect(one(wrapper, 'rt-layout-sync').exists()).toBe(true)
    expect(one(wrapper, 'rt-layout-sync').text()).toBe(t('v2.routeTopology.layoutSaving'))
    expect(one(wrapper, 'rt-layout-sync').attributes('data-state')).toBe('pending')
    // S27-W1-D-2：提示是 rt-canvas 卡内浮层，不占工具条行宽度——出现/消失零布局位移
    expect(one(wrapper, 'rt-canvas').find('[data-testid="rt-layout-sync"]').exists()).toBe(true)
    expect(wrapper.find('.rt-toolbar-line').find('[data-testid="rt-layout-sync"]').exists()).toBe(false)
    layoutState.syncState.value = 'offline'
    await flushPromises()
    expect(one(wrapper, 'rt-layout-sync').text()).toBe(t('v2.routeTopology.layoutOffline'))
    layoutState.syncState.value = 'synced'
    await flushPromises()
    expect(one(wrapper, 'rt-layout-sync').exists()).toBe(false)
    layoutState.syncState.value = 'loading'
    await flushPromises()
    expect(one(wrapper, 'rt-layout-sync').exists()).toBe(false)
  })

  it('DEF-2：自动排版执行后无视 mapTouched 强制补适应（refitKey +1 且碰图标志复位；S29-U1 起无确认框）', async () => {
    layoutState.current.value = { v: 1, positions: { 'backend-b1': { x: 333, y: 444 } }, savedAt: 1 }
    const { wrapper } = await factory({ canEdit: true })
    // 模拟「用户碰过地图」（拖出右缘后再点自动排版——点钮本身也会在捕获层置位）
    await one(wrapper, 'rt-canvas').trigger('pointerdown')
    const graph = wrapper.findComponent(TopologyGraph)
    const n0 = graph.props('refitKey') as number
    wrapper.findComponent(TopologyGraph).vm.$emit('autoLayout')
    await flushPromises()
    expect(mocks.fcConfirm).not.toHaveBeenCalled()
    expect(mocks.layoutReset).toHaveBeenCalledTimes(1)
    expect(graph.props('refitKey')).toBe(n0 + 1)
    // 碰图标志已复位：此后的外部布局落地恢复「未碰图则补适应」的默认语义
    mocks.layoutRefresh.mockResolvedValue(undefined)
    await refreshLayoutOnce(wrapper)
    expect(graph.props('refitKey')).toBe(n0 + 2)
  })

  /** DEF-2 用例辅助：走页面真实入口触发一次 refreshLayout（面板 changed → reloadAll → refresh） */
  async function refreshLayoutOnce(wrapper: ReturnType<typeof mount>) {
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
  }

  it('卸载 → layout.dispose（清定时器 + 尽力补传）', async () => {
    const { wrapper } = await factory()
    expect(mocks.layoutDispose).not.toHaveBeenCalled()
    await wrapper.unmount()
    wrappers.pop()
    expect(mocks.layoutDispose).toHaveBeenCalledTimes(1)
  })

  it('窗口重新可见（visibilitychange visible）→ layout.refresh；卸载后不再响应', async () => {
    await factory()
    expect(mocks.layoutRefresh).not.toHaveBeenCalled()
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    expect(mocks.layoutRefresh).toHaveBeenCalledTimes(1)
    wrappers[0]?.unmount()
    wrappers.length = 0
    document.dispatchEvent(new Event('visibilitychange'))
    await flushPromises()
    expect(mocks.layoutRefresh).toHaveBeenCalledTimes(1)
  })

  it('源码契约（fs）：布局存储只用 patch / reset（多用户共用布局，页面不整份 save）+ positions 双传 + 可见性刷新', () => {
    const source = fs.readFileSync(path.resolve(__dirname, '../Topology.vue'), 'utf-8')
    expect(source).toContain('createServerTopologyLayoutStore')
    expect(source).toContain("layoutKey: 'route-topology'")
    expect(source).not.toContain('layout.save')
    expect(source).not.toContain('.save(')
    expect(source).toContain(':positions="positions"')
    // useTopologyLayout 选项同样传 positions 与 globalChain
    expect(source).toMatch(/compact: true,\s*\n\s*positions,\s*\n\s*globalChain\s*\n\s*\}/)
    expect(source).toContain('visibilitychange')
    expect(source).toContain('layout.dispose()')
  })
})

// ══ S29-U1：自动排版（一键回自动布局 + 10s 撤销窗口）══════════════════════
// 契约（票面 A）：点「自动排版」直接执行不弹确认 → layout.reset（清服务端 + 本机）→
// 强制重新适应 → 出 10s 撤销条「已自动排版 · [撤销]」；撤销 = 执行前的全部手动位置原样
// 逐条 patch 写回（服务端合并语义）+ 恢复本机视图；超时落定；执行中防重复点击；接口
// 失败（reset 落 syncState=offline）→ 明确提示 + 原位置原样写回（不留半成品）；无手动
// 位置按钮置灰并提示、点击不发请求；与删除撤销条同列堆叠互不覆盖。
describe('v2 route topology — S29-U1 自动排版（无确认执行 + 10s 撤销）', () => {
  /** 带两条手动位置的挂载（撤销 / 失败写回的断言数据源） */
  async function factoryWithLayout(canEdit = true) {
    layoutState.current.value = {
      v: 1,
      positions: { 'backend-b1': { x: 333, y: 444 }, 'dispatch-d1': { x: 50, y: 60 } },
      savedAt: 1
    }
    return factory({ canEdit })
  }

  it('点击 → 不弹确认 → layout.reset 恰一次 → refitKey+1 → 撤销条出现（10s 倒计时文案）；执行后按钮置灰', async () => {
    const { wrapper } = await factoryWithLayout()
    const graph = wrapper.findComponent(TopologyGraph)
    const n0 = graph.props('refitKey') as number
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm, '不弹确认框').not.toHaveBeenCalled()
    expect(mocks.layoutReset).toHaveBeenCalledTimes(1)
    expect(graph.props('refitKey')).toBe(n0 + 1)
    expect(one(wrapper, 'rt-layout-undo').exists(), '撤销条出现').toBe(true)
    expect(one(wrapper, 'rt-layout-undo').text()).toContain(t('v2.routeTopology.autoLayoutDone'))
    expect(one(wrapper, 'rt-layout-undo-countdown').text()).toBe('10s') // v2.routes.delUndoCountdown {n} 插值
    expect(one(wrapper, 'rt-layout-undo-btn').text()).toBe(t('v2.routes.delUndoBtn'))
    // 位置已清 → 按钮置灰（提示「当前已是自动排版」）
    expect(one(wrapper, 'topo-auto-layout').attributes('disabled')).toBeDefined()
    expect(one(wrapper, 'topo-auto-layout').attributes('title')).toBe(t('v2.routeTopology.autoLayoutIdle'))
  })

  it('点撤销 → 执行前的全部手动位置逐条 patch 原样写回 + 撤销条消失', async () => {
    const { wrapper } = await factoryWithLayout()
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    mocks.layoutPatch.mockClear()
    await one(wrapper, 'rt-layout-undo-btn').trigger('click')
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 333, y: 444 })
    expect(mocks.layoutPatch).toHaveBeenCalledWith('dispatch-d1', { x: 50, y: 60 })
    expect(one(wrapper, 'rt-layout-undo').exists()).toBe(false)
  })

  // S29-F1 评审补钉：撤销 = 完整回到执行前快照。执行后又拖动了快照外的节点（执行前无手动
  // 位置）再点撤销——旧实现只 patch 快照内的键，新拖的键留在服务端与本机 → 半截恢复
  //（同一动作、结果却取决于该节点执行前是否恰好有位置，不一致且违背「恢复执行前视图」）。
  it('执行后又拖动新节点再点撤销：快照外的键以 null 清除（PATCH null = 删键，契约 §22.3），完整回到快照', async () => {
    const { wrapper } = await factoryWithLayout()
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    // 执行后用户拖动一个执行前没有手动位置的节点
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-c9', x: 120, y: 80 })
    await flushPromises()
    expect((layoutState.current.value as { positions: Record<string, { x: number; y: number }> } | null)?.positions?.['backend-c9']).toEqual({ x: 120, y: 80 })
    mocks.layoutPatch.mockClear()
    await one(wrapper, 'rt-layout-undo-btn').trigger('click')
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 333, y: 444 })
    expect(mocks.layoutPatch).toHaveBeenCalledWith('dispatch-d1', { x: 50, y: 60 })
    expect(mocks.layoutPatch, '快照外新增键清 null').toHaveBeenCalledWith('backend-c9', null)
    expect((layoutState.current.value as { positions: Record<string, unknown> } | null)?.positions?.['backend-c9']).toBeUndefined()
    expect(one(wrapper, 'rt-layout-undo').exists()).toBe(false)
  })

  // S29-F1 评审补钉：执行后又拖动「快照内已有位置」的节点再撤销 → 恢复为快照值（覆盖执行后拖动值），
  // 且只 patch 该键一次（先清后写的顺序不得产生多余写）。
  it('执行后又拖动快照内节点再点撤销：恢复为快照值（执行后拖动值一并回滚）', async () => {
    const { wrapper } = await factoryWithLayout()
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-b1', x: 11, y: 22 })
    await flushPromises()
    mocks.layoutPatch.mockClear()
    await one(wrapper, 'rt-layout-undo-btn').trigger('click')
    await flushPromises()
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 333, y: 444 })
    expect(mocks.layoutPatch).not.toHaveBeenCalledWith('backend-b1', { x: 11, y: 22 })
    expect((layoutState.current.value as { positions: Record<string, { x: number; y: number }> } | null)?.positions?.['backend-b1']).toEqual({ x: 333, y: 444 })
  })

  // S29-F1 评审补钉：页面卸载时撤销窗口收口（closeLayoutUndo），卸载后定时器不再触发任何写回。
  it('页面卸载清撤销窗口计时器：卸载后推进 20s 无 patch 写回、无异常', async () => {
    vi.useFakeTimers()
    try {
      const { wrapper } = await factoryWithLayout()
      await one(wrapper, 'topo-auto-layout').trigger('click')
      await flushPromises()
      expect(one(wrapper, 'rt-layout-undo').exists()).toBe(true)
      wrapper.unmount()
      wrappers.pop()
      const errSpy = vi.spyOn(console, 'error')
      vi.advanceTimersByTime(20000)
      await flushPromises()
      expect(mocks.layoutPatch, '卸载后无定时器写回').not.toHaveBeenCalled()
      expect(errSpy).not.toHaveBeenCalled()
      errSpy.mockRestore()
    } finally {
      vi.useRealTimers()
    }
  })

  it('10s 超时 → 撤销条消失、不再可撤销（无 patch 写回）', async () => {
    vi.useFakeTimers()
    try {
      const { wrapper } = await factoryWithLayout()
      await one(wrapper, 'topo-auto-layout').trigger('click')
      await flushPromises()
      expect(one(wrapper, 'rt-layout-undo').exists()).toBe(true)
      mocks.layoutPatch.mockClear()
      vi.advanceTimersByTime(10100)
      await flushPromises()
      expect(one(wrapper, 'rt-layout-undo').exists()).toBe(false)
      expect(mocks.layoutPatch, '超时落定：不写回').not.toHaveBeenCalled()
    } finally {
      vi.useRealTimers()
    }
  })

  it('执行中连点只执行一次（reset 在途时再点不触发第二次）', async () => {
    let resolveReset: () => void = () => {}
    mocks.layoutReset.mockImplementation(() => new Promise<void>((res) => { resolveReset = res }))
    const { wrapper } = await factoryWithLayout()
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await one(wrapper, 'topo-auto-layout').trigger('click')
    resolveReset()
    await flushPromises()
    expect(mocks.layoutReset).toHaveBeenCalledTimes(1)
  })

  it('失败（reset 落 offline）→ toast.error 明确提示 + 原位置逐条写回（不留半成品）+ 不出撤销条', async () => {
    const { wrapper } = await factoryWithLayout()
    mocks.layoutReset.mockImplementation(() => {
      layoutState.syncState.value = 'offline'
      return Promise.resolve()
    })
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    expect(mocks.toast.error, '明确失败提示').toHaveBeenCalledTimes(1)
    expect(mocks.layoutPatch).toHaveBeenCalledWith('backend-b1', { x: 333, y: 444 })
    expect(mocks.layoutPatch).toHaveBeenCalledWith('dispatch-d1', { x: 50, y: 60 })
    expect(one(wrapper, 'rt-layout-undo').exists()).toBe(false)
    expect(one(wrapper, 'rt-layout-sync').exists(), '离线浮层提示同源可见').toBe(true)
  })

  it('无手动位置 → 按钮置灰 + 提示「当前已是自动排版」；点击不发 reset', async () => {
    const { wrapper } = await factory({ canEdit: true })
    const btn = one(wrapper, 'topo-auto-layout')
    expect(btn.attributes('disabled')).toBeDefined()
    expect(btn.attributes('title')).toBe(t('v2.routeTopology.autoLayoutIdle'))
    expect(btn.attributes('aria-label')).toBe(t('v2.routeTopology.autoLayoutIdle'))
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.layoutReset).not.toHaveBeenCalled()
    expect(one(wrapper, 'rt-layout-undo').exists()).toBe(false)
  })

  it('与删除撤销条同时出现：同一左下撤销列容器内堆叠（两项同时可见，互不覆盖）', async () => {
    const { wrapper } = await factoryWithLayout()
    // 先开删除撤销条（右键 → 删除 → 确认）
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    ;(menuEl('rt-menu-delete') as HTMLElement).click()
    await flushPromises()
    expect(one(wrapper, 'rt-undo-b1').exists()).toBe(true)
    // 再执行自动排版
    await one(wrapper, 'topo-auto-layout').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-layout-undo').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-b1').exists()).toBe(true)
    // 同一个撤销列容器（.rt-undo-bar）内 → flex 列堆叠，天然不重叠
    const bar = wrapper.find('[data-testid="rt-undo-bar"]')
    expect(bar.find('[data-testid="rt-layout-undo"]').exists()).toBe(true)
    expect(bar.find('[data-testid="rt-undo-b1"]').exists()).toBe(true)
  })
})

// ══ S27-W1：右栏标签页（概览 / 插件）════════════════════════════════════
describe('v2 route topology — S27-W1 右栏标签页（概览 / 插件）', () => {
  it('点路由 → 默认「概览」：rt-tabs 出现、rt-overview 渲染、插件面板不出；切「插件」→ rpp-panel；切回「概览」恢复', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'rt-tabs').exists()).toBe(true)
    expect(one(wrapper, 'rt-tab-overview').attributes('aria-selected')).toBe('true')
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-tab-plugins').attributes('aria-selected')).toBe('true')
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rpp-route-id').text()).toBe('b1')
    expect(one(wrapper, 'rt-overview').exists()).toBe(false)
    await one(wrapper, 'rt-tab-overview').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
  })

  it('切到别的路由保持当前标签（「插件」下点别的节点仍显示插件面板）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-tab-plugins').attributes('aria-selected')).toBe('true')
    expect(one(wrapper, 'rpp-route-id').text()).toBe('d1')
  })

  it('概览面板内容：名称 / 状态徽标 / 路径（route 取自 listRoutes 树按 id 展平）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-overview-name').text()).toBe('user_service')
    expect(one(wrapper, 'rt-overview-status').exists()).toBe(true)
    expect(one(wrapper, 'rt-overview-path').text()).toContain('/api/user/**')
    expect(one(wrapper, 'rt-overview-upstream').text()).toBeTruthy()
  })

  it('网关选中 → 网关节点 data-selected（selected-node-key="gateway"）+ 共享段面板；路由标签页退场', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'gateway').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
    // 切到路由节点：网关高亮摘除
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'gateway').attributes('data-selected')).toBeUndefined()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
  })

  it('busy（删除 committing 在途）期间概览操作区禁用（props.busy；被删路由的节点先消失，此时选中别的路由看）', async () => {
    vi.useFakeTimers()
    try {
      let resolveDelete: (v: unknown) => void = () => {}
      mocks.deleteRoute.mockImplementation(() => new Promise((res) => { resolveDelete = res }))
      const { wrapper } = await factory({ canEdit: true })
      await node(wrapper, 'backend-b1').trigger('click')
      await flushPromises()
      expect(wrapper.findComponent(RouteOverviewPanel).props('busy')).toBe(false)
      await one(wrapper, 'rt-act-delete').trigger('click')
      await flushPromises()
      // b1 已乐观移除 → 右栏回占位态；改选仍在地图上的 d1 继续用概览
      expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
      await node(wrapper, 'dispatch-d1').trigger('click')
      await flushPromises()
      expect(wrapper.findComponent(RouteOverviewPanel).props('busy')).toBe(false)
      // b1 撤销窗口到期 → 真删在途 = busy → d1 的概览操作区整体禁用
      vi.advanceTimersByTime(5100)
      await flushPromises()
      expect(wrapper.findComponent(RouteOverviewPanel).props('busy')).toBe(true)
      resolveDelete({ code: 0, data: null })
      await flushPromises()
      expect(wrapper.findComponent(RouteOverviewPanel).props('busy')).toBe(false)
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('v2 route topology — 选中态与侧栏编排（S25-F2b 交互随迁；S27-W1 起默认「概览」标签）', () => {
  it('路由节点空格 = 单击语义（选中开右栏默认概览标签，不导航）', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('keydown.space')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('双击 / Enter：未发布节点打开页内编辑弹窗；已发布节点选中展开概览', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('dblclick')
    await flushPromises()
    const editForm = wrapper.findComponent({ name: 'RouteEditFormStub' })
    expect(editForm.exists()).toBe(true)
    expect(editForm.props('routeId')).toBe('b1')
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    editForm.vm.$emit('close')
    await flushPromises()
    await node(wrapper, 'dispatch-d1').trigger('keydown.enter')
    await flushPromises()
    expect(node(wrapper, 'dispatch-d1').attributes('data-selected')).toBe('true')
  })

  // S26-F4b：网关节点单击 = 选中 gateway 模式 → 右栏共享段面板；S27-W1 起网关节点
  // 自身带选中高亮（selected-node-key="gateway"）
  it('网关集群节点单击 → 共享段面板打开（路由面板不显示、占位态退场）；空格同义', async () => {
    const { wrapper } = await factory()
    // 默认已选中集群网关节点
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(node(wrapper, 'gateway').attributes('data-selected')).toBe('true')
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(false)
    // 空格 = 单击语义（幂等：面板已在 gateway 模式）
    await node(wrapper, 'gateway').trigger('keydown.space')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
  })

  it('关闭（rpp-close，插件标签下）/ 面板内 Esc → 清选中并焦点回来源节点', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(true)
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
    // Esc 路径：重开 → 面板根 keydown.esc → 同样清选中回焦点
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-panel').trigger('keydown.esc')
    await flushPromises()
    expect(one(wrapper, 'rpp-panel').exists()).toBe(false)
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })

  it('面板 changed → 拓扑与路由清单各重拉一次；面板内切换路由（update:routeId）→ 画布选中跟随', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
    // 面板内切换路由：v-model:routeId 回写 → 选中态跟随
    await one(wrapper, 'rpp-emit-switch').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b2').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
  })

  // S26-FV（A2.4 真浏览器核验发现）：≤1100px 单列时选中后侧栏滚入视野；面板五源并发取数
  // 异步撑高侧栏 → nextTick 一次『nearest』量的是骨架高度（不动），面板长高后必须补滚，
  // 否则侧栏大半仍落在折叠线下（真实浏览器 1000×800 实测 top=553 不动，总览同为场景 top=253）
  it('S26-FV：≤1100px 选中后侧栏滚入视野（nearest），面板异步撑高后补滚（ResizeObserver 期间）', async () => {
    const seen: unknown[] = []
    // jsdom 不实现 scrollIntoView：缺省先补 no-op 再 spy（finally 里若为本例补的则撤掉）
    const proto = HTMLElement.prototype as unknown as { scrollIntoView?: () => void }
    const added = !proto.scrollIntoView
    if (added) proto.scrollIntoView = () => {}
    const scrollSpy = vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (this: HTMLElement, arg: unknown) {
      if (this.getAttribute('data-testid') === 'rt-side') seen.push(arg)
    })
    const created: Array<{ cb: (entries: unknown[]) => void }> = []
    class RoStub {
      cb: (entries: unknown[]) => void
      constructor(cb: (entries: unknown[]) => void) { this.cb = cb; created.push(this) }
      observe(): void {}
      unobserve(): void {}
      disconnect(): void {}
    }
    ;(window as unknown as { ResizeObserver?: unknown }).ResizeObserver = RoStub as unknown as typeof ResizeObserver
    const realMatchMedia = window.matchMedia
    vi.spyOn(window, 'matchMedia').mockImplementation(((q: string) => ({
      matches: q === '(max-width: 1100px)', media: q, onchange: null,
      addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false
    })) as unknown as typeof window.matchMedia)
    try {
      const { wrapper } = await factory()
      await node(wrapper, 'backend-b1').trigger('click')
      await flushPromises()
      // 既有机制：选中即对 rt-side 滚一次（block: nearest，与总览 .ov-side 同款）
      expect(seen.length).toBeGreaterThanOrEqual(1)
      expect(seen[0]).toMatchObject({ block: 'nearest' })
      // 新增：面板异步撑高 → 观察器重滚（真实路径 = 面板取数回来把 rt-side 撑出折叠线）
      expect(created.length, '选中后应挂一个面板撑高观察器（窄视口限定）').toBe(1)
      created[0].cb([])
      expect(seen.length).toBeGreaterThanOrEqual(2)
      expect(seen[seen.length - 1]).toMatchObject({ block: 'nearest' })
    } finally {
      scrollSpy.mockRestore()
      if (added) delete proto.scrollIntoView
      vi.mocked(window.matchMedia).mockRestore()
      if (realMatchMedia) window.matchMedia = realMatchMedia
      delete (window as unknown as { ResizeObserver?: unknown }).ResizeObserver
    }
  })
})

describe('v2 route topology — 加载失败态（两份都成功才画图，任一失败 → 错误条 + 重试）', () => {
  it('拓扑失败 → rt-error 错误条 + rt-error-retry 重试钮；地图不渲染；重试成功后恢复', async () => {
    mocks.getTopology.mockRejectedValue(new Error('topo down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(one(wrapper, 'rt-error').text()).toContain(t('v2.routeTopology.loadFailed'))
    expect(one(wrapper, 'rt-error-retry').exists()).toBe(true)
    expect(nodesAll(wrapper).length).toBe(0)
    mocks.getTopology.mockResolvedValue(defaultTopology())
    await one(wrapper, 'rt-error-retry').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(false)
    // S26-F3 追加 B：gateway 起点模式 → 恢复后节点数 = 接口 5 + 固定 1（原 8 = 5 + 3）
    expect(nodesAll(wrapper).length).toBe(6)
  })

  it('路由清单失败（拓扑成功）→ 同样出错误条且不画图（两份都成功才画图）', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('routes down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(nodesAll(wrapper).length).toBe(0)
  })

  // S26-FV（A2.2）：失败后不得残留上一次成功时的半截地图与选中态 —— 路由被删 /
  // 选中路由不在新拓扑里时右栏回到占位态（S26-F3 追加 A：右栏固定两列常驻，无 data-selected 残留）
  it('S26-FV：重拉后选中路由不在新拓扑（路由被删）→ 右栏回占位态、选中清空、地图仍在', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    // changed → 重拉：新拓扑里 b1 已删（路由被删），拓扑整体仍成功（插件面板 changed 出口）
    const topo = defaultTopology()
    topo.nodes = topo.nodes.filter((n) => n.id !== 'b1')
    topo.edges = topo.edges.filter((e) => e.target_id !== 'b1' && e.source_id !== 'b1')
    mocks.getTopology.mockResolvedValue(topo)
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(false)
    expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(node(wrapper, 'backend-b1').exists()).toBe(false)
    expect(node(wrapper, 'dispatch-d1').exists()).toBe(true)
  })

  it('S26-FV：重拉失败（拓扑由成功转失败）→ 错误条 + 选中态不残留（右栏回占位态）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    mocks.getTopology.mockRejectedValue(new Error('topo down again'))
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
  })

  // S26-F3 追加 A：地图容器不再随选中变化 → 选中 / 切换 / 取消都不改变地图变换（真浏览器缩放不变核验归 FV）
  it('选中 / 切换 / 取消不改变地图变换（不再 refit）', async () => {
    const { wrapper } = await factory()
    const stageStyle = () => wrapper.find('.topo-stage').attributes('style') ?? ''
    const s0 = stageStyle()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
    // 取消 = 关闭面板（插件标签下 rpp-close）
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(stageStyle()).toBe(s0)
  })
})

// ══ S27-W1：节点右键菜单（与概览操作区共用 onRouteAction）═════════════════
describe('v2 route topology — S27-W1 节点右键菜单', () => {
  it('无权限 × DRAFT：所有写操作条目均不显示', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    for (const key of ['edit', 'quickPublish', 'offline', 'copy', 'delete']) {
      expect(menuEl(`rt-menu-${key}`), `不应有 ${key}`).toBeNull()
    }
  })

  it('有权限 × DRAFT：edit/quickPublish/copy/delete 出现，offline 仍不出（仅 PUBLISHED）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    for (const key of ['edit', 'quickPublish', 'copy', 'delete']) {
      expect(menuEl(`rt-menu-${key}`), `应有 ${key}`).not.toBeNull()
    }
    expect(menuEl('rt-menu-offline')).toBeNull()
  })

  it('有权限 × PUBLISHED 分发：offline 与 copy 出现 / edit·quickPublish·delete 不出', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'dispatch-d1').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-offline')).not.toBeNull()
    expect(menuEl('rt-menu-copy')).not.toBeNull()
    expect(menuEl('rt-menu-edit')).toBeNull()
    expect(menuEl('rt-menu-quickPublish')).toBeNull()
    expect(menuEl('rt-menu-delete')).toBeNull()
  })

  it('选中「编辑」→ 打开页内编辑弹窗 + 菜单关闭', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-edit')).not.toBeNull()
    ;(menuEl('rt-menu-edit') as HTMLElement).click()
    await flushPromises()
    await nextTick()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(menuEl('rt-menu-edit')).toBeNull()
    const editForm = wrapper.findComponent({ name: 'RouteEditFormStub' })
    expect(editForm.exists()).toBe(true)
    expect(editForm.props('routeId')).toBe('b1')
  })

  it('Esc 关闭 → 菜单收起 + 焦点回来源节点', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    await nextTick()
    expect(menuEl('rt-menu-copy')).toBeNull()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })

  it('网关节点右键不出菜单', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-copy')).toBeNull()
  })

  it('菜单选中 delete → 走删除流（确认 + 节点先消失 + 撤销条出现，真删未发）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    ;(menuEl('rt-menu-delete') as HTMLElement).click()
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.deleteRoute).not.toHaveBeenCalled()
    expect(node(wrapper, 'backend-b1').exists()).toBe(false)
    expect(one(wrapper, 'rt-undo-bar').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-b1').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-countdown-b1').text()).toBe('5s')
  })
})

// ══ S27-W1：概览操作区（页内编辑弹窗 + 执行类，与右键菜单共用 onRouteAction）══════
describe('v2 route topology — S27-W1 概览操作区动作', () => {
  it('edit → 打开页内编辑弹窗 RouteEditForm（URL 不变），保存后关窗并重拉两源', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'rt-act-edit').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    const editForm = wrapper.findComponent({ name: 'RouteEditFormStub' })
    expect(editForm.exists()).toBe(true)
    expect(editForm.props('routeId')).toBe('b1')
    editForm.vm.$emit('saved')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'RouteEditFormStub' }).exists()).toBe(false)
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
  })

  it('quickPublish → bulkPublishRoutes([id]) + restartSync（S27-X1：卡头同步 chip 的 expose，非工具条）+ 两源重拉', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    await one(wrapper, 'rt-act-quickPublish').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledWith(['b1'])
    expect(mocks.restartSync).toHaveBeenCalledTimes(1)
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
  })

  it('offline → offlineRoute(id) + 重拉（仅 PUBLISHED 出钮）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    await one(wrapper, 'rt-act-offline').trigger('click')
    await flushPromises()
    expect(mocks.offlineRoute).toHaveBeenCalledWith('d1')
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
  })

  it('copy → duplicateRoute(id)；成功后重拉拓扑与路由清单（副本上地图）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'rt-act-copy').trigger('click')
    await flushPromises()
    expect(mocks.duplicateRoute).toHaveBeenCalledWith('b1')
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
  })

  it('delete → 确认后节点先消失 + 撤销条（倒计时）；撤销 → 节点回来、deleteRoute 不发、条收起', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-act-delete').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(node(wrapper, 'backend-b1').exists()).toBe(false)
    expect(one(wrapper, 'rt-undo-bar').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-b1').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-countdown-b1').text()).toBe('5s')
    expect(one(wrapper, 'rt-undo-btn-b1').attributes('disabled')).toBeUndefined()
    // 撤销：节点回来、条收起、真删不发
    await one(wrapper, 'rt-undo-btn-b1').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').exists()).toBe(true)
    expect(one(wrapper, 'rt-undo-bar').exists()).toBe(false)
    expect(mocks.deleteRoute).not.toHaveBeenCalled()
  })

  it('delete 超时 → 真删 deleteRoute(id) + 静默收尾（节点不再回来）；committing 期撤销钮禁用', async () => {
    vi.useFakeTimers()
    try {
      let resolveDelete: (v: unknown) => void = () => {}
      mocks.deleteRoute.mockImplementation(() => new Promise((res) => { resolveDelete = res }))
      const { wrapper } = await factory({ canEdit: true })
      await node(wrapper, 'backend-b1').trigger('click')
      await flushPromises()
      await one(wrapper, 'rt-act-delete').trigger('click')
      await flushPromises()
      expect(one(wrapper, 'rt-undo-btn-b1').attributes('disabled')).toBeUndefined()
      vi.advanceTimersByTime(5100)
      await flushPromises()
      expect(mocks.deleteRoute).toHaveBeenCalledWith('b1')
      // committing 期：撤销钮禁用（busy）
      expect(one(wrapper, 'rt-undo-btn-b1').attributes('disabled')).toBeDefined()
      resolveDelete({ code: 0, data: null })
      await flushPromises()
      // 真删成功：条收起、节点不再回来（拓扑重拉仍含 b1，但已入 removed 永不复活）
      expect(one(wrapper, 'rt-undo-bar').exists()).toBe(false)
      expect(node(wrapper, 'backend-b1').exists()).toBe(false)
    } finally {
      vi.useRealTimers()
    }
  })
})

// ══ S27-W1 → S28-U4b：「＋」创建入口（先弹两项菜单；选中后在页内弹新建窗体，不跳页）══
describe('v2 route topology — S28-U4b 「＋」弹出两项菜单 + 页内新建窗体', () => {
  /** 选中节点 → 点「＋」→ 等菜单开出（返回「＋」定位器；用例自行断言去向） */
  async function openAddMenu(wrapper: ReturnType<typeof mount>, key: string) {
    await node(wrapper, key).trigger('click')
    await flushPromises()
    const add = wrapper.find(`[data-testid="topo-node-add-${key}"]`)
    expect(add.exists(), `点「＋」前 ${key} 应选中出加号`).toBe(true)
    await add.trigger('click')
    await flushPromises()
    return add
  }

  it('网关选中出「＋」→ 直接打开新建路由窗体（DISPATCH，无父挂载），不弹出服务选项', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    expect(wrapper.find('[data-testid="topo-node-add-gateway"]').exists()).toBe(true)
    const add = await openAddMenu(wrapper, 'gateway')
    expect(add.attributes('aria-label')).toBe(t('v2.routeTopology.addNode'))
    expect(menuEl('rt-menu-createRoute')).toBeNull()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open')).toBe(true)
    expect(dlg.props('kind')).toBe('DISPATCH')
    expect(dlg.props('parent')).toBeNull()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('路由节点「＋」弹出两项菜单（新建子路由 / 新建服务）', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'dispatch-d1')
    expect(menuEl('rt-menu-createDispatch')).not.toBeNull()
    expect(menuEl('rt-menu-createRoute')).not.toBeNull()
    expect((menuEl('rt-menu-createDispatch') as HTMLElement).textContent).toContain(t('v2.routeToolbar.createSubRoute'))
    expect((menuEl('rt-menu-createRoute') as HTMLElement).textContent).toContain(t('v2.routeToolbar.createService'))
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('分发「＋」× 两项 → 窗体带父（parent = 该分发 id/名/dispatch），URL 不变', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'dispatch-d1')
    ;(menuEl('rt-menu-createRoute') as HTMLElement).click()
    await flushPromises()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open')).toBe(true)
    expect(dlg.props('kind')).toBe('BACKEND')
    expect(dlg.props('parent')).toEqual({ id: 'd1', name: 'api_gateway', dispatch: true })
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    await one(wrapper, 'rcd-emit-close').trigger('click')
    await flushPromises()
    await openAddMenu(wrapper, 'dispatch-d1')
    ;(menuEl('rt-menu-createDispatch') as HTMLElement).click()
    await flushPromises()
    const dlg2 = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg2.props('kind')).toBe('DISPATCH')
    expect(dlg2.props('parent')).toEqual({ id: 'd1', name: 'api_gateway', dispatch: true })
  })

  it('窗体 created → 关窗 + toast + 两源重拉 + 选中新节点并聚焦', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'gateway')
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    const toastCalls = mocks.toast.success.mock.calls.length
    await one(wrapper, 'rcd-emit-created').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'RouteCreateDialogStub' }).props('open')).toBe(false)
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
    expect(mocks.toast.success.mock.calls.length, '本步恰弹一次成功提示').toBe(toastCalls + 1)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-focused')
  })

  it('窗体未创建关闭 → 焦点回「＋」，不刷新不选中', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'gateway')
    const topoCalls = mocks.getTopology.mock.calls.length
    await one(wrapper, 'rcd-emit-close').trigger('click')
    await flushPromises()
    await nextTick()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-add-gateway')
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
  })

  it('Esc 关闭「＋」菜单 → 收起 + 焦点回那个「＋」按钮', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'dispatch-d1')
    expect(menuEl('rt-menu-createRoute')).not.toBeNull()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    await nextTick()
    expect(menuEl('rt-menu-createRoute')).toBeNull()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-add-dispatch-d1')
  })

  it('互斥（＋菜单 → 右键）：「＋」菜单开着右键节点 → 「＋」菜单收、右键菜单开', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await openAddMenu(wrapper, 'dispatch-d1')
    expect(menuEl('rt-menu-createRoute')).not.toBeNull()
    await node(wrapper, 'backend-b1').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-createRoute')).toBeNull()
    expect(menuEl('rt-menu-copy')).not.toBeNull()
  })

  it('互斥（右键 → ＋菜单）：右键菜单开着点「＋」→ 右键菜单收、「＋」菜单开', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    await node(wrapper, 'dispatch-d1').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-copy')).not.toBeNull()
    await wrapper.find('[data-testid="topo-node-add-dispatch-d1"]').trigger('click')
    await flushPromises()
    expect(menuEl('rt-menu-copy')).toBeNull()
    expect(menuEl('rt-menu-createRoute')).not.toBeNull()
  })

  // S28-FV（F1）：拓扑里有 d1、但路由清单暂时没有（两源异步窗口 / 同步滞后）——从分发节点
  // 「＋」进来仍必须带上父（id/name 取自节点本身），不许静默降级成「无父 = 建成根路由」。
  it('路由清单暂缺该分发（两源滞后）：窗体 parent 仍取自节点（id/name/dispatch），不静默建根路由', async () => {
    mocks.listRoutes.mockResolvedValue([{ id: 'b3', route_name: 'product_service', route_type: 'BACKEND', path: '/api/product/**', status: 'CHANGING', children: [] }])
    const { wrapper, router } = await factory({ canEdit: true })
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    await wrapper.find('[data-testid="topo-node-add-dispatch-d1"]').trigger('click')
    await flushPromises()
    ;(menuEl('rt-menu-createRoute') as HTMLElement).click()
    await flushPromises()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open')).toBe(true)
    expect(dlg.props('parent'), '父必须从节点本身推导，不为 null').toEqual({ id: 'd1', name: 'api_gateway', dispatch: true })
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('后置节点选中不出「＋」；无编辑权限任何节点都不出', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="topo-node-add-backend-b1"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="topo-node-add-"]').exists()).toBe(false)
    await wrapper.unmount()
    wrappers.pop()
    const { wrapper: w2 } = await factory({ canEdit: true })
    await node(w2, 'backend-b1').trigger('click')
    await flushPromises()
    expect(w2.find('[data-testid="topo-node-add-backend-b1"]').exists()).toBe(false)
    // 有权限 + 网关选中才出
    await node(w2, 'gateway').trigger('click')
    await flushPromises()
    expect(w2.find('[data-testid="topo-node-add-gateway"]').exists()).toBe(true)
  })
})

// ══ S27-W1：工具条接线（stub 替身；真件契约见 TopologyToolbar.test.ts）══════
describe('v2 route topology — S27-W1 工具条接线', () => {
  // S30-U1：工具条两钮 → 页内新建窗体（与「＋」入口同一份打开与收口逻辑；URL 不变不跳页）
  it('S30-U1：can-edit 透传；create → 页内窗体 BACKEND（parent=null，URL 不变不跳页；取消关窗不刷新）', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    const stub = wrapper.findComponent({ name: 'TopologyToolbarStub' })
    expect(stub.exists()).toBe(true)
    expect(stub.props('canEdit')).toBe(true)
    const pushSpy = vi.spyOn(router, 'push')
    await one(wrapper, 'rt-emit-create').trigger('click')
    await flushPromises()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open'), '工具条「新建路由」应开窗').toBe(true)
    expect(dlg.props('kind')).toBe('DISPATCH')
    expect(dlg.props('parent')).toBeNull()
    expect(pushSpy, '不得 router.push 跳页').not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    // 未创建取消 → 关窗；不刷新两源、不选中、仍不跳页
    const topoCalls = mocks.getTopology.mock.calls.length
    await one(wrapper, 'rcd-emit-close').trigger('click')
    await flushPromises()
    await nextTick()
    expect(dlg.props('open')).toBe(false)
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBeUndefined()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('S30-U1：createDispatch → 页内窗体 DISPATCH（parent=null，URL 不变不跳页）', async () => {
    const { wrapper, router } = await factory({ canEdit: true })
    const pushSpy = vi.spyOn(router, 'push')
    await one(wrapper, 'rt-emit-create-dispatch').trigger('click')
    await flushPromises()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open'), '工具条「新建分发路由」应开窗').toBe(true)
    expect(dlg.props('kind')).toBe('DISPATCH')
    expect(dlg.props('parent')).toBeNull()
    expect(pushSpy).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('S30-U1：工具条开窗 → created → 关窗 + 两源重拉 + 选中新节点（与「＋」入口同一收口）', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await one(wrapper, 'rt-emit-create').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    const toastCalls = mocks.toast.success.mock.calls.length
    await one(wrapper, 'rcd-emit-created').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'RouteCreateDialogStub' }).props('open')).toBe(false)
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
    expect(mocks.toast.success.mock.calls.length).toBe(toastCalls + 1)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-focused')
  })

  it('无权限：can-edit=false 透传（新建入口归工具条组件自行隐藏）', async () => {
    const { wrapper } = await factory()
    expect(wrapper.findComponent({ name: 'TopologyToolbarStub' }).props('canEdit')).toBe(false)
  })

  it('whoResolved 命中且在拓扑 → 选中该节点 + focusKey 聚焦（is-focused）；不在拓扑或 null → 不动作', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'rt-emit-who-hit').trigger('click')
    await flushPromises()
    await nextTick()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-focused')
    // 不在拓扑的 routeId：不选中不聚焦
    await one(wrapper, 'rt-emit-who-miss-node').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    // null（结果被废弃）：不动作
    await one(wrapper, 'rt-emit-who-null').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(false)
  })
})

// ══ S27-X1：同步 chip 挪出工具条 → 地图卡卡头右端（用户裁决「工具条始终单行」）══
// 行为口径：chip 三态与迁移前完全一致（真件契约见 SyncStatusChip.test.ts）；本 describe
// 只钉页面接线——chip 在卡头、不在工具条行内，quickPublish 的 restartSync 命中 chip。
describe('v2 route topology — S27-X1 同步 chip 进卡头（工具条始终单行）', () => {
  it('卡头出 chip（.rt-card-h 内）；工具条行内不再有 chip（testid 不变 rt-sync-chip）', async () => {
    const { wrapper } = await factory()
    const chip = one(wrapper, 'rt-sync-chip')
    expect(chip.exists(), '卡头应挂同步 chip rt-sync-chip').toBe(true)
    // chip 就在卡头容器内（父链上应有 .rt-card-h）
    let inCardHeader = false
    let p = chip.element.parentElement
    while (p) {
      if (p.classList.contains('rt-card-h')) { inCardHeader = true; break }
      p = p.parentElement
    }
    expect(inCardHeader, 'chip 应渲染在 .rt-card-h（卡头）内').toBe(true)
    // 工具条行（.rt-toolbar-line）内没有 chip
    expect(wrapper.find('.rt-toolbar-line [data-testid="rt-sync-chip"]').exists()).toBe(false)
    // 失败态（地图撤）时 chip 随之隐藏（与迁移前「chip 随工具条隐藏」口径一致）
    await wrapper.unmount()
    wrappers.pop()
    mocks.getTopology.mockRejectedValue(new Error('down'))
    const { wrapper: w2 } = await factory()
    expect(one(w2, 'rt-error').exists()).toBe(true)
    expect(one(w2, 'rt-sync-chip').exists(), '失败态不出 chip（迁移前口径）').toBe(false)
  })

  it('quickPublish 成功 → restartSync 落在卡头 chip（stub expose），工具条替身无 restartSync 可命中', async () => {
    const { wrapper } = await factory({ canEdit: true })
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-act-quickPublish').trigger('click')
    await flushPromises()
    expect(mocks.restartSync).toHaveBeenCalledTimes(1)
  })

  it('fs 契约：TopologyToolbar.vue 不再含同步 chip（无 rt-sync-chip / rt-sync-retry / usePublishSync）；页面仅 SyncStatusChip 起轮询', () => {
    const toolbarSrc = fs.readFileSync(path.resolve(__dirname, '../components/TopologyToolbar.vue'), 'utf-8')
    expect(toolbarSrc).not.toContain('rt-sync-chip')
    expect(toolbarSrc).not.toContain('rt-sync-retry')
    expect(toolbarSrc).not.toContain('usePublishSync')
    const pageSrc = fs.readFileSync(path.resolve(__dirname, '../Topology.vue'), 'utf-8')
    expect(pageSrc).toContain('SyncStatusChip')
    expect(pageSrc).not.toContain('usePublishSync')
    const chipSrc = fs.readFileSync(path.resolve(__dirname, '../components/SyncStatusChip.vue'), 'utf-8')
    expect(chipSrc).toContain('usePublishSync')
    expect(chipSrc.match(/usePublishSync\(/g)?.length).toBe(1)
  })
})

// ══ S27-W1-N1：URL 选中（?select= 选中态进地址栏，双向同步）══════════════════
describe('v2 route topology — S27-W1-N1 URL 选中（?select= 双向同步）', () => {
  it('(a) ?select=b1 → 两源就绪后选中 + 聚焦 + 默认概览标签；地址栏保留 select（刷新 / 后退回来仍在）', async () => {
    const { wrapper, router } = await factory({ query: { select: 'b1' } })
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-focused')
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBe('b1')
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('(e) ?select=<不存在的 id> → 忽略（无选中），地址栏原样保留', async () => {
    const { wrapper, router } = await factory({ query: { select: 'zz999' } })
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBe('zz999')
  })

  it('(e/f) 失败 → select 原样保留 → 重试成功且该 id 出现 → 补选（重试重拉走同一入口）', async () => {
    const topo = defaultTopology()
    mocks.getTopology.mockRejectedValueOnce(new Error('topo down'))
    const { wrapper, router } = await factory({ query: { select: 'zz9' } })
    expect(one(wrapper, 'rt-error').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBe('zz9')
    // 重试成功，且新拓扑里出现了 zz9（此前不存在的 id）
    topo.nodes.push({ id: 'zz9', name: 'late_route', type: 'BACKEND', status: 'HEALTHY', route_status: 'DRAFT' })
    mocks.getTopology.mockResolvedValue(topo)
    await one(wrapper, 'rt-error-retry').trigger('click')
    await flushPromises()
    expect(node(wrapper, 'backend-zz9').attributes('data-selected')).toBe('true')
    expect(router.currentRoute.value.query.select).toBe('zz9')
  })

  it('(b) 用户单击路由节点 → 地址栏 select=<id>；改选另一节点 → 跟随换值', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.select).toBe('b1')
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.select).toBe('d1')
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
  })

  it('(b) 选中网关 → select 移除；清选中（rpp-close）→ select 移除；本来没有则不动 query', async () => {
    const { wrapper, router } = await factory()
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.select).toBe('b1')
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.select).toBeUndefined()
    // 清选中：本来没有 select → 不发 replace（query 保持无 select）
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('(g) 重拉后选中路由消失 → 选中清 + 地址栏 select 一并移除', async () => {
    const { wrapper, router } = await factory({ query: { select: 'b1' } })
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    const topo = defaultTopology()
    topo.nodes = topo.nodes.filter((n) => n.id !== 'b1')
    topo.edges = topo.edges.filter((e) => e.target_id !== 'b1' && e.source_id !== 'b1')
    mocks.getTopology.mockResolvedValue(topo)
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })

  it('(h) 卸载后不再 router.replace、不再补选（initLoad 异步尾巴以此为闸）', async () => {
    let resolveTopo: (v: unknown) => void = () => {}
    mocks.getTopology.mockImplementation(() => new Promise((res) => { resolveTopo = res }))
    const { wrapper, router } = await factory({ query: { select: 'b1' } })
    const replaceSpy = vi.spyOn(router, 'replace')
    await wrapper.unmount()
    wrappers.pop()
    resolveTopo(defaultTopology())
    await flushPromises()
    // 只钉「页面不再 replace」：旧实现会在异步 initLoad 尾巴上补一刀 replace 摘 select。
    // 卸载后 currentRoute 被重置为 START（'/'）属 vue-router 框架行为（最后一个 app 卸载即停机），
    // 与页面代码无关，不在此断言 query。
    expect(replaceSpy).not.toHaveBeenCalled()
  })

  it('无 ?select → 默认选中集群网关、不动 query', async () => {
    const { wrapper, router } = await factory()
    expect(node(wrapper, 'gateway').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBeUndefined()
  })
})

// ══ S27-W1：空状态 / 加载骨架 ════════════════════════════════════════════
describe('v2 route topology — S27-W1 空状态与加载骨架', () => {
  function emptyTopology() {
    return { nodes: [], edges: [], global_chain: [], plugins_degraded: false }
  }

  it('无任何路由 → rt-empty 空状态（含「新建路由」按钮，有权限）；S30-U1 点击开页内窗体（BACKEND，URL 不变）', async () => {
    mocks.getTopology.mockResolvedValue(emptyTopology())
    mocks.listRoutes.mockResolvedValue([])
    const { wrapper, router } = await factory({ canEdit: true })
    expect(one(wrapper, 'rt-empty').exists()).toBe(true)
    expect(one(wrapper, 'rt-empty').text()).toContain(t('v2.routeTopology.empty'))
    expect(one(wrapper, 'rt-empty-create').exists()).toBe(true)
    expect(one(wrapper, 'rt-empty-create').text()).toBe(t('v2.routes.create'))
    const pushSpy = vi.spyOn(router, 'push')
    await one(wrapper, 'rt-empty-create').trigger('click')
    await flushPromises()
    const dlg = wrapper.findComponent({ name: 'RouteCreateDialogStub' })
    expect(dlg.props('open'), '空状态按钮应开窗（页面级窗体，地图未渲染照常可用）').toBe(true)
    expect(dlg.props('kind')).toBe('DISPATCH')
    expect(dlg.props('parent')).toBeNull()
    expect(pushSpy, '不得 router.push 跳页').not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/routes/topology')
    expect(nodesAll(wrapper).length).toBe(0)
  })

  // S30-U1：空状态 → 页内窗体创建成功 → 重拉后空状态收起、地图出现并选中新节点
  it('S30-U1：空状态开窗 → created 成功 → 重拉后地图出现并选中新节点', async () => {
    mocks.getTopology.mockResolvedValueOnce(emptyTopology()).mockResolvedValue(defaultTopology())
    mocks.listRoutes.mockResolvedValue([])
    const { wrapper } = await factory({ canEdit: true })
    expect(one(wrapper, 'rt-empty').exists()).toBe(true)
    await one(wrapper, 'rt-empty-create').trigger('click')
    await flushPromises()
    await one(wrapper, 'rcd-emit-created').trigger('click')
    await flushPromises()
    expect(wrapper.findComponent({ name: 'RouteCreateDialogStub' }).props('open')).toBe(false)
    expect(one(wrapper, 'rt-empty').exists(), '创建成功后空状态收起').toBe(false)
    expect(one(wrapper, 'rt-canvas').exists(), '重拉后地图出现').toBe(true)
    expect(node(wrapper, 'backend-b1').attributes('data-selected')).toBe('true')
    expect(node(wrapper, 'backend-b1').classes()).toContain('is-focused')
  })

  it('无任何路由 + 无编辑权限 → 空状态无新建按钮', async () => {
    mocks.getTopology.mockResolvedValue(emptyTopology())
    mocks.listRoutes.mockResolvedValue([])
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-empty').exists()).toBe(true)
    expect(one(wrapper, 'rt-empty-create').exists()).toBe(false)
  })

  it('首装中（拓扑在途）→ rt-skeleton 骨架；无空状态；工具条照常渲染', async () => {
    mocks.getTopology.mockImplementation(() => new Promise(() => {}))
    mocks.listRoutes.mockResolvedValue(defaultRoutes())
    const { wrapper } = await factory()
    expect(one(wrapper, 'rt-skeleton').exists()).toBe(true)
    expect(one(wrapper, 'rt-empty').exists()).toBe(false)
    expect(one(wrapper, 'rt-toolbar').exists()).toBe(true)
  })
})

// ══ S27-W1：遮蔽预警节点标记 ═════════════════════════════════════════════
describe('v2 route topology — S27-W1 遮蔽预警标记', () => {
  it('routeInfo 按 shadow_warnings 归纳（any certain → certain / 否则 possible）→ 节点标记与 title 明细；无预警不渲染', async () => {
    mocks.listRoutes.mockReset().mockResolvedValue(shadowRoutes())
    const { wrapper } = await factory()
    const certain = wrapper.find('[data-testid="topo-shadow-dispatch-d1"]')
    expect(certain.exists()).toBe(true)
    expect(certain.attributes('data-level')).toBe('certain')
    expect(certain.attributes('title')).toContain('遮蔽 /api/user（/api/** 超集）')
    const possible = wrapper.find('[data-testid="topo-shadow-backend-b3"]')
    expect(possible.exists()).toBe(true)
    expect(possible.attributes('data-level')).toBe('possible')
    expect(wrapper.find('[data-testid="topo-shadow-backend-b1"]').exists()).toBe(false)
  })
})

// ══ S26-F3：放大缩小与平移 + 右栏固定面板 + 高度用满 ══════════════════════════
describe('v2 route topology — S26-F3 缩放工具条（pan-zoom）', () => {
  it('工具条渲染：testid 齐、百分比初始 100%（jsdom 量不到容器不 fit）、文案与可访问名来自 i18n；S29-U1 起含「自动排版」钮（仅 route:edit 可见 + 有手动位置才可用，故本例带权限与位置挂载）', async () => {
    layoutState.current.value = { v: 1, positions: { 'backend-b1': { x: 333, y: 444 } }, savedAt: 1 }
    const { wrapper } = await factory({ canEdit: true })
    for (const tid of ['topo-zoom-toolbar', 'topo-zoom-hint', 'topo-zoom-level', 'topo-zoom-in', 'topo-zoom-out', 'topo-zoom-fit', 'topo-auto-layout']) {
      expect(one(wrapper, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    expect(one(wrapper, 'topo-zoom-level').text()).toBe('100%')
    expect(one(wrapper, 'topo-zoom-hint').text()).toBe(t('v2.routeTopology.zoomHint'))
    expect(one(wrapper, 'topo-zoom-in').attributes('aria-label')).toBe(t('v2.routeTopology.zoomIn'))
    expect(one(wrapper, 'topo-zoom-out').attributes('aria-label')).toBe(t('v2.routeTopology.zoomOut'))
    expect(one(wrapper, 'topo-zoom-fit').attributes('aria-label')).toBe(t('v2.routeTopology.zoomFit'))
    expect(one(wrapper, 'topo-auto-layout').attributes('aria-label')).toBe(t('v2.routeTopology.autoLayout'))
    expect(one(wrapper, 'topo-auto-layout').text()).toContain(t('v2.routeTopology.autoLayout'))
  })
})

describe('v2 route topology — S26-F3 右栏固定面板（桌面常驻两列）', () => {
  it('默认选中集群网关；选中路由 → 标签页替换；关闭 → 占位回、焦点回来源节点', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(false)
    expect(one(wrapper, 'rt-tabs').exists()).toBe(true)
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-close').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })
})

// ══ S26-F4b：把「插件链（共享段）」面板接进路由拓扑页右栏（gateway 模式）═════════════
describe('v2 route topology — S26-F4b 共享段面板接线（gateway 模式）', () => {
  it('Esc 回到占位态后，占位态入口按钮 rt-open-shared（文案 v2.routeTopology.openShared）→ 同样进入共享段面板', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'rt-side').trigger('keydown.esc')
    await flushPromises()
    const btn = one(wrapper, 'rt-open-shared')
    expect(btn.exists()).toBe(true)
    expect(btn.text()).toBe(t('v2.routeTopology.openShared'))
    await btn.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(false)
  })

  it('共享段面板 ↔ 路由节点直接切换（不需要先关闭）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    // 共享段 → 路由节点：直接切换（S27-W1 起路由分支 = 标签页壳）
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-tabs').exists()).toBe(true)
    expect(one(wrapper, 'scp-panel').exists()).toBe(false)
    // 路由节点 → 共享段：同样直接切回
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
  })

  it('共享段面板 changed → 拓扑与路由清单各重拉一次', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    const topoCalls = mocks.getTopology.mock.calls.length
    const routeCalls = mocks.listRoutes.mock.calls.length
    await one(wrapper, 'scp-emit-changed').trigger('click')
    await flushPromises()
    expect(mocks.getTopology.mock.calls.length).toBe(topoCalls + 1)
    expect(mocks.listRoutes.mock.calls.length).toBe(routeCalls + 1)
  })

  it('Esc（焦点在共享段面板内）→ 清选中回占位态；焦点落占位态入口按钮（网关节点无 tabindex，首选落空走兜底）', async () => {
    const { wrapper } = await factory()
    await node(wrapper, 'gateway').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    // 面板组件自身不处理 Esc：事件冒泡到 rt-side 容器，页面按 kind 分发
    await one(wrapper, 'scp-panel').trigger('keydown.esc')
    await flushPromises()
    expect(one(wrapper, 'scp-panel').exists()).toBe(false)
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    // S27-FV-W1-R(2a)：落点确定 —— 地图组件只给 routeId!=null / chain 节点 tabindex（TopologyGraph 的 tabindex 绑定），
    // gateway-origin 模式网关节点恒无 tabindex → closeGatewayPanel 首选落空，必走兜底 rt-open-shared
    const active = document.activeElement?.getAttribute('data-testid')
    expect(active).toBe('rt-open-shared')
  })

  it('窄屏（≤1100px）单列同样按 kind 分发：点网关 → 共享段面板（路由分支不出）', async () => {
    // 单列下沉时选中会把右栏滚进视野（selectGateway 与路由节点同款）→ jsdom 补 no-op
    const proto = HTMLElement.prototype as unknown as { scrollIntoView?: () => void }
    const added = !proto.scrollIntoView
    if (added) proto.scrollIntoView = () => {}
    const realMatchMedia = window.matchMedia
    vi.spyOn(window, 'matchMedia').mockImplementation(((q: string) => ({
      matches: q === '(max-width: 1100px)', media: q, onchange: null,
      addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false
    })) as unknown as typeof window.matchMedia)
    try {
      const { wrapper } = await factory()
      await node(wrapper, 'gateway').trigger('click')
      await flushPromises()
      expect(one(wrapper, 'scp-panel').exists()).toBe(true)
      expect(one(wrapper, 'rt-tabs').exists()).toBe(false)
    } finally {
      if (added) delete proto.scrollIntoView
      vi.mocked(window.matchMedia).mockRestore()
      if (realMatchMedia) window.matchMedia = realMatchMedia
    }
  })
})


describe('v2 route topology — S26-F3 高度用满（追加 ②）', () => {
  it('桌面（>1100px）：根 is-full + 内联高度 = innerHeight - 根顶偏移 - 外壳下内边距（实测不写死魔数）；resize 重量', async () => {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
      return { top: 120, bottom: 0, left: 0, right: 0, width: 0, height: 0, x: 0, y: 0, toJSON: () => ({}) } as DOMRect
    })
    const realInner = window.innerHeight
    Object.defineProperty(window, 'innerHeight', { configurable: true, value: 800 })
    try {
      const { wrapper } = await factory()
      const root = one(wrapper, 'rt-root')
      expect(root.classes()).toContain('is-full')
      // 800 - 120（根顶实测偏移）- 0（jsdom 无 .v2-page 外壳 → 下内边距 0）
      expect(root.attributes('style')).toContain('height: 680px')
      Object.defineProperty(window, 'innerHeight', { configurable: true, value: 900 })
      window.dispatchEvent(new Event('resize'))
      await flushPromises()
      await nextTick()
      expect(root.attributes('style')).toContain('height: 780px')
    } finally {
      vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockRestore()
      Object.defineProperty(window, 'innerHeight', { configurable: true, value: realInner })
    }
  })

  it('窄屏（≤1100px）保持自然流：无 is-full、无内联高度；占位态容器仍在（面板排在地图下方）', async () => {
    const realMatchMedia = window.matchMedia
    vi.spyOn(window, 'matchMedia').mockImplementation(((q: string) => ({
      matches: q === '(max-width: 1100px)', media: q, onchange: null,
      addListener: () => {}, removeListener: () => {}, addEventListener: () => {}, removeEventListener: () => {}, dispatchEvent: () => false
    })) as unknown as typeof window.matchMedia)
    try {
      const { wrapper } = await factory()
      const root = one(wrapper, 'rt-root')
      expect(root.classes()).not.toContain('is-full')
      expect(root.attributes('style')).toBeUndefined()
      expect(one(wrapper, 'rt-side').exists()).toBe(true)
      expect(one(wrapper, 'scp-panel').exists()).toBe(true)
    } finally {
      vi.mocked(window.matchMedia).mockRestore()
      if (realMatchMedia) window.matchMedia = realMatchMedia
    }
  })
})

// ══ S27-FV-W1(2b) 修复轮：DEF-1 / D-1 / L2 / L4 / L5 / L6 / L8 ═══════════════
describe('v2 route topology — S27-FV-W1(2b) 修复轮（重置钮权限 / 布局落地补适应 / Esc 出口 / removedIds 收敛 / 占位行 / 重拉刷布局）', () => {
  it('DEF-1：无 route:edit → topo-auto-layout 不渲染（zoomLabels 无 autoLayout）；有权限 → 渲染（S29-U1 口径同旧重置钮）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-auto-layout').exists()).toBe(false)
    expect(wrapper.findComponent(TopologyGraph).props('zoomLabels')?.autoLayout).toBeUndefined()
    await wrapper.unmount()
    wrappers.pop()
    const { wrapper: w2 } = await factory({ canEdit: true })
    expect(one(w2, 'topo-auto-layout').exists()).toBe(true)
    expect(w2.findComponent(TopologyGraph).props('zoomLabels')?.autoLayout).toBe(t('v2.routeTopology.autoLayout'))
  })

  it('D-1：布局位置随 load 落地 → refitKey bump 一次；nodeMove（用户拖动）不 bump；mapTouched 后外部落地也不 bump', async () => {
    layoutState.current.value = { v: 1, positions: { 'backend-b1': { x: 2400, y: 500 } }, savedAt: 1 }
    const { wrapper } = await factory()
    const graph = wrapper.findComponent(TopologyGraph)
    const n0 = graph.props('refitKey') as number
    expect(n0).toBeGreaterThanOrEqual(1) // initLoad 落定后补一次适应
    wrapper.findComponent(TopologyGraph).vm.$emit('nodeMove', { key: 'backend-b1', x: 120, y: 80 })
    await flushPromises()
    expect(graph.props('refitKey')).toBe(n0) // 用户拖动不触发重新适应
    // 用户碰过地图（指针落在画布卡，捕获层置位）→ 外部布局落地不抢视图
    await one(wrapper, 'rt-canvas').trigger('pointerdown')
    await node(wrapper, 'dispatch-d1').trigger('click')
    await flushPromises()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(graph.props('refitKey')).toBe(n0)
  })

  it('D-1/L8：未碰地图时 reloadAll → layout.refresh 被调 + refitKey 再 bump；选中路由不触发（既有契约保持）', async () => {
    const { wrapper } = await factory()
    const graph = wrapper.findComponent(TopologyGraph)
    const n0 = graph.props('refitKey') as number
    await node(wrapper, 'backend-b1').trigger('click')
    await flushPromises()
    const n1 = graph.props('refitKey') as number
    expect(n1).toBe(n0) // 选中不改变地图变换（S26-F3 契约）
    expect(mocks.layoutRefresh).not.toHaveBeenCalled()
    await one(wrapper, 'rt-tab-plugins').trigger('click')
    await flushPromises()
    await one(wrapper, 'rpp-emit-changed').trigger('click')
    await flushPromises()
    expect(mocks.layoutRefresh).toHaveBeenCalledTimes(1)
    expect(graph.props('refitKey')).toBe(n1 + 1)
  })

  it('L2：概览标签下 Esc（焦点在右栏）→ 面板关回占位态 + 地址栏 select 移除 + 焦点回来源节点', async () => {
    const { wrapper, router } = await factory({ query: { select: 'b1' } })
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    await one(wrapper, 'rt-side').trigger('keydown.esc')
    await flushPromises()
    expect(one(wrapper, 'rt-side-placeholder').exists()).toBe(true)
    expect(router.currentRoute.value.query.select).toBeUndefined()
    expect(document.activeElement?.getAttribute('data-testid')).toBe('topo-node-backend-b1')
  })

  it('L6：菜单开着时右栏 Esc 让位——只收菜单，面板不动', async () => {
    const { wrapper } = await factory({ query: { select: 'b1' }, canEdit: true })
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
    await node(wrapper, 'dispatch-d1').trigger('contextmenu')
    await flushPromises()
    expect(menuEl('rt-menu-copy')).not.toBeNull()
    await one(wrapper, 'rt-side').trigger('keydown', { key: 'Escape' })
    await flushPromises()
    expect(menuEl('rt-menu-copy')).toBeNull()
    expect(one(wrapper, 'rt-overview').exists()).toBe(true)
  })

  it('L5：选中节点在拓扑但路由清单查无 → 右栏出占位行（rt-overview-pending），不再只剩标签页', async () => {
    mocks.listRoutes.mockResolvedValue([{ id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED', children: [] }])
    const { wrapper } = await factory({ query: { select: 'b1' } })
    expect(one(wrapper, 'rt-tabs').exists()).toBe(true)
    expect(one(wrapper, 'rt-overview').exists()).toBe(false)
    expect(one(wrapper, 'rt-overview-pending').exists()).toBe(true)
  })

  it('L4：真删成功后 removedIds 收敛——拓扑已无该 id → 重拉残留离场；id 重新出现时节点可见', async () => {
    vi.useFakeTimers()
    try {
      let resolveDelete: (v: unknown) => void = () => {}
      mocks.deleteRoute.mockImplementation(() => new Promise((res) => { resolveDelete = res }))
      const { wrapper } = await factory({ canEdit: true })
      await node(wrapper, 'backend-b1').trigger('click')
      await flushPromises()
      await one(wrapper, 'rt-act-delete').trigger('click')
      await flushPromises()
      // 真删成功，且重拉后的拓扑不再含 b1
      const topo = defaultTopology()
      topo.nodes = topo.nodes.filter((n) => n.id !== 'b1')
      topo.edges = topo.edges.filter((e) => e.target_id !== 'b1' && e.source_id !== 'b1')
      mocks.getTopology.mockResolvedValue(topo)
      vi.advanceTimersByTime(5100)
      resolveDelete({ code: 0, data: null })
      await flushPromises()
      expect(node(wrapper, 'backend-b1').exists()).toBe(false)
      // 之后 b1 重新出现在拓扑（重建 / 最终一致）→ 不被 removedIds 残留压住，节点可见
      mocks.getTopology.mockResolvedValue(defaultTopology())
      await node(wrapper, 'dispatch-d1').trigger('click')
      await flushPromises()
      await one(wrapper, 'rt-tab-plugins').trigger('click')
      await flushPromises()
      await one(wrapper, 'rpp-emit-changed').trigger('click')
      await flushPromises()
      expect(node(wrapper, 'backend-b1').exists()).toBe(true)
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('v2 route topology — 每个节点都显示插件数', () => {
  it('网关节点与所有路由节点（含 0 插件节点）均渲染插件数徽章', async () => {
    const topo = defaultTopology()
    mocks.getTopology.mockResolvedValue({
      ...topo,
      global_chain: ['签名校验', '日志采样'],
      nodes: topo.nodes.map((n) => ({
        ...n,
        route_plugins: n.id === 'b1' ? ['限流'] : []
      }))
    })
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-plugin-count-gw').text()).toContain('2')
    expect(one(wrapper, 'topo-plugin-count-b1').text()).toContain('1')
    expect(one(wrapper, 'topo-plugin-count-d1').text()).toContain('0')
  })

  it('路由节点支持展示域名（来自 Host 谓词或分发路由 host 字段），且连线标签体现域名', async () => {
    const topo = defaultTopology()
    mocks.getTopology.mockResolvedValue({
      ...topo,
      nodes: topo.nodes.map((n) => (n.id === 'd1' ? { ...n, host: 'api.example.com' } : n))
    })
    const routeTree = defaultRoutes()
    mocks.listRoutes.mockResolvedValue([
      {
        ...routeTree[0],
        children: routeTree[0].children.map((c, idx) =>
          idx === 0 ? { ...c, predicates: ['Host=order.example.com', 'Path=/api/orders/**'] } : c
        )
      },
      ...routeTree.slice(1)
    ])
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-host-d1').text()).toContain('api.example.com')
    expect(one(wrapper, 'topo-host-b1').text()).toContain('order.example.com')
    expect(one(wrapper, 'topo-edge-label-gw-d1').text()).toContain('api.example.com')
  })
})
