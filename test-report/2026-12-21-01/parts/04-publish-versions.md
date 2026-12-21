# 业务线 04 — 发布 / 批量发布 / 版本 / 回滚（publish-versions）

- 执行时间：2026-12-21（UTC 05:24:36–05:27:41），headless chromium 1440×900，浏览器 UI 登录 1 次（无 429 / 无被踢）。
- 结果：**13 例：PASS 13 / FAIL 0 / BLOCKED 0**；缺陷 D-01/D-02（P2）+ D-03/D-04/D-05（P3）。
- 环境：console error 0、pageerror 0、HTTP≥400 0、requestfailed 0、业务错误码 0（写请求 20 次全部成功）。
- 证据目录：`evidence/04-publish-versions/`；明细：`parts/04-publish-versions.json`。

## 用例结果

| 用例 | 名称 | 结果 | 耗时(ms) | 要点 |
|---|---|---|---|---|
| L4-01 | 建立测试路由 | PASS | 10296 | UI 创建 BACKEND `reg21_pub_01`(8081)/`reg21_pub_02`(8082)，DB DRAFT/config_version=0/metadata `{"node_role":"SERVICE"}`；待发布按钮「待发布 (5)」 |
| L4-02 | 首次发布弹窗与 diff | PASS | 6034 | 弹窗「确定发布路由「reg21_pub_01」？」含 `rt-publish-diff`、首次发布提示、5 项新增：路由名称/上游地址/优先级/备注/扩展元数据；按钮 取消/发布 |
| L4-03 | 取消发布无副作用 | PASS | 2000 | 取消后弹窗关闭、0 写请求、仍 DRAFT v0、版本行 0、按钮仍「待发布 (5)」 |
| L4-04 | 发布描述校验 | PASS | 9084 | 标签「变更说明（可选）」；键入 230 字被 maxlength=200 输入期截断（计数 200/200）；空描述时确认钮仍可用、无校验错误 |
| L4-05 | 确认发布 → v1 | PASS | 3770 | toast「已发布「reg21_pub_01」」，DB PUBLISHED/v1，`gw_route_version` v1 PUBLISH 描述一致；actor=system（D-05） |
| L4-06 | 下线编辑后二次发布 diff | PASS | 18683 | 下线→OFFLINE v2 快照；改 upstream 8081→8089、remark→二改备注；diff 仅 2 项（上游地址/备注 变更）；发布→v3 PUBLISH 描述一致；展开面板未自动刷新（D-03） |
| L4-07 | 历史版本面板 | PASS | 6549 | v3 PUBLISH/v2 OFFLINE(无变更说明)/v1 PUBLISH 倒序，时间 YYYY-MM-DD HH:mm，每条带回滚钮；徽标「历史版本 3」 |
| L4-08 | 回滚到 v1 | PASS | 10029 | 确认框「确认回滚到 v1？」danger，按钮 取消/回滚到此版本；toast「已回滚到版本 v1」；DB upstream=8081/remark=基线备注/PUBLISHED/v4；新增 v4 ROLLBACK「回滚至版本 v1」；面板自动刷新；testid 未命中（D-04） |
| L4-09 | 回滚二次确认保护 | PASS | 8935 | rollback-3 → 确认框「确认回滚到 v3？」，取消后 0 rollback 请求、0 toast、DB v4/4 行不变 |
| L4-10 | 批量抽屉清单 | PASS | 2212 | 4 项 = 自有 `reg21_pub_02` + 种子 -203/-303/-304；条目含类型徽标/名称/副标题；**默认全选 4/4（含种子）→ D-01**；未提交仅取消 |
| L4-11 | 批量发布自有路由 | PASS | 5091 | 逐条取消 3 条种子勾选（未点全选、未勾种子）→「已选 1 / 4 条」；填描述提交 → toast「已成功发布 1 条路由」；`reg21_pub_02` v1 PUBLISH；种子仍 DRAFT v0、版本 0；按钮回「待发布 (3)」 |
| L4-12 | 批量交互细节 | PASS | 6874 | 新建 `reg21_pub_03`；全不选→「已选 0 / 4 条」提交钮 disabled（强制点击 0 请求，无提示）；仅选自有、描述留空→发布成功，v1 PUBLISH description=NULL |
| L4-13 | 只读保护→下线可编辑→再发布 | PASS | 19178 | 已发布：只读提示+输入全 disabled+操作区 下线/复制；下线→OFFLINE v5 可编辑；改 remark 保存后 diff 仅备注→发布 v6；6 行版本仅见 v5..v2（D-02） |

## 缺陷详情

### D-01（P2 · L4-10/L4-12）待发布抽屉打开即默认全选全部草稿（含种子 -203/-303/-304），且批量发布无二次确认
- **现象**：`PendingPublishDrawer.vue` 打开时 `syncDefaultSelection()` 把全部 DRAFT 路由预选（实测「已选 4 / 4 条」、全选框 checked=true，种子草稿默认勾选）；`onBulkPublish` 直接提交，无确认框。用户打开抽屉直接点「一键批量发布 (N)」会把种子一起发布。
- **期望**：默认不勾选（或仅预选本次新建项）；批量发布前危险操作二次确认并列出路由/数量。
- **修复意见**：移除/反转 `syncDefaultSelection`；`onBulkPublish` 前用 `useFcConfirm({ variant: 'danger' })` 列出数量与路由名确认。

![L4-10 抽屉默认全选 4/4（含 3 条种子）](evidence/04-publish-versions/L4-10-drawer.png)
![L4-11 逐条取消种子后仅保留自有路由](evidence/04-publish-versions/L4-11-before-submit.png)
![L4-12 全不选时提交钮禁用](evidence/04-publish-versions/L4-12-zero-selected.png)

### D-02（P2 · L4-13）历史版本面板硬截断最近 5 条且徽标失真，更早版本（含 v1）不可见/不可回滚
- **现象**：`RouteVersionPanel.loadVersions` 执行 `list.slice(0, 5)`，无分页/加载更多；6 行版本（v1..v6）仅显示 v6..v2，v1 条目与回滚钮消失；徽标显示 5 而非真实 6（后端接口默认返回 20 条）。
- **期望**：展示全部版本（≥20）或分页/「加载更多」，徽标反映真实总数。
- **修复意见**：去掉 `slice(0, 5)` 改为按页加载，徽标用真实总数（后端返回 total 或全量）。

![L4-13 6 行版本面板仅见 5 条（v6..v2）](evidence/04-publish-versions/L4-13-version-truncated.png)
![L4-08 对照：4 行时完整显示 v4..v1](evidence/04-publish-versions/L4-08-version-list.png)

### D-03（P3 · L4-06）已展开的历史版本面板在发布/下线后不自动刷新
- **现象**：v1 后展开面板；下线+编辑+二次发布成功后，面板仍只显示旧列表 `["route-version-item-1"]`，折叠重开后才出现 v3/v2/v1（面板仅 watch routeId 与自身回滚后重拉）。
- **修复意见**：面板 watch 路由 status/config_version，或由 Topology 传 reloadKey，发布/下线成功后展开态自动 `loadVersions()`。

![L4-06 二次发布弹窗时后方版本面板仍仅 v1](evidence/04-publish-versions/L4-06-diff-v2.png)
![L4-06 折叠重开后 v3/v2/v1](evidence/04-publish-versions/L4-06-version-list.png)

### D-04（P3 · L4-08）回滚确认框契约 testid `route-version-rollback-confirm` 未落到 DOM
- **现象**：`useFcConfirm` 注释声明透传 `testid` 到内容根，`onRollback` 也传了 `testid: 'route-version-rollback-confirm'`；但 `FcConfirm.vue` 未声明 `testid` prop 也未透传 attrs，实测打开确认框时该 testid 命中数 = 0（弹窗本身标题/正文/danger 样式正常）。
- **修复意见**：FcConfirm 声明 `testid` 并绑定到内容根/根元素，或 `useFcConfirm` 将 testid 显式传入。

![L4-08 回滚确认框（danger，取消/回滚到此版本）](evidence/04-publish-versions/L4-08-rollback-confirm.png)

### D-05（P3 · L4-05/L4-11）管理台发布/批量发布快照 actor 恒为 `system`，下线/回滚却记 `admin`
- **现象**：单条发布与批量发布都走 `POST /v1/routes/bulk-publish`，`RouteBulkController.bulkPublish` 固定 `publishRoute(id, desc, "system")`；实测 v1/v3/v6 PUBLISH actor=system，v2/v5 OFFLINE 与 v4 ROLLBACK actor=admin，发布审计归因失去真实用户。
- **修复意见**：`bulkPublish` 改用 `resolveActor()`（同单条 publish 端点），或前端单条发布改走 `POST /v1/routes/{id}/publish`。

![L4-05 首次发布后版本面板](evidence/04-publish-versions/L4-05-version-panel.png)

## 清理与基线核对

- UI 下线→删除：正式运行 `reg21_pub_01`(2134882716871495682)、`reg21_pub_02`(2134882724144418818)、`reg21_pub_03`(2134883064151478273) 均经确认框 + 5s 撤销窗口软删（is_deleted=1）；作废首跑另有 3 条同前缀软删行（2134881547486957569 / 2134881555024121858 / 2134881887619846145），产品保留软删行未硬删。
- psql 清理（仅按 6 个自有 id 且校验 route_name 前缀 `reg21_pub_`）：`gw_route_version` 11 行（正式运行 8 + 清理下线 3；首跑 11 行已在首跑清理时删除）；binding/filter/predicate/condition 残留均 0。
- 清理后 DB：**routes active 15**（all 156 = 基线 147 + 03 线 3 + 本线 6 条 reg21_pub_ 软删）、**plugins active 9**（all 10）、**bindings active 10**（all 20）、**conditions 12**、**route_version 0**、filters 4/38、predicates 1/24、种子 -203/-303/-304 仍 DRAFT(v0)、reg21_pub_ active 0、`gw_ui_layout` route-topology **v5 且 positions/updated_at 与 baseline 完全一致**（全程未拖拽）。

![清理后拓扑（已恢复网关共享段面板）](evidence/04-publish-versions/L4-cleanup-topology-final.png)

## 环境与观测（非缺陷）

- 首跑（05:20:31–05:23:01）13 例同样 PASS，但确认框截图抓在 el-dialog 入场动画早期未显示弹窗（与 03 线 `L3-11-confirm-dialog.png` 同现象）；按脚本问题作废并整线重跑，attempt 1 归档于 `/tmp/gw4j-regression-20261221/lines/04-publish-versions/attempt1/`。正式结果取第 2 次运行。
- 下线后状态为 OFFLINE「已下线」而非 DRAFT，可编辑/再发布/删除；每次发布/下线/回滚都递增 config_version 并写版本行，故「下线→编辑→二次发布」为 v2 OFFLINE + v3 PUBLISH（任务文案中的 version=2 行实际是 OFFLINE 快照）。
- 首次发布 diff 含 5 项（新增 BACKEND sort_order 自动为 1；diff 字段集不含类型/路径）；二次发布仅列变更的上游地址/备注；回滚后再发布仅列变更的备注。
- 描述非必填：maxlength=200 输入期截断；空描述/批量描述缺失可提交，`change_description` 为 NULL；抽屉 0 选中时仅禁用提交钮、无文字提示。
- 抽屉条目无逐条状态文字标签（仅列 DRAFT，类型/名称/副标题均显示）。
- 回滚确认后服务端恢复 v1 快照字段（upstream=8081、remark=基线备注）并置 PUBLISHED + 新 ROLLBACK 行（描述「回滚至版本 v1」，config_version 4）；确认框取消零副作用。
- 新建游离 BACKEND 节点自动布局与种子/根节点重叠（与 03 线同观察），功能无影响。
