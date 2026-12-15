/* BL-D plugin management & plugin chain regression driver.
 * Read-only intent on data: only safe toggles (cache), temporary groovy plugin, restorable reorder/override.
 * Screenshots -> /tmp/gw4j-regress/BL-D/*.png ; steps JSON -> steps.json
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress/BL-D';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [], logins: 0 };

(async () => {
  const browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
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
      try { await page.screenshot({ path: `${DIR}/${midShot}.png`, clip: { x: Math.min(sb.x, db.x) - 30, y: Math.max(0, Math.min(sb.y, db.y) - 30), width: 620, height: Math.abs(db.y - sb.y) + 140 } }); } catch {}
    }
    await page.mouse.up();
    await sleep(600);
  }

  async function cardOrder(pfx) {
    return page.evaluate((p) => Array.from(document.querySelectorAll(`[data-testid^="${p}-card-"]`)).map((el) => el.getAttribute('data-testid')), pfx);
  }

  // ── 0. login once ──────────────────────────────────────────────────────
  await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('input[type="password"]', { timeout: 20000 });
  await page.locator('input').nth(0).fill('admin');
  await page.locator('input[type="password"]').fill('admin123');
  await page.locator('button').filter({ hasText: /登录|登入/ }).first().click();
  try {
    await page.waitForSelector('[data-testid^="topo-node-"]', { timeout: 25000 });
    if (!page.url().includes('/login')) { report.logins++; }
    step('login', !page.url().includes('/login'), page.url());
  } catch (e) { step('login', false, String(e).slice(0, 120)); }
  await context.storageState({ path: `${DIR}/state.json` });

  // ── 1. list page + footer ─────────────────────────────────────────────
  await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
  await sleep(700);
  const rowCount0 = await any('[data-testid^="plg-row-"]').count();
  const footerTotal = await t('plg-pagination').textContent().catch(() => '');
  await shot('01-list');
  step('01 list rendered', rowCount0 > 0, `rows=${rowCount0} footer="${(footerTotal || '').trim().slice(0, 40)}"`);

  // ── 2/3/4. filters ────────────────────────────────────────────────────
  async function pickSeg(tid, label) {
    await t(tid).locator('button', { hasText: label }).first().click();
    await sleep(900);
  }
  async function resetFilters() {
    await pickSeg('plg-f-type', '全部'); await pickSeg('plg-f-status', '全部'); await pickSeg('plg-f-placement', '全部');
  }
  await pickSeg('plg-f-type', '内置');
  const nType = await any('[data-testid^="plg-row-"]').count();
  await shot('02-filter-type');
  step('02 filter type=BUILTIN', nType === 9, `rows=${nType} (expect 9 builtin)`);

  await pickSeg('plg-f-type', '全部');
  await pickSeg('plg-f-status', '已启用');
  const nEnabled = await any('[data-testid^="plg-row-"]').count();
  const enabledNames = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid^="plg-name-"]')).map((e) => e.textContent.trim()));
  await shot('03-filter-status');
  step('03 filter status=ENABLED', nEnabled === 3, `rows=${nEnabled} names=${enabledNames.join(',')}`);

  await pickSeg('plg-f-status', '全部');
  await pickSeg('plg-f-placement', '在共享段');
  const nShared = await any('[data-testid^="plg-row-"]').count();
  await shot('04-filter-placement');
  step('04 filter placement=SHARED', nShared === 9, `rows=${nShared} (expect 9 all in shared chain)`);
  await resetFilters();

  // ── 5. create groovy plugin ───────────────────────────────────────────
  await page.goto(BASE + '/v2/plugins/editor/new', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('[data-testid="ped-f-name"]', { timeout: 15000 });
  await t('ped-f-name').fill('e2e_bld_groovy');
  await t('ped-f-plugin-id').fill('e2e_bld_groovy');
  await t('ped-f-type').locator('button', { hasText: 'Groovy' }).first().click();
  await sleep(500);
  const scriptVisible = await t('ped-f-script').isVisible().catch(() => false);
  await t('ped-f-script').fill('return chain.execute(exchange)');
  await shot('05a-create-groovy-form');
  await t('ped-save').click();
  let created = false, newRowId = null;
  try {
    await page.waitForURL('**/v2/plugins', { timeout: 15000 });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    created = true;
  } catch (e) { step('05 create groovy: redirect', false, page.url() + ' err=' + String(e).slice(0, 100)); }
  if (created) {
    await sleep(600);
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' });
    const cnt = await row.count();
    if (cnt > 0) {
      const tid = await row.first().getAttribute('data-testid');
      newRowId = tid.replace('plg-row-', '');
    }
    await shot('05-create-groovy');
    step('05 create groovy + listed', newRowId != null, `rowId=${newRowId}`);
  }

  // ── 6. edit groovy plugin (change remark) ─────────────────────────────
  if (newRowId) {
    await t(`plg-act-edit-${newRowId}`).click();
    await page.waitForSelector('[data-testid="ped-f-remark"]', { timeout: 15000 });
    await sleep(500);
    await t('ped-f-remark').fill('BL-D 回归临时插件');
    await t('ped-save').click();
    let editOk = true;
    try { await page.waitForSelector('[data-testid="ped-f-remark"]', { state: 'visible', timeout: 8000 }); await sleep(1200); } catch { editOk = false; }
    const remarkVal = await t('ped-f-remark').inputValue().catch(() => '');
    await shot('06-edit');
    step('06 edit remark saved', editOk && remarkVal.includes('BL-D'), `remark="${remarkVal}" url=${page.url()}`);

    // ── 7. delete groovy plugin (NOT enabled at any point) ───────────────
    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t(`plg-act-delete-${newRowId}`).click();
    await confirmDialog();
    await sleep(1200);
    const goneCnt = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' }).count();
    await shot('07-delete-groovy');
    step('07 delete groovy', goneCnt === 0, `remaining=${goneCnt}`);
  }

  fs.writeFileSync(`${DIR}/steps.json`, JSON.stringify(report, null, 2));
  console.log('PART1 DONE');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/steps.json`, JSON.stringify(report, null, 2)); process.exit(1); });
