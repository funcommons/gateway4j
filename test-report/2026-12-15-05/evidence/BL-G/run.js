/* BL-G R2 主题与界面壳 — 验证 D-03/D-10/D-11/D-12 + 全流程回归
 * 只测只记只截图，不改任何仓库代码。
 */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')
const fs = require('fs')

const OUT = '/tmp/gw4j-regress2/BL-G'
const BASE = 'http://localhost:9302'
const S = [] // step log lines

function log(msg) { S.push(msg); console.log(msg) }

const consoleErrors = []
const httpErrors = []
let loadEvents = 0
let kicks = 0
let logins = 0
let explicitReloads = 0

function lum(c) {
  if (!c) return null
  const m = c.match(/rgba?\(([^)]+)\)/)
  if (!m) return null
  const parts = m[1].split(/[\s,/]+/).map(Number).filter(n => !Number.isNaN(n))
  if (parts.length < 3) return null
  const f = v => { const s = v / 255; return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4) }
  return 0.2126 * f(parts[0]) + 0.7152 * f(parts[1]) + 0.0722 * f(parts[2])
}
function contrast(fg, bg) {
  const a = lum(fg), b = lum(bg)
  if (a === null || b === null) return null
  const hi = Math.max(a, b), lo = Math.min(a, b)
  return (hi + 0.05) / (lo + 0.05)
}

const fontLines = []
async function fontDump(page, tag) {
  const data = await page.evaluate(() => {
    const root = getComputedStyle(document.documentElement)
    const pick = sel => {
      const el = document.querySelector(sel)
      return el ? getComputedStyle(el).fontFamily : null
    }
    return {
      tag: '',
      fontSansResolved: root.getPropertyValue('--font-sans').trim(),
      body: pick('body'),
      shell: pick('.v2-shell'),
      brand: pick('.v2-brand-name'),
      navItem: pick('.v2-nav-item'),
      page404: pick('.v2-page'),
      htmlLang: document.documentElement.lang,
    }
  })
  data.tag = tag
  data.bodyIsTimes = /Times/i.test(data.body || '')
  data.shellIsTimes = /Times/i.test(data.shell || '')
  fontLines.push(JSON.stringify(data))
  fs.appendFileSync(`${OUT}/03-font-dump.jsonl`, JSON.stringify(data) + '\n')
  log(`[font] ${tag}: body="${(data.body || '').slice(0, 60)}" --font-sans="${data.fontSansResolved.slice(0, 50)}" times=${data.bodyIsTimes}`)
  return data
}

async function htmlState(page) {
  return page.evaluate(() => {
    const h = document.documentElement
    return {
      className: h.className,
      classList: Array.from(h.classList),
      hasDark: h.classList.contains('dark'),
      dataTheme: h.getAttribute('data-theme'),
      dataBrand: h.getAttribute('data-brand'),
      lang: h.lang,
      elBgColor: getComputedStyle(h).getPropertyValue('--el-bg-color').trim(),
      appBgPage: getComputedStyle(h).getPropertyValue('--app-bg-page').trim(),
    }
  })
}

async function shot(page, name) {
  await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: false })
  log(`[shot] ${name}.png`)
}

async function gotoWait(page, url, waitSel, timeout = 20000) {
  await page.goto(BASE + url, { waitUntil: 'load', timeout })
  if (waitSel) await page.locator(waitSel).first().waitFor({ state: 'visible', timeout })
}

async function login(page, redirect = '/v2/routes/topology') {
  logins++
  await gotoWait(page, `/login?redirect=${redirect}`, 'button:has-text("登录")')
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([
    page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  await page.waitForTimeout(1500)
  if (!/\/v2\/routes\/topology/.test(page.url())) {
    // 竞态被踢：回登录页则重登一次闭环
    kicks++
    log(`[kick] login attempt landed on ${page.url()} — re-login once`)
    await gotoWait(page, `/login?redirect=${redirect}`, 'button:has-text("登录")')
    await page.locator('input').first().fill('admin')
    await page.locator('input[type="password"]').first().fill('admin123')
    await Promise.all([
      page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
      page.getByRole('button', { name: '登录', exact: true }).click(),
    ])
    await page.waitForTimeout(1500)
  }
}

/* 打开外观弹层（顶栏或登录页角落），返回无 */
async function openAppearance(page) {
  const trigger = page.locator('[data-testid="v2-theme-switch"] button').first()
  await trigger.waitFor({ state: 'visible', timeout: 10000 })
  await trigger.click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
}
async function readAppearanceLabel(page) {
  return page.locator('[data-testid="v2-theme-switch"] button').first().innerText()
}
async function clickSwatch(page, labelRe) {
  const sw = page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: labelRe }) })
  await sw.first().waitFor({ state: 'visible', timeout: 10000 })
  await sw.first().click()
}

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  page.on('console', m => { if (m.type() === 'error') consoleErrors.push(page.url() + ' :: ' + m.text().slice(0, 200)) })
  page.on('pageerror', e => consoleErrors.push(page.url() + ' :: PAGEERROR ' + String(e).slice(0, 200)))
  page.on('response', r => {
    if (r.status() >= 400) httpErrors.push(`${r.status()} ${r.url().slice(0, 160)}`)
  })
  page.on('load', () => { loadEvents++ })

  // ============ PHASE 0: 登录页浅色基线 ============
  await gotoWait(page, '/login', 'button:has-text("登录")')
  await page.evaluate(() => { window.__noReloadMarker = 'alive' })
  let st = await htmlState(page)
  log(`[phase0] login-light html: class="${st.className}" data-theme=${st.dataTheme} lang=${st.lang} --el-bg-color=${st.elBgColor} --app-bg-page=${st.appBgPage}`)
  fs.writeFileSync(`${OUT}/html-state-login-light.json`, JSON.stringify(st, null, 2))
  await fontDump(page, 'login-light-zh')
  await shot(page, '00-login-light-baseline')

  // ============ PHASE 1: 登录 ============
  await login(page)
  log(`[login#1] url=${page.url()} loadEvents=${loadEvents}`)

  // ============ PHASE 2: 浅色三页 + 404浅 + ⌘K ============
  await shot(page, '08-topology-light')
  await fontDump(page, 'topology-light-zh')
  // 对比度采样（浅色）
  let cd = await page.evaluate(() => {
    const g = (s, p) => { const el = document.querySelector(s); return el ? getComputedStyle(el)[p] : null }
    return { navColor: g('.v2-nav-item', 'color'), topBg: g('.v2-top', 'backgroundColor'), shellBg: g('.v2-shell', 'backgroundColor'), bodyFont: g('body', 'fontFamily') }
  })
  log(`[contrast-light] nav=${cd.navColor} topBg=${cd.topBg} contrast=${contrast(cd.navColor, cd.topBg)}`)
  await gotoWait(page, '/v2/plugins', '.v2-shell')
  await page.waitForTimeout(1200)
  await shot(page, '09-plugins-light')
  await gotoWait(page, '/v2/monitor', '.v2-shell')
  await page.waitForTimeout(1800)
  await shot(page, '10-monitor-light')
  // 404 浅色
  await gotoWait(page, '/v2/bogus-not-exist', '.v2-shell')
  await page.waitForTimeout(800)
  st = await htmlState(page)
  log(`[404-light] html.dark=${st.hasDark} url=${page.url()}`)
  await shot(page, '19-404-light')
  // ⌘K 探测（浅色，zh）
  await gotoWait(page, '/v2/routes/topology', '.v2-shell')
  await page.evaluate(() => { window.__cmdkProbe = [] })
  await page.keyboard.press('Meta+k')
  await page.waitForTimeout(900)
  const cmdk1 = await page.evaluate(() => {
    const cands = ['.command-palette', '[data-testid*="cmd"]', '[data-testid*="palette"]', '.cmdk', '[class*="command"]']
    const found = cands.filter(s => document.querySelector(s))
    document.querySelectorAll('[class*="command"], [class*="palette"], [data-testid*="cmd"], [data-testid*="palette"]').forEach(el => window.__cmdkProbe.push(el.tagName + '.' + el.className))
    return { found, probe: window.__cmdkProbe.slice(0, 10) }
  })
  log(`[cmdk-light] found=${JSON.stringify(cmdk1.found)} probe=${JSON.stringify(cmdk1.probe)}`)
  await shot(page, '21-cmdk')
  await page.keyboard.press('Escape')

  // ============ PHASE 3: 语言 EN（D-11 即时性 + D-10 EN 字体 + 持久化） ============
  await page.evaluate(() => { window.__noReloadMarker = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(300)
  const markerSurvives = await page.evaluate(() => window.__noReloadMarker === 'alive')
  const labelRightAfter = await readAppearanceLabel(page)
  const langAfter = await page.evaluate(() => ({ lang: document.documentElement.lang, stored: localStorage.getItem('gw4j_lang'), navText: document.querySelector('.v2-nav-item')?.innerText.trim() }))
  log(`[D-11] after EN click (no reload): markerSurvives=${markerSurvives} appearanceLabel="${labelRightAfter}" htmlLang=${langAfter.lang} gw4j_lang=${langAfter.stored} nav="${langAfter.navText}"`)
  // 打开弹层截图（EN 状态即时）
  await openAppearance(page)
  await shot(page, '05-locale-reactive')
  const popoverThemeLabels = await page.locator('.fc-ts-swatch__label').allInnerTexts()
  log(`[D-11] popover swatch labels (EN, immediate): ${JSON.stringify(popoverThemeLabels)}`)
  await page.keyboard.press('Escape')
  await page.waitForTimeout(400)
  await shot(page, '15-lang-en')
  await fontDump(page, 'topology-en')
  // reload → EN 持久 + label 仍 EN
  explicitReloads++
  await page.reload({ waitUntil: 'load' })
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const labelAfterReload = await readAppearanceLabel(page)
  const langPersist = await page.evaluate(() => ({ lang: document.documentElement.lang, stored: localStorage.getItem('gw4j_lang'), navText: document.querySelector('.v2-nav-item')?.innerText.trim() }))
  log(`[D-11-after-reload] label="${labelAfterReload}" lang=${langPersist.lang} stored=${langPersist.stored} nav="${langPersist.navText}"`)
  await openAppearance(page)
  await shot(page, '06-after-reload')
  await page.keyboard.press('Escape')
  // EN 404（字体观察 bonus）
  await gotoWait(page, '/v2/bogus-en', '.v2-shell')
  await page.waitForTimeout(800)
  await fontDump(page, '404-en')
  await shot(page, '04b-404-en')
  // 切回 zh（即时性反向）
  await page.evaluate(() => { window.__noReloadMarker = 'alive' })
  await gotoWait(page, '/v2/routes/topology', '.v2-shell')
  await page.evaluate(() => { window.__noReloadMarker = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(300)
  const markerSurvives2 = await page.evaluate(() => window.__noReloadMarker === 'alive')
  const labelBackZh = await readAppearanceLabel(page)
  const langBack = await page.evaluate(() => ({ lang: document.documentElement.lang, navText: document.querySelector('.v2-nav-item')?.innerText.trim() }))
  log(`[D-11-back-zh] markerSurvives=${markerSurvives2} appearanceLabel="${labelBackZh}" lang=${langBack.lang} nav="${langBack.navText}"`)
  await shot(page, '16-lang-zh-back')

  // ============ PHASE 4: UI 切深色（D-03 核心验证） ============
  await openAppearance(page)
  await clickSwatch(page, /^深色|Dark$/)
  // UI 切换 = setItem + reload → 等 shell 回来
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1200)
  st = await htmlState(page)
  fs.writeFileSync(`${OUT}/01-dark-html-class.json`, JSON.stringify(st, null, 2))
  log(`[D-03-shell] after dark switch: class="${st.className}" hasDark=${st.hasDark} dataTheme=${st.dataTheme} --el-bg-color=${st.elBgColor} --app-bg-page=${st.appBgPage} stored=${await page.evaluate(() => localStorage.getItem('fc-theme-provider'))}`)
  await shot(page, '01-dark-html-class')
  // 对比度采样（深色）
  cd = await page.evaluate(() => {
    const g = (s, p) => { const el = document.querySelector(s); return el ? getComputedStyle(el)[p] : null }
    return { navColor: g('.v2-nav-item', 'color'), topBg: g('.v2-top', 'backgroundColor'), shellBg: g('.v2-shell', 'backgroundColor'), cardBg: g('.fc-section', 'backgroundColor') }
  })
  log(`[contrast-dark] nav=${cd.navColor} topBg=${cd.topBg} contrast=${contrast(cd.navColor, cd.topBg)} shellBg=${cd.shellBg}`)
  await shot(page, '11-topology-dark')
  // EP 组件抽查（深色）：plugins 页 el-table + 弹层 popper
  await gotoWait(page, '/v2/plugins', '.v2-shell')
  await page.waitForTimeout(1200)
  const epProbe = await page.evaluate(() => {
    const g = el => el ? getComputedStyle(el).backgroundColor : null
    const th = document.querySelector('.el-table th')
    const td = document.querySelector('.el-table td')
    const wrapper = document.querySelector('.el-input__wrapper, .el-select__wrapper')
    const sw = document.querySelector('.el-switch__core')
    return { elTableTh: g(th), elTableTd: g(td), inputWrapper: g(wrapper), switchCore: g(sw), elVarBg: getComputedStyle(document.documentElement).getPropertyValue('--el-bg-color').trim() }
  })
  log(`[D-03-EP] plugins-dark el-table th=${epProbe.elTableTh} td=${epProbe.elTableTd} input=${epProbe.inputWrapper} switch=${epProbe.switchCore} --el-bg-color=${epProbe.elVarBg}`)
  await shot(page, '12-plugins-dark')
  await shot(page, '02-dark-ep-comp')
  // 弹层 popper（EP 组件）深色抽查
  await openAppearance(page)
  await page.waitForTimeout(500)
  const popperBg = await page.evaluate(() => {
    const p = document.querySelector('.el-popover.el-popper, .el-popper')
    return p ? getComputedStyle(p).backgroundColor : null
  })
  log(`[D-03-EP-popper] appearance popover bg=${popperBg}`)
  await shot(page, '02b-dark-popover-comp')
  await page.keyboard.press('Escape')
  // monitor 深色（条带对比观察）
  await gotoWait(page, '/v2/monitor', '.v2-shell')
  await page.waitForTimeout(1800)
  const strip = await page.evaluate(() => {
    const g = el => el ? getComputedStyle(el).backgroundColor : null
    const card = document.querySelector('.fc-section')
    const bands = Array.from(document.querySelectorAll('.v2-page > * > *, .fc-section > *')).slice(0, 6).map(el => el.className.toString().slice(0, 40) + ' => ' + g(el))
    return { cardBg: g(card), bands }
  })
  log(`[monitor-dark] card=${strip.cardBg} bands=${JSON.stringify(strip.bands)}`)
  await shot(page, '13-monitor-dark')
  // 持久化：reload 后仍 dark + html.dark
  explicitReloads++
  await page.reload({ waitUntil: 'load' })
  await page.locator('.v2-shell').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1000)
  st = await htmlState(page)
  fs.writeFileSync(`${OUT}/14-theme-persist.json`, JSON.stringify({ ...st, stored: null }, null, 2))
  const storedTheme = await page.evaluate(() => localStorage.getItem('fc-theme-provider'))
  log(`[14-persist] after reload: hasDark=${st.hasDark} dataTheme=${st.dataTheme} stored=${storedTheme}`)
  await shot(page, '14-theme-persist')
  // 404 深色（D-03 第三处）
  await gotoWait(page, '/v2/bogus-dark', '.v2-shell')
  await page.waitForTimeout(800)
  st = await htmlState(page)
  fs.writeFileSync(`${OUT}/html-state-404-dark.json`, JSON.stringify(st, null, 2))
  log(`[404-dark] hasDark=${st.hasDark} dataTheme=${st.dataTheme}`)
  await shot(page, '20-404-dark')

  // ============ PHASE 5: D-12 登录页深色 + 双主题 ============
  await gotoWait(page, '/v2/routes/topology', '.v2-shell')
  await page.locator('[data-testid="v2-logout"]').click()
  await page.waitForURL(/\/login/, { timeout: 15000 }).catch(() => null)
  await page.waitForTimeout(1200)
  log(`[logout] url=${page.url()}`)
  // 登录页深色：整体截图 + auth-page bg + login-card bg + 角落切换器在场
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 15000 })
  st = await htmlState(page)
  const loginDark = await page.evaluate(() => {
    const g = (s, p) => { const el = document.querySelector(s); return el ? getComputedStyle(el)[p] : null }
    return {
      authPageBg: g('.auth-page', 'backgroundColor'),
      authPageBgImage: (g('.auth-page', 'backgroundImage') || '').slice(0, 120),
      cardBg: g('.login-card', 'backgroundColor'),
      hasCornerSwitcher: !!document.querySelector('.auth-corner [data-testid="v2-theme-switch"], .auth-corner .fc-theme-switcher'),
      cornerText: document.querySelector('.auth-corner button')?.innerText?.trim() || null,
    }
  })
  fs.writeFileSync(`${OUT}/html-state-login-dark.json`, JSON.stringify({ html: st, loginDark }, null, 2))
  log(`[D-12] login-dark: authPageBg=${loginDark.authPageBg} cardBg=${loginDark.cardBg} cornerSwitcher=${loginDark.hasCornerSwitcher} cornerText="${loginDark.cornerText}" html.dark=${st.hasDark} lum(authPage)=${lum(loginDark.authPageBg)} lum(card)=${lum(loginDark.cardBg)}`)
  await shot(page, '07-login-dark-full')
  fs.copyFileSync(`${OUT}/07-login-dark-full.png`, `${OUT}/18-login-dark.png`)
  log('[shot] 18-login-dark.png (cp of 07)')
  // 用登录页角落切换器切回浅色（验证登录页有主题入口）
  await page.locator('.auth-corner [data-testid="v2-theme-switch"] button, .auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await clickSwatch(page, /^浅色|Light$/)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1200)
  const loginLight = await page.evaluate(() => {
    const g = (s, p) => { const el = document.querySelector(s); return el ? getComputedStyle(el)[p] : null }
    return { authPageBg: g('.auth-page', 'backgroundColor'), cardBg: g('.login-card', 'backgroundColor'), dataTheme: document.documentElement.getAttribute('data-theme'), hasDark: document.documentElement.classList.contains('dark') }
  })
  log(`[login-light-via-corner] authPageBg=${loginLight.authPageBg} cardBg=${loginLight.cardBg} dataTheme=${loginLight.dataTheme} html.dark=${loginLight.hasDark}`)
  await shot(page, '17-login-light')

  // ============ PHASE 6: 登录#2 → 窄窗 1280×800 三页 ============
  await login(page)
  log(`[login#2] url=${page.url()} totalLogins=${logins}`)
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.waitForTimeout(1200)
  await shot(page, '22-narrow-topology')
  await gotoWait(page, '/v2/plugins', '.v2-shell')
  await page.waitForTimeout(1000)
  await shot(page, '23-narrow-plugins')
  await gotoWait(page, '/v2/monitor', '.v2-shell')
  await page.waitForTimeout(1500)
  await shot(page, '24-narrow-monitor')

  // ============ 汇总 ============
  fs.writeFileSync(`${OUT}/summary.json`, JSON.stringify({
    head: '54c93e0',
    logins, kicks, loadEvents, explicitReloads,
    consoleErrors, httpErrors,
    fontLines,
  }, null, 2))
  fs.writeFileSync(`${OUT}/steps.log`, S.join('\n'))
  console.log('\n=== SUMMARY ===')
  console.log(`logins=${logins} kicks=${kicks} loadEvents=${loadEvents} explicitReloads=${explicitReloads}`)
  console.log(`consoleErrors=${consoleErrors.length} httpErrors(4xx/5xx)=${httpErrors.length}`)
  consoleErrors.slice(0, 10).forEach(e => console.log('CE: ' + e))
  httpErrors.slice(0, 15).forEach(e => console.log('HE: ' + e))
  await browser.close()
}

main().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${OUT}/steps.log`, S.join('\n') + '\nFATAL ' + String(e)); process.exit(1) })
