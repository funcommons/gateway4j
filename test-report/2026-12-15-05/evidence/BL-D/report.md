# BL-D R2 插件管理与插件链（HEAD 54c93e0）

## 结论
全流程 21 步核心 28/29 断言通过、0 新增产品缺陷；唯一 FAIL 是我方脚本对步骤 09 的 DOM 严格断言口径错误（API 侧排序已正确持久化，属测试资产过时）。O1、O6 相对上轮改善，O2/O3/O4/O5 无变化。数据已全部还原（live 绑定 10/10 逐行一致，新增 1 行软删残留为本次临时绑定自身）。

## O1~O6 对照结论
### O1 分页页脚「共 20 条」vs 9 行 —— 改善了（已修复）
- 54c93e0 把 List.vue `paginationTotal` 从 `Math.max(total, page*pageSize)` 改为 `total.value`（commit diff 实锤）。
- 实测：默认页脚「共 9 条」（01-footer.png）；筛选已启用 → 「共 3 条」与 3 行一致（03-filter-status.png）；新建 Groovy 后 → 「共 10 条」（05-create-groovy.png）。三处读数均与真实行数一致，误导消除。
### O2 启用组置顶使拖拽视觉序与 sort_order 脱节 —— 没变
- SharedChainPanel.vue 仍按「enabled 组（按 sort_order）→ disabled 组（按 sort_order）」渲染、无分组标题（02-groups.png：DOM 5,6,9,1,2,3,4,7,8）。
- 实测脱节仍在：拖「安全水印插件(b8)」到「日志插件(b5)」上方，API 落库 b8 sort=0（globalchain-reordered.json：8,5,6,9,…），视觉序却是 5,6,9,8,…（09-shared-reorder.png）——b8 只能停在 disabled 组首位。09a 中途截图原卡变淡、拖拽泵正常。
### O3 解绑/删除软删残留 UI 不可见 —— 没变
- UI 侧：列表恒 9 行（03-softdel.png），无任何软删痕迹入口。
- SQL 侧（o3-softdel-sql.txt）：gw_route_plugin_binding 15 行中 5 行 is_deleted=1（id 11/12/15/17/19）；本轮结束后增至 16 行（新增 id 31 = 本次临时绑定解绑残留）、gw_plugin 9→10 行（e2e_bld2_groovy is_deleted=1）。表增长 UI 无痕迹，与上轮口径一致。
### O4 PUT sort 压缩 sort_order 间距 —— 没变
- 04-sort-values.json：before=1:0…9:8 → 拖后=8:0,5:1,6:2,9:3,1:4… → PUT 还原后=1:0…9:8。PUT /global-chain/sort 仍把 sort_order 重写为 0..N-1 紧凑序（相对顺序保持、间距语义丢失）。
- 附注（数据基线差异，非本轮造成）：V1.0.0 种子序为 1,2,3,4,5,6,900,901,990，上轮 R1 的 PUT 还原已把它压成 0..8（本轮 before 即 0..8），种子间距已不可逆地丢失。
### O5 位置覆盖未知键前后端静默放行 —— 没变
- 实测（05-unknown-key.png + steps-r2.json O5）：覆盖配置 `{"unknownFieldXyz": 1}` 前端无报错、保存成功、生效配置即时显示 `{"unknownFieldXyz":1}`，PUT 落库成功。仍在 ADR-023 fail-open 边界内，无任何提示。
### O6 有 schema 插件的位置弹窗 JSON 模式无占位示例 —— 改善了（带风险注记）
- 实测（06-json-mode.png）：cache（有 schema）位置弹窗默认表单模式（11a-placecfg-default-mode.png），切 JSON 模式后编辑器出现**完整 schema 骨架**（ttlSeconds:0 / maxBodySize:0 / mode:"" / methods:[] / … / maxEntries:10000），另有提示行「只写要覆盖的键…留空 {} = 全用定义配置」和「格式化」钮。
- 机制注记：骨架并非刻意的占位示例——PluginDynamicForm 挂载时把 schema 全部键按 default/类型填满并 emit（PluginDynamicForm.vue onMounted），弹窗把表单模型序列化进 text（PlacementConfigDialog onFormModel/switchToJson）。
- 风险注记：骨架含枚举外值 mode:""，用户切到 JSON 直接保存会把全量键写进覆盖配置，与「只写要覆盖的键」的提示相悖；建议改为空态注入纯示例。该组件 54c93e0 未改（最后改动 ca2b16e，R1 亦在 ca2b16e 上跑），R1「无占位示例」的观察与本次实测不符——按本轮实测口径记录。

## 06 spec 盘点处置
54c93e0 退役 04/07/08/09/11 五个 spec（git show --stat 实锤），06-plugins.spec.ts **未重写未退役**。锚点盘点：spec 内 `chn-card-*` + `/v2/plugins/chain` 命中 52 处；源码侧 `chn-card-` 0 命中、路由表 `/v2/plugins/chain` 0 注册（仅剩 routes/topology、plugins、plugins/editor/:id?、monitor 四页）。按口径**不跑**，留证于本节 grep 数字。

## 用例结果表（21 步同款核心）
| # | 用例 | 结果 | 证据 |
|---|---|---|---|
| 1 | 列表渲染 9 行 + O1 页脚 | PASS | 01-list / 01-footer |
| 2 | 筛选类型=内置 9 行 | PASS | 02-filter-type |
| 3 | 筛选状态=已启用 3 行（跟踪/日志/指标采集） | PASS | 03-filter-status |
| 4 | 筛选位置=在共享段 9 行 | PASS | 04-filter-placement |
| 5 | Groovy 新建 e2e_bld2_groovy（最简脚本，未启用）9→10 行 | PASS | 05a / 05 |
| 6 | 编辑备注（名称/标识/类型编辑态禁改实锤 disabled=true） | PASS | 06-edit |
| 7 | 删除（toast，回 9 行） | PASS | 07-delete-groovy |
| 8 | 共享段面板 9 卡 + O2 分组表现 | PASS | 08a / 02-groups |
| 9 | 启用 cache（sharedChain=3→4，网关日志 1 行 reload） | PASS | 08-shared-enable + sharedchain-log.txt |
| 10 | 停用还原（sharedChain=4→3） | PASS | 08c-shared-disable-restore + log |
| 11 | 共享段拖拽排序（API 序变 8:0；视觉序受 O2 约束） | PASS* | 09a / 09 + globalchain-reordered.json |
| 12 | PUT sort 按存档还原（1..9 / 0..8） | PASS | 10 即 04-sort-values.json + globalchain-restored.json |
| 13 | 共享段位置配置 {"ttlSeconds":30} 保存 + 生效配置实时合并 | PASS | 11a-filled / 11-placement-config |
| 14 | 清空还原 {} | PASS | 11b-placement-restored |
| 15 | O6 JSON 模式骨架 / O6 默认表单模式 | PASS（观察） | 06-json-mode / 11a-placecfg-default-mode |
| 16 | 路由段面板显示 b10（-201 限流） | PASS | 12a-route-panel-before |
| 17 | 选 cache 绑到 -201（新卡 b31，bindings=11） | PASS | 12b-picker / 12-route-bind |
| 18 | 路由段覆盖 {"ttlSeconds":30} 实时合并 | PASS | 13-override |
| 19 | 负例：非法 JSON 双提示拦截（行内「第 1 行 JSON 解析失败」+ 横幅「位置配置必须是 JSON 对象」+ 格式化禁用 + 弹窗不关） | PASS | 16a / 16-config-invalid |
| 20 | O5 未知键静默放行（生效配置含 unknownFieldXyz）→ 清空还原 | PASS | 05-unknown-key |
| 21 | 路由段拖拽排序 + 还原（10,31 → 31,10 → 10,31） | PASS | 15-sort / 15b-sort-restored |
| 22 | 解绑还原（卡消失，bindings=11→10） | PASS | 14-unbind |
| 23 | 已删/不存在插件编辑页兜底（「插件加载失败 插件未找到」横幅，不白屏） | PASS | 17-editor-404 |

## 失败与定性
- **产品缺陷 0 条**（唯一断言 FAIL 见下）。
- **测试资产过时 1 条**：① 我方 drive-bld2.js 步骤 11 的 DOM 断言 `indexOf(card8) < indexOf(card5)` 口径错误——启用组置顶（O2 设计）下该断言恒假，应改判 API 序（binding_ids[0]=='8'，已另立 09e 断言且 PASS）；② `06-plugins.spec.ts` 52 处失效锚点未重写（同上轮结论）。
- **环境因素 1 条**：67e7348（登录撤销旧 refresh family）实测生效——本轮 UI 登录后，先前的 API 直打 token 立即失效（global-chain 请求 data=null），重登恢复。互顶语义按设计工作，与 BL-A 已知口径一致。
- console error 0、page error 0、>=400 响应 0（steps-r2.json badResponses 空）。

## 清理核对（before → after）
- 活跃绑定 10/10 逐行一致（id、route_id、plugin_id、sort_order、is_deleted、binding_config 六字段 diff 全等，bindings-before.txt vs bindings-after-pipe.txt）；共享段顺序还原 1:0…9:8（globalchain-final.json）。
- 差异仅 2 条、均为本轮测试自身残留（与其他线软删同性质）：binding id=31（-201×cache 临时绑定，is_deleted=1）；plugin e2e_bld2_groovy（is_deleted=1）。e2e_bld2_% 活跃绑定 0 行、插件总数 live 9。
- cache 定义 status=DISABLED（已还原）、config={} 未动；logging/metrics/tracing 三行全程未动（状态与 config 逐项核对一致）；dingtalk/rate-limiter 全程未启用。
- 注意：bindings 1..9 updated_at 因 PUT 还原触发器刷新（数据字段不变）；gw_plugin.config_version 未变。

## 环境备注
- 证据目录 /tmp/gw4j-regress2/BL-D/：33 图（逐张 Read 核验非白屏）+ steps-r2.json + 04-sort-values.json + globalchain-{before-r2,reordered,restored,final}.json + bindings-{before,after}.txt + o3-softdel-sql.txt + sharedchain-log.txt + drive-bld2.js + drive-r2-console.log。
- 登录：UI 1 + API 2（首轮 curl token 被 UI 登录踢掉后重登 1 次）= 3 次，无 429。
- test-report/：本轮用 node 直跑 driver（非 npx playwright test），未新建目录；仓内既有 2026-12-15-* 目录属其他线。
- 网关重载链路全程验证：bindings=10→11→10、sharedChain=3→4→3、plugins=9→10→9（groovy 建删）均出现在 Config loaded 行（sharedchain-log.txt「ALL」段 17 行）。
