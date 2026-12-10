/**
 * S25-F2a-T：PluginPickerDialog（泳道「从市场添加」选择器共用组件）契约测试。
 * 自 Chain.vue 抽出（纯展示；判态 / 落位编排归父组件），先红后绿。
 *
 * ── 公开 API 契约（S25-F2b 拓扑侧栏按此使用）────────────────────────────────
 * props: { open: boolean; title: string（父组件拼好传入）; busy: boolean;
 *          items: Array<{ plugin_id: string; plugin_name: string; description?: string;
 *                        state: 'none' | 'added' | 'override' }>;
 *          testidPrefix?: string（缺省 'chn'） }
 * emits: update:open(boolean)；add(pluginId: string)
 *
 * ── 行为钉（与 Chain.test.ts 的 chn-add-picker / chn-pick-* 段一一对应）──────
 * 1. 行三态：added → 置灰行（is-muted）+ chn-pick-added-{id}「已添加」标记、无添加钮；
 *    override → chn-pick-override-{id} 覆盖标记 + 添加钮文案 pickOverrideAdd；
 *    none → 添加钮文案 pickAdd，无标记。
 * 2. 目录空 → pickerEmpty 空态、无任何 pick 行。
 * 3. 添加钮 → add(plugin_id)；busy=true → 钮禁用。
 * 4. 取消 → update:open(false)。范围说明句（pickScopeNote）恒在场。
 * 5. testidPrefix 跟随（缺省 chn-）。
 */
import { describe, it, expect } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import PluginPickerDialog from '@/views-v2/plugins/components/PluginPickerDialog.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

type PickState = 'none' | 'added' | 'override'

function item(pluginId: string, over: { plugin_name?: string; description?: string; state?: PickState } = {}) {
  return {
    plugin_id: pluginId,
    plugin_name: over.plugin_name ?? pluginId,
    description: over.description ?? '',
    state: over.state ?? ('none' as PickState)
  }
}

function factory(over: { open?: boolean; title?: string; busy?: boolean; testidPrefix?: string; items?: ReturnType<typeof item>[] } = {}) {
  const wrapper: VueWrapper<any> = mount(PluginPickerDialog, {
    props: {
      open: over.open ?? false,
      title: over.title ?? '共享段 · 添加插件',
      items: over.items ?? [],
      busy: over.busy ?? false,
      ...(over.testidPrefix !== undefined ? { testidPrefix: over.testidPrefix } : {})
    },
    global: { plugins: [ElementPlus, i18n] }
  })
  return wrapper
}

async function open(w: VueWrapper<any>, over: Record<string, unknown> = {}) {
  await w.setProps({ open: true, ...over })
  await flushPromises()
}

// ── i18n 复用既有 key，不新增文案（契约）──────────────────────────────────
const PICKER_KEYS = ['addPickerTitle', 'pickScopeNote', 'pickerEmpty', 'pickOverrideTag', 'pickAdded', 'pickAdd', 'pickOverrideAdd']
  .map((k) => `v2.chain.${k}`)

describe('PluginPickerDialog — i18n 复用既有 key（S25-F2a，不新增文案）', () => {
  it.each(PICKER_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('PluginPickerDialog — 渲染（第 1 / 4 条）', () => {
  it('open=false 不渲染 chn-add-picker；open=true 渲染弹窗体 + 父组件传入的标题 + 范围说明句', async () => {
    const w = factory()
    expect(one(w, 'chn-add-picker').exists()).toBe(false)
    await open(w, { title: '路由段 · 添加插件' })
    expect(one(w, 'chn-add-picker').exists()).toBe(true)
    expect(w.find('.fc-dialog__title').text()).toBe('路由段 · 添加插件')
    expect(one(w, 'chn-add-picker').text()).toContain(t('v2.chain.pickScopeNote'))
    expect(one(w, 'chn-picker-cancel').exists()).toBe(true)
  })

  it('行三态：added 置灰「已添加」无添加钮；override 覆盖标记 + 覆盖文案可点；none 普通「添加」', async () => {
    const w = factory()
    await open(w, {
      items: [
        item('sign', { plugin_name: '签名校验', description: 'HMAC 签名防重放', state: 'added' }),
        item('jwt', { plugin_name: 'JWT 鉴权', description: 'token 校验', state: 'override' }),
        item('cache', { plugin_name: '缓存', state: 'none' })
      ]
    })
    // added：置灰行 + 标记，无添加钮
    const grey = one(w, 'chn-pick-added-sign')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickAdded'))
    expect(grey.classes()).toContain('pick-flag')
    expect(one(w, 'chn-pick-sign').exists()).toBe(false)
    const mutedRow = w.find('[data-testid="chn-pick-added-sign"]').element.closest('.picker-row')
    expect(mutedRow?.classList.contains('is-muted')).toBe(true)
    // override：标记 + 按钮覆盖文案
    const flag = one(w, 'chn-pick-override-jwt')
    expect(flag.exists()).toBe(true)
    expect(flag.text()).toContain(t('v2.chain.pickOverrideTag'))
    const overrideBtn = one(w, 'chn-pick-jwt')
    expect(overrideBtn.exists()).toBe(true)
    expect(overrideBtn.text()).toContain(t('v2.chain.pickOverrideAdd'))
    // none：普通添加钮，无任何标记
    expect(one(w, 'chn-pick-override-cache').exists()).toBe(false)
    expect(one(w, 'chn-pick-added-cache').exists()).toBe(false)
    const noneBtn = one(w, 'chn-pick-cache')
    expect(noneBtn.text()).toContain(t('v2.chain.pickAdd'))
    // 描述行随 item.description 在场/缺席
    expect(one(w, 'chn-add-picker').text()).toContain('HMAC 签名防重放')
  })

  it('目录空 → pickerEmpty 空态，无任何 pick 行', async () => {
    const w = factory()
    await open(w, { items: [] })
    expect(one(w, 'chn-add-picker').text()).toContain(t('v2.chain.pickerEmpty'))
    expect(w.find('[data-testid^="chn-pick-"]').exists()).toBe(false)
  })
})

describe('PluginPickerDialog — add / busy / cancel（第 3 / 4 条）', () => {
  it('点添加 → add(plugin_id) 恰一次（不带其它参数）', async () => {
    const w = factory()
    await open(w, { items: [item('cache', { plugin_name: '缓存' })] })
    await one(w, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(w.emitted('add')).toEqual([['cache']])
  })

  it('busy=true → 添加钮禁用（点按不 emit）', async () => {
    const w = factory()
    await open(w, { items: [item('cache')], busy: true })
    const btn = one(w, 'chn-pick-cache')
    expect((btn.element as HTMLButtonElement).disabled).toBe(true)
    await btn.trigger('click')
    await flushPromises()
    expect(w.emitted('add')).toBeUndefined()
    await w.setProps({ busy: false })
    await flushPromises()
    expect((one(w, 'chn-pick-cache').element as HTMLButtonElement).disabled).toBe(false)
  })

  it('added 行无添加钮（busy 无从作用）；取消 → update:open(false)', async () => {
    const w = factory()
    await open(w, { items: [item('sign', { state: 'added' })] })
    expect(one(w, 'chn-pick-sign').exists()).toBe(false)
    await one(w, 'chn-picker-cancel').trigger('click')
    await flushPromises()
    expect(w.emitted('update:open')).toEqual([[false]])
  })
})

describe('PluginPickerDialog — testidPrefix（第 5 条，S25-F2b 侧栏复用）', () => {
  it('前缀跟随：{prefix}-add-picker / {prefix}-pick-* / {prefix}-pick-{added|override}-* / {prefix}-picker-cancel', async () => {
    const w = factory({ testidPrefix: 'pnl' })
    await open(w, {
      items: [
        item('sign', { state: 'added' }),
        item('jwt', { state: 'override' }),
        item('cache')
      ]
    })
    for (const tid of ['pnl-add-picker', 'pnl-pick-added-sign', 'pnl-pick-override-jwt', 'pnl-pick-jwt', 'pnl-pick-cache', 'pnl-picker-cancel']) {
      expect(one(w, tid).exists(), `应渲染 ${tid}`).toBe(true)
    }
    expect(one(w, 'chn-add-picker').exists()).toBe(false)
  })
})
