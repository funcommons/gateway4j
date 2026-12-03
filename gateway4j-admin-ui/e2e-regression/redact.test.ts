/**
 * S18-E1 脱敏规则钉子测试（先于 redact.ts 实现，钉住规则表）。
 *
 * 为什么不用 vitest：vitest.workspace.ts 的两个 project include 都锚在 src/ 下的
 * *.test.ts（app）与 *.sdk.test.ts（sdk），不覆盖 e2e-regression/。
 * 本文件用 Node 自带 type-stripping 直跑（dev 环境实测 Node v26.13.1，23.6+ 默认开启）：
 *
 *   cd gateway4j-admin-ui && node e2e-regression/redact.test.ts
 *
 * 断言用 node:assert/strict：任一失败即抛错、进程非零退出；全绿打印断言计数。
 */
import { strict as assert } from 'node:assert'
import { redactSecrets } from './redact.ts'

// 合成 JWT：header.payload.signature 三段 base64url，前两段以 eyJ 开头（真实 JWT 形态）
const JWT_A =
  'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJhZG1pbiIsInJvbGUiOiJhZG0iLCJleHAiOjE3NjQ4MDB9.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c'
const JWT_B =
  'eyJhbGciOiJIUzUxMiJ9.eyJleHAiOjE3NjQ4MDAwMDAsImp0aSI6ImUyZTkifQ.7dO8F-9xQ0yZzA1bC2dE3fG4hI5jK6lM7nO8pQ9rS0tU'

let checks = 0
function ok(name: string, fn: () => void): void {
  fn()
  checks++
  console.log(`  ok ${name}`)
}

// ── ① 裸 JWT（三段 base64url）→ <redacted> ──
ok('裸 JWT 整段替换', () => {
  assert.equal(redactSecrets(JWT_A), '<redacted>')
})

// ── ② 查询串 ?token=<JWT> / &token=<JWT> → token=<redacted> ──
ok('?token= 查询串（SSE 主泄漏面）', () => {
  assert.equal(
    redactSecrets(`http://localhost:9301/v1/monitor/stream?token=${JWT_A}`),
    'http://localhost:9301/v1/monitor/stream?token=<redacted>'
  )
})
ok('&token= 串联查询串', () => {
  assert.equal(
    redactSecrets(`/v1/monitor/stream?lines=50&token=${JWT_B}&follow=1`),
    `/v1/monitor/stream?lines=50&token=<redacted>&follow=1`
  )
})

// ── ③ Authorization: Bearer <JWT> → Bearer <redacted> ──
ok('Bearer 头（标准大小写）', () => {
  assert.equal(redactSecrets(`Authorization: Bearer ${JWT_A}`), 'Authorization: Bearer <redacted>')
})
ok('Bearer 头（小写 bearer + 多空白）', () => {
  assert.equal(redactSecrets(`authorization:bearer   ${JWT_B}`), 'authorization:bearer   <redacted>')
})

// ── ④ JSON 字段 access_token / refresh_token → "<field>":"<redacted>" ──
ok('JSON access_token', () => {
  assert.equal(
    redactSecrets(`{"code":0,"data":{"access_token":"${JWT_A}","token_type":"bearer"}}`),
    '{"code":0,"data":{"access_token":"<redacted>","token_type":"bearer"}}'
  )
})
ok('JSON refresh_token', () => {
  assert.equal(
    redactSecrets(`{"refresh_token":"${JWT_B}"}`),
    '{"refresh_token":"<redacted>"}'
  )
})
ok('JSON id_token / token 字段一并覆盖', () => {
  assert.equal(
    redactSecrets(`{"id_token":"${JWT_A}","token":"${JWT_B}"}`),
    '{"id_token":"<redacted>","token":"<redacted>"}'
  )
})

// ── ⑤ 同一段文本里多个 token 全部替换 ──
ok('多种形态混排全部替换', () => {
  const input = [
    `Failed to load resource: 404 http://localhost:9301/v1/monitor/stream?token=${JWT_A}`,
    `GET http://localhost:9301/v1/monitor/stream?token=${JWT_B} :: net::ERR_ABORTED`,
    `headers: Authorization: Bearer ${JWT_A}`,
    `body: {"access_token":"${JWT_B}","refresh_token":"${JWT_A}"}`,
    `localStorage gw4j_token=${JWT_B}`,
  ].join('\n')
  const out = redactSecrets(input)
  assert.ok(!out.includes('eyJ'), '输出不得残留任何 JWT 片段（eyJ）')
  assert.equal((out.match(/<redacted>/g) ?? []).length, 6, '6 个 token 全部替换')
  assert.ok(out.includes('?token=<redacted>'), '查询串保留 key')
  assert.ok(out.includes('Bearer <redacted>'), 'Bearer 保留前缀')
  assert.ok(out.includes('"access_token":"<redacted>"'), 'JSON 字段保留引号形态')
})

// ── ⑥ 无 token 文本原样返回（不含 eyJ 的行必须逐字节不动）──
ok('无 token 文本原样返回', () => {
  const lines = [
    '200 GET /v1/routes :: 0.03s',
    '用例: 02-11 拓扑节点数与后端接口一致',
    'c3VwZXJzZWNyZXQ=（普通 base64）',
    'GW_REPORT_DIR=/tmp/x 中文 & 符号 ?token= 没有 token',
  ]
  for (const l of lines) assert.strictEqual(redactSecrets(l), l, `必须逐字节不变：${l}`)
})

// ── ⑦ 不误伤普通 base64：三段且前两段以 eyJ 开头才算 JWT ──
ok('普通 base64（含 eyJ 子串但无三段点分）不动', () => {
  const blob = 'QUJDeyJGYWtlUGF5bG9hZA'
  assert.strictEqual(redactSecrets(blob), blob)
})
ok('三段点分但首段不以 eyJ 开头不动', () => {
  const blob = 'QUJDREVG.eyJGYWtl.LmZha2U'
  assert.strictEqual(redactSecrets(blob), blob)
})
ok('JWT 前紧贴 base64 字符（mid-token）不截断替换', () => {
  const blob = 'QUJD' + JWT_A
  assert.strictEqual(redactSecrets(blob), blob, 'lookbehind 防止把内嵌 eyJ 的更长 base64 串从中间截断')
})
ok('两段式（缺签名段）不匹配', () => {
  const blob = 'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJh'
  assert.strictEqual(redactSecrets(blob), blob)
})

// ── ⑧ 幂等：已脱敏文本再过一遍不变 ──
ok('幂等（重复调用输出不变）', () => {
  const once = redactSecrets(`http://localhost:9301/v1/monitor/stream?token=${JWT_A} Bearer ${JWT_B}`)
  const twice = redactSecrets(once)
  assert.strictEqual(twice, once)
  assert.ok(!twice.includes('eyJ'))
})

console.log(`\n${checks} 项断言全部通过`)
