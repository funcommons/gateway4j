// 实验 A：54c93e0 画布首载空白定性 —— 20 次全新冷加载矩阵 + 恢复实验（只测不改）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
if (!fs.existsSync(OUT)) fs.mkdirSync(OUT, { recursive: true });
const logf = fs.createWriteStream(OUT + '/expA.log', { flags: 'a' });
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
const N = 20;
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
  let tFirstNode = null;
  let finalState = null;
  const snaps = [];
  let blankStreak = 0;
  while (Date.now() - t0 < 8000) {
    const st = await canvasState(page);
    if (st) {
      snaps.push({ t: Date.now() - t0, n: st.nodes, z: st.zoom, sk: st.skeleton, err: st.error, emp: st.empty });
      if (st.nodes > 0 && tFirstNode === null && !st.skeleton) tFirstNode = Date.now() - t0;
      if (st.nodes === 0 && !st.skeleton && !st.error && !st.empty && st.canvas) blankStreak++;
      else blankStreak = 0;
    }
    await page.waitForTimeout(250);
  }
  finalState = await canvasState(page);
  // 空白判定：8s 观察窗结束时 canvas 在但 0 节点，且无 skeleton/error/empty 态
  const blank = finalState && finalState.canvas && finalState.nodes === 0 && !finalState.skeleton && !finalState.error && !finalState.empty;
  const rendered = finalState && finalState.nodes > 0 && !finalState.skeleton;
  // 是否「先空后自愈」（观察窗内曾经 0 节点但最终渲染）
  const autoRecovered = rendered && snaps.some((s) => s.n === 0 && !s.sk && !s.err && !s.emp && s.z);
  if (rendered) await page.screenshot({ path: `${OUT}/clA-${String(i).padStart(2, '0')}-ok.png` });
  else await page.screenshot({ path: `${OUT}/blank-${String(i).padStart(2, '0')}.png` });
  const row = {
    i, verdict: blank ? 'BLANK' : rendered ? 'OK' : finalState?.error ? 'ERROR' : finalState?.empty ? 'EMPTY' : finalState?.skeleton ? 'SKELETON>8s' : 'OTHER',
    tFirstNode, zoom: finalState?.zoom, nodes: finalState?.nodes, edges: finalState?.edges,
    blankStreak, snaps: snaps.filter((s, idx) => idx === 0 || s.n !== snaps[idx - 1].n || s.z !== snaps[idx - 1].z).slice(0, 8),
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

// ── 恢复实验：对空白样本测三种手段 ──
const recover = [];
for (const b of blankSamples.slice(0, 3)) {
  const page = b.page;
  log(`[R${b.i}] 空白样本恢复实验开始 zoom=${(await canvasState(page))?.zoom}`);
  const before = await canvasState(page);
  // 手段1：点自动排版
  let m1 = null;
  try {
    const btn = page.locator('[data-testid="topo-auto-layout"]');
    const disabled = await btn.getAttribute('disabled');
    await btn.click({ timeout: 3000 });
    await page.waitForTimeout(3000);
    const st1 = await canvasState(page);
    m1 = { clicked: true, disabledAttr: disabled, nodesAfter: st1?.nodes, zoomAfter: st1?.zoom };
    log(`[R${b.i}] 手段1 自动排版 → nodes=${st1?.nodes} zoom=${st1?.zoom}`);
  } catch (e) { m1 = { clicked: false, err: String(e).slice(0, 120) }; log(`[R${b.i}] 手段1 失败 ${e}`); }
  // 手段2：手动 + （若手段1已恢复则跳过）
  let m2 = null;
  if (!(m1.nodesAfter > 0)) {
    try {
      await page.locator('[data-testid="topo-zoom-in"]').click({ timeout: 3000 });
      await page.waitForTimeout(1500);
      const st2 = await canvasState(page);
      m2 = { nodesAfter: st2?.nodes, zoomAfter: st2?.zoom };
      log(`[R${b.i}] 手段2 zoom+ → nodes=${st2?.nodes} zoom=${st2?.zoom}`);
    } catch (e) { m2 = { err: String(e).slice(0, 120) }; log(`[R${b.i}] 手段2 失败 ${e}`); }
  }
  // 手段3：reload
  let m3 = null;
  if (!((m1.nodesAfter > 0) || (m2 && m2.nodesAfter > 0))) {
    const t0 = Date.now();
    await page.reload({ waitUntil: 'domcontentloaded' }).catch(() => {});
    let ok = false;
    while (Date.now() - t0 < 8000) {
      const st = await canvasState(page);
      if (st && st.nodes > 0 && !st.skeleton) { ok = true; break; }
      await page.waitForTimeout(250);
    }
    const st3 = await canvasState(page);
    m3 = { recovered: ok, nodesAfter: st3?.nodes, zoomAfter: st3?.zoom, ms: Date.now() - t0 };
    log(`[R${b.i}] 手段3 reload → 恢复=${ok} nodes=${st3?.nodes} zoom=${st3?.zoom} (${m3.ms}ms)`);
    await page.screenshot({ path: `${OUT}/recover-${String(b.i).padStart(2, '0')}.png` });
  }
  recover.push({ i: b.i, before, autoLayout: m1, zoomIn: m2, reload: m3 });
  await page.close();
}

fs.writeFileSync(OUT + '/expA-rows.json', JSON.stringify({ rows, recover, loginCount }, null, 2));
const okN = rows.filter((r) => r.verdict === 'OK').length;
const blankN = rows.filter((r) => r.verdict === 'BLANK').length;
log(`[SUMMARY] OK=${okN}/${N} BLANK=${blankN}/${N} others=${N - okN - blankN} login=${loginCount}`);
log('[SUMMARY] rows=' + JSON.stringify(rows.map((r) => `${r.i}:${r.verdict}${r.tFirstNode ? '@' + r.tFirstNode + 'ms' : ''}${r.zoom ? 'z' + r.zoom : ''}`)));
await browser.close();
process.exit(0);
