# BL-F2 网关数据面·生命周期实验（第二轮 BL-F 因果半场）

环境：9301 admin / 9300 gateway（jar=cccdefe 构建，代码 HEAD cccdefe = 54c93e0+归档）/ 9302 vite。
基线核对：活路由 10（published 7）/ 插件 9 / 活绑定 10 / e2e_% 活行 0 —— 与清场目标一致。
管理端登录 2 次（首次解析失败重试，未超 10/分限）。判据全部用状态码/信封/落库/日志，未用计量计数。

## 结论行
- D-04【修复生效】StripPrefix×分发：54c93e0 在 RouteConditionMatcher.matchPath 加
  GATEWAY_ORIGINAL_REQUEST_URL_ATTR 原路径回退（改写后优先、改写前兜底）；
  StripPrefix 位置契约未动（仍 order 1 < DispatchRoutingFilter 10010）。
- D-05【部分修复】入口仲裁与 host 继承生效（dispatchFrom(入口=SCG 命中路由)、/** DISPATCH order +500,000
  让位具体路径、子节点 resolveEffectiveHost 沿 parent_route_id 继承域名 host）；
  **host+/** 捕全对独立 BACKEND 的遮蔽保留**（DISPATCH 与 BACKEND 类型序未变，待产品裁决）。
- D-08【修复生效】POST /v1/routes 现保留 filters/predicates（RouteController 创建分支补 sanitize+落库），PATCH 仍可用。
- 热更新【通过】发布/摘除推送在请求内生效（Config loaded 早于响应 17-27ms，探针即时翻转）；双层分发【通过】归因 SCG 入口（L1）、到达叶上游。

## 实验 1：D-04 因果隔离（/tmp/gw4j-regress2/BL-F2/01-d04/）
自建对照对：e2e_blf2_d（DISPATCH /e2e/blf2/**，条件 PATH CONTAINS /e2e/blf2 → 子）→ e2e_blf2_db（BACKEND /e2e/blf2/** → 127.0.0.1:9391 死上游）。
- 变体 b（子路由无 StripPrefix）：GET /e2e/blf2/x → HTTP 502 code=50200 route_id=DISPATCH id —— 分支命中转发死上游，上轮基线复现。【req-b-body.json】
- 变体 a（子路由挂 StripPrefix=1，gw_route_filter id 落库 is_deleted=0）：同请求 → HTTP 502 code=50200 route_id=DISPATCH id —— **上轮为 40401，行为已变**：条件在改写后路径 /blf2/x 上 CONTAINS /e2e/blf2 失败，回退原路径 /e2e/blf2/x 命中。【req-a-body.json】
- 变体 c（StripPrefix 挂 DISPATCH 层、子路由清干净——当前落库态：DISPATCH filters=[StripPrefix=1] is_deleted=0 / 子 filters 行 is_deleted=1）：GET /e2e/blf2/x → HTTP 502 code=50200 route_id=DISPATCH id —— DISPATCH 层改写 /e2e→去头后分支仍经原路径回退命中。修复同时覆盖「改写发生在入口分发层」与「发生在子路由」两种位置。【req-c-body.json】
- 关键问答（上轮没测的格）：分支求值**先看改写后路径、失败再回退改写前原路径**（两路任一命中即命中）。不是把 StripPrefix 挪位、也不是改 DispatchRoutingFilter order。
- 代码证据（只读）：gateway4j-engine/src/main/java/fun/commons/gateway4j/engine/route/matcher/RouteConditionMatcher.java matchPath()——先 matchOperator(requestPath)，失败再遍历 GATEWAY_ORIGINAL_REQUEST_URL_ATTR 逐 URI 回退（diff 带 D-04 注释）；DispatchRoutingFilter.DISPATCH_FILTER_ORDER = ROUTE_TO_URL_FILTER_ORDER+10（=10010）未变；DynamicRouteLocator 仍以 OrderedGatewayFilter(i+1) 包 SCG filter（line 211 注释）。
- 种子复核：GET /api/user/list + Host: api.example.com → HTTP 502 code=50200 **route_id=-201**（链路 -100→条件 CONTAINS /api/user→-201[StripPrefix=1]→-301，8081 死）——上轮 40401 全断的 user_service 数据面已通（502 仅因上游死，属 BL-E 观察口径）。【seed-user-apihost.json】
  变化对照：default Host 打 /api/user/list → 40400（-201 现继承 -100 的 host=api.example.com，被 host 谓词挡住；上轮 40401 route_id=-201）→ 这是 D-05 继承的连带，见实验 2。
  上轮日志「-201 matched path /user/list no branch」已不复现；新日志（19:28:57，BL-F1 流量）：「Dispatch route -101 matched path /api/user/list but no branch matched, returning 404/40401」——入口由 SCG 谓词（host *.demo.example.com）决定，不再是全表 pathMatcher 重匹配。
- 定性：D-04【修复生效】（机制=条件求值加原路径回退；位置契约与 10010 序未动；种子自相矛盾随之解除）。

## 实验 2：D-05 因果隔离（/tmp/gw4j-regress2/BL-F2/02-d05/）
自建三件套：e2e_blf2_h（DISPATCH host=h1.test path=/**，条件 CONTAINS /e2e/blf2h → 子）、e2e_blf2_hb（BACKEND /e2e/blf2h/**，PATCH parent_route_id=e2e_blf2_h，上游 9391 死）、e2e_blf2_s（独立 BACKEND /e2e/blf2-s/**，无 host）。
| 探针 | 请求 | 结果 | 判读 |
|---|---|---|---|
| a | Host=h1.test × /e2e/blf2-s/x | 404/40401 route_id=e2e_blf2_h | host+/** 捕全仍遮蔽独立 BACKEND（日志佐证「matched path /e2e/blf2-s/x but no branch matched」）——**未修**（上轮 F2② 同型：40401 route_id=-100） |
| a2 | Host=other.test × /e2e/blf2-s/x | 502/50200 route_id=e2e_blf2_s | 独立 BACKEND 正常直达 |
| b | Host=other.test × /e2e/blf2h/x | 404/40400 | 子节点不响应错误域名 → **host 继承生效**（上轮：不继承照样转发 502） |
| b2 | Host=h1.test × /e2e/blf2h/x | 502/50200 route_id=e2e_blf2_h | 域名层→分支→子链全通（死上游 502 为预期） |
种子复核：/demo/x + Host=www.demo.example.com → 50200 route_id=-204（上轮 -100 /** 抢入口 40401；现 SCG 直选具体路径分发 -204（order -999993 < catch-all -499998）→ 条件 CONTAINS /demo（-204→-302，条件行 id=8 在位）→ 转发 order_service 8082 死 → 50200——**/demo 链已通到叶上游**，502 仅因开发环境上游全死，入口遮蔽已解）。apex demo.example.com → 40400（*.demo.example.com SCG 通配不含裸域，非缺陷）。
种子侧旁证（BL-F1 流量日志）：/api/user/list + demo host → -101 入口 40401（host 域内无此分支，语义正确）；/api/order/list + api host → -100 条件未中 40401（-202 未在 -100 的分支里，种子拓扑如此）。
机制（54c93e0 diff，只读）：DispatchRoutingFilter→routeDispatcher.dispatchFrom(SCG 命中入口 id)（消灭 pathMatcher 全表重匹配抢入口）；DynamicRouteLocator.routeOrder 给 /** DISPATCH +500,000（具体路径 DISPATCH 胜出，如 -201 胜 -100）但 **DISPATCH 与 BACKEND 之间的类型序未变**（catch-all DISPATCH -499999 仍先于 BACKEND sortOrder≈1）；resolveEffectiveHost 沿 parent_route_id 继承域名 host 到子节点 SCG 谓词。
- 定性：D-05【部分修复】——①入口仲裁=SCG 谓词结果（生效）②同类型内 /** 让位具体路径（生效）③子节点继承 host（生效）；④host+/** 捕全对**独立 BACKEND** 的遮蔽保留（SCG order 层 DISPATCH 恒先于 BACKEND，上轮 F2② 未被本批修复触及；是否缺陷需产品裁决：域名命中时域外路径应 40401 还是让位）。

## 实验 3：D-08 验证（/tmp/gw4j-regress2/BL-F2/03-d08/）
POST /v1/routes（snake_case，携带 predicates=["Method=GET,POST"] + filters=["StripPrefix=1"]）建 e2e_blf2_p（DRAFT，不发布）：
- POST 响应即带回 predicates=['Method=GET,POST'] filters=['StripPrefix=1'] —— 不再静默丢。【post-response.json】
- GET /v1/routes/{id} 回读一致。【get-after-post.json】
- PATCH 追加 filters=["StripPrefix=1","AddRequestHeader=X-Blf2, one"] → 落库 gw_route_filter 两行（旧 StripPrefix 行软删 is_deleted=1 + 新写两行 is_deleted=0），gw_route_predicate Method=GET,POST 行在位 —— PATCH 口径不变。【patch-response.json】
- 机制（54c93e0 diff，只读）：RouteController POST 创建分支新增 predicates/filters sanitize + 落库（注释原文「D-08：POST 创建同步支持可选 predicates / filters…杜绝静默丢配置」），RouteService.createRoute 落库链补 replacePredicates/replaceFilters。
- 定性：D-08【修复生效】。UI 不涉（纯 API 验证）。

## 实验 4：热更新（/tmp/gw4j-regress2/BL-F2/04-hotupdate/）
建 e2e_blf2_fwd（BACKEND /e2e/blf2f/** → 127.0.0.1:9391 死上游）：发布前探针 40400（DRAFT 不注册）【req-before-publish.json】。
时延测法（v2 时间戳对照）：curl 完成时刻 vs 日志下一条 Config loaded 时间戳（基线计数 +1 行）。
- 发布→网关生效：3 样本 = -24 / -27 / -17 ms（Config loaded 在发布 HTTP 响应返回**前** 17-27ms 落地，即推送在发布请求内完成；含请求全程的「发起→生效」≈120ms）。【latency-v2.csv + req-pubA/B/C.json】
- 探针核验：发布后 GET /e2e/blf2f/x → 502 code=50200 route_id=e2e_blf2_fwd（新路由 id=2132803042383478786）；下线后 → 404 code=40400。两轮 publish/offline 均复现翻转。【req-after-publish.json / req-after-offline.json / req-pubA/offA/pubB/offB】
- 下线→摘除：同样在 offline 响应返回前 25-27ms 完成（offline-A -27ms / offline-B -25ms）。
- 测量备注：v1 轮询法得到 11s 假值——根因是脚本等待「+2 行 Config loaded」而每事件现仅 +1 行（上轮「gw4j-config-push-1/2 双打」现为单打，54c93e0 后未见双 reload）；11s=轮询窗口超时，非系统时延，admin 日志该窗口无 429/10500。
- Config loaded 行内容佐证：routes=17 (published=12↔13 随发布/摘除振荡)、routeFilters=4（种子 -201 + 我的 3 条），与落库一致。
- 定性：【通过】秒级以内（≈25ms 请求内生效），route_id 归因正确。

## 实验 5：双层分发（/tmp/gw4j-regress2/BL-F2/05-nested/）
建三层链：e2e_blf2_l1（DISPATCH /e2e/blf2n/**，条件 CONTAINS /e2e/blf2n → l2）→ e2e_blf2_l2（DISPATCH 同路径，条件 → lb）→ e2e_blf2_lb（BACKEND /e2e/blf2n/** → 9391 死上游），parent_route_id 逐级挂树。
- v1（l1 sort6 / l2 sort5，同路径）：SCG 入口直选 l2（order 更小）→ 50200 route_id=l2，日志「Upstream unreachable for route l2 … Connection refused: /127.0.0.1:9391」——**已到达叶上游**（嵌套解析 l2→lb 生效），但 l1 被绕过，非忠实两层。
- v2（l1 PATCH sort_order=4 成为 SCG 入口）：50200 route_id=l1，日志「Upstream unreachable for route l1 … Connection refused: /127.0.0.1:9391」——**l1→l2→lb 两跳解析、到达叶上游、归因入口 l1**，与上轮结论一致。【req-nested-v2.json】
- 说明：信封 route_id = SCG 命中入口 id（UpstreamErrorMappingFilter 注释「route_id（SCG 匹配路由 id）」）；上轮「归因 L1」与本轮 v2 同构。同路径双 DISPATCH 时入口由 sort_order 决定（小者胜），属位置模型正常语义。
- 定性：【通过】嵌套分发解析与归因无回归。

## 定性汇总（三选一）
| 缺陷 | 结论 | 机制 |
|---|---|---|
| D-04 StripPrefix×分发分支求值 | 【修复生效】 | RouteConditionMatcher.matchPath 原路径回退（GATEWAY_ORIGINAL_REQUEST_URL_ATTR）；改写后优先、改写前兜底；StripPrefix 位置契约与 10010 序未动。种子 -201 链复活（50200 route_id=-201，上游死属环境）。 |
| D-05 域名捕全遮蔽 + host 不继承 | 【部分修复】 | 入口仲裁改 dispatchFrom（SCG 谓词结果，生效）；/** DISPATCH 让位具体路径 DISPATCH（生效，-201 胜 -100、-204 直达）；子节点继承父域名 host（生效）；**host+/** 捕全对独立 BACKEND 的遮蔽保留**（SCG order 层 DISPATCH 恒先于 BACKEND，未修；是否缺陷待产品裁决）。 |
| D-08 POST 静默丢 filters/predicates | 【修复生效】 | RouteController POST 创建分支 sanitize+落库 predicates/filters（同 PATCH 口径），DB 行在位。 |
| 热更新（发布/摘除） | 【通过】 | 推送在请求内完成（Config loaded 早于响应 17-27ms），探针即时翻转 50200↔40400，route_id 归因正确。 |
| 双层分发 | 【通过】 | l1→l2→lb 两跳解析到叶上游，归因 SCG 入口；同路径双 DISPATCH 时入口=sort_order 小者（位置模型正常语义）。 |

## 与 BL-F1 的分工边界
本报告只做因果实验（上轮 F1/F2/F3 的修复验证），匹配矩阵/信封完整性/插件链执行等观察证据归 BL-F1，未重复采集。BL-F1 在 19:28-19:29 的种子矩阵探针日志（-101 入口 40401 等）仅作旁证引用。

## 环境备注
- 登录 2 次（首次 token 提取失败重试 1 次；<10/分限内）。
- 数据面探针 ≈20 发（D-04 4 发 + 种子复核 5 发 + D-05 4 发 + 热更新 8 发 + 嵌套 2 发）；管理端写操作 ≈45 次（含清理 19 次），全程未遇 429/10500（admin 日志核无）。
- 清场核对（psql）：routes_active=10（published=7）、plugins=9、bindings_live=10、e2e_% 活行=0、e2e_blf2 条件行=0（级联删）、删除路由上的活性 filter/predicate 行=0（软删残留行属正常口径）；网关末次 Config loaded routes=10 (published=7) conditions=8 plugins=9 bindings=10 sharedChain=3 routePredicates=1 routeFilters=1 —— 与基线一致。
- Redis 只读残留：gateway4j:metrics:routes 现 8 fields（3 种子 + 5 个 e2e/blf2*：/e2e/blf2/**、/e2e/blf2-s/**、/e2e/blf2f/**、/e2e/blf2h/**、/e2e/blf2n/**，host 后缀 zhujiatiandemacbook-pro.local:9300）——**未删**；且 field 已统一为路由模板路径（无请求具体路径高基数行，配合 54c93e0 D-02 归因修复，上轮「双形态高基数」观察已消失，本次实验请求均以模板路径落 field）。
- 误报更正：本轮 v1 时延脚本 11s 假值系测量方法错误（等 +2 行 Config loaded，实际每事件 +1 行——上轮「双打」在 54c93e0 后未复现），非系统时延，已在实验 4 节详注。
- 死上游统一用 127.0.0.1:9391（9390 上轮已实锤被占）；全程未动种子数据、未启用 rate-limiter/dingtalk、未改任何代码/迁移/引擎配置；网关日志只读。
