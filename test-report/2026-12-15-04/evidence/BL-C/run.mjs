// BL-C 路由配置与发布 回归脚本 v3（HEAD ca2b16e，2026-12-15）
// v3 修正：decision-tree 响应 = 信封 {code,data}（children 在 data 里）；
// 发布钮 testid = rt-act-quickPublish（不是 rt-act-publish）；过滤器分栏默认展开
// （aria-expanded 才点击）；删除流程按状态先下线；清理先删子后删父；启动先扫残留。
// 基线事实：live gw_route(is_deleted=0) = 10 / conditions = 8；10 条 e2e 遗留已软删。
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = require('playwright');
import fs from 'fs';

const OUT = '/tmp/gw4j-regress/BL-C';
const BASE = 'http://localhost:9302';
const logf = fs.createWriteStream(OUT + '/run.log', { flags: 'a' });
const log = (...a) => { const s = a.join(' '); console.log(s); logf.write(s + '\n'); };
const S = { steps: {}, console: [], http4xx: [], loginAttempts: 0, notes: [] };

const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext({ viewport: { width: 1600, height: 1000 } });
const page = await ctx.newPage();
page.setDefaultTimeout(20000);
page.on('console', (m) => { if (m.type() === 'error') S.console.push(m.text().slice(0, 300)); });
page.on('response', (r) => {
  if (r.status() >= 400) S.http4xx.push(`${r.status()} ${r.request().method()} ${r.url().slice(0, 140)}`);
});
page.on('pageerror', (e) => S.console.push('PAGEERROR: ' + String(e).slice(0, 300)));

const shot = (name) => page.screenshot({ path: `${OUT}/${name}.png` });
const dump = (name, obj) => fs.writeFileSync(`${OUT}/${name}.json`, JSON.stringify(obj, null, 2));

// 网关日志「Config loaded」捕获基线（发布生效证据用）
const GW_LOG = '/tmp/gw4j-stack/gateway-9300.log';
const gwLogLines = () => { try { return fs.readFileSync(GW_LOG, 'utf8').split('\n'); } catch { return []; } };
const gwStart = gwLogLines().length;
function capturePublishLog() {
  const lines = gwLogLines().slice(gwStart).filter((l) => l.includes('Config loaded') || l.includes('Config change push applied'));
  fs.writeFileSync(OUT + '/publish-log.txt', lines.join('\n') + '\n');
  return lines;
}

/** 页内 fetch：带 token，返回 {status, body}；body 为裸 DTO 或失败信封 */
async function api(path, method = 'GET', body) {
  return page.evaluate(async ({ path, method, body }) => {
    const t = localStorage.getItem('gw4j_token');
    const res = await fetch(path, {
      method,
      headers: { 'Content-Type': 'application/json', ...(t ? { Authorization: `Bearer ${t}` } : {}) },
      body: body ? JSON.stringify(body) : undefined
    });
    let j = null;
    try { j = await res.json(); } catch { /* empty */ }
    return { status: res.status, body: j };
  }, { path, method, body });
}
const bizOk = (r) => r.status < 300 && !(r.body && typeof r.body.code === 'number' && r.body.code !== 0);
const bizErr = (r) => (r.body && (r.body.code ?? '') + ':' + (r.body.message ?? '')) || ('HTTP ' + r.status);

/** 从 /v1/routes 树里找路由（含 children 递归） */
async function findRoute(name, id) {
  const r = await api('/v1/routes');
  if (!bizOk(r)) return { found: false, why: bizErr(r) };
  const flat = [];
  const walk = (list) => { for (const n of list || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(r.body);
  const hit = flat.find((n) => (id ? String(n.id) === String(id) : n.route_name === name));
  return { found: !!hit, node: hit, total: flat.length };
}

async function confirmDialog(timeout = 8000) {
  const dlg = page.locator('.fc-confirm-dialog');
  await dlg.waitFor({ state: 'visible', timeout });
  await dlg.locator('button.el-button--danger, button.el-button--primary').last().click();
  await dlg.waitFor({ state: 'hidden', timeout: 10000 }).catch(() => {});
}

async function toastText() {
  return page.locator('.el-message').last().textContent().catch(() => '');
}

/** data-testid 落在原生 input 上（EP 透传）；若落在容器则找内部 input */
async function fillInput(testid, value) {
  const el = page.locator(`[data-testid="${testid}"]`).first();
  const tag = await el.evaluate((e) => e.tagName.toLowerCase());
  if (tag === 'input' || tag === 'textarea') await el.fill(value);
  else await el.locator('input, textarea').first().fill(value);
}

/** 打开创建窗体前清残留（Escape + 取消钮），防止上层弹窗挡住 palette 点击 */
async function clearStuckDialogs() {
  for (let i = 0; i < 2; i++) {
    const dlg = page.locator('[data-testid="rcd-dialog"]');
    if ((await dlg.count()) > 0 && (await dlg.first().isVisible().catch(() => false))) {
      await page.keyboard.press('Escape').catch(() => {});
      await page.waitForTimeout(400);
      if (await page.locator('[data-testid="rcd-cancel"]').isVisible().catch(() => false)) {
        await page.click('[data-testid="rcd-cancel"]').catch(() => {});
      }
      await page.waitForTimeout(600);
    }
    const cd = page.locator('.fc-confirm-dialog');
    if ((await cd.count()) > 0 && (await cd.first().isVisible().catch(() => false))) {
      await page.keyboard.press('Escape').catch(() => {});
      await page.waitForTimeout(400);
    }
  }
}

async function openCreate(kind) {
  await clearStuckDialogs();
  await page.click(`[data-testid="${kind}"]`);
  await page.waitForSelector('[data-testid="rcd-dialog"]', { timeout: 10000 });
  await page.waitForTimeout(300);
}
async function closeCreate() {
  if (await page.locator('[data-testid="rcd-cancel"]').isVisible().catch(() => false)) {
    await page.click('[data-testid="rcd-cancel"]').catch(() => {});
  }
  await page.waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout: 8000 }).catch(() => {});
}
/** 提交创建窗体并等待关闭；失败时捕获 rcd-create-error */
async function submitCreate(timeout = 15000) {
  let postResp = null;
  const once = (r) => {
    if (r.url().includes('/v1/routes') && r.request().method() === 'POST' && !r.url().includes('conditions')) {
      postResp = { url: r.url().slice(0, 80), status: r.status() };
      r.text().then((t) => { postResp.body = t.slice(0, 400); }).catch(() => {});
    }
  };
  page.on('response', once);
  await page.click('[data-testid="rcd-submit"]');
  const closed = await page
    .waitForSelector('[data-testid="rcd-dialog"]', { state: 'hidden', timeout })
    .then(() => true)
    .catch(() => false);
  await page.waitForTimeout(800);
  page.off('response', once);
  const err = closed ? null : await page.locator('[data-testid="rcd-create-error"]').textContent().catch(() => null);
  return { closed, err: (err || '').trim(), postResp };
}

// ── 登录（一个 context 贯穿；限流 10/min → 间隔 ≥8s）────────────────────────
await page.goto(BASE + '/v2/routes/topology');
await page.waitForTimeout(1500);
for (let i = 0; i < 4; i++) {
  if (!page.url().includes('/login')) break;
  S.loginAttempts++;
  await page.waitForTimeout(8500);
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForTimeout(3500);
  if (page.url().includes('/login')) continue;
  await page.goto(BASE + '/v2/routes/topology');
  await page.waitForTimeout(1500);
}
try {
  await page.waitForSelector('.topo-node', { timeout: 25000 });
  S.steps.login = { ok: true, attempts: S.loginAttempts };
  log('[login] ok attempts=' + S.loginAttempts);
} catch (e) {
  S.steps.login = { ok: false, err: String(e).slice(0, 200), url: page.url() };
  log('[login] FAIL ' + e);
  await shot('00-login-FAIL'); dump('00-login-state', S);
  logf.end(); await browser.close(); process.exit(1);
}

const beforeTree = await api('/v1/routes');
S.routesBefore = bizOk(beforeTree) ? beforeTree.body.length : null;
log('[baseline] api tree top-level routes=' + S.routesBefore);

// ── 启动扫残留：清掉上一轮失败遗留的本线路由（先下线再删，子在前）────────────
S.preClean = [];
try {
  const flat0 = [];
  const walk0 = (l) => { for (const n of l || []) { flat0.push(n); if (n.children?.length) walk0(n.children); } };
  walk0(bizOk(beforeTree) ? beforeTree.body : []);
  const mine = flat0.filter((n) => /e2e_blc|e2e blc|e2e_blc_probe/.test(n.route_name));
  const backends = mine.filter((n) => n.route_type === 'BACKEND');
  const others = mine.filter((n) => n.route_type !== 'BACKEND');
  for (const n of [...others, ...backends]) {
    const id = String(n.id);
    if (n.status === 'PUBLISHED') await api(`/v1/routes/${id}/offline`, 'POST');
    const d = await api(`/v1/routes/${id}`, 'DELETE');
    S.preClean.push({ name: n.route_name, id, deleted: bizOk(d), err: bizOk(d) ? null : bizErr(d) });
  }
  log('[preClean] ' + JSON.stringify(S.preClean));
} catch (e) { log('[preClean] ERR ' + e); }

// ══ Step 1: 新建路由窗体 host/path 字段 ═══════════════════════════════════════
try {
  await openCreate('rt-create'); // 域名
  const hostVisible = await page.locator('[data-testid="rcd-host"]').isVisible();
  const title1 = await page.locator('.el-dialog__title, .fc-dialog__title').first().textContent().catch(() => '');
  await shot('01-create-dialog');
  await closeCreate();
  await openCreate('rt-create-rule'); // 路径
  const pathVisible = await page.locator('[data-testid="rcd-path"]').isVisible();
  const title2 = await page.locator('.el-dialog__title, .fc-dialog__title').first().textContent().catch(() => '');
  await shot('01b-create-rule-dialog');
  S.steps.s1 = { ok: hostVisible && pathVisible, hostField: hostVisible, pathField: pathVisible, titleDomain: (title1 || '').trim(), titleRule: (title2 || '').trim() };
  log('[s1] ' + JSON.stringify(S.steps.s1));
  await closeCreate();
} catch (e) { S.steps.s1 = { ok: false, err: String(e).slice(0, 200) }; await shot('01-create-dialog-FAIL'); log('[s1] FAIL ' + e); await closeCreate(); }

// ══ Step 2: 新建服务节点路由 e2e_blc_backend ══════════════════════════════════
try {
  await openCreate('rt-create-service');
  await fillInput('rcd-upstream', 'http://127.0.0.1:19099');
  await fillInput('rcd-name', 'e2e_blc_backend');
  await shot('02-create-service-fill');
  const sub = await submitCreate();
  const f = await findRoute('e2e_blc_backend');
  let onCanvas = false;
  if (f.found) {
    S.backendId = String(f.node.id);
    await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
    await page.waitForTimeout(800);
    onCanvas = await page.locator(`[data-testid="topo-node-backend-${S.backendId}"]`).isVisible().catch(() => false);
  }
  await shot('02-backend-node');
  S.steps.s2 = { ok: f.found && onCanvas, id: S.backendId || null, submitClosed: sub.closed, submitErr: sub.err, onCanvas,
    node: f.found ? { name: f.node.route_name, path: f.node.path, host: f.node.host, status: f.node.status, upstream: f.node.upstream_url } : null };
  log('[s2] ' + JSON.stringify(S.steps.s2));
} catch (e) { S.steps.s2 = { ok: false, err: String(e).slice(0, 200) }; await shot('02-backend-node-FAIL'); log('[s2] FAIL ' + e); }

// ══ Step 3: 新建分发路由 + 绑 backend（条件 /e2e/blc/）════════════════════════
try {
  await openCreate('rt-create-rule');
  await fillInput('rcd-path', '/e2e/blc/**');
  const sub = await submitCreate();
  const f = await findRoute('/e2e/blc/**');
  if (!f.found) throw new Error('dispatch not in tree after create: ' + sub.err);
  S.dispatchId = String(f.node.id);
  // 选中 dispatch 节点，等 add 按钮出现
  await page.click(`[data-testid="topo-node-dispatch-${S.dispatchId}"]`);
  await page.waitForTimeout(600);
  const addBtnVisible = await page.locator(`[data-testid="topo-node-add-dispatch-${S.dispatchId}"]`).isVisible().catch(() => false);
  // 3a UI 拖线连到 backend（port-out → backend 节点中心）
  let dragConnect = { attempted: false };
  const port = page.locator(`[data-testid="topo-port-out-dispatch-${S.dispatchId}"]`);
  const tgt = page.locator(`[data-testid="topo-node-backend-${S.backendId}"]`);
  if (await port.isVisible().catch(() => false) && await tgt.isVisible().catch(() => false)) {
    dragConnect.attempted = true;
    const pb = await port.boundingBox(); const tb = await tgt.boundingBox();
    await page.mouse.move(pb.x + pb.width / 2, pb.y + pb.height / 2);
    await page.mouse.down();
    const steps = 10;
    for (let i = 1; i <= steps; i++) {
      await page.mouse.move(pb.x + ((tb.x + tb.width / 2 - pb.x) * i) / steps, pb.y + ((tb.y + tb.height / 2 - pb.y) * i) / steps);
      await page.waitForTimeout(120);
    }
    await page.mouse.up();
    await page.waitForTimeout(2000);
  }
  // 3b 读条件现状（decision-tree：信封 {code,data}，children 在 data 里）
  const dtRead = async (id) => {
    const r = await api(`/v1/v2/routes/${id}/decision-tree`).catch(() => null);
    const payload = r && bizOk(r) ? (r.body?.data ?? r.body) : null;
    return Array.isArray(payload?.children) ? payload.children : [];
  };
  const condList = (await dtRead(S.dispatchId)).map((b) => ({ target_route_id: b.target_route_id, priority: b.priority, condition: b.condition }));
  const edgeAfterDrag = await page.locator(`[data-testid="topo-edge-${S.dispatchId}-${S.backendId}"]`).isVisible().catch(() => false);
  // 3c 若拖线产出 '/' 条件 → UI 悬停 × 断开，再 API 加任务要求的前缀条件
  let uiDisconnect = { attempted: false };
  const slashCond = condList.find((c) => String(c.target_route_id) === S.backendId && c.condition?.condition_value === '/');
  if (slashCond) {
    const del = page.locator(`[data-testid="topo-edge-del-${S.dispatchId}-${S.backendId}"]`);
    const bb = await del.boundingBox().catch(() => null);
    if (bb) {
      uiDisconnect.attempted = true;
      await page.mouse.move(bb.x + bb.width / 2, bb.y + bb.height / 2);
      await page.waitForTimeout(400);
      await page.mouse.click(bb.x + bb.width / 2, bb.y + bb.height / 2);
      await page.waitForTimeout(1500);
    }
  }
  // 3d API 加 PATH CONTAINS /e2e/blc/（UI 无条件行编辑器：EdgeRuleDialog 组件已成孤儿，见报告）
  const maxPri = condList.reduce((m, c) => Math.max(m, Number(c.priority) || 0), 0);
  const addCond = await api(`/v1/routes/${S.dispatchId}/conditions`, 'POST', {
    condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/e2e/blc/', condition_value: '/e2e/blc/',
    target_route_id: S.backendId, priority: maxPri + 1
  });
  await page.reload(); await page.waitForTimeout(2200);
  await page.waitForSelector('.topo-node', { timeout: 20000 });
  await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
  await page.waitForTimeout(800);
  const edgeAfter = await page.locator(`[data-testid="topo-edge-${S.dispatchId}-${S.backendId}"]`).isVisible().catch(() => false);
  const conds2 = await dtRead(S.dispatchId);
  await shot('03-dispatch-bind');
  S.steps.s3 = {
    ok: bizOk(addCond) && edgeAfter && conds2.some((b) => b.condition?.condition_value === '/e2e/blc/'),
    dispatchId: S.dispatchId, addBtnVisible,
    dragConnect, uiDisconnect, edgeAfterDrag, addCondErr: bizOk(addCond) ? null : bizErr(addCond),
    edgeOnCanvas: edgeAfter,
    conditions: conds2.map((b) => ({ target: b.target_route_id, pri: b.priority, type: b.condition?.condition_type, op: b.condition?.operator, v: b.condition?.condition_value }))
  };
  log('[s3] ' + JSON.stringify(S.steps.s3));
} catch (e) { S.steps.s3 = { ok: false, err: String(e).slice(0, 250) }; await shot('03-dispatch-bind-FAIL'); log('[s3] FAIL ' + e); }

// ══ Step 4: dispatch 加 SCG 谓词行 + 过滤条件行 ═══════════════════════════════
try {
  await clearStuckDialogs();
  await page.click(`[data-testid="topo-node-dispatch-${S.dispatchId}"]`);
  await page.waitForTimeout(700);
  // 过滤器分栏默认展开（secOpen.filters=true）；只在收起时点开
  const filtersHead = page.locator('[data-testid="rt-tab-filters"]');
  const expanded = await filtersHead.getAttribute('aria-expanded').catch(() => null);
  if (expanded === 'false') { await filtersHead.click(); await page.waitForTimeout(500); }
  // 谓词行（默认预选 Method → 填 GET）
  await page.click('[data-testid="rfp-pred-add"]');
  await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 });
  const sel = await page.locator('[data-testid="rfp-select"] input').inputValue().catch(() => '');
  await page.locator('[data-testid="rfp-dialog"] input[placeholder="GET"]').first().fill('GET').catch(() => {});
  await shot('04-scg-pred-dialog');
  await page.click('[data-testid="rfp-save"]');
  await page.waitForSelector('[data-testid="rfp-dialog"]', { state: 'hidden', timeout: 12000 });
  await page.waitForTimeout(1200);
  const predRow = await page.locator('[data-testid="rfp-pred-row-0"]').isVisible().catch(() => false);
  const predTxt = predRow ? await page.locator('[data-testid="rfp-pred-row-0"]').textContent() : '';
  // 过滤行（默认预选 StripPrefix，parts 预填 1）
  await page.click('[data-testid="rfp-add"]');
  await page.waitForSelector('[data-testid="rfp-dialog"]', { timeout: 8000 });
  const sel2 = await page.locator('[data-testid="rfp-select"] input').inputValue().catch(() => '');
  await shot('04-scg-filter-dialog');
  await page.click('[data-testid="rfp-save"]');
  await page.waitForSelector('[data-testid="rfp-dialog"]', { state: 'hidden', timeout: 12000 });
  await page.waitForTimeout(1200);
  const filtRow = await page.locator('[data-testid="rfp-row-0"]').isVisible().catch(() => false);
  const filtTxt = filtRow ? await page.locator('[data-testid="rfp-row-0"]').textContent() : '';
  await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
  await page.waitForTimeout(600);
  await shot('04-scg-rows');
  const f = await findRoute(null, S.dispatchId);
  S.steps.s4 = {
    ok: predRow && filtRow, predSel: sel, filtSel: sel2, predRow, predTxt: (predTxt || '').trim().slice(0, 140),
    filtRow, filtTxt: (filtTxt || '').trim().slice(0, 140),
    apiPredicates: f.found ? f.node.predicates : null, apiFilters: f.found ? f.node.filters : null
  };
  log('[s4] ' + JSON.stringify(S.steps.s4));
} catch (e) { S.steps.s4 = { ok: false, err: String(e).slice(0, 250) }; await shot('04-scg-rows-FAIL'); log('[s4] FAIL ' + e); }
fs.writeFileSync(OUT + '/checkpoint.json', JSON.stringify(S, null, 2));
log('[checkpoint1] written');

// ══ Step 5: 发布 dispatch（quick publish 确认框；UI 无发布描述输入——见报告）═══
try {
  await clearStuckDialogs();
  await page.click(`[data-testid="topo-node-dispatch-${S.dispatchId}"]`);
  await page.waitForTimeout(700);
  await page.click('[data-testid="rt-act-quickPublish"]');
  await confirmDialog();
  await page.waitForTimeout(2500);
  const badge = await page.locator('[data-testid="rt-overview-status"]').textContent().catch(() => '');
  const toast = await toastText();
  await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
  await page.waitForTimeout(600);
  await shot('05-publish');
  await page.waitForTimeout(3000); // 等推送 + 网关重载
  const gwLines = capturePublishLog();
  const f = await findRoute(null, S.dispatchId);
  S.steps.s5 = { ok: (badge || '').includes('已发布') && f.found && f.node.status === 'PUBLISHED', badge: (badge || '').trim(), toast: (toast || '').trim(), apiStatus: f.found ? f.node.status : 'MISSING', gwConfigLoaded: gwLines };
  log('[s5] ' + JSON.stringify(S.steps.s5));
} catch (e) { S.steps.s5 = { ok: false, err: String(e).slice(0, 250) }; await shot('05-publish-FAIL'); log('[s5] FAIL ' + e); }

// ══ Step 6: GET /v1/routes 树核对 ═════════════════════════════════════════════
try {
  const tree = await api('/v1/routes');
  dump('06-api-tree', tree.body);
  const flat = [];
  const walk = (l) => { for (const n of l || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(bizOk(tree) ? tree.body : []);
  const mine = flat.filter((n) => n.route_name === 'e2e_blc_backend' || String(n.route_name).includes('/e2e/blc'));
  const rel = mine.map((n) => ({ id: String(n.id), name: n.route_name, type: n.route_type, path: n.path, host: n.host, status: n.status, upstream: n.upstream_url, predicates: n.predicates, filters: n.filters, children: (n.children || []).map((c) => String(c.id)) }));
  await shot('06-api-tree');
  S.steps.s6 = { ok: rel.length >= 2, countNew: rel.length, routes: rel, apiTotal: flat.length };
  log('[s6] ' + JSON.stringify(S.steps.s6));
} catch (e) { S.steps.s6 = { ok: false, err: String(e).slice(0, 250) }; log('[s6] FAIL ' + e); }

// ══ Step 7: 复制 dispatch ═════════════════════════════════════════════════════
try {
  await clearStuckDialogs();
  await page.click(`[data-testid="topo-node-dispatch-${S.dispatchId}"]`);
  await page.waitForTimeout(600);
  await page.click('[data-testid="rt-act-copy"]');
  await page.waitForTimeout(2800);
  const toast = await toastText();
  const f = await findRoute('/e2e/blc/**_copy');
  if (f.found) S.copyId = String(f.node.id);
  let onCanvas = false;
  if (f.found) {
    await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
    await page.waitForTimeout(900);
    onCanvas = await page.locator(`[data-testid="topo-node-dispatch-${S.copyId}"]`).isVisible().catch(() => false);
  }
  await shot('07-duplicate');
  S.steps.s7 = { ok: f.found, toast: (toast || '').trim(), copyId: S.copyId || null, onCanvas, node: f.found ? { name: f.node.route_name, status: f.node.status, path: f.node.path, predicates: f.node.predicates, filters: f.node.filters } : null };
  log('[s7] ' + JSON.stringify(S.steps.s7));
} catch (e) { S.steps.s7 = { ok: false, err: String(e).slice(0, 250) }; await shot('07-duplicate-FAIL'); log('[s7] FAIL ' + e); }

// ══ Step 8: 副本发布 → 下线（副本 DRAFT 无下线钮，须先发布）═══════════════════
try {
  await clearStuckDialogs();
  await page.click(`[data-testid="topo-node-dispatch-${S.copyId}"]`);
  await page.waitForTimeout(700);
  const offlineBtnBefore = await page.locator('[data-testid="rt-act-offline"]').isVisible().catch(() => false);
  await page.click('[data-testid="rt-act-quickPublish"]');
  await confirmDialog();
  await page.waitForTimeout(2600);
  const badgePub = await page.locator('[data-testid="rt-overview-status"]').textContent().catch(() => '');
  await page.click('[data-testid="rt-act-offline"]');
  await confirmDialog();
  await page.waitForTimeout(2600);
  const badge = await page.locator('[data-testid="rt-overview-status"]').textContent().catch(() => '');
  await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
  await page.waitForTimeout(600);
  await shot('08-offline');
  const f = await findRoute(null, S.copyId);
  S.steps.s8 = { ok: (badge || '').includes('已下线') && f.found && f.node.status === 'OFFLINE', offlineBtnVisibleOnDraft: offlineBtnBefore, badgeAfterPub: (badgePub || '').trim(), badge: (badge || '').trim(), apiStatus: f.found ? f.node.status : 'MISSING' };
  log('[s8] ' + JSON.stringify(S.steps.s8));
} catch (e) { S.steps.s8 = { ok: false, err: String(e).slice(0, 250) }; await shot('08-offline-FAIL'); log('[s8] FAIL ' + e); }

// ══ Step 9: 删除副本 → 下线并删 dispatch 与 backend ══════════════════════════
/** 状态感知的 UI 删除：PUBLISHED 先经 UI 下线，再删除（确认 + 5s 撤销窗口等到真删） */
async function uiDelete(id, kind) {
  await clearStuckDialogs();
  await page.click(`[data-testid="topo-node-${kind}-${id}"]`);
  await page.waitForTimeout(700);
  const st = await findRoute(null, id);
  if (st.found && st.node.status === 'PUBLISHED') {
    await page.click('[data-testid="rt-act-offline"]');
    await confirmDialog();
    await page.waitForTimeout(2600);
  }
  await page.click('[data-testid="rt-act-delete"]');
  await confirmDialog();
  await page.waitForTimeout(7200); // 5s 撤销窗口 + 真删 + reload 余量
}
try {
  const offlineShownOnDraftCopy = false;
  await uiDelete(S.copyId, 'dispatch');
  const c1 = await findRoute(null, S.copyId);
  await uiDelete(S.dispatchId, 'dispatch');
  const c2 = await findRoute(null, S.dispatchId);
  await uiDelete(S.backendId, 'backend');
  const c3 = await findRoute(null, S.backendId);
  await page.waitForTimeout(1800);
  await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
  await page.waitForTimeout(600);
  await shot('09-delete');
  S.steps.s9 = {
    ok: !c1.found && !c2.found && !c3.found,
    copyGone: !c1.found, dispatchGone: !c2.found, backendGone: !c3.found,
    why: [c1.why, c2.why, c3.why].filter(Boolean)
  };
  log('[s9] ' + JSON.stringify(S.steps.s9));
} catch (e) { S.steps.s9 = { ok: false, err: String(e).slice(0, 250) }; await shot('09-delete-FAIL'); log('[s9] FAIL ' + e); }
fs.writeFileSync(OUT + '/checkpoint.json', JSON.stringify(S, null, 2));
log('[checkpoint2] written');

// ══ Step 10: 校验负例——重名新建 ═══════════════════════════════════════════════
try {
  await openCreate('rt-create-service');
  await fillInput('rcd-upstream', 'http://127.0.0.1:19098');
  await fillInput('rcd-name', 'e2e_blc_backend'); // 与既有重名（上一步已删除则先重建）
  const pre = await findRoute('e2e_blc_backend');
  if (!pre.found) {
    // e2e_blc_backend 已在 s9 删除 → 重建一个作为重名基准
    const mk = await api('/v1/routes', 'POST', { route_name: 'e2e_blc_backend', route_type: 'BACKEND', upstream_url: 'http://127.0.0.1:19099', metadata: { node_role: 'SERVICE' } });
    S.s10baseCreated = bizOk(mk);
    await page.waitForTimeout(800);
  }
  await fillInput('rcd-upstream', 'http://127.0.0.1:19098');
  await fillInput('rcd-name', 'e2e_blc_backend');
  const sub = await submitCreate();
  await shot('10-validation'); // 弹窗仍在（含错误条）时先拍
  await clearStuckDialogs();
  await page.reload(); await page.waitForTimeout(2000);
  await page.waitForSelector('.topo-node', { timeout: 20000 });
  const tree2 = await api('/v1/routes');
  const flat2 = [];
  const walk2 = (l) => { for (const n of l || []) { flat2.push(n); if (n.children?.length) walk2(n.children); } };
  walk2(bizOk(tree2) ? tree2.body : []);
  const dupCount = flat2.filter((n) => n.route_name === 'e2e_blc_backend').length;
  S.steps.s10 = { ok: dupCount <= 1, rejected: !sub.closed && !!sub.err, submitClosed: sub.closed, uiError: sub.err, dupCount, postResp: sub.postResp, baseRecreated: S.s10baseCreated || false };
  dump('10-dup-name-evidence', S.steps.s10);
  log('[s10] ' + JSON.stringify({ ...S.steps.s10, postResp: sub.postResp }));
} catch (e) { S.steps.s10 = { ok: false, err: String(e).slice(0, 200) }; await shot('10-validation-FAIL'); log('[s10] FAIL ' + e); }

// ══ Step 11: 校验负例——非法 host（空格 + 中文）══════════════════════════════
try {
  await openCreate('rt-create'); // 域名
  await fillInput('rcd-host', 'e2e blc 中文.test');
  const sub = await submitCreate();
  let created = false, newId = null;
  if (sub.closed) {
    const f = await findRoute('e2e blc 中文.test');
    created = f.found; if (f.found) { newId = String(f.node.id); S.badHostId = newId; }
    await page.click('[data-testid="topo-zoom-fit"]').catch(() => {});
    await page.waitForTimeout(700);
  }
  await shot('11-validation');
  S.steps.s11 = { ok: !created, rejected: !sub.closed && !!sub.err, submitClosed: sub.closed, uiError: sub.err, created, newId, postResp: sub.postResp };
  dump('11-bad-host-evidence', S.steps.s11);
  log('[s11] ' + JSON.stringify(S.steps.s11));
} catch (e) { S.steps.s11 = { ok: false, err: String(e).slice(0, 200) }; await shot('11-validation-FAIL'); log('[s11] FAIL ' + e); }

// ══ Step 12: 校验负例——空路径 ════════════════════════════════════════════════
try {
  await openCreate('rt-create-rule');
  const disabled = await page.locator('[data-testid="rcd-submit"]').isDisabled().catch(() => null);
  const el = page.locator('[data-testid="rcd-path"]').first();
  const tag = await el.evaluate((e) => e.tagName.toLowerCase());
  if (tag === 'input') { await el.focus(); await el.fill(''); }
  else { await el.locator('input').first().focus(); await el.locator('input').first().fill(''); }
  await page.waitForTimeout(500);
  const errShown = await page.locator('[data-testid="rcd-dialog"] [role="alert"]').textContent().catch(() => null);
  const stillDisabled = await page.locator('[data-testid="rcd-submit"]').isDisabled().catch(() => null);
  await shot('12-validation');
  S.steps.s12 = { ok: disabled && stillDisabled, submitDisabledOnEmpty: disabled, submitDisabledAfterTouch: stillDisabled, fieldError: (errShown || '').trim() };
  log('[s12] ' + JSON.stringify(S.steps.s12));
  await closeCreate();
} catch (e) { S.steps.s12 = { ok: false, err: String(e).slice(0, 200) }; await shot('12-validation-FAIL'); log('[s12] FAIL ' + e); await closeCreate(); }

// ══ 清理：本线产物（负例 10/11 若创建成功）offline→delete；子在前、backend 最后 ══
S.cleanup = [];
try {
  for (const nm of ['/e2e/blc/**_copy', '/e2e/blc/**', 'e2e blc 中文.test', 'e2e_blc_backend']) {
    const f = await findRoute(nm);
    if (!f.found) { S.cleanup.push({ name: nm, deleted: false, why: 'not-found' }); continue; }
    const id = String(f.node.id);
    if (f.node.status === 'PUBLISHED') { const o = await api(`/v1/routes/${id}/offline`, 'POST'); S.cleanup.push({ name: nm, offline: bizOk(o) }); }
    const d = await api(`/v1/routes/${id}`, 'DELETE');
    S.cleanup.push({ name: nm, id, deleted: bizOk(d), err: bizOk(d) ? null : bizErr(d) });
  }
  log('[cleanup] ' + JSON.stringify(S.cleanup));
} catch (e) { S.cleanupErr = String(e).slice(0, 200); log('[cleanup] ERR ' + e); }

// ══ 收尾核对（API 口径）═══════════════════════════════════════════════════════
try {
  const tree = await api('/v1/routes');
  const flat = [];
  const walk = (l) => { for (const n of l || []) { flat.push(n); if (n.children?.length) walk(n.children); } };
  walk(bizOk(tree) ? tree.body : []);
  const e2e = flat.filter((n) => String(n.route_name).startsWith('e2e_'));
  S.final = { apiTotal: flat.length, e2eCount: e2e.length, e2eNames: e2e.map((n) => n.route_name) };
  dump('final-api-tree.json', tree.body);
  log('[final] ' + JSON.stringify(S.final));
} catch (e) { S.final = { err: String(e).slice(0, 200) }; }

S.console = S.console.slice(0, 60);
S.http4xx = S.http4xx.slice(0, 60);
dump('summary.json', S);
log('[done] summary written');
logf.end();
await browser.close();
