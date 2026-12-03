/**
 * ensurePublished 契约钉子（S18-E2，钉住「发布只发一次、永不 offline、失败即抛」）。
 *
 * 为什么不用 vitest：vitest.workspace.ts 两个 project 都锚在 src/ 下，不覆盖 e2e-gateway/。
 * 本文件用 Node 自带 type-stripping 直跑（同 e2e-regression/redact.test.ts；Node 23.6+
 * 默认开启，dev 实测 v26.13.1）：
 *
 *   cd gateway4j-admin-ui && node e2e-gateway/publishHelper.test.ts
 *
 * 断言用 node:assert/strict：任一失败即抛错、进程非零退出；全绿打印断言计数。
 * 每个用例输入一段「GET 路由状态序列」（fake deps），并记录 publish/getRoute 调用次数。
 */
import { strict as assert } from 'node:assert'
import { ensurePublished, type PublishDeps, type RouteSnapshot } from './publishHelper.ts'

let checks = 0
function ok(name: string, fn: () => Promise<void> | void): Promise<void> {
  return Promise.resolve()
    .then(fn)
    .then(() => {
      checks++
      console.log(`  ok ${name}`)
    })
}

/** fake deps：getRoute 按序吐出 sequence（耗尽后停在最后一个），publish 只计数不改状态 */
function fakeDeps(sequence: Array<RouteSnapshot | null | undefined>) {
  let i = 0
  const calls = { getRoute: 0, publishRoute: 0, offlineAttempt: 0 }
  const deps: PublishDeps = {
    getRoute: async () => {
      calls.getRoute++
      const snap = sequence[Math.min(i, sequence.length - 1)]
      i++
      return snap
    },
    publishRoute: async () => {
      calls.publishRoute++
    },
  }
  return { deps, calls }
}

const PUBLISHED: RouteSnapshot = { status: 'PUBLISHED', config_version: 121 }
const DRAFT: RouteSnapshot = { status: 'DRAFT', config_version: 1 }
const OFFLINE: RouteSnapshot = { status: 'OFFLINE', config_version: 2 }

async function main(): Promise<void> {
  // ── ① DRAFT → 恰好 publish 一次、复核 PUBLISHED；publishCalls=1 ──
  await ok('DRAFT 起步：只调一次 publish 且复核通过', async () => {
    const { deps, calls } = fakeDeps([DRAFT, PUBLISHED])
    const r = await ensurePublished('r1', deps)
    assert.deepStrictEqual(r, { status: 'PUBLISHED', publishCalls: 1 }, '返回形状必须固定（不静默返回版本号）')
    assert.strictEqual(calls.publishRoute, 1, 'publish 恰好一次')
    assert.strictEqual(calls.getRoute, 2, 'publish 前后各 GET 一次（复核）')
  })

  // ── ② OFFLINE 起步 → 同样只 publish 一次（绝不 offline→publish 体操）──
  await ok('OFFLINE 起步：只调一次 publish，不进循环', async () => {
    const { deps, calls } = fakeDeps([OFFLINE, PUBLISHED])
    const r = await ensurePublished(42, deps)
    assert.strictEqual(r.publishCalls, 1)
    assert.strictEqual(calls.publishRoute, 1, '不得反复 publish')
    assert.strictEqual(calls.getRoute, 2)
  })

  // ── ③ PUBLISHED → 直接返回、零写 ──
  await ok('PUBLISHED 起步：直接返回，零写', async () => {
    const { deps, calls } = fakeDeps([PUBLISHED])
    const r = await ensurePublished('r3', deps)
    assert.deepStrictEqual(r, { status: 'PUBLISHED', publishCalls: 0 })
    assert.strictEqual(calls.publishRoute, 0, '已发布不得再写')
    assert.strictEqual(calls.getRoute, 1, '只 GET 一次')
  })

  // ── ④ 连续两次 ensurePublished（PUBLISHED）→ 第二次仍零写（幂等）──
  await ok('重复调用幂等：第二次仍零写', async () => {
    const { deps, calls } = fakeDeps([PUBLISHED])
    await ensurePublished('r4', deps)
    const r2 = await ensurePublished('r4', deps)
    assert.strictEqual(r2.publishCalls, 0)
    assert.strictEqual(calls.publishRoute, 0)
  })

  // ── ⑤ publish 后仍非 PUBLISHED → 抛错（不静默返回），且只发过一次 ──
  await ok('publish 后仍 DRAFT：抛错且不再第二次 publish', async () => {
    const { deps, calls } = fakeDeps([DRAFT, DRAFT])
    await assert.rejects(
      ensurePublished('r5', deps),
      (e: Error) => {
        assert.ok(e.message.includes('DRAFT'), `错误消息应携带观测状态，实际：${e.message}`)
        assert.ok(e.message.includes('publish 后仍未 PUBLISHED'), `错误消息应说明根因，实际：${e.message}`)
        return true
      },
    )
    assert.strictEqual(calls.publishRoute, 1, '失败路径也不得二次 publish')
    assert.strictEqual(calls.getRoute, 2)
  })

  // ── ⑥ publish 后 GET 失败（null）→ 抛错 ──
  await ok('publish 后复核 GET 失败：抛错', async () => {
    const { deps, calls } = fakeDeps([DRAFT, null])
    await assert.rejects(ensurePublished('r6', deps), /GET失败/)
    assert.strictEqual(calls.publishRoute, 1)
  })

  // ── ⑦ 初始 GET 失败 → 抛错且 publish 零调用 ──
  await ok('初始 GET 不到路由：抛错且零写', async () => {
    const { deps, calls } = fakeDeps([null])
    await assert.rejects(ensurePublished('r7', deps), /GET 不到/)
    assert.strictEqual(calls.publishRoute, 0, '路由都不存在，绝不能先发一枪')
  })

  // ── ⑧ getRoute 抛错（管理面 500 等）→ 原样向上抛，不吞 ──
  await ok('getRoute 抛错：原样向上传播', async () => {
    const deps: PublishDeps = {
      getRoute: async () => {
        throw new Error('admin 500')
      },
      publishRoute: async () => {
        throw new Error('publish 不应被调用')
      },
    }
    await assert.rejects(ensurePublished('r8', deps), /admin 500/)
  })

  // ── ⑨ publishRoute 抛错（发布被限流/校验拒）→ 原样向上抛 ──
  await ok('publishRoute 抛错：原样向上传播', async () => {
    const { deps } = fakeDeps([DRAFT])
    deps.publishRoute = async () => {
      throw new Error('publish 429')
    }
    await assert.rejects(ensurePublished('r9', deps), /publish 429/)
  })

  console.log(`\n${checks} 项断言全部通过`)
}

main().catch((e) => {
  console.error(`\nFAILED: ${e?.stack ?? e}`)
  process.exit(1)
})
