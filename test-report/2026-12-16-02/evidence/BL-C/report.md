# BL-C 路由配置与发布 回归报告 R4（HEAD `019da6e`，2026-12-16）

**结论行**：**V5 拖线兜 '/'【修复生效】**（四场景全对：RULE→无 path 服务=源前缀 `/e2e/blc4/rule`、DISPATCH→无 path 服务=源前缀 `/e2e/blc4`、`/**` 域名→无 path 服务=拒绝+警示 toast+0 POST、目标 PUBLISHED/OFFLINE 照连=源前缀；R3 的 `PATH CONTAINS '/' pri=1` 场景不复现）；**V4 条件编辑器【仍缺失·缺陷延续】**（EdgeRule 组件文件与 `editEdgeRule` 键已物理删除、edgeClick emit 已移除、连线标签不渲染、实点连线 0 弹窗；顺带坐实 BL-B 提的「悬停 × 删边无确认」：× 悬停可见→单击即 DELETE 200 无任何确认）；**V3 发布描述【修复持续生效】**（弹窗描述字段在、48/200 计数、POST body `change_description` 原文、审计 id=734 落原文）；生命周期精简 7 步 7/7 全过；清理后基线 10/8/10/布局 0 完整还原。
- 仓库 main @ `019da6e`（R3 残留修复批：Topology.vue 22 行 `normalizeConditionPrefix` + 双端继承 + 双无路径拒绝、TopologyGraph.vue 7 行 edgeClick/边标签移除、RouteController 注释对齐）。栈 9301 admin / 9300 gateway / 9302 vite 全程 UP 未动（部署 10:32，进程 58956/59071/59143）。
- 脚本 `/tmp/gw4j-regress4/BL-C/run.mjs`（Playwright chromium 1600×1000，**全程单 context 单次 UI 登录**，真实拖拽：down→逐步 move 泵事件→轮询 is-connect-target→up）；证据 19 张 PNG + 20 份 JSON/TXT 在 `evidence/`，逐张 Read 验过非白屏。
- 三证链每场景齐备：POST body（cond-posts.json 逐请求捕获）→ DB `gw_route_condition` 行 → audit_log ADD_CONDITION args_json。

## 一、V5 拖线落点修复验证（主验）——【修复生效】

代码锚点（019da6e 实测 diff）：`Topology.vue` 新增 `normalizeConditionPrefix()`（剥尾部 `/*`/`/**`，`/` 与 `/**` 归一为无具体路径）+ `onEdgeConnect` 改为「目标前缀 || 源前缀，两者皆空 → `toast.warning(connectNeedPath)` 并 return，不发 POST」。R3 锚点 `|| '/'` 已消失。

四场景表（夹具全经 UI 弹窗创建，节点键 dispatch-<id>/backend-<id>；拖线真实鼠标轨迹）：

| 场景 | 拖线 | POST body condition_key/value | DB 行 | audit | UI 呈现 | 判定 |
|---|---|---|---|---|---|---|
| a) RULE(有 path)→无 path 服务 | `/e2e/blc4/rule/**` → `e2e_blc4_svc_np` | `/e2e/blc4/rule`（继承**源**前缀） | id=79 cond 79 行 PATH CONTAINS pri=1 | id=727 | toast「操作成功」+ 节点连线（01a 图） | 修复生效 |
| b) DISPATCH→无 path 服务 | `/e2e/blc4/**` → `e2e_blc4_svc_np` | `/e2e/blc4`（继承源前缀） | id=80 | id=728 | 同上（01b 图） | 修复生效 |
| c) 双端无具体路径（`/**` 域名→无 path 服务） | 种子 api.example.com(`/**`) → svc_np | **无 POST**（0 请求） | 无新行 | 无 ADD_CONDITION | **警示 toast「请先通过路径节点连接，或为目标节点配置匹配路径后再连线」**（01c 图） | 拒绝分支生效 |
| d1) 拖到已发布节点 | disp → `e2e_blc4_svc_pub`(PUBLISHED) | `/e2e/blc4`（源前缀） | id=81 | id=729 | 正常连线（01d 图） | 修复生效（边界照常可用） |
| d2) 拖到已停用节点 | disp → `e2e_blc4_svc_off`(OFFLINE) | `/e2e/blc4`（源前缀） | id=82 | id=730 | 正常连线（01e 图；该条件后经 V4 × 删除） | 修复生效（边界照常可用） |

- 附带记录（生命周期步 2 分发绑子同一动作）：DOMAIN(有 path `/e2e/blc4/**`)→RULE(有 path `/e2e/blc4/rule/**`) → **取目标前缀** `/e2e/blc4/rule`（id=78 / audit 726）——目标优先语义与「域名→路径」意图一致（02 图）。
- 落点规则总结：`conditionPath = normalize(target.path) || normalize(source.path)`；`/**` 与 `/` 源节点视为无具体路径；双空拒绝且无请求发出。R4-BL-B 旁证（RULE→无 path 服务 POST `/api/user`）与本轮独立复核一致。
- 与 R3 对照：同场景（dispatch→无 path 服务）R3 落 `PATH CONTAINS '/' pri=1` 无警示，本轮源前缀 `/e2e/blc4`；吞全流量条件不再可能由拖线产生。

## 二、V4 条件编辑器现状——【仍缺失·产品缺陷延续】

- **退役彻底化**（比 R3 更进一步）：`EdgeRuleDialog.vue`/`EdgeRulePanel.vue` 文件已物理删除（find 0 命中），全仓 grep `EdgeRuleDialog|EdgeRulePanel|editEdgeRule` = 0 引用（04-v4-grep.txt）；`edgeClick` emit 定义与发射点一并移除（TopologyGraph.vue 7 行 diff）。`019da6e` 未提任何编辑器回归，属「清残迹」而非「接回」。
- **实点验证**：连线标签 DOM 0 渲染（`show-edge-labels=false` 沿用，画布顶部提示文案已改为「单击节点在右侧配置属性、插件与过滤器 · 拖动连线建立层级关系」）；在边 20% 处（避开中点 ×）实点连线 → 弹窗数=0、右栏选中态不变（02-condition-editor.png）；右栏三 Tab（概览/插件/过滤器）无条件编辑区。**Method/Header 等非 PATH 条件依旧无 UI 通道可产生或修改，唯一 UI 通道仍是拖线（固定 PATH CONTAINS）**。
- **BL-B 提的「悬停 × 删边无确认」坐实**：悬停连线中点 → 红 × 出现（02-edge-del-hover.png）→ 单击 → **无任何确认弹窗**（fc-confirm 0 命中）→ `DELETE /v1/routes/{id}/conditions/82` 200 → toast「操作成功」→ 边消失（02-edge-del-after.png，cond-deletes.json）。误触成本评估：× 仅在 hover 可编辑边时出现（默认隐藏，拓扑边 CSS `&:hover` 显现），位置恰在边中点（用户把鼠标移向节点常路过），一次点击即物理删条件且无撤销；对 PATH CONTAINS 条件重拖即可重建、成本低，但对未来 Method/Header 多字段条件（无 UI 编辑器）误删后只能 API 重建——**无确认+无撤销在当前编辑器缺位背景下放大了误触代价**，建议至少加 fcConfirm 或 5s 撤销条（与节点删除对齐）。

## 三、V3 发布描述防回归抽查——【修复持续生效】
- 发布弹窗结构不变：「确定发布路由『/e2e/blc4/**』？」+ 标签「变更说明（可选）」+ textarea（rt-publish-desc）+ 48/200 计数（03-publish-desc.png）。
- 填 48 字描述确认 → `POST /v1/routes/bulk-publish` body = `{"ids":["2133037413896773633"],"change_description":"R4-BL-C 发布描述防回归抽查：主验 V5 拖线落点，兼生命周期发布步。2026-12-16"}`（publish-posts.json，200）→ 审计 **id=734 BULK_PUBLISH_ROUTES args_json 落同一原文**（audit-rows.txt）——UI→请求体→审计三点一致，R3 结论保持。
- 夹具两次 API 发布（svc_pub/svc_off）body 无 `change_description` 键 → 审计 723/724 `changeDescription:null`，空值语义与 R3 一致。
- 网关侧：发布后 `Config loaded: routes=15 (published=9)`（03-publish-log.txt，基线 published 7 + svc_pub + disp）；右栏「已发布 + 已发布状态为只读，如需修改请先下线」（03b-published.png）。

## 四、生命周期扫保（R3 9 步精简 7 步）——7/7 全过
| 步 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 1 | 新建一等字段（服务：上游地址+服务名称；路径：匹配路径） | ✓ | 01-ui-service-dialog.png / 01-ui-dispatch-dialog.png / 01-ui-rule-dialog.png / 01-created-canvas.png（5 夹具全部 UI 弹窗创建上画布，audit 718-722 CREATE_ROUTE） |
| 2 | 分发绑子路由（拖线 disp→rule） | ✓ | 02-bind-dispatch-to-rule.png + 条件 id=78（目标前缀语义，见 V5 附带记录） |
| 3 | SCG 谓词/过滤器行 | ✓ | 04-scg-rows.png：节点徽标 过滤:1 谓词:1 + 右栏 StripPrefix=1 / Method=GET 行 + API `predicates=["Method=GET"] filters=["StripPrefix=1"]` 三处一致（audit 732/733 UPDATE_ROUTE） |
| 4 | 发布（Config loaded + published 计数） | ✓ | published 7→9（含夹具预发布）；audit 734 带描述；03b-published.png |
| 5 | API 树核对 | ✓* | /v1/routes 状态核对全对（svc_np DRAFT / disp PUBLISHED / rule DRAFT / svc_pub PUBLISHED / svc_off OFFLINE，05-api-tree.json）；*decision-tree 走对 URL `/v1/v2/routes/{id}/decision-tree` 需另行验证（见 T1） |
| 6 | 下线+删除 | ✓ | disp UI 下线（已下线态确认）→ UI 删除 → 6.5s 撤销窗到期 → 画布消失（08-offline-delete.png）；其余 4 夹具 API offline→delete；leftover=0 |
| 7 | 重名/host 负例 | ✓ | 重名：UI 红条「路由名称已存在」（06-dup-name.png；audit 735 = **失败尝试留痕 result=ERROR**，非创建成功）；host：API 直打 `host:"bad_host!"` → 10100 + error[] `host FORMAT_INVALID`（07-bad-host-api.json）——D-07/D-09 均不回归 |

## 五、失败与定性（逐条三选一）
- **V5【修复生效·产品修复】**：`normalizeConditionPrefix` + 双端继承 + 拒绝分支按 commit 意图闭环；四场景 + 边界（PUBLISHED/OFFLINE 目标）全部实测通过，三证链（POST body/DB/audit）无一兜 `'/'`。
- **V4【仍缺失·产品缺陷（延续 R2/R3）】**：退役替代接回的状态未变且残迹清除（组件文件/键/emit 物理删除）；连带确认「悬停 × 删边无确认」成立——两者合并看：在条件唯一 UI 产生通道是拖线、且误删无确认的现状下，条件管理的产品化缺口比 R3 记录的更完整。
- **V3【修复持续生效·产品修复】**：R3 修复未回退，审计原文落账复现。
- **T1 decision-tree 404 ×7 → 测试资产过时（非产品）**：脚本沿用 R3 的 `/v1/routes/{id}/decision-tree`，实际端点是 `/v1/v2/routes/{id}/decision-tree`（V2RouteController `@RequestMapping("/v1/v2/routes")`）；因此 7 次 404（code 10400）+ 7 条 console error 全部由脚本错误 URL 自伤，getConds 按 design 走 `/v1/monitor/topology` 兜底未失真。补验：正确 URL 打种子 -201 → code=0、root `/api/user/**`、child -301 cond_key `/api/user` resolvable=true（05b-decision-tree-seed.json），端点本身健康。
- **T2 重名负例 audit 出现 CREATE_ROUTE(user_service) → 非缺陷**：audit_log id=735 `result=ERROR` error_message「路由名称已存在」——审计切面连失败尝试一起留痕，属设计内行为；DB 无 user_service 新行（仅种子 -301）。
- 产品级崩溃/异常错误码回归：0。除 T1 自伤 404 外，全程 HTTP 异常 0 条。

## 六、环境备注（供后续线复用）
- **登录 1 次贯穿全程**（单 context 无 reload，未触发 auth boot 刷新竞态，0 次 429）；脚本内置 ensureTopology 兜底被踢重登，本轮未触发。
- **拖线可用 R3 手法直接复用**（mouse.down 后每步 move steps:3 + sleep 150 + 轮询 `is-connect-target`，60 轮上限；up 后等 2s refit）；拒绝场景判定 = 拖线窗口内 condPosts 增量 0 + `.el-message--warning` 文案匹配。
- **夹具全部走 UI 弹窗创建**（本轮教训：API 创建的节点不上画布，Topology 无手动刷新钮，reloadAll 仅由弹窗 @saved 等触发；若必须 API 建，可 `document.dispatchEvent(new Event('visibilitychange'))` 借 visibilitychange→refreshLayout，本轮未用上）。
- 状态类操作（bulk-publish/offline/delete）走 API 不影响画布节点存在性，仅徽标滞后——拖线目标不需要新鲜状态，可放心 API 发布/下线后再拖。
- 审计取证：动手前 max(id)=717，事后 `where id > 717` 增量 25 行（718-742）；ADD_CONDITION args_json 含 conditionKey 全文；失败尝试留痕 result=ERROR（本轮 T2 新知）。
- 网关日志 `/tmp/gw4j-stack/gateway-9300.log` Config loaded 全量计数可对齐发布/下线/删除时间线（清理段 routes 15→10、published 9→7、conditions 12→8 逐行可查）。
- decision-tree 正确 URL = `/v1/v2/routes/{id}/decision-tree`（嵌套 v2 段）；curl 登录响应是裸体（access_token 顶层，无 envelope）。

## 七、清理核对
| 项 | 动手前 | 收尾后 |
|---|---|---|
| gw_route live (is_deleted=0) | 10 | **10** ✓ |
| gw_route_condition 行（8 行种子，逐行比对一致） | 8 | **8** ✓（baseline-conditions.txt vs after-conditions.txt 同 8 行同键同目标；diff 差异仅为两次存档列投影不同） |
| gw_route_plugin_binding live | 10 | **10** ✓ |
| gw_ui_layout（画布布局） | 0 | **0** ✓ |
| e2e_blc4_ 活行（路由/绑定/条件） | 0 | **0** ✓（5 夹具全删：disp UI 删、其余 API 删；disp 删除级联带走其条件 78/80/81，82 经 V4 × 删，79 随 rule 删级联） |
- audit_log 新增 25 行（id 718–742）：CREATE_ROUTE ×6（含 1 条失败尝试留痕）、BULK_PUBLISH_ROUTES ×3（带描述 734 + 空 723/724）、OFFLINE_ROUTE ×2、ADD_CONDITION ×5、DELETE_CONDITION ×1、UPDATE_ROUTE ×2、DELETE_ROUTE ×5——全为设计内留痕，非物理清。
- test-report/：本轮**未新增目录**（全程 node 直跑 Playwright，未碰 npx playwright test）。
- 现场保留：run.mjs / run.log、checkpoint.json（26 检查点全 OK、0 FAIL）、summary.json、19 PNG、cond-posts.json / cond-deletes.json / publish-posts.json / 01a~01e 场景 JSON / 02-bind-d1.json / 05-api-tree.json / 05b-decision-tree-seed.json / 06-dup-name.json / 07-bad-host-api.json / baseline-conditions.txt / after-conditions.txt / audit-rows.txt / 03-publish-log.txt / 04-v4-grep.txt，均在 /tmp/gw4j-regress4/BL-C/。
