/**
 * S6-T：v2 拓扑总览页测试（契约 docs/ui-v2/实施契约.md §4 S6 + §1 V2Overview /v2/overview monitor:read；
 * 视觉参照 prototype-v2/01-overview-topology.html 与 shots/01-overview-topology.png）。
 * 先红是预期：页面由 S6-C 实现（当前为 V2PagePlaceholder 占位）。
 *
 * ── 数据源与 mock（真实封装位置已侦察，不需要新封装）──────────────────────────
 * - fetchTrafficSummary()（@/api/v2）：KPI 聚合 + 节点 stats + 上游健康 + 待处理计数 + snapshot 提示
 * - getTopology()（@/api/misc 已有封装）：画布路由节点 + 条件连线
 * - listAuditLogs({page,pageSize})（@/api/misc 已有封装）：实时事件（前端按 created_at 倒序取 5）
 * - 明确不消费：GET /v1/monitor/routes/status（traffic-summary.upstream 已覆盖健康位，
 *   active_connections/error_rate 无 UI 承接）、getSyncStatus（网关为固定节点，单实例语义，不渲染版本/实例数）
 *
 * ── 接口形状对照表（提示词猜测 vs 后端实际，MonitorController.java L122-157 / misc.ts）──
 * - GET /v1/monitor/topology 实际：{nodes:[{id,name,type:'DISPATCH'|'BACKEND',status:'HEALTHY'|'ERROR'}],
 *   edges:[{source_id,target_id,condition:'PATH CONTAINS /api/user'（conditionType+operator+conditionKey）}]}
 *   → 无 path、无 children、无固定网关/客户端/上游节点。连线信息足够（分发→后置父子关系），
 *   故【降级契约】：前端拼固定 client/gw 节点自行布线；边标签 path 取 traffic-summary.path（按 route_id 合并）。
 * - GET /v1/audit/logs 实际：信封分页 {records:[{id(字符串雪花),action('PUBLISH_ROUTE'式英文码),
 *   target_type,target_id,actor,result,created_at(ISO)],total,size,current,pages}（misc.ts AuditLogPage）
 * - 事件渲染契约：action 英文码原文直出（不映射中文文案——audit 无「上游下线/证书到期」事件源，
 *   提示词里的 eventRoutePublish/eventUpstreamDown/eventCertExpire 三 key 不设）；测试不断言钟点（时区脆）。
 *
 * ── KPI 4 卡选型声明（T 定死，C 照做）───────────────────────────────────────
 * 原型 4 卡为 今日请求/平均延迟/错误率/活跃路由；错误率无全局数据 → 按任务契约第 4 卡改「上游健康」。
 * 最终选型：kpiRequests=Σhits_24h（复用 S3 formatHits 口径：k 取整、M/B 一位小数去尾 0，1,720,000→1.7M）
 *   kpiQps=Σqps 四舍五入取整；kpiP95=非 null p95 均值四舍五入 + ms（全 null → —，口径同 S3 formatMs）
 *   kpiUpstream=上游可达占比 x/y（x=reachable 数，y=upstream!=null 的路由数，无探测数据不计分母；y=0 → —）。
 * 「活跃路由」不设卡：信息量低于上游健康（活跃性可从画布节点状态读出），此为 T 的明确取舍。
 *
 * ── i18n key 全表（v2.overview.*，zh/en 同步加，铁律 6；23 个）──────────────────
 * kpiRequests/kpiQps/kpiP95/kpiUpstream/canvasTitle/canvasHint/clientLabel/nodeGateway/nodeDispatch/
 * nodeBackend/nodeUpstream/pendingTitle/pendingPublish('{n} 条路由待发布')/pendingUpstream('{n} 个上游不可达')/
 * pendingEmpty/eventsTitle/eventsEmpty/healthTitle/seeAll/upstreamOk/upstreamBad/snapshotHint/loadFailed
 *
 * ── testid 全表 ──────────────────────────────────────────────────────────
 * kpi-requests/kpi-qps/kpi-p95/kpi-upstream（KPI 4 卡）；overview-source-hint；overview-error；
 * topo-canvas；topo-node-client；topo-node-gateway；topo-node-chain-global（S14-U2 插件链合成节点）；
 * topo-node-dispatch-<routeId>；topo-node-backend-<routeId>；
 * topo-chain-line（S23-U2 单列表链正文一行：「插件 N」+ 前 3 名（外→内序），title=全名单）/ topo-chain-degraded（降级正文）；
 * topo-route-plugins-<routeId>（路由节点绑定插件 chips 行，route_plugins 任一非空才渲染）；
 * topo-up-<routeId>（后置节点内上游 chip，S2 单上游端点语义：upstream!=null 才渲染，无池节点/实例数）；
 * topo-edge-<src>-<dst>（src/dst ∈ client|gw|routeId）；topo-qps/topo-p95（节点内，traffic 合并值）；
 * topo-dot（节点/chip 内健康点，data-state='ok'|'warn'）；pending-card/pending-list/pending-count（徽标总数）/
 * pending-publish/pending-upstream；events-card/event-item；upstream-card/upstream-row-<routeId>/upstream-pbar
 *
 * ── 其它 DOM 细节契约 ────────────────────────────────────────────────────
 * - 连线 derivation：client→gw→chain 固定 2 条（S14-U2 起 gw→根改锚 gw→chain→根）；
 *   chain→每个 DISPATCH 根节点 + 每个无父 BACKEND 各 1 条；
 *   分发→后置按 topology.edges（默认数据 2 条）⇒ 默认共 7 条。上游 chip 挂节点内，不设 upstream 边。
 * - snapshot 提示：凡 source==='snapshot' 即提示（S6 不等 quantile_fallback，比 S3 现条件宽松，勿回退）。
 * - pending：待发布=status∈{DRAFT,CHANGING} 计数 + 不可达上游=upstream.reachable===false 计数。
 * - upstream-pbar 宽度 = Math.round(x/y*100)+'%'。
 * - 权限：monitor:read 由路由 meta 控制（S1 路由表测试已覆盖）；本页只读无写操作，
 *   故不 mock canEdit 断言按钮显隐，改为断言页面无任何 act-* 操作按钮（usePermission 仅按 S3 惯例 mock 防实现引用）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  fetchTrafficSummary: vi.fn(),
  getTopology: vi.fn(),
  listAuditLogs: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/v2', () => ({
  fetchTrafficSummary: mocks.fetchTrafficSummary
}))
vi.mock('@/api/misc', () => ({
  getTopology: mocks.getTopology,
  listAuditLogs: mocks.listAuditLogs
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Overview from '@/views-v2/overview/Overview.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

// dig: 按点路径取 locale 值；undefined = key 缺失（参照 LayoutV2.test.ts / List.test.ts）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))
const tv = (key: string, n: number | string) => t(key).replace('{n}', String(n))

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 312000, qps: 118, p95_latency_ms: 31, avg_latency_ms: 12,
    status_codes: { c2xx: 300000, c4xx: 9000, c5xx: 3000 },
    upstream: null, source: 'prometheus', quantile_fallback: false, ...over
  }
}

/** 默认 5 路由：d1 分发 + b1/b2/b3 后置 + dr1 草稿。
 * 预置聚合值：Σhits=1,720,000→'1.7M'；Σqps=474.4→'474'；非 null p95=[31,112,37]→均值 60→'60 ms'；
 * 上游非 null=[b1,b2] 可达 1 → '1/2'、pbar 50%；待发布=[b2 CHANGING, dr1 DRAFT]=2、不可达上游=1、徽标 3 */
function defaultTraffic() {
  return [
    makeTraffic('d1', { route_name: 'api_gateway', path: '/api/**', hits_24h: 1200000, qps: 221, p95_latency_ms: null }),
    makeTraffic('b1', { route_name: 'user_service', path: '/api/user/**', upstream: { reachable: true, latency_ms: 8 } }),
    makeTraffic('b2', { route_name: 'order_service', path: '/api/order/**', hits_24h: 121000, qps: 85, p95_latency_ms: 112, status: 'CHANGING', upstream: { reachable: false, latency_ms: null } }),
    makeTraffic('b3', { route_name: 'product_service', path: '/api/product/**', hits_24h: 84000, qps: 49.4, p95_latency_ms: 37 }),
    makeTraffic('dr1', { route_name: 'draft_svc', path: '/api/draft/**', status: 'DRAFT', hits_24h: 3000, qps: 1, p95_latency_ms: null })
  ]
}

/** topology 实际形状（无 path/无网关节点）：edges = 分发 d1 的 2 条条件路由（seed 同款 PATH CONTAINS） */
function defaultTopology() {
  return {
    nodes: [
      { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'ERROR' },
      { id: 'b3', name: 'product_service', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'dr1', name: 'draft_svc', type: 'BACKEND', status: 'HEALTHY' }
    ],
    edges: [
      { source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' },
      { source_id: 'd1', target_id: 'b2', condition: 'PATH CONTAINS /api/order' }
    ]
  }
}

/** 刻意乱序放入（14:01/14:32/13:47），期望展示按 created_at 倒序：UPDATE_PLUGIN → PUBLISH_ROUTE → CREATE_ROUTE */
function defaultAuditPage() {
  return {
    records: [
      { id: '9003', action: 'PUBLISH_ROUTE', target_type: 'ROUTE', target_id: '12', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T14:01:00+08:00' },
      { id: '9002', action: 'UPDATE_PLUGIN', target_type: 'PLUGIN', target_id: '3', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T14:32:00+08:00' },
      { id: '9001', action: 'CREATE_ROUTE', target_type: 'ROUTE', target_id: '30', actor: '可可', result: 'SUCCESS', created_at: '2026-11-04T13:47:00+08:00' }
    ],
    total: 3, size: 5, current: 1, pages: 1
  }
}

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/overview', component: Overview as any },
      // S14-U2 链节点下钻落点（stub）：注册真实 path 形状，点击后可断言 currentRoute
      { path: '/v2/plugins/chain', component: { template: '<div />' } }
    ]
  })
  await router.push('/v2/overview')
  await router.isReady()
  const wrapper = mount(Overview, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: ReturnType<typeof mount>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(defaultTraffic())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listAuditLogs.mockReset().mockResolvedValue(defaultAuditPage())
})

const KEYS = ['kpiRequests', 'kpiQps', 'kpiP95', 'kpiUpstream', 'canvasTitle', 'canvasHint', 'clientLabel',
  'nodeGateway', 'nodeChain', 'chainCount', 'chainDegraded', 'routePlugins', 'chainAria',
  'nodeDispatch', 'nodeBackend', 'nodeUpstream', 'pendingTitle', 'pendingPublish', 'pendingUpstream',
  'pendingEmpty', 'eventsTitle', 'eventsEmpty', 'healthTitle', 'seeAll', 'upstreamOk', 'upstreamBad',
  'snapshotHint', 'loadFailed'].map((k) => `v2.overview.${k}`)

describe('v2 overview — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('v2 overview — KPI 4 卡聚合（Σhits 缩写 / Σqps 取整 / P95 均值 / 上游可达占比）', () => {
  it('默认数据：1.7M / 474 / 60 ms / 1/2，且四卡 label 来自 i18n', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'kpi-requests').text()).toContain(t('v2.overview.kpiRequests'))
    expect(one(wrapper, 'kpi-requests').text()).toContain('1.7M')
    expect(one(wrapper, 'kpi-qps').text()).toContain(t('v2.overview.kpiQps'))
    expect(one(wrapper, 'kpi-qps').text()).toContain('474')
    expect(one(wrapper, 'kpi-p95').text()).toContain(t('v2.overview.kpiP95'))
    expect(one(wrapper, 'kpi-p95').text()).toMatch(/60\s*ms/)
    expect(one(wrapper, 'kpi-upstream').text()).toContain(t('v2.overview.kpiUpstream'))
    expect(one(wrapper, 'kpi-upstream').text()).toContain('1/2')
  })

  it('p95 全为 null → 平均 P95 卡显示 —', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue(defaultTraffic().map((r) => ({ ...r, p95_latency_ms: null })))
    const { wrapper } = await factory()
    expect(one(wrapper, 'kpi-p95').text()).toContain('—')
  })

  it('traffic-summary 空数组 → 请求/QPS 为 0，P95/上游为 —（分母 0）', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue([])
    const { wrapper } = await factory()
    expect(one(wrapper, 'kpi-requests').text()).toContain('0')
    expect(one(wrapper, 'kpi-qps').text()).toContain('0')
    expect(one(wrapper, 'kpi-p95').text()).toContain('—')
    expect(one(wrapper, 'kpi-upstream').text()).toContain('—')
  })
})

describe('v2 overview — 拓扑画布（固定坐标 SVG：客户端→网关→分发→后置→上游 chip）', () => {
  it('节点渲染：client/gateway 固定节点 + dispatch-d1/backend-b1 路由节点 + up-b1/up-b2 chip；b3 无探测数据不渲染 chip', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-node-client').text()).toContain(t('v2.overview.clientLabel'))
    expect(one(wrapper, 'topo-node-gateway').text()).toContain(t('v2.overview.nodeGateway'))
    const dispatch = one(wrapper, 'topo-node-dispatch-d1')
    expect(dispatch.exists()).toBe(true)
    expect(dispatch.text()).toContain('api_gateway')
    expect(dispatch.text()).toContain(t('v2.overview.nodeDispatch'))
    const backend = one(wrapper, 'topo-node-backend-b1')
    expect(backend.exists()).toBe(true)
    expect(backend.text()).toContain('user_service')
    expect(one(wrapper, 'topo-node-backend-dr1').exists()).toBe(true)
    expect(one(wrapper, 'topo-up-b1').text()).toContain(t('v2.overview.nodeUpstream'))
    expect(one(wrapper, 'topo-up-b2').exists()).toBe(true)
    expect(one(wrapper, 'topo-up-b3').exists()).toBe(false)
  })

  // S14-U2 改写（原「连线 6 条」）：gw→根 边统一改锚 gw→chain→根 ⇒ 7 条，testid 由
  // topo-edge-gw-{id} 变 topo-edge-chain-{id}，新增 gw→chain 无标签边；标签与条件边契约不变
  it('连线 7 条（client→gw、gw→chain、chain→d1、chain→b3、chain→dr1、d1→b1、d1→b2），路由边标签含目标 path（取 traffic-summary）', async () => {
    const { wrapper } = await factory()
    const canvas = one(wrapper, 'topo-canvas')
    expect(canvas.exists()).toBe(true)
    expect(canvas.text()).toContain(t('v2.overview.canvasTitle'))
    expect(canvas.text()).toContain(t('v2.overview.canvasHint'))
    // S28-U2：标签挪到独立顶层后带 topo-edge-label-* testid（前缀同以 topo-edge- 开头），
    // 数边要剔除标签层，仍钉 7 条边；标签文字改经 topo-edge-label-{from}-{to} 断言
    expect(wrapper.findAll('[data-testid^="topo-edge-"]').filter((e) => !(e.attributes('data-testid') ?? '').startsWith('topo-edge-label-')).length).toBe(7)
    for (const tid of ['topo-edge-client-gw', 'topo-edge-gw-chain', 'topo-edge-chain-d1', 'topo-edge-chain-b3', 'topo-edge-chain-dr1', 'topo-edge-d1-b1', 'topo-edge-d1-b2']) {
      expect(one(wrapper, tid).exists(), `缺少边 ${tid}`).toBe(true)
    }
    expect(one(wrapper, 'topo-edge-label-chain-d1').text()).toContain('/api/**')
    expect(one(wrapper, 'topo-edge-label-d1-b1').text()).toContain('/api/user/**')
    expect(one(wrapper, 'topo-edge-label-d1-b2').text()).toContain('/api/order/**')
    expect(one(wrapper, 'topo-edge-label-chain-b3').text()).toContain('/api/product/**')
  })

  it('节点 stats 合并 traffic：QPS/P95 数字 + topo-dot data-state（可达 ok/不可达 warn）；无 P95 → —', async () => {
    const { wrapper } = await factory()
    const b1 = one(wrapper, 'topo-node-backend-b1')
    expect(b1.find('[data-testid="topo-qps"]').text()).toContain('118')
    expect(b1.find('[data-testid="topo-p95"]').text()).toMatch(/31\s*ms/)
    expect(b1.find('[data-testid="topo-dot"]').attributes('data-state')).toBe('ok')
    const b2 = one(wrapper, 'topo-node-backend-b2')
    expect(b2.find('[data-testid="topo-p95"]').text()).toMatch(/112\s*ms/)
    expect(b2.find('[data-testid="topo-dot"]').attributes('data-state')).toBe('warn')
    expect(one(wrapper, 'topo-up-b2').find('[data-testid="topo-dot"]').attributes('data-state')).toBe('warn')
    const d1 = one(wrapper, 'topo-node-dispatch-d1')
    expect(d1.find('[data-testid="topo-qps"]').text()).toContain('221')
    expect(d1.find('[data-testid="topo-p95"]').text()).toContain('—')
    expect(one(wrapper, 'topo-node-backend-dr1').find('[data-testid="topo-p95"]').text()).toContain('—')
  })
})

// ── S14-U2：拓扑「插件链（全局）」节点（S23-U2 契约 §16.6：global_chain = string[] 单列表，外→内名字序）──
/** 带链 topology（S23 单链：一条有序链 3 个插件；plugins_degraded / route_plugins 同批语义不变） */
function topologyWithChain() {
  return {
    ...defaultTopology(),
    global_chain: ['跟踪插件', '日志插件', '缓存插件']
  }
}

describe('v2 overview — 插件链节点（S14-U2：位于网关与路由根之间，两行链内容 + 下钻 /v2/plugins/chain）', () => {
  it('①有链：topo-node-chain-global 存在且 x 夹在 gateway 与首个根节点之间；单行 = 「插件 N」+ 前 3 个名字（外→内序），title=全名单', async () => {
    mocks.getTopology.mockResolvedValue(topologyWithChain())
    const { wrapper } = await factory()
    const chain = one(wrapper, 'topo-node-chain-global')
    expect(chain.exists(), '缺 topo-node-chain-global 节点').toBe(true)
    expect(chain.text()).toContain(t('v2.overview.nodeChain'))
    // 列坐标：动态列整体右移一层 ⇒ gateway(176) < chain(348) < 动态根(568)
    const leftOf = (tid: string) => Number((/left: (\d+(?:\.\d+)?)px/.exec(one(wrapper, tid).attributes('style') ?? '') ?? [])[1])
    expect(leftOf('topo-node-gateway')).toBeLessThan(leftOf('topo-node-chain-global'))
    expect(leftOf('topo-node-chain-global')).toBeLessThan(leftOf('topo-node-dispatch-d1'))
    // S23-U2④: 单列表正文一行：插件 3：前 3 个名字 › 连接（顺序 = 数组序 = 执行外→内）；title = 全名单
    const line = one(wrapper, 'topo-chain-line')
    expect(line.exists(), 'S23-U2 链正文应为单行 topo-chain-line').toBe(true)
    expect(line.text()).toContain('插件 3')
    expect(line.text()).toContain('跟踪插件 › 日志插件 › 缓存插件')
    expect(line.attributes('title')).toBe('跟踪插件 › 日志插件 › 缓存插件')
    expect(one(wrapper, 'topo-chain-pre').exists()).toBe(false)
    expect(one(wrapper, 'topo-chain-post').exists()).toBe(false)
  })

  it('①连线：gw→chain 与 chain→各根 存在，原 topo-edge-gw-{id} 不再存在；chain→根标签不变、条件边不变', async () => {
    mocks.getTopology.mockResolvedValue(topologyWithChain())
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-edge-gw-chain').exists(), '缺 gw→chain 边').toBe(true)
    for (const tid of ['topo-edge-chain-d1', 'topo-edge-chain-b3', 'topo-edge-chain-dr1']) {
      expect(one(wrapper, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    for (const tid of ['topo-edge-gw-d1', 'topo-edge-gw-b3', 'topo-edge-gw-dr1']) {
      expect(one(wrapper, tid).exists(), `${tid} 应已改锚为 chain→{id}`).toBe(false)
    }
    expect(one(wrapper, 'topo-edge-label-chain-d1').text()).toContain('/api/**')
    expect(one(wrapper, 'topo-edge-d1-b1').exists(), '分发→后置条件边不变').toBe(true)
  })

  it('②整节点可点：click → /v2/plugins/chain，role=link + aria-label=chainAria + tabindex=0', async () => {
    const { wrapper, router } = await factory()
    const chain = one(wrapper, 'topo-node-chain-global')
    expect(chain.exists()).toBe(true)
    expect(chain.attributes('role')).toBe('link')
    expect(chain.attributes('aria-label')).toBe(t('v2.overview.chainAria'))
    expect(chain.attributes('tabindex')).toBe('0')
    await chain.trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path, '单击链节点应下钻 /v2/plugins/chain').toBe('/v2/plugins/chain')
  })

  it('②键盘等价：Enter → /v2/plugins/chain', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'topo-node-chain-global').trigger('keydown.enter')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/chain')
  })

  it('②双击不下钻路由详情（routeId=null）：dblclick 后仍留在 /v2/overview', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'topo-node-chain-global').trigger('dblclick')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/overview')
  })

  it('③plugins_degraded:true + global_chain:null → topo-chain-degraded 可见（两行退场），根节点/连线仍在且节点仍可点', async () => {
    mocks.getTopology.mockResolvedValue({ ...defaultTopology(), global_chain: null, plugins_degraded: true })
    const { wrapper, router } = await factory()
    const deg = one(wrapper, 'topo-chain-degraded')
    expect(deg.exists(), '降级提示应可见').toBe(true)
    expect(deg.text()).toContain(t('v2.overview.chainDegraded'))
    expect(one(wrapper, 'topo-chain-line').exists()).toBe(false)
    expect(one(wrapper, 'topo-node-dispatch-d1').exists(), '插件降级不拖垮拓扑').toBe(true)
    expect(one(wrapper, 'topo-edge-chain-d1').exists()).toBe(true)
    await one(wrapper, 'topo-node-chain-global').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path, '降级时链节点仍可点').toBe('/v2/plugins/chain')
  })

  it('④route_plugins 非空 → topo-route-plugins-{id} 行：路由插件标 + 单列表名字 chips（S23-U2：无前/后分组与「后置」小标）；节点高度 +22', async () => {
    const topo = defaultTopology()
    const b1 = topo.nodes.find((n) => n.id === 'b1') as Record<string, unknown>
    b1.route_plugins = ['日志插件', '响应改写插件']
    mocks.getTopology.mockResolvedValue(topo)
    const { wrapper } = await factory()
    const row = one(wrapper, 'topo-route-plugins-b1')
    expect(row.exists(), '有绑定的路由节点应出「路由插件」行').toBe(true)
    expect(row.text()).toContain(t('v2.overview.routePlugins'))
    // 单列表：数组序 = chips DOM 序，无 is-post 档与「后置」小标
    const chips = row.findAll('.tn-chip')
    expect(chips.map((c) => c.attributes('title'))).toEqual(['日志插件', '响应改写插件'])
    expect(row.findAll('.tn-chip.is-post').length).toBe(0)
    // 高度 +22：b1（上游 chip 34 + 插件行 22）= 140px；d1 无插件行保持 84px
    expect(one(wrapper, 'topo-node-backend-b1').attributes('style')).toContain('height: 140px')
    expect(one(wrapper, 'topo-node-dispatch-d1').attributes('style')).toContain('height: 84px')
  })

  it('④route_plugins 全空/缺省 → 不渲染路由插件行（默认 fixture 旧形状）', async () => {
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="topo-route-plugins-"]').exists()).toBe(false)
  })

  it('S23-U2④: 链名单超 3 个：单行正文截前 3 个 + 末尾 …，title 仍含全名单；空链显示 0', async () => {
    mocks.getTopology.mockResolvedValue({
      ...defaultTopology(),
      global_chain: ['跟踪插件', '日志插件', '缓存插件', '签名插件']
    })
    const { wrapper } = await factory()
    const line = one(wrapper, 'topo-chain-line')
    expect(line.text()).toContain('插件 4')
    expect(line.text()).toContain('跟踪插件 › 日志插件 › 缓存插件…')
    expect(line.text()).not.toContain('签名插件')
    expect(line.attributes('title')).toBe('跟踪插件 › 日志插件 › 缓存插件 › 签名插件')

    mocks.getTopology.mockResolvedValue({ ...defaultTopology(), global_chain: [] })
    const w2 = await factory()
    expect(one(w2.wrapper, 'topo-chain-line').text()).toContain('插件 0')
  })

  it('⑤旧响应（无 global_chain / plugins_degraded 字段）→ 链节点显示插件 0，不崩不降级', async () => {
    const { wrapper } = await factory()
    const chain = one(wrapper, 'topo-node-chain-global')
    expect(chain.exists()).toBe(true)
    expect(one(wrapper, 'topo-chain-line').text()).toContain('插件 0')
    expect(one(wrapper, 'topo-chain-degraded').exists()).toBe(false)
  })
})

describe('v2 overview — snapshot 指标源状态点（S13-U1：全宽横幅收成紧凑状态标识）', () => {
  it('任一路由 source=snapshot → overview-source-hint 状态点（S6 契约不变：凡 snapshot 即提示，不等 quantile_fallback）', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue(defaultTraffic().map((r) => ({ ...r, source: 'snapshot' })))
    const { wrapper } = await factory()
    const hint = one(wrapper, 'overview-source-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.metrics.sourceBadge'))
    // S13-U1：不再是全宽横幅形态（hint-banner 类退场）
    expect(hint.classes()).not.toContain('hint-banner')
  })

  it('全部 source=prometheus → 不出现状态点', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'overview-source-hint').exists()).toBe(false)
  })
})

describe('v2 overview — 右栏：待处理 / 实时事件 / 上游健康', () => {
  it('待处理：CHANGING+DRAFT=2 条待发布、不可达上游 1 个、徽标总数 3', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'pending-card').text()).toContain(t('v2.overview.pendingTitle'))
    expect(one(wrapper, 'pending-list').exists()).toBe(true)
    expect(one(wrapper, 'pending-count').text()).toContain('3')
    expect(one(wrapper, 'pending-publish').text()).toContain(tv('v2.overview.pendingPublish', 2))
    expect(one(wrapper, 'pending-upstream').text()).toContain(tv('v2.overview.pendingUpstream', 1))
  })

  it('全部已发布且上游可达 → 无待处理条目，显示 pendingEmpty', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue(defaultTraffic().map((r) => ({
      ...r, status: 'PUBLISHED', upstream: r.upstream ? { reachable: true, latency_ms: 8 } : null
    })))
    const { wrapper } = await factory()
    expect(one(wrapper, 'pending-publish').exists()).toBe(false)
    expect(one(wrapper, 'pending-upstream').exists()).toBe(false)
    expect(one(wrapper, 'pending-list').text()).toContain(t('v2.overview.pendingEmpty'))
  })

  it('实时事件：listAuditLogs({page:1,pageSize:5})，3 条按 created_at 倒序（action 人话化 + 原文在 title + actor）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'events-card').text()).toContain(t('v2.overview.eventsTitle'))
    expect(mocks.listAuditLogs).toHaveBeenCalledWith(expect.objectContaining({ page: 1, pageSize: 5 }))
    const items = wrapper.findAll('[data-testid="event-item"]')
    expect(items.length).toBe(3)
    // S13-U7-D：action 经 auditActionLabel 人话化（UPDATE_PLUGIN→更新插件 / PUBLISH_ROUTE→发布路由 /
    // CREATE_ROUTE→创建路由），英文码原文不再出现在正文、保留在 title 属性悬停可见（原文绝不丢）
    expect(items[0].text()).toContain('更新插件')
    expect(items[0].find('.event-action').attributes('title')).toBe('UPDATE_PLUGIN')
    expect(items[0].text()).not.toContain('UPDATE_PLUGIN')
    expect(items[1].text()).toContain('发布路由')
    expect(items[1].find('.event-action').attributes('title')).toBe('PUBLISH_ROUTE')
    expect(items[2].text()).toContain('创建路由')
    expect(items[2].find('.event-action').attributes('title')).toBe('CREATE_ROUTE')
    expect(items[2].text()).toContain('可可')
  })

  it('audit 拉取失败 → 事件区 events-error + 重试（S13-U1：不再渲染成「暂无事件」空态），页面不崩', async () => {
    mocks.listAuditLogs.mockRejectedValue(new Error('audit down'))
    const { wrapper } = await factory()
    await flushPromises()
    expect(one(wrapper, 'events-card').text()).toContain(t('v2.overview.eventsLoadFailed'))
    expect(one(wrapper, 'events-error-retry').exists()).toBe(true)
    expect(one(wrapper, 'events-card').text()).not.toContain(t('v2.overview.eventsEmpty'))
    expect(one(wrapper, 'topo-node-gateway').exists()).toBe(true)
  })

  it('上游健康卡：逐行可达/不可达文案 + P95、汇总 pbar 宽 50%（1/2）、seeAll 入口', async () => {
    const { wrapper } = await factory()
    const card = one(wrapper, 'upstream-card')
    expect(card.text()).toContain(t('v2.overview.healthTitle'))
    expect(card.text()).toContain(t('v2.overview.seeAll'))
    const r1 = one(wrapper, 'upstream-row-b1')
    expect(r1.text()).toContain(t('v2.overview.upstreamOk'))
    expect(r1.text()).toMatch(/8\s*ms/)
    expect(one(wrapper, 'upstream-row-b2').text()).toContain(t('v2.overview.upstreamBad'))
    expect(one(wrapper, 'upstream-row-b3').exists()).toBe(false)
    expect(one(wrapper, 'upstream-pbar').attributes('style')).toContain('50%')
  })
})

describe('v2 overview — 加载失败态', () => {
  it('traffic-summary reject → overview-error 出现 + KPI 全 — + 画布仍渲染（页面不崩）', async () => {
    mocks.fetchTrafficSummary.mockRejectedValue(new Error('prometheus down'))
    const { wrapper } = await factory()
    await flushPromises()
    expect(one(wrapper, 'overview-error').exists()).toBe(true)
    expect(one(wrapper, 'overview-error').text()).toContain(t('v2.overview.loadFailed'))
    expect(one(wrapper, 'kpi-requests').text()).toContain('—')
    expect(one(wrapper, 'kpi-qps').text()).toContain('—')
    expect(one(wrapper, 'kpi-p95').text()).toContain('—')
    expect(one(wrapper, 'kpi-upstream').text()).toContain('—')
    expect(one(wrapper, 'topo-node-gateway').exists()).toBe(true)
  })
})

describe('v2 overview — 权限（monitor:read，只读页）', () => {
  it('本页无写操作：不出现任何 act-* 操作/发布类按钮', async () => {
    const { wrapper } = await factory()
    expect(wrapper.findAll('[data-testid^="act-"]').length).toBe(0)
  })
})

// ═══════════════ S17-U4 S-9：实时事件同质连续聚合 ═══════════════
// 裁决：同动作 + 同目标类别【连续】事件聚合为一行「{人话动作} ×N · actor · time」
// （testid topo-evt-group-{action}-{target_type}-{连续段序}），点击展开逐条
// （topo-evt-item-{id}）、再点收起；非连续同质不聚合（各成一组）；单条事件保持
// 既有 event-item 行渲染（既有用例零改动）。
/** 组行工厂（描述序即倒序：最新在前） */
function groupedAuditPage() {
  return {
    records: [
      { id: '9101', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'a', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T14:41:00+08:00' },
      { id: '9102', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'b', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T14:40:00+08:00' },
      { id: '9103', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'c', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T14:39:00+08:00' },
      { id: '9104', action: 'ROUTE_PUBLISH', target_type: 'ROUTE', target_id: 'd', actor: 'op_zhang', result: 'SUCCESS', created_at: '2026-11-04T14:38:00+08:00' }
    ],
    total: 4, size: 5, current: 1, pages: 1
  }
}

describe('S17-U4 S-9 — 实时事件同质连续聚合', () => {
  it('连续 3 条同动作同目标类别 → 组行「×3 · admin」（最新 actor/时间），单条异质保持 event-item', async () => {
    mocks.listAuditLogs.mockResolvedValue(groupedAuditPage())
    const { wrapper } = await factory()
    const group = one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-0')
    expect(group.exists(), '连续同质段应聚合为组行').toBe(true)
    expect(group.text()).toContain('×3')
    expect(group.text()).toContain('admin')
    expect(auditActionLabelText(wrapper), '组行动作走人话映射').toBeDefined()
    // 收起态不渲染逐条
    expect(one(wrapper, 'topo-evt-item-9101').exists()).toBe(false)
    // 单条异质事件保持普通行
    const plain = wrapper.findAll('[data-testid="event-item"]')
    expect(plain.length).toBe(1)
    expect(plain[0].text()).toContain('op_zhang')
  })

  it('点击组行展开逐条（topo-evt-item-{id}，最新在前），再点收起', async () => {
    mocks.listAuditLogs.mockResolvedValue(groupedAuditPage())
    const { wrapper } = await factory()
    const group = one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-0')
    await group.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'topo-evt-item-9101').exists()).toBe(true)
    expect(one(wrapper, 'topo-evt-item-9103').exists()).toBe(true)
    const rows = wrapper.findAll('[data-testid^="topo-evt-item-"]').map((r) => r.attributes('data-testid'))
    expect(rows, '展开逐条 = 组内全部事件，DOM 序 = 时间倒序').toEqual([
      'topo-evt-item-9101', 'topo-evt-item-9102', 'topo-evt-item-9103'
    ])
    await group.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'topo-evt-item-9101').exists()).toBe(false)
  })

  it('非连续同质不聚合：D,D,P,D,D → 两个 D 组（段序 0/1）+ 1 条 P 普通行；两组展开互不影响', async () => {
    mocks.listAuditLogs.mockResolvedValue({
      records: [
        { id: '9201', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'a', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T15:05:00+08:00' },
        { id: '9202', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'b', actor: 'admin', result: 'SUCCESS', created_at: '2026-11-04T15:04:00+08:00' },
        { id: '9203', action: 'ROUTE_PUBLISH', target_type: 'ROUTE', target_id: 'c', actor: 'op_zhang', result: 'SUCCESS', created_at: '2026-11-04T15:03:00+08:00' },
        { id: '9204', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'd', actor: 'op_li', result: 'SUCCESS', created_at: '2026-11-04T15:02:00+08:00' },
        { id: '9205', action: 'ROUTE_DELETE', target_type: 'ROUTE', target_id: 'e', actor: 'op_li', result: 'SUCCESS', created_at: '2026-11-04T15:01:00+08:00' }
      ],
      total: 5, size: 5, current: 1, pages: 1
    })
    const { wrapper } = await factory()
    const g0 = one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-0')
    const g1 = one(wrapper, 'topo-evt-group-ROUTE_DELETE-ROUTE-1')
    expect(g0.exists()).toBe(true)
    expect(g1.exists(), '非连续同段各自成组（段序区分 testid）').toBe(true)
    expect(g0.text()).toContain('×2')
    expect(g1.text()).toContain('×2')
    expect(g1.text()).toContain('op_li')
    await g0.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'topo-evt-item-9201').exists()).toBe(true)
    expect(one(wrapper, 'topo-evt-item-9204').exists()).toBe(false)
    await g1.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'topo-evt-item-9204').exists()).toBe(true)
    // PUBLISH 单条保持普通行
    expect(wrapper.findAll('[data-testid="event-item"]').length).toBe(1)
  })
})

/** auditActionLabel 人话映射存在性（组行文案断言辅助：动作映射在 utils/auditLabels） */
function auditActionLabelText(wrapper: ReturnType<typeof mount>): string | undefined {
  return wrapper.find('.event-group .event-action').text() || undefined
}

// ═══════════════ S24-U3（契约 §16.7）：拓扑标签改位置模型口径 ═══════════════
// 插件链节点标签「全局」→「共享段」；路由节点 route_plugins 行标签 →「路由段」；
// 可访问名同口径。testid（topo-chain-line / topo-route-plugins-* 等）全部不变。

describe('S24-U3 — 拓扑标签位置模型口径（共享段 / 路由段；zh/en）', () => {
  it('插件链节点标签 nodeChain 与可访问名 chainAria 都改「共享段」口径，不再出现「全局」', () => {
    expect(String(dig(zhCN, 'v2.overview.nodeChain'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.overview.nodeChain'))).not.toContain('全局')
    expect(String(dig(zhCN, 'v2.overview.chainAria'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.overview.chainAria'))).not.toContain('全局')
    expect(String(dig(enUS, 'v2.overview.nodeChain'))).toContain('shared')
    expect(String(dig(enUS, 'v2.overview.chainAria'))).toContain('shared')
    expect(String(dig(enUS, 'v2.overview.chainAria'))).not.toMatch(/global/i)
  })

  it('路由插件行标签 routePlugins = 「路由段」（zh）与 Route segment（en）', () => {
    expect(String(dig(zhCN, 'v2.overview.routePlugins'))).toBe('路由段')
    expect(String(dig(enUS, 'v2.overview.routePlugins'))).toBe('Route segment')
  })

  it('向导提示 pluginsInheritGlobal 改位置口径（共享段插件链，不再说「全局插件链」）', () => {
    expect(String(dig(zhCN, 'v2.wizard.pluginsInheritGlobal'))).toContain('共享段')
    expect(String(dig(zhCN, 'v2.wizard.pluginsInheritGlobal'))).not.toContain('全局')
    expect(String(dig(enUS, 'v2.wizard.pluginsInheritGlobal'))).toContain('shared')
  })

  it('渲染面：链节点正文沿用 topo-chain-line（标签值变化不影响形状与 testid）', async () => {
    mocks.getTopology.mockResolvedValue(topologyWithChain())
    const { wrapper } = await factory()
    const line = one(wrapper, 'topo-chain-line')
    expect(line.exists()).toBe(true)
    expect(line.text()).toContain(tv('v2.overview.chainCount', 3))
    expect(one(wrapper, 'topo-node-chain-global').exists()).toBe(true)
  })
})
