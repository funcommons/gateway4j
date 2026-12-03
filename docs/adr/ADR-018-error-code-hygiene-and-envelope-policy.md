# ADR-018：错误码卫生——106xx 领域码 / 10100 纯入参 / 不批量转信封

## 状态

已采纳（2026-12-03，S20-B1，`b977c25`；「不批量转信封」为主 agent 裁决；契约 §16.3）

## 背景

同码异义现场：`UserService` 用 `10601「路由未找到」` 报用户未找到、`10605「配置同步失败」` 被当万能码（用户名冲突 / 插件标识冲突 / 已发布不可改 / 快照不存在……）；导入包签名拒绝借 `10100` + message 带「签名」字样。信封现状盘点（`ApiResponseEnvelopeArchTest`）：93 端点 = 信封 16 / 刻意裸 12 / 待转 65。v1 事实契约是「成功 = 裸数据、业务拒绝 = 信封」，前端 `http.ts` 与全部视图按裸形态消费、回归套件多处断言裸形态。

## 决策

**错误码**：

- 既有 18 个码值一个不动（前端 / E2E / 契约已按现值消费）
- 新码按 106xx 空位分配：`IMPORT_PACKAGE_SIGNATURE_DENIED 10610`、`OUTBOUND_BLOCKED` 10100→**10611**、`USER_NOT_FOUND 10612`、`USERNAME_CONFLICT 10613`、`BINDING_NOT_FOUND 10614`、`SNAPSHOT_NOT_FOUND 10615`、`PUBLISHED_ROUTE_IMMUTABLE 10616`、`PLUGIN_IDENTITY_CONFLICT 10617`
- 纯入参校验（ids 为空 / JAR 为空 / 超大小 / 非 .jar）走 framework4j `ApiCode.PARAM_ERROR`（**10100**；命名勘误：framework4j v1.10.1 没有 `ApiCode.FORMAT_INVALID`，10100 的常量名是 `PARAM_ERROR`）；全局插件无需绑定 → `BUSINESS_RULE_ERROR`（10106）
- `OUTBOUND_BLOCKED` 统一 10611：B2 顺带把 `UpstreamPolicyGuard` 写路径从借 10100 迁齐，与回放 / 数据面同码
- 抛点迁移 10 处、单测断言 7 处、API_CONTRACT 对应章节同步；e2e 两套只改 4 行注释、无断言需动

**信封**：

- ArchUnit 钉住现状（只钉不改 wire）：controller 包 `@XxxMapping` 必须返回 `ApiResponse` / `ResponseEntity<ApiResponse<?>>`；例外走显式 allowlist（`类#方法` + 一行理由，陈旧条目 / 空理由即红）；反向验证嵌套裸返回必被咬住
- **新端点必须信封**；存量 65 个待转端点**裁决不批量转**

**防漂移**：错误码表由 `ErrorCodeTableTest` 生成（反射 `ErrorCode` 全部常量 + 正则扫主代码实际引用的 `ApiCode.*`），按码值升序写入 `API_CONTRACT.md` §2.5 的 `<!-- error-codes:begin/end -->` 块（数据面 5xxxx 行注明镜像 HTTP）；默认跑 = 比对（空白归一化），不一致即红，`-Dgateway4j.docgen=true` 重写。

## 理由

- 「值不动 + 新码入空位」是唯一不破坏现网消费方的迁移路径；同码异义的害处在排查（一个码要猜是哪类错），不在值本身
- 10100 回归「纯入参错」本位后，message 不再承担语义区分——按码分流由 10610 承接（前端 `ImportExport.isSignatureDenied` 加收 10610，S21-F7 落地，保留 10100 + 文案兼容分支应对旧 jar 混跑）
- 信封批量转换是前后端联动的 wire 变更：回归套件多处断言裸形态，一改全改；v1 收敛期内收益不抵风险
- 生成式错误码表把「文档 vs 代码」的漂移从人工校对变成测试红绿

## 后果

- **正面**：8 个高频误用场景各有专名码；签名拒绝可按码分流；错误码表防漂移
- **负面 / 遗留**（B1 未动的遗留同码异义清单，归 B4 后续票）：AuthService 登录失败仍 10605（候选 `CREDENTIAL_ERROR` 10203）；RouteService 条件不存在 / 「已发布路由不可删除」「被引用不可删」仍借 10601；PluginService / RouteTransferService / RouteEnvironmentDiffService / RouteCanvasApplyService / ImportSnapshotService「快照数据损坏」/ RouteVersionService / ConfigService / RouteBatchService / RouteScgService 仍借 10605 / 10601
- **转换另开批**：65 端点若要转信封，须前后端联动 + E2E 断言同步，单独立批（用户可否决）
- **实播证据**：契约 §16.3 B1 段（测试 1711/1711；旧码引用对照表以契约该段为准）
