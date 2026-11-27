/**
 * S13-U4-T：类型化行测试（先红，RED 留原文）。
 *
 * 票面 B/C 条：
 * - A 部分：ScgDefinitionRows.vue 换内部实现后的「类型化行」行为 ——
 *   类型下拉（目录 ∩ capabilities.supported）、参数控件 ⇄ 定义串双向（定义串唯一真相源）、
 *   换类型保留参数位、解析不了退原始串（不丢文本）、Method enum 多选、Path 行 note、
 *   校验四态（ok/invalid/unknown/unsupported）+ fix 按钮 + pending/off。
 * - B 部分：useScgValidate composable —— 400ms 防抖、按定义串缓存（同串不重发）、
 *   过期结果丢弃、>100 置 limitExceeded 不发请求、卸载失效、失败显式。
 * - C 部分：ScgRouteEditor 卡面 —— validate-off（capabilities 缺失/降级/失败原因显式）
 *   与 scg-validate-limit（>100 整卡一行提示）。
 * - D 部分：ScgRoutesForm 父层取一次 capabilities 并下发（degraded → off）。
 *
 * DOM 契约新增 testid：
 *   scg-<kind>-type-<ri>-<i>          类型下拉（native select，便于直 setValue）
 *   scg-<kind>-arg-<ri>-<i>-<argKey>  参数控件（input/select/enum 按钮组容器）
 *   scg-<kind>-status-<ri>-<i>        状态点（data-status ∈ ok|invalid|unknown|unsupported|pending|off）
 *   scg-<kind>-msg-<ri>-<i>           校验消息
 *   scg-<kind>-fix-<ri>-<i>           「改为建议名」按钮
 *   scg-<kind>-rawtip-<ri>-<i>        原始串模式说明行
 *   scg-validate-off / scg-validate-limit（卡面）
 * 既有五件套（scg-pred-<ri>-<i> 等）逐字保留：定义串输入仍是行内唯一「原始定义串」输入。
 */
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { defineComponent, reactive } from 'vue'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { SCG_PREDICATE_CATALOG, SCG_FILTER_CATALOG } from '../scgCatalog'
import { BusinessError } from '@/api/http'
import type { ScgCapabilities, ScgValidateResult } from '@/api/routes'
import type { ScgRouteModel } from '../scgModel'

const mocks = vi.hoisted(() => ({
  createRoutesBatch: vi.fn(),
  getScgCapabilities: vi.fn(),
  scgValidate: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  createRoutesBatch: mocks.createRoutesBatch,
  getScgCapabilities: mocks.getScgCapabilities,
  scgValidate: mocks.scgValidate
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: mocks.toast }
})

const i18n = createI18n({
  legacy: false,
  locale: 'zh-CN',
  fallbackLocale: 'en-US',
  messages: { 'zh-CN': zhCN, 'en-US': enUS }
})

const ROWS_PATH = '@/views-v2/routes/ScgDefinitionRows.vue'
async function loadRows(): Promise<any> {
  const mod = await import(ROWS_PATH)
  return mod.default
}

/** capabilities 简易工厂：指定 kind 的 supported 名单，其余一律 supported=false */
function caps(kind: 'predicates' | 'filters', supported: string[]): ScgCapabilities {
  const entry = (name: string) =>
    supported.includes(name) ? { name, supported: true } : { name, supported: false, reason: '测试桩' }
  return {
    degraded: false,
    predicates: kind === 'predicates' ? supported.map(entry) : [{ name: 'Path', supported: true }],
    filters: kind === 'filters' ? supported.map(entry) : [{ name: 'StripPrefix', supported: true }]
  } as ScgCapabilities
}

function result(partial: Partial<ScgValidateResult> & { definition: string }): ScgValidateResult {
  return {
    kind: 'predicate',
    name: partial.name ?? 'X',
    status: 'OK',
    message: null,
    suggestion: null,
    alternative: null,
    ...partial
  }
}

/** 类型化行挂载壳（v-model:rows 共享引用 + 新 props 全量透传） */
async function mountTyped(
  rows: string[],
  opts: {
    kind?: 'pred' | 'filter'
    capabilities?: ScgCapabilities | null
    map?: Map<string, ScgValidateResult>
    pending?: Set<string>
    off?: boolean
  } = {}
): Promise<{ wrapper: VueWrapper<any>; vm: any }> {
  const Comp = await loadRows()
  const kind = opts.kind ?? 'pred'
  const base = kind === 'pred' ? 'scg-pred-0' : 'scg-filter-0'
  const catalog = kind === 'pred' ? SCG_PREDICATE_CATALOG : SCG_FILTER_CATALOG
  const Host = defineComponent({
    components: { RowsComp: Comp },
    data: () => ({
      rows: [...rows],
      caps: opts.capabilities ?? null,
      vmap: opts.map ?? new Map(),
      vpend: opts.pending ?? new Set<string>(),
      voff: opts.off ?? false
    }),
    template: `<RowsComp
      v-model:rows="rows"
      kind="${kind}"
      :catalog="catalogRef"
      :capabilities="caps"
      :validate-map="vmap"
      :validate-pending="vpend"
      :validate-off="voff"
      input-testid-prefix="${base}"
      row-testid-prefix="${kind === 'pred' ? 'scg-pred-row-0' : 'scg-filter-row-0'}"
      up-testid-prefix="${base}-up"
      down-testid-prefix="${base}-down"
      remove-testid-prefix="scg-rm-${kind}-0"
      add-testid="scg-add-${kind}-0"
      title="${kind === 'pred' ? '谓词（predicates）' : '过滤器（filters）'}"
      add-label="添加"
      placeholder="定义串"
      aria-label="定义串"
      remove-title="删除"
      move-up-title="上移"
      move-down-title="下移"
      hint="行顺序即提交顺序"
    />`,
    // catalog 是静态数据，放 data 外用 computed 注入
    computed: {
      catalogRef() {
        return catalog
      }
    }
  })
  const wrapper = mount(Host, { global: { plugins: [i18n, ElementPlus] } })
  return { wrapper, vm: wrapper.vm }
}

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)
const inputEl = (w: VueWrapper<any>, id: string) => w.find(`input[data-testid="${id}"]`)
const argId = (kind: 'pred' | 'filter', argKey: string, i = 0) => `scg-${kind}-arg-0-${i}-${argKey}`

/* ═══════════════ A 部分：类型化行（ScgDefinitionRows） ═══════════════ */

describe('S13-U4-A — 类型下拉：目录 ∩ capabilities.supported', () => {
  it('capabilities 到位：选项只含 supported=true 的目录名；unsupported 目录名不出现', async () => {
    const { wrapper } = await mountTyped(['Path=/api/**'], {
      capabilities: caps('predicates', ['Path', 'Cookie', 'Host'])
    })
    const sel = wrapper.find(`select[data-testid="scg-pred-type-0-0"]`)
    expect(sel.exists(), '类型下拉存在').toBe(true)
    expect((sel.element as HTMLSelectElement).value).toBe('Path')
    const names = sel.findAll('option').map((o) => o.element.value)
    expect(names).toContain('Path')
    expect(names).toContain('Cookie')
    expect(names).toContain('Host')
    expect(names, 'Query 在测试桩里 supported=false → 不进选项').not.toContain('Query')
    expect(names, 'Method 不在该桩 → 不进选项').not.toContain('Method')
  })

  it('capabilities 未到（null）：下拉仍可用目录全量', async () => {
    const { wrapper } = await mountTyped(['Path=/api/**'], { capabilities: null })
    const sel = wrapper.find(`select[data-testid="scg-pred-type-0-0"]`)
    const names = sel.findAll('option').map((o) => o.element.value)
    expect(names, '目录全量（含 Query）').toContain('Query')
    expect(names).toContain('XForwardedRemoteAddr')
  })
})

describe('S13-U4-A — 参数控件 ⇄ 定义串（定义串唯一真相源）', () => {
  it('选类型 → 定义串立即重写为「Name=」形态；改参数 → 尾参随填随重写', async () => {
    const { wrapper, vm } = await mountTyped([''])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Cookie')
    expect(vm.rows).toEqual(['Cookie='])
    await inputEl(wrapper, argId('pred', 'name')).setValue('chocolate')
    expect(vm.rows).toEqual(['Cookie=chocolate'])
    await inputEl(wrapper, argId('pred', 'regexp')).setValue('ch.')
    expect(vm.rows).toEqual(['Cookie=chocolate, ch.'])
  })

  it('定义串 → 参数回填（既有定义串不失类型化能力）', async () => {
    const { wrapper } = await mountTyped(['Cookie=chocolate, ch.'])
    expect((inputEl(wrapper, argId('pred', 'name')).element as HTMLInputElement).value).toBe('chocolate')
    expect((inputEl(wrapper, argId('pred', 'regexp')).element as HTMLInputElement).value).toBe('ch.')
  })

  it('改定义串 → 控件同步（经既有 scg-pred-<ri>-<i> 输入框编辑仍双向）', async () => {
    const { wrapper } = await mountTyped(['Cookie=chocolate'])
    await inputEl(wrapper, 'scg-pred-0-0').setValue('Cookie=cocoa, c.*')
    expect((inputEl(wrapper, argId('pred', 'name')).element as HTMLInputElement).value).toBe('cocoa')
    expect((inputEl(wrapper, argId('pred', 'regexp')).element as HTMLInputElement).value).toBe('c.*')
    expect(wrapper.vm.rows).toEqual(['Cookie=cocoa, c.*'])
  })

  it('换类型：按参数键保留（键同且类型相容才带走），其余清空，定义串立即重写', async () => {
    const { wrapper, vm } = await mountTyped(['Header=X-A, \\d+'])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Cookie')
    expect(vm.rows, 'header→name 键不同清空；regexp→regexp 键同带走').toEqual(['Cookie=, \\d+'])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Path')
    expect(vm.rows, 'patterns 键对不上（Header 没有 patterns 位）→ 清空').toEqual(['Path='])
  })

  it('换类型：Host.patterns → Method.methods 键不同 → 全清空（V 实播打回例：不得出现 Method=api.example.com,…）', async () => {
    const { wrapper, vm } = await mountTyped(['Host=api.example.com'])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Method')
    expect(vm.rows).toEqual(['Method='])
    const group = wrapper.find(`[data-testid="${argId('pred', 'methods')}"]`)
    expect(group.findAll('.scg-multi-btn.is-on').length, '方法位无任何选中 chip').toBe(0)
  })

  it('换类型：AddRequestHeader.name/value → SetRequestHeader.name/value 键同类型同 → 保留（V 实播打回例）', async () => {
    const { wrapper, vm } = await mountTyped(['AddRequestHeader=X-Foo, bar'], {
      kind: 'filter',
      capabilities: caps('filters', ['AddRequestHeader', 'SetRequestHeader'])
    })
    await wrapper.find(`select[data-testid="scg-filter-type-0-0"]`).setValue('SetRequestHeader')
    expect(vm.rows).toEqual(['SetRequestHeader=X-Foo, bar'])
  })

  it('可选尾参缺省省略（After 只填 1 位）；必填位空着仍为 typed（交给校验标红）', async () => {
    const { wrapper, vm } = await mountTyped([''])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Query')
    await inputEl(wrapper, argId('pred', 'param')).setValue('green')
    expect(vm.rows).toEqual(['Query=green'])
  })

  it('Path 行：单个 path 参数位 + note 文案随行显示（capabilities.note 优先）', async () => {
    const c = caps('predicates', ['Path'])
    ;(c.predicates as Array<{ name: string; supported: boolean; note?: string }>).forEach((p) => {
      if (p.name === 'Path') p.note = '落在路由的 path 字段：一条路由只能有一个 Path='
    })
    const { wrapper } = await mountTyped(['Path=/api/**'], { capabilities: c })
    expect((inputEl(wrapper, argId('pred', 'patterns')).element as HTMLInputElement).value).toBe('/api/**')
    expect(tid(wrapper, 'scg-pred-row-0-0').text()).toContain('落在路由的 path 字段')
  })

  it('Method：enum 多选按钮组，点选即重写为 Method=GET,POST 形态', async () => {
    const { wrapper, vm } = await mountTyped([''])
    await wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).setValue('Method')
    const group = () => wrapper.find(`[data-testid="${argId('pred', 'methods')}"]`)
    expect(group().exists(), '多选组容器带 arg testid').toBe(true)
    await group().find('[data-value="GET"]').trigger('click')
    expect(vm.rows).toEqual(['Method=GET'])
    await group().find('[data-value="POST"]').trigger('click')
    expect(vm.rows).toEqual(['Method=GET,POST'])
    await group().find('[data-value="GET"]').trigger('click')
    expect(vm.rows, '再点一次取消').toEqual(['Method=POST'])
  })

  it('过滤器布尔位：AddResponseHeader.override 选 false → 追加尾参 false；缺省省略', async () => {
    const { wrapper, vm } = await mountTyped(['AddResponseHeader=X-Foo, bar'], {
      kind: 'filter',
      capabilities: caps('filters', ['AddResponseHeader'])
    })
    const sel = wrapper.find(`select[data-testid="${argId('filter', 'override')}"]`)
    expect(sel.exists(), 'boolean 位渲染为选择器').toBe(true)
    expect((sel.element as HTMLSelectElement).value).toBe('')
    await sel.setValue('false')
    expect(vm.rows).toEqual(['AddResponseHeader=X-Foo, bar, false'])
    await sel.setValue('')
    expect(vm.rows, '缺省省略').toEqual(['AddResponseHeader=X-Foo, bar'])
  })

  it('无参过滤器（SaveSession）：无参数位，定义串就是名字', async () => {
    const { wrapper, vm } = await mountTyped([''], {
      kind: 'filter',
      capabilities: caps('filters', ['SaveSession'])
    })
    await wrapper.find(`select[data-testid="scg-filter-type-0-0"]`).setValue('SaveSession')
    expect(vm.rows).toEqual(['SaveSession'])
    expect(wrapper.findAll(`input[data-testid^="scg-filter-arg-0-0-"]`).length).toBe(0)
  })
})

describe('S13-U4-A — 原始串模式（解析不了退化，不丢用户文本）', () => {
  it('名字不在目录 → 只剩定义串输入 + rawtip 说明；类型下拉/参数位不渲染', async () => {
    const { wrapper } = await mountTyped(['Cookee=a,b'])
    expect(tid(wrapper, 'scg-pred-rawtip-0-0').exists(), 'rawtip 存在').toBe(true)
    expect(tid(wrapper, 'scg-pred-rawtip-0-0').text()).toContain('无法按类型编辑')
    expect(wrapper.find(`select[data-testid="scg-pred-type-0-0"]`).exists()).toBe(false)
    expect(inputEl(wrapper, 'scg-pred-0-0').exists()).toBe(true)
    expect((inputEl(wrapper, 'scg-pred-0-0').element as HTMLInputElement).value).toBe('Cookee=a,b')
  })

  it('实参个数超出目录参数位 → 同样退化原始串', async () => {
    const { wrapper } = await mountTyped(['Query=a,b,c'])
    expect(tid(wrapper, 'scg-pred-rawtip-0-0').exists()).toBe(true)
    expect((inputEl(wrapper, 'scg-pred-0-0').element as HTMLInputElement).value).toBe('Query=a,b,c')
  })

  it('typed 行手改成未知名 → 即时退化；改回目录名 → 恢复类型化', async () => {
    const { wrapper } = await mountTyped(['Cookie=chocolate'])
    await inputEl(wrapper, 'scg-pred-0-0').setValue('Cookee=chocolate')
    expect(tid(wrapper, 'scg-pred-rawtip-0-0').exists()).toBe(true)
    await inputEl(wrapper, 'scg-pred-0-0').setValue('Cookie=chocolate')
    expect(tid(wrapper, 'scg-pred-rawtip-0-0').exists()).toBe(false)
    expect((inputEl(wrapper, argId('pred', 'name')).element as HTMLInputElement).value).toBe('chocolate')
  })
})

describe('S13-U4-A — 即时校验四态 + fix 按钮 + pending/off', () => {
  // 结果键 kind 段 = 后端 scg-validate 的 'predicate'|'filter'（不是 testid 的 'pred'）
  const K = (d: string) => `predicate:${d}`

  it('OK → 绿点（data-status=ok）', async () => {
    const { wrapper } = await mountTyped(['Cookie=chocolate, ch.'], {
      capabilities: caps('predicates', ['Cookie']),
      map: new Map([[K('Cookie=chocolate, ch.'), result({ definition: 'Cookie=chocolate, ch.', name: 'Cookie', status: 'OK' })]])
    })
    expect(tid(wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('ok')
  })

  it('非 off 且无结果 → pending（灰点）', async () => {
    const { wrapper } = await mountTyped(['Cookie=chocolate'], {
      capabilities: caps('predicates', ['Cookie'])
    })
    expect(tid(wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('pending')
  })

  it('INVALID + suggestion → 红点 + message + fix 按钮；点击把名字替换为建议名', async () => {
    const { wrapper, vm } = await mountTyped(['Cookee=a'], {
      capabilities: caps('predicates', ['Cookie']),
      map: new Map([
        [
          K('Cookee=a'),
          result({ definition: 'Cookee=a', name: 'Cookee', status: 'INVALID', message: '未知的谓词名「Cookee」', suggestion: 'Cookie' })
        ]
      ])
    })
    expect(tid(wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('invalid')
    expect(tid(wrapper, 'scg-pred-msg-0-0').text()).toContain('Cookee')
    expect(tid(wrapper, 'scg-pred-fix-0-0').exists(), '有 suggestion 才有 fix').toBe(true)
    await tid(wrapper, 'scg-pred-fix-0-0').trigger('click')
    expect(vm.rows).toEqual(['Cookie=a'])
  })

  it('UNKNOWN + suggestion → 黄点 + fix 可用', async () => {
    const { wrapper } = await mountTyped(['Cooki=x'], {
      capabilities: caps('predicates', ['Cookie']),
      map: new Map([
        [K('Cooki=x'), result({ definition: 'Cooki=x', name: 'Cooki', status: 'UNKNOWN', message: '未知的谓词名「Cooki」', suggestion: 'Cookie' })]
      ])
    })
    expect(tid(wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('unknown')
    expect(tid(wrapper, 'scg-pred-fix-0-0').exists()).toBe(true)
  })

  it('UNSUPPORTED → 黄点 + reason + 「可用：<alternative>」，无 fix 按钮', async () => {
    const { wrapper } = await mountTyped(['CircuitBreaker=cbroute'], {
      kind: 'filter',
      capabilities: caps('filters', ['StripPrefix']),
      map: new Map([
        [
          'filter:CircuitBreaker=cbroute',
          result({
            kind: 'filter',
            definition: 'CircuitBreaker=cbroute',
            name: 'CircuitBreaker',
            status: 'UNSUPPORTED',
            message: '需要 CircuitBreakerFactory bean，定义串配不出来',
            alternative: '熔断插件（circuit-breaker）'
          })
        ]
      ])
    })
    expect(tid(wrapper, 'scg-filter-status-0-0').attributes('data-status')).toBe('unsupported')
    expect(tid(wrapper, 'scg-filter-msg-0-0').text()).toContain('CircuitBreakerFactory')
    expect(tid(wrapper, 'scg-filter-msg-0-0').text()).toContain('熔断插件（circuit-breaker）')
    expect(tid(wrapper, 'scg-filter-fix-0-0').exists(), 'UNSUPPORTED 无建议名 → 无 fix').toBe(false)
  })

  it('validate-off（capabilities 缺失 / degraded）→ 状态点 off', async () => {
    const missing = await mountTyped(['Path=/api/**'], { capabilities: null })
    expect(tid(missing.wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('off')
    const degraded = await mountTyped(['Path=/api/**'], {
      capabilities: { ...caps('predicates', ['Path']), degraded: true }
    })
    expect(tid(degraded.wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('off')
  })

  it('validate-off prop（composable 出错）→ 同样 off', async () => {
    const { wrapper } = await mountTyped(['Path=/api/**'], {
      capabilities: caps('predicates', ['Path']),
      off: true
    })
    expect(tid(wrapper, 'scg-pred-status-0-0').attributes('data-status')).toBe('off')
  })
})

/* ═══════════════ B 部分：useScgValidate ═══════════════ */

describe('S13-U4-B — useScgValidate（防抖 / 缓存 / 过期丢弃 / >100 / 卸载）', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    mocks.scgValidate.mockReset()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  async function loadComposable() {
    const mod = await import('../useScgValidate')
    return mod.useScgValidate
  }

  function okResults(payload: { predicates: string[]; filters: string[] }) {
    return {
      degraded: false,
      results: [
        ...payload.predicates.map((d) => ({ kind: 'predicate', definition: d, name: d.split('=')[0], status: 'OK', message: null, suggestion: null, alternative: null })),
        ...payload.filters.map((d) => ({ kind: 'filter', definition: d, name: d.split('=')[0], status: 'OK', message: null, suggestion: null, alternative: null }))
      ]
    }
  }

  it('400ms 防抖；只对非空定义串发请求；结果按 kind:definition 入表', async () => {
    mocks.scgValidate.mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okResults(payload))
    const useScgValidate = await loadComposable()
    const defs = reactive({ predicates: ['Path=/a'], filters: [] as string[] })
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: defs.predicates, filters: defs.filters }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(399)
    expect(mocks.scgValidate, '399ms 未发').not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    await flushPromises()
    expect(mocks.scgValidate, '400ms 到点发一次').toHaveBeenCalledTimes(1)
    expect(mocks.scgValidate.mock.calls[0][0]).toEqual({ predicates: ['Path=/a'], filters: [] })
    const vm = (w.vm as any).v
    expect(vm.results.value.get('predicate:Path=/a')?.status).toBe('OK')
    w.unmount()
  })

  it('同串缓存去重：重复串不重发；新串只发增量', async () => {
    mocks.scgValidate.mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okResults(payload))
    const useScgValidate = await loadComposable()
    const defs = reactive({ predicates: ['Path=/a'], filters: [] as string[] })
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: defs.predicates, filters: defs.filters }))
        return { v }
      },
      template: '<div />'
    })
    mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    expect(mocks.scgValidate).toHaveBeenCalledTimes(1)
    defs.predicates = ['Path=/a', 'Path=/a']
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    expect(mocks.scgValidate, '全部命中缓存 → 不发').toHaveBeenCalledTimes(1)
    defs.predicates = ['Path=/a', 'Host=b.com']
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    expect(mocks.scgValidate, '只发未缓存的增量').toHaveBeenCalledTimes(2)
    expect(mocks.scgValidate.mock.calls[1][0]).toEqual({ predicates: ['Host=b.com'], filters: [] })
  })

  it('过期结果丢弃：慢回包的第一轮不覆盖最后一轮', async () => {
    let resolveFirst: ((v: unknown) => void) | undefined
    mocks.scgValidate.mockImplementationOnce(
      () => new Promise((resolve) => { resolveFirst = resolve })
    )
    mocks.scgValidate.mockImplementationOnce(async (payload: { predicates: string[]; filters: string[] }) => okResults(payload))
    const useScgValidate = await loadComposable()
    const defs = reactive({ predicates: ['Path=/old'], filters: [] as string[] })
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: defs.predicates, filters: defs.filters }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400)
    defs.predicates = ['Path=/new']
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    const vm = (w.vm as any).v
    expect(vm.results.value.has('predicate:Path=/new')).toBe(true)
    resolveFirst?.({ degraded: false, results: [{ kind: 'predicate', definition: 'Path=/old', name: 'Path', status: 'INVALID', message: 'stale', suggestion: null, alternative: null }] })
    await flushPromises()
    expect(vm.results.value.has('predicate:Path=/old'), '第一轮（过期）结果不入表').toBe(false)
    w.unmount()
  })

  it('>100 条 → limitExceeded=true 且不发请求', async () => {
    mocks.scgValidate.mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okResults(payload))
    const useScgValidate = await loadComposable()
    const big = Array.from({ length: 101 }, (_, i) => `Path=/p${i}`)
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: big, filters: [] }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    expect((w.vm as any).v.limitExceeded.value).toBe(true)
    expect(mocks.scgValidate).not.toHaveBeenCalled()
    w.unmount()
  })

  it('卸载即失效：卸载后防抖到点不发请求', async () => {
    mocks.scgValidate.mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => okResults(payload))
    const useScgValidate = await loadComposable()
    const defs = reactive({ predicates: ['Path=/a'], filters: [] as string[] })
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: defs.predicates, filters: defs.filters }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    w.unmount()
    await vi.advanceTimersByTimeAsync(1000)
    await flushPromises()
    expect(mocks.scgValidate).not.toHaveBeenCalled()
  })

  it('请求失败（裸 Error = 网络层瞬时失败）→ 重试耗尽后 error 置文案、pending 清空（失败显式，不静默）', async () => {
    mocks.scgValidate.mockRejectedValue(new Error('校验服务不可用'))
    const useScgValidate = await loadComposable()
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: ['Path=/a'], filters: [] }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    // 裸 Error 无 status = 网络层错误 → 按瞬时处理：1 次首发 + 2 次自动重试全败才置 error
    await vi.advanceTimersByTimeAsync(400 + 1500 + 3000)
    await flushPromises()
    const vm = (w.vm as any).v
    expect(mocks.scgValidate, '瞬时语义下共 3 次调用').toHaveBeenCalledTimes(3)
    expect(vm.error.value).toContain('校验服务不可用')
    expect(vm.pending.value.size).toBe(0)
    w.unmount()
  })

  it('瞬时失败（10001）→ 保持 pending 自动重试：第二次成功，不经过 off、恰发 2 次', async () => {
    mocks.scgValidate
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(okResults({ predicates: ['Path=/a'], filters: [] }))
    const useScgValidate = await loadComposable()
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: ['Path=/a'], filters: [] }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    const vm = (w.vm as any).v
    expect(mocks.scgValidate).toHaveBeenCalledTimes(1)
    expect(vm.error.value, '瞬时失败不置 error（不闪 off）').toBe('')
    expect(vm.pending.value.has('predicate:Path=/a'), '失败串保持 pending（灰点校验中）').toBe(true)
    await vi.advanceTimersByTimeAsync(1500)
    await flushPromises()
    expect(mocks.scgValidate, '1.5s 退避后自动重试恰一次').toHaveBeenCalledTimes(2)
    expect(vm.error.value).toBe('')
    expect(vm.results.value.has('predicate:Path=/a')).toBe(true)
    expect(vm.pending.value.size).toBe(0)
    w.unmount()
  })

  it('连续 3 次瞬时失败 → 重试耗尽置 error（恰 3 次调用后不再重试）', async () => {
    mocks.scgValidate.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    const useScgValidate = await loadComposable()
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: ['Path=/a'], filters: [] }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400 + 1500 + 3000)
    await flushPromises()
    const vm = (w.vm as any).v
    expect(mocks.scgValidate, '初始 + 2 次自动重试 = 3 次').toHaveBeenCalledTimes(3)
    expect(vm.error.value).toContain('系统繁忙')
    expect(vm.pending.value.size).toBe(0)
    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()
    expect(mocks.scgValidate, '耗尽后不再自动重试').toHaveBeenCalledTimes(3)
    w.unmount()
  })

  it('确定性失败（10100 业务码）→ 立即置 error 不重试', async () => {
    mocks.scgValidate.mockRejectedValue(new BusinessError(10100, '批量上限'))
    const useScgValidate = await loadComposable()
    const host = defineComponent({
      setup() {
        const v = useScgValidate(() => ({ predicates: ['Path=/a'], filters: [] }))
        return { v }
      },
      template: '<div />'
    })
    const w = mount(host, { global: { plugins: [i18n] } })
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    const vm = (w.vm as any).v
    expect(mocks.scgValidate, '业务码失败不自动重试').toHaveBeenCalledTimes(1)
    expect(vm.error.value).toContain('批量上限')
    expect(vm.pending.value.size).toBe(0)
    await vi.advanceTimersByTimeAsync(5000)
    await flushPromises()
    expect(mocks.scgValidate).toHaveBeenCalledTimes(1)
    w.unmount()
  })
})

/* ═══════════════ C 部分：ScgRouteEditor 卡面 ═══════════════ */

describe('S13-U4-C — 卡面：即时校验可用性显式（off / >100 提示）', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.scgValidate.mockReset().mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: [
        ...payload.predicates.map((d: string) => ({ kind: 'predicate', definition: d, name: d.split('=')[0], status: 'OK', message: null, suggestion: null, alternative: null })),
        ...payload.filters.map((d: string) => ({ kind: 'filter', definition: d, name: d.split('=')[0], status: 'OK', message: null, suggestion: null, alternative: null }))
      ]
    }))
  })
  afterEach(() => vi.useRealTimers())

  function emptyRoute(): ScgRouteModel {
    return { name: 'demo', uri: 'http://u:8080', predicates: [], filters: [], order: 0, metadata: '' }
  }

  async function mountEditor(
    route: ScgRouteModel,
    props: { capabilities?: ScgCapabilities | null; capabilitiesError?: string } = {}
  ) {
    const mod = await import('@/views-v2/routes/ScgRouteEditor.vue')
    const Editor = mod.default
    const Host = defineComponent({
      components: { Editor },
      data: () => ({ route, caps: props.capabilities ?? null, capErr: props.capabilitiesError ?? '' }),
      template: `<Editor v-model="route" :index="0" :capabilities="caps" :capabilities-error="capErr" />`
    })
    return mount(Host, { global: { plugins: [i18n, ElementPlus] } })
  }

  it('capabilities 正常到位 → 不出 off 说明；行状态点非 off', async () => {
    vi.useFakeTimers()
    const w = await mountEditor(emptyRoute(), { capabilities: caps('predicates', ['Path']) })
    expect(tid(w, 'scg-validate-off').exists()).toBe(false)
    w.unmount()
  })

  it('capabilitiesError → 卡内一行说明「即时校验不可用：<原因>」（testid scg-validate-off）', async () => {
    vi.useFakeTimers()
    const w = await mountEditor(emptyRoute(), { capabilitiesError: '能力清单加载失败' })
    const note = tid(w, 'scg-validate-off')
    expect(note.exists()).toBe(true)
    expect(note.text()).toContain('即时校验不可用')
    expect(note.text()).toContain('能力清单加载失败')
    w.unmount()
  })

  it('>100 条 → scg-validate-limit 整卡一行提示，且不把请求发出去', async () => {
    vi.useFakeTimers()
    const route = emptyRoute()
    route.predicates = Array.from({ length: 101 }, (_, i) => `Path=/p${i}`)
    const w = await mountEditor(route, { capabilities: caps('predicates', ['Path']) })
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    expect(tid(w, 'scg-validate-limit').exists()).toBe(true)
    expect(mocks.scgValidate).not.toHaveBeenCalled()
    w.unmount()
  })
})

/* ═══════════════ D 部分：ScgRoutesForm 父层取一次 capabilities ═══════════════ */

describe('S13-U4-D — 父层取一次 capabilities 并下发', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.createRoutesBatch.mockReset().mockResolvedValue({ created: [] })
    mocks.canEdit.mockReturnValue(true)
    mocks.getScgCapabilities.mockReset()
  })

  async function mountForm(): Promise<VueWrapper<any>> {
    const mod = await import('@/views-v2/routes/ScgRoutesForm.vue')
    const Form = mod.default
    const stub = { template: '<div />' }
    const router: Router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/v2/routes/new', component: Form as any },
        { path: '/v2/routes', component: stub }
      ]
    })
    await router.push('/v2/routes/new')
    await router.isReady()
    return mount(Form, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  }

  it('getScgCapabilities 返回 degraded → 卡内出 scg-validate-off 说明', async () => {
    mocks.getScgCapabilities.mockResolvedValue({
      degraded: true,
      predicates: [{ name: 'Path', supported: true }],
      filters: [{ name: 'StripPrefix', supported: true }]
    })
    const w = await mountForm()
    await flushPromises()
    expect(mocks.getScgCapabilities).toHaveBeenCalledTimes(1)
    expect(tid(w, 'scg-validate-off').exists()).toBe(true)
    w.unmount()
  })

  it('getScgCapabilities 正常 → 不出 off 说明；行下拉收到 supported 名单', async () => {
    mocks.getScgCapabilities.mockResolvedValue({
      degraded: false,
      predicates: [{ name: 'Path', supported: true }, { name: 'Query', supported: false, reason: 'x' }],
      filters: [{ name: 'StripPrefix', supported: true }]
    })
    const w = await mountForm()
    await flushPromises()
    expect(tid(w, 'scg-validate-off').exists()).toBe(false)
    // 加一行谓词后，类型下拉选项 = 目录 ∩ supported（Query 在桩里 supported=false → 不进）
    await tid(w, 'scg-add-pred-0').trigger('click')
    await flushPromises()
    const opts = w
      .findAll('select[data-testid="scg-pred-type-0-0"] option')
      .map((o) => (o.element as HTMLOptionElement).value)
    expect(opts).toContain('Path')
    expect(opts, 'Query supported=false → 不进下拉').not.toContain('Query')
    w.unmount()
  })

  it('getScgCapabilities 拒绝 → 显式 off（不静默）', async () => {
    mocks.getScgCapabilities.mockRejectedValue(new Error('网络断了'))
    const w = await mountForm()
    await flushPromises()
    expect(tid(w, 'scg-validate-off').exists()).toBe(true)
    w.unmount()
  })
})

/* ═══════════════ E 部分：真实 composable → 行状态点（V 实播打回的键错位回归钉）═══════════════
 * A 部分的四态用例手写 validateMap（键曾与组件同错），抓不住「pred≠predicate」键错位；
 * 本段挂 ScgRouteEditor 走真实 useScgValidate（防抖真跑、结果键由 mock scgValidate 按
 * 后端真实 kind='predicate'|'filter' 返回），钉死「结果必须落到行上」。 */

describe('S13-U4-E — 集成：真实 useScgValidate → 行状态点（键错位回归钉）', () => {
  /** 按定义串查表的 scgValidate mock：结果 kind 用后端真实值（'predicate'|'filter'） */
  function tableImpl(table: Record<string, Partial<ScgValidateResult> & { status: ScgValidateResult['status'] }>) {
    const row = (kind: 'predicate' | 'filter', d: string): ScgValidateResult => ({
      kind,
      definition: d,
      name: d.split('=')[0],
      message: null,
      suggestion: null,
      alternative: null,
      ...(table[d] ?? {}),
      status: table[d]?.status ?? 'OK'
    })
    return async (payload: { predicates: string[]; filters: string[] }) => ({
      degraded: false,
      results: [
        ...payload.predicates.map((d) => row('predicate', d)),
        ...payload.filters.map((d) => row('filter', d))
      ]
    })
  }

  const okCaps: ScgCapabilities = {
    degraded: false,
    predicates: [
      { name: 'Host', supported: true },
      { name: 'Cookie', supported: true }
    ],
    filters: [
      { name: 'StripPrefix', supported: true },
      { name: 'CircuitBreaker', supported: false, reason: '需要 CircuitBreakerFactory bean', alternative: '熔断插件（circuit-breaker）' }
    ]
  }

  function routeWith(preds: string[], filters: string[] = []): ScgRouteModel {
    return { name: 'demo', uri: 'http://u:8080', predicates: preds, filters, order: 0, metadata: '' }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    vi.useFakeTimers()
    mocks.scgValidate.mockReset()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  async function mountEditorRoute(route: ScgRouteModel) {
    const mod = await import('@/views-v2/routes/ScgRouteEditor.vue')
    const Editor = mod.default
    const Host = defineComponent({
      components: { Editor },
      data: () => ({ route, caps: okCaps }),
      template: `<Editor v-model="route" :index="0" :capabilities="caps" />`
    })
    const w = mount(Host, { global: { plugins: [i18n, ElementPlus] } })
    // 防抖 400ms 到点 → 真实 composable 发请求 → 结果按 kind:definition 入表 → 行状态点变色
    await vi.advanceTimersByTimeAsync(400)
    await flushPromises()
    return w
  }

  it('谓词 OK：scgValidate 返回 kind=predicate → scg-pred-status-0-0 变 ok（曾恒 pending 的键错位）', async () => {
    mocks.scgValidate.mockImplementation(tableImpl({}))
    const w = await mountEditorRoute(routeWith(['Host=api.example.com']))
    expect(mocks.scgValidate, '真实 composable 已发请求').toHaveBeenCalled()
    expect(tid(w, 'scg-pred-status-0-0').attributes('data-status')).toBe('ok')
    w.unmount()
  })

  it('过滤器 OK：kind=filter → scg-filter-status-0-0 变 ok', async () => {
    mocks.scgValidate.mockImplementation(tableImpl({}))
    const w = await mountEditorRoute(routeWith([], ['StripPrefix=1']))
    expect(tid(w, 'scg-filter-status-0-0').attributes('data-status')).toBe('ok')
    w.unmount()
  })

  it('INVALID + suggestion：红点 + msg + fix 按钮，点击改名为 Cookie', async () => {
    mocks.scgValidate.mockImplementation(tableImpl({
      'Cookee=a': { kind: 'predicate', status: 'INVALID', name: 'Cookee', message: '未知的谓词名「Cookee」', suggestion: 'Cookie' }
    }))
    const w = await mountEditorRoute(routeWith(['Cookee=a']))
    expect(tid(w, 'scg-pred-status-0-0').attributes('data-status')).toBe('invalid')
    expect(tid(w, 'scg-pred-msg-0-0').text()).toContain('Cookee')
    expect(tid(w, 'scg-pred-fix-0-0').exists()).toBe(true)
    await tid(w, 'scg-pred-fix-0-0').trigger('click')
    expect((w.vm as any).route.predicates).toEqual(['Cookie=a'])
    w.unmount()
  })

  it('UNKNOWN + suggestion：黄点（近似名建议）', async () => {
    mocks.scgValidate.mockImplementation(tableImpl({
      'Cooki=x': { kind: 'predicate', status: 'UNKNOWN', name: 'Cooki', message: '未知的谓词名「Cooki」', suggestion: 'Cookie' }
    }))
    const w = await mountEditorRoute(routeWith(['Cooki=x']))
    expect(tid(w, 'scg-pred-status-0-0').attributes('data-status')).toBe('unknown')
    expect(tid(w, 'scg-pred-fix-0-0').exists()).toBe(true)
    w.unmount()
  })

  it('UNSUPPORTED（supported=false 名）：黄点 + 可用替代指引，无 fix', async () => {
    mocks.scgValidate.mockImplementation(tableImpl({
      'CircuitBreaker=cbroute': {
        kind: 'filter', status: 'UNSUPPORTED', name: 'CircuitBreaker',
        message: '需要 CircuitBreakerFactory bean，定义串配不出来', alternative: '熔断插件（circuit-breaker）'
      }
    }))
    const w = await mountEditorRoute(routeWith([], ['CircuitBreaker=cbroute']))
    expect(tid(w, 'scg-filter-status-0-0').attributes('data-status')).toBe('unsupported')
    expect(tid(w, 'scg-filter-msg-0-0').text()).toContain('熔断插件（circuit-breaker）')
    expect(tid(w, 'scg-filter-fix-0-0').exists()).toBe(false)
    w.unmount()
  })
})

/* ═══════════════ E2：瞬时失败重试 + 说明可点手动重试（实播第二轮打回的粘死 off 回归钉）═══ */

describe('S13-U4-E2 — 瞬时失败重试与手动重试（scg-validate-off 可点）', () => {
  const okCaps: ScgCapabilities = {
    degraded: false,
    predicates: [{ name: 'Host', supported: true }],
    filters: [{ name: 'StripPrefix', supported: true }]
  }

  function routeWith(preds: string[]): ScgRouteModel {
    return { name: 'demo', uri: 'http://u:8080', predicates: preds, filters: [], order: 0, metadata: '' }
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    vi.useFakeTimers()
    mocks.scgValidate.mockReset()
  })
  afterEach(() => {
    vi.useRealTimers()
  })

  it('3 次瞬时失败（10001）→ off 说明可点（role=button）→ 点击手动重试成功 → 行 ok、说明消失', async () => {
    const mod = await import('@/views-v2/routes/ScgRouteEditor.vue')
    const Editor = mod.default
    mocks.scgValidate
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockImplementation(async (payload: { predicates: string[]; filters: string[] }) => ({
        degraded: false,
        results: payload.predicates.map((d) => ({
          kind: 'predicate', definition: d, name: d.split('=')[0], status: 'OK',
          message: null, suggestion: null, alternative: null
        }))
      }))
    const Host = defineComponent({
      components: { Editor },
      data: () => ({ route: routeWith(['Host=api.example.com']), caps: okCaps }),
      template: `<Editor v-model="route" :index="0" :capabilities="caps" />`
    })
    const w = mount(Host, { global: { plugins: [i18n, ElementPlus] } })
    // 防抖首发 + 两次自动重试（1.5s、3s）全部瞬时失败 → 重试耗尽置 error
    await vi.advanceTimersByTimeAsync(400 + 1500 + 3000)
    await flushPromises()
    expect(mocks.scgValidate, '初始 + 2 次自动重试').toHaveBeenCalledTimes(3)
    const note = tid(w, 'scg-validate-off')
    expect(note.exists(), '重试耗尽 → off 说明显式').toBe(true)
    expect(note.attributes('role')).toBe('button')
    expect(tid(w, 'scg-pred-status-0-0').attributes('data-status')).toBe('off')
    // 手动重试：点击说明 → 强制重发 → 成功 → 行 ok、说明消失
    await note.trigger('click')
    await flushPromises()
    expect(mocks.scgValidate, '点击即手动重发（无防抖等待）').toHaveBeenCalledTimes(4)
    expect(tid(w, 'scg-pred-status-0-0').attributes('data-status')).toBe('ok')
    expect(tid(w, 'scg-validate-off').exists(), '成功后 error 清空、说明消失').toBe(false)
    w.unmount()
  })
})
