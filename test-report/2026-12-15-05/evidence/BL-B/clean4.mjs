import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
const log = (...a) => console.log(...a);
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
page.on('response', async (r) => {
  if (r.request().method() === 'DELETE' || /\/delete/.test(r.url())) {
    let body = '';
    try { body = (await r.text()).slice(0, 220); } catch {}
    log(`[del-resp] ${r.request().method()} ${r.status()} ${r.url().slice(0, 110)} ${body}`);
  }
});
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
const nodeInfos = () => page.evaluate(() =>
  Array.from(document.querySelectorAll('.topo-node')).map((el) => ({
    tid: el.getAttribute('data-testid') || '',
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60)
  })));
// 先处理可能已开的确认框
const dismissConfirm = async () => {
  const vis = await page.evaluate(() => Array.from(document.querySelectorAll('.el-overlay')).some((o) => getComputedStyle(o).display !== 'none' && /确认删除/.test(o.textContent || '')));
  if (vis) {
    await page.getByRole('button', { name: '确认', exact: true }).first().click({ timeout: 4000 }).catch(() => {});
    await page.waitForTimeout(1500);
    return true;
  }
  return false;
};
for (const name of ['e2e_blb2_svc', 'e2e_blb2_imp', 'e2e_blb2_api.example.com']) {
  await dismissConfirm();
  const n = (await nodeInfos()).find((x) => x.text.includes(name));
  if (!n) { log(`[clean] ${name} 已不在画布`); continue; }
  const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForTimeout(1000);
  const ok = await page.locator('[data-testid="rt-act-delete"]').click({ timeout: 6000 }).then(() => true).catch(() => false);
  if (!ok) { log(`[clean] ${name} delclick 失败`); continue; }
  await page.waitForTimeout(900);
  const confirmed = await dismissConfirm();
  log(`[clean] ${name} 确认框弹出并确认=${confirmed}`);
  await page.waitForTimeout(1800);
  const gone = ((await nodeInfos()).find((x) => x.tid === n.tid)) == null;
  log(`[clean] ${name} gone=${gone}`);
  await page.waitForTimeout(6000);
}
await dismissConfirm();
log('[clean] 剩余=' + JSON.stringify((await nodeInfos()).filter((x) => x.text.includes('e2e_blb2')).map((x) => x.tid)));
await browser.close();
process.exit(0);
