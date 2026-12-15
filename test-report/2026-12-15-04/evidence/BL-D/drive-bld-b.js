/* BL-D part B: clean groovy flow redo, reorder evidence+restore, shared placecfg (form/json),
 * route segment bind/override/negative/sort/unbind, editor 404. */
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
      await page.locator('button').filter({ hasText: /登录|登入/ }).first().click();
      await page.waitForSelector('body:not(:has(input[type="password"]:visible))', { timeout: 25000 });
      report.logins++;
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

  // ══ 1. groovy clean redo: create -> edit -> delete ═══════════════════
  await loginIfNeeded('/v2/plugins/editor/new');
  try {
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
    const preRows = await any('[data-testid^="plg-row-"]').count();
    const row = any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' });
    const cnt = await row.count();
    let newRowId = null;
    if (cnt > 0) newRowId = (await row.first().getAttribute('data-testid')).replace('plg-row-', '');
    await shot('05-create-groovy');
    step('05 create groovy clean', newRowId != null && preRows === 10, `rows=${preRows} rowId=${newRowId} (create adds 9->10)`);
    global.__gid = newRowId;
  } catch (e) { step('05 create groovy clean', false, String(e).slice(0, 140)); }
  const gid = global.__gid;
  if (gid) {
    try {
      await t(`plg-act-edit-${gid}`).click();
      await page.waitForSelector('[data-testid="ped-f-remark"]', { timeout: 15000 });
      await sleep(600);
      await t('ped-f-remark').fill('BL-D 回归临时插件');
      await t('ped-save').click();
      await sleep(1500);
      const remarkVal = await t('ped-f-remark').inputValue().catch(() => '');
      await shot('06-edit');
      step('06 edit remark saved', remarkVal.includes('BL-D'), `remark="${remarkVal}"`);
    } catch (e) { step('06 edit remark saved', false, String(e).slice(0, 140)); }
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
      await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
      await t(`plg-act-delete-${gid}`).click();
      await confirmDialog();
      await sleep(1400);
      const gone = await any('[data-testid^="plg-row-"]').filter({ hasText: 'e2e_bld_groovy' }).count();
      await shot('07-delete-groovy');
      step('07 delete groovy', gone === 0, `remaining=${gone}`);
    } catch (e) { step('07 delete groovy', false, String(e).slice(0, 140)); }
  }

  // ══ 2. reorder evidence + restore ════════════════════════════════════
  try {
    const chainReordered = await api('/v1/plugins/global-chain');
    const ids = (chainReordered.data?.chain || []).map((c) => String(c.binding_id));
    fs.writeFileSync(`${DIR}/globalchain-reordered.json`, JSON.stringify(chainReordered.data, null, 2));
    step('09e reorder persisted (API order)', ids[0] === '8', `binding_ids=${ids.join(',')}`);
    const put = await api('/v1/plugins/global-chain/sort', 'PUT', { binding_ids: ['1', '2', '3', '4', '5', '6', '7', '8', '9'] });
    step('10 PUT sort restore', put.status === 200 && (put.code === 0 || put.code === undefined || put.code === null), `status=${put.status} code=${put.code}`);
    await sleep(800);
    const chainRestored = await api('/v1/plugins/global-chain');
    const ids2 = (chainRestored.data?.chain || []).map((c) => String(c.binding_id));
    fs.writeFileSync(`${DIR}/globalchain-restored.json`, JSON.stringify(chainRestored.data, null, 2));
    step('10b chain order restored', ids2.join(',') === '1,2,3,4,5,6,7,8,9', `binding_ids=${ids2.join(',')}`);
    // UI evidence: open shared panel, verify display order back to enabled-first
    await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(800);
    const domOrder = await cardOrder('scp');
    await shot('10-restore');
    step('10c UI order restored', domOrder.join(',') === 'scp-card-5,scp-card-6,scp-card-9,scp-card-1,scp-card-2,scp-card-3,scp-card-4,scp-card-7,scp-card-8', `dom=${domOrder.join(',')}`);
  } catch (e) { step('10 restore chain', false, String(e).slice(0, 140)); }

  // ══ 3. shared placecfg on logging binding 5 (form mode default) ══════
  try {
    await t('scp-placecfg-5').click();
    await page.waitForSelector('[data-testid="scp-placecfg-dialog"]', { timeout: 8000 });
    await sleep(800);
    const jsonBtn = t('scp-placecfg-mode-json');
    const jsonAvail = await jsonBtn.isVisible().catch(() => false);
    let mode = 'form';
    if (jsonAvail) { await jsonBtn.click(); await sleep(500); mode = 'json'; }
    const inputT = t('scp-placecfg-input');
    await inputT.waitFor({ state: 'visible', timeout: 8000 });
    await inputT.fill('{"logRequestBody": true}');
    await shot('11a-placement-config-filled');
    await t('scp-placecfg-save').click();
    await sleep(1400);
    const effective1 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '');
    const err1 = ((await t('scp-placecfg-error').textContent().catch(() => '')) || '').trim();
    await shot('11-placement-config');
    step('11 placement config saved (logging b5)', !err1 && effective1.includes('logRequestBody'), `mode=${mode} effective="${effective1.trim().slice(0, 120)}" err="${err1}"`);

    await inputT.fill('');
    await sleep(200);
    await t('scp-placecfg-save').click();
    await sleep(1400);
    const effective2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('11b-placement-restored');
    step('11b placement restored to {}', effective2 === '{}' || effective2 === '', `effective="${effective2.slice(0, 80)}"`);
    await t('scp-placecfg-cancel').click();
    await sleep(400);
  } catch (e) { step('11 shared placecfg', false, String(e).slice(0, 160)); }

  // ══ 4. route segment on node -201 ════════════════════════════════════
  let newBindingId = null;
  try {
    await page.goto(BASE + '/v2/routes/topology', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="topo-node-dispatch--201"]', { timeout: 25000 });
    await sleep(600);
    await t('topo-node-dispatch--201').click();
    await page.waitForSelector('[data-testid="rpp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="rpp-card-"]', { timeout: 10000 });
    await sleep(600);
    const beforeCards = await cardOrder('rpp');
    await shot('12a-route-panel-before');
    step('12a route panel shows binding', beforeCards.includes('rpp-card-10'), `cards=${beforeCards.join(',')}`);

    await t('rpp-add').click();
    await page.waitForSelector('[data-testid="rpp-add-picker"]', { timeout: 8000 });
    await sleep(400);
    await t('rpp-pick--2').click();
    await sleep(1500);
    const afterCards = await cardOrder('rpp');
    const added = afterCards.filter((c) => !beforeCards.includes(c));
    newBindingId = added.length ? added[0].replace('rpp-card-', '') : null;
    await shot('12-route-bind');
    step('12 bind cache to route -201', newBindingId != null, `newBindingId=${newBindingId} cards=${afterCards.join(',')}`);
  } catch (e) { step('12 route bind', false, String(e).slice(0, 160)); }

  // 13. placement override on the new binding
  if (newBindingId) {
    try {
      await t(`rpp-placecfg-${newBindingId}`).click();
      await page.waitForSelector('[data-testid="rpp-placecfg-dialog"]', { timeout: 8000 });
      await sleep(800);
      const jsonBtn = t('rpp-placecfg-mode-json');
      if (await jsonBtn.isVisible().catch(() => false)) { await jsonBtn.click(); await sleep(500); }
      const inputT = t('rpp-placecfg-input');
      await inputT.waitFor({ state: 'visible', timeout: 8000 });
      await inputT.fill('{"ttlSeconds": 30}');
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const eff1 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '');
      const err1 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('13-override');
      step('13 route override saved', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.trim().slice(0, 120)}" err="${err1}"`);
    } catch (e) { step('13 route override', false, String(e).slice(0, 160)); }

    // 16. negative: invalid JSON then unknown field
    try {
      await t(`rpp-placecfg-${newBindingId}`).click();
      await page.waitForSelector('[data-testid="rpp-placecfg-dialog"]', { timeout: 8000 });
      await sleep(600);
      const jsonBtn = t('rpp-placecfg-mode-json');
      if (await jsonBtn.isVisible().catch(() => false)) { await jsonBtn.click(); await sleep(500); }
      const inputT = t('rpp-placecfg-input');
      await inputT.waitFor({ state: 'visible', timeout: 8000 });
      await inputT.fill('{"ttlSeconds":');
      await sleep(400);
      const errTxt = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('16a-config-invalid-json');
      await t('rpp-placecfg-save').click();
      await sleep(900);
      const stillOpen = await t('rpp-placecfg-dialog').isVisible().catch(() => false);
      await shot('16-config-invalid');
      step('16 invalid JSON blocked', stillOpen && errTxt.includes('JSON'), `err="${errTxt}" dialogStillOpen=${stillOpen}`);

      await inputT.fill('{"unknownFieldXyz": 1}');
      await sleep(300);
      const errTxt2 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effU = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('16b unknown field accepted?', errTxt2 === '' , `err="${errTxt2}" effectiveAfter="${effU.slice(0, 80)}"`);

      // clean override back to {} before unbind
      await inputT.fill('');
      await sleep(200);
      await t('rpp-placecfg-save').click();
      await sleep(1200);
      const effC = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('16c override cleared', effC === '{}' || effC === '', `effective="${effC.slice(0, 60)}"`);
      await t('rpp-placecfg-cancel').click();
      await sleep(400);
    } catch (e) { step('16 negative cases', false, String(e).slice(0, 160)); }

    // 15. sort: drag cache binding above rate-limiter binding, then restore
    try {
      const cardsNow = await cardOrder('rpp');
      if (cardsNow.length >= 2) {
        const first = cardsNow[0]; const second = cardsNow[1];
        await t(first.replace('rpp-card-', 'rpp-drag-')).scrollIntoViewIfNeeded().catch(() => {});
        await page.locator(`[data-testid="${second}"]`).scrollIntoViewIfNeeded().catch(() => {});
        const sb = await t(first).boundingBox(); const db = await t(second).boundingBox();
        await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
        await page.mouse.down();
        for (let i = 1; i <= 10; i++) {
          await page.mouse.move(sb.x + (db.x - sb.x) * (i / 10) + sb.width / 2, sb.y + (db.y - sb.y) * (i / 10) + sb.height / 2);
          await sleep(40);
        }
        await page.mouse.up();
        await sleep(900);
        const afterDrag = await cardOrder('rpp');
        const changed = afterDrag.join(',') !== cardsNow.join(',');
        await shot('15-sort');
        step('15 route segment drag sort', changed, `before=${cardsNow.join(',')} after=${afterDrag.join(',')}`);
        if (changed) {
          // drag back to original
          const newFirst = afterDrag[0];
          const target = cardsNow[0];
          if (newFirst !== target) {
            const sb2 = await t(newFirst).boundingBox(); const db2 = await t(target).boundingBox();
            await page.mouse.move(sb2.x + sb2.width / 2, sb2.y + sb2.height / 2);
            await page.mouse.down();
            for (let i = 1; i <= 10; i++) {
              await page.mouse.move(sb2.x + (db2.x - sb2.x) * (i / 10) + sb2.width / 2, sb2.y + (db2.y - sb2.y) * (i / 10) + sb2.height / 2);
              await sleep(40);
            }
            await page.mouse.up();
            await sleep(900);
          }
          const restored = await cardOrder('rpp');
          step('15b route sort restored', restored.join(',') === cardsNow.join(','), `order=${restored.join(',')}`);
        }
      }
    } catch (e) { step('15 route sort', false, String(e).slice(0, 160)); }

    // 14. unbind restore
    try {
      await t(`rpp-unbind-${newBindingId}`).click();
      await confirmDialog();
      await sleep(1400);
      const cardsEnd = await cardOrder('rpp');
      await shot('14-unbind');
      step('14 unbind restored', !cardsEnd.includes(`rpp-card-${newBindingId}`), `cards=${cardsEnd.join(',')}`);
    } catch (e) { step('14 unbind', false, String(e).slice(0, 160)); }
  }

  // ══ 5. editor 404 for deleted plugin ═════════════════════════════════
  try {
    await page.goto(BASE + '/v2/plugins/editor/99999999', { waitUntil: 'domcontentloaded' });
    await page.waitForSelector('[data-testid="ped-load-error"]', { timeout: 12000 });
    const errText = ((await t('ped-load-error').textContent().catch(() => '')) || '').trim();
    await shot('17-editor-404');
    step('17 editor unknown id -> load error banner', errText.length > 0, `err="${errText.slice(0, 100)}"`);
  } catch (e) { step('17 editor 404', false, String(e).slice(0, 140)); }

  fs.writeFileSync(`${DIR}/steps-b.json`, JSON.stringify(report, null, 2));
  console.log('PART-B DONE (logins: ' + report.logins + ')');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/steps-b.json`, JSON.stringify(report, null, 2)); process.exit(1); });
