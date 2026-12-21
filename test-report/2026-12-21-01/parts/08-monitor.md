# 业务线 08：监控大盘（monitor）

- 完成时间：2026-12-21T07:31:35Z
- 汇总：13 例 · PASS 9 · FAIL 4 · BLOCKED 0
- 缺陷：D-01（P2，L8-10）、D-02（P2，L8-10）、D-03（P2，L8-11）、D-04（P2，L8-05）、D-05（P3，L8-02）
- 清理：纯只读，未改动任何路由/插件/绑定/条件/布局；终态 DB 与 baseline 逐行一致：routes active 15 | plugins 9 | bindings 10 | conditions 12 | route_version 0 | import_snapshot 0 | layout route-topology v5 md5 `eb2563b3fa02ad7c96c4484c18d0528d`。

## 用例结果

| 用例 | 名称 | 结果 | 说明 |
|---|---|---|---|
| L8-01 | 页面初始加载 | ✅ PASS | `mon-page` 完整渲染，console/page error 0、HTTP≥400 0（仅 SSE 导航 abort，预期）。锚点 30/33 可见；缺 `mon-refresh`（→D-04）、`mon-badges`（无此容器，3 个徽标独立存在）、`mon-source-hint`（无 snapshot 行故合理不显示）。KPI：近24h请求 0 / 当前QPS 0 / 平均P95 — / 错误率 — / 活跃连接 0 / 峰值QPS 6 @ 12-20 15:25；实时摘要 15/0/0「实时」；数据源「Prometheus 实时」；分位退化横幅可见；2 图渲染；donut 空态「暂无状态码数据」；上游 4 行；慢路由 5 行；错误日志 0 条空态。 |
| L8-02 | KPI 单位与数值格式 | ❌ FAIL | 6 卡无 NaN/undefined/异常格式（badFormat=[]），与 API 计算逐项一致（leaf 10/15 行；status 15 行；sumConn 0；SSE 徽标 15/0/0 一致）。D-05：峰值 QPS 取桶 `total_requests` 最大值（6）未换算 QPS，且 1440 宽下第 6 卡被 ellipsis 截断为「6 @ 12-20 …」。 |
| L8-03 | 时间范围切换 | ✅ PASS | 三档选中态 `aria-checked=true` + `.is-active` 互斥正确；请求 1h/1m、24h/1h、7d/1h；API 点数 60/22/70，页面 QPS polyline 60/22/70、延迟 3 线同步；峰值 0 @ 14:26 → 6 @ 12-20 15:25 → 13 @ 12-17 17:25；last-refresh 更新；退化横幅 1h 不显示、24h/7d 显示，与 API 一致。 |
| L8-04 | 自动刷新开关 | ✅ PASS | 关闭：`aria-checked=false`、8s 内 last-refresh 不变（15:25:34）、三源请求 0 条。开启：`aria-checked=true`、4.5s 后 last-refresh→15:25:51、发出 3 请求（traffic-summary/status/gateway-timeseries）。 |
| L8-05 | 手动刷新 | ❌ FAIL | `[data-testid=mon-refresh]` 不存在（count=0）；头部仅 时间范围/Prometheus tag/自动刷新开关，全页唯一「刷新」按钮是错误日志卡 `mon-err-refresh`；无法执行点击→loading→重拉。→D-04。 |
| L8-06 | SSE 状态徽标 | ✅ PASS | 4s 采样恒 `data-state=live`/「实时」，徽标 15/0/0；`GET /v1/monitor/stream?token=<REDACTED>` 200 `text/event-stream`；仅 实时/轮询兜底 两态。安全观察：token 为 431 字符 JWT 置于 query（EventSource 限制），建议改短期 ticket。 |
| L8-07 | 数据源与退化提示 | ✅ PASS | `mon-ts-source`「Prometheus 实时」(prometheus) = API source；`mon-quantile-fallback` 文案与 API `quantile_fallback=true` 一致；`mon-source-hint` 不显示 = traffic 15 行全 prometheus、snapshot 0、degraded 0；无错误条。 |
| L8-08 | 上游健康卡与定位 | ✅ PASS | 4 行：baidu 可达 10ms / sina 可达 6ms / order_service 不可达 / user_service 不可达；`mon-up-bad`「2 个上游不可达」；pbar 50%（264.75/529.5px）；与 status 裸数组逐项一致。定位：baidu→`topology?select=2133464170897809410` 节点 is-selected + rt-side 概览正确；order_service→`?select=-302` 正确；无报错。 |
| L8-09 | 慢路由卡与定位 | ✅ PASS | 5 行：`/demo/**`、user_service、order_service、payment_service、search_service，全部「暂无样本」（API leaf 10 条 p95 全 null，排序一致）；无进度条；`mon-slow-empty` 不显示合理；BACKEND path 为 API 原值 `unknown`。定位 `-204`→rt-side 概览 `/demo/**` 无报错。 |
| L8-10 | 错误日志卡核心交互 | ❌ FAIL | ERROR 默认 0 条空态「暂无错误日志」；WARN 50 行；admin 37 行全 admin；**gateway 50 行混入 admin 行（前 8 行全 admin）→D-01**；搜索 `type` 15 行全含关键词、乱串→空态、清空恢复 50；刷新有 `is-loading+disabled` 并重拉 50 行；**50/50 行时间列「—」→D-02**。 |
| L8-11 | 错误日志交互/定位/链路 | ❌ FAIL | 行展开显示 Logger/Thread/Host；trace 按钮（18）打开链路对话框 1 行，**时间显示「01-01 00:00:00」且缺 app 标签 →D-03**，Esc 关闭；`mon-err-locate`（8）点击→`topology?simulateUrl=/v1/monitor/stream&select=2133463966228357122`，概览「*」，全链路演练结果命中，无报错。 |
| L8-12 | 图表交互与空态 | ✅ PASS | QPS/延迟为静态 SVG（QPS 1 线 22 点；延迟 P50/P95/P99 3 线各 22 点 + 图例）；hover 卡内无 tooltip/`<title>`/圆点/pointer，DOM/文本无变化，cursor=auto（按实际记录）。donut 显示空态「暂无状态码数据」，与 status_codes 合计 0 一致；非空环图本次无数据未覆盖。 |
| L8-13 | 数据一致性 | ✅ PASS | 页面内只读 fetch 比对 traffic-summary/status/gateway-timeseries/error-logs 与页面：diff=[]；KPI、上游 4 行、慢路由 5 行、错误日志 0 行、ts-source、polyline 22 点、峰值前缀 6 全部一致；SSE 首帧 metrics{routes_total:15,error_count:0,total_requests:0} 与徽标 15/0/0 一致。 |

## 缺陷详情与修复意见

### D-01（P2，L8-10）错误日志按应用筛选 gateway 混入 admin（gateway4j-admin）行

- **现象**：`RecentErrorLogService.listRecentErrors` 应用过滤为子串包含 `app.toLowerCase().contains(appNorm)`；`gateway4j-admin` 含 `gateway`，选「gateway」时 admin 行也被返回。实测 `?level=WARN&app=gateway&limit=50` 前 3 行 app 均为 `gateway4j-admin`；页面 gateway 筛选 50 行前 8 行标签为 `admin`；同时 admin=37、全部=50，两桶不互斥。
- **期望**：gateway 仅返回 `gateway4j-gateway` 行；admin 仅返回 `gateway4j-admin` 行，互斥。
- **实际**：gateway 结果含大量 admin 行。
- **修复意见**：改为精确/去前缀匹配 —— `String a = str(item.get("app")).toLowerCase(Locale.ROOT); if (!appNorm.isEmpty() && !(a.equals(appNorm) || a.equals("gateway4j-" + appNorm))) continue;`（或 gateway→gateway4j-gateway、admin→gateway4j-admin 映射后 equals）；补单测断言 gateway 过滤不含 gateway4j-admin。

![D-01](evidence/08-monitor/L8-10-app-gateway.png)

![D-01 admin 对照](evidence/08-monitor/L8-10-app-admin.png)

### D-02（P2，L8-10）错误日志列表时间列全部显示「—」

- **现象**：`/v1/monitor/error-logs` 的 `ts` 经 framework4j 的 Long→String 序列化返回 `"1797838049140"`（string），`ts_iso` 正常。`RecentErrorLogsCard.fmtTime` 直接 `new Date(ts)`，纯数字字符串为 Invalid Date → 返回「—」。50/50 行时间列均为「—」。
- **期望**：显示 `12-21 15:27:29`（MM-DD HH:mm:ss）。
- **实际**：全部行「—」。
- **修复意见**：`fmtTime` 兼容字符串时间戳并优先 `ts_iso`：`const t = typeof ts === 'string' && /^\d+$/.test(ts) ? Number(ts) : ts; const d = t ? new Date(t) : iso ? new Date(iso) : null;`；或在 `http.ts` 对 error-logs 响应把 `ts` 归一为 number；补组件单测。

![D-02](evidence/08-monitor/L8-10-level-warn.png)

### D-03（P2，L8-11）链路日志对话框时间显示「01-01 00:00:00」且 app/logger/thread 缺失

- **现象**：TraceLogStore 原始行为 logstash JSON（`@timestamp`/`logger_name`/`thread_name`/`LOG_FILE`），`RecentErrorLogService.parseRow` 只读 `ts`/`tsIso`/`logger`/`thread`/`app` → 全部落空（ts=0L、ts_iso=""、app=""）。经 Long→String 后 `ts="0"`（truthy），`new Date("0")` 得 2000-01-01 00:00:00。对话框「链路日志 · dd716ce1-…」唯一行显示「WARN 01-01 00:00:00 [业务异常] code=10100…」，无 app 标签。
- **期望**：显示真实时间 `12-21 15:12:51` 与来源 app（admin/gateway）。
- **实际**：`01-01 00:00:00`，app 缺失。
- **修复意见**：`parseRow` 兼容 `@timestamp`（解析 epoch ms 并写入 ts_iso）、`logger_name`→logger、`thread_name`→thread；app 从 `LOG_FILE` 前缀或已知 app 名推断；前端 `fmtTime` 把 `"0"` 视为无效；补 `queryTraceLogs` 单测（logstash 形态行）。

![D-03](evidence/08-monitor/L8-11-trace-dialog.png)

![D-03 行展开](evidence/08-monitor/L8-11-row-expanded.png)

### D-04（P2，L8-05）监控大盘缺少手动刷新控件（mon-refresh 锚点不存在）

- **现象**：`Monitor.vue` 模板无 `mon-refresh` 按钮/图标；头部 `.mon-header-actions` 仅含时间范围分段、数据源 tag、自动刷新开关；DOM count=0，全页唯一「刷新」按钮为错误日志卡 `mon-err-refresh`。用户无法立即刷新，只能等 5s 周期或拨动自动刷新开关。
- **期望**：头部提供 `data-testid="mon-refresh"` 按钮，点击触发 `loadAll()`（traffic-summary + routes/status + gateway/timeseries），有 loading/禁用态，完成后更新 `mon-last-refresh`。
- **实际**：控件不存在，L8-05 无法执行。
- **修复意见**：在 `.mon-header-actions` 追加 `FcButton(data-testid="mon-refresh" :loading="manualRefreshing" @click="manualRefresh")`；`manualRefresh` 置 loading 后 `await Promise.all([loadTraffic(), loadStatus(), loadTimeseries()])`（三个 loadX 返回 Promise）再复位；补单测断言三接口各请求一次且 last-refresh 更新。

![D-04 头部无刷新按钮](evidence/08-monitor/L8-05-no-refresh-control.png)

![D-04 头部操作区](evidence/08-monitor/L8-05-header-actions.png)

### D-05（P3，L8-02）峰值 QPS 卡语义/单位不符且 1440 宽下文本截断

- **现象**：(1) `mon-kpi-peak` 取 gateway/timeseries `max(total_requests)` 直接 `formatHits`，未按桶步长（1h/1m）换算 QPS：24h/1h 显示「6 @ 12-20 15:25」（实为小时桶总请求 6）、7d「13 @ 12-17 17:25」、1h/1m「0 @ 14:26」，标签却为「峰值 QPS」。(2) 1440×900 下第 6 张卡 `.kpi-v`（nowrap+ellipsis）把「6 @ 12-20 15:25」截断为「6 @ 12-20 …」，峰值时间不可读。
- **期望**：显示真实 QPS（桶内请求数/桶秒数）或改标签为「峰值请求数」；1440 宽下峰值时间完整可读。
- **实际**：桶总请求数冒充 QPS；文本被截断。
- **修复意见**：在 `peakText` 中按 `RANGE_PARAMS` 步长（60s/3600s）换算并明确单位，或改 i18n 为「峰值请求」；调整 `.kpi-grid`/`.kpi-v`（缩小字号、允许换行或 peak 卡跨列）避免 1440 截断。

![D-05](evidence/08-monitor/L8-02-kpis.png)

## 环境与清理说明

- 只读线；浏览器 UI 新鲜登录 2 次（主跑 07:24:52Z，补采 header/原始 API 证据 07:28:5xZ，间隔 >3 分钟），未 curl 登录、未复用 state.json。
- 全程 consoleErrors=0、pageErrors=0、HTTP≥400=0，未触发 10001/timeout/429；requestfailed 仅为 SSE `/v1/monitor/stream` 在 SPA 导航/关闭时的 `net::ERR_ABORTED`（预期）。
- 观测：每次离开/刷新监控页，admin 侧都会记一条 WARN「[客户端已断开] … path=/v1/monitor/stream」；WARN 列表首 8+ 行被该噪声占据，建议客户端断开降级为 DEBUG/INFO 或聚合去重。
- 安全观察：SSE URL 携带 431 字符 access JWT（`/v1/monitor/stream?token=…`），建议后续改短期一次性 SSE ticket。
- 数据局限：Redis `gateway4j:tracelog:recent_errors` 200 条全为 WARN（无 ERROR）；traffic-summary p95 全 null（慢路由进度条/红档未覆盖）、status_codes 全 0（非空环图未覆盖）、traffic 全 prometheus（snapshot 提示未覆盖）、SSE 仅观测 live 态（轮询降级未覆盖）。
- 清理：未创建/编辑/删除/发布/下线任何路由、插件、绑定、条件、布局；DB 终态与 baseline.json 逐行比对一致（15|9|10|12|0|0，layout v5 md5 `eb2563b3fa02ad7c96c4484c18d0528d`）；浏览器已关闭，最后停留监控大盘页；已删除 PASS 用例多余截图（保留 28 张证据）。
