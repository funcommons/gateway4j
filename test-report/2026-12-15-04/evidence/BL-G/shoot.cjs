/* BL-G 主题与界面壳 — 独立截图脚本（只测只截，不改任何仓库代码） */
const { createRequire } = require('module');
const req = createRequire('/Users/justin/codes/funcommons/gateway4j/gateway4j-admin-ui/package.json');
const { chromium } = req('playwright');
const fs = require('fs');
const DIR = '/tmp/gw4j-regress/BL-G';
const BASE = 'http://localhost:9302';
const summary = { loginCount: 0, reloadCount: 0, kickedCount: 0, kicks: [], steps: {}, diags: {} };
let curStage = 'init';
function diag(stage) {
  if (!summary.diags[stage]) summary.diags[stage] = { consoleErrors: [], badReqs: [] };
  return summary.diags[stage];
}
async function shoot(page, name, fullPage = false) {
  await page.screenshot({ path: `${DIR}/${name}.png`, fullPage });
  summary.steps[name] = 'ok';
  console.log('SHOT', name);
}
async function gotoPage(page, path, name, settleMs = 2200) {
  curStage = name;
  diag(name); // 注册诊断桶
  await page.goto(BASE + path, { waitUntil: 'domcontentloaded' });
  await page.waitForSelector('.v2-shell', { timeout: 20000 }).catch(() => {});
  await page.waitForTimeout(settleMs);
  await checkKicked(page, name);
}
async function checkKicked(page, tag) {
  const url = page.url();
  const kicked = url.includes('/login');
  if (kicked) { summary.kickedCount++; summary.kicks.push(`${tag}:${url}`); console.log('KICKED', tag); }
  return kicked;
}
function wire(page) {
  page.on('console', (m) => { if (m.type() === 'error') diag(curStage).consoleErrors.push(m.text().slice(0, 220)); });
  page.on('response', (r) => {
    if (r.status() >= 400) diag(curStage).badReqs.push(`${r.status()} ${r.url().replace(BASE, '')}`.slice(0, 220));
  });
}
async function switchThemeUI(page, theme) {
  await page.getByTestId('v2-theme-switch').locator('button').first().click();
  const label = theme === 'dark' ? /深色|Dark/ : /浅色|Light/;
  await page.locator('.fc-theme-switcher--popover .fc-ts-swatch__label', { hasText: label }).first().click();
  await page.waitForFunction((t) => document.documentElement.getAttribute('data-theme') === t, theme, { timeout: 10000 });
}
module.exports = { chromium, fs, DIR, BASE, summary, diag, shoot, gotoPage, checkKicked, wire, switchThemeUI, get curStage() { return curStage; }, set curStage(v) { curStage = v; } };
