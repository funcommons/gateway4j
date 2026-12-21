# 业务线 07：导入导出（import-export）

- 完成时间：2026-12-21T07:14:30Z
- 汇总：11 例 · PASS 8 · FAIL 3 · BLOCKED 0
- 缺陷：D-01（P2，L7-05）、D-02（P3，L7-10）、D-03（P1，L7-08）
- 清理：已删除全部测试路由（reg21_imp_01 经 UI，reg21_imp_bogus 经浏览器会话 API 兜底）；终态活跃 15|9|10|12|0|0，布局 v5 md5 `eb2563b3fa02ad7c96c4484c18d0528d`，活跃 `reg21_imp_%`=0。

## 用例结果

| 用例 | 名称 | 结果 | 说明 |
|---|---|---|---|
| L7-01 | 导出 JSON | ✅ PASS | 实际行为：`rt-export-json` **直接下载** `gateway4j-topology-2026-12-21T07-12-09.json`（11025B）+ toast「已导出路由拓扑 JSON」，无预览对话框（与任务描述预期不符，按实际记录）。合法 JSON，顶层键 `version,exported_at,routes,environment`；顶层 8 条、扁平 15 条（DISPATCH 9 / BACKEND 6）；全 snake_case（camelCase 键=0）；含 `api.example.com`、`*`、`/baidu/**`、`https://www.baidu.com`、`user_service`。 |
| L7-02 | 导出内容完整性与下载验证 | ✅ PASS | 节点键并集含 `route_name/route_type/path/upstream_url/sort_order/remark/conditions/plugins/children/predicates/filters/metadata/host` 及条件/绑定子键；非空 `predicates` 1 节点、`filters` 4 节点、`metadata` 15 节点、conditions 9 节点/12 条、plugins 2 节点/3 条（`*` 带 watermark+dingtalk）、children 5 节点。下载事件与文件内容已在 L7-01 验证；JSON 导出区无独立复制按钮（复制/下载仅在 YAML 对话框）。 |
| L7-03 | 查看 YAML | ✅ PASS | `rt-view-yml` 打开 `rt-yml-dialog`（8598B），`yaml` 库解析成功、扁平 15 条路由；按钮 关闭/复制 YML/下载 .yml。复制：剪贴板与文本一致、toast「已复制 YAML 配置」；下载：`gateway4j-topology-2026-12-21T07-12-11.yml`（8598B）内容逐字一致；关闭后对话框隐藏。 |
| L7-04 | 导入对话框渲染与前端校验 | ✅ PASS | `rid-dialog` 渲染：`rid-json` 为 textarea、`rid-pick-file`（accept=.json,application/json）、策略默认「跳过冲突」；空内容 `rid-submit` 为原生 disabled；填 `{broken` 后提交可用，点击后纯前端拦截（0 后端请求），`rid-error` 显示「JSON 格式无效，请检查语法」。 |
| L7-05 | 导入校验规则（snake_case 严格 / 未知字段 / 非法 route_type） | ❌ FAIL | camelCase（`routeName` 等）→10100「导入包解析失败（未知字段或格式非法）: Unrecognized field \"routeName\"…」✓；未知字段 `bogus_extra_field`→同样 10100 ✓；**非法 `route_type=BOGUS` 未报错**：validate `is_valid=true`、import `created=1`、toast 成功、DB 落库 BOGUS DRAFT，拓扑不渲染该节点 → D-01。 |
| L7-06 | 合法导入预览与字段校验 | ✅ PASS | 由实际导出 BACKEND 节点模板构造合法包（`reg21_imp_01`/BACKEND/`/reg21-imp-01`/`http://localhost:8081`/sort_order 50）；粘贴后提交按钮可用、无错误。对话框无独立「校验/预览」按钮（仅 选择文件/取消/导入），validate 在提交时自动调用。 |
| L7-07 | 实际导入创建路由 | ✅ PASS | 提交一次：先 `POST /import/validate`（is_valid）再 `POST /import`（created=1, errors=[]），均 200；toast「导入完成：新增 1，更新 0，跳过 0」；对话框关闭；拓扑出现 `topo-node-backend-2134909835022372866`（草稿 reg21_imp_01，上游 8081，排序 50）；DB 行 BACKEND/DRAFT/path `/reg21-imp-01`/environment default 与提交一致。 |
| L7-08 | 同名冲突导入 | ❌ FAIL | 默认「跳过冲突」：toast「导入完成：新增 0，更新 0，跳过 1」，DB 1→1 行、id/状态不变（无重复、未破坏）✓（但成功 toast 无「冲突」字样，仅「跳过 1」）。切换「遇冲突中止」：validate `is_valid=true, conflicts=[reg21_imp_01]`；前端不报冲突、继续调用 import，后端返回 `skipped=0, errors=[{同名路由已存在}]`；前端忽略 errors，弹**绿色成功 toast「新增 0，更新 0，跳过 0」**并关窗 → D-03。 |
| L7-09 | 文件选择上传 | ✅ PASS | 点击 `rid-pick-file` 触发 filechooser，`setFiles(upload-valid.json)` 后文本域自动填充 487B 且与文件一致，按钮文案变为 `upload-valid.json`，提交可用；提交（SKIP）→toast「导入完成：新增 0，更新 0，跳过 1」、对话框关闭。 |
| L7-10 | 边界导入包 | ❌ FAIL | (a) `routes:[]`：validate `is_valid=true`、import total=0，弹**绿色成功 toast「新增 0，更新 0，跳过 0」**并关窗（无错误/拒绝）→ D-02；(b) 缺 `routes` 键→「导入包不能为空」✓；(c) 缺 `route_name`→「导入包路由名称不合法…: null」✓；(d) 201 条→「导入包路由数量超上限（≤200）」✓；(e) 包内同名 ×2（SKIP）→skipped=2，无新增行 ✓。 |
| L7-11 | 清理 + DB 基线/布局校验 | ✅ PASS | `reg21_imp_01`：拓扑点击→`rt-act-delete`→确认框「确认删除该路由？」确认→5s 撤销条→自动 DELETE（is_deleted=1）。`reg21_imp_bogus`：因 D-01 拓扑不可见，改用浏览器会话 `fetch DELETE /v1/routes/2134909818299682818`（Bearer+Idempotency-Key，200）兜底。终态 15\|9\|10\|12\|0\|0，活跃 reg21_imp_=0，软删残留 4 行（产品设计保留），布局 5\|eb2563b3fa02ad7c96c4484c18d0528d。 |

## 缺陷详情与修复意见

### D-01（P2，L7-05）导入未校验 route_type 枚举，非法类型可成功创建且在拓扑中隐身

- **现象**：`RouteTransferService.checkPackageStructure`/`buildRoute` 不校验 `route_type`（创建端点 `RouteController` 有 `@Pattern(^(DISPATCH|BACKEND)$)`，导入通道缺失）。提交 `route_type=BOGUS` 的合法 snake_case 包：validate 返回 `is_valid=true`，import 返回 `created=1`，DB 落库 `gw_route(route_type='BOGUS', status='DRAFT')`，toast「导入完成：新增 1，更新 0，跳过 0」。同时前端 `useTopologyLayout.ts:417` 过滤 `raw.type !== 'DISPATCH' && raw.type !== 'BACKEND'`，该路由在拓扑中完全不可见，无法选中/发布/删除，只能走 API/DB 清理。
- **期望**：预检/导入拒绝非 DISPATCH/BACKEND（或空）的 `route_type`，返回 10100 明确错误并整单拒收、不写库（与创建端点同口径）。
- **实际**：validate `is_valid=true`；import created=1；DB 出现 BOGUS DRAFT 行；拓扑节点数 17（按库内路由应为 18），页面无该节点。
- **修复意见**：在 `RouteTransferService.checkPackageStructure` 节点循环增加 routeType 非空 + 仅允许 DISPATCH/BACKEND 校验，抛 `ApiException(PARAM_ERROR, "导入包路由类型不合法（仅支持 DISPATCH/BACKEND）: " + node.routeType())`；validate/import 共享该入口自动生效；补单测覆盖 BOGUS 与 null。

![D-01 L7-05c-illegal-route-type.png](evidence/07-import-export/L7-05c-illegal-route-type.png)

![D-01 L7-05a-camelcase-error.png](evidence/07-import-export/L7-05a-camelcase-error.png)

![D-01 L7-05b-unknown-field-error.png](evidence/07-import-export/L7-05b-unknown-field-error.png)

### D-02（P3，L7-10）空路由包 routes:[] 未被拒绝，静默“成功”并提示新增 0

- **现象**：提交 `{"version":"1.0","exported_at":...,"routes":[]}` 时 `checkPackageStructure` 对空列表直接返回，validate 返回 `is_valid=true`（`validateImport` 中「导入包为空」分支位于 `checkPackageStructure` 之后且仅判 `routes==null`，对空列表不可达），import 返回 `total=0, created=0`，前端弹绿色 toast「导入完成：新增 0，更新 0，跳过 0」并关闭对话框。与缺 `routes` 键时的「导入包不能为空」口径不一致，用户易误以为导入成功。
- **期望**：空路由包被明确拒绝并提示错误（如「导入包不能为空」），或至少不显示成功 toast。
- **实际**：validate `is_valid=true`，import `total=0`，绿色成功 toast，对话框关闭，无任何错误。
- **修复意见**：在共享入口 `checkPackageStructure` 对 `routes` 为空列表同样抛 10100「导入包不能为空」（或 validate 返回 `is_valid=false` + reason）；前端 `onImport` 对 `total===0`（或 created+updated+skipped===0 且 errors 为空）不弹 success，改为 info/warning「包内没有可导入的路由」。

![D-02 L7-10a-empty-routes.png](evidence/07-import-export/L7-10a-empty-routes.png)

### D-03（P1，L7-08）「遇冲突中止」策略被前端吞掉：后端已报冲突仍弹成功 toast「新增 0，更新 0，跳过 0」

- **现象**：`RouteImportDialog.onImport` 仅在 `report.is_valid===false` 时才组装 reasons（其中含 `strategy==='ERROR' && conflicts?.length` 分支），而 validate 的 `is_valid` 只取决于 missingPlugins/missingTargets/cycleWarnings/invalidDefinitions，同名冲突时恒为 true → 冲突判定分支不可达。选择「遇冲突中止」后仍继续调用 `POST /import`；后端返回 `created=0, updated=0, skipped=0, errors=[{route_name:'reg21_imp_01', message:'同名路由已存在'}]`（HTTP 200），前端忽略 `res.errors`，按 0/0/0 弹绿色成功 toast「导入完成：新增 0，更新 0，跳过 0」并关闭对话框。数据未被破坏（无重复行、原行不变），但用户被告知“成功”，实际 0 条导入且已中止。
- **期望**：选择「遇冲突中止」且存在同名冲突时明确提示冲突（内联 `rid-error` 如「名称冲突: reg21_imp_01」或错误 toast），不弹成功 toast；`import` 返回 `errors` 非空时展示明细并保留对话框。
- **实际**：无内联错误；调用 import 后弹绿色成功 toast「导入完成：新增 0，更新 0，跳过 0」并关闭对话框；`errors` 被丢弃（截图顶部绿色 toast）。
- **修复意见**：`onImport` 中将冲突判定移出 `is_valid===false` 分支——调用 import 前先判 `if (strategy.value === 'ERROR' && report.conflicts?.length) { errorMsg = '名称冲突: ' + report.conflicts.join(', '); return }`；对 `importRoutes` 返回的 `res.errors` 非空时展示错误明细（errorMsg 或 error toast），仅 errors 为空时弹 success toast；补充前端单测覆盖 ERROR 冲突分支。

![D-03 L7-08-conflict-error.png](evidence/07-import-export/L7-08-conflict-error.png)

![D-03 L7-08-duplicate-skip-toast.png](evidence/07-import-export/L7-08-duplicate-skip-toast.png)

## 环境与清理说明

- 正式轮 1 次浏览器 UI 登录（fresh）；全程 console error / page error / 4xx-5xx / 请求失败均为 0，无 10001/timeout/429 重试。
- 描述适配：`rt-export-json` 无对话框（直接下载 JSON + toast）；`rt-yml-dialog` 才提供复制/下载；导入对话框无独立校验/预览按钮（validate 随提交自动执行）。
- 软删除残留：测试路由删除后 `is_deleted=1`，按产品设计保留 4 行（`reg21_imp_bogus` ×2、`reg21_imp_01` ×2，含探索轮 2 行）；所有对话框已关闭，终态拓扑见 `evidence/07-import-export/L7-11-final-topology.png`。

![L7-11 终态拓扑](evidence/07-import-export/L7-11-final-topology.png)
