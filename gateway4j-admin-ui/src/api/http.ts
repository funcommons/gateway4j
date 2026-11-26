import axios, { AxiosInstance, InternalAxiosRequestConfig } from 'axios'

const TOKEN_KEY = 'gw4j_token'

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY)
}
export function setToken(t: string | null) {
  if (t) localStorage.setItem(TOKEN_KEY, t)
  else localStorage.removeItem(TOKEN_KEY)
}

// Business error codes from the server envelope (PRD 4.2)
export const ERR_VALIDATION = 10100
export const ERR_PERMISSION_DENIED = 10300
export const ERR_RATE_LIMITED = 10500
export const ERR_DUPLICATE_SUBMIT = 10501

export interface FieldError {
  field: string
  code: string
  message: string
  value: unknown
}

export class BusinessError extends Error {
  code: number
  retryAfter?: number
  errors?: FieldError[]

  constructor(code: number, message = 'Business error', retryAfter?: number, errors?: FieldError[]) {
    super(message)
    this.name = 'BusinessError'
    this.code = code
    this.retryAfter = retryAfter
    this.errors = errors
  }
}

// ===== D13: 错误文案归一 (避免后端原始错误报文透出到页面展示层) =====
// 已知业务码 → 友好中文文案 (API_CONTRACT 2.5 错误码表).
const FRIENDLY_ERROR_MESSAGES: Record<number, string> = {
  10100: '提交的内容有误，请检查后重试',
  10101: '有必填项未填写，请补全后重试',
  10102: '填写内容的格式不正确，请修改后重试',
  10200: '尚未登录或登录已过期，请重新登录',
  10201: '登录已过期，请重新登录',
  10300: '权限不足',
  10400: '目标资源不存在或已被删除',
  10401: '名称已存在，请修改后重试',
  10402: '当前状态不允许该操作',
  10500: '请求过于频繁，请稍后重试',
  10501: '请勿重复操作',
  10600: '插件包校验失败，请检查后重试',
  10601: '脚本编译失败，请检查脚本内容',
  10602: '插件未实现 SDK 接口',
  10603: '存在循环引用，请调整后重试',
  10604: '分发路由嵌套层级超限',
  10699: '网关引擎内部错误，请稍后重试'
}

/** 未知码 / 5xx 的兜底文案; 命中原始报文特征时也用它覆盖. */
export const GENERIC_ERROR_MESSAGE = '操作失败，请稍后重试'

// 命中这些特征的服务端 message 视为原始报文 (如全局异常兜底文案 / 带 trace_id 的串),
// 不直接透出给展示层, 按业务码映射或兜底文案展示.
const RAW_MESSAGE_PATTERN = /trace[_-]?id|系统繁忙|未知异常|未知错误|exception|internal server error/i

/**
 * Compute the user-facing message for a business error:
 *  - server message present and looks like a real business message → pass through;
 *  - empty / raw-looking (系统繁忙, trace_id, Exception...) → map by known code, else fallback.
 * Field-level errors (BusinessError.errors) are NOT touched here — they feed
 * mapFieldErrors() and must keep the server's per-field wording.
 */
export function toDisplayMessage(code: number | undefined, rawMessage: unknown, fallback: string): string {
  const raw = typeof rawMessage === 'string' ? rawMessage.trim() : ''
  if (!raw || RAW_MESSAGE_PATTERN.test(raw)) {
    return (code != null && FRIENDLY_ERROR_MESSAGES[code]) || fallback
  }
  return raw
}

// ===== D18: 分页元数据归一 =====
// 后端 Long 统一序列化为字符串 (framework4j-web 契约), 分页载荷的 total/size/current/pages
// 会以 "11" 形式到达前端; el-pagination 对 :total 做数字类型校验, 字符串会触发内部
// assertValidUsage 失败 → 整个分页控件不渲染. 响应归一层统一 Number() 化.
const PAGE_NUMERIC_KEYS = ['total', 'size', 'current', 'pages'] as const

export function normalizePagination<T>(payload: T): T {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return payload
  const o = payload as Record<string, unknown>
  // 仅处理分页形状的载荷 { records, total, size, current, pages } (无论根还是 data 里)
  if (!('records' in o)) return payload
  const out: Record<string, unknown> = { ...o }
  for (const k of PAGE_NUMERIC_KEYS) {
    const v = out[k]
    if (typeof v === 'string' && v.trim() !== '' && Number.isFinite(Number(v))) {
      out[k] = Number(v)
    }
  }
  return out as T
}

// ===== P0-2: 监控指标数值归一 =====
// framework4j-web 契约: Long 统一序列化为字符串. 监控载荷的 total_requests / error_count
// (Long) 以 "0" 形式到达前端, 直接 `+` 求和会退化为字符串拼接 (0 + "0" => "0" 再 + "0" => "00",
// 12 条路由即得 13 个 0). 对监控形状载荷统一 Number() 化.
// 注意: timestamp 故意不在归一列表 —— 后端 MonitorController 以 ISO-8601 字符串输出
// (Instant.toString()), 前端 new Date(iso) 直解; Number 化反而得 NaN.
export const METRIC_NUMERIC_KEYS = ['total_requests', 'error_count', 'error_rate', 'active_connections'] as const

export function normalizeNumericFields<T>(payload: T, keys: readonly string[] = METRIC_NUMERIC_KEYS): T {
  if (Array.isArray(payload)) {
    return payload.map((item) => normalizeNumericFields(item, keys)) as unknown as T
  }
  if (!payload || typeof payload !== 'object') return payload
  const o = payload as Record<string, unknown>
  // 形状门禁 (同 normalizePagination 风格): 仅处理监控指标形状的载荷 —
  //   a) /monitor/routes/status 列表项: 对象上出现任一指标键;
  //   b) /monitor/routes/{id}/metrics: 容器对象带 data_points 数组.
  // 其余载荷原样透传, 不做任何改写.
  const isMetricShape = keys.some((k) => k in o) || Array.isArray(o.data_points)
  if (!isMetricShape) return payload
  const out: Record<string, unknown> = { ...o }
  for (const k of keys) {
    const v = out[k]
    if (typeof v === 'string' && v.trim() !== '' && Number.isFinite(Number(v))) {
      out[k] = Number(v)
    }
  }
  // metrics 容器: 递归归一时序点 (timestamp 保持 ISO 字符串, 交由 new Date() 直解)
  if (Array.isArray(out.data_points)) {
    out.data_points = (out.data_points as unknown[]).map((it) => normalizeNumericFields(it, keys))
  }
  return out as T
}

/**
 * Map BusinessError.errors[] to a field→message record for el-form integration.
 * Returns {} for non-BusinessError or when no field errors are present.
 */
export function mapFieldErrors(err: unknown): Record<string, string> {
  if (!(err instanceof BusinessError) || !err.errors) return {}
  const out: Record<string, string> = {}
  for (const e of err.errors) {
    if (e.field) out[e.field] = e.message
  }
  return out
}

export const http: AxiosInstance = axios.create({
  baseURL: '/',
  timeout: 30_000,
  headers: { 'Content-Type': 'application/json' }
})

const WRITE_METHODS = new Set(['post', 'put', 'patch', 'delete'])

let _onTokenRefresh: (() => Promise<string | null>) | null = null

/** Register a token refresh callback (called by auth store to avoid circular deps). */
export function setOnTokenRefresh(fn: (() => Promise<string | null>) | null) {
  _onTokenRefresh = fn
}

let _isRefreshing = false
let _refreshPromise: Promise<string | null> | null = null

/** refresh 端点路径：其自身的 401 不得再进刷新流程（见下方拦截器内注释） */
const REFRESH_PATH = '/v1/auth/refresh'

// ===== S13-U1：刷新失败的瞬时/确定性区分与退避重试 =====
// 现状痛点（2026-11-25 实拍）：后端偶发瞬时故障（HTTP 500 / 信封 10001 系统繁忙）时，
// 用户被直接登出、表单内容全丢。裁决：
//  - 瞬时故障（5xx / 网络错误与超时 / 非鉴权类业务码如 10001）→ 重试，最多再加 2 次，
//    退避约 800ms / 1600ms；期间保持单飞（并发 401 共享同一次刷新周期，见 runRefreshCycle）。
//  - 确定性鉴权失败（刷新请求本身 401 / 10200 未登录 / 10201 已过期 / 10205 他处登录）
//    → 维持现状立即登出，不重试空耗。
//  - 重试耗尽才登出；登出前不在登录页 → 置 KICKED_KEY（Login 页消费成可见提示）。
/** 确定性鉴权失败的业务码集合（命中即不重试） */
export const AUTH_REFRESH_FAILURE_CODES = [10200, 10201, 10205]
/** 瞬时失败重试退避（ms）：第 1 次失败后 ~800ms 重试，再 ~1600ms 重试最后一次 */
export const REFRESH_RETRY_DELAYS_MS = [800, 1600]
/** 被登出原因旗标（sessionStorage）：Login 页挂载时消费成可见提示，用后即清 */
export const KICKED_KEY = 'gw4j_kicked'

const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms))

/** 刷新失败分类：确定性鉴权失败（不重试）/ 其余一律按瞬时故障重试 */
function isDeterministicAuthFailure(err: unknown): boolean {
  if (err instanceof BusinessError) return AUTH_REFRESH_FAILURE_CODES.includes(err.code)
  // 无信封裸 HTTP 401（拦截器兜底 Error 上挂 status）：同为鉴权类失败
  return (err as { status?: number } | null)?.status === 401
}

/**
 * S13-U1（主 agent 审查补充）：刷新类调用的统一重试外壳 —— 拦截器的刷新周期与
 * store/auth.ts 的 init() 会话恢复【共用同一份分类与退避】，不复制第二份。
 * fn 成功返回非 null 即透传；fn 返回 null（如无存量 refresh token）按确定性失败处理；
 * 抛错按 isDeterministicAuthFailure 分类：确定性 → 立即放弃；瞬时（HTTP 5xx / 网络错误
 * 与超时 / 非鉴权类业务码如 10001）→ 退避 REFRESH_RETRY_DELAYS_MS 重试；耗尽返回 null
 * （不抛），由调用方决定登出口径。
 */
export async function withRefreshRetry<T>(fn: () => Promise<T | null>): Promise<T | null> {
  for (let attempt = 0; ; attempt++) {
    try {
      const r = await fn()
      if (r == null) return null
      return r
    } catch (e) {
      const exhausted = attempt >= REFRESH_RETRY_DELAYS_MS.length
      if (exhausted || isDeterministicAuthFailure(e)) return null
      await sleep(REFRESH_RETRY_DELAYS_MS[attempt])
    }
  }
}

/**
 * 一次完整刷新周期：首发 + 至多 2 次退避重试。任何时刻只有一个周期在飞
 * （tryRefreshToken 的 _refreshPromise 单飞去重），并发 401 全部等待同一个周期，
 * 周期内部的重试不会放大成 N 份。回调契约（store/auth.ts）：成功返回新 token，
 * 失败抛错（原「吞错返 null」契约随本票改为上抛以便分类）；返回 null = 无存量
 * refresh token，按确定性失败处理。耗尽 / 确定性失败 → resolve null（调用方登出）。
 */
async function runRefreshCycle(): Promise<string | null> {
  if (!_onTokenRefresh) return null
  const fn = _onTokenRefresh
  return withRefreshRetry(() => fn())
}

async function tryRefreshToken(): Promise<string | null> {
  if (_isRefreshing && _refreshPromise) return _refreshPromise
  _isRefreshing = true
  _refreshPromise = runRefreshCycle().finally(() => {
    _isRefreshing = false
    _refreshPromise = null
  })
  return _refreshPromise
}

/** S13-U1（主 agent 审查补充）：不在登录页时置「被登出」可见提示旗标；导航交给调用方
 * （拦截器 location.href 硬跳 / 路由守卫按 isLogin 走 SPA 重定向），旗标由 Login 页消费。 */
export function markKickedIfNotOnLogin() {
  if (location.pathname.startsWith('/login')) return
  try {
    sessionStorage.setItem(KICKED_KEY, '1')
  } catch { /* 隐私模式等场景静默 */ }
}

/** 登出兜底：清 token；不在登录页时置可见提示旗标并跳登录页 */
function logoutToLogin() {
  setToken(null)
  markKickedIfNotOnLogin()
  if (!location.pathname.startsWith('/login')) {
    location.href = '/login'
  }
}

http.interceptors.request.use((cfg: InternalAxiosRequestConfig) => {
  const tok = getToken()
  if (tok) cfg.headers.set('Authorization', `Bearer ${tok}`)
  cfg.headers.set('X-Trace-Id', crypto.randomUUID())
  if (WRITE_METHODS.has(cfg.method?.toLowerCase() ?? '')) {
    cfg.headers.set('Idempotency-Key', crypto.randomUUID())
  }
  return cfg
})

http.interceptors.response.use(
  (r) => {
    // 响应归一层: 对分页形状的载荷 (data 内或根上) 把 total/size/current/pages 归一为 number
    const body = r?.data
    if (body && typeof body === 'object') {
      const b = body as Record<string, unknown>
      if ('data' in b) b.data = normalizePagination(b.data)
      else if ('records' in b) return normalizePagination(body)
    }
    return body
  },
  async (err) => {
    const originalConfig = err?.config
    // refresh 请求自身的 401 绝不能再触发 tryRefreshToken：并发去重返回的
    // _refreshPromise 正是等待「本次请求结果」的那个 promise，重入等于 await 自己
    // → 永久死锁（实测：存量失效 refresh token 时路由守卫卡死在 await init()，
    // 页面空白、token 不清、无跳转、无任何报错）。失败走下方统一 401 兜底即可。
    const isRefreshCall = originalConfig?.url === REFRESH_PATH
    if (err?.response?.status === 401 && originalConfig && !originalConfig._retried && !isRefreshCall) {
      const newToken = await tryRefreshToken()
      if (newToken) {
        originalConfig._retried = true
        originalConfig.headers.set('Authorization', `Bearer ${newToken}`)
        return http.request(originalConfig)
      }
      logoutToLogin()
    }
    const status: number = err?.response?.status ?? 0
    const data = err?.response?.data
    if (data && typeof data === 'object' && 'code' in data && (data.code ?? 0) !== 0) {
      return Promise.reject(
        new BusinessError(data.code ?? -1, toDisplayMessage(data.code, data.message, GENERIC_ERROR_MESSAGE), data.retry_after, data.error)
      )
    }
    // HTTP 层错误 (无业务信封): 5xx 或原始报文特征 → 兜底文案, 不透出原始报文
    const rawMsg = (typeof data?.message === 'string' && data.message) || err?.message || 'Request failed'
    const msg = status >= 500 || RAW_MESSAGE_PATTERN.test(rawMsg) ? GENERIC_ERROR_MESSAGE : rawMsg
    // S13-U1：无信封错误上挂 status（刷新失败分类需要识别裸 401；对既有 reject 形态零改动）
    const plain = new Error(msg)
    if (status) (plain as Error & { status?: number }).status = status
    return Promise.reject(plain)
  }
)

/**
 * Gateway4j 信封响应：{ code, message, data, ... }
 * code === 0 视为成功；这里把 data 解包为 resolved value，非 0 抛 BusinessError
 */
export async function envelope<T = unknown>(p: Promise<unknown>): Promise<T> {
  const r = (await p) as { code?: number; data?: T; message?: string; retry_after?: number; error?: FieldError[] }
  if (r && typeof r === 'object' && 'code' in r) {
    if ((r.code ?? 0) !== 0) {
      throw new BusinessError(r.code ?? -1, toDisplayMessage(r.code, r.message, GENERIC_ERROR_MESSAGE), r.retry_after, r.error)
    }
    return normalizeNumericFields(normalizePagination(r.data)) as T
  }
  // 无信封载荷: 分页形状时归一分页元数据, 监控形状时归一指标数值 (其余原样透传)
  return normalizeNumericFields(normalizePagination(r)) as T
}
