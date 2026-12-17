// BL-C R4 路由配置与发布回归 — V5 拖线兜 '/' 主验（HEAD 019da6e）
// 栈：9302 vite / 9301 admin / 9300 gateway（勿动）；只测只记不改代码
import { chromium } from '/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/node_modules/playwright/index.mjs'
import fs from 'node:fs'
import path from 'node:path'
import { execSync } from 'node:child_process'

const OUT = '/tmp/gw4j-regress4/BL-C/evidence'
const BASE = 'http://localhost:9302'
const GWLOG = '/tmp/gw4j-stack/gateway-9300.log'
const AUDIT_BASE = 717
fs.mkdirSync(OUT, { recursive: true })

const summary = { steps: [], consoleErrors: [], httpAbnormal: [], condPosts: [], delConds: [], notes: [] }
const ckpt = (k, v) => { summary.steps.push({ k, ...v, at: new Date().toISOString() }); fs.writeFileSync(path.join(OUT, 'checkpoint.json'), JSON.stringify(summary.steps, null, 2)); console.log(`[${k}] ${v.ok ? 'OK' : (v.info ? 'INFO' : 'FAIL')} ${v.detail || ''}`) }
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const psql = (sql) => { try { return execSync(`docker exec pg-17 psql -U admin -d gateway4j -t -A -c ${JSON.stringify(sql)}`, { encoding: 'utf8' }).trim() } catch (e) { return 'PSQL_ERR:' + String(e).slice(0, 120) } }
const shot = (name, opts = {}) => page.screenshot({ path: path.join(OUT, name), fullPage: false, ...opts })

const browser = await chromium.launch({ headless: true })
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } })
const page = await ctx.newPage()
page.on('console', (m) => { if (m.type() === 'error') summary.consoleErrors.push(m.text().slice(0, 300)) })
page.on('pageerror', (e) => summary.consoleErrors.push('pageerror: ' + String(e).slice(0, 300)))
page.on('response', (r) => {
  const u = r.url()
  if (u.includes('/v1/') && r.status() >= 400) summary.httpAbnormal.push({ url: u.slice(0, 160), status: r.status() })
  const m = r.request().method()
  if (m === 'POST' && /\/v1\/routes\/[-\d]+\/conditions/.test(u)) {
    summary.condPosts.push({ at: new Date().toISOString(), url: u, body: r.request().postData(), status: r.status() })
    fs.writeFileSync(path.join(OUT, 'cond-posts.json'), JSON.stringify(summary.condPosts, null, 2))
  }
  if (m === 'DELETE' && /\/conditions/.test(u)) {
    summary.delConds.push({ at: new Date().toISOString(), url: u, status: r.status() })
    fs.writeFileSync(path.join(OUT, 'cond-deletes.json'), JSON.stringify(summary.delConds, null, 2))
  }
  if (m === 'POST' && /bulk-publish/.test(u)) {
    summary.publishPosts = summary.publishPosts || []
    summary.publishPosts.push({ at: new Date().toISOString(), url: u, body: r.request().postData(), status: r.status() })
    fs.writeFileSync(path.join(OUT, 'publish-posts.json'), JSON.stringify(summary.publishPosts, null, 2))
  }
})
page.setDefaultTimeout(15000)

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
const listRoutes = async () => (await apiGet(page, '/v1/routes')).data || []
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
const gwLoadedLines = () => fs.existsSync(GWLOG) ? fs.readFileSync(GWLOG, 'utf8').split('\n').filter((l) => l.includes('Config loaded')) : []
const auditSince = () => psql(`select id||'|'||action||'|'||substr(args_json,1,300) from audit_log where id > ${AUDIT_BASE} order by id`)

let logins = 0
async function login() {
  logins++
  await page.goto(`${BASE}/login`, { waitUntil: 'networkidle' })
  const inputs = page.locator('.el-input__inner')
  await inputs.nth(0).fill('admin')
  await page.locator('input[type="password"]').fill('admin123')
  await page.locator('.submit-btn').click()
  await page.waitForURL('**/v2/routes/topology', { timeout: 20000 })
  await page.waitForSelector('[data-testid="topo-node-gateway"]', { timeout: 30000 })
  await sleep(1500)
}
async function ensureTopology() {
  if (!page.url().includes('/v2/routes/topology')) {
    summary.notes.push(`kicked to ${page.url()} at ${new Date().toISOString()} → re-login`)
    await login()
  }
}
async function openCreate(kind) {
  if (kind === 'DOMAIN') await page.locator('[data-testid="rt-create"]').click()
  else if (kind === 'RULE') await page.locator('[data-testid="rt-create-rule"]').click()
  else await page.locator('[data-testid="rt-create-service"]').click()
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 8000 })
  await sleep(500)
}
async function closeCreate() {
  const btn = page.locator('[data-testid="rcd-cancel"]')
  if (await btn.count()) await btn.click()
  await sleep(600)
}
async function uiCreate(kind, fields, shotName) {
  await openCreate(kind)
  for (const [tid, val] of Object.entries(fields)) {
    await page.locator(`[data-testid="${tid}"]`).fill(val)
    await sleep(200)
  }
  if (shotName) await shot(shotName)
  await page.locator('[data-testid="rcd-submit"]').click()
  await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 15000 })
  await sleep(2200)
  await ensureTopology()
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
    const vis = await page.evaluate(() => { const a = document.querySelector('[data-testid="rt-overview-actions"]'); return !!a && a.offsetParent !== null }).catch(() => false)
    if (vis) return true
    await page.locator('[data-testid="rt-tab-overview"]').click(); await sleep(900)
  }
  return false
}
const ensureFiltersOpen = async () => {
  for (let i = 0; i < 3; i++) {
    const vis = await page.evaluate(() => { const p = document.querySelector('[data-testid="rt-filter-panel"]'); return !!p && p.offsetParent !== null }).catch(() => false)
    if (vis) return true
    await page.locator('[data-testid="rt-tab-filters"]').click(); await sleep(900)
  }
  return false
}
async function actConfirmDanger(key) {
  await page.locator(`[data-testid="rt-act-${key}"]`).click()
  await page.waitForSelector('.fc-confirm-dialog', { timeout: 8000 })
  await page.locator('.fc-confirm-dialog .el-button').last().click()
  await sleep(1800)
}
async function dragConnect(srcKey, tgtKey, shotName) {
  await ensureTopology()
  const portBox = await page.locator(`[data-testid="topo-port-out-${srcKey}"]`).boundingBox().catch(() => null)
  const tgtBox0 = await page.locator(`[data-testid="topo-node-${tgtKey}"]`).boundingBox().catch(() => null)
  if (!portBox || !tgtBox0) return { ran: false, reason: `box missing port=${!!portBox} tgt=${!!tgtBox0}` }
  await page.mouse.move(portBox.x + portBox.width / 2, portBox.y + portBox.height / 2)
  await page.mouse.down()
  await sleep(300)
  let connected = false
  for (let i = 0; i < 60 && !connected; i++) {
    const bb = await page.locator(`[data-testid="topo-node-${tgtKey}"]`).boundingBox().catch(() => null)
    if (!bb) break
    await page.mouse.move(bb.x + bb.width / 2, bb.y + bb.height / 2, { steps: 3 })
    await sleep(150)
    connected = await page.evaluate((k) => {
      const el = document.querySelector(`[data-testid="topo-node-${k}"]`)
      return !!(el && el.classList.contains('is-connect-target'))
    }, tgtKey).catch(() => false)
  }
  const postsBefore = summary.condPosts.length
  await page.mouse.up()
  await sleep(2000)
  const warn = (await page.locator('.el-message--warning').textContent().catch(() => '')) || ''
  const posts = summary.condPosts.slice(postsBefore)
  if (shotName) await shot(shotName)
  return { ran: true, hoverLit: connected, warnToast: warn.trim(), posts }
}

// ══════════ P0：登录 + 基线 ══════════
await login()
const baseCounts = {
  route: psql('select count(*) from gw_route where is_deleted=0'),
  cond: psql('select count(*) from gw_route_condition'),
  binding: psql('select count(*) from gw_route_plugin_binding where is_deleted=0'),
  auditMax: psql('select max(id) from audit_log')
}
ckpt('P0-baseline', { ok: true, detail: JSON.stringify(baseCounts) + '（audit max 期望 717）' })
await shot('00-topology-baseline.png')

// ══════════ P1：UI 弹窗创建夹具（一等字段）══════════
await uiCreate('SERVICE', { 'rcd-upstream': 'http://127.0.0.1:19099', 'rcd-name': 'e2e_blc4_svc_np' }, '01-ui-service-dialog.png')
const svcNp = (await listRoutes()).find((x) => x.route_name === 'e2e_blc4_svc_np')
ckpt('step01-svc-np', { ok: !!svcNp, detail: `id=${svcNp?.id} type=${svcNp?.route_type} path=${svcNp?.path ?? 'null'}（无 path 服务）` })
await uiCreate('RULE', { 'rcd-path': '/e2e/blc4/**' }, '01-ui-dispatch-dialog.png')
const disp = (await listRoutes()).find((x) => x.path === '/e2e/blc4/**')
ckpt('step01-disp', { ok: !!disp, detail: `id=${disp?.id} path=${disp?.path}` })
await uiCreate('RULE', { 'rcd-path': '/e2e/blc4/rule/**' }, '01-ui-rule-dialog.png')
const rule = (await listRoutes()).find((x) => x.path === '/e2e/blc4/rule/**')
ckpt('step01-rule', { ok: !!rule, detail: `id=${rule?.id} path=${rule?.path}` })
await uiCreate('SERVICE', { 'rcd-upstream': 'http://127.0.0.1:19098', 'rcd-name': 'e2e_blc4_svc_pub' })
const svcPub = (await listRoutes()).find((x) => x.route_name === 'e2e_blc4_svc_pub')
await uiCreate('SERVICE', { 'rcd-upstream': 'http://127.0.0.1:19097', 'rcd-name': 'e2e_blc4_svc_off' })
const svcOff = (await listRoutes()).find((x) => x.route_name === 'e2e_blc4_svc_off')
ckpt('step01-fixtures', { ok: !!svcPub && !!svcOff, detail: `svc_pub=${svcPub?.id} svc_off=${svcOff?.id}` })
await shot('01-created-canvas.png')
// 状态夹具：svc_pub → PUBLISHED；svc_off → PUBLISHED → OFFLINE（API 状态操作，节点已在画布）
const pub1 = await apiSend(page, 'POST', '/v1/routes/bulk-publish', { ids: [svcPub.id] })
const pub2 = await apiSend(page, 'POST', '/v1/routes/bulk-publish', { ids: [svcOff.id] })
const off1 = await apiSend(page, 'POST', `/v1/routes/${svcOff.id}/offline`)
await sleep(1500)
ckpt('step01-status', { ok: pub1.code === 0 && pub2.code === 0 && off1.code === 0, detail: `svc_pub→PUBLISHED code=${pub1.code}; svc_off→PUBLISHED=${pub2.code}→OFFLINE=${off1.code}` })

const dispKey = `dispatch-${disp.id}`, ruleKey = `dispatch-${rule.id}`, svcNpKey = `backend-${svcNp.id}`
const svcPubKey = `backend-${svcPub.id}`, svcOffKey = `backend-${svcOff.id}`, domainKey = 'dispatch--100'

// ══════════ P2：V5 四场景拖线 ══════════
// D1 分发绑子（DOMAIN→RULE，目标有 path → 取目标前缀）＝ 生命周期步2
const d1 = await dragConnect(dispKey, ruleKey, '02-bind-dispatch-to-rule.png')
const d1Conds = svcNp && rule ? await getConds(disp.id) : []
const d1Row = d1Conds.find((c) => String(c.target_route_id) === String(rule.id))
fs.writeFileSync(path.join(OUT, '02-bind-d1.json'), JSON.stringify({ drag: d1, conds: d1Conds, row: d1Row }, null, 2))
ckpt('D1-dispatch-to-rule', { ok: !!d1Row, detail: `hover=${d1.hoverLit} toast=${JSON.stringify(d1.warnToast)} POST=${JSON.stringify(d1.posts.map(p => p.body))} DBrow=${JSON.stringify(d1Row || null)}` })
await sleep(1200)
// D2 场景 a：RULE（有 path）→ 无 path 服务 → 期望继承源前缀 /e2e/blc4/rule
const d2 = await dragConnect(ruleKey, svcNpKey, '01a-drag-rule-to-service.png')
const d2Conds = await getConds(rule.id)
const d2Row = d2Conds.find((c) => String(c.target_route_id) === String(svcNp.id))
fs.writeFileSync(path.join(OUT, '01a-scenario-a.json'), JSON.stringify({ drag: d2, conds: d2Conds, row: d2Row }, null, 2))
ckpt('D2-rule-to-service', { ok: !!d2Row && d2Row.condition_key === '/e2e/blc4/rule', detail: `hover=${d2.hoverLit} toast=${JSON.stringify(d2.warnToast)} POST=${JSON.stringify(d2.posts.map(p => p.body))} DBrow=${JSON.stringify(d2Row || null)}` })
await sleep(1200)
// D3 场景 b：DISPATCH → 无 path 服务 → 期望继承源前缀 /e2e/blc4
const d3 = await dragConnect(dispKey, svcNpKey, '01b-drag-dispatch-to-service.png')
const d3Conds = await getConds(disp.id)
const d3Row = d3Conds.find((c) => String(c.target_route_id) === String(svcNp.id))
fs.writeFileSync(path.join(OUT, '01b-scenario-b.json'), JSON.stringify({ drag: d3, conds: d3Conds, row: d3Row }, null, 2))
ckpt('D3-dispatch-to-service', { ok: !!d3Row && d3Row.condition_key === '/e2e/blc4', detail: `hover=${d3.hoverLit} toast=${JSON.stringify(d3.warnToast)} POST=${JSON.stringify(d3.posts.map(p => p.body))} DBrow=${JSON.stringify(d3Row || null)}` })
await sleep(1200)
// D4 场景 c：/** 域名节点 → 无 path 服务（双端无具体路径）→ 期望警示 toast + 0 POST
const d4 = await dragConnect(domainKey, svcNpKey, '01c-drag-no-path-reject.png')
fs.writeFileSync(path.join(OUT, '01c-scenario-c.json'), JSON.stringify({ drag: d4 }, null, 2))
const rejected = d4.posts.length === 0 && /请先通过路径节点|匹配路径/.test(d4.warnToast)
ckpt('D4-no-path-reject', { ok: rejected, info: !d4.ran, detail: `hover=${d4.hoverLit} toast=${JSON.stringify(d4.warnToast)} POST数=${d4.posts.length}（期望 0 + 警示） ran=${d4.ran}` })
await sleep(1200)
// D5 场景 d1：DISPATCH → PUBLISHED 无 path 服务
const d5 = await dragConnect(dispKey, svcPubKey, '01d-drag-to-published.png')
const d5Conds = await getConds(disp.id)
const d5Row = d5Conds.find((c) => String(c.target_route_id) === String(svcPub.id))
fs.writeFileSync(path.join(OUT, '01d-scenario-d-published.json'), JSON.stringify({ drag: d5, conds: d5Conds, row: d5Row }, null, 2))
ckpt('D5-to-published', { ok: !!d5Row && d5Row.condition_key === '/e2e/blc4', detail: `hover=${d5.hoverLit} toast=${JSON.stringify(d5.warnToast)} POST=${JSON.stringify(d5.posts.map(p => p.body))} DBrow=${JSON.stringify(d5Row || null)}` })
await sleep(1200)
// D6 场景 d2：DISPATCH → OFFLINE 无 path 服务
const d6 = await dragConnect(dispKey, svcOffKey, '01e-drag-to-offline.png')
const d6Conds = await getConds(disp.id)
const d6Row = d6Conds.find((c) => String(c.target_route_id) === String(svcOff.id))
fs.writeFileSync(path.join(OUT, '01e-scenario-d-offline.json'), JSON.stringify({ drag: d6, conds: d6Conds, row: d6Row }, null, 2))
ckpt('D6-to-offline', { ok: !!d6Row && d6Row.condition_key === '/e2e/blc4', detail: `hover=${d6.hoverLit} toast=${JSON.stringify(d6.warnToast)} POST=${JSON.stringify(d6.posts.map(p => p.body))} DBrow=${JSON.stringify(d6Row || null)}` })

// ══════════ P3：V4 条件编辑器现状 + 悬停 × 删边 ══════════
{
  await ensureTopology()
  const labels = await page.locator('[data-testid^="topo-edge-label-"]').all()
  // 点连线本体（避开中点 ×）：取边 boundingBox 左上 20% 处点击
  let edgeClicked = false, dialogsAfter = -1
  const edgeEl = page.locator('[data-testid^="topo-edge-"]:not([data-testid*="del"])').first()
  if (await edgeEl.count()) {
    const bb = await edgeEl.boundingBox().catch(() => null)
    if (bb) { await page.mouse.click(bb.x + bb.width * 0.2, bb.y + bb.height * 0.5); edgeClicked = true; await sleep(1200) }
  }
  dialogsAfter = await page.locator('[data-testid="rfp-dialog"]:visible, .fc-confirm-dialog:visible, [data-testid="rcd-dialog"]:visible').count()
  const tabs = await page.evaluate(() => Array.from(document.querySelectorAll('[data-testid^="rt-tab-"]')).map((e) => e.getAttribute('data-testid')))
  await shot('02-condition-editor.png')
  ckpt('V4-edge-click', { ok: true, info: true, detail: `edgeLabels=${labels.length} edgeClicked=${edgeClicked} dialogsAfter=${dialogsAfter}（0=无编辑器弹出） tabs=${JSON.stringify(tabs)}` })
}
{
  // 悬停 × 删边（disp→svc_off 的 D6 边）：hover 边 → × 出现 → 点击 → 无确认直接删
  await ensureTopology()
  const delTid = `topo-edge-del-${disp.id}-${svcOff.id}`
  const edgeSel = `[data-testid="topo-edge-${disp.id}-${svcOff.id}"]`
  const edgeBox = await page.locator(edgeSel).boundingBox().catch(() => null)
  if (edgeBox) {
    await page.mouse.move(edgeBox.x + edgeBox.width / 2, edgeBox.y + edgeBox.height / 2)
    await sleep(900)
    const xVisible = await page.locator(`[data-testid="${delTid}"]`).isVisible().catch(() => false)
    await shot('02-edge-del-hover.png')
    const delsBefore = summary.delConds.length
    await page.locator(`[data-testid="${delTid}"]`).click({ force: true }).catch(() => {})
    await sleep(1500)
    const confirmShown = await page.locator('.fc-confirm-dialog:visible').count()
    const dels = summary.delConds.slice(delsBefore)
    const condsAfter = await getConds(disp.id)
    const rowGone = !condsAfter.find((c) => String(c.target_route_id) === String(svcOff.id))
    await shot('02-edge-del-after.png')
    ckpt('V4-hover-x-delete', { ok: rowGone, detail: `xVisible=${xVisible} confirmShown=${confirmShown}（期望 0=无确认） DELETE=${JSON.stringify(dels.map(d => d.status))} rowGone=${rowGone}` })
  } else ckpt('V4-hover-x-delete', { ok: false, detail: `edge box not found: ${edgeSel}` })
}

// ══════════ P4：SCG 谓词/过滤行（生命周期步3，UI 过滤器面板）══════════
await selectNode(ruleKey)
if (!(await ensureFiltersOpen())) throw new Error('filters section never opened')
await page.locator('[data-testid="rfp-pred-add"]').first().click({ timeout: 8000 })
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
const predField = page.locator('[data-testid="rfp-dialog"] .rfp-field').nth(1)
const predInput = predField.locator('.el-input__inner').first()
if (await predInput.count()) await predInput.fill('GET')
else { await predField.locator('.fc-select__trigger, .el-select').first().click(); await sleep(400); await page.locator('.el-select-dropdown__item:has-text("GET"), .fc-option:has-text("GET")').first().click() }
await sleep(400)
await page.locator('[data-testid="rfp-save"]').click(); await sleep(1500)
await page.locator('[data-testid="rfp-add"]').click()
await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 })
await page.locator('[data-testid="rfp-save"]').click(); await sleep(1500)
await ensureTopology()
await shot('04-scg-rows.png')
const scgRoute = (await listRoutes()).find((x) => String(x.id) === String(rule.id))
ckpt('step03-scg-rows', { ok: !!(scgRoute?.predicates?.length || scgRoute?.filters?.length), detail: `predicates=${JSON.stringify(scgRoute?.predicates)} filters=${JSON.stringify(scgRoute?.filters)}` })

// ══════════ P5：V3 发布描述抽查 + 生命周期步4 发布 ══════════
{
  await ensureTopology()
  await selectNode(dispKey, '草稿')
  await ensureOverviewOpen()
  await page.locator('[data-testid="rt-act-quickPublish"]').click()
  await page.waitForSelector('[data-testid="rt-publish-desc"]', { state: 'visible', timeout: 8000 })
  await sleep(800)
  const label = ((await page.locator('.rt-pub-label').textContent().catch(() => '')) || '').trim()
  const descEl = page.locator('[data-testid="rt-publish-desc"]')
  const DESC = 'R4-BL-C 发布描述防回归抽查：主验 V5 拖线落点，兼生命周期发布步。2026-12-16'
  await descEl.fill(DESC)
  await sleep(400)
  const counter = ((await page.locator('.el-input__count').filter({ hasText: '/ 200' }).first().textContent().catch(() => '')) || '').replace(/\s+/g, ' ').trim()
  await shot('03-publish-desc.png')
  await page.locator('[data-testid="rt-publish-confirm"]').click()
  await sleep(3500)
  await ensureTopology()
  await shot('03b-published.png')
  const pubPosts = summary.publishPosts || []
  const pubBody = pubPosts.length ? pubPosts[pubPosts.length - 1].body : ''
  let descInBody = false
  try { descInBody = pubBody.includes(JSON.stringify(DESC).slice(1, -1)) } catch { /* noop */ }
  const logLines = gwLoadedLines()
  const lastLog = logLines[logLines.length - 1] || ''
  fs.writeFileSync(path.join(OUT, '03-publish-log.txt'), lastLog)
  ckpt('step04-publish', { ok: descInBody, info: !pubBody, detail: `label=${JSON.stringify(label)} counter=${counter} descLen=${DESC.length} descInBody=${descInBody} pubBody=${pubBody.slice(0, 260)} gwLog=${lastLog.slice(0, 220)}` })
}
// ══════════ P6：API 树核对（生命周期步5）══════════
{
  const tree = await apiGet(page, `/v1/routes/${disp.id}/decision-tree`).catch((e) => ({ err: String(e) }))
  const rt = (await listRoutes()).filter((x) => /e2e_blc4|\/e2e\/blc4/.test(x.route_name + (x.path || '')))
  fs.writeFileSync(path.join(OUT, '05-api-tree.json'), JSON.stringify({ tree: tree.data ?? tree, myRoutes: rt }, null, 2))
  ckpt('step05-api-tree', { ok: !!tree.data, detail: `disp tree children=${tree.data?.children?.length ?? 'n/a'}; myRoutes=${rt.map(r => `${r.route_name}:${r.route_status || r.status}`).join(', ')}` })
}

// ══════════ P7：负例（生命周期步7）══════════
{
  await ensureTopology()
  await openCreate('SERVICE')
  await page.locator('[data-testid="rcd-upstream"]').fill('http://127.0.0.1:19096')
  await page.locator('[data-testid="rcd-name"]').fill('user_service')
  await sleep(300)
  await page.locator('[data-testid="rcd-submit"]').click()
  await sleep(1200)
  const err = ((await page.locator('[data-testid="rcd-create-error"]').textContent().catch(() => '')) || '').trim()
  await shot('06-dup-name.png')
  fs.writeFileSync(path.join(OUT, '06-dup-name.json'), JSON.stringify({ error: err }, null, 2))
  await closeCreate()
  ckpt('step07-dup-name', { ok: /已存在/.test(err), detail: `UI error=${JSON.stringify(err)}` })
  const bad = await apiSend(page, 'POST', '/v1/routes', { route_name: 'e2e_blc4_badhost', route_type: 'DISPATCH', host: 'bad_host!' })
  fs.writeFileSync(path.join(OUT, '07-bad-host-api.json'), JSON.stringify(bad, null, 2))
  ckpt('step07-bad-host', { ok: bad.code === 10100, detail: `API code=${bad.code} msg=${bad.message} errors=${JSON.stringify(bad.data || bad.message).slice(0, 200)}` })
}

// ══════════ P8：下线+删除（生命周期步6）+ 清场 ══════════
{
  await ensureTopology()
  // disp 已发布 → UI 下线 → UI 删除
  await selectNode(dispKey, '已发布')
  await ensureOverviewOpen()
  await actConfirmDanger('offline')
  await selectNode(dispKey, '已下线')
  await ensureOverviewOpen()
  await actConfirmDanger('delete')
  await sleep(6500)
  await ensureTopology()
  await shot('08-offline-delete.png')
  const stillThere = (await listRoutes()).find((x) => String(x.id) === String(disp.id))
  ckpt('step06-disp-offline-delete', { ok: !stillThere, detail: `disp UI 下线+删除后存在=${!!stillThere}` })
  // 其余 API 清场
  const rest = [rule, svcNp, svcPub, svcOff]
  for (const r of rest) {
    let cur = (await listRoutes()).find((x) => String(x.id) === String(r.id))
    if (!cur) continue
    if (cur.route_status === 'PUBLISHED' || cur.status === 'PUBLISHED') { await apiSend(page, 'POST', `/v1/routes/${r.id}/offline`); await sleep(700) }
    const del = await apiSend(page, 'DELETE', `/v1/routes/${r.id}`)
    ckpt(`cleanup-${r.route_name}`, { ok: del.code === 0 || del.status === 200, detail: `DELETE code=${del.code} status=${del.status}` })
    await sleep(400)
  }
  const left = (await listRoutes()).filter((x) => /e2e_blc4|\/e2e\/blc4/.test(x.route_name + (x.path || '')))
  ckpt('cleanup-leftover', { ok: left.length === 0, detail: `e2e_blc4 leftover=${left.length}: ${left.map(r => r.route_name).join(',')}` })
}
const afterCounts = {
  route: psql('select count(*) from gw_route where is_deleted=0'),
  cond: psql('select count(*) from gw_route_condition'),
  binding: psql('select count(*) from gw_route_plugin_binding where is_deleted=0'),
  auditMax: psql('select max(id) from audit_log')
}
ckpt('P8-after', { ok: true, info: true, detail: JSON.stringify(afterCounts) })
fs.writeFileSync(path.join(OUT, 'audit-rows.txt'), auditSince())
fs.writeFileSync(path.join(OUT, 'summary.json'), JSON.stringify({ baseCounts, afterCounts, logins, consoleErrors: summary.consoleErrors, httpAbnormal: summary.httpAbnormal, condPosts: summary.condPosts.length, delConds: summary.delConds.length, publishPosts: summary.publishPosts || [], notes: summary.notes }, null, 2))
console.log(`DONE logins=${logins} consoleErr=${summary.consoleErrors.length} httpAbnormal=${summary.httpAbnormal.length} condPosts=${summary.condPosts.length}`)
await browser.close()
