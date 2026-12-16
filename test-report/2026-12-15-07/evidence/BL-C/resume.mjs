// BL-C R3 恢复脚本：主脚本在步 12 因测试脚本自身参数 bug 中断（副本 PUBLISHED 需先下线）。
// 续跑：步12 下线+删除（副本→dispatch→backend）+ 清理 + summary 落盘。产品数据现场与主脚本一致。
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import fs from 'node:fs'
import path from 'node:path'

const OUT = '/tmp/gw4j-regress3/BL-C/evidence'
const BASE = 'http://localhost:9302'
fs.mkdirSync(OUT, { recursive: true })

const summary = { steps: [], consoleErrors: [], httpAbnormal: [], notes: ['resume after main-script crash at step12 (test-asset bug: needOfflineFirst=false for PUBLISHED copy)'] }
const ckpt = (k, v) => { summary.steps.push({ k, ...v, at: new Date().toISOString() }); fs.writeFileSync(path.join(OUT, 'checkpoint.json'), JSON.stringify(summary.steps, null, 2)); console.log(`[${k}] ${v.ok ? 'OK' : 'FAIL'} ${v.detail || ''}`) }

const browser = await chromium.launch({ headless: true })
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } })
const page = await ctx.newPage()
page.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text().slice(0, 300)) })
page.on('response', (r) => {
  const u = r.url()
  if (u.includes('/v1/') && (r.status() >= 400 || r.status() < 200)) summary.httpAbnormal.push({ url: u.slice(0, 160), status: r.status() })
})
page.setDefaultTimeout(15000)
const shot = (name, opts = {}) => page.screenshot({ path: path.join(OUT, name), fullPage: false, ...opts })
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function apiGet(p, url) {
  const raw = await p.evaluate(async (u) => {
    const tok = localStorage.getItem('gw4j_token')
    const r = await fetch(u, { headers: { Authorization: `Bearer ${tok}` } })
    return { status: r.status, body: await r.json().catch(() => null) }
  }, url)
  const b = raw.body
  if (Array.isArray(b)) return { ...raw, code: 0, data: b }
  if (b && typeof b === 'object' && ('code' in b || 'data' in b)) return { ...raw, code: b.code ?? 0, message: b.message ?? '', data: b.data ?? b }
  return { ...raw, code: b == null ? -1 : 0, data: b }
}
const apiSend = async (m, u, d) => {
  const raw = await page.evaluate(async ({ m, u, d }) => {
    const tok = localStorage.getItem('gw4j_token')
    const r = await fetch(u, { method: m, headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: d == null ? undefined : JSON.stringify(d) })
    return { status: r.status, body: await r.json().catch(() => null) }
  }, { m, u, d: d ?? null })
  const b = raw.body
  if (b && typeof b === 'object' && ('code' in b || 'data' in b)) return { ...raw, code: b.code ?? 0, message: b.message ?? '', data: b.data ?? b }
  return { ...raw, code: b == null ? -1 : 0, data: b }
}
const listRoutes = async () => (await apiGet(page, '/v1/routes')).data || []

async function login() {
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  const inputs = page.locator('.el-input__inner')
  await inputs.nth(0).fill('admin')
  await page.locator('input[type="password"]').fill('admin123')
  await page.locator('.submit-btn').click()
  await page.waitForURL('**/v2/routes/topology', { timeout: 20000 })
  await page.waitForSelector('[data-testid="topo-node-gateway"]', { timeout: 30000 })
  await sleep(1500)
}
async function selectNode(key, expectStatus) {
  for (let i = 0; i < 4; i++) {
    await page.locator(`[data-testid="topo-node-${key}"]`).first().click({ force: i >= 2 })
    await sleep(1400)
    if (!expectStatus) return true
    const st = (await page.locator('[data-testid="rt-overview-status"]').textContent().catch(() => '')) || ''
    if (st.includes(expectStatus)) return true
    console.log(`[selectNode] retry ${i}: status='${st.trim()}' want '${expectStatus}'`)
  }
  return false
}
const ensureOverviewOpen = async () => {
  for (let i = 0; i < 3; i++) {
    const vis = await page.evaluate(() => {
      const a = document.querySelector('[data-testid="rt-overview-actions"]')
      return !!a && a.offsetParent !== null
    }).catch(() => false)
    if (vis) return true
    await page.locator('[data-testid="rt-tab-overview"]').click()
    await sleep(900)
  }
  return false
}
async function actConfirmDanger(key) {
  await page.locator(`[data-testid="rt-act-${key}"]`).click()
  await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
  await page.locator('.fc-confirm-dialog .el-button').last().click()
  await sleep(1800)
}
async function uiDelete(key, label, needOfflineFirst) {
  const selOk = await selectNode(key, needOfflineFirst ? '已发布' : label === 'backend' ? '草稿' : '已下线')
  if (!selOk) throw new Error(`could not select ${key} as ${label}`)
  await ensureOverviewOpen()
  if (needOfflineFirst) {
    await actConfirmDanger('offline')
    await selectNode(key, '已下线')
    await ensureOverviewOpen()
  }
  await page.locator('[data-testid="rt-act-delete"]').click()
  await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
  await page.locator('.fc-confirm-dialog .el-button').last().click()
  await sleep(1500)
  await sleep(7000) // 5s 撤销窗自然到期真删
  const still = await page.locator(`[data-testid="topo-node-${key}"]`).count()
  console.log(`[uiDelete] ${label} nodeCountAfter=${still}`)
  return still === 0
}

let loginTries = 0
while (true) {
  try { await login(); loginTries++; break } catch (e) {
    loginTries++
    if (loginTries >= 2) throw e
    console.log('login retry', e.message)
    await sleep(3000)
  }
}
ckpt('resume-login', { ok: true, detail: `tries=${loginTries}` })

const mine0 = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
console.log('[resume] live blc3 =', JSON.stringify(mine0.map((x) => `${x.route_name}:${x.status}:${x.id}`)))

const copy = mine0.find((x) => (x.route_name || '').includes('_copy'))
const dispatch = mine0.find((x) => (x.path || '') === '/e2e/blc3/**')
const backend = mine0.find((x) => x.route_name === 'e2e_blc3_backend')

// 步12：副本（PUBLISHED → 先下线）→ dispatch（PUBLISHED → 先下线）→ backend（DRAFT）
let d1 = false, d2 = false, d3 = false
if (copy) d1 = await uiDelete(`dispatch-${copy.id}`, 'copy', copy.status === 'PUBLISHED')
if (dispatch) d2 = await uiDelete(`dispatch-${dispatch.id}`, 'dispatch', dispatch.status === 'PUBLISHED')
if (backend) d3 = await uiDelete(`backend-${backend.id}`, 'backend', false)
await sleep(1500)
const remain = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
await shot('12-offline-delete.png')
ckpt('step12', { ok: d1 && d2 && d3 && remain.length === 0, detail: `copy=${d1} dispatch=${d2} backend=${d3} remain=${JSON.stringify(remain.map((x) => x.route_name))}` })

// 清理：dup.test + 任何 blc3 残留（offline→delete）
const cleanup = []
for (const r of mine0.filter((x) => x.id !== copy?.id && x.id !== dispatch?.id && x.id !== backend?.id)) {
  if (r.status === 'PUBLISHED') { await apiSend('POST', `/v1/routes/${r.id}/offline`); await sleep(800) }
  const d = await apiSend('DELETE', `/v1/routes/${r.id}`)
  cleanup.push({ name: r.route_name, delCode: d.code, msg: d.message })
  await sleep(700)
}
const after = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
ckpt('cleanup', { ok: after.length === 0, detail: `attempts=${JSON.stringify(cleanup)} remain=${after.length}` })

summary.loginTries = loginTries
fs.writeFileSync(path.join(OUT, 'summary.json'), JSON.stringify(summary, null, 2))
console.log('resume console errors:', summary.consoleErrors.length, JSON.stringify(summary.consoleErrors).slice(0, 300))
console.log('resume http abnormal:', JSON.stringify(summary.httpAbnormal))
await browser.close()
