/* 补充探针：登录页深色下角落外观钮与弹层的计算底色（公开页，无需登录） */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  // 角落切换器切深色（UI 路径）
  await page.locator('.auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.waitForTimeout(2500)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  const probe = await page.evaluate(() => {
    const g = (el, p) => el ? getComputedStyle(el)[p] : null
    const cornerBtn = document.querySelector('.auth-corner button')
    const btnInner = cornerBtn ? cornerBtn.querySelector('.el-button') || cornerBtn : null
    return {
      dataTheme: document.documentElement.getAttribute('data-theme'),
      hasDark: document.documentElement.classList.contains('dark'),
      cornerBtnTag: cornerBtn ? cornerBtn.tagName + '.' + cornerBtn.className : null,
      cornerBtnBg: g(cornerBtn, 'backgroundColor'),
      cornerBtnColor: g(cornerBtn, 'color'),
      cornerBtnComputedBg: g(btnInner, 'backgroundColor'),
      authPageBg: g(document.querySelector('.auth-page'), 'backgroundColor'),
    }
  })
  console.log(JSON.stringify(probe, null, 2))
  // 打开弹层看深色下弹层底色
  await page.locator('.auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.waitForTimeout(500)
  const popper = await page.evaluate(() => {
    const p = document.querySelector('.el-popover.el-popper:not([style*="display: none"])')
    const el = p || document.querySelector('.el-popper')
    return { popperBg: el ? getComputedStyle(el).backgroundColor : null }
  })
  console.log('popover-dark:', JSON.stringify(popper))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/07b-login-dark-popover-open.png' })
  console.log('[shot] 07b-login-dark-popover-open.png')
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
