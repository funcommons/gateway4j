<!--
提交前请先阅读 CONTRIBUTING.md；本 PR 会跑 CI 六 job（frontend / backend / guards / security-secrets / security-vuln / e2e-regression）。
-->

## 改动说明

<!-- 做了什么、为什么做；关联 Issue / 需求编号（如有） -->

## 变更类型

- [ ] 功能（feat）
- [ ] 缺陷修复（fix）
- [ ] 重构（refactor，无行为变化）
- [ ] 文档（docs）
- [ ] 构建 / CI（build / ci）
- [ ] 测试（test）

## 测试证据

<!-- 实际执行过的命令与结果：前端 vitest / 后端 mvn -Pquality 四门禁 / E2E 两套件；UI 改动请附截图 -->

## 门禁清单

- [ ] 前端：`npm run test` / `npm run lint` / `npm run type-check` 通过
- [ ] 后端：`mvn -q -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check` 通过
- [ ] E2E：数据面 + 全量回归套件通过（涉及网关/管理面行为时）
- [ ] 护栏：`scripts/check-*.mjs` 三个脚本通过（涉及契约 / 权限码 / 写端点时）
- [ ] 无新增 SpotBugs / PMD 豁免；如有，已在 `config/` 附理由并冻结基线

## 文档影响

- [ ] 涉及端点 / 配置 / 迁移 / 指标 / 页面的改动已同步对应文档（API 契约 / 配置参考 / RUNBOOK / ui README）
- [ ] 架构级决策已立 ADR（`docs/adr/TEMPLATE.md`）
- [ ] `CHANGELOG.md` 已记入 [Unreleased]
- [ ] 无文档影响

## 兼容性与回滚

<!-- 数据库迁移、配置键、API 兼容性、错误码变更、回滚方式（如适用） -->

## 安全自查

- [ ] 未引入新密钥 / 凭证入库（gitleaks 将扫全历史）
- [ ] 写端点已考虑幂等与限流；出站地址守卫 / 沙箱边界未被绕过
