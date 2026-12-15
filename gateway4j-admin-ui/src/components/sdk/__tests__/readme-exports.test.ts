/**
 * README ↔ SDK 导出面一致性守卫.
 *
 * 背景: README 曾长期记录一个已删除的组件 (FcTable), 宿主照文档写代码直接 import 失败.
 * 本测试只校验「文档里真实引用到的名字」必须能从 SDK barrel 导出:
 *   1. `import { A, B } from '@/components/sdk'` / `'@/components/sdk/<dir>'` 里的名字
 *   2. 模板里的 `<FcXxx>` 组件标签
 *
 * 刻意不扫全文的 `Fc*` 字样: 文档里还有「FcTable 已删除」这类说明, 以及
 * 「如何给新组件写测试」里的占位示例 (FcNew), 扫全文会误报.
 *
 * 用 import.meta.glob(?raw) 读文件, 不引 node:fs — tsconfig.app 只带 vite/client 类型.
 */
import { describe, it, expect } from 'vitest'

const readme = import.meta.glob('../README.md', { query: '?raw', import: 'default', eager: true })['../README.md'] as string
const barrels = import.meta.glob('../*/index.ts', { query: '?raw', import: 'default', eager: true }) as Record<string, string>

/** 收集各子目录 barrel (index.ts) 显式导出的名字. */
function collectBarrelExports(): Set<string> {
  const names = new Set<string>()
  for (const src of Object.values(barrels)) {
    // export { default as FcButton } from './FcButton.vue' / export type { NavItem } from '...'
    for (const m of src.matchAll(/export\s+(?:type\s+)?\{([^}]*)\}/g)) {
      for (const part of m[1]!.split(',')) {
        const name = part.trim().split(/\s+as\s+/).pop()!.replace(/^type\s+/, '').trim()
        if (name) names.add(name)
      }
    }
  }
  return names
}

/** 收集 README 里真实引用到的 SDK 名字 (import 列表 + 组件标签). */
function collectReadmeReferences(src: string): Set<string> {
  const refs = new Set<string>()
  for (const m of src.matchAll(/import\s+(?:type\s+)?\{([^}]*)\}\s+from\s+'@\/components\/sdk(?:\/[\w-]+)?'/g)) {
    for (const part of m[1]!.split(',')) {
      const name = part.trim().split(/\s+as\s+/)[0]!.replace(/^type\s+/, '').trim()
      if (name) refs.add(name)
    }
  }
  for (const m of src.matchAll(/<(Fc[A-Z]\w*)/g)) refs.add(m[1]!)
  return refs
}

describe('README 与 SDK 导出面一致', () => {
  const exported = collectBarrelExports()
  const referenced = collectReadmeReferences(readme)

  it('README 引用到的名字都能从 SDK barrel 导出', () => {
    const missing = [...referenced].filter((n) => !exported.has(n)).sort()
    expect(missing, `README 引用了未导出的名字: ${missing.join(', ')}`).toEqual([])
  })

  it('扫描到足够多的引用 (防止 glob / 正则失效导致空跑)', () => {
    expect(referenced.size).toBeGreaterThan(20)
    expect(exported.size).toBeGreaterThan(50)
  })
})
