/* 同跑对照：全页截图 vs 元素截图 vs 计算样式，登录页深色外观钮 */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.locator('.auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.waitForTimeout(3000)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1000)
  // 无点击、无聚焦状态：
  const dump = await page.evaluate(() => {
    const btn = document.querySelector('.auth-corner button')
    const cs = getComputedStyle(btn)
    return {
      activeEl: document.activeElement ? document.activeElement.tagName : null,
      matchesFocus: btn.matches(':focus'), matchesFv: btn.matches(':focus-visible'), matchesHover: btn.matches(':hover'),
      bg: cs.backgroundColor, transition: cs.transition,
    }
  })
  console.log('no-interaction dump:', JSON.stringify(dump, null, 2))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/x1-full-no-interact.png' })
  await page.locator('.auth-corner').screenshot({ path: '/tmp/gw4j-regress2/BL-G/x2-el-no-interact.png' })
  // 点击聚焦后再来一轮：
  await page.locator('.auth-corner button').first().click()
  await page.waitForTimeout(800)
  const dump2 = await page.evaluate(() => {
    const btn = document.querySelector('.auth-corner button')
    const cs = getComputedStyle(btn)
    return {
      matchesFocus: btn.matches(':focus'), matchesFv: btn.matches(':focus-visible'), matchesHover: btn.matches(':hover'),
      bg: cs.backgroundColor,
      focusStyle: btn.matches(':focus-visible') ? getComputedStyle(btn).backgroundColor : null,
    }
  })
  console.log('after-click dump:', JSON.stringify(dump2, null, 2))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/x3-full-after-click.png' })
  await page.locator('.auth-corner').screenshot({ path: '/tmp/gw4j-regress2/BL-G/x4-el-after-click.png' })
  await browser.close()
  console.log('done')
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
