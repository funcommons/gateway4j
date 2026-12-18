# gateway4j — 可视化网关

面向 Java 团队的可视化 HTTP 网关平台。基于 Spring Cloud Gateway 构建，提供流程图式路由编排、插件化过滤器体系、多层分发路由决策与配置热更新——路由与插件全部在管理台配置，变更无需改代码、无需重启。

## 核心能力

- **多层分发路由**：分发路由按条件把请求分发到后置路由，支持嵌套（最大 5 层）与循环检测；拓扑画布即路由地图，连线即分发决策
- **插件化过滤器**：30 类内置插件（安全 / 限流 / 缓存 / 日志 / 跟踪等）+ JAR 插件（独立 ClassLoader）+ Groovy 脚本插件（沙箱执行）；单链洋葱模型，位置（共享段 / 路由段）决定生效范围与顺序
- **配置热更新**：数据库持久化 + Redis pub/sub 秒级推送，60s 指纹轮询兜底 + 5min 一致性巡检自愈；配置缓存无 TTL，只由装载显式刷新
- **可观测**：Micrometer 指标（Prometheus）、监控大盘（SSE 实时刷新）、错误日志与 trace 链路下钻、配置同步水位
- **发布安全**：发布前检查（上游探测 / SCG 遮蔽预警）、导入包校验与可选 HMAC 签名、快照回滚（dry-run + 确认）、出站地址守卫

## 模块与端口

| 服务 | 模块 | 端口 | 说明 |
|---|---|---|---|
| 网关数据面 | `gateway4j-gateway-boot` | 9300 | Reactive/Netty，SCG 转发 + 插件链执行 |
| 管理后台 | `gateway4j-admin-boot` | 9301 | Servlet/Tomcat，REST API + Flyway 迁移 |
| 管理前端 | `gateway4j-admin-ui` | 9302 | Vue 3 + Vite 开发服务器（代理 9301） |

后端库模块：`gateway4j-common`（实体/常量/异常）、`gateway4j-plugin-api`（插件 SDK）、`gateway4j-engine`（路由决策与配置中心）、`gateway4j-plugin-builtins`（内置插件）、`gateway4j-admin`（管理端 Service/Mapper/Controller）。管理台导航：路由拓扑 / 插件管理 / 监控大盘 + 开发者门户（在线 API 文档 / SKILL）。

外部依赖：PostgreSQL 16+（Flyway 迁移）与 Redis（配置推送 / 限流 / 缓存）。

## 快速开始

5 分钟本地启动（PG/Redis → admin → gateway → 前端）与 Docker Compose 两种路径，见 **[docs/getting-started/quickstart.md](docs/getting-started/quickstart.md)**。

```bash
# 后端全量构建
mvn clean package -DskipTests

# 启动管理后台（9301）与网关（9300）
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar
java -jar gateway4j-gateway-boot/target/gateway4j-gateway-boot.jar

# 前端开发服务器（9302）
cd gateway4j-admin-ui && npm run dev
```

## 文档

完整文档索引与按角色阅读路径见 **[docs/README.md](docs/README.md)**。常用入口：

| 主题 | 文档 |
|---|---|
| 产品需求 | [docs/product/prd.md](docs/product/prd.md) |
| 架构总览 | [docs/architecture/overview.md](docs/architecture/overview.md) |
| API 契约 | [docs/reference/api-contract.md](docs/reference/api-contract.md) |
| 配置参考 | [docs/reference/configuration.md](docs/reference/configuration.md) |
| 插件开发 | [docs/reference/plugin-development.md](docs/reference/plugin-development.md) |
| 运维手册 | [docs/operations/runbook.md](docs/operations/runbook.md) |
| 架构决策（ADR） | [docs/adr/README.md](docs/adr/README.md) |

## 测试与质量

- **质量门禁**：SpotBugs / PMD / JaCoCo（engine ≥ 90%、其余 ≥ 80%）/ CPD（`-Pquality`，见 [ADR-017](docs/adr/ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md)）
- **CI**：6 个 job（frontend / backend / guards / security-secrets / security-vuln / e2e-regression）+ nightly 回归
- **本地测试**：前端 / 后端 / E2E 三段跑法见 [CONTRIBUTING.md](CONTRIBUTING.md) 与 [docs/testing/README.md](docs/testing/README.md)

## 部署与安全

- 部署资产（Dockerfile、docker-compose、.env.example）见 [deploy/](deploy/README.md)，生产部署与升级顺序（admin 先起）见 [docs/operations/runbook.md](docs/operations/runbook.md)
- 安全漏洞请勿公开提交 Issue，按 [SECURITY.md](SECURITY.md) 私密报告；密钥轮换见 [docs/operations/secret-rotation.md](docs/operations/secret-rotation.md)

## 许可证

[MIT](LICENSE)
