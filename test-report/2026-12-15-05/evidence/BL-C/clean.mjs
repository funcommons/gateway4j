// 预清理：offline→delete 所有 e2e_blc2 / e2e-blc2-dup / /e2e/blc2 活路由
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
const BASE = 'http://localhost:9302'
const browser = await chromium.launch({ headless: true })
const page = await (await browser.newContext()).newPage()
await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
const inputs = page.locator('.el-input__inner')
await inputs.nth(0).fill('admin')
await page.locator('input[type="password"]').fill('admin123')
await page.locator('.submit-btn').click()
await page.waitForURL('**/v2/routes/topology', { timeout: 20000 })
await page.waitForSelector('[data-testid="topo-node-gateway"]', { timeout: 30000 })
const call = async (m, u, d) => page.evaluate(async ({ m, u, d }) => {
  const tok = localStorage.getItem('gw4j_token')
  const r = await fetch(u, { method: m, headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: d ? JSON.stringify(d) : undefined })
  return { status: r.status, body: await r.json().catch(() => null) }
}, { m, u, d })
const list = await call('GET', '/v1/routes')
const all = Array.isArray(list.body) ? list.body : (list.body?.data || [])
const mine = all.filter((x) => (x.route_name || '').includes('e2e_blc2') || (x.route_name || '').includes('e2e-blc2-dup') || (x.path || '').includes('/e2e/blc2'))
console.log('found', mine.length, JSON.stringify(mine.map((x) => ({ n: x.route_name, s: x.status, id: x.id }))))
for (const r of mine) {
  if (r.status === 'PUBLISHED' || r.status === 'CHANGE_PENDING') { console.log('offline', r.route_name, (await call('POST', `/v1/routes/${r.id}/offline`)).body?.code ?? 0); await new Promise((res) => setTimeout(res, 800)) }
  console.log('delete', r.route_name, JSON.stringify((await call('DELETE', `/v1/routes/${r.id}`)).body ?? {}).slice(0, 120))
  await new Promise((res) => setTimeout(res, 800))
}
const after = await call('GET', '/v1/routes')
const afterList = Array.isArray(after.body) ? after.body : (after.body?.data || [])
console.log('remain', afterList.filter((x) => (x.route_name || '').includes('blc2')).length)
await browser.close()
