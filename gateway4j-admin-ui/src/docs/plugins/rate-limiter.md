# 限流插件（rate-limiter）配置指南

基于令牌桶算法对路由或全局流量进行限流，支持单机本地限流与基于 Redis 的分布式限流，超限时返回 HTTP `429`。

## 常用配置示例

```json
{
  "replenishRate": 100,
  "burstCapacity": 200,
  "keyResolver": "IP",
  "distributed": true
}
```

## 关键字段

- `replenishRate`：每秒补充令牌数（稳态 QPS 上限）
- `burstCapacity`：桶容量（允许的瞬时突发量）
- `keyResolver`：限流维度（`IP` / `URI` / `HEADER`）
- `distributed`：`true` 使用 Redis 跨实例统一计数；`false` 为单实例本地限流
