import { execFileSync } from 'child_process'
import { test as base, expect, type Locator, type Page } from '@playwright/test'
import * as fs from 'fs'
import * as path from 'path'
import { fileURLToPath } from 'node:url'
import { redactSecrets } from './redact.ts'

// ═══════════════════════════════════════════════════════════════════════════
// 报告目录解析（S8-4d：根治 REPORT_ROOT 硬编码的复发风险）
//
// 事故背景：b2c819c（2026-11-03）起 REPORT_ROOT 硬编码 test-report/2026-11-02-01，
// 11-09 P4e 迭代跑批把新产物灌进已提交的历史存档（149 个 tracked 文件被覆写污染）。
// 此后规则改为：每个报告周期开新目录，历史存档永不覆写——
//   1. GW_REPORT_DIR 显式指定 → 原样采用（刻意续跑已入库目录的唯一入口，git 跟踪时仅告警）
//   2. GW_REPORT_SLUG 指定   → test-report/<YYYY-MM-DD>-<slug>
//   3. 均未指定              → test-report/<YYYY-MM-DD>-NN（NN 取当天第一个未占用序号，沿用历史命名惯例）
// 且推导（非显式）出的目录若已被 git 跟踪 → fail-fast，杜绝再次灌历史存档。
//
// 锚定用 import.meta.url（本文件位置）而非 process.cwd()：playwright.gateway.config.ts
// 也 import 本常量，两者必须与 cwd 无关地落到同一个仓库根 test-report/ 下。
// ═══════════════════════════════════════════════════════════════════════════

const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')

/** 当天日期戳 YYYY-MM-DD（本地时区） */
function todayStamp(): string {
  const d = new Date()
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`
}

/** best-effort 探测仓库根相对路径是否已被 git 跟踪（= 含提交历史）；非 git 环境返回 false（护栏失效但不阻断） */
function isGitTracked(relFromRepoRoot: string): boolean {
  try {
    const out = execFileSync('git', ['ls-files', '--', relFromRepoRoot], {
      cwd: REPO_ROOT,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
    return out.trim().length > 0
  } catch {
    return false
  }
}

function resolveReportRoot(): string {
  const envDir = process.env.GW_REPORT_DIR?.trim()
  if (envDir) {
    const root = path.isAbsolute(envDir) ? envDir : path.resolve(REPO_ROOT, envDir)
    if (isGitTracked(path.relative(REPO_ROOT, root))) {
      console.warn(
        `[gateway4j-e2e] GW_REPORT_DIR=${envDir} 指向已入库（git 跟踪）的报告目录，视为刻意续跑、放行。`
      )
    }
    return root
  }
  const day = todayStamp()
  const slug = process.env.GW_REPORT_SLUG?.trim()
  if (slug && (!/^[A-Za-z0-9._-]+$/.test(slug) || slug.includes('..'))) {
    // 防目录穿越：含 / 或 .. 的 slug 经 path.join 归一化后可把产物写出 test-report/、
    // 甚至落进历史存档（正是本护栏要堵死的洞），直接 fail-fast。
    throw new Error(
      `[gateway4j-e2e] GW_REPORT_SLUG 只允许 [A-Za-z0-9._-] 且不得含 ".."，收到：${slug}`
    )
  }
  let name = slug ? `${day}-${slug}` : ''
  if (!name) {
    for (let n = 1; ; n++) {
      const candidate = `${day}-${String(n).padStart(2, '0')}`
      if (!fs.existsSync(path.join(REPO_ROOT, 'test-report', candidate))) {
        name = candidate
        break
      }
    }
  }
  if (isGitTracked(`test-report/${name}`)) {
    throw new Error(
      `[gateway4j-e2e] fail-fast：报告目录 test-report/${name} 已含提交历史（git 跟踪），` +
        `拒绝覆写历史存档（2026-11-09 覆写事故防护）。请显式指定 GW_REPORT_DIR 续跑，或换 GW_REPORT_SLUG 开新目录。`
    )
  }
  return path.join(REPO_ROOT, 'test-report', name)
}

/** 报告根目录：默认按当天日期推导（test-report/<YYYY-MM-DD>-NN，同一目录不会被重复选中），GW_REPORT_DIR / GW_REPORT_SLUG 可显式指定；与 playwright.regression.config.ts / playwright.gateway.config.ts 的 json reporter 输出同源 */
export const REPORT_ROOT = resolveReportRoot()
export const SHOT_ROOT = path.join(REPORT_ROOT, 'screenshots')

export const CREDENTIALS = { username: 'admin', password: 'admin123' }

/** 业务线编号 → 目录名 */
export const LINES = {
  auth: '01-auth',
  dashboard: '02-dashboard',
  routes: '03-routes',
  canvas: '04-canvas',
  importExport: '05-import-export',
  plugins: '06-plugins',
  users: '07-users',
  roles: '08-roles',
  settings: '09-settings',
  theme: '10-theme',
  /** S12-8a：路由 SCG 批量创建（/v2/routes/new ScgRoutesForm 主链路） */
  scg: '12-scg-routes',
  /** S28-P：路由拓扑 / 总览拓扑钉（U1 时间 / U2 标签 / U3 拖动 / U4b「＋」菜单与页内新建窗体） */
  topo: '13-route-topology',
} as const

export type LineKey = keyof typeof LINES

/** 诊断信息：控制台错误、未捕获异常、失败的网络请求 */
export interface Diagnostics {
  consoleErrors: string[]
  pageErrors: string[]
  failedRequests: string[]
  httpErrors: string[]
  /** 全部后端 API 调用（METHOD URL -> status），用于证明"操作是否真的发出去了" */
  apiCalls: string[]
}

export interface RegressionFixtures {
  diag: Diagnostics
  /** 截图并记录到业务线目录 */
  shot: (line: LineKey, name: string, fullPage?: boolean) => Promise<string>
}

export const test = base.extend<RegressionFixtures>({
  diag: async ({ page }, use) => {
    const d: Diagnostics = { consoleErrors: [], pageErrors: [], failedRequests: [], httpErrors: [], apiCalls: [] }
    page.on('console', (msg) => {
      if (msg.type() === 'error') d.consoleErrors.push(msg.text())
    })
    page.on('pageerror', (err) => d.pageErrors.push(String(err)))
    page.on('requestfailed', (req) => {
      const f = req.failure()
      d.failedRequests.push(`${req.method()} ${req.url()} :: ${f ? f.errorText : 'unknown'}`)
    })
    page.on('response', (res) => {
      const u = res.url()
      if (u.includes('/v1/')) d.apiCalls.push(`${res.status()} ${res.request().method()} ${u.replace(/^https?:\/\/[^/]+/, '')}`)
      if (res.status() >= 400) d.httpErrors.push(`${res.status()} ${res.request().method()} ${res.url()}`)
    })
    await use(d)
  },

  shot: async ({ page, diag }, use, testInfo) => {
    const shot = async (line: LineKey, name: string, fullPage = false) => {
      const dir = path.join(SHOT_ROOT, LINES[line])
      fs.mkdirSync(dir, { recursive: true })
      const file = path.join(dir, `${name}.png`)
      // 必要冷却（截图稳定）：等渲染帧落定再截证据图，避免入场动画/骨架屏半程成像。
      // 截图前没有可锚定的 DOM 条件（本助手服务任意页面的通用取证），不能用 toBeVisible。
      await page.waitForTimeout(400)
      await page.screenshot({ path: file, fullPage })
      return file
    }
    await use(shot)

    // —— 失败时自动补全证据（整页截图 + 诊断日志）——
    if (testInfo.status !== testInfo.expectedStatus) {
      const line = lineFromTitle(testInfo.title)
      const dir = path.join(SHOT_ROOT, LINES[line])
      fs.mkdirSync(dir, { recursive: true })
      const slug = testInfo.title.replace(/[^\w一-龥.-]+/g, '_').slice(0, 80)
      await page.screenshot({ path: path.join(dir, `${slug}__FAIL.png`), fullPage: true }).catch(() => {})
      writeEvidence(line, `${slug}__FAIL`, diag, `失败断言详情见 playwright error-context / results.json`)
    }
  },
})

/** 从用例标题推导业务线目录：优先取 "BL-0N"（describe 前缀），回退到用例编号 "0N-xx" */
function lineFromTitle(title: string): LineKey {
  const map: Record<string, LineKey> = {
    '1': 'auth', '2': 'dashboard', '3': 'routes', '4': 'canvas',
    '5': 'importExport', '6': 'plugins', '7': 'users', '8': 'roles', '9': 'settings',
    '10': 'theme', '12': 'scg', '13': 'topo',
  }
  const byDescribe = title.match(/BL-0(\d{1,2})/)
  if (byDescribe) return map[byDescribe[1]] ?? 'auth'
  const byCase = title.match(/(?:^|\D)0?(\d{1,2})-\d\d/)
  if (byCase) return map[byCase[1]] ?? 'auth'
  return 'auth'
}

export { expect }

/** 生成不重复的测试用名称 */
export function uniq(prefix: string) {
  return `${prefix}_${Date.now().toString(36)}${Math.floor(Math.random() * 1000)}`
}

/** 通过 el-form-item 标签文本定位表单控件（Element Plus 的 label-for 关联不稳定） */
export function formField(page: Page, label: string, tag: 'input' | 'textarea' = 'input') {
  return page
    .locator('.el-form-item')
    .filter({ has: page.locator('label', { hasText: label }) })
    .locator(tag)
    .first()
}

// ═══════════════════════════════════════════════════════════════════════════
// S21-F10：管理 API 写限流的感知退避（@RateLimit → HTTP 429 + 信封 10500 + Retry-After）
//
// 背景：S21-F9 固定等待 90→7 后套件提速，全量回归第二轮里写端点（POST /v1/routes
// 30/min/IP 等）被前后用例连打打满，03-17 向导提交拿到 429 直接断言失败（alert 原文
// 「路由创建失败: 请求过于频繁，请 47 秒后重试」）。限流是产品安全特性不能动，套件侧
// 的正确姿势是**条件驱动退避**：等待多久由服务端告知的窗口剩余秒数决定，不是固定等待
// （S21「固定等待清零」口径不破——等待量是响应的条件函数）。
//
// 秒数来源优先级：Retry-After 响应头 → 信封 message「请 N 秒后重试」→ 兜底 5s。
// 实测（2026-12-04 /tmp/s21-f10/red-rate-limit.mjs storm）：POST /v1/routes × 35 →
// 30 成功 + 5×HTTP 429（code 10500，Retry-After=60，message「请求过于频繁，请 60 秒后重试」）。
// ═══════════════════════════════════════════════════════════════════════════

const CODE_RATE_LIMIT = 10500
/** 命中限流后的最大重试次数（不含首次） */
const RATE_LIMIT_RETRIES = 3
/** 服务端既没给 Retry-After 也没给可解析 message 时的兜底退避秒数 */
const RATE_LIMIT_FALLBACK_SECONDS = 5

/** 从 Retry-After 头 / 信封 message 解析服务端告知的「N 秒后重试」；都拿不到兜底 5s */
export function parseRateLimitSeconds(input: { retryAfterHeader?: unknown; message?: unknown }): number {
  const h = Number(input.retryAfterHeader)
  if (Number.isFinite(h) && h > 0) return Math.ceil(h)
  const m = typeof input.message === 'string' ? input.message : ''
  const hit = /请\s*(\d+)\s*秒后重试/.exec(m)
  if (hit) return Number(hit[1])
  return RATE_LIMIT_FALLBACK_SECONDS
}

/** HTTP 429 或信封 code 10500（TOO_MANY_REQUESTS）即视为限流命中 */
function isRateLimited(res: { status: number; payload: unknown }): boolean {
  return (
    res.status === 429 ||
    (res.payload !== null && typeof res.payload === 'object' && Number((res.payload as any).code) === CODE_RATE_LIMIT)
  )
}

/** apiCall 的单次 HTTP 往返（多带一个 Retry-After 头）；退避循环在外层，evaluate 内不做业务 */
async function rawApiCall(
  page: Page,
  method: string,
  url: string,
  body?: unknown
): Promise<{ status: number; ok: boolean; payload: any; retryAfter: string | null }> {
  return page.evaluate(
    async ({ method, url, body }) => {
      const tok = localStorage.getItem('gw4j_token')
      const res = await fetch(url, {
        method,
        headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + tok },
        body: body === undefined ? undefined : JSON.stringify(body),
      })
      let payload: any = null
      const text = await res.text()
      try { payload = JSON.parse(text) } catch { payload = text }
      return { status: res.status, ok: res.ok, payload, retryAfter: res.headers.get('Retry-After') }
    },
    { method, url, body }
  )
}

/**
 * 在已登录的浏览器上下文里直接调用同源后端 API（用于把"UI 缺陷"与"后端能力缺陷"区分开）。
 * S21-F10：命中写限流（429 / 10500）时按服务端告知的秒数退避后重试，最多 3 次——
 * 这是服务端告知的条件驱动退避，不是固定等待；重试耗尽仍 429 则带「限流未释放」原样抛出。
 */
export async function apiCall(
  page: Page,
  method: string,
  url: string,
  body?: unknown
): Promise<{ status: number; ok: boolean; payload: any }> {
  for (let attempt = 0; ; attempt++) {
    const res = await rawApiCall(page, method, url, body)
    if (!isRateLimited(res)) return { status: res.status, ok: res.ok, payload: res.payload }
    const seconds = parseRateLimitSeconds({ retryAfterHeader: res.retryAfter, message: (res.payload as any)?.message })
    if (attempt >= RATE_LIMIT_RETRIES) {
      throw new Error(
        `[apiCall] 限流未释放：${method} ${url} 按服务端告知的 ${seconds}s 退避重试 ${RATE_LIMIT_RETRIES} 次仍 429/10500 — ` +
          JSON.stringify(res.payload).slice(0, 200)
      )
    }
    // 服务端告知的退避（窗口真实剩余时间 + 500ms 余量），条件驱动而非固定等待
    await page.waitForTimeout(seconds * 1000 + 500)
  }
}

/** 写入测试证据（诊断信息）到文件 */
export function writeEvidence(line: LineKey, name: string, diag: Diagnostics, extra?: string) {
  const dir = path.join(SHOT_ROOT, LINES[line])
  fs.mkdirSync(dir, { recursive: true })
  const file = path.join(dir, `${name}.log.txt`)
  const body = [
    `用例: ${name}`,
    `时间: ${new Date().toISOString()}`,
    '',
    '--- Console Errors ---',
    diag.consoleErrors.length ? diag.consoleErrors.join('\n') : '(无)',
    '',
    '--- Page Errors (未捕获异常) ---',
    diag.pageErrors.length ? diag.pageErrors.join('\n') : '(无)',
    '',
    '--- Failed Requests (网络失败) ---',
    diag.failedRequests.length ? diag.failedRequests.join('\n') : '(无)',
    '',
    '--- HTTP >= 400 ---',
    diag.httpErrors.length ? diag.httpErrors.join('\n') : '(无)',
    '',
    '--- 后端 API 调用记录 (status METHOD path) ---',
    diag.apiCalls.length ? diag.apiCalls.join('\n') : '(无)',
    extra ? `\n--- Extra ---\n${extra}` : '',
  ].join('\n')
  // S18-E1 证据脱敏：console error / 失败请求里常带 SSE URL 的 ?token=<JWT>
  // （S18-B6 gitleaks 全历史扫描 291 条命中的写入源头），落盘前逐行过 redactSecrets。
  // 规则与幂等性见 redact.ts / redact.test.ts；extra 内嵌的多行文案一并覆盖。
  const safe = body.split('\n').map((l) => redactSecrets(l)).join('\n')
  fs.writeFileSync(file, safe, 'utf8')
  return file
}

/** 统一的"步骤"封装：执行 -> 截图 -> 记录诊断；失败时抛错并保留证据 */
export async function step<T>(
  page: Page,
  line: LineKey,
  name: string,
  fn: () => Promise<T>,
  opts: { fullPage?: boolean } = {}
): Promise<T> {
  try {
    const r = await fn()
    await page.screenshot({ path: path.join(ensureDir(line), `${name}.png`), fullPage: opts.fullPage ?? false })
    return r
  } catch (e) {
    await page.screenshot({ path: path.join(ensureDir(line), `${name}-FAIL.png`), fullPage: true }).catch(() => {})
    throw e
  }
}

function ensureDir(line: LineKey) {
  const dir = path.join(SHOT_ROOT, LINES[line])
  fs.mkdirSync(dir, { recursive: true })
  return dir
}

// ═══════════════════════════════════════════════════════════════════════════
// v2 专属助手（P4e 迁移步 1 新增）—— 只增不改：上方旧助手原样保留。
// REPORT_ROOT 自 S8-4d 起动态解析（默认 test-report/<YYYY-MM-DD>-NN，规则见文件头），
// 与 playwright.regression.config.ts / playwright.gateway.config.ts 的 json reporter 输出同源。
// ═══════════════════════════════════════════════════════════════════════════

/**
 * v2 登录：机制同 login()（UI 登录 admin/admin123 + 登录接口 10 次/分钟/IP 限流的
 * 25s×3 重试），但带 ?redirect= 参数 —— Login.vue:70 读 query.redirect 登录后跳转，
 * v2 默认落 /v2/overview。token 仍写 localStorage['gw4j_token']（v2 共享 auth store），
 * apiCall() 在 v2 页面上原样可用。
 */
export async function loginV2(page: Page, redirect = '/v2/routes/topology') {
  await page.goto(`/login?redirect=${redirect}`)
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible({ timeout: 20_000 })
  await page.locator('input').first().fill(CREDENTIALS.username)
  await page.locator('input[type="password"]').first().fill(CREDENTIALS.password)
  // 锚定到主机后的路径（https?://host/redirect$）：goto 的 /login?redirect=/v2/... 本身
  // 就含 redirect 子串，若用裸子串正则会立即误匹配、429 重试期间提前放行（2026-11-09 实锤）
  const urlRe = new RegExp(`https?://[^/]+${redirect.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}$`)
  for (let attempt = 1; ; attempt++) {
    try {
      await Promise.all([
        page.waitForURL(urlRe, { timeout: 30_000 }),
        page.getByRole('button', { name: '登录', exact: true }).click(),
      ])
      break
    } catch (e) {
      if (attempt >= 3) throw e
      // 必要冷却（后端限流窗口）：登录接口 @RateLimit(10/min/IP) 命中 429 后必须
      // 退出当前分钟窗口再试，25s 退避是该限流的最短可用间隔（同 01-13 口径）。
      await page.waitForTimeout(25_000)
    }
  }
  // 登录跳转完成的显式条件：v2 壳渲染即代表路由守卫放行、页面就绪。
  // 不要用 networkidle：v2 持有 SSE 长连接，networkidle 永远等不到。
  await expect(page.locator('.v2-shell')).toBeVisible({ timeout: 20_000 })
}

/**
 * v2 语义表格行定位。v2 行级 DOM 契约：行 testid 落在 <tr>，形如
 * usr-row-42 / rol-row-3。传纯数字按行 id 精确匹配；传其他文本按行内内容过滤
 * （如用户名 'admin'）。
 */
export function v2Row(page: Page, testidPrefix: string, idOrText: string | number) {
  const p = String(idOrText)
  return /^\d+$/.test(p)
    ? page.locator(`[data-testid="${testidPrefix}-row-${p}"]`)
    : page.locator(`[data-testid^="${testidPrefix}-row-"]`).filter({ hasText: p })
}

/**
 * v2 行内动作按钮：testid 形如 usr-action-edit-7 / rol-action-perm-2（动作名带 -{id} 后缀）。
 * prefix 传行前缀（如 'usr'），name 传动作名（如 'edit'）；id 传行 id 可精确定位单行按钮。
 */
export function v2RowAction(page: Page, testidPrefix: string, name: string, id?: string | number) {
  return id === undefined
    ? page.locator(`[data-testid^="${testidPrefix}-action-${name}-"]`)
    : page.locator(`[data-testid="${testidPrefix}-action-${name}-${id}"]`)
}

/**
 * v2 页内 toast 反馈定位（a11y live region 镜像，页面常驻渲染于页脚）：
 * testid 形如 usr-toast-success / rol-toast-error / set-toast-success。
 * prefix 传业务页前缀含连字符（'usr-' / 'rol-' / 'set-'），kind 为 'success' | 'error'。
 */
export function v2Toast(page: Page, kind: 'success' | 'error', prefix = '') {
  return page.locator(`[data-testid="${prefix}toast-${kind}"]`)
}

/** v2 确认弹窗（useFcConfirm → FcConfirm → FcDialog.fc-confirm-dialog）的「确认」按钮 */
export function v2Confirm(page: Page) {
  return page.locator('.fc-dialog.fc-confirm-dialog:visible').getByRole('button', { name: '确认' })
}

/** v2 确认弹窗的「取消」按钮 */
export function v2Cancel(page: Page) {
  return page.locator('.fc-dialog.fc-confirm-dialog:visible').getByRole('button', { name: '取消' })
}

/**
 * v2 发布流：发布不再是弹窗，而是独立页 /v2/publish/:id —— 填变更说明
 * pub-desc-input（必填 1~200 字，为空则 pub-publish-btn disabled）后点 pub-publish-btn。
 * 供步 3（03-routes / 04-canvas）迁移发布类用例使用。
 */
export async function confirmPublishV2(page: Page, text = 'e2e 自动化发布验证') {
  const input = page.locator('[data-testid="pub-desc-input"]')
  await input.waitFor({ state: 'visible', timeout: 15_000 })
  await input.fill(text)
  await page.locator('[data-testid="pub-publish-btn"]').click()
}

// ═══════════════════════════════════════════════════════════════════════════
// S21-F10：UI 提交的限流感知退避（与 apiCall 同口径：服务端告知的条件驱动退避，
// 不是固定等待）。适用「创建」向导/表单的提交按钮——组件契约：submit 起点清空
// 错误条（wizard-error / scg-submit-error / usr-action-error 均 v-if 渲染），
// 失败停留原页可重试（Wizard.vue「创建失败错误条（可重试）」注释即此契约）。
// ═══════════════════════════════════════════════════════════════════════════

export interface SubmitRateLimitOptions {
  /** 提交按钮（写操作触发器） */
  submit: Locator
  /** 成功条件（断言式：URL 变化 / 成功 toast / 目标元素可见）。纯条件检查，可安全重复求值 */
  onSuccess: () => Promise<void>
  /** 提交失败错误条（role=alert：wizard-error / scg-submit-error / usr-action-error） */
  errorLocator: Locator
  /** 命中限流后的最大重试次数（默认 3，同 apiCall 口径） */
  maxRateRetries?: number
  /** 单次「点击 → 出结果」的竞速窗口（默认 20s；429 错误条秒现，远用不满） */
  settleTimeout?: number
}

/** 错误条文本里的限流特征（信封 message / 组件拼接文案都含其一） */
const RATE_TEXT_RE = /过于频繁|请\s*\d+\s*秒后重试|\b429\b/

/**
 * 点提交 → 竞速等「成功条件」与「限流错误条」→ 命中限流则解析服务端告知秒数、
 * 等待、再点提交，最多 maxRateRetries 次（默认 3），仍 429 则带「限流未释放」抛出。
 * 非限流的业务失败（如重名 10100）不退避、如实上抛。
 */
export async function submitWithRateLimitBackoff(page: Page, opts: SubmitRateLimitOptions): Promise<void> {
  const settle = opts.settleTimeout ?? 20_000
  const maxRetries = opts.maxRateRetries ?? RATE_LIMIT_RETRIES
  let lastRateText = ''
  for (let attempt = 0; ; attempt++) {
    await opts.submit.click()
    const rateText = await raceSubmitOutcome(page, opts, settle, lastRateText)
    if (rateText === null) return
    const seconds = parseRateLimitSeconds({ message: rateText })
    if (attempt >= maxRetries) {
      throw new Error(
        `[submitWithRateLimitBackoff] 限流未释放：点提交 ${attempt + 1} 次、按服务端告知的 ` +
          `${seconds}s 退避重试 ${maxRetries} 次仍命中 429 —— 最后错误条: ${rateText}`
      )
    }
    lastRateText = rateText
    // 服务端告知的退避（窗口真实剩余时间 + 500ms 余量），条件驱动而非固定等待
    await page.waitForTimeout(seconds * 1000 + 500)
  }
}

/**
 * 竞速「成功条件 vs 限流错误条」。返回 null=成功；string=限流文案（交给上层退避）；
 * 非限流业务失败 / 双超时 → 抛真实错误。错误条在 submit 起点被组件清空、响应到达后
 * 重现，故与上一轮同文本视为陈旧残影、不计命中。
 */
async function raceSubmitOutcome(
  page: Page,
  opts: SubmitRateLimitOptions,
  settle: number,
  ignoreText: string
): Promise<string | null> {
  const readErrorText = async (): Promise<string> => {
    if (!(await opts.errorLocator.isVisible().catch(() => false))) return ''
    return (await opts.errorLocator.innerText().catch(() => '')).trim()
  }
  // 限流错误条轮询（200ms 步进；组件提交起点先清错误条，陈旧文本靠 ignoreText 兜底）
  const rateP = (async (): Promise<string> => {
    const deadline = Date.now() + settle
    while (Date.now() < deadline) {
      const t = await readErrorText()
      if (t && t !== ignoreText) {
        if (RATE_TEXT_RE.test(t)) return t
        // 非限流的业务失败（重名/参数校验等）：退避无意义，如实上抛
        throw new Error(`[submitWithRateLimitBackoff] 提交失败（非限流，不退避）: ${t}`)
      }
      await page.waitForTimeout(200)
    }
    return ''
  })()
  const successP = opts.onSuccess()
  successP.catch(() => {}) // 竞速败者的 rejection 不 orphan；真实错误在下方重断言时上抛
  const winner = await Promise.race([
    successP.then(() => 'success' as const, () => 'success-fail' as const),
    rateP.then((t) => ({ rate: t }), () => ({ rate: '' })),
  ])
  if (winner === 'success') return null
  // 败者终局裁定：错误条此刻有新限流文案 → 走退避；否则把成功条件再断言一次（抛真实错误）
  const t = await readErrorText()
  if (t && t !== ignoreText && RATE_TEXT_RE.test(t)) return t
  await opts.onSuccess()
  return null
}
