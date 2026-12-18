# 测试指南（testing/README.md）

> 事实基准：2026-12-18 对照 `.github/workflows/ci.yml` / `nightly-regression.yml`、
> `gateway4j-admin-ui/package.json` 与 playwright 配置、后端 pom quality profile、
> [docs/operations/ci.md](../operations/ci.md) 读码核实。

「全面测试」口径 = **三段串行：前端 → 后端 → E2E**，全部绿才算过。

---

## 1. 测试分层总览

| 层 | 载体 | 命令 | 规模口径 |
|---|---|---|---|
| 前端单测 | Vitest（jsdom），`src/**/*.test.ts` | `npx vitest run`（= `npm test`） | 287 用例（2026-12-14 全量基线；运行数以 vitest 实际输出为准） |
| 前端静态 | ESLint + vue-tsc | `npm run lint` / `npm run type-check` | 零 error 基线 |
| 后端单测 | JUnit 5，7 个 Maven 模块 | `mvn test`（根 = 全仓） | 约 2090 个 `@Test` 方法（2026-12-18 grep 统计；以 mvn 输出为准） |
| 后端质量门禁 | JaCoCo + SpotBugs + PMD + CPD | 见 §2 正确跑法（`-Pquality`） | 阈值见 §4 |
| E2E 数据面 | Playwright，`e2e-gateway/`（2 spec） | `npx playwright test -c playwright.gateway.config.ts` | 19 例（data-plane 9 + data-plane-security 10，纯 HTTP，先跑） |
| E2E 全量回归 | Playwright，`e2e-regression/`（9 spec） | `npx playwright test -c playwright.regression.config.ts` | 静态 109 例，其中 8 条 `GW_VISUAL=1` 门控视觉用例默认跳过 |
| 视觉基线 | Playwright + 截图比对 | `GW_VISUAL=1 npx playwright test -c playwright.regression.config.ts` | 见 [docs/operations/visual-regression.md](../operations/visual-regression.md) |
| 性能 | bench / soak 脚本 | `scripts/bench/bench.sh`、`scripts/soak.sh` | 基线见 [docs/operations/performance.md](../operations/performance.md) |

---

## 2. 本地命令

### 前端（先起后端栈：admin 9301 可用时单测/E2E 才有依赖）

```bash
cd gateway4j-admin-ui
npm install
npm run lint          # ESLint（零 error 基线）
npm run type-check    # vue-tsc -b --noEmit
npx vitest run        # 全量单测
```

### 后端

```bash
# 全仓单测
mvn clean test

# 质量门禁四项（CI backend job 的实际命令，注意目标列表）
mvn -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check
```

**正确跑法警告**：`mvn verify -Pquality` **不执行**四项门禁的 check 目标——quality profile 没有把 `jacoco:check` / `spotbugs:check` / `pmd:check` / `pmd:cpd-check` 绑到 verify 生命周期。想跑门禁必须像上面一样**显式列目标**（这也是 CI 的写法）。

单模块测试时，被依赖模块要先 install（否则解析不到最新快照）：

```bash
# 例：单独跑 admin-boot 测试前，先 install admin 模块
mvn clean install -DskipTests -pl gateway4j-admin
mvn clean test -pl gateway4j-admin-boot
```

### E2E（前置：Docker 起 PG17 + Redis7；先 admin 后 gateway；前端 dev 由 webServer 自动拉起）

```bash
cd gateway4j-admin-ui

# 数据面套件（19 例，纯 HTTP，快，先跑）
npx playwright test -c playwright.gateway.config.ts

# 全量回归（109 例，workers=1 串行；两套件同 CI 口径串行先短后长）
npx playwright test -c playwright.regression.config.ts

# 含视觉基线比对（默认跳过的 8 条视觉用例只在 GW_VISUAL=1 时收集）
GW_VISUAL=1 npx playwright test -c playwright.regression.config.ts
```

注意：任何 `npx playwright test` 调用（包括 `--list`）都会经 globalSetup 建报告目录；本地报告/截图/results.json 是临时产物，**不入库**（见 §5 证据口径）。

---

## 3. 本地测试环境注意（易踩）

- **开发栈正在运行时，后端测试要在独立 git worktree 里跑**：主仓库 `target/` 里是正在运行的 jar，原地 `mvn clean` 会把运行中的进程产物删掉。
- Playwright 用仓内锁定的 1.61.1，勿升降级。
- E2E 自 S15-1 起自清理（teardown 清 `e2e_` 路由/快照差集、软删 `e2e_` 插件行，失败只 WARN），但跑前后仍应核对环境基线；E2E 期间不要并行调管理 API（登录限流 10 次/min/IP，且单会话会互顶）。
- 「9301 间歇 stall」多为 Docker 端口转发停摆（宿主容器打满时常见），重启 Docker 再排查。
- 视觉基线截图由 helper 统一写报告目录；视觉基线的生成/更新规则见 [docs/operations/visual-regression.md](../operations/visual-regression.md)。

---

## 4. CI 六 job 对照（`.github/workflows/ci.yml`，全部必须绿）

| job | 内容 |
|---|---|
| `frontend` | Node 22 → `npm ci` → 装 Playwright chromium → `npm run lint` → `npm run type-check` → `npx vitest run` |
| `backend` | Java 17 temurin → `mvn -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check`（全仓 7 模块） |
| `guards` | 依次 `node scripts/check-permissions.mjs`、`node scripts/check-api-contract.mjs`、`node scripts/check-write-guardrails.mjs`（零依赖）——**当前三个脚本全红，见 §6** |
| `security-secrets` | gitleaks 全历史扫描（`fetch-depth: 0`） |
| `security-vuln` | trivy fs 扫描 `vuln,secret,misconfig`（HIGH/CRITICAL 阻塞；例外清单 `.trivyignore.yaml` 带到期时间） |
| `e2e-regression` | services pg17/redis7 → openssl 随机密钥（只进进程 env）→ 双 fat jar → admin healthy → gateway healthy → mock 上游 8091 → 数据面 19 例 → 全量回归 109 例（8 条视觉门控默认跳过）→ 证据 artifact（保留 7 天） |

另有 `nightly-regression.yml`：每日 UTC 18:35（北京 02:35）+ 手动触发，pg17/redis7 service 容器 + Playwright 回归矩阵。CI 细节（触发/并发/豁免纪律）见 [docs/operations/ci.md](../operations/ci.md)。

### 门禁阈值（`-Pquality`）

- JaCoCo 行覆盖：engine 模块 ≥ 90%，其余模块 ≥ 80%。
- SpotBugs / PMD / CPD：零违规；豁免走 `config/spotbugs-exclude.xml`、`config/pmd-ruleset.xml`，豁免纪律与基线冻结见 [ADR-017](../adr/ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md)。
- E2E 门禁：两套件串行（先数据面后全量），job 级度量「连续 5 次全绿」，口径见 [ADR-019](../adr/ADR-019-e2e-ci-gate-and-evidence-update.md)。

---

## 5. 证据与脱敏

- **证据留存走 CI artifact，本地目录不入库**：E2E 证据由 ci.yml 上传为 `e2e-evidence` artifact（保留 7 天）；本地跑 Playwright 产生的报告目录/results.json/截图属临时产物，不提交仓库（test-report 本地目录已于 2026-12-18 整体删除，此后不再作为证据载体）。
- 脱敏规范：证据中不得出现真实密钥/口令/内部地址，按 [ADR-013](../adr/ADR-013-e2e-evidence-policy-and-redaction.md) 执行（E2E 用随机密钥只进进程 env；证据入库前脱敏）。
- 验证结论的可追溯性（轮次、基线、遗留项口径）按 [ADR-019](../adr/ADR-019-e2e-ci-gate-and-evidence-update.md)；发布级证据与验收记录归发布流程，见 [docs/operations/ci.md](../operations/ci.md)。

## 6. 当前已知失败（2026-12-18 现状）

`guards` job 的三个护栏脚本**当前全部红**（CI 上 guards job 必红，勿当作绿）：

| 脚本 | 现象 | 已知问题 |
|---|---|---|
| `scripts/check-permissions.mjs` | exit 2 | #1：解析不到任何权限码，前提失效；待裁决退役或修复 |
| `scripts/check-api-contract.mjs` | exit 1 | #2：契约对账口径过期 |
| `scripts/check-write-guardrails.mjs` | exit 1 | #3：写端点护栏对账口径过期 |

详见 [docs/operations/ci.md](../operations/ci.md) 「护栏脚本说明与已知问题」节——修复或退役裁决前，勿以 guards job 作为绿灯判据。
