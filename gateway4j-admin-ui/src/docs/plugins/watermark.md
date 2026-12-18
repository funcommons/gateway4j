# 安全水印插件（watermark）配置指南

> 适用插件 id：`watermark` ｜ 配置键以 `gateway4j-plugin-builtins` 的 `WatermarkPluginConfig` 为准（与管理台 configSchema 一致）

拦截 `text/html` 响应，在 `</body>` 前自动注入防删除、支持 iframe 协同的 Canvas 水印脚本（自动兼容 `Content-Encoding: gzip` 响应）。

## 核心字段

| 字段 | 类型 | 说明 | 默认值 |
|---|---|---|---|
| `enabled` | boolean | 是否启用 | `true` |
| `org` | string | 组织/系统名称（可在模板中用 `#{#org}` 引用） | `企业` |
| `textTemplate` | string | **主文案 SpEL 模板**（留空则沿用默认静态文案） | 空 |
| `subTextTemplate` | string | **副文案 SpEL 模板**（留空则沿用默认静态文案） | 空 |
| `color` | string | 水印文字颜色（支持 rgba） | `rgba(200, 128, 128, 0.10)` |
| `width` / `height` | number | 单个平铺画布宽高（px） | `360` / `180` |
| `fontSize` | number | 主文案字号（px，副文案为 0.8 倍） | `24` |
| `rotate` | number | 旋转角度（度） | `-20` |
| `maxBodyLength` | number | 注入体长度上限（字节），超过则原样透传不注入 | `1048576`（1 MiB） |
| `scriptUrl` | string | 自定义水印脚本 URL：显式配置时改为外链引导模式（`<script src>` 引入，不再注入内联脚本主体） | 空 |
| `sessionCookieName` | string | 会话 Cookie 名（脚本据此解析 JWT payload 个性化文案，缺省与钉钉认证插件对齐；实际优先读 `fu-gw-nick` 展示 Cookie，JWT 解析为回退路径） | `fu-gw-token` |
| `stripCsp` | boolean | 注入时是否移除 `Content-Security-Policy` 头 | `false` |
| `blindEnabled` | boolean | **启用隐藏暗水印**（小字 + 微色差肉眼不可见，机器通道增强可见） | `false` |
| `blindTemplate` | string | 暗水印文案 SpEL 模板（服务端求值，客户端不可篡改时间） | `#{#header['X-User'] ?: #clientIp} #{#now}` |
| `blindAlpha` | number | 暗水印透明度（`0.005 ~ 0.15`，默认 `0.015` 约 4 色阶，肉眼不可见且不丢失） | `0.015` |
| `blindColor` | string | 暗水印通道基色（默认 `#0000ff` 纯蓝：人眼最不敏感且深浅色背景均有色差） | `#0000ff` |
| `blindFontSize` | number | 暗水印小字号（px） | `11` |
| `blindWidth` / `blindHeight` | number | 暗水印密铺单元格尺寸（px，防局部裁切） | `180` / `80` |
| `blindRotate` | number | 暗水印旋转角度（小角度更利于 OCR） | `-10` |

## SpEL 变量与安全函数

模板采用 Spring 标准 **SpEL `#{...}`** 语法，运行在只读 `SimpleEvaluationContext` 中（禁用 `T(...)` 静态类与 `new` 构造器，安全防注入）。

### 可用变量

| 变量 | 说明 | 示例 |
|---|---|---|
| `#org` | 当前配置的 `org` 值 | `#{#org}` |
| `#header['名称']` | 请求头（大小写不敏感） | `#{#header['X-User-Nick']}` |
| `#cookie['名称']` | 请求 Cookie | `#{#cookie['session_id']}` |
| `#query['名称']` | URL 查询参数 | `#{#query['tenant']}` |
| `#clientIp` | 客户端 IP（优先 `X-Forwarded-For` / `X-Real-IP`） | `#{#clientIp}` |
| `#host` / `#path` | 请求域名 / 路径 | `#{#host}` |
| `#traceId` | 链路追踪 ID | `#{#traceId}` |
| `#date` / `#now` | 当前日期 `yyyy-MM-dd` / 时间 `yyyy-MM-dd HH:mm` | `#{#date}` |
| `#daysSince2000` | 自 `2000-01-01` 起的累计天数 | `#{#daysSince2000}` |

### 内置函数

- `#urlDecode(s)`：UTF-8 URL 解码（适用于含中文的 Header，如 `X-User-Nick`）
- `#maskName(s)`：姓名脱敏（`张三丰` → `张*丰`）
- `#maskMobile(s)`：手机号脱敏（`13812345678` → `138****5678`）
- `#crc16(s)`：2 位十六进制大写校验码（便于截图溯源校验）
- 空值兜底：直接使用 SpEL 原生 Elvis 运算符 `?:`，如 `#{#header['X-User-Nick'] ?: '访客'}`

## 配置示例

### 1. 与钉钉认证插件（dingtalk）配合（无需插件间硬编码依赖）

将 `dingtalk` 插件排在 `watermark` 之前，钉钉插件验签后会自动注入 `X-User` 与 `X-User-Nick` 请求头，水印插件直接按 SpEL 读取：

```json
{
  "org": "张大密",
  "textTemplate": "#{#org}内部数据 · #{#maskName(#urlDecode(#header['X-User-Nick'])) ?: '访客'}",
  "subTextTemplate": "#{#header['X-User'] ?: #clientIp} #{#date} #{#crc16(#header['X-User'] ?: '')}"
}
```

### 2. 无登录站点（按来源 IP + 时间打水印）

```json
{
  "org": "研发环境",
  "textTemplate": "#{#org} · #{#host}",
  "subTextTemplate": "#{#clientIp} #{#now}",
  "color": "rgba(180, 80, 80, 0.14)"
}
```

> 提示：若目标站点带严格的 `Content-Security-Policy` 导致内联脚本被拦截，可将 `stripCsp` 设为 `true`。

## 隐藏暗水印（微色差溯源）

开启 `blindEnabled: true` 后，网关会在明水印下方叠加一层独立的密铺微色差层（`#gw-blind-watermark`），同样受 `MutationObserver` 防删除保护：

- **肉眼不可见**：默认 `#0000ff` + `blindAlpha: 0.015`（8-bit 约 4 色阶），人眼对蓝通道敏感度最低，在白底与黑底页面上都几乎无法察觉。
- **离线显影还原**：直接用浏览器打开仓库内置的单文件工具 `tools/blind-watermark-extractor.html`（拖入或 `Cmd/Ctrl + V` 粘贴截图即可本地显影），或用 5 行 Python 脚本还原：

```python
from PIL import Image
img = Image.open("screenshot.png").convert("RGB")
out = Image.new("L", img.size)
out.putdata([max(0, 255 - abs(b - (r + g) // 2) * 50) for r, g, b in img.getdata()])
out.save("revealed.png")
```

## 注入边界与注意事项

- **仅注入 `text/html`** 且 `Content-Encoding` 为空 / `identity` / `gzip` 的响应；`br` / `deflate` / `zstd` 等其他压缩编码原样透传，不做注入（避免破坏压缩字节流）。
- **超限透传**：已声明 `Content-Length` 超过 `maxBodyLength` 的响应原样透传；gzip 响应解压后超限也透传原始 gzip 字节。非 HTML（含 SSE `text/event-stream`）同样透传。
- **`stripCsp` 仅作用于注入路径**：透传路径一律不动 `Content-Security-Policy` 头；`stripCsp=false`（缺省）时连注入路径也保留 CSP。
- gzip 注入成功后响应会移除 `Content-Encoding` / `Transfer-Encoding` 并按注入后的内容重算 `Content-Length`。
- 水印脚本身份来源优先读非 HttpOnly 的 `fu-gw-nick` 展示 Cookie（钉钉认证插件登录后下发，值已服务端预脱敏）；`sessionCookieName` 指向的会话 Cookie 为 HttpOnly 时浏览器侧读不到，JWT payload 解析仅作非 HttpOnly 部署的回退路径。

