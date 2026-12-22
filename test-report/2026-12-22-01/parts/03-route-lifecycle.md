# 复测业务线 03：路由生命周期与条件/过滤/绑定配置（2026-12-22-01）

- 本轮：4 例 · PASS 4 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：4/4 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 03-D-01 | P2 | v2 管理台缺少分发条件规则编辑器（拖线仅静默生成固定 PATH CONTAINS，无法配置/编辑条件规则） | ✅ 已修复 | R3-01 |  |
| 03-D-02 | P3 | 悬停连线 × 删除分发条件无二次确认，点击即删除条件 | ✅ 已修复 | R3-01 |  |
| 03-D-03 | P3 | 服务名称校验文案与实际规则不一致（文案称 2–50 位字母数字下划线，实际允许空/1 字符/任意字符，仅 >255 报错） | ✅ 已修复 | R3-02 |  |
| 03-D-04 | P3 | 删除路由不清理 gw_route_version 快照，发布/下线后删除会残留孤儿版本行 | ✅ 已修复 | R3-03 |  |

**03-D-01 证据（FIXED）**

![03-D-01](evidence/03-route-lifecycle/R3-01-condition-dialog-filled.png)

![03-D-01](evidence/03-route-lifecycle/R3-01-condition-saved.png)

**03-D-02 证据（FIXED）**

![03-D-02](evidence/03-route-lifecycle/R3-01-condition-dialog-filled.png)

![03-D-02](evidence/03-route-lifecycle/R3-01-condition-saved.png)

**03-D-03 证据（FIXED）**

![03-D-03](evidence/03-route-lifecycle/R3-02-service-name-validation.png)

**03-D-04 证据（FIXED）**

![03-D-04](evidence/03-route-lifecycle/R3-03-after-delete-topology.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R3-01 | 分发条件编辑器：新增/编辑/删边确认/删除 | ✅ PASS | 15.9s | 条件新增/编辑/删除持久化通过；删边确认弹窗="确认断开连线？ 将删除从〈reg22_cond_d_mxy6iraf〉到〈reg22_cond_c_mxy6iraf〉的分发条件，断开后流量"；取消后条件保留 |
| R3-02 | 服务名称校验文案与实际规则一致（>255） | ✅ PASS | 3.2s | 256 字符名称校验文案="路由名称不能超过 255 个字符"（不再出现 2-50 文案） |
| R3-03 | 删除路由级联清理版本快照 | ✅ PASS | 2.0s | 删除前版本行=2，删除后=0；路由已软删 |
| R3-04 | UI 创建服务路由并删除回归 | ✅ PASS | 4.3s | UI 创建 reg22_ui_svc 成功 id=2135224938661888002 status=DRAFT 并已清理 |

## 截图证据（通过=关键图；失败=完整证据）

**R3-01 分发条件编辑器：新增/编辑/删边确认/删除（PASS）**

![R3-01](evidence/03-route-lifecycle/R3-01-condition-dialog-filled.png)

**R3-02 服务名称校验文案与实际规则一致（>255）（PASS）**

![R3-02](evidence/03-route-lifecycle/R3-02-service-name-validation.png)

**R3-03 删除路由级联清理版本快照（PASS）**

![R3-03](evidence/03-route-lifecycle/R3-03-after-delete-topology.png)

**R3-04 UI 创建服务路由并删除回归（PASS）**

![R3-04](evidence/03-route-lifecycle/R3-04-created-node.png)
