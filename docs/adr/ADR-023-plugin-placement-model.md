# ADR-023：插件位置模型——行 = 定义、位置 = 绑定行、共享段 / 路由段与覆盖

## 状态

已采纳（2026-12-08，S24 用户三方案裁决「实现 C 方案 直到测试通过」；契约 §16.7；引擎侧已落地 S24-B1 `1bfa014` / B2a `b608aaa` / B2b `bb1276f` / B3 `e744688`，内置插件按位置取配置 S24-B4 `bbe25f9` / B5 `1dc66fd`（评审修复 `4cf585c`）、admin 收口 `50bd16f`、E2E `d09b087`）

## 背景

S23 单链化（ADR-022）解决了「怎么排」，没解决「在哪配、给谁生效」：`gw_plugin` 行仍带 `scope`（GLOBAL / ROUTE）决定性质、`binding_config` 在契约里写着「覆盖插件全局 config」。开票前实锤（只读盘点 + 读码，契约 §16.7 F1–F4）：

- **F1 运行时一个类型一个实例、一份配置**：`PluginInstanceRegistry.applyPluginConfigs` 按 `plugin_id` 把**一行**的 config 推给唯一实例（`onConfigChange`）；26 个内置类把配置存实例字段。`PluginContext` 在请求路径上是死代码——runner 把裸 `ServerWebExchange` + `RemainingChain` 交给 `plugin.execute`，引擎与内置插件都不消费它。
- **F2 `binding_config` 引擎从未读过**：路由表单可编辑、链视图 / 模拟 / 导入导出 / 快照都带着它，但 `ConfigService.getRouteBoundPluginRows` 把绑定映射成行就丢了；开发库 binding 1（`rate-limiter` GLOBAL 行绑 `user_service` 配 `{"max_requests":100,…}`）是纯死配置。而 `RouteBindingService.bind` 拒绝绑全局行（10106）、`uk_plugin_id` 又不许建第二行——**当时没有任何办法给单条路由单独限流**。
- **F3 快照格式把绑定嵌在路由下**（插件行不入快照）——共享段位置在旧格式里无处安放，不补规则则一次回滚让全局插件全部消失。
- **F4 资源按「一份配置」建**：cache 本地 Map、rate-limiter 令牌桶、circuit-breaker 映射表、kafka 生产者、ES 缓冲、dingtalk / oauth2 的 WebClient、rewrite 预编译 Pattern；sentinel 规则是 JVM 全局静态注册表。

三方案评审：**A** scope 改为可编辑（一行两处生效的语义说不清）；**B** `position` 护栏 + 覆盖（保留 scope，再加一列，两套坐标并存）；**C** scope 退场 + 位置表（行 = 定义，位置全放 `gw_route_plugin_binding`）。主 agent 推荐 B，**用户裁决 C**。

## 决策

**行 = 定义，位置 = `gw_route_plugin_binding` 一行**。执行的最小单位不再是「插件行」，而是「某定义在某个段的一次放置」。

1. **行 = 定义**：`gw_plugin` 只剩 `plugin_id`（类型键，全表唯一）/ `plugin_type` / `plugin_name` / `config`（定义配置）/ `status`（总开关：DISABLED 则其所有位置都不执行）/ `remark` / `config_version`。**`scope`、`sort_order` 两列删除**——顺序只属于位置。
2. **位置 = 绑定行**：`route_id IS NULL` = **共享段**位置（对所有路由生效）；`route_id = r` = 该路由的**路由段**位置；`binding_config` = 位置覆盖配置（`{}` = 全用定义配置）；`sort_order` = 段内顺序（升序、同值按 binding id）。唯一约束拆成两条部分唯一索引：共享段每个定义至多一条（`uk_binding_shared_plugin`）、每条路由每个定义至多一条（`uk_binding_route_plugin`）。一个定义可以既有共享段位置、又在多条路由各有路由段位置。
3. **有效链与覆盖规则**：有效链 = 共享段（ENABLED 定义，位置序）**去掉被本路由覆盖的** → 路由段（位置序）→ 转发。一条链里一个定义只出一个生效位置——路由段有该定义的位置就用它（配置与位置都以路由段为准），没有才用共享段的（否则 logging / metrics 双跑，S14-B4 修的病在位置模型下的等价物）。分发路由仍只跑解析到的目标路由的路由段（S14-B4 口径不变）。引擎装载期把两段建成索引快照（`ChainEntry` = 定义行关键字段定格 + 位置 id + 顺序 + 生效配置），请求期 `composeChain(routeId)` O(1) 装配。
4. **每位置配置**：生效配置 = 定义配置 ‖ 位置覆盖配置（JSON 对象**浅合并**，`EffectiveConfigs.merge`：override 同名键整体覆盖、不做深合并；两侧任一非法按 fail-open 边界退化）。`on_error` 等通用键同样从生效配置取。
5. **SPI 向后兼容**：`GatewayPlugin` 新增 `default Mono<Void> execute(PluginContext ctx, PluginChain chain) { return execute(ctx.exchange(), chain); }`——**引擎与所有包装器只调新重载**；`PluginContext` 新增 `PluginConfig config()`（当前链位置的生效配置），`ConfiguredPlugin` 每次执行经 `ctx.withConfig(effective)` 以不可变视图绑定（洋葱后置段必须仍看到自己位置的配置，实现不得共享「当前配置」可变字段）。只实现旧 `execute(exchange, chain)` 的插件（第三方 JAR / Groovy）行为不变——继续拿 `onConfigChange` 推来的定义配置，位置覆盖对它们不生效（见后果 ②）。内置插件自 B4 / B5 起改为执行期经 `ctx.config()` 取配置：按生效配置字符串解析并有界缓存（键含配置串），`onConfigChange` 只留「定义配置兜底 + 资源初始化」，被直接以旧签名调用时退回定义配置。实现：`PluginConfigs.get(ctx, 类型, 兜底)`，有界 LRU 512、解析失败退定义配置并按配置串只告警一次（`PluginConfigsTest` / `PluginPositionConfigTest` 钉住）。
6. **资源类插件按配置串建资源**：按生效配置字符串各建一份资源（键 = 配置串），定义变更时全部关闭重建、`onDestroy` 全关；rate-limiter 桶键带生效配置的 limit / period。实现：`BoundedResourcePool` 有界池（上限 64，键 = 生效配置串 SHA-256 前 16 位；cache 条目键带 `@<配置哈希>`、旧格式键的条目随 TTL 自然孤儿；kafka 生产者 `max.block.ms=2000` 防死 broker 卡后置段；ES 日志管道懒建于首次采集，停运后不可被在途 offer 复活）。两个例外写明：**cache** 本地存储一个类型一份（`maxEntries` 按当前执行位置读）；**sentinel** 规则只取定义配置（JVM 全局静态注册表，位置覆盖对规则不生效）。
7. **GROUP 插件**：成员各取自己定义行的配置；组的位置配置只作用于组本身（通用键）。
8. **段隔离取代作用域隔离**（ADR-014 改述）：共享段视图只看只改共享段位置；路由视图只看只改路由段位置（共享段锁定只读，并标出「被本路由覆盖」）；改共享段是全局性变更，权限边界不变。管理面 `plugin-chain` / 模拟链路的项里 `scope` 键保留但**只表示位置所在段**（`GLOBAL` = 共享段、`ROUTE` = 路由段），不再表达行的性质。

线上契约（端点 / 字段 / 错误码逐条）以契约 §16.7「线上契约」表为准，已同步 `docs/API_CONTRACT.md` §5 / §11 / §14.4 / §18.1 / §20.8。

## 理由

- **A / B 方案被否的根本原因**：一个插件「既全局又按路由覆盖」是真实需求（全局 logging + 单路由单独限流），scope 两值表达不了「一个定义多个位置」；B 方案加 `position` 列是在两套坐标（scope 语义 + 位置语义）之间来回翻译，长期维护成本高于一次搬干净。
- 位置 = 绑定行让「顺序」「覆盖配置」「作用范围」三个概念落进同一张表：执行序（sort_order）、生效配置（binding_config）、生效面（route_id 是否为空）都是位置属性，与「定义提供类型与默认配置」正交。
- 覆盖规则（一个定义一链一出）是行为正确性问题而非口味问题：不折叠则同一 logging / metrics 实例在一条链里出现两次，请求级指标与日志双份（S14-B4 曾实锤）。
- SPI 用 default 方法扩参是唯一不动第三方制品的路径：旧插件字节码不重编即继续跑，代价是位置覆盖对它们暂不生效——把边界写进文档而不是强拆兼容。

## 后果

- **正面**：`binding_config` 从死配置变为真正生效（修复 F2）；「单路由单独限流」等按路由定制成为一等能力；快照 / 导入 / 模拟 / 链视图与引擎装配同一口径（共享段 → 路由段 + 覆盖）；回滚对共享段有明确规则（见 ④）。
- **负面 ①（迁移删除数据）**：V1.9.0 会**物理删除**历史上绑到 GLOBAL 行且 `binding_config` 为空对象的绑定（无配置意图、只会改执行位置）；非空的保留为路由段覆盖位置并**升级后即生效**——升级前须盘点（RUNBOOK §1.2 给了清单 SQL）。
- **负面 ②（第三方插件边界）**：只实现旧签名的 JAR / Groovy 插件继续拿 `onConfigChange` 推的定义配置，**位置覆盖配置对它们不生效**，直到其采用新重载 `execute(PluginContext, chain)` 并读 `ctx.config()`；sentinel 例外同理（规则只取定义配置）。
- **负面 ③（回滚边界）**：旧快照（版本 1.1 及以前，不带 `shared_chain`）回滚时**共享段保持现状不动**——回滚管辖范围 = 路由 + 路由段；新快照（1.2，带 `shared_chain`）回滚才整体替换共享段。ADR-007 的回滚安全三重门不变，本条补进其管辖范围定义。
- **④ 滚动升级**：`gw_plugin` 列删除后旧版网关的配置轮询会报「列不存在」（同 V1.8.0），窗口内只影响配置同步（继续按内存里最后一份配置转发）——admin 先升并**立刻**升网关（ADR-012 顺序不变）。
- **⑤ 迁移可重入**：①② 读 `scope` 列的语句包在列存在性守卫里，绑定表 id 先 `setval` 到 `max(id)` 再走默认值（BIGSERIAL 序列与既有雪花 id 不相撞）；整文件单事务。迁移规则逐条见 `docs/DATABASE_DESIGN.md` §5.7 注记与 `V1.9.0__plugin_placement.sql` 头注。

## 被取代 / 修订关系

- **ADR-014（作用域隔离）改述为段隔离**：其「全局只看只改全局、路由级只看只改绑定」的*精神*保留，但「作用域」由行的性质改为「位置所在段」——共享段 / 路由段；`bindPlugin` 的「全局插件无需绑定」拒绝（10106）随之删除，绑共享段定义 = 建覆盖位置。
- **ADR-022 的「全局行」表述由本 ADR 取代**：装配顺序改为「共享段位置 → 路由段位置」；单链洋葱、短路 / 错误语义、晚绑定桥、去相位等其余决策不变。
- **ADR-007（回滚安全）补一条管辖范围规则**：回滚按快照版本分段处置共享段（带 `shared_chain` → 整体替换；不带 → 不动），dry-run 预览同步给出 `shared_chain` 将删 / 将恢复计数。
