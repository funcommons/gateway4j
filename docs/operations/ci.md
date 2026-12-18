# CI 设计与本地运行方式

> 事实基准：2026-12-18 对照 `.github/workflows/ci.yml` / `nightly-regression.yml` /
> `scripts/*.mjs` 读码核实。**注意：guards 三个护栏脚本当前全部红（见「已知问题」），
> 本文如实记录现状，不写全绿。**

## 总览

| 文件 | 作用 |
|---|---|
| `.github/workflows/ci.yml` | PR / main 推送门槛：**6 个独立 job**，全部必须绿（无 continue-on-error 容忍）——`frontend`（ESLint + type-check + Vitest 全量单测）、`backend`（全仓 `mvn -Pquality` 五目标质量门禁）、`guards`（3 个护栏脚本）、`security-secrets`（gitleaks 全历史）、`security-vuln`（trivy fs）、`e2e-regression`（E2E 双套件，needs frontend+backend） |
| `.github/workflows/nightly-regression.yml` | 每日全量回归：UTC 18:35（北京时间次日 02:35）定时 + 手动触发，pg17/redis7 service 容器 + 后端 jar + vite dev + Playwright 回归矩阵（当前 spec 静态 109 例，其中 8 条 `GW_VISUAL=1` 门控视觉用例默认跳过；实际收集数以 `npx playwright test --list` 为准） |
| `scripts/check-permissions.mjs` | 权限码差集护栏（当前红，见已知问题 #1） |
| `scripts/check-api-contract.mjs` | 接口契约护栏（当前红，见已知问题 #2） |
| `scripts/check-write-guardrails.mjs` | 写端点限流护栏（当前红，见已知问题 #3） |

三个护栏脚本均为纯 Node ESM、零三方依赖；内部用 `import.meta.url` 定位仓库根，
**在任意 cwd 下均可直接运行**（脚本用途一览另见 `scripts/README.md`）。

## 触发与并发

- **ci.yml**：`pull_request` 与 `push: [main]`，按前端/后端模块、`pom.xml`、
  `scripts/**`、workflow 文件本身过滤路径；`concurrency.group = ci-<workflow>-<ref>`，
  新推送自动取消旧运行（「连续 5 次全绿」只数最近完成次数，口径见
  `docs/operations/runbook.md` §8）。
- **nightly-regression.yml**：`schedule: 35 18 * * *`（UTC）+ `workflow_dispatch`；
  `concurrency.group = nightly-regression` 且不取消进行中的运行（回归宁可排队
  不可拦腰砍）。

## 六个 job 一览

| job | 内容 |
|---|---|
| `frontend` | Node 22 + `npm ci` → 装 Playwright chromium（runner 可复用于 e2e 冒烟）→ `npm run lint`（零 error 基线）→ `npm run type-check`（vue-tsc）→ `npx vitest run`（全量单测，数量以实际输出为准） |
| `backend` | Java 17 temurin → `mvn -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check`（全仓 7 模块：单测 + JaCoCo 门槛 + SpotBugs 零违规 + PMD 零违规 + CPD 零重复块） |
| `guards` | 依次跑 `node scripts/check-permissions.mjs`、`node scripts/check-api-contract.mjs`、`node scripts/check-write-guardrails.mjs`（零依赖，无需 npm ci） |
| `security-secrets` | `gitleaks/gitleaks-action@v3` 全历史扫描（`fetch-depth: 0`；v2 的 Node 20 运行时已被 GitHub 移除，统一 v3/checkout v7） |
| `security-vuln` | `trivy-action` fs 扫描 `vuln,secret,misconfig`（HIGH/CRITICAL，`exit-code: 1` 阻塞；15m 超时；例外清单 `.trivyignore.yaml` 带 expired_at 到期自动复红；不扫独立 fat jar——trivy fs 模式对独立 jar 静默空扫） |
| `e2e-regression` | services postgres:17 / redis:7 → per-run `openssl` 随机密钥（只进进程 env）→ 打双 fat jar → admin healthy（Flyway，ADR-012 顺序）→ gateway healthy → mock 上游 8091 → 数据面 19 例（data-plane 9 + data-plane-security 10，纯 HTTP 先跑）→ 全量回归 109 例（含 8 条 GW_VISUAL 门控默认跳过）→ 证据 artifact 上传保留 7 天 |

## 护栏脚本说明与已知问题

### 机制（脚本本身的设计）

- **check-permissions.mjs（权限码差集）**：前端来源 `gateway4j-admin-ui/src/**`
  （排除 `*.test.ts`）中的 `canEdit('X')` / `hasPermission('X')` /
  `hasAnyPermission('X','Y')` / 路由 meta `permission: 'X'`；后端来源
  `db/migration/*.sql` 的 `INSERT INTO gw_permission` VALUES 元组。差集非空 → exit 1。
- **check-api-contract.mjs（接口契约）**：前端来源 `src/api/*.ts` 的
  `http.get/post/put/patch/delete('...')`（`${id}` 归一 `{id}`）；后端来源
  `gateway4j-admin` 下所有 `*Controller.java` 的类级 `@RequestMapping` + 方法级
  mapping 注解拼出 (METHOD, PATH)。前端调用找不到同方法同路径 → exit 1。
- **check-write-guardrails.mjs（写端点护栏）**：四类高危写端点（导入类 /
  批量类 / JAR 上传 / Groovy 校验）方法上必须有 `@RateLimit`，且路径已列入
  `framework4j.rate-limit.path-patterns`（patterns 同时是拦截器注册范围，
  路径不在 patterns 内注解限流不生效）。缺失 → exit 1。

### 已知问题（当前 guards job 必红，待修；勿当作绿）

1. **check-permissions.mjs → exit 2**：迁移压扁（`2f31b12`）后
   `db/migration/` 只剩 V1.0.0/V1.1.0，RBAC 的 `gw_permission` 表与权限种子已
   整体删除（管理台改为 YML 单管理员，前端 `usePermission` 仅登录态壳）——脚本
   解析不到任何权限码，前提已失效。待裁决：退役脚本并从 guards job 摘除，
   或改写为「前端不得引用权限码」的反向护栏。
2. **check-api-contract.mjs → exit 1**：前端 5 处已删端点调用——
   `GET /v1/routes/{id}/canvas`、`GET /v1/routes/{id}/versions`、
   `GET /v1/routes/{id}/versions/diff`、`POST /v1/routes/{id}/canvas/apply`、
   `PUT /v1/routes/{id}/canvas`（均在 `gateway4j-admin-ui/src/api/routes.ts`
   :229、:232、:258、:489、:495）。画布/版本后端已随 `2f31b12` 下线，这批是
   前端死调用，待删除。
3. **check-write-guardrails.mjs → exit 1**：脚本要求 4 个精确前缀出现在限流
   `path-patterns`（`/v1/routes/import/**`、`/v1/routes/bulk-`、
   `/v1/plugins/upload-jar`、`/v1/plugins/validate-groovy`），而
   `gateway4j-admin-boot/src/main/resources/application.yml` 用的是宽模式
   `/v1/routes/**`、`/v1/plugins/**`。功能上宽模式已覆盖（拦截器注册范围更大），
   属「精确前缀 vs 宽 pattern」口径分歧，待裁决对齐哪一侧。

> 三个问题合起来意味着：**ci.yml 的 guards job 现在每次必红**，且与 frontend /
> backend 两个门槛 job 独立——它红了不阻塞其余 job，但「CI 全绿」的口径当前
> 不成立。修复前请以本文为准，不要把历史全绿截图当现状。

## 本地运行

```bash
# ── 护栏（零依赖，任意目录）──
node scripts/check-permissions.mjs        # 当前 exit 2（已知问题 #1）
node scripts/check-api-contract.mjs       # 当前 exit 1（已知问题 #2）
node scripts/check-write-guardrails.mjs   # 当前 exit 1（已知问题 #3）

# ── CI 同款检查 ──
cd gateway4j-admin-ui
npm run type-check          # vue-tsc
npx vitest run              # 全量单测（数量以输出为准）

# 后端质量门禁（与 CI backend job 同款；注意需显式列 check 目标，
# `mvn verify -Pquality` 不会执行 jacoco:check 等 check 类目标）
mvn -q -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check

# ── 夜间回归等价跑法 ──
# 1) 先起 Docker 的 pg-17（库 gateway4j / 账号 admin / 密码 test@2026）与 redis-7
# 2) 构建并拉起后端
mvn -q clean package -pl gateway4j-admin-boot -am -DskipTests
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar   # 9301
# 3) 前端
cd gateway4j-admin-ui && npm run dev                            # 9302
# 4) 回归矩阵（package.json 锁 @playwright/test ^1.61.1，用仓内版本勿降级/乱升）
npx playwright test --config=playwright.regression.config.ts --reporter=list
```

注意：

- 回归用例会写库。CI 每次运行使用全新 service 容器天然隔离；**本地**跑前
  确认 pg/redis 已起（Mac 本地 Docker 需先起容器，否则全部超时）。
- CLI 传 `--reporter` 会整体覆盖 config 的 reporters——夜间回归对齐 CI 跑法时
  不要传 `--reporter`（CI 的 e2e job 就不传，靠 config 的 json reporter 落
  results.json）；`--reporter=list` 只用于本地快速观察。
- 主仓库 `target/` 里可能是正在运行的 jar——开发栈运行时后端测试请在独立
  git worktree 里跑。

## Artifacts 策略

无论回归成败，一律上传：E2E 证据（已脱敏 results.json / 截图 / 日志，保留 7 天）
与 nightly 的回归报告、Playwright 原始结果、service 日志（保留 14 天）。
验证证据经 CI artifact 留存（ADR-019），本地 test-report/ 已于 2026-12-18 清除。

## 环境一致性

- 后端连接串来自 `gateway4j-admin-boot/src/main/resources/application.yml` 占位
  缺省：`jdbc:postgresql://localhost:5432/gateway4j`（admin / test@2026）、
  redis `localhost:6379`——nightly 的 service 容器按同值注入，不改任何配置文件。
- e2e job 不设 `GATEWAY4J_GATEWAY_URL`（yml 缺省 `127.0.0.1:9300` 恰是 CI 形态；
  compose 里才用服务名 `gateway:9300`）；`GATEWAY4J_ENV=default` +
  `GATEWAY4J_STARTUP_CHECK=auto` = 宽松态（密钥本身已是强随机，双保险），
  与 compose 缺省同值。
- 健康判定：轮询 `/actuator/health` 直到 200（admin 上限 240s，给 Flyway 留
  余量；gateway 120s）；不用定长 sleep。
- 回归配置 `playwright.regression.config.ts` 的 `webServer.reuseExistingServer:
  true` 会复用步骤里预先拉起的 vite dev（9302）。

## 质量门禁（S20-B3）

`pom.xml` 的 **quality profile**（默认不激活，普通构建零影响）承载静态分析 +
覆盖率门禁。门禁命令（生命周期只走到 `test`，check 类目标显式调用）：

```bash
mvn -q -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check
```

四道门槛（票面 S20）：

| 工具 | 门槛 | 说明 |
|---|---|---|
| JaCoCo | 引擎 `gateway4j-engine` LINE ≥ 90%，其余模块 LINE ≥ 80% | `jacoco:check` 逐模块 BUNDLE 规则（引擎 90% 由 engine pom 的同名 profile 覆盖根默认 80%）；BRANCH 仅计量进报告；两个 boot 模块的 `*Application` main 类豁免（标准做法） |
| SpotBugs | threshold=Medium、effort=Max，零违规 | 豁免清单 `config/spotbugs-exclude.xml`：EI_EXPOSE_REP2/MS_EXPOSE_REP 两族全局豁免（Spring DI/DTO 天然形态），其余全部「精确到类 + bug pattern」，基线冻结——新类新形态照卡 |
| PMD 7 | `config/pmd-ruleset.xml`（errorprone + bestpractices），零违规 | 被关掉的 rule 与逐条理由在规则集文件头注释；EmptyCatchBlock 开 allowCommentedBlocks（3 处全带理由注释） |
| CPD | minimumTokens=100，零重复块 | 「≤1%」口径 = 重复 token / 总 token（PMD 7 per-file `totalNumberOfTokens`），当前聚合 ≈0.3% |

豁免纪律（两份清单文件头都有说明）：**禁止整模块 exclude**；每条豁免必须能指认
「类 + pattern」与一句误报定性；基线冻结意味着修复后留下的豁免条目应在后续票清理。

已知的不可达分支（不再单测追赶，理由进豁免/注释）：

- `SandboxGuardCustomizer$GuardVisitor` 的「非白名单类型」拒绝分支——同一编译配置
  先注册的 stock `SecureASTCustomizer` 在更早阶段拦下同样的脚本（防御纵深），
  白名单类型上的拒绝分支已由 `GroovySandboxTest` 矩阵覆盖。
- SCG 谓词/过滤器 `check` 的 NO_ARG 恢复分支——SCG `FilterDefinition`/
  `PredicateDefinition` 构造器对现有语法不抛（探针核实），实为死分支。
- `ScgRouteFilterSupport/ScgRoutePredicateSupport#lazyValidator` 的 provider 降级
  catch——engine 测试与运行时都无 Validation provider（恒 null），有 provider 一侧
  由 admin-boot 运行时承载。

S20-B3 顺带修复的两处真缺陷（覆盖率补测暴露，见 `RouteDispatcher` 注释）：

1. `ensureBodyCachedIfNeeded` 用 `Mono.map` 返回 null → 带 body 请求命中
   BODY/GROOVY 条件的分发入口一律 NPE（改 `doOnNext` + `then()`）。
2. `dispatchRecursive` 在 body 缓存订阅前被急切组装 → BODY 条件读到的缓存体恒空
   （改 `Mono.defer` 推迟装配）。生产流量被 `DispatchRoutingFilter` 预缓存掩盖。

CI 接入状态：**已接入**——`ci.yml` 的 backend job 直接执行上面的门禁命令
（全模块约 5 分钟；插件已在 Central 正常拉取）。
