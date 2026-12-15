/* 步 7 定向重测：互顶后 A' 打带鉴权 API 的页面（/v2/plugins → GET /v1/plugins） */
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
      try { body = (await r.text()).slice(0, 400); } catch { }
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
        console.log(`  .. 429 退避 60s（第 ${a} 次）`);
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
  let verdict = 'FAIL', note = '';
  try {
    await login(pa, sinkA);
    await pa.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log(`A' 登录: ${pa.url()}`);
    await sleep(7000);
    await login(pb, sinkB);
    await pb.locator('.v2-shell').waitFor({ state: 'visible', timeout: 30000 });
    console.log(`B 登录: ${pb.url()}（B 应已顶掉 A'）`);
    await sleep(1500);
    // A' 触发带鉴权的 API 请求（/v2/plugins → GET /v1/plugins）
    await pa.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
    let kicked = false;
    try {
      await pa.waitForURL(/\/login/, { timeout: 30000 });
      kicked = true;
    } catch { }
    let notice = '';
    if (kicked) {
      const el = pa.locator('[data-testid="auth-kicked"]');
      await el.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
      if (await el.isVisible().catch(() => false)) notice = (await el.innerText()).trim();
    }
    await pa.screenshot({ path: path.join(OUT, '08-kicked.png'), fullPage: true });
    const bStill = pb.url();
    const aApi = sinkA.api.filter((x) => x.tag === 'A');
    console.log('A\' API 调用: ' + JSON.stringify(aApi.map((x) => `${x.status} ${x.url}`)));
    console.log('A\' 10205/401 响应体: ' + JSON.stringify(aApi.filter((x) => x.status >= 400).map((x) => x.body), null, 1).slice(0, 500));
    verdict = kicked && notice && bStill.includes('/v2/') ? 'PASS' : (kicked ? 'WATCH' : 'FAIL');
    note = `A'被踢=${kicked} 提示="${notice.slice(0, 60)}" B仍在=${bStill}`;
    console.log(`  => 单会话互顶重测: ${verdict} | ${note}`);
    fs.writeFileSync(path.join(OUT, '08-kicked-A-evidence.json'), JSON.stringify(sinkA, null, 2));
    fs.writeFileSync(path.join(OUT, '08-kicked-B-evidence.json'), JSON.stringify(sinkB, null, 2));
  } catch (e) {
    console.log(`  => 单会话互顶重测: ERROR ${e}`);
    verdict = 'ERROR'; note = String(e);
  }
  await ctxB.close().catch(() => { });
  await ctxA.close().catch(() => { });
  await browser.close();
  console.log('KICK_RESULT=' + JSON.stringify({ verdict, note, logins: sinkA.logins + sinkB.logins }));
})().catch((e) => { console.error('FATAL', e); process.exit(1); });
