import { watch } from 'vue'
import { createI18n } from 'vue-i18n'
import zhCN from './locales/zh-CN'
import enUS from './locales/en-US'

/**
 * 语言持久化读取：模块加载期执行，必须容错——
 * ① 非浏览器环境（node / SSR / 早期测试）没有 localStorage；
 * ② SDK 组件 barrel 会在 import 期链式拉起本模块。
 */
function readStoredLocale(): string {
  try {
    return typeof localStorage !== 'undefined'
      ? (localStorage.getItem('gw4j_lang') ?? 'zh-CN')
      : 'zh-CN'
  } catch {
    return 'zh-CN'
  }
}

export const i18n = createI18n({
  legacy: false,
  locale: readStoredLocale(),
  fallbackLocale: 'en-US',
  messages: { 'zh-CN': zhCN, 'en-US': enUS }
})

// S21-F8 R5-1: <html lang> 随 locale 同步（含装载首次的 immediate，修正 index.html
// 硬编码的 lang="zh-CN"）。此前全仓无写入点：语言切到 en 后 document.documentElement.lang
// 仍是 zh-CN，浏览器翻译提示 / 无障碍朗读语言报错，FcThemeSwitcher 等读 html lang
// 定文案的组件也随之翻错。语言切换的两个既有写点（LayoutV2.toggleLocale、
// Settings 页语言项）都改的是本全局实例的 locale ref，此 watcher 一处收口。
// 模块会在非浏览器环境被 import（node / SSR / 早期测试），document 不在时整体跳过。
if (typeof document !== 'undefined') {
  watch(
    () => i18n.global.locale.value,
    (lang) => {
      document.documentElement.lang = lang
    },
    { immediate: true }
  )
}
