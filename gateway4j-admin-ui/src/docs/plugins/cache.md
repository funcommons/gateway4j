# 缓存插件（cache）配置指南

缓存上游响应（支持本地内存或 Redis 分布式），降低后端服务压力。

## 常用配置示例

```json
{
  "ttlSeconds": 60,
  "mode": "LOCAL",
  "methods": ["GET"],
  "statusCodes": [200],
  "respectCacheHeaders": true
}
```

## 位置覆盖说明

在节点或共享段点击「配置」时，**只需填写要覆盖的键**（如仅填 `{"ttlSeconds": 30}`），未填写的键自动继承插件定义配置；留空 `{}` 表示全部使用定义配置。
