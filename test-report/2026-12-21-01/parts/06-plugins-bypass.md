# 业务线 06：插件管理与旁路规则（plugins-bypass）

- 完成时间：2026-12-21T06:01:21.714Z
- 汇总：14 例 · PASS 12 · FAIL 2 · BLOCKED 0

## 用例结果

| 用例 | 名称 | 结果 | 说明 |
|---|---|---|---|
| L6-01 | 插件列表页加载 | ✅ PASS | 9 行（与 DB active=9 一致，id 集合与基线一致）；7 列：名称/标识/类型/阶段/位置/状态/操作；行操作按状态区分（ENABLED 无删除钮，DISABLED 有启用+删除）；无 console error。分页区: 共 9 条 20条/页 1 前往 页 |
| L6-02 | 视图切换（表格 ⇄ 分组） | ✅ PASS | 表格→分组：1 组（plg-group-BUILTIN count=9）9 张卡片与表格 9 行 id 完全一致；按钮文案 分组视图⇄表格视图；再点切回表格 9 行、7 列齐全。 |
| L6-03 | 筛选器（keyword/type/status/placement 及组合清空） | ❌ FAIL | 筛选选项（实测）：type=全部/内置/JAR 包/Groovy/分组；status=全部/已启用/已停用/已卸载；placement=全部/在共享段/有路由段/未放置。单筛（keyword/type/status/placement）均正确；异常 1：已生效的 keyword 在随后点击 type/status/placement 筛选时被丢弃（请求不带 keyword，UI 输入框仍显示 wa… |
| L6-04 | 新建插件表单（渲染/必填校验/类型切换） | ✅ PASS | 新建态渲染齐全（默认类型 GROOVY）；空提交出现 ped-err-plugin_name/id（0 写请求）；名称 'a' 触发 2-50 位提示；类型切换 4 态区块/tab 正确（内置无专属区、JAR dropzone、分组选成员、Groovy 脚本区）。 |
| L6-05 | 创建测试 Groovy 插件 reg21_plg_01 | ✅ PASS | 类型 GROOVY + 名称/标识 reg21_plg_01 + LEGIT_SCRIPT；ped-groovy-validate → 脚本校验通过；保存 toast「插件已保存」→ 跳回列表 10 行；DB gw_plugin id=2134891530173747201 GROOVY/DISABLED，gw_plugin_groovy 落脚本（len=630, md5=7c710f168b5a… |
| L6-06 | 配置表单 ⇄ JSON 切换与非法 JSON 校验 | ✅ PASS | 自定义 GROOVY 插件无内置 schema：仅 JSON 编辑器（ped-config-no-schema 提示）；非法 JSON {'broken': → cde-error「1 第 1 行 JSON 解析失败」；保存被拦 ped-err-config「配置必须是合法的 JSON」、0 PATCH、DB config 保持 {}；恢复 {} 正常。内置 -21 只读验证表单⇄JSON：默认表… |
| L6-07 | 测试插件启停切换 | ✅ PASS | 启用：POST /v1/plugins/2134891530173747201/enable → toast 插件已启用、行已启用、DB ENABLED；停用：确认框「停用后插件立即从链路摘除，确认停用该插件？」取消 → 0 写请求保持 ENABLED；再次确认 → toast 插件已停用、行已停用、DB DISABLED。 |
| L6-08 | 共享段绑定（scp-panel / scp-add 选择器 / 位置配置弹窗 / 移除） | ❌ FAIL | 共享段弹窗正常：scp-panel 7 张种子卡（1,2,3,4,5,6,9）、scp-add 选择器列出 30 个内置目录项；但选择器数据源仅 listBuiltinTypes()，搜索 reg21_plg_01 为空（"暂无可添加的内置插件"），无法把自定义 GROOVY 插件加入共享段（加/移除流程均无法执行）。位置配置弹窗（种子 metrics 绑定 9）渲染正常、取消 0 写请求。bin… |
| L6-09 | BypassRulesEditor 基础（展开/加规则/条件编辑交互） | ✅ PASS | bypass-rules-editor 默认折叠（无规则无测试条）；展开→添加放行规则（默认 放行规则 1 / * / AND / URL 前缀空值，测试条出现）；条件类型切 HEADER 请求头出现键名输入、操作符 存在 隐藏值输入、切回 等于 恢复、键 X-Reg21/值 yes 写入 JSON；AND⇄OR 切换生效；删除条件 2 后 JSON = {name: reg21_自定义放行, U… |
| L6-10 | Bypass 四个模板（static/health/intranet/internalHeader） | ✅ PASS | 依次添加 4 模板（追加到规则 1..4）：static=放行静态资源/AND/URL EXT(.js,.css,.png,.jpg,.jpeg,.gif,.svg,.ico,.woff,.woff2,.map)；health=放行健康检查/OR/URL PREFIX /actuator/health + EXACT /healthz；intranet=放行内网网段/AND/CLIENT_IP C… |
| L6-11 | Bypass live tester（命中/未命中） | ✅ PASS | 对 5 条规则实测：GET /reg21-bypass/demo → 已放行·命中「reg21_自定义放行」(rule0 命中)；GET /assets/app.js → 命中「放行静态资源」；GET /actuator/health/live → 命中「放行健康检查」；POST /healthz（方法切换 POST）→ 命中「放行健康检查」；GET /reg21-no-match → 未放行·将… |
| L6-12 | Bypass 规则保存与回显（重进/刷新） | ✅ PASS | 保存含 5 条 bypassRules 的配置 → toast 插件已保存；DB config.bypassRules=5 且与 UI JSON 完全一致；保存后重拉回显 5 条（展开、放行:5）；退出重进一致；整页刷新正常且 5 条一致。 |
| L6-13 | 内置插件 -21 只读查看与已删 id 加载错误态 | ✅ PASS | 内置 -21 只读加载完整：安全水印插件/watermark/内置（禁用改）、位置「1 条路由」、阶段徽章 后置、配置表单 21 控件、配置指南入口、旁路编辑器折叠；零写请求。已删 id 2133041391103598594 → ped-load-error「插件加载失败 插件未找到」（code=10608），不渲染表单/保存钮。 |
| L6-14 | 配置指南抽屉（Markdown 渲染/切换/关闭） | ✅ PASS | ped-config-guide 打开抽屉「插件配置指南」；默认 watermark 指南渲染：h1=安全水印插件（watermark）配置指南，h2 5 个、表格 2、代码块 3、文本 3717 字符；切 rate-limiter tab 后 h1=限流插件（rate-limiter）配置指南；关闭钮/Esc 关闭成功；零写请求。 |

## 缺陷详情与修复意见

### D-01（P2，L6-08）共享段插件选择器仅列出内置目录，自定义（GROOVY 等）插件无法加入共享段

- **现象**：在拓扑 gateway 节点共享段面板（scp-panel）点击 scp-add 打开插件选择器时，列表与搜索仅来源于内置插件目录（listBuiltinTypes()，30 项），搜索刚创建的自定义 GROOVY 插件 reg21_plg_01 返回空态「暂无可添加的内置插件」；因此无法从 UI 把自定义插件加入共享段，后续位置配置/移除流程也无法执行。种子内置绑定渲染与取消无写入均正常。
- **期望**：共享段选择器应可选择已创建的全部启用插件（含 JAR/GROOVY 自定义插件），并完成绑定、位置配置与解绑。
- **实际**：选择器仅 30 个内置目录项；启动时自行创建的 GROOVY 插件 id=2134891530173747201 不可见、搜索为 0 行（见截图 L6-08-picker-no-custom.png）。
- **修复意见**：将共享段选择器的候选集改为「内置目录 ∪ gw_plugin 中已创建且启用、尚未绑定到共享段的自定义插件」；或在弹窗提供「内置插件 / 我的插件」切换与统一搜索；同时核查路由段 rpp-add 选择器是否有相同限制；补充自定义插件共享段绑定的 E2E 用例。

![D-01 L6-08-shared-dialog.png](evidence/06-plugins-bypass/L6-08-shared-dialog.png)

![D-01 L6-08-picker-no-custom.png](evidence/06-plugins-bypass/L6-08-picker-no-custom.png)

![D-01 L6-08-placecfg-dialog.png](evidence/06-plugins-bypass/L6-08-placecfg-dialog.png)

### D-02（P2，L6-03）插件列表组合筛选丢失 keyword 条件：输入框仍显示关键词但请求未携带，结果与界面不一致

- **现象**：先输入关键词 watermark 生效（1 行 -21），再点击位置「有路由段」时，请求仅为 page=1&page_size=20&placement=ROUTE，keyword 被丢弃，返回 3 行；但 UI 关键词输入框仍保留 watermark，用户看到的筛选条件与结果不一致（先选 placement 再输入 keyword 则正常）。
- **期望**：已生效 keyword 与其它筛选（type/status/placement）应按 AND 组合；任一条件变化请求都应携带全部当前条件。
- **实际**：keyword→placement 顺序下 keyword 从请求 query 消失，结果 3 行（-21,-20,-3），输入框仍显示 watermark（见 L6-03-combo-keyword-then-placement.png）。
- **修复意见**：统一筛选状态源（如 reactive filters 对象），所有筛选变更都从同一对象序列化 query；或在点击 placement/type/status 时不要重置 keyword 状态；补组合筛选方向的 E2E 用例（keyword 先行与后行）。

![D-02 L6-03-combo-keyword-then-placement.png](evidence/06-plugins-bypass/L6-03-combo-keyword-then-placement.png)

![D-02 L6-03-keyword-watermark.png](evidence/06-plugins-bypass/L6-03-keyword-watermark.png)

### D-03（P3，L6-03）状态筛选「已卸载」恒为空，选项语义与后端数据/接口不匹配

- **现象**：插件列表状态筛选项含「已卸载」，但选择后始终 0 行（空态）；当前项目其他状态为 ENABLED/DISABLED，软删记录未暴露为该筛选语义，界面未解释该选项来源或可查询条件。
- **期望**：「已卸载」筛选应能查出对应状态记录，或该选项不应出现/应给出与当前数据模型一致的说明。
- **实际**：选择「已卸载」返回 0 行（见 L6-03-status-uninstalled-empty.png），与可用状态枚举不一致。
- **修复意见**：与后端对齐状态字典：若存在 UNINSTALLED 状态则查询映射正确；否则移除该筛选项或改为「已删除（软删）」并明确是否展示软删记录；列表空态文案补充当前筛选说明。

![D-03 L6-03-status-uninstalled-empty.png](evidence/06-plugins-bypass/L6-03-status-uninstalled-empty.png)

## 关键通过证据（节选）

**L6-01 插件列表页加载**

![L6-01](evidence/06-plugins-bypass/L6-01-list-full.png)

**L6-05 创建测试 Groovy 插件 reg21_plg_01**

![L6-05](evidence/06-plugins-bypass/L6-05-filled.png)

**L6-10 Bypass 四个模板（static/health/intranet/internalHeader）**

![L6-10](evidence/06-plugins-bypass/L6-10-tpl-static.png)

**L6-11 Bypass live tester（命中/未命中）**

![L6-11](evidence/06-plugins-bypass/L6-11-hit-custom.png)

**L6-14 配置指南抽屉（Markdown 渲染/切换/关闭）**

![L6-14](evidence/06-plugins-bypass/L6-14-guide-drawer.png)

## 环境与清理

- 全程浏览器 UI 1 次登录；consoleErrors=1 / failedResponses=1 为创建插件保存瞬间触发写接口限流 429（10500 Too Many Requests），脚本已按 429 退避重试后成功；非产品缺陷。
- 共享段绑定未实际落库（自定义插件无法被选择器选中，属产品缺陷 D-01）；种子绑定 1-10,36,37 与种子插件配置均未修改。
- 清理：UI 删除测试插件 reg21_plg_01（2134891530173747201），产品保留 gw_plugin 与 gw_plugin_groovy 软删行各 1；DB 复核 routes active=15、plugins active=9（all=11）、bindings active=10（all=20）、conditions=12、route_version=0、layout route-topology v5 md5 未变。
