# 可视化网关产品需求文档（PRD）

> 接口与字段以 `docs/reference/api-contract.md` 与 OpenAPI（`GET /v1/api-docs`）为准；本文描述产品级需求与验收口径。

## 1. 基础信息

### 1.1 项目信息表

| 项 | 值 |
|---|---|
| 项目名称 | 可视化网关（gateway4j） |
| 项目代号 | gateway4j-V1.0 |
| 文档状态 | 现行基线（2026-12-18 文档治理修订） |
| 创建日期 | 2026-07-13 |
| 负责人 | 仓库维护者（justin） |
| 管理模型 | YML 单管理员（无 RBAC 用户/角色表，见 §2.2） |

### 1.2 修订历史

| 版本号 | 修订日期 | 修订类型 | 修订内容摘要 | 修订人 | 审核 / 批准人 |
|---|---|---|---|---|---|
| V1.0.0 | 2026-07-13 | 新建 | 初始化发布，核心功能需求 | - | - |
| V1.1.0 | 2026-07-18 | 更新 | 扩展内置插件至 20+；新增路由条件/绑定/插件链/插件类型 Schema 接口需求；更新 API 契约至 V1.2.0 | - | - |
| V1.2.0 | 2026-07-19 | 更新 | 新增路由导入导出、开放 API（HMAC 签名）；内置插件扩展至 30 种（新增钉钉认证、安全水印）；API 契约至 V1.3.0 | - | - |
| V1.3.0 | 2026-12-18 | 更新 | 文档治理：状态转现行基线；角色权限表改写为 YML 单管理员模型；清理原型占位与 Apifox 引用（契约改指 `docs/reference/api-contract.md`）；技术栈对齐 Spring Boot 3.5.16；配置推送叙述对齐 Redis pub/sub（ADR-004）；DoD 覆盖率对齐现行质量门禁 | 维护者 | - |

---

## 2. 导言与业务模型

### 2.1 项目背景

#### 痛点描述

当前 Java 生态网关存在以下问题：

- **Spring Cloud Gateway**：无可视化配置，路由和过滤器需硬编码，每次变更需重新部署；路由模型为扁平匹配，无法表达多层条件分发逻辑
- **Apache ShenYu**：有 Admin 后台但仅表单配置，无流程图编排；路由为单层条件匹配，不支持嵌套分发；自定义插件必须写 Java 打包，轻量逻辑过重
- **APISIX / Kong**：Lua 技术栈，Java 团队维护成本高，插件开发需跨语言

#### 产品定位

gateway4j 是面向 Java 团队的可视化 HTTP 网关平台，基于 Spring Cloud Gateway 构建，提供流程图式路由编排、插件化过滤器体系、多层分发路由决策，以及实时状态监控。面向 WEB 门户和小程序门户场景。

#### 业务价值

- 路由配置效率：代码配置 → 可视化拖拽，配置变更时间从小时级降至分钟级
- 运维门槛：需研发介入 → 运维自主配置，减少 80% 研发配合工时
- 轻量定制：写 Java 打包 → Groovy 脚本热加载，定制逻辑从天级降至分钟级

### 2.2 用户与访问控制（YML 单管理员模型）

> 原设计的 RBAC 用户/角色/权限体系（`ROLE_ADMIN`/`ROLE_OPS`/`ROLE_DEV`/`ROLE_GUEST` 与 `gw_user` 等表）已随 2026-12 管理面精简整体移除，本节按现行实现改写。

现行管理面采用 **YML 单管理员模型**，无数据库用户/角色/权限表：

- 管理员账号密码通过 `application.yml` 的 `gateway4j.admin.username` / `gateway4j.admin.password` 配置，环境变量 `GATEWAY4J_ADMIN_USERNAME` / `GATEWAY4J_ADMIN_PASSWORD` 覆盖，密码支持明文或 BCrypt 哈希
- 登录签发 JWT（framework4j-accesstoken，access_token ≤ 2h / refresh_token ≤ 30d），管理端接口经 `@RequiresToken` 保护
- 后端各接口只校验登录态，不再做权限码/角色判定；前端按登录态控制页面与按钮显隐（`usePermission()` 仅返回登录态）
- 因此"只读访客"等差异化角色当前不成立：任何持有有效账号的人拥有全部管理能力，账号本身必须保密（密钥管理见 `docs/operations/secret-rotation.md`）

### 2.3 全局业务流程图

> 以下泳道图采用 UML 序列图表示，每个 participant 代表一个泳道角色。

#### 2.3.1 运行时请求流程（泳道图）

```mermaid
sequenceDiagram
    participant U as 用户/客户端
    participant GW as gateway4j 网关引擎
    participant P as 插件链（单链）
    participant B as 后端服务

    U->>GW: HTTP 请求
    GW->>GW: 分发路由决策（条件匹配）
    GW->>P: 前置段（外→内：共享段插件 → 路由段插件）
    P-->>GW: 插件处理完成（短路则转发不发生，外层后置段照常执行）
    GW->>B: 转发请求（SCG 原生转发，链的终点）
    B-->>GW: 后端响应
    GW->>P: 后置段（内→外回程：路由段插件 → 共享段插件）
    P-->>GW: 插件处理完成
    GW-->>U: HTTP 响应
```

#### 2.3.2 配置管理流程（泳道图）

```mermaid
sequenceDiagram
    participant OP as 运维/研发
    participant UI as 管理后台 UI
    participant API as Admin API
    participant DB as PostgreSQL
    participant REDIS as Redis pub/sub
    participant INST as 网关实例

    OP->>UI: 编辑路由/插件配置
    UI->>API: PUT/POST 请求
    API->>DB: 持久化配置
    API->>REDIS: 事务提交后发布 gateway4j:config:changed
    REDIS->>INST: 推送变更（秒级）
    INST->>INST: 全量重载配置 + 更新 Caffeine 快照 + 重建路由树/插件链
    API-->>UI: 返回成功
    UI-->>OP: 显示保存成功
    Note over INST: 兜底：每 60s 指纹轮询比对；每 5min 一致性巡检自愈（ADR-004/020/021）
```

---

## 3. 功能需求详述

### F-ROUTE-001 - 动态路由配置

#### 1. 入口与路由

- 菜单路径：路由拓扑（路由列表已于 2026-12 并入拓扑工作台，不再保留独立列表页）
- 前端路由：`/v2/routes/topology`（`/v2/routes` 重定向至此）
- 路由名：V2RouteTopology
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md` 与应用内联插件引导）。

#### 3. 交互要素

- **页面加载逻辑**：进入时加载拓扑结构（API: GET /v1/monitor/topology）与路由清单（API: GET /v1/routes），地图展示结构连线与路由匹配路径
- **加载状态**：Skeleton 屏显占位
- **组件化建议**：
  - 拓扑画布 → components-v2/topology/TopologyGraph.vue
  - 共享段面板 → SharedChainPanel.vue
  - 路由段插件面板 → RoutePluginPanel.vue

#### 4. 数据元素与输入校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 路由名称 | Input | 是 | 2-50 位，字母数字下划线 | "路由名称需 2-50 位字母数字下划线" | `route_name VARCHAR(50)` | - |
| 路由类型 | Select | 是 | 必选 | "请选择路由类型" | `route_type VARCHAR(20)` | `ROUTE_TYPE` |
| 路由状态 | Tag | 否 | 显示当前状态 | - | `status VARCHAR(20)` | `ROUTE_STATUS` |
| 匹配路径 | Input | 条件必填（后置路由时必填） | 合法 URI 路径，以 / 开头 | "请输入合法路径" | `path VARCHAR(500)` | - |
| 后端地址 | Input | 条件必填（后置路由时必填） | 合法 HTTP(S) URL | "请输入合法后端地址" | `upstream_url VARCHAR(500)` | - |
| 条件规则 | JSON Editor | 条件必填（分发路由时必填） | 合法 JSON | "条件规则格式错误" | `conditions TEXT` | - |
| 描述 | Textarea | 否 | ≤ 200 字 | "描述不超过 200 字" | `remark VARCHAR(200)` | - |

#### 5. 边界逻辑

- **防重提交**：路由保存按钮点击后置灰（Loading），前端自动携带 Idempotency-Key Header；后端幂等校验当前未接线、待启用
- **路由状态机**：

```mermaid
stateDiagram-v2
    [*] --> 草稿: 创建路由
    草稿 --> 已发布: 发布
    草稿 --> 逻辑删除: 逻辑删除 (is_deleted=1)
    已发布 --> 已下线: 下线
    已发布 --> 变更中: 修改配置
    变更中 --> 已发布: 重新发布
    变更中 --> 已下线: 放弃变更
    已下线 --> 已发布: 重新发布
    已下线 --> 逻辑删除: 逻辑删除 (is_deleted=1)
    逻辑删除 --> [*]
```

> 删除通过 is_deleted=1 标记，不改变 status 字段

- **分发路由嵌套深度**：最大 5 层，超出前端提示"分发路由嵌套不可超过 5 层"
- **循环检测**：保存时后端校验分发路由是否存在循环引用，存在则拒绝并返回错误
- **配置推送**：路由发布/下线后，配置变更推送至所有网关实例（通常秒级，推送不可用时 ≤ 60s 轮询兜底，见 F-CONFIG-001）

#### 6. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/routes | GET | 路由列表（树形，含 children + plugins） | route_type, status |
| 2 | /v1/routes | POST | 创建路由 | route_name, route_type, path, upstream_url, conditions, bindings |
| 3 | /v1/routes/{id} | PATCH | 修改路由（含 parent_route_id） | route_name, conditions, upstream_url, parent_route_id |
| 4 | /v1/routes/{id} | DELETE | 删除路由（草稿/已下线） | - |
| 5 | /v1/routes/{id}/publish | POST | 发布路由 | - |
| 6 | /v1/routes/{id}/offline | POST | 下线路由 | - |
| 7 | /v1/routes/validate | POST | 校验路由配置（循环检测等） | conditions |
| 8 | /v1/routes/sort | PUT | 批量路由排序（拖拽） | route_ids |
| 9 | /v1/routes/{id}/conditions | POST | 添加单条分发条件 | condition_type, operator, target_route_id |
| 10 | /v1/routes/{id}/conditions/{condId} | PUT | 修改单条分发条件 | condition_type, operator |
| 11 | /v1/routes/{id}/conditions/{condId} | DELETE | 删除单条分发条件 | - |
| 12 | /v1/routes/{id}/children | GET | 查询子路由列表 | - |
| 13 | /v1/routes/{id}/plugins | GET | 查询路由绑定插件列表 | - |
| 14 | /v1/routes/{id}/plugins | POST | 绑定插件到路由 | plugin_id, binding_config |
| 15 | /v1/routes/{id}/plugins/{bindingId} | PUT | 修改绑定配置 | binding_config |
| 16 | /v1/routes/{id}/plugins/{bindingId} | DELETE | 解绑插件 | - |
| 17 | /v1/routes/{id}/plugins/sort | PUT | 路由级插件排序（拖拽） | binding_ids |
| 18 | /v1/routes/{id}/plugin-chain | GET | 预览完整插件链 | - |
| 19 | /v1/routes/export | GET | 导出路由包 | route_ids, status |
| 20 | /v1/routes/import | POST | 导入路由包 | data, strategy |
| 21 | /v1/routes/import/validate | POST | 导入预检 | data |

契约维护：`docs/reference/api-contract.md`

---

### F-ROUTE-002 - 图形化路由编排

> 现状（2026-12）：独立编排画布页已下线，图形化编排由「路由拓扑」页（F-ROUTE-003）承载；原画布独立接口 `GET/PUT /v1/routes/{id}/canvas` 已随管理面精简删除。连线即分发条件（`gw_route_condition`），`parent_route_id` 只管树嵌套，拓扑连线以分发条件为准。

#### 1. 入口与路由

- 菜单路径：路由拓扑
- 前端路由：`/v2/routes/topology`
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md`）。

#### 3. 交互要素

- **画布操作**：自研拓扑画布（`components-v2/topology/TopologyGraph.vue`，无 Vue Flow 依赖）；网关 → 路由连线标签 = 配置匹配路径；节点拖动连线随动、Shift+方向键微调、右下角缩放工具条
- **节点操作**：右键菜单（详情 / 发布 / 下线 / 复制 / 删除 / 决策树等）、节点「＋」页内新建路由窗体、自动排版（10 秒撤销）
- **条件编辑**：分发条件的类型 / 算子 / 键值 / 目标路由在表单与决策树中编辑，保存后连线即时刷新

#### 4. 数据元素与输入校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 条件类型 | Select | 是 | 必选 | "请选择条件类型" | `condition_type VARCHAR(20)`（gw_route_condition） | `COND_TYPE` |
| 优先级 | InputNumber | 否 | ≥ 0 | "优先级需 ≥ 0" | `priority INT`（缺省按 0 落库） | - |
| 目标路由 | Select | 是 | 必选现有路由 | "请选择目标路由" | `target_route_id BIGINT` | - |

#### 5. 边界逻辑

- 分发路由不挂条件不分流；后置路由不可作为分发源
- **分发路由嵌套深度**：最大 5 层，超出前端提示"分发路由嵌套不可超过 5 层"
- **循环检测**：保存时后端校验分发路由是否存在循环引用，存在则拒绝并返回错误

#### 6. 接口需求

编排相关接口（拓扑、条件 CRUD、单条操作、模拟）统一见 F-ROUTE-003 §6 与 `docs/reference/api-contract.md`。

---

### F-ROUTE-003 - 路由拓扑

#### 1. 入口与路由

- 菜单路径：路由拓扑
- 前端路由：/v2/routes/topology
- 路由名：V2RouteTopology
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md`）。

#### 3. 交互要素

- **结构化拓扑图（S26；S26-F3 起起点只留网关）**：起点只留「网关集群」（客户端与插件链节点不出现在本页），网关 → 每个根路由一条合成边（标签 = 配置 path），路由节点紧凑（高 52，带插件行 +22）；展示连线与路由匹配路径；复用拓扑总览的地图本体（已抽共用组件），**不含任何指标与健康数据**——无 KPI 四卡、无节点 QPS / P95、无上游可达状态点与延迟、无待处理 / 实时事件 / 上游健康与数据来源徽章，不调用 traffic-summary 与审计接口
- **缩放与平移（S26-F3）**：进页「适应」（整图居中完整显示，比例上限 1）；右下角工具条缩放（每步 ×1.25，20%–400%）与「适应」；`Ctrl/⌘ + 滚轮` 以光标为中心缩放；拖动空白处平移（限位：两轴可见交集 ≥ 120px、小轴居中；窗口 resize 回「适应」）；平移只从空白背景起拖——从节点起拖是移动节点，位移超 4px 不触发选中
- **右栏三态（S26-F3 固定两列 + 336px 右栏常驻，选中不再引起地图重新缩放）**：未选中 = 占位态；**选中路由** = 「概览 / 插件」标签页（S27）——概览 = 单路由详情与操作区，插件 = 路由段插件管理（共享段只读并标出被本路由覆盖的位置），改完地图即时刷新；**选中网关** = 「插件链（共享段）」面板（S26-F4）——定义总开关 / 位置配置 / 移出共享段 / ↑↓ 排序 / 添加，请求体与链页共享段泳道逐项一致、只做共享段写操作；Esc 清选中回占位态
- **节点右键菜单（S27）**：详情 / 调试台 / 试一试 / 编辑 / 发布 / 下线 / 删除 / 复制 / 画布 / 决策树 / 发布页，显隐与路由列表页逐项一致（「决策树」仅分发路由，为本页新增入口）
- **单条操作与删除撤销（S27）**：快捷发布 / 下线 / 复制 / 删除，请求体、确认与提示与列表页逐项对齐；删除先从地图移除节点 + 底部撤销条，5 秒窗口内可撤销，到点才真删
- **节点拖动与布局保存（S27）**：拖节点移动位置（连线跟随——S28 修复：连线端点用显式引用而非从连线 key 反拆，负数 / 含连字符 id 的种子路由同样随动；拖后不选中），Shift + 方向键微调；位置**本机立即生效 + 服务端共用布局持久化**（多用户一份：拖完防抖自动 PATCH 合并、只传被拖动节点，失败留队、服务端恢复后补传；服务端不可用时本机照常可用）；布局是视图状态，**不写进路由 metadata**（不触发网关配置重载），不参与配置指纹 / 事件 / 快照 / 导入导出 / 审计
- **自动排版（S29；取代 S27 的「重置布局」图标钮）**：右下角缩放工具条首位的**带文字钮「自动排版」**（无 `route:edit` 不渲染；没有任何手动位置时置灰、悬浮「当前已是自动排版」、点击不发请求）；点一下**直接执行、不弹确认框**：清除全部手动位置（`DELETE` 服务端布局、对所有用户生效）→ 所有节点回到树布局 → 强制重新「适应」；左下出 **10 秒撤销条**「已自动排版 · Ns · 撤销」（与删除撤销条同列堆叠），撤销 = 完整回到执行前的位置；执行中防连点；执行失败（网络 / 限流 / 5xx）→ toast「自动排版失败，已保留原布局」+ 本机位置逐键写回，不出现无提示的半成品。自动布局规则：**横向不变**（仍按深度分列、列距按标签自适应只加不减）；纵向改**分层树布局**——叶子按子树深度优先序占行带（行带内竖直居中），**父节点中心对准子节点中间**（= 首尾子节点中心的平均，递归），**子树成组**（行带区间互不交错 → 包围盒不相交），**起点居中**（网关，总览为客户端 / 网关 / 插件链，竖直对准根路由组中点）；确定性算法（环 / 重复边等异常输入不死循环）；手动位置覆盖在树布局之后原样生效
- **布局保存状态提示（S27）**：位置修改后防抖自动保存；保存失败 / 服务端不可用时出离线提示、位置留在本机，恢复后自动补传（429 按 `Retry-After` 退避）
- **选中态进地址栏（S27）**：选中 / 清选中实时同步 `?select=`——可分享、刷新与后退不丢；带参进页自动选中对应节点并移入视野，进详情后后退回来选中仍在
- **「＋」创建：菜单 + 页内新建窗体（S27 引入「＋」，S28 起改为弹菜单 + 当前页窗体，不再跳页）**：选中的网关 / 分发节点上显示「＋」（点击或聚焦后 Enter / Space）→ 按钮下方弹两项菜单「新建分发路由 / 新建路由」（Esc / 点外关闭后焦点回「＋」，与右键菜单互斥；后置节点不出「＋」）→ 选中后**当前页弹模态新建窗体**（URL 不变）：新建路由 = 路由名称 / 路径 / 上游地址；新建分发路由 = 路由名称 / 路径 + 首分支（条件类型 / 算子（默认包含）/ 键（PATH 时禁用）/ 值 / 目标路由 = 现有后置路由下拉）；校验口径同向导、错误行内显示、未通过时「创建」禁用；从分发节点进入显示挂载计划（「创建后挂到〈父路由名〉：分发条件 PATH CONTAINS 〈P〉，可在决策树修改」，P = 路径去末尾通配），从网关节点进入 = 根路由不挂载；成功关窗 + 提示 + 拓扑重拉 + 选中新节点并移入视野；创建失败窗体不关；创建成功但挂载失败 = 「已创建未挂载」态（原因 + 重试挂载 + 关闭），绝不重复创建
- **连线标签（S28）**：连线标签画在节点之上的独立顶层（拖动中的节点也压不住）；锚点沿曲线挪位避开节点与已放标签，挪不开时落底板兜底（`data-overlap`）；超 180px 截断加省略号、悬停给全文（`<title>`）；相邻列放不下标签时列距自动加宽（只加不减，固定列不动）
- **工具条（S27；恒单行）**：「谁会接这个 URL」（命中节点高亮并移入视野、结果条 + 去调试台）、新建路由 / 新建分发路由入口（**仍跳页**——S28 只把节点「＋」改成窗体）
- **配置同步状态（S27）**：地图卡卡头右端的同步 chip（发布类操作后重启轮询，延迟可手动重试；三态恒高，不占工具条行）
- **路由生命周期角标（S26）**：草稿 / 离线 / 变更中（草稿与离线降饱和）；已发布不显示；遮蔽预警标记（红 certain / 琥珀 possible）
- 双击 / Enter 进路由详情，空格 = 单击；⌘K 命令面板可搜到本页
- **本页明确不含（用户指令）**：筛选（状态 / 关键词）、批量操作（多选与批量发布 / 下线 / 删除 / 失败明细）、指标健康（流量摘要、近 24h 命中、P95、健康徽标、迷你趋势图、快照回退提示、上游延迟）

#### 4. 数据元素与输入校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 路由生命周期 | 展示标签 | 否 | 由拓扑节点 `route_status` 推导，只读 | - | `status VARCHAR(20)` | `ROUTE_STATUS` |
| 路由匹配路径 | 展示标签 | 否 | 来自路由配置（`GET /v1/routes`），只读，不来自流量 | - | 谓词 `Path=` | - |
| 节点位置（本机 + 服务端共用布局） | 画布坐标（可拖动） | 否 | 本机缓存 + 服务端共用布局（多用户一份）；x/y 有限数字且绝对值 ≤ 1e6；只存位置、不进路由配置 | 服务端不可用时本机照常，恢复后自动补传 | `layout_json JSONB`（`{"v":1,"positions":{<nodeKey>:{x,y}}}`）+ `version`（gw_ui_layout，S27） | - |
| 连线标签 | 展示标签 | 否 | 沿曲线避让节点与已放标签，挪不开落底板（`data-overlap`）；超 180px 截断 + `<title>` 全文；列距按最宽标签自适应（S28） | - | 路由匹配路径 / 网关 → 根路由配置 path，只读 | - |
| 「＋」页内新建窗体 | 表单 | 是 | 校验口径同向导（名称 2–50 位字母数字下划线、路径以 / 开头、上游 http(s) 完整地址、首分支值必填），错误行内显示，未通过「创建」禁用（S28） | 行内错误提示 | `POST /v1/routes`（路由行）；分发节点创建后经 `POST /v1/routes/{id}/conditions` 挂一行 `PATH CONTAINS <前缀>`（priority = 父现有最大 + 1） | - |

#### 5. 边界逻辑

- 拓扑与路由清单两份数据都成功才画图；任一失败只出一条错误条 + 重试，不残留上一次成功时的地图与选中态
- 选中态跟随地图存活：加载失败或选中的路由不在新拓扑里，右栏回占位态；关闭 / Esc 清选中并把焦点送回来源节点
- 布局存储「服务端为主、本机缓存」（S27）：读失败 / 接口不可用 = 离线模式（本机位置照常、零写请求），恢复后自动补传；写布局需要 `route:edit`（共用布局影响所有人；后端只校验登录，权限由前端控制；只读用户不显示「自动排版」钮）；PATCH 是合并写，多用户并发各改各的互不覆盖；拓扑重拉 / 窗口重新可见时刷新布局；布局从服务端落地后补一次「适应」，用户已在地图上操作（拖 / 缩 / 点选）则不抢视图；「自动排版」执行 / 撤销后无视该信号强制补适应
- 「＋」窗体挂载失败不静默（S28）：路由已创建时不重复创建——错误条 + 「重试挂载」（只用创建时冻结的前缀，父路由已有指向新路由的条件即视为已挂、幂等）+「不挂载，直接离开」；读不到父路由现有条件就不挂（后端对缺 priority 的条件按 0 落库，会排到所有已有分支前面抢流量）；嵌套深度后端写路径不校验，父路由已在最大深度时界面出黄色警示（发布预检才拦）
- 页面权限 `route:read`（拓扑与路由清单两个接口后端都只校验登录）——只有路由权限、没有监控权限的角色也能用本页

#### 6. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/monitor/topology | GET | 拓扑结构（节点 / 连线 / 路由段插件） | - |
| 2 | /v1/routes | GET | 路由清单（匹配路径） | - |
| 3 | /v1/routes/{id}/plugins 等路由段插件端点 | - | 右栏「插件」管理路由段插件（同 F-ROUTE-001 #13–17 与 F-PLUGIN-002 口径） | - |
| 4 | /v1/routes/{id} | GET | 右栏「概览」单路由详情（S27） | - |
| 5 | /v1/monitor/route-simulate | POST | 「谁会接这个 URL」（只预测，S27） | method, path |
| 6 | /v1/config/sync-status | GET | 配置同步 chip（S27） | - |
| 7 | /v1/ui/layouts/{key} | GET / PATCH / DELETE | 节点布局服务端存储，多用户共用一份（S27；PATCH 合并写、`version` 随响应返回） | positions, version |
| 8 | /v1/v2/routes/{id}/decision-tree | GET | 「＋」窗体 / 向导挂载前读父路由现有分发条件（取最大 priority、已有指向新路由的条件 = 已挂幂等）（S28） | - |
| 9 | /v1/routes、/v1/routes/{id}/conditions | POST | 「＋」页内窗体创建路由与挂载 `PATH CONTAINS <前缀>` 条件（S28；创建请求字段同向导，含 `parent_route_id`） | route_name, route_type, path, upstream_url, parent_route_id, condition |
| - | 单条操作（发布 / 下线 / 复制 / 删除） | - | 同 F-ROUTE-001 口径（S27 抽 `useRouteActions` 逐项对齐） | - |

契约维护：`docs/reference/api-contract.md`

---

### F-PLUGIN-001 - 插件管理

#### 1. 入口与路由

- 菜单路径：插件管理
- 前端路由：/v2/plugins（编辑器 /v2/plugins/editor/:id?）
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md` 与应用内联插件引导抽屉）。

#### 3. 交互要素

- **页面加载逻辑**：进入时加载插件列表（API: GET /v1/plugins），按类型分组展示
- **加载状态**：Skeleton 屏显占位
- **组件化建议**：
  - 插件卡片 → PluginCard.vue
  - 插件配置弹窗 → PluginConfigDialog.vue
  - JAR 上传弹窗 → JarUploadDialog.vue
  - Groovy 编辑器 → GroovyEditor.vue

#### 4. 数据元素与输入校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 插件名称 | Input | 是 | 2-50 位，字母数字下划线 | "插件名称需 2-50 位字母数字下划线" | `plugin_name VARCHAR(50)` | - |
| 插件类型 | Select | 是 | 必选 | "请选择插件类型" | `plugin_type VARCHAR(20)` | `PLUGIN_TYPE` |
| 插件阶段 | 展示标签 | 否 | 由插件目录（`stages`）给出，不可编辑 | 仅作描述展示（前置 / 后置 / 前后），不参与排序 | - | `PLUGIN_STAGE` |
| 位置摘要 | 展示标签 | 否 | 只读 | "共享段 / N 条路由 / 未放置"（**S24 起**：定义行无排序值，位置与顺序在链路页与路由绑定处管理） | `in_shared_chain` / `route_count`（派生） | - |
| 插件状态 | Tag | 否 | 显示当前状态 | - | `status VARCHAR(20)` | `PLUGIN_STATUS` |
| JAR 文件 | Upload | 条件必填（JAR 插件时） | .jar，≤ 50MB | "仅支持 .jar 文件，≤ 50MB" | `jar_path VARCHAR(500)` | - |
| Groovy 脚本 | Code Editor | 条件必填（Groovy 插件时） | 合法 Groovy 语法 | "脚本语法错误" | `script_content TEXT` | - |
| 配置参数 | JSON Editor | 否 | 合法 JSON | "配置参数格式错误" | `config TEXT`（定义配置） | - |
| 描述 | Textarea | 否 | ≤ 200 字 | "描述不超过 200 字" | `remark VARCHAR(200)` | - |

#### 5. 边界逻辑

- **防重提交**：插件保存按钮点击后置灰（Loading），前端自动携带 Idempotency-Key Header；后端幂等校验当前未接线、待启用
- **插件状态机**：

```mermaid
stateDiagram-v2
    [*] --> 已禁用: 创建
    已禁用 --> 已启用: 启用
    已启用 --> 已禁用: 禁用
    已启用 --> 已卸载: 卸载
    已禁用 --> 已卸载: 卸载
    已卸载 --> [*]
```

- **JAR 插件安装**：上传后后端校验 JAR 是否实现 SDK 接口，校验失败返回具体原因
- **Groovy 脚本校验**：保存前前端调用后端编译校验接口，语法错误高亮行号
- **分组插件**：选择多个已有插件组合，分组内成员按各自定义行的组内 `sort_order` 执行
- **热加载**：插件启用/禁用后实时生效，无需重启网关

#### 6. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/plugins | GET | 插件列表 | plugin_type, placement（SHARED/ROUTE/NONE，S24）, status |
| 2 | /v1/plugins | POST | 创建插件 | plugin_name, plugin_type, config（`plugin_phase` / `scope` / `sort_order` 可缺省，给了也忽略） |
| 3 | /v1/plugins/{id} | PATCH | 修改插件 | plugin_name, config, remark |
| 4 | /v1/plugins/{id} | DELETE | 删除插件（已禁用/已卸载） | - |
| 5 | /v1/plugins/{id}/enable | POST | 启用插件 | - |
| 6 | /v1/plugins/{id}/disable | POST | 禁用插件 | - |
| 7 | /v1/plugins/upload-jar | POST | 上传 JAR 插件 | file (multipart) |
| 8 | /v1/plugins/validate-groovy | POST | 校验 Groovy 脚本 | script_content |

契约维护：`docs/reference/api-contract.md`

---

### F-PLUGIN-002 - 共享段插件链（原「全局过滤器插件」，S24 位置模型）

#### 1. 入口与路由

- 菜单路径：路由拓扑 → 选中网关节点「插件链（共享段）」面板（原独立链路页 /v2/plugins/chain 已于 2026-12 下线）
- 前端路由：/v2/routes/topology（网关节点面板）；路由段位置亦可在插件管理页（/v2/plugins）与路由节点侧栏管理
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md`）。

#### 3. 交互要素

- **一句话模型（S24，ADR-023）**：插件行 = 定义（类型与默认配置），位置 = 放进链里的一次放置——共享段位置对所有路由生效，路由段位置只对所在路由生效；一条链里路由段覆盖同名定义的共享段位置
- 展示共享段单链列表（一条链、从外到内），支持 ↑↓ 排序调整执行顺序（按**位置**排序，`binding_ids` 全量提交）
- 共享段位置卡片：定义总开关（启用/禁用）、**位置配置**弹窗（覆盖配置 JSON 编辑 + 生效配置只读回显）、移出共享段（只删位置、定义保留）
- 路由视图下共享段泳道锁定只读，被本路由覆盖的卡片带「被覆盖」标记
- 添加到共享段：选择器对已在共享段的定义显示「绑定即覆盖」提示态（去路由段放置即覆盖共享段）
- **拓扑入口（S25/S26-F4）**：拓扑页单击路由节点，右列侧栏原地管理该路由的路由段插件（共享段只读并标出被本路由覆盖的位置）；单击网关节点出「插件链（共享段）」面板做共享段写操作；改完地图上的插件行即时刷新
- 拓扑地图本体已抽成共用组件（S26）：新页「路由拓扑」（/v2/routes/topology）基于它实现，只含结构数据（不含指标与健康数据）

#### 4. 数据元素与输入校验表

同 F-PLUGIN-001，额外字段：

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 位置覆盖配置 | JSON Editor | 否 | 合法 JSON 对象（`{}` = 全用定义配置） | "必须是 JSON 对象" | `binding_config JSONB`（gw_route_plugin_binding，S24 起真正生效） | - |
| 段内顺序 | 拖拽 | 否 | 全量提交升序 | - | `sort_order INT`（位置 sort_order） | - |
| 阶段 | 展示标签 | 否 | 由插件目录（`stages`）给出，不可编辑 | 仅作描述展示（前置 / 后置 / 前后），不参与排序 | - | `PLUGIN_STAGE` |

> 作用范围（`scope`，`PLUGIN_SCOPE` 字典）自 S24 起删除——「全局 / 路由级」由放置的段表达，不再是行的属性。

#### 5. 边界逻辑

- **防重提交**：排序保存按钮点击后置灰，前端自动携带 Idempotency-Key Header；后端幂等校验当前未接线、待启用
- 共享段每个定义至多一个位置（重复放置 → `10402`）；移出共享段不动定义，定义未放置时不进任何链
- 单链洋葱：排在前面的插件先处理请求、后处理响应（前置段正序、后置段倒序）
- 位置增删改 / 排序后实时推送至网关实例（global-plugin 事件 → 全量重载）
- **覆盖**：路由段有同名定义的位置时，共享段位置对该路由不生效（链视图 `overridden` 列出）

#### 6. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/plugins/global-chain | GET | 共享段列表（含 DISABLED 定义） | - |
| 2 | /v1/plugins/global-chain | POST | 放置到共享段 | plugin_id（定义行主键）, binding_config |
| 3 | /v1/plugins/global-chain/{bindingId} | PUT | 更新位置（覆盖配置 / 顺序） | binding_config, sort_order |
| 4 | /v1/plugins/global-chain/{bindingId} | DELETE | 移出共享段（不动定义） | - |
| 5 | /v1/plugins/global-chain/sort | PUT | 共享段排序 | binding_ids (有序) |
| 6 | /v1/plugins/global | GET | **Deprecated 别名** = 端点 1 的 chain | - |
| 7 | /v1/plugins/global/sort | PUT | **Deprecated 别名** = 按共享段位置重排 | plugin_ids (有序) |

契约维护：`docs/reference/api-contract.md`

---

### F-PLUGIN-003 - 内置插件

内置插件随系统预装，不可卸载，可配置参数和启用/禁用。V1.2.0 扩展至 30 种内置插件。

#### 内置插件清单

| 分类 | 插件 | plugin_id | 阶段 | 说明 |
|---|---|---|---|---|
| **安全认证(6)** | 安全插件 | security | PRE | IP 黑白名单 + Header 验证 |
| | Basic Auth | basic-auth | PRE | HTTP Basic 认证 |
| | Key Auth | key-auth | PRE | API Key 认证 |
| | JWT | jwt | PRE | JWT Token 验证（HS/RS/ES 系列） |
| | OAuth2 | oauth2 | PRE | OAuth2 令牌校验 + 用户信息注入 |
| | 签名验证 | sign | PRE | HMAC 请求签名校验 |
| **限流熔断(3)** | 限流插件 | rate-limiter | PRE | 令牌桶限流（本地/Redis 分布式） |
| | 熔断插件 | circuit-breaker | PRE | Resilience4j 熔断 + 限流 + 降级 |
| | Sentinel | sentinel | PRE | Alibaba Sentinel 流控 + 熔断 |
| **流量改写(5)** | 重写插件 | rewrite | PRE | 正则路径重写 + 灰度百分比 |
| | 重定向 | redirect | PRE | 内部转发 / 外部重定向 |
| | 参数映射 | param-mapping | PRE | 请求参数增删改（JSON Path / Form） |
| | 上下文路径 | context-path | PRE | 路径前缀剥离/添加/改写 |
| | 请求改写 | request | PRE | Header/Query/Cookie 增删改 |
| **可观测(5)** | 日志插件 | logging | PRE+POST | 结构化请求/响应日志 + 脱敏 |
| | 日志-Kafka | logging-kafka | POST | 访问日志推送到 Kafka |
| | 日志-ES | logging-es | POST | 访问日志批量写入 Elasticsearch |
| | 链路追踪 | tracing | PRE | W3C Trace Context trace-id 注入 |
| | 指标采集 | metrics | PRE | Micrometer 请求计数/延迟/错误指标 |
| **流量控制(4)** | 缓存插件 | cache | PRE+POST | 响应缓存（本地/Redis 分布式） |
| | 重试插件 | retry | PRE | 固定/退避/故障转移重试 |
| | WebSocket | websocket | PRE | WebSocket 代理 |
| | WAF | waf | PRE | Web 应用防火墙（黑名单/混合模式） |
| **响应处理(3)** | 响应改写 | modify-response | POST | 响应 Header/状态码/Body 修改 |
| | 请求加密 | cryptor-request | PRE | 请求体 JSON 字段 AES 解密 |
| | 响应加密 | cryptor-response | POST | 响应体 JSON 字段 AES 加密 |
| **其他(4)** | 共享插件 | sharing | PRE+POST | 跨插件数据共享 |
| | Mock | mock | PRE | 模拟响应（短路返回） |
| | 钉钉认证 | dingtalk | PRE | 钉钉 SSO OAuth2 登录，用户信息注入 X-User 头 |
| | 安全水印 | watermark | PRE | HTML 响应注入水印 JS（防截屏泄密），移除 CSP 头 |

> **单链口径（S23 起，见 ADR-022）+ 位置口径（S24 起，见 ADR-023）**：上表「阶段」列是描述性元数据（目录展示与统计标签），不参与执行排序——插件链只有一条，排在前面的插件先处理请求、后处理响应；执行序只由**位置**的 `sort_order` 决定（共享段位置 → 路由段位置，各段升序；本路由路由段有某定义的位置时，共享段的同名位置被覆盖不进链）。成对插件（`cache`+`cache-post` 等七类）已合并为单行，`-post` 不再是合法 plugin_id。**缓存插件须排在鉴权之后**（默认只缓存 GET / 200，缓存 key 默认带凭据 `Authorization` / `Cookie`，响应带 `Set-Cookie` 或 `Cache-Control: no-store|no-cache|private` 不缓存）；**重试插件只对无体请求生效**（带 POST/PUT 等请求体的请求不重试，对齐 SCG 官方 Retry 默认）。**同一插件可以给不同路由不同配置**：定义配置是默认值，路由段 / 共享段位置的覆盖配置同名键覆盖（`binding_config` S24 起真正生效）。

#### 1. 入口与路由

- 菜单路径：插件管理（内置插件类型区）
- 前端路由：/v2/plugins
- 路由名：BuiltinPlugins
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 交互要素

- 展示 30 类内置插件类型卡片（`BuiltinPluginTypeRegistry`），每个卡片显示：名称、阶段标签（描述性，不参与排序）、状态开关、配置按钮、内联配置指南（应用内抽屉）
- 点击配置按钮弹出表单 / JSON 双模式编辑插件参数

#### 3. 字段校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 插件配置 | Dynamic Form | 否 | 由 config_schema 驱动校验 | "配置参数格式错误" | `config JSONB` | - |
| 启用状态 | Switch | 是 | - | - | `status VARCHAR(20)` | `PLUGIN_STATUS` |

> 各插件的配置表单由 `GET /v1/plugins/builtin-types/{pluginId}/schema` 返回的 JSON Schema 动态生成，前端无需硬编码每个插件的表单字段。校验规则由 Schema 的 required/type/minimum/maximum/enum 等约束自动生成。保存前可调用 `POST /v1/plugins/validate-config` 进行后端校验。

#### 4. 边界逻辑

- **防重提交**：配置保存按钮点击后置灰（Loading），前端自动携带 Idempotency-Key Header；后端幂等校验当前未接线、待启用
- 内置插件不可删除、不可卸载，仅可启用/禁用
- 配置变更后实时推送至网关实例
- 配置校验：安全插件的密钥字段不可为空，限流插件的 limit 值必须 > 0

#### 5. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/plugins/builtins | GET | 内置插件列表 | - |
| 2 | /v1/plugins/{id}/config | PATCH | 更新内置插件配置 | config |
| 3 | /v1/plugins/{id}/enable | POST | 启用内置插件 | - |
| 4 | /v1/plugins/{id}/disable | POST | 禁用内置插件 | - |
| 5 | /v1/plugins/builtin-types | GET | 内置插件类型列表（含 config_schema） | - |
| 6 | /v1/plugins/builtin-types/{pluginId}/schema | GET | 单个插件类型配置 Schema | - |
| 7 | /v1/plugins/validate-config | POST | 校验插件配置 JSON | plugin_id, config |

注：GET /v1/plugins/builtins 可通过 GET /v1/plugins?plugin_type=BUILTIN 等效实现；PATCH /v1/plugins/{id}/config 可通过 PATCH /v1/plugins/{id} 的 config 字段等效实现。

契约维护：`docs/reference/api-contract.md`

---

### F-MONITOR-001 - 路由状态大盘

#### 1. 入口与路由

- 菜单路径：监控大盘
- 前端路由：/v2/monitor
- 是否需登录：是
- 访问控制：后端仅校验登录态（单管理员模型，见 §2.2）

#### 2. 原型参考

无独立原型稿；交互与信息架构以当前 v2 界面为准（见 `docs/ui/README.md`）。

#### 3. 交互要素

- **图形化展示**：路由流量与状态视图，异常路由高亮（含聚合归因：分发路由 hits = 子路由之和）
- **指标面板**：QPS、请求量趋势、P95/P99 延迟、错误率、in-flight 积压、配置同步水位
- **实时刷新**：SSE 推送 + 轮询兜底（degraded 显式标注），支持手动暂停
- **排障**：错误日志列表（level/app/keyword/limit 过滤）与按 trace_id 的链路日志下钻

#### 4. 数据元素与输入校验表

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| 时间范围 | Select | 否 | 默认最近 1 小时 | - | 请求参数 `time_range` | `1h` / `6h` / `24h` / `7d` |
| 粒度 | Select | 否 | 默认 1m | - | 请求参数 `granularity` | `1m` / `5m` / `1h` |
| 路由筛选 | Input | 否 | 模糊搜索路由名称 | - | 请求参数 `keyword` | - |
| 自动刷新 | Switch | 否 | 默认开启，5s 间隔 | - | 前端状态 | - |

#### 5. 边界逻辑

- 大盘数据延迟 ≤ 5s
- 路由节点异常时自动标红并触发告警
- 支持按路由名称筛选

#### 6. 接口需求

| # | URL | Method | 用途 | 关键字段 |
|---|---|---|---|---|
| 1 | /v1/monitor/routes/status | GET | 路由状态列表 | route_id |
| 2 | /v1/monitor/routes/{id}/metrics | GET | 路由指标 | time_range, granularity |
| 3 | /v1/monitor/topology | GET | 路由拓扑数据 | - |

契约维护：`docs/reference/api-contract.md`

---

### F-CONFIG-001 - 动态配置推送

#### 1. 入口与路由

- 系统内部功能，无独立页面入口
- 配置变更后自动触发推送

#### 2. 数据元素

| 字段名称 | 元素类型 | 必填 | 前端校验规则 | 异常提示文字 | 后端字段映射 | 字典 Code |
|---|---|---|---|---|---|---|
| config_type | System | 是 | N/A | - | `config_type VARCHAR(20)` | `CONFIG_TYPE` |
| config_id | System | 是 | N/A | - | `config_id BIGINT` | - |
| config_version | System | 是 | N/A | - | `config_version BIGINT` | - |
| change_type | System | 是 | N/A | - | `change_type VARCHAR(20)` | `CHANGE_TYPE` |
| instance_id | System | 是 | N/A | - | `instance_id VARCHAR(50)` | - |

#### 3. 边界逻辑

- 路由/条件/插件/绑定（含共享段位置）等六类配置写操作在事务提交后发布 `gateway4j:config:changed`（Redis pub/sub），网关实例收到即全量重载配置、重建路由树与插件链
- **配置指纹**：网关按装载的六类配置表逐行计算指纹，绑定变更即时推送即生效；指纹不变不重载
- **兜底轮询**：网关实例每 60s 比对配置指纹（推送丢失时兜底，ADR-004）
- **一致性巡检自愈**：管理端每 5min 比对引擎缓存与来源计数，漂移告警并全量重载自愈（ADR-021）
- 配置缓存为引擎自研 Caffeine 快照，**无 TTL**，仅装载显式刷新（ADR-021）
- **多实例水位**：每实例心跳写 Redis（HASH per-instance field），`GET /v1/config/sync-status` 汇总 `in_sync` / `degraded` / `instances_out_of_sync`，大盘同步 chip 与告警（`gateway4j_config_sync_watermark_seconds`）以此为口径（ADR-020）

#### 4. 异常处理

- 推送通道不可用（Redis 故障）：最长约 60s 由指纹轮询兜底同步；网关不可用期间按内存里最后一份配置继续转发
- 网关实例离线：重新上线后经轮询/巡检自动追平
- 配置并发变更：按事件顺序全量重载，最终一致

契约维护：`docs/reference/api-contract.md`

---

## 4. 非功能性需求（NFR）

### 4.1 安全需求

| 项 | 规范 |
|---|---|
| 管理后台认证 | JWT Token（framework4j-accesstoken），access_token ≤ 2h，refresh_token ≤ 30d |
| 网关请求认证 | 由安全插件处理，网关引擎不内置认证逻辑 |
| 插件隔离 | JAR 插件使用独立 ClassLoader，防止依赖冲突和恶意代码影响引擎 |
| Groovy 沙箱 | Groovy 脚本运行于沙箱环境，限制文件/网络/反射访问 |
| API 签名 | 开放 API 用 framework4j-signature HMAC-SHA256 + nonce |
| 防 SQL 注入 | MyBatis `#{}` 参数化，禁 `${}` |
| 敏感配置加密 | 由 framework4j-sensitive 提供 AES-256-GCM 字段级加密能力（预留，当前未接线——插件配置以 JSONB 明文存储，接入待立项） |

### 4.2 全局异常处理

| 异常类型 | HTTP | code | 前端处理 |
|---|---|---|---|
| 参数校验失败 | 200 | 10100 | 渲染 error[] 到表单 |
| 未登录 / Token 失效 | 200 | 10200/10201 | 跳登录页 |
| 权限不足 | 200 | 10300 | 跳 forbidden 页 |
| 限流 | 200 | 10500 | 读 Retry-After Header |
| 重复提交 | 200 | 10501 | 提示"请勿重复操作" |
| 网关转发异常（5xx/超时） | 200 | 10699 | "服务异常，请稍后重试" + 上报 Sentry |
| 插件执行异常 | 200 | 10699 | 记录插件错误日志，返回兜底响应 |
| 基础设施异常（HTTP 404/405/502/503/504） | 原始 HTTP | - | 友好错误页（无信封） |

### 4.2 性能需求

| 指标 | 目标 | 备注 |
|---|---|---|
| 网关转发延迟（无插件） | ≤ 1ms P99 | Spring Cloud Gateway Netty 基线 |
| 网关转发延迟（含 3 插件） | ≤ 5ms P99 | - |
| 管理后台首屏（FCP） | ≤ 1.5s | 路由懒加载 + Gzip |
| 配置推送生效时间 | 通常秒级（Redis 推送）；推送不可用时最长 ≤ 60s 轮询兜底 | 从变更到网关实例生效（ADR-004） |
| 单实例 QPS | ≥ 10000 | 简单路由转发场景 |
| 画布渲染 | ≤ 500ms | 100 节点以内 |

### 4.3 兼容性需求

| 维度 | 规范 |
|---|---|
| 浏览器 | Chrome 100+ / Firefox 100+ / Safari 15+ / Edge 100+ |
| 分辨率 | 1280×720 起步，推荐 1920×1080 |
| 协议 | HTTP/1.1、HTTP/2.0、WebSocket、SSE/流式输出 |
| 后端服务发现 | 静态地址（Nacos / Consul 未支持） |
| Java 版本 | 17+ |
| Spring Boot 版本 | 3.5.16 |
| 数据库 | PostgreSQL 16+ |
| 国际化 | 中英双语（zh-CN / en-US locale 包，界面与主题文案跟随切换） |
| 无障碍 | 非画布页面目标 WCAG 2.1 AA（主题对比度契约钉 + axe 巡检），画布组件有已知 a11y 限制 |
| SEO | 不适用（管理后台为认证内网系统）|

### 4.4 数据迁移

- 数据库 Schema 版本管理使用 Flyway，命名 `V{version}__{description}.sql`
- V1.0 无存量数据迁移需求（全新部署）
- 后续版本升级通过 Flyway 迁移脚本自动执行，禁止修改已发布脚本

### 4.5 数据埋点

**北极星指标**：网关请求成功率

**二级指标**：

| 指标 | 目标值 |
|---|---|
| 网关请求成功率 | ≥ 99.9% |
| 路由配置变更频率 | 周均 ≤ 20 次 |
| 插件执行异常率 | ≤ 0.01% |
| 配置推送成功率 | ≥ 99.5% |

**埋点表**（指标名以 Micrometer 实际导出为准，前缀默认 `gateway4j`）：

| 指标名 | 类型 | 触发时机 | 关键属性 | 上报方式 | 目标值 |
|---|---|---|---|---|---|
| `gateway4j_requests_total` | Counter | 每次请求经过网关 | method / path / status | Micrometer + Prometheus | - |
| `gateway4j_requests_errors_total` | Counter | 请求异常（5xx/超时/插件异常） | 同上 | 同上 | < 0.1% |
| `gateway4j_request_latency_seconds` | Distribution Summary（分位 gauge，无 histogram bucket） | 请求完成 | method / path / quantile | 同上 | P99 见 NFR |
| `gateway4j_plugin_execution` | Timer | 插件执行完成 | plugin_id / success | 同上 | P99 ≤ 2ms |
| `gateway4j_in_flight` | Gauge | 进行中请求数 | - | 同上 | 积压告警 |
| `gateway4j_config_sync_watermark_seconds` | Gauge | 配置同步水位（锚「最近一次成功同步检查」，ADR-020） | instance | 同上 | 告警见下 |
| `gateway4j_config_push_failures_total` | Counter（未导出，TODO） | 配置推送失败 | - | - | 成功率 ≥ 99.5% |

**告警规则**（事实源与逐条解释见 `docs/operations/alerts/`）：

| 规则 | 口径 | 级别 | 通知方式 |
|---|---|---|---|
| GatewayRouteErrorRateHigh / GatewayErrorBurst | 错误率/错误突增（`gateway4j_requests_errors_total`） | P1 | 大盘标红 + 钉钉通知 |
| GatewayRouteLatencyP99High | P99 延迟超阈值（`gateway4j_request_latency_seconds`） | P1 | 同上 |
| GatewayConfigWatermarkStale | 配置同步水位超时（`gateway4j_config_sync_watermark_seconds`） | P2 | 大盘标红 |
| GatewayInFlightBacklog | in-flight 积压（`gateway4j_in_flight`） | P2 | 同上 |
| GatewayInstanceDown / AdminInstanceDown | 实例下线 | P1 | 同上 |

**数据保留策略**：

| 数据类型 | 保留周期 | 聚合策略 |
|---|---|---|
| 原始请求日志 | 7 天 | - |
| 分钟级指标 | 30 天 | - |
| 小时级指标 | 90 天 | 分钟级聚合 |
| 天级指标 | 365 天 | 小时级聚合 |

### 4.6 灰度发布与回滚

#### 灰度发布

- **路由配置灰度**：V1.0 不支持按实例比例灰度发布路由配置；路由发布后全量生效
- **插件灰度**：新插件先在单实例手动启用验证，确认无误后再全量启用
- **应用灰度**：gateway4j 应用升级采用滚动部署，先升级 1 个实例观察 5 分钟，无异常后逐步扩量

#### 回滚方案

| 场景 | 回滚方式 | 预计恢复时间 |
|---|---|---|
| 路由配置变更导致异常 | 下线路由（OFFLINE），恢复前一版本配置 | ≤ 30s |
| 插件启用导致异常 | 禁用插件（DISABLE），插件链实时重建 | ≤ 3s |
| 插件配置变更导致异常 | 恢复旧配置并推送，通过 config_version 回退 | ≤ 5s |
| 应用升级失败 | 回滚至上一 JAR 版本，重启实例 | ≤ 2min |
| 数据库迁移失败 | Flyway 修复脚本 + 手动回退 | ≤ 15min |

### 4.7 异常路径与边界条件

#### 异常路径

| 场景 | 处理方式 | 前端提示 |
|---|---|---|
| 后端服务不可达（5xx/超时） | 返回兜底响应，记录错误日志 | "服务异常，请稍后重试" |
| JAR 插件抛出未捕获异常 | 捕获异常，跳过当前插件，继续链执行 | 无感知（日志记录） |
| Groovy 脚本执行超时 | 超时 5s 后中断，返回兜底响应 | "服务异常，请稍后重试" |
| 并发编辑同一路由 | 后提交者收到版本冲突提示，需刷新后重试 | "配置已被他人修改，请刷新后重试" |
| 数据库连接失败（配置推送时） | 本实例使用缓存配置继续服务，阻塞管理后台写入 | "系统繁忙，请稍后重试" |
| Redis 推送通道不可用 | 60s 指纹轮询兜底 + 5min 巡检自愈 | 无感知（同步延迟放大至 ≤ 60s） |
| 布局服务端不可用 | 拓扑布局进入离线模式（本机位置照常），恢复后自动补传 | 离线提示条 |

#### 边界条件

| 资源 | 限制 | 超限处理 |
|---|---|---|
| 路由总数 | ≤ 1000 条 | 提示"路由数量已达上限" |
| 每条路由绑定插件数 | ≤ 20 个 | 提示"单路由插件不可超过 20" |
| 每条分发路由条件数 | ≤ 50 条 | 提示"分发条件不可超过 50" |
| 分发路由嵌套深度 | ≤ 5 层 | 前端提示"嵌套不可超过 5 层" |
| Groovy 脚本大小 | ≤ 64KB | 上传时前端校验 |
| Groovy 脚本执行超时 | 5s | 超时中断，返回兜底响应 |
| JAR 插件文件大小 | ≤ 50MB | 上传时前端校验 |
| 同一路径多路由匹配 | 精确匹配优先，其次按 sort_order | - |

---

## 5. 简化与敏捷

### 5.1 原型替代文字

路由拓扑、插件配置弹窗等交互复杂页面，详细交互以当前 v2 界面与应用内联引导为准，PRD 不重复描述（页面事实源见 `docs/ui/README.md`）。

### 5.2 接口契约不在 Word

接口契约维护在仓库内 `docs/reference/api-contract.md`（并经 OpenAPI `GET /v1/api-docs` 机器可读），PRD 仅列出接口需求 + 关键字段。

---

## 6. 变更与验收

### 6.1 变更管理

**流程**：提出变更 → 评估影响 → 判定优先级 → 填修订历史（§1.2）→ 提交 PR 评审；重大架构/模型决策另立 ADR（`docs/adr/README.md`），对外可见行为变更记入 `CHANGELOG.md`。

**严禁**：口头变更 / 跳过评审 / 删除修订历史

### 6.2 验收标准（DoD）

| 角色 | DoD 标准 |
|---|---|
| **前端（Vue）** | `npm run build`（vue-tsc + vite）零报错 / `npm run lint`、`npm run type-check` 通过 / 无 console.log |
| **后端（Spring Boot）** | `mvn -Pquality` 门禁通过——JaCoCo 行覆盖 engine ≥ 90%、其余模块 ≥ 80% / SpotBugs、PMD、CPD 零违规 / API 契约（`docs/reference/api-contract.md`）同步 / 无 P0 Bug |
| **QA** | E2E 双套件（数据面 + 全量回归）通过 / 视觉基线零意外重生成 / 无 P0/P1 Bug |
| **维护者** | PRD 修订历史更新 / 监控指标与告警口径与 `docs/operations/alerts/` 一致 / 字典码表与实现一致 |

### 6.3 评审流程

轻量评审：PR 自检（见 `.github/PULL_REQUEST_TEMPLATE.md`）+ 维护者评审；架构级变更先过 ADR。

---

## 7. 附录

### 7.1 竞品分析与技术选型

#### 同类产品对比

| 产品 | 技术栈 | 可视化 | 插件化 | 动态路由 | 多层分发 | 开源 |
|---|---|---|---|---|---|---|
| Apache ShenYu | Java | 表单配置 | 有（Java SPI，40+ 内置插件） | 有 | 无 | 是 |
| Apache APISIX | Lua/Nginx | 有（Dashboard） | 有（Lua） | 有 | 无 | 是 |
| Kong | Lua/Nginx | 企业版 | 有（Lua/Go） | 有 | 无 | 部分 |
| Spring Cloud Gateway | Java | 无 | 无（代码级） | 有限（配置级） | 无 | 是 |
| Nginx | C | 无 | 有限（C 模块） | 有限 | 无 | 是 |

#### 核心差异化

1. **Java 生态可视化网关** — 主流 Java 网关要么无可视化，要么仅表单配置。本产品以流程图方式配置路由，拖拽即用
2. **插件化而非代码化** — 过滤器抽象为插件（JAR + Groovy），支持热插拔，业务逻辑与网关引擎解耦
3. **多层分发路由** — 分发路由支持嵌套，请求可经多层条件决策到达后端，适合多租户、多渠道场景

#### 与 Apache ShenYu 的关系

**为什么不直接使用 ShenYu**

| ShenYu 短板 | 本产品方案 |
|---|---|
| 路由配置是表单，无流程图 | 流程图拖拽，连线即路由决策 |
| 单层条件匹配，无多层分发 | 分发路由可嵌套，多层决策链 |
| 无 Groovy 脚本插件，自定义必须写 Java 打包 | 支持 Groovy 脚本，轻量逻辑无需部署 |
| 无分组插件，多插件只能逐个挂载 | 分组插件，一键挂载复用 |
| 可视化弱，Admin 是管理后台不是编排工具 | 图形化线路状态大盘 |

**为什么不复用 ShenYu 插件代码**

ShenYu 插件与框架深度耦合，无法直接复用：

| 耦合点 | 说明 |
|---|---|
| `BaseDataCache` 单例 | 插件从全局缓存读 selector/rule 配置，硬编码依赖 |
| `ShenyuPluginChain` | 自定义链接口，非标准 WebFilter |
| `ShenyuContext` + exchange attributes | 插件间通过共享常量 key 隐式传数据 |
| `PluginData`/`SelectorData`/`RuleData` | 配置 DTO 来自 `shenyu-common` 模块 |
| `AbstractShenyuPlugin` | 模板方法硬编码 selector/rule 匹配算法 |

**借鉴 ShenYu 的架构模式**

不复用代码，但复用设计模式：

| ShenYu 模式 | 本产品借鉴 |
|---|---|
| `ShenyuPlugin` + `ShenyuPluginChain` | 自定义 `GatewayPlugin` + `PluginChain`，适配多层分发路由 |
| `PluginDataHandler` 配置回调 | 自定义 `PluginConfigHandler`，对接数据库配置 |
| `AbstractShenyuPlugin` 模板方法 | 自定义 `AbstractDispatchPlugin`（分发路由条件匹配） |
| `ShenyuLoaderService` JAR 动态加载 | 自定义 JAR 插件加载器 |
| `PluginEnum` 排序常量 | 自定义排序——单链按 `sort_order`，前置段正序、后置段倒序 |
| 内置插件业务逻辑（限流算法、签名校验、JWT 解析等） | 参考实现，用本产品插件接口重新封装 |

### 7.2 术语表

| 术语 | 含义 |
|---|---|
| 分发路由 | 不指向后端服务的路由，根据条件将请求分发到不同后置路由，支持嵌套 |
| 后置路由 | 指向实际后端服务的路由，必须跟在分发路由后面 |
| 插件 | 过滤器的插件化封装，支持热插拔 |
| JAR 插件 | 基于 SDK 开发的 Java 插件，打包为 JAR 安装 |
| Groovy 插件 | 通过配置界面编写的 Groovy 脚本插件，热加载执行 |
| 分组插件 | 虚拟插件，组合多个插件为一个整体 |
| 插件定义 | 插件行（gw_plugin）提供的类型与默认配置（S24 位置模型：行 = 定义，本身不进链） |
| 共享段位置 | 放进共享段的插件位置（gw_route_plugin_binding 行、route_id 为空），对所有路由生效，占单链最外段 |
| 路由段位置 | 某路由的插件位置（route_id 指向该路由），只对该路由生效 |
| 覆盖 | 本路由路由段有某定义的位置时，该定义的共享段位置对本路由不生效（配置与位置都以路由段为准） |
| 生效配置 | 定义配置 ‖ 位置覆盖配置浅合并（同名键位置覆盖）后的实际执行配置 |
| 插件链 | 请求经过的插件有序执行序列（单链洋葱：排在前面的先处理请求、后处理响应） |
| 配置推送 | 配置变更后实时下发到网关实例的机制 |

### 7.3 字典码表

| 字典 Code | 枚举值 | 含义 |
|---|---|---|
| `ROUTE_TYPE` | `DISPATCH` | 分发路由 |
| `ROUTE_TYPE` | `BACKEND` | 后置路由 |
| `PLUGIN_TYPE` | `BUILTIN` | 内置插件 |
| `PLUGIN_TYPE` | `JAR` | JAR 插件 |
| `PLUGIN_TYPE` | `GROOVY` | Groovy 脚本插件 |
| `PLUGIN_TYPE` | `GROUP` | 分组插件 |
| `PLUGIN_STAGE` | `PRE` | 前置（描述性阶段元数据，不参与排序） |
| `PLUGIN_STAGE` | `POST` | 后置（描述性阶段元数据，不参与排序） |
| `PLUGIN_STAGE` | `AROUND` | 前后置（描述性阶段元数据，不参与排序） |
| `COND_TYPE` | `HEADER` | 请求头条件 |
| `COND_TYPE` | `PATH` | 路径条件 |
| `COND_TYPE` | `QUERY` | 查询参数条件 |
| `COND_TYPE` | `BODY` | 请求体条件 |
| `COND_TYPE` | `GROOVY` | Groovy 脚本条件 |
| `ROUTE_STATUS` | `DRAFT` | 草稿 |
| `ROUTE_STATUS` | `PUBLISHED` | 已发布 |
| `ROUTE_STATUS` | `OFFLINE` | 已下线 |
| `ROUTE_STATUS` | `CHANGING` | 变更中 |
| `PLUGIN_STATUS` | `ENABLED` | 已启用 |
| `PLUGIN_STATUS` | `DISABLED` | 已禁用 |
| `PLUGIN_STATUS` | `UNINSTALLED` | 已卸载 |
| `COND_OPERATOR` | `EQ` | 等于 |
| `COND_OPERATOR` | `NE` | 不等于 |
| `COND_OPERATOR` | `CONTAINS` | 包含 |
| `COND_OPERATOR` | `REGEX` | 正则匹配 |
| `COND_OPERATOR` | `EXISTS` | 存在 |
| `COND_OPERATOR` | `GT` | 大于 |
| `COND_OPERATOR` | `LT` | 小于 |
| `CONFIG_TYPE` | `ROUTE` | 路由配置 |
| `CONFIG_TYPE` | `PLUGIN` | 插件配置 |
| `CONFIG_TYPE` | `GLOBAL_PLUGIN` | 全局插件配置 |
| `CHANGE_TYPE` | `CREATE` | 创建 |
| `CHANGE_TYPE` | `UPDATE` | 更新 |
| `CHANGE_TYPE` | `DELETE` | 删除 |
| `CHANGE_TYPE` | `PUBLISH` | 发布 |
| `CHANGE_TYPE` | `OFFLINE` | 下线 |
| `PUSH_STATUS` | `PENDING` | 推送中 |
| `PUSH_STATUS` | `SUCCESS` | 推送成功 |
| `PUSH_STATUS` | `FAILED` | 推送失败 |
| `RESOURCE_TYPE` | `MENU` | 菜单 |
| `RESOURCE_TYPE` | `BUTTON` | 按钮 |
| `RESOURCE_TYPE` | `API` | 接口 |
| `BUILTIN_PLUGIN` | security | 安全插件 |
| `BUILTIN_PLUGIN` | basic-auth | Basic Auth 插件 |
| `BUILTIN_PLUGIN` | key-auth | Key Auth 插件 |
| `BUILTIN_PLUGIN` | jwt | JWT 插件 |
| `BUILTIN_PLUGIN` | oauth2 | OAuth2 插件 |
| `BUILTIN_PLUGIN` | sign | 签名验证插件 |
| `BUILTIN_PLUGIN` | rate-limiter | 限流插件 |
| `BUILTIN_PLUGIN` | circuit-breaker | 熔断插件 |
| `BUILTIN_PLUGIN` | sentinel | Sentinel 插件 |
| `BUILTIN_PLUGIN` | rewrite | 重写插件 |
| `BUILTIN_PLUGIN` | redirect | 重定向插件 |
| `BUILTIN_PLUGIN` | param-mapping | 参数映射插件 |
| `BUILTIN_PLUGIN` | context-path | 上下文路径插件 |
| `BUILTIN_PLUGIN` | request | 请求改写插件 |
| `BUILTIN_PLUGIN` | logging | 日志插件 |
| `BUILTIN_PLUGIN` | logging-kafka | 日志-Kafka 插件 |
| `BUILTIN_PLUGIN` | logging-es | 日志-ES 插件 |
| `BUILTIN_PLUGIN` | tracing | 链路追踪插件 |
| `BUILTIN_PLUGIN` | metrics | 指标采集插件 |
| `BUILTIN_PLUGIN` | cache | 缓存插件 |
| `BUILTIN_PLUGIN` | retry | 重试插件 |
| `BUILTIN_PLUGIN` | websocket | WebSocket 代理插件 |
| `BUILTIN_PLUGIN` | waf | WAF 插件 |
| `BUILTIN_PLUGIN` | modify-response | 响应改写插件 |
| `BUILTIN_PLUGIN` | cryptor-request | 请求加密插件 |
| `BUILTIN_PLUGIN` | cryptor-response | 响应加密插件 |
| `BUILTIN_PLUGIN` | sharing | 共享插件 |
| `BUILTIN_PLUGIN` | mock | Mock 插件 |
| `BUILTIN_PLUGIN` | dingtalk | 钉钉认证插件 |
| `BUILTIN_PLUGIN` | watermark | 安全水印插件 |

### 7.4 引用文档

| 文档 | 用途 |
|---|---|
| `docs/reference/api-contract.md` | API 契约（错误码、端点、字段唯一事实源） |
| `docs/architecture/technical-design.md` | 技术方案与架构决策入口 |
| `docs/architecture/database.md` | 数据库设计 |
| `docs/adr/README.md` | 架构决策记录索引（ADR-001–023） |
| `docs/reference/plugin-development.md` | 插件开发指南（SPI / 沙箱 / 位置模型） |
| `docs/glossary.md` | 术语表 |
| `CLAUDE.md` | 工程约定与构建入口 |
