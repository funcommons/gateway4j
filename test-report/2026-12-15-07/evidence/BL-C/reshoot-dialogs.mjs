// 补拍 06a/06b：新建服务/路径弹窗一等字段（开→填→拍→取消，不留数据）
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import path from 'node:path'
const OUT = '/tmp/gw4j-regress3/BL-C/evidence'
const BASE = 'http://localhost:9302'
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const browser = await chromium.launch({ headless: true })
const page = await (await browser.newContext({ viewport: { width: 1600, height: 1000 } })).newPage()
page.setDefaultTimeout(15000)

async function login() {
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  await page.locator('.el-input__inner').nth(0).fill('admin')
  await page.locator('input[type="password"]').fill('admin123')
  await page.locator('.submit-btn').click()
  await page.waitForURL('**/v2/routes/topology', { timeout: 20000 })
  await page.waitForSelector('[data-testid="topo-node-gateway"]', { timeout: 30000 })
  await sleep(1500)
}
await login()
console.log('[reshoot] logged in')

// 服务节点弹窗
await page.locator('[data-testid="rt-create-service"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]:visible', { timeout: 8000 })
await sleep(900)
await page.locator('[data-testid="rcd-name"]').fill('e2e_blc3_backend')
await page.locator('[data-testid="rcd-upstream"]').fill('http://127.0.0.1:19099')
await sleep(400)
await page.screenshot({ path: path.join(OUT, '06a-service-dialog.png') })
console.log('[reshoot] 06a taken, dialog visible =', await page.locator('[data-testid="rcd-dialog"]:visible').count())
await page.locator('[data-testid="rcd-cancel"]').click()
await sleep(800)

// 路径分发弹窗
await page.locator('[data-testid="rt-create-rule"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]:visible', { timeout: 8000 })
await sleep(900)
await page.locator('[data-testid="rcd-path"]').fill('/e2e/blc3/**')
await sleep(400)
await page.screenshot({ path: path.join(OUT, '06b-rule-dialog.png') })
console.log('[reshoot] 06b taken')
await page.locator('[data-testid="rcd-cancel"]').click()
await sleep(800)
const leftover = await page.evaluate(async () => {
  const tok = localStorage.getItem('gw4j_token')
  const r = await fetch('/v1/routes', { headers: { Authorization: `Bearer ${tok}` } })
  const body = await r.json()
  const list = Array.isArray(body) ? body : (body.data || [])
  return list.filter((x) => (x.route_name || '').includes('blc3')).length
})
console.log('[reshoot] leftover blc3 routes =', leftover, '(0=无残留，弹窗未提交)')
await browser.close()
