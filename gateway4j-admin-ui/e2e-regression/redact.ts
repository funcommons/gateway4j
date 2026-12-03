/**
 * S18-E1 E2E 证据脱敏 —— 纯函数、零依赖。
 *
 * 背景（S18-B6 gitleaks 全历史扫描 307 条命中的主根因）：e2e 证据 `<name>.log.txt`
 * 里记录的 console error / 失败请求把 SSE URL 的 `?token=<JWT>`（本机 dev admin 的
 * 2h TTL 访问令牌）带进了公开仓库（291 条命中 / 210 个文件）。本模块统一脱敏规则，
 * 供三处共用：
 *   1. helpers.ts writeEvidence()       —— 写证据前逐行过（主写入侧）
 *   2. global-teardown.ts 证据兜底清扫 —— 报告目录下所有 *.txt / *.json 就地重写
 *   3. redact.test.ts                   —— 规则钉子（node 直跑，vitest 不覆盖本目录）
 *
 * 规则表（详见测试）：
 *   模式                                   → 替换形态
 *   ?token=<JWT> / &token=<JWT>            → ?token=<redacted> / &token=<redacted>
 *   Bearer <JWT>（大小写不敏感）            → Bearer <redacted>
 *   "access_token":"<JWT>" 等 JSON 字段     → "<field>":"<redacted>"
 *   其余裸 JWT（三段 base64url）            → <redacted>
 *
 * JWT 识别：三段 base64url 且前两段以 `eyJ` 开头（JWT header/payload 是 `{"..."}`
 * 的 base64，首字节必然落成 eyJ）；第三段为签名，允许任意 base64url。
 * 前缀 lookbehind `(?<![A-Za-z0-9_-])` 防止把恰好内嵌 `eyJxxx.yyy.zzz` 的更长
 * base64 串从中间截断替换（误伤普通 base64）。
 * 幂等：替换产物 `<redacted>` 不含 eyJ，重复过一遍输出不变（teardown 兜底重写依赖此性质）。
 */

/** JWT 源码片段：三段 base64url，前两段以 eyJ 开头，带前缀边界防截断普通 base64 */
const JWT_SRC = '(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+'

/**
 * 把文本中的 JWT 凭证按规则表替换为占位符；不含 `eyJ` 的输入原样返回（同一引用）。
 */
export function redactSecrets(input: string): string {
  // 快路径：任何 JWT 的 header 段必然以 eyJ 开头，不含 eyJ 的行不可能命中任何规则。
  if (!input.includes('eyJ')) return input
  let out = input
  // ① 查询串 token=（SSE /v1/monitor/stream?token=… 的主泄漏面）
  out = out.replace(new RegExp('([?&]token=)' + JWT_SRC, 'g'), '$1<redacted>')
  // ② Authorization: Bearer <JWT>（[ \t] 不跨行，整文件清扫时不会吞掉换行）
  out = out.replace(new RegExp('(Bearer[ \\t]+)' + JWT_SRC, 'gi'), '$1<redacted>')
  // ③ JSON 字段（access_token / refresh_token / id_token / token，容忍冒号前后空白）
  out = out.replace(
    new RegExp('("(?:access_token|refresh_token|id_token|token)"\\s*:\\s*")' + JWT_SRC + '(")', 'g'),
    '$1<redacted>$2'
  )
  // ④ 兜底：其余裸 JWT（localStorage 值、错误堆栈、自定义拼接形态）
  out = out.replace(new RegExp(JWT_SRC, 'g'), '<redacted>')
  return out
}
