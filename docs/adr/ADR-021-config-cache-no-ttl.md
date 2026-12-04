# ADR-021：配置缓存无 TTL——显式刷新驱动 + 一致性巡检兜底

## 状态

已采纳（2026-12-04，S20-B5，契约 §16.5；实播实锤的 P1 生产缺陷修复）

## 背景

实播（2026-12-04，dev 网关 9300，最后一次配置 reload 00:56:27 后零变更）：

- 01:00:10（+3m43s）：`GET /api/order/1` → 502/50200，日志有 `LoggingPlugin [PRE]`，`gateway4j_requests_total{path="/api/order/**"}` 递增到 2
- 01:02:48（**+6m21s**）：同一请求仍被 SCG 路由表转发（502 不变），但 **LoggingPlugin 零日志、metrics 计数不再递增** → 全局插件链为空

根因：`gateway4j-engine` 四个配置缓存 `RouteConfigCache` / `PluginConfigCache` / `RoutePredicateCache` / `RouteFilterCache` 都 `expireAfterWrite(5min)`。S19-B5（ADR-020）把水位锚改成「最近一次成功同步检查」后，空闲网关不再因「无变化」reload——指纹轮询只在指纹**变化**时 `loadAllConfig()`。而请求路径每请求读缓存（`PluginExecutionFilter` → `getGlobalPlugins(phase)`、`getRouteBoundPluginRows` → `pluginCache.getPlugin(id)`、`DispatchRoutingFilter` → `getRoute(id)` / 条件缓存）：空闲 >5 分钟条目过期，全局插件、路由级插件、分发条件**静默消失**；SCG 自己的 `CachingRouteLocator` 还留着路由表所以请求照样被转发——数据面降级为「无插件裸转发」，无报错无日志，极隐蔽。

## 决策

- **四个配置缓存一律无 `expireAfterWrite`**（保留 `maximumSize(10_000)` 作内存上限）。配置缓存是数据面的只读事实源快照，过期即丢配置，不存在「过期后重算」的语义
- **刷新完全显式驱动**：唯一写入口是 `ConfigService.loadAllConfig → refreshAll`（启动首载、变更事件 `invalidate*` + 全量 reload、Redis 推送 `gateway4j:config:changed`、60s 指纹轮询）
- **一致性巡检（末道防线）**：`ConfigService.patrolConsistency()` `@Scheduled` 默认 5 分钟（`gateway4j.config.consistency-patrol.interval-ms` 可调，`…enabled` 默认开可关）——四个缓存条目数与来源查询计数比对，漂移 → `log.warn` + 全量 reload 自愈；来源读失败 fail-open（只告警不 reload，不把 DB 抖动放大成配置清空）
- **`OutboundGuardFilter` 的 URL 判定缓存保留 30s TTL**：它缓存的是「该 URL 是否被出站守卫拦截」的**判定结果**（含 DNS 解析，代价高），过期只是重算一次、结论不变，属纯性能缓存而非配置事实源——与配置缓存本质不同，不随本决策去掉
- **测试钉**：`ConfigCacheNoTtlPinTest` 断言四个缓存 `policy().expireAfterWrite()` 为 `Optional.empty()` 且 `maximumSize` 仍为 10_000（修复前为 `Optional[PT5M]` 必红）；`ConfigServiceTest` 行为钉「显式 reload 后无需时间推进持续返回」。Caffeine `Ticker` 注入未做：需给缓存类加构造参数（工程侵入大于收益），结构钉 + 刷新语义钉已覆盖缺陷面

## 理由

- TTL 的价值是「无主数据的最终回收」，前提是过期后能重新取数。本缓存取数只在显式 reload 时发生（读路径无 reload-on-expiry），TTL 退化成纯破坏者：把一致性从「无界但可自愈」变成「每 5 分钟必然坏一次」
- `maximumSize` 与过期语义正交：内存上限必须有（防脏数据/误用撑爆堆），但「无 TTL ≠ 无界」由它单独保证
- 巡检必要性：推送（pub/sub 非持久化）与轮询（依赖 DB 可达）都有失效窗口，此前缺一个对**缓存内容**的核对手段；条目数比对是最便宜的强不变量（缓存与来源行数恒等）

## 后果

- **正面**：空闲网关插件链/路由级插件/分发条件不再静默消失；「改了配置但网关行为像没改」「网关行为像改错了」一类事故面收窄一个整层
- **一致性三层**：Redis 推送（亚秒，主）→ 60s 指纹轮询（漏推兜底）→ 5min 一致性巡检（前两者双双失联/静默失同步的末道自愈）；最终一致性不再依赖「最迟 5 分钟 TTL」的偶然碰巧（ADR-004 口径已同步改准）
- **内存**：有界（各缓存 `maximumSize(10_000)`），无过期不引入泄漏
- **观察窗口**：巡检 `log.warn`（`Config cache drift detected`）即异常信号，可接告警
- **文档**：CLAUDE.md「配置热更新……+ Caffeine 兜底」表述由主 agent 修订；ADR-004「末道 Caffeine 5min」已改准
