/* ⌘K 可见性甄别补针：只读 */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')
const DIR = '/tmp/gw4j-regress4/BL-G'
async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([page.waitForURL(/topology/, { timeout: 30000 }).catch(() => null), page.getByRole('button', { name: '登录', exact: true }).click()])
  await page.waitForTimeout(2000)
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(600)
  const inspect = async (tag) => {
    const d = await page.evaluate(() => {
      const vis = (el) => { const cs = getComputedStyle(el); return cs.display !== 'none' && cs.visibility !== 'hidden' && el.offsetParent !== null }
      const dlgInfo = Array.from(document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"]')).map(el => ({ cls: el.className.slice(0, 50), visible: vis(el) }))
      const paletteEls = Array.from(document.querySelectorAll('[class*="command"], [class*="cmdk"], [class*="palette"]')).map(el => ({ tag: el.tagName, cls: (el.className || '').toString().slice(0, 60), visible: vis(el) }))
      return { dlgTotal: dlgInfo.length, dlgVisible: dlgInfo.filter(x => x.visible).length, dlgInfo, paletteEls, cmdkText: /命令面板|Command palette|输入命令|Type a command/.test(document.body.innerText) }
    })
    console.log(tag, JSON.stringify(d))
    return d
  }
  const before = await inspect('before:')
  await page.keyboard.press('Meta+k')
  await page.waitForTimeout(900)
  const afterMeta = await inspect('afterMeta:')
  await page.screenshot({ path: `${DIR}/21c-cmdk-meta-verify.png` })
  await page.keyboard.press('Control+k')
  await page.waitForTimeout(900)
  const afterCtrl = await inspect('afterCtrl:')
  require('fs').writeFileSync(`${DIR}/21-cmdk-visibility.json`, JSON.stringify({ before, afterMeta, afterCtrl }, null, 2))
  console.log('VERDICT visible-dialogs delta =', `${before.dlgVisible} -> ${afterMeta.dlgVisible} -> ${afterCtrl.dlgVisible}`)
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
