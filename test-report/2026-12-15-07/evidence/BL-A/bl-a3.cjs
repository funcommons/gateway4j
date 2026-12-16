/* BL-A 登录与会话 第三轮 @46828e1 — 独立截图/取证脚本（只读仓，产物落 /tmp/gw4j-regress3/BL-A）
 * 重点 1：refresh 清理卫生项验证（46828e1 logoutToLogin 补清 gw4j_refresh）——SPA 路径互顶被踢后全量 storage dump。
 * 重点 2：D-01 三件套不回归（boot 刷新路径 / SPA 路径 / 防复活二次导航）。
 * 排序纪律：单会话用例（步1-6b）先做，互顶（步7=SPA、步7c=boot）最后；步8 404 复用 SPA 场景 B 会话（在其被 A'' 顶掉前）。
 * 登录预算：错密 1 次（失败，不占会话）+ 成功 5 次（主 1 + SPA场景 A'/B 2 + boot场景 A''/B' 2），登录间隔 ≥8s。
 */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('@playwright/test');
const fs = require('fs');
const path = require('path');

const OUT = '/tmp/gw4j-regress3/BL-A';
const BASE = 'http://localhost:9302';
const USER = 'admin';
const PASS = 'admin123';
let loginCount = 0; // 仅计成功登录
let failedLoginCount = 0;

fs.mkdirSync(OUT, { recursive: true });

const results = [];
function record(step, name, status, evidence, note = '') {
  results.push({ step, name, status, evidence: evidence.join(', '), note });
  console.log(`  => [${step}] ${name}: ${status}${note ? ' | ' + note : ''}`);
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const RATE_RE = /过于频繁|频繁|429|秒后重试/;

/* 采集器：console error / pageerror / 4xx-5xx */
function attachCollectors(page, tag, sink) {
  page.on('console', (m) => { if (m.type() === 'error') sink.console.push({ tag, text: m.text() }); });
  page.on('pageerror', (e) => sink.console.push({ tag, type: 'pageerror', text: String(e) }));
  page.on('response', async (r) => {
    const s = r.status();
    if (s >= 400) {
      let body = ''; try { body = (await r.text()).slice(0, 500); } catch { /* ignore */ }
      sink.badResponses.push({ tag, url: r.url(), status: s, body });
    }
    if (r.url().includes('/v1/auth/refresh')) {
      let body = ''; try { body = (await r.text()).slice(0, 500); } catch { /* ignore */ }
      sink.refreshWatch.push({ tag, t: new Date().toISOString(), status: s, url: r.url(), resBody: body, req: (r.request().postData() || '').slice(0, 40) });
    }
  });
}

async function shot(page, file) {
  const p = path.join(OUT, file);
  await page.screenshot({ path: p, fullPage: true });
  return p;
}

/* 全量 storage dump：键名齐全 + 值截断（token 类只留头），供清理卫生判定 */
async function storageDump(page) {
  return page.evaluate(() => {
    const cut = (v) => (v == null ? null : v.length > 40 ? v.slice(0, 40) + `...(len=${v.length})` : v);
    const dump = (store) => {
      const o = {};
      for (let i = 0; i < store.length; i++) {
        const k = store.key(i);
        o[k] = cut(store.getItem(k));
      }
      return o;
    };
    return {
      localStorage: dump(localStorage),
      sessionStorage: dump(sessionStorage),
      flags: {
        ls_token_present: !!localStorage.getItem('gw4j_token'),
        ls_refresh_present: !!localStorage.getItem('gw4j_refresh'),
        ss_refresh_present: !!sessionStorage.getItem('gw4j_refresh'),
      },
    };
  });
}

async function dumpEvidence(sink, filePrefix) {
  const p = path.join(OUT, `${filePrefix}-evidence.json`);
  fs.writeFileSync(p, JSON.stringify({ console: sink.console, badResponses: sink.badResponses, refreshWatch: sink.refreshWatch || [] }, null, 2));
  return p;
}

async function waitShell(page, timeout = 30000) {
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout });
  await page.locator('.v2-nav-item').first().waitFor({ state: 'visible', timeout });
}

/* 登录（429 感知退避 60s ×3） */
async function doLogin(page, { user = USER, pass = PASS } = {}) {
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
  await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
  await page.locator('input').first().fill(user);
  await page.locator('input[type="password"]').first().fill(pass);
  for (let attempt = 1; ; attempt++) {
    try {
      await Promise.all([
        page.waitForURL(/\/v2\//, { timeout: 45000 }),
        page.getByRole('button', { name: '登录', exact: true }).click(),
      ]);
      loginCount++;
      return true;
    } catch (e) {
      const err = page.locator('.auth-notice--error');
      const rateHit = await err.isVisible().catch(() => false) && RATE_RE.test(await err.innerText().catch(() => ''));
      if (rateHit) {
        console.log(`  .. 登录命中限流(429)，等 60s 后重试（第 ${attempt} 次）`);
        if (attempt >= 3) throw new Error('登录限流 3 次重试仍 429');
        await sleep(60000);
        await page.getByRole('button', { name: '登录', exact: true }).click();
        continue;
      }
      throw e;
    }
  }
}

(async () => {
  const browser = await chromium.launch({ headless: true });
  const ctxOpts = { viewport: { width: 1440, height: 900 } };

  /* ===== 步 1：登录页渲染（0 登录） ===== */
  {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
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
      record('1', '登录页渲染', brand && hasUser && hasPass && hasRemember ? 'PASS' : 'FAIL', [p],
        `brand="${brand}" sub="${subtitle}" user=${hasUser} pass=${hasPass} remember=${hasRemember}`);
      await dumpEvidence(sink, '01-login');
    } catch (e) {
      const p = await shot(page, '01-login-FAIL.png');
      record('1', '登录页渲染', 'FAIL', [p, await dumpEvidence(sink, '01-login')], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 2：错误密码 → 提示、不跳转（失败登录 ×1） ===== */
  {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step2', sink);
    try {
      await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 45000 });
      await page.locator('input').first().fill(USER);
      await page.locator('input[type="password"]').first().fill('wrong-password-bl-a3');
      await page.getByRole('button', { name: '登录', exact: true }).click();
      failedLoginCount++;
      const err = page.locator('.auth-notice--error');
      await err.waitFor({ state: 'visible', timeout: 30000 });
      const errText = (await err.innerText()).trim();
      await sleep(800);
      const stillLogin = page.url().includes('/login');
      const tok = await storageDump(page);
      const p = await shot(page, '02-wrong-pass.png');
      record('2', '错误密码登录', stillLogin && errText.length > 0 ? 'PASS' : 'FAIL', [p],
        `仍${stillLogin ? '在' : '不在'}/login; 提示="${errText.slice(0, 80)}"; token残留=${JSON.stringify(tok.flags)}`);
      await dumpEvidence(sink, '02-wrong-pass');
    } catch (e) {
      const p = await shot(page, '02-wrong-pass-FAIL.png');
      record('2', '错误密码登录', 'FAIL', [p, await dumpEvidence(sink, '02-wrong-pass')], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 4（先做，不登录）：守卫 redirect ===== */
  {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    const ctx = await browser.newContext(ctxOpts);
    const page = await ctx.newPage();
    attachCollectors(page, 'step4', sink);
    try {
      await page.goto(BASE + '/v2/plugins', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await page.waitForURL(/\/login/, { timeout: 30000 });
      await page.getByRole('button', { name: '登录', exact: true }).waitFor({ state: 'visible', timeout: 30000 });
      const withRedirect = decodeURIComponent(page.url()).includes('/v2/plugins');
      const p = await shot(page, '04-guard.png');
      record('4', '守卫：未登录访问 /v2/plugins', withRedirect ? 'PASS' : 'WATCH', [p],
        `落地=${page.url()} (redirect保留=${withRedirect})`);
      await dumpEvidence(sink, '04-guard');
    } catch (e) {
      const p = await shot(page, '04-guard-FAIL.png');
      record('4', '守卫 redirect', 'FAIL', [p, await dumpEvidence(sink, '04-guard')], String(e));
    }
    await ctx.close();
  }

  /* ===== 步 3（成功登录 #1）：登录落地（记住我默认勾选）→ 40s 稳定观察；同 context 连做步 5/6/6b ===== */
  let mainCtx = null, mainPage = null;
  {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    mainCtx = await browser.newContext(ctxOpts);
    mainPage = await mainCtx.newPage();
    attachCollectors(mainPage, 'step3', sink);
    try {
      await doLogin(mainPage);
      await waitShell(mainPage);
      const url = mainPage.url();
      const tok = await storageDump(mainPage);
      let bounced = false;
      for (let i = 0; i < 4; i++) { await sleep(10000); if (mainPage.url().includes('/login')) { bounced = true; break; } }
      const stillShell = mainPage.url().includes('/v2/');
      const p = await shot(mainPage, '03-landing.png');
      record('3', '正确登录落地应用壳+40s稳定', stillShell && !bounced ? 'PASS' : (bounced ? 'WATCH' : 'FAIL'), [p],
        `落地=${url}; 40s后=${mainPage.url()}; tok=${JSON.stringify(tok.flags)}`);
      await dumpEvidence(sink, '03-landing');
    } catch (e) {
      const p = await shot(mainPage, '03-landing-FAIL.png');
      record('3', '正确登录落地应用壳', 'FAIL', [p, await dumpEvidence(sink, '03-landing')], String(e));
    }
  }

  /* ===== 步 5：记住我 + 整页 reload → 会话保持 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(mainPage, 'step5', sink);
    try {
      const before = mainPage.url();
      await mainPage.reload({ waitUntil: 'domcontentloaded', timeout: 45000 });
      await sleep(1500);
      let kickedBack = false;
      try { await mainPage.waitForURL(/\/login/, { timeout: 12000 }); kickedBack = true; } catch { /* 留在应用 = 预期 */ }
      if (kickedBack) {
        const p = await shot(mainPage, '05-remember-reload-KICKED.png');
        record('5', '记住我+reload会话保持', 'WATCH', [p, await dumpEvidence(sink, '05-remember-reload')],
          '刷新后被弹回 /login（已知 boot 竞态，重登一次并记录）');
        /* 竞态处置：重登一次 */
        await doLogin(mainPage);
        await waitShell(mainPage);
      } else {
        await waitShell(mainPage);
        const p = await shot(mainPage, '05-remember-reload.png');
        record('5', '记住我+reload会话保持', mainPage.url().includes('/v2/') ? 'PASS' : 'FAIL', [p], `before=${before} after=${mainPage.url()}`);
      }
      await dumpEvidence(sink, '05-remember-reload');
    } catch (e) {
      const p = await shot(mainPage, '05-remember-reload-FAIL.png');
      record('5', '记住我+reload会话保持', 'FAIL', [p, await dumpEvidence(sink, '05-remember-reload')], String(e));
    }
  }

  /* ===== 步 6/6b：登出 → 双清；reload 仍被挡 ===== */
  if (mainPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(mainPage, 'step6', sink);
    try {
      const logout = mainPage.getByTestId('v2-logout');
      await logout.waitFor({ state: 'visible', timeout: 15000 });
      await logout.click();
      await mainPage.waitForURL(/\/login/, { timeout: 20000 });
      const p1 = await shot(mainPage, '06-logout.png');
      const tokAfter = await storageDump(mainPage);
      await mainPage.reload({ waitUntil: 'domcontentloaded', timeout: 45000 });
      await mainPage.waitForURL(/\/login/, { timeout: 20000 }).catch(() => {});
      await sleep(800);
      const stillLogin = mainPage.url().includes('/login');
      const p2 = await shot(mainPage, '06b-logout-reload.png');
      const clean = !tokAfter.flags.ls_token_present && !tokAfter.flags.ls_refresh_present && !tokAfter.flags.ss_refresh_present;
      record('6', '登出→双清+reload仍被挡', stillLogin && clean ? 'PASS' : 'FAIL', [p1, p2],
        `storage=${JSON.stringify(tokAfter.flags)} reload后${stillLogin ? '仍在' : '不在'}/login`);
      fs.writeFileSync(path.join(OUT, '06-logout-storage-dump.json'), JSON.stringify(tokAfter, null, 2));
      await dumpEvidence(sink, '06-logout');
    } catch (e) {
      const p = await shot(mainPage, '06-logout-FAIL.png');
      record('6', '登出双清', 'FAIL', [p, await dumpEvidence(sink, '06-logout')], String(e));
    }
  }
  if (mainCtx) { await mainCtx.close().catch(() => {}); }

  /* ===== 步 7（本票核心）：SPA 路径互顶 → 被踢后全量 storage dump（refresh 清理验证） =====
   * A' 登录(#2) → B 登录(#3) 顶掉 A' → A' 不刷新页面点「插件管理」→ 401 → refresh 拒 → 被踢落 /login → dump localStorage */
  let pbPage = null;
  {
    const sinkA = { console: [], badResponses: [], refreshWatch: [] };
    const sinkB = { console: [], badResponses: [], refreshWatch: [] };
    const ctxA = await browser.newContext(ctxOpts);
    const ctxB = await browser.newContext(ctxOpts);
    const pa = await ctxA.newPage();
    pbPage = await ctxB.newPage();
    attachCollectors(pa, 'spa-kick-A', sinkA);
    attachCollectors(pbPage, 'spa-kick-B', sinkB);
    try {
      await doLogin(pa);
      await waitShell(pa);
      const tokBefore = await storageDump(pa);
      const pBefore = await shot(pa, '07-before-kick.png');
      fs.writeFileSync(path.join(OUT, '07-before-kick-storage.json'), JSON.stringify(tokBefore, null, 2));
      console.log(`  [7] A' 已登录 ${pa.url()} tok=${JSON.stringify(tokBefore.flags)}`);
      await sleep(8000);

      await doLogin(pbPage);
      await waitShell(pbPage);
      console.log(`  [7] B 已登录 ${pbPage.url()}（语义上顶掉 A'）`);
      await sleep(2000);

      /* A' SPA 内点导航（不整页刷新） */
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
      await sleep(1500); /* 等 location.href 跳转与清理完成 */
      const tokAfter = await storageDump(pa);
      const pAfter = await shot(pa, '07-r3-refresh-cleanup.png');
      fs.writeFileSync(path.join(OUT, '07-r3-refresh-cleanup-storage.json'), JSON.stringify({ kicked, url: pa.url(), noticeText, storage: tokAfter, refreshWatch: sinkA.refreshWatch, badResponses: sinkA.badResponses }, null, 2));
      const clean = !tokAfter.flags.ls_token_present && !tokAfter.flags.ls_refresh_present && !tokAfter.flags.ss_refresh_present;
      const refreshRejected = sinkA.refreshWatch.length > 0 && sinkA.refreshWatch.every((r) => r.status >= 400);
      const api401 = sinkA.badResponses.some((r) => r.status === 401);
      record('7', 'SPA路径互顶被踢+refresh清理验证',
        kicked && clean && refreshRejected ? 'PASS' : (kicked ? 'WATCH' : 'FAIL'),
        [pBefore, pAfter, path.join(OUT, '07-r3-refresh-cleanup-storage.json')],
        `kicked=${kicked} 提示="${noticeText.slice(0, 40)}" storage=${JSON.stringify(tokAfter.flags)} api401=${api401} refresh(HTTP${sinkA.refreshWatch.map(r => r.status).join(',')})`);
      fs.writeFileSync(path.join(OUT, '07-r3-refresh-cleanup-evidence.json'), JSON.stringify({ console: sinkA.console, badResponses: sinkA.badResponses, refreshWatch: sinkA.refreshWatch }, null, 2));

      /* ===== 步 7b：防复活 —— 5s 后二次导航仍被挡 ===== */
      await sleep(5000);
      await pa.goto(BASE + '/v2/overview', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
      let revived = false;
      try { await pa.locator('.v2-shell').waitFor({ state: 'visible', timeout: 15000 }); revived = true; } catch { /* 仍在登录页 = 预期 */ }
      const tokFinal = await storageDump(pa);
      const pRevival = await shot(pa, '07b-anti-revive.png');
      fs.writeFileSync(path.join(OUT, '07b-anti-revive-storage.json'), JSON.stringify({ revived, url: pa.url(), storage: tokFinal, refreshWatch: sinkA.refreshWatch }, null, 2));
      record('7b', '防复活：再次导航仍被挡', revived ? 'FAIL' : 'PASS', [pRevival, path.join(OUT, '07b-anti-revive-storage.json')],
        `复活=${revived} url=${pa.url()} storage=${JSON.stringify(tokFinal.flags)} refresh总请求=${sinkA.refreshWatch.length}`);
    } catch (e) {
      const pa2 = (await browser.contexts()).flatMap(c => c.pages())[0];
      if (pa2) await shot(pa2, '07-kick-FAIL.png').catch(() => {});
      record('7', 'SPA路径互顶', 'FAIL', [], String(e));
      fs.writeFileSync(path.join(OUT, '07-r3-refresh-cleanup-evidence.json'), JSON.stringify({ fatal: String(e), sinkA }, null, 2));
    }
    await ctxA.close().catch(() => {});
    /* ctxB（B 会话）暂不关——步 8 复用 */
  }

  /* ===== 步 8：404 页（复用 SPA 场景 B 会话，不另登录） ===== */
  if (pbPage) {
    const sink = { console: [], badResponses: [], refreshWatch: [] };
    attachCollectors(pbPage, 'step8', sink);
    try {
      await pbPage.goto(BASE + '/v2/__no_such__', { waitUntil: 'domcontentloaded', timeout: 45000 });
      await sleep(2500);
      const body = await pbPage.locator('body').innerText().catch(() => '');
      const has404 = body.includes('404') && body.includes('页面不存在');
      const p = await shot(pbPage, '08-not-found.png');
      record('8', '未知路由 404 页', has404 ? 'PASS' : 'WATCH', [p], `body含404=${has404} url=${pbPage.url()}`);
      await dumpEvidence(sink, '08-not-found');
    } catch (e) {
      const p = await shot(pbPage, '08-not-found-FAIL.png');
      record('8', '未知路由 404 页', 'FAIL', [p, await dumpEvidence(sink, '08-not-found')], String(e));
    }
    await pbPage.context().close().catch(() => {});
  }

  /* ===== 步 7c：D-01 boot 刷新路径复测（A'' 登录 #4 → B' 登录 #5 → A'' 整页导航 → boot refresh 拒 → 被踢） ===== */
  {
    const sinkA = { console: [], badResponses: [], refreshWatch: [] };
    const sinkB = { console: [], badResponses: [], refreshWatch: [] };
    const ctxA = await browser.newContext(ctxOpts);
    const ctxB = await browser.newContext(ctxOpts);
    const pa = await ctxA.newPage();
    const pb = await ctxB.newPage();
    attachCollectors(pa, 'boot-kick-A', sinkA);
    attachCollectors(pb, 'boot-kick-B', sinkB);
    try {
      await doLogin(pa);
      await waitShell(pa);
      console.log(`  [7c] A'' 已登录 ${pa.url()}`);
      await sleep(8000);
      await doLogin(pb);
      await waitShell(pb);
      console.log(`  [7c] B' 已登录（顶掉 A''）`);
      await sleep(2000);

      await pa.goto(BASE + '/v2/overview', { waitUntil: 'domcontentloaded', timeout: 45000 }).catch(() => {});
      let kicked = false;
      try { await pa.waitForURL(/\/login/, { timeout: 30000 }); kicked = true; } catch { /* 没被踢 */ }
      let noticeText = '';
      const notice = pa.locator('[data-testid="auth-kicked"]');
      if (kicked) {
        await notice.waitFor({ state: 'visible', timeout: 10000 }).catch(() => {});
        if (await notice.isVisible().catch(() => false)) noticeText = (await notice.innerText()).trim();
      }
      const tok = await storageDump(pa);
      const p = await shot(pa, '07c-boot-path-kick.png');
      fs.writeFileSync(path.join(OUT, '07c-boot-path-evidence.json'), JSON.stringify({ kicked, url: pa.url(), noticeText, storage: tok, refreshWatch: sinkA.refreshWatch, badResponses: sinkA.badResponses }, null, 2));
      const clean = !tok.flags.ls_token_present && !tok.flags.ls_refresh_present && !tok.flags.ss_refresh_present;
      const refreshRejected = sinkA.refreshWatch.length > 0 && sinkA.refreshWatch.every((r) => r.status >= 400);
      record('7c', 'D-01 boot刷新路径互顶（复测）',
        kicked && clean && refreshRejected ? 'PASS' : (kicked ? 'WATCH' : 'FAIL'), [p, path.join(OUT, '07c-boot-path-evidence.json')],
        `kicked=${kicked} 提示="${noticeText.slice(0, 40)}" storage=${JSON.stringify(tok.flags)} refresh(HTTP${sinkA.refreshWatch.map(r => r.status).join(',')})`);
    } catch (e) {
      record('7c', 'D-01 boot刷新路径互顶', 'FAIL', [], String(e));
      fs.writeFileSync(path.join(OUT, '07c-boot-path-evidence.json'), JSON.stringify({ fatal: String(e), sinkA }, null, 2));
    }
    await ctxA.close().catch(() => {});
    await ctxB.close().catch(() => {});
  }

  await browser.close();

  const summary = {
    head: '46828e1',
    at: new Date().toISOString(),
    successfulLogins: loginCount,
    failedLogins: failedLoginCount,
    results,
  };
  fs.writeFileSync(path.join(OUT, 'steps-summary.json'), JSON.stringify(summary, null, 2));
  console.log('\n===== SUMMARY =====');
  console.log(JSON.stringify(results, null, 2));
  console.log(`successfulLogins=${loginCount} failedLogins=${failedLoginCount}`);
})();
