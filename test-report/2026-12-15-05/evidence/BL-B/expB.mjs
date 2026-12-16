// 实验 B：D-06 验证 —— 导出种子包 → 原样回导（不做任何改名），记录接受/拒绝 + 请求响应 JSON
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
const logf = fs.createWriteStream(OUT + '/expB.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const TOPO = 'http://localhost:9302/v2/routes/topology';

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 }, acceptDownloads: true });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
let loginCount = 0;
const importReqs = [];

page.on('response', async (r) => {
  const u = r.url();
  if (/import|export/i.test(u) && /\/v1\//.test(u)) {
    let body = '';
    try { body = (await r.text()).slice(0, 1200); } catch { body = '<no body>'; }
    importReqs.push({ status: r.status(), method: r.request().method(), url: u.slice(0, 160), body });
    log(`[net] ${r.request().method()} ${r.status()} ${u.slice(0, 120)}\n      body: ${body.slice(0, 500)}`);
  }
});

await page.goto(TOPO);
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/topology|v2/, { timeout: 25000 });
  loginCount++;
  log('[auth] 已登录');
}
// 等画布渲染
let ok = false;
for (let i = 0; i < 40; i++) {
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => 0);
  if (n > 0) { ok = true; break; }
  await page.waitForTimeout(250);
}
log(`[canvas] rendered=${ok} nodes=${await page.evaluate(() => document.querySelectorAll('.topo-node').length)}`);
if (!ok) { log('[FATAL] 画布未渲染，中止'); await browser.close(); process.exit(2); }

// ── 1. 导出种子包 ──
const [download] = await Promise.all([
  page.waitForEvent('download', { timeout: 20000 }),
  page.click('[data-testid="rt-export-json"]')
]);
const pkgPath = OUT + '/d06-export-pkg.json';
await download.saveAs(pkgPath);
const raw = fs.readFileSync(pkgPath, 'utf8');
fs.writeFileSync(OUT + '/10-export-head.txt', raw.slice(0, 1200));
const pkg = JSON.parse(raw);
const names = [];
const walk = (o) => { if (!o || typeof o !== 'object') return; if (Array.isArray(o)) o.forEach(walk); else { if (typeof o.route_name === 'string' || typeof o.name === 'string') names.push(o.route_name || o.name); Object.values(o).forEach(walk); } };
walk(pkg);
log(`[export] file=${download.suggestedFilename()} bytes=${raw.length} topKeys=${Object.keys(pkg).join(',')} names=${JSON.stringify([...new Set(names)])}`);
await page.screenshot({ path: OUT + '/10-export-json.png' });

// ── 2. 原样回导（零修改）──
await page.click('[data-testid="rt-import-json"]');
await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
await page.setInputFiles('input[type="file"]', pkgPath);
await page.waitForTimeout(600);
await page.screenshot({ path: OUT + '/11-import-dialog.png' });
await page.click('[data-testid="rid-submit"]');
await page.waitForTimeout(3000);
const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
const toast = await page.evaluate(() => document.querySelector('.el-message, .fc-toast, [role="alert"]')?.textContent?.trim() || null).catch(() => null);
await page.screenshot({ path: OUT + '/11-import-result.png' });
log(`[import] dialogClosed=${dlgGone} error="${(errTxt || '').trim()}" toast="${toast}"`);
log('[D06-VERDICT] ' + (dlgGone && !errTxt ? '接受（修复生效候补）' : '拒绝（未修复）: ' + (errTxt || toast)));
fs.writeFileSync(OUT + '/expB-net.json', JSON.stringify({ importReqs, loginCount, verdict: dlgGone && !errTxt ? 'ACCEPTED' : 'REJECTED', error: errTxt, toast }, null, 2));
// 若被拒，弹窗留着（行为正确），截一张含错误文案的近景
if (!dlgGone) {
  const box = await page.locator('[data-testid="rid-dialog"]').boundingBox().catch(() => null);
  if (box) await page.screenshot({ path: OUT + '/11-import-error-zoom.png', clip: box });
}
await browser.close();
log('[done] expB 完');
logf.end();
process.exit(0);
