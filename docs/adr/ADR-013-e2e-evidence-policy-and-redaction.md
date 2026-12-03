# ADR-013：E2E 证据入库策略与脱敏

## 状态

已采纳（2026-12-02 S16-4 入库策略 + 2026-12-03 S18-E1 脱敏；契约 §14 / §16.1）

## 背景

`test-report/` 曾全量入库：已跟踪 4144+ 文件、244MB（PNG 2400+），每轮全量 +14MB——仓库体积无界增长。更严重的是 E2E 证据 `<name>.log.txt` 里的 console error / 失败请求把 SSE 订阅 URL 的 `?token=<JWT>`（本机 dev admin 的 2h TTL 访问令牌）带进公开仓库：gitleaks 全历史 307 条命中（291 条 / 210 文件）。候选方案：

1. 继续全量入库 + 事后清史：体积无界 + force-push 不可接受
2. 截图等二进制不入库、文本证据入库但写入侧脱敏 + 历史按路径放行
3. 报告完全不入库：证据丢失

## 决策

采用方案 2，三个层次：

- **入库策略（S16-4）**：`.gitignore` 加 `test-report/*/screenshots/`——只入库 `results.json` 与 txt 证据；截图本地保留，失败截图由汇报引用路径；历史 244MB 不重写（force-push 需用户另行裁决）
- **写入侧脱敏（S18-E1）**：`e2e-regression/redact.ts` 纯函数规则表（`?token=` / `&token=`、`Bearer`、JSON token 字段、裸 JWT 三段 base64url——前缀 lookbehind 防误伤普通 base64，幂等可重复过），三处共用：`writeEvidence()` 逐行落盘前过、globalTeardown 对报告树 `*.txt / *.json` 兜底就地清扫、`redact.test.ts` 15 项规则钉（node 直跑，vitest 不覆盖 e2e-regression 目录）
- **历史放行（S18-B6）**：`.gitleaks.toml` 三组精确路径 allowlist（test-report 证据 log 的过期 dev JWT、`2026-11-23-plugin-evidence/run.json`、前端 i18n 属性名的 generic-api-key 误报）——历史不重写，新增写入已被脱敏堵住

## 理由

- 体积问题与泄密问题分开治：入库策略管体积（只留结构化结果与文本），脱敏管泄密（写入侧根治），路径放行只处理不可重写的历史
- 脱敏必须幂等：teardown 兜底清扫依赖「替换产物不再命中规则」这一性质（`<redacted>` 不含 eyJ）
- 历史命中均为 2h TTL 的 dev token 且已全部过期，重写历史的代价（force-push）大于风险

## 后果

- **正面**：仓库增量从 +14MB/轮降到 KB 级；终局实锤「113 个 txt/json 零 JWT」；gitleaks 本地全历史 `no leaks found`
- **负面**：失败截图不再有仓库内长期存档（依赖汇报引用与本地保留）；历史 2203 个 txt 仍含已过期 dev JWT（靠路径放行，`.gitleaks.toml` 规则调整时需复核）
- **被否决**：方案 1（无界增长 + force-push）；方案 3（证据即测试的产出物，全丢等于没有回归证据）；只改 gitleaks 放行不做写入侧脱敏（新泄漏继续积累）
- **实播证据**：契约 §14 S16-4、§16.1 S18-E1（teardown 兜底清扫在 json reporter 落盘之前故 results.json 不在兜底内、历史 results.json 实查 0 token）与 B6（`.gitleaks.toml` 本地全历史 no leaks found）
