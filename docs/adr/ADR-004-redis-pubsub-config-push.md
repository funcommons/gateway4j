# ADR-004：配置推送通道——Redis pub/sub 主通道 + 60s 指纹轮询兜底 + 一致性巡检末道

## 状态

已采纳（现行决策）。ADR-002 的 WebSocket 原案已修订归档（从未实现）；本篇于 S19（2026-12-03）读码复核后收口为最终口径（契约 §16.2 调研结论）。

## 背景

网关集群部署时，管理后台修改配置需实时到达所有网关实例。候选方案：

1. **WebSocket 长连接推送**（ADR-002 原案）：服务端主动推送、延迟低；但 admin（Servlet/Tomcat）与 gateway（Reactive/Netty）两端都要维护连接状态机、心跳、断线重连与会话亲和
2. **消息队列（MQ）**：Kafka/RabbitMQ 广播，可靠性高，但引入新中间件
3. **纯轮询**：实例定时比对 DB 配置版本，实现最简、延迟高；按 `max(config_version)` 比对还存在漏报缺陷
4. **Redis pub/sub 广播 + 指纹轮询兜底**：复用既有 Redis 依赖，广播即达全部实例，无连接状态要维护

## 决策

采用方案 4，三层结构：

- **主通道**：admin `ConfigChangeNotifier` 在事务提交后向频道 `gateway4j:config:changed` 发布 `{"version":N,"operator":…,"changedType":route|plugin|global-plugin,"at":<epoch ms>}`；gateway 侧 `ConfigPushSubscriber`（`RedisMessageListenerContainer`）订阅同频道触发 reload。handler 以指纹防抖保证幂等；推送风暴时退化为「订阅线程内串行化」的天然反压而非丢消息
- **兜底**：`ConfigPollingScheduler` 按 `poll-interval-ms=60000`（60s）调 `ConfigSyncService.checkVersion()`——比对的是**全量配置内容指纹**（对每行 gw_route / gw_plugin 的 id/status/config_version/updated_at 做稳定折叠），而非 `max(config_version)`
- **末道**：路由/插件配置读取走 Caffeine 本地缓存，**无 TTL**（S20-B5 / ADR-021：配置缓存是事实源快照，5min expireAfterWrite 曾把空闲网关的插件链静默清空）；一致性由 5min 一致性巡检兜底——`ConfigService.patrolConsistency()` 比对缓存条目数与来源计数，漂移即告警 + 全量 reload 自愈，推送与轮询双双漏掉的变更最迟一个巡检周期被拉回
- **可观测**：engine 每次 reload 完成写 Redis 水位 `gateway4j:config:sync`（version/fingerprint/updated_at/instance，TTL 120s，30s 心跳）；admin `GET /v1/config/sync-status` 比对水位与 DB，支撑「发布生效确认」与告警

## 理由

- **零新增组件**：Redis 是既有必选依赖（缓存/限流/鉴权同域）；实测管理面发布 → 网关生效亚秒级（0.07s，见 ADR-002 修订段），WebSocket 的延迟优势不再成立
- **WebSocket 未实现的原因**：两端异构栈都要新增连接管理与重连协议，实现与运维成本高于收益；ADR-002 原案从未写出接入点，2026-10-29 修订时归档
- **指纹轮询修掉真缺陷**：旧 supplier 交付 `max(config_version)`，新路由首次 publish（v1）可能低于既有全局 max → 全局 max 不动 → reload 永不触发（「发布了但网关静默不生效」）。改为内容指纹后，任何 insert / publish（版本 +1）/ 行更新（updated_at 触发器）/ delete 都改变指纹，一个轮询周期内必被拾起
- **pub/sub 非持久化的补偿**：订阅瞬断窗口内的消息会丢，但丢消息只白丢一个推送周期——60s 轮询兜底可恢复；订阅失败时 `ConfigPushSubscriber` 显式 WARN 降级，轮询保持无条件活跃

## 后果

- **正面**：零新增中间件；广播即达亚秒级；两端均无连接状态机；三层兜底使最终一致性有界（最迟一个巡检周期，S20-B5 起为 5min 一致性巡检而非 Caffeine TTL，见 ADR-021）
- **负面**：Redis pub/sub 非持久化；Redis 成为同步链路单点（与缓存/限流同域，可接受）；`RedisMessageListenerContainer` 缺省线程模型每消息一线程（S19-B5 已改有界 executor）
- **风险**：集群规模 > 50 实例时广播扇出与每实例 reload 风暴需迁移 MQ
- **被否决**：方案 1（WebSocket——两端状态机成本、从未实现，ADR-002 归档）；方案 2（MQ——V1.0 规模 ≤10 实例不值新中间件）；方案 3 单独使用（60s 最坏延迟 + max(config_version) 漏报）
- **实播证据**：契约 §16.2 调研结论（推送主通道=pub/sub + 60s 指纹轮询，「WebSocket 从未实现」）；契约 §16.1 S18-E2 实播追查（compose 冒烟 9301 同秒 13 条「已广播」、间隔 17ms）；`ConfigSyncService` javadoc 缺陷叙事；gateway-boot yml `poll-interval-ms: 60000`
