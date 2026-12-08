import { http, envelope } from './http'

export interface Page<T> {
  records: T[]
  total: number
  size: number
  current: number
  pages: number
}

export interface PluginItem {
  id: string
  plugin_name: string
  plugin_id: string
  plugin_type: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
  /**
   * S23-U2（契约 §16.6）：行模型去相位，gw_plugin 行不再有相位字段；阶段看 BuiltinTypeMeta.stages
   * S24-U1（契约 §16.7）：行 = 定义，scope/sort_order 两列已随位置模型删除（B2a 后端不再下发），
   * 位置由派生字段 in_shared_chain/route_count 表达。两键降级为可选 @deprecated 仅为 Chain.vue
   * （S24-U2 改造中）编译过渡 —— U2 换共享段端点后随引用一并摘除。
   */
  /** @deprecated S24-U1：scope 退场（位置模型），仅 Chain.vue 过渡引用 */
  scope?: 'GLOBAL' | 'ROUTE'
  status: 'ENABLED' | 'DISABLED'
  /** @deprecated S24-U1：行排序退场（顺序只属于位置），仅 Chain.vue 过渡引用 */
  sort_order?: number
  /** S24-U1（契约 §16.7）：该定义是否在共享段有位置（route_id IS NULL 的绑定行存在） */
  in_shared_chain?: boolean
  /** S24-U1（契约 §16.7）：路由段位置数（不含悬空绑定） */
  route_count?: number
  config: string
  remark?: string
}

export interface BuiltinTypeMeta {
  plugin_id: string
  plugin_name: string
  /** S23-U1：插件阶段数组（["PRE"] 前置 / ["POST"] 后置 / ["PRE","POST"] 前后）；运行态目录下发 */
  stages: Array<'PRE' | 'POST'>
  description: string
  config_schema: any
  category?: string
}

/**
 * S24-U1（契约 §16.7 共享段）：GET /v1/plugins/global-chain 的行形状。
 * route_id 恒 null（共享段位置即 route_id IS NULL 的绑定行）；plugin_id = gw_plugin 行主键；
 * effective_config = 定义配置 ‖ 位置覆盖配置（浅合并）。
 */
export interface SharedChainItem {
  binding_id: string
  route_id: null
  plugin_id: string
  plugin_name: string
  plugin_type: string
  plugin_status: 'ENABLED' | 'DISABLED'
  sort_order: number
  binding_config: string
  effective_config: string
  stages: string[]
}

/**
 * S24-U1（契约 §16.7 线上契约表）：作用域过滤退场，placement 位置过滤上位
 * （SHARED=在共享段 / ROUTE=有路由段位置 / NONE=未放置；缺省全部）。
 * scope 形参保留为 @deprecated 仅 Chain.vue 过渡引用（后端已忽略），U2 摘除后删除。
 */
export function listPlugins(params: { page: number; pageSize: number; keyword?: string; pluginType?: string; placement?: 'SHARED' | 'ROUTE' | 'NONE'; /** @deprecated S24-U1：后端忽略，仅 Chain.vue 过渡 */ scope?: string; status?: string }) {
  const { page, pageSize, keyword, pluginType, ...rest } = params
  return envelope<Page<PluginItem>>(http.get('/v1/plugins', {
    params: { page, page_size: pageSize, keyword, plugin_type: pluginType, ...rest }
  }))
}

// P4f C2：listGlobalPlugins 已随旧树 plugins/Global.vue 拆除（P4a 裁决「随拆旧废弃」）；
// sortGlobalPlugins 为 v2 插件链（Chain.vue）共享，保留。

/**
 * S23-U1（契约 §16.6 线上契约表）：单链化后排序不再带相位，body 仅 { plugin_ids }。
 * S24-U1（契约 §16.7）：Deprecated 别名 —— 后端按行主键找到共享段位置后重排（无位置 id 跳过）；
 * Chain.vue 过渡引用，U2 换 sortGlobalChain 后随导出一并拆除。
 */
export function sortGlobalPlugins(pluginIds: string[]) {
  return http.put('/v1/plugins/global/sort', { plugin_ids: pluginIds })
}

// ── S24-U1（契约 §16.7）：共享段（global-chain）五端点 ────────────────────────

/** 共享段列表（含 DISABLED 定义，sort 升序） */
export function listGlobalChain() {
  return envelope<{ chain: SharedChainItem[] }>(http.get('/v1/plugins/global-chain'))
}

/** 放置到共享段（已在该段 → 10402；定义不存在 → 10102）。返回新建的位置行（id 即 binding_id，两种形状都兼容） */
export function placeGlobal(pluginId: string, bindingConfig?: string) {
  const body: Record<string, unknown> = { plugin_id: pluginId }
  if (bindingConfig !== undefined) body.binding_config = bindingConfig
  return envelope<SharedChainItem & { id?: string }>(http.post('/v1/plugins/global-chain', body))
}

/** 更新共享段位置（位置覆盖配置 / 段内顺序；只动位置，不动定义） */
export function updateGlobalPlacement(bindingId: string, payload: { binding_config?: string; sort_order?: number }) {
  return envelope(http.put(`/v1/plugins/global-chain/${bindingId}`, payload))
}

/** 移出共享段（只删位置行，不动定义） */
export function removeGlobalPlacement(bindingId: string) {
  return envelope(http.delete(`/v1/plugins/global-chain/${bindingId}`))
}

/** 共享段排序（binding_ids 全量提交，升序即执行序） */
export function sortGlobalChain(bindingIds: string[]) {
  return envelope(http.put('/v1/plugins/global-chain/sort', { binding_ids: bindingIds }))
}

export function createPlugin(payload: Partial<PluginItem> & { group_member_ids?: string[]; script_content?: string } | FormData) {
  if (payload instanceof FormData) {
    return http.post('/v1/plugins', payload, { headers: { 'Content-Type': 'multipart/form-data' } })
  }
  return http.post('/v1/plugins', payload)
}
export function getPlugin(id: string) {
  return envelope<PluginItem>(http.get(`/v1/plugins/${id}`))
}
export function updatePlugin(id: string, payload: Partial<PluginItem> | FormData) {
  if (payload instanceof FormData) {
    return http.patch(`/v1/plugins/${id}`, payload, { headers: { 'Content-Type': 'multipart/form-data' } })
  }
  return http.patch(`/v1/plugins/${id}`, payload)
}
export function deletePlugin(id: string) {
  return http.delete(`/v1/plugins/${id}`)
}
export function enablePlugin(id: string) {
  return http.post(`/v1/plugins/${id}/enable`)
}
export function disablePlugin(id: string) {
  return http.post(`/v1/plugins/${id}/disable`)
}

export function listBuiltinTypes() {
  return envelope<BuiltinTypeMeta[]>(http.get('/v1/plugins/builtin-types'))
}
export function getBuiltinSchema(pluginId: string) {
  return envelope<BuiltinTypeMeta>(http.get(`/v1/plugins/builtin-types/${pluginId}/schema`))
}
export function validateConfig(pluginId: string, config: string) {
  return envelope<{ is_valid: boolean; error_message?: string }>(http.post('/v1/plugins/validate-config', { plugin_id: pluginId, config }))
}

export function validateGroovy(scriptContent: string) {
  return envelope<{ is_valid: boolean; error_message?: string }>(http.post('/v1/plugins/validate-groovy', { script_content: scriptContent }))
}

export interface PluginRuntimeStatusItem {
  plugin_id: string
  phase: string
  registered: boolean
  updated_at: number
  /** P1-2: 自装载以来的执行计数；引擎未上报时缺省（前端需兼容不显示） */
  stats?: {
    executed: number
    skipped: number
    error: number
  }
}

export interface PluginRuntimeStatusResponse {
  /** false = 状态未知（engine 未写入 / Redis 失败 / TTL 过期），前端需静默降级不显示接线徽标 */
  available: boolean
  items: PluginRuntimeStatusItem[]
}

/** 数据面插件接线状态（engine 每次 reload 后写入 Redis，TTL 10 分钟）。 */
export function getRuntimeStatus() {
  return envelope<PluginRuntimeStatusResponse>(http.get('/v1/plugins/runtime-status'))
}
