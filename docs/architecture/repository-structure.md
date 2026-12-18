# 可视化网关 - 仓库结构（Repository Structure）

## 1. 基础信息

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| 文档状态 | 现行（2026-12-18 按仓库实际结构校准） |
| 关联文档 | `docs/architecture/overview.md`（架构总览）、`docs/architecture/technical-design.md`（技术方案） |

> 历史名 `docs/PROJECT_STRUCTURE.md`，2026-12-18 随文档治理迁至本路径。

---

## 2. Maven 模块与目录结构

> 2026-12-03（S22-A2）重写；2026-12-18 校准：Flyway 迁移压扁为 2 个、前端画布为自研
> TopologyGraph（无 Vue Flow）、管理面控制器清单按 2f31b12 之后的现状更新。
> 老结构里的 `gateway4j-server` / `gateway4j-ui` / `sql/` 已不存在——启动模块是两个 boot，
> 前端是 `gateway4j-admin-ui`，库脚本由 **Flyway 迁移**承载（只在 admin-boot，见 ADR-012）。

```
gateway4j/                                    # 根 POM（packaging=pom，7 个 Maven 模块）
├── pom.xml                                   # 父工程：Boot 3.5.16 parent、依赖管理、仓库、quality profile（S20-B3）
├── gateway4j-common/                         # 公共模块（packaging=jar）
│   └── fun.commons.gateway4j.common/
│       ├── model/                            # 数据库实体
│       ├── enums/                            # 枚举（ConditionType、RouteType 等）
│       ├── constant/                         # 常量/字典（含 ErrorCode 错误码表）
│       ├── exception/ security/ mapper/ logging/ util/
├── gateway4j-plugin-api/                     # 插件 SDK 接口（packaging=jar）
│   └── fun.commons.gateway4j.plugin.api/
│       ├── GatewayPlugin.java                # 插件接口（单链洋葱钩子 + S24 ctx.config()）
│       ├── PluginChain / PluginConfig / PluginContext / PluginResult
│       ├── ResponseDecoration.java           # 响应体改写晚绑定桥 SPI（插件侧入口）
│       ├── DefaultPluginContext.java         # 插件上下文（exchange attributes 封装）
│       └── AbstractGatewayPlugin.java        # 插件基类
├── gateway4j-engine/                         # 网关引擎核心（Reactive，packaging=jar）
│   └── fun.commons.gateway4j.engine/
│       ├── config/                           # 配置中心：ConfigService（装载/指纹/一致性巡检）、
│       │   ├── cache/                        #   Caffeine 快照（RouteConfigCache 等，无 TTL，ADR-021）
│       │   ├── sync/                         #   ConfigPushHandler（Redis pub/sub 订阅处理）、ConfigSyncService
│       │   └── event/                        #   ConfigChangeEvent / ConfigLoadedEvent
│       ├── route/                            # locator（SCG RouteLocator）/ matcher（RoutePathMatcher，
│       │                                     #   RouteConditionMatcher）/ predicate / dispatcher（分发决策）/
│       │                                     #   simulate（模拟器）/ validator / filter（SCG 谓词与 filter 绑定）
│       ├── plugin/                           # chain（插件链装配）/ loader（JarPluginLoader + GroovyPluginLoader
│       │                                     #   + GroovySandbox + SandboxedParentClassLoader + TimeoutGuardedPlugin）/
│       │                                     #   group / runtime（PluginInstanceRegistry）/ metrics
│       ├── filter/                           # 数据面 GlobalFilter：DispatchRoutingFilter / PluginExecutionFilter /
│       │                                     #   OutboundGuardFilter / UpstreamErrorMappingFilter /
│       │                                     #   PluginResponseDecorationBridgeFilter / LateBindingResponseDecorator
│       ├── metrics/ web/                     # in-flight 跟踪（InFlightRequestTracker）、错误响应
├── gateway4j-plugin-builtins/                # 内置插件集合（packaging=jar，28 个包 / 注册 30 个内置类型，
│   └── fun.commons.gateway4j.plugin.builtins.│   以 BuiltinPluginTypeRegistry 为准）
│       ├── security/ cache/ ratelimit/ jwt/ keyauth/ basicauth/ oauth2/ sign/ waf/ sentinel/
│       ├── logging/（elasticsearch/kafka）、metrics/ tracing/ mock/ request/ redirect/ rewrite/
│       ├── parammapping/ modifyresponse/ retry/ circuitbreaker/ cryptor/ dingtalk/ sharing/
│       ├── contextpath/ watermark/ websocket/ common/
├── gateway4j-admin/                          # 管理后台 REST API（packaging=jar）
│   └── fun.commons.gateway4j.admin/
│       ├── controller/                       # REST Controller（Auth / Config / Monitor / MonitorStream /
│       │                                     #   OpenApi / Plugin / PluginRuntimeStatus / Route / RouteBulk /
│       │                                     #   RouteDiagnosis / RouteTransfer / UiLayout / V2Debug / V2Route）
│       ├── service/                          # 业务逻辑（RouteService / PluginService / SharedChainService /
│       │                                     #   RouteBindingService / RouteBatchService / ImportSnapshotService /
│       │                                     #   ConfigSyncStatusService / BuiltinPluginTypeRegistry 等——
│       │                                     #   用户/角色/版本/画布/环境 diff 相关服务已随 2f31b12 删除）
│       ├── mapper/ model/ config/ validation/ web/
├── gateway4j-gateway-boot/                   # 网关启动模块（Reactive/Netty，端口 9300）
│   └── fun.commons.gateway4j.gateway/        # Gateway4jGatewayApplication + config/（ServerAutoConfiguration、
│                                             #   ConfigPushSubscriber、ConfigPollingScheduler、可观测指标等）+ web/
├── gateway4j-admin-boot/                     # 管理后台启动模块（Servlet/Tomcat，端口 9301）
│   ├── fun.commons.gateway4j.adminboot/      # Gateway4jAdminBootApplication + config/
│   └── src/main/resources/db/migration/      # Flyway 2 个迁移：V1.0.0__init_schema.sql（13 张表 + 内置
│                                             #   插件种子）+ V1.1.0__seed_demo_data.sql（四层演示数据）。
│                                             #   V1.2.0~V1.10.0 已在 2f31b12 压扁删除，见 ADR-012
├── gateway4j-admin-ui/                       # Vue 3 前端（端口 9302，proxy → 9301）
│   ├── src/
│   │   ├── views-v2/                         # 唯一界面树（路由拓扑 / 插件 / 监控 + 开发者两页）
│   │   ├── components-v2/topology/           # 自研拓扑画布 TopologyGraph（拖拽 / 连线 / 自动排版）
│   │   ├── components/sdk/                   # fc-web-sdk 冻结拷贝（组件、主题、i18n；README.md 被测试锁定）
│   │   ├── docs/                             # 应用内文档（developer/SKILL.md + plugins/*.md，受保护，
│   │   │                                     #   运行时 import.meta.glob / 硬导入加载，勿移动改名）
│   │   ├── layouts/ locales/ api/ router/ store/ utils/
│   ├── e2e-gateway/                          # 网关数据面 E2E 套件（2 个 spec / 19 例）
│   └── e2e-regression/                       # 全量回归 E2E 套件（9 个 spec / 109 例 = 101 + 8 visual）
├── config/                                   # 质量门禁豁免基线（S20-B3 新增）
│   ├── spotbugs-exclude.xml                  # SpotBugs 豁免清单（基线冻结）
│   └── pmd-ruleset.xml                       # PMD ruleset（关闭 rule 逐条理由见文件头注）
├── deploy/                                   # 部署资产（S19）
│   ├── Dockerfile.gateway / Dockerfile.admin # 分层 / 非 root / healthcheck / 优雅停机（S19-B5）
│   ├── docker-compose.yml                    # gateway depends_on admin service_healthy；宿主端口 19300/19301
│   ├── .env.example / prometheus.yml / prometheus.local.yml / bench-upstream.py
├── scripts/                                  # deploy-smoke.sh、soak.sh、bench/（wrk 三场景）、
│                                             #   check-permissions / check-api-contract / check-write-guardrails.mjs（CI guards）
├── tools/                                    # blind-watermark-extractor.html（盲水印离线显影工具，被插件指南引用）
├── docs/                                     # 文档：adr/（23 篇 ADR）、architecture/（本组）、product/（PRD）、
│                                             #   reference/（API 契约）、operations/、alerts/（告警规则）、archive/ui-v2/（历史契约，已归档）
├── test-report/                              # 测试证据目录（报告 + 截图；目录名被脚本 / .gitleaks.toml 锁定）
├── .github/workflows/                        # ci.yml（六 job 门禁，含 e2e-regression，ADR-019）
│                                             #   + nightly-regression.yml
└── sql/                                      # 不存在：库脚本由 Flyway 迁移承载（admin-boot resources）
```

---

## 3. 模块依赖关系

```
gateway4j-gateway-boot（数据面启动）        gateway4j-admin-boot（管理面启动）
  ├── gateway4j-engine                       ├── gateway4j-admin
  ├── gateway4j-plugin-builtins              │   ├── gateway4j-engine
  │   └── gateway4j-plugin-api               │   └── gateway4j-common
  │       └── gateway4j-common               └── gateway4j-common
  └── gateway4j-common

gateway4j-engine
  ├── gateway4j-plugin-api
  └── gateway4j-common

gateway4j-admin-ui（同仓 npm 项目，经 HTTP API 与 9301 交互）
```

---

## 4. 根 POM 依赖管理

| 依赖 | 版本 | 管理模块 |
|---|---|---|
| spring-boot-dependencies（parent） | 3.5.16 | BOM |
| spring-cloud-gateway | 4.3.2 | engine（S18-B8 起，含 CVE-2025-41253 修复） |
| mybatis-plus-spring-boot3-starter | 3.5.15 | admin |
| druid-spring-boot-3-starter | 1.2.28 | admin |
| caffeine | 3.1.8 | engine |
| groovy | 4.0.15 | engine |
| java-jwt (auth0) | 4.5.0 | admin |
| framework4j | v1.10.1 | 全局（JitPack） |
| micrometer-core | (BOM 管理) | engine |
| commons-io / commons-text | 2.18.0 / 1.13.1 | common |
| 质量门禁插件 | jacoco 0.8.12 / spotbugs 4.9.8.5 / pmd 3.28.0 | 根 pom profile `quality` |

> fastjson2 已不在依赖管理中（老结构表的该行失效）。

---

## 5. 前端技术栈

| 技术 | 版本 | 说明 |
|---|---|---|
| Vue | 3.5.x | 前端框架 |
| TypeScript | 5.6.x | 类型安全 |
| Vite | 5.x | 构建工具 |
| Element Plus | 2.14.x | UI 组件库 |
| 自研拓扑画布 | — | 路由拓扑画布 = `src/components-v2/topology/TopologyGraph.vue`（无 Vue Flow / AntV X6 依赖） |
| CodeMirror | 6.x | YAML / JSON / Groovy 编辑器（FcYamlEditor / FcCodeEditor） |
| Pinia | 2.x | 状态管理 |
| Vue Router | 4.x | 路由 |
| Axios | 1.20.x | HTTP 请求 |
| Playwright | 1.61.1 | E2E（e2e-gateway / e2e-regression 双套件） |

> 老表的 Monaco Editor / AntV X6 / ECharts 已不在依赖中（编辑器 = CodeMirror）；
> 画布曾是 Vue Flow 方案，S28/S29 起换为自研 TopologyGraph（无 @vue-flow 依赖）。

---

## 6. 构建与部署

### 6.1 后端构建

```bash
# 全量构建
mvn clean package -DskipTests

# 单模块构建（含依赖模块）
mvn clean package -pl gateway4j-gateway-boot -am -DskipTests
mvn clean package -pl gateway4j-admin-boot -am -DskipTests

# 质量门禁（S20-B3，profile 默认不激活）
mvn -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check

# 运行（部署顺序硬约束：admin 先起，ADR-012）
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar      # 9301
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar  # 9300
```

### 6.2 前端构建

```bash
cd gateway4j-admin-ui
npm install
npm run dev      # 开发（9302，proxy → 9301）
npm run build    # 生产构建
```

### 6.3 部署方式

- **开发环境**：admin/gateway 双 boot 直启 + 前端 Vite Dev Server
- **生产环境**：`deploy/` 两张 Dockerfile（分层 / 非 root / healthcheck / 优雅停机 30s）+
  `docker-compose.yml`（admin healthy 后 gateway 才起；宿主端口默认 19301 = admin、
  19300 = gateway、19432 = PostgreSQL，避开本机开发实例）；冒烟 `scripts/deploy-smoke.sh`
  （含 `--mode=order-check` 部署顺序反例断言）
- **CI**：`.github/workflows/ci.yml` 六 job（frontend / backend 质量门禁 / guards / gitleaks /
  trivy / e2e-regression）
