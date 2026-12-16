// 清理2：诊断式删除 e2e_blb2_*（先诊断按钮状态再点）
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress2/BL-B';
const logf = fs.createWriteStream(OUT + '/clean2.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
const delReqs = [];
page.on('request', (r) => { if (/\/v1\/routes/.test(r.url()) && r.method() !== 'GET') delReqs.push(`${r.method()} ${r.url().slice(0, 120)}`); });
page.on('response', async (r) => {
  if (/\/v1\/routes\/(delete|remove)|DELETE/.test(r.url()) || r.request().method() === 'DELETE') {
    let body = '';
    try { body = (await r.text()).slice(0, 250); } catch {}
    log(`[del-resp] ${r.status()} ${r.url().slice(0, 110)} ${body}`);
  }
});

await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/topology|v2/, { timeout: 25000 });
  log('[auth] 已登录');
}
for (let i = 0; i < 40; i++) {
  const n = await page.evaluate(() => document.querySelectorAll('.topo-node').length).catch(() => 0);
  if (n > 0) break;
  await page.waitForTimeout(250);
}
log(`[canvas] nodes=${await page.evaluate(() => document.querySelectorAll('.topo-node').length)}`);

const nodeInfos = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.topo-node')).map((el) => ({
    tid: el.getAttribute('data-testid') || '',
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60)
  })));

for (const name of ['e2e_blb2_svc', 'e2e_blb2_imp', 'e2e_blb2_api.example.com']) {
  const n = (await nodeInfos(page)).find((x) => x.text.includes(name));
  if (!n) { log(`[clean] ${name} 不在画布`); continue; }
  const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
  log(`[clean] ${name} box=${JSON.stringify(b)}`);
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForTimeout(1200);
  const secOpen = await page.evaluate(() => !!document.querySelector('[data-testid="rt-sections"]'));
  log(`[clean] ${name} inspector=${secOpen}`);
  if (!secOpen) { log(`[clean] ${name} 未选中，跳过`); continue; }
  const btn = page.locator('[data-testid="rt-act-delete"]');
  const st = { visible: await btn.isVisible().catch(() => false), enabled: await btn.isEnabled().catch(() => false), box: await btn.boundingBox().catch(() => null) };
  log(`[clean] ${name} 删除按钮=${JSON.stringify(st)}`);
  // 诊断：按钮中心点元素归属
  if (st.box) {
    const hit = await page.evaluate(({ x, y }) => {
      const el = document.elementFromPoint(x, y);
      return el ? `${el.tagName}.${(el.getAttribute('class') || '').slice(0, 50)}[testid=${(el.getAttribute('data-testid') || '').slice(0, 30)}]` : 'null';
    }, { x: st.box.x + st.box.width / 2, y: st.box.y + st.box.height / 2 });
    log(`[clean] ${name} 按钮中心元素=${hit}`);
  }
  if (st.visible && st.enabled) {
    await btn.click({ force: true, timeout: 5000 }).catch((e) => log(`[clean] ${name} click fail ${String(e).slice(0, 120)}`));
    await page.waitForTimeout(1500);
    const gone = (await page.locator(`[data-testid="${n.tid}"]`).count()) === 0;
    const undoBar = await page.evaluate(() => !!document.querySelector('[data-testid="rt-undo-bar"]'));
    log(`[clean] ${name} clicked → gone=${gone} undoBar=${undoBar}`);
    await page.waitForTimeout(6000); // 等真删
    log(`[clean] ${name} 真删等待完毕 reqs=${delReqs.length}`);
  } else {
    log(`[clean] ${name} 按钮不可用，跳过`);
  }
}
// 若还剩，列画布节点给人工核对
const left = (await nodeInfos(page)).filter((x) => x.text.includes('e2e_blb2')).map((x) => x.tid);
log(`[clean] 剩余 e2e_blb2 节点=${JSON.stringify(left)}`);
logf.end();
await browser.close();
process.exit(0);
