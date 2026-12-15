import { describe, it, expect } from 'vitest'
import { mount } from '@vue/test-utils'
import FcStatCard from './FcStatCard.vue'

describe('FcStatCard', () => {
  it('renders label, value, trend, and hint', () => {
    const w = mount(FcStatCard, {
      props: {
        label: 'Active Users',
        value: '12,480',
        trend: '+14.2%',
        trendTone: 'up',
        hint: 'vs last 7 days',
        icon: 'ri-user-line',
      },
    })
    expect(w.text()).toContain('Active Users')
    expect(w.text()).toContain('12,480')
    expect(w.find('.tone-up').text()).toContain('+14.2%')
    expect(w.text()).toContain('vs last 7 days')
  })

  it('emits click only when clickable=true', async () => {
    const nonClick = mount(FcStatCard, { props: { label: 'A', value: 1 } })
    await nonClick.trigger('click')
    expect(nonClick.emitted('click')).toBeFalsy()

    const clickable = mount(FcStatCard, { props: { label: 'B', value: 2, clickable: true } })
    await clickable.trigger('click')
    expect(clickable.emitted('click')).toHaveLength(1)
  })
})
