// 补拍：发布确认框（V3）——等待 800ms 让 el-overlay 动画完成后再截图
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import fs from 'node:fs'
const OUT = '/tmp/gw4j-regress2/BL-C/evidence'
const BASE = 'http://localhost:9302'
const browser = await chromium.launch({ headless: true })
const page = await (await browser.newContext({ viewport: { width: 1600, height: 1000 } })).newPage()
page.setDefaultTimeout(15000)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
const inputs = page.locator('.el-input__inner')
await inputs.nth(0).fill('admin')
await page.locator('input[type="password"]').fill('admin123')
await page.locator('.submit-btn').click()
await page.waitForURL('**/v2/routes/topology', { timeout: 20000 })
await page.waitForSelector('[data-testid="topo-node-gateway"]', { timeout: 30000 })
await sleep(1500)
const call = async (m, u, d) => page.evaluate(async ({ m, u, d }) => {
  const tok = localStorage.getItem('gw4j_token')
  const r = await fetch(u, { method: m, headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: d ? JSON.stringify(d) : undefined })
  return { status: r.status, body: await r.json().catch(() => null) }
}, { m, u, d })
// 建一条一次性 RULE 路由
const created = await call('POST', '/v1/routes', { route_type: 'DISPATCH', path: '/e2e/blc2-desc/**', upstream_url: 'http://127.0.0.1:19099' })
const list = await call('GET', '/v1/routes')
const all = Array.isArray(list.body) ? list.body : (list.body?.data || [])
const r = all.find((x) => x.path === '/e2e/blc2-desc/**')
console.log('created resp', JSON.stringify(created.body).slice(0, 200))
console.log('found', r?.id, r?.status, 'total routes:', all.length)
// 选中 → 概览 → 发布确认框
await page.locator(`[data-testid="topo-node-dispatch-${r.id}"]`).first().click()
await sleep(1500)
for (let i = 0; i < 3; i++) {
  const vis = await page.evaluate(() => { const a = document.querySelector('[data-testid="rt-overview-actions"]'); return !!a && a.offsetParent !== null }).catch(() => false)
  if (vis) break
  await page.locator('[data-testid="rt-tab-overview"]').click(); await sleep(900)
}
await page.locator('[data-testid="rt-act-quickPublish"]').click()
await page.waitForSelector('.fc-confirm-dialog', { state: 'visible', timeout: 8000 })
await sleep(800)
const dlgInfo = await page.evaluate(() => {
  const d = document.querySelector('.fc-confirm-dialog')
  return {
    text: d?.textContent?.trim()?.slice(0, 200) ?? null,
    inputCount: d?.querySelectorAll('input, textarea').length ?? null,
    buttons: Array.from(d?.querySelectorAll('button') ?? []).map((b) => b.textContent.trim())
  }
})
console.log('dialog:', JSON.stringify(dlgInfo))
await page.screenshot({ path: `${OUT}/03-publish-desc.png` })
fs.writeFileSync(`${OUT}/03-publish-desc-dialog.json`, JSON.stringify(dlgInfo, null, 2))
await page.locator('.fc-confirm-dialog .el-button').last().click()
await sleep(2500)
// 收尾：下线 + 删除
await call('POST', `/v1/routes/${r.id}/offline`); await sleep(1200)
await call('DELETE', `/v1/routes/${r.id}`); await sleep(1200)
const after = await call('GET', '/v1/routes')
const afterList = Array.isArray(after.body) ? after.body : (after.body?.data || [])
console.log('cleanup remain', afterList.filter((x) => (x.path || '').includes('blc2-desc')).length)
await browser.close()
