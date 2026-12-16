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
  await page.locator('[data-testid="v2-theme-switch"] button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1500)
  // 找「导出」钮并 hover
  const btn = page.getByRole('button', { name: '导出' }).first()
  await btn.waitFor({ state: 'visible', timeout: 10000 })
  const before = await btn.evaluate(el => ({ cls: el.className.slice(0, 80), bg: getComputedStyle(el).backgroundColor }))
  await btn.hover()
  await page.waitForTimeout(400)
  const after = await btn.evaluate(el => ({ hover: el.matches(':hover'), bg: getComputedStyle(el).backgroundColor, color: getComputedStyle(el).color }))
  console.log('export-before:', JSON.stringify(before))
  console.log('export-hover:', JSON.stringify(after))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/15c-export-hover-dark.png', clip: { x: 700, y: 60, width: 740, height: 90 } })
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
