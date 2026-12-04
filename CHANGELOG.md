# Changelog

本文件遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式；内容覆盖 S13–S21 各冲刺批次（批次号与契约小节引自 `docs/ui-v2/实施契约.md`）。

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
- **S20-B1** 错误码表自动生成 + 防漂移钉：`ErrorCodeTableTest`（admin test）反射 `ErrorCode` 全部常量 + 正则扫主代码实际引用的 `ApiCode.*`，按码值升序生成 `API_CONTRACT.md` §2.5 错误码表块；默认跑 = 比对（空白归一化），不一致即红，`-Dgateway4j.docgen=true` 重写（契约 §16.3，ADR-018）
- **S20-B1** 信封 ArchUnit 钉：`ApiResponseEnvelopeArchTest` 盘点 93 端点 = 信封 16 / 刻意裸 12 / 待转 65，例外走显式 allowlist（`类#方法` + 一行理由，陈旧 / 空理由即红）；裁决**不批量转**、新端点必须信封（契约 §16.3，ADR-018）
- **S20-B2** 防回归钉三组：`Slf4jProviderContractPinTest`（classpath SLF4J provider 恰 1 个且为 logback）、`ScgConfigKeyFreshnessPinTest` + 运行时 `migrategatewayflux*` property source 断言（SCG 4.3 弃用键）、`DispatchMeteringAttributionPinTest`（分发 placeholder 占位 URI 结构上不可转发、计量归因目标路由）（契约 §16.3）
- **S20-B3** 质量门禁 profile `quality`（默认不激活，普通构建零影响）：SpotBugs threshold Medium / effort Max、PMD errorprone + bestpractices 双集 ruleset、JaCoCo BUNDLE LINE ≥80%（engine 模块 override 到 90%）、CPD minimumTokens 100 且注解不计数；豁免基线冻结于 `config/spotbugs-exclude.xml` 与 `config/pmd-ruleset.xml`（契约 §16.3，ADR-017）
- **S21-F9** E2E 双套件进 CI 门禁：`e2e-regression` job（needs frontend+backend，45min）——gateway 数据面 15 例先跑（纯 HTTP 快速失败）→ 回归 122 例（114 + 8 opt-in visual，webServer 自起 vite）；services postgres:17 / redis:7、per-run 随机密钥（openssl rand 只进进程 env）、admin 先 healthy（Flyway，ADR-012）再 gateway；E1 已脱敏证据 artifact 保留 7 天不提交；「连续 5 次全绿」job 级度量口径入 `docs/RUNBOOK.md` §8（契约 §16.4，ADR-019）
- **S21-F7** `@codemirror/language` 6.13.1 / `@lezer/highlight` 1.2.5 补为前端直接依赖（原经 `codemirror` 传递解析，lock 现值零跳变）（契约 §16.4）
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
- **S20-B1** 错误码卫生：既有 18 个码值一个不动，新码 10610–10617——`IMPORT_PACKAGE_SIGNATURE_DENIED 10610`、`OUTBOUND_BLOCKED` 10100→**10611**、`USER_NOT_FOUND 10612` / `USERNAME_CONFLICT 10613`（原借 10601 / 10605）、`BINDING_NOT_FOUND 10614`、`SNAPSHOT_NOT_FOUND 10615`（原借 10601 前缀）、`PUBLISHED_ROUTE_IMMUTABLE 10616` / `PLUGIN_IDENTITY_CONFLICT 10617`（原借 10605）；纯入参校验归 framework4j `ApiCode.PARAM_ERROR`(10100)、全局插件拒绑归 `BUSINESS_RULE_ERROR`(10106)；抛点迁移 10 处 / 单测断言 7 处 / API_CONTRACT 同步（契约 §16.3，ADR-018）
- **S20-B2** 运维残留清理：三处不生效的 `spring-boot-starter-log4j2` 摘除（实际门面一直是 logback，消除 SLF4J 双 provider 启动告警）；SCG 4.3 弃用键迁 `spring.cloud.gateway.server.webflux.*`（两侧 yml + 3 个 E2E `@DynamicPropertySource`；机制是 SCG 自带 `GatewayServerWebfluxPropertiesMigrationListener` 而非 Boot properties-migrator）；`UpstreamPolicyGuard` 写路径出站阻断统一 `OUTBOUND_BLOCKED 10611`（与回放侧同码，11 处测试钉迁移）（契约 §16.3）
- **S20-B3** 门禁达标：SpotBugs 327→0（`EI_EXPOSE_REP2`/`MS_EXPOSE_REP` 全局 pattern 豁免 + `EI_EXPOSE_REP` 103 条逐类豁免，基线冻结）、PMD 499→0（8 条 rule 关闭逐条理由入 ruleset 头注、隔离边界 NOPMD 精确豁免）、CPD 全模块 0 块（builtins 抽 `PluginBodySupport`、DTO 校验注解 `ignoreAnnotations`）、JaCoCo engine 83.4→**90.0**（全模块 ≥80）；补测 +119 例，测试 1718→**1837**（契约 §16.3，ADR-017）
- **S21-F5** 体验收口：`FcPagination` locale 跟随（zh 文案逐字保留 / en 用 EP 原生包）；4 处承载文字 / 交互的 opacity 弱化改令牌（light/dark ≥4.5:1，纯装饰 4 处保留并注明理由）；`FcYamlEditor` accessible name（locale 运行期重配）+ 暗色 token-only 语法高亮（契约 §16.4）
- **S21-F6** `FcCodeEditor` 可访问名随 locale 重配 + 暗色语法高亮（抽共用 `components-v2/editor/tokenHighlight.ts`，FcYamlEditor 同工厂零退化）；F5 报的「dark 全站 1 serious」定性为扫描夹具伪态（axe 夹具未走应用真实 boot），产品零改动 + 三主题配对 ≥4.5:1 契约钉（契约 §16.4）
- **S21-F7** 导入包签名拒绝按专用码 `10610` 分流（保留 10100 + 文案兼容分支，旧 jar 混跑期）；rollback 测试 +3 RED 先行（契约 §16.4）
- **S21-F9** 固定等待清零：两套 E2E 的 `waitForTimeout` 90→7，仅保留截图冷却 / 429 限流退避 / 负向断言 / opt-in 视觉基线 / 轮询采样五类各带理由的等待；`networkidle` 仅 visual 保留；CI backend job 测试步骤接 `mvn -Pquality` 质量门禁命令（契约 §16.4）
- **S21-F10** E2E 对管理 API 写限流的感知退避：`apiCall` 遇 429/10500 按 `Retry-After` 重试 ≤3 次，向导 / 用户 / SCG 表单提交走 `submitWithRateLimitBackoff`（套件跑快后撞 30/min 写限流的必然碰撞；服务端告知的条件退避，非固定等待）（契约 §16.4）
- **S20-B4** `GET /v1/users` 补契约字段 `role_codes`（新 VO `UserWithRoles`，本页一次 `IN` 联查 `gw_user_role_rel` 恒 2 条 SQL，`role_codes` 恒为数组）；第五轮巡检 R5-3（契约 §16.3 / §16.4）
- **S20-B4** 遗留同码异义再清理 30 处（新码 10618 `CONDITION_NOT_FOUND` / 10619 `ROUTE_REFERENCED` / 10620 `SNAPSHOT_CORRUPTED` / 10621 `ROUTE_VERSION_NOT_FOUND` / 10622 `ENVIRONMENT_NOT_FOUND`）：登录失败 10605→10203、状态与操作冲突→10402、必填缺失→10101、取值非法→10100、业务规则→10106；**10605 只留「配置写失败」10 处**；错误码表生成块刷新，e2e 无按旧码断言（契约 §16.3，ADR-018）
- **S20-B4** `RouteController` 963 行拆 4 类（`RouteController` 597 / `RouteBulkController` 220 / `RouteTransferController` 129 / `RouteDiagnosisController` 137），40 端点 URL 与 `@Auditable` / `@RateLimit` 注解零变化，方法体零重构；ArchUnit allowlist / spotbugs 逐类条目同步（契约 §16.3）
- **S20-B5** 配置缓存一致性巡检：`ConfigService.patrolConsistency()` 5min 比对四缓存与来源计数，漂移 WARN + 全量 reload 自愈（`gateway4j.config.consistency-patrol.*`）；四个配置缓存去掉 `expireAfterWrite(5min)`（ADR-021）（契约 §16.3）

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
- **S20-B3** `RouteDispatcher` 两处真缺陷（**补覆盖率暴露的生产缺陷**，`RouteDispatcherTest.s20b3*` 钉住）：①`ensureBodyCachedIfNeeded` 以 `Mono.map` 返回 null（Reactor 禁止）——带请求体命中 BODY/GROOVY 条件的分发入口一律 NPE，BODY 条件形同虚设 → 改 `doOnNext` 缓存 + `then()`；②`dispatchRecursive` 在 body 缓存订阅前被急切装配，BODY 条件读到的缓存体恒空（生产被 `DispatchRoutingFilter` 预缓存掩盖）→ `Mono.defer` 延迟装配（契约 §16.3）
- **S20-B5** **空闲网关 5 分钟后全局 / 路由级插件与分发条件静默消失**（实播实锤：最后一次 reload +6m21s 请求仍被转发但 LoggingPlugin 零日志、metrics 不增）：四个配置缓存 `expireAfterWrite(5min)` 而 60s 轮询只在指纹变化时 reload，SCG 自己的路由表掩护了症状 → 去 TTL、刷新只由装载显式驱动（契约 §16.3，ADR-021）
- **S21-F8** 第五轮 v2 全页巡检三缺陷（P2×2 + P3×1）：主题弹层 / `html lang` 不随 locale（`index.html` 硬编码 zh-CN 且全仓无写入点）；`/v2/plugins/chain` 路由级新绑定卡「解绑」钮溢出卡缘被转发泳道背景盖住（`flex-wrap` 折行修）；发布成功后徽标仍「草稿」（`onPublish` 补 `loadRouteMeta()`）；顺带 6 处陈旧错误码注释改准（快照 10615 / 已发布 10616）（契约 §16.4）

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
- **S20-B4** `GET /v1/users` 不再随列表透出 BCrypt 密码哈希（旧裸 `Page<User>` 实体无 `@JsonIgnore`；VO 按契约 §7.1 字段集收口，前端无消费方）（契约 §16.3）
