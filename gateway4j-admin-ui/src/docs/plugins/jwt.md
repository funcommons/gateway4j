# JWT 认证插件（jwt）配置指南

校验请求中的 JWT Token（支持 `Authorization: Bearer <token>` 或自定义 Header / Cookie），支持 `HS256` / `RS256` / `ES256`。

## 常用配置示例

```json
{
  "algorithm": "HS256",
  "secret": "your-32-char-secret-key",
  "headerName": "Authorization",
  "tokenPrefix": "Bearer "
}
```

> 提示：校验通过后可将 Claim 透传为上游请求头，再配合 `watermark` 插件通过 `#{#header['...']}` 渲染个性化水印。
