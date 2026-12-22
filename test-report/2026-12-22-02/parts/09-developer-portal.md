# 复测业务线 09：开发者门户（2026-12-22-02）

- 本轮：5 例 · PASS 5 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：4/4 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 09-D-01 | P2 | OpenAPI 文档混入 3 个未规范的 trace-log 接口（原始 controller 分组名、非 /v1 路径、无摘要、误标无需鉴权） | ✅ 已修复 | R9-01 |  |
| 09-D-02 | P3 | 在线调试无必填参数前端校验：空路径参数把占位符当字面量发出，业务码 10102 失败仍显示绿色 HTTP 200 | ✅ 已修复 | R9-04 |  |
| 09-D-03 | P3 | 雪花 Long 主键示例用 JSON number 导致浏览器精度丢失（2133463966228357122 显示为 2133463966228357000）并预填进调试 URL | ✅ 已修复 | R9-03 |  |
| 09-D-04 | P3 | “文档说明与错误码”面板以纯文本 pre 显示原始 Markdown 标记 | ✅ 已修复 | R9-02 | 行内代码占位保护生效，strong=3、code 外残留 ** 为 0 |

**09-D-01 证据（FIXED）**

![09-D-01](evidence/09-developer-portal/R9-01-trace-log-group.png)

![09-D-01](evidence/09-developer-portal/R9-01-trace-log-detail.png)

**09-D-02 证据（FIXED）**

![09-D-02](evidence/09-developer-portal/R9-04-required-param-validation.png)

![09-D-02](evidence/09-developer-portal/R9-04-business-error-status.png)

**09-D-03 证据（FIXED）**

![09-D-03](evidence/09-developer-portal/R9-03-long-id-precision.png)

**09-D-04 证据（FIXED）**

![09-D-04](evidence/09-developer-portal/R9-02-overview-markdown.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R9-01 | API 文档 trace-log 分组规范与鉴权标注 | ✅ PASS | 2.8s | 分组「运行时链路日志」3 个接口；无原始 controller 分组；详情鉴权标签正常 |
| R9-02 | 文档说明 Markdown 渲染 | ✅ PASS | 0.1s | 渲染标签 h1=0 h2=0 h3=2 table=0 li=5 code=20 strong=3；code 外残留 ** 次数=0（code 内通配符合法保留：/v1/**、/v1/open/**）；样例="Gateway4j 网关管理面 REST API，覆盖路由全生命周期管理、插件配置与共享链编排、监控指标与拓扑查询、SCG 诊断模拟及三方开放接口。  鉴权说明 管理端接口（/v1/**）：需携带 Authorization: Bearer" |
| R9-03 | 雪花 Long 示例保持字符串不丢精度 | ✅ PASS | 1.8s | publish 接口示例/输入完整保留 2133463966228357122（tryUrl="POST /v1/open/routes/2133463966228357122/publish"） |
| R9-04 | Try it 必填参数校验与业务码错误态 | ✅ PASS | 4.7s | 空必填参数拦截（err="请先填写必填参数：id"，无请求发出）；非法 id 业务失败状态={"text":"HTTP 200 · 业务码 10102 · 参数 [id] 类型不匹配，需要类型: Long","cls":"api-status is-err"} |
| R9-05 | API 搜索与 SKILL 页回归 | ✅ PASS | 2.2s | API 搜索 publish 命中 9 条；SKILL 页标题与内容正常 |

## 截图证据（通过=关键图；失败=完整证据）

**R9-01 API 文档 trace-log 分组规范与鉴权标注（PASS）**

![R9-01](evidence/09-developer-portal/R9-01-trace-log-group.png)

**R9-02 文档说明 Markdown 渲染（PASS）**

![R9-02](evidence/09-developer-portal/R9-02-overview-markdown.png)

**R9-03 雪花 Long 示例保持字符串不丢精度（PASS）**

![R9-03](evidence/09-developer-portal/R9-03-long-id-precision.png)

**R9-04 Try it 必填参数校验与业务码错误态（PASS）**

![R9-04](evidence/09-developer-portal/R9-04-required-param-validation.png)

**R9-05 API 搜索与 SKILL 页回归（PASS）**

![R9-05](evidence/09-developer-portal/R9-05-search-filter.png)

## 环境与说明

- R9-02 本轮 PASS：行内代码占位保护生效，strong=3、code 外残留 ** 为 0（code 内通配符合法保留：/v1/**、/v1/open/**），09-D-04 已闭环。
