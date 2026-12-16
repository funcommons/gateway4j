# BL-G 主题与界面壳（R3 主验轮，HEAD 46828e1 — R2-N1 修复提交）

## 结论
**N1 修复生效**（6 处 el-button default/secondary 实例 hover+focus 全暗色，浅蓝残留 0 处）；D-03/D-10/D-11/D-12 防回归四抽全过；壳扫保 10 步全绿（console error=0、4xx/5xx=0、无白屏）；⌘K 移除维持，i18n 残留换仓：`v2.cmd` 12 键已清，`ux.command-palette` 6 键×2 locale=12 死键仍在（无引用）。本轮无新增缺陷。

## N1 专节（主验）：深色 default/secondary 按钮 hover/焦点态
修复点（46828e1 host-tokens.scss）：html.dark 下覆盖 `--el-color-primary-light-9/7`（color-mix 暗色）、`--el-button-hover-bg-color=--app-bg-muted`、hover text/border、active 三件套 + 非 primary/danger/success/warning/link/text 按钮的 per-button 覆盖。

实测 6 处（hover 与 focus 双态，computed + 截图）：
| # | 实例 | 页面 | hover bg / color | focus bg / color |
|---|---|---|---|---|
| 1 | 登录页角落外观钮（.auth-corner button） | 登录(深) | rgb(17,24,39) / rgb(243,244,246) | 同 hover |
| 2 | 拓扑「导出」rt-export-json | 拓扑(深) | 同上 | 同上 |
| 3 | 壳顶栏外观钮 v2-theme-switch | 壳(深) | 同上 | 同上 |
| 4 | 拓扑「导入」rt-import-json | 拓扑(深) | 同上 | —（单 hover） |
| 5 | 插件页「配置插件链(共享段)」plg-open-shared | 插件(深) | 同上 | 同上（focus-visible 环=橙色描边，暗底） |
| 6 | 插件编辑器「取消」ped-cancel | 编辑器(深) | 同上 | 同上 |
- 全部 6 处 hover/focus computed bg=rgb(17,24,39)、color=rgb(243,244,246)，**无一处 #ecf5ff(236,245,255) / rgb(64,158,255)**；深色变量实测：--el-color-primary-light-9=color-mix(in srgb, #ff6b00 16%, #1f2937)（暗）、--el-button-hover-bg-color=#111827（暗）
- 静止态对照（probe-rest）：角落钮/导出钮静止 bg=rgb(36,36,36)（#242424，暗）→ hover 变 #111827，hover 有可见变化且双向皆暗（x-rest-corner-login-dark.png vs n1-*-hover.png）
- 截图证据：n1-{login-corner,topology-export,topbar-trigger,topology-import,plugins-shared,editor-cancel}-{hover,focus}.png（各附 --ctx 全页图）；逐张核验均为暗色胶囊+浅字，无浅蓝
- 结论：**修复生效**；抽查覆盖登录页/壳顶栏/拓扑页/插件列表/插件编辑器 5 类页面 6 实例；波及面最大处（全站 default/secondary）token 级修复，未发现遗漏实例。404 页仅 primary「返回首页」、监控页模板 0 个 FcButton（运行时 3 个 el-button 均来自弹层/抽屉），无可抽 default 实例——记为事实非遗漏

## 防回归四抽（D-03/D-10/D-11/D-12）
| 项 | 结果 | 实测 |
|---|---|---|
| D-03 html.dark 挂载 | PASS | 登录深/壳深/404深 html.className="js dark"、hasDark=true；浅色相位 className="js"（html-state-*.json ×7） |
| D-10 全局字体栈 | PASS | 7 个相位 body font-family 均 -apple-system/system-ui/PingFang SC 系，bodyIsTimes=false 全部（html-state-*.json） |
| D-11 外观钮 locale 响应式 | PASS | 切 EN 不 reload（window marker 存活）trigger 即时 "Appearance"、html.lang=en-US、nav "Route Topology"（15-lang-en-dark.png + d11-locale-en-reactive.json）；reload 后仍 EN（locale-en-persist.json）；回 zh 即时 "外观"（16-lang-zh-back-dark.png） |
| D-12 登录页深色 | PASS | .auth-page bg=rgb(15,23,42)（lum 0.009）vs .login-card bg=rgb(31,41,55)（lum 0.022）同族暗色；输入框暗色（d12-login-dark-colors.json + 07-login-dark-full.png，弹层同帧全暗） |

## 壳扫保 10 步结果表
| 步 | 内容 | 结果 | 证据 |
|---|---|---|---|
| 1 | 登录页浅色基线 | PASS | 00-login-light-baseline.png + html-state-login-light.json |
| 2 | 浅色三页（拓扑/插件/监控） | PASS | 08 / 09 / 10（插件表 9 行与基线一致） |
| 3 | 404 浅色（html.dark 不挂） | PASS | 19-404-light.png + html-state-404-light.json（className="js"） |
| 4 | ⌘K 现状 + i18n 键数复核 | 移除维持 | Meta+K / Ctrl+K 后可见弹层 0（before/after 均为 0，无 palette 文案命中，21-cmdk-probe/meta/ctrl.png）；grep：locales `cmd:` 0 命中（v2.cmd 12 键已随 46828e1 清除）；`ux['command-palette']` zh 6 + en 6 = **12 死键残留**（src 全仓 0 引用，含 vendored SDK） |
| 5 | 语言 EN 即时 + 持久化 | PASS | 15-lang-en-dark.png + d11/ locale-en-persist.json |
| 6 | 语言回 zh 即时 | PASS | 16-lang-zh-back-dark.png + locale-zh-back-reactive.json |
| 7 | UI 切深色 + html.dark | PASS | html-state-shell-dark.json（"js dark"） |
| 8 | 深色三页 + 编辑器 | PASS | 11 / 12 / 13 / 12b |
| 9 | 主题持久 reload | PASS | 14-theme-persist-dark.png + theme-persist-dark.json（localStorage fc-theme-provider={"v":1,"brand":"ldx2","theme":"dark"}，hasDark=true） |
| 10 | 404 深色 + 窄窗 1280×800 代表 | PASS | 20-404-dark.png；22-narrow-1280-topology.png（服务节点 right=881 < 1280 全可见，无裁切） |

## 失败与定性
- 新增缺陷：**0**。N1=修复生效（产品缺陷关闭，待主 agent 裁决归档）
- 定性汇总：本轮全部测项均【产品缺陷:无 / 测试资产:适用 / 环境因素:无异常】；唯二遗留均为 R2 已记录的轻微观察（监控深色条带比卡片更黑、404 深卡暖灰 vs navy 页底不同调），未复判为缺陷
- i18n 死键 12 个（ux.command-palette）定性【测试资产过时之外的清理项】：产品侧小卫生问题（无功能影响），非本轮新增，R2 口径延续

## 环境备注
- 栈：22:26 部署于 HEAD 46828e1；9301/9300/9302 全程未动，未改任何代码/数据；无业务数据产生（只读浏览 + 主题/语言仅写本浏览器 localStorage）
- 登录 2 次（主流程 1 + 静止态探针 1），无 429；竞态被踢 0；load 事件 12 次（主题切换 reload 与 goto 计入）
- console error=0、HTTP 4xx/5xx=0；36 张截图逐张 Read 核验，无白屏/破图/溢出
- 证据：36 png + 10 json + steps.log + summary.json + run.js/probe-rest.js（只读探针），全在 /tmp/gw4j-regress3/BL-G/
- 清理：无（无业务数据；未建 test-report 目录；仓库工作区零改动）
