/* BL-D round 3 driver (46828e1, sweep round): O6 skeleton re-check + O1 footer + 12-step sweep.
 * No product code changes. Safe toggles only (cache definition enable/disable, restored).
 * Evidence -> /tmp/gw4j-regress3/BL-D/
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress3/BL-D';
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [], logins: 0, relogins: 0, observations: {} };
const DONE = [];

function saveReport() { fs.writeFileSync(`${DIR}/steps-r3.json`, JSON.stringify(report, null, 2)); }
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
    let res = await page.evaluate(async ({ path, method, body }) => {
      const token = localStorage.getItem('gw4j_token');
      const r = await fetch(path, { method: method || 'GET', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }, body: body ? JSON.stringify(body) : undefined });
      let j = null; try { j = await r.json(); } catch {}
      return { status: r.status, code: j?.code, data: j?.data, msg: j?.message };
    }, { path, method, body });
    if (res.status === 401) {
      report.relogins++;
      saveReport();
      await loginIfNeeded('/v2/plugins');
      await sleep(600);
      res = await page.evaluate(async ({ path, method, body }) => {
        const token = localStorage.getItem('gw4j_token');
        const r = await fetch(path, { method: method || 'GET', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token }, body: body ? JSON.stringify(body) : undefined });
        let j = null; try { j = await r.json(); } catch {}
        return { status: r.status, code: j?.code, data: j?.data, msg: j?.message };
      }, { path, method, body });
    }
    return res;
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

  const logBefore0 = gwLoadedSnapshot();
  await loginIfNeeded('/v2/plugins');
  await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
  await sleep(900);
  const rowCount0 = await any('[data-testid^="plg-row-"]').count();
  await shot('03-list');
  step('01 list rendered', rowCount0 === 9, `rows=${rowCount0} (expect 9)`);

  // ══ O1: footer under default + three filters (02-footer.png) ══════════
  async function pickSeg(tid, label) {
    await t(tid).locator('button', { hasText: label }).first().click();
    await sleep(900);
  }
  async function readFooter() {
    const pag = t('plg-pagination');
    await pag.scrollIntoViewIfNeeded();
    return ((await pag.textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim();
  }
  const o1 = [];
  try {
    const rows0 = rowCount0; const f0 = await readFooter();
    o1.push({ filter: 'ALL', rows: rows0, footer: f0, match: /共\s*9/.test(f0) });
    await shot('02-footer');
    await pickSeg('plg-f-type', '内置');
    const nType = await any('[data-testid^="plg-row-"]').count(); const fT = await readFooter();
    o1.push({ filter: 'type=BUILTIN', rows: nType, footer: fT, match: /共\s*9/.test(fT) && nType === 9 });
    await shot('04-filter-type');
    await pickSeg('plg-f-type', '全部');
    await pickSeg('plg-f-status', '已启用');
    const nEn = await any('[data-testid^="plg-row-"]').count(); const fE = await readFooter();
    o1.push({ filter: 'status=ENABLED', rows: nEn, footer: fE, match: /共\s*3/.test(fE) && nEn === 3 });
    await shot('05-filter-status');
    await pickSeg('plg-f-status', '全部');
    await pickSeg('plg-f-placement', '在共享段');
    const nSh = await any('[data-testid^="plg-row-"]').count(); const fS = await readFooter();
    o1.push({ filter: 'placement=SHARED', rows: nSh, footer: fS, match: /共\s*9/.test(fS) && nSh === 9 });
    await shot('06-filter-placement');
    await pickSeg('plg-f-placement', '全部');
    await sleep(400);
    const allMatch = o1.every((x) => x.match);
    report.observations.O1 = { checks: o1, note: 'footer total vs actual rows under default + 3 filters' };
    await shot('02-footer');
    step('O1 footer matches rows in 3 filters', allMatch, JSON.stringify(o1.map((x) => `${x.filter}:rows=${x.rows},footer=${x.footer}`)));
  } catch (e) { step('O1 footer', false, String(e).slice(0, 200)); }

  // ══ Groovy create (not enabled) + delete ══════════════════════════════
  let gid = null;
  try {
    await page.goto(BASE + '/v2/plugins/editor/new', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-f-name"]', { timeout: 15000 });
    await t('ped-f-name').fill('e2e_bld3_groovy');
    await t('ped-f-plugin-id').fill('e2e_bld3_groovy');
    await t('ped-f-type').locator('button', { hasText: 'Groovy' }).first().click();
    await sleep(500);
    await t('ped-f-script').fill('return chain.execute(exchange)');
    await t('ped-save').click();
    await page.waitForURL(/\/v2\/plugins$/, { timeout: 15000 });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await sleep(800);
    const preRows = await any('[data-testid^="plg-row-"]').count();
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld3_groovy' });
    if (await row.count() > 0) gid = (await row.first().getAttribute('data-testid')).replace('plg-row-', '');
    await shot('07-groovy-created');
    step('02 groovy created (not enabled)', gid != null && preRows === 10, `rows=${preRows} rowId=${gid}`);
    DONE.push('groovy-created');
  } catch (e) { step('02 groovy create', false, String(e).slice(0, 200)); }
  if (gid) {
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      await t(`plg-act-delete-${gid}`).click();
      await confirmDialog();
      await sleep(1500);
      const gone = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld3_groovy' }).count();
      await shot('08-groovy-deleted');
      step('02b groovy deleted', gone === 0, `remaining=${gone}`);
      DONE.push('groovy-deleted');
    } catch (e) { step('02b groovy delete', false, String(e).slice(0, 200)); }
  }
  if (!DONE.includes('groovy-deleted') && gid) {
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      const left = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld3_groovy' });
      if (await left.count() > 0) { await t(`plg-act-delete-${gid}`).click(); await confirmDialog(); await sleep(1200); }
      step('groovy leftover deleted', (await left.count()) === 0, 'safety path');
      DONE.push('groovy-deleted');
    } catch (e) { step('groovy leftover', false, String(e).slice(0, 160)); }
  }
  saveReport();

  // ══ Shared chain: panel + cache enable (gwlog sharedChain 3->4) + disable ═
  try {
    await loginIfNeeded('/v2/plugins');
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(900);
    const cards = await cardOrder('scp');
    await shot('09-shared-panel');
    step('03 shared panel 9 cards', cards.length === 9, `cards=${cards.map((c) => c.replace('scp-card-', '')).join(',')}`);

    const l0 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await sleep(1800);
    const cacheState = await t('scp-card-2').getAttribute('data-state');
    const logEnable = gwLoadedNew(l0);
    await shot('10-shared-enable');
    const has4 = logEnable.some((l) => l.includes('sharedChain=4'));
    step('04 enable cache (sharedChain 3->4)', cacheState === 'enabled' && has4, `state=${cacheState} gwlog=${logEnable.length} hasSharedChain4=${has4}`);
    DONE.push('cache-enabled');

    const l1 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await confirmDialog();
    await sleep(1800);
    const cacheState2 = await t('scp-card-2').getAttribute('data-state');
    const logDisable = gwLoadedNew(l1);
    await shot('11-shared-disable-restore');
    const has3 = logDisable.some((l) => l.includes('sharedChain=3'));
    step('05 disable cache restored (4->3)', cacheState2 === 'disabled' && has3, `state=${cacheState2} gwlog=${logDisable.length} hasSharedChain3=${has3}`);
    DONE.push('cache-toggled-back');
    fs.writeFileSync(`${DIR}/sharedchain-log.txt`, [
      '# gateway-9300.log new "Config loaded" lines during BL-D R3 shared-chain ops',
      '# enable cache:', ...logEnable.map((l) => 'ENABLE  ' + l),
      '# disable cache:', ...logDisable.map((l) => 'DISABLE ' + l)
    ].join('\n'));
  } catch (e) {
    step('03-05 shared enable/disable', false, String(e).slice(0, 200));
    try {
      const st = await t('scp-card-2').getAttribute('data-state').catch(() => null);
      if (st === 'enabled') { await t('scp-switch--2').click(); await confirmDialog(); await sleep(1200); step('cache leftover disabled', (await t('scp-card-2').getAttribute('data-state')) === 'disabled', 'safety'); DONE.push('cache-toggled-back'); }
    } catch (e2) { step('cache safety', false, String(e2).slice(0, 120)); }
  }
  saveReport();

  // ══ Shared drag reorder + PUT restore per archive ═════════════════════
  try {
    const chainBefore = await api('/v1/plugins/global-chain');
    const beforeItems = chainBefore.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-before.json`, JSON.stringify(chainBefore.data, null, 2));
    const beforeOrder = beforeItems.map((c) => String(c.binding_id));

    await dragTo('[data-testid="scp-card-8"]', '[data-testid="scp-card-5"]', '12a-shared-mid-drag');
    let after = await cardOrder('scp');
    await shot('12-shared-reorder');
    const chainRe = await api('/v1/plugins/global-chain');
    const reItems = chainRe.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-reordered.json`, JSON.stringify(chainRe.data, null, 2));
    const reOrder = reItems.map((c) => String(c.binding_id));
    step('06 shared drag reorder persisted (API)', reOrder[0] === '8', `binding_ids=${reOrder.join(',')}`);
    DONE.push('reordered');

    const put = await api('/v1/plugins/global-chain/sort', 'PUT', { binding_ids: beforeOrder });
    const chainRe2 = await api('/v1/plugins/global-chain');
    const re2Items = chainRe2.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-restored.json`, JSON.stringify(chainRe2.data, null, 2));
    const re2Order = re2Items.map((c) => String(c.binding_id));
    const re2Sort = re2Items.map((c) => `${c.binding_id}:${c.sort_order}`);
    await shot('13-sort-restored');
    step('07 PUT sort restore per archive', put.status === 200 && (put.code === 0 || put.code == null) && re2Order.join(',') === beforeOrder.join(','), `status=${put.status} order=${re2Order.join(',')} sort=${re2Sort.join(',')}`);
    DONE.push('reorder-restored');
  } catch (e) { step('06-07 shared reorder+restore', false, String(e).slice(0, 200)); }
  saveReport();

  // ══ O6: JSON skeleton in placecfg dialog (cache b2, has schema) ═══════
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(700);
    }
    await openPlacecfg('scp', '2');
    const defaultMode = (await t('scp-placecfg-mode-json').isVisible().catch(() => false)) ? 'form(default, has schema)' : 'json';
    const switched = await switchJsonMode('scp');
    await sleep(400);
    const cmContent = t('scp-placecfg-dialog').locator('.cm-content').last();
    const skeleton = ((await cmContent.textContent().catch(() => '')) || '').trim();
    fs.writeFileSync(`${DIR}/01-skeleton-text.json`, JSON.stringify({ defaultMode, switched, skeleton }, null, 2));
    await shot('01-json-skeleton');
    let skeletonHasModeEmpty = skeleton.includes('"mode"');
    let skeletonKeys = [];
    try { skeletonKeys = Object.keys(JSON.parse(skeleton.replace(/\s+/g, ' '))); } catch { try { skeletonKeys = Object.keys(JSON.parse(skeleton)); } catch {} }
    step('O6-a skeleton captured', skeleton.length > 0, `defaultMode=${defaultMode} keys=${skeletonKeys.join(',')} modeKey=${skeletonHasModeEmpty}`);

    // save skeleton as-is -> dump binding_config
    await t('scp-placecfg-save').click();
    await sleep(1800);
    const chainAfterSave = await api('/v1/plugins/global-chain');
    const b2 = (chainAfterSave.data?.chain || []).find((c) => String(c.binding_id) === '2');
    fs.writeFileSync(`${DIR}/01-bindingconfig-after-skeleton-save.json`, JSON.stringify({ status: chainAfterSave.status, binding2: b2 }, null, 2));
    let savedKeys = []; let savedMode = null;
    try { const cfg = JSON.parse(b2?.binding_config || '{}'); savedKeys = Object.keys(cfg); savedMode = cfg.mode; } catch {}
    await shot('14-o6-skeleton-saved');
    const wroteFull = savedKeys.length > 1 && savedMode === '';
    report.observations.O6 = { defaultMode, switched, skeletonKeys, savedKeys, savedMode, wroteFullKeys: wroteFull, bindingConfig: b2?.binding_config };
    step('O6-b skeleton save writes full keys (mode:"")', wroteFull, `savedKeys=${savedKeys.join(',')} mode=${savedMode} binding_config=${String(b2?.binding_config).slice(0, 200)}`);
    DONE.push('o6-verified');

    // restore {}
    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1500);
    const chainRestore = await api('/v1/plugins/global-chain');
    const b2r = (chainRestore.data?.chain || []).find((c) => String(c.binding_id) === '2');
    await shot('15-o6-restored');
    step('O6-c binding_config restored {}', (b2r?.binding_config || '{}') === '{}' || b2r?.binding_config === null, `binding_config=${b2r?.binding_config}`);
    DONE.push('o6-restored');
    await closePlacecfg('scp');
  } catch (e) {
    step('O6 flow', false, String(e).slice(0, 200));
    try { await api('/v1/plugins/global-chain/2', 'PUT', { binding_config: '{}' }); } catch {}
    await closePlacecfg('scp');
  }
  saveReport();

  // ══ Placement override + effective merge live + clear restore ═════════
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(700);
    }
    await openPlacecfg('scp', '2');
    const switched2 = await switchJsonMode('scp');
    await cmFill('scp-placecfg-dialog', '{"ttlSeconds": 30}');
    await t('scp-placecfg-save').click();
    await sleep(1600);
    const eff1 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    const err1 = ((await t('scp-placecfg-error').textContent().catch(() => '')) || '').trim();
    await shot('16-placecfg-override');
    step('08 placement override + effective merge', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 160)}" err="${err1}" switched=${switched2}`);
    DONE.push('placecfg-saved');

    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1500);
    const eff2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('17-placecfg-restored');
    step('09 placement cleared {}', eff2 === '{}' || eff2 === '', `effective="${eff2.slice(0, 80)}"`);
    DONE.push('placecfg-restored');
    await closePlacecfg('scp');
  } catch (e) { step('08-09 placement config', false, String(e).slice(0, 200)); await closePlacecfg('scp'); }
  saveReport();

  // ══ Route segment on node -201: bind cache -> override -> unbind ══════
  let newBindingId = null;
  try {
    await page.goto(BASE + '/v2/routes/topology', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="topo-node-dispatch--201"]', { timeout: 25000 });
    await t('topo-node-dispatch--201').click();
    await page.waitForSelector('[data-testid="rpp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="rpp-card-"]', { timeout: 10000 });
    await sleep(700);
    const beforeCards = await cardOrder('rpp');
    await shot('18-route-panel');
    step('10 route panel shows b10', beforeCards.includes('rpp-card-10'), `cards=${beforeCards.join(',')}`);

    await t('rpp-add').click();
    await page.waitForSelector('[data-testid="rpp-add-picker"]', { timeout: 8000 });
    await sleep(500);
    await t('rpp-pick-cache').click();
    await sleep(1800);
    const afterCards = await cardOrder('rpp');
    const added = afterCards.filter((c) => !beforeCards.includes(c));
    newBindingId = added.length ? added[0].replace('rpp-card-', '') : null;
    await shot('19-route-bind');
    step('11 bind cache to route -201', newBindingId != null, `newBindingId=${newBindingId} cards=${afterCards.join(',')}`);
    DONE.push('route-bound');
  } catch (e) { step('10-11 route bind', false, String(e).slice(0, 200)); }
  saveReport();

  if (newBindingId) {
    try {
      await t(`rpp-placecfg-${newBindingId}`).click();
      await page.waitForSelector('[data-testid="rpp-placecfg-dialog"]', { timeout: 8000 });
      await sleep(700);
      await switchJsonMode('rpp');
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds": 30}');
      await t('rpp-placecfg-save').click();
      await sleep(1600);
      const eff1 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      const err1 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('20-route-override');
      step('12a route override + effective merge', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 140)}" err="${err1}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effC = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('12b route override cleared', effC === '{}' || effC === '', `effective="${effC.slice(0, 60)}"`);
      await closePlacecfg('rpp');
      DONE.push('route-override-restored');
    } catch (e) { step('12 route override', false, String(e).slice(0, 200)); await closePlacecfg('rpp'); }

    // invalid JSON negative case
    try {
      await t(`rpp-placecfg-${newBindingId}`).click();
      await page.waitForSelector('[data-testid="rpp-placecfg-dialog"]', { timeout: 8000 });
      await sleep(700);
      await switchJsonMode('rpp');
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds":');
      await sleep(300);
      const errTxt = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      const fmtBtn = t('rpp-placecfg-dialog').locator('button:has-text("格式化")').first();
      const fmtDisabled = (await fmtBtn.count().catch(() => 0)) > 0 ? await fmtBtn.isDisabled().catch(() => false) : null;
      await shot('21-invalid-json');
      await t('rpp-placecfg-save').click();
      await sleep(800);
      const stillOpen = await t('rpp-placecfg-dialog').isVisible().catch(() => false);
      step('13 invalid JSON blocked', errTxt.length > 0 && stillOpen, `err="${errTxt.slice(0, 120)}" dialogStillOpen=${stillOpen} fmtDisabled=${fmtDisabled}`);

      // unknown key behavior (O5)
      await cmFill('rpp-placecfg-dialog', '{"unknownFieldXyz": 1}');
      await sleep(300);
      const errTxt2 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await t('rpp-placecfg-save').click();
      await sleep(1500);
      const effU = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      await shot('22-unknown-key');
      report.observations.O5 = { invalidJsonErr: errTxt, unknownKeyErr: errTxt2, effectiveAfterUnknown: effU };
      step('14 unknown key silently accepted', errTxt2 === '' && effU.includes('unknownFieldXyz'), `err="${errTxt2}" effective="${effU.slice(0, 100)}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effC2 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('14b unknown key cleared', effC2 === '{}' || effC2 === '', `effective="${effC2.slice(0, 60)}"`);
      await closePlacecfg('rpp');
      DONE.push('negatives-done');
    } catch (e) { step('13-14 negatives', false, String(e).slice(0, 200)); await closePlacecfg('rpp'); }

    // unbind restore
    try {
      await t(`rpp-unbind-${newBindingId}`).click();
      await confirmDialog();
      await sleep(1600);
      const cardsEnd = await cardOrder('rpp');
      await shot('23-route-unbind');
      step('15 unbind restored', !cardsEnd.includes(`rpp-card-${newBindingId}`), `cards=${cardsEnd.join(',')}`);
      DONE.push('route-unbound');
    } catch (e) { step('15 unbind', false, String(e).slice(0, 200)); }
  }
  saveReport();

  // ══ Deleted plugin editor fallback ════════════════════════════════════
  try {
    await page.goto(BASE + '/v2/plugins/editor/99999999', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-load-error"]', { timeout: 12000 });
    const errText = ((await t('ped-load-error').textContent().catch(() => '')) || '').trim();
    await shot('24-editor-404');
    step('16 editor unknown id -> load error banner', errText.length > 0, `err="${errText.slice(0, 100)}"`);
  } catch (e) { step('16 editor 404', false, String(e).slice(0, 200)); }

  // final gateway log lines
  const logAll = gwLoadedNew(logBefore0);
  fs.appendFileSync(`${DIR}/sharedchain-log.txt`, ['# all Config loaded lines during R3 run:', ...logAll.map((l) => 'ALL     ' + l)].join('\n'));

  // safety: cache definition must be DISABLED at end
  try {
    const chainFinal = await api('/v1/plugins/global-chain');
    fs.writeFileSync(`${DIR}/globalchain-final.json`, JSON.stringify(chainFinal.data, null, 2));
    const cache2 = (chainFinal.data?.chain || []).find((c) => String(c.binding_id) === '2');
    if (cache2 && cache2.plugin_status === 'ENABLED') {
      await api('/v1/plugins/-2/disable', 'POST');
      const chainRe = await api('/v1/plugins/global-chain');
      fs.writeFileSync(`${DIR}/globalchain-final.json`, JSON.stringify(chainRe.data, null, 2));
      step('safety cache disabled at end', true, 'was left enabled');
    } else { step('safety cache disabled at end', cache2?.plugin_status === 'DISABLED', `plugin_status=${cache2?.plugin_status}`); }
  } catch (e) { step('safety cache check', false, String(e).slice(0, 160)); }

  fs.writeFileSync(`${DIR}/steps-r3.json`, JSON.stringify(report, null, 2));
  console.log('R3 DRIVER DONE (logins: ' + report.logins + ' relogins: ' + report.relogins + ', steps: ' + report.steps.length + ')');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); report.fatal = String(e).slice(0, 400); saveReport(); process.exit(1); });
