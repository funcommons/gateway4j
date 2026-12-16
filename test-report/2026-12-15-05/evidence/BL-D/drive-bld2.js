/* BL-D round 2 driver: O1~O6 observation comparison + 21-step core flow.
 * Read-only intent on data; safe toggles only (cache); temporary groovy plugin; restorable reorder/override.
 * Evidence -> /tmp/gw4j-regress2/BL-D/
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress2/BL-D';
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [], logins: 0, observations: {} };
const DONE = [];

function saveReport() { fs.writeFileSync(`${DIR}/steps-r2.json`, JSON.stringify(report, null, 2)); }
function gwLogLines() { try { return fs.readFileSync(GWLOG, 'utf8').split('\n'); } catch { return []; } }
function gwLoadedSnapshot() { return gwLogLines().filter((l) => l.includes('Config loaded')).length; }
function gwLoadedNew(before) {
  return gwLogLines().filter((l) => l.includes('Config loaded')).slice(before)
    .map((l) => l.slice(l.indexOf('Config loaded'), l.indexOf('Config loaded') + 240));
}

(async () => {
  const browser = await chromium.launch({ headless: true });
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.on('pageerror', (e) => { report.pageErrors.push(String(e).slice(0, 300)); saveReport(); });
  page.on('console', (m) => { if (m.type() === 'error') { report.consoleErrors.push(m.text().slice(0, 300)); saveReport(); } });
  page.on('response', (r) => {
    if (r.status() >= 400) { report.badResponses.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 160)}`); saveReport(); }
  });

  const step = (name, ok, extra) => { report.steps.push({ name, ok, extra: extra || '' }); console.log(`${ok ? 'OK ' : 'FAIL'} ${name} ${extra || ''}`); saveReport(); };
  const shot = (n) => page.screenshot({ path: `${DIR}/${n}.png`, fullPage: false }).catch(() => {});
  const t = (tid) => page.locator(`[data-testid="${tid}"]`);
  const any = (sel) => page.locator(sel);
  const sleep = (ms) => page.waitForTimeout(ms);

  async function confirmDialog() {
    const btn = page.locator('.fc-confirm-dialog button:has-text("确认")').last();
    await btn.waitFor({ state: 'visible', timeout: 8000 });
    await btn.click();
  }
  async function loginIfNeeded(target) {
    await page.goto(BASE + target, { waitUntil: 'domcontentloaded' });
    const pw = page.locator('input[type="password"]');
    if (await pw.count() > 0 && await pw.first().isVisible().catch(() => false)) {
      await page.locator('input').nth(0).fill('admin');
      await pw.first().fill('admin123');
      await page.locator('button').filter({ hasText: /登录/ }).first().click();
      await page.waitForSelector('body:not(:has(input[type="password"]:visible))', { timeout: 25000 });
      report.logins++;
      saveReport();
      await sleep(800);
      if (page.url().includes('/login')) { await page.goto(BASE + target, { waitUntil: 'domcontentloaded' }); }
    }
  }
  async function api(path, method, body) {
    return page.evaluate(async ({ path, method, body }) => {
      const token = localStorage.getItem('gw4j_token');
      const res = await fetch(path, { method: method || 'GET', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }, body: body ? JSON.stringify(body) : undefined });
      let j = null; try { j = await res.json(); } catch {}
      return { status: res.status, code: j?.code, data: j?.data };
    }, { path, method, body });
  }
  async function cardOrder(pfx) {
    return page.evaluate((p) => Array.from(document.querySelectorAll(`[data-testid^="${p}-card-"]`)).map((el) => el.getAttribute('data-testid')), pfx);
  }
  async function cmFill(dialogTid, text) {
    const cm = t(dialogTid).locator('.cm-content').last();
    await cm.click();
    const isMac = process.platform === 'darwin';
    await page.keyboard.press(isMac ? 'Meta+A' : 'Control+A');
    if (text === '') { await page.keyboard.press('Backspace'); } else { await page.keyboard.insertText(text); }
    await sleep(300);
  }
  async function openPlacecfg(pfx, bindingId) {
    await t(`${pfx}-placecfg-${bindingId}`).click();
    await page.waitForSelector(`[data-testid="${pfx}-placecfg-dialog"]`, { timeout: 8000 });
    await sleep(700);
  }
  async function switchJsonMode(pfx) {
    const jsonBtn = t(`${pfx}-placecfg-mode-json`);
    if (await jsonBtn.isVisible().catch(() => false)) { await jsonBtn.click(); await sleep(500); return true; }
    return false;
  }
  async function closePlacecfg(pfx) {
    const cancel = t(`${pfx}-placecfg-cancel`);
    if (await cancel.isVisible().catch(() => false)) { await cancel.click(); await sleep(400); }
  }
  async function dragTo(srcSel, dstSel, midShot) {
    const src = page.locator(srcSel); const dst = page.locator(dstSel);
    await src.scrollIntoViewIfNeeded(); await dst.scrollIntoViewIfNeeded();
    const sb = await src.boundingBox(); const db = await dst.boundingBox();
    if (!sb || !db) throw new Error(`no bbox ${srcSel}/${dstSel}`);
    await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
    await page.mouse.down();
    for (let i = 1; i <= 10; i++) {
      await page.mouse.move(sb.x + sb.width / 2 + ((db.x + db.width / 2) - (sb.x + sb.width / 2)) * (i / 10), sb.y + sb.height / 2 + ((db.y + db.height / 2) - (sb.y + sb.height / 2)) * (i / 10));
      await sleep(40);
    }
    if (midShot) await shot(midShot);
    await page.mouse.up();
    await sleep(1000);
  }

  // ══ PHASE A: login + list page + O1 footer ═══════════════════════════
  const logBefore0 = gwLoadedSnapshot();
  await loginIfNeeded('/v2/plugins');
  await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
  await sleep(900);
  const rowCount0 = await any('[data-testid^="plg-row-"]').count();
  await shot('01-list');
  step('01 list rendered', rowCount0 === 9, `rows=${rowCount0} (expect 9)`);

  // O1: footer total text
  try {
    const pag = t('plg-pagination');
    await pag.scrollIntoViewIfNeeded();
    const footerTxt = ((await pag.textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim();
    const has9 = footerTxt.includes('共 9') || footerTxt.includes('共9');
    const has20 = footerTxt.includes('20 条') || /共\s*20/.test(footerTxt);
    const pagClip = await pag.boundingBox();
    if (pagClip) {
      await page.screenshot({ path: `${DIR}/01-footer.png`, clip: { x: Math.max(0, pagClip.x - 40), y: Math.max(0, pagClip.y - 40), width: Math.min(1440, pagClip.width + 80), height: pagClip.height + 60 } }).catch(() => {});
      await shot('01-footer-full');
    }
    report.observations.O1 = { footer: footerTxt, shows9: has9, shows20: has20 };
    step('O1 footer total', true, `footer="${footerTxt.slice(0, 80)}" shows9=${has9} shows20=${has20}`);
  } catch (e) { step('O1 footer total', false, String(e).slice(0, 120)); }

  // ══ PHASE B: filters (steps 2-4) ═════════════════════════════════════
  async function pickSeg(tid, label) {
    await t(tid).locator('button', { hasText: label }).first().click();
    await sleep(900);
  }
  try {
    await pickSeg('plg-f-type', '内置');
    const nType = await any('[data-testid^="plg-row-"]').count();
    await shot('02-filter-type');
    step('02 filter type=BUILTIN', nType === 9, `rows=${nType}`);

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
    await sleep(500);
    DONE.push('filters');
  } catch (e) { step('02-04 filters', false, String(e).slice(0, 160)); }

  // O3: soft-delete invisible in UI (list page) — SQL evidence collected separately
  try {
    const rowsNow = await any('[data-testid^="plg-row-"]').count();
    const rowTestids = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid^="plg-row-"]')).map((e) => e.getAttribute('data-testid')));
    const hasDeletedRow = rowTestids.some((s) => /11|12|15|17|19/.test(s.replace('plg-row-', '')));
    report.observations.O3 = { uiRows: rowsNow, rowTestids, note: 'UI has no soft-deleted row; SQL side evidence in o3-softdel-sql.txt' };
    await shot('03-softdel');
    step('O3 soft-delete invisible in UI', rowsNow === 9 && !hasDeletedRow, `rows=${rowsNow} sqlFile=o3-softdel-sql.txt`);
  } catch (e) { step('O3 soft-delete UI', false, String(e).slice(0, 120)); }

  // ══ PHASE C: groovy plugin create/edit/delete (steps 5-7) ════════════
  let gid = null;
  try {
    await page.goto(BASE + '/v2/plugins/editor/new', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-f-name"]', { timeout: 15000 });
    await t('ped-f-name').fill('e2e_bld2_groovy');
    await t('ped-f-plugin-id').fill('e2e_bld2_groovy');
    await t('ped-f-type').locator('button', { hasText: 'Groovy' }).first().click();
    await sleep(500);
    await t('ped-f-script').fill('return chain.execute(exchange)');
    await shot('05a-create-groovy-form');
    await t('ped-save').click();
    await page.waitForURL(/\/v2\/plugins$/, { timeout: 15000 });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await sleep(800);
    const preRows = await any('[data-testid^="plg-row-"]').count();
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld2_groovy' });
    if (await row.count() > 0) gid = (await row.first().getAttribute('data-testid')).replace('plg-row-', '');
    await shot('05-create-groovy');
    step('05 create groovy (not enabled)', gid != null && preRows === 10, `rows=${preRows} rowId=${gid}`);
    DONE.push('groovy-created');
  } catch (e) { step('05 create groovy', false, String(e).slice(0, 160)); }

  if (gid) {
    try {
      await t(`plg-act-edit-${gid}`).click();
      await page.waitForSelector('[data-testid="ped-f-remark"]', { timeout: 15000 });
      await sleep(700);
      const nameDisabled = await t('ped-f-name').isDisabled().catch(() => false);
      const pidDisabled = await t('ped-f-plugin-id').isDisabled().catch(() => false);
      const typeDisabled = await t('ped-f-type').locator('button').first().isDisabled().catch(() => false);
      await t('ped-f-remark').fill('BL-D R2 回归临时插件');
      await t('ped-save').click();
      await sleep(1600);
      const remarkVal = await t('ped-f-remark').inputValue().catch(() => '');
      await shot('06-edit');
      step('06 edit remark saved', remarkVal.includes('R2'), `remark="${remarkVal}" nameDisabled=${nameDisabled} pidDisabled=${pidDisabled} typeDisabled=${typeDisabled}`);
    } catch (e) { step('06 edit remark', false, String(e).slice(0, 160)); }
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      await t(`plg-act-delete-${gid}`).click();
      await confirmDialog();
      await sleep(1500);
      const gone = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld2_groovy' }).count();
      await shot('07-delete-groovy');
      step('07 delete groovy', gone === 0, `remaining=${gone}`);
      DONE.push('groovy-deleted');
    } catch (e) { step('07 delete groovy', false, String(e).slice(0, 160)); }
  }
  if (!DONE.includes('groovy-deleted') && gid) {
    try {
      const left = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld2_groovy' });
      if (await left.count() > 0) {
        await t(`plg-act-delete-${gid}`).click();
        await confirmDialog();
        await sleep(1200);
        step('groovy leftover deleted', (await left.count()) === 0, '');
        DONE.push('groovy-deleted');
      }
    } catch (e) { step('groovy leftover', false, String(e).slice(0, 120)); }
  }
  saveReport();

  // ══ PHASE D: shared chain panel + cache enable/disable (steps 8, O2) ══
  try {
    await loginIfNeeded('/v2/plugins');
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    const logB = gwLoadedSnapshot();
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(900);
    const cards = await cardOrder('scp');
    await shot('08a-shared-panel');
    step('08a shared panel opened', cards.length === 9, `cards=${cards.map((c) => c.replace('scp-card-', '')).join(',')}`);

    // O2: grouping behavior — DOM order = enabled-first (5,6,9) then disabled (1,2,3,4,7,8)
    const domNums = cards.map((c) => c.replace('scp-card-', ''));
    const enabledFirst = domNums.slice(0, 3).sort().join(',') === '5,6,9';
    report.observations.O2 = { domOrder: domNums, enabledFirst, note: 'no group headings; cards sorted enabled-first then sort_order within group' };
    await shot('02-groups');
    step('O2 grouping behavior', true, `domOrder=${domNums.join(',')} enabledFirst=${enabledFirst}`);

    // step 9(5): enable cache (scp-switch--2 = cache definition -2, binding 2)
    const l0 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await sleep(1800);
    const cacheState = await t('scp-card-2').getAttribute('data-state');
    const logEnable = gwLoadedNew(l0);
    await shot('08-shared-enable');
    step('08 enable cache', cacheState === 'enabled', `state=${cacheState} gwlogLines=${logEnable.length}`);
    fs.writeFileSync(`${DIR}/sharedchain-log.txt`, [
      '# gateway-9300.log new "Config loaded" lines during BL-D R2 shared-chain ops',
      '# enable cache:', ...logEnable.map((l) => 'ENABLE  ' + l)
    ].join('\n'));
    DONE.push('cache-enabled');

    // step 6(9): disable cache back
    const l1 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await confirmDialog();
    await sleep(1800);
    const cacheState2 = await t('scp-card-2').getAttribute('data-state');
    const logDisable = gwLoadedNew(l1);
    await shot('08c-shared-disable-restore');
    step('08c disable cache restored', cacheState2 === 'disabled', `state=${cacheState2} gwlogLines=${logDisable.length}`);
    fs.appendFileSync(`${DIR}/sharedchain-log.txt`, ['# disable cache:', ...logDisable.map((l) => 'DISABLE ' + l)].join('\n'));
    DONE.push('cache-toggled-back');
  } catch (e) {
    step('08 shared enable/disable', false, String(e).slice(0, 160));
    // safety: if cache left enabled, disable again via UI
    try {
      if (await t('scp-card-2').isVisible().catch(() => false) && (await t('scp-card-2').getAttribute('data-state')) === 'enabled') {
        await t('scp-switch--2').click();
        await confirmDialog();
        await sleep(1200);
        step('cache leftover disabled', (await t('scp-card-2').getAttribute('data-state')) === 'disabled', '');
        DONE.push('cache-toggled-back');
      }
    } catch (e2) { step('cache safety', false, String(e2).slice(0, 120)); }
  }
  saveReport();

  // ══ PHASE E: shared drag reorder + O4 sort values + PUT restore ══════
  try {
    const chainBefore = await api('/v1/plugins/global-chain');
    const beforeItems = chainBefore.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-before-r2.json`, JSON.stringify(chainBefore.data, null, 2));
    const beforeOrder = beforeItems.map((c) => String(c.binding_id));
    const beforeSort = beforeItems.map((c) => `${c.binding_id}:${c.sort_order}`);

    // drag binding 8 (watermark card) above binding 5 (logging card, first enabled)
    await dragTo('[data-testid="scp-card-8"]', '[data-testid="scp-card-5"]', '09a-shared-mid-drag');
    let after = await cardOrder('scp');
    let reordered = after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
    if (!reordered) {
      await any('[data-testid="scp-card-8"]').dragTo(any('[data-testid="scp-card-5"]'));
      await sleep(1000);
      after = await cardOrder('scp');
      reordered = after.indexOf('scp-card-8') < after.indexOf('scp-card-5');
    }
    await shot('09-shared-reorder');
    step('09 shared drag reorder (API persisted next)', reordered, `domOrder=${after.map((c) => c.replace('scp-card-', '')).join(',')}`);

    const chainRe = await api('/v1/plugins/global-chain');
    const reItems = chainRe.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-reordered.json`, JSON.stringify(chainRe.data, null, 2));
    const reOrder = reItems.map((c) => String(c.binding_id));
    const reSort = reItems.map((c) => `${c.binding_id}:${c.sort_order}`);
    step('09e reorder persisted (API)', reOrder[0] === '8', `binding_ids=${reOrder.join(',')} sort=${reSort.join(',')}`);

    // O4: sort_order values before vs after PUT
    const put = await api('/v1/plugins/global-chain/sort', 'PUT', { binding_ids: beforeOrder });
    const chainRe2 = await api('/v1/plugins/global-chain');
    const re2Items = chainRe2.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-restored.json`, JSON.stringify(chainRe2.data, null, 2));
    const re2Order = re2Items.map((c) => String(c.binding_id));
    const re2Sort = re2Items.map((c) => `${c.binding_id}:${c.sort_order}`);
    fs.writeFileSync(`${DIR}/04-sort-values.json`, JSON.stringify({
      before: { order: beforeOrder, sort_order: beforeSort },
      after_drag: { order: reOrder, sort_order: reSort },
      after_put_restore: { order: re2Order, sort_order: re2Sort },
      put_status: put.status, put_code: put.code
    }, null, 2));
    step('10 PUT sort restore', put.status === 200 && (put.code === 0 || put.code == null) && re2Order.join(',') === beforeOrder.join(','), `status=${put.status} order=${re2Order.join(',')} sort=${re2Sort.join(',')}`);
    report.observations.O4 = { beforeSort, afterDragSort: reSort, restoredSort: re2Sort, note: 'PUT rewrites sort_order to 0..N-1 spacing (compressed)' };
    DONE.push('reorder-restored');
  } catch (e) { step('09/10 shared reorder+restore', false, String(e).slice(0, 160)); }
  saveReport();

  // ══ PHASE F: shared placecfg on cache binding 2 (step 11 + O5 + O6) ══
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(700);
    }
    await openPlacecfg('scp', '2');
    const defaultMode = (await t('scp-placecfg-mode-json').isVisible().catch(() => false)) ? 'form(default, has schema)' : 'json';
    await shot('11a-placecfg-default-mode');
    const switched = await switchJsonMode('scp');
    await sleep(400);
    // O6: JSON editor placeholder / example presence (empty state)
    const cmContent = t('scp-placecfg-dialog').locator('.cm-content').last();
    const cmAttrs = await cmContent.evaluate((el) => ({ ph: el.getAttribute('data-placeholder'), cls: el.className, text: el.textContent })).catch(() => null);
    const cmPlaceholderEl = await t('scp-placecfg-dialog').locator('.cm-placeholder').count().catch(() => 0);
    const exampleHintVisible = await t('scp-placecfg-dialog').locator(':text-matches("示例|example|如","i")').count().catch(() => 0);
    report.observations.O6 = { defaultMode, switchedToJson: switched, cmDataPlaceholder: cmAttrs?.ph ?? null, cmPlaceholderEl, exampleHintVisible, note: 'cache has schema; JSON mode checked for placeholder/example' };
    await shot('06-json-mode');
    step('O6 JSON mode placeholder check', true, `defaultMode=${defaultMode} cmDataPlaceholder=${cmAttrs?.ph} cmPlaceholderEl=${cmPlaceholderEl} exampleHint=${exampleHintVisible}`);

    // step 11: override {"ttlSeconds": 30} -> effective merge live
    await cmFill('scp-placecfg-dialog', '{"ttlSeconds": 30}');
    await shot('11a-placement-config-filled');
    await t('scp-placecfg-save').click();
    await sleep(1600);
    const eff1 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    const err1 = ((await t('scp-placecfg-error').textContent().catch(() => '')) || '').trim();
    await shot('11-placement-config');
    step('11 shared placecfg override+merge (cache b2)', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 140)}" err="${err1}"`);
    DONE.push('placecfg-saved');

    // clear -> restore {}
    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1500);
    const eff2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('11b-placement-restored');
    step('11b shared placecfg restored {}', eff2 === '{}' || eff2 === '', `effective="${eff2.slice(0, 80)}"`);
    DONE.push('placecfg-restored');
    await closePlacecfg('scp');
  } catch (e) { step('11 shared placecfg', false, String(e).slice(0, 160)); await closePlacecfg('scp'); }
  saveReport();

  // ══ PHASE G: route segment on node -201 (steps 12-16) ════════════════
  let newBindingId = null;
  try {
    await page.goto(BASE + '/v2/routes/topology', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="topo-node-dispatch--201"]', { timeout: 25000 });
    await sleep(700);
    await t('topo-node-dispatch--201').click();
    await page.waitForSelector('[data-testid="rpp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="rpp-card-"]', { timeout: 10000 });
    await sleep(700);
    const beforeCards = await cardOrder('rpp');
    await shot('12a-route-panel-before');
    step('12a route panel shows binding 10', beforeCards.includes('rpp-card-10'), `cards=${beforeCards.join(',')}`);

    await t('rpp-add').click();
    await page.waitForSelector('[data-testid="rpp-add-picker"]', { timeout: 8000 });
    await sleep(500);
    await shot('12b-picker');
    await t('rpp-pick-cache').click();
    await sleep(1800);
    const afterCards = await cardOrder('rpp');
    const added = afterCards.filter((c) => !beforeCards.includes(c));
    newBindingId = added.length ? added[0].replace('rpp-card-', '') : null;
    await shot('12-route-bind');
    step('12 bind cache to route -201', newBindingId != null, `newBindingId=${newBindingId} cards=${afterCards.join(',')}`);
    DONE.push('route-bound');
  } catch (e) { step('12 route bind', false, String(e).slice(0, 160)); }

  if (newBindingId) {
    // step 13: override config {"ttlSeconds": 30} live merge
    try {
      await openPlacecfg('rpp', newBindingId);
      await switchJsonMode('rpp');
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds": 30}');
      await t('rpp-placecfg-save').click();
      await sleep(1600);
      const eff1 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      const err1 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('13-override');
      step('13 route override saved+merged', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 140)}" err="${err1}"`);
      await closePlacecfg('rpp');
    } catch (e) { step('13 route override', false, String(e).slice(0, 160)); await closePlacecfg('rpp'); }

    // step 16: negative invalid JSON + O5 unknown field
    try {
      await openPlacecfg('rpp', newBindingId);
      await switchJsonMode('rpp');
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds":');
      await sleep(400);
      const errTxt = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('16a-config-invalid-json');
      await t('rpp-placecfg-save').click();
      await sleep(1000);
      const stillOpen = await t('rpp-placecfg-dialog').isVisible().catch(() => false);
      await shot('16-config-invalid');
      step('16 invalid JSON blocked', stillOpen && errTxt.toUpperCase().includes('JSON'), `err="${errTxt}" dialogStillOpen=${stillOpen}`);

      await cmFill('rpp-placecfg-dialog', '{"unknownFieldXyz": 1}');
      await sleep(300);
      const errTxt2 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await t('rpp-placecfg-save').click();
      await sleep(1600);
      const effU = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      report.observations.O5 = { invalidJsonErr: errTxt, unknownKeyErr: errTxt2, effectiveAfterUnknown: effU, note: 'unknown key accepted silently front+back if err=="" and effective contains it' };
      await shot('05-unknown-key');
      step('16b unknown field behavior (O5)', true, `err="${errTxt2}" effectiveAfter="${effU.slice(0, 100)}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effC = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('16c override cleared', effC === '{}' || effC === '', `effective="${effC.slice(0, 60)}"`);
      await closePlacecfg('rpp');
    } catch (e) { step('16 negative cases', false, String(e).slice(0, 160)); await closePlacecfg('rpp'); }

    // step 15: route segment drag sort + restore
    try {
      const cardsNow = await cardOrder('rpp');
      if (cardsNow.length >= 2) {
        const first = cardsNow[0]; const second = cardsNow[1];
        await dragTo(`[data-testid="${first}"]`, `[data-testid="${second}"]`, null);
        const afterDrag = await cardOrder('rpp');
        const changed = afterDrag.join(',') !== cardsNow.join(',');
        await shot('15-sort');
        step('15 route segment drag sort', changed, `before=${cardsNow.join(',')} after=${afterDrag.join(',')}`);
        if (changed && afterDrag[0] !== cardsNow[0]) {
          await dragTo(`[data-testid="${afterDrag[0]}"]`, `[data-testid="${cardsNow[0]}"]`, null);
          const restored = await cardOrder('rpp');
          await shot('15b-sort-restored');
          step('15b route sort restored', restored.join(',') === cardsNow.join(','), `order=${restored.join(',')}`);
        }
      } else { step('15 route sort', false, `only ${cardsNow.length} card(s)`); }
    } catch (e) { step('15 route sort', false, String(e).slice(0, 160)); }

    // step 14: unbind restore
    try {
      await t(`rpp-unbind-${newBindingId}`).click();
      await confirmDialog();
      await sleep(1600);
      const cardsEnd = await cardOrder('rpp');
      await shot('14-unbind');
      step('14 unbind restored', !cardsEnd.includes(`rpp-card-${newBindingId}`), `cards=${cardsEnd.join(',')}`);
      DONE.push('route-unbound');
    } catch (e) { step('14 unbind', false, String(e).slice(0, 160)); }
  }
  saveReport();

  // ══ PHASE H: deleted plugin editor fallback (step 17) ════════════════
  try {
    await page.goto(BASE + '/v2/plugins/editor/99999999', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-load-error"]', { timeout: 12000 });
    const errText = ((await t('ped-load-error').textContent().catch(() => '')) || '').trim();
    await shot('17-editor-404');
    step('17 editor unknown id -> load error banner', errText.length > 0 && !report.pageErrors.length, `err="${errText.slice(0, 100)}"`);
  } catch (e) { step('17 editor 404', false, String(e).slice(0, 140)); }

  // final: log lines collected during run
  const logAll = gwLoadedNew(logBefore0);
  fs.appendFileSync(`${DIR}/sharedchain-log.txt`, ['# all Config loaded lines during run:', ...logAll.map((l) => 'ALL     ' + l)].join('\n'));

  fs.writeFileSync(`${DIR}/steps-r2.json`, JSON.stringify(report, null, 2));
  console.log('R2 DRIVER DONE (logins: ' + report.logins + ', steps: ' + report.steps.length + ')');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); report.fatal = String(e).slice(0, 400); saveReport(); process.exit(1); });
