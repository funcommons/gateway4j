import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { nextTick } from 'vue'
import FcThemeProvider from './FcThemeProvider.vue'

describe('Issue #1 regression: FcThemeProvider html.dark sync', () => {
  beforeEach(() => {
    document.documentElement.removeAttribute('data-brand')
    document.documentElement.removeAttribute('data-theme')
    document.documentElement.classList.remove('dark')
  })

  it('syncs html.dark class when FcThemeProvider switches between light and dark', async () => {
    const w = mount(FcThemeProvider, {
      props: { brand: 'ldx2', theme: 'dark', persist: false },
    })
    await nextTick()
    expect(document.documentElement.getAttribute('data-brand')).toBe('ldx2')
    expect(document.documentElement.getAttribute('data-theme')).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)

    await w.setProps({ theme: 'light' })
    await nextTick()
    expect(document.documentElement.getAttribute('data-theme')).toBe('light')
    expect(document.documentElement.classList.contains('dark')).toBe(false)
  })
})
