# ADR-011：启动密钥 fail-fast——EnvironmentPostProcessor 级拒启

## 状态

已采纳（2026-12-03，S19-B1；契约 §16.2。B1 补的独立校验开关已裁决并已在代码树实现（`StartupSecretGuard` 三态开关），落地 commit 待补——契约 §16.2 回填时标注「mvn 线进行中」）

## 背景

S19 代码调研发现：gateway-boot yml 硬编码 DB 密码 / open-api secret / shadow-token，admin-boot 有 env 占位但默认值是开发口令，且**无任何启动期校验**——出厂弱口令会原样上生产。候选方案：

1. 文档提醒：不设防
2. 启动后 bean 级校验（ApplicationRunner / @PostConstruct）：晚于连库 / 连 Redis / 监听端口，泄密已发生
3. EnvironmentPostProcessor 级拒启：环境装配阶段拦截，早于一切资源连接
4. EPP + 独立校验开关：同 3，但校验与否与路由环境标识解耦

## 决策

采用方案 4（`StartupSecretGuard`，gateway4j-engine）：

- 实现 `EnvironmentPostProcessor`，经 `META-INF/spring.factories` 注册（engine jar 在两个 boot 的 classpath 上，Boot 合并所有 jar 的 spring.factories，无需组件扫描）
- `getOrder()` = `LOWEST_PRECEDENCE`：晚于 `ConfigDataEnvironmentPostProcessor`，读到的是占位符展开后的**最终值**；拒启发生在 `prepareEnvironment` 阶段——早于任何 bean 创建 / 连库 / 连 Redis / 监听端口
- 被检键与开发缺省字面量同一张常量表（`GATEWAY4J_DB_PASSWORD / _DB_USERNAME / _JWT_SECRET / _JWT_HASH_SALT / _OPEN_API_SECRET / _SHADOW_TOKEN`），缺省值与两侧 yml `${GATEWAY4J_*:…}` 占位同源，漂移由测试 `devDefaultsInTableMustMatchYmlPlaceholders` 直接解析两个 yml 钉住
- 判定口径：`gateway4j.env` 不属于宽松集合 {dev, default, local, test} 时严格——值等于开发缺省 = 没设 env，拒；非缺省但 <8 字符或落在常见弱值表 = 弱口令，拒（username 另有「等于 admin 即拒」）；留空 = 显式关闭，跳过不算违规；`import.signing-key` 为空只 WARN（可选功能，仅在管理面 JVM 提示）。拒启消息**只列 env 键名与指引、绝不回显值**
- **B1 补：独立三态开关** `gateway4j.security.startup-check`（env `GATEWAY4J_STARTUP_CHECK`）= `auto | strict | off`。原因：`gateway4j.env` 同时是数据面路由环境标识（`ConfigService.ENV_PROPERTY`，prod 值下网关只装载 environment=prod 的路由）——「想严格校验」不能被迫改路由环境。auto=原行为（env 出宽松集才严格）；strict=无条件严格（不用环境功能的生产部署推荐，deploy/.env.example 同口径注释）；off=显式逃生口。无法识别的取值按 auto 并 WARN
- EPP 阶段 logback 尚无 appender（`LoggingApplicationListener` order 晚于触发 EPP 的监听器，slf4j 静默丢弃）→ 结论行同时 System.out/err 直打

## 理由

- 校验时机必须早于密钥的第一次使用（连 DB / Redis 都算）；bean 级校验在时序上已经晚了
- 常量表与 yml 占位同源 + 防漂移测试，使「加了新密钥忘了进守卫」成为测试失败而非静默缺口
- env 键名承担双重职责是事实（数据面路由环境），用独立开关解耦两个关注点，而不是让两个语义互相绑架

## 后果

- **正面**：生产形态带开发缺省 / 弱口令**起不来**；本机开发与 E2E 零 env 照常跑（宽松集合放行 + INFO 一行）
- **负面**：新密钥要同时改 yml 占位与常量表（测试钉住）；`off` 是显式逃生口，排障后须记得撤
- **被否决**：方案 1 / 2（时序与设防不足）；`@Component` 扫描注册 EPP（Boot 不会调用扫描出来的实例，只会白造一个 bean）；拒启时回显违规值（守卫自身成为泄露面）；只按 `gateway4j.env` 判定（env 兼作路由环境标识，语义耦合）
- **实播证据**：契约 §16.2 S19-B1（`GATEWAY4J_ENV=prod` 下 admin 点名 6 键、gateway 点名 4 键，exit 1 零端口监听；零 env 正常 UP）；`StartupSecretGuard` javadoc；engine / gateway-boot / admin-boot 拒启与放行两态测试
