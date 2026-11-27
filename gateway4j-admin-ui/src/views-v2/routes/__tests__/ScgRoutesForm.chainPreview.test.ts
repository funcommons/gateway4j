/**
 * S13-U2-T：新建页「实时链路预览」测试（先红，RED 留原文）。
 *
 * 票面第 3 条：每张路由卡里放一条紧凑链路条（RouteChainStrip，testid 前缀 scg-chain-<ri>），
 * 随输入即时反映真实执行顺序：
 *   客户端 › 匹配 › SCG 过滤器（请求方向，逐个成节点，行序=执行序）› 转发 › 上游 › 响应
 *   （响应方向的过滤器挂在「响应」节点上；新建页无插件信息 → 不画插件节点，
 *   链路条旁附说明「过滤器先于插件执行（请求方向）」如实表达执行顺序）
 * 警示档（is-warning）：
 *   - 匹配节点：既无 Path= 又无任何谓词 →「没有任何匹配条件，发布后该路由不会生效」
 *     （引擎对无 path 且无谓词的路由不注册，已核实）
 *   - 上游节点：uri 不合法（空 / 非 http(s):// 完整地址）→ 警示
 * i18n（票面第 4 条 + 链路预览新增，zh-CN/en-US 同步）：
 *   predicatesHint / filtersHint / chainFilterNote / chainNoMatch / chainUriInvalid
 *
 * 挂载方式与 ScgRoutesForm.test.ts 同基座（mock API/权限/toast/FcYamlEditor），
 * 既有三套新建页测试零改动；本文件只断言新增的链路预览行为与文案。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  createRoutesBatch: vi.fn(),
  toast: { success: vi.fn(), error: vi.fn(), warning: vi.fn(), info: vi.fn() },
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/routes', () => ({
  createRoutesBatch: mocks.createRoutesBatch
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
const t = (key: string) => String(dig(zhCN, key))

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
async function setInput(w: VueWrapper<any>, id: string, value: string) {
  await inputEl(w, id).setValue(value)
}
/** 链路条节点 testid 序（前缀匹配 → DOM 序） */
const chainNodeIds = (w: VueWrapper<any>, ri: number): string[] =>
  w
    .findAll(`[data-testid^="scg-chain-${ri}-node-"]`)
    .map((n) => n.attributes('data-testid'))
    .filter((id): id is string => id != null)
const nodeOf = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.createRoutesBatch.mockReset().mockResolvedValue({ created: [] })
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n：新增 key 双语存在（铁律 6）──────────────────────────────────────
describe('S13-U2 — 链路预览 i18n key 双语存在（zh-CN 与 en-US 同步）', () => {
  it.each([
    'v2.scg.predicatesHint',
    'v2.scg.filtersHint',
    'v2.scg.chainFilterNote',
    'v2.scg.chainNoMatch',
    'v2.scg.chainUriInvalid'
  ])('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 节点顺序 = 真实执行顺序 ──────────────────────────────────────────────
describe('S13-U2 — 实时链路预览：节点顺序与组成（无插件节点）', () => {
  it('缺省空卡：客户端›匹配›转发›上游›响应（无插件、无过滤器节点）；每卡带说明「过滤器先于插件执行（请求方向）」', async () => {
    const { wrapper } = await factory()
    expect(tid(wrapper, 'scg-chain-0-flow').exists(), '路由卡内必须有链路条').toBe(true)
    expect(chainNodeIds(wrapper, 0)).toEqual([
      'scg-chain-0-node-client',
      'scg-chain-0-node-match',
      'scg-chain-0-node-forward',
      'scg-chain-0-node-upstream',
      'scg-chain-0-node-response'
    ])
    // 新建页没有插件信息 → 不画插件节点
    expect(chainNodeIds(wrapper, 0).some((id) => id.includes('plugin'))).toBe(false)
    // 如实表达执行顺序：过滤器先于插件执行（请求方向）
    expect(tid(wrapper, 'scg-route-0').text()).toContain(t('v2.scg.chainFilterNote'))
  })

  it('添加第二条路由 → 独立链路条 scg-chain-1（前缀随 ri）', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-route').trigger('click')
    expect(tid(wrapper, 'scg-chain-1-flow').exists()).toBe(true)
    expect(chainNodeIds(wrapper, 1)[0]).toBe('scg-chain-1-node-client')
  })
})

// ── 匹配节点：Path 与其余谓词 ────────────────────────────────────────────
describe('S13-U2 — 实时链路预览：匹配节点（Path + 其余谓词逐条）', () => {
  it('Path 出现在匹配节点 sub；其余谓词逐条小字列出；有匹配条件 → 无警示', async () => {
    const { wrapper } = await factory()
    await setInput(wrapper, 'scg-uri-0', 'http://user-service:8080')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-1', 'Host=api.example.com')

    const match = nodeOf(wrapper, 'scg-chain-0-node-match')
    expect(match.find('.dtl-chain-sub').text()).toBe('/api/**')
    const lines = match.findAll('.dtl-chain-line').map((l) => l.text())
    expect(lines).toEqual(['Host=api.example.com'])
    expect(lines.join('\n')).not.toContain('Path=/api/**')
    expect(match.find('.dtl-chain-chip').classes()).toContain('is-match')
    expect(match.find('.dtl-chain-chip').classes()).not.toContain('is-warning')
  })

  it('无 Path= 但有其余谓词 → 谓词逐条小字列出，仍无警示', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Host=api.example.com')

    const match = nodeOf(wrapper, 'scg-chain-0-node-match')
    expect(match.find('.dtl-chain-sub').exists()).toBe(false)
    expect(match.findAll('.dtl-chain-line').map((l) => l.text())).toEqual(['Host=api.example.com'])
    expect(match.find('.dtl-chain-chip').classes()).not.toContain('is-warning')
  })

  it('既无 Path= 又无任何谓词 → 匹配节点警示色 + 说明「没有任何匹配条件，发布后该路由不会生效」', async () => {
    const { wrapper } = await factory()
    const match = nodeOf(wrapper, 'scg-chain-0-node-match')
    expect(match.find('.dtl-chain-chip').classes()).toContain('is-warning')
    expect(match.text()).toContain(t('v2.scg.chainNoMatch'))

    // 补上任意谓词 → 警示消失
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    expect(nodeOf(wrapper, 'scg-chain-0-node-match').find('.dtl-chain-chip').classes())
      .not.toContain('is-warning')
    expect(nodeOf(wrapper, 'scg-chain-0-node-match').text()).not.toContain(t('v2.scg.chainNoMatch'))
  })

  it('只输入空白谓词行 = 无匹配条件（警示不消失，与提交校验同口径）', async () => {
    const { wrapper } = await factory()
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', '   ')
    expect(nodeOf(wrapper, 'scg-chain-0-node-match').find('.dtl-chain-chip').classes())
      .toContain('is-warning')
  })
})

// ── 上游节点：uri 合法性 ─────────────────────────────────────────────────
describe('S13-U2 — 实时链路预览：上游节点（uri 不合法警示）', () => {
  it('uri 为空 → 上游节点警示色 + 说明；填入合法 uri → 恢复上游染色并显示地址', async () => {
    const { wrapper } = await factory()
    const upstream = nodeOf(wrapper, 'scg-chain-0-node-upstream')
    expect(upstream.find('.dtl-chain-chip').classes()).toContain('is-warning')
    expect(upstream.text()).toContain(t('v2.scg.chainUriInvalid'))

    await setInput(wrapper, 'scg-uri-0', 'http://user-service:8080')
    const ok = nodeOf(wrapper, 'scg-chain-0-node-upstream')
    expect(ok.find('.dtl-chain-chip').classes()).toContain('is-upstream')
    expect(ok.find('.dtl-chain-chip').classes()).not.toContain('is-warning')
    expect(ok.find('.dtl-chain-sub').text()).toBe('http://user-service:8080')
    expect(ok.text()).not.toContain(t('v2.scg.chainUriInvalid'))
  })

  it('uri 缺 scheme → 警示色（与提交校验 ^https?://\\S+$ 同口径）', async () => {
    const { wrapper } = await factory()
    await setInput(wrapper, 'scg-uri-0', 'user-service:8080')
    expect(nodeOf(wrapper, 'scg-chain-0-node-upstream').find('.dtl-chain-chip').classes())
      .toContain('is-warning')
  })
})

// ── 过滤器：请求方向成节点、响应方向挂响应节点 ────────────────────────────
describe('S13-U2 — 实时链路预览：过滤器按作用方向归类（最小静态表）', () => {
  interface RowSpec {
    input: string
    value: string
  }
  async function fillFilters(wrapper: VueWrapper<any>, rows: RowSpec[]) {
    for (const row of rows) {
      await tid(wrapper, 'scg-add-filter-0').trigger('click')
      await setInput(wrapper, row.input, row.value)
    }
  }

  it('请求方向过滤器逐个成节点，夹在匹配与转发之间，行序=执行序（顺序保持）', async () => {
    const { wrapper } = await factory()
    await setInput(wrapper, 'scg-uri-0', 'http://user-service:8080')
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    await setInput(wrapper, 'scg-pred-0-0', 'Path=/api/**')
    await fillFilters(wrapper, [
      { input: 'scg-filter-0-0', value: 'StripPrefix=1' },
      { input: 'scg-filter-0-1', value: 'AddRequestHeader=X-Foo, bar' }
    ])

    expect(chainNodeIds(wrapper, 0)).toEqual([
      'scg-chain-0-node-client',
      'scg-chain-0-node-match',
      'scg-chain-0-node-filter-0',
      'scg-chain-0-node-filter-1',
      'scg-chain-0-node-forward',
      'scg-chain-0-node-upstream',
      'scg-chain-0-node-response'
    ])
    const f0 = nodeOf(wrapper, 'scg-chain-0-node-filter-0')
    expect(f0.find('.dtl-chain-label').text()).toBe('StripPrefix')
    expect(f0.find('.dtl-chain-sub').text()).toBe('1')
    const f1 = nodeOf(wrapper, 'scg-chain-0-node-filter-1')
    expect(f1.find('.dtl-chain-label').text()).toBe('AddRequestHeader')
    expect(f1.find('.dtl-chain-sub').text()).toBe('X-Foo, bar')
  })

  it('行序调整 → 链路条即时反映新执行序（节点键钉住行号，标签随行序换位）', async () => {
    const { wrapper } = await factory()
    await fillFilters(wrapper, [
      { input: 'scg-filter-0-0', value: 'StripPrefix=1' },
      { input: 'scg-filter-0-1', value: 'AddRequestHeader=X-Foo, bar' }
    ])
    await tid(wrapper, 'scg-filter-up-0-1').trigger('click')
    // 行序换位后执行序 = [AddRequestHeader, StripPrefix]：filter 节点键钉住行号
    // （filter-0=第 0 行，与详情页 plugin-<id> 同语义），标签按新执行序排列
    expect(chainNodeIds(wrapper, 0).slice(2, 4)).toEqual([
      'scg-chain-0-node-filter-0',
      'scg-chain-0-node-filter-1'
    ])
    expect(nodeOf(wrapper, 'scg-chain-0-node-filter-0').find('.dtl-chain-label').text())
      .toBe('AddRequestHeader')
    expect(nodeOf(wrapper, 'scg-chain-0-node-filter-1').find('.dtl-chain-label').text())
      .toBe('StripPrefix')
  })

  it('响应方向过滤器挂在「响应」节点上（逐条小字），不产生独立链路节点', async () => {
    const { wrapper } = await factory()
    await fillFilters(wrapper, [
      { input: 'scg-filter-0-0', value: 'AddRequestHeader=X-Foo, bar' },
      { input: 'scg-filter-0-1', value: 'AddResponseHeader=X-Trace, 1' },
      { input: 'scg-filter-0-2', value: 'StripPrefix=1' },
      { input: 'scg-filter-0-3', value: 'SetResponseHeader=X-Frame, DENY' }
    ])

    // 请求方向只有 filter-0 / filter-2 两个节点（响应方向的 1/3 不成节点）
    expect(chainNodeIds(wrapper, 0).filter((id) => id.includes('node-filter'))).toEqual([
      'scg-chain-0-node-filter-0',
      'scg-chain-0-node-filter-2'
    ])
    const response = nodeOf(wrapper, 'scg-chain-0-node-response')
    expect(response.findAll('.dtl-chain-line').map((l) => l.text())).toEqual([
      'AddResponseHeader=X-Trace, 1',
      'SetResponseHeader=X-Frame, DENY'
    ])
  })

  it('空白行既不成请求方向节点、也不进响应节点列表（sanitizeDefinitions 同口径）', async () => {
    const { wrapper } = await factory()
    await fillFilters(wrapper, [
      { input: 'scg-filter-0-0', value: 'StripPrefix=1' },
      { input: 'scg-filter-0-1', value: '   ' }
    ])
    expect(chainNodeIds(wrapper, 0).filter((id) => id.includes('node-filter')))
      .toEqual(['scg-chain-0-node-filter-0'])
    expect(nodeOf(wrapper, 'scg-chain-0-node-response').findAll('.dtl-chain-line').length).toBe(0)
  })
})

// ── 说明文案（票面第 4 条：谓词区 / 过滤器区标题旁）─────────────────────────
describe('S13-U2 — 谓词区 / 过滤器区标题旁说明文案', () => {
  it('谓词区标题旁：「决定哪些请求进入这条路由，全部满足才命中」', async () => {
    const { wrapper } = await factory()
    const heads = wrapper.findAll('.scg-rows-head')
    expect(heads.length).toBeGreaterThanOrEqual(2)
    expect(heads[0].text()).toContain(t('v2.scg.fieldPredicates'))
    expect(heads[0].text()).toContain(t('v2.scg.predicatesHint'))
  })

  it('过滤器区标题旁：「命中后对请求或响应做的改写，自上而下执行」', async () => {
    const { wrapper } = await factory()
    const heads = wrapper.findAll('.scg-rows-head')
    expect(heads[1].text()).toContain(t('v2.scg.fieldFilters'))
    expect(heads[1].text()).toContain(t('v2.scg.filtersHint'))
  })
})
