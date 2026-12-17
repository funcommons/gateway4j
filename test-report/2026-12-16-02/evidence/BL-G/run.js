/* BL-G R4：N1 三实例 hover 防回归 + D-03/10/11/12 四抽 + 8 步壳扫保（只读不改仓库；i18n 主验已静态核验） */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')
const fs = require('fs')
const DIR = '/tmp/gw4j-regress4/BL-G'
const steps = [], consoleErrors = [], httpErrors = [], loadEvents = [], kicks = []
function log(step, status, detail) {
  const line = { step, status, detail }
  steps.push(line)
  const s = `[${status}] ${step} :: ${typeof detail === 'string' ? detail : JSON.stringify(detail)}`
  console.log(s)
  fs.appendFileSync(`${DIR}/steps.log`, s + '\n')
}
async function dump(name, obj) { fs.writeFileSync(`${DIR}/${name}.json`, JSON.stringify(obj, null, 2)) }
async function htmlState(page, name) {
  const st = await page.evaluate(() => ({
    className: document.documentElement.className,
    hasDark: document.documentElement.classList.contains('dark'),
    dataTheme: document.documentElement.getAttribute('data-theme'),
    lang: document.documentElement.getAttribute('lang'),
    bodyFont: getComputedStyle(document.body).fontFamily.slice(0, 120),
    bodyIsTimes: /times/i.test(getComputedStyle(document.body).fontFamily),
  }))
  dump(name, st)
  log(`html-state:${name}`, st.hasDark ? 'dark' : 'light', `className="${st.className}" fontTimes=${st.bodyIsTimes} lang=${st.lang}`)
  return st
}
async function stateDump(page, sel) {
  return page.evaluate((sel) => {
    const el = document.querySelector(sel)
    if (!el) return { missing: true }
    const cs = getComputedStyle(el)
    const rootCs = getComputedStyle(document.documentElement)
    return {
      matches: { hover: el.matches(':hover'), focus: el.matches(':focus'), focusVisible: el.matches(':focus-visible') },
      bg: cs.backgroundColor, color: cs.color, borderColor: cs.borderColor,
      vars: {
        primaryLight9: rootCs.getPropertyValue('--el-color-primary-light-9').trim(),
        buttonHoverBg: rootCs.getPropertyValue('--el-button-hover-bg-color').trim(),
        buttonHoverText: rootCs.getPropertyValue('--el-button-hover-text-color').trim(),
      },
    }
  }, sel)
}
async function hoverProbe(page, locator, sel, name) {
  await locator.hover()
  await page.waitForTimeout(500)
  const st = await stateDump(page, sel)
  const bb = await locator.boundingBox()
  if (bb) {
    const x = Math.max(0, bb.x - 30), y = Math.max(0, bb.y - 20)
    await page.screenshot({ path: `${DIR}/${name}.png`, clip: { x, y, width: Math.min(1440 - x, bb.width + 60), height: Math.min(900 - y, bb.height + 40) } })
    await page.screenshot({ path: `${DIR}/${name}--ctx.png` })
  }
  log(`N1-hover:${name}`, st.missing ? 'FAIL' : 'OK', st)
  return st
}
async function focusProbe(page, locator, sel, name) {
  await page.evaluate(() => { if (document.activeElement) document.activeElement.blur() })
  await locator.focus()
  await page.waitForTimeout(400)
  const st = await stateDump(page, sel)
  await page.screenshot({ path: `${DIR}/${name}.png` })
  log(`N1-focus:${name}`, st.missing ? 'FAIL' : 'OK', st)
  await page.evaluate(() => { if (document.activeElement) document.activeElement.blur() })
  await page.mouse.move(300, 500)
  await page.waitForTimeout(300)
  return st
}
async function pickSwatch(page, label) {
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: label }) }).first().click()
  await page.waitForTimeout(2500)
}
async function guardShell(page, tag) {
  if (/\/login$/.test(page.url())) { kicks.push({ tag, url: page.url(), t: new Date().toISOString() }); log(`kick:${tag}`, 'WARN', '意外回到登录页') }
}
const n1 = {}
const lum = (rgb) => { const m = rgb && rgb.match(/\d+/g); if (!m) return null; const [r, g, b] = m.slice(0, 3).map(Number).map(v => { const s = v / 255; return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4) }); return 0.2126 * r + 0.7152 * g + 0.0722 * b }

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  page.on('console', m => { if (m.type() === 'error') consoleErrors.push({ page: page.url().slice(-60), text: m.text().slice(0, 200) }) })
  page.on('response', r => { if (r.status() >= 400) httpErrors.push({ url: r.url().slice(-90), status: r.status }) })
  page.on('load', () => loadEvents.push(page.url().slice(-50)))

  /* ── P0 登录页浅色基线 ── */
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  await page.screenshot({ path: `${DIR}/00-login-light-baseline.png` })
  const s1 = await htmlState(page, 'html-state-login-light')

  /* ── P1 切深色（登录角落钮）→ D-12 ── */
  await page.locator('.auth-corner button').first().click()
  await pickSwatch(page, /^深色|Dark$/)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const d12 = await page.evaluate(() => {
    const g = (s) => { const el = document.querySelector(s); return el ? getComputedStyle(el).backgroundColor : null }
    return {
      hasDark: document.documentElement.classList.contains('dark'),
      authPageBg: g('.auth-page'), loginCardBg: g('.login-card'),
      inputBg: g('.login-card input'), cornerBg: g('.auth-corner button'),
    }
  })
  dump('07-d12-login-dark-colors', d12)
  await page.screenshot({ path: `${DIR}/07-login-dark-full.png` })
  log('D-12:登录页深色', d12.hasDark && d12.authPageBg && d12.loginCardBg ? 'OK' : 'FAIL', `pageLum=${lum(d12.authPageBg)?.toFixed(3)} cardLum=${lum(d12.loginCardBg)?.toFixed(3)} inputBg=${d12.inputBg}`)
  const s2 = await htmlState(page, 'html-state-login-dark')

  /* ── P2 N1 实例1：登录角落钮 ── */
  n1.loginCornerHover = await hoverProbe(page, page.locator('.auth-corner button').first(), '.auth-corner button', '01-login-corner-hover')
  n1.loginCornerFocus = await focusProbe(page, page.locator('.auth-corner button').first(), '.auth-corner button', '01-login-corner-focus')

  /* ── P3 登录（单 context）→ 壳深色 ── */
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([
    page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  await page.waitForTimeout(1500)
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.screenshot({ path: `${DIR}/11-topology-dark.png` })
  const s3 = await htmlState(page, 'html-state-shell-dark')
  log('login:单次登录成功(深色)', 'OK', page.url())

  /* ── P4 N1 实例2：顶栏外观钮 / 实例3：拓扑导出钮 ── */
  n1.topbarHover = await hoverProbe(page, page.locator('[data-testid="v2-theme-switch"] button').first(), '[data-testid="v2-theme-switch"] button', '02-topbar-trigger-hover')
  n1.topbarFocus = await focusProbe(page, page.locator('[data-testid="v2-theme-switch"] button').first(), '[data-testid="v2-theme-switch"] button', '02-topbar-trigger-focus')
  n1.exportHover = await hoverProbe(page, page.locator('[data-testid="rt-export-json"]').first(), '[data-testid="rt-export-json"]', '03-topology-export-hover')
  n1.exportFocus = await focusProbe(page, page.locator('[data-testid="rt-export-json"]').first(), '[data-testid="rt-export-json"]', '03-topology-export-focus')
  dump('n1-probes', n1)

  /* ── P5 深色三页 ── */
  await page.goto('http://localhost:9302/v2/plugins', { waitUntil: 'load' })
  await page.locator('[data-testid="plg-open-shared"]').waitFor({ state: 'visible', timeout: 20000 }).catch(() => null)
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/12-plugins-dark.png` })
  await guardShell(page, 'plugins-dark')
  await page.goto('http://localhost:9302/v2/monitor', { waitUntil: 'load' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${DIR}/13-monitor-dark.png` })
  await guardShell(page, 'monitor-dark')
  log('step-深色三页', 'OK', '11/12/13')

  /* ── P6 主题持久 reload ── */
  await page.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const persist = await page.evaluate(() => ({
    hasDark: document.documentElement.classList.contains('dark'),
    dataTheme: document.documentElement.getAttribute('data-theme'),
    themeKeys: JSON.stringify(Object.fromEntries(Object.entries(localStorage).filter(([k]) => /theme/i.test(k)))),
  }))
  dump('theme-persist-dark', persist)
  await page.screenshot({ path: `${DIR}/14-theme-persist-dark.png` })
  log('step-主题持久reload(深)', persist.hasDark ? 'OK' : 'FAIL', persist)

  /* ── P7 语言 EN 即时（D-11） ── */
  await page.evaluate(() => { window.__blG4 = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(900)
  const enNow = await page.evaluate(() => ({
    markerAlive: window.__blG4 === 'alive',
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
    navText: (document.querySelector('[data-testid^="v2-nav-"]') || {}).textContent?.trim(),
  }))
  dump('06-d11-locale-en-reactive', enNow)
  await page.screenshot({ path: `${DIR}/15-lang-en-dark.png` })
  log('step-语言EN即时(D-11)', enNow.triggerText === 'Appearance' && enNow.markerAlive ? 'OK' : 'CHECK', enNow)

  /* ── P8 EN 持久 reload + 回 zh ── */
  await page.reload({ waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const enPersist = await page.evaluate(() => ({
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
    stillDark: document.documentElement.classList.contains('dark'),
  }))
  dump('16-lang-en-persist', enPersist)
  await page.screenshot({ path: `${DIR}/16-lang-en-persist.png` })
  log('step-语言EN持久reload', enPersist.triggerText === 'Appearance' ? 'OK' : 'FAIL', enPersist)
  await page.evaluate(() => { window.__blG4b = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(900)
  const zhNow = await page.evaluate(() => ({
    markerAlive: window.__blG4b === 'alive',
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
  }))
  dump('06b-locale-zh-back', zhNow)
  await page.screenshot({ path: `${DIR}/17-lang-zh-back-dark.png` })
  log('step-语言回zh即时', zhNow.triggerText === '外观' && zhNow.markerAlive ? 'OK' : 'CHECK', zhNow)

  /* ── P9 404 深色 ── */
  await page.goto('http://localhost:9302/v2/__no_such__', { waitUntil: 'load' })
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/20-404-dark.png` })
  const s4 = await htmlState(page, 'html-state-404-dark')

  /* ── P10 UI 切浅色 → 浅色三页 ── */
  await page.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.locator('[data-testid="v2-theme-switch"] button').first().click()
  await pickSwatch(page, /^浅色|Light$/)
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  const lightShell = await page.evaluate(() => ({ hasDark: document.documentElement.classList.contains('dark'), dataTheme: document.documentElement.getAttribute('data-theme') }))
  await page.screenshot({ path: `${DIR}/08-topology-light.png` })
  const s5 = await htmlState(page, 'html-state-shell-light')
  log('step-切浅色', !lightShell.hasDark ? 'OK' : 'FAIL', lightShell)
  await page.goto('http://localhost:9302/v2/plugins', { waitUntil: 'load' })
  await page.locator('[data-testid="plg-open-shared"]').waitFor({ state: 'visible', timeout: 15000 }).catch(() => null)
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/09-plugins-light.png` })
  const plgRows = await page.evaluate(() => document.querySelectorAll('[data-testid^="plg-row-"], .el-table__body-wrapper tbody tr').length)
  await page.goto('http://localhost:9302/v2/monitor', { waitUntil: 'load' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${DIR}/10-monitor-light.png` })
  await guardShell(page, 'light-pages')
  log('step-浅色三页', 'OK', `08/09/10 插件行数=${plgRows}`)

  /* ── P11 404 浅色 ── */
  await page.goto('http://localhost:9302/v2/__no_such__', { waitUntil: 'load' })
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/19-404-light.png` })
  const s6 = await htmlState(page, 'html-state-404-light')

  /* ── P12 ⌘K 现状复核（应仍移除） ── */
  await page.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(600)
  await page.keyboard.press('Meta+k')
  await page.waitForTimeout(900)
  const cmdkMeta = await page.evaluate(() => ({
    dialogs: document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"]').length,
    popperVisible: Array.from(document.querySelectorAll('.el-popper')).filter(p => getComputedStyle(p).display !== 'none' && p.offsetParent !== null).length,
    bodyHasCmdk: !!document.querySelector('[class*="command"], [class*="cmdk"], [class*="palette"]'),
    cmdkText: /命令面板|Command palette|输入命令|Type a command/.test(document.body.innerText),
  }))
  await page.screenshot({ path: `${DIR}/21-cmdk-meta.png` })
  await page.keyboard.press('Control+k')
  await page.waitForTimeout(900)
  const cmdkCtrl = await page.evaluate(() => ({
    dialogs: document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"]').length,
    popperVisible: Array.from(document.querySelectorAll('.el-popper')).filter(p => getComputedStyle(p).display !== 'none' && p.offsetParent !== null).length,
    cmdkText: /命令面板|Command palette|输入命令|Type a command/.test(document.body.innerText),
  }))
  await page.screenshot({ path: `${DIR}/21b-cmdk-ctrl.png` })
  dump('21-cmdk-probe', { meta: cmdkMeta, ctrl: cmdkCtrl })
  log('step-⌘K现状', cmdkMeta.dialogs === 0 && cmdkMeta.popperVisible === 0 && !cmdkMeta.bodyHasCmdk && !cmdkMeta.cmdkText ? 'OK(仍移除)' : 'CHECK', { meta: cmdkMeta, ctrl: cmdkCtrl })

  /* ── 汇总：D-03 / D-10 跨相位汇总 ── */
  dump('04-d03-html-states', { 'login-light': s1, 'login-dark': s2, 'shell-dark': s3, '404-dark': s4, 'shell-light': s5, '404-light': s6 })
  dump('05-d10-font-stacks', {
    'login-light': s1.bodyFont, 'login-dark': s2.bodyFont, 'shell-dark': s3.bodyFont, 'shell-light': s5.bodyFont,
    anyTimes: [s1, s2, s3, s5].some(x => x.bodyIsTimes),
  })
  const d03pass = s2.hasDark && s3.hasDark && s4.hasDark && !s1.hasDark && !s5.hasDark && !s6.hasDark
  log('D-03:html.dark 挂载', d03pass ? 'OK' : 'FAIL', 'dark 3 相位挂 + light 3 相位不挂')
  const d10pass = ![s1, s2, s3, s5].some(x => x.bodyIsTimes)
  log('D-10:全局字体栈', d10pass ? 'OK' : 'FAIL', `anyTimes=${d10pass}`)
  dump('summary', {
    head: '019da6e', when: new Date().toISOString(), steps, consoleErrors, httpErrors,
    loadEvents: loadEvents.length, kicks, loginCount: 1,
    consoleErrorCount: consoleErrors.length, httpErrorCount: httpErrors.length,
  })
  console.log('===SUMMARY=== steps=' + steps.length + ' consoleErr=' + consoleErrors.length + ' httpErr=' + httpErrors.length + ' loads=' + loadEvents.length + ' kicks=' + kicks.length)
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); process.exit(1) })
