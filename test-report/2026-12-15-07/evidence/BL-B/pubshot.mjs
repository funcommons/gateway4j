// 补充探针：发布确认弹窗视觉留证（只开+截+取消，不发布）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress3/BL-B';
const logf = fs.createWriteStream(OUT + '/pubshot.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/v2/, { timeout: 25000 });
  log('[auth] logged in');
}
for (let i = 0; i < 40; i++) {
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => 0);
  if (n > 0) break;
  await page.waitForTimeout(250);
}
// 选中 payment_service（草稿）
const infos = await page.evaluate(() => Array.from(document.querySelectorAll('.topo-node')).map((el) => ({ tid: el.getAttribute('data-testid'), t: (el.textContent || '').replace(/\s+/g, ' ').trim() })));
const target = infos.find((x) => x.t.includes('payment_service'));
if (!target) { log('[FATAL] no payment_service'); await browser.close(); process.exit(2); }
const b = await page.locator(`[data-testid="${target.tid}"]`).boundingBox();
await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
await page.waitForSelector('[data-testid="rt-sections"]', { timeout: 8000 });
await page.getByRole('button', { name: '发布' }).first().click();
await page.waitForSelector('[data-testid="rt-publish-desc"]', { timeout: 6000 });
await page.waitForTimeout(800); // 等淡入完成
const st = await page.evaluate(() => {
  const d = document.querySelector('[data-testid="rt-publish-desc"]');
  const c = document.querySelector('[data-testid="rt-publish-confirm"]');
  const r = d?.getBoundingClientRect();
  return { desc: !!d, confirm: !!c, rect: r ? { x: r.x, y: r.y, w: r.width, h: r.height } : null, opacity: d ? getComputedStyle(d.closest('.fc-dialog, .el-dialog, .el-overlay') || d).opacity : null };
});
log(`[pub] ${JSON.stringify(st)}`);
await page.screenshot({ path: OUT + '/12-publish-dialog.png' });
// 填一段说明再取消（不发布）
await page.fill('[data-testid="rt-publish-desc"]', 'e2e blb3 presence probe - NOT published').catch(() => {});
await page.waitForTimeout(300);
await page.screenshot({ path: OUT + '/12b-publish-desc-filled.png' });
await page.getByRole('button', { name: '取消' }).first().click({ timeout: 4000 });
await page.waitForTimeout(800);
const gone = await page.evaluate(() => {
  const d = document.querySelector('[data-testid="rt-publish-desc"]');
  if (!d) return true;
  const r = d.getBoundingClientRect();
  return r.width === 0 || r.height === 0 || getComputedStyle(d).visibility === 'hidden';
});
log(`[pub] cancelled/closed=${gone}`);
await page.screenshot({ path: OUT + '/12c-publish-cancelled.png' });
logf.end();
await browser.close();
process.exit(0);
