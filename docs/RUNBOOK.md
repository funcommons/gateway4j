# RUNBOOK — gateway4j 运维手册（S19-D）

> 事实基准：2026-12-03 读码核实（应用 yml / 引擎 / 管理端源码 + 迁移脚本）。
> 配套资产：`deploy/`（Dockerfile ×2、docker-compose.yml、.env.example、
> prometheus.yml）、`scripts/deploy-smoke.sh`、`scripts/bench/`、`scripts/soak.sh`、
> `docs/alerts/`、`docs/SECRET_ROTATION.md`、`docs/PERF.md`。

---

## 1. 部署顺序硬约束：admin 必须先于 gateway 起

**为什么**：全部 Flyway 迁移（V1.0.0–V1.10.0，22 个）只在 admin-boot（`spring.flyway` 仅配在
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
- **Redis 注意**：Redisson（framework4j-redis 传递引入）读 `spring.data.redis.*`
  而非 `GATEWAY4J_REDIS_HOST`——yml 占位落地前靠 compose 注入
  `SPRING_DATA_REDIS_HOST/PORT` 顶住，缺了它容器内会连 localhost:6379 崩溃循环。
- 违例后果与恢复：gateway 会启动失败退出（compose `restart: unless-stopped`
  会反复重试直到 admin 健康后自愈）；若用手工 `docker run` 顺序起错，先起 admin
  等 healthy 再起 gateway 即可。

### 1.1 S23 升级注意（V1.8.0 去相位迁移：admin 先升级 → **立刻**升级网关）

插件链单链化（ADR-022）删了 `gw_plugin.plugin_phase` 列并合并成对行，升级有一个必须压短的窗口：

- **顺序**：先升级 admin（启动自动跑 Flyway `V1.8.0`：合并成对 `-post` 行、删
  `plugin_phase` 列）→ **立刻**升级网关。窗口内旧版网关的配置轮询 / 装载会报错
  （列已不存在），但**仍按内存里最后一份配置转发**——流量不断、配置变更不收敛，
  窗口越短越好。
- **升级后插件行数减少**：成对行合并为一行（观测类任一半启用即启用；
  `cache` 两半都启用才保留启用，否则默认停用）。
- **启用 cache 前确认**：顺序已拖到鉴权之后；默认只缓存 GET / 200；缓存 key 默认带
  凭据（`Authorization` / `Cookie`）；响应带 `Set-Cookie` 或
  `Cache-Control: no-store|no-cache|private` 不缓存。
- **retry 只对无体请求生效**（带 POST/PUT 请求体的请求不重试，对齐 SCG 官方 Retry
  默认）；retry / circuit-breaker 从本版起才真正对上游故障生效——升级前盘点存量
  启用清单，行为会变。
- **排障提示**：日志里的 `[POST]` 行现在来自合并后的 logging 插件（单链一条，
  请求首尾各一行）——看到成对 `[PRE]` + `[POST]` 属正常，别当成两行插件。

### 1.2 S24 升级注意（V1.9.0 位置迁移：admin 先升级 → **立刻**升级网关）

插件位置模型（ADR-023，契约 §16.7）删了 `gw_plugin.scope` / `sort_order` 两列，把「全局插件」
变成共享段**位置**（`gw_route_plugin_binding.route_id IS NULL`），升级窗口与 V1.8.0 同款：

- **顺序**：先升级 admin（启动自动跑 Flyway `V1.9.0`）→ **立刻**升级网关。窗口内旧版网关的
  配置轮询 / 装载会报「列不存在」，但**仍按内存里最后一份配置转发**——流量不断、配置变更
  不收敛，窗口越短越好。
- **历史非空 GLOBAL 绑定升级后会活（行为变更，升级前必须盘点）**：V1.9.0 把历史上绑到
  GLOBAL 行的绑定按配置分流——`binding_config` 为空对象的**物理删除**（无配置意图）；
  **非空的保留**为该路由的路由段覆盖位置，且**升级后即生效**（此前 `binding_config` 是
  引擎从未读过的死配置）。升级前在维护窗口跑一遍清单，确认没有不想要的「复活」：

  ```sql
  -- 升级前盘点：将被保留为路由段覆盖位置的历史 GLOBAL 绑定（升级后即生效）
  SELECT b.id AS binding_id, b.route_id, b.plugin_id,
         p.plugin_id AS plugin_key, b.binding_config
  FROM gw_route_plugin_binding b
  JOIN gw_plugin p ON p.id = b.plugin_id
  WHERE p.scope = 'GLOBAL' AND p.is_deleted = 0
    AND b.route_id IS NOT NULL AND b.is_deleted = 0
    AND COALESCE(b.binding_config, '{}'::jsonb) <> '{}'::jsonb;
  ```

  盘出不该生效的，升级前先把 `binding_config` 清成 `'{}'`（会被删）或解绑。
- **回滚到旧快照时共享段不动（管辖范围变更）**：S24 起快照版本 1.2 带顶层 `shared_chain`
  （共享段位置整体入快照）——**只有带 `shared_chain` 的新快照**回滚才会整体替换共享段；
  **旧快照（1.1 及以前）回滚只重建路由与路由段绑定，共享段保持现状不动**。用快照做止血
  前先看 dry-run 预览的 `shared_chain` / `shared_chain_untouched` 计数，别以为回滚能把
  全局插件链一并还原。
- **`PLUGIN_SCOPE` 字典消失**：作用域概念退场，字典 `PLUGIN_SCOPE` 与枚举 `PluginScope`
  删除——查询该 dict_code 返回 `10400`；依赖它的旧脚本 / 报表需要改。插件「全局 / 路由级」
  的判别改看位置：`gw_route_plugin_binding.route_id` 是否为 NULL（共享段 / 路由段）。
- **排障提示**：网关 `Config loaded` 日志行新增 `sharedChain=N`（共享段位置数）；一条链里
  一个插件只出现一次（路由段覆盖共享段）——排查「为什么全局插件没跑这条路由」先看该路由
  路由段是否放了同名定义。


### 1.3 S27 升级注意（V1.10.0 UI 布局表：只重建 admin-boot jar 并重启管理端，**网关不用动**）

路由拓扑页（`/v2/routes/topology`）的节点位置服务端存储（契约 §16.10，S27-B1）新增表
`gw_ui_layout`（Flyway `V1.10.0__ui_layout.sql`）。与 V1.8.0 / V1.9.0 不同，这次是**纯增量**：

- **顺序**：重建 admin-boot jar 并重启管理端即可——Flyway 启动自动建表
  （`CREATE TABLE IF NOT EXISTS` + 触发器存在性判定，**幂等、无数据迁移、无行为变更**）。
  **网关不用动、不用重启**：布局是视图状态，网关引擎不读这张表，也不参与配置同步
  （不发事件、不进指纹）、不进快照 / 导入导出 / 回滚。
- **布局接口重启前不可用（前端先上的窗口）**：新前端先于 admin 重启上线时，
  `GET / PATCH / DELETE /v1/ui/layouts/{key}` 尚不存在（404）——前端存储层此时标记**离线**，
  节点位置留在本机（localStorage），服务端恢复后自动补传，无数据丢失；只读访问不发写请求。
- **多用户共用一份布局**：写是 PATCH 合并（只传被拖动的节点，`null` 删该节点位置），
  `version` 每写 +1；写布局需 `route:edit`（后端只校验登录，权限由前端控制）；
  限流 PATCH 60/min/IP、DELETE 30/min/IP。表与端点细节见
  `docs/DATABASE_DESIGN.md` §5.17、`docs/API_CONTRACT.md` §22。
- **开发库基线核对口径**：升级 / 跑 E2E 后核对基线以清理后的 route 7 / 插件 9 / 绑定 9
  （共享段 7 + 路由段 2）为准——12-09 至 12-11 期间一度为 10 / 10（用户手动操作，
  已按裁决清理，备份 `/tmp/s27/deleted-rows-backup.json`）。

## 2. 凭证清单与轮换（全量登出语义）

凭证清单、用途与轮换影响面以 `docs/SECRET_ROTATION.md` 为唯一事实源。运维速查：

| 凭证 | env | 生成 | 轮换影响 |
|---|---|---|---|
| DB 口令 | `GATEWAY4J_DB_PASSWORD`（compose 侧 `POSTGRES_PASSWORD`） | `openssl rand -base64 24` | 同步改 PG 账号 + 重启 admin/gateway |
| JWT 签名密钥 | `GATEWAY4J_JWT_SECRET`（≥32 字符） | `openssl rand -hex 32` | **全量登出**（10202），数据面不受影响 |
| Redis key 加盐 | `GATEWAY4J_JWT_HASH_SALT` | `openssl rand -hex 16` | **全量登出**（10201） |
| 开放 API 签名密钥 | `GATEWAY4J_OPEN_API_SECRET` | `openssl rand -hex 24` | 需与对接方协同换，未同步 → 10302 |
| 影子回放口令 | `GATEWAY4J_SHADOW_TOKEN`（两侧同值） | `openssl rand -hex 16` | 轮换只影响调试台影子链路 |

- **轮换 = 全量登出**：framework4j accesstoken 是 HS256 单 key、无 kid/双 key
  过渡，换 secret（或 salt）后所有在线用户 access/refresh 立即失效，重新登录即可；
  安排在维护窗口，两把一起换（详见 SECRET_ROTATION §2/§3）。
- **没有热更新**：任何凭证轮换都要重启对应进程；compose 下 `docker compose up -d`
  （改 .env 后）重建容器。
- 启动 fail-fast（S19-B1）：`GATEWAY4J_ENV` 不在 `dev/default/local/test`（如 `prod`）时，
  启动期检出默认口令 / 默认 secret / 弱口令 **拒启并列出键名**——`.env.example` 的占位
  原样拷贝不填是起不来的，这是设计；开发/默认形态（不设 env）不拦截。

## 3. 回滚

### 3.1 应用层（配置/路由）——有工具链

- 路由/插件导入与发布都落版本快照（`gw_route_version` / `V1.3.0__import_snapshot`）；
  回滚入口 `POST /v1/routes/import/rollback`（S18-B5 起：先 `dry_run:true` 看差异，
  真回滚必须带 `confirm_snapshot_id`，限额 2/min/IP）。
- **S24 起（ADR-023）回滚管辖范围 = 路由 + 路由段**：旧快照回滚**不动共享段位置**；
  只有带 `shared_chain` 的 1.2 快照才整体替换共享段——详见 §1.2。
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
- **单实例口径的能力（扩容前必读，S19-B4 修复中）**：
  - admin SSE 大盘（`/v1/monitor/stream`）：连接挂在**单个 admin 实例**的内存
    emitters 上，多 admin 时其它实例没有该连接；
  - in-flight（`active` 字段）：来自**单个 gateway 实例**内存
    `InFlightRequestTracker`，聚合视图不代表全量；
  - 指标快照 Redis HASH `gateway4j:metrics:routes`：**后写实例整键覆盖**——双
    gateway 下大盘流量会互相吞（多实例监控失真的核心，S19-B4 改 per-instance field）；
  - admin 未暴露 prometheus（S19-B5 补），时序曲线现依赖单 gateway 的
    `/actuator/prometheus`。
- **结论**：gateway 可以多实例跑流量（配置一致、数据面无状态），但**监控/大盘
  相关的多实例口径在 S19-B4 落地前是失真的**；admin 当前按单实例设计
  （SECRET_ROTATION 的重启窗口、SSE 语义一致）。

## 5. 排障速查

| 症状 | 看哪里 | 判读 |
|---|---|---|
| admin/gateway 不健康 | `GET :9301/actuator/health`、`GET :9300/actuator/health`；`docker compose logs` | health 只含进程级 UP（数据源由 framework4j 托管，不进 health 聚合）；DOWN 看启动日志第一异常 |
| gateway 起不来、日志 `relation "gw_route" does not exist` | 部署顺序 | §1 违例：先起 admin 等 healthy |
| 拒启并列出键名（fail-fast） | 启动日志 | §2：凭证是默认/弱值，按 .env.example 生成强随机值 |
| 大盘「配置水位未知 / not in sync」 | Redis key `gateway4j:config:sync`（JSON：`version`/`fingerprint`/`updated_at`/`instance`，TTL 120s，30s 心跳） | 无 key = 心跳断流（gateway 假活 / Redis 失联）；version 落后 = DB 有新变更未装载（等 60s 轮询或查推送） |
| 改了配置但 gateway 没生效 | ① `gw_config_push_log`（推送结果与失败记录，分区表 V1.3.2）② Redis `gateway4j:config:changed` 频道 ③ 60s 指纹轮询兜底 | 推送失败会降级走轮询（最长 60s 收敛）；持续不收敛看 gateway 日志 poll 错误 |
| 路由 502 / code 50200 | 错误码表（50200 上游不可达 / 50400 超时 / 50202 草稿目标）+ `traffic-summary` 的 `degraded_reason` | 上游故障或目标未注册；`/nothing` 404/40400 = 无匹配路由（不进计量，属预期） |
| 大盘流量数字互相跳变 / 比实际少 | §4 多实例口径 | 双 gateway 下 `gateway4j:metrics:routes` 整键覆盖（S19-B4 修复中） |
| 管理面全被登出 | §2 轮换记录 | 轮换 = 全量登出，非事故 |
| 时序曲线是平的 / 无历史 | `GATEWAY4J_PROMETHEUS_URL` 未配 | 未配 Prometheus 时大盘时序走 Redis 快照平铺（source=snapshot） |

配置推送链路（排障全景）：admin 发布 → `gw_config_push_log` 记录 → Redis
`gateway4j:config:changed` pub/sub → gateway 秒级重载 + 30s 心跳续水位；推送失败
降级 60s 指纹轮询（兜底，不会丢收敛）。注意：主通道是 **Redis pub/sub**（ADR-002
的 WebSocket 方案从未落地，已归档修订；旧文档里「WebSocket 推送」表述过时）。

## 6. 优雅停机（S19-B5 待补——现状如实）

- **现状**：`server.shutdown` 未配置（Spring Boot 3 缺省 = immediate）：SIGTERM
  后 Tomcat/Netty 立即停，**在途请求可能被切断**；没有 lifecycle timeout。
- 容器侧已经做对的部分：镜像 ENTRYPOINT 用 `exec java`（PID 1 = JVM，SIGTERM 直达）；
  compose `down --timeout 30` 默认给 30s。当前实际效果 = 最多 30s 内强杀。
- **S19-B5 计划**：`server.shutdown: graceful` + lifecycle timeout +
  logback 滚动日志（traceId MDC）+ admin prometheus 暴露。落地前，升级/重启
  窗口请挑低流量时段；对长流路由（SSE/下载）要预期断连重试。
- 手工止血动作（重启单个服务）：
  ```bash
  cd deploy
  docker compose restart admin          # 管理面重启（= 全量登出窗口）
  docker compose restart gateway        # 数据面重启（秒级，配置自 DB 重载）
  ```

## 7. 例行操作清单（cheat sheet）

```bash
cd deploy
cp .env.example .env          # 首次：填强随机凭证（fail-fast 会拦默认值）
docker compose up -d --build  # 起全栈（admin 先 healthy，gateway 才起）
docker compose --profile observability up -d prometheus   # 可选监控栈
scripts/deploy-smoke.sh                                   # 部署后冒烟（独立运行）
scripts/soak.sh                                            # 浸泡（独占窗口）
scripts/bench/bench.sh                                     # 压测基线 → docs/PERF.md
docker compose logs -f --tail 100 gateway admin            # 跟日志
docker compose exec postgres pg_dump -U gateway4j -d gateway4j -Fc > /tmp/gw4j.dump   # 备份（§3.2）
docker compose -p gateway4j down                            # 停栈（数据卷保留）
docker compose -p gateway4j down -v                         # 危险：连数据一起删
```

## 8. E2E CI 门禁与「连续 5 次全绿」度量（S21-F9）

`ci.yml` 的 `e2e-regression` job（needs frontend+backend）：services 起 postgres:17/redis:7 →
打双 fat jar → admin healthy（Flyway，ADR-012 顺序）→ gateway healthy → mock 上游 8091 →
数据面 15 例 → 全量回归 114 例；证据 `test-report/`（E1 已脱敏）按 artifact 上传保留 7 天，不入库。

> **跑两套件的前置注意（S27 独占窗口实测教训）**：共享段里若放了会跳转登录的认证插件
> （如空配置的钉钉认证），所有数据面请求会被 302，网关数据面套件整组被阻塞——先移出再跑。

```bash
# 「连续 5 次全绿」= main 最近 5 次完成的 CI run 里 e2e-regression job 逐次 success：
for id in $(gh run list --workflow ci.yml --branch main --status completed --limit 12 --json databaseId --jq '.[].databaseId'); do
  gh run view "$id" --json jobs --jq '.jobs[] | select(.name=="e2e-regression") | .conclusion'
done | head -5   # 期望连续 5 行 success（不足 5 次先攒；出现 failure/success 交错即不达标）
```
