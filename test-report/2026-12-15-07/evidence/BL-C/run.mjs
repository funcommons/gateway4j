// BL-C R3 路由配置与发布回归 — 独立截图脚本（只测只记，不改产品代码）
// HEAD 46828e1；栈：9302 vite / 9301 admin / 9300 gateway（PID 47652/47522/47629 勿动）
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import fs from 'node:fs'
import path from 'node:path'

const OUT = '/tmp/gw4j-regress3/BL-C/evidence'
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
const gwLoadedLines = () => fs.existsSync(GWLOG) ? fs.readFileSync(GWLOG, 'utf8').split('\n').filter((l) => l.includes('Config loaded')) : []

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
async function actConfirmDanger(key) { // 下线/删除共用 danger fcConfirm
  await page.locator(`[data-testid="rt-act-${key}"]`).click()
  await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
  await page.locator('.fc-confirm-dialog .el-button').last().click()
  await sleep(1800)
}
/** V3 发布弹窗（46828e1 新增）：打开弹窗，返回 {counter0} 初始计数文案 */
async function openPublishDialog() {
  await page.locator('[data-testid="rt-act-quickPublish"]').click()
  await page.waitForSelector('[data-testid="rt-publish-desc"]', { state: 'visible', timeout: 8000 })
  await sleep(800) // FcDialog ~300ms 淡入
  const counter = (await page.locator('.el-input__count').filter({ hasText: '/ 200' }).first().textContent().catch(() => '')) || ''
  const label = (await page.locator('.rt-pub-label').textContent().catch(() => '')) || ''
  return { counter: counter.replace(/\s+/g, ' ').trim(), label: label.trim() }
}
async function closePublishDialog() {
  await page.keyboard.press('Escape')
  await sleep(700)
  const still = await page.locator('[data-testid="rt-publish-desc"]').isVisible().catch(() => false)
  if (still) {
    await page.locator('.el-dialog__footer button:visible', { hasText: '取消' }).first().click().catch(() => {})
    await sleep(700)
  }
}
async function deleteViaApi(r) {
  if (r.status === 'PUBLISHED') { await apiSend(page, 'POST', `/v1/routes/${r.id}/offline`); await sleep(800) }
  const d = await apiSend(page, 'DELETE', `/v1/routes/${r.id}`)
  await sleep(700)
  return d.code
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

// ══════════ 预清理：blc3 残留全清 ══════════
{
  const mine = (await listRoutes()).filter((x) => (x.route_name || '').includes('e2e_blc3') || (x.route_name || '').includes('e2e-blc3') || (x.path || '').includes('/e2e/blc3'))
  for (const r of mine) await deleteViaApi(r)
  ckpt('pre-clean', { ok: true, detail: `removed=${mine.length}` })
}

// ══════════ 步14：非法 host（D-07 不回归抽查：UI HOST_RE + 后端 API 双层）══════════
await openCreate('DOMAIN')
await page.waitForSelector('[data-testid="rcd-host"]')
await page.locator('[data-testid="rcd-host"]').fill('e2e blc3 中文.test')
await sleep(500)
const badUi = {
  errorShown: await page.locator('[data-testid="rcd-host-error"]').isVisible().catch(() => false),
  errorText: ((await page.locator('[data-testid="rcd-host-error"]').textContent().catch(() => '')) || '').trim(),
  submitDisabled: await page.locator('[data-testid="rcd-submit"]').isDisabled().catch(() => true)
}
await shot('14-bad-host.png')
ckpt('step14-ui', { ok: badUi.errorShown && badUi.submitDisabled, detail: JSON.stringify(badUi) })
await closeCreate()
const badApi = await apiSend(page, 'POST', '/v1/routes', { route_type: 'DISPATCH', host: 'e2e blc3 中文.test', upstream_url: 'http://127.0.0.1:19099' })
fs.writeFileSync(path.join(OUT, '14-bad-host-api.json'), JSON.stringify({ status: badApi.status, code: badApi.code, message: badApi.message, body: badApi.body }, null, 2))
ckpt('step14-api', { ok: badApi.code !== 0, detail: `code=${badApi.code} msg=${badApi.message}` })

// ══════════ 步13：重名新建（D-09 不回归抽查：10609）══════════
await openCreate('DOMAIN')
await page.locator('[data-testid="rcd-host"]').fill('e2e-blc3-dup.test')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(1500)
const dupRoute = (await listRoutes()).find((x) => x.host === 'e2e-blc3-dup.test')
ckpt('step13-create1', { ok: !!dupRoute, detail: `id=${dupRoute?.id} name=${dupRoute?.route_name}` })

const dupApiP = page.waitForResponse((r) => r.url().includes('/v1/routes') && r.request().method() === 'POST' && !r.url().includes('bulk'), { timeout: 15000 })
await openCreate('DOMAIN')
await page.locator('[data-testid="rcd-host"]').fill('e2e-blc3-dup.test')
await page.locator('[data-testid="rcd-submit"]').click()
let dupRes = null
try { dupRes = await dupApiP } catch (e) { note('dup POST capture failed: ' + e.message) }
await sleep(800)
let dupEvidence = { uiErrorShown: await page.locator('[data-testid="rcd-create-error"]').isVisible().catch(() => false) }
dupEvidence.uiErrorText = dupEvidence.uiErrorShown ? ((await page.locator('[data-testid="rcd-create-error"]').textContent()) || '').trim() : ''
if (dupRes) { dupEvidence.httpStatus = dupRes.status(); const jb = await dupRes.json().catch(() => null); dupEvidence.code = jb?.code; dupEvidence.message = jb?.message }
await shot('13-dup-name.png')
fs.writeFileSync(path.join(OUT, '13-dup-name-evidence.json'), JSON.stringify(dupEvidence, null, 2))
ckpt('step13-dup', { ok: dupEvidence.code === 10609 && dupEvidence.uiErrorShown, detail: JSON.stringify(dupEvidence) })
await closeCreate()

// ══════════ 步06：新建（服务节点 + 路径分发，host/path 一等字段截图）══════════
await openCreate('SERVICE')
await page.waitForSelector('[data-testid="rcd-name"]')
await page.locator('[data-testid="rcd-name"]').fill('e2e_blc3_backend')
await page.locator('[data-testid="rcd-upstream"]').fill('http://127.0.0.1:19099')
await shot('06a-service-dialog.png')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(2000)
const backend = (await listRoutes()).find((x) => x.route_name === 'e2e_blc3_backend')
ckpt('step06-backend', { ok: !!backend, detail: `id=${backend?.id} status=${backend?.status}` })

await openCreate('RULE')
await page.waitForSelector('[data-testid="rcd-path"]')
await page.locator('[data-testid="rcd-path"]').fill('/e2e/blc3/**')
await shot('06b-rule-dialog.png')
await page.locator('[data-testid="rcd-submit"]').click()
await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
await sleep(2000)
const dispatch = (await listRoutes()).find((x) => x.path === '/e2e/blc3/**')
const dispKey = dispatch ? `dispatch-${dispatch.id}` : null
const backKey = backend ? `backend-${backend.id}` : null
await shot('06c-created-canvas.png')
ckpt('step06-dispatch', { ok: !!dispatch, detail: `id=${dispatch?.id} status=${dispatch?.status}` })

// ══════════ V5：拖线兜 '/'（dispatch → 无 path 服务）══════════
{
  const portBox = await page.locator(`[data-testid="topo-port-out-${dispKey}"]`).boundingBox()
  const backBox = await page.locator(`[data-testid="topo-node-${backKey}"]`).boundingBox()
  if (portBox && backBox) {
    await page.mouse.move(portBox.x + portBox.width / 2, portBox.y + portBox.height / 2)
    await page.mouse.down()
    await sleep(300)
    let connected = false
    for (let i = 0; i < 60 && !connected; i++) {
      const bb = await page.locator(`[data-testid="topo-node-${backKey}"]`).boundingBox()
      if (!bb) break
      await page.mouse.move(bb.x + bb.width / 2, bb.y + bb.height / 2, { steps: 3 })
      await sleep(150)
      connected = await page.evaluate((k) => {
        const el = document.querySelector(`[data-testid="topo-node-${k}"]`)
        return !!(el && el.classList.contains('is-connect-target'))
      }, backKey).catch(() => false)
    }
    await page.mouse.up()
    await sleep(2500) // refit 漂移窗
    const conds = await getConds(dispatch.id)
    const dragCond = conds.find((c) => String(c.target_route_id) === String(backend.id))
    fs.writeFileSync(path.join(OUT, '05-drag-condition.json'), JSON.stringify({ connected, conds }, null, 2))
    await shot('05-drag-condition.png')
    ckpt('V5-drag', { ok: !!dragCond, detail: `connected=${connected} condition=${JSON.stringify(dragCond || conds)}` })
  } else ckpt('V5-drag', { ok: false, detail: `box missing port=${!!portBox} back=${!!backBox}` })
}

// ══════════ 步07：条件修正为 /e2e/blc3/（拖线后仅 API 可修？→ 与 V4 联动）══════════
try {
  const conds = await getConds(dispatch.id)
  const raw = conds.find((c) => String(c.target_route_id) === String(backend.id))
  if (raw) {
    const cid = raw.condition_id ?? raw.id
    const put = await apiSend(page, 'PUT', `/v1/routes/${dispatch.id}/conditions/${cid}`, {
      condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/e2e/blc3/', condition_value: '/e2e/blc3/', target_route_id: backend.id, priority: 2
    })
    ckpt('step07-fixcond', { ok: put.code === 0, detail: `PUT code=${put.code} msg=${put.message}（UI 无条件编辑器 → API 修正）` })
  } else ckpt('step07-fixcond', { ok: false, detail: 'no condition to fix' })
} catch (e) { ckpt('step07-fixcond', { ok: false, detail: e.message }) }
await selectNode(dispKey)
await shot('07-dispatch-bound.png')

// ══════════ V4：条件编辑器现状（连线标签 0 渲染 + 点击无弹窗 + 右栏三 Tab 无条件区）══════════
try {
  const labels = await page.locator('[data-testid^="topo-edge-label-"]').all()
  let edgeClicked = false
  const edgeEl = page.locator('[data-testid^="topo-edge-"]:not([data-testid*="del"])').first()
  if (await edgeEl.count()) { await edgeEl.click({ force: true, timeout: 4000 }).catch(() => {}); edgeClicked = true }
  await sleep(1200)
  const dialogAfter = await page.locator('[data-testid="rfp-dialog"]:visible, .fc-confirm-dialog:visible, [data-testid="rcd-dialog"]:visible').count()
  // 右栏 Tab 结构取证
  const tabs = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid^="rt-tab-"]')).map((e) => e.getAttribute('data-testid')))
  const panelText = (await page.evaluate(() => document.querySelector('[data-testid="rt-filter-panel"]')?.textContent || '')).slice(0, 200)
  await shot('04-condition-editor.png')
  ckpt('V4-editor', { ok: true, detail: `edgeLabels=${labels.length} edgeClicked=${edgeClicked} dialogsAfter=${dialogAfter}（0=无编辑器） tabs=${JSON.stringify(tabs)} filterPanelText=${JSON.stringify(panelText.slice(0, 120))}` })
} catch (e) { ckpt('V4-editor', { ok: false, detail: e.message }) }

// ══════════ 步08：SCG 谓词行 Method=GET + 过滤行 StripPrefix=1 ═══════════
await selectNode(dispKey)
if (!(await ensureFiltersOpen())) throw new Error('filters section never opened')
await page.locator('[data-testid="rfp-pred-add"]').first().click({ timeout: 8000 })
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
const predField = page.locator('[data-testid="rfp-dialog"] .rfp-field').nth(1)
const predInput = predField.locator('.el-input__inner').first()
if (await predInput.count()) await predInput.fill('GET')
else { await predField.locator('.fc-select__trigger, .el-select').first().click(); await sleep(400); await page.locator('.el-select-dropdown__item:has-text("GET"), .fc-option:has-text("GET")').first().click() }
await sleep(400)
await page.locator('[data-testid="rfp-save"]').click()
await sleep(1500)
await page.locator('[data-testid="rfp-add"]').click()
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
await page.locator('[data-testid="rfp-save"]').click()
await sleep(1500)
const scgRoute = (await listRoutes()).find((x) => String(x.id) === String(dispatch.id))
await shot('08-scg-rows.png')
ckpt('step08', { ok: !!(scgRoute?.predicates?.length || scgRoute?.filters?.length), detail: `predicates=${JSON.stringify(scgRoute?.predicates)} filters=${JSON.stringify(scgRoute?.filters)}` })

// ══════════ V3c：发布弹窗 0/200 计数 + 超长截断（取消不发布）══════════
await selectNode(dispKey, '草稿')
await ensureOverviewOpen()
{
  const dlg = await openPublishDialog()
  const descEl = page.locator('[data-testid="rt-publish-desc"]')
  await descEl.fill('x'.repeat(250))
  await sleep(500)
  const val = await descEl.inputValue()
  const counter = ((await page.locator('.el-input__count').filter({ hasText: '/ 200' }).first().textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim()
  await shot('03-publish-desc-limit.png')
  fs.writeFileSync(path.join(OUT, '03-publish-desc-limit.json'), JSON.stringify({ ...dlg, afterFill: { valueLength: val.length, counter } }, null, 2))
  ckpt('V3c-limit', { ok: val.length === 200 && counter.includes('200 / 200'), detail: `initial=${dlg.counter} label=${dlg.label} afterFill len=${val.length} counter=${counter}` })
  await closePublishDialog()
  const gone = !(await page.locator('[data-testid="rt-publish-desc"]').isVisible().catch(() => false))
  ckpt('V3c-cancel', { ok: gone, detail: `dialog closed=${gone}（未发布）` })
}

// ══════════ V3a + 步09：填描述发布（抓请求体 + 网关日志）══════════
{
  const loadedBefore = gwLoadedLines()
  const dlg = await openPublishDialog()
  const descEl = page.locator('[data-testid="rt-publish-desc"]')
  const DESC = 'R3-BL-C 发布描述验证：UI 发布弹窗填写的变更说明应原文落入审计日志 2026-12-15'
  await descEl.fill(DESC)
  await sleep(400)
  const counter = ((await page.locator('.el-input__count').filter({ hasText: '/ 200' }).first().textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim()
  await shot('01-publish-desc.png')
  const reqP = page.waitForRequest((r) => r.url().includes('/v1/routes/bulk-publish') && r.method() === 'POST', { timeout: 15000 })
  const resP = page.waitForResponse((r) => r.url().includes('/v1/routes/bulk-publish'), { timeout: 15000 })
  await page.locator('[data-testid="rt-publish-confirm"]').click()
  let reqBody = null, resBody = null
  try { const rq = await reqP; reqBody = rq.postData() } catch (e) { note('bulk-publish request capture failed: ' + e.message) }
  try { const rs = await resP; resBody = { status: rs.status(), json: await rs.json().catch(() => null) } } catch (e) { note('bulk-publish response capture failed: ' + e.message) }
  fs.writeFileSync(path.join(OUT, '01-publish-request-body.json'), JSON.stringify({ dialog: dlg, counter, requestBody: reqBody ? JSON.parse(reqBody) : null, response: resBody }, null, 2))
  await sleep(4000)
  const after = (await listRoutes()).find((x) => String(x.id) === String(dispatch.id))
  await shot('01b-published.png')
  const loadedAfter = gwLoadedLines()
  fs.writeFileSync(path.join(OUT, '09-publish-log.txt'), ['--- before count: ' + loadedBefore.length, ...loadedBefore.slice(-4), '--- after count: ' + loadedAfter.length, ...loadedAfter.slice(-6)].join('\n'))
  ckpt('V3a-publish', { ok: after?.status === 'PUBLISHED' && !!reqBody && JSON.parse(reqBody).change_description === DESC, detail: `status=${after?.status} descInBody=${reqBody ? JSON.parse(reqBody).change_description === DESC : 'no-req'} gwLog ${loadedBefore.length}→${loadedAfter.length} last=${(loadedAfter.at(-1) || '').slice(0, 160)}` })
  summary.v3aDesc = DESC
}

// ══════════ 步10：API 树核对 ══════════
{
  const mine = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
  const dtree = await apiGet(page, `/v1/routes/${dispatch.id}/decision-tree`).catch(() => null)
  fs.writeFileSync(path.join(OUT, '10-api-tree.json'), JSON.stringify({ routes: mine, conditions: await getConds(dispatch.id), decisionTree: dtree?.data ?? null }, null, 2))
  await shot('10-api-tree.png')
  ckpt('step10', { ok: mine.length >= 3, detail: `live blc3 routes=${mine.map((x) => `${x.route_name}:${x.status}`).join(',')}` })
}

// ══════════ 步11：复制 ══════════
await selectNode(dispKey, '已发布')
await ensureOverviewOpen()
await page.locator('[data-testid="rt-act-copy"]').click()
await sleep(2500)
const copy = (await listRoutes()).find((x) => String(x.id) !== String(dispatch.id) && String(x.id) !== String(backend?.id) && !x.host && (x.path || '').includes('/e2e/blc3'))
await shot('11-duplicate.png')
ckpt('step11', { ok: !!copy && copy.status === 'DRAFT', detail: `copy id=${copy?.id} name=${copy?.route_name} status=${copy?.status}` })

// ══════════ V3b：不填描述发布副本（空值落库行为）══════════
{
  await selectNode(`dispatch-${copy.id}`, '草稿')
  await ensureOverviewOpen()
  const dlg = await openPublishDialog()
  const counter = ((await page.locator('.el-input__count').filter({ hasText: '/ 200' }).first().textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim()
  await shot('02-publish-nodesc.png')
  const reqP = page.waitForRequest((r) => r.url().includes('/v1/routes/bulk-publish') && r.method() === 'POST', { timeout: 15000 })
  await page.locator('[data-testid="rt-publish-confirm"]').click()
  let reqBody = null
  try { const rq = await reqP; reqBody = rq.postData() } catch (e) { note('nodesc request capture failed: ' + e.message) }
  const parsed = reqBody ? JSON.parse(reqBody) : null
  fs.writeFileSync(path.join(OUT, '02-publish-request-body.json'), JSON.stringify({ dialog: dlg, counter, requestBody: parsed, hasChangeDescriptionKey: !!(parsed && 'change_description' in parsed) }, null, 2))
  await sleep(4000)
  const after = (await listRoutes()).find((x) => String(x.id) === String(copy.id))
  ckpt('V3b-nodesc', { ok: after?.status === 'PUBLISHED' && parsed && !('change_description' in parsed), detail: `status=${after?.status} body=${reqBody} hasKey=${parsed ? ('change_description' in parsed) : '?'}` })
  summary.copyId = copy.id
}

// ══════════ 步12：下线 + 删除（副本→dispatch→backend；5s 撤销窗自然到期）══════════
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
  await sleep(7000) // 5s 撤销窗自然到期真删（勿点撤销钮）
  const still = await page.locator(`[data-testid="topo-node-${key}"]`).count()
  console.log(`[uiDelete] ${label} nodeCountAfter=${still}`)
  return still === 0
}
{
  const d1 = await uiDelete(`dispatch-${copy.id}`, 'copy', false) // V3b 已发布 → 先下线
  const d2 = await uiDelete(dispKey, 'dispatch', true)
  const d3 = await uiDelete(backKey, 'backend', false)
  await sleep(1500)
  const remain = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
  await shot('12-offline-delete.png')
  ckpt('step12', { ok: d1 && d2 && d3 && remain.length === 0, detail: `copy=${d1} dispatch=${d2} backend=${d3} remain=${remain.length}` })
}

// ══════════ 清理：dup.test + 残留全清 ══════════
{
  const mine = (await listRoutes()).filter((x) => (x.route_name || '').includes('e2e_blc3') || (x.route_name || '').includes('e2e-blc3') || (x.path || '').includes('/e2e/blc3'))
  const cleanup = []
  for (const r of mine) cleanup.push({ name: r.route_name, delCode: await deleteViaApi(r) })
  const after = (await listRoutes()).filter((x) => (x.route_name || '').includes('blc3') || (x.path || '').includes('/e2e/blc3'))
  ckpt('cleanup', { ok: after.length === 0, detail: `attempts=${JSON.stringify(cleanup)} remain=${after.length}` })
}

summary.loginTries = loginTries
fs.writeFileSync(path.join(OUT, 'summary.json'), JSON.stringify(summary, null, 2))
console.log('console errors:', summary.consoleErrors.length, JSON.stringify(summary.consoleErrors).slice(0, 400))
console.log('http abnormal:', JSON.stringify(summary.httpAbnormal))
await browser.close()
