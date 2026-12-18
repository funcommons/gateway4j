# CLAUDE.md

## 项目概述

可视化网关（gateway4j）— 基于 Spring Cloud Gateway 的 HTTP 网关平台，提供流程图式路由编排、插件化过滤器体系、多层分发路由决策。

## 技术栈

- **后端**：Java 17、Spring Boot 3.5.16、Spring Cloud Gateway 4.3.2、framework4j v1.10.1、MyBatis-Plus、PostgreSQL 16+、Groovy 4.0
- **基础框架**：framework4j v1.10.1（鉴权/签名/限流/缓存/审计/脱敏/幂等/ID/多Redis/多DataSource/ApiResponse）
- **前端**：Vue 3、TypeScript、Element Plus、Pinia、fc-web-sdk 组件壳、CodeMirror 6、自研拓扑画布（无 Vue Flow；极简 3 主页导航：路由拓扑 / 插件管理 / 监控大盘，另有开发者门户两页：在线 API 文档 / SKILL）
- **监控**：Micrometer + Prometheus
- **构建**：Maven（后端）、Vite（前端）

## 项目结构

```
gateway4j/                    根 POM
├── gateway4j-gateway-boot/   网关启动模块（Reactive/Netty，端口 9300）
├── gateway4j-admin-boot/     管理后台启动模块（Servlet/Tomcat，端口 9301）
├── gateway4j-engine/         网关引擎核心（路由决策、插件链、配置中心）
├── gateway4j-plugin-api/     插件 SDK 接口
├── gateway4j-plugin-builtins/ 内置插件（安全/缓存/限流/共享/日志/跟踪）
├── gateway4j-admin/          管理后台 REST API（Service/Mapper/Controller）
├── gateway4j-common/         公共模块（实体/常量/异常/工具）
├── gateway4j-admin-ui/       Vue 3 前端（端口 9302，proxy → 9301）
├── docs/                     文档
│   └── adr/                 架构决策记录
├── config/                   质量门禁豁免/规则集（spotbugs-exclude.xml、pmd-ruleset.xml）
├── deploy/                   Dockerfile ×2 + docker-compose.yml（.env.example）
└── scripts/                  deploy-smoke / soak / bench
```

数据库迁移由 Flyway 承载：gateway4j-admin-boot/src/main/resources/db/migration/（无独立 sql/ 目录）。

## 构建命令

```bash
# 后端全量构建
mvn clean package -DskipTests

# 后端单模块构建（含依赖模块）
mvn clean package -pl gateway4j-gateway-boot -am -DskipTests
mvn clean package -pl gateway4j-admin-boot -am -DskipTests

# 网关服务运行（Reactive/Netty，端口 9300）
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar

# 管理后台运行（Servlet/Tomcat，端口 9301）
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar

# 前端开发（端口 9302，proxy → admin-boot 9301）
cd gateway4j-admin-ui && npm run dev

# 前端构建
cd gateway4j-admin-ui && npm run build
```

## 代码规范

- 包名：`fun.commons.gateway4j.<module>.<layer>`
- 实体类字段使用数据库列名 snake_case 映射
- 状态字段使用 VARCHAR(20) 字典值，不用数字
- 插件必须实现 `GatewayPlugin` 接口（gateway4j-plugin-api 模块）
- 插件间通过 `PluginContext`（ServerWebExchange attributes 封装）传递数据，禁止直接引用
- JAR 插件使用独立 ClassLoader，Groovy 插件运行于沙箱
- 写操作幂等设计上要求 Idempotency-Key Header（framework4j-idempotency 语义）：前端已自动携带，后端幂等校验当前未接线、待启用
- 管理后台接口使用 `@RequiresToken` 保护（framework4j-accesstoken），管理员账号密码通过 `application.yml` 中 `gateway4j.admin.username` / `gateway4j.admin.password`（环境变量 `GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD`，支持明文或 BCrypt）配置，无数据库用户/角色管理表
- 统一响应格式使用 `ApiResponse`（framework4j-web + framework4j-api）
- 错误码使用 `ApiCode`（framework4j-api）
- 引擎配置缓存为自研 Caffeine 快照（`RouteConfigCache` / `PluginConfigCache`），无 TTL，仅装载显式刷新（ADR-021）
- 敏感字段加密由 framework4j-sensitive 提供（预留，当前未接线）
- 审计日志使用 `@Auditable`（framework4j-audit）
- 分布式 ID 使用 MyBatis-Plus 雪花 ID（`@TableId(type = ASSIGN_ID)`）
- 异常统一通过 `BusinessException` + 错误码处理

## 核心概念

- **分发路由**：不指向后端服务，根据条件分发到不同后置路由，支持嵌套（最大 5 层）
- **后置路由**：指向实际后端服务，必须跟在分发路由后面
- **插件链**：单链洋葱 + 位置模型（S24）——插件行 = 定义、`gw_route_plugin_binding` 一行 = 位置（route_id NULL = 共享段 / 非空 = 路由段），有效链 = 共享段（去掉被本路由路由段覆盖的）→ 路由段 → 转发终点；排前者先处理请求、后处理响应，短路不跑转发但外层后置段照常执行（ADR-022 / ADR-023）；生效配置 = 定义配置 ‖ 位置覆盖配置（浅合并，内置插件经 `ctx.config()` 取）
- **配置热更新**：数据库持久化 + Redis pub/sub `gateway4j:config:changed` 推送（绑定变更即时推送）+ 60s 指纹轮询兜底 + 5min 一致性巡检自愈；配置指纹覆盖引擎装载的六类配置表；配置缓存（Caffeine）**无 TTL**，只由装载显式刷新（ADR-021）

## 文档索引

| 文档 | 路径 |
|---|---|
| 项目 README（门面） | README.md |
| 贡献指南 | CONTRIBUTING.md |
| 安全政策 | SECURITY.md |
| 变更记录 | CHANGELOG.md |
| 文档总索引（权威表 + 角色路径 + 裁剪说明） | docs/README.md |
| PRD | docs/product/prd.md |
| 架构总览 | docs/architecture/overview.md |
| 技术方案 | docs/architecture/technical-design.md |
| 数据库设计 | docs/architecture/database.md |
| 项目结构 | docs/architecture/repository-structure.md |
| API 契约 | docs/reference/api-contract.md |
| 配置参考 | docs/reference/configuration.md |
| 插件开发指南 | docs/reference/plugin-development.md |
| 快速上手 | docs/getting-started/quickstart.md |
| 测试指南 | docs/testing/README.md |
| 管理台 v2 事实源 | docs/ui/README.md |
| 术语表 | docs/glossary.md |
| 运维手册 | docs/operations/runbook.md |
| CI 说明 | docs/operations/ci.md |
| 密钥轮换 | docs/operations/secret-rotation.md |
| 性能基线 | docs/operations/performance.md |
| 视觉回归 | docs/operations/visual-regression.md |
| 告警规则 | docs/operations/alerts/ |
| UI v2 历史归档 | docs/archive/ui-v2/ |
| ADR 索引与模板 | docs/adr/README.md / docs/adr/TEMPLATE.md |
| ADR-001 SCG 选型 | docs/adr/ADR-001-spring-cloud-gateway-as-base.md |
| ADR-002 配置同步推送（Redis pub/sub 主通道 + 60s 轮询兜底；WebSocket 方案归档未实现） | docs/adr/ADR-002-websocket-config-sync.md |
| ADR-003 JAR ClassLoader | docs/adr/ADR-003-jar-plugin-classloader.md |
| ADR-004 配置推送通道（Redis pub/sub 主通道 + 60s 指纹轮询 + 5min 巡检自愈） | docs/adr/ADR-004-redis-pubsub-config-push.md |
| ADR-005 写端点限流双钉（注解 + yml path-patterns） | docs/adr/ADR-005-write-endpoint-rate-limit-dual-pin.md |
| ADR-006 导入包严格校验跟随全局 snake_case | docs/adr/ADR-006-import-package-strict-validation-snake-case.md |
| ADR-007 回滚安全（dry-run + confirm_snapshot_id + 2/min） | docs/adr/ADR-007-rollback-safety-dry-run-confirm.md |
| ADR-008 出站地址守卫三处（数据面 / 写路径 / 回放探测） | docs/adr/ADR-008-outbound-address-guard.md |
| ADR-009 Groovy 沙箱边界（编译期双层裁判） | docs/adr/ADR-009-groovy-sandbox-boundary.md |
| ADR-010 open-api 签名绑 body（CachedBodyRequestWrapper 预读缓解） | docs/adr/ADR-010-open-api-signature-body-binding.md |
| ADR-011 启动密钥 fail-fast（EnvironmentPostProcessor 级拒启） | docs/adr/ADR-011-startup-secret-fail-fast.md |
| ADR-012 部署顺序硬约束（admin 先起，Flyway 只在 admin-boot） | docs/adr/ADR-012-deploy-order-admin-first.md |
| ADR-013 E2E 证据入库策略与脱敏 | docs/adr/ADR-013-e2e-evidence-policy-and-redaction.md |
| ADR-014 插件链段隔离（原「作用域隔离」，已被 ADR-023 改述为共享段/路由段） | docs/adr/ADR-014-plugin-chain-scope-isolation.md |
| ADR-015 失败请求进计量与错误出口统一信封 | docs/adr/ADR-015-failed-request-metrics-and-error-envelope.md |
| ADR-016 CI 安全门禁（gitleaks 全历史 + trivy fs） | docs/adr/ADR-016-ci-security-gates.md |
| ADR-017 质量门禁（SpotBugs / PMD / JaCoCo / CPD profile `quality`，豁免纪律与基线冻结） | docs/adr/ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md |
| ADR-018 错误码卫生（106xx 领域码 / 10100 纯入参 / 不批量转信封） | docs/adr/ADR-018-error-code-hygiene-and-envelope-policy.md |
| ADR-019 E2E 进 CI 门禁与证据策略更新（两套件串行先短后长；「连续 5 次全绿」job 级度量） | docs/adr/ADR-019-e2e-ci-gate-and-evidence-update.md |
| ADR-020 配置水位语义（锚「最近一次成功同步检查」而非「最近装载」，空闲不再单调增长误报） | docs/adr/ADR-020-config-watermark-semantics.md |
| ADR-021 配置缓存无 TTL（空闲 5 分钟插件链静默消失的根因；显式刷新 + 巡检自愈） | docs/adr/ADR-021-config-cache-no-ttl.md |
| ADR-022 单链洋葱插件模型（单链排序 / 短路与错误语义 / 晚绑定桥 / 去相位与合并迁移） | docs/adr/ADR-022-single-chain-onion-plugin-model.md |
| ADR-023 插件位置模型（行 = 定义 / 位置 = 绑定行 / 共享段·路由段与覆盖规则 / 每位置配置 SPI / 资源按配置串；ADR-014 改述为段隔离、ADR-022 全局行表述取代、ADR-007 回滚补段规则） | docs/adr/ADR-023-plugin-placement-model.md |
| Flyway 初始迁移 | gateway4j-admin-boot/src/main/resources/db/migration/V1.0.0__init_schema.sql |
