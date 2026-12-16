// 实验 B2：最小探针 —— 点号名 + 非冲突（e2e_blb2_api.example.com），钉死 D-06 校验层结论
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
const logf = fs.createWriteStream(OUT + '/expB2.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const TOPO = 'http://localhost:9302/v2/routes/topology';

const pkg = {
  version: '1.0', exported_at: String(Date.now()),
  routes: [{ route_name: 'e2e_blb2_api.example.com', route_type: 'BACKEND', path: '/e2e/blb2/dot/**', upstream_url: 'http://localhost:8899', remark: 'D06 dotted-name probe', conditions: [] }],
  environment: 'development'
};
fs.writeFileSync(OUT + '/d06-dotted-probe.json', JSON.stringify(pkg, null, 2));

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
const reqs = [];
page.on('response', async (r) => {
  if (/\/v1\/routes\/(import|create)/.test(r.url())) {
    let body = '';
    try { body = (await r.text()).slice(0, 900); } catch { body = '<no body>'; }
    reqs.push({ status: r.status(), url: r.url().slice(0, 140), body });
    log(`[net] ${r.request().method()} ${r.status()} ${r.url().slice(0, 110)}\n      ${body.slice(0, 450)}`);
  }
});
await page.goto(TOPO);
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/topology|v2/, { timeout: 25000 });
  log('[auth] 已登录');
}
let ok = false;
for (let i = 0; i < 40; i++) {
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => 0);
  if (n > 0) { ok = true; break; }
  await page.waitForTimeout(250);
}
log(`[canvas] rendered=${ok}`);
if (!ok) { log('[FATAL] 画布未渲染'); await browser.close(); process.exit(2); }

await page.click('[data-testid="rt-import-json"]');
await page.waitForSelector('[data-testid="rid-dialog"]', { timeout: 10000 });
await page.setInputFiles('input[type="file"]', OUT + '/d06-dotted-probe.json');
await page.waitForTimeout(500);
await page.click('[data-testid="rid-submit"]');
await page.waitForSelector('[data-testid="rid-error"]', { timeout: 3000 }).catch(() => {});
const errTxt = await page.locator('[data-testid="rid-error"]').textContent().catch(() => null);
await page.waitForTimeout(2000);
const dlgGone = (await page.locator('[data-testid="rid-dialog"]').count()) === 0;
await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb2_api.example.com')), null, { timeout: 15000 }).catch(() => {});
const nodeTxt = await page.evaluate(() => Array.from(document.querySelectorAll('.topo-node')).map((e) => e.textContent).find((t) => t.includes('e2e_blb2_api.example.com'))?.replace(/\s+/g, ' ').trim().slice(0, 80) || null);
await page.screenshot({ path: OUT + '/11b-dotted-probe-result.png' });
log(`[probe] dialogClosed=${dlgGone} error="${(errTxt || '').trim()}" nodeVisible=${!!nodeTxt} node="${nodeTxt}"`);
log('[D06-PROBE-VERDICT] ' + (nodeTxt ? '点号名非冲突包导入成功 → 校验层修复生效（实锤）' : '拒绝: ' + (errTxt || '')));
fs.writeFileSync(OUT + '/expB2-net.json', JSON.stringify({ reqs, probe: { dialogClosed: dlgGone, error: errTxt, nodeVisible: !!nodeTxt } }, null, 2));
await browser.close();
log('[done] expB2 完');
logf.end();
process.exit(0);
