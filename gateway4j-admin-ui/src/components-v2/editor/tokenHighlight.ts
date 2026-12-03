/**
 * S21-F6：编辑器共享 token-only 语法高亮（FcYamlEditor / FcCodeEditor 共用）。
 *
 * 背景：`basicSetup` 自带的 defaultHighlightStyle 是浅色固定色（string / number / bool /
 * keyword 各档字面色），dark 主题下 axe color-contrast serious——FcCodeEditor 真实
 * fc-theme-provider dark 启动态实测 JSON 值 1.19~2.08:1（serious ×5，zh/en 同）；
 * FcYamlEditor 侧同病（S21-F5 已修，dark YAML 键 1.39~1.5:1）。本工具把 S21-F5 的
 * inline ydeHighlight 泛化成共用工厂，两编辑器同药。具体固定色值见本目录
 * __tests__/tokenHighlight.test.ts 头注。
 *
 * 用法：在 extensions 数组里**后置** `syntaxHighlighting(createTokenHighlightStyle())`
 * （排在 basicSetup / 语言包之后）——syntaxHighlighting 后装者胜，浅色默认被整组覆盖。
 *
 * 颜色契约：一律三级文字令牌 var(--app-text / -secondary / -tertiary)，深浅主题随
 * data-theme 零代码翻转；令牌对编辑器底（--app-bg-card）与 activeLine 染底的对比度由
 * styles/themes.contrast.test.ts 的钉测试把守（light/dark 均 ≥4.5，S17-U3 / S21-F5 钉值）。
 * 本文件零字面色（tokenHighlight.test.ts fs 钉）。
 */
import { HighlightStyle } from '@codemirror/language'
import { tags as lezerTags } from '@lezer/highlight'

export function createTokenHighlightStyle(): HighlightStyle {
  return HighlightStyle.define([
    // 键 / 标题 → 正文墨色（JSON PropertyName、YAML 键同档）
    { tag: [lezerTags.propertyName, lezerTags.heading], color: 'var(--app-text)' },
    // 字符串 → 次级文字（S17-U3 加档钉值，两主题均 ≥4.5，钉在 themes.contrast.test.ts）
    { tag: [lezerTags.string, lezerTags.special(lezerTags.string)], color: 'var(--app-text-secondary)' },
    // 数字 / 布尔 / null / 原子 / 关键字 → 正文墨色
    {
      tag: [
        lezerTags.number,
        lezerTags.bool,
        lezerTags.null,
        lezerTags.atom,
        lezerTags.keyword
      ],
      color: 'var(--app-text)'
    },
    // 注释 / 元数据 → 三级文字（caption 档，S21-F3 收口值）
    { tag: [lezerTags.comment, lezerTags.meta], color: 'var(--app-text-tertiary)' }
  ])
}
