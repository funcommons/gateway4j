/**
 * S13-U7-D：审计 action / actor 人话化映射（详情页「操作记录」与总览「实时事件」共用）。
 *
 * 数据面依据（2026-11-27 grep 后端 @Auditable 实证，41 个）：
 *   - RouteController（23）：CREATE_ROUTE / CREATE_ROUTES_BATCH / UPDATE_ROUTE / DELETE_ROUTE /
 *     PUBLISH_ROUTE / OFFLINE_ROUTE / DUPLICATE_ROUTE / BULK_PUBLISH_ROUTES /
 *     BULK_OFFLINE_ROUTES / BULK_DELETE_ROUTES / IMPORT_ROUTES / CREATE_IMPORT_SNAPSHOT /
 *     ROLLBACK_IMPORT_SNAPSHOT / SAVE_CANVAS / APPLY_CANVAS / ADD_CONDITION /
 *     UPDATE_CONDITION / DELETE_CONDITION / SORT_ROUTES / BIND_PLUGIN / UPDATE_BINDING /
 *     UNBIND_PLUGIN / SORT_ROUTE_PLUGINS
 *   - PluginController（7）：CREATE_PLUGIN / UPDATE_PLUGIN / DELETE_PLUGIN / ENABLE_PLUGIN /
 *     DISABLE_PLUGIN / SORT_GLOBAL_PLUGINS / UPLOAD_JAR
 *   - ConfigController（1）：UPDATE_CONFIG
 *   - UserController（4）：CREATE_USER / UPDATE_USER / DELETE_USER / RESET_PASSWORD
 *   - RbacController（5）：CREATE_ROLE / UPDATE_ROLE / DELETE_ROLE /
 *     ASSIGN_ROLE_PERMISSIONS / ASSIGN_ROLE_USERS
 *   - V2DebugController（1）：debug_replay（唯一小写 action）
 * 票面点名的 LOGIN / LOGOUT / UPDATE_GLOBAL_PLUGIN / UPDATE_SETTING 当前仓库无 @Auditable
 * 产生点（AuthController 零审计注解；全局插件经 UPDATE_PLUGIN 落审计）——仍收录为存量
 * 兜底（DB 旧行 / 未来新增不裸奔）。
 *
 * 约定（契约 §11 S13-U7 行 D）：
 *   - 映射值 = 中文短语（数据模块形态，同 scgCatalog.ts 先例——UI 组件层仍走 t()，本表
 *     是「后端字典 → 人话」的翻译数据，不进 i18n 双语树）。
 *   - auditActionLabel：未知 action / 空 → 回落原文（原文绝不丢；调用方把原始 action
 *     保留在 title 属性，悬停可见原文）。
 *   - auditActorLabel：'anonymous'（OperatorResolver.ANONYMOUS，无登录态的开放 API /
 *     系统内部调用归因）→ 「系统 / 未登录」；其余（真实用户名）原文直出。
 */

/** action → 中文短语（键 = 后端字面量，大小写敏感；小写 debug_replay 单列） */
export const AUDIT_ACTION_LABELS: Readonly<Record<string, string>> = {
  // 路由域（RouteController）
  CREATE_ROUTE: '创建路由',
  CREATE_ROUTES_BATCH: '批量创建路由',
  UPDATE_ROUTE: '更新路由',
  DELETE_ROUTE: '删除路由',
  PUBLISH_ROUTE: '发布路由',
  OFFLINE_ROUTE: '下线路由',
  DUPLICATE_ROUTE: '复制路由',
  BULK_PUBLISH_ROUTES: '批量发布路由',
  BULK_OFFLINE_ROUTES: '批量下线路由',
  BULK_DELETE_ROUTES: '批量删除路由',
  IMPORT_ROUTES: '导入路由',
  CREATE_IMPORT_SNAPSHOT: '创建导入快照',
  ROLLBACK_IMPORT_SNAPSHOT: '回滚导入快照',
  SAVE_CANVAS: '保存画布',
  APPLY_CANVAS: '应用画布',
  ADD_CONDITION: '新增分发条件',
  UPDATE_CONDITION: '更新分发条件',
  DELETE_CONDITION: '删除分发条件',
  SORT_ROUTES: '路由排序',
  BIND_PLUGIN: '绑定插件',
  UPDATE_BINDING: '更新插件绑定',
  UNBIND_PLUGIN: '解绑插件',
  SORT_ROUTE_PLUGINS: '路由插件排序',
  // 插件域（PluginController）
  CREATE_PLUGIN: '创建插件',
  UPDATE_PLUGIN: '更新插件',
  DELETE_PLUGIN: '删除插件',
  ENABLE_PLUGIN: '启用插件',
  DISABLE_PLUGIN: '停用插件',
  SORT_GLOBAL_PLUGINS: '全局插件排序',
  UPLOAD_JAR: '上传 JAR 插件',
  // 配置 / 用户 / 角色域
  UPDATE_CONFIG: '更新配置',
  CREATE_USER: '创建用户',
  UPDATE_USER: '更新用户',
  DELETE_USER: '删除用户',
  RESET_PASSWORD: '重置密码',
  CREATE_ROLE: '创建角色',
  UPDATE_ROLE: '更新角色',
  DELETE_ROLE: '删除角色',
  ASSIGN_ROLE_PERMISSIONS: '分配角色权限',
  ASSIGN_ROLE_USERS: '分配角色用户',
  // 调试台（V2DebugController，唯一小写字面量）
  debug_replay: '调试回放',
  // 票面点名的存量兜底（当前仓库无产生点；DB 旧行 / 未来新增不裸奔）
  LOGIN: '登录',
  LOGOUT: '退出登录',
  UPDATE_GLOBAL_PLUGIN: '更新全局插件',
  UPDATE_SETTING: '更新设置'
}

/** 无登录态归因（OperatorResolver.ANONYMOUS 同字面量） */
const ANONYMOUS_ACTOR = 'anonymous'
/** anonymous 的人话（开放 API 签名调用 / 系统内部调用等确无登录态） */
const ANONYMOUS_LABEL = '系统 / 未登录'

/**
 * action → 中文短语；未知 / 空 → 原文回落（绝不丢原文）。
 */
export function auditActionLabel(action: unknown): string {
  const raw = action == null ? '' : String(action)
  return AUDIT_ACTION_LABELS[raw] ?? raw
}

/**
 * actor → 人话：anonymous → 「系统 / 未登录」；其余（真实用户名）原文直出。
 */
export function auditActorLabel(actor: unknown): string {
  const raw = actor == null ? '' : String(actor)
  return raw === ANONYMOUS_ACTOR ? ANONYMOUS_LABEL : raw
}
