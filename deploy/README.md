# deploy/ — 部署资产

生产形态（单机 compose 栈）的全部部署资产与操作手册入口。运维细节（排障、备份、
回滚、多实例语义、优雅停机）见 `docs/operations/runbook.md`；凭证轮换见
`docs/operations/secret-rotation.md`。

## 目录清单

| 文件 | 作用 |
|---|---|
| `Dockerfile.admin` | 管理面镜像（temurin 17-jre 两阶段 + Boot tools 分层解包；非 root uid 10001；`HEALTHCHECK /actuator/health`，start-period 180s 留给 Flyway；`ENV SERVER_PORT=9301`） |
| `Dockerfile.gateway` | 数据面镜像（同款分层；start-period 90s；`ENV SERVER_PORT=9300`） |
| `docker-compose.yml` | 编排：postgres:17 / redis:7 / admin / gateway / prometheus（`observability` profile）；全部 env 经 `${VAR}` 插值，密钥类 `${VAR:?}` 硬失败 |
| `.env.example` | 环境变量模板（占位与生成命令，不含真实密钥） |
| `prometheus.yml` | compose observability profile 的抓取配置（抓 `gateway:9300` / `admin:9301`）+ 加载告警规则（挂载 `../docs/operations/alerts/gateway4j-alerts.yml`） |
| `prometheus.local.yml` | 本地开发栈抓取配置（容器抓宿主 `host.docker.internal:9300/9301`；无规则文件，纯抓取） |
| `bench-upstream.py` | 压测回显上游（127.0.0.1:18093，由 `scripts/bench/bench.sh` 自动拉起） |

## 快速开始

```bash
cd deploy
cp .env.example .env        # 按注释逐项填密钥（见下节必填清单）
docker compose up -d --build
# 可选监控栈：
docker compose --profile observability up -d prometheus
```

冒烟与顺序验证：`scripts/deploy-smoke.sh`（全量冒烟）/
`scripts/deploy-smoke.sh --mode=order-check`（部署顺序雷可执行证明）；
脚本总览见 `scripts/README.md`。

## 必填变量（compose `${VAR:?}` 硬校验，缺/空直接拒起栈）

| 变量 | 生成 | 说明 |
|---|---|---|
| `POSTGRES_PASSWORD` | `openssl rand -base64 24` | PG 口令；经 compose 同时注入 admin/gateway 的 `GATEWAY4J_DB_PASSWORD` |
| `GATEWAY4J_JWT_SECRET` | `openssl rand -hex 32` | JWT HS256 签名密钥（≥32 字符）；轮换 = 全量登出 |
| `GATEWAY4J_JWT_HASH_SALT` | `openssl rand -hex 16` | Redis key 加盐；轮换 = 全量登出 |
| `GATEWAY4J_OPEN_API_SECRET` | `openssl rand -hex 16` | `/v1/open/**` HMAC 签名密钥；轮换需与对接方协同 |
| `GATEWAY4J_SHADOW_TOKEN` | `openssl rand -hex 16` | 影子回放共享口令；admin/gateway 两侧同值 |

强烈建议一并覆盖：`GATEWAY4J_ADMIN_PASSWORD` / `GATEWAY4J_ADMIN_USERNAME`（缺省
`admin`/`admin123`）——**StartupSecretGuard 不检查管理员口令**，弱口令不会拒启
（守卫实际行为见 `docs/operations/secret-rotation.md` §3.6）。生产推荐形态：
`GATEWAY4J_ENV=default` + `GATEWAY4J_STARTUP_CHECK=strict` 拿启动期弱值拦截
（宽松态不会拦占位默认值，拦「忘填」的是上面的 `${VAR:?}`）。

## 端口映射（宿主缺省绑 127.0.0.1，`BIND_HOST_IP` 可改）

| 服务 | 容器端口 | 宿主端口（.env 覆盖） |
|---|---|---|
| gateway | 9300 | `GATEWAY_HOST_PORT`（缺省 19300） |
| admin | 9301 | `ADMIN_HOST_PORT`（缺省 19301） |
| postgres | 5432 | `POSTGRES_HOST_PORT`（缺省 19432） |
| prometheus | 9090 | `PROMETHEUS_HOST_PORT`（缺省 19090，observability profile） |
| redis | 6379 | **不发布宿主端口**（无认证，仅 compose 内网可达；调试走 `docker compose exec redis redis-cli`） |

## 部署顺序硬约束（ADR-012：admin 先起）

- Flyway 迁移**只在 admin-boot**（`spring.flyway` 仅配在 admin 侧 yml；当前压扁
  基线 = `V1.0.0__init_schema.sql` + `V1.1.0__seed_demo_data.sql` 两个文件）。
  gateway 启动期首次配置装载对表缺失**零容忍**（`loadAllConfig()` 无 try/catch，
  `gw_route` 不存在直接退出）。
- 编排表达：`gateway.depends_on: {admin: {condition: service_healthy}}`——admin 的
  HEALTHCHECK（actuator health）通过（Flyway 跑完 + Tomcat 起来）后 gateway 才起。
- 违例恢复：gateway 反复重启（`restart: unless-stopped`），admin 健康后自愈；
  可执行证明 `scripts/deploy-smoke.sh --mode=order-check`。

## 本地监控（prometheus.local.yml）

本地裸跑 dev 栈（宿主 9300/9301，不经 compose）时的抓取形态——容器内
Prometheus 抓宿主进程：

```bash
docker run --rm -d -p 19090:9090 --name gw4j-prom-local \
  -v "$PWD/deploy/prometheus.local.yml:/etc/prometheus/prometheus.yml:ro" \
  prom/prometheus:v2.55.1
```

admin 侧大盘要吃到历史曲线，需设 `GATEWAY4J_PROMETHEUS_URL=http://localhost:9090`
（yml 缺省即此值，裸跑通常可达；compose 形态改设 `http://prometheus:9090`）。
语义细节见 `docs/operations/runbook.md` §排障「时序曲线」。告警规则与阈值说明见
`docs/operations/alerts/`。

## 改容器端口的正确姿势（D9 订正）

两个 Dockerfile 的注释写「`server.port` 无 env 占位、改端口须走
`JAVA_OPTS -Dserver.port=xxx` 并同步改 `SERVER_PORT`」——**该说法不准确，以本节
为准**：Spring Boot 对标准键有 relaxed binding，环境变量 `SERVER_PORT` 会直接
绑定到 `server.port`（无需 yml 占位），且镜像已 `ENV SERVER_PORT=9300/9301`、
HEALTHCHECK 也用同一变量。所以改容器端口只需覆盖一个变量：

```bash
docker run -e SERVER_PORT=9400 ...           # 或 compose 服务 env / JAVA_OPTS 均可
```

`JAVA_OPTS -Dserver.port` 也能达到同样效果，但不再需要「两处同步」。（Dockerfile
内注释未随本次订正修改，冲突时以本节与 `docs/operations/runbook.md` 为准。）

## 其他运维要点（详见 runbook）

- 优雅停机已配置：两侧 `server.shutdown: graceful` + 30s lifecycle timeout；
  日志 stdout（json-file 轮转 50MB×5）+ tmpfs `/app/logs` 文件兜底。
- 镜像回滚：`.env` 的 `IMAGE_TAG` 指回上一 tag 后 `docker compose up -d`。
- Redis 开了 AOF（accesstoken 会话元数据 / 配置推送 / 指标快照 / ID 租约
  都在 Redis，重启不等于全站登出）。
