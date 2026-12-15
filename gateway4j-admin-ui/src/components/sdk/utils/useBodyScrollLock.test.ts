import { describe, it, expect, beforeEach } from 'vitest'
import { defineComponent, ref, nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import { useBodyScrollLock } from './useBodyScrollLock'

describe('useBodyScrollLock', () => {
  beforeEach(() => {
    document.documentElement.style.overflow = ''
    document.body.style.overflow = ''
    document.body.style.paddingRight = ''
  })

  it('locks html overflow (not body) so position: sticky is preserved, and reference-counts nested locks', async () => {
    const openA = ref(false)
    const openB = ref(false)

    const CompA = defineComponent({
      setup() {
        useBodyScrollLock(openA)
        return () => null
      },
    })
    const CompB = defineComponent({
      setup() {
        useBodyScrollLock(openB)
        return () => null
      },
    })

    const wA = mount(CompA)
    const wB = mount(CompB)

    openA.value = true
    await nextTick()
    expect(document.documentElement.style.overflow).toBe('hidden')
    expect(document.body.style.overflow).toBe('')

    openB.value = true
    await nextTick()
    openA.value = false
    await nextTick()
    // Still locked because CompB is open
    expect(document.documentElement.style.overflow).toBe('hidden')

    openB.value = false
    await nextTick()
    expect(document.documentElement.style.overflow).toBe('')

    wA.unmount()
    wB.unmount()
  })
})
