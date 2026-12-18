# scripts/ — 运维与护栏脚本

| 脚本 | 用途 | 当前可用性 |
|---|---|---|
| `deploy-smoke.sh` | 全新空库部署冒烟：compose 起一套随机密钥/随机端口的完整栈，验证 Flyway 迁移、凭证注入、路由装载、错误语义、监控大盘；`--mode=order-check` 单独验证部署顺序雷（gateway 先于 admin 起必须快速失败） | 可用（需 Docker + 双 fat jar；结束自动 down -v 清理） |
| `soak.sh` | 稳定性浸泡：默认 120 分钟、每 60s 打 100 请求，采样 health / heap / 错误增量写 CSV，终局判定（内存单调增长/错误/health 失败 → exit 1） | 可用（需目标栈已起；短跑 `DURATION_MIN=15`） |
| `bench/bench.sh` | wrk 性能基线：direct / plugins / dispatch 三场景 × 50/200 并发，p50/p99/req/s 结果行自动追加 `docs/operations/performance.md`；`--full` 启用全部内置插件 | 可用（需 wrk：`brew install wrk`；退出码约定见脚本头注，3 = 环境问题） |
| `check-permissions.mjs` | 权限码差集护栏：前端引用的权限码 vs 迁移 SQL `INSERT INTO gw_permission` 声明，差集非空即失败 | **当前红（exit 2）**——迁移压扁后 RBAC 已删除，迁移 SQL 不再有 `gw_permission`，脚本前提失效；待退役或改写，原因与裁决口径见 `docs/operations/ci.md` 已知问题 #1 |
| `check-api-contract.mjs` | 接口契约护栏：前端 `src/api/*.ts` 调用的 (METHOD, PATH) vs 后端 Controller 注解声明，前端调用了后端不存在的端点即失败 | **当前红（exit 1）**——前端 5 处 canvas/versions 死调用（`src/api/routes.ts` 五行）；待删前端死调用，见 `docs/operations/ci.md` 已知问题 #2 |
| `check-write-guardrails.mjs` | 写端点限流护栏：四类高危写端点必须有 `@RateLimit` 且路径列入限流 `path-patterns` | **当前红（exit 1）**——脚本要求 4 个精确前缀，application.yml 用宽 pattern（`/v1/routes/**`、`/v1/plugins/**`），口径分歧待裁决，见 `docs/operations/ci.md` 已知问题 #3 |

三个 `.mjs` 护栏均为纯 Node ESM、零三方依赖，`node scripts/xxx.mjs` 任意 cwd 可跑；
它们由 `.github/workflows/ci.yml` 的 `guards` job 执行（该 job 当前必红，CI 现状
以 `docs/operations/ci.md` 为准）。CI 设计与本地运行方式详见
`docs/operations/ci.md`。
