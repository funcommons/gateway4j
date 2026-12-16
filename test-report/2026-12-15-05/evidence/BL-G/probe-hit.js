/* 终裁探针：登录页深色下，外观钮中心点 elementFromPoint + 逐元素计算样式 + 元素截图 */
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
  const info = await page.evaluate(() => {
    const btn = document.querySelector('.auth-corner button')
    const r = btn.getBoundingClientRect()
    const cx = r.left + r.width / 2, cy = r.top + r.height / 2
    const top = document.elementFromPoint(cx, cy)
    const chain = []
    let n = top
    while (n && chain.length < 6) { chain.push(n.tagName + '.' + String(n.className).slice(0, 70)); n = n.parentElement }
    const cs = getComputedStyle(btn)
    return {
      rect: { x: r.left, y: r.top, w: r.width, h: r.height },
      topElement: top ? top.tagName + '.' + String(top.className).slice(0, 70) : null,
      chain,
      btnBg: cs.backgroundColor, btnColor: cs.color,
      btnVars: {
        elButtonBg: cs.getPropertyValue('--el-button-bg-color').trim(),
        elBgColor: cs.getPropertyValue('--el-bg-color').trim(),
        elFillColorBlank: cs.getPropertyValue('--el-fill-color-blank').trim(),
        elColorWhite: cs.getPropertyValue('--el-color-white').trim(),
      },
    }
  })
  console.log(JSON.stringify(info, null, 2))
  await page.locator('.auth-corner').screenshot({ path: '/tmp/gw4j-regress2/BL-G/07c-corner-element.png' })
  console.log('[shot] 07c-corner-element.png (element shot of .auth-corner)')
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
