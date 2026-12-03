# ADR-005：管理面写端点限流——注解 + yml path-patterns 双钉

## 状态

已采纳（2026-12-03，S18-B3；契约 §16.1）

## 背景

framework4j-rate-limit 的 `@RateLimit` 注解并非独立生效：拦截器只注册到 yml `framework4j.rate-limit.path-patterns` 列出的路径上，注解只有在 patterns 内才被读取；patterns 外的注解方法静默空转，未注解方法按 `default-limit` 兜底。S18-B3 调研发现 55 个变更端点仅 10 个有 `@RateLimit`，且 patterns 只收了 5 条写护栏路径——实播 `PATCH /v1/plugins/{id}` 连打 31 次零 429，控制器里 33 个注解端点整颗空转。framework4j 默认白名单还含 `/v1/auth/login` 与 `127.0.0.1`，不显式清空则限流在本机与登录口双双失效。候选方案：

1. **只靠端点注解**：按端点定差异化额度，但 patterns 外不生效（实播证伪）
2. **只靠 patterns + 全局 default-limit**：生效但无法按端点定额度（回滚与普通写一个额度）
3. **注解定额度 + patterns 收口全覆盖 + 双层测试钉**：两者互为条件，测试防漂移

## 决策

采用方案 3：

- patterns 收口 8 条：`/v1/auth/** /v1/routes/** /v1/plugins/** /v1/users/** /v1/roles/** /v1/config/** /v1/v2/debug/** /v1/open/**`，覆盖全部注解端点；`default-limit` 100→600 兜底 patterns 内未注解的读接口（key 含 `{ip}:{path}`，E2E 单 IP 不自伤，600/min 仍是防滥用刹车）
- 端点注解定差异化额度：回滚 2/min/IP、调试台回放 10/min/IP、用户与角色写 20/min/IP、插件 PATCH 30/min、登录 10/min/IP、OpenAPI 按 key 单独口径；`AuthController#refresh` 白名单不叠方法级限流（refresh 家族吊销自保护，在先决策）
- `whitelist-paths` / `whitelist-ips` 显式清空（framework4j 默认白名单会令限流失效）
- 双层运行时钉：`WriteEndpointRateLimitArchTest`（ArchUnit：变更端点必须带 `@RateLimit`）+ `WriteEndpointRateLimitCoverageTest`（遍历 `RequestMappingHandlerMapping`：注解端点必须被 pattern 覆盖——首次红列出 33 个空转端点；再真打 31 次断言第 31 次 429/10500）

## 理由

- 注解与 patterns 是 framework4j 的隐式契约，任何一半缺失都**静默失效**——只有把两半钉在一起的测试才能防漂移：新增注解端点不补 pattern 直接红（CoverageTest），新增变更端点不带注解直接红（ArchTest）
- default-limit 兜底让漏注解的读接口也有刹车，代价只是把额度从 100 提到 600 以免误伤回归流量

## 后果

- **正面**：41 处 `@RateLimit`（S18-B3 落地时）全量真生效；差异化额度覆盖破坏性操作（回滚最低）
- **负面**：patterns 是路径级粗粒度——新增写路径必须同步进 patterns，否则只剩 600/min 兜底；E2E 对 `POST /v1/routes` / `POST /v1/plugins` 的突发量需终局全量验证（终局实播零误伤，9301 全程 0 条 10500）
- **被否决**：方案 1（33 个注解端点实播空转）；方案 2（回滚/回放无法单独压额度）；保留 framework4j 默认白名单（login 与 127.0.0.1 直通 = 限流失效）
- **实播证据**：契约 §16.1 S18-B3（31 连 PATCH 零 429 → 读 framework4j 源码定根因；修复后第 31 次 429/10500；回滚 2/min 与插件 PATCH 30/min 实锤；终局 114 过且 9301 零 10500）；admin-boot yml `rate-limit` 段注释（「E1 坑」全文）
