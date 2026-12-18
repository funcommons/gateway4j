# 钉钉认证插件（dingtalk）配置指南

> 适用插件 id：`dingtalk` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `DingTalkPluginConfig` 为准（与管理台 configSchema 一致）

基于钉钉 OAuth2 SSO 保护网关后的任意内部系统（无需业务系统改代码）。未登录浏览器请求自动 302 跳转钉钉扫码/免登，登录成功后签发 HttpOnly 会话 JWT Cookie，并向下游请求头注入可信用户身份；API 请求未登录返回 HTTP `401` JSON。

> **空配置警告**：该插件定义行若无任何配置（`{}`），`enabled` 缺省为 `true` 且 `appKey` / `loginServer` 均为空，浏览器请求会异常 302 到钉钉登录——创建定义后请保持 DISABLED 直到配齐必填项再启用。

## 一、钉钉开放平台配置指南（前置步骤）

### 1. 创建企业内部应用并获取凭证
1. 登录 **钉钉开放平台**（`open-dev.dingtalk.com`）→ 顶部「**应用开发**」→「**企业内部应用**」→「**钉钉应用**」→ 点击「**创建应用**」。
2. 进入应用详情 →「**基础信息 → 凭证与基础信息**」，复制：
   - **Client ID（原 AppKey）** → 填入插件 `appKey`
   - **Client Secret（原 AppSecret）** → 填入插件 `appSecret`
3. 点击页面右上角头像 / 企业信息，复制 **CorpId**（如 `ding2d5be0dfe42281aa35c2f4657eb6378f`）→ 填入插件 `corpId`。

### 2. 配置回调域名（必须与 `loginServer` 一一对应）
进入应用详情 →「**开发配置 → 分享设置（或安全设置 / 登录与分享）**」→「**回调域名**」，填写与网关 `loginServer` 严格对应的固定回调地址：

| 场景 | 插件 `loginServer`（**必填**） | 钉钉开放平台回调地址 |
|---|---|---|
| 本地开发 | `http://localhost:9300` | `http://localhost:9300/_dingtalk/callback` |
| 测试环境 | `http://sso.t.example.com` | `http://sso.t.example.com/_dingtalk/callback` |
| 生产环境 | `https://sso.example.com` | `https://sso.example.com/_dingtalk/callback` |
| 自定义 `basePath=/oa` | `https://sso.example.com` | `https://sso.example.com/oa/_dingtalk/callback` |

> **关键说明**：`loginServer` 为必填项，需包含协议前缀（`http://` 或 `https://`），**不要带尾部 `/`**（端口是否使用非默认端口与解析无关）。钉钉后台只需配置这 **1 个** 固定回调地址，后续通过网关接入的其他所有业务域名均由 `loginServer` 统一中转免登，无需再去钉钉后台追加域名。

### 3. 开通接口权限
进入应用详情 →「**开发配置 → 权限管理**」→ 搜索并申请开通：
- **个人手机号信息**（`Contact.User.mobile`，可选，用于水印副文案展示）
- **通讯录个人信息读权限**（`Contact.User.Read`）

### 4. 发布应用版本
进入「**版本管理与发布**」→「**创建新版本**」并设置可用范围（全员或指定部门），保存并上线后即可扫码登录。

## 二、全量字段说明

| 字段 | 类型 | 必填 | 默认值 | 说明 |
|---|---|---|---|---|
| `enabled` | boolean | 否 | `true` | 是否启用本插件 |
| `corpId` | string | 建议填 | 空 | 企业 `CorpId`，填写后会校验登录用户是否属于本企业 |
| `appKey` | string | **是** | — | 钉钉应用 `AppKey`（Client ID） |
| `appSecret` | string | **是** | — | 钉钉应用 `AppSecret`（Client Secret） |
| `loginServer` | string | **是** | — | 网关对外回调基准地址（如 `https://gw.example.com`），钉钉授权后带 `?authCode=...&state=...` 回调至此 |
| `cookieName` | string | 否 | `fu-gw-token` | 会话 JWT Cookie 名称（HttpOnly） |
| `excludePaths` | string[] | 否 | `[]` | 免认证放行路径列表；**`startsWith` 前缀匹配**，不展开 `/public/**` 通配——写 `/public` 才能放行 `/public/x`（写 `/public/**` 只匹配字面前缀） |
| `excludeFileExt` | string[] | 否 | `[]` | 免认证放行的静态资源扩展名；按 `path.endsWith(ext)` 匹配，`png` 与 `.png` 均可 |
| `stateSecret` | string | 否 | 派生自 `appSecret` | OAuth2 `state` 防 CSRF 的 HMAC-SHA256 密钥（多实例无共享存储）；留空自动取 `SHA-256(appSecret)` |
| `stateTimeout` | number | 否 | `300` | 登录 `state` 有效期（秒），默认 5 分钟 |
| `jwtSecret` | string | 否 | 回落 `appSecret` | 网关自签会话 JWT（HS256）的密钥；**生产强烈建议独立配置 32 位以上随机串** |
| `tokenTimeout` | number | 否 | `43200` | 会话 JWT 有效期（秒），默认 12 小时 |
| `basePath` | string | 否 | 空 | 登出与 **SSO 控制端点**（`_dingtalk/login`、`local-login`、`callback`、`logout`）及回调 URL 的共同路径前缀；为空时使用 `/_dingtalk/*` 与 `/logout`，配 `/oa` 时为 `/oa/_dingtalk/login`、`/oa/logout` 等 |
| `logoutRedirect` | string | 否 | 空 | 登出后 302 跳转地址；留空则返回 `200` JSON |
| `apiBaseUrl` | string | 否 | `https://api.dingtalk.com` | 钉钉出站 API 域名前缀（内网代理或测试 Mock 时可覆盖） |
| `stripGatewayCookies` | boolean | 否 | `true` | 转发上游前自动剥离网关自身 Cookie（`fu-gw-token` / `fu-gw-nick`），防止不可信上游窃取登录态；业务 Cookie 正常保留 |

## 三、跨域名 SSO 流程与下游契约

1. **一次登录、全域名免登（配置 `loginServer` 后自动开启）**：
   - 同根域子域名（如 `a.example.com` / `b.example.com`）：Cookie 自动设置根域 `Domain=.example.com`，直接共享登录态；
   - 不同顶级域名（如 `app-a.foo.com` → `app-b.bar.com`）：未登录域自动 302 到 `{loginServer}/_dingtalk/login` → 中心已登则**免扫码**直接 302 回 `业务域/_dingtalk/local-login` 种本地 Cookie 并跳回原页面。
2. **防伪造注入请求头**：放行前先清除客户端自带的同名头，再写入可信头（不向上游透传明文手机号）：
   - `X-User`：钉钉用户 `unionId`
   - `X-User-Nick`：用户昵称
   - `X-User-Mobile`：**已脱敏**手机号（如 `138****1234`）
3. **展示 Cookie `fu-gw-nick`**：登录成功时随会话 Cookie 一并下发第二个**非 HttpOnly** 的展示 Cookie（值 = 服务端**预脱敏**的「昵称|手机号」整体 URLEncode，原始 PII 不进浏览器），供水印脚本 JS 读取渲染个性化文案；`stripGatewayCookies=true` 时该 Cookie 同样不会转发到上游。
4. **双源凭证校验**：同时支持 `Authorization: Bearer <token>` 与 Cookie（`cookieName`），适合页面和接口混用的系统。
5. **登出端点**：访问 `{basePath}/logout` 或 `{basePath}/_dingtalk/logout` 自动清除会话 Cookie（若配了 `logoutRedirect` 则 302 跳转）。
6. **直通规则**：`OPTIONS` 预检请求、`excludePaths`（前缀匹配）、`excludeFileExt` 自动免登放行。

## 四、配置样例

### 样例 1：最小可用配置（测试 / 快速接入）

```json
{
  "enabled": true,
  "corpId": "ding1234567890abcdef",
  "appKey": "dingxxxxxxxxxxxx",
  "appSecret": "your-dingtalk-app-secret",
  "loginServer": "http://localhost:9300"
}
```

### 样例 2：生产推荐配置（独立密钥 + 静态资源放行 + 登出跳转）

```json
{
  "enabled": true,
  "corpId": "ding1234567890abcdef",
  "appKey": "dingxxxxxxxxxxxx",
  "appSecret": "your-dingtalk-app-secret",
  "loginServer": "https://portal.example.com",
  "cookieName": "fu-gw-token",
  "excludePaths": ["/actuator/health", "/api/public", "/favicon.ico"],
  "excludeFileExt": ["css", "js", "png", "jpg", "svg", "woff2", "ico"],
  "stateSecret": "change-me-32-chars-random-state-key",
  "stateTimeout": 300,
  "jwtSecret": "change-me-32-chars-random-jwt-secret",
  "tokenTimeout": 43200,
  "basePath": "",
  "logoutRedirect": "https://portal.example.com/"
}
```

### 样例 3：与安全水印插件（watermark）联动

无需任何代码耦合，只需在插件链中将 **`dingtalk` 排在 `watermark` 上方**，然后在 `watermark` 插件中通过 SpEL 读取 `dingtalk` 注入的请求头即可：

```json
{
  "org": "研发中心",
  "textTemplate": "#{#org}内部数据 严禁外泄",
  "subTextTemplate": "#{#maskName(#urlDecode(#header['X-User-Nick'])) ?: '访客'} #{#header['X-User-Mobile'] ?: ''} #{#daysSince2000} #{#crc16((#maskName(#urlDecode(#header['X-User-Nick'])) ?: '') + ' ' + (#header['X-User-Mobile'] ?: '') + ' ' + #daysSince2000)}"
}
```

## 五、常见问题排查

- **扫码后回调报 `state` 校验失败**：检查钉钉开放平台配置的回调域名是否与 `loginServer` 完全一致（含协议 `http`/`https` 与端口）；多实例部署时确认所有节点 `stateSecret`（或 `appSecret`）一致。
- **登录后一直循环跳回钉钉**：检查当前访问域名与 `loginServer` 是否同源（跨域名会导致浏览器不携带 Cookie），以及系统时间是否偏差过大导致 JWT 立即过期。
- **静态资源加载触发 302**：把常见后缀（`css`/`js`/`png`/`svg`/`woff2`）加入 `excludeFileExt`。
