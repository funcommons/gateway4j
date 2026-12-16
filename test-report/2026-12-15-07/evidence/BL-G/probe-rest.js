/* 补充探针：静止态底色对照（hover 是否确有变化）+ ⌘K 精查（可见性对比 + 文案搜索） */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')
const fs = require('fs')
const DIR = '/tmp/gw4j-regress3/BL-G'
async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  const out = {}
  // 登录页深色：角落钮静止态
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.locator('.auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.waitForTimeout(2500)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.mouse.move(300, 500)
  await page.waitForTimeout(500)
  out.cornerRest = await page.evaluate(() => {
    const el = document.querySelector('.auth-corner button')
    const cs = getComputedStyle(el)
    return { hover: el.matches(':hover'), bg: cs.backgroundColor, color: cs.color, borderColor: cs.borderColor }
  })
  await page.screenshot({ path: `${DIR}/x-rest-corner-login-dark.png`, clip: { x: 1100, y: 0, width: 340, height: 70 } })
  // 登录
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([
    page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  await page.waitForTimeout(1500)
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.mouse.move(300, 600)
  await page.waitForTimeout(500)
  out.exportRest = await page.evaluate(() => {
    const el = document.querySelector('[data-testid="rt-export-json"]')
    const cs = getComputedStyle(el)
    return { hover: el.matches(':hover'), bg: cs.backgroundColor, color: cs.color }
  })
  // ⌘K 精查：前后可见弹层对比
  const before = await page.evaluate(() => Array.from(document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"], .el-popper')).filter(p => { const cs = getComputedStyle(p); return cs.display !== 'none' && cs.visibility !== 'hidden' && p.getClientRects().length > 0 }).length)
  await page.keyboard.press('Meta+k')
  await page.waitForTimeout(1000)
  const after = await page.evaluate(() => {
    const vis = Array.from(document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"], .el-popper')).filter(p => { const cs = getComputedStyle(p); return cs.display !== 'none' && cs.visibility !== 'hidden' && p.getClientRects().length > 0 })
    return {
      visibleCount: vis.length,
      texts: vis.map(v => (v.textContent || '').trim().slice(0, 40)).filter(Boolean),
      paletteByWord: ['命令面板', 'Command Palette', 'Search pages', '搜索页面'].some(w => document.body.innerText.includes(w)),
    }
  })
  out.cmdk = { beforeVisible: before, afterMeta: after }
  await page.screenshot({ path: `${DIR}/21-cmdk-probe.png` })
  fs.writeFileSync(`${DIR}/rest-and-cmdk.json`, JSON.stringify(out, null, 2))
  console.log(JSON.stringify(out, null, 2))
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
