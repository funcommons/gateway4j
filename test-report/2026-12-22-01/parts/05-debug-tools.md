# 复测业务线 05：路由调试与诊断工具链（2026-12-22-01）

- 本轮：5 例 · PASS 4 · FAIL 1 · BLOCKED 0
- 上一轮缺陷复核：4/5 已修复 · 部分修复 1 · 未修复 0

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 05-D-01 | P2 | dry-run 命中链与 URL 预览只解析一跳分发，嵌套分发（* → /sina/** → 后端）在第二跳 DISPATCH 截断且「上游地址」回退显示重写路径 | ✅ 已修复 | R5-01 |  |
| 05-D-02 | P3 | 每次触发 dry-run 发出 2 个重复 POST /v1/monitor/route-simulate，且双处理器竞态选择不同节点 | ✅ 已修复 | R5-01 |  |
| 05-D-03 | P2 | dry-run 结果卡对「命中兜底分发但无后置目标」显示绿色「已命中」并把请求路径当作「上游地址」，卡内无未解析提示 | ✅ 已修复 | R5-02 |  |
| 05-D-04 | P3 | 诊断明细仅有浏览器原生 title 悬浮提示，徽标不可交互、侧栏无诊断面板（键盘/触屏不可达） | ✅ 已修复 | R5-04 |  |
| 05-D-05 | P2 | dry-run 表单仅支持 method + path，请求体固定 headers:{} / query:{}，Host 谓词路由（-100/-101 子树）无法演练 | ⚠️ 部分修复 | R5-03 | UI 已支持 Host 输入并发送 Host 头，但后端 route-simulate 未将 route.host 纳入匹配，结果仍落兜底 *（未解析目标） |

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

**05-D-05 证据（PARTIAL）**

![05-D-05](evidence/05-debug-tools/R5-03-host-route-card.png)

![05-D-05](evidence/05-debug-tools/R5-03-host-route-overlay.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R5-01 | 嵌套分发链完整解析 + 单次 simulate 请求 | ✅ PASS | 2.7s | GET /sina/foo → 已命中；链=* → /sina/** → https://www.sina.com.cn；simulate 请求=1 |
| R5-02 | 兜底分发无目标：警告态而非绿色已命中 | ✅ PASS | 1.5s | 兜底命中状态="已命中·未解析目标"，警告条可见，simulate=1 |
| R5-03 | dry-run 支持 Host 演练（host 路由） | ❌ FAIL | 1.6s | Host=api.example.com GET /api/user/hello → 状态="已命中·未解析目标"；simulate body={"path":"/api/user/hello","method":"GET","headers":{"Host":"api.example.com"},"query":{}} expected hit for host route (-100 → -201 → -301), got "已命中·未解析目标" (simulate body={"path":"/api/use… |
| R5-04 | 诊断徽标可交互 + 侧栏结构化诊断 | ✅ PASS | 3.0s | route=-100 eid=dispatch--100 items=2；徽标={"tag":"BUTTON","tabindex":null,"text":"告警:2"} |
| R5-05 | 上游测活 probe 回归 | ✅ PASS | 1.0s | backend--301 测活结果="不可达：Connection refused" |

## 复测发现（残留缺陷）

### R2-01（R5-03，P2，关联原缺陷 05-D-05）dry-run Host 演练仍未端到端生效：simulate 后端未按 route.host 匹配 host 路由

- **现象**：UI 已增加 Host 输入并正确把 Host 头发送给 /v1/monitor/route-simulate，但后端 RouteSimulateService 的谓词/候选匹配未把 Route.host 纳入匹配条件；输入 Host=api.example.com + GET /api/user/hello 仍命中兜底分发路由 *，显示「已命中·未解析目标」，未进入 -100(api.example.com) → -201(/api/user/**) → -301(user_service) 链路。
- **期望**：Host=api.example.com 时 dry-run 命中 api.example.com 分发路由，链路解析到 user_service，最终上游 http://localhost:8081/api/user/hello。
- **实际**：simulate 请求体已含 {"headers":{"Host":"api.example.com"}}；结果状态「已命中·未解析目标」，命中链仅 网关→*，上游地址「未解析到后端」。
- **修复意见**：在 RouteSimulateService 中为带 route.host 的路由派生 Host 谓词（等价 DynamicRouteLocator 的 host 条件），并参与 planOf/predicateTruth 匹配；补单测覆盖 Host 头命中与未知 Host 落兜底。

![R2-01](evidence/05-debug-tools/R5-03-host-route-card.png)

![R2-01](evidence/05-debug-tools/R5-03-host-route-overlay.png)

![R2-01](evidence/05-debug-tools/R5-03-fail-full.png)

## 截图证据（通过=关键图；失败=完整证据）

**R5-01 嵌套分发链完整解析 + 单次 simulate 请求（PASS）**

![R5-01](evidence/05-debug-tools/R5-01-nested-chain-card.png)

**R5-02 兜底分发无目标：警告态而非绿色已命中（PASS）**

![R5-02](evidence/05-debug-tools/R5-02-no-target-warning.png)

**R5-03 dry-run 支持 Host 演练（host 路由）（FAIL）**

![R5-03](evidence/05-debug-tools/R5-03-host-route-card.png)

![R5-03](evidence/05-debug-tools/R5-03-host-route-overlay.png)

![R5-03](evidence/05-debug-tools/R5-03-fail-full.png)

**R5-04 诊断徽标可交互 + 侧栏结构化诊断（PASS）**

![R5-04](evidence/05-debug-tools/R5-04-diagnostics-sidebar.png)

**R5-05 上游测活 probe 回归（PASS）**

![R5-05](evidence/05-debug-tools/R5-05-probe-result.png)

## 环境与说明

- R5-03 为 05-D-05 的部分修复：Host 头已由前端发送，后端模拟缺少 route.host 匹配。
