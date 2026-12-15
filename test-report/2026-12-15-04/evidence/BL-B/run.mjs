// BL-B 路由拓扑工作台 独立截图脚本（只测不改产品代码）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress/BL-B';
const fsx = fs;
if (!fsx.existsSync(OUT)) fsx.mkdirSync(OUT, { recursive: true });
const logf = fsx.createWriteStream(OUT + '/run.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const summary = {};
const shot = async (page, name) => { await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: false }); log(`[shot] ${name}`); };

function watch(page, tag, store) {
  page.on('console', (m) => { if (m.type() === 'error') store.console.push(`${tag}: ${m.text().slice(0, 300)}`); });
  page.on('pageerror', (e) => store.pageErrors.push(`${tag}: ${String(e).slice(0, 300)}`));
  page.on('response', (r) => { if (r.status() >= 400) store.http4xx.push(`${tag}: ${r.status()} ${r.request().method()} ${r.url().slice(0, 140)}`); });
  page.on('requestfailed', (r) => { if (!/favicon|ERR_ABORTED/.test(r.failure()?.errorText || '')) store.netFail.push(`${tag}: ${r.request().method()} ${r.url().slice(0, 140)} ${r.failure()?.errorText}`); });
}
const newStore = () => ({ console: [], pageErrors: [], http4xx: [], netFail: [] });
const dumpStore = (store, tag) => {
  for (const k of ['console', 'pageErrors', 'http4xx', 'netFail']) {
    if (store[k].length) { log(`[${tag}] ${k}:`); store[k].forEach((l) => log('  ' + l)); }
  }
};

const nodeInfos = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.topo-node')).map((el) => ({
    tid: el.getAttribute('data-testid') || '',
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60),
    style: el.getAttribute('style') || ''
  })));
const zoomText = (page) => page.evaluate(() => document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null);
const canvasState = (page) => page.evaluate(() => ({
  canvas: !!document.querySelector('[data-testid="rt-canvas"]'),
  stage: !!document.querySelector('.topo-stage'),
  nodes: document.querySelectorAll('.topo-node').length,
  edges: document.querySelectorAll('.topo-edge').length,
  skeleton: !!document.querySelector('[data-testid="rt-skeleton"]'),
  error: !!document.querySelector('[data-testid="rt-error"]'),
  empty: !!document.querySelector('[data-testid="rt-empty"]')
}));
const parsePos = (style) => {
  const l = /(?:^|;)\s*left:\s*(-?[\d.]+)px/.exec(style || '');
  const t = /(?:^|;)\s*top:\s*(-?[\d.]+)px/.exec(style || '');
  return l && t ? { x: parseFloat(l[1]), y: parseFloat(t[1]) } : null;
};
const waitCanvas = async (page, timeoutMs = 20000) => {
  const t0 = Date.now();
  while (Date.now() - t0 < timeoutMs) {
    const st = await canvasState(page).catch(() => null);
    if (st && st.nodes > 0 && !st.skeleton) return { ok: true, st, ms: Date.now() - t0 };
    if (st && (st.error || st.empty)) return { ok: false, st, ms: Date.now() - t0 };
    await page.waitForTimeout(250);
  }
  return { ok: false, st: await canvasState(page).catch(() => null), ms: timeoutMs };
};
async function reloginIfNeeded(page) {
  if (!page.url().includes('/login')) return false;
  log('[auth] 被踢回登录页（已知 boot 竞态），重登一次');
  await page.fill('input[type="text"], input:not([type="password"])', 'admin').catch(() => {});
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/v2/, { timeout: 20000 }).catch(() => {});
  return true;
}

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const store = newStore();
let page = await ctx.newPage();
watch(page, 'main', store);
let loginCount = 0;

// ── 登录（一次，storageState 全程复用同一 context）──
page.setDefaultTimeout(20000);
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (await reloginIfNeeded(page)) loginCount++;
if (!page.url().includes('/v2')) {
  await page.goto('http://localhost:9302/login?redirect=/v2/routes/topology');
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  loginCount++;
  await page.waitForURL(/v2/, { timeout: 20000 });
}
log(`[login] done count=${loginCount} url=${page.url()}`);
summary.loginCount = loginCount;

// ══ 1. 冷加载 ×6 ══
summary.coldLoads = [];
let gotOk = null, gotBlank = null;
for (let i = 1; i <= 6; i++) {
  const p = await ctx.newPage();
  watch(p, `cold-${i}`, store);
  const t0 = Date.now();
  await p.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'domcontentloaded' });
  if (await reloginIfNeeded(p)) loginCount++;
  const r = await waitCanvas(p, 20000);
  const zoom = await zoomText(p);
  const st = r.st || (await canvasState(p));
  const rec = { i, ok: r.ok && st.nodes > 0, nodes: st.nodes, edges: st.edges, zoom, ms: Date.now() - t0, error: st.error, empty: st.empty, url: p.url().slice(0, 80) };
  // 空白时恢复实验：点 fit 缩放
  if (!rec.ok && st.canvas && st.nodes === 0) {
    const fit = p.locator('[data-testid="topo-zoom-fit"]');
    if (await fit.count()) {
      await fit.click().catch((e) => log(`[cold-${i}] fit click fail ${e}`));
      await p.waitForTimeout(6000);
      const st2 = await canvasState(p);
      rec.recoveredByFit = st2.nodes > 0; rec.zoomAfterFit = await zoomText(p); rec.nodesAfterFit = st2.nodes;
    }
  }
  summary.coldLoads.push(rec);
  log(`[cold-${i}] ${JSON.stringify(rec)}`);
  if (rec.ok) { gotOk = { p, rec }; await shot(p, `cl-${i}-ok`); }
  else { gotBlank = gotBlank || { p, rec }; await shot(p, `cl-${i}-blank`); }
  if (i < 6) await p.close();
}
// 留下最后一个页面继续用（若最后一个被关了重开一个）
// 最后一次循环未 close（i=6），page 变量仍指向旧页 — 切到冷加载留下的工作页
await page.close().catch(() => {});
page = gotOk ? gotOk.p : (gotBlank ? gotBlank.p : page);
if (!gotOk) { log('[FATAL] 六次冷加载全部无节点，中止后续交互步骤'); dumpStore(store, 'final'); fsx.writeFileSync(OUT + '/summary.json', JSON.stringify(summary, null, 2)); await browser.close(); process.exit(2); }
log(`[cold] 好页保留 zoom=${gotOk.rec.zoom}`);
await shot(page, '01-canvas-ok');
if (gotBlank) await shot(gotBlank.p, '02-canvas-blank');
const clOk = summary.coldLoads.filter((c) => c.ok).length;
log(`[cold] 汇总 ${clOk}/6 渲染成功`);
summary.coldOkRatio = `${clOk}/6`;

const findNode = async (sub) => (await nodeInfos(page)).find((n) => n.text.toLowerCase().includes(sub.toLowerCase()));
const clickNode = async (sub) => {
  const n = await findNode(sub);
  if (!n) throw new Error(`node not found: ${sub}`);
  const el = page.locator(`[data-testid="${n.tid}"]`);
  const b = await el.boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  return n;
};

// ══ 2. 谁会接这个 URL ══
try {
  await page.fill('[data-testid="rt-who-input"]', '/api/user/list');
  await page.keyboard.press('Enter');
  await page.waitForSelector('[data-testid="rt-who-result"], [data-testid="rt-who-error"]', { timeout: 15000 });
  const name = await page.locator('[data-testid="rt-who-name"]').textContent().catch(() => null);
  const none = await page.locator('[data-testid="rt-who-none"]').count();
  const via = await page.locator('[data-testid="rt-who-via"]').textContent().catch(() => null);
  const err = await page.locator('[data-testid="rt-who-error"]').count();
  await page.waitForTimeout(600);
  const infos = await nodeInfos(page);
  const hl = infos.filter((n) => /pulse|is-selected|is-focus/.test(n.style) ).map((n) => n.tid);
  const pulse = await page.evaluate(() => { const e = document.querySelector('.topo-focus-pulse'); return e ? e.getAttribute('data-testid') : null; });
  summary.who = { name: (name || '').trim(), via: (via || '').trim(), none: none > 0, err: err > 0, pulse };
  log(`[who] ${JSON.stringify(summary.who)}`);
  await shot(page, '03-url-match');
} catch (e) { summary.who = { fatal: String(e).slice(0, 200) }; log('[who] FAIL ' + e); await shot(page, '03-url-match-FAIL'); }

// ══ 3. palette 新建服务节点 ══
let svcTid = null, svcId = null;
try {
  await page.click('[data-testid="rt-create-service"]');
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 10000 });
  await page.fill('[data-testid="rcd-upstream"]', 'http://localhost:8899').catch(() => log('[create-svc] 无 upstream 输入框'));
  await page.fill('[data-testid="rcd-name"]', 'e2e_blb_svc').catch(() => {});
  await page.fill('[data-testid="rcd-path"]', '/e2e/blb/svc/**').catch(() => {});
  await page.screenshot({ path: OUT + '/04-create-service-dialog.png' });
  await page.click('[data-testid="rcd-submit"]');
  await page.waitForSelector('[data-testid="rt-error"], [data-testid="rcd-create-error"]', { timeout: 400 }).catch(() => {});
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb_svc')), null, { timeout: 20000 });
  const n = await findNode('e2e_blb_svc');
  svcTid = n.tid; svcId = n.tid.split('-').pop();
  summary.createSvc = { ok: true, tid: svcTid };
  log(`[create-svc] ok tid=${svcTid}`);
  await shot(page, '04-create-service');
} catch (e) {
  summary.createSvc = { ok: false, err: String(e).slice(0, 300) };
  log('[create-svc] FAIL ' + e);
  await page.screenshot({ path: OUT + '/04-create-service-FAIL.png', fullPage: true });
}

// ══ 4. 端口拖出一步连线 ══
try {
  const src = await findNode('/api/user');
  if (!src) throw new Error('找不到 /api/user 路径节点');
  const srcKey = src.tid.replace('topo-node-', '');
  const port = page.locator(`[data-testid="topo-port-out-${srcKey}"]`);
  const pb = await port.boundingBox();
  const tb = await page.locator(`[data-testid="${svcTid}"]`).boundingBox();
  log(`[connect] port=(${pb.x + pb.width / 2},${pb.y + pb.height / 2}) target=(${tb.x + tb.width / 2},${tb.y + tb.height / 2})`);
  await page.mouse.move(pb.x + pb.width / 2, pb.y + pb.height / 2);
  await page.mouse.down();
  for (let s = 1; s <= 12; s++) {
    await page.mouse.move(pb.x + pb.width / 2 + ((tb.x + tb.width / 2) - (pb.x + pb.width / 2)) * s / 12, pb.y + pb.height / 2 + ((tb.y + tb.height / 2) - (pb.y + pb.height / 2)) * s / 12);
    await page.evaluate(() => {});
    await page.waitForTimeout(45);
  }
  await page.mouse.up();
  await page.waitForFunction((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).some((el) => (el.getAttribute('data-testid') || '').endsWith('-' + id)), svcId, { timeout: 20000 });
  const edges = await page.evaluate((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).map((el) => el.getAttribute('data-testid')).filter((t) => t && t.endsWith('-' + id)), svcId);
  summary.connect = { ok: true, edges };
  log(`[connect] ok edges=${JSON.stringify(edges)}`);
  await shot(page, '05-connect');
} catch (e) {
  summary.connect = { ok: false, err: String(e).slice(0, 300) };
  log('[connect] FAIL ' + e);
  await page.screenshot({ path: OUT + '/05-connect-FAIL.png', fullPage: true });
}

// ══ 5. 拖动节点 + 刷新保持 ══
let posBefore = null, posAfter = null, posPersist = null;
try {
  if (!svcTid) throw new Error('无服务节点可拖');
  const el = page.locator(`[data-testid="${svcTid}"]`);
  let b = await el.boundingBox();
  posBefore = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const gx = b.x + b.width / 2, gy = b.y + 10;
  await page.mouse.move(gx, gy);
  await page.mouse.down();
  for (let s = 1; s <= 12; s++) {
    await page.mouse.move(gx + 70 * s / 12, gy + 46 * s / 12);
    await page.evaluate(() => {});
    await page.waitForTimeout(45);
  }
  await page.screenshot({ path: OUT + '/06-drag-mid.png', clip: { x: 0, y: 100, width: 1250, height: 700 } });
  await page.mouse.up();
  await page.waitForTimeout(1800);
  posAfter = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const moved = posBefore && posAfter && Math.abs(posBefore.x - posAfter.x) + Math.abs(posBefore.y - posAfter.y) > 10;
  summary.drag = { posBefore, posAfter, moved };
  log(`[drag] ${JSON.stringify(summary.drag)}`);
  await page.mouse.move(5, 5);
  await page.waitForTimeout(300);
  await shot(page, '06-drag');
  await page.reload({ waitUntil: 'domcontentloaded' });
  if (await reloginIfNeeded(page)) loginCount++;
  await waitCanvas(page, 25000);
  await page.waitForTimeout(800);
  posPersist = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  summary.dragPersist = { posPersist, same: posAfter && posPersist && Math.abs(posAfter.x - posPersist.x) < 2 && Math.abs(posAfter.y - posPersist.y) < 2 };
  log(`[drag-persist] ${JSON.stringify(summary.dragPersist)}`);
  await shot(page, '07-drag-persist');
} catch (e) { summary.drag = summary.drag || { ok: false, err: String(e).slice(0, 300) }; log('[drag] FAIL ' + e); await shot(page, '06-drag-FAIL'); }

// ══ 6. inspector 三段 ══
try {
  if (!svcTid) throw new Error('无服务节点可点');
  await clickNode('e2e_blb_svc');
  await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 10000 });
  await page.click('[data-testid="rt-tab-overview"]').catch(() => {});
  await page.waitForTimeout(700);
  const ovBody = await page.evaluate(() => document.querySelector('[data-testid="rt-sections"]')?.textContent?.slice(0, 300) || '');
  summary.inspOverview = { text: ovBody.replace(/\s+/g, ' ') };
  log(`[insp-overview] ${summary.inspOverview.text}`);
  await shot(page, '08-inspector-overview');
  await page.click('[data-testid="rt-tab-plugins"]').catch((e) => log('[insp-plugins] click fail ' + e));
  await page.waitForTimeout(900);
  await shot(page, '09-inspector-plugins');
  await page.click('[data-testid="rt-tab-filters"]').catch((e) => log('[insp-filters] click fail ' + e));
  await page.waitForTimeout(900);
  await shot(page, '10-inspector-filters');
  const secState = await page.evaluate(() => Array.from(document.querySelectorAll('.rt-sec')).map((s) => ({ head: s.querySelector('.rt-sec-title')?.textContent, open: s.classList.contains('is-open') })));
  summary.inspector = secState;
  log(`[inspector] ${JSON.stringify(secState)}`);
} catch (e) { summary.inspector = { ok: false, err: String(e).slice(0, 300) }; log('[inspector] FAIL ' + e); await shot(page, '08-inspector-FAIL'); }

// ══ 7. 导出 JSON ══
try {
  const [download] = await Promise.all([
    page.waitForEvent('download', { timeout: 20000 }),
    page.click('[data-testid="rt-export-json"]')
  ]);
  const path = OUT + '/export-pkg.json';
  await download.saveAs(path);
  const raw = fsx.readFileSync(path, 'utf8');
  fsx.writeFileSync(OUT + '/11-export-head.txt', raw.slice(0, 900));
  summary.export = { ok: true, bytes: raw.length, file: download.suggestedFilename(), head: raw.slice(0, 160) };
  log(`[export] ok file=${download.suggestedFilename()} bytes=${raw.length}`);
  await shot(page, '11-export-json');
} catch (e) { summary.export = { ok: false, err: String(e).slice(0, 300) }; log('[export] FAIL ' + e); await shot(page, '11-export-FAIL'); }

// ══ 8. 导入 JSON（改名 e2e_blb_ 前缀）══
try {
  if (!fsx.existsSync(OUT + '/export-pkg.json')) throw new Error('无导出包可导入');
  const pkg = JSON.parse(fsx.readFileSync(OUT + '/export-pkg.json', 'utf8'));
  const arrKey = ['routes', 'items', 'data', 'list'].find((k) => Array.isArray(pkg[k])) || null;
  const arr = arrKey ? pkg[arrKey] : (Array.isArray(pkg) ? pkg : null);
  if (!arr) throw new Error('导出包内找不到路由数组, top keys=' + Object.keys(pkg).join(','));
  const sample = arr[0] ? Object.keys(arr[0]).join(',') : '';
  log(`[import] 包数组=${arrKey} 条数=${arr.length} 字段=${sample}`);
  for (const r of arr) {
    if (r.route_name) r.route_name = ('e2e_blb_' + String(r.route_name)).slice(0, 60);
    if (r.path) r.path = String(r.path).replace(/^\/+/, '/e2e-blb/');
    if (r.upstream_url) r.upstream_url = 'http://localhost:8899';
  }
  fsx.writeFileSync(OUT + '/import-pkg.json', JSON.stringify(pkg, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-pkg.json');
  await page.waitForTimeout(800);
  await page.screenshot({ path: OUT + '/12-import-dialog.png' });
  await page.click('[data-testid="rid-submit"]');
  await page.waitForTimeout(2500);
  const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
  const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
  summary.import = { ok: dlgGone && !errTxt, error: (errTxt || '').trim().slice(0, 200), dialogClosed: dlgGone };
  log(`[import] ${JSON.stringify(summary.import)}`);
  await shot(page, '12-import-json');
} catch (e) { summary.import = { ok: false, err: String(e).slice(0, 300) }; log('[import] FAIL ' + e); await shot(page, '12-import-FAIL'); }

// ══ 9. 自动排版 + 撤销 ══
try {
  const auto = page.locator('[data-testid="topo-auto-layout"]');
  const enabled = await auto.isEnabled().catch(() => false);
  log(`[auto] 按钮 enabled=${enabled}`);
  if (!enabled) { summary.autoLayout = { ok: false, reason: '按钮置灰（无手动位置）' }; }
  else {
    const posPre = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
    await auto.click();
    await page.waitForSelector('[data-testid="rt-layout-undo"]', { timeout: 15000 });
    await page.waitForTimeout(1200);
    const posAuto = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
    await shot(page, '13-auto-layout');
    summary.autoLayout = { ok: true, undoBarVisible: true, posPre, posAuto, moved: posPre && posAuto && (Math.abs(posPre.x - posAuto.x) + Math.abs(posPre.y - posAuto.y) > 2) };
    log(`[auto] ${JSON.stringify(summary.autoLayout)}`);
    await page.click('[data-testid="rt-layout-undo-btn"]');
    await page.waitForTimeout(1500);
    const posUndo = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
    const undoGone = (await page.locator('[data-testid="rt-layout-undo"]').count()) === 0;
    summary.autoUndo = { posUndo, restored: posUndo && posPre && Math.abs(posUndo.x - posPre.x) < 2 && Math.abs(posUndo.y - posPre.y) < 2, undoGone };
    log(`[auto-undo] ${JSON.stringify(summary.autoUndo)}`);
    await shot(page, '14-undo');
  }
} catch (e) { summary.autoLayout = summary.autoLayout || { ok: false, err: String(e).slice(0, 300) }; log('[auto] FAIL ' + e); await shot(page, '13-auto-layout-FAIL'); }

// ══ 10. 缩放控件 ══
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
  await page.waitForTimeout(900);
  const z3 = await zoomText(page);
  summary.zoom = { initial: z0, afterOut2: z1, afterIn1: z2, afterFit: z3 };
  log(`[zoom] ${JSON.stringify(summary.zoom)}`);
  await page.mouse.move(5, 5);
  await shot(page, '15-zoom');
} catch (e) { summary.zoom = { ok: false, err: String(e).slice(0, 300) }; log('[zoom] FAIL ' + e); }

dumpStore(store, 'final');
summary.loginCount = loginCount;
fsx.writeFileSync(OUT + '/summary.json', JSON.stringify(summary, null, 2));
log('[done] summary 已写 summary.json');
logf.end();
await browser.close();

