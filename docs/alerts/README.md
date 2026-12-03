# 告警规则说明（gateway4j-alerts.yml）

> 规则文件：`docs/alerts/gateway4j-alerts.yml`（已过 `promtool check rules`，
> `SUCCESS: 5 rules found`）。部署载体：`deploy/docker-compose.yml` 的
> observability profile（规则文件挂进 prometheus 容器，`deploy/prometheus.yml`
> 的 `rule_files` 引用）。逐条含义、阈值依据与处置动作如下。

## 0. 指标事实源（读码核实，先读再调阈值）

| 序列 | 类型 | 来源 | 说明 |
|---|---|---|---|
| `gateway4j_requests_total{method,path}` | Counter | MetricsPlugin（PRE 实例） | 命中路由并过插件链的请求计数 |
| `gateway4j_requests_errors_total{method,path,status}` | Counter | MetricsPlugin（POST 实例） | 转发失败（引擎映射 502/504）与 5xx 都计入；404 无路由【不】计入（未进过滤器链，fail-fast） |
| `gateway4j_request_latency_seconds{method,path,status,quantile}` | Gauge | Timer `publishPercentiles(0.5/0.95/0.99)` | **只有 quantile 分位 gauge，没有 histogram `_bucket`**——告警里禁止 `histogram_quantile()`，直取 `{quantile="0.99"}` |
| `up{job=...}` | 系列 | prometheus.yml 两个 job | gateway:9300 / admin:9301 的 `/actuator/prometheus` |
| `gateway4j_in_flight` | — | **尚未导出**（TODO S19-B5） | in-flight 现只在内存 `InFlightRequestTracker`，经 Redis 快照 `active` 字段暴露（单实例口径） |
| `gateway4j_config_sync_timestamp_ms` | — | **尚未导出**（TODO S19-B5） | 配置水位现是 Redis key `gateway4j:config:sync`（TTL 120s，30s 心跳） |
| `gateway4j_config_push_failures_total` | — | **尚未导出** | 推送失败落 `gw_config_push_log` 表 + 60s 指纹轮询兜底，无 Prometheus 序列 |

规则文件里三条 TODO 告警以注释留位（`GatewayConfigWatermarkStale` /
`GatewayInFlightBacklog`），指标由 S19-B5 导出后取消注释即可。

## 1. GatewayInstanceDown —— 数据面进程失联

- **表达式**：`up{job="gateway4j-gateway"} == 0`，`for: 1m`，severity **critical**
- **含义**：prometheus 连续 1 分钟抓不到 gateway:9300 的 `/actuator/prometheus`。
  不等于「进程死」——Netty 未监听、容器重启循环、网络分区同样是 up=0。
- **处置**（RUNBOOK §排障）：
  1. `docker compose ps` / `docker compose logs --tail 100 gateway`；
  2. 日志含 `relation ... does not exist` = 部署顺序违例（gateway 先于 admin 起），
     重建栈：`docker compose down -v && docker compose up -d --build`；
  3. 日志含启动期 fail-fast（S19-B1）拒绝键名 = 凭证是默认/弱值，按 `.env.example` 补强随机值；
  4. 容器活着但不健康：`curl :9300/actuator/health`，看 Redis / DB 可达性。

## 2. AdminInstanceDown —— 管理面进程失联

- **表达式**：`up{job="gateway4j-admin"} == 0`，`for: 1m`，severity **critical**
- **含义**：抓不到 admin:9301 的 prometheus 端点。
- **重要前置**：**S19-B5 给 admin 暴露 prometheus 端点之前，本告警恒 firing**
  （target 恒 DOWN，不代表故障）。落地前建议在 Alertmanager 侧对
  `alertname="AdminInstanceDown"` 配抑制/独立静默接收器；**不要删规则**，B5 落地后即刻生效。
- **处置**（B5 落地后）：查容器状态 → Flyway 迁移日志（迁移失败会直接启动失败）→ DB 可达性。

## 3. GatewayRouteErrorRateHigh —— 单路由错误率超阈值

- **表达式**：per-path `errors 5m rate / requests 5m rate > 5%`，且该 path 流量
  `> 0.5 rps`（流量门槛防低流量抖动），`for: 10m`，severity **warning**
- **含义**：某条路由持续 10 分钟错误占比 >5%。典型形态：上游半死（超时/拒连 →
  502/50200）、该路由插件异常（超时/沙箱拒绝）、上游返回 5xx。
- **处置**：
  1. admin 大盘 `GET /v1/monitor/routes/traffic-summary` 看该路由行的
     `degraded` / `degraded_reason` / `upstream.reachable`；
  2. 用调试台对目标路由做回放，定位是上游还是插件链；
  3. 上游确认故障 → 摘流量（路由下线）或修上游；502/50202 语义见错误码表。

## 4. GatewayErrorBurst —— 全局错误突发

- **表达式**：`sum(rate(gateway4j_requests_errors_total[2m])) > 1`，`for: 3m`，severity **warning**
- **含义**：全网关错误速率持续 >1/s，补「低流量高错误率」「多路由同时劣化」盲区。
  典型形态：Redis 故障（限流/共享/会话受影响）、一次错误配置发布、上游集体不可达。
- **处置**：
  1. 先查最近一次配置发布（`gw_config_push_log` + admin 审计），必要时按
     RUNBOOK §回滚把配置回滚到快照；
  2. `docker compose logs --tail 200 gateway` 看 Redis / 上游报错形态；
  3. 若是上游集体故障，本告警会和 `GatewayRouteErrorRateHigh` 同时响——以全局这条为准排上游。

## 5. GatewayRouteLatencyP99High —— 单路由 p99 延迟超阈值

- **表达式**：`max by (path) (gateway4j_request_latency_seconds{quantile="0.99"}) > 1`，
  `for: 10m`，severity **warning**
- **含义**：某路由 p99 持续 >1s。阈值 1s 是**初始水位**，以 `docs/PERF.md` 压测
  基线校准后调整；注意分位来自 quantile gauge（没有 histogram bucket）。
- **处置**：
  1. 对比 `docs/PERF.md` 同路由基线（direct/plugins 分位）；
  2. 看该路由最近是否新挂了重开销插件（groovy/jar 插件有 1s 执行上限）；
  3. 看上游自身延迟（`upstream.latency_ms` 探测值）与网关
     `response-timeout` 路由级 metadata 是否配了放宽。

## 6. 待补（TODO S19-B5 对齐后取消注释）

| 告警 | 缺的指标 | 口径 |
|---|---|---|
| `GatewayConfigWatermarkStale` | `gateway4j_config_sync_timestamp_ms` | `time() - watermark > 120000`：水位心跳断流（假活 / Redis 失联 / 推送链路死） |
| `GatewayInFlightBacklog` | `gateway4j_in_flight` | 在途 >500 持续 5m（阈值以 PERF 基线校准） |

## 7. 部署与校验

```bash
# 语法校验（轻量，不起服务；注意 prom/prometheus 镜像入口是 prometheus 本体，须 --entrypoint promtool）
docker run --rm --entrypoint promtool -v $PWD/docs/alerts:/a prom/prometheus check rules /a/gateway4j-alerts.yml
# 期望输出：SUCCESS: 5 rules found

# 起 prometheus（连同规则与抓取配置）
cd deploy && docker compose --profile observability up -d prometheus
```
