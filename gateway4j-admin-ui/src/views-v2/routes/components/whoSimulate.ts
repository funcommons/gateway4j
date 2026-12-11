// S27-F3a：「谁会接这个 URL」纯函数——把 routeSimulate 返回归纳成「命中谁 / 经分发 /
// 无目标 / 未命中」（语义自 List.vue summarizeWho 随迁，仅 winnerRouteId → routeId 改名）。
import type { RouteSimulateResult } from '@/api/debug'

/** 方法下拉（与列表页 List.vue WHO_METHODS 同集合同序） */
export const WHO_METHODS = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'HEAD', 'OPTIONS'] as const

/** 归纳结果（whoResolved 事件载荷 = routeId / viaDispatch / noTarget 三字段子集） */
export interface WhoOutcome {
  matched: boolean
  method: string
  path: string
  /** 赢家名（BACKEND）或解析目标名（DISPATCH 无目标时 = 分发路由自身名） */
  primary: string
  /** 经分发路由（DISPATCH 赢家且解析到目标时 = 分发路由名） */
  viaName: string | null
  /** DISPATCH 赢家未解析到后置路由 → 显式文案 */
  noTarget: boolean
  /** 命中节点 id（赢家；无 id 场景 null，页面不高亮） */
  routeId: string | null
  /** 调试台深链（U6 只预测模式，原样入参） */
  debugTo: { path: string; query: Record<string, string> }
}

/** whoResolved 事件载荷（接线票：页面据此高亮赢家节点并移入视野；routeId=null = 摘除高亮） */
export interface WhoResolvedPayload {
  routeId: string | null
  viaDispatch: boolean
  noTarget: boolean
}

/** 归纳单次只预测结果（List.vue V 实播修复②：DISPATCH 无目标也点名分发路由自身，绝不渲染空白名） */
export function summarizeWho(path: string, method: string, res: RouteSimulateResult): WhoOutcome {
  const base = {
    method,
    path,
    viaName: null as string | null,
    noTarget: false,
    routeId: null as string | null,
    debugTo: { path: '/v2/debug', query: { mode: 'sim', path, method } }
  }
  const route = res?.route
  if (!res?.matched || !route) return { ...base, matched: false, primary: '' }
  const target = res.dispatch?.resolved_target ?? null
  if (route.route_type === 'DISPATCH') {
    return {
      ...base,
      matched: true,
      primary: target?.route_name ?? route.route_name,
      viaName: target ? route.route_name : null,
      noTarget: !target,
      routeId: route.id ?? null
    }
  }
  return { ...base, matched: true, primary: route.route_name, routeId: route.id ?? null }
}
