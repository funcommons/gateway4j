/* 探针：深色壳层 hover 外观钮 / 其他 el-button default 钮的 hover 底色（波及面） */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([
    page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  await page.waitForTimeout(1500)
  // UI 切深色
  await page.locator('[data-testid="v2-theme-switch"] button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1500)
  // 壳层外观钮 hover
  const trigger = page.locator('[data-testid="v2-theme-switch"] button').first()
  await trigger.hover()
  await page.waitForTimeout(400)
  const hoverDump = await page.evaluate(() => {
    const btn = document.querySelector('[data-testid="v2-theme-switch"] button')
    const cs = getComputedStyle(btn)
    const varCs = {
      primaryLight9: cs.getPropertyValue('--el-color-primary-light-9').trim(),
      buttonHoverBg: cs.getPropertyValue('--el-button-hover-bg-color').trim(),
    }
    return { hover: btn.matches(':hover'), bg: cs.backgroundColor, color: cs.color, vars: varCs }
  })
  console.log('shell-dark-trigger-hover:', JSON.stringify(hoverDump, null, 2))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/15b-shell-dark-trigger-hover.png', clip: { x: 1100, y: 0, width: 340, height: 70 } })
  // 静止态对照
  await page.mouse.move(400, 400)
  await page.waitForTimeout(400)
  const rest = await page.evaluate(() => {
    const btn = document.querySelector('[data-testid="v2-theme-switch"] button')
    return { bg: getComputedStyle(btn).backgroundColor }
  })
  console.log('shell-dark-trigger-rest:', JSON.stringify(rest))
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
