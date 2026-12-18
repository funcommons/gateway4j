# 配置参考（configuration.md）

> 事实基准：2026-12-18 对照两侧 `application.yml`、`StartupSecretGuard`、`ConfigService`、
> `deploy/.env.example`、`deploy/docker-compose.yml`、CI workflow 读码核实。
> **本文以代码与 yml 为准**，并显式纠正 `.env.example` 旧注释 / `RUNBOOK` 旧稿中的
> 4 处过期口径（见 §1.3 纠正声明）。

配置分两类，别混：

1. **文件/环境变量配置**（本页）：进程启动时读取，决定两个 boot 服务怎么连库、怎么鉴权、暴露哪些端口。
2. **网关业务配置**（不在本页）：路由（`gw_route`）、插件定义（`gw_plugin`）、插件位置绑定（`gw_route_plugin_binding`）与位置覆盖配置全部存 PostgreSQL，经管理台 API 修改，运行期热更新（见 §2 生效方式矩阵）。见 [ADR-023](../adr/ADR-023-plugin-placement-model.md)。

---

## 1. 配置读取规则

### 1.1 读取优先级（高 → 低）

1. **环境变量**：所有 `GATEWAY4J_*` 都是 yml 里显式写的 `${GATEWAY4J_*:开发缺省}` 占位（无 relaxed 猜测，占位缺失段即 yml 缺省）；框架标准键（`server.*`、`spring.*`、`logging.*`、`management.*`）同样支持 Spring Boot relaxed binding 的环境变量形式（如 `SERVER_PORT` → `server.port`）。
2. **`application.yml` 缺省**：`gateway4j-admin-boot/src/main/resources/application.yml`（admin 侧全部配置）、`gateway4j-gateway-boot/src/main/resources/application.yml`（数据面配置）。
3. **代码缺省**：`@ConfigurationProperties` / `@Value` / `Environment.getProperty` 兜底。注意少量键的 @Value 兜底缺省与 yml 缺省不一致（如 `gateway4j.open-api.app-secret` @Value 兜底 `change-me-in-production`、yml 缺省 `dev-test-secret-key`）；正常启动下 yml 占位总存在，@Value 兜底仅在属性被整体删除时显现。**本文所有「默认值」均以 yml 缺省为生效缺省**。
4. **`gateway4j.env` / 路由环境**：数据面按 `gateway4j.env` 过滤装载 `gw_route.environment`（[ConfigService.java](../../gateway4j-engine/src/main/java/fun/commons/gateway4j/engine/config/ConfigService.java)）。这不是配置来源，是路由可见性开关。

其他要点：

- `spring.profiles.active` **不参与**启动密钥守卫判定（守卫只读 `GATEWAY4J_ENV` 与 `GATEWAY4J_STARTUP_CHECK`，见 §1.3/D5）；仓库内仅 logback 的 `springProfile dev` / `!dev` 消费它（控制台 vs 控制台+滚动文件日志）。
- `gateway4j-gateway-boot/src/main/resources/application-it.yml` 存在但全仓无任何引用（无 `@ActiveProfiles("it")`、无 `spring.profiles.active=it`），不参与默认启动；且仍用旧 SCG 前缀，疑似失效测试资源（2026-12-18 核实）。
- 启动密钥守卫 `StartupSecretGuard` 是 `EnvironmentPostProcessor`（`META-INF/spring.factories` 注册），在 `prepareEnvironment` 阶段读到占位展开后的最终值——早于建连/监听端口，违规直接拒启。

### 1.2 生效方式矩阵

| 变更方式 | 覆盖配置 | 说明 |
|---|---|---|
| **重启生效** | DB/Redis 连接、admin 账密、JWT secret/salt、open-api app-key/secret、shadow-token、gateway-base-url、prometheus-url、blocked-cidrs、import.signing-key、startup-check、tracelog、`server.*` / `spring.*` / `framework4j.*` 大部分键 | 凭证轮换无热更新，轮换影响见 [docs/operations/secret-rotation.md](../operations/secret-rotation.md) |
| **运行期热更新（配置面）** | `gw_route`、`gw_route_condition`、`gw_plugin`、`gw_route_plugin_binding`（含位置覆盖配置）、快照回滚、布局等全部管理台写操作 | 三通道：Redis pub/sub `gateway4j:config:changed` 秒级推送（绑定变更即时推送）+ 60s 指纹轮询兜底（`gateway4j.config.poll-interval-ms`，仅 gateway-boot 有轮询）+ 5min 一致性巡检自愈（`gateway4j.config.consistency-patrol.interval-ms`）。配置指纹覆盖引擎装载的六类配置表。[ADR-004](../adr/ADR-004-redis-pubsub-config-push.md) / [ADR-020](../adr/ADR-020-config-watermark-semantics.md) |
| **配置缓存** | 引擎侧 Caffeine 快照 | **无 TTL**，只由装载显式刷新——空闲不会因缓存过期丢配置（[ADR-021](../adr/ADR-021-config-cache-no-ttl.md)） |
| **路由级覆盖** | 上游超时 | 路由 metadata 可覆盖 SCG 全局 `connect-timeout`（5000ms）/ `response-timeout`（30s）；metadata `-1` 表示响应不限时。见 [docs/architecture/technical-design.md](../architecture/technical-design.md) |

### 1.3 纠正声明（本文修正旧文档/旧注释的 4 处口径）

| # | 旧表述（出处） | 正确口径 |
|---|---|---|
| D1 | 「Redisson 只读 `spring.data.redis.*`，yml 占位落地前要靠 compose 注入 `SPRING_DATA_REDIS_HOST/PORT`」（旧 RUNBOOK） | 两侧 yml 已配 `spring.data.redis.host/port: ${GATEWAY4J_REDIS_HOST/PORT:缺省}`，compose 的 `SPRING_DATA_REDIS_*` workaround 已移除。**只需设 `GATEWAY4J_REDIS_HOST/PORT`**，`spring.data.redis.*` 与 `framework4j.redis.*` 同源。 |
| D5 | 「非 dev profile 下检出默认口令/弱 secret 拒启」「把 .env.example 占位原样写进 .env 会被 fail-fast 拒启」（旧 `.env.example` 注释） | 启动守卫**不读 Spring profile**。缺省 `GATEWAY4J_ENV=default` + `GATEWAY4J_STARTUP_CHECK=auto` 是宽松放行，占位默认值**不会**触发拒启；只有 env 移出宽松集合（`dev/default/local/test`）或显式设 `strict` 才严检。拦「忘填密钥」的是 compose 的 `${VAR:?}` 硬校验（缺/空直接拒起栈）。 |
| D6 | 「不设 `GATEWAY4J_PROMETHEUS_URL` = 走 Redis 快照平铺」（旧 `.env.example` / RUNBOOK / yml 注释） | 分两种运行形态：**裸跑 jar** 时 yml 占位缺省是 `http://localhost:9090`——属性非空，只有 Prometheus **不可达**才回退快照平铺；**compose** 用 `${GATEWAY4J_PROMETHEUS_URL:-}` 注入**空串**覆盖 yml 缺省，此时才等价于「未配置 → 直接走快照」。@Value 代码兜底缺省是空串。 |
| D9 | 「`server.port` 无 env 占位，改端口要走 `JAVA_OPTS -Dserver.port=...` 并同步改 `SERVER_PORT`」（Dockerfile 旧注释） | Spring Boot relaxed binding 原生把环境变量 `SERVER_PORT` 绑到 `server.port`，无需 yml 占位。Dockerfile 自身已 `ENV SERVER_PORT=9301/9300`（HEALTHCHECK 用）；要改端口直接覆盖 `SERVER_PORT` 即可，两个值不会脱节。 |

---

## 2. 表格列说明与分组

以下各表统一 8 列：**配置键**｜**环境变量**（`—` = yml/代码未显式占位，仍可用 relaxed binding env）｜**默认值**（定义处）｜**类型**｜**生效服务**（gateway-boot / admin-boot / frontend / scripts）｜**生产必填**｜**敏感**｜**说明**。

- 「生产必填」取值：`否（有缺省）` / **`StartupSecretGuard 严格态拒启`**（被检键）/ **`compose 必填（${VAR:?}）`** / `建议配置`。
- 「敏感」取值：🔒 密钥（轮换有全局影响，见 [secret-rotation.md](../operations/secret-rotation.md)）/ `凭据标识`（用户名、app-key；守卫只对 DB username 做禁用值校验）/ 否。

### 2.1 快速开始 / 部署必填

compose 形态下 `${VAR:?}` 硬校验强制 5 个变量：`POSTGRES_PASSWORD`、`GATEWAY4J_JWT_SECRET`、`GATEWAY4J_JWT_HASH_SALT`、`GATEWAY4J_OPEN_API_SECRET`、`GATEWAY4J_SHADOW_TOKEN`。缺/空直接报错拒起栈，不落默认弱口令。

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `framework4j.datasource.datasources.default.password` | `GATEWAY4J_DB_PASSWORD` | `test@2026`（两侧 yml） | String | 两侧 | **双重：StartupSecretGuard 严格态拒启 + compose 必填** | 🔒 | DB 口令；严格态等于开发缺省或弱值（<8 位 / admin/password/123456/changeme）拒启。compose 由 `POSTGRES_PASSWORD` 必填注入（同一值喂 postgres 容器初始化与两侧 boot）。生成 `openssl rand -base64 24`；轮换=改容器账号+改本值+重启 |
| `framework4j.access-token.secret-key` | `GATEWAY4J_JWT_SECRET` | `gateway4j-dev-secret-key-0123456789abcdef0123456789`（仅 admin yml） | String（≥32 字符，框架校验） | admin-boot | **双重同上**（仅 admin 侧有该属性；gateway 侧守卫自动跳过） | 🔒 | JWT HS256 签名/验签密钥。生成 `openssl rand -hex 32`；**轮换=全量登出**（单 key 无 kid 过渡），只影响管理台登录态，数据面不受影响 |
| `framework4j.access-token.hash-salt` | `GATEWAY4J_JWT_HASH_SALT` | `gateway4j-dev-hash-salt`（仅 admin yml） | String | admin-boot | **双重同上** | 🔒 | Redis key/会话 hash 加盐；生成 `openssl rand -hex 16`；**轮换=全量登出** |
| `gateway4j.open-api.app-secret` | `GATEWAY4J_OPEN_API_SECRET` | `dev-test-secret-key`（两侧 yml；@Value 兜底 `change-me-in-production` 仅属性全删时生效） | String | 两侧 | **双重同上** | 🔒 | `/v1/open/**` 的 HMAC 签名密钥；轮换需与对接方协同（未同步则签名失败 10302） |
| `gateway4j.debug.shadow-token` | `GATEWAY4J_SHADOW_TOKEN` | `local-debug-shadow`（两侧 yml；@Value 兜底空串） | String | admin + gateway | **双重同上** | 🔒 | 影子回放共享口令（`X-Gw4j-Shadow` 头），**两侧必须同值**；空值=影子识别显式关闭（严格态视为显式关闭不拒），但 compose `${VAR:?}` 不允许空值——要禁用请填无意义强随机值并两侧一致 |
| `gateway4j.admin.username` | `GATEWAY4J_ADMIN_USERNAME` | `admin`（admin yml） | String | admin-boot | 建议覆盖（守卫不检该键） | 凭据标识 | 管理台唯一管理员账号（无数据库用户表）；支持明文或 BCrypt（`{bcrypt}` 前缀或 `$2a$/$2b$/$2y$`） |
| `gateway4j.admin.password` | `GATEWAY4J_ADMIN_PASSWORD` | `admin123`（admin yml + `AdminAuthProperties`） | String | admin-boot | 生产必改（含义上；守卫不检该键——不要指望守卫拦它） | 🔒 | 管理员口令，明文或 BCrypt；compose 缺省 `admin123`，生产务必覆盖或用 BCrypt 哈希 |
| `framework4j.datasource.datasources.default.username` | `GATEWAY4J_DB_USERNAME` | `admin`（两侧 yml） | String | 两侧 | **StartupSecretGuard 严格态拒启：等于 `admin` 即拒**（只比相等不看长度） | 凭据标识 | DB 账号；compose 由 `POSTGRES_USER` 注入（本地开发/CI 用 `admin` 属宽松形态合法，生产须另建账号） |
| `gateway4j.env` | `GATEWAY4J_ENV` | `default`（两侧 yml） | String | 两侧 | 否 | 否 | 双职责：① 数据面按它过滤装载路由 environment（非法值正则校验回退 `default`）；② 启动守卫判定输入（宽松集合 `dev/default/local/test`，其余取值如 `prod`/`staging` 走严格校验，见 §2.4） |
| `gateway4j.security.startup-check` | `GATEWAY4J_STARTUP_CHECK` | `auto`（两侧 yml） | String `auto\|strict\|off` | 两侧 | 否（生产建议 `strict`） | 否 | 启动密钥守卫三态开关，与 `gateway4j.env` 解耦：`strict`=无条件严检；`auto`=env ∉ 宽松集合才严检；`off`=跳过（仅临时排障）。非法值 WARN 按 auto |
| `framework4j.datasource.datasources.default.url` | 组合 `GATEWAY4J_DB_HOST` / `_DB_PORT` / `_DB_NAME` | `jdbc:postgresql://${GATEWAY4J_DB_HOST:localhost}:${GATEWAY4J_DB_PORT:5432}/${GATEWAY4J_DB_NAME:gateway4j}` | String JDBC URL | 两侧 | 否（有缺省） | 否 | compose 固定 host=postgres / port=5432 / db=`POSTGRES_DB`；本地裸跑即 localhost:5432/gateway4j |
| `framework4j.redis.datasources.default.host` / `.port` | `GATEWAY4J_REDIS_HOST` / `GATEWAY4J_REDIS_PORT` | `localhost` / `6379`（两侧 yml，`spring.data.redis.*` 同源占位） | String / int | 两侧 | 否（有缺省） | 否 | 默认 Redis 实例；compose 固定 `redis:6379`（不对宿主发布端口，无认证仅内网可达） |

### 2.2 数据面与引擎（gateway-boot 为主）

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `gateway4j.engine.data-plane.enabled` | — | admin `false`（admin yml）；gateway 未配置→`true`（`matchIfMissing=true`） | Boolean | 两侧 | 否 | 否 | 门控 engine SCG 桥接过滤器（DispatchRoutingFilter/PluginExecutionFilter/InFlightRequestTracker/PluginExecutionStats）装配；admin JVM 只做诊断不装数据面。**勿在 gateway 关闭** |
| `gateway4j.config.poll-interval-ms` | — | `60000`（gateway yml） | long ms | gateway-boot | 否 | 否 | Redis 推送失效时的 60s 指纹轮询兜底（`ConfigPollingScheduler`）；仅 gateway 有轮询，admin 无 |
| `gateway4j.engine.plugin-loader.exec-timeout-ms` | — | `1000`（gateway yml） | long ms | gateway-boot | 否 | 否 | 动态插件（GROOVY/JAR）单次执行墙钟上限，超时按插件 `on_error` 语义 |
| `gateway4j.engine.plugin-loader.jar-parent-packages` | — | `[]`（gateway yml 注释） | List\<String\> | gateway-boot | 否 | 否 | JAR 插件沙箱父 ClassLoader 额外放行的包前缀（默认白名单之外）；见 [ADR-003](../adr/ADR-003-jar-plugin-classloader.md) |
| `spring.cloud.gateway.server.webflux.httpclient.connect-timeout` | — | `5000`（gateway yml） | Integer ms | gateway-boot | 否 | 否 | 上游 TCP 连接超时；超时/拒连 → 502 / 50200 信封 |
| `spring.cloud.gateway.server.webflux.httpclient.response-timeout` | — | `30s`（gateway yml） | Duration | gateway-boot | 否 | 否 | 上游响应等待超时；超时 → 504 / 50400；路由 metadata 可覆盖（`-1` 不限时） |
| `spring.cloud.gateway.server.webflux.routes` | — | `[]`（gateway yml，显式空静态路由） | List | gateway-boot | 否 | 否 | 全部路由由 DynamicRouteLocator 从 DB 装配，yml 不写静态路由 |
| `spring.main.web-application-type` | — | `reactive`（gateway yml） | String | gateway-boot | 否 | 否 | 响应式栈声明（admin 未设置，走 Servlet 默认） |
| `spring.main.allow-bean-definition-overriding` | — | `true`（gateway yml） | Boolean | gateway-boot | 否 | 否 | 允许 bean 覆盖（engine 桥接需要） |
| `spring.cloud.compatibility-verifier.enabled` | — | `false`（gateway yml） | Boolean | gateway-boot | 否 | 否 | 关闭 Boot/SCG 版本兼容校验 |
| `management.health.elasticsearch.enabled` | — | `false`（gateway yml） | Boolean | gateway-boot | 否 | 否 | 未部署 ES 时避免 `/actuator/health` 恒 DOWN |

### 2.3 管理面（admin-boot 为主）

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `framework4j.access-token.enabled` | — | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | access token 拦截；gateway yml 未配置此项（数据面不消费管理台 JWT） |
| `framework4j.access-token.expire-time` | — | `7200`（admin yml） | long 秒 | admin-boot | 否 | 否 | access token 短时效 2h（refresh token 走 family 轮换） |
| `framework4j.access-token.redis-name` | — | `default`（admin yml） | String | admin-boot | 否 | 否 | 使用的 Redis 数据源名 |
| `framework4j.access-token.policies.BEARER.key` | — | `user_id`（admin yml） | String | admin-boot | 否 | 否 | claims 字段名（互斥/会话维度；不是签名密钥，轮换语义见 secret-rotation） |
| `gateway4j.open-api.app-key` | `GATEWAY4J_OPEN_API_APP_KEY` | `gateway4j-open`（两侧 yml） | String | 两侧 | 否 | 凭据标识 | Open API 签名 appKey，**两侧需一致**；注入 `InMemorySecretProvider` |
| `framework4j.signature.enabled` | — | `true`（两侧 yml） | Boolean | 两侧 | 否 | 否 | 开放 API 签名校验（HMAC 防重放） |
| `framework4j.signature.path-patterns` | — | `/v1/open/**`（两侧 yml） | String | 两侧 | 否 | 否 | 需签名路径 |
| `framework4j.signature.redis-name` | — | `default` | String | 两侧 | 否 | 否 | 签名 nonce 的 Redis 数据源名 |
| `framework4j.rate-limit.enabled` | — | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | 限流开关（Lua 滑动窗口）；仅 admin |
| `framework4j.rate-limit.default-limit` | — | `600`（admin yml；框架缺省 100） | int | admin-boot | 否 | 否 | patterns 内未注解端点缺省限额（600 次/min/IP+path） |
| `framework4j.rate-limit.path-patterns` | — | 6 条：`/v1/auth/**`、`/v1/routes/**`、`/v1/plugins/**`、`/v1/v2/debug/**`、`/v1/open/**`、`/v1/ui/layouts/**`（admin yml） | List | admin-boot | 否 | 否 | 限流拦截注册范围（双钉之一，另见 [ADR-005](../adr/ADR-005-write-endpoint-rate-limit-dual-pin.md)） |
| `framework4j.rate-limit.whitelist-paths` / `whitelist-ips` | — | `[]` / `[]`（admin yml 显式清空） | List | admin-boot | 否 | 否 | 显式清空是因为框架缺省白名单含 `/v1/auth/login` 与 127.0.0.1——登录也限流（10 次/min/IP） |
| `framework4j.audit.table-name` | — | `audit_log`（admin yml） | String | admin-boot | 否 | 否 | 审计日志落库表（`@Auditable` + JdbcAuditSink） |
| `springdoc.api-docs.enabled` | `GATEWAY4J_API_DOCS_ENABLED` | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | 暴露 `/v1/api-docs` OpenAPI JSON；不需要对外文档可关 |
| `springdoc.api-docs.path` | — | `/v1/api-docs`（admin yml） | String | admin-boot | 否 | 否 | 文档路径 |
| `springdoc.swagger-ui.enabled` | `GATEWAY4J_SWAGGER_UI_ENABLED` | `false`（admin yml） | Boolean | admin-boot | 否 | 否 | `/v1/swagger-ui.html`，仅 dev 开启 |
| `springdoc.swagger-ui.path` | — | `/v1/swagger-ui.html`（admin yml） | String | admin-boot | 否 | 否 | UI 路径 |
| `spring.servlet.multipart.max-file-size` / `max-request-size` | — | `50MB` / `50MB`（admin yml） | DataSize | admin-boot | 否 | 否 | 与 `PluginUploadService` 的 JAR 上限对齐 |
| `spring.flyway.enabled` | — | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | **Flyway 只在 admin-boot**——部署顺序硬约束的来源（[ADR-012](../adr/ADR-012-deploy-order-admin-first.md)） |
| `spring.flyway.locations` / `baseline-on-migrate` | — | `classpath:db/migration` / `true`（admin yml） | String / Boolean | admin-boot | 否 | 否 | 迁移链已压扁为 `V1.0.0__init_schema.sql` + `V1.1.0__seed_demo_data.sql` 两个文件；旧文档「19/22 个迁移」已过期 |
| `gateway4j.debug.gateway-base-url` | `GATEWAY4J_GATEWAY_URL` | `http://127.0.0.1:9300`（admin yml；connect 1s / read 3s） | String URL | admin-boot | 否（compose 硬编码 `http://gateway:9300`，无需填） | 否 | 调试台影子回放转发目标 `{base}{path}?{query}`；CI 不设（走 yml 缺省） |
| `gateway4j.import.signing-key` | —（yml 中为注释行） | 空串（`ImportPackageGuard` @Value） | String | admin-boot | 否（可选） | 🔒（HMAC 密钥） | 配置后导入接口强制校验 `X-Package-Signature: sha256=<hex>`；未配置=WARN once 诚实降级；严格态守卫对空值只 WARN 不拒。无 env 占位、无 compose 条目 |
| `gateway4j.security.blocked-cidrs` | —（两侧 yml 均为注释行） | 空串（缺省黑名单 `169.254.0.0/16`、`fe80::/10`、`100.100.100.200/32`、`fd00:ec2::254/128`；私网/回环不拦） | String（逗号/分号/空白分隔 CIDR） | 两侧 | 否 | 否 | 出站地址守卫黑名单；配置即整体替换缺省；改后需重启（[ADR-008](../adr/ADR-008-outbound-address-guard.md)） |
| `framework4j.id.enabled` | — | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | Snowflake 分布式 ID（依赖 Redis 租约；主键 `ASSIGN_ID`） |

### 2.4 启动密钥守卫（StartupSecretGuard 专节）

实现：[StartupSecretGuard.java](../../gateway4j-engine/src/main/java/fun/commons/gateway4j/engine/config/StartupSecretGuard.java)（engine 模块 EnvironmentPostProcessor，两侧 boot 共用）。

**三态开关**（`GATEWAY4J_STARTUP_CHECK`，与 `GATEWAY4J_ENV` 解耦）：

| 取值 | 行为 |
|---|---|
| `strict` | 无条件严格校验（env=default 的部署也会被拦，拒启消息注明「由 strict 强制」） |
| `auto`（缺省） | `gateway4j.env` ∉ 宽松集合才严格；宽松集合 = `dev` / `default` / `local` / `test`（大小写不敏感，空 = `default`） |
| `off` | 跳过校验（逃生口，仅临时排障） |

**严格态 6 个被检键**（常量表与两侧 yml 占位同源，由 engine 测试 `devDefaultsInTableMustMatchYmlPlaceholders` 钉住防漂移）：

| env 键 | 属性键 | 开发缺省（=即拒） | 侧 |
|---|---|---|---|
| `GATEWAY4J_DB_PASSWORD` | `framework4j.datasource.datasources.default.password` | `test@2026` | 两侧 |
| `GATEWAY4J_DB_USERNAME` | `framework4j.datasource.datasources.default.username` | `admin`（禁用账号：**等于即拒**，不看长度） | 两侧 |
| `GATEWAY4J_JWT_SECRET` | `framework4j.access-token.secret-key` | `gateway4j-dev-secret-key-0123456789abcdef0123456789` | 仅 admin（gateway 侧属性缺失自动跳过） |
| `GATEWAY4J_JWT_HASH_SALT` | `framework4j.access-token.hash-salt` | `gateway4j-dev-hash-salt` | 仅 admin |
| `GATEWAY4J_OPEN_API_SECRET` | `gateway4j.open-api.app-secret` | `dev-test-secret-key` | 两侧 |
| `GATEWAY4J_SHADOW_TOKEN` | `gateway4j.debug.shadow-token` | `local-debug-shadow` | 两侧 |

**严格态规则**：

- 值等于开发缺省 → 拒（「没设 env」）。
- 非缺省但长度 < 8 或落在弱值表（`admin` / `password` / `123456` / `changeme`）→ 拒。
- 属性缺失或**显式置空** → 跳过（视为显式关闭，如影子链路置空禁用；不算违规）。
- `GATEWAY4J_DB_USERNAME` 只做「等于 `admin` 即拒」，不做长度/弱值检查。
- 拒启消息只列 env 键名（不含密钥值），附生成命令：DB 口令 `openssl rand -base64 24`，JWT `openssl rand -hex 32`，其余 `openssl rand -hex 16`。
- 严格态通过后，admin 侧若 `gateway4j.import.signing-key` 为空 → WARN 一行（导入验签诚实降级），不拒启。

详见 [ADR-011](../adr/ADR-011-startup-secret-fail-fast.md)。

### 2.5 监控与可观测

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `gateway4j.monitor.prometheus-url` | `GATEWAY4J_PROMETHEUS_URL` | `http://localhost:9090`（admin yml 占位缺省；@Value 兜底空串） | String URL | admin-boot | 否 | 否 | Prometheus HTTP API 基址。**裸跑缺省非空**：配置但不可达 → 回退 Redis 快照平铺；compose 注入空串才等价「未配置 → 直接走快照」（见 D6）。observability profile 下设 `http://prometheus:9090` |
| `management.endpoints.web.exposure.include` | — | `health,info,prometheus`（两侧 yml） | String | 两侧 | 否 | 否 | actuator 暴露面；Prometheus 抓取依赖 `/actuator/prometheus` |
| `logging.level.fun.commons` / `.framework4j` | — | `info` / `info`（两侧 yml） | String | 两侧 | 否 | 否 | 项目/框架包日志级别 |
| `logging.file.name` | — | `logs/gateway4j-admin.log` / `logs/gateway4j-gateway.log`（logback-spring.xml） | String path | 两侧 | 否 | 否 | 非 dev profile 滚动文件；compose 挂 tmpfs `/app/logs`（64m，uid/gid 10001） |
| `spring.application.name` | — | `gateway4j-admin` / `gateway4j-gateway` | String | 两侧 | 否 | 否 | 被最近错误日志聚合（`RecentErrorLogService` / `GatewayErrorLogCollector`）用作 app 名 |

告警规则与指标事实源见 [docs/operations/alerts/README.md](../operations/alerts/README.md)。

### 2.6 tracelog（链路日志）

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `framework4j.tracelog.enabled` | `GATEWAY4J_TRACELOG_ENABLED` | `true`（admin yml） | Boolean | admin-boot | 否 | 否 | 启用 framework4j-tracelog 链路日志采集。**注意：该键与 `GATEWAY4J_TRACELOG_FALLBACK_DIR` 均未出现在 `.env.example` / compose**（代码存在而部署模板未开放；compose 形态改它需自行加 env 映射） |
| `framework4j.tracelog.redis-name` | — | `default`（admin yml） | String | admin-boot | 否 | 否 | tracelog 采集的 Redis 数据源名 |
| `framework4j.tracelog.collection.fallback-dir` | `GATEWAY4J_TRACELOG_FALLBACK_DIR` | `./logs/tracelog-fallback`（admin yml） | String path | admin-boot | 否 | 否 | Redis 采集失败时的兜底落盘目录 |
| `framework4j.tracelog.elevation.allowed-packages` | — | `[fun.commons.gateway4j]`（admin yml） | List | admin-boot | 否 | 否 | 提级白名单包 |

### 2.7 存储连接细节（PG / Druid / MyBatis）

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `framework4j.datasource.enabled` | — | `true`（两侧 yml） | Boolean | 两侧 | 否 | 否 | 启用多数据源（framework4j-datasource） |
| `framework4j.datasource.datasources.default.driver-class-name` | — | `org.postgresql.Driver` | String | 两侧 | 否 | 否 | JDBC 驱动 |
| `framework4j.datasource.datasources.default.druid.initial-size` | — | `2`（两侧 yml） | int | 两侧 | 否 | 否 | Druid 初始连接 |
| `framework4j.datasource.datasources.default.druid.max-active` | — | `10`（两侧 yml） | int | 两侧 | 否 | 否 | Druid 最大活跃连接 |
| `framework4j.datasource.datasources.default.druid.filters` | — | admin `stat,slf4j`；gateway `stat,wall,slf4j` | String | 两侧 | 否 | 否 | **admin 去 wall**：Flyway PL/pgSQL 迁移会被 wall 拦截；gateway 无 Flyway 保留 wall |
| `framework4j.redis.enabled` | — | `true`（两侧 yml） | Boolean | 两侧 | 否 | 否 | 多 Redis（framework4j-redis）；Redisson starter 读 `spring.data.redis.*`（与 `framework4j.redis.*` 同源 env，见 D1） |
| `framework4j.redis.datasources.default.database` | — | `0`（两侧 yml） | int | 两侧 | 否 | 否 | Redis DB index |
| `spring.data.redis.host` / `.port` | `GATEWAY4J_REDIS_HOST` / `GATEWAY4J_REDIS_PORT` | `localhost` / `6379` | String / int | 两侧 | 否 | 否 | Redisson 读取的连接占位（两侧 yml 已接同一 env） |
| `mybatis-plus.configuration.map-underscore-to-camel-case` | — | `true`（两侧 yml） | Boolean | 两侧 | 否 | 否 | 列名 snake_case → camelCase（实体字段按列名映射的配套） |
| `mybatis-plus.global-config.banner` | — | `false`（两侧 yml） | Boolean | 两侧 | 否 | 否 | 关闭 MyBatis-Plus banner |

### 2.8 服务端标准键（server / spring / SCG 关闭项 / 容器）

| 配置键 | 环境变量 | 默认值 | 类型 | 生效服务 | 生产必填 | 敏感 | 说明 |
|---|---|---|---|---|---|---|---|
| `server.port` | `SERVER_PORT`（relaxed binding；Dockerfile `ENV SERVER_PORT=9301/9300`） | admin `9301`；gateway `9300` | int | 两侧 | 否 | 否 | HTTP 监听端口；改端口直接覆盖 `SERVER_PORT`（D9）。compose 宿主映射 19301:9301 / 19300:9300 |
| `server.shutdown` | — | `graceful`（两侧 yml） | String | 两侧 | 否 | 否 | 优雅停机（旧文档「未配置/immediate」已过期） |
| `spring.lifecycle.timeout-per-shutdown-phase` | — | `30s`（两侧 yml） | Duration | 两侧 | 否 | 否 | 优雅停机等待上限 |
| `spring.autoconfigure.exclude` | — | admin 5 个类 / gateway 3 个类（yml） | String CSV | 两侧 | 否 | 否 | admin 关死 SCG 整组 autoconfig（`server.webflux.enabled=false` 等 5 项，admin 不做数据面）；gateway 排除 `DataSourceHealthContributorAutoConfiguration` |
| `spring.cloud.gateway.server.webflux.enabled`（及 redis/stream/function/globalcors/local-response-cache 子项） | — | 均 `false`（admin yml） | Boolean | admin-boot | 否 | 否 | admin 侧逐项关闭 SCG autoconfig；gateway 侧不配置 |
| `spring.cloud.gateway.server.webflux.predicate.host.include-port` | — | `true`（代码缺省：`ServerAutoConfiguration` / `ScgDiagnoseConfiguration` 两处 `environment.getProperty(..., true)`） | Boolean | 两侧 | 否 | 否 | Host 谓词是否含端口。**代码级配置，未入 yml/env**（改它只能加自定义属性或改代码） |

### 2.9 代码级配置但未入 yml/env（D14 清单）

以下键在 Java 代码中读取，但**未出现在任何 application*.yml / .env.example / compose**——不设即用代码缺省。它们没有 `${GATEWAY4J_*}` 占位，但仍是普通 Spring 属性，可经 yml 追加、`-D` 系统属性或 relaxed binding 环境变量形式覆盖（注意环境变量要去掉连字符并整体大写，如 `gateway4j.instance-id` 对应 `GATEWAY4J_INSTANCEID`；写成 `GATEWAY4J_INSTANCE_ID` 会解析成 `gateway4j.instance.id` 而不生效）。

| 配置键 | 代码缺省 | 生效服务 | 说明 |
|---|---|---|---|
| `gateway4j.instance-id` | 未配置 → `<hostname>:<port>`（`DataPlaneInstanceId`） | gateway-boot | 多实例指标/同步 field 的实例标识覆盖；解析顺序：显式属性 → `local.server.port`/`server.port` → 9300；`#` 替换 `_`、转小写。容器多实例去重时可用 |
| `gateway4j.plugin.jar-dir` | `./plugins`（`PluginUploadService` @Value） | admin-boot | JAR 插件上传落盘目录 |
| `gateway4j.config.consistency-patrol.enabled` | `true`（`ConfigService` 代码缺省） | engine（两侧 @EnableScheduling 生效） | 5min 一致性巡检开关（缓存条目数 vs DB 计数，漂移 WARN + 全量 reload；fail-open） |
| `gateway4j.config.consistency-patrol.interval-ms` | `300000`（`ConfigService` @Scheduled） | engine | 巡检间隔（首延迟同值） |
| `gateway4j.engine.max-depth` / `gateway4j.engine.default-timeout` | `5` / `30`（`EngineProperties`） | engine（仅绑定注册） | **声明但主代码无消费者**（全仓无 getter 调用）——改了也不生效，留作声明占位 |
| `spring.cloud.gateway.server.webflux.predicate.host.include-port` | `true`（两处 `getProperty(..., true)`） | 两侧 | 见 §2.8 |

---

## 3. 部署编排 / 脚本 / 前端变量（非 GATEWAY4J_*）

### 3.1 Compose / 容器层（`deploy/.env.example` → `docker-compose.yml`）

| 变量 | 默认值 | 生效位置 | 说明 |
|---|---|---|---|
| `POSTGRES_PASSWORD` | 无（`${VAR:?}` 必填） | postgres + 两侧 boot（映射为 `GATEWAY4J_DB_PASSWORD`） | 5 个 compose 强制变量之一；生成 `openssl rand -base64 24` |
| `POSTGRES_DB` / `POSTGRES_USER` | `gateway4j` / `gateway4j` | postgres 容器初始化 + `GATEWAY4J_DB_NAME` / `GATEWAY4J_DB_USERNAME` | 生产 `POSTGRES_USER` 不可为 `admin`（严格态拒启） |
| `GATEWAY_HOST_PORT` / `ADMIN_HOST_PORT` | `19300` / `19301` | 宿主端口映射（`:9300` / `:9301`，绑 `BIND_HOST_IP`） | 避开本机开发实例 9300/9301；deploy-smoke 会随机化 |
| `POSTGRES_HOST_PORT` | `19432` | 宿主映射 `:5432`（绑回环，供 psql/备份） | 远程改 `BIND_HOST_IP=0.0.0.0` 前想清楚（5432/6379 暴露是纯事故） |
| `PROMETHEUS_HOST_PORT` | `19090` | observability profile 的 prometheus 映射 `:9090` | |
| `BIND_HOST_IP` | `127.0.0.1` | 全部端口绑定网卡 | |
| `TZ` | `Asia/Shanghai` | 全部容器 | |
| `SPRING_PROFILES_ACTIVE` | 空 | admin/gateway | 与启动守卫无关（D5）；仅影响 logback（dev=仅控制台） |
| `JAVA_OPTS`（容器内） | `-XX:MaxRAMPercentage=75 -XX:+UseG1GC`（Dockerfile ENV） | JVM 参数 | compose 以 `ADMIN_JAVA_OPTS` / `GATEWAY_JAVA_OPTS` 覆盖（空=回退缺省） |
| `IMAGE_TAG` | `local` | 镜像 tag `gateway4j/admin:<tag>`、`gateway4j/gateway:<tag>` | 回滚用 |
| `GATEWAY4J_GATEWAY_URL` | compose 硬编码 `http://gateway:9300` | admin 容器 | `.env.example` 未列出也无需填 |

### 3.2 脚本变量

| 脚本 | 变量（默认值） |
|---|---|
| `scripts/deploy-smoke.sh` | `PROJECT`（`gw4j-smoke`）、`WAIT_TIMEOUT_S`（`300`）；脚本自建临时 .env（随机密钥/端口，含 `openssl rand` 生成 4 个密钥） |
| `scripts/soak.sh` | `DURATION_MIN`（120）、`INTERVAL_SEC`（60）、`REQUESTS_PER_ROUND`（100）、`SOAK_PATH`（`/api/order/1`）、`SOAK_ALLOW_ERRORS`（0）、`ADMIN_URL`（`http://127.0.0.1:9301`）、`GATEWAY_URL`（`http://127.0.0.1:9300`） |
| `scripts/bench/bench.sh` | `BENCH_DURATION`（60）、`ADMIN_PORT`（9301）、`GATEWAY_PORT`（9300）、`UPSTREAM_BASE`（`http://127.0.0.1:18093`）、`UPSTREAM_PORT`（18093）；均可用 CLI 参数覆盖 |

### 3.3 CI 注入对照（`.github/workflows/ci.yml` e2e job）

- 固定注入：`GATEWAY4J_DB_HOST=127.0.0.1`、`_PORT=5432`、`_NAME=gateway4j`、`_USERNAME=admin`、`_PASSWORD=gw4j-ci-local-only`、`GATEWAY4J_REDIS_HOST/PORT`、`GATEWAY4J_OPEN_API_APP_KEY=gateway4j-open`、`GATEWAY4J_ENV=default`、`GATEWAY4J_STARTUP_CHECK=auto`。
- 步骤内 `openssl` 随机生成（只进进程 env，不落 yml）：`GATEWAY4J_JWT_SECRET`、`GATEWAY4J_JWT_HASH_SALT`、`GATEWAY4J_OPEN_API_SECRET`、`GATEWAY4J_SHADOW_TOKEN`。
- **不设** `GATEWAY4J_GATEWAY_URL`（走 yml 缺省）。nightly 只给 PG service 容器设 `POSTGRES_DB/USER/PASSWORD`，无 GATEWAY4J_*（走 yml 开发缺省）。
- E2E 测试脚手架读取：`GW_PG_CONTAINER`（PG 容器名）、`GW_REPORT_DIR` / `GW_REPORT_SLUG`（报告目录）、`GW_VISUAL=1`（视觉回归 opt-in 门控）。

### 3.4 前端（gateway4j-admin-ui）

前端**没有任何 env / `.env*` 文件**，`src/` 无 `import.meta.env` / `VITE_*` 使用：

| 项 | 值 | 定义处 |
|---|---|---|
| dev 端口 | `9302` | `vite.config.ts` |
| dev 代理 | `/v1`、`/api/logs` → `http://localhost:9301` | `vite.config.ts` |
| 网关基址（调试台「复制为 curl」） | `http://localhost:9300` 硬编码（TS 常量，非 env） | `src/config/gateway.ts` |
| `GATEWAY4J_ADMIN_URL` | **不存在**（仅旧前端文档模板虚构的 env 名） | — |

---

## 4. 配置示例

### 4.1 本地开发（零环境变量）

```bash
# 前置：本机 PG17 + Redis7（或 docker 起两个容器，账号密码对齐 yml 开发缺省）
docker run -d --name gw4j-dev-pg    -e POSTGRES_USER=admin -e POSTGRES_PASSWORD=test@2026 -e POSTGRES_DB=gateway4j -p 5432:5432 postgres:17
docker run -d --name gw4j-dev-redis -p 6379:6379 redis:7

mvn clean package -DskipTests
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar     # Flyway 建库建表 + 种子数据
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar
```

- 默认连 `localhost:5432/gateway4j`（admin / test@2026）、Redis `localhost:6379`。
- `gateway4j.env=default` + `startup-check=auto` → 守卫宽松放行，开发缺省值合法。
- `gateway4j.monitor.prometheus-url` 裸跑缺省 `http://localhost:9090`：本地没起 Prometheus 时**每次访问时序接口先尝试连它、不可达才回退 Redis 快照平铺**（不是「未配置」）。
- `application-it.yml` 不参与默认启动。

### 4.2 Compose 生产形态

```bash
cd deploy && cp .env.example .env

# 必填 5 项（compose ${VAR:?} 硬校验，缺/空拒起栈）
openssl rand -base64 24   # → POSTGRES_PASSWORD
openssl rand -hex 32      # → GATEWAY4J_JWT_SECRET（≥32 字符）
openssl rand -hex 16      # → GATEWAY4J_JWT_HASH_SALT
openssl rand -hex 16      # → GATEWAY4J_OPEN_API_SECRET
openssl rand -hex 16      # → GATEWAY4J_SHADOW_TOKEN（两侧同值；禁用影子链路也请填强随机值，:? 不允许空）

# 建议覆盖：GATEWAY4J_ADMIN_USERNAME / GATEWAY4J_ADMIN_PASSWORD（明文或 BCrypt 哈希）
# 生产建议：GATEWAY4J_ENV=default（不用路由环境功能） + GATEWAY4J_STARTUP_CHECK=strict
# POSTGRES_USER 不得为 admin（严格态拒启）；GATEWAY4J_GATEWAY_URL 由 compose 固定注入，无需填

docker compose up -d --build          # 顺序硬约束在编排里：admin healthy（Flyway 完成）后 gateway 才起
docker compose --profile observability up -d prometheus   # 可选监控栈；此时 .env 设 GATEWAY4J_PROMETHEUS_URL=http://prometheus:9090
```

冒烟一键：`scripts/deploy-smoke.sh`（自动建临时 .env、随机密钥与端口、跑完即清）。

### 4.3 直接 jar / 自托管容器运行（生产 env 最小集）

```bash
export GATEWAY4J_DB_HOST=<pg-host> GATEWAY4J_DB_PORT=5432 GATEWAY4J_DB_NAME=gateway4j
export GATEWAY4J_DB_USERNAME=<非 admin 的账号> GATEWAY4J_DB_PASSWORD=<openssl rand -base64 24>
export GATEWAY4J_REDIS_HOST=<redis-host> GATEWAY4J_REDIS_PORT=6379
export GATEWAY4J_JWT_SECRET=<openssl rand -hex 32> GATEWAY4J_JWT_HASH_SALT=<openssl rand -hex 16>
export GATEWAY4J_OPEN_API_SECRET=<openssl rand -hex 16>
export GATEWAY4J_SHADOW_TOKEN=<openssl rand -hex 16>      # gateway 侧必设 4 键之一；两侧同值
export GATEWAY4J_ADMIN_USERNAME=<运维账号> GATEWAY4J_ADMIN_PASSWORD=<BCrypt 或强口令>
export GATEWAY4J_ENV=default GATEWAY4J_STARTUP_CHECK=strict
# 按需：GATEWAY4J_API_DOCS_ENABLED=false、GATEWAY4J_SWAGGER_UI_ENABLED=false
# 按需：GATEWAY4J_PROMETHEUS_URL=http://prometheus:9090（不设=尝试 localhost:9090 后回退快照）

java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar   # 先起（Flyway 只在这侧）
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar
```

- admin 侧被检键 6 个（含 JWT 两键）；gateway 侧 yml 无 access-token，守卫自动跳过 JWT 两键（被检 4 键）。
- `GATEWAY4J_OPEN_API_APP_KEY` 未设时两侧同为缺省 `gateway4j-open`，自洽；若覆盖必须两侧一致。
- 凭证轮换影响（全量登出/对接方协同/DB 同步改账号）见 [docs/operations/secret-rotation.md](../operations/secret-rotation.md)。

---

## 5. 附录 A：GATEWAY4J_* 环境变量完整清单（22 个）

核对口径：三份 application*.yml 全部 `${GATEWAY4J_*:...}` 占位去重 = 22；全仓 `git grep -o 'GATEWAY4J_[A-Z0-9_]*'` 无遗漏。分组：**敏感 6**、凭据标识 3、非敏感 13。

| # | 环境变量 | admin yml | gateway yml | 缺省值 | 分组 | compose 传递 | .env.example |
|---|---|---|---|---|---|---|---|
| 1 | `GATEWAY4J_ADMIN_PASSWORD` | L223 | — | `admin123` | 🔒 敏感 | 缺省 admin123 | 有（L35） |
| 2 | `GATEWAY4J_ADMIN_USERNAME` | L222 | — | `admin` | 凭据标识 | `${...:-admin}` | 有（L34） |
| 3 | `GATEWAY4J_API_DOCS_ENABLED` | L101 | — | `true` | 非敏感 | `${...:-true}` | 有（L83） |
| 4 | `GATEWAY4J_DB_HOST` | L132 | L111 | `localhost` | 非敏感 | 固定 `postgres` | 无（compose 固定） |
| 5 | `GATEWAY4J_DB_NAME` | L132 | L111 | `gateway4j` | 非敏感 | `${POSTGRES_DB}` | 无（`POSTGRES_DB`） |
| 6 | `GATEWAY4J_DB_PASSWORD` | L135 | L113 | `test@2026` | 🔒 敏感 | `${POSTGRES_PASSWORD:?}` | 无（`POSTGRES_PASSWORD` 必填） |
| 7 | `GATEWAY4J_DB_PORT` | L132 | L111 | `5432` | 非敏感 | 固定 `"5432"` | 无 |
| 8 | `GATEWAY4J_DB_USERNAME` | L133 | L112 | `admin` | 凭据标识（严格态拒 admin） | `${POSTGRES_USER}` | 无（`POSTGRES_USER`） |
| 9 | `GATEWAY4J_ENV` | L227 | L139 | `default` | 非敏感 | `${...:-default}` | 有（L55） |
| 10 | `GATEWAY4J_GATEWAY_URL` | L262 | — | `http://127.0.0.1:9300` | 非敏感 | 硬编码 `http://gateway:9300` | **无**（compose 固定，无需填） |
| 11 | `GATEWAY4J_JWT_HASH_SALT` | L162 | — | `gateway4j-dev-hash-salt` | 🔒 敏感 | `${...:?}` 必填 | 有（L43） |
| 12 | `GATEWAY4J_JWT_SECRET` | L161 | — | `gateway4j-dev-secret-key-0123456789abcdef0123456789` | 🔒 敏感 | `${...:?}` 必填 | 有（L41） |
| 13 | `GATEWAY4J_OPEN_API_APP_KEY` | L242 | L153 | `gateway4j-open` | 凭据标识 | `${...:-gateway4j-open}` | 有（L46） |
| 14 | `GATEWAY4J_OPEN_API_SECRET` | L244 | L154 | `dev-test-secret-key` | 🔒 敏感 | `${...:?}` 必填 | 有（L45） |
| 15 | `GATEWAY4J_PROMETHEUS_URL` | L250 | — | `http://localhost:9090` | 非敏感 | `${...:-}`（缺省空串） | 有（L77，空） |
| 16 | `GATEWAY4J_REDIS_HOST` | L22、L149 | L22、L126 | `localhost` | 非敏感 | 固定 `redis` | 无 |
| 17 | `GATEWAY4J_REDIS_PORT` | L23、L150 | L23、L127 | `6379` | 非敏感 | 固定 `"6379"` | 无 |
| 18 | `GATEWAY4J_SHADOW_TOKEN` | L259 | L160 | `local-debug-shadow` | 🔒 敏感 | `${...:?}` 必填 | 有（L50） |
| 19 | `GATEWAY4J_STARTUP_CHECK` | L278 | L171 | `auto` | 非敏感 | `${...:-auto}` | 有（L61） |
| 20 | `GATEWAY4J_SWAGGER_UI_ENABLED` | L104 | — | `false` | 非敏感 | `${...:-false}` | 有（L84） |
| 21 | `GATEWAY4J_TRACELOG_ENABLED` | L211 | — | `true` | 非敏感 | **无传递** | **无**（代码有占位而部署模板未开放） |
| 22 | `GATEWAY4J_TRACELOG_FALLBACK_DIR` | L214 | — | `./logs/tracelog-fallback` | 非敏感 | **无传递** | **无**（同上） |

**仅文档/注释出现、非真实 env**（勿照抄）：`GATEWAY4J_ADMIN_URL`（旧前端文档模板占位）、`GATEWAY4J_X`（单测注释）、`GATEWAY4J_DB_*` / `GATEWAY4J_OPEN_API_*`（compose 注释里的通配写法）。

---

## 6. 相关文档

- 部署顺序 / 升级 / 回滚 / 排障：[docs/operations/runbook.md](../operations/runbook.md)
- 密钥轮换语义与步骤：[docs/operations/secret-rotation.md](../operations/secret-rotation.md)
- 启动守卫决策：[ADR-011](../adr/ADR-011-startup-secret-fail-fast.md)；配置推送/水位/缓存：[ADR-004](../adr/ADR-004-redis-pubsub-config-push.md) / [ADR-020](../adr/ADR-020-config-watermark-semantics.md) / [ADR-021](../adr/ADR-021-config-cache-no-ttl.md)
- 插件位置模型（插件配置存 DB 的原因）：[ADR-023](../adr/ADR-023-plugin-placement-model.md)
- 环境变量模板与编排：[deploy/.env.example](../../deploy/.env.example) / [deploy/docker-compose.yml](../../deploy/docker-compose.yml)
