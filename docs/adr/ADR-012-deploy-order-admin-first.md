# ADR-012：部署顺序硬约束——admin 先起（Flyway 只在 admin-boot）

## 状态

已采纳（2026-12-03，S19-B2/B3；契约 §16.2）

## 背景

19 个 Flyway 迁移只在 admin-boot（`gateway4j-admin-boot/src/main/resources/db/migration/`）；gateway-boot 的 flyway 依赖是 test scope（测试里跑 admin 的迁移），运行时不做迁移。网关启动期 `ConfigService.loadAllConfig()` 无 try/catch——空库 / 缺表必非零退出。实测 order-check：gateway 先于 admin 起时 `PSQLException: relation "gw_route" does not exist` → exit 1。更糟的是 compose `restart: unless-stopped` 会把崩溃重启成 running，掩盖退出码。候选方案：

1. gateway 也内嵌 Flyway：双迁移器竞态、迁移职责分裂
2. gateway 空库容错（延迟装载 / 降级空配置）：故障延后到流量，静默空网关
3. admin 先起写进编排 + 冒烟断言反例

## 决策

采用方案 3：

- 编排层写死：`deploy/docker-compose.yml` 中 gateway `depends_on: admin: {condition: service_healthy}`——admin healthcheck `/actuator/health`，start-period 180s 留给 Flyway 19 迁移（全新库实测 ~45s）
- 冒烟脚本 `scripts/deploy-smoke.sh` 断言部署顺序：`--mode=order-check` 用临时 override（gateway `restart: "no"`，先起 redis 并等 postgres healthy 再拉 gateway）复现反例——gateway 先起必须以明确错误退出（exit 1），而非静默空转或被 restart 掩盖
- 全量冒烟链：空库 → 起 admin（Flyway 19 迁移）→ 起 gateway → 示例路由通流量 → 登录 → 大盘点亮（进 CI 夜间 job）
- 顺序约束同步 `docs/RUNBOOK.md`（部署顺序硬约束一节）

## 理由

- 迁移权唯一化：schema 演进只有一个责任方，避免两实例对同一张表的迁移竞态
- gateway 的失败形态选「快速失败」而非「降级运行」：配置是网关的本体，空配置的网关比不启动更危险
- 编排依赖 + 冒烟反例双保险：人工部署顺序会错（order-check 就是为复现它存在的），文档约定不设防

## 后果

- **正面**：全新库一次 `compose up` 即可用（冒烟实播 admin healthy ~45s / gateway healthy / 流量通）；部署错误有确定性失败形态
- **负面**：admin 不可用时 gateway 无法滚动重启（依赖阻塞在 healthcheck）；`restart: unless-stopped` 的掩盖效应仍需冒烟脚本用 override 规避——运营上重启策略要审慎
- **被否决**：方案 1（双迁移器竞态）；方案 2（静默空网关）；只写 RUNBOOK 不进编排（实播证明顺序约束必须机器化）
- **实播证据**：契约 §16.2 B2/B3 + 读码纠正 5（`41d6aea` compose 冒烟首次实播：全量 EXIT=0；order-check EXIT=0，gateway 先起 → PSQLException → exit 1；附 Redisson `spring.data.redis.*` 缺口与六轮阻断修复实录）
