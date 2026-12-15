import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import FcBreadcrumb from './FcBreadcrumb.vue'

describe('FcBreadcrumb', () => {
  it('renders items and emits navigate for non-last linked items', async () => {
    const items = [
      { label: 'Home', to: '/' },
      { label: 'Orders', to: '/orders' },
      { label: 'ORD-001' },
    ]
    const w = mount(FcBreadcrumb, { props: { items } })
    const links = w.findAll('.fc-breadcrumb__link')
    expect(links).toHaveLength(2)
    await links[1]!.trigger('click')
    expect(w.emitted('navigate')?.[0]).toEqual([items[1], 1])
    expect(w.find('[aria-current="page"]').text()).toBe('ORD-001')
  })
})
