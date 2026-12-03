# ADR-008：出站地址守卫——数据面 / 管理面写路径 / 回放与探测三处

## 状态

已采纳（2026-12-03，S18-B2；契约 §16.1，含检查点 1 打回后的口径扩展）

## 背景

本仓有两类「按用户给的 URL 发出站请求」的面：管理面（上游探测、调试台真实回放）与数据面（按路由 upstream_url 转发）。云元数据地址（169.254.169.254、100.100.100.200 等）是经典 SSRF 目标；但内部网关的上游**本来就是内网地址**，全拦私网等于不可用。首版守卫只查回放目标 URL——检查点 1 实播打回：网关 base 是回环恒放行，**已发布路由上游为元数据地址时真实回放仍外连**。候选方案：

1. 只守管理面出站（探测/回放）：数据面转发裸奔
2. 全拦私网/回环：内部网关不可用
3. 统一 CIDR 黑名单（缺省只拦 link-local 与云元数据段）+ 三个落点全覆盖

## 决策

采用方案 3。守卫本体 `OutboundAddressGuard`（gateway4j-common，纯 JDK 无 Spring 依赖）：

- scheme 只允许 http/https，其余 / null / 无法解析 / 无主机一律 fail-closed
- CIDR 黑名单缺省 4 段：`169.254.0.0/16`（AWS/GCP link-local 元数据）、`fe80::/10`（IPv6 link-local）、`100.100.100.200/32`（阿里云元数据）、`fd00:ec2::254/128`（EC2 IPv6 元数据）；多 IP 任一命中即阻断；IPv4-mapped IPv6 归一比对
- **私网/回环不拦**（10/8、172.16/12、192.168/16、127/8、::1 不在缺省名单）——内部网关上游常态走内网
- `gateway4j.security.blocked-cidrs`（逗号分隔）为整体替换语义；DNS 解析失败不算命中（守卫只回答「是否禁址」，不替代连通性诊断；诚实边界：与真实发送之间存在 DNS rebinding TOCTOU 窗口，公网元数据段按 IP 直打时无此窗口）

三个落点：

1. **数据面** `OutboundGuardFilter`（order 10030 = PluginExecutionFilter+10）：查**最终上游 URL**（`GATEWAY_REQUEST_URL_ATTR`，经分发解析与插件改写之后、Netty 转发之前），命中 → 502 `50203 UPSTREAM_BLOCKED_BY_POLICY`（带 route_id / trace_id）；判定按 URL Caffeine 缓存 30s / 1000 条（黑名单检查要 DNS 解析，不能每请求都打）
2. **管理面写路径**：create / batch / PATCH / 导入 / publish 对 `upstream_url` 校验 → 10100（offline 刻意不拦；SCG patch 不带 upstream）
3. **回放与探测**：真实回放除网关 base 外再查目标路由上游；按需 / 定时探测同口径

## 理由

- 拦截必须在**真实网络 I/O 之前**且对**转发真正会用的地址**——order 10030 严格晚于分发解析（10010）与插件链改写（10020）、严格早于 Netty 转发
- 三处共用同一守卫 bean 与同一黑名单口径（`SecurityGuardConfiguration`），避免「探测拦了、转发不拦」的缝合怪

## 后果

- **正面**：元数据段全链路拦截；私网常态零影响；热判定 2–10ms
- **负面**：黑名单更新的最长生效延迟 = 缓存 TTL 30s（yml 改 blocked-cidrs 需重启 bean）；DNS rebinding TOCTOU 窗口仍在
- **被否决**：方案 1（检查点 1 实播打回：只查回放目标时已发布路由上游为元数据地址仍外连）；方案 2（内部网关不可用）；把守卫下沉到 Netty 层（失去统一 bean 与缓存口径）
- **实播证据**：契约 §16.1 S18-B2 + 检查点 2（SQL 直插 link-local 路由 5 连发 502/50203、首响 10ms 热缓存 2ms；回环反证 502/50200；回放查目标路由上游 12ms 无外连；探测 3 个元数据地址 7–11ms 拒绝、回环放行）；`OutboundAddressGuard` / `OutboundGuardFilter` javadoc
