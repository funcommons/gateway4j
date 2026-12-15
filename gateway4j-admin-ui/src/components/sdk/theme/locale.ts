import { computed, inject, type ComputedRef, type InjectionKey } from 'vue'

export type FcLocaleCode = 'zh-CN' | 'en-US'

export interface FcLocaleMessages {
  'select.empty': string
  'confirm.tip': string
  'confirm.confirm': string
  'confirm.cancel': string
  'dialog.maximize': string
  'dialog.restore': string
  'dialog.resize': string
  'empty.empty': string
  'empty.error': string
  'empty.processing': string
  'empty.search': string
  'empty.noResult': string
  'theme.title': string
  'theme.theme': string
  'theme.brand': string
}

export type FcLocaleKey = keyof FcLocaleMessages

export const FC_LOCALE_ZH_CN: FcLocaleMessages = {
  'select.empty': '无数据',
  'confirm.tip': '提示',
  'confirm.confirm': '确认',
  'confirm.cancel': '取消',
  'dialog.maximize': '最大化',
  'dialog.restore': '还原',
  'dialog.resize': '调整大小',
  'empty.empty': '暂无数据',
  'empty.error': '加载失败',
  'empty.processing': '处理中...',
  'empty.search': '请输入关键词搜索',
  'empty.noResult': '未找到匹配结果',
  'theme.title': '外观设置',
  'theme.theme': '明暗模式',
  'theme.brand': '品牌风格',
}

export const FC_LOCALE_EN_US: FcLocaleMessages = {
  'select.empty': 'No data',
  'confirm.tip': 'Notice',
  'confirm.confirm': 'Confirm',
  'confirm.cancel': 'Cancel',
  'dialog.maximize': 'Maximize',
  'dialog.restore': 'Restore',
  'dialog.resize': 'Resize',
  'empty.empty': 'No data',
  'empty.error': 'Failed to load',
  'empty.processing': 'Processing...',
  'empty.search': 'Enter keywords to search',
  'empty.noResult': 'No matching results',
  'theme.title': 'Appearance',
  'theme.theme': 'Theme',
  'theme.brand': 'Brand',
}

export interface FcLocaleContext {
  locale: ComputedRef<FcLocaleCode>
  messages: ComputedRef<FcLocaleMessages>
}

export const FC_LOCALE_KEY: InjectionKey<FcLocaleContext> = Symbol('fc-locale')

export function resolveFcMessages(
  locale: FcLocaleCode,
  overrides?: Partial<FcLocaleMessages>,
): FcLocaleMessages {
  const base = locale === 'en-US' ? FC_LOCALE_EN_US : FC_LOCALE_ZH_CN
  return overrides ? { ...base, ...overrides } : base
}

/**
 * 读取 SDK 统一内置文案（通过 FcThemeProvider 的 locale / localeMessages 注入；
 * 独立使用时自动回落到 zh-CN 内置词典，不强依赖宿主 vue-i18n）。
 */
export function useFcLocale() {
  const ctx = inject(FC_LOCALE_KEY, null)
  const locale = computed<FcLocaleCode>(() => ctx?.locale.value ?? 'zh-CN')
  const messages = computed<FcLocaleMessages>(() => ctx?.messages.value ?? FC_LOCALE_ZH_CN)

  function t(key: FcLocaleKey, fallback?: string): string {
    return messages.value[key] ?? fallback ?? FC_LOCALE_ZH_CN[key]
  }

  return { locale, messages, t }
}
