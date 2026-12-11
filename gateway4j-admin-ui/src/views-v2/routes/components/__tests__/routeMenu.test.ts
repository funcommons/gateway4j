/**
 * S27-F2a【T/RED 先红为预期】：路由节点右键菜单条目构造 routeMenu.ts 的测试。
 *
 * 契约（事实源 = 路由列表页 List.vue 的悬停快捷操作 qa-*（L269–299）与展开行动作卡
 * act-*（L336–379），显隐复用已提交 useRouteActions 的 canEditRoute / canOfflineRoute）：
 * - buildRouteMenu(route, { canEdit }) → RouteMenuItem[]（key/labelKey/icon/danger/visible），
 *   全量条目恒在、visible 表达显隐；条目序 = 票面给定序：
 *   detail → debug → try → edit → quickPublish → publish → offline → copy → canvas → tree → delete
 * - 显隐矩阵与列表页逐项对齐：
 *   detail / debug / try 恒显（qa-detail / qa-try、act-detail / act-debug / act-try 均无门禁）
 *   edit（qa-edit）：canEdit ∧ (DRAFT|OFFLINE)
 *   quickPublish（qa-publish）：canEdit ∧ (DRAFT|OFFLINE)
 *   publish 前往发布页（act-publish）：恒显（列表页该钮无 v-if）
 *   offline（qa-offline / act-offline）：canEdit ∧ PUBLISHED
 *   copy（act-copy）：恒显（列表页无 canEdit 门）
 *   canvas（act-canvas）：恒显（列表页无 v-if）
 *   delete（act-delete）：canEdit ∧ (DRAFT|OFFLINE)，danger
 *   CHANGING：四钮全不显（List.vue L368–370 注释同口径：放弃变更走 offline 后端必拒，不迁死钮）
 *   tree 决策树：仅 DISPATCH——列表页（v2）没有决策树入口（全库检索无 routes/tree 导航），
 *   按票面给定显隐落地；BACKEND 不显。
 * - labelKey 尽量复用既有 key（v2.routes.* / common.edit），本票新增仅 v2.routeOverview.goPublishPage；
 *   每一个 labelKey 必须在 zh-CN 与 en-US 两个 locale 里都能取到非空文案（缺键即红）。
 * - clampMenuPos：视口越界翻转的纯几何（菜单尺寸未测得（0）时不夹、留 8px 边距）。
 */
import { describe, it, expect } from 'vitest'
import { buildRouteMenu, clampMenuPos } from '../routeMenu'
import type { RouteNode } from '@/api/routes'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/** 节点夹具（RouteNode 全键；route_type/status/断言关注字段经 over 覆盖） */
function makeRoute(over: Partial<RouteNode> = {}): RouteNode {
  return {
    id: 'r1',
    route_name: '订单路由',
    route_type: 'BACKEND',
    path: '/api/orders',
    upstream_url: 'http://10.0.0.11:9001',
    status: 'DRAFT',
    sort_order: 1,
    config_version: '3',
    created_at: 1,
    updated_at: 2,
    plugins: [{ plugin_id: 'p1', plugin_name: 'JWT校验', sort_order: 1 }],
    children: [],
    predicates: ['Path=/api/orders'],
    filters: ['StripPrefix=1'],
    shadow_warnings: [],
    ...over
  } as RouteNode
}

const visibleKeys = (route: RouteNode, canEdit = true): string[] =>
  buildRouteMenu(route, { canEdit })
    .filter((i) => i.visible)
    .map((i) => i.key)

/** dig：按点路径取 locale 值（undefined = key 缺失） */
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}

describe('buildRouteMenu · 显隐矩阵（对照 List.vue qa-* / act-*）', () => {
  it('BACKEND + canEdit + DRAFT：编辑/快捷发布/删除在、下线不在（qa-edit/qa-publish/act-delete vs qa-offline）', () => {
    expect(visibleKeys(makeRoute({ status: 'DRAFT' }))).toEqual([
      'detail', 'debug', 'try', 'edit', 'quickPublish', 'publish', 'copy', 'canvas', 'delete'
    ])
  })

  it('BACKEND + canEdit + PUBLISHED：下线在、编辑/快捷发布/删除不在（qa-offline / act-offline 口径）', () => {
    expect(visibleKeys(makeRoute({ status: 'PUBLISHED' }))).toEqual([
      'detail', 'debug', 'try', 'publish', 'offline', 'copy', 'canvas'
    ])
  })

  it('BACKEND + canEdit + OFFLINE：与 DRAFT 同集合（下线后可直接重发布/再编辑/可删除）', () => {
    expect(visibleKeys(makeRoute({ status: 'OFFLINE' }))).toEqual(
      visibleKeys(makeRoute({ status: 'DRAFT' }))
    )
  })

  it('BACKEND + canEdit + CHANGING：编辑/快捷发布/下线/删除四钮全不显（List.vue 注释同口径）', () => {
    expect(visibleKeys(makeRoute({ status: 'CHANGING' }))).toEqual([
      'detail', 'debug', 'try', 'publish', 'copy', 'canvas'
    ])
  })

  it('无编辑权限：写操作全不显（canEdit=false 逐状态），只读项不变', () => {
    expect(visibleKeys(makeRoute({ status: 'DRAFT' }), false)).toEqual([
      'detail', 'debug', 'try', 'publish', 'copy', 'canvas'
    ])
    expect(visibleKeys(makeRoute({ status: 'PUBLISHED' }), false)).toEqual([
      'detail', 'debug', 'try', 'publish', 'copy', 'canvas'
    ])
    expect(visibleKeys(makeRoute({ status: 'OFFLINE' }), false)).toEqual(
      visibleKeys(makeRoute({ status: 'DRAFT' }), false)
    )
    expect(visibleKeys(makeRoute({ status: 'CHANGING' }), false)).toEqual(
      visibleKeys(makeRoute({ status: 'DRAFT' }), false)
    )
  })

  it('分发与后置的差异：tree 仅分发路由可见，其余条目显隐一致', () => {
    const dispatch = makeRoute({ route_type: 'DISPATCH', children: [makeRoute({ id: 'c1' })] })
    const backend = makeRoute()
    expect(visibleKeys(dispatch)).toContain('tree')
    expect(visibleKeys(backend)).not.toContain('tree')
    // 其余条目完全一致（去掉 tree 后比对）
    const withoutTree = (keys: string[]) => keys.filter((k) => k !== 'tree')
    expect(withoutTree(visibleKeys(dispatch, false))).toEqual(withoutTree(visibleKeys(backend, false)))
    expect(withoutTree(visibleKeys(dispatch, true))).toEqual(withoutTree(visibleKeys(backend, true)))
  })

  it('条目序 = 票面给定序（分发 DRAFT + canEdit 全量可见形态）', () => {
    const dispatch = makeRoute({ route_type: 'DISPATCH', status: 'DRAFT' })
    expect(visibleKeys(dispatch)).toEqual([
      'detail', 'debug', 'try', 'edit', 'quickPublish', 'publish', 'copy', 'canvas', 'tree', 'delete'
    ])
  })

  it('danger 标记只在 delete 上', () => {
    const items = buildRouteMenu(makeRoute({ status: 'DRAFT' }), { canEdit: true })
    for (const item of items.filter((i) => i.key !== 'delete')) {
      expect(item.danger, `item ${item.key} 不该是 danger`).toBeFalsy()
    }
    expect(items.find((i) => i.key === 'delete')?.danger).toBe(true)
  })

  it('全量条目恒在（visible 标志表达显隐，不裁剪数组）', () => {
    expect(buildRouteMenu(makeRoute(), { canEdit: false }).map((i) => i.key)).toEqual([
      'detail', 'debug', 'try', 'edit', 'quickPublish', 'publish', 'offline', 'copy', 'canvas', 'tree', 'delete'
    ])
  })
})

describe('buildRouteMenu · labelKey 双语可解析', () => {
  const items = buildRouteMenu(makeRoute(), { canEdit: true })

  it('每个 labelKey 在 zh-CN 与 en-US 都能取到非空文案（缺键即红）', () => {
    for (const item of items) {
      expect(String(dig(zhCN, item.labelKey) ?? '').length, `zh 缺 ${item.labelKey}`).toBeGreaterThan(0)
      expect(String(dig(enUS, item.labelKey) ?? '').length, `en 缺 ${item.labelKey}`).toBeGreaterThan(0)
    }
  })

  it('既有 key 复用清单（钉住不漂移：labelKey 与列表页按钮文案同源）', () => {
    const keyOf = (k: string) => items.find((i) => i.key === k)?.labelKey
    expect(keyOf('detail')).toBe('v2.routes.actDetail')
    expect(keyOf('debug')).toBe('v2.routes.actDebug')
    expect(keyOf('try')).toBe('v2.routes.actTry')
    expect(keyOf('edit')).toBe('common.edit')
    expect(keyOf('quickPublish')).toBe('v2.routes.actPublish')
    expect(keyOf('publish')).toBe('v2.routeOverview.goPublishPage')
    expect(keyOf('offline')).toBe('v2.routes.actOffline')
    expect(keyOf('copy')).toBe('v2.routes.actCopy')
    expect(keyOf('canvas')).toBe('v2.routes.actCanvas')
    expect(keyOf('tree')).toBe('v2.routes.decisionTree')
    expect(keyOf('delete')).toBe('v2.routes.actDelete')
  })

  it('icon 恒非空', () => {
    for (const item of items) expect(item.icon.length).toBeGreaterThan(0)
  })
})

describe('clampMenuPos · 视口越界翻转', () => {
  it('视口内不夹', () => {
    expect(clampMenuPos(100, 100, 1024, 768, 200, 300)).toEqual({ x: 100, y: 100 })
  })

  it('右越界 → 向左翻（贴右边距）', () => {
    expect(clampMenuPos(1015, 100, 1024, 768, 200, 300)).toEqual({ x: 1024 - 200 - 8, y: 100 })
  })

  it('下越界 → 向上翻（贴底边距）', () => {
    expect(clampMenuPos(100, 700, 1024, 768, 200, 300)).toEqual({ x: 100, y: 768 - 300 - 8 })
  })

  it('双向越界一起翻', () => {
    expect(clampMenuPos(1015, 760, 1024, 768, 200, 300)).toEqual({ x: 1024 - 200 - 8, y: 768 - 300 - 8 })
  })

  it('尺寸未测得（0）时不夹（jsdom / 首帧）', () => {
    expect(clampMenuPos(1015, 760, 1024, 768, 0, 0)).toEqual({ x: 1015, y: 760 })
  })

  it('极小视口不翻出负坐标（下限 = 边距）', () => {
    expect(clampMenuPos(0, 0, 60, 40, 200, 300).x).toBeGreaterThanOrEqual(8)
    expect(clampMenuPos(0, 0, 60, 40, 200, 300).y).toBeGreaterThanOrEqual(8)
  })
})
