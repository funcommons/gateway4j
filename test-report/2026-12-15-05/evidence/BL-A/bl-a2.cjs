/* BL-A 登录与会话 第二轮 — 独立截图/取证脚本（只读仓，产物落 /tmp/gw4j-regress2/BL-A）
 * 重点：D-01 修复验证（67e7348 登录撤销旧 refresh family）。
 * 排序纪律：单会话用例（步1-6b）先做，互顶（步7）最后；步8 404 复用 B 会话不另登录。
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');
const path = require('path');

const OUT = '/tmp/gw4j-regress2/BL-A';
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

/* 每个 page 的采集器：console / pageerror / 4xx-5xx 响应；refresh 监听单独挂 */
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

/* 专门监听 /v1/auth/refresh 的请求+响应（D-01 取证核心） */
function attachRefreshWatch(page, sink) {
  page.on('response', async (r) => {
    if (!r.url().includes('/v1/auth/refresh')) return;
    let resBody = '';
    try { resBody = (await r.text()).slice(0, 900); } catch { /* ignore */ }
    let reqBody = '';
    try { reqBody = r.request().postData() || ''; } catch { /* ignore */ }
    const reqHeaders = r.request().headers();
    sink.refreshWatch.push({
      t: new Date().toISOString(),
      method: r.request().method(),
      url: r.url(),
      status: r.status(),
      reqBody: reqBody.length > 200 ? reqBody.slice(0, 60) + `...(len=${reqBody.length})` : reqBody,
      reqAuth: reqHeaders['authorization'] ? reqHeaders['authorization'].slice(0, 24) + '...' : null,
      resBody,
    });
  });
}

async function shot(page, file) {
  const p = path.join(OUT, file);
  await page.screenshot({ path: p, fullPage: true });
  return p;
}

async function dumpEvidence(sink, filePrefix) {
  const p = path.join(OUT, `${filePrefix}-evidence.json`);
  fs.writeFileSync(p, JSON.stringify({ console: sink.console, badResponses: sink.badResponses, refreshWatch: sink.refreshWatch || [] }, null, 2));
  return p;
}

async function tokenState(page) {
  return page.evaluate(() => ({
    ls_token: !!localStorage.getItem('gw4j_token'),
    ls_token_head: (localStorage.getItem('gw4j_token') || '').slice(0, 16),
    ls_refresh_head: (localStorage.getItem('gw4j_refresh') || '').slice(0, 16),
    ss_refresh_head: (sessionStorage.getItem('gw4j_refresh') || '').slice(0, 16),
    kicked_flag: sessionStorage.getItem('gw4j_kicked'),
  }));
}

const RATE_RE = /过于频繁|频繁|429|秒后重试/;
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/* 登录（429 感知：等 60s 重试，最多 3 次） */
async function doLogin(page, sink, { user = USER, pass = PASS, expectRemember = null } = {}) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
  await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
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
        page.getByRole('button', { name: '登录', exact: true }).click(),
      ]);
      return true;
    } catch (e) {
      const rateHit = await err.isVisible().catch(() => false) && RATE_RE.test(await err.innerText().catch(() => ''));
      if (rateHit) {
        console.log(`  .. 登录命中限流(429)，等 60s 后重试（第 ${attempt} 次）`);
        if (attempt >= 3) throw new Error('登录限流 3 次重试仍 429');
        await page.waitForTimeout(60000);
        await page.getByRole('button', { name: '登录', exact: true }).click();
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
      await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
      const brand = await page.locator('.brand-title').innerText().catch(() => '');
      const subtitle = await page.locator('.brand-subtitle').innerText().catch(() => '');
      const hasUser = await page.locator('input').first().isVisible();
      const hasPass = await page.locator('input[type="password"]').isVisible();
      const hasRemember = await page.getByText('记住我', { exact: true }).isVisible();
      const p = await shot(page, '01-login.png');
      const ok = brand && hasUser && hasPass && hasRemember;
      record('1', '登录页渲染', ok ? 'PASS' : 'FAIL', [p], `brand="${brand}" sub="${subtitle}" user=${hasUser} pass=${hasPass} remember=${hasRemember}`);
      await dumpEvidence(sink, '01-login');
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
      await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
      await page.locator('input').first().fill(USER);
      await page.locator('input[type="password"]').first().fill('wrong-password-bl-a2');
      loginCount++;
      await page.getByRole('button', { name: '登录', exact: true }).click();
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

  /* ===== 步 3：正确登录 → 应用壳（记住我默认勾选；同 context 连做步 5/6/6b） ===== */
  let mainCtx = null, mainPage = null;
  {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    mainCtx = await browser.newContext(ctxOpts);
    mainPage = await mainCtx.newPage();
    attachCollectors(mainPage, 'step3', sink);
    attachRefreshWatch(mainPage, sink);
    try {
      await mainPage.goto(BASE + '/login?redirect=/v2/routes', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await mainPage.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
      await mainPage.locator('input').first().fill(USER);
      await mainPage.locator('input[type="password"]').first().fill(PASS);
      const rememberChecked = await mainPage.locator('.el-checkbox__original').evaluate((el) => el.checked).catch(() => null);
      loginCount++;
      await mainPage.getByRole('button', { name: '登录', exact: true }).click();
      await mainPage.waitForURL(/\/v2\//, { timeout: 45000 });
      await waitShell(mainPage);
      const url = mainPage.url();
      const tok = await tokenState(mainPage);
      let bounced = false;
      for (let i = 0; i < 4; i++) {
        await sleep(10000);
        if (mainPage.url().includes('/login')) { bounced = true; break; }
      }
      const stillShell = mainPage.url().includes('/v2/');
      const p = await shot(mainPage, '03-landing.png');
      const ok = stillShell && !bounced;
      record('3', '正确登录进应用壳+40s稳定观察', ok ? 'PASS' : (bounced ? 'WATCH' : 'FAIL'),
        [p], `落地=${url}; 40s后=${mainPage.url()}${bounced ? ' [自发回跳/login!]' : ' [壳保持]'}; remember=${rememberChecked}; tok=${JSON.stringify(tok)}`);
      fs.writeFileSync(path.join(OUT, '03-landing-tokens.json'), JSON.stringify({ url, rememberChecked, tok }, null, 2));
      await dumpEvidence(sink, '03-landing');
    } catch (e) {
      const p = await shot(mainPage, '03-landing-FAIL.png');
      const ev = await dumpEvidence(sink, '03-landing');
      record('3', '正确登录进应用壳', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 4：守卫 —— 新 context 未登录访问 /v2/plugins → 弹回 /login 保留 redirect ===== */
  {
    const sink = { console: [], badResponses: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step4', sink);
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.waitForURL(/\/login/, { timeout: 30000 });
      await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 30000 });
      const withRedirect = decodeURIComponent(page.url()).includes('/v2/plugins');
      const p = await shot(page, '04-guard-redirect.png');
      record('4', '守卫：未登录访问 /v2/plugins', withRedirect ? 'PASS' : 'WATCH', [p], `落地=${page.url()} (redirect参数保留=${withRedirect})`);
      await dumpEvidence(sink, '04-guard-redirect');
    } catch (e) {
      const p = await shot(page, '04-guard-redirect-FAIL.png');
      const ev = await dumpEvidence(sink, '04-guard-redirect');
      record('4', '守卫：未登录访问 /v2/plugins', 'FAIL', [p, ev], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 5：记住我 + 整页 reload → 会话保持 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(mainPage, 'step5', sink);
    attachRefreshWatch(mainPage, sink);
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
        record('5', '记住我+整页reload会话保持', 'WATCH', [p, ev], '刷新后被弹回 /login（auth boot 竞态待观）');
      } else {
        await waitShell(mainPage);
        const still = mainPage.url();
        const p = await shot(mainPage, '05-remember-reload.png');
        const ok = still.includes('/v2/');
        record('5', '记住我+整页reload会话保持', ok ? 'PASS' : 'FAIL', [p], `before=${before} after=${still}`);
      }
      await dumpEvidence(sink, '05-remember-reload');
    } catch (e) {
      const p = await shot(mainPage, '05-remember-reload-FAIL.png');
      const ev = await dumpEvidence(sink, '05-remember-reload');
      record('5', '记住我+整页reload会话保持', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 6/6b：登出 → 回登录页 token 清空；reload 后仍被挡 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(mainPage, 'step6', sink);
    attachRefreshWatch(mainPage, sink);
    try {
      const logout = mainPage.getByTestId('v2-logout');
      await logout.waitFor({ state: 'visible', timeout: 15000 });
      await logout.click();
      await mainPage.waitForURL(/\/login/, { timeout: 20000 });
      const p1 = await shot(mainPage, '06-logout.png');
      const tokAfter = await tokenState(mainPage);
      await mainPage.reload({ waitUntil: 'domcontentloaded', timeout: 45000 });
      await mainPage.waitForURL(/\/login/, { timeout: 20000 }).catch(() => {});
      await sleep(800);
      const stillLogin = mainPage.url().includes('/login');
      const p2 = await shot(mainPage, '06b-logout-reload.png');
      const ok = stillLogin && !tokAfter.ls_token && !tokAfter.ls_refresh_head && !tokAfter.ss_refresh_head;
      record('6', '登出→回登录页+reload仍被挡', ok ? 'PASS' : 'FAIL', [p1, p2],
        `token残留=${JSON.stringify(tokAfter)} reload后${stillLogin ? '仍在' : '不在'}/login (${mainPage.url()})`);
      fs.writeFileSync(path.join(OUT, '06-logout-tokens.json'), JSON.stringify(tokAfter, null, 2));
      await dumpEvidence(sink, '06-logout');
    } catch (e) {
      const p = await shot(mainPage, '06-logout-FAIL.png');
      const ev = await dumpEvidence(sink, '06-logout');
      record('6', '登出→回登录页+reload仍被挡', 'FAIL', [p, ev], String(e));
    }
  }
  if (mainCtx) { await mainCtx.close().catch(() => {}); }

  /* ===== 步 7（D-01 专节）：A' 登录 → B 登录互顶 → A' 下个操作 401 且 refresh 被拒 → 落登录页带提示 ===== */
  let pbPage = null;
  {
    const sinkA = { console: [], badResponses: [], refreshWatch: [] };
    const sinkB = { console: [], badResponses: [], refreshWatch: [] };
    const ctxA = await browser.newContext(ctxOpts);
    const ctxB = await browser.newContext(ctxOpts);
    const pa = await ctxA.newPage();
    pbPage = await ctxB.newPage();
    attachCollectors(pa, 'kick-A', sinkA);
    attachCollectors(pbPage, 'kick-B', sinkB);
    attachRefreshWatch(pa, sinkA);
    attachRefreshWatch(pbPage, sinkB);
    try {
      /* 7a: A' 登录（登录 #2），留证 07-kicked-before（A 被踢前：在应用 + token 态） */
      await doLogin(pa, sinkA, {});
      await waitShell(pa);
      const tokBefore = await tokenState(pa);
      const pBefore = await shot(pa, '07-kicked-before.png');
      log('7', `A' 已登录 ${pa.url()} tok=${JSON.stringify(tokBefore)}`);
      fs.writeFileSync(path.join(OUT, '07-kicked-before-tokens.json'), JSON.stringify({ url: pa.url(), tok: tokBefore }, null, 2));

      await sleep(7000); /* 登录间隔 ≥ 7s */

      /* 7b: B 登录（登录 #3）→ 语义上应顶掉 A'（撤销 A' 的 refresh family） */
      await doLogin(pbPage, sinkB, {});
      await waitShell(pbPage);
      log('7', `B 已登录 ${pbPage.url()}`);
      await sleep(2000);

      /* 7c: A' 下个操作（整页导航触发 boot 刷新链）→ 期望 401 且 refresh 被拒 → 落 /login + auth-kicked */
      await pa.goto(BASE + '/v2/overview', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
      let kicked = false;
      try {
        await pa.waitForURL(/\/login/, { timeout: 30000 });
        kicked = true;
      } catch { /* 没被踢 */ }
      const tokMid = await tokenState(pa);
      const notice = pa.locator('[data-testid="auth-kicked"]');
      let noticeText = '';
      if (kicked) {
        await notice.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
        if (await notice.isVisible().catch(() => false)) noticeText = (await notice.innerText()).trim();
      }
      const pAfter = await shot(pa, '07c-kicked-after.png');
      fs.writeFileSync(path.join(OUT, '07b-refresh-revoked-evidence.json'),
        JSON.stringify({ kicked, url: pa.url(), noticeText, tokens: tokMid, refreshWatch: sinkA.refreshWatch, badResponses: sinkA.badResponses }, null, 2));
      const rw = sinkA.refreshWatch;
      const refreshRejected = rw.length > 0 && rw.every((r) => r.status >= 400 || /10210|10211|10212|10200|10201|10205/.test(r.resBody));
      const okKick = kicked && noticeText.length > 0 && refreshRejected && !tokMid.ls_token && !tokMid.ls_refresh_head && !tokMid.ss_refresh_head;
      record('7', 'D-01互顶: A被踢+refresh被拒+落登录页带提示',
        okKick ? 'PASS' : (kicked ? 'WATCH' : 'FAIL'), [pBefore, pAfter, path.join(OUT, '07b-refresh-revoked-evidence.json')],
        `kicked=${kicked} 提示="${noticeText.slice(0, 50)}" refresh拒=${refreshRejected} (refresh请求${rw.length}次: ${rw.map(r => 'HTTP' + r.status).join(',')}) tok=${JSON.stringify(tokMid)}`);

      /* 7d: 防复活复测 —— 等 5s 再导航一次，仍须被挡（不能 refresh 复活） */
      await sleep(5000);
      await pa.goto(BASE + '/v2/overview', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
      let revived = false;
      try {
        await pa.locator('.v2-shell').waitFor({ state: 'visible', timeout: 15000 });
        revived = true;
      } catch { /* 仍在登录页 = 预期 */ }
      const tokFinal = await tokenState(pa);
      const pRevival = await shot(pa, '07d-no-revival.png');
      fs.writeFileSync(path.join(OUT, '07d-no-revival-evidence.json'),
        JSON.stringify({ revived, url: pa.url(), tokens: tokFinal, refreshWatch: sinkA.refreshWatch }, null, 2));
      record('7d', 'D-01防复活: 再次导航仍被挡', revived ? 'FAIL' : 'PASS', [pRevival, path.join(OUT, '07d-no-revival-evidence.json')],
        `复活=${revived} url=${pa.url()} tok=${JSON.stringify(tokFinal)} refresh总请求=${sinkA.refreshWatch.length}`);

      await dumpEvidence(sinkA, '07-kick-A');
      await dumpEvidence(sinkB, '07-kick-B');
    } catch (e) {
      const p = await shot(pa, '07-kick-FAIL.png');
      const ev = await dumpEvidence(sinkA, '07-kick-A');
      record('7', 'D-01互顶', 'FAIL', [p, ev], String(e));
    }
  }

  /* ===== 步 8：404 页（复用 B 会话，不另登录） ===== */
  if (pbPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(pbPage, 'step8', sink);
    attachRefreshWatch(pbPage, sink);
    try {
      await pbPage.goto(BASE + '/v2/__no_such__', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await sleep(2500);
      const text = (await pbPage.locator('body').innerText().catch(() => '')).slice(0, 400);
      const m = text.match(/404|不存在|未找到|Not Found/i);
      const p = await shot(pbPage, '08-not-found.png');
      record('8', '404 页（B 会话）', m ? 'PASS' : 'FAIL', [p], `命中="${m ? m[0] : '无'}"; url=${pbPage.url()}; 文本="${text.replace(/\s+/g, ' ').slice(0, 120)}"`);
      await dumpEvidence(sink, '08-not-found');
    } catch (e) {
      const p = await shot(pbPage, '08-not-found-FAIL.png');
      const ev = await dumpEvidence(sink, '08-not-found');
      record('8', '404 页（B 会话）', 'FAIL', [p, ev], String(e));
    }
  } else {
    record('8', '404 页（B 会话）', 'SKIP', [], '步 7 失败无 B 会话，跳过');
  }

  await browser.close();
  fs.writeFileSync(path.join(OUT, 'steps-summary.json'), JSON.stringify({ loginCount, results }, null, 2));
  console.log(`\n登录消耗（脚本）: ${loginCount}`);
  console.log('SUMMARY_JSON=' + JSON.stringify({ loginCount, results }));
})().catch((e) => { console.error('FATAL', e); process.exit(1); });
