# 快速开始（quickstart.md）

> 事实基准：2026-12-18 对照 `CLAUDE.md` 构建命令、`deploy/docker-compose.yml` / `.env.example`、
> 两侧 `application.yml` 缺省、`RouteController` / `AuthController` 端点、`V1.0.0` / `V1.1.0`
> 迁移读码核实。命令均可直接复制；生产部署/升级/回滚请转 [docs/operations/runbook.md](../operations/runbook.md)。

10 分钟目标：跑起完整栈 → 登录管理台 → 建一条可生效的「分发 → 后置」路由 → 从网关 curl 验证。

---

## 0. 前置条件

| 组件 | 要求 | 用途 |
|---|---|---|
| Docker | 能跑 `postgres:17`、`redis:7` | 数据库 / Redis（PG 16+ 均可） |
| JDK | 17 | 后端构建与运行 |
| Maven | 3.8+ | 后端构建（`mvn clean package -DskipTests`） |
| Node.js | 22（CI 口径） | 管理台前端 dev / build |

端口约定（本机裸跑 / 前端 dev 用默认段；compose 宿主映射用 19xxx 段避开冲突）：

| 服务 | 裸跑端口 | compose 宿主端口 |
|---|---|---|
| 网关数据面 gateway-boot（Netty/Reactive） | `9300` | `19300` |
| 管理后台 admin-boot（Servlet/Tomcat，含 Flyway） | `9301` | `19301` |
| 管理台前端（Vite dev，proxy → 9301） | `9302` | 无（compose 不含前端服务，见路径 A 注） |
| PostgreSQL | `5432` | `19432`（仅绑回环） |
| Prometheus（可选 observability profile） | `9090` | `19090` |

---

## 1. 三条启动路径（任选其一）

### 路径 A：Docker Compose 完整栈（无源码，最快）

```bash
cd deploy
cp .env.example .env
# 必填 5 个变量（compose ${VAR:?} 硬校验，缺/空直接拒起栈）：
#   POSTGRES_PASSWORD          ← openssl rand -base64 24
#   GATEWAY4J_JWT_SECRET       ← openssl rand -hex 32
#   GATEWAY4J_JWT_HASH_SALT    ← openssl rand -hex 16
#   GATEWAY4J_OPEN_API_SECRET  ← openssl rand -hex 16
#   GATEWAY4J_SHADOW_TOKEN     ← openssl rand -hex 16
docker compose up -d --build
```

- 编排内已写死部署顺序硬约束：**admin healthy（Flyway 迁移完成 + health UP）之后 gateway 才启动**（[ADR-012](../adr/ADR-012-deploy-order-admin-first.md)）。
- 起完后：网关 `http://localhost:19300`、管理 API `http://localhost:19301`；可选监控栈 `docker compose --profile observability up -d prometheus`（`http://localhost:19090`，同时在 `.env` 设 `GATEWAY4J_PROMETHEUS_URL=http://prometheus:9090`）。
- **compose 不含前端服务**。要图形界面，另起前端 dev（见路径 B 第 4 步）：Vite 代理 `/v1`、`/api/logs` → `http://localhost:9301`，而 compose 的 admin 宿主端口恰好是 `19301`，直接可用。
- 冒烟一键（自动建临时 .env、随机密钥与随机端口、跑完即清）：`scripts/deploy-smoke.sh`。

### 路径 B：源码构建本地跑（开发推荐）

```bash
# 1) 起依赖容器（账号密码对齐 application.yml 开发缺省，零环境变量即可跑）
docker run -d --name gw4j-dev-pg    -e POSTGRES_USER=admin -e POSTGRES_PASSWORD=test@2026 -e POSTGRES_DB=gateway4j -p 5432:5432 postgres:17
docker run -d --name gw4j-dev-redis -p 6379:6379 redis:7

# 2) 构建（本地构建必须 clean：压扁迁移后旧迁移文件残留 jar 会在空库首启时炸）
mvn clean package -DskipTests

# 3) 先起 admin-boot（Flyway 只在这侧；它建库表 + 写种子数据），等 health UP
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar

# 4) 再起 gateway-boot（表不存在时数据面首次装载会直接退出——顺序不能反）
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar

# 5) 前端（可选，图形界面）
cd gateway4j-admin-ui && npm install && npm run dev    # http://localhost:9302
```

零环境变量时的生效缺省：DB `localhost:5432/gateway4j`（admin / test@2026）、Redis `localhost:6379`、`GATEWAY4J_ENV=default` + `GATEWAY4J_STARTUP_CHECK=auto`（启动密钥守卫宽松放行）。完整配置见 [docs/reference/configuration.md](../reference/configuration.md)。

### 路径 C：已有产物直接跑（jar / 镜像）

拿现成 fat jar（或 `gateway4j/admin:<tag>`、`gateway4j/gateway:<tag>` 镜像）时，不经过 compose，直接注入生产最小环境变量运行。必设清单、生成命令与启动守卫规则见 [docs/reference/configuration.md](../reference/configuration.md) §4.3。要点：

- 先起 admin（Flyway）、后起 gateway；
- `GATEWAY4J_STARTUP_CHECK=strict` + `GATEWAY4J_DB_USERNAME` 不得为 `admin`；
- `GATEWAY4J_SHADOW_TOKEN` 两侧同值；`GATEWAY4J_OPEN_API_APP_KEY` 两侧一致。

---

## 2. 首次登录

- 默认账号 `admin` / 密码 `admin123`（`GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD`，支持明文或 BCrypt 哈希；无数据库用户表，改账号 = 改环境变量 + 重启）。
- 登录接口限流 **10 次/min/IP**（`@RateLimit` 在 `POST /v1/auth/login`），连试会 429，等窗口恢复。
- API 登录示例（响应为 ApiResponse 信封，token 在 `data` 内）：

```bash
curl -s -X POST http://localhost:9301/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}'
# → {"success":true,"data":{"access_token":"...","refresh_token":"...","expires_in":7200,...},"trace_id":"..."}
```

生产环境务必改掉 `admin123`（BCrypt 更佳）；启动守卫**不检查** admin 密码强度（只查 DB 用户名 ≠ admin 等 6 键，见 [configuration.md](../reference/configuration.md) §2.4），别指望它兜底。

---

## 3. 建第一条路由

模型一句话：**分发路由（DISPATCH）** 按条件把请求分给 **后置路由（BACKEND，指向真实上游）**；拓扑连线 = 分发条件（`gw_route_condition`），树形嵌套靠 `parent_route_id`。新建子路由后必须在父分发上挂一条条件（连线），否则流量进不来。

### 方式一：管理界面（拓扑页）

1. 登录后进「路由拓扑」页。
2. 新建一个 **DISPATCH** 节点（如 path `/demo/**`）。
3. 在它下面新建 **BACKEND** 节点（如上游 `http://localhost:9009`），拖线/建条件连到分发节点（条件如 `PATH PREFIX /demo/v1`）。
4. 分别对两个节点执行「发布」（DRAFT → PUBLISHED，发布即触发数据面热更新）。

### 方式二：API（curl）

```bash
TOKEN=<上一步的 access_token>
H="Authorization: Bearer $TOKEN"

# 1) 父：分发路由
DISPATCH_ID=$(curl -s -X POST http://localhost:9301/v1/routes -H "$H" -H 'Content-Type: application/json' \
  -d '{"routeType":"DISPATCH","path":"/demo/**"}' \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["id"])')

# 2) 子：后置路由（parentRouteId 只管树嵌套）
BACKEND_ID=$(curl -s -X POST http://localhost:9301/v1/routes -H "$H" -H 'Content-Type: application/json' \
  -d "{\"routeType\":\"BACKEND\",\"path\":\"/demo/**\",\"upstreamUrl\":\"http://localhost:9009\",\"parentRouteId\":$DISPATCH_ID}" \
  | python3 -c 'import sys,json;print(json.load(sys.stdin)["data"]["id"])')
# 注：雪花 ID 在 JSON 里是字符串，shell 变量按文本处理即可（别转 Number）

# 3) 在父分发上挂条件（拓扑连线）
curl -s -X POST http://localhost:9301/v1/routes/$DISPATCH_ID/conditions -H "$H" -H 'Content-Type: application/json' \
  -d "{\"targetRouteId\":$BACKEND_ID,\"conditionType\":\"PATH\",\"operator\":\"PREFIX\",\"conditionValue\":\"/demo/v1\",\"priority\":1}"

# 4) 发布（两侧都要；发布触发网关数据面热更新，秒级生效）
curl -s -X POST http://localhost:9301/v1/routes/$DISPATCH_ID/publish -H "$H" -d '{}' -H 'Content-Type: application/json'
curl -s -X POST http://localhost:9301/v1/routes/$BACKEND_ID/publish -H "$H" -d '{}' -H 'Content-Type: application/json'
```

字段速查（完整契约见 [docs/reference/api-contract.md](../reference/api-contract.md)）：

- `routeType`：`DISPATCH` / `BACKEND`；`path` 须以 `/` 开头；`upstreamUrl` 须 `http(s)://`（BACKEND 必填，且进出站黑名单校验）。
- 条件 `conditionType`：`PATH / HEADER / QUERY / METHOD / COOKIE / REMOTE_ADDR / WEIGHT`；`operator`：`EQ / NE / PREFIX / REGEX / IN / EXISTS`。
- 写接口携带 `Idempotency-Key` 头可幂等重试；PATCH 更新可带 `expectedVersion` 做乐观锁。
- 种子数据（`V1.1.0`）自带一套 PUBLISHED 演示树（域名 → 路径 → 服务），可直接改造，不必从零建。

---

## 4. 验证

```bash
# 健康端点（无需 token）
curl http://localhost:9301/actuator/health     # 管理面 → {"status":"UP",...}
curl http://localhost:9300/actuator/health     # 数据面

# 经网关打刚建的路径（先随便起个上游占住 9009）
python3 -m http.server 9009 &                  # 临时假上游
curl -i http://localhost:9300/demo/v1/hello    # 应命中路由 → 200（假上游目录页）
# 反之，上游不存在时网关返回统一错误信封（拒连/超时 → 502/50200 或 504/50400）——
# 也证明请求确实进了网关并被路由决策接住

# 管理面监控（需 token）
curl -s http://localhost:9301/v1/monitor/routes/status -H "$H"
```

发布后等 1-2 秒即可（Redis pub/sub 推送秒级生效；60s 指纹轮询与 5min 巡检只是兜底，见 [ADR-004](../adr/ADR-004-redis-pubsub-config-push.md) / [ADR-020](../adr/ADR-020-config-watermark-semantics.md)）。

---

## 5. 常见问题

| 症状 | 原因与处理 |
|---|---|
| `Port 9300/9301/9302 already in use` | 端口冲突。裸跑可用 `--server.port=<p>` 或环境变量 `SERVER_PORT`（relaxed binding，改端口不会与 Dockerfile HEALTHCHECK 脱节）；compose 用 19xxx 段避开本机开发实例。 |
| gateway 起来即退出（表不存在） | 启动顺序反了：**必须 admin 先起**（Flyway 只在 admin-boot，数据面首启 `loadAllConfig()` 无兜底）。compose 已用 `depends_on: service_healthy` 写死；手工跑请等 `/actuator/health` UP。 |
| 老库报 Flyway 迁移对不上 | 迁移链已压扁：现在只有 `V1.0.0__init_schema.sql` + `V1.1.0__seed_demo_data.sql` 两个文件。旧文档写的 V1.8/V1.9/V1.10 或「19 个迁移」已过期；旧链建的老库请**清库重建**（见 §6），不做升级。 |
| 管理台改了配置，网关延迟才生效 | Redis 不可用时 pub/sub 推送失效，退化为 **60s 指纹轮询兜底**（最长 ~60s 延迟）+ 5min 一致性巡检自愈。检查 Redis 连通性；恢复后推送即恢复。配置缓存无 TTL，空闲不会静默丢配置（[ADR-021](../adr/ADR-021-config-cache-no-ttl.md)）。 |
| 全站请求被 302 到钉钉登录 | 钉钉认证插件（seed 行已 `DISABLED`）被启用且配置为空时，若进了共享段会拦全部请求。新装环境保持该插件禁用；确需钉钉 SSO，先填全配置、只在目标路由段挂载，并先用「模拟转发」验证。 |
| 登录一直 429 | 登录限流 10 次/min/IP，等窗口恢复；不要把自动化探针打到登录接口。 |
| 拒启并打印「启动密钥守卫」 | 严格态检到开发缺省/弱密钥，或 `GATEWAY4J_DB_USERNAME=admin`。按拒启消息里的键名补强随机值（`GATEWAY4J_SHADOW_TOKEN` 置空=显式关闭影子链路，其余键不能空）；临时排障可 `GATEWAY4J_STARTUP_CHECK=off`，用完记得改回。 |

---

## 6. 重置环境

```bash
# Compose 形态：连数据卷一起删（危险：配置、路由、快照全部清空）
docker compose -p gateway4j down -v

# 本地形态：清库重建（Flyway 在 admin-boot 下次启动时重新建库表 + 写种子）
docker rm -f gw4j-dev-pg && \
docker run -d --name gw4j-dev-pg -e POSTGRES_USER=admin -e POSTGRES_PASSWORD=test@2026 \
  -e POSTGRES_DB=gateway4j -p 5432:5432 postgres:17
# 然后按路径 B 第 3 步重启 admin-boot
```

重建后得到全新基线：Flyway 两文件迁移 + V1.1.0 演示路由树 + 内置插件行（钉钉认证 DISABLED）。

---

## 7. 下一步阅读

- 配置参考（环境变量/守卫/热更新）：[docs/reference/configuration.md](../reference/configuration.md)
- 术语表（分发/后置/插件链/水位/指纹……）：[docs/glossary.md](../glossary.md)
- 插件开发：[docs/reference/plugin-development.md](../reference/plugin-development.md)
- 生产部署 / 升级 / 回滚 / 排障：[docs/operations/runbook.md](../operations/runbook.md)
- API 契约：[docs/reference/api-contract.md](../reference/api-contract.md)
