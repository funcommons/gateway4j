# ADR-006：导入包严格校验跟随全局 snake_case

## 状态

已采纳（2026-12-03，S18-B4；契约 §16.1）

## 背景

路由导入包（`RoutePackage` JSON）是用户可直接提交的配置载体，必须严格校验。首版严格解析器用裸 `new ObjectMapper()`——它是 camelCase，而平台导出走全局 **SNAKE_CASE**（framework4j-web 的 snake_case customizer 缺省开启）→ **平台自己的导出包过不了自己的预检**（10100 `Unrecognized field "route_name"`），前端预检同挂。同批还要防未知字段夹带、超大包、非法名称/路径/上游与超深嵌套，并配套可选的包完整性签名。候选方案：

1. 裸 `new ObjectMapper()` + `FAIL_ON_UNKNOWN_PROPERTIES`：命名策略与全局导出相反，自产自销都过不了
2. camelCase 解析器 + 逐字段 `@JsonProperty` 补映射：与全局命名策略漂移，新增字段必漏
3. Spring 全局 `ObjectMapper.copy()` 只收紧 `FAIL_ON_UNKNOWN_PROPERTIES`：命名策略与导出同源

## 决策

采用方案 3（`ImportPackageGuard`）：

- 注入 Spring 全局 `ObjectMapper`，`copy()` 后仅重新收紧 `FAIL_ON_UNKNOWN_PROPERTIES`（Boot 默认关闭）——解析命名策略与导出**同一来源**，从根上消除「自己导出的包自己预检不过」
- 结构护栏：体积 2MB 解析前拒；未知字段拒收；名称复用创建口径 `NAME_PATTERN`；路径 `^/\S+$`；上游 `^https?://\S+$`；嵌套深度 ≤5；总数 ≤200
- 可选 HMAC 签名头 `X-Package-Signature: sha256=<hex>`，对**原始 body** 计算；`gateway4j.import.signing-key` 配置即**强制**校验（缺头 / 错签 / 篡改 body 均 10100），未配置则 WARN-once 诚实降级
- 预检（`validateImport`）与导入（`importRoutes`）走同一守卫；前端预检与后端口径同源（前端不持有 HMAC 密钥、不签名，只展示服务端拒绝原话与指路）

## 理由

- 「导出 ⇄ 导入」是同一数据格式的两端，解析器必须继承导出方的命名策略；`copy()` 语义保证 Boot 对全局 mapper 的调整自动同步到导入侧
- 签名是可选能力而非硬门槛：密钥托管方式由用户定夺（契约 §16 用户三件亲手事之一），未配置时诚实降级比假安全好

## 后果

- **正面**：自产包往返必过；未知字段 / 超大包 / 非法路径在解析层拒收；受控环境可开启强制签名
- **负面**：全局 mapper 配置变化会传导到导入校验（已被「全局 mapper 序列化 → 守卫」往返测试 + 命名策略契约钉盯住）；浏览器不可能持有 HMAC 密钥，签名的强制形态只对 API 调用方有意义
- **被否决**：方案 1（实播 10100 `Unrecognized field "route_name"`，自相矛盾）；方案 2（字段级映射与全局策略漂移）；前端独立实现一份预检解析（口径分裂——实播前后端预检同挂即证明必须同源）
- **实播证据**：契约 §16.1 S18-B4 实播打回段（裸 mapper 翻车 → `copy()` 修复）；`ImportPackageGuard` javadoc；签名拒绝指路 `imp-signature-hint`（S18-U1）
