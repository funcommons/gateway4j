/**
 * S28-U4b-T：RouteCreateDialog（「＋」→ 页内新建窗体）契约测试 —— 先红为预期（组件不存在）。
 *
 * ── 公开 API 契约 ────────────────────────────────────────────────────────
 * props: { open: boolean; kind: 'DISPATCH' | 'BACKEND';
 *          parent: { id: string; name: string; dispatch: boolean } | null;
 *          parentAtMaxDepth?: boolean }
 * emits: update:open(boolean)；created({ id, attached }) —— 路由真正建成才有（完全成功或
 *        离开「已创建未挂载」态；attached=false = 建成但未挂上，父层照常刷新 + 选中）。
 * 行为钉：两类字段与必填校验（输入即校验、错误在字段下）、PATH 时键禁用、目标下拉取数 /
 * 失败重试 / 空提示、提交实参（DISPATCH 带 1 条首分支 priority=1）、挂载计划句随路径变化、
 * 深度黄色警示、创建失败不关窗、挂载失败态与两出口、重试幂等、提交中不可关不可重复提交。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import ElementPlus from 'element-plus'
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
vi.mock('@/api/v2', () => ({
  fetchDecisionTree: mocks.fetchDecisionTree
}))

import RouteCreateDialog from '@/views-v2/routes/components/RouteCreateDialog.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

/** listRoutes 替身：b1/b9 后置（b9 非 default 环境被过滤）+ d1 分发（不进目标） */
function routeTree() {
  return [
    { id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED', children: [] },
    { id: 'b1', route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', status: 'DRAFT', environment: 'default', children: [] },
    { id: 'b9', route_name: 'eu_service', route_type: 'BACKEND', path: '/eu/**', status: 'PUBLISHED', environment: 'prod', children: [] }
  ]
}

const GW_PARENT = { id: 'd1', name: 'api_gateway', dispatch: true }

interface FactoryOver {
  open?: boolean
  kind?: 'DISPATCH' | 'BACKEND'
  parent?: { id: string; name: string; dispatch: boolean } | null
  parentAtMaxDepth?: boolean
}

async function factory(over: FactoryOver = {}) {
  const wrapper: VueWrapper<any> = mount(RouteCreateDialog, {
    props: {
      open: over.open ?? true,
      kind: over.kind ?? 'BACKEND',
      parent: over.parent !== undefined ? over.parent : null,
      parentAtMaxDepth: over.parentAtMaxDepth ?? false
    },
    global: { plugins: [ElementPlus, i18n] }
  })
  await flushPromises()
  return wrapper
}

/** 填一个 BACKEND 合法表单（名 / 路径 / 上游） */
async function fillBackend(w: VueWrapper<any>) {
  await one(w, 'rcd-name').setValue('user_service')
  await one(w, 'rcd-path').setValue('/api/user/**')
  await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
}

/** 填一个 DISPATCH 合法表单（名 / 路径 / 首分支 PATH CONTAINS + 目标 b1） */
async function fillDispatch(w: VueWrapper<any>) {
  await one(w, 'rcd-name').setValue('order_dispatch')
  await one(w, 'rcd-path').setValue('/api/order/**')
  await one(w, 'rcd-branch-add').trigger('click')
  await flushPromises()
  w.vm.branch.target_route_id = 'b1'
  await one(w, 'rcd-branch-value').setValue('/api/order/**')
  await flushPromises()
}

beforeEach(() => {
  mocks.createRoute.mockReset().mockResolvedValue({ id: 'new-9' })
  mocks.addCondition.mockReset().mockResolvedValue({ code: 0, data: null })
  mocks.listRoutes.mockReset().mockResolvedValue(routeTree())
  mocks.fetchDecisionTree.mockReset().mockResolvedValue({ children: [] })
})

describe('RouteCreateDialog — 字段与标题（R3）', () => {
  it('BACKEND：标题 = 新建服务，字段 = 名称/路径/上游，无条件组与挂载段', async () => {
    const w = await factory({ kind: 'BACKEND' })
    expect(w.find('.el-dialog__title').text()).toBe('新建服务')
    expect(one(w, 'rcd-name').exists()).toBe(true)
    expect(one(w, 'rcd-path').exists()).toBe(true)
    expect(one(w, 'rcd-upstream').exists()).toBe(true)
    expect(one(w, 'rcd-branch-value').exists()).toBe(false)
    expect(one(w, 'rcd-attach-plan').exists()).toBe(false)
  })

  it('DISPATCH：标题 = 新建子路由（带父）/ 新建路由（根），一等公民域名+路径，支持添加/删除多组条件；PATH 时键禁用', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    expect(w.find('.el-dialog__title').text()).toBe('新建子路由')
    expect(one(w, 'rcd-host').exists()).toBe(true)
    expect(one(w, 'rcd-upstream').exists()).toBe(false)
    expect(one(w, 'rcd-branch-add').exists()).toBe(true)
    await one(w, 'rcd-branch-add').trigger('click')
    await flushPromises()
    for (const tid of ['rcd-branch-type', 'rcd-branch-operator', 'rcd-branch-key', 'rcd-branch-value', 'rcd-branch-target']) {
      expect(one(w, tid).exists(), `缺 ${tid}`).toBe(true)
    }
    expect(one(w, 'rcd-branch-key').attributes('disabled')).toBeDefined()
    w.vm.branch.condition_type = 'HEADER'
    await flushPromises()
    expect(one(w, 'rcd-branch-key').attributes('disabled')).toBeUndefined()
    await one(w, 'rcd-branch-remove-0').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-branch-group-0').exists()).toBe(false)
  })

  it('新增条件组时算子缺省 CONTAINS；条件类型缺省 PATH', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    await one(w, 'rcd-branch-add').trigger('click')
    await flushPromises()
    expect(w.vm.branch.operator).toBe('CONTAINS')
    expect(w.vm.branch.condition_type).toBe('PATH')
  })
})

describe('RouteCreateDialog — 必填与格式校验（输入即校验，错误在字段下）', () => {
  it('初始：提交不可用且无行内错误；名称非法（含非法字符 / 过短）→ 行内错误、改合法即清', async () => {
    const w = await factory({ kind: 'BACKEND' })
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    expect(w.find('.fc-input__error').exists()).toBe(false)
    await one(w, 'rcd-name').setValue('非法-名')
    expect(w.text()).toContain('路由名称须为 2–50 位字母、数字或下划线')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    await one(w, 'rcd-name').setValue('user_service')
    expect(w.find('.fc-input__error').exists()).toBe(false)
  })

  it('路径与上游格式：path 须以 / 开头且无空格；upstream 须 http(s):// 开头', async () => {
    const w = await factory({ kind: 'BACKEND' })
    await one(w, 'rcd-name').setValue('user_service')
    await one(w, 'rcd-path').setValue('api/user')
    expect(w.text()).toContain('路径须以 / 开头且不含空格')
    await one(w, 'rcd-path').setValue('/api/user/**')
    await one(w, 'rcd-upstream').setValue('127.0.0.1:8093')
    expect(w.text()).toContain('上游地址须为 http(s):// 开头的完整地址')
    await one(w, 'rcd-upstream').setValue('http://127.0.0.1:8093')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
  })

  it('DISPATCH：无条件组时填完名称+路径即可提交；添加条件组后值必填、PATH 值须以 / 开头、目标必填', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    await one(w, 'rcd-name').setValue('order_dispatch')
    await one(w, 'rcd-path').setValue('/api/order/**')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
    await one(w, 'rcd-branch-add').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    await one(w, 'rcd-branch-value').setValue('x')
    await one(w, 'rcd-branch-value').setValue('')
    expect(w.text()).toContain('条件值必填')
    await one(w, 'rcd-branch-value').setValue('api/order')
    expect(w.text()).toContain('PATH 条件值须以 / 开头')
    await one(w, 'rcd-branch-value').setValue('/api/order/**')
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
    w.vm.branch.target_route_id = 'b1'
    await flushPromises()
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
  })
})

describe('RouteCreateDialog — 提交实参（R3/R6）', () => {
  it('BACKEND：createRoute payload = 名称/类型/路径/上游；无 parent 不带 parent_route_id，不带 conditions', async () => {
    const w = await factory({ kind: 'BACKEND' })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
    const payload = mocks.createRoute.mock.calls[0][0]
    expect(payload).toEqual({ route_name: 'user_service', route_type: 'BACKEND', path: '/api/user/**', upstream_url: 'http://127.0.0.1:8093' })
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
    expect(w.emitted('update:open')?.[0]).toEqual([false])
  })

  it('DISPATCH：带 parent_route_id + 1 条首分支（priority=1；PATH key=value 同值）；目标只取 BACKEND × default', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    expect(w.vm.targets.map((r: { id: string }) => r.id)).toEqual(['b1'])
    await fillDispatch(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    const payload = mocks.createRoute.mock.calls[0][0]
    expect(payload.parent_route_id).toBe('d1')
    expect(payload.conditions).toEqual([
      { condition_type: 'PATH', operator: 'CONTAINS', condition_key: '/api/order/**', condition_value: '/api/order/**', target_route_id: 'b1', priority: 1 }
    ])
    expect(payload.upstream_url).toBeUndefined()
    // 成功后挂到父分发（PATH CONTAINS P，priority = 现有最大 + 1）
    expect(mocks.fetchDecisionTree).toHaveBeenCalledWith('d1')
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ condition_key: '/api/order', priority: 1 }))
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('HEADER 条件：key 取「键」字段（value 独立）', async () => {
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    await one(w, 'rcd-name').setValue('order_dispatch')
    await one(w, 'rcd-host').setValue('api.example.com')
    await one(w, 'rcd-path').setValue('/api/order/**')
    await one(w, 'rcd-branch-add').trigger('click')
    await flushPromises()
    w.vm.branch.condition_type = 'HEADER'
    w.vm.branch.condition_key = 'X-Tenant'
    w.vm.branch.target_route_id = 'b1'
    await flushPromises()
    await one(w, 'rcd-branch-value').setValue('t-1')
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(mocks.createRoute.mock.calls[0][0].host).toBe('api.example.com')
    expect(mocks.createRoute.mock.calls[0][0].conditions[0]).toEqual(
      expect.objectContaining({ condition_type: 'HEADER', condition_key: 'X-Tenant', condition_value: 't-1', target_route_id: 'b1', priority: 1 })
    )
  })
})

describe('RouteCreateDialog — 挂载计划句与深度警示（R4）', () => {
  it('挂载计划句随路径输入实时变化（P 去通配）；parent 为 null 或非分发不显示', async () => {
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    const plan = one(w, 'rcd-attach-plan')
    expect(plan.exists()).toBe(true)
    expect(plan.text()).toContain('api_gateway')
    await one(w, 'rcd-path').setValue('/api/order/**')
    expect(one(w, 'rcd-attach-plan').text()).toContain('PATH CONTAINS 〈/api/order〉')
    await one(w, 'rcd-path').setValue('/api/health')
    expect(one(w, 'rcd-attach-plan').text()).toContain('PATH CONTAINS 〈/api/health〉')
    // 网关进来（无父）→ 无挂载段
    const w2 = await factory({ kind: 'BACKEND', parent: null })
    expect(one(w2, 'rcd-attach-plan').exists()).toBe(false)
    // 父不是分发 → 不显示（防御：核验未命中）
    const w3 = await factory({ kind: 'BACKEND', parent: { id: 'b1', name: 'user_service', dispatch: false } })
    expect(one(w3, 'rcd-attach-plan').exists()).toBe(false)
  })

  it('parentAtMaxDepth → 黄色警示（不阻断：填完仍可提交）', async () => {
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT, parentAtMaxDepth: true })
    expect(one(w, 'rcd-depth-warn').exists()).toBe(true)
    await fillBackend(w)
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeUndefined()
    const w2 = await factory({ kind: 'BACKEND', parent: GW_PARENT, parentAtMaxDepth: false })
    expect(one(w2, 'rcd-depth-warn').exists()).toBe(false)
  })
})

describe('RouteCreateDialog — 失败态（R6）', () => {
  it('创建失败：窗不关、错误条显示原因、可改可重试（第二次成功才 emit created）', async () => {
    mocks.createRoute.mockRejectedValueOnce(new Error('10605 首分支缺失'))
    const w = await factory({ kind: 'BACKEND' })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(w.emitted('created')).toBeUndefined()
    expect(w.emitted('update:open')).toBeUndefined()
    expect(one(w, 'rcd-create-error').text()).toContain('10605 首分支缺失')
    // 重试成功
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(mocks.createRoute).toHaveBeenCalledTimes(2)
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('挂载失败：切「已创建未挂载」态（原因可见），createRoute 仍只 1 次；重试挂载成功 → created + 关窗', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('挂载写入失败'))
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-not-attached').exists()).toBe(true)
    expect(one(w, 'rcd-not-attach-reason').text()).toContain('挂载写入失败')
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
    // 重试挂载（幂等闸在模块层；这里走成功路径）
    await one(w, 'rcd-retry-attach').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-not-attached').exists()).toBe(false)
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
    expect(w.emitted('update:open')?.some((a) => a[0] === false)).toBe(true)
  })

  it('重试挂载幂等：父路由已有指向新路由的条件 → 不再 POST addCondition 也算成功', async () => {
    mocks.addCondition.mockRejectedValueOnce(new Error('x'))
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    mocks.fetchDecisionTree.mockResolvedValue({ children: [{ target_route_id: 'new-9', priority: 2, children: [] }] })
    await one(w, 'rcd-retry-attach').trigger('click')
    await flushPromises()
    expect(mocks.addCondition).toHaveBeenCalledTimes(1) // 只有首次那次
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('读现有条件失败 → 同样进「已创建未挂载」，原因 = 读失败文案；此态关闭 → created(attached:false) + 关窗，不重复创建', async () => {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    const w = await factory({ kind: 'BACKEND', parent: GW_PARENT })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-not-attached').exists()).toBe(true)
    expect(one(w, 'rcd-not-attach-reason').text()).toContain('无法读取父路由现有条件')
    mocks.createRoute.mockClear()
    await one(w, 'rcd-not-attach-close').trigger('click')
    await flushPromises()
    expect(mocks.createRoute).not.toHaveBeenCalled()
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: false })
    expect(w.emitted('update:open')?.some((a) => a[0] === false)).toBe(true)
  })
})

describe('RouteCreateDialog — 目标下拉取数 / 失败重试 / 空提示（R3）', () => {
  it('listRoutes 失败 → 行内失败条 + 重试钮；重试成功恢复候选', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('down'))
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    expect(one(w, 'rcd-target-error').exists()).toBe(true)
    await one(w, 'rcd-target-retry').trigger('click')
    await flushPromises()
    expect(one(w, 'rcd-target-error').exists()).toBe(false)
    expect(w.vm.targets.map((r: { id: string }) => r.id)).toEqual(['b1'])
  })

  it('没有任何可选目标 → 明确提示（不是空下拉）', async () => {
    mocks.listRoutes.mockResolvedValue([{ id: 'd1', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**', status: 'PUBLISHED', children: [] }])
    const w = await factory({ kind: 'DISPATCH', parent: GW_PARENT })
    expect(one(w, 'rcd-target-empty').exists()).toBe(true)
    expect(one(w, 'rcd-submit').attributes('disabled')).toBeDefined()
  })
})

describe('RouteCreateDialog — 关闭通道（R2/R6）', () => {
  it('取消 / Esc / 右上角 X → update:open false，不 emit created', async () => {
    const w = await factory({ kind: 'BACKEND' })
    await one(w, 'rcd-cancel').trigger('click')
    await flushPromises()
    expect(w.emitted('update:open')?.[0]).toEqual([false])
    expect(w.emitted('created')).toBeUndefined()
    const w2 = await factory({ kind: 'BACKEND' })
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(w2.emitted('update:open')?.some((a) => a[0] === false)).toBe(true)
    expect(w2.emitted('created')).toBeUndefined()
    const w3 = await factory({ kind: 'BACKEND' })
    await w3.find('.el-dialog__headerbtn').trigger('click')
    await flushPromises()
    // jsdom 无 transitionend：EP 的 update:modelValue 要等 transition afterLeave 才发，
    // 可观测收口 = 遮罩已隐（真浏览器上 update:open 链路由 page 层 v-model 钉）
    expect((w3.find('.el-overlay').attributes('style') ?? '')).toContain('display: none')
    expect(w3.emitted('created')).toBeUndefined()
  })

  it('提交中：右上角 X 消失、Esc 不关、提交钮不可再点（防重复提交）', async () => {
    let resolveCreate: (v: unknown) => void = () => {}
    mocks.createRoute.mockImplementation(() => new Promise((res) => { resolveCreate = res }))
    const w = await factory({ kind: 'BACKEND' })
    await fillBackend(w)
    await one(w, 'rcd-submit').trigger('click')
    await flushPromises()
    expect(w.find('.el-dialog__headerbtn').exists()).toBe(false)
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
    await flushPromises()
    expect(w.emitted('update:open')).toBeUndefined()
    await one(w, 'rcd-submit').trigger('click')
    resolveCreate({ id: 'new-9' })
    await flushPromises()
    expect(mocks.createRoute).toHaveBeenCalledTimes(1)
    expect(w.emitted('created')?.[0]?.[0]).toEqual({ id: 'new-9', attached: true })
  })

  it('open 重开：上次输入与失败态不泄漏（重置为空表单）', async () => {
    const w = await factory({ kind: 'BACKEND' })
    await fillBackend(w)
    await w.setProps({ open: false })
    await flushPromises()
    await w.setProps({ open: true })
    await flushPromises()
    expect(one(w, 'rcd-name').element.valueOf()).toBeTruthy()
    expect((one(w, 'rcd-name').element as HTMLInputElement).value).toBe('')
    expect(one(w, 'rcd-not-attached').exists()).toBe(false)
  })
})

