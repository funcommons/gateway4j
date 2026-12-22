# 复测业务线 08：监控大盘（2026-12-22-01）

- 本轮：5 例 · PASS 5 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：5/5 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 08-D-01 | P2 | 错误日志按应用筛选 gateway 混入 admin（gateway4j-admin）行 | ✅ 已修复 | R8-03 |  |
| 08-D-02 | P2 | 错误日志列表时间列全部显示「—」 | ✅ 已修复 | R8-02 | no error log rows rendered |
| 08-D-03 | P2 | 链路日志对话框时间显示「01-01 00:00:00」且 app/logger/thread 缺失 | ✅ 已修复 | R8-04 | no trace button available in error logs |
| 08-D-04 | P2 | 监控大盘缺少手动刷新控件（mon-refresh 锚点不存在） | ✅ 已修复 | R8-01 |  |
| 08-D-05 | P3 | 峰值 QPS 卡语义/单位不符且 1440 宽下文本截断 | ✅ 已修复 | R8-05 |  |

**08-D-01 证据（FIXED）**

![08-D-01](evidence/08-monitor/R8-03-error-app-gateway.png)

![08-D-01](evidence/08-monitor/R8-03-error-app-admin.png)

**08-D-02 证据（FIXED）**

![08-D-02](evidence/08-monitor/R8-02-error-log-times.png)

**08-D-03 证据（FIXED）**

![08-D-03](evidence/08-monitor/R8-04-trace-dialog.png)

![08-D-03](evidence/08-monitor/R8-04-row-expanded-meta.png)

**08-D-04 证据（FIXED）**

![08-D-04](evidence/08-monitor/R8-01-monitor-refresh.png)

**08-D-05 证据（FIXED）**

![08-D-05](evidence/08-monitor/R8-05-peak-qps.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R8-01 | 监控大盘加载与手动刷新控件 | ✅ PASS | 3.8s | mon-refresh 存在并生效；last-refresh 最近刷新 12:05:29 → 最近刷新 12:05:33；KPI卡=6 |
| R8-02 | 错误日志时间列正常格式化 | ✅ PASS | 3.8s | WARN 级别下 rows=50，时间样例=["12-22 12:05:50","12-22 12:05:50","12-22 12:05:25","12-22 12:05:25","12-22 12:05:25"] |
| R8-03 | 错误日志 app=gateway 筛选不混入 admin | ✅ PASS | 3.7s | app=gateway rows=50 apps=["gateway"]; app=admin rows=18 apps=["admin"] |
| R8-04 | 链路日志对话框字段与时间修复 | ✅ PASS | 2.1s | trace lines=1 times=["12-22 12:05:50"] apps=["admin"]; meta="Logger: fun.commons.framework4j.web.exception.GlobalExceptionHandler Thread: http-nio-9301-exec-3 Ho" |
| R8-05 | 峰值 QPS 卡单位语义与防截断 | ✅ PASS | 0.0s | 峰值 QPS 卡="峰值 QPS 0/s @ 12-21 12:05" overflow={"x":false,"y":false} |

## 截图证据（通过=关键图；失败=完整证据）

**R8-01 监控大盘加载与手动刷新控件（PASS）**

![R8-01](evidence/08-monitor/R8-01-monitor-refresh.png)

**R8-02 错误日志时间列正常格式化（PASS）**

![R8-02](evidence/08-monitor/R8-02-error-log-times.png)

**R8-03 错误日志 app=gateway 筛选不混入 admin（PASS）**

![R8-03](evidence/08-monitor/R8-03-error-app-gateway.png)

**R8-04 链路日志对话框字段与时间修复（PASS）**

![R8-04](evidence/08-monitor/R8-04-trace-dialog.png)

**R8-05 峰值 QPS 卡单位语义与防截断（PASS）**

![R8-05](evidence/08-monitor/R8-05-peak-qps.png)

## 环境与说明

- 错误日志卡默认级别为「仅错误」；本轮 Redis recent_errors 仅有 WARN 日志，切到「告警+错误」后 50 行均正常显示（follow-up 复测证据 R8-02/03/04）。
