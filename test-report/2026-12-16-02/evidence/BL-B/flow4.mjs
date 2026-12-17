// R4 flow4：D-06 抽查 + 10 步扫保 + 连线交互观察（019da6e topology connect fallback 顺带记录；只测不改代码；数据走 UI/API，收尾全清）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress4/BL-B';
const logf = fs.createWriteStream(OUT + '/flow4.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const summary = { steps: {}, d06: {}, connectObs: {} };
const store = { console: [], pageErrors: [], http4xx: [], netFail: [] };
const condPosts = [];
const attachWatch = (page, tag) => {
  page.on('console', (m) => { if (m.type() === 'error') store.console.push(`${tag}: ${m.text().slice(0, 200)}`); });
  page.on('pageerror', (e) => store.pageErrors.push(`${tag}: ${String(e).slice(0, 200)}`));
  page.on('response', (r) => {
    if (r.status() >= 400) store.http4xx.push(`${tag}: ${r.status()} ${r.request().method()} ${r.url().slice(0, 140)}`);
    const u = r.url();
    if (/\/conditions/.test(u) && r.request().method() === 'POST') {
      let body = ''; try { body = r.body().slice(0, 300); } catch {}
      condPosts.push({ status: r.status(), body }); log(`[cond-post] ${r.status()} ${body.slice(0, 220)}`);
    }
  });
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
const waitLayoutStable = async (page) => {
  let z0 = await zoomText(page), b0 = await page.locator('.topo-node').first().boundingBox().catch(() => null);
  for (let i = 0; i < 10; i++) {
    await page.waitForTimeout(600);
    const z1 = await zoomText(page);
    const b1 = await page.locator('.topo-node').first().boundingBox().catch(() => null);
    if (z1 === z0 && b0 && b1 && Math.abs(b0.x - b1.x) < 0.5 && Math.abs(b0.y - b1.y) < 0.5) return { stable: true, zoom: z1 };
    z0 = z1; b0 = b1;
  }
  return { stable: false, zoom: z0 };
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
const closeAnyDialog = async (page) => {
  for (let i = 0; i < 8; i++) {
    const dlg = await page.evaluate(() => !!document.querySelector('[data-testid="rid-dialog"]'));
    if (!dlg) return true;
    await page.keyboard.press('Escape').catch(() => {});
    await page.waitForTimeout(400);
    const still = await page.evaluate(() => !!document.querySelector('[data-testid="rid-dialog"]'));
    if (!still) return true;
    await page.locator('[data-testid="rid-dialog"]').locator('button', { hasText: '取消' }).first().click({ timeout: 2000 }).catch(() => {});
    await page.waitForTimeout(400);
  }
  return (await page.evaluate(() => !!document.querySelector('[data-testid="rid-dialog"]'))) === false;
};

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 }, acceptDownloads: true });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
attachWatch(page, 'main');
let loginCount = 0;
const netLog = [];
page.on('response', async (r) => {
  const u = r.url();
  if (/\/v1\/routes\/(import|export|create)|\/conditions/.test(u) && r.request().method() !== 'GET') {
    let body = '';
    try { body = (await r.text()).slice(0, 600); } catch { body = '<no body>'; }
    netLog.push({ m: r.request().method(), s: r.status(), u: u.slice(0, 150), body });
    log(`[net] ${r.request().method()} ${r.status()} ${u.slice(0, 110)} :: ${body.slice(0, 260)}`);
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
const st0 = await waitLayoutStable(page);
const n0 = await page.evaluate(() => document.querySelectorAll('.topo-node').length);
const e0 = await page.evaluate(() => document.querySelectorAll('.topo-edge').length);
log(`[canvas] nodes=${n0} edges=${e0} zoom=${st0.zoom} stable=${st0.stable}`);
await shot(page, '01-canvas-ok');

// ══ D06-a：导出种子包 → 原样回导（期望 validate is_valid:true + import 10106 同名拒）══
let pkgPath = null;
try {
  const [download] = await Promise.all([
    page.waitForEvent('download', { timeout: 20000 }),
    page.click('[data-testid="rt-export-json"]')
  ]);
  pkgPath = OUT + '/d04-export-pkg.json';
  await download.saveAs(pkgPath);
  const raw = fs.readFileSync(pkgPath, 'utf8');
  fs.writeFileSync(OUT + '/d06-export-head.txt', raw.slice(0, 1200));
  log(`[D06a] export ok file=${download.suggestedFilename()} bytes=${raw.length}`);
  await shot(page, 'd06-a-export');

  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', pkgPath);
  await page.waitForTimeout(1500);
  await page.click('[data-testid="rid-submit"]');
  await page.waitForSelector('[data-testid="rid-error"]', { timeout: 6000 }).catch(() => {});
  const errTxt = (await page.locator('[data-testid="rid-error"]').textContent().catch(() => null) || '').trim();
  await page.waitForTimeout(800);
  await shot(page, 'd06-a-import-reject');
  const dlgStill = await page.evaluate(() => !!document.querySelector('[data-testid="rid-dialog"]'));
  const code10106 = /10106|已存在|重复/.test(errTxt);
  summary.d06.reimport = { rejected: !!errTxt, code10106, errTxt: errTxt.slice(0, 200), dialogKept: dlgStill };
  log(`[D06a] reimport rejected=${!!errTxt} 10106=${code10106} err="${errTxt.slice(0, 160)}"`);
  await closeAnyDialog(page);
} catch (e) { summary.d06.reimport = { fatal: String(e).slice(0, 240) }; log('[D06a] FAIL ' + e); await shot(page, 'd06-a-FAIL'); await closeAnyDialog(page); }

const validateResp = netLog.find((x) => /import\/validate/.test(x.u));
summary.d06.validateSeed = validateResp ? { status: validateResp.s, body: validateResp.body.slice(0, 500) } : null;
if (validateResp) log(`[D06a] validate resp: ${validateResp.s} ${validateResp.body.slice(0, 300)}`);

// ══ D06-b：非冲突点号名探针包（应 validate 通过 + created:1）══
let probeTid = null;
try {
  const probe = {
    version: '1.0', exported_at: String(Date.now()),
    routes: [{ route_name: 'e2e_blb4_api.example.com', route_type: 'BACKEND', path: '/e2e/blb4/dot/**', upstream_url: 'http://localhost:8899', remark: 'D06 dotted probe R4', conditions: [] }],
    environment: 'development'
  };
  fs.writeFileSync(OUT + '/d06-dotted-probe.json', JSON.stringify(probe, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/d06-dotted-probe.json');
  await page.waitForTimeout(1500);
  await page.click('[data-testid="rid-submit"]');
  let created = false;
  for (let i = 0; i < 20; i++) {
    const v = netLog.filter((x) => /\/v1\/routes\/import$/.test(x.u)).pop();
    if (v && /"created":\s*1/.test(v.body)) { created = true; break; }
    if ((await page.evaluate(() => !!document.querySelector('[data-testid="rid-error"]'))) &&
        (await page.locator('[data-testid="rid-error"]').textContent().catch(() => '') || '').trim()) break;
    await page.waitForTimeout(500);
  }
  const errTxt = (await page.locator('[data-testid="rid-error"]').textContent().catch(() => null) || '').trim();
  await page.waitForTimeout(1200);
  const n = await findNode(page, 'e2e_blb4_api.example.com');
  probeTid = n?.tid || null;
  const probeValidate = netLog.filter((x) => /import\/validate/.test(x.u)).pop();
  summary.d06.dottedProbe = { created, nodeOnCanvas: !!probeTid, errTxt: errTxt.slice(0, 160), validate: probeValidate?.body?.slice(0, 300) || null };
  log(`[D06b] created=${created} node=${probeTid} err="${errTxt.slice(0, 120)}"`);
  await shot(page, 'd06-b-probe-created');
  await closeAnyDialog(page);
} catch (e) { summary.d06.dottedProbe = { fatal: String(e).slice(0, 240) }; log('[D06b] FAIL ' + e); await shot(page, 'd06-b-FAIL'); await closeAnyDialog(page); }

// ══ S1 URL 匹配器 ══
try {
  await page.fill('[data-testid="rt-who-input"]', '/api/user/list');
  await page.keyboard.press('Enter');
  await page.waitForSelector('[data-testid="rt-who-result"], [data-testid="rt-who-error"]', { timeout: 15000 });
  const name = ((await page.locator('[data-testid="rt-who-name"]').textContent().catch(() => null)) || '').trim();
  const via = ((await page.locator('[data-testid="rt-who-via"]').textContent().catch(() => null)) || '').trim();
  summary.steps['01-url-match'] = { ok: !!name, name, via };
  log(`[S1] ${JSON.stringify(summary.steps['01-url-match'])}`);
  await shot(page, '02-url-match');
} catch (e) { summary.steps['01-url-match'] = { ok: false, err: String(e).slice(0, 200) }; log('[S1] FAIL ' + e); await shot(page, '02-url-match-FAIL'); }

// ══ S2 palette 新建服务 e2e_blb4_svc ══
let svcTid = null, svcId = null;
try {
  await page.click('[data-testid="rt-create-service"]');
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 10000 });
  await page.fill('[data-testid="rcd-upstream"]', 'http://localhost:8899').catch(() => log('[S2] 无 upstream 输入框'));
  await page.fill('[data-testid="rcd-name"]', 'e2e_blb4_svc').catch(() => {});
  await page.fill('[data-testid="rcd-path"]', '/e2e/blb4/svc/**').catch(() => log('[S2] BACKEND 窗体无 path 字段（与 R3 一致，如实记）'));
  await page.screenshot({ path: OUT + '/03-create-service-dialog.png' });
  await page.click('[data-testid="rcd-submit"]');
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb4_svc')), null, { timeout: 20000 });
  const n = await findNode(page, 'e2e_blb4_svc');
  svcTid = n.tid; svcId = svcTid.split('-').pop();
  summary.steps['02-create-service'] = { ok: true, tid: svcTid };
  log(`[S2] ok tid=${svcTid}`);
  await shot(page, '03-create-service');
  await waitLayoutStable(page);
} catch (e) { summary.steps['02-create-service'] = { ok: false, err: String(e).slice(0, 240) }; log('[S2] FAIL ' + e); await shot(page, '03-create-service-FAIL'); }

// ══ S3 端口连线（/api/user → svc，带插桩重试；019da6e 新语义：继承源路径前缀）══
let edgeTid = null, connectOk = false;
try {
  const svc = await findNode(page, 'e2e_blb4_svc');
  svcTid = svc?.tid || svcTid; svcId = svcTid ? svcTid.replace('topo-node-backend-', '') : null;
  if (!svc) throw new Error('svc 不存在');
  for (let attempt = 1; attempt <= 3 && !connectOk; attempt++) {
    try {
      await page.mouse.click(200, 950);
      await page.waitForTimeout(600);
      await waitLayoutStable(page);
      const src = await findNode(page, '/api/user');
      if (!src) throw new Error('找不到 /api/user 节点');
      const srcKey = src.tid.replace('topo-node-', '');
      const pb = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox();
      const tb = await page.locator(`[data-testid="${svcTid}"]`).boundingBox();
      const px = pb.x + pb.width / 2, py = pb.y + pb.height / 2;
      const tx = tb.x + tb.width / 2, ty = tb.y + tb.height / 2;
      await page.mouse.move(px, py);
      await page.waitForTimeout(200);
      const pb2 = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox();
      const drift = Math.abs(pb2.x - pb.x) + Math.abs(pb2.y - pb.y);
      log(`[S3-a${attempt}] drift=${drift.toFixed(1)}px`);
      if (drift > 6) continue;
      await page.mouse.down();
      await page.waitForTimeout(150);
      await page.mouse.move(px + (tx - px) * 0.35, py + (ty - py) * 0.35);
      await page.waitForTimeout(120);
      const preview1 = await page.evaluate(() => !!document.querySelector('.topo-connect-preview'));
      log(`[S3-a${attempt}] preview=${preview1}`);
      if (!preview1) { await page.mouse.up(); await page.waitForTimeout(500); continue; }
      for (let s = 4; s <= 12; s++) {
        await page.mouse.move(px + (tx - px) * s / 12, py + (ty - py) * s / 12);
        await page.waitForTimeout(45);
      }
      await page.screenshot({ path: OUT + `/04-connect-mid.png`, clip: { x: 0, y: 100, width: 1300, height: 760 } });
      await page.mouse.up();
      await page.waitForFunction((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).some((el) => (el.getAttribute('data-testid') || '').endsWith('-' + id)), svcId, { timeout: 15000 });
      const edges = await page.evaluate((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).map((el) => el.getAttribute('data-testid')).filter((t) => t && t.endsWith('-' + id)), svcId);
      edgeTid = edges[0] || null; connectOk = !!edgeTid;
      log(`[S3-a${attempt}] OK edge=${edgeTid}`);
      await shot(page, '04-connect');
    } catch (e) {
      log(`[S3-a${attempt}] FAIL ${String(e).slice(0, 180)}`);
      await page.mouse.up().catch(() => {});
      await page.screenshot({ path: OUT + `/04-connect-FAIL-a${attempt}.png` }).catch(() => {});
      await page.waitForTimeout(800);
    }
  }
  summary.steps['03-connect'] = { ok: connectOk, edge: edgeTid, condPosts: condPosts.length };
} catch (e) { summary.steps['03-connect'] = { ok: false, err: String(e).slice(0, 200) }; log('[S3] FAIL ' + e); }

// ══ S3-obs 连线交互观察（019da6e TopologyGraph/Topology 改动顺带记录，不深测）══
try {
  const obs = { previewSeen: condPosts.length >= 0 };
  // 新建条件的语义（对照 R3 旧 '/' 全捕）
  const cp = condPosts[condPosts.length - 1];
  summary.connectObs.condBody = cp ? cp.body.slice(0, 300) : null;
  // 边标签文本
  const edgeInfo = edgeTid ? await page.evaluate((t) => {
    const el = document.querySelector(`[data-testid="${t}"]`);
    return { label: (el?.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 80), hasDeleteChild: !!el?.querySelector('[data-testid^="topo-edge-del-"]') };
  }, edgeTid).catch(() => null) : null;
  summary.connectObs.edge = { tid: edgeTid, ...edgeInfo };
  // 点击边中点（edgeClick emit 已移除 → 预期无 inspector 弹出 / 无弹窗）
  if (edgeTid) {
    const eb = await page.locator(`[data-testid="${edgeTid}"]`).boundingBox();
    if (eb) {
      const secsBefore = await page.evaluate(() => document.querySelectorAll('[data-testid="rt-sections"]').length);
      await page.mouse.click(eb.x + eb.width / 2, eb.y + eb.height / 2);
      await page.waitForTimeout(1000);
      const secsAfter = await page.evaluate(() => ({ secs: document.querySelectorAll('[data-testid="rt-sections"]').length, dlg: !!document.querySelector('[data-testid="rid-dialog"]'), toast: !!document.querySelector('.el-message') }));
      summary.connectObs.edgeClick = { secsBefore, ...secsAfter, interpretation: secsAfter.secs === 0 && !secsAfter.dlg ? '点击边无任何面板/弹窗（与 edgeClick emit 移除一致）' : '点击边触发了变化（需人工看截图）' };
      log(`[S3-obs] edgeClick ${JSON.stringify(summary.connectObs.edgeClick)}`);
      await shot(page, '04b-edge-click-obs');
    }
  }
  log(`[S3-obs] cond=${summary.connectObs.condBody} edge=${JSON.stringify(summary.connectObs.edge)}`);
} catch (e) { log('[S3-obs] FAIL ' + String(e).slice(0, 200)); }

// ══ S4 拖拽 + 持久化（reload）══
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
    await page.waitForTimeout(50);
  }
  await page.mouse.up();
  await page.waitForTimeout(1800);
  const posAfter = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  await page.mouse.move(5, 5);
  await shot(page, '05-drag');
  summary.steps['04-drag'] = { posPre, posAfter, moved: posAfter && Math.abs(posPre.x - posAfter.x) + Math.abs(posPre.y - posAfter.y) > 10 };
  log(`[S4-drag] ${JSON.stringify(summary.steps['04-drag'])}`);
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1500);
  if (await reloginIfNeeded(page)) loginCount++;
  await waitCanvas(page);
  await waitLayoutStable(page);
  const posReload = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid).style);
  const persistOk = posReload && posAfter && Math.abs(posReload.x - posAfter.x) < 2 && Math.abs(posReload.y - posAfter.y) < 2;
  summary.steps['04-persist'] = { ok: persistOk, posReload };
  log(`[S4-persist] ${JSON.stringify(summary.steps['04-persist'])}`);
  await shot(page, '06-drag-persist');
} catch (e) { summary.steps['04-drag'] = { ok: false, err: String(e).slice(0, 240) }; log('[S4] FAIL ' + e); await shot(page, '06-drag-persist-FAIL'); }

// ══ S5 inspector 三段 ══
try {
  const b = await page.locator(`[data-testid="${svcTid}"]`).boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 8000 });
  const secs = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid="rt-sections"] [data-testid^="rt-tab-"], [data-testid="rt-sections"] section, .rt-section')).map((el) => (el.getAttribute('data-testid') || el.className || '').slice(0, 40)));
  const secTexts = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid="rt-sections"]')).map((el) => (el.textContent || '').replace(/\s+/g, ' ').slice(0, 400)));
  summary.steps['05-inspector'] = { ok: true, sections: secs, overview: secTexts[0]?.slice(0, 200) };
  log(`[S5] sections=${JSON.stringify(secs)}`);
  await shot(page, '07-inspector-overview');
  const addBtn = page.locator('[data-testid="rt-act-add-plugin"], [data-testid="rt-plugin-add"]').first();
  const pluginVisible = await addBtn.isVisible().catch(() => false);
  summary.steps['05-inspector'].pluginSectionVisible = pluginVisible || /插件/.test(secTexts.join(' '));
  await shot(page, '08-inspector-plugins');
  summary.steps['05-inspector'].filterText = /过滤器|筛选/.test(secTexts.join(' '));
  await shot(page, '09-inspector-filters');
} catch (e) { summary.steps['05-inspector'] = { ok: false, err: String(e).slice(0, 240) }; log('[S5] FAIL ' + e); await shot(page, '09-inspector-FAIL'); }

// ══ S6 导出#2（含本轮夹具）══
try {
  const [download] = await Promise.all([
    page.waitForEvent('download', { timeout: 20000 }),
    page.click('[data-testid="rt-export-json"]')
  ]);
  const p2 = OUT + '/export2-with-fixtures.json';
  await download.saveAs(p2);
  const raw = fs.readFileSync(p2, 'utf8');
  fs.writeFileSync(OUT + '/export2-head.txt', raw.slice(0, 1200));
  const names = [];
  const walk = (o) => { if (!o || typeof o !== 'object') return; if (Array.isArray(o)) o.forEach(walk); else { if (typeof o.route_name === 'string') names.push(o.route_name); Object.values(o).forEach(walk); } };
  walk(JSON.parse(raw));
  const has = (s) => names.includes(s);
  summary.steps['06-export'] = { ok: true, bytes: raw.length, total: [...new Set(names)].length, hasSvc: has('e2e_blb4_svc'), hasProbe: has('e2e_blb4_api.example.com') };
  log(`[S6] ${JSON.stringify(summary.steps['06-export'])}`);
  await shot(page, '10-export-json');
} catch (e) { summary.steps['06-export'] = { ok: false, err: String(e).slice(0, 240) }; log('[S6] FAIL ' + e); await shot(page, '10-export-FAIL'); }

// ══ S7 导入合法包 e2e_blb4_imp ══
try {
  const legal = {
    version: '1.0', exported_at: String(Date.now()),
    routes: [{ route_name: 'e2e_blb4_imp', route_type: 'BACKEND', path: '/e2e/blb4/imp/**', upstream_url: 'http://localhost:8899', remark: 'flow4 legal import', conditions: [] }],
    environment: 'development'
  };
  fs.writeFileSync(OUT + '/import-legal-pkg.json', JSON.stringify(legal, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-legal-pkg.json');
  await page.waitForTimeout(600);
  await page.click('[data-testid="rid-submit"]');
  let closed = false;
  for (let i = 0; i < 20; i++) {
    if ((await page.locator('[data-testid="rid-dialog"]').count()) === 0) { closed = true; break; }
    await page.waitForTimeout(300);
  }
  await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb4_imp')), null, { timeout: 15000 }).catch(() => {});
  const n = await findNode(page, 'e2e_blb4_imp');
  summary.steps['07-import'] = { ok: !!n, dialogClosed: closed, tid: n?.tid || null };
  log(`[S7] ${JSON.stringify(summary.steps['07-import'])}`);
  await shot(page, '11-import-ok');
} catch (e) { summary.steps['07-import'] = { ok: false, err: String(e).slice(0, 240) }; log('[S7] FAIL ' + e); await shot(page, '11-import-FAIL'); await closeAnyDialog(page); }

// ══ S8 自动排版 + 撤销 ══
try {
  const auto = page.locator('[data-testid="topo-auto-layout"]');
  const pre = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await auto.click();
  await page.waitForSelector('[data-testid="rt-layout-undo"]', { timeout: 15000 });
  await page.waitForTimeout(1200);
  const posAuto = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  await shot(page, '13-auto-layout');
  summary.steps['08-auto-layout'] = { ok: true, undoBar: true, moved: pre && posAuto && Math.abs(pre.x - posAuto.x) + Math.abs(pre.y - posAuto.y) > 2 };
  log(`[S8a] ${JSON.stringify(summary.steps['08-auto-layout'])}`);
  await page.click('[data-testid="rt-layout-undo-btn"]');
  await page.waitForTimeout(1600);
  const posUndo = parsePos((await nodeInfos(page)).find((n) => n.tid === svcTid)?.style);
  const undoGone = (await page.locator('[data-testid="rt-layout-undo"]').count()) === 0;
  summary.steps['08-undo'] = { ok: posUndo && pre && Math.abs(posUndo.x - pre.x) < 2 && Math.abs(posUndo.y - pre.y) < 2, undoGone };
  log(`[S8b] ${JSON.stringify(summary.steps['08-undo'])}`);
  await shot(page, '14-undo');
} catch (e) { summary.steps['08-auto-layout'] = summary.steps['08-auto-layout'] || { ok: false, err: String(e).slice(0, 240) }; log('[S8] FAIL ' + e); await shot(page, '13-auto-layout-FAIL'); }

// ══ S9 缩放控件 ══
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
  summary.steps['09-zoom'] = { ok: true, initial: z0, afterOut2: z1, afterIn1: z2, afterFit: z3 };
  log(`[S9] ${JSON.stringify(summary.steps['09-zoom'])}`);
  await page.mouse.move(5, 5);
  await shot(page, '15-zoom');
} catch (e) { summary.steps['09-zoom'] = { ok: false, err: String(e).slice(0, 240) }; log('[S9] FAIL ' + e); await shot(page, '15-zoom-FAIL'); }

// ══ S10 悬停断边（兼清理连线条件）══
try {
  if (!connectOk || !edgeTid) throw new Error('无连线可断（S3 未成功）');
  const edgeSel = `[data-testid="${edgeTid}"]`;
  const edge = page.locator(edgeSel);
  const eb = await edge.boundingBox();
  if (!eb) throw new Error('找不到连线 ' + edgeSel);
  const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
  await page.mouse.move(mx, my);
  await page.waitForTimeout(500);
  const del = page.locator(`[data-testid="topo-edge-del-${edgeTid.replace('topo-edge-', '')}"]`);
  const delVisible = await del.isVisible().catch(() => false);
  await page.screenshot({ path: OUT + '/16-edge-del-hover.png', clip: { x: Math.max(0, eb.x - 80), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 160), height: eb.height + 120 } });
  if (!delVisible) throw new Error('悬停边中点未出现删除 ×');
  await del.click();
  await page.waitForTimeout(2500);
  const edgeGone = (await edge.count()) === 0;
  summary.steps['10-hover-disconnect'] = { ok: edgeGone, delVisible, edge: edgeTid };
  log(`[S10] ${JSON.stringify(summary.steps['10-hover-disconnect'])}`);
  await page.mouse.move(5, 5);
  await shot(page, '17-edge-disconnect');
} catch (e) { summary.steps['10-hover-disconnect'] = { ok: false, err: String(e).slice(0, 240) }; log('[S10] FAIL ' + e); await shot(page, '17-edge-disconnect-FAIL'); }

// ══ 清理：e2e_blb4_* 全删 ══
const cleaned = [];
try {
  for (const name of ['e2e_blb4_svc', 'e2e_blb4_imp', 'e2e_blb4_api.example.com']) {
    const n = await findNode(page, name);
    if (!n) { cleaned.push({ name, found: false }); continue; }
    const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
    await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
    await page.waitForTimeout(1000);
    const btn = page.locator('[data-testid="rt-act-delete"]');
    if (!(await btn.isVisible().catch(() => false))) { cleaned.push({ name, found: true, deleted: false, why: '无删除按钮' }); continue; }
    await btn.click({ force: true, timeout: 5000 }).catch(() => {});
    await page.waitForTimeout(1200);
    const confirmBtn = page.getByRole('button', { name: /确认删除|确 定|确认/ }).last();
    if (await confirmBtn.isVisible().catch(() => false)) await confirmBtn.click({ timeout: 3000 }).catch(() => {});
    await page.waitForTimeout(1500);
    const gone = !(await findNode(page, name));
    cleaned.push({ name, found: true, deleted: gone });
    log(`[clean] ${name} deleted=${gone}`);
    await page.waitForTimeout(5500);
  }
} catch (e) { log('[clean] FAIL ' + e); }
summary.cleaned = cleaned;

// 收尾：自动排版还原布局 → gw_ui_layout 回基线
try {
  await page.mouse.click(200, 950);
  await page.locator('[data-testid="topo-auto-layout"]').click({ timeout: 5000 });
  await page.waitForTimeout(2000);
  await shot(page, '18-final-auto-layout');
  log('[clean] final auto-layout done');
} catch (e) { log('[clean] final auto-layout FAIL ' + String(e).slice(0, 150)); }

summary.consoleErrors = store.console.length;
summary.pageErrors = store.pageErrors.length;
summary.http4xx = store.http4xx.length;
summary.netFail = store.netFail.length;
summary.loginCount = loginCount;
for (const k of ['console', 'pageErrors', 'http4xx', 'netFail']) {
  if (store[k].length) { log(`[store.${k}]`); store[k].slice(0, 12).forEach((l) => log('  ' + l)); }
}
fs.writeFileSync(OUT + '/flow4-summary.json', JSON.stringify({ summary, netLog }, null, 2));
log('[done] flow4 完');
logf.end();
await browser.close();
process.exit(0);
