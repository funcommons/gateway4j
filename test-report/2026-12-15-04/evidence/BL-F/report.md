# BL-F 网关数据面

## 结论
数据面回归通过：两套件 **19/19 全绿**（data-plane 9/9 6.5s → test-report/2026-12-15-02；data-plane-security 10/10 9.4s → test-report/2026-12-15-03）；探针 7 组完成；**新定性 3 条缺陷**（F1 StripPrefix×分发〔转介定案〕、F2 域名捕全遮蔽+host 不继承、F3 POST 建路由静默丢 filters）；推送时延均值 **56.3ms**；bench/soak 未跑（留待专门窗口）。

## 用例结果表
| 组 | 内容 | 结果 | 证据（/tmp/gw4j-regress/BL-F/） |
|---|---|---|---|
| S1 | data-plane.spec.ts 9 条 | 9/9 PASS | 2026-12-15-02/gateway-data-plane-results.json |
| S2 | data-plane-security.spec.ts 10 条 | 10/10 PASS（预警的 1f/9dnr 未出现） | 2026-12-15-03/… |
| 01 | 匹配矩阵 2 host × 5 path（10 格） | 全取证 | 01-matrix/matrix.json |
| 02-04 | 信封 50200/40400/40401/50202 完整性 | PASS（X-Trace-Id=body.trace_id、success=false/fail=true） | 02/03/04 |
| 07 | 插件链执行（logging PRE/POST 日志 + Redis HASH 落库 + tracing 头） | PASS（写侧健康） | 07-chain/（含 redis-metrics-routes.txt） |
| 08 | 配置推送时延 ×3 | 60/59/50ms，均值 56.3ms | 08-push-latency/ |
| 09-10 | 新路由命中（50200 route_id=新 id）→ 下线摘除（58ms 后 40400） | PASS | 09/10 |
| 11 | 两层分发嵌套（50200 归因 L1，已到达叶上游） | PASS | 11-nested.json |

## 转介定案专节（BL-E 候选 → F1）
**机制=设计语义（改写发生在分支求值之前），定性=产品缺陷（种子数据自相矛盾，user_service 数据面全断）。**
依据：①引擎把路由 SCG filter 包成 OrderedGatewayFilter(i+1)（DynamicRouteLocator S12-7a 注释）→ StripPrefix order 1 先于 DispatchRoutingFilter(10010)；②javap 反编译 SCG 4.3.1 StripPrefixGatewayFilterFactory 确认 mutate().path() 写 GATEWAY_REQUEST_URL_ATTR；③网关日志「Dispatch route -201 matched path /user/list but no branch matched, returning 404/40401」。隔离对照（05-stripfix/run2-with-patch-filter/）：同构 DISPATCH→BACKEND(9391 死)，分支条件 PATH CONTAINS /e2e/blf，挂 StripPrefix=1 → 40401；不挂 → 50200。**种子 -201（StripPrefix=1 + 条件 CONTAINS /api/user）恒不可达 -301。**
附带发现：RouteDispatcher 入口按 pathMatcher 全表重匹配（非 SCG 命中子树），仲裁=精确→DISPATCH→注册序，**无路径特异性**。

## 失败与定性（新增 3 条）
- **F1〔产品缺陷·中〕**StripPrefix×分发：种子 -201 链全断。复现 `curl http://localhost:9300/api/user/list` → 404/40401/route_id=-201。修复意见：调整分发求值与改写的顺序契约，或修正种子（StripPrefix 移到子路由/条件用改写后语义），二选一需产品裁决。
- **F2〔产品缺陷·中〕**域名层捕全遮蔽 + host 不继承：①子 RULE/SERVICE 不继承 host（`Host: evil.com` 的 /api/order/list 照样 502 到 order_service）；②host+/** 域名节点 SCG order 先于独立 BACKEND 路由（Host: api.example.com 打独立路由 → 40401 route_id=-100）；③分发入口仲裁按注册序，-100 /** 抢入口 → 种子 /demo/** 两链（-101、-204）全部 40401 死亡。证据 06-host/、07-chain/live-route-result.json。
- **F3〔产品缺陷·低〕**POST /v1/routes 的 filters/predicates 被静默丢弃（RouteCreateRequest 无此字段、无 10100 报错），仅 PATCH 支持（S13-B1）。证据 p05 run2/run3 对照。

## 优化观察
1. metrics HASH field 双形态（直连 BACKEND=模板路径 `/e2e/gw/xx/**#host`；分发解析=请求具体路径 `/e2e/blf/nostrip/abc#host`）→ 读侧按路由归一必断（衔接 BL-E 监控恒 0；写侧 hgetall 实拍健康）。
2. 指标 field 按具体路径高基数增长（现 28 fields）无上限。
3. 每次 reload 对无 path 的 SERVICE 节点打 2 条 Skip WARN（噪音）。
4. 每次变更 gw4j-config-push-1/2 两线程各 reload 一遍（Config loaded 双打）。
5. 50202 的 target_route 显示 RULE 节点 route_name（路径串）而非服务名。

## 环境备注
9390 实际被占用（非空）→ 死上游改用 9391；9399 临时 echo（已关）。套件登录会顶掉手工 token（已知缺陷#1 复证）；探针单登录复用。清理核对：e2e_blf_* 全部 offline→delete（含 run1 遗留 2 条倒序重删）；/v1/routes 总数 10（published=7）、keyword=e2e 命中 0；最后 Config loaded：plugins=9/bindings=10/sharedChain=3 与基线一致。Redis 残留 5 个 e2e/blf* metrics field（运行时指标只读未删）。
