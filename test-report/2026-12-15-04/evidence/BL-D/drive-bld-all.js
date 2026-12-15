/* BL-D all-in-one driver: single login, phase-level try/catch.
 * Phases: list+filters (01-04), groovy create/edit/delete (05-07),
 * shared chain (08-11), route segment (12,13,15,16,14), editor 404 (17).
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress/BL-D';
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [], logins: 0 };

function gwLogSnapshot() {
  const lines = fs.readFileSync(GWLOG, 'utf8').split('\n');
  return { total: lines.length };
}
function gwLogNewLoaded(before) {
  const lines = fs.readFileSync(GWLOG, 'utf8').split('\n');
  return lines.slice(before.total).filter((l) => l.includes('Config loaded'))
    .map((l) => l.slice(l.indexOf('Config loaded'), l.indexOf('Config loaded') + 220));
}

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
  const shot = (n) => page.screenshot({ path: `${DIR}/${n}.png`, fullPage: false }).catch(() => {});
  const t = (tid) => page.locator(`[data-testid="${tid}"]`);
  const any = (sel) => page.locator(sel);
  const sleep = (ms) => page.waitForTimeout(ms);
  const DONE = [];
  const phase = async (name, fn) => {
    if (DONE.includes(name)) return;
    try { await fn(); DONE.push(name); } catch (e) { step(name, false, 'PHASE-ERR ' + String(e).slice(0, 160)); }
  };

  async function confirmDialog() {
    const btn = page.locator('.fc-confirm-dialog button:has-text("确认")').last();
    await btn.waitFor({ state: 'visible', timeout: 8000 });
    await btn.click();
  }
  async function ensureLoggedIn() {
    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    const pw = page.locator('input[type="password"]');
    if (await pw.count() > 0 && await pw.first().isVisible().catch(() => false)) {
      await page.locator('input').nth(0).fill('admin');
      await pw.first().fill('admin123');
      await page.locator('button').filter({ hasText: /登录|登入/ }).first().click();
      await page.waitForSelector('body:not(:has(input[type="password"]:visible))', { timeout: 25000 });
      report.logins++;
      await sleep(800);
    }
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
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
  async function pickSeg(tid, label) {
    await t(tid).locator('button', { hasText: label }).first().click();
    await sleep(900);
  }

  // ══ PHASE 1: login + list + filters ══════════════════════════════════
  await phase('login+list', async () => {
    await page.goto(BASE + '/', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('input[type="password"]', { timeout: 20000 });
    await page.locator('input').nth(0).fill('admin');
    await page.locator('input[type="password"]').fill('admin123');
    await page.locator('button').filter({ hasText: /登录|登入/ }).first().click();
    await page.waitForSelector('[data-testid^="topo-node-"]', { timeout: 25000 });
    report.logins++;
    step('login', true, page.url());
    await context.storageState({ path: `${DIR}/state.json` });

    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
    await sleep(700);
    const rowCount0 = await any('[data-testid^="plg-row-"]').count();
    const footerTotal = await t('plg-pagination').textContent().catch(() => '');
    await shot('01-list');
    step('01 list rendered', rowCount0 > 0, `rows=${rowCount0} footer="${(footerTotal || '').trim().slice(0, 40)}"`);

    await pickSeg('plg-f-type', '内置');
    const nType = await any('[data-testid^="plg-row-"]').count();
    await shot('02-filter-type');
    step('02 filter type=BUILTIN', nType === 9, `rows=${nType} (expect 9)`);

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
    step('04 filter placement=SHARED', nShared === 9, `rows=${nShared} (expect 9)`);
    await pickSeg('plg-f-placement', '全部');
  });

  // ══ PHASE 2: groovy create/edit/delete ═══════════════════════════════
  await phase('groovy', async () => {
    await page.goto(BASE + '/v2/plugins/editor/new', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-f-name"]', { timeout: 15000 });
    await t('ped-f-name').fill('e2e_bld_groovy');
    await t('ped-f-plugin-id').fill('e2e_bld_groovy');
    await t('ped-f-type').locator('button', { hasText: 'Groovy' }).first().click();
    await sleep(500);
    await t('ped-f-script').fill('return chain.execute(exchange)');
    await shot('05a-create-groovy-form');
    await t('ped-save').click();
    await page.waitForURL(/\/v2\/plugins$/, { timeout: 15000 });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await sleep(600);
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' });
    let newRowId = null;
    if (await row.count() > 0) {
      newRowId = (await row.first().getAttribute('data-testid')).replace('plg-row-', '');
    }
    await shot('05-create-groovy');
    step('05 create groovy + listed', newRowId != null, `rowId=${newRowId}`);
    DONE.push('groovy-created');
    global.__groovyRowId = newRowId;

    await t(`plg-act-edit-${newRowId}`).click();
    await page.waitForSelector('[data-testid="ped-f-remark"]', { timeout: 15000 });
    await sleep(600);
    await t('ped-f-remark').fill('BL-D 回归临时插件');
    await t('ped-save').click();
    await sleep(1500);
    const remarkVal = await t('ped-f-remark').inputValue().catch(() => '');
    await shot('06-edit');
    step('06 edit remark saved', remarkVal.includes('BL-D'), `remark="${remarkVal}" url=${page.url()}`);

    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t(`plg-act-delete-${newRowId}`).click();
    await confirmDialog();
    await sleep(1400);
    const goneCnt = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' }).count();
    await shot('07-delete-groovy');
    step('07 delete groovy', goneCnt === 0, `remaining=${goneCnt}`);
    DONE.push('groovy-deleted');
  });

  // cleanup hook: if groovy phase died midway, delete leftover here
  if (!DONE.includes('groovy-deleted')) {
    await phase('groovy-cleanup', async () => {
      await ensureLoggedIn();
      const left = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' });
      if (await left.count() > 0) {
        const rid = (await left.first().getAttribute('data-testid')).replace('plg-row-', '');
        await t(`plg-act-delete-${rid}`).click();
        await confirmDialog();
        await sleep(1200);
        step('groovy leftover deleted', (await left.count()) === 0, '');
      }
    });
  }

  // ══ PHASE 3: shared chain panel ══════════════════════════════════════
  await phase('shared-chain', async () => {
    const logBefore = gwLogSnapshot();
    await ensureLoggedIn();
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(800);
    const cards = await cardOrder('scp');
    await shot('08a-shared-panel');
    step('08a shared panel opened', cards.length === 9, `cards=${cards.map((c) => c.replace('scp-card-', '')).join(',')}`);

    // enable cache
    await t('scp-switch--2').click();
    await sleep(1500);
    const cacheState = await t('scp-card-2').getAttribute('data-state');
    const afterEnable = gwLogNewLoaded(logBefore);
    await shot('08-shared-enable');
    step('08 enable cache', cacheState === 'enabled', `state=${cacheState} gwlog=${afterEnable.length}`);

    // disable back
    const logAfterEnable = gwLogSnapshot();
    await t('scp-switch--2').click();
    await confirmDialog();
    await sleep(1500);
    const cacheState2 = await t('scp-card-2').getAttribute('data-state');
    const afterDisable = gwLogNewLoaded(logAfterEnable);
    await shot('08c-shared-disable-restore');
    step('08c disable cache restored', cacheState2 === 'disabled', `state=${cacheState2} gwlog=${afterDisable.length}`);
    fs.writeFileSync(`${DIR}/sharedchain-log.txt`, [
      '# gateway-9300.log new "Config loaded" lines during BL-D shared-chain ops',
      '# enable cache:', ...afterEnable.map((l) => 'ENABLE  ' + l),
      '# disable cache:', ...afterDisable.map((l) => 'DISABLE ' + l)
    ].join('\n'));
    DONE.push('cache-toggled-back');
  });

  // safety: if cache left enabled, disable via UI again
  if (!DONE.includes('cache-toggled-back')) {
    await phase('cache-cleanup', async () => {
      await ensureLoggedIn();
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      if ((await t('scp-card-2').getAttribute('data-state')) === 'enabled') {
        await t('scp-switch--2').click();
        await confirmDialog();
        await sleep(1200);
        step('cache leftover disabled', (await t('scp-card-2').getAttribute('data-state')) === 'disabled', '');
      }
    });
  }

  // ══ PHASE 4: reorder + placement config ══════════════════════════════
  await phase('reorder', async () => {
    await ensureLoggedIn();
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(600);
    }
    const before = await cardOrder('scp');
    await dragCard('scp-card-8', 'scp-card-5', '09a-shared-mid-drag');
    let after = await cardOrder('scp');
    let reordered = after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
    if (!reordered) {
      step('09 drag manual try1', false, 'retry with dragTo');
      await any('[data-testid="scp-card-8"]').dragTo(any('[data-testid="scp-card-5"]'));
      await sleep(800);
      after = await cardOrder('scp');
      reordered = after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
    }
    await shot('09-shared-reorder');
    step('09 reorder watermark before logging', reordered, `order=${after.map((c) => c.replace('scp-card-', '')).join(',')}`);
    fs.writeFileSync(`${DIR}/reorder-dom.txt`, `before=${before.join(',')}\nafter=${after.join(',')}\n`);
    DONE.push('reordered');
  });

  await phase('placecfg-shared', async () => {
    await ensureLoggedIn();
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(600);
    }
    await t('scp-placecfg-5').click();
    await page.waitForSelector('[data-testid="scp-placecfg-dialog"]', { timeout: 8000 });
    await sleep(500);
    if (await t('scp-placecfg-mode-json').isVisible().catch(() => false)) {
      await t('scp-placecfg-mode-json').click();
      await sleep(400);
    }
    const inputT = t('scp-placecfg-input');
    await inputT.fill('{"logRequestBody": true}');
    await shot('11a-placement-config-filled');
    await t('scp-placecfg-save').click();
    await sleep(1200);
    const effective1 = (await t('scp-placecfg-effective').textContent().catch(() => '')) || '';
    const err1 = (await t('scp-placecfg-error').textContent().catch(() => '')) || '';
    await shot('11-placement-config');
    step('11 placement config saved on logging', !err1 && effective1.includes('logRequestBody'), `effective="${effective1.trim().slice(0, 120)}" err="${err1.trim()}"`);

    await inputT.fill('');
    await sleep(200);
    await t('scp-placecfg-save').click();
    await sleep(1200);
    const effective2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('11b-placement-restored');
    step('11b placement config restored', effective2 === '{}' || effective2 === '', `effective="${effective2.slice(0, 80)}"`);
    await t('scp-placecfg-cancel').click();
    await sleep(400);
    DONE.push('placecfg-shared-done');
  });

  fs.writeFileSync(`${DIR}/steps-all.json`, JSON.stringify(report, null, 2));
  console.log('PART-A DONE (login count: ' + report.logins + ')');
  global.__ctx = context;
  global.__page = page;
  global.__browser = browser;
  // keep browser open: part B continues in second script via same process? No — close here.
  await browser.close();
})().catch((e) => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/steps-all.json`, JSON.stringify(report, null, 2)); process.exit(1); });
