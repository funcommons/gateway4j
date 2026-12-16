// BL-E 监控大盘 R2 回归脚本（HEAD 54c93e0，2026-12-15，D-02 复测主线）
// D-02 修复点：PluginExecutionFilter.exposeRoutePathPattern 沿 RESOLVED_ROUTE_KEY.dispatchPath
//   逆序回溯取 RULE 节点 path pattern → MetricsPlugin metricPath 写路由模式而非具体路径。
// 流量口径：502×10 = Host:api.example.com /api/order/list（dispatch -202→-302，8082 未起）；
//   404×5 = 无 Host /e2e/blx2/__none__（40400 fail-fast，O5 现状观察）。
// 场景补充（脚本前置探针已打，见 redis-metrics-probe-baseline.txt）：
//   /api/user/list（-201→-301 单跳）、a.demo.example.com /demo/ping（-101→-204→-302 多跳）。
// 直连 BACKEND：种子 SERVICE 行 path=NULL 且无谓词 → 不注册 SCG，无法构造（报告说明）。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
import { execSync } from 'child_process';

const OUT = '/tmp/gw4j-regress2/BL-E';
const BASE = 'http://localhost:9302';
const GW = 'http://localhost:9300';
const logf = fs.createWriteStream(OUT + '/run.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const S = { steps: {}, console: [], http4xx: [], monitorApi: [], loginAttempts: 0, traffic: {}, probes: { counted: 3, failFast: 6, note: 'script 前置探针 9 发：502×3(order/user/demo 多跳)+40400×6，已落 redis-metrics-probe-baseline.txt' } };

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
page.on('console', (m) => { if (m.type() === 'error') S.console.push(m.text().slice(0, 300)); });
page.on('pageerror', (e) => S.console.push('PAGEERROR: ' + String(e).slice(0, 300)));
page.on('response', (r) => {
  const u = r.url();
  if (u.includes('/v1/monitor/')) S.monitorApi.push(`${r.status()} ${r.request().method()} ${u.slice(u.indexOf('/v1'))}`);
  else if (r.status() >= 400 && !u.includes('/v1/monitor/')) S.http4xx.push(`${r.status()} ${r.request().method()} ${u.slice(0, 140)}`);
});

const shot = (name) => page.screenshot({ path: `${OUT}/${name}.png`, fullPage: false });
const dump = (name, obj) => fs.writeFileSync(`${OUT}/${name}.json`, JSON.stringify(obj, null, 2));
const redisDump = () => {
  try { return execSync('docker exec redis redis-cli hgetall gateway4j:metrics:routes 2>&1', { encoding: 'utf8' }); }
  catch (e) { return 'REDIS_ERR: ' + String(e).slice(0, 200); }
};

/** 页内 fetch（带 token） */
async function api(path) {
  return page.evaluate(async (p) => {
    const t = localStorage.getItem('gw4j_token');
    const res = await fetch(p, { headers: t ? { Authorization: `Bearer ${t}` } : {} });
    let j = null;
    try { j = await res.json(); } catch { /* empty */ }
    return { status: res.status, body: j };
  }, path);
}
const bizOk = (r) => r.status < 300 && !(r.body && typeof r.body.code === 'number' && r.body.code !== 0);

/** 打数据面流量（host 可空） */
function hit(path, host) {
  try {
    const h = host ? `-H 'Host: ${host}'` : '';
    const out = execSync(`curl -s -m 8 ${h} -o ${OUT}/.last-hit-body -w '%{http_code}' ${GW}${path}`, { encoding: 'utf8' });
    let code = '';
    try { code = (JSON.parse(fs.readFileSync(OUT + '/.last-hit-body', 'utf8')) || {}).code ?? ''; } catch { /* empty */ }
    return { status: Number(out), code };
  } catch (e) { return { status: -1, code: String(e).slice(0, 80) }; }
}
function fire(path, n, host) { const res = []; for (let i = 0; i < n; i++) res.push(hit(path, host)); return res; }
const sumStatus = (arr) => arr.reduce((m, r) => { m[`${r.status}/${r.code}`] = (m[`${r.status}/${r.code}`] || 0) + 1; return m; }, {});

/** 读 KPI 五卡 + 徽标 + 环状 + bucket + 流条 */
async function readKpi() {
  return page.evaluate(() => {
    const pick = (tid) => { const el = document.querySelector(`[data-testid="${tid}"]`); return el ? (el.textContent || '').trim() : null; };
    const tids = ['mon-kpi-hits', 'mon-kpi-qps', 'mon-kpi-p95', 'mon-kpi-error', 'mon-kpi-connections'];
    const kpi = {};
    for (const tid of tids) {
      const el = document.querySelector(`[data-testid="${tid}"]`);
      kpi[tid] = el ? { label: (el.querySelector('.kpi-lb')?.textContent || '').trim(), value: (el.querySelector('.kpi-v')?.textContent || '').trim() } : null;
    }
    const seg = (tid) => {
      const el = document.querySelector(`[data-testid="${tid}"]`);
      if (!el) return null;
      const name = (el.querySelector('.bucket-name')?.textContent || '').trim();
      const val = (el.querySelector('.bucket-val')?.textContent || '').trim();
      const pct = (el.querySelector('.bucket-pct')?.textContent || '').trim();
      return name ? `${name}=${val} (${pct})` : (el.textContent || '').trim();
    };
    const slowRows = [...document.querySelectorAll('[data-testid="mon-slow-card"] .slow-row')].map((r) => ({
      name: (r.querySelector('.slow-name')?.textContent || '').trim(),
      path: (r.querySelector('.slow-path')?.textContent || '').trim(),
      val: (r.querySelector('.slow-val')?.textContent || '').trim()
    }));
    const subtitle = (document.querySelector('.mon-subtitle, [class*="subtitle"], .mon-head-sub')?.textContent || '').trim() ||
      (document.querySelector('[data-testid="mon-page"] h1, [data-testid="mon-page"] .page-title')?.parentElement?.textContent || '').slice(0, 200).trim();
    return {
      kpi, lastRefresh: pick('mon-last-refresh'),
      streamState: document.querySelector('[data-testid="mon-stream-badge"]')?.getAttribute('data-state') || null,
      badgeRoutes: pick('mon-badge-routes'), badgeErrors: pick('mon-badge-errors'), badgeRequests: pick('mon-badge-requests'),
      ringTotal: pick('mon-ring-total'),
      buckets: { c2xx: seg('mon-bucket-c2xx'), c4xx: seg('mon-bucket-c4xx'), c5xx: seg('mon-bucket-c5xx') },
      srcHintVisible: !!document.querySelector('[data-testid="mon-source-hint"]'),
      srcHintText: (document.querySelector('[data-testid="mon-source-hint"]')?.textContent || '').trim(),
      tsSource: pick('mon-ts-source'), peak: pick('mon-kpi-peak'),
      slowRows, slowEmpty: (document.querySelector('[data-testid="mon-slow-empty"]')?.textContent || '').trim() || null,
      subtitle, url: location.href
    };
  });
}

// ── 登录（一个 context 贯穿；限流 10/min → 间隔 ≥8s）────────────────────────
await page.goto(BASE + '/v2/monitor');
await page.waitForTimeout(1500);
let loggedIn = false;
for (let i = 0; i < 4; i++) {
  if (!page.url().includes('/login')) { loggedIn = true; break; }
  S.loginAttempts++;
  await page.waitForTimeout(8500);
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForTimeout(3500);
}
if (!loggedIn && page.url().includes('/login')) {
  await shot('00-login-FAIL'); dump('00-state', S);
  log('[login] FAIL url=' + page.url()); logf.end(); await browser.close(); process.exit(1);
}
log('[login] ok attempts=' + S.loginAttempts + ' url=' + page.url());

// ══ D-02 Step1: 冷加载基线（01-baseline）══════════════════════════════════════
let base = null;
try {
  await page.waitForSelector('[data-testid="mon-page"]', { timeout: 15000 });
  await page.waitForTimeout(3000);
  base = await readKpi();
  await shot('01-baseline');
  dump('kpi-baseline', { ...base, redisProbeBaseline: fs.readFileSync(OUT + '/redis-metrics-probe-baseline.txt', 'utf8') });
  S.steps.s01 = { ok: Object.values(base.kpi).every((k) => k && k.value !== null), kpi: Object.fromEntries(Object.entries(base.kpi).map(([k, v]) => [k, v?.value])), ringTotal: base.ringTotal, buckets: base.buckets };
  log('[s01] baseline kpi=' + JSON.stringify(S.steps.s01.kpi) + ' ring=' + base.ringTotal + ' buckets=' + JSON.stringify(base.buckets));
} catch (e) { S.steps.s01 = { ok: false, err: String(e).slice(0, 250) }; await shot('01-baseline-FAIL'); log('[s01] FAIL ' + e); }

// ══ D-02 Step2: 打流量 502×10 + 404×5 → 等实时刷新 ≤90s → 02-after ════════════
let after = null, changedAt = null, refreshTicks = [];
try {
  const t502 = fire('/api/order/list', 10, 'api.example.com');
  const t404 = fire('/e2e/blx2/__none__', 5, null);
  S.traffic = { t502: sumStatus(t502), t404: sumStatus(t404), total: 15 };
  log('[s02] traffic 502=' + JSON.stringify(S.traffic.t502) + ' 404=' + JSON.stringify(S.traffic.t404));
  const t0 = Date.now();
  let lastTxt = base?.lastRefresh;
  const sig0 = JSON.stringify([base?.kpi, base?.ringTotal, base?.buckets]);
  while (Date.now() - t0 < 90000) {
    await page.waitForTimeout(2500);
    const now = await readKpi();
    if (now.lastRefresh !== lastTxt) { refreshTicks.push({ at: Math.round((Date.now() - t0) / 1000) + 's', to: now.lastRefresh }); lastTxt = now.lastRefresh; }
    if (JSON.stringify([now.kpi, now.ringTotal, now.buckets]) !== sig0) { changedAt = Math.round((Date.now() - t0) / 1000); after = now; break; }
  }
  if (!after) after = await readKpi();
  await shot('02-after');
  dump('kpi-after', { before: base, after, changedAtSec: changedAt, refreshTicks, traffic: S.traffic });
  if (changedAt === null) { // 90s 未变：手动整页刷新兜底
    await page.reload(); await page.waitForTimeout(3500);
    after = await readKpi();
    dump('kpi-manual-reload', after);
    await shot('02b-after-manual-reload');
  }
  S.steps.s02 = {
    ok: changedAt !== null,
    changedAtSec: changedAt, ticks: refreshTicks.length,
    kpiBefore: Object.fromEntries(Object.entries(base?.kpi || {}).map(([k, v]) => [k, v?.value])),
    kpiAfter: Object.fromEntries(Object.entries(after.kpi).map(([k, v]) => [k, v?.value])),
    ringBefore: base?.ringTotal, ringAfter: after.ringTotal,
    bucketsAfter: after.buckets
  };
  log('[s02] changedAt=' + changedAt + 's ticks=' + refreshTicks.length + ' kpiAfter=' + JSON.stringify(S.steps.s02.kpiAfter) + ' ring=' + after.ringTotal);
} catch (e) { S.steps.s02 = { ok: false, err: String(e).slice(0, 250) }; await shot('02-after-FAIL'); log('[s02] FAIL ' + e); }

// ══ D-02 Step3: Redis field 形态实拍（打流量后）+ 404 是否入计量（O5）═════════
try {
  const rd = redisDump();
  fs.writeFileSync(OUT + '/redis-metrics.txt', '== after script traffic (502x10 + 404x5) ==\n' + rd);
  const hasConcretePath = /\/api\/order\/list#/m.test(rd) || /\/e2e\/blx2/m.test(rd) || /\/demo\/ping#/m.test(rd);
  const patternFields = (rd.match(/\/(api\/order\*\*|api\/user\*\*|demo\/\*\*)#/g) || []).length;
  S.steps.s03 = {
    ok: patternFields >= 3 && !hasConcretePath,
    patternFields, hasConcretePath,
    blx2InRedis: rd.includes('blx2'),
    redisRaw: rd.split('\n').filter((l) => l.trim()).length,
    o5Note: '40400 无路由 fail-fast 不进插件链 → 预期 Redis 无 blx2 field、无 404 计量'
  };
  log('[s03] patternFields=' + patternFields + ' concretePathField=' + hasConcretePath + ' blx2InRedis=' + S.steps.s03.blx2InRedis);
} catch (e) { S.steps.s03 = { ok: false, err: String(e).slice(0, 250) }; log('[s03] FAIL ' + e); }

// ══ D-02 Step4: 监控接口 vs 页面读数一致性（api-vs-ui.json）═══════════════════
try {
  await page.waitForTimeout(5500); // 等一拍自动刷新对齐
  const ui = await readKpi();
  const ts = await api('/v1/monitor/routes/traffic-summary');
  const st = await api('/v1/monitor/routes/status');
  const tq = await api('/v1/monitor/gateway/timeseries?time_range=1h&granularity=1m');
  fs.writeFileSync(OUT + '/api-traffic-summary.json', JSON.stringify(ts, null, 2));
  fs.writeFileSync(OUT + '/api-route-status.json', JSON.stringify(st, null, 2));
  fs.writeFileSync(OUT + '/api-timeseries.json', JSON.stringify(tq, null, 2));
  const rows = bizOk(ts) ? (ts.body.data || []) : [];
  const sumHitsApi = rows.reduce((a, r) => a + (Number(r.hits_24h) || 0), 0);
  const errApi = rows.reduce((a, r) => a + (Number(r.errors) || 0), 0);
  const c5xxApi = rows.reduce((a, r) => a + (Number(r.status_codes?.c5xx) || 0), 0);
  const c4xxApi = rows.reduce((a, r) => a + (Number(r.status_codes?.c4xx) || 0), 0);
  const busyRows = rows.filter((r) => Number(r.hits_24h) > 0).map((r) => `${r.route_name}=${r.hits_24h}/err=${r.errors}/c5xx=${r.status_codes?.c5xx}/src=${r.source}`);
  const parseNum = (s) => { if (!s) return NaN; const m = String(s).replace(/,/g, '').match(/^([\d.]+)([kM]?)$/); if (!m) return NaN; return Number(m[1]) * (m[2] === 'k' ? 1000 : m[2] === 'M' ? 1e6 : 1); };
  const uiHits = parseNum(ui.kpi['mon-kpi-hits']?.value);
  const cmp = {
    apiTotalHits: sumHitsApi, uiKpiHitsRaw: ui.kpi['mon-kpi-hits']?.value, uiKpiHitsParsed: uiHits,
    apiErrors: errApi, uiKpiErrorRaw: ui.kpi['mon-kpi-error']?.value,
    apiC5xx: c5xxApi, uiBucketC5xx: ui.buckets.c5xx, apiC4xx: c4xxApi, uiBucketC4xx: ui.buckets.c4xx,
    busyRows, ringTotalUi: ui.ringTotal,
    // p95：API 有值时页面 KPI 不应是 —/0
    apiP95NonZero: rows.some((r) => r.p95_latency_ms != null && Number(r.p95_latency_ms) > 0),
    uiP95Raw: ui.kpi['mon-kpi-p95']?.value,
    tsPointsNonZero: bizOk(tq) ? ((tq.body.data?.points || tq.body.points || [])).filter((p) => Number(p.hits || p.total || 0) > 0).length : null
  };
  cmp.hitsMatch = !isNaN(uiHits) && Math.abs(uiHits - sumHitsApi) <= Math.max(2, sumHitsApi * 0.02);
  cmp.errMatch = String(errApi) === String(ui.kpi['mon-kpi-error']?.value).replace(/,/g, '') || Number(ui.kpi['mon-kpi-error']?.value) === errApi;
  fs.writeFileSync(OUT + '/api-vs-ui.json', JSON.stringify({ ui, cmp, trafficSummaryOk: bizOk(ts), statusOk: bizOk(st), timeseriesOk: bizOk(tq) }, null, 2));
  S.steps.s04 = { ok: cmp.hitsMatch && cmp.errMatch, ...cmp };
  log('[s04] apiTotal=' + sumHitsApi + ' uiHits=' + uiHits + ' hitsMatch=' + cmp.hitsMatch + ' apiErr=' + errApi + ' uiErr=' + ui.kpi['mon-kpi-error']?.value + ' busyRows=' + JSON.stringify(busyRows));
} catch (e) { S.steps.s04 = { ok: false, err: String(e).slice(0, 250) }; log('[s04] FAIL ' + e); }

// ══ O1: Popover Esc 关闭（03-popover-esc）═════════════════════════════════════
try {
  await page.locator('[data-testid="mon-source-hint"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.click('[data-testid="mon-source-hint"]').catch(() => {});
  await page.waitForTimeout(800);
  const detailOpen = await page.locator('[data-testid="mon-source-hint-detail"]').isVisible().catch(() => false);
  const detailText = (await page.locator('[data-testid="mon-source-hint-detail"]').textContent().catch(() => '') || '').trim().slice(0, 200);
  await page.screenshot({ path: OUT + '/03-popover-esc-open.png' });
  await page.keyboard.press('Escape');
  await page.waitForTimeout(700);
  const detailAfter = await page.locator('[data-testid="mon-source-hint-detail"]').isVisible().catch(() => false);
  await page.screenshot({ path: OUT + '/03-popover-esc.png' });
  S.steps.o1 = { ok: detailOpen && !detailAfter, detailOpen, detailText, closedByEsc: detailOpen && !detailAfter };
  log('[o1] open=' + detailOpen + ' afterEscVisible=' + detailAfter + ' text=' + detailText);
} catch (e) { S.steps.o1 = { ok: false, err: String(e).slice(0, 250) }; log('[o1] FAIL ' + e); }

// ══ O3: 页头副标题「Prometheus 采集」措辞（04-subtitle）═══════════════════════
try {
  const k = await readKpi();
  await page.locator('[data-testid="mon-page"] header, [data-testid="mon-page"]').first().scrollIntoViewIfNeeded().catch(() => {});
  await page.screenshot({ path: OUT + '/04-subtitle.png', clip: { x: 0, y: 0, width: 1600, height: 320 } });
  S.steps.o3 = { ok: true, subtitle: k.subtitle, srcHint: k.srcHintText, srcHintVisible: k.srcHintVisible, coexist: k.srcHintVisible && /prometheus/i.test(k.subtitle || '') };
  log('[o3] subtitle="' + k.subtitle + '" srcHint="' + k.srcHintText + '" coexist=' + S.steps.o3.coexist);
} catch (e) { S.steps.o3 = { ok: false, err: String(e).slice(0, 250) }; log('[o3] FAIL ' + e); }

// ══ O4: 时间范围切换不写 URL（05-range-url）═══════════════════════════════════
try {
  const urlBefore = page.url();
  const radios = page.locator('[data-testid="mon-range-seg"] button[role="radio"]');
  await radios.nth(0).click().catch(() => {});
  await page.waitForTimeout(1800);
  const urlAfter1h = page.url();
  await page.screenshot({ path: OUT + '/05-range-url.png' });
  S.steps.o4 = { ok: true, urlBefore, urlAfter1h, urlChanged: urlBefore !== urlAfter1h };
  log('[o4] urlBefore=' + urlBefore + ' after1h=' + urlAfter1h + ' changed=' + S.steps.o4.urlChanged);
} catch (e) { S.steps.o4 = { ok: false, err: String(e).slice(0, 250) }; log('[o4] FAIL ' + e); }

// ══ 流程 06: 状态码分布卡（502/404 样本可见性）════════════════════════════════
try {
  const d = await readKpi();
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  await shot('06-status-dist');
  S.steps.s06 = { ok: !!(d.buckets && (d.buckets.c4xx || d.buckets.c5xx)), buckets: d.buckets, ringTotal: d.ringTotal };
  log('[s06] buckets=' + JSON.stringify(d.buckets));
} catch (e) { S.steps.s06 = { ok: false, err: String(e).slice(0, 250) }; await shot('06-status-dist-FAIL'); log('[s06] FAIL ' + e); }

// ══ 流程 07: 慢路由 Top5 ══════════════════════════════════════════════════════
try {
  await page.locator('[data-testid="mon-slow-card"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  const k = await readKpi();
  await shot('07-slow');
  S.steps.s07 = { ok: k.slowRows.length > 0 || !!k.slowEmpty, rows: k.slowRows, empty: k.slowEmpty, apiP95: S.steps.s04?.apiP95NonZero ?? null, apiBusy: S.steps.s04?.busyRows ?? null };
  log('[s07] rows=' + JSON.stringify(k.slowRows) + ' empty=' + k.slowEmpty);
} catch (e) { S.steps.s07 = { ok: false, err: String(e).slice(0, 250) }; await shot('07-slow-FAIL'); log('[s07] FAIL ' + e); }

// ══ 流程 08: 上游健康 ═════════════════════════════════════════════════════════
try {
  await page.locator('[data-testid="mon-upstream-card"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  const up = await page.evaluate(() => {
    const card = document.querySelector('[data-testid="mon-upstream-card"]');
    if (!card) return { rows: [], bad: null, empty: null };
    return {
      rows: [...card.querySelectorAll('.up-row')].map((r) => ({
        tid: r.getAttribute('data-testid'),
        state: r.querySelector('.mon-dot')?.getAttribute('data-state') || null,
        name: (r.querySelector('.up-name')?.textContent || '').trim(),
        label: (r.querySelector('.up-state')?.textContent || '').trim(),
        ms: (r.querySelector('.up-ms')?.textContent || '').trim()
      })),
      bad: (card.querySelector('[data-testid="mon-up-bad"]')?.textContent || '').trim() || null,
      empty: (card.querySelector('[data-testid="mon-upstream-empty"]')?.textContent || '').trim() || null
    };
  });
  await shot('08-upstream');
  S.steps.s08 = { ok: up.rows.length > 0 && up.rows.every((r) => r.state === 'warn' || /正常/.test(r.label)), rowCount: up.rows.length, bad: up.bad, empty: up.empty, rows: up.rows };
  log('[s08] rows=' + JSON.stringify(up.rows.map((r) => r.name + ':' + r.state + ':' + r.ms)) + ' bad=' + up.bad);
} catch (e) { S.steps.s08 = { ok: false, err: String(e).slice(0, 250) }; await shot('08-upstream-FAIL'); log('[s08] FAIL ' + e); }

// ══ 流程 09/10/11: 时间范围三档（1h/24h/7d）══════════════════════════════════
try {
  const tsReq = [];
  const onReq = (r) => { const u = r.url(); if (u.includes('/v1/monitor/gateway/timeseries')) tsReq.push(u.slice(u.indexOf('/v1'))); };
  page.on('request', onReq);
  const radios = page.locator('[data-testid="mon-range-seg"] button[role="radio"]');
  const ranges = ['1h', '24h', '7d'];
  const shotName = { '1h': '09-range-1h', '24h': '10-range-24h', '7d': '11-range-7d' };
  const per = {};
  for (let i = 0; i < ranges.length; i++) {
    await radios.nth(i).click().catch(() => {});
    await page.waitForTimeout(2200);
    const k = await readKpi();
    const active = await page.locator('[data-testid="mon-range-seg"] button[role="radio"].is-active').textContent().catch(() => '');
    const qpsSvg = await page.locator('[data-testid="mon-chart-qps"] svg.ts-chart').isVisible().catch(() => false);
    const latSvg = await page.locator('[data-testid="mon-chart-latency"] svg.ts-chart').isVisible().catch(() => false);
    per[ranges[i]] = { activeLabel: (active || '').trim(), peak: k.peak, tsSource: k.tsSource, qpsChart: qpsSvg, latencyChart: latSvg };
    await shot(shotName[ranges[i]]);
  }
  page.off('request', onReq);
  dump('range-switch', { per, tsReq });
  S.steps.s09 = { ok: Object.values(per).every((p) => p.qpsChart || p.latencyChart), per, tsReq: tsReq.slice(0, 10) };
  log('[s09] per=' + JSON.stringify(per) + ' tsReqSample=' + JSON.stringify(tsReq.slice(0, 3)));
} catch (e) { S.steps.s09 = { ok: false, err: String(e).slice(0, 250) }; log('[s09] FAIL ' + e); }

// ══ 流程 12: 自动刷新开关 ═════════════════════════════════════════════════════
try {
  const sw = page.locator('[data-testid="mon-autorefresh-switch"] button[role="switch"]');
  const defChecked = await sw.getAttribute('aria-checked').catch(() => null);
  await sw.click().catch(() => {});
  await page.waitForTimeout(400);
  const offChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const offText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(12000);
  const offText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('12-autorefresh-off');
  await sw.click().catch(() => {});
  await page.waitForTimeout(400);
  const onChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const onText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(8000);
  const onText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('12-autorefresh');
  S.steps.s12 = {
    ok: defChecked === 'true' && offChecked === 'false' && offText === offText2 && onChecked === 'true' && onText !== onText2,
    default: defChecked, offFrozen: offText === offText2, afterOn: onChecked, onResumed: onText !== onText2
  };
  log('[s12] ' + JSON.stringify(S.steps.s12));
} catch (e) { S.steps.s12 = { ok: false, err: String(e).slice(0, 250) }; await shot('12-autorefresh-FAIL'); log('[s12] FAIL ' + e); }

// ══ 流程 13: 环状总览 ═════════════════════════════════════════════════════════
try {
  const d = await readKpi();
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-donut"]').screenshot({ path: OUT + '/13-ring.png' });
  await shot('13-ring-page');
  const ringNum = Number(String(d.ringTotal).replace(/,/g, ''));
  S.steps.s13 = { ok: !isNaN(ringNum) && ringNum > 0, ringTotal: d.ringTotal, buckets: d.buckets };
  log('[s13] ringTotal=' + d.ringTotal + ' buckets=' + JSON.stringify(d.buckets));
} catch (e) { S.steps.s13 = { ok: false, err: String(e).slice(0, 250) }; await shot('13-ring-FAIL'); log('[s13] FAIL ' + e); }

// ══ 流程 14: 大盘路由数徽标 vs GET /v1/routes 树节点数 ═══════════════════════
try {
  const tree = await api('/v1/routes');
  const flat = [];
  const walk = (l) => { for (const n of l || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(bizOk(tree) ? (tree.body.data || tree.body) : []);
  fs.writeFileSync(OUT + '/api-tree.json', JSON.stringify({ status: tree.status, count: flat.length, nodes: flat.map((n) => ({ id: String(n.id), name: n.route_name, type: n.route_type, status: n.status })) }, null, 2));
  const k = await readKpi();
  const badge = k.badgeRoutes;
  await page.locator('[data-testid="mon-stream-badge"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-stream-badge"]').screenshot({ path: OUT + '/14-consistency.png' });
  await shot('14-consistency-page');
  S.steps.s14 = { ok: badge === String(flat.length), badgeRoutes: badge, treeCount: flat.length, streamState: k.streamState, apiOk: bizOk(tree) };
  log('[s14] badge=' + badge + ' treeCount=' + flat.length + ' match=' + S.steps.s14.ok + ' stream=' + k.streamState);
} catch (e) { S.steps.s14 = { ok: false, err: String(e).slice(0, 250) }; log('[s14] FAIL ' + e); }

// ══ O2: SSE 徽标状态记录（降级难触发，代码已改：watch(streamMode) 仅 idle 清空）══
try {
  const k = await readKpi();
  S.steps.o2 = { ok: true, streamState: k.streamState, badgeRequests: k.badgeRequests, badgeErrors: k.badgeErrors, badgeRoutes: k.badgeRoutes, note: '降级态未强制触发；54c93e0 已改 Monitor.vue 仅 idle 清 streamSummary' };
  log('[o2] stream=' + k.streamState + ' badges=' + k.badgeRequests + '/' + k.badgeErrors + '/' + k.badgeRoutes);
} catch (e) { S.steps.o2 = { ok: false, err: String(e).slice(0, 250) }; }

S.console = S.console.slice(0, 80);
S.http4xx = S.http4xx.slice(0, 80);
S.monitorApi = S.monitorApi.slice(0, 80);
dump('summary.json', S);
log('[done] summary written; trafficFired=' + (15) + ' + probes 9');
logf.end();
await browser.close();
