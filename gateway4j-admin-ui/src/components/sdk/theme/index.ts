export { default as FcThemeProvider } from './FcThemeProvider.vue'
export { default as FcThemeSwitcher } from './FcThemeSwitcher.vue'

export type { FcThemeProviderProps } from './FcThemeProvider.vue'
export type { FcThemeSwitcherProps } from './FcThemeSwitcher.vue'

export { BRANDS, THEMES, getBrand, isValidBrand } from './brands'
export type { BrandMeta, ThemeMeta, ThemeMode } from './brands'

export {
  FC_LOCALE_KEY,
  FC_LOCALE_ZH_CN,
  FC_LOCALE_EN_US,
  resolveFcMessages,
  useFcLocale,
} from './locale'
export type { FcLocaleCode, FcLocaleKey, FcLocaleMessages, FcLocaleContext } from './locale'
