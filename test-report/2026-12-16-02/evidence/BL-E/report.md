# BL-E 监控大盘（/v2/monitor）R4 —— N2 双算收口验证（HEAD 019da6e）

## 结论
**N2 判定：修复生效**。R3 残留的「每发流量恒 2×」已收口：Monitor.vue 新增 `leafTraffic`
（过滤 `aggregated:true` 父行，R3 建议方向①）后，KPI 请求总量 / 环状 / 5xx 桶 / 错误率 /
慢路由 / 接口对账全部回到真值——基线 5=5=5、Round A 18=18=18、终态 31=31=31（Redis=叶子行和=页面），
三个一致时刻比率全部恰 1.0（R3 为 2.0）。R2-N2 三症状（清零/上浮/吞没）与顺序依赖保持不复发。
D-02 写侧无回归。12 检查 12/12 PASS；console error 0、意外 4xx/5xx 0、监控 API 50 次全 2xx；
页面登录 1 次，无 429、无被踢。

## N2 修复验证专节（主验，受控实验重放）
### 实验设计
- 流量全部走 9300 数据面，1.05s 间隔串行，全部 502/50200：
  - Round A：order×6（Host:api.example.com /api/order/list，-202 链）→ user×3（/api/user/list，-201 链）→ demo×4（Host:a.demo.example.com /demo/anything，-101→-204 链）
  - Round B（换序）：demo×4 → user×3 → order×6
  - 基线残量 5 发（demo1=本轮栈探测 / user2 / order2=他人所打，updated_at 同刻）→ 差值法隔离；
  - R3 的 5s 节拍滞留坑本轮已消：打完固定 settle 6s 让 5s 刷写落盘，再三源同刻取数。
### 三源对账表（同刻读数）
| 时刻 | Redis `gateway4j:metrics:routes` | 监控接口（叶子行和，排除 aggregated:true） | 页面 KPI / 环 / 5xx 桶 | 发送累计 |
|---|---|---|---|---|
| 基线 | 5（demo1/user2/order2） | 5（全行和 10=2×5，父行 merged 仍在） | 5 / 5 / 5xx=5(100%) | — |
| Round A 后 | 18 = 基线5+13 | 18（差值 +13 = 发送 13） | 18 / 18 / 18(100%) | 13 |
| Round B 后（终态） | 31 | 31（差值 +13 = 发送 13） | 31 / 31 / 31(100%) | 26 |
- **验收口径：行和 == Redis 总数 == 实际发送数 → PASS**（两轮差值均 13=13=13，页面=接口=Redis）。
- 徽标「请求总量」（SSE 原始 Redis 值）与 KPI 同值（18/31），同屏自证不再 2×。
- 接口全行和仍 62=2×31——这是既定接口契约（父 DISPATCH 行 merged=后代和、供钻取，
  RouteTrafficSummaryService L181-260 注释明示），非缺陷：前端消费侧已排除。
### 行结构检查（机制确认，以实测为准）
- RULE 行自持、`aggregated:false`：-202 /api/order/**=14、-201 /api/user/**=8、-204 /demo/**=9（终态，含基线）。
- 父 DISPATCH 行 merged=后代和、`aggregated:true`：-100 api.example.com=22（=order14+user8）、
  -101 *.demo.example.com=9（=demo9）、-203 /api/pay/**=0（无流量不聚合，恒 false 语义不受扰）。
- 前端 `leafTraffic = traffic.filter(s.aggregated !== true)`（Monitor.vue L296-298）排除父行，
  sumHits / meanP95 / sumErrors / 慢路由 ranked / donut counts 五处全部换用 → RULE 行与父行不再同时计入。
- 逐行差值（两轮，映射完全一致 → 顺序无关 PASS；raw JSON 比对 false 为 -201/-204 行序漂移所致，
  键序无关比对 true，证据 n2-experiment.json rowDeltaA/B）：
  -202=+6、-201=+3、-204=+4（RULE 自持）；-100=+9（order6+user3）、-101=+4（demo4，父行 merged，UI 不计）。
- D-02 写侧不回归抽查：Redis field 仍全路由模式（/demo/**、/api/user/**、/api/order/** #实例后缀），
  具体路径 field（/api/order/list# 等）两轮 0 命中（n2-redis-roundA/B.txt grep=0）。**D-02 保持，无回归。**
### 核对口径逐项
- 行和 == Redis == 实际发送：**PASS**（两轮 +13=+13=13；终态 31=31=26+基线5）
- RULE 行不再清零：**PASS**（-202/-201/-204 自持 >0）
- 父行不再重复计入 KPI：**PASS**（aggregated:true 被 leafTraffic 排除；KPI/环/桶/慢路由全对齐真值）
- 顺序无关（换序两轮）：**PASS**（键序无关逐行差值完全一致）

## 用例结果表（12 检查，R3 同款）
| # | 用例 | 结果 | 证据（/tmp/gw4j-regress4/BL-E/） |
|---|---|---|---|
| 1 | 冷加载全卡渲染 + 指标源横幅「未接入」 | PASS | 01-baseline.png |
| 2 | KPI 基线读数（5/0/—/100.00%/0） | PASS（5=Redis 5=叶子行和 5，R3 此处 2× 即 N2，现已平） | 01 + kpi-baseline.json |
| 3 | 打流量 5s 内更新 | PASS（Round A 3s、Round B 3s，页面 tick 1-2 次内追平接口读数） | 02-after.png / 02b-after-reversed.png + n2-page-roundA/B.json |
| 4 | 状态码分布出现样本 | PASS（5xx=31 100%，终态） | 03-status-dist.png |
| 5 | 慢路由 Top5 渲染 | PASS（5 行「暂无样本」=快照 p95 null；行序随 hits 重排正常：order 上浮） | 04-slow.png |
| 6 | 上游健康（PUBLISHED 2 行不可达 warn +「2 个上游不可达」；不可达行延迟 ms 已隐藏（同 commit D2 修复项，实测生效）；DRAFT 不进榜） | PASS | 05-upstream.png |
| 7 | 时间范围三档（active 档正确、双图渲染、峰值戳随档变 10:46→12-15 12:45→12-09 12:45） | PASS | 06/07/08-range-*.png + range-switch.json |
| 8 | 自动刷新开关（默认开；关 12s 冻结；开恢复） | PASS | 09-autorefresh(-off).png |
| 9 | 环状总览随读数变化 | PASS（5→18→31，环有样本） | 10-ring.png |
| 10 | 路由数一致性（徽标 10 = GET /v1/routes 树 10 节点） | PASS | 11-consistency.png + api-tree.json |
| 11 | 接口 vs 页面一致性（叶子行和=KPI=环=31） | PASS（pageMatchesApi=true；对「实际」比率 1.0） | n2-api-vs-ui.json |
| 12 | console error / 意外 4xx-5xx | PASS（0 / 0；监控 API 50 次全 2xx） | summary.json |

## 失败与定性
- 12 检查零失败；主验线 N2 判定「修复生效」，本轮**无新增产品缺陷**。
- 【定性汇总】N2 双算=产品缺陷（R2 引入、R3 泛化、R4 收口）→ 本轮闭环，无残留缺口；
  D-02 写侧修复保持。R3 转交观察 O3（副标题「Prometheus 采集」与「未接入」并存）/O4（时间范围
  切换不写 URL）本轮 12 检查口径未含、未专项复测（截图 06-08 可见峰值戳随档变，口径正常部分仍在）。
- 【测试资产过时（轻微，非阻塞）】gateway4j-admin-ui 的 02-dashboard.spec.ts 仍未随修复重写
  （沿用 R2/R3 处置：独立 run.mjs 覆盖同口径 12 检查，spec 未执行）。
- 【脚本侧（本轮自用，非产品）】R3 的 dump() 双 .json 后缀坑已在 R4 脚本修正（无 *.json.json 产生，
  无 ENOENT 中断）；rowDelta 顺序敏感导致的 orderIndep=false 假阴性已用键序无关比对复验为 true
  （两轮响应行序确有 -201/-204 漂移，属接口排序随值变化，非产品缺陷——R3 的两阶段聚合已保证落点一致）。

## 环境备注
- 流量：9300 数据面共 27 发（脚本 26=13+13 + 栈探测 1 发 demo@11:41），全 502/50200 逐发记录
  n2-traffic-roundA/B.json；未打管理 API 写操作、未动路由/插件配置、未建业务数据（树 10 节点=基线）
  → 无清理项。Redis 终态 31 = 基线残量 5（demo1/user2/order2，user/order 疑似其他 BL 线或冒烟所打）
  + 本实验 26，逐 field 账全平：demo 1+4+4=9、user 2+3+3=8、order 2+6+6=14。
- 快照 5s 节拍：打完 settle 6s 后读数无滞留（R3 曾见 mid-dump 16/28），三源同刻取数成立；
  key TTL 60s 且 5s 续期常活（roundA ttl=58）。
- 登录：页面会话 1 次（attempts=1），全程用页面内 token 调 API（R3 的 curl 登录本轮省掉），
  未触 429（限流 10/分），无 reload 被踢/互顶。
- 指标源形态=未配 Prometheus → 快照兜底（横幅「未接入」）；时序 60 点全 0、双图平线、峰值 QPS 0
  （gateway 级快照按 normalizePath(null) 读「unknown」永不命中，与 R1/R2/R3 一致，非本轮回归）。
- 慢路由 5 行全部「暂无样本」：本轮流量 p95 快照为 null（同 R3），行序随 hits 重排功能正常。
- 证据：13 张 PNG（逐张 Read 验证非白屏）+ 14 JSON + 3 redis txt + run.log/run.mjs，目录
  /tmp/gw4j-regress4/BL-E/。无 token.txt/login.json（本轮未落盘凭据）。监控数据 TTL≈57s，实验结束后
  Redis 计数将自然衰减，无业务数据残留。
