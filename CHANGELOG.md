# Changelog

本文件遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式；内容覆盖 S13–S19 各冲刺批次（批次号与契约小节引自 `docs/ui-v2/实施契约.md`）。

## 版本策略（建议，未执行）

- 当前根 POM 版本为 `1.0-SNAPSHOT`。建议 **S22（文档重构）收官后打 `v1.0.0`** 作为首个正式版——本文件当前全部计入 `[Unreleased]`。
- 之后的演进遵循**语义化版本**：
  - **major**：破坏性变更——错误码语义变更、不可逆数据库迁移、配置键删除 / 改名、API 契约不兼容；
  - **minor**：新能力——新端点、新插件、新配置键、新诊断接口；
  - **patch**：缺陷修复与安全加固。
- 打 tag 的时机与版本号由维护者裁决，本文件只给建议、不代为执行。

## [Unreleased]

### Added

- **S13** 路由读写模型补 SCG 三件套：`GET /v1/routes/{id}` 与列表树返回 `predicates/filters/metadata`，`PATCH` 支持且提供 predicates 时 `Path=` 为 path 唯一真相源（契约 §11）
- **S13** SCG 诊断能力三接口：`GET /v1/routes/scg-capabilities`、`POST /v1/routes/scg-validate`、`POST /v1/routes/scg-shadow-check`，列表 / 详情带 `shadow_warnings` 遮蔽预警（契约 §11）
- **S13** 路由模拟器重写：逐谓词真值表、转发预览（`forward_preview`）、候选草稿、无 Path 路由支持（契约 §11）
- **S13** 类型化谓词 / 过滤器行编辑器：41 条 SCG 中文目录 + 参数位编辑 + 即时校验，保留原始定义串逃生口（契约 §11）
- **S13** 调试台「试一试」：只预测模式 + 新建页 / 详情 / 列表三处入口 + 复制 cURL（契约 §11）
- **S13** 新建页增强：路由模板、粘贴 SCG YAML、「创建并发布」、遮蔽提示、成功结果卡（契约 §11）
- **S13** 插件配置编辑器「表单 ⇄ JSON」双模式（命中内置 schema 缺省表单）（契约 §11）
- **S13** 分发路由可发现入口：列表页 / ⌘K / 新建页三处次级入口 + 向导分发模板带首分支表单（契约 §11）
- **S14** 插件链作用域隔离视图：全局 / 路由级分视图、路由卡「解绑」、选择器四态、市场拆安装钮（契约 §12）
- **S14** 实时拓扑新增「插件链（全局）」节点与路由节点「路由插件」行（契约 §12）
- **S14** 数据面默认上游超时：连接 5s / 响应 30s，路由 metadata `connect-timeout` / `response-timeout` 可覆盖（契约 §12）
- **S15** 发布前检查「探测上游」：`POST /v1/routes/{id}/upstream-probe` 按需探测草稿 / 离线路由上游可达性（契约 §13）
- **S16** 监控 SSE `metrics` 事件带 `degraded` / `reason`，大盘降级横幅（契约 §14）
- **S16** 导入预检新增 `published_conflicts`（已发布同名冲突提示级信息）（契约 §14）
- **S17** 分发路由流量归因：traffic-summary 的 DISPATCH 行 `hits` = 子路由之和并带 `aggregated:true`（契约 §15）
- **S18** 导入页新增「快照与回滚」tab：快照创建、按 id 预览（差异三栏着色）、输入完整快照 id 的危险确认（契约 §16.1）
- **S18** 导入包可选 HMAC 签名：`X-Package-Signature: sha256=<hex>`，`gateway4j.import.signing-key` 配置即强制（契约 §16.1）
- **S18** CI 安全 job：`security-secrets`（gitleaks 全历史）+ `security-vuln`（trivy fs），见 ADR-016（契约 §16.1）
- **S19** 部署资产：`Dockerfile` ×2（分层 / 非 root / healthcheck）、`deploy/docker-compose.yml`（gateway `depends_on` admin service_healthy）、`.env.example`、prometheus 配置（契约 §16.2）
- **S19** `scripts/deploy-smoke.sh` 全新库部署冒烟（含 `--mode=order-check` 部署顺序反例断言）（契约 §16.2）
- **S19** 压测与 soak 脚本：wrk 三场景（直通 / 插件链 / 分发）+ 2 小时 soak，`docs/PERF.md` 骨架（契约 §16.2）
- **S19** 告警规则 `docs/alerts/`（经 promtool 校验）+ `docs/RUNBOOK.md`（契约 §16.2）
- **S19** 密钥外部化：两侧 yml 全量 `${GATEWAY4J_*}` env 占位，名字与 compose 逐键对齐（契约 §16.2）
- **S22**（进行中）文档重构起步：`CHANGELOG.md` 建账、ADR-004…ADR-016 十三篇决策记录（`docs/adr/`）（契约 §16）

### Changed

- **S13** 路由生命周期连带 / 级联：复制连带谓词 / 过滤器 / metadata，删除级联（谓词 / 过滤器 / 画布），路由包与回滚快照携带 SCG 行（契约 §11）
- **S13** 健康探测 HEAD 非 2xx/3xx 兜底 GET、以 GET 为准（HEAD 405 / GET 200 的上游不再误判不可达）（契约 §11）
- **S13** 监控接口降级显式：`topology` / `traffic-summary` / `timeseries` / `sync-status` 等响应恒带 `degraded` 与 `degraded_reason`（契约 §11）
- **S13** 审计操作人归因：actor 由请求头 `X-User-Id` 改为 `TokenContext` 惰性求值，伪造头无效（契约 §11）
- **S14** 基础设施瞬时异常映射 200 + 10001（Redis / PG 超时不再回 HTTP 500），前端瞬时重试铺到首屏加载器（契约 §12）
- **S14** 上游不可达回 502、上游读超时回 504（原为 Boot 默认 500 错误页）（契约 §12）
- **S15** `PrematureCloseException` 口径 504 → 502「上游连接提前关闭」（对齐 nginx）（契约 §13）
- **S15** `plugin-chain` 路由段排除 GLOBAL 行（对齐引擎口径，全局位仍恰一次）（契约 §13）
- **S15/S16** 测试基建：admin-boot 与 gateway-boot 共享 Testcontainers 容器（单例 PG/Redis、每类独立库与 Redis db），每轮业务容器 20+ → 4；E2E 套件自清理（globalTeardown 按 `e2e_` 前缀清路由 / 快照 / 软删插件行，跑后零手工清理）（契约 §13/§14）
- **S16** `sortOrder` 校验统一 `@Min(0)`（POST 与 PATCH / batch 口径一致）（契约 §14）
- **S16** E2E 报告入库策略：只入 `results.json` 与 txt 证据，截图不入库（见 ADR-013）（契约 §14）
- **S17** 调试台默认「只预测」；真实回放需显式切换 + 一次性确认 + 目标路由必选（契约 §15）
- **S17** 监控口径与可读性：「错误数」徽标改名「异常路由」+ tooltip、慢路由无样本不画条、dark 次级对比度加档、拓扑 / 画布进页 fit、实时事件同质聚合（契约 §15）

### Fixed

- **S13** `Query=` 路由级谓词恒不匹配（支持类 `findIncompleteArgument` 比 SCG 严）（契约 §11）
- **S13** 内置绑定器缺 `KeyValueConverter` 致 `AddRequestHeadersIfNotPresent=` 假 INVALID（契约 §11）
- **S13** 回滚端点全表 DELETE 被 MyBatis-Plus `BlockAttackInnerInterceptor` 拦截（六个 `deleteAllHard` 修复，真库冒烟钉住）（契约 §11）
- **S13** `updateById` 不写 null 列：PATCH 去 `Path=` 后 path 残留旧值（`LambdaUpdateWrapper` 定向置空 + 真库冒烟）（契约 §11）
- **S13** 前端既有缺陷三件：`PluginDynamicForm` 死循环、无 enum 字符串数组字段打不进字、编辑器「取消」绕过脏离开守卫（契约 §11）
- **S14** 绑定到 GLOBAL 行的插件对命中路由双跑：引擎排除 GLOBAL 行 + 管理端拒绑（10605）+ 模拟器同口径（契约 §12）
- **S15** ⌘K 本地动作被服务端搜索阻塞（`cmd-loading` 排在 v-if 链首短路整段 listbox）（契约 §13）
- **S15** `auth.refresh()` 死代码清理（拦截器刷新走模块级回调，action 零调用方）（契约 §13）
- **S16** 导入 OVERWRITE 命中已发布路由由「原地改配置并静默打回 DRAFT（静默下线）」改为拒绝，预检提示先下线（契约 §14）
- **S17** 失败请求计量：错误路径 status 取缺省 200 被记进 2xx 桶 → `FORWARD_STATUS_KEY` 单一来源 + 快照 `errors_5xx` 拆分（契约 §15）
- **S17** 无匹配路由 404 统一信封 `40400「无匹配路由」`（原 Spring 原文错误页）（契约 §15）
- **S17** 分发错误语义：无分支命中 404/40401、分支目标未注册 502/50202 点名目标（原被兜底误报 502「上游连接提前关闭」）（契约 §15）
- **S17** 发布页生效条件竞态（precheck 不等影响面加载）、路由选择器不含子路由、详情链路停用插件灰显、草稿详情不再显「已生效」（契约 §15）
- **S18** 插件 PATCH 静默重置 status / config（`@Builder.Default` 缺省值绕过 MP null-skip）→ 部分更新语义，全空 PATCH 明确 10100（契约 §16.1）
- **S18-E2** 网关数据面 E2E 套件自身缺陷：`publishAboveBaseline` 的 config_version 时代假设致 publish/offline 乒乓、`key-auth` 等 fixture 跨会话泄漏（契约 §16.1）

### Security

- **S18-B1** Groovy 沙箱逃逸修复 4 处 + 边界测试钉死（`System.exit` / `new File` / `Socket` / `Runtime.exec` / `Class.forName` / 反射 / `Thread` / 脚本引擎 / binding）；`validate-groovy` 改走同一沙箱编译裁判（原裸 parse 对逃逸样本误报 `is_valid:true`）（契约 §16.1，ADR-009）
- **S18-B2** 出站地址守卫三处：数据面 `OutboundGuardFilter`（502/50203）、管理面写路径（10100）、回放与探测查目标路由上游；缺省黑名单 = link-local 与云元数据段、私网 / 回环放行（契约 §16.1，ADR-008）
- **S18-B3** 写端点限流真生效：yml `path-patterns` 收口 8 条 + `default-limit` 600 + ArchUnit / Coverage 双层测试钉（实播第 31 次 429/10500；回滚 2/min/IP）（契约 §16.1，ADR-005）
- **S18-B4** 导入包严格校验（2MB / 未知字段拒收 / 名称路径上游正则 / 深度 ≤5 / 总数 ≤200）+ 可选 HMAC 签名（配置即强制）；解析器跟随全局 snake_case（契约 §16.1，ADR-006）
- **S18-B5** 回滚安全：`dry_run` 只读预览 + `confirm_snapshot_id` 服务层强制 + 2/min/IP + 审计带快照 id（契约 §16.1，ADR-007）
- **S18-B8** 依赖漏洞基线清零：Maven 14 包（netty / tomcat / jackson / postgresql / SCG / bcprov / guava 等）+ npm（axios 1.20.0 / vue 3.5.42 等），`trivy fs` rc=0（契约 §16.1）
- **S18-B9** open-api 签名绑定 body：`CachedBodyRequestWrapper` 预读缓解 framework4j-signature 1.10.1 空内容 md5 缺口（真实 body 签名 200 / 篡改 body 401 / 空 body md5 签名 401）（契约 §16.1，ADR-010）
- **S18-E1** E2E 证据 token 脱敏：`redact.ts` 写入侧逐行脱敏 + teardown 兜底清扫（终局 113 个 txt/json 零 JWT）+ `.gitleaks.toml` 历史路径放行（契约 §16.1，ADR-013）
- **S19-B1** 密钥外部化 + 启动 fail-fast：`StartupSecretGuard`（EnvironmentPostProcessor 级拒启、宽松环境集合、防漂移测试钉；实播 `GATEWAY4J_ENV=prod` 点名 6/4 键 exit 1 零端口监听）；独立三态开关 `gateway4j.security.startup-check` 与路由环境解耦（契约 §16.2，ADR-011）
