/**
 * S24-U1（契约 §16.7 插件位置模型）：位置摘要文案的唯一实现源。
 * 列表位置列（plg-placement-<id>）与编辑器位置摘要（ped-placement）共用，
 * 四态：共享段 / {n} 条路由 / 共享段 · {n} 条路由 / 未放置 —— 由详情派生字段
 * in_shared_chain（是否在共享段有位置）与 route_count（路由段位置数）决定。
 */
type TFn = (key: string, params?: Record<string, unknown>) => string

export function placementSummaryText(inSharedChain: boolean, routeCount: number, t: TFn): string {
  if (inSharedChain && routeCount > 0) return t('v2.plugins.placementBoth', { n: routeCount })
  if (inSharedChain) return t('v2.plugins.placementShared')
  if (routeCount > 0) return t('v2.plugins.placementRoutes', { n: routeCount })
  return t('v2.plugins.placementNone')
}
