/**
 * S17-U3 D-10 / S-12-T：dark 主题「次级文字」档 WCAG 对比度验收（脚本计算，≥4.5:1）。
 *
 * 背景（第四轮巡检 D-10 / S-12）：dark 下实时事件行次级信息（.event-meta →
 * --app-text-tertiary）与「上游可达」KPI 标签（.kpi-lb → --app-text-secondary）对比度
 * 偏弱。用户裁决：dark 令牌次级文字整体加一档，light 不动；验收 = 脚本算 WCAG ≥4.5:1。
 *
 * 本测试解析 themes.scss 的 [data-theme="dark"] 与 [data-theme="orange-black"] 两个深色
 * 主题块，取实际渲染色对（次级文字 vs 卡片底/页面底——即两个样本的真实背景）计算对比度。
 * 数值改动即红：次级/三级文字档被调暗回旧值时会立刻失败，防止「融合」回归。
 */
import { describe, it, expect } from 'vitest'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'

/** sRGB hex → WCAG 相对亮度 */
function luminance(hex: string): number {
  const m = hex.trim().replace('#', '')
  if (!/^[0-9a-fA-F]{6}$/.test(m)) throw new Error(`非 6 位 hex：${hex}`)
  const channels = [0, 2, 4].map((i) => parseInt(m.slice(i, i + 2), 16) / 255).map((v) =>
    v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4)
  )
  return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
}

/** WCAG 对比度（1~21） */
function contrast(a: string, b: string): number {
  const la = luminance(a)
  const lb = luminance(b)
  const [hi, lo] = la >= lb ? [la, lb] : [lb, la]
  return (hi + 0.05) / (lo + 0.05)
}

/** 从 themes.scss 提取某个 [data-theme="…"] 块内的自定义属性值（含 hex 之外的行原样保留） */
function themeBlock(src: string, theme: string): string {
  const start = src.indexOf(`[data-theme="${theme}"]`)
  expect(start, `themes.scss 缺少 [data-theme="${theme}"] 块`).toBeGreaterThan(-1)
  const open = src.indexOf('{', start)
  let depth = 1
  let i = open + 1
  while (depth > 0 && i < src.length) {
    if (src[i] === '{') depth += 1
    if (src[i] === '}') depth -= 1
    i += 1
  }
  return src.slice(open + 1, i - 1)
}

function varOf(block: string, name: string): string {
  const m = block.match(new RegExp(`--${name}\\s*:\\s*(#[0-9a-fA-F]{6})\\s*;`))
  expect(m, `块内缺少 --${name}（或值不是 6 位 hex）`).toBeTruthy()
  return m![1]
}

const THEMES = [
  { name: 'dark', label: 'dark' },
  { name: 'orange-black', label: 'orange-black' }
] as const

/** 「次级文字」档令牌（两档都要 ≥4.5） */
const TEXT_TIERS = ['app-text-secondary', 'app-text-tertiary'] as const
/** 实际渲染背景（样本：Overview 实时事件行 / KPI 卡都落在卡片底；页底作对照一并钉） */
const BACKDROPS = ['app-bg-card', 'app-bg-page'] as const

const src = readFileSync(resolve(__dirname, 'themes.scss'), 'utf8')

describe.each(THEMES)('S17-U3 D-10 — $label 深色主题次级文字对比度', ({ name }) => {
  const block = themeBlock(src, name)

  it.each(TEXT_TIERS)('--%s 对卡片底/页面底均 ≥ 4.5:1（WCAG）', (tier) => {
    const fg = varOf(block, tier)
    for (const backdrop of BACKDROPS) {
      const bg = varOf(block, backdrop)
      const ratio = contrast(fg, bg)
      expect(ratio, `${fg} vs ${bg} = ${ratio.toFixed(2)}:1，低于 4.5:1`).toBeGreaterThanOrEqual(4.5)
    }
  })

  /** S17-U3 数值钉（改动勿回退）：加档前 tertiary 对卡底仅 5.2:1（仍过 4.5 地板但体感弱），
   *  本票把次级/三级两档整体提亮一档；这里钉死加档后的取值，防止被悄悄调回旧值。 */
  const PINNED: Record<string, Record<string, string>> = {
    dark: { 'app-text-secondary': '#b3b6bd', 'app-text-tertiary': '#a3a7af' },
    'orange-black': { 'app-text-secondary': '#b4b4bd', 'app-text-tertiary': '#a4a4ac' }
  }

  it('次级/三级文字档 = S17-U3 加档后的钉值（勿回退）', () => {
    for (const [tier, hex] of Object.entries(PINNED[name] ?? {})) {
      expect(varOf(block, tier), `${name} --${tier} 被改动（S17-U3 钉值 ${hex}）`).toBe(hex)
    }
  })

  it('light 令牌不在 themes.scss 深色块内被改动（浅色层维持原值，本票只动深色）', () => {
    // 浅色层在 SDK 品牌主题（components/theme），themes.scss 只覆盖深色覆盖层——
    // 防呆：确认本文件没有出现非深色主题块的浅色次级文字改写痕迹（无 :root 块即可）
    expect(src).not.toMatch(/^:root\s*\{/)
  })
})
