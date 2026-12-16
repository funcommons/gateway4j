# BL-A 登录与会话（第三轮 @46828e1，2026-12-15 22:26 部署栈）

## 结论（一行）
refresh 清理卫生项**已修复**（46828e1 logoutToLogin 补清 gw4j_refresh：SPA 路径被踢后 localStorage/sessionStorage 全量 dump 双空，键值证据见专节）；D-01 三件套（boot 刷新路径 / SPA 路径 / 防复活）复测全过不回归；脚本 9+2 步全 PASS（0 产品缺陷）；套件 15 例 7 过 / 8 败（与 R2 逐例同名同构，266s 同时长，8 败全部为测试资产过时）；合计产品缺陷 0 条、测试资产过时 8 处、环境因素 0、残缺口清零。

## refresh 清理验证专节（46828e1「refresh cleanup」，本票核心）

### 结论：已清（R2 残缺口关闭）
- **代码侧**（只读核实）：http.ts `logoutToLogin()` 在 `setToken(null)` 后新增 `localStorage.removeItem('gw4j_refresh')` + `sessionStorage.removeItem('gw4j_refresh')`，键名与实际存储键（store/auth.ts 读写 `gw4j_refresh`）完全一致，无遗漏键名。
- **行为侧（SPA 路径实测）**：A' 登录（记住我=true）→ B 登录互顶 → A' 不刷新点「插件管理」→ 2 个 API 收 **401 code=10208「令牌已注销」**（plugins 分页 + builtin-types）→ 拦截器 POST /v1/auth/refresh → **HTTP 401**（family 已撤销）→ 确定性登出落 /login + 提示「登录状态已失效，请重新登录」→ **storage 全量 dump：localStorage = {} 、sessionStorage = {}**（被踢前 localStorage 恰为 ['gw4j_token','gw4j_refresh'] 两键，dump 前后对照成立）。
- **boot 刷新路径旁证**：同流程 A'' 整页导航触发 boot refresh → 401 → 落登录页带提示 → storage 同样三空（该路径 R2 已干净，本轮保持干净）。
- 残留 refresh token 无法复活的方向上本轮再添一层保险：即便有残留也会被 family 撤销挡下（07b 防复活 PASS），现在连残留本身都没有了。

## 用例结果表

| # | 用例 | 来源 | 结果 | 证据/说明 |
|---|------|------|------|------|
| 1 | 登录页渲染（品牌/用户名/密码/记住我/登录按钮） | suite 01-01（败：断言旧文案「Gateway4j 后台」）/ script 步1 | suite FAIL / script PASS | test-report/2026-12-15-06/screenshots/01-auth/01-01_*FAIL.png；01-login.png（新文案三层全渲染） |
| 2 | 空表单提交被前端拦截 | suite 01-02 | PASS | 01-02-empty-submit-rejected.png |
| 3 | 错误口令→可见提示不跳转 | suite 01-03（败：旧选择器 `.auth-error`，现 `.auth-notice--error`）/ script 步2（「用户名或密码错误」+停留 /login+无 token 残留） | suite FAIL / script PASS | 01-03_*FAIL.png；02-wrong-pass.png |
| 4 | 正确凭证登录落地应用壳 | suite 01-04（败 90s：loginV2 显式传 `/v2/routes`，urlRe `/v2/routes$` 永不匹配现落地 `/v2/routes/topology`；FAIL log 全 200）/ script 步3（落 topology，40s 稳定无回跳） | suite FAIL / script PASS | 01-04_*FAIL.png；03-landing.png |
| 5 | 守卫重定向保留 redirect | suite 01-05 / script 步4（/v2/plugins → /login?redirect=/v2/plugins） | PASS / PASS | 01-05 png；04-guard.png |
| 6 | 记住我+reload 会话保持 | suite 01-06（败 90s：同 01-04 锚问题）/ script 步5（reload 后仍在 topology，画布全量渲染） | suite FAIL / script PASS | 01-06_*FAIL.png；05-remember-reload.png |
| 7 | 登出→双清+reload 仍被挡 | suite 01-07/01-08 / script 步6+6b（v2-logout → /login，ls/ss token+refresh 四向全清，reload 仍在 /login） | PASS / PASS | 01-07/01-08 png；06-logout.png、06b-logout-reload.png、06-logout-storage-dump.json |
| 8 | 侧栏/顶栏壳断言 | suite 01-09/01-10（败：断言 `.v2-side` 侧栏与 `v2-breadcrumb-current`/`v2-topbar-notice`/`v2-top-avatar`，现 UI 为顶栏横向 `.v2-nav`） | FAIL | 01-09/01-10 *FAIL.png |
| 9 | 主题/语言切换器可达 | suite 01-11（败：`.fc-theme-switcher` 非常驻，popover 懒渲染） | FAIL | 01-11_*FAIL.png |
| 10 | 登录失败不残留 token | suite 01-12（败：同 01-03 旧选择器）/ script 步2 佐证行为正常 | FAIL / script PASS | 01-12_*FAIL.png |
| 11 | 记住我决定 refresh 存储位置 | suite 01-13（未勾选→sessionStorage） | PASS | 01-13-remember-me-storage.png |
| 12 | 未知路由 404 页 | suite 01-14 / script 步8（复用 B 会话：404/页面不存在/返回首页 CTA 全渲染） | PASS / PASS | 01-14 png；08-not-found.png |
| 13 | 已登录访问 /login 不重复登录 | suite 01-15 | PASS | 01-15 png |
| 14 | refresh 清理验证（SPA 路径互顶被踢后 storage dump） | script 步7 | **PASS（R2 残缺口，本轮关闭）** | 07-before-kick.png + 07-r3-refresh-cleanup.png + 07-r3-refresh-cleanup-storage.json |
| 15 | 防复活二次导航 | script 步7b（5s 后再导航仍被挡，refresh 总请求不增） | PASS | 07b-anti-revive.png + 07b-anti-revive-storage.json |
| 16 | D-01 boot 刷新路径互顶（复测） | script 步7c（A''→B' 互顶→整页导航→boot refresh 401→落登录页带提示+三空） | PASS | 07c-boot-path-kick.png + 07c-boot-path-evidence.json |

## 套件对照与失败定性

### 套件 15 例：7 过 / 8 败 —— 与 R2/R1 完全同构，全部【测试资产过时】
- 跑批目录 test-report/2026-12-15-06：results.json expected 7 / unexpected 8 / skipped 0 / flaky 0，duration 266s（与 R1 2026-12-15-01、R2 bla-r2-suite 逐秒同长）。
- 8 败名单与 R2 完全一致：01-01/01-03/01-04/01-06/01-09/01-10/01-11/01-12。`46828e1` 只动 6 个 UI 文件 + 2 个后端（未动 01-auth.spec.ts 与 helpers），故断言原样复现：旧文案「Gateway4j 后台」（01-01）、旧选择器 `.auth-error`（01-03/01-12）、URL 锚 `/v2/routes$`（01-04/01-06，FAIL log 全 200 佐证登录实际成功）、`.v2-side`/`v2-breadcrumb-current` 等（01-09/01-10）、`.fc-theme-switcher` 常驻前提（01-11）。
- 无产品缺陷、无环境因素：本轮未做失败项重跑（R2 已做，8 败逐例确定性复现 0 flaky 的结论沿用）；现产品行为由脚本步 1-6b/8 全部佐证正常。

### 互顶相关：R2 两个缺陷项状态
- D-01（登录吊销旧 family）：维持已修复，本轮 boot/SPA/防复活三路径复测全过，无回归。
- R2 卫生级残缺口（logoutToLogin 不清 gw4j_refresh）：本轮确认已修复，见专节，残缺口清零。

## 优化观察（供优化文档引用）
1. **拓扑画布首载渲染时序竞态持续存在**：07-before-kick（登录后立即截图）画布近空仅一条虚线；03-landing（40s 后）已全量渲染（zoom 100%、网关集群/域名/路径/服务/插件链 9 行齐全）。与 R2 观察 1（40s 仍空、reload 才恢复）相比本轮 40s 窗口内自愈——现象为时序型而非稳定复现，建议 BL-B 以首屏 3s/10s/40s 三点采样定界。
2. 被踢提示为一次性旗标：07c/07-r3 有提示、07b 二次进入登录页无提示——与 R2 观察 5 一致（符合设计，保留观察项）。
3. 登录页品牌三层重复（标题/副标题/页脚）与前两轮相同，仍可精简（01-login.png）。
4. 顶栏「退出登录」仍为常驻普通按钮无二次确认（08-not-found.png 可见），与前两轮一致。
5. 错误密码提示「用户名或密码错误」展示清晰、表单值保留、不跳转，且失败登录无任何 token 残留（02-wrong-pass.png + storage dump 佐证）。

## 环境备注
- 栈：HEAD 46828e1（9301 admin / 9300 gateway / 9302 vite，22:26 部署），全程在线；本轮未触碰任何服务配置。
- 登录消耗：脚本 6 次（成功 5：主会话 1 + SPA 场景 A'/B 2 + boot 场景 A''/B' 2；失败 1：错密）；套件 ≈13 次（loginV2 自带 25s 限流退避）。全程未遇 HTTP 429/10500，脚本自带 60s 退避未激活。
- console error / 意外 4xx-5xx：唯一 4xx 为互顶取证中的预期 401（SPA 场景 plugins×2 + refresh×1 共 3 条、boot 场景 refresh×1）；SPA 场景 3 条 console「Failed to load resource: 401」为浏览器对 401 的原生日志，非 JS 错误。无 5xx、无 pageerror、无网络层失败。
- 干净度：本线仅登录/浏览/读 API，未创建路由/插件等业务数据；套件 global-teardown 自清理正常（snapshots-before.json 对照无残留），无需人工清理。
- 脚本与原始证据：/tmp/gw4j-regress3/BL-A/（bl-a3.cjs、01~08 + 07b/07c 截图 12 张全数 Read 核验非白屏、*-evidence.json、*-storage.json 5 份、steps-summary.json）。
- test-report 目录：本轮套件跑批 = /Users/justin/codes/funcommons/gateway4j/test-report/2026-12-15-06/（results.json + screenshots/01-auth/ 每例截图与 log.txt）；仓内既有 test-report/2026-12-15-05/ 为会话开始前已存在的未跟踪目录，非本线产物。

## 清理
本线无业务数据写入（仅登录/浏览/读 API），无 offline→delete 需求；套件 global-teardown 自清理正常。
