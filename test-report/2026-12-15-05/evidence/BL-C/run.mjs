// BL-C R2 路由配置与发布回归 — 独立截图脚本（只测只记，不改产品代码）
// HEAD 54c93e0；栈：9302 vite / 9301 admin / 9300 gateway
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import fs from 'node:fs'
import path from 'node:path'

const OUT = '/tmp/gw4j-regress2/BL-C/evidence'
const BASE = 'http://localhost:9302'
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log'
fs.mkdirSync(OUT, { recursive: true })

const summary = { steps: [], consoleErrors: [], httpAbnormal: [], notes: [] }
const ckpt = (k, v) => { summary.steps.push({ k, ...v, at: new Date().toISOString() }); fs.writeFileSync(path.join(OUT, 'checkpoint.json'), JSON.stringify(summary.steps, null, 2)); console.log(`[${k}] ${v.ok ? 'OK' : 'FAIL'} ${v.detail || ''}`) }
const note = (m) => { summary.notes.push(m); console.log('[note]', m) }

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

// 页内 fetch（带 Authorization）— 兼容裸 DTO 与 {code,data} 信封
async function apiGet(p, url) {
  const raw = await p.evaluate(async (u) => {
    const tok = localStorage.getItem('gw4j_token')
    const r = await fetch(u, { headers: { Authorization: `Bearer ${tok}` } })
    const body = await r.json().catch(() => null)
    return { status: r.status, body }
  }, url)
  return normalize(raw)
}
async function apiSend(p, method, url, payload) {
  const raw = await p.evaluate(async ({ m, u, d }) => {
    const tok = localStorage.getItem('gw4j_token')
    const r = await fetch(u, { method: m, headers: { Authorization: `Bearer ${tok}`, 'Content-Type': 'application/json' }, body: d == null ? undefined : JSON.stringify(d) })
    const body = await r.json().catch(() => null)
    return { status: r.status, body }
  }, { m: method, u: url, d: payload })
  return normalize(raw)
}
function normalize(raw) {
  const b = raw.body
  if (Array.isArray(b)) return { ...raw, code: 0, message: '', data: b }
  if (b && typeof b === 'object' && ('code' in b || 'data' in b)) return { ...raw, code: b.code ?? 0, message: b.message ?? '', data: b.data ?? b }
  return { ...raw, code: b == null ? -1 : 0, message: '', data: b }
}
const getConds = async (id) => {
  try {
    const t = await apiGet(page, `/v1/routes/${id}/decision-tree`)
    const kids = t.data?.children || t.data?.branches || []
    if (kids.length) return kids
  } catch { /* DRAFT 404 → topology 兜底 */ }
  const topo = await apiGet(page, '/v1/monitor/topology')
  return (topo.data?.edges || []).filter((e) => String(e.source_id) === String(id)).map((e) => ({
    condition_id: e.id ?? e.condition_id, condition_type: e.condition_type, operator: e.operator,
    condition_key: e.condition_key, condition_value: e.condition_value, target_route_id: e.target_id, priority: e.priority, _src: 'topology'
  }))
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

async function openCreate(kind) {
  if (kind === 'DOMAIN') await page.locator('[data-testid="rt-create"]').click()
  else if (kind === 'RULE') await page.locator('[data-testid="rt-create-rule"]').click()
  else await page.locator('[data-testid="rt-create-service"]').click()
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 8000 })
}
async function closeCreate() {
  const btn = page.locator('[data-testid="rcd-cancel"]')
  if (await btn.count()) await btn.click()
  await sleep(600)
}
async function selectNode(key, expectStatus) {
  for (let i = 0; i < 4; i++) {
    const el = page.locator(`[data-testid="topo-node-${key}"]`).first()
    await el.click({ force: i >= 2 })
    await sleep(1400)
    if (!expectStatus) return true
    const st = (await page.locator('[data-testid="rt-overview-status"]').textContent().catch(() => '')) || ''
    if (st.includes(expectStatus)) return true
    const nm = (await page.locator('[data-testid="rt-overview-name"]').textContent().catch(() => '')) || ''
    console.log(`[selectNode] retry ${i}: overview '${nm.trim()}' status='${st.trim()}' want '${expectStatus}'`)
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
async function actWithConfirm(key, shotName) {
  await page.locator(`[data-testid="rt-act-${key}"]`).click()
  await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
  if (shotName) await shot(shotName)
  await page.locator('.fc-confirm-dialog .el-button').last().click()
  await sleep(1500)
}

// ══════════ 登录 ══════════
let loginTries = 0
while (true) {
  try { await login(); loginTries++; break } catch (e) {
    loginTries++
    if (loginTries >= 2) throw e
    console.log('login retry', e.message)
    await sleep(3000)
  }
}
ckpt('login', { ok: true, detail: `tries=${loginTries}` })

// ══════════ 预清理：上轮残留 e2e_blc2/e2e-blc2-dup/e2e/blc2 全清 ══════════
{
  const delAll = async () => {
    const mine2 = (await listRoutes()).filter((x) => (x.route_name || '').includes('e2e_blc2') || (x.route_name || '').includes('e2e-blc2-dup') || (x.path || '').includes('/e2e/blc2'))
    for (const r of mine2) {
      if (r.status === 'PUBLISHED') { await apiSend(page, 'POST', `/v1/routes/${r.id}/offline`); await sleep(700) }
      await apiSend(page, 'DELETE', `/v1/routes/${r.id}`)
      await sleep(700)
    }
    return mine2.length
  }
  for (let i = 0; i < 4; i++) { const n = await delAll(); if (n === 0) break }
  const left = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc2') || (x.path || '').includes('/e2e/blc2'))
  ckpt('pre-clean', { ok: left.length === 0, detail: `left=${left.length}` })
}

// ══════════ V1：D-07 非法 host（UI 三样本 + 后端 API 直打）══════════
const badHosts = ['e2e blc 中文.test', '中文.test', 'e2e_blc2_' + 'x'.repeat(300) + '.test']
const hostResults = []
await openCreate('DOMAIN')
await page.waitForSelector('[data-testid="rcd-host"]')
for (let i = 0; i < badHosts.length; i++) {
  await page.locator('[data-testid="rcd-host"]').fill(badHosts[i])
  await sleep(500)
  const errVisible = await page.locator('[data-testid="rcd-host-error"]').isVisible().catch(() => false)
  const errText = errVisible ? (await page.locator('[data-testid="rcd-host-error"]').textContent()).trim() : ''
  const submitDisabled = await page.locator('[data-testid="rcd-submit"]').isDisabled().catch(() => true)
  hostResults.push({ sample: i === 2 ? `300+chars(len ${badHosts[i].length})` : badHosts[i], errorShown: errVisible, errorText: errText, submitDisabled })
}
await shot('01-host-invalid.png')
ckpt('V1-ui', { ok: hostResults.every((r) => r.errorShown && r.submitDisabled), detail: JSON.stringify(hostResults) })
await closeCreate()

const apiHost = []
for (const h of badHosts) {
  const r = await apiSend(page, 'POST', '/v1/routes', { routeType: 'DISPATCH', host: h, upstreamUrl: 'http://127.0.0.1:19099' })
  apiHost.push({ host: h.length > 40 ? h.slice(0, 20) + `…(len ${h.length})` : h, status: r.status, code: r.code, message: r.message })
}
fs.writeFileSync(path.join(OUT, '01-host-invalid-api.json'), JSON.stringify(apiHost, null, 2))
ckpt('V1-api', { ok: apiHost.every((r) => r.code !== 0), detail: JSON.stringify(apiHost.map((x) => ({ code: x.code, msg: x.message }))) })

// ══════════ 步1：新建窗体 host/path 一等字段（截图）══════════
await openCreate('DOMAIN')
await page.waitForSelector('[data-testid="rcd-host"]')
await page.locator('[data-testid="rcd-host"]').fill('e2e-blc2-dup.test')
await sleep(400)
await shot('01-create-dialog.png')
await closeCreate()
await openCreate('RULE')
await page.waitForSelector('[data-testid="rcd-path"]')
await page.locator('[data-testid="rcd-path"]').fill('/e2e/blc2/**')
await sleep(400)
await shot('01b-create-rule-dialog.png')
ckpt('step1', { ok: true, detail: 'domain+rule dialog screenshots' })
await closeCreate()

// ══════════ V2/步10：重名新建 → 期望 10609 ══════════
await openCreate('DOMAIN')
await page.locator('[data-testid="rcd-host"]').fill('e2e-blc2-dup.test')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(1500)
const dupRoute = (await listRoutes()).find((x) => x.host === 'e2e-blc2-dup.test')
ckpt('V2-create', { ok: !!dupRoute, detail: `id=${dupRoute?.id} name=${dupRoute?.route_name} status=${dupRoute?.status}` })

const dupApi = page.waitForResponse((r) => r.url().includes('/v1/routes') && r.request().method() === 'POST', { timeout: 15000 })
await openCreate('DOMAIN')
await page.locator('[data-testid="rcd-host"]').fill('e2e-blc2-dup.test')
await page.locator('[data-testid="rcd-submit"]').click()
let dupRes = null
try { dupRes = await dupApi } catch (e) { note('dup POST capture failed: ' + e.message) }
await sleep(800)
const errShown = await page.locator('[data-testid="rcd-create-error"]').isVisible().catch(() => false)
const errText = errShown ? (await page.locator('[data-testid="rcd-create-error"]').textContent()).trim() : ''
let dupCode = null, dupMsg = null, dupHttpStatus = null
if (dupRes) { dupHttpStatus = dupRes.status(); const jb = await dupRes.json().catch(() => null); dupCode = jb?.code; dupMsg = jb?.message }
const dupEvidence = { httpStatus: dupHttpStatus, code: dupCode, message: dupMsg, uiErrorShown: errShown, uiErrorText: errText }
await shot('02-dup-name.png')
fs.writeFileSync(path.join(OUT, '02-dup-name-evidence.json'), JSON.stringify(dupEvidence, null, 2))
ckpt('V2-dup', { ok: dupCode === 10609, detail: JSON.stringify(dupEvidence) })
await closeCreate()

// ══════════ 步2：新建服务节点 ══════════
await openCreate('SERVICE')
await page.waitForSelector('[data-testid="rcd-name"]')
await page.locator('[data-testid="rcd-name"]').fill('e2e_blc2_backend')
await page.locator('[data-testid="rcd-upstream"]').fill('http://127.0.0.1:19099')
await shot('02a-service-dialog.png')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(2000)
const backend = (await listRoutes()).find((x) => x.route_name === 'e2e_blc2_backend')
await shot('02-backend-node.png')
ckpt('step2', { ok: !!backend, detail: `backend id=${backend?.id} status=${backend?.status}` })

// ══════════ 步3：新建路径分发节点 ══════════
await openCreate('RULE')
await page.waitForSelector('[data-testid="rcd-path"]')
await page.locator('[data-testid="rcd-path"]').fill('/e2e/blc2/**')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(2000)
const dispatch = (await listRoutes()).find((x) => x.path === '/e2e/blc2/**' && String(x.id) !== String(backend?.id))
const dispKey = dispatch ? `dispatch-${dispatch.id}` : null
const backKey = backend ? `backend-${backend.id}` : null
await shot('03-dispatch-bind.png')
ckpt('step3-create', { ok: !!dispatch, detail: `dispatch id=${dispatch?.id} status=${dispatch?.status}` })

// ══════════ V5：拖线连接（无 path 服务 → 条件落点）══════════
const portLoc = page.locator(`[data-testid="topo-port-out-${dispKey}"]`)
const portBox = await portLoc.boundingBox()
const backBox = await page.locator(`[data-testid="topo-node-${backKey}"]`).boundingBox()
if (portBox && backBox) {
  await page.mouse.move(portBox.x + portBox.width / 2, portBox.y + portBox.height / 2)
  await page.mouse.down()
  await sleep(300)
  let connected = false
  for (let i = 0; i < 60 && !connected; i++) {
    const bb = await page.locator(`[data-testid="topo-node-${backKey}"]`).boundingBox()
    if (!bb) break
    const cx = bb.x + bb.width / 2, cy = bb.y + bb.height / 2
    await page.mouse.move(cx, cy, { steps: 3 })
    await sleep(150)
    connected = await page.evaluate((k) => {
      const el = document.querySelector(`[data-testid="topo-node-${k}"]`)
      return !!(el && el.classList.contains('is-connect-target'))
    }, backKey).catch(() => false)
    if (i === 20) await page.screenshot({ path: path.join(OUT, '05-drag-condition.png'), clip: { x: 0, y: 60, width: 1200, height: 900 } })
  }
  if (!connected) await page.screenshot({ path: path.join(OUT, '05-drag-condition.png'), clip: { x: 0, y: 60, width: 1200, height: 900 } })
  await page.mouse.up()
  await sleep(2500)
  const conds = await getConds(dispatch.id)
  const dragCond = conds.find((c) => String(c.target_route_id) === String(backend.id))
  fs.writeFileSync(path.join(OUT, '05-drag-condition.json'), JSON.stringify(conds, null, 2))
  ckpt('V5-drag', { ok: !!dragCond, detail: `connected=${connected} drag-created condition=${JSON.stringify(dragCond || conds)}` })
} else {
  ckpt('V5-drag', { ok: false, detail: `port/backbox missing port=${!!portBox} back=${!!backBox}` })
}

// ══════════ 步3b：条件改为 /e2e/blc2/（生命周期修正；API 与上轮同口径）══════════
try {
  const conds = await getConds(dispatch.id)
  const raw = conds.find((c) => String(c.target_route_id) === String(backend.id))
  if (raw) {
    const cid = raw.condition_id ?? raw.id
    const put = await apiSend(page, 'PUT', `/v1/routes/${dispatch.id}/conditions/${cid}`, {
      condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/e2e/blc2/', condition_value: '/e2e/blc2/', target_route_id: backend.id, priority: 2
    })
    ckpt('step3-fixcond', { ok: put.code === 0, detail: `PUT code=${put.code} msg=${put.message}` })
  } else ckpt('step3-fixcond', { ok: false, detail: 'no condition to fix' })
} catch (e) { ckpt('step3-fixcond', { ok: false, detail: e.message }) }
await selectNode(dispKey)
await shot('03-dispatch-bound.png')

// ══════════ V4：条件编辑器可达性（连线标签点击 → 无弹窗 = 孤儿）══════════
try {
  const labels = await page.locator('[data-testid^="topo-edge-label-"]').all()
  let clicked = false
  for (const lb of labels) {
    const t = (await lb.textContent().catch(() => '')) || ''
    if (t.trim().length > 0) { await lb.click({ force: true }).catch(() => {}); clicked = true; break }
  }
  await sleep(1200)
  const dialogAfterClick = await page.locator('[data-testid="rfp-dialog"]:visible, .fc-confirm-dialog:visible, [data-testid="rcd-dialog"]:visible').count()
  await shot('04-condition-editor.png')
  ckpt('V4-edgeclick', { ok: true, detail: `edge label clicked=${clicked}, dialogs after click=${dialogAfterClick}（0=无条件编辑器）, labels=${labels.length}` })
} catch (e) { ckpt('V4-edgeclick', { ok: false, detail: e.message }) }

// ══════════ 步4：SCG 谓词行 + 过滤条件行 ══════════
await selectNode(dispKey)
// 分栏头点击 = 收起/展开开关（O3）：只有收起态才点开，展开态不点
const ensureFiltersOpen = async () => {
  for (let i = 0; i < 3; i++) {
    const vis = await page.evaluate(() => {
      const p = document.querySelector('[data-testid="rt-filter-panel"]')
      return !!p && p.offsetParent !== null
    }).catch(() => false)
    if (vis) return true
    await page.locator('[data-testid="rt-tab-filters"]').click()
    await sleep(900)
  }
  return false
}
const filtersOpen = await ensureFiltersOpen()
const panelState = { filtersOpen }
console.log('[step4-debug]', JSON.stringify(panelState))
if (!filtersOpen) throw new Error('filters section never opened')
await page.locator('[data-testid="rfp-pred-add"]').first().click({ timeout: 8000 })
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
await shot('04a-pred-dialog.png')
const predField = page.locator('[data-testid="rfp-dialog"] .rfp-field').nth(1)
const predInput = predField.locator('.el-input__inner').first()
if (await predInput.count()) await predInput.fill('GET')
else { await predField.locator('.fc-select__trigger, .el-select').first().click(); await sleep(400); await page.locator('.el-select-dropdown__item:has-text("GET"), .fc-option:has-text("GET")').first().click() }
await sleep(400)
await page.locator('[data-testid="rfp-save"]').click()
await sleep(1500)
await page.locator('[data-testid="rfp-add"]').click()
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
await shot('04b-filter-dialog.png')
await page.locator('[data-testid="rfp-save"]').click()
await sleep(1500)
const dispatchAfterScg = (await listRoutes()).find((x) => String(x.id) === String(dispatch.id)) || (await apiGet(page, `/v1/routes/${dispatch.id}`)).data
await shot('04-scg-rows.png')
ckpt('step4', { ok: !!(dispatchAfterScg?.predicates?.length || dispatchAfterScg?.filters?.length), detail: `panel=${JSON.stringify(panelState)} predicates=${JSON.stringify(dispatchAfterScg?.predicates)} filters=${JSON.stringify(dispatchAfterScg?.filters)}` })

// ══════════ 步5：发布（UI quickPublish；V3：确认框无描述栏）══════════
await selectNode(dispKey, '草稿')
const ovOpen5 = await ensureOverviewOpen()
if (!ovOpen5) await shot('05-debug-overview-closed.png')
await actWithConfirm('quickPublish', '03-publish-desc.png')
await sleep(4000)
const dispatchAfter = (await listRoutes()).find((x) => String(x.id) === String(dispatch.id))
ckpt('step5-publish', { ok: dispatchAfter?.status === 'PUBLISHED', detail: `status=${dispatchAfter?.status}` })
if (fs.existsSync(GWLOG)) {
  const loaded = fs.readFileSync(GWLOG, 'utf8').split('\n').filter((l) => l.includes('Config loaded'))
  fs.writeFileSync(path.join(OUT, 'publish-log.txt'), loaded.slice(-12).join('\n'))
  ckpt('step5-gwlog', { ok: loaded.length > 0, detail: loaded.slice(-2).join(' | ').slice(0, 300) })
}

// ══════════ 步6：API 树核对 ══════════
fs.writeFileSync(path.join(OUT, '06-api-tree.json'), JSON.stringify({
  dispatch: (await listRoutes()).find((x) => String(x.id) === String(dispatch.id)),
  backend: (await listRoutes()).find((x) => String(x.id) === String(backend.id)),
  conditions: await getConds(dispatch.id)
}, null, 2))
const dtree2 = await apiGet(page, `/v1/routes/${dispatch.id}/decision-tree`).catch(() => null)
fs.writeFileSync(path.join(OUT, '06-api-decision-tree.json'), JSON.stringify(dtree2?.data ?? null, null, 2))
await shot('06-api-tree.png')
ckpt('step6', { ok: true, detail: 'api tree saved' })

// ══════════ 步7：复制 ══════════
await selectNode(dispKey, '已发布')
await ensureOverviewOpen()
await page.locator('[data-testid="rt-act-copy"]').click()
await sleep(2500)
const copy = (await listRoutes()).find((x) => (x.route_name || '').includes('blc2') && String(x.id) !== String(dispatch.id) && String(x.id) !== String(backend.id) && !x.host && !x.path?.includes('dup'))
await shot('07-duplicate.png')
ckpt('step7', { ok: !!copy, detail: `copy id=${copy?.id} name=${copy?.route_name} status=${copy?.status}` })

  // ══════════ 步8：副本下线 ══════════
  const sel8 = await selectNode(`dispatch-${copy.id}`, '草稿')
  await ensureOverviewOpen()
  await actWithConfirm('quickPublish', null)
  await sleep(3500)
  await selectNode(`dispatch-${copy.id}`, '已发布')
  await actWithConfirm('offline', '08-offline.png')
  await sleep(2000)
  const copyOff = (await listRoutes()).find((x) => String(x.id) === String(copy.id))
  ckpt('step8', { ok: copyOff?.status === 'OFFLINE', detail: `copy status=${copyOff?.status}` })

  // V3 API：对已下线副本带 change_description 再发布（验证通道；随后清理阶段会 offline→delete）
  const descApi = await apiSend(page, 'POST', `/v1/routes/${copy.id}/publish`, { change_description: 'R2-BL-C 回归发布：验证 change_description 通道' })
  fs.writeFileSync(path.join(OUT, '03-publish-desc-api.json'), JSON.stringify({ status: descApi.status, code: descApi.code, message: descApi.message }, null, 2))
  await sleep(4000)
  const copyAfter = (await listRoutes()).find((x) => String(x.id) === String(copy.id))
  ckpt('V3-desc-api', { ok: descApi.code === 0 && copyAfter?.status === 'PUBLISHED', detail: `code=${descApi.code} msg=${descApi.message} copyStatus=${copyAfter?.status}` })

  // 副本再 offline（删除仅限 DRAFT/OFFLINE）
  const off2 = await apiSend(page, 'POST', `/v1/routes/${copy.id}/offline`)
  await sleep(2500)
  const copyOff2 = (await listRoutes()).find((x) => String(x.id) === String(copy.id))
  console.log('[pre-del-offline] code=', off2.code, 'status=', copyOff2?.status)

  // ══════════ 步9：删除（副本 → dispatch → backend）══════════
  async function deleteNode(key, id, label) {
    const selOk = await selectNode(key, label === 'copy' ? '已下线' : label === 'dispatch' ? '已发布' : '草稿')
    if (!selOk) throw new Error(`could not select ${key}`)
    const ovOpen = await ensureOverviewOpen()
    if (!ovOpen) throw new Error(`overview never opened for ${key}`)
    if (label === 'dispatch') {
      // PUBLISHED 无删除钮 → 先下线
      await page.locator('[data-testid="rt-act-offline"]').click()
      await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
      await page.locator('.fc-confirm-dialog .el-button').last().click()
      await sleep(2500)
      await selectNode(key, '已下线')
      await ensureOverviewOpen()
    }
    await page.locator('[data-testid="rt-act-delete"]').click()
    await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
    await page.locator('.fc-confirm-dialog .el-button').last().click()
    await sleep(1500)
    // 不点撤销钮：撤销=恢复；真删 = 等 5s 倒计时自然到期
    await sleep(7000)
    const still = await page.locator(`[data-testid="topo-node-${key}"]`).count()
    console.log(`[delete] ${label} nodeCountAfter=${still}`)
    return still === 0
  }
  const d1 = await deleteNode(`dispatch-${copy.id}`, copy.id, 'copy')
  const d2 = await deleteNode(dispKey, dispatch.id, 'dispatch')
  const d3 = await deleteNode(backKey, backend.id, 'backend')
  await sleep(1500)
  const remain = (await listRoutes()).filter((x) => ((x.route_name || '').includes('e2e_blc2') || (x.path || '').includes('/e2e/blc2')))
  await shot('09-delete.png')
  ckpt('step9', { ok: d1 && d2 && d3 && remain.length === 0, detail: `copy=${d1} dispatch=${d2} backend=${d3} remainLive=${JSON.stringify(remain.map((x) => x.route_name))}` })

// ══════════ 步12：空路径负例 ══════════
await openCreate('RULE')
await page.waitForSelector('[data-testid="rcd-path"]')
const dis0 = await page.locator('[data-testid="rcd-submit"]').isDisabled()
await page.locator('[data-testid="rcd-path"]').click()
await page.locator('[data-testid="rcd-path"]').blur().catch(() => {})
await page.locator('[data-testid="rcd-host"]').click().catch(() => {})
await sleep(400)
const dis1 = await page.locator('[data-testid="rcd-submit"]').isDisabled()
const pathErr = await page.locator('[data-testid="rcd-path-error"]').isVisible().catch(() => false)
const pathErrText = pathErr ? (await page.locator('[data-testid="rcd-path-error"]').textContent()).trim() : ''
await shot('12-validation.png')
await closeCreate()
ckpt('step12', { ok: dis0 && dis1, detail: `disabled before=${dis0} afterBlur=${dis1} error=${pathErrText}` })

// ══════════ 清理：e2e_blc2_ 全清（offline→delete）══════════
const cleanup = []
const mine = (await listRoutes()).filter((x) => (x.route_name || '').includes('e2e_blc2') || (x.route_name || '').includes('e2e-blc2-dup') || (x.path || '').includes('/e2e/blc2'))
for (const r of mine) {
  if (r.status !== 'OFFLINE' && r.status !== 'DRAFT') {
    const o = await apiSend(page, 'POST', `/v1/routes/${r.id}/offline`)
    cleanup.push({ name: r.route_name, offline: o.code })
    await sleep(600)
  }
  const d = await apiSend(page, 'DELETE', `/v1/routes/${r.id}`)
  cleanup.push({ name: r.route_name, delete: d.code, delMsg: d.message })
  await sleep(600)
}
const after = (await listRoutes()).filter((x) => (x.route_name || '').includes('e2e_blc2') || (x.route_name || '').includes('e2e-blc2-dup') || (x.path || '').includes('/e2e/blc2'))
ckpt('cleanup', { ok: after.length === 0, detail: `attempts=${JSON.stringify(cleanup)} remain=${after.length}` })

summary.loginTries = loginTries
fs.writeFileSync(path.join(OUT, 'summary.json'), JSON.stringify(summary, null, 2))
console.log('console errors:', summary.consoleErrors.length, 'http abnormal:', JSON.stringify(summary.httpAbnormal))
await browser.close()
