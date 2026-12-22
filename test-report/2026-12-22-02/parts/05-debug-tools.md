# 复测业务线 05：路由调试与诊断工具链（2026-12-22-02）

- 本轮：5 例 · PASS 5 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：5/5 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 05-D-01 | P2 | dry-run 命中链与 URL 预览只解析一跳分发，嵌套分发（* → /sina/** → 后端）在第二跳 DISPATCH 截断且「上游地址」回退显示重写路径 | ✅ 已修复 | R5-01 |  |
| 05-D-02 | P3 | 每次触发 dry-run 发出 2 个重复 POST /v1/monitor/route-simulate，且双处理器竞态选择不同节点 | ✅ 已修复 | R5-01 |  |
| 05-D-03 | P2 | dry-run 结果卡对「命中兜底分发但无后置目标」显示绿色「已命中」并把请求路径当作「上游地址」，卡内无未解析提示 | ✅ 已修复 | R5-02 |  |
| 05-D-04 | P3 | 诊断明细仅有浏览器原生 title 悬浮提示，徽标不可交互、侧栏无诊断面板（键盘/触屏不可达） | ✅ 已修复 | R5-04 |  |
| 05-D-05 | P2 | dry-run 表单仅支持 method + path，请求体固定 headers:{} / query:{}，Host 谓词路由（-100/-101 子树）无法演练 | ✅ 已修复 | R5-03 |  |

**05-D-01 证据（FIXED）**

![05-D-01](evidence/05-debug-tools/R5-01-nested-chain-card.png)

![05-D-01](evidence/05-debug-tools/R5-01-nested-chain-overlay.png)

**05-D-02 证据（FIXED）**

![05-D-02](evidence/05-debug-tools/R5-01-nested-chain-card.png)

![05-D-02](evidence/05-debug-tools/R5-01-nested-chain-overlay.png)

**05-D-03 证据（FIXED）**

![05-D-03](evidence/05-debug-tools/R5-02-no-target-warning.png)

**05-D-04 证据（FIXED）**

![05-D-04](evidence/05-debug-tools/R5-04-diagnostics-sidebar.png)

**05-D-05 证据（FIXED）**

![05-D-05](evidence/05-debug-tools/R5-03-host-route-card.png)

![05-D-05](evidence/05-debug-tools/R5-03-host-route-overlay.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R5-01 | 嵌套分发链完整解析 + 单次 simulate 请求 | ✅ PASS | 2.7s | GET /sina/foo → 已命中；链=/sina/** → https://www.sina.com.cn；simulate 请求=1 |
| R5-02 | 兜底分发无目标：警告态而非绿色已命中 | ✅ PASS | 1.5s | 兜底命中状态="已命中·未解析目标"，警告条可见，simulate=1 |
| R5-03 | dry-run 支持 Host 演练（host 路由） | ✅ PASS | 1.6s | Host=api.example.com GET /api/user/hello → 状态="已命中"；simulate body={"path":"/api/user/hello","method":"GET","headers":{"Host":"api.example.com"},"query":{}} |
| R5-04 | 诊断徽标可交互 + 侧栏结构化诊断 | ✅ PASS | 3.1s | route=-100 eid=dispatch--100 items=2；徽标={"tag":"BUTTON","tabindex":null,"text":"告警:2"} |
| R5-05 | 上游测活 probe 回归 | ✅ PASS | 1.1s | backend--301 测活结果="不可达：Connection refused" |

## 截图证据（通过=关键图；失败=完整证据）

**R5-01 嵌套分发链完整解析 + 单次 simulate 请求（PASS）**

![R5-01](evidence/05-debug-tools/R5-01-nested-chain-card.png)

**R5-02 兜底分发无目标：警告态而非绿色已命中（PASS）**

![R5-02](evidence/05-debug-tools/R5-02-no-target-warning.png)

**R5-03 dry-run 支持 Host 演练（host 路由）（PASS）**

![R5-03](evidence/05-debug-tools/R5-03-host-route-card.png)

**R5-04 诊断徽标可交互 + 侧栏结构化诊断（PASS）**

![R5-04](evidence/05-debug-tools/R5-04-diagnostics-sidebar.png)

**R5-05 上游测活 probe 回归（PASS）**

![R5-05](evidence/05-debug-tools/R5-05-probe-result.png)

## 环境与说明

- R5-03 本轮 PASS：Host=api.example.com + GET /api/user/hello 命中 Host 路由并解析到最终上游（05-D-05 已在 dbc30a2 闭环）。
