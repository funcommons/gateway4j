# 复测业务线 07：导入导出（2026-12-22-01）

- 本轮：4 例 · PASS 4 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：3/3 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 07-D-01 | P2 | 导入未校验 route_type 枚举，非法类型可成功创建且在拓扑中隐身 | ✅ 已修复 | R7-01 |  |
| 07-D-02 | P3 | 空路由包 routes:[] 未被拒绝，静默“成功”并提示新增 0 | ✅ 已修复 | R7-02 |  |
| 07-D-03 | P1 | 「遇冲突中止」策略被前端吞掉：后端已报同名冲突仍弹成功 toast「新增 0，更新 0，跳过 0」 | ✅ 已修复 | R7-03 |  |

**07-D-01 证据（FIXED）**

![07-D-01](evidence/07-import-export/R7-01-illegal-route-type.png)

**07-D-02 证据（FIXED）**

![07-D-02](evidence/07-import-export/R7-02-empty-package.png)

**07-D-03 证据（FIXED）**

![07-D-03](evidence/07-import-export/R7-03-conflict-abort-error.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R7-01 | 导入拒绝非法 route_type 枚举（BOGUS） | ✅ PASS | 2.9s | 导入 BOGUS route_type → rid-error="导入包路由类型不合法（仅支持 DISPATCH/BACKEND）: BOGUS"，DB 无新增 |
| R7-02 | 导入拒绝空包 routes: [] | ✅ PASS | 2.8s | 空包提交 → rid-error="导入包不能为空"，无成功 toast |
| R7-03 | 导入「遇冲突中止」策略返回错误且不弹成功 | ✅ PASS | 6.7s | 首次导入成功；二次选「遇冲突中止」→ rid-error="名称冲突：reg22_imp_conf_mxy6iraf"，无成功 toast，DB 保持 1 行 |
| R7-04 | YAML 预览与导出 JSON 下载回归 | ✅ PASS | 3.6s | YAML 预览可见（6559 字符）；导出 JSON 下载 gateway4j-topology-2026-12-22T04-05-29.json 含 8 个顶层路由节点 |

## 截图证据（通过=关键图；失败=完整证据）

**R7-01 导入拒绝非法 route_type 枚举（BOGUS）（PASS）**

![R7-01](evidence/07-import-export/R7-01-illegal-route-type.png)

**R7-02 导入拒绝空包 routes: []（PASS）**

![R7-02](evidence/07-import-export/R7-02-empty-package.png)

**R7-03 导入「遇冲突中止」策略返回错误且不弹成功（PASS）**

![R7-03](evidence/07-import-export/R7-03-conflict-abort-error.png)

**R7-04 YAML 预览与导出 JSON 下载回归（PASS）**

![R7-04](evidence/07-import-export/R7-04-yml-dialog.png)
