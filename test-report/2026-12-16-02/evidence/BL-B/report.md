# BL-B 路由拓扑工作台 回归报告 R4（HEAD `019da6e`，2026-12-16，扫保轮）

**结论行**：BL-B R4 收官（019da6e）：冷加载采样 **10/10 全净 0 空白**（部署后 ~16 分钟窗口、CDP 禁缓存、zoom 全 100%、console/4xx/网络失败全 0）——四轮合并 R1 冒烟 1 空白 / R2 0/20 / R3 0/10 / R4 0/10，定性维持【冷启动窗口偶发时序竞态，暖态不复现，P2 观察项】；D-06 抽查【不回归，修复持续生效】；10 步扫保 **10/10 全过 + 0 产品缺陷**；019da6e 连线兜底改动（'/' 防静默）顺带观察：拖线 preview/边标签/悬停 × 无可见变化，RULE→无路径 SERVICE 连线新语义（继承源路径前缀 / 双方无路径拒绝）实测生效；auth boot 竞态本轮 0 次；库已还原基线（路由 10 / 条件 8 / 布局 0 / 插件 9 / 绑定 17 总 10 活，e2e 存活 0）。

- 仓库 main @ `019da6e`，工作区干净（他轮 test-report 未跟踪目录未动）；栈：admin-boot PID 58956 :9301 / gateway-boot PID 59071 :9300 / vite PID 59143 :9302 全 UP 未动（10:32:46/10:33:15 部署起跑）。
- 基线（动手前存档，只读 SELECT）：`gw_route` 活行 **10**（全种子，e2e 活行 0；e2e_blb3 等历史夹具均为软删行 is_deleted=1）/ `gw_route_condition` **8** / `gw_ui_layout` **0** / `gw_plugin` **9** / `gw_route_plugin_binding` **17 总 10 活**（较 R3 动手前 16 总又多 1 条软删行，动手前已存在的环境漂移，非本轮写入，未动）。

## 一、采样专节：画布首载竞态 P2 跟踪（对照三轮口径）

**口径**：部署 10:32:46（admin）/10:33:15（vite）完成；采样 10:49:31–10:52:0x 执行（部署后 **~16 分钟**，与 R3 的 19–21 分钟窗口可比）。10 次全新 page + CDP `Network.setCacheDisabled` 禁缓存、8s 观察窗、250ms 轮询；单 context 登录 1 次贯穿；空白判定 = canvas 在 + 0 节点 + 无 skeleton/error/empty。

| # | 判定 | zoom | 节点/边 | console | HTTP≥400 | 网络失败 |
|---|---|---|---|---|---|---|
| L1–L10 | **10/10 OK**（cl4-01..10-ok.png） | 10/10 = **100%** | 11/10 每次齐（与 R3 同） | 0 | 0 | 0 |

- 「先空后自愈」中间态：0 例（各次首帧快照即 11 节点；tFirstNode 2–5ms，口径同 R3「goto+1.2s 后起算」，绝对值不与 R2 对比）。
- auth boot 竞态：0 次（R1 2 次 / R2 3 次 / R3 1 次 / R4 0 次）。
- **窗口口径注意（如实记录）**：10:33–10:49 间其他 BL 线可能并发预热过 vite 模块图——本轮是「部署后窗口」而非「严格首访冷 vite」，与 R3 同款限制。

**四轮合并表**：

| 轮次 | HEAD | 采样时机 | 结果 |
|---|---|---|---|
| R1 冒烟 | ca2b16e | 部署 16:53 后即时 | **1 次画布全空白 + zoom 钉 20%** |
| R2 实验 A | 54c93e0 | 部署日暖 vite，20 次禁缓存冷加载 | **0/20 空白**（zoom 全 100%） |
| R3 | 46828e1 | 部署后 19–21 分钟，10 次禁缓存 | **0/10 空白**（zoom 全 100%） |
| R4 本轮 | 019da6e | 部署后 ~16 分钟，10 次禁缓存 | **0/10 空白**（zoom 全 100%） |

**合并定性维持：冷启动窗口偶发竞态，暖态不复现，P2 观察项。** 四轮合计 41 次受控加载 0 空白，唯一空白样本仍只来自 R1 部署窗口即时加载；机制形状（`pzFitNow()` 容器度量退化 + `PZ_MIN=0.2` 钳下限）R2 已定位。P2 继续观察，不立案为产品缺陷。

## 二、D-06 抽查专节（不回归验证）

**协议**：拓扑页导出种子包（零修改）→ 回导；再发非冲突点号名探针包。网络层全程抓包（flow4.log / flow4-summary.json）。

| 观察 | 结果 | 判定 |
|---|---|---|
| 导出 | `gateway4j-topology-2026-12-16T02-54-20.json` 6906 字节，10 条种子全量（含 `api.example.com` / `*.demo.example.com` 点号名）（d06-a-export.png + d06-export-head.txt） | ✅ |
| 原样回导·validate | `POST /v1/routes/import/validate` → **`is_valid: true`**，`invalid_definitions: []`，conflicts 列全 10 种子名，`published_conflicts` 字段在（另记） | ✅ 点号名过校验 |
| 原样回导·import | `POST /v1/routes/import` → **code 10106「数据已存在，请勿重复提交」**，弹窗保留显示文案（d06-a-import-reject.png） | ✅ 正确的同名冲突拒绝 |
| 点号名探针 | `e2e_blb4_api.example.com` 单条包 → validate `is_valid:true / conflicts:[] / invalid_definitions:[]` → import **`created:1`** → 节点上图（d06-b-probe-created.png） | ✅ 非冲突点号名可建 |

**结论：【D-06 不回归，修复持续生效】**——与 R2 实验 B / R3 结论一致；原样回导被拒原因仍是正确的 10106 同名冲突（非名称校验误拒）。

## 三、10 步扫保结果表（flow4 + s10r，单 context 贯穿）

| # | 用例 | 结果 | 要点 / 证据 |
|---|---|---|---|
| 1 | URL 匹配器 | ✅ | `/api/user/list → user_service`（经分发路由 /api/user/**）（02-url-match.png） |
| 2 | palette 新建服务 | ✅ | `e2e_blb4_svc` 一次过（03-create-service*.png）；BACKEND 窗体无 path 字段（与 R2/R3 一致） |
| 3 | 端口连线 | ✅ | a1 首试过：下锚漂移 3.6px < 6 阈值 → preview 线出现 → 松手 `POST conditions` 200（**condition_key=`/api/user` 继承源路径前缀，见 §四**）→ 边上图（04-connect*.png） |
| 4 | 拖拽 + 持久化 | ✅ | (348,123)→(411,165)；reload 后 <2px 保持（05-drag.png / 06-drag-persist.png） |
| 5 | inspector 三段 | ✅ | rt-tab-overview / rt-tab-plugins / rt-tab-filters 三段全 is-open；概览（名称/上游/排序/标签/描述+发布/复制配置/删除）、插件路由段空态+添加、过滤器 0+添加（07/08/09-inspector-*.png） |
| 6 | 导出（含夹具） | ✅ | 7669 字节、12 个名称、含 svc+探针（10-export-json.png + export2-head.txt） |
| 7 | 导入合法包 | ✅ | `e2e_blb4_imp` created → 节点上图；脚本记 dialogClosed=false 经截图核实为隐藏 DOM 口径误报（与 R2/R3 同型），画布无遮罩（11-import-ok.png） |
| 8 | 自动排版 + 撤销 | ✅ | 无确认框直接执行 + 撤销条 → 撤销 1:1 回手动坐标、撤销条消失（13-auto-layout.png / 14-undo.png） |
| 9 | 缩放控件 | ✅ | 96% → −×2=61% → +×1=77% → fit=96%，档位自洽（15-zoom.png）；初始 96% 与 R3 91% 不同系视口/布局差异，链路一致 |
| 10 | 悬停断边 | ✅（s10r 重跑） | 主流程轮该边在 §四观察动作中被误点删除（测试顺序自伤，17-edge-disconnect-FAIL.png 留证）；独立重跑：连线→悬停边中点 × 出现（16-edge-del-hover.png）→ 点击 → `DELETE conditions/77` 200 → 边消失（17-edge-disconnect.png / s10r-connect.png） |

**10/10 全过。** 全程 console / pageerror / HTTP≥400 / 网络失败 **全 0**（flow4-summary + s10r.log）。

## 四、019da6e 连线交互顺带观察（BL-C 主验区，仅记录不深测）

019da6e 动了 TopologyGraph.vue（7 行）/ Topology.vue（22 行）：「RULE→无路径 SERVICE 拖线继承源路径前缀；两端均无具体路径则拒绝连线，防静默 `'/'` 全捕；移除未用的 edgeClick emit 与过期边标签文案」。

- **继承语义实测生效（核心观察）**：`/api/user/**`（RULE）拖线到无路径 `e2e_blb4_svc`，`POST /v1/routes/-201/conditions` body = `condition_key:"/api/user", condition_value:"/api/user"`（id=76）——**R3 同场景（46828e1）是 `"/"` 全捕**（R3 flow3.log cond-post id=69），兜底修复按 commit 意图落地。
- **连线渲染无可见变化**：下锚 hover、拖线 preview（.topo-connect-preview）、松手成边、边的贝塞尔路径形状与 R3 无可感知差异（04-connect-mid.png / 04-connect.png vs R3 同名图）。
- **边标签文案移除可见**：R3 画布顶部提示为「单击路由管理插件 · 双击查看详情 · **连线标签为匹配路径**」；R4 变为「单击节点在右侧配置属性、插件与过滤器 · 拖动连线建立层级关系」——对应 commit「移除过期边标签文案」；R4 新边 DOM textContent 仅剩悬停 × 的「断开连线」，无路径标签文本。
- **edgeClick 移除行为注记**：连线中点即悬停 × 的悬挂点——观察脚本点击边中点实际命中 ×，边即时断开（`DELETE conditions/76` 200 + 「操作成功」toast，04b-edge-click-obs.png）。× 点击即删无确认框（与 R3 S10 行为一致，非本轮变化）；纯「点边空白处」的独立行为未能分离观察（× 恰悬停于中点），如需精确归因归 BL-C 主验。
- 双端无路径拒绝连线分支未测（构造两侧均无路径的合法拖线场景超出本轮顺带范围），归 BL-C。

## 五、失败与定性汇总（三选一）

**产品缺陷候选：本轮 0 条。** 10 步全过、D-06 不回归、采样 0 空白、019da6e 连线兜底语义落地正确。

**测试资产过时（0 条新增）**：13-route-topology.spec.ts 按任务指示未跑（R1/R2 已定性 11/11 全败纯资产过时，结论维持，直接引用前轮报告）。

**环境因素（1 条）**：auth boot 刷新竞态再现 1 次——flow4 首航被弹回登录页，重登即恢复（UI 登录共 4 次，全程 429=0）。与 R1（2 次）/ R2（3 次）/ R3（1 次）同源，继续支持契约 §16.11 遗留②单独立项。

**脚本口径误报 / 测试顺序自伤（非缺陷，均澄清）**：
1. S7 `dialogClosed=false`——隐藏 DOM 计入 count 的检测口径问题，截图核实弹窗真关、画布可交互（11-import-ok.png）。
2. S10 首跑 FAIL——§四观察动作点击边中点误触悬停 × 把边删了，后续无边可断；独立重跑 s10r 干净通过（17-edge-disconnect-FAIL.png 留证）。教训：悬停 × 就挂在中点，「点边」与「断边」两个动作天然耦合，观察脚本不应在 S10 前点击边。

## 六、优化观察（不改代码，仅记录）

1. validate 响应含 `published_conflicts`（与 conflicts 并列列出已发布同名）——发布态冲突先行可见，好评（019da6e 前后均在，本轮显式记录）。
2. 导入弹窗失败后不自动关窗、遮罩保留（与 R1/R2/R3 一致）——行为正确但挡整页，体验向旧议维持。
3. 悬停 × 与边中点重合 + 点击即删无确认——误点边即断线（本轮实测发生一次）；配合「断开连线」无确认框，建议后续评估把 × 挪离几何中点或加轻确认（归 BL-C/UX 线裁决，非缺陷指控）。

## 七、环境备注与清理核对

- 登录次数（UI 登录 admin）：sampling=1、flow4=2（首航被踢重登 1 次）、s10r=1，共 **4 次**；**429 = 0**（flow4 http4xx=0、sampling http4=0、s10r 无 ≥400）。
- Playwright：仓内依赖（createRequire 指向 gateway4j-admin-ui），chromium 缓存复用，未安装/未升级；全程独立 node 脚本（sampling/flow4/s10r.mjs），**未跑 `npx playwright test`，未新建 test-report 目录**（仓内既有未跟踪 test-report/2026-12-16-01/ 系他轮遗留，未动）。
- 未动栈：admin/gateway/vite 三进程（PID 58956/59071/59143）原样在跑；DB 仅只读 SELECT（psql 经 docker exec pg-17）；夹具全部 `e2e_blb4_` 前缀；**零代码改动**。
- **清理核对（动手前 → 收尾后）**：
  - `gw_route` 活行：10（全种子）→ **10（全种子）**，`route_name like 'e2e%'` 活行 **0 → 0**（e2e_blb4_svc / e2e_blb4_imp / e2e_blb4_api.example.com / e2e_blb4_svc2 均经 UI 删除，DB 呈软删行 is_deleted=1）
  - `gw_route_condition`：8 → 实验中最高 9（连线 id=76，s10r 又建 id=77）→ 断边删除后 **8（= 基线）**
  - `gw_ui_layout`：0 → 拖拽写回 → 收尾自动排版还原 → **0（= 基线）**
  - `gw_plugin` = 9 / `gw_route_plugin_binding` = 17 总 10 活（与动手前一致；较 R3 动手前多的 1 条软删行系动手前已存在的环境漂移，未动）
  - 发布态零变更：本轮未触碰任何「发布」按钮（R3 已验过发布弹窗存在性，本轮任务不含）
- 原始记录：sampling.log + sampling-rows.json、flow4.log + flow4-summary.json（含全量 netLog 抓包）、s10r.log；脚本 sampling/flow4/s10r.mjs 可复查；图片证据 35 张（10 采样 + 20 流程/观察 + 5 D-06/重跑）。
