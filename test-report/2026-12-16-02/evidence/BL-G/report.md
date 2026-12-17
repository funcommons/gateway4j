# BL-G 主题与界面壳（R4 主验轮，HEAD 019da6e — i18n 死键清理 + 健康清理）

## 结论
**i18n 清理完成**（主验点过）：`ux['command-palette']` 6 键×2 + `ux.routeTopology.editEdgeRule` 1 键×2 = **14 死键全部清零**（locales 0 残留、全仓含 vendored src/ 0 引用）；新增 `v2.routeTopology.connectNeedPath`（×2 locale）有活引用（Topology.vue:977）；未误删活键（仓库自有 i18n-coverage 5 用例全过）。**新发现一处预先存在的 locale 孤儿键**（非本轮引入）：en-US `v2.canvas.nodeDomain`/`nodeRule` zh-CN 所无，致仓库自有 S21-F2 parity 测试 3 用例在 HEAD 失败。

## i18n 死键清理专节（主验）
**结论【清理完成】**。019da6e locales diff（存档 i18n-locales-diff-019da6e.txt）：
- 删 `ux['command-palette']`（trigger/placeholder/empty/groupNav/groupAction/toggleTheme）6 键 ×2 locale = 12 死键
- 删 `ux.routeTopology.editEdgeRule` 1 键 ×2 locale = 2 死键（随 V4/V5 连线模型退场）；合计 **14 死键清零**
- locales 内 `command-palette`/`cmd` 残留 grep = 0；全仓 src（含 vendored components/sdk/）`command-palette`/`commandPalette`/`editEdgeRule` 引用 = 0（i18n-grep-evidence.txt）
- 新增 `v2.routeTopology.connectNeedPath`（×2 locale）有活引用（views-v2/routes/Topology.vue:977）；改写的 `hint`/`dragConnectHint` 保持活引用（Topology.vue:46 / TopologyGraph.vue:188），拓扑页截图直接可见新文案渲染（11/15 图）——**无误删活键**
- 佐证：仓库自有 i18n-coverage 5 用例全过（src 用到的每个键在两 locale 均存在）；`v2.cmd` 12 键保持已清不回潮
- **新发现（预先存在，非本轮引入）**：en-US `v2.canvas.nodeDomain`/`nodeRule` 为 zh-CN 所无的孤儿键（en canvas 段 28 key vs zh 26 key，ca2b16e 四层拓扑重构引入），src 零引用 = 又一对死键 + locale 不对称；仓库自有 S21-F2 parity 测试（locale-structure 1 + key-parity 2）在 HEAD 失败 3/39 用例（存档 i18n-vitest-locales.txt）。ci.yml:81 有 `npx vitest run` 门，此失败会卡前端 CI

## N1 防回归三实例（深色 el-button default hover/focus）
R2-N1 修复维持：3 实例 hover+focus 双态共 6 态 computed 全暗，无一处浅蓝（#ecf5ff/rgb(64,158,255)）：
| # | 实例 | hover bg / color | focus bg / color |
|---|---|---|---|
| 1 | 登录页角落外观钮（.auth-corner button） | rgb(17,24,39) / rgb(243,244,246) | 同 hover |
| 2 | 壳顶栏外观钮（v2-theme-switch） | 同上 | 同上 |
| 3 | 拓扑「导出」（rt-export-json） | 同上 | 同上 |
深色变量实测：--el-color-primary-light-9=color-mix(in srgb,#ff6b00 16%,#1f2937)（暗）、--el-button-hover-bg-color=#111827（暗）。证据：01/02/03-{hover,focus}.png + --ctx 全页图 + n1-probes.json（逐张 Read 核验为暗色胶囊+浅字）。

## 防回归四抽（D-03/D-10/D-11/D-12）
| 项 | 结果 | 实测 |
|---|---|---|
| D-03 html.dark 挂载 | PASS | dark 3 相位（登录/壳/404）className="js dark"、hasDark=true；light 3 相位 className="js"（04-d03-html-states.json ×6 相位） |
| D-10 全局字体栈 | PASS | 4 相位 body font 均 -apple-system/system-ui/PingFang SC 系栈，anyTimes=false（05-d10-font-stacks.json） |
| D-11 外观钮 locale 响应式 | PASS | 切 EN 不 reload（marker 存活）trigger 即时 "Appearance"、html.lang=en-US、nav "Route Topology"（15 图+06-d11-locale-en-reactive.json）；reload 后仍 EN（16 图+16-lang-en-persist.json）；回 zh 即时 "外观"（17 图+06b-locale-zh-back.json） |
| D-12 登录页深色 | PASS | .auth-page bg=rgb(15,23,42)（lum 0.009）vs .login-card bg=rgb(31,41,55)（lum 0.022）同族暗色（07-d12-login-dark-colors.json + 07-login-dark-full.png，主题弹层同帧全暗） |

## 壳扫保 8 步结果表
| 步 | 内容 | 结果 | 证据 |
|---|---|---|---|
| 1 | 登录页浅色基线 | PASS | 00-login-light-baseline.png + html-state-login-light.json |
| 2 | 浅色三页（拓扑/插件/监控） | PASS | 08 / 09 / 10（插件表 9 行与基线一致） |
| 3 | UI 切深色 + 深色三页 | PASS | 11 / 12 / 13；html.dark 挂载（html-state-shell-dark.json） |
| 4 | 主题持久 reload | PASS | 14-theme-persist-dark.png + theme-persist-dark.json（fc-theme-provider={"v":1,"brand":"ldx2","theme":"dark"}，hasDark=true） |
| 5 | 语言 EN 即时切换 | PASS | 15-lang-en-dark.png（外观钮/导航/卡片头全 EN，插件名=库数据不随 locale 属正常） |
| 6 | EN 持久 reload + 回 zh | PASS | 16-lang-en-persist.png + 17-lang-zh-back-dark.png（reload 仍 EN，回 zh 即时） |
| 7 | 404 双主题 | PASS | 20-404-dark.png（html.dark）+ 19-404-light.png（className="js" 无 dark） |
| 8 | ⌘K 现状复核 | 仍移除 | Meta+K / Ctrl+K 前后可见弹层 0→0→0；5 个 el-overlay-dialog 全为常驻隐藏；"palette" 命中=拓扑工具条节点库（rt-toolbar-palette/rt-palette-chip）非命令面板；无命令面板文案（21-cmdk-probe.json + 21-cmdk-visibility.json + 21/21b/21c 图） |

## 失败与定性
- 新增缺陷（本轮修复引入）：**0**
- 新发现 1（预先存在）：en-US `v2.canvas.nodeDomain`/`nodeRule` 孤儿键 + parity 测试 3 用例失败 → 定性【产品缺陷：locale 卫生类，ca2b16e 四层拓扑重构引入，非 019da6e 回归；无功能影响（键零引用）】
- N1 / D-03 / D-10 / D-11 / D-12 / 8 步扫保：全部【产品缺陷：无 / 测试资产：适用 / 环境因素：无异常】
- 观察不改判：监控页「指标源：未接入」横幅与错误率 100%（近 24h 31 个 5xx）为开发栈历史流量（含既往轮次 E2E 数据面用例与本轮 3 次 9300 根路径 404 探活），环境因素非缺陷
- 脚本日志瑕疵声明：steps.log 中「D-10 …anyTimes=true」一行标签写反（把通过条件 d10pass 打成了 anyTimes），权威数据以 05-d10-font-stacks.json 为准（anyTimes=false，全过）；不影响结论

## 环境备注
- 栈：HEAD 019da6e（10:32 部署）；9301 admin=58956 / 9300 gateway=59071 / 9302 vite=59143 全程未动；未改任何仓库代码/数据（grep/vitest 为只读校验；vitest 仅写 node_modules/.vite 缓存）
- 登录 2 次（主流程 1 + ⌘K 可见性甄别补针 1），无 429；竞态被踢 0（kicks=[]）；load 事件 11 次（主题切换 reload 与 goto 计入）
- console error=0、HTTP 4xx/5xx=0（summary.json）
- 26 张截图逐张 Read 核验：无白屏/破图/溢出；深色页全暗、浅色页全浅，语言/主题切换状态与 DOM 断言一致
- 证据清单：26 png + 14 json + steps.log + run.js/probe-cmdk.js（只读探针）+ i18n-locales-diff-019da6e.txt + i18n-grep-evidence.txt + i18n-vitest-locales.txt，全在 /tmp/gw4j-regress4/BL-G/
- 清理：无业务数据产生与残留（只读浏览；主题/语言仅写本浏览器 localStorage）；未建 test-report 目录；仓库工作区零改动
