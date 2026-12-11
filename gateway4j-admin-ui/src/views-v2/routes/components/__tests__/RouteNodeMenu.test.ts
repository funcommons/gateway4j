/**
 * S27-F2a【T/RED 先红为预期】：路由节点右键菜单 RouteNodeMenu.vue（纯展示）的测试。
 *
 * 契约：
 * - props: { open: boolean; x: number; y: number; items: RouteMenuItem[] }
 *   emits: select(key) / close
 * - 只渲染 visible 条目；每项 testid = rt-menu-<key>、role=menuitem、文案 = t(labelKey)
 *   （真实 i18n 双语包）；容器 role=menu。
 * - Teleport 到 body；open=false 不渲染任何东西。
 * - 关闭通道：点击浮层外（backdrop）→ close；Esc（document 级，焦点不在菜单也能关）→ close；
 *   选中项 → select(key) + close（FcContextMenu 同款双发，接线票据此收菜单）。
 * - 可访问性：打开时焦点落到第一个可见项；ArrowDown / ArrowUp 在可见项间移动焦点；
 *   Enter / Space 走原生按钮激活（→ select）。
 * - 视口越界翻转：右/下越界时翻到贴边（clampMenuPos，尺寸未测得时不夹）。
 */
import { describe, it, expect, beforeEach, afterEach } from 'vitest'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { nextTick } from 'vue'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import RouteNodeMenu from '../RouteNodeMenu.vue'
import { buildRouteMenu, type RouteMenuItem } from '../routeMenu'
import type { RouteNode } from '@/api/routes'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

/** 菜单夹具：一个 DRAFT 路由的全量条目（canEdit=true） */
function makeRoute(over: Partial<RouteNode> = {}): RouteNode {
  return {
    id: 'r1',
    route_name: '订单路由',
    route_type: 'BACKEND',
    path: '/api/orders',
    upstream_url: 'http://10.0.0.11:9001',
    status: 'DRAFT',
    sort_order: 1,
    config_version: '3',
    created_at: 1,
    updated_at: 2,
    plugins: [],
    children: [],
    ...over
  } as RouteNode
}

const menuItems = () => buildRouteMenu(makeRoute(), { canEdit: true })

async function factory(props: Partial<{ open: boolean; x: number; y: number; items: RouteMenuItem[] }> = {}) {
  // attachTo：Teleport 到 body + 焦点断言都要真挂 document（TopologyGraph.test.ts 先例）
  const wrapper = mount(RouteNodeMenu, {
    props: { open: true, x: 100, y: 100, items: menuItems(), ...props },
    global: { plugins: [i18n] },
    attachTo: document.body
  })
  await flushPromises()
  await nextTick()
  return wrapper
}

/** Teleport 后真身挂 body：经 document 查询（wrapper.find 看不到 teleported 内容） */
const q = (sel: string) => document.querySelector(sel)
const qa = (sel: string) => Array.from(document.querySelectorAll(sel))
const item = (key: string) => q(`[data-testid="rt-menu-${key}"]`) as HTMLElement | null

let wrapper: VueWrapper<any> | null = null

beforeEach(() => {
  document.body.innerHTML = ''
})

afterEach(() => {
  // attachTo 挂载的 wrapper 统一卸载，防 document 泄漏串扰（TopologyGraph.test.ts 先例）
  wrapper?.unmount()
  wrapper = null
  document.body.innerHTML = ''
})

describe('RouteNodeMenu · 渲染', () => {
  it('只渲染 visible 条目，testid = rt-menu-<key>，文案走 t(labelKey)', async () => {
    wrapper = await factory()
    const keys = qa('[data-testid^="rt-menu-"]').map((el) => (el.getAttribute('data-testid') ?? '').replace('rt-menu-', ''))
    // DRAFT + canEdit：offline 不显；其余可见（DRAFT 无 tree——夹具是 BACKEND）
    expect(keys).toEqual(['detail', 'debug', 'try', 'edit', 'quickPublish', 'publish', 'copy', 'canvas', 'delete'])
    expect(item('detail')?.textContent?.trim()).toBe('详情')
    expect(item('delete')?.textContent?.trim()).toBe('删除')
    // 不可见条目（offline PUBLISHED 才显）绝不出现
    expect(item('offline')).toBeNull()
  })

  it('open=false 不渲染任何东西', async () => {
    wrapper = await factory({ open: false })
    expect(q('.rnm-backdrop')).toBeNull()
    expect(q('[role="menu"]')).toBeNull()
  })

  it('容器 role=menu、条目 role=menuitem；danger 项带 danger 类', async () => {
    wrapper = await factory()
    expect(q('[role="menu"]')).not.toBeNull()
    expect(qa('[role="menuitem"]').length).toBe(9)
    expect(item('delete')?.classList.contains('danger')).toBe(true)
    expect(item('detail')?.classList.contains('danger')).toBe(false)
  })
})

describe('RouteNodeMenu · 关闭与选中', () => {
  it('点击条目 → select(key) + close（双发）', async () => {
    wrapper = await factory()
    item('detail')?.click()
    await flushPromises()
    expect(wrapper.emitted('select')).toEqual([['detail']])
    expect(wrapper.emitted('close')).toBeTruthy()
  })

  it('点击浮层外（backdrop）→ 只 close 不 select', async () => {
    wrapper = await factory()
    const backdrop = q('.rnm-backdrop') as HTMLElement
    backdrop.click()
    await flushPromises()
    expect(wrapper.emitted('close')).toBeTruthy()
    expect(wrapper.emitted('select')).toBeFalsy()
  })

  it('Esc（document 级）→ close', async () => {
    wrapper = await factory()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(wrapper.emitted('close')).toBeTruthy()
  })
})

describe('RouteNodeMenu · 可访问性', () => {
  it('打开时焦点落到第一个可见项（detail）', async () => {
    wrapper = await factory()
    expect(document.activeElement).toBe(item('detail'))
  })

  it('ArrowDown / ArrowUp 在可见项间移动焦点', async () => {
    wrapper = await factory()
    expect(document.activeElement).toBe(item('detail'))
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }))
    expect(document.activeElement).toBe(item('debug'))
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }))
    expect(document.activeElement).toBe(item('try'))
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp' }))
    expect(document.activeElement).toBe(item('debug'))
  })

  it('Enter 激活聚焦项（原生按钮 click → select）', async () => {
    wrapper = await factory()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }))
    ;(document.activeElement as HTMLElement).click()
    await flushPromises()
    expect(wrapper.emitted('select')).toEqual([['debug']])
  })
})

describe('RouteNodeMenu · 视口越界翻转', () => {
  it('右/下越界时翻到贴边（style 左上角 = clampMenuPos 结果）', async () => {
    wrapper = await factory({ x: 1015, y: 760 })
    const menu = q('.rnm-menu') as HTMLElement
    // jsdom 无布局：给测得的尺寸打桩（组件按 offsetWidth/offsetHeight 测量）
    Object.defineProperty(menu, 'offsetWidth', { value: 200, configurable: true })
    Object.defineProperty(menu, 'offsetHeight', { value: 300, configurable: true })
    // 改 props 触发重定位（watch x/y → 重新测量 + 夹取）
    await wrapper.setProps({ x: 1016, y: 761 })
    await flushPromises()
    expect(menu.style.left).toBe(`${1024 - 200 - 8}px`)
    expect(menu.style.top).toBe(`${768 - 300 - 8}px`)
  })

  it('视口内不夹（style 用原坐标）', async () => {
    wrapper = await factory({ x: 120, y: 140 })
    const menu = q('.rnm-menu') as HTMLElement
    Object.defineProperty(menu, 'offsetWidth', { value: 200, configurable: true })
    Object.defineProperty(menu, 'offsetHeight', { value: 300, configurable: true })
    await wrapper.setProps({ x: 121, y: 141 })
    await flushPromises()
    expect(menu.style.left).toBe('121px')
    expect(menu.style.top).toBe('141px')
  })
})
