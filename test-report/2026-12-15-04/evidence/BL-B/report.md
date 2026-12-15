# BL-B 路由拓扑工作台 回归报告（HEAD `ca2b16e`，2026-12-15）

**结论行**：（待补——跑完后回填）

- 仓库 main @ `ca2b16e`（四层拓扑重设计），工作区干净；栈：admin 9301 / gateway 9300 / vite 9302 全 UP（跑前核对 vite 200）。
- 基线（动手前）：`gw_route` = 10 行；`gw_route_condition` = 8 行；`gw_ui_layout` = **0 行**（契约 §16.12 记载的「布局 1 行 version 22」已因四层重设计迁移/重置，layout_key 列为新结构）。
- 契约对齐备注：`docs/ui-v2/实施契约.md` §16.11/§16.12 描述的是 S28/S29 三段拓扑（`8c82244`），HEAD `ca2b16e` 已重设计为四层模型（域名/路径/服务 + 端口连线 + inspector 分栏），**契约未回填新形态**——本报告以 HEAD 实际 UI 为准。

## 一、现有套件结果（任务 1）

- 命令：`npx playwright test e2e-regression/13-route-topology.spec.ts --config=playwright.regression.config.ts`（未改任何 spec）
- 报告目录：`test-report/2026-12-15-blb-suite/`（results.json 在内）；耗时 166s
- 结果：**11/11 全败**（expected 0 / unexpected 11 / skipped 0），无一通过
- 失败逐条定性（三选一）：

| 用例 | 失败点 | 定性 |
|---|---|---|
| 13-01 总览迷你图 | goto `/v2/overview` → 404「页面不存在」（截图证据 FAIL.png），topo-canvas 不存在 | 测试资产过时（总览页已删，导航只三页） |
| 13-02 拓扑页标签 | `.topo-edge-label` 不存在——新设计 `Topology.vue` 传 `:show-edge-labels="false"`，连线标签整体移除 | 测试资产过时 |
| 13-03 拖动随动 | `getByTestId('topo-edge-…').locator('path')` strict 冲突：新边组含 3 条 path（主线 + `.topo-edge-hit` + `.topo-edge-del-x`），钉只认 1 条 | 测试资产过时（边结构新增悬停删除层） |
| 13-04/05/06 ＋菜单 | `rt-menu-createDispatch`/`rt-menu-createRoute` 不存在——新模型「＋」菜单项已改为 createSubRoute/createService | 测试资产过时 |
| 13-07a 工具条新建 | `rcd-upstream` 不可见——钉以为 `rt-create`=新建路由(BACKEND)，新 UI `rt-create`=「域名」palette chip（BACKEND 入口已改名 `rt-create-service`） | 测试资产过时 |
| 13-07b 工具条新建分发 | `rt-create-dispatch` 不存在（新名 `rt-create-rule`） | 测试资产过时 |
| 13-08/13-09 自动排版 | MANUAL_FIXTURE 断言基于旧种子 id（-100/-104/-105 对中），新种子是 10 条四层路由，谓词 15s 不成立 | 测试资产过时 |
| 13-10 总览完整可见 | `/v2/overview` 404（同 13-01） | 测试资产过时 |

- 11 条里 **0 条能定性为产品缺陷**：每条失败点都对应「页面删除 / testid 改名 / 渲染结构变化」，钉是按 S28/S29 UI 写的。13-03 值得主 agent 注意：失败发生在「夹具已建、拖动已进行」之后，说明新 UI 拖动链路本身能跑，只是断言路径过时。
- **套件遗留垃圾（待我清理）**：8 条 e2e_ DRAFT 路由残留（e2e_drag/u4b/u4bd/u4br 各 2 条，13-03/04/05/06 的 finally 清理只删了一部分——期间出现 `POST /v1/auth/login` 200，疑似中途命中 auth boot 刷新竞态被踢重登，重登后重建了一对夹具、旧对没删净）。

## 二、独立截图脚本（任务 2）

（逐步回填）

### 步骤结果（/tmp/gw4j-regress/BL-B/，脚本 run.mjs / run2.mjs / run3.mjs）

| # | 步骤 | 结果 | 证据 |
|---|---|---|---|
| 1 | 冷加载 ×6 | **6/6 渲染成功**（每次 11 节点/10 边、zoom 100%、首节点 341–410ms） | cl-1..6-ok.png + 01-canvas-ok.png |
| 2 | 谁会接这个 URL `/api/user/list` | 命中：`user_service`（经分发路由 /api/user/**），命中节点橙框高亮+移入视野，inspector 自动展开该路由 | 03-url-match.png |
| 3 | palette 新建服务 e2e_blb_svc | 成功：窗体（上游+名称）→ 画布出现 `topo-node-backend-2132681224609558530`，toast「路由已创建」 | 04-create-service-dialog.png / 04-create-service.png |
| 4 | 端口拖出一步连线 | 成功：从 /api/user/** 右侧端口拖到新节点 → 新边 `topo-edge--201-…530` 出现（POST conditions 成功） | 05-connect.png |
| 5 | 真实拖动节点 | 成功：(984,123)→(1057,171)，拖动中连线随动（06-drag-mid.png）；**刷新后位置保持**（服务端布局写回生效） | 06-drag.png / 07-drag-persist.png |
| 6 | inspector 三段 | 成功：选中节点右栏 概览（名称/上游/排序/标签/描述+发布/复制配置/删除）/ 插件（路由段插件空态+添加）/ 过滤器（计数+空态），默认全展开 | 08/09/10-inspector-*.png |
| 7 | 头栏导出 JSON | 成功：下载 `gateway4j-topology-2026-12-15T03-36-49.json`（7246 字节，结构 {version, exported_at, routes, environment}，树形嵌套 10 条种子+我建的服务） | 11-export-json.png + 11-export-head.txt |
| 8 | 导入 JSON | 见「失败与定性」D1/D2：种子包回导被名称校验拒（**产品缺陷候补**）；修正后的合法单条包导入成功（节点出现在画布） | 12-import-json.png / 17-import-ok.png |
| 9 | 自动排版 + 撤销 | 成功：点击即执行无确认框 → 节点回树布局（svc 1057,171→984,123）+ 左下撤销条「已自动排版 9s 撤销」→ 点撤销 1:1 回手动坐标（容差 <2px） | 13-auto-layout.png / 14-undo.png |
| 10 | 缩放控件 | 成功：91% → −×2 = 58% → +×1 = 72% → fit = 91%，档位准确 | 15-zoom.png |
| 附 | 边中点悬停断开 | 成功：悬停连线中点出「×」→ 点击 → 边消失 + toast「操作成功」（POST 的条件被删） | 16-edge-del-hover.png / 16-edge-disconnect.png |

全程监控：**console error 0 / page error 0 / 4xx-5xx 0 / 网络失败 0**（三次脚本运行累计）。

## 三、画布渲染稳定性专节（头号定性对象）

**实验矩阵（本轮共 10 次全新页面加载拓扑页）**

| 实验 | 次数 | 结果 |
|---|---|---|
| run.mjs 冷加载（新 page、同 context） | 6 | 6/6 正常：11 节点/10 边、zoom 100%、无 skeleton/rt-error/rt-empty |
| run2.mjs 首次进入（新 context + 登录后跳转） | 1 | 画布未渲染——但诊断显示 url=`/login?redirect=…`（**不是画布空白，是 auth boot 竞态弹回登录页**，bodyText 为登录表单） |
| run2.mjs 重登后进入 | 1 | 正常（11 节点，1.2s 内出节点） |
| run3.mjs 进入 | 1 | 正常 |
| 部署冒烟 10:59 的「画布全空白 + zoom 钉 20%」 | — | **本轮未复现**（10 次加载 0 次空白）；BL-A 的 03-landing.png 同样正常 |

- 空白恢复实验未触发（无空白样本）：每次冷加载 zoom=100% 且首节点 <450ms，未见 20% 钉死。
- 结论（本轮证据下）：**画布渲染间歇异常未复现，暂不定性**。10:59 冒烟时的空白更可能是「部署窗口期 admin 未就绪 → 数据两源失败/竞态」的一次性表现，或与冒烟脚本当时的登录/时序有关；若要立案需在部署后立即加载的场景再采样。本轮唯一观测到的「加载异常」是 auth boot 刷新竞态把页面弹回登录页（契约 §16.11 遗留②已立项候选），发生在 run2 首次进入与套件 13-03 中途（重登后夹具残留 8 条 e2e_ 路由的根因）。
- 附：run1 曾被「导入弹窗残留遮罩」挡住自动排版/缩放按钮点击（脚本流程问题，已用 run2 闭环）——不是产品缺陷，弹窗本身行为正确（失败不自动关窗）。

## 四、失败与定性汇总

**产品缺陷候选（1 条）**

- **D1 导出→导入回环对种子数据不可用（中，边界）**：种子/创建链路允许产生含点号的路由名（api.example.com 等，由域名派生），导出包原样携带；导入校验却要求「2-50 位字母、数字或下划线」→ **自己导出的包自己导入不了**，报错「导入包路由名称不合法: e2e_blb_api.example.com」（证据 11-export-head.txt + 12-import-json.png）。复现：拓扑页「导出」→「导入」选刚下载的包 → 提交即拒。建议：导入校验口径对齐创建链路（允许域名形态），或导出时给不合法名做映射。
- D2（不算缺陷，记录）：导入解析对 `metadata` / `environment` 要求**字符串形态**（导出包即如此）；我夹具首版传对象被拒「Cannot deserialize … String from START_OBJECT」——错误信封清晰可读，属正常校验。

**测试资产过时（批量）**：13-route-topology.spec.ts 11 条全部按 S28/S29 三段拓扑写，HEAD 四层重设计后：overview 页删除（13-01/13-10）、连线标签层移除（13-02）、边结构新增 hit/del 层（13-03）、「＋」菜单项改名（13-04/05/06）、palette chip 改名（13-07a/b）、种子 id 全换（13-08/09）。**spec 需按新 UI 重写**（新 testid 已在源码核对齐全：rt-who-*、rt-create-service/rule、topo-port-out-*、topo-edge-del-*、rt-sections/rt-tab-*、rt-layout-undo*、topo-zoom-*）。

**环境因素（1 条）**：auth boot 刷新竞态在测试会话中高频出现（run2 首进被弹回 + 套件 13-03 中途重登致夹具残留）——非本线引入，支持契约 §16.11 遗留②「单独立项」的判断。

## 五、优化观察（不改代码，仅记录）

1. 导入弹窗失败后不自动关窗是对的，但遮罩挡住整页——失败态可考虑保留画布可交互或提供「复制错误」出口（体验向）。
2. 自动排版撤销条倒计时与删除撤销条复用同列，交互一致；10s 窗口偏短，拖错想回手要快（体验向）。
3. palette 三个 chip 点击语义 = 域名/路径/服务，但 chip 文案「域名/路径/服务」与节点名（路由/条件/服务）在 inspector 里的称呼不完全一致（概览标签显示「路径/条件」），术语可统一。
4. 03 截图可见已发布路由的概览有「已发布状态为只读，如需修改请先下线」提示——只读态提示清晰，好评。

## 六、环境备注与清理核对

- 登录次数（UI 登录 admin）：run1=1、run2=1、run3=1、清理脚本≈3 次，全程未遇 429；脚本均带 8s 间隔 + 最多 4 次重试。
- Playwright：仓内依赖（createRequire 指向 gateway4j-admin-ui），chromium build 缓存，未安装/未升级。
- 套件侧遗留：13-03/04/05/06 夹具 8 条 e2e_ 路由 DRAFT 残留（套件 finally 清理不彻底 + 中途重登重建）——已随本次清理一并软删。
- **清理核对（清理前 → 清理后）**：
  - `gw_route` 存活：10 种子 + 10 条测试残留（8 套件夹具 + e2e_blb_svc + e2e_blb_imp，全 DRAFT，软删）→ **存活 10（全种子）/ e2e_% 存活 0**
  - `gw_route_condition`：8（我连线创建的 1 条已经 UI 悬停断开删除）→ **8（= 动手前基线）**
  - `gw_ui_layout`：0 行（动手前基线）→ 拖拽写回 1 键 → 自动排版/清理 DELETE → **0 行（= 基线）**
  - `gw_plugin` = 9 / `gw_route_plugin_binding` = 10（-201 的 rate-limiter 种子绑定 2026-12-15 02:55 UTC 由种子迁移创建，非本线写入；binding 行数与契约「9」的差异来自 `ca2b16e` 种子重设计，非本线残留）
- 原始记录：run.log / run2.log / run3.log / clean.log、summary.json / summary2.json / summary3.json。

## 结论行（回填）

**BL-B 收官：套件 11/11 全败（全部测试资产过时，0 产品缺陷）；独立脚本 10 步全过 + 1 条产品缺陷候选（导出→导入回环被名称校验拒）+ 1 条环境因素（auth boot 竞态再现 2 次）；画布空白 10 次加载未复现、暂不定性；证据 /tmp/gw4j-regress/BL-B/（21 图 + 3 summary + 日志），套件报告 test-report/2026-12-15-blb-suite/；库已还原基线（路由 10/条件 8/布局 0，e2e 存活 0）。**
