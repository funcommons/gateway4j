# gateway4j 凭证轮换说明（P2-9）

> 结论先行：framework4j accesstoken 为**单密钥实现（HS256 单 key），不支持双 key
> 过渡**。轮换 = 替换配置 + 重启 = **全量登出**（所有在线用户 access/refresh token 立即
> 失效，重新登录即可）。请把轮换安排在维护窗口。
>
> 版本注记（2026-11-10 订正）：gateway4j 现依赖 framework4j **v1.10.1**（根 pom
> `framework4j.version`）。本文原按 v1.2.1 陈述，经 v1.10.1 源码逐条复核，结论**不变**——
> v1.2.1 → v1.10.1 期间 accesstoken 无任何多 key / kid / 轮换宽限期能力落地
> （演进清单见 §2）。
>
> 口径基准（2026-12-18 订正）：凭证清单已对齐当前代码——管理台为 **YML 单管理员
> 账密**（`gateway4j.admin.username/password`，无数据库用户表），影子回放口令
> `GATEWAY4J_SHADOW_TOKEN` 纳入清单；StartupSecretGuard 行为按
> `gateway4j-engine/.../config/StartupSecretGuard.java` 实际实现陈述（§3.6）。

---

## 1. 凭证清单与影响面

| 凭证 | 配置项（生产以 env 注入） | 用途 | 轮换影响 |
|---|---|---|---|
| JWT 签名密钥 | `GATEWAY4J_JWT_SECRET`（≥32 字符） | accesstoken 的 HS256 签名/验签 | 换 key 后旧 token 验签失败（10202）→ **全量登出** |
| Redis Key 加盐 | `GATEWAY4J_JWT_HASH_SALT` | `TokenUtils.calculateKeyHash(keyValue, hashSalt)` 生成 token 里的 `hash` claim，即 Redis 元数据 key | 换盐后 token 的 hash 对不上 Redis → 10201 → **全量登出** |
| 数据库口令 | `GATEWAY4J_DB_PASSWORD`（compose 侧 `POSTGRES_PASSWORD`） | 管理库连接 | 轮换需同步改 DB 侧账号口令，重启 admin/gateway 生效（§3.3） |
| 数据库账号 | `GATEWAY4J_DB_USERNAME`（compose 侧 `POSTGRES_USER`） | 管理库连接账号 | 严格态下不得为 `admin`（StartupSecretGuard 拒启）；轮换需同步改 PG 账号（§3.3） |
| 开放 API 签名密钥 | `GATEWAY4J_OPEN_API_SECRET` | `/v1/open/**` HMAC 签名三方对接 | 需与对接方协同换；未同步则签名校验失败（10302）（§3.4） |
| 开放 API App Key | `GATEWAY4J_OPEN_API_APP_KEY`（admin/gateway 两侧同值） | 开放 API 签名的 appKey（凭据标识，非密钥） | 两侧不一致 → 签名校验失败；换值同样需与对接方协同（§3.4） |
| 管理台管理员口令 | `GATEWAY4J_ADMIN_PASSWORD`（`gateway4j.admin.password`） | 管理台登录（YML 单管理员，无数据库用户表）；支持明文或 BCrypt（`{bcrypt}` 前缀或 `$2a$/$2b$/$2y$`） | 改 env + 重启 admin；**StartupSecretGuard 不检查该键**——默认 `admin123` 不会触发拒启，生产必须自查改掉（§3.5） |
| 管理台管理员账号 | `GATEWAY4J_ADMIN_USERNAME`（`gateway4j.admin.username`） | 管理台登录账号（缺省 `admin`） | 改 env + 重启 admin；StartupSecretGuard 同样不检查（§3.5） |
| 影子回放口令 | `GATEWAY4J_SHADOW_TOKEN`（`gateway4j.debug.shadow-token`，admin/gateway 两侧同值） | 调试台影子回放的共享口令（`X-Gw4j-Shadow` 头）；置空 = 显式关闭影子识别 | 两侧**必须同值**，轮换 = admin 与 gateway 双侧重启；不影响业务流量与登录态（§3.2） |
| 导入包验签密钥（可选） | `gateway4j.import.signing-key` | 导入接口 `X-Package-Signature: sha256=<hex>` HMAC 验签（`ImportPackageGuard`） | **配置项存在但默认注释（admin yml `# signing-key: ""`），暂无环境变量入口**——启用/轮换需改 yml 并重启 admin（§3.7） |
| 出站黑名单（可选） | `gateway4j.security.blocked-cidrs` | 出站地址守卫黑名单（整体替换缺省，改后需重启） | **配置项存在但默认注释（两侧 yml 均注释行），暂无环境变量入口**（§3.7） |

> 管理面的 access-token 走 framework4j-accesstoken（JWT + Redis 双验）。签名校验先于
> Redis 查询（`TokenUtils.parseToken`），因此**换 secret-key 一定导致全量登出**，不存在
> "旧 key 只读"的过渡态。
>
> gateway4j 现配置即单 key：admin-boot `application.yml` 为
> `secret-key: ${GATEWAY4J_JWT_SECRET:…}` / `hash-salt: ${GATEWAY4J_JWT_HASH_SALT:…}`
> （env 缺省回退本地默认值，仅供本地栈兜底启动）。在该配置下轮换的实际行为 = 重启后
> `AccessTokenProperties.secretKey` 换为新值，全部存量 token 于 `parseToken` 验签处失败
> （10202），无需也无法做任何数据迁移；Redis 残留元数据等 TTL 自然过期。

## 2. 为什么做不到双 key 过渡

framework4j v1.10.1 源码事实（`framework4j-accesstoken`）：

- 验签入口 `TokenUtils.parseToken(token, secret)` 只收**一个** secret
  （util/TokenUtils.java:129）；
- `AccessTokenProperties` 只有一个 `secretKey` 字段（config/AccessTokenProperties.java:27-30，
  `@NotBlank` + `@Size(min = 32)`），无 `secretKeys` 列表、无 key id（kid）机制，无法对
  存量 token 按 key 分组验签；
- JWT header 固定 `{"alg":"HS256","typ":"JWT"}`（TokenUtils.java:43-44），payload claim
  固定为 iss/sub/type/nonce/hash/iat/exp/jti（+可选 family / 嵌套 claims，TokenUtils.java:94-108），
  **没有 key 版本位**，换 key 后无法区分"旧 key 签的"与"伪造的"；
- refresh token 与 access token 用**同一把** `secretKey` 验签
  （core/RefreshTokenService.java:187），换 key 连 refresh 一并失效——不存在
  "旧 access 失效、refresh 仍可续期"的中间态；
- 版本历史佐证（framework4j README 版本历史）：v1.2.1 → v1.10.1 期间 accesstoken 的变更
  为 v1.2.8 拦截器注册修复、v1.4.1 roles/anyRole 角色鉴权、v1.6.0 启动期 fail-fast 校验、
  v1.7.0/v1.8.0 claims 嵌入——均不涉及签名密钥体系。

> 易混淆点：`policies.<type>.key` 是 **claims 字段名**（决定 Redis 会话互斥维度），
> 不是签名密钥（v1.6.0 Issue #20 官方澄清，AccessTokenProperties.java 注释同）；
> 配置签名密钥只有 `framework4j.access-token.secret-key` 一个键。

要做"先双 key 校验、旧 key 下线"的平滑轮换，需要框架升级支持（kid / 多 key 验签），
当前版本明确做不到——**不要尝试在应用层包一层双 key 逻辑**：`parseToken` 与
`calculateKeyHash(keyValue, hashSalt)`（TokenUtils.java:209）均为单 key / 单 salt 体系
（token 里的 `hash` claim 由 hash-salt 推导、Redis 元数据 key 即按它寻址），绕过框架
拦截器自建验签会丢失 Redis 强一致校验链（key hash 寻址 → 会话元数据 → TokenContext）。

### 2.1 零登出轮换：当前版本无可配置项

v1.10.1 的 `framework4j.access-token.*` 配置面（enabled / secret-key / hash-salt /
expire-time / redis-name / path-patterns / exclude-path-patterns / policies /
embed-claims）中**不存在**多 key、kid 或轮换宽限期键——零登出轮换当前**配不出来**，
只能按 §3 做全量登出式轮换，或等框架侧提供 kid / 多 key 验签能力。

框架内确有双密钥宽限期实现，但在 **tenant 模块**（`tenant_secret_prev` 双版本列 +
`framework4j.tenant.secret.grace-hours`，默认 24h；针对租户 secret，并非 accesstoken
的 JWT 签名密钥），且 gateway4j 未依赖 framework4j-tenant（根 pom 无此模块），与
本主题无关，不可混用。

## 3. 标准轮换流程

### 3.1 JWT secret / hash-salt（全量登出式，5 分钟内完成）

1. **准备**：确认新 secret 满足 ≥32 字符；通知所有管理台用户即将重新登录。
2. **替换**：设置新环境变量（`GATEWAY4J_JWT_SECRET` / `GATEWAY4J_JWT_HASH_SALT`），
   不改 yml 里的默认值（默认值仅供本地栈兜底启动）。
3. **重启** admin-boot（单实例部署，重启窗口即不可用窗口）。
4. **验证**：
   - 旧 token 调任意业务接口 → 信封 10202/10201（登录已失效，符合预期）；
   - 重新登录成功、`X-Token-Expire-At` 正常。
5. **收尾**：旧 secret 从部署环境变量/密管系统删除；Redis 里残留的旧元数据 key
   （`{app}:accesstoken:*`、`refresh:family:*`）等 TTL 自然过期即可，无需手工清理。

> 只换 `hash-salt`、不换 `secret-key`（或反之）同样可行且效果等价（都是全量登出），
> 但既然都要登出一次，建议**两把一起换**。

### 3.2 影子回放口令 `GATEWAY4J_SHADOW_TOKEN`

1. 生成新值：`openssl rand -hex 16`。
2. **两侧同值替换**：admin 与 gateway 的 `gateway4j.debug.shadow-token` env 占位
   都来自同一个 env 名 `GATEWAY4J_SHADOW_TOKEN`（compose 里两服务注入同一变量，
   改 .env 一处即可），但两侧是两个进程——`docker compose up -d` 重建 admin +
   gateway 两个容器。
3. **验证**：调试台发起一次影子回放，确认 `X-Gw4j-Shadow` 通过；旧值回放请求被拒。
4. 注意：置空字符串 = 显式关闭影子识别（engine/admin 两侧空值时影子链路不启用），
   StartupSecretGuard 对空串视为显式关闭、不拒启；但 compose 的 `${VAR:?}` 不允许
   留空——要禁用请填一串无意义强随机值并保持两侧一致。轮换只影响调试台影子链路，
   不影响业务流量与登录态。

### 3.3 数据库口令 / 账号 `GATEWAY4J_DB_PASSWORD` / `GATEWAY4J_DB_USERNAME`

1. **先改 DB 侧账号**（否则重启后连不上库）：compose 形态改 postgres 容器账号 =
   进容器 `ALTER USER ... WITH PASSWORD '...'`（或重建容器 + 重建数据卷，会丢数据，
   谨慎）；账号名轮换还需 `CREATE ROLE`/`ALTER ROLE RENAME` 并迁移属主，通常只换口令。
2. **再改 env**：compose 侧 `POSTGRES_PASSWORD`（经 `${POSTGRES_PASSWORD:?}` 同时注入
   postgres 容器与 admin/gateway 的 `GATEWAY4J_DB_PASSWORD`）；直接跑 jar 的形态改
   `GATEWAY4J_DB_PASSWORD` / `GATEWAY4J_DB_USERNAME`。
3. **重启 admin + gateway**（无凭据热更新；重启窗口即不可用窗口）。
4. **验证**：两服务 health UP、`GET /v1/config/sync-status` in_sync。
5. 账号名注意：`GATEWAY4J_DB_USERNAME` 是 StartupSecretGuard 严格态被检键——
   严格态下等于 `admin` 直接拒启；本地/CI 的 `admin` 账号只适用于宽松态
   （`GATEWAY4J_ENV=default` + `STARTUP_CHECK=auto`）。

### 3.4 开放 API 密钥 `GATEWAY4J_OPEN_API_SECRET` / App Key `GATEWAY4J_OPEN_API_APP_KEY`

1. **协同**：先与对接方约定切换窗口（签名 HMAC 双方共用 secret；appKey 是身份
   标识，换值需对接方同步改请求参数）。
2. **两侧同值替换**：admin 与 gateway 的 `gateway4j.open-api.app-secret` /
   `app-key` 占位来自同名 env（compose 注入同一变量），两侧必须一致。
3. **重启 admin + gateway**。
4. **验证**：用新 secret 重新签名调一次 `/v1/open/**`；旧 secret 调用返回 10302。
5. StartupSecretGuard 严格态检查 `GATEWAY4J_OPEN_API_SECRET`（默认弱值拒启）；
   appKey 是凭据标识、不在被检清单。

### 3.5 管理台管理员账密 `GATEWAY4J_ADMIN_PASSWORD` / `GATEWAY4J_ADMIN_USERNAME`

1. **生成**：明文口令 `openssl rand -base64 24`；或存 BCrypt 哈希
   （`{bcrypt}` 前缀或 `$2a$/$2b$/$2y$` 开头的 60 位哈希，`AuthService` 自动识别）——
   env 里放哈希、明文不留痕是推荐形态。
2. **替换 env**：`GATEWAY4J_ADMIN_PASSWORD`（与 `GATEWAY4J_ADMIN_USERNAME`，缺省
   `admin`/`admin123`）。
3. **重启 admin**（YML 单管理员无数据库用户表，无别的落点；gateway 不用动）。
4. **验证**：旧口令登录失败、新口令登录成功。
5. **诚实声明**：StartupSecretGuard **不检查** `GATEWAY4J_ADMIN_PASSWORD` /
   `GATEWAY4J_ADMIN_USERNAME`（被检 6 键见 §3.6）——默认 `admin123` 不会触发拒启。
   生产环境**必须**把这两个值改掉，这道闸在流程纪律，不在启动守卫。

### 3.6 StartupSecretGuard 实际行为（轮换前必读）

- **判定输入**：`GATEWAY4J_ENV`（`gateway4j.env`）与三态开关
  `GATEWAY4J_STARTUP_CHECK`（`gateway4j.security.startup-check`：`auto|strict|off`，
  缺省 `auto`；非法值 WARN 按 auto）。**不读 Spring profile**。
- **宽松放行**：`GATEWAY4J_ENV ∈ {dev, default, local, test}` 且开关为 `auto` 时不做
  严检——`.env.example` 的占位默认值原样拷贝**不会**导致拒启。
- **严格态被检 6 键**（`GATEWAY4J_ENV` 非宽松集合，或开关 = `strict`）：
  `GATEWAY4J_DB_PASSWORD`、`GATEWAY4J_DB_USERNAME`（禁止 `admin`）、
  `GATEWAY4J_JWT_SECRET`、`GATEWAY4J_JWT_HASH_SALT`、`GATEWAY4J_OPEN_API_SECRET`、
  `GATEWAY4J_SHADOW_TOKEN`。JWT 两键只在 admin 侧有对应属性，gateway 侧自动跳过；
  检出默认/弱值 → **拒启并列出键名**（不带值）。空串的 shadow-token 视为显式关闭、
  不拒。`GATEWAY4J_ADMIN_PASSWORD/USERNAME` **不在被检清单**（§3.5）。
- 拒启提示里的生成命令口径见 `docs/operations/runbook.md` §2。

### 3.7 无环境变量入口的配置项（现状如实）

- `gateway4j.import.signing-key`（导入包 HMAC 验签密钥）：admin yml 中为**注释行**
  （`# signing-key: ""`），无 `${GATEWAY4J_*}` 占位，.env.example / compose 也没有
  条目——启用或轮换需**改 yml 并重启 admin**。配置后导入接口强制校验
  `X-Package-Signature: sha256=<hex>`；保持空（缺省）= WARN once 的诚实降级
  （不验签，靠 ADR-006 的导入包严格校验兜底）。属敏感值，启用后应纳入轮换清单。
- `gateway4j.security.blocked-cidrs`（出站地址守卫黑名单）：两侧 yml 中均为**注释行**，
  无环境变量占位——改黑名单需改 yml 并重启两侧（配置即整体替换缺省私网/链路本地
  黑名单，见 ADR-008）。
- 两项的现状口径：**配置项存在但默认注释、暂无环境变量入口**；若要生产常态化使用，
  需先立项补 env 占位与 .env.example / compose 条目。

## 4. 部分失效替代方案（不改 key 的"定点登出"）

如果目的只是让**某些用户**下线（而非全站换钥），不需要动 secret：

- 单用户踢下线：`AccessTokenGenerator.revokeByUser(tokenType, uid)`（管理面可包装成
  管理端点，按需实现）；
- 单 token 注销：`AccessTokenGenerator.revokeToken(token)`；
- 全部 refresh 家族作废：清 Redis `refresh:family:{app}:*` + `refresh:revoked:{app}:*`。

## 5. 与 gateway4j 数据面的关系

数据面（gateway4j-gateway-boot, 9300）不消费 accesstoken——它只做路由转发与插件链，
主配置（gateway4j-gateway-boot/src/main/resources/application.yml）未配置
`framework4j.access-token`（仅历史测试资源 application-it.yml 为测试注入了
access-token，不参与生产启动）。**JWT 轮换只影响管理台（gateway4j-admin-boot, 9301）
的登录态**，网关侧无需同步、不影响在途业务流量。例外：§3.2 / §3.3 / §3.4 三类
（shadow-token / DB 凭据 / open-api 对）两侧共用，需要 admin 与 gateway 一并重启。
