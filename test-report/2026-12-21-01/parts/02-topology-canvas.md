# 业务线 02 路由拓扑与画布交互（topology-canvas）

- 执行时间：2026-12-21（UTC 04:44–04:49 脚本调试与最终轮；最终轮 04:48:22–04:48:52Z）
- 环境：admin-boot 9301 / gateway 9300 / vite 9302 / pg-17 均 UP；浏览器 UI 单次登录（loginCount=1）
- 结果：**12 / 12 PASS，0 FAIL，0 BLOCKED，0 缺陷**
- 保护措施：`/v1/ui/layouts/route-topology` 的 PATCH/DELETE 与 `/v1/routes/sort` PUT 全部经 `context.route` 拦截并 mock 成功响应（不落库）；其余写请求统一 guard（guarded=0）。
- 数据库复核（前后一致）：`gw_ui_layout` version=**5**，md5(layout_json::text)=**eb2563b3fa02ad7c96c4484c18d0528d**；active routes/plugins/bindings=**15|9|10**，conditions=**12**。
- 全局健康：consoleErrors=0，pageErrors=0，failedResponses=0，requestFailed=0。

## 用例结果

| 用例 | 名称 | 状态 | 耗时 | 关键结论 | 证据 |
|---|---|---|---|---|---|
| L2-01 | 拓扑页初始渲染 | PASS | 53ms | 16 节点（gateway 1 + dispatch 9 + backend 6）、15 连线（12 条件 + gw→3 根路由 `*`/`-100`/`-101`）；rt-root/canvas/toolbar/zoom-toolbar 全可见；缩放 68%，自动排版钮可用；16 个节点标签全部可见可读；0 控制台错误 | `L2-01-initial-full.png` |
| L2-02 | 节点选择与侧栏概览联动 | PASS | 1622ms | `-100` → name=api.example.com/已发布/域名/host=api.example.com；`-301` → user_service/已发布/服务/upstream=http://localhost:8081；`-203` → /api/pay/**/草稿/路径/condition，节点角标 `topo-status-tag[data-state=DRAFT]`「草稿」，操作=发布/复制/删除；选中态互斥切换（点 -203 后 -301、-100 均取消） | `L2-02-01-node--100.png`、`L2-02-03-node--203.png` |
| L2-03 | 画布缩放与节点可选性 | PASS | 2701ms | 缩放级别 68% → in 85% → in 106% → out 85% → fit 68%（严格回到初始 transform）；放大态点击最近可见节点 `dispatch--101` 选中成功（侧栏 `*.demo.example.com`）；fit 后点 `-100` 选中成功（api.example.com）；节点舞台坐标始终 319/417 不变 | `L2-03-01-zoom-in.png`、`L2-03-02-zoom-fit.png` |
| L2-04 | 画布空白处拖拽平移 | PASS | 2987ms | fit 68% 下舞台完全适应视口，按 clamp 居中仅微移（dx=-2,dy=4，设计行为）；放大到 132% 后空白拖拽 (+90,+56) → 节点视口位移精确 dx=90,dy=56，stage.transform 平移对应变化，节点舞台 left/top 不变（319/417），期间 0 写请求；点 fit 后复原 68%/319/417 | `L2-04-01-panned.png` |
| L2-05 | 自动排版与 10s 撤销 | PASS | 2765ms | 点击 `topo-auto-layout` → 出 `rt-undo-bar`/`rt-layout-undo`（「已自动排版 10s 撤销」，倒计时 10s）；捕获被拦截 **DELETE** `http://localhost:9302/v1/ui/layouts/route-topology`（无 body）；3 个手排节点回自动布局（-100 319,417→348,390；-101 330,237→348,206；* 315,58→348,66）；点撤销 → 捕获 **PATCH** 同 URL payload `{"positions":{"dispatch--100":{"x":319,"y":417},"dispatch--101":{"x":330,"y":237},"dispatch-2133463966228357122":{"x":315,"y":58}}}`，视图精确恢复、undo bar 消失、sync 归无 | `L2-05-01-auto-layout.png`、`L2-05-02-undone.png` |
| L2-06 | 节点慢速拖动与布局保存拦截 | PASS | 3512ms | 对 `dispatch--203` 12 步慢拖 (+96,+72)：拖动中出现 `is-dragging`，节点实时跟随（676,482→747,535 舞台坐标）；松手出现 `rt-layout-sync`（「布局保存中…」，state=pending）；捕获 **PATCH** `/v1/ui/layouts/route-topology` payload `{"positions":{"dispatch--203":{"x":818,"y":588}}}`，与落点 `style left/top=818px/588px` 一致；另捕获 PUT `/v1/routes/sort`（已 mock）；无错误 toast；reload 后回基线 676,482（mock 未落库、服务端基线覆盖本地缓存，kicked=false） | `L2-06-01-dragged.png`、`L2-06-02-after-drop.png` |
| L2-07 | 新增入口与创建窗体（仅打开+取消） | PASS | 5036ms | 选中 gateway 出现 `topo-node-add-gateway`，点击开「新建域名」窗体（rcd-host 默认 `*` + rcd-remark），清空 host → 错误「域名格式不合法…」且 submit 禁用，填合法值后可用；`rt-create` → 新建域名（同 fields）；`rt-create-rule` → 新建路径（rcd-path）+ 空 path 禁用 + `bad-path` 报错「路径须以 / 开头且不含空格」；`rt-create-service` → 新建服务（rcd-upstream/rcd-name），空 upstream 禁用；四次取消均关闭，期间 0 写请求 | `L2-07-02-rcd-domain.png`、`L2-07-03-rcd-rule.png` |
| L2-08 | 节点徽标/统计与侧栏一致性 | PASS | 1896ms | 与 `/v1/routes` + `/v1/monitor/topology` + `/v1/routes/diagnostics` 逐项比对全部一致：-100 告警:2；-101 告警:1；-201 过滤:1；-202 条件:1+告警:1；-203 过滤:1；`*` 插件:2+告警:1+路由段「钉钉认证插件 安全水印插件」；gw 插件:3（日志/跟踪/指标采集）。侧栏：-201 路由段 1 卡（rpp-card-10 限流插件）；`*` 路由段 2 卡（37 钉钉前置 / 36 水印后置）；网关共享段 scp-count=7 卡（1–6、9）。旁路徽标无渲染（数据源 bypass_count 全 0，符合数据） | `L2-08-01-node--201-plugins.png`、`L2-08-02-node--star-plugins.png` |
| L2-09 | 谁会接这个 URL（rt-who） | PASS | 3850ms | GET `/baidu/hello` → 「→ https://www.baidu.com（经分发路由 /baidu/**）」，选中高亮 `topo-node-backend-2133464170897809410`，侧栏同步；GET `/api/user/1` 与 POST `/nonexistent/regression/path` → 命中根通配 `*` 并显式「（分发路由未解析到后置路由）」，无报错；改输入即清旧结果；同步出现全链路演练结果卡且结论一致 | `L2-09-01-who-baidu.png`、`L2-09-02-who-user.png` |
| L2-10 | 端口与连线悬停（只悬停不点击） | PASS | 1747ms | 9 个 dispatch 节点 `topo-port-out-dispatch-*` 全部可见（10×10，cursor=crosshair，悬停 -202 后 title「拖动连线建立域名 → 路径 → 服务关系」）；12 条可编辑条件边；悬停 `topo-edge--100--201` 中点后其删除钮 `topo-edge-del--100--201` opacity 0→1、pointer-events none→auto（12×12），边高亮为主题色；未点击、0 写请求 | `L2-10-01-edge-hover.png` |
| L2-11 | 草稿角标与待发布入口 | PASS | 1434ms | `topo-status-tag` 3 个 DRAFT：「草稿」分别位于 -303/-203/-304（`topo-draft-tag` 0 个，因 show-lifecycle）；`rt-pending-publish-btn` 文案「待发布 (3)」；点击打开 `pending-publish-drawer`（460px 右侧抽屉）：条目 -203/-303/-304，全选默认勾选「已选 3 / 3 条」，提交钮「一键批量发布 (3)」可用；点「取消」关闭，期间 0 写请求 | `L2-11-01-pending-drawer.png`、`L2-11-02-drawer-closed.png` |
| L2-12 | 直接访问 / 刷新与加载耗时 | PASS | 1158ms | goto `/v2/routes/topology`：DOMContentLoaded 110ms；时间线（goto 后）rt-root 74ms → 16 节点/骨架消失/基线布局就位 136ms；采样 9 次：骨架可见 1 次、空白样本 0 次（无闪空白）；16 节点/15 边；几何 -100 319/417、-101 330/237、* 315/58、-203 676/482；无 rt-error、kicked=false | `L2-12-01-deeplink-reload.png` |

## 缺陷详情

无（0 缺陷）。

## 观察项（非缺陷，供参考）

1. **平移的 clamp 语义**：fit 68% 时舞台完整适应视口，普通空白拖拽只产生 2–4px 限位微移；放大（≥106% 横向、≥132% 双向）后才可自由平移。建议后续可在 `topo-zoom-hint` 里补充「放大后可平移」或在 fit 态禁用平移手势，避免首次使用者误以为拖拽失效（P3 体验建议，不计缺陷）。
2. **L2-09 纯路径模拟与 Host 路由**：`rt-who` 无 Host 输入，种子根通配路由 `*`（path=/**，sort_order=2）会优先命中任意路径并提示「分发路由未解析到后置路由」；`/api/user/1` 因此不会命中 host 限定的 `api.example.com`→`/api/user/**`。UI 已显式给出原因并与全链路演练卡一致，属数据/能力边界；若期望按 Host 预测，可作为后续需求增加 Host 输入（P3 建议）。
3. **拖动同时写 sort_order**：节点拖动松手除 PATCH 布局外还会触发 PUT `/v1/routes/sort`（按纵坐标重排 sort_order）。本线已 mock 保护；两写请求非原子，后续可评估是否合并或去抖（P3 建议）。
4. **lint 清理**：首轮测试脚本存在 3 处脚本自身假设错误（-100 概览类型文案为「域名」而非「分发」、弹窗关闭后 DOM 仍在但 v-show 隐藏、平移空白点需避开 SVG 连线 hit 区）与截图后缀重复问题，均已在脚本侧修正，非产品缺陷。

## 修复意见

无产品缺陷需修复。可选体验优化：平移提示文案区分 fit/放大态（观察项 1）；`rt-who` 增加可选 Host 输入（观察项 2）；布局 PATCH 与 sort PUT 合并/去抖（观察项 3）。

## 关键截图

![L2-01 初始全页](evidence/02-topology-canvas/L2-01-initial-full.png)
![L2-05 自动排版 + 撤销条](evidence/02-topology-canvas/L2-05-01-auto-layout.png)
![L2-06 拖动后 + 布局保存中](evidence/02-topology-canvas/L2-06-01-dragged.png)
![L2-08 -201 插件侧栏与徽标](evidence/02-topology-canvas/L2-08-01-node--201-plugins.png)
![L2-10 连线悬停删除按钮](evidence/02-topology-canvas/L2-10-01-edge-hover.png)
![L2-11 待发布抽屉](evidence/02-topology-canvas/L2-11-01-pending-drawer.png)
