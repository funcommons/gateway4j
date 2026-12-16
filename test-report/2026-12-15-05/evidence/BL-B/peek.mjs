import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/topology|v2/, { timeout: 25000 });
}
for (let i = 0; i < 40; i++) {
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => 0);
  if (n > 0) break;
  await page.waitForTimeout(250);
}
await page.waitForTimeout(1000);
const overlays = await page.evaluate(() => Array.from(document.querySelectorAll('.el-overlay')).map((o) => ({
  display: getComputedStyle(o).display, pointerEvents: getComputedStyle(o).pointerEvents,
  dialog: o.querySelector('.el-overlay-dialog') ? 'yes' : 'no',
  visibleText: (o.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 120)
})));
console.log(JSON.stringify(overlays, null, 1));
await page.screenshot({ path: '/tmp/gw4j-regress2/BL-B/peek-state.png' });
await browser.close();
