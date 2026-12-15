/* BL-A 登录与会话 — 独立截图/取证脚本（只读仓，产物落 /tmp/gw4j-regress/BL-A） */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');
const path = require('path');

const OUT = '/tmp/gw4j-regress/BL-A';
const BASE = 'http://localhost:9302';
const USER = 'admin';
const PASS = 'admin123';
let loginCount = 0;

fs.mkdirSync(OUT, { recursive: true });

const results = [];
function log(step, msg) { console.log(`[${step}] ${msg}`); }
function record(step, name, status, evidence, note = '') {
  results.push({ step, name, status, evidence: evidence.join(', '), note });
  console.log(`  => ${name}: ${status}${note ? ' | ' + note : ''}`);
}

/* 每个 page 的采集器：console / pageerror / 4xx-5xx 响应（含响应体） */
function attachCollectors(page, tag, sink) {
  page.on('console', (m) => {
    if (m.type() === 'error') sink.console.push({ tag, text: m.text() });
  });
  page.on('pageerror', (e) => sink.console.push({ tag, type: 'pageerror', text: String(e) }));
  page.on('response', async (r) => {
    const s = r.status();
    if (s >= 400) {
      let body = '';
      try { body = (await r.text()).slice(0, 800); } catch { /* ignore */ }
      sink.badResponses.push({ tag, url: r.url(), status: s, body });
    }
  });
}

async function shot(page, file) {
  const p = path.join(OUT, file);
  await page.screenshot({ path: p, fullPage: true });
  return p;
}

async function dumpEvidence(sink, filePrefix) {
  const p = path.join(OUT, `${filePrefix}-evidence.json`);
  fs.writeFileSync(p, JSON.stringify({ console: sink.console, badResponses: sink.badResponses }, null, 2));
  return p;
}

const RATE_RE = /过于频繁|频繁|429|秒后重试/;

/* 登录（带 429 感知退避：等 60s 重试，最多 3 次） */
async function doLogin(page, sink, { user = USER, pass = PASS, expectRemember = null } = {}) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
  await page.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 45000 });
  await page.locator('input').first().fill(user);
  await page.locator('input[type="password"]').first().fill(pass);
  if (expectRemember !== null) {
    const cb = page.locator('.el-checkbox__original');
    const checked = await cb.evaluate((el) => el.checked).catch(() => null);
    if (checked !== expectRemember) {
      await page.getByText('记住我', { exact: true }).click();
      await page.waitForTimeout(500);
    }
  }
  loginCount++;
  for (let attempt = 1; ; attempt++) {
    const err = page.locator('.auth-notice--error');
    try {
      await Promise.all([
        page.waitForURL(/\/v2\//, { timeout: 45000 }),
        page.getByRole('button', { name: '登录' }).click(),
      ]);
      return true;
    } catch (e) {
      const rateHit = await err.isVisible().catch(() => false) && RATE_RE.test(await err.innerText().catch(() => ''));
      if (rateHit) {
        console.log(`  .. 登录命中限流(429)，等 60s 后重试（第 ${attempt} 次）`);
        if (attempt >= 3) throw new Error('登录限流 3 次重试仍 429');
        await page.waitForTimeout(60000);
        await page.getByRole('button', { name: '登录' }).click();
        continue;
      }
      throw e;
    }
  }
}

async function waitShell(page, timeout = 30000) {
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout });
  await page.locator('.v2-nav-item').first().waitFor({ state: 'visible', timeout });
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctxOpts = { viewport: { width: 1440, height: 900 } };
  let failure = null;

  /* ===== 步 1：登录页渲染 ===== */
  {
    const sink = { console: [], badResponses: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step1', sink);
    try {
      await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 45000 });
      const brand = await page.locator('.brand-title').innerText().catch(() => '');
      const hasUser = await page.locator('input').first().isVisible();
      const hasPass = await page.locator('input[type="password"]').isVisible();
      const hasRemember = await page.getByText('记住我', { exact: true }).isVisible();
      const p = await shot(page, '01-login.png');
      const ok = brand && hasUser && hasPass && hasRemember;
      record('1', '登录页渲染', ok ? 'PASS' : 'FAIL', [p], `brand="${brand}" user=${hasUser} pass=${hasPass} remember=${hasRemember}`);
      if (!ok) { await dumpEvidence(sink, '01-login'); }
    } catch (e) {
      const p = await shot(page, '01-login-FAIL.png');
      const ev = await dumpEvidence(sink, '01-login');
      record('1', '登录页渲染', 'FAIL', [p, ev], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 2：错误密码 → 错误提示、不跳转（耗 1 次登录额度） ===== */
  {
    const sink = { console: [], badResponses: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step2', sink);
    try {
      await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 45000 });
      await page.locator('input').first().fill(USER);
      await page.locator('input[type="password"]').first().fill('wrong-password-bl-a');
      loginCount++;
      await page.getByRole('button', { name: '登录' }).click();
      const err = page.locator('.auth-notice--error');
      await err.waitFor({ state: 'visible', timeout: 30000 });
      const errText = (await err.innerText()).trim();
      await sleep(800);
      const stillLogin = page.url().includes('/login');
      const p = await shot(page, '02-login-wrong-pass.png');
      const ok = stillLogin && errText.length > 0;
      record('2', '错误密码登录', ok ? 'PASS' : 'FAIL', [p], `仍${stillLogin ? '在' : '不在'}/login; 提示="${errText.slice(0, 80)}"`);
      await dumpEvidence(sink, '02-login-wrong-pass');
    } catch (e) {
      const p = await shot(page, '02-login-wrong-pass-FAIL.png');
      const ev = await dumpEvidence(sink, '02-login-wrong-pass');
      record('2', '错误密码登录', 'FAIL', [p, ev], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 3：正确登录 → 应用壳（同 context 连做步 5/6：记住我 + reload + 登出） ===== */
  let mainCtx = null, mainPage = null;
  {
    const sink = { console: [], badResponses: [] };
    mainCtx = await browser.newContext(ctxOpts);
    mainPage = await mainCtx.newPage();
    attachCollectors(mainPage, 'step3', sink);
    try {
      // 与套件 01-04 同款：/login?redirect=/v2/routes（现在会被重定向到 /v2/routes/topology）
      await mainPage.goto(BASE + '/login?redirect=/v2/routes', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await mainPage.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 45000 });
      await mainPage.locator('input').first().fill(USER);
      await mainPage.locator('input[type="password"]').first().fill(PASS);
      loginCount++;
      await mainPage.getByRole('button', { name: '登录' }).click();
      await mainPage.waitForURL(/\/v2\//, { timeout: 45000 });
      await waitShell(mainPage);
      const url = mainPage.url();
      // 稳定观察 40s：核实套件 01-04 超时期间「页面自发回跳 /login」现象是否复现
      let bounced = false;
      for (let i = 0; i < 4; i++) {
        await sleep(10000);
        if (mainPage.url().includes('/login')) { bounced = true; break; }
      }
      const stillShell = mainPage.url().includes('/v2/');
      const p = await shot(mainPage, '03-landing.png');
      record('3', '正确登录进应用壳+40s稳定观察', stillShell && !bounced ? 'PASS' : (bounced ? 'WATCH' : 'FAIL'),
        [p], `落地=${url}; 40s后=${mainPage.url()}${bounced ? ' [自发回跳/login!]' : ' [壳保持]'}`);
      if (bounced) await dumpEvidence(sink, '03-landing-bounce');
    } catch (e) {
      const p = await shot(mainPage, '03-landing-FAIL.png');
      const ev = await dumpEvidence(sink, '03-landing');
      record('3', '正确登录进应用壳', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 4：守卫 —— 新 context 未登录访问 /v2/plugins → 弹回 /login ===== */
  {
    const sink = { console: [], badResponses: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step4', sink);
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.waitForURL(/\/login/, { timeout: 30000 });
      await page.getByRole('button', { name: '登录' }).waitFor({ state: 'visible', timeout: 30000 });
      const withRedirect = decodeURIComponent(page.url()).includes('/v2/plugins');
      const p = await shot(page, '04-guard-redirect.png');
      record('4', '守卫：未登录访问 /v2/plugins', 'PASS', [p], `落地=${page.url()} (redirect参数保留=${withRedirect})`);
    } catch (e) {
      const p = await shot(page, '04-guard-redirect-FAIL.png');
      const ev = await dumpEvidence(sink, '04-guard-redirect');
      record('4', '守卫：未登录访问 /v2/plugins', 'FAIL', [p, ev], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 5：记住我 + 整页 reload → 会话保持 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [] };
    attachCollectors(mainPage, 'step5', sink);
    try {
      const before = mainPage.url();
      await mainPage.reload({ waitUntil: 'domcontentloaded', timeout: 45000 });
      await sleep(1500);
      let kickedBack = false;
      try {
        await mainPage.waitForURL(/\/login/, { timeout: 12000 });
        kickedBack = true;
      } catch { /* 仍留在应用内 = 预期 */ }
      if (kickedBack) {
        const p = await shot(mainPage, '05-remember-reload-KICKED.png');
        const ev = await dumpEvidence(sink, '05-remember-reload');
        record('5', '记住我+整页reload会话保持', 'WATCH', [p, ev], '刷新后被弹回 /login（auth boot 竞态待观）；重登续做后续步骤');
        loginCount++;
        await doLogin(mainPage, sink, { expectRemember: true });
        await waitShell(mainPage);
      } else {
        await waitShell(mainPage);
        const still = mainPage.url();
        const p = await shot(mainPage, '05-remember-reload.png');
        const ok = still.includes('/v2/');
        record('5', '记住我+整页reload会话保持', ok ? 'PASS' : 'FAIL', [p], `before=${before} after=${still}`);
      }
    } catch (e) {
      const p = await shot(mainPage, '05-remember-reload-FAIL.png');
      const ev = await dumpEvidence(sink, '05-remember-reload');
      record('5', '记住我+整页reload会话保持', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 6：登出 → 回登录页；reload 后仍被挡 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [] };
    attachCollectors(mainPage, 'step6', sink);
    try {
      const logout = mainPage.getByTestId('v2-logout');
      await logout.waitFor({ state: 'visible', timeout: 15000 });
      await logout.click();
      await mainPage.waitForURL(/\/login/, { timeout: 20000 });
      const p1 = await shot(mainPage, '06-logout.png');
      const tokenAfter = await mainPage.evaluate(() => localStorage.getItem('gw4j_token'));
      await mainPage.reload({ waitUntil: 'domcontentloaded', timeout: 45000 });
      await mainPage.waitForURL(/\/login/, { timeout: 20000 }).catch(() => {});
      await sleep(800);
      const stillLogin = mainPage.url().includes('/login');
      const p2 = await shot(mainPage, '07-logout-reload.png');
      const ok = stillLogin && !tokenAfter;
      record('6', '登出→回登录页+reload仍被挡', ok ? 'PASS' : 'FAIL', [p1, p2], `token残留=${tokenAfter ? '有' : '无'} reload后${stillLogin ? '仍在' : '不在'}/login (${mainPage.url()})`);
      await dumpEvidence(sink, '06-logout');
    } catch (e) {
      const p = await shot(mainPage, '06-logout-FAIL.png');
      const ev = await dumpEvidence(sink, '06-logout');
      record('6', '登出→回登录页+reload仍被挡', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 7：单会话互顶 —— A' 先登、B 后登，A' 操作 → 被踢回登录页带提示 ===== */
  {
    const sinkA = { console: [], badResponses: [] };
    const sinkB = { console: [], badResponses: [] };
    const ctxA = await browser.newContext(ctxOpts);
    const ctxB = await browser.newContext(ctxOpts);
    const pa = await ctxA.newPage();
    const pb = await ctxB.newPage();
    attachCollectors(pa, 'kick-A', sinkA);
    attachCollectors(pb, 'kick-B', sinkB);
    try {
      await doLogin(pa, sinkA, {});
      await waitShell(pa);
      log('7', `A' 已登录 ${pa.url()}`);
      await sleep(7000); // 登录间隔 ≥ 7s
      await doLogin(pb, sinkB, {});
      await waitShell(pb);
      log('7', `B 已登录 ${pb.url()}（应已顶掉 A'）`);
      await sleep(1500);
      // A' 发起操作（导航触发 API 请求）
      await pa.goto(BASE + '/v2/overview', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
      let kicked = false;
      try {
        await pa.waitForURL(/\/login/, { timeout: 30000 });
        kicked = true;
      } catch { /* 没被踢 */ }
      let notice = '';
      if (kicked) {
        const kickedEl = pa.locator('[data-testid="auth-kicked"]');
        await kickedEl.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
        if (await kickedEl.isVisible().catch(() => false)) notice = (await kickedEl.innerText()).trim();
      }
      const p = await shot(pa, '08-kicked.png');
      const pbStill = pb.url();
      const ok = kicked && notice.length > 0 && pbStill.includes('/v2/');
      record('7', '单会话互顶(A被踢)', ok ? 'PASS' : (kicked ? 'WATCH' : 'FAIL'), [p],
        `A'被踢=${kicked} 提示="${notice.slice(0, 60)}" B仍在应用=${pbStill}`);
      await dumpEvidence(sinkA, '08-kicked-A');
      await dumpEvidence(sinkB, '08-kicked-B');
      await ctxB.close();
      await ctxA.close();
    } catch (e) {
      const p = await shot(pa, '08-kicked-FAIL.png');
      const ev = await dumpEvidence(sinkA, '08-kicked-A');
      record('7', '单会话互顶(A被踢)', 'FAIL', [p, ev], String(e));
      await ctxB.close().catch(() => {});
      await ctxA.close().catch(() => {});
    }
  }

  /* ===== 步 8：404 页（登录态下访问不存在路径） ===== */
  {
    const sink = { console: [], badResponses: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step8', sink);
    try {
      await doLogin(page, sink, {});
      await waitShell(page);
      await page.goto(BASE + '/v2/__no_such__', { waitUntil: 'domcontentloaded', timeout: 45000 });
      const body = page.locator('body');
      await page.waitForTimeout(2500);
      const text = (await body.innerText().catch(() => '')).slice(0, 400);
      const m = text.match(/404|不存在|未找到|Not Found/i);
      const p = await shot(page, '09-not-found.png');
      record('8', '404 页', m ? 'PASS' : 'FAIL', [p], `命中="${m ? m[0] : '无'}"; 文本="${text.replace(/\s+/g, ' ').slice(0, 120)}"`);
      await dumpEvidence(sink, '09-not-found');
    } catch (e) {
      const p = await shot(page, '09-not-found-FAIL.png');
      const ev = await dumpEvidence(sink, '09-not-found');
      record('8', '404 页', 'FAIL', [p, ev], String(e));
    }
    await ctx.close();
  }

  await browser.close();
  fs.writeFileSync(path.join(OUT, 'steps-summary.json'), JSON.stringify({ loginCount, results }, null, 2));
  console.log(`\n登录消耗（脚本）: ${loginCount}`);
  console.log('SUMMARY_JSON=' + JSON.stringify({ loginCount, results }));
})().catch((e) => { console.error('FATAL', e); process.exit(1); });
