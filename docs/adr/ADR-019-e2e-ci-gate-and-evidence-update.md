# ADR-019：E2E 进 CI 门禁与证据策略更新（ADR-013 的延伸）

## 状态

已采纳（2026-12-03，S21-F9，`9c13302`；契约 §16.4 / `docs/RUNBOOK.md` §8。「连续 5 次全绿」首跑达标证据待主 agent 独占窗口回填）

## 背景

S21 验收要求「E2E 进 PR 门禁连续 5 次全绿」；此前 E2E 只在本地与 nightly 跑，PR 门禁只覆盖单测 / 安全扫描 / guards。ADR-013 定下的证据入库（只入结构化结果、截图不入库）与写入侧脱敏策略需要延伸到 CI artifact 场景。

## 决策

**job 形态**（`.github/workflows/ci.yml` 的 `e2e-regression`，needs frontend + backend，45min timeout）：

- PR 与 push(main) 均触发（沿用 workflow 级 paths 过滤）；同 PR 旧跑由 workflow 级 `concurrency`（cancel-in-progress）取消
- services：postgres:17-alpine + redis:7-alpine（版本对齐 `deploy/docker-compose.yml`）；e2e 落库断言与清理钩子经 `GW_PG_CONTAINER` 发现 services 容器名（发现失败在起栈前显式红）
- **随机密钥 per-run**：JWT secret / hash salt / open-api secret / shadow token 由 `openssl rand` 步骤生成，只进进程 env（`GITHUB_ENV`），不落 yml、不打印进日志、不进镜像；env 名与 compose / `.env.example` / 两侧 yml 逐键对照
- 起栈顺序遵 ADR-012：admin（Flyway 19 迁移）healthy 后再起 gateway；两处等待都是「轮询直到 200」无定长 sleep，超时打印日志尾部定位；mock 上游 8091 等价拉起

**套件编排**：两套串行、**先短后长**——gateway 数据面 15 例（约 2 分钟、纯 HTTP 无浏览器，先快速暴露环境级故障：栈 / 登录 / 网关）→ 全量回归 122 例 = 114 + 8 opt-in visual（webServer 自起 vite dev 9302，`reuseExistingServer` 在全新 runner 上等价于总由 Playwright 拉起）。CLI 一律不传 `--reporter`（config 的 json reporter 会被 CLI 整体覆盖）。

**证据**：E1 已脱敏的 `test-report/` + `playwright-report/` 按 artifact 上传、保留 7 天、**不提交进仓库**（`if: always()` 失败也留证据）——ADR-013 的入库 / 脱敏策略在 CI 场景的延伸。

**「连续 5 次全绿」度量口径**：main 最近 5 次**完成**的 CI run 里 `e2e-regression` job 的 `conclusion` 逐次 `success`（gh 命令见 `docs/RUNBOOK.md` §8）；concurrency 取消的 run 不算完成，只数最近完成次数。

**固定等待清零保留准则**：两套 E2E 的 `waitForTimeout` 90→7；仅允许五类带理由注释的等待——截图冷却 / 限流（429）退避 / 负向断言 / opt-in 视觉基线 / 轮询采样；`networkidle` 仅 visual 基线保留；断言语义不变、`--list` 15 / 122 前后一致。

## 理由

- 先短后长：数据面套件 2 分钟内暴露环境级故障，不烧十几分钟回归才知道栈坏了
- 随机密钥 per-run：fail-fast 守卫（ADR-011）要求强随机；密钥只存在于 job 临时 env，随 job 销毁，泄漏面为零
- 证据走 artifact 不入库：仓库体积不受 CI 跑动影响（ADR-013 决策不变），7 天保留够失败定位
- 度量口径必须 job 级 conclusion：步骤级 skip / cancel 会污染「全绿」判定

## 后果

- **正面**：E2E 首次成为 PR / main 阻塞门；证据可追溯；固定等待清零后套件不再靠 sleep 掩蔽时序回归
- **负面**：全量回归约 16 分钟（job 总预算 45min）；共享 runner 高负载仍可能造成时序假红（复跑口径沿用 `--last-failed`）
- **待核**：本票落地时未跑 E2E（终局由主 agent 独占窗口跑）；「连续 5 次全绿」的首个达标证据待回填
- **实播证据**：`git show 9c13302`（ci.yml +192 行、RUNBOOK §8、两套件 18 个 spec 等待改造；actionlint 与 yaml 解析通过）
