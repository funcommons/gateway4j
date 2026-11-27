/**
 * S13-U7-D-T：审计 action / actor 人话化映射（RED 先行，C 步落 src/utils/auditLabels.ts）。
 *
 * 数据面 = 后端 @Auditable action 字面量全集（2026-11-27 grep 实证）：
 *   RouteController: CREATE_ROUTE / CREATE_ROUTES_BATCH / UPDATE_ROUTE / DELETE_ROUTE /
 *     PUBLISH_ROUTE / OFFLINE_ROUTE / SAVE_CANVAS / APPLY_CANVAS / CREATE_IMPORT_SNAPSHOT /
 *     ROLLBACK_IMPORT_SNAPSHOT / DUPLICATE_ROUTE / BULK_PUBLISH_ROUTES / BULK_OFFLINE_ROUTES /
 *     BULK_DELETE_ROUTES / ADD_CONDITION / UPDATE_CONDITION / DELETE_CONDITION / SORT_ROUTES /
 *     BIND_PLUGIN / UPDATE_BINDING / UNBIND_PLUGIN / SORT_ROUTE_PLUGINS / IMPORT_ROUTES
 *   PluginController: CREATE_PLUGIN / UPDATE_PLUGIN / DELETE_PLUGIN / ENABLE_PLUGIN /
 *     DISABLE_PLUGIN / SORT_GLOBAL_PLUGINS / UPLOAD_JAR
 *   ConfigController: UPDATE_CONFIG
 *   UserController: CREATE_USER / UPDATE_USER / DELETE_USER / RESET_PASSWORD
 *   RbacController: CREATE_ROLE / UPDATE_ROLE / DELETE_ROLE / ASSIGN_ROLE_PERMISSIONS /
 *     ASSIGN_ROLE_USERS
 *   V2DebugController: debug_replay（小写，唯一非大写 SNAKE）
 * 票面点名的 LOGIN / LOGOUT / UPDATE_GLOBAL_PLUGIN / UPDATE_SETTING 当前仓库无 @Auditable
 * 产生点（AuthController 零审计注解；全局插件走 UPDATE_PLUGIN）——映射仍收录，兜住
 * DB 存量行 / 未来新增，不认识的 action 一律回落原文。
 *
 * 契约：
 *   auditActionLabel(action) → 中文短语；未知 / 空 → 原文回落（原文绝不丢）
 *   auditActorLabel(actor)   → 'anonymous' → 「系统 / 未登录」；其余原文（含空串）
 */
import { describe, it, expect } from 'vitest'
import { auditActionLabel, auditActorLabel, AUDIT_ACTION_LABELS } from '@/utils/auditLabels'

describe('auditActionLabel — 后端 @Auditable action 全集映射（grep 实证 41 个）', () => {
  // 路由域（RouteController 23 个）
  it.each([
    'CREATE_ROUTE', 'CREATE_ROUTES_BATCH', 'UPDATE_ROUTE', 'DELETE_ROUTE', 'PUBLISH_ROUTE',
    'OFFLINE_ROUTE', 'DUPLICATE_ROUTE', 'BULK_PUBLISH_ROUTES', 'BULK_OFFLINE_ROUTES',
    'BULK_DELETE_ROUTES', 'IMPORT_ROUTES', 'CREATE_IMPORT_SNAPSHOT', 'ROLLBACK_IMPORT_SNAPSHOT',
    'SAVE_CANVAS', 'APPLY_CANVAS', 'ADD_CONDITION', 'UPDATE_CONDITION', 'DELETE_CONDITION',
    'SORT_ROUTES', 'BIND_PLUGIN', 'UPDATE_BINDING', 'UNBIND_PLUGIN', 'SORT_ROUTE_PLUGINS'
  ])('%s → 中文映射（≠原文）', (action) => {
    const label = auditActionLabel(action)
    expect(label).not.toBe(action)
    expect(label.length).toBeGreaterThan(0)
  })

  // 插件 / 配置 / 用户 / 角色域
  it.each([
    'CREATE_PLUGIN', 'UPDATE_PLUGIN', 'DELETE_PLUGIN', 'ENABLE_PLUGIN', 'DISABLE_PLUGIN',
    'SORT_GLOBAL_PLUGINS', 'UPLOAD_JAR', 'UPDATE_CONFIG', 'CREATE_USER', 'UPDATE_USER',
    'DELETE_USER', 'RESET_PASSWORD', 'CREATE_ROLE', 'UPDATE_ROLE', 'DELETE_ROLE',
    'ASSIGN_ROLE_PERMISSIONS', 'ASSIGN_ROLE_USERS'
  ])('%s → 中文映射（≠原文）', (action) => {
    expect(auditActionLabel(action)).not.toBe(action)
  })

  it('debug_replay（小写）→ 中文映射', () => {
    expect(auditActionLabel('debug_replay')).not.toBe('debug_replay')
  })

  it('票面点名的 4 个存量兜底 action 也在映射内（当前仓库无产生点，防 DB 存量行裸奔）', () => {
    for (const action of ['LOGIN', 'LOGOUT', 'UPDATE_GLOBAL_PLUGIN', 'UPDATE_SETTING']) {
      expect(auditActionLabel(action)).not.toBe(action)
    }
  })

  it('映射表键数 ≥ 45（41 个 @Auditable + 4 个存量兜底），且无重复键被覆盖丢失', () => {
    expect(Object.keys(AUDIT_ACTION_LABELS).length).toBeGreaterThanOrEqual(45)
  })

  it('每条映射值都是非空中文短语（人话化，不含下划线大写码）', () => {
    for (const [action, label] of Object.entries(AUDIT_ACTION_LABELS)) {
      expect(label.trim().length, `${action} 映射为空`).toBeGreaterThan(0)
      expect(label, `${action} 映射不应还是英文码`).not.toMatch(/^[A-Z_]+$/)
    }
  })
})

describe('auditActionLabel — 未知 / 边界回落原文（原文绝不丢）', () => {
  it('未知 action（历史遗留 ROUTE_PUBLISH 等）→ 原文直出', () => {
    expect(auditActionLabel('ROUTE_PUBLISH')).toBe('ROUTE_PUBLISH')
    expect(auditActionLabel('SOMETHING_NEW')).toBe('SOMETHING_NEW')
  })

  it('空 / null / undefined → 空串（不抛）', () => {
    expect(auditActionLabel('')).toBe('')
    expect(auditActionLabel(null as unknown as string)).toBe('')
    expect(auditActionLabel(undefined as unknown as string)).toBe('')
  })
})

describe('auditActorLabel — anonymous 归「系统 / 未登录」，其余原文', () => {
  it('anonymous → 系统 / 未登录', () => {
    expect(auditActorLabel('anonymous')).toBe('系统 / 未登录')
  })

  it('真实用户名 / 前端历史 actor 原文直出', () => {
    expect(auditActorLabel('admin')).toBe('admin')
    expect(auditActorLabel('op_zhang')).toBe('op_zhang')
    expect(auditActorLabel('可可')).toBe('可可')
  })

  it('空串原样（空即空，不造「系统」）', () => {
    expect(auditActorLabel('')).toBe('')
    expect(auditActorLabel(null as unknown as string)).toBe('')
  })
})
