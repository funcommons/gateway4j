/* BL-G 主流程 */
const M = require('./shoot.cjs');
const { chromium, fs, DIR, BASE, summary } = M;

(async () => {
  const browser = await chromium.launch();
  const ctxA = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  const page = await ctxA.newPage();
  M.wire(page);
  const ls = () => page.evaluate(() => JSON.stringify({
    fc: localStorage.getItem('fc-theme-provider'), lang: localStorage.getItem('gw4j_lang'),
    hasToken: !!localStorage.getItem('gw4j_token'), keys: Object.keys(localStorage),
  }));
  const stage = (s) => { M.curStage = s; };

  // —— 登录一次 ——
  stage('00-login');
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('button:has-text("登录")', { timeout: 20000 });
  summary.loginCount++;
  await page.locator('input').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await Promise.all([
    page.waitForURL('**/v2/routes/topology', { timeout: 30000 }),
    page.getByRole('button', { name: '登录' }).click(),
  ]);
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(2500);
  summary.steps['login'] = 'ok url=' + page.url();
  summary.initLS = await ls();
  console.log('INIT localStorage:', summary.initLS);

  // —— 01-03 浅色三页 ——
  stage('01-light-topology');
  await M.shoot(page, '01-light-topology');
  await M.gotoPage(page, '/v2/plugins', '02-light-plugins');
  await M.shoot(page, '02-light-plugins');
  await M.gotoPage(page, '/v2/monitor', '03-light-monitor', 3500);
  await M.shoot(page, '03-light-monitor');

  // —— 13 404 浅色 ——
  await M.gotoPage(page, '/v2/overview', '13-notfound-light');
  summary.notfoundText = await page.locator('.v2-main').innerText().then(t => t.replace(/\n/g, '|').slice(0, 160)).catch(() => 'n/a');
  await M.shoot(page, '13-notfound-light');

  // —— 切深色（UI 按钮）——
  stage('switch-dark');
  await M.switchThemeUI(page, 'dark');
  summary.darkClassAfterSwitch = await page.evaluate(() => document.documentElement.className);
  console.log('after dark switch html.className:', summary.darkClassAfterSwitch);
  await M.gotoPage(page, '/v2/routes/topology', '04-dark-topology', 3000);
  summary.darkTopoLS = await ls();
  await M.shoot(page, '04-dark-topology');
  await M.gotoPage(page, '/v2/plugins', '05-dark-plugins');
  await M.shoot(page, '05-dark-plugins');
  await M.gotoPage(page, '/v2/monitor', '06-dark-monitor', 3500);
  await M.shoot(page, '06-dark-monitor');

  // —— 14 404 深色 ——
  await M.gotoPage(page, '/v2/overview', '14-notfound-dark');
  await M.shoot(page, '14-notfound-dark');

  // —— 07 刷新后主题保持 ——
  summary.reloadCount++;
  stage('07-theme-persist');
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(2000);
  await M.checkKicked(page, 'reload-after-dark');
  summary.reloadTheme = await page.evaluate(() => ({
    dataTheme: document.documentElement.getAttribute('data-theme'),
    className: document.documentElement.className,
  }));
  summary.persistLS = await ls();
  await M.shoot(page, '07-theme-persist');

  // —— 存登录态 ——
  fs.writeFileSync(`${DIR}/state.json`, JSON.stringify(await ctxA.storageState()));

  // —— 语言切 EN ——
  stage('08-lang-en');
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1200);
  summary.enNavText = await page.locator('.v2-side').innerText().then(t => t.replace(/\n/g, '|').slice(0, 200)).catch(() => 'n/a');
  summary.enLangLS = await ls();
  await M.shoot(page, '08-lang-en');
  await M.gotoPage(page, '/v2/monitor', '09-lang-en-monitor', 3500);
  await M.shoot(page, '09-lang-en-monitor');

  // —— 切回 zh + 持久化 ——
  stage('10-lang-back');
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1200);
  summary.zhNavText = await page.locator('.v2-side').innerText().then(t => t.replace(/\n/g, '|').slice(0, 200)).catch(() => 'n/a');
  await M.shoot(page, '10-lang-back');
  summary.reloadCount++;
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(1500);
  await M.checkKicked(page, 'reload-after-lang');
  summary.zhReloadNavText = await page.locator('.v2-side').innerText().then(t => t.replace(/\n/g, '|').slice(0, 200)).catch(() => 'n/a');
  summary.zhReloadLS = await ls();

  // —— 15 ⌘K ——
  await M.gotoPage(page, '/v2/routes/topology', '15-cmdk', 2000);
  await page.keyboard.press('Meta+k');
  await page.waitForTimeout(1500);
  summary.cmdkVisible = await page.evaluate(() => ({
    cmdRoot: !!document.querySelector('[data-testid="cmd-root"]'),
    dialogs: document.querySelectorAll('.el-overlay:not([style*="display: none"]), [role="dialog"]').length,
    bodyTail: document.body.lastElementChild ? String(document.body.lastElementChild.className) : '',
  }));
  await M.shoot(page, '15-cmdk');

  // —— 切回浅色（UI）——
  stage('switch-light');
  await M.switchThemeUI(page, 'light');
  summary.backLight = await page.evaluate(() => document.documentElement.getAttribute('data-theme'));
  fs.writeFileSync(`${DIR}/state.json`, JSON.stringify(await ctxA.storageState()));

  // —— 登出 → 登录页浅色 ——
  stage('11-login-light');
  await page.getByTestId('v2-logout').click();
  await page.waitForURL('**/login**', { timeout: 20000 });
  await page.waitForTimeout(1500);
  summary.loginPageState = await page.evaluate(() => ({
    themeSwitch: !!document.querySelector('[data-testid="v2-theme-switch"]'),
    anyFcTs: !!document.querySelector('.fc-ts-swatch, .fc-theme-switcher--trigger'),
    dataTheme: document.documentElement.getAttribute('data-theme'),
    className: document.documentElement.className,
  }));
  await M.shoot(page, '11-login-light');

  fs.writeFileSync(`${DIR}/summary.json`, JSON.stringify(summary, null, 2));
  console.log('PHASE A DONE', JSON.stringify({ login: summary.loginCount, reload: summary.reloadCount, kicked: summary.kickedCount }));
  await browser.close();
})().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/summary.json`, JSON.stringify(M.summary, null, 2)); process.exit(1); });
