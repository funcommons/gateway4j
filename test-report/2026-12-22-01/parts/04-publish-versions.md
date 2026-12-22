# 复测业务线 04：发布 / 批量发布 / 版本 / 回滚（2026-12-22-01）

- 本轮：6 例 · PASS 6 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：5/5 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 04-D-01 | P2 | 待发布抽屉打开即默认全选全部草稿（含种子草稿 -203/-303/-304），且批量发布无二次确认，存在误发布风险 | ✅ 已修复 | R4-01 |  |
| 04-D-02 | P2 | 历史版本面板硬截断为最近 5 条且数量徽标失真，更早版本（含 v1）不可见、无法从 UI 回滚 | ✅ 已修复 | R4-02 |  |
| 04-D-03 | P3 | 已展开的历史版本面板在发布/下线后不自动刷新，显示过期版本列表 | ✅ 已修复 | R4-03 |  |
| 04-D-04 | P3 | 回滚确认框契约 testid（route-version-rollback-confirm）未渲染到 DOM | ✅ 已修复 | R4-04 |  |
| 04-D-05 | P3 | 管理台发布/批量发布的版本快照 actor 恒为 system，下线/回滚却记真实账号 admin（审计归因不一致） | ✅ 已修复 | R4-05 |  |

**04-D-01 证据（FIXED）**

![04-D-01](evidence/04-publish-versions/R4-01-drawer-default-unselected.png)

![04-D-01](evidence/04-publish-versions/R4-01-bulk-confirm.png)

**04-D-02 证据（FIXED）**

![04-D-02](evidence/04-publish-versions/R4-02-version-panel-all.png)

**04-D-03 证据（FIXED）**

![04-D-03](evidence/04-publish-versions/R4-03-version-panel-auto-refresh.png)

**04-D-04 证据（FIXED）**

![04-D-04](evidence/04-publish-versions/R4-04-rollback-confirm.png)

**04-D-05 证据（FIXED）**

![04-D-05](evidence/04-publish-versions/R4-05-publish-version-list.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R4-01 | 待发布抽屉默认不选中 + 批量发布二次确认 | ✅ PASS | 4.7s | 待发布抽屉 items=4，默认 checked=0，提示可见；选择自有路由触发二次确认（含路由名），取消后仍 DRAFT |
| R4-02 | 历史版本面板展示全部版本（不截断 5 条） | ✅ PASS | 3.0s | DB 版本数=9，面板条目=9，含 v1 且可回滚 |
| R4-03 | 展开的版本面板在发布/下线后自动刷新 | ✅ PASS | 4.1s | 下线操作后版本条目 9→10（新增 OFFLINE，无需手动折叠展开） |
| R4-04 | 回滚确认框 testid 契约 | ✅ PASS | 1.2s | 回滚确认框 testid route-version-rollback-confirm 渲染，文案="确认回滚到 v1？ 将把当前路由配置恢复为版本 v1 的快照内容，请确认是否继续。 取消 回滚到此版本"；取消无副作用 |
| R4-05 | 批量发布版本快照 actor 记录真实账号 | ✅ PASS | 7.9s | 批量发布快照 actor=[{"v":"1","type":"PUBLISH","actor":"admin"},{"v":"1","type":"PUBLISH","actor":"admin"}] |
| R4-06 | 发布 diff 与确认发布回归 | ✅ PASS | 3.4s | publish diff 弹窗展示后确认发布成功（route id=2135225034841473025） |

## 截图证据（通过=关键图；失败=完整证据）

**R4-01 待发布抽屉默认不选中 + 批量发布二次确认（PASS）**

![R4-01](evidence/04-publish-versions/R4-01-drawer-default-unselected.png)

**R4-02 历史版本面板展示全部版本（不截断 5 条）（PASS）**

![R4-02](evidence/04-publish-versions/R4-02-version-panel-all.png)

**R4-03 展开的版本面板在发布/下线后自动刷新（PASS）**

![R4-03](evidence/04-publish-versions/R4-03-version-panel-auto-refresh.png)

**R4-04 回滚确认框 testid 契约（PASS）**

![R4-04](evidence/04-publish-versions/R4-04-rollback-confirm.png)

**R4-05 批量发布版本快照 actor 记录真实账号（PASS）**

![R4-05](evidence/04-publish-versions/R4-05-publish-version-list.png)

**R4-06 发布 diff 与确认发布回归（PASS）**

![R4-06](evidence/04-publish-versions/R4-06-publish-diff.png)
