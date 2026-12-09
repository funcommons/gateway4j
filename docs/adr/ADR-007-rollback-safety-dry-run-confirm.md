# ADR-007：回滚安全——dry-run 预览 + confirm_snapshot_id + 2/min

## 状态

已采纳（2026-12-03，S18-B5；契约 §16.1）

## 背景

`POST /v1/routes/import/rollback` 的真回滚形态是**全表硬删重建**：事务内清空当前路由数据（六个 `deleteAllHard`，S13-B2 起带 `WHERE id IS NOT NULL` 以通过 MyBatis-Plus `BlockAttackInnerInterceptor`）再按快照恢复。误触或传错快照 id = 全量路由配置被替换。候选方案：

1. 前端二次确认即安全：后端仍可被绕过 UI 直接调用
2. 软删式回滚（先软删再恢复）：与「恢复到快照时点」语义错位，六表级联恢复复杂度不成比例
3. dry-run 预览 + 显式确认参数 + 最低额度限流

## 决策

采用方案 3：

- `dry_run:true` 只读预览：返回 `{snapshot, current_counts(五键), will_delete(五键), will_restore(routes), diff(to_add/to_delete/unchanged…)}`，名单 200 封顶；不写任何表、不发配置事件
- 真回滚（`dry_run:false`）由**服务层强制** `confirm_snapshot_id` 等于目标 `snapshot_id`，缺失 / 不符 → 10100 且六表零写
- 限额 2/min/IP（破坏性操作最低额度，S18-B3 patterns 内）
- 审计：dry-run 也写 `ROLLBACK_IMPORT_SNAPSHOT` 审计行，args 带 `dryRun:true` 可区分；真回滚审计带快照 id
- 前端：回滚入口 = 预览（大数字 + 差异三栏着色）→ 危险确认框**输入完整快照 id** 才解禁 → 执行（S18-U1 `ImportRollbackPanel`，作为导入页第 4 个 tab）
- 不存在的快照复用 10601「路由未找到: 快照不存在」前缀

## 理由

- 破坏性操作的安全边界必须放在服务层：前端确认只防误触，防不了绕过 UI 的直接调用
- dry-run 的 diff 报告把「会删多少 / 会恢复多少」从抽象 id 变成可核对数字，是确认动作的前提
- 2/min/IP 把爆破「猜快照 id」的空间压到不可行

## 后果

- **正面**：误触面从「一键全量替换」降到「预览 → 输 id 确认 → 2/min」三重门；审计可区分演练与真滚
- **负面（诚实边界）**：真回滚形态目前**只在单测钉**（confirm 缺失 / 不符 → 零写），未在开发库实跑——契约 §16.1 遗留池记录「compose 冒烟后可在一次性库实跑」；dry-run 审计行的语义归类待 S20 收口
- **被否决**：方案 1（后端裸奔）；方案 2（语义错位 + 六表级联恢复不成比例）；补快照列表 / DELETE 端点（现状只有 `POST import/snapshot` / `import/rollback`，清理走 SQL——S16-B2 查证，端点扩充归后续票）
- **实播证据**：契约 §16.1 S18-B5（dry-run 实播 7/7：快照 #25 共 227 条 vs 当前 7 → to_add 220 / unchanged 7 / to_delete 0，六表零写，第 3 次 429）；`RouteController` rollback javadoc

> 后续修订（S24 位置模型，ADR-023）：「清空当前路由数据后按快照恢复」的管辖范围按段拆分——绑定表只硬删**路由段**位置；共享段位置（route_id IS NULL）仅当快照带 `shared_chain`（版本 1.2 起）时一并硬删并按快照整体替换（完成后另发 global-plugin 变更事件），**旧快照回滚时共享段保持现状不动**。dry-run 预览同步给出 `shared_chain` 的 current / will_restore / `shared_chain_untouched` 计数。三重门（dry-run + confirm_snapshot_id + 2/min）不变。
