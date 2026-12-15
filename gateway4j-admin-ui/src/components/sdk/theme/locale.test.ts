import { describe, it, expect } from 'vitest'
import { defineComponent, h } from 'vue'
import { mount } from '@vue/test-utils'
import FcThemeProvider from './FcThemeProvider.vue'
import { useFcLocale } from './locale'

const Consumer = defineComponent({
  setup() {
    const { locale, t } = useFcLocale()
    return () => h('div', { 'data-locale': locale.value }, `${t('select.empty')}|${t('confirm.confirm')}|${t('dialog.maximize')}`)
  },
})

describe('useFcLocale + FcThemeProvider locale injection', () => {
  it('defaults to zh-CN when mounted standalone', () => {
    const w = mount(Consumer)
    expect(w.attributes('data-locale')).toBe('zh-CN')
    expect(w.text()).toBe('无数据|确认|最大化')
  })

  it('switches to en-US when provided via FcThemeProvider', () => {
    const w = mount(FcThemeProvider, {
      props: { locale: 'en-US', persist: false },
      slots: { default: () => h(Consumer) },
    })
    expect(w.find('[data-locale]').attributes('data-locale')).toBe('en-US')
    expect(w.text()).toBe('No data|Confirm|Maximize')
  })

  it('supports partial localeMessages overrides', () => {
    const w = mount(FcThemeProvider, {
      props: {
        locale: 'en-US',
        localeMessages: { 'select.empty': 'Nothing here' },
        persist: false,
      },
      slots: { default: () => h(Consumer) },
    })
    expect(w.text()).toBe('Nothing here|Confirm|Maximize')
  })
})
