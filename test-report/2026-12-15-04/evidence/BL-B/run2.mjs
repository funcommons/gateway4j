// BL-B 补跑：inspector 三段展开态 / 自动排版+撤销 / 缩放 / 悬停断边 / 合法包导入成功路径
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress/BL-B';
const logf = fs.createWriteStream(OUT + '/run2.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const shot = async (p, name) => { await p.screenshot({ path: `${OUT}/${name}.png` }); log(`[shot] ${name}`); };
const store = { console: [], pageErrors: [], http4xx: [] };
const summary2 = {};

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.on('console', (m) => { if (m.type() === 'error') store.console.push(m.text().slice(0, 250)); });
page.on('pageerror', (e) => store.pageErrors.push(String(e).slice(0, 250)));
page.on('response', (r) => { if (r.status() >= 400) store.http4xx.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 140)}`); });
page.setDefaultTimeout(20000);

await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1200);
// auth boot 竞态健壮重登：循环最多 4 次，间隔 8s（登录限流 10/分/IP）
summary2.loginAttempts = 0;
for (let i = 0; i < 4; i++) {
  if (!page.url().includes('/login')) break;
  summary2.loginAttempts++;
  log(`[auth] 第 ${summary2.loginAttempts} 次重登（boot 竞态）`);
  await page.waitForTimeout(8000);
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForTimeout(3000);
  if (page.url().includes('/login')) continue;
  await page.goto('http://localhost:9302/v2/routes/topology');
  await page.waitForTimeout(1200);
}
log(`[auth] 结束 url=${page.url().slice(0, 80)} attempts=${summary2.loginAttempts}`);
// 等节点；超时则诊断（空白定性证据）
let loadDiag = null;
try {
  await page.waitForSelector('.topo-node', { timeout: 25000 });
  log('[load] 画布有节点');
} catch (e) {
  loadDiag = await page.evaluate(() => ({
    url: location.href.slice(0, 100),
    canvas: !!document.querySelector('[data-testid="rt-canvas"]'),
    stage: !!document.querySelector('.topo-stage'),
    nodes: document.querySelectorAll('.topo-node').length,
    edges: document.querySelectorAll('.topo-edge').length,
    skeleton: !!document.querySelector('[data-testid="rt-skeleton"]'),
    error: !!document.querySelector('[data-testid="rt-error"]'),
    empty: !!document.querySelector('[data-testid="rt-empty"]'),
    zoom: document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null,
    vpTransform: document.querySelector('.topo-viewport')?.getAttribute('style')?.slice(0, 160) || null,
    bodyText: (document.body.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 200)
  })).catch((ee) => ({ evalErr: String(ee).slice(0, 120) }));
  summary2.loadDiag = loadDiag;
  log('[load] 25s 无节点，诊断: ' + JSON.stringify(loadDiag));
  await shot(page, '02-canvas-blank');
  // 恢复实验：点「适应」
  const fit = page.locator('[data-testid="topo-zoom-fit"]');
  if (await fit.count()) { await fit.click().catch(() => {}); await page.waitForTimeout(6000); }
  const after = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => -1);
  summary2.blankRecoveredByFit = after > 0;
  log(`[load] fit 后 nodes=${after}`);
  if (after > 0) { summary2.loadDiag = null; log('[load] fit 恢复，继续'); } else {
    // 恢复实验 2：刷新一次
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(6000);
    const after2 = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => -1);
    summary2.blankRecoveredByReload = after2 > 0;
    log(`[load] reload 后 nodes=${after2}`);
    if (after2 > 0) { summary2.loadDiag = null; } else { await shot(page, '02-canvas-blank-reload'); }
  }
  await page.waitForSelector('.topo-node', { timeout: 25000 });
  log('[load] 画布有节点（恢复后）');
}
const nodeInfos = (p) => p.evaluate(() => Array.from(document.querySelectorAll('.topo-node')).map((el) => ({ tid: el.getAttribute('data-testid') || '', cls: el.className || '', text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 40), style: el.getAttribute('style') || '' })));
const parsePos = (style) => { const l = /(?:^|;)\s*left:\s*(-?[\d.]+)px/.exec(style || ''); const t = /(?:^|;)\s*top:\s*(-?[\d.]+)px/.exec(style || ''); return l && t ? { x: parseFloat(l[1]), y: parseFloat(t[1]) } : null; };
const zoomText = (p) => p.evaluate(() => document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null);

// ══ A. inspector 三段展开态 ══
try {
  const svc = (await nodeInfos(page)).find((n) => n.text.includes('e2e_blb_svc'));
  if (!svc) throw new Error('e2e_blb_svc 不在画布上');
  const el = page.locator(`[data-testid="${svc.tid}"]`);
  const b = await el.boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 10000 });
  await page.waitForTimeout(800);
  const secState = await page.evaluate(() => Array.from(document.querySelectorAll('.rt-sec')).map((s) => ({ head: s.querySelector('.rt-sec-title')?.textContent, open: s.classList.contains('is-open'), expanded: s.querySelector('.rt-sec-head')?.getAttribute('aria-expanded') })));
  summary2.inspectorDefault = secState;
  log(`[inspector] 默认态 ${JSON.stringify(secState)}`);
  // 概览段细节（服务节点）
  const ov = await page.evaluate(() => { const sec = Array.from(document.querySelectorAll('.rt-sec')).find((s) => (s.querySelector('.rt-sec-title')?.textContent || '').includes('概览')); return sec ? (sec.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 260) : null; });
  summary2.inspOverviewText = ov;
  log(`[insp-ov] ${ov}`);
  // 三段逐段截图（右栏 clip，全展开）
  const side = await page.locator('[data-testid="rt-side"]').boundingBox();
  const clip = { x: side.x, y: Math.max(0, side.y - 40), width: side.width, height: Math.min(1000, side.height + 60) };
  await page.screenshot({ path: OUT + '/08-inspector-overview.png', clip });
  // 插件段：若收起则点开
  await page.evaluate(() => { const s = Array.from(document.querySelectorAll('.rt-sec')).find((x) => (x.querySelector('.rt-sec-title')?.textContent || '').includes('插件')); if (s && !s.classList.contains('is-open')) s.querySelector('.rt-sec-head').click(); });
  await page.waitForTimeout(1000);
  await page.screenshot({ path: OUT + '/09-inspector-plugins.png', clip });
  const plg = await page.evaluate(() => { const s = Array.from(document.querySelectorAll('.rt-sec')).find((x) => (x.querySelector('.rt-sec-title')?.textContent || '').includes('插件')); return s ? (s.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 200) : null; });
  summary2.inspPluginsText = plg; log(`[insp-plg] ${plg}`);
  await page.evaluate(() => { const s = Array.from(document.querySelectorAll('.rt-sec')).find((x) => (x.querySelector('.rt-sec-title')?.textContent || '').includes('过滤器')); if (s && !s.classList.contains('is-open')) s.querySelector('.rt-sec-head').click(); });
  await page.waitForTimeout(1000);
  await page.screenshot({ path: OUT + '/10-inspector-filters.png', clip });
  const fil = await page.evaluate(() => { const s = Array.from(document.querySelectorAll('.rt-sec')).find((x) => (x.querySelector('.rt-sec-title')?.textContent || '').includes('过滤器')); return s ? (s.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 200) : null; });
  summary2.inspFiltersText = fil; log(`[insp-fil] ${fil}`);
} catch (e) { summary2.inspector = { ok: false, err: String(e).slice(0, 250) }; log('[inspector] FAIL ' + e); await shot(page, '08-inspector-FAIL2'); }

// ══ B. 自动排版 + 撤销 ══
try {
  const svc = (await nodeInfos(page)).find((n) => n.tid.startsWith('topo-node-backend-') && n.text.includes('e2e_blb_svc'));
  const auto = page.locator('[data-testid="topo-auto-layout"]');
  const enabled = await auto.isEnabled();
  log(`[auto] enabled=${enabled} svc=${svc?.tid}`);
  if (!enabled) throw new Error('自动排版按钮置灰（无手动位置）——不符合预期（之前拖过节点）');
  const posPre = parsePos(svc.style);
  await auto.click();
  await page.waitForSelector('[data-testid="rt-layout-undo"]', { timeout: 15000 });
  await page.waitForTimeout(1300);
  const svcAuto = (await nodeInfos(page)).find((n) => n.tid === svc.tid);
  const posAuto = parsePos(svcAuto.style);
  const cnt = await page.locator('[data-testid="rt-layout-undo-countdown"]').textContent().catch(() => null);
  summary2.autoLayout = { ok: true, posPre, posAuto, moved: posPre && posAuto && (Math.abs(posPre.x - posAuto.x) + Math.abs(posPre.y - posAuto.y) > 2), countdown: (cnt || '').trim() };
  log(`[auto] ${JSON.stringify(summary2.autoLayout)}`);
  await page.mouse.move(5, 5); await page.waitForTimeout(300);
  await shot(page, '13-auto-layout');
  await page.click('[data-testid="rt-layout-undo-btn"]');
  await page.waitForTimeout(1600);
  const svcUndo = (await nodeInfos(page)).find((n) => n.tid === svc.tid);
  const posUndo = parsePos(svcUndo.style);
  const undoGone = (await page.locator('[data-testid="rt-layout-undo"]').count()) === 0;
  summary2.autoUndo = { posUndo, restored: posUndo && posPre && Math.abs(posUndo.x - posPre.x) < 2 && Math.abs(posUndo.y - posPre.y) < 2, undoGone };
  log(`[auto-undo] ${JSON.stringify(summary2.autoUndo)}`);
  await page.mouse.move(5, 5); await page.waitForTimeout(300);
  await shot(page, '14-undo');
} catch (e) { summary2.autoLayout = summary2.autoLayout || { ok: false, err: String(e).slice(0, 300) }; log('[auto] FAIL ' + e); await shot(page, '13-auto-layout-FAIL2'); }

// ══ C. 缩放控件 ══
try {
  const z0 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-out"]'); await page.waitForTimeout(450);
  await page.click('[data-testid="topo-zoom-out"]'); await page.waitForTimeout(450);
  const z1 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-in"]'); await page.waitForTimeout(450);
  const z2 = await zoomText(page);
  await page.click('[data-testid="topo-zoom-fit"]'); await page.waitForTimeout(1000);
  const z3 = await zoomText(page);
  summary2.zoom = { initial: z0, afterOut2: z1, afterIn1: z2, afterFit: z3 };
  log(`[zoom] ${JSON.stringify(summary2.zoom)}`);
  await page.mouse.move(5, 5); await page.waitForTimeout(300);
  await shot(page, '15-zoom');
} catch (e) { summary2.zoom = { ok: false, err: String(e).slice(0, 250) }; log('[zoom] FAIL ' + e); await shot(page, '15-zoom-FAIL'); }

// ══ D. 边中点悬停断开（删我建的连线条件，兼做清理）══
try {
  const svc = (await nodeInfos(page)).find((n) => n.tid.startsWith('topo-node-backend-') && n.text.includes('e2e_blb_svc'));
  const svcId = svc.tid.replace('topo-node-backend-', '');
  const edgeSel = `[data-testid="topo-edge--201-${svcId}"]`;
  const edge = page.locator(edgeSel);
  const eb = await edge.boundingBox();
  if (!eb) throw new Error('找不到连线 ' + edgeSel);
  const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
  await page.mouse.move(mx, my);
  await page.waitForTimeout(500);
  const del = page.locator(`[data-testid="topo-edge-del--201-${svcId}"]`);
  const delVisible = await del.isVisible().catch(() => false);
  await page.screenshot({ path: OUT + '/16-edge-del-hover.png', clip: { x: Math.max(0, eb.x - 80), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 160), height: eb.height + 120 } });
  if (!delVisible) throw new Error('悬停边中点未出现删除 ×');
  await del.click();
  await page.waitForTimeout(2000);
  const edgeGone = (await edge.count()) === 0;
  summary2.edgeDisconnect = { ok: edgeGone, delVisible, hoverPoint: { mx, my } };
  log(`[edge-del] ${JSON.stringify(summary2.edgeDisconnect)}`);
  await page.mouse.move(5, 5); await page.waitForTimeout(300);
  await shot(page, '16-edge-disconnect');
} catch (e) { summary2.edgeDisconnect = { ok: false, err: String(e).slice(0, 300) }; log('[edge-del] FAIL ' + e); await shot(page, '16-edge-disconnect-FAIL'); }

// ══ E. 合法包导入成功路径（单条 BACKEND 服务）══
try {
  const pkg = { version: '1.0', exported_at: String(Date.now()), routes: [{ route_name: 'e2e_blb_imp', route_type: 'BACKEND', path: null, upstream_url: 'http://localhost:8899', sort_order: 0, remark: 'BL-B 导入用例', conditions: [], plugins: [], children: [], predicates: [], filters: [], metadata: {} }] };
  fs.writeFileSync(OUT + '/import-ok-pkg.json', JSON.stringify(pkg, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-ok-pkg.json');
  await page.waitForTimeout(700);
  await page.click('[data-testid="rid-submit"]');
  await page.waitForTimeout(2500);
  const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
  const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
  await page.waitForTimeout(1200);
  const appeared = (await nodeInfos(page)).some((n) => n.text.includes('e2e_blb_imp'));
  summary2.importOk = { ok: dlgGone && !errTxt && appeared, error: (errTxt || '').trim().slice(0, 160), dialogClosed: dlgGone, nodeAppeared: appeared };
  log(`[import-ok] ${JSON.stringify(summary2.importOk)}`);
  await page.mouse.move(5, 5); await page.waitForTimeout(300);
  await shot(page, '17-import-ok');
} catch (e) { summary2.importOk = { ok: false, err: String(e).slice(0, 300) }; log('[import-ok] FAIL ' + e); await shot(page, '17-import-ok-FAIL'); }

summary2.consoleErrors = store.console; summary2.pageErrors = store.pageErrors; summary2.http4xx = store.http4xx;
fs.writeFileSync(OUT + '/summary2.json', JSON.stringify(summary2, null, 2));
log('[done2]');
logf.end();
await browser.close();
