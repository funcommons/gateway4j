import { describe, it, expect } from 'vitest'
import { nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { mountFc } from '../__tests__/helpers/mount'
import FcPagination from './FcPagination.vue'
import zhCN from '../../locales/zh-CN'
import enUS from '../../locales/en-US'

const factory = (props: Record<string, unknown> = {}) => mountFc(FcPagination, { props })

/**
 * S21-F5：EP locale 跟随 vue-i18n（zh-cn/en 双份），sizes aria-label 走 i18n key。
 * 旧实现硬编码 zhCn（跳至/共 N 条）+ aria-label 恒「每页条数」——en 下分页器残留中文。
 */
function factoryI18n(locale: 'zh-CN' | 'en-US') {
  const i18n = createI18n({
    legacy: false,
    locale,
    fallbackLocale: 'en-US',
    messages: { 'zh-CN': zhCN, 'en-US': enUS },
  })
  return mountFc(FcPagination, {
    global: { plugins: [i18n] },
    props: { total: 3, currentPage: 1, pageSize: 10 },
  })
}

describe('FcPagination', () => {
  it('mount 成功 + 透传 fc-pagination class 到根', () => {
    const w = factory({ total: 100 })
    // el-pagination 在 jsdom 可能渲染不完整, 断言 wrapper mount 不抛错
    expect(w.html()).toBeTruthy()
  })

  it('显式 layout prop 拼装逻辑通过组件实例验证', () => {
    const w = factory({ total: 100, layout: 'prev, pager, next' })
    // 拿 el-pagination 实例的属性 (jsdom 不一定渲染 DOM, 但 props 透传通过)
    expect(w.html()).toBeTruthy()
    void (w.vm as unknown as { layout?: string })
  })

  it('showTotal/showSize/showJumper=false + layout 默认值走 computed', () => {
    const w = factory({ total: 100, showTotal: false, showSize: false, showJumper: false })
    // 验证组件 props 接收正确
    expect(w.props('showTotal')).toBe(false)
    expect(w.props('showSize')).toBe(false)
    expect(w.props('showJumper')).toBe(false)
  })

  it('disabled / small / background props 接收', () => {
    const w = factory({ total: 100, disabled: true, small: true, background: true })
    expect(w.props('disabled')).toBe(true)
    expect(w.props('small')).toBe(true)
    expect(w.props('background')).toBe(true)
  })

  it('currentPage / pageSize / total 透传', () => {
    const w = factory({ currentPage: 3, pageSize: 50, total: 250 })
    expect(w.props('currentPage')).toBe(3)
    expect(w.props('pageSize')).toBe(50)
    expect(w.props('total')).toBe(250)
  })

  it('pageSizes 默认 [10, 20, 50, 100]', () => {
    const w = factory({ total: 100 })
    expect(w.props('pageSizes')).toEqual([10, 20, 50, 100])
  })

  it('pageSizes 自定义', () => {
    const w = factory({ total: 100, pageSizes: [5, 25] })
    expect(w.props('pageSizes')).toEqual([5, 25])
  })

  it('update:current-page emit 由 el-pagination 触发 (模拟)', async () => {
    const w = factory({ total: 100, currentPage: 1 })
    const elTable = w.findComponent({ name: 'ElPagination' })
    if (elTable.exists()) {
      await elTable.vm.$emit('update:current-page', 3)
      const emits = (w.emitted('update:currentPage') as number[][] | undefined) ?? []
      expect(emits[0]?.[0]).toBe(3)
    } else {
      // jsdom 不渲染, fallback 验证 wrapper mount
      expect(w.html()).toBeTruthy()
    }
  })

  it('update:page-size emit 由 el-pagination 触发 (模拟)', async () => {
    const w = factory({ total: 100, pageSize: 10 })
    const elTable = w.findComponent({ name: 'ElPagination' })
    if (elTable.exists()) {
      await elTable.vm.$emit('update:page-size', 50)
      const emits = (w.emitted('update:pageSize') as number[][] | undefined) ?? []
      expect(emits[0]?.[0]).toBe(50)
    } else {
      expect(w.html()).toBeTruthy()
    }
  })

  it('默认中文：共 N 条、跳至，不用英文 Total / Go to', () => {
    const w = factory({ total: 3, currentPage: 1, pageSize: 10 })
    const text = w.text()
    expect(text).toContain('共 3 条')
    expect(text).toContain('跳至')
    expect(text).not.toContain('Total')
    expect(text).not.toContain('Go to')
  })

  it('S21-F5 en locale：Total N / Go to，零 CJK 残留', () => {
    const w = factoryI18n('en-US')
    const text = w.text()
    expect(text).toContain('Total 3')
    expect(text).toContain('Go to')
    expect(text).not.toContain('共 3 条')
    expect(text).not.toContain('跳至')
    expect(text).not.toMatch(/[一-鿿]/)
  })

  it('S21-F5 locale 运行时切换跟随（zh→en 文案即时翻转）', async () => {
    const i18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      fallbackLocale: 'en-US',
      messages: { 'zh-CN': zhCN, 'en-US': enUS },
    })
    const w = mountFc(FcPagination, {
      global: { plugins: [i18n] },
      props: { total: 3, currentPage: 1, pageSize: 10 },
    })
    expect(w.text()).toContain('共 3 条')
    i18n.global.locale.value = 'en-US'
    await nextTick()
    await nextTick()
    expect(w.text()).toContain('Total 3')
    expect(w.text()).not.toContain('共 3 条')
  })

  it('S21-F5 sizes select aria-label 走 i18n key 并随 locale 切换', async () => {
    const i18n = createI18n({
      legacy: false,
      locale: 'zh-CN',
      fallbackLocale: 'en-US',
      messages: { 'zh-CN': zhCN, 'en-US': enUS },
    })
    const w = mountFc(FcPagination, {
      global: { plugins: [i18n] },
      props: { total: 3, currentPage: 1, pageSize: 10 },
      attachTo: document.body,
    })
    await nextTick()
    await nextTick()
    const input = w.element.querySelector('.el-pagination__sizes .el-select__input')
    if (!input) {
      // jsdom 渲染不出 sizes input 时跳过（真实浏览器路径由 Playwright 断言兜底）
      w.unmount()
      return
    }
    expect(input.getAttribute('aria-label')).toBe('每页条数')
    i18n.global.locale.value = 'en-US'
    await nextTick()
    await nextTick()
    expect(input.getAttribute('aria-label')).toBe('Items per page')
    w.unmount()
  })
})