// BL-E 监控大盘 R3 —— N2 修复验证（HEAD 46828e1，2026-12-15）
// N2 修复点（46828e1）：aggregateDispatchRows 真两阶段（先算后代、统一写回）+ RULE 自身值保留
//   + listRoutes 次级排序键 id ASC。预判（代码走查）：DISPATCH 父行 merged=own+后代，RULE 行自身
//   保留 → 每发流量在「RULE 行 + 聚合父行」各计一次 → KPI 行和 = 2×实际（基线快查已实锤 12 vs 6）。
// 流量口径：order×6（Host:api.example.com /api/order/list，-202 链，502）、
//   user×3（Host:api.example.com /api/user/list，-201 链，502）、
//   demo×4（Host:a.demo.example.com /demo/anything，-101→-204 链，502）。
// 两轮换序（A：order→user→demo；B：demo→user→order）验证顺序无关性；Redis 累计 → 用差值对账。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
import { execSync } from 'child_process';

const OUT = '/tmp/gw4j-regress3/BL-E';
const BASE = 'http://localhost:9302';
const logf = fs.createWriteStream(OUT + '/run.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const S = { steps: {}, console: [], http4xx: [], monitorApi: [], loginAttempts: 0, kicked: 0 };

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
page.on('console', (m) => { if (m.type() === 'error') S.console.push(m.text().slice(0, 300)); });
page.on('pageerror', (e) => S.console.push('PAGEERROR: ' + String(e).slice(0, 300)));
page.on('response', (r) => {
  const u = r.url();
  if (u.includes('/v1/monitor/')) S.monitorApi.push(`${r.status()} ${r.request().method()} ${u.slice(u.indexOf('/v1'))}`);
  else if (r.status() >= 400) S.http4xx.push(`${r.status()} ${r.request().method()} ${u.slice(0, 140)}`);
});

const shot = (name) => page.screenshot({ path: `${OUT}/${name}.png`, fullPage: false });
const dump = (name, obj) => fs.writeFileSync(`${OUT}/${name}.json`, JSON.stringify(obj, null, 2));

const redisDumpRaw = () => {
  try { return execSync('docker exec redis redis-cli hgetall gateway4j:metrics:routes 2>&1', { encoding: 'utf8' }); }
  catch (e) { return 'REDIS_ERR: ' + String(e).slice(0, 200); }
};
const redisTtl = () => { try { return execSync('docker exec redis redis-cli ttl gateway4j:metrics:routes 2>&1', { encoding: 'utf8' }).trim(); } catch { return '?'; } };
function redisParse(raw) {
  const lines = raw.split('\n').map((l) => l.trim()).filter(Boolean);
  const fields = {};
  for (let i = 0; i + 1 < lines.length; i += 2) {
    if (lines[i].startsWith('REDIS_ERR')) continue;
    try { fields[lines[i]] = JSON.parse(lines[i + 1]); } catch { fields[lines[i]] = lines[i + 1]; }
  }
  return fields;
}
const redisRead = () => { const raw = redisDumpRaw(); return { raw, fields: redisParse(raw), ttl: redisTtl() }; };
const sumFields = (fields) => Object.entries(fields).reduce((a, [k, v]) => a + (typeof v === 'object' && v ? (v.total || 0) : 0), 0);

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
const tsRows = (r) => (bizOk(r) ? (r.body.data || []) : []);

/** 打一发数据面流量（curl 子进程，Host 覆盖必需走 -H；8s 超时） */
function hit(path, host) {
  const t0 = Date.now();
  try {
    const h = host ? `-H 'Host: ${host}'` : '';
    const out = execSync(`curl -s -m 8 ${h} -o ${OUT}/.last-hit-body -w '%{http_code}' http://localhost:9300${path}`, { encoding: 'utf8' });
    let code = '';
    try { code = (JSON.parse(fs.readFileSync(OUT + '/.last-hit-body', 'utf8')) || {}).code ?? ''; } catch { /* empty */ }
    return { status: Number(out), code, ms: Date.now() - t0 };
  } catch (e) { return { status: -1, code: String(e).slice(0, 80), ms: Date.now() - t0 }; }
}
/** 按 1.05s 间隔串行打 n 发 */
async function fire(path, n, host, tag, records) {
  for (let i = 0; i < n; i++) {
    const r = hit(path, host);
    records.push({ tag, seq: i + 1, path, host, ...r });
    log(`[hit] ${tag}#${i + 1} ${path} host=${host || '-'} -> ${r.status}/${r.code} ${r.ms}ms`);
    if (i < n - 1) await new Promise((res) => setTimeout(res, 1050));
  }
}

/** 读 KPI 五卡 + 徽标 + 环状 + bucket + 慢路由行（R2 readKpi 原样复用） */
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
      url: location.href
    };
  });
}
const parseNum = (s) => { if (!s) return NaN; const m = String(s).replace(/,/g, '').match(/^([\d.]+)([kM]?)$/); if (!m) return NaN; return Number(m[1]) * (m[2] === 'k' ? 1000 : m[2] === 'M' ? 1e6 : 1); };
const rowsum = (rows, key = 'hits_24h') => rows.reduce((a, r) => a + (Number(r[key]) || 0), 0);
const rowsumC5xx = (rows) => rows.reduce((a, r) => a + (Number((r.status_codes || {}).c5xx) || 0), 0);
const rowsById = (rows) => Object.fromEntries(rows.map((r) => [String(r.route_id), r]));
function rowDelta(rowsAfter, rowsBefore) {
  const b = rowsById(rowsBefore), out = {};
  for (const r of rowsAfter) {
    const prev = b[String(r.route_id)];
    out[`${r.route_id} ${r.route_name}`] = {
      hits: (Number(r.hits_24h) || 0) - (prev ? Number(prev.hits_24h) || 0 : 0),
      c5xx: ((r.status_codes || {}).c5xx || 0) - (prev ? (prev.status_codes || {}).c5xx || 0 : 0)
    };
  }
  return out;
}
function fieldDelta(fAfter, fBefore) {
  const keys = new Set([...Object.keys(fAfter), ...Object.keys(fBefore)]);
  const out = {};
  for (const k of keys) {
    const pat = k.split('#')[0];
    const a = fAfter[k]?.total || 0, b = fBefore[k]?.total || 0;
    out[pat] = (out[pat] || 0) + (a - b);
  }
  return out;
}

// ── 登录（一个 context 贯穿；限流 10/min → 间隔 ≥8s；被踢重登记录）─────────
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
const ensureAuthed = async () => {
  if (page.url().includes('/login')) {
    S.kicked++;
    log('[auth] kicked mid-run, re-login #' + S.kicked);
    await page.waitForTimeout(8500);
    await page.fill('input[type="text"], input:not([type="password"])', 'admin');
    await page.fill('input[type="password"]', 'admin123');
    await page.click('.submit-btn');
    await page.waitForTimeout(3500);
    await page.goto(BASE + '/v2/monitor');
    await page.waitForTimeout(2500);
  }
};

// ══ Step1: 冷加载基线（01-baseline）+ Redis/API 基线三源 ══════════════════════
let base = null, apiBase = null, redisBase = null;
try {
  await page.waitForSelector('[data-testid="mon-page"]', { timeout: 15000 });
  await page.waitForTimeout(3000);
  await ensureAuthed();
  base = await readKpi();
  await shot('01-baseline');
  redisBase = redisRead();
  fs.writeFileSync(OUT + '/redis-baseline.txt', '== baseline before experiment == ttl=' + redisBase.ttl + '\n' + redisBase.raw);
  apiBase = await api('/v1/monitor/routes/traffic-summary');
  dump('n2-api-baseline.json', { fetchedAt: new Date().toISOString(), redisTtl: redisBase.ttl, redisTotal: sumFields(redisBase.fields), rows: tsRows(apiBase) });
  dump('kpi-baseline.json', base);
  S.steps.s01 = { ok: Object.values(base.kpi).every((k) => k && k.value !== null), kpi: Object.fromEntries(Object.entries(base.kpi).map(([k, v]) => [k, v?.value])), ringTotal: base.ringTotal, buckets: base.buckets, redisTotal: sumFields(redisBase.fields), apiRowSum: rowsum(tsRows(apiBase)) };
  log('[s01] baseline kpiHits=' + base.kpi['mon-kpi-hits']?.value + ' ring=' + base.ringTotal + ' redisTotal=' + S.steps.s01.redisTotal + ' apiRowSum=' + S.steps.s01.apiRowSum);
} catch (e) { S.steps.s01 = { ok: false, err: String(e).slice(0, 250) }; await shot('01-baseline-FAIL'); log('[s01] FAIL ' + e); }

// ══ Step2: Round A —— order×6 → user×3 → demo×4（1.05s 间隔，共 13 发）════════
let roundA = null;
try {
  await ensureAuthed();
  const rec = [];
  const t0 = Date.now();
  await fire('/api/order/list', 6, 'api.example.com', 'order', rec);
  await fire('/api/user/list', 3, 'api.example.com', 'user', rec);
  await fire('/demo/anything', 4, 'a.demo.example.com', 'demo', rec);
  const firedMs = Date.now() - t0;
  fs.writeFileSync(OUT + '/n2-traffic-roundA.json', JSON.stringify({ firedAt: new Date().toISOString(), firedMs, plan: 'order6->user3->demo4', records: rec }, null, 2));
  const rd = redisRead();
  fs.writeFileSync(OUT + '/n2-redis-roundA.txt', '== after round A (order6+user3+demo4) == ttl=' + rd.ttl + '\n' + rd.raw);
  dump('n2-redis-roundA.json', { ttl: rd.ttl, fields: rd.fields, redisTotal: sumFields(rd.fields) });
  const apiA = await api('/v1/monitor/routes/traffic-summary');
  dump('n2-api-roundA.json', { fetchedAt: new Date().toISOString(), rows: tsRows(apiA) });
  // 页面自动刷新轮询（≤20s）
  const sig0 = JSON.stringify([base?.kpi, base?.ringTotal, base?.buckets]);
  let changedAt = null, ticks = 0, lastTxt = base?.lastRefresh, uiA = null;
  for (let i = 0; i < 14; i++) {
    await page.waitForTimeout(1500);
    const now = await readKpi();
    if (now.lastRefresh !== lastTxt) { ticks++; lastTxt = now.lastRefresh; }
    if (JSON.stringify([now.kpi, now.ringTotal, now.buckets]) !== sig0) { changedAt = Math.round((i + 1) * 1.5); uiA = now; break; }
  }
  if (!uiA) uiA = await readKpi();
  await shot('02-after');
  dump('n2-page-roundA.json', { ui: uiA, changedAtSec: changedAt, refreshTicks: ticks });
  S.steps.s02roundA = {
    ok: true, fired: rec.length, firedStatus: rec.reduce((m, r) => { m[`${r.status}/${r.code}`] = (m[`${r.status}/${r.code}`] || 0) + 1; return m; }, {}),
    redisTotal: sumFields(rd.fields), apiRowSum: rowsum(tsRows(apiA)), apiC5xxSum: rowsumC5xx(tsRows(apiA)),
    uiKpiHits: uiA.kpi['mon-kpi-hits']?.value, uiRing: uiA.ringTotal, changedAtSec: changedAt, ticks,
    fieldDelta: fieldDelta(rd.fields, redisBase.fields), rowDelta: rowDelta(tsRows(apiA), tsRows(apiBase))
  };
  log('[s02A] fired=' + rec.length + ' redisTotal=' + S.steps.s02roundA.redisTotal + ' apiRowSum=' + S.steps.s02roundA.apiRowSum + ' uiHits=' + S.steps.s02roundA.uiKpiHits + ' changedAt=' + changedAt + 's');
} catch (e) { S.steps.s02roundA = { ok: false, err: String(e).slice(0, 250) }; await shot('02-after-FAIL'); log('[s02A] FAIL ' + e); }

// ══ Step3: Round B —— 换序 demo×4 → user×3 → order×6（顺序无关性）═════════════
let roundB = null, prevApiRows = tsRows(await api('/v1/monitor/routes/traffic-summary'));
try {
  await page.waitForTimeout(4000);
  await ensureAuthed();
  const rec = [];
  const t0 = Date.now();
  await fire('/demo/anything', 4, 'a.demo.example.com', 'demo', rec);
  await fire('/user/list', 0, null, 'noop', rec); // placeholder 不执行（n=0）
  await fire('/api/user/list', 3, 'api.example.com', 'user', rec);
  await fire('/api/order/list', 6, 'api.example.com', 'order', rec);
  const firedMs = Date.now() - t0;
  fs.writeFileSync(OUT + '/n2-traffic-roundB.json', JSON.stringify({ firedAt: new Date().toISOString(), firedMs, plan: 'demo4->user3->order6', records: rec.filter((r) => r.tag !== 'noop') }, null, 2));
  const rd = redisRead();
  fs.writeFileSync(OUT + '/n2-redis-roundB.txt', '== after round B (demo4+user3+order6, reversed) == ttl=' + rd.ttl + '\n' + rd.raw);
  dump('n2-redis-roundB.json', { ttl: rd.ttl, fields: rd.fields, redisTotal: sumFields(rd.fields) });
  const apiB = await api('/v1/monitor/routes/traffic-summary');
  dump('n2-api-roundB.json', { fetchedAt: new Date().toISOString(), rows: tsRows(apiB) });
  const uiBefore = await readKpi();
  const sig0 = JSON.stringify([uiBefore.kpi, uiBefore.ringTotal]);
  let changedAt = null, uiB = null;
  for (let i = 0; i < 14; i++) {
    await page.waitForTimeout(1500);
    const now = await readKpi();
    if (JSON.stringify([now.kpi, now.ringTotal]) !== sig0) { changedAt = (i + 1) * 1.5; uiB = now; break; }
  }
  if (!uiB) uiB = await readKpi();
  await shot('02b-after-reversed');
  dump('n2-page-roundB.json', { ui: uiB, changedAtSec: changedAt });
  S.steps.s02roundB = {
    ok: true, fired: rec.filter((r) => r.tag !== 'noop').length,
    redisTotal: sumFields(rd.fields), apiRowSum: rowsum(tsRows(apiB)), apiC5xxSum: rowsumC5xx(tsRows(apiB)),
    uiKpiHits: uiB.kpi['mon-kpi-hits']?.value, uiRing: uiB.ringTotal, changedAtSec: changedAt,
    fieldDelta: fieldDelta(rd.fields, JSON.parse(fs.readFileSync(OUT + '/n2-redis-roundA.json', 'utf8')).fields),
    rowDelta: rowDelta(tsRows(apiB), prevApiRows.length ? prevApiRows : tsRows(apiB))
  };
  log('[s02B] fired=' + S.steps.s02roundB.fired + ' redisTotal=' + S.steps.s02roundB.redisTotal + ' apiRowSum=' + S.steps.s02roundB.apiRowSum + ' uiHits=' + S.steps.s02roundB.uiKpiHits);
} catch (e) { S.steps.s02roundB = { ok: false, err: String(e).slice(0, 250) }; await shot('02b-after-reversed-FAIL'); log('[s02B] FAIL ' + e); }

// ══ Step4: N2 三源对账 + 结论字段（n2-experiment.json）════════════════════════
try {
  const rdA = JSON.parse(fs.readFileSync(OUT + '/n2-redis-roundA.json', 'utf8'));
  const rdB = JSON.parse(fs.readFileSync(OUT + '/n2-redis-roundB.json', 'utf8'));
  const apiArows = tsRows(JSON.parse(fs.readFileSync(OUT + '/n2-api-roundA.json', 'utf8')));
  const apiBrows = tsRows(JSON.parse(fs.readFileSync(OUT + '/n2-api-roundB.json', 'utf8')));
  const pageA = JSON.parse(fs.readFileSync(OUT + '/n2-page-roundA.json', 'utf8'));
  const pageB = JSON.parse(fs.readFileSync(OUT + '/n2-page-roundB.json', 'utf8'));
  const sumSent = 13;
  const dA = S.steps.s02roundA.fieldDelta || {};
  const dB = S.steps.s02roundB.fieldDelta || {};
  const expected = { '/api/order/**': 6, '/api/user/**': 3, '/demo/**': 4 };
  const verdict = {
    redisFieldDeltaA: dA, redisFieldDeltaB: dB,
    fieldDeltaMatchesPlan: Object.entries(expected).every(([k, v]) => Math.abs((dA[k] || 0) - v) <= 0) && Object.values(dA).reduce((a, b) => a + b, 0) === sumSent,
    fieldDeltaMatchesPlanB: Object.entries(expected).every(([k, v]) => Math.abs((dB[k] || 0) - v) <= 0) && Object.values(dB).reduce((a, b) => a + b, 0) === sumSent,
    ruleRowsNonZeroA: apiArows.filter((r) => ['/api/order/**', '/api/user/**', '/demo/**'].includes(r.path)).every((r) => (Number(r.hits_24h) || 0) > 0),
    noConcretePathFields: ![...Object.keys(rdA.fields), ...Object.keys(rdB.fields)].some((k) => /\/(api\/order\/list|api\/user\/list|demo\/anything)#/.test(k)),
    // 顺序无关性：两轮 field→row 映射逐行差值一致
    orderIndependence: JSON.stringify(S.steps.s02roundA.rowDelta) === JSON.stringify(S.steps.s02roundB.rowDelta),
    rowDeltaA: S.steps.s02roundA.rowDelta, rowDeltaB: S.steps.s02roundB.rowDelta,
    doubleCountRatioA: S.steps.s02roundA.apiRowSum / Math.max(1, sumFields(rdA.fields) - sumFields(redisBase.fields)),
    doubleCountRatioB: S.steps.s02roundB.apiRowSum / Math.max(1, sumFields(rdB.fields) - sumFields(rdA.fields)),
    apiVsPageA: { apiRowSum: S.steps.s02roundA.apiRowSum, uiKpiHits: parseNum(pageA.ui.kpi['mon-kpi-hits']?.value), uiRing: parseNum(pageA.ui.ringTotal) },
    apiVsPageB: { apiRowSum: S.steps.s02roundB.apiRowSum, uiKpiHits: parseNum(pageB.ui.kpi['mon-kpi-hits']?.value), uiRing: parseNum(pageB.ui.ringTotal) }
  };
  dump('n2-experiment.json', { sentPerRound: sumSent, verdict, apiRowsA: apiArows.map((r) => ({ id: r.route_id, name: r.route_name, path: r.path, hits: r.hits_24h, err: r.errors, c5xx: r.status_codes?.c5xx, agg: r.aggregated })), apiRowsB: apiBrows.map((r) => ({ id: r.route_id, name: r.route_name, path: r.path, hits: r.hits_24h, err: r.errors, c5xx: r.status_codes?.c5xx, agg: r.aggregated })), redisA: rdA.fields, redisB: rdB.fields, pageA, pageB });
  log('[n2] matchesA=' + verdict.fieldDeltaMatchesPlan + ' matchesB=' + verdict.fieldDeltaMatchesPlanB + ' ruleNonZero=' + verdict.ruleRowsNonZeroA + ' noConcrete=' + verdict.noConcretePathFields + ' orderIndep=' + verdict.orderIndependence + ' ratioA=' + verdict.doubleCountRatioA?.toFixed(3) + ' ratioB=' + verdict.doubleCountRatioB?.toFixed(3));
} catch (e) { log('[n2] reconcile FAIL ' + e); }

// ══ 检查3: 状态码分布（03-status-dist）════════════════════════════════════════
try {
  const d = await readKpi();
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  await shot('03-status-dist');
  S.steps.s03status = { ok: !!(d.buckets && (d.buckets.c4xx || d.buckets.c5xx)), buckets: d.buckets, ringTotal: d.ringTotal };
  log('[s03status] buckets=' + JSON.stringify(d.buckets));
} catch (e) { S.steps.s03status = { ok: false, err: String(e).slice(0, 250) }; await shot('03-status-dist-FAIL'); log('[s03status] FAIL ' + e); }

// ══ 检查4: 慢路由 Top5（04-slow）══════════════════════════════════════════════
try {
  await page.locator('[data-testid="mon-slow-card"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(500);
  const k = await readKpi();
  await shot('04-slow');
  S.steps.s04slow = { ok: k.slowRows.length > 0 || !!k.slowEmpty, rows: k.slowRows, empty: k.slowEmpty };
  log('[s04slow] rows=' + JSON.stringify(k.slowRows) + ' empty=' + k.slowEmpty);
} catch (e) { S.steps.s04slow = { ok: false, err: String(e).slice(0, 250) }; await shot('04-slow-FAIL'); log('[s04slow] FAIL ' + e); }

// ══ 检查5: 上游健康（05-upstream）═════════════════════════════════════════════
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
  await shot('05-upstream');
  S.steps.s05up = { ok: up.rows.length > 0 && up.rows.every((r) => r.state === 'warn' || /正常/.test(r.label)), rowCount: up.rows.length, bad: up.bad, rows: up.rows };
  log('[s05up] rows=' + JSON.stringify(up.rows.map((r) => r.name + ':' + r.state + ':' + r.ms)) + ' bad=' + up.bad);
} catch (e) { S.steps.s05up = { ok: false, err: String(e).slice(0, 250) }; await shot('05-upstream-FAIL'); log('[s05up] FAIL ' + e); }

// ══ 检查6: 时间范围三档（06/07/08-range-*.png）════════════════════════════════
try {
  const tsReq = [];
  const onReq = (r) => { const u = r.url(); if (u.includes('/v1/monitor/gateway/timeseries')) tsReq.push(u.slice(u.indexOf('/v1'))); };
  page.on('request', onReq);
  const radios = page.locator('[data-testid="mon-range-seg"] button[role="radio"]');
  const ranges = ['1h', '24h', '7d'];
  const shotName = { '1h': '06-range-1h', '24h': '07-range-24h', '7d': '08-range-7d' };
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
  dump('range-switch.json', { per, tsReq: tsReq.slice(0, 10) });
  S.steps.s06range = { ok: Object.values(per).every((p) => p.qpsChart || p.latencyChart), per, tsReq: tsReq.slice(0, 10) };
  log('[s06range] per=' + JSON.stringify(per));
} catch (e) { S.steps.s06range = { ok: false, err: String(e).slice(0, 250) }; log('[s06range] FAIL ' + e); }

// ══ 检查7: 自动刷新开关（09-autorefresh）══════════════════════════════════════
try {
  const sw = page.locator('[data-testid="mon-autorefresh-switch"] button[role="switch"]');
  const defChecked = await sw.getAttribute('aria-checked').catch(() => null);
  await sw.click().catch(() => {});
  await page.waitForTimeout(400);
  const offChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const offText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(12000);
  const offText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('09-autorefresh-off');
  await sw.click().catch(() => {});
  await page.waitForTimeout(400);
  const onChecked = await sw.getAttribute('aria-checked').catch(() => null);
  const onText = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await page.waitForTimeout(8000);
  const onText2 = (await page.locator('[data-testid="mon-last-refresh"]').textContent().catch(() => '')).trim();
  await shot('09-autorefresh');
  S.steps.s07autorefresh = {
    ok: defChecked === 'true' && offChecked === 'false' && offText === offText2 && onChecked === 'true' && onText !== onText2,
    default: defChecked, offFrozen: offText === offText2, afterOn: onChecked, onResumed: onText !== onText2
  };
  log('[s07autorefresh] ' + JSON.stringify(S.steps.s07autorefresh));
} catch (e) { S.steps.s07autorefresh = { ok: false, err: String(e).slice(0, 250) }; await shot('09-autorefresh-FAIL'); log('[s07autorefresh] FAIL ' + e); }

// ══ 检查8: 环状总览（10-ring）═════════════════════════════════════════════════
try {
  const d = await readKpi();
  await page.locator('[data-testid="mon-donut"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-donut"]').screenshot({ path: OUT + '/10-ring.png' });
  const ringNum = Number(String(d.ringTotal).replace(/,/g, ''));
  S.steps.s08ring = { ok: !isNaN(ringNum) && ringNum > 0, ringTotal: d.ringTotal, buckets: d.buckets };
  log('[s08ring] ringTotal=' + d.ringTotal);
} catch (e) { S.steps.s08ring = { ok: false, err: String(e).slice(0, 250) }; await shot('10-ring-FAIL'); log('[s08ring] FAIL ' + e); }

// ══ 检查9: 路由数一致性（徽标 = GET /v1/routes 树节点数）（11-consistency）════
try {
  const tree = await api('/v1/routes');
  const flat = [];
  const walk = (l) => { for (const n of l || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(bizOk(tree) ? (tree.body.data || tree.body) : []);
  dump('api-tree.json', { status: tree.status, count: flat.length, nodes: flat.map((n) => ({ id: String(n.id), name: n.route_name, type: n.route_type, status: n.status })) });
  const k = await readKpi();
  const badge = (k.badgeRoutes || '').replace(/^路由数/, '').trim();
  await page.locator('[data-testid="mon-stream-badge"]').scrollIntoViewIfNeeded().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('[data-testid="mon-stream-badge"]').screenshot({ path: OUT + '/11-consistency.png' });
  S.steps.s09consistency = { ok: badge === String(flat.length), badgeRoutes: k.badgeRoutes, badgeParsed: badge, treeCount: flat.length, streamState: k.streamState, apiOk: bizOk(tree) };
  log('[s09consistency] badge=' + k.badgeRoutes + ' parsed=' + badge + ' treeCount=' + flat.length + ' match=' + S.steps.s09consistency.ok);
} catch (e) { S.steps.s09consistency = { ok: false, err: String(e).slice(0, 250) }; log('[s09consistency] FAIL ' + e); }

// ══ 检查10: 监控接口 vs 页面最终一致性（12-api-vs-ui）═════════════════════════
try {
  await ensureAuthed();
  await page.waitForTimeout(5500);
  const ui = await readKpi();
  const ts = await api('/v1/monitor/routes/traffic-summary');
  const rows = tsRows(ts);
  const cmp = {
    apiRowSum: rowsum(rows), uiKpiHitsRaw: ui.kpi['mon-kpi-hits']?.value, uiKpiHitsParsed: parseNum(ui.kpi['mon-kpi-hits']?.value),
    apiC5xxSum: rowsumC5xx(rows), uiBucketC5xx: ui.buckets.c5xx, uiRing: ui.ringTotal,
    apiErrSum: rowsum(rows, 'errors'), uiKpiErrorRaw: ui.kpi['mon-kpi-error']?.value,
    rowsWithHits: rows.filter((r) => (Number(r.hits_24h) || 0) > 0).map((r) => `${r.route_id} ${r.route_name}=${r.hits_24h}/agg=${r.aggregated}`)
  };
  cmp.pageMatchesApi = cmp.uiKpiHitsParsed === cmp.apiRowSum;
  dump('n2-api-vs-ui.json', { cmp, uiKpi: Object.fromEntries(Object.entries(ui.kpi).map(([k, v]) => [k, v?.value])) });
  S.steps.s10apivui = { ok: cmp.pageMatchesApi, ...cmp };
  log('[s10apivui] apiRowSum=' + cmp.apiRowSum + ' uiHits=' + cmp.uiKpiHitsParsed + ' match=' + cmp.pageMatchesApi);
} catch (e) { S.steps.s10apivui = { ok: false, err: String(e).slice(0, 250) }; log('[s10apivui] FAIL ' + e); }

S.console = S.console.slice(0, 80);
S.http4xx = S.http4xx.slice(0, 80);
S.monitorApi = S.monitorApi.slice(0, 80);
dump('summary.json', S);
log('[done] fired total=' + 26 + ' consoleErrors=' + S.console.length + ' http4xx=' + S.http4xx.length);
logf.end();
await browser.close();
