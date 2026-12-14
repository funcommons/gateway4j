import { test, expect, loginV2, writeEvidence, uniq, apiCall, submitWithRateLimitBackoff } from './helpers'
import type { Locator, Page, Route } from '@playwright/test'

/**
 * 13 · 路由拓扑 / 总览拓扑的 S28 回归钉（S28-P 批；建议清单来自 S28-FV 评审报告 §9 +
 * ticket-u2-edge-label / ticket-u3-drag-follow / ticket-u4b-add-menu 的验收口径）。
 * S29-P 追加 13-08/09/10：「自动排版」（S29-U1，f5fbe3e）的回归钉——只读 + 拦截，
 * 不建任何路由/布局数据（与 13-04~06 的建夹具批不同）。
 *
 * 钉什么（票面 7 条，一条一用例）：
 *   13-01 总览迷你图：标签盒 ∩ 节点盒 = 空（U2 R1 缺省布局零遮挡，只读）+「实时事件」
 *        时间格式（U1：^(?:\d{4}-\d{2}-\d{2} )?\d{2}:\d{2}$，带日期的日期 ≠ 今天）。
 *   13-02 路由拓扑页：每个标签要么与节点零相交、要么带 data-overlap="true" 底板兜底
 *        （U2 R2；开发库保存过布局，允许底板，只读）。
 *   13-03 拖动随动（U3）：拖「自建夹具」的后置子节点 —— 中途本端点连线 d 与标签 x 已变、
 *        无关种子边 d 逐字未变；归位松手后一切回原值。布局零写：/v1/ui/layouts/* 的写请求
 *        全部拦在 Playwright 路由层（本地 fulfill 绝不透传服务端；另设宽匹配兜底），断言
 *        形态外兜底 = 0、被拦 PATCH 恰 1 条且载荷位置 = 节点原位、服务端 layout version 前后一致。
 *        票面原案「拖种子 -104 + Esc 取消」不可行：TopologyGraph / Topology / 两个 layout
 *        store 均无 Esc 取消拖动的通道（松手必上抛 nodeMove → 1s 去抖 PATCH，页面卸载
 *        dispose 还会尽力补传）——按票面预案改拖自建夹具节点；负数 id 形态由单测钉住
 *        （TopologyGraph.test.ts / fv28.topology.test.ts 的连字符 id 拖动用例）。
 *   13-04 「＋」菜单 → 新建路由窗体：两项菜单、URL 路径不变、空表单禁用、计划句
 *        PATH CONTAINS〈前缀〉、真实创建并自动挂到父分发（接口对账 parent_route_id /
 *        decision-tree 恰 1 条 / priority = 既有最大+1 / PATH CONTAINS = 路径去末尾通配）。
 *   13-05 「＋」→ 新建分发路由窗体：首分支目标下拉可选 → 真实创建 → 新分发节点挂在父下。
 *   13-06 挂载失败可重试且幂等：page.route abort 第一次 POST conditions → 「已创建未挂载」
 *        态 → 重试挂载成功 → 父分发指向该子路由的条件恰 1 条、createRoute 恰 1 次。
 *   13-07a/b 工具条「新建路由」「新建分发路由」→ 页内窗体（S30-U1 起，同「＋」通道的
 *        RouteCreateDialog；URL 路径不变、取消关窗、零 POST /v1/routes，只读各一条）。
 *   13-08 自动排版 + 撤销（S29-U1）：无确认框直接执行；节点回自动布局（网关中心 ≈ 根路由组
 *        中心、api_gateway(-100) 中心 ≈ 其子节点首尾中心，包围盒容差 1px）；撤销条（已自动
 *        排版 + 倒计时 + 撤销钮）出现、按钮转置灰并提示「当前已是自动排版」；10s 内撤销 →
 *        两颗钉节点逐个回到手动坐标、撤销条消失、按钮恢复可用。
 *   13-09 自动排版超时落定（S29-U1）：不点撤销，撤销条约 10s 自行消失后节点保持自动位置、
 *        按钮仍置灰。
 *   13-08/09 布局零透传（票面铁律：布局是多用户共用数据、开发库存着用户自己拖的布局）：
 *        page.route 同时接管布局 GET（回固定手动布局夹具：backend--104/-105 在明显偏离自动
 *        位置的坐标）与写（DELETE/PATCH 本地 fulfill 并计数、宽匹配兜底收口形态外）；头尾各
 *        一次真实接口（apiCall）读 version 断言前后一致 —— 自动排版的实现是 DELETE 服务端
 *        布局，绝不许透传。
 *   13-10 总览迷你图完整可见（只读）：所有 .topo-node 包围盒都落在 .topo-scroll 可视区内、
 *        无内部滚动条（标签零相交已由 13-01 钉住，此处不重复）。
 *
 * S28-V 实跑修复（只动钉、不动产品）：① 13-03 的「放行写」计数器与被拦计数同支自增，
 * 断言 =0 与「被拦恰 1 条」自相矛盾永假 —— 改为宽匹配兜底 escapedWrites（=0）+ version
 * 前后一致；② 13-04/05/06 的 API 夹具建在页面加载后，拓扑页不自动重拉 API 侧变更，
 * 夹具节点永远等不到 —— 建好后经 gotoTopology 进图（撞上 auth boot 刷新竞态被踢时重登一次）；
 * ③ 13-05 的 FcSelect testid 落 fc-select 根 + 内层 el-select 两层 → .first()（同 03/09 口径）；
 * ④ 边存在性断言改 expectEdgeDrawn（挂载 + getTotalLength>0）—— auto 布局父子同行时边退化
 * 为水平线、包围盒高 0，toBeVisible 的包围盒启发式误判 hidden（S28-V 探针实证）。
 *
 * 铁律：布局是多用户共用数据（PATCH/DELETE /v1/ui/layouts/**）——13-03 之外的全部用例
 * 结束前核对 diag 里零布局写。夹具一律 e2e_ 前缀 + finally 自清：先删父分发（条件行随父行
 * 级联删除、解除对子路由的引用；条件 id 无只读端点可枚举，与 global-teardown 同款
 * 「祖先先删」语义），再删子路由 / 目标路由；草稿直删。种子路由 -100…-106 上的条件与
 * 布局绝不碰；global-teardown 只做兜底不是主清理。
 */

/** listRoutes 树的最小形状（拍平对账新路由 id 用；雪花 id 全程字符串） */
interface FlatRoute {
  id: string
  route_name: string
  route_type?: string
  path?: string
  children?: FlatRoute[]
}

function flattenRoutes(list: FlatRoute[] | undefined | null, acc: FlatRoute[] = []): FlatRoute[] {
  for (const n of list ?? []) {
    acc.push(n)
    if (n.children?.length) flattenRoutes(n.children, acc)
  }
  return acc
}

/** best-effort 删夹具路由（DRAFT 直删；失败留 global-teardown 兜底，清理不压过断言） */
async function tryDeleteRoute(page: Page, id: string): Promise<void> {
  if (!id) return
  try {
    await apiCall(page, 'DELETE', `/v1/routes/${id}`)
  } catch {
    /* best-effort */
  }
}

/**
 * 夹具建好后的进图导航 + 登录态自愈：goto/reload 的整页重载会触发 admin boot 的 init 刷新，
 * 该 init 与 token 轮换存在偶发竞态（并发 init 双刷时后者可能拿到已轮换的旧 refresh token
 * → 服务端按重放撤销整个 family → 被踢回登录页「登录状态已失效」）。S28-V 两轮 trace 实证
 * boot 序列为 refresh → permissions abort(-1) → refresh，过/踢各一次 —— 与被钉的拓扑行为无关
 * （auth boot 范畴，非本批 S28 缺陷）。撞上时重登一次继续；返回是否重登过（进证据串）。
 */
async function gotoTopology(page: Page, nav: () => Promise<unknown>): Promise<boolean> {
  await nav()
  const kicked = await page
    .getByRole('button', { name: '登录' })
    .waitFor({ state: 'visible', timeout: 5_000 })
    .then(() => true)
    .catch(() => false)
  if (kicked) await loginV2(page, '/v2/routes/topology')
  return kicked
}

/**
 * 边「存在且已绘」断言（S28-V 修复）：auto 布局会把新节点排在父节点同一行 → 父→子边退化为
 * 水平直线（路径包围盒高 = 0）。Playwright toBeVisible 走包围盒启发式，对零高路径判 hidden
 * （S28-V 探针实证：整条祖先链 computed visibility 全为 visible、d 非空、stroke 正常，仅包围盒
 * 高 0）——用户看到的是正常的 1.6px 描边，不缺渲染。改按「testid 挂载恰 1 条 + path
 * getTotalLength > 0」断言几何真实存在。
 */
async function expectEdgeDrawn(edge: Locator): Promise<void> {
  await expect(edge).toHaveCount(1)
  await expect
    .poll(
      async () => {
        const p = edge.locator('path').first()
        if ((await p.count()) === 0) return 0
        return p.evaluate((el) => (el as SVGPathElement).getTotalLength())
      },
      { timeout: 15_000 }
    )
    .toBeGreaterThan(0)
}

/** 夹具 = 自建后置目标路由 + 自建分发父路由（首分支 PATH CONTAINS 指向该目标，priority=1） */
async function createDispatchFixture(
  page: Page,
  stamp: string
): Promise<{ targetId: string; parentId: string; targetName: string }> {
  const targetName = `e2e_${stamp}_t`
  const target = await apiCall(page, 'POST', '/v1/routes', {
    route_name: targetName,
    route_type: 'BACKEND',
    path: `/e2e/${stamp}/t/**`,
    upstream_url: 'http://127.0.0.1:19001',
    sort_order: 1,
  })
  const targetId = String(target.payload?.data?.id ?? target.payload?.id ?? '')
  expect(targetId, '夹具目标路由应创建成功').toBeTruthy()
  const parent = await apiCall(page, 'POST', '/v1/routes', {
    route_name: `e2e_${stamp}_p`,
    route_type: 'DISPATCH',
    path: `/e2e/${stamp}/**`,
    conditions: [
      {
        condition_type: 'PATH',
        operator: 'CONTAINS',
        condition_key: `/e2e/${stamp}/t`,
        condition_value: `/e2e/${stamp}/t`,
        target_route_id: targetId,
        priority: 1,
      },
    ],
  })
  const parentId = String(parent.payload?.data?.id ?? parent.payload?.id ?? '')
  expect(parentId, '夹具分发父路由应创建成功').toBeTruthy()
  return { targetId, parentId, targetName }
}

/** 服务端布局当前 version（字符串，Long→String 契约；缺记录 "0"）——GET 走页面 fetch，
 *  13-03 的路由层处理器对 GET 透传，此处拿到的始终是服务端真值 */
async function layoutVersion(page: Page): Promise<string> {
  const res = await apiCall(page, 'GET', '/v1/ui/layouts/route-topology')
  const rec = res.payload?.data ?? res.payload ?? {}
  return String(rec.version ?? '')
}

// ── S29-P：自动排版钉（13-08/09）共用零件 ─────────────────────────────────────
/** 手动布局夹具（拦截应答固定内容，只进页面内存）：-104/-105 放在明显偏离自动位置的坐标
 *  （自动位置：-104 在 api_gateway 子树第 3 列的行带上、-105 在根路由列 x=348）。非空
 *  positions 是「有手动位置」态的前提（空 = 按钮置灰，13-08/09 都进不了执行分支）。 */
const MANUAL_FIXTURE: Record<string, { x: number; y: number }> = {
  'backend--104': { x: 1400, y: 30 },
  'backend--105': { x: 40, y: 640 },
}

/** 1px 容差坐标比对（readAutoGeom 的内联 left/top 是整数舞台坐标；任一侧缺位 = false） */
function near(p: { x: number; y: number } | null, q: { x: number; y: number } | null): boolean {
  if (!p || !q) return false
  return Math.abs(p.x - q.x) <= 1 && Math.abs(p.y - q.y) <= 1
}

/** 布局接管（零透传口径同 13-03，但 GET 一并接管）：注册【前】先真实读一次 version 作头值；
 *  此后页面视角里 GET /v1/ui/layouts/route-topology 恒回固定手动布局夹具（version 900，
 *  只进页面内存随上下文销毁）、PATCH / DELETE 本地 fulfill 并计数、宽匹配兜底收口形态外写。
 *  unroute() 幂等撤掉全部拦截（尾读 version 前调用一次；finally 再调一次兜失败路径）——
 *  自动排版的实现是 DELETE 服务端布局，而开发库 gw_ui_layout 存着用户自己拖的布局，
 *  任何钉都绝不许把它透传到真实后端。 */
interface LayoutIntercept {
  versionBefore: string
  intercepted: Array<{ method: string; body: string }>
  escapedCount: () => number
  unroute: () => Promise<void>
}

async function interceptLayoutWithManualFixture(
  page: Page,
  fixturePositions: Record<string, { x: number; y: number }>
): Promise<LayoutIntercept> {
  const versionBefore = await layoutVersion(page)
  const intercepted: Array<{ method: string; body: string }> = []
  let escaped = 0
  const fulfillOk = async (route: Route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        code: 0,
        success: true,
        message: 'ok',
        data: { layout_key: 'route-topology', layout: { v: 1, positions: {} }, version: '900', updated_by: null, updated_at: null },
      }),
    })
  }
  const widePred = (url: URL) => url.pathname.toLowerCase().includes('/ui/layouts')
  const layoutPred = (url: URL) => url.pathname.startsWith('/v1/ui/layouts/')
  const wideHandler = async (route: Route) => {
    escaped += 1
    await fulfillOk(route)
  }
  const layoutHandler = async (route: Route) => {
    const req = route.request()
    if (req.method() === 'GET') {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          success: true,
          message: 'ok',
          data: {
            layout_key: 'route-topology',
            layout: { v: 1, positions: fixturePositions },
            version: '900',
            updated_by: null,
            updated_at: null,
          },
        }),
      })
      return
    }
    intercepted.push({ method: req.method(), body: req.postData() ?? '' })
    await fulfillOk(route)
  }
  // 先注册宽兜底、后注册精确匹配（Playwright 后注册者优先）——与 13-03 同款收口
  await page.route(widePred, wideHandler)
  await page.route(layoutPred, layoutHandler)
  return {
    versionBefore,
    intercepted,
    escapedCount: () => escaped,
    unroute: async () => {
      await page.unroute(widePred, wideHandler)
      await page.unroute(layoutPred, layoutHandler)
    },
  }
}

/** 自动布局几何读数（包围盒口径，单次 evaluate 快照）：
 *  - gwDelta = 网关中心 cy − 根路由组中心 cy（根 = 没有「非网关来源」边指向的路由节点，
 *    与布局侧 rootCenters 同一定义）；
 *  - kidDelta = api_gateway(-100) 中心 cy − 其子节点首尾中心 cy（兄弟按子树 DFS 序占连续
 *    行带 → 首尾即 min/max，不依赖 DOM 顺序）；布局侧父中心 = 首尾子中心平均，二者应相等；
 *  - pos104/pos105 = 两颗钉节点内联 left/top（舞台坐标，与 pan/zoom 缩放无关）。
 *  读不到时给 1e9 让 expect.poll 超时显形，不静默通过。 */
interface AutoGeomRead {
  gwDelta: number
  kidDelta: number
  roots: number
  kids: number
  pos104: { x: number; y: number } | null
  pos105: { x: number; y: number } | null
}

function readAutoGeom(page: Page): Promise<AutoGeomRead> {
  return page.evaluate(() => {
    const cyOf = (el: Element) => {
      const b = el.getBoundingClientRect()
      return b.top + b.height / 2
    }
    const centers = new Map<string, number>()
    for (const el of Array.from(document.querySelectorAll('.topo-node'))) {
      const key = (el.getAttribute('data-testid') ?? '').slice('topo-node-'.length)
      if (key) centers.set(key, cyOf(el))
    }
    const eidOf = (key: string) => key.replace(/^(dispatch|backend)-/, '')
    const targets = new Set<string>()
    const kids100: string[] = []
    for (const el of Array.from(document.querySelectorAll('.topo-edge'))) {
      // 边 testid = topo-edge-<fromEid>-<toEid>；负数 id 自带连字符 → 末段 -?\d+$ 拆出 to
      const m = /^topo-edge-(.+?)-(-?\d+)$/.exec(el.getAttribute('data-testid') ?? '')
      if (!m) continue
      if (m[1] !== 'gw') targets.add(m[2]) // gw→根 的合成边不计入（布局侧同样不建 parentOf）
      if (m[1] === '-100') kids100.push(m[2])
    }
    const rootCy = Array.from(centers.entries())
      .filter(([k]) => /^(dispatch|backend)-/.test(k) && !targets.has(eidOf(k)))
      .map(([, c]) => c)
    const gw = centers.get('gateway')
    const kidCy = kids100
      .map((id) => centers.get(`backend-${id}`) ?? centers.get(`dispatch-${id}`))
      .filter((c): c is number => c != null)
    const gwDelta = gw != null && rootCy.length > 0 ? Math.abs(gw - (Math.min(...rootCy) + Math.max(...rootCy)) / 2) : 1e9
    const c100 = centers.get('dispatch--100') ?? centers.get('backend--100')
    const kidDelta = c100 != null && kidCy.length >= 2 ? Math.abs(c100 - (Math.min(...kidCy) + Math.max(...kidCy)) / 2) : 1e9
    const posOf = (key: string): { x: number; y: number } | null => {
      const st = document.querySelector(`[data-testid="topo-node-${key}"]`)?.getAttribute('style') ?? ''
      const l = /left:\s*(-?\d+(?:\.\d+)?)px/.exec(st)
      const t = /top:\s*(-?\d+(?:\.\d+)?)px/.exec(st)
      return l && t ? { x: Number(l[1]), y: Number(t[1]) } : null
    }
    return { gwDelta, kidDelta, roots: rootCy.length, kids: kidCy.length, pos104: posOf('backend--104'), pos105: posOf('backend--105') }
  })
}

test.describe('BL-13 路由拓扑钉（S28/S29）', () => {
  test.beforeEach(async ({ page }) => {
    await loginV2(page, '/v2/routes/topology')
  })

  test('13-01 (S28钉) 总览迷你图标签零遮挡 + 实时事件时间格式（U2 R1 / U1，只读）', async ({ page, shot, diag }) => {
    await page.goto('/v2/overview')
    await expect(page.getByTestId('topo-canvas')).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('.topo-node').first()).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('.topo-edge-label').first()).toBeVisible({ timeout: 20_000 })
    const boxes = await page.evaluate(() => {
      const box = (el: Element) => {
        const b = el.getBoundingClientRect()
        return { l: b.left, t: b.top, r: b.right, b: b.bottom }
      }
      return {
        labels: Array.from(document.querySelectorAll('.topo-edge-label')).map((el) => ({
          text: (el.textContent ?? '').trim(),
          ...box(el),
        })),
        nodes: Array.from(document.querySelectorAll('.topo-node')).map(box),
      }
    })
    expect(boxes.labels.length, '总览迷你图应渲染连线标签').toBeGreaterThan(0)
    const hits = boxes.labels
      .map((lb) => {
        const hit = boxes.nodes.find((nb) => lb.l < nb.r - 0.5 && lb.r > nb.l + 0.5 && lb.t < nb.b - 0.5 && lb.b > nb.t + 0.5)
        return hit ? `${lb.text}@[${lb.l.toFixed(0)},${lb.t.toFixed(0)}]` : null
      })
      .filter((x): x is string => x != null)
    expect(hits, `缺省布局标签应与所有节点包围盒零相交（U2 R1）；相交: ${hits.join(' | ')}`).toEqual([])
    // 「实时事件」时间（S28-U1）：可带 YYYY-MM-DD 前缀的 HH:mm；带日期的日期 ≠ 今天
    //（今天的事件无日期部分；开发库现有事件都是隔天的，恰好全是「带日期」形态）
    const times = (await page.locator('.event-time').allTextContents()).map((s) => s.trim())
    if (times.length > 0) {
      const now = new Date()
      const ymd = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
      const badFmt = times.filter((s) => !/^(?:\d{4}-\d{2}-\d{2} )?\d{2}:\d{2}$/.test(s))
      expect(badFmt, `事件时间应匹配 ^(YYYY-MM-DD )?HH:mm$；违规: ${badFmt.join(' | ')}`).toEqual([])
      const datedToday = times.filter((s) => s.startsWith(`${ymd} `))
      expect(datedToday, `带日期的事件日期应 ≠ 今天（今天的事件无日期部分）；违规: ${datedToday.join(' | ')}`).toEqual([])
    }
    await shot('topo', '13-01-overview-labels-events', false)
    writeEvidence('topo', '13-01-overview-labels-events', diag, `标签数=${boxes.labels.length}, 节点数=${boxes.nodes.length}, 事件时间条数=${times.length}`)
  })

  test('13-02 (S28钉) 路由拓扑页标签：要么与节点零相交、要么 data-overlap=true 底板兜底（U2 R2，只读）', async ({ page, shot, diag }) => {
    await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('.topo-node').first()).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('.topo-edge-label').first()).toBeVisible({ timeout: 20_000 })
    const data = await page.evaluate(() => {
      const box = (el: Element) => {
        const b = el.getBoundingClientRect()
        return { l: b.left, t: b.top, r: b.right, b: b.bottom }
      }
      return {
        labels: Array.from(document.querySelectorAll('.topo-edge-label')).map((el) => ({
          text: (el.textContent ?? '').trim(),
          overlap: el.getAttribute('data-overlap') === 'true',
          ...box(el),
        })),
        nodes: Array.from(document.querySelectorAll('.topo-node')).map(box),
      }
    })
    expect(data.labels.length, '路由拓扑页应渲染连线标签').toBeGreaterThan(0)
    const bad = data.labels
      .map((lb) => {
        const hit = data.nodes.some((nb) => lb.l < nb.r - 0.5 && lb.r > nb.l + 0.5 && lb.t < nb.b - 0.5 && lb.b > nb.t + 0.5)
        return hit && !lb.overlap ? `${lb.text} 与节点相交且无 data-overlap 底板` : null
      })
      .filter((x): x is string => x != null)
    expect(bad, `相交标签必须带 data-overlap=true 底板（U2 R2）；违规: ${bad.join(' | ')}`).toEqual([])
    const overlapN = data.labels.filter((lb) => lb.overlap).length
    await shot('topo', '13-02-topo-label-overlap-tolerant', false)
    writeEvidence('topo', '13-02-topo-label-overlap-tolerant', diag, `标签数=${data.labels.length}, 其中 overlap 底板=${overlapN}`)
  })

  // S28-U3 的页面级钉。零写入口径（票面）：任何钉不得留下会改动布局的副作用 —— 本用例把
  // /v1/ui/layouts/* 的全部写请求拦在 Playwright 路由层（本地 fulfill、绝不透传），并三重
  // 核对：形态外兜底 = 0（全部写都按预期 PATCH 形态拦下）；被拦恰 1 条 PATCH 且载荷位置 =
  // 节点拖前原位（就算透传也是 no-op）；服务端 layout version 前后一致。种子边 -100→-101 只读对照、绝不被拖。
  test('13-03 (S28钉) 拖动随动（U3）：夹具子节点拖动中连线/标签随动、无关边逐字不动、归位还原；布局写零透传 + 服务端 version 前后一致', async ({ page, shot, diag }) => {
    const stamp = uniq('drag')
    let targetId = ''
    let parentId = ''
    const interceptedWrites: Array<{ method: string; body: string }> = []
    let escapedWrites = 0
    // 本地 fulfill：信封 + UiLayoutRecord 同形，前端照常收口（version 只进本页内存，随上下文销毁）
    const fulfillOk = async (route: Route) => {
      await route.fulfill({
        status: 200,
        contentType: 'application/json',
        body: JSON.stringify({
          code: 0,
          success: true,
          message: 'ok',
          data: { layout_key: 'route-topology', layout: { v: 1, positions: {} }, version: '0', updated_by: null, updated_at: null },
        }),
      })
    }
    // 先注册宽匹配兜底（Playwright 后注册者优先：能落到这里的 = 形态超出 /v1/ui/layouts/ 预期）——
    // 任何布局写都在本地 fulfill、绝不透传服务端；escapedWrites 应恒为 0（S28-V 修复：
    // 旧写法把「被拦数」同时计进 passedWrites 再断言 =0，断言自相矛盾永假）
    await page.route((url) => url.pathname.toLowerCase().includes('/ui/layouts'), async (route) => {
      escapedWrites += 1
      await fulfillOk(route)
    })
    await page.route(
      (url) => url.pathname.startsWith('/v1/ui/layouts/'),
      async (route) => {
        const req = route.request()
        if (req.method() === 'GET') {
          await route.continue()
          return
        }
        interceptedWrites.push({ method: req.method(), body: req.postData() ?? '' })
        await fulfillOk(route)
      }
    )
    try {
      const fx = await createDispatchFixture(page, stamp)
      targetId = fx.targetId
      parentId = fx.parentId
      // 夹具经 API 建在「页面已加载」之后：拓扑页只在 mount 与 UI 创建收口（onRouteCreated →
      // reloadBoth）时重拉路由数据，API 侧变更不会自动上图 —— 整页导航让夹具节点进图
      //（S28-V 时序修复；导航不丢登录态，page.route 注册表也跨导航存续）
      const relogged = await gotoTopology(page, () => page.goto('/v2/routes/topology'))
      const child = page.getByTestId(`topo-node-backend-${targetId}`)
      await expect(child).toBeVisible({ timeout: 20_000 })
      const edge = page.getByTestId(`topo-edge-${parentId}-${targetId}`)
      await expectEdgeDrawn(edge)
      const label = page.getByTestId(`topo-edge-label-${parentId}-${targetId}`)
      const hasLabel = (await label.count()) > 0
      // 无关种子边（api_gateway -100 → user_service -101）只读对照；环境缺该边时退回任意其它边
      let other = page.getByTestId('topo-edge--100--101')
      if ((await other.count()) === 0) {
        const skip = `topo-edge-${parentId}-${targetId}`
        const tids = await page.evaluate(() =>
          Array.from(document.querySelectorAll('.topo-edge')).map((el) => el.getAttribute('data-testid') ?? '')
        )
        const pick = tids.find((t) => t && t !== skip)
        expect(pick, '页面应存在其它连线作无关对照').toBeTruthy()
        other = page.getByTestId(pick!)
      }
      await expectEdgeDrawn(other)
      const d0 = await edge.locator('path').getAttribute('d')
      expect(d0, '拖前连线应有几何 d').toBeTruthy()
      const otherD0 = await other.locator('path').getAttribute('d')
      const lx0 = hasLabel ? await label.getAttribute('x') : null
      const style0 = (await child.getAttribute('style')) ?? ''
      const ml = /left:\s*(-?\d+(?:\.\d+)?)px/.exec(style0)
      const mt = /top:\s*(-?\d+(?:\.\d+)?)px/.exec(style0)
      expect(ml && mt, `节点应有 left/top 内联几何（style="${style0}"）`).toBeTruthy()
      const baseX = Number(ml![1])
      const baseY = Number(mt![1])
      const versionBefore = await layoutVersion(page)
      const box = await child.boundingBox()
      expect(box, '夹具节点应有屏幕几何').toBeTruthy()
      const cx = box!.x + box!.width / 2
      const cy = box!.y + box!.height / 2
      // 按下 → 拖动 → 断言 → 归位松手（票面口径；Esc 取消通道不存在，见文件头注）
      await page.mouse.move(cx, cy)
      await page.mouse.down()
      await page.mouse.move(cx + 40, cy + 26, { steps: 5 })
      await expect.poll(async () => await edge.locator('path').getAttribute('d'), { timeout: 5_000 }).not.toBe(d0)
      if (hasLabel) {
        const lx1 = await label.getAttribute('x')
        expect(lx1, `拖动中标签 x 应随动（拖前 ${lx0}）`).not.toBe(lx0)
      }
      expect(await other.locator('path').getAttribute('d'), '拖动中无关节点连线应逐字原样（原引用约定）').toBe(otherD0)
      await shot('topo', '13-03-mid-drag-follow', false)
      // 归位松手：位移回零 → 上抛位置 = 原位 → 被拦 PATCH 载荷必须等于原位
      await page.mouse.move(cx, cy, { steps: 5 })
      await expect.poll(async () => await edge.locator('path').getAttribute('d'), { timeout: 5_000 }).toBe(d0!)
      await page.mouse.up()
      await expect.poll(async () => await edge.locator('path').getAttribute('d'), { timeout: 5_000 }).toBe(d0!)
      // 零写入核对（去抖 1s 后 PATCH 到达路由层）
      await expect.poll(() => interceptedWrites.length, { timeout: 8_000 }).toBe(1)
      expect(escapedWrites, `布局写应全部按预期形态被拦本地（形态外兜底 ${escapedWrites} 条）`).toBe(0)
      expect(interceptedWrites[0].method, `布局写应为 PATCH（实际 ${interceptedWrites[0].method}）`).toBe('PATCH')
      const payload = JSON.parse(interceptedWrites[0].body || '{}') as { positions?: Record<string, { x: number; y: number }> }
      const pos = payload.positions?.[`backend-${targetId}`]
      expect(pos, `PATCH 载荷应带被拖节点 backend-${targetId}（body=${interceptedWrites[0].body.slice(0, 200)}）`).toBeTruthy()
      expect(pos!.x, `PATCH 载荷 x=${pos!.x} 应=拖前原位 ${baseX}`).toBe(baseX)
      expect(pos!.y, `PATCH 载荷 y=${pos!.y} 应=拖前原位 ${baseY}`).toBe(baseY)
      const versionAfter = await layoutVersion(page)
      expect(versionAfter, `服务端布局 version 应前后一致（拖前 ${versionBefore} / 拖后 ${versionAfter}）`).toBe(versionBefore)
      await shot('topo', '13-03-drag-restored', false)
      writeEvidence(
        'topo',
        '13-03-drag-follow-zero-write',
        diag,
        `父=${parentId} 子=${targetId} 拦截写=${interceptedWrites.length} 形态外=${escapedWrites} 重登=${relogged ? 1 : 0} version ${versionBefore}→${versionAfter}`
      )
    } finally {
      // 自清：先删父分发（条件行随父行级联、解除对子路由的引用）再删目标；草稿直删
      await tryDeleteRoute(page, parentId)
      await tryDeleteRoute(page, targetId)
    }
  })

  // S28-U4b 主链路：菜单两项 → 页内窗体（URL 不变）→ 真实创建 + 自动挂载，接口逐项对账。
  // 布局零写守卫同票面铁律（本用例只选中 / 建路由，不拖节点）。
  test('13-04 (S28钉) 「＋」菜单 → 页内新建路由窗体 → 真实创建并挂到父分发（U4b）', async ({ page, shot, diag }) => {
    const stamp = uniq('u4b')
    let targetId = ''
    let parentId = ''
    let newId = ''
    try {
      const fx = await createDispatchFixture(page, stamp)
      targetId = fx.targetId
      parentId = fx.parentId
      // 夹具经 API 建在「页面已加载」之后：拓扑页只在 mount 与 UI 创建收口（onRouteCreated →
      // reloadBoth）时重拉路由数据，API 侧变更不会自动上图 —— reload 让夹具节点进图
      //（S28-V 时序修复；reload 不丢登录态，page.route 注册表也跨导航存续）
      await gotoTopology(page, () => page.reload())
      const dispatchNode = page.getByTestId(`topo-node-dispatch-${parentId}`)
      await expect(dispatchNode).toBeVisible({ timeout: 20_000 })
      await dispatchNode.click()
      await expect(dispatchNode).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      const add = page.getByTestId(`topo-node-add-dispatch-${parentId}`)
      await expect(add).toBeVisible({ timeout: 10_000 })
      await add.click()
      await expect(page.getByTestId('rt-menu-createDispatch')).toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('rt-menu-createRoute')).toBeVisible({ timeout: 10_000 })
      await page.getByTestId('rt-menu-createRoute').click()
      expect(new URL(page.url()).pathname, `页内创建不得跳页（现 URL=${page.url()}）`).toBe('/v2/routes/topology')
      await expect(page.getByTestId('rcd-dialog')).toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('rcd-submit'), '空表单「创建」应禁用').toBeDisabled()
      const newName = `e2e_${stamp}_new`
      const newPath = `/e2e/${stamp}/new/**`
      const newPrefix = `/e2e/${stamp}/new` // 路径去末尾通配 = 挂载条件值
      await page.getByTestId('rcd-name').fill(newName)
      await page.getByTestId('rcd-path').fill(newPath)
      await page.getByTestId('rcd-upstream').fill('http://127.0.0.1:19001')
      const plan = ((await page.getByTestId('rcd-attach-plan').innerText()) || '').trim()
      expect(plan, '带父进窗体应出现挂载计划句').toContain('PATH CONTAINS')
      expect(plan, `计划句应含路径前缀 ${newPrefix}（实际：${plan}）`).toContain(newPrefix)
      const apiMark = diag.apiCalls.length
      await submitWithRateLimitBackoff(page, {
        submit: page.getByTestId('rcd-submit'),
        onSuccess: () => expect(page.getByTestId('rcd-dialog')).toBeHidden({ timeout: 20_000 }),
        errorLocator: page.getByTestId('rcd-create-error'),
      })
      // 成功提示 + 新节点在图上且处于选中态 + 父→新节点连线存在
      await expect(page.locator('.el-message').filter({ hasText: '路由已创建' }).first()).toBeVisible({ timeout: 10_000 })
      const treeRes = await apiCall(page, 'GET', '/v1/routes')
      const created = flattenRoutes(treeRes.payload?.data ?? treeRes.payload).find((r) => r.route_name === newName)
      expect(created, '新路由应出现在路由清单').toBeTruthy()
      newId = String(created!.id)
      const newNode = page.getByTestId(`topo-node-backend-${newId}`)
      await expect(newNode).toBeVisible({ timeout: 20_000 })
      await expect(newNode).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      await expectEdgeDrawn(page.getByTestId(`topo-edge-${parentId}-${newId}`))
      // 接口对账：parent_route_id / decision-tree 恰 1 条 / priority=既有最大(1)+1 / PATH CONTAINS=路径去末尾通配
      const detail = await apiCall(page, 'GET', `/v1/routes/${newId}`)
      const drow = detail.payload?.data ?? detail.payload
      expect(String(drow?.parent_route_id ?? ''), '新路由 parent_route_id 应=夹具父分发').toBe(String(parentId))
      const dtRes = await apiCall(page, 'GET', `/v1/v2/routes/${parentId}/decision-tree`)
      const branches: Array<{ target_route_id?: string; priority?: number; condition?: Record<string, string> }> =
        (dtRes.payload?.data ?? dtRes.payload)?.children ?? []
      const mine = branches.filter((b) => String(b?.target_route_id ?? '') === newId)
      expect(mine, `父分发应恰有 1 条指向新路由的分支（分支数=${branches.length}）`).toHaveLength(1)
      expect(Number(mine[0]?.priority), `priority 应=夹具既有最大 1 + 1（实际 ${mine[0]?.priority}）`).toBe(2)
      expect(mine[0]?.condition?.condition_type, '挂载条件应为 PATH').toBe('PATH')
      expect(mine[0]?.condition?.operator, '挂载条件应为 CONTAINS').toBe('CONTAINS')
      expect(String(mine[0]?.condition?.condition_value ?? ''), `条件值应=路径去末尾通配 ${newPrefix}`).toBe(newPrefix)
      const layoutWrites = diag.apiCalls.slice(apiMark).filter((c) => c.includes('/v1/ui/layouts') && (c.includes(' PATCH ') || c.includes(' DELETE ')))
      expect(layoutWrites, `本用例不得发布局写（实际 ${layoutWrites.join(' | ')}）`).toEqual([])
      await shot('topo', '13-04-add-menu-create-route', false)
      writeEvidence('topo', '13-04-add-menu-create-route', diag, `父=${parentId} 新=${newId} 目标=${targetId} 计划句=${plan}`)
    } finally {
      await tryDeleteRoute(page, parentId)
      await tryDeleteRoute(page, newId)
      await tryDeleteRoute(page, targetId)
    }
  })

  // S28-U4b 分发形态：首分支目标下拉（现有 BACKEND 候选）可选 → 提交 → 新分发节点挂在父下。
  test('13-05 (S28钉) 「＋」→ 新建分发路由窗体：首分支目标下拉可选 → 真实创建挂到父分发（U4b）', async ({ page, shot, diag }) => {
    const stamp = uniq('u4bd')
    let targetId = ''
    let parentId = ''
    let newId = ''
    try {
      const fx = await createDispatchFixture(page, stamp)
      targetId = fx.targetId
      parentId = fx.parentId
      // 夹具经 API 建在「页面已加载」之后：拓扑页只在 mount 与 UI 创建收口（onRouteCreated →
      // reloadBoth）时重拉路由数据，API 侧变更不会自动上图 —— reload 让夹具节点进图
      //（S28-V 时序修复；reload 不丢登录态，page.route 注册表也跨导航存续）
      await gotoTopology(page, () => page.reload())
      const dispatchNode = page.getByTestId(`topo-node-dispatch-${parentId}`)
      await expect(dispatchNode).toBeVisible({ timeout: 20_000 })
      await dispatchNode.click()
      await expect(dispatchNode).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      await page.getByTestId(`topo-node-add-dispatch-${parentId}`).click()
      await page.getByTestId('rt-menu-createDispatch').click()
      await expect(page.getByTestId('rcd-dialog')).toBeVisible({ timeout: 10_000 })
      // DISPATCH 形态：无上游字段；首分支条件类型 / 算子 / 值 / 目标在场
      //（FcSelect 的 testid 会落在 fc-select 根 + 内层 el-select 两层 → 需 .first()，同 03/09 口径）
      expect(await page.getByTestId('rcd-upstream').count(), '分发形态不应有上游字段').toBe(0)
      await expect(page.getByTestId('rcd-branch-type').first()).toBeVisible()
      await expect(page.getByTestId('rcd-branch-value')).toBeVisible()
      // 首分支目标下拉可选：现有 BACKEND 候选里能选到夹具目标
      await page.getByTestId('rcd-branch-target').first().click()
      const opt = page.locator('.el-select-dropdown__item').filter({ hasText: fx.targetName }).first()
      await expect(opt).toBeVisible({ timeout: 10_000 })
      await opt.click()
      const newName = `e2e_${stamp}_d2`
      const newPath = `/e2e/${stamp}/d2/**`
      const newPrefix = `/e2e/${stamp}/d2`
      await page.getByTestId('rcd-name').fill(newName)
      await page.getByTestId('rcd-path').fill(newPath)
      await page.getByTestId('rcd-branch-value').fill(newPrefix)
      const plan = ((await page.getByTestId('rcd-attach-plan').innerText()) || '').trim()
      expect(plan, '分发形态（带父）也应出现挂载计划句').toContain('PATH CONTAINS')
      expect(plan, `计划句应含前缀 ${newPrefix}（实际：${plan}）`).toContain(newPrefix)
      const apiMark = diag.apiCalls.length
      await submitWithRateLimitBackoff(page, {
        submit: page.getByTestId('rcd-submit'),
        onSuccess: () => expect(page.getByTestId('rcd-dialog')).toBeHidden({ timeout: 20_000 }),
        errorLocator: page.getByTestId('rcd-create-error'),
      })
      const treeRes = await apiCall(page, 'GET', '/v1/routes')
      const created = flattenRoutes(treeRes.payload?.data ?? treeRes.payload).find((r) => r.route_name === newName)
      expect(created, '新分发应出现在路由清单').toBeTruthy()
      newId = String(created!.id)
      // 新分发节点挂在父节点下：节点在图上 + 父→新分发连线存在
      await expect(page.getByTestId(`topo-node-dispatch-${newId}`)).toBeVisible({ timeout: 20_000 })
      await expectEdgeDrawn(page.getByTestId(`topo-edge-${parentId}-${newId}`))
      const detail = await apiCall(page, 'GET', `/v1/routes/${newId}`)
      const drow = detail.payload?.data ?? detail.payload
      expect(String(drow?.route_type ?? ''), '新路由应为 DISPATCH').toBe('DISPATCH')
      expect(String(drow?.parent_route_id ?? ''), '新分发 parent_route_id 应=夹具父分发').toBe(String(parentId))
      const dtRes = await apiCall(page, 'GET', `/v1/v2/routes/${parentId}/decision-tree`)
      const branches: Array<{ target_route_id?: string; priority?: number; condition?: Record<string, string> }> =
        (dtRes.payload?.data ?? dtRes.payload)?.children ?? []
      const mine = branches.filter((b) => String(b?.target_route_id ?? '') === newId)
      expect(mine, `父分发指向新分发的分支应恰 1 条（分支数=${branches.length}）`).toHaveLength(1)
      expect(Number(mine[0]?.priority), `priority 应=夹具既有最大 1 + 1（实际 ${mine[0]?.priority}）`).toBe(2)
      expect(String(mine[0]?.condition?.condition_value ?? ''), `挂载条件值应=${newPrefix}`).toBe(newPrefix)
      const layoutWrites = diag.apiCalls.slice(apiMark).filter((c) => c.includes('/v1/ui/layouts') && (c.includes(' PATCH ') || c.includes(' DELETE ')))
      expect(layoutWrites, `本用例不得发布局写（实际 ${layoutWrites.join(' | ')}）`).toEqual([])
      await shot('topo', '13-05-add-menu-create-dispatch', false)
      writeEvidence('topo', '13-05-add-menu-create-dispatch', diag, `父=${parentId} 新分发=${newId} 目标=${targetId}`)
    } finally {
      // 先删夹具父分发（级联解除引用）→ 再删新分发（其首分支条件随行级联、解除对目标的引用）→ 目标
      await tryDeleteRoute(page, parentId)
      await tryDeleteRoute(page, newId)
      await tryDeleteRoute(page, targetId)
    }
  })

  // S28-U4b 失败态：第一次 POST conditions 被掐 → 「已创建未挂载」 → 重试恰补 1 条、
  // 绝不重复 createRoute（幂等）。夹具与 13-04 独立（互不串条件）。
  test('13-06 (S28钉) 挂载失败可重试且幂等：首条 conditions 请求 abort → 已创建未挂载 → 重试恰补 1 条、createRoute 仅 1 次', async ({ page, shot, diag }) => {
    const stamp = uniq('u4br')
    let targetId = ''
    let parentId = ''
    let newId = ''
    let condPosts = 0
    try {
      const fx = await createDispatchFixture(page, stamp)
      targetId = fx.targetId
      parentId = fx.parentId
      // 夹具经 API 建在「页面已加载」之后：拓扑页只在 mount 与 UI 创建收口（onRouteCreated →
      // reloadBoth）时重拉路由数据，API 侧变更不会自动上图 —— reload 让夹具节点进图
      //（S28-V 时序修复；reload 不丢登录态，page.route 注册表也跨导航存续）
      await gotoTopology(page, () => page.reload())
      // 夹具的首分支随 createRoute 落库、不经该端点 → 本端点只会有「挂载」的 POST
      await page.route(
        (url) => url.pathname === `/v1/routes/${parentId}/conditions`,
        async (route) => {
          if (route.request().method() !== 'POST') {
            await route.continue()
            return
          }
          condPosts += 1
          if (condPosts === 1) {
            await route.abort()
            return
          }
          await route.continue()
        }
      )
      const dispatchNode = page.getByTestId(`topo-node-dispatch-${parentId}`)
      await expect(dispatchNode).toBeVisible({ timeout: 20_000 })
      await dispatchNode.click()
      await expect(dispatchNode).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      await page.getByTestId(`topo-node-add-dispatch-${parentId}`).click()
      await page.getByTestId('rt-menu-createRoute').click()
      await expect(page.getByTestId('rcd-dialog')).toBeVisible({ timeout: 10_000 })
      const newName = `e2e_${stamp}_new`
      await page.getByTestId('rcd-name').fill(newName)
      await page.getByTestId('rcd-path').fill(`/e2e/${stamp}/r/**`)
      await page.getByTestId('rcd-upstream').fill('http://127.0.0.1:19001')
      const apiMark = diag.apiCalls.length
      await submitWithRateLimitBackoff(page, {
        submit: page.getByTestId('rcd-submit'),
        onSuccess: () => expect(page.getByTestId('rcd-not-attached')).toBeVisible({ timeout: 20_000 }),
        errorLocator: page.getByTestId('rcd-create-error'),
      })
      // 「已创建未挂载」态：原因可见、重试钮可用；createRoute 只发了一次
      await expect(page.getByTestId('rcd-not-attach-reason'), '未挂载态应给出原因').not.toHaveText('')
      await expect(page.getByTestId('rcd-retry-attach')).toBeEnabled()
      const creates = diag.apiCalls.slice(apiMark).filter((c) => c.includes(' POST /v1/routes') && !c.includes('/conditions'))
      expect(creates, `createRoute 应只发一次（实际 ${creates.join(' | ')}）`).toHaveLength(1)
      await page.getByTestId('rcd-retry-attach').click()
      await expect(page.getByTestId('rcd-dialog')).toBeHidden({ timeout: 20_000 })
      await expect(page.locator('.el-message').filter({ hasText: '路由已创建' }).first()).toBeVisible({ timeout: 10_000 })
      expect(condPosts, `POST conditions 应恰 2 次（1 abort + 1 重试放行；实际 ${condPosts}）`).toBe(2)
      // 接口对账：父分发指向该子路由的条件恰好一条（首次 abort 未落库、重试幂等不重复）
      const treeRes = await apiCall(page, 'GET', '/v1/routes')
      const created = flattenRoutes(treeRes.payload?.data ?? treeRes.payload).find((r) => r.route_name === newName)
      expect(created, '重试后新路由应在清单').toBeTruthy()
      newId = String(created!.id)
      const dtRes = await apiCall(page, 'GET', `/v1/v2/routes/${parentId}/decision-tree`)
      const branches: Array<{ target_route_id?: string }> = (dtRes.payload?.data ?? dtRes.payload)?.children ?? []
      const mine = branches.filter((b) => String(b?.target_route_id ?? '') === newId)
      expect(mine, `父分发指向该子路由的条件应恰好 1 条（分支数=${branches.length}）`).toHaveLength(1)
      const creates2 = diag.apiCalls.slice(apiMark).filter((c) => c.includes(' POST /v1/routes') && !c.includes('/conditions'))
      expect(creates2, `重试挂载后 createRoute 仍应只 1 次（实际 ${creates2.join(' | ')}）`).toHaveLength(1)
      const layoutWrites = diag.apiCalls.slice(apiMark).filter((c) => c.includes('/v1/ui/layouts') && (c.includes(' PATCH ') || c.includes(' DELETE ')))
      expect(layoutWrites, `本用例不得发布局写（实际 ${layoutWrites.join(' | ')}）`).toEqual([])
      await shot('topo', '13-06-retry-attach-idempotent', false)
      writeEvidence('topo', '13-06-retry-attach-idempotent', diag, `父=${parentId} 子=${newId} condPosts=${condPosts}`)
    } finally {
      await tryDeleteRoute(page, parentId)
      await tryDeleteRoute(page, newId)
      await tryDeleteRoute(page, targetId)
    }
  })

  // S30-U1：工具条两个新建入口改为页内窗体（与「＋」通道同一个 RouteCreateDialog）——只读钉：
  // 开窗 → 表单形态正确（BACKEND 有 upstream / DISPATCH 有首分支区）→ 取消关窗；URL 路径全程
  // 不变；零 POST /v1/routes（DISPATCH 开窗只拉目标候选 GET，不算创建请求）。不建任何数据。
  test('13-07a (S30钉) 工具条「新建路由」→ 页内窗体 BACKEND（URL 不变、取消关窗、零创建请求，只读）', async ({ page, diag }) => {
    await expect(page.getByTestId('rt-toolbar')).toBeVisible({ timeout: 20_000 })
    const apiMark = diag.apiCalls.length
    await page.getByTestId('rt-create').click()
    const dlg = page.getByTestId('rcd-dialog')
    await expect(dlg).toBeVisible({ timeout: 10_000 })
    await expect(page.getByTestId('rcd-upstream'), 'BACKEND 表单应有 upstream 字段').toBeVisible({ timeout: 10_000 })
    await expect(page).toHaveURL(/\/v2\/routes\/topology$/)
    await page.getByTestId('rcd-cancel').click()
    await expect(dlg).toBeHidden({ timeout: 10_000 })
    await expect(page).toHaveURL(/\/v2\/routes\/topology$/)
    const creates = diag.apiCalls.slice(apiMark).filter((c) => c.includes(' POST /v1/routes'))
    expect(creates, `工具条新建不得发创建请求（实际 ${creates.join(' | ')}）`).toEqual([])
    writeEvidence('topo', '13-07a-toolbar-create-dialog', diag)
  })

  test('13-07b (S30钉) 工具条「新建分发路由」→ 页内窗体 DISPATCH（URL 不变、取消关窗、零创建请求，只读）', async ({ page, diag }) => {
    await expect(page.getByTestId('rt-toolbar')).toBeVisible({ timeout: 20_000 })
    const apiMark = diag.apiCalls.length
    await page.getByTestId('rt-create-dispatch').click()
    const dlg = page.getByTestId('rcd-dialog')
    await expect(dlg).toBeVisible({ timeout: 10_000 })
    await expect(page.getByTestId('rcd-branch-type'), 'DISPATCH 表单应有首分支区').toBeVisible({ timeout: 10_000 })
    await expect(page).toHaveURL(/\/v2\/routes\/topology$/)
    await page.getByTestId('rcd-cancel').click()
    await expect(dlg).toBeHidden({ timeout: 10_000 })
    await expect(page).toHaveURL(/\/v2\/routes\/topology$/)
    const creates = diag.apiCalls.slice(apiMark).filter((c) => c.includes(' POST /v1/routes'))
    expect(creates, `工具条新建分发不得发创建请求（实际 ${creates.join(' | ')}）`).toEqual([])
    writeEvidence('topo', '13-07b-toolbar-create-dispatch-dialog', diag)
  })

  // S29-U1 主链路（S29-P 钉）。自动排版 = 清手动位置回树布局 + 10s 撤销窗口；实现是 DELETE
  // 服务端布局 —— 本钉把布局 GET/写全部拦在 Playwright 路由层（本地 fulfill、绝不透传），
  // 头尾各一次真实接口读 version 断言一致（见 interceptLayoutWithManualFixture 头注）。
  test('13-08 (S29钉) 自动排版 + 撤销：无确认框、节点回自动布局（网关/-100 对中，容差 1px）、撤销条 + 按钮置灰提示、撤销还原手动坐标；布局写零透传', async ({ page, shot, diag }) => {
    const ic = await interceptLayoutWithManualFixture(page, MANUAL_FIXTURE)
    try {
      // 整页导航让拦截应答进图（beforeEach 那次装载读到的是真实布局，不带夹具坐标）
      await gotoTopology(page, () => page.goto('/v2/routes/topology'))
      const autoBtn = page.getByTestId('topo-auto-layout')
      await expect(autoBtn, '带文字「自动排版」钮应渲染（admin 有 route:edit）').toBeVisible({ timeout: 20_000 })
      await expect(autoBtn, '有手动位置 → 可用且提示=自动排版').toBeEnabled()
      await expect(autoBtn).toHaveAttribute('title', '自动排版')
      // 两颗钉节点确实在手动坐标上（拦截 GET 生效；内联 left/top = 舞台坐标，缩放无关）
      await expect
        .poll(
          async () => {
            const g = await readAutoGeom(page)
            return near(g.pos104, MANUAL_FIXTURE['backend--104']) && near(g.pos105, MANUAL_FIXTURE['backend--105'])
          },
          { timeout: 15_000 }
        )
        .toBe(true)
      await autoBtn.click()
      // 无确认框（口径同 helpers v2Confirm：只数可见的 fc-confirm-dialog，壳层常驻隐藏 modal 不算）
      await expect(page.locator('.fc-dialog.fc-confirm-dialog:visible')).toHaveCount(0)
      // 撤销条出现：已自动排版 + 倒计时 + 撤销钮可用
      await expect(page.getByTestId('rt-undo-bar')).toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('rt-layout-undo')).toContainText('已自动排版')
      await expect(page.getByTestId('rt-layout-undo-countdown')).toHaveText(/^\d+s$/)
      await expect(page.getByTestId('rt-layout-undo-btn')).toBeEnabled()
      // 节点回自动位置：网关中心 ≈ 根路由组中心、-100 中心 ≈ 其子节点首尾中心（包围盒，容差 1px）
      await expect
        .poll(
          async () => {
            const g = await readAutoGeom(page)
            return Math.max(g.gwDelta, g.kidDelta)
          },
          { timeout: 10_000 }
        )
        .toBeLessThanOrEqual(1)
      const gAuto = await readAutoGeom(page)
      expect(gAuto.roots, '应能从图上识别出根路由组（对中读数才成立）').toBeGreaterThan(0)
      expect(gAuto.kids, 'api_gateway 应有 ≥2 个子节点参与首尾对中').toBeGreaterThanOrEqual(2)
      expect(gAuto.pos104, '-104 节点应在图上').toBeTruthy()
      expect(gAuto.pos105, '-105 节点应在图上').toBeTruthy()
      expect(near(gAuto.pos104, MANUAL_FIXTURE['backend--104']), '-104 应离开手动坐标').toBe(false)
      expect(near(gAuto.pos105, MANUAL_FIXTURE['backend--105']), '-105 应离开手动坐标').toBe(false)
      // 按钮转置灰 + 提示「当前已是自动排版」
      await expect(autoBtn, '手动位置清空 → 按钮置灰').toBeDisabled()
      await expect(autoBtn).toHaveAttribute('title', '当前已是自动排版')
      await shot('topo', '13-08-auto-layout-done', false)
      // 10s 窗口内撤销：手动坐标逐个还原（容差 1px）、撤销条消失、按钮恢复可用
      await page.getByTestId('rt-layout-undo-btn').click()
      await expect
        .poll(
          async () => {
            const g = await readAutoGeom(page)
            return near(g.pos104, MANUAL_FIXTURE['backend--104']) && near(g.pos105, MANUAL_FIXTURE['backend--105'])
          },
          { timeout: 10_000 }
        )
        .toBe(true)
      await expect(page.getByTestId('rt-undo-bar')).toBeHidden({ timeout: 10_000 })
      await expect(autoBtn, '撤销后手动位置回来 → 按钮恢复可用').toBeEnabled()
      await expect(autoBtn).toHaveAttribute('title', '自动排版')
      await shot('topo', '13-08-undo-restored', false)
      // 零透传核对：被拦 DELETE 恰 1 次、PATCH ≥1 次（撤销写回的去抖 PATCH，1s 内到达）、形态外兜底 0
      await expect
        .poll(() => ic.intercepted.filter((w) => w.method === 'PATCH').length, { timeout: 8_000 })
        .toBeGreaterThanOrEqual(1)
      expect(ic.intercepted.filter((w) => w.method === 'DELETE'), `被拦 DELETE 应恰 1 次（实际 ${JSON.stringify(ic.intercepted.map((w) => w.method))}）`).toHaveLength(1)
      expect(ic.escapedCount(), `布局写应全部被拦本地（形态外兜底 ${ic.escapedCount()} 条）`).toBe(0)
      // 撤掉拦截后真实接口尾读 version：与头值一致 = 开发库的用户布局零改动
      await ic.unroute()
      const versionAfter = await layoutVersion(page)
      expect(versionAfter, `服务端布局 version 应前后一致（前 ${ic.versionBefore} / 后 ${versionAfter}）`).toBe(ic.versionBefore)
      writeEvidence(
        'topo',
        '13-08-auto-layout-undo-zero-write',
        diag,
        `拦截=${JSON.stringify(ic.intercepted.map((w) => w.method))} 形态外=${ic.escapedCount()} version ${ic.versionBefore}→${versionAfter} 对中偏差=${JSON.stringify({ gw: gAuto.gwDelta, kid: gAuto.kidDelta, roots: gAuto.roots, kids: gAuto.kids })}`
      )
    } finally {
      await ic.unroute()
    }
  })

  // S29-U1 超时分支（S29-P 钉）：不点撤销，撤销条约 10s 自行消失 —— 落定后节点保持自动
  // 位置、按钮仍置灰；零透传口径与 13-08 相同（超时路径只有那次被拦 DELETE、无 PATCH 写回）。
  test('13-09 (S29钉) 自动排版超时落定：撤销条约 10s 自行消失后节点保持自动位置、按钮仍置灰；布局写零透传', async ({ page, shot, diag }) => {
    const ic = await interceptLayoutWithManualFixture(page, MANUAL_FIXTURE)
    try {
      await gotoTopology(page, () => page.goto('/v2/routes/topology'))
      const autoBtn = page.getByTestId('topo-auto-layout')
      await expect(autoBtn).toBeVisible({ timeout: 20_000 })
      await expect(autoBtn).toBeEnabled()
      await expect
        .poll(
          async () => {
            const g = await readAutoGeom(page)
            return near(g.pos104, MANUAL_FIXTURE['backend--104']) && near(g.pos105, MANUAL_FIXTURE['backend--105'])
          },
          { timeout: 15_000 }
        )
        .toBe(true)
      await autoBtn.click()
      await expect(page.getByTestId('rt-layout-undo-btn')).toBeVisible({ timeout: 10_000 })
      // 回自动位置（对中口径同 13-08），记下此刻坐标
      await expect
        .poll(
          async () => {
            const g = await readAutoGeom(page)
            return Math.max(g.gwDelta, g.kidDelta)
          },
          { timeout: 10_000 }
        )
        .toBeLessThanOrEqual(1)
      const gAuto = await readAutoGeom(page)
      // 不撤销：等撤销条自己消失（10s 窗口 + 余量；toBeHidden 对已卸载元素也判 hidden）
      await expect(page.getByTestId('rt-undo-bar')).toBeHidden({ timeout: 16_000 })
      // 落定：节点保持自动位置（与刚点完时一致，容差 1px）、按钮仍置灰 + 提示
      const gSettled = await readAutoGeom(page)
      expect(near(gSettled.pos104, gAuto.pos104), '超时后 -104 应保持自动位置').toBe(true)
      expect(near(gSettled.pos105, gAuto.pos105), '超时后 -105 应保持自动位置').toBe(true)
      expect(near(gSettled.pos104, MANUAL_FIXTURE['backend--104']), '超时后不应回到手动坐标').toBe(false)
      await expect(autoBtn).toBeDisabled()
      await expect(autoBtn).toHaveAttribute('title', '当前已是自动排版')
      await shot('topo', '13-09-auto-layout-timeout', false)
      // 零透传核对：被拦 DELETE 恰 1 次、无 PATCH 写回（超时不落任何写）、形态外兜底 0、version 前后一致
      expect(ic.intercepted.filter((w) => w.method === 'DELETE'), `被拦 DELETE 应恰 1 次（实际 ${JSON.stringify(ic.intercepted.map((w) => w.method))}）`).toHaveLength(1)
      expect(ic.intercepted.filter((w) => w.method === 'PATCH'), `超时路径不应有 PATCH（实际 ${JSON.stringify(ic.intercepted.map((w) => w.method))}）`).toHaveLength(0)
      expect(ic.escapedCount(), `布局写应全部被拦本地（形态外兜底 ${ic.escapedCount()} 条）`).toBe(0)
      await ic.unroute()
      const versionAfter = await layoutVersion(page)
      expect(versionAfter, `服务端布局 version 应前后一致（前 ${ic.versionBefore} / 后 ${versionAfter}）`).toBe(ic.versionBefore)
      writeEvidence(
        'topo',
        '13-09-auto-layout-timeout-zero-write',
        diag,
        `拦截=${JSON.stringify(ic.intercepted.map((w) => w.method))} 形态外=${ic.escapedCount()} version ${ic.versionBefore}→${versionAfter}`
      )
    } finally {
      await ic.unroute()
    }
  })

  // S29-P 只读补钉：总览迷你图「完整可见」——13-01 已钉标签零相交，这里补图不溢出卡片：
  // 所有 .topo-node 包围盒都落在 .topo-scroll 可视区内、容器无内部滚动条（总览不吃服务端
  // 布局、本钉只读，无任何拦截）。
  test('13-10 (S29钉) 总览迷你图完整可见：所有节点包围盒都在 .topo-scroll 可视区内、无内部滚动条（只读）', async ({ page, shot, diag }) => {
    await page.goto('/v2/overview')
    await expect(page.getByTestId('topo-canvas')).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('.topo-node').first()).toBeVisible({ timeout: 20_000 })
    const fit = await page.evaluate(() => {
      const scroll = document.querySelector('.topo-scroll')
      if (!scroll) return null
      const s = scroll.getBoundingClientRect()
      const bad = Array.from(document.querySelectorAll('.topo-node'))
        .map((el) => ({ key: el.getAttribute('data-testid') ?? '?', b: el.getBoundingClientRect() }))
        .filter(({ b }) => b.left < s.left - 0.5 || b.top < s.top - 0.5 || b.right > s.right + 0.5 || b.bottom > s.bottom + 0.5)
        .map(({ key, b }) => `${key}@[${Math.round(b.left)},${Math.round(b.top)},${Math.round(b.right)},${Math.round(b.bottom)}]`)
      return {
        bad,
        overflowX: scroll.scrollWidth - scroll.clientWidth,
        overflowY: scroll.scrollHeight - scroll.clientHeight,
        nodes: document.querySelectorAll('.topo-node').length,
      }
    })
    expect(fit, '总览页应有 .topo-scroll 容器').toBeTruthy()
    expect(fit!.nodes, '总览迷你图应渲染节点').toBeGreaterThan(0)
    expect(fit!.bad, `所有节点应完整落在 .topo-scroll 可视区内；出界: ${fit!.bad.join(' | ')}`).toEqual([])
    expect(fit!.overflowX, `无横向内部滚动（scrollWidth−clientWidth=${fit!.overflowX}）`).toBeLessThanOrEqual(1)
    expect(fit!.overflowY, `无纵向内部滚动（scrollHeight−clientHeight=${fit!.overflowY}）`).toBeLessThanOrEqual(1)
    await shot('topo', '13-10-overview-fully-visible', false)
    writeEvidence('topo', '13-10-overview-fully-visible', diag, `节点数=${fit!.nodes} 横向溢出=${fit!.overflowX} 纵向溢出=${fit!.overflowY}`)
  })
})
