# JWT 认证插件（jwt）配置指南

> 适用插件 id：`jwt` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `JwtPluginConfig` 为准（与管理台 configSchema 一致）

## 概述

校验请求中的 JWT Token，支持 `HS256/384/512`、`RS256/384/512`、`ES256/384/512` 全系列算法。Token 只从**请求头**读取（`tokenHeader`，缺省 `Authorization`；缺省头下无值时回退读 `token` 头），值带 `Bearer ` 前缀会自动剥离。**不支持从 Cookie 提取**。校验失败、Token 缺失或密钥材料缺失均返回 HTTP `401`。

## 配置项

| 字段 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `secretKey` | string | HS 算法必填 | — | HMAC 共享密钥；RS/ES 算法下可选，作为验签私钥（验签本身只需公钥） |
| `publicKey` | string | RS/ES 算法必填 | — | Base64（X.509/SPKI 格式）公钥，`RS*` / `ES*` 算法必填 |
| `algorithm` | string | 否 | `HS256` | 签名算法；未配置或未知值回落 `HS256` |
| `tokenHeader` | string | 否 | `Authorization` | 读取 Token 的请求头名；仅当其为缺省值 `Authorization` 且无值时，额外回退读 `token` 头 |
| `converter` | array | 否 | — | Claim 透传规则列表，元素形如 `{ "jwtVal": "claim 路径", "headerVal": "上游请求头名" }` |

## 示例

HS256（对称密钥）：

```json
{
  "algorithm": "HS256",
  "secretKey": "your-32-char-secret-key",
  "tokenHeader": "Authorization"
}
```

RS256（非对称公钥验签）：

```json
{
  "algorithm": "RS256",
  "publicKey": "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8A..."
}
```

Claim 透传为上游请求头：

```json
{
  "algorithm": "HS256",
  "secretKey": "your-32-char-secret-key",
  "converter": [
    { "jwtVal": "sub", "headerVal": "X-User-Id" },
    { "jwtVal": "user.orgId", "headerVal": "X-Org-Id" }
  ]
}
```

## 注意事项

- HS 系列必须配 `secretKey`，RS/ES 系列必须配 `publicKey`，缺密钥材料直接 `401`（并输出 WARN 日志）。
- `converter[].jwtVal` 支持 `.` 点路径取嵌套 Claim（如 `user.orgId`）；透传的头会先按规则写入再放行。
- 配好 `converter` 后可配合 `watermark` 插件通过 `#{#header['...']}` 渲染个性化水印。
- Token 只认请求头，浏览器页面场景如需 Cookie 登录态请使用 `dingtalk` 认证插件（自签会话 Cookie + 双源校验）。
