# BL-D R4 插件管理与插件链（O6 主验轮，HEAD 019da6e）

## 结论
**O6【修复生效】**：骨架不再含 schema 全量键（`{}`）、骨架直存落库 `{}` 零污染、表单改动只写被改键（diff 语义）、预存覆盖保留——四条证据链全绿，与 R3「9 键含 mode:"" / 直存写全量」形成前后对照。**O1【不回归】**：默认 + 三筛选页脚与实数全等。**12 步扫保全绿**：driver 27 步中 26 过，唯一 FAIL 是 driver 自身 step-00 断言口径写错（global-chain 端点本就只返回共享段 9 行，R3 存档同口径；测试资产问题，非产品）。数据逐字段还原（绑定 10 行 diff 全等、global-chain 9 行逐项相等、顺序 1..9），登录 1 次、0 重登、无 429；console error / page error / >=400 响应均为 0。

## O6 专节：位置弹窗 JSON 骨架直存写全量键 —— 修复生效
- 结论【修复生效】。019da6e 对 PlacementConfigDialog.vue 的 48 行改动实测生效（diff 存档 o6-placement-diff-head80.txt + o6-commit-stat.txt）。
- (1) 骨架对照：cache（有 schema）位置弹窗默认表单模式（aria-pressed=form）→ 切 JSON，骨架为 `{}`，keys=0、无 mode:""（01-json-skeleton.png / 01-skeleton-text.json）——R3 同口径为 9 键含 mode:""。
- (2) 骨架直存：不做任何修改直接保存 → binding_config={}（02-after-save-bindingconfig.json，directSaveKeys=[]）——R3 同口径写全量 9 键；与提示「只写要覆盖的键，留空 {} = 全用定义配置」不再相悖。
- (3) diff 语义实锤：表单模式改 ttlSeconds=30 → 切 JSON 只显示 {"ttlSeconds": 30}（02b-o6-formdiff-json.png）→ 保存落库 {"ttlSeconds": 30}（02c-o6-formdiff-saved.png + 02c-after-formdiff-save-bindingconfig.json，keys=[ttlSeconds]）——只写用户改过的键。
- (4) 预存覆盖保留：重开弹窗不改动 → JSON 原样 {"ttlSeconds": 30} → 再保存落库不变（02d-o6-override-preserved.png）；清空 → {} 还原（02e-o6-restored.png + 02e-after-restore-bindingconfig.json）。
- 机制注记（源码实锤）：新增 buildSchemaDefaults 按类型补缺省（integer→0/boolean→false/array→[]/enum,string→''），onFormModel 只保留「seed 已有键 ∪ schema 外键 ∪ 值≠schema 缺省」的键（PlacementConfigDialog.vue 187-202 行）。
- 边界注记（非缺陷）：用户把键改成恰好等于 schema 缺省值会被过滤——语义上等于无覆盖，合理。

## O1 专节：分页页脚 vs 实数 —— 不回归
- 结论【不回归】。默认页 + 三筛选四种状态页脚「共 N 条」与真实行数逐一相等：
  - 全部：9 行 / 共 9 条（03-footer.png）
  - 类型=内置：9 行 / 共 9 条（04-filter-type.png）
  - 状态=已启用：3 行（tracing/logging/metrics）/ 共 3 条（05-filter-status.png）
  - 位置=在共享段：9 行 / 共 9 条（06-filter-placement.png）
- 顺带：Groovy 新建后页脚同步「共 10 条」（08-groovy-created.png）、删除后回「共 9 条」（09-groovy-deleted.png），footer 全程随实数；R2 修复未在 019da6e 回退。

## 12 步扫保结果表（26/27 PASS，step-00 为 driver 断言口径错误）
| # | 用例 | 结果 | 证据 / 关键读数 |
|---|---|---|---|
| 0 | 基线存档（globalchain-before.json + bindings-before.json 10 行） | PASS* | *断言写成 chain=10，端点实回共享段 9 行（b10 是路由段不在内）——测试资产口径错，读数本身正常 b2cfg={} |
| 1 | 列表渲染 9 行 | PASS | 07-list.png rows=9 |
| 2 | 三筛选（内置 9 / 已启用 3 / 在共享段 9） | PASS | 04/05/06 png，见 O1 专节 |
| 3 | Groovy 建 e2e_bld4_groovy（最简脚本，未启用）9→10 行 | PASS | 08 png rowId=2133041391103598594（雪花 id 按字符串处理） |
| 4 | Groovy 删除 10→9 行 | PASS | 09 png toast 插件已删除 |
| 5 | 共享段面板 9 卡（启用组置顶） | PASS | 10 png DOM 序 5,6,9,1,2,3,4,7,8（O2 分组语义同 R3） |
| 6 | cache 启用：sharedChain 3→4 | PASS | 11 png + sharedchain-log.txt ENABLE 段含 sharedChain=4 |
| 7 | cache 停用还原：4→3 | PASS | 12 png + DISABLE 段含 sharedChain=3 |
| 8 | 共享段拖拽排序（拖 b8 至 b5）API 序 8,5,6,9,1,2,3,4,7 | PASS | 12a 中途卡变淡 + 13 png + globalchain-reordered.json |
| 9 | PUT sort 按存档还原 | PASS | 14 png；order 1..9 / sort 0..8（globalchain-restored.json） |
| 10 | 共享段位置配置覆盖 {"ttlSeconds":30} + 生效配置实时合并 + 清空还原 | PASS | 15 png effective={"ttlSeconds":30}（cache 定义配置={}，合并=直通）→ 16 png effective={} |
| 11 | 路由段绑 cache 到 -201（rpp 面板 b10 → 新卡 b35） | PASS | 17/18 png；网关日志 bindings=10→11 |
| 12 | 路由段覆盖 {"ttlSeconds":30} 实时合并 + 清空 | PASS | 19 png effective={"ttlSeconds":30} → cleared {} |
| 13 | 负例：非法 JSON 双提示拦截（行内「第 1 行 JSON 解析失败」+ 横幅「位置配置必须是 JSON 对象」+ 格式化禁用 + 弹窗不关） | PASS | 20-invalid-json.png fmtDisabled=true dialogStillOpen=true |
| 14 | 未知键静默放行（O5 口径）+ 清空还原 | PASS | 21 png effective={"unknownFieldXyz":1} 无报错 → cleared {} |
| 15 | 路由段解绑还原（卡消失，bindings 11→10） | PASS | 22 png + 网关日志 bindings=11→10 |
| 16 | 已删/不存在插件编辑页兜底（横幅不白屏） | PASS | 23 png「插件加载失败 插件未找到」 |
| O6 | 骨架 `{}` / 直存零污染 / 表单 diff 只写改动键 / 预存覆盖保留 / 还原 {} | PASS（主验，修复生效） | 01/02a-02e png + 5 个 binding_config dump |

## 失败与定性
- 产品缺陷 0 条；测试资产过时 1 条（driver step-00 断言口径：global-chain 端点只返回共享段 9 行，存档读数正常、断言阈值写错，仅影响 driver 自报，不影响数据与结论）；环境因素 0 条。无产品失败步骤。
- 文案注记：R3 报告 md 里的「第 1 行 JSON 解析失败」实为 FcCodeEditor 内联错误（cde-error / v2.cde.errorAt），testid 读数两轮一致均为横幅「位置配置必须是 JSON 对象」（steps-r3/r4 JSON 实锤）——负例文案无回归，本轮 20 png 双提示同框。
- console error 0、page error 0、>=400 响应 0（steps-r4.json badResponses 空）。
- 单会话互顶未发生，登录全程 1 次、0 重登、无 429。

## 清理核对（before → after）
- 绑定 1..10 数据字段（route_id、plugin_id、sort_order、is_deleted、binding_config）diff 全等：bindings-before.json vs bindings-after-live.txt（updated_at 因配置保存/PUT 还原刷新，数据字段不变）。
- global-chain before vs final：9 行数据字段（binding_config/effective_config/stages/status）逐项相等、顺序 1..9（globalchain-before.json / globalchain-final.json）。
- SQL：活绑定 10、活插件 9、e2e_bld4_% 活行 0；B2={}；cache 定义 DISABLED + config_version=0；dingtalk / rate-limiter 全程 DISABLED 未动；tracing/logging/metrics 三行状态与配置全程未动。
- 本轮软删残留（UI 不可见，与 R3 同性质）：绑定 id=35（-201×cache 解绑残留）；插件 e2e_bld4_groovy（id 2133041391103598594，is_deleted=1）。
- 网关重载链路全程验证：plugins 9→10→9（groovy 建删）、sharedChain 3→4→3（cache 启停）、bindings 10→11→10（路由段绑/解绑）均有 Config loaded 行实锤（sharedchain-log.txt）。

## 环境备注
- 证据目录 /tmp/gw4j-regress4/BL-D/：28 图（01-json-skeleton、02a-02e O6 组、03-07 O1 组、08-23 扫保组，逐张 Read 核验非白屏）+ steps-r4.json + drive-bld4.js + drive-r4-console.log + 01-skeleton-text.json + 02-after-save-bindingconfig.json + 02b-formdiff-json-text.json + 02c-after-formdiff-save-bindingconfig.json + 02d-after-reopen-save-bindingconfig.json + 02e-after-restore-bindingconfig.json + globalchain-{before,reordered,restored,final}.json + bindings-{before.json,after-live.txt} + o6-commit-stat.txt + o6-placement-diff-head80.txt + sharedchain-log.txt。
- 栈在 HEAD 019da6e 运行（10:32 部署未动）：9301 admin=58956 / 9300 gateway=59071 / 9302 vite=59143；vite 仅绑 [::1] 属正常。
- 登录：UI 1 次（token 全程复用，API fetch 与 UI 同 session），0 重登、无 429；未跑 npx playwright test（node 直跑 driver），未新建 test-report 目录。
- O6 验证期间每次保存均触发网关重载（Config loaded 行 +生效配置区实时回显），配置热更新链路与修复无耦合异常。
- 安全红线全程未越：dingtalk / rate-limiter 未启用（SQL 终态 DISABLED 实锤）、tracing/logging/metrics 未动、Groovy 只建→看→删未启用。
