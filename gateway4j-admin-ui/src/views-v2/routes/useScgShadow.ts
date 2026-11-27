/**
 * S13-U5-A：遮蔽检查 composable（一张路由卡一个实例）。
 *
 * 输入：getter 返回 null（无合法 Path= → 不发请求不渲染）或
 *   { path, order, environment }（path 已由调用方校验：非空、以 / 开头、无逗号多模式、无空白）。
 * 输出：
 *   warnings  当前签名的告警列表（空数组 = 检查过且无告警 → 界面不渲染任何提示）；
 *   error     请求失败文案（失败 ≠ 无告警：界面出「遮蔽检查暂不可用，点击重试」）；
 *   pending   检查在途（含瞬时失败自动重试期间；界面此间不渲染告警也不渲染 off）；
 *   retry()   手动重试（立即重发当前签名，跳过防抖与退避）。
 *
 * 行为细则（票面 A 条 + V 实播反馈对齐 useScgValidate 同口径）：
 * - 600ms 防抖；按 (path, order, environment) 签名缓存结果，签名不变不重发；
 *   签名命中缓存直接回显（不进防抖、不发请求）；
 * - **签名变化 → 立刻清掉上一签名的告警/错误**（旧结论对应的是已经不存在的路径，
 *   留着即误导；重开防抖与重试预算）；
 * - 无合法 Path（签名空）→ 清空展示、不发请求；
 * - **瞬时失败自动重试**（U1「瞬时故障要重试、不假装」同口径）：BusinessError code=10001
 *   （系统繁忙，环境根因）/ 网络层错误（无 status）/ HTTP 5xx → 清空告警进 pending，
 *   按 1.5s、3s 退避自动重试至多 2 次；此间界面不闪 off（灰屏等待）；
 * - 重试耗尽或确定性失败（10100 等业务码）→ 显式置 error（渲染可点 off 说明）；
 *   失败的签名不进缓存，之后任何触发的 run()（签名变化 / 手动重试）都会重新请求；
 * - 成功 → 告警入缓存渲染；空告警 → 不渲染任何提示（不制造噪音）；
 * - 只提示不阻止提交（本 composable 不产出任何校验错误）；
 * - 卸载即失效（onScopeDispose 清定时器 + seq 作废）；API 经动态 import 获取——
 *   既有冻结测试只 mock createRoutesBatch，缺 scgShadowCheck 导出时访问即抛 →
 *   走 catch 入 error（显式降级，与 U4 同法），生产环境导出恒在，无行为差异。
 */
import { onScopeDispose, ref, shallowRef, watch } from 'vue'
import { BusinessError } from '@/api/http'
import type { ScgShadowWarning } from '@/api/routes'

/** 防抖（票面 A 条指定 600ms） */
const DEBOUNCE_MS = 600
/** 瞬时失败自动重试退避（至多 2 次：1.5s、3s；仍失败才置 error，= useScgValidate 口径） */
const RETRY_DELAYS_MS = [1500, 3000]

/**
 * 瞬时失败（可自动重试）＝ BusinessError code=10001（系统繁忙，U1 记录的环境根因）、
 * 网络层错误（拦截器裸 Error 无 status）、HTTP 5xx（裸 Error 带 ≥500 status）；
 * 其余业务码（10100 结构校验等）＝ 确定性失败，立即置 error 不重试。
 */
function isTransientFailure(e: unknown): boolean {
  if (e instanceof BusinessError) return e.code === 10001
  if (e instanceof Error) {
    const status = (e as Error & { status?: number }).status
    return typeof status !== 'number' || status >= 500
  }
  return false
}

export interface ScgShadowInput {
  /** 合法 Path= 值（调用方保证非空、以 / 开头、无逗号、无空白） */
  path: string
  order: number
  environment: string
}

export function useScgShadow(getInput: () => ScgShadowInput | null) {
  const warnings = shallowRef<ScgShadowWarning[]>([])
  const error = ref('')
  const pending = ref(false)
  let timer: ReturnType<typeof setTimeout> | undefined
  let seq = 0
  /** 本轮已发生的瞬时失败次数（成功 / 新签名 / 手动重试都重开预算） */
  let retryRound = 0
  /** (path, order, environment) → 告警列表（含空数组 = 查过且无告警） */
  const cache = new Map<string, ScgShadowWarning[]>()

  /** 签名 = (path, order, environment)；无合法 Path → '' */
  const signature = (): string => {
    const input = getInput()
    if (!input) return ''
    return `${input.path}\u0001${input.order}\u0001${input.environment}`
  }

  watch(signature, schedule, { immediate: true })

  function clearTimer() {
    if (timer !== undefined) {
      clearTimeout(timer)
      timer = undefined
    }
  }

  /** 清空展示（旧签名的告警/错误不能留给新签名） */
  function resetDisplay() {
    warnings.value = []
    error.value = ''
    pending.value = false
  }

  function schedule() {
    const sig = signature()
    // 签名变化 = 新一轮：接管定时器、作废在途请求与退避重试、重开重试预算
    retryRound = 0
    if (sig === '') {
      // 无合法 Path：不发请求、清空展示
      clearTimer()
      seq += 1
      resetDisplay()
      return
    }
    const cached = cache.get(sig)
    if (cached) {
      // 签名不变不重发：缓存命中直接回显
      clearTimer()
      seq += 1
      resetDisplay()
      warnings.value = cached
      return
    }
    // 未缓存的新签名：立刻清掉上一签名的结论（不显示旧路径的结果）再进防抖
    clearTimer()
    seq += 1
    resetDisplay()
    timer = setTimeout(() => {
      timer = undefined
      void run()
    }, DEBOUNCE_MS)
  }

  async function run() {
    const input = getInput()
    const sig = signature()
    if (!input || sig === '' || cache.has(sig)) return
    const mySeq = ++seq
    pending.value = true
    try {
      const mod = await import('@/api/routes')
      const res = await mod.scgShadowCheck({
        path: input.path,
        route_type: 'BACKEND',
        order: input.order,
        environment: input.environment
      })
      if (mySeq !== seq) return // 过期结果丢弃
      const list = res.warnings ?? []
      cache.set(sig, list)
      warnings.value = list
      error.value = ''
      pending.value = false
      retryRound = 0
    } catch (e) {
      if (mySeq !== seq) return
      // 瞬时失败：清空展示进 pending（不闪 off），退避后自动重试
      if (isTransientFailure(e) && retryRound < RETRY_DELAYS_MS.length) {
        const delay = RETRY_DELAYS_MS[retryRound]
        retryRound += 1
        resetDisplay()
        pending.value = true
        clearTimer()
        timer = setTimeout(() => {
          timer = undefined
          void run()
        }, delay)
        return
      }
      // 确定性失败 / 重试耗尽：显式置 error（渲染可点 off 说明）
      resetDisplay()
      error.value = e instanceof Error ? e.message : String(e)
    }
  }

  /** 手动重试（卡面「遮蔽检查暂不可用」说明可点）：立即重发当前签名，重开重试预算 */
  function retry() {
    clearTimer()
    retryRound = 0
    void run()
  }

  onScopeDispose(() => {
    clearTimer()
    seq += 1 // 卸载后返回的一律视为过期
  })

  return { warnings, error, pending, retry }
}
