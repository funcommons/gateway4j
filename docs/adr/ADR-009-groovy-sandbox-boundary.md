# ADR-009：Groovy 插件沙箱边界——编译期双层裁判 + validate-groovy 同源

## 状态

已采纳（2026-12-03，S18-B1 + B1 补；契约 §16.1；沙箱选型承 ADR-003）

## 背景

Groovy 插件脚本由用户提交、运行于数据面引擎。Groovy 4 的动态性让编译期白名单有真实盲区：stock `SecureASTCustomizer` 不访问构造器体与字段初始化器（`class Evil { Evil() { "ls".execute() } }` 可绕过）、没有方法名白名单机制、GString / 变量形态的动态方法名可绕过静态检查、裸 `binding` 标识符直通 `Script#getBinding()` 暴露并放行整个变量表篡改。另外管理端 `validate-groovy` 此前是裸 `GroovyShell().parse` 纯语法检查——对反射逃逸样本回 `is_valid:true` 误报。候选方案：

1. 运行期 SecurityManager：Java 17 已弃用（JEP 411），无实用出路
2. 只靠 stock SecureASTCustomizer 白名单：构造器体 / 动态名 / binding 三个盲区实锤可逃逸
3. 编译期双层（SecureASTCustomizer + 自研 denylist customizer）+ 运行期墙钟超时 + validate-groovy 用同一套编译配置

## 决策

采用方案 3（`GroovySandbox` + `SandboxGuardCustomizer`）：

- **第一层 SecureASTCustomizer**：import 白名单 + `indirectImportCheckEnabled`（每个被使用的类——含所有构造目标——必须可 import，`new File` / `new URL` / `Runtime.getRuntime()` 编译期即败）+ 禁 package 定义 + 禁动态属性 / 方法分发
- **第二层 SandboxGuardCustomizer 补盲区**：危险方法名 denylist（`execute / forName / getRuntime / exit / newInstance / invokeMethod / evaluate / …`）；GString / 变量动态方法与属性名拒绝；**未声明 binding 门**——裸 `binding` 标识符拒绝（脚本自己的 `def binding = …` 局部变量不受影响）；`execute` 限定 plugin-SDK 接收者（`chain.execute` 合法、`"ls".execute` 拒绝）；构造器体与字段初始化器纳入检查
- 脚本强制落在 `gw4j.sandbox` 包（code source 命名 `gw4j/sandbox/<name>.groovy`），自身类可被 star-import 白名单而不开任何真实包
- 运行期：`TimeoutGuardedPlugin` 墙钟超时兜底；`println / print` 拒绝（数据面不写 stdout）；反射与 binding / classloader 访问器（`getBinding / getSystemClassLoader / getContextClassLoader`）入 denylist
- **validate-groovy 与引擎同一裁判**：改用 `GroovySandbox.secureCompilerConfiguration()` 编译不执行，响应带 `violations[]`——管理端预检的「合法」与引擎装载的「可跑」不再有两套标准

## 理由

- 逃逸样本在**编译期** fail-closed 优于运行期拦截：恶意脚本根本注册不进引擎（检查点 1 实播：反射逃逸插件编译期拒绝、良性插件正常注册）
- 沙箱配置只此一份（`secureCompilerConfiguration`），装载与校验共用——预检误报从机制上不可能再发生

## 后果

- **正面**：S18-B1 边界测试把 `System.exit / new File / Socket / Runtime.exec / Class.forName / 反射 / Thread / 脚本引擎 / binding` 全部钉死在编译期或执行期被拒；查出的 4 处逃逸在沙箱修、不在测试里绕
- **负面**：denylist 是黑名单式补丁，Groovy 新动态形态可能再出盲区——新逃逸样本应先加边界测试再修沙箱；`execute` 接收者判定是例外规则，脚本作者需知悉
- **被否决**：方案 1（JEP 411 弃用，Java 17 无 SecurityManager 出路）；方案 2（三盲区实锤）；继续裸 parse 校验（逃逸样本 `is_valid:true` 误报实播）
- **实播证据**：契约 §16.1 S18-B1（边界测试 + 4 处修复）、检查点 1（逃逸插件编译期 fail-closed）、B1 补（validate-groovy 走沙箱、逃逸样本 `is_valid:false`）；`GroovySandbox` / `SandboxGuardCustomizer` javadoc
