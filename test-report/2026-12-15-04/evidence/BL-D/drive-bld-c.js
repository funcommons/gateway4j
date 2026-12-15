/* BL-D part C: shared placecfg via CodeMirror, route segment full flow, done-state checks. */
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
      await page.locator('button').filter({ hasText: /登录/ }).first().click();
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
  // type JSON into FcCodeEditor (CM6): click cm-content, select all, insertText
  async function cmFill(dialogTid, text) {
    const cm = t(dialogTid).locator('.cm-content').last();
    await cm.click();
    const isMac = process.platform === 'darwin';
    await page.keyboard.press(isMac ? 'Meta+A' : 'Control+A');
    if (text === '') { await page.keyboard.press('Backspace'); } else { await page.keyboard.insertText(text); }
    await sleep(300);
  }
  async function openPlacecfgJson(pfx, bindingId) {
    await t(`${pfx}-placecfg-${bindingId}`).click();
    await page.waitForSelector(`[data-testid="${pfx}-placecfg-dialog"]`, { timeout: 8000 });
    await page.waitForSelector(`[data-testid="${pfx}-placecfg-mode-json"]`, { timeout: 8000 });
    await t(`${pfx}-placecfg-mode-json`).click();
    await sleep(600);
    await t(`${pfx}-placecfg-input`).waitFor({ state: 'attached', timeout: 8000 });
  }
  async function closePlacecfg(pfx) {
    const cancel = t(`${pfx}-placecfg-cancel`);
    if (await cancel.isVisible().catch(() => false)) { await cancel.click(); await sleep(400); }
  }

  // ══ A. shared placecfg on logging binding 5 ══════════════════════════
  try {
    await loginIfNeeded('/v2/plugins');
    await page.waitForSelector('[data-testid^="plg-row-"]', { timeout: 15000 });
    await t('plg-open-shared').click();
    await page.waitForSelector('[data-testid="scp-panel"]', { timeout: 10000 });
    await page.waitForSelector('[data-testid^="scp-card-"]', { timeout: 10000 });
    await sleep(800);
    await openPlacecfgJson('scp', '5');
    await cmFill('scp-placecfg-dialog', '{"logRequestBody": true}');
    await shot('11a-placement-config-filled');
    await t('scp-placecfg-save').click();
    await sleep(1400);
    const eff1 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '');
    const err1 = ((await t('scp-placecfg-error').textContent().catch(() => '')) || '').trim();
    await shot('11-placement-config');
    step('11 shared placecfg saved (logging b5)', !err1 && eff1.includes('logRequestBody'), `effective="${eff1.trim().slice(0, 120)}" err="${err1}"`);

    await cmFill('scp-placecfg-dialog', '');
    await sleep(300);
    await t('scp-placecfg-save').click();
    await sleep(1400);
    const eff2 = ((await t('scp-placecfg-effective').textContent().catch(() => '')) || '').trim();
    await shot('11b-placement-restored');
    step('11b shared placecfg restored', eff2 === '{}' || eff2 === '', `effective="${eff2.slice(0, 80)}"`);
    await closePlacecfg('scp');
  } catch (e) { step('11 shared placecfg', false, String(e).slice(0, 160)); await closePlacecfg('scp'); }

  // ══ B. route segment on node -201 ════════════════════════════════════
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
    await sleep(500);
    await shot('12b-picker');
    await t('rpp-pick-cache').click();
    await sleep(1600);
    const afterCards = await cardOrder('rpp');
    const added = afterCards.filter((c) => !beforeCards.includes(c));
    newBindingId = added.length ? added[0].replace('rpp-card-', '') : null;
    await shot('12-route-bind');
    step('12 bind cache to route -201', newBindingId != null, `newBindingId=${newBindingId} cards=${afterCards.join(',')}`);
  } catch (e) { step('12 route bind', false, String(e).slice(0, 160)); }

  if (newBindingId) {
    // 13. placement override
    try {
      await openPlacecfgJson('rpp', newBindingId);
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds": 30}');
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const eff1 = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '');
      const err1 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('13-override');
      step('13 route override saved', !err1 && eff1.includes('ttlSeconds'), `effective="${eff1.trim().slice(0, 120)}" err="${err1}"`);
      await closePlacecfg('rpp');
    } catch (e) { step('13 route override', false, String(e).slice(0, 160)); await closePlacecfg('rpp'); }

    // 16. negative cases on the same temp binding
    try {
      await openPlacecfgJson('rpp', newBindingId);
      await cmFill('rpp-placecfg-dialog', '{"ttlSeconds":');
      await sleep(400);
      const errTxt = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await shot('16a-config-invalid-json');
      await t('rpp-placecfg-save').click();
      await sleep(900);
      const stillOpen = await t('rpp-placecfg-dialog').isVisible().catch(() => false);
      await shot('16-config-invalid');
      step('16 invalid JSON blocked', stillOpen && errTxt.includes('JSON'), `err="${errTxt}" dialogStillOpen=${stillOpen}`);

      await cmFill('rpp-placecfg-dialog', '{"unknownFieldXyz": 1}');
      await sleep(300);
      const errTxt2 = ((await t('rpp-placecfg-error').textContent().catch(() => '')) || '').trim();
      await t('rpp-placecfg-save').click();
      await sleep(1400);
      const effU = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('16b unknown field behavior', errTxt2 === '', `err="${errTxt2}" effectiveAfter="${effU.slice(0, 80)}"`);

      await cmFill('rpp-placecfg-dialog', '');
      await sleep(300);
      await t('rpp-placecfg-save').click();
      await sleep(1200);
      const effC = ((await t('rpp-placecfg-effective').textContent().catch(() => '')) || '').trim();
      step('16c override cleared', effC === '{}' || effC === '', `effective="${effC.slice(0, 60)}"`);
      await closePlacecfg('rpp');
    } catch (e) { step('16 negative cases', false, String(e).slice(0, 160)); await closePlacecfg('rpp'); }

    // 15. drag sort within route segment then restore
    try {
      const cardsNow = await cardOrder('rpp');
      if (cardsNow.length >= 2) {
        const first = cardsNow[0]; const second = cardsNow[1];
        const sb = await t(first).boundingBox(); const db = await t(second).boundingBox();
        await page.mouse.move(sb.x + sb.width / 2, sb.y + sb.height / 2);
        await page.mouse.down();
        for (let i = 1; i <= 10; i++) {
          await page.mouse.move(sb.x + (db.x - sb.x) * (i / 10) + sb.width / 2, sb.y + (db.y - sb.y) * (i / 10) + sb.height / 2);
          await sleep(40);
        }
        await page.mouse.up();
        await sleep(1000);
        const afterDrag = await cardOrder('rpp');
        const changed = afterDrag.join(',') !== cardsNow.join(',');
        await shot('15-sort');
        step('15 route segment drag sort', changed, `before=${cardsNow.join(',')} after=${afterDrag.join(',')}`);
        if (changed && afterDrag[0] !== cardsNow[0]) {
          const a = afterDrag[0]; const b = cardsNow[0];
          const sa = await t(a).boundingBox(); const db2 = await t(b).boundingBox();
          await page.mouse.move(sa.x + sa.width / 2, sa.y + sa.height / 2);
          await page.mouse.down();
          for (let i = 1; i <= 10; i++) {
            await page.mouse.move(sa.x + (db2.x - sa.x) * (i / 10) + sa.width / 2, sa.y + (db2.y - sa.y) * (i / 10) + sa.height / 2);
            await sleep(40);
          }
          await page.mouse.up();
          await sleep(1000);
          const restored = await cardOrder('rpp');
          step('15b route sort restored', restored.join(',') === cardsNow.join(','), `order=${restored.join(',')}`);
        }
      } else { step('15 route sort', false, `only ${cardsNow.length} card(s)`); }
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

  fs.writeFileSync(`${DIR}/steps-c.json`, JSON.stringify(report, null, 2));
  console.log('PART-C DONE (logins: ' + report.logins + ')');
  await browser.close();
})().catch((e) => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/steps-c.json`, JSON.stringify(report, null, 2)); process.exit(1); });
