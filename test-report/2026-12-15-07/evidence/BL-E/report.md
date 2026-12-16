# BL-E 监控大盘（/v2/monitor）R3 —— N2 修复验证（HEAD 46828e1）

## 结论
**N2 判定：部分修复**。R2 三症状（RULE 行清零 / order 上浮 / user 6 发吞没）与顺序依赖全部
消失（真两阶段聚合 + listRoutes 补 id 次级键生效，换序两轮逐行差值映射完全一致），**但双算
仍在且从「仅 demo」泛化为「全部流量」**：RULE 行自持值（aggregated:false）与父 DISPATCH 行
merged=后代和（aggregated:true）并存，Monitor.vue sumHits 对全行求和无排除 → **KPI/环状/
5xx 桶/行和恒 = 2×实际**（基线 12 vs Redis 6、两轮实验各行和 +26 vs 实际 +13、终态 64 vs 32，
三个一致时刻全部恰 2.0 倍）。D-02 写侧无回归。12 检查全过；console error 0、意外 4xx/5xx 0、
监控 API 42 次全 2xx；页面登录 1 次（+curl 登录 1 次），无 429、无被踢。

## N2 修复验证专节（主验，受控实验重放）
### 实验设计
- 流量全部走 9300 数据面，1.05s 间隔串行，全部 502/50200：
  - Round A：order×6（Host:api.example.com /api/order/list）→ user×3（/api/user/list）→ demo×4（Host:a.demo.example.com /demo/anything）
  - Round B（换序）：demo×4 → user×3 → order×6
  - 基线残量 6 发（demo 2 / order 1 / user 3，22:26 部署后他人所打）→ 全程差值法隔离，终态账全平（32 = 基线 6 + 本实验 26）
### 三源对账表（Round A 读数时刻，同快照节拍）
| 源 | 读数 | 分解 |
|---|---|---|
| Redis `gateway4j:metrics:routes`（真值） | total=16（3 发滞留未刷，终态 32） | /api/order/**=7（1基线+6）、/api/user/**=6（3+3）、/demo/**=3（2+1，另 3 发滞留） |
| 监控接口 traffic-summary | 行和=32 = **2×16** | -100=13(merged) + -202=7(own) + -201=6(own) + -101=3(merged) + -204=3(own)，SERVICE 4 行全 0 |
| 页面 KPI / 环状 / 5xx 桶 | 32 = **2×16** | KPI「近24h请求」32、环 32、5xx=32(100%)；徽标「请求总量」=16（SSE 原始 Redis 值，同屏自证 2×） |

终态同一口径：Redis 32 / 接口行和 64 / 页面 64（仍 2.0×）；Round B 时刻：Redis 28 / 行和 56 /
页面 64（晚拍，刷出后与终态一致，仍 2.0×）。三源互相一致，偏差只在「对实际发送数」恒 2 倍。
### 逐行差值（两轮换序，映射完全一致 → 顺序无关性 PASS）
| 行 | Round A 差值 | Round B 差值 | 语义 |
|---|---|---|---|
| -202 /api/order/** | +6 | +6 | RULE 行自持（R2「清零」已修） |
| -201 /api/user/** | +3 | +3 | RULE 行自持（R2「6 发吞没」已修） |
| -204 /demo/** | +4 | +4 | 无子分发行自持 |
| -100 api.example.com | +9 | +9 | 父行 merged=后代和 → **与 RULE 行重复计一次** |
| -101 *.demo.example.com | +4 | +4 | 同上（R2 demo 双算未修，且现在全流量双算） |

行和差值两轮均 +26 = 2×13； firing 顺序改变不影响任何一行落点（两阶段聚合结构性去顺序化）。
### 核对口径逐项
- 行和 == 实际发送数：**FAIL**（+26 vs +13，恒 2 倍）
- RULE 行不再清零：**PASS**（-202/-201/-204 全部自持 >0）
- -101/-204 不再双算：**FAIL**（demo 仍双算，且泛化到 order/user）
- 顺序无关（换序两轮）：**PASS**
### 根因（代码定位）
- RouteTrafficSummaryService.aggregateDispatchRows 第二阶段：RULE 行 totals==0 且 own>0 → 保留
  自身值 aggregated:false（注释「由其计入 KPI」）；父 DISPATCH 行 merged=own+后代和、aggregated:true。
  两类行同时进入 Monitor.vue sumHits（src/views-v2/monitor/Monitor.vue:296，reduce 全行、无
  aggregated/父子排除）→ 前后端口径不齐，每发流量恰计两次。
- 修复方向二选一：① 接口保持现状，前端 KPI/环/桶求和排除 aggregated:true 的父行（或只按
  非 aggregated 叶子行求和）；② 父行不再 merge 后代和（只标 aggregated 供钻取），行和自然=实际。
  无论哪种，「-100/-101 父行展示子树合计」与「KPI 行和=实际」不能同时靠全行求和达成。
### D-02 写侧不回归抽查
Redis field 仍全路由模式：/api/order/**、/api/user/**、/demo/**（#实例后缀），无任何具体路径
field（/api/order/list#、/api/user/list#、/demo/anything# 均 0 命中，n2-redis-roundA/B.txt）。
**D-02 修复保持，无回归。**

## 用例结果表（12 检查，R2 口径精简）
| # | 用例 | 结果 | 证据（/tmp/gw4j-regress3/BL-E/） |
|---|---|---|---|
| 1 | 冷加载全卡渲染 + 指标源横幅「未接入」 | PASS | 01-baseline.png |
| 2 | KPI 基线读数（12/0/—/100.00%/0） | PASS（12=2×Redis 6，即 N2 残留本身） | 01 + kpi-baseline.json |
| 3 | 打流量 5s 内更新 | PASS（Round A 2s、Round B 1.5s，自动刷新各 1 tick） | 02-after.png / 02b-after-reversed.png + n2-page-roundA/B.json |
| 4 | 状态码分布出现样本 | PASS（5xx=64 100%，终态） | 03-status-dist.png + 10-ring.png |
| 5 | 慢路由 Top5 渲染 | PASS（5 行「暂无样本」=快照 p95 null；行序随 hits 重排正常） | 04-slow.png |
| 6 | 上游健康（PUBLISHED 2 行不可达 warn +「2 个上游不可达」；DRAFT 不进榜） | PASS | 05-upstream.png |
| 7 | 时间范围三档（active 档正确、双图渲染、峰值戳随档变 22:36→00:35→12-09 00:35） | PASS | 06/07/08-range-*.png + range-switch.json |
| 8 | 自动刷新开关（默认开；关 12s 冻结；开恢复） | PASS | 09-autorefresh(-off).png |
| 9 | 环状总览随读数变化 | PASS（12→32→64，环有样本） | 10-ring.png |
| 10 | 路由数一致性（徽标 10 = GET /v1/routes 树 10 节点） | PASS（本轮比较取数已去「路由数」前缀，无 R2 假 flag） | 11-consistency.png + api-tree.json |
| 11 | 接口 vs 页面一致性（行和=KPI=环=64） | PASS（口径内部一致；对「实际」恒 2× 即 N2 残留） | n2-api-vs-ui.json |
| 12 | console error / 意外 4xx-5xx | PASS（0 / 0；监控 API 42 次全 2xx） | summary.json |

## 失败与定性
- 【产品缺陷（N2 残留，主验线）】双算泛化：RULE 行自持 + 父 DISPATCH 行 merged 并存、前端全行
  求和 → KPI 请求总量/环状/5xx 桶/分行父行读数恒 2×实际。定性=**产品缺陷**（修复引入的口径不齐，
  非测试资产/环境因素）；波及同 R2：KPI 请求总量、环状、状态码桶、慢路由父行值。三源对账实锤
  见 N2 专节。R2 已修三症状（清零/上浮/吞没）确认不再复发。
- 【测试资产过时（轻微，非阻塞）】gateway4j-admin-ui 的 02-dashboard.spec.ts 仍未随修复重写
  （本轮沿用 R2 处置：独立 run.mjs 覆盖同口径 12 检查，spec 未执行）。
- 【脚本侧（本轮自用，非产品）】run.mjs 的 dump() 会追加 .json 后缀 → JSON 证据曾落成
  *.json.json，Round B 差值步曾因此 ENOENT 中断；数据完整（offline 从 *.json.json 回收重算），
  证据文件已统一改名；由此产生的重复 FAIL 截图已删。run.mjs 未重跑（读数已三源闭环）。

## 环境备注
- 流量：9300 数据面共 26 发（13+13，全 502/50200，逐发记录 n2-traffic-roundA/B.json），全部进
  计量；未打管理 API 写操作、未动路由/插件配置、未建业务数据（树 10 节点=基线）→ 无 offline→delete
  清理项。Redis 终态 32 = 基线残量 6（demo2/order1/user3，22:26 部署后他人所打，疑似其他 BL 线
  或冒烟）+ 本实验 26，逐 field 账全平：demo 2+4+4=10、order 1+6+6=13、user 3+3+3=9。
- 快照 5s 节拍陷阱：数据面指标落 Redis 是 5s 一刷（mid-dump 曾见 16/28，终态 32）；三源对账必须
  取「同一时刻」读数，否则滞留会被误读为计数丢失。key TTL 60s 且 5s 续期，常活（R2 观察一致）。
- 登录：页面会话 1 次（attempts=1）+ curl 登录 1 次（traffic-summary/树对账取 token），未触 429，
  无 reload 被踢/互顶复现。
- 指标源形态=未配 Prometheus → 快照兜底（横幅「未接入」）；时序 60 点仍全 0、双图平线（gateway 级
  快照按 normalizePath(null) 读「unknown」永不命中，与 R1/R2 一致，非本轮回归）。
- R2 转交观察 O3（副标题「Prometheus 采集」与「未接入」并存）/O4（时间范围切换不写 URL）本轮
  12 检查口径未含、未专项复测；截图 06-08 内可见峰值戳随档变（口径正常部分）。
- 证据 13 张 PNG（逐张 Read 验证非白屏）+ 13 JSON + 3 redis txt + run.log/run.mjs，目录
  /tmp/gw4j-regress3/BL-E/。token.txt/login.json 为本轮临时凭据，报告完成后可随目录清理。
