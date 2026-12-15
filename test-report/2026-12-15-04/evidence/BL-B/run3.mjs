// BL-B run3：修正 metadata 字符串形状后的导入成功路径
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress/BL-B';
const logf = fs.createWriteStream(OUT + '/run3.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const store = { console: [], http4xx: [] };
const s3 = {};
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.on('console', (m) => { if (m.type() === 'error') store.console.push(m.text().slice(0, 200)); });
page.on('response', (r) => { if (r.status() >= 400) store.http4xx.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 120)}`); });
page.setDefaultTimeout(20000);
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1200);
s3.loginAttempts = 0;
for (let i = 0; i < 4; i++) {
  if (!page.url().includes('/login')) break;
  s3.loginAttempts++;
  await page.waitForTimeout(8000);
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForTimeout(3000);
  if (page.url().includes('/login')) continue;
  await page.goto('http://localhost:9302/v2/routes/topology');
  await page.waitForTimeout(1200);
}
await page.waitForSelector('.topo-node', { timeout: 25000 });
log('[load] ok attempts=' + s3.loginAttempts);
try {
  const pkg = { version: '1.0', exported_at: String(Date.now()), environment: 'default', routes: [{ route_name: 'e2e_blb_imp', route_type: 'BACKEND', path: null, upstream_url: 'http://localhost:8899', sort_order: 0, remark: 'BL-B import case', conditions: [], plugins: [], children: [], predicates: [], filters: [], metadata: '{"node_role": "SERVICE"}' }] };
  fs.writeFileSync(OUT + '/import-ok-pkg.json', JSON.stringify(pkg, null, 2));
  await page.click('[data-testid="rt-import-json"]');
  await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
  await page.setInputFiles('input[type="file"]', OUT + '/import-ok-pkg.json');
  await page.waitForTimeout(700);
  await page.click('[data-testid="rid-submit"]');
  await page.waitForTimeout(2500);
  const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
  const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
  await page.waitForTimeout(1500);
  const appeared = await page.evaluate(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb_imp')));
  s3.importOk = { ok: dlgGone && !errTxt && appeared, error: (errTxt || '').trim().slice(0, 160), dialogClosed: dlgGone, nodeAppeared: appeared };
  log('[import-ok] ' + JSON.stringify(s3.importOk));
  await page.mouse.move(5, 5);
  await page.waitForTimeout(300);
  await page.screenshot({ path: OUT + '/17-import-ok.png' });
  log('[shot] 17-import-ok');
} catch (e) { s3.importOk = { ok: false, err: String(e).slice(0, 250) }; log('[import-ok] FAIL ' + e); await page.screenshot({ path: OUT + '/17-import-ok-FAIL.png' }); }
s3.console = store.console; s3.http4xx = store.http4xx;
fs.writeFileSync(OUT + '/summary3.json', JSON.stringify(s3, null, 2));
log('[done3]');
logf.end();
await browser.close();
