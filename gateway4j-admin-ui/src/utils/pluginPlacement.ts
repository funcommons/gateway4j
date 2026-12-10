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

/**
 * S25-F2a：位置覆盖配置（binding_config）校验，自 Chain.vue 抽出为共用纯函数
 * （PlacementConfigDialog 与页级保存守卫共用；语义随迁一字不改）。
 * 空文本 = {}（全用定义配置）；其余必须 JSON.parse 出普通对象（数组 / 标量 / null 不行）。
 * ok=true 时 value 为 trim 后原文（空文本归一 '{}'）。
 */
export function parsePlacementConfig(text: string): { ok: true; value: string } | { ok: false } {
  const trimmed = text.trim()
  if (trimmed === '') return { ok: true, value: '{}' }
  try {
    const parsed = JSON.parse(trimmed)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { ok: false }
    return { ok: true, value: trimmed }
  } catch {
    return { ok: false }
  }
}
