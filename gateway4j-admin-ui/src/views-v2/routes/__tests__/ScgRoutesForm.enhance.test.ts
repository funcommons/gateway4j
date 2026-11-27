/**
 * S13-U5-T：新建页增强测试（先红，RED 留原文）。
 *
 * 票面五件：
 * - A 遮蔽提示：每张路由卡链路条下方一块 scg-shadow-<ri>（只提示不阻止提交）。
 *   合法 Path=（matchPathPattern 非空且以 / 开头、无逗号多模式）→ 防抖 600ms 调
 *   POST /v1/routes/scg-shadow-check（入 {path, route_type:'BACKEND', order, environment}，
 *   environment 取批次信息区）→ 逐条 scg-shadow-<ri>-<k>，data-level="certain"（红）/
 *   "possible"（琥珀），显示后端 message 原文 + 对方路由名/路径；无告警 → 不渲染任何提示；
 *   接口失败 → 一行灰色可点说明 scg-shadow-off-<ri>「遮蔽检查暂不可用，点击重试」；
 *   无合法 Path → 不发请求、不渲染；按 (path, order, environment) 签名缓存，签名不变不重发。
 * - B 模板按钮：路由列表区标题右侧「从模板新建」下拉 scg-tpl-btn，内置 5 模板
 *   （proxy / host-split / redirect / add-header / header-only，testid scg-tpl-<key>），
 *   点一项追加一张预填卡（uri 留 http:// 占位、name 给可改缺省）。
 * - C 导入 SCG YAML：scg-import-yaml 按钮 → scg-import-yaml-dialog（模式单选
 *   追加/替换，缺省追加；粘贴区 scg-import-yaml-textarea 复用 FcYamlEditor）；
 *   解析走既有 loadScgYaml：成功按模式追加/替换 + 切回表单视图 + toast「已导入 N 条路由」；
 *   失败 scg-import-yaml-error 带行号、不关弹窗不清文本；替换模式且当前列表非空 → 二次确认。
 * - D 创建并发布：scg-submit-publish（primary）——与「创建路由」同校验同 createRoutesBatch，
 *   成功后对 created[] 逐条 publishRoute(route_id, 批次备注 || '创建并发布')，逐条显示结果；
 *   部分失败如实展示（✗ + 后端 message），不回滚已创建草稿；可单条重试。
 * - E 成功卡片：scg-success 升级为结果卡——顶部总览「已创建 N 条路由，其中 M 条已发布」，
 *   逐行 scg-success-route-<i>（名 · id · 状态胶囊 · 查看详情链接 · 失败行重试发布），
 *   保留 scg-goto-list 与 DRAFT 引导文案。
 *
 * 挂载方式与 ScgRoutesForm.test.ts 同基座；mock 面补齐本票新增的
 * scgShadowCheck / publishRoute（既有冻结测试零改动 —— 它们的 mock 只有
 * createRoutesBatch，缺的导出访问即抛 → 生产路径全部走动态 import + try/catch 降级）。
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
  createRoutesBatch: vi.fn(),
  getScgCapabilities: vi.fn(),
  scgValidate: vi.fn(),
  scgShadowCheck: vi.fn(),
  publishRoute: vi.fn(),
  confirm: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  createRoutesBatch: mocks.createRoutesBatch,
  getScgCapabilities: mocks.getScgCapabilities,
  scgValidate: mocks.scgValidate,
  scgShadowCheck: mocks.scgShadowCheck,
  publishRoute: mocks.publishRoute
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.confirm })
}))
// 只替换 toast；Fc* 组件保留真实实现
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})
// YAML 编辑器替身（与冻结基座同款：真实编辑器行为由其专属套件覆盖）
vi.mock('@/components-v2/editor/FcYamlEditor.vue', () => ({
  default: {
    name: 'FcYamlEditor',
    props: ['modelValue', 'disabled', 'maxlength', 'rows'],
    emits: ['update:modelValue'],
    template: `<textarea data-testid="yde-content" :value="modelValue"
      @input="$emit('update:modelValue', $event.target.value)"></textarea>`
  }
}))

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string, params?: Record<string, unknown>) => {
  let text = String(dig(zhCN, key))
  for (const [k, v] of Object.entries(params ?? {})) text = text.replaceAll(`{${k}}`, String(v))
  return text
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const mod = await import('@/views-v2/routes/ScgRoutesForm.vue')
  const Form = mod.default
  expect(Form, 'ScgRoutesForm.vue 组件缺失').toBeTruthy()
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes/new', component: Form as any },
      { path: '/v2/routes', component: stub }
    ]
  })
  await router.push('/v2/routes/new')
  await router.isReady()
  const wrapper = mount(Form, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)
const inputEl = (w: VueWrapper<any>, id: string) => {
  const el = w.find(`input[data-testid="${id}"]`)
  return el.exists() ? el : w.find(`textarea[data-testid="${id}"]`)
}
const inputVal = (w: VueWrapper<any>, id: string) => (inputEl(w, id).element as HTMLInputElement).value
async function setInput(w: VueWrapper<any>, id: string, value: string) {
  await inputEl(w, id).setValue(value)
}
/** 填一份最小可用表单（name/uri 齐，谓词带 Path=） */
async function fillValid(w: VueWrapper<any>) {
  await setInput(w, 'scg-name-0', 'api_gateway')
  await setInput(w, 'scg-uri-0', 'http://user-service:8080')
  await tid(w, 'scg-add-pred-0').trigger('click')
  await setInput(w, 'scg-pred-0-0', 'Path=/api/**')
}
/** 导入弹窗里的粘贴区（chunk 已就绪 → mocked FcYamlEditor 的 textarea） */
const importTextarea = (w: VueWrapper<any>) => w.find('[data-testid="scg-import-yaml-textarea"] textarea')

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.createRoutesBatch.mockReset().mockResolvedValue({
    created: [
      { route_id: '11', route_name: 'api_gateway', uri: 'http://user-service:8080', path: '/api/**', predicates_count: 1, filters_count: 0 },
      { route_id: '12', route_name: 'second_route', uri: 'http://b:2', path: null, predicates_count: 0, filters_count: 0 }
    ]
  })
  mocks.publishRoute.mockReset().mockResolvedValue({})
  mocks.scgShadowCheck.mockReset().mockResolvedValue({ warnings: [] })
  mocks.scgValidate.mockReset().mockResolvedValue({ degraded: false, results: [] })
  mocks.getScgCapabilities.mockReset().mockResolvedValue({
    degraded: false,
    predicates: [{ name: 'Path', supported: true }],
    filters: [{ name: 'StripPrefix', supported: true }]
  })
  mocks.confirm.mockReset().mockResolvedValue(true)
  mocks.toast.success.mockReset()
  mocks.toast.error.mockReset()
  mocks.canEdit.mockReturnValue(true)
})
afterEach(() => {
  vi.useRealTimers()
})

// ── i18n ──────────────────────────────────────────────────────────────────
const U5_KEYS = [
  'u5ShadowCertain', 'u5ShadowPossible', 'u5ShadowOff',
  'u5TplBtn', 'u5TplMenuLabel',
  'u5TplProxy', 'u5TplProxyDoc', 'u5TplHostSplit', 'u5TplHostSplitDoc',
  'u5TplRedirect', 'u5TplRedirectDoc', 'u5TplAddHeader', 'u5TplAddHeaderDoc',
  'u5TplHeaderOnly', 'u5TplHeaderOnlyDoc',
  'u5ImportYaml', 'u5ImportTitle', 'u5ImportMode', 'u5ImportModeAppend', 'u5ImportModeReplace',
  'u5ImportConfirm', 'u5ImportCancel', 'u5ImportSuccess', 'u5ImportEmpty', 'u5ImportReplaceConfirm',
  'u5SubmitPublish', 'u5SuccessSummary', 'u5PublishFailed', 'u5RetryPublish', 'u5GotoListFailed',
  'u5ViewDetail', 'u5ToastPublished', 'u5ToastPublishFailed'
].map((k) => `v2.scg.${k}`)

describe('S13-U5 — i18n key 双语存在（铁律 6）', () => {
  it.each(U5_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── A：遮蔽提示 ───────────────────────────────────────────────────────────
describe('S13-U5-A — 遮蔽提示（每卡实时，只提示不阻止提交）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
  })

  it('合法 Path → 防抖 600ms 调 scg-shadow-check（path/route_type/order/environment）→ certain 红条', async () => {
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [{ route_id: '9', route_name: 'api_gateway', path: '/api/**', route_type: 'BACKEND', level: 'certain', message: '发布后会被「api_gateway」先接走' }]
    })
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/user/vip/**')
    await flushPromises()
    expect(tid(wrapper, 'scg-shadow-0').exists(), '防抖期内不渲染').toBe(false)
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
    expect(mocks.scgShadowCheck).toHaveBeenCalledWith({ path: '/api/user/vip/**', route_type: 'BACKEND', order: 0, environment: 'default' })
    const item = tid(wrapper, 'scg-shadow-0-0')
    expect(item.exists()).toBe(true)
    expect(item.attributes('data-level')).toBe('certain')
    expect(item.text()).toContain('发布后会被「api_gateway」先接走')
    expect(item.text()).toContain('api_gateway')
    expect(item.text()).toContain('/api/**')
  })

  it('possible 告警 → data-level="possible"（琥珀档）', async () => {
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [{ route_id: '9', route_name: 'legacy_route', path: '/api/user/**', route_type: 'BACKEND', level: 'possible', message: '可能与「legacy_route」重叠' }]
    })
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/user/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    const item = tid(wrapper, 'scg-shadow-0-0')
    expect(item.exists()).toBe(true)
    expect(item.attributes('data-level')).toBe('possible')
    expect(item.text()).toContain('可能与「legacy_route」重叠')
  })

  it('无告警 → 请求发出但不渲染任何提示（不制造噪音）', async () => {
    mocks.scgShadowCheck.mockResolvedValue({ warnings: [] })
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/unique/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
    expect(tid(wrapper, 'scg-shadow-0').exists()).toBe(false)
    expect(tid(wrapper, 'scg-shadow-0-0').exists()).toBe(false)
    expect(tid(wrapper, 'scg-shadow-off-0').exists()).toBe(false)
  })

  it('瞬时失败（10001）自动重试耗尽 → 显式 off 可点，点重试成功后显示告警', async () => {
    // BusinessError code=10001（系统繁忙，U1 记录的环境根因）= 瞬时失败
    mocks.scgShadowCheck.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    // 首次请求（600ms 防抖后）
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
    expect(tid(wrapper, 'scg-shadow-off-0').exists(), '瞬时失败重试期间不闪 off').toBe(false)
    expect(tid(wrapper, 'scg-shadow-0-0').exists()).toBe(false)
    // 1.5s、3s 两次退避重试仍失败 → 重试耗尽才显式 off
    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(3)
    const off = tid(wrapper, 'scg-shadow-off-0')
    expect(off.exists(), '失败必须显式：一行可点说明').toBe(true)
    expect(off.text()).toContain('遮蔽检查暂不可用，点击重试')
    expect(tid(wrapper, 'scg-shadow-0-0').exists()).toBe(false)

    mocks.scgShadowCheck.mockResolvedValueOnce({
      warnings: [{ route_id: '9', route_name: 'api_gateway', path: '/api/**', route_type: 'BACKEND', level: 'certain', message: '发布后会被「api_gateway」先接走' }]
    })
    await off.trigger('click')
    await flushPromises()
    expect(tid(wrapper, 'scg-shadow-0-0').exists(), '重试成功 → 显示告警').toBe(true)
    expect(tid(wrapper, 'scg-shadow-off-0').exists()).toBe(false)
  })

  it('首失败（5xx 瞬时）→ 自动重试成功后显示告警（中途不出 off）', async () => {
    mocks.scgShadowCheck
      .mockRejectedValueOnce(Object.assign(new Error('upstream reset'), { status: 503 }))
      .mockResolvedValueOnce({
        warnings: [{ route_id: '9', route_name: 'api_gateway', path: '/api/**', route_type: 'BACKEND', level: 'certain', message: '发布后会被「api_gateway」先接走' }]
      })
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
    expect(tid(wrapper, 'scg-shadow-off-0').exists()).toBe(false)
    expect(tid(wrapper, 'scg-shadow-0-0').exists()).toBe(false)
    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(2)
    const item = tid(wrapper, 'scg-shadow-0-0')
    expect(item.exists(), '自动重试成功 → 显示告警').toBe(true)
    expect(item.attributes('data-level')).toBe('certain')
    expect(tid(wrapper, 'scg-shadow-off-0').exists()).toBe(false)
  })

  it('签名变化 → 立刻清掉上一签名的告警（不显示旧路径的结论）', async () => {
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [{ route_id: '9', route_name: 'api_gateway', path: '/api/**', route_type: 'BACKEND', level: 'certain', message: '发布后会被「api_gateway」先接走' }]
    })
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(tid(wrapper, 'scg-shadow-0-0').exists()).toBe(true)

    // 改路径（未缓存的新签名）→ 旧告警立刻消失（不等防抖、不等请求）
    mocks.scgShadowCheck.mockResolvedValue({
      warnings: [{ route_id: '7', route_name: 'legacy_route', path: '/api/user/**', route_type: 'BACKEND', level: 'possible', message: '可能与「legacy_route」重叠' }]
    })
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/user/**')
    await flushPromises()
    expect(tid(wrapper, 'scg-shadow-0-0').exists(), '旧路径的告警不能留着误导').toBe(false)
    expect(tid(wrapper, 'scg-shadow-off-0').exists()).toBe(false)
    // 新签名防抖后拿到的是新结论
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    const item = tid(wrapper, 'scg-shadow-0-0')
    expect(item.exists()).toBe(true)
    expect(item.attributes('data-level')).toBe('possible')
    expect(item.text()).toContain('可能与「legacy_route」重叠')
  })

  it('确定性失败（业务码 10100）→ 不自动重试，立即 off；点击重试可恢复', async () => {
    mocks.scgShadowCheck.mockRejectedValueOnce(new BusinessError(10100, '结构有误'))
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
    expect(tid(wrapper, 'scg-shadow-off-0').exists(), '确定性失败立即显式').toBe(true)
    // 不进入瞬时退避（再等 1.5s/3s 也不会重发）
    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    await vi.advanceTimersByTimeAsync(3000)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)

    mocks.scgShadowCheck.mockResolvedValueOnce({ warnings: [] })
    await tid(wrapper, 'scg-shadow-off-0').trigger('click')
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(2)
    expect(tid(wrapper, 'scg-shadow-off-0').exists(), '重试成功且无告警 → 不渲染').toBe(false)
    expect(tid(wrapper, 'scg-shadow-0').exists()).toBe(false)
  })

  it('签名 (path, order, environment) 不变 → 不重发（改 name 不触发）', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)

    await setInput(wrapper, 'scg-name-0', 'renamed_route')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)
  })

  it('environment / order 变化进入签名 → 重发且入参携带新值', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(1)

    await setInput(wrapper, 'scg-environment', 'prod')
    await setInput(wrapper, 'scg-order-0', '3')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(600)
    await flushPromises()
    expect(mocks.scgShadowCheck).toHaveBeenCalledTimes(2)
    expect(mocks.scgShadowCheck).toHaveBeenLastCalledWith({ path: '/api/**', route_type: 'BACKEND', order: 3, environment: 'prod' })
  })

  it('无合法 Path（无谓词 / Path=/a,/b 多 pattern / 非斜杠开头）→ 不发请求不渲染', async () => {
    const { wrapper } = await factory()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(1000)
    await flushPromises()
    expect(mocks.scgShadowCheck).not.toHaveBeenCalled()

    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/a,/b')
    await flushPromises()
    await vi.advanceTimersByTimeAsync(1000)
    await flushPromises()
    expect(mocks.scgShadowCheck).not.toHaveBeenCalled()
    expect(tid(wrapper, 'scg-shadow-0').exists()).toBe(false)
  })
})

// ── B：模板按钮 ───────────────────────────────────────────────────────────
describe('S13-U5-B — 模板下拉（5 模板，点选追加预填卡）', () => {
  it('「从模板新建」按钮展开菜单，5 个模板项齐全（scg-tpl-{key}）', async () => {
    const { wrapper } = await factory()
    expect(tid(wrapper, 'scg-tpl-btn').exists()).toBe(true)
    expect(tid(wrapper, 'scg-tpl-menu').exists()).toBe(false)
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    expect(tid(wrapper, 'scg-tpl-menu').exists()).toBe(true)
    for (const key of ['proxy', 'host-split', 'redirect', 'add-header', 'header-only']) {
      expect(tid(wrapper, `scg-tpl-${key}`).exists(), `缺模板项 ${key}`).toBe(true)
    }
  })

  it('proxy 透传代理：Path + StripPrefix=1，name/uri 预填可改', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    await tid(wrapper, 'scg-tpl-proxy').trigger('click')
    expect(tid(wrapper, 'scg-route-1').exists(), '追加一张新卡').toBe(true)
    expect(tid(wrapper, 'scg-tpl-menu').exists(), '点选后收起菜单').toBe(false)
    expect(inputVal(wrapper, 'scg-name-1')).toBe('my_proxy')
    expect(inputVal(wrapper, 'scg-uri-1')).toBe('http://')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Path=/svc/**')
    expect(inputVal(wrapper, 'scg-filter-1-0')).toBe('StripPrefix=1')
  })

  it('host-split 按主机名分流：Host + Path 双谓词', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    await tid(wrapper, 'scg-tpl-host-split').trigger('click')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Host=api.example.com')
    expect(inputVal(wrapper, 'scg-pred-1-1')).toBe('Path=/api/**')
  })

  it('redirect 重定向：Path + RedirectTo=302', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    await tid(wrapper, 'scg-tpl-redirect').trigger('click')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Path=/old-page')
    expect(inputVal(wrapper, 'scg-filter-1-0')).toBe('RedirectTo=302, https://example.org')
  })

  it('add-header 加请求头转发：Path + AddRequestHeader', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    await tid(wrapper, 'scg-tpl-add-header').trigger('click')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Path=/api/**')
    expect(inputVal(wrapper, 'scg-filter-1-0')).toBe('AddRequestHeader=X-Request-Source, gateway')
  })

  it('header-only 无路径按请求头命中：Header=X-Vip, 1 + PrefixPath（无 Path=）', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-tpl-btn').trigger('click')
    await tid(wrapper, 'scg-tpl-header-only').trigger('click')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Header=X-Vip, 1')
    expect(inputVal(wrapper, 'scg-filter-1-0')).toBe('PrefixPath=/api')
    expect(tid(wrapper, 'scg-shadow-1').exists(), '无 Path → 不发遮蔽请求').toBe(false)
  })
})

// ── C：导入 SCG YAML ──────────────────────────────────────────────────────
const YAML_TWO_ROUTES = [
  'spring:',
  '  cloud:',
  '    gateway:',
  '      routes:',
  '        - id: yaml_route',
  '          uri: http://yaml-svc:9090',
  '          predicates:',
  '            - Path=/v1/**',
  '          filters:',
  '            - StripPrefix=1',
  '        - id: yaml_second',
  '          uri: http://second-svc:9091',
  '          predicates:',
  '            - Host=second.example.com',
  '          order: 2',
  ''
].join('\n')

describe('S13-U5-C — 导入 SCG YAML（追加 / 替换 / 带行号错误 / 二次确认）', () => {
  it('按钮开弹窗：缺省「追加」模式；取消可关', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists()).toBe(true)
    expect(((inputEl(wrapper, 'scg-import-yaml-mode-append').element as HTMLInputElement).checked)).toBe(true)
    const replace = wrapper.find('input[data-testid="scg-import-yaml-mode-replace"]')
    expect((replace.element as HTMLInputElement).checked).toBe(false)
    await tid(wrapper, 'scg-import-yaml-cancel').trigger('click')
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists()).toBe(false)
  })

  it('追加模式：解析 2 条 → 追加到当前列表 + 切回表单视图 + toast「已导入 2 条路由」', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    await flushPromises()
    await importTextarea(wrapper).setValue(YAML_TWO_ROUTES)
    await tid(wrapper, 'scg-import-yaml-confirm').trigger('click')
    await flushPromises()
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists()).toBe(false)
    expect(tid(wrapper, 'scg-form-view').exists(), '导入成功切回表单视图').toBe(true)
    expect(tid(wrapper, 'scg-route-2').exists(), '1 空卡 + 2 导入卡').toBe(true)
    expect(inputVal(wrapper, 'scg-name-1')).toBe('yaml_route')
    expect(inputVal(wrapper, 'scg-pred-1-0')).toBe('Path=/v1/**')
    expect(inputVal(wrapper, 'scg-filter-1-0')).toBe('StripPrefix=1')
    expect(inputVal(wrapper, 'scg-name-2')).toBe('yaml_second')
    expect(inputVal(wrapper, 'scg-order-2')).toBe('2')
    expect(mocks.toast.success).toHaveBeenCalledWith(t('v2.scg.u5ImportSuccess', { n: 2 }))
  })

  it('替换模式：当前列表非空 → 先二次确认（文案含卡数）→ 确认后整体替换', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    await flushPromises()
    await wrapper.find('input[data-testid="scg-import-yaml-mode-replace"]').setValue(true)
    await importTextarea(wrapper).setValue(YAML_TWO_ROUTES)
    await tid(wrapper, 'scg-import-yaml-confirm').trigger('click')
    await flushPromises()
    expect(mocks.confirm).toHaveBeenCalledTimes(1)
    expect(mocks.confirm.mock.calls[0][0].content).toContain('当前 1 张路由卡')
    expect(tid(wrapper, 'scg-route-2').exists(), '替换后只剩导入的 2 条').toBe(false)
    expect(inputVal(wrapper, 'scg-name-0')).toBe('yaml_route')
    expect(inputVal(wrapper, 'scg-name-1')).toBe('yaml_second')
    expect(mocks.toast.success).toHaveBeenCalledWith(t('v2.scg.u5ImportSuccess', { n: 2 }))
  })

  it('替换模式二次确认取消 → 列表不变、弹窗不关、文本保留', async () => {
    mocks.confirm.mockResolvedValueOnce(false)
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    await flushPromises()
    await wrapper.find('input[data-testid="scg-import-yaml-mode-replace"]').setValue(true)
    await importTextarea(wrapper).setValue(YAML_TWO_ROUTES)
    await tid(wrapper, 'scg-import-yaml-confirm').trigger('click')
    await flushPromises()
    expect(mocks.confirm).toHaveBeenCalledTimes(1)
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists(), '取消后停留弹窗').toBe(true)
    expect(inputVal(wrapper, 'scg-name-0')).toBe('')
    expect(tid(wrapper, 'scg-route-1').exists()).toBe(false)
    expect(importTextarea(wrapper).element as HTMLTextAreaElement).not.toBeNull()
  })

  it('非法 YAML → 错误带行号（yamlInvalid），不关弹窗、不清文本', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    await flushPromises()
    const bad = 'routes:\n  - id: x\n   bad: 1\n'
    await importTextarea(wrapper).setValue(bad)
    await tid(wrapper, 'scg-import-yaml-confirm').trigger('click')
    await flushPromises()
    const err = tid(wrapper, 'scg-import-yaml-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.scg.yamlInvalid').split('{line}')[0])
    expect(err.text()).toContain('3')
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists(), '失败不关弹窗').toBe(true)
    expect((importTextarea(wrapper).element as HTMLTextAreaElement).value, '失败不清文本').toBe(bad)
    expect(mocks.toast.success).not.toHaveBeenCalled()
  })

  it('空 YAML → 「未解析到任何路由」错误，不关弹窗', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-import-yaml').trigger('click')
    await flushPromises()
    await importTextarea(wrapper).setValue('   \n')
    await tid(wrapper, 'scg-import-yaml-confirm').trigger('click')
    await flushPromises()
    expect(tid(wrapper, 'scg-import-yaml-error').text()).toContain(t('v2.scg.u5ImportEmpty'))
    expect(tid(wrapper, 'scg-import-yaml-dialog').exists()).toBe(true)
  })
})

// ── D + E：创建并发布 + 成功卡片 ──────────────────────────────────────────
describe('S13-U5-D — 创建并发布（逐条发布、部分失败如实展示、单条重试）', () => {
  it('全部发布成功：逐条 publishRoute（change_description=批次备注）+ 成功卡全 PUBLISHED + 总览', async () => {
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await setInput(wrapper, 'scg-remark', '发一版')
    await tid(wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()

    expect(mocks.createRoutesBatch).toHaveBeenCalledTimes(1)
    expect(mocks.publishRoute).toHaveBeenCalledTimes(2)
    expect(mocks.publishRoute).toHaveBeenNthCalledWith(1, '11', '发一版')
    expect(mocks.publishRoute).toHaveBeenNthCalledWith(2, '12', '发一版')
    const card = tid(wrapper, 'scg-success')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain(t('v2.scg.u5SuccessSummary', { n: 2, m: 2 }))
    expect(tid(wrapper, 'scg-success-route-0').exists()).toBe(true)
    expect(tid(wrapper, 'scg-success-route-0-status').text()).toBe('PUBLISHED')
    expect(tid(wrapper, 'scg-success-route-1-status').text()).toBe('PUBLISHED')
    expect(tid(wrapper, 'scg-success-route-0-link').attributes('href')).toBe('/v2/routes/11/detail')
    expect(tid(wrapper, 'scg-success-route-0-retry').exists()).toBe(false)
    expect(tid(wrapper, 'scg-goto-list').text()).toContain(t('v2.scg.gotoList'))
  })

  it('备注为空 → change_description 兜底「创建并发布」', async () => {
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await tid(wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).toHaveBeenCalledWith('11', t('v2.scg.u5SubmitPublish'))
  })

  it('部分失败：失败行 ✗ + 后端 message + 「前往路由列表处理」；重试单条成功翻转状态', async () => {
    mocks.publishRoute.mockRejectedValueOnce(new Error('上游不可达'))
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await tid(wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()

    expect(tid(wrapper, 'scg-success-route-0-status').text()).toBe(t('v2.scg.u5PublishFailed'))
    expect(tid(wrapper, 'scg-success-route-1-status').text()).toBe('PUBLISHED')
    expect(tid(wrapper, 'scg-success-route-0').text()).toContain('上游不可达')
    expect(tid(wrapper, 'scg-success').text()).toContain(t('v2.scg.u5SuccessSummary', { n: 2, m: 1 }))
    expect(tid(wrapper, 'scg-goto-list').text()).toContain(t('v2.scg.u5GotoListFailed'))

    // 重试单条：只重发该条（前两轮 2 次调用 + 重试 1 次 = 3），成功后状态翻转、重试按钮消失
    await tid(wrapper, 'scg-success-route-0-retry').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).toHaveBeenCalledTimes(3)
    expect(mocks.publishRoute).toHaveBeenLastCalledWith('11', t('v2.scg.u5SubmitPublish'))
    expect(tid(wrapper, 'scg-success-route-0-status').text()).toBe('PUBLISHED')
    expect(tid(wrapper, 'scg-success-route-0-retry').exists()).toBe(false)
    expect(tid(wrapper, 'scg-success').text()).toContain(t('v2.scg.u5SuccessSummary', { n: 2, m: 2 }))
    expect(tid(wrapper, 'scg-goto-list').text()).toContain(t('v2.scg.gotoList'))
  })

  it('重试仍失败 → 状态保持失败、message 更新为新错误', async () => {
    mocks.publishRoute.mockRejectedValueOnce(new Error('上游不可达'))
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await tid(wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()

    mocks.publishRoute.mockRejectedValueOnce(new Error('发布通道关闭'))
    await tid(wrapper, 'scg-success-route-0-retry').trigger('click')
    await flushPromises()
    expect(tid(wrapper, 'scg-success-route-0-status').text()).toBe(t('v2.scg.u5PublishFailed'))
    expect(tid(wrapper, 'scg-success-route-0').text()).toContain('发布通道关闭')
    expect(tid(wrapper, 'scg-success-route-0-retry').exists()).toBe(true)
  })

  it('创建失败 → 错误横幅（与现状一致），publishRoute 不调用、不出成功卡', async () => {
    mocks.createRoutesBatch.mockRejectedValueOnce(new Error('路由名 api_gateway 已存在（同环境重名）'))
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await tid(wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()
    expect(tid(wrapper, 'scg-submit-error').exists()).toBe(true)
    expect(tid(wrapper, 'scg-submit-error').text()).toContain('同环境重名')
    expect(mocks.publishRoute).not.toHaveBeenCalled()
    expect(tid(wrapper, 'scg-success').exists()).toBe(false)
  })

  it('普通「创建路由」不触发发布：成功卡全 DRAFT + DRAFT 引导文案保留', async () => {
    const { wrapper } = await factory()
    await fillValid(wrapper)
    await tid(wrapper, 'scg-submit').trigger('click')
    await flushPromises()
    expect(mocks.publishRoute).not.toHaveBeenCalled()
    const card = tid(wrapper, 'scg-success')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain(t('v2.scg.u5SuccessSummary', { n: 2, m: 0 }))
    expect(tid(wrapper, 'scg-success-route-0-status').text()).toBe('DRAFT')
    expect(card.text()).toContain(t('v2.scg.draftGuide'))
    expect(tid(wrapper, 'scg-goto-list').text()).toContain(t('v2.scg.gotoList'))
    expect(tid(wrapper, 'scg-success-route-0-link').attributes('href')).toBe('/v2/routes/11/detail')
  })

  it('toast 随结果走：全部发布成功 / 部分失败 / 纯创建 三态文案（与结果卡口径一致）', async () => {
    // 1) 全部发布成功 → 「已创建 N 条路由并发布」（不再是 DRAFT 引导，避免自相矛盾）
    let ctx = await factory()
    await fillValid(ctx.wrapper)
    await tid(ctx.wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()
    expect(mocks.toast.success).toHaveBeenLastCalledWith(t('v2.scg.u5ToastPublished', { n: 2 }))
    ctx.wrapper.unmount()

    // 2) 部分失败 → 失败计数 + 指向结果卡
    ctx = await factory()
    mocks.publishRoute.mockRejectedValueOnce(new Error('上游不可达'))
    await fillValid(ctx.wrapper)
    await tid(ctx.wrapper, 'scg-submit-publish').trigger('click')
    await flushPromises()
    expect(mocks.toast.success).toHaveBeenLastCalledWith(
      t('v2.scg.u5ToastPublishFailed', { n: 2, m: 1 })
    )
    ctx.wrapper.unmount()

    // 3) 纯创建 → 维持既有 DRAFT 引导文案
    ctx = await factory()
    await fillValid(ctx.wrapper)
    await tid(ctx.wrapper, 'scg-submit').trigger('click')
    await flushPromises()
    expect(mocks.toast.success).toHaveBeenLastCalledWith(t('v2.scg.createSuccess'))
    ctx.wrapper.unmount()
  })
})
