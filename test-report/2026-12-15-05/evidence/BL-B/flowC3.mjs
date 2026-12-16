// flowC3：拖远 svc → 15 悬停断边（重试）→ 删除 svc → 终态核对
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress2/BL-B';
const log = (...a) => { const s = a.join(' '); console.log(s); fs.appendFileSync(OUT + '/flowC3.log', s + '\n'); };
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
let condDeleted = false;
page.on('response', async (r) => {
  if (/conditions/.test(r.url()) && r.request().method() === 'DELETE') {
    let body = '';
    try { body = (await r.text()).slice(0, 160); } catch {}
    log(`[cond-del] ${r.status()} ${body}`); condDeleted = true;
  }
  if (r.request().method() === 'DELETE' && /\/v1\/routes\//.test(r.url())) {
    let body = '';
    try { body = (await r.text()).slice(0, 160); } catch {}
    log(`[route-del] ${r.status()} ${body.slice(0, 120)}`);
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
    text: (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 60),
    style: el.getAttribute('style') || ''
  })));
const parsePos = (style) => {
  const l = /(?:^|;)\s*left:\s*(-?[\d.]+)px/.exec(style || '');
  const t = /(?:^|;)\s*top:\s*(-?[\d.]+)px/.exec(style || '');
  return l && t ? { x: parseFloat(l[1]), y: parseFloat(t[1]) } : null;
};
const svc = (await nodeInfos()).find((x) => x.text.includes('e2e_blb2_svc'));
if (!svc) { log('[FATAL] svc 不在画布'); await browser.close(); process.exit(2); }
const svcId = svc.tid.replace('topo-node-backend-', '');

// ── 拖远 svc（向下 260px，进入画布空白区）──
const el = page.locator(`[data-testid="${svc.tid}"]`);
let b = await el.boundingBox();
const gx = b.x + b.width / 2, gy = b.y + 10;
await page.mouse.move(gx, gy);
await page.mouse.down();
for (let s = 1; s <= 10; s++) {
  await page.mouse.move(gx + 10 * s / 10, gy + 260 * s / 10);
  await page.evaluate(() => {});
  await page.waitForTimeout(45);
}
await page.mouse.up();
await page.waitForTimeout(2000);
const posNew = parsePos((await nodeInfos()).find((x) => x.tid === svc.tid).style);
log(`[move-away] posNew=${JSON.stringify(posNew)}`);
await page.mouse.move(5, 5);
await page.waitForTimeout(400);

// ── 15 悬停断边（重试 3 次）──
let step15ok = false;
for (let attempt = 1; attempt <= 3 && !step15ok; attempt++) {
  const edgeSel = `[data-testid="topo-edge--201-${svcId}"]`;
  const edge = page.locator(edgeSel);
  const eb = await edge.boundingBox().catch(() => null);
  if (!eb) { log(`[15-a${attempt}] 边框 null`); break; }
  // 取边的可视中点：直接用包围盒中点
  const mx = eb.x + eb.width / 2, my = eb.y + eb.height / 2;
  await page.mouse.move(mx, my);
  await page.waitForTimeout(600);
  const delSel = `[data-testid="topo-edge-del--201-${svcId}"]`;
  const del = page.locator(delSel);
  const delVisible = await del.isVisible().catch(() => false);
  const db = delVisible ? await del.boundingBox().catch(() => null) : null;
  log(`[15-a${attempt}] edgeBox=${JSON.stringify({ x: eb.x, y: eb.y, w: eb.width, h: eb.height })} mid=(${mx.toFixed(0)},${my.toFixed(0)}) delVisible=${delVisible} delBox=${JSON.stringify(db)}`);
  await page.screenshot({ path: `${OUT}/15-edge-del-hover-a${attempt}.png`, clip: { x: Math.max(0, eb.x - 60), y: Math.max(0, eb.y - 60), width: Math.min(1300, eb.width + 120), height: eb.height + 120 } });
  if (!delVisible || !db) { log(`[15-a${attempt}] 无 × 可点`); continue; }
  // 点 ×：若被遮挡，试 force
  const hit = await page.evaluate(({ x, y }) => {
    const e = document.elementFromPoint(x, y);
    return e ? `${e.tagName}.${(e.getAttribute('class') || '').slice(0, 40)}[tid=${(e.getAttribute('data-testid') || '').slice(0, 44)}]` : 'null';
  }, { x: db.x + db.width / 2, y: db.y + db.height / 2 });
  log(`[15-a${attempt}] × 中心元素=${hit}`);
  await del.click({ force: hit.includes('topo-edge-del') ? false : true, timeout: 8000 }).catch((e) => log(`[15-a${attempt}] click fail ${String(e).slice(0, 140)}`));
  await page.waitForTimeout(2500);
  const edgeGone = (await edge.count()) === 0;
  log(`[15-a${attempt}] edgeGone=${edgeGone} condDeleted=${condDeleted}`);
  if (edgeGone && condDeleted) {
    step15ok = true;
    await page.mouse.move(5, 5);
    await page.screenshot({ path: `${OUT}/16-edge-disconnect.png` });
  }
  await page.waitForTimeout(800);
}
log(`[15] 最终 ok=${step15ok}`);

// ── 删除 svc（确认框）──
if (step15ok) {
  const n = (await nodeInfos()).find((x) => x.tid === svc.tid);
  if (n) {
    const b2 = await page.locator(`[data-testid="${svc.tid}"]`).boundingBox();
    await page.mouse.click(b2.x + b2.width / 2, b2.y + b2.height / 2);
    await page.waitForTimeout(1000);
    await page.locator('[data-testid="rt-act-delete"]').click({ timeout: 6000 });
    await page.waitForTimeout(900);
    await page.getByRole('button', { name: '确认', exact: true }).first().click({ timeout: 5000 });
    await page.waitForTimeout(2000);
    const gone = ((await nodeInfos()).find((x) => x.tid === svc.tid)) == null;
    log(`[del-svc] gone=${gone}`);
    await page.waitForTimeout(6000);
  }
}
// ── 终态：自动排版还原布局 ──
const auto = page.locator('[data-testid="topo-auto-layout"]');
if (await auto.isEnabled().catch(() => false)) {
  await auto.click();
  await page.waitForTimeout(2500);
  log('[restore] 自动排版已执行');
}
log('[end] flowC3 完');
await browser.close();
process.exit(0);
