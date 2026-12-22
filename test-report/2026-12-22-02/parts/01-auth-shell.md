# 复测业务线 01：认证登录与外壳导航（2026-12-22-02）

- 本轮：5 例 · PASS 5 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：1/1 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 01-D-01 | P3 | 已登录状态下访问 /login 仍停留在登录页，未自动跳回 /v2/routes/topology | ✅ 已修复 | R1-03 |  |

**01-D-01 证据（FIXED）**

![01-D-01](evidence/01-auth-shell/R1-03-login-redirect.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R1-01 | 未登录访问受保护页重定向到登录页 | ✅ PASS | 0.4s | 未登录访问 /v2/monitor → http://localhost:9302/login?redirect=/v2/monitor |
| R1-02 | 登录成功、外壳侧栏 3+2 导航与页面切换 | ✅ PASS | 1.9s | 侧栏导航：路由拓扑 插件管理 监控大盘 开发者；插件/监控/拓扑切换成功 |
| R1-03 | 已登录访问 /login 自动跳回拓扑页 | ✅ PASS | 0.2s | 已登录访问 /login → http://localhost:9302/v2/routes/topology |
| R1-04 | 退出登录清理会话与受保护页拦截 | ✅ PASS | 2.4s | 退出后 token=null；直接访问拓扑页被重定向 http://localhost:9302/login?redirect=/v2/routes/topology |
| R1-05 | 未知路径 404 与深链回归 | ✅ PASS | 3.7s | 未知路径展示 404 页面；返回拓扑正常 |

## 截图证据（通过=关键图；失败=完整证据）

**R1-01 未登录访问受保护页重定向到登录页（PASS）**

![R1-01](evidence/01-auth-shell/R1-01-anon-redirect.png)

**R1-02 登录成功、外壳侧栏 3+2 导航与页面切换（PASS）**

![R1-02](evidence/01-auth-shell/R1-02-shell-nav.png)

**R1-03 已登录访问 /login 自动跳回拓扑页（PASS）**

![R1-03](evidence/01-auth-shell/R1-03-login-redirect.png)

**R1-04 退出登录清理会话与受保护页拦截（PASS）**

![R1-04](evidence/01-auth-shell/R1-04-after-logout.png)

**R1-05 未知路径 404 与深链回归（PASS）**

![R1-05](evidence/01-auth-shell/R1-05-notfound.png)
