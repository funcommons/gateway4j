# BL-C 路由配置与发布 回归报告（HEAD `ca2b16e`，2026-12-15）

**结论行**：**12/12 步全跑通，11 通过 / 1 产品缺陷（非法 host 未校验被接受）**；重名能拦但走 DB 唯一键兜底文案（10106「数据已存在，请勿重复提交」，非 10609 路由名冲突码）；发布带描述在 UI 不可做（API `change_description` 支持但前端从不传）；全程 console error 0 / 意外 4xx-5xx 0；登录限流未触发。

- 仓库 main @ `ca2b16e`（四层拓扑重设计），栈 admin 9301 / gateway 9300 / vite 9302 全程 UP，未动栈、未改任何产品代码与仓内 spec。
- 脚本：`/tmp/gw4j-regress/BL-C/run.mjs`（Playwright chromium headless 1600×1000，单 context 贯穿 + 页内 fetch API 取证）；日志 `run.log`、汇总 `summary.json`、检查点 `checkpoint.json`。
- 基线（动手前，live 口径 `is_deleted=0`）：`gw_route` = **10**（种子）；`gw_route_condition` = **8**（全种子）；`route_name like 'e2e%'` live = **0**。注意 `count(*)`=20——另有 10 条历史 e2e_ 行已软删（is_deleted=1，BL-B 报告「待清理」项实已清理），**「回到 10」必须带 is_deleted=0 口径**。
- 契约对齐备注：四层模型下 DISPATCH 节点名称 = host（域名层）或 path（路径层），只有 SERVICE 层有自由名称栏——任务书「分发路由 e2e_blc_dispatch」式任意命名经 UI 不可达，本线分发路由名 = 路径 `/e2e/blc/**`。

## 一、独立截图脚本 12 步结果

| 步 | 用例 | 结果 | 证据 |
|---|---|---|---|
| 1 | 新建窗体 host/path 一等字段 | 通过 | 01-create-dialog.png（新建域名+Host 栏）、01b-create-rule-dialog.png（新建路径+匹配路径栏） |
| 2 | 新建服务节点 e2e_blc_backend | 通过 | 02-backend-node.png（画布节点+概览 upstream+toast 路由已创建），id 2132692569652424705 DRAFT |
| 3 | 分发 /e2e/blc/** 绑 backend（条件 /e2e/blc/） | 通过* | 03-dispatch-bind.png；树上成对 + 条件恰 1 条 PATH CONTAINS /e2e/blc/ pri=2（*绑定路径见 三-B3） |
| 4 | dispatch 加 SCG 谓词行 + 过滤条件行 | 通过 | 04-scg-rows.png（+两张弹窗图）；Method=GET 与 StripPrefix=1 上画布 chip、面板行、API 三处一致 |
| 5 | 发布 dispatch | 通过* | 05-publish.png（徽标已发布+toast 已发布「/e2e/blc/**」）；gateway 日志 publish-log.txt 8 条 Config loaded，最终 routes=14 (published=8) routePredicates=2 routeFilters=2（*「带描述」不可做，见 三-B1） |
| 6 | GET /v1/routes 树核对 | 通过 | 06-api-tree.json + 06-api-tree.png：dispatch PUBLISHED path=/e2e/blc/** host=null、backend DRAFT upstream=127.0.0.1:19099 host=null，名称/路径/host/状态全对 |
| 7 | 复制 dispatch | 通过 | 07-duplicate.png；toast 已复制路由配置，副本 /e2e/blc/**_copy DRAFT 上画布，谓词/过滤器/条件边连带复制 |
| 8 | 副本发布→下线 | 通过 | 08-offline.png；DRAFT 副本无下线钮（显隐矩阵正确）→先发布→rt-act-offline→徽标已下线 + API OFFLINE |
| 9 | 删副本→下线并删 dispatch→删 backend | 通过 | 09-delete.png（三条全下画布）；乐观移除+5s 撤销窗口后真删，API 树三条 gone |
| 10 | 重名新建被拒 | 通过（有瑕疵） | 10-validation.png（弹窗红条）+10-dup-name-evidence.json：10106「数据已存在，请勿重复提交」，同名仍 1 条 |
| 11 | 非法 host（空格+中文）被拒 | **失败——产品缺陷** | 11-validation.png +11-bad-host-evidence.json：host「e2e blc 中文.test」创建成功（toast 路由已创建、画布出节点、API 返回实体） |
| 12 | 空路径被拒 | 通过 | 12-validation.png：创建钮 disabled（touch 前后均 disabled），客户端拦截 |

- 全程 console error：**0**；意外 4xx/5xx：**0**；截图逐张 Read 验过，非白屏、内容对题。

## 二、定性汇总

**产品缺陷 1 条（新）：**

- **D1 非法 host 无任何校验，带空格/中文的 host 直接创建成功**。【产品缺陷】
  - 复现：拓扑页工具条「域名」chip → 新建域名窗体 → Host 填 `e2e blc 中文.test`（含空格+中文）→ 创建 → 成功（toast「路由已创建」、画布出节点、`POST /v1/routes` 返回实体，host 原样落库）。
  - 根因链：前端 RouteCreateDialog 对 DOMAIN 只查非空（`host.trim().length > 0` 即可提交）；后端 `RouteController.RouteCreateRequest.host` 仅 `@Size(max=255)`，无格式 Pattern（同文件 path/upstreamUrl/env 都有 Pattern，host 没有）；引擎装配侧无兜底拦截（DynamicRouteLocator 只对 path/谓词缺失告警 Skip）。
  - 影响：脏 host 进库后不可路由也无提示；与 path（`^/\S+$`）、upstream（`^https?://\S+$`）的校验口径不对称。
  - 证据：11-validation.png、11-bad-host-evidence.json（含完整响应体）。

**测试资产过时（不跑旧 spec，grep 取证）：**

- `pub-publish-btn`、`pub-desc-input`、`qa-publish-btn`：**src 内 0 命中**；`gateway4j-admin-ui/src` 无任何 *wizard* 文件；`03-routes.spec.ts` 仍钉 `pub-publish-btn`（1 处）——旧发布向导（带描述输入）整体退役，03/12 两条 spec 锚点失效属实。
- 孤儿组件：`EdgeRulePanel.vue` 无任何消费方（仅它自己 import EdgeRuleDialog）；`ScgDefinitionRows.vue` 唯一消费方 `RouteEditForm.vue` **不在路由表**（router/index.ts 0 命中）——三组「SCG 行/条件行」组件在活 UI 里只剩 `RouteFilterPanel`（rfp-*）与拓扑拖线。

## 三、失败与定性（逐条三选一）

- **B1「发布带描述」不可执行 → 测试资产过时 + 产品缺口（非本步可跑通项）**。quickPublish = danger 确认框后直接 `bulkPublishRoutes([id])`，无描述表单；`publishRoute/bulkPublishRoutes` API 的 `change_description` 参数前端全仓无调用（grep 仅 api/routes.ts 定义）。契约 H7b「UI 侧必填 1~200 字」已随旧向导退役成空文。本步以无描述发布完成，发布本身生效（gateway Config loaded published=7→8）。
- **B2 重名被拒文案误导 → 产品瑕疵（拦截功能正常）**。拒绝来自 DB 唯一键 `uk_route_environment_name` 冲突，被 framework4j `DataAccessExceptionAdvice` 统一翻译成 BUSINESS_RULE_ERROR(10106)「数据已存在，请勿重复提交」；专用码 10609 ROUTE_NAME_CONFLICT（「路由名称已存在」）只在 batch/import 路径使用。用户真实问题是重名，看到的是防重复提交泛话——按 ADR-018 错误码卫生口径应回 10609。
- **B3 dispatch 绑 backend 用了「UI 拖线 + API 补条件」两段 → 产品缺口（非阻断）**。拖线 connect（port-out → 节点）生效：条件 = PATH CONTAINS 目标 path，目标是无 path 服务时落 `/`（吞全部流量的语义，无警示）；UI 悬停连线中点 × 断开也生效。但活 UI **无条件行编辑器**（EdgeRuleDialog 成孤儿），任意前缀条件（本线要求的 `/e2e/blc/`）UI 无法产生——经 API `POST /v1/routes/{id}/conditions` 补齐（幂等挂载语义与 routeAttach.ts 同构）。四层模型下「以路径前缀分流」的正路应是建 RULE 子路由（attach 自动派生前缀），SERVICE 直连语义偏弱。

## 四、优化观察（不属缺陷）

- O1 新建路径窗体空路径时「创建」钮 disabled 但保持高亮橙色，未灰显，易被误读为可点（12-validation.png）。
- O2 空路径无字段级错误文案（只有钮禁用）；对比 upstream 非法时有红字提示，口径不一致。
- O3 过滤器/SCG 谓词分栏与概览分栏默认全展开（secOpen 三栏 true），选中长路由时右栏很长，可考虑记忆展开态。
- O4 复制副本名称规则 `{原名}_copy`，副本仍指向同一 backend 且条件边连带——批量复制易造成多条路由抢同一分支（有 priority 递增兜底，风险低）。
- O5 拖线 connect 成功后无 toast 定位（成功 toast 只在 API 返回后出现，期间无「连接中」反馈）；断开 × 仅 hover 中点出现，发现性弱。
- O6 服务节点创建窗体名称留空默认取上游地址——本线用 e2e_blc_backend 显式命名正常，兜底逻辑合理。

## 五、环境备注

- 登录：Playwright UI 登录共 5 次（run v1 排障轮 1 次 + 正式轮 1 次 + DOM 探针 3 次），curl API 登录约 10 次（取证/清理）；间隔均 >7s，**无 429**。整页 reload 未触发踢回登录页（auth boot 竞态未复现）。
- 脚本踩坑记录（供后续线复用）：① el-input 的 data-testid 落在原生 <input> 上（Element Plus attrs 透传），`[data-testid=x] input` 选择器必超时；② 发布/下线/复制/删除钮 testid = `rt-act-quickPublish/offline/copy/delete`（概览面板 routeMenu keys），`rt-act-publish` 不存在（那是旧 List.vue 的 `qa-publish-*`）；③ 概览/插件/过滤器三分栏默认全展开，点分栏头=收起；④ decision-tree API 是信封 `{code,data}`，裸 DTO 在 data 里；⑤ 删除须先删子（backend）后删父（dispatch），否则 10619 被引用拒删；⑥ 拖线 connect 用 port-out 起步 + 每步 move 泵事件 10 步可复现（BL-B 经验有效）。
- 栈健康：三轮脚本期间 9301/9300/9302 全 UP；gateway 日志无 ERROR（仅既有 Skip route WARN）；admin 日志无新异常。

## 六、清理核对

| 项 | 动手前 | 收尾后 |
|---|---|---|
| gw_route live (is_deleted=0) | 10 | **10** ✓ |
| route_name like 'e2e%' (live) | 0 | **0** ✓（本线全部 offline→delete；负例产物一并删） |
| gw_route_condition | 8 | **8** ✓（本线条件行随路由删除级联清除） |
| gw_route count(*)（含软删） | 20 | 31（+11 = 两轮脚本 9 条（v2 排障轮 4 + v3 正式轮 5）+ curl 探针 2 条，软删设计内非物理清） |

- 清理明细（run.log `[cleanup]`）：`/e2e/blc/**_copy`、`/e2e/blc/**`、`e2e blc 中文.test`、`e2e_blc_backend`、探针 `/e2e/blc/probe/**`+`e2e_blc_probe_t` 全部 DELETE 成功；v2 排障轮 4 条亦已软删；无遗留引用（10619 复查为 0）。
- 现场保留：脚本 run.mjs / probe*.mjs、run.log、summary.json、checkpoint.json、publish-log.txt、06-api-tree.json、10/11 证据 JSON、16 张 PNG（含两张弹窗过程图）均在 `/tmp/gw4j-regress/BL-C/`。
