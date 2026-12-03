# ADR-020：配置水位语义——锚「最近一次成功同步检查」而非「最近装载」

## 状态

已采纳（2026-12-03，S19-B5 实播打回②，`6db7954`；契约 §16.2 打回②段）

## 背景

`gateway4j_config_sync_watermark_seconds` 初版锚「最近一次成功装载」（`ConfigLoadedEvent`）。实播发现空闲网关该值 112 → 472 单调增长：空闲 = 指纹无变化 = 永不 reload = 水位无限上涨，`GatewayConfigWatermarkStale`（>120s for 2m）常态误报。告警真正要抓的是「同步链路断了」，不是「很久没发布新配置」。

## 决策

- 语义改锚**「最近一次成功同步检查」**：`ConfigSyncService.checkVersion()` 只要取到指纹即刷新 `lastSuccessfulSyncCheckAtMs`；60s 轮询 / 推送处理 / 启动种子检查三条路径全部收敛到它
- **失败不刷新**：supplier 抛异常 / DB 不可达时不更新——这恰是告警要抓的形态（只有连续轮询失败水位才涨）
- `ConfigLoadedEvent`（真实装载）退为 **max 兜底**：水位取两者较大值，真实 reload 不会把水位拉低造成假绿
- gauge 描述文案与 javadoc、告警 yml / README 同步为「最近一次成功同步检查，>120s = 连续两次轮询未成功」

## 理由

- 水位要度量的健康量是「同步链路活性」（网关是否还在成功地完成同步检查），装载频率是业务量不是健康度
- max 兜底必要：只锚「成功检查」会让水位随每次成功回落；取 max 保证「要么最近检查成功、要么最近装载过」两者取新，装载本身也是链路活性的证据

## 后果

- **正面**：空闲网关水位每 60s 回落——实播 8 样本 38.4 → 8.4 → 38.4 → 8.5 → 38.5 → 8.5 → 38.5 → 8.6（最大 38.5s），容器内实例 25.4s；告警语义可执行、不再常态误报
- **解读口径**：告警 >120s = 连续两次 60s 轮询未成功（DB 不可达 / Redis 断 / gateway 假活），而非「配置太久没变」
- **部署附注（同 commit 打回①，容器日志目录三层修法）**：非 root 容器内 logback 建不了 `/app/logs` 时 Boot 把日志配置错误判致命 → admin exit 1 重启循环；修法三层 = Dockerfile `USER` 前预建并 chown + compose `tmpfs /app/logs` + xml 走标准 `logging.file.name`；**tmpfs 必须带 `size=64m,uid=10001,gid=10001,mode=0750`**（与 Dockerfile useradd/groupadd 对齐）——不带属主的 tmpfs 内核默认 root:root 0755，运行时盖掉镜像里 chown 过的目录后仍 Permission denied；契约钉 `LogbackContractPinTest` / `DeployAssetsContractPinTest` 防漂移
- **实播证据**：契约 §16.2 打回①②段、`git show 6db7954`；同 commit 顺手项：`ConfigPushSubscriber.destroy` 先 `stop()` 再 `destroy()`（销毁顺序竞态 WARN）
