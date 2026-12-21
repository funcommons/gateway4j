# 业务线 01：认证登录与外壳导航（auth-shell）回归报告

- 日期：2026-12-21（UTC 04:31–04:37）｜环境：admin-boot 9301 / vite 9302 / gateway 9300 / pg-17（实测在跑）
- 范围：未登录重定向、登录页渲染、校验与错误密码、正确登录与外壳、记住我、已登录访问 /login、侧栏导航（3 主页面 + 2 开发者叶子 + 插件编辑页高亮）、404 兜底、多语言切换、退出登录、整页刷新稳定性、后退/前进与深链
- 方式：Playwright（仓内 `@playwright/test`，headless Chromium 1440×900），仅浏览器 UI 登录（4 次成功 + 1 次错误密码尝试），只读操作，未改任何种子数据

## 结果总览

| 指标 | 数值 |
|---|---|
| 用例总数 | 12 |
| PASS | 11 |
| FAIL | 1（L1-06，缺陷 D-01） |
| BLOCKED | 0 |
| 缺陷 | 1（D-01，P3） |
| DB 复核 | 15\|9\|20\|12（与基线一致） |

## 用例结果表

| 用例 | 名称 | 结果 | 关键证据 | 摘要 |
|---|---|---|---|---|
| L1-01 | 未登录访问受保护页重定向到登录页 | PASS | `L1-01-login-page.png` | `/v2/routes/topology` → `/login?redirect=/v2/routes/topology`，redirect 参数保留 |
| L1-02 | 登录页渲染完整性 | PASS | `L1-02-login-render.png` | 品牌 Gateway4j、欢迎回来、用户名/密码输入、记住我(默认勾选)、语言入口、登录按钮均可见；title=`Gateway4j`；无忘记密码/帮助入口（仅记录） |
| L1-03 | 登录校验与错误密码提示 | PASS | `L1-03-01-empty-submit.png`、`L1-03-03-wrong-password.png` | 空提交/仅填用户名 → “请输入用户名和密码”；错误密码(1 次) → “用户名或密码错误”；不跳转、不写 token |
| L1-04 | 正确登录与外壳渲染 | PASS | `L1-04-shell-topology.png` | 落地 `/v2/routes/topology`；侧栏 路由拓扑/插件管理/监控大盘/开发者(在线 API 文档、SKILL)；顶栏语言切换+退出登录；title=`路由拓扑 · Gateway4j`；0 console error |
| L1-05 | 「记住我」token 存储位置 | PASS | `L1-05-remember-checked.png`、`L1-05b-remember-unchecked.png` | 勾选：gw4j_token/gw4j_refresh 均在 localStorage；取消勾选：refresh 只在 sessionStorage、不写 localStorage（access token 仍固定写 localStorage，观察项） |
| L1-06 | 已登录访问 /login 行为 | **FAIL** | `L1-06-login-while-authed.png` | 已登录直接访问 `/login` 仍停留在登录页并显示表单，未跳回 `/v2/routes/topology` → 缺陷 D-01 |
| L1-07 | 侧栏导航：3 主页面 + 2 开发者叶子 + 插件编辑高亮 | PASS | `L1-07-api-docs.png`、`L1-07-editor--21.png` | 5 个导航目标 URL/根 testid（rt-root/plg-page/mon-page/developer-api-docs/developer-skill）/菜单高亮/标题均正确；`/v2/plugins/editor/-21` 高亮「插件管理」，title=`插件编辑器 · Gateway4j`，插件 安全水印插件(watermark) 表单/指南/动态放行编辑器正常（未点保存） |
| L1-08 | 未知路径 NotFound 页与返回首页 | PASS | `L1-08-notfound.png`、`L1-08-after-home.png` | `/v2/nonexistent-regression-path` 显示 404/页面不存在/描述 + 「返回首页」，点击回到 `/v2/routes/topology` 且 rt-root 可见 |
| L1-09 | 多语言切换（zh-CN → en-US → zh-CN）与持久化 | PASS | `L1-09-en-us.png`、`L1-09-zh-cn.png` | 切英文：`html lang=en-US`、`localStorage.gw4j_lang=en-US`、侧栏 Route Topology/Plugin Management/Monitoring/API Docs/SKILL、退出=Sign out、title=`Route Topology · Gateway4j`；刷新后仍英文且未被踢；切回中文全部还原 |
| L1-10 | 退出登录清理会话与受保护页访问控制 | PASS | `L1-10-after-logout.png`、`L1-10-protected-redirect.png` | 点退出 → `/login`；localStorage/sessionStorage 中 gw4j_token/gw4j_refresh 均清除；直接访问 `/v2/routes/topology` → `/login?redirect=/v2/routes/topology`；后退 2 次均只见登录页，无受保护内容泄漏 |
| L1-11 | 已登录整页刷新稳定性（连续 reload 4 次） | PASS | `L1-11-reload-final.png` | 4 次 reload 均停留 `/v2/routes/topology`、rt-root 可见、0 console error、0 failed response；未复现已知刷新竞态 |
| L1-12 | 浏览器后退/前进与直接 URL 深链 | PASS | `L1-12-deeplink-monitor.png` | 拓扑→插件→监控 后：后退→插件(高亮 插件管理)、后退→拓扑(高亮 路由拓扑)、前进→插件、前进→监控；直接打开 `/v2/monitor` 正常进入且高亮「监控大盘」 |

## 缺陷详情

### D-01（P3，L1-06）已登录状态下访问 `/login` 仍停留在登录页，未自动跳回 `/v2/routes/topology`

- **复现步骤**：UI 登录（admin/admin123，记住我默认勾选）→ 落地 `/v2/routes/topology`（持有有效 token）→ 地址栏直接访问 `http://localhost:9302/login`
- **预期**：已登录用户访问 `/login` 自动重定向到 `/v2/routes/topology`（或 `redirect` 指定页）
- **实际**：停留在 `http://localhost:9302/login`，`title="Gateway4j"`，渲染完整登录表单（无外壳）；未跳转、无任何提示（无 console error / 无 4xx）
- **影响**：用户误点/手输 `/login` 会看到空白登录表单；若再次提交登录，因单会话互顶会撤销当前会话（refresh family 被吊销）。属 UX 缺陷，不阻塞主流程。
- **证据**：

![L1-06 已登录访问 /login 仍停留在登录页](evidence/01-auth-shell/L1-06-login-while-authed.png)

- **根因定位（源码核对）**：`gateway4j-admin-ui/src/router/index.ts` 的 `beforeEach` 仅拦截 `to.meta.requireAuth && !auth.isLogin`，`/login` 路由无 `requireAuth` 且未对已登录用户做反向重定向；`src/views-v2/auth/Login.vue` 的 `onMounted` 只消费 `gw4j_kicked` 提示，未检查 `auth.isLogin`。
- **修复意见**：
  1. 在 `router.beforeEach` 中增加：`if (to.name === 'Login' && auth.isLogin) return { path: safeRedirect(to.query.redirect) || '/v2/routes/topology' }`，其中 `safeRedirect` 复用 `Login.vue` 的站内白名单校验（`startsWith('/') && !startsWith('//')`）；
  2. 或在 `Login.vue` `onMounted` 检测 `auth.isLogin` 后 `router.replace('/v2/routes/topology')`（首选路由守卫方案，避免登录页闪现）；
  3. 补充单测：已登录访问 `/login`（带/不带 redirect、含外站 redirect）应跳到站内目标。

## 观察与非缺陷记录

- 登录页无“忘记密码 / 帮助”入口（按任务说明仅记录，不判缺陷）。
- 「记住我」取消勾选时仅 `gw4j_refresh` 落 `sessionStorage`，`gw4j_token`（access token，2h）仍固定写 `localStorage`（`src/api/http.ts` 的 `getToken/setToken` 写死 localStorage）。符合当前实现，不判缺陷，但“不记住我”时 access token 仍会跨标签页/重启保留，建议后续评估。
- 英文态下拓扑画布中的插件显示名/路由备注仍为中文（属 DB 数据字段，不随 i18n 切换），界面框架文案、侧栏、按钮、标题均已切换。
- 开发者分组默认折叠（`open=false`），需点击「开发者」展开后再点「在线 API 文档 / SKILL」。
- 已知整页刷新竞态本轮未复现：L1-11 连续 4 次 reload + L1-09 英文态 1 次 reload 均保持登录（0 console error / 0 failed response）。
- 监控大盘 SSE `/v1/monitor/stream` 在离开监控页时产生 1 次 `requestfailed net::ERR_ABORTED`，属预期，不计缺陷。
- 非缺陷的测试脚本问题：首次 L1-07 自动化运行直接点击折叠子菜单中的隐藏项导致 click 超时（45s），改为先展开「开发者」后重跑通过，并用独立只读登录复核编辑器 DOM（name=安全水印插件、pluginId=watermark、高亮 插件管理）；异常截图已清理。

## 修复意见汇总

1. **D-01（必做，小改动）**：`router.beforeEach` 增加“已登录访问 /login → 跳回站内 redirect 或 /v2/routes/topology”，并补单测。
2. **建议（可选）**：评估「记住我」关闭时 access token 是否也应改存 `sessionStorage`，与 refresh token 行为一致。
3. **建议（可选）**：为登录页补充“忘记密码/帮助”说明文案或隐藏入口（视产品定位）。

## 清理与证据

- 浏览器上下文已登出并关闭（每个 headless context 独立，不污染用户浏览器）；语言已保持 zh-CN（L1-09 末尾已切回，新 context 默认中文）。
- 未创建/修改/删除任何路由、插件、绑定、条件；未点击任何保存/发布按钮；DB 复核计数 `15|9|20|12` 与基线一致。
- PASS 用例仅保留 1–2 张关键截图，其余临时截图已删除；FAIL 用例 L1-06 保留最终状态截图；证据目录 `test-report/2026-12-21-01/evidence/01-auth-shell/`。
