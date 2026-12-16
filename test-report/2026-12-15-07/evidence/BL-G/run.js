/* BL-G R3：N1 深色按钮 hover 主验 + D-03/10/11/12 防回归四抽 + 10 步壳扫保（只读不改仓库） */
const { createRequire } = require('module')
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json')
const { chromium } = req('playwright')
const fs = require('fs')
const DIR = '/tmp/gw4j-regress3/BL-G'
const steps = []
const consoleErrors = []
const httpErrors = []
const loginEvents = []

function log(step, status, detail) {
  const line = { step, status, detail }
  steps.push(line)
  console.log(`[${status}] ${step} :: ${typeof detail === 'string' ? detail : JSON.stringify(detail)}`)
  fs.appendFileSync(`${DIR}/steps.log`, `[${status}] ${step} :: ${typeof detail === 'string' ? detail : JSON.stringify(detail)}\n`)
}
async function dump(name, obj) { fs.writeFileSync(`${DIR}/${name}.json`, JSON.stringify(obj, null, 2)) }

/* 计算样式取证：hover/focus/rest 三态 + 深色 CSS 变量 */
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
        buttonHoverBorder: rootCs.getPropertyValue('--el-button-hover-border-color').trim(),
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
async function htmlState(page, name) {
  const st = await page.evaluate(() => ({
    className: document.documentElement.className,
    hasDark: document.documentElement.classList.contains('dark'),
    dataTheme: document.documentElement.getAttribute('data-theme'),
    lang: document.documentElement.getAttribute('lang'),
    bodyFont: getComputedStyle(document.body).fontFamily,
    bodyIsTimes: /times/i.test(getComputedStyle(document.body).fontFamily),
  }))
  dump(name, st)
  log(`html-state:${name}`, st.hasDark ? 'dark' : 'light', `className="${st.className}" fontTimes=${st.bodyIsTimes}`)
  return st
}

async function switchDark(page, swatchScopeSel) {
  await page.locator(`${swatchScopeSel || '[data-testid="v2-theme-switch"]'} button`).first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.waitForTimeout(2500) // 主题切换可能触发 reload
}

async function main() {
  const browser = await chromium.launch({ headless: true })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'zh-CN' })
  const page = await ctx.newPage()
  page.on('console', m => { if (m.type() === 'error') consoleErrors.push({ page: page.url().slice(-60), text: m.text().slice(0, 200) }) })
  page.on('response', r => { if (r.status() >= 400) httpErrors.push({ url: r.url().slice(-90), status: r.status() }) })
  page.on('load', () => loginEvents.push({ t: Date.now(), url: page.url().slice(-50) }))

  /* ── P0 登录页浅色基线 + 切深色 + 角落钮 N1 ── */
  await page.goto('http://localhost:9302/login', { waitUntil: 'load' })
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  await page.screenshot({ path: `${DIR}/00-login-light-baseline.png` })
  await htmlState(page, 'html-state-login-light')
  log('step1:登录页浅色基线', 'OK', '00 截图 + html-state')

  await page.locator('.auth-corner button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 })
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^深色|Dark$/ }) }).first().click()
  await page.waitForTimeout(2500)
  await page.locator('button:has-text("登录")').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const loginDark = await page.evaluate(() => {
    const g = (s) => { const el = document.querySelector(s); return el ? getComputedStyle(el).backgroundColor : null }
    const corner = document.querySelector('.auth-corner button')
    return {
      hasDark: document.documentElement.classList.contains('dark'),
      className: document.documentElement.className,
      authPageBg: g('.auth-page'), loginCardBg: g('.login-card'),
      cornerBg: corner ? getComputedStyle(corner).backgroundColor : null,
    }
  })
  dump('d12-login-dark-colors', loginDark)
  await page.screenshot({ path: `${DIR}/07-login-dark-full.png` })
  const lum = (rgb) => { const m = rgb.match(/\d+/g); if (!m) return null; const [r, gg, b] = m.slice(0, 3).map(Number).map(v => { const s = v / 255; return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4) }); return 0.2126 * r + 0.7152 * gg + 0.0722 * b }
  log('step2:登录页深色(D-12)', loginDark.hasDark && loginDark.authPageBg && loginDark.loginCardBg ? 'OK' : 'FAIL', `pageLum=${lum(loginDark.authPageBg)?.toFixed(3)} cardLum=${lum(loginDark.loginCardBg)?.toFixed(3)}`)

  await htmlState(page, 'html-state-login-dark')
  await hoverProbe(page, page.locator('.auth-corner button').first(), '.auth-corner button', 'n1-login-corner-hover')
  await focusProbe(page, page.locator('.auth-corner button').first(), '.auth-corner button', 'n1-login-corner-focus')

  /* ── P1 登录（深色持续）→ 壳层 ── */
  await page.locator('input').first().fill('admin')
  await page.locator('input[type="password"]').first().fill('admin123')
  await Promise.all([
    page.waitForURL(/\/v2\/routes\/topology$/, { timeout: 30000 }).catch(() => null),
    page.getByRole('button', { name: '登录', exact: true }).click(),
  ])
  await page.waitForTimeout(1500)
  loginEvents.push({ t: 'LOGIN', url: page.url().slice(-50) })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await htmlState(page, 'html-state-shell-dark')
  log('step3:登录成功(深色)', 'OK', page.url())

  /* N1 三处 R2 复测（导出 / 顶栏外观）+ 其它实例（导入） */
  await hoverProbe(page, page.locator('[data-testid="rt-export-json"]').first(), '[data-testid="rt-export-json"]', 'n1-topology-export-hover')
  await focusProbe(page, page.locator('[data-testid="rt-export-json"]').first(), '[data-testid="rt-export-json"]', 'n1-topology-export-focus')
  await hoverProbe(page, page.locator('[data-testid="v2-theme-switch"] button').first(), '[data-testid="v2-theme-switch"] button', 'n1-topbar-trigger-hover')
  await focusProbe(page, page.locator('[data-testid="v2-theme-switch"] button').first(), '[data-testid="v2-theme-switch"] button', 'n1-topbar-trigger-focus')
  await hoverProbe(page, page.locator('[data-testid="rt-import-json"]').first(), '[data-testid="rt-import-json"]', 'n1-topology-import-hover')
  await page.screenshot({ path: `${DIR}/11-topology-dark.png` })
  log('step4:拓扑深色+N1三处', 'OK', 'export/import/topbar hover+focus')

  /* ── P2 插件页深色 ── */
  await page.goto('http://localhost:9302/v2/plugins', { waitUntil: 'load' })
  await page.locator('[data-testid="plg-open-shared"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/12-plugins-dark.png` })
  await hoverProbe(page, page.locator('[data-testid="plg-open-shared"]').first(), '[data-testid="plg-open-shared"]', 'n1-plugins-shared-hover')
  await focusProbe(page, page.locator('[data-testid="plg-open-shared"]').first(), '[data-testid="plg-open-shared"]', 'n1-plugins-shared-focus')
  log('step5:插件深色+N1', 'OK', 'plg-open-shared hover+focus')

  /* ── P2b 插件编辑器深色（ped-cancel） ── */
  await page.goto('http://localhost:9302/v2/plugins/editor/new', { waitUntil: 'load' })
  await page.locator('[data-testid="ped-cancel"]').waitFor({ state: 'visible', timeout: 20000 }).catch(() => null)
  await page.waitForTimeout(1000)
  const pedOk = await page.locator('[data-testid="ped-cancel"]').isVisible().catch(() => false)
  if (pedOk) {
    await page.screenshot({ path: `${DIR}/12b-editor-dark.png` })
    await hoverProbe(page, page.locator('[data-testid="ped-cancel"]').first(), '[data-testid="ped-cancel"]', 'n1-editor-cancel-hover')
    await focusProbe(page, page.locator('[data-testid="ped-cancel"]').first(), '[data-testid="ped-cancel"]', 'n1-editor-cancel-focus')
    log('step5b:插件编辑器深色+N1', 'OK', 'ped-cancel hover+focus')
  } else { log('step5b:插件编辑器深色+N1', 'SKIP', 'ped-cancel 未渲染（可能编辑器路由/权限变化）') }

  /* ── P3 监控深色（无按钮，仅截保） ── */
  await page.goto('http://localhost:9302/v2/monitor', { waitUntil: 'load' })
  await page.waitForTimeout(1500)
  await page.screenshot({ path: `${DIR}/13-monitor-dark.png` })
  const monBtns = await page.evaluate(() => document.querySelectorAll('button.el-button, button[class*="fc-btn"]').length)
  log('step6:监控深色', 'OK', `按钮(default候选)数=${monBtns}（页面无 el-button 实例则记事实）`)

  /* ── P4 404 深色 ── */
  await page.goto('http://localhost:9302/v2/__no_such__', { waitUntil: 'load' })
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/20-404-dark.png` })
  await htmlState(page, 'html-state-404-dark')
  const nfBtns = await page.evaluate(() => Array.from(document.querySelectorAll('button')).map(b => ({ cls: (b.className || '').slice(0, 60), txt: b.textContent.trim().slice(0, 12) })))
  log('step7:404深色', 'OK', `按钮清单=${JSON.stringify(nfBtns)}`)

  /* ── P5 主题持久 reload ── */
  await page.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const persist = await page.evaluate(() => ({
    hasDark: document.documentElement.classList.contains('dark'),
    dataTheme: document.documentElement.getAttribute('data-theme'),
    stored: localStorage.getItem('gw4j_theme') || localStorage.getItem('gw4j-theme') || JSON.stringify(Object.fromEntries(Object.entries(localStorage).filter(([k]) => /theme/i.test(k)))),
  }))
  dump('theme-persist-dark', persist)
  await page.screenshot({ path: `${DIR}/14-theme-persist-dark.png` })
  log('step8:主题持久reload(深)', persist.hasDark ? 'OK' : 'FAIL', persist)

  /* ── P6 语言 EN 即时（D-11）+ 持久化 ── */
  await page.evaluate(() => { window.__blG3 = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(900)
  const enNow = await page.evaluate(() => ({
    markerAlive: window.__blG3 === 'alive',
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
    navText: (document.querySelector('[data-testid^="v2-nav-"]') || {}).textContent?.trim(),
    storedLang: localStorage.getItem('gw4j_lang'),
  }))
  dump('d11-locale-en-reactive', enNow)
  await page.screenshot({ path: `${DIR}/15-lang-en-dark.png` })
  log('step9:语言EN即时(D-11)', enNow.triggerText === 'Appearance' && enNow.markerAlive ? 'OK' : 'CHECK', enNow)

  await page.reload({ waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(800)
  const enPersist = await page.evaluate(() => ({
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
    storedLang: localStorage.getItem('gw4j_lang'),
  }))
  dump('locale-en-persist', enPersist)
  log('step10:语言EN持久reload', enPersist.triggerText === 'Appearance' ? 'OK' : 'FAIL', enPersist)

  /* ── P7 回 zh 即时 ── */
  await page.evaluate(() => { window.__blG3b = 'alive' })
  await page.locator('[data-testid="v2-lang-switch"]').click()
  await page.waitForTimeout(900)
  const zhNow = await page.evaluate(() => ({
    markerAlive: window.__blG3b === 'alive',
    triggerText: (document.querySelector('[data-testid="v2-theme-switch"] button') || {}).textContent?.trim(),
    lang: document.documentElement.getAttribute('lang'),
  }))
  dump('locale-zh-back-reactive', zhNow)
  await page.screenshot({ path: `${DIR}/16-lang-zh-back-dark.png` })
  log('step11:语言回zh即时', zhNow.triggerText === '外观' && zhNow.markerAlive ? 'OK' : 'CHECK', zhNow)

  /* ── P8 UI 切浅色 → 浅色三页 + 404 浅 ── */
  await page.locator('[data-testid="v2-theme-switch"] button').first().click()
  await page.locator('.fc-theme-switcher--popover').first().waitFor({ state: 'visible', timeout: 10000 }).catch(() => null)
  await page.locator('.fc-ts-swatch').filter({ has: page.locator('.fc-ts-swatch__label', { hasText: /^浅色|Light$/ }) }).first().click()
  await page.waitForTimeout(2500)
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  const lightShell = await page.evaluate(() => ({ hasDark: document.documentElement.classList.contains('dark'), dataTheme: document.documentElement.getAttribute('data-theme') }))
  await page.screenshot({ path: `${DIR}/08-topology-light.png` })
  await htmlState(page, 'html-state-shell-light')
  log('step12:切浅色', !lightShell.hasDark ? 'OK' : 'FAIL', lightShell)

  for (const [path, testid, shot] of [['/v2/plugins', 'plg-open-shared', '09-plugins-light.png'], ['/v2/monitor', null, '10-monitor-light.png']]) {
    await page.goto(`http://localhost:9302${path}`, { waitUntil: 'load' })
    await page.waitForTimeout(1500)
    if (testid) await page.locator(`[data-testid="${testid}"]`).waitFor({ state: 'visible', timeout: 15000 }).catch(() => null)
    await page.screenshot({ path: `${DIR}/${shot}` })
    log(`step13:${path}浅色`, 'OK', shot)
  }
  await page.goto('http://localhost:9302/v2/__no_such__', { waitUntil: 'load' })
  await page.waitForTimeout(1200)
  await page.screenshot({ path: `${DIR}/19-404-light.png` })
  await htmlState(page, 'html-state-404-light')
  log('step14:404浅色', 'OK', '19 + html-state(应无dark)')

  /* ── P9 ⌘K 探测（浅色） ── */
  await page.goto('http://localhost:9302/v2/routes/topology', { waitUntil: 'load' })
  await page.locator('[data-testid="rt-export-json"]').waitFor({ state: 'visible', timeout: 20000 })
  await page.waitForTimeout(600)
  await page.keyboard.press('Meta+k')
  await page.waitForTimeout(900)
  const cmdkMeta = await page.evaluate(() => ({
    dialogs: document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"]').length,
    popperVisible: Array.from(document.querySelectorAll('.el-popper')).filter(p => getComputedStyle(p).display !== 'none' && p.offsetParent !== null).length,
    bodyHasCmdk: !!document.querySelector('[class*="command"], [class*="cmdk"], [class*="palette"]'),
  }))
  await page.screenshot({ path: `${DIR}/21-cmdk-meta.png` })
  await page.keyboard.press('Control+k')
  await page.waitForTimeout(900)
  const cmdkCtrl = await page.evaluate(() => ({
    dialogs: document.querySelectorAll('.el-dialog, .el-drawer, [role="dialog"]').length,
    popperVisible: Array.from(document.querySelectorAll('.el-popper')).filter(p => getComputedStyle(p).display !== 'none' && p.offsetParent !== null).length,
  }))
  await page.screenshot({ path: `${DIR}/21b-cmdk-ctrl.png` })
  log('step15:⌘K探测', 'INFO', `meta=${JSON.stringify(cmdkMeta)} ctrl=${JSON.stringify(cmdkCtrl)}`)

  /* ── P10 窄窗 1280×800 代表（拓扑浅色） ── */
  await page.setViewportSize({ width: 1280, height: 800 })
  await page.waitForTimeout(900)
  await page.screenshot({ path: `${DIR}/22-narrow-1280-topology.png` })
  const narrowClip = await page.evaluate(() => {
    const nodes = Array.from(document.querySelectorAll('[data-testid="rt-canvas"] *')).filter(e => /服务|Service|svc/i.test(e.textContent || '') && e.children.length === 0)
    const r = nodes[0]?.getBoundingClientRect()
    return r ? { right: Math.round(r.right), visible: r.right <= innerWidth && r.left >= 0 } : { noNode: true }
  })
  log('step16:窄窗1280拓扑', 'OK', `代表截图 22；服务节点=${JSON.stringify(narrowClip)}`)

  /* ── 汇总 ── */
  dump('summary', {
    head: '46828e1', when: new Date().toISOString(),
    steps, consoleErrors, httpErrors, loadEvents: loginEvents.length,
    consoleErrorCount: consoleErrors.length, httpErrorCount: httpErrors.length,
  })
  console.log('===SUMMARY=== steps=' + steps.length + ' consoleErr=' + consoleErrors.length + ' httpErr=' + httpErrors.length + ' loads=' + loginEvents.length)
  await browser.close()
}
main().catch(e => { console.error('FATAL', e); fs.writeFileSync(`${DIR}/FATAL.txt`, String(e && e.stack || e)); process.exit(1) })
