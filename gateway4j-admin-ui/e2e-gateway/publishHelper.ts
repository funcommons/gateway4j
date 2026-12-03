/**
 * ensurePublished —— 「把路由发布到数据面」的唯一入口（S18-E2）。
 *
 * 为什么存在：data-plane 套件旧入口 publishAboveBaseline 是「配置版本」时代的遗留 ——
 * 它假设发布后路由 config_version 会超过全局 max、网关按版本比较触发 reload；而现实
 * （源码核实，gateway4j-engine config/sync 包）是：
 *   - 管理端每次写配置后经 Redis pub/sub（channel gateway4j:config:changed，ConfigPushHandler）
 *     即时触发网关 loadAllConfig；
 *   - 另有 60s 周期的 DB 内容指纹轮询兜底（ConfigSyncService.checkVersion 指纹比较）；
 *   - reload 判据只看内容指纹，完全不比较路由 config_version。新路由 config_version 恒小于
 *     全局 max（种子行更高），旧的 publish/offline ×12 循环永远凑不出「超基线」，只会
 *     PUBLISHED/OFFLINE 乒乓 12 次（每写一次广播一条 config:changed → 广播风暴 + 网关
 *     乒乓重载），第 12 次落在 OFFLINE → 用例轮询 9300 全 40400。
 *
 * 因此本 helper 结构性禁止 offline：依赖接口里根本没有 offline。契约（由
 * publishHelper.test.ts 用 Node 直跑钉住）：
 *   - GET 已是 PUBLISHED → 直接返回，零写；
 *   - 非 PUBLISHED → 恰好调一次 publish，再 GET 复核；复核 PUBLISHED → 返回；
 *   - publish 后复核仍非 PUBLISHED → 抛错（绝不静默返回版本号继续跑）；
 *   - GET 不到路由（null/undefined）→ 抛错。
 * 生效等待不在这里做：发布成功的判定以管理面状态为准，数据面生效由各用例的
 * 流量轮询（expect.poll / waitReady）负责。
 */
export interface RouteSnapshot {
  status?: string | null
  config_version?: number | string | null
}

export interface PublishDeps {
  /** GET 路由详情；路由不存在/查询失败应返回 null/undefined 或抛错 */
  getRoute: (routeId: string | number) => Promise<RouteSnapshot | null | undefined>
  /** 发布路由；HTTP 失败应抛错（由调用方的 publishRoute 断言兜住） */
  publishRoute: (routeId: string | number) => Promise<void>
}

export interface EnsurePublishedResult {
  /** 最终观测状态（恒为 'PUBLISHED'，否则已抛错） */
  status: string
  /** 本次实际调用 publish 的次数（0 = 已发布零写，1 = 只发布一次） */
  publishCalls: number
}

export async function ensurePublished(
  routeId: string | number,
  deps: PublishDeps,
): Promise<EnsurePublishedResult> {
  const before = await deps.getRoute(routeId)
  if (!before) {
    throw new Error(`[ensurePublished] 路由 ${routeId} GET 不到（不存在或查询失败）`)
  }
  if (before.status === 'PUBLISHED') {
    return { status: 'PUBLISHED', publishCalls: 0 }
  }
  await deps.publishRoute(routeId)
  const after = await deps.getRoute(routeId)
  if (!after || after.status !== 'PUBLISHED') {
    throw new Error(
      `[ensurePublished] 路由 ${routeId} publish 后仍未 PUBLISHED（观测 status=${after?.status ?? 'GET失败'}，` +
        `config_version=${after?.config_version ?? '-'}）—— 配置同步已改为指纹制，不做 offline 版本体操，直接失败暴露`,
    )
  }
  return { status: 'PUBLISHED', publishCalls: 1 }
}
