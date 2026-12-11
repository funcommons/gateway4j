/**
 * S27-F2a：路由节点菜单条目构造（纯函数，零副作用零请求零导航）——「节点右键菜单」与
 * 右栏「概览」操作区共用一份条目与显隐，执行归页面层（接线票）。显隐逐项对齐路由列表页
 * List.vue 的 qa-*（L269–299）与 act-*（L336–379），门禁复用 useRouteActions 纯函数
 * （canEditRoute / canOfflineRoute），不另造第二份状态矩阵；完整矩阵由 routeMenu.test.ts
 * 对照钉死。差异条目：tree 决策树仅 DISPATCH——v2 列表页没有决策树入口（全库检索无
 * routes/tree 导航），按票面给定显隐落地。labelKey 复用 v2.routes.* / common.edit，仅
 * 「前往发布页」为本票新增（v2.routeOverview.goPublishPage，与快捷发布 actPublish 区分）。
 */
import { canEditRoute, canOfflineRoute } from '@/composables/useRouteActions'
import type { RouteNode } from '@/api/routes'

/** 菜单条目（visible 表达显隐；数组恒含全量条目，消费方自行 filter(visible)） */
export interface RouteMenuItem {
  /** 事件 key（select / action 原样回传给接线票） */
  key: string
  /** i18n key（t(labelKey) 取文案） */
  labelKey: string
  /** RemixIcon 名（FcIcon 用） */
  icon: string
  /** 危险项（删除）红色高亮 */
  danger?: boolean
  /** 显隐（与列表页显隐矩阵逐项对齐，见文件头） */
  visible: boolean
}

/**
 * 条目构造。opts.canEdit = 页面权限合成结果（usePermission().canEdit('route')，宿主传入；
 * 本层不内检权限——与 useRouteActions 的门禁口径一致：显隐在入口层合成）。
 */
export function buildRouteMenu(route: RouteNode, opts: { canEdit: boolean }): RouteMenuItem[] {
  const editable = opts.canEdit && canEditRoute(route.status)
  const offlineable = opts.canEdit && canOfflineRoute(route.status)
  return [
    { key: 'detail', labelKey: 'v2.routes.actDetail', icon: 'ri-file-list-3-line', visible: true },
    { key: 'debug', labelKey: 'v2.routes.actDebug', icon: 'ri-terminal-line', visible: true },
    { key: 'try', labelKey: 'v2.routes.actTry', icon: 'ri-flask-line', visible: true },
    { key: 'edit', labelKey: 'common.edit', icon: 'ri-edit-line', visible: editable },
    { key: 'quickPublish', labelKey: 'v2.routes.actPublish', icon: 'ri-upload-2-line', visible: editable },
    { key: 'publish', labelKey: 'v2.routeOverview.goPublishPage', icon: 'ri-upload-2-line', visible: true },
    { key: 'offline', labelKey: 'v2.routes.actOffline', icon: 'ri-arrow-go-back-line', visible: offlineable },
    { key: 'copy', labelKey: 'v2.routes.actCopy', icon: 'ri-clipboard-line', visible: true },
    { key: 'canvas', labelKey: 'v2.routes.actCanvas', icon: 'ri-edit-line', visible: true },
    { key: 'tree', labelKey: 'v2.routes.decisionTree', icon: 'ri-git-branch-line', visible: route.route_type === 'DISPATCH' },
    { key: 'delete', labelKey: 'v2.routes.actDelete', icon: 'ri-delete-bin-line', danger: true, visible: editable }
  ]
}

/** 浮层与视口的安全边距（px） */
export const MENU_VIEWPORT_MARGIN = 8

/**
 * 视口越界翻转（纯几何，RouteNodeMenu 用）：右越界 → 向左翻贴右边距；下越界 → 向上翻贴
 * 底边距；尺寸未测得（w/h = 0，首帧 / jsdom）不夹；极小视口不翻出负坐标（下限 = 边距）。
 */
export function clampMenuPos(
  x: number,
  y: number,
  vw: number,
  vh: number,
  w: number,
  h: number
): { x: number; y: number } {
  let nx = x
  let ny = y
  if (w > 0 && x + w + MENU_VIEWPORT_MARGIN > vw) nx = Math.max(MENU_VIEWPORT_MARGIN, vw - w - MENU_VIEWPORT_MARGIN)
  if (h > 0 && y + h + MENU_VIEWPORT_MARGIN > vh) ny = Math.max(MENU_VIEWPORT_MARGIN, vh - h - MENU_VIEWPORT_MARGIN)
  return { x: nx, y: ny }
}
