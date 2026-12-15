import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import FcKeyValue from './FcKeyValue.vue'

describe('FcKeyValue', () => {
  it('renders items with empty fallback and custom item slot', () => {
    const w = mount(FcKeyValue, {
      props: {
        columns: 2,
        items: [
          { key: 'id', label: 'Order ID', value: 'ORD-1001' },
          { key: 'remark', label: 'Remark', value: '' },
        ],
      },
      slots: {
        'item-id': ({ item }) => `custom:${item.value}`,
      },
    })
    expect(w.classes()).toContain('cols-2')
    expect(w.text()).toContain('custom:ORD-1001')
    expect(w.text()).toContain('—')
  })
})
