/**
 * gateway4j 网关数据面验证（黑盒，纯 HTTP request 上下文，不依赖浏览器）
 *
 * 前置（由外部环境保证，本 spec 不启动/重启任何产品进程）：
 *   - 网关 9300（gateway4j-gateway-boot）、管理后台 9301（gateway4j-admin-boot）已运行
 *   - PostgreSQL 容器 pg-17（仅用于 gwtest_ 残留清理兜底，缺失时跳过）
 *
 * 场景（每个用例自建自清路由，互不依赖）：
 *   1. 基础转发        —— 建路由 → 发布 → 轮询网关直到命中 echo（≤45s）
 *   2. 分发路由 HEADER 分流 —— DISPATCH + 两条 HEADER 条件 → 断言命中不同子路由
 *   3. 热更新（下线生效） —— 建路由 → 发布 → 下线 → 轮询直到网关摘除（≤45s）
 *   4. 404 兜底          —— 未匹配路径 → 断言网关返回明确的非转发响应
 *   5. 插件链冒烟        —— 绑定 Mock 插件（可短路，外部可观察），观察是否生效
 *   6. S23-B1 绑定即推送 —— 路由发布后仅做一次 bind，零其它管理操作，15s 内数据面生效
 *   7. S24 共享段+路由覆盖 —— modify-response 定义 + 共享段位置覆盖 + 路由段 binding_config：
 *                            A（无绑定）拿 X-Mod: shared、B（绑定）拿 X-Mod: route，头只出现一次
 *   8. S24 binding_config 真生效 —— rewrite 同一定义：A 走共享段（=定义配置）重写 /shared/、
 *                            B 走路由段覆盖 /route/，echo 的 path 字段两路由不同
 *   9. S24 共享段对全部路由生效 —— 共享段位置 X-Shared: 1 → 两条无绑定路由都带头；
 *                            API 移出位置后都不带（网关热更新生效，记录耗时）
 *
 * S24 位置模型（契约 §16.7 / ADR-023）：行 = 定义（gw_plugin 无 scope / sort_order）；
 * 位置 = gw_route_plugin_binding 一行（route_id IS NULL = 共享段 / 指向路由 = 路由段）；
 * 生效链 = 共享段（ENABLED、未被覆盖）→ 路由段 → 转发；同一定义一条链只出一个生效位置。
 *
 * 已知机制（源码核实，仅用于解释结果，不改变断言）：
 *   - 配置同步（gateway4j-engine config/sync 包）：管理端每次写配置后经 Redis pub/sub
 *     （channel gateway4j:config:changed，ConfigPushHandler）即时触发网关 loadAllConfig，
 *     另有 60s 周期的 DB 内容指纹轮询兜底（ConfigSyncService.checkVersion）；
 *     reload 判据只看内容指纹，不比较路由 config_version —— 因此本 spec 只需把路由置为
 *     PUBLISHED（publishHelper.ensurePublished：已发布零写、未发布只 publish 一次、
 *     结构性禁止 offline 版本体操），数据面生效交给各用例的流量轮询（≤45s）。
 */
import { test, expect, APIRequestContext, request as pwRequest } from '@playwright/test'
import { spawn, spawnSync, ChildProcess } from 'child_process'
import path from 'path'
import { fileURLToPath } from 'url'
import { ensurePublished, type PublishDeps } from './publishHelper'

const GATEWAY = 'http://localhost:9300'
const ADMIN = 'http://localhost:9301'
// 项目 package.json 为 ESM（"type":"module"），echo 用 CommonJS 需 .cjs 后缀；不能用 __dirname
const ECHO_SCRIPT = path.join(path.dirname(fileURLToPath(import.meta.url)), 'echo-server.cjs')
// PG 容器名：缺省 = 本机开发容器 pg-17；CI（ci.yml e2e job）按镜像发现 services
// 容器名后经 GW_PG_CONTAINER 注入。仅用于 gwtest_ 残留清理兜底，不可达时 WARN 跳过。
const PG_CONTAINER = process.env.GW_PG_CONTAINER || 'pg-17'
const ADMIN_USER = 'admin'
const ADMIN_PASS = 'admin123'

// 每个用例独立的唯一化后缀（gwtest_ + [a-zA-Z0-9_]{2,50}，满足路由名 ^[a-zA-Z0-9_]{2,50}$）
const RUN = Date.now().toString(36)

// 三个 echo 实例：tag 用于归属断言（网关不重写路径、SCG 层无路径谓词，只能靠 upstream 端口区分归属）
const ECHO_19001 = { port: 19001, tag: 'gw-echo-19001' }
const ECHO_19002 = { port: 19002, tag: 'gw-echo-19002' }
const ECHO_19003 = { port: 19003, tag: 'gw-echo-19003' }
const ECHOES = [ECHO_19001, ECHO_19002, ECHO_19003]

// ---------- 运行期状态 ----------
let admin: APIRequestContext // 带 Bearer 的管理面上下文
let gw: APIRequestContext // 网关数据面上下文
const echoProcs: ChildProcess[] = []

function uid(label: string): string {
  return `gwtest_${label}_${RUN}_${Math.floor(Math.random() * 1e6).toString(36)}`
}

// ---------- HTTP 工具（全部走 Playwright request 上下文） ----------
/**
 * 管理面 API 调用。S21-F10：命中写限流（HTTP 429 / 信封 code 10500，@RateLimit 30/min/IP）
 * 时按服务端告知秒数（Retry-After 头 → 信封 message「请 N 秒后重试」→ 兜底 5s）退避后重试，
 * 最多 3 次——服务端告知的条件驱动退避，不是固定等待；耗尽仍 429 带说明抛出。
 */
async function api(method: string, urlPath: string, data?: unknown): Promise<{ status: number; body: any }> {
  for (let attempt = 0; ; attempt++) {
    const res = await admin.fetch(`${ADMIN}${urlPath}`, {
      method: method as any,
      data: data === undefined ? undefined : JSON.stringify(data),
      headers: { 'content-type': 'application/json' },
    })
    let body: any = null
    try {
      body = await res.json()
    } catch {
      body = null
    }
    const rateLimited = res.status() === 429 || (body && typeof body === 'object' && Number(body.code) === 10500)
    if (!rateLimited) return { status: res.status(), body }
    // Playwright 1.61 的 APIResponse 无 headerValue()：headers() 返回全小写键的映射
    const headerSec = Number(res.headers()['retry-after'])
    const msgSec = /请\s*(\d+)\s*秒后重试/.exec(String(body?.message ?? ''))?.[1]
    const seconds =
      Number.isFinite(headerSec) && headerSec > 0 ? Math.ceil(headerSec) : msgSec ? Number(msgSec) : 5
    if (attempt >= 3) {
      throw new Error(
        `[api] 限流未释放：${method} ${urlPath} 按服务端告知的 ${seconds}s 退避重试 3 次仍 429/10500 — ` +
          JSON.stringify(body).slice(0, 200)
      )
    }
    await new Promise((r) => setTimeout(r, seconds * 1000 + 500))
  }
}

async function gwGet(urlPath: string, headers: Record<string, string> = {}): Promise<{ status: number; body: any }> {
  const res = await gw.get(`${GATEWAY}${urlPath}`, { headers, timeout: 10_000 })
  let body: any = null
  try {
    body = await res.json()
  } catch {
    body = await res.text()
  }
  return { status: res.status(), body }
}

function dbPsql(sql: string): boolean {
  try {
    const r = spawnSync('docker', ['exec', PG_CONTAINER, 'psql', '-U', 'admin', '-d', 'gateway4j', '-c', sql], {
      timeout: 15_000,
    })
    return r.status === 0
  } catch {
    return false
  }
}

/** 清理 gwtest_ 路由 / 插件（DB 直删，含绑定表与条件表） */
function dbSweepGwtest(): void {
  const ok = dbPsql(`
    DELETE FROM gw_route_plugin_binding WHERE route_id IN (SELECT id FROM gw_route WHERE route_name LIKE 'gwtest%');
    DELETE FROM gw_route_condition WHERE route_id IN (SELECT id FROM gw_route WHERE route_name LIKE 'gwtest%');
    DELETE FROM gw_route WHERE route_name LIKE 'gwtest%';
    DELETE FROM gw_plugin WHERE plugin_name LIKE 'gwtest%';
  `)
  if (!ok) console.warn('[cleanup] DB sweep skipped (pg-17 不可用或 docker 不在)')
}

// ---------- 路由操作 ----------
async function createRoute(payload: Record<string, unknown>): Promise<any> {
  const res = await api('POST', '/v1/routes', payload)
  const route = res.body?.id != null ? res.body : res.body?.data
  expect(res.status === 200 && route?.id, `创建路由 ${payload.route_name} 失败 http=${res.status} body=${JSON.stringify(res.body).slice(0, 200)}`).toBeTruthy()
  return route
}

async function publishRoute(routeId: string | number): Promise<void> {
  const res = await api('POST', `/v1/routes/${routeId}/publish`)
  expect(res.status === 200 && res.body?.status === 'PUBLISHED', `发布路由 ${routeId} 失败 http=${res.status} body=${JSON.stringify(res.body).slice(0, 200)}`).toBeTruthy()
}

async function offlineRoute(routeId: string | number): Promise<void> {
  const res = await api('POST', `/v1/routes/${routeId}/offline`)
  expect(res.status === 200 && res.body?.status === 'OFFLINE', `下线路由 ${routeId} 失败 http=${res.status} body=${JSON.stringify(res.body).slice(0, 200)}`).toBeTruthy()
}

/**
 * ensurePublished 的本 spec 绑定：GET 详情（RouteController 返回裸 Route 对象）+ publish。
 * 发布语义（零写/单次/失败即抛）见 publishHelper.ts；数据面生效由各用例轮询流量等待。
 */
const publishDeps: PublishDeps = {
  getRoute: async (routeId) => {
    const r = await api('GET', `/v1/routes/${routeId}`)
    return r.body?.id != null ? r.body : r.body?.data ?? null
  },
  publishRoute: (routeId) => publishRoute(routeId),
}

/** 清理单个路由：PUBLISHED 先下线再删 */
async function cleanupRoute(routeId: string | number): Promise<void> {
  const st = await api('GET', `/v1/routes/${routeId}`)
  if (st.body?.status === 'PUBLISHED') {
    await api('POST', `/v1/routes/${routeId}/offline`)
  }
  await api('DELETE', `/v1/routes/${routeId}`)
}

// ---------- 生命周期 ----------
test.beforeAll(async () => {
  console.log(`[env] worker pid=${process.pid} RUN=${RUN}`)

  // 1) echo 后端：端口已被占（上次 worker 的实例还活着）就复用，否则拉起
  for (const e of ECHOES) {
    let up = false
    try {
      const probe = await fetch(`http://127.0.0.1:${e.port}/__probe`, { signal: AbortSignal.timeout(1_500) })
      up = probe.status === 200
    } catch {
      up = false
    }
    if (!up) {
      const p = spawn('node', [ECHO_SCRIPT, String(e.port), e.tag], {
        stdio: ['ignore', 'ignore', 'pipe'],
        detached: true,
      })
      p.unref()
      echoProcs.push(p)
      p.stderr?.on('data', (d) => console.warn(`[echo:${e.port}] ${d}`))
    }
  }
  // 条件等待：轮询每个 echo 的 /__probe 直到 200（替代原固定 800ms——慢环境里 node
  // 冷启动可能不止 800ms，快环境则白等），15s 兜底
  for (const e of ECHOES) {
    await expect
      .poll(
        async () => {
          try {
            const probe = await fetch(`http://127.0.0.1:${e.port}/__probe`, { signal: AbortSignal.timeout(1_500) })
            return probe.status
          } catch {
            return 0
          }
        },
        { timeout: 15_000, intervals: [500] },
      )
      .toBe(200)
  }

  // 2) 清理历史 gwtest_ 残留
  dbSweepGwtest()

  // 3) 登录（注意：admin 账号每次登录会踢掉上一个 token —— 若其他会话同时登录会导致本 spec 的
  //    后续调用瞬间 500/10001，这是管理面「旧 token 校验失败返回 500 而非 401」的表现）
  const loginCtx = await pwRequest.newContext()
  const res = await loginCtx.post(`${ADMIN}/v1/auth/login`, {
    data: { username: ADMIN_USER, password: ADMIN_PASS },
  })
  expect(res.status(), `登录失败 HTTP ${res.status()}`).toBe(200)
  const body = await res.json()
  expect(body.access_token, '登录响应缺少 access_token').toBeTruthy()
  await loginCtx.dispose()

  admin = await pwRequest.newContext({ extraHTTPHeaders: { authorization: `Bearer ${body.access_token}` } })
  gw = await pwRequest.newContext()
})

test.afterAll(async () => {
  dbSweepGwtest()
  for (const p of echoProcs) {
    try {
      p.kill()
    } catch {
      /* 忽略 */
    }
  }
})

// ---------- 场景 1：基础转发 ----------
test('场景1 基础转发：建路由→发布→网关转发到 echo', async () => {
  const name = uid('base')
  const basePath = `/e2e/gw/${RUN}b1`

  const route = await createRoute({
    route_name: name,
    route_type: 'BACKEND',
    path: `${basePath}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
  })
  await ensurePublished(String(route.id), publishDeps)
  console.log(`[场景1] route=${name} id=${route.id} 已发布，等待网关生效`)

  // 轮询网关：必须命中本场景 echo（tag 归属，防止被其他路由抢流误判为通过）
  let lastStatus = 0
  let lastBody = ''
  let ok = false
  try {
    await expect
      .poll(
        async () => {
          const r = await gwGet(`${basePath}/ping`, { 'x-echo': 'scenario1' })
          lastStatus = r.status
          lastBody = typeof r.body === 'string' ? r.body.slice(0, 200) : JSON.stringify(r.body).slice(0, 200)
          ok = r.status === 200 && r.body?.echo === true && r.body?.tag === ECHO_19001.tag
          return ok
        },
        { timeout: 45_000, intervals: [2_000] },
      )
      .toBe(true)
  } catch (e) {
    console.warn(`[场景1] 轮询超时（45s），最后观测 http=${lastStatus} body=${lastBody}`)
    throw e
  }

  console.log(`[场景1] OK http=${lastStatus} body=${lastBody}`)
  await cleanupRoute(String(route.id))
})

// ---------- 场景 2：分发路由按 HEADER 条件分流 ----------
test('场景2 分发路由：HEADER x-ver 条件分流到不同子路由', async () => {
  const ids: string[] = []

  // 子路由 A / B：upstream 指向不同 echo 实例（tag 区分命中归属）
  const subA = await createRoute({
    route_name: uid('disp_a'),
    route_type: 'BACKEND',
    path: `/e2e/gw/${RUN}a/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19002.port}`,
    sort_order: 1,
  })
  const subB = await createRoute({
    route_name: uid('disp_b'),
    route_type: 'BACKEND',
    path: `/e2e/gw/${RUN}c/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19003.port}`,
    sort_order: 2,
  })
  ids.push(String(subA.id), String(subB.id))

  // DISPATCH 父路由：HEADER x-ver = v1 → 子A；x-ver = v2 → 子B
  const dispPath = `/e2e/gw/dispatch${RUN}`
  const parent = await createRoute({
    route_name: uid('disp'),
    route_type: 'DISPATCH',
    path: `${dispPath}/**`,
    sort_order: 1,
    conditions: [
      {
        condition_type: 'HEADER',
        operator: 'EQ',
        condition_key: 'x-ver',
        condition_value: 'v1',
        target_route_id: String(subA.id),
        priority: 1,
      },
      {
        condition_type: 'HEADER',
        operator: 'EQ',
        condition_key: 'x-ver',
        condition_value: 'v2',
        target_route_id: String(subB.id),
        priority: 2,
      },
    ],
  })
  ids.push(String(parent.id))

  // 三条路由全部置为 PUBLISHED（每条恰好一次 publish，子路由先发、父路由后发）
  await ensurePublished(String(subA.id), publishDeps)
  await ensurePublished(String(subB.id), publishDeps)
  await ensurePublished(String(parent.id), publishDeps)
  console.log(`[场景2] routes a=${subA.id} b=${subB.id} dispatch=${parent.id} 全部已发布，等待网关生效`)

  const verify = async (ver: string) => {
    let status = 0
    let body: any = null
    try {
      await expect
        .poll(
          async () => {
            const r = await gwGet(`${dispPath}/ping`, { 'x-ver': ver })
            status = r.status
            body = r.body
            return r.status === 200 && r.body?.echo === true
          },
          { timeout: 45_000, intervals: [2_000] },
        )
        .toBe(true)
    } catch (e) {
      console.warn(
        `[场景2] x-ver=${ver} 轮询超时（45s），最后观测 http=${status} body=${JSON.stringify(body).slice(0, 200)}`,
      )
      throw e
    }
    return { status, tag: body?.tag ?? null, xverSeen: body?.header_x_ver ?? null }
  }

  try {
    const r1 = await verify('v1')
    const r2 = await verify('v2')
    console.log(
      `[场景2] 实测 x-ver=v1 → http=${r1.status} tag=${r1.tag}；x-ver=v2 → http=${r2.status} tag=${r2.tag}`,
    )
    expect(r1.tag, `x-ver=v1 应命中子路由A（${ECHO_19002.tag}），实际 tag=${r1.tag}`).toBe(ECHO_19002.tag)
    expect(r2.tag, `x-ver=v2 应命中子路由B（${ECHO_19003.tag}），实际 tag=${r2.tag}`).toBe(ECHO_19003.tag)
  } finally {
    for (const id of ids) await cleanupRoute(id)
  }
})

// ---------- 场景 3：热更新（下线生效） ----------
test('场景3 热更新：路由下线后网关在 45s 内摘除', async () => {
  const basePath = `/e2e/gw/${RUN}s3`

  const route = await createRoute({
    route_name: uid('s3'),
    route_type: 'BACKEND',
    path: `${basePath}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
  })
  await ensurePublished(String(route.id), publishDeps)
  console.log(`[场景3] route=${route.route_name} id=${route.id} 已发布`)

  // 前置确认：下线前路由已在数据面生效（否则「摘除」无从谈起，如实记录）
  let servedBefore = false
  let beforeStatus = 0
  let beforeBody = ''
  try {
    await expect
      .poll(
        async () => {
          const r = await gwGet(`${basePath}/ping`, { 'x-echo': 'scenario3-before' })
          beforeStatus = r.status
          beforeBody = typeof r.body === 'string' ? r.body.slice(0, 200) : JSON.stringify(r.body).slice(0, 200)
          servedBefore = r.status === 200 && r.body?.tag === ECHO_19001.tag
          return servedBefore
        },
        { timeout: 45_000, intervals: [2_000] },
      )
      .toBe(true)
  } catch (e) {
    console.warn(`[场景3] 前置确认超时（下线前路由未在数据面生效），最后观测 http=${beforeStatus} body=${beforeBody}`)
    throw e
  }
  console.log(`[场景3] 下线前已生效 http=${beforeStatus}`)

  // 下线一次即可：offline 写库会广播 config:changed，网关按指纹 reload 摘除路由
  await offlineRoute(String(route.id))
  const finalState = await api('GET', `/v1/routes/${route.id}`)
  console.log(`[场景3] 已下线 status=${finalState.body?.status}，等待网关摘除`)

  // 轮询直到网关摘除：不再由本路由 echo 服务
  let lastStatus = 0
  let lastTag: string | null = null
  await expect
    .poll(
      async () => {
        const r = await gwGet(`${basePath}/ping`, { 'x-echo': 'scenario3-after' })
        lastStatus = r.status
        lastTag = r.body?.tag ?? null
        return !(r.status === 200 && r.body?.tag === ECHO_19001.tag)
      },
      { timeout: 45_000, intervals: [2_000] },
    )
    .toBe(true)
  console.log(`[场景3] 摘除后实际响应 http=${lastStatus} tag=${lastTag}（下线前 http=${beforeStatus}）`)

  await cleanupRoute(String(route.id))
})

// ---------- 场景 4：404 兜底 ----------
test('场景4 404兜底：未匹配任何路径应得到网关明确的非转发响应', async () => {
  const probePath = `/e2e/gw/definitely-not-registered-${RUN}/deep/path`
  const r = await gwGet(probePath)
  const bodyText = typeof r.body === 'string' ? r.body : JSON.stringify(r.body)
  console.log(`[场景4] 实际响应 http=${r.status} body=${bodyText.slice(0, 300)}`)

  // 非转发判据：body 不是任何 echo 实例的响应
  const fromEcho = r.body?.echo === true
  expect(fromEcho, `未匹配路径被转发到了后端（tag=${r.body?.tag}），网关未做兜底`).toBe(false)

  // 语义判据：404 兜底应返回 404
  expect(r.status, `未匹配路径期望 404，实际 http=${r.status} body=${bodyText.slice(0, 300)}`).toBe(404)
})

// ---------- 场景 5：插件链冒烟（尽力而为） ----------
test('场景5 插件链冒烟：绑定 Mock 插件（可短路）观察是否生效', async () => {
  const basePath = `/e2e/gw/${RUN}p5`

  // 1) 记录当前 ENABLED 插件清单（注意分页参数是 snake_case：page_size；pageSize 会被忽略按默认 20 处理）
  const plugins = await api('GET', '/v1/plugins?page=1&page_size=100&status=ENABLED')
  const enabled: any[] = plugins.body?.data?.records ?? []
  // S24（契约 §16.7）：行模型无 scope —— 日志只打 plugin_id（定义是否在共享段看 in_shared_chain）
  console.log(`[场景5] ENABLED 插件: ${enabled.map((p) => `${p.plugin_id}`).join(', ')}`)

  // 2) 创建 Mock 插件定义行（短路返回；S23 契约 §16.6 去相位、S24 契约 §16.7 去 scope/sort_order）
  const mk = await api('POST', '/v1/plugins', {
    plugin_name: uid('mock'),
    plugin_id: uid('mock'),
    plugin_type: 'BUILTIN',
    config: JSON.stringify({
      statusCode: 200,
      responseContent: '{"mocked":true}',
      contentType: 'application/json',
    }),
  })
  const plugin = mk.body?.id != null ? mk.body : mk.body?.data
  expect(mk.status === 200 && plugin?.id, `创建 Mock 插件失败 http=${mk.status} body=${JSON.stringify(mk.body).slice(0, 200)}`).toBeTruthy()

  try {
    const en = await api('POST', `/v1/plugins/${plugin.id}/enable`)
    expect(en.status, `启用 Mock 插件 http=${en.status}`).toBe(200)

    const route = await createRoute({
      route_name: uid('plugin'),
      route_type: 'BACKEND',
      path: `${basePath}/**`,
      upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
      sort_order: 1,
      bindings: [{ plugin_id: String(plugin.id), binding_config: '{}' }],
    })
    await ensurePublished(String(route.id), publishDeps)
    console.log(`[场景5] route=${route.route_name} 插件=${plugin.plugin_id} 已发布，等待网关生效`)

    // 3) 转发仍通（本场景 echo）
    let status = 0
    let body: any = null
    let fwdOk = false
    try {
      await expect
        .poll(
          async () => {
            const r = await gwGet(`${basePath}/ping`)
            status = r.status
            body = r.body
            fwdOk = r.status === 200 && r.body?.echo === true && r.body?.tag === ECHO_19001.tag
            return fwdOk
          },
          { timeout: 45_000, intervals: [2_000] },
        )
        .toBe(true)
    } catch (e) {
      console.warn(`[场景5] 转发轮询超时（45s），最后观测 http=${status} body=${JSON.stringify(body).slice(0, 200)}`)
      throw e
    }

    const bindingList = await api('GET', `/v1/routes/${route.id}/plugins`)
    const bindings: any[] = Array.isArray(bindingList.body)
      ? bindingList.body
      : bindingList.body?.data?.records ?? []
    const bound = bindings.some((b) => String(b.plugin_id ?? b.pluginId) === String(plugin.id))

    if (body?.mocked === true) {
      console.log(`[场景5] Mock 插件已短路生效（外部可观察）`)
    } else {
      console.log(
        `[场景5] Mock 未短路（实际响应 http=${status} body=${JSON.stringify(body).slice(0, 200)}），` +
          `降级判据：绑定成功(${bound}) + 转发仍通(tag=${body?.tag})；插件链行为无法黑盒断言`,
      )
    }
    expect(bound, `插件绑定未持久化：${JSON.stringify(bindings).slice(0, 200)}`).toBe(true)
    expect(body?.tag, `转发应仍通（实际 tag=${body?.tag}）`).toBe(ECHO_19001.tag)

    await cleanupRoute(String(route.id))
  } finally {
    await api('DELETE', `/v1/plugins/${plugin.id}`)
  }
})

// ---------- 场景 6：S23-B1 绑定变更触达网关（契约 §16.6 钉） ----------
// MockPlugin 的短路配置：responseContent 非空才短路（config==null 或 body 为 null 时
// chain.execute 直通），响应体固定 {"mocked":"s23b1"} —— 与 echo 的 {"echo":true,...} 可区分。
const MOCK_SHORT_CIRCUIT_CONFIG = {
  statusCode: 200,
  responseContent: '{"mocked":"s23b1"}',
  contentType: 'application/json',
}

/**
 * 确保 plugin_id='mock' 的 gwtest_ 插件行就位（MockPlugin 运行时按 plugin_id 单例查找，
 * 行 plugin_id 必须等于内置常量 id，随机 id 的行在数据面是惰性的 —— 场景 5 正是利用这点
 * 让冒烟不干扰转发）。与 data-plane-security 的 ensureEnabledPluginRow 同口径：
 * 存在即复用（PATCH 重置 config + 必要时 enable）、不存在才创建；S23（契约 §16.6）后
 * 行模型无相位字段，建行不带 plugin_phase。
 */
async function ensureGwtestMockRow(): Promise<string> {
  const res = await api('GET', '/v1/plugins?page=1&page_size=100&keyword=mock')
  const records: any[] = res.body?.data?.records ?? []
  const existing = records.find((p) => p.plugin_id === 'mock')
  if (existing) {
    // 只复用本套件造的行（gwtest_ 前缀命名）；外来行占用内置 id → 明确报错，不劫持也不硬删
    expect(
      String(existing.plugin_name ?? '').startsWith('gwtest'),
      `plugin_id=mock 已被非本套件行占用（plugin_name=${existing.plugin_name} id=${existing.id}）——不能劫持也不能重复创建，需人工处理`,
    ).toBe(true)
    const patched = await api('PATCH', `/v1/plugins/${existing.id}`, { config: JSON.stringify(MOCK_SHORT_CIRCUIT_CONFIG) })
    expect(patched.status, `PATCH mock 插件行 http=${patched.status} body=${JSON.stringify(patched.body).slice(0, 200)}`).toBe(200)
    if (String(existing.status ?? '') !== 'ENABLED') {
      const en = await api('POST', `/v1/plugins/${existing.id}/enable`)
      expect(en.status, `启用 mock 插件行 http=${en.status}`).toBe(200)
    }
    return String(existing.id)
  }
  const created = await api('POST', '/v1/plugins', {
    plugin_name: uid('mock_row'),
    plugin_id: 'mock',
    plugin_type: 'BUILTIN',
    config: JSON.stringify(MOCK_SHORT_CIRCUIT_CONFIG),
  })
  const row = created.body?.id != null ? created.body : created.body?.data
  expect(created.status === 200 && row?.id, `创建 mock 插件行失败 http=${created.status} body=${JSON.stringify(created.body).slice(0, 200)}`).toBeTruthy()
  const en = await api('POST', `/v1/plugins/${row.id}/enable`)
  expect(en.status, `启用 mock 插件行 http=${en.status}`).toBe(200)
  return String(row.id)
}

/** listBindings 行取 binding_id（S23 契约行形状 {binding_id, route_id, plugin_id, …}） */
function bindingIdOf(row: any): string | null {
  return row?.binding_id != null ? String(row.binding_id) : row?.id != null ? String(row.id) : null
}

test('场景6 (S23钉) 绑定 mock 插件后零管理操作，15s 内数据面生效；解绑同样直接生效', async () => {
  test.setTimeout(240_000)
  const basePath = `/e2e/gw/${RUN}p6`
  const mockRowId = await ensureGwtestMockRow()

  // 1) 基线：无绑定的 gwtest 路由发布并转发通过（mock 定义未绑定任何位置、不参与链）
  const route = await createRoute({
    route_name: uid('s23b1'),
    route_type: 'BACKEND',
    path: `${basePath}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
  })
  await ensurePublished(String(route.id), publishDeps)
  await expect
    .poll(
      async () => {
        const r = await gwGet(`${basePath}/ping`)
        return r.status === 200 && r.body?.echo === true && r.body?.tag === ECHO_19001.tag
      },
      { timeout: 45_000, intervals: [2_000] },
    )
    .toBe(true)
  console.log(`[场景6] 基线转发已通 route=${route.route_name}，开始唯一一次管理操作：bind`)

  // 2) 唯一管理操作 = bind（POST /v1/routes/{id}/plugins）。S23-B1 前绑定写不发
  //    ConfigChangeEvent 也不改指纹 —— 单独一次 bind 在旧模型下「从不生效，直到下次无关
  //    变更或重启」（契约 §16.6 F1）；B1 起提交即广播，网关 ~2s 内 reload。
  const bind = await api('POST', `/v1/routes/${route.id}/plugins`, { plugin_id: mockRowId, binding_config: '{}' })
  expect(bind.status, `绑定 mock 插件 http=${bind.status} body=${JSON.stringify(bind.body).slice(0, 200)}`).toBe(200)

  // 3) 绑定之后不做任何其它管理操作，直接打流量：15s 内必须看到 mock 短路
  const bindAt = Date.now()
  let mockedAt = 0
  await expect
    .poll(
      async () => {
        const r = await gwGet(`${basePath}/ping`)
        const mocked = r.status === 200 && r.body?.mocked === 's23b1'
        if (mocked && !mockedAt) mockedAt = Date.now()
        return mocked
      },
      { timeout: 15_000, intervals: [1_000] },
    )
    .toBe(true)
  console.log(`[场景6] bind 后 ${((mockedAt - bindAt) / 1000).toFixed(1)}s 观测到 mock 短路（S23-B1 绑定即推送生效）`)

  // 4) 解绑（DELETE binding，同样只此一个管理操作）：mock 效果应 15s 内消失、回到 echo
  const list = await api('GET', `/v1/routes/${route.id}/plugins`)
  const bindings: any[] = Array.isArray(list.body) ? list.body : list.body?.data?.records ?? []
  const bindingId = bindings.map(bindingIdOf).find(Boolean)
  expect(bindingId, `listBindings 应回绑定行：${JSON.stringify(bindings).slice(0, 200)}`).toBeTruthy()
  const un = await api('DELETE', `/v1/routes/${route.id}/plugins/${bindingId}`)
  expect(un.status, `解绑 mock 插件 http=${un.status}`).toBe(200)
  await expect
    .poll(
      async () => {
        const r = await gwGet(`${basePath}/ping`)
        return r.status === 200 && r.body?.echo === true && r.body?.tag === ECHO_19001.tag
      },
      { timeout: 15_000, intervals: [1_000] },
    )
    .toBe(true)
  console.log(`[场景6] unbind 后 mock 效果已消失、转发恢复（解绑推送路径同样生效）`)

  await cleanupRoute(String(route.id))
  // mock 行是 BUILTIN：API DELETE 被「内置插件不可删除」拒绝，物理清理交给
  // beforeAll/afterAll 的 dbSweepGwtest（gw_plugin WHERE plugin_name LIKE 'gwtest%'）。
  try {
    await api('POST', `/v1/plugins/${mockRowId}/disable`)
  } catch {
    /* 收尾 best-effort */
  }
})

// ═════════════════════════════════════════════════════════════════════════
// S24 场景 7/8/9：插件位置模型（契约 §16.7 / ADR-023，B4/B5「内置插件按位置取配置」）
//
// 钉三个数据面契约：
//   ① 同一定义的共享段位置与路由段位置各拿各的生效配置（覆盖不双跑：X-Mod 头只出现一次）；
//   ② 路由段 binding_config 真生效（B4 落地后内置插件执行期经 ctx.config() 取生效配置，
//      不再是契约里写了但引擎从不读的死配置）——用 rewrite 的 path 重写做可观察判据；
//   ③ 共享段位置对全部路由生效、API 移出后全部路由都失去（网关热更新生效，记录耗时）。
//
// 资源边界（刻意规避）：不动种子行 rate-limiter（全表唯一、定义配置 {}，启用即全站 429）；
// 限流按配置隔离只有单测覆盖（BoundedResourcePool 桶键带 limit/period，无数据面用例）。
// 夹具定义行 = gwtest_ 前缀 BUILTIN 行（plugin_id 必须等于内置常量 id，运行时实例按它找单例），
// 用完由 dbSweepGwtest 物理清理；共享段位置（route_id IS NULL）不随路由删除而消失，
// 每个用例的 finally 里必须显式 DELETE /v1/plugins/global-chain/{binding_id}。
// ═════════════════════════════════════════════════════════════════════════

/**
 * 确保一个 gwtest_ 前缀的 BUILTIN 定义行就位（存在即复用 PATCH 重置 + 必要时 enable，
 * 不存在才创建；S24 位置模型：行 = 定义，建行无 scope / sort_order——契约 §16.7 已废）。
 * 与 ensureGwtestMockRow 同口径：plugin_id 占用者非本套件行时明确报错，不劫持也不硬删。
 */
async function ensureGwtestBuiltinRow(builtinId: string, label: string, config: unknown): Promise<string> {
  const res = await api('GET', `/v1/plugins?page=1&page_size=100&keyword=${encodeURIComponent(builtinId)}`)
  const records: any[] = res.body?.data?.records ?? []
  const existing = records.find((p) => p.plugin_id === builtinId)
  if (existing) {
    expect(
      String(existing.plugin_name ?? '').startsWith('gwtest'),
      `plugin_id=${builtinId} 已被非本套件行占用（plugin_name=${existing.plugin_name} id=${existing.id}）——不能劫持也不能重复创建，需人工处理`,
    ).toBe(true)
    const patched = await api('PATCH', `/v1/plugins/${existing.id}`, { config: JSON.stringify(config) })
    expect(patched.status, `PATCH ${builtinId} 定义行 http=${patched.status} body=${JSON.stringify(patched.body).slice(0, 200)}`).toBe(200)
    if (String(existing.status ?? '') !== 'ENABLED') {
      const en = await api('POST', `/v1/plugins/${existing.id}/enable`)
      expect(en.status, `启用 ${builtinId} 定义行 http=${en.status}`).toBe(200)
    }
    return String(existing.id)
  }
  const created = await api('POST', '/v1/plugins', {
    plugin_name: uid(`def_${label}`),
    plugin_id: builtinId,
    plugin_type: 'BUILTIN',
    config: JSON.stringify(config),
  })
  const row = created.body?.id != null ? created.body : created.body?.data
  expect(
    created.status === 200 && row?.id,
    `创建 ${builtinId} 定义行失败 http=${created.status} body=${JSON.stringify(created.body).slice(0, 200)}`,
  ).toBeTruthy()
  const en = await api('POST', `/v1/plugins/${row.id}/enable`)
  expect(en.status, `启用 ${builtinId} 定义行 http=${en.status}`).toBe(200)
  return String(row.id)
}

/** listGlobalChain 的 chain 数组（data 信封兼容） */
async function sharedChainRows(): Promise<any[]> {
  const res = await api('GET', '/v1/plugins/global-chain')
  expect(res.status, `GET /v1/plugins/global-chain http=${res.status}`).toBe(200)
  const data = res.body?.data ?? res.body
  return Array.isArray(data?.chain) ? data.chain : []
}

/**
 * 共享段位置就绪（幂等）：该定义已在共享段 → PUT 覆盖配置；不在 → POST 放置（段尾追加）。
 * 返回位置行 binding_id。binding_config 是 JSON 字符串（{} = 全用定义配置）。
 */
async function ensureSharedPlacement(rowId: string, bindingConfig: Record<string, unknown>): Promise<string> {
  const mine = (await sharedChainRows()).find((i) => String(i.plugin_id) === String(rowId))
  if (mine) {
    const put = await api('PUT', `/v1/plugins/global-chain/${mine.binding_id}`, {
      binding_config: JSON.stringify(bindingConfig),
    })
    expect(put.status, `PUT 共享段位置 ${mine.binding_id} http=${put.status} body=${JSON.stringify(put.body).slice(0, 200)}`).toBe(200)
    return String(mine.binding_id)
  }
  const placed = await api('POST', '/v1/plugins/global-chain', {
    plugin_id: rowId,
    binding_config: JSON.stringify(bindingConfig),
  })
  expect(
    placed.status === 200,
    `POST 共享段放置 plugin_id=${rowId} http=${placed.status} body=${JSON.stringify(placed.body).slice(0, 200)}`,
  ).toBeTruthy()
  const bindingId = placed.body?.data?.binding_id ?? placed.body?.binding_id
  expect(bindingId, '共享段放置响应应回 binding_id').toBeTruthy()
  return String(bindingId)
}

/** 移出共享段位置（幂等：不在段内即零操作）。只删位置，定义行保留。 */
async function removeSharedPlacement(rowId: string): Promise<void> {
  const mine = (await sharedChainRows()).find((i) => String(i.plugin_id) === String(rowId))
  if (!mine) return
  const del = await api('DELETE', `/v1/plugins/global-chain/${mine.binding_id}`)
  expect(del.status, `DELETE 共享段位置 ${mine.binding_id} http=${del.status}`).toBe(200)
}

/**
 * 数据面探针（node 原生 fetch，不用 Playwright request 上下文）：Headers.get 对同名多值头
 * 按 RFC 合并成「v1, v2」——X-Mod 断言成单值即同时钉住「头只出现一次」（覆盖不双跑会得到
 * "shared, shared" 这类合并串）。
 */
async function gwProbe(
  urlPath: string,
): Promise<{ status: number; json: any; xMod: string | null; xShared: string | null }> {
  const res = await fetch(`${GATEWAY}${urlPath}`, { signal: AbortSignal.timeout(10_000) })
  let json: any = null
  try {
    json = await res.json()
  } catch {
    json = null
  }
  return { status: res.status, json, xMod: res.headers.get('x-mod'), xShared: res.headers.get('x-shared') }
}

// ---------- 场景 7：共享段位置 + 路由段覆盖（X-Mod 三份配置两个落点，头只出现一次） ----------
test('场景7 (S24钉) 同一定义共享段位置与路由段位置各拿各的生效配置：A=X-Mod:shared、B=X-Mod:route 且头只出现一次', async () => {
  const pathA = `/e2e/gw/${RUN}p7a`
  const pathB = `/e2e/gw/${RUN}p7b`

  // 定义配置 X-Mod:def —— 两个位置都带覆盖，"def" 值不应在任何响应出现（浅合并：同名键整键覆盖）
  const rowId = await ensureGwtestBuiltinRow('modify-response', 'modresp', { addHeaders: { 'X-Mod': 'def' } })
  const bindingId = await ensureSharedPlacement(rowId, { addHeaders: { 'X-Mod': 'shared' } })

  const routeA = await createRoute({
    route_name: uid('s24_shared'),
    route_type: 'BACKEND',
    path: `${pathA}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
  })
  const routeB = await createRoute({
    route_name: uid('s24_route'),
    route_type: 'BACKEND',
    path: `${pathB}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
    // 路由段位置：binding_config 即覆盖配置（S24-B2b 起任何定义都可绑，绑共享段定义 = 覆盖）
    bindings: [{ plugin_id: rowId, binding_config: JSON.stringify({ addHeaders: { 'X-Mod': 'route' } }) }],
  })
  try {
    await ensurePublished(String(routeA.id), publishDeps)
    await ensurePublished(String(routeB.id), publishDeps)

    // 就绪轮询即断言本体：A 轮到 shared、B 轮到 route（等网关把两份生效配置都装载完）
    await expect
      .poll(async () => (await gwProbe(`${pathA}/ping`)).xMod, { timeout: 45_000, intervals: [2_000] })
      .toBe('shared')
    await expect
      .poll(async () => (await gwProbe(`${pathB}/ping`)).xMod, { timeout: 45_000, intervals: [2_000] })
      .toBe('route')

    const ra = await gwProbe(`${pathA}/ping`)
    const rb = await gwProbe(`${pathB}/ping`)
    console.log(
      `[场景7] A http=${ra.status} X-Mod=${JSON.stringify(ra.xMod)}；B http=${rb.status} X-Mod=${JSON.stringify(rb.xMod)}`,
    )
    // 严格单值：Headers.get 对双跑（共享段+路由段都执行）会给出 "route, route" 合并串
    expect(ra.xMod, '路由 A（无绑定）应拿到共享段位置的覆盖配置').toBe('shared')
    expect(rb.xMod, '路由 B（路由段绑定）应拿到 binding_config 的覆盖配置').toBe('route')
    expect(rb.xMod?.includes(','), `覆盖不双跑：X-Mod 头只应出现一次，实际 ${JSON.stringify(rb.xMod)}`).toBeFalsy()
    expect(rb.xMod?.includes('shared'), '路由 B 不应再出现共享段的值').toBeFalsy()
    expect(rb.xMod?.includes('def'), '路由 B 不应出现定义配置的值').toBeFalsy()
    expect(ra.xMod?.includes('def'), '路由 A 不应出现定义配置的值').toBeFalsy()
  } finally {
    // 共享段位置不随路由删除消失：必须显式移出（否则全站路由继续带 X-Mod 头）
    await removeSharedPlacement(rowId)
    await cleanupRoute(String(routeA.id))
    await cleanupRoute(String(routeB.id))
    console.log(`[场景7] 清理完成（共享段位置 ${bindingId} 已移出、路由 A/B 已删）`)
  }
})

// ---------- 场景 8：binding_config 真生效（rewrite 同一定义，两路由两种重写） ----------
test('场景8 (S24钉) rewrite 路由段 binding_config 覆盖定义配置：A 重写为 /shared/ping、B 重写为 /route/ping', async () => {
  // 路径规划：A/B 两条路由同构路径（仅段尾 a/b 之差），定义配置的正则同时覆盖两条；
  // echo 的 path 字段 = 转发后的路径 → 重写结果直接可观察。
  const pathA = `/e2e/gw/${RUN}rwa`
  const pathB = `/e2e/gw/${RUN}rwb`
  const sharedRegex = `^/e2e/gw/${RUN}rw[ab]/(.*)$`

  // 定义配置：重写到 /shared/$1；共享段位置 binding_config={} = 全用定义配置
  const rowId = await ensureGwtestBuiltinRow('rewrite', 'rw', { regex: sharedRegex, replace: '/shared/$1' })
  const bindingId = await ensureSharedPlacement(rowId, {})

  const routeA = await createRoute({
    route_name: uid('s24_rw_def'),
    route_type: 'BACKEND',
    path: `${pathA}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
  })
  const routeB = await createRoute({
    route_name: uid('s24_rw_ovr'),
    route_type: 'BACKEND',
    path: `${pathB}/**`,
    upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
    sort_order: 1,
    // 路由段覆盖：同正则、replace 换成 /route/$1 —— 浅合并同名键整键覆盖
    bindings: [{ plugin_id: rowId, binding_config: JSON.stringify({ regex: sharedRegex, replace: '/route/$1' }) }],
  })
  try {
    await ensurePublished(String(routeA.id), publishDeps)
    await ensurePublished(String(routeB.id), publishDeps)

    // A：共享段位置生效配置 = 定义配置 → 转发路径被重写为 /shared/ping
    await expect
      .poll(
        async () => {
          const r = await gwProbe(`${pathA}/ping`)
          return r.status === 200 && r.json?.path === '/shared/ping'
        },
        { timeout: 45_000, intervals: [2_000] },
      )
      .toBe(true)
    // B：路由段 binding_config 覆盖 → /route/ping（若 binding_config 仍是死配置，这里会停在 /shared/ping）
    await expect
      .poll(
        async () => {
          const r = await gwProbe(`${pathB}/ping`)
          return r.status === 200 && r.json?.path === '/route/ping'
        },
        { timeout: 45_000, intervals: [2_000] },
      )
      .toBe(true)

    const ra = await gwProbe(`${pathA}/ping`)
    const rb = await gwProbe(`${pathB}/ping`)
    console.log(`[场景8] A path=${ra.json?.path}；B path=${rb.json?.path}`)
    expect(ra.json?.path, '路由 A 应按定义配置（经共享段）重写').toBe('/shared/ping')
    expect(rb.json?.path, '路由 B 应按路由段 binding_config 重写').toBe('/route/ping')
    expect(String(rb.json?.path), '路由 B 不应残留定义配置的 /shared/ 重写').not.toContain('/shared')
  } finally {
    await removeSharedPlacement(rowId)
    await cleanupRoute(String(routeA.id))
    await cleanupRoute(String(routeB.id))
    console.log(`[场景8] 清理完成（共享段位置 ${bindingId} 已移出、路由 A/B 已删）`)
  }
})

// ---------- 场景 9：共享段位置对全部路由生效，API 移出后全部消失（网关热更新） ----------
test('场景9 (S24钉) 共享段位置对全部路由生效：两条无绑定路由都带 X-Shared:1，API 移出后都不带', async () => {
  const rowId = await ensureGwtestBuiltinRow('modify-response', 'modresp9', { addHeaders: { 'X-Mod': 'def' } })
  const bindingId = await ensureSharedPlacement(rowId, { addHeaders: { 'X-Shared': '1' } })

  const mk = (label: string, path: string) =>
    createRoute({
      route_name: uid(label),
      route_type: 'BACKEND',
      path: `${path}/**`,
      upstream_url: `http://127.0.0.1:${ECHO_19001.port}`,
      sort_order: 1,
    })
  const pathC = `/e2e/gw/${RUN}p9c`
  const pathD = `/e2e/gw/${RUN}p9d`
  const routeC = await mk('s24_all_c', pathC)
  const routeD = await mk('s24_all_d', pathD)
  try {
    await ensurePublished(String(routeC.id), publishDeps)
    await ensurePublished(String(routeD.id), publishDeps)

    // 共享段位置对任意路由生效：两条无绑定路由都带头
    await expect
      .poll(async () => (await gwProbe(`${pathC}/ping`)).xShared, { timeout: 45_000, intervals: [2_000] })
      .toBe('1')
    await expect
      .poll(async () => (await gwProbe(`${pathD}/ping`)).xShared, { timeout: 45_000, intervals: [2_000] })
      .toBe('1')

    // API 移出共享段位置（唯一管理操作）：两条路由的头都应随热更新消失
    const removedAt = Date.now()
    const del = await api('DELETE', `/v1/plugins/global-chain/${bindingId}`)
    expect(del.status, `DELETE 共享段位置 http=${del.status}`).toBe(200)
    await expect
      .poll(
        async () => {
          const rc = await gwProbe(`${pathC}/ping`)
          const rd = await gwProbe(`${pathD}/ping`)
          return rc.xShared === null && rd.xShared === null && rc.status === 200 && rd.status === 200
        },
        { timeout: 15_000, intervals: [300] },
      )
      .toBe(true)
    const elapsed = Date.now() - removedAt
    console.log(`[场景9] 移出共享段位置后 ${elapsed}ms 两条路由都已失去 X-Shared（网关热更新生效）`)
    expect(elapsed, `移出生效应在轮询窗口内完成（实际 ${elapsed}ms）`).toBeLessThan(15_000)
  } finally {
    // 幂等兜底：断言中途失败也不让共享段位置残留（否则全站路由持续带 X-Shared 头）
    await removeSharedPlacement(rowId)
    await cleanupRoute(String(routeC.id))
    await cleanupRoute(String(routeD.id))
    console.log(`[场景9] 清理完成（路由 C/D 已删、共享段位置已移出）`)
  }
})
