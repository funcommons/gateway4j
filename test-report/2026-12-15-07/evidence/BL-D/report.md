# BL-D R3 插件管理与插件链（扫保轮，HEAD 46828e1）

## 结论
24/24 步全过、0 产品缺陷、0 失败。O6 骨架风险【仍存在】（46828e1 未动插件域，源码零改动实锤 + 实测复现）；O1 页脚【不回归】（默认 + 三筛选页脚与实数全一致）；12 步扫保全绿（网关重载链路 sharedChain 3→4→3、bindings 11→10 均有日志实锤）。数据逐字段还原（绑定 1..10 六字段 diff 全等、global-chain 数据字段前后相等、live 绑定 10 / 插件 9）。登录 1 次、0 重登、无 429；console error / page error / >=400 响应均为 0。

## O6 专节：有 schema 插件位置弹窗 JSON 骨架风险 —— 仍存在
- 结论【仍存在】。实测口径与 R2 完全一致，证据链更完整（骨架文本 dump + 保存后 binding_config dump）。
- 实测：cache（有 schema）位置弹窗默认表单模式 → 切 JSON 模式出现完整骨架 9 键：ttlSeconds:0 / maxBodySize:0 / mode:"" / cacheKeyTemplate:"" / methods:[] / statusCodes:[] / keyHeaders:[] / respectCacheHeaders:true / maxEntries:10000（01-json-skeleton.png，mode:"" 在第 4 行清晰可见；01-skeleton-text.json）。
- 风险实测：骨架不做任何修改直接保存 → PUT 成功，binding_config 写入全量 9 键（01-bindingconfig-after-skeleton-save.json；14-o6-skeleton-saved.png 生效配置区整串回显）——与弹窗提示「只写要覆盖的键（JSON 对象），留空 {} = 全用定义配置」直接相悖，且 mode:"" 为枚举外值。
- 机制注记（源码实锤）：PluginDynamicForm.vue onMounted 把 schema 全部键按 default/类型填满（无 default 的 enum/string 落 ''，130 行 default: model.value[k] = ''）并 emit；PlacementConfigDialog onFormModel 把表单模型整串序列化进 text。46828e1 对 plugins/ 目录 0 提交（git log 54c93e0..46828e1 空）。
- 已还原：清空保存 → binding_config={}（15-o6-restored.png + API + SQL 三方一致）。
- 建议（沿 R2）：空态注入纯示例，或骨架保存前剔除与定义配置全等的键；组件最后实质改动仍是 ca2b16e。

## O1 专节：分页页脚 vs 实数 —— 不回归
- 结论【不回归】。默认页 + 三筛选四种状态下页脚「共 N 条」与真实行数逐一相等：
  - 全部：9 行 / 共 9 条（03-list.png、02-footer.png）
  - 类型=内置：9 行 / 共 9 条（04-filter-type.png）
  - 状态=已启用：3 行（tracing/logging/metrics）/ 共 3 条（05-filter-status.png）
  - 位置=在共享段：9 行 / 共 9 条（06-filter-placement.png）
- 顺带：Groovy 新建后页脚同步「共 10 条」（07-groovy-created.png）、删除后回「共 9 条」（08-groovy-deleted.png），footer 全程随实数。
- R2 已修的 paginationTotal=total.value 在 46828e1 未回退，误导读数未再现。

## 12 步扫保结果表（24 断言全 PASS）
| # | 用例 | 结果 | 证据 / 关键读数 |
|---|---|---|---|
| 1 | 列表渲染 9 行 | PASS | 03-list.png rows=9 |
| 2 | 三筛选（内置 9 / 已启用 3 / 在共享段 9） | PASS | 04/05/06 png，见 O1 专节 |
| 3 | Groovy 建 e2e_bld3_groovy（最简脚本，未启用）9→10 行 | PASS | 07-groovy-created.png rowId=2132858604483690497（雪花 id 按字符串处理） |
| 4 | Groovy 删除 10→9 行 | PASS | 08-groovy-deleted.png toast 插件已删除 |
| 5 | 共享段面板 9 卡（启用组置顶 5,6,9 在前） | PASS | 09-shared-panel.png DOM 序 5,6,9,1,2,3,4,7,8 |
| 6 | cache 启用：sharedChain 3→4 | PASS | 10-shared-enable.png + sharedchain-log.txt ENABLE 段含 sharedChain=4 |
| 7 | cache 停用还原：4→3 | PASS | 11-shared-disable-restore.png + DISABLE 段含 sharedChain=3 |
| 8 | 共享段拖拽排序（拖 b8 至启用组上方） | PASS | 12a 中途卡变淡 + 12 png；API binding_ids=8,5,6,9,1,2,3,4,7（O2 语义下视觉序受分组约束，同 R2） |
| 9 | PUT sort 按存档还原 | PASS | 13-sort-restored.png；globalchain-restored.json order 1..9 / sort 0..8 |
| 10 | 位置配置覆盖 {"ttlSeconds":30} + 生效配置实时合并 + 清空还原 | PASS | 16 png effective={"ttlSeconds":30}（cache 定义配置={}，合并=直通）→ 17 png effective={} |
| 11 | O6 骨架复核（默认表单 / JSON 骨架 9 键 / 直存写全量键 / 还原 {}） | PASS（观察项，风险仍存在） | 01-json-skeleton.png / 01-skeleton-text.json / 01-bindingconfig-after-skeleton-save.json / 14、15 png |
| 12a | 路由段绑 cache 到 -201（rpp 面板 b10 → 新卡 b33） | PASS | 18/19 png；网关日志 bindings=10→11 |
| 12b | 路由段覆盖 {"ttlSeconds":30} 实时合并 + 清空 | PASS | 20 png effective={"ttlSeconds":30} → cleared {} |
| 13 | 负例：非法 JSON 双提示拦截（行内「第 1 行 JSON 解析失败」+ 横幅「位置配置必须是 JSON 对象」+ 格式化禁用 + 弹窗不关） | PASS | 21-invalid-json.png fmtDisabled=true dialogStillOpen=true |
| 14 | 未知键静默放行（O5 口径）+ 清空还原 | PASS | 22-unknown-key.png effective={"unknownFieldXyz":1} 无报错 → cleared {} |
| 15 | 路由段解绑还原（卡消失，bindings 11→10） | PASS | 23-route-unbind.png + 网关日志 23:23:42 bindings=10 |
| 16 | 已删/不存在插件编辑页兜底（横幅不白屏） | PASS | 24-editor-404.png「插件加载失败 插件未找到」 |

## 失败与定性
- 产品缺陷 0 条；测试资产过时 0 条；环境因素 0 条。无失败步骤。
- 观察项（非本轮新增、均沿 R2 口径未变）：O2 启用组置顶致拖拽视觉序与 sort_order 脱节（设计使然，API 序为准）；O4 PUT sort 压缩间距为 0..N-1（还原即按此口径，相对序保持）；O5 未知键前后端静默放行（ADR-023 fail-open 边界内）。
- console error 0、page error 0、>=400 响应 0（steps-r3.json badResponses 空）。
- 单会话互顶未发生（本轮无其他线登录顶号），登录全程 1 次。

## 清理核对（before → after）
- 绑定 1..10 六字段（id、route_id、plugin_id、sort_order、is_deleted、binding_config）diff 全等：bindings-before-full.txt vs bindings-after-live.txt。
- global-chain 数据字段（含 binding_config/effective_config/stages）before vs final 逐项相等、顺序 1..9（globalchain-before.json / globalchain-final.json）。
- SQL：live 绑定 10、live 插件 9、e2e_bld3_% 活跃绑定 0；cache 定义 DISABLED + config_version=0；dingtalk / rate-limiter 全程 DISABLED 未动；tracing/logging/metrics 三行状态与 config 全程未动。
- 本轮软删残留（与其他线同性质、UI 不可见）：绑定 id=33（-201×cache，解绑残留）；插件 e2e_bld3_groovy（id 2132858604483690497，is_deleted=1）。
- 注意：绑定 1..10 updated_at 因 PUT 还原触发器刷新（数据字段不变）；gw_plugin.config_version 未变。

## 环境备注
- 证据目录 /tmp/gw4j-regress3/BL-D/：25 图（逐张 Read 核验非白屏）+ steps-r3.json + drive-bld3.js + drive-r3-console.log + 01-skeleton-text.json + 01-bindingconfig-after-skeleton-save.json + globalchain-{before,reordered,restored,final}.json + bindings-{before-full,after-live}.txt + plugins-before.txt + sharedchain-log.txt。
- 登录：UI 1 次（token 全程复用，API fetch 与 UI 同 session），0 重登、无 429。
- 未跑 npx playwright test（node 直跑 driver），未新建 test-report 目录。
- 网关重载链路全程验证：plugins 9→10→9（groovy 建删）、sharedChain 3→4→3（cache 启停）、bindings 10→11→10（路由段绑/解绑）均有 Config loaded 行实锤（sharedchain-log.txt）。
- 坑：任务书里的 47522/47629/47652 是进程 PID 不是端口，真实端口 9300/9301/9302；vite 9302 仅绑 [::1]（127.0.0.1 连不上属正常）。
- 23:05-23:06 有其他线动 route 配置（routes 12→11→10），与插件域无交集；本轮基线存档在该扰动后完成，不受影响。
