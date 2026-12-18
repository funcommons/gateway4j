# 告警规则说明（gateway4j-alerts.yml）

> 规则文件：`docs/operations/alerts/gateway4j-alerts.yml`（已过 `promtool check rules`，
> `SUCCESS: 7 rules found`）。部署载体：`deploy/docker-compose.yml` 的
> observability profile（规则文件挂进 prometheus 容器，`deploy/prometheus.yml`
> 的 `rule_files` 引用）。逐条含义、阈值依据与处置动作如下。

## 0. 指标事实源（读码核实，先读再调阈值）

| 序列 | 类型 | 来源 | 说明 |
|---|---|---|---|
| `gateway4j_requests_total{method,path}` | Counter | MetricsPlugin（同一插件的前置段：execute 入口计数） | 命中路由并过插件链的请求计数 |
| `gateway4j_requests_errors_total{method,path,status}` | Counter | MetricsPlugin（同一插件的后置段：`doOnSuccess`/`doOnError` 记 errors/latency） | 转发失败（引擎映射 502/504）与 5xx 都计入；404 无路由【不】计入（未进过滤器链，fail-fast） |
| `gateway4j_request_latency_seconds{method,path,status,quantile}` | Gauge | Timer `publishPercentiles(0.5/0.95/0.99)` | **只有 quantile 分位 gauge，没有 histogram `_bucket`**——告警里禁止 `histogram_quantile()`，直取 `{quantile="0.99"}` |
| `gateway4j_in_flight` | Gauge | S19-B5：gateway-boot `GatewayObservabilityMetrics` | in-flight 全桶合计；**单实例口径**（每实例导出自己的序列），告警按 `max by (instance)` 判断 |
| `gateway4j_config_sync_watermark_seconds` | Gauge | S19-B5：同上 | 配置水位年龄 = now − 最近一次成功**同步检查**（60s 轮询成功 / 推送处理成功 / 装载均刷新；打回②修正：不锚「最近装载」——空闲网关无变化永不 reload，锚装载会对健康网关常态误报）；**单实例口径**；`-1` = 尚未完成任何同步检查（告警不触发） |
| `up{job=...}` | 系列 | prometheus.yml 两个 job | gateway:9300 / admin:9301 的 `/actuator/prometheus`（admin 侧 S19-B5 已暴露，两 target 正常） |
| `gateway4j_config_push_failures_total` | — | **尚未导出**（遗留 TODO） | 推送失败落 `gw_config_push_log` 表 + 60s 指纹轮询兜底，无 Prometheus 序列 |

多实例语义（S19-B4/B5）：`gateway4j_in_flight` 与 `gateway4j_config_sync_watermark_seconds`
都是**每实例各自导出**的序列——告警表达式必须带 instance 维度（`max by (instance)`），
跨实例聚合会用平均掩盖单实例堆积/掉队。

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
- **含义**：抓不到 admin:9301 的 prometheus 端点。S19-B5 已给 admin 暴露
  `/actuator/prometheus`（`management.endpoints.web.exposure.include:
  health,info,prometheus`），本告警直接反映真实故障（不再有「落地前恒 firing」的
  抑制期——原 README 的 Alertmanager 抑制建议随暴露落地一并撤销）。
- **处置**：查容器状态 → Flyway 迁移日志（迁移失败会直接启动失败）→ DB 可达性。

## 3. GatewayConfigWatermarkStale —— 配置同步检查断流（S19-B5 落地，打回②修正锚点）

- **表达式**：`gateway4j_config_sync_watermark_seconds > 120`，`for: 2m`，severity **warning**
- **水位锚点**：最近一次成功**同步检查**——60s 指纹轮询成功（无论是否触发 reload）、
  配置推送处理成功、装载完成均刷新时间戳；DB 读失败（轮询抛异常）不刷新。
  >120s = 连续两次轮询未成功（写侧 Redis 心跳 TTL 同为 120s）。`-1`（实例尚未完成
  任何同步检查）不满足 `>120` 天然不触发；进程死亡由 `GatewayInstanceDown`（critical）
  覆盖，本条专抓「活着但不工作」。打回②修正的原因：锚「最近装载」时，空闲网关
  指纹无变化、永不 reload，水位单调增长、健康网关会被常态误报（实播实测 112→472）。
- **含义**：该实例的配置同步链路持续 2 分钟未成功。多实例部署按 instance 点名掉队实例。
- **处置**：
  1. 对照 admin `GET /v1/config/sync-status`：`instances_out_of_sync` 点名 +
     `in_sync` 全局判定；
  2. 查该实例日志（DB 失败 / Redis 写失败均有 WARN，后者形如
     「Failed to publish config sync status」）；
  3. RUNBOOK §排障「水位」。

## 4. GatewayRouteErrorRateHigh —— 单路由错误率超阈值

- **表达式**：per-path `errors 5m rate / requests 5m rate > 5%`，且该 path 流量
  `> 0.5 rps`（流量门槛防低流量抖动），`for: 10m`，severity **warning**
- **含义**：某条路由持续 10 分钟错误占比 >5%。典型形态：上游半死（超时/拒连 →
  502/50200）、该路由插件异常（超时/沙箱拒绝）、上游返回 5xx。
- **处置**：
  1. admin 大盘 `GET /v1/monitor/routes/traffic-summary` 看该路由行的
     `degraded` / `degraded_reason` / `upstream.reachable`；
  2. 用调试台对目标路由做回放，定位是上游还是插件链；
  3. 上游确认故障 → 摘流量（路由下线）或修上游；502/50202 语义见错误码表。

## 5. GatewayErrorBurst —— 全局错误突发

- **表达式**：`sum(rate(gateway4j_requests_errors_total[2m])) > 1`，`for: 3m`，severity **warning**
- **含义**：全网关错误速率持续 >1/s，补「低流量高错误率」「多路由同时劣化」盲区。
  典型形态：Redis 故障（限流/共享/会话受影响）、一次错误配置发布、上游集体不可达。
- **处置**：
  1. 先查最近一次配置发布（`gw_config_push_log` + admin 审计），必要时按
     RUNBOOK §回滚把配置回滚到快照；
  2. `docker compose logs --tail 200 gateway` 看 Redis / 上游报错形态；
  3. 若是上游集体故障，本告警会和 `GatewayRouteErrorRateHigh` 同时响——以全局这条为准排上游。

## 6. GatewayInFlightBacklog —— 在途请求堆积（S19-B5 落地）

- **表达式**：`max by (instance) (gateway4j_in_flight) > 500`，`for: 5m`，severity **warning**
- **阈值依据**：`docs/operations/performance.md` wrk 三场景（直通/插件链/分发）最高 200 并发连接/实例，
  压测峰值在途 ≈ 连接数 200；取 500 = 2.5× 压测峰值——正常流量打不进去，触到即
  上游拖慢或下游积压（`response-timeout` 30s 全局兜底前的悬挂堆积）。`for: 5m`
  排除瞬时毛刺；`max by (instance)` 逐实例判断，多实例互不稀释（gauge 本就是
  单实例口径）。
- **处置**：
  1. 看 `gateway4j_request_latency_seconds{quantile="0.99"}` 找慢路由；
  2. 看该路由 `upstream.reachable` / `latency_ms` 探测值，确认是上游还是插件链；
  3. 必要时摘路由（下线）或扩容实例；对照 admin 大盘 traffic-summary。

## 7. GatewayRouteLatencyP99High —— 单路由 p99 延迟超阈值

- **表达式**：`max by (path) (gateway4j_request_latency_seconds{quantile="0.99"}) > 1`，
  `for: 10m`，severity **warning**
- **含义**：某路由 p99 持续 >1s。阈值 1s 是**初始水位**，以 `docs/operations/performance.md` 压测
  基线校准后调整；注意分位来自 quantile gauge（没有 histogram bucket）。
- **处置**：
  1. 对比 `docs/operations/performance.md` 同路由基线（direct/plugins 分位）；
  2. 看该路由最近是否新挂了重开销插件（groovy/jar 插件有 1s 执行上限）；
  3. 看上游自身延迟（`upstream.latency_ms` 探测值）与网关
     `response-timeout` 路由级 metadata 是否配了放宽。

## 8. 遗留（未导出指标）

| 告警 | 缺的指标 | 口径 |
|---|---|---|
| 推送失败告警 | `gateway4j_config_push_failures_total` | 推送失败目前落 `gw_config_push_log` 表 + 60s 指纹轮询兜底；导出后再补规则 |

## 9. 部署与校验

```bash
# 语法校验（轻量，不起服务；注意 prom/prometheus 镜像入口是 prometheus 本体，须 --entrypoint promtool）
docker run --rm --entrypoint promtool -v $PWD/docs/operations/alerts:/a prom/prometheus:v2.55.1 check rules /a/gateway4j-alerts.yml
# 期望输出：SUCCESS: 7 rules found

# 起 prometheus（连同规则与抓取配置）
cd deploy && docker compose --profile observability up -d prometheus
```
