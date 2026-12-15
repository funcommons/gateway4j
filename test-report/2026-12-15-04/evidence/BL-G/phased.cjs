/* Phase D：重新登录补拍 07（UI 切深色 → reload → 截 topology）+ 深色监控整页 */
const M = require('./shoot.cjs');
const { chromium, fs, DIR, BASE, summary } = M;
(async () => {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  const page = await ctx.newPage();
  M.wire(page);
  M.curStage = '00-login-2';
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
  await page.waitForTimeout(2000);
  await M.switchThemeUI(page, 'dark');
  summary.reloadCount++;
  await page.reload({ waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(2200);
  const kicked1 = await M.checkKicked(page, 'reload-dark-1');
  summary.reloadTheme3 = await page.evaluate(() => ({
    dataTheme: document.documentElement.getAttribute('data-theme'),
    className: document.documentElement.className,
    ls: localStorage.getItem('fc-theme-provider'),
  }));
  await M.shoot(page, '07-theme-persist');
  summary.reloadCount++;
  await M.gotoPage(page, '/v2/monitor', '06-dark-monitor-full', 4000);
  await page.screenshot({ path: `${DIR}/06b-dark-monitor-full.png`, fullPage: true });
  fs.writeFileSync(`${DIR}/state-dark.json`, JSON.stringify(await ctx.storageState()));
  fs.writeFileSync(`${DIR}/summary-d.json`, JSON.stringify(summary, null, 2));
  console.log('PHASE D DONE', JSON.stringify({ kicked1 }));
  await browser.close();
})().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/summary-d.json`, JSON.stringify(M.summary, null, 2)); process.exit(1); });
