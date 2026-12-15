import { describe, it, expect } from 'vitest'
import { mountFc, emittedOf } from '../__tests__/helpers/mount'
import FcRadioGroup from './FcRadioGroup.vue'
import FcRadio from './FcRadio.vue'

describe('FcRadio', () => {
  it('group 模式: modelValue=a → 第一项 is-checked', () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: {
        default: `
          <FcRadio value="a">A</FcRadio>
          <FcRadio value="b">B</FcRadio>
        `,
      },
      global: { components: { FcRadio } },
    })
    const radios = w.findAllComponents(FcRadio)
    expect(radios[0]!.classes()).toContain('is-checked')
    expect(radios[1]!.classes()).not.toContain('is-checked')
  })

  it('group 模式: 点击未选项 → emit update:modelValue', async () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: {
        default: `
          <FcRadio value="a">A</FcRadio>
          <FcRadio value="b">B</FcRadio>
        `,
      },
      global: { components: { FcRadio } },
    })
    // click 监听在 label 根 (整行可点), 圆点点击经冒泡同样命中
    await w.findAllComponents(FcRadio)[1]!.find('.fc-radio__input').trigger('click')
    expect(emittedOf(w, 'update:modelValue')[0]).toEqual(['b'])
    expect(emittedOf(w, 'change')[0]).toEqual(['b'])
  })

  it('group 模式: 点击文本区 (.fc-radio__label) → 同样切换 (整行可点)', async () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: {
        default: `
          <FcRadio value="a">A</FcRadio>
          <FcRadio value="b">B</FcRadio>
        `,
      },
      global: { components: { FcRadio } },
    })
    await w.findAllComponents(FcRadio)[1]!.find('.fc-radio__label').trigger('click')
    expect(emittedOf(w, 'update:modelValue')[0]).toEqual(['b'])
  })

  it('group 模式: 点击 label 根元素 → 单次触发不重复 emit', async () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: {
        default: `
          <FcRadio value="a">A</FcRadio>
          <FcRadio value="b">B</FcRadio>
        `,
      },
      global: { components: { FcRadio } },
    })
    await w.findAllComponents(FcRadio)[1]!.trigger('click')
    expect(emittedOf(w, 'update:modelValue')!.length).toBe(1)
  })

  it('options 模式: 默认 variant=radio 渲染 fc-radio + 数量正确', () => {
    const w = mountFc(FcRadioGroup, {
      props: {
        modelValue: 'a',
        options: [{ label: 'A', value: 'a' }, { label: 'B', value: 'b' }],
      },
    })
    expect(w.find('.fc-radio-group').exists()).toBe(true)
    expect(w.findAllComponents(FcRadio).length).toBe(2)
  })

  it('options 模式 + variant=button 渲染 FcRadioButton', () => {
    const w = mountFc(FcRadioGroup, {
      props: {
        modelValue: 'a',
        variant: 'button',
        options: [{ label: 'A', value: 'a' }, { label: 'B', value: 'b' }],
      },
    })
    expect(w.find('.fc-radio-group.is-button').exists()).toBe(true)
    expect(w.findAll('.fc-radio-button').length).toBe(2)
  })

  it('disabled 透传 → radio 加 is-disabled', () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a', disabled: true },
      slots: { default: `<FcRadio value="a">A</FcRadio>` },
      global: { components: { FcRadio } },
    })
    expect(w.findComponent(FcRadio).classes()).toContain('is-disabled')
  })

  it('FcRadio 单组件 disabled=true → 自己 is-disabled', () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: { default: `<FcRadio value="a" disabled>A</FcRadio>` },
      global: { components: { FcRadio } },
    })
    expect(w.findComponent(FcRadio).classes()).toContain('is-disabled')
  })

  it('role=radio + aria-checked (a11y)', () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: { default: `<FcRadio value="a">A</FcRadio>` },
      global: { components: { FcRadio } },
    })
    const input = w.find('.fc-radio__input')
    expect(input.attributes('role')).toBe('radio')
    expect(input.attributes('aria-checked')).toBe('true')
  })

  it('size=small → fc-radio.size-small', () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a', size: 'small' },
      slots: { default: `<FcRadio value="a">A</FcRadio>` },
      global: { components: { FcRadio } },
    })
    expect(w.findComponent(FcRadio).classes()).toContain('size-small')
  })

  it('FcRadio 键盘 Enter 选中 (a11y)', async () => {
    const w = mountFc(FcRadioGroup, {
      props: { modelValue: 'a' },
      slots: {
        default: `
          <FcRadio value="a">A</FcRadio>
          <FcRadio value="b">B</FcRadio>
        `,
      },
      global: { components: { FcRadio } },
    })
    // 键盘事件仍在 .fc-radio__input 上 (keydown 不经 label click, 无双触发)
    await w.findAllComponents(FcRadio)[1]!.find('.fc-radio__input').trigger('keydown.enter')
    expect(emittedOf(w, 'update:modelValue')[0]).toEqual(['b'])
  })
})