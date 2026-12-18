# RUNBOOK — gateway4j 运维手册

> 事实基准：2026-12-18 读码核实（两侧 application.yml / 引擎 / 管理端源码 / Flyway 迁移）。
> 配套资产：`deploy/`（Dockerfile ×2、docker-compose.yml、.env.example、prometheus.yml、
> prometheus.local.yml）、`deploy/README.md`、`scripts/deploy-smoke.sh`、`scripts/bench/`、
> `scripts/soak.sh`（总览见 `scripts/README.md`）、`docs/operations/alerts/`、
> `docs/operations/secret-rotation.md`、`docs/operations/performance.md`。

---

## 1. 部署顺序硬约束：admin 必须先于 gateway 起

**为什么**：全部 Flyway 迁移（压扁基线 = `V1.0.0__init_schema.sql` +
`V1.1.0__seed_demo_data.sql` 两个文件）只在 admin-boot（`spring.flyway` 仅配在
`gateway4j-admin-boot/src/main/resources/application.yml`）。gateway 启动期第一次
`ConfigService.loadAllConfig()`（ServerAutoConfiguration 的 ApplicationRunner）**没有
try/catch**——`gw_route` 不存在时 `BadSqlGrammarException` 直接炸上下文，JVM 非零退出。

- 容器编排已把顺序写死：`deploy/docker-compose.yml` 里
  `gateway.depends_on: {admin: {condition: service_healthy}}`（admin 的
  HEALTHCHECK = actuator health，Flyway 跑完 + Tomcat 起来才 healthy）。
- **可执行证明**：`scripts/deploy-smoke.sh --mode=order-check` —— 只起
  postgres + redis + gateway（`--no-deps`，redis 必须在场：gateway 会先死在
  Redis 连接上，表缺失雷轮不到触发），断言 gateway 以非零退出且日志含
  「表不存在 / Flyway / 迁移」类提示。
- **Redis 注意**：Redisson（framework4j-redis 传递引入）读 `spring.data.redis.*`。
  两侧 application.yml 已配好占位
  `spring.data.redis.host: ${GATEWAY4J_REDIS_HOST:localhost}` /
  `port: ${GATEWAY4J_REDIS_PORT:6379}`，与 `framework4j.redis.*` 同源——
  只要 `GATEWAY4J_REDIS_HOST/PORT` 注入到位两边同时生效；历史上 compose 注入
  `SPRING_DATA_REDIS_HOST/PORT` 顶 Redisson 的 workaround 已移除，无需再做。
- 违例后果与恢复：gateway 会启动失败退出（compose `restart: unless-stopped`
  会反复重试直到 admin 健康后自愈）；若用手工 `docker run` 顺序起错，先起 admin
  等 healthy 再起 gateway 即可。

### 1.1 迁移压扁基线（2026-12-14 起）

历史迁移 `V1.0.0–V1.10.0`（22 个）已在 `2f31b12` 压扁删除，当前迁移目录只有两个文件：

- `V1.0.0__init_schema.sql`：全部表结构（13 张父表，含 `gw_ui_layout` /
  `gw_import_snapshot` / `audit_log`，均不再有独立迁移）+ 9 个内置插件种子行 +
  9 条共享段绑定（`gw_route_plugin_binding.route_id IS NULL`）。
- `V1.1.0__seed_demo_data.sql`：四层拓扑演示数据（域名 → 路径/条件 → 服务）+
  1 条路由段绑定（-201 挂限流）+ 启用 logging / tracing。

**新部署只执行这两个文件**；不存在任何「先升级 admin 跑 V1.8.0 / V1.9.0 /
V1.10.0」的升级窗口——S23 单链化、S24 位置模型、S27 UI 布局表的分步升级步骤
只对历史旧链升级有意义，已随压扁作废。旧库（从旧迁移链升上来的）
`flyway_schema_history` 已记录版本保持不动（Flyway 前进式，不回放压扁后的新链）。

**种子基线核对口径**（空库执行 V1.0.0 + V1.1.0 后）：

| 维度 | 数量 | 说明 |
|---|---|---|
| 路由 | 10（PUBLISHED 7 / DRAFT 3） | 域名 2 + 路径 4 + 服务 4；「7 路由」口径 = PUBLISHED 数 |
| 插件 | 9 | security / cache / rate-limiter / sharing / logging / tracing / dingtalk / watermark / metrics |
| 绑定 | 10 | 共享段 9（route_id IS NULL）+ 路由段 1（-201 → rate-limiter） |
| 连线（gw_route_condition） | 8 | 拓扑连线，见 `docs/architecture/database.md` |

单链模型（ADR-022 / ADR-023）在新链上直接成立：`gw_plugin` 无 `plugin_phase` /
`scope` 列，成对 `-post` 行已合并（种子全局观测插件只有 `metrics` 一个）；
插件「全局 / 路由级」判别看 `gw_route_plugin_binding.route_id` 是否为 NULL。
`PLUGIN_SCOPE` 字典与 `PluginScope` 枚举已删除——旧脚本查该 dict_code 返回
`10400`，依赖它的报表需要改。

原升级注意中**仍然有效**的行为事实（与迁移压扁无关，沿用至今）：

- 启用 `cache` 插件前确认：顺序已排在鉴权之后；默认只缓存 GET / 200；缓存 key
  默认带凭据（`Authorization` / `Cookie`）；响应带 `Set-Cookie` 或
  `Cache-Control: no-store|no-cache|private` 不缓存。
- `retry` 只对无体请求生效（带 POST/PUT 请求体的请求不重试，对齐 SCG Retry 默认）。
- 排障提示：日志里的 `[POST]` 行来自合并后的 logging 插件（单链一条，请求首尾各
  一行）——看到成对 `[PRE]` + `[POST]` 属正常，别当成两行插件；网关
  `Config loaded` 日志行带 `sharedChain=N`（共享段位置数），排查「为什么全局插件
  没跑这条路由」先看该路由路由段是否放了同名定义。
- 回滚与共享段：快照版本 1.2 带顶层 `shared_chain`——**只有带 `shared_chain` 的新
  快照**回滚才整体替换共享段；旧快照（1.1 及以前）回滚只重建路由与路由段绑定，
  共享段保持现状不动（详见 §3.1）。

## 2. 凭证清单与轮换（全量登出语义）

凭证清单、用途与轮换影响面以 `docs/operations/secret-rotation.md` 为唯一事实源。
运维速查：

| 凭证 | env | 生成 | 轮换影响 |
|---|---|---|---|
| DB 口令 | `GATEWAY4J_DB_PASSWORD`（compose 侧 `POSTGRES_PASSWORD`） | `openssl rand -base64 24` | 同步改 PG 账号 + 重启 admin/gateway |
| DB 账号 | `GATEWAY4J_DB_USERNAME`（compose 侧 `POSTGRES_USER`） | —（业务命名） | 严格态禁止 `admin`；轮换需同步改 PG 账号 |
| JWT 签名密钥 | `GATEWAY4J_JWT_SECRET`（≥32 字符） | `openssl rand -hex 32` | **全量登出**（10202），数据面不受影响 |
| Redis key 加盐 | `GATEWAY4J_JWT_HASH_SALT` | `openssl rand -hex 16` | **全量登出**（10201） |
| 开放 API 签名密钥 | `GATEWAY4J_OPEN_API_SECRET` | `openssl rand -hex 16` | 需与对接方协同换，未同步 → 10302 |
| 开放 API App Key | `GATEWAY4J_OPEN_API_APP_KEY`（两侧同值） | —（标识，非密钥） | 两侧不一致 → 签名校验失败 |
| 管理台管理员口令 | `GATEWAY4J_ADMIN_PASSWORD`（明文或 BCrypt） | `openssl rand -base64 24` 或 BCrypt 串 | 改 env + 重启 admin；**StartupSecretGuard 不检查该键**，弱口令不拒启，生产必须自查 |
| 管理台管理员账号 | `GATEWAY4J_ADMIN_USERNAME` | —（缺省 `admin`） | 改 env + 重启 admin |
| 影子回放口令 | `GATEWAY4J_SHADOW_TOKEN`（两侧同值） | `openssl rand -hex 16` | 两侧同值重启；只影响调试台影子链路 |

- **轮换 = 全量登出**：framework4j accesstoken 是 HS256 单 key、无 kid/双 key
  过渡，换 secret（或 salt）后所有在线用户 access/refresh 立即失效，重新登录即可；
  安排在维护窗口，两把一起换（详见 secret-rotation §2/§3）。
- **没有热更新**：任何凭证轮换都要重启对应进程；compose 下 `docker compose up -d`
  （改 .env 后）重建容器。
- **启动密钥守卫（StartupSecretGuard）口径**（重要，勿按旧文档理解）：
  - 判定输入是 `GATEWAY4J_ENV`（`gateway4j.env`）与三态开关
    `GATEWAY4J_STARTUP_CHECK`（`gateway4j.security.startup-check`：`auto|strict|off`），
    **不读 Spring profile**；
  - 缺省 `GATEWAY4J_ENV=default` + `auto` = **宽松放行**——`.env.example` 里的
    占位默认值原样拷贝**不会**触发拒启；
  - 只有 `GATEWAY4J_ENV` 不在宽松集合（`dev/default/local/test`）或显式设
    `strict` 时才严检 6 个键（DB 口令 / DB 账号≠admin / JWT secret / JWT 加盐 /
    open-api secret / shadow token），检出默认/弱值**拒启并列出键名**；
  - 生产不用路由环境功能时的推荐形态：`GATEWAY4J_ENV=default` +
    `GATEWAY4J_STARTUP_CHECK=strict`；
  - compose 对 5 个密钥变量用 `${VAR:?}` 硬校验（缺/空直接拒起栈）——拦
    「忘填」的是这道闸，不是启动守卫。

## 3. 回滚

### 3.1 应用层（配置/路由）——有工具链

- 路由/插件导入与发布都落版本快照（`gw_import_snapshot`，V1.0.0 内联建表）；
  回滚入口 `POST /v1/routes/import/rollback`（先 `dry_run:true` 看差异，
  真回滚必须带 `confirm_snapshot_id`，限额 2/min/IP）。
- **回滚管辖范围 = 路由 + 路由段**（ADR-023）：旧快照回滚**不动共享段位置**；
  只有带 `shared_chain` 的 1.2 快照才整体替换共享段——详见 §1.1。
- 配置错误发布后的快速止血 = 回滚快照 → Redis pub/sub 推送 → gateway 秒级重载。
- 应用镜像回滚：`IMAGE_TAG` 指回上一个镜像 tag（`deploy/.env.example` 的
  `IMAGE_TAG`），`docker compose up -d` 重建。fat jar 回滚不会动 DB schema
  （Flyway 前进式；降级老镜像遇到新表只多不少，可正常运行）。

### 3.2 数据库级备份——**当前没有备份脚本（现状如实）**

仓库内不存在任何 `pg_dump` / 快照自动化。建议的最小备份动作（手工或自建 cron）：

```bash
cd deploy
# 全量逻辑备份（自定义压缩格式，可用 pg_restore 恢复）
docker compose exec -T postgres \
  pg_dump -U "${POSTGRES_USER:-gateway4j}" -d "${POSTGRES_DB:-gateway4j}" -Fc \
  > "/tmp/gw4j-db-$(date +%Y%m%d-%H%M%S).dump"
# 恢复（到同名空库）
docker compose exec -T postgres pg_restore -U "${POSTGRES_USER:-gateway4j}" \
  -d "${POSTGRES_DB:-gateway4j}" --clean --if-exists < /tmp/gw4j-db-<ts>.dump
```

> 恢复是整库操作（会清掉现库），务必在维护窗口做；备份文件含全部业务数据，
> 按敏感数据对待。`POSTGRES_HOST_PORT`（缺省 19432，仅绑 127.0.0.1）也可供宿主
> 侧 psql/pg_dump 使用。

## 4. 扩容与多实例语义

- **配置可收敛**：多 gateway 实例共用 DB + Redis，配置主通道是 Redis pub/sub
  `gateway4j:config:changed`（推送），兜底是 60s 指纹轮询（`gateway4j.config.poll-interval-ms`，
  部署在 gateway 侧 yml）。任一实例配置变更后全体收敛（指纹一致 = in_sync）。
- **指标快照与配置水位均为 per-instance**（S19-B4 已落地）：
  - 指标快照 Redis HASH `gateway4j:metrics:routes`：field = `<path>#<instanceId>`，
    每实例各写各的 field，不再整键覆盖；读侧（MetricsSnapshotReader）按
    `#` 后缀去重合并出聚合视图——多 gateway 下大盘流量**不会**互相吞。
  - 配置水位 Redis HASH `gateway4j:config:sync`：field = instanceId，每实例一段
    JSON（`version`/`fingerprint`/`updated_at`，TTL 120s、30s 心跳）；
    `ConfigSyncStatusService` 聚合出 `instance_count` / `instances[]` /
    `instances_out_of_sync[]` / `degraded` / `degraded_reason`，
    `in_sync` = 存在新鲜实例且全部实例 version/fingerprint 一致。
  - Prometheus 侧 `gateway4j_in_flight`、`gateway4j_config_sync_watermark_seconds`
    本就是每实例各自导出的序列（告警表达式带 `max by (instance)`，见
    `docs/operations/alerts/README.md`）；admin 的 `/actuator/prometheus` 已暴露，
    两 target 均可抓取。
- **仍按单实例口径的能力（扩容前必读）**：
  - admin SSE 大盘（`/v1/monitor/stream`）：连接挂在**单个 admin 实例**的内存
    emitters 上，多 admin 时其它实例没有该连接（浏览器只连一个 admin）；
  - in-flight（`active` 字段）：来自**单个 gateway 实例**内存
    `InFlightRequestTracker`，聚合视图的 `active` 不代表全量（Prometheus 的
    `gateway4j_in_flight` 才是 per-instance 口径）。
- **结论**：gateway 可以多实例跑流量（配置一致、数据面无状态，指标/水位聚合
  口径已就位）；admin 当前按单实例设计（SECRET_ROTATION 的重启窗口、SSE 语义
  一致），多 admin 负载均衡尚未验证。

## 5. 排障速查

| 症状 | 看哪里 | 判读 |
|---|---|---|
| admin/gateway 不健康 | `GET :9301/actuator/health`、`GET :9300/actuator/health`；`docker compose logs` | health 只含进程级 UP（数据源由 framework4j 托管，不进 health 聚合）；DOWN 看启动日志第一异常 |
| gateway 起不来、日志 `relation "gw_route" does not exist` | 部署顺序 | §1 违例：先起 admin 等 healthy |
| 拒启并列出键名（StartupSecretGuard） | 启动日志 | §2：处于严格态（`GATEWAY4J_ENV` 非宽松集合或 `STARTUP_CHECK=strict`）且凭证是默认/弱值——按 .env.example 生成强随机值；若本想宽松，检查这两个开关是否被误设 |
| 大盘「配置水位未知 / not in sync」 | Redis HASH `gateway4j:config:sync`（field = instanceId，每实例 JSON `version`/`fingerprint`/`updated_at`，TTL 120s，30s 心跳） | 某实例 field 消失 = 该实例心跳断流（假活 / Redis 失联）；version 落后 = 该实例 DB 变更未装载（等 60s 轮询或查推送）；多实例用 admin `GET /v1/config/sync-status` 的 `instances_out_of_sync` 点名 |
| 改了配置但 gateway 没生效 | ① `gw_config_push_log`（推送结果与失败记录，V1.0.0 建表 + 默认分区）② Redis `gateway4j:config:changed` 频道 ③ 60s 指纹轮询兜底 | 推送失败会降级走轮询（最长 60s 收敛）；持续不收敛看 gateway 日志 poll 错误 |
| 路由 502 / code 50200 | 错误码表（50200 上游不可达 / 50400 超时 / 50202 草稿目标）+ `traffic-summary` 的 `degraded_reason` | 上游故障或目标未注册；`/nothing` 404/40400 = 无匹配路由（不进计量，属预期） |
| 大盘流量数字互相跳变 / 比实际少 | Redis HASH `gateway4j:metrics:routes` 的 field 口径 | 正常形态 field = `<path>#<instanceId>`（per-instance）；若看到无 `#` 后缀的旧 field 残留 = 旧版本实例还在写，滚动升级完即消失 |
| 管理面全被登出 | §2 轮换记录 | 轮换 = 全量登出，非事故 |
| 时序曲线是平的 / 无历史 | Prometheus 时序源未就绪 | 两种运行形态：① 裸跑 jar 不设 `GATEWAY4J_PROMETHEUS_URL` 时 yml 缺省 = `http://localhost:9090`——属性非空但多数环境不可达，服务**回退** Redis 快照平铺（source=snapshot）；② compose 形态 `${GATEWAY4J_PROMETHEUS_URL:-}` 传**空串**覆盖 yml 缺省 = 显式「未配置」，直接走快照平铺。要在 compose 大盘拿历史曲线：observability profile + .env 设 `GATEWAY4J_PROMETHEUS_URL=http://prometheus:9090` |

配置推送链路（排障全景）：admin 发布 → `gw_config_push_log` 记录 → Redis
`gateway4j:config:changed` pub/sub → gateway 秒级重载 + 30s 心跳续水位；推送失败
降级 60s 指纹轮询（兜底，不会丢收敛）。注意：主通道是 **Redis pub/sub**（ADR-002
的 WebSocket 方案从未落地，已归档修订；旧文档里「WebSocket 推送」表述过时）。

## 6. 优雅停机（已配置）

- **两侧已配置**（S19-B5 落地）：`server.shutdown: graceful` +
  `spring.lifecycle.timeout-per-shutdown-phase: 30s`（admin 与 gateway 的
  application.yml 均有）——SIGTERM 后先停止接新请求，等在途请求收尾，上限 30s。
- 容器侧：镜像 ENTRYPOINT 用 `exec java`（PID 1 = JVM，SIGTERM 直达）；
  compose `down --timeout 30` 默认给 30s，与 lifecycle timeout 对齐。
- 日志与监控：两个 boot 均有 `logback-spring.xml`（非 dev profile 滚动文件日志 +
  traceId MDC；compose 挂 tmpfs `/app/logs`）；admin 已暴露
  `/actuator/prometheus`（`management.endpoints.web.exposure.include:
  health,info,prometheus`），Prometheus 双 target 均正常。
- 长流路由（SSE/下载）仍要预期断连重试：graceful 上限 30s，超过即被切断。
- 手工止血动作（重启单个服务）：
  ```bash
  cd deploy
  docker compose restart admin          # 管理面重启（= 全量登出窗口）
  docker compose restart gateway        # 数据面重启（秒级，配置自 DB 重载）
  ```

## 7. 例行操作清单（cheat sheet）

```bash
cd deploy
cp .env.example .env          # 首次：5 个 ${VAR:?} 必填密钥必须填（缺/空 compose 拒起栈）
docker compose up -d --build  # 起全栈（admin 先 healthy，gateway 才起）
docker compose --profile observability up -d prometheus   # 可选监控栈
scripts/deploy-smoke.sh                                   # 部署后冒烟（独立运行）
scripts/soak.sh                                            # 浸泡（独占窗口）
scripts/bench/bench.sh                                     # 压测基线 → docs/operations/performance.md
docker compose logs -f --tail 100 gateway admin            # 跟日志
docker compose exec postgres pg_dump -U gateway4j -d gateway4j -Fc > /tmp/gw4j.dump   # 备份（§3.2）
docker compose -p gateway4j down                            # 停栈（数据卷保留）
docker compose -p gateway4j down -v                         # 危险：连数据一起删
```

生产形态注意：宽松态（缺省 `default`+`auto`）不会拦占位默认值，拦「忘填密钥」
的是 compose `${VAR:?}`；生产建议叠加 `GATEWAY4J_STARTUP_CHECK=strict` 拿启动期
弱值拦截（见 §2）。

## 8. E2E CI 门禁与「连续 5 次全绿」度量（ADR-019）

`ci.yml` 的 `e2e-regression` job（needs frontend+backend）：services 起 postgres:17/redis:7 →
打双 fat jar → admin healthy（Flyway，ADR-012 顺序）→ gateway healthy → mock 上游 8091 →
数据面 **19 例**（data-plane 9 + data-plane-security 10，纯 HTTP 先跑）→ 全量回归
**109 例**（含 8 条 `GW_VISUAL=1` 门控视觉用例，默认跳过；静态计数，以
`npx playwright test --list` 实际收集为准）。CI 设计与本地等价跑法见
`docs/operations/ci.md`。

> **跑两套件的前置注意**：共享段里若放了会跳转登录的认证插件（如空配置的钉钉
> 认证插件），所有数据面请求会被 302，网关数据面套件整组被阻塞——先移出再跑。

验证证据经 CI artifact 留存（ADR-019），本地 test-report/ 已于 2026-12-18 清除。

```bash
# 「连续 5 次全绿」= main 最近 5 次完成的 CI run 里 e2e-regression job 逐次 success：
for id in $(gh run list --workflow ci.yml --branch main --status completed --limit 12 --json databaseId --jq '.[].databaseId'); do
  gh run view "$id" --json jobs --jq '.jobs[] | select(.name=="e2e-regression") | .conclusion'
done | head -5   # 期望连续 5 行 success（不足 5 次先攒；出现 failure/success 交错即不达标）
```
