// 流程 C：BL-B 全流程回归 15 步（54c93e0，自建节点 e2e_blb2_ 前缀）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
const logf = fs.createWriteStream(OUT + '/flowC.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const summary = { steps: {} };
const store = { console: [], pageErrors: [], http4xx: [], netFail: [] };
const watch = (page, tag) => {
  page.on('console', (m) => { if (m.type() === 'error') store.console.push(`${tag}: ${m.text().slice(0, 200)}`); });
  page.on('pageerror', (e) => store.pageErrors.push(`${tag}: ${String(e).slice(0, 200)}`));
  page.on('response', (r) => { if (r.status() >= 400) store.http4xx.push(`${tag}: ${r.status()} ${r.request().method()} ${r.url().slice(0, 140)}`); });
  page.on('requestfailed', (r) => { const t = r.failure()?.errorText || ''; if (!/favicon|ERR_ABORTED/.test(t)) store.netFail.push(`${tag}: ${r.request().method()} ${r.url().slice(0, 140)} ${t}`); });
};
const shot = async (page, name) => { await page.screenshot({ path: `${OUT}/${name}.png` }); log(`[shot] ${name}`); };

const nodeInfos = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.topo-node')).map((el) => ({
    tid: el.getAttribute('data-testid') || '',
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60),
    style: el.getAttribute('style') || ''
  })));
const zoomText = (page) => page.evaluate(() => document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null);
const parsePos = (style) => {
  const l = /(?:^|;)\s*left:\s*(-?[\d.]+)px/.exec(style || '');
  const t = /(?:^|;)\s*top:\s*(-?[\d.]+)px/.exec(style || '');
  return l && t ? { x: parseFloat(l[1]), y: parseFloat(t[1]) } : null;
};
const waitCanvas = async (page, timeoutMs = 25000) => {
  const t0 = Date.now();
  while (Date.now() - t0 < timeoutMs) {
    const st = await page.evaluate(() => ({ n: document.querySelectorAll('.topo-node').length, sk: !!document.querySelector('[data-testid="rt-skeleton"]') })).catch(() => null);
    if (st && st.n > 0 && !st.sk) return true;
    await page.waitForTimeout(250);
  }
  return false;
};
const reloginIfNeeded = async (page) => {
  if (!page.url().includes('/login')) return false;
  log('[auth] 被踢回登录页，重登一次');
  await page.fill('input[type="text"], input:not([type="password"])', 'admin').catch(() => {});
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/v2/, { timeout: 25000 }).catch(() => {});
  return true;
};
const findNode = async (page, sub) => (await nodeInfos(page)).find((n) => n.text.toLowerCase().includes(sub.toLowerCase()));
const clickNode = async (page, sub) => {
  const n = await findNode(page, sub);
  if (!n) throw new Error('node not found: ' + sub);
  const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  return n;
};

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 }, acceptDownloads: true });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
watch(page, 'main');
let loginCount = 0;

// ── 登录 ──
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (await reloginIfNeeded(page)) loginCount++;
if (page.url().includes('/login')) {
  await page.goto('http://localhost:9302/login?redirect=/v2/routes/topology');
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  loginCount++;
  await page.waitForURL(/v2/, { timeout: 25000 });
}
log(`[login] count=${loginCount} url=${page.url()}`);
summary.loginCount = loginCount;

// ══ 01 画布稳定态全貌 ══
try {
  const ok = await waitCanvas(page);
  if (!ok) throw new Error('25s 内画布未渲染节点');
  await page.waitForTimeout(1200);
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length);
  const e = await page.evaluate(() => document.querySelectorAll('.topo-edge').length);
  summary.steps['01-canvas'] = { ok: true, nodes: n, edges: e, zoom: await zoomText(page) };
  log(`[01] canvas ok nodes=${n} edges=${e} zoom=${summary.steps['01-canvas'].zoom}`);
  await shot(page, '01-canvas-ok');
} catch (e) { summary.steps['01-canvas'] = { ok: false, err: String(e).slice(0, 200) }; log('[01] FAIL ' + e); await shot(page, '01-canvas-FAIL'); }

// ══ 02 URL 匹配器 ══
try {
  await page.fill('[data-testid="rt-who-input"]', '/api/user/list');
  await page.keyboard.press('Enter');
  await page.waitForSelector('[data-testid="rt-who-name"], [data-testid="rt-who-error"]', { timeout: 15000 });
  const name = (await page.locator('[data-testid="rt-who-name"]').textContent().catch(() => '') || '').trim();
  const pulse = await page.evaluate(() => document.querySelector('.topo-focus-pulse')?.getAttribute('data-testid') || null);
  await page.waitForTimeout(600);
  summary.steps['02-url-match'] = { ok: !!name, name, pulse };
  log(`[02] name=${name} pulse=${pulse}`);
  await shot(page, '02-url-match');
} catch (e) { summary.steps['02-url-match'] = { ok: false, err: String(e).slice(0, 200) }; log('[02] FAIL ' + e); await shot(page, '02-url-match-FAIL'); }

// ══ 03 palette 新建服务 e2e_blb2_svc ══
let svcTid = null, svcId = null;
try {
  await page.click('[data-testid="rt-create-service"]');
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 10000 });
  await page.fill('[data-testid="rcd-upstream"]', 'http://localhost:8899').catch(() => {});
  await page.fill('[data-testid="rcd-name"]', 'e2e_blb2_svc').catch(() => {});
  await page.fill('[data-testid="rcd-path"]', '/e2e/blb2/svc/**').catch(() => {});
  await page.screenshot({ path: OUT + '/03-create-service-dialog.png' });
  await page.click('[data-testid="rcd-submit"]');
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb2_svc')), null, { timeout: 20000 });
  const n = await findNode(page, 'e2e_blb2_svc');
  svcTid = n.tid; svcId = n.tid.replace('topo-node-backend-', '');
  summary.steps['03-create-service'] = { ok: true, tid: svcTid };
  log(`[03] ok tid=${svcTid}`);
  await shot(page, '03-create-service');
} catch (e) { summary.steps['03-create-service'] = { ok: false, err: String(e).slice(0, 300) }; log('[03] FAIL ' + e); await page.screenshot({ path: OUT + '/03-create-service-FAIL.png', fullPage: true }); }

// ══ 04 端口连线 ══
try {
  const src = await findNode(page, '/api/user');
  if (!src) throw new Error('找不到 /api/user 节点');
  const srcKey = src.tid.replace('topo-node-', '');
  const pb = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox();
  const tb = await page.locator(`[data-testid="${svcTid}"]`).boundingBox();
  const px = pb.x + pb.width / 2, py = pb.y + pb.height / 2;
  const tx = tb.x + tb.width / 2, ty = tb.y + tb.height / 2;
  await page.mouse.move(px, py);
  await page.mouse.down();
  for (let s = 1; s <= 12; s++) {
    await page.mouse.move(px + (tx - px) * s / 12, py + (ty - py) * s / 12);
    await page.evaluate(() => {});
    await page.waitForTimeout(45);
  }
  await page.mouse.up();
  await page.waitForFunction((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).some((el) => (el.getAttribute('data-testid') || '').endsWith('-' + id)), svcId, { timeout: 20000 });
  const edges = await page.evaluate((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).map((el) => el.getAttribute('data-testid')).filter((t) => t && t.endsWith('-' + id)), svcId);
  summary.steps['04-connect'] = { ok: true, edges };
  log(`[04] ok edges=${JSON.stringify(edges)}`);
  await shot(page, '04-connect');
} catch (e) { summary.steps['04-connect'] = { ok: false, err: String(e).slice(0, 300) }; log('[04] FAIL ' + e); await page.screenshot({ path: OUT + '/04-connect-FAIL.png', fullPage: true }); }

// ══ 05+06 拖动 + 持久化 ══
try {
  if (!svcTid) throw new Error('无服务节点可拖');
  const el = page.locator(`[data-testid="${svcTid}"]`);
  const b = await el.boundingBox();
  const posBefore = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const gx = b.x + b.width / 2, gy = b.y + 10;
  await page.mouse.move(gx, gy);
  await page.mouse.down();
  for (let s = 1; s <= 10; s++) {
    await page.mouse.move(gx + 72 * s / 10, gy + 47 * s / 10);
    await page.evaluate(() => {});
    await page.waitForTimeout(50);
  }
  await page.screenshot({ path: OUT + '/05-drag-mid.png', clip: { x: 0, y: 100, width: 1300, height: 700 } });
  await page.mouse.up();
  await page.waitForTimeout(1800);
  const posAfter = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const moved = posBefore && posAfter && Math.abs(posBefore.x - posAfter.x) + Math.abs(posBefore.y - posAfter.y) > 10;
  await page.mouse.move(5, 5);
  await page.waitForTimeout(300);
  await shot(page, '06-drag');
  await page.reload({ waitUntil: 'domcontentloaded' });
  if (await reloginIfNeeded(page)) loginCount++;
  await waitCanvas(page);
  await page.waitForTimeout(900);
  const posPersist = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  summary.steps['05-06-drag-persist'] = { ok: moved && posPersist && Math.abs(posAfter.x - posPersist.x) < 2 && Math.abs(posAfter.y - posPersist.y) < 2, posBefore, posAfter, posPersist };
  log(`[05+06] ${JSON.stringify(summary.steps['05-06-drag-persist'])}`);
  await shot(page, '07-drag-persist');
} catch (e) { summary.steps['05-06-drag-persist'] = { ok: false, err: String(e).slice(0, 300) }; log('[05+06] FAIL ' + e); await shot(page, '06-drag-FAIL'); }

// ══ 07-09 inspector 三段 ══
try {
  if (!svcTid) throw new Error('无服务节点可点');
  await clickNode(page, 'e2e_blb2_svc');
  await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 10000 });
  await page.click('[data-testid="rt-tab-overview"]').catch(() => {});
  await page.waitForTimeout(800);
  const ov = await page.evaluate(() => document.querySelector('[data-testid="rt-sections"]')?.textContent?.replace(/\s+/g, ' ').slice(0, 220) || '');
  summary.steps['07-inspector-overview'] = { ok: ov.length > 0, text: ov };
  log(`[07] ${ov}`);
  await shot(page, '08-inspector-overview');
  await page.click('[data-testid="rt-tab-plugins"]').catch(() => {});
  await page.waitForTimeout(900);
  await shot(page, '09-inspector-plugins');
  await page.click('[data-testid="rt-tab-filters"]').catch(() => {});
  await page.waitForTimeout(900);
  await shot(page, '10-inspector-filters');
  const secState = await page.evaluate(() => Array.from(document.querySelectorAll('.rt-sec')).map((s) => ({ head: s.querySelector('.rt-sec-title')?.textContent?.trim(), open: s.classList.contains('is-open') })));
  summary.steps['08-09-inspector-tabs'] = secState;
  log(`[08-09] ${JSON.stringify(secState)}`);
} catch (e) { summary.steps['07-inspector-overview'] = { ok: false, err: String(e).slice(0, 300) }; log('[07-09] FAIL ' + e); await shot(page, '08-inspector-FAIL'); }

// ══ 10 导出 JSON ══
try {
  const [download] = await Promise.all([
    page.waitForEvent('download', { timeout: 20000 }),
    page.click('[data-testid="rt-export-json"]')
  ]);
  await download.saveAs(OUT + '/flowc-export-pkg.json');
  const raw = fs.readFileSync(OUT + '/flowc-export-pkg.json', 'utf8');
  fs.writeFileSync(OUT + '/11-export-head.txt', raw.slice(0, 900));
  summary.steps['10-export'] = { ok: true, bytes: raw.length, file: download.suggestedFilename() };
  log(`[10] ok file=${download.suggestedFilename()} bytes=${raw.length}`);
  await shot(page, '11-export-json');
} catch (e) { summary.steps['10-export'] = { ok: false, err: String(e).slice(0, 300) }; log('[10] FAIL ' + e); await shot(page, '11-export-FAIL'); }

// ══ 11 导入合法包（单条 e2e_blb2_imp，合法名）══
try {
  const legal = {
    version: '1.0', exported_at: new Date().toISOString(),
    routes: [{
      route_name: 'e2e_blb2_imp', path: '/e2e/blb2/imp/**', upstream_url: 'http://localhost:8899',
      route_type: 'BACKEND', status: 'DRAFT', remark: 'flowc legal import', conditions: []
    }],
    environment: 'development'
  };
  fs.writeFileSync(OUT + '/import-legal-pkg.json', JSON.stringify(legal, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-legal-pkg.json');
  await page.waitForTimeout(600);
  await page.screenshot({ path: OUT + '/11-import-dialog.png' });
  await page.click('[data-testid="rid-submit"]');
  await page.waitForSelector('[data-testid="rid-error"]', { timeout: 3000 }).catch(() => {});
  const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
  await page.waitForTimeout(1500);
  const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb2_imp')), null, { timeout: 15000 }).catch(() => {});
  const appeared = await findNode(page, 'e2e_blb2_imp');
  summary.steps['11-import'] = { ok: !!appeared, dialogClosed: dlgGone, error: (errTxt || '').trim().slice(0, 150), nodeTid: appeared?.tid || null };
  log(`[11] ${JSON.stringify(summary.steps['11-import'])}`);
  await shot(page, '12-import-ok');
} catch (e) { summary.steps['11-import'] = { ok: false, err: String(e).slice(0, 300) }; log('[11] FAIL ' + e); await shot(page, '12-import-FAIL'); }

// ══ 12 自动排版 + 13 撤销 ══
try {
  const auto = page.locator('[data-testid="topo-auto-layout"]');
  const enabled = await auto.isEnabled().catch(() => false);
  const posPre = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await auto.click();
  await page.waitForSelector('[data-testid="rt-layout-undo"]', { timeout: 15000 });
  await page.waitForTimeout(1200);
  const posAuto = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await shot(page, '13-auto-layout');
  summary.steps['12-auto-layout'] = { ok: true, undoBar: true, posPre, posAuto, moved: posPre && posAuto && Math.abs(posPre.x - posAuto.x) + Math.abs(posPre.y - posAuto.y) > 2 };
  log(`[12] ${JSON.stringify(summary.steps['12-auto-layout'])}`);
  await page.click('[data-testid="rt-layout-undo-btn"]');
  await page.waitForTimeout(1600);
  const posUndo = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  const undoGone = (await page.locator('[data-testid="rt-layout-undo"]').count()) === 0;
  summary.steps['13-undo'] = { ok: posUndo && posPre && Math.abs(posUndo.x - posPre.x) < 2 && Math.abs(posUndo.y - posPre.y) < 2, posUndo, undoGone };
  log(`[13] ${JSON.stringify(summary.steps['13-undo'])}`);
  await shot(page, '14-undo');
} catch (e) { summary.steps['12-auto-layout'] = summary.steps['12-auto-layout'] || { ok: false, err: String(e).slice(0, 300) }; log('[12/13] FAIL ' + e); await shot(page, '13-auto-layout-FAIL'); }

// ══ 14 缩放控件 ══
try {
  const z0 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-out"]');
  await page.waitForTimeout(400);
  await page.click('[data-testid="topo-zoom-out"]');
  await page.waitForTimeout(400);
  const z1 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-in"]');
  await page.waitForTimeout(400);
  const z2 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-fit"]');
  await page.waitForTimeout(1000);
  const z3 = await zoomText(page);
  summary.steps['14-zoom'] = { ok: true, initial: z0, afterOut2: z1, afterIn1: z2, afterFit: z3 };
  log(`[14] ${JSON.stringify(summary.steps['14-zoom'])}`);
  await page.mouse.move(5, 5);
  await shot(page, '15-zoom');
} catch (e) { summary.steps['14-zoom'] = { ok: false, err: String(e).slice(0, 250) }; log('[14] FAIL ' + e); await shot(page, '15-zoom-FAIL'); }

// ══ 15 悬停断边 ══
try {
  const edgeSel = `[data-testid="topo-edge--201-${svcId}"]`;
  const edge = page.locator(edgeSel);
  const eb = await edge.boundingBox();
  if (!eb) throw new Error('找不到连线 ' + edgeSel);
  const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
  await page.mouse.move(mx, my);
  await page.waitForTimeout(500);
  const del = page.locator(`[data-testid="topo-edge-del--201-${svcId}"]`);
  const delVisible = await del.isVisible().catch(() => false);
  await page.screenshot({ path: OUT + '/15-edge-del-hover.png', clip: { x: Math.max(0, eb.x - 80), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 160), height: eb.height + 120 } });
  if (!delVisible) throw new Error('悬停边中点未出现删除 ×');
  await del.click();
  await page.waitForTimeout(2200);
  const edgeGone = (await edge.count()) === 0;
  summary.steps['15-hover-disconnect'] = { ok: edgeGone, delVisible };
  log(`[15] ${JSON.stringify(summary.steps['15-hover-disconnect'])}`);
  await page.mouse.move(5, 5);
  await shot(page, '16-edge-disconnect');
} catch (e) { summary.steps['15-hover-disconnect'] = { ok: false, err: String(e).slice(0, 300) }; log('[15] FAIL ' + e); await shot(page, '16-edge-disconnect-FAIL'); }

dump: {
  summary.consoleErrors = store.console.length;
  summary.pageErrors = store.pageErrors.length;
  summary.http4xx = store.http4xx.length;
  summary.netFail = store.netFail.length;
  summary.loginCount = loginCount;
  for (const k of ['console', 'pageErrors', 'http4xx', 'netFail']) {
    if (store[k].length) { log(`[store.${k}]`); store[k].slice(0, 15).forEach((l) => log('  ' + l)); }
  }
  fs.writeFileSync(OUT + '/flowC-summary.json', JSON.stringify(summary, null, 2));
  log('[done] flowC 完，login=' + loginCount);
}
logf.end();
await browser.close();
process.exit(0);
