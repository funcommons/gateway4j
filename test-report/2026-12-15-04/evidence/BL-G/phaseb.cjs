/* BL-G Phase B：窄窗口三页 + 登录页深色 */
const M = require('./shoot.cjs');
const { chromium, fs, DIR, BASE, summary } = M;

(async () => {
  const browser = await chromium.launch();
  const state = JSON.parse(fs.readFileSync(`${DIR}/state.json`, 'utf8'));

  // —— 窄窗口 1280×800（复用登录态）——
  const ctxN = await browser.newContext({ viewport: { width: 1280, height: 800 }, storageState: state });
  const pn = await ctxN.newPage();
  M.wire(pn);
  M.curStage = '16-narrow-topology';
  await M.gotoPage(pn, '/v2/routes/topology', '16-narrow-topology', 3000);
  summary.narrowTheme = await pn.evaluate(() => document.documentElement.getAttribute('data-theme'));
  await M.shoot(pn, '16-narrow-topology');
  await M.gotoPage(pn, '/v2/plugins', '17-narrow-plugins');
  await M.shoot(pn, '17-narrow-plugins');
  await M.gotoPage(pn, '/v2/monitor', '18-narrow-monitor', 3500);
  await M.shoot(pn, '18-narrow-monitor');

  // —— 登录页深色（无外观钮 → 新 context + init 种值）——
  const ctxD = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  await ctxD.addInitScript(() => {
    if (!localStorage.getItem('fc-theme-provider')) {
      localStorage.setItem('fc-theme-provider', JSON.stringify({ v: 1, brand: 'ldx2', theme: 'dark' }));
    }
  });
  const pd = await ctxD.newPage();
  M.wire(pd);
  M.curStage = '12-login-dark';
  await pd.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await pd.waitForSelector('button:has-text("登录")', { timeout: 20000 });
  await pd.waitForTimeout(1500);
  summary.loginDarkState = await pd.evaluate(() => {
    const input = document.querySelector('.el-input__wrapper');
    return {
      dataTheme: document.documentElement.getAttribute('data-theme'),
      className: document.documentElement.className,
      pageBg: getComputedStyle(document.querySelector('.auth-page') || document.body).backgroundColor,
      inputBg: input ? getComputedStyle(input).backgroundColor : null,
      inputColor: input ? getComputedStyle(input).color : null,
    };
  });
  console.log('loginDarkState:', JSON.stringify(summary.loginDarkState));
  await M.shoot(pd, '12-login-dark');

  fs.writeFileSync(`${DIR}/summary-b.json`, JSON.stringify(summary, null, 2));
  console.log('PHASE B DONE');
  await browser.close();
})().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/summary-b.json`, JSON.stringify(M.summary, null, 2)); process.exit(1); });
