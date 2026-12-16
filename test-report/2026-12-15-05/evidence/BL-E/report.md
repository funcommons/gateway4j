# BL-E 监控大盘（/v2/monitor）R2 —— D-02 复测（HEAD 54c93e0）

## 结论
**D-02 判定：部分修复**。写侧归因键已修好（Redis field=路由模式，双证齐），读取侧能命中，
但展示层 S17-B3 分发行聚合在四层模型下产生**顺序依赖吞没 + 双算**（新发现产品缺陷 1 条，D-02 残留）。
流程 12 检查全过（2 项脚本 flag 为假系脚本比较 bug，人工复核 PASS）；O1 改善、O2 代码改善未复现、
O3/O4/O5 没变。console error 0、意外 4xx/5xx 0、监控 API 28 次全 2xx；页面登录 1 次。

## D-02 验证专节
### 双证一：Redis field 形态（redis-metrics.txt / redis-metrics-probe-baseline.txt）
- field 已从上轮「具体请求路径#实例」变为「路由模式#实例」，且无任何具体路径 field：
  - `/api/order/**#…:9300` total=11（-202 单跳分发，502×10+探针 1）
  - `/api/user/**#…:9300`（-201 单跳+StripPrefix，502）
  - `/demo/**#…:9300`（-101→-204→-302 多跳分发，502）
- 上轮的 `/api/order/list#…` 形态消失；40400 探针（/e2e/blx2/__none__）无 field（见 O5）。
### 双证二：监控接口 vs 页面读数（api-vs-ui.json / kpi-baseline.json / kpi-after.json）
- 打流量 502×10 后 5s 内页面读数变化：近 24h 请求 3→13、环状 3→13、5xx 桶 3→13（100%），
  自动刷新 1 tick，无需手动刷新（changedAt=5s，refreshTicks=1）。
- traffic-summary API total=13 = 页面 KPI 13；errors=13 = 页面错误率 100.00%（13/13）；
  c5xx=13 = 页面「5xx=13 (100%)」；p95 API null = 页面「—」。四处全一致。
### 未修尽：展示层归因缺陷（D-02 残留，新发现，受控实验实锤）
- 读取侧 snapshotRows 可把 field 等值命中到 RULE 行，但 aggregateDispatchRows（S17-B3）把
  DISPATCH 行覆盖为「后代之和」，且**循环内立即写回**（与代码注释「两阶段…统一写回」不符，
  RouteTrafficSummaryService.aggregateDispatchRows）；四层模型 SERVICE 行 path=NULL →
  field 只可能命中 RULE/无子分发行，于是：
  - (a) RULE 行被清零：/api/order/**、/api/user/** 两行 hits=0（自身命中值被后代 0 覆盖）；
  - (b) 顺序依赖上浮：order 的 11 发上浮到 -100 域名行（-100 先于 -202 处理）；user 的 6 发
    **全吞**（-201 sort_order=0 且 id -201<-100，先于父级被清零；listRoutes 仅 ORDER BY
    sort_order ASC 无次级键，RouteService.listRoutes:95）；
  - (c) 双算：/demo/** 命中值既留在 -204 行（按 parent 无子 → aggregated:false 不覆盖），
    又聚合进 -101 行（-204 是它的 parent 子行）→ 同一流量计两次。
- 受控实验（redis-attribution-experiment.txt）：user×3+demo×1 后 KPI 行和=19 vs 实际 21
  （user −6 吞没、demo +4 双算，净 −2）；上轮 13=13 纯属巧合（user −1 与 demo +1 恰好抵消）。
- 波及：KPI 请求总量、分行读数、慢路由行值均失真（方向随流量组合与 sort_order 而变）。
### 直连 BACKEND 场景
- 种子不可构造：SERVICE 行 path=NULL 且无谓词 → 不注册 SCG（-304 还是 DRAFT）。
- 代码走查：若 SERVICE 行带非 path 谓词被 SCG 直连，routeId=BACKEND（path=NULL）且无
  dispatchPath → attr 缺失 → field=具体路径 → 仍断（残留风险，本轮无法验证）。
### 顺带复核（上轮转介 BL-F）
- /api/user/list 40401「分发无匹配分支」已修复：dispatchFrom 保留 SCG 匹配结果（D-05），
  现 Host:api.example.com 打 /api/user/list 返回 502/50200（上游 8081 未起，预期）。

## 用例结果表（流程 12 检查）
| # | 用例 | 结果 | 证据（/tmp/gw4j-regress2/BL-E/） |
|---|---|---|---|
| 1 | 冷加载全卡渲染+指标源横幅「未接入」 | PASS | 01-baseline.png |
| 2 | KPI 基线读数（3/0/—/100.00%/0） | PASS | 01 + kpi-baseline.json |
| 3 | 打流量 502×10+404×5 → 实时刷新 → 读数变化 | PASS（5s 变化，3→13） | 02-after.png + kpi-after.json |
| 4 | 状态码分布出现样本 | PASS（5xx=13 100%） | 06-status-dist.png |
| 5 | 慢路由 Top5 渲染 | PASS（5 行「暂无样本」=快照 p95 null，同上轮） | 07-slow.png |
| 6 | 上游健康（PUBLISHED 2 行不可达 warn；DRAFT 不进榜=设计） | PASS | 08-upstream.png + api-route-status.json |
| 7 | 时间范围三档（参数 time_range/granularity 正确、图渲染、峰值戳随档变） | PASS | 09/10/11-range-*.png + range-switch.json |
| 8 | 自动刷新开关（默认开；关 12s 冻结；开恢复） | PASS | 12-autorefresh(-off).png |
| 9 | 环状总览随读数变化 | PASS（13，环有样本） | 13-ring.png / 13-ring-page.png |
| 10 | 路由数一致性（徽标 10 = GET /v1/routes 树 10 节点） | PASS（脚本 flag 假=取数带「路由数」前缀的比较 bug） | 14-consistency.png + api-tree.json |
| 11 | 监控接口 vs 页面一致性（hits/err/c5xx/p95） | PASS | api-vs-ui.json |
| 12 | console error / 意外 4xx-5xx | PASS（0 / 0；监控 API 28 次全 2xx） | summary.json.json |

## 优化观察对照（O1~O5）
- **O1 改善（修复生效）**：FcPopover 增加 document 级 Escape 关闭（54c93e0）。实测打开
  「指标源」Popover → 按 Esc → 关闭成功（03-popover-esc-open.png → 03-popover-esc.png）。
- **O2 改善（代码已改，运行时未复现触发）**：Monitor.vue watch(streamMode) 改为仅 idle 清
  streamSummary（降级保留最后已知值）。本轮 SSE 全程 live，徽标 请求总量13/异常路由3/路由数10
  从未清 —；降级态未强制触发（记录即可）。
- **O3 没变**：页头副标题仍「网关级与路由级指标聚合 · Prometheus 采集」，与「指标源：未接入」
  并存（04-subtitle.png；54c93e0 未改措辞）。
- **O4 没变**：时间范围切换仍不写 URL（05-range-url.png，urlBefore==urlAfter），刷新回默认档。
- **O5 没变（现状记录）**：40400×5（blx2）+40401 完全不进计量：Redis 无 blx2 field、c4xx 桶
  恒 0（本轮 fail-fast 4xx 共 11 发）；fail-fast 不进插件链，是否要覆盖需产品裁决（ADR-015）。

## 失败与定性
- 【产品缺陷（D-02 残留，新发现）】展示层分发行聚合未适配四层模型：
  aggregateDispatchRows 覆盖 RULE 行命中值 + 循环内写回顺序依赖（listRoutes 仅 sort_order ASC
  无次级键）+ 无子分发行双算。定性=产品缺陷；波及 KPI 请求总量与分行读数（19 vs 21 实锤）。
  建议：聚合改真两阶段（快照阶段先记 row 自身值，聚合只加 BACKEND/无 path 后代），或分发行
  展示 max(自身命中, 后代和)；补 listRoutes 次级排序键。
- 【产品缺陷已修】D-02 写侧归因键（具体路径 → 路由模式）：修复生效，双证见上。
- 【测试资产过时】02-dashboard.spec.ts 未随 54c93e0 重写（mtime 12-11）：3 处 goto
  /v2/overview 死路由（139/150/221 行）不可跑；monitor 用例锚点（mon-ring-total /
  mon-slow-card / mon-last-refresh 等 31 处 mon-* 引用）仍对得上现页。本轮以独立脚本
  run.mjs 覆盖同口径 12 检查，spec 原样未执行（见 spec-02-disposition.txt）。
- 【脚本侧（非产品）】run.mjs 三处比较 bug：patternFields 正则漏 `/`、errMatch 把错误「率」
  与错误「数」直比、badge 取 textContent 带「路由数」前缀——均不影响人工判定，已按证据文件
  人工复核定 PASS。
- 【新观察（轻微）】上游健康卡对「不可达」上游显示 1~2ms 探测耗时（快失败时间），易误读为
  低延迟；建议不可达态隐藏 ms 或显示「—」。

## 环境备注
- 打流量全部走 9300 数据面，共 32 发：脚本 15（502×10 + 404×5）+ 前置探针 9（502×3+40400×6）
  + 归因受控实验 8（user×5+demo×3）。进计量 21 发（与 Redis field 合计吻合）；fail-fast 11 发
  不进计量（O5 现状）。未打管理 API 写操作、未动路由/插件配置、未建业务数据（树 10 节点=基线）。
- 登录：页面会话 1 次（脚本 attempts=1）+ curl 登录 6 次（活体复核与受控实验取 token，
  分散在数分钟内未触 429）；无 reload 被踢竞态复现。
- 指标源形态=未配 Prometheus → 发布快照兜底；快照 5s 节拍写 Redis、EXPIRE 60s。
- 时序 60 点仍全 0：gateway 级快照兜底按 normalizePath(null)=「unknown」读 field，永不命中
  （与上轮一致，非本轮回归）；双图仍渲染平线。
- 证据 19 张 PNG（逐张 Read 验证非白屏）+ 9 JSON + 3 redis txt + spec 处置 txt + run.log/run.mjs，
  目录 /tmp/gw4j-regress2/BL-E/。本线无 offline→delete 清理项（未建任何路由/插件）。
