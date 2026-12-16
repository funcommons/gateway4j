# BL-C 路由配置与发布 回归报告 R3（HEAD `46828e1`，2026-12-15）

**结论行**：**V3 发布描述 UI【修复生效】**（弹窗描述原文落审计 args_json 铁证 id=660；不填=null；0/200 计数与 200 截断都对）；**V4 条件编辑器【仍缺失】**（EdgeRule 组件退役未接回 + 连线标签整页禁渲染，edgeClick 孤儿不可触达）；**V5 拖线兜 '/'【未修复】**（实测落 PATH CONTAINS '/' pri=1 无警示）；生命周期 9/9 步跑通（1 个脚本断言瑕疵非产品）；D-07/D-09 抽查不回归；清理后基线 10/8/10 完整还原。
- 仓库 main @ `46828e1`（R2-N1/N2 + 发布描述 UI 修复批），栈 9301 admin(PID 47522) / 9300 gateway(47629) / 9302 vite(47652) 全程 UP 未动。任务书所记「47522/47629/47652」实为进程 PID，端口仍 9301/9300/9302。
- 脚本 `/tmp/gw4j-regress3/BL-C/{run,resume,reshoot-dialogs}.mjs`（Playwright chromium 1600×1000，每轮单次 UI 登录共 3 次）；证据 16 张 PNG + 13 份 JSON/TXT 全在 `evidence/`，逐张 Read 验过非白屏。
- 基线（live 口径）：gw_route=10 / gw_route_condition=8 / gw_route_plugin_binding=10 / e2e 活行=0 → 收尾后完全一致（audit_log 新增 17 行为设计内留痕）。

## 一、三个验证项

### V3 发布描述 UI（主验）——【修复生效】
- **a) 填描述发布 → 原文落账**：UI 发布弹窗（`rt-publish-desc` textarea + 标签「变更说明（可选）」+ 0/200 计数，01-publish-desc.png 填 49 字）→ 确认 → 抓到 POST `/v1/routes/bulk-publish` 请求体 `change_description` 与输入原文一致（01-publish-request-body.json）→ 审计行 **id=660 BULK_PUBLISH_ROUTES** args_json = `[{"ids":[2132854167497261057],"changeDescription":"R3-BL-C 发布描述验证：…2026-12-15"}]`（audit-publish-rows.txt）——UI 输入 → 请求体 → 审计三点一致。gateway Config loaded published 7→8（09-publish-log.txt）。
- **b) 不填发布 → 空值语义明确**：副本发布弹窗留空（02-publish-nodesc.png 计数 0/200 + placeholder「简述本次发布改动，将记入审计日志（≤200 字）」）→ 请求体 `{"ids":[…]}` **无 change_description 键**（02-publish-request-body.json hasKey=false）→ 审计 **id=662** `changeDescription:null`。locale 文案即「变更说明（可选）」，可选属设计内行为，非缺陷。
- **c) 计数与截断**：初始 0/200；填入 250 字符 → input 值截为 200、计数「200 / 200」（03-publish-desc-limit.png + 03-publish-desc-limit.json），取消不发布（Escape 关闭验证）。
- **残留观察（不影响生效结论）**：①`RouteService.publishRoute(id, changeDescription, actor)` 方法体内 **changeDescription 完全未使用**，发布事务不落任何版本快照（库中无 publish history 表）——描述唯一落点是审计 args_json；RouteController:311 注释「change_description + actor 透传进发布事务，落版本快照」与实现不符（文档/实现漂移，低危）。②契约 H7b「UI 侧必填 1~200 字」在实现中放宽为「可选」，属产品口径变化。

### V4 条件编辑器——【仍缺失】
- **退役确认（46828e1 未触碰）**：`EdgeRuleDialog.vue`/`EdgeRulePanel.vue` 全仓 0 引用（grep 仅剩 locales 死键 `editEdgeRule` 中英各 1 处，04-v4-v5-grep.txt）。
- **edgeClick 仍是孤儿 emit 且实际不可触达**：TopologyGraph.vue:215/322 有 emit 定义与 label 点击发射，但全仓 0 消费；且 Topology.vue:104 明确传 `:show-edge-labels="false"`（注释「路由拓扑页传 false 保持画布极简」）→ 连线标签**任何状态都不渲染**（R2 是 DRAFT 不渲染，本轮实测 PUBLISHED 也 0 个 `topo-edge-label-*` DOM）→ 点击连线本体验证：edgeClicked=true、点击后弹窗数=0（04-condition-editor.png）。
- 右栏三 Tab（概览/插件/过滤器）无条件编辑区；任意条件（Method/Header 分流）UI 依旧不可产生，唯一 UI 通道仍是拖线（固定 PATH CONTAINS）。

### V5 拖线兜 '/'——【未修复】
- 代码锚点未变：Topology.vue:963 `const targetPath = routeInfo.value.get(target.routeId)?.path?.trim() || '/'`（46828e1 diff 未触碰该函数）。
- 实测：真实拖拽 dispatch `/e2e/blc3/**` → 无 path 服务 e2e_blc3_backend（is-connect-target 命中后 mouse.up）→ toast「操作成功」→ 拓扑 API 返回条件 **`PATH CONTAINS '/' '/' pri=1`**（05-drag-condition.json + 05-drag-condition.png，节点出现 过滤:1 徽标），无任何警示——一次拖线即产生吞全部流量的条件，与 R2 逐字复现；DB 级铁证 = 审计 id=656 ADD_CONDITION `conditionKey:"/"`（audit-new-rows.txt）。

## 二、生命周期 9 步
| 步 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 06 | 新建（host/path/服务一等字段） | ✓ | 06a-service-dialog.png（新建服务：上游地址+服务名称）、06b-rule-dialog.png（新建路径：匹配路径）、06c-created-canvas.png（三节点上画布） |
| 07 | 分发绑子路由 | ✓* | 05 拖线 + **API PUT** 修条件 /e2e/blc3/ pri=2（code=0）——UI 仍无条件编辑器，拖线后修正只能走 API（*与 V4 同根） |
| 08 | SCG 谓词/过滤器行 | ✓ | 08-scg-rows.png：Method=GET 与 StripPrefix=1 画布徽标（过滤:1 谓词:1）+ 右栏行 + API 三处一致 |
| 09 | 发布 | ✓ | V3a 同一动作（01b-published.png 已发布徽标+只读提示）；gateway Config loaded published 7→8、routePredicates 1→2 |
| 10 | API 树核对 | ✓ | 10-api-tree.json：dispatch PUBLISHED path=/e2e/blc3/** predicates=[Method=GET] filters=[StripPrefix=1]、backend DRAFT upstream=127.0.0.1:19099、条件 /e2e/blc3/ pri=2 |
| 11 | 复制 | ✓ | 11-duplicate.png：toast 已复制路由配置，副本 DRAFT 连 过滤:1 谓词:1 + 条件边 |
| 12 | 下线+删除 | ✓ | 副本(PUBLISHED)→下线→删、dispatch(PUBLISHED)→下线→删、backend(DRAFT)→删，5s 撤销窗自然到期；12-offline-delete.png 三条全下画布 |
| 13 | 重名新建被拒 | ✓ | 13-dup-name.png 弹窗红条「路由名称已存在」+ 13-dup-name-evidence.json code=10609（D-09 不回归） |
| 14 | 非法 host 被拒 | ✓ | UI：14-bad-host.png 红条「域名格式不合法…」+ 创建钮禁用；API 直打（snake_case）：10100 + error[] `host FORMAT_INVALID`（14-bad-host-api.json）（D-07 双层不回归） |

## 三、失败与定性（逐条三选一）
- **V3【修复生效】**：46828e1 的 useRouteActions.quickPublish(+changeDescription, skipConfirm) + Topology.vue 发布 FcDialog 两处改动闭环；画布节点菜单与概览面板两条入口都经 onRouteAction → openPublishDialog（onOverviewAction 委派）。【产品修复】
- **V4【仍缺失·产品缺口延续】**：以退役替代接回的状态未变，且 `show-edge-labels="false"` 使 edgeClick 从「孤儿」升级为「不可达」——比 R2 记录的更强证据。【产品缺陷（延续）】
- **V5【未修复·产品缺陷延续】**：`|| '/'` 兜底原样保留，实测复现吞全流量条件无警示。【产品缺陷（延续）】
- **T1 主脚本步 12 中断 → 测试资产问题（非产品）**：resume 前脚本对「PUBLISHED 副本需先下线」传参错误（needOfflineFirst=false）；恢复脚本以正确参数跑通（三删全 true）。教训入 五-②。
- **T2 step12 断言 FAIL → 测试资产问题（非产品）**：remain 过滤把刻意留到清理段的 e2e-blc3-dup.test 也算进去；三处 UI 删除均 nodeCountAfter=0，cleanup 后 remain=0 + DB 复核基线还原。
- **T3 主轮 console/httpAbnormal 计数在脚本崩溃时丢失 → 测试资产问题**：主轮 18 检查点全 OK、无异常记录；恢复轮实测 console error=0、HTTP 异常=0。建议后续脚本把 console/http 增量落 checkpoint（随步持久化）。
- 无新增产品级崩溃/错误码回归；audit_new 17 行全为 CREATE/UPDATE/PUBLISH/OFFLINE/DELETE/CONDITION 设计内动作。

## 四、优化观察（不属缺陷，延续 R1/R2 编号续记）
- **O7 发布弹窗描述仅入审计、发布事务不落版本快照**：若产品预期「发布历史可追溯」，现状删路由后描述随审计老化，不可按路由回看（建议接 gw_route 版本元数据或独立 publish history）。
- **O8 拖线成功 toast「操作成功」未指明落在哪个条件**：V5 场景下用户不知道自己刚创建了 `PATH CONTAINS /` 的吞全流量条件；建议 toast 里带条件摘要或在无 path 目标时给出警示（与 V5 同根的产品化建议）。
- **O9 复制副本 displayTitle 与原路由同 path**（R2 ⑥ 延续）：本轮副本 `/e2e/blc3/**`（草稿）与原 `/e2e/blc3/**`（已发布）仅靠状态徽标区分。

## 五、环境备注（供后续线复用）
- **登录**：3 次 UI 登录（main/resume/reshoot 各 1 次），间隔充裕，**无 429**；未触发 auth boot 刷新竞态（无主动 reload）。
- **① 端口/PID**：任务书「9301 admin=47522」格式的数字是 PID；探活用 lsof -iTCP -sTCP:LISTEN 直接看端口，curl 根路径 404 是 API 服务正常态。
- **② FcDialog 发布弹窗（46828e1 新）**：`rt-publish-desc`/`rt-publish-confirm`；el-input testid 落在原生 textarea 上（fill 直用）；Escape 可关（cancel 兜底 `.el-dialog__footer button:visible` hasText 取消）；确认后走 bulk-publish 无二次 fcConfirm（skipConfirm=true）。
- **③ 截图时序坑（本轮新踩）**：rcd-* 输入在 dialog 隐藏挂载时也能 waitForSelector 命中（R2 已知 hidden 非 detached），本轮 06a/06b 在 `waitForSelector('[data-testid=rcd-dialog]')`（默认 visible 语义下仍拍到已提交态）后截图漂移——补拍法：waitForSelector 加 `:visible` + sleep 900ms 再拍（reshoot-dialogs.mjs 即此法，一次成功且 0 残留）。
- **④ 审计取证**：动手前记 `select max(id) from audit_log`（本轮 651），事后 `where id > 651` 只看增量；BULK_PUBLISH_ROUTES 的 args_json = 请求体数组序列化（含 changeDescription 字段，不填为 null）。
- **⑤ 网关日志**：`/tmp/gw4j-stack/gateway-9300.log`（stdout 重定向），Config loaded 行含 routes/published/conditions/plugins/bindings/routePredicates/routeFilters 全量计数，发布/下线/删除各有一次 reload 时间线可对齐。
- **⑥ API 直打全局 snake_case**（route_type/upstream_url/change_description）沿用 R2 结论；创建成功返回裸 Route 体，失败才是信封。
- **⑦ 删除语义**沿用 R2：仅 DRAFT/OFFLINE 可删、确认后乐观移除 + 5s 撤销窗自然到期真删、dispatch 删除级联带走条件边。

## 六、清理核对
| 项 | 动手前 | 收尾后 |
|---|---|---|
| gw_route live (is_deleted=0) | 10 | **10** ✓ |
| gw_route_condition 行（物理删，无软删列） | 8 | **8** ✓ |
| gw_route_plugin_binding live | 10 | **10** ✓ |
| e2e_blc3 / e2e-blc3 / /e2e/blc3 活行 | 0 | **0** ✓（dup.test、backend、dispatch、copy 四条全清；reshoot 复核 leftover=0） |
- audit_log 新增 17 行（id 652–668）：BULK_PUBLISH_ROUTES ×2（V3a 带描述 id=660 / V3b 空 id=662）、PUBLISH_ROUTE 0（UI 发布走 bulk 通道）、其余为 CREATE/OFFLINE/DELETE/CONDITION/DUPLICATE 设计内留痕，非物理清。
- test-report/：本轮**未新增目录**（全程 node 直跑 Playwright，未跑 npx playwright test；既有 2026-12-15-05/06 为他线产物未动）。
- 现场保留：run.mjs / resume.mjs / reshoot-dialogs.mjs、run.log / resume.log / reshoot.log、checkpoint.json（21 检查点，1 FAIL=脚本断言瑕疵 T2）、summary.json、17 PNG、audit-publish-rows.txt（V3 铁证）/ audit-new-rows.txt / 04-v4-v5-grep.txt / 09-publish-log.txt、01/02-publish-request-body.json、05-drag-condition.json、10-api-tree.json、13-dup-name-evidence.json、14-bad-host-api.json、03-publish-desc-limit.json，均在 /tmp/gw4j-regress3/BL-C/。
