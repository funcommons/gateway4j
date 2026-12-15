// BL-E 监控大盘回归脚本（HEAD ca2b16e，2026-12-15）
// 页面事实源：src/views-v2/monitor/Monitor.vue —— 三源独立降级：
//   traffic: GET /v1/monitor/routes/traffic-summary（KPI 四卡 + 慢路由 Top5 + donut）
//   status : GET /v1/monitor/routes/status（上游健康卡 + 活跃连接）
//   ts     : GET /v1/monitor/gateway/timeseries?time_range&granularity（峰值 + 双图）
//   SSE    : GET /v1/monitor/stream（mon-stream-badge data-state=live/polling）
// 自动刷新 = 5s interval 三源各重拉；autoRefresh 默认 true。
// 打流量（数据面 9300，本线合法手段）：/api/order/list→502（上游 8082 未起）、
//   /e2e/blx/__none__→404（无匹配路由）、/api/user/list→40401（-201 StripPrefix 后分支不匹配）。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
import { execSync } from 'child_process';

const OUT = '/tmp/gw4j-regress/BL-E';
const BASE = 'http://localhost:9302';
const GW = 'http://localhost:9300';
const logf = fs.createWriteStream(OUT + '/run.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const S = { steps: {}, console: [], http4xx: [], monitorApi: [], loginAttempts: 0, traffic: {} };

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
const shotFull = (name) => page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true });
const dump = (name, obj) => fs.writeFileSync(`${OUT}/${name}.json`, JSON.stringify(obj, null, 2));

/** 页内 fetch（带 token）：返回 {status, body} */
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

/** 打数据面流量：curl 直打 9300，返回 {status, code} */
function hit(path) {
  try {
    const out = execSync(`curl -s -m 8 -o /tmp/gw4j-regress/BL-E/.last-hit-body -w '%{http_code}' ${GW}${path}`, { encoding: 'utf8' });
    let code = '';
    try { code = (JSON.parse(fs.readFileSync(OUT + '/.last-hit-body', 'utf8')) || {}).code ?? ''; } catch { /* empty */ }
    return { status: Number(out), code };
  } catch (e) { return { status: -1, code: String(e).slice(0, 80) }; }
}
function fire(path, n) {
  const res = [];
  for (let i = 0; i < n; i++) res.push(hit(path));
  return res;
}
const sumStatus = (arr) => arr.reduce((m, r) => { m[r.status] = (m[r.status] || 0) + 1; return m; }, {});

/** 读 KPI 五卡 [label, value] + 最近刷新 + 流条徽标 */
async function readKpi() {
  return page.evaluate(() => {
    const pick = (tid) => {
      const el = document.querySelector(`[data-testid="${tid}"]`);
      return el ? (el.textContent || '').trim() : null;
    };
    const tids = ['mon-kpi-hits', 'mon-kpi-qps', 'mon-kpi-p95', 'mon-kpi-error', 'mon-kpi-connections'];
    const kpi = {};
    for (const tid of tids) {
      const el = document.querySelector(`[data-testid="${tid}"]`);
      kpi[tid] = el ? {
        label: (el.querySelector('.kpi-lb')?.textContent || '').trim(),
        value: (el.querySelector('.kpi-v')?.textContent || '').trim()
      } : null;
    }
    const seg = (tid) => {
      const el = document.querySelector(`[data-testid="${tid}"]`);
      if (!el) return null;
      const name = (el.querySelector('.bucket-name')?.textContent || '').trim();
      const val = (el.querySelector('.bucket-val')?.textContent || '').trim();
      const pct = (el.querySelector('.bucket-pct')?.textContent || '').trim();
      return name ? `${name}=${val} (${pct})` : (el.textContent || '').trim();
    };
    return {
      kpi,
      lastRefresh: pick('mon-last-refresh'),
      streamState: document.querySelector('[data-testid="mon-stream-badge"]')?.getAttribute('data-state') || null,
      badgeRoutes: pick('mon-badge-routes'),
      badgeErrors: pick('mon-badge-errors'),
      badgeRequests: pick('mon-badge-requests'),
      ringTotal: pick('mon-ring-total'),
      buckets: { c2xx: seg('mon-bucket-c2xx'), c4xx: seg('mon-bucket-c4xx'), c5xx: seg('mon-bucket-c5xx') },
      srcHint: pick('mon-source-hint'),
      srcHintVisible: !!document.querySelector('[data-testid="mon-source-hint"]'),
      degraded: pick('mon-degraded'),
      tsSource: pick('mon-ts-source'),
      peak: pick('mon-kpi-peak'),
      url: location.href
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

// ══ Step 1: 大盘冷加载 → 全卡渲染 ═════════════════════════════════════════════
try {
  await page.waitForSelector('[data-testid="mon-page"]', { timeout: 15000 });
  await page.waitForTimeout(2500); // 等三源首拉 + SSE 首拍
  const cards = ['mon-stream-badge', 'mon-upstream-card', 'mon-slow-card', 'mon-donut', 'mon-chart-qps', 'mon-chart-latency', 'mon-kpi-peak'];
  const vis = {};
  for (const c of cards) vis[c] = await page.locator(`[data-testid="${c}"]`).isVisible().catch(() => false);
  const s1 = await readKpi();
  // 指标源徽标展开层文案（存在才点开）
  let srcDetail = null;
  if (s1.srcHintVisible) {
    await page.click('[data-testid="mon-source-hint"]').catch(() => {});
    await page.waitForTimeout(900);
    srcDetail = (await page.locator('[data-testid="mon-source-hint-detail"]').textContent().catch(() => '') || '').trim().slice(0, 300);
    await page.keyboard.press('Escape').catch(() => {});
    await page.waitForTimeout(400);
  }
  await shot('01-monitor');
  await shotFull('01b-monitor-full');
  S.steps.s1 = { ok: Object.values(vis).every(Boolean), vis, stream: s1, srcDetail, monitorApiSeen: S.monitorApi.slice(0, 20) };
  log('[s1] ok=' + S.steps.s1.ok + ' stream=' + s1.streamState + ' srcHint=' + s1.srcHintVisible + ' srcDetail=' + (srcDetail || '').slice(0, 120));
} catch (e) { S.steps.s1 = { ok: false, err: String(e).slice(0, 250) }; await shot('01-monitor-FAIL'); log('[s1] FAIL ' + e); }

// ══ Step 2: KPI 基线读数 ══════════════════════════════════════════════════════
try {
  const base = await readKpi();
  await shot('02-kpi-baseline');
  dump('kpi-baseline', base);
  S.steps.s2 = { ok: Object.values(base.kpi).every((k) => k && k.value !== null), base };
  log('[s2] baseline kpi=' + JSON.stringify(Object.fromEntries(Object.entries(base.kpi).map(([k, v]) => [k, v.value]))) + ' ring=' + base.ringTotal);
} catch (e) { S.steps.s2 = { ok: false, err: String(e).slice(0, 250) }; await shot('02-kpi-baseline-FAIL'); log('[s2] FAIL ' + e); }

// ══ Step 3: 打流量 502×10 + 404×5 → 等实时刷新（≤90s）→ KPI 读数变化 ═════════
try {
  const t502 = fire('/api/order/list', 10);
  const t404 = fire('/e2e/blx/__none__', 5);
  const tUser = fire('/api/user/list', 3); // 顺带样本：-201 分发无匹配分支（404）
  S.traffic = { t502: sumStatus(t502), t404: sumStatus(t404), tUser: sumStatus(tUser), total: 18 };
  log('[s3] traffic 502=' + JSON.stringify(S.traffic.t502) + ' 404=' + JSON.stringify(S.traffic.t404) + ' user=' + JSON.stringify(S.traffic.tUser));
  // 等 mon-last-refresh 变化 / KPI 数字变化（自动刷新 5s 一拍；指标链路可能有汇算延迟）
  const before = await readKpi();
  const t0 = Date.now();
  let changedAt = null, refreshTicks = [], lastTxt = before.lastRefresh;
  while (Date.now() - t0 < 90000) {
    await page.waitForTimeout(2500);
    const now = await readKpi();
    if (now.lastRefresh !== lastTxt) { refreshTicks.push({ at: Math.round((Date.now() - t0) / 1000) + 's', from: lastTxt, to: now.lastRefresh }); lastTxt = now.lastRefresh; }
    const sig = JSON.stringify([now.kpi, now.ringTotal, now.buckets]);
    if (sig !== JSON.stringify([before.kpi, before.ringTotal, before.buckets])) { changedAt = Math.round((Date.now() - t0) / 1000); break; }
  }
  const after = await readKpi();
  await shot('03-kpi-after');
  dump('kpi-after', { before, after, changedAtSec: changedAt, refreshTicks, traffic: S.traffic });
  // 若 90s 未变：手动整页刷新兜底核对（记录是否只差手动）
  let manualReloadNote = null;
  if (changedAt === null) {
    await page.reload(); await page.waitForTimeout(3500);
    const manual = await readKpi();
    manualReloadNote = { kpiAfterManual: Object.fromEntries(Object.entries(manual.kpi).map(([k, v]) => [k, v?.value])) };
    await shot('03b-kpi-manual-reload');
    dump('kpi-manual-reload', manual);
  }
  S.steps.s3 = {
    ok: changedAt !== null && refreshTicks.length > 0,
    changedAtSec: changedAt, refreshTicks, traffic: S.traffic,
    before: Object.fromEntries(Object.entries(before.kpi).map(([k, v]) => [k, v?.value])),
    after: Object.fromEntries(Object.entries(after.kpi).map(([k, v]) => [k, v?.value])),
    ringBefore: before.ringTotal, ringAfter: after.ringTotal,
    bucketsBefore: before.buckets, bucketsAfter: after.buckets,
    manualReloadNote
  };
  log('[s3] changedAt=' + changedAt + 's ticks=' + refreshTicks.length + ' kpiBefore=' + JSON.stringify(S.steps.s3.before) + ' kpiAfter=' + JSON.stringify(S.steps.s3.after));
} catch (e) { S.steps.s3 = { ok: false, err: String(e).slice(0, 250) }; await shot('03-kpi-after-FAIL'); log('[s3] FAIL ' + e); }

// ══ Step 4: 状态码分布卡 502/404 样本 ═════════════════════════════════════════
try {
  const d = await readKpi();
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  await shot('04-status-dist');
  S.steps.s4 = { ok: !!(d.buckets && (d.buckets.c4xx || d.buckets.c5xx)), buckets: d.buckets, ringTotal: d.ringTotal };
  log('[s4] buckets=' + JSON.stringify(d.buckets));
} catch (e) { S.steps.s4 = { ok: false, err: String(e).slice(0, 250) }; await shot('04-status-dist-FAIL'); log('[s4] FAIL ' + e); }

// ══ Step 5: 慢路由 Top5 卡渲染 ════════════════════════════════════════════════
try {
  await page.locator('[data-testid="mon-slow-card"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  const rows = await page.evaluate(() => {
    const card = document.querySelector('[data-testid="mon-slow-card"]');
    if (!card) return { rows: [], empty: null };
    const out = [...card.querySelectorAll('.slow-row')].map((r) => ({
      rank: (r.querySelector('.slow-rank')?.textContent || '').trim(),
      name: (r.querySelector('.slow-name')?.textContent || '').trim(),
      path: (r.querySelector('.slow-path')?.textContent || '').trim(),
      val: (r.querySelector('.slow-val')?.textContent || '').trim()
    }));
    return { rows: out, empty: (card.querySelector('[data-testid="mon-slow-empty"]')?.textContent || '').trim() || null };
  });
  await shot('05-slow');
  S.steps.s5 = { ok: rows.rows.length > 0 || !!rows.empty, rowCount: rows.rows.length, empty: rows.empty, rows: rows.rows };
  log('[s5] rows=' + rows.rows.length + ' empty=' + rows.empty);
} catch (e) { S.steps.s5 = { ok: false, err: String(e).slice(0, 250) }; await shot('05-slow-FAIL'); log('[s5] FAIL ' + e); }

// ══ Step 6: 上游健康卡（4 上游不可达显示）═════════════════════════════════════
try {
  await page.locator('[data-testid="mon-upstream-card"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  const up = await page.evaluate(() => {
    const card = document.querySelector('[data-testid="mon-upstream-card"]');
    if (!card) return { rows: [], bad: null, pbar: null, empty: null };
    return {
      rows: [...card.querySelectorAll('.up-row')].map((r) => ({
        tid: r.getAttribute('data-testid'),
        state: r.querySelector('.mon-dot')?.getAttribute('data-state') || null,
        name: (r.querySelector('.up-name')?.textContent || '').trim(),
        label: (r.querySelector('.up-state')?.textContent || '').trim(),
        ms: (r.querySelector('.up-ms')?.textContent || '').trim()
      })),
      bad: (card.querySelector('[data-testid="mon-up-bad"]')?.textContent || '').trim() || null,
      pbar: card.querySelector('[data-testid="mon-up-pbar"]')?.getAttribute('style') || null,
      empty: (card.querySelector('[data-testid="mon-upstream-empty"]')?.textContent || '').trim() || null
    };
  });
  const st = await api('/v1/monitor/routes/status');
  fs.writeFileSync(OUT + '/api-route-status.json', JSON.stringify(st, null, 2));
  await shot('06-upstream');
  S.steps.s6 = {
    ok: up.rows.length > 0 && up.rows.every((r) => r.state === 'warn' || r.label.includes('正常')),
    rowCount: up.rows.length, bad: up.bad, pbar: up.pbar, empty: up.empty, rows: up.rows,
    apiStatusOk: bizOk(st), apiRouteCount: bizOk(st) ? (st.body.data || st.body).length : null,
    apiUnreachable: bizOk(st) ? (st.body.data || st.body).filter((x) => x.upstream && x.upstream.reachable === false).map((x) => x.route_name) : null
  };
  log('[s6] rows=' + up.rows.length + ' bad=' + up.bad + ' apiUnreachable=' + JSON.stringify(S.steps.s6.apiUnreachable));
} catch (e) { S.steps.s6 = { ok: false, err: String(e).slice(0, 250) }; await shot('06-upstream-FAIL'); log('[s6] FAIL ' + e); }

// ══ Step 7: 时间范围三档切换（记录 URL/查询参数与 timeseries 请求参数）════════
try {
  const tsReq = [];
  const onReq = (r) => { const u = r.url(); if (u.includes('/v1/monitor/gateway/timeseries')) tsReq.push(u.slice(u.indexOf('/v1'))); };
  page.on('request', onReq);
  const urlBefore = page.url();
  await page.locator('[data-testid="mon-range-seg"]').scrollIntoViewIfNeeded().catch(() => {});
  const ranges = ['1h', '24h', '7d'];
  const shotName = { '1h': '07-range-1h', '24h': '08-range-24h', '7d': '09-range-7d' };
  const per = {};
  const radios = page.locator('[data-testid="mon-range-seg"] button[role="radio"]');
  const nOpts = await radios.count();
  for (let i = 0; i < ranges.length; i++) {
    if (i < nOpts) await radios.nth(i).click().catch(() => {});
    await page.waitForTimeout(2200);
    const k = await readKpi();
    const active = await page.locator('[data-testid="mon-range-seg"] button[role="radio"].is-active').textContent().catch(() => '');
    const qpsSvg = await page.locator('[data-testid="mon-chart-qps"] svg.ts-chart').isVisible().catch(() => false);
    const latSvg = await page.locator('[data-testid="mon-chart-latency"] svg.ts-chart').isVisible().catch(() => false);
    per[ranges[i]] = { activeLabel: (active || '').trim(), url: page.url(), peak: k.peak, tsSource: k.tsSource, qpsChart: qpsSvg, latencyChart: latSvg };
    await shot(shotName[ranges[i]]);
  }
  page.off('request', onReq);
  dump('range-switch', { urlBefore, per, tsReq });
  S.steps.s7 = { ok: Object.values(per).every((p) => p.qpsChart || p.peak), urlBefore, urlAfter: page.url(), urlChanged: page.url() !== urlBefore, per, tsReq };
  log('[s7] urlChanged=' + S.steps.s7.urlChanged + ' per=' + JSON.stringify(per) + ' tsReq=' + JSON.stringify(tsReq.slice(0, 8)));
} catch (e) { S.steps.s7 = { ok: false, err: String(e).slice(0, 250) }; log('[s7] FAIL ' + e); }

// ══ Step 8: 自动刷新开关（默认态 → 关 12s 不动 → 开恢复）══════════════════════
try {
  const sw = page.locator('[data-testid="mon-autorefresh-switch"] button[role="switch"]');
  const defChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const r0 = await readKpi();
  await sw.click().catch(() => {}); // 关
  await page.waitForTimeout(400);
  const offChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const offText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(12000);
  const offText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('10-autorefresh-off');
  await sw.click().catch(() => {}); // 开
  await page.waitForTimeout(400);
  const onChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const onText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(8000);
  const onText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('10-autorefresh');
  S.steps.s8 = {
    ok: defChecked === 'true' && offChecked === 'false' && offText === offText2 && onChecked === 'true' && onText !== onText2,
    default: defChecked, afterOff: offChecked, offFrozen: offText === offText2, offText, offText2,
    afterOn: onChecked, onResumed: onText !== onText2, onText, onText2, baselineAtStep8: r0.lastRefresh
  };
  log('[s8] ' + JSON.stringify(S.steps.s8));
} catch (e) { S.steps.s8 = { ok: false, err: String(e).slice(0, 250) }; await shot('10-autorefresh-FAIL'); log('[s8] FAIL ' + e); }

// ══ Step 9: 环状总览 mon-ring-total 随读数变化 ════════════════════════════════
try {
  const d0 = await readKpi();
  let ringSeq = [{ ring: d0.ringTotal, buckets: d0.buckets }];
  if (S.steps.s3.ringBefore === S.steps.s3.ringAfter) { // 尚未见变化：加压 3 发 502 再等两拍
    fire('/api/order/list', 3);
    await page.waitForTimeout(11000);
    const d1 = await readKpi();
    ringSeq.push({ ring: d1.ringTotal, buckets: d1.buckets });
  }
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-donut"]').screenshot({ path: OUT + '/11-ring.png' });
  await shot('11-ring-page');
  S.steps.s9 = {
    ok: String(S.steps.s3.ringBefore) !== String(S.steps.s3.ringAfter) || ringSeq.length > 1 && ringSeq[0].ring !== ringSeq[ringSeq.length - 1].ring,
    ringBefore: S.steps.s3.ringBefore, ringAfter: S.steps.s3.ringAfter, ringSeq
  };
  log('[s9] ' + JSON.stringify(S.steps.s9));
} catch (e) { S.steps.s9 = { ok: false, err: String(e).slice(0, 250) }; await shot('11-ring-FAIL'); log('[s9] FAIL ' + e); }

// ══ Step 10: 大盘「路由数」徽标 vs GET /v1/routes 树节点数一致性 ═════════════
try {
  const tree = await api('/v1/routes');
  const flat = [];
  const walk = (l) => { for (const n of l || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(bizOk(tree) ? (tree.body.data || tree.body) : []);
  fs.writeFileSync(OUT + '/api-tree.json', JSON.stringify({ status: tree.status, count: flat.length, nodes: flat.map((n) => ({ id: String(n.id), name: n.route_name, type: n.route_type, status: n.status })) }, null, 2));
  const k = await readKpi();
  const badge = k.badgeRoutes; // SSE 摘要 routes_total（formatHits 缩写：k/M）
  const treeCount = flat.length;
  await page.locator('[data-testid="mon-stream-badge"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-stream-badge"]').screenshot({ path: OUT + '/12-consistency.png' });
  await shot('12-consistency-page');
  S.steps.s10 = { ok: badge !== null && badge !== '—' && String(treeCount).startsWith(String(badge).replace(/k$/, '')) === false ? String(treeCount) === String(badge) : badge === String(treeCount) || (badge || '').endsWith('k'),
    badgeRoutes: badge, treeCount, treeNames: flat.map((n) => n.route_name), apiOk: bizOk(tree) };
  // 简化判等：badge 无缩写时直接字符串相等；有 k 缩写时记为 k 级一致并人工核对
  S.steps.s10.exactMatch = badge === String(treeCount);
  S.steps.s10.ok = S.steps.s10.exactMatch;
  log('[s10] badge=' + badge + ' treeCount=' + treeCount + ' exactMatch=' + S.steps.s10.exactMatch + ' names=' + JSON.stringify(flat.map((n) => n.route_name)));
} catch (e) { S.steps.s10 = { ok: false, err: String(e).slice(0, 250) }; log('[s10] FAIL ' + e); }

// ══ 附加证据：三源原始 API 快照 ═══════════════════════════════════════════════
try {
  fs.writeFileSync(OUT + '/api-traffic-summary.json', JSON.stringify(await api('/v1/monitor/routes/traffic-summary'), null, 2));
  fs.writeFileSync(OUT + '/api-timeseries.json', JSON.stringify(await api('/v1/monitor/gateway/timeseries?time_range=1h&granularity=1m'), null, 2));
  log('[api] raw snapshots written');
} catch (e) { log('[api] ERR ' + e); }

S.console = S.console.slice(0, 80);
S.http4xx = S.http4xx.slice(0, 80);
S.monitorApi = S.monitorApi.slice(0, 80);
dump('summary.json', S);
log('[done] summary written');
logf.end();
await browser.close();
