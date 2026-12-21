# 业务线 03 — 路由生命周期与条件/过滤/绑定配置（route-lifecycle）

- 执行时间：2026-12-21（UTC 05:09–05:11），headless chromium 1440×900，浏览器 UI 登录 1 次（无 429 / 无被踢）。
- 结果：**12 例：PASS 11 / FAIL 1 / BLOCKED 0**；缺陷 D-01（P2，L3-04）+ D-02/D-03/D-04（P3）。
- 环境：console error 0、pageerror 0、HTTP≥400 0、requestfailed 0；唯一业务错误信封为预期重名 10609。
- 证据目录：`evidence/03-route-lifecycle/`；明细：`parts/03-route-lifecycle.json`。

## 用例结果

| 用例 | 名称 | 结果 | 耗时(ms) | 要点 |
|---|---|---|---|---|
| L3-01 | 新建入口与必填校验 | PASS | 3485 | 工具栏三入口（域名/路径/服务）可见；空表单提交钮 disabled、无请求、弹窗保持；SERVICE 非法 upstream →「上游地址须为 http(s):// 开头的完整地址」；RULE 非法 path →「路径须以 / 开头且不含空格」；DOMAIN 默认 `*` 可提交 |
| L3-02 | 创建 BACKEND 服务路由 | PASS | 1873 | 新建服务：upstream `http://localhost:8081`、名称 `reg21_backend_01`、备注 → toast「路由已创建」、节点出现、DB DRAFT/BACKEND、metadata `{"node_role":"SERVICE"}`、自动选中回显 |
| L3-03 | 创建 DISPATCH 路径分发路由 | PASS | 1906 | 新建路径：`/reg21-dispatch/**`（无名称字段，route_name 取 path）→ 节点出现、DB DRAFT/DISPATCH、metadata `{"node_role":"RULE"}` |
| L3-04 | 分发/条件规则配置 | **FAIL** | 5301 | 侧栏无分发条件规则编辑器；拖线成功自动写入一条 PATH CONTAINS（POST conditions 200，条件行 96），无配置弹窗；删边无确认直接 DELETE（见 D-01/D-02） |
| L3-05 | 重名校验 | PASS | 1147 | 同名再提交 → 表单内错误「路由名称已存在」（信封 10609），弹窗保持打开；DB 同名仍 1 行 |
| L3-06 | 概览只读/编辑与复制配置 | PASS | 27158 | 概览回显正确；改 remark/tags/name 保存落库并改回原名；`rt-act-copy` 生成 `reg21_backend_01_copy`（DRAFT，非只读动作），随后经 UI 删除副本 |
| L3-07 | 过滤器 tab 增改删 | PASS | 10692 | 添加 `StripPrefix=1` → DB 行；编辑为 `StripPrefix=2`（替换语义旧行软删）；删除后行=0、DB 全软删；`rfp-row-*` 与 DB 同步 |
| L3-08 | 准入条件/谓词 tab | PASS | 4182 | 面板按设计不列 Path（概览 path=`/reg21-dispatch/**`）；添加 Method=GET → `rfp-pred-row-0`「HTTP 方法 Method=GET」+ DB 行；删除后清空 |
| L3-09 | 路由段插件绑定 | PASS | 9900 | `rpp-add` → 选「日志插件」→ `rpp-card-39`「日志插件 前后」+ DB 绑定（plugin_id=-5, `{}`）；`rpp-unbind-39` 弹确认框 → 确认后软删、卡片消失 |
| L3-10 | 状态生命周期 | PASS | 17007 | 发布（首次发布 diff + 描述）→ PUBLISHED（v1）；已发布只读：仅 下线/复制，无删除钮+只读提示；下线 → OFFLINE「已下线」（非 DRAFT，v2）；再删除 → 确认 + 撤销条 5s → 真删（见 D-04） |
| L3-11 | 删除确认交互与清理 | PASS | 15489 | 删除确认框「确认删除该路由？」取消→节点/DB 保持；确认→乐观移除+撤销条→5s 真删；无 active reg21 残留；UI 恢复网关共享段面板 |
| L3-12 | 边界校验与表单字段切换 | PASS | 5195 | RULE 空/无 `/`/含空格 path 分别提示；SERVICE `ftp://bad`、256 字符名称报错；DOMAIN `bad host` 报错；三入口字段随类型切换正确（见 D-03 文案不一致） |

## 缺陷详情

### D-01（P2 · L3-04）v2 管理台缺少分发条件规则编辑器（拖线仅静默生成固定 PATH CONTAINS，无法配置/编辑条件）
- **现象**：路径/分发节点（rule）侧栏只有 概览 / 准入条件（SCG 谓词 `gw_route_predicate`）/ 过滤器 / 插件 / 历史版本，无任何 `gw_route_condition` 编辑入口（按钮清单：概览、发布、复制配置、删除、准入条件、添加准入条件、过滤器、添加过滤器、插件、添加插件、历史版本；侧栏 select 数=0）。
- **拖线**：从 `topo-port-out` 拖到自建后端节点松手 → `POST /v1/routes/{id}/conditions` 直接写入 `PATH CONTAINS /reg21-dispatch`（priority=1），**全程无弹窗**；锚点 tooltip 为「拖动连线建立域名 → 路径 → 服务关系」，代码注释仍称「松开即弹窗配置路由规则」，实际不存在。
- **编辑能力**：条件类型/算子/键/值/优先级均不可改；已有条件行无法在 UI 回显或编辑，只能悬停 × 删除。含完整条件表单的 `RouteEditForm.vue`（`ref-section-conditions`）未被任何路由引用，v2 路由无决策树/条件编辑页。
- **期望**：侧栏或连线松手后可打开条件规则编辑器，选择类型（PATH/HEADER/QUERY/BODY/GROOVY/WEIGHT）、算子、键值、目标并保存；已有行可回显/编辑/删除。
- **修复意见**：复用既有 `POST/PUT /v1/routes/{id}/conditions`、`DELETE .../conditions/{condId}` 新增条件编辑弹窗：侧栏增「分发条件」分栏，或拖线松手后弹窗预填 PATH CONTAINS 前缀待确认；并接入或删除孤立的 `RouteEditForm.vue`。

![L3-04 侧栏无分发条件编辑器](evidence/03-route-lifecycle/L3-04-02-predicates-tab.png)
![L3-04 拖线后直接生成条件边、无配置弹窗](evidence/03-route-lifecycle/L3-04-03-after-drag-connect.png)
![L3-04 拖线后全页](evidence/03-route-lifecycle/L3-04-04-after-drag-connect-full.png)

### D-02（P3 · L3-04）悬停连线 × 删边无二次确认
- **现象**：悬停可编辑连线出现红色 ×，点击即 `DELETE /v1/routes/{id}/conditions/96`（200），`confirmAppeared=false`，仅 toast「操作成功」；条件行随即消失、拓扑刷新。
- **期望**：危险操作先弹 FcConfirm（danger），取消不发请求。
- **修复意见**：`Topology.vue onEdgeDisconnect` 前置 `useFcConfirm({ variant: 'danger', ... })`。

![L3-04 悬停连线显示 ×](evidence/03-route-lifecycle/L3-04-05-edge-delete-hover.png)

### D-03（P3 · L3-12）服务名称校验文案与实际规则不一致
- **现象**：文案「路由名称须为 2–50 位字母、数字或下划线」仅在长度 >255 时出现；实际允许空（回退上游地址）、1 字符（`x`）、任意字符，提交按钮均可用。
- **修复意见**：统一口径——保留「可选+回退」则改文案为「路由名称不能超过 255 个字符」并同步 en-US；或按文案正则实施校验。

![L3-12 256 字符名称触发 2–50 位文案](evidence/03-route-lifecycle/L3-12-service-boundary.png)

### D-04（P3 · L3-10）删除路由不清理 `gw_route_version`，发布/下线后删除残留孤儿版本行
- **现象**：发布（PUBLISH 快照）+ 下线（OFFLINE 快照）后删除路由，`gw_route_version` 仍留 2 条 `route_id` 指向已软删路由的行（`deleteRoute` 仅级联 condition/binding/谓词/filter）。
- **期望**：删除后不残留孤儿版本行（或明确保留策略并文档化）。
- **修复意见**：`deleteRoute` 同步删除/标记该 route_id 的版本行，或增加清理任务；若为审计保留则在 ADR 声明并让查询过滤存活路由。

![L3-10 删除后节点消失](evidence/03-route-lifecycle/L3-10-deleted.png)

## 清理与基线核对

- UI 删除：`reg21_backend_01`（L3-10，发布→下线→删除）、`reg21_backend_01_copy`（L3-06 复制后删除）、`/reg21-dispatch/**`（L3-11 取消→确认）。全部经确认对话框 + 5s 撤销窗口软删。
- psql 清理（仅可证明属于本次 3 条 reg21 路由 id 的行，已校验 route_name 均为 `reg21_`/`/reg21-` 前缀）：`gw_route_version` 2 行、`gw_route_plugin_binding` 1 行、`gw_route_filter` 2 行、`gw_route_predicate` 1 行、`gw_route_condition` 0 行。
- 清理后 DB：**routes active 15**（all 150 = 基线 147 + 本次 3 条 reg21 软删行，保留未硬删）、**plugins active 9**（all 10）、**bindings active 10 / all 20**、**conditions 12**、**route_version 0**、filters 4/38、predicates 1/24、`reg21 active 0`（all 3，均 is_deleted=1）、`gw_ui_layout` version 5 且 positions 三键不变。
- 种子/用户数据未触碰；UI 已恢复网关共享段面板。

![清理后拓扑](evidence/03-route-lifecycle/L3-11-topology-after-cleanup.png)
![清理收尾（psql 残留清理后）拓扑](evidence/03-route-lifecycle/L3-cleanup-topology-final.png)

## 环境与观测（非缺陷）

- 基线漂移：`baseline.json` 未含 filter/predicate 计数，实测基线 filters 4/38、predicates 1/24，清理后一致。
- 前两次运行因 QA 脚本自身问题作废（row_to_json 大整数丢精度、`.then` 误用、L3-08 命中 el-select 输入框），aborted 遗留的 2 条 reg21 路由（无依赖行）已校验后硬删；正式结果取第三次运行。
- `rt-act-copy` 非只读：点击即创建 DRAFT 副本路由（`_copy` 后缀，连带复制条件/绑定/谓词/filter）。
- 下线返回 OFFLINE「已下线」而非 DRAFT，可再发布/编辑/删除。
- 准入条件面板按设计隐藏 Path 谓词（Path 由概览 path 字段承载）。
- 新建的游离 BACKEND 与游离 RULE 节点在自动布局下位置重叠（`L3-10-published.png` 可见），功能无影响，供拓扑/排版线参考。
