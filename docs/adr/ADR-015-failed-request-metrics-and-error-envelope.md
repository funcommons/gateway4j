# ADR-015：失败请求进计量与错误出口统一信封

## 状态

已采纳（2026-12-02，S17-B1/B2；契约 §15）

## 背景

第四轮巡检 D-1：真实 502 流量对监控不可见——`MetricsPlugin` 只在成功路径记 `request.latency` 计时器（命中数与状态码分布的唯一来源），转发失败只加错误计数器。读码纠正后更糟：错误路径其实已记计时器，但 status 标签取的是**尚未渲染的缺省 200** → 失败请求被记进 **2xx 桶**。S-11：无匹配路由的 404 由 Boot `DefaultErrorWebExceptionHandler` 出 Spring 原文（`{"message":"Not Found: No static resource …"}`）。D-2：分发「分支未命中 / 目标未注册」被 Netty 兜底误报成 502「上游连接提前关闭」。候选方案：

1. 插件自行判断最终状态：最终状态在插件链内不可知（由最外层 filter 写出）
2. 各错误出口各自造信封：分类逻辑多源、口径漂移
3. 分类逻辑单一来源（`UpstreamFailure.classify`）+ 引擎把最终状态回灌给插件 + 各出口统一信封

## 决策

采用方案 3：

- **失败请求进计量**：引擎 `PluginExecutionFilter` 在 POST 链错误路径上除 `FORWARD_ERROR_ATTR` 外再设 `FORWARD_STATUS_ATTR`（复用 `UpstreamFailure.classify`，分类不到兜底 502）——**单一来源**；`MetricsPlugin` 读它记计时器，status 标签 = 最终写出的 502/504
- **快照 5xx 拆分**：Redis 快照原只写 errors 合计、admin 一律记 c4xx → 快照加 `errors_5xx`，admin `c5xx = errors_5xx`、`c4xx = errors − errors_5xx`
- **无路由 404 统一信封**：`{code:40400 ROUTE_NOT_MATCHED, "无匹配路由", trace_id}`——落点在 gateway-boot 既有 `GatewayErrorAdvice`，因为 `NoResourceFoundException` 产生于 DispatcherHandler 层、过滤器链不执行，最外层 filter 拦不到（读码纠正）
- **分发错误语义**：无分支命中 → 404 `{code:40401, "分发路由无匹配分支"}`；分支目标未注册（草稿 / 未发布 / 不存在）→ 502 `{code:50202, "分支目标未注册：{目标名}"}`——都在 `DispatchRoutingFilter` 内直接写出信封，不落 Netty 兜底；既有「目标 upstream 无效」502 并入 50202 文案

## 理由

- 计量的价值在「失败可见且分对桶」：status 标签错了比没有更糟（502 被记进 2xx）
- 错误码语义收敛到三个：40400（网关无人接）、40401（分发无人接）、50202（接了但目标没就绪）——调用方据此可区分「路径错了」与「目标没部署」
- 分类逻辑只写一次（classify），插件计时器与错误出口映射都消费同一份结果；调试台只预测的转发预览文案（S-5）也与真实错误同口径

## 后果

- **正面**：失败请求 hits / errors / c5xx 三口径齐全；404 / 分发错误不再出 Spring 原文或误报文案
- **负面（诚实边界）**：分发两个错误出口与无路由 404 **仍不进网关计量**——`DispatchRoutingFilter` 在 `PluginExecutionFilter` 之前自答、未命中在过滤器链之前 fail-fast，插件链无挂点；要「无路由桶 / 分发失败桶」需单独立项（契约 §15 遗留池）。显式 200 + 上游错误的极端场景仍会被映射（Netty 无法区分显式 / 缺省 200）
- **被否决**：方案 1（插件链内拿不到最终状态）；方案 2（多源分类必漂移——B2 落地前主干对无命中已自答 404 裸文案、与信封体系脱节即证据）；在 UpstreamErrorMappingFilter 拦 404（DispatcherHandler 层异常过滤器链不执行，落点必然在 ErrorWebExceptionHandler 级）
- **实播证据**：契约 §15 S17-B1/B2（`f835389`；实播 `/nothing` 404/40400；`/api/other` 404/40401；`/api/pay/3` 502/50202 含 payment_service；新路由 3 次 502 → hits 3 / errors 3 / c5xx 3，补丁前 c4xx 3）
