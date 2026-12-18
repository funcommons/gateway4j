/**
 * S15-1 E2E 套件自清理 —— globalTeardown（契约 docs/archive/ui-v2/实施契约.md §13 S15-1）。
 *
 * 独立职责（无浏览器会话，自己用全局 fetch 登录 admin-boot 9301，不走 9302 vite 代理）：
 *   ① e2e_ 路由清理：GET /v1/routes（树，展平 + 深度标记）→ route_name 以 e2e_ 开头的
 *      PUBLISHED 先 POST /v1/routes/{id}/offline 再 DELETE /v1/routes/{id}。
 *      删除顺序取「祖先先删」（树深度升序）：分发父路由的 conditions 行以 target_route_id
 *      引用子路由，父行删除时级联删条件行，子行才解除「被其他分发路由引用」锁；
 *      叶子先删会被 RouteService.deleteRoute 的引用检查挡回。
 *   ② 快照差集清理（只删本轮新增）：globalSetup 已把跑前 id 集合写入
 *      REPORT_ROOT/snapshots-before.json；这里取跑后集合做差集后物理删除。
 *      后端核实（2026-12-02）：RouteController 只有 POST /v1/routes/import/snapshot 与
 *      POST /v1/routes/import/rollback，**没有快照 GET 列表与 DELETE 端点**，且
 *      rollback 是全表硬删重建、绝不许碰 —— 故 ② 只能走 SQL（票面已预案）。
 *   ③ 软删插件行物理清理（累计残留，非差集）。
 *   ③b S24 位置模型兜底：e2e_ 前缀插件名行的全部「位置行」（含 route_id IS NULL 的共享段
 *      位置——不随路由删除消失）与幸存 BUILTIN 夹具定义行一并物理清（见函数头注）。
 *   ④ S18-E1 证据兜底脱敏：REPORT_ROOT 下所有 *.txt / *.json 就地过 redactSecrets
 *     （writeEvidence 写入侧已逐行脱敏，此处兜住未来新增的写证据路径；见 redact.ts）。
 *
 * SQL 原句（docker exec -i pg-17 psql -U admin -d gateway4j -t -A -c；每次执行前必须
 * `docker ps --format '{{.Names}}'` 里恰有 pg-17，不在则跳过该步并 WARN）：
 *   ②跑后集合：  select id from gw_import_snapshot order by id
 *   ②物理删除：  delete from gw_import_snapshot where id in (<本轮新增 id 逗号分隔>)
 *   ③物理清理：  delete from gw_plugin where is_deleted=1 and starts_with(plugin_id,'e2e_')
 *
 * 安全边界（铁律）：
 *   - 绝不调用 POST /v1/routes/import/rollback（全表硬删重建）。
 *   - 只碰名字前缀 e2e_ 的路由行 / plugin_id 前缀 e2e_ 的软删插件行 / plugin_name 前缀 e2e_
 *     的插件行及其位置行 / snapshots-before.json 中不存在（=本轮新增）的快照 id，其它一律不删。
 *   - 基线文件缺失或 snapshot_ids=null（setup 没跑成 / pg 不可达）→ 快照步整体跳过。
 *
 * 登录重试口径（framework4j）：
 *   - code 10001（SYSTEM_BUSY 瞬时故障）：等 3s 重试，最多 5 次；
 *   - 登录限流：POST /v1/auth/login 带 @RateLimit(10/min/ip)，命中回 HTTP 429 + 信封
 *     code 10500（TOO_MANY_REQUESTS）→ 退避 15s 重试，最多 6 次；
 *   - 重试全失败（如限流不退）：照实 WARN，跳过路由清理，整体仍退出 0。
 *
 * 本文件任何异常只 console.warn，绝不抛出、绝不让跑批变红。
 */
import * as child_process from 'child_process'
import * as fs from 'fs'
import * as path from 'path'
import { REPORT_ROOT, CREDENTIALS } from './helpers'
import { redactSecrets } from './redact.ts'

const ADMIN_BASE = 'http://localhost:9301'
// PG 容器名：缺省 = 本机开发容器 pg-17；CI（ci.yml e2e job）经 GW_PG_CONTAINER 覆盖。
// 拿不到容器时按设计降级（WARN + 跳过对应清理步），绝不让跑批变红。
const PG_CONTAINER = process.env.GW_PG_CONTAINER || 'pg-17'
const PSQL_ARGS = ['exec', '-i', PG_CONTAINER, 'psql', '-U', 'admin', '-d', 'gateway4j', '-t', '-A', '-c']

const CODE_SYSTEM_BUSY = 10001
const CODE_RATE_LIMIT = 10500
const BUSY_RETRY_MAX = 5
const RATE_RETRY_MAX = 6

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

// ── pg-17 守卫 + SQL（只允许 select / 带 id 白名单的 delete / e2e_ 前缀物理清理）──

function pgContainerUp(): boolean {
  try {
    const out = child_process.execFileSync('docker', ['ps', '--format', '{{.Names}}'], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
    return out.split('\n').some((n) => n.trim() === PG_CONTAINER)
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] docker ps 探测失败（${PG_CONTAINER} 守卫按不可达处理）: ${e}`)
    return false
  }
}

/** 执行只读 SQL，失败返回 null（调用方跳过该步） */
function psqlSelect(sql: string): string | null {
  try {
    return child_process.execFileSync('docker', [...PSQL_ARGS, sql], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] SQL 失败（跳过该步）: ${sql}\n  ${e}`)
    return null
  }
}

/** 执行物理删除 SQL（只允许文件头注列出的两条），失败返回 false */
function psqlDelete(sql: string): boolean {
  try {
    child_process.execFileSync('docker', [...PSQL_ARGS, sql], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
    return true
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] SQL 失败（该步删除未生效）: ${sql}\n  ${e}`)
    return false
  }
}

// ── 登录（10001 重试 / 限流退避）──

async function loginToken(): Promise<string> {
  let busy = 0
  let limited = 0
  for (;;) {
    let res: Response
    let text = ''
    try {
      res = await fetch(`${ADMIN_BASE}/v1/auth/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ username: CREDENTIALS.username, password: CREDENTIALS.password }),
      })
      text = await res.text()
    } catch (e) {
      throw new Error(`登录请求失败（admin-boot ${ADMIN_BASE} 未启动或网络不可达）: ${e}`)
    }
    let payload: any = null
    try {
      payload = JSON.parse(text)
    } catch {
      /* 裸文本 / 空响应 */
    }
    const code: number = typeof payload?.code === 'number' ? payload.code : res.ok ? 0 : -1
    const token = payload?.data?.access_token ?? payload?.access_token
    if (res.ok && code === 0 && token) return String(token)

    if (code === CODE_SYSTEM_BUSY) {
      if (++busy > BUSY_RETRY_MAX) throw new Error(`登录持续返回 10001（系统繁忙），${BUSY_RETRY_MAX} 次重试后放弃`)
      console.warn(`[gateway4j-e2e][teardown] 登录 10001 瞬时故障，3s 后重试（${busy}/${BUSY_RETRY_MAX}）`)
      await sleep(3_000)
      continue
    }
    if (res.status === 429 || code === CODE_RATE_LIMIT) {
      if (++limited > RATE_RETRY_MAX) throw new Error(`登录持续被限流（10500），${RATE_RETRY_MAX} 次退避后放弃`)
      console.warn(`[gateway4j-e2e][teardown] 登录限流，15s 后重试（${limited}/${RATE_RETRY_MAX}）`)
      await sleep(15_000)
      continue
    }
    throw new Error(`登录失败：HTTP ${res.status} code=${code} body=${text.slice(0, 200)}`)
  }
}

// ── ① e2e_ 路由清理 ──

interface RouteNode {
  id?: string | number
  route_name?: string
  status?: string
  children?: RouteNode[]
}

interface FlatRoute {
  id: string
  name: string
  status: string
  depth: number
}

function flattenTree(nodes: RouteNode[], depth: number, out: FlatRoute[]): void {
  for (const n of nodes ?? []) {
    out.push({ id: String(n.id ?? ''), name: String(n.route_name ?? ''), status: String(n.status ?? ''), depth })
    if (Array.isArray(n.children)) flattenTree(n.children, depth + 1, out)
  }
}

/** 信封兼容：HTTP ok 且（无信封或 code=0）视为成功；offline/delete 的 data 无业务值，不按 data 取 */
function callOk(res: Response, payload: any): boolean {
  if (!res.ok) return false
  if (payload && typeof payload === 'object' && 'code' in payload) return Number(payload.code) === 0
  return true
}

async function apiCall(
  token: string,
  method: string,
  urlPath: string
): Promise<{ res: Response; payload: any }> {
  const res = await fetch(`${ADMIN_BASE}${urlPath}`, {
    method,
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
  })
  const text = await res.text()
  let payload: any = null
  try {
    payload = JSON.parse(text)
  } catch {
    /* 裸文本 */
  }
  return { res, payload }
}

async function cleanE2eRoutes(token: string): Promise<number> {
  const { res, payload } = await apiCall(token, 'GET', '/v1/routes')
  const tree = payload?.data ?? payload
  if (!res.ok || (payload && typeof payload === 'object' && 'code' in payload && Number(payload.code) !== 0) || !Array.isArray(tree)) {
    throw new Error(`GET /v1/routes 失败：HTTP ${res.status} body=${JSON.stringify(payload)?.slice(0, 200)}`)
  }
  const flat: FlatRoute[] = []
  flattenTree(tree, 0, flat)
  const mine = flat.filter((n) => /^\d+$/.test(n.id) && n.name.startsWith('e2e_'))
  mine.sort((a, b) => a.depth - b.depth) // 祖先先删（见文件头注①）

  let deleted = 0
  for (const r of mine) {
    try {
      if (r.status === 'PUBLISHED') {
        const off = await apiCall(token, 'POST', `/v1/routes/${r.id}/offline`)
        if (!callOk(off.res, off.payload)) {
          console.warn(`[gateway4j-e2e][teardown] 下线失败（继续尝试删除）: ${r.name} id=${r.id} HTTP ${off.res.status}`)
        }
      }
      const del = await apiCall(token, 'DELETE', `/v1/routes/${r.id}`)
      if (callOk(del.res, del.payload)) {
        deleted++
      } else {
        console.warn(
          `[gateway4j-e2e][teardown] 删除失败（不阻断）: ${r.name} id=${r.id} status=${r.status} HTTP ${del.res.status} body=${JSON.stringify(del.payload)?.slice(0, 150)}`
        )
      }
    } catch (e) {
      console.warn(`[gateway4j-e2e][teardown] 路由 ${r.name} id=${r.id} 清理异常（不阻断）: ${e}`)
    }
  }
  return deleted
}

// ── ② 快照差集（只删本轮新增）──

/** 返回删除条数；-1 表示整体跳过（无基线 / pg 不可达） */
function cleanNewSnapshots(): number {
  let before: number[] | null = null
  try {
    const j = JSON.parse(fs.readFileSync(path.join(REPORT_ROOT, 'snapshots-before.json'), 'utf8'))
    if (Array.isArray(j.snapshot_ids)) before = j.snapshot_ids.map((x: any) => Number(x)).filter((x: number) => Number.isFinite(x))
  } catch {
    /* 文件缺失 / 损坏 → before 保持 null */
  }
  if (before === null) {
    console.warn('[gateway4j-e2e][teardown] 无跑前快照基线（snapshots-before.json 缺失或 snapshot_ids=null），跳过快照清理')
    return -1
  }
  if (!pgContainerUp()) {
    console.warn(`[gateway4j-e2e][teardown] 容器 ${PG_CONTAINER} 不在运行，跳过快照清理`)
    return -1
  }
  const out = psqlSelect('select id from gw_import_snapshot order by id')
  if (out === null) return -1
  const after = out
    .split('\n')
    .map((s) => s.trim())
    .filter((s) => /^\d+$/.test(s))
    .map(Number)
  const beforeSet = new Set(before)
  const fresh = after.filter((id) => !beforeSet.has(id))
  if (!fresh.length) return 0
  if (psqlDelete(`delete from gw_import_snapshot where id in (${fresh.join(',')})`)) {
    // 删除后核对：确认目标 id 清零（防 psql 静默失败）
    const left = psqlSelect(`select count(*) from gw_import_snapshot where id in (${fresh.join(',')})`)
    if (left !== null && left.trim() !== '0') {
      console.warn(`[gateway4j-e2e][teardown] 快照删除后仍有 ${left.trim()} 条残留 id=[${fresh.join(',')}]`)
    }
    return fresh.length
  }
  return 0
}

// ── ③ 软删插件行物理清理 ──

function purgeSoftDeletedE2ePlugins(): number {
  if (!pgContainerUp()) {
    console.warn(`[gateway4j-e2e][teardown] 容器 ${PG_CONTAINER} 不在运行，跳过软删插件行清理`)
    return 0
  }
  const preRaw = psqlSelect("select count(*) from gw_plugin where is_deleted=1 and starts_with(plugin_id,'e2e_')")
  if (preRaw === null) return 0
  const pre = Number(preRaw.trim())
  if (!Number.isFinite(pre) || pre === 0) return 0
  if (psqlDelete("delete from gw_plugin where is_deleted=1 and starts_with(plugin_id,'e2e_')")) {
    const postRaw = psqlSelect("select count(*) from gw_plugin where is_deleted=1 and starts_with(plugin_id,'e2e_')")
    const post = postRaw !== null ? Number(postRaw.trim()) : NaN
    if (post !== 0) {
      console.warn(`[gateway4j-e2e][teardown] 软删插件行清理后仍有 ${postRaw?.trim()} 行残留`)
      return Math.max(0, pre - (Number.isFinite(post) ? post : 0))
    }
    return pre
  }
  return 0
}

// ── ③b S24 位置模型兜底：e2e_ 前缀插件行的「位置行」与幸存行 ──────────────────
//
// S24（契约 §16.7）起位置 = gw_route_plugin_binding 一行：route_id IS NULL = 共享段位置
// （对所有路由生效）。既有清理只覆盖路由段（e2e_ 路由删除级联）与软删行，两类新残留兜不住：
//   - 用例中断留下的「还在共享段里的位置行」（如 S24-06d 的 BUILTIN 夹具行 API 不可删，
//     定义行活着 → 其共享段位置一直对所有路由生效）；
//   - BUILTIN 夹具定义行本身（plugin_id 是内置类型键如 param-mapping、plugin_name 是 e2e_
//     前缀 → API DELETE 被「内置插件不可删除」拒绝，永远活着）。
// 故按 plugin_name 前缀物理清：先删这些行的全部绑定（含共享段），再删行本身（含活着与软删）。
// 与 ③ 同一安全边界：只碰 starts_with(plugin_name,'e2e_') 的行，其它一律不删。

function purgeE2eNamedPluginRowsAndPlacements(): { bindings: number; plugins: number } {
  const out = { bindings: 0, plugins: 0 }
  if (!pgContainerUp()) {
    console.warn(`[gateway4j-e2e][teardown] 容器 ${PG_CONTAINER} 不在运行，跳过 e2e_ 插件行/位置清理`)
    return out
  }
  const bindPre = psqlSelect(
    "select count(*) from gw_route_plugin_binding where plugin_id in (select id from gw_plugin where starts_with(plugin_name,'e2e_'))",
  )
  if (bindPre !== null && Number(bindPre.trim()) > 0) {
    if (
      psqlDelete(
        'delete from gw_route_plugin_binding where plugin_id in (select id from gw_plugin where starts_with(plugin_name,\'e2e_\'))',
      )
    ) {
      out.bindings = Number(bindPre.trim())
    }
  }
  const rowPre = psqlSelect("select count(*) from gw_plugin where starts_with(plugin_name,'e2e_')")
  if (rowPre !== null && Number(rowPre.trim()) > 0) {
    if (psqlDelete("delete from gw_plugin where starts_with(plugin_name,'e2e_')")) {
      out.plugins = Number(rowPre.trim())
    }
  }
  return out
}

// ── ④ S18-E1 证据兜底脱敏（REPORT_ROOT 下所有 *.txt / *.json 就地重写）──
//
// writeEvidence 已在写入侧逐行脱敏（redact.ts），这里对报告目录再整树扫一遍，
// 防未来新增的写证据路径漏掉同一类泄漏（S18-B6 gitleaks 命中的根因是日志里的
// SSE URL ?token=<JWT>）。覆盖 *.txt 与 *.json；PNG 等二进制不在范围。
// redactSecrets 幂等（替换产物不含 eyJ），重复清扫不会再改写。
// 时序注意：json reporter 的 results.json 在 teardown 之后的 reporter onEnd 才落盘，
// 本轮 results.json 不在覆盖范围内（该文件由写入侧脱敏 + B6 的 gitleaks 路径
// allowlist 兜住）。

const REDACT_EXTS = new Set(['.txt', '.json'])

function collectRedactTargets(root: string, out: string[]): void {
  let entries: fs.Dirent[]
  try {
    entries = fs.readdirSync(root, { withFileTypes: true })
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] 证据脱敏：目录不可读（跳过该子树）: ${root} ${e}`)
    return
  }
  for (const ent of entries) {
    const full = path.join(root, ent.name)
    if (ent.isDirectory()) {
      collectRedactTargets(full, out)
    } else if (ent.isFile() && REDACT_EXTS.has(path.extname(ent.name).toLowerCase())) {
      out.push(full)
    }
  }
}

/** 导出仅为便于脱敏清扫的直跑验证（S18-E1）；正常入口仍是下方 globalTeardown */
export function redactReportTree(): { rewritten: number; unchanged: number } {
  if (!fs.existsSync(REPORT_ROOT)) {
    console.warn(`[gateway4j-e2e][teardown] 证据脱敏：报告目录不存在（跳过）: ${REPORT_ROOT}`)
    return { rewritten: 0, unchanged: 0 }
  }
  const targets: string[] = []
  collectRedactTargets(REPORT_ROOT, targets)
  let rewritten = 0
  let unchanged = 0
  for (const f of targets) {
    try {
      const before = fs.readFileSync(f, 'utf8')
      if (!before.includes('eyJ')) {
        unchanged++
        continue
      }
      const after = redactSecrets(before)
      if (after !== before) {
        fs.writeFileSync(f, after, 'utf8')
        rewritten++
      } else {
        unchanged++
      }
    } catch (e) {
      console.warn(`[gateway4j-e2e][teardown] 证据脱敏失败（不阻断）: ${f} ${e}`)
    }
  }
  return { rewritten, unchanged }
}

// ── 入口：任何失败只 WARN，绝不让跑批变红 ──

export default async function globalTeardown(): Promise<void> {
  const counts = { routes: 0, snapshots: 0, plugins: 0, placements: 0 }
  let snapshotsSkipped = false

  try {
    const token = await loginToken()
    counts.routes = await cleanE2eRoutes(token)
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] e2e_ 路由清理未完成（不影响跑批结果）: ${e}`)
  }
  try {
    const n = cleanNewSnapshots()
    if (n >= 0) counts.snapshots = n
    else snapshotsSkipped = true
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] 快照差集清理未完成（不影响跑批结果）: ${e}`)
  }
  try {
    counts.plugins = purgeSoftDeletedE2ePlugins()
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] 软删插件行清理未完成（不影响跑批结果）: ${e}`)
  }
  try {
    const purged = purgeE2eNamedPluginRowsAndPlacements()
    counts.placements = purged.bindings
    counts.plugins += purged.plugins
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] e2e_ 插件行/共享段位置清理未完成（不影响跑批结果）: ${e}`)
  }
  try {
    const { rewritten, unchanged } = redactReportTree()
    console.log(`[gateway4j-e2e][teardown] 证据脱敏：重写 ${rewritten} 个 txt/json（${unchanged} 个无需改动）`)
  } catch (e) {
    console.warn(`[gateway4j-e2e][teardown] 证据脱敏未完成（不影响跑批结果）: ${e}`)
  }

  console.log(
    `[gateway4j-e2e][teardown] 清理汇总：删 e2e_ 路由 ${counts.routes} 条 / 快照 ${
      snapshotsSkipped ? '跳过(无基线)' : `${counts.snapshots} 个`
    } / 软删+幸存 e2e_ 插件行 ${counts.plugins} 行 / 其位置行 ${counts.placements} 条（含共享段）`
  )
  // 显式退出 0：清理失败绝不上抛成跑批红
  process.exitCode = 0
}
