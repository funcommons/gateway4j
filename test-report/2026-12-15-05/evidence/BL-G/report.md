# BL-G 主题与界面壳（R2 验证轮，HEAD 54c93e0）

## 结论
上轮 4 缺陷**全部修复生效**（D-03 / D-10 / D-11 / D-12），各附实测与计算值证据；全流程 18 步全绿（console error=0、4xx/5xx=0、无白屏破图溢出）；**新发现产品缺陷 1 条（N1：深色下 default/secondary 按钮 hover 态浅色残留）**；⌘K 仍移除（12 个 i18n 键残留未变）；visual 基线仍过时不跑不重制。

## 上轮缺陷验证

### D-03 html.dark 挂载【修复生效】
- UI 切深色后 html.className="js dark"、classList 含 dark（01-dark-html-class.json + 01-dark-html-class.png）
- EP 暗色 token 生效抽查：--el-bg-color=#242424；.el-input__wrapper=rgb(36,36,36)；外观弹层 popper=rgb(36,36,36)；插件页表头=rgb(17,24,39)（02/02b/12/07 全暗色，无白盒）
- 三处实测：壳层切换 ✓（01）/ 登录页深色 html.dark=true（html-state-login-dark.json）/ 404 深色 html.dark=true（html-state-404-dark.json）
- 修复点：FcThemeProvider.applyToRoot 增加 html.classList.toggle('dark', theme==='dark')

### D-10 全局字体栈【修复生效】
- body/.v2-shell computed font-family = -apple-system,"system-ui","Segoe UI","PingFang SC",… **非 Times**；--font-sans 被消费（03-font-dump.jsonl 相位：登录浅/拓扑浅/拓扑EN/404EN 全部 bodyIsTimes=false）
- EN 文案不再衬线：15-lang-en（导航 Route Topology）/ 04b-404-en（Page not found）实拍 sans-serif
- 修复点：host-tokens.scss 新增 body{font-family:var(--font-sans)}

### D-11 外观钮 locale 响应式【修复生效】
- 切 EN **不 reload**（window 注入 marker 存活实证）外观钮即时变 "Appearance"、弹层色板即时 Light/Dark（05-locale-reactive.png，labels 实测 ["Light","Dark"]）；html.lang 同步 en-US
- 切回 zh 同测即时变 "外观"（16-lang-zh-back.png）；双向即时、零 reload
- reload 后仍 EN（06-after-reload.png，持久化正常）
- 修复点：FcThemeSwitcher locale 改 ref + MutationObserver(html[lang])；i18n.ts 新增 locale→documentElement.lang watcher（此前全仓无写入点）

### D-12 登录页深色【修复生效】
- .auth-page bg=rgb(15,23,42)（lum 0.009）与 .login-card bg=rgb(31,41,55)（lum 0.022）同主题同族（07-login-dark-full.png / 18 同帧复制）；输入框 #242424
- 附带修复：登录页新增角落外观切换钮（auth-corner），实测可用——点「浅色」整页翻浅（17-login-light.png）
- 残余：角落钮 hover 态浅蓝 → 归入新缺陷 N1（非 D-12 回归）

## 新发现缺陷（1 条）
- **N1【中·产品缺陷】深色模式下 el-button default（FcButton secondary）hover/焦点态未接深色 token**：静止 #242424 正常，hover/focus 变 rgb(236,245,255) 底 + rgb(64,158,255) 蓝字（--el-color-primary-light-9 / --el-button-hover-bg-color 在 html.dark 下仍为浅色值 #ecf5ff）。实测三处：登录页角落外观钮、壳顶栏外观钮、拓扑页「导出」钮（15b-shell-dark-trigger-hover.png / 15c-export-hover-dark.png / x3 截图 + 计算值 dump）。07/13/20/02b 右上角浅蓝「外观」钮即此态（Playwright 点击后鼠标停留触发 hover）。波及面：全站所有 default/secondary 按钮深色 hover。修复方向：html.dark 下覆盖 --el-color-primary-light-9 系（或 dark css-vars 补齐该 ramp）。

## 其余观察对照（上轮遗留项）
- **⌘K：仍移除**。Meta+K 无任何面板出现（21-cmdk.png 与基线同帧）；src 无 CommandPalette 组件（非测试引用 0）；i18n 残留 ux.command-palette zh 6 键 + en 6 键 = **12 键**（与上轮一致，未清理）
- 深色 404 卡色：暖灰卡（#242424 系）vs navy 页底 #0f172a 仍不完全同调（20），轻微、维持观察
- 监控深色条带比卡片更黑：仍在（13），轻微
- 窄窗 1280×800：拓扑服务节点**不再被裁切**（22，服务节点全可见），插件/监控正常（23/24）——上轮观察 4 已随 4 层模型重构改善
- 登录页无主题入口：已修复（本轮新增角落切换钮，见 D-12）

## 套件盘点与处置
- 04-canvas / 07-users / 08-roles / 09-settings / 11-command-keyword 已由 54c93e0 删除（实锤）；现存 01/02/03/05/06/10/12/13 + visual
- **10-theme 保留但未重写**，7 条锚点审计：仅 10-01 锚点完好（.auth-page / data-theme）→ 原样跑 **PASS**（1.5s，test-report/2026-12-15-05/）；10-02/03/07 死锚 `.auth-card`（src 0 引用，现为 .login-card）；10-04/05/06 死锚 `.fc-theme-switcher--trigger`（src 0 引用）与 `.v2-side`（src 0 引用，导航已并入顶栏 .v2-top）+ loginV2 redirect `/v2/overview`（路由表已无 overview）与 `/v2/routes`（重定向 topology，.rt-table 不会出现）→ 按口径不跑、grep 留证
- visual.spec.ts 基线：不跑不重制（同上轮口径，死页引用维持原判）

## 全流程回归（18 步核心）
| 步 | 结果 | 证据 |
|---|---|---|
| 登录页浅色基线 | PASS | 00 |
| 浅色三页（拓扑/插件/监控） | PASS | 08 / 09 / 10 |
| 404 浅色（html.dark 不挂） | PASS | 19 |
| ⌘K 探测 | 无面板（移除维持） | 21 |
| 语言 EN 即时 + 持久化 | PASS（含 D-11 证据） | 05 / 15 / 06 |
| 语言回 zh 即时 | PASS | 16 |
| EN 404 字体 | PASS（sans-serif） | 04b |
| UI 切深色 + html.dark | PASS（D-03 核心） | 01 + JSON |
| EP 组件深色抽查 | PASS（input/popper/表头全暗） | 02 / 02b |
| 深色三页 + 对比度 | PASS（nav/顶栏≈6.2:1 深、≈4.8:1 浅，srgb 手工换算） | 11 / 12 / 13 |
| 主题持久 reload | PASS（dark + html.dark 保持） | 14 + JSON |
| 404 深色 | PASS | 20 |
| 登录页深色 | PASS（D-12） | 07 / 18 |
| 登录页浅色（角落切换器） | PASS | 17 |
| 窄窗 1280×800 三页 | PASS | 22 / 23 / 24 |

## 环境备注
- 登录 2 次、无 429；竞态被踢 0 次；load 事件 17 次（显式 reload 2 + 主题切换 reload 2，其余为 goto 导航）
- console error=0、HTTP 4xx/5xx=0、25 张截图逐张核验无白屏/破图/溢出
- 主题/语言只写本浏览器 localStorage；跑 10-01 套件自清理 e2e_ 插件行（teardown 软删 1 行，UI 实拍插件共 9 条不变，与基线一致）
- 证据：27 图 + 03-font-dump.jsonl + html-state-login-light/login-dark/404-dark.json + 01-dark-html-class.json + 14-theme-persist.json + steps.log + summary.json，全在 /tmp/gw4j-regress2/BL-G/（另有 x1/x2/x3/x4、07b/07c、15b/15c 探针对照图）
- 套件记录目录：test-report/2026-12-15-05/（10-01 单跑）
- 探针脚本：run.js（主流程）/ probe-ep-table.js / probe-corner.js / probe-hit.js / probe-same-run.js / probe-hover-scope.js / probe-export-hover.js（同目录，均只读不改仓库）
