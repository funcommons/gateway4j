# 业务线 05 — 路由调试与诊断工具链（debug-tools: dry-run trace / upstream probe / guardrail diagnostics）

- 执行时间：2026-12-21（UTC 05:37:18–05:37:49），headless chromium 1440×900，浏览器 UI 登录 1 次（无 429 / 无被踢；L5-11 补证另 1 次）。
- 结果：**12 例：PASS 10 / FAIL 2 / BLOCKED 0**；缺陷 **D-01/D-03/D-05（P2）+ D-02/D-04（P3）**。
- 环境：console error 0、pageerror 0、HTTP≥400 0、requestfailed 0；全程只读（10 次 dry-run 触发共 20 个 route-simulate 请求 + 5 个 upstream-probe）。
- 证据目录：`evidence/05-debug-tools/`；明细：`parts/05-debug-tools.json`。

## 用例结果

| 用例 | 名称 | 结果 | 耗时(ms) | 要点 |
|---|---|---|---|---|
| L5-01 | 调试/试跑入口发现与打开 | PASS | 2300 | 唯一入口=工具条「谁会接这个 URL？」（rt-who-method/inp/go，回车同触发；无节点菜单/快捷键）；打开 `rt-dryrun-overlay`：loading「正在演练请求链路…」→ 结果卡；每次点击 2 个重复 simulate（D-02） |
| L5-02 | dry-run 输入校验 | PASS | 4033 | 空 URL/纯空格：rt-who-go disabled、强制点击+回车 0 请求；无路径语法校验，「not-a-path with space」→ 后端补 `/` 命中 `*`（上游地址列误显请求路径，D-03） |
| L5-03 | dry-run 命中已发布路由 | PASS | 876 | GET /baidu/hello → 已命中；链 网关→/baidu/**→https://www.baidu.com；StripPrefix=1 → https://www.baidu.com/hello；插件 3 个共享段（日志/跟踪/指标 EXECUTE）；与基线一致；首个响应 49ms |
| L5-04 | dry-run 分发路由链路 | **FAIL** | 2525 | /sina/foo 链止于 网关→*→/sina/**（两跳 DISPATCH），未到后端 sina、上游地址显 `/foo`（D-01）；/api/user/hello 固定 `headers={}` 命中 `*` 无目标，无法测 Host=-100（D-05） |
| L5-05 | dry-run 未命中 | **FAIL** | 1294 | DELETE /reg21-nomatch-xyz 被根 `*` 兜底命中：绿色「已命中」+ 上游地址 `/reg21-nomatch-xyz`，卡内无未解析提示，未命中态不可达（D-03） |
| L5-06 | dry-run 结果卡交互 | PASS | 2941 | 延迟 1.3s 捕获 loading；重跑 /sina/foo→/baidu/hello 结果完整覆盖；`dry-run-close` 关闭浮层（工具条结果条保留，输入变化才清除） |
| L5-07 | 上游探测（-301 不可达） | PASS | 2458 | 选 `topo-node-backend--301`（user_service/8081）→ 按钮「探测中…」→ danger「不可达：Connection refused」；API reachable=false, latency_ms=1 |
| L5-08 | 上游探测可达/不可达对比 | PASS | 2275 | baidu 后端：可达「200 · 33ms」（API 52ms）；-302：不可达「不可达：Connection refused」；切换节点旧结果自动清空 |
| L5-09 | diagnostics 徽标与 API 一致 | PASS | 77 | 5 个徽标（-100 告警:2 ERROR、-202 告警:1 ERROR、*/sina**/-101 告警:1 WARN）与 `GET /v1/routes/diagnostics` total=6 逐节点数量/严重级/title 完全一致 |
| L5-10 | diagnostics 详情展开 | PASS | 2582 | UX 发现：无内建明细入口；徽标 `<span>` 不可聚焦、`cursor:pointer` 但点击仅选中节点，悬停仅原生 title 多行文本；侧栏无诊断区（D-04） |
| L5-11 | 诊断准确性抽检 | PASS | 1 | 独立重算：-100→-203、-202→-303 两条 DRAFT_OR_OFFLINE_TARGET(ERROR) 全中；草稿 -203/-303/-304 与正常发布路由 0 告警；PATH_SHADOWING 仅 -100/-101//sina/**；* 钉钉 WARN 属实；无漏报/误报 |
| L5-12 | 非功能与稳定性 | PASS | 5456 | dry-run ×2：41/44ms 结果一致；probe ×2：20/20ms 结果一致；切换节点清空旧结果；终态 16 节点、无浮层/弹窗/撤销条 |

## 缺陷详情

### D-01（P2 · L5-04）dry-run 命中链与 URL 预览只解析一跳分发，嵌套分发在第二跳 DISPATCH 截断
- **现象**：`GET /sina/foo` → `matched_chain=[Gateway, *(DISPATCH), /sina/**(DISPATCH)]`，`dispatch.resolved_target=/sina/**`，`url_transform={rewritten_path:/foo, applied_filters:[StripPrefix=1], final_upstream_url:null}`；未继续解析 `/sina/**` 自身条件（condition 90 → 后端 `https://www.sina.com.cn`）。卡片「上游地址」由 `finalUrl` 回退 `rewritten_path` 显示 **`/foo`**。
- **期望**：沿分发条件递归解析（≤5 层、防环），链为 网关→*→/sina/**→https://www.sina.com.cn，上游地址 `https://www.sina.com.cn/foo`；无真实上游时不得把重写路径当上游。
- **修复意见**：`RouteSimulateService.resolveDispatch` 解析到 DISPATCH 目标时递归求值（visited+深度上限），`resolveMatchedRouteChain` 追加完整链，`buildUrlTransform` 沿全链累积过滤器与 upstream；卡片 `finalUrl` 去掉 `rewritten_path` 回退（同 D-03）；补嵌套分发单测。

![L5-04 嵌套分发结果卡（链止于 /sina/**，上游地址 /foo）](evidence/05-debug-tools/L5-04-sina-result-card.png)
![L5-04 /api/user/hello 无 Host 输入只命中 *](evidence/05-debug-tools/L5-04-api-user-no-host.png)

### D-02（P3 · L5-01/L5-03/L5-05/L5-12）每次触发 dry-run 发 2 个重复 route-simulate，双处理器竞态选节点
- **现象**：点击 `rt-who-go`/回车同时触发 `TopologyToolbar.runWho` 与 `Topology.onToolbarClick/onToolbarEnter→runDryRun`，每例发出 2 个相同 `POST /v1/monitor/route-simulate`（全程 20 次）；两处各自 `selectRouteNode`（工具条选赢家路由 `/baidu/**`、页面选 `resolved_target` baidu 后端），最终选中节点竞态；并存工具条结果条与浮层结果卡两套 UI。
- **期望**：一次操作 1 个 simulate 请求、单一结果与选中归属。
- **修复意见**：工具条只 `emit('who',{path,method})`，由 `Topology.vue` 单次调用并派生结果卡与摘要条；移除重复的 click/Enter 委托监听；单测断言请求次数=1。

![L5-01 浮层打开（左侧链与右侧选中节点）](evidence/05-debug-tools/L5-01-overlay-open.png)

### D-03（P2 · L5-05/L5-02/L5-04）「命中兜底分发但无后置目标」显示绿色已命中并把请求路径当上游地址，卡内无提示
- **现象**：根路由 `*`（path=/**、sort_order=2）兜底一切请求，`DELETE /reg21-nomatch-xyz`、`GET /api/user/hello`、`not-a-path with space` 均 `matched=true, route=*, resolved_target=null`；结果卡绿色「已命中」、链 网关→*、`DryRunResultCard.finalUrl` 回退 `rewritten_path` 把请求路径显示为「上游地址」（`/reg21-nomatch-xyz`、`/api/user/hello`、`/foo`），卡内无「未解析到后置路由/线上 404/50202」提示（仅工具条 `rt-who-no-target` 有）；`dry-run-unmatched` 分支基线不可达。
- **期望**：DISPATCH 无目标时结果卡用 warning 态并明确提示未解析目标；「上游地址」仅在真实 upstream 存在时展示。
- **修复意见**：`DryRunResultCard` 增加 `noTarget` 判定（`matched && route_type==='DISPATCH' && !dispatch.resolved_target`），状态标签「已命中·未解析目标」+ 说明行；`finalUrl` 去掉 `rewritten_path` 回退，重写后路径单独显示；补 Vitest 用例。

![L5-05 结果卡：已命中 + 上游地址显示请求路径](evidence/05-debug-tools/L5-05-nomatch-card.png)

### D-04（P3 · L5-10）诊断明细仅原生 title 悬浮提示，徽标不可交互、侧栏无诊断面板
- **现象**：`topo-diag-count--100` 等为 `<span>`（无 role/tabindex/aria-label），`cursor:pointer` 但点击仅冒泡选中节点（dialogs/drawers/popovers=0）；悬停无 popper DOM，仅原生 title 多行文本 `[title] detail -> suggestion`；选中 -100 后侧栏仅 概览/过滤器/插件/历史版本，无诊断区。原生提示不换行/不可复制/键盘与触屏不可达。
- **期望**：可点击/聚焦的徽标或侧栏「诊断」分栏展示 severity/route/detail/suggestion 与定位。
- **修复意见**：徽标改 `<button>` + `aria-label`/`aria-haspopup`，点击开 FcPopover 或侧栏诊断区渲染 `diagnosticsByRoute[id]`；保留 title 降级；支持 Esc 关闭。

![L5-10 选中 -100 侧栏无诊断明细](evidence/05-debug-tools/L5-10-node-100-selected-sidebar.png)
![L5-09 带诊断徽标的拓扑（-100 告警:2、-202 告警:1 等）](evidence/05-debug-tools/L5-09-topology-badges.png)

### D-05（P2 · L5-04）dry-run 表单仅 method+path、请求体固定 `headers:{}`，Host 谓词路由无法演练
- **现象**：`Topology.runDryRun` / `TopologyToolbar.runWho` 调 `routeSimulate` 固定 `headers:{}, query:{}`；无 Host/Headers/Query/Body 输入；后端缺省 Host 回落 localhost。`-100`（Host=api.example.com→-201→-301）与 `-101`（*.demo.example.com→-204→-302）均依赖 Host，导致 `/api/user/hello` 只命中 `*` 且无目标（且 -100/-101 被根 `*` 遮蔽，诊断已报 PATH_SHADOWING）。
- **期望**：演练表单可填 Host/Headers/Query（或解析完整 URL 的 Host）并透传，覆盖 host 路由分发树。
- **修复意见**：干跑面板增加可选 Headers（Host 快捷项）/Query/Body 并透传 payload；`http(s)://` 输入自动拆 host/path 写入 `headers.Host`；同步 whoSimulate 单测。

![L5-04 /api/user/hello 演练结果](evidence/05-debug-tools/L5-04-sina-nested-dispatch.png)
![L5-11 诊断 API 实测响应摘要](evidence/05-debug-tools/L5-11-diagnostics-api-summary.png)

## 清理与基线核对

- 全流程只读：dry-run/probe/diagnostics 均为只读 GET 或未落库的 POST；**未创建/编辑/删除/发布/下线任何路由、插件、绑定、条件或布局**。
- DB 前后完全一致：**routes active 15**（all 156）｜**plugins active 9**（all 10）｜**bindings active 10**（all 20）｜**conditions 12**｜**route_version 0**｜filters_active 4、predicates_active 1｜layout `route-topology` **v5** md5 `eb2563b3fa02ad7c96c4484c18d0528d`。
- 终态 DOM：topoNodes=16、无 overlay/弹窗/抽屉/撤销条；已删除 3 张 PASS 草稿截图，证据目录保留 26 张。
- attempt1（`/tmp/gw4j-regression-20261221/lines/05-debug-tools/attempt1/`）因 QA 脚本未清空 L5-01 遗留输入、未解包 route-simulate 裸 Map 致 L5-02 假失败，已作废；正式结果取 attempt2。

![清理后拓扑终态](evidence/05-debug-tools/L5-cleanup-topology-final.png)

## 环境与观测（非缺陷）

- 接口实际路径：dry-run 走 `POST /v1/monitor/route-simulate`（返回裸 JSON，非 ApiResponse 信封）；测活走 `POST /v1/monitor/upstream-probe`（ApiResponse；data 字段为 reachable/status_code/latency_ms/error/upstream_url，无 method/checked_at）。
- 种子 `*`（path=/**、sort_order=2、无谓词）兜底全部请求 → dry-run 未命中分支不可达；`/baidu/**`（sort_order=0）优先直达分发→后端；`/sina/**`（sort_order=3）被 `*` 抢先（PATH_SHADOWING 属实，simulate 实测 /sina/foo 首命中 `*`）。
- loading 态用 `page.route` 注入 1.3–1.4s 延迟捕获（未改产品）；L5-07 API 实测 32ms 级。
- 外网：https://www.baidu.com HEAD 200（33ms）；localhost:8081/8082 Connection refused；失败文案「不可达：<JDK 英文原因>」前缀明确。
- L5-09 徽标 title 与 cursor、工具条 `rt-who-result` 关闭浮层后保留等交互细节已记入对应用例与 D-04。
- L5-11 证据截图为补证会话浏览器内实测 `GET /v1/routes/diagnostics` 响应的渲染摘要（原始响应 `/tmp/gw4j-regression-20261221/lines/05-debug-tools/supp-diagnostics.json`）。
