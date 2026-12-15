/**
 * S27-P2：路由单条操作逻辑 composable —— 抽自 src/views-v2/routes/List.vue 的
 * onQuickPublish（L911）/ onOffline（L1078）/ onCopy（L1057）/ onDelete + 撤销窗口
 * （LOW-4，L1099–1148）/ commitPendingDelete / undoPendingDelete / execCommand，
 * 供路由拓扑页（S27-F2）复用；List.vue 本体不动。行为与 List 逐项一致：
 * 确认框（发布 danger+qaPublishConfirm{name} / 下线 danger+confirmOffline /
 * 删除 danger+confirmDeleteTitle+confirmDelete / 复制无确认；取消一律不发请求）、
 * 请求体（发布 bulkPublishRoutes([id]；下线/删除过 execCommand=envelope 归一；复制 duplicateRoute）、
 * toast（全复用既有 v2.routes.* key，零新增文案；超时真删成功静默=裁决④）、
 * reload（发布=toast→restartSync→reload、reload 抛错恰一枚 batReloadFailed 固定文案=S7-3 守卫二；
 * 下线=toast→reload、失败不重拉；复制永不 reload；删除只在超时真删成功后静默 reload）、
 * 撤销窗口（乐观移除走 onRemoved 出口、5→1 整数秒、多条独立窗口 Map 保插入序、
 * committing 守卫=S7-3 守卫一、dispose=放弃删除=LOW-4 裁决⑦）。
 * 门禁照 List 在入口显隐层（canEditRoute/canOfflineRoute + opts.canEdit 合成），处理器不内检；
 * 逐项测试见 __tests__/useRouteActions.test.ts。
 */
import { computed, ref, type ComputedRef, type Ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { bulkPublishRoutes, offlineRoute, duplicateRoute, deleteRoute } from '@/api/routes'
import { envelope } from '@/api/http'
import { toast } from '@/components'
import { useFcConfirm } from '@/composables/useFcConfirm'

/** 路由生命周期状态（gw_route.status 字典值） */
export type RouteLifecycle = 'DRAFT' | 'PUBLISHED' | 'OFFLINE' | 'CHANGING'

/** 显隐矩阵：编辑/发布/删除可用状态（List.vue qa-edit/qa-publish/act-delete 同一字面量口径） */
export const canEditRoute = (s: string): boolean => s === 'DRAFT' || s === 'OFFLINE'

/** 显隐矩阵：下线可用状态（List.vue qa-offline/act-offline：仅 PUBLISHED） */
export const canOfflineRoute = (s: string): boolean => s === 'PUBLISHED'

/** 撤销条条目（宿主按 id 渲染撤销条；remaining 每秒递减 5→1） */
export interface UndoEntry {
  id: string
  name: string
  remaining: number
}

export interface UseRouteActionsOptions {
  /** 权限门禁：传 usePermission().canEdit('route')（本层不内检，供宿主合成显隐矩阵） */
  canEdit: () => boolean
  /** 操作成功后的重拉（发布成功 / 下线成功 / 超时真删成功） */
  reload: () => Promise<void> | void
  /** 发布成功后调用（List 里是 sync.start()，重启同步 chip 轮询） */
  restartSync?: () => void
  /** 删除确认后、倒计时期间：宿主把该路由从界面上拿掉（乐观移除唯一出口） */
  onRemoved?: (id: string) => void
  /** 撤销或超时删除失败：宿主把该路由放回界面 */
  onRestored?: (id: string) => void
}

export interface RouteActions {
  /** 悬停发布：confirm(danger) → bulkPublishRoutes([id]) → 成功 toast + restartSync + reload */
  quickPublish(id: string, name?: string, changeDescription?: string, skipConfirm?: boolean): Promise<boolean>
  /** 下线：confirm(danger) → offlineRoute(id) → toast + reload；失败不 reload */
  offline(id: string): Promise<boolean>
  /** 复制：duplicateRoute(id) → toast（无确认、不 reload、无 canEdit 门） */
  duplicate(id: string): Promise<boolean>
  /** 删除：confirm → onRemoved → 5s 撤销窗口 → 到点 deleteRoute → 静默 reload；失败 onRestored + error toast */
  remove(id: string, name: string): Promise<void>
  /** 撤销：清计时器 + onRestored（纯本地恢复，零 API 零 reload 零 toast）；committing 中 no-op */
  undoRemove(id: string): void
  /** 撤销条数据（多条并发按删除先后排列；remaining 每秒递减 5→1） */
  readonly undoEntries: ComputedRef<UndoEntry[]>
  /** 任一撤销条目处于 committing（真删在途）——宿主据此 disabled 撤销钮 */
  readonly isCommitting: Ref<boolean>
  /** 取消全部计时器与在途倒计时（卸载/离开窗口期=放弃删除，永不后台补刀） */
  dispose(): void
}

/** undo 窗口宽度：倒计时整数秒 5→1，到期才触发真删（List.vue UNDO_WINDOW_MS 同值） */
const UNDO_WINDOW_MS = 5000

/** 撤销窗口 pending 态（List.vue PendingDelete 同构）：双 timer + 剩余整数秒 + committing 守卫 */
interface PendingDelete {
  /** 展示名（List 存全保真 row；本层只留 name 供撤销条文案） */
  name: string
  timer: ReturnType<typeof setTimeout>
  tick: ReturnType<typeof setInterval>
  remaining: number
  /** S7-3 守卫一：commit 发起后置 true——撤销不可回头（undoRemove 早退共用） */
  committing: boolean
}

export function useRouteActions(opts: UseRouteActionsOptions): RouteActions {
  const { t } = useI18n()
  const { confirm: fcConfirm } = useFcConfirm()

  /** Map 保插入序（多条并存条目按删除先后排列）；ref 深响应：set/delete/remaining 步进均触发派生 */
  const pendingDeletes = ref(new Map<string, PendingDelete>())
  /** 撤销条数据通道（Map → 数组；remaining 每秒步进经此触发重渲染） */
  const undoEntries = computed<UndoEntry[]>(() =>
    [...pendingDeletes.value.entries()].map(([id, p]) => ({ id, name: p.name, remaining: p.remaining }))
  )
  const isCommitting = ref(false)

  /** S27-P2 同 List.vue execCommand：单条命令端点（offline/delete）信封归一——裸 http 会把
   *  HTTP 200 + 失败信封当成功 resolve；过 envelope 后 code≠0 抛 BusinessError（进调用方
   *  catch → 错误 toast）；成功裸实体 / 空体原样透传（信封幂等）。 */
  function execCommand(p: Promise<unknown>): Promise<unknown> {
    return envelope(p)
  }

  /** 错误 toast 文案：Error.message 优先，否则既有 i18n 兜底（List 同款三元） */
  function errText(e: unknown, fallbackKey: string): string {
    return e instanceof Error && e.message ? e.message : t(fallbackKey)
  }

  /** 悬停发布（List.vue onQuickPublish L911 逐项移植）：confirm(danger, qaPublishConfirm{name})
   *  → bulkPublishRoutes([id]) → failed 非空=服务端拒绝（error toast，不重拉不重启同步）；
   *  全成=toast.success → restartSync → reload（reload 抛错恰一枚 batReloadFailed 固定文案=
   *  S7-3 守卫二）。batchRunning 互斥不移植（页面批量线语义，本层无批量概念）。 */
  async function quickPublish(id: string, name?: string, changeDescription?: string, skipConfirm = false): Promise<boolean> {
    const display = name ?? id
    if (!skipConfirm) {
      const agreed = await fcConfirm({
        variant: 'danger',
        title: t('v2.routes.qaPublishConfirm', { name: display })
      })
      if (!agreed) return false
    }
    try {
      const desc = changeDescription?.trim() || undefined
      const res = await bulkPublishRoutes([id], desc)
      if (res.failed.length) {
        toast.error(res.failed[0]?.reason || t('v2.routes.qaPublishFailed'))
        return false
      }
      toast.success(t('v2.routes.qaPublishSuccess', { name: display }))
      opts.restartSync?.()
      try {
        await opts.reload()
      } catch {
        // S7-3 守卫二同口径：收尾 reload 抛错固定文案（原始 message 对用户不可操作，不透传）
        toast.error(t('v2.routes.batReloadFailed'))
      }
      return true
    } catch (e) {
      toast.error(errText(e, 'v2.routes.qaPublishFailed'))
      return false
    }
  }

  /** 下线（List.vue onOffline L1078 逐项移植）：confirm(danger, confirmOffline) →
   *  execCommand(offlineRoute) → toast.success(offlineSuccess) → reload；失败（含 reload 抛错，
   *  List 单 try/catch 结构忠实移植，与 quickPublish 固定文案守卫不同）→ error toast，不重拉。 */
  async function offline(id: string): Promise<boolean> {
    const ok = await fcConfirm({ title: t('v2.routes.confirmOffline'), variant: 'danger' })
    if (!ok) return false
    let done = false
    try {
      await execCommand(offlineRoute(id))
      toast.success(t('v2.routes.offlineSuccess'))
      done = true
      await opts.reload()
    } catch (e) {
      toast.error(errText(e, 'v2.routes.offlineFailed'))
    }
    return done
  }

  /** 复制（List.vue onCopy L1057 逐项移植）：duplicateRoute(id) → 成功/失败 toast；
   *  无确认、无 reload、无 canEdit 门（List 的 act-copy 按钮即无门禁）。 */
  async function duplicate(id: string): Promise<boolean> {
    try {
      await duplicateRoute(id)
      toast.success(t('v2.routes.copySuccess'))
      return true
    } catch (e) {
      toast.error(errText(e, 'v2.routes.copyFailed'))
      return false
    }
  }

  /** 单条删除（List.vue onDelete L1099 + 撤销窗口逐项移植）：confirm(danger) 语义与门禁一字不动
   *  → onRemoved（乐观移除唯一出口，零 API 零重拉）→ 入 5s 撤销窗口（每秒倒计时）：
   *  撤销=纯本地恢复（清双 timer + onRestored，零 API 零 reload 零 toast）；超时=真删：
   *  成功=静默收尾（reload 恰一次、不重复 toast，裁决④）；失败=回滚（onRestored + error toast
   *  + 不重拉，裁决⑤）。 */
  async function remove(id: string, name: string): Promise<void> {
    const ok = await fcConfirm({
      title: t('v2.routes.confirmDeleteTitle'),
      content: t('v2.routes.confirmDelete'),
      variant: 'danger'
    })
    if (!ok) return
    opts.onRemoved?.(id)
    pendingDeletes.value.set(id, {
      name,
      timer: setTimeout(() => { void commitPendingDelete(id) }, UNDO_WINDOW_MS),
      tick: setInterval(() => {
        const cur = pendingDeletes.value.get(id)
        if (cur) cur.remaining -= 1
      }, 1000),
      remaining: Math.ceil(UNDO_WINDOW_MS / 1000),
      committing: false
    })
  }

  /** undo 窗口到期：清双 timer → 进 committing → 真删 → 成功静默收尾 / 失败回滚（数据安全侧） */
  async function commitPendingDelete(id: string) {
    const pending = pendingDeletes.value.get(id)
    if (!pending) return
    clearTimeout(pending.timer)
    clearInterval(pending.tick)
    // S7-3 守卫一：commit 发起即进 committing 态（await deleteRoute 期间条目仍在 Map，终态才退场）——
    // 消除「撤销仍可点 → 行短暂复活、commit 成功 reload 后又消失」的闪烁误导
    pending.committing = true
    isCommitting.value = true
    try {
      await execCommand(deleteRoute(id))
      await opts.reload()
      pendingDeletes.value.delete(id)
    } catch (e) {
      pendingDeletes.value.delete(id)
      opts.onRestored?.(id)
      toast.error(errText(e, 'v2.routes.deleteFailed'))
    } finally {
      isCommitting.value = false
    }
  }

  /** 撤销（List.vue undoPendingDelete L1140 逐项移植，纯本地恢复）：清双 timer + 出 Map +
   *  onRestored（零 API 零 reload 零 toast）；S7-3 守卫一：committing 期 no-op（真浏览器 disabled
   *  拦得住、jsdom/键盘激活仍派发 click——程序化早退兜底）。 */
  function undoRemove(id: string) {
    const pending = pendingDeletes.value.get(id)
    if (!pending || pending.committing) return
    clearTimeout(pending.timer)
    clearInterval(pending.tick)
    pendingDeletes.value.delete(id)
    opts.onRestored?.(id)
  }

  /**
   * LOW-4（裁决⑦）：卸载/离开窗口期=放弃删除（安全侧）——清全部 pending timer，永不后台补刀
   * （不删=安全）。在途 commit 的 finally 自会复位 isCommitting。
   */
  function dispose() {
    for (const p of pendingDeletes.value.values()) {
      clearTimeout(p.timer)
      clearInterval(p.tick)
    }
    pendingDeletes.value.clear()
  }

  return { quickPublish, offline, duplicate, remove, undoRemove, undoEntries, isCommitting, dispose }
}
