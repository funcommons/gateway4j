// BL-B 清理：删 e2e_blb_ / 遗留 e2e_ 路由（DRAFT 直接删，PUBLISHED 先下线）、删我建的连线条件、重置布局
import { createRequire } from 'module';
const require = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
import fs from 'fs';
const OUT = '/tmp/gw4j-regress/BL-B';
const log = (...a) => { console.log(...a); fs.appendFileSync(OUT + '/clean.log', a.join(' ') + '\n'); };

const { chromium } = require('playwright');
const browser = await chromium.launch({ headless: true });
const ctx = await browser.newContext();
const page = await ctx.newPage();
await page.goto('http://localhost:9302/v2/routes/topology');
await page.waitForTimeout(1200);
// 若被踢回登录页则登录（boot 竞态健壮重试）
for (let i = 0; i < 4; i++) {
  if (!page.url().includes('/login')) break;
  log(`relogin attempt ${i + 1}`);
  await page.waitForTimeout(8000);
  await page.fill('input[type="text"], input:not([type="password"])', 'admin');
  await page.fill('input[type="password"]', 'admin123');
  await page.click('.submit-btn');
  await page.waitForTimeout(3000);
  if (page.url().includes('/login')) continue;
  await page.goto('http://localhost:9302/v2/routes/topology');
  await page.waitForTimeout(1500);
}
const token = await page.evaluate(() => localStorage.getItem('gw4j_token'));
log(`token=${token ? token.slice(0, 12) + '…' : 'MISSING'}`);
if (!token) { log('NO TOKEN — 手工清理'); process.exit(1); }
const api = async (method, url, body) => {
  const res = await page.evaluate(async ({ method, url, body, token }) => {
    const r = await fetch(url, { method, headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined });
    const text = await r.text();
    return { status: r.status, body: text };
  }, { method, url, body, token });
  return res;
};
const listAll = async () => {
  const r = await api('GET', 'http://localhost:9302/v1/routes');
  const j = JSON.parse(r.body || '[]');
  // /v1/routes 返回裸数组（无信封）
  if (Array.isArray(j)) return j;
  const d = j.data;
  return Array.isArray(d) ? d : ((d && (d.records || d.list)) || []);
};
const before = await listAll();
log(`before: routes=${Array.isArray(before) ? before.length : '?'} layout=`);
const rb = await api('GET', 'http://localhost:9302/v1/ui/layouts/route-topology');
log(`layout GET: ${rb.status} ${rb.body.slice(0, 120)}`);

// 1) 删目标条件：所有「target_route_id 为正数（= 测试残留路由）」的条件（种子 id 全为负数）
const idsOf = (Array.isArray(before) ? before : []).map((r) => String(r.route_id || r.id || ''));
const positiveIds = new Set(idsOf.filter((i) => /^\d+$/.test(i)));
log(`positive-id routes to purge: ${positiveIds.size}`);
let conds = [];
try {
  for (const r of (Array.isArray(before) ? before : [])) {
    const cid = String(r.route_id || r.id || '');
    if (!cid || !/^-/.test(cid)) continue; // 只扫种子（负数 id）路由上的条件
    const c = await api('GET', `http://localhost:9302/v1/v2/routes/${cid}/decision-tree`);
    if (c.status === 200) {
      const cj = JSON.parse(c.body || '{}');
      const kids = (cj.data && cj.data.children) || [];
      for (const k of kids) {
        const tid = String(k.target_route_id ?? '');
        if (positiveIds.has(tid)) conds.push({ from: cid, condId: k.condition_id ?? k.id, tid });
      }
    } else {
      log(`decision-tree ${cid} → ${c.status} ${c.body.slice(0, 80)}`);
    }
  }
} catch (e) { log('decision-tree 扫描失败(继续): ' + e); }
for (const c of conds) {
  const d = await api('DELETE', `http://localhost:9302/v1/routes/${c.from}/conditions/${c.condId}`);
  log(`condition del from=${c.from} cond=${c.condId} target=${c.tid} → ${d.status} ${d.body.slice(0, 80)}`);
}

// 2) 删路由（DRAFT 直接删 / 其它先 offline）
const targets = (Array.isArray(before) ? before : []).filter((r) => /^e2e_blb_|^e2e_/.test(r.route_name || r.name || ''));
for (const t of targets) {
  const id = t.route_id || t.id;
  const name = t.route_name || t.name;
  const status = t.status || t.route_status || '';
  log(`del target ${name} id=${id} status=${status}`);
  if (/PUBLISHED/i.test(String(status))) {
    const o = await api('POST', `http://localhost:9302/v1/routes/${id}/offline`);
    log(`  offline → ${o.status} ${o.body.slice(0, 80)}`);
  }
  const d = await api('DELETE', `http://localhost:9302/v1/routes/${id}`);
  log(`  delete → ${d.status} ${d.body.slice(0, 80)}`);
}

// 3) 重置布局（= 自动排版的服务端动作，回到基线 0 行）
const dl = await api('DELETE', 'http://localhost:9302/v1/ui/layouts/route-topology');
log(`layout DELETE → ${dl.status} ${dl.body.slice(0, 80)}`);

const after = await listAll();
const ra = await api('GET', 'http://localhost:9302/v1/ui/layouts/route-topology');
log(`after: routes=${Array.isArray(after) ? after.length : '?'} 剩余 e2e_=${(Array.isArray(after) ? after : []).filter((r) => /^e2e_/.test(r.route_name || '')).length}`);
log(`layout after GET: ${ra.status} ${ra.body.slice(0, 120)}`);
await browser.close();
log('clean done');
