# gateway4j 架构总览（当前态）

> 一页纸现状总览：组件与端口、数据面请求链、配置同步流、模块依赖、部署视图。
> 深入内容见文末「深入阅读」；本文只描述**已实现**的形态（2026-12-18 校准）。

## 1. 系统组件

```mermaid
graph TB
    Admin["管理员浏览器"] -->|":9302"| UI["gateway4j-admin-ui<br/>Vue 3 + Element Plus（自研拓扑画布）"]
    UI -->|"REST /v1/**"| AdminBoot["gateway4j-admin-boot<br/>管理面 :9301（Servlet/Tomcat）"]
    AdminBoot -->|"Flyway 迁移 + 读写"| PG[("PostgreSQL 16+")]
    AdminBoot -->|"事务提交后 PUBLISH<br/>gateway4j:config:changed"| Redis[("Redis")]
    AdminBoot -->|"指标快照 / 同步状态 HASH（per-instance）"| Redis

    Client["客户端流量"] -->|":9300"| GW["gateway4j-gateway-boot<br/>数据面 :9300（WebFlux/Netty）"]
    Redis -->|"SUBSCRIBE config:changed"| GW
    GW -->|"配置只读装载"| PG
    GW -->|"限流 Lua 令牌桶"| Redis
    GW -->|"HTTP 转发"| Up["后端服务集群"]

    Prom["Prometheus"] -->|"拉取 :9300 + :9301"| GW
    Prom --> AdminBoot

    style GW fill:#4A90D9,color:#fff
    style AdminBoot fill:#5B9BD5,color:#fff
    style UI fill:#7EC8E3,color:#000
```

| 组件 | 端口 | 职责 |
|---|---|---|
| gateway4j-admin-ui | 9302（dev，proxy → 9301） | 极简导航：路由拓扑 / 插件管理 / 监控大盘 + 开发者门户（API 文档 / SKILL） |
| gateway4j-admin-boot | 9301 | 管理面 API（14 个 Controller）、Flyway 迁移（唯一承载点，ADR-012）、配置变更发布、监控 SSE |
| gateway4j-gateway-boot | 9300 | 数据面：路由决策 + 插件链 + 转发；Redis 订阅 / 60s 轮询 / 5min 巡检；可观测指标 |
| PostgreSQL 16+ | 5432（compose 宿主 19432） | 13 张配置/审计表（见 database.md）；JSONB 配置存储 |
| Redis | 6379 | 配置推送 pub/sub、限流 Lua 状态、指标快照与同步状态 HASH（per-instance field） |
| Prometheus | - | 拉取双 target（gateway 9300 + admin 9301）；告警规则见 docs/operations/alerts/ |

## 2. 数据面请求链（gateway-boot :9300）

gateway4j 不替换 SCG 的请求处理管线——介入点是一组自定义 GlobalFilter + 动态 RouteLocator：

```mermaid
sequenceDiagram
    participant C as 客户端
    participant SCG as SCG FilteringWebHandler（GlobalFilter 链，按 order）
    participant D as DispatchRoutingFilter
    participant P as PluginExecutionFilter
    participant O as OutboundGuardFilter
    participant U as 后端服务

    C->>SCG: HTTP 请求
    Note over SCG: UpstreamErrorMappingFilter（最外层，错误→502/504 信封）
    SCG->>D: 分发路由决策（路径匹配 + 条件评估，嵌套 ≤5 层）
    alt 无匹配
        D-->>C: 404
    else 解析到后置路由
        SCG->>P: 插件链（单链洋葱，S23/S24）
        Note over P: 共享段位置 → 路由段位置（各按 binding sort_order 升序；<br/>路由段覆盖同名共享段；生效配置 = 定义 ‖ binding_config 浅合并）
        P->>O: 链的转发续体 = SCG 原生转发（出站守卫在前）
        O->>U: 转发（出站地址守卫 ADR-008）
        U-->>O: 响应
        O-->>P: 后置段回程（路由段 → 共享段，内→外）
        P-->>SCG: 响应体改写走晚绑定桥（写回时才解析装饰工厂）
        SCG-->>C: 响应
    end
    Note over C,SCG: 失败标记在转发终点设置，错误上抛最外层 → 统一信封 502/504
```

要点：

- **每请求一条链，终点是转发**（ADR-022）：插件不调 `chain.execute` 即短路（转发不发生，
  外层后置段照常执行）；转发成功后插件后置段抛错被吞（fail-open）。
- **位置模型**（ADR-023）：插件行 = 定义（`gw_plugin`）、`gw_route_plugin_binding` 一行 = 位置
  （route_id NULL = 共享段 / 非空 = 路由段）；执行序唯一来源 = 位置 `sort_order`
  （`gw_plugin` 的 scope/sort_order/plugin_phase 列已不存在）。
- **响应体改写唯一路径 = 晚绑定桥**（`ResponseDecoration.decorate` + `PluginResponseDecorationBridgeFilter`）；
  `mutate().response()` 在任何相位不可达。
- **路径匹配** = Spring `PathPattern`（`RoutePathMatcher`，与 SCG 注册层同语义）；
  路由级 SCG 原生谓词/filter 定义串（`gw_route_predicate` / `gw_route_filter`）AND 组合进注册路由。
- **上游超时**：全局 connect 5s / response 30s，路由 metadata 可覆盖（-1 = 不限）。

## 3. 配置同步流（管理面 → 数据面）

```mermaid
graph LR
    A["admin-boot 写库<br/>（事务提交）"] -->|"PUBLISH<br/>gateway4j:config:changed"| R[(Redis)]
    R -->|"SUBSCRIBE<br/>ConfigPushSubscriber"| G["gateway-boot<br/>ConfigPushHandler"]
    G -->|"loadAllConfig()<br/>Caffeine 快照原子替换（无 TTL）"| S["新配置生效<br/>（秒级）"]

    DB[(PostgreSQL)] -.->|"60s 指纹轮询<br/>ConfigPollingScheduler<br/>（兜底：丢推送/Redis 挂/竞态）"| G
    DB -.->|"5min 一致性巡检<br/>条目数比对自愈<br/>（ConfigService @Scheduled）"| G
    G -.->|"水位/一致性上报<br/>Redis HASH per-instance"| M["监控大盘<br/>（degraded 可见）"]
```

三层保障（ADR-004 / ADR-020 / ADR-021）：

1. **主通道**：admin 事务提交后发 Redis pub/sub（payload 契约与订阅方逐字对齐；
   绑定变更 changedType=route、共享段变更 changedType=global-plugin → 全量重载）。
2. **兜底轮询**：60s 指纹比对（`ConfigFingerprint` 覆盖六类配置表：gw_route /
   gw_route_condition / gw_plugin / gw_route_plugin_binding / gw_route_predicate / gw_route_filter）。
3. **巡检自愈**：5min 一次核对缓存条目数与 DB 行数，漂移即重载（默认开，可关）。

配置缓存是**无 TTL 的 Caffeine 快照**（ADR-021）：空闲不会过期消失，只由装载显式刷新；
重载时原子替换，旧请求走旧链、新请求走新链。

## 4. 模块依赖

```mermaid
graph TB
    subgraph 启动层
        GB["gateway4j-gateway-boot<br/>(数据面 :9300)"]
        AB["gateway4j-admin-boot<br/>(管理面 :9301, Flyway)"]
    end
    subgraph 业务层
        ENG["gateway4j-engine<br/>引擎核心"]
        ADM["gateway4j-admin<br/>管理 API"]
        BUI["gateway4j-plugin-builtins<br/>30 个内置类型"]
    end
    subgraph 基础层
        API["gateway4j-plugin-api<br/>插件 SDK"]
        COM["gateway4j-common<br/>实体/枚举/错误码"]
    end
    UI["gateway4j-admin-ui<br/>(前端 :9302, HTTP)"]

    GB --> ENG
    GB --> BUI
    AB --> ADM
    ADM --> ENG
    ENG --> BUI
    ENG --> API
    BUI --> API
    API --> COM
    ENG --> COM
    ADM --> COM
    UI -.->|"HTTP /v1/**"| AB
```

7 个 Maven 模块 + 1 个前端工程；插件运行形态：内置（手工注册进 `PluginInstanceRegistry`，
非 Spring Bean）、JAR（白名单父类加载器 ClassLoader）、Groovy（编译期沙箱）、分组（子链）。

## 5. 部署视图（deploy/docker-compose.yml）

| 服务 | 容器端口 | 宿主端口（默认） | 说明 |
|---|---|---|---|
| admin | 9301 | **19301** | admin-boot；**必须先起且 healthy**（ADR-012：Flyway 只在 admin-boot，gateway 依赖其 schema 就绪） |
| gateway | 9300 | **19300** | gateway-boot；`depends_on: admin (service_healthy)` |
| postgres | 5432 | 19432 | PG 16+，数据卷持久化 |
| prometheus | 9090 | - | 挂载 `deploy/prometheus.yml` + `docs/operations/alerts/gateway4j-alerts.yml` |

宿主端口默认避开本机开发实例（9300/9301/5432），经 `.env.example` 覆盖。
启动顺序硬约束由 `scripts/deploy-smoke.sh --mode=order-check` 反例断言兜底；
Dockerfile 非 root + healthcheck + 优雅停机 30s。

## 6. 安全边界速览

- **管理面**：YML 单管理员（明文/BCrypt）+ `@RequiresToken` JWT；无 RBAC 表；
  写端点 `@RateLimit` + yml path-patterns 双钉；`@Auditable` → `audit_log`（哈希链）。
- **数据面**：出站地址守卫三处（ADR-008）；Groovy 沙箱编译期双层校验（ADR-009）；
  JAR 插件白名单父类加载器（ADR-003）；动态插件两段超时窗口。
- **启动**：`StartupSecretGuard` 拒绝默认/缺失密钥（ADR-011）；部署顺序 admin 先起（ADR-012）。

---

## 深入阅读

| 主题 | 文档 |
|---|---|
| 技术方案（完整设计） | `docs/architecture/technical-design.md` |
| 数据库设计（13 张表现状） | `docs/architecture/database.md` |
| 仓库结构（模块/目录/构建） | `docs/architecture/repository-structure.md` |
| 产品需求（PRD） | `docs/product/prd.md` |
| API 契约 | `docs/reference/api-contract.md` |
| 运维手册 / 密钥轮换 / 性能 | `docs/operations/runbook.md`、`docs/operations/secret-rotation.md`、`docs/operations/performance.md` |
| 关键 ADR | ADR-004（配置推送）、ADR-021（缓存无 TTL）、ADR-022（单链洋葱）、ADR-023（位置模型）——`docs/adr/` |
| 告警规则 | `docs/operations/alerts/README.md` |
