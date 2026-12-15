# BL-A 登录与会话

## 结论（一行）
脚本 9 步 **8 过 / 1 败**（互顶踢下线不生效=产品缺陷 1 条）；套件 15 例 **7 过 / 8 败**（8 败全部定性为测试资产过时，0 环境因素）；合计产品缺陷 1 条、测试资产过时 8 处、待观 0。

## 用例结果表

| # | 用例 | 来源(suite/script) | 结果 | 证据 |
|---|------|------|------|------|
| 1 | 登录页渲染（品牌/用户名/密码/记住我/登录按钮） | suite 01-01（**败**：断言旧文案「Gateway4j 后台」，现页为「Gateway4j」+副标题「企业级 API 网关控制台」+页脚「Gateway4j 控制台」）/ script 步1（新文案全渲染） | suite FAIL / script PASS | test-report/2026-12-15-01/screenshots/01-auth/01-01_*FAIL.png；/tmp/gw4j-regress/BL-A/01-login.png |
| 2 | 空表单提交被前端拦截 | suite 01-02 | PASS | test-report/2026-12-15-01/screenshots/01-auth/01-02-empty-submit-rejected.png |
| 3 | 错误口令→可见错误提示且不跳转 | suite 01-03（**败**：断言旧选择器 `.auth-error`，现为 `.auth-notice--error`）/ script 步2（提示「用户名或密码错误」、停留 /login） | suite FAIL / script PASS | 01-03_*FAIL.png；/tmp/gw4j-regress/BL-A/02-login-wrong-pass.png |
| 4 | 正确凭证登录成功进入应用 | suite 01-04（**败**：90s 超时，见失败 2）/ script 步3（登录→落 /v2/routes/topology，壳渲染，40s 稳定观察无回跳） | suite FAIL / script PASS | 01-04_*FAIL.png + error-context.md；/tmp/gw4j-regress/BL-A/03-landing.png |
| 5 | 守卫：未登录访问受限页弹回 /login（保留 redirect 参数） | suite 01-05（/v2/overview）/ script 步4（/v2/plugins，redirect 参数保留） | suite PASS / script PASS | 01-05-guard-redirect-to-login.png；/tmp/gw4j-regress/BL-A/04-guard-redirect.png |
| 6 | 登录后整页刷新会话保持 | suite 01-06（**败**：90s 超时，同失败 2）/ script 步5（记住我勾选，reload 后仍在 /v2/routes/topology，未出现被踢回登录页） | suite FAIL / script PASS | 01-06_*FAIL.png；/tmp/gw4j-regress/BL-A/05-remember-reload.png |
| 7 | 顶栏登出按钮→回 /login、token 清空；刷新后仍被挡 | suite 01-07、01-08 / script 步6 | PASS | 01-07/01-08 png；/tmp/gw4j-regress/BL-A/06-logout.png、07-logout-reload.png |
| 8 | 应用壳导航入口渲染 | suite 01-09（**败**：断言旧 `.v2-side` 侧栏；重设计后为顶栏横向 `.v2-nav`，无侧栏、无 `.v2-nav-item-label`） | suite FAIL | 01-09_*FAIL.png |
| 9 | 顶栏面包屑/通知/头像 | suite 01-10（**败**：`v2-breadcrumb-current`/`v2-topbar-notice`/`v2-top-avatar` 均已不存在；现顶栏仅 品牌/导航/外观/语言/退出登录） | suite FAIL | 01-10_*FAIL.png |
| 10 | 主题/语言切换器可达 | suite 01-11（**败**：`v2-theme-switch` 存在但其内 `.fc-theme-switcher` 常驻前提不再成立——FcThemeSwitcher 默认 variant=popover，根元素只在弹层打开时渲染） | suite FAIL | 01-11_*FAIL.png |
| 11 | 登录失败不残留 token | suite 01-12（**败**：同 01-03 旧选择器；token 不残留断言未走到，由 script 步2 佐证登录失败行为正常） | suite FAIL | 01-12_*FAIL.png |
| 12 | 记住我勾选态决定 refresh 存储位置 | suite 01-13（未勾选→sessionStorage 有、localStorage 无） | PASS | 01-13-remember-me-storage.png |
| 13 | 未知路由 404 页 | suite 01-14 / script 步8（/v2/__no_such__ →「404 页面不存在…返回首页」） | suite PASS / script PASS | 01-14-unknown-route.png；/tmp/gw4j-regress/BL-A/09-not-found.png |
| 14 | 已登录访问 /login 不重复登录 | suite 01-15 | PASS | 01-15-login-when-already-authed.png |
| 15 | 单会话互顶（A 后登 B 后，A 被踢 10205） | script 步7 + 两轮定向重测（**败**，见失败 1） | script FAIL | /tmp/gw4j-regress/BL-A/08-kicked.png、08-kicked-inversion-B.png、08-kicked-inversion-B.json |

## 失败与定性

### 失败 1：单会话互顶（踢下线）完全不生效——【产品缺陷】
- **现象**：A、B 先后登录后，A 的后续带鉴权请求先收到 `HTTP 401 + code 10205「账号已在别处登录」`（互顶机制本身在工作），但前端拦截器立即用 A 自己仍有效的 refresh token 换新 access token 并重试成功——A 自动复活、永不掉线，`auth-kicked` 提示永不出现。两轮定向重测均复现（A 整页导航后 refresh 200 复活；B 被 A 的 boot 刷新反顶后同样 refresh 200 复活）。
- **机制**：① access metadata 的 Redis key 按 user 维度（application.yml `framework4j.access-token.policies.BEARER.key: user_id` → keyHash=user_id 哈希，同一用户所有登录共享同一 metadata key，每次签发覆盖 nonce）；② refresh family 按 login 会话独立，**登录时不撤销既有 family**（framework4j RefreshTokenService 只有 family 重放撤销，无登录踢出；gateway4j-admin `AuthController.login` 只调 `generateTokenPair`，未调用框架 v2.1 已有的按 UID 踢出能力）。
- **证据路径**：/tmp/gw4j-regress/BL-A/08-kicked-inversion-B.json（两条 401 code=10205 响应体 + 紧随的 refresh 200 + 重试 200 全过程）、08-kicked.png（A 未被踢仍在插件页）、08-kicked-inversion-B.png（B 自动复活后的插件页）；代码定位 gateway4j-admin/src/main/java/fun/commons/gateway4j/admin/controller/AuthController.java（login 无 revoke 调用）。
- **影响**：单管理员账号可无限并存会话；S13-U1 建的 `data-testid="auth-kicked"`「已在别处登录」提示与 http.ts 的 10205 确定性登出路径实际不可达；安全语义（单会话互顶）失效。
- **修复意见（不改代码，仅建议）**：登录成功签发 token pair 前先按 user_id 踢出全部既有 token（含各 refresh family），或 refresh 时校验 family 仍属该用户活跃集合；并补一条互顶回归用例（当前套件 01-auth 无互顶用例）。

### 失败 2：套件 01-04 / 01-06 90s 超时（含「空登录页」现象）——【测试资产过时】
- **现象**：两例均超时于 loginV2 重试循环；FAIL 截图为空表单登录页。诊断日志显示登录 POST 200、拓扑页 API 全 200（登录实际成功）。
- **根因（两层叠加，均在测试资产侧）**：① URL 锚 `/v2/routes$` 永不匹配——路由重设计后 `/v2/routes` 已是 redirect → `/v2/routes/topology`（src/router/index.ts），loginV2 等 30s 超时后进入重试；② 重试的兜底点击 `getByRole('button', { name: '登录' })` 是子串匹配，此时页面已在壳内，点到顶栏「退出**登录**」按钮 → 强制登出回 /login——即 FAIL 快照里空登录页的来源。
- **证据路径**：test-report/2026-12-15-01/screenshots/01-auth/01-04_*FAIL.png、01-06_*FAIL.png 及对应 FAIL.log.txt（全 200 无 4xx）；gateway4j-admin-ui/e2e-regression/helpers.ts loginV2。
- **修复意见**：loginV2 的 URL 锚改 `/v2/routes/topology`；兜底点击加 `exact: true`（或锚定 `.auth-page` 容器内按钮）。01-04 的 `.rt-table`/`route-row-` 断言需改访问 /v2/plugins 或新路由语义表。

### 失败 3~8（归一组）：套件选择器/文案未跟随 UI 重设计——【测试资产过时】
- 01-01 断言「Gateway4j 后台」（现文案已改）；01-03/01-12 断言 `.auth-error`（现 `.auth-notice--error`）；01-09 断言 `.v2-side`/`.v2-nav-item-label`（顶栏横向导航后不存在）；01-10 断言 `v2-breadcrumb-current`/`v2-topbar-notice`/`v2-top-avatar`（已从顶栏移除）；01-11 断言 `.fc-theme-switcher` 常驻（现默认 popover 懒渲染）。
- 证据路径：test-report/2026-12-15-01/screenshots/01-auth/ 对应 FAIL png/log + test-results/ 各 error-context.md（含失败时页面快照，可直接比对现存 DOM）。
- 修复意见：按现 DOM 更新选择器与文案（错误条 `.auth-notice--error`、顶栏 `.v2-nav-item`、壳 `.v2-shell`）；01-11 改为点开弹层后断言 `.fc-theme-switcher--popover`，或断言触发按钮存在即可。功能本体（渲染/拦截/跳转）全部正常，无产品缺陷。

## 优化观察（供优化文档引用）
1. 登录页品牌信息三层重复——品牌标题「Gateway4j」、副标题「企业级 API 网关控制台」、页脚「Gateway4j 控制台」，可精简（01-login.png）。
2. 登录失败提示「用户名或密码错误」展示清晰、不跳转；可同时聚焦用户名输入框便于改错（02-login-wrong-pass.png）。
3. 顶栏「退出登录」为常驻普通按钮、无二次确认，误点即登出；可收进下拉或加防误触（06-logout.png；测试资产已实际发生「子串误点退出登录」事故）。
4. 404 页「404 / 页面不存在 / 你访问的页面已被移动或删除 / 返回首页」结构清晰、CTA 明确（09-not-found.png）。
5. 登录默认落地 /v2/routes/topology：壳与数据正常（本轮拓扑画布有节点、非空白，与部署冒烟「画布空白」现象不一致，供 BL-B 参考）；首屏画布右侧节点被视口截断，需拖动看全（03-landing.png）。

## 环境备注
- 套件跑批目录：/Users/justin/codes/funcommons/gateway4j/test-report/2026-12-15-01（results.json：expected 7 / unexpected 8 / skipped 0 / flaky 0，duration 266s；screenshots/01-auth/ 含每例截图与 FAIL 诊断 log.txt）。
- 登录消耗：套件 ≈12 次（9 次 loginV2 + 01-13 1 次 + 01-03/01-12 失败 2 次）；脚本 9 次（主跑 5 + 互顶定向重测 2 + 方向验证 2）；合计 ≈21 次，全程未遇 HTTP 429/10500，未触发 60s 退避。
- 无环境因素失败：全程无 5xx、无网络层失败、无 console error/pageerror（各 FAIL log.txt 诊断区均为「无」）。
- 清理：本线未创建任何业务数据（仅登录与浏览），套件 global-teardown 自清理正常，无需人工清理。
- 脚本与原始证据：/tmp/gw4j-regress/BL-A/（bl-a-steps.cjs、bl-a-kick-retest.cjs、bl-a-kick-inversion.cjs、01~09 截图、*-evidence.json、steps-summary.json）。
