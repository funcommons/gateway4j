// BL-E 监控大盘 R4 —— N2 双算收口验证（HEAD 019da6e，2026-12-16）
// N2 修复点（019da6e）：Monitor.vue leafTraffic 过滤 aggregated:true 父行 → KPI/环/桶/慢路由不再双算。
// 验收口径：leafRowSum（排除 aggregated:true）差值 == Redis 差值 == 实际发送数（R3 是全行和=2×Redis）。
// 流量口径：Round A order×6→user×3→demo×4；Round B（换序）demo×4→user×3→order×6；各 13 发。
// 打完等 6s（5s 刷写落盘）再三源同刻取数；差值法隔离基线残量。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
import { execSync } from 'child_process';

const OUT = '/tmp/gw4j-regress4/BL-E';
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
const dump = (name, obj) => fs.writeFileSync(`${OUT}/${name}`, JSON.stringify(obj, null, 2)); // 修 R3 坑：不再追加 .json，调用处自带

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
// N2 主验收口径：排除 aggregated:true 父行后的叶子行和（与前端 leafTraffic 同口径）
const leafRows = (rows) => rows.filter((r) => r.aggregated !== true);
const leafRowSum = (rows) => leafRows(rows).reduce((a, r) => a + (Number(r.hits_24h) || 0), 0);
const allRowSum = (rows) => rows.reduce((a, r) => a + (Number(r.hits_24h) || 0), 0);
const leafC5xxSum = (rows) => leafRows(rows).reduce((a, r) => a + (Number((r.status_codes || {}).c5xx) || 0), 0);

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
async function fire(path, n, host, tag, records) {
  for (let i = 0; i < n; i++) {
    const r = hit(path, host);
    records.push({ tag, seq: i + 1, path, host, ...r });
    log(`[hit] ${tag}#${i + 1} ${path} host=${host || '-'} -> ${r.status}/${r.code} ${r.ms}ms`);
    if (i < n - 1) await new Promise((res) => setTimeout(res, 1050));
  }
}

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
const rowsById = (rows) => Object.fromEntries(rows.map((r) => [String(r.route_id), r]));
function rowDelta(rowsAfter, rowsBefore) {
  const b = rowsById(rowsBefore), out = {};
  for (const r of rowsAfter) {
    const prev = b[String(r.route_id)];
    out[`${r.route_id} ${r.route_name} agg=${r.aggregated === true ? 'T' : 'F'}`] = {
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

// ── 登录（一个 context 贯穿；限流 10/min → 间隔 ≥8s）─────────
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
  await shot('00-login-FAIL'); dump('00-state.json', S);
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

// 三源同刻取数：Redis + API + （轮询）页面
async function snapshot3(tag, prevApiRows, wantLeafSum) {
  const rd = redisRead();
  fs.writeFileSync(`${OUT}/n2-redis-${tag}.txt`, `== ${tag} == ttl=${rd.ttl}\n` + rd.raw);
  dump(`n2-redis-${tag}.json`, { ttl: rd.ttl, fields: rd.fields, redisTotal: sumFields(rd.fields) });
  const ts = await api('/v1/monitor/routes/traffic-summary');
  dump(`n2-api-${tag}.json`, { fetchedAt: new Date().toISOString(), rows: tsRows(ts) });
  const rows = tsRows(ts);
  const leaf = leafRowSum(rows);
  // 轮询页面至 KPI hits 与 leaf 同值（≤24s），记录变化时延
  const sig0 = JSON.stringify([prevApiRows]);
  let ui = null, changedAtSec = null, ticks = 0, lastTxt = (await readKpi()).lastRefresh;
  for (let i = 0; i < 16; i++) {
    await page.waitForTimeout(1500);
    const now = await readKpi();
    if (now.lastRefresh !== lastTxt) { ticks++; lastTxt = now.lastRefresh; }
    const hits = parseNum(now.kpi['mon-kpi-hits']?.value);
    if (wantLeafSum !== null && hits === wantLeafSum) { changedAtSec = Math.round((i + 1) * 1.5); ui = now; break; }
    ui = now;
  }
  return { rd, rows, leaf, all: allRowSum(rows), c5xxLeaf: leafC5xxSum(rows), ui, changedAtSec, ticks };
}

// ══ Step1: 冷加载基线（01-baseline）+ Redis/API 基线三源 ══════════════════════
let base = null, redisBase = null, apiBaseRows = null, baseLeaf = 0;
try {
  await page.waitForSelector('[data-testid="mon-page"]', { timeout: 15000 });
  await page.waitForTimeout(3000);
  await ensureAuthed();
  base = await readKpi();
  await shot('01-baseline');
  redisBase = redisRead();
  fs.writeFileSync(OUT + '/redis-baseline.txt', '== baseline before experiment == ttl=' + redisBase.ttl + '\n' + redisBase.raw);
  const tsBase = await api('/v1/monitor/routes/traffic-summary');
  dump('n2-api-baseline.json', { fetchedAt: new Date().toISOString(), redisTtl: redisBase.ttl, redisTotal: sumFields(redisBase.fields), rows: tsRows(tsBase) });
  apiBaseRows = tsRows(tsBase);
  baseLeaf = leafRowSum(apiBaseRows);
  dump('kpi-baseline.json', base);
  S.steps.s01 = { ok: Object.values(base.kpi).every((k) => k && k.value !== null), kpi: Object.fromEntries(Object.entries(base.kpi).map(([k, v]) => [k, v?.value])), ringTotal: base.ringTotal, buckets: base.buckets, redisTotal: sumFields(redisBase.fields), apiAllRowSum: allRowSum(apiBaseRows), apiLeafRowSum: baseLeaf };
  log('[s01] baseline kpiHits=' + base.kpi['mon-kpi-hits']?.value + ' ring=' + base.ringTotal + ' redisTotal=' + S.steps.s01.redisTotal + ' leafSum=' + baseLeaf + ' allSum=' + S.steps.s01.apiAllRowSum);
} catch (e) { S.steps.s01 = { ok: false, err: String(e).slice(0, 250) }; await shot('01-baseline-FAIL'); log('[s01] FAIL ' + e); }

// ══ Step2: Round A —— order×6 → user×3 → demo×4（1.05s 间隔，共 13 发）════════
let snapA = null;
try {
  await ensureAuthed();
  const rec = [];
  const t0 = Date.now();
  await fire('/api/order/list', 6, 'api.example.com', 'order', rec);
  await fire('/api/user/list', 3, 'api.example.com', 'user', rec);
  await fire('/demo/anything', 4, 'a.demo.example.com', 'demo', rec);
  const firedMs = Date.now() - t0;
  dump('n2-traffic-roundA.json', { firedAt: new Date().toISOString(), firedMs, plan: 'order6->user3->demo4', records: rec });
  log('[s02A] fired 13 in ' + firedMs + 'ms, settle 6s for 5s-flush...');
  await page.waitForTimeout(6000); // 5s 刷写落盘
  snapA = await snapshot3('roundA', apiBaseRows, baseLeaf + 13);
  await shot('02-after');
  dump('n2-page-roundA.json', { ui: snapA.ui, changedAtSec: snapA.changedAtSec, refreshTicks: snapA.ticks });
  S.steps.s02roundA = {
    ok: true, fired: rec.length,
    redisTotal: sumFields(snapA.rd.fields), apiLeafRowSum: snapA.leaf, apiAllRowSum: snapA.all, apiC5xxLeaf: snapA.c5xxLeaf,
    uiKpiHits: snapA.ui.kpi['mon-kpi-hits']?.value, uiRing: snapA.ui.ringTotal, changedAtSec: snapA.changedAtSec, ticks: snapA.ticks,
    fieldDelta: fieldDelta(snapA.rd.fields, redisBase.fields), rowDelta: rowDelta(snapA.rows, apiBaseRows)
  };
  log('[s02A] redisTotal=' + S.steps.s02roundA.redisTotal + ' leafSum=' + snapA.leaf + ' allSum=' + snapA.all + ' uiHits=' + S.steps.s02roundA.uiKpiHits + ' changedAt=' + snapA.changedAtSec + 's');
} catch (e) { S.steps.s02roundA = { ok: false, err: String(e).slice(0, 250) }; await shot('02-after-FAIL'); log('[s02A] FAIL ' + e); }

// ══ Step3: Round B —— 换序 demo×4 → user×3 → order×6（顺序无关性）═════════════
let snapB = null;
try {
  await page.waitForTimeout(4000);
  await ensureAuthed();
  const rec = [];
  const t0 = Date.now();
  await fire('/demo/anything', 4, 'a.demo.example.com', 'demo', rec);
  await fire('/api/user/list', 3, 'api.example.com', 'user', rec);
  await fire('/api/order/list', 6, 'api.example.com', 'order', rec);
  const firedMs = Date.now() - t0;
  dump('n2-traffic-roundB.json', { firedAt: new Date().toISOString(), firedMs, plan: 'demo4->user3->order6', records: rec });
  log('[s02B] fired 13 in ' + firedMs + 'ms, settle 6s...');
  await page.waitForTimeout(6000);
  snapB = await snapshot3('roundB', snapA ? snapA.rows : apiBaseRows, (snapA ? snapA.leaf : baseLeaf) + 13);
  await shot('02b-after-reversed');
  dump('n2-page-roundB.json', { ui: snapB.ui, changedAtSec: snapB.changedAtSec });
  S.steps.s02roundB = {
    ok: true, fired: rec.length,
    redisTotal: sumFields(snapB.rd.fields), apiLeafRowSum: snapB.leaf, apiAllRowSum: snapB.all, apiC5xxLeaf: snapB.c5xxLeaf,
    uiKpiHits: snapB.ui.kpi['mon-kpi-hits']?.value, uiRing: snapB.ui.ringTotal, changedAtSec: snapB.changedAtSec,
    fieldDelta: fieldDelta(snapB.rd.fields, snapA ? snapA.rd.fields : redisBase.fields),
    rowDelta: rowDelta(snapB.rows, snapA ? snapA.rows : apiBaseRows)
  };
  log('[s02B] redisTotal=' + S.steps.s02roundB.redisTotal + ' leafSum=' + snapB.leaf + ' allSum=' + snapB.all + ' uiHits=' + S.steps.s02roundB.uiKpiHits + ' changedAt=' + snapB.changedAtSec + 's');
} catch (e) { S.steps.s02roundB = { ok: false, err: String(e).slice(0, 250) }; await shot('02b-after-reversed-FAIL'); log('[s02B] FAIL ' + e); }

// ══ Step4: N2 三源对账 + 结论字段（n2-experiment.json）════════════════════════
try {
  const dA = S.steps.s02roundA.fieldDelta || {}, dB = S.steps.s02roundB.fieldDelta || {};
  const expected = { '/api/order/**': 6, '/api/user/**': 3, '/demo/**': 4 };
  const rowDA = S.steps.s02roundA.rowDelta || {}, rowDB = S.steps.s02roundB.rowDelta || {};
  const rowsA = snapA ? snapA.rows : [], rowsB = snapB ? snapB.rows : [];
  const leafArows = leafRows(rowsA);
  const verdict = {
    // 主验收：行和(叶子) == Redis 差值 == 13，且页面 KPI/环/5xx桶 == 同值
    roundA: {
      redisDelta: Object.values(dA).reduce((a, b) => a + b, 0),
      apiLeafRowSumDelta: snapA ? snapA.leaf - baseLeaf : null,
      apiAllRowSumDelta: snapA ? snapA.all - allRowSum(apiBaseRows) : null,
      uiKpiHits: parseNum(snapA?.ui?.kpi?.['mon-kpi-hits']?.value),
      uiRing: parseNum(snapA?.ui?.ringTotal),
      uiC5xxBucket: snapA?.ui?.buckets?.c5xx,
      badgeRequests: snapA?.ui?.badgeRequests
    },
    roundB: {
      redisDelta: Object.values(dB).reduce((a, b) => a + b, 0),
      apiLeafRowSumDelta: snapB ? snapB.leaf - (snapA ? snapA.leaf : baseLeaf) : null,
      apiAllRowSumDelta: snapB ? snapB.all - (snapA ? snapA.all : 0) : null,
      uiKpiHits: parseNum(snapB?.ui?.kpi?.['mon-kpi-hits']?.value),
      uiRing: parseNum(snapB?.ui?.ringTotal),
      uiC5xxBucket: snapB?.ui?.buckets?.c5xx,
      badgeRequests: snapB?.ui?.badgeRequests
    },
    fieldDeltaA: dA, fieldDeltaB: dB,
    fieldDeltaMatchesPlanA: Object.entries(expected).every(([k, v]) => (dA[k] || 0) === v),
    fieldDeltaMatchesPlanB: Object.entries(expected).every(([k, v]) => (dB[k] || 0) === v),
    ruleRowsNonZero: leafArows.filter((r) => ['/api/order/**', '/api/user/**', '/demo/**'].includes(r.path)).map((r) => `${r.path}=${r.hits_24h}`),
    aggregatedRowsExcludedByUi: rowsA.filter((r) => r.aggregated === true).map((r) => `${r.route_id} ${r.route_name} hits=${r.hits_24h}`),
    noConcretePathFields: ![...Object.keys((snapA?.rd?.fields) || {}), ...Object.keys((snapB?.rd?.fields) || {})].some((k) => /\/(api\/order\/list|api\/user\/list|demo\/anything)#/.test(k)),
    // 顺序无关性：两轮逐行差值映射一致
    orderIndependence: JSON.stringify(rowDA) === JSON.stringify(rowDB),
    rowDeltaA: rowDA, rowDeltaB: rowDB
  };
  dump('n2-experiment.json', { sentPerRound: 13, verdict, apiRowsA: rowsA.map((r) => ({ id: r.route_id, name: r.route_name, path: r.path, hits: r.hits_24h, err: r.errors, c5xx: r.status_codes?.c5xx, agg: r.aggregated })), apiRowsB: rowsB.map((r) => ({ id: r.route_id, name: r.route_name, path: r.path, hits: r.hits_24h, err: r.errors, c5xx: r.status_codes?.c5xx, agg: r.aggregated })), redisA: snapA?.rd?.fields, redisB: snapB?.rd?.fields });
  log('[n2] planA=' + verdict.fieldDeltaMatchesPlanA + ' planB=' + verdict.fieldDeltaMatchesPlanB + ' orderIndep=' + verdict.orderIndependence + ' noConcrete=' + verdict.noConcretePathFields);
  log('[n2] A: redisDelta=' + verdict.roundA.redisDelta + ' leafDelta=' + verdict.roundA.apiLeafRowSumDelta + ' allDelta=' + verdict.roundA.apiAllRowSumDelta + ' ui=' + verdict.roundA.uiKpiHits + ' ring=' + verdict.roundA.uiRing);
  log('[n2] B: redisDelta=' + verdict.roundB.redisDelta + ' leafDelta=' + verdict.roundB.apiLeafRowSumDelta + ' allDelta=' + verdict.roundB.apiAllRowSumDelta + ' ui=' + verdict.roundB.uiKpiHits + ' ring=' + verdict.roundB.uiRing);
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

// ══ 检查10: 监控接口 vs 页面最终一致性（n2-api-vs-ui）═════════════════════════
try {
  await ensureAuthed();
  await page.waitForTimeout(5500);
  const ui = await readKpi();
  const ts = await api('/v1/monitor/routes/traffic-summary');
  const rows = tsRows(ts);
  const cmp = {
    apiLeafRowSum: leafRowSum(rows), apiAllRowSum: allRowSum(rows), uiKpiHitsParsed: parseNum(ui.kpi['mon-kpi-hits']?.value),
    apiC5xxLeaf: leafC5xxSum(rows), uiBucketC5xx: ui.buckets.c5xx, uiRing: ui.ringTotal,
    apiErrLeaf: leafRows(rows).reduce((a, r) => a + (Number(r.errors) || 0), 0), uiKpiErrorRaw: ui.kpi['mon-kpi-error']?.value,
    badgeRequests: ui.badgeRequests,
    leafRowsWithHits: leafRows(rows).filter((r) => (Number(r.hits_24h) || 0) > 0).map((r) => `${r.route_id} ${r.route_name}=${r.hits_24h}`),
    aggregatedRows: rows.filter((r) => r.aggregated === true).map((r) => `${r.route_id} ${r.route_name}=${r.hits_24h}`)
  };
  cmp.pageMatchesApi = cmp.uiKpiHitsParsed === cmp.apiLeafRowSum;
  cmp.noDoubleCount = cmp.apiAllRowSum === cmp.apiLeafRowSum || rows.filter((r) => r.aggregated === true && (Number(r.hits_24h) || 0) > 0).length === 0;
  dump('n2-api-vs-ui.json', { cmp, uiKpi: Object.fromEntries(Object.entries(ui.kpi).map(([k, v]) => [k, v?.value])) });
  S.steps.s10apivui = { ok: cmp.pageMatchesApi, ...cmp };
  log('[s10apivui] leafSum=' + cmp.apiLeafRowSum + ' allSum=' + cmp.apiAllRowSum + ' uiHits=' + cmp.uiKpiHitsParsed + ' match=' + cmp.pageMatchesApi);
} catch (e) { S.steps.s10apivui = { ok: false, err: String(e).slice(0, 250) }; log('[s10apivui] FAIL ' + e); }

S.console = S.console.slice(0, 80);
S.http4xx = S.http4xx.slice(0, 80);
S.monitorApi = S.monitorApi.slice(0, 80);
dump('summary.json', S);
log('[done] fired total=26 consoleErrors=' + S.console.length + ' http4xx=' + S.http4xx.length + ' monitorApi=' + S.monitorApi.length);
logf.end();
await browser.close();
