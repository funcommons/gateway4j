import { describe, it, expect } from 'vitest'
import zhCN from '../zh-CN'
import enUS from '../en-US'

/**
 * S21-F2 钉子：zh-CN 与 en-US 的 key 集合必须严格相等（双向、递归）。
 *
 * 与 locale-structure.test.ts 的关系：那边是「zh 有 en 必有」的单向存在性 +
 * 顶层段形状文档；这里补成严格的双向集合相等（多出的 key 也算失败），
 * 防止任一语言侧新增/删除 key 后另一侧漂移。key 名是标识符、不属于文案，
 * 因此 key 本身允许任何语言字符 —— 本钉只对 key 集合，不校验 value 语言
 * （en value 零 CJK 由既有约定 + S21-F2 扫描保障）。
 */

function flattenKeys(obj: unknown, prefix = ''): string[] {
  if (typeof obj !== 'object' || obj === null) return []
  const out: string[] = []
  for (const k of Object.keys(obj as Record<string, unknown>)) {
    const dot = prefix ? `${prefix}.${k}` : k
    const v = (obj as Record<string, unknown>)[k]
    if (typeof v === 'object' && v !== null && !Array.isArray(v)) {
      out.push(...flattenKeys(v, dot))
    } else {
      out.push(dot)
    }
  }
  return out
}

describe('S21-F2 — zh-CN ↔ en-US key 集合严格相等（递归）', () => {
  it('递归展开后 key 集合完全一致（zh − en = ∅ 且 en − zh = ∅）', () => {
    const zhKeys = new Set(flattenKeys(zhCN))
    const enKeys = new Set(flattenKeys(enUS))

    const onlyZh = [...zhKeys].filter((k) => !enKeys.has(k)).sort()
    const onlyEn = [...enKeys].filter((k) => !zhKeys.has(k)).sort()

    expect(
      { onlyZh, onlyEn },
      `key 集合漂移 —— zh-CN 独有: ${JSON.stringify(onlyZh)}; en-US 独有: ${JSON.stringify(onlyEn)}`,
    ).toEqual({ onlyZh: [], onlyEn: [] })
  })

  it('叶子值类型一致（两边同 key 都是字符串，不允许一边嵌套一边叶子）', () => {
    const zhKeys = flattenKeys(zhCN).sort()
    const enKeys = flattenKeys(enUS).sort()
    // 集合相等时序列一致；这里再钉「逐 key 叶子类型」防结构漂移
    expect(enKeys).toEqual(zhKeys)
    for (const k of zhKeys) {
      const zhLeaf = k.split('.').reduce<unknown>((acc, seg) => (acc == null ? undefined : (acc as Record<string, unknown>)[seg]), zhCN)
      const enLeaf = k.split('.').reduce<unknown>((acc, seg) => (acc == null ? undefined : (acc as Record<string, unknown>)[seg]), enUS)
      expect(typeof enLeaf, `key ${k} 两边类型不一致`).toBe(typeof zhLeaf)
    }
  })
})
