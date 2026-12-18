# Changelog

本文件遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/) 格式；内容覆盖 S13–S29 各冲刺批次（批次号与契约小节引自 `docs/archive/ui-v2/实施契约.md`，历史归档）。

## 版本策略（建议，未执行）

- 当前根 POM 版本为 `1.0-SNAPSHOT`。建议 **S22（文档重构）收官后打 `v1.0.0`** 作为首个正式版——本文件当前全部计入 `[Unreleased]`。
- 之后的演进遵循**语义化版本**：
  - **major**：破坏性变更——错误码语义变更、不可逆数据库迁移、配置键删除 / 改名、API 契约不兼容；
  - **minor**：新能力——新端点、新插件、新配置键、新诊断接口；
  - **patch**：缺陷修复与安全加固。
- 打 tag 的时机与版本号由维护者裁决，本文件只给建议、不代为执行。

## [Unreleased]

### Added

- **文档治理（批次 1）** 项目门面与治理文档落地：根 `README.md`、`LICENSE`（MIT）、`CONTRIBUTING.md`、`SECURITY.md`、`docs/README.md` 总索引（含国标/CMMI 裁剪说明）；新增 quickstart、配置参考、插件开发指南、测试指南、术语表、管理台 v2 事实源（docs/ui）、ADR 索引与模板、deploy/scripts README、`.github/` PR / Issue 模板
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
- **S23-B3** `1e9a2eb` 缓存插件安全护栏五键：`methods`（缺省只 `GET`）、`statusCodes`（缺省只 `200`）、`keyHeaders`（缺省 `["Authorization","Cookie"]`——有则参与、无则不计，匿名共享、带凭据隔离）、`respectCacheHeaders`（缺省 `true`：带 `Set-Cookie` 或 `Cache-Control: no-store/no-cache/private` 不缓存）、`maxEntries`（本地条目上限，缺省 10000）——缓存自本批起才真正写入条目，启用前须把 cache 排到鉴权插件之后（契约 §16.6 目标模型 9）
- **S23-B4a** `3b6ce65` 内置插件运行态目录条目增 `stages`（由 `phase()` 推导 `["PRE"]`/`["POST"]`/`["PRE","POST"]`；Redis `gateway4j:plugin:runtime` 条目契约扩展，`phase` 保留）（契约 §16.6）
- **S24-B2b** `bb1276f`（评审修复 `edb4c13`） 共享段五端点：`GET /v1/plugins/global-chain`（含 DISABLED 定义，位置 sort 升序，项带 `binding_id` / `effective_config` / `stages`）、`POST`（放置，已在段 → 10402 / 定义不存在 → 10608）、`PUT /{bindingId}`（更新覆盖配置 / 段内顺序）、`DELETE /{bindingId}`（移出，不动定义）、`PUT /global-chain/sort`（binding_ids 全量提交）；写端点 ADR-005 双钉限流 + 审计 + 恰好一条 `GLOBAL_PLUGIN` 事件（排序全跳过零变化不发事件）（契约 §16.7）
- **S24-B2a** `b608aaa` 插件行派生位置字段 `in_shared_chain`（共享段是否有位置）与 `route_count`（路由段位置数，不含悬空），列表新增 `placement=SHARED/ROUTE/NONE` 过滤（其它值 → 10100）
- **S24-B3** `e744688`（评审补测 `8e91fa2`，收口 `50bd16f`） `GET /v1/routes/{id}/plugins` 行新增 `effective_config`（落地面在 B2b `bb1276f`）；`GET /v1/routes/{id}/plugin-chain` 新增顶层 `overridden` 与行内 `effective_config`；模拟链路 `POST /v1/monitor/route-simulate` 项带 `binding_id` / `binding_config` / `effective_config`（路由段项另有 `bound_route_id` / `bound_route_name`）+ 顶层 `overridden`；快照版本 1.2 新增顶层 `sharedChain`（包体内部 camelCase 格式；dry-run 响应字段 `shared_chain`）（契约 §16.7）
- **S24-B4/B5** `bbe25f9` / `1dc66fd`（评审修复 `4cf585c`）28 个内置插件全部改为执行期按位置取配置：`PluginConfigs` 解析缓存助手（有界 LRU、解析失败退定义配置并只告警一次）；资源类插件按生效配置串各建一份资源（`BoundedResourcePool` 有界池：cache 条目键带配置哈希、rate-limiter 桶键带 limit/period、circuit-breaker 注册表键带配置哈希、oauth2 / dingtalk WebClient、kafka 生产者、ES 日志管道），定义变更全部关闭懒重建；sentinel 规则只取定义配置；只实现旧签名的第三方 JAR / Groovy 插件继续拿定义配置（位置覆盖对它们不生效）（契约 §16.7）
- **S24-B1** `1bfa014` 插件 SPI 新重载 `GatewayPlugin.execute(PluginContext, PluginChain)`（default 落回旧签名，第三方 JAR / Groovy 插件不改即兼容）+ `PluginContext.config()`（当前链位置的生效配置）与 `withConfig` 不可变视图——内置插件自 B4/B5 起改为执行期经它取配置（契约 §16.7）
- **S25-F2** `085cdcc` / `18fe71f`（排版微调 `ab40544`） 拓扑总览**原地管理路由段插件**：单击路由节点 → 选中并在右列顶部出侧栏（不遮罩、不挤占画布）——共享段只读（停用置灰置尾、被本路由覆盖的位置标出）、路由段可改（添加 / 启用 / 解绑 / ↑↓ / 位置配置，请求体与链页逐项一致）、切换路由、「在插件链页打开」；每次写操作后拓扑重拉，节点上的插件行即时刷新；面板对共享段零写操作（段隔离不变，ADR-023）。链页的位置配置弹窗与插件选择器抽成共用组件（`PlacementConfigDialog` / `PluginPickerDialog` / `useDefinitionRow`），链页行为零变化。链页新增深链 `/v2/plugins/chain?scope=route&route=<id>` 直达某条路由的路由视图（契约 §16.8）
- **S26-F2** `ef2f916` 新页「路由拓扑」`/v2/routes/topology`（路由名 `V2RouteTopology`，权限 `route:read`）：拓扑总览的地图去掉全部指标与健康数据（无 KPI 四卡、无节点 QPS / P95、无上游可达状态点与延迟、无右列待处理 / 实时事件 / 上游健康与数据来源徽章——不调用 traffic-summary 与审计接口），只留结构（客户端 → 网关 → 插件链（共享段）→ 路由）与路由匹配路径（来自 `listRoutes()` 配置，不来自流量）；交互沿用 S25-F2b——单击路由节点右列（336px）出侧栏管理该路由的路由段插件、双击 / Enter 进详情、空格 = 单击、链节点去链页，另加路由生命周期角标（草稿 / 离线 / 变更中，草稿与离线降饱和）；地图占满整行、选中后变两列并重新量宽缩放。侧边栏「路由」组排「路由列表」之后、⌘K 可搜到；后端零改动（`GET /v1/monitor/topology` 与 `GET /v1/routes` 都只校验登录，只有路由权限也能用）（契约 §16.9）
- **S26-F3** `6c8ccac`（含独立评审 S26-FV3 修复） 路由拓扑地图**缩放平移 + 页面壳**：`TopologyGraph` 可选 `panZoom`（缺省 false，总览零变化）——进页「适应」（比例上限 1）、右下角工具条 `topo-zoom-*`（每步 ×1.25、20%–400%）、`Ctrl/⌘ + 滚轮` 以光标为中心缩放、拖空白平移（限位：两轴可见交集 ≥ 120px、小轴居中；resize 回适应）；**平移只从空白背景起拖**（节点起拖超 4px 不平移且不触发选中）；`useTopologyLayout` 新增 `origin:'gateway'`（起点只留「网关集群」，网关 → 每根路由一条合成边、标签 = 配置 path）与 `compact`（路由节点高 52、行距 92）；路由拓扑页卡片高度用满（偏移实测）、固定两列（地图 + 336px 右栏常驻、未选中占位态）、选中态 `{kind:'route'|'gateway'|null}` 且**不再引起地图重新缩放**；节点计数口径改「接口节点数 + 1」（契约 §16.9）
- **S26-F4** `c11df1a`（接线 `036dc02`，与 S27-W1 同提交） 「插件链（共享段）」右栏配置面板 `SharedChainPanel`（自包含取数）：定义总开关 / 位置配置 / 移出共享段 / ↑↓ 排序 / 添加，请求体与链页共享段泳道逐项一致；**只做共享段写操作**（源码扫描 + 运行时哨兵）、无 `plugin` 编辑权限只读；接线进路由拓扑页右栏——单击「网关集群」出面板、占位态入口 `rt-open-shared`、共享段 ↔ 路由直接切换、Esc 清选中、`changed` 重拉拓扑（契约 §16.9）
- **S27-P1** `4af3cdc`（类型修正 `27396b6`） 拓扑布局存储层（本机实现）`createTopologyLayoutStore`：load / save / patch / reset，版本化 `{v:1, positions}`，localStorage 异常降级仅内存（契约 §16.10）
- **S27-P2** `276e2b4` 路由单条操作 composable `useRouteActions`：快捷发布 / 下线 / 复制 / 删除 + 5 秒撤销窗口，语义与路由列表页逐项对齐（列表页不动）；显隐纯函数 `canEditRoute` / `canOfflineRoute`（契约 §16.10）
- **S27-B1** `1225c04` 布局服务端存储（后端）：表 `gw_ui_layout`（Flyway V1.10.0）+ `GET / PATCH / DELETE /v1/ui/layouts/{key}`——路由拓扑页节点位置的服务端持久化，**多用户共用一份**；PATCH 合并语义（只传被拖动的节点、`null` 删该节点位置）与 `version` 自增在 SQL 单条 upsert 内原子完成，并发各改各的互不覆盖；视图状态不参与配置指纹 / 事件、不进快照 / 导入导出、不审计；校验全走 10100、限流双钉（PATCH 60/min/IP、DELETE 30/min/IP）（契约 §16.10，API_CONTRACT §22、DATABASE_DESIGN §5.17）
- **S27-F1a** `1a32738`（评审修复 `541fac3`） 地图组件节点交互（全部可选 prop，缺省零变化）：节点拖动（位移 ÷ 缩放、连线跟随、拖后不选中、Shift+方向键微调）、位置覆盖、按 key 选中高亮 `selected-node-key`、聚焦 `focus-key`、重置布局、选中节点上的「＋」、右键事件、遮蔽预警标记；新增 emits `nodeMove / nodeAdd / layoutReset / nodeContextmenu`（契约 §16.10）
- **S27-P3** `b4f22e2`（评审修复 `a2afa2d`） 布局服务端存储前端实现：`api/uiLayout.ts` + `createServerTopologyLayoutStore`（服务端为主、本机缓存；`patch` 去抖 1 秒合并、失败留队补传、429 退避、只读零写请求；`syncState` / `refresh` / `flush` / `dispose`）（契约 §16.10）
- **S27-F2a** `6fcec74` 概览面板 + 右键菜单组件：`routeMenu.ts`（`buildRouteMenu`，11 条目）/ `RouteNodeMenu.vue` / `RouteOverviewPanel.vue`，显隐与列表页逐项一致；「决策树」为分发路由新增入口（列表页没有）（契约 §16.10）
- **S27-F3a** `6fcec74` 拓扑工具条组件 `TopologyToolbar`：配置同步 chip（可 `restartSync` 重试）/「谁会接这个 URL」/ 新建入口 + `whoSimulate.ts`（契约 §16.10）
- **S27-P4** `6fcec74`（含 FV-e 修复两处） 新建页 / 向导深链参数：向导支持 `?parent` + `?from`，新建页只支持 `?from`（批量接口无 parent 字段）（契约 §16.10）
- **S27-W1** `036dc02`（含 S26-F4b 接线） 路由拓扑页总接线**全部落地**（落点对照表 11 项逐项做到）：工具条 / 右栏「概览 · 插件」标签页 / 右键菜单（关闭后焦点回来源节点）/「＋」/ 布局存储 / 撤销条 / 遮蔽预警 / URL 选中 / 空状态与骨架；`Topology.vue` 423 → 1006 行、页面测试 41 → 90 例；E2E 只读钉 2 条（契约 §16.10）
- **S27-X1** `45e8958` 路由拓扑页**工具条恒单行**（用户裁决②）：配置同步 chip 移出工具条 → 独立组件 `SyncStatusChip`（全页唯一 `usePublishSync` 实例、三态不变、testid 不变）挂地图卡卡头右端，卡头三态恒高；工具条只剩「谁会接」组 + 新建组，同步任何状态下都单行；列表页不动（契约 §16.10）
- **S28-U4b** `8547660`（含独立评审修复） 节点「＋」菜单 + **页内新建窗体**：选中的网关 / 分发节点「＋」（点 / 聚焦后 Enter 或 Space）弹两项菜单（新建分发路由 / 新建路由，复用 `RouteNodeMenu`，testid `rt-menu-createDispatch` / `rt-menu-createRoute`，Esc / 点外关闭焦点回「＋」，与右键菜单互斥）→ 当前页弹模态窗体（URL 不变）：新建路由 = 名称 / 路径 / 上游，新建分发路由 = 名称 / 路径 + 首分支（条件类型 / 算子默认包含 / 键 PATH 时禁用 / 值 / 目标路由 = 现有后置路由下拉），校验口径同向导、未通过「创建」禁用；带父分发时显示挂载计划并在创建后经 `routeAttach` 挂 `PATH CONTAINS <路径前缀>`；成功关窗 + 拓扑重拉 + 选中新节点并移入视野，挂载失败「已创建未挂载」态可重试且绝不重复创建；工具条两个新建按钮仍跳页（契约 §16.11）
- **S28-U4a** `73e3c83` 向导带父路由创建后**自动挂到父分发**：此前 `?parent` 命中只带 `parent_route_id`，而拓扑连线与网关分发都来自 `gw_route_condition`（parent_route_id 只管树嵌套）→ 新建子路由是连到网关的孤立根节点、父分发不分流量；现创建后在父分发追加 `PATH CONTAINS <新路由路径前缀>`（key = value = 路径去末尾通配，priority = 父现有条件最大 + 1，读不到现有条件不盲挂，已有指向新路由的条件 = 已挂幂等）；挂载失败不跳转：错误条 + 重试挂载（用创建时冻结的前缀）+ 不挂载直接离开，此态不重复创建；另 `?type=DISPATCH|BACKEND` 预选模板（优先于草稿恢复，非法值忽略）（契约 §16.11）
- **S28 终局 E2E 与新钉 BL-13** `3d64df8` 新增 `e2e-regression/13-route-topology.spec.ts` 8 条：13-01/02 标签零遮挡（只读）、13-03 拖动随动 + 布局写零透传、13-04/05/06「＋」→ 窗体真实创建并挂载（含失败重试幂等，e2e_ 夹具自建自清）、13-07a/b 工具条两个新建按钮仍跳页（只读）；2026-12-13 独占窗口终局实跑：新钉 8/8、全量回归 **135 过 / 0 败 / 8 跳**、视觉 **8/8 零基线重生成**，开发库基线前后一致（契约 §16.11）
- **S29-U1** `f5fbe3e`（含独立评审修复） 路由拓扑「**自动排版**」：缩放工具条首位带文字钮（testid `topo-auto-layout`）**取代**「重置布局」图标钮（确认框一并移除）——无 `route:edit` 不渲染、无手动位置置灰（悬浮「当前已是自动排版」、点击不发请求）；点一下**不弹确认直接执行**：清全部手动位置（`DELETE` 服务端布局、对所有用户生效）→ 全节点回树布局 → 强制重新「适应」；左下 10 秒撤销条（与删除撤销条同列堆叠），撤销 = 完整回到执行前位置（快照逐键写回、快照外键清掉——评审修复「执行后又拖动再撤销半截恢复」）；失败（网络 / 限流 / 5xx）toast「自动排版失败，已保留原布局」+ 本机逐键写回；y 方向改**分层树布局**——叶子按子树深度优先序占行带、父节点中心 = 首尾子节点中心平均（递归）、起点对准根组中点、x 与列距规则不动（指标行距 136 → 152：原值小于满配节点高 140 致包围盒重叠 4px）；确定性算法、环 / 重复边不死循环（契约 §16.12）
- **S29 全面测试与新钉 BL-13 续** `0b1c76a` 2026-12-14「全面测试」三段串行全绿：前端 vitest **287 文件 / 4872 例**、type-check / lint / check:contract 过；后端七模块 `mvn -o clean verify -Pquality` **2257 例**全过 + 四项门禁全过（**口径**：`verify -Pquality` 只跑测试，四项门禁须显式调起 `mvn -q -Pquality test jacoco:report jacoco:check spotbugs:check pmd:check pmd:cpd-check`，契约 §16.12）；E2E 拓扑钉 11/11（新钉 13-08 自动排版 + 撤销 / 13-09 超时落定 / 13-10 总览迷你图完整可见，一次过零改钉、布局写零透传实锤 `gw_ui_layout` version 22 全程未变）、全量回归 **138 过 / 0 败 / 8 跳**、视觉 **8/8 零基线重生成**、网关数据面 **19/19**、产品缺陷 0；新提交 gitleaks 0 命中；开发库基线前后一致（契约 §16.12）

### Changed

- **文档治理（批次 1）** 文档结构重构与纠偏：`PRODUCT.md` 迁至 `docs/product/prd.md` 并按现状修订（RBAC 改写为 YML 单管理员模型、Spring Boot 3.5.16、DoD 覆盖率对齐质量门禁、契约引用改指仓库内 `docs/reference/api-contract.md`、原型占位清理、配置推送叙述对齐 Redis pub/sub）；核心文档迁入 `docs/{product,architecture,reference,operations,archive}` 分类目录（旧大写命名退役，ADR 原路径不动）；`CLAUDE.md` 文档索引、导航描述与代码规范声明对齐代码实情（3 主页 + 开发者两页、引擎 Caffeine 缓存无 TTL、幂等/敏感加密当前未接线、MyBatis-Plus ASSIGN_ID）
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
- **S23-B2** `82ad9e4` 引擎执行模型改**单链洋葱**（ADR-022，契约 §16.6 目标模型 1–6）：每请求有效链 = 全局行（sort_order 升序）→ 路由绑定行（绑定 sort_order 升序）→ 转发，前置正序、后置倒序；短路插件的命中 / 拒绝现在进日志与指标（旧模型整条 POST 链不跑）；转发失败标记改在转发终点设置（每次尝试前清空，重试成功不误标）、转发成功后后置段抛错吞掉（fail-open）；响应体改写统一走**晚绑定桥**（`ResponseDecoration.decorate` 可叠加，后注册者 = 写回链最外层）、Header / 状态码改写走 `beforeCommit`；动态插件超时改两段窗口（调 `chain.execute` 前 ≤T、下游终止后收尾 ≤T）；`mock` 短路命中进 latency；`modify-response` 非标准状态码改 `HttpStatusCode.valueOf` 不再 500。可观测类插件要排在短路插件外侧才看得到短路请求（全局行天然在外侧）
- **S23-B3** `1e9a2eb` 七个内置成对插件（`cache` / `logging` / `metrics` / `tracing` / `sharing` / `logging-kafka` / `logging-es`）合并为**单类**（`phase()=AROUND`），去 `-post` 注册——消除「一个插件要配 PRE/POST 两行、两行各 Half 启用语义混乱」的结构问题（合并启用语义：观测类任一半启用即启用、`cache` 两半都启用才启用）；`phase()` 降为描述性元数据（`PRE`/`POST`/`AROUND`，不再参与排序）。对自定义（JAR / Groovy）插件是**破坏性变更**：POST 相位观察逻辑必须写成 `chain.execute(exchange).doOnSuccess(...)`（契约 §16.6 目标模型 2/7/8）
- **S23-B6** `9d287af` 路由树节点与 `plugin-chain` 项内联 `stages`：这两处视图项的 `plugin_id` 是插件行主键，前端拿它查按字符串 id 键入的目录永远 miss（路由详情 / 路由表单的阶段徽章从不渲染——E2E 实播打回）；对齐模拟链路口径由后端内联，前端直接读项内字段
- **S23-B4a** `3b6ce65` 行模型去相位：Flyway `V1.8.0__plugin_single_chain.sql` 把存量 `-post` 成对行并进基础行（config JSONB 并集 q 覆盖、观测类任一半启用即启用 / `cache` 两半都启用才启用、绑定就地改指 / `binding_config` 合并 / GLOBAL 作用域绑定删除、分组成员改指、孤儿 `-post` 行改名）后删 `plugin_phase` 列与 `idx_plugin_scope_phase`、建 `idx_plugin_scope_sort`（合并规则见 `docs/DATABASE_DESIGN.md` §5.3）；创建 / 上传 / 列表 / 排序入参对旧客户端的 `plugin_phase` 一律忽略（Deprecated 兼容）；导入包严格校验只对 `plugin_phase` 一个旧键豁免（ADR-006 口径不变）。**滚动升级注意：admin 升级后须立刻升级网关**（窗口内旧网关只报配置同步错误、按内存里最后一份配置转发）（契约 §16.6 目标模型 7/8）
- **S23-B4b** `90be864` 管理面视图单链收口：`GET /v1/routes/{id}/plugin-chain` 改单列表 `chain`（外→内执行序，`pre_chain` / `post_chain` 移除）；拓扑 `global_chain` / `route_plugins` 单列表；路由树节点 `plugins[]` 去 `plugin_phase`（绑定序即执行序）；模拟链路 `plugins` 由三段桶改单链有序列表（项内 `plugin_phase` → `stages`）；内置目录 30 类 `plugin_phase` → `stages` 三组清单 + schema 键与 `*PluginConfig` 逐键对齐（小数键 `number` / 整数键 `integer` 漂移修正）；字典 `PLUGIN_PHASE` 改名 `PLUGIN_STAGE`（`PRE` 前置 / `POST` 后置 / `AROUND` 前后置）（契约 §16.6）
- **S23-B5** `091425d` 内置类 `phase()` 与目录 `stages` 三组清单逐项对齐（含 watermark 纠为 POST）；模拟链路单列表与运行态透传 `stages` 收口
- **S23-D1a** `079f923` 模型类文档：新增 ADR-022（单链洋葱插件模型），`docs/TECHNICAL_DESIGN.md` / `PRODUCT.md` / `docs/RUNBOOK.md`（S23 升级注意）/ `CLAUDE.md` 改单链口径，ADR-014 加后续修订指向
- **S23-U1 / U2 / U3 / U4** `97f9903` 前端单链化：链路页五泳道 → 三泳道（全局插件 → 路由插件 → 转发，路由视图全局泳道锁定只读）+ 卡片阶段徽章（前置 / 后置 / 前后）+ 一句话洋葱说明；插件列表「阶段」列改徽章、相位过滤与编辑页相位字段删除；路由详情「请求链路」、路由表单链路预览、总览拓扑、调试台预测链路全部改单链列表；`plugin_phase` 在前端类型层清零
- **S23-E1a / E1b** `9274c9c` E2E 两套件适配单链模型（建行去 `plugin_phase`、阶段列徽章、链页单泳道；gateway 15 → 16、regression 122 → 124），新增三条端到端钉：绑定插件后零管理操作 15s 内数据面生效 / 解绑即失效（S23-B1）、链路页拖拽排序落库保序、阶段列徽章文案
- **S24-B1/B2a/B3** `1bfa014` / `b608aaa` / `e744688` 插件链改**位置模型**（ADR-023，契约 §16.7）：行 = 定义、位置 = `gw_route_plugin_binding` 一行（`route_id IS NULL` = 共享段、非空 = 路由段），有效链 = 共享段（去掉被本路由路由段覆盖的）→ 路由段 → 转发，一条链里一个定义只出一个生效位置（否则 logging / metrics 双跑）；**绑定不再拒绝任何定义**——原「全局插件对所有路由生效，无需绑定」（10106）删除，绑在共享段的定义即建覆盖位置，`binding_config` 即位置覆盖配置；生效配置 = 定义配置 ‖ 位置覆盖配置（`EffectiveConfigs` JSON 浅合并、同名键位置覆盖，`on_error` 等通用键同源）；引擎装载期建共享段 / 路由段索引快照（`ChainEntry`）+ `composeChain` 覆盖规则，`plugin-chain` / 模拟链路 / 拓扑 `global_chain` 同口径；GROUP 成员各取自己定义行的配置。**行为变更（升级注意见 RUNBOOK §1.2）**：迁移 V1.9.0 后历史非空 GLOBAL 绑定作为路由段覆盖位置**升级即生效**；快照回滚按段拆分——带 `shared_chain` 的新快照整体替换共享段、旧快照共享段不动
- **S25-F1** `0099618` 链页拖拽**显示落点**：拖动时在插入点显示主色粗横线（4px + 淡光晕），位置与真实落点严格一致——往下拖线在目标卡之后、往上拖在目标卡之前；**线在哪松手就落哪**（卡片间隙可落；拖出泳道只隐藏线、不结束拖拽，回来线复活）；被拖的卡全程变淡；卡片内部移动不闪烁；锁定 / 只读 / 非来源泳道不显示线也不再提示「可落」；静止页面像素不变（契约 §16.8）
- **S26-F1** `8b1c756` 把总览页的拓扑地图抽成共用组件（纯重构，总览行为与像素零变化）：`components-v2/topology/useTopologyLayout.ts`（指标 / 配置两种模式，出参 `nodes / edges / canvasW / canvasH`，导出 `toNum / formatMs / formatQps`）+ `TopologyGraph.vue`（模板与节点 / 连线样式原样随迁，DOM / class / testid 不变；缩放适配一次性 latch 随迁；可选 `refitKey` / `showLifecycle` / `lifecycleText`）；`Overview.vue` 1084 → 654 行改用它们，组件直测 35 例新增、总览六个测试文件零改动；像素证据：重构前后静止态 light / dark 截图逐字节一致、选中态与新基线逐字节一致（契约 §16.9）
- **S28-U2** `8547660` 拓扑连线标签**防遮挡 + 列距自适应**：标签从「画在节点层之前、锚点恒取中点」改为节点之上的独立顶层 SVG——沿曲线挪位避开节点与已放标签（挪不开落卡片底色底板并标 `data-overlap`，超 180px 截断加省略号、`<title>` 给全文，新 testid `topo-edge-label-<from>-<to>`）；动态列 x 按「上一列最宽节点右缘 + 该列间最宽标签 + 留白」只加不减（固定列 20 / 176 / 348 不动；路由拓扑页 3 列图 780 → 821、总览开发库这棵树 1000 → 1148）；静止与拖动共用 `buildEdgeGeom` 单入口（契约 §16.11）

### Removed

- **文档治理（批次 1）** `test-report/` 历史证据目录已于 2026-12-18 清除，测试证据改经 CI artifact 留存（仓库不再把过程证据随源码入库，`docs/testing/README.md` 为证据规范入口）
- **S23-B4a** `3b6ce65` `gw_plugin.plugin_phase` 列与索引 `idx_plugin_scope_phase`、字典 `PLUGIN_PHASE`（改名 `PLUGIN_STAGE`）、`-post` 后缀 `plugin_id`（不再合法，存量行由 V1.8.0 合并 / 改名）；`GET /v1/routes/{id}/plugin-chain` 响应的 `pre_chain` / `post_chain` 字段（随 §11.6 单链化移除）；模拟链路与目录条目的 `plugin_phase` 字段（改 `stages`）（契约 §16.6 目标模型 7）
- **S24-B2a** `b608aaa` `gw_plugin.scope` / `sort_order` 两列与索引 `idx_plugin_scope_sort`（行 = 定义：作用域与顺序退场，顺序只属于位置）、字典 `PLUGIN_SCOPE` 与枚举 `PluginScope`（全仓无消费者，查询该 dict_code → 10400）；插件行请求 / 响应中的 `scope` / `sort_order` 字段（入参可缺省、给了也忽略——Deprecated 兼容旧脚本）；导入包 `PluginNode` 的行级旧键 `scope` 随 `plugin_phase` 一并豁免忽略（**`sort_order` 是绑定节点活字段，不豁免**）（契约 §16.7 目标模型 1）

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
- **S23-B1** `7576593` **绑定变更触达网关（P1）**：bind / update / unbind / sort 四个绑定写操作此前都不发 `ConfigChangeEvent`，而网关配置指纹也只折叠 gw_route / gw_plugin——单独一次绑定变更既不推送、指纹也不变，**解绑与拖拽排序在网关侧从不生效**（实播跨两个轮询周期无改动，直到一次无关变更触发全量 reload；UI「市场添加」能用纯属巧合）→ 四写操作 AFTER_COMMIT 广播 `gateway4j:config:changed`（changedType=route）+ 网关指纹覆盖引擎装载的全部六类配置表（routes / conditions / plugins / bindings / routePredicates / routeFilters，逐行 fmix64 扩散后求和——行序无关且换位可检出；首版线性行哈希求和对换序不敏感，评审打回后改 fmix64）（契约 §16.6 F1）
- **S23-B2** `82ad9e4` **POST 相位响应体改写失效**：`mutate().response(decorator)` 在 SCG 写回闭包捕获 response 之后才装配，`addBodyKeys` 等体改写从不生效（实播实锤；V1.6.1 迁移注释预告的独立票）→ 改走晚绑定桥真实生效（Header / 状态码改写旧模型下本就生效，口径不变）；**retry / 熔断对上游故障不可达**：PRE 链终点是 `Mono.empty()`，`retryWhen` / 熔断算子只包住「PRE 链余下部分」，对上游故障结构上不可达（限流算子照常）→ 洋葱模型包住转发后真正生效，retry 只对无请求体的请求生效（对齐 SCG 官方 Retry 默认）并复位 SCG 路由状态（契约 §16.6 F3/F4）
- **S23-B3** `1e9a2eb` **logging 开请求体日志（`logRequestBody=true`）后带体请求挂死**：读请求体的分支用 `flatMap(委派).switchIfEmpty(无体分支)`，而 `chain.execute` 返回的 `Mono<Void>` 以空值完成、`switchIfEmpty` 必然误触发——带体请求被委派两次（第二次体已耗尽，旧模型下上游等待永不完成）；`param-mapping` / `cryptor-request` 共用的 `PluginBodySupport.rewriteRequestBody` 同款双转发，一并收口；**cache 捕获与响应体聚合不 release 源 DataBuffer**（内存泄漏）；**sharing 传播死代码**（`exchange.getRequest().mutate(...).build()` 的结果被丢弃，共享数据从未传到下游请求头）→ 真正把 `gw4j:shared:*` 传播成 `X-Gw4j-<key>` 请求头；**Redis 模式缓存条目丢响应头**（恢复条目后缺 Content-Type 等头）（契约 §16.6）
- **S23-B5** `091425d` **模拟请求对非法 IP 字面量做 DNS 解析**（`remote_address` 填非法字面量时 `InetAddress.getByName` 走解析，最坏可挂 12 分钟）→ IP 字面量严格校验、绝不触发 DNS（契约 §16.6）
- **S24-B1** `1bfa014` **`binding_config` 从未生效（契约谎言，引擎从未读过）**：契约自始写着「路由级插件配置 JSON，覆盖插件全局 config」，路由表单可编辑、链视图 / 模拟 / 导入导出 / 快照都带着它，但引擎 `getRouteBoundPluginRows` 把绑定映射成行就丢了——全仓主代码只有配置指纹对它哈希（开发库实锤：binding 1 的 `{"max_requests":100,…}` 是纯死配置；而 S14-B4 的「全局插件无需绑定」拒绑 + `uk_plugin_id` 唯一又堵死了「建第二行」的绕路，**当时没有任何办法给单条路由单独限流**）→ 位置模型下 `binding_config` 成为一等的位置覆盖配置，装载期与定义配置浅合并为生效配置、经 SPI 新重载 `ctx.config()` 真正到达插件（内置插件自 B4/B5 起消费；第三方旧签名插件暂不生效，见 ADR-023 后果②）（契约 §16.7 F2）
- **S27-B1-F** `57f762c` 布局存储独立评审修两处中等缺陷：存量行 `layout_json` 顶层 / positions 段损坏（非对象，只可能来自手工改库）时 PATCH 合并报错 / 写垃圾 → upsert `jsonb_typeof` 守卫把内容**收敛回合法形状**（按空 positions 合并）；条目上限的「读-算-写」应用层预检有并发竞窗 → upsert `DO UPDATE … WHERE` 对**合并后** positions 条目数（≤ 1000）真库复核，超限整条跳过（应用层预检 + SQL 守卫双保险，超限同样 10100）；补真并发与 SQL 副本一致性钉（契约 §16.10）
- **S27-FV-W1** `2b99ac0` + `c26140e` 整体独立评审 + 真浏览器核验修复轮（11 条缺陷 + 裁决 N1 共 12 项全部修完，复验两缺陷一并修）：选中态进地址栏（`?select=` 双向同步）、1440 下工具条单行、只读用户不再显示「重置布局」、首图「适应」与布局落地竞速、E2E 钉两处选择器等；复验修复：保存提示改地图卡右下浮层、重置布局后强制重新适应（契约 §16.10）
- **S27-X2** `ba41c9c` **全站每个页面多 16px 纵向滚动（S26 起已知）+ 登录页 48px / 404 页 32px**：根因 = 全仓未重置 body 的 UA 默认外边距 + 外壳 `.v2-shell{min-height:100vh}` / `.v2-side{height:100vh}` → `theme.scss` 全局 `body { margin: 0 }`（/login 不经 LayoutV2，须全局入口；页面贴边留白仍由各页 padding，业务页面零改动）；登录页 / 404 页另修 `box-sizing: border-box`（原 content-box 把内边距排在 100vh 外，卡片偏下）——路由表 20 页逐页真浏览器量测复核（契约 §16.10）
- **S27 终局 E2E（两轮）** `f64c035` / `99fdb38` / `94d5716` 第一轮证据入库（视觉基线 8 张 darwin 重生成并复跑 8/8）+ **5 处钉缺陷等价修正**（S25-F2b 漏点确认钮〔`v2Confirm` 返回定位器，解绑从未发生，产品无缺陷〕、S27-W1「＋」定位器、S26-F2 / S26-F3 右栏标签页化后的旧断言、S24-06a 条数写死）；两件环境事按用户裁决解除后**第二轮全绿**：网关数据面 **19 / 19**、回归 **127 过 / 0 败 / 8 跳**、视觉 **8 / 8**——上一轮 7 败全部转绿（S25-F2b 缺陷候选撤销），产品缺陷零证据（契约 §16.10）
- **S28-U1** `52c0e5a` 总览「实时事件」**恒显 `HH:mm`，隔天事件读起来像今天刚发生** → 今天（浏览器本地日期）仍 `HH:mm`、非今天 `YYYY-MM-DD HH:mm`（复用全站 `formatDate`），时间单独成 `.event-time` 且 `title` 精确到秒；聚合组头（组内最新一条）与展开逐条同规则，缺失 / 解析失败显「—」且无 title（契约 §16.11）
- **S28-U3** `8547660` **拖节点连线不随动（负数 id 全命中）**：拖动中给连线换端点时用正则 `/^topo-edge-(.+)-(.+)$/` 从 key 反拆两端 id，id 含连字符拆错（`topo-edge--100--104` → `-100-` / `104`）→ 判定与被拖节点无关；开发库 7 条种子路由 id 全负所以拖任何节点都不跟随，既有夹具 `d1` / `b1` 恰好绕过 → `LaidEdge` 增显式 `from` / `to`，全库不再有从 key 反拆的正则（`Topology.vue`「撤销期摘边」同款修复）；拖动中只有以被拖节点为端点的连线重算、其余保持同一引用；种子路由在生产库同为负数 id（契约 §16.11）
- **S28-P** `7a84e6e` 拖动中节点压住连线标签：标签层此前只有绝对定位、没有 z-index，被拖节点连同选中光圈（`is-dragging`，z 2）盖住自己连线标签的下半截，破坏 U2「标签永不被盖住」口径 → 标签层显式 `z-index:3`（高于 is-dragging 的 2、低于浮动工具条的 5）（契约 §16.11）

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
