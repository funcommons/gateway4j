import { http, envelope } from './http'
import type { ChainOverriddenItem } from './routes'

/**
 * S11b：调试台影子回放 API 封装（契约 docs/ui-v2/实施契约.md §4 S11 行 S11b；
 * 后端 = V2DebugController POST /v1/v2/debug/replay + DebugReplayService，baa8bc7）。
 *
 * route_id 恒传（@RequestParam Long 必填）：未选路由传空串 —— Spring 对空串
 * 转 null Long → 稳定走 validateRoute(null) → 业务信封 10601（ROUTE_NOT_FOUND），
 * 而参数缺失会拿到非信封 400，页面无法按业务码分支文案。
 */
export function debugReplay(routeId: string | null, payload: DebugReplayPayload) {
  return envelope<DebugReplayResult>(
    http.post('/v1/v2/debug/replay', payload, { params: { route_id: routeId ?? '' } })
  )
}

/**
 * S13-U6：「试一试」只预测（契约 §11 S13-B4/U6）。
 * POST /v1/monitor/route-simulate（MonitorController）——返回【裸 Map 无信封】；
 * envelope() 对无信封载荷原样透传（normalize 层形状门禁不碰该形状），后端若以
 * 业务信封回错也照常抛 BusinessError。只读接口：不发生任何真实流量。
 */
export function routeSimulate(payload: RouteSimulatePayload) {
  return envelope<RouteSimulateResult>(http.post('/v1/monitor/route-simulate', payload))
}

/** 回放请求体五分量（与后端 V2DebugReplayRequest record 一一同形） */
export interface DebugReplayPayload {
  path: string
  method: string
  /** 键 trim 后非空才收；值允许空串 */
  headers: Record<string, string>
  query: Record<string, string>
  /** 空（trim 后空白）→ null；后端按无请求体处理 */
  body: string | null
}

/**
 * S13-U6：只预测请求体（MonitorController.RouteSimulateRequest 同形；全字段可选，
 * 前端恒给 path/method/headers/query；remote_address / candidate 缺省不带）。
 */
export interface RouteSimulatePayload {
  path: string
  method: string
  headers: Record<string, string>
  query: Record<string, string>
  /** 驱动 RemoteAddr 谓词与 DISPATCH REMOTE_ADDR 条件（可选项，空则不传） */
  remote_address?: string
  /** 未保存草稿候选（新建页「试一试」带入；按引擎 order 与库存路由同列参与仲裁） */
  candidate?: RouteCandidate
}

/** 候选草稿（RouteSimulateService.Candidate 同形；route_id 给值 = 以库存路由为壳改草稿） */
export interface RouteCandidate {
  route_id?: string
  route_name?: string
  route_type?: string
  path?: string
  predicates?: string[]
  filters?: string[]
  order?: number
  parent_route_id?: string
  upstream_url?: string
}

/**
 * simulate 段（S13-B4 重写后的 RouteSimulateService.simulate 返回形状）。
 * replay 的 simulate 段 = 四参兼容入口委托六参实现 → 与直连 simulate 【同形状】
 * （S13-U6 两模式共用渲染的结构依据）；老字段全保留，新字段全可选（老快照/老
 * fixture 缺省时不渲染对应区块）。
 */
export interface DebugSimulate {
  matched: boolean
  route: {
    id: string | null
    route_name: string
    route_type: string
    path?: string | null
    upstream_url?: string | null
    /** 候选草稿赢时为 true（UI 给「候选」徽标） */
    candidate?: boolean
    parent_route_id?: string | null
  } | null
  evaluated: SimulateEvaluatedRoute[]
  /** 仅 DISPATCH 命中时下发（条件求值 trace + resolved_target） */
  dispatch?: {
    conditions?: Array<Record<string, unknown>>
    weight_candidates?: Array<Record<string, unknown>>
    /** 命中的后置路由摘要（routeSummary 形状）；无可用目标 → null */
    resolved_target?: SimulateRouteSummary | null
  }
  /** S23-U3（契约 §16.6）：单链有序列表，顺序 = 执行外→内（共享段未被覆盖的在前、路由段在后，后端已排好）；前端原序直用，不拼桶不重排 */
  plugins: SimulatePluginItem[]
  /**
   * S24-U3（契约 §16.7 线上契约表）：被本路由同名路由段位置覆盖掉的共享段位置（同
   * plugin-chain 的 overridden 形状）。旧后端不下发 → undefined（视图层按空处理不渲染）。
   */
  overridden?: ChainOverriddenItem[]
  /** 仅 BACKEND 命中且已注册时下发；DISPATCH/未命中/未注册 → null */
  forward_preview?: SimulateForwardPreview | null
  /** 顶层冗余：与 forward_preview.skipped_filters 同值（后端双写） */
  skipped_filters?: string[]
  request: { path: string; method: string; remote_address?: string | null }
}

/** 直连 simulate 的返回 = 同一形状（裸 Map） */
export type RouteSimulateResult = DebugSimulate

/**
 * S23-U2（契约 §16.6 线上契约表）：模拟 / 调试链路项。
 * 相位字段（S23 起删除）不复存在；stages = 目录阶段数组（["PRE"] / ["POST"] / ["PRE","POST"]），
 * 自定义 JAR / Groovy / GROUP 与旧后端缺省 → 空 / undefined（前端不渲染徽章）。
 * S24-U3（契约 §16.7）：plugins 仍为单列表 —— 共享段项（未被覆盖）带 binding_id /
 * binding_config / effective_config，路由段项另有 bound_route_id / bound_route_name（前端判段
 * 只看是否带 bound_route_id）；段归属 = 后端顺序（共享段在前、路由段在后）。
 */
export interface SimulatePluginItem {
  /** 共享段位置 = 定义行主键（Long→String 契约）；路由绑定项无 id */
  id?: string | null
  plugin_id?: string | null
  plugin_name?: string | null
  plugin_type?: string | null
  stages?: string[]
  /** 底层插件行状态（仅路由绑定项下发；停用项前端按原样展示，模拟链路不含停用行） */
  plugin_status?: string
  sort_order?: number | string
  /** S24-U3：位置行 id（共享段项 / 路由段项都带；旧后端缺省 → undefined） */
  binding_id?: string
  binding_config?: string
  /** S24-U3：生效配置 = 定义配置 ‖ 位置覆盖配置（浅合并）；旧后端缺省 → undefined */
  effective_config?: string
  /** S24-U3：路由段项专用（有值 = 路由段位置；共享段项无此键） */
  bound_route_id?: string
  bound_route_name?: string
}

/** 路由摘要（route.route / dispatch.resolved_target 同形） */
export interface SimulateRouteSummary {
  id: string | null
  route_name: string
  route_type: string
  path?: string | null
  upstream_url?: string | null
  candidate?: boolean
  parent_route_id?: string | null
}

/** evaluated[] 单行：一条参与仲裁的路由的真值（引擎顺序） */
export interface SimulateEvaluatedRoute {
  route_id: string | null
  route_name: string
  route_type: string
  /** 候选草稿行（无 id 时行 testid 落 candidate） */
  candidate?: boolean
  /** 与 DynamicRouteLocator.toScgRoute 同口径的准入结论；false 时必带 note */
  registered?: boolean
  note?: string
  matched: boolean
  path_matched?: boolean
  /** 逐谓词真值（首项 Path= 谓词 + 路由级 SCG 定义串） */
  predicates?: SimulatePredicateTruth[]
  filters?: string[]
  reason?: string
}

/** 单条谓词真值：definition 串 + 求值结论；INVALID 必带人话 note */
export interface SimulatePredicateTruth {
  definition: string
  matched: boolean
  /** OK | INVALID（老快照可能缺省 → 按 OK 处理，matched 已是真值） */
  status?: string
  note?: string
}

/** 转发预览（真实过滤器链在模拟 exchange 上执行后的落点镜像） */
export interface SimulateForwardPreview {
  /** 无终止过滤器 = 合成转发地址；有终止 = null（看 terminated_by） */
  target_url?: string | null
  /** 链终止过滤器定义串（RedirectTo / Deny） */
  terminated_by?: string
  /** 过滤器链执行异常的人话说明 */
  note?: string
  /** 模拟响应状态（SetStatus / RedirectTo 写入） */
  status?: number
  /** 3xx Location */
  location?: string
  applied_filters?: string[]
  skipped_filters?: string[]
}

/** replay 成功 data 五键（snake_case）。无截断标记字段：body >64KB 截为 65536 字符前缀 */
export interface DebugReplayResult {
  simulate: DebugSimulate
  /** 上游真实状态码（4xx/5xx 不抛，原样回传） */
  status: number
  /** 回放墙钟毫秒 */
  latency_ms: number
  headers: Record<string, string>
  body: string | null
}
