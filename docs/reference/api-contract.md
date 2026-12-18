# 可视化网关 - API 契约（现行口径）

> **版本说明**：本契约不再带固定版本号，**跟随仓库当前实现**（admin 模块 14 个 Controller 为事实源）。
> 历史版本号 V1.0.0–V1.3.0 的「新增/状态」表述已按现状重写；文中保留的 S10–S27 批次注记为历史演进标记，不表示版本号。
>
> **生成 / 核对方式**：`node scripts/check-api-contract.mjs`——从 `gateway4j-admin-ui/src/api/*.ts` 提取前端调用、从 `gateway4j-admin` 全部 `*Controller.java` 提取后端端点，双向比对（前端调了后端没有 → exit 1；后端有前端没调 → 仅 info）。
> **当前已知缺口（代码问题，非契约笔误）**：前端仍有 **5 处调用已删端点**——`gateway4j-admin-ui/src/api/routes.ts:229,232,258,489,495` 调 `GET/PUT /v1/routes/{id}/canvas`、`POST /v1/routes/{id}/canvas/apply`、`GET /v1/routes/{id}/versions`、`GET /v1/routes/{id}/versions/diff`（canvas/versions 随 RBAC 收口 `2f31b12` 删除，无 Controller），故该脚本当前 **exit 1**；待前端下线这些调用后自愈。本文件不为其保留端点章节。

## 1. 基础信息

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| Base URL | `/v1` |
| 认证方式 | framework4j-accesstoken JWT Bearer Token（单管理员 YML 账密；开放 API 走 HMAC 签名，见 §15） |
| 响应格式 | JSON，snake_case（信封 / 裸对象混合，见 §2.2） |
| 端点事实源 | `gateway4j-admin/src/main/java/fun/commons/gateway4j/admin/controller/`（14 个 Controller） |
| 关联文档 | docs/product/prd.md（PRD）、docs/architecture/technical-design.md（技术方案）、docs/architecture/database.md（数据库设计）、docs/operations/runbook.md（运维） |

---

## 2. 通用规范

### 2.1 请求头

| Header | 必填 | 说明 |
|---|---|---|
| `Authorization` | 是（需认证接口） | `Bearer <access_token>` |
| `Idempotency-Key` | 前端约定携带 | UUID v4；**后端当前不校验**（admin 侧 idempotency 未接线，`OpenApiBodyCacheConfiguration` 注记明确关闭），前端 `http.ts` 对写请求自动附带。依赖注解/拦截器强制幂等属待立项，不是现状契约 |
| `Content-Type` | 是 | `application/json`（multipart/form-data 除外） |

> **Idempotency-Key 说明**：Idempotency-Key 作为请求 Header 传递，与 Content-Type 无关，包括 multipart/form-data 上传场景也通过 Header 携带。

### 2.2 响应信封（目标形态；部分端点按现状返回裸对象）

**成功**：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "id": "892310293123123",
    "route_name": "api-gateway"
  },
  "error": null,
  "trace_id": "c0a8010116983728001",
  "timestamp": 1718660400000
}
```

**失败**（data 必须 null）：

```json
{
  "code": 10100,
  "message": "请求参数错误",
  "data": null,
  "error": [
    {
      "field": "route_name",
      "code": "REQUIRED_MISSING",
      "message": "路由名称不能为空",
      "value": null
    }
  ],
  "trace_id": "c0a8010116983728001",
  "timestamp": 1718660400000
}
```

> **裸响应端点现状（按代码逐个 Controller 核对，2026-12-18）**：统一信封是目标形态而非全站现状——失败路径统一走失败信封（`AdminGlobalExceptionHandler`），但以下端点**成功时直接返回业务 JSON 本体**（无 `{code,...}` 外壳；前端 `http.ts#envelope()` 对无信封载荷原样透传，两类形态兼容）：
>
> - `POST /v1/auth/login`、`POST /v1/auth/refresh`（AuthController：裸 Map，§3）
> - 路由域（RouteController）：`GET /v1/routes`（裸 List）、`GET/POST/PATCH/DELETE /v1/routes/{id}`、publish/offline/validate/duplicate、conditions 三端点、`GET /{id}/children`、PUT `/sort`、bindings 五端点、`GET /{id}/plugin-chain`
> - 插件域（PluginController）：`GET /v1/plugins/{id}`、`POST /v1/plugins`、`PATCH/DELETE /v1/plugins/{id}`、enable/disable、`GET /v1/plugins/global`（裸 List）、`PUT /v1/plugins/global/sort`、`GET /v1/plugins/builtin-types`、`GET /v1/plugins/builtin-types/{pluginId}/schema`、`POST /v1/plugins/validate-config`、`POST /v1/plugins/upload-jar`、`POST /v1/plugins/validate-groovy`
> - 监控/配置域（MonitorController / ConfigController）：`GET /v1/monitor/routes/status`（裸 List）、`POST /v1/monitor/route-simulate`、`GET /v1/monitor/routes/{id}/metrics`、`GET /v1/monitor/timeseries`、`GET /v1/monitor/topology`、`GET /v1/config/sync-status`
> - 转移/批量域（RouteTransferController / RouteBulkController）：`GET /v1/routes/export`、`POST /v1/routes/import`、`/import/validate`、`/import/snapshot`、`/import/rollback`、`POST /v1/routes/bulk-publish|bulk-offline|bulk-delete`
>
> 包 `ApiResponse` 信封的端点（现状）：插件共享段五端点 + `GET /v1/plugins`（分页）、`GET/PUT /v1/routes/{id}/sync-status`、`GET /v1/monitor/routes/traffic-summary`、`GET /v1/monitor/gateway/timeseries`、`GET /v1/monitor/error-logs`、`GET /v1/monitor/trace-logs/{traceId}`、诊断四端点（§20）、runtime-status、UI 布局三端点（§22）、`POST /v1/routes/batch`、V2 决策树 / 影子回放。**逐端点的「响应 data」表在裸端点语境下即 HTTP body 本身**。

### 2.3 全局规则

- 业务异常统一 HTTP 200，`code` 决定结果
- ID 必须返回 String（雪花 ID / 自增 ID 均转 String）
- 失败时 `data` 必须 null
- `trace_id` 同时通过响应头 `X-Trace-Id` 返回
- URL 路径参数 / 查询参数 / body 字段统一 snake_case
- URL 资源段用 kebab-case（如 `/v1/route-plugin-bindings`）
- **写操作幂等（现状）**：后端当前**不强制**校验 `Idempotency-Key`（幂等基座未在 admin 接线）；前端约定对写请求自动附带该 Header（登录/刷新/校验接口除外）。防重兜底靠业务侧唯一性校验（如同名路由 `10609` 预检）；注解级强制属待立项

### 2.4 分页（Offset 模式）

**请求**：

| 字段 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| page | Integer | 否 | 1 | 页码，从 1 开始 |
| page_size | Integer | 否 | 20 | 每页条数，最大 100 |

**响应 data**：

```json
{
  "list": [],
  "total": 128,
  "page": 1,
  "page_size": 20,
  "has_more": true
}
```

### 2.5 错误码

全量清单由 `ErrorCodeTableTest` 从代码生成（项目 `ErrorCode` 枚举全部常量 + 仓内
`src/main/java` 实际引用的 framework4j `ApiCode` 常量，按码值升序），**勿手改**——
漂移会被 `ErrorCodeTableTest` 钉红，改码后以 `-Dgateway4j.docgen=true` 刷新：

<!-- error-codes:begin -->
<!-- 错误码表由 ErrorCodeTableTest 生成（项目 ErrorCode 枚举 + src/main/java 实际引用的 framework4j ApiCode），勿手改；
     刷新：mvn -pl gateway4j-admin -am test -Dtest=ErrorCodeTableTest -Dgateway4j.docgen=true -->
| 码 | 常量 | message | 来源/段 |
|---|---|---|---|
| 10001 | `SYSTEM_BUSY` | 系统繁忙，请稍后再试 | framework4j `ApiCode` |
| 10100 | `PARAM_ERROR` | 请求参数错误 | framework4j `ApiCode` |
| 10101 | `PARAM_MISSING` | 必填参数缺失 | framework4j `ApiCode` |
| 10106 | `BUSINESS_RULE_ERROR` | 业务规则校验失败 | framework4j `ApiCode` |
| 10200 | `UNAUTHORIZED` | 用户未登录 | framework4j `ApiCode` |
| 10203 | `CREDENTIAL_ERROR` | 账号密码错误 | framework4j `ApiCode` |
| 10402 | `ROUTE_VERSION_CONFLICT` | 路由已被他人修改，请刷新后重试 | 项目 `ErrorCode` |
| 10601 | `ROUTE_NOT_FOUND` | 路由未找到 | 项目 `ErrorCode` |
| 10602 | `PLUGIN_EXECUTION_FAILED` | 插件执行失败 | 项目 `ErrorCode` |
| 10603 | `CYCLIC_REFERENCE` | 检测到循环引用 | 项目 `ErrorCode` |
| 10604 | `DEPTH_EXCEEDED` | 分发路由嵌套深度超限 | 项目 `ErrorCode` |
| 10605 | `CONFIG_SYNC_FAILED` | 配置同步失败 | 项目 `ErrorCode` |
| 10606 | `PLUGIN_LOAD_FAILED` | 插件加载失败 | 项目 `ErrorCode` |
| 10607 | `SERVICE_UNAVAILABLE` | 后端服务不可用 | 项目 `ErrorCode` |
| 10608 | `PLUGIN_NOT_FOUND` | 插件未找到 | 项目 `ErrorCode` |
| 10609 | `ROUTE_NAME_CONFLICT` | 路由名称已存在 | 项目 `ErrorCode` |
| 10610 | `IMPORT_PACKAGE_SIGNATURE_DENIED` | 导入包签名校验失败 | 项目 `ErrorCode` |
| 10611 | `OUTBOUND_BLOCKED` | 目标地址被安全策略禁止 | 项目 `ErrorCode` |
| 10612 | `USER_NOT_FOUND` | 用户未找到 | 项目 `ErrorCode` |
| 10613 | `USERNAME_CONFLICT` | 用户名已存在 | 项目 `ErrorCode` |
| 10614 | `BINDING_NOT_FOUND` | 绑定不存在或不属于该路由 | 项目 `ErrorCode` |
| 10615 | `SNAPSHOT_NOT_FOUND` | 快照不存在 | 项目 `ErrorCode` |
| 10616 | `PUBLISHED_ROUTE_IMMUTABLE` | 已发布路由不可直接修改，请先下线 | 项目 `ErrorCode` |
| 10617 | `PLUGIN_IDENTITY_CONFLICT` | 插件标识已存在 | 项目 `ErrorCode` |
| 10618 | `CONDITION_NOT_FOUND` | 分发条件不存在或不属于该路由 | 项目 `ErrorCode` |
| 10619 | `ROUTE_REFERENCED` | 路由被其他分发路由引用，不可删除 | 项目 `ErrorCode` |
| 10620 | `SNAPSHOT_CORRUPTED` | 快照数据损坏 | 项目 `ErrorCode` |
| 10621 | `ROUTE_VERSION_NOT_FOUND` | 路由版本不存在 | 项目 `ErrorCode` |
| 10622 | `ENVIRONMENT_NOT_FOUND` | 环境不存在 | 项目 `ErrorCode` |
| 10699 | `ENGINE_INTERNAL_ERROR` | 网关引擎内部错误 | 项目 `ErrorCode` |
| 40400 | `ROUTE_NOT_MATCHED` | 无匹配路由 | 项目 `ErrorCode`（数据面，镜像 HTTP 404） |
| 40401 | `DISPATCH_NO_BRANCH_MATCHED` | 分发路由无匹配分支 | 项目 `ErrorCode`（数据面，镜像 HTTP 404） |
| 50200 | `UPSTREAM_UNREACHABLE` | 上游不可达 | 项目 `ErrorCode`（数据面，镜像 HTTP 502） |
| 50202 | `DISPATCH_TARGET_NOT_REGISTERED` | 分支目标未注册 | 项目 `ErrorCode`（数据面，镜像 HTTP 502） |
| 50203 | `UPSTREAM_BLOCKED_BY_POLICY` | 目标地址被安全策略禁止 | 项目 `ErrorCode`（数据面，镜像 HTTP 502） |
| 50400 | `UPSTREAM_TIMEOUT` | 上游响应超时 | 项目 `ErrorCode`（数据面，镜像 HTTP 504） |
<!-- error-codes:end -->

段位口径（生成块之外的补充，不改码值）：

- **0 = 成功**（framework4j `ApiCode.SUCCESS`，不进错误码表）。管理面业务失败统一
  HTTP 200 + 失败信封（`AdminGlobalExceptionHandler` 口径）；数据面按镜像段自答真实
  HTTP 状态。
- **10402（`ROUTE_VERSION_CONFLICT`）**：乐观锁版本冲突，与 framework4j
  `ApiCode.STATE_CONFLICT` 同码同义——前端按此码弹「请刷新」的跨 agent 契约。
- **数据面镜像段（段位即语义）**：40400/40401 → HTTP 404（网关无匹配路由 / 分发无匹配
  分支）；50200/50202/50203 → HTTP 502（上游不可达 / 分支目标未注册 / 上游地址被安全
  策略禁止）；50400 → HTTP 504（上游响应超时）。**S15-B4-2 起上游提前关闭连接
  （PrematureCloseException）归 502/50200**，message 覆写为「上游连接提前关闭」（枚举
  message 保持「上游不可达」）。数据面信封 body 另含 `route_id`/`trace_id`（与
  `X-Trace-Id` 头同值；40400/40401/50202/50203 另含各自扩展键），上游真实回的
  4xx/5xx 是上游响应，原样透传不经镜像段。
- **10100 字段级细分**：校验失败信封的 `errors[].error_code` 取 `REQUIRED_MISSING` /
  `FORMAT_INVALID` / `OUT_OF_RANGE` 子码（`AdminGlobalExceptionHandler` 钉死注解映射）——
  是 10100 的明细维度，不是独立业务码。
- **106xx 项目段**：10600–10698 按段内空位登记（`ErrorCodeTest` 钉唯一性与段位），
  10699 = 引擎内部错误。S20-B1 同码异义收口新增：10610 导入包签名、10611 出站阻断、
  10612 用户未找到、10613 用户名已存在、10614 绑定不存在、10615 快照不存在、
  10616 已发布路由不可改、10617 插件标识已存在。S20-B4 同码异义收口（CP2）新增：
  10618 条件不存在、10619 被引用不可删、10620 快照损坏、10621 路由版本不存在、
  10622 环境不存在；其余原借 `10605`/`10601` 的入参校验、状态机违反、业务规则、
  登录失败分别细分到 `10100`/`10101`/`10402`/`10106`/`10203`。S20-B2 同义异码收口：管理面
  **写路径出站守卫**（`UpstreamPolicyGuard`——创建/批量/PATCH/导入/发布的
  `upstream_url` 过 CIDR 黑名单，命中拒收）原借 `10100`（PARAM_ERROR）自造文案，
  与回放侧 10611 同一语义两种码，统一为 `BusinessException(OUTBOUND_BLOCKED)` = **10611**，
  detail 带被拒 upstream；10100 回归纯入参校验语义。

**数据面默认上游超时（S14-B8）**：数据面 `application.yml` 在 SCG 4.3.1
`HttpClientProperties` 绑定前缀 `spring.cloud.gateway.server.webflux.httpclient` 下配置全局默认，
未按路由覆盖时全量生效——

| 配置项 | 类型 | 默认值 | 含义 | 超时映射（S14-B7 过滤器） |
|---|---|---|---|---|
| `connect-timeout` | Integer（毫秒） | `5000` | 上游 TCP 连接建立超时 | HTTP **502** + code `50200` |
| `response-timeout` | Duration | `30s` | 上游响应等待超时 | HTTP **504** + code `50400` |

按路由覆盖走 SCG 原生 route metadata（`NettyRoutingFilter` 读取；静态属性路由
`spring.cloud.gateway.server.webflux.routes[N].metadata.*`（S20-B2 起新前缀；与前端
scgYaml.ts 解析的用户粘贴 SCG YAML 旧前缀写法无关——那是产品对外导入契约）与数据库路由
`gw_route.metadata`（JSONB）透传等效）：

```yaml
metadata:
  connect-timeout: 10000    # 毫秒；缺省回退全局 5000
  response-timeout: 60000   # 毫秒；缺省回退全局 30s
  # response-timeout: -1    # 负值 = 该路由不限响应超时（直接绕过全局默认）——
                            # SSE / 大文件 / 长轮询路由按需使用；
                            # metadata 非数字串解析失败则回退全局默认
```

`connect-timeout` 的 metadata 数值原样透传 Netty `CONNECT_TIMEOUT_MILLIS`（≤0 时 Netty
不挂连接超时任务），没有「-1 绕过全局」分支。9300 管理面不暴露该配置的读写接口，
默认值与覆盖语义详见 `docs/architecture/technical-design.md` §7.3。

**无匹配路由的 404（S17-B1）**：SCG 没有任何路由命中的请求不再透出 Boot 兜底的
Spring 原文，统一为 HTTP 404 + code `40400`「无匹配路由」信封（含 `trace_id`，与
`X-Trace-Id` 头同值）；上游真实回的 404 是上游响应，原样透传不经本码。实现落点
gateway-boot `GatewayErrorAdvice`（该异常产生于 DispatcherHandler 异常解析层，
SCG 过滤器链收不到，故不走 `UpstreamErrorMappingFilter`）。

**分发路由错误语义（S17-B2）**：分发路由的两种解析失败都在 `DispatchRoutingFilter`
内直接写出统一信封，不再落 Netty 兜底——无分支命中 → 404/`40401`「分发路由无匹配
分支」（body 带 `route_id`/`trace_id`）；条件命中但目标不可解析（草稿/未发布/不存在）
或目标 upstream 无效 → 502/`50202`「分支目标未注册：{目标名}」（body 另带
`target_route`）。此前条件命中的草稿目标被静默 continue 吞成裸 404「无匹配分支」，
归因引向「条件没写对」而真因是「目标没发布」。已发布子路由解析成功后的转发期上游
故障不走这两个码，仍按 S14-B7 口径映射 502/50200 或 504/50400。

**失败请求也计入计量（S17-B1）**：转发失败（上游拒连/提前关闭 → 502、读超时 → 504）
的请求与成功请求同样计入 `gateway4j_request_latency_seconds` 计时器（status 标签 =
引擎按 `UpstreamFailure.classify` 映射的最终状态码）——监控大盘的命中数与状态码
分布把失败流量一并计入，不再出现「上游全挂、大盘零流量」；`requests.errors`
错误计数器口径不变。

---

## 3. 认证接口

### 3.1 POST /v1/auth/login

登录获取 Token（`AuthController#login`，`@RateLimit(limit=10, window=1m, scope=ip)`）。
**无需 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| username | String | 是 | 用户名（单管理员，来自 `gateway4j.admin.username` / env `GATEWAY4J_ADMIN_USERNAME`） |
| password | String | 是 | 密码（`gateway4j.admin.password` / env `GATEWAY4J_ADMIN_PASSWORD`，明文或 BCrypt） |

**响应**（**裸 Map，无信封**；字段顺序即 `LinkedHashMap` 装配序）：

| 字段 | 类型 | 说明 |
|---|---|---|
| user_id | String | 管理员 ID（`String.valueOf(admin.id())`，恒 `"1"`） |
| username | String | 用户名 |
| real_name | String | 真实姓名（现状直接取 username） |
| roles | Array&lt;String&gt; | 固定 `["ROLE_ADMIN"]` |
| access_token | String | 访问令牌（JWT Bearer，2h） |
| refresh_token | String | 刷新令牌（30d；**单会话互顶**——新登录撤销同账号先前 RefreshToken Family） |
| expires_in | Integer | access_token 剩余秒数 |

> 无 `password_stale` 字段——首启弱口令检测与改密端点（P2-9）已随用户表收口删除；
> 单管理员口令改走 YML/环境变量（改值即生效，无改密 API）。

**错误码**：`10203`（`CREDENTIAL_ERROR` 账号密码错误——S20-B4 起独立码值，
原借 `10605`；用户不存在与密码错误同文案同码，防用户名枚举。信封仍为
HTTP 200 + 失败体，管理面统一口径）

### 3.2 POST /v1/auth/refresh

刷新 Token（`AuthController#refresh`，滚动刷新，旧 refresh_token 自动失效）。**无需 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| refresh_token | String | 是 | 刷新令牌 |

**响应**（裸 Map）：仅 `access_token` / `refresh_token` / `expires_in` 三键——**不含**登录响应的 `user_id`/`username`/`real_name`/`roles`

---

## 4. 路由管理接口

### 4.1 GET /v1/routes

路由列表（树形）。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_type | String | 否 | DISPATCH/BACKEND |
| status | String | 否 | DRAFT/PUBLISHED/OFFLINE/CHANGING |
| keyword | String | 否 | 搜索路由名称 |

**响应 data**：路由树

| 字段 | 类型 | 说明 |
|---|---|---|
| id | String | 路由 ID |
| route_name | String | 路由名称 |
| route_type | String | DISPATCH/BACKEND |
| path | String | 匹配路径 |
| upstream_url | String | 后端地址 |
| predicates | Array&lt;String&gt; | **S13-B1 新增**：SCG 原生谓词定义串（`Host=api.example.com`…；`Path=` 已抽取至 `path` 不重复出现），按 sort_order→id 有序；无则空数组 |
| filters | Array&lt;String&gt; | **S13-B1 新增**：SCG 原生过滤器定义串（`AddRequestHeader=X-Foo, bar`…），按 sort_order→id 有序；无则空数组 |
| shadow_warnings | Array | **S13-B3 新增**：遮蔽告警（键恒存在，仅已发布 BACKEND 节点非空；判定口径见 §20.4，装载口径见 §20.5） |
| status | String | 状态 |
| sort_order | Integer | 排序 |
| remark | String | 描述 |
| config_version | String | 配置版本号 |
| children | Array | 子路由列表 |
| plugins | Array | 绑定的插件摘要 |
| created_at | Long | 创建时间戳（毫秒） |
| updated_at | Long | 更新时间戳（毫秒） |

> plugins 项结构（**S23 单链化**：元素不再带 `plugin_phase`，绑定 `sort_order` 即执行序；`plugin_id` 是插件行主键、`stages` 由后端内联——S23-B6）：`{ plugin_id: String, plugin_name: String, status: String, sort_order: Integer, stages: String[] }`

**路由对象**：

| 字段 | 类型 | 说明 |
|---|---|---|
| id | String | 路由 ID |
| route_name | String | 路由名称 |
| route_type | String | DISPATCH/BACKEND |
| path | String | 匹配路径 |
| upstream_url | String | 后端地址 |
| predicates | Array&lt;String&gt; | **S13-B1 新增**：SCG 原生谓词定义串（同上表口径，有序）。**仅路由详情 `GET /v1/routes/{id}` 与 PATCH 响应带出**；其它返回路由对象的端点不填充（null，不出现在响应里） |
| filters | Array&lt;String&gt; | **S13-B1 新增**：SCG 原生过滤器定义串（同上表口径，有序）。带出范围同 predicates |
| status | String | 状态 |
| sort_order | Integer | 排序 |
| remark | String | 描述 |
| config_version | String | 配置版本号 |
| conditions | Array | 分发条件列表（仅 DISPATCH 类型） |
| plugins | Array | 绑定的插件摘要 |
| created_at | Long | 创建时间戳（毫秒） |
| updated_at | Long | 更新时间戳（毫秒） |

> conditions 项结构同 4.2 请求 conditions 项；plugins 项结构同 4.1（S23 单链化后无 `plugin_phase`，带 `status` 与 `sort_order`）。

### 4.2 POST /v1/routes

创建路由。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_name | String | 是 | 路由名称 |
| route_type | String | 是 | DISPATCH/BACKEND |
| path | String | 条件必填 | 后置路由时必填 |
| upstream_url | String | 条件必填 | 后置路由时必填 |
| parent_route_id | String | 否 | 父路由 ID |
| sort_order | Integer | 否 | 排序，下限 **0**（S16-B3-3：与 PATCH/batch 统一；负值 → `10100` + `error[]` sort_order/OUT_OF_RANGE）。未携带时代码侧缺省 1 |
| remark | String | 否 | 描述 |
| conditions | Array | 条件必填 | 分发路由时必填 |
| plugin_ids | Array<String> | 否 | 绑定的插件 ID 列表 |

**conditions 项**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| condition_type | String | 是 | 13 类 SCG predicate 全集：HEADER/PATH/QUERY/BODY/GROOVY/WEIGHT/HOST/METHOD/COOKIE/REMOTE_ADDR/AFTER/BEFORE/BETWEEN（S10 批对齐） |
| operator | String | 是 | EQ/NE/CONTAINS/REGEX/EXISTS/GT/LT |
| condition_key | String | 否 | 条件键（按类型，见下表） |
| condition_value | String | 否 | 条件值（按类型，见下表） |
| target_route_id | String | 是 | 匹配后跳转的路由 ID |
| priority | Integer | 否 | 优先级，默认 0 |

> **条件必填规则**：HEADER/PATH/QUERY/BODY 类型 + EQ/NE/CONTAINS/REGEX/GT/LT 运算符时，condition_key 和 condition_value 均必填；EXISTS 运算符可省略 condition_value；GROOVY 类型可省略 condition_key。**S10 批新增七类型**（对齐 Spring Cloud Gateway predicate 全集）：COOKIE 的 condition_key 必填；HOST/METHOD/REMOTE_ADDR/AFTER/BEFORE/BETWEEN 留空 condition_key、condition_value 必填；WEIGHT 语义不变（condition_key=权重整数，condition_value 可空）。

**各类型 key/value 填写口径（S10 批对齐 Spring Cloud Gateway predicate）**：

| 类型 | condition_key | condition_value | 求值口径 |
|---|---|---|---|
| HEADER | Header 名（必填） | 期望值/正则（按 operator） | 取首个值走通用 operator；键缺失时 EXISTS=false、NE=true（gateway4j 既有口径，与 SCG 谓词缺值=false 不同，保留） |
| PATH | 既有校验仍必填（引擎求值不使用） | 期望值/正则 | 对完整请求路径走通用 operator |
| QUERY | 参数名（必填） | 期望值/正则 | 同 HEADER 缺失口径 |
| BODY | JsonPath（必填，`$.` 前缀可省） | 期望值 | 需缓存请求体；字段缺失 NE=true、EXISTS=false |
| GROOVY | 可省略 | Groovy 脚本（沙箱，返回 true 命中） | 需真实请求上下文 |
| WEIGHT | 权重正整数字符串（必填） | 可空忽略 | 非请求谓词：同分发路由无其他条件命中时按权重随机选目标 |
| HOST | 留空 | SCG HostPredicate pattern（如 `**.example.com`）或正则 | 预编译缓存；Host 头缺失=false |
| METHOD | 留空 | HTTP 方法（GET/POST/...） | EQ 比较大小写不敏感 |
| COOKIE | Cookie 名（必填） | 期望值（按 operator） | 取首个匹配 Cookie；缺失口径同 HEADER |
| REMOTE_ADDR | 留空 | CIDR（IPv4/IPv6） | IpSubnetFilterRule 口径前缀比较；无斜杠=单值精确匹配 |
| AFTER | 留空 | ISO-8601 时刻（如 `2026-01-01T00:00:00+08:00`） | 请求时刻晚于 value 命中 |
| BEFORE | 留空 | ISO-8601 时刻 | 请求时刻早于 value 命中 |
| BETWEEN | 留空 | `start,end`（逗号分隔） | 请求时刻落在 [start, end) 闭开区间命中 |

> **性能注记（S10 批）**：REGEX/HOST 预编译缓存（ConcurrentHashMap），不再每请求 `Pattern.compile`。

**响应 data**：路由对象

### 4.3 PATCH /v1/routes/{id}

修改路由。**需携带 Idempotency-Key**

**请求**：同创建，所有字段可选；另支持可选 `expected_version`（Long，P1-5 乐观锁）：
缺省 = 不校验（兼容旧调用）；携带且 ≠ 当前 `config_version` → `10402 路由已被他人修改，请刷新后重试`。

**S13-B1 新增可选字段**（SCG 谓词/过滤器/元数据改写，校验口径同 §19.1；未携带 = 不改既有值）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| predicates | Array&lt;String&gt; | 否 | SCG 原生**谓词**定义串列表。未携带 = 谓词不动；**携带 = 整体替换**（删旧插新，`[]` 即清空）。携带时 `Path=` 谓词是 `path` 的**唯一真相源**：抽取结果写回 `gw_route.path`（无 `Path=` 则落 null 清除既有值）；若同时携带 `path` 且与抽取结果不一致 → `10100 路径请只通过 Path= 谓词表达`。只带 `path` 不带 `predicates` 维持现状（只改 path，谓词不动）。结构校验同 §19.1.3/§19.1.4（去空白丢空串、≤500、最多一个 `Path=`、多 pattern 拒收） |
| filters | Array&lt;String&gt; | 否 | SCG 原生**过滤器**定义串列表。未携带 = 不动；携带 = 整体替换。结构校验同 §19.1.1（非空、≤500、去空白丢空串）；写入侧不做语义校验（未知过滤器名由引擎装配期兜底，语义校验见后续批） |
| metadata | Object&#124;String | 否 | 自由元数据 → `gw_route.metadata`（JSONB）。须为 JSON object（接受 JSON 对象或「内容为 JSON object 的 JSON 字符串」），落紧凑 JSON 串；非法 → `10100`。未携带 = 不动 |
| sort_order | Integer | 否 | 排序值下限同步放宽为 **0**（SCG order 缺省 0、§19.1 batch 缺省即 0、种子路由也有 0） |

> 已发布（PUBLISHED）路由不可改的既有规则不变：携带 `predicates`/`filters`/`metadata`
> 的 PATCH 打在已发布路由上仍在任何写入前整单拒收。

**响应 data**：路由对象（**S13-B1 起带填充后的 `predicates`/`filters`**，口径见 §4.1 路由对象）

### 4.4 DELETE /v1/routes/{id}

删除路由（DRAFT/OFFLINE 可删除；**PUBLISHED 拒收** → `10616`
`PUBLISHED_ROUTE_IMMUTABLE`「已发布路由不可直接修改，请先下线」（detail 区分
删除动作）——与 §4.5 发布仅接受 DRAFT/OFFLINE 的状态机配套，见 §20.6/§20.7；
被其它分发路由分支条件引用（gw_route_condition.target_route_id 命中）同样拒收 →
`10619` `ROUTE_REFERENCED`「路由被其他分发路由引用，不可删除」。S20-B4 错误码
卫生：两处原借 `10605` 的同码异义收口）。
**需携带 Idempotency-Key**

> **S13-B2 删除级联**：删除时连带**逻辑删除**该路由的分发条件行、插件绑定行
>（既有行为）与 **SCG 谓词行（gw_route_predicate）、过滤器行（gw_route_filter）**——
> 不再留孤儿行。已发布不可删、被其它分发路由引用不可删的既有规则不变。
> `POST /v1/routes/bulk-delete` 复用同一条删除逻辑，级联自然覆盖
>（`gw_route_canvas` 画布表已随 RBAC 收口删除，无画布级联）。

**响应 data**：null

#### 4.4.1 POST /v1/routes/{id}/duplicate

深复制路由为新 DRAFT 路由（route_name 原名 + `_copy`，冲突追加 `_2`/`_3`…）。
**需携带 Idempotency-Key**（审计 `DUPLICATE_ROUTE`）。

> **S13-B2 复制连带**：除基础字段、分发条件、插件绑定、tags、environment 外，
> 连带复制 **metadata** 与 **SCG 谓词/过滤器定义串**（相对顺序保持，副本行
> sort_order 从 0 重建；已逻辑删除的行不进副本）——副本发布后 Host 限制等
> 与源路由一致。

### 4.5 POST /v1/routes/{id}/publish

发布路由。**需携带 Idempotency-Key**

> **可发布状态口径（S13-U9 实播裁决，后端口径为准）**：仅 **DRAFT / OFFLINE** 可发布；
> PUBLISHED / CHANGING → `10402 STATE_CONFLICT`「仅 DRAFT/OFFLINE 状态可发布」
>（`RouteService#publishRoute`；S20-B4 起状态机违反统一落 framework4j `10402`，
> 与乐观锁 `ROUTE_VERSION_CONFLICT` 同码同义——资源当前状态与所请求操作冲突，
> 原借 `10605`）。
> 已发布路由要先 `POST /v1/routes/{id}/offline` 才能改/再发布。配套：PUBLISHED 不可
> DELETE（§4.4）。批量发布 `POST /v1/routes/bulk-publish` 逐条走同一逻辑。

**请求**（可选，2026-10-29 起）：`{"change_description": "..."}`（String，**UI 侧必填，
API 侧可选**——不带 body 的旧调用完全兼容）。携带时随 framework4j-audit 切面
（logArgs 默认 true）写入审计行 `args_json`（实测定案：`args_json =
[<route_id>,{"changeDescription":"..."}]`——框架内部 ObjectMapper 序列化，字段名为
驼峰 `changeDescription`；前端展示变更说明从此读取），审计 `action` 仍为
`PUBLISH_ROUTE`（审计行照常落 `audit_log` 表；审计**查询**端点已下线，见 §18.3 注记）。

**响应 data**：路由对象（status=PUBLISHED）

### 4.6 POST /v1/routes/{id}/offline

下线路由。**需携带 Idempotency-Key**

**响应 data**：路由对象（status=OFFLINE）

**错误码**：`10402`（`STATE_CONFLICT`「仅 PUBLISHED 状态可下线」——S20-B4 起
状态机违反独立落 `10402`，原借 `10605`）

### 4.7 POST /v1/routes/validate

校验路由配置（循环检测、嵌套深度）。**无需 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_id | String | 否 | 编辑已有路由时传 ID |
| conditions | Array | 是 | 条件列表 |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| is_valid | Boolean | 是否合法 |
| errors | Array | 错误列表 |
| errors[].error_code | String | 错误码 |
| errors[].message | String | 错误描述 |
| errors[].route_id | String | 涉及的路由 ID |

---

## 5. 插件管理接口

### 5.1 GET /v1/plugins

插件列表（分页）。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| page | Integer | 否 | 页码，默认 1 |
| page_size | Integer | 否 | 每页条数，默认 20 |
| plugin_type | String | 否 | BUILTIN/JAR/GROOVY/GROUP |
| placement | String | 否 | **S24 新增**：按位置过滤——`SHARED`（在共享段）/ `ROUTE`（有路由段位置）/ `NONE`（未放置）；其它值 → `10100` |
| status | String | 否 | ENABLED/DISABLED/UNINSTALLED |

> **S23 单链化**：`plugin_phase` 过滤参数已删除——旧客户端带该 query 参数由 Spring 忽略（Deprecated 兼容）。
> **S24 位置模型（ADR-023）**：`scope` 过滤参数已删除（作用域概念退场，旧客户端携带时忽略， Deprecated 兼容）；行 = 定义——插件行无 `scope` / `sort_order`，位置与顺序属于 `gw_route_plugin_binding`（见 §5.12 共享段五端点与 §11 路由段绑定）。

**响应 data**：分页列表（**S24 起默认按 `id` 升序**）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | String | 插件 ID（定义行主键） |
| plugin_name | String | 插件名称 |
| plugin_id | String | 插件标识 |
| plugin_type | String | 类型 |
| status | String | 状态（定义总开关：DISABLED 则其所有位置都不执行） |
| in_shared_chain | Boolean | **S24 新增（派生）**：该定义在共享段是否有位置 |
| route_count | Integer | **S24 新增（派生）**：路由段位置数（不含悬空——定义行已删的位置不计；悬空位置本身不会出现，此为防御口径） |
| config | String | 配置参数 JSON（定义配置） |
| remark | String | 描述 |
| group_members | Array | 分组插件成员（仅 GROUP 类型） |
| jar_info | Object | JAR 插件信息（仅 JAR 类型） |
| groovy_info | Object | Groovy 插件信息（仅 GROOVY 类型） |
| created_at | Long | 创建时间戳（毫秒） |
| updated_at | Long | 更新时间戳（毫秒） |

**插件子对象定义**：

**jar_info**（仅 JAR 类型）：

| 字段 | 类型 | 说明 |
|---|---|---|
| jar_path | String | JAR 文件路径 |
| jar_md5 | String | JAR 文件 MD5 |
| main_class | String | 主类全限定名 |

**groovy_info**（仅 GROOVY 类型）：

| 字段 | 类型 | 说明 |
|---|---|---|
| script_md5 | String | 脚本 MD5 |
| compile_status | String | 编译状态 |
| compile_error | String | 编译错误信息 |

**group_members**（仅 GROUP 类型）：

| 字段 | 类型 | 说明 |
|---|---|---|
| plugin_id | String | 插件 ID |
| plugin_name | String | 插件名称 |
| sort_order | Integer | 排序 |

**插件对象**：

| 字段 | 类型 | 说明 |
|---|---|---|
| id | String | 插件 ID（定义行主键） |
| plugin_name | String | 插件名称 |
| plugin_id | String | 插件标识 |
| plugin_type | String | 类型 |
| status | String | 状态（定义总开关） |
| in_shared_chain | Boolean | **S24 新增（派生）**：在共享段是否有位置 |
| route_count | Integer | **S24 新增（派生）**：路由段位置数 |
| config | String | 配置参数 JSON（定义配置） |
| remark | String | 描述 |
| group_members | Array | 分组插件成员（仅 GROUP 类型） |
| jar_info | Object | JAR 插件信息（仅 JAR 类型） |
| groovy_info | Object | Groovy 插件信息（仅 GROOVY 类型） |
| created_at | Long | 创建时间戳（毫秒） |
| updated_at | Long | 更新时间戳（毫秒） |

> 子对象 jar_info、groovy_info、group_members 结构同上方定义。
>
> **S23 单链化**：插件行不再有 `plugin_phase` 字段（阶段降为描述性元数据 `stages`，见 §12.1 内置目录）。
> **S24 位置模型**：插件行不再有 `scope` / `sort_order` 字段——行 = 定义，放置与顺序见 §5.12（共享段）与 §11（路由段）。

### 5.2 POST /v1/plugins

创建插件。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_name | String | 是 | 插件名称 |
| plugin_id | String | 是 | 插件标识 |
| plugin_type | String | 是 | BUILTIN/JAR/GROOVY/GROUP |
| plugin_phase | String | 否 | **S23 起废弃（Deprecated）**：行模型去相位，可缺省；旧客户端携带时忽略、不落库 |
| scope | String | 否 | **S24 起废弃（Deprecated）**：作用域模型退场（ADR-023），可缺省；给了也忽略、不落库 |
| sort_order | Integer | 否 | **S24 起废弃（Deprecated）**：顺序只属于位置（共享段 / 路由段的 `sort_order`），可缺省；给了也忽略 |
| config | String | 否 | 配置参数 JSON |
| remark | String | 否 | 描述 |
| group_member_ids | Array<String> | 条件必填 | GROUP 类型时必填 |
| script_content | String | 条件必填 | GROOVY 类型时必填（缺失/空白拒绝，S20-B4 起信封 `10100 PARAM_ERROR`，原借 10605），内容落 `gw_plugin_groovy`（P2-1 落库修复） |

**响应 data**：插件对象

> **S24 位置模型**：新建的定义不带任何位置——不进任何链，先到链页共享段放置（§5.12）或路由绑定（§11.2）才生效。

### 5.3 PATCH /v1/plugins/{id}

修改插件。**需携带 Idempotency-Key**

**请求**：同创建，所有字段可选

| 字段 | 语义 |
|---|---|
| script_content | **P2-1**：非 null 时覆盖 `gw_plugin_groovy.script_content`（同步更新 script_md5、compile_status 复位 PENDING）；null = 本次不涉及脚本，**保留原脚本不清空**（PATCH 语义） |

> **S24 位置模型**：可更新字段 = `plugin_name` / `config` / `remark` / `script_content`——`scope` / `sort_order` 已随作用域模型退场不再可改（顺序走路由绑定 / 共享段排序端点）；只携带这两个字段的 PATCH body → `10100`（零写库）。

**响应 data**：插件对象

### 5.4 DELETE /v1/plugins/{id}

删除插件（仅 DISABLED/UNINSTALLED 状态可删除，BUILTIN 不可删除）。**需携带 Idempotency-Key**。P2-1：同步清理 `gw_plugin_groovy` 脚本行与分组成员行。

**响应 data**：null

**错误码**：`10106`（`BUSINESS_RULE_ERROR`「内置插件不可删除」——RbacService 内置
角色同款口径）、`10402`（`STATE_CONFLICT`「启用中的插件不可删除，请先禁用」）——
S20-B4 起独立码值，原借 `10605`。

### 5.5 POST /v1/plugins/{id}/enable

启用插件。**需携带 Idempotency-Key**

**响应 data**：插件对象（status=ENABLED）

**错误码**：`10402`（`STATE_CONFLICT`「插件已处于启用状态」——S20-B4 起独立码值，
原借 `10605`）。

### 5.6 POST /v1/plugins/{id}/disable

禁用插件。**需携带 Idempotency-Key**

**响应 data**：插件对象（status=DISABLED）

**错误码**：`10402`（`STATE_CONFLICT`「插件已处于禁用状态」——S20-B4 起独立码值，
原借 `10605`）。

### 5.7 POST /v1/plugins/upload-jar

上传 JAR 插件。**需携带 Idempotency-Key**（通过请求 Header 传递，与 multipart/form-data 无关）

**请求**：`multipart/form-data`

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| file | File | 是 | JAR 文件，≤ 50MB |
| plugin_name | String | 是 | 插件名称 |
| plugin_id | String | 是 | 插件标识 |
| plugin_phase | String | 否 | **S23 起废弃（Deprecated）**：行模型去相位，可缺省；旧客户端携带的 multipart 字段由 Spring 忽略 |
| scope | String | 否 | **S24 起废弃（Deprecated）**：作用域模型退场（ADR-023），可缺省；携带的 multipart 字段由 Spring 忽略 |
| config | String | 否 | 配置参数 JSON |
| remark | String | 否 | 描述 |

**响应 data**：插件对象（含校验结果）

**错误码**：

| 错误码 | 触发条件 |
|---|---|
| `10100`（`PARAM_ERROR`） | 纯入参校验：文件为空（「JAR 文件不能为空」）/ 超过 50MB / 扩展名非 `.jar`（S20-B1 错误码卫生：不再借 `10605`） |
| `10606`（`PLUGIN_LOAD_FAILED`） | 读取 / 解析 JAR 失败、未找到 `GatewayPlugin` 实现类、保存失败、MD5 计算失败 |

### 5.8 POST /v1/plugins/validate-groovy

校验 Groovy 脚本。**无需 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| script_content | String | 是 | Groovy 脚本内容 |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| is_valid | Boolean | 是否合法 |
| error_line | Integer | 错误行号 |
| error_message | String | 错误信息 |

### 5.9 GET /v1/plugins/global

> **Deprecated**（S24 起为别名端点；S23 曾端点级废弃）：前端已不再调用，保留只为兼容旧客户端；新代码请用 `GET /v1/plugins/global-chain`（§5.12，响应 = 本端点返回的同一份 `chain` 列表）。后续版本可能移除。

全局插件列表（**S24 位置模型**：实现为共享段列表的透传——返回 `global-chain` 的 `chain`）。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_phase | String | 否 | **S23 起废弃（Deprecated）**：过滤参数已删除，携带时由 Spring 忽略 |

**响应 data**：`global-chain` 的 `chain` 数组（见 §5.12 项结构，含 DISABLED 定义、按位置 sort 升序；非分页）。

### 5.10 PUT /v1/plugins/global/sort

调整全局插件排序（**S23 单链化**：排序即执行序，一个 `sort_order`；**S24 起为 `PUT /v1/plugins/global-chain/sort` 的 Deprecated 别名**——按行主键找到该定义的共享段位置后重排，没有共享段位置的 id 跳过、不占序号）。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_ids | Array<String> | 是 | 插件行主键有序列表（列表顺序即共享段位置 sort_order 0..n-1，外→内执行序） |

> 旧客户端多带的 `plugin_phase` 属性由 Jackson 忽略（Deprecated 兼容）。
> **S24 起**：只作用于已放置在共享段的位置；未放置的 id 不报错也不占序号。空列表 → `10100`。

**响应 data**：null

### 5.11 GET /v1/plugins/runtime-status

数据面插件接线状态（管理面只读；数据由 gateway4j-engine 每次 reload 后写 Redis 目录
`gateway4j:plugin:runtime`，TTL 10 分钟）。key 不存在 / Redis 异常 → 200 +
`{"available":false,"items":[]}`（静默降级，绝不 500），前端据此不显示接线徽标。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| available | Boolean | 状态是否已知（Redis 目录可读且为 JSON 数组） |
| items | Array | 目录条目列表（键恒在，降级时为空数组） |

**items 项**（**S23-B4a 起条目带 `stages`**）：

| 字段 | 类型 | 说明 |
|---|---|---|
| plugin_id | String | 插件标识 |
| phase | String | 描述性元数据（`PRE`/`POST`/`AROUND`，由实例 `phase()` 推导）；无运行态实例的行报告 `""` |
| stages | Array&lt;String&gt; | 产生效果的链段：`["PRE"]` / `["POST"]` / `["PRE","POST"]`（`stagesOf(phase)` 推导；无实例行为空数组） |
| registered | Boolean | 引擎是否装了该插件的运行态实例（`false` = 配置了但被静默跳过的 ENABLED 行） |
| updated_at | Long | 目录条目写入时刻（epoch ms） |
| stats | Object | 可选（接线了执行统计才出现，本 JVM 装载以来的累计值）：`{executed, skipped, error}` |

> 该端点此前未入契约，S23 补记（统计口径 `stats` 为 P1-2 增补）；跨 agent Redis 契约（键名 /
> 条目形状）以 `PluginRuntimeCatalogPublisher` javadoc 为准，勿单方面改名。

### 5.12 共享段（global-chain）五端点（S24 位置模型新增）

共享段 = `gw_route_plugin_binding` 中 `route_id IS NULL` 的位置行——对所有路由生效（ADR-023）。
一个定义在共享段至多一条（部分唯一索引兜底）；`binding_config` = 位置覆盖配置（`{}` = 全用定义配置）；
`sort_order` = 段内顺序（升序、同值按 binding id）。写端点（放置 / 更新 / 移出 / 排序）按 ADR-005
双钉限流（注解 + yml path-patterns）+ 审计注解；每次提交后广播
`gateway4j:config:changed`（changedType=global-plugin → 网关全量重载；排序全跳过 = 数据零变化时不发事件）。

#### 5.12.1 GET /v1/plugins/global-chain

共享段列表（**含 DISABLED 定义**——总开关在定义行，位置照列、引擎装配期跳过；定义行已删的悬空位置不列）。

**响应 data**：`{ "chain": [ item… ] }`（按位置 sort 升序、同值按 binding id 升序 = 执行的外→内序）

**chain 项结构**：

| 字段 | 类型 | 说明 |
|---|---|---|
| binding_id | String | 位置行主键（**位置的操作句柄**——PUT / DELETE 都用它，不是插件行主键） |
| route_id | String\|null | 恒 `null`（共享段标记） |
| plugin_id | String | 插件**定义行主键**（数值串，如 `"-5"`；不是 builtin-types 目录里的字符串 plugin_id） |
| plugin_name | String | 插件名称 |
| plugin_type | String | 类型 |
| plugin_status | String | 定义状态（ENABLED/DISABLED——DISABLED 的位置在列但不执行） |
| sort_order | Integer | 段内顺序 |
| binding_config | String | 位置覆盖配置 JSON（历史落库 null 归一 `"{}"`） |
| effective_config | String | 生效配置 = 定义 config ‖ binding_config 浅合并（同名键位置覆盖） |
| stages | String[] | 同 §11.6 口径（内置 → 目录 stages；其余 `[]`） |

#### 5.12.2 POST /v1/plugins/global-chain

放置到共享段（段尾追加，`sort_order` = 当前最大 + 1）。

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_id | String | 是 | 插件**定义行主键**（数值串） |
| binding_config | String | 否 | 位置覆盖配置 JSON，缺省 = 无覆盖（全用定义配置） |

**响应 data**：新建位置的 item（结构同 5.12.1 chain 项）

**错误码**：`10402`（`STATE_CONFLICT`「该插件已在共享段」——业务先行校验，并发双放撞部分唯一索引同样翻成 `10402`）、`10608`（`PLUGIN_NOT_FOUND` 定义不存在——ADR-018 口径：领域 not-found 归 106xx，与路由绑定端点同码）、`10100`（binding_config 非法 / 非 JSON 对象）

#### 5.12.3 PUT /v1/plugins/global-chain/{bindingId}

更新共享段位置（只动位置：覆盖配置 / 段内顺序；不动定义）。

**请求**（两字段至少一个）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| binding_config | String | 否 | 位置覆盖配置 JSON（合法 JSON 对象） |
| sort_order | Integer | 否 | 段内顺序 |

**响应 data**：更新后的 item（结构同 5.12.1 chain 项）

**错误码**：`10614`（`BINDING_NOT_FOUND` 位置不存在**或属于路由段**——共享段端点只认 route_id IS NULL 的行）、`10100`（两字段全缺 / binding_config 非法）、`10608`（定义已删的悬空位置 fail-fast）

#### 5.12.4 DELETE /v1/plugins/global-chain/{bindingId}

移出共享段（只删位置行，**定义不动**）。

**响应 data**：null

**错误码**：`10614`（位置不存在或属于路由段）

#### 5.12.5 PUT /v1/plugins/global-chain/sort

共享段拖拽排序（binding_ids 全量提交，升序即执行序 0..n；非共享段位置 / 不存在的 id 跳过且不占序号；全跳过 = 零变化不发事件）。

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| binding_ids | Array<String> | 是 | 位置行主键有序列表 |

**响应 data**：null

**错误码**：`10100`（binding_ids 为空）

> **Deprecated 别名**（§5.9 / §5.10）：`GET /v1/plugins/global` 透传本节 `chain`；
> `PUT /v1/plugins/global/sort {plugin_ids}` 按行主键找共享段位置后重排。前端 / 旧脚本迁移后移除。

---

## 6. 监控接口

### 6.1 GET /v1/monitor/routes/status

路由状态列表。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_id | String | 否 | 路由 ID，不传返回全部 |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| route_id | String | 路由 ID |
| route_name | String | 路由名称 |
| status | String | HEALTHY/ERROR/CIRCUIT_OPEN |
| active_connections | Integer | 当前活跃连接数 |
| total_requests | Long | 总请求数 |
| error_count | Long | 错误数 |
| error_rate | Number | 错误率 |
| p50_latency_ms | Number | P50 延迟 |
| p95_latency_ms | Number | P95 延迟 |
| p99_latency_ms | Number | P99 延迟 |
| qps | Number | 当前 QPS |
| upstream | Object\|null | **P2-6 可选扩展**：上游主动探测结果 `{reachable:Boolean, latency_ms:Number, checked_at:Number(ms)}`；探测未覆盖（非 PUBLISHED BACKEND）、HASH 过期（TTL 90s）、Redis 不可达时为 null。探测详情见 §18.2；行级 `degraded` 见 §20.9 |

### 6.2 GET /v1/monitor/routes/{id}/metrics

路由指标详情。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| time_range | String | 否 | 1h/6h/24h/7d，默认 1h |
| granularity | String | 否 | 1m/5m/1h，默认 1m |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| route_id | String | 路由 ID |
| time_range | String | 时间范围 |
| data_points | Array | 指标数据点 |
| data_points[].timestamp | String | 时间戳，ISO-8601（`Instant.toString()`，如 `2026-10-29T07:30:00Z`）；前端 `new Date(iso)` 直解 |
| data_points[].qps | Number | QPS |
| data_points[].latency_p50 | Number | P50 延迟 |
| data_points[].latency_p99 | Number | P99 延迟 |
| data_points[].error_rate | Number | 错误率 |
| data_points[].active_connections | Integer | 活跃连接数 |

### 6.3 GET /v1/monitor/topology

路由拓扑数据。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| nodes | Array | 节点列表 |
| nodes[].id | String | 路由 ID |
| nodes[].name | String | 路由名称 |
| nodes[].type | String | DISPATCH/BACKEND |
| nodes[].status | String | HEALTHY/ERROR/CIRCUIT_OPEN |
| edges | Array | 连线列表 |
| edges[].source_id | String | 源路由 ID |
| edges[].target_id | String | 目标路由 ID |
| edges[].condition | String | 分发条件摘要 |
| global_chain | Array&lt;String&gt;\|null | 插件链（共享段，**S24 位置模型**）：`route_id IS NULL` 位置 ∧ 定义 ENABLED 的插件名字列表，**外→内执行序**（位置 `sort_order` 升序、同值按 binding id）。插件链读取降级时为 null |
| nodes[].route_plugins | Array&lt;String&gt; | 该路由的插件链（路由段，S24 语义不变）：绑定 ∧ 定义 ENABLED 的名字列表，段内绑定序（绑定 `sort_order` 升序、同值按 binding id）；键恒在、无绑定 = 空数组 |
| plugins_degraded | Boolean | **键恒在**：插件链读取失败 → `true`（`global_chain=null` + 各节点空链，拓扑其余部分照常）；与既有 `degraded`（指标快照语义，§20.9）互不相干 |

### 6.4 GET /v1/monitor/error-logs

最近错误/告警日志（gateway + admin 双端汇聚，基于 framework4j-tracelog）。`ApiResponse` 信封，data 为条目数组（条目含 level/app/时间/message/path/`trace_id` 等，以 `RecentErrorLogService` 输出为准；每条 `trace_id` 可下钻 §6.5）。

**请求参数**（均可选）：

| 字段 | 类型 | 说明 |
|---|---|---|
| level | String | 日志级别过滤：ERROR / WARN / ALL，默认 `ERROR` |
| app | String | 按来源应用筛选（gateway / admin） |
| keyword | String | 日志内容或路径关键词模糊匹配 |
| limit | Integer | 最多返回条数（1~200，默认 50） |

> tracelog 服务不可用（本地单测等）→ 200 + 空数组，不 500。

### 6.5 GET /v1/monitor/trace-logs/{traceId}

按 traceId 查询完整请求链路日志（委托 framework4j-tracelog `TraceLogStore`）。`ApiResponse` 信封，data 为结构化日志条目数组（该请求在网关与管理端产生的全量日志）。

| 字段 | 类型 | 说明 |
|---|---|---|
| traceId | String | 路径参数；取自响应体 `trace_id` 或 `X-Trace-Id` 响应头 |
| level | String | 查询参数，可选，按级别过滤 |
| keyword | String | 查询参数，可选，关键词过滤 |

### 6.6 GET /v1/monitor/gateway/timeseries

网关级（全站聚合）指标时序，`ApiResponse` 信封；聚合口径与降级语义同 §17.2（Prometheus 优先 → 快照回退，`degraded` 见 §20.9）。

| 字段 | 类型 | 说明 |
|---|---|---|
| time_range | String | 查询参数，15m / 1h / 6h / 24h，默认 `1h` |
| granularity | String | 查询参数，聚合步长 1m / 5m / 15m，默认 `1m` |

---

## 7. 系统管理接口（已整体移除）

> **章节留档说明（2026-12-18）**：原 §7 用户 / 角色 / 权限接口（`GET/POST/PATCH/DELETE /v1/users`、`POST /v1/users/{id}/reset-password`、`GET /v1/roles`、`GET /v1/permissions`）与 §8 字典接口（`GET /v1/dict/{dict_code}`）**已全部随 RBAC 收口（`2f31b12`）删除**——无对应 Controller，`gw_user`/`gw_role`/`gw_permission` 等表不存在，字典服务不存在。管理面鉴权改为**单管理员 YML 账密**（`gateway4j.admin.username/password`，见 §3.1），无角色/权限模型。后续章节编号保持稳定不回填。

---

## 9. 路由条件管理接口

> 支持前端可视化编辑单条分发条件，无需整体替换。

### 9.1 POST /v1/routes/{id}/conditions

为路由添加一条分发条件。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| condition_type | String | 是 | 13 类 SCG predicate 全集：HEADER/PATH/QUERY/BODY/GROOVY/WEIGHT/HOST/METHOD/COOKIE/REMOTE_ADDR/AFTER/BEFORE/BETWEEN（S10 批对齐） |
| operator | String | 是 | EQ/NE/CONTAINS/REGEX/EXISTS/GT/LT |
| condition_key | String | 否 | 条件键（按类型，口径同 §4.2） |
| condition_value | String | 否 | 条件值（按类型，口径同 §4.2） |
| target_route_id | String | 是 | 匹配后跳转的路由 ID |
| priority | Integer | 否 | 优先级，默认 0 |

> 各类型 key/value 填写口径、必填规则与求值语义同 §4.2「各类型 key/value 填写口径」表（S10 批对齐 Spring Cloud Gateway predicate 全集），不再重复。

**响应 data**：条件对象（含生成的 id）

| 字段 | 类型 | 说明 |
|---|---|---|
| id | String | 条件 ID |
| route_id | String | 所属路由 ID |
| condition_type | String | 条件类型（13 类，口径见 §4.2） |
| operator | String | 运算符 |
| condition_key | String | 条件键 |
| condition_value | String | 条件值 |
| target_route_id | String | 目标路由 ID |
| priority | Integer | 优先级 |

### 9.2 PUT /v1/routes/{id}/conditions/{condId}

修改单条分发条件。**需携带 Idempotency-Key**

**请求**：同 9.1，所有字段可选

**响应 data**：条件对象

**错误码**：`10618`（`CONDITION_NOT_FOUND` 分发条件不存在或不属于该路由——
S20-B4 起独立码值，原借 `10601`）

### 9.3 DELETE /v1/routes/{id}/conditions/{condId}

删除单条分发条件。**需携带 Idempotency-Key**

**响应 data**：null

**错误码**：`10618`（`CONDITION_NOT_FOUND`，与 §9.2 同码）

### 9.4 GET /v1/routes/{id}/children

查询分发路由的子路由列表。

**响应 data**：路由数组（结构同 4.1 路由对象，仅返回 parent_route_id = {id} 的子路由）

---

## 10. 路由排序接口

### 10.1 PUT /v1/routes/sort

批量调整路由排序（拖拽场景）。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_ids | Array<String> | 是 | 路由 ID 有序列表，顺序即 sort_order |

**响应 data**：null

**错误码**：`10101`（`PARAM_MISSING` route_ids 不能为空——S20-B4 起独立码值，
原借 `10605`）

---

## 11. 路由-插件绑定管理接口

> 支持前端可视化编排插件链，独立管理路由与插件的绑定关系。
> **S24 位置模型（ADR-023）**：绑定行 = 路由**段**位置（route_id 非空）；任何定义都可绑——
> 绑定已有共享段位置的定义时，本路由的路由段位置**覆盖**它（配置与位置都以路由段为准，
> 该共享段位置对本路由不生效，链视图 §11.6 把它列进 `overridden`）。

### 11.1 GET /v1/routes/{id}/plugins

查询路由绑定的插件列表（**S23 单链化**：按绑定 sort_order 升序 = 执行的内层顺序；行内无 `plugin_phase`）。

**响应 data**：绑定数组

| 字段 | 类型 | 说明 |
|---|---|---|
| binding_id | String | 绑定记录 ID（位置行主键） |
| route_id | String | 路由 ID |
| plugin_id | String | 插件**定义行主键**（数值串） |
| plugin_name | String | 插件名称 |
| sort_order | Integer | 段内顺序 |
| binding_config | String | 位置覆盖配置 JSON（**S24 语义**：与定义 config 浅合并、同名键位置覆盖，真正生效；`"{}"` = 全用定义配置） |
| effective_config | String | **S24 新增**：生效配置 = 定义 config ‖ binding_config 浅合并（定义悬空时退化为位置覆盖配置） |

### 11.2 POST /v1/routes/{id}/plugins

为路由绑定一个插件。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_id | String | 是 | 插件定义行主键（数值串） |
| sort_order | Integer | 否 | 排序，默认追加到末尾 |
| binding_config | String | 否 | 位置覆盖配置 JSON（与定义 config 浅合并；必须是 JSON 对象，否则 `10100`） |

**响应 data**：绑定对象

**错误码**：`10608`（`PLUGIN_NOT_FOUND` 定义不存在）、`10100`（binding_config 非法 / 非 JSON 对象）、`10402`（并发双绑：两个请求同时把同一定义绑到同一路由，竞态输家撞唯一索引后翻成 `10402`）
> **S24 变更**：原「全局插件对所有路由生效，无需绑定」的 `10106` 拒绝**已删除**——行 = 定义后任何定义都可绑，`binding_config` 即位置覆盖配置（对在共享段的定义而言，绑定即覆盖）。

### 11.3 PUT /v1/routes/{id}/plugins/{bindingId}

修改绑定配置。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| sort_order | Integer | 否 | 排序 |
| binding_config | String | 否 | 位置覆盖配置 JSON（必须是 JSON 对象） |

**响应 data**：绑定对象

**错误码**：`10614`（`BINDING_NOT_FOUND` 绑定不存在、不属于该路由**或是共享段位置**（route_id 为空打到路由段端点）——S20-B1 起独立码值，原借 `10601`）

### 11.4 DELETE /v1/routes/{id}/plugins/{bindingId}

解绑插件。**需携带 Idempotency-Key**

**响应 data**：null

**错误码**：`10614`（`BINDING_NOT_FOUND` 绑定不存在或不属于该路由）

### 11.5 PUT /v1/routes/{id}/plugins/sort

调整路由级插件排序（拖拽场景；**S23 单链化**：排序即执行序）。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| binding_ids | Array<String> | 是 | 绑定 ID 有序列表（列表顺序即 sort_order 0..n-1） |

> 旧客户端多带的 `plugin_phase` 属性由 Jackson 忽略（Deprecated 兼容）。
> **S24 起**：共享段位置 id（route_id 为空）混入时跳过且不占序号（不再 NPE）。

**响应 data**：null

**错误码**：`10100`（`PARAM_ERROR`，binding_ids 不能为空——纯入参校验；S20-B1 起不再借 `10605`）

### 11.6 GET /v1/routes/{id}/plugin-chain

预览路由的**有效链**（**S24 位置模型装配**，见 ADR-022 / ADR-023：`chain` = 共享段位置（定义 ENABLED、位置 sort 升序、同值按 binding id 升序）**去掉被本路由覆盖的**在前 + 路由段位置（绑定 sort 升序、同值按 binding id）在后，终点是转发；响应自内向外返回时后置段倒序执行。覆盖规则：一条链里一个定义只出一个生效位置——本路由路由段有该定义就用它（配置与位置都以路由段为准）；悬空位置（定义已删）与 DISABLED 定义不进链）。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| route_id | String | 路由 ID |
| route_name | String | 路由名称 |
| chain | Array | 有效链有序列表（外→内执行序，结构见下） |
| overridden | Array | **S24 新增**：被本路由同名路由段位置覆盖掉的共享段位置列表（按共享段序，便于前端在共享段原位渲染），项 = `{plugin_id, plugin_name, binding_id, sort_order}` |

**chain 项结构**（行内无 `plugin_phase`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| plugin_id | String | 插件**定义行主键**（数值串，如 `"-5"`；不是 `builtin-types` 目录里的字符串 plugin_id） |
| plugin_name | String | 插件名称 |
| scope | String | **S24 起只表示位置所在段**：`GLOBAL` = 共享段位置 / `ROUTE` = 路由段位置（不再表达插件行的性质） |
| sort_order | Integer | 位置的 sort_order（共享段取位置值、路由段取绑定值） |
| binding_config | String | 位置覆盖配置 JSON（无覆盖为 `"{}"`） |
| effective_config | String | **S24 新增**：生效配置 = 定义 config ‖ 位置覆盖配置浅合并 |
| stages | String[] | **S23-B6 内联**：该插件在链的哪一段产生效果（内置 → 目录 stages，如 `["PRE","POST"]`；JAR / Groovy / GROUP / 目录未收录 → `[]`）。前端徽章直接读本字段——不要拿 `plugin_id` 去查目录（行主键查不到，S23 实播打回过的缺陷） |

---

## 12. 内置插件类型接口

> 支持前端根据插件类型元数据动态生成配置表单。

### 12.1 GET /v1/plugins/builtin-types

获取所有内置插件类型列表。

**响应 data**：插件类型数组

| 字段 | 类型 | 说明 |
|---|---|---|
| plugin_id | String | 插件标识（如 security、rate-limiter、jwt） |
| plugin_name | String | 插件名称（如 "安全插件"、"限流插件"） |
| stages | Array&lt;String&gt; | **S23-B4b 起替代 `plugin_phase`**（去相位，字段已删）：插件在链的哪一段产生效果（链页阶段徽章口径）——`["PRE"]` / `["POST"]` / `["PRE","POST"]` |
| description | String | 插件功能描述 |
| config_schema | Object | 配置 JSON Schema（用于前端动态表单生成；键名与各 `*PluginConfig` 真实配置键逐键对齐，S23-B4b 漂移修正，小数字段为 `number`、整数字段为 `integer`） |

**stages 三组清单**（30 类，口径 = `BuiltinPluginTypeRegistry`）：

| stages | 含义 | 类型 |
|---|---|---|
| `["PRE"]` | 只在前置段生效（20 类） | security、basic-auth、key-auth、jwt、oauth2、sign、rate-limiter、sentinel、rewrite、redirect、param-mapping、context-path、request、tracing、websocket、waf、cryptor-request、sharing、mock、dingtalk |
| `["POST"]` | 只在响应段生效（3 类） | modify-response、cryptor-response、watermark |
| `["PRE","POST"]` | 前后段都生效（7 类；S23-B3 由成对 PRE/POST 两行合并的单类） | circuit-breaker、logging、logging-kafka、logging-es、metrics、cache、retry |

> 目录 30 类数量不变（成对合并不产生新/删目录项）；`stages` 与内置类 `phase()` 由
> `BuiltinPluginTypeServiceTest` 期望表钉住。

**重点类型配置键**（S23-B4b 对齐后的键名与缺省，全键集以目录为准；键为 JSON 内实际键名）：

| 类型 | 配置键 |
|---|---|
| cache | `ttlSeconds`（缺省 300）、`maxBodySize`（缺省 1048576）、`mode`（LOCAL/DISTRIBUTED）、`cacheKeyTemplate`（保留字段，现状未使用）、`methods`（缺省 `["GET"]`，非表内方法透传不缓存）、`statusCodes`（缺省 `[200]`）、`keyHeaders`（缺省 `["Authorization","Cookie"]`，有则参与、无则不计——匿名共享、带凭据隔离；显式 `[]` 关闭身份隔离）、`respectCacheHeaders`（缺省 `true`：响应带 `Set-Cookie` 或 `Cache-Control: no-store/no-cache/private` 不缓存）、`maxEntries`（缺省 10000，本地模式条目上限）。**运维约定：cache 启用时须排在鉴权插件之后**（S23-B3 起缓存真正写入条目） |
| modify-response | `addHeaders`、`replaceHeaders`、`removeHeaders`、`statusCode`、`addBodyKeys`、`replaceBodyKeys`、`removeBodyKeys`（S23 起响应体改写走晚绑定桥真实生效；错误信封不被 `statusCode` 改写，保 ADR-015） |
| cryptor-request | `algorithm`、`secretKey`、`decryptFields` |
| cryptor-response | `algorithm`、`secretKey`、`encryptFields`（响应体加密同走晚绑定桥） |
| logging-kafka | `enabled`、`sampleRate`（0-1，number）、`maxBodySize`、`bootstrapServer`、`topic`、`producerGroup`、`compressAlg` |
| logging-es | `enabled`、`sampleRate`（0-1，number）、`maxBodySize`、`host`、`port`、`indexName`、`username`、`password`（敏感，加密存储）、`desensitizeRules` |
| circuit-breaker | `circuitEnable`、`failureRateThreshold`（number）、`waitDurationMs`、`permittedCallsInHalfOpen`、`slidingWindowSize`、`minimumNumberOfCalls`、`timeoutDurationMs`、`limitForPeriod`、`limitRefreshPeriodMs`、`fallbackUri`（S23 起熔断对上游故障真实可达） |
| retry | `retryCount`、`strategy`（FIXED/EXPONENTIAL/FAILOVER）、`waitDurationMs`、`multiplier`（number）、`maxWaitDurationMs`、`retryStatusCodes`、`failoverUpstream`（S23 起对上游故障真实可达；**只对无请求体的请求生效**，对齐 SCG Retry 官方默认，并复位 SCG 路由状态） |

**config_schema 示例**（rate-limiter，照目录现值）：

```json
{
  "type": "object",
  "properties": {
    "limit": { "type": "integer", "title": "限流阈值" },
    "window": { "type": "string", "title": "时间窗口（兼容旧字段，改用 periodMs）" },
    "dimension": { "type": "string", "title": "限流维度", "enum": ["IP", "ROUTE", "GLOBAL"] },
    "mode": { "type": "string", "title": "限流模式", "enum": ["LOCAL", "DISTRIBUTED"] },
    "periodMs": { "type": "integer", "title": "时间窗口(毫秒)" }
  }
}
```

### 12.2 GET /v1/plugins/builtin-types/{pluginId}/schema

获取单个内置插件类型的配置 Schema。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| plugin_id | String | 插件标识 |
| plugin_name | String | 插件名称 |
| config_schema | Object | 配置 JSON Schema |

### 12.3 POST /v1/plugins/validate-config

校验插件配置 JSON 是否合法。**无需 Idempotency-Key**。裸 Map 响应。

> **校验语义（实际实现，`BuiltinPluginTypeService#validateConfig`）**：**仅两步**——① `plugin_id` 是否在目录内（未知 → errors 加 `{field:"plugin_id"}` 条目）；② `config` 非空时能否解析为 JSON 对象（解析失败 → errors 加 `{field:"config", message:"配置不是合法 JSON: ..."}` 条目）。**不按 config_schema 做字段级校验**（不查必填、不查类型、不查枚举）——字段级校验目前是前端动态表单的职责；`errors[].field` 当前只有 `plugin_id` / `config` 两个取值，不是任意字段路径。

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| plugin_id | String | 是 | 插件标识 |
| config | String | 是 | 配置 JSON 字符串 |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| is_valid | Boolean | 是否合法（errors 为空即 true） |
| errors | Array | 校验错误列表（结构见上注；校验通过为空数组） |
| errors[].field | String | `plugin_id`（类型未知）或 `config`（JSON 非法） |
| errors[].message | String | 错误描述 |

---

## 13. 实现状态标记（现行口径，2026-12-18 按 Controller 实测重写）

> 旧版本章的「⚠️ 已实现但返回硬编码零值 / ❌ 未实现 upload-jar、validate-groovy、conditions、children、builtin-types、GET /v1/plugins/{id}」等表述**全部过期**——上述端点均已实现且接入真实数据。本表以 `gateway4j-admin` 14 个 Controller 的注解扫描结果为唯一事实源（共 77 个端点），`node scripts/check-api-contract.mjs` 可机读复核。历史 §13.4「结构性改造项」（树形列表 / parent_route_id / binding_config / configSchema / topology edges / 真实指标）**全部已完成**，不再逐项列。

### 13.1 已实现端点（全量，77 个）

| Controller（类级前缀） | 端点 | 契约章节 |
|---|---|---|
| AuthController（/v1/auth） | POST /login；POST /refresh | §3 |
| RouteController（/v1/routes） | GET /（树形列表）；GET /{id}；GET /{id}/sync-status；POST /；PATCH /{id}；DELETE /{id}；POST /{id}/publish；POST /{id}/offline；POST /validate；POST /{id}/duplicate；POST/PUT/DELETE /{id}/conditions…；GET /{id}/children；PUT /sort；GET/POST/PUT/DELETE /{id}/plugins…；PUT /{id}/plugins/sort；GET /{id}/plugin-chain | §4 / §9 / §10 / §11 / §17.1 / §20.5 / §20.6 |
| RouteBulkController（/v1/routes） | POST /batch；POST /bulk-publish；POST /bulk-offline；POST /bulk-delete | §19.1 / §18.7（bulk 扩展） |
| RouteDiagnosisController（/v1/routes） | GET /scg-capabilities；POST /scg-validate；POST /scg-shadow-check；POST /{id}/upstream-probe | §20 / §21.1 |
| RouteTransferController（/v1/routes） | GET /export；POST /import；POST /import/validate；POST /import/snapshot；POST /import/rollback | §14 |
| OpenApiController（/v1/open） | GET /routes/export；POST /routes/import；POST /routes/import/validate；POST /routes/{id}/publish；POST /routes/{id}/offline | §15 |
| PluginController（/v1/plugins） | GET /（分页）；GET /{id}；POST /；PATCH /{id}；DELETE /{id}；POST /{id}/enable；POST /{id}/disable；GET/POST /global-chain；PUT/DELETE /global-chain/{bindingId}；PUT /global-chain/sort；GET /global（Deprecated 别名）；PUT /global/sort（Deprecated 别名）；GET /builtin-types；GET /builtin-types/{pluginId}/schema；POST /validate-config；POST /upload-jar；POST /validate-groovy | §5 / §12 |
| PluginRuntimeStatusController（/v1/plugins） | GET /runtime-status | §5.11 |
| MonitorController（/v1/monitor） | GET /routes/status；GET /routes/traffic-summary；POST /route-simulate；GET /routes/{id}/metrics；GET /timeseries；GET /gateway/timeseries；GET /topology；GET /error-logs；GET /trace-logs/{traceId} | §6 / §17.2 / §18.1 / §20.8 / §20.9 / §6.4 |
| MonitorStreamController（/v1/monitor） | GET /stream（SSE） | §18.4 |
| ConfigController（/v1/config） | GET /sync-status | §17.1 |
| UiLayoutController（/v1/ui/layouts） | GET /{key}；PATCH /{key}；DELETE /{key} | §22 |
| V2RouteController（/v1/v2/routes） | GET /{id}/decision-tree | §23.1 |
| V2DebugController（/v1/v2/debug） | POST /replay | §23.2 |

> `GET /v1/plugins/{id}`、`POST /v1/plugins/upload-jar`、`POST /v1/plugins/validate-groovy`、条件三端点、`GET /{id}/children`、`GET /v1/plugins/builtin-types`、`GET /v1/plugins/builtin-types/{pluginId}/schema`、`GET /v1/monitor/routes/{id}/metrics` 均**已实现**（PluginController / RouteController / MonitorController 相应行）；监控 status / topology 已接 Micrometer + Redis 快照真实指标，不再硬编码。

### 13.2 已知缺口（真正未实现 / 待立项）

| 缺口 | 性质 | 说明 |
|---|---|---|
| 前端仍调用 5 个已删端点 | **代码缺口（契约本身正确）** | `gateway4j-admin-ui/src/api/routes.ts:229,232,258,489,495` 调 canvas / canvas-apply / versions / versions-diff（后端无 Controller）→ `scripts/check-api-contract.mjs` 当前 exit 1；待前端下线调用 |
| 写操作幂等后端不强制 | 待立项 | `Idempotency-Key` 由前端自动附带，admin 侧 idempotency 基座未接线（见 §2.1/§2.3） |
| 敏感配置加密未接线 | 待立项 | 全仓无 `EncryptedFieldTypeHandler` / `@Sensitive` 使用；`gw_plugin.config` / `gw_route_plugin_binding.binding_config` 仅 JSONB 明文落库（CLAUDE.md 的敏感加密表述属目标态） |
| 管理面统一信封未覆盖全部端点 | 待立项 | 裸响应端点清单见 §2.2；失败路径已统一失败信封 |

---

## 14. 路由导入导出接口（V1.3.0 新增）

> 路由包自包含：引用关系用 route_name（route_key）和 plugin_id 字符串，不含雪花 ID，可跨环境导入。
> **S13-B2 起包内节点携带 SCG 三字段** `predicates[]` / `filters[]` / `metadata`
>（导出整包批量装载——恰好两条 IN 查询，含嵌套子路由；旧包无该字段 = 无，导入完全兼容）。

### 14.1 GET /v1/routes/export

导出路由包。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_ids | Array<String> | 否 | 指定导出的路由 ID，不传导出全部（含子路由） |
| status | String | 否 | 按状态过滤 |

**响应 data**：

```json
{
  "version": "1.0",
  "exported_at": 1784454000000,
  "routes": [
    {
      "route_name": "dispatch-v2",
      "route_type": "DISPATCH",
      "path": "/api/hello",
      "sort_order": 0,
      "predicates": ["Host=**.example.com", "Method=GET,POST"],
      "filters": ["AddRequestHeader=X-Foo, bar"],
      "metadata": "{\"team\":\"pay\"}",
      "conditions": [
        { "condition_type": "HEADER", "operator": "EQ", "condition_key": "X-Version",
          "condition_value": "v2", "target_route_key": "test-backend", "priority": 0 }
      ],
      "plugins": [
        { "plugin_id": "jwt", "binding_config": "{}", "sort_order": 0 }
      ],
      "children": [
        { "route_name": "test-backend", "route_type": "BACKEND", "path": "/api/hello",
          "predicates": [], "filters": ["StripPrefix=1"], "metadata": "{}",
          "conditions": null, "plugins": [], "children": [] }
      ]
    }
  ]
}
```

> **S13-B2 节点新字段**：`predicates` = SCG 原生谓词定义串（`Path=` 已抽取至 `path`
> 不重复出现，按 sort_order→id 有序，无则空数组）；`filters` = SCG 原生 filter 定义串
>（同口径）；`metadata` = `gw_route.metadata` 落库值原样带出（**JSON 字符串**，内容为
> JSON 对象）。子路由（children 内）同样带出。

### 14.2 POST /v1/routes/import

导入路由包。**需携带 Idempotency-Key**

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| data | Object | 是 | 导出的路由包 JSON |
| strategy | String | 是 | 冲突策略：SKIP（同名跳过）/ OVERWRITE（同名覆盖）/ ERROR（同名报错） |

> **S13-B2 SCG 字段导入口径**（与 batch/PATCH 同一校验器）：
> - 包内节点 `predicates` 出现 `Path=` 时，**它是 path 的唯一真相源**（抽取落 `gw_route.path`，Path= 本身不落谓词行）；
> - 节点同时携带 `path` 且与 Path= 抽取结果**不一致 → `10100` 整单拒收**（不静默二选一；预检 §14.3 先行报出）；
> - 新建路由的谓词/过滤器按声明顺序落行（sort_order 从 0）；`metadata` 缺省 `{}`；
> - OVERWRITE 命中既有路由时谓词/过滤器**整体替换**（删旧插新）；包内无 `path` 且无 `Path=` 时既有 path 定向置 NULL；
> - 旧包（三字段缺省 null = 无）：不写 SCG 行、metadata 落 `{}`，SKIP/OVERWRITE/ERROR 语义不变。

> **S16-B2 OVERWRITE 命中已发布路由 = 拒绝该节点**：包内同名路由当前 `status=PUBLISHED`
> 时，OVERWRITE **不再原地覆盖**（旧行为是原地改配置 + 强制打回 DRAFT 直接写表，绕过
> 版本轨迹/推送/审计——2026-12-02 用户裁决废除）：该节点进 `errors`
>（`{"route_name":"<同名路由>","message":"路由已发布，请先下线再导入覆盖"}`），**不写库、
> 不改状态、不清子行**；其余节点语义不动（按节点收集 errors，非整包原子拒绝）。已发布
> 路由的修改须经「下线 → 改 → 发布」走正常发布流（版本快照/ConfigChangeEvent 推送/审计
> 齐全）；预检 §14.3 以 `published_conflicts` 同步标注。OFFLINE/DRAFT 命中照旧原地覆盖
>（覆盖后落 DRAFT，既有语义不变）。

> **S23-B4b / S24-B3 导入兼容（行模型去相位 + 作用域退场）**：
> - 旧工具 / 第三方按旧行模型导出的包，`plugins[]` 项可能多带 `plugin_phase`（S23 行级旧键）与
>   `scope`（**S24 起行级旧键**，`gw_plugin.scope` 列已删）——导入包严格校验（ADR-006
>   FAIL_ON_UNKNOWN_PROPERTIES）**只对这两个旧键豁免**（`RoutePackage` 的
>   `@JsonIgnoreProperties({"plugin_phase", "scope"})`），值被忽略、不落库；其余未知字段照旧整单拒收。
>   **`sort_order` 不在豁免表**——它是绑定节点的活字段（路由段顺序），列入会把包内绑定序一并忽略（退化为位置序）。
> - 包内引用 `-post` 后缀插件行（如 `logging-post`）的绑定：V1.8.0 迁移后这些 plugin_id
>   不复存在，导入时按「插件不存在」记入该节点 `errors` 并跳过该绑定（路由本体照常导入），
>   预检 §14.3 报进 `missing_plugins`——旧包应先改用合并后的基础 plugin_id 重新导出。
> - **路由包不变（S24）**：`bindings` 保持路由段语义——包内只带路由段位置，共享段位置不经路由包导入 / 导出（走快照 `shared_chain`，§14.4）。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| total | Integer | 包内路由总数 |
| created | Integer | 新建数 |
| updated | Integer | 覆盖数 |
| skipped | Integer | 跳过数 |
| errors | Array | 失败明细 `[{route_name, message}]` |

### 14.3 POST /v1/routes/import/validate

导入预检（dry-run）。**无需 Idempotency-Key**

**请求**：路由包 JSON

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| is_valid | Boolean | 是否可导入 |
| conflicts | Array<String> | 与现有路由同名的 route_name |
| published_conflicts | Array<String> | **S16-B2 新增（键恒在，空包也是空数组）**：`conflicts` 中当前 **`status=PUBLISHED`** 的 route_name 子集——OVERWRITE 导入时这些节点将被拒（文案「路由已发布，请先下线再导入覆盖」）。**提示级**：不计入 `is_valid`（拒收发生在导入侧、按节点进 `errors`） |
| missing_plugins | Array<String> | 引用但不存在的 plugin_id |
| missing_targets | Array<String> | 条件引用但不存在的 target_route_key |
| cycle_warnings | Array<String> | 导入后会形成循环的警告 |
| invalid_definitions | Array<String> | **S13-B2 新增**：SCG 定义串结构校验不通过的**可读条目**（含路由名）——超长（≤500）/ 多个 Path= / `path` 与 `Path=` 不一致等；口径与正式导入完全一致，非空 → `is_valid=false`。空白定义串按 batch/PATCH 同口径清洗丢弃，不作为错误 |

### 14.4 导入快照与回滚（POST /v1/routes/import/snapshot、POST /v1/routes/import/rollback）

`POST /v1/routes/import/snapshot` 把当前全量路由序列化存档（返回 `{snapshot_id, route_count}`）；
`POST /v1/routes/import/rollback` 事务内清空当前路由数据（路由/条件/绑定/画布）后按快照恢复
（返回 `{restored:N}`）。**均需携带 Idempotency-Key**（30/min 限流护栏）。

> **S13-B2 快照携带 SCG**：快照内每条路由新增 `predicates[]`、`filters[]`（定义串，
> 按 sort_order→id 有序；建快照整表批量装载——恰好两条 IN 查询）与 `metadata`
>（JSON 字符串，即 `gw_route.metadata` 落库值原样进快照）；
> 回滚按快照原顺序还原（sort_order 从 0 重建，相对顺序 = SCG 声明顺序语义），
> metadata 还原到 `gw_route.metadata`。
> **旧快照兼容口径**：无这三个字段的旧快照（反序列化为 null）回滚时**不写任何 SCG 行**、
> metadata 归一缺省 `{}`——与 S13-B2 之前的行为完全一致。
>
> **S23 单链化后回滚旧快照**：快照绑定按 plugin 数值主键还原；V1.8.0 已把成对 `-post`
> 行**物理删除**（合并进基础行），旧快照里指向这些已删行的绑定在回滚时**跳过**（代码口径
> 「插件已不存在，绑定无法恢复」，其余绑定与路由照常还原），不会被重建为悬空引用。
>
> **S24 位置模型：快照版本 1.2 带共享段**：快照包新增顶层可选
> 顶层 `sharedChain:[{pluginId, bindingConfig, sortOrder}]`（快照包体是内部 camelCase 格式，与 `routeName` 等既有键自洽；文档与 dry-run 响应字段写作 `shared_chain`；共享段位置整体入快照，插件定义
> 不入快照——回滚时按 plugin_id 校验存在性，定义已删的位置跳过不重建）；`bindings` 计数只算
> 路由段。**回滚规则**：快照带 `shared_chain` → 共享段**整体替换**（先硬删现有共享段位置再按
> 快照序重建，完成后另发一条 global-plugin 变更事件触达网关）；**旧快照（不带）→ 共享段保持
> 现状不动**（回滚管辖范围 = 路由 + 路由段，只重建路由与路由段绑定）。dry-run 预览同步给出
> `current_counts.shared_chain` / `will_restore.shared_chain`（旧快照为 null）与
> `will_restore.shared_chain_untouched`（true = 本快照不管共享段）。真回滚三重门不变
>（dry-run + confirm_snapshot_id + 2/min，ADR-007）。

---

## 15. 开放 API（三方系统直连，V1.3.0 新增）

> 供三方平台以编程方式管理路由，无需登录控制台。
> 认证方式：**HMAC-SHA256 签名**（framework4j-signature），不使用 JWT。
> 请求头：`X-Access-Key` + `X-Timestamp` + `X-Nonce` + `X-Signature`。

### 15.1 签名算法

```
stringToSign = METHOD + "\n" + URI + "\n" + timestamp + "\n" + nonce + "\n" + bodyMd5
signature    = Base64( HMAC-SHA256( secret, stringToSign ) )
bodyMd5      = hex( MD5( 请求体原始字节 ) )；GET/空请求体 = hex( MD5("") )
```

（实现即 framework4j-signature 的 `SignatureUtil.buildStringToSign(method, uri, ts, nonce, bodyMd5)`
+ `MacUtil.hmacSha256Base64`——以代码为准。历史版本此处误写为
`accessKey + timestamp + nonce + bodyMd5` 且标注 hex，实际签名串**含 method 与 URI、
不含 accessKey**，输出为 **Base64**。）

> **S18-B9 body 绑定是明确契约**：`bodyMd5` 必须按真实请求体字节计算。
> 服务端（admin 侧 `OpenApiBodyCacheConfiguration`）在签名校验前把 `/v1/open/*`
> 请求体预读进可重复读缓存，签名拦截器算到的恒为完整 body 的 md5——
> 篡改 body 沿用旧签名、或按空 body md5 计算签名，一律 401/10302。
> 客户端参考实现见回归脚本 `b7_open.py` 的 `sign_headers`。

| Header | 必填 | 说明 |
|---|---|---|
| X-Access-Key | 是 | 分配的 appKey |
| X-Timestamp | 是 | 毫秒时间戳，±5min 内有效 |
| X-Nonce | 是 | 随机字符串，10min 内不可重复 |
| X-Signature | 是 | HMAC-SHA256 签名（**Base64**） |

### 15.2 GET /v1/open/routes/export

同 14.1，签名认证。

### 15.3 POST /v1/open/routes/import

同 14.2，签名认证。

### 15.4 POST /v1/open/routes/import/validate

同 14.3，签名认证。

### 15.5 POST /v1/open/routes/{id}/publish

发布路由，签名认证。

### 15.6 POST /v1/open/routes/{id}/offline

下线路由，签名认证。

---

## 16. 实现状态更新（现行口径）

### 16.1 端点状态

> 旧表「§3-§8 全部端点 ✅ 已实现 / §13 标记端点全部已实现」自相矛盾且已过期：§7 用户角色、§8 字典已删除（§7 墓碑注记），其余原标「未实现」的端点早已落地。**全量端点状态唯一事实源 = §13.1（77 端点，全部已实现）+ §13.2（已知缺口）**，本节不再重复罗列。

### 16.2 结构性改造项状态

| 改造项 | 状态 |
|---|---|
| GET /v1/routes 树形 + children/plugins | ✅ 已完成 |
| PATCH /v1/routes/{id} parent_route_id | ✅ 已完成 |
| bindings 含 binding_config | ✅ 已完成 |
| GatewayPlugin.configSchema() | ✅ 已完成（默认 "{\"type\":\"object\"}"） |
| Monitor topology 实际 edges | ✅ 已完成 |
| Monitor status Micrometer 指标 | ✅ 已完成 |
| 路由树/详情/PATCH 携带 SCG 谓词/过滤器/metadata（S13-B1/B2，§20.5–§20.7） | ✅ 已完成 |
| SCG 诊断：capabilities / validate / shadow-check + 列表与详情 shadow_warnings（S13-B3，§20.1–§20.5） | ✅ 已完成 |
| 模拟器重写：逐谓词真值表 / 转发预览 / 候选草稿（S13-B4，§20.8） | ✅ 已完成 |
| 监控降级标记 / 健康探测 GET 兜底 / 审计操作人归因（S13-B5，§20.9 + §18.2 注记） | ✅ 已完成 |
| 插件链单链化：绑定写操作触达网关 + 指纹覆盖六表 / 引擎单链洋葱 / 成对插件合并 / 行模型去相位 / 视图与模拟链路单链收口 / 目录 stages（S23 B1–B5；迁移已压扁进 V1.0.0） | ✅ 已完成 |
| 插件位置模型：行 = 定义（去 scope / sort_order）/ 位置 = 绑定行（共享段 route_id NULL + 路由段）/ 共享段五端点（§5.12）/ 覆盖规则与 effective_config / plugin-chain 顶层 overridden / 模拟链路单链 + 顶层 overridden / 拓扑 global_chain 取共享段 / 快照 1.2 shared_chain 与分段回滚（S24 B1–B5；内置插件按位置取配置已落地） | ✅ 已完成 |

### 16.3 内置插件清单更新（30 种）

在 V1.2.0 的 28 种基础上新增 2 种：

| 插件 | plugin_id | 阶段（stages） | 说明 |
|---|---|---|---|
| 钉钉认证 | dingtalk | PRE | 钉钉 SSO OAuth2 登录，回调换取用户信息注入 X-User 头 |
| 安全水印 | watermark | POST | HTML 响应注入水印 JS（</body> 前），stripCsp=true 时移除 CSP 头 |

> **S23-B4b 更正**：watermark 的阶段此前误记为 `PRE`，目录口径为 `["POST"]`（该插件只改写响应）。
> 全量 30 类的 stages 三组清单见 §12.1；阶段概念已去相位（`plugin_phase` 删除，`stages` 为
> 描述性元数据），全键集以 `GET /v1/plugins/builtin-types` 为准。

#### 16.3.1 dingtalk 配置键（S11-1 补强，schema 见 GET /v1/plugins/builtin-types/dingtalk/schema）

| 键 | 类型 | 缺省 | 说明 |
|---|---|---|---|
| enabled | Boolean | `true` | 启用开关（S23-B4b 目录补记） |
| corpId | String | — | 企业 CorpId |
| appKey | String | —（**schema required**） | 应用 AppKey（Client ID） |
| appSecret | String | —（**schema required**） | 应用 AppSecret（Client Secret） |
| loginServer | String | —（**schema required**） | 登录中心地址，**必填**——跨域名 SSO 回调严格对应 `{loginServer}/_dingtalk/callback`，须与钉钉应用回调域名一致（`4a9c0f9` 起由可选升必填） |
| cookieName | String | `fu-gw-token` | 会话 Token Cookie 名 |
| stripGatewayCookies | Boolean | `true` | **转发上游前剥离网关 Cookie**（`fu-gw-token` / `fu-gw-nick`），防止上游拿到网关会话与展示身份（`04cbc3e` 新增） |
| excludePaths | String[] | — | 放行路径（不走登录闸） |
| excludeFileExt | String[] | — | 放行文件扩展名 |
| stateSecret | String | appSecret 派生 | §1 state CSRF HMAC 密钥；缺省 SHA-256(appSecret) 32 字节（schema 标 password 形态） |
| stateTimeout | Integer | 300 | §1 state 签名时效（秒） |
| jwtSecret | String | 回落 appSecret | §4 会话 JWT HS256 密钥；缺省回落 appSecret 并告警一次（schema 标 password 形态） |
| tokenTimeout | Integer | 43200 | §4 会话 JWT 有效期（秒，43200=12h） |
| basePath | String | `""` | logout / SSO 路径前缀；空 → 默认 `/​_dingtalk/*` 与 `/logout`（schema 现行口径） |
| logoutRedirect | String | `""` | §5 logout 后跳转地址；空 → 200 JSON，非空 → 302 该址 |
| apiBaseUrl | String | `https://api.dingtalk.com` | 出站 API 域名前缀（S23-B4b 目录补记） |

> **跨域名 SSO 流程（`4a9c0f9`，前端指南 `gateway4j-admin-ui/src/docs/plugins/dingtalk.md` 为操作事实源）**：根域 Cookie 共享 + `/_dingtalk/login|callback|local-login|logout` 端点族、state CSRF 校验、用户信息经 `X-User-*` 头注入（mobile 脱敏）、`stripGatewayCookies` 出站剥离。

**fu-gw-nick 展示 cookie（S11-6）**：登录成功（回调 302 前）与 `fu-gw-token` 一同下发第二个 Set-Cookie——名 `fu-gw-nick`、**非 HttpOnly**（水印脚本需 JS 可读，会话 token cookie 保持 HttpOnly 不变）、其余属性镜像 token cookie（Path=/）。值=`URLEncoder.encode(maskedNick + "|" + maskedMobile, UTF_8)`（先拼接后整体 encode，`|`→`%7C`，水印脚本 decode 后再 split）；脱敏**服务端执行、原始 PII 不进浏览器**（nick=首字+`*`+余字，1 字不脱敏；mobile=前3+`****`+后4；段为 null/空串则留空，如 `|138****8000`）。生命周期=浏览器会话级（随 token cookie）；logout（含 401 清 cookie 分流）以 maxAge=0 与 token cookie 同步过期清除。读取契约见 16.3.2。

#### 16.3.2 watermark 配置键（S11-2 补强，schema 见 GET /v1/plugins/builtin-types/watermark/schema）

| 键 | 类型 | 缺省 | 说明 |
|---|---|---|---|
| enabled | Boolean | `true` | 启用开关（S23-B4b 目录补记） |
| org | String | `企业` | 水印组织名称（`#org` 变量缺省值） |
| textTemplate | String | — | **主文案 SpEL 模板**（`4a9c0f9` 新增）：`#{...}` 混排，如 `#{#org} · #{#header['X-User-Nick'] ?: '访客'}`；留空沿用默认静态文案行为 |
| subTextTemplate | String | — | **副文案 SpEL 模板**（同上）：如 `#{#header['X-User'] ?: #clientIp} #{#date}`；留空沿用默认 |
| color | String | `rgba(200, 128, 128, 0.10)` | 水印颜色 |
| width / height | Integer | 360 / 180 | 单枚水印尺寸（px） |
| fontSize | Integer | 24 | 字号 |
| rotate | Integer | -20 | 旋转角度 |
| maxBodyLength | Integer | 1048576 | 参与注入的最大响应体长度（字节，超限透传；gzip 响应先解压再注入） |
| scriptUrl | String | — | 自定义水印脚本 URL |
| sessionCookieName | String | `fu-gw-token` | 会话 cookie 名（对齐 dingtalk cookieName），脚本据此读 JWT payload 个性化文案 |
| stripCsp | Boolean | false | 是否剥离 Content-Security-Policy 头；缺省保留，true 时仅在注入路径删除 |
| blindEnabled | Boolean | `false` | **启用隐藏暗水印**（`04cbc3e` 新增）：极小字号 + 肉眼不可见微色差密铺，机器通道（离线显影工具 `tools/blind-watermark-extractor.html`）可还原 |
| blindTemplate | String | `#{#header['X-User'] ?: #clientIp} #{#now}` | 暗水印文案 SpEL 模板（默认：用户 ID + 服务端时间） |
| blindAlpha | Number | `0.015` | 暗水印透明度（8-bit 有效下限 ~0.004，推荐 0.012~0.02，对应 3~5 色阶） |
| blindColor | String | `#0000ff` | 暗水印基色（默认纯蓝：人眼对蓝通道最不敏感且深浅色背景均有色差） |
| blindFontSize | Integer | 11 | 暗水印小字号（px） |
| blindWidth | Integer | 180 | 暗水印密铺单元格宽（px） |
| blindHeight | Integer | 80 | 暗水印密铺单元格高（px） |
| blindRotate | Integer | -10 | 暗水印旋转角度（小角度更利于 OCR 识别） |

**textTemplate / subTextTemplate / blindTemplate 的 SpEL 边界（只读，`WatermarkSpelEvaluator`）**：`#{...}` 混排模板经 `SimpleEvaluationContext.forReadOnlyDataBinding()` 求值——**天然禁 `T()` / `new` / 类型引用**；可用变量 = `#org` / `#header['名称']`（大小写不敏感，取首个值）/ `#cookie['名称']` / `#query['名称']` / `#host` / `#path` / `#clientIp` / `#traceId` / `#date`（日期）/ `#now`（时分秒）/ `#daysSince2000`；白名单静态函数 = `#urlDecode` / `#maskName` / `#maskMobile` / `#crc16`。**模板只读渲染，不能改变请求/响应行为**。

**用户化身份来源（S11-6）**：脚本 resolveIdentity 优先读展示 cookie `fu-gw-nick`（cfg.nickCookie，键随内联 cfg 字面量与 scriptUrl 外链引导同步传导；DingTalkPlugin 下发，值已服务端预脱敏，decodeURIComponent 后 split('|') 直接使用，nick 段非空才进用户化文案）；读不到/无 nick 段再回落 sessionCookieName 会话 cookie 的 JWT payload 解析 + 本地脱敏（maskName/maskMobile 保留）——HttpOnly 会话 cookie 不可 JS 读，JWT 回退仅服务非 HttpOnly 部署。

---

## 17. P1 修复新增契约（2026-10-29）

### 17.1 GET /v1/config/sync-status（P1-3 发布生效确认；S19-B4 起多实例口径）

读网关 reload 水位（Redis **HASH** `gateway4j:config:sync`，field = instanceId（`gateway4j.instance-id` 覆盖或 `host:<local.server.port>`），engine 每次 reload 成功后写 30s 心跳；HASH 无独立 TTL，死实例 field 靠新鲜窗口剔除）并比对 DB 全局版本（`GREATEST(max gw_route.config_version, max gw_plugin.config_version)`）。**裸 Map 响应**（ConfigController → ConfigSyncStatusService#readSyncStatus）。

**响应 data**（键恒在，除注明「键缺省」者）：

| 字段 | 类型 | 说明 |
|---|---|---|
| available | Boolean | 网关水位是否已知 = **存在新鲜实例**（updated_at 在 120s 新鲜窗口 `FRESH_WINDOW_MS` 内；Redis key 缺失 / 全部 field 过期 / Redis 拒连 / field 坏 JSON → false，接口绝不 500） |
| gateway | Object\|null | **兼容字段**（前端 usePublishSync 消费）= `updated_at` 最新的实例视图 `{instance, version, fingerprint, updated_at}`；无新鲜实例时为 null（单实例部署下即修前行为） |
| db_version | Number | DB 全局最大 config_version（查询失败按 0 降级） |
| in_sync | Boolean | **全部新鲜实例都追平**（任一掉队即 false；available=false 恒 false——宁报未同步，不误报已生效）。单实例判定 = 该实例 version==db_version 且 fingerprint 与集群共识一致 |
| instance_count | Integer | 新鲜实例数 |
| instances | Array | 每个新鲜实例一行 `{instance, version, fingerprint, updated_at, in_sync}`（按 instance 名排序）；行内 `in_sync` = version 追平 DB **且** fingerprint 与集群共识一致（共识 = 出现次数最多的指纹，并列取字典序最小——version 判「发布追平」，fingerprint 判「内容一致」，少数派即漂移） |
| instances_out_of_sync | Array&lt;String&gt; | **掉队实例名清单**（点名；排序后输出）。**全部同步时键缺省** |
| degraded | Boolean | **键恒在**（S13-B5）：「数据源读失败」（Redis 拒连 / field 坏 JSON / DB 版本查询失败）显式 true；key 缺失 / 无新鲜实例是「水位未知」的真实事实（available=false 已表达），不算降级 |
| degraded_reason | String | 仅 degraded=true 时出现；双端同时失败以「；」连接两条原因 |

> 路由粒度端点 `GET /v1/routes/{id}/sync-status`（RouteController，`ApiResponse` 信封）复用同一 service、同一形状；单实例部署下两键形状与 S19-B4 前兼容（`gateway` 即唯一实例）。

### 17.2 GET /v1/monitor/timeseries（P1-6 指标时序）

Prometheus 优先：`gateway4j.monitor.prometheus-url` 配置且可达时走 Prometheus HTTP API range query（`sum by (path)` 聚合 `gateway4j_requests_total`/`gateway4j_requests_errors`；分位数取 MetricsPlugin Timer 客户端分位 gauge `gateway4j_request_latency_seconds{quantile="..."}`——非 histogram bucket，`histogram_quantile()` 不适用；quantile 序列缺失时该分位退化 avg）。未配置/查询失败 → 快照平铺（本地 MeterRegistry + Redis 指标快照 `gateway4j:metrics:routes`），接口绝不 500。

**请求参数**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| routeId | Number | 是 | 路由 ID |
| timeRange | String | 否 | 1h/6h/24h/7d，默认 1h |
| granularity | String | 否 | 1m/5m/1h，默认 1m |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| source | String | `prometheus` \| `snapshot` |
| quantile_fallback | Boolean | 仅 source=prometheus 且 quantile 序列缺失（分位已按 avg 退化）时出现，值为 true |
| data_points | Array | 数据点（上限 500） |
| data_points[].timestamp | String | ISO-8601（`Instant.toString()`） |
| data_points[].total_requests | Number | 累计请求数 |
| data_points[].error_count | Number | 累计错误数 |
| data_points[].error_rate | Number | 错误率（total>0 时 errors/total，否则 0） |
| data_points[].avg_latency_ms | Number | 平均延迟 ms |
| data_points[].p50_latency_ms | Number | P50 延迟 ms（快照源=avg 退化） |
| data_points[].p95_latency_ms | Number | P95 延迟 ms（快照源=avg 退化） |
| data_points[].p99_latency_ms | Number | P99 延迟 ms（快照源=avg 退化） |

> 旧端点 `GET /v1/monitor/routes/{id}/metrics` 保持不动（兼容），其 data_points 亦为上述 8 字段。

### 17.3 写端点限流护栏（P1-8）

四类高危写端点加 `@RateLimit(limit = 30, window = "1m", scope = "ip")`（分布式滑动窗口，Redis 计数；超限 HTTP 429 + `Retry-After`，信封码 10500 TOO_MANY_REQUESTS）：

- 导入类：`POST /v1/routes/import`、`/import/validate`、`/import/snapshot`、`/import/rollback`
- 批量类：`POST /v1/routes/bulk-publish`、`/bulk-offline`、`/bulk-delete`
- JAR 上传：`POST /v1/plugins/upload-jar`
- Groovy 校验：`POST /v1/plugins/validate-groovy`

> 30/min 而非 5/min 的理由：e2e 回归 15 分钟内会打这类端点约 10~20 次，5/min 会误伤回归；30/min 保留防滥用价值。
> 静态护栏脚本：`node scripts/check-write-guardrails.mjs`（CI 可挂）。

---

## 18. P2 新增契约（2026-10-29）

### 18.1 POST /v1/monitor/route-simulate（P2-6 路由模拟 Debug 工具第一阶）

Apigee Trace-lite：**只回答「这个请求会被谁接住、绑了什么插件」，不做真实转发**。
匹配语义与数据面 `DynamicRouteLocator` 逐字对齐：仅 `status=PUBLISHED` 路由参与；
路径谓词 `PathPatternParser.defaultInstance` 解析 `normalizePath(path)` 后 matches；
DISPATCH 排序在前（order = -1_000_000 + sort_order）、BACKEND 按 sort_order，取顺序
第一个命中。需 Bearer Token。

**请求**：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| path | String | 是 | 模拟请求路径，如 `/api/user/1` |
| method | String | 否 | 回显用（当前 engine 路径谓词不区分方法），默认 GET |
| headers | Map<String,String> | 否 | DISPATCH HEADER 条件求值输入 |
| query | Map<String,String> | 否 | DISPATCH QUERY 条件求值输入 |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| matched | Boolean | 是否有路由接住请求 |
| route | Object\|null | 命中路由 `{id, route_name, route_type, path, upstream_url}` |
| evaluated | Array | 按求值顺序逐路由 trace：`{route_id, route_name, route_type, matched, path_matched, reason}`。`matched`=实际接住（仅胜者 true）；`path_matched`=纯谓词结果；reason 说明落选/命中原因 |
| dispatch | Object | 仅命中 DISPATCH 时出现：`{conditions:[{condition_type, operator, condition_key, condition_value, priority, matched, reason, target_route_id, target_route_name, target_resolvable}], weight_candidates:[...], resolved_target:Object\|null}`。HEADER/QUERY/PATH 条件现场求值；**BODY/GROOVY 需真实请求上下文，Trace-lite 跳过并注明**；WEIGHT 非请求谓词仅列 `{weight}` 候选不掷点（resolved_target 保持 null）；S10 批新增的 HOST/METHOD/COOKIE/REMOTE_ADDR/AFTER/BEFORE/BETWEEN 亦为请求谓词（engine 侧已支持），管理面 Trace-lite 暂不现场求值，模拟器后续同步 |
| plugins | Array | **S23-B4b 起单链有序列表**（原 `{global_pre:[...], route:[...], global_post:[...]}` 三段桶移除），**S24 位置模型**外→内序 = 共享段（未被覆盖的）在前 + 路由段在后，顶层另有 `overridden`（详见 §20.8 注记） |
| overridden | Array | **S24 新增**：被路由段同名定义覆盖掉的共享段位置列表（plugin-chain 同形状 `{plugin_id, plugin_name, binding_id, sort_order}`）；无覆盖 = 空数组 |
| request | Object | 回显 `{path, method}` |

> **plugins 单链口径（S23-B4b 单链化 + S24 位置模型，替换原三段桶说明）**：`plugins` 为**单链有序
> 数组**，顺序 = 执行的外→内序——共享段位置（定义 ENABLED、位置 sort 升序、同值按 binding id，
> 路由段里有同名定义的**不出现**、列进顶层 `overridden`）在前，路由段位置（绑定 `sort_order` 升序、
> 同值按 binding id；DISPATCH 赢家取**解析到的目标子路由**的路由段）在后，终点是转发。项内字段：
> 共享段项 = `{id, plugin_name, plugin_id, plugin_type, plugin_status, sort_order, binding_id,
> binding_config, effective_config, stages}`；
> 路由段项 = `{plugin_id, plugin_name, plugin_type, plugin_status, sort_order, binding_config,
> effective_config, bound_route_id, bound_route_name, stages}`。`effective_config`（S24 起）=
> 定义 config ‖ 位置覆盖配置浅合并。`stages`（S23 起，替代项内 `plugin_phase`）=
> 内置类型取目录口径（`["PRE"]`/`["POST"]`/`["PRE","POST"]`），JAR/Groovy/GROUP 或目录未
> 收录的历史行为空数组（前端不画阶段徽章）。候选草稿无绑定 → 仅共享段（且无覆盖）。

> **S13 指向注记（原文保留，部分表述已过期）**：S13-B4 起 `POST /v1/monitor/route-simulate`
> 已重写为逐谓词真值表 + 转发预览 + 候选草稿（§20.8）——上文「S10 批新增的
> HOST/METHOD/COOKIE/REMOTE_ADDR… 亦为请求谓词，管理面 Trace-lite 暂不现场求值」自
> S13 起**不再成立**：HOST/METHOD/AFTER/BEFORE/BETWEEN 现场求值，REMOTE_ADDR 可由
> 入参 `remote_address` 求值，路由级 SCG 谓词逐条求值；BODY/GROOVY/COOKIE 仍跳过。

### 18.2 GET /v1/monitor/routes/status 行内 `upstream` 扩展（P2-6 上游主动探测第一阶）

见 §6.1 表格 `upstream` 行。探测由管理面 `@Scheduled` 每 **30s** 一轮（fixedDelay）对全部
PUBLISHED BACKEND 路由 `upstream_url` 发 **HEAD（5s 超时，失败 GET 兜底一次）**，结果写
Redis HASH `gateway4j:upstream:health`（field=route_id，value
`{"reachable":Boolean,"latency_ms":Number,"checked_at":Number(ms)}`，key TTL **90s**）。
可达口径：HTTP 应答 status < 500（含 3xx/4xx——服务在应答即可达）；连接拒绝/超时/5xx =
不可达。探测调度异常吞掉 + 限频日志（60s 一条），HASH 停摆后自动过期，行内退 null。

> **S13-B5 口径修正**：HEAD 兜底条件从「HEAD 抛异常」放宽为「HEAD **非 2xx/3xx**
>（405/501/5xx 等）**也兜底 GET 一次、以 GET 的应答为准**」（不少实现不支持 HEAD，
> HEAD 的状态码不说明实例死活，`UpstreamHealthProbe#probeByHead`）——实拍 HEAD 405 /
> GET 200 的上游从「不可达」变可达。GET 口径不变（status < 500 可达；3xx 不跟随）。
> 上文「可达口径：HTTP 应答 status < 500」自 S13 起仅指 GET 兜底路径，HEAD 直达路径
> 为 2xx/3xx。读失败降级标记见 §20.9（行级 `degraded`）。

### 18.3 GET /v1/audit/logs（已删除）

> **章节留档说明（2026-12-18）**：审计日志**查询**端点已随 RBAC 收口（`2f31b12`）下线——无 AuditController。**审计写入照常进行**：`audit_log` 表仍在（V1.0.0 内联建表），framework4j-audit JdbcAuditSink append-only 落库，管理面无写路径；写端点的 `@Auditable` 注解与操作人归因（`OperatorAttributionConfiguration`，登录态用户名覆盖自报头，见 §20.9 注 2）均不变。审计数据目前只能查库，无 REST 读接口（如需前端变更记录页须先补后端）。

### 18.4 GET /v1/monitor/stream（P2-7 监控指标 SSE）

`text/event-stream`（SseEmitter，timeout 0 不限时）。**事件两类**（事件名固定给
`EventSource.addEventListener`），data 均为 JSON 字符串：

| 事件 | 频率 | data |
|---|---|---|
| `metrics` | 每 5s 节流（+订阅建立后首个 5s 周期） | `{"routes_total":N,"error_count":N,"total_requests":N,"at":epoch_ms,"degraded":bool[,"reason":str],"instance_count":N}`（口径同 /v1/monitor/routes/status：异常数=total>0 且 error_rate>0.05 的路由数。**S16-B3-1：`degraded` 键恒在**——任一路由的指标快照读失败（Redis 超时/拒连）即 `true` + `reason`（首条非空降级原因，如「上游健康态读取失败（Redis 不可用）」），数据仍照常给出（失败分量按 0）；下一拍读成功即回 `degraded:false`、`reason` 键消失。不新增事件类型、既有字段不变，前端旧消费方无感。**S19-B4：增补 `instance_count`** = Redis 指标快照里的存活数据面实例数（per-instance field 去重、60s 新鲜窗口内；0 = 快照不可用/未部署数据面）——`total_requests` 是**各实例快照的合并合计**（S19-B4 起多实例求和），而其中 in-flight 类数值本质是各实例采样时刻的近似合并：**单实例精确在途以数据面 `/actuator/prometheus` 的 `gateway4j_in_flight` gauge 为准**（S19-B5 导出），本事件与大盘的 `active_connections` 均为集群合并口径） |
| `config_changed` | 挂既有 ConfigChangeEvent | `{"type":"route\|plugin\|global-plugin","at":epoch_ms}` |

**鉴权形态（与全站不同）**：EventSource 无法携带 Authorization 头，本端点**不加
@RequiresToken**，改用 `?token=<access_token>` 查询参数 + 手工校验（TokenUtils 验签 +
BEARER 类型 + jti 撤销检查 + Redis nonce 强一致，与拦截器同源收紧）；失败返回 HTTP 401 +
信封 10200。安全取舍：**token 进 URL 会进访问/代理日志**——本端点只读监控聚合指标，
泄露面小，且 token 短时效（2h）+ 可撤销；管理面内网场景可接受（生产可在反向代理层
过滤该路径 query-string 日志加强）。前端用法：
`new EventSource('/v1/monitor/stream?token=' + accessToken)`。

客户端断开/超时/群发异常由注册表自动踢除清理；广播永不抛出，不影响主流程。

### 18.5 OpenAPI 文档暴露（P2-3）

- `GET /v1/api-docs` 返回 OpenAPI JSON（springdoc-openapi-starter-webmvc-ui
  2.8.9，对齐 Boot 3.5.x；具体 OpenAPI 规范版本以 springdoc 运行时配置为准——仓库未显式设置 `springdoc.api-docs.version`，如需 3.1 须加配置）；env 开关 `GATEWAY4J_API_DOCS_ENABLED`（默认 true）。
- swagger-ui 仅 dev：`springdoc.swagger-ui.enabled` 默认 **false**，env
  `GATEWAY4J_SWAGGER_UI_ENABLED=true` 开启后访问 `/v1/swagger-ui.html`。
- **安全取舍**：api-docs 会暴露接口清单——本管理面处于内网、全部业务端点仍需 Bearer
  Token（springdoc 端点无 @RequiresToken 注解，framework4j TokenInterceptor 为注解驱动，
  天然放行，无需额外白名单；rate-limit 拦截范围同样不含该路径），暴露面与 Kong Admin
  API 同级，内网管理面可接受。生产封闭环境可设
  `GATEWAY4J_API_DOCS_ENABLED=false` 一键关闭。

### 18.6 凭证外部化与 secret 轮换语义（P2-9 遗留有效部分）

> **原「首启弱口令检测与改密端点」已删除**：登录响应的 `password_stale` 字段、
> `POST /v1/users/{id}/reset-password` 与 `PATCH /v1/users/{id}` 改密端点均随用户表
> 收口（`2f31b12`）移除——单管理员口令改走 `gateway4j.admin.password`（env
> `GATEWAY4J_ADMIN_PASSWORD`，明文或 BCrypt），改值重启即生效，无改密 API。本节保留仍
> 成立的 secret 轮换语义与凭证清单。

- secret 轮换语义：framework4j v1.10.1（gateway4j 现依赖版本）accesstoken 仍为**单 key
  HS256，无 kid / 多 key 验签，无双 key 过渡配置**，轮换 = 替换 env + 重启 = 全量登出
  （v1.2.1 → v1.10.1 期间该语义未变，经 v1.10.1 源码逐条复核；refresh token 同 key 验签，
  换 key 连 refresh 一并失效），详见 `docs/operations/secret-rotation.md`。
- 凭证已全部外部化（本地栈不设 env 用默认值原样启动）：
  `GATEWAY4J_DB_PASSWORD` / `GATEWAY4J_JWT_SECRET` / `GATEWAY4J_JWT_HASH_SALT` /
  `GATEWAY4J_OPEN_API_SECRET` / `GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD` /
  `GATEWAY4J_SHADOW_TOKEN`（另有 DB/Redis 主机端口与 Prometheus 地址可选 env）。

### 18.7 批量发布 change_description 与 PATCH 状态保持（P2 遗留有效部分）

> **原多环境配套查询契约已删除**：`GET /v1/routes/environment-diff`（P2-5 环境间 diff）
> 与 `GET /v1/environments`（环境清单）端点已随多环境 diff 功能收口下线——无对应
> Controller。`gw_route.environment` 字段与同环境内 `route_name` 唯一约束仍在
> （`uk_route_environment_name`），创建/PATCH/列表/导入导出/复制仍携带 `environment`
>（缺省 `default`）；仅 diff/清单查询接口不存在。

#### POST /v1/routes/bulk-publish 可选 change_description（P2-4 流程档轻量）

批量发布请求体扩展为 `{ids: [...], change_description?: "..."}`，**UI 侧必填、API 侧
可选**（旧两参/无 description 调用兼容）。携带时随审计切面写入审计行 `args_json`
（审计 `action` 仍为 `BULK_PUBLISH_ROUTES`）。单条 publish 同口径见 §4.5。

#### T1 修复：PATCH 不再静默重置 status（既有缺陷）

见 §4.3 补注。回归口径：OFFLINE 路由 `PATCH {remark}` → `status` 仍 OFFLINE、
`sort_order`/`tags`/`config_version` 不动；PUBLISHED 路由 PATCH 仍被禁改保护拒绝（不变）。

---

## 19. S12 路由创建改造批契约（SCG 1:1 形态，V1.8.0 / 2026-11-23）

> 背景与用户裁决见 `docs/archive/ui-v2/实施契约.md` §10（用户指令：「路由创建要 100% Spring Cloud
> Gateway 对齐」→「**要 spring gateway 1:1 对应填写**」）。
>
> **最终形态**：路由创建 = **纯 Spring Cloud Gateway `RouteDefinition` 1:1** ——
> 一条路由 = 一条 SCG 路由定义（`uri` + `predicates[]` + `filters[]` + `order` + `metadata`）；
> 前端表单是「SCG 路由列表编辑器」，YAML 视图是**可直接粘回 SCG 配置文件**的
> `RouteDefinition` YAML。
>
> **实现状态**：S12-7a 引擎侧已落地（aa40cc7：`gw_route_filter` 表 + `gw_route.metadata`
> JSONB 列 + SCG filter 绑定挂载 + metadata 透传）；**S12-7b 管理面批量 API 已落地**
> （`POST /v1/routes/batch` 正式可用，`POST /v1/routes/ingress` 已删除）；**S12-7c 前端已落地**
> （bcad5ca：`/v2/routes/new` = `ScgRoutesForm.vue` 纯 SCG 路由列表编辑器，表单 ⇄ YAML 双视图，
> 提交消费 `POST /v1/routes/batch`——UI 消费端已整体切换，旧 K8s Ingress 形态的前端代码
> （`ingressModel.ts` / `IngressForm.vue` 及其 E2E `03-routes-ingress.spec.ts`）已随之删除，
> 无残留消费方）。引擎语义以本节为准。

### 19.1 批量建路由 POST /v1/routes/batch

一次性落成 N 条路由（**整个请求一个事务**，中途失败全量回滚，不留半成品路由）。
需 Bearer Token。

#### 19.1.0 端点更名与废弃（⚠️ 破坏性变更）

| 端点 | 状态 |
|---|---|
| `POST /v1/routes/batch` | ✅ **本批正式端点**（SCG `RouteDefinition` 1:1 形态） |
| `POST /v1/routes/ingress` | ⛔ **已删除（S12-7b）**（K8s Ingress 形态：`rules[]` / `paths[]` / `backend{service,port}` / `pathType`）。SCG 形态与 K8s 形态并存 = **双真相源** → 直接删除，不留兼容分支。该端点 2026-11-23 由 S12-3 落库、**仅本 UI 消费、无外部调用方**，删除无迁移成本；后端 `RouteIngressService` 与 `RouteController.IngressCreateRequest` 等 Ingress 嵌套 record 已一并移除，S12-3 的 ingress 测试已改造为 batch 测试（`RouteBatchServiceTest`） |

> K8s 形态的能力（host × path 的笛卡尔展开、pathType 三值映射）在 SCG 1:1 形态下
> **由用户自己在 `predicates[]` 里逐条写**（`Host=api.example.com` + `Path=/api/**`），
> 服务端不再替用户做展开决策 —— 1:1 的核心就是「所见即 SCG 配置」。

#### 19.1.1 请求体

顶层字段（未知字段**忽略**，不报错）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| routes | Array | 是 | 路由列表，**非空**；顺序即落库顺序 |

`routes[]` 单项（= 一条 SCG `RouteDefinition`）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| name | String | 是 | 路由名，须合 `^[a-zA-Z0-9_]{2,50}$`（与 §4.2 一致）；**不再自动追加序号后缀** —— 1:1 形态下路由名由用户自己给，服务端不合成 |
| uri | String | 是 | 上游地址：**完整 URL** `scheme://host[:port]`，须合 `^https?://\S+$`（与 §4.2 的 `upstream_url` 同一条正则）。与 SCG `RouteDefinition.uri` **同名同义** |
| predicates | Array&lt;String&gt; | 否 | SCG 原生**谓词**定义串列表（`Path=/api/**`、`Host=api.example.com`…）；语法与失败语义见 §19.2 |
| filters | Array&lt;String&gt; | 否 | SCG 原生**过滤器**定义串列表（`AddRequestHeader=X-Foo, bar`…）；语法与失败语义见 §19.2 |
| order | Integer | 否 | 排序号 → `gw_route.sort_order`；与 SCG `RouteDefinition.order` 同名同义 |
| metadata | Object | 否 | 自由元数据（任意键值对）→ `gw_route.metadata`（JSONB） |
| environment | String | 否 | 环境标识，须合 `^[a-z0-9_-]{1,20}$`；缺省 `default`（口径同 §4.2） |
| remark | String | 否 | 备注，最长 200 字符 |
| tags | String | 否 | 标签，最长 200 字符 |

请求示例：

```json
{
  "routes": [
    {
      "name": "api_gateway_1",
      "uri": "http://user-service:8080",
      "predicates": ["Path=/api/**", "Host=api.example.com"],
      "filters": ["AddRequestHeader=X-Foo, bar"],
      "order": 10,
      "metadata": { "team": "core" },
      "environment": "default",
      "remark": "",
      "tags": ""
    }
  ]
}
```

#### 19.1.2 响应体

`data.created[]` = 本次批量创建成功的路由清单（顺序同 `routes`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| created | Array | 创建结果列表 |
| created[].route_id | String | 新建路由 ID（雪花 ID → String 契约） |
| created[].route_name | String | 路由名（原样取自请求 `name`） |
| created[].uri | String | 上游地址（原样取自请求 `uri`） |
| created[].path | String | 落库的路径（= 抽取出的 `Path=` 谓词值；无 Path 谓词时为 null） |
| created[].predicates_count | Integer | 该路由落库的**谓词行数**（不含被抽取走的 `Path=`） |
| created[].filters_count | Integer | 该路由落库的**filter 行数** |

```json
{
  "code": 0,
  "message": "操作成功",
  "data": {
    "created": [
      {
        "route_id": "2124846057075699714",
        "route_name": "api_gateway_1",
        "uri": "http://user-service:8080",
        "path": "/api/**",
        "predicates_count": 1,
        "filters_count": 1
      }
    ]
  },
  "trace_id": "756c897a-8c50-4e16-b534-1ecf4b3ee37b",
  "timestamp": "1795437752449",
  "fail": false,
  "success": true
}
```

#### 19.1.3 落库映射（请求字段 → 表）

| 请求字段 | 落库位置 | 口径 |
|---|---|---|
| `name` | `gw_route.route_name` | 原样（**不合成、不加序号**） |
| `uri` | `gw_route.upstream_url` | 原样（**不合成、不补 scheme、不去尾斜杠**） |
| `predicates[]` 中的 **`Path=`** | `gw_route.path` | **抽取**：Path 谓词被抽出落 path 列（SCG 注册层由 path 生成唯一 Path 谓词），**不再**另落 `gw_route_predicate` 行 |
| `predicates[]` 其余条目 | `gw_route_predicate.definition` | 逐条落一行（`sort_order` 从 0 递增），定义串原样 |
| `filters[]` | `gw_route_filter.definition` | 逐条落一行（`sort_order` 从 0 递增），定义串原样 |
| `order` | `gw_route.sort_order` | 原样（缺省 0） |
| `metadata` | `gw_route.metadata`（JSONB） | 原样（缺省 `{}`） |
| `environment` / `remark` / `tags` | 同名列 | 原样（environment 缺省 `default`） |
| —— | `gw_route.route_type` | 一律 `BACKEND`（本端点只建普通路由，不建 DISPATCH 父路由） |
| —— | `gw_route.status` | 一律 **`DRAFT`** —— 需另行调用 `POST /v1/routes/{id}/publish` 才在网关生效（与 §4.2 一致） |

> **单一真相源**：请求体**不接受** `upstream_url`（未知字段忽略）—— 上游地址只由 `uri` 表达。
> 前端若再自带一份 `upstream_url`，两个真相源一旦分叉即静默不一致。

#### 19.1.4 Path 谓词唯一性限制（拒收口径）

`gw_route.path` 是**单列**，SCG 注册层由该列生成**唯一**的 Path 谓词 → 一条路由只允许
**一个** `Path=` 谓词：

| 情形 | 处理 |
|---|---|
| `predicates[]` 含**多个** `Path=` 条目 | ⛔ **拒收**（HTTP 200 + 失败信封，`10100`）—— 数据模型无法承载多个 Path 谓词 |
| 单个 `Path=` 内用逗号写多 pattern（`Path=/a,/b`） | ⛔ **拒收**（`10100`）—— 本端点不暴露多 pattern 形态（SCG 原生虽支持 GATHER_LIST，本数据模型是单值） |
| `predicates[]` **没有** `Path=` 条目 | ✅ 允许 —— `gw_route.path` 落 `null`（该路由不限路径，SCG 原生语义）。**注意**：这与 §4.2 单条创建「后置路由 path 必填」的约定不同（批量端点按 SCG 1:1 语义，不强加 path 必填） |
| `Path=` 值非法（如不以 `/` 开头、含空白） | ⛔ **拒收**（`10100`）—— path 列的既有校验口径 |

#### 19.1.5 错误码

| 错误码 | 触发条件 | 说明 |
|---|---|---|
| `10100`（`PARAM_ERROR`，明细子码 `REQUIRED_MISSING` / `FORMAT_INVALID` / `OUT_OF_RANGE`） | 字段级校验失败 | 如 `name` 不合正则、`routes` 为空、`uri` 为空或不合 `^https?://\S+$`（文案点明「须为 http:// 或 https:// 开头的完整上游地址」）、`Path=` 值非法、`environment` 非法白名单、**多个 `Path=` 谓词** |
| `10609` `ROUTE_NAME_CONFLICT` | **同环境内**路由名已存在 | 预检式拒收，message 给出冲突的路由名；**整单不落库** |
| `10605` `CONFIG_SYNC_FAILED` | 业务级校验失败（路由落库失败等） | message 带具体原因 |

> **码值唯一性**：`10402` 已被 `ROUTE_VERSION_CONFLICT` 占用且跨模块契约，故新码取
> `10609`（`ErrorCodeTest` 强制码值唯一）。
>
> **全量清单以 §2.5 生成块为准**（S20-B1 起由 `ErrorCodeTableTest` 从代码生成 +
> 防漂移钉）；本表只记本端点的触发口径，不重复码值全表。

#### 19.1.6 事务与副作用

- **整个请求一个事务**（`@Transactional`）：N 条路由 + 谓词行 + filter 行要么全成，要么全回滚。
- **配置变更事件整批只发 1 条**（`ConfigChangeEvent`，`AFTER_COMMIT` 广播）—— 逐条发会触发
  N 次网关全量重载。
- **审计**：`action = CREATE_ROUTES_BATCH`，`targetType = ROUTE`（framework4j `@Auditable`）。
- **幂等**：未接 `Idempotency-Key`（admin 模块现无先例）；重名预检（`10609`）承担去重兜底。

### 19.2 路由级 SCG 谓词 / filter 定义串

每条路由可挂若干条 **SCG 原生定义串**：谓词落 `gw_route_predicate`（见
`docs/architecture/database.md` §5.15），过滤器落 `gw_route_filter`（§5.16）。
引擎注册路由时用 **SCG 自己的 `RoutePredicateFactory` + `ConfigurationService`** 绑定，
并与该路由的 Path 谓词 **AND 组合**（`AsyncPredicate.and`，与 SCG
`RouteDefinitionRouteLocator` 的多谓词 AND 同款）→ **路由准入语义由构造保证 100% 对齐**，
gateway4j 不实现任何一条匹配规则。

#### 19.2.1 定义串语法

```
<名字>=<参数>[,<参数>...]
```

- 解析器 = SCG 自己的 `PredicateDefinition` / `FilterDefinition`（与 SCG YAML
  `predicates:` / `filters:` 同款解析器）；参数按逗号切分，再由各工厂的
  `ShortcutType`（`GATHER_LIST` / `DEFAULT`）归一化。
- 名字**大小写敏感**（须与 SCG `RoutePredicateFactory#name()` /
  `GatewayFilterFactory#name()` 完全一致）。
- 值的引号/转义：沿用 SCG 原生口径。

#### 19.2.2 支持谓词清单（10 种）

| 谓词名 | 参数形态 | 对应 SCG 工厂 | 语义（由 SCG 决定） |
|---|---|---|---|
| `Host` | `patterns`（1 个或多个，逗号分隔） | `HostRoutePredicateFactory` | Host 头 Ant 风格匹配；`**` 口径**能匹配裸域**（`**.example.com` 命中 `example.com`） |
| `Method` | `methods`（多值） | `MethodRoutePredicateFactory` | HTTP 方法**多值**且**大小写敏感**（`HttpMethod` 枚举） |
| `Cookie` | `name,regexp` | `CookieRoutePredicateFactory` | Cookie 名 + 正则；**全串 matches**（非子串 find） |
| `Header` | `header,regexp` | `HeaderRoutePredicateFactory` | 请求头名 + 正则；SCG 遍历**全部**同名头值 |
| `Query` | `param,regexp` | `QueryRoutePredicateFactory` | 查询参数名 + 正则 |
| `RemoteAddr` | `source`（CIDR） | `RemoteAddrRoutePredicateFactory` | `IpSubnetFilterRule` 口径的 IP/CIDR 前缀比较 |
| `XForwardedRemoteAddr` | `source`（CIDR） | `XForwardedRemoteAddrRoutePredicateFactory` | 同上，但取 `X-Forwarded-For` 链路的首个地址 |
| `After` | `datetime` | `AfterRoutePredicateFactory` | 请求时刻**晚于**该时刻命中（ISO-8601 带时区偏移，或 epoch 毫秒） |
| `Before` | `datetime` | `BeforeRoutePredicateFactory` | 请求时刻**早于**该时刻命中 |
| `Between` | `datetime1,datetime2` | `BetweenRoutePredicateFactory` | 请求时刻落在该区间命中 |

**不在支持清单**：

| 谓词 | 原因 |
|---|---|
| `Path` | 路由自身的 `gw_route.path` 列**已经是** Path 谓词（尾斜杠口径由 S12-2 统一）；重复声明会歧义 → 批量端点把 `Path=` **抽取**到 path 列（§19.1.3） |
| `ReadBody` / `Weight` / `CloudFoundry` | 需要额外装配（请求体缓存 / 权重组 / CF 环境），不在本批范围 |
| `GROOVY` / `BETWEEN` / `WEIGHT`（gateway4j 条件类型） | **SCG 无等价物**（BODY 机制异构：SCG 仅 Java API，gw4j 走 JsonPath）→ 保留为 gateway4j **扩展谓词**（`gw_route_condition`），UI 标注「扩展（非 SCG 标准）」 |

> `Between`（SCG 路由级谓词，两端**闭**区间）与 `gw_route_condition.BETWEEN`（扩展条件，
> 左闭右**开** `[start,end)`）语义不同 —— 两者并存但**不是同一个东西**，勿混用。

#### 19.2.3 filter 定义串

- **语法同谓词**：`Name=args,...`，如 `AddRequestHeader=X-Foo, bar`。
- SCG 标准 `GatewayFilterFactory` 集合（4.3.1）含 `AddRequestHeader` /
  `AddResponseHeader` / `RemoveRequestHeader` / `RemoveResponseHeader` / `SetStatus` /
  `RewritePath` / `SetPath` / `PrefixPath` / `RedirectTo` / `ModifyRequestBody` /
  `ModifyResponseBody` / `RequestRateLimiter` / `CircuitBreaker` / `Retry` /
  `RequestSize` / `PreserveHost` 等。
- **本批固定的只是线格式与存储口径**：定义串**原样**落 `gw_route_filter.definition`
  （逐条一行）。**引擎侧逐条绑定执行已由 S12-7a 落地**（aa40cc7：复刻 SCG
  `RouteDefinitionRouteLocator`，定义串 → `GatewayFilterFactory.apply` →
  `OrderedGatewayFilter` 挂 `Route.gatewayFilters`；未知名跳过 / 已知名坏参恒不放行，
  见 §19.2.4；gateway4j 另有自己的插件链，SCG filter 与 gateway4j 插件的对应关系
  不在本节范围）。

#### 19.2.4 失败语义（fail-closed 口径，两类分流）

配置写错**绝不放宽准入条件**。两类失败处理不同：

| 失败类型 | 例子 | 处理 | 理由 |
|---|---|---|---|
| **格式非法 / 未知名字** | `Foo=bar`、`=bar`、名字拼错、语法不可解析 | **跳过该条 + WARN**（同路由其余谓词/filter 照常生效） | 多半是版本/拼写问题；一条脏数据不废掉整条路由的其余条目 |
| **已知名字但缺必填参数 / 参数值非法** | `Cookie=session`（缺 regexp）、`Host`（无 `=`）、`Method=`（空值）、`After=not-a-date` | **该条恒不匹配 + WARN** → AND 链短路 → **整条路由永不被匹配** | 与 SCG「shortcut 绑定失败 → 整条路由加载失败 → 不注册 → 永不匹配」**效果等价**；保留 gateway4j 的网关级 fail-safe（不炸网关、不影响其它路由） |

**SpEL 显式拒绝**：定义串来自数据库，参数值以 `#{` 开头（SpEL 表达式）→ 判为
**该条恒不匹配 + WARN**（fail-closed），**绝不在服务端求值 SpEL**。

**表未建出时**：降级为「无谓词 / 无 filter」并 WARN（fail-safe，不炸网关）。

> **与 §4.2 `conditions` 的关系**：`gw_route_condition` 是 **DISPATCH 分发层的扩展编排**
> （OR 语义、首个命中即止、gateway4j 自研算子）；`gw_route_predicate` 是
> **路由准入层的 SCG 原生谓词**（AND 语义、SCG 工厂判定）。两者**互不替代**：
> 前者决定「分发到哪个子路由」，后者决定「这条路由本身接不接这个请求」。

### 19.3 pathType 与 SCG PathPattern 语法对照（参考）

K8s `pathType` → SCG `Path=` 谓词值的对照（**1:1 形态下由用户自己写 Path 谓词**，
本表给出「K8s 语义 → SCG PathPattern 语法」的换算参考）：

| K8s pathType | K8s 语义 | 对应 SCG PathPattern | 命中口径 |
|---|---|---|---|
| `Prefix` | 前缀匹配（`/api` 命中 `/api` 与 `/api/...`） | `Path=/api/**` | 零段匹配：`/api`、`/api/`、`/api/a/b` 全中 |
| `Exact` | 精确匹配 | `Path=/exact` | 仅 `/exact`（尾斜杠按 SCG `matchTrailingSlash=true` 与 `/exact/` 等价） |
| `ImplementationSpecific` | 由实现方自定义 | `Path=/api/{id:[0-9]+}` | PathPattern 变量段 + 正则约束；`/api/123` 中、`/api/abc` 不中 |

**PathPattern 语法速查**（SCG `PathPatternParser`，S12-2 起三处共用同一份实现）：

| 语法 | 含义 | 例 |
|---|---|---|
| `{name}` | 变量段（匹配任意单段） | `/seg/{id}` 命中 `/seg/123` 与 `/seg/abc` |
| `{name:regex}` | 变量段 + 正则约束 | `/segn/{id:[0-9]+}` 只命中数字段 |
| `**` | 跨段通配（任意深度，含零段） | `/api/**` |
| `*` | 单段通配 | `/api/*` |

> **S12-2 修复的历史坑**：修复前 gateway4j 分发层按**字面全等**比对路径，`/seg/{id}`
> 这类变量段路由在分发层匹配不到 → **静默 404**（SCG 注册层却能匹配）。现已统一为
> PathPattern 语义，并显式化仲裁顺序（精确优先 → DISPATCH 优先 → 注册顺序）。

---

## 20. S13 操作体验批契约（V1.9.0 / 2026-11-29）

> 背景与用户裁决见 `docs/archive/ui-v2/实施契约.md` §11（用户指令：「以直观、方便、可视化、
> 免文档为目标」，2026-11-26 裁决缺陷 1–4 + 建议 1–10 **全部开批**）。
>
> **本批口径**：①界面展示 = 网关真实生效（配置可见、顺序真实、诊断如实）；②诊断/模拟
> **复用引擎的 SCG 工厂**（`ScgRoutePredicateSupport` / `ScgRouteFilterSupport` 的
> 无副作用 `check`），禁止自研近似；③遮蔽只提示不改仲裁行为，诊断与模拟只读；
> ④失败要显式（降级带 `degraded` 标记，不假装空数据是事实）。
>
> **实现状态**：后端五票 B1–B5 已全部落地（B1 `a4eebde` 读写模型 / B2 `5dc1a50`
> 生命周期连带 / B3 `0d30bcc` 诊断能力 / B4 `9ff1dec` 模拟器重写 / B5 `cdb09fd`
> 小修包）；§4.1/§4.3/§4.4/§14 已随相应票补注记。**本批无 schema 变更**
> （迁移已压扁为 V1.0.0/V1.1.0，`docs/architecture/database.md`
> 不动）。字段名/错误码以代码为准，锚点类在各方小节给出。

### 20.1 SCG 能力清单 GET /v1/routes/scg-capabilities

回答「引擎支持哪些谓词与过滤器」。`supported=true` 名单取自引擎支持类
（`ScgRoutePredicateSupport#supportedPredicateNames` / `ScgRouteFilterSupport#supportedFilterNames`），
并上「SCG 自带但本仓不收」的工厂（`supported=false` + `reason` + `alternative?`
指向本仓等价插件）。需 Bearer Token。

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| degraded | Boolean | 键恒在。本 JVM 无 spring-cloud-gateway classpath（`ScgDiagnoseConfiguration` 的 `@ConditionalOnClass` 守卫整体跳过）→ `true` + `reason`，`predicates`/`filters` 为空数组（**不假装空数据是事实**）；正常部署恒 `false`（见 §20.3） |
| reason | String | 仅 `degraded=true` 时出现 |
| predicates | Array | 谓词能力条目，按 `name` 升序 |
| filters | Array | 过滤器能力条目，同形，按 `name` 升序 |

条目结构（`supported` 二态决定携带哪些可选键）：

| 字段 | 类型 | 说明 |
|---|---|---|
| name | String | 谓词/过滤器名（= SCG 工厂 `name()`，大小写敏感） |
| supported | Boolean | `true` = 引擎支持；`false` = SCG 自带但本仓不收 |
| note | String | 仅 `supported=true` 且有条目说明时：目前仅 `Path` 一条——「落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern」（`Path=` 由写路径抽取落 `gw_route.path`，引擎不持 Path 工厂但管理面支持；**只进谓词名单**，filters 名单不补） |
| reason | String | 仅 `supported=false`：不收的原因（如「需要 CircuitBreakerFactory bean，定义串装配不出来」） |
| alternative | String | 仅 `supported=false` 且有本仓等价物：等价插件（见下表）；无等价物则无此键 |

**supported=false 名单**（`ScgDiagnoseService` 常量，引擎名单变化时以引擎为准）：

| 名单 | 条目 | alternative |
|---|---|---|
| 谓词 | `ReadBody` / `Weight` / `CloudFoundryRouteService` | 无（三条均无等价 alternative） |
| 过滤器 | `CircuitBreaker` | 熔断插件（circuit-breaker）/ Sentinel 插件（sentinel） |
| 过滤器 | `RequestRateLimiter` | 限流插件（rate-limiter） |
| 过滤器 | `LocalResponseCache` | 缓存插件（cache，响应缓存） |
| 过滤器 | `ModifyRequestBody` / `ModifyResponseBody` | 请求改写（request）/ 参数映射（param-mapping）/ 请求加密（cryptor-request）；响应改写（modify-response） |
| 过滤器 | `TokenRelay` | OAuth2 插件（oauth2） |
| 过滤器 | `JsonToGrpc` / `RequestHeaderToRequestUri` | 无 |
| 过滤器 | `RemoveJsonAttributesResponseBody` | 响应改写插件（modify-response） |

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "degraded": false,
    "predicates": [
      { "name": "After", "supported": true },
      { "name": "Host", "supported": true },
      { "name": "Path", "supported": true,
        "note": "落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern" },
      { "name": "ReadBody", "supported": false,
        "reason": "需要读请求体缓存装配，定义串表达不了" }
    ],
    "filters": [
      { "name": "AddRequestHeader", "supported": true },
      { "name": "AddRequestHeadersIfNotPresent", "supported": true },
      { "name": "CircuitBreaker", "supported": false,
        "reason": "需要 CircuitBreakerFactory bean，定义串装配不出来",
        "alternative": "熔断插件（circuit-breaker）/ Sentinel插件（sentinel）" },
      { "name": "RedirectTo", "supported": true },
      { "name": "StripPrefix", "supported": true }
    ]
  },
  "error": null,
  "trace_id": "5f2c1a9e-8b34-4d21-9f60-2a7c33d1e8b4",
  "timestamp": 1764374400000
}
```

> **名单规模：谓词 `supported=true` = 引擎 10 工厂（After/Before/Between/Cookie/Header/
> Host/Method/Query/RemoteAddr/XForwardedRemoteAddr）+ `Path` 补入共 11 条；
> 过滤器 `supported=true` = 引擎 30 工厂（`ScgRouteFilterSupport#defaultFactories`：
> AddRequestHeader、AddRequestHeadersIfNotPresent、AddRequestParameter、AddResponseHeader、
> MapRequestHeader、RemoveRequestHeader、RemoveResponseHeader、RemoveRequestParameter、
> SetRequestHeader、SetResponseHeader、SetRequestHostHeader、SetRequestUri、SetPath、
> RewritePath、RewriteResponseHeader、RewriteRequestParameter、RewriteLocationResponseHeader、
> PrefixPath、StripPrefix、PreserveHostHeader、RedirectTo、SetStatus、DedupeResponseHeader、
> RequestHeaderSize、RequestSize、SecureHeaders、SaveSession、FallbackHeaders、
> CacheRequestBody、Retry）。

### 20.2 SCG 定义串批量校验 POST /v1/routes/scg-validate

回答「这条定义串合法吗」——逐条无副作用判定（与引擎 `build*` 共用同一段判定
`diagnose()`，不打 WARN、不构建/不注册），顺序与入参一致。需 Bearer Token。

**请求体**（两键均可省，缺省按空集）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| predicates | Array&lt;String&gt; | 否 | 谓词定义串列表，**≤100 条** |
| filters | Array&lt;String&gt; | 否 | 过滤器定义串列表，**≤100 条**（与谓词各自计） |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| degraded | Boolean | 同 §20.1（降级时 `results` 为空数组） |
| reason | String | 仅 `degraded=true` 时出现 |
| results | Array | `predicates` 逐条（入参顺序）后接 `filters` 逐条（入参顺序） |

`results[]` 单项（**键恒在**，无值时为 `null`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| kind | String | `predicate` / `filter` |
| definition | String | 原样回显入参定义串 |
| name | String | 解析出的名字（解析不出时为空白/残串） |
| status | String | `OK`（可绑定）/ `UNKNOWN`（名字不在支持名单）/ `INVALID`（名字支持但参数坏）/ `UNSUPPORTED`（名字命中 §20.1 不收名单） |
| message | String | `INVALID`/`UNSUPPORTED` 时中文一句话原因，其余 `null` |
| suggestion | String | 仅 `UNKNOWN`：编辑距离 ≤2 的最近支持名（没有像的则 `null`）；`UNSUPPORTED` 恒 `null` |
| alternative | String | 仅 `UNSUPPORTED`：本仓等价插件（可能 `null` = 无等价物） |

**`Path=` 特例（走写路径同口径）**：`Path=` 开头的谓词在调引擎 `check` **之前**拦截，
复用 `ScgRouteDefinitionSupport#pathPatternProblem`（与 batch/PATCH 同一份规则）——
合法单 pattern → `OK`；空值/含空白/不以 `/` 开头/超 500 → `INVALID`；
`Path=/a,/b` 多 pattern → `INVALID`（单值列不支持，请拆路由）。

**错误码**：

| 错误码 | 触发条件 |
|---|---|
| `10100`（`PARAM_ERROR`） | `predicates` 或 `filters` 任一 **>100 条**（「一次最多校验 100 条（谓词与过滤器各自 ≤100 条）」） |

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "degraded": false,
    "results": [
      { "kind": "predicate", "definition": "Path=/api/**", "name": "Path",
        "status": "OK", "message": null, "suggestion": null, "alternative": null },
      { "kind": "predicate", "definition": "Query=foo", "name": "Query",
        "status": "INVALID",
        "message": "谓词缺少必填参数「regexp」（对齐 SCG Config 的 @NotEmpty/@NotNull 约束）",
        "suggestion": null, "alternative": null },
      { "kind": "predicate", "definition": "Hst=api.example.com", "name": "Hst",
        "status": "UNKNOWN", "message": "未知的谓词名「Hst」（不在引擎支持名单）",
        "suggestion": "Host", "alternative": null },
      { "kind": "filter", "definition": "CircuitBreaker=myCb", "name": "CircuitBreaker",
        "status": "UNSUPPORTED",
        "message": "需要 CircuitBreakerFactory bean，定义串装配不出来",
        "suggestion": null,
        "alternative": "熔断插件（circuit-breaker）/ Sentinel插件（sentinel）" }
    ]
  },
  "error": null,
  "trace_id": "3d9b6c04-77e2-4a55-8c11-90ef4ab52d07",
  "timestamp": 1764374400000
}
```

> **说明（S13-B5 引擎侧两处判定修复，check 与 build* 同时生效）**：
> ① **`Query=` 谓词恒不匹配缺陷已修**——SCG 4.3.1
> `QueryRoutePredicateFactory.shortcutFieldOrder()=[param,regexp,predicate]`，第三位
> `predicate` 在定义串里表达不了、SCG 自己留 null，支持类旧的
> `findIncompleteArgument` 启发式（要求 shortcutFieldOrder 每位非空）比 SCG 严 →
> 一切 `Query=` 判 INVALID（网关侧恒不匹配）。修后只对 Config 字段带
> `@NotEmpty/@NotNull/@NotBlank` 的报缺参；带 `@AssertTrue` 跨字段校验的工厂（如
> `Query.isValid`）交 jakarta 校验（`ScgRoutePredicateSupport#findIncompleteArgument`）。
> ② **内置绑定器补齐 SCG `GatewayAutoConfiguration` 声明的两个 `KeyValueConverter`**
> （`support.KeyValueConverter` 与 `support.config.KeyValueConverter`，见
> `ScgRoutePredicateSupport#buildConversionService`）——此前内置绑定器绑不出
> `AddRequestHeadersIfNotPresent=X-Foo:bar` 的 key-values（假 INVALID），现与网关侧
> （ConfigurationService 带 auto-config 转换器）口径一致。

### 20.3 管理端 JVM 复用引擎 SCG 工厂的部署注意

§20.1/§20.2 的判定跑在**管理端 JVM**（admin-boot，Servlet 栈）。自 **S13-B3** 起：

- **admin-boot fat jar 带 `spring-cloud-gateway-server` 裸 jar**（`gateway4j-admin-boot/pom.xml`
  直接依赖，传递带入 `reactor-extra`）——仅为在管理端复用引擎的 SCG 工厂做诊断/模拟；
  **管理端永远不做数据面**。
- **数据面装配由属性门 `gateway4j.engine.data-plane.enabled` 控制**
  （`gateway4j-engine` 的 `GatewayFilterBeansConfiguration`，`@ConditionalOnProperty`
  **缺省 true**——gateway-boot 零变化；**admin 必须显式为 `false`**）。没有这扇门，
  admin-boot 补裸 jar 后引擎自己的 `@ConditionalOnClass(GlobalFilter)` 守卫会翻真，
  开始装配数据面桥接过滤器（缺 `ConfigService` → 上下文起不来，S13-B3 首轮重建实测）。
- **admin `application.yml` 把 SCG 12 个 autoconfig 关死**：
  `spring.cloud.gateway.server.webflux.enabled=false`（挡 GatewayAutoConfiguration /
  GatewayClassPathWarningAutoConfiguration / GatewayMetricsAutoConfiguration /
  GatewayDiscoveryClientAutoConfiguration 四个）+ `…webflux.redis.enabled=false` /
  `…webflux.stream.enabled=false` / `…webflux.function.enabled=false`（双保险）+
  `…webflux.globalcors.add-to-simple-url-handler-mapping=false` +
  `…webflux.filter.local-response-cache.enabled=false`，并在
  `spring.autoconfigure.exclude` 排除 **`GatewayNoLoadBalancerClientAutoConfiguration`**
  （SCG 全部 autoconfig 里唯一「类级条件可能为真且无属性开关」的一个）。
- **守卫测试** `ScgDiagnoseSmokeTest`（admin-boot）：诊断 bean 在、数据面 bean 不在
  （属性门关闸）、`scg-capabilities` 数据段 `degraded=false`。
- 将来若把裸 jar 从 admin-boot 摘掉，诊断接口按 `degraded=true` 降级（§20.1），
  启动不失败（`spring.autoconfigure.exclude` 对不在候选列表的类不报错）。

### 20.4 遮蔽检查 POST /v1/routes/scg-shadow-check

回答「我这条路由发布后，会不会被排在前面的路由先接住」。**只读诊断，不改仲裁行为**；
与列表树/详情的 `shadow_warnings`（§20.5）共用同一判定逻辑
（`ShadowCheckService`，逻辑单源）。需 Bearer Token。

**请求体**（全部可选；`route_id` 与草稿字段可同时给——以库存路由为底、草稿字段覆盖对应值）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_id | String | 否 | 已存路由 ID——以该路由为待查主体；不存在 → `10601` |
| path | String | 否 | 草稿路径（覆盖库存值；最终为 null/blank → 空告警，无路径锚点不判） |
| route_type | String | 否 | 草稿类型，缺省 `BACKEND` |
| order | Integer | 否 | 草稿排序号（= sort_order），缺省 1（无库存行时）；库存行取其 sort_order |
| environment | String | 否 | 环境标识，缺省 `default`（仅同环境路由参与比较） |
| parent_route_id | String | 否 | 未保存草稿打算挂的分发路由 ID——**该分发路由及其祖先链不参与遮蔽判定**（子路由经父接住是设计，不是遮蔽）；不带时取库存路由的 parent_route_id |

**响应 data**：

| 字段 | 类型 | 说明 |
|---|---|---|
| warnings | Array | 告警列表，按对方**引擎顺序**排列；无告警为空数组 |

`warnings[]` 单项：

| 字段 | 类型 | 说明 |
|---|---|---|
| route_id | String | 对方路由 ID（雪花 → String 契约） |
| route_name | String | 对方路由名 |
| path | String | 对方 path |
| route_type | String | 对方类型 DISPATCH/BACKEND |
| level | String | `certain`（必然遮蔽）/ `possible`（可能遮蔽，需人工确认） |
| message | String | 中文一句话（含对方路由名/id/path 与落选细节） |

**判定口径**（对方 = 已参与比较的路由，我 = 待查路由）：

- **排序同引擎**（`DynamicRouteLocator` 逐字一致）：DISPATCH 恒在前
  （引擎 order = `-1_000_000 + sort_order`）、BACKEND 按 sort_order；并列按 id 升序，
  引擎取**第一个**全部谓词命中的路由 →「排在我前面」= 对方引擎 order 更小，或
  order 相同且 id 更小（草稿无 id 时同 order 的库存路由视为在前——新路由拿到的雪花 id
  恒大于存量 id）。排在我后面的不产生告警。
- **certain**：对方排前 ∧ 对方 path 与我相同或为我的**超集**（前缀 + `/**` / `/{*x}` 尾）
  ∧ 对方**无额外 SCG 谓词** → 任何命中我的请求都必然先命中对方。
- **possible**：对方排前且路径**部分重叠**（段级结构判定，保守取向：拿不准的语法按兼容算）；
  或路径全覆盖但对方还有额外谓词（是否命中取决于请求）；或对方 path 为 null
  （不按路径限制，按谓词匹配）。
- **参与比较的路由**：仅同环境 `PUBLISHED` 路由（DISPATCH 与 BACKEND 都算）；
  DRAFT/OFFLINE 不遮蔽别人但可作待查对象；待查路由的**祖先链**
  （`parent_route_id` 传递闭包，≤5 层 = `GatewayConstants.MAX_DISPATCH_DEPTH`，带环保护）
  不参与；**祖先分发路由不算遮蔽**。
- **预算保护**：参与集合 **>500 条**（`MAX_PARTICIPANTS`）→ 跳过判定返回空告警
  + 一行 INFO 日志（防路由树规模失控时的 O(n²) 结构比对）；列表树按环境分别预算。

**错误码**：

| 错误码 | 触发条件 |
|---|---|
| `10601`（`ROUTE_NOT_FOUND`） | `route_id` 指向的路由不存在 |

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "warnings": [
      {
        "route_id": "2124846057075699714",
        "route_name": "api_gateway_1",
        "path": "/api/**",
        "route_type": "BACKEND",
        "level": "certain",
        "message": "已发布路由「api_gateway_1」(id=2124846057075699714, path=/api/**)排在本路由之前且路径完全覆盖本路由（对方无额外谓词）：命中本路由（path=/api/user/vip/**）的请求都会先被它接走（先转发到其上游 http://user-service:8080）"
      }
    ]
  },
  "error": null,
  "trace_id": "b81d3f2a-4c97-4e08-a5d3-6f1b90c47e22",
  "timestamp": 1764374400000
}
```

### 20.5 路由树与详情的 SCG 读模型（GET /v1/routes、GET /v1/routes/{id}）

字段定义见 §4.1（`predicates`/`filters` 行，S13-B1 注记）。本节补 S13-B3 增量与本批装载口径：

| 字段 | 出现位置 | 类型 | 说明 |
|---|---|---|---|
| predicates | 树节点 + 详情/PATCH 响应 | Array&lt;String&gt; | SCG 原生谓词定义串（`Path=` 已抽取至 `path` 不重复出现），组内 `sort_order→id` 有序（决定论 = SCG 数组声明顺序语义）；无则**空数组**（键恒在） |
| filters | 同上 | Array&lt;String&gt; | SCG 原生过滤器定义串，同上 |
| shadow_warnings | 树节点 + 详情 | Array | **S13-B3 新增**，键恒存在；仅**已发布 BACKEND** 路由非空，其余恒空数组。条目结构同 §20.4 `warnings[]`（level/message 等） |

- **批量装载禁 N+1**（`RouteScgService#loadDefinitionsByRoute`）：整页/整树的路由
  **恰好两条 IN 查询**（谓词一条、过滤器一条），内存按 route_id 分组——
  `RouteServiceTest` 钉死「路由数 1→5，mapper 调用次数不变」。
- **shadow_warnings 装载**（`ShadowCheckService#attachToTree` / `#warningsForRoute`）：
  全部节点共享一次路由查询 + 一次批量定义装载；祖先链来自树形嵌套（零额外 SQL）；
  每环境参与者超 500 → 该环境节点空数组 + 一行 INFO。详情（`GET /v1/routes/{id}`）
  仅已发布 BACKEND 计算告警，其余空数组。
- **带出范围**：`predicates`/`filters` 仅路由详情 `GET /v1/routes/{id}` 与 PATCH 响应
  填充（Route 实体瞬态字段 `@TableField(exist = false)`，其它返回 Route 的端点不填充、
  保持 null）；列表树节点两者恒为数组。`shadow_warnings` 树与详情都恒为数组。

### 20.6 PATCH /v1/routes/{id} 的 SCG 改写补充口径

字段定义见 §4.3（S13-B1 注记的 `predicates`/`filters`/`metadata`/`sort_order` 四行）。
本节补 S13-B2 收尾的三条口径与错误码：

1. **DISPATCH 去 `Path=` 护栏**：携带 `predicates` 且抽取结果**无 `Path=`**（或 `Path=`
   被剥空）而目标是 DISPATCH 路由 → `10100` 拒收（「分发路由没有路径时永远无法命中」）；
   BACKEND 允许无 `Path=`（SCG 原生语义：只靠 Host 等谓词匹配）。
2. **path 列定向置空**：携带 `predicates` 且无 `Path=` 时，既有 `gw_route.path` 走
   `LambdaUpdateWrapper.set(path, null)` 定向 UPDATE 真正写 NULL
   （`RouteService#clearPath`）——MyBatis-Plus 默认更新策略 NOT_NULL 会跳过 null 列，
   普通 `updateById` 会留旧值（S13-B1 V 实播真库抓到的缺陷，Testcontainers 冒烟钉住）。
3. **`sortOrder` 下限 0**：PATCH 的 `@Min` 由 1 放宽为 0，与 §19.1 batch（缺省 0）对齐；
   单条创建 `POST /v1/routes` 的 `@Min(1)` 维持不变（本批不动）。

**错误码**（从代码抛点取）：

| 错误码 | 触发条件 |
|---|---|
| `10100`（`PARAM_ERROR`） | 定义串超长（>500）、多个 `Path=`、`Path=/a,/b` 多 pattern、`Path=` 值非法（空/含空白/不以 `/` 开头）；同时携带 `path` 与 `Path=` 抽取结果不一致（「路径请只通过 Path= 谓词表达…」）；DISPATCH 去 `Path=` 护栏；`metadata` 非 JSON object |
| `10402`（`ROUTE_VERSION_CONFLICT`） | 携带 `expected_version` 且 ≠ 当前 `config_version`（P1-5 乐观锁，既有） |
| `10601`（`ROUTE_NOT_FOUND`） | 路由不存在 |
| `10616`（`PUBLISHED_ROUTE_IMMUTABLE`） | 已发布路由拒改（「已发布路由不可直接修改，请先下线」——携带 `predicates`/`filters`/`metadata` 的 PATCH 打在 PUBLISHED 上仍在任何写入前整单拒收）。S20-B1 错误码卫生：不再借 `10605` |

```json
{
  "predicates": ["Host=api.example.com", "Method=GET,POST"],
  "filters": ["StripPrefix=0"],
  "metadata": { "team": "core" },
  "sort_order": 0,
  "remark": "S13 后可整段改写 SCG 定义"
}
```

> 响应为路由对象（裸对象，无信封），**S13-B1 起带填充后的 `predicates`/`filters`**
>（含已抽取走的 `Path=` 不在其中——它落在 `path` 字段），口径见 §20.5。

### 20.7 生命周期连带、导入与回滚（S13-B2）

端点本身不变（§4.4.1 duplicate / §4.4 DELETE / §14 导入导出 / §14.4 快照回滚），本节收拢
SCG 谓词/过滤器/metadata 的连带口径（`RouteScgService` 统一收口，均与主操作同一事务）：

- **复制 `POST /v1/routes/{id}/duplicate`**：除基础字段、分发条件、插件绑定、tags、
  environment 外，连带复制 **metadata**（null 落缺省 `"{}"`）与 **SCG 谓词/过滤器定义串**
  ——相对顺序保持，副本行 sort_order 从 0 重建；已逻辑删除的行不进副本
  （`@TableLogic` 在 SQL 层剔除）。
- **删除 `DELETE /v1/routes/{id}`**：逻辑删除该路由的条件行、插件绑定行（既有）之外，
  连带**逻辑删除** SCG 谓词行（`gw_route_predicate`）与过滤器行（`gw_route_filter`）
  ——不再留孤儿行。`POST /v1/routes/bulk-delete` 复用同一条删除逻辑，级联自然覆盖
  （画布行级联已随 `gw_route_canvas` 表删除而移除）。
- **导出 `GET /v1/routes/export` / 导入 `POST /v1/routes/import` / 预检**：路由包节点
  增加 `predicates`、`filters`、`metadata`（缺省兼容旧包）——字段表与示例见 §14
  （已随 S13-B2 补注记）；导出整包批量装载（恰好两条 IN 查询，含嵌套子路由）；
  导入写库前逐节点结构解析（坏定义 / `path` 与 `Path=` 不一致 → `10100` **整单拒收**），
  预检新增 `invalid_definitions` 逐条报全。
- **快照 `POST /v1/routes/import/snapshot` / 回滚 `POST /v1/routes/import/rollback`**：
  快照节点（`SnapshotRoute`，存 `gw_import_snapshot.snapshot_data` JSONB，schema 自
  V1.3.0 未变）同增 `predicates`/`filters`/`metadata` 三字段；旧快照（无三字段，
  反序列化为 null）回滚**不写任何 SCG 行**、metadata 归一缺省 `"{}"`——旧行为完全不变。

#### ⚠️ 回滚端点是全表硬删重建（绝不能对开发/生产库实跑）

`POST /v1/routes/import/rollback` 在一个事务里对**五个域物理 `DELETE` 全表**后按快照重建：

```
gw_route / gw_route_condition / gw_route_plugin_binding（路由段位置；
  共享段位置仅当快照带 shared_chain 时一并硬删并按快照重建——S24-B3 分段回滚）/
gw_route_predicate / gw_route_filter   （routeScgService.deleteAllHard() 一并硬删两表）
```

- 物理删除（非逻辑删）——回滚语义即「恢复到快照时点」；谓词/过滤器两表随之全表硬删，
  是因为路由重建为**新雪花 id**，旧 id 行若只逻辑删会以 `is_deleted=0` 活行永久留库成孤儿。
- S13-B2 顺带修复：全表 `DELETE` 自 framework4j v1.10.1 起被 MyBatis-Plus
  `BlockAttackInnerInterceptor` 拦截（真库上该端点一直是坏的）——六个 `deleteAllHard`
  改写为 `DELETE … WHERE id IS NOT NULL`（恒真条件绕开拦截，Testcontainers 真库冒烟钉住）。
- **后果须知**：快照只含路由域（路由/条件/绑定/SCG 定义/metadata），**不含插件、全局插件、
  配置**；回滚把当前全部路由数据（含快照时点之后新建的一切路由）物理清空后重建，
  **绝不能对开发/生产库实跑**——请仅在隔离环境演练，生产容灾走数据库备份。
- 响应 `{snapshot_id, route_count}` / `{restored:N}`；限流 30/min（ip）。错误码：
  `10615`（`SNAPSHOT_NOT_FOUND` 快照不存在——S20-B1 起独立码值，原借 `10601`）、
  `10620`（`SNAPSHOT_CORRUPTED` 快照数据损坏——S20-B4 起独立码值，原借 `10605`）。

### 20.8 路由模拟重写 POST /v1/monitor/route-simulate（S13-B4）

回答「这个请求会被谁接住」+ **逐谓词真值表** + **转发预览**。匹配/求值语义与数据面
`DynamicRouteLocator` 同源（引擎 SCG 工厂 + 模拟 exchange，禁自研近似；引擎新增
`route/simulate/{SimulatedServerHttpRequest,Response,WebExchange}`，不依赖 spring-test）。
需 Bearer Token。§18.1 的 Trace-lite 形态（原 `matched`/`route`/`evaluated`/
`dispatch`/`plugins`/`request` 六键）**全部保留**，本节只写新增与语义变更。

**响应形态注意：本端点返回裸 Map，无 `{code,...}` 信封**（与 `GET /v1/routes`、
`GET /v1/routes/{id}`、`PATCH /v1/routes/{id}`、publish/offline/duplicate/delete 等
路由域端点同类——成功即业务 JSON 本体，失败才走统一失败信封）。

**请求体**（全部可选）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| path | String | 否 | 模拟请求路径；只补前导 `/`、不剥尾斜杠（SCG `matchTrailingSlash=true` 口径） |
| method | String | 否 | 缺省/空白按 `GET`（统一大写化） |
| headers | Map&lt;String,String&gt; | 否 | SCG Host/Header 谓词 + DISPATCH HEADER/HOST 条件求值输入 |
| query | Map&lt;String,String&gt; | 否 | SCG Query 谓词 + DISPATCH QUERY 条件求值输入 |
| remote_address | String | 否 | **S13-B4 新增**：驱动 SCG `RemoteAddr` 谓词与 DISPATCH `REMOTE_ADDR` 条件求值 |
| candidate | Object | 否 | **S13-B4 新增**：未保存草稿候选，见下表 |

`candidate{}`（候选草稿；按顶层路由参与排序，可赢可输）：

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| route_id | String | 否 | 指向已发布路由时**继承其 upstream_url**（候选未给上游时） |
| route_name | String | 否 | 缺省「候选草稿」 |
| route_type | String | 否 | 缺省 `BACKEND` |
| path | String | 否 | 草稿路径（null = 不限路径，靠谓词） |
| predicates | Array&lt;String&gt; | 否 | 草稿谓词定义串（含 `Path=`，无需抽取） |
| filters | Array&lt;String&gt; | 否 | 草稿过滤器定义串 |
| order | Integer | 否 | 缺省 0；候选按引擎 order 插入同一比较序列，**无 id 时并列排在库存路由之后** |
| parent_route_id | String | 否 | **只回显**（定位用，不参与本版求值；非法值不阻断） |
| upstream_url | String | 否 | 候选上游 |

**响应**（裸 Map）：

| 字段 | 类型 | 说明 |
|---|---|---|
| matched | Boolean | 是否有路由接住请求（既有） |
| route | Object\|null | 赢家摘要 `{id, route_name, route_type, path, upstream_url}`；**候选赢时追加 `candidate:true` 与 `parent_route_id`**（候选回显） |
| evaluated | Array | 按引擎顺序逐路由 trace（既有），**每项新增五键**：`registered` / `note`（未注册时） / `candidate`（仅候选） / `predicates` / `filters`；原 `route_id`/`route_name`/`route_type`/`matched`/`path_matched`/`reason` 不变 |
| dispatch | Object | 仅命中 DISPATCH（既有，结构不变）；**候选 DISPATCH 返回空段** `{conditions:[], weight_candidates:[], resolved_target:null}`（分发子路由不在本票范围） |
| plugins | Array | 插件链装配预览（**S23-B4b 起单链有序数组**，**S24 位置模型**：共享段未被覆盖项在前 + 路由段在后，形状与项内字段见 §18.1「plugins 单链口径」注记——原 `{global_pre, route, global_post}` 三段桶移除）；候选草稿无绑定 → 仅共享段 |
| overridden | Array | **S24 新增**：被路由段同名定义覆盖掉的共享段位置（plugin-chain 同形状 `{plugin_id, plugin_name, binding_id, sort_order}`）；键恒在、无覆盖 = 空数组 |
| forward_preview | Object\|null | **S13-B4 新增**：赢家为**已注册 BACKEND** 时的转发预览，见下表；其余为 null |
| skipped_filters | Array&lt;String&gt; | **S13-B4 新增**：顶层冗余键 = `forward_preview.skipped_filters`（无赢家 BACKEND 时空数组） |
| request | Object | 回显 `{path, method, remote_address}`（remote_address 未给为 null） |

`evaluated[]` 新增键：

| 字段 | 类型 | 说明 |
|---|---|---|
| registered | Boolean | 与 `DynamicRouteLocator.toScgRoute` 的不注册分支**逐条同口径**：非法 path pattern / 无 path 且无有效 SCG 谓词 / BACKEND 缺或坏上游 / 未知类型 → `false`（候选草稿豁免 PUBLISHED 过滤——用户问的是「若发布，会归它吗」） |
| note | String | 仅 `registered=false`：不注册原因（中文一句话） |
| candidate | Boolean | 仅候选行出现，恒 `true` |
| predicates | Array | **逐谓词真值表**，见下 |
| filters | Array&lt;String&gt; | 该路由的过滤器定义串（原样，候选为草稿所给） |

`predicates[]` 单项：`{definition, matched, status, note?}`——首项 `Path=<path>`
（path=null 的路由无此项），其后每条 SCG 定义串用
`ScgRoutePredicateSupport#buildPredicate(单条)` 构造**同一个** `AsyncPredicate`
对模拟 exchange 求值（单条求值 5s 超时按不命中并标注；**不用**聚合入口——聚合拿不到逐条真值）。
三类结果：`OK`（正常真值）；**坏定义串 fail-open**——`status=INVALID` + `matched=false` +
note「引擎跳过（fail-open）：不参与 AND，其余谓词照常生效」（UNKNOWN 名字与语法坏，
**不计入** AND 链）；**已知名坏参**——`status=INVALID` + `matched=false` + note「恒不匹配
（参与 AND，整条路由不可命中）」（引擎装 neverMatch，与 SCG「路由加载失败→不注册」效果等价）。

`forward_preview{}`（真实过滤器链执行）：

| 字段 | 类型 | 说明 |
|---|---|---|
| target_url | String\|null | 转发地址——镜像 SCG `RouteToRequestUrlFilter`：只换请求 URI 的 scheme/host/port 为上游的，**path/query 全保留请求侧**（过滤器改写后的形态，如 `StripPrefix=1` 后的实际转发路径）；链被终止或上游非法/`lb:` 无实例时为 null |
| terminated_by | String | 仅链被终止时：终止过滤器名（`RedirectTo` 3xx+Location+`setComplete`、恒不放行 DenyFilter 503 不调 chain → 链止于此；**SCG 4.3.1 的 SetStatus 不终止链**——`chain.filter().then(set status)` 后置写状态） |
| status | Number | 链执行后模拟响应的状态码（SetStatus/RedirectTo 写入时才有） |
| location | String | 仅 RedirectTo 等 Location 写入时 |
| note | String | 仅过滤器链执行异常时（「其后过滤器按未执行处理」） |
| applied_filters | Array&lt;String&gt; | 实际执行过的定义串（按行序） |
| skipped_filters | Array&lt;String&gt; | 未执行的（终止之后的 + 装配期被引擎跳过的未知名） |

**DISPATCH 条件求值**（委托引擎 `RouteConditionMatcher`，与数据面同一份实现）：
HEADER/QUERY/PATH/HOST/METHOD/AFTER/BEFORE/BETWEEN 现场求值；**REMOTE_ADDR 有
`remote_address` 输入时现场 CIDR 求值**（缺失仍标注跳过）；**BODY/GROOVY/COOKIE 仍跳过**
（模拟请求模型没有这些输入；**绝不把用户 Groovy 脚本拿到管理 JVM 执行**）；WEIGHT 非请求
谓词仅列 `{weight}` 候选不掷点。**四参重载保留、`DebugReplayService` 零改动**（调试台
「真实回放」不受影响）。

```json
{
  "matched": true,
  "route": {
    "id": "2124846057075699714",
    "route_name": "api_gateway_1",
    "route_type": "BACKEND",
    "path": "/api/**",
    "upstream_url": "http://user-service:8080"
  },
  "evaluated": [
    {
      "route_id": "2124846057075699714",
      "route_name": "api_gateway_1",
      "route_type": "BACKEND",
      "registered": true,
      "matched": true,
      "path_matched": true,
      "predicates": [
        { "definition": "Path=/api/**", "matched": true, "status": "OK" },
        { "definition": "Host=api.example.com", "matched": true, "status": "OK" },
        { "definition": "Foo=bar", "matched": false, "status": "INVALID",
          "note": "未知的谓词名「Foo」（不在引擎支持名单）……；引擎跳过（fail-open）：不参与 AND，其余谓词照常生效" }
      ],
      "filters": ["StripPrefix=0", "AddRequestHeader=X-Foo, bar"],
      "reason": "path 匹配且排序最前（命中）"
    }
  ],
  "plugins": [
    { "id": "3", "plugin_name": "安全插件", "plugin_id": "security", "plugin_type": "BUILTIN",
      "plugin_status": "ENABLED", "sort_order": 0, "binding_id": "207",
      "binding_config": "{}", "effective_config": "{\"mode\":\"black\"}", "stages": ["PRE"] },
    { "plugin_id": "8", "plugin_name": "日志插件", "plugin_type": "BUILTIN",
      "plugin_status": "ENABLED", "sort_order": 0, "binding_config": "{}",
      "effective_config": "{\"level\":\"INFO\"}",
      "bound_route_id": "2124846057075699714", "bound_route_name": "api_gateway_1",
      "stages": ["PRE", "POST"] }
  ],
  "overridden": [],
  "forward_preview": {
    "target_url": "http://user-service:8080/api/user/1",
    "applied_filters": ["StripPrefix=0", "AddRequestHeader=X-Foo, bar"],
    "skipped_filters": []
  },
  "skipped_filters": [],
  "request": { "path": "/api/user/1", "method": "GET", "remote_address": "10.0.0.8" }
}
```

### 20.9 监控接口降级标记（degraded）与两则口径变更（S13-B5）

**降级显式化**——读数据源失败不再静默按空/按 0。以下接口/层全部带 `degraded`
（**键恒在**：成功 `false`；读数据源失败 `true` + `degraded_reason` 中文一句话）：

| 接口 | degraded 粒度 | 降级判定（代码口径） |
|---|---|---|
| `GET /v1/monitor/topology` | 响应级 | 任一路由的合成指标快照分量读失败（Redis 不可用）→ `true`；节点/边照常返回（尽量保留已拿到的部分数据） |
| `GET /v1/monitor/routes/traffic-summary` | **行级** | 该行的快照读失败 / 上游健康读失败 / Prometheus 分量失败 → 行内 `degraded:true`；非降级行也带 `degraded:false`（键恒在） |
| `GET /v1/monitor/timeseries` | 响应级 | Prometheus 查询失败回退快照、或快照本身读失败 → `true`；**`quantile_fallback`（分位按 avg 退化填充）是设计内退化，不算降级** |
| `GET /v1/monitor/gateway/timeseries` | 响应级 | 同上（网关级聚合） |
| `GET /v1/monitor/routes/{id}/metrics` | 响应级 | 快照读失败（兼容端点，响应形状不变） |
| `GET /v1/monitor/routes/status` | **行级** | 该行的合成指标快照读失败 **或** 上游健康态读失败 → `true`（多因以「；」连接）；`upstream` 字段口径不变（探测未覆盖/未跑 → null） |
| `GET /v1/config/sync-status`、`GET /v1/routes/{id}/sync-status` | 响应级 | 网关水位读失败（Redis 拒连/坏 JSON）或 DB 版本查询失败 → `true`；**key 缺失/TTL 过期是「水位未知」的真实事实（`available:false` 已表达），不算降级** |
| `GET /v1/monitor/stream` 的 `metrics` 事件 | 事件级（S16-B3-1） | 任一路由快照读失败 → 事件内 `degraded:true` + `reason`；下一拍读成功 → `degraded:false`。**键恒在**（正常事件也带 `degraded:false`）；聚合口径 = 该拍内任一 `PathMetrics.degraded()` 为真。详见 §18.4 |

判定实现统一收口：指标快照 `MetricsSnapshotReader.SnapshotResult`、上游健康
`UpstreamHealthProbe.HealthSnapshot`、同步水位 `ConfigSyncStatusService`——
「真失败（Redis 拒连/数据源缺失/坏 JSON）」才算降级；「key 不存在/TTL 过期/尚未打流量
（ZERO 快照）」是真实事实，`degraded=false`。

**traffic-summary 的 `status_codes` 快照口径（S17-B1 补丁）**：跨 JVM 快照
（`gateway4j:metrics:routes`）自 S17-B1 起带 `errors_5xx`（`requests.errors` 计数器中
status 标签 5 前缀的 count 之和；`errors` 仍为 4xx+5xx 全部错误合计，老消费方兼容）。
快照分支据此拆桶：`c5xx = errors_5xx`（旧版快照缺字段按 0）、`c4xx = errors − errors_5xx`
（不为负）、`c2xx = total − errors`；`errors` 行口径不变。此前快照只有合计，
502/504 在快照模式（Prometheus 不可用的降级路径）下被全记进 c4xx、c5xx 恒 0。

**分发行流量归因（S17-B3）**：`route_type=DISPATCH` 的行 `hits_24h`/`errors` 与
`status_codes`（c2xx/c4xx/c5xx）= 其全部后代路由（children，含多级嵌套分发）对应值
之和，行加 `"aggregated": true`（引擎按解析后的子路由 pattern 计量，分发自身不转发，
此前分发行恒 0）。子路由行自身不变；无子路由的分发 = 0 且 `aggregated: false`；
BACKEND 行恒 `aggregated: false`。`qps`/`avg_latency_ms`/`p95_latency_ms` **不聚合**
（留分发行原值/原 null——速率与分位对「和」无意义，细分看子路由行）。

**两则口径变更**（原文注记见 §18.2 / §18.3）：

1. **上游健康探测**（§18.2，S13-B5）：HEAD 探测从「HEAD 抛异常才 GET 兜底」改为
   **HEAD 非 2xx/3xx（405/501/5xx 等）也兜底 GET 一次、以 GET 的应答为准**
   （`UpstreamHealthProbe#probeByHead`）——实拍 HEAD 405 / GET 200 的上游从
   「不可达」变可达；GET 口径不变（status < 500 可达；连接拒绝/超时/5xx = 不可达；
   3xx 不跟随）。
2. **审计操作人归因**（写入侧口径，S13-B5；审计查询端点 §18.3 已下线）：根因是 framework4j-audit 从请求头
   `X-User-Id` 取 actor 而前端从不带 → 全量 anonymous；且 `TokenContext` 由
   DispatcherServlet **之内**的 TokenInterceptor 装配、JWT 载荷无用户名，filter 时点
   拿不到。改为 `OperatorAttributionConfiguration` 的请求包装器在 actor 头**被读取的
   那一刻**（审计切面在 handler 内执行时）惰性经 `OperatorResolver` 取登录用户名
   （TokenContext claims → Bearer JWT 自解析 → anonymous）；**伪造 `X-User-Id` 头无效**
   （鉴权身份覆盖自报头；无登录态不透传自报头）；无 token 零审计行。开放 API HMAC
   签名调用等确无登录态的场景仍是 anonymous。守卫测试
   `AuditActorAttributionSmokeTest`（带 token PATCH → `audit_log.actor='admin'`）。

## 21. S15 发布前检查批契约（2026-12-02）

> 背景见 `docs/archive/ui-v2/实施契约.md` §13（S15-B3 / U3：发布前检查卡「上游可达性」行
> 从「未知」升级为可按需探测）。本批无 schema 变更；`docs/archive/ui-v2/实施契约.md` 契约
> 事实源不动。

### 21.1 按需探测上游 POST /v1/routes/{id}/upstream-probe（S15-B3）

发布前检查的**主动按需探测**：对某路由 `upstream_url` 立即做一次同步探测并返回结果。
与定时探测（§18.2 `GET /v1/monitor/routes/status` 行内 `upstream`）**同源逻辑、互不影响**
——`UpstreamHealthProbe` 抽出 `ProbeResult probe(String url)` 供 `probeOne`（定时 30s 轮询）
与新端点共用 HEAD→GET 兜底与 5s 超时口径；**本端点不写 Redis 健康 HASH、不触碰定时
探测快照**（快照仍由定时探测独占，TTL 90s 口径不变）。

- **方法/路径**：`POST /v1/routes/{id}/upstream-probe`（无请求体）
- **鉴权**：类级 `@RequiresToken("BEARER")` 既有口径
- **读语义 POST**（同 `route-simulate` / `scg-shadow-check`）：无状态变更 → 不挂
  `@Auditable`、无 Idempotency-Key 要求；探测本身可能耗时最长 ~10s（HEAD 5s + 兜底
  GET 5s），前端按 loading 处理
- **探测口径**（与定时探测完全一致，S13-B5 后版本）：HEAD 2xx/3xx → 可达
  （`method=HEAD`）；HEAD 非 2xx/3xx（405/501/5xx 等）或抛异常 → **GET 兜底一次**，
  以 GET 应答为准（`method=GET`，status < 500 可达；3xx 不跟随）；连接拒绝/超时/5xx
  = 不可达。`latency_ms` 覆盖 HEAD+兜底 GET 全程（毫秒，恒 > 0）

**出参**（`data`，键恒在；`error`/`status_code` 无应答时为 null）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `url` | String | 本次实际探测的上游地址（`gw_route.upstream_url`） |
| `reachable` | Boolean | 可达与否（**探测失败不是接口错误**——信封层照常 `code=0`） |
| `status_code` | Number\|null | 决定结果的那次应答状态码；连接拒绝/超时（无应答）为 null |
| `latency_ms` | Number | 探测耗时（毫秒，恒 > 0） |
| `method` | String | `HEAD`（一锤定音）或 `GET`（兜底兜出来的结果） |
| `checked_at` | Number | 探测完成时刻（epoch ms） |
| `error` | String\|null | 不可达原因（如 `Connection refused` / `Request timed out` / 5xx 说明）；可达为 null |

**错误码**：

| code | 场景 | 说明 |
|---|---|---|
| `10601`（`ROUTE_NOT_FOUND`） | 路由不存在 | 与 `GET /v1/routes/{id}` 同款 |
| `10100`（`PARAM_ERROR`） | 无上游地址 | uri 空（分发根路由等）→「该路由没有上游地址」；选 `ApiCode.PARAM_ERROR`：路由**配置不完整**属参数/配置类错误（§19.1.5 既有口径 `10100` 承载配置校验失败），message 覆写为业务文案 |

**锚点**：`RouteDiagnosisController#upstreamProbe`（`gateway4j-admin`；S20-B4 CP3
自 RouteController 拆入诊断域，URL 不变）、
`UpstreamHealthProbe#probe` / `ProbeResult`；测试
`RouteUpstreamProbeControllerTest`（本地 stub：HEAD 200 / HEAD 405→GET 200 /
连接拒绝 + 超时；注解契约钉）与 `UpstreamHealthProbeTest`（probe() 直测 + Redis 零写入断言）。


## 22. S27 UI 布局服务端存储契约（/v1/ui/layouts，2026-12-10）

> 用户裁决：路由拓扑页（`/v2/routes/topology`）的节点位置**持久化在后端，多用户共用
> 同一份布局**（不是每人一份）。**它是视图状态，不是网关配置**——不参与配置同步
> （不发 `ConfigChangeEvent`、不进配置指纹 `ConfigFingerprint`）、**不进快照 / 导入导出 /
> 回滚**、**不审计**（归因只落记录的 `updated_by`），网关引擎不读该表。表结构见
> `docs/architecture/database.md`（`gw_ui_layout` DDL 已内联进压扁后的
> `V1.0.0__init_schema.sql`，不存在独立 `V1.10.0__ui_layout.sql` 迁移）。

### 22.1 布局记录形状（三个端点共用）

`data` 形状（键序即契约列序；`layout.positions` 的键 = 拓扑节点键 `nodeKey`）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `layout_key` | String | 布局键，原样回显（现仅 `route-topology`） |
| `layout` | Object | `{v: 1, positions: {<nodeKey>: {x, y}}}`；`v` = 布局 schema 版本（恒 1） |
| `version` | **String** | 乐观版本号（BIGINT → **Long→String 字符串化**，防 JS 精度丢失）；缺记录 = `"0"`，每次 PATCH +1 |
| `updated_by` | String\|null | 最近操作人（登录用户名；缺记录 = null） |
| `updated_at` | String\|null | ISO-8601（OffsetDateTime 全局 Jackson 序列化）；缺记录 = null |

**缺记录不报错**：`GET` / 重置后的 `DELETE` 对不存在的 `layout_key` 返回空记录
`{layout_key, layout: {v: 1, positions: {}}, version: "0", updated_by: null, updated_at: null}`。

### 22.2 GET /v1/ui/layouts/{key}

读当前布局；缺记录返回空记录（不报错）。无方法级限流（落 `default-limit` 600 兜底）。

### 22.3 PATCH /v1/ui/layouts/{key}（合并写）

- **请求体**：`{"positions": {"<nodeKey>": {"x": 1, "y": 2} | null}}`。
- **合并语义**：给出的节点位置**覆盖同键旧值**；值为 `null` 表示**删除该节点位置**
  （不是置 JSON null）。合并与 `version` 自增在**单条 upsert（`ON CONFLICT … DO UPDATE`）
  内原子完成**——多用户并发各改不同节点**互不覆盖**（后写在前写已存值上做段内合并），
  `updated_by` 记当前操作人（`OperatorResolver` 既有归因口径）。
  **条目上限双保险**（S27-B1-F）：应用层预检是「读-算-写」三步，同 key 并发过检有窄
  竞窗；upsert 的 `DO UPDATE … WHERE` 对**合并后** positions 条目数在真库复核（≤ 1000），
  超限整条 UPDATE 跳过（返回 0）→ 服务层同样转 10100，内容与 `version` 零变更。
  另：存量行 `layout_json` 顶层 / `positions` 段损坏（非对象，只可能来自手工改库）时，
  upsert 的 `jsonb_typeof` 守卫把内容**收敛回**合法形状（按空 positions 合并），不抛
  SQL 错、不产生数组垃圾。
- **空对象 = 无操作**：`{"positions": {}}` 不落库、`version` 不动，直接返回当前记录。
- **响应**：合并后的完整记录（形状同 GET），`version` 已 +1。
- **限流**：`@RateLimit(limit = 60, window = "1m", scope = "ip")`（拖拽保存高频，高于
  既有写端点 30/min 的默认口径）；yml `path-patterns` 覆盖 `/v1/ui/layouts/**`
  （ADR-005 双钉）。

### 22.4 DELETE /v1/ui/layouts/{key}（重置布局）

物理删行 → 回到空记录（`version` 归 `"0"`、位置清空）；**记录不存在也返回成功**
（幂等），响应 = 空记录形状。限流 `@RateLimit(limit = 30, window = "1m", scope = "ip")`。

### 22.5 校验与错误码（全部纯入参 → 10100 `PARAM_ERROR`，不新造错误码；失败信封 HTTP 200 + `data: null`）

| 校验 | 规则 |
|---|---|
| `layout_key`（路径变量） | 匹配 `^[a-z0-9][a-z0-9_-]{0,39}$`（总长 ≤ 40 = 列宽）；校验先于触库 |
| `positions`（PATCH body） | 必须是 JSON 对象（缺失 / null / 数组 / 标量 → 10100） |
| `nodeKey` | 匹配 `^[A-Za-z0-9_.:-]{1,64}$` |
| `x` / `y` | 必须是有限数字（`1e400` 这类溢出为 Infinity 的字面量被拒）且绝对值 ≤ 1e6 |
| 条目上限 | **合并后** positions 条目数 ≤ 1000，超出 → 10100（覆盖既有键 / 删一添一不计新增）；应用层预检零写库拒绝 + upsert `WHERE` 真库复核双保险（并发竞窗被守卫咬住同样 10100） |

坏 JSON 形状**零写库**：校验失败（含混合补丁里单个节点坏形状）整个补丁拒收，不发
任何 SQL。

### 22.6 权限

照仓内既有写端点口径：后端只做 token 校验（类级 `@RequiresToken("BEARER")`）+
限流双钉，**不做细粒度权限校验；写权限由前端按 `route:edit` 控制**。

### 22.7 锚点与测试

- `UiLayoutController` / `UiLayoutService` / `LayoutPositions`（`gateway4j-admin`）、
  `UiLayout` / `UiLayoutMapper#mergePatch`（`gateway4j-common`）；表 DDL 内联在压扁后的
  `V1.0.0__init_schema.sql`（原独立迁移 `V1.10.0__ui_layout.sql` 已删除）。
- 测试：`UiLayoutControllerTest`（HTTP 层信封形状 / key 校验 / 委托）、
  `UiLayoutServiceTest`（Mockito 单测：合并 / 校验各失败分支 / 条目上限预检 / 幂等 /
  双写不同节点）。原 `UiLayoutMigrationTest` 已随迁移压扁删除——**mapper 层
  `mergePatch` 的真库语义（upsert `WHERE` 守卫、损坏形状收敛、真并发双写）当前无
  Testcontainers 守卫**，如需恢复须重新立项；`WriteEndpointRateLimitCoverageTest`
  （yml patterns 覆盖新端点，既有钉跟随）。


---

## 23. V2 决策树与影子回放接口（S11b/S21，补记）

> 此前未入契约的两个端点（V2RouteController / V2DebugController），按代码补记。

### 23.1 GET /v1/v2/routes/{id}/decision-tree

路由决策树聚合视图（`ApiResponse` 信封；`RouteDecisionTreeService#decisionTree`）。

- **内容**：以指定路由为根的完整分发决策树——支持 WEIGHT 权重分支与条件分支、最大嵌套深度 5 层（`GatewayConstants.MAX_DISPATCH_DEPTH`），各分支附命中占比 `hit_ratio` 与请求总量指标（口径同 §20.9 traffic-summary 的流量归因）。
- **错误**：routeId 不存在 → `10601 ROUTE_NOT_FOUND`（service 抛 BusinessException，统一失败信封）。

### 23.2 POST /v1/v2/debug/replay

影子流量回放调试（`ApiResponse` 信封；`DebugReplayService#replay`）。**真实触达网关数据面与上游**——回放会向目标路由的真实上游发 HTTP 请求并记录响应状态码 / 响应头 / 耗时 / 正文，前端须配副作用警示文案（谨慎对写操作接口回放）。

| 项 | 值 |
|---|---|
| 查询参数 | `route_id`（必填，路由主键） |
| 请求体 | 回放请求描述（method / path / headers / body 等，以 `V2DebugReplayRequest` 为准） |
| 限流 | `@RateLimit(limit = 10, window = "1m", scope = "ip")` |
| 审计 | `@Auditable(action = "debug_replay", targetType = "ROUTE", targetIdSpel = "#routeId")` |
| 鉴权 | 类级 `@RequiresToken("BEARER")` |

> 影子回放共享口令 `GATEWAY4J_SHADOW_TOKEN` 须两侧 boot 同值（见 `docs/operations/secret-rotation.md`）。
