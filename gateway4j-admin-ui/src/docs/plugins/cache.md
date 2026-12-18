# 缓存插件（cache）配置指南

> 适用插件 id：`cache` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `CachePluginConfig` 为准（与管理台 configSchema 一致）

## 概述

缓存上游响应（本地内存或 Redis 分布式），降低后端服务压力。内置安全护栏：只缓存白名单内的请求方法与响应状态码；响应带 `Set-Cookie` 或 `Cache-Control` 含 `no-store` / `no-cache` / `private` 时不写缓存；缓存键携带凭据指纹（匿名请求共享条目，带凭据按凭据隔离）。**建议置于鉴权插件之后**，避免把鉴权前的响应误缓存给其他身份。

## 配置项

| 字段 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `ttlSeconds` | number | 否 | `300` | 缓存 TTL（秒） |
| `maxBodySize` | number | 否 | `1048576` | 可缓存响应体上限（字节，1 MiB），超限不缓存 |
| `mode` | string | 否 | `LOCAL` | `LOCAL` 本地内存 / `DISTRIBUTED` Redis 分布式（非 `DISTRIBUTED` 一律按本地处理） |
| `methods` | string[] | 否 | `["GET"]` | 允许缓存的请求方法，其余方法直接透传不查不存 |
| `statusCodes` | number[] | 否 | `[200]` | 允许写入缓存的响应状态码 |
| `keyHeaders` | string[] | 否 | `["Authorization", "Cookie"]` | 参与 cache key 的凭据头（有则参与、无则不计）；显式 `[]` 关闭身份隔离（所有调用者共享条目） |
| `respectCacheHeaders` | boolean | 否 | `true` | 响应带 `Set-Cookie` 或 `Cache-Control` 含 `no-store`/`no-cache`/`private` 时不写缓存 |
| `maxEntries` | number | 否 | `10000` | 本地模式条目上限（超出先清过期项，仍超则整体清空） |
| `cacheKeyTemplate` | string | — | — | **保留字段，当前版本未使用（不实现）**，配置不报错但无效果 |

## 示例

```json
{
  "ttlSeconds": 60,
  "mode": "LOCAL",
  "methods": ["GET"],
  "statusCodes": [200],
  "respectCacheHeaders": true
}
```

## 注意事项

- 建议把 `cache` 排在鉴权类插件（`dingtalk` / `jwt` / `security` / `basic-auth` 等）**之后**，凭据隔离（`keyHeaders`）才有意义。
- 默认 `keyHeaders=["Authorization","Cookie"]`：带凭据的请求按凭据指纹隔离条目，匿名请求共享；确知接口无身份差异时可显式 `[]` 提升命中率。
- 本地存储一份实例内存所有配置位置共享，`maxEntries` 按当前位置配置读取；条目键带配置哈希后缀，不同配置互不串用。

## 位置覆盖说明

在节点或共享段点击「配置」时，**只需填写要覆盖的键**（如仅填 `{"ttlSeconds": 30}`），未填写的键自动继承插件定义配置；留空 `{}` 表示全部使用定义配置。
