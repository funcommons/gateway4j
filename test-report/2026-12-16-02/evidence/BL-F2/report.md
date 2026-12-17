# BL-F2 R4 数据面·生命周期与热更新（2026-12-16，HEAD 019da6e）

## 结论行
- D-08【不回归】：POST /v1/routes snake_case predicates+filters 原样落库回读（R2/R3 修复口径保持）。
- 热更新【通过】：发布/摘除推送在响应前后 ≈10ms 级完成（样本见实验 2），探针 50200↔40400 即时翻转；与 R3（+10~16ms）量级一致。
- evictRoute 接线【生效】（019da6e 新点）：删路由瞬间 Redis `gateway4j:upstream:health` 对应 field 即时消失，先于 30s prune 周期（实验 3）。
- D-05 现状【维持待产品裁决】：host+/** 捕全对独立 BACKEND 的遮蔽仍存在（实验 4）。

## 基线（00-baseline/，psql 只读）
routes_active=10（published=7）/ plugins=9 / bindings_live=10 / e2e_% 活行=0 —— 与 BL-F1 存档零漂移。
audit PUBLISH_ROUTE=77（R3 收官 71，其间他人 +6，非本 agent）；gateway 日志 Config loaded 起点=52 行（仅启动装载）。

## 实验 1：D-08 不回归（01-d08/）
POST /v1/routes（snake_case，predicates=["Method=GET,POST"] + filters=["StripPrefix=1"]）建 e2e_blf4_d08（BACKEND /e2e/blf4-d08/** → http://127.0.0.1:9391，DRAFT，id=2133050627422380033）：
- 首次 POST host 传空串被 10100 FORMAT_INVALID 拒（"域名格式不合法"，post-response-empty-host-10100.json）——省略 host 字段后 200。记录为边界行为，与 D-08 语义无关。
- POST 响应即回 predicates=['Method=GET,POST'] filters=['StripPrefix=1']（post-response.json / create-curl.txt http=200）。
- GET /v1/routes/{id} 回读一致（get-after-post.json）。
- DB 行：gw_route_predicate [Method=GET,POST] is_deleted=0 sort=0；gw_route_filter [StripPrefix=1] is_deleted=0 sort=0（db-rows.txt）。
- 副观察：建路由触发 1 次 Config loaded（52→53，routes=10→11 published=7 不变，gw4j-config-push-1）——复现 R3「每写事件 +1 行」观察。
- 定性：D-08【不回归】。

## 实验 2：热更新时延对照（02-hotupdate/）
建 e2e_blf4_fwd（BACKEND /e2e/blf4/** → http://127.0.0.1:9391 死上游，id=2133050824177180673，create-response.json）。
测法同 R3：delta = 日志新 Config loaded 行时间戳 −（curl t0+time_total）；每事件恰 +1 行、无双打（routes=12 published 随事件 7↔8 逐行核对）。
| 样本 | http | time_total | delta | 日志行 |
|---|---|---|---|---|
| pubA | 200 | 20.6ms | **+7.6ms** | routes=12 (published=8) |
| offA | 200 | 21.0ms | **+15.6ms** | routes=12 (published=7) |
| pubB | 200 | 13.6ms | **+16.5ms** | routes=12 (published=8) |
| offB | 200 | 13.2ms | **+10.7ms** | routes=12 (published=7) |
| pubC | 200 | 14.2ms | **+10.9ms** | routes=12 (published=8) |
| offC | 200 | 12.6ms | **+9.6ms** | routes=12 (published=7) |
- 发布 3 样本 +7.6/+16.5/+10.9；摘除 3 样本 +15.6/+10.7/+9.6 —— 全部在响应返回后 ≤17ms 内生效。
- 对照 R3（发布 +10.2~+14.7 / 摘除 +10.0~+15.9，亦全在响应后）：**区间重叠、量级一致（<20ms 级）**，方向同为「响应后推送线程 gw4j-config-push-* 完成」，019da6e 引擎热更新无回归。
- 探针翻转：发布态 GET /e2e/blf4/x → HTTP 502 code=50200 route_id="2133050824177180673"（req-after-publish.json；网关日志 12:06:36「Upstream unreachable for route 2133050824177180673 … Connection refused: /127.0.0.1:9391」）；下线态同请求 → HTTP 404 code=40400（req-after-offline.json）。
- 定性：热更新【通过】。

## 实验 3：evictRoute 接线观察（03-evict/，019da6e 新点）
准备：pubD 重发布（第 4 发布样本 delta=+19.5ms，仍 ≤20ms 带内）→ 探测周期 12:07:40（checked_at=1797394060181）为 fwd 写入 field「2133050824177180673」{reachable:false,latency_ms:4} → 12:07:44 HLEN=3 TTL=85 确认在位（hkeys-after-publish.txt）。
关键序列（evict-timeline.txt，epoch 秒）：
| 时点 | t | HKEYS |
|---|---|---|
| pre-delete | 1797394083.045 | -301,-302,2133…0673（TTL=67） |
| offline 200（19.7ms）后 +0.16s | 1797394083.229 | -301,-302,2133…0673 —— **field 仍在** |
| delete 200（14.7ms）后 +0.09s | 1797394083.336 | -301,-302 —— **field 消失** HLEN=2 |
| +2s | 1797394085.509 | -301,-302（TTL=65，key 未过期重建） |
- 判读：①offline 不摘 field（PUBLISHED→OFFLINE 不触发 evict，field 留给 30s prune）；②delete 后 **90ms 内** field 消失，而末次探测周期 12:07:40.181、下一周期按 30s fixedDelay 应在 ≈12:08:10 —— 消失时刻距下个 prune 尚有 ~7s，prune 不可解释，唯一机制 = deleteRoute 接线的 evictRoute（RouteController.java:307，BL-F1 只读读码点）→ **删除即时 evict【生效】**。
- 对照 R4-F1：周期 prune 负责清理非 PUBLISHED 残留；本轮补齐「删除路径即时清」一格，两机制互补闭环。
- 边界如实标注：未单独验证「delete 一个从未 PUBLISHED 的路由」时的 evict 行为（无 field 可观察）；delete 为软删口径（gw_route.is_deleted=1）但 field 清理是即时的。

## 实验 4：D-05 现状复核·轻（04-d05/）
自建独立 BACKEND e2e_blf4_s（/e2e/blf4-s/**，无 host → http://127.0.0.1:9391，DRAFT→发布，id=2133051656046075905，create-response.json / pub-response.json）：
| 探针 | 请求 | 结果 | 判读 |
|---|---|---|---|
| a | Host=api.example.com × /e2e/blf4-s/x | 404/40401 route_id="-100" | 种子 /** 捕全 DISPATCH 仍遮蔽独立 BACKEND（「分发路由无匹配分支」）——与 R2/R3 同型 |
| a2（对照） | Host=other.test × 同路径 | 502/50200 route_id="2133051656046075905" | 路由已注册可直达（502 仅死上游 9391） |
| a3（补） | 默认 Host(127.0.0.1:9300) × 同路径 | 502/50200 route_id=同上 | 非 api.example.com 入口不进 -100，直达成立 |
- 机制未变：DISPATCH 恒先于 BACKEND，host+/** 捕全把域内 host 的独立 BACKEND 挡进「分发路由无匹配分支」；非域内 host 不受影响。019da6e 未触及类型序。
- 定性：D-05 现状【维持待产品裁决】——与 R3「维持」结论一致，本轮为同构结论的又一次独立复现，状态不变。

## 实验 3 补充：第二个 evict 独立确认
清场时 e2e_blf4_s 同型复演：s offline 200 后 field「2133051656046075905」仍在 → s delete 200 后 HKEYS 立即 ={-301,-302} —— **两路由独立确认「delete 即时 evict」，offline 不 evict**。

## 清场核对（05-cleanup/ + psql/Redis/日志只读）
- 3 条自建路由 offline→delete 全 200（s 的 offline/delete + d08 直接 delete 均 SUCCESS，audit 761-776）：gw_route 行全 is_deleted=1（fwd/s 状态 OFFLINE、d08 仍 DRAFT 字段值，软删口径）；其 predicate/filter/binding/condition 活行全 0（blf4_cond_any=0）。
- routes_active=10（published=7）/ plugins=9 / bindings_live=10 / e2e_% 活行=0（总 103 行全软删含历史轮）——与开测基线逐项一致。
- 网关末次 Config loaded（12:09:05.411 gw4j-config-push-2）：routes=10 (published=7) conditions=8 —— 与基线一致；全程 68=52+16 恰对应 16 个写事件（3 建 + 4 发布 + 5 摘除 + 3 删），无假值无双打。
- Redis：`gateway4j:upstream:health` 终态 HLEN=2={-301,-302}（blf4 三路由 field 全即时清，0 残留）；KEYS scan *blf4* = 0。
- 【按指令只记录不删】metrics:routes 残留 2 fields：`/e2e/blf4/**` 与 `/e2e/blf4-s/**`（host 段 zhujiatiandemacbook-pro.local:9300）——与 R3 blf3r3 残留同型（计量 field 无删除接线，非本轮新增缺陷，维持 R3 记录口径）。

## 定性汇总（三选一）
| 项 | 结论 | 机制/证据 |
|---|---|---|
| D-08 POST 丢 filters/predicates | 【不回归】 | POST/GET 回读 + DB 行在位（id=2133050627422380033） |
| 热更新（发布/摘除） | 【通过】 | 6+1 样本：发布 +7.6/+16.5/+10.9/+19.5、摘除 +15.6/+10.7/+9.6 —— 全响应后 ≤20ms，与 R3（+10~16）区间重叠；探针 50200↔40400 翻转、route_id 归因正确 |
| evictRoute 删除接线（019da6e 新点） | 【生效】 | 两路由独立确认：offline 后 field 仍在、delete 后 90ms/即时消失，且早于下个 30s prune 周期 ~7s，排除 prune 解释 |
| D-05 host+/** 捕全遮蔽独立 BACKEND | 【维持待产品裁决】 | api.example.com → 40401 r=-100；other.test/默认 Host → 50200 r=自建直达（类型序未动） |
| 新观察 | 【记录】 | ①create/offline/delete 各触发 1 次 Config loaded（每写事件恰 +1 行，全程 16/16 对应）②CREATE_ROUTE 审计行 target_id 为空（761/762/772）③POST /v1/routes host 传空串被 10100 拒（省略字段才合法）④DELETE 响应体为空（http 200 无 body）⑤admin 日志 grep "429" 5 条命中全为 trace id 子串误中，无真实限流 |

## 环境备注
- 栈：9301 admin PID 58956 / 9300 gateway PID 59071（019da6e 构建）——与线报一致勿动未动；9302 零触碰。
- 登录 1 次（12:04 前，HTTP 200 无 429）；管理端写操作 15 次（3 建 + 4 发布 + 5 摘除 + 3 删）全 SUCCESS（audit 761-776，760 UNBIND_PLUGIN -201 为他人操作早于我窗口）；数据面探针 4 发（blf4/x ×2、blf4-s/x ×3 共 7 发 GET 打 9300）。
- 外来流量核查：网关日志窗口前 11:45:15 有 1 发 route -202（api.example.com/api/order/list，他人所致，早于我 12:04:34 首操作，分账记录）；我窗口内 unreachable 仅 12:06:36（blf4/x）+ 12:08:46 ×2（blf4-s/x）。
- 9391 统一死上游（全程 Connection refused 符合预期）；未动种子、未启用 rate-limiter/dingtalk、未改任何代码/迁移/引擎配置；psql/Redis/日志全程只读（psql 仅 SELECT，Redis 仅 TYPE/HGETALL/HKEYS/HLEN/TTL/HGET/SCAN）。
- 时延测法同 R3（python 计 t0+time_total vs 日志毫秒时间戳，逐事件 +1 行核对）。
- 证据目录：00-baseline/（db-routes.txt）、01-d08/（post-body/post-response/empty-host-10100/get-after-post/db-rows）、02-hotupdate/（measure.py、pubA..C/offA..C 实拍、pubD-published、fwd-body/create-response/req-after-publish/req-after-offline）、03-evict/（pubD-measure、hkeys-after-publish/fwd-field-value/hash-state-before-delete/evict-timeline/offline-resp/delete-resp）、04-d05/（s-body/create-response/pub-response/s-id/req-apihost/req-otherhost/req-defaulthost）、05-cleanup/（metrics-fields/redis-blf4-residue/redis-scan-blf4）。
