/**
 * S24-U3b 修复 1 的钉：vue-i18n 编译错误「Empty placeholder」根治。
 *
 * 背景：文案里的字面 `{}`（如 placeCfgHint「留空 {} = 全用定义配置」）被 vue-i18n
 * message compiler 当成空插值占位，t() 时往 console.error 打
 * 「Message compilation error: Empty placeholder」（实播 chn-placecfg-dialog 打开时被抓到）。
 * 修法 = vue-i18n 字面量插值转义 `{'{}'}`（渲染为 `{}`）。
 *
 * 两层钉：
 * 1. 已知含字面 `{}` 的 key —— t() 不得产生编译错误，且渲染结果必须含字面 `{}`；
 * 2. 全树清扫（zh-CN / en-US 全部叶子 key 逐个 t()）—— 任何 key 都不得产生
 *    message 编译错误（新增文案再犯即红；编译错误走 console.error，非 warn）。
 */
import { describe, it, expect, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import zhCN from './zh-CN'
import enUS from './en-US'

// 已知（或曾经）含字面 {} 的 key：修过一次就钉住，回退（有人改回裸 {}）即红
const LITERAL_KEYS = ['v2.chain.placeCfgHint', 'v2.edit.bindingConfigHint']
const LOCALES = ['zh-CN', 'en-US'] as const

function flattenLeaves(obj: unknown, prefix = ''): string[] {
  if (typeof obj !== 'object' || obj === null) return []
  const out: string[] = []
  for (const [k, v] of Object.entries(obj as Record<string, unknown>)) {
    const dot = prefix ? `${prefix}.${k}` : k
    if (typeof v === 'object' && v !== null) out.push(...flattenLeaves(v, dot))
    else out.push(dot)
  }
  return out
}

// 实例类型取自本文件工厂（schema 类型化实例与 vue-i18n 泛型默认不兼容，勿写 ReturnType<typeof createI18n>）
function makeI18n() {
  return createI18n({
    legacy: false,
    locale: 'zh-CN',
    fallbackLocale: 'en-US',
    messages: { 'zh-CN': zhCN, 'en-US': enUS }
  })
}

type TestI18n = ReturnType<typeof makeI18n>

function setLocale(i18n: TestI18n, locale: string) {
  ;(i18n.global.locale as unknown as { value: string }).value = locale
}

/** 逐 key 调 t()，收集落在 console.error 上的 message 编译错误（vue-i18n 编译错误通道） */
function collectCompileErrors(i18n: TestI18n, keys: string[], locale: string): string[] {
  const errors: string[] = []
  const spy = vi.spyOn(console, 'error').mockImplementation(() => {})
  setLocale(i18n, locale)
  for (const key of keys) {
    spy.mockClear()
    i18n.global.t(key)
    if (spy.mock.calls.length > 0) errors.push(`${locale} :: ${key}`)
  }
  spy.mockRestore()
  return errors
}

describe('S24-U3b — i18n 字面 {}：Empty placeholder 编译错误根治钉', () => {
  it.each(LITERAL_KEYS)('%s：t() 无编译错误（zh/en 两语）且渲染出字面 {}', (key) => {
    const i18n = makeI18n()
    for (const locale of LOCALES) {
      expect(collectCompileErrors(i18n, [key], locale), `${locale} 的 ${key} 不得产生 message 编译错误`).toEqual([])
      setLocale(i18n, locale)
      expect(String(i18n.global.t(key)), `${locale} 的 ${key} 渲染结果须含字面 {}`).toContain('{}')
    }
  })

  it('全树清扫：zh-CN / en-US 所有叶子 key t() 都不产生 message 编译错误（新增文案再犯即红）', () => {
    const i18n = makeI18n()
    const offenders = [
      ...collectCompileErrors(i18n, flattenLeaves(zhCN), 'zh-CN'),
      ...collectCompileErrors(i18n, flattenLeaves(enUS), 'en-US')
    ]
    expect(offenders, `以下 key 的文案触发 vue-i18n 编译错误（字面 {} 需转义为 {'{}'}）：${offenders.join('; ')}`).toEqual([])
  })
})
