# BL-E 监控大盘（/v2/monitor）

## 结论
脚本 10 步（12 检查）7 过 / 3 败（3 败同一根因）；新发现产品缺陷 1 条（数据链路级）+ 缺陷候选 1 条（转介 BL-F）+ 资产过时 1 处 + 优化观察 5 条。console error 0、监控接口 4xx/5xx 0；登录 1 次。

## 用例结果表
| # | 用例 | 结果 | 证据（/tmp/gw4j-regress/BL-E/） |
|---|---|---|---|
| 1 | 冷加载全卡渲染+指标源横幅「未接入」 | PASS | 01-monitor.png、01b |
| 2 | KPI 基线读数（全 0 / —） | PASS | 02 + kpi-baseline.json |
| 3 | 打流量 502×10+404×5 → 实时刷新 → 读数变化 | FAIL（90s 恒 0，手动刷新仍 0） | 03/03b + kpi-after.json |
| 4 | 状态码分布出现样本 | FAIL（恒「暂无状态码数据」） | 04 |
| 5 | 慢路由 Top5 渲染 | PASS（全「暂无样本」=快照 p95 null） | 05 |
| 6 | 上游健康（仅 PUBLISHED 进榜；DRAFT 不进=设计） | PASS | 06 + api-route-status.json |
| 7 | 时间范围三档切换（参数正确；URL 不同步=设计） | PASS | 07/08/09 + range-switch.json |
| 8 | 自动刷新开关（默认开；关→冻结；重开恢复） | PASS | 10/10-off |
| 9 | 环状总览随读数变化 | FAIL（总数恒 0，环空态） | 11-ring/11-ring-page |
| 10 | 路由数一致性（SSE 徽标 10=树 10 节点） | PASS | 12 + api-tree.json |

SSE 实测：登录即「实时」（/v1/monitor/stream 200）；13:02:02 一度降级「轮询兜底」三徽标清 —，13:02:07 自恢复——降级/恢复动作按 ADR 设计。

## 失败与定性
- 【产品缺陷 D5｜数据链路回归】监控快照源流量数字恒 0：数据面写 Redis `gateway4j:metrics:routes` HASH field=具体请求路径（`/api/order/list#zhujiatiandemacbook-pro.local:9300`，值 total=15/errors=15 实拍），管理面 `RouteTrafficSummaryService` 按 normalizePath(route.getPath())=`/api/order/**` 精确等值读（MetricsSnapshotReader.matchesPath 192-198 行全等比较）→ 恒 ZERO。根因：metrics 插件 metricPath() 优先读引擎 attr `gw4j:routePathPattern`，但 ca2b16e 四层模型 SERVICE 行 path=NULL，引擎 exposeRoutePathPattern 静默跳过 → 回退具体路径。**四层模型打破指标 path 归因契约**，与是否配 Prometheus 无关。波及：用例 3/4/9、慢路由全空、SSE 请求总量 0，合并 1 条。
- 【缺陷候选（转介 BL-F）】`/api/user/list` → 40401「分发路由无匹配分支」：-201 挂 StripPrefix=1 后分支条件疑似按改写后路径求值（/user/list 不含 /api/user）。只记录不复判，提请复核 StripPrefix 与分支条件求值顺序。
- 【测试资产过时】`02-dashboard.spec.ts` 14 条中 8 条 goto `/v2/overview` 死路由（router 源码 0 命中）→ 不跑、spec 需退役/改写；其余 6 条 monitor 用例 testid 静态核对仍对得上（未执行）。

## 优化观察
1. 「指标源：未接入」FcPopover 展开层 Escape 关不掉，需外部点击才关。
2. SSE 短暂降级瞬间三徽标清成 —（5s 后恢复）；建议降级态保留最后已知值+时间戳。
3. 页头副标题「Prometheus 采集」与「指标源：未接入」并存，措辞略误导（横幅已如实披露）。
4. 时间范围切换不写 URL/查询参数，刷新回默认 24h（低优先级）。
5. 无路由 404（40400）与分发无分支 40401 流量完全不进计量（fail-fast 不进插件链）；若 ADR-015「失败请求进计量」要覆盖此类需产品裁决。

## 环境备注
指标源形态=未配 Prometheus→发布快照兜底，且兜底链路自身断裂（D5）；与流量无关字段活着：上游探测延迟（实时跳动）、路由数、最近刷新时钟、峰值时刻戳。时序 60 点全 0、p50/p95/p99 全 0 三线重合平线（图仍渲染）。打流量 21 发+探路约 15 发全走 9300 数据面；未打管理 API、未动配置；未建业务数据（树 10 节点=基线）。登录 1 次。证据 17 张 PNG + 9 个 JSON + run.mjs/run.log，目录 /tmp/gw4j-regress/BL-E/。
