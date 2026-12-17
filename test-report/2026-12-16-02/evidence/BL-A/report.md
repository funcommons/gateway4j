# BL-A 登录与会话（第四轮扫保 @019da6e，2026-12-16 10:32 部署栈）

## 结论（一行）
019da6e 未动 auth 域（仅 api/v2.ts、拓扑/监控/插件弹窗、locales、RouteController、UpstreamHealthProbe），纯扫保成立：D-01 三件套（boot 刷新互顶 / SPA 路径互顶 / 防复活二次导航）复测全过不回归，SPA 路径被踢后 localStorage/sessionStorage 全量双空（R3 关闭项保持关闭）；脚本 9+2 步全 PASS（0 产品缺陷）；套件原样跑一次 15 例 7 过 / 8 败，与 R3/R2 逐例同名同构、266.3s 同时长，8 败全部为测试资产过时；合计产品缺陷 0 条、测试资产过时 8 处、环境因素 0。

## 套件同构确认（01-auth.spec.ts 原样跑）
- 跑批目录 test-report/2026-12-16-01：results.json **expected 7 / unexpected 8 / skipped 0 / flaky 0，duration 266300ms**（R3 2026-12-15-06 为 266s，逐秒同长）。
- 套件文件未变：01-auth.spec.ts 最后一次改动为 54c93e0（R3 之前），与 R3 跑的版本逐字节一致。
- 8 败名单与 R3 完全一致：01-01（旧文案「Gateway4j 后台」）/ 01-03、01-12（旧选择器 `.auth-error`）/ 01-04、01-06（URL 锚 `/v2/routes$` 永不匹配现落地 `/v2/routes/topology`）/ 01-09、01-10（断言 `.v2-side` 侧栏与旧顶栏结构，现 UI 为顶栏横向 `.v2-nav`）/ 01-11（`.fc-theme-switcher` 非常驻）——全部【测试资产过时】，判定：**套件与 R3/R2 完全同构，无变化**。

## D-01 防回归三件套（本轮结论：全过，无回归）
1. **SPA 路径互顶**：A' 登录（记住我=true，被踢前 localStorage 恰为 ['gw4j_token','gw4j_refresh'] 两键）→ B 登录互顶 → A' 不刷新点「插件管理」→ plugins 分页 + builtin-types 两个 API 收 401 code=10208「令牌已注销」→ 拦截器 POST /v1/auth/refresh → HTTP 401（family 已撤销）→ 确定性登出落 /login + 提示「登录状态已失效，请重新登录」→ **全量 storage dump：localStorage=[] 、sessionStorage=[]**。PASS（07-r3-refresh-cleanup.png + storage json）。
2. **防复活二次导航**：5s 后再导航 /v2/overview 仍被挡落 /login?redirect=/v2/overview，storage 三空，refresh 总请求维持 1 不增。PASS（07b-anti-revive.png + storage json）。
3. **boot 刷新路径互顶**：A'' 登录 → B' 登录互顶 → A'' 整页导航 → boot refresh → HTTP 401 code=10200「未定义的 TokenType: refresh」→ 落 /login?redirect=/v2/overview 带提示「登录状态已失效，请重新登录」→ storage 三空。PASS（07c-boot-path-kick.png + evidence json）。
- R3 关闭项（logoutToLogin 补清 gw4j_refresh）**保持关闭**：SPA 路径被踢后 localStorage/sessionStorage 双空，无任何残留键。

## 用例结果表（脚本 9+2 步，全 PASS；套件 15 例 7 过 / 8 败同构）
| # | 用例 | 脚本 | 套件 | 证据 |
|---|------|------|------|------|
| 1 | 登录页渲染（品牌三层/用户名/密码/记住我默认勾选/登录按钮） | PASS | 01-01 FAIL（旧文案「Gateway4j 后台」） | 01-login.png |
| 2 | 错误口令→「用户名或密码错误」+ 停留 /login + 无 token 残留 | PASS | 01-03/01-12 FAIL（旧选择器 `.auth-error`） | 02-wrong-pass.png |
| 3 | 正确登录落地 /v2/routes/topology + 40s 稳定无回跳 | PASS | 01-04 FAIL（URL 锚 `/v2/routes$`） | 03-landing.png |
| 4 | 守卫：未登录访问 /v2/plugins → /login?redirect=/v2/plugins | PASS | 01-05 PASS | 04-guard.png |
| 5 | 记住我 + reload 会话保持（仍在 topology，画布全量渲染） | PASS | 01-06 FAIL（同 01-04 锚） | 05-remember-reload.png |
| 6 | 登出 → v2-logout → /login，token+refresh 四向全清 + reload 仍被挡 | PASS | 01-07/01-08 PASS | 06-logout.png、06b、06-storage-dump |
| 7 | SPA 互顶被踢 + refresh 清理（storage 双空） | PASS | （script 专属） | 07-before-kick.png、07-r3-refresh-cleanup.png + 2 份 json |
| 7b | 防复活二次导航 | PASS | （script 专属） | 07b-anti-revive.png + json |
| 7c | D-01 boot 刷新路径互顶 | PASS | （script 专属） | 07c-boot-path-kick.png + json |
| 8 | 未知路由 404 页（404/页面不存在/返回首页 CTA） | PASS | 01-14 PASS | 08-not-found.png |
| — | 套件其余 PASS：01-02 空表单拦截 / 01-13 记住我决定 refresh 存储位置 / 01-15 已登录访问 /login 不重复登录 | — | PASS | test-report/2026-12-16-01/screenshots/01-auth/ |
| — | 套件其余 FAIL：01-09/01-10（`.v2-side`/旧顶栏断言）/ 01-11（`.fc-theme-switcher` 非常驻） | — | FAIL（资产过时） | 同上目录 *FAIL.png |

## 失败与定性
- **产品缺陷 0 条**：脚本 9+2 步全 PASS，套件 8 败全部与 R2/R3 逐例同名同因（断言旧 UI），产品行为由脚本步 1-8 全部佐证正常。019da6e 未动 auth 域，本轮无新增缺陷、无回归、无 flaky（套件 flaky=0）。
- **测试资产过时 8 处**（与 R3 名单逐例一致，未恶化未好转）：01-01 旧文案、01-03/01-12 旧选择器 `.auth-error`、01-04/01-06 URL 锚 `/v2/routes$`（FAIL log 全 200 佐证登录实际成功）、01-09/01-10 `.v2-side`/旧顶栏结构、01-11 `.fc-theme-switcher` 常驻前提。套件判定：**与 R3 完全同构，无变化**。

## 优化观察（供优化文档引用，均与 R3 一致，维持观察）
1. **拓扑画布首载渲染时序竞态持续存在**：07-before-kick（登录后立即截图）画布近空仅顶部一条虚线 + 右上「同步中」chip；03-landing（40s 后）已全量渲染（zoom 100%、四层节点 + 插件链 9 行齐全）。与 R3 观察 1 相同，仍建议 BL-B 以首屏 3s/10s/40s 三点采样定界。
2. 被踢提示为一次性旗标：07c/07-r3 有提示、07b 二次进入登录页无提示——与 R3 观察 2 一致（符合设计）。
3. 登录页品牌三层重复（标题 Gateway4j / 副标题 企业级 API 网关控制台 / 页脚 Gateway4j 控制台）与前几轮相同，仍可精简（01-login.png）。
4. 顶栏「退出登录」仍为常驻普通按钮无二次确认（08-not-found.png 可见），与前几轮一致。
5. 错误密码提示清晰、表单值保留（admin + 密码点可见）、不跳转、失败登录无任何 token 残留（02-wrong-pass.png + storage dump 佐证）。

## 环境备注
- 栈：HEAD 019da6e（9301 admin=58956 / 9300 gateway=59071 / 9302 vite=59143，10:32 部署），全程在线；本轮未触碰任何服务配置，未改任何代码（工作区保持 clean）。
- 登录消耗：脚本 6 次（成功 5：主会话 1 + SPA 场景 A'/B 2 + boot 场景 A''/B' 2；失败 1：错密），全程未遇 429/10500，60s 退避未激活；套件另按自身 loginV2 节奏消耗（未精确计数，R3 口径约 13 次）。
- console error / 意外 4xx-5xx：SPA 场景 3 条 console「Failed to load resource: 401」为浏览器对 401 的原生日志非 JS 错误；4xx 共 4 条均为互顶取证中的预期 401（plugins 分页 + builtin-types + SPA refresh 401 code=10208 令牌已注销 / boot refresh 401 code=10200 未定义的 TokenType: refresh）；无 5xx、无 pageerror、无网络层失败。
- 干净度：本线仅登录/浏览/读 API，未创建路由/插件等业务数据；活行基线不动（插件 9 / 绑定 9 / 路由 10 与 03-landing 拓扑节点一致）；套件 global-teardown 自清理正常（snapshots-before.json 对照无残留），无需人工清理。
- 脚本与原始证据：/tmp/gw4j-regress4/BL-A/（bl-a4.cjs 由 R3 bl-a3.cjs 仅改产物路径/HEAD 标注/错密口令衍生；截图 12 张全数 Read 核验非白屏；*-evidence.json 8 份、*-storage.json 5 份、steps-summary.json）。
- test-report 目录：本轮套件跑批 = /Users/justin/codes/funcommons/gateway4j/test-report/2026-12-16-01/（results.json + screenshots/01-auth/ 每例截图与 log）；仓内既有 test-report/2026-12-15-05/07/ 为会话开始前已存在目录，非本线产物。

## 清理
本线无业务数据写入（仅登录/浏览/读 API），无 offline→delete 需求；套件 global-teardown 自清理正常，无遗留。
