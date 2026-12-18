# 限流插件（rate-limiter）配置指南

> 适用插件 id：`rate-limiter` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `RateLimitPluginConfig` 为准（与管理台 configSchema 一致）

## 概述

对路由段或共享段流量按 **固定窗口计数** 限流：每个 `periodMs` 窗口内允许 `limit` 次请求，计数达标即拒绝并返回 HTTP `429`（无响应体）。`LOCAL` 模式在网关实例内存中计数（窗口起始配额全量可用，不跨窗口累计）；`DISTRIBUTED` 模式经 Redis `INCR` + `PEXPIRE` 跨实例统一计数（窗口自首个请求起算）。**不是「每秒匀速补充令牌 + 突发容量」的令牌桶模型**，平均速率约为 `limit / (periodMs / 1000)` 次/秒，窗口边界处存在瞬时双倍配额的固有特性。

## 配置项

| 字段 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `limit` | number | **是** | — | 单窗口内允许的请求次数；`<= 0` 或不配置时插件直接放行（不生效） |
| `periodMs` | number | 否 | `1000` | 计数窗口时长（毫秒） |
| `dimension` | string | 否 | `GLOBAL` | 计数维度：`IP`（客户端 IP，取连接远端地址，不读 `X-Forwarded-For`）/ `ROUTE`（请求路径值，非路由 id）/ `GLOBAL`（整个网关一个计数器） |
| `mode` | string | 否 | `LOCAL` | `LOCAL` 实例内存计数 / `DISTRIBUTED` Redis 跨实例统一计数 |
| `window` | string | — | — | 旧字段，仅兼容保留，**实现不读取**（请改用 `periodMs`） |

## 示例

```json
{
  "limit": 100,
  "periodMs": 1000,
  "dimension": "IP",
  "mode": "LOCAL"
}
```

跨实例统一限流（需要网关侧已配置 Redis）：

```json
{
  "limit": 1000,
  "periodMs": 60000,
  "dimension": "GLOBAL",
  "mode": "DISTRIBUTED"
}
```

## 注意事项

- `limit <= 0` 或未配置 = 直接放行，不产生任何限流。
- `dimension=ROUTE` 的计数键是**请求路径值**（不是路由 id）；`dimension=IP` 取连接远端地址，经过代理时所有请求会归到代理 IP——请勿依赖 `X-Forwarded-For`。
- `mode=DISTRIBUTED` 需要 Redis；Redis 连接异常按插件通用 `on_error` 语义处理（缺省 `open` = 放行继续，`close` = 短路 503）。
- 计数桶按「维度键 + `limit` + `periodMs`」隔离，不同配置的插件位置互不借桶；单实例桶池上限 64 个，超限逐出最旧（逐出的桶重建即满额重置）。
- 超限响应为 `429` 且无响应体，前端如需友好提示请自行处理。
