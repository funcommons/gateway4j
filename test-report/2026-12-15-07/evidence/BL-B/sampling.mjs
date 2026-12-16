// R3 采样：46828e1 部署后（22:26 部署 / 22:45 开跑）画布首载竞态定界 —— 10 次全新冷加载（只测不改）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress3/BL-B';
if (!fs.existsSync(OUT)) fs.mkdirSync(OUT, { recursive: true });
const logf = fs.createWriteStream(OUT + '/sampling.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };

const TOPO = 'http://localhost:9302/v2/routes/topology';

const canvasState = (page) => page.evaluate(() => ({
  canvas: !!document.querySelector('[data-testid="rt-canvas"]'),
  nodes: document.querySelectorAll('.topo-node').length,
  edges: document.querySelectorAll('.topo-edge').length,
  skeleton: !!document.querySelector('[data-testid="rt-skeleton"]'),
  error: !!document.querySelector('[data-testid="rt-error"]'),
  empty: !!document.querySelector('[data-testid="rt-empty"]'),
  zoom: document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null,
  stageTf: document.querySelector('.topo-stage')?.getAttribute('style')?.slice(0, 160) || null,
  url: location.pathname
})).catch(() => null);

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
let loginCount = 0;
const kicked = [];

// ── 首页登录一次（storageState 留在 context，后续新 page 复用）──
{
  const p = await ctx.newPage();
  p.setDefaultTimeout(20000);
  await p.goto(TOPO);
  await p.waitForTimeout(1500);
  if (p.url().includes('/login')) {
    log('[auth] 首次进入被弹回登录页，执行登录');
    await p.fill('input[type="text"], input:not([type="password"])', 'admin');
    await p.fill('input[type="password"]', 'admin123');
    await p.click('.submit-btn');
    await p.waitForURL(/topology|v2/, { timeout: 25000 }).catch(() => {});
    loginCount++;
  }
  await p.waitForTimeout(1000);
  await p.close();
}

const rows = [];
const blankSamples = [];
const N = 10;
for (let i = 1; i <= N; i++) {
  const page = await ctx.newPage();
  page.setDefaultTimeout(20000);
  const errs = [];
  const http4 = [];
  const netFail = [];
  page.on('console', (m) => { if (m.type() === 'error') errs.push(m.text().slice(0, 200)); });
  page.on('pageerror', (e) => errs.push('PAGEERROR ' + String(e).slice(0, 200)));
  page.on('response', (r) => { if (r.status() >= 400) http4.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 120)}`); });
  page.on('requestfailed', (r) => { const t = r.failure()?.errorText || ''; if (!/favicon|ERR_ABORTED/.test(t)) netFail.push(`${r.request().method()} ${r.url().slice(0, 120)} ${t}`); });
  // 清缓存语义：CDP 关缓存，资产全部走网络
  const cdp = await page.context().newCDPSession(page);
  await cdp.send('Network.enable').catch(() => {});
  await cdp.send('Network.setCacheDisabled', { cacheDisabled: true }).catch(() => {});

  const t0 = Date.now();
  await page.goto(TOPO, { waitUntil: 'domcontentloaded' }).catch((e) => log(`[L${i}] goto 异常 ${e}`));
  // 若被踢回登录页（auth boot 竞态），记录并重登一次
  await page.waitForTimeout(1200);
  if (page.url().includes('/login')) {
    kicked.push(i);
    log(`[L${i}] auth 竞态被弹回登录页，重登`);
    await page.fill('input[type="text"], input:not([type="password"])', 'admin');
    await page.fill('input[type="password"]', 'admin123');
    await page.click('.submit-btn');
    await page.waitForURL(/topology|v2/, { timeout: 25000 }).catch(() => {});
    loginCount++;
  }
  let tFirstNode = null;
  const snaps = [];
  const st0 = Date.now();
  while (Date.now() - st0 < 8000) {
    const st = await canvasState(page);
    if (st) {
      snaps.push({ t: Date.now() - st0, n: st.nodes, z: st.zoom, sk: st.skeleton, err: st.error, emp: st.empty });
      if (st.nodes > 0 && tFirstNode === null && !st.skeleton) tFirstNode = Date.now() - st0;
    }
    await page.waitForTimeout(250);
  }
  const finalState = await canvasState(page);
  const blank = finalState && finalState.canvas && finalState.nodes === 0 && !finalState.skeleton && !finalState.error && !finalState.empty;
  const rendered = finalState && finalState.nodes > 0 && !finalState.skeleton;
  const autoRecovered = rendered && snaps.some((s) => s.n === 0 && !s.sk && !s.err && !s.emp && s.z);
  if (rendered) await page.screenshot({ path: `${OUT}/cl3-${String(i).padStart(2, '0')}-ok.png` });
  else await page.screenshot({ path: `${OUT}/blank-${String(i).padStart(2, '0')}.png` });
  const row = {
    i, verdict: blank ? 'BLANK' : rendered ? 'OK' : finalState?.error ? 'ERROR' : finalState?.empty ? 'EMPTY' : finalState?.skeleton ? 'SKELETON>8s' : 'OTHER',
    kicked: kicked.includes(i), tFirstNode, zoom: finalState?.zoom, nodes: finalState?.nodes, edges: finalState?.edges, autoRecovered,
    snaps: snaps.filter((s, idx) => idx === 0 || s.n !== snaps[idx - 1].n || s.z !== snaps[idx - 1].z).slice(0, 8),
    console: errs.slice(0, 5), http4: http4.slice(0, 5), netFail: netFail.slice(0, 5)
  };
  rows.push(row);
  log(`[L${i}] ${row.verdict} firstNode=${tFirstNode}ms zoom=${row.zoom} nodes=${row.nodes} edges=${row.edges} console=${errs.length} http4=${http4.length} netFail=${netFail.length}`);
  if (row.snaps.length) log(`   snaps: ${JSON.stringify(row.snaps)}`);
  if (errs.length) log(`   console: ${JSON.stringify(errs.slice(0, 3))}`);
  if (http4.length) log(`   http4: ${JSON.stringify(http4.slice(0, 3))}`);
  if (netFail.length) log(`   netFail: ${JSON.stringify(netFail.slice(0, 3))}`);
  if (blank) blankSamples.push({ i, page, row });
  await page.waitForTimeout(1200);
}

fs.writeFileSync(OUT + '/sampling-rows.json', JSON.stringify({ rows, kicked, loginCount, startedAt: '22:45 (deploy 22:26, ~19min after)', head: '46828e1' }, null, 2));
const okN = rows.filter((r) => r.verdict === 'OK').length;
const blankN = rows.filter((r) => r.verdict === 'BLANK').length;
log(`[SUMMARY] OK=${okN}/${N} BLANK=${blankN}/${N} others=${N - okN - blankN} login=${loginCount} kicked=${JSON.stringify(kicked)}`);
log('[SUMMARY] rows=' + JSON.stringify(rows.map((r) => `${r.i}:${r.verdict}${r.tFirstNode ? '@' + r.tFirstNode + 'ms' : ''}${r.zoom ? 'z' + r.zoom : ''}`)));
await browser.close();
process.exit(0);
