/**
 * S17-U3-T：拓扑进页一次性 fit（S-1）+ 草稿节点视觉态（S-10）。
 *
 * ── S-1 背景（第四轮巡检）────────────────────────────────────────────────────
 * 缺陷：拓扑进页不自动 fit —— 首屏裁掉 4 个节点（右半被 .topo-scroll 横滚裁掉，第一眼
 * 像「图是破的」）。本页拓扑【不是 Vue Flow】（手写绝对定位节点 + SVG 边），fitView 语义
 * 落成：首图就绪后量一次容器宽，画布超宽则整体降比（CSS transform scale，原点左上），
 * 一次性（latch）；此后 5s 轮询刷新 / 窗口 resize 都不再重算——不抢视口。画布本就放得下
 * 时不缩放。缩放比上限 1（只缩小不放大），边标签随整体等比缩放天然可见。
 *
 * ── S-10 背景（第四轮巡检）────────────────────────────────────────────────────
 * 草稿路由在拓扑上与已发布路由无视觉区分（草稿根本不会注册到网关，图却画成一模一样的
 * 执行节点）。后端 /v1/monitor/topology 现有 status 是【流量健康位】（HEALTHY|ERROR），
 * 不是路由生命周期——新增可选字段 route_status（RouteService.getStatus()，后端补字段由
 * mvn 线顺带）；前端按可选字段处理：route_status==='DRAFT' → 节点降饱和（is-draft）+
 * 「草稿」角标（testid topo-draft-tag，节点内）；字段缺失（旧后端）→ 正常渲染零变化。
 *
 * mock 面同 Overview.test.ts（@/api/v2 / @/api/misc / usePermission 三件）。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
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

vi.mock('@/api/v2', () => ({ fetchTrafficSummary: mocks.fetchTrafficSummary }))
vi.mock('@/api/misc', () => ({ getTopology: mocks.getTopology, listAuditLogs: mocks.listAuditLogs }))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Overview from '@/views-v2/overview/Overview.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function makeTraffic(routeId: string, over: Record<string, unknown> = {}) {
  return {
    route_id: routeId, route_name: `${routeId}_svc`, path: `/api/${routeId}/**`, status: 'PUBLISHED',
    hits_24h: 1000, qps: 10, p95_latency_ms: 20, avg_latency_ms: 10,
    status_codes: { c2xx: 900, c4xx: 60, c5xx: 40 },
    upstream: null, source: 'prometheus', quantile_fallback: false, ...over
  }
}
function defaultTraffic() {
  return [
    makeTraffic('d1', { route_name: 'api_gateway', path: '/api/**' }),
    makeTraffic('b1', { route_name: 'user_service', path: '/api/user/**' }),
    makeTraffic('dr1', { route_name: 'draft_svc', path: '/api/draft/**', status: 'DRAFT' })
  ]
}
/** topology 形状同真实端点；dr1 带后端待补的 route_status 字段（S-10 数据源） */
function defaultTopology(over: { withRouteStatus?: boolean } = {}) {
  const node = (id: string, name: string, type: 'DISPATCH' | 'BACKEND', routeStatus?: string) => {
    const base: Record<string, unknown> = { id, name, type, status: 'HEALTHY' }
    if (over.withRouteStatus) base.route_status = routeStatus ?? 'PUBLISHED'
    return base
  }
  return {
    nodes: [
      node('d1', 'api_gateway', 'DISPATCH'),
      node('b1', 'user_service', 'BACKEND'),
      node('dr1', 'draft_svc', 'BACKEND', 'DRAFT')
    ],
    edges: [{ source_id: 'd1', target_id: 'b1', condition: 'PATH CONTAINS /api/user' }]
  }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: ReturnType<typeof createRouter> }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/overview', component: Overview as any },
      { path: '/v2/plugins/chain', component: { template: '<div />' } }
    ]
  })
  await router.push('/v2/overview')
  await router.isReady()
  const wrapper = mount(Overview, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, sel: string) => w.find(`[data-testid="${sel}"]`)

// jsdom clientWidth 恒 0：按测试口径 patched 到固定容器宽（fit 度量通道）
let patchedWidth: number | null = null
beforeEach(() => {
  setActivePinia(createPinia())
  patchedWidth = null
  Object.defineProperty(HTMLElement.prototype, 'clientWidth', {
    configurable: true,
    get() { return patchedWidth ?? 0 }
  })
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue(defaultTraffic())
  mocks.getTopology.mockReset().mockResolvedValue(defaultTopology())
  mocks.listAuditLogs.mockReset().mockResolvedValue({ records: [], total: 0, size: 5, current: 1, pages: 1 })
  mocks.canEdit.mockReturnValue(true)
})
afterEach(() => {
  // @ts-expect-error 测试夹具清理（clientWidth 是本文件在原型上定义的 own property）
  delete HTMLElement.prototype.clientWidth
})

// ── S17-U3 S-1：进页一次性缩放适配 ────────────────────────────────────────
describe('S17-U3 S-1 — 拓扑进页一次性 fit（缩放适配）', () => {
  it('容器 600px < 画布宽 → 首图就绪后 stage 降比（scale < 1）+ 横滚收起（is-fitted）', async () => {
    patchedWidth = 600
    const { wrapper } = await factory()
    const stage = wrapper.find('.topo-stage')
    expect(stage.exists(), 'fit 需要 stage 包裹层').toBe(true)
    expect(stage.attributes('style')).toMatch(/scale\(0\.\d+\)/)
    expect(wrapper.find('.topo-scroll').classes()).toContain('is-fitted')
    // 节点仍全部在 DOM（缩小不裁节点）
    expect(one(wrapper, 'topo-node-backend-b1').exists()).toBe(true)
  })

  it('fit 恰一次：数据刷新（topology 轮询回包变化、画布变宽）后缩放比不重算（latch）', async () => {
    patchedWidth = 600
    const { wrapper } = await factory()
    const before = wrapper.find('.topo-stage').attributes('style')
    // 模拟下一轮轮询：走组件自身的 loadTopology（VTU 可直达 script setup 绑定）重拉拓扑
    mocks.getTopology.mockResolvedValue({
      nodes: [
        { id: 'd1', name: 'api_gateway', type: 'DISPATCH', status: 'HEALTHY' },
        { id: 'b1', name: 'user_service', type: 'BACKEND', status: 'HEALTHY' },
        { id: 'b2', name: 'order_service', type: 'BACKEND', status: 'HEALTHY' },
        { id: 'b3', name: 'product_service', type: 'BACKEND', status: 'HEALTHY' },
        { id: 'dr1', name: 'draft_svc', type: 'BACKEND', status: 'HEALTHY' }
      ],
      edges: [
        { source_id: 'd1', target_id: 'b1', condition: '' },
        { source_id: 'd1', target_id: 'b2', condition: '' }
      ]
    })
    await (wrapper.vm as unknown as { loadTopology: () => Promise<void> }).loadTopology()
    await flushPromises()
    const after = wrapper.find('.topo-stage').attributes('style')
    // S29-U1：latch 只钉缩放比 —— 整串 style 断言退役（旧 y 按顺序占行时刷新前后 canvasH
    // 恰好都不变，整串相等是巧合；树布局下 canvasH 实时跟随节点包围盒重算，本就该变）。
    // 缩放比必须逐字不变（latch 语义本体）：
    const scaleOf = (style: string | undefined) => /scale\(([\d.]+)\)/.exec(style ?? '')?.[1]
    expect(scaleOf(after), 'fit 只在首图执行一次，刷新不重算缩放比').toBe(scaleOf(before))
    expect(scaleOf(after), '确已进入 fit 态（有缩放）').toBeDefined()
    // 新节点照常渲染（fit 不影响数据更新本身）
    expect(one(wrapper, 'topo-node-backend-b3').exists()).toBe(true)
  })

  it('画布放得下（容器 1400px ≥ 画布宽）→ 不缩放（无 is-fitted、无 scale 变换）', async () => {
    patchedWidth = 1400
    const { wrapper } = await factory()
    const stage = wrapper.find('.topo-stage')
    expect(stage.exists()).toBe(true)
    expect(stage.attributes('style') ?? '').not.toMatch(/scale\(0\.\d+\)/)
    expect(wrapper.find('.topo-scroll').classes()).not.toContain('is-fitted')
  })
})

// ── S17-U3 S-10：草稿节点视觉态 ──────────────────────────────────────────
describe('S17-U3 S-10 — 拓扑草稿节点降饱和 + 「草稿」角标', () => {
  it('route_status=DRAFT → 节点 is-draft 降饱和 + 节点内 topo-draft-tag「草稿」（根 testid 不变）', async () => {
    mocks.getTopology.mockResolvedValue(defaultTopology({ withRouteStatus: true }))
    const { wrapper } = await factory()
    const draft = one(wrapper, 'topo-node-backend-dr1')
    expect(draft.exists()).toBe(true)
    expect(draft.classes()).toContain('is-draft')
    const tag = one(wrapper, 'topo-draft-tag')
    expect(tag.exists()).toBe(true)
    expect(tag.text()).toContain(t('v2.routes.statusDraft'))
    // 已发布节点不受牵连
    const live = one(wrapper, 'topo-node-backend-b1')
    expect(live.classes()).not.toContain('is-draft')
    expect(live.find('[data-testid="topo-draft-tag"]').exists()).toBe(false)
  })

  it('route_status 缺失（旧后端形状）→ 全部节点正常渲染零变化', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'topo-node-backend-dr1').classes()).not.toContain('is-draft')
    expect(one(wrapper, 'topo-draft-tag').exists()).toBe(false)
  })
})

// dig 同 Overview.test.ts（locale 直读，页面渲染文案比对）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
function t(key: string): string {
  return String(dig(zhCN, key))
}

// ── S17-U3 打回修复：latch 只在真实拓扑到达后生效（合成节点期量宽必误判「放得下」）──
describe('S17-U3 S-1 打回 — 合成节点期不 latch，真实拓扑到达才 fit', () => {
  it('拓扑未到（topoEdges 空，仅合成节点）→ 不缩放不 latch；真实拓扑到达且超宽 → 此时才 scale < 1', async () => {
    patchedWidth = 600
    mocks.getTopology.mockResolvedValueOnce({ nodes: [], edges: [] })
    const { wrapper } = await factory()
    await flushPromises()
    // 合成节点已渲染（client/gateway/chain，canvasW=下限 620），但无拓扑数据 → 不 fit 不 latch
    expect(one(wrapper, 'topo-node-gateway').exists()).toBe(true)
    expect(wrapper.find('.topo-stage').attributes('style') ?? '').not.toMatch(/scale\(0\.\d+\)/)
    expect(wrapper.find('.topo-scroll').classes()).not.toContain('is-fitted')
    // 真实拓扑到达（3 节点，canvasW≈780 > 600）→ 此时才执行一次性 fit
    mocks.getTopology.mockResolvedValue(defaultTopology())
    await (wrapper.vm as unknown as { loadTopology: () => Promise<void> }).loadTopology()
    await flushPromises()
    expect(wrapper.find('.topo-stage').attributes('style')).toMatch(/scale\(0\.\d+\)/)
    expect(wrapper.find('.topo-scroll').classes()).toContain('is-fitted')
  })
})
