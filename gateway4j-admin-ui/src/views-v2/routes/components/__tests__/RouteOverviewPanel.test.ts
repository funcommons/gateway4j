/**
 * S27-F2a【T/RED 先红为预期】：路由拓扑右栏「概览」面板 RouteOverviewPanel.vue（纯展示）的测试。
 *
 * 契约：
 * - props: { route: RouteNode; canEdit: boolean; busy?: boolean }；emits: action(key)
 * - 纯配置信息（不做指标健康，既定原则）：名称 / 状态徽标（生命周期口径与列表页
 *   statusBadge 同源）/ 类型 / 路径 / 上游地址（仅后置路由显示 host）；DISPATCH 无上游行。
 * - 流量链路 chips 与列表页 flowChips 同构：
 *   后置 = 路径匹配 → 「N 插件」（violet 类）→ 上游 host；分发 = 路径匹配 → 决策树 → 「N 分支」。
 * - 谓词/过滤器 chips 与列表页 defChips 同构：名称 chip（definitionName 取名、Path 除外）、
 *   title = 定义串全文、每类最多 3 枚、超出折「+N」chip（title = 余下定义串换行拼接）；
 *   无定义整行不渲染。
 * - 遮蔽预警三态：无（不渲染）/ possible（琥珀）/ certain（红）；级别单出口 = 列表页
 *   shadowLevel 同款（any certain → certain）；逐条 message 列表；「去详情看」→ emit action('detail')。
 * - 操作按钮区 = buildRouteMenu(route, { canEdit }) 的 visible 子集；每钮 testid = rt-act-<key>；
 *   点击 emit action(key)；busy 时全钮 disabled；delete 带 danger 类。
 * - 根元素 testid = rt-overview。
 */
import { describe, it, expect, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import RouteOverviewPanel from '../RouteOverviewPanel.vue'
import type { RouteNode } from '@/api/routes'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

/** dig：按点路径取 locale 值 */
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string, params?: Record<string, unknown>) => {
  let text = String(dig(zhCN, key))
  for (const [k, v] of Object.entries(params ?? {})) text = text.replace(new RegExp(`\\{${k}\\}`, 'g'), String(v))
  return text
}

/** 后置路由夹具：4 谓词（Path 除外 3 枚）+ 2 过滤器 + 2 插件 + 上游 + possible 遮蔽 */
function backendRoute(over: Partial<RouteNode> = {}): RouteNode {
  return {
    id: 'r1',
    route_name: '订单路由',
    route_type: 'BACKEND',
    path: '/api/orders',
    upstream_url: 'http://10.0.0.11:9001',
    status: 'PUBLISHED',
    sort_order: 1,
    config_version: '3',
    created_at: 1,
    updated_at: 2,
    plugins: [
      { plugin_id: 'p1', plugin_name: 'JWT校验', sort_order: 1 },
      { plugin_id: 'p2', plugin_name: '限流', sort_order: 2 }
    ],
    children: [],
    predicates: ['Path=/api/orders', 'Header=X-Req', 'Query=trace', 'Method=GET,POST'],
    filters: ['StripPrefix=1', 'AddRequestHeader=k=v'],
    shadow_warnings: [
      { level: 'possible', message: '路径与 /api/orders/** 重叠' }
    ],
    ...over
  } as RouteNode
}

/** 分发路由夹具：无谓词过滤器键（旧后端形态）+ 3 分支 */
function dispatchRoute(over: Partial<RouteNode> = {}): RouteNode {
  return {
    id: 'd1',
    route_name: '分发路由',
    route_type: 'DISPATCH',
    status: 'DRAFT',
    sort_order: 0,
    config_version: '5',
    created_at: 1,
    updated_at: 2,
    plugins: [],
    children: [backendRoute({ id: 'c1' }), backendRoute({ id: 'c2' }), backendRoute({ id: 'c3' })],
    ...over
  } as RouteNode
}

async function factory(props: { route: RouteNode; canEdit: boolean; busy?: boolean }) {
  return mount(RouteOverviewPanel, {
    props,
    global: { plugins: [ElementPlus, createPinia(), i18n] }
  })
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const all = (w: VueWrapper<any>, tid: string) => w.findAll(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
})

describe('RouteOverviewPanel · 信息字段', () => {
  it('名称 / 状态徽标 / 类型 / 路径 / 上游 host（后置）', async () => {
    const w = await factory({ route: backendRoute(), canEdit: true })
    expect(one(w, 'rt-overview').exists()).toBe(true)
    expect(one(w, 'rt-overview-name').text()).toBe('订单路由')
    expect(one(w, 'rt-overview-status').text()).toContain(t('v2.routes.statusPublished'))
    expect(one(w, 'rt-overview-type').text()).toBe(t('v2.routeOverview.typeBackend'))
    expect(one(w, 'rt-overview-path').text()).toBe('/api/orders')
    expect(one(w, 'rt-overview-upstream').text()).toBe('10.0.0.11:9001')
  })

  it('分发路由：类型=分发、无上游行（不造数）', async () => {
    const w = await factory({ route: dispatchRoute(), canEdit: true })
    expect(one(w, 'rt-overview-type').text()).toBe(t('v2.routeOverview.typeDispatch'))
    expect(one(w, 'rt-overview-upstream').exists()).toBe(false)
  })

  it('CHANGING 徽标=变更中 / OFFLINE=已下线 / DRAFT=草稿（生命周期口径与列表页同源）', async () => {
    const w1 = await factory({ route: backendRoute({ status: 'CHANGING' }), canEdit: true })
    expect(one(w1, 'rt-overview-status').text()).toContain(t('v2.routes.statusChanging'))
    const w2 = await factory({ route: backendRoute({ status: 'OFFLINE' }), canEdit: true })
    expect(one(w2, 'rt-overview-status').text()).toContain(t('v2.routes.statusOffline'))
    const w3 = await factory({ route: backendRoute({ status: 'DRAFT' }), canEdit: true })
    expect(one(w3, 'rt-overview-status').text()).toContain(t('v2.routes.statusDraft'))
  })

  it('旧后端缺 path 键 → 显示 — 占位', async () => {
    const w = await factory({ route: backendRoute({ path: undefined }), canEdit: true })
    expect(one(w, 'rt-overview-path').text()).toBe('—')
  })
})

describe('RouteOverviewPanel · 流量链路 chips（两类）', () => {
  it('后置：路径匹配 → 「2 插件」（violet 类）→ 上游 host', async () => {
    const w = await factory({ route: backendRoute(), canEdit: true })
    const chips = all(w, 'rt-overview-flow-chip')
    expect(chips.map((c) => c.text())).toEqual([
      t('v2.routes.flowMatch'),
      t('v2.routes.pluginCount', { n: 2 }),
      '10.0.0.11:9001'
    ])
    // violet 类只在插件计数 chip 上（列表页 rt-chip-violet 同语义）
    expect(chips[1].classes().some((c) => c.includes('violet'))).toBe(true)
    expect(chips[2].classes().some((c) => c.includes('violet'))).toBe(false)
  })

  it('分发：路径匹配 → 决策树 → 「3 分支」', async () => {
    const w = await factory({ route: dispatchRoute(), canEdit: true })
    const chips = all(w, 'rt-overview-flow-chip')
    expect(chips.map((c) => c.text())).toEqual([
      t('v2.routes.flowMatch'),
      t('v2.routes.decisionTree'),
      t('v2.routes.branchCount', { n: 3 })
    ])
  })
})

describe('RouteOverviewPanel · 谓词/过滤器 chips', () => {
  it('谓词排除 Path、名称 chip title=定义串全文；过滤器照排', async () => {
    const w = await factory({ route: backendRoute(), canEdit: true })
    const preds = all(w, 'rt-pred-r1')
    expect(preds.map((p) => p.text())).toEqual(['Header', 'Query', 'Method'])
    expect(preds[0].attributes('title')).toBe('Header=X-Req')
    const filters = all(w, 'rt-filter-r1')
    expect(filters.map((p) => p.text())).toEqual(['StripPrefix', 'AddRequestHeader'])
    expect(filters[0].attributes('title')).toBe('StripPrefix=1')
  })

  it('每类超 3 枚折「+N」：title=余下定义串换行拼接', async () => {
    const route = backendRoute({
      predicates: ['Path=/a', 'Header=A', 'Query=B', 'Method=GET', 'Weight=g1=5', 'FromHeader=h'],
      filters: ['StripPrefix=1', 'AddRequestHeader=k=v', 'RemoveRequestHeader=x', 'RewritePath=/a/=/b/']
    })
    const w = await factory({ route, canEdit: true })
    expect(all(w, 'rt-pred-r1').length).toBe(3)
    const more = one(w, 'rt-pred-more-r1')
    expect(more.text()).toBe('+2')
    expect(more.attributes('title')).toBe('Weight=g1=5\nFromHeader=h')
    expect(all(w, 'rt-filter-r1').length).toBe(3)
    expect(one(w, 'rt-filter-more-r1').text()).toBe('+1')
    expect(one(w, 'rt-filter-more-r1').attributes('title')).toBe('RewritePath=/a/=/b/')
  })

  it('无谓词过滤器（旧后端缺键）整行不渲染', async () => {
    const w = await factory({ route: dispatchRoute(), canEdit: true })
    expect(w.find('.ov-defs').exists()).toBe(false)
  })
})

describe('RouteOverviewPanel · 遮蔽预警三态', () => {
  it('无告警不渲染', async () => {
    const w = await factory({ route: backendRoute({ shadow_warnings: [] }), canEdit: true })
    expect(one(w, 'rt-shadow-warn').exists()).toBe(false)
  })

  it('possible：琥珀级、逐条 message、「去详情看」→ action(detail)', async () => {
    const w = await factory({ route: backendRoute(), canEdit: true })
    const block = one(w, 'rt-shadow-warn')
    expect(block.exists()).toBe(true)
    expect(block.attributes('data-level')).toBe('possible')
    expect(all(w, 'rt-shadow-msg-0').map((m) => m.text())).toEqual(['路径与 /api/orders/** 重叠'])
    await one(w, 'rt-shadow-go').trigger('click')
    expect(w.emitted('action')).toEqual([['detail']])
  })

  it('certain：any certain → 整块 certain（级别单出口同列表页 shadowLevel）', async () => {
    const w = await factory({
      route: backendRoute({
        shadow_warnings: [
          { level: 'possible', message: '疑似重叠' },
          { level: 'certain', message: '完全遮蔽 /api/orders' }
        ]
      }),
      canEdit: true
    })
    expect(one(w, 'rt-shadow-warn').attributes('data-level')).toBe('certain')
    expect(all(w, 'rt-shadow-msg-1').map((m) => m.text())).toEqual(['完全遮蔽 /api/orders'])
  })
})

describe('RouteOverviewPanel · 操作按钮区', () => {
  it('可见集合 = buildRouteMenu visible 子集；点击 emit action(key)', async () => {
    const w = await factory({ route: backendRoute({ status: 'PUBLISHED' }), canEdit: true })
    const keys = w.findAll('[data-testid^="rt-act-"]').map(
      (b: any) => (b.attributes('data-testid') ?? '').replace('rt-act-', '')
    )
    expect(keys).toEqual(['detail', 'debug', 'try', 'publish', 'offline', 'copy', 'canvas'])
    await one(w, 'rt-act-offline').trigger('click')
    expect(w.emitted('action')).toEqual([['offline']])
  })

  it('无编辑权限：写钮（edit/quickPublish/offline/delete）不渲染', async () => {
    const w = await factory({ route: backendRoute({ status: 'DRAFT' }), canEdit: false })
    const keys = w.findAll('[data-testid^="rt-act-"]').map(
      (b: any) => (b.attributes('data-testid') ?? '').replace('rt-act-', '')
    )
    expect(keys).toEqual(['detail', 'debug', 'try', 'publish', 'copy', 'canvas'])
    expect(one(w, 'rt-act-edit').exists()).toBe(false)
    expect(one(w, 'rt-act-delete').exists()).toBe(false)
  })

  it('delete 带 danger 类；busy=true 全钮 disabled', async () => {
    const w = await factory({ route: backendRoute({ status: 'DRAFT' }), canEdit: true, busy: true })
    expect(one(w, 'rt-act-delete').classes().some((c) => c.includes('danger'))).toBe(true)
    const buttons = w.findAll('[data-testid^="rt-act-"]')
    expect(buttons.length).toBeGreaterThan(0)
    for (const b of buttons) expect(b.attributes('disabled')).toBeDefined()
    // busy 下点击不 emit（disabled 拦不全程序化 click，onAction 里的 busy 守卫兜底）
    await one(w, 'rt-act-detail').trigger('click')
    expect(w.emitted('action')).toBeFalsy()
  })

  it('分发路由比后置多「决策树」钮', async () => {
    const w = await factory({ route: dispatchRoute({ status: 'PUBLISHED' }), canEdit: true })
    expect(one(w, 'rt-act-tree').exists()).toBe(true)
  })
})
