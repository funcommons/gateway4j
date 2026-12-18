# 可视化网关 - 技术方案

## 1. 基础信息

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| 文档状态 | 现行（2026-12-18 按当前实现校准） |
| 创建日期 | 2026-07-14 |
| 关联文档 | `docs/product/prd.md`（PRD）、`docs/architecture/overview.md`（架构总览）、`docs/architecture/database.md`（数据库设计）、`docs/architecture/repository-structure.md`（仓库结构） |

### 1.1 修订历史

| 版本 | 日期 | 变更说明 |
|---|---|---|
| V1.0.0 | 2026-07-14 | 初稿（模块名 gateway4j-server/gateway4j-ui、WebSocket 推送、6 个内置插件均为当时设想） |
| V2.0.0 | 2026-12-18 | 按当前实现重写：真实 7 模块结构、Redis pub/sub 配置推送（WebSocket 方案已归档，ADR-002/004）、30 个内置类型、实际 Micrometer 指标、真实核心类名、JAR/Groovy 装载与沙箱口径、YML 单管理员（RBAC 已删）。期间 S10~S29 的增量演进记录在 git 历史与 ADR |

---

## 2. 架构原则

| # | 原则 | 理由 |
|---|---|---|
| 1 | **响应式非阻塞优先** | 网关作为流量入口，必须以最小线程开销承载高并发；Spring Cloud Gateway 基于 Netty + Reactor，全链路 Mono/Flux 避免线程阻塞 |
| 2 | **插件隔离与沙箱化** | 第三方/用户自定义插件不可信任，必须通过独立 ClassLoader（JAR，白名单父类加载器）或沙箱（Groovy，编译期双层校验）隔离，防止恶意或缺陷代码影响网关主进程稳定性 |
| 3 | **配置驱动路由** | 路由规则、插件位置、条件表达式均由数据库配置驱动，运行时热加载（Redis pub/sub 推送 + 轮询兜底 + 巡检自愈），避免硬编码和重启 |
| 4 | **快速失败与优雅降级** | 上游异常、插件错误、配置缺失时立即短路返回明确错误码，而非静默吞错；同时通过降级策略保证核心转发能力不中断 |
| 5 | **零停机配置更新** | 配置装载进无 TTL 的 Caffeine 不可变快照（ADR-021），重载时原子替换——旧请求走旧链、新请求走新链，更新期间无请求丢失或异常 |

---

## 3. 系统架构

### 3.1 C4 L1 系统上下图

```mermaid
graph TB
    Client["客户端<br/>Web门户 / 小程序门户"] -->|"HTTP/HTTPS 请求"| GW["gateway4j<br/>可视化网关"]
    AdminUser["管理员"] -->|"浏览器"| UI["gateway4j-admin-ui<br/>管理前端"]
    UI -->|"管理操作（REST）"| GW
    GW -->|"SQL 读写"| PG["PostgreSQL"]
    GW -->|"缓存 / pub-sub / 限流"| Redis["Redis"]
    GW -->|"指标拉取"| Prom["Prometheus"]
    GW -->|"HTTP 转发"| BackendA["后端服务 A"]
    GW -->|"HTTP 转发"| BackendB["后端服务 B"]
    GW -->|"HTTP 转发"| BackendC["后端服务 C"]

    style GW fill:#4A90D9,color:#fff,stroke:#2C5F8A
    style UI fill:#7EC8E3,color:#000
    style Client fill:#999,color:#fff
    style AdminUser fill:#999,color:#fff
    style PG fill:#336791,color:#fff
    style Redis fill:#D82A20,color:#fff
    style Prom fill:#E6522C,color:#fff
    style BackendA fill:#6DB33F,color:#fff
    style BackendB fill:#6DB33F,color:#fff
    style BackendC fill:#6DB33F,color:#fff
```

> 数据流方向：客户端 → 网关 → 后端服务（请求流）；后端服务 → 网关 → 客户端（响应流）；
> admin-ui → admin-boot → PostgreSQL/Redis（配置读写流）；Prometheus ← 网关与 admin-boot（单向拉取）。

### 3.2 C4 L2 容器图

```mermaid
graph TB
    Client["客户端"] -->|"HTTP/HTTPS :9300"| Boot["gateway4j-gateway-boot<br/>网关启动模块（Reactive/Netty）"]
    AdminUser["管理员"] -->|"HTTP :9302"| UI["gateway4j-admin-ui<br/>Vue 3 前端"]
    UI -->|"REST API :9301"| Admin["gateway4j-admin-boot<br/>管理后台启动模块（Servlet/Tomcat）"]
    Admin -->|"Flyway 迁移 + 配置读写"| PG[("PostgreSQL")]
    Admin -->|"事务提交后 PUBLISH<br/>gateway4j:config:changed"| Redis[("Redis")]
    Admin -->|"指标快照 / 同步状态 HASH 上报"| Redis
    Redis -->|"SUBSCRIBE config:changed"| Boot
    Boot -->|"配置只读（装载进 Caffeine 快照）"| PG
    Boot -->|"限流 Lua / 令牌桶"| Redis
    Boot -->|"请求转发"| Backend["后端服务集群"]
    Boot -->|"指标暴露"| Prom["Prometheus"]
    Admin -->|"指标暴露"| Prom

    subgraph gateway4j 后端（7 个 Maven 模块）
        Boot
        Admin
        Engine["gateway4j-engine（引擎核心）"]
        Builtins["gateway4j-plugin-builtins（30 个内置类型）"]
        Boot --> Engine
        Engine --> Builtins
        Admin --- Engine
    end

    style Boot fill:#4A90D9,color:#fff,stroke:#2C5F8A
    style Admin fill:#5B9BD5,color:#fff
    style UI fill:#7EC8E3,color:#000
    style Engine fill:#A9CCE3,color:#000
    style Builtins fill:#A9CCE3,color:#000
    style PG fill:#336791,color:#fff
    style Redis fill:#D82A20,color:#fff
    style Prom fill:#E6522C,color:#fff
    style Backend fill:#6DB33F,color:#fff
```

> 数据流方向：客户端 → gateway-boot → 后端（请求流）；admin-ui → admin-boot →
> PostgreSQL（配置写入流）；admin-boot → Redis pub/sub `gateway4j:config:changed` →
> gateway-boot（配置推送流，主通道）；gateway-boot → PostgreSQL（只读配置装载流）；
> gateway-boot ↔ Redis（限流 / 指标快照 / 同步状态）。

### 3.3 部署架构

```mermaid
graph TB
    subgraph DMZ["DMZ 安全区"]
        LB["负载均衡器<br/>Nginx / ALB"]
    end

    subgraph AZ1["可用区 AZ-1"]
        GW1["gateway4j-gateway-boot<br/>网关实例 1 :9300"]
    end

    subgraph AZ2["可用区 AZ-2"]
        GW2["gateway4j-gateway-boot<br/>网关实例 2 :9300"]
    end

    subgraph AdminZone["管理区"]
        Admin["gateway4j-admin-boot<br/>管理后台（单实例）⚠ SPOF :9301"]
        UI["gateway4j-admin-ui<br/>前端 :9302"]
    end

    subgraph TrustedZone["可信数据区"]
        PG["PostgreSQL 16+（备份 + WAL 归档）⚠ SPOF"]
        Redis["Redis（pub/sub + 限流 + 指标快照）⚠ SPOF"]
    end

    subgraph ServiceZone["后端服务区"]
        SvcA["后端服务 A"]
        SvcB["后端服务 B"]
    end

    Client["客户端"] -->|"HTTPS"| LB
    LB -->|"HTTP"| GW1
    LB -->|"HTTP"| GW2
    AdminUser["管理员"] -->|"HTTPS"| UI
    UI -->|"REST"| Admin
    Admin -->|"PUBLISH config:changed"| Redis
    Redis -->|"SUBSCRIBE"| GW1
    Redis -->|"SUBSCRIBE"| GW2
    GW1 -->|"配置只读"| PG
    GW2 -->|"配置只读"| PG
    GW1 -->|"限流 / 快照上报"| Redis
    GW2 -->|"限流 / 快照上报"| Redis
    GW1 -->|"转发"| SvcA
    GW2 -->|"转发"| SvcB
    Admin -->|"SQL 读写"| PG
    Admin -->|"读写"| Redis

    style LB fill:#F5A623,color:#000
    style GW1 fill:#4A90D9,color:#fff
    style GW2 fill:#4A90D9,color:#fff
    style Admin fill:#5B9BD5,color:#fff
    style UI fill:#7EC8E3,color:#000
    style PG fill:#336791,color:#fff
    style Redis fill:#D82A20,color:#fff
```

> 安全域边界：DMZ（仅暴露负载均衡器）→ 应用区（网关实例跨 AZ 部署）→ 管理区（独立网络段，
> 仅管理员可访问）→ 可信数据区。标注 ⚠ SPOF 的组件：admin 单实例不可用**不影响网关转发**
> （网关按内存快照独立运行，只失去配置变更入口）；PG/Redis 故障的降级口径见 §9.6。
> compose 部署（`deploy/docker-compose.yml`）宿主端口：admin 19301、gateway 19300、
> PostgreSQL 19432（避开本机开发实例 9300/9301/5432）。

### 3.4 技术选型

| 层次 | 技术 | 版本 | 说明 |
|---|---|---|---|
| 网关引擎 | Spring Cloud Gateway | 4.3.2 | 响应式非阻塞，基于 Netty |
| Web 框架 | Spring Boot | 3.5.16 | 管理后台 API（Servlet/Tomcat）+ 网关（WebFlux/Netty） |
| 基础框架 | framework4j | v1.10.1 | 鉴权/签名/限流/审计/多Redis/多DataSource（缓存/加密/幂等依赖见 §10.1 现状） |
| 数据库 | PostgreSQL | 16+ | 配置持久化（JSONB） |
| 连接池 | Druid | 1.2.28 | 阿里数据库连接池 |
| ORM | MyBatis-Plus | 3.5.x | 简化 CRUD |
| 配置缓存 | Caffeine（引擎内快照） | 3.1.8 | 路由/插件/谓词/过滤器四类快照，**无 TTL**（ADR-021） |
| 脚本引擎 | Groovy | 4.0.x | Groovy 插件 + Groovy 分发条件（编译期沙箱） |
| 监控 | Micrometer + Prometheus | - | 指标采集与展示（指标名见 §5.4） |
| 日志 | Logback | 1.5.x | 门面唯一 provider（S20-B2 摘除遗留 log4j2 starter）；两侧 boot `logback-spring.xml` 按天 + 50MB 滚动（30 天 / 1GB），pattern 带 traceId MDC |
| 前端 | Vue 3 + TypeScript + Element Plus + Vite | - | 管理后台 UI（fc-web-sdk 壳） |
| 拓扑画布 | 自研 TopologyGraph | - | 路由拓扑画布（拖拽/连线/自动排版；无 Vue Flow / AntV X6 依赖） |

---

## 4. 模块划分

### 4.1 Maven 模块结构

```
gateway4j                          (pom, 父工程，7 个 Maven 模块)
├── gateway4j-gateway-boot         (jar, 网关启动模块, Reactive/Netty, :9300)
├── gateway4j-admin-boot           (jar, 管理后台启动模块, Servlet/Tomcat, :9301, Flyway 迁移)
├── gateway4j-engine               (jar, 网关引擎核心)
│   ├── 路由决策引擎（分发/匹配/谓词绑定/校验/模拟）
│   ├── 插件链装配与执行（单链洋葱 + 位置模型）
│   ├── 动态插件装载（JAR ClassLoader / Groovy 沙箱）
│   └── 配置中心（装载/指纹/订阅/巡检/缓存快照）
├── gateway4j-plugin-api           (jar, 插件 SDK 接口)
├── gateway4j-plugin-builtins      (jar, 内置插件集合, 28 个包 / 注册 30 个内置类型)
├── gateway4j-admin                (jar, 管理后台 REST API: Service/Mapper/Controller)
└── gateway4j-common               (jar, 公共: 实体/枚举/常量/异常/工具)
    └── gateway4j-admin-ui         (npm, Vue 3 前端，端口 9302)
```

### 4.2 模块职责

| 模块 | 职责 | 依赖 |
|---|---|---|
| gateway4j-gateway-boot | 数据面启动：组装引擎与内置插件、Redis 订阅/轮询调度、可观测指标、动态插件注册表 | engine, plugin-builtins, common |
| gateway4j-admin-boot | 管理面启动：admin API + Flyway 迁移 + 配置变更发布 + 监控流（SSE） | admin, common |
| gateway4j-engine | 网关核心：路由决策、插件链装配/执行、动态插件装载、配置装载与同步 | plugin-api, common |
| gateway4j-plugin-api | 插件 SDK：GatewayPlugin / PluginChain / PluginContext / ResponseDecoration 等接口 | common |
| gateway4j-plugin-builtins | 内置插件实现：**30 个内置类型**（`BuiltinPluginTypeRegistry` 注册），28 个包 | plugin-api |
| gateway4j-admin | 管理后台 REST API：路由/插件/绑定/监控/UI 布局/开放 API 等 14 个 Controller | common, engine |
| gateway4j-common | 实体、枚举（ConditionType 等）、错误码表、异常、工具 | 无内部依赖 |
| gateway4j-admin-ui | Vue 3 前端：路由拓扑（自研画布）、插件管理、监控大盘、开发者门户 | admin API（HTTP） |

---

## 5. 核心设计

### 5.1 路由决策引擎

#### 5.1.1 路由模型

```
RouteConfig（路由配置，gw_route 行 + 关联表）
├── id: Long
├── routeName: String
├── routeType: RouteType (DISPATCH / BACKEND)
├── host: String          (DOMAIN 节点 Host，四层拓扑一等字段)
├── path: String          (后置路由的匹配路径，SCG PathPattern 语义)
├── upstreamUrl: String   (后置路由的后端地址)
├── environment: String   (环境，默认 default；唯一键 environment+route_name)
├── metadata: JSONB       (SCG RouteDefinition.metadata 同义 + node_role)
├── predicates/filters: List<String>  (gw_route_predicate / gw_route_filter 定义串)
├── status: RouteStatus
├── conditions: List<Condition>  (分发路由的条件列表)
└── plugins: List<Binding>       (插件位置：共享段 + 路由段)

Condition（分发条件，gw_route_condition）
├── id: Long
├── conditionType: ConditionType (13 类，见 database.md §9.7)
├── operator: String       (eq/ne/contains/regex/...)
├── key: String            (条件键，如 header name)
├── value: String          (条件值)
├── priority: Integer      (优先级，小值优先)
└── targetRouteId: Long    (匹配后跳转的路由 ID)
```

#### 5.1.2 请求处理流程

```
请求进入
  │
  ▼
路径匹配 → 找到入口分发路由
  │
  ▼
分发路由决策循环 ─────────────────────┐
  │                                   │
  ├─ 评估条件（按 priority 排序）       │
  │   ├─ 匹配 → 跳转目标路由           │
  │   │   ├─ 目标是分发路由 → 回到循环 ─┘
  │   │   └─ 目标是后置路由 → 继续
  │   └─ 无匹配 → 返回 404
  │
  ▼
插件链（S23 单链洋葱：每请求一条，终点是转发，见 5.2.2）
  │
  ├─ 前置段（外→内）：共享段位置 → 路由段位置（各按位置 sort_order 升序；
  │   路由段有同名定义的共享段位置被覆盖、不进链，见 5.2.2 与 ADR-023）
  │   └─ 插件不调 chain.execute 即短路：转发不发生，外层后置段照常执行
  │      （命中 / 鉴权拒绝 / Mock 都进日志与指标）
  ▼
转发至后端服务（Spring Cloud Gateway 原生转发 = 链终点）
  │   失败标记在转发终点设置（每次尝试前清空），错误上抛最外层统一信封 502/504
  ▼
后置段（内→外回程）：路由段位置 → 共享段位置
  │   转发成功之后插件后置段抛错 → 吞掉（fail-open），响应照常写回
  ▼
返回响应（响应体改写走晚绑定桥；响应头 / 状态码改写走 beforeCommit）
```

#### 5.1.3 嵌套深度与循环检测

- 最大嵌套深度 5 层，超过返回错误码 10604 (DEPTH_EXCEEDED)
- 配置保存时通过有向图 DFS 检测循环引用，存在则拒绝
- 运行时增加深度计数器，防止配置错误导致无限循环

### 5.2 插件体系

> 插件体系设计借鉴 Apache ShenYu 的 ShenyuPlugin + ShenyuPluginChain 模式（详见
> `docs/product/prd.md`），但解耦了 ShenYu 的 BaseDataCache 单例和 ShenyuContext 共享常量，
> 采用 PluginContext 类型安全封装和数据库配置驱动。

#### 5.2.1 插件接口设计

```java
/**
 * 插件 SDK 核心接口（gateway4j-plugin-api）
 * 所有插件（内置/JAR/Groovy/分组）均实现此接口
 */
public interface GatewayPlugin {

    /** 插件唯一标识 */
    String pluginId();

    /** 插件名称 */
    String pluginName();

    /** 描述性阶段元数据（S23 起不参与排序，数据库亦无对应列）：PRE / POST / AROUND */
    String phase();
    String PHASE_PRE = "PRE";       // 纯前置（默认短路 / 守卫类）
    String PHASE_POST = "POST";     // 纯后置（观察类：观察逻辑须写成 chain.execute(exchange).doOnSuccess(...)）
    String PHASE_AROUND = "AROUND"; // 前后都有（观测 / 治理类）

    /**
     * 插件实例元数据（如分组的组内顺序）。⚠ 不参与网关执行序——单链下执行序的唯一来源
     * 是 gw_route_plugin_binding.sort_order（S24 位置模型，ADR-023；gw_plugin 的
     * scope/sort_order 列已删除）。
     */
    int order();

    /** 是否跳过（组合期或执行期跳过，进 PluginExecutionStats skipped 口径） */
    default boolean skip(ServerWebExchange exchange) { return false; }

    /**
     * 洋葱钩子（S23 单链）：调 chain.execute(exchange) 把请求交给下游（最终到转发终点），
     * 在返回的 Mono 上挂 doOnSuccess/doOnError 即后置段；不调 chain.execute 即短路
     * （请求到此为止，外层插件的后置段照常执行）。
     */
    Mono<Void> execute(ServerWebExchange exchange, PluginChain chain);

    /**
     * S24 位置模型（ADR-023）：引擎与所有包装器的调用入口。ctx.config() 是当前链
     * 位置的生效配置（定义配置 ‖ 位置覆盖配置，浅合并）——内置插件自 B4/B5 起改为
     * 执行期经它取配置。默认实现落回旧签名：只实现旧签名的第三方 JAR / Groovy 插件
     * 行为不变，但位置覆盖配置对它们不生效（设计内边界，见 ADR-023 后果②）。
     */
    default Mono<Void> execute(PluginContext ctx, PluginChain chain) {
        return execute(ctx.exchange(), chain);
    }

    /** 插件配置变更回调（S24 起只留「定义配置兜底 + 资源初始化」，默认空实现） */
    default void onConfigChange(PluginConfig config) {}

    /** 插件销毁回调（默认空实现） */
    default void onDestroy() {}
}

/** 插件链 */
public interface PluginChain {
    Mono<Void> execute(ServerWebExchange exchange);
}

/** 插件上下文：ServerWebExchange attributes 的类型安全封装 + 当前链位置的生效配置（S24） */
public interface PluginContext {
    <T> T get(String key, Class<T> type);
    void set(String key, Object value);
    ServerWebExchange exchange();

    /** 当前链位置的生效配置（定义配置 ‖ 位置覆盖配置）；请求级 ctx 无配置 → null */
    PluginConfig config();

    /** 共享同一 exchange、携带给定生效配置的新视图（get/set 语义不变，原 ctx 不受影响） */
    default PluginContext withConfig(PluginConfig config) { ... }
}
```

#### 5.2.2 插件链执行

S23 单链洋葱模型（ADR-022）+ S24 位置模型（ADR-023）：每请求只装配一条链，终点是转发。
执行的最小单位是 `gw_route_plugin_binding` 的一个**位置**（`ChainEntry`：定义行关键字段定格 +
位置 bindingId + 段内顺序 + 生效配置），装配顺序 = **共享段位置**（`route_id IS NULL`、定义 ENABLED，
位置 `sort_order` 升序、同值按 binding id 兜底）**去掉被本路由路由段覆盖的** → **该路由的路由段位置**
（绑定 `sort_order` 升序、同值按 binding id 兜底）；`plugin_phase` 不参与装配与排序。index 0 最外层：
排前者**前置段先执行、后置段后执行**。

**覆盖规则**（一条链里一个定义只出一个生效位置）：本路由的路由段有某定义的位置，就用它
（配置与位置都以路由段为准），共享段的同名位置不进链——否则 logging / metrics 双跑
（S14-B4 修的病在位置模型下的等价物）。分发路由只装解析到的目标路由的路由段。

**每位置配置**：生效配置 = 定义配置（`gw_plugin.config`）‖ 位置覆盖配置（`binding_config`），
JSON 对象浅合并（`EffectiveConfigs.merge`，同名键位置覆盖、非法输入 fail-open 退化）。
`ConfiguredPlugin` 在每次执行时把生效配置以不可变视图（`ctx.withConfig(effective)`）绑给委托，
插件经 `ctx.config()` 读取；通用键 `on_error` 同样从生效配置取。

```
请求（自上而下）
  │
  ▼
┌ 共享段插件 A ─────────────────────────┐  最外层（index 0）
│  前置段 A                             │
│  ┌ 共享段插件 B ──────────────────┐  │
│  │  前置段 B                       │  │
│  │  ┌ 路由段插件 X ──────────┐   │  │
│  │  │  前置段 X                │   │  │
│  │  │  ┌ 路由段插件 Y ───┐   │   │  │
│  │  │  │  前置段 Y         │   │   │  │
│  │  │  │  ┌───────────┐  │   │   │  │
│  │  │  │  │ 转发终点   │  │   │   │  │  ← SCG 原生转发（链的终点）
│  │  │  │  └───────────┘  │   │   │  │
│  │  │  │  后置段 Y        │   │   │  │
│  │  │  └─────────────────┘   │   │  │
│  │  │  后置段 X                │   │  │
│  │  └────────────────────────┘   │  │
│  │  后置段 B                       │  │
│  └────────────────────────────────┘  │
│  后置段 A                             │
└──────────────────────────────────────┘
  │
  ▼
响应（自下而上写回）
```

语义要点（详见 ADR-022）：

- **短路** = 插件不调 `chain.execute`：转发不发生，外层插件的后置段照常执行——命中 / 鉴权拒绝 / Mock 都进日志与指标。
- **错误**：转发失败标记在转发终点设置（每次尝试前清空，重试成功不误标），错误上抛最外层 `UpstreamErrorMappingFilter`（502/504 统一信封）；转发成功之后插件后置段抛错 → 吞掉（fail-open），响应照常写回。
- **响应体改写唯一路径 = 晚绑定桥**（`PluginResponseDecorationBridgeFilter`，order=NettyWriteResponseFilter.WRITE_RESPONSE_FILTER_ORDER-1）：插件经 `ResponseDecoration.decorate(exchange, factory)` 注册装饰工厂，写回时才解析应用，多插件按「包住已有工厂」叠加（后注册者 = 写回链最外层）；`mutate().response()` 在本引擎任何相位都不可达，禁止再用。响应**头 / 状态码**改写走 `beforeCommit`（上游头提交前一刻才在场）。
- **动态插件超时两段窗口**（`TimeoutGuardedPlugin`，默认 1000ms）：调 `chain.execute` 之前 ≤ T（插件自身工作）、下游终止后插件收尾 ≤ T——委派型 Groovy / JAR 插件不把超时压到上游响应上。
- 插件行 / 位置行（绑定行与共享段位置）变更经配置指纹触达网关（S23-B1 起指纹覆盖全部六类配置表；S24 起共享段写操作另发 global-plugin 事件 → 网关全量重载，见 5.3.2）。

#### 5.2.3 插件类型实现

| 类型 | 实现方式 | 加载方式 |
|---|---|---|
| 内置插件 | 实现 `GatewayPlugin`，**非 Spring Bean** | 启动时 `ServerAutoConfiguration` 手工 `new` 后注册进 `PluginInstanceRegistry`（配置 ENABLED+完整才进链） |
| JAR 插件 | 实现 `GatewayPlugin`，独立 ClassLoader（白名单父类加载器） | 上传后动态加载（见 5.2.4） |
| Groovy 插件 | 实现 `GatewayPlugin`，Groovy 编译（编译期沙箱） | 配置后热编译（见 5.2.5） |
| 分组插件 | `GroupPlugin` 持有成员插件，`GroupPluginChain` 子链 | 组合已有插件定义 |

> 内置插件不是 Spring Bean：插件实例在 gateway-boot 的 `ServerAutoConfiguration` 中逐个
> `new` 并 `registry.register(...)`（共 30 个内置类型），由 `PluginInstanceRegistry` 统一
> 供给链装配；动态行（JAR/GROOVY/GROUP）由 `DynamicPluginLoader` 按数据库行装卸。

#### 5.2.4 JAR 插件动态加载

```
上传 JAR（admin）
  │
  ▼
校验 JAR 结构（PluginUploadService：结构/MD5/主类探测，失败返回具体原因）
  │
  ▼
落 gw_plugin_jar（jar_path / jar_md5 / main_class）
  │
  ▼
引擎 JarPluginLoader 装载（gw_plugin_jar 行）
  ├─ URLClassLoader（父类加载器 = SandboxedParentClassLoader 白名单视图，见 §8.1）
  ├─ 插件类解析（按序）：
  │   ① META-INF/services/fun.commons.gateway4j.plugin.api.GatewayPlugin（SPI 描述符）
  │   ② gw_plugin_jar.main_class（行内主类）
  │   ③ 全 class 条目扫描（第一个具体 GatewayPlugin 实现，镜像 admin 探测逻辑）
  ├─ 校验：具体类 + 可实例化（无参构造），失败抛 PluginLoadException
  ▼
TimeoutGuardedPlugin 包装（两段超时窗口，pluginId 钉回 gw_plugin.plugin_id）
  │
  ▼
注册进 PluginInstanceRegistry → 按 gw_route_plugin_binding 位置进链
  │
  ▼
启用/禁用/卸载 → 动态装卸（卸载关闭 ClassLoader 释放资源）
```

#### 5.2.5 Groovy 脚本插件

Groovy 插件的装载链路（真实类，均在 `gateway4j-engine` plugin/loader 包）：

| 类 | 职责 |
|---|---|
| `GroovyPluginLoader` | 把 `gw_plugin_groovy` 行编译为 `GatewayPlugin` 实例（`GroovyPluginHandle` 持有脚本 MD5 与实例，脚本变更重编译） |
| `GroovySandbox` | 编译期沙箱（见 §8.2）：`secureCompilerConfiguration()` 产出带白名单/黑名单的 `CompilerConfiguration` |
| `TimeoutGuardedPlugin` | 每个动态插件实例（GROOVY/JAR）统一包装：两段超时窗口 + 行绑定身份 |
| `PluginUploadService`（admin） | 上传/保存前用**与引擎完全同一套**沙箱预检（`compileSandboxed`），`POST /v1/plugins/validate-groovy` 端点提供前端实时校验 |

```java
// 引擎侧装载（简化）
GroovyClassLoader loader = new GroovyClassLoader(parent, GroovySandbox.secureCompilerConfiguration());
Class<?> clazz = loader.parseClass(scriptContent, GroovySandbox.SANDBOX_SOURCE_PREFIX + name);
GatewayPlugin instance = (GatewayPlugin) clazz.getDeclaredConstructor().newInstance();
return new GroovyPluginHandle(row, new TimeoutGuardedPlugin(row.pluginId(), instance, timeout));
```

#### 5.2.6 分组插件

```java
public class GroupPlugin implements GatewayPlugin {

    private final String groupId;
    private final List<GatewayPlugin> plugins;  // 子链执行

    @Override
    public Mono<Void> execute(ServerWebExchange exchange, PluginChain chain) {
        // 创建子链，依次执行分组内插件
        return new GroupPluginChain(plugins).execute(exchange)
            .then(chain.execute(exchange));
    }
}
```

> **S24 位置模型**：成员各取**自己定义行**的配置（成员的生效配置 = 成员定义 ‖ 成员自己的
> 位置覆盖配置）；组的位置覆盖配置只作用于组本身（通用键，如 `on_error`），不下渗给成员。

### 5.3 配置中心

#### 5.3.1 配置加载

```
网关启动
  │
  ▼
从数据库加载全量配置
  ├─ 路由配置（含条件、插件位置）
  ├─ 插件定义（含 JAR/Groovy/分组）
  └─ 插件位置（共享段 + 各路由路由段）
  │
  ▼
写入 Caffeine 本地缓存快照（无 TTL，刷新只由装载显式驱动，ADR-021）
  │
  ▼
构建路由匹配模型（RoutePathMatcher PathPattern + 条件索引）
  │
  ▼
构建链位置索引（S24 位置模型，ADR-023）
  ├─ 共享段索引：route_id IS NULL 的位置 → List<ChainEntry>
  │  （定义行存在且 ENABLED，位置 sort 升序、同值按 binding id）
  └─ 路由段索引：Map<routeId, List<ChainEntry>>（同款过滤与排序；
     生效配置 = 定义配置 ‖ binding_config 在装载期合并好）
  │
  ▼
网关就绪，开始接收请求（请求期 composeChain(routeId) O(1) 装配有效链）
```

#### 5.3.2 配置热更新

```
管理后台修改配置（事务内写库）
  │
  ▼
事务提交后 ConfigChangeNotifier PUBLISH Redis pub/sub「gateway4j:config:changed」
（payload 契约与引擎侧订阅方逐字对齐；绑定写操作 changedType=route、
 共享段写操作 changedType=global-plugin → 网关全量重载）
  │
  ▼
gateway-boot ConfigPushSubscriber（RedisMessageListenerContainer）收到消息
  │
  ▼
engine ConfigPushHandler → ConfigService.loadAllConfig()
  ├─ 重新装载六类配置表
  ├─ Caffeine 快照原子替换（无 TTL，ADR-021）
  └─ 发布 ConfigLoadedEvent（路由定位器 / 分发器重建路由模型）
  │
  ▼
秒级生效（主通道完成）
```

兜底与自愈（独立于主通道）：

- **60s 指纹轮询**：`ConfigPollingScheduler` 比对 DB 配置指纹（`ConfigFingerprint`）与本地
  版本，版本前进即全量重载——覆盖「推送丢失 / Redis 不可用 / 提交竞态」三类缺口。
- **5min 一致性巡检**：`ConfigService` 内 `@Scheduled`（`gateway4j.config.consistency-patrol.*`，
  默认 300000ms）核对四个配置缓存条目数与 DB 行数，漂移即自愈重载。

> **S23-B1 起的触达口径（ADR-022 决策 11）**：绑定写操作（bind / update / unbind / sort）
> 也发布 `ConfigChangeEvent` 并广播 Redis pub/sub `gateway4j:config:changed`
> （changedType=route）——此前四个绑定写方法既不推送也不改指纹，单独一次绑定变更在网关
> 侧从不生效。**S24-B2b 起（ADR-023）**：共享段位置写操作（放置 / 更新 / 移出 / 排序）各发
> 恰好一条 `GLOBAL_PLUGIN` 事件（changedType=global-plugin → 网关全量重载；排序全跳过 =
> 数据零变化时不发事件），快照回滚替换共享段后同样补发。网关侧指纹（`ConfigFingerprint`）
> 覆盖引擎装载的**全部六类表**：
> gw_route / gw_route_condition / gw_plugin / gw_route_plugin_binding /
> gw_route_predicate / gw_route_filter；合并规则 = 逐行哈希先经 fmix64 非线性扩散、
> 再对行求和——求和可交换（行序无关，UPDATE 改物理行序不假报警）、fmix64 扩散保证
> 「两行互换某字段值」（拖拽换位）可检出。

#### 5.3.3 推送可靠性

- 主通道：Redis pub/sub `gateway4j:config:changed`（秒级传播；pub/sub 为 at-most-once，
  实例离线/重连窗口内的消息不补投）
- 兜底一：60s 配置指纹轮询（`ConfigPollingScheduler`，`gateway4j.config.poll-interval-ms`，
  默认 60000；初始延迟 30s）
- 兜底二：5min 一致性巡检自愈（`ConfigService` 巡检，默认开，可关）
- 多实例状态上报：指标快照与同步状态按 Redis HASH per-instance field 写入
  （`MetricsSnapshotPublisher` / `ConfigSyncStatusPublisher`），admin 侧
  `ConfigSyncStatusService` 汇总出 `instance_count / instances / instances_out_of_sync /
  degraded / degraded_reason`，监控大盘可见各实例水位与一致性状态（ADR-020 水位语义）

### 5.4 监控指标

基于 Micrometer 采集，Prometheus 拉取（deploy/prometheus.yml 双 target：gateway 9300 + admin 9301）。
以下为**实际导出的指标**（`gateway4j-plugin-builtins` MetricsPlugin、engine `PluginExecutionStats`、
gateway-boot `GatewayObservabilityMetrics`；前缀可经 metrics 插件配置 `metricsPrefix` 调整，默认 `gateway4j`）：

| Prometheus 指标名 | Micrometer 名 | 类型 | 标签 | 说明 |
|---|---|---|---|---|
| `gateway4j_requests_total` | `gateway4j.requests.total` | Counter | method, path | 请求总数（MetricsPlugin 前置段计数） |
| `gateway4j_request_latency_seconds` | `gateway4j.request.latency` | Timer（分位 gauge） | method, path, status | 请求延迟；成功与失败两条路径都记录——失败请求按引擎映射的 502/504 计入 status 标签 |
| `gateway4j_requests_errors_total` | `gateway4j.requests.errors` | Counter | method, path, status | 错误请求数 |
| `gateway4j_plugin_execution` | 同名 | Counter | plugin, plugin_id, phase, result(ok/skipped/error) | 插件执行结果计数（`PluginExecutionStats`，ok=执行完成 / skipped=组合期或 skip()/error=抛错被链处理） |
| `gateway4j_in_flight` | `gateway4j.in_flight` | Gauge | instance | 当前 in-flight 请求数（`InFlightRequestTracker`，per-instance） |
| `gateway4j_config_sync_watermark_seconds` | `gateway4j.config.sync.watermark.seconds` | Gauge | instance | 配置水位：距「最近一次成功同步检查」的秒数（ADR-020 语义，空闲不单调增长误报） |

> 口径说明：① 延迟/错误指标是**分位 gauge + Counter**，无 `_bucket` histogram；②
> 告警规则与阈值见 `docs/operations/runbook.md` 与 `docs/operations/alerts/`（7 条规则）；
> ③ `gateway4j_config_push_failures_total` 是告警文档中的预留 TODO，代码尚未导出。

---

## 6. 关键类设计

### 6.1 包结构

```
fun.commons.gateway4j
├── engine（gateway4j-engine）             # 网关引擎
│   ├── config                             # 配置中心
│   │   ├── cache                          # Caffeine 快照（RouteConfigCache / PluginConfigCache /
│   │   │                                  #   RoutePredicateCache / RouteFilterCache，无 TTL）
│   │   ├── sync                           # ConfigPushHandler（推送处理）/ ConfigSyncService（指纹比对）
│   │   ├── event                          # ConfigChangeEvent / ConfigLoadedEvent
│   │   └── ConfigService                  # 装载 / composeChain / 指纹 / 一致性巡检 / StartupSecretGuard
│   ├── filter                             # SCG GlobalFilter 桥：DispatchRoutingFilter / PluginExecutionFilter /
│   │                                      #   OutboundGuardFilter / UpstreamErrorMappingFilter /
│   │                                      #   PluginResponseDecorationBridgeFilter / LateBindingResponseDecorator
│   ├── metrics                            # InFlightRequestTracker（in-flight gauge）
│   ├── plugin
│   │   ├── chain                          # PluginChainFactory / DefaultPluginChain / ChainEntry /
│   │   │                                  #   ConfiguredPlugin / EffectiveConfigs / FailSafePluginChainRunner
│   │   ├── loader                         # JarPluginLoader / GroovyPluginLoader / GroovySandbox /
│   │   │                                  #   SandboxedParentClassLoader / TimeoutGuardedPlugin / DynamicPluginLoader
│   │   ├── runtime                        # PluginInstanceRegistry（插件实例注册表）
│   │   ├── group                          # GroupPlugin / GroupPluginChain
│   │   └── metrics                        # PluginExecutionStats（gateway4j_plugin_execution）
│   ├── route
│   │   ├── locator                        # DynamicRouteLocator（SCG RouteLocator 适配）
│   │   ├── matcher                        # RoutePathMatcher（Spring PathPattern）/ RouteConditionMatcher
│   │   ├── dispatcher                     # RouteDispatcher（分发决策 / 嵌套 / 深度）
│   │   ├── predicate / filter             # SCG 原生谓词与 filter 定义串绑定支持
│   │   ├── simulate                       # 路由模拟器（管理面 route-simulate 后端）
│   │   └── validator                      # RouteValidator（循环/深度/参数校验）
│   └── web                                # GatewayErrorResponses（统一错误出口）
├── plugin.api（gateway4j-plugin-api）     # 插件 SDK
│   ├── GatewayPlugin / PluginChain / PluginContext / PluginConfig / PluginResult
│   ├── ResponseDecoration                 # 响应体改写晚绑定桥 SPI（插件侧入口）
│   ├── DefaultPluginContext               # 插件上下文默认实现
│   └── AbstractGatewayPlugin              # 插件基类
├── plugin.builtins（gateway4j-plugin-builtins）  # 内置插件（28 包 / 30 类型）
│   ├── security / cache / ratelimit / sharing / logging / tracing / metrics
│   ├── jwt / keyauth / basicauth / oauth2 / sign / waf / sentinel / circuitbreaker / retry
│   ├── mock / request / redirect / rewrite / parammapping / modifyresponse / contextpath
│   ├── cryptor / dingtalk / watermark / websocket / logging.kafka / logging.elasticsearch
│   └── common（内置插件共享基类与配置模型）
├── admin（gateway4j-admin）               # 管理后台
│   ├── controller                         # 14 个 REST Controller（清单见 repository-structure.md §2）
│   ├── service                            # 业务逻辑（路由/插件/绑定/共享链/导入快照/同步状态等）
│   ├── mapper / model / config / validation / web
└── common（gateway4j-common）             # 公共模块
    ├── model / enums / constant / exception / security / mapper / logging / util
```

### 6.2 核心类

| 类 | 职责 |
|---|---|
| `DispatchRoutingFilter` | SCG GlobalFilter（order = `RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER` + 10）：分发路由决策入口——路径/条件匹配、嵌套解析、无匹配 404 |
| `RouteDispatcher` | 分发决策引擎：条件评估、嵌套循环、深度控制、目标路由解析 |
| `RoutePathMatcher` | 路径匹配（Spring `PathPattern`，与 SCG 注册层同源同语义；engine / SCG 注册层 / admin 模拟器三层共享） |
| `RouteConditionMatcher` | 分发条件匹配（13 类条件、operator、priority、预编译缓存） |
| `DynamicRouteLocator` | 实现 SCG `RouteLocator`：BACKEND 路由注册真实 PathPredicate + SCG 原生谓词（AND 组合），失败语义 fail-closed |
| `PluginExecutionFilter` | SCG GlobalFilter（order=Dispatch+10）：S23 单链装配与执行、转发终点、失败标记（S24 走 `ConfigService.composeChain` 覆盖规则） |
| `OutboundGuardFilter` | SCG GlobalFilter（order=Plugin+10）：出站地址守卫（ADR-008，转发前校验目标地址） |
| `UpstreamErrorMappingFilter` | SCG GlobalFilter（order=HIGHEST+1，最外层）：上游错误 → 统一信封 502/504（ADR-015） |
| `PluginChainFactory` | 装载期构建共享段 / 路由段位置索引，请求期 O(1) 装配有效链 |
| `DefaultPluginChain` | 插件链默认实现，按序执行插件 |
| `ChainEntry` | S24 链位置不可变索引快照（定义行关键字段定格 + 位置 bindingId + 段内顺序 + 生效配置） |
| `EffectiveConfigs` | S24 生效配置合并（定义配置 ‖ 位置覆盖配置，JSON 对象浅合并，fail-open 边界） |
| `ConfiguredPlugin` | 把位置顺序与生效配置（`ctx.withConfig` 不可变视图）钉到共享插件实例上的适配器；`on_error` 从生效配置提取 |
| `FailSafePluginChainRunner` | 单链执行与三类错误边界（fail-open / 转发错误传播 / 转发成功后吞后置段错误） |
| `PluginResponseDecorationBridgeFilter` | 响应体改写晚绑定桥（order=WRITE_RESPONSE-1，写回时解析装饰工厂，唯一体改写路径） |
| `TimeoutGuardedPlugin` | 动态插件两段超时窗口（委派前 ≤ T、下游终止后收尾 ≤ T）+ 行绑定身份 |
| `JarPluginLoader` | JAR 插件动态加载器（独立 URLClassLoader + SPI/main_class/全扫描三级解析） |
| `SandboxedParentClassLoader` | JAR 插件父类加载器白名单视图（plugin-api+common+Spring 子集+Reactor+SLF4J+JDK，见 §8.1） |
| `GroovyPluginLoader` / `GroovySandbox` | Groovy 脚本编译装载 + 编译期沙箱（白名单/黑名单，见 §8.2） |
| `DynamicPluginLoader` | 动态插件行装卸编排（启用/禁用/卸载/重编译） |
| `PluginInstanceRegistry` | 插件实例注册表（内置手工注册 + 动态行装卸的统一入口） |
| `GroupPlugin` / `GroupPluginChain` | 分组插件与子链 |
| `ConfigService` | 配置装载、Caffeine 快照、composeChain、指纹、一致性巡检 |
| `ConfigPushHandler` / `ConfigPushSubscriber` | Redis pub/sub 推送处理（engine）与订阅桥（gateway-boot） |
| `ConfigPollingScheduler` | 60s 指纹轮询兜底 |
| `ConfigFingerprint` | 六类配置表指纹（fmix64 扩散 + 求和合并） |
| `GatewayObservabilityMetrics` | in-flight 与配置水位 gauge（gateway-boot） |

---

## 7. 与 Spring Cloud Gateway 的集成

### 7.1 集成方式

不替换 Spring Cloud Gateway 的核心转发能力：**保留 SCG 标准请求处理链**（DispatcherHandler →
HandlerMapping → FilteringWebHandler），gateway4j 以**一组自定义 GlobalFilter**（`gateway4j-engine`
filter 包）+ 动态 RouteLocator 的方式介入：

```
请求 → SCG DispatcherHandler / RoutePredicateHandlerMapping（框架原生）
         │
         ▼
       SCG FilteringWebHandler（GlobalFilter 链，按 order 排序）
         │
         ├─ UpstreamErrorMappingFilter   （HIGHEST_PRECEDENCE+1，最外层：错误 → 502/504 信封）
         ├─ DispatchRoutingFilter        （分发路由决策：路径/条件匹配 → 目标路由；无匹配 404）
         ├─ PluginExecutionFilter        （S23 单链洋葱：共享段位置 → 路由段位置 → [转发续体]）
         │     └─ [转发续体 = SCG 原生转发]  ← 链的终点
         ├─ OutboundGuardFilter          （出站地址守卫，转发前校验目标地址）
         ├─ NettyRoutingFilter 等 SCG 原生转发过滤器（实际转发）
         │
         ▼
       响应写回（体改写经晚绑定桥 PluginResponseDecorationBridgeFilter（WRITE_RESPONSE-1），
                 头 / 状态码改写经 beforeCommit）→ 响应返回
```

**与 SCG 内部机制的协作说明**：

- gateway4j **没有自定义 WebHandler**（V1 初稿设想的 GatewayWebHandler 未实现，已放弃）：
  介入点全部是 GlobalFilter 与 RouteLocator，天然复用 SCG 的路由匹配、过滤器排序与转发管线。
- `DispatchRoutingFilter`（order = `RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER + 10`）
  在 SCG 的 URL 组装之后执行，完成「分发路由 → 后置路由」的决策，把目标路由解析结果放进
  exchange；`PluginExecutionFilter`（order = Dispatch + 10）随后装配并执行插件链，链的转发
  续体就是 SCG 原生转发（Retry / CircuitBreaker 等算子包住的是整条下游含转发）。
- `DynamicRouteLocator` 为每条 BACKEND 路由注册**真实 PathPredicate**（由配置 path 生成，
  SCG PathPattern 语义），并叠加 `gw_route_predicate` 的 SCG 原生谓词（AND 组合）；SCG 的
  路由匹配因此参与准入判断，分发决策与注册层语义一致（`RoutePathMatcher` 三层共享）。
- SCG 的 `FilteringWebHandler` 与 Netty 转发（`NettyRoutingFilter`）原样使用；上游超时
  （connect-timeout / response-timeout 及路由级 metadata 覆盖）见 §7.3。

### 7.2 RouteLocator 适配

自定义 `DynamicRouteLocator` 实现 `RouteLocator`，从配置缓存读取后置路由，动态生成 SCG `Route`：

```java
public class DynamicRouteLocator implements RouteLocator {

    private final Supplier<List<ResolvedRoute>> routeSupplier;      // 引擎配置快照
    private final Function<Long, List<String>> predicateLookup;     // gw_route_predicate 定义串（S12-1）

    @Override
    public Flux<Route> getRoutes() {
        return Flux.fromIterable(routeSupplier.get())
            .map(this::toScgRoute);   // BACKEND 路由：PathPattern 谓词 + SCG 原生谓词 AND 组合
    }
}
```

- BACKEND 路由：`path` → SCG `PathPattern` 谓词；`gw_route_predicate.definition` → SCG 原生
  `RoutePredicateFactory` 绑定；两者 AND 组合（`ScgRoutePredicateSupport`）。
- SCG 原生 filter 定义串（`gw_route_filter`）由 `ScgRouteFilterSupport` 绑定到
  `Route.gatewayFilters`（S12-7a）。
- 失败语义 fail-closed：谓词/filter 定义串非法时按 §5.15/§5.16 的口径跳过或判恒不匹配。

### 7.3 上游超时：数据面默认值与路由级覆盖（S14-B8）

不配响应超时的路由遇到「只 accept 不回话」的挂死上游会**无限悬挂**（连接阶段 Netty
渠道默认 30s，响应等待阶段没有任何超时——即便 S14-B7 的 504 映射已就位也不可达）。
数据面 `application.yml` 以 SCG 4.3.2 `HttpClientProperties` 的绑定前缀
`spring.cloud.gateway.server.webflux.httpclient` 配置全局默认：

| 配置项 | 类型 | 默认值 | 生效点 | 超时映射 |
|---|---|---|---|---|
| `connect-timeout` | Integer（毫秒） | `5000` | `HttpClientFactory` 设为共享 HttpClient 的 `ChannelOption.CONNECT_TIMEOUT_MILLIS` | HTTP 502 + code 50200（`UpstreamErrorMappingFilter`，S14-B7） |
| `response-timeout` | Duration | `30s` | `NettyRoutingFilter#getResponseTimeout(route)` 每请求读取（路由 metadata 缺省时回退本值） | HTTP 504 + code 50400（同上） |

```yaml
spring:
  cloud:
    gateway:
      server:
        webflux:
          httpclient:
            connect-timeout: 5000
            response-timeout: 30s
```

**按路由覆盖**（SCG 原生 metadata，`RouteMetadataUtils.CONNECT_TIMEOUT_ATTR` /
`RESPONSE_TIMEOUT_ATTR`；静态属性路由 `spring.cloud.gateway.server.webflux.routes[N].metadata.*`
（S20-B2 起新前缀；与前端 scgYaml.ts 解析的用户粘贴 SCG YAML 旧前缀写法无关——那是
产品对外导入契约）与数据库路由 `gw_route.metadata` JSONB 透传等效——
`DynamicRouteLocator` 已把 metadata 装到 `Route.metadata`）：

```yaml
metadata:
  connect-timeout: 10000    # 毫秒；缺省回退全局 5000
  response-timeout: 60000   # 毫秒；缺省回退全局 30s
```

SSE / 大文件 / 长轮询等长流路由按需放宽到更大值，或彻底不限：

```yaml
metadata:
  response-timeout: -1      # 负值 = 该路由不限响应超时，直接绕过全局默认
```

覆盖语义以 SCG 4.3.2 `NettyRoutingFilter` 源码为准：

- metadata `response-timeout` **包含键**且值 ≥ 0 → `Duration.ofMillis(value)`；值 < 0 →
  `null` = 不限，且**不再回退**全局默认；值非数字串（`NumberFormatException`）→ 回退
  全局默认；
- metadata `connect-timeout` 值非 null → 原样透传 `CONNECT_TIMEOUT_MILLIS`（Integer 或
  数字串；≤0 时 Netty 不挂连接超时任务，没有「-1 绕过全局」分支）；缺键 → 全局
  `connect-timeout`；两者皆无 → Netty 渠道默认 30s。

守卫测试：`DefaultUpstreamTimeoutE2ETest`（无 metadata 路由 × 全局默认收紧版 → 504
窗口 / 502）与 `DefaultUpstreamTimeoutDefaultsTest`（`HttpClientProperties` 注入钉住
5000ms / 30s 默认值本身）。

---

## 8. 安全设计

### 8.1 插件隔离

- JAR 插件使用独立 `URLClassLoader`，父类加载器是 `SandboxedParentClassLoader`——对引擎
  应用类加载器的**白名单视图**（ADR-003），白名单包前缀（`DEFAULT_PACKAGE_PREFIXES`）：
  - `fun.commons.gateway4j.plugin.api.`（插件 SDK）
  - `fun.commons.gateway4j.common.`（公共模块）
  - `org.springframework.lang. / core. / util. / http. / web.`（Spring 子集）
  - `reactor.core. / reactor.util.`、`org.reactivestreams.`、`org.slf4j.`
  - JDK 前缀：`java. / javax. / jdk. / sun. / com.sun. / org.ietf. / org.w3c. / org.xml.`
  - 白名单外类名/资源名一律拒绝（"not visible to JAR plugins"）；可用
    `PluginLoaderProperties` 追加额外前缀
- 插件间不可直接引用，仅通过 `ServerWebExchange` attributes（`PluginContext` 封装）传递数据
- 插件卸载时关闭 ClassLoader，释放资源；卸载前有引用计数与资源清理检查
- 每个动态插件实例统一包 `TimeoutGuardedPlugin`（两段超时窗口），防止脚本/JAR 挂死请求

### 8.2 Groovy 沙箱（双层编译期校验，ADR-009）

沙箱实现 = `gateway4j-engine` `plugin/loader/GroovySandbox`（编译期裁判，唯一事实源），
admin 侧上传/保存预检复用**同一个类**（无第二套规则）：

1. **import 白名单 + 间接导入拦截**：`SecureASTCustomizer` 限定可 import 的精确 FQCN 白名单
   （`java.util` / `java.time` 常用集合与时间类型等）+ SDK 包星号导入
   （`import fun.commons.gateway4j.plugin.api.*` 为文档化入口）；白名单刻意不含
   `java.lang.Runtime` / `ProcessBuilder` / `java.io.File` 等危险类型（它们本可经隐式
   `java.lang` import 可达，恰好是间接导入闸要拦的对象）。
2. **黑名单方法/属性**：`GroovySandbox.DENIED_METHODS`（`exit` / `halt` / `exec` /
   `start` 等）与 `DENIED_PROPERTIES`（`runtime` / `system` 等属性式触达）在 AST 层拒绝。
3. **守卫定制器**：`SandboxGuardCustomizer` 拦截白名单外类的构造与静态调用（编译期抛
   `AccessControlException` / `CompilationFailedException`），堵「间接 import / 反射字面量」
   绕道。
4. **运行时配套**：脚本跑在 `TimeoutGuardedPlugin` 两段超时窗口内（默认 1000ms），无法
   长时间占用请求线程。

```java
// 引擎与 admin 预检共用同一编译配置
CompilerConfiguration cfg = GroovySandbox.secureCompilerConfiguration();
GroovyClassLoader loader = new GroovyClassLoader(parent, cfg);
loader.parseClass(script, GroovySandbox.SANDBOX_SOURCE_PREFIX + "_validate.groovy");
```

> V1 初稿设想中的 `DENIED_PACKAGES` / `SandboxVisitor` 类不存在——现行实现是
> 「import 白名单 + DENIED_METHODS/DENIED_PROPERTIES + 守卫定制器」的组合，边界描述以
> ADR-009 与 `GroovySandbox` javadoc 为准。

### 8.3 管理后台安全

- **单管理员 YML 账密**：`gateway4j.admin.username` / `gateway4j.admin.password`
  （环境变量 `GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD`，支持明文或 BCrypt）。
  **无数据库用户/角色/权限表**（RBAC 已随 2f31b12 删除）；前端 `usePermission` 仅返回登录态。
- **JWT 认证**：framework4j-accesstoken `@RequiresToken("BEARER")` 保护 Admin API；
  access + refresh 双令牌（`X-Token-Expire-At` 续期提示）。
- **开放 API**：framework4j-signature `@RequiresSignature`（HMAC；签名绑 body 经
  `CachedBodyRequestWrapper` 预读，ADR-010）。
- **写端点限流双钉**：`@RateLimit` 注解 + `application.yml` path-patterns（ADR-005）。
- **审计**：framework4j-audit `@Auditable` 切面落 `audit_log` 表（哈希链防篡改）。
- **启动密钥 fail-fast**：`StartupSecretGuard` 拒绝默认/缺失密钥启动（ADR-011）。
- **幂等**：前端统一自动携带 `Idempotency-Key` Header；管理端 idempotency 校验**当前未启用**
  （framework4j-idempotency 依赖在、无 `framework4j.idempotency.*` 配置与拦截器接线）——待立项。
- **敏感配置加密**：framework4j-sensitive 依赖已引入，`EncryptedFieldTypeHandler` **当前未接线**
  （`gw_plugin.config` / `binding_config` 明文 JSONB 存储）——见 database.md §6。

---

## 9. 性能设计

### 9.1 路由匹配

- 路径匹配：Spring `PathPattern`（`RoutePathMatcher`，与 SCG 注册层同源同语义，预编译
  pattern 缓存；仲裁规则 = 精确优先于通配 → DISPATCH 优先于 BACKEND → 注册顺序兜底）
- 条件匹配：按 priority 排序，首个匹配即返回；REGEX/HOST 预编译缓存（ConcurrentHashMap）
- 缓存：Caffeine 快照缓存路由/插件/谓词/过滤器配置（无 TTL，ADR-021），请求期零查库

### 9.2 插件执行

- 插件链基于 Reactor（Mono/Flux），全链路非阻塞
- 插件内禁止阻塞操作（如 JDBC 查询），需用 R2DBC 或异步封装
- 插件执行结果经 `PluginExecutionStats`（`gateway4j_plugin_execution`）计数；请求延迟经
  `gateway4j_request_latency_seconds` Timer 采集（P99 阈值见 `docs/operations/alerts/` 规则）

### 9.3 配置更新

- 全量装载 + 不可变快照原子替换（Copy-on-Write 语义）：重载构建新快照后原子切换，
  旧请求走旧链、新请求走新链
- 请求期链装配 O(1)（`composeChain` 从装载期位置索引取数），无请求期配置解析

### 9.4 非功能性需求（NFR，设计目标）

> 下表为 V1 初稿的设计目标值，尚未做过系统性压测验证（压测工具与场景见 `docs/operations/performance.md`
> 与 `scripts/bench/`，结果表待实测回填）。

| 指标 | 目标值 | 说明 |
|---|---|---|
| SLA 可用性 | 99.95% | 月度不可用时间 ≤ 22 分钟 |
| RTO | < 5 分钟 | 故障发生后恢复服务的时间 |
| RPO | < 1 分钟 | 故障发生时最大可接受数据丢失窗口（PG 每日全量 + WAL 归档 PITR） |
| 端到端 P99 延迟 | < 50 ms | 客户端请求到响应的 P99 延迟（不含上游耗时） |
| 吞吐量 | 10,000 RPS | 单实例稳态吞吐，集群可水平扩展 |
| 错误率预算 | < 0.1% | 5xx 错误占总请求比例 |

### 9.5 容量规划（V1 初稿估计，未实测校准）

| 维度 | 当前基线 | 6 个月预测 | 扩容策略 |
|---|---|---|---|
| 峰值 QPS | 2,000 | 8,000 | 网关实例从 2 扩至 4，负载均衡器水平扩展 |
| 平均 QPS | 500 | 2,000 | Caffeine 快照请求期零查库，Redis 分担限流状态 |
| 路由数量 | 50 | 200 | PathPattern 预编译线性增长，单实例可支撑千级路由 |
| 插件数量 | 20 | 80 | 插件链为不可变快照，Copy-on-Write 无锁开销 |
| 配置数据量 | 10 MB | 50 MB | PostgreSQL 配置表数据量小，Caffeine 本地快照覆盖热数据 |
| 内存占用 | 512 MB | 1.5 GB | JVM 堆设置 2 GB，预留 30% 余量应对突发流量 |
| 连接数 | 5,000 | 20,000 | Netty 基于 EventLoop，单实例可支撑万级长连接 |

### 9.6 降级与熔断策略

#### 9.6.1 上游熔断

- `CircuitBreakerPlugin`（内置）基于 Resilience4j CircuitBreaker（另有 `SentinelPlugin`
  变体），按生效配置实例化熔断器池
- 熔断后返回 503 + 自定义降级响应（可配置降级内容）
- 半开状态按 Resilience4j 默认语义放行探测请求，成功则恢复

#### 9.6.2 Redis 不可用策略

- 限流插件降级为**本地令牌桶**（进程内 `BoundedResourcePool` 池化，键带生效配置维度）——
  Redis 恢复后回到分布式 Lua 令牌桶
- 配置推送主通道失效不致命：60s 指纹轮询兜底 + 5min 巡检自愈（见 §5.3.3）
- 监控大盘按 `ConfigSyncStatusService` 的 degraded 口径标红实例

#### 9.6.3 PostgreSQL 不可用策略

- 网关启动时已将全量配置加载至 Caffeine 快照，PG 不可用不影响请求转发
- 管理后台写操作返回错误，提示数据库不可用
- 配置热更新推送与轮询暂停（指纹比对失败仅 WARN），等待 PG 恢复后自动继续

#### 9.6.4 配置推送失败策略

- Redis pub/sub 不保证投递：实例离线窗口内的推送不补投，由 60s 指纹轮询兜底补偿
- 一致性巡检（5min）兜底自愈；admin 侧 `ConfigSyncStatusService` 输出
  `instances_out_of_sync / degraded / degraded_reason`，大盘可见
- 推送源（Admin 实例）不可用时，网关实例仍可独立运行，仅配置更新延迟

### 9.7 单点故障（SPOF）标注

| 组件 | SPOF 风险 | 当前状态 | 缓解措施 | 后续计划 |
|---|---|---|---|---|
| Admin 管理后台实例 | 高 | 单实例部署 | 管理后台不可用不影响网关转发（内存快照独立运行） | 引入 Admin 多实例（无状态，无需选举） |
| PostgreSQL | 高 | 单实例（备份 + WAL 归档） | 网关运行时仅读 Caffeine 快照，PG 故障不影响转发 | 引入 PG 高可用集群（Patroni / 流复制自动切换） |
| Redis | 中 | 单实例 / Cluster | 推送丢失由 60s 轮询 + 5min 巡检兜底；限流降级本地令牌桶 | 引入 Redis Cluster + 跨 AZ 副本 |

PostgreSQL 备份：pg_basebackup 每日全量备份 + WAL 归档，RPO < 1min（PITR）；后续接入 Patroni 流复制实现 HA。

### 9.8 灰度与回滚

V1 灰度发布能力有限，主要依赖以下运维手段实现灰度验证和故障回滚：

| 场景 | 回滚方式 | 说明 |
|---|---|---|
| 路由配置变更 | 路由下线 → 验证 → 重新发布 | 修改路由后先下线（status=OFFLINE），验证无误后重新上线（status=PUBLISHED） |
| 插件异常 | 插件禁用 | 通过管理后台将插件状态设为 DISABLED，立即从插件链中移除，无需重启 |
| 配置回滚 | 导入快照回滚（ADR-007） | 导入自动落 `gw_import_snapshot` 快照；回滚 = dry-run 预览 + confirm_snapshot_id 确认（2/min 限流），替换后补发全局插件事件 |

> 详细的回滚操作步骤参见 `docs/product/prd.md` 回滚表与 `docs/operations/runbook.md`。
> 完整的金丝雀发布（按比例分流）和蓝绿发布能力未实现，属远期规划。

---

## 10. framework4j SDK 集成

### 10.1 模块映射

| gateway4j 需求 | framework4j 模块 | 现状 |
|---|---|---|
| 管理后台 JWT 认证 | framework4j-accesstoken | ✅ `@RequiresToken("BEARER")` 保护 Admin API；access + refresh 双令牌 |
| 开放 API 签名 | framework4j-signature | ✅ `@RequiresSignature`（HMAC，签名绑 body，ADR-010） |
| 操作审计日志 | framework4j-audit | ✅ `@Auditable` 切面 → `audit_log` 表（JdbcAuditSink，哈希链） |
| 限流（管理端点） | framework4j-rate-limit | ✅ `@RateLimit` 注解 + yml path-patterns 双钉（ADR-005） |
| 限流插件 | framework4j-rate-limit | ⚠️ `RateLimitPlugin` 自实现：Redis Lua 令牌桶 + 本地降级（不直接调 RateLimitService） |
| 统一响应格式 | framework4j-web + framework4j-api | ⚠️ `ApiResponse` / `ApiCode` 可用，但部分管理端点返回裸对象/数组（信封未全量覆盖，ADR-018 口径） |
| 路由/插件配置缓存 | framework4j-cache | ⚠️ **未使用**：引擎自建 Caffeine 快照（`RouteConfigCache` / `PluginConfigCache` 等，无 TTL，ADR-021）；engine pom 已摘除 framework4j-cache 传递依赖 |
| 插件配置脱敏/加密 | framework4j-sensitive | ⚠️ 依赖已引入、**未接线**（无 `EncryptedFieldTypeHandler` / `@Sensitive` 使用）——待立项 |
| 写操作幂等 | framework4j-idempotency | ⚠️ 依赖已引入、**管理端未启用**（前端自动发 `Idempotency-Key`，后端不校验）——待立项 |
| 分布式 ID | framework4j-id | ✅ 实体主键 `@TableId(type = ASSIGN_ID)`（framework4j-id 雪花语义支撑）；无显式 `SnowflakeDistributor.nextId()` 调用 |
| 多 Redis | framework4j-redis | ✅ `@RedisOn` 多 Redis 装配 |
| 多 DataSource | framework4j-datasource | ✅ `@DataSourceOn` 多数据源装配 |

### 10.2 内置插件与 framework4j 对接

内置插件多数为 gateway4j 自实现（`gateway4j-plugin-builtins` 内无 framework4j 强依赖），
实际对接点：

| 内置插件 | 能力来源 | 对接方式 |
|---|---|---|
| 限流插件 | 自实现 | Redis Lua 滑动令牌桶（`StringRedisTemplate` + `DefaultRedisScript`）+ 本地令牌桶降级 |
| 日志插件 | 自实现 | 结构化访问日志 + 脱敏（含 kafka / elasticsearch 扩展落点） |
| 跟踪插件 | 自实现 | W3C Trace Context 注入 / 透传，MDC traceId 关联日志 |
| 共享插件 | 自实现 | 跨插件 `PluginContext` 数据共享 |
| 审计（管理面） | framework4j-audit | `@Auditable` 切面 → `audit_log`（管理端点，非插件） |
| 其余 24 个内置类型 | 自实现 | 见 `gateway4j-plugin-builtins` 各包与 admin 端 `BuiltinPluginTypeRegistry` schema |

### 10.3 管理后台 framework4j 使用

```java
// Admin Controller 实际形态（节选自 RouteController）
@RequiresToken("BEARER")                                    // JWT 认证
@RateLimit(limit = 30, window = "1m", scope = "ip")          // 写端点限流
@Auditable(action = "UPDATE_ROUTE", targetType = "ROUTE",
           targetIdSpel = "#id")                            // 审计落 audit_log
@PutMapping("/v1/routes/{id}")
public Route updateRoute(@PathVariable Long id,
                         @RequestBody RouteUpdateRequest req) { ... }
```

> 响应形态注：部分端点返回 `ApiResponse` 信封（如 sync-status），其余返回裸对象/数组——
> 契约见 `docs/reference/api-contract.md` §2.2 的端点级说明（ADR-018 信封策略）。

---

## 11. 迭代计划

> **历史初稿**：Phase 1~3 已全部落地（含 S1~S29 增量批次），Phase 4 为远期设想，其中
> WebSocket 推送（Phase 3）从未实现——被 ADR-004 Redis pub/sub 取代；Vue Flow 画布
> 已被自研 TopologyGraph 取代。本节仅作历史留档，不代表当前待办。

### Phase 1 - 核心引擎（MVP）✅ 已落地
路由决策引擎（分发 + 后置）、插件 SDK + 单链插件链、内置插件、管理后台 API、
配置数据库持久化 + Caffeine 快照。

### Phase 2 - 可视化编排 ✅ 已落地
Vue 前端管理界面、路由拓扑画布（自研 TopologyGraph，原方案 Vue Flow 已弃）、插件管理、
Groovy 编辑器 + 双层沙箱预检。

### Phase 3 - 高级特性 ✅ 已落地（推送方案变更）
JAR 插件动态加载、分组插件、监控大盘、内置插件补全（30 个内置类型）；
配置推送落地为 Redis pub/sub（原方案 WebSocket 未实现，ADR-002 归档）。

### Phase 4 - 生产增强（远期设想，未实施）
集群部署增强、Nacos/Consul 服务发现、灰度发布（金丝雀/蓝绿）、Admin 多实例、
PG/Redis 高可用（Patroni / Cluster）。

---

## 12. 架构决策记录（ADR）

详细 ADR 文档存放于 `docs/adr/` 目录（ADR-001 ~ ADR-023），以下为索引摘要：

| ADR | 决策 | 状态 | 文件 |
|---|---|---|---|
| ADR-001 | 以 Spring Cloud Gateway 为基础 | 已采纳 | `docs/adr/ADR-001-spring-cloud-gateway-as-base.md` |
| ADR-002 | WebSocket 配置同步推送（原案） | **已归档**（被 ADR-004 取代，方案未实现） | `docs/adr/ADR-002-websocket-config-sync.md` |
| ADR-003 | JAR 插件独立 ClassLoader（白名单父加载器） | 已采纳 | `docs/adr/ADR-003-jar-plugin-classloader.md` |
| ADR-004 | 配置推送通道 = Redis pub/sub 主通道 + 60s 指纹轮询 + 5min 巡检自愈 | 已采纳 | `docs/adr/ADR-004-redis-pubsub-config-push.md` |
| ADR-005 | 写端点限流双钉（注解 + yml path-patterns） | 已采纳 | `docs/adr/ADR-005-write-endpoint-rate-limit-dual-pin.md` |
| ADR-006 | 导入包严格校验跟随全局 snake_case | 已采纳 | `docs/adr/ADR-006-import-package-strict-validation-snake-case.md` |
| ADR-007 | 回滚安全（dry-run + confirm_snapshot_id + 2/min） | 已采纳 | `docs/adr/ADR-007-rollback-safety-dry-run-confirm.md` |
| ADR-008 | 出站地址守卫三处（数据面 / 写路径 / 回放探测） | 已采纳 | `docs/adr/ADR-008-outbound-address-guard.md` |
| ADR-009 | Groovy 沙箱边界（编译期双层裁判） | 已采纳 | `docs/adr/ADR-009-groovy-sandbox-boundary.md` |
| ADR-010 | open-api 签名绑 body（CachedBodyRequestWrapper 预读缓解） | 已采纳 | `docs/adr/ADR-010-open-api-signature-body-binding.md` |
| ADR-011 | 启动密钥 fail-fast（EnvironmentPostProcessor 级拒启） | 已采纳 | `docs/adr/ADR-011-startup-secret-fail-fast.md` |
| ADR-012 | 部署顺序硬约束（admin 先起，Flyway 只在 admin-boot） | 已采纳 | `docs/adr/ADR-012-deploy-order-admin-first.md` |
| ADR-013 | E2E 证据入库策略与脱敏 | 已采纳 | `docs/adr/ADR-013-e2e-evidence-policy-and-redaction.md` |
| ADR-014 | 插件链作用域隔离（被 ADR-023 改述为段隔离） | 已修订（Amended by ADR-023） | `docs/adr/ADR-014-plugin-chain-scope-isolation.md` |
| ADR-015 | 失败请求进计量与错误出口统一信封 | 已采纳 | `docs/adr/ADR-015-failed-request-metrics-and-error-envelope.md` |
| ADR-016 | CI 安全门禁（gitleaks 全历史 + trivy fs） | 已采纳 | `docs/adr/ADR-016-ci-security-gates.md` |
| ADR-017 | 质量门禁（SpotBugs / PMD / JaCoCo / CPD profile `quality`） | 已采纳 | `docs/adr/ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md` |
| ADR-018 | 错误码卫生（106xx 领域码 / 10100 纯入参 / 不批量转信封） | 已采纳 | `docs/adr/ADR-018-error-code-hygiene-and-envelope-policy.md` |
| ADR-019 | E2E 进 CI 门禁与证据策略更新 | 已采纳 | `docs/adr/ADR-019-e2e-ci-gate-and-evidence-update.md` |
| ADR-020 | 配置水位语义（锚「最近一次成功同步检查」） | 已采纳 | `docs/adr/ADR-020-config-watermark-semantics.md` |
| ADR-021 | 配置缓存无 TTL（显式刷新 + 巡检自愈） | 已采纳 | `docs/adr/ADR-021-config-cache-no-ttl.md` |
| ADR-022 | 单链洋葱插件模型 | 已采纳 | `docs/adr/ADR-022-single-chain-onion-plugin-model.md` |
| ADR-023 | 插件位置模型（行 = 定义 / 位置 = 绑定行） | 已采纳 | `docs/adr/ADR-023-plugin-placement-model.md` |

> 注：ADR-002 与 ADR-014 的文件名与状态说明见各文件头部（历史文件不改名）。

---

## 13. 风险与权衡

| # | 风险/权衡 | 影响 | 缓解措施 |
|---|---|---|---|
| 1 | **Redis pub/sub 非保证投递 vs 消息队列** | 实例离线/重连窗口内推送可能丢失，实例间配置短暂不一致 | 60s 指纹轮询 + 5min 一致性巡检兜底保证最终一致性；大盘 degraded 口径可见；如需保证投递可评估引入 MQ |
| 2 | **Groovy 沙箱逃逸风险** | 恶意脚本可能绕过编译期校验访问系统资源 | 编译期双层校验（import 白名单 + 黑名单方法/属性 + 守卫定制器）+ 运行时两段超时；Groovy 插件仅限管理员配置，审计记录 |
| 3 | **JAR ClassLoader 内存泄漏** | 插件卸载时若存在未关闭的资源引用（线程、静态变量），ClassLoader 无法回收，导致 Metaspace OOM | 插件实现 `onDestroy()` 清理资源；卸载前检测 ClassLoader 引用计数；定期监控 Metaspace 使用率，超阈值告警 |
| 4 | **Admin 实例集群内单点故障** | Admin 实例宕机后无法进行配置变更和推送 | 网关转发不受影响（Caffeine 快照独立运行）；60s 轮询 + 巡检兜底；Admin 无状态可多实例水平扩展 |
| 5 | **路由嵌套深度限制（5 层）的权衡** | 深度限制过严可能无法满足复杂业务场景，过松则增加循环风险和调试难度 | 5 层覆盖绝大多数业务场景；配置保存时 DFS 检测循环；运行时深度计数器硬限制；超限返回错误码 10604 (DEPTH_EXCEEDED) + 明确错误信息 |

V1 超出范围：多区域部署、蓝绿发布、DR 演练。这些属远期规划（见 §11 Phase 4）。
