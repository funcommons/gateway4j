/**
 * S13-U4：SCG 定义串即时校验 composable（一张路由卡一个实例，谓词/过滤器两区共用）。
 *
 * 输入：getter 返回 { predicates, filters }（定义串行数组，空串行忽略）。
 * 输出：
 *   results        Map<'<kind>:<definition>', ScgValidateResult> —— 按【定义串全文】缓存，
 *                  同卡内重复串不重复请求、已见过的串不重发（增量请求）；
 *   pending        Set<'<kind>:<definition>'> —— 在途定义串（行内灰点用）；
 *   limitExceeded  待校验串 > 100（后端 10100 上限）→ true 且不发请求（整卡一行提示）；
 *   error          请求失败文案（失败要显式：父层把它并入「即时校验不可用」说明）；
 *   retry()        手动重试（卡面说明可点）：强制重发全部未缓存定义串、重开重试预算。
 *
 * 行为细则（票面 C 条 + 实播第二轮打回）：
 * - 400ms 防抖；只在非空定义串变化时发请求（签名对比，增删空行不触发）；
 * - 在途去重：同签名只挂一个定时器；过期结果丢弃（以最后一次请求为准，seq 哨兵）；
 * - >100 条 → 不发请求、置 limitExceeded（提交链路仍走 validateScgModel + 后端 10100）；
 * - **瞬时失败自动重试**（U1「瞬时故障要重试、不假装」同口径）：BusinessError code=10001
 *   （系统繁忙）/ 网络层错误（无 status）/ HTTP 5xx → 保持这些定义串 pending（灰点），
 *   按 1.5s、3s 退避自动重试至多 2 次；重试期间用户再编辑则新签名接管定时器（本轮作废）；
 * - 确定性失败（10100 等业务码）或重试耗尽 → 置 error（行 off + 卡面说明）；
 *   失败过的定义串没进缓存，之后任何触发的 run()（签名变化 / 手动重试）都会把它们
 *   重新纳入 todo；成功一律清 error 并重开重试预算；
 * - 校验只是提示，不阻止任何编辑/提交；
 * - 卸载即失效（onScopeDispose 清定时器；API 经动态 import 获取——
 *   既有冻结测试只 mock createRoutesBatch，缺该导出时访问即抛 → 走 catch 入 error，
 *   生产环境导出恒在，无行为差异）。
 */
import { onScopeDispose, ref, shallowRef, watch } from 'vue'
import { BusinessError } from '@/api/http'
import { sanitizeDefinitions } from './scgModel'
import type { ScgValidateResult } from '@/api/routes'

/** 防抖（票面 C 条指定 400ms） */
const DEBOUNCE_MS = 400
/** 后端 scg-validate 上限（>100 → 10100） */
const VALIDATE_LIMIT = 100
/** 瞬时失败自动重试退避（至多 2 次：1.5s、3s；仍失败才置 error） */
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

export interface ScgDefsInput {
  predicates: string[]
  filters: string[]
}

export function useScgValidate(getDefs: () => ScgDefsInput) {
  const results = shallowRef(new Map<string, ScgValidateResult>())
  const pending = shallowRef(new Set<string>())
  const limitExceeded = ref(false)
  const error = ref('')
  let timer: ReturnType<typeof setTimeout> | undefined
  let seq = 0
  /** 本轮已发生的瞬时失败次数（成功 / 新签名 / 手动重试都重开预算） */
  let retryRound = 0

  /** 签名 = 两区非空定义串拼接；签名不变不触发 */
  const signature = (): string => {
    const { predicates, filters } = getDefs()
    return `${sanitizeDefinitions(predicates).join('\u0001')}\u0002${sanitizeDefinitions(filters).join('\u0001')}`
  }

  watch(signature, schedule, { immediate: true })

  function schedule() {
    if (timer !== undefined) clearTimeout(timer)
    // 用户再次编辑 = 新一轮：接管定时器（作废在途的退避重试）并重开重试预算
    retryRound = 0
    timer = setTimeout(() => {
      timer = undefined
      void run()
    }, DEBOUNCE_MS)
  }

  async function run() {
    const { predicates, filters } = getDefs()
    const pDefs = sanitizeDefinitions(predicates)
    const fDefs = sanitizeDefinitions(filters)
    // 待校验清单 = 未缓存的非空定义串（同串去重；pred/filter 按 kind 分键互不影响）。
    // 失败过的串不在缓存里 → 签名变化或手动重试触发的 run() 自然会把它们重新纳入。
    const todo: Array<{ kind: 'predicate' | 'filter'; definition: string }> = []
    const seen = new Set<string>()
    for (const definition of pDefs) {
      const key = `predicate:${definition}`
      if (seen.has(key) || results.value.has(key)) continue
      seen.add(key)
      todo.push({ kind: 'predicate', definition })
    }
    for (const definition of fDefs) {
      const key = `filter:${definition}`
      if (seen.has(key) || results.value.has(key)) continue
      seen.add(key)
      todo.push({ kind: 'filter', definition })
    }
    if (todo.length === 0) {
      limitExceeded.value = false
      return
    }
    if (todo.length > VALIDATE_LIMIT) {
      // 不发请求（发了必 10100）；整卡提示归父层渲染
      limitExceeded.value = true
      return
    }
    limitExceeded.value = false
    const mySeq = ++seq
    const nextPending = new Set(pending.value)
    for (const t of todo) nextPending.add(`${t.kind}:${t.definition}`)
    pending.value = nextPending
    try {
      const mod = await import('@/api/routes')
      const res = await mod.scgValidate({
        predicates: todo.filter((t) => t.kind === 'predicate').map((t) => t.definition),
        filters: todo.filter((t) => t.kind === 'filter').map((t) => t.definition)
      })
      if (mySeq !== seq) return // 过期结果丢弃（以最后一次请求为准）
      const next = new Map(results.value)
      for (const r of res.results) next.set(`${r.kind}:${r.definition}`, r)
      results.value = next
      error.value = ''
      retryRound = 0
      const rest = new Set(pending.value)
      for (const t of todo) rest.delete(`${t.kind}:${t.definition}`)
      pending.value = rest
    } catch (e) {
      if (mySeq !== seq) return
      // 瞬时失败：保持 pending（行灰点「校验中」，不闪 off），退避后自动重试
      if (isTransientFailure(e) && retryRound < RETRY_DELAYS_MS.length) {
        const delay = RETRY_DELAYS_MS[retryRound]
        retryRound += 1
        if (timer !== undefined) clearTimeout(timer)
        timer = setTimeout(() => {
          timer = undefined
          void run()
        }, delay)
        return
      }
      // 确定性失败 / 重试耗尽：显式置 error（行 off + 卡面说明）
      const rest = new Set(pending.value)
      for (const t of todo) rest.delete(`${t.kind}:${t.definition}`)
      pending.value = rest
      error.value = e instanceof Error ? e.message : String(e)
    }
  }

  /** 手动重试（卡面「即时校验不可用」说明可点）：强制重发未缓存定义串，重开重试预算 */
  function retry() {
    if (timer !== undefined) {
      clearTimeout(timer)
      timer = undefined
    }
    retryRound = 0
    void run()
  }

  onScopeDispose(() => {
    if (timer !== undefined) clearTimeout(timer)
    seq += 1 // 卸载后返回的一律视为过期
  })

  return { results, pending, limitExceeded, error, retry }
}
