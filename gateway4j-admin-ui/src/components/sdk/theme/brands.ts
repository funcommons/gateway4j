// sdk/theme/brands.ts
// Brand UI metadata (label/accent/desc). Token 仍由 brands/_*.scss 提供.
// FcThemeSwitcher 用这个数据渲染 brand swatch grid.

export interface BrandMeta {
  id: string
  label: string
  desc: string
  accent: string
}

export const BRANDS: BrandMeta[] = [
  { id: 'ldx2',     label: 'AIGC',     accent: '#ff6b00', desc: 'Apple-inspired 大圆角 + 橙色主调' },
  { id: 'apple',    label: 'Apple',     accent: '#007aff', desc: 'Apple HIG 风格, 系统蓝色' },
  { id: 'google',  label: 'Google',   accent: '#6750a4', desc: 'Material Design 紫色' },
  { id: 'mchuan',  label: '名传无线',  accent: 'linear-gradient(120deg, #5a47f5 0%, #a347e9 52%, #ff315f 100%)', desc: 'AI 原生通信云 · 紫红渐变 + 深紫工作区' },
  { id: 'manyun',  label: 'Teal',     accent: '#2E8B57', desc: '海洋青绿, KPI 三档色' },
  { id: 'acme',    label: 'Acme',     accent: '#0070e0', desc: 'Acme Blue 工程化基调' },
  { id: 'microsoft', label: 'Microsoft', accent: '#0078d4', desc: 'Fluent Design 微软蓝' },
  { id: 'vonnex',  label: 'Vonnex',   accent: '#00a86b', desc: 'Vonnex 绿色, glass 效果' },
]

/**
 * SDK 兜底默认 brand (唯一真相源).
 *
 * FcThemeProvider.defaultBrand / FcThemeSwitcher 无 context 时的 fallback 都读这里,
 * 宿主换默认品牌只需改这一处 (或直接传 initialBrand), 不必再 fork 组件与测试.
 */
export const DEFAULT_BRAND = 'ldx2'

export type ThemeMode = 'light' | 'dark'

export interface ThemeMeta {
  id: ThemeMode
  label: string
  bg: string
  fg: string
}

export const THEMES: ThemeMeta[] = [
  { id: 'light', label: 'Light', bg: '#ffffff', fg: '#1f1f1f' },
  { id: 'dark',  label: 'Dark',  bg: '#1a1a1a', fg: '#e8e8e8' },
]

export function getBrand(id: string): BrandMeta | undefined {
  return BRANDS.find((b) => b.id === id)
}

export function isValidBrand(id: string): boolean {
  return BRANDS.some((b) => b.id === id)
}
