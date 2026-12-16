# BL-F2 数据面·生命周期与热更新（第三轮回归 R3-F1/F2）

环境：9301 admin=47522 / 9300 gateway=47629（jar=46828e1 构建，22:26 部署；代码 HEAD=46828e1，RouteService 仅 listRoutes 排序 +id、RouteTrafficSummaryService 聚合序、UI 侧 useRouteActions 发布带 change_description——引擎未动）。
登录 1 次（token 顶层 access_token）。判据全部用状态码/信封/落库/日志/审计行，未用计量计数。
基线核对（psql）：routes_active=10（published=7）/ plugins=9 / bindings_live=10 / e2e_% 活行=0；audit PUBLISH_ROUTE=71；gateway 日志 Config loaded=41 行——清场目标一致。
证据目录：/tmp/gw4j-regress3/BL-F2/{01-d08,02-pubdesc,03-hotupdate,04-d05}/

## 结论行
- D-08【不回归】：POST /v1/routes 带 snake_case predicates+filters 原样落库回读（R2 修复口径保持）。
- 发布描述链路【生效】：publish 带 change_description（snake_case 输入）→ audit_log PUBLISH_ROUTE args_json 落原文（对照 R2-F2 无此参数口径）。
- 热更新【通过】：发布/摘除推送在请求内完成（时延样本见实验 3），探针 50200↔40400 即时翻转。
- D-05 现状【维持待产品裁决】：host+/** 捕全对独立 BACKEND 的遮蔽仍存在（实验 4）。

## 实验 1：D-08 不回归（/tmp/gw4j-regress3/BL-F2/01-d08/）
POST /v1/routes（snake_case，predicates=["Method=GET,POST"] + filters=["StripPrefix=1"]）建 e2e_blf3r3_d08（BACKEND /e2e/blf3r3-d08/**，DRAFT）：
- POST 响应即回 predicates=['Method=GET,POST'] filters=['StripPrefix=1']（http 200）。【post-response.json / post-body.json】
- GET /v1/routes/{id} 回读一致。【get-after-post.json】
- DB 行：gw_route_predicate [Method=GET,POST] is_deleted=0 sort=0；gw_route_filter [StripPrefix=1] is_deleted=0 sort=0。【db-rows.txt】
- 代码侧（只读）：RouteController 创建分支 D-08 注释仍在（sanitize + requireDefinitionLength + 落库），46828e1 未触及。
- 定性：D-08【不回归】（id=2132865957698387970）。

## 实验 2：发布描述链路（/tmp/gw4j-regress3/BL-F2/02-pubdesc/）
对同一路由 POST /publish，body={"change_description":"R3-BLF2 发布描述链路验证：snake_case 字段原文落审计"}：
- 发布 http 200，status DRAFT→PUBLISHED，config_version 0→1。【pub-response.json】
- audit_log id=686 action=PUBLISH_ROUTE target_id=2132865957698387970 actor=admin result=SUCCESS；args_json=[2132865957698387970,{"changeDescription":"R3-BLF2 发布描述链路验证：snake_case 字段原文落审计"}] —— **原文逐字落审计**。【audit-row.txt】
- 机制（只读）：PublishRequest record 组件 changeDescription（snake_case 输入自动绑定）经 @Auditable logArgs 序列化进 args_json；RouteService.publishRoute(id, changeDescription, actor) 透传。controller 注释「落版本快照」实际无版本快照表（无 gw_route_version），change_description 仅存审计 args_json —— 与 R2-F2「无此参数」对照，本轮参数已生效。
- 定性：描述链路【生效】（API 侧；UI 侧归 BL-C）。

## 实验 3：热更新时延（/tmp/gw4j-regress3/BL-F2/03-hotupdate/）
建 e2e_blf3r3_fwd（BACKEND /e2e/blf3r3/** → 127.0.0.1:9391 死上游，id=2132866406526664705）。测法同 R2 v2：curl 完成时刻（t0+time_total）vs 日志新 Config loaded 行时间戳，delta=Config loaded −响应；每事件恰 +1 行（43→51 全程核对，无双打；**新观察：建路由也触发一次 reload**，line 43 routes=11→12 published 不变）。
- 发布 4 样本：pubA +14.7 / pubB +10.2 / pubC +13.8 / pubD +13.7 ms。
- 摘除 4 样本：offA +15.9 / offB +11.3 / offC +10.0 / offD +12.1 ms。
- 对照 R2（-17~-27ms，响应返回前）：本轮样本全在响应返回后 +10~+16ms——**量级一致（<20ms 级、请求完成瞬间生效），方向随线程调度摆动**（推送线程 gw4j-config-push-1/2 与响应序列化并发，孰先孰后不构成语义差异）；非回归。
- 探针翻转：发布后 GET /e2e/blf3r3/x → HTTP 502 code=50200 route_id=2132866406526664705（新路由 id，信封归因正确）【req-after-publish.json】；下线后同请求 → HTTP 404 code=40400【req-after-offline.json】。
- 网关日志佐证：「Upstream unreachable for route 2132866406526664705 uri …/e2e/blf3r3/x — responding 502 (50200): Connection refused: /127.0.0.1:9391」。
- 定性：热更新【通过】（发布/摘除均在秒级以内 ≈15ms 生效，翻转与归因正确；样本 8 发 + 探针 2 发）。

## 实验 4：D-05 现状复核·轻（/tmp/gw4j-regress3/BL-F2/04-d05/）
自建独立 BACKEND e2e_blf3r3_s（/e2e/blf3r3-s/**，无 host，DRAFT→发布，id=2132866776611078146）：
| 探针 | 请求 | 结果 | 判读 |
|---|---|---|---|
| a | Host=api.example.com × /e2e/blf3r3-s/x | 404/40401 route_id=-100 | 种子 /** 捕全 DISPATCH 仍遮蔽独立 BACKEND（「分发路由无匹配分支」）——与 R2 同型（R2: route_id=自建 h1） |
| a2（对照） | Host=other.test × /e2e/blf3r3-s/x | 502/50200 route_id=2132866776611078146 | 路由本身已注册可直达（502 仅死上游） |
- 机制未变（R2 已核）：SCG order 层 DISPATCH 恒先于 BACKEND，无 host 的 BACKEND 进入域内 host 的 /** 影子。46828e1/54c93e0 均未触及类型序。
- 定性：D-05 现状【维持】——「host+/** 捕全对独立 BACKEND 的遮蔽保留，是否缺陷待产品裁决」状态不变（本轮为 R3-F1 矩阵 20 格同构结论的又一次独立复现）。

## 定性汇总（三选一）
| 项 | 结论 | 机制/证据 |
|---|---|---|
| D-08 POST 丢 filters/predicates | 【不回归】 | POST/GET 回读 + DB 行在位（RouteController D-08 分支未被动） |
| 发布描述链路（change_description） | 【生效】 | audit_log args_json 原文逐字落库（snake_case 输入→record 组件→@Auditable logArgs）；对照 R2-F2「无此参数」口径 |
| 热更新（发布/摘除） | 【通过】 | 8 样本 +10~+16ms（响应后）/ R2 为 -17~-27ms（响应前）——量级一致、方向为线程调度摆动；探针 50200↔40400 翻转、route_id 归因正确 |
| D-05 host+/** 捕全遮蔽独立 BACKEND | 【维持待产品裁决】 | Host=api.example.com → 40401 route_id=-100；Host=other.test → 50200 直达（类型序 DISPATCH<BACKEND 未动） |
| 新观察 | 【记录】 | ①建路由/删除路由也各触发一次 Config loaded（每写事件 +1 行，无双打）②change_description 仅存审计 args_json，无版本快照表可落 |

## 清场核对（psql + 日志 + Redis 只读）
- 三探针路由 offline→delete 全 200；gw_route 行 e2e_blf3r3% 残 3 行全 is_deleted=1 status=OFFLINE（软删口径）；其 filter/predicate/condition/binding 活行全 0。
- routes_active=10（published=7）/ plugins=9 / bindings_live=10 / e2e_% 活行=0 —— 与开测基线逐项一致。
- 网关末次 Config loaded（23:54:37.840）：routes=10 (published=7) conditions=8 plugins=9 bindings=10 —— 与基线一致；全程 17 写事件恰 17 行 Config loaded（无 v1 式假值风险，无双打复现）。
- Redis（只读未动）：gateway4j:metrics:routes 现 5 fields = 3 种子 + /e2e/blf3r3/**、/e2e/blf3r3-s/**（host 后缀 zhujiatiandemacbook-pro.local:9300）——**blf3r3 残留 2 fields 未删**（按指令只记录）；d08 无残留（未打流量不落 field）。全库 scan *blf3r3* 仅此 2 fields；另观察 R2 轮 5 个 blf2* 残留 fields 已消失（本轮栈 22:26 重部署/清理所致，未深究）。

## 环境备注
- 登录 1 次（HTTP 200，token 顶层 access_token，无 429）；管理端写操作 19 次（3 建 + 6 发布 + 6 摘除 + 3 删 + 1 读）全程无 429/10500；数据面探针 4 发（blf3r3/x ×2、blf3r3-s/x ×2）。
- 9391 统一作死上游（全程 Connection refused 符合预期）；未动种子、未启用 rate-limiter/dingtalk、未改任何代码/迁移/引擎配置；gateway 日志只读；Redis 全程只读（HKEYS/SCAN/HLEN）。
- 时延测法与 R2 v2 相同（t0+time_total vs 日志毫秒时间戳），本轮还逐行核对了 41→58 的 +1 行/事件对应关系，排除 R2 v1 式假值。
- 证据文件：01-d08/{post-body,post-response,get-after-post,db-rows}；02-pubdesc/{pub-body,pub-response,audit-row}；03-hotupdate/{measure.sh, req-pubA..D/offA..D, req-after-publish, req-after-offline, fwd-body, create-response}；04-d05/{s-body,create-response,pub-response,req-apihost,req-otherhost}；login.json、redis-metrics-fields.txt。
