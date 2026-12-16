# BL-B 路由拓扑工作台 回归报告 R3（HEAD `46828e1`，2026-12-15，回归扫保轮）

**结论行**：BL-B R3 收官（46828e1）：冷加载采样 **10/10 全净 0 空白**（部署后 19-21 分钟窗口、CDP 禁缓存、zoom 全 100%、console/4xx/网络失败全 0）——结合 R1 冒烟 1 空白 / R2 0/20 / R3 0/10，三轮合并定性【冷启动窗口偶发时序竞态，暖态不复现，P2 观察项】；D-06 抽查【不回归，修复持续生效】（validate is_valid:true + 10106 同名拒 + 点号名探针 created:1）；10 步扫保 **10/10 全过 + 0 产品缺陷**；46828e1 新 UI（发布确认弹窗含变更说明 rt-publish-desc）存在性记录✓取消正常（BL-C 主验区仅浅探）；auth boot 竞态再现 1 次（弹回登录页重登即恢复）；库已还原基线（路由 10 / 条件 8 / 布局 0 / 插件 9 / 绑定 16 总 10 活，e2e 存活 0）。

- 仓库 main @ `46828e1`，工作区干净（仅两处他轮 test-report 未跟踪目录，未动）；栈：admin-boot PID 47522 :9301 / gateway-boot PID 47629 :9300 / vite PID 47652 :9302 全 UP 未动（22:26 部署起跑）。
- 基线（动手前存档，只读 SELECT）：`gw_route` 活行 **10**（全种子，e2e 活行 0）/ `gw_route_condition` **8** / `gw_ui_layout` **0** / `gw_plugin` **9** / `gw_route_plugin_binding` **16 总 10 活**（较 R2 动手前的 15 总多 1 条软删行，动手前已存在的环境漂移，非本轮写入，未动）。

## 一、采样专节：画布首载竞态定界（R2 遗留立案条件）

**口径**：部署 22:26 完成、vite 同刻冷启；采样 22:45:38–22:47:28 执行（部署后 **19–21 分钟**）。10 次全新 page + CDP `Network.setCacheDisabled` 禁缓存、8s 观察窗、250ms 轮询；单 context 登录 1 次贯穿；空白判定 = canvas 在 + 0 节点 + 无 skeleton/error/empty。

| # | 判定 | zoom | 节点/边 | console | HTTP≥400 | 网络失败 |
|---|---|---|---|---|---|---|
| L1–L10 | **10/10 OK**（cl3-01..10-ok.png） | 10/10 = **100%** | 11/10 每次齐 | 0 | 0 | 0 |

- 「先空后自愈」中间态：0 例（各次首帧快照即 11 节点）。
- **口径注意（如实记录）**：本轮 tFirstNode 从「goto + 1.2s auth 检查等待后」起算（2–4ms = 观察窗起点已渲染完），与 R2 的 349–363ms（goto 起算）口径不同，绝对值不可比；判定（渲染与否/zoom/console）口径与 R2 一致。
- **窗口口径限制（如实记录）**：22:26–22:45 间其他 BL 线在并发测试，vite 模块图可能已被预热——本轮是「部署后窗口」而非「严格首访冷 vite」。

**三轮合并表**：

| 轮次 | HEAD | 采样时机 | 结果 |
|---|---|---|---|
| R1 冒烟 | ca2b16e | 部署 16:53 后即时 | **1 次画布全空白 + zoom 钉 20%** |
| R2 实验 A | 54c93e0 | 部署日暖 vite，20 次禁缓存冷加载 | **0/20 空白**（zoom 全 100%，首节点 349–363ms） |
| R3 本轮 | 46828e1 | 部署后 19–21 分钟，10 次禁缓存冷加载 | **0/10 空白**（zoom 全 100%） |

**合并定性：冷启动窗口偶发竞态，暖态不复现，P2 观察项。** 三轮合计 31 次受控加载 0 空白，唯一空白样本来自部署窗口即时加载；机制上 R2 已定位唯一形状（`pzFitNow()` 在容器度量退化时执行、`PZ_MIN=0.2` 钳下限）。建议：部署冒烟脚本把「画布 0 节点 + zoom=20%」作为部署后 3 分钟内探针，下次部署窗口继续加样本；不立案为产品缺陷。

## 二、D-06 抽查专节（不回归验证）

**协议**：拓扑页导出种子包（零修改）→ 回导；再发非冲突点号名探针包。网络层全程抓包（flow3.log / flow3-summary.json）。

| 观察 | 结果 | 判定 |
|---|---|---|
| 导出 | `gateway4j-topology-2026-12-15T14-52-04.json` 6905 字节，10 条种子全量（含 `api.example.com` / `*.demo.example.com` 点号名）（d06-a-export.png + d06-export-head.txt） | ✅ |
| 原样回导·validate | `POST /v1/routes/import/validate` → **`is_valid: true`**，`invalid_definitions: []`，conflicts 列全 10 种子名（含 `published_conflicts` 字段，另记） | ✅ 点号名过校验 |
| 原样回导·import | `POST /v1/routes/import` → **code 10106「数据已存在，请勿重复提交」**，弹窗保留显示文案（d06-a-import-reject.png） | ✅ 正确的同名冲突拒绝 |
| 点号名探针 | `e2e_blb3_api.example.com` 单条包 → validate `is_valid:true / conflicts:[] / invalid_definitions:[]` → import **`created:1`** → 节点上图（d06-b-probe-created.png） | ✅ 非冲突点号名可建 |

**结论：【D-06 不回归，修复持续生效】**——与 R2 实验 B 结论一致；原样回导被拒原因仍是正确的 10106 同名冲突（非名称校验误拒）。

## 三、10 步扫保结果表（flow3，单 context 贯穿）

| # | 用例 | 结果 | 要点 / 证据 |
|---|---|---|---|
| 1 | URL 匹配器 | ✅ | `/api/user/list → user_service`（经分发路由 /api/user/**）（02-url-match.png） |
| 2 | palette 新建服务 | ✅ | `e2e_blb3_svc` 一次过（03-create-service*.png）；BACKEND 窗体无 path 字段（与 R2 一致，服务靠连线挂路径） |
| 3 | 端口连线 | ✅ | a1 首试过：下锚漂移 3.6px < 6 阈值 → preview 线出现 → 松手 `POST conditions` 200（id=69）→ 边上图（04-connect*.png） |
| 4 | 拖拽 + 持久化 | ✅ | (984,215)→(1047,257)；reload 后 <2px 保持（05-drag.png / 06-drag-persist.png） |
| 5 | inspector 三段 | ✅ | rt-tab-overview / rt-tab-plugins / rt-tab-filters 三段全 is-open；概览（名称/上游/排序/标签/描述+发布/复制配置/删除）、插件路由段空态+添加、过滤器 0+添加（07/08/09-inspector-*.png） |
| 6 | 导出（含夹具） | ✅ | 7928 字节、12 个名称、含 svc+探针（10-export-json.png + export2-head.txt） |
| 7 | 导入合法包 | ✅ | `e2e_blb3_imp` created → 节点上图；脚本记 dialogClosed=false 经截图核实为隐藏 DOM 口径误报（与 R2 同型），画布无遮罩（11-import-ok.png） |
| 8 | 自动排版 + 撤销 | ✅ | 无确认框直接执行 + 撤销条 → 撤销 1:1 回手动坐标、撤销条消失（13-auto-layout.png / 14-undo.png） |
| 9 | 缩放控件 | ✅ | 91% → −×2=58% → +×1=73% → fit=91%，档位自洽（15-zoom.png） |
| 10 | 悬停断边 | ✅ | 边中点 × 出现 → 点击 → 条件 id=69 DELETE + 边消失（16-edge-del-hover.png / 17-edge-disconnect.png） |

## 四、46828e1 新 UI 元素顺带记录（BL-C 主验区，仅浅探不深测）

- **发布确认弹窗（新）**：inspector 概览点「发布」→ 弹「确定发布路由「payment_service」？」，含**变更说明（可选）** textarea（testid `rt-publish-desc`，placeholder「简述本次发布改动，将记入审计日志（≤200 字）」+ 0/200 计数）+ 取消/发布（`rt-publish-confirm`）。DOM 与视觉双确认（12-publish-dialog.png / 12b-publish-desc-filled.png）；取消后弹窗关闭、`payment_service` 库内仍 DRAFT（12c-publish-cancelled.png）——存在性+取消行为正常，发布落审计链路归 BL-C 主验。
- 首跑截图（12-publish-dialog.png 原版）抓在弹窗淡入瞬间未显影（DOM isVisible 已 true）——补充探针等 800ms 后 opacity=1 正常捕获；无缺陷指控，仅截图时机注记。
- 连线点击/拖拽行为与 R2 无可感知差异（连线中点悬停 ×、拖拽随动均同前）。

## 五、失败与定性汇总（三选一）

**产品缺陷候选：本轮 0 条。** 10 步全过、D-06 不回归、采样 0 空白。

**测试资产过时（0 条新增）**：13-route-topology.spec.ts 按任务指示本轮未跑（R1/R2 已定性 11/11 全败纯资产过时、spec 未重写，结论维持，直接引用前两轮报告）。

**环境因素（1 条）**：auth boot 刷新竞态再现 1 次——flow3 首航被弹回登录页，重登即恢复（login=2，全程 429=0）。与 R1（2 次）/ R2（3 次）同源，继续支持契约 §16.11 遗留②单独立项。

**脚本口径误报 2 条（已澄清，非缺陷）**：S7 `dialogClosed=false` 与 BONUS `cancelled=false` 均为「隐藏 DOM 计入 count」的检测口径问题，截图核实弹窗真关、画布可交互（11-import-ok.png / 13-auto-layout.png）。

## 六、优化观察（不改代码，仅记录）

1. validate 响应含 `published_conflicts`（与 conflicts 并列列出已发布同名）——发布态冲突先行可见，好评（46828e1 前后均在，本轮显式记录）。
2. 导入弹窗失败后不自动关窗、遮罩保留（与 R1/R2 一致）——行为正确但挡整页，体验向旧议维持。

## 七、环境备注与清理核对

- 登录次数（UI 登录 admin）：sampling=1、flow3=2（首航被踢重登 1 次）、pubshot=1，共 **4 次**；**429 = 0**。
- Playwright：仓内依赖（createRequire 指向 gateway4j-admin-ui），chromium 缓存复用，未安装/未升级；本轮全程用独立 node 脚本（sampling/flow3/pubshot.mjs），**未跑 `npx playwright test`，未新建 test-report 目录**（仓内现有未跟踪 test-report 目录均他轮遗留，未动）。
- 未动栈：admin/gateway/vite 三进程（PID 47522/47629/47652）原样在跑；DB 写入仅经 UI/API 正常链路（psql 只做只读 SELECT）；夹具全部 `e2e_blb3_` 前缀。
- **清理核对（动手前 → 收尾后）**：
  - `gw_route` 活行：10（全种子）→ **10（全种子）**，`route_name like 'e2e%'` 活行 **0 → 0**（e2e_blb3_svc / e2e_blb3_imp / e2e_blb3_api.example.com 均经 UI 删除真删，svc 先断边再删）
  - `gw_route_condition`：8 → 实验中最高 9（连线 id=69）→ 悬停断边删除后 **8（= 基线）**
  - `gw_ui_layout`：0 → 拖拽写回 → 收尾自动排版还原 → **0（= 基线）**
  - `gw_plugin` = 9 / `gw_route_plugin_binding` = 16 总 10 活（与动手前一致；多的 1 条软删行系动手前已存在的环境漂移，未动）
  - 发布弹窗探针零状态变更：`payment_service` 仍 DRAFT
- 原始记录：sampling.log + sampling-rows.json、flow3.log + flow3-summary.json（含全量 netLog 抓包）、pubshot.log；脚本 sampling/flow3/pubshot.mjs 可复查；图片证据 35 张（10 采样 + 25 流程/实验/探针/清理）。
