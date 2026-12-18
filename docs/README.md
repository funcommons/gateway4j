# 文档索引（docs/README.md）

本目录是 gateway4j 的全部活文档。**每份文档只有一个权威版本**——修改事实（端点 / 配置 / 迁移 / 指标 / 页面）时同步对应文档；文档与代码冲突时以代码为准并立即修文档。根入口见 [README.md](../README.md)。

## 目录结构

```text
docs/
├── README.md                    # 本索引
├── getting-started/quickstart.md        # 5 分钟启动
├── product/prd.md                       # 产品需求文档（PRD）
├── architecture/                        # 架构
│   ├── overview.md                      # 当前态一页架构总览
│   ├── technical-design.md              # 技术方案（概要 + 详细设计）
│   ├── database.md                      # 数据库设计（DBD）
│   └── repository-structure.md          # 仓库与模块结构
├── reference/                           # 参考
│   ├── api-contract.md                  # API 契约（+ OpenAPI /v1/api-docs）
│   ├── configuration.md                 # 配置参考（环境变量 / yml）
│   └── plugin-development.md            # 插件开发指南（SPI / 沙箱 / 位置模型）
├── operations/                          # 运维
│   ├── runbook.md                       # 运维手册
│   ├── ci.md                            # CI 结构与本地等价跑法
│   ├── secret-rotation.md               # 密钥轮换
│   ├── performance.md                   # 性能基线（压测口径）
│   ├── visual-regression.md             # 视觉回归说明
│   └── alerts/                          # 告警规则（README + gateway4j-alerts.yml）
├── testing/README.md                    # 测试策略 / 命令 / 门禁 / 证据规范
├── ui/README.md                         # 管理台 v2 前端事实源（路由 / 导航 / 鉴权）
├── adr/                                 # 架构决策记录 ADR-001–023（原路径原文件名）
│   ├── README.md                        # ADR 索引与状态词表
│   └── TEMPLATE.md                      # 新 ADR 模板
├── glossary.md                          # 术语表
└── archive/ui-v2/                       # UI v2 历史方案 / 实施契约 / 巡检（只读历史）
```

## 按角色阅读路径

**新用户 / 评估者**：根 [README](../README.md) → [getting-started/quickstart.md](getting-started/quickstart.md) → 登录管理台走一遍拓扑 / 插件 / 监控 → [product/prd.md](product/prd.md) 了解产品边界 → [architecture/overview.md](architecture/overview.md)。

**开发者**：[CONTRIBUTING.md](../CONTRIBUTING.md) → [architecture/repository-structure.md](architecture/repository-structure.md) → [architecture/technical-design.md](architecture/technical-design.md) → [reference/api-contract.md](reference/api-contract.md) + [reference/configuration.md](reference/configuration.md) → 改代码前查 [adr/README.md](adr/README.md) 相关决策 → [testing/README.md](testing/README.md) 跑门禁。

**运维 / 值班**：[operations/runbook.md](operations/runbook.md)（部署顺序 / 升级 / 回滚 / 排障）→ [operations/alerts/README.md](operations/alerts/README.md)（告警逐条解释）→ [operations/secret-rotation.md](operations/secret-rotation.md)（密钥轮换）→ [operations/ci.md](operations/ci.md)（CI 红绿判定）。

**插件作者**：[reference/plugin-development.md](reference/plugin-development.md)（SPI / PluginContext / 沙箱 / 位置模型）→ [adr/ADR-022](adr/ADR-022-single-chain-onion-plugin-model.md) 与 [adr/ADR-023](adr/ADR-023-plugin-placement-model.md)（执行与覆盖语义）→ 应用内「插件管理」页的内联配置指南（`gateway4j-admin-ui/src/docs/plugins/`）。

## 权威文档表

| 文档 | 用途 | 状态 |
|---|---|---|
| [product/prd.md](product/prd.md) | 产品定位、功能需求、NFR、验收口径 | 现行（V1.3.0，2026-12-18 治理修订） |
| [architecture/overview.md](architecture/overview.md) | 当前态一页架构（上下文 / 容器 / 端口 / 配置链路） | 现行 |
| [architecture/technical-design.md](architecture/technical-design.md) | 技术方案：模块、核心设计、安全与性能 | 现行（V1.1 治理修订） |
| [architecture/database.md](architecture/database.md) | 数据库设计：表、索引、字典、迁移说明 | 现行（对齐 V1.0.0/V1.1.0 压扁迁移） |
| [architecture/repository-structure.md](architecture/repository-structure.md) | 模块划分、目录、构建命令 | 现行 |
| [reference/api-contract.md](reference/api-contract.md) | API 契约：信封、错误码、端点、字段 | 现行（实现状态以 OpenAPI + 控制器为准） |
| [reference/configuration.md](reference/configuration.md) | 环境变量 / 配置项唯一参考 | 现行 |
| [reference/plugin-development.md](reference/plugin-development.md) | 插件 SPI、沙箱边界、位置模型、测试清单 | 现行 |
| [operations/runbook.md](operations/runbook.md) | 部署顺序、升级、回滚、备份、排障 | 现行 |
| [operations/ci.md](operations/ci.md) | CI 六 job、护栏脚本、本地等价跑法 | 现行 |
| [operations/secret-rotation.md](operations/secret-rotation.md) | 密钥清单与轮换步骤 | 现行 |
| [operations/performance.md](operations/performance.md) | 压测口径与性能基线 | 现行（基线数据待压测回填） |
| [operations/visual-regression.md](operations/visual-regression.md) | 视觉回归套件与基线管理 | 现行（基线待按 v2 页面重生成） |
| [operations/alerts/](operations/alerts/README.md) | 7 条告警规则逐条说明与指标事实源 | 现行 |
| [testing/README.md](testing/README.md) | 测试分层、命令、门禁阈值、证据规范 | 现行 |
| [ui/README.md](ui/README.md) | 管理台 v2 事实源：路由表、导航、鉴权、页面 | 现行 |
| [adr/README.md](adr/README.md) | 23 篇 ADR 索引、状态词表、决策流程 | 现行 |
| [glossary.md](glossary.md) | 路由 / 插件 / 配置同步域术语 | 现行 |
| [archive/ui-v2/](archive/ui-v2/) | UI v2 重构方案、实施契约、巡检记录 | 历史（只读，不作现状依据） |
| [../deploy/README.md](../deploy/README.md) | Dockerfile / compose / env / 冒烟入口 | 现行 |
| [../scripts/README.md](../scripts/README.md) | 护栏与压测脚本清单 | 现行 |

> 状态词表：**现行** = 与代码对齐、可作操作依据；**草稿** = 内容待补全；**历史** = 只读归档，禁止作为现状引用。文档头部应注明最后核对日期。

## 文档纪律

- 文件名小写 kebab-case；根治理文件（README / CHANGELOG / LICENSE / CONTRIBUTING / SECURITY / CLAUDE）保持惯例大写
- ADR 沿用 `docs/adr/ADR-NNN-<kebab-title>.md`，编号递增不复用；只追加修订状态，不删除历史（纪律见 [adr/README.md](adr/README.md)）
- 唯一事实源原则：错误码与端点只写 API 契约、配置只写配置参考、指标与告警只写 alerts、页面结构只写 ui/README——其他文档链接过去，不复制正文
- 应用内文档（`gateway4j-admin-ui/src/docs/**`、SDK README）由前端运行时/测试加载，**禁止移动或改名**

## 国标（GB）与 CMMI 裁剪说明

本项目按「活文档 + 模板 + 记录」裁剪 GB/T 8567-2006、GB/T 9385-2008、GB/T 8566 / ISO/IEC 12207 与 CMMI for Development v2.0 的文档要求，**不新造同名重型文档**，映射如下：

| 标准文档类别 | 本项目对应 |
|---|---|
| 软件需求规格说明（SRS / GB 9385） | 裁剪版 [product/prd.md](product/prd.md)（产品级需求 + 验收口径，接口细节只留链接） |
| 概要设计 + 详细设计说明 | 合并于 [architecture/technical-design.md](architecture/technical-design.md)（C4 / 模块 / 核心设计 + ADR 承载决策细节） |
| 数据库设计说明（DBD） | [architecture/database.md](architecture/database.md) |
| 接口需求 / 接口设计说明（IRS / IDD） | 合并于 [reference/api-contract.md](reference/api-contract.md)（插件 SPI 以 [reference/plugin-development.md](reference/plugin-development.md) 为准，不单列 IRS） |
| 软件测试计划 / 测试说明 | 合并于 [testing/README.md](testing/README.md)（策略 / 命令 / 门禁）；用例即自动化资产（单测 + Playwright specs），不另抄用例手册 |
| 运维手册 / 用户操作说明 | [operations/runbook.md](operations/runbook.md)（运维）；任务式操作说明并入 [ui/README.md](ui/README.md) 与应用内联引导 |
| 安装 / 部署说明 | [getting-started/quickstart.md](getting-started/quickstart.md)（开发/试用）+ RUNBOOK（生产），不单列安装手册 |
| 安全 / 保密说明 | 根 [SECURITY.md](../SECURITY.md) + [operations/secret-rotation.md](operations/secret-rotation.md) + 安全类 ADR |
| 软件版本说明 | [../CHANGELOG.md](../CHANGELOG.md)（Keep a Changelog） |

**显式裁剪（不设对应文档）及理由**：项目开发计划 / 项目开发总结报告（同仓持续交付，无独立项目周期，以 CHANGELOG + PR 记录承载）；软件配置管理计划（SCMP，CM 语义由 Git 分支 + CHANGELOG + Flyway + ADR-007/012 承载）；软件质量保证计划（SQAP，质量目标与门禁由 `mvn -Pquality` 四门禁 + CI 六 job + [testing/README.md](testing/README.md) 承载，豁免纪律冻结于 `config/`）；可行性研究报告（已立项，背景与选型见 PRD §2 与 [ADR-001](adr/ADR-001-spring-cloud-gateway-as-base.md)）；培训教材（以 quickstart / CONTRIBUTING / 插件指南承担 onboarding）。若需对外交付审计，按发布时点对上述活文档做快照归档即可。
