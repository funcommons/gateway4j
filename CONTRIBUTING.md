# 贡献指南（CONTRIBUTING）

感谢参与 gateway4j。本文覆盖开发环境、构建、测试与提交规范；工程硬约束（代码规范 / 核心概念 / ADR 索引）见 [CLAUDE.md](CLAUDE.md)，本地启动见 [docs/getting-started/quickstart.md](docs/getting-started/quickstart.md)。

## 开发环境

| 依赖 | 版本 | 用途 |
|---|---|---|
| JDK | 17 | 后端编译与运行（Spring Boot 3.5.16 / SCG 4.3.2） |
| Maven | 3.9+ | 后端构建（多模块） |
| Node.js | 20+ | 前端构建（Vite）与 E2E（Playwright，仓内锁定 `@playwright/test 1.61.1`，勿降级） |
| Docker | — | 本地 PostgreSQL 16+ / Redis；Playwright/测试用 PG17 + Redis7 容器 |

端口约定：网关数据面 9300、管理后台 9301、前端开发服务器 9302（dev proxy → 9301）。

## 构建命令

```bash
# 后端全量构建
mvn clean package -DskipTests

# 单模块构建（含依赖模块）
mvn clean package -pl gateway4j-gateway-boot -am -DskipTests
mvn clean package -pl gateway4j-admin-boot -am -DskipTests

# 前端构建 / 开发
cd gateway4j-admin-ui && npm run build
cd gateway4j-admin-ui && npm run dev

# 前端静态检查
cd gateway4j-admin-ui && npm run lint && npm run type-check
```

本地构建后端必须 `clean`：旧构建产物（如压扁迁移前的旧迁移文件）残留在 jar 里会让空库首启失败。

## 如何跑测试（三段）

### 1. 前端

```bash
cd gateway4j-admin-ui && npm run test        # Vitest 全量
npx vitest run --project sdk                 # 仅 SDK 测试
```

### 2. 后端 + 质量门禁

```bash
mvn -q -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check
```

> 注意：`mvn verify -Pquality` **不会**执行四项门禁的 check 目标，必须显式追加上述目标。门禁阈值：JaCoCo 行覆盖 engine ≥ 90%、其余模块 ≥ 80%；SpotBugs（threshold Medium / effort Max）、PMD（errorprone + bestpractices）、CPD（minimumTokens 100）零违规。豁免基线冻结在 `config/spotbugs-exclude.xml` 与 `config/pmd-ruleset.xml`（豁免纪律见 [ADR-017](docs/adr/ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md)）。

### 3. E2E（需本地栈已起：PG/Redis/admin(9301)/gateway(9300)，前端由 Playwright webServer 自起）

```bash
cd gateway4j-admin-ui
npx playwright test --config=playwright.gateway.config.ts     # 数据面套件（纯 HTTP）
npx playwright test --config=playwright.regression.config.ts  # 全量回归套件
GW_VISUAL=1 npx playwright test --config=playwright.regression.config.ts visual.spec.ts  # 视觉回归（opt-in）
```

E2E 证据策略（脱敏、入库范围）见 [ADR-013](docs/adr/ADR-013-e2e-evidence-policy-and-redaction.md)；在开发栈上跑后端测试请使用独立 git worktree（主仓库 `target/` 里可能是正在运行的 jar）。

## CI

`.github/workflows/ci.yml` 六个 job（详见 [docs/operations/ci.md](docs/operations/ci.md)）：

| Job | 内容 |
|---|---|
| `frontend` | Vitest 全量 + lint + type-check |
| `backend` | 全仓 `mvn -Pquality` 四项质量门禁 |
| `guards` | 三个护栏脚本：`check-permissions.mjs` / `check-api-contract.mjs` / `check-write-guardrails.mjs` |
| `security-secrets` | gitleaks 全历史扫描 |
| `security-vuln` | trivy fs 依赖漏洞扫描 |
| `e2e-regression` | E2E 双套件（数据面先跑快速失败 → 全量回归），services 起 PG/Redis |

## 提交与 PR 规范

- 分支从 `main` 拉出，PR 目标 `main`
- 提交信息用 Conventional Commits，scope 用模块名：`feat(admin-ui): ...`、`fix(engine): ...`、`docs: ...`
- PR 描述按模板（`.github/PULL_REQUEST_TEMPLATE.md`）：改动说明 / 测试证据 / 门禁清单 / 文档影响
- UI 改动请附截图；行为变更附复现与验证方式
- 不要把本地证据目录（`test-report/`、截图、日志）随 PR 提交；E2E 证据按 ADR-013 的策略处理

## 文档要求

- **新架构/模型决策必须走 ADR**：复制 [docs/adr/TEMPLATE.md](docs/adr/TEMPLATE.md)，编号递增不改旧档；被替代/改述的旧 ADR 只追加状态不删除
- **写操作幂等**：写操作设计上要求支持幂等（Idempotency-Key Header，framework4j-idempotency 语义）。当前实现：前端自动携带，后端幂等校验未接线（待启用）——涉及写端点的新增/修改请在 PR 中说明幂等影响
- **错误码卫生**：领域错误用 106xx 段新码（`ErrorCode`），纯入参校验归 `ApiCode.PARAM_ERROR`(10100)；新端点必须走统一信封 `ApiResponse`；错误码表由 `ErrorCodeTableTest` 生成钉住，勿手改生成块（见 [ADR-018](docs/adr/ADR-018-error-code-hygiene-and-envelope-policy.md)）
- **文档同步**：改端点 / 配置 / 迁移 / 指标时同步对应文档（API 契约、配置参考、RUNBOOK），文档漂移比没有文档更危险
- 数据库 schema 变更走 Flyway 迁移（仅 admin-boot 承载，`db/migration/`），禁止修改已发布迁移脚本

## 求助

- 行为/设计疑问先查 [docs/README.md](docs/README.md) 的文档地图与 [docs/glossary.md](docs/glossary.md) 术语表
- 缺陷与安全问题：缺陷走 Issue；**安全漏洞走 [SECURITY.md](SECURITY.md) 私密渠道，不要公开提交**
