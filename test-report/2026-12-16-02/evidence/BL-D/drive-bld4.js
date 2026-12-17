/* BL-D round 4 driver (019da6e): O6 fix verification (MAIN) + O1 footer + 12-step sweep.
 * No product code changes. Safe toggles only (cache definition enable/disable, restored).
 * Evidence -> /tmp/gw4j-regress4/BL-D/
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');

const BASE = 'http://localhost:9302';
const DIR = '/tmp/gw4j-regress4/BL-D';
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log';
const report = { consoleErrors: [], pageErrors: [], badResponses: [], steps: [], logins: 0, relogins: 0, observations: {} };
const DONE = [];

function saveReport() { fs.writeFileSync(`${DIR}/steps-r4.json`, JSON.stringify(report, null, 2)); }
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
  async function jsonPaneText(dialogTid) {
    const dlg = t(dialogTid);
    const cm = dlg.locator('.cm-content').last();
    if (await cm.count() > 0 && await cm.isVisible().catch(() => false)) {
      return ((await cm.textContent().catch(() => '')) || '').trim();
    }
    const ta = dlg.locator('textarea').last();
    if (await ta.count() > 0) { return ((await ta.inputValue().catch(() => '')) || '').trim(); }
    return '';
  }
  async function openPlacecfg(pfx, bindingId) {
    await t(`${pfx}-placecfg-${bindingId}`).click();
    await page.waitForSelector(`[data-testid="${pfx}-placecfg-dialog"]`, { timeout: 8000 });
    await sleep(700);
  }
  async function modeState(pfx) {
    const f = t(`${pfx}-placecfg-mode-form`);
    const j = t(`${pfx}-placecfg-mode-json`);
    const fp = (await f.count() > 0) ? await f.getAttribute('aria-pressed').catch(() => null) : null;
    const jp = (await j.count() > 0) ? await j.getAttribute('aria-pressed').catch(() => null) : null;
    return { hasToggle: await f.count() > 0, formPressed: fp, jsonPressed: jp, mode: jp === 'true' ? 'json' : (fp === 'true' ? 'form' : 'unknown') };
  }
  async function switchJsonMode(pfx) {
    const jsonBtn = t(`${pfx}-placecfg-mode-json`);
    if (await jsonBtn.isVisible().catch(() => false)) {
      const st = await modeState(pfx);
      if (st.mode !== 'json') { await jsonBtn.click(); await sleep(500); }
      return true;
    }
    return false;
  }
  async function switchFormMode(pfx) {
    const formBtn = t(`${pfx}-placecfg-mode-form`);
    if (await formBtn.isVisible().catch(() => false)) {
      const st = await modeState(pfx);
      if (st.mode !== 'form') { await formBtn.click(); await sleep(700); }
      return true;
    }
    return false;
  }
  async function closePlacecfg(pfx) {
    const cancel = t(`${pfx}-placecfg-cancel`);
    if (await cancel.isVisible().catch(() => false)) { await cancel.click(); await sleep(400); }
  }
  async function fillFirstNumberInput(dialogTid, val) {
    const inp = t(dialogTid).locator('.el-input-number input').first();
    await inp.scrollIntoViewIfNeeded();
    await inp.click();
    const isMac = process.platform === 'darwin';
    await page.keyboard.press(isMac ? 'Meta+A' : 'Control+A');
    await page.keyboard.insertText(val);
    await page.keyboard.press('Tab');
    await sleep(500);
  }
  async function dumpBinding2(tag) {
    const chain = await api('/v1/plugins/global-chain');
    const b2 = (chain.data?.chain || []).find((c) => String(c.binding_id) === '2');
    fs.writeFileSync(`${DIR}/${tag}.json`, JSON.stringify({ status: chain.status, binding2: b2 }, null, 2));
    return b2;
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

  // ══ Phase 0: baseline archive (before any mutation) ═══════════════════
  try {
    const chain0 = await api('/v1/plugins/global-chain');
    fs.writeFileSync(`${DIR}/globalchain-before.json`, JSON.stringify(chain0.data, null, 2));
    const b2cfg = (chain0.data?.chain || []).find((c) => String(c.binding_id) === '2')?.binding_config;
    step('00 baseline archived', chain0.status === 200 && (chain0.data?.chain || []).length === 10, `chain=${(chain0.data?.chain || []).length} b2cfg=${b2cfg}`);
  } catch (e) { step('00 baseline archive', false, String(e).slice(0, 160)); }

  // ══ O6 MAIN: skeleton after fix + direct-save diff (cache b2, has schema) ═
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
      await sleep(700);
    }
    await openPlacecfg('scp', '2');
    const hint = ((await page.locator('.placecfg-hint').first().textContent().catch(() => '')) || '').trim();
    const st0 = await modeState('scp');
    report.observations.O6 = { defaultMode: st0.mode, hasToggle: st0.hasToggle, hint };
    // if dialog opened in form mode, the hidden text is already synced by onFormModel; switch to JSON to see skeleton
    const wentJson = await switchJsonMode('scp');
    await sleep(400);
    const skeleton = await jsonPaneText('scp-placecfg-dialog');
    let skeletonKeys = []; let skeletonParseOk = false; let skeletonHasMode = skeleton.includes('"mode"');
    try { const o = JSON.parse(skeleton); skeletonKeys = Object.keys(o); skeletonParseOk = true; } catch {}
    fs.writeFileSync(`${DIR}/01-skeleton-text.json`, JSON.stringify({ defaultMode: st0.mode, wentJson, skeleton, skeletonParseOk, skeletonKeys, skeletonHasMode }, null, 2));
    await shot('01-json-skeleton');
    const skeletonClean = skeletonParseOk && skeletonKeys.length === 0;
    step('O6-a skeleton after fix is {} (R3 was 9 keys incl mode:"")', skeletonClean, `defaultMode=${st0.mode} skeleton="${skeleton.slice(0, 120)}" keys=${skeletonKeys.length} hasModeKey=${skeletonHasMode}`);

    // direct save skeleton as-is -> binding_config must not gain schema keys
    await t('scp-placecfg-save').click();
    await sleep(1800);
    const b2a = await dumpBinding2('02-after-save-bindingconfig');
    let savedKeys = []; try { savedKeys = Object.keys(JSON.parse(b2a?.binding_config || 'null') || {}); } catch { savedKeys = ['<unparsable>']; }
    await shot('02a-o6-direct-saved');
    report.observations.O6.directSaveKeys = savedKeys;
    report.observations.O6.directSaveBindingConfig = b2a?.binding_config;
    const directClean = (b2a?.binding_config || '{}') === '{}' || b2a?.binding_config === null || (savedKeys.length === 1 && savedKeys[0] !== 'mode' && JSON.stringify(JSON.parse(b2a.binding_config || '{}')) === '{}');
    step('O6-b direct skeleton save writes {} (no 9-key pollution, no mode:"")', directClean, `binding_config=${String(b2a?.binding_config).slice(0, 200)} keys=${savedKeys.join(',')}`);
    DONE.push('o6-direct-save');

    // O6-c: user modifies ttlSeconds=30 in FORM mode -> only that key written (diff semantics)
    const wentForm = await switchFormMode('scp');
    await sleep(600);
    await fillFirstNumberInput('scp-placecfg-dialog', '30');
    await sleep(400);
    const wentJson2 = await switchJsonMode('scp');
    await sleep(300);
    const diffJson = await jsonPaneText('scp-placecfg-dialog');
    let diffKeys = []; let diffVal = null;
    try { const o = JSON.parse(diffJson); diffKeys = Object.keys(o); diffVal = o.ttlSeconds; } catch {}
    fs.writeFileSync(`${DIR}/02b-formdiff-json-text.json`, JSON.stringify({ wentForm, wentJson2, diffJson, diffKeys }, null, 2));
    await shot('02b-o6-formdiff-json');
    const diffClean = diffKeys.length === 1 && diffKeys[0] === 'ttlSeconds' && String(diffVal) === '30';
    step('O6-c form edit ttlSeconds=30 -> JSON shows only {"ttlSeconds":30}', diffClean, `json="${diffJson.slice(0, 140)}" keys=${diffKeys.join(',')}`);

    await t('scp-placecfg-save').click();
    await sleep(1800);
    const b2c = await dumpBinding2('02c-after-formdiff-save-bindingconfig');
    let cKeys = []; try { cKeys = Object.keys(JSON.parse(b2c?.binding_config || '{}')); } catch {}
    await shot('02c-o6-formdiff-saved');
    report.observations.O6.formDiffSaveKeys = cKeys;
    report.observations.O6.formDiffBindingConfig = b2c?.binding_config;
    const cClean = cKeys.length === 1 && cKeys[0] === 'ttlSeconds';
    step('O6-d binding_config after form diff save = {"ttlSeconds":30} only', cClean, `binding_config=${String(b2c?.binding_config).slice(0, 160)} keys=${cKeys.join(',')}`);
    DONE.push('o6-formdiff');

    // O6-e: reopen -> pre-existing override preserved (seed keep), save again unchanged
    await closePlacecfg('scp');
    await sleep(400);
    await openPlacecfg('scp', '2');
    const stR = await modeState('scp');
    await switchJsonMode('scp');
    await sleep(300);
    const reopenJson = await jsonPaneText('scp-placecfg-dialog');
    await t('scp-placecfg-save').click();
    await sleep(1600);
    const b2e = await dumpBinding2('02d-after-reopen-save-bindingconfig');
    await shot('02d-o6-override-preserved');
    const preserved = (b2e?.binding_config || '') === '{"ttlSeconds": 30}' || (b2e?.binding_config || '').replace(/\s+/g, '') === '{"ttlSeconds":30}';
    report.observations.O6.reopenJsonText = reopenJson;
    report.observations.O6.reopenMode = stR.mode;
    report.observations.O6.reopenSaveBindingConfig = b2e?.binding_config;
    step('O6-e reopen keeps pre-existing override, save writes no extra keys', preserved, `mode=${stR.mode} json="${reopenJson.slice(0, 100)}" saved=${String(b2e?.binding_config).slice(0, 120)}`);

    // O6-f restore {}
    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1500);
    const b2f = await dumpBinding2('02e-after-restore-bindingconfig');
    await shot('02e-o6-restored');
    step('O6-f binding_config restored {}', (b2f?.binding_config || '{}') === '{}' || b2f?.binding_config === null, `binding_config=${b2f?.binding_config}`);
    DONE.push('o6-restored');
    await closePlacecfg('scp');
  } catch (e) {
    step('O6 flow', false, String(e).slice(0, 240));
    try { await api('/v1/plugins/global-chain/2', 'PUT', { binding_config: '{}' }); } catch {}
    await closePlacecfg('scp');
  }
  saveReport();

  // ══ O1: footer under default + three filters (03-footer.png) ══════════
  try {
    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 20000 });
    await sleep(900);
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
    const rows0 = await any('[data-testid^="plg-row-"]').count(); const f0 = await readFooter();
    o1.push({ filter: 'ALL', rows: rows0, footer: f0, match: rows0 === 9 && /共\s*9/.test(f0) });
    await shot('03-footer');
    await pickSeg('plg-f-type', '内置');
    const nType = await any('[data-testid^="plg-row-"]').count(); const fT = await readFooter();
    o1.push({ filter: 'type=BUILTIN', rows: nType, footer: fT, match: nType === 9 && /共\s*9/.test(fT) });
    await shot('04-filter-type');
    await pickSeg('plg-f-type', '全部');
    await pickSeg('plg-f-status', '已启用');
    const nEn = await any('[data-testid^="plg-row-"]').count(); const fE = await readFooter();
    o1.push({ filter: 'status=ENABLED', rows: nEn, footer: fE, match: nEn === 3 && /共\s*3/.test(fE) });
    await shot('05-filter-status');
    await pickSeg('plg-f-status', '全部');
    await pickSeg('plg-f-placement', '在共享段');
    const nSh = await any('[data-testid^="plg-row-"]').count(); const fS = await readFooter();
    o1.push({ filter: 'placement=SHARED', rows: nSh, footer: fS, match: nSh === 9 && /共\s*9/.test(fS) });
    await shot('06-filter-placement');
    await pickSeg('plg-f-placement', '全部');
    await sleep(400);
    report.observations.O1 = { checks: o1, note: 'footer total vs actual rows under default + 3 filters' };
    const allMatch = o1.every((x) => x.match);
    await shot('07-list');
    step('O1 footer matches rows in 3 filters + default', allMatch, JSON.stringify(o1.map((x) => `${x.filter}:rows=${x.rows},footer=${x.footer}`)));
  } catch (e) { step('O1 footer', false, String(e).slice(0, 200)); }
  saveReport();

  // ══ Groovy create (not enabled) + delete ══════════════════════════════
  let gid = null;
  try {
    await page.goto(BASE + '/v2/plugins/editor/new', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-f-name"]', { timeout: 15000 });
    await t('ped-f-name').fill('e2e_bld4_groovy');
    await t('ped-f-plugin-id').fill('e2e_bld4_groovy');
    await t('ped-f-type').locator('button', { hasText: 'Groovy' }).first().click();
    await sleep(500);
    await t('ped-f-script').fill('return chain.execute(exchange)');
    await t('ped-save').click();
    await page.waitForURL(/\/v2\/plugins$/, { timeout: 15000 });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await sleep(800);
    const preRows = await any('[data-testid^="plg-row-"]').count();
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld4_groovy' });
    if (await row.count() > 0) gid = (await row.first().getAttribute('data-testid')).replace('plg-row-', '');
    await shot('08-groovy-created');
    step('01 groovy created (not enabled) 9->10', gid != null && preRows === 10, `rows=${preRows} rowId=${gid}`);
    DONE.push('groovy-created');
  } catch (e) { step('01 groovy create', false, String(e).slice(0, 200)); }
  if (gid) {
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      await t(`plg-act-delete-${gid}`).click();
      await confirmDialog();
      await sleep(1500);
      const gone = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld4_groovy' }).count();
      await shot('09-groovy-deleted');
      step('01b groovy deleted 10->9', gone === 0, `remaining=${gone}`);
      DONE.push('groovy-deleted');
    } catch (e) { step('01b groovy delete', false, String(e).slice(0, 200)); }
  }
  if (!DONE.includes('groovy-deleted') && gid) {
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      const left = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld4_groovy' });
      if (await left.count() > 0) { await t(`plg-act-delete-${gid}`).click(); await confirmDialog(); await sleep(1200); }
      step('groovy leftover deleted', (await left.count()) === 0, 'safety path');
      DONE.push('groovy-deleted');
    } catch (e) { step('groovy leftover', false, String(e).slice(0, 160)); }
  }
  saveReport();

  // ══ Shared chain: panel + cache enable (sharedChain 3->4) + disable ═══
  try {
    await loginIfNeeded('/v2/plugins');
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(900);
    const cards = await cardOrder('scp');
    await shot('10-shared-panel');
    step('02 shared panel 9 cards', cards.length === 9, `cards=${cards.map((c) => c.replace('scp-card-', '')).join(',')}`);

    const l0 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await sleep(1800);
    const cacheState = await t('scp-card-2').getAttribute('data-state');
    const logEnable = gwLoadedNew(l0);
    await shot('11-shared-enable');
    const has4 = logEnable.some((l) => l.includes('sharedChain=4'));
    step('03 enable cache (sharedChain 3->4)', cacheState === 'enabled' && has4, `state=${cacheState} gwlog=${logEnable.length} hasSharedChain4=${has4}`);
    DONE.push('cache-enabled');

    const l1 = gwLoadedSnapshot();
    await t('scp-switch--2').click();
    await confirmDialog();
    await sleep(1800);
    const cacheState2 = await t('scp-card-2').getAttribute('data-state');
    const logDisable = gwLoadedNew(l1);
    await shot('12-shared-disable-restore');
    const has3 = logDisable.some((l) => l.includes('sharedChain=3'));
    step('04 disable cache restored (4->3)', cacheState2 === 'disabled' && has3, `state=${cacheState2} gwlog=${logDisable.length} hasSharedChain3=${has3}`);
    DONE.push('cache-toggled-back');
    fs.writeFileSync(`${DIR}/sharedchain-log.txt`, [
      '# gateway-9300.log new "Config loaded" lines during BL-D R4 shared-chain ops',
      '# enable cache:', ...logEnable.map((l) => 'ENABLE  ' + l),
      '# disable cache:', ...logDisable.map((l) => 'DISABLE ' + l)
    ].join('\n'));
  } catch (e) {
    step('02-04 shared enable/disable', false, String(e).slice(0, 200));
    try {
      const st = await t('scp-card-2').getAttribute('data-state').catch(() => null);
      if (st === 'enabled') { await t('scp-switch--2').click(); await confirmDialog(); await sleep(1200); step('cache leftover disabled', (await t('scp-card-2').getAttribute('data-state')) === 'disabled', 'safety'); DONE.push('cache-toggled-back'); }
    } catch (e2) { step('cache safety', false, String(e2).slice(0, 120)); }
  }
  saveReport();

  // ══ Shared drag reorder + PUT restore per archive ═════════════════════
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(700);
    }
    const chainBefore = await api('/v1/plugins/global-chain');
    const beforeItems = chainBefore.data?.chain || [];
    const beforeOrder = beforeItems.map((c) => String(c.binding_id));

    await dragTo('[data-testid="scp-card-8"]', '[data-testid="scp-card-5"]', '12a-shared-mid-drag');
    const afterCards = await cardOrder('scp');
    await shot('13-shared-reorder');
    const chainRe = await api('/v1/plugins/global-chain');
    const reItems = chainRe.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-reordered.json`, JSON.stringify(chainRe.data, null, 2));
    const reOrder = reItems.map((c) => String(c.binding_id));
    step('05 shared drag reorder persisted (API)', reOrder[0] === '8', `binding_ids=${reOrder.join(',')} domCards=${afterCards.map((c) => c.replace('scp-card-', '')).join(',')}`);
    DONE.push('reordered');

    const put = await api('/v1/plugins/global-chain/sort', 'PUT', { binding_ids: beforeOrder });
    const chainRe2 = await api('/v1/plugins/global-chain');
    const re2Items = chainRe2.data?.chain || [];
    fs.writeFileSync(`${DIR}/globalchain-restored.json`, JSON.stringify(chainRe2.data, null, 2));
    const re2Order = re2Items.map((c) => String(c.binding_id));
    const re2Sort = re2Items.map((c) => `${c.binding_id}:${c.sort_order}`);
    await shot('14-sort-restored');
    step('06 PUT sort restore per archive', put.status === 200 && (put.code === 0 || put.code == null) && re2Order.join(',') === beforeOrder.join(','), `status=${put.status} order=${re2Order.join(',')} sort=${re2Sort.join(',')}`);
    DONE.push('reorder-restored');
  } catch (e) { step('05-06 shared reorder+restore', false, String(e).slice(0, 200)); }
  saveReport();

  // ══ Placement override + effective merge live + clear restore ═════════
  try {
    if (!(await t('scp-panel').isVisible().catch(() => false))) {
      await t('plg-open-shared').click();
      await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
      await sleep(700);
    }
    await openPlacecfg('scp', '2');
    await switchJsonMode('scp');
    await cmFill('scp-placecfg-dialog', '{"ttlSeconds": 30}');
    await t('scp-placecfg-save').click();
    await sleep(1600);
    const eff1 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    const err1 = ((await t('scp-placecfg-error').textContent().catch(() => '')) || '').trim();
    await shot('15-placecfg-override');
    step('07 placement override + effective merge', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 160)}" err="${err1}"`);
    DONE.push('placecfg-saved');

    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1500);
    const eff2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('16-placecfg-restored');
    step('08 placement cleared {}', eff2 === '{}' || eff2 === '', `effective="${eff2.slice(0, 80)}"`);
    DONE.push('placecfg-restored');
    await closePlacecfg('scp');
  } catch (e) { step('07-08 placement config', false, String(e).slice(0, 200)); await closePlacecfg('scp'); }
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
    await shot('17-route-panel');
    step('09 route panel shows b10', beforeCards.includes('rpp-card-10'), `cards=${beforeCards.join(',')}`);

    await t('rpp-add').click();
    await page.waitForSelector('[data-testid="rpp-add-picker"]', { timeout: 8000 });
    await sleep(500);
    await t('rpp-pick-cache').click();
    await sleep(1800);
    const afterCards = await cardOrder('rpp');
    const added = afterCards.filter((c) => !beforeCards.includes(c));
    newBindingId = added.length ? added[0].replace('rpp-card-', '') : null;
    await shot('18-route-bind');
    step('10 bind cache to route -201', newBindingId != null, `newBindingId=${newBindingId} cards=${afterCards.join(',')}`);
    DONE.push('route-bound');
  } catch (e) { step('09-10 route bind', false, String(e).slice(0, 200)); }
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
      await shot('19-route-override');
      step('11a route override + effective merge', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.slice(0, 140)}" err="${err1}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effC = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('11b route override cleared', effC === '{}' || effC === '', `effective="${effC.slice(0, 60)}"`);
      await closePlacecfg('rpp');
      DONE.push('route-override-restored');
    } catch (e) { step('11 route override', false, String(e).slice(0, 200)); await closePlacecfg('rpp'); }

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
      await shot('20-invalid-json');
      await t('rpp-placecfg-save').click();
      await sleep(800);
      const stillOpen = await t('rpp-placecfg-dialog').isVisible().catch(() => false);
      step('12 invalid JSON blocked', errTxt.length > 0 && stillOpen, `err="${errTxt.slice(0, 120)}" dialogStillOpen=${stillOpen} fmtDisabled=${fmtDisabled}`);

      // unknown key behavior (O5)
      await cmFill('rpp-placecfg-dialog', '{"unknownFieldXyz": 1}');
      await sleep(300);
      const errTxt2 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await t('rpp-placecfg-save').click();
      await sleep(1500);
      const effU = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      await shot('21-unknown-key');
      report.observations.O5 = { invalidJsonErr: errTxt, unknownKeyErr: errTxt2, effectiveAfterUnknown: effU };
      step('13 unknown key silently accepted', errTxt2 === '' && effU.includes('unknownFieldXyz'), `err="${errTxt2}" effective="${effU.slice(0, 100)}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effC2 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('13b unknown key cleared', effC2 === '{}' || effC2 === '', `effective="${effC2.slice(0, 60)}"`);
      await closePlacecfg('rpp');
      DONE.push('negatives-done');
    } catch (e) { step('12-13 negatives', false, String(e).slice(0, 200)); await closePlacecfg('rpp'); }

    // unbind restore
    try {
      await t(`rpp-unbind-${newBindingId}`).click();
      await confirmDialog();
      await sleep(1600);
      const cardsEnd = await cardOrder('rpp');
      await shot('22-route-unbind');
      step('14 unbind restored', !cardsEnd.includes(`rpp-card-${newBindingId}`), `cards=${cardsEnd.join(',')}`);
      DONE.push('route-unbound');
    } catch (e) { step('14 unbind', false, String(e).slice(0, 200)); }
  }
  saveReport();

  // ══ Deleted plugin editor fallback ════════════════════════════════════
  try {
    await page.goto(BASE + '/v2/plugins/editor/99999999', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-load-error"]', { timeout: 12000 });
    const errText = ((await t('ped-load-error').textContent().catch(() => '')) || '').trim();
    await shot('23-editor-404');
    step('15 editor unknown id -> load error banner', errText.length > 0, `err="${errText.slice(0, 100)}"`);
  } catch (e) { step('15 editor 404', false, String(e).slice(0, 200)); }

  // final gateway log lines
  const logAll = gwLoadedNew(logBefore0);
  fs.appendFileSync(`${DIR}/sharedchain-log.txt`, ['# all Config loaded lines during R4 run:', ...logAll.map((l) => 'ALL     ' + l)].join('\n'));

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

  fs.writeFileSync(`${DIR}/steps-r4.json`, JSON.stringify(report, null, 2));
  console.log('R4 DRIVER DONE (logins: ' + report.logins + ' relogins: ' + report.relogins + ', steps: ' + report.steps.length + ')');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); report.fatal = String(e).slice(0, 400); saveReport(); process.exit(1); });
