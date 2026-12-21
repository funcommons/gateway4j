# 业务线 09：开发者门户（developer-portal：在线 API 文档 + SKILL）

- 完成时间：2026-12-21T07:42Z（本地 15:42）
- 汇总：10 例 · PASS 10 · FAIL 0 · BLOCKED 0
- 缺陷：D-01（P2，L9-10）、D-02（P3，L9-05）、D-03（P3，L9-10）、D-04（P3，L9-06）
- 清理：纯只读，仅在线调试发出 GET 请求；未改动任何路由/插件/绑定/条件/布局；终态 DB 与 baseline 一致：routes active 15 | plugins active 9 | bindings active 10 | conditions 12 | route_version 0 | import_snapshot 0 | layout route-topology v5 md5 `eb2563b3fa02ad7c96c4484c18d0528d`。

## 用例结果

| 用例 | 名称 | 结果 | 说明 |
|---|---|---|---|
| L9-01 | API 文档页加载 | ✅ PASS | `developer-api-docs` 渲染；标题「Gateway4j 管理面 API」、版本「1.0.0」、「86 个接口」；12 个分组计数之和 86 = 接口按钮 86（与 `/v1/api-docs` 操作数一致）；docTitle「在线 API 文档 · Gateway4j」；加载 ~0.9s；console/page error 0。 |
| L9-02 | 搜索过滤 | ✅ PASS | 关键词 `route`=51/51、`publish`=9/9、`diagnostic`=1/1，分组计数与接口列表逐项与按同一规则离线计算的期望一致；无匹配 `zzz_no_matching_endpoint_zzz` → 接口 0 个 + 空态「无匹配接口」；清空恢复 86。观察：无匹配时右侧详情仍保留此前选中的接口（未清空）。 |
| L9-03 | 接口选择与详情 | ✅ PASS | GET `/v1/routes`：方法/路径/摘要「查询路由树列表」、标签 路由管理+Bearer Token、请求参数 5 行（route_type/status/keyword/tag/environment）、无请求体区、返回说明与样例（200/401/413/500）。POST `/v1/routes/import/validate`：摘要「预检路由配置包」、请求参数 2 行（environment、X-Package-Signature）、`请求体（application/json） *` 含字段表与样例、返回说明与样例；切回 GET 无串数据、try 响应区随选择清空。观察：导入类 POST 请求体 schema 为纯 string、样例显示 `"string"`（信息量偏低）。 |
| L9-04 | Try it 只读成功 | ✅ PASS | 选 GET `/v1/routes` 清空 5 个示例调试值 → tryUrl `GET /v1/routes`；点 `api-docs-send` 仅发出 1 次 `GET /v1/routes`；展示「HTTP 200」+ 11ms + 响应 JSON（裸数组，8 个顶层节点/全部 15 条路由树形嵌套），与页面内真实 `GET /v1/routes` 响应逐字节等价（fullDeepEq=true）。 |
| L9-05 | Try it 校验/错误 | ✅ PASS | 选 GET `/v1/routes/{id}` 清空必填路径参数 `id` 后发送：无任何前端校验/toast，直接发出 `GET /v1/routes/id`；响应 `HTTP 200`（绿色 is-ok）+ 信封 `{"code":10102,"message":"参数 [id] 类型不匹配，需要类型: Long","success":false}`；填 `abc` 发出 `GET /v1/routes/abc` 同样返回 code 10102。全程请求均为 GET。→ D-02（P3，无前端校验 + 业务失败仍绿色 200）。 |
| L9-06 | 文档工具按钮 | ✅ PASS | 「文档说明与错误码」展开显示 663 字符说明、再点关闭（→D-04 原始 Markdown 未渲染）；「复制 OpenAPI URL」toast「已复制 OpenAPI 地址」且剪贴板=`http://localhost:9302/v1/api-docs`；「下载 openapi.json」捕获 `gateway4j-openapi.json`（323,772 字节、合法 JSON、与 `/v1/api-docs` 内容全等；paths=73 为唯一路径数、操作数 86 与页面接口数一致，10 个路径含多方法）；「刷新」重新拉取 `/v1/api-docs`（请求计数 2→3）并保持 86 接口。 |
| L9-07 | SKILL 页加载 | ✅ PASS | `developer-skill` 渲染；标题「AI Agent SKILL」+ 副标题、徽标 SKILL.md；正文含「Gateway4j 网关管理 Skill」及 1. 连接与鉴权 / 2. 四层拓扑模型 / 3. 常用操作 API / 4. 安全与变更规范 全部章节；3 个安装路径（Claude Code / Antigravity / Cursor）；按钮 预览/源码/复制 SKILL.md/下载 SKILL.md；docTitle「AI Agent SKILL · Gateway4j」；console error 0。 |
| L9-08 | SKILL 交互 | ✅ PASS | 预览/源码 tab 切换正确（`.sk-md` ↔ `.sk-raw`，内容不同，源码含 frontmatter）；`skill-copy` toast「已复制 SKILL.md 内容」，剪贴板 4051 字符与页面源码（`{{ADMIN_URL}}` 替换为当前 origin）完全一致；`skill-download` 捕获 `SKILL.md`（4051 字节，Markdown 以 `---`/`name: gateway4j` 开头），内容与页面源码、仓内 SKILL.md 渲染结果一致。 |
| L9-09 | 深链与导航 | ✅ PASS | 深链 `/v2/developer/skill`：高亮 SKILL + 父级「开发者」`is-active is-opened`、标题「AI Agent SKILL · Gateway4j」；侧栏点击「在线 API 文档」→ `/v2/developer/api-docs` 高亮正确、标题「在线 API 文档 · Gateway4j」；`/v2/developer` 重定向至 `/v2/developer/api-docs`；API 文档页整页 reload 后仍停留原页、86 接口正常、未被踢回登录页、无 alert。 |
| L9-10 | 接口分组完整性与边界 | ✅ PASS | 接口总数 86 = 分组计数之和 86，分组（12 组）名称/顺序/计数与 spec 计算完全一致；侧栏滚动到底 15.7ms、末组可见、DOM 1223 节点、加载 ~0.9s，性能合理。发现：3 个 trace-log 接口使用未声明 tag `trace-log-query-controller`、`/api/logs/*` 路径、无 summary（→D-01）；spec 声明「运行时链路日志」分组 0 接口不渲染（→D-01）；雪花 Long 示例 2133463966228357122 在页面显示为 2133463966228357000（→D-03）；2 个 deprecated 接口正常标注；4 个导入类接口请求体 schema 为纯 string。 |

## 缺陷详情与修复意见

### D-01（P2，L9-10）OpenAPI 文档混入 3 个未规范的 trace-log 接口（原始 controller 分组名、非 /v1 路径、无摘要、误标无需鉴权）

- **现象**：`/v1/api-docs` 中 `POST /api/logs/switch`、`GET /api/logs/trace/{traceId}`、`GET /api/logs/trace/{traceId}/export` 的 tag 为原始 controller 名 `trace-log-query-controller`（不在 spec `tags` 元数据中），页面末尾多出未本地化分组「trace-log-query-controller (3)」；spec 声明的「运行时链路日志」分组为 0 个接口、页面不渲染。3 个接口路径为 `/api/logs/*`（非 `/v1` 管理面前缀），缺 summary/description，页面标题退化为 operationId `openSwitch` / `queryLogs` / `exportLogs`；`POST /api/logs/switch` 因无 security 字段被标为「无需鉴权」。
- **期望**：归入「运行时链路日志」分组、具备中文 summary/description、路径位于 `/v1` 管理面前缀下（或内部端点不进入公开文档），鉴权标注正确。
- **实际**：可见 12 组 = 11 个声明组 + 未声明的 `trace-log-query-controller(3)`；「运行时链路日志」组消失；3 个操作名/描述为原始 operationId，`/api/logs/switch` 标「无需鉴权」。
- **修复意见**：为 TraceLogQueryController 补 `@Tag(name="运行时链路日志")`、`@Operation(summary, description)`、`@SecurityRequirement`（或整体 `@Hidden` 排除内部 `/api/logs` 端点）；若保留该路由，在 OpenAPI 定制器中统一改写 tag/路径前缀；清理 `tags` 元数据中零接口条目。

![D-01 trace-log 分组与详情](evidence/09-developer-portal/L9-10-trace-endpoint-detail.png)

![D-01 分组列表底部](evidence/09-developer-portal/L9-10-groups-bottom.png)

### D-02（P3，L9-05）在线调试无必填参数前端校验：空路径参数把占位符当字面量发出，业务码 10102 失败仍显示绿色 HTTP 200

- **现象**：`GET /v1/routes/{id}` 的必填路径参数 `id` 留空点「在线调试」，无拦截/提示，直接发出 `GET /v1/routes/id`；响应 `{"code":10102,"message":"参数 [id] 类型不匹配，需要类型: Long","success":false}`，但徽标为绿色 `HTTP 200`（`api-status is-ok`）。填 `abc` 同样发出 `GET /v1/routes/abc` 并显示绿色 HTTP 200。
- **期望**：必填参数为空时提示并阻止发送（或不把占位符 `id` 当真实值）；信封 `success=false` 时以失败样式/业务码标识。
- **实际**：无前端校验/toast，请求照发；绿色 200 徽标只反映 HTTP 层（概览已说明全异常 HTTP 200，以 code 区分成败，调试面板更应体现业务码）。
- **修复意见**：`sendTryRequest` 前校验 `required` 参数非空（尤其 `in=path`），为空时内联/toast 报错并中止；解析响应信封，`code!==0` 或 `success===false` 时状态徽标置失败色并展示业务码与 message。

![D-02 空参数发送前](evidence/09-developer-portal/L9-05-blank-param-before.png)

![D-02 空参数发送后（绿色 HTTP 200 + 业务码 10102）](evidence/09-developer-portal/L9-05-blank-param-after.png)

![D-02 非法参数 abc](evidence/09-developer-portal/L9-05-invalid-param-after.png)

### D-03（P3，L9-10）雪花 Long 主键示例用 JSON number 导致浏览器精度丢失（2133463966228357122 → 2133463966228357000）并预填进调试 URL

- **现象**：OpenAPI 原文 `GET /v1/routes/{id}` 参数 `"example":2133463966228357122`（>2^53-1），浏览器 `JSON.parse` 取整为 `2133463966228357000`；页面示例 chip、调试值占位符/默认值、返回字段示例 `id` 行与 tryUrl 均为 `2133463966228357000`（`GET /v1/routes/2133463966228357000`），与字段说明“雪花 ID，JSON 序列化为字符串”矛盾；L9-01 首屏默认接口 `PUT /v1/routes/{id}/plugins/{bindingId}` 的 `id` 同样被预填为 ...357000，直接点在线调试会请求错误 ID。
- **期望**：示例原样展示 `2133463966228357122`，调试 URL 使用真实 ID。
- **实际**：示例/占位符/默认调试 URL 均末位精度丢失为 `2133463966228357000`。
- **修复意见**：OpenAPI 中 Long 类型 `example` 改为字符串（`"example":"2133463966228357122"`）或用定制器把超过 2^53-1 的数字示例转字符串；前端按字符串渲染与填参。

![D-03 Long 示例精度丢失](evidence/09-developer-portal/L9-10-long-id-example.png)

### D-04（P3，L9-06）「文档说明与错误码」面板以纯文本 pre 显示原始 Markdown 标记

- **现象**：展开说明卡用 `<pre>{{ specDescription }}</pre>` 渲染，`### 鉴权说明`、`- **管理端接口（\`/v1/**\`）**` 等 Markdown 标记原样显示（663 字符），未渲染为标题/列表/加粗。
- **期望**：按 Markdown 渲染（或接口提供纯文本说明）。
- **实际**：原始 Markdown 文本平铺，可读性差。
- **修复意见**：复用 SkillDocs 的 `renderGuideMarkdown` 渲染 `specDescription` 并套用 `.sk-md` 样式；或后端 `info.description` 输出纯文本。

![D-04 文档说明原始 Markdown](evidence/09-developer-portal/L9-06-overview-open.png)

## 环境与备注

- 登录：每次运行均浏览器 UI 全新登录（admin/admin123），共 3 次（07:35:35Z 首轮、07:38:30Z 修正脚本断言后全量复跑、07:40:11Z 仅重跑 L9-01/L9-04），间隔 >90s，未触发限流/单会话互顶；Playwright 取自 `gateway4j-admin-ui/node_modules/@playwright/test`（headless chromium 1440x900，acceptDownloads）。
- L9-01 与 L9-04 首轮因测试脚本自身断言缺陷（读取未定义字段、误按信封对象断言）未通过，修正脚本后在新会话重跑通过（结果由 rerun2.json 合并），非产品缺陷。
- 整轮：console errors 0、page errors 0、HTTP≥4xx 0、非预期 requestfailed 0；在线调试只发只读 GET（`/v1/routes`、`/v1/routes/{id}`、`/v1/routes/id`、`/v1/routes/abc`），无任何写请求。
- 刷新 `/v2/developer/api-docs` 正常保持登录并重渲染 86 接口，本次未复现 auth boot 刷新竞态；复制 OpenAPI URL / SKILL 剪贴板均已实测校验；下载文件保存在 `/tmp/gw4j-regression-20261221/lines/09-developer-portal/`。
