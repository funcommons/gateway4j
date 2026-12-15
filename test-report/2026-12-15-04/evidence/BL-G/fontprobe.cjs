/* 探针：语言切换前后 html lang 与关键元素 font-family */
const M = require('./shoot.cjs');
const { chromium, fs, DIR, BASE, summary } = M;
(async () => {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  const page = await ctx.newPage();
  M.wire(page);
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('button:has-text("登录")', { timeout: 20000 });
  await page.locator('input').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await Promise.all([page.waitForURL('**/v2/routes/topology', { timeout: 30000 }), page.getByRole('button', { name: '登录' }).click()]);
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  const probe = () => page.evaluate(() => {
    const pick = (sel) => { const el = document.querySelector(sel); return el ? getComputedStyle(el).fontFamily.slice(0, 90) : null; };
    return {
      lang: document.documentElement.lang,
      shell: pick('.v2-shell'),
      pageTitle: pick('.v2-title') || pick('h1') || pick('.v2-page-title'),
      body: pick('body'),
    };
  });
  summary.before = await probe();
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1000);
  summary.afterEn = await probe();
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1000);
  summary.afterZh = await probe();
  // 监控页同探
  await page.goto(BASE + '/v2/monitor', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(1500);
  summary.monitorZh = await probe();
  fs.writeFileSync(`${DIR}/fontprobe.json`, JSON.stringify(summary, null, 2));
  console.log(JSON.stringify(summary, null, 1));
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
