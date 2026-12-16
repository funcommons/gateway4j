// 流程 C2：04 连线插桩重试 + 11-15 修正（exported_at=毫秒）+ 清理（只测不改）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
const logf = fs.createWriteStream(OUT + '/flowC2.log', { flags: 'a' });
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
// 等布局落定：zoom 读数连续 2 次 600ms 间隔不变 且 节点视口框稳定
const waitLayoutStable = async (page) => {
  let z0 = await zoomText(page), b0 = await page.locator('.topo-node').first().boundingBox().catch(() => null);
  for (let i = 0; i < 10; i++) {
    await page.waitForTimeout(600);
    const z1 = await zoomText(page);
    const b1 = await page.locator('.topo-node').first().boundingBox().catch(() => null);
    if (z1 === z0 && b0 && b1 && Math.abs(b0.x - b1.x) < 0.5 && Math.abs(b0.y - b1.y) < 0.5) return { stable: true, zoom: z1, iters: i };
    z0 = z1; b0 = b1;
  }
  return { stable: false, zoom: z0, iters: 10 };
};

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 }, acceptDownloads: true });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
watch(page, 'main');
let loginCount = 0;
const condPosts = [];
page.on('response', async (r) => {
  if (/conditions/.test(r.url()) && r.request().method() === 'POST') {
    let body = '';
    try { body = (await r.text()).slice(0, 300); } catch {}
    condPosts.push({ status: r.status(), body });
    log(`[cond-post] ${r.status()} ${body}`);
  }
});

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
log(`[login] count=${loginCount}`);
await waitCanvas(page);
const st1 = await waitLayoutStable(page);
log(`[layout] stable=${st1.stable} zoom=${st1.zoom}`);
summary.steps['layout-stable'] = st1;

// ══ 04 端口连线（插桩：down 后探 preview 线，坐标失效则重试 ×3）══
let svcTid = null, svcId = null, edgeTid = null, connectOk = false;
{
  const svc = await findNode(page, 'e2e_blb2_svc');
  svcTid = svc?.tid || null; svcId = svcTid ? svcTid.replace('topo-node-backend-', '') : null;
  if (!svc) { log('[04] FATAL svc 不存在'); }
  for (let attempt = 1; attempt <= 3 && !connectOk; attempt++) {
    try {
      // 点空白处收起 inspector/选中，排除侧栏干扰
      await page.mouse.click(200, 950);
      await page.waitForTimeout(600);
      const st = await waitLayoutStable(page);
      log(`[04-a${attempt}] zoom=${st.zoom} stable=${st.stable}`);
      const src = await findNode(page, '/api/user');
      if (!src) throw new Error('找不到 /api/user 节点');
      const srcKey = src.tid.replace('topo-node-', '');
      const pb = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox();
      const tb = await page.locator(`[data-testid="${svcTid}"]`).boundingBox();
      const px = pb.x + pb.width / 2, py = pb.y + pb.height / 2;
      const tx = tb.x + tb.width / 2, ty = tb.y + tb.height / 2;
      log(`[04-a${attempt}] port=(${px.toFixed(0)},${py.toFixed(0)}) target=(${tx.toFixed(0)},${ty.toFixed(0)})`);
      await page.mouse.move(px, py);
      await page.waitForTimeout(200);
      const pb2 = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox();
      const drift = Math.abs(pb2.x - pb.x) + Math.abs(pb2.y - pb.y);
      log(`[04-a${attempt}] 下锚前漂移=${drift.toFixed(1)}px`);
      if (drift > 6) { log(`[04-a${attempt}] 坐标漂移过大，重测`); continue; }
      await page.mouse.down();
      await page.waitForTimeout(150);
      await page.mouse.move(px + (tx - px) * 0.35, py + (ty - py) * 0.35);
      await page.evaluate(() => {});
      await page.waitForTimeout(120);
      const preview1 = await page.evaluate(() => !!document.querySelector('.topo-connect-preview'));
      log(`[04-a${attempt}] 中途 preview线=${preview1}`);
      if (!preview1) {
        // preview 没起来 = startConnect 没触发；采样下锚点处的元素归属诊断一次
        const hit = await page.evaluate(({ x, y }) => {
          const el = document.elementFromPoint(x, y);
          return el ? `${el.tagName}.${el.getAttribute('class') || ''}[${(el.getAttribute('data-testid') || '').slice(0, 40)}]` : 'null';
        }, { x: px, y: py });
        log(`[04-a${attempt}] 下锚点元素归属=${hit}`);
        await page.mouse.up();
        await page.waitForTimeout(500);
        continue;
      }
      for (let s = 4; s <= 12; s++) {
        await page.mouse.move(px + (tx - px) * s / 12, py + (ty - py) * s / 12);
        await page.evaluate(() => {});
        await page.waitForTimeout(45);
      }
      await page.screenshot({ path: OUT + `/04-connect-mid-a${attempt}.png`, clip: { x: 0, y: 100, width: 1300, height: 760 } });
      await page.mouse.up();
      await page.waitForFunction((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).some((el) => (el.getAttribute('data-testid') || '').endsWith('-' + id)), svcId, { timeout: 15000 });
      const edges = await page.evaluate((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).map((el) => el.getAttribute('data-testid')).filter((t) => t && t.endsWith('-' + id)), svcId);
      edgeTid = edges[0] || null;
      connectOk = !!edgeTid;
      summary.steps['04-connect'] = { ok: connectOk, edges, condPosts, attempt, previewDuringDrag: preview1 };
      log(`[04-a${attempt}] OK edges=${JSON.stringify(edges)} condPosts=${condPosts.length}`);
      await shot(page, '04-connect');
    } catch (e) {
      summary.steps['04-connect'] = summary.steps['04-connect'] || { ok: false, err: String(e).slice(0, 240) };
      log(`[04-a${attempt}] FAIL ${String(e).slice(0, 200)}`);
      await page.mouse.up().catch(() => {});
      await page.screenshot({ path: OUT + `/04-connect-FAIL-a${attempt}.png` }).catch(() => {});
      await page.waitForTimeout(800);
    }
  }
}

// ══ 05+06 拖动 + 持久化（本轮补跑，保证 12/13 前有手动位置）══
let posPre = null;
try {
  const el = page.locator(`[data-testid="${svcTid}"]`);
  const b = await el.boundingBox();
  posPre = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const gx = b.x + b.width / 2, gy = b.y + 10;
  await page.mouse.move(gx, gy);
  await page.mouse.down();
  for (let s = 1; s <= 10; s++) {
    await page.mouse.move(gx + 60 * s / 10, gy + 40 * s / 10);
    await page.evaluate(() => {});
    await page.waitForTimeout(50);
  }
  await page.mouse.up();
  await page.waitForTimeout(1800);
  const posAfter = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  await page.mouse.move(5, 5);
  summary.steps['05-drag'] = { posPre, posAfter, moved: posAfter && Math.abs(posPre.x - posAfter.x) + Math.abs(posPre.y - posAfter.y) > 10 };
  log(`[05] ${JSON.stringify(summary.steps['05-drag'])}`);
  await shot(page, '06-drag');
} catch (e) { summary.steps['05-drag'] = { ok: false, err: String(e).slice(0, 240) }; log('[05] FAIL ' + e); }

// ══ 11 导入合法包（exported_at=毫秒 Long）══
let impOk = false;
try {
  const legal = {
    version: '1.0', exported_at: String(Date.now()),
    routes: [{ route_name: 'e2e_blb2_imp', route_type: 'BACKEND', path: '/e2e/blb2/imp/**', upstream_url: 'http://localhost:8899', remark: 'flowc2 legal import', conditions: [] }],
    environment: 'development'
  };
  fs.writeFileSync(OUT + '/import-legal-pkg2.json', JSON.stringify(legal, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-legal-pkg2.json');
  await page.waitForTimeout(500);
  await page.click('[data-testid="rid-submit"]');
  await page.waitForSelector('[data-testid="rid-error"]', { timeout: 3000 }).catch(() => {});
  const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
  // 等弹窗关闭（成功路径）
  let closed = false;
  for (let i = 0; i < 20; i++) {
    if ((await page.locator('[data-testid="rid-dialog"]').count()) === 0) { closed = true; break; }
    await page.waitForTimeout(300);
  }
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb2_imp')), null, { timeout: 15000 }).catch(() => {});
  const appeared = await findNode(page, 'e2e_blb2_imp');
  impOk = !!appeared;
  summary.steps['11-import'] = { ok: impOk, dialogClosed: closed, error: (errTxt || '').trim().slice(0, 150), nodeTid: appeared?.tid || null };
  log(`[11] ${JSON.stringify(summary.steps['11-import'])}`);
  await shot(page, '12-import-ok');
} catch (e) { summary.steps['11-import'] = { ok: false, err: String(e).slice(0, 240) }; log('[11] FAIL ' + e); await shot(page, '12-import-FAIL'); }

// ══ 12 自动排版 + 13 撤销 ══
try {
  const auto = page.locator('[data-testid="topo-auto-layout"]');
  const enabled = await auto.isEnabled().catch(() => false);
  const pre = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await auto.click();
  await page.waitForSelector('[data-testid="rt-layout-undo"]', { timeout: 15000 });
  await page.waitForTimeout(1200);
  const posAuto = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await shot(page, '13-auto-layout');
  summary.steps['12-auto-layout'] = { ok: true, undoBar: true, posPre: pre, posAuto, moved: pre && posAuto && Math.abs(pre.x - posAuto.x) + Math.abs(pre.y - posAuto.y) > 2 };
  log(`[12] ${JSON.stringify(summary.steps['12-auto-layout'])}`);
  await page.click('[data-testid="rt-layout-undo-btn"]');
  await page.waitForTimeout(1600);
  const posUndo = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  const undoGone = (await page.locator('[data-testid="rt-layout-undo"]').count()) === 0;
  summary.steps['13-undo'] = { ok: posUndo && pre && Math.abs(posUndo.x - pre.x) < 2 && Math.abs(posUndo.y - pre.y) < 2, posUndo, undoGone };
  log(`[13] ${JSON.stringify(summary.steps['13-undo'])}`);
  await shot(page, '14-undo');
} catch (e) { summary.steps['12-auto-layout'] = summary.steps['12-auto-layout'] || { ok: false, err: String(e).slice(0, 240) }; log('[12/13] FAIL ' + e); await shot(page, '13-auto-layout-FAIL'); }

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
} catch (e) { summary.steps['14-zoom'] = { ok: false, err: String(e).slice(0, 240) }; log('[14] FAIL ' + e); await shot(page, '15-zoom-FAIL'); }

// ══ 15 悬停断边（删 04 建的连线条件，兼清理）══
try {
  if (!connectOk || !svcId) throw new Error('无连线可断（04 未成功）');
  const edgeSel = `[data-testid="${edgeTid}"]`;
  const edge = page.locator(edgeSel);
  const eb = await edge.boundingBox();
  if (!eb) throw new Error('找不到连线 ' + edgeSel);
  const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
  await page.mouse.move(mx, my);
  await page.waitForTimeout(500);
  const del = page.locator(`[data-testid="topo-edge-del-${edgeTid.replace('topo-edge-', '')}"]`);
  const delVisible = await del.isVisible().catch(() => false);
  await page.screenshot({ path: OUT + '/15-edge-del-hover.png', clip: { x: Math.max(0, eb.x - 80), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 160), height: eb.height + 120 } });
  if (!delVisible) throw new Error('悬停边中点未出现删除 ×');
  await del.click();
  await page.waitForTimeout(2500);
  const edgeGone = (await edge.count()) === 0;
  summary.steps['15-hover-disconnect'] = { ok: edgeGone, delVisible, edge: edgeTid };
  log(`[15] ${JSON.stringify(summary.steps['15-hover-disconnect'])}`);
  await page.mouse.move(5, 5);
  await shot(page, '16-edge-disconnect');
} catch (e) { summary.steps['15-hover-disconnect'] = { ok: false, err: String(e).slice(0, 240) }; log('[15] FAIL ' + e); await shot(page, '16-edge-disconnect-FAIL'); }

// ══ 清理：e2e_blb2_* 全删（DRAFT 直删 + 5s 真删窗口）══
const cleaned = [];
try {
  for (const name of ['e2e_blb2_svc', 'e2e_blb2_imp', 'e2e_blb2_api.example.com']) {
    const n = await findNode(page, name);
    if (!n) { cleaned.push({ name, found: false }); continue; }
    const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
    await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
    await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 8000 });
    await page.click('[data-testid="rt-act-delete"]').catch(async () => {
      // 兜底：概览面板里的删除按钮（文字定位）
      await page.getByRole('button', { name: '删除' }).first().click({ timeout: 5000 }).catch(() => {});
    });
    await page.waitForTimeout(1200);
    const gone = (await page.locator(`[data-testid="${n.tid}"]`).count()) === 0;
    cleaned.push({ name, found: true, optimisticGone: gone });
    log(`[clean] ${name} optimisticGone=${gone}`);
    await page.waitForTimeout(5500); // 等真删
  }
} catch (e) { log('[clean] FAIL ' + e); }
summary.cleaned = cleaned;

summary.consoleErrors = store.console.length;
summary.pageErrors = store.pageErrors.length;
summary.http4xx = store.http4xx.length;
summary.netFail = store.netFail.length;
summary.loginCount = loginCount;
for (const k of ['console', 'pageErrors', 'http4xx', 'netFail']) {
  if (store[k].length) { log(`[store.${k}]`); store[k].slice(0, 12).forEach((l) => log('  ' + l)); }
}
fs.writeFileSync(OUT + '/flowC2-summary.json', JSON.stringify(summary, null, 2));
log('[done] flowC2 完');
logf.end();
await browser.close();
process.exit(0);
