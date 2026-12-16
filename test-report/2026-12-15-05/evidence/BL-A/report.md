# BL-A 登录与会话（第二轮 @54c93e0，2026-12-15 17:00-17:15）

## 结论（一行）
D-01 修复**生效**（互顶后旧会话 refresh 被后端拒绝、A 落登录页带提示、token 清空、防复活成立，两条触发路径均实证）；脚本 9+2 步全 PASS（0 产品缺陷）；套件 15 例 7 过 / 8 败（与上轮同构，8 败全部定性为测试资产过时——54c93e0 只退役 04/07/08/09/11 五个 spec + helpers 两处小改，01-auth.spec.ts 本体未更新）；合计产品缺陷 0 条、测试资产过时 8 处、环境因素 0、卫生级残缺口 1 处（见 D-01 专节，不算功能缺陷）。

## D-01 验证专节（67e7348 登录时撤销旧 refresh family）

### 结论：修复生效
- **boot 整页刷新路径**（主脚本步 7）：A' 登录（记住我=true）→ B 登录互顶 → A' goto /v2/overview → boot init 发 refresh（A' 自己的旧 refresh token）→ **HTTP 401 + `{"code":10200,"message":"未定义的 TokenType: refresh"}`**（family 被撤销的下游症状，见机制注）→ 确定性登出 → 落 `/login?redirect=/v2/overview` 且 `auth-kicked` 提示可见（「登录状态已失效，请重新登录」）→ localStorage gw4j_token/gw4j_refresh 全清 → 5s 后二次导航仍被挡（07d，无复活）。
- **SPA 内导航路径**（定向复测 07e）：A' 不刷新页面直接点「插件管理」→ 2 个 API 收 **401 code=10208「令牌已注销」**（plugins 分页 + builtin-types）→ 拦截器刷新链 POST /v1/auth/refresh → **401**（family 已撤销）→ 确定性登出 → 落 /login + auth-kicked 提示。与票内描述链路「操作 401 → refresh 拒 → 落登录页」逐环吻合。
- 对照上轮：同流程 refresh 200 + 会话复活（family 当时存活）；本轮同流程 refresh 401 —— 差分证明拦截点正是登录撤销 family。

### 机制注（代码只读核实，未改任何代码）
- AuthController.login 现于签发新 pair 前 `revokePreviousFamily(admin.id())`：读 Redis `gw4j:auth:active_family:{userId}`（含进程内兜底映射）→ `RefreshTokenService.revokeFamily(prev)` → 签发后 `recordActiveFamily`。
- family 被删后 refresh 的失败形态：RefreshTokenService.refreshAccessToken 预读 family claims 为空 → 回退用 JWT 自身 type="refresh" 生成新 access → AccessTokenGenerator 抛 10200「未定义的 TokenType: refresh」→ HTTP 401。即观察到的 10200 是 family 撤销的可观测症状（10210/10211 只在 Lua 轮转阶段才可能抛出，此处未走到）。
- 提示文案为 S13-U1 通用「登录状态已失效，请重新登录」（auth.sessionExpired i18n），非逐字「账号已在别处登录」——产品现行为如此，语义满足「可见提示」。

### 证据链（/tmp/gw4j-regress2/BL-A/）
07-kicked-before.png + 07-kicked-before-tokens.json（A' 被踢前在应用、ls_token/ls_refresh 在场）；07b-refresh-revoked-evidence.json（refresh 请求体含 A' 旧 refresh_token + HTTP 401 + 10200 响应体 + tokens 全清）；07c-kicked-after.png（登录页 + warn 提示）；07d-no-revival.png + 07d-no-revival-evidence.json（5s 后二次导航仍被挡、refresh 总请求不增）；07e-inapp-kick.png + 07e-inapp-kick-evidence.json（SPA 路径：2×401/10208 → refresh 401 → kicked=true）。

### 残缺口（卫生级，非功能缺陷）
- 拦截器登出路径 `logoutToLogin()`（http.ts）只 `setToken(null)` + 置旗标 + `location.href='/login'`，**不清 gw4j_refresh**——SPA 路径被踢后 localStorage 残留已作废 refresh token（07e 实证 ls_refresh=true）。boot 路径经 store.logout() 是清的（07b 全清）。残留 token 无法复活（family 已撤销 + 毒丸/预读为空），仅卫生问题；建议 logoutToLogin 补 removeRefreshToken（不建议在本轮动代码）。

## 用例结果表

| # | 用例 | 来源 | 结果 | 证据/说明 |
|---|------|------|------|------|
| 1 | 登录页渲染（品牌/用户名/密码/记住我/登录按钮） | suite 01-01（败：断言旧文案「Gateway4j 后台」）/ script 步1 | suite FAIL / script PASS | bla-r2-suite/screenshots/01-auth/01-01_*FAIL.png；01-login.png（新文案三层全渲染） |
| 2 | 空表单提交被前端拦截 | suite 01-02 | PASS | 01-02-empty-submit-rejected.png |
| 3 | 错误口令→可见错误提示不跳转 | suite 01-03（败：旧选择器 `.auth-error`，现 `.auth-notice--error`）/ script 步2（「用户名或密码错误」+ 停留 /login） | suite FAIL / script PASS | 01-03_*FAIL.png；02-login-wrong-pass.png |
| 4 | 正确凭证登录落地应用壳 | suite 01-04（败 90s：loginV2 urlRe `/v2/routes$` 永不匹配现落地 `/v2/routes/topology`）/ script 步3（落 topology，40s 稳定无回跳） | suite FAIL / script PASS | 01-04_*FAIL.png；03-landing.png + 03-landing-tokens.json |
| 5 | 守卫重定向保留 redirect | suite 01-05 / script 步4（/v2/plugins → /login?redirect=/v2/plugins） | PASS / PASS | 01-05 png；04-guard-redirect.png |
| 6 | 记住我+reload 会话保持 | suite 01-06（败 90s：同 01-04 锚问题）/ script 步5（reload 后仍在 topology；截图含完整拓扑节点） | suite FAIL / script PASS | 01-06_*FAIL.png；05-remember-reload.png |
| 7 | 登出+token 清空；reload 仍被挡 | suite 01-07/01-08 / script 步6+6b（v2-logout → /login，gw4j_token/refresh 双清，reload 仍在 /login） | PASS / PASS | 01-07/01-08 png；06-logout.png、06b-logout-reload.png、06-logout-tokens.json |
| 8 | 侧栏/顶栏壳断言 | suite 01-09/01-10（败：断言 `.v2-side` 侧栏与 `v2-breadcrumb-current`/`v2-topbar-notice`/`v2-top-avatar`，现 UI 为顶栏横向 `.v2-nav`，均不存在） | FAIL | 01-09/01-10 *FAIL.png |
| 9 | 主题/语言切换器可达 | suite 01-11（败：`.fc-theme-switcher` 非常驻，popover 懒渲染） | FAIL | 01-11_*FAIL.png |
| 10 | 登录失败不残留 token | suite 01-12（败：同 01-03 旧选择器；行为本体由 script 步2 佐证正常） | FAIL | 01-12_*FAIL.png |
| 11 | 记住我决定 refresh 存储位置 | suite 01-13（未勾选→sessionStorage） | PASS | 01-13-remember-me-storage.png |
| 12 | 未知路由 404 页 | suite 01-14 / script 步8（复用 B 会话：404/页面不存在/返回首页） | PASS / PASS | 01-14 png；08-not-found.png |
| 13 | 已登录访问 /login 不重复登录 | suite 01-15 | PASS | 01-15 png |
| 14 | D-01 互顶（boot 刷新路径）+ 防复活 | script 步7/7d | **PASS（上轮 FAIL，已修复）** | 07-kicked-before/07b/07c/07d 四件套 |
| 15 | D-01 互顶（SPA 内导航路径） | script 07e 定向复测 | PASS | 07e-inapp-kick.png + evidence.json |

## 失败与定性

### 套件 8 败：全部【测试资产过时】，0 产品缺陷，0 环境因素
- 与上轮（ca2b16e）完全同构：同 8 例败、同 7 例过。`54c93e0` 的「retire obsolete E2E specs」只删除了 04-canvas/07-users/08-roles/09-settings/11-command-keyword 五个 spec 并把 helpers.loginV2 默认 redirect 改 `/v2/routes/topology` + 登录按钮加 `exact: true`，**01-auth.spec.ts 本体一字未改**，故其过时断言原样复现。
- helpers 的 `exact: true` 已消除上轮「重试兜底子串误点『退出登录』」的副作用（本轮 01-04/01-06 失败快照不再是登出后的空登录页），但 90s 超时仍在：01-04/01-06 显式传 `/v2/routes`，urlRe `https?://host/v2/routes$` 永不匹配现落地 `/v2/routes/topology`（helpers.ts:364），3 次重试耗尽即 90s。修复口径与上轮相同：01-04/01-06 改传 `/v2/routes/topology`（或锚放宽）+ 其余 6 例按现 DOM 改文案/选择器（`.auth-notice--error`、`.v2-nav-item`、`v2-theme-switch` 弹层语义）。
- 现产品 DOM/文案均正确（script 步1/2/3/5 逐一佐证），无功能回归。

### 互顶相关旧缺陷 D-01：【已修复】（见 D-01 验证专节）

## 优化观察（供优化文档引用）
1. **拓扑画布首载未渲染节点**：03-landing（登录后 40s 截图）画布空白、zoom 停在 20%，05-reload 后全量渲染（zoom 100%，网关集群/域名/路径/服务节点齐全）。首载渲染或 zoom 持久化/初始化时序问题，供 BL-B 复核（上轮首载正常）。
2. 拦截器登出残留已作废 refresh token（D-01 残缺口，见上）。
3. 登录页品牌三层重复（标题/副标题/页脚）与上轮相同，仍可精简（01-login.png）。
4. 顶栏「退出登录」仍为常驻普通按钮无二次确认（08-not-found.png 可见）；helpers 已加 exact:true，测试侧误触风险已消，产品侧建议收进下拉。
5. 被踢提示为一次性旗标（Login 挂载消费后即清）：07c 有提示、07d 二次进入登录页无提示——符合设计，但若用户在登录页误刷新将失去「为何被登出」的上下文，可考虑保留至下次成功登录。

## 环境备注
- 套件跑批目录：/Users/justin/codes/funcommons/gateway4j/test-report/2026-12-15-bla-r2-suite（results.json：expected 7 / unexpected 8 / skipped 0 / flaky 0，duration 266s，与上轮 2026-12-15-01 同为 266s）；失败项重跑目录：2026-12-15-bla-r2-suite-retry（见下节）。
- 本线登录消耗：套件主跑 ≈13 次 + 失败项重跑 ≈17 次（loginV2 自带 25s 限流退避）；脚本 4 次（错密 1 + 成功 3）+ SPA 定向复测 2 次 = 6 次。全程未遇 HTTP 429/10500，未人工触发 60s 退避（脚本自带退避未激活）。
- console error / 意外 4xx-5xx：全脚本各步 console=[] 唯一 4xx 为 D-01 取证中的预期 401（refresh ×2、plugins ×2/10208）；无 5xx、无网络层失败、无 pageerror。
- 干净度：本线仅登录与浏览，未创建路由/插件等业务数据；套件 global-teardown 自清理正常，无需人工清理。
- 脚本与原始证据：/tmp/gw4j-regress2/BL-A/（bl-a2.cjs、bl-a2-kick-inapp.cjs、01~08 截图、*-evidence.json、steps-summary.json）。报告 .md 首次 Write 被权限拒，按预案回退 Bash heredoc 分段落盘。

## 失败项重跑（--grep 8 败项，一次性复跑）
2026-12-15-bla-r2-suite-retry/results.json：8 败全部确定性复现（0 flaky / 0 过），时长与主跑逐例一致（01-01 15.4s / 01-03 10.3s / 01-04 90.1s / 01-06 90.1s / 01-09 10.3s / 01-10 15.3s / 01-11 15.3s / 01-12 10.2s）——纯资产性失败，非环境抖动。

## 清理
本线无业务数据写入（仅登录/浏览/读 API），无 offline→delete 需求；套件 global-teardown 自清理正常。
