# 可视化网关 - 项目结构规划 V1.0.0

## 1. 基础信息

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| 关联文档 | TECHNICAL_DESIGN.md（技术方案） |

---

## 2. Maven 模块结构

> 2026-12-03（S22-A2）按当前事实重写：7 个 Maven 模块 + 前端与部署 / 门禁资产。老结构图里的
> `gateway4j-server` / `gateway4j-ui` / `sql/` 已不存在——启动模块是两个 boot，前端是
> `gateway4j-admin-ui`，库脚本由 **Flyway 迁移**承载（只在 admin-boot，见 ADR-012）。

```
gateway4j/                                    # 根 POM（packaging=pom，7 个 Maven 模块）
├── pom.xml                                   # 父工程：Boot 3.5.16 parent、依赖管理、仓库、quality profile（S20-B3）
├── gateway4j-common/                         # 公共模块（packaging=jar）
│   └── fun.commons.gateway4j.common/
│       ├── model/                            # 数据库实体
│       ├── constant/                         # 常量/字典（含 ErrorCode 错误码表）
│       ├── exception/ security/ mapper/ util/
├── gateway4j-plugin-api/                     # 插件 SDK 接口（packaging=jar）
│   └── fun.commons.gateway4j.plugin.api/
│       ├── GatewayPlugin.java                # 插件接口
│       ├── PluginChain / PluginConfig / PluginContext / PluginResult
│       ├── DefaultPluginContext.java         # 插件上下文（exchange attributes 封装）
│       └── AbstractGatewayPlugin.java        # 插件基类
├── gateway4j-engine/                         # 网关引擎核心（Reactive，packaging=jar）
│   └── fun.commons.gateway4j.engine/
│       ├── config/                           # 配置中心：ConfigService（装载/指纹轮询）、推送订阅、
│       │                                     #   水位 gauge、StartupSecretGuard（启动密钥 fail-fast）
│       ├── route/                            # locator / matcher / predicate / dispatcher（分发决策）/
│       │                                     #   simulate（模拟器）/ validator / filter
│       ├── plugin/                           # chain（插件链）/ loader（JAR + Groovy 沙箱）/ group /
│       │                                     #   runtime / metrics
│       ├── filter/ web/ metrics/             # 数据面过滤器、in-flight 跟踪、可观测 gauge
├── gateway4j-plugin-builtins/                # 内置插件集合（packaging=jar，28 族）
│   └── fun.commons.gateway4j.plugin.builtins.
│       ├── security/ cache/ ratelimit/ jwt/ keyauth/ basicauth/ oauth2/ sign/ waf/ sentinel/
│       ├── logging/（elasticsearch/kafka）、metrics/ tracing/ mock/ request/ redirect/ rewrite/
│       ├── parammapping/ modifyresponse/ retry/ circuitbreaker/ cryptor/ dingtalk/ sharing/
│       ├── contextpath/ watermark/ websocket/ common/
├── gateway4j-admin/                          # 管理后台 REST API（packaging=jar）
│   └── fun.commons.gateway4j.admin/
│       ├── controller/                       # REST Controller（Route/Plugin/Rbac/User/Monitor/…）
│       ├── service/                          # 业务逻辑（路由/插件/导入快照/版本/画布/环境 diff）
│       ├── mapper/ model/ config/ validation/ web/
├── gateway4j-gateway-boot/                   # 网关启动模块（Reactive/Netty，端口 9300）
│   └── fun.commons.gateway4j.gateway/        # Gateway4jGatewayApplication + config/ web/
├── gateway4j-admin-boot/                     # 管理后台启动模块（Servlet/Tomcat，端口 9301）
│   ├── fun.commons.gateway4j.adminboot/      # Gateway4jAdminBootApplication + config/
│   └── src/main/resources/db/migration/      # Flyway 19 个迁移（只在 admin-boot，ADR-012）
├── gateway4j-admin-ui/                       # Vue 3 前端（端口 9302，proxy → 9301）
│   ├── src/                                  # 含 components-v2/（同仓 /v2 界面）、locales/（zh/en）
│   ├── e2e-gateway/                          # 网关数据面 E2E 套件（15 例）
│   └── e2e-regression/                       # 全量回归 E2E 套件（122 = 114 + 8 opt-in visual）
├── config/                                   # 质量门禁豁免基线（S20-B3 新增）
│   ├── spotbugs-exclude.xml                  # SpotBugs 豁免清单（基线冻结）
│   └── pmd-ruleset.xml                       # PMD ruleset（关闭 rule 逐条理由见文件头注）
├── deploy/                                   # 部署资产（S19）
│   ├── Dockerfile.gateway / Dockerfile.admin # 分层 / 非 root / healthcheck（tmpfs 日志目录，ADR-020）
│   ├── docker-compose.yml                    # gateway depends_on admin service_healthy
│   ├── .env.example / prometheus.yml / bench-upstream.py
├── scripts/                                  # deploy-smoke.sh、soak.sh、bench/（wrk 三场景）、
│                                             #   check-permissions / check-api-contract / check-write-guardrails.mjs（CI guards）
├── docs/                                     # 文档（本表 + adr/ 决策记录、alerts/ 告警规则、ui-v2/ 实施契约）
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
| mybatis-plus-boot-starter | 3.5.15 | admin |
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
| Vue Flow（@vue-flow/*） | 1.x | 路由编排画布 |
| CodeMirror | 6.x | YAML / JSON / Groovy 编辑器（FcYamlEditor / FcCodeEditor） |
| Pinia | 2.x | 状态管理 |
| Vue Router | 4.x | 路由 |
| Axios | 1.20.x | HTTP 请求 |
| Playwright | 1.61.1 | E2E（e2e-gateway / e2e-regression 双套件） |

> 老表的 Monaco Editor / AntV X6 / ECharts 已不在依赖中（编辑器 = CodeMirror，画布 = Vue Flow）。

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
- **生产环境**：`deploy/` 两张 Dockerfile（分层 / 非 root / healthcheck）+ `docker-compose.yml`
  （admin healthy 后 gateway 才起）；冒烟 `scripts/deploy-smoke.sh`（含 `--mode=order-check` 部署顺序反例断言）
- **CI**：`.github/workflows/ci.yml` 六 job（frontend / backend 质量门禁 / guards / gitleaks / trivy / e2e-regression）
