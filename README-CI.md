# README-CI —— CI 设计与本地运行方式

## 总览

| 文件 | 作用 |
|---|---|
| `.github/workflows/ci.yml` | PR / main 推送门槛：前端（type-check + Vitest 1681 例）、后端（`gateway4j-admin -am` 单测 96 例）、护栏（权限码 + 接口契约）三个独立 job |
| `.github/workflows/nightly-regression.yml` | 每日全量回归：UTC 18:35（北京时间次日 02:35）定时 + 手动触发，pg17/redis7 service 容器 + 后端 jar + vite dev + Playwright 回归矩阵 108 条（`--list` 收集 116：默认跑 108，视觉基线 8 条 `GW_VISUAL=1` 门控默认跳过；v2 迁移 c 类裁减 6 条仅注释留痕不收集，2026-11-09 P4e 实测） |
| `scripts/check-permissions.mjs` | 权限码差集护栏（防 D5 复发） |
| `scripts/check-api-contract.mjs` | 接口契约护栏（防 D3/D4/D19 复发） |

两个护栏脚本均为纯 Node ESM、零三方依赖；内部用 `import.meta.url` 定位仓库根，
**在任意 cwd 下均可直接运行**。

## 触发与并发

- **ci.yml**：`pull_request` 与 `push: [main]`，按前端/后端模块、`pom.xml`、`scripts/**` 过滤路径；`concurrency.group = ci-<workflow>-<ref>`，新推送自动取消旧运行。
- **nightly-regression.yml**：`schedule: 35 18 * * *`（UTC）+ `workflow_dispatch`；`concurrency.group = nightly-regression` 且不取消进行中的运行（回归宁可排队不可拦腰砍）。

## 护栏脚本说明

### check-permissions.mjs（权限码差集）

- **前端来源**：`gateway4j-admin-ui/src/**`（排除 `*.test.ts` 测试桩）中的
  `canEdit('X')`（解析为 `X:edit`，与 `usePermission.ts` 行为一致）、
  `hasPermission('X')`、`hasAnyPermission('X','Y')`、路由 meta `permission: 'X'`
  （只接受 `seg:seg` 形态，自动过滤 locales 里的 i18n 文案）。
- **后端来源**：`db/migration/*.sql` 中 `INSERT INTO gw_permission` 语句的 VALUES
  元组首列（兼容 V1.0.0 多行 VALUES 与 V1.2.1 的 `INSERT...SELECT...(VALUES...)`）。
- **判定**：前端引用 − SQL 声明 ≠ ∅ → 逐码打印引用位置 → `exit 1`；
  SQL 声明了但前端未引用 → 仅打印 info。
- 无法静态解析的动态调用（模板字符串/变量）会计数提醒（`usePermission.ts`
  自身的实现不计入）。

### check-api-contract.mjs（接口契约）

- **前端来源**：`src/api/*.ts`（排除 `*.test.ts`）的 `http.get/post/put/patch/delete('...')`，
  模板字符串 `${id}` → `{id}`。
- **后端来源**：`gateway4j-admin` 下所有 `*Controller.java` 的类级
  `@RequestMapping("X")` + 方法级 `@GetMapping/...("Y")`（无值视为空串，
  支持 `value = "/x", consumes = ...` 形态），路径变量统一归一为 `{id}`。
- **判定**：前端调用找不到「同方法 + 同路径」→ 打印缺失及文件行号 → `exit 1`；
  后端有、前端未调用 → 仅打印 info。

## 本地运行

```bash
# ── 护栏（零依赖，任意目录）──
cd gateway4j-admin-ui && npm run check:permissions   # 或 node scripts/check-permissions.mjs
cd gateway4j-admin-ui && npm run check:contract      # 或 node scripts/check-api-contract.mjs

# ── CI 同款检查 ──
cd gateway4j-admin-ui
npm run type-check          # vue-tsc
npx vitest run              # 1681 例单测

# 后端单测（96 例）
mvn -pl gateway4j-admin -am test

# ── 夜间回归等价跑法 ──
# 1) 先起 Docker 的 pg-17（库 gateway4j / 账号 admin / 密码 test@2026）与 redis-7
# 2) 构建并拉起后端
mvn -q clean package -pl gateway4j-admin-boot -am -DskipTests
java -jar gateway4j-admin-boot/target/gateway4j-admin-boot.jar   # 9301
# 3) 前端
cd gateway4j-admin-ui && npm run dev                            # 9302
# 4) 回归矩阵（注意：本地 node_modules 锁的是 @playwright/test 1.60.0，
#    浏览器 build 1223 已装好；不要在本机随意升级 playwright）
npx playwright test --config=playwright.regression.config.ts --reporter=list
```

注意：回归用例会写库。CI 每次运行使用全新 service 容器天然隔离；**本地**跑前
确认 pg/redis 已起（Mac 本地 Docker 需先起容器，否则全部超时）。

## 已知契约缺口（2026-10-28 首次扫描）

`check-api-contract` 当前报告 1 个真实缺口，**未修产品码**（超出 CI 交付范围）：

- `GET /v1/plugins/{id}` —— 前端 `gateway4j-admin-ui/src/api/plugins.ts:57`
  的 `getPlugin(id)` 被插件编辑页 `src/views/plugins/Editor.vue:195` 在生产
  路径调用，但后端 `PluginController` 只有 list / global / builtin-types 三个
  GET，无按 id 单查端点（单测因 mock 了 `getPlugin` 而漏过）。

处置建议：后端补 `@GetMapping("/{id}")` 或前端改用列表数据合拢；
合拢前 `ci.yml` 的 **guards** job 会持续红——它独立于 frontend/backend 两个
门槛 job，不阻塞其余检查；合拢后自动变绿并转为阻塞级护栏。

## Artifacts 策略（nightly）

无论回归成败，一律上传（保留 14 天）：

| artifact | 路径 | 内容 |
|---|---|---|
| `regression-report` | `test-report/` | e2e helper 截图等回归报告 |
| `playwright-test-results` | `gateway4j-admin-ui/test-results/` | Playwright 原始结果 |
| `service-logs` | `admin-boot.log`、`vite-dev.log` | 后端/前端启动日志（排障用） |

## 环境一致性

- 后端连接串来自 `gateway4j-admin-boot/src/main/resources/application.yml`：
  `jdbc:postgresql://localhost:5432/gateway4j`（admin / test@2026）、
  redis `localhost:6379`——nightly 的 service 容器按同值注入，不改任何配置文件。
- 健康判定：`/v1/dict/ROUTE_TYPE` 匿名访问只要返回任意 HTTP 状态（含 401/500）
  即认为 Spring 启动完成（Flyway 迁移在启动期执行）；上限 240s。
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

CI 接入（S22）：在 `ci.yml` 的 backend job 里，测试步骤后追加上面的门禁命令即可
（全模块约 5 分钟；插件已在 Central 正常拉取）。
