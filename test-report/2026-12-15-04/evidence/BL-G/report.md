# BL-G 主题与界面壳

## 结论
套件 8 条 1 过 / 7 败（6 纯资产过时 + 1 混合）；截图 18 步全走通；壳健康度高（console error=0、4xx/5xx=0、无白屏破图溢出）；**新发现产品缺陷 4 条** + ⌘K 移除实锤 + visual 基线过时实锤。

## 用例结果表
| # | 用例 | 来源 | 结果 | 证据 |
|---|---|---|---|---|
| 套件 10-01 | 主题键基线 | suite | PASS | test-report/2026-12-15-blg-suite/ |
| 套件 10-02 | html.dark 护栏 | suite | FAIL【混合：真实缺陷 D1 + .auth-card 已死】 | 同上 |
| 套件 10-03~07 | 登录页/切换器锚点 | suite | FAIL×5【资产过时】（.auth-card→.login-card、theme-switcher 结构已不存在、/v2/routes$ 永不匹配） | 同上 |
| 套件 11-01 | ⌘K 面板 | suite | FAIL【资产过时+功能移除】 | 同上 |
| 01-03 | 浅色三页 | script | PASS | 01~03 |
| 04-06 | 深色三页（对比度正常） | script | PASS | 04~06 |
| 07 | 主题持久（reload 保持 dark） | script | PASS | 07 + localStorage 证据 |
| 08-10 | 语言切换 EN/zh + 持久化 | script | PASS（含 D3 证据） | 08~10 + font-after-en.png |
| 11-12 | 登录页双主题 | script | PASS*（*D4：登录页无外观钮，深色半主题化） | 11/12/12b |
| 13-14 | 404 双主题 | script | PASS | 13/14 |
| 15 | ⌘K 面板 | script | 面板不弹（cmd-root 无；src 无 CommandPalette 仅测试 stub；i18n OPT-2 12 键残留） | 15 |
| 16-18 | 窄窗 1280×800 三页 | script | PASS（拓扑服务节点被右面板裁切但可平移） | 16~18 |

## 失败与定性（产品缺陷 4 条）
- **D1【重】html.dark 全程未挂**：UI 切深色后 html.className 恒 'js'（三处实测）。根因 FcThemeProvider.applyToRoot（FcThemeProvider.vue:127-132）只 set data-theme/data-brand；LayoutV2.vue:120 的 classList.toggle('dark') 在 inject('fc-theme')==null 的独立回退分支里，真实应用永不执行。后果：EP 暗色 token（html.dark 钩子）全站不生效，深色靠 app 层 data-theme 硬补，未覆盖的 EP 组件随时白底。10-02 是这颗雷的护栏。修复意见：applyToRoot 同步切 html.dark（或 EP dark 变量挂 data-theme）。
- **D2 body 无全局字体栈**：body/.v2-shell computed font-family="Times"；host-tokens.scss 的 --font-sans 无规则消费；拉丁文本落 Times（EN 导航/404 文案），CJK 被 PingFang 回退掩盖。修复意见：body 消费 --font-sans。
- **D3 外观按钮语言标签非响应式**：FcThemeSwitcher.vue:88 locale 读 documentElement.lang，只在 reload 后刷新（08/10 反态实证）。修复意见：改响应式源（i18n store）。
- **D4（轻）登录页深色半主题化**：卡片深、页面底白（auth-page bg transparent）。证据 12-login-dark.png。
- 资产过时：visual.spec.ts 基线 8 张中 5 张引用已删页（dashboard×2/route-canvas/routes-list/settings）；views-v2/routes/List.vue 成孤代码。⌘K 功能移除待确认是否有意（2f31b12 精简），i18n 键残留建议清理。
- 轻微观察：深色 404 卡片色偏灰绿与 navy 页底不齐；监控深色全宽条带比卡片更黑。

## 优化观察
1. ⌘K 移除后入口空缺（若有意移除建议清 i18n 残留键；若无意则补回）。
2. 深色 404 卡片色与页面色调不齐（细节）。
3. 监控深色条带比卡片更黑（层次感）。
4. 窄窗下拓扑服务节点被右面板裁切（可平移，建议 fit 或面板可折叠提示）。
5. 登录页无主题切换入口（深色用户登录第一眼是半主题化页面）。

## 环境备注
登录 4 次，无 429；真实 reload 3 次、竞态被踢 0 次（另 2 次被踢为自致 logout 吊销，非竞态，样本小）。主题/语言只写本浏览器 localStorage，无业务数据改动。test-report 目录 test-report/2026-12-15-blg-suite/。证据 24 张截图 + summary*.json + fontdump.jsonl 在 /tmp/gw4j-regress/BL-G/。注：本线提到「插件列表 20 vs 9 疑残留」经主 agent 对照 BL-D 结论修正——那是分页 total 兜底显示逻辑（O1），非数据残留。
