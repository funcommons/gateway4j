// R4 S10 重跑：干净地验证 悬停断边（前一轮边在 S3-obs 被误点删除）。新建 e2e_blb4_svc2 → 连线 → 悬停× → 断开 → 删节点。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress4/BL-B';
const logf = fs.createWriteStream(OUT + '/s10r.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const condPosts = []; const dels = [];
const nodeInfos = (page) => page.evaluate(() =>
  Array.from(document.querySelectorAll('.topo-node')).map((el) => ({
    tid: el.getAttribute('data-testid') || '',
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60)
  })));
const findNode = async (page, sub) => (await nodeInfos(page)).find((n) => n.text.toLowerCase().includes(sub.toLowerCase()));
const waitCanvas = async (page, timeoutMs = 25000) => {
  const t0 = Date.now();
  while (Date.now() - t0 < timeoutMs) {
    const st = await page.evaluate(() => ({ n: document.querySelectorAll('.topo-node').length, sk: !!document.querySelector('[data-testid="rt-skeleton"]') })).catch(() => null);
    if (st && st.n > 0 && !st.sk) return true;
    await page.waitForTimeout(250);
  }
  return false;
};
const zoomText = (page) => page.evaluate(() => document.querySelector('[data-testid="topo-zoom-level"]')?.textContent?.trim() || null);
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

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
page.on('response', (r) => {
  const u = r.url();
  if (/\/conditions/.test(u) && r.request().method() === 'POST') { let b = ''; try { b = r.body().slice(0, 300); } catch {} condPosts.push({ s: r.status(), b }); log(`[cond-post] ${r.status()} ${b.slice(0, 220)}`); }
  if (/\/conditions\/\d+/.test(u) && r.request().method() === 'DELETE') { dels.push({ s: r.status(), u: u.slice(0, 120) }); log(`[cond-del] ${r.status()} ${u.slice(0, 110)}`); }
  if (r.status() >= 400) log(`[http4] ${r.status()} ${r.request().method()} ${u.slice(0, 120)}`);
});
let loginCount = 0;
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1500);
if (page.url().includes('/login')) {
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForURL(/v2/, { timeout: 25000 }).catch(() => {});
  loginCount++;
}
log(`[login] count=${loginCount}`);
await waitCanvas(page);
await waitLayoutStable(page);

// 1) 新建 e2e_blb4_svc2（无 path，与主流程一致）
await page.click('[data-testid="rt-create-service"]');
await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 10000 });
await page.fill('[data-testid="rcd-upstream"]', 'http://localhost:8899').catch(() => {});
await page.fill('[data-testid="rcd-name"]', 'e2e_blb4_svc2').catch(() => {});
await page.click('[data-testid="rcd-submit"]');
await page.waitForFunction(() => Array.from(document.querySelectorAll('.topo-node')).some((el) => (el.textContent || '').includes('e2e_blb4_svc2')), null, { timeout: 20000 });
const svc = await findNode(page, 'e2e_blb4_svc2');
log(`[create] svc2 tid=${svc.tid}`);
await page.mouse.click(200, 950);
await waitLayoutStable(page);
const svcId = svc.tid.replace('topo-node-backend-', '');

// 2) 连线 /api/user → svc2
let edgeTid = null;
{
  const src = await findNode(page, '/api/user');
  const pb = await page.locator(`[data-testid="topo-port-out-${src.tid.replace('topo-node-', '')}"]`).boundingBox();
  const tb = await page.locator(`[data-testid="${svc.tid}"]`).boundingBox();
  const px = pb.x + pb.width / 2, py = pb.y + pb.height / 2, tx = tb.x + tb.width / 2, ty = tb.y + tb.height / 2;
  await page.mouse.move(px, py); await page.waitForTimeout(200);
  const pb2 = await page.locator(`[data-testid="topo-port-out-${src.tid.replace('topo-node-', '')}"]`).boundingBox();
  const drift = Math.abs(pb2.x - pb.x) + Math.abs(pb2.y - pb.y);
  log(`[connect] drift=${drift.toFixed(1)}px`);
  await page.mouse.down(); await page.waitForTimeout(150);
  await page.mouse.move(px + (tx - px) * 0.35, py + (ty - py) * 0.35); await page.waitForTimeout(120);
  const preview = await page.evaluate(() => !!document.querySelector('.topo-connect-preview'));
  log(`[connect] preview=${preview}`);
  for (let s = 4; s <= 12; s++) { await page.mouse.move(px + (tx - px) * s / 12, py + (ty - py) * s / 12); await page.waitForTimeout(45); }
  await page.mouse.up();
  await page.waitForFunction((id) => Array.from(document.querySelectorAll('[data-testid^="topo-edge-"]')).some((el) => (el.getAttribute('data-testid') || '').endsWith('-' + id)), svcId, { timeout: 15000 });
  edgeTid = `topo-edge--201-${svcId}`;
  log(`[connect] OK edge=${edgeTid}`);
  await page.screenshot({ path: OUT + '/s10r-connect.png' });
}

// 3) S10：悬停边中点 → × 出现 → 点击 → 边消失
const edge = page.locator(`[data-testid="${edgeTid}"]`);
const eb = await edge.boundingBox();
const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
await page.mouse.move(mx, my);
await page.waitForTimeout(500);
const delTid = `topo-edge-del--201-${svcId}`;
const delVisible = await page.locator(`[data-testid="${delTid}"]`).isVisible().catch(() => false);
await page.screenshot({ path: OUT + '/16-edge-del-hover.png', clip: { x: Math.max(0, eb.x - 80), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 160), height: eb.height + 120 } });
log(`[S10] hover mid=(${mx.toFixed(0)},${my.toFixed(0)}) delVisible=${delVisible}`);
if (!delVisible) { log('[S10] FAIL 无删除×'); process.exit(1); }
await page.locator(`[data-testid="${delTid}"]`).click();
await page.waitForTimeout(2500);
const edgeGone = (await edge.count()) === 0;
log(`[S10] edgeGone=${edgeGone} condDeletes=${dels.length}`);
await page.mouse.move(5, 5);
await page.screenshot({ path: OUT + '/17-edge-disconnect.png' });

// 4) 删除 svc2
{
  const n = await findNode(page, 'e2e_blb4_svc2');
  const b = await page.locator(`[data-testid="${n.tid}"]`).boundingBox();
  await page.mouse.click(b.x + b.width / 2, b.y + b.height / 2);
  await page.waitForTimeout(1000);
  const btn = page.locator('[data-testid="rt-act-delete"]');
  await btn.click({ force: true, timeout: 5000 }).catch(() => {});
  await page.waitForTimeout(1200);
  const confirmBtn = page.getByRole('button', { name: /确认删除|确 定|确认/ }).last();
  if (await confirmBtn.isVisible().catch(() => false)) await confirmBtn.click({ timeout: 3000 }).catch(() => {});
  await page.waitForTimeout(1500);
  const gone = !(await findNode(page, 'e2e_blb4_svc2'));
  log(`[clean] svc2 deleted=${gone}`);
  await page.waitForTimeout(5500);
}
log('[done] s10r 完');
logf.end();
await browser.close();
process.exit(edgeGone && dels.length > 0 ? 0 : 1);
