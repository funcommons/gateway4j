/* 同会话对照：语言切换前后的 html 变量值 + 标题截图 */
const { chromium } = require('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright');
const fs = require('fs');
const DIR = '/tmp/gw4j-regress/BL-G';
(async () => {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
  const page = await ctx.newPage();
  await page.goto('http://localhost:9302/login', { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('button:has-text("登录")', { timeout: 20000 });
  await page.locator('input').first().fill('admin');
  await page.locator('input[type="password"]').first().fill('admin123');
  await Promise.all([page.waitForURL('**/v2/routes/topology', { timeout: 30000 }), page.getByRole('button', { name: '登录' }).click()]);
  await page.waitForSelector('.v2-shell', { timeout: 20000 });
  await page.waitForTimeout(1500);
  const dump = async (tag) => {
    const d = await page.evaluate(() => {
      const html = document.documentElement;
      const titleEl = document.querySelector('.v2-page-head h2, .v2-page-title, h1, h2');
      const cs = titleEl ? getComputedStyle(titleEl) : null;
      return {
        lang: html.lang, brand: html.getAttribute('data-brand'), theme: html.getAttribute('data-theme'), cls: html.className,
        brandFontVar: html.style.getPropertyValue('--brand-font-family') || getComputedStyle(html).getPropertyValue('--brand-font-family').slice(0, 120),
        appFontVar: getComputedStyle(html).getPropertyValue('--app-font-family').slice(0, 120),
        sansVar: getComputedStyle(html).getPropertyValue('--font-sans').slice(0, 120),
        titleText: titleEl ? titleEl.textContent.trim().slice(0, 30) : null,
        titleFF: cs ? cs.fontFamily.slice(0, 120) : null,
        bodyFF: getComputedStyle(document.body).fontFamily.slice(0, 120),
      };
    });
    console.log(tag, JSON.stringify(d, null, 1));
    fs.appendFileSync(`${DIR}/fontdump.jsonl`, JSON.stringify({ tag, ...d }) + '\n');
    await page.screenshot({ path: `${DIR}/font-${tag}.png`, clip: { x: 0, y: 40, width: 900, height: 220 } });
    return d;
  };
  fs.writeFileSync(`${DIR}/fontdump.jsonl`, '');
  await dump('before-toggle');
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1000);
  await dump('after-en');
  await page.getByTestId('v2-lang-switch').click();
  await page.waitForTimeout(1000);
  await dump('after-zh');
  await browser.close();
})().catch(e => { console.error('FATAL', e); process.exit(1); });
