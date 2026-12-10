/**
 * S27-P2【T/RED】：路由单条操作逻辑抽成 composable（useRouteActions）——行为权威定义 =
 * src/views-v2/routes/List.vue 的 onQuickPublish（L911）/ onOffline（L1078）/ onCopy（L1057）/
 * onDelete+撤销窗口（L1099–1148、状态 L504–528）/ undoPendingDelete / commitPendingDelete，
 * 以及四份既有测试的场景移植（List.test.ts 快捷操作段 / List.enhance.test.ts 按状态显隐 /
 * List.undo.test.ts 14 条撤销语义 / List.guard.test.ts committing 与 reload 守卫）。
 * List.vue 本体零改动零误伤（本文件独立，纯增量）；由路由拓扑页（S27-F2）复用。
 *
 * ── 行为对照（逐条移植，测试据此钉死）────────────────────────────────────
 * quickPublish：confirm(danger, qaPublishConfirm{name}) → bulkPublishRoutes([id])（自带信封）
 *   → failed 非空 toast.error(reason‖qaPublishFailed) 不重拉不重启同步
 *   → 全成 toast.success(qaPublishSuccess{name}) → restartSync → reload（S7-3 守卫二同口径：
 *     reload 抛错恰一枚 batReloadFailed 固定文案，成功 toast 不回撤）
 *   → 请求级失败 toast.error(e.message‖qaPublishFailed) 不重拉（List.enhance D 组 / List.vue L911–940）
 * offline：confirm(danger, confirmOffline) → execCommand(offlineRoute) → toast.success(offlineSuccess)
 *   → reload；取消不发请求；失败 toast.error(e.message‖offlineFailed) 不重拉；reload 抛错走
 *   同一 catch（List 单 try/catch 结构，与 quickPublish 的固定文案守卫不同——忠实移植）（List.test P4f①）
 * duplicate：duplicateRoute(id) → toast.success(copySuccess)；失败 toast.error(e.message‖copyFailed)；
 *   无确认、不重拉（List.test『复制配置 → duplicateRoute(r1)』/ List.vue L1057–1064）
 * remove：confirm(danger, confirmDeleteTitle+confirmDelete) → onRemoved 立即（乐观移除唯一出口）
 *   → 5s 撤销窗口（remaining 5→1 每秒步进）→ 到点 execCommand(deleteRoute) → 静默收尾（reload 恰一次、
 *   无 toast）；撤销=纯本地恢复（undoRemove：清双 timer + onRestored，零 API 零 reload 零 toast）；
 *   失败=回滚（onRestored + toast.error(e.message‖deleteFailed) + 不 reload）；
 *   committing 期撤销 no-op（S7-3 守卫一）；dispose=放弃删除（LOW-4 裁决⑦ 永不后台补刀）；
 *   多条并发独立窗口各自计时（List.undo B–F 组 / List.guard G1 组全量移植）
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { defineComponent, h } from 'vue'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises } from '@vue/test-utils'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  bulkPublishRoutes: vi.fn(),
  offlineRoute: vi.fn(),
  duplicateRoute: vi.fn(),
  deleteRoute: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true))
}))

vi.mock('@/api/routes', () => ({
  bulkPublishRoutes: mocks.bulkPublishRoutes,
  offlineRoute: mocks.offlineRoute,
  duplicateRoute: mocks.duplicateRoute,
  deleteRoute: mocks.deleteRoute
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))

import { useRouteActions, canEditRoute, canOfflineRoute } from '@/composables/useRouteActions'
import type { UseRouteActionsOptions, RouteActions } from '@/composables/useRouteActions'

const i18nMessages = { 'zh-CN': zhCN, 'en-US': enUS }

// dig: 按点路径取 locale 值（List.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
/** v2.routes 裸 key 取值（zh-CN） */
const rt = (key: string) => String(dig(zhCN, `v2.routes.${key}`))
/** 参数化 i18n 取值（{name}/{n} 占位替换；List.test.ts tf 同款） */
function tf(key: string, params: Record<string, string | number>): string {
  let s = rt(key)
  for (const [k, v] of Object.entries(params)) s = s.split(`{${k}}`).join(String(v))
  return s
}

/** undo 窗口宽度（List.vue UNDO_WINDOW_MS 同常量） */
const UNDO_WINDOW_MS = 5000

/** 宿主回调（挂载前可被用例覆盖） */
let reloadMock: ReturnType<typeof vi.fn>
let restartSyncMock: ReturnType<typeof vi.fn>
let onRemovedMock: ReturnType<typeof vi.fn>
let onRestoredMock: ReturnType<typeof vi.fn>

/** 手写 deferred：卡住 deleteRoute（List.guard.test.ts 同款） */
function deferred<T>(): { promise: Promise<T>; resolve: (v: T) => void } {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}

/**
 * 挂载一个只调 composable 的宿主组件（useI18n 需 setup 上下文；useBusinessErrorHandler 同款约束）。
 * 返回 composable 实例供断言。
 */
async function mountActions(over: Partial<UseRouteActionsOptions> = {}): Promise<RouteActions> {
  let api!: RouteActions
  const Harness = defineComponent({
    setup() {
      api = useRouteActions({
        canEdit: () => true,
        reload: reloadMock,
        restartSync: restartSyncMock,
        onRemoved: onRemovedMock,
        onRestored: onRestoredMock,
        ...over
      })
      return () => h('div')
    }
  })
  // 每次挂载新 i18n 实例：共享实例重复 install 会刷「already been registered」告警噪声
  const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: i18nMessages })
  mount(Harness, { global: { plugins: [i18n] } })
  await flushPromises()
  return api
}

beforeEach(() => {
  vi.useFakeTimers()
  mocks.bulkPublishRoutes.mockReset().mockResolvedValue({ succeeded: [{ id: 'r1' }], failed: [] })
  mocks.offlineRoute.mockReset().mockResolvedValue({ status: 'OFFLINE' })
  mocks.duplicateRoute.mockReset().mockResolvedValue({ id: 'copy-1' })
  mocks.deleteRoute.mockReset().mockResolvedValue(undefined)
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.toast.success.mockReset()
  mocks.toast.error.mockReset()
  mocks.toast.warning.mockReset()
  mocks.toast.info.mockReset()
  reloadMock = vi.fn()
  restartSyncMock = vi.fn()
  onRemovedMock = vi.fn()
  onRestoredMock = vi.fn()
})

afterEach(() => {
  vi.useRealTimers()
})

// ═══ A — 本 composable 消费的 i18n key 双语存在（铁律 6；复用既有 v2.routes.*，不新增文案）═══
const CONSUMED_KEYS = [
  'qaPublishConfirm', 'qaPublishSuccess', 'qaPublishFailed',
  'confirmOffline', 'offlineSuccess', 'offlineFailed',
  'copySuccess', 'copyFailed',
  'confirmDeleteTitle', 'confirmDelete', 'deleteFailed',
  'batReloadFailed'
].map((k) => `v2.routes.${k}`)

describe('S27-P2 消费的 i18n key 双语存在（复用既有 key）', () => {
  it.each(CONSUMED_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ═══ B — 显隐矩阵纯函数（List.enhance D 组 / List.test 门禁矩阵的字面量口径）═══
describe('S27-P2 显隐矩阵纯函数（与 List.vue 门禁同口径）', () => {
  it('canEditRoute：DRAFT|OFFLINE true（编辑/发布/删除）；PUBLISHED/CHANGING/其它 false', () => {
    expect(canEditRoute('DRAFT')).toBe(true)
    expect(canEditRoute('OFFLINE')).toBe(true)
    expect(canEditRoute('PUBLISHED')).toBe(false)
    expect(canEditRoute('CHANGING')).toBe(false)
    expect(canEditRoute('')).toBe(false)
  })

  it('canOfflineRoute：仅 PUBLISHED true（下线门禁；CHANGING 不迁放弃变更）', () => {
    expect(canOfflineRoute('PUBLISHED')).toBe(true)
    expect(canOfflineRoute('DRAFT')).toBe(false)
    expect(canOfflineRoute('OFFLINE')).toBe(false)
    expect(canOfflineRoute('CHANGING')).toBe(false)
  })
})

// ═══ C — quickPublish（List.enhance D 组 qa-publish 链 + List.vue L911–940 + S7-3 守卫二）═══
describe('S27-P2 quickPublish — confirm(danger) → bulkPublishRoutes([id]) → toast + restartSync + reload', () => {
  it('成功链：confirm 参数（danger + qaPublishConfirm{name}）→ bulkPublishRoutes([id]) 恰一次 → success toast{name} → restartSync → reload 各恰一次 → true', async () => {
    const api = await mountActions()
    const out = await api.quickPublish('r1', 'user_service')
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: tf('qaPublishConfirm', { name: 'user_service' })
    }))
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledWith(['r1'])
    expect(mocks.toast.success).toHaveBeenCalledTimes(1)
    expect(mocks.toast.success).toHaveBeenCalledWith(tf('qaPublishSuccess', { name: 'user_service' }))
    expect(restartSyncMock, '发布成功后重启同步轮询恰一次').toHaveBeenCalledTimes(1)
    expect(reloadMock, '成功后重拉恰一次').toHaveBeenCalledTimes(1)
    expect(out).toBe(true)
    // 时序与 List 一致：success toast → restartSync → reload
    const order = [
      mocks.toast.success.mock.invocationCallOrder[0],
      restartSyncMock.mock.invocationCallOrder[0],
      reloadMock.mock.invocationCallOrder[0]
    ]
    expect(order, '时序应为 toast → restartSync → reload').toEqual([...order].sort((a, b) => a - b))
  })

  it('BulkResult.failed 非空：toast.error(reason) + 无 success + 不重启同步 + 不重拉 → false', async () => {
    mocks.bulkPublishRoutes.mockResolvedValue({ succeeded: [], failed: [{ id: 'r1', reason: '仅 DRAFT|OFFLINE 可发布' }] })
    const api = await mountActions()
    const out = await api.quickPublish('r1', 'user_service')
    expect(mocks.toast.error).toHaveBeenCalledWith('仅 DRAFT|OFFLINE 可发布')
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(restartSyncMock).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
    expect(out).toBe(false)
  })

  it('请求级失败（bulk reject）：toast.error(e.message) + 不重拉 + 无 success → false', async () => {
    mocks.bulkPublishRoutes.mockRejectedValue(new Error('网络中断'))
    const api = await mountActions()
    const out = await api.quickPublish('r1', 'user_service')
    expect(mocks.toast.error).toHaveBeenCalledWith('网络中断')
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(restartSyncMock).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
    expect(out).toBe(false)
  })

  it('取消确认：不发 bulkPublishRoutes、不重拉、无 toast（List.test confirm=false 同口径）', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const api = await mountActions()
    const out = await api.quickPublish('r1', 'user_service')
    expect(mocks.bulkPublishRoutes).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(mocks.toast.error).not.toHaveBeenCalled()
    expect(out).toBe(false)
  })

  it('S7-3 守卫二同口径：发布落定后 reload 抛错 → success toast 不回撤 + error 恰一枚=batReloadFailed 固定文案（原始 message 不漏出）→ true', async () => {
    reloadMock.mockRejectedValue(new Error('flatten-boom'))
    const api = await mountActions()
    const out = await api.quickPublish('r1', 'user_service')
    expect(mocks.bulkPublishRoutes).toHaveBeenCalledTimes(1)
    expect(mocks.toast.success, '成功 toast 不因 reload 失败回撤').toHaveBeenCalledWith(tf('qaPublishSuccess', { name: 'user_service' }))
    expect(mocks.toast.error, 'reload 失败恰一枚固定文案').toHaveBeenCalledTimes(1)
    expect(mocks.toast.error).toHaveBeenCalledWith(rt('batReloadFailed'))
    expect(restartSyncMock).toHaveBeenCalledTimes(1)
    expect(out, '发布本体已落定 → true').toBe(true)
  })
})

// ═══ D — offline（List.test P4f① 下线成功/取消/失败三链 + 单 catch 结构忠实移植）═══
describe('S27-P2 offline — confirm(danger) → offlineRoute → toast + reload；失败不 reload', () => {
  it('成功链：confirm({ variant:danger, title:confirmOffline }) → offlineRoute(id) 恰一次 → toast.success(offlineSuccess) → reload 恰一次 → true', async () => {
    const api = await mountActions()
    const out = await api.offline('r1')
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: rt('confirmOffline')
    }))
    expect(mocks.offlineRoute).toHaveBeenCalledTimes(1)
    expect(mocks.offlineRoute).toHaveBeenCalledWith('r1')
    expect(mocks.toast.success).toHaveBeenCalledWith(rt('offlineSuccess'))
    expect(reloadMock).toHaveBeenCalledTimes(1)
    expect(out).toBe(true)
  })

  it('confirm=false → 不发 offlineRoute 不重拉', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const api = await mountActions()
    const out = await api.offline('r1')
    expect(mocks.offlineRoute).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
    expect(out).toBe(false)
  })

  it('offlineRoute 失败 → toast.error(报错文案) + 不重拉 + 无 success → false（状态不翻转）', async () => {
    mocks.offlineRoute.mockRejectedValue(new Error('仅 PUBLISHED 状态可下线'))
    const api = await mountActions()
    const out = await api.offline('r1')
    expect(mocks.toast.error).toHaveBeenCalledWith(expect.stringContaining('仅 PUBLISHED'))
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(reloadMock, '失败不重拉').not.toHaveBeenCalled()
    expect(out).toBe(false)
  })

  it('reload 抛错（toast.success 已发）走同一 catch：toast.error(原始 message)——List 单 try/catch 结构忠实移植（与 quickPublish 固定文案守卫不同）', async () => {
    reloadMock.mockRejectedValue(new Error('flatten-boom'))
    const api = await mountActions()
    const out = await api.offline('r1')
    expect(mocks.toast.success).toHaveBeenCalledWith(rt('offlineSuccess'))
    expect(mocks.toast.error).toHaveBeenCalledWith('flatten-boom')
    expect(out, '命令本体已成功 → true').toBe(true)
  })
})

// ═══ E — duplicate（List.test『复制配置 → duplicateRoute(r1)』/ List.vue onCopy：无确认、不重拉）═══
describe('S27-P2 duplicate — duplicateRoute → toast；无确认、无 reload、无 canEdit 门', () => {
  it('成功：duplicateRoute(id) 恰一次 → toast.success(copySuccess)；无 confirm、不重拉、不重启同步 → true', async () => {
    const api = await mountActions()
    const out = await api.duplicate('r1')
    expect(mocks.duplicateRoute).toHaveBeenCalledTimes(1)
    expect(mocks.duplicateRoute).toHaveBeenCalledWith('r1')
    expect(mocks.fcConfirm, '复制无确认框（List onCopy 无 confirm）').not.toHaveBeenCalled()
    expect(mocks.toast.success).toHaveBeenCalledWith(rt('copySuccess'))
    expect(reloadMock, '复制不重拉（List onCopy 无 reload）').not.toHaveBeenCalled()
    expect(restartSyncMock).not.toHaveBeenCalled()
    expect(out).toBe(true)
  })

  it('失败：toast.error(e.message)；非 Error 拒因 → toast.error(copyFailed) → false', async () => {
    const api = await mountActions()
    mocks.duplicateRoute.mockRejectedValueOnce(new Error('网络中断'))
    expect(await api.duplicate('r1')).toBe(false)
    expect(mocks.toast.error).toHaveBeenCalledWith('网络中断')
    mocks.duplicateRoute.mockRejectedValueOnce('plain-rejection')
    expect(await api.duplicate('r1')).toBe(false)
    expect(mocks.toast.error).toHaveBeenLastCalledWith(rt('copyFailed'))
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
  })
})

// ═══ F — remove + 撤销窗口（List.undo B/C/D/E 组全量移植）═══
describe('S27-P2 remove — confirm → onRemoved 立即（乐观移除）→ 5s 撤销窗口 → 到点真删', () => {
  it('确认后：confirm 参数（danger + confirmDeleteTitle + confirmDelete）→ onRemoved 立即恰一次 + undoEntries 出条（remaining=5）+ deleteRoute/reload 零调用 + 不提前报成功', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: rt('confirmDeleteTitle'),
      content: rt('confirmDelete')
    }))
    expect(onRemovedMock, '确认后 onRemoved 立即恰一次（宿主乐观移除）').toHaveBeenCalledTimes(1)
    expect(onRemovedMock).toHaveBeenCalledWith('r4')
    expect(api.undoEntries.value, '撤销条数据应出现（插入序）').toEqual([{ id: 'r4', name: 'draft_svc', remaining: 5 }])
    expect(api.isCommitting.value, '窗口期不在 committing 态').toBe(false)
    expect(mocks.deleteRoute, 'undo 窗口内不得真调 deleteRoute').not.toHaveBeenCalled()
    expect(reloadMock, '乐观移除不得重拉').not.toHaveBeenCalled()
    expect(mocks.toast.success, '窗口期不提前报「已删除」').not.toHaveBeenCalled()
    expect(mocks.toast.error).not.toHaveBeenCalled()
  })

  it('confirm=false → onRemoved 不调用、无条目、不发 deleteRoute 不重拉（List.test confirm=false 同口径）', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    expect(onRemovedMock).not.toHaveBeenCalled()
    expect(api.undoEntries.value).toEqual([])
    expect(mocks.deleteRoute).not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
  })

  it('5s 内撤销：undoRemove → onRestored 恰一次 + 条目退场 + deleteRoute/reload 零调用 + 零 toast（纯本地恢复）；随后推进 10s 不得补刀', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    api.undoRemove('r4')
    await flushPromises()
    expect(onRestoredMock, '撤销后宿主恢复恰一次').toHaveBeenCalledTimes(1)
    expect(onRestoredMock).toHaveBeenCalledWith('r4')
    expect(onRemovedMock).toHaveBeenCalledTimes(1)
    expect(api.undoEntries.value, '撤销后条目应退场').toEqual([])
    expect(mocks.deleteRoute, '撤销是纯本地恢复，不得发删除请求').not.toHaveBeenCalled()
    expect(reloadMock, '撤销不得重拉').not.toHaveBeenCalled()
    expect(mocks.toast.success, '撤销以行恢复为反馈，不补 toast').not.toHaveBeenCalled()
    expect(mocks.toast.error).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(mocks.deleteRoute, '撤销后 timer 已清：不得补刀').not.toHaveBeenCalled()
    expect(reloadMock).not.toHaveBeenCalled()
  })

  it('5s 超时：deleteRoute 恰调一次（参数=id）→ reload 恰一次 → 条目退场 → 零 toast（静默完成不重复播报）+ onRestored 不调用', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(UNDO_WINDOW_MS)
    await flushPromises()
    expect(mocks.deleteRoute, '超时后应真删').toHaveBeenCalledTimes(1)
    expect(mocks.deleteRoute).toHaveBeenCalledWith('r4')
    expect(reloadMock, '超时完成应重拉恰一次').toHaveBeenCalledTimes(1)
    expect(api.undoEntries.value, '完成后撤销条目应退场').toEqual([])
    expect(mocks.toast.success, '超时完成静默（undo 条目即通知，不重复 toast）').not.toHaveBeenCalled()
    expect(mocks.toast.error).not.toHaveBeenCalled()
    expect(onRestoredMock, '成功路径不得回滚').not.toHaveBeenCalled()
  })

  it('窗口边界钉死 5000ms：4999ms 未删，+1ms 恰删（List.undo D 组同款）', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(UNDO_WINDOW_MS - 1)
    await flushPromises()
    expect(mocks.deleteRoute, '窗口内（4999ms）不得真删').not.toHaveBeenCalled()
    expect(api.undoEntries.value).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    await flushPromises()
    expect(mocks.deleteRoute, '满 5000ms 应恰删一次').toHaveBeenCalledTimes(1)
    expect(mocks.deleteRoute).toHaveBeenCalledWith('r4')
  })

  it('超时失败回滚（数据安全侧）：onRestored 恰一次 + toast.error(后端原因) + 不 reload + 条目退场', async () => {
    mocks.deleteRoute.mockRejectedValue(new Error('上游仍引用该路由'))
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(UNDO_WINDOW_MS)
    await flushPromises()
    expect(mocks.deleteRoute).toHaveBeenCalledTimes(1)
    expect(mocks.toast.error).toHaveBeenCalledWith(expect.stringContaining('上游仍引用'))
    expect(mocks.toast.success).not.toHaveBeenCalled()
    expect(onRestoredMock, '删除失败必须回滚（宿主恢复行）').toHaveBeenCalledTimes(1)
    expect(onRestoredMock).toHaveBeenCalledWith('r4')
    expect(reloadMock, '失败不重拉').not.toHaveBeenCalled()
    expect(api.undoEntries.value, '终态落定后条目应退场').toEqual([])
  })

  it('倒计时整数秒步进 5→1（undoEntries.remaining 每秒递减），步进全程零 API（List.undo D 组同款）', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    for (const n of [5, 4, 3, 2, 1]) {
      expect(api.undoEntries.value[0]?.remaining, `倒计时应为 ${n}s`).toBe(n)
      await vi.advanceTimersByTimeAsync(1000)
      await flushPromises()
    }
    expect(mocks.deleteRoute, '走满 5000ms 应已真删').toHaveBeenCalledTimes(1)
    expect(api.undoEntries.value).toEqual([])
    expect(reloadMock).toHaveBeenCalledTimes(1)
  })

  it('双条独立计时：r4 删后 2s 删 r5 → 各自起点独立（r4 剩 3、r5 满 5，插入序）；r4 到期只删 r4；r5 到期再删 r5；reload 各恰一次', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(2000)
    await flushPromises()
    await api.remove('r5', 'orphan_svc')
    expect(api.undoEntries.value.map((e) => e.id), '多条并存按删除先后排列（Map 保插入序）').toEqual(['r4', 'r5'])
    expect(api.undoEntries.value.find((e) => e.id === 'r4')?.remaining, 'r4 已走过 2s 应剩 3').toBe(3)
    expect(api.undoEntries.value.find((e) => e.id === 'r5')?.remaining, 'r5 起点应满 5（独立窗口非接管剩余时间）').toBe(5)
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(mocks.deleteRoute.mock.calls.map((c) => c[0]), 'r4 到期只删 r4').toEqual(['r4'])
    expect(api.undoEntries.value.map((e) => e.id)).toEqual(['r5'])
    expect(api.undoEntries.value[0]?.remaining, 'r5 此刻应剩 2').toBe(2)
    await vi.advanceTimersByTimeAsync(2000)
    await flushPromises()
    expect(mocks.deleteRoute.mock.calls.map((c) => c[0])).toEqual(['r4', 'r5'])
    expect(api.undoEntries.value).toEqual([])
    expect(reloadMock, '各自到期各自重拉恰一次').toHaveBeenCalledTimes(2)
  })

  it('独立撤销互不干扰：撤 r4 后 r5 条目仍存活；再撤 r5 全恢复；全程零 API 零 reload（List.undo E 组同款）', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await api.remove('r5', 'orphan_svc')
    api.undoRemove('r4')
    await flushPromises()
    expect(onRestoredMock.mock.calls.map((c) => c[0]), '只恢复 r4').toEqual(['r4'])
    expect(api.undoEntries.value.map((e) => e.id), 'r5 窗口不得被 r4 的撤销牵连').toEqual(['r5'])
    api.undoRemove('r5')
    await flushPromises()
    expect(onRestoredMock.mock.calls.map((c) => c[0])).toEqual(['r4', 'r5'])
    expect(api.undoEntries.value).toEqual([])
    expect(mocks.deleteRoute, '全程零 API').not.toHaveBeenCalled()
    expect(reloadMock, '全程零 reload').not.toHaveBeenCalled()
  })
})

// ═══ G — committing 守卫（List.guard G1）+ dispose（List.undo F 组 裁决⑦）═══
describe('S27-P2 committing 守卫 — commit 发起后撤销不可回头（窗口内最后一刻仍生效）', () => {
  it('commit 悬停期（deleteRoute deferred）：isCommitting=true + 条目仍在 + undoRemove no-op（onRestored 不调用）→ 落定后 reload + 条目退场 + 静默', async () => {
    const gate = deferred<void>()
    mocks.deleteRoute.mockImplementationOnce(() => gate.promise)
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(UNDO_WINDOW_MS)
    await flushPromises()
    expect(mocks.deleteRoute, '窗口到期 commit 已发起（恰一次）').toHaveBeenCalledTimes(1)
    expect(api.undoEntries.value.map((e) => e.id), 'commit in-flight 期条目仍在（终态才退场）').toEqual(['r4'])
    expect(api.isCommitting.value, 'committing 态必须可见（宿主 disabled 撤销钮用）').toBe(true)
    api.undoRemove('r4')
    await flushPromises()
    expect(onRestoredMock, 'committing 后撤销必须 no-op：行不得短暂复活（闪烁误导根因）').not.toHaveBeenCalled()
    expect(api.undoEntries.value.map((e) => e.id)).toEqual(['r4'])
    gate.resolve(undefined)
    await flushPromises()
    expect(reloadMock, 'commit 收尾重拉恰一次').toHaveBeenCalledTimes(1)
    expect(api.undoEntries.value, '终态条目退场').toEqual([])
    expect(api.isCommitting.value).toBe(false)
    expect(mocks.toast.error, '静默完成不报错').not.toHaveBeenCalled()
    expect(mocks.deleteRoute).toHaveBeenCalledTimes(1)
  })

  it('窗口边界不受守卫波及：4999ms 点撤销仍完全生效（onRestored + timer 清 + 零 API 零 reload）；isCommitting 仍 false', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await vi.advanceTimersByTimeAsync(UNDO_WINDOW_MS - 1)
    await flushPromises()
    expect(mocks.deleteRoute, '4999ms 尚未 commit').not.toHaveBeenCalled()
    expect(api.isCommitting.value, '窗口内不在 committing 态').toBe(false)
    api.undoRemove('r4')
    await flushPromises()
    expect(onRestoredMock, '最后一刻撤销是合理意图：必须完全生效').toHaveBeenCalledWith('r4')
    expect(api.undoEntries.value).toEqual([])
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(mocks.deleteRoute, '撤销后 timer 已清：不得补刀').not.toHaveBeenCalled()
    expect(reloadMock, '撤销不重拉').not.toHaveBeenCalled()
  })

  it('dispose=放弃删除（LOW-4 裁决⑦）：清全部计时器 → 推进 10s deleteRoute/reload 仍零调用 + 条目清空', async () => {
    const api = await mountActions()
    await api.remove('r4', 'draft_svc')
    await api.remove('r5', 'orphan_svc')
    expect(api.undoEntries.value).toHaveLength(2)
    api.dispose()
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(mocks.deleteRoute, 'dispose 后不得后台补刀删除').not.toHaveBeenCalled()
    expect(reloadMock, 'dispose 后亦不得重拉').not.toHaveBeenCalled()
    expect(api.undoEntries.value, 'dispose 后条目应清空').toEqual([])
    expect(onRestoredMock, 'dispose 不回滚（宿主卸载态，安全侧=放弃删除）').not.toHaveBeenCalled()
  })
})
