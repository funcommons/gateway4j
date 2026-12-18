# 安全政策（SECURITY）

## 支持版本

gateway4j 尚未发布正式版本（根 POM 为 `1.0-SNAPSHOT`，无 git tag）。安全修复只面向 `main` 分支最新提交：

| 版本 / 分支 | 支持状态 |
|---|---|
| `main`（最新提交） | ✅ 支持，安全修复在此进行 |
| 历史提交 / 本地旧构建 | ❌ 不支持，请更新到 `main` |

## 报告漏洞

**请勿通过公开 Issue / PR / 社交媒体披露安全漏洞。**

<!-- TODO(security-contact): 漏洞报告渠道待维护者填写（邮箱 / 工单系统 / 安全表单）。当前占位：暂通过仓库维护者私下联系，联系方式待维护者填写。 -->

当前报告渠道：**暂通过仓库维护者私下联系，占位待补：联系方式待维护者填写**。在专用渠道建立之前，可通过 GitHub 上仓库维护者（justin）的私下联系方式报告。

报告时请尽量包含：

- 漏洞类型与影响面（管理面 9301 / 数据面 9300 / 前端 / 插件机制）
- 复现步骤或 PoC（脱敏，不要附带真实密钥与生产数据）
- 影响的提交哈希（`git rev-parse HEAD`）
- 可行的缓解建议（如有）

响应时限（确认 / 修复 / 披露窗口）由维护者确认后在此补充——当前未承诺具体 SLA，不要据此安排披露时间。

## 安全边界

| 边界 | 机制 | 决策记录 |
|---|---|---|
| 管理面认证 | JWT（framework4j-accesstoken）+ YML 单管理员账密（`GATEWAY4J_ADMIN_USERNAME/PASSWORD`，支持 BCrypt）；无 RBAC 用户表 | — |
| Groovy 插件沙箱 | 编译期双层裁判：import 白名单 + 危险构造拒绝（`System.exit` / 文件 / 网络 / 反射 / binding 等），`validate-groovy` 与运行期同一裁判 | [ADR-009](docs/adr/ADR-009-groovy-sandbox-boundary.md) |
| JAR 插件隔离 | 独立 ClassLoader，父加载器包白名单，禁止引擎类路径混入 | [ADR-003](docs/adr/ADR-003-jar-plugin-classloader.md) |
| 出站地址守卫 | 三处拦截：数据面转发（502）、管理面写路径、回放/上游探测；缺省黑名单含 link-local 与云元数据段 | [ADR-008](docs/adr/ADR-008-outbound-address-guard.md) |
| OpenAPI 签名 | HMAC 签名绑定请求体（`CachedBodyRequestWrapper` 预读，防 body 篡改/重放） | [ADR-010](docs/adr/ADR-010-open-api-signature-body-binding.md) |
| 启动密钥守卫 | `StartupSecretGuard` 在宽松环境外检测默认/缺失密钥，EnvironmentPostProcessor 级拒启（fail-fast） | [ADR-011](docs/adr/ADR-011-startup-secret-fail-fast.md) |
| 导入包安全 | 严格校验（2MB / 未知字段拒收 / 深度 ≤5 / 总数 ≤200）+ 可选 HMAC 包签名（配置即强制） | [ADR-006](docs/adr/ADR-006-import-package-strict-validation-snake-case.md) |
| 写端点限流 | 注解 + yml path-patterns 双钉限流；回滚端点 2/min/IP | [ADR-005](docs/adr/ADR-005-write-endpoint-rate-limit-dual-pin.md) |
| 回滚安全 | 快照回滚 dry-run + `confirm_snapshot_id` 显式确认 | [ADR-007](docs/adr/ADR-007-rollback-safety-dry-run-confirm.md) |
| 证据脱敏 | E2E 证据写入侧逐行脱敏 + gitleaks 全历史扫描 | [ADR-013](docs/adr/ADR-013-e2e-evidence-policy-and-redaction.md) |

密钥清单、轮换步骤与单 key 全量登出语义见 [docs/operations/secret-rotation.md](docs/operations/secret-rotation.md)；部署安全基线（环境变量注入、`.env` 不入库、密钥 fail-fast）见 [docs/operations/runbook.md](docs/operations/runbook.md) 与 [docs/reference/configuration.md](docs/reference/configuration.md)。

## 供应链与 CI 安全门禁

- `security-secrets` job：gitleaks 全历史扫描（ADR-013 的证据路径按 allowlist 显式放行）
- `security-vuln` job：trivy fs 依赖漏洞扫描；豁免清单 `.trivyignore.yaml` 只针对漏洞、须附过期时间与理由，**不构成许可证豁免**
- 依赖版本集中在根 `pom.xml` 与 `gateway4j-admin-ui/package.json`，升级须过全量测试与两个安全 job

## 披露政策

- 报告经确认后，维护者将评估影响并发布修复；修复在 `CHANGELOG.md` 的 `Security` 小节记录
- 协调披露：在修复发布前，请勿公开细节；修复发布后欢迎公开技术细节，我们会致谢（如你愿意署名；署名方式在沟通时确认）
- 对已披露的第三方组件漏洞，以 trivy 扫描 + 依赖升级处理，不单独发安全公告
