import { canEditRoute, canOfflineRoute } from '@/composables/useRouteActions'
import type { RouteNode } from '@/api/routes'

export interface RouteMenuItem {
  key: string
  labelKey: string
  icon: string
  danger?: boolean
  visible: boolean
}

export function buildRouteMenu(route: RouteNode, opts: { canEdit: boolean }): RouteMenuItem[] {
  const editable = opts.canEdit && canEditRoute(route.status)
  const offlineable = opts.canEdit && canOfflineRoute(route.status)
  return [
    { key: 'edit', labelKey: 'common.edit', icon: 'ri-edit-line', visible: editable },
    { key: 'quickPublish', labelKey: 'v2.routes.actPublish', icon: 'ri-upload-2-line', visible: editable },
    { key: 'offline', labelKey: 'v2.routes.actOffline', icon: 'ri-arrow-go-back-line', visible: offlineable },
    { key: 'copy', labelKey: 'v2.routes.actCopy', icon: 'ri-clipboard-line', visible: opts.canEdit },
    { key: 'delete', labelKey: 'v2.routes.actDelete', icon: 'ri-delete-bin-line', danger: true, visible: editable }
  ]
}

export const MENU_VIEWPORT_MARGIN = 8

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
