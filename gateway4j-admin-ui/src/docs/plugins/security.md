# 安全插件（security）配置指南

> 适用插件 id：`security` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `SecurityPluginConfig` 为准（与管理台 configSchema 一致）

## 概述

提供 IP 黑白名单与必需请求头校验：黑名单先判，白名单非空才启用；任一规则命中（黑名单命中 / 不在白名单 / 必需头缺失或不匹配）直接短路拦截并返回 HTTP `403`。

## 配置项

| 字段 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `ipBlacklist` | string[] | 否 | — | IP 黑名单，命中即 `403`；支持 `192.168.1.*` 前缀通配写法（`/*` 结尾） |
| `ipWhitelist` | string[] | 否 | — | IP 白名单；**非空才启用**，启用后不在名单内的 IP 一律 `403` |
| `requiredHeaders` | object | 否 | — | **Map<头名, 期望值>**：每个请求头的首个值必须与期望值**精确相等**（逐项 `equals`），缺失或不匹配即 `403` |

## 示例

```json
{
  "ipBlacklist": ["192.168.1.100", "10.0.0.*"],
  "ipWhitelist": [],
  "requiredHeaders": { "X-App-Id": "app-123" }
}
```

## 注意事项

- `requiredHeaders` 是 **Map（对象）**，不是数组——`["X-App-Id"]` 这类数组写法不符合 schema，也不会被反序列化生效。
- IP 匹配支持两种写法：完整 IP 精确相等，或以 `/*` 结尾的前缀通配（如 `10.0.0.*`）。
- 白名单与黑名单同时配置时黑名单先判；既不在白名单也不在黑名单且白名单非空 → 拦截。
- 客户端 IP 取连接远端地址（经代理场景会归到代理 IP），与限流插件 `dimension=IP` 同口径。
