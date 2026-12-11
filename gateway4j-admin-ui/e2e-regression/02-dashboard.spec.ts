import { test, expect, loginV2, writeEvidence, uniq, apiCall, v2Confirm } from './helpers'

/**
 * BL-02 监控大盘（v2 重定位迁移，P4e 步 5 收官）
 *
 * v2 把旧 /dashboard 拆成三个面（旧四 Tab 形态不再存在）：
 *   /v2/monitor           —— 网关级大盘：KPI 五卡 mon-kpi-*、实时流条 mon-stream-badge、
 *                            上游健康单卡 mon-upstream-card、慢路由 Top5 mon-slow-card、
 *                            状态码 donut mon-donut、网关时序 mon-chart-qps/latency + mon-range-seg
 *   /v2/overview          —— 拓扑（手绘 SVG topo-node-*，非 VueFlow）+ 待办/事件/上游卡
 *   /v2/routes/:id/detail —— 单路由四联图 dtl-chart-{qps,latency,error,status}（替代旧按路由指标 Tab）
 *
 * 逐条重定位映射（裁决口径：网关级→monitor 对应点；按路由/拓扑→overview 或 detail；无对应→c 类裁掉）：
 *   02-01 统计卡片渲染     → monitor KPI 五卡（P0-2 数字护栏随迁至 mon-kpi-hits，formatHits 口径）
 *   02-02 路由状态表格     → monitor 上游健康卡 mon-upstream-card（v2 运行态健康唯一落点）
 *   02-03 状态表关键词搜索 → c 类：v2 无路由状态表，搜索无落点（路由检索归 /v2/routes，03 已覆盖）
 *   02-04 状态表分段筛选   → c 类：v2 无 全部/健康 分段（健康聚合在上游卡 mon-up-bad，无筛选交互）
 *   02-05 指标工具栏       → monitor 时序工具条 mon-range-seg + mon-autorefresh-switch + mon-last-refresh
 *                             （路由选择器/粒度分段 c 类缺口：网关级无按路由下拉，粒度随时间档映射不外露）
 *   02-06 趋势图渲染       → monitor mon-chart-qps 手绘 SVG polyline（v2 弃 ECharts canvas）
 *   02-07 拓扑渲染         → overview topo-canvas + topo-node-*（SVG 关系图；S14-U2 起
 *                             固定合成节点为 client/gateway/chain 三个）
 *   02-08 状态行点击跳详情 → c 类：monitor/overview 均无行点击跳转入口（源码无 @click 处理器），
 *                             进详情入口归路由列表 act-detail（03 已覆盖），缺口不造数
 *   02-09 范围切换重渲染   → monitor mon-range-seg 切档 → time_range=7d 重拉落 API 证据
 *   02-10 自动刷新+最近刷新 → monitor mon-autorefresh-switch + mon-last-refresh（24 小时制 P0 护栏随迁）
 *   02-11 拓扑节点数对账   → overview topo-node 数 = /v1/monitor/topology nodes + 3（S14-U2 起
 *                             固定合成节点 client/gateway/chain 三个，原 +2）
 *   02-12 未选路由空态     → detail dtl-charts 四联图 4 图卡恒渲染（有图或显式空态，绝不空白）
 *
 * 覆盖缺口（v2 产品裁减留痕，契约 §4.5）：旧「路由状态 Tab」的路由级运行状态表
 * （关键词搜索 / 全部-健康分段 / 行点击跳详情）在 v2 无对应面，c 类 3 条不迁移。
 */
test.describe('BL-02 监控大盘', () => {
  test.beforeEach(async ({ page }) => {
    await loginV2(page, '/v2/monitor')
  })

  test('02-01 大盘页面加载：KPI 五卡渲染（P0-2 数字护栏）', async ({ page, shot, diag }) => {
    // 五张聚合卡：命中/QPS/P95/错误率/连接数（trafficFailed 时值退 '—'，卡壳仍渲染）
    const tids = ['mon-kpi-hits', 'mon-kpi-qps', 'mon-kpi-p95', 'mon-kpi-error', 'mon-kpi-connections']
    for (const tid of tids) {
      await expect(page.getByTestId(tid), `KPI 卡 ${tid} 应渲染`).toBeVisible({ timeout: 20_000 })
    }
    // P0-2: 命中总量必须是正常数字格式（Long→String 契约下字符串求和不得退化为 "000..." 拼接）；
    // v2 formatHits 口径：纯整数或 k/M/B 缩写（如 12k / 1.2M / 3.4B），流量失败退 '—'
    const hitsText = ((await page.getByTestId('mon-kpi-hits').locator('.kpi-v').textContent()) ?? '').trim()
    expect(hitsText, '命中总量应为数字/kMB 缩写或 —，不得出现连续 0 拼接').toMatch(/^(\d+(\.\d+)?[kMB]?|—)$/)
    expect(hitsText, '命中总量不得出现 13 个 0 式拼接').not.toMatch(/^0{2,}/)
    writeEvidence('dashboard', '02-01-monitor-kpi-cards', diag, `mon-kpi-hits 文本: ${hitsText}`)
    await shot('dashboard', '02-01-monitor-kpi-cards')
  })

  test('02-02 上游健康卡渲染（原路由状态表重定位）', async ({ page, shot, diag }) => {
    await expect(page.getByTestId('mon-upstream-card')).toBeVisible({ timeout: 20_000 })
    // v2 运行态健康唯一落点：上游健康行（mon-up-row-{id}）或显式空态（mon-upstream-empty）；
    // 可达性异常时另有聚合条 mon-up-bad。旧路由状态表（名称/状态/上游/请求数/错误率五列）已砍除。
    const rows = page.locator('[data-testid^="mon-up-row-"]')
    const n = await rows.count()
    const emptyVisible = await page.getByTestId('mon-upstream-empty').isVisible().catch(() => false)
    expect(n > 0 || emptyVisible, '上游健康卡应渲染健康行或显式空态').toBe(true)
    let extra = `上游健康行数: ${n}`
    if (n > 0) {
      const badVisible = await page.getByTestId('mon-up-bad').isVisible().catch(() => false)
      extra += `, 异常聚合条: ${badVisible}`
    }
    await shot('dashboard', '02-02-monitor-upstream-card')
    writeEvidence('dashboard', '02-02-monitor-upstream-card', diag, extra)
  })

  test('02-05 时序工具条：时间范围分段 + 自动刷新开关 + 最近刷新（原指标工具栏重定位）', async ({ page, shot, diag }) => {
    const seg = page.getByTestId('mon-range-seg')
    await expect(seg).toBeVisible({ timeout: 20_000 })
    // 时间范围三档：近 1 小时 / 近 24 小时 / 近 7 天（默认 24h）
    await expect(seg.getByRole('radio')).toHaveCount(3)
    await expect(page.getByTestId('mon-autorefresh-switch')).toBeVisible()
    await expect(page.getByTestId('mon-last-refresh')).toBeVisible()
    // c 类缺口：旧指标工具栏的「路由选择器 + 粒度分段」在 v2 网关级大盘无对应
    //（按路由时序落 /v2/routes/:id/detail dtl-chart-*；粒度由时间档显式映射不外露）
    await shot('dashboard', '02-05-monitor-ts-toolbar')
    writeEvidence('dashboard', '02-05-monitor-ts-toolbar', diag)
  })

  test('02-06 时序图渲染：QPS SVG polyline（原 ECharts canvas 重定位）', async ({ page, shot, diag }) => {
    await expect(page.getByTestId('mon-chart-qps')).toBeVisible({ timeout: 20_000 })
    // v2 弃 ECharts canvas 改手绘 SVG：data_points 非空即渲染 polyline（本环境恒回 snapshot 数据点）
    const svg = page.getByTestId('mon-chart-qps').locator('svg.ts-chart')
    await expect(svg, 'QPS 图应渲染 SVG 折线序列').toBeVisible({ timeout: 15_000 })
    const latencySvg = page.getByTestId('mon-chart-latency').locator('svg.ts-chart')
    await expect(latencySvg, '延迟分位图应渲染 SVG 折线').toBeVisible({ timeout: 15_000 })
    await shot('dashboard', '02-06-monitor-qps-chart')
    writeEvidence('dashboard', '02-06-monitor-qps-chart', diag)
  })

  test('02-09 时间范围切换后网关时序重拉重渲染', async ({ page, shot, diag }) => {
    const seg = page.getByTestId('mon-range-seg')
    await expect(seg).toBeVisible({ timeout: 20_000 })
    // 默认 24h → 切第三档「近 7 天」（FcSegmented radio 按 nth 序号点击，可访问名会拼组名不稳）
    const items = seg.getByRole('radio')
    await items.nth(2).click()
    await expect(items.nth(2)).toHaveAttribute('aria-checked', 'true')
    // 重渲染证据：切档触发 /v1/monitor/gateway/timeseries?time_range=7d 重拉
    await expect
      .poll(() => diag.apiCalls.some((c) => c.includes('time_range=7d')), { timeout: 15_000 })
      .toBe(true)
    // 切档后图表仍渲染（loadEpoch 竞态守卫下不闪空）
    await expect(page.getByTestId('mon-chart-qps').locator('svg.ts-chart')).toBeVisible({ timeout: 15_000 })
    await shot('dashboard', '02-09-monitor-range-switch')
    writeEvidence('dashboard', '02-09-monitor-range-switch', diag)
  })

  test('02-10 自动刷新开关 + 最近刷新时间（24 小时制 P0 护栏）', async ({ page, shot, diag }) => {
    const sw = page.getByTestId('mon-autorefresh-switch').getByRole('switch')
    await expect(sw).toBeVisible({ timeout: 20_000 })
    const last = page.getByTestId('mon-last-refresh')
    const before = ((await last.textContent()) ?? '').trim()
    // v2 默认 autoRefresh=true（5s interval）：关→开一个来回，等一个刷新节拍后时间戳必须前进
    expect(await sw.getAttribute('aria-checked')).toBe('true')
    await sw.click()
    expect(await sw.getAttribute('aria-checked')).toBe('false')
    await sw.click()
    expect(await sw.getAttribute('aria-checked')).toBe('true')
    // 条件等待：自动刷新节拍（5s interval）让「最近刷新」时间戳前进——轮询直到
    // 文本变化即代表刷新真实发生，替代固定 6000ms
    await expect
      .poll(async () => ((await last.textContent()) ?? '').trim(), { timeout: 20_000 })
      .not.toBe(before)
    const after = ((await last.textContent()) ?? '').trim()
    await shot('dashboard', '02-10-monitor-autorefresh')
    expect(after, '开启自动刷新后应显示「最近刷新」时间').toMatch(/最近刷新/)
    // P0-2: 最近刷新必须是 24 小时制 HH:mm:ss，不允许 locale 漂移出的 12 小时制（如 1:31:28 AM）
    expect(after, '最近刷新时间应为 24 小时制 HH:mm:ss').toMatch(/\d{2}:\d{2}:\d{2}/)
    expect(after, '最近刷新时间不得出现 12 小时制 AM/PM').not.toMatch(/[AP]M/i)
    expect(after, '自动刷新节拍后时间戳应前进').not.toBe(before)
    writeEvidence('dashboard', '02-10-monitor-autorefresh', diag, `before=${before} / after=${after}`)
  })

  test('02-07 拓扑渲染（overview SVG 关系图，原 VueFlow 拓扑 Tab 重定位）', async ({ page, shot, diag }) => {
    await page.goto('/v2/overview')
    await expect(page.getByTestId('topo-canvas')).toBeVisible({ timeout: 20_000 })
    // v2 拓扑为手绘 SVG（非 VueFlow）：client/gateway/chain 固定节点 + 后端动态节点（可达 15s，重页防超时）
    const nodes = page.locator('[data-testid^="topo-node-"]')
    await expect(nodes.first()).toBeVisible({ timeout: 15_000 })
    const n = await nodes.count()
    await shot('dashboard', '02-07-overview-topology')
    writeEvidence('dashboard', '02-07-overview-topology', diag, `拓扑节点数: ${n}`)
  })

  test('02-11 拓扑节点数与后端 /v1/monitor/topology 一致（含固定 client/gateway/chain 合成节点）', async ({ page, shot, diag }) => {
    await page.goto('/v2/overview')
    const nodes = page.locator('[data-testid^="topo-node-"]')
    await expect(nodes.first()).toBeVisible({ timeout: 20_000 })
    // 拓扑接口返回裸 {nodes, edges}（无信封包裹）；兼容信封形态取 nodes 数
    const api = await page.evaluate(async () => {
      const tok = localStorage.getItem('gw4j_token')
      const r = await fetch('/v1/monitor/topology', { headers: { Authorization: 'Bearer ' + tok } })
      const j = await r.json()
      return (j.nodes ?? (j.data ?? {}).nodes ?? []).length
    })
    // 动态节点随拓扑接口异步挂载（client/gateway/chain 合成节点先行渲染，立即计数必竞态）
    // —— 轮询 UI 计数至与 后端+3 对平（后端 0 节点时 3===0+3 即刻对平，不误伤空库）
    await expect
      .poll(() => nodes.count(), { timeout: 20_000 })
      .toBe(api + 3)
    const uiNodes = await nodes.count()
    await shot('dashboard', '02-11-overview-topology-count')
    // S14-U2：v2 在后端 nodes 之上恒补 client/gateway/chain 三个合成节点（Overview.vue 布局层固定注入）
    expect(uiNodes, `拓扑节点数应=后端 ${api} + 3 合成节点(client/gateway/chain)`).toBe(api + 3)
    writeEvidence('dashboard', '02-11-overview-topology-count', diag, `UI 节点数=${uiNodes}, 后端节点数=${api}`)
  })

  test('02-12 单路由指标四联图恒渲染（原未选路由空态重定位）', async ({ page, shot, diag }) => {
    // 旧语义「未选路由时指标区不空白」在 v2 转译：网关级大盘无路由选择态，按路由指标
    // 唯一落点=detail 四联图 —— 必须渲染 4 张图卡（数据缺失显式 dtl-chart-empty 占位/错误条）
    await page.goto('/v2/routes/-100/detail')
    await expect(page.getByTestId('dtl-charts')).toBeVisible({ timeout: 20_000 })
    const chartCards = await page.locator('[data-testid^="dtl-chart-"]').count()
    expect(chartCards, '四联图应渲染 4 张图卡（qps/latency/error/status）').toBe(4)
    const errBanner = await page.getByTestId('dtl-charts-error').isVisible().catch(() => false)
    await shot('dashboard', '02-12-detail-charts')
    writeEvidence('dashboard', '02-12-detail-charts', diag, `图卡数=${chartCards}, 时序错误条=${errBanner}`)
  })

  // S25-F2b（S25钉）拓扑总览原地侧栏管理路由段插件：单击路由节点 → 侧栏 rpp-panel 打开
  // 且节点选中 → rpp-add 添加一个内置插件 → 节点 topo-route-plugins-{id} chips 出现该名字
  // → rpp-unbind-{binding_id} + 确认 → chips 消失。夹具路由保持 DRAFT（/v1/monitor/topology
  // 不过滤状态，草稿节点照常渲染；不发布对数据面零影响，S24-06d 同款口径）。添加优先复用
  // 库里已有 BUILTIN 定义行（rpp-add 走 ensureDefinitionRow：已有定义直接绑、不新建行）。
  test('S25-F2b (S25钉) 拓扑单击路由 → 侧栏管理路由段插件：rpp-panel 打开、添加上 chips、解绑消失', async ({ page, shot, diag }) => {
    const id = uniq('e2e_topo')
    let routeId: string | null = null
    let bindingId: string | null = null
    let pluginName = ''
    let usedTypeKey = ''
    try {
      // 夹具路由（beforeEach 已登录 /v2/monitor，token 在 localStorage，apiCall 可用）
      const route = await apiCall(page, 'POST', '/v1/routes', {
        route_name: id,
        route_type: 'BACKEND',
        path: `/e2e/topo/${id}/**`,
        upstream_url: 'http://127.0.0.1:19001',
        sort_order: 1,
      })
      routeId = String(route.payload?.data?.id ?? route.payload?.id ?? '')
      expect(routeId, '夹具路由应创建成功').toBeTruthy()

      // 选一个「已有 BUILTIN 定义行」的内置类型键（复用定义行，不新建；跳过 rate-limiter，
      // 定义配置 {} = limit 缺省 0 全站 429，S24 起的既知陷阱）
      const typesRes = await apiCall(page, 'GET', '/v1/plugins/builtin-types')
      const tdata = typesRes.payload?.data ?? typesRes.payload
      const types: any[] = Array.isArray(tdata) ? tdata : tdata?.records ?? []
      const pageRes = await apiCall(page, 'GET', '/v1/plugins?page=1&page_size=200')
      const pdata = pageRes.payload?.data ?? pageRes.payload
      const rows: any[] = Array.isArray(pdata) ? pdata : pdata?.records ?? []
      const pick = types.find((tp) => tp.plugin_id !== 'rate-limiter' && rows.some((r) => r.plugin_type === 'BUILTIN' && r.plugin_id === tp.plugin_id))
        ?? types.find((tp) => tp.plugin_id !== 'rate-limiter')
      expect(pick, '内置目录应有可添加的类型').toBeTruthy()
      usedTypeKey = String(pick.plugin_id)
      pluginName = String(pick.plugin_name)

      await page.goto('/v2/overview')
      await expect(page.getByTestId('topo-canvas')).toBeVisible({ timeout: 20_000 })
      // 拓扑出现夹具节点（拓扑不过滤状态：DRAFT 也上拓扑，带 route_status）
      const node = page.getByTestId(`topo-node-backend-${routeId}`)
      await expect(node).toBeVisible({ timeout: 20_000 })
      await shot('dashboard', 'S25-F2b-topo-node', false)

      // 单击路由节点 → 节点选中 + 侧栏面板打开
      await node.click()
      await expect(node).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      await expect(page.getByTestId('rpp-panel')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('rpp-route-select')).toBeVisible({ timeout: 10_000 })

      // rpp-add 添加内置插件（本路由空绑定 → 全部目录项可点，无 added 置灰态）
      await page.getByTestId('rpp-add').click()
      await expect(page.getByTestId('rpp-add-picker')).toBeVisible({ timeout: 10_000 })
      await page.getByTestId(`rpp-pick-${usedTypeKey}`).click()
      await expect(page.getByTestId('rpp-add-picker')).toBeHidden({ timeout: 15_000 })

      // 路由段卡出现（binding_id 对账 listBindings）+ changed → 拓扑重拉 → 节点 chips 出现插件名
      const listRes = await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`)
      const ldata = listRes.payload?.data ?? listRes.payload
      const lrows: any[] = Array.isArray(ldata) ? ldata : ldata?.records ?? []
      bindingId = lrows.map((b) => String(b.binding_id ?? '')).find(Boolean) ?? null
      expect(bindingId, '添加后应能对账到绑定行').toBeTruthy()
      await expect(page.getByTestId(`rpp-card-${bindingId}`)).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`topo-route-plugins-${routeId}`)).toContainText(pluginName, { timeout: 20_000 })
      await shot('dashboard', 'S25-F2b-panel-add', false)
      writeEvidence('dashboard', 'S25-F2b-topo-route-panel', diag,
        `夹具=${id}; route=${routeId}; type=${usedTypeKey}(${pluginName}); binding=${bindingId}`)

      // rpp-unbind + 确认 → 节点 chips 消失（S27-I1：v2Confirm 只返回定位器不动作，
      // 必须 .click() —— 首轮 E2E 漏点确认，弹窗停在原地、解绑从未发生，chips 20s 不消失）
      await page.getByTestId(`rpp-unbind-${bindingId}`).click()
      await v2Confirm(page).click()
      await expect(page.getByTestId(`topo-route-plugins-${routeId}`)).toBeHidden({ timeout: 20_000 })
      bindingId = null
      await shot('dashboard', 'S25-F2b-panel-unbind', false)
    } finally {
      // 收尾：兜底解绑（用例中途断言失败时）→ 删路由（DRAFT 直删）
      if (routeId && bindingId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}/plugins/${bindingId}`)
        } catch {
          /* best-effort */
        }
      }
      if (routeId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}`)
        } catch {
          /* best-effort */
        }
      }
    }
  })

  // S26-F2（S26钉）路由拓扑页（/v2/routes/topology，总览拓扑的去指标变体）：节点数 = 后端
  // /v1/monitor/topology nodes + 1（S26-F3 追加 B 起：gateway 起点模式，固定合成只剩「网关集群」
  // 一个，原 +3 为 client/gateway/chain 三个）；本页不渲染任何指标 / 健康 DOM（KPI 四卡 /
  // 待处理 / 实时事件 / 上游健康 / 数据来源徽章同位不出现）。只读页不造夹具：单击页面上既有的
  // 路由节点（dispatch-/backend- 前缀；开发库基线路由 ≥1，空库则跳过点击段）→ rt-side 侧栏
  // rt-tabs 出现且默认「概览」标签选中（S27-W1 起右栏 = 概览/插件双标签，rpp-panel 不再直开；
  // S25-F2b 面板复用、S26-F3 追加 A 起右栏固定两列常驻）→ 切「插件」标签 rpp-panel 打开
  // → rpp-close 关闭回占位态。
  test('S26-F2 (S26钉) 路由拓扑页：节点数=后端+1、无指标/健康 DOM，单击路由节点 → 概览标签 → 插件标签 → rpp-panel 打开', async ({ page, shot, diag }) => {
    await page.goto('/v2/routes/topology')
    await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    const nodes = page.locator('[data-testid^="topo-node-"]')
    await expect(nodes.first()).toBeVisible({ timeout: 20_000 })
    const api = await page.evaluate(async () => {
      const tok = localStorage.getItem('gw4j_token')
      const r = await fetch('/v1/monitor/topology', { headers: { Authorization: 'Bearer ' + tok } })
      const j = await r.json()
      return (j.nodes ?? (j.data ?? {}).nodes ?? []).length
    })
    await expect.poll(() => nodes.count(), { timeout: 20_000 }).toBe(api + 1)
    for (const tid of ['kpi-requests', 'pending-card', 'events-card', 'upstream-card', 'overview-source-hint']) {
      expect(await page.getByTestId(tid).count(), `${tid} 不应出现在路由拓扑页`).toBe(0)
    }
    const uiNodes = await nodes.count()
    await shot('dashboard', 'S26-F2-route-topology', false)
    writeEvidence('dashboard', 'S26-F2-route-topology', diag, `UI 节点数=${uiNodes}, 后端节点数=${api}`)

    // S27-W1 起单击路由节点不再直开 rpp-panel：右栏先出「概览/插件」标签页（默认概览），
    // 路由插件面板（S25-F2b 复用的 rpp-panel）在「插件」标签后——先钉默认选中态，再切标签开面板。
    const routeNode = page.locator('[data-testid^="topo-node-dispatch-"], [data-testid^="topo-node-backend-"]').first()
    if ((await routeNode.count()) > 0) {
      await routeNode.click()
      await expect(page.getByTestId('rt-tabs')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('rt-tab-overview'), '默认应停在「概览」标签').toHaveAttribute('aria-selected', 'true')
      await expect(page.getByTestId('rt-tab-plugins')).toHaveAttribute('aria-selected', 'false')
      await page.getByTestId('rt-tab-plugins').click()
      await expect(page.getByTestId('rt-tab-plugins')).toHaveAttribute('aria-selected', 'true')
      await expect(page.getByTestId('rpp-panel')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('rt-side')).toBeVisible()
      await page.getByTestId('rpp-close').click()
      await expect(page.getByTestId('rpp-panel')).toBeHidden({ timeout: 10_000 })
    }
  })

  // S26-F3（S26钉）路由拓扑页放大缩小与平移：工具条（topo-zoom-*，「＋」= topo-zoom-in 缩放钮，
  // 非节点上的「＋」）可见 → 初始适应百分比 → 点两次 ＋ 百分比变化 → 点「适应」回到初始值；
  // 空白背景拖动平移后地图变换变化且无节点被选中；简单单击节点仍选中（S27-W1 起经「插件」
  // 标签开 rpp-panel）。S27-F1a 起从节点起拖 = 移动节点（回写布局、多用户共用），E2E 钉绝不
  // 能拖节点——原「从节点起拖不平移 / 松手 click 不选中」段随该语义退役，「拖动不选中」由
  // 空白拖动段继续钉住。
  test('S26-F3 (S26钉) 路由拓扑工具条：适应→＋×2→适应复位；拖空白平移且不选中（不拖节点）；单击节点经插件标签开面板', async ({ page, shot, diag }) => {
    await page.goto('/v2/routes/topology')
    await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('[data-testid^="topo-node-"]').first()).toBeVisible({ timeout: 20_000 })
    const bar = page.getByTestId('topo-zoom-toolbar')
    await expect(bar).toBeVisible({ timeout: 20_000 })
    const level = page.getByTestId('topo-zoom-level')
    const initial = ((await level.textContent()) ?? '').trim()
    await page.getByTestId('topo-zoom-in').click()
    await page.getByTestId('topo-zoom-in').click()
    const zoomed = ((await level.textContent()) ?? '').trim()
    expect(zoomed, '点两次 ＋ 后百分比应变化').not.toBe(initial)
    await shot('dashboard', 'S26-F3-topo-zoomed', false)
    await page.getByTestId('topo-zoom-fit').click()
    await expect(level).toHaveText(initial)

    const stageStyle = () => page.evaluate(() => document.querySelector('.topo-stage')?.getAttribute('style') ?? '')
    // fit 下舞台小于视口（两轴居中钳住，拖不动是限位设计行为）→ 先 ＋ 两次放大再验证拖动平移
    await page.getByTestId('topo-zoom-in').click()
    await page.getByTestId('topo-zoom-in').click()
    const card = await page.getByTestId('rt-canvas').boundingBox()
    expect(card, '画布卡应有几何').toBeTruthy()
    // S27-F1a 起从节点起拖 = 移动节点（会写布局）——起拖点必须先量后拖、确定落在空白背景上
    //（节点 / 连线标签 / 缩放工具条之外，且命中元素在拓扑视口内）。S26-FV3 的「最低节点底边
    // +24」在放大后会被钳回卡内而落到节点或标签上：改为卡内扫网格，逐点 elementFromPoint 验空。
    const blank = await page.evaluate(() => {
      const card2 = document.querySelector('[data-testid="rt-canvas"]')!.getBoundingClientRect()
      const isBlank = (x: number, y: number): boolean => {
        const el = document.elementFromPoint(x, y)
        if (!el) return false
        return !!(el.closest('[data-testid="rt-canvas"] .topo-viewport')
          && !el.closest('[data-testid^="topo-node-"]')
          && !el.closest('.topo-edge-label')
          && !el.closest('[data-testid="topo-zoom-toolbar"]'))
      }
      // 拖动全程 (+120, +80) 留在卡内：候选点向左上收；步长 40px 物理像素逐点验
      for (let gy = card2.top + 40; gy < card2.bottom - 130; gy += 40) {
        for (let gx = card2.left + 40; gx < card2.right - 160; gx += 40) {
          if (isBlank(gx, gy)) return { x: gx, y: gy }
        }
      }
      return null
    })
    expect(blank, '画布内应存在确定的空白背景点（节点 / 连线标签 / 工具条之外）').toBeTruthy()
    const sx = blank!.x
    const sy = blank!.y
    const beforeDrag = await stageStyle()
    await page.mouse.move(sx, sy)
    await page.mouse.down()
    for (let i = 1; i <= 10; i++) {
      await page.mouse.move(sx + i * 12, sy + i * 8, { steps: 1 })
      await page.waitForTimeout(40)
    }
    await page.mouse.up()
    await page.waitForTimeout(200)
    expect(await stageStyle(), '空白处拖动后地图应平移').not.toBe(beforeDrag)
    expect(await page.locator('[data-testid^="topo-node-"][data-selected="true"]').count(), '拖动空白处不应选中任何节点').toBe(0)

    // S27-F1a 起从节点起拖 = 移动节点并回写布局（PATCH /v1/ui/layouts/route-topology，多用户
    // 共用数据）——E2E 钉绝不能拖节点，原「从节点起拖不平移 / 松手 click 不选中」两断言编码的
    // 旧行为（节点拖动是 no-op）已不存在，随该语义退役；「拖动不应选中任何节点」由上面的空白
    // 拖动段继续钉住。
    // 单击节点仍选中：data-selected 置位后右栏（S27-W1 双标签）默认停在「概览」，rpp-panel
    // 在「插件」标签后——切标签再断言面板打开。
    const routeNode = page.locator('[data-testid^="topo-node-dispatch-"], [data-testid^="topo-node-backend-"]').first()
    if ((await routeNode.count()) > 0) {
      await routeNode.click()
      await expect(routeNode).toHaveAttribute('data-selected', 'true', { timeout: 10_000 })
      await expect(page.getByTestId('rt-tabs')).toBeVisible({ timeout: 10_000 })
      await page.getByTestId('rt-tab-plugins').click()
      await expect(page.getByTestId('rpp-panel')).toBeVisible({ timeout: 20_000 })
    }
    await shot('dashboard', 'S26-F3-topo-panzoom', false)
    writeEvidence('dashboard', 'S26-F3-topo-panzoom', diag, `初始=${initial}; 放大后=${zoomed}`)
  })

  // S26-F4b（S26钉）路由拓扑页点「网关集群」→ 右栏共享段面板 scp-panel 打开，面板卡片数
  // （scp-card-*，含 DISABLED 置灰尾）= GET /v1/plugins/global-chain 的 chain 长度。
  // 只读对账：不做任何写操作（开发库共享段是实播基线，条数随库、断言只对账接口长度）。
  test('S26-F4b (S26钉) 路由拓扑点网关集群 → scp-panel 打开，卡片数=global-chain 长度（只读）', async ({ page, shot, diag }) => {
    await page.goto('/v2/routes/topology')
    await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    const gw = page.getByTestId('topo-node-gateway')
    await expect(gw).toBeVisible({ timeout: 20_000 })
    await gw.click()
    await expect(page.getByTestId('scp-panel')).toBeVisible({ timeout: 20_000 })
    // 对账：接口 chain 全量（面板状态分桶但全量渲染 = ENABLED 在前 + DISABLED 置灰尾）
    const res = await apiCall(page, 'GET', '/v1/plugins/global-chain')
    const data = res.payload?.data ?? res.payload
    const chain: any[] = Array.isArray(data?.chain) ? data.chain : []
    await expect
      .poll(() => page.locator('[data-testid^="scp-card-"]').count(), { timeout: 20_000 })
      .toBe(chain.length)
    const n = await page.locator('[data-testid^="scp-card-"]').count()
    // 只读：不点任何开关 / 排序 / 位置配置 / 移出 / 添加（开发库共享段是实播基线）
    await shot('dashboard', 'S26-F4b-topo-shared-panel', false)
    writeEvidence('dashboard', 'S26-F4b-topo-shared-panel', diag, `scp-card 数=${n}, global-chain 长度=${chain.length}`)
  })

  // S27-W1（S27钉）路由拓扑页总接线（只读钉）：① 选中路由节点 → 右栏「概览/插件」标签页
  // （默认概览，切换到插件面板再切回）；② 右键路由节点 → 菜单 →「详情」进详情页（焦点回来源
  // 节点的断言归单测）；③ 选中节点出「＋」（网关恒在；分发节点存在才验）；④ 工具条「谁会接
  // 这个 URL」出结果条。不拖节点、不重置布局、不点删除/发布/下线 —— 布局是多用户共用数据，
  // 任何写动作都会污染真实环境（布局写请求是 PATCH /v1/ui/layouts/route-topology）。
  test('S27-W1 (S27钉) 路由拓扑总接线：概览/插件标签、右键菜单进详情、节点「＋」、谁会接结果条（只读）', async ({ page, shot, diag }) => {
    await page.goto('/v2/routes/topology')
    await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    await expect(page.locator('[data-testid^="topo-node-"]').first()).toBeVisible({ timeout: 20_000 })
    // 工具条挂上（谁会接 / 新建入口；S27-X1 起配置同步 chip 在地图卡卡头右端 = rt-sync-chip）
    await expect(page.getByTestId('rt-toolbar')).toBeVisible({ timeout: 20_000 })

    // ① 选中路由节点 → rt-tabs 出现、默认「概览」面板 → 切「插件」→ rpp-panel → 切回概览
    const routeNode = page.locator('[data-testid^="topo-node-dispatch-"], [data-testid^="topo-node-backend-"]').first()
    if ((await routeNode.count()) > 0) {
      await routeNode.click()
      await expect(page.getByTestId('rt-tabs')).toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('rt-tab-overview')).toBeVisible()
      await expect(page.getByTestId('rt-overview')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('rt-tab-plugins').click()
      await expect(page.getByTestId('rpp-panel')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('rt-tab-overview').click()
      await expect(page.getByTestId('rt-overview')).toBeVisible({ timeout: 10_000 })
      await shot('dashboard', 'S27-W1-topo-tabs', false)
    }

    // ② 右键路由节点 → 菜单出现 →「详情」进 /v2/routes/<id>/detail → 返回拓扑页
    const menuNode = page.locator('[data-testid^="topo-node-dispatch-"], [data-testid^="topo-node-backend-"]').first()
    if ((await menuNode.count()) > 0) {
      // S27-FV-W1-R(2a)：data-testid = topo-node-<key>（key = dispatch|backend-<routeId>），剥整段前缀才是路由 id
      const tid = (await menuNode.getAttribute('data-testid')) ?? ''
      const routeId = tid.replace(/^topo-node-(?:dispatch|backend)-/, '')
      await menuNode.click({ button: 'right' })
      await expect(page.getByTestId('rt-menu-detail')).toBeVisible({ timeout: 10_000 })
      await shot('dashboard', 'S27-W1-topo-menu', false)
      await page.getByTestId('rt-menu-detail').click()
      await expect(page).toHaveURL(new RegExp(`/v2/routes/${routeId}/detail`), { timeout: 15_000 })
      await page.goBack()
      await expect(page.getByTestId('rt-canvas')).toBeVisible({ timeout: 20_000 })
    }

    // ③ 选中节点出「＋」（可访问名来自 zoomLabels.addNode；网关恒在，分发存在才验）
    const gw = page.getByTestId('topo-node-gateway')
    await gw.click()
    const gwAdd = page.getByTestId('topo-node-add-gateway')
    await expect(gwAdd).toBeVisible({ timeout: 10_000 })
    const dispatchNode = page.locator('[data-testid^="topo-node-dispatch-"]').first()
    let dispatchCount = 0
    if ((await dispatchNode.count()) > 0) {
      await dispatchNode.click()
      // S27-FV-W1-R(2a)：「＋」钮 testid = topo-node-add-<key>（TopologyGraph `topo-node-add-${n.key}`），
      // key 只剥 topo-node- 前缀（S27-I1：误剥 dispatch-/backend- 段 → -106 与真实
      // topo-node-add-dispatch--106 对不上，定位器 0 命中判不可见）
      const dkey = ((await dispatchNode.getAttribute('data-testid')) ?? '').replace(/^topo-node-/, '')
      await expect(page.getByTestId(`topo-node-add-${dkey}`)).toBeVisible({ timeout: 10_000 })
      dispatchCount = await page.locator('[data-testid^="topo-node-dispatch-"]').count()
    }
    await shot('dashboard', 'S27-W1-topo-add', false)

    // ④ 「谁会接这个 URL」出结果条（未命中也是结果条 rt-who-none；预测失败才走 rt-who-error）
    await page.getByTestId('rt-who-input').fill(`/e2e/who/${uniq('w1')}`)
    await page.getByTestId('rt-who-go').click()
    await expect(page.getByTestId('rt-who-result')).toBeVisible({ timeout: 15_000 })
    writeEvidence('dashboard', 'S27-W1-topo-wiring', diag, `分发节点数=${dispatchCount}`)
    await shot('dashboard', 'S27-W1-topo-wiring', false)
  })

  // ── c 类注释保留（v2 无对应面，缺口不造数，契约 §4.5）─────────────────
  // test('02-03 路由状态 Tab：关键词搜索过滤生效', async ({ page }) => {
  //   // 旧页 .status-toolbar input 过滤 el-table 行；v2 监控面无路由状态表 → 搜索无落点
  //   //（路由检索能力归 /v2/routes 列表搜索，03-routes 已覆盖），缺口留痕不迁移
  // })
  //
  // test('02-04 路由状态 Tab：分段筛选切换（全部/健康）', async ({ page }) => {
  //   // 旧页 .status-toolbar FcSegmented 全部/健康筛选；v2 健康聚合在上游卡 mon-up-bad
  //   // 一条聚合条，无筛选交互控件 → 缺口留痕不迁移
  // })
  //
  // test('02-08 路由状态行点击可跳转到路由详情', async ({ page }) => {
  //   // 旧页 el-table 行点击跳 /routes/:id；v2 monitor/overview 源码均无行点击处理器
  //   //（mon-up-row / mon-slow-row / topo-node 无 @click 导航），进详情入口归路由列表
  //   // act-detail（03-routes 已覆盖）→ 缺口留痕不迁移
  // })
})
