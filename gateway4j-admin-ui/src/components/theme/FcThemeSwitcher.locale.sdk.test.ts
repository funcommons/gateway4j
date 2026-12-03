/**
 * S21-F8 R5-1 钉：FcThemeSwitcher 文案语言跟随 vue-i18n locale（运行行切换即翻）。
 *
 * 旧实现（FcThemeSwitcher.vue locale computed）读 document.documentElement.lang 决定
 * 内置 zh/en 文案，而 index.html 硬编码 lang="zh-CN"、全仓无写入点 → 切 en 后
 * trigger 仍「外观」、弹层（主题配色/浅色/深色/品牌/恢复默认 + 8 条品牌文案）整板中文。
 *
 * 修法契约：
 *  ① 组件跟随 vue-i18n locale（computed，切 locale 即翻，不在挂载期读一次定死）；
 *  ② src/i18n.ts 在 locale 变更（含装载首次的 immediate）时把
 *     document.documentElement.lang 同步为当前 locale —— 兼修正浏览器翻译 /
 *     无障碍朗读的语言提示。
 *
 * （弹层整板英文的端到端形态由 Playwright 复现脚本 /tmp/s21-f8/ 钉；本文件钉组件级
 *   响应式 + html lang 跟随两颗单测钉。）
 */
import { describe, it, expect } from 'vitest'
import { nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { mountFc } from '../__tests__/helpers/mount'
import FcThemeSwitcher from './FcThemeSwitcher.vue'
import { i18n as appI18n } from '@/i18n'

function makeI18n(locale: string) {
  return createI18n({
    legacy: false,
    locale,
    fallbackLocale: 'zh-CN',
    messages: {},
    missingWarn: false,
    fallbackWarn: false
  })
}

describe('S21-F8 R5-1 — FcThemeSwitcher 文案跟随 vue-i18n locale', () => {
  it("locale=en-US → trigger 是 'Appearance'（旧实现读 html lang 恒 zh → '外观'）", () => {
    const w = mountFc(FcThemeSwitcher, {
      props: { variant: 'popover' },
      global: { plugins: [makeI18n('en-US')] },
      attachTo: document.body
    })
    expect(w.find('.fc-theme-switcher--trigger').text()).toContain('Appearance')
    expect(w.text()).not.toContain('外观')
    w.unmount()
  })

  it('运行行切换 zh-CN → en-US → zh-CN：文案即时翻（非挂载期读一次定死）', async () => {
    const i18n = makeI18n('zh-CN')
    const w = mountFc(FcThemeSwitcher, {
      props: { variant: 'popover' },
      global: { plugins: [i18n] },
      attachTo: document.body
    })
    expect(w.find('.fc-theme-switcher--trigger').text()).toContain('外观')
    i18n.global.locale.value = 'en-US'
    await nextTick()
    expect(w.find('.fc-theme-switcher--trigger').text()).toContain('Appearance')
    i18n.global.locale.value = 'zh-CN'
    await nextTick()
    expect(w.find('.fc-theme-switcher--trigger').text()).toContain('外观')
    w.unmount()
  })
})

describe('S21-F8 R5-1 — html lang 随全局 locale 同步（src/i18n.ts watcher）', () => {
  it('切 locale → document.documentElement.lang 跟随；切回复原', async () => {
    const initial = String(appI18n.global.locale.value)
    appI18n.global.locale.value = 'en-US'
    await nextTick()
    expect(document.documentElement.lang).toBe('en-US')
    appI18n.global.locale.value = 'zh-CN'
    await nextTick()
    expect(document.documentElement.lang).toBe('zh-CN')
    // 还原现场：恢复装载期 locale，watcher 会把 html lang 一并带回
    appI18n.global.locale.value = initial
    await nextTick()
    expect(document.documentElement.lang).toBe(initial)
  })
})
