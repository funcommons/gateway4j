# ADR-022：插件链单链洋葱模型——一条链、终点是转发、去相位

## 状态

已采纳（2026-12-07，S23 用户裁决「都做 直到测试通过」；契约 §16.6 目标模型 1–9；引擎侧已落地 S23-B1 `7576593` / S23-B2 `82ad9e4`，成对合并 S23-B3、行模型迁移 S23-B4a 同批进行）

## 背景

旧执行模型按 `gw_plugin.plugin_phase` 把插件拆成两条链：PRE 链（全局前置 → 路由前置）与 POST 链（路由后置 → 全局后置），转发夹在两条链之间。PRE 链的终点是 `Mono.empty()`，POST 链用 `.then()` 挂在它后面——这不是洋葱，是「两段平茬」。由此带来的结构缺陷：

- **响应体改写不可达（F3）**：SCG 写回闭包（`NettyWriteResponseFilter`，order=-1）在插件链（order=10020）运行之前已捕获装配时的 response，POST 相位的 `mutate().response(decorator)` 装在闭包捕获之后——装饰器包上了但 `writeWith` 全程零调用（S11-4e 定位根因「与阶段无关」）。`cache-post` 因此从未写入过任何条目，全局 `cache` 一直是空操作——这也是「cache 排在鉴权前 + key 不带身份」从未出过事的原因。
- **retry / 熔断对上游故障不可达（F4）**：`RetryPlugin` 的 `retryWhen` 与 CircuitBreaker 的熔断算子只包住「PRE 链余部」，转发不在其中——对上游故障的重试与熔断记录结构上失效（限流算子不受影响，它不需要包住转发）。
- **PRE 短路时整条 POST 链不跑**：鉴权命中 / 拒绝 / Mock 短路后响应直接写回，后置观测链不执行——命中与拒绝不进日志、不进指标。
- **成对插件要配两行**：`cache` + `cache-post` 等成对类型各占一行、各自独立启用，「两行各 Half」的启用语义混乱（只启用一半时行为依相位而异）。

开票前主 agent 实播复核（探针路由 `v_s23_probe` → 回显 8095，测后已清）更正了两条此前口头结论：

- **F2 更正**：POST 链跑在「转发返回之后、响应体写回之前」，所以 POST 相位的 **Header / 状态码改写其实是生效的**（实测 `addHeaders` / `removeHeaders` 均生效）——此前「POST 转换类插件全死」的说法对 Header 不成立；死的只有响应体改写（F3）。
- **F1（P1）**：`RouteBindingService` 的 bind / update / unbind / sort 四个写方法都不发 `ConfigChangeEvent`，且网关配置指纹只折叠 gw_route / gw_plugin 两表——单独一次绑定变更**既不推送、也不改指纹**，解绑与拖拽排序在网关侧从不生效，直到下次无关变更或重启（UI「市场添加」流程能用纯属巧合：末尾的 enable 顺带触发了 reload）。

另有一条同票必须处理的连带（F5）：`TimeoutGuardedPlugin` 的超时包住插件返回的整个 Mono（含委派）。旧模型下 PRE 委派只是「PRE 链余部」所以无感；换成洋葱后任何委派的 Groovy / JAR 插件都会把 1s 超时压到上游响应上——超时语义必须同票改。

## 决策

**单链洋葱**：每请求只装配一条链，链的终点是转发；请求自外向内穿过前置段，响应自内向外穿过同名插件的后置段。

1. **装配与排序**：全局行（ENABLED + GLOBAL，`sort_order` 升序、同值按行 id 升序兜底）→ 路由绑定行（绑定 `sort_order` 升序、同值按 binding id 升序兜底）→ 转发。index 0 最外层：排前者**前置段先执行、后置段后执行**（「前置正序、后置倒序」）。
2. **SPI 不变，`phase()` 降为描述性元数据**：`GatewayPlugin.execute(exchange, chain)` 本就是洋葱钩子；`phase()` 保留但只作统计标签 / 运行态目录，取值 `PRE` / `POST` / `AROUND`（前后都有），不再参与排序。对自定义插件的破坏性变化见后果 ①。
3. **短路语义**：插件不调 `chain.execute` 即结束请求（转发不发生）；外层插件的**后置段照常执行**——命中 / 鉴权拒绝 / Mock 都进日志与指标（旧模型整条 POST 链不跑）。
4. **错误语义**：转发失败标记（`gw4j:forwardError` / `gw4j:forwardStatus`）改在**转发终点**设置，每次尝试前清空（重试成功不误标）；错误照旧向上传播到最外层 `UpstreamErrorMappingFilter`（502/504 统一信封）。**转发成功之后**插件后置段抛错 → 吞掉（fail-open，WARN 一行，不记插件 ERROR 统计），响应照常写回——已产出的响应不可能再改写，也不能把成功请求翻成错误。错误信封不被 modify-response 的 `statusCode` 改写（引擎错误标记在场即跳过状态码改写，头动作不受限），保 ADR-015 统一错误出口。
5. **响应体改写唯一路径 = 晚绑定桥**（S11-4d / S11-4e）：`mutate().response()` 在本引擎任何相位都不可达，禁止再用。插件经 `ResponseDecoration.decorate(exchange, factory)` 注册响应装饰工厂（order=-2 的桥过滤器在写回时才解析应用），多次调用按「包住已有工厂」叠加，**后注册者 = 写回链最外层**——对应洋葱后置段倒序：靠内插件先改写 body，外层插件看到的是已改写一次的结果。响应**头 / 状态码**改写走 `beforeCommit`（上游头在提交前一刻才在场）。
6. **动态插件超时两段窗口**（默认 1000ms 不变）：调 `chain.execute` 之前 ≤ T（插件自身工作）；下游终止后插件收尾 ≤ T。委派型 Groovy / JAR 插件不再把超时压到上游响应上（修 F5）。
7. **行模型去相位**：`gw_plugin.plugin_phase` 删除，一行一个插件、一个 `sort_order`。七个成对类型合并为单类：`cache` / `logging` / `metrics` / `tracing` / `sharing` / `logging-kafka` / `logging-es`；`-post` 不再是合法 plugin_id。
8. **合并启用语义**：观测类（logging / metrics / tracing / sharing / logging-kafka / logging-es）**任一半启用即启用**（保留用户意图，补齐另一半观察）；`cache` **两半都启用才启用**——让缓存活过来必须是明示动作。
9. **cache 安全护栏**（缓存就此活过来，必须同票钉死）：默认只缓存 `GET`、只缓存 `200`；响应带 `Set-Cookie` 或 `Cache-Control: no-store|no-cache|private` 不缓存（respectCacheHeaders 默认开）；**key 默认带凭据**（`Authorization` / `Cookie`，有则参与、无则不计——匿名共享、带凭据隔离）；本地条目上限。具体配置键名不在此逐个列，见 API_CONTRACT cache 配置键。**运维约定：cache 必须排在鉴权之后**——旧种子「cache 在 security 之前」的问题随「合并后默认停用」消除，启用时由管理员在链页把 cache 拖到鉴权之后。
10. **retry 只对无体请求生效**，并复位 SCG 路由状态：带体请求（Content-Length > 0 / Transfer-Encoding: chunked）不武装重试算子——请求体 publisher 不可重订阅，第二次尝试必然发出空 / 残缺 body 到上游（对齐 SCG 官方 Retry 默认：cacheBody 默认 false、默认只重试 GET）。每次尝试前复位 `gatewayAlreadyRouted` 等 SCG 路由状态属性（dispose 上一轮 Netty 连接 + 摘掉上一轮已复制到下游 response 的上游响应头），否则后续尝试被 isAlreadyRouted 守卫跳过、重试成功后头成双份。
11. **绑定变更触达网关**（S23-B1，修 F1）：bind / update / unbind / sort 四个绑定写方法提交后广播 `gateway4j:config:changed`（changedType=route）；网关配置指纹覆盖引擎装载的**全部六类表**（gw_route / gw_route_condition / gw_plugin / gw_route_plugin_binding / gw_route_predicate / gw_route_filter）。指纹合并规则 = 逐行哈希先经 fmix64 非线性扩散、再对行求和：求和可交换 → 行序无关（UPDATE 改变物理行序不再产生假「指纹变化」）；fmix64 扩散 → 「两行互换某字段值」（拖拽换位）可检出——线性折叠得到的行哈希对可交换求和封闭，换位总和不变，指纹纹丝不动（实播 P1）。

## 理由

- 洋葱是 Reactor 链的自然形状：`chain.execute(exchange)` 返回的 Mono 就是「下游全部（含转发）」，retry / 熔断 / 观测算子挂在它上面天然覆盖全下游；两段平茬模型则需要每个算子手工「跨链拼接」，实践证明拼不上去（F3 / F4 都是结构死局，不是实现 bug）
- 「短路照常走后置段」让命中 / 拒绝进入观测面：鉴权拒绝量是安全运营的核心数字，旧模型把它整个丢了
- 相位列的排序语义在单链下无定义（一行既有前置段又有后置段），删除比保留误用面小；描述性 stages（由 `phase()` 推导）保留给目录展示与统计标签

## 后果

- **① 对自定义（JAR / Groovy）插件是破坏性变更**：POST 相位的观察逻辑必须写成 `chain.execute(exchange).doOnSuccess(...)`（洋葱后置段）——不能假设「execute 被调时响应状态已就绪」，execute 被调时转发尚未发生。靠 `mutate().response()` 做响应改写的插件在本引擎任何相位都不可达，必须迁移到晚绑定桥。
- **② 滚动升级注意**：`plugin_phase` 列删除后，旧版网关的配置轮询 / 装载会报错，窗口内旧网关只按内存里最后一份配置转发（流量不断、配置变更不收敛）——admin 升级（自动跑 Flyway `V1.8.0`）后须**立刻**升级网关，把窗口压到最短。
- **③ 存量 `-post` 行由 Flyway `V1.8.0` 合并**：成对行合并为一行（观测类任一半启用即启用、cache 两半都启用才启用），升级后插件行数减少；指向 `-post` 行的绑定改指合并后的行。
- **④ 旧快照 / 导入包里指向 `-post` 行的绑定在回滚 / 导入时被跳过**（`-post` 不是合法 plugin_id）——回滚前先看 dry-run 差异。
- **⑤ 监控数字会变**：命中 / 鉴权拒绝 / Mock 短路现在进 latency 计时与日志（旧模型整条 POST 链不跑）——对比历史基线时注意口径断点。
- **⑥ retry / circuit-breaker 从本版起真正生效**（旧模型对上游故障结构上不可达）：存量启用了它们的路由行为会变——升级前盘点启用清单。
- **⑦ 可观测类插件要排在短路插件外侧才看得到短路请求**：全局行天然在外侧（单链装配全局在前）；路由绑定的观测插件注意把 sort_order 排在鉴权 / Mock 之前（更小）。

## 与其它 ADR 的关系

- **ADR-014（插件链作用域隔离）不变**：全局位 + 绑定位的两段装配即单链的「外圈 / 内圈」，GLOBAL 行不进绑定、绑定不重复全局的口径原样保留。
- **S11-4d（runner 边界传播）/ S11-4e（晚绑定桥）升级为唯一响应改写路径**：链上 mutated exchange 直达转发，响应体改写只走桥。
- **ADR-021（配置缓存无 TTL）不受影响**：单链装配读的仍是同一批显式刷新的配置缓存。
- **ADR-015（失败请求进计量与错误出口统一信封）延续**：错误信封不被 modify-response 的 `statusCode` 改写（见决策 4），502/504/503 信封语义原样。

> 后续修订（S24 插件位置模型，ADR-023）：本文「全局行（GLOBAL）/ 路由绑定行」的两段装配表述由**位置模型**取代——行 = 定义、位置 = `gw_route_plugin_binding` 一行，装配顺序 = 共享段位置（route_id IS NULL，去掉被本路由路由段覆盖的）→ 路由段位置 → 转发；每链位置的生效配置 = 定义配置 ‖ 位置覆盖配置（SPI 新重载 `execute(PluginContext, chain)` + `ctx.config()`）。单链洋葱、短路 / 错误语义、晚绑定桥、去相位等其余决策不变。
