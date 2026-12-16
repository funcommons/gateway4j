/* 补充探针：深色下 plugins 页 el-table 表头/单元格计算样式（首轮探针在表格渲染前跑，th=null） */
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
  if (!/\/v2\/routes\/topology/.test(page.url())) {
    await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
    await page.locator('input').first().fill('admin')
    await page.locator('input[type="password"]').first().fill('admin123')
    await page.getByRole('button', { name: '登录', exact: true }).click()
    await page.waitForTimeout(1500)
  }
  // UI 切深色
  await page.locator('[data-testid="v2-theme-switch"] button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1500)
  await page.goto('http://localhost:9302/v2/plugins', { waitUntil: 'load' })
  await page.locator('.plg-table').first().waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1500)
  const probe = await page.evaluate(() => {
    const g = el => el ? getComputedStyle(el).backgroundColor : null
    const ths = Array.from(document.querySelectorAll('.plg-table th')).slice(0, 3).map(el => ({ cls: el.className.slice(0, 40), bg: g(el) }))
    const tds = Array.from(document.querySelectorAll('.plg-table td')).slice(0, 3).map(el => g(el))
    const inner = document.querySelector('.plg-table')
    const row = document.querySelector('.plg-table tbody tr')
    return { ths, td0: tds[0] ?? null, tableBg: g(inner), rowBg: g(row), tableCount: document.querySelectorAll('.plg-table').length, elVarBg: getComputedStyle(document.documentElement).getPropertyValue('--el-bg-color').trim() }
  })
  console.log(JSON.stringify(probe, null, 2))
  await page.screenshot({ path: '/tmp/gw4j-regress2/BL-G/02-dark-ep-comp.png', fullPage: false })
  console.log('[shot] 02-dark-ep-comp.png (with table)')
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
