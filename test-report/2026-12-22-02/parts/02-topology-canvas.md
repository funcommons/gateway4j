# 复测业务线 02：路由拓扑与画布交互（2026-12-22-02）

- 本轮：5 例 · PASS 5 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：0/0 已修复

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R2-01 | 拓扑页渲染：节点/连线/工具栏/缩放回归 | ✅ PASS | 1.7s | nodes=17 edges=27 toolbar/zoom ok |
| R2-02 | 节点选择与侧栏分栏（含新增分发条件 tab） | ✅ PASS | 0.8s | 选中 dispatch--100；分栏=[true,true,true,true]；概览名称="api.example.com" |
| R2-03 | 自动排版与撤销（布局写请求拦截保护） | ✅ PASS | 3.8s | 拦截写请求=["layout:DELETE","layout:PATCH"]；布局内容 md5 保持 eb2563b3fa02ad7c96c4484c18d0528d（version 6，撤销回写 PATCH 已拦截） |
| R2-04 | 诊断徽标按钮与侧栏诊断区块 | ✅ PASS | 0.8s | routeId=-100 eid=dispatch--100 diagItems=2；侧栏诊断区块与条目可见；徽标元素=BUTTON |
| R2-05 | 新建入口打开/取消回归 | ✅ PASS | 2.4s | 新建服务窗体打开/取消正常，无路由创建 |

## 截图证据（通过=关键图；失败=完整证据）

**R2-01 拓扑页渲染：节点/连线/工具栏/缩放回归（PASS）**

![R2-01](evidence/02-topology-canvas/R2-01-topology.png)

**R2-02 节点选择与侧栏分栏（含新增分发条件 tab）（PASS）**

![R2-02](evidence/02-topology-canvas/R2-02-node-selected.png)

**R2-03 自动排版与撤销（布局写请求拦截保护）（PASS）**

![R2-03](evidence/02-topology-canvas/R2-03-auto-layout.png)

**R2-04 诊断徽标按钮与侧栏诊断区块（PASS）**

![R2-04](evidence/02-topology-canvas/R2-04-diagnostics-panel.png)

**R2-05 新建入口打开/取消回归（PASS）**

![R2-05](evidence/02-topology-canvas/R2-05-create-dialog.png)
