/**
 * S13-U3-T：插件编辑器配置字段「表单 ⇄ JSON」双模式（契约 docs/ui-v2/实施契约.md §11
 * S13-U3 票面 A，2026-11-26）。先红是预期（RED 类型：行为缺失）。
 *
 * 票面裁决（C 按此实现）：
 * ① 有内置 schema（getBuiltinSchema 成功且 config_schema.properties 非空）→ 配置区出现
 *    「表单 ⇄ JSON」模式切换（group testid ped-config-mode，选项 ped-config-mode-form /
 *    ped-config-mode-json，aria-pressed 标激活）；缺省进表单模式（能点选就不手敲）。
 * ② 表单模式渲染既有 PluginDynamicForm（真实组件，不用 stub —— 缺省回填/未知键保留是
 *    它的行为契约）；update:modelValue → JSON.stringify 写回 form.config（提交仍发 JSON
 *    字符串；页面不直调 validateConfig —— Editor.code-editor.test.ts 措辞裁决不违背）。
 * ③ JSON 模式 = 既有 FcCodeEditor（stub 拦截，cde-content 同形），DOM/dirty 通道零改动。
 * ④ JSON → 表单：当前串不是合法 JSON 对象（解析失败/数组/标量）→ 停留 JSON + 行内提示
 *    ped-config-switch-error，用户文本不清空；修正后可切换。
 * ⑤ 无 schema（resolve 空 / BusinessError 10608·10400 = 404 族）→ 仅 JSON 模式 +
 *    ped-config-no-schema 一行说明；取数失败（其它错误码/异常）→ ped-config-schema-error
 *    可重试失败条（LoadErrorBar 同款：`${testid}-retry`）。
 * ⑥ 新建模式 plugin_id 用户输入：失焦/停顿防抖 ~400ms 再取 schema，不每击键发请求。
 * ⑦ 未知字段不丢：表单改字段再切 JSON，schema 之外的原键仍在；表单上方出
 *    ped-config-unknown-keys 计数说明。
 * ⑧ 打开编辑页不得因默认值回填误标脏：PluginDynamicForm 装载后给缺省 key 填默认值并
 *    emit —— 该次 emit 不写回 form.config、不置脏；只有用户真正改表单字段才算脏
 *    （侦察实证：parent 对每次 emit 换新对象回传会触发 PluginDynamicForm prop deep-watch
 *    重拷 → emit → Vue「Maximum recursive updates exceeded」死循环，见探针；故 C 侧
 *    model-value 必须用装载期一次性 seed 的稳定引用）。
 *
 * 定时器裁决：防抖计时用 vi.useFakeTimers（只 fake setTimeout/clearTimeout）；
 * flushPromises 走 setImmediate（未 fake）照常可用。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { BusinessError } from '@/api/http'

const mocks = vi.hoisted(() => ({
  getPlugin: vi.fn(),
  createPlugin: vi.fn(),
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  validateGroovy: vi.fn(),
  getBuiltinSchema: vi.fn(),
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  listGlobalPlugins: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalPlugins: vi.fn(),
  getRuntimeStatus: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/plugins', () => ({
  getPlugin: mocks.getPlugin,
  createPlugin: mocks.createPlugin,
  updatePlugin: mocks.updatePlugin,
  deletePlugin: mocks.deletePlugin,
  validateConfig: mocks.validateConfig,
  validateGroovy: mocks.validateGroovy,
  getBuiltinSchema: mocks.getBuiltinSchema,
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  listGlobalPlugins: mocks.listGlobalPlugins,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalPlugins: mocks.sortGlobalPlugins,
  getRuntimeStatus: mocks.getRuntimeStatus
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual: Record<string, unknown> = await importOriginal()
  return { ...actual, toast: mocks.toast }
})
// JSON 模式沿用 cdeStub 拦截（Editor.test.ts 同法）；表单模式用真实 PluginDynamicForm
vi.mock('@/components-v2/editor/FcCodeEditor.vue', async () => {
  const { cdeStub } = await import('@/components-v2/editor/__tests__/cdeStub')
  return { default: cdeStub }
})

import Editor from '@/views-v2/plugins/Editor.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

/** 内置 schema fixture：两个已知字段（integer 带缺省 + string）——驱动缺省回填 emit */
const SCHEMA_ROW = {
  plugin_id: 'rate-limit',
  plugin_name: '限流',
  config_schema: {
    type: 'object',
    properties: {
      rate: { type: 'integer', title: 'Rate', default: 10 },
      mode: { type: 'string', title: 'Mode' }
    }
  }
}

function makeRow(over: Record<string, unknown> = {}) {
  return {
    id: '7001',
    plugin_id: 'rate-limit',
    plugin_name: '限流插件',
    plugin_type: 'BUILTIN',
    plugin_phase: 'PRE',
    scope: 'ROUTE',
    status: 'ENABLED',
    sort_order: 3,
    config: '{"rate":1,"legacy_flag":true}',
    remark: '',
    script_content: '',
    group_member_ids: [],
    ...over
  }
}

async function factory(opts: { id?: string; type?: string; config?: string } = {}): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins/editor/:id?', name: 'V2PluginEditor', component: Editor as any },
      { path: '/v2/plugins/chain', component: stub },
      { path: '/v2/plugins', component: stub }
    ]
  })
  const query: Record<string, string> = {}
  if (opts.type) query.type = opts.type
  if (opts.config !== undefined) mocks.getPlugin.mockImplementation(() => Promise.resolve(makeRow({ config: opts.config })))
  await router.push({ path: opts.id ? `/v2/plugins/editor/${opts.id}` : '/v2/plugins/editor/new', query })
  await router.isReady()
  const wrapper = mount(Editor, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  await flushPromises() // defineAsyncComponent（cdeStub）需额外一轮 microtask
  return { wrapper, router }
}

/** 防抖窗口推进 + 取数 settle（fake timers 只接管 setTimeout，flushPromises 用 setImmediate） */
async function settleSchema() {
  await vi.advanceTimersByTimeAsync(500)
  await flushPromises()
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const need = (w: VueWrapper<any>, tid: string, why = tid) => {
  const el = one(w, tid)
  expect(el.exists(), `缺少 data-testid=${tid}（${why}）`).toBe(true)
  return el
}
const inputOf = (w: VueWrapper<any>, tid: string) => w.find(`input[data-testid="${tid}"]`)
const jsonArea = (w: VueWrapper<any>) => w.find('textarea[data-testid="cde-content"]')

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
  setActivePinia(createPinia())
  mocks.getPlugin.mockReset().mockImplementation(() => Promise.resolve(makeRow()))
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.validateConfig.mockReset().mockResolvedValue({ is_valid: true })
  mocks.validateGroovy.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue(JSON.parse(JSON.stringify(SCHEMA_ROW)))
  mocks.listPlugins.mockReset().mockResolvedValue({ records: [], total: 0, size: 200, current: 1, pages: 0 })
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
  mocks.toast.success.mockReset()
})

afterEach(() => {
  vi.useRealTimers()
})

// ── A1/A2 双模式 ──────────────────────────────────────────────────────────
describe('S13-U3-A — 双模式切换与自动进表单', () => {
  it('edit：schema 就绪且用户未动过 JSON → 缺省自动进表单模式（模式切换组在、表单组件渲染、cde-content 退场）', async () => {
    const { wrapper } = await factory({ id: '7001' })
    await settleSchema()
    const group = need(wrapper, 'ped-config-mode', '模式切换组')
    const formBtn = need(wrapper, 'ped-config-mode-form', '表单模式选项')
    const jsonBtn = need(wrapper, 'ped-config-mode-json', 'JSON 模式选项')
    expect(formBtn.attributes('aria-pressed')).toBe('true')
    expect(jsonBtn.attributes('aria-pressed')).toBe('false')
    expect(group.find('[data-testid="ped-config-mode-form"][aria-pressed="true"]').exists()).toBe(true)
    expect(one(wrapper, 'ped-config-form').exists(), '表单模式渲染 PluginDynamicForm 容器').toBe(true)
    expect(one(wrapper, 'ped-config-form').findAllComponents({ name: 'PluginDynamicForm' }).length).toBe(1)
    expect(jsonArea(wrapper).exists(), 'JSON 编辑器在表单模式退场').toBe(false)
  })

  it('表单改字段 → 切 JSON：form.config 为 2 空格缩进 JSON 字符串且包含改动；dirty 由真实编辑触发（离开弹确认）', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper, router } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    // rate = FcInputNumber 的原生 input（表单内第一个 input）
    const formRoot = need(wrapper, 'ped-config-form', '表单容器')
    const rateInput = formRoot.find('input')
    expect(rateInput.exists(), '表单模式里有 rate 数值输入').toBe(true)
    await rateInput.setValue(9)
    await flushPromises() // 表单控件 → child model → emit → form.config 写回，跨多层事件链
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    const area = jsonArea(wrapper)
    expect(area.exists(), '切回 JSON 后封装编辑器在场').toBe(true)
    const text = (area.element as HTMLTextAreaElement).value
    expect(() => JSON.parse(text)).not.toThrow()
    expect(JSON.parse(text)).toEqual(expect.objectContaining({ rate: 9, mode: '' }))
    expect(text, '2 空格缩进序列化').toContain('\n  "rate": 9')
    // 真实表单编辑 → 离开弹未保存确认
    await router.push('/v2/plugins/chain')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/7001')
  })

  it('表单改字段 → 直接保存：updatePlugin payload.config 仍是 JSON 字符串；页面不直调 validateConfig', async () => {
    const { wrapper } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    const formRoot = need(wrapper, 'ped-config-form', '表单容器')
    await formRoot.find('input').setValue(9)
    await flushPromises() // 等 emit 链写回 form.config
    await need(wrapper, 'ped-save', '保存钮').trigger('click')
    await flushPromises()
    expect(mocks.updatePlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.updatePlugin.mock.calls[0][1] as Record<string, unknown>
    expect(typeof payload.config).toBe('string')
    expect(JSON.parse(payload.config as string)).toEqual(expect.objectContaining({ rate: 9 }))
    expect(mocks.validateConfig, 'validateConfig 是服务端提交时权威，页面不直调').not.toHaveBeenCalled()
    expect(mocks.toast.success).toHaveBeenCalledWith(t('v2.plugins.saveSuccess'))
  })

  it('未知字段不丢：表单只改已知字段再切 JSON，schema 之外的 legacy_flag 原样保留 + ped-config-unknown-keys 计数说明', async () => {
    const { wrapper } = await factory({ id: '7001', config: '{"rate":1,"legacy_flag":true,"extra":{"a":1}}' })
    await settleSchema()
    const note = need(wrapper, 'ped-config-unknown-keys', '未知字段说明')
    expect(note.text()).toContain('2')
    const formRoot = need(wrapper, 'ped-config-form', '表单容器')
    await formRoot.find('input').setValue(7)
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    const parsed = JSON.parse((jsonArea(wrapper).element as HTMLTextAreaElement).value)
    expect(parsed.legacy_flag).toBe(true)
    expect(parsed.extra).toEqual({ a: 1 })
  })

  it('模式偏好页面生命周期内记住：切 JSON → 重拉（保存成功 reload）后仍 JSON；无 schema 时切换组退场回仅 JSON', async () => {
    const { wrapper } = await factory({ id: '7001' })
    await settleSchema()
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    expect(jsonArea(wrapper).exists()).toBe(true)
    // 保存成功 → load() 重拉（plugin_id 不变 → schema 不重取）→ 模式仍是用户选的 JSON
    await need(wrapper, 'ped-save', '保存钮').trigger('click')
    await flushPromises()
    expect(jsonArea(wrapper).exists(), '重拉后保持用户选择的 JSON 模式').toBe(true)
  })
})

// ── A4 非法 JSON 拒切 ─────────────────────────────────────────────────────
describe('S13-U3-A — JSON → 表单拒切（非法对象）', () => {
  it.each([
    ['解析失败', 'not-json{'],
    ['数组', '[]'],
    ['标量', '42']
  ])('%s → 停留 JSON、ped-config-switch-error 出现、用户文本不清空', async (_label, bad) => {
    const { wrapper } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    // 先切到 JSON 再改坏文本（自动进表单的前提是未动过 JSON；改坏走 jsonTouched 通道）
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    await jsonArea(wrapper).setValue(bad)
    await flushPromises()
    await need(wrapper, 'ped-config-mode-form', '点表单').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'ped-config-switch-error').exists(), '行内拒切提示').toBe(true)
    expect(one(wrapper, 'ped-config-switch-error').text()).toContain(t('v2.plugins.configSwitchInvalid'))
    expect(jsonArea(wrapper).exists(), '停留 JSON 模式').toBe(true)
    expect((jsonArea(wrapper).element as HTMLTextAreaElement).value, '用户文本不被清空').toBe(bad)
    expect(one(wrapper, 'ped-config-form').exists()).toBe(false)
  })

  it('修正为合法 JSON 对象后可切换（提示退场、进表单）', async () => {
    const { wrapper } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    await jsonArea(wrapper).setValue('broken')
    await flushPromises()
    await need(wrapper, 'ped-config-mode-form', '点表单').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'ped-config-switch-error').exists()).toBe(true)
    await jsonArea(wrapper).setValue('{"rate":5}')
    await flushPromises()
    await need(wrapper, 'ped-config-mode-form', '再点表单').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'ped-config-switch-error').exists(), '修正后提示退场').toBe(false)
    expect(one(wrapper, 'ped-config-form').exists()).toBe(true)
  })
})

// ── A6 无 schema / 失败 ───────────────────────────────────────────────────
describe('S13-U3-A — 无 schema 与取数失败', () => {
  it('schema 无 properties（resolve {}）→ 仅 JSON 模式 + ped-config-no-schema 说明、无模式切换', async () => {
    mocks.getBuiltinSchema.mockResolvedValue({})
    const { wrapper } = await factory({ id: '7001' })
    await settleSchema()
    expect(one(wrapper, 'ped-config-mode').exists()).toBe(false)
    expect(one(wrapper, 'ped-config-no-schema').exists(), '无结构说明').toBe(true)
    expect(jsonArea(wrapper).exists(), '仍是 JSON 编辑').toBe(true)
    expect((jsonArea(wrapper).element as HTMLTextAreaElement).value).toBe('{"rate":1,"legacy_flag":true}')
  })

  it('404（BusinessError 10608 PLUGIN_NOT_FOUND / 10400 兼容）→ 同样按「没有结构」处理', async () => {
    mocks.getBuiltinSchema.mockRejectedValue(new BusinessError(10608, '插件未找到'))
    const { wrapper } = await factory({ id: '7001' })
    await settleSchema()
    expect(one(wrapper, 'ped-config-no-schema').exists()).toBe(true)
    expect(one(wrapper, 'ped-config-schema-error').exists()).toBe(false)
    mocks.getBuiltinSchema.mockRejectedValue(new BusinessError(10400, '资源不存在'))
    const w2 = (await factory({ id: '7001' })).wrapper
    await settleSchema()
    expect(one(w2, 'ped-config-no-schema').exists()).toBe(true)
  })

  it('取数失败（10001/5xx）≠ 没结构：ped-config-schema-error 可重试；重试成功后模式切换出现并自动进表单', async () => {
    mocks.getBuiltinSchema.mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
    const { wrapper } = await factory({ id: '7001' })
    await settleSchema()
    const bar = need(wrapper, 'ped-config-schema-error', '失败条')
    expect(bar.text()).toContain('系统繁忙')
    expect(one(wrapper, 'ped-config-no-schema').exists()).toBe(false)
    expect(one(wrapper, 'ped-config-mode').exists()).toBe(false)
    // 重试成功 → 失败条退场、切换组出现、自动进表单
    await need(wrapper, 'ped-config-schema-error-retry', '重试钮').trigger('click')
    await settleSchema()
    expect(one(wrapper, 'ped-config-schema-error').exists()).toBe(false)
    expect(one(wrapper, 'ped-config-mode').exists()).toBe(true)
    expect(one(wrapper, 'ped-config-form').exists()).toBe(true)
    expect(mocks.getBuiltinSchema.mock.calls.length).toBeGreaterThanOrEqual(2)
  })

  it('create 空白 plugin_id：不发 schema 请求、无 no-schema 说明（取数未发生 ≠ 没结构）', async () => {
    const { wrapper } = await factory()
    await settleSchema()
    expect(mocks.getBuiltinSchema).not.toHaveBeenCalled()
    expect(one(wrapper, 'ped-config-no-schema').exists()).toBe(false)
    expect(one(wrapper, 'ped-config-schema-error').exists()).toBe(false)
    expect(jsonArea(wrapper).exists()).toBe(true)
  })
})

// ── A6 防抖 ───────────────────────────────────────────────────────────────
describe('S13-U3-A — 新建模式 plugin_id 防抖取 schema', () => {
  it('输入停顿 ~400ms 后取一次；停顿窗口内不发请求；连续输入合并为一次（无 schema → no-schema 说明）', async () => {
    mocks.getBuiltinSchema.mockResolvedValue({})
    const { wrapper } = await factory({ type: 'BUILTIN' })
    const pid = inputOf(wrapper, 'ped-f-plugin-id')
    await pid.setValue('rate')
    await vi.advanceTimersByTimeAsync(100)
    expect(mocks.getBuiltinSchema, '停顿窗口内不发请求').not.toHaveBeenCalled()
    await pid.setValue('rate-limit')
    await vi.advanceTimersByTimeAsync(150)
    expect(mocks.getBuiltinSchema, '连续输入未到停顿阈值不发').not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(mocks.getBuiltinSchema).toHaveBeenCalledTimes(1)
    expect(mocks.getBuiltinSchema).toHaveBeenCalledWith('rate-limit')
    expect(one(wrapper, 'ped-config-no-schema').exists()).toBe(true)
  })
})

// ── A8 脏基线 ─────────────────────────────────────────────────────────────
describe('S13-U3-A — 默认值回填不误标脏', () => {
  it('edit 打开、什么都不动（schema 缺省回填发生）→ 离开不弹未保存确认', async () => {
    const { wrapper, router } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    expect(one(wrapper, 'ped-config-form').exists()).toBe(true)
    await router.push('/v2/plugins/chain')
    await flushPromises()
    expect(mocks.fcConfirm).not.toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/chain')
  })

  it('切 JSON（仅缺省物化、无字段编辑）→ 离开同样不弹确认', async () => {
    const { wrapper, router } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    await need(wrapper, 'ped-config-mode-json', '切 JSON').trigger('click')
    await flushPromises()
    await router.push('/v2/plugins/chain')
    await flushPromises()
    expect(mocks.fcConfirm).not.toHaveBeenCalled()
  })

  it('真正改表单字段 → 离开弹确认（dirty 通道只在用户编辑时触发）', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper, router } = await factory({ id: '7001', config: '{"rate":1}' })
    await settleSchema()
    await need(wrapper, 'ped-config-form', '表单容器').find('input').setValue(9)
    await flushPromises() // 等 emit 链写回
    await router.push('/v2/plugins/chain')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
  })
})

// ── i18n ──────────────────────────────────────────────────────────────────
describe('S13-U3 — i18n key 双语存在（v2.plugins.* 新增）', () => {
  it.each([
    'configModeLabel',
    'configModeForm',
    'configModeJson',
    'configSwitchInvalid',
    'configNoSchema',
    'configSchemaLoadFailed',
    'configUnknownKeys'
  ])('v2.plugins.%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, `v2.plugins.${key}`), `zh-CN 缺少 v2.plugins.${key}`).toBeDefined()
    expect(dig(enUS, `v2.plugins.${key}`), `en-US 缺少 v2.plugins.${key}`).toBeDefined()
  })
})
