# 性能基线（PERF）

> 本文件是 **wrk 基线的唯一归档处**（S19-B6）。`scripts/bench/bench.sh` 每跑完一轮
> 场景会把结果行【自动追加】到下方表格；人工补录也写这里，不另开文件。

## 口径

| 项 | 口径 |
|---|---|
| 工具 | wrk（三场景 Lua：`scripts/bench/direct.lua` / `plugins.lua` / `dispatch.lua`） |
| 场景 | `direct` = 无插件直通路由；`plugins` = 全局插件链全开（种子仅 `metrics` 一个观测插件——S23 单链化（ADR-022）后成对 `-post` 行已合并，`V1.0.0__init_schema.sql:347` 种子只有 metrics 一行，`--full` 再启用其余内置插件）；`dispatch` = 分发路由 → 两个子路由轮转 |
| 档位 | 2 线程 × 50 / 200 并发，每档 60s（`--duration` 可覆盖） |
| p50/p99 | wrk `latency:percentile()`（微秒 → 表内换算 ms，保留 2 位） |
| 环境 | 结果行注明目标栈（dev 本机 / compose 容器）与机器口径；跨环境行不可直接对比 |
| 上游 | `deploy/bench-upstream.py`（127.0.0.1:18093 回显，网关容器形态走 `host.docker.internal`） |

## 结果表

<!-- bench.sh 会在本表下方追加行，勿改列序：日期 | 场景 | 并发 | req/s | p50(ms) | p99(ms) | socket错误 | 目标栈 -->

| 日期 | 场景 | 并发 | req/s | p50(ms) | p99(ms) | socket错误 | 目标栈 |
|---|---|---|---|---|---|---|---|

> 本表当前为空（压测需独占窗口实播，未在 CI 跑）。生成方式：先起目标栈
> （dev 9300/9301 或 compose 19300/19301）并装好 wrk，然后跑
> `scripts/bench/bench.sh`（冒烟口径先 `--duration 10` 短跑），结果行由脚本
> 自动追加到本表；参数与退出码约定见下节与脚本头注。

## 使用

```bash
# 前置：wrk（缺则 brew install wrk）、目标栈已起（dev 9300/9301 或 compose 19300/19301）
scripts/bench/bench.sh                                   # 三场景 × 两档 × 60s
scripts/bench/bench.sh --scenario direct --conc 50       # 单场景单档
scripts/bench/bench.sh --gateway-port 19300 --admin-port 19301 --upstream-base http://host.docker.internal:18093
scripts/bench/bench.sh --full                            # plugins 场景启用全部内置插件
```

退出码约定见 `scripts/bench/bench.sh` 头注（3 = 环境问题，如 wrk 未装）。
