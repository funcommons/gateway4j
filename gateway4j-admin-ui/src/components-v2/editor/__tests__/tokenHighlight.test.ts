/**
 * S21-F6：编辑器共享 token-only 语法高亮 createTokenHighlightStyle 契约。
 *
 * 背景（S21-F6 RED 证据，Playwright axe 实测插件编辑器真实 fc-theme-provider dark 启动态）：
 * basicSetup 的 defaultHighlightStyle 是浅色固定色（JSON 值 string #a11→#aa1111 2.08:1、
 * bool #219→#221199 1.19:1、null/keyword #708→#770088 1.59:1）→ dark 下 color-contrast
 * serious ×5（zh/en 同）。FcYamlEditor 侧 S21-F5 已用同一手法修复（inline ydeHighlight）。
 * 本票抽共用：token-only HighlightStyle（后置 syntaxHighlighting 覆盖浅色默认），
 * 颜色一律 var(--app-*)——深浅主题随 data-theme 零代码翻转，对比度由令牌钉测试把守
 * （styles/themes.contrast.test.ts：secondary/tertiary 档 light/dark 均 ≥4.5）。
 * 消费方：FcYamlEditor.vue / FcCodeEditor.vue（源码引用钉死在本文件，防回退 inline/删除）。
 */
import { describe, it, expect } from 'vitest'
import fs from 'node:fs'
import path from 'node:path'
import { createTokenHighlightStyle } from '../tokenHighlight'

function readSrc(rel: string): string {
  return fs.readFileSync(path.resolve(__dirname, rel), 'utf-8')
}

describe('S21-F6 — createTokenHighlightStyle（共享 token-only 语法高亮）', () => {
  it('返回 HighlightStyle，每条 color 都是三级文字令牌（零字面色）', () => {
    const style = createTokenHighlightStyle()
    const specs = (style as unknown as { specs: ReadonlyArray<{ tag: unknown; color?: string }> }).specs
    expect(Array.isArray(specs), 'HighlightStyle.specs 缺失').toBe(true)
    expect(specs.length, '至少覆盖 propertyName/string/number/bool/null/keyword/comment 等条目').toBeGreaterThanOrEqual(3)
    for (const spec of specs) {
      expect(spec.color, `高亮色必须是令牌：${String(spec.color)}`).toMatch(/^var\(--app-text(-secondary|-tertiary)?\)$/)
    }
  })

  it('两个编辑器都挂了共享高亮（源码引用钉死）', () => {
    expect(readSrc('../FcYamlEditor.vue')).toMatch(/createTokenHighlightStyle\(\)/)
    expect(readSrc('../FcCodeEditor.vue')).toMatch(/createTokenHighlightStyle\(\)/)
  })

  it('工具自身零字面色（hex / rgb / hsl）', () => {
    const src = readSrc('../tokenHighlight.ts')
    expect(src).not.toMatch(/#[0-9a-fA-F]{3,8}\b/)
    expect(src).not.toMatch(/rgba?\(\s*\d/)
    expect(src).not.toMatch(/hsla?\(\s*\d/)
  })
})
