# 安全插件（security）配置指南

提供 IP 黑白名单与指定请求头校验，命中规则时直接短路拦截并返回 `403`。

## 常用配置示例

```json
{
  "ipBlacklist": ["192.168.1.100"],
  "ipWhitelist": [],
  "requiredHeaders": ["X-App-Id"]
}
```

> 提示：配置 `ipWhitelist` 后，仅白名单内的 IP 允许放行；未配置白名单时仅按 `ipBlacklist` 拦截。
