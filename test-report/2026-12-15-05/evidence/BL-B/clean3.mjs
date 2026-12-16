import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress2/BL-B';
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

for (const name of ['e2e_blb2_svc', 'e2e_blb2_imp', 'e2e_blb2_api.example.com']) {
  const n = (await nodeInfos()).find((x) => x.text.includes(name));
  if (!n) { log(`[clean] ${name} 不在画布（可能已删）`); continue; }
  const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForTimeout(1000);
  await page.locator('[data-testid="rt-act-delete"]').click({ timeout: 6000 }).catch((e) => log(`[clean] ${name} delclick fail ${String(e).slice(0, 120)}`));
  await page.waitForTimeout(900);
  // 抓可见弹窗
  const dlg = await page.evaluate(() => {
    const vis = Array.from(document.querySelectorAll('.el-overlay')).filter((o) => getComputedStyle(o).display !== 'none');
    return vis.map((o) => ({
      text: (o.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 200),
      buttons: Array.from(o.querySelectorAll('button')).map((x) => (x.textContent || '').trim())
    }));
  });
  log(`[clean] ${name} 弹窗=${JSON.stringify(dlg)}`);
  if (dlg.length) await page.screenshot({ path: `${OUT}/clean-confirm-${name.replace(/[^\w.-]/g, '_')}.png` });
  // 确认（优先“删除”主按钮 / el-message-box 确认）
  const confirm = page.locator('.el-message-box__btns button.el-button--primary, .el-overlay:not([style*="display: none"]) button.el-button--primary').last();
  if (await confirm.count()) {
    await confirm.click({ timeout: 5000 }).catch((e) => log(`[clean] ${name} confirm fail ${String(e).slice(0, 120)}`));
    log(`[clean] ${name} 已点确认`);
  }
  await page.waitForTimeout(1500);
  const gone = ((await nodeInfos()).find((x) => x.tid === n.tid)) == null;
  log(`[clean] ${name} gone=${gone}`);
  await page.waitForTimeout(6000); // 真删窗口
}
log('[clean] 剩余=' + JSON.stringify((await nodeInfos()).filter((x) => x.text.includes('e2e_blb2')).map((x) => x.tid)));
await browser.close();
process.exit(0);
