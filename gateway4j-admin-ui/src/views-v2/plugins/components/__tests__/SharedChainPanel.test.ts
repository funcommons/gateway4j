/**
 * S26-F4a T（写测试，先红为预期）：路由拓扑右侧固定面板的「插件链（共享段）」配置面板——
 * 自包含组件 SharedChainPanel.vue（自己取数、自己发写请求），链页共享段泳道语义逐项落进面板。
 * 历史脉络：S14-1 链页共享段视图 → S24-U2 位置模型 → S25-F2a 抽共用弹窗组件 →
 * S26-F4a 本票把共享段管理做成独立面板组件（接进路由拓扑页由后续票做）。
 *
 * ── 组件契约（本文件即契约，C 步按此实现）────────────────────────────────
 * props: { testidPrefix?: string（缺省 'scp'） }
 * emits: changed（任一写成功，父据此重拉拓扑与路由清单）/ openChain（去链页，无参）
 * 取数：listGlobalChain() + listPlugins({page:1,pageSize:200}) + listBuiltinTypes()；
 *       共享段失败 → scp-error + scp-retry；定义行 / 目录失败软降级（同链页口径）；
 *       loadEpoch 丢弃过期响应（快速重拉不被旧响应覆盖）。
 * 段隔离：本面板只做共享段写操作——绝不 import / 调用 bindPlugin / unbindPlugin /
 *        updateBinding / sortRoutePlugins。
 * 链页共享段同款语义（事实源 Chain.vue 共享段泳道）：
 * - 顺序 = ENABLED 按 sort 升序在前、DISABLED 置灰排尾（状态分桶）；↑↓ 提交全量
 *   binding_ids（sortGlobalChain，新序 = 显示序互换、恰 1 个入参），失败重拉回滚。
 * - 定义总开关 = enablePlugin / disablePlugin(定义行主键)（停用 confirm(danger)、
 *   启用直发），对所有位置生效；开关 testid = 定义行主键，与卡片 binding_id 刻意错位。
 * - 位置配置 = PlacementConfigDialog → updateGlobalPlacement(binding_id, {binding_config})
 *   → 重拉按 binding_id 回读生效配置（位置被并发移出 → 弹窗关闭）；失败弹窗保持、不重拉。
 * - 移出共享段 = confirm(danger)（链页同款文案）→ removeGlobalPlacement(binding_id)
 *   （只删位置、定义保留）；失败重拉回滚。
 * - 添加 = PluginPickerDialog（共享段判态两态：已在共享段 = added 置灰无钮，其余 none）→
 *   ensureDefinitionRow（无定义先 createPlugin 恰五键）→ placeGlobal(行主键) → 重拉。
 * - 每次写成功：重拉本面板 + emit changed；写失败：错误条（e.message）。
 * - 权限：canEdit('plugin') false → 只读（无开关 / ↑↓ / 位置配置 / 移出 / 添加；
 *   「在插件链页打开」只读导航保留）。
 *
 * ── testid 全表（前缀缺省 scp；弹窗内 testid 由共用弹窗组件按前缀派生）──────────
 * scp-panel / scp-error / scp-retry / scp-action-error / scp-open-chain
 * scp-card-{binding_id}（data-state='enabled'|'disabled'）/ scp-stage-{binding_id} /
 * scp-switch-{定义行主键} / scp-up-{binding_id} / scp-down-{binding_id} /
 * scp-placecfg-{binding_id} / scp-remove-{binding_id} / scp-add / scp-forward（段尾收束行）
 * 弹窗：scp-placecfg-dialog/input/error/effective/cancel/save、scp-add-picker、
 * scp-pick-{type_id} / scp-pick-added-{type_id}、scp-picker-cancel
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  listGlobalChain: vi.fn(),
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalChain: vi.fn(),
  placeGlobal: vi.fn(),
  updateGlobalPlacement: vi.fn(),
  removeGlobalPlacement: vi.fn(),
  createPlugin: vi.fn(),
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  updateBinding: vi.fn(),
  sortRoutePlugins: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/components-v2/editor/FcCodeEditor.vue', () => ({
  default: {
    name: 'FcCodeEditor',
    inheritAttrs: false,
    props: { modelValue: { type: String, default: '' }, disabled: Boolean, rows: Number, ariaLabel: String },
    emits: ['update:modelValue'],
    template: `<div class="cde-stub"><textarea v-bind="$attrs" :value="modelValue" :disabled="disabled" @input="$emit('update:modelValue', $event.target.value)"></textarea></div>`
  }
}))

vi.mock('@/api/plugins', () => ({
  listGlobalChain: mocks.listGlobalChain,
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalChain: mocks.sortGlobalChain,
  placeGlobal: mocks.placeGlobal,
  updateGlobalPlacement: mocks.updateGlobalPlacement,
  removeGlobalPlacement: mocks.removeGlobalPlacement,
  createPlugin: mocks.createPlugin
}))
// 段隔离哨兵的运行时面：组件不许 import / 调用路由段写接口（mock 只为断言 not-called）
vi.mock('@/api/routes', () => ({
  bindPlugin: mocks.bindPlugin,
  unbindPlugin: mocks.unbindPlugin,
  updateBinding: mocks.updateBinding,
  sortRoutePlugins: mocks.sortRoutePlugins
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

// 段隔离哨兵：本面板对路由段必须零写操作——用 import 探测钉死（绿 = 组件源码没有引入这些名）
import { readFileSync } from 'fs'
import { resolve } from 'path'
import SharedChainPanel from '@/views-v2/plugins/components/SharedChainPanel.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

// dig: 按点路径取 locale 值；undefined = key 缺失（RoutePluginPanel.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

// ── fixtures（RoutePluginPanel.test.ts 同构：定义行主键与 binding_id 刻意错位；
//    不拿 rate-limiter 当「启用」对象——S26-F4 票面约束）─────────────────────

type DefFixture = {
  plugin_id: string
  id?: string
  plugin_name?: string
  status?: 'ENABLED' | 'DISABLED'
  plugin_type?: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
}

function makeDef(f: DefFixture) {
  return {
    id: f.id ?? f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_id: f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    status: f.status ?? 'ENABLED',
    config: '{}',
    remark: ''
  }
}

function pageOf(records: ReturnType<typeof makeDef>[]) {
  return { records, total: records.length, size: 200, current: 1, pages: 1 }
}

function defaultDefs() {
  return [
    makeDef({ plugin_id: 'sign', plugin_name: '签名校验' }),
    makeDef({ plugin_id: 'logging', plugin_name: '日志采样' }),
    makeDef({ plugin_id: 'tracing', plugin_name: '链路追踪', status: 'DISABLED' }),
    makeDef({ plugin_id: '81', plugin_name: '路由JWT校验' })
  ]
}

type SharedFixture = {
  binding_id: string
  plugin_id: string
  plugin_name?: string
  plugin_status?: 'ENABLED' | 'DISABLED'
  sort_order?: number
  stages?: string[]
  binding_config?: string
  effective_config?: string
}

function makeShared(f: SharedFixture) {
  return {
    binding_id: f.binding_id,
    route_id: null,
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_type: 'BUILTIN',
    plugin_status: f.plugin_status ?? 'ENABLED',
    sort_order: f.sort_order ?? 1,
    binding_config: f.binding_config ?? '{}',
    effective_config: f.effective_config ?? '{}',
    stages: f.stages ?? []
  }
}

/** 共享段：b-sign(1) → b-logging(2) ENABLED 在前；b-tracing(0, DISABLED) 更小 sort 也置灰排尾 */
function defaultSharedChain() {
  return [
    makeShared({ binding_id: 'b-sign', plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1, stages: ['PRE'] }),
    makeShared({ binding_id: 'b-logging', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 2, stages: ['PRE', 'POST'] }),
    makeShared({ binding_id: 'b-tracing', plugin_id: 'tracing', plugin_name: '链路追踪', plugin_status: 'DISABLED', sort_order: 0 })
  ]
}

function makeBuiltinType(pluginId: string, over: { plugin_name?: string; stages?: Array<'PRE' | 'POST'>; description?: string } = {}) {
  return {
    plugin_id: pluginId,
    plugin_name: over.plugin_name ?? pluginId,
    stages: over.stages ?? ['PRE'],
    description: over.description ?? '',
    config_schema: {}
  }
}

/** 目录：sign / logging（共享段已放 → added）、81（有定义未放 → none）、cache（无定义 → 走 createPlugin 分支） */
function defaultBuiltinTypes() {
  return [
    makeBuiltinType('sign', { plugin_name: '签名校验', stages: ['PRE'], description: 'HMAC 签名' }),
    makeBuiltinType('logging', { plugin_name: '日志采样', stages: ['PRE', 'POST'] }),
    makeBuiltinType('81', { plugin_name: '路由JWT校验' }),
    makeBuiltinType('cache', { plugin_name: '缓存', stages: ['PRE', 'POST'], description: '响应缓存' })
  ]
}

async function factory(props: Record<string, unknown> = {}) {
  const wrapper = mount(SharedChainPanel, {
    props: { ...props },
    global: { plugins: [ElementPlus, createPinia(), i18n] }
  })
  await flushPromises()
  return wrapper
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
/** 卡序（scp-card-* 的 binding_id 按 DOM 序） */
const cardIds = (w: VueWrapper<any>) =>
  w.findAll('[data-testid^="scp-card-"]').map((c) => (c.attributes('data-testid') ?? '').replace('scp-card-', ''))

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listGlobalChain.mockReset().mockImplementation(() => Promise.resolve({ chain: defaultSharedChain().map((r) => ({ ...r })) }))
  mocks.listPlugins.mockReset().mockImplementation(() => Promise.resolve(pageOf(defaultDefs().map((r) => ({ ...r })))))
  mocks.listBuiltinTypes.mockReset().mockImplementation(() => Promise.resolve(defaultBuiltinTypes()))
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalChain.mockReset().mockResolvedValue({})
  mocks.placeGlobal.mockReset().mockResolvedValue({})
  mocks.updateGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.removeGlobalPlacement.mockReset().mockResolvedValue({})
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.updateBinding.mockReset().mockResolvedValue({})
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

// ── i18n：v2.sharedChainPanel.* 新 key 双语存在（铁律 6）────────────────
const KEYS = ['title', 'subtitle', 'openChain', 'add', 'loadFailed', 'moveUp', 'moveDown', 'tailNote']
  .map((k) => `v2.sharedChainPanel.${k}`)

describe('v2 sharedChainPanel — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 段隔离哨兵（S26-F4 票面：本面板只做共享段写操作）─────────────────────
describe('S26-F4a — 段隔离：共享段面板零路由段写操作', () => {
  it('组件源码不引入 bindPlugin / unbindPlugin / updateBinding / sortRoutePlugins', () => {
    // 剥掉块注释与模板注释后再查（头注释里可能以文字提到被禁接口名，不算引用）
    const raw = readFileSync(resolve(__dirname, '../../components/SharedChainPanel.vue'), 'utf-8')
    const source = raw.replace(/\/\*[\s\S]*?\*\//g, '').replace(/<!--[\s\S]*?-->/g, '')
    for (const banned of ['bindPlugin', 'unbindPlugin', 'updateBinding', 'sortRoutePlugins']) {
      expect(source.includes(banned), `共享段面板源码不得引用路由段写接口 ${banned}`).toBe(false)
    }
  })

  it('运行时哨兵：任一渲染/写路径都绝不调用路由段写接口', async () => {
    const w = await factory()
    await one(w, 'scp-add').trigger('click')
    await flushPromises()
    await one(w, 'scp-pick-cache').trigger('click')
    await flushPromises()
    await one(w, 'scp-card-b-sign').trigger('dragstart')
    await one(w, 'scp-card-b-logging').trigger('dragover')
    await one(w, 'scp-card-b-logging').trigger('drop')
    await flushPromises()
    await one(w, 'scp-placecfg-b-sign').trigger('click')
    await flushPromises()
    await one(w, 'scp-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()
    expect(mocks.updateBinding).not.toHaveBeenCalled()
    expect(mocks.sortRoutePlugins).not.toHaveBeenCalled()
    w.unmount()
  })
})

// ── 取数与渲染 ───────────────────────────────────────────────────────────
describe('S26-F4a — 取数与渲染', () => {
  it('mount 即拉三源（global-chain + plugins 全量 + builtin-types）；头部出标题与数量；根 testid scp-panel', async () => {
    const w = await factory()
    expect(one(w, 'scp-panel').exists(), '根元素应带 scp-panel').toBe(true)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledWith({ page: 1, pageSize: 200 })
    expect(mocks.listBuiltinTypes).toHaveBeenCalledTimes(1)
    expect(one(w, 'scp-panel').text()).toContain(t('v2.sharedChainPanel.title'))
    expect(one(w, 'scp-count').text()).toBe('3')
    w.unmount()
  })

  it('卡片顺序 = ENABLED 按 sort 升序在前、DISABLED 置灰排尾；名称 / 阶段徽章 / data-state；开关 testid = 定义行主键', async () => {
    const w = await factory()
    // 状态分桶：b-sign(1) → b-logging(2) → b-tracing(DISABLED, sort 0 也排尾)
    expect(cardIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    expect(one(w, 'scp-card-b-sign').text()).toContain('签名校验')
    expect(one(w, 'scp-card-b-sign').attributes('data-state')).toBe('enabled')
    const cTracing = one(w, 'scp-card-b-tracing')
    expect(cTracing.attributes('data-state')).toBe('disabled')
    expect(cTracing.text()).not.toContain(t('v2.chain.disabledLabel'))
    // 阶段徽章 = 位置行内联 stages：b-sign PRE → 前置；b-logging 双向 → 前后；tracing 空 → 不渲染
    expect(one(w, 'scp-stage-b-sign').text()).toContain(t('v2.chain.stagePre'))
    expect(one(w, 'scp-stage-b-logging').text()).toContain(t('v2.chain.stageAround'))
    expect(one(w, 'scp-stage-b-tracing').exists()).toBe(false)
    // 开关 testid = 定义行主键（与卡片 binding_id 刻意错位，传错即红）
    expect(one(w, 'scp-switch-sign').exists()).toBe(true)
    expect(one(w, 'scp-switch-logging').exists()).toBe(true)
    expect(one(w, 'scp-switch-tracing').exists()).toBe(true)
    w.unmount()
  })

  it('极简面板不渲染冗余说明与段尾提示行', async () => {
    const w = await factory()
    expect(one(w, 'scp-forward').exists()).toBe(false)
    w.unmount()
  })
})

// ── 写操作：定义总开关 ───────────────────────────────────────────────────
describe('S26-F4a — 定义总开关（enable/disablePlugin 定义行主键）', () => {
  it('启用（停用定义的开关）：scp-switch-tracing → enablePlugin(\'tracing\')、无 confirm → 重拉 + emit changed；不调 disablePlugin', async () => {
    const w = await factory()
    expect(one(w, 'scp-switch-tracing').exists()).toBe(true)
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-switch-tracing').trigger('click')
    await flushPromises()
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('tracing')
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.fcConfirm).not.toHaveBeenCalled()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('停用需确认：scp-switch-sign → confirm(danger) → disablePlugin(\'sign\')；取消确认 → 不发请求', async () => {
    const w = await factory()
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-switch-sign').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.disablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.disablePlugin).toHaveBeenCalledWith('sign')
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()

    const w2 = await factory()
    mocks.disablePlugin.mockClear()
    mocks.fcConfirm.mockResolvedValue(false)
    await one(w2, 'scp-switch-logging').trigger('click')
    await flushPromises()
    expect(mocks.disablePlugin, 'confirm 拒绝 → 不发请求').not.toHaveBeenCalled()
    expect(w2.emitted('changed')).toBeUndefined()
    w2.unmount()
  })

  it('启停失败 → scp-action-error（e.message）+ 不 emit changed', async () => {
    mocks.enablePlugin.mockRejectedValueOnce(new Error('enable rejected'))
    const w = await factory()
    await one(w, 'scp-switch-tracing').trigger('click')
    await flushPromises()
    expect(one(w, 'scp-action-error').text()).toContain('enable rejected')
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })
})

// ── 写操作：拖拽排序（sortGlobalChain 全量 binding_ids）──────────────────
describe('S26-F4a — 拖拽排序（sortGlobalChain 全量显示序）', () => {
  it('拖拽首卡到次卡 → sortGlobalChain([\'b-logging\',\'b-sign\',\'b-tracing\'])（恰 1 个入参）→ 重拉 + emit changed', async () => {
    const w = await factory()
    expect(one(w, 'scp-card-b-sign').attributes('draggable')).toBe('true')
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-card-b-sign').trigger('dragstart')
    await one(w, 'scp-card-b-logging').trigger('dragover')
    await one(w, 'scp-card-b-logging').trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).toHaveBeenCalledTimes(1)
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith(['b-logging', 'b-sign', 'b-tracing'])
    expect(mocks.sortGlobalChain.mock.calls[0]).toHaveLength(1)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('拖拽尾卡到次卡 → 新序 [\'b-sign\',\'b-tracing\',\'b-logging\']；排序失败 → 重拉回滚 + scp-action-error（e.message）+ 不 emit changed', async () => {
    const w = await factory()
    await one(w, 'scp-card-b-tracing').trigger('dragstart')
    await one(w, 'scp-card-b-logging').trigger('dragover')
    await one(w, 'scp-card-b-logging').trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalChain).toHaveBeenCalledWith(['b-sign', 'b-tracing', 'b-logging'])
    w.unmount()

    const w2 = await factory()
    mocks.sortGlobalChain.mockRejectedValueOnce(new Error('sort rejected'))
    await one(w2, 'scp-card-b-tracing').trigger('dragstart')
    await one(w2, 'scp-card-b-logging').trigger('dragover')
    await one(w2, 'scp-card-b-logging').trigger('drop')
    await flushPromises()
    expect(one(w2, 'scp-action-error').text()).toContain('sort rejected')
    expect(cardIds(w2), '失败应回滚为重拉后的权威序').toEqual(['b-sign', 'b-logging', 'b-tracing'])
    expect(w2.emitted('changed')).toBeUndefined()
    w2.unmount()
  })
})

// ── 写操作：位置配置 ─────────────────────────────────────────────────────
describe('S26-F4a — 位置配置（PlacementConfigDialog，链页共享段卡同款编排）', () => {
  async function openPlaceCfg(w: VueWrapper<any>, tid: string) {
    expect(one(w, tid).exists(), `应有位置配置钮 ${tid}`).toBe(true)
    await one(w, tid).trigger('click')
    await flushPromises()
    expect(one(w, 'scp-placecfg-dialog').exists(), '应渲染位置配置弹窗').toBe(true)
  }

  it('打开：回填 binding_config + 生效配置只读区；保存 → updateGlobalPlacement(binding_id, {binding_config}) → 重拉回读生效配置、弹窗保持、emit changed', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'scp-placecfg-b-sign')
    const input = w.find('textarea[data-testid="scp-placecfg-input"], input[data-testid="scp-placecfg-input"]')
    expect((input.element as HTMLInputElement).value).toBe('{}')
    expect(one(w, 'scp-placecfg-effective').text()).toContain('{}')
    // 保存成功后的重拉返回更新后的行（binding_config 落库 + 生效配置合并）
    mocks.listGlobalChain.mockResolvedValue({
      chain: [
        makeShared({ binding_id: 'b-sign', plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1, stages: ['PRE'], binding_config: '{"rate":5}', effective_config: '{"mode":"strict","rate":5}' }),
        makeShared({ binding_id: 'b-logging', plugin_id: 'logging', plugin_name: '日志采样', sort_order: 2, stages: ['PRE', 'POST'] }),
        makeShared({ binding_id: 'b-tracing', plugin_id: 'tracing', plugin_name: '链路追踪', plugin_status: 'DISABLED', sort_order: 0 })
      ]
    })
    mocks.listGlobalChain.mockClear()
    await input.setValue('{"rate":5}')
    await one(w, 'scp-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledTimes(1)
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledWith('b-sign', { binding_config: '{"rate":5}' })
    // 弹窗保持打开 + 生效配置刷新 + 文本换成落库值
    expect(one(w, 'scp-placecfg-dialog').exists()).toBe(true)
    expect(one(w, 'scp-placecfg-effective').text()).toContain('{"mode":"strict","rate":5}')
    expect((w.find('textarea[data-testid="scp-placecfg-input"], input[data-testid="scp-placecfg-input"]').element as HTMLInputElement).value).toBe('{"rate":5}')
    expect(one(w, 'scp-placecfg-error').exists()).toBe(false)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('保存成功但位置已被并发移出（重拉无此 binding_id）→ 弹窗关闭 + emit changed', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'scp-placecfg-b-sign')
    mocks.listGlobalChain.mockResolvedValue({ chain: defaultSharedChain().filter((i) => i.binding_id !== 'b-sign') })
    await one(w, 'scp-placecfg-save').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).toHaveBeenCalledTimes(1)
    expect(one(w, 'scp-placecfg-dialog').exists(), '位置行已消失 → 弹窗应关闭').toBe(false)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('写接口失败 → scp-placecfg-error（e.message）+ 弹窗保持 + 不重拉 + 不 emit changed', async () => {
    mocks.updateGlobalPlacement.mockRejectedValueOnce(new Error('placement rejected'))
    const w = await factory()
    await openPlaceCfg(w, 'scp-placecfg-b-sign')
    await w.find('textarea[data-testid="scp-placecfg-input"], input[data-testid="scp-placecfg-input"]').setValue('{"rate":5}')
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-placecfg-save').trigger('click')
    await flushPromises()
    expect(one(w, 'scp-placecfg-error').exists()).toBe(true)
    expect(one(w, 'scp-placecfg-error').text()).toContain('placement rejected')
    expect(one(w, 'scp-placecfg-dialog').exists()).toBe(true)
    expect(mocks.listGlobalChain).not.toHaveBeenCalled()
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })

  it('取消 → 不发写接口、弹窗退场', async () => {
    const w = await factory()
    await openPlaceCfg(w, 'scp-placecfg-b-sign')
    await one(w, 'scp-placecfg-cancel').trigger('click')
    await flushPromises()
    expect(mocks.updateGlobalPlacement).not.toHaveBeenCalled()
    expect(one(w, 'scp-placecfg-dialog').exists()).toBe(false)
    w.unmount()
  })
})

// ── 写操作：移出共享段 ───────────────────────────────────────────────────
describe('S26-F4a — 移出共享段（removeGlobalPlacement，只删位置定义保留）', () => {
  it('confirm(danger)（链页同款文案）→ removeGlobalPlacement(binding_id) → 重拉 + emit changed', async () => {
    const w = await factory()
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-remove-b-logging').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: t('v2.chain.removeSharedConfirmTitle'),
      content: t('v2.chain.removeSharedConfirmText')
    }))
    expect(mocks.removeGlobalPlacement).toHaveBeenCalledTimes(1)
    expect(mocks.removeGlobalPlacement).toHaveBeenCalledWith('b-logging')
    expect(mocks.disablePlugin, '移出只删位置，绝不碰定义行').not.toHaveBeenCalled()
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('取消确认 → 不发请求；失败 → 重拉回滚 + scp-action-error（e.message）+ 不 emit changed', async () => {
    const w = await factory()
    mocks.fcConfirm.mockResolvedValue(false)
    await one(w, 'scp-remove-b-logging').trigger('click')
    await flushPromises()
    expect(mocks.removeGlobalPlacement, 'confirm 拒绝 → 不发请求').not.toHaveBeenCalled()
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()

    const w2 = await factory()
    mocks.fcConfirm.mockResolvedValue(true)
    mocks.removeGlobalPlacement.mockRejectedValueOnce(new Error('remove rejected'))
    await one(w2, 'scp-remove-b-sign').trigger('click')
    await flushPromises()
    expect(one(w2, 'scp-action-error').text()).toContain('remove rejected')
    expect(cardIds(w2), '失败应回滚为重拉后的权威序').toEqual(['b-sign', 'b-logging', 'b-tracing'])
    expect(w2.emitted('changed')).toBeUndefined()
    w2.unmount()
  })
})

// ── 写操作：添加（选择器判态 = 链页共享段两态）───────────────────────────
describe('S26-F4a — 添加插件（选择器判态 = 链页共享段两态）', () => {
  it('点 scp-add → scp-add-picker；已在共享段的目录项置灰「已添加」（无添加钮）；其余可添加', async () => {
    const w = await factory()
    await one(w, 'scp-add').trigger('click')
    await flushPromises()
    expect(one(w, 'scp-add-picker').exists(), '选择器应打开').toBe(true)
    expect(one(w, 'scp-pick-added-sign').exists(), '已在共享段 → 置灰「已添加」').toBe(true)
    expect(one(w, 'scp-pick-added-sign').text()).toContain(t('v2.chain.pickAdded'))
    expect(one(w, 'scp-pick-sign').exists(), 'added 态无添加钮').toBe(false)
    expect(one(w, 'scp-pick-added-logging').exists()).toBe(true)
    expect(one(w, 'scp-pick-81').exists(), '有定义未在共享段 → 可添加').toBe(true)
    expect(one(w, 'scp-pick-cache').exists(), '无定义 → 可添加').toBe(true)
    w.unmount()
  })

  it('无定义目录项（cache）→ 先 createPlugin（恰五键、无 scope/sort_order）再 placeGlobal(新行主键)；成功重拉 + 关选择器 + emit changed', async () => {
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const w = await factory()
    mocks.listGlobalChain.mockClear()
    await one(w, 'scp-add').trigger('click')
    await flushPromises()
    await one(w, 'scp-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    const payload = mocks.createPlugin.mock.calls[0][0] as Record<string, unknown>
    expect(payload).toMatchObject({ plugin_id: 'cache', plugin_name: '缓存', plugin_type: 'BUILTIN', status: 'ENABLED', config: '{}' })
    expect(Object.keys(payload).sort()).toEqual(['config', 'plugin_id', 'plugin_name', 'plugin_type', 'status'])
    expect(mocks.placeGlobal).toHaveBeenCalledTimes(1)
    expect(mocks.placeGlobal).toHaveBeenCalledWith('95')
    expect(mocks.placeGlobal.mock.calls[0]).toHaveLength(1)
    expect(mocks.listGlobalChain).toHaveBeenCalledTimes(1)
    expect(one(w, 'scp-add-picker').exists()).toBe(false)
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('已有定义未在共享段（81）→ 直接 placeGlobal(行主键)，不 createPlugin', async () => {
    const w = await factory()
    await one(w, 'scp-add').trigger('click')
    await flushPromises()
    await one(w, 'scp-pick-81').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.placeGlobal).toHaveBeenCalledTimes(1)
    expect(mocks.placeGlobal).toHaveBeenCalledWith('81')
    expect(w.emitted('changed')).toBeDefined()
    w.unmount()
  })

  it('placeGlobal 失败 → scp-action-error（e.message）+ 选择器保持 + 不 emit changed', async () => {
    mocks.placeGlobal.mockRejectedValueOnce(new Error('place rejected'))
    const w = await factory()
    await one(w, 'scp-add').trigger('click')
    await flushPromises()
    await one(w, 'scp-pick-81').trigger('click')
    await flushPromises()
    expect(one(w, 'scp-action-error').exists()).toBe(true)
    expect(one(w, 'scp-action-error').text()).toContain('place rejected')
    expect(one(w, 'scp-add-picker').exists()).toBe(true)
    expect(w.emitted('changed')).toBeUndefined()
    w.unmount()
  })
})

// ── 失败态、软降级、竞态与权限 ───────────────────────────────────────────
describe('S26-F4a — 失败态、软降级、竞态与权限', () => {
  it('加载失败（listGlobalChain reject）→ scp-error + scp-retry，不白屏；重试成功 → 错误条退场、卡片渲染', async () => {
    mocks.listGlobalChain.mockRejectedValueOnce(new Error('chain down'))
    const w = await factory()
    expect(one(w, 'scp-error').exists(), '失败应出面板内错误条').toBe(true)
    expect(one(w, 'scp-error').text()).toContain(t('v2.sharedChainPanel.loadFailed'))
    expect(one(w, 'scp-retry').exists()).toBe(true)
    expect(one(w, 'scp-card-b-sign').exists()).toBe(false)
    await one(w, 'scp-retry').trigger('click')
    await flushPromises()
    expect(one(w, 'scp-error').exists()).toBe(false)
    expect(cardIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    w.unmount()
  })

  it('定义行 / 目录软降级：listPlugins、listBuiltinTypes 失败不拖垮面板（无 scp-error，卡片照常渲染）', async () => {
    mocks.listPlugins.mockRejectedValueOnce(new Error('plugins down'))
    mocks.listBuiltinTypes.mockRejectedValueOnce(new Error('types down'))
    const w = await factory()
    expect(one(w, 'scp-error').exists()).toBe(false)
    expect(cardIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    w.unmount()
  })

  it('快速重拉不被过期响应覆盖：重试①的慢响应晚到，不得覆盖重试②的数据（loadEpoch 丢弃过期响应）', async () => {
    mocks.listGlobalChain.mockRejectedValueOnce(new Error('chain down'))
    const w = await factory()
    expect(one(w, 'scp-error').exists()).toBe(true)
    // 对象容器承载延迟 resolve（直接 let 变量会被 TS 收窄成 never 不可调）
    const slow: { resolve: ((v: unknown) => void) | null } = { resolve: null }
    mocks.listGlobalChain.mockImplementationOnce(() => new Promise((res) => { slow.resolve = res }))
    await one(w, 'scp-retry').trigger('click')
    await flushPromises()
    // 重试②：快响应（默认数据集）
    await one(w, 'scp-retry').trigger('click')
    await flushPromises()
    expect(cardIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    // 慢的重试①此刻才到（数据集不同）——不得覆盖重试②的数据
    slow.resolve?.({ chain: [makeShared({ binding_id: 'b-x', plugin_id: 'sign', plugin_name: '签名校验', sort_order: 1 })] })
    await flushPromises()
    expect(cardIds(w), '过期响应不得覆盖新数据').toEqual(['b-sign', 'b-logging', 'b-tracing'])
    w.unmount()
  })

  it('无权限（canEdit=false）→ 无开关 / ↑↓ / 位置配置 / 移出 / 添加，卡片照常只读渲染；「在插件链页打开」保留（只读导航）', async () => {
    mocks.canEdit.mockReturnValue(false)
    const w = await factory()
    expect(w.find('[data-testid^="scp-switch-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="scp-up-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="scp-down-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="scp-placecfg-"]').exists()).toBe(false)
    expect(w.find('[data-testid^="scp-remove-"]').exists()).toBe(false)
    expect(one(w, 'scp-add').exists()).toBe(false)
    expect(cardIds(w)).toEqual(['b-sign', 'b-logging', 'b-tracing'])
    w.unmount()
  })
})
