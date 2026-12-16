/* BL-A D-01 定向复测 2：SPA 内导航路径（不整页刷新）——A 操作 → 401/10205 → refresh 被拒 → 被踢 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');
const path = require('path');

const OUT = '/tmp/gw4j-regress2/BL-A';
const BASE = 'http://localhost:9302';
const USER = 'admin';
const PASS = 'admin123';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctxOpts = { viewport: { width: 1440, height: 900 } };
  const sinkA = { console: [], bad: [], refresh: [], api401: [] };
  const sinkB = { console: [], bad: [], refresh: [] };

  const ctxA = await browser.newContext(ctxOpts);
  const ctxB = await browser.newContext(ctxOpts);
  const pa = await ctxA.newPage();
  const pb = await ctxB.newPage();

  const collect = (page, sink) => {
    page.on('console', (m) => { if (m.type() === 'error') sink.console.push(m.text()); });
    page.on('response', async (r) => {
      const u = r.url();
      const s = r.status();
      if (u.includes('/v1/auth/refresh')) {
        let body = ''; try { body = (await r.text()).slice(0, 500); } catch { /* */ }
        sink.refresh.push({ status: s, body, req: (r.request().postData() || '').slice(0, 40) });
      } else if (s >= 400) {
        let body = ''; try { body = (await r.text()).slice(0, 300); } catch { /* */ }
        sink.bad.push({ url: u, status: s, body });
        if (s === 401) sink.api401.push({ url: u, body });
      }
    });
  };
  collect(pa, sinkA);
  collect(pb, sinkB);

  async function doLogin(page, sink) {
    await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
    await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
    await page.locator('input').first().fill(USER);
    await page.locator('input[type="password"]').first().fill(PASS);
    for (let attempt = 1; ; attempt++) {
      try {
        await Promise.all([
          page.waitForURL(/\/v2\//, { timeout: 45000 }),
          page.getByRole('button', { name: '登录', exact: true }).click(),
        ]);
        return;
      } catch (e) {
        const err = page.locator('.auth-notice--error');
        const rateHit = await err.isVisible().catch(() => false) && /频繁|429|秒后重试/.test(await err.innerText().catch(() => ''));
        if (rateHit && attempt < 3) { console.log('.. 429 退避 60s'); await sleep(60000); await page.getByRole('button', { name: '登录', exact: true }).click(); continue; }
        throw e;
      }
    }
  }

  try {
    await doLogin(pa, sinkA);
    await pa.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log("A' 登录完成", pa.url());
    await sleep(8000);

    await doLogin(pb, sinkB);
    await pb.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log('B 登录完成（应已顶掉 A\'）', pb.url());
    await sleep(2000);

    /* A 在 SPA 内点导航（不整页刷新）→ 插件管理 → 触发带旧 access token 的 API 调用 */
    const nav = pa.locator('.v2-nav-item', { hasText: '插件管理' });
    await nav.click();
    let kicked = false;
    try { await pa.waitForURL(/\/login/, { timeout: 30000 }); kicked = true; } catch { /* 没被踢 */ }
    let noticeText = '';
    const notice = pa.locator('[data-testid="auth-kicked"]');
    if (kicked) {
      await notice.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
      if (await notice.isVisible().catch(() => false)) noticeText = (await notice.innerText()).trim();
    }
    const tok = await pa.evaluate(() => ({
      ls_token: !!localStorage.getItem('gw4j_token'),
      ls_refresh: !!localStorage.getItem('gw4j_refresh'),
      ss_refresh: !!sessionStorage.getItem('gw4j_refresh'),
    }));
    const p = path.join(OUT, '07e-inapp-kick.png');
    await pa.screenshot({ path: p, fullPage: true });
    fs.writeFileSync(path.join(OUT, '07e-inapp-kick-evidence.json'), JSON.stringify({
      kicked, url: pa.url(), noticeText, tokens: tok,
      api401s: sinkA.api401, refreshCalls: sinkA.refresh, bad4xx5xx: sinkA.bad, consoleErrors: sinkA.console,
    }, null, 2));
    const refreshRejected = sinkA.refresh.length > 0 && sinkA.refresh.every((r) => r.status >= 400);
    const chain = sinkA.api401.length > 0 && refreshRejected;
    console.log(`=> SPA内互顶: 操作401=${sinkA.api401.length > 0}(${sinkA.api401.map(a => a.url.split('/v1/')[1]).join(',')}) refresh拒=${refreshRejected} kicked=${kicked} 提示="${noticeText}" tok=${JSON.stringify(tok)}`);
    console.log('INAPP_VERDICT=' + (chain && kicked && noticeText ? 'PASS' : 'FAIL'));
  } catch (e) {
    console.error('FATAL', e);
    await pa.screenshot({ path: path.join(OUT, '07e-inapp-kick-FAIL.png'), fullPage: true }).catch(() => {});
    fs.writeFileSync(path.join(OUT, '07e-inapp-kick-evidence.json'), JSON.stringify({ fatal: String(e), sinkA }, null, 2));
    console.log('INAPP_VERDICT=FAIL');
  }
  await ctxB.close().catch(() => {});
  await ctxA.close().catch(() => {});
  await browser.close();
})();
