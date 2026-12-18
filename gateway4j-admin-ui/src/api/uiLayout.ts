/**
 * S27-P3：UI 布局服务端存储 API 客户端（/v1/ui/layouts/{key}，契约 docs/reference/api-contract.md §22）。
 * 后端（S27-B1）统一 ApiResponse 信封（HTTP 200，code!==0 抛 BusinessError）；多用户共用一份
 * 布局，写权限由前端按 route:edit 控制；version 是字符串（Long→String 防精度丢失，缺记录 "0"）。
 */
import { envelope, http } from './http'
import type { NodePosition } from '@/utils/topologyLayoutStore'

/** 服务端布局记录（三端点共用形状，§22.1；键序即契约列序） */
export interface UiLayoutRecord {
  layout_key: string
  layout: { v: number; positions: Record<string, NodePosition> }
  /** 乐观版本号（后端 BIGINT → 字符串；缺记录 "0"，每次 PATCH +1） */
  version: string
  updated_by: string | null
  updated_at: string | null
}

/** 三个客户端函数的形状（topologyLayoutServerStore 的 api 注入点用同一形状） */
export interface UiLayoutApi {
  getUiLayout(key: string): Promise<UiLayoutRecord>
  patchUiLayout(key: string, positions: Record<string, NodePosition | null>): Promise<UiLayoutRecord>
  resetUiLayout(key: string): Promise<UiLayoutRecord>
}

/** 布局键白名单（与后端 UiLayoutController.LAYOUT_KEY 同一正则，总长 ≤ 40 = 列宽） */
const LAYOUT_KEY_PATTERN = /^[a-z0-9][a-z0-9_-]{0,39}$/

/** 拼路径前的本地校验：不合法直接抛错、不发请求（与后端「校验先于触库」同序） */
function requireValidKey(key: string): string {
  if (!LAYOUT_KEY_PATTERN.test(key)) {
    throw new Error(`layout_key 非法：${key}（须匹配 ^[a-z0-9][a-z0-9_-]{0,39}$）`)
  }
  return key
}

/** 三端点公共壳：key 校验失败转 rejected promise（调用方统一 await / catch，不会裸抛） */
function withValidKey(key: string, run: (validKey: string) => Promise<UiLayoutRecord>): Promise<UiLayoutRecord> {
  try {
    return run(requireValidKey(key))
  } catch (err) {
    return Promise.reject(err)
  }
}

/** 读布局（缺记录返回空记录 version "0"，不报错） */
export function getUiLayout(key: string): Promise<UiLayoutRecord> {
  return withValidKey(key, (k) => envelope<UiLayoutRecord>(http.get(`/v1/ui/layouts/${k}`)))
}

/** 合并写（补丁：给出的节点覆盖同键旧值，null = 删除该节点位置；服务端合并后 version +1） */
export function patchUiLayout(
  key: string,
  positions: Record<string, NodePosition | null>
): Promise<UiLayoutRecord> {
  return withValidKey(key, (k) => envelope<UiLayoutRecord>(http.patch(`/v1/ui/layouts/${k}`, { positions })))
}

/** 重置布局（幂等 DELETE：记录不存在也返回成功，回空记录 version "0"） */
export function resetUiLayout(key: string): Promise<UiLayoutRecord> {
  return withValidKey(key, (k) => envelope<UiLayoutRecord>(http.delete(`/v1/ui/layouts/${k}`)))
}
