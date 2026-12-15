# BL-D 插件管理与插件链

## 结论
21/21 通过，0 新增产品缺陷；2 条测试资产过时实锤；数据已全部还原。

## 用例结果表
| # | 用例 | 来源 | 结果 | 证据 |
|---|---|---|---|---|
| 1 | 列表+三筛选（内置 9/已启用 3/共享段 9） | script | PASS | 01~04 |
| 2 | Groovy 新建 e2e_bld_groovy（最简脚本，未启用） | script | PASS | 05a/05 |
| 3 | 编辑备注（名称/标识/类型编辑态禁改） | script | PASS | 06 |
| 4 | 删除（toast 回 9 行） | script | PASS | 07 |
| 5 | 共享段启用 cache（sharedChain=3→4） | script | PASS | 08 + sharedchain-log.txt |
| 6 | 停用还原（sharedChain=4→3） | script | PASS | 08c |
| 7 | 共享段拖拽排序（API 序变；启用组置顶=设计） | script | PASS* | 09a/09 + globalchain-*.json |
| 8 | PUT sort 按存档还原 | script | PASS | 10 |
| 9 | 共享段位置配置覆盖/生效配置实时合并/清空还原 | script | PASS | 11a/11/11b |
| 10 | inspector 选 -201 列路由段绑定 | script | PASS | 12a |
| 11 | 绑 cache→路由段（新卡 b12） | script | PASS | 12/12b |
| 12 | 覆盖配置 {"ttlSeconds":30} 实时合并 | script | PASS | 13 |
| 13 | 路由段拖拽排序+还原 | script | PASS | 15/15b |
| 14 | 解绑还原 | script | PASS | 14 |
| 15 | 负例：非法 JSON 双提示拦截 | script | PASS | 16a/16 |
| 16 | 负例：未知字段前后端静默放行（行为记录） | script | PASS | 16b |
| 17 | 已删插件编辑页兜底（不白屏） | script | PASS | 17 |
| 18 | SQL 收尾核对（活跃 10/10 逐行一致） | script | PASS | bindings-after.json |

## 失败与定性
- 产品缺陷 0 条（已知 4 缺陷未复现不重复报）。
- 测试资产过时 2 条：`06-plugins.spec.ts` 21 条锚点全失效——`chn-card-` 源码 0 命中（spec 内 39 处）、`/v2/plugins/chain` 路由 0 注册（spec 内 13 处；Editor 实际 goChainPage→/v2/routes/topology）。建议按新 UI 重写。
- 环境因素 1 条：storageState 复用遇 401 /v1/auth/refresh 踢回登录（auth boot 刷新竞态已知）；另旧 API token 被新登录踢 10205（互顶在 API 侧生效，佐证 BL-A 缺陷口径）。
- 页脚「共 20 条」vs 9 行 = List.vue L383 max(total, page×pageSize) 兜底（显示逻辑，非数据错误）。

## 优化观察
- O1 分页 total 兜底误导（显示 20 实为 9）。
- O2 启用组置顶使拖拽视觉序与 sort_order 脱节（建议分组标题分隔）。
- O3 解绑/删除均软删（is_deleted=1 残留：binding 11/12、groovy×2），表增长 UI 无痕迹。
- O4 PUT sort 压缩 sort_order 值（种子 900/901/990 间距语义丢失，相对顺序不变）。
- O5 位置覆盖未知键前后端静默放行（ADR-023 fail-open 边界内，建议提示）。
- O6 有 schema 插件的位置弹窗默认表单模式，JSON 模式无占位示例。

## 环境备注
证据目录 /tmp/gw4j-regress/BL-D/（28 图 + steps*.json + bindings-before/after.json + globalchain-*.json + sharedchain-log.txt）。登录 UI 7 + API 3 = 10 次，无 429。dingtalk/rate-limiter 全程未启用；tracing/logging/metrics 未动；活跃绑定 10/10 逐行一致，e2e_bld_% 活跃 0 行，插件总数 9。
