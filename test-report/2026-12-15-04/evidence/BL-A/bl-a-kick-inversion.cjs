/* 互顶方向验证：A 登录 → B 登录 → A 整页导航(boot刷新反杀) → B 用 SPA 内导航打 API → B 应被 10205 踢 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');
const path = require('path');
const OUT = '/tmp/gw4j-regress/BL-A';
const BASE = 'http://localhost:9302';
const USER = 'admin', PASS = 'admin123';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function attach(page, tag, sink) {
  page.on('console', (m) => { if (m.type() === 'error') sink.console.push({ tag, text: m.text() }); });
  page.on('pageerror', (e) => sink.console.push({ tag, type: 'pageerror', text: String(e) }));
  page.on('response', async (r) => {
    const url = r.url();
    if (url.includes('/v1/')) {
      let body = '';
      try { body = (await r.text()).slice(0, 300); } catch { }
      sink.api.push({ tag, url: url.replace(BASE, ''), status: r.status(), body });
    }
  });
}

async function login(page, sink) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
  await page.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 45000 });
  await page.locator('input').first().fill(USER);
  await page.locator('input[type="password"]').first().fill(PASS);
  sink.logins = (sink.logins || 0) + 1;
  for (let a = 1; ; a++) {
    try {
      await Promise.all([
        page.waitForURL(/\/v2\//, { timeout: 45000 }),
        page.getByRole('button', { name: '登录' }).click(),
      ]);
      return;
    } catch (e) {
      const err = page.locator('.auth-notice--error');
      if (await err.isVisible().catch(() => false) && /过于频繁|频繁|429/.test(await err.innerText().catch(() => ''))) {
        if (a >= 3) throw e;
        await sleep(60000);
        continue;
      }
      throw e;
    }
  }
}

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctxOpts = { viewport: { width: 1440, height: 900 } };
  const sinkA = { console: [], api: [], logins: 0 };
  const sinkB = { console: [], api: [], logins: 0 };
  const ctxA = await browser.newContext(ctxOpts);
  const ctxB = await browser.newContext(ctxOpts);
  const pa = await ctxA.newPage();
  const pb = await ctxB.newPage();
  attach(pa, 'A', sinkA);
  attach(pb, 'B', sinkB);
  try {
    await login(pa, sinkA);
    await pa.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log(`A 登录: ${pa.url()}`);
    await sleep(7000);
    await login(pb, sinkB);
    await pb.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log(`B 登录: ${pb.url()}`);
    // A 整页导航 → boot init → refresh 200 → 拿新 token（按 user_id 覆盖 access metadata nonce）
    await pa.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
    await sleep(3000);
    const aKick = pa.url().includes('/login');
    console.log(`A 整页导航后: ${pa.url()} 被踢=${aKick} A的refresh: ${JSON.stringify(sinkA.api.filter(x => x.url.includes('refresh')).map(x => x.status + ' ' + x.url))}`);
    // B 不做整页刷新，SPA 内导航触发带鉴权 API（旧 token nonce 已被 A 覆盖 → 应 10205）
    const nav = pb.getByTestId('v2-nav-V2PluginList');
    if (await nav.isVisible().catch(() => false)) {
      await nav.click();
    } else {
      // 兜底：页面内触发一次 API —— 点主题按钮不行，改用 history pushState + 手动触发不可行，改 reload 前先试 SPA
      console.log('B 侧 nav 不可见，改用点击路由拓扑 nav → 插件管理');
      await pb.locator('.v2-nav-item').nth(1).click();
    }
    let bKicked = false, notice = '';
    try {
      await pb.waitForURL(/\/login/, { timeout: 30000 });
      bKicked = true;
    } catch { }
    if (bKicked) {
      const el = pb.locator('[data-testid="auth-kicked"]');
      await el.waitFor({ state: 'visible', timeout: 10000 }).catch(() => { });
      if (await el.isVisible().catch(() => false)) notice = (await el.innerText()).trim();
    }
    await sleep(1500);
    await pb.screenshot({ path: path.join(OUT, '08-kicked-inversion-B.png'), fullPage: true });
    console.log(`B SPA 导航后: ${pb.url()} 被踢=${bKicked} 提示="${notice}"`);
    console.log('B 最近 API: ' + JSON.stringify(sinkB.api.slice(-6).map(x => `${x.status} ${x.url} ${x.body.slice(0, 120)}`), null, 1));
    fs.writeFileSync(path.join(OUT, '08-kicked-inversion-A.json'), JSON.stringify(sinkA, null, 2));
    fs.writeFileSync(path.join(OUT, '08-kicked-inversion-B.json'), JSON.stringify(sinkB, null, 2));
    console.log('INVERSION_RESULT=' + JSON.stringify({ aKick, bKicked, notice }));
  } catch (e) {
    console.log('ERROR ' + e);
  }
  await ctxB.close().catch(() => { });
  await ctxA.close().catch(() => { });
  await browser.close();
})().catch((e) => { console.error('FATAL', e); process.exit(1); });
