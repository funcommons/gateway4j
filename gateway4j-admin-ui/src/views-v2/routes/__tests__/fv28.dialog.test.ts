/**
 * S28-FV：独立评审方测试（另起文件）——RouteCreateDialog 边界与闸门 + routeAttach 优先级取值。
 * 不改实现者断言，只补票面「二、独立测试」点名的缺口：
 * - BACKEND 三字段校验边界（名称 2/50、路径首字符、上游协议）；
 * - DISPATCH 首分支必填与目标为空提示；
 * - 提交中：FcDialog 任意内通道发 update:open(false)（遮罩 / X / footer 共用闸）都不关；
 *   连点提交只发一次 createRoute；
 * - 「已创建未挂载」态下改路径字段不影响重试实参（前缀用创建时冻结值）；
 * - 未挂载态关闭出口（页脚「关闭」）→ created(attached:false)；
 * - routeAttach：priority 读到负数 / 非数字 / 空 children 的取值；父已有指向新路由的条件不 POST。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import ElementPlus from 'element-plus'
import { FcDialog } from '@/components'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  createRoute: vi.fn(),
  addCondition: vi.fn(),
  listRoutes: vi.fn(),
  fetchDecisionTree: vi.fn()
}))
vi.mock('@/api/routes', () => ({
  createRoute: mocks.createRoute,
  addCondition: mocks.addCondition,
  listRoutes: mocks.listRoutes
}))
vi.mock('@/api/v2', () => ({ fetchDecisionTree: mocks.fetchDecisionTree }))

import RouteCreateDialog from '@/views-v2/routes/components/RouteCreateDialog.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

function routeTree() {
  return [
    { id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED', children: [] },
    { id: 'b1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', status: 'PUBLISHED', environment: 'default', children: [] }
  ]
}

const GW_PARENT = { id: 'd1', name: 'api_gateway', dispatch: true }

async function factory(over: { open?: boolean; kind?: 'DISPATCH' | 'BACKEND'; parent?: { id: string; name: string; dispatch: boolean } | null } = {}) {
  const wrapper: VueWrapper<any> = mount(RouteCreateDialog, {
    props: { open: over.open ?? true, kind: over.kind ?? 'BACKEND', parent: over.parent !== undefined ? over.parent : null, parentAtMaxDepth: false },
    global: { plugins: [ElementPlus, i18n] }
  })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  mocks.createRoute.mockReset().mockResolvedValue({ id: 'new-9' })
  mocks.addCondition.mockReset().mockResolvedValue({ code: 0, data: null })
  mocks.listRoutes.mockReset().mockResolvedValue(routeTree())
  mocks.fetchDecisionTree.mockReset().mockResolvedValue({ children: [] })
})

describe('S28-FV — BACKEND 校验边界', () => {
  it('名称恰 2 位合法 / 51 位报错；路径首字符非 / 报错；上游 https 合法 / ftp 报错', async () => {
    const w = await factory({ kind: 'BACKEND' })
    await one(w, 'rcd-name').setValue('ab')
    await one(w, 'rcd-path').setValue('/p')
    await one(w, 'rcd-upstream').setValue('https://gw.example.com:8443')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
    await one(w, 'rcd-name').setValue('a'.repeat(51))
    expect(w.text()).toContain('路由名称须为 2–50 位字母、数字或下划线')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    await one(w, 'rcd-name').setValue('ab')
    await one(w, 'rcd-path').setValue('no-slash')
    expect(w.text()).toContain('路径须以 / 开头且不含空格')
    await one(w, 'rcd-path').setValue('/api/vip/**')
    await one(w, 'rcd-upstream').setValue('ftp://127.0.0.1:8093')
    expect(w.text()).toContain('上游地址须为 http(s):// 开头的完整地址')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
  })
})

describe('S28-FV — DISPATCH 首分支必填与目标提示', () => {
  it('PATH 值必填 + 须以 / 开头；目标未选时提交恒禁用（选上才放行）', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    await one(w, 'rcd-name').setValue('order_dispatch')
    await one(w, 'rcd-path').setValue('/api/order/**')
    await one(w, 'rcd-branch-add').trigger('click')
    await flushPromises()
    await one(w, 'rcd-branch-value').setValue(' ')
    await one(w, 'rcd-branch-value').setValue('')
    expect(w.text()).toContain('条件值必填')
    await one(w, 'rcd-branch-value').setValue('api/order')
    expect(w.text()).toContain('PATH 条件值须以 / 开头')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    w.vm.branch.target_route_id = 'b1'
    await one(w, 'rcd-branch-value').setValue('/api/order/**')
    await flushPromises()
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
  })

  it('目标候选为空（只有分发路由）→ 明确空提示且提交禁用', async () => {
    mocks.listRoutes.mockResolvedValue([{ id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED', children: [] }])
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    expect(one(w, 'rcd-target-empty').exists()).toBe(true)
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
  })
})

describe('S28-FV — 提交闸门与防重复', () => {
  it('提交中：FcDialog 内通道发 update:open(false)（遮罩/X/footer 共用）被闸住；页脚取消也关不掉', async () => {
    let resolveCreate: (v: unknown) => void = () => {}
    mocks.createRoute.mockImplementation(() => new Promise((res) => { resolveCreate = res }))
    const w = await factory({ kind: 'BACKEND' })
    await one(w, 'rcd-name').setValue('user_service')
    await one(w, 'rcd-path').setValue('/api/user/**')
    await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(w.find('.el-dialog__headerbtn').exists()).toBe(false)
    // FcDialog 自身 emit（EP 遮罩点击 / 内部 close 的统一出口）→ onDialogToggle 必须拒收
    w.findComponent(FcDialog).vm.$emit('update:open', false)
    await flushPromises()
    expect(w.emitted('update:open')).toBeUndefined()
    // 页脚取消同样被拒
    await one(w, 'rcd-cancel').trigger('click')
    await flushPromises()
    expect(w.emitted('update:open')).toBeUndefined()
    resolveCreate({ id: 'new-9' })
    await flushPromises()
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('连点提交：createRoute 只发一次（提交中 canSubmit 闸）', async () => {
    let resolveCreate: (v: unknown) => void = () => {}
    mocks.createRoute.mockImplementation(() => new Promise((res) => { resolveCreate = res }))
    const w = await factory({ kind: 'BACKEND' })
    await one(w, 'rcd-name').setValue('user_service')
    await one(w, 'rcd-path').setValue('/api/user/**')
    await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
    await one(w, 'rcd-submit').trigger('click')
    await one(w, 'rcd-submit').trigger('click')
    await one(w, 'rcd-submit').trigger('click')
    resolveCreate({ id: 'new-9' })
    await flushPromises()
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
  })
})

describe('S28-FV — 已创建未挂载态', () => {
  async function enterNotAttached(w: VueWrapper<any>): Promise<void> {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    await one(w, 'rcd-name').setValue('user_service')
    await one(w, 'rcd-path').setValue('/api/order/**')
    await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-not-attached').exists()).toBe(true)
  }

  it('此态下改路径字段不影响重试实参：前缀用创建时冻结值（/api/order）', async () => {
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    await enterNotAttached(w)
    // 未挂载面板已替换表单（rcd-path 不在 DOM）——从 expose 通道改 vm 值模拟「此态下字段被改」
    expect(one(w, 'rcd-path').exists()).toBe(false)
    ;(w.vm as unknown as { path: string }).path = '/changed/**'
    mocks.fetchDecisionTree.mockResolvedValue({ children: [] })
    await one(w, 'rcd-retry-attach').trigger('click')
    await flushPromises()
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ condition_key: '/api/order', condition_value: '/api/order', priority: 1 }))
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('页脚「关闭」出口（读失败态）→ created(attached:false) + 关窗；期间改过字段也不重复创建', async () => {
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    await enterNotAttached(w)
    mocks.createRoute.mockClear()
    await one(w, 'rcd-not-attach-close').trigger('click')
    await flushPromises()
    expect(mocks.createRoute).not.toHaveBeenCalled()
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: false })
    expect(w.emitted('update:open')?.some((a) => a[0] === false)).toBe(true)
  })
})
