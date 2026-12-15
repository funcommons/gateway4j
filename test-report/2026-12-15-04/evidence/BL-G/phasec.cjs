/* BL-G Phase C：07 补拍（topology 深色 reload）+ 监控深色整页 + 登录深色输入态 */
const M = require('./shoot.cjs');
const { chromium, fs, DIR, BASE, summary } = M;

(async () => {
  const browser = await chromium.launch();
  const state = JSON.parse(fs.readFileSync(`${DIR}/state.json`, 'utf8'));

  // —— 深色登录态：复用 storageState，init 前把主题种回 dark（state 存的是 light）——
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 }, storageState: state });
  await ctx.addInitScript(() => {
    const raw = localStorage.getItem('fc-theme-provider');
    const v = raw ? JSON.parse(raw) : null;
    localStorage.setItem('fc-theme-provider', JSON.stringify({ v: 1, brand: (v && v.brand) || 'ldx2', theme: 'dark' }));
  });
  const page = await ctx.newPage();
  M.wire(page);
  M.curStage = '07-retake';
  await M.gotoPage(page, '/v2/routes/topology', '07-retake', 2500);
  summary.reloadTheme2 = await page.evaluate(() => ({
    dataTheme: document.documentElement.getAttribute('data-theme'),
    className: document.documentElement.className,
  }));
  await M.shoot(page, '07-theme-persist');
  await M.gotoPage(page, '/v2/monitor', '06-dark-monitor-full', 4000);
  await page.screenshot({ path: `${DIR}/06b-dark-monitor-full.png`, fullPage: true });
  console.log('PHASE C part1 DONE');

  // —— 登录页深色：输入文字后的可读性 ——
  const ctxD = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  await ctxD.addInitScript(() => {
    if (!localStorage.getItem('fc-theme-provider')) {
      localStorage.setItem('fc-theme-provider', JSON.stringify({ v: 1, brand: 'ldx2', theme: 'dark' }));
    }
  });
  const pd = await ctxD.newPage();
  M.wire(pd);
  M.curStage = '12b-login-dark-typed';
  await pd.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await pd.waitForSelector('input', { timeout: 20000 });
  await pd.locator('input').first().fill('admin');
  await pd.locator('input[type="password"]').first().fill('admin123');
  await pd.waitForTimeout(600);
  summary.loginDarkTyped = await pd.evaluate(() => {
    const inp = document.querySelector('.el-input__inner') || document.querySelector('input');
    const cs = inp ? getComputedStyle(inp) : null;
    return { inputColor: cs ? cs.color : null, inputBg: cs ? cs.backgroundColor : null, caret: cs ? cs.caretColor : null };
  });
  console.log('loginDarkTyped:', JSON.stringify(summary.loginDarkTyped));
  await pd.locator('.login-card').screenshot({ path: `${DIR}/12b-login-dark-typed.png` });
  fs.writeFileSync(`${DIR}/summary-c.json`, JSON.stringify(summary, null, 2));
  console.log('PHASE C DONE');
  await browser.close();
})().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/summary-c.json`, JSON.stringify(M.summary, null, 2)); process.exit(1); });
