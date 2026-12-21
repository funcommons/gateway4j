import { http, envelope } from './http'
import type { GatewaySyncInfo } from './misc'

export interface RouteNode {
  id: string
  route_name: string
  route_type: 'DISPATCH' | 'BACKEND'
  host?: string
  path?: string
  upstream_url?: string
  status: 'DRAFT' | 'PUBLISHED' | 'OFFLINE' | 'CHANGING'
  sort_order: number
  remark?: string
  tags?: string
  /** H7b 环境维度：路由归属环境（缺省/旧后端不下发 → 视为 default） */
  environment?: string
  /** S13-B1 起列表树每节点下发：SCG 谓词/过滤器定义串（按 sort_order；旧后端不下发 → undefined，页面按无处理） */
  predicates?: string[]
  filters?: string[]
  /** S13-U7：遮蔽诊断（S13-B3 起树节点下发；仅已发布 BACKEND 非空，其余空数组、键恒存在；旧后端 → undefined） */
  shadow_warnings?: ScgShadowWarning[]
  config_version: string
  created_at: number
  updated_at: number
  plugins: Array<{
    plugin_id: string
    plugin_name: string
    sort_order: number
    /**
     * S17-U1 D-6：底层插件行状态（'ENABLED' | 'DISABLED'）。详情页「请求链路」据此把
     * 已停用绑定的插件节点灰显 + 标注「已停用，不执行」（不排除）。
     * 【后端待补字段】RouteService.toTreeNode 现只下发 plugin_id/plugin_name/
     * sort_order；旧后端缺失 → undefined，前端按启用处理（不灰显），兼容存量部署。
     * S23-U2（契约 §16.6）：元素 = {plugin_id, plugin_name, status, sort_order}，
     * 无相位字段；绑定 sort_order 升序 = 执行的外→内序。
     */
    status?: string
    /**
     * S23-U4（契约 §16.6，S23-B6 起下发）：阶段内联（内置 → ["PRE"]/["POST"]/
     * ["PRE","POST"]，自定义 → []）。plugin_id 是插件行主键，拿它查 builtin-types
     * 目录（按类型 id 键入）永远 miss —— 阶段徽章只读本字段；旧后端缺失 → undefined
     * （运行时 ?? [] 兜底），徽章不渲染、不抛错。
     */
    stages?: string[]
  }>
  children: RouteNode[]
}

export interface RouteDetail {
  id: string
  route_name: string
  route_type: string
  host?: string
  path?: string
  upstream_url?: string
  status: string
  sort_order: number
  remark?: string
  tags?: string
  /** 路由归属环境（后端 Route 实体恒下发、缺省 default；旧 mock 不给 → undefined，页面按无处理） */
  environment?: string
  /** S13-B1 起详情下发：SCG 谓词/过滤器定义串（按 sort_order；旧后端不下发 → undefined，U7 详情页用） */
  predicates?: string[]
  filters?: string[]
  /** S13-U7：SCG RouteDefinition.metadata（gw_route.metadata JSONB → JSON 文本，缺省 "{}"；旧后端不下发 → undefined） */
  metadata?: string
  /** S13-U7：遮蔽诊断（S13-B3 起详情下发；仅已发布 BACKEND 非空，其余空数组、键恒存在；旧后端 → undefined） */
  shadow_warnings?: ScgShadowWarning[]
  config_version: string
  parent_route_id?: string
  created_at?: string
  updated_at?: string
}

export interface RouteConditionDto {
  id?: string
  condition_type: 'HEADER' | 'PATH' | 'QUERY' | 'BODY' | 'GROOVY'
  operator: 'EQ' | 'NE' | 'CONTAINS' | 'REGEX' | 'EXISTS' | 'GT' | 'LT'
  condition_key?: string
  condition_value?: string
  target_route_id?: string
  priority?: number
}

export interface BindingDto {
  binding_id?: string
  plugin_id: string
  binding_config?: string
  /**
   * S24-U3（契约 §16.7，B2b 起必下发）：生效配置 = 定义配置 ‖ 位置覆盖配置（JSON 对象浅合并，
   * 位置同名键覆盖）。S24-U3 起类型必填（后端 listBindings 稳定返回）；路由表单绑定弹窗
   * 只读展示它（ref-binding-effective），旧后端缺失时视图层按 '—' 处理，不造数。
   */
  effective_config: string
  sort_order?: number
}

/** S7-5：keyword 服务端搜索（route_name/path 平铺命中列表，见 RouteServiceKeywordSearchTest 契约）；
 * as-is 透传勿改名；无任何参数仍走零参分支（既有行为不变）。 */
export function listRoutes(params?: { tag?: string; environment?: string; keyword?: string }) {
  if (params?.tag || params?.environment || params?.keyword) {
    return envelope<RouteNode[]>(http.get('/v1/routes', { params }))
  }
  return envelope<RouteNode[]>(http.get('/v1/routes'))
}

export function getRoute(id: string) {
  return envelope<RouteDetail>(http.get(`/v1/routes/${id}`))
}

export function createRoute(payload: {
  route_name: string
  route_type: string
  host?: string
  path?: string
  upstream_url?: string
  parent_route_id?: string
  sort_order?: number
  remark?: string
  tags?: string
  /** H7b：归属环境（^[a-z0-9_-]{1,20}$），缺省 default；环境功能降级时不传 */
  environment?: string
  conditions?: RouteConditionDto[]
  plugin_ids?: string[]
  bindings?: Array<{ plugin_id: string; binding_config: string; sort_order?: number }>
  metadata?: Record<string, unknown>
}) {
  return envelope<RouteDetail>(http.post('/v1/routes', payload))
}

export function updateRoute(id: string, payload: Partial<{
  route_name: string
  host: string
  path: string
  upstream_url: string
  parent_route_id: string
  sort_order: number
  remark: string
  tags: string
  /**
   * H7b：PATCH 携带 environment 则迁移环境；缺省（不传）保持原环境。
   * 仅在用户显式改动环境时携带。
   */
  environment?: string
  conditions: RouteConditionDto[]
  plugin_ids: string[]
  bindings: Array<{ plugin_id: string; binding_config: string; sort_order?: number }>
  /**
   * S13-U7：SCG 定义串三键（S13-B1 起 PATCH 支持；null/缺省 = 不改，给值 = 整体替换）。
   * - predicates：不含 Path=（Path= 是 path 字段的唯一真相源；行内出现 Path= 且与 path
   *   字段不一致 → 后端 10100）；DISPATCH 携带 Path= 被 10100 护栏硬拒（前端原样显示）。
   * - metadata：JSON 对象（整体替换）；前端由 JSON 文本 parse，非法文本被编辑器前端拦截。
   * 仅在 SCG 区对应块被改动时携带（RouteEditForm 按 getRoute 回显基线判改动）。
   */
  predicates: string[]
  filters: string[]
  metadata: Record<string, unknown>
  /** 乐观锁：打开编辑器时的 config_version（Long→String 契约，传字符串数字）。不传则不做冲突校验 */
  expected_version: string
}>) {
  return envelope<RouteDetail>(http.patch(`/v1/routes/${id}`, payload))
}

/**
 * 命令端点（delete/publish/offline 等）统一过 envelope()：全站契约 = 一切异常 HTTP 200 +
 * ApiResponse 失败信封（success:false/code≠0）。裸 http 调用会把失败信封当成功 resolve
 * → 调用方假成功（成功 toast / 批量计成功）。过 envelope 后 code≠0 抛 BusinessError
 * （进调用方 catch → 错误呈现），成功裸实体 / 空体原样透传（信封幂等：双层包裹无害）。
 */
export function deleteRoute(id: string) {
  return envelope(http.delete(`/v1/routes/${id}`))
}

/**
 * 发布路由。H7b：body 可选 { change_description }（UI 侧必填 1~200 字）；
 * 旧后端忽略 body —— 不传时保持无 body 调用（兼容）。
 */
export function publishRoute(id: string, changeDescription?: string) {
  if (changeDescription != null && changeDescription !== '') {
    return envelope(http.post(`/v1/routes/${id}/publish`, { change_description: changeDescription }))
  }
  return envelope(http.post(`/v1/routes/${id}/publish`))
}

export function offlineRoute(id: string) {
  return envelope(http.post(`/v1/routes/${id}/offline`))
}

/** 复制路由：返回新建的路由实体 */
export function duplicateRoute(id: string) {
  return envelope<RouteDetail>(http.post(`/v1/routes/${id}/duplicate`))
}

/** 批量操作结果：succeeded/failed 逐条回传，failed 带 reason */
export interface BulkResult {
  succeeded: Array<{ id: string }>
  failed: Array<{ id: string; reason: string }>
}

/** H7b：批量发布 body 可选 change_description（UI 侧必填） */
export function bulkPublishRoutes(ids: string[], changeDescription?: string) {
  const body = (changeDescription != null && changeDescription !== '')
    ? { ids, change_description: changeDescription }
    : { ids }
  return envelope<BulkResult>(http.post('/v1/routes/bulk-publish', body))
}

export function bulkOfflineRoutes(ids: string[]) {
  return envelope<BulkResult>(http.post('/v1/routes/bulk-offline', { ids }))
}

export function bulkDeleteRoutes(ids: string[]) {
  return envelope<BulkResult>(http.post('/v1/routes/bulk-delete', { ids }))
}

export function validateRoute(payload: { route_id?: string; conditions: RouteConditionDto[] }) {
  return envelope(http.post('/v1/routes/validate', payload))
}

export function listRouteChildren(id: string) {
  return envelope<RouteNode[]>(http.get(`/v1/routes/${id}/children`))
}

export function sortRoutes(routeIds: string[]) {
  return envelope(http.put('/v1/routes/sort', { route_ids: routeIds }))
}

export function getCanvas(routeId: string) {
  return envelope<{ route_id: string; canvas_data: any }>(http.get(`/v1/routes/${routeId}/canvas`))
}
export function saveCanvas(routeId: string, canvasData: any) {
  return envelope(http.put(`/v1/routes/${routeId}/canvas`, { canvas_data: canvasData }))
}

/** 画布应用到路由树 — 请求体 */
export interface CanvasApplyPayload {
  nodes: any[]
  edges: any[]
  /** true=仅预览 diff 不落库 */
  dry_run: boolean
  /** 建议删除列表中用户勾选确认的 id；dry_run=false 时生效 */
  confirm_delete_ids?: string[]
  /** H7b：变更说明（可选；画布走 diff 流已天然留痕，仅在用户填写时携带） */
  change_description?: string
}

/** 画布 → 路由树 diff（dry_run=true 与正式应用共用同一返回结构） */
export interface CanvasApplyDiff {
  to_create: Array<{ label: string; path?: string; upstream_url?: string }>
  to_update: Array<{ id: string; changes: Record<string, unknown> }>
  to_delete: Array<{ id: string; name: string }>
  /** 条件变更条数 */
  conditions_changes?: number
}

/** dry_run=true 预览 diff / dry_run=false 正式应用，共用该接口 */
export function applyCanvas(routeId: string, payload: CanvasApplyPayload) {
  return envelope<CanvasApplyDiff>(http.post(`/v1/routes/${routeId}/canvas/apply`, payload))
}

export function addCondition(routeId: string, condition: RouteConditionDto) {
  return envelope(http.post(`/v1/routes/${routeId}/conditions`, condition))
}
export function updateCondition(routeId: string, condId: string, condition: RouteConditionDto) {
  return envelope(http.put(`/v1/routes/${routeId}/conditions/${condId}`, condition))
}
export function deleteCondition(routeId: string, condId: string) {
  return envelope(http.delete(`/v1/routes/${routeId}/conditions/${condId}`))
}

export function listBindings(routeId: string) {
  return envelope<BindingDto[]>(http.get(`/v1/routes/${routeId}/plugins`))
}

/**
 * S25-F2b：listBindings 实际返回行（S24 契约：{binding_id, route_id, plugin_id, plugin_name,
 * sort_order, binding_config, effective_config}；plugin_id = gw_plugin 行主键）。与 BindingDto
 * 的差异：binding_id 恒在、plugin_name 由定义行 join 下发、effective_config 旧后端可缺省。
 * 链页（Chain.vue）与本票拓扑侧栏（RoutePluginPanel）共用此形状。
 */
export interface BindingRow {
  binding_id: string
  route_id?: string
  plugin_id: string
  plugin_name?: string
  sort_order?: number | string
  binding_config?: string
  effective_config?: string
}
export function bindPlugin(routeId: string, payload: { plugin_id: string; binding_config: string }) {
  return envelope(http.post(`/v1/routes/${routeId}/plugins`, payload))
}
export function updateBinding(routeId: string, bindingId: string, payload: { binding_config: string; sort_order?: number }) {
  return envelope(http.put(`/v1/routes/${routeId}/plugins/${bindingId}`, payload))
}
export function unbindPlugin(routeId: string, bindingId: string) {
  return envelope(http.delete(`/v1/routes/${routeId}/plugins/${bindingId}`))
}
/** S23-U1（契约 §16.6 线上契约表）：单链化后绑定排序不再带相位，body 仅 { binding_ids } */
export function sortRoutePlugins(routeId: string, bindingIds: string[]) {
  return envelope(http.put(`/v1/routes/${routeId}/plugins/sort`, { binding_ids: bindingIds }))
}
/**
 * S23-U2（契约 §16.6 线上契约表）：GET /v1/routes/{id}/plugin-chain 的 data。
 * chain = 单条有序链（顺序 = 执行的外→内序）；旧 pre_chain / post_chain 双链形状移除。
 * S24-U3（契约 §16.7）：chain = 有效链（共享段未被覆盖的位置在前、路由段在后，各按 sort
 * 升序）；scope 在此只表示位置所在段（GLOBAL = 共享段 / ROUTE = 路由段），不再是行属性；
 * 项新增 binding_config / effective_config（该位置的位置覆盖配置与生效配置）；顶层新增
 * overridden = 被本路由同名路由段位置覆盖掉的共享段位置（不在 chain 里；S24-U4 起带
 * sort_order = 共享段位置序，前端据此把被覆盖位置渲染回共享段原位）。
 */
export interface PluginChainEntry {
  plugin_id: string
  plugin_name: string
  /** S24 起只表示位置所在段：GLOBAL = 共享段 / ROUTE = 路由段 */
  scope: string
  sort_order?: number
  binding_config?: string
  effective_config?: string
  /**
   * S23-U4（契约 §16.6，S23-B6 起下发）：阶段内联（内置 → ["PRE"]/["POST"]/
   * ["PRE","POST"]，自定义 → []）。plugin_id 是插件行主键，拿它查 builtin-types
   * 目录（按类型 id 键入）永远 miss —— 阶段徽章只读本字段；旧后端缺失 → undefined
   * （运行时 ?? [] 兜底），徽章不渲染、不抛错。
   */
  stages?: string[]
}

/** S24-U3（契约 §16.7）：plugin-chain / route-simulate 顶层的 overridden 项（被覆盖的共享段位置；
 * 契约不携带 binding_config / effective_config —— 缺口不造数） */
export interface ChainOverriddenItem {
  plugin_id: string
  plugin_name: string
  binding_id: string
  /** S24-U4（契约 §16.7）：共享段位置序——与共享段有效位置一起升序归并 = 原位渲染 */
  sort_order: number
}

export interface PluginChain {
  route_id: string
  route_name: string
  chain: PluginChainEntry[]
  /** 旧后端不下发 → undefined（视图层按空处理） */
  overridden?: ChainOverriddenItem[]
}

export function getPluginChain(routeId: string) {
  return envelope<PluginChain>(http.get(`/v1/routes/${routeId}/plugin-chain`))
}

export interface RoutePackage {
  version: string
  exported_at: number
  /** H7b：包来源环境（单环境名 | 'mixed'）；旧包无此字段（视为 default） */
  environment?: string
  routes: ExportNode[]
}

export interface ExportNode {
  route_name: string
  route_type: string
  path?: string
  upstream_url?: string
  sort_order: number
  remark?: string
  conditions: Array<{ condition_type: string; operator: string; condition_key?: string; condition_value?: string; target_route_key: string; priority: number }>
  plugins: Array<{ plugin_id: string; binding_config: string; sort_order: number }>
  children: ExportNode[]
}

/** H7b：export 支持按环境导出（包顶层 environment：单环境名 | 'mixed'） */
export function exportRoutes(routeIds?: string[], status?: string, environment?: string) {
  const params: Record<string, unknown> = {}
  if (routeIds) params.route_ids = routeIds
  if (status) params.status = status
  if (environment) params.environment = environment
  return envelope<RoutePackage>(http.get('/v1/routes/export', { params }))
}
export interface ImportReport {
  is_valid: boolean
  conflicts?: string[]
  /** S16-U3（后端 a66ee05）：命中【已发布】路由的名单（OVERWRITE 拒绝覆盖；键恒在，空数组=无） */
  published_conflicts?: string[]
  missing_plugins?: string[]
  missing_targets?: string[]
  cycle_warnings?: string[]
  /** H7b：本次预检/导入的目标环境（缺省 default） */
  environment?: string
  /** H7b：路由包来源环境（旧包 = default） */
  package_environment?: string
  /** 预检失败原因（D14：预检失败必须带可读原因） */
  reason?: string
}

export interface ImportResult {
  total: number
  created: number
  updated: number
  skipped: number
  errors: Array<{ route_name: string; message: string }>
}

export function validateImport(pkg: RoutePackage) {
  return envelope<ImportReport>(http.post('/v1/routes/import/validate', pkg))
}
/** H7b：body 可选 target_environment（缺省 default）；环境功能降级时不传 */
export function importRoutes(pkg: RoutePackage, strategy: 'SKIP' | 'OVERWRITE' | 'ERROR', targetEnvironment?: string) {
  const body = (targetEnvironment != null && targetEnvironment !== '')
    ? { data: pkg, strategy, target_environment: targetEnvironment }
    : { data: pkg, strategy }
  return envelope<ImportResult>(http.post('/v1/routes/import', body))
}

/** 导入前自动快照（可选能力：后端未实现时该接口 404，调用方需静默跳过） */
export interface SnapshotResult {
  snapshot_id?: string
  [key: string]: unknown
}

export function createImportSnapshot() {
  return envelope<SnapshotResult>(http.post('/v1/routes/import/snapshot', {}))
}

/* ══ S18-U1：快照回滚（POST /v1/routes/import/rollback，S18-B5 后端）════════════
 * 同一端点两种形态，共用 2/min/IP 限流额度（超额 → 10500「请求过于频繁，请 60 秒后重试」）：
 *  - rollbackPreview：body { snapshot_id, dry_run: true } → 只读预览，不写任何表；
 *  - rollbackImport：body { snapshot_id, confirm_snapshot_id }（confirm 必须等于快照 id，
 *    不等 → 10100「需确认快照 id」）→ 事务内硬删清空六表后按快照重建，不可撤销。
 * 两端点返回【裸对象】（无 ApiResponse 信封）——envelope() 对无信封载荷原样透传，
 * 与 createImportSnapshot 同款处理。快照不存在 → 10615（ErrorCode.SNAPSHOT_NOT_FOUND，S20-B1 起不再借 10601）。
 * 数字字段多为字符串（framework4j Long→String 契约），展示层一律 Number() 归一。
 */

/** 回滚预览响应（裸对象；全部字段可选以防旧后端 404 / 形状漂移） */
export interface RollbackPreview {
  snapshot?: {
    snapshot_id?: string | number
    route_count?: number | string
    created_at?: string | number | null
  }
  current_counts?: Partial<Record<'routes' | 'conditions' | 'bindings' | 'canvases' | 'scg_definitions', number | string>>
  will_delete?: Partial<Record<'routes' | 'conditions' | 'bindings' | 'canvases' | 'scg_definitions', number | string>>
  will_restore?: { routes?: number | string }
  diff?: {
    to_add_count?: number | string
    to_add?: string[]
    unchanged_count?: number | string
    unchanged?: string[]
    to_delete_count?: number | string
    to_delete?: string[]
  }
}

/** S18-U1：回滚 dry-run 预览（只读；消耗与真回滚共用的 2/min/IP 额度） */
export function rollbackPreview(snapshotId: string) {
  return envelope<RollbackPreview>(http.post('/v1/routes/import/rollback', { snapshot_id: snapshotId, dry_run: true }))
}

/** S18-U1：真回滚（硬删清空后按快照重建，不可撤销；confirm_snapshot_id 必须等于快照 id） */
export function rollbackImport(snapshotId: string) {
  return envelope<RollbackPreview>(http.post('/v1/routes/import/rollback', { snapshot_id: snapshotId, confirm_snapshot_id: String(snapshotId) }))
}

/** S5a：路由版本行（gw_route_version；接口按 config_version 倒序返回） */
export interface RouteVersionDto {
  id?: string
  route_id: string
  /** 字符串数字（Long→String 契约） */
  config_version: string
  /** 兼容别名（部分后端返回 version 字段） */
  version?: string | number
  /** 'CREATE' | 'PUBLISH' | 'OFFLINE' | 'ROLLBACK'（其它值页面原样展示） */
  change_type: string
  /** 发布时路由全量快照（含 conditions，灰度只读卡数据源） */
  snapshot_data?: Record<string, unknown> | null
  change_description?: string | null
  actor?: string
  /** epoch ms 或 ISO 字符串 */
  created_at?: number | string | null
  /** epoch ms */
  published_at?: number | null
}

/** S5a：版本 diff 行（from===to 视为未变更） */
export interface RouteVersionDiffRow {
  field: string
  from: string
  to: string
}

/** 版本时间线：某路由全部版本（倒序） */
export function getRouteVersions(id: string) {
  return envelope<RouteVersionDto[]>(http.get(`/v1/routes/${id}/versions`))
}

/** 别名：列出路由历史版本 */
export const listRouteVersions = getRouteVersions

/** 回滚路由到指定历史版本 */
export function rollbackRoute(id: string, version: string | number) {
  return envelope<RouteDetail>(
    http.post(`/v1/routes/${id}/versions/${encodeURIComponent(String(version))}/rollback`)
  )
}

/** 相邻版本快照 diff（from/to = config_version） */
export function getRouteVersionDiff(id: string, from: string, to: string) {
  return envelope<RouteVersionDiffRow[]>(
    http.get(`/v1/routes/${id}/versions/diff`, { params: { from, to } })
  )
}

// ===== OPT-6: per-route 同步状态（详情页角标的数据源）=====

/**
 * GET /v1/routes/{id}/sync-status 的响应。in_sync 是【全局口径】
 * （网关已加载到与 DB 一致的版本）。available=false（引擎未上报 / TTL 过期）时
 * gateway 为 null（契约：形状同 @/api/misc SyncStatusResponse）。
 */
export interface RouteSyncStatus {
  route_id: string
  /** 字符串数字（Long→String 契约） */
  route_config_version: string
  /** false = 引擎状态未知（未上报 / Redis 失败 / TTL 过期），此时 gateway 为 null */
  available: boolean
  /** 形状同 @/api/misc GatewaySyncInfo；available=false 时为 null */
  gateway: GatewaySyncInfo | null
  db_version: number
  /** true = 网关已加载到与 DB 一致的版本（发布生效） */
  in_sync: boolean
}

/**
 * per-route 同步状态：详情页【挂载时 + dtl-refresh 手动刷新时各查一次】的一次性快照用。
 * Publish/List 页的轮询（usePublishSync）是另一套；详情页不做轮询。
 */
export function getRouteSyncStatus(id: string) {
  return envelope<RouteSyncStatus>(http.get(`/v1/routes/${id}/sync-status`))
}

/* ══ S12-7c：批量建路由（SCG RouteDefinition 1:1，POST /v1/routes/batch）══════════
 * 后端 S12-7b（RouteController.BatchCreateRequest/BatchCreateResult + RouteBatchService）。
 * 请求体 routes[] 每项 = 一条 SCG 路由定义：
 *   { name, uri, predicates[], filters[], order, metadata, environment, remark, tags }
 * （键名与后端 @JsonProperty 逐字一致；旧 K8s 形态 /v1/routes/ingress 已随 S12-7b 删除。）
 * 响应 data.created[]：route_id（Long→String 契约）/ route_name / uri / path
 * （抽取出的 Path= 谓词值，无 Path 时 null）/ predicates_count / filters_count。
 * 错误：10100 结构校验 / 10609 同环境重名（整单拒收）/ 10605 落库失败。
 * 创建后路由 status=DRAFT，需另行发布（UI 侧成功引导跳路由列表发布）。
 */

/** 批量建路由请求体里的单条路由（与视图层 ScgBatchRoutePayload 同形；键名逐字对齐后端） */
export interface ScgBatchRouteDto {
  name: string
  uri: string
  predicates: string[]
  filters: string[]
  order: number
  metadata: Record<string, unknown>
  environment: string
  remark: string
  tags: string
}

/** 响应 data.created[] 元素 */
export interface ScgCreatedRoute {
  route_id?: string
  route_name?: string
  uri?: string
  /** 抽取出的 Path= 谓词值；无 Path= 谓词的路由为 null */
  path?: string | null
  predicates_count?: number
  filters_count?: number
}

/** 响应 data */
export interface ScgBatchCreateResult {
  created: ScgCreatedRoute[]
}

/** S12-7c：批量建路由（纯 SCG 路由列表编辑器单页提交） */
export function createRoutesBatch(payload: { routes: ScgBatchRouteDto[] }) {
  return envelope<ScgBatchCreateResult>(http.post('/v1/routes/batch', payload))
}

/* ══ S13-U4：SCG 诊断（类型化行的目录与即时校验数据面）══════════════════════
 * GET /v1/routes/scg-capabilities：引擎支持类名单（supported=true 可进类型下拉）；
 *   supported=false 带 reason + 可选 alternative（指向熔断/限流/缓存等本仓插件）；
 *   Path 特例 supported=true + note「落在路由的 path 字段」。degraded=true = 名单不完整。
 * POST /v1/routes/scg-validate：入 {predicates:[], filters:[]}，出逐条
 *   {kind, definition, name, status: OK|INVALID|UNKNOWN|UNSUPPORTED, message?, suggestion?, alternative?}，
 *   顺序同入参逐条对应；>100 条 → 10100（前端防抖层先行拦截，见 useScgValidate）。
 */

/** scg-capabilities 单条：一个工厂名与其支持状态 */
export interface ScgCapabilityEntry {
  name: string
  supported: boolean
  /** supported=false 时的中文原因 */
  reason?: string
  /** 本仓替代插件指引（熔断插件（circuit-breaker） 等） */
  alternative?: string
  /** 特例说明（Path= 落 path 字段） */
  note?: string
}

/** GET /v1/routes/scg-capabilities 的 data */
export interface ScgCapabilities {
  /** true = 名单可能不完整（引擎能力降级），前端按「校验不可用」处理 */
  degraded: boolean
  predicates: ScgCapabilityEntry[]
  filters: ScgCapabilityEntry[]
}

/** scg-validate 单条结果（status 小写化由视图层处理） */
export interface ScgValidateResult {
  kind: 'predicate' | 'filter'
  definition: string
  name: string
  status: 'OK' | 'INVALID' | 'UNKNOWN' | 'UNSUPPORTED'
  message?: string | null
  /** 最近支持名（编辑距离 ≤2），视图层给「改为建议名」按钮 */
  suggestion?: string | null
  /** 本仓替代插件指引（UNSUPPORTED 时） */
  alternative?: string | null
}

/** POST /v1/routes/scg-validate 的 data */
export interface ScgValidateResponse {
  degraded: boolean
  results: ScgValidateResult[]
}

/** S13-U4：引擎 SCG 能力清单（父层取一次下发，类型化行组件不发请求取目录） */
export function getScgCapabilities() {
  return envelope<ScgCapabilities>(http.get('/v1/routes/scg-capabilities'))
}

/** S13-U4：SCG 定义串逐条无副作用校验（只读；不落库、不影响网关） */
export function scgValidate(payload: { predicates: string[]; filters: string[] }) {
  return envelope<ScgValidateResponse>(http.post('/v1/routes/scg-validate', payload))
}

/* ══ S13-U5：遮蔽检查（新建页实时提示数据面，POST /v1/routes/scg-shadow-check）════
 * 入 {route_id?, path?, route_type?, order?, environment?, parent_route_id?}；
 * 出 { warnings:[{route_id, route_name, path, route_type, level:'certain'|'possible', message}] }
 * （message 为中文人话原文；祖先分发路由不算遮蔽；草稿可查）。
 * 只读接口：只提示不阻止提交（界面 ≠ 仲裁，引擎语义零改动）。
 */

/** scg-shadow-check 单条告警 */
export interface ScgShadowWarning {
  route_id?: string
  route_name?: string
  path?: string | null
  route_type?: string
  /** certain = 对方在前 ∧ path 相同或超集 ∧ 对方无谓词；possible = 其余重叠 */
  level: 'certain' | 'possible'
  /** 中文人话 message（后端原文，界面原样展示） */
  message: string
}

/** POST /v1/routes/scg-shadow-check 的 data */
export interface ScgShadowCheckResponse {
  warnings: ScgShadowWarning[]
}

/** S13-U5：遮蔽检查（只读；新建页按 (path, order, environment) 签名防抖调用） */
export function scgShadowCheck(payload: {
  route_id?: string
  path?: string
  route_type?: string
  order?: number
  environment?: string
  parent_route_id?: string
}) {
  return envelope<ScgShadowCheckResponse>(http.post('/v1/routes/scg-shadow-check', payload))
}

// ===== S15-U3：按需探测上游（发布前检查「上游可达性」行，读语义 POST）=====
// 后端同步探测 upstream_url（HEAD→GET 兜底、5s+5s 上限），不写 Redis、不影响定时探测快照。
/** 探测结果（framework4j Long→String：latency_ms / checked_at 是字符串、status_code 是数字 ——
 *  展示层用 Number() 转；envelope 的 normalizeNumericFields 只归一监控指标键，不含这两个） */
export interface UpstreamProbeResult {
  url: string
  reachable: boolean
  status_code: number | null
  latency_ms: number | string
  method: 'HEAD' | 'GET'
  checked_at: string | number
  error: string | null
}

export function probeRouteUpstream(id: string) {
  return envelope<UpstreamProbeResult>(http.post(`/v1/routes/${id}/upstream-probe`))
}

/** 发布前草稿与线上已发布版本的差异项 */
export interface RoutePublishDiffField {
  field: string
  before?: unknown
  after?: unknown
  from?: string | null
  to?: string | null
}

export interface RoutePublishDiff {
  route_id: string
  route_name?: string
  has_changes?: boolean
  is_first_publish?: boolean
  published_version?: string | null
  draft_version?: string | null
  changes?: RoutePublishDiffField[]
  fields?: RoutePublishDiffField[]
  summary?: string | null
}

/** 查询草稿与当前已发布版本的字段差异 */
export function getRoutePublishDiff(id: string) {
  return envelope<RoutePublishDiff>(http.get(`/v1/routes/${id}/publish-diff`))
}

/** 拓扑全局诊断条目 */
export interface TopologyDiagnosticItem {
  id?: string
  code?: string
  severity: 'ERROR' | 'WARN' | 'INFO' | string
  route_id?: string | null
  route_name?: string | null
  message: string
  suggestion?: string | null
}

export interface TopologyDiagnosticsResponse {
  healthy?: boolean
  error_count?: number
  warn_count?: number
  issues: TopologyDiagnosticItem[]
}

/** 获取拓扑全局诊断报告（空节点、环路、遮蔽、不可达上游等） */
export function getTopologyDiagnostics() {
  return envelope<TopologyDiagnosticsResponse>(http.get('/v1/routes/diagnostics'))
}
