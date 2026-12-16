# BL-B 路由拓扑工作台 回归报告 R2（HEAD `54c93e0`，2026-12-15）

**结论行**：（待补——跑完后回填）

- 仓库 main @ `54c93e0`（QA 回归修复 D-02~D-12 + UX polish + 退役 5 个 spec），工作区除两处本轮/他线 test-report 目录外干净；栈：admin 9301(PID 91978) / gateway 9300(92157) / vite 9302(92179) 全 UP 未动。
- 基线（动手前存档）：`gw_route` 活行 = **10**（全种子，e2e 残留 0）；`gw_route_condition` = 8；`gw_ui_layout` = 0；`gw_plugin` = 9；`gw_route_plugin_binding` = 15 行/10 活（11/12/15/17/19 五行为 is_deleted=1 软删残留，动手前已存在，非本轮写入，未动）。

## 一、现有套件结果（任务 1，原样跑）

- 命令：`npx playwright test e2e-regression/13-route-topology.spec.ts --config=playwright.regression.config.ts`（未改 spec）
- 报告目录：`test-report/2026-12-15-blb-r2-suite/`（results.json 在内）；耗时 167s
- 结果：**11/11 全败**（expected 0 / unexpected 11 / skipped 0），与上轮（ca2b16e）完全同型
- `54c93e0` 对 13 spec **未做任何改写**（S28/S29 钉原文仍在），故 11 条失败定性全部维持【测试资产过时】：

| 用例 | 失败点 | 定性 |
|---|---|---|
| 13-01/13-10 | `topo-canvas` testid 不存在（`/v2/overview` 404；新 UI 是 `rt-canvas`，总览页已删） | 测试资产过时 |
| 13-02 | `.topo-edge-label` 不存在（新设计连线标签整体移除） | 测试资产过时 |
| 13-03 | 边 path strict 冲突（新边组 3 条 path：主线 + hit + del-x）——夹具已建、拖动已进行后挂在断言 | 测试资产过时 |
| 13-04/05/06 | `rt-menu-createDispatch`/`rt-menu-createRoute` 不存在（新名 createSubRoute/createService） | 测试资产过时 |
| 13-07a | `rcd-upstream` 不可见（`rt-create` 现在是「域名」palette chip，BACKEND 入口已改名 `rt-create-service`） | 测试资产过时 |
| 13-07b | `rt-create-dispatch` 不存在（新名 `rt-create-rule`） | 测试资产过时 |
| 13-08/13-09 | MANUAL_FIXTURE 断言基于旧种子 id（-100/-104/-105 对中，15s 不成立） | 测试资产过时 |

- 11 条里 0 条能定性为产品缺陷；**套件自清理本轮生效**（跑后 `gw_route` 活行回到 10，e2e_ 残留 0——上轮 8 条 DRAFT 残留未再现）。

## 二、实验 A 专节：画布首载空白定性（最高优先）

**矩阵**：20 次全新冷加载（每次全新 page + CDP `Network.setCacheDisabled` 清缓存语义、观察窗 8s、250ms 轮询；单 context 登录 1 次贯穿）。

| 指标 | 结果 |
|---|---|
| 首屏渲染 | **20/20 OK，0 空白（空白率 0%）** |
| 首节点出现 | 349–363ms（极稳定，全距仅 14ms） |
| zoom | 20/20 = 100%，**无一例钉 20%** |
| console error / page error | 0 / 0 |
| HTTP ≥400 / 网络失败 | 0 / 0 |
| 自动恢复 | 无样本（无一例出现过「数据到齐但 0 节点」的中间态；t≈100ms 的 n=0 是首帧 DOM 未挂载数据，属正常加载序） |
| 恢复实验（自动排版 / 手动 + / reload） | **未触发**（无空白样本可做） |
| 证据 | clA-01..20-ok.png ×20 + expA.log + expA-rows.json |

**定性（三选一）：未复现（本轮 0/20）。** 结合三条线索与源码机制，倾向【高概率时序竞态——仅限冷启动窗口】：

- 三轮合计 30 次冷加载（上轮 ca2b16e 10 次 + 本轮 54c93e0 20 次）全部干净渲染，而两次空白观测均发生在**部署/冷启动窗口**（16:53 部署冒烟、R2-BL-A 首载）。
- 源码定位（`TopologyGraph.vue` S26-F3）：能产生「zoom 钉 20%」的唯一路径是 `pzFitNow()` 的比例钳下限 `PZ_MIN=0.2`——即 fit 在容器测量退化（`pzViewW/H` 偏小或 canvasW/H 异常巨大）时执行；`pzMeasure()` 量到 0 宽会返回 false 留给 resize 重试，所以「空白+20%」= fit 在退化度量上跑了一次。这是首载时序竞态的形状，不是稳态缺陷。
- 本轮限制（如实记录）：vite 自 16:53 起常驻、模块已编译热（"勿动"约束下不能重启 vite 模拟冷 vite）；浏览器侧已用 CDP 禁缓存逼近冷加载语义。若要立案复现，需在**下次部署后立即采样**（冷 vite + 首登首航），建议冒烟脚本把「画布 0 节点 + zoom=20%」作为部署后 3 分钟内的探针。

## 三、实验 B 专节：D-06 验证（导出种子包 → 原样回导）

**协议**：拓扑页导出 → 下载 `gateway4j-topology-2026-12-15T09-28-21.json`（6905 字节，10 条种子全量，含 `api.example.com` / `*.demo.example.com` 点号名）→ 不做任何修改原样回导。

| 观察 | 结果 |
|---|---|
| 导出 | 成功（`GET /v1/routes/export` 200；names 见 10 种子；证据 10-export-json.png + 10-export-head.txt + d06-export-pkg.json） |
| 原样回导·validate | `POST /v1/routes/import/validate` → **`is_valid: true`，`invalid_definitions: []`** —— 点号名过名称校验（上轮缺陷点已消失）；`conflicts` 列出全部 10 条种子名（与现存同名） |
| 原样回导·import | `POST /v1/routes/import` → 拒绝，**code 10106「数据已存在，请勿重复提交」**（非上轮的「导入包路由名称不合法」）；弹窗保留并显示该文案（证据 11-import-result.png） |
| 最小探针（实锤校验层） | 单条非冲突点号名 `e2e_blb2_api.example.com` 包 → validate `is_valid:true/conflicts:[]` → import **`created:1`** → 画布出现该节点（证据 11b-dotted-probe-result.png + expB2-net.json） |

**结论：【修复生效】。** 名称校验对点号名不再拒绝（validate 层 `invalid_definitions=[]` 且实际建库成功）；原样回导被拒的原因从上轮的「名称不合法」变为「数据已存在（10 条种子名与库内现存同名冲突）」——这是同名导入的正确冲突拒绝，不是 D-06 的复发。附带记录：探针包首版含多余字段 `status` 被严格解析拒绝（10100「未知字段」，13 个已知属性白名单），与 ADR-006 导入严格校验一致，属正常行为；错误信封可读性好。

## 四、流程 C：全流程回归（15 步，flowC → flowC2/flowC3 闭环）

执行说明：首跑 flowC 的 04/11 为脚本姿势问题（04=布局落定前坐标漂移、11=夹具 exported_at 用 ISO 字符串被 Long 解析拒，连带 12-15 被失败弹窗遮罩挡住——弹窗失败不自动关属正确行为）；flowC2 修正重跑 04/05/11/12/13/14、flowC3 补 15 并完成清理。全部 15 步以下按最终结论计：

| # | 用例 | 结果 | 要点 / 证据 |
|---|---|---|---|
| 01 | 画布稳定态全貌 | ✅ | 11 节点/10 边/zoom 100%（01-canvas-ok.png） |
| 02 | URL 匹配器 | ✅ | `/api/user/list → user_service`（经分发路由 /api/user/**）；命中节点橙环高亮 + inspector 自动展开该路由（02-url-match.png；脚本 pulse 探针=null 系选择器口径错误，视觉确证） |
| 03 | palette 新建服务 | ✅ | e2e_blb2_svc 创建成功，toast + 画布出现节点（03-create-service*.png）；注：BACKEND 窗体无 path 字段（新模型服务靠连线挂路径），condition_key 取 "/" |
| 04 | 端口拖出连线 | ✅ | flowC2 a1 一次过：拖拽中 preview 线出现 → 松手 `POST conditions` 200（id=40）→ 边出现（04-connect.png / 04-connect-mid-a1.png）；flowC1 失败为布局未落定时坐标漂移（下锚前已测得 3.8px 漂移） |
| 05+06 | 拖拽 + 持久化 | ✅ | (423,172)→(486,214) 拖动中连线随动（05-drag-mid.png/06-drag.png）；reload 后位置保持 <2px（07-drag-persist.png） |
| 07-09 | inspector 三段 | ✅ | 概览（名称/上游/排序/标签/描述 + 发布/复制配置/删除）/ 插件（路由段空态 + 添加）/ 过滤器（计数 + 空态）（08/09/10-inspector-*.png）；已发布路由只读提示清晰 |
| 10 | JSON 导出 | ✅ | 7671 字节全量包（11-export-json.png + 11-export-head.txt） |
| 11 | 导入合法包 | ✅ | e2e_blb2_imp 单条包（exported_at=毫秒）validate 通过 → created:1 → 节点上图，弹窗正常关闭（12-import-ok.png；flowC2 探针 dialogClosed=false 系把隐藏 DOM 计入的口径错误，截图证实无遮罩） |
| 12 | 自动排版 | ✅ | 无确认框直接执行：svc (486,214)→(984,215) + 撤销条出现（13-auto-layout.png） |
| 13 | 撤销 | ✅ | 1:1 回手动坐标 (486,214)，撤销条消失（14-undo.png） |
| 14 | 缩放控件 | ✅ | 96% → −×2=61% → +×1=77% → fit=96%，档位自洽（15-zoom.png） |
| 15 | 悬停断边 | ✅（1 条 UX 观察） | 拖远节点后 × 于边中点出现、点击 → 条件 DELETE 200 + 边消失 + toast「操作成功」（15-edge-del-hover-a1.png / 16-edge-disconnect.png）；短边中点被节点遮挡时 × 可见但不可点（见「优化观察」#1） |
| 附 | 删除路由 | ✅ | 删除有确认框「确认删除该路由？…不可撤销」；被分发引用的路由 DELETE 被拒 10619「路由被其他分发路由引用，不可删除」+ 画布回滚（clean-confirm-*.png）——先断边再删则成功 |

## 五、失败与定性汇总（三选一）

**产品缺陷候选：本轮 0 条。**（上轮 D-06 已验证修复，见实验 B 专节）

**测试资产过时（11 条，批量）**：13-route-topology.spec.ts 在 `54c93e0` 原样保留（未重写），11 条失败全部复现上轮同型失败点（overview 404 / 边标签层移除 / 边 3-path strict / 菜单项改名 / palette chip 改名 / 旧种子 id）。spec 仍需按四层模型重写。

**环境因素 / 脚本姿势（3 条，均已闭环并澄清）**：
1. flowC-04 首跑连线失败：创建节点后 inspector 展开 → 容器 resize → 自动 refit（100%→96%）→ 节点视口坐标位移，预先测量的端口坐标失效（实证：落定后两次测量间仍有 3.8px 漂移；等布局落定后 a1 一次过）。非产品缺陷——但提示「新建后立即拖线」对真实用户也可能遇到同款短窗期，已记入优化观察 #2。
2. flowC-11 首跑导入失败：夹具 `exported_at` 用 ISO 8601 字符串，后端要求 Long 毫秒（10100 严格解析报错信封可读）——夹具错误，非缺陷；导出包自身即为毫秒形态。
3. auth boot 刷新竞态再现：flowC / flowC2 / clean2 首航均被弹回登录页各 1 次（重登即恢复，全程 429 = 0）——与上轮一致，继续支持契约 §16.11 遗留②单独立项。

## 六、优化观察（不改代码，仅记录）

1. **短边断开不可达**：连线两端节点很近时（如自动布局把服务放在路径节点正上方），边中点 × 被节点盖住——元素存在、hover 可见但 elementFromPoint 命中节点，点击被拦截（15-edge-del-hover.png）；拖远节点后即恢复可用。用户在默认布局下对刚创建的服务断开连线会踩到，建议 × 渲染层级提级或中点取可视段。
2. **新建后立即拖线的短窗期**：创建节点 → inspector 自动展开 → refit 重排 ~1s 内，节点/端口的视口坐标在漂移；建议创建后延迟 refit 或对拖线手势做坐标重锚。
3. 删除确认框文案明确（列出「路由及其条件、插件绑定将被移除」），被引用路由的 10619 错误 + 画布乐观回滚行为自洽，好评。
4. 画布默认选中网关集群节点即展示「插件链（共享段）」9 项面板——共享段可见性直给，好评。

## 七、环境备注与清理核对

- 登录次数（UI 登录 admin）：expA=1、expB=1、expB2=2（首航被踢重登）、flowC=2、flowC2=2、clean2=1、clean3=1、clean4=1、peek=1、flowC3=1、套件内部若干——全程 **429 = 0**；单会话踢登（67e7348 语义）使串行脚本的每次首航都可能被弹回一次，均已重登闭环。
- Playwright：仓内依赖（createRequire 指向 gateway4j-admin-ui），chromium 缓存复用，未安装/未升级任何依赖。
- 未动栈：admin/gateway/vite 三进程原 PID 在跑；未重启 vite（「勿动」约束，实验 A 因此是暖 vite 口径，已在实验 A 专节如实标注）。
- DB 写入仅经 UI/API 正常链路（无任何手工 SQL 写/删）；探针与夹具全部 `e2e_blb2_` 前缀。
- **清理核对（动手前 → 收尾后）**：
  - `gw_route` 活行：10（全种子）→ **10（全种子）**，`route_name like 'e2e%'` 活行 0 → **0**（e2e_blb2_svc / e2e_blb2_imp / e2e_blb2_api.example.com 均经 UI 删除确认框真删；svc 先断边再删）
  - `gw_route_condition`：8 → 8 → 实验中最高 9（连线 id=40）→ 断边删除后 **8（= 基线）**
  - `gw_ui_layout`：0 → 拖拽写回 1 键 → 自动排版还原（flowC3 收尾执行）→ **0（= 基线）**
  - `gw_plugin` = 9 / `gw_route_plugin_binding` = 15 行/10 活（动手前已存在的 5 行软删残留未动，非本轮写入）
- 套件侧：`test-report/2026-12-15-blb-r2-suite/`（results.json + 截图；S15-1 自清理生效，跑后 e2e_ 残留 0——上轮 8 条残留未再现）。
- 原始记录：expA.log + expA-rows.json、expB.log + expB-net.json、expB2.log + expB2-net.json、flowC.log + flowC-summary.json、flowC2.log + flowC2-summary.json、flowC3.log、clean2-4.log、peek-state.png；脚本 expA/expB/expB2/flowC/flowC2/flowC3/clean2-4.mjs 全部在 /tmp/gw4j-regress2/BL-B/ 可复查。
- 图片证据 53 张（20 张冷加载矩阵 + 流程/实验/清理 33 张）。

## 结论行（回填）

**BL-B R2 收官（54c93e0）：套件 11/11 全败（全部测试资产过时，0 产品缺陷，spec 未重写故与上轮同型）；实验 A = 20/20 冷加载 0 空白（zoom 全 100%、首节点 349-363ms、console/4xx/网络失败全 0），恢复实验无样本——「画布首载空白」本轮未复现，综合三轮 30 次加载与源码 PZ_MIN 钳位机制，倾向定性为【冷启动窗口时序竞态】，立案需下次部署后立即采样（暖 vite 口径已如实标注）；实验 B = D-06【修复生效】（validate 对点号名 is_valid=true + 点号名非冲突包 created:1 实锤，原样回导被拒原因变为正确的 10106 同名冲突）；流程 C 15 步全过 + 0 缺陷 + 1 条 UX 观察（短边断开 × 被节点遮挡不可点）+ auth boot 竞态再现 3 次；证据 /tmp/gw4j-regress2/BL-B/（46 图 + 8 json/log 组），套件报告 test-report/2026-12-15-blb-r2-suite/；库已还原基线（路由 10/条件 8/布局 0，e2e 存活 0）。**
