# 复测业务线 09：开发者门户（2026-12-22-01）

- 本轮：5 例 · PASS 4 · FAIL 1 · BLOCKED 0
- 上一轮缺陷复核：3/4 已修复 · 部分修复 1 · 未修复 0

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 09-D-01 | P2 | OpenAPI 文档混入 3 个未规范的 trace-log 接口（原始 controller 分组名、非 /v1 路径、无摘要、误标无需鉴权） | ✅ 已修复 | R9-01 |  |
| 09-D-02 | P3 | 在线调试无必填参数前端校验：空路径参数把占位符当字面量发出，业务码 10102 失败仍显示绿色 HTTP 200 | ✅ 已修复 | R9-04 |  |
| 09-D-03 | P3 | 雪花 Long 主键示例用 JSON number 导致浏览器精度丢失（2133463966228357122 显示为 2133463966228357000）并预填进调试 URL | ✅ 已修复 | R9-03 |  |
| 09-D-04 | P3 | “文档说明与错误码”面板以纯文本 pre 显示原始 Markdown 标记 | ⚠️ 部分修复 | R9-02 | Markdown 标题/列表/代码已渲染，但 renderInline 粗体正则 [^*]+ 在内容含 inline code 的通配符（/v1/**）时失配，残留 ** 字面量 |

**09-D-01 证据（FIXED）**

![09-D-01](evidence/09-developer-portal/R9-01-trace-log-group.png)

![09-D-01](evidence/09-developer-portal/R9-01-trace-log-detail.png)

**09-D-02 证据（FIXED）**

![09-D-02](evidence/09-developer-portal/R9-04-required-param-validation.png)

![09-D-02](evidence/09-developer-portal/R9-04-business-error-status.png)

**09-D-03 证据（FIXED）**

![09-D-03](evidence/09-developer-portal/R9-03-long-id-precision.png)

**09-D-04 证据（PARTIAL）**

![09-D-04](evidence/09-developer-portal/R9-02-overview-markdown.png)

![09-D-04](evidence/09-developer-portal/R9-02-fail-full.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R9-01 | API 文档 trace-log 分组规范与鉴权标注 | ✅ PASS | 2.8s | 分组「运行时链路日志」3 个接口；无原始 controller 分组；详情鉴权标签正常 |
| R9-02 | 文档说明 Markdown 渲染 | ❌ FAIL | 0.1s | 渲染标签 h1=0 h2=0 h3=2 table=0 li=5 code=20 strong=3；innerText 残留 ** 次数=2；样例="Gateway4j 网关管理面 REST API，覆盖路由全生命周期管理、插件配置与共享链编排、监控指标与拓扑查询、SCG 诊断模拟及三方开放接口。  鉴权说明 管理端接口（/v1/）**：需携带 Authorization: Bearer" residual raw ** in overview text (count=2) — bold regex fails w… |
| R9-03 | 雪花 Long 示例保持字符串不丢精度 | ✅ PASS | 1.8s | publish 接口示例/输入完整保留 2133463966228357122（tryUrl="POST /v1/open/routes/2133463966228357122/publish"） |
| R9-04 | Try it 必填参数校验与业务码错误态 | ✅ PASS | 4.6s | 空必填参数拦截（err="请先填写必填参数：id"，无请求发出）；非法 id 业务失败状态={"text":"HTTP 200 · 业务码 10102 · 参数 [id] 类型不匹配，需要类型: Long","cls":"api-status is-err"} |
| R9-05 | API 搜索与 SKILL 页回归 | ✅ PASS | 2.1s | API 搜索 publish 命中 9 条；SKILL 页标题与内容正常 |

## 复测发现（残留缺陷）

### R2-01（R9-02，P3，关联原缺陷 09-D-04）API 概述 Markdown 渲染残留 **：renderInline 粗体正则遇到含通配符的 inline code 失配

- **现象**：API 文档「文档说明与错误码」面板已改为 HTML 渲染（h3=2、li=5、code=20、strong=3），但 renderInline 使用 /\*\*([^*]+)\*\*/g 处理粗体；当粗体文本中包含 `/v1/**` 这类含星号的 inline code 时，正则被内部 ** 提前截断/终止，导致「管理端接口（/v1/**）」等粗体渲染失败且界面残留 ** 字符（innerText 中残留 ** ×2）。
- **期望**：粗体、行内代码与标题/列表全部正常渲染，界面不出现原始 Markdown 标记。
- **实际**：标题/列表/代码块已渲染，但粗体文本含 /v1/** 的行残留 ** 字面量（见截图）。
- **修复意见**：调整 renderInline：先识别行内代码占位并在粗体匹配时跳过代码片段，或用非贪婪且允许代码片段内含星号的解析（先替换 code -> 占位符，再处理 ** -> <strong>，最后还原 code）；补 renderGuideMarkdown 单测覆盖「**接口（`/v1/**`）**」用例。

![R2-01](evidence/09-developer-portal/R9-02-overview-markdown.png)

![R2-01](evidence/09-developer-portal/R9-02-fail-full.png)

## 截图证据（通过=关键图；失败=完整证据）

**R9-01 API 文档 trace-log 分组规范与鉴权标注（PASS）**

![R9-01](evidence/09-developer-portal/R9-01-trace-log-group.png)

**R9-02 文档说明 Markdown 渲染（FAIL）**

![R9-02](evidence/09-developer-portal/R9-02-overview-markdown.png)

![R9-02](evidence/09-developer-portal/R9-02-fail-full.png)

**R9-03 雪花 Long 示例保持字符串不丢精度（PASS）**

![R9-03](evidence/09-developer-portal/R9-03-long-id-precision.png)

**R9-04 Try it 必填参数校验与业务码错误态（PASS）**

![R9-04](evidence/09-developer-portal/R9-04-required-param-validation.png)

**R9-05 API 搜索与 SKILL 页回归（PASS）**

![R9-05](evidence/09-developer-portal/R9-05-search-filter.png)

## 环境与说明

- R9-02 为 09-D-04 的部分修复：Markdown 已渲染，粗体正则对含 /v1/** 的行内代码失配。
