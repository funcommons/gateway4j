# 架构决策记录（ADR）索引

本目录收录 gateway4j 的架构决策。每篇 ADR 记录一个**不可逆或跨模块**的结构决策：背景、候选方案、取舍与后果。新 ADR 用 [`TEMPLATE.md`](TEMPLATE.md) 撰写。

> 索引基线：2026-12-18，覆盖 ADR-001～ADR-023 全部 23 篇。状态一栏以各 ADR 头部「## 状态」为准；标注「部分被取代」的以取代方 ADR 正文为准。

## 状态词表

| 状态 | 语义 |
|---|---|
| Proposed | 已记录、待评审/裁决；尚未实施，随时可能被推翻 |
| Accepted | 现行有效决策；实施已落地（落地 commit 记在状态行） |
| Amended by ADR-NNN | 主体决策仍有效，但部分表述/规则被后续 ADR 改写或取代——以取代方为准 |
| Superseded by ADR-NNN | 决策整体作废，仅存历史；文件保留不改名（代码注释/测试/文档大量引用代号） |
| Archived | 方案被否决或搁置、**从未实现**，只作历史记录 |
| Unverified | 索引撰写时无法从 ADR 头部与正文确证，留待作者核对（本表未使用则无此类目） |

> 现行 23 篇里没有纯 Proposed 或 Superseded 状态：被取代的决策按语义落 Archived（ADR-002）或 Amended（ADR-014/022）。

## 索引

| 编号 | 标题 | 一句话 | 状态 |
|---|---|---|---|
| [ADR-001](ADR-001-spring-cloud-gateway-as-base.md) | 选择 Spring Cloud Gateway 作为网关基础 | 数据面基于 SCG（WebFlux/Netty）而非自研 Netty Server 或 Zuul 类方案 | Accepted |
| [ADR-002](ADR-002-websocket-config-sync.md) | 使用 WebSocket 进行配置同步推送 | WebSocket 原案归档未实现；现行主通道为 Redis pub/sub（见 ADR-004） | Archived（WebSocket 方案归档未实现；头部写作「已修订」） |
| [ADR-003](ADR-003-jar-plugin-classloader.md) | JAR 插件使用独立 ClassLoader | 每个 JAR 插件独立 URLClassLoader + 白名单父加载器隔离，不做 Spring Bean 注册 | Accepted（父加载器白名单已比正文扩展：另含 Spring Web/Reactor/SLF4J 与 JDK 前缀，见 `docs/reference/plugin-development.md` §4.3） |
| [ADR-004](ADR-004-redis-pubsub-config-push.md) | 配置推送通道 | Redis pub/sub 主通道 + 60s 指纹轮询兜底 + 5min 一致性巡检自愈 | Accepted（取代 ADR-002） |
| [ADR-005](ADR-005-write-endpoint-rate-limit-dual-pin.md) | 管理面写端点限流双钉 | `@RateLimit` 注解只有在 yml `path-patterns` 内才生效，两端必须同时钉住 | Accepted |
| [ADR-006](ADR-006-import-package-strict-validation-snake-case.md) | 导入包严格校验跟随全局 snake_case | 导入解析器命名策略与全局导出一致，并拒绝未知字段/超大包/非法名称 | Accepted |
| [ADR-007](ADR-007-rollback-safety-dry-run-confirm.md) | 回滚安全 | dry-run 预览 + `confirm_snapshot_id` 二次确认 + 2/min 限频；段规则由 ADR-023 补充 | Accepted |
| [ADR-008](ADR-008-outbound-address-guard.md) | 出站地址守卫 | 数据面最终上游 URL / 管理面写路径 / 回放与探测三处 CIDR 黑名单（不覆盖插件自带出站客户端） | Accepted |
| [ADR-009](ADR-009-groovy-sandbox-boundary.md) | Groovy 插件沙箱边界 | 编译期双层裁判（import 白名单 + 自研 Guard）+ validate-groovy 与引擎同源；否决运行期 SecurityManager | Accepted |
| [ADR-010](ADR-010-open-api-signature-body-binding.md) | open-api 签名绑定请求体 | 上游 body-md5 缺口用 CachedBodyRequestWrapper 预读在仓内缓解 | Accepted（上游修复待 framework4j 定夺） |
| [ADR-011](ADR-011-startup-secret-fail-fast.md) | 启动密钥 fail-fast | 密钥校验前移到 EnvironmentPostProcessor 级，弱口令直接拒启 | Accepted（正文仍留「落地 commit 待补」待回填） |
| [ADR-012](ADR-012-deploy-order-admin-first.md) | 部署顺序硬约束 | admin 先起（Flyway 只在 admin-boot），gateway 空库 fail-fast 拒启 | Accepted（正文「19 个迁移」为压扁前历史，现行迁移仅 2 个） |
| [ADR-013](ADR-013-e2e-evidence-policy-and-redaction.md) | E2E 证据入库策略与脱敏 | 只入结构化结果、截图不入库、写入侧脱敏 + gitleaks 按路径放行 | Accepted |
| [ADR-014](ADR-014-plugin-chain-scope-isolation.md) | 插件链作用域隔离 | 管理界面/操作按作用域隔离——全局只看只改全局、路由级只看只改绑定 | Accepted（部分被 ADR-023 取代：scope 表述已改述为「共享段/路由段」段隔离） |
| [ADR-015](ADR-015-failed-request-metrics-and-error-envelope.md) | 失败请求进计量与错误出口统一信封 | 失败请求计入计量（真实状态码标签）、全部错误出口统一信封 | Accepted |
| [ADR-016](ADR-016-ci-security-gates.md) | CI 安全门禁 | gitleaks 全历史 + trivy fs 进 CI，本地同口径验证 | Accepted（远端 CI 首跑结果未在契约回填） |
| [ADR-017](ADR-017-quality-gates-spotbugs-pmd-jacoco-cpd.md) | 质量门禁 | SpotBugs/PMD/JaCoCo/CPD 走 profile `quality`，豁免纪律与基线冻结 | Accepted |
| [ADR-018](ADR-018-error-code-hygiene-and-envelope-policy.md) | 错误码卫生 | 106xx 领域码 / 10100 纯入参 / 不批量把裸数据转信封 | Accepted |
| [ADR-019](ADR-019-e2e-ci-gate-and-evidence-update.md) | E2E 进 CI 门禁 | 两套件串行先短后长；「连续 5 次全绿」为 job 级度量 | Accepted（首跑达标证据待回填） |
| [ADR-020](ADR-020-config-watermark-semantics.md) | 配置水位语义 | 水位锚「最近一次成功同步检查」而非「最近装载」，避免空闲单调增长误报 | Accepted |
| [ADR-021](ADR-021-config-cache-no-ttl.md) | 配置缓存无 TTL | 缓存只由装载显式刷新 + 巡检自愈（修复空闲 5 分钟插件链静默消失） | Accepted |
| [ADR-022](ADR-022-single-chain-onion-plugin-model.md) | 插件链单链洋葱模型 | 一条链、终点是转发、去相位；短路/错误/响应体改写语义的根决策 | Accepted（「全局行」等表述被 ADR-023 位置模型取代） |
| [ADR-023](ADR-023-plugin-placement-model.md) | 插件位置模型 | 行 = 定义、位置 = 绑定行；共享段/路由段与覆盖规则、每位置配置 SPI（`ctx.config()`） | Accepted（现行插件模型事实源；改述 ADR-014、取代 ADR-022 的行表述，并补 ADR-007 段规则） |

## 编写流程

1. **何时写**：决策不可逆或跨模块（框架选型、数据模型、执行模型、安全边界、CI/质量门禁、部署约束）时写一篇；常规实现细节不写。一个决策一篇，实播/实测证据写进「背景」。
2. **评审**：先在工单/对话里摆出候选方案与取舍，由用户/负责人裁决；裁决结论（含「都做」「方案 C 直到测试通过」这类原话口径）记入状态行。
3. **编号**：三位数递增（下一个是 ADR-024），文件名 `ADR-NNN-<kebab-case-标题>.md`；**编号与文件名一经分配不改不改名**——代码注释、测试、配置、文档大量以 `ADR-NNN` 代号引用。
4. **不改历史，只加新**：已 Accepted 的 ADR 不回改正文；决策被推翻/改述时新写一篇 ADR，并把旧 ADR 的**状态行**（仅此一处允许改动）更新为 `Superseded by ADR-NNN` / `Amended by ADR-NNN`。先例：ADR-002 → ADR-004（归档取代）、ADR-014/ADR-022 → ADR-023（部分取代/改述）。
5. **登记**：新 ADR 合入时同步更新本索引表与根目录 `CLAUDE.md` 的「文档索引」ADR 段。
6. 模板见 [`TEMPLATE.md`](TEMPLATE.md)。
