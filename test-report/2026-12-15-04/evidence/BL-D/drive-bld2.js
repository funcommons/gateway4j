/* BL-D part 2: delete leftover groovy plugin + shared chain panel ops (enable cache, reorder, placement config). */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress/BL-D';
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [] };

function gwLogSnapshot() {
  const lines = fs.readFileSync(GWLOG, 'utf8').split('\n');
  return { total: lines.length, loadedCount: lines.filter((l) => l.includes('Config loaded')).length };
}
function gwLogNewLoaded(before) {
  const lines = fs.readFileSync(GWLOG, 'utf8').split('\n');
  const fresh = lines.slice(before.total).filter((l) => l.includes('Config loaded'));
  return fresh.map((l) => l.slice(l.indexOf('Config loaded'), l.indexOf('Config loaded') + 220));
}

(async () => {
  const browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, storageState: `${DIR}/state.json` });
  const page = await context.newPage();
  page.on('pageerror', (e) => report.pageErrors.push(String(e).slice(0, 300)));
  page.on('console', (m) => { if (m.type() === 'error') report.consoleErrors.push(m.text().slice(0, 300)); });
  page.on('response', (r) => {
    if (r.status() >= 400) report.badResponses.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 160)}`);
  });

  const step = (name, ok, extra) => { report.steps.push({ name, ok, extra: extra || '' }); console.log(`${ok ? 'OK ' : 'FAIL'} ${name} ${extra || ''}`); };
  const shot = (n) => page.screenshot({ path: `${DIR}/${n}.png`, fullPage: false });
  const t = (tid) => page.locator(`[data-testid="${tid}"]`);
  const any = (sel) => page.locator(sel);
  const sleep = (ms) => page.waitForTimeout(ms);

  async function confirmDialog() {
    const btn = page.locator('.fc-confirm-dialog button:has-text("确认")').last();
    await btn.waitFor({ state: 'visible', timeout: 8000 });
    await btn.click();
  }

  async function dragCard(srcTid, dstTid, midShot) {
    const src = t(srcTid); const dst = t(dstTid);
    await src.scrollIntoViewIfNeeded(); await dst.scrollIntoViewIfNeeded();
    const sb = await src.boundingBox(); const db = await dst.boundingBox();
    if (!sb || !db) throw new Error(`no bbox ${srcTid}/${dstTid}`);
    await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
    await page.mouse.down();
    const steps = 10;
    for (let i = 1; i <= steps; i++) {
      const x = sb.x + sb.width / 2 + ((db.x + db.width / 2) - (sb.x + sb.width / 2)) * (i / steps);
      const y = sb.y + sb.height / 2 + ((db.y + db.height / 2) - (sb.y + sb.height / 2)) * (i / steps);
      await page.mouse.move(x, y);
      await sleep(40);
    }
    if (midShot) {
      try { await page.screenshot({ path: `${DIR}/${midShot}.png`, clip: { x: Math.min(sb.x, db.x) - 40, y: Math.max(0, Math.min(sb.y, db.y) - 30), width: 640, height: Math.abs(db.y - sb.y) + 160 } }); } catch {}
    }
    await page.mouse.up();
    await sleep(700);
  }

  async function cardOrder(pfx) {
    return page.evaluate((p) => Array.from(document.querySelectorAll(`[data-testid^="${p}-card-"]`)).map((el) => el.getAttribute('data-testid')), pfx);
  }

  // ── A. delete leftover groovy plugin from crashed part1 run ───────────
  await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
  const leftover = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' });
  if (await leftover.count() > 0) {
    const tid = await leftover.first().getAttribute('data-testid');
    const rid = tid.replace('plg-row-', '');
    await t(`plg-act-delete-${rid}`).click();
    await confirmDialog();
    await sleep(1200);
  }
  const goneCnt = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' }).count();
  step('07 delete groovy (cleaned from part1)', goneCnt === 0, `remaining=${goneCnt}`);

  // ── B. shared chain panel: open ───────────────────────────────────────
  const logBefore = gwLogSnapshot();
  await t('plg-open-shared').click();
  await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
  await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
  await sleep(800);
  const cards = await cardOrder('scp');
  const cardCount = cards.length;
  await shot('08a-shared-panel');
  step('08a shared panel opened', cardCount === 9, `cards=${cardCount} order=${cards.map((c) => c.replace('scp-card-', '')).join(',')}`);

  // ── C. enable cache via switch ────────────────────────────────────────
  const sw = t('scp-switch--2');
  step('08b cache switch present', await sw.count() === 1, '');
  await sw.click();
  await sleep(1500);
  const cacheState = await t('scp-card-2').getAttribute('data-state');
  const afterEnable = gwLogNewLoaded(logBefore);
  await shot('08-shared-enable');
  step('08 enable cache', cacheState === 'enabled', `card2 state=${cacheState} gwlog=${afterEnable.length} new lines`);

  // ── D. disable cache back (confirm dialog) ────────────────────────────
  const logAfterEnable = gwLogSnapshot();
  await t('scp-switch--2').click();
  await confirmDialog();
  await sleep(1500);
  const cacheState2 = await t('scp-card-2').getAttribute('data-state');
  const afterDisable = gwLogNewLoaded(logAfterEnable);
  await shot('08c-shared-disable-restore');
  step('08c disable cache restored', cacheState2 === 'disabled', `card2 state=${cacheState2} gwlog=${afterDisable.length} new lines`);

  fs.writeFileSync(`${DIR}/sharedchain-log.txt`, [
    `# gateway-9300.log new "Config loaded" lines during BL-D shared-chain ops`,
    `# enable cache (${new Date().toISOString()}):`,
    ...afterEnable.map((l) => 'ENABLE  ' + l),
    `# disable cache:`,
    ...afterDisable.map((l) => 'DISABLE ' + l)
  ].join('\n'));

  // ── E. reorder: drag watermark (scp-card-8) to before logging (scp-card-5) ──
  const before = await cardOrder('scp');
  await dragCard('scp-card-8', 'scp-card-5', '09a-shared-mid-drag');
  let after = await cardOrder('scp');
  let reordered = JSON.stringify(before) !== JSON.stringify(after) && after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
  if (!reordered) {
    step('09 drag try1', false, 'retrying with dragTo');
    await any('[data-testid="scp-card-8"]').dragTo(any('[data-testid="scp-card-5"]'));
    await sleep(800);
    after = await cardOrder('scp');
    reordered = after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
  }
  await shot('09-shared-reorder');
  step('09 reorder watermark before logging', reordered, `order=${after.map((c) => c.replace('scp-card-', '')).join(',')}`);
  fs.writeFileSync(`${DIR}/reorder-dom.txt`, `before=${before.join(',')}\nafter=${after.join(',')}\n`);

  // ── F. placement config on logging (binding 5): add override then clear ──
  await t('scp-placecfg-5').click();
  await page.waitForSelector('[data-testid="scp-placecfg-dialog"]', { timeout: 8000 });
  await sleep(500);
  const modeFormVisible = await t('scp-placecfg-mode-form').isVisible().catch(() => false);
  const modeJsonVisible = await t('scp-placecfg-mode-json').isVisible().catch(() => false);
  let jsonMode = false;
  if (modeJsonVisible) { await t('scp-placecfg-mode-json').click(); await sleep(400); jsonMode = true; }
  const inputT = t('scp-placecfg-input');
  const isTextarea = await inputT.evaluate((el) => el.tagName === 'TEXTAREA').catch(() => false);
  if (isTextarea) await inputT.fill('{"logRequestBody": true}');
  else await inputT.click().then(() => page.keyboard.type(''));
  await shot('11a-placement-config-filled');
  await t('scp-placecfg-save').click();
  await sleep(1200);
  const effective1 = await t('scp-placecfg-effective').textContent().catch(() => '');
  const err1 = await t('scp-placecfg-error').textContent().catch(() => '');
  await shot('11-placement-config');
  step('11 placement config saved on logging', !err1 && (effective1 || '').includes('logRequestBody'), `effective="${(effective1 || '').trim().slice(0, 120)}" err="${(err1 || '').trim()}"`);

  // restore to empty
  await inputT.fill('');
  await sleep(200);
  await t('scp-placecfg-save').click();
  await sleep(1200);
  const effective2 = await t('scp-placecfg-effective').textContent().catch(() => '');
  await shot('11b-placement-restored');
  step('11b placement config restored to {}', (effective2 || '').trim() === '{}' || (effective2 || '').trim() === '', `effective="${(effective2 || '').trim().slice(0, 80)}"`);
  await t('scp-placecfg-cancel').click();
  await sleep(400);

  fs.writeFileSync(`${DIR}/steps2.json`, JSON.stringify(report, null, 2));
  console.log('PART2 DONE');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/steps2.json`, JSON.stringify(report, null, 2)); process.exit(1); });
