# BL-C 路由配置与发布 回归报告 R2（HEAD `54c93e0`，2026-12-15）

**结论行**：**上轮 2 条缺陷修复均生效（D-07 非法 host 双层拦截 / D-09 重名 10609），三个缺口 1 部分修复 2 未修复**；生命周期 12/12 步全跑通；全程产品侧 console error 0 / 意外 4xx-5xx 0；登录限流未触发；基线 10/8/10 完整还原。
- 仓库 main @ `54c93e0`（QA 修复批），栈 9301/9300/9302 全程 UP（16:53 部署版，未动）。脚本 `/tmp/gw4j-regress2/BL-C/run.mjs`（Playwright chromium 1600×1000，单 context 单次 UI 登录 + 页内 fetch API 取证），排障 16 轮后终轮 22 检查点全 OK（checkpoint.json）。
- 证据 21 张 PNG + 9 份 JSON + publish-log.txt，逐张 Read 验过，全在 `/tmp/gw4j-regress2/BL-C/evidence/`。

## 一、五个验证项（上轮发现复核）

### V1【D-07 非法 host】——修复生效（双层）
- **UI 层**：RouteCreateDialog 新增 HOST_RE（54c93e0），三样本（空格+中文 / 纯中文 / 314 字符）全部当场红条「域名格式不合法（支持 *、*.example.com 或合法域名，不含空格/中文）」+ 创建钮禁用，无一能提交（01-host-invalid.png）。
- **后端层**（API 绕过 UI 直打，snake_case）：envelope 10100「请求参数错误」+ error[] 字段级语义——空格/中文样本 `host FORMAT_INVALID 域名格式不合法…`；超长样本双错 `FORMAT_INVALID` + `OUT_OF_RANGE 域名最长 255 字符`（01-host-invalid-api.json）。**合法 host 对照组创建成功**（拦截非误伤）。
- ⚠️ 取证修正：首轮探针误用 camelCase(routeType)，因**全局 snake_case 契约**被 `route_type REQUIRED_MISSING` 拒——该 10100 与 host 无关，已作废重测；后端契约是 snake_case（route_type/upstream_url），测 API 直打时必须用蛇形字段。

### V2【D-09 重名路由】——修复生效（10609）
- 表单新建重名 host（e2e-blc2-dup.test 第二次提交）：POST 响应 envelope `code=10609 message=路由名称已存在`，UI 弹窗红条同步显示「路由名称已存在」（02-dup-name.png + 02-dup-name-evidence.json）。
- 代码锚点：RouteService.java:342-348 显式预检抛 ROUTE_NAME_CONFLICT（注释即「D-09：…不落通用 DB 唯一键兜底 10106」）。上轮「10106 兜底文案」已消除；与 batch/导入路径（BL-B 实测）现已同码 10609。注意：本项测的是**表单新建**路径，与 BL-B 报的「导入同名种子包 10106」不是同一条代码路径。

### V3【缺口① 发布描述】——部分修复（API 通道生效，UI 未接）
- **API**：POST /v1/routes/{id}/publish 带 `change_description` → code=0 发布成功，audit_log `PUBLISH_ROUTE` args_json 完整落 `{"changeDescription":"R2-BL-C 回归发布：验证 change_description 通道"}`（03-publish-desc-api.json + DB audit 实拍）。
- **UI**：发布入口 quickPublish 仍 = 纯确认框，**无任何描述输入**（补拍 03-publish-desc.png：确认框 inputCount=0、仅 取消/确认 两钮；03-publish-desc-dialog.json）；审计侧 UI 发布走 `BULK_PUBLISH_ROUTES`，args `changeDescription:null`。代码：useRouteActions.quickPublish → bulkPublishRoutes([id]) 无第二参。
- 契约 H7b「UI 必填 1~200 字」仍未回接；结论 = API 能力在、UI 缺口未修。

### V4【缺口② 条件编辑器】——未修复（以退役方式关闭）
- 54c93e0 将 EdgeRuleDialog.vue（-289 行）/ EdgeRulePanel.vue（-591 行）整体删除，**未接任何新消费方**；路由右栏三 Tab（概览/插件/过滤器）无条件编辑区（04-condition-editor.png）。
- TopologyGraph 新增 `edgeClick` emit（连线标签可点击设计）但全仓 0 消费（孤儿 emit）；本轮画布连线标签 DOM 数=0（`topo-edge-label-*`），force 点击后 0 弹窗（V4-edgeclick ckpt）。
- UI 产条件仍只有「拖线」一条路（固定 PATH CONTAINS 目标 path）；任意条件（如 Method/Header 分流）UI 依旧不可产生，只能 API。

### V5【缺口③ 拖线兜 '/'】——未修复
- Topology.vue onEdgeConnect：`targetPath = routeInfo.path?.trim() || '/'`（54c93e0 未触碰）。实测拖 dispatch → 无 path 服务：拓扑 API 返回条件 `PATH CONTAINS '/' '/' pri=1`（05-drag-condition.json + DB gw_route_condition 行实拍），即拖一次就落一条吞全部流量的条件，无任何警示。
- 附带发现：画布 hint「连线标签为匹配路径」与实现不符——DRAFT 路由连线标签 DOM 数=0（不渲染），拖完连「匹配路径」提示都看不到；拖拽过程画布会自动平移，固定坐标落点必失（自动化坑，见 五-②）。

## 二、生命周期 12 步（上轮同款全量回归）
| 步 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 1 | 新建窗体 host/path 一等字段 | ✓ | 01-create-dialog.png（域名）/ 01b-create-rule-dialog.png（路径） |
| 2 | 服务节点 e2e_blc2_backend | ✓ | 02-backend-node.png（toast 路由已创建 + 概览 upstream 127.0.0.1:19099，DRAFT） |
| 3 | 分发 /e2e/blc2/** 绑 backend | ✓* | 03-dispatch-bind.png / 03-dispatch-bound.png；拖线后条件恰 1 条（*拖线落 '/' → API PUT 修成 /e2e/blc2/ pri=2，code=0；与上轮同口径，见 V5） |
| 4 | SCG 谓词 Method=GET + 过滤器 StripPrefix=1 | ✓ | 04-scg-rows.png（画布 chip 过滤:1/全谓词:1 + 面板行 + API 三处一致）；谓词/过滤器分栏仅 nodeRole=rule 的路由显示 |
| 5 | 发布 dispatch | ✓ | 05-publish；gateway 日志 Config loaded：published 7→8、routePredicates 1→2、routeFilters 1→2（publish-log.txt） |
| 6 | API 树核对 | ✓ | 06-api-tree.json：dispatch PUBLISHED path=/e2e/blc2/** predicates=[Method=GET] filters=[StripPrefix=1]；backend DRAFT upstream 对；条件 /e2e/blc2/ pri=2 |
| 7 | 复制 dispatch | ✓ | 07-duplicate.png（toast 已复制路由配置，副本 DRAFT 连 SCG 行一起复制） |
| 8 | 副本发布→下线 | ✓ | 08-offline.png（UI quickPublish→PUBLISHED→rt-act-offline→OFFLINE；PUBLISHED 只读提示「已发布状态为只读，如需修改请先下线」显隐矩阵正确） |
| 9 | 删副本→dispatch（先下线）→backend | ✓ | 09-delete.png；5s 撤销窗自然到期真删（点撤销=恢复，勿点）；API 树三条 gone |
| 10 | 重名新建被拒 | ✓ | 同 V2（10609） |
| 11 | 非法 host 被拒 | ✓ | 同 V1 |
| 12 | 空路径被拒 | ✓ | 12-validation.png：创建钮禁用 + blur 后字段级红条「匹配路径不能为空」——上轮 O2「空路径无文案」已顺带修复 |
- console error 4 条全部 = 脚本自身探针打 `GET /v1/routes/{id}/decision-tree` 对 DRAFT 路由的 404（GlobalExceptionHandler「资源不存在」WARN；**附带发现：decision-tree API 只认已发布路由，DRAFT 404**——UI 本身不调它，无用户影响）；产品侧 console error 0，意外 4xx/5xx 0。

## 三、套件处置（03 / 12）
- **03-routes.spec.ts：不跑（测试资产过时，grep 留证 spec-anchor-grep.txt）**。最后触碰 b833d10（S21-F10），54c93e0 未重写；仍钉 wizard-step-1 / pub-publish-btn / pub-desc-input 等旧锚点 6 处，而被测路由 /v2/routes 列表页、/v2/routes/wizard、/v2/publish/:id 均已从 router 删除（现 router 仅 4 页：topology/plugins/plugins-editor/monitor）。src 内 pub-*/qa-publish-* 锚点 0 命中。
- **12-scg-routes.spec.ts：不跑（同上）**。最后触碰 b833d10，未重写；导航目标 `/v2/routes/new`（ScgRoutesForm.vue）页面文件已不存在、路由已删，登录后直达 404 NotFound。scg-* testid 虽在 RouteEditForm.vue/plugins/Editor.vue 等未挂路由的组件里仍有 8 处，但 spec 的入口页面已死。建议：两条 spec 随 UI v2 正式退役或重写并入 13-route-topology，避免 CI 误跑。
- 13-route-topology.spec.ts（12-14 更新，锚点对新 UI）不在本轮任务书范围，未跑。

## 四、失败与定性（逐条三选一）
- **F1 发布描述 UI 缺口（V3）→ 部分修复**：API 通道 + 审计落账已生效；UI quickPublish 未传 changeDescription（audit changeDescription:null 铁证）。属产品缺口余项，非阻断。
- **F2 条件编辑器缺失（V4）→ 未修复（产品缺口）**：以退役替代接回，任意条件 UI 不可产生；拖线固定 PATH CONTAINS 是唯一 UI 通道。
- **F3 拖线兜 '/'（V5）→ 未修复（产品缺口）**：无警示地产生吞全流量的条件；且 hint 文案「连线标签为匹配路径」在 DRAFT 上不渲染，文案与实现不符（文案缺陷叠加）。
- **F4 V1 首轮探针误报 → 测试资产/方法问题（非产品缺陷）**：camelCase 字段被全局 snake_case 契约拒（10100 REQUIRED_MISSING），与 host 校验无关；已按蛇形重测定性为修复生效。此坑对本线后续 API 直打类用例（含其他业务线）均适用。
- **F5 decision-tree 对 DRAFT 404 → 产品行为疑点（低危，记录不裁）**：V2 聚合 API 只认已发布路由；若产品预期「草稿也能看决策树」则为缺陷，待裁决。
- 无新增产品级崩溃/错误码回归；D-02~D-12 中属本线验证范围的 D-07/D-08（POST 带 filters 与 PATCH 同口径，代码在 RouteController create 分支确认）/D-09 均落地。

## 五、环境备注（供后续线复用）
- ① 右栏「概览/插件/过滤器」是分栏头：**点击=收起**，默认全展开；自动化必须先探测 rt-filter-panel / rt-overview-actions 可见再操作，盲目点击会把面板收起来（本轮 2 次误踩）。
- ② 拖线连接：拖拽中画布自动平移导致固定坐标落点失败；稳赢打法 = 每步 move 后重读目标 boundingBox + 探测目标节点 `is-connect-target` class 出现再 mouse.up（12 步内必命中）。
- ③ fcConfirm / FcDialog 有 ~300ms 淡入：waitForSelector visible 后立即截图会拍到空帧；等 800ms 再拍（03-publish-desc.png 补拍即此法）。el-dialog 关闭后 rcd-dialog 仍挂载（hidden 非 detached）；danger 变体确认钮是 el-button--danger，选择器用 `.fc-confirm-dialog .el-button` last。
- ④ 路由 API 全局 snake_case（route_type/upstream_url/change_description）；创建成功返回**裸 Route 体**（无 code 字段），失败才是信封。
- ⑤ 删除语义：删除仅 DRAFT/OFFLINE 可见（PUBLISHED 无删除钮须先下线）；删除确认后乐观移除 + 5s 撤销窗，**倒计时自然到期才真删，点 rt-undo-btn-{id}=恢复**；dispatch 删除会带走条件边，之后 backend 才可删。
- ⑥ 发布确认框文案「确定发布路由「…」？」；quickPublish 对 DRAFT/OFFLINE 均可用；副本与原路由 displayTitle 同为 path，无法按标题区分选中对象，须按状态徽标（草稿/已发布/已下线）校验。
- ⑦ 登录：本轮累计 UI 登录 ~20 次（主脚本终轮 1 次 + 排障多轮 + clean/reshoot），单 IP 密度最高 2 次/分钟，**全程无 429**；未复现整页 reload 被踢（本轮无主动 reload）。

## 六、清理核对
| 项 | 动手前 | 收尾后 |
|---|---|---|
| gw_route live (is_deleted=0) | 10 | **10** ✓ |
| gw_route_condition 行（物理删，无软删列） | 8 | **8** ✓ |
| gw_route_plugin_binding live | 10 | **10** ✓ |
| e2e_blc2 / e2e-blc2-dup / blc2-desc / ctrl 活行 | 0 | **0** ✓（本轮全部 offline→delete；含对照样本 e2e-blc2-ctrl.test） |
- audit_log 新增：BULK_PUBLISH_ROUTES ×2（UI 发布）、PUBLISH_ROUTE ×2（API 带描述）、若干 CREATE/UPDATE/OFFLINE/DELETE——审计设计内非物理清。
- test-report/：本轮**未新增目录**（未跑 npx playwright test；既有 2026-12-15-* 目录均为其他线产物）。
- 现场保留：run.mjs / clean.mjs / reshoot-desc.mjs、run.log、checkpoint.json（22 检查点全 OK）、summary.json、21 PNG、9 JSON、publish-log.txt、spec-anchor-grep.txt，均在 /tmp/gw4j-regress2/BL-C/。
