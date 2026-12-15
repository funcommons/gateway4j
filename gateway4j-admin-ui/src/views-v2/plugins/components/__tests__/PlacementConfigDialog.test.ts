/**
 * S25-F2a-T：PlacementConfigDialog（位置配置弹窗共用组件）契约测试。
 * 自 Chain.vue 抽出（纯展示 + 输入校验；编排归父组件），先红后绿。
 *
 * ── 公开 API 契约（S25-F2b 拓扑侧栏按此使用）────────────────────────────────
 * props: { open: boolean; name: string; bindingConfig: string; effectiveConfig: string;
 *          saving: boolean; saveError: string; testidPrefix?: string（缺省 'chn'） }
 * emits: update:open(boolean)；save(value: string) —— 只在文本合法时发出
 *        （空文本发 '{}'，其余发 trim 后的原文）
 *
 * ── 行为钉（与 Chain.test.ts 的 chn-placecfg-* 段一一对应，语义逐项随迁）──────
 * 1. 打开：文本 = bindingConfig（缺省 ''），生效配置只读区 = effectiveConfig，无错误。
 * 2. 输入即校验（S24-U3b）：空 = '{}' 合法；其余必须 JSON.parse 出普通对象
 *    （数组 / 标量 / null 非法）——非法立刻出 -placecfg-error，改回合法即清除。
 * 3. save 只在合法时发出（空文本发 '{}'）；非法点保存不发出。
 * 4. saveError（父组件写接口失败信息）：到达即展示；文本任何一次真实变化即被覆盖
 *    （改回合法清除、改成非法换校验错误）；saveError 到达后又成功回读
 *    （父组件更新 bindingConfig → 文本跟随）→ 错误位清空。
 * 5. open 由 false → true：文本与错误从 props 重置（上次会话的输入与 saveError 不泄漏）。
 * 6. open 为 true 期间父组件更新 bindingConfig → 文本跟随换成新值。
 * 7. testidPrefix：全部 testid 跟随前缀（缺省 chn-）。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const getBuiltinSchemaMock = vi.hoisted(() => vi.fn())
vi.mock('@/api/plugins', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/plugins')>()
  return { ...actual, getBuiltinSchema: getBuiltinSchemaMock }
})
vi.mock('@/components-v2/editor/FcCodeEditor.vue', () => ({
  default: {
    name: 'FcCodeEditor',
    inheritAttrs: false,
    props: { modelValue: { type: String, default: '' }, disabled: Boolean, rows: Number, ariaLabel: String },
    emits: ['update:modelValue'],
    template: `<div class="cde-stub"><textarea v-bind="$attrs" :value="modelValue" :disabled="disabled" @input="$emit('update:modelValue', $event.target.value)"></textarea></div>`
  }
}))

import PlacementConfigDialog from '@/views-v2/plugins/components/PlacementConfigDialog.vue'

beforeEach(() => {
  getBuiltinSchemaMock.mockReset()
  getBuiltinSchemaMock.mockResolvedValue({ config_schema: {} })
})

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))
// S24-U3b：字面 {} 在文案里写作 {'{}'}，还原运行时渲染结果再对照
const renderedZh = (key: string) => String(dig(zhCN, key)).replace(/\{'([^']*)'\}/g, '$1')

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

interface FactoryOver {
  open?: boolean
  pluginTypeId?: string | null
  bindingConfig?: string
  effectiveConfig?: string
  saving?: boolean
  saveError?: string
  testidPrefix?: string
}

function factory(over: FactoryOver = {}) {
  const wrapper: VueWrapper<any> = mount(PlacementConfigDialog, {
    props: {
      open: over.open ?? false,
      name: '签名校验',
      ...(over.pluginTypeId !== undefined ? { pluginTypeId: over.pluginTypeId } : {}),
      bindingConfig: over.bindingConfig ?? '{}',
      effectiveConfig: over.effectiveConfig ?? '{}',
      saving: over.saving ?? false,
      saveError: over.saveError ?? '',
      ...(over.testidPrefix !== undefined ? { testidPrefix: over.testidPrefix } : {})
    },
    global: { plugins: [ElementPlus, i18n] }
  })
  return wrapper
}

/** 打开弹窗（open=false mount → setProps true，模拟父组件 openPlaceCfg） */
async function open(w: VueWrapper<any>, over: FactoryOver = {}) {
  await w.setProps({ open: true, ...over })
  await flushPromises()
}

async function setBody(w: VueWrapper<any>, text: string) {
  await w.find('textarea[data-testid="chn-placecfg-input"]').setValue(text)
  await flushPromises()
}

// ── i18n 复用既有 key，不新增文案（契约）──────────────────────────────────
const PCFG_KEYS = ['placeCfg', 'placeCfgTitle', 'placeCfgHint', 'placeCfgInput', 'placeCfgEffective', 'placeCfgInvalid']
  .map((k) => `v2.chain.${k}`)

describe('PlacementConfigDialog — i18n 复用既有 key（S25-F2a，不新增文案）', () => {
  it.each(PCFG_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

describe('PlacementConfigDialog — 渲染与打开重置（第 1 / 5 条）', () => {
  it('open=false 不渲染任何 placecfg testid；open=true 渲染弹窗体 + 标题带插件名 + 说明句', async () => {
    const w = factory()
    expect(one(w, 'chn-placecfg-dialog').exists()).toBe(false)
    await open(w)
    expect(one(w, 'chn-placecfg-dialog').exists()).toBe(true)
    expect(w.find('.el-dialog__title').text())
      .toBe(String(dig(zhCN, 'v2.chain.placeCfgTitle')).replace('{name}', '签名校验'))
    expect(one(w, 'chn-placecfg-dialog').text()).toContain(renderedZh('v2.chain.placeCfgHint'))
  })

  it('打开：文本 = bindingConfig，生效配置只读区 = effectiveConfig，取消/保存在场，无错误位', async () => {
    const w = factory()
    await open(w, { bindingConfig: '{"rate":5}', effectiveConfig: '{"mode":"strict","rate":5}' })
    const input = w.find('textarea[data-testid="chn-placecfg-input"]')
    expect(input.exists()).toBe(true)
    expect((input.element as HTMLInputElement).value).toBe('{"rate":5}')
    expect(one(w, 'chn-placecfg-effective').text()).toContain('{"mode":"strict","rate":5}')
    expect(one(w, 'chn-placecfg-cancel').exists()).toBe(true)
    expect(one(w, 'chn-placecfg-save').exists()).toBe(true)
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })

  it('bindingConfig 缺省文本（打开即空白输入框 = 原 placeCfgText 卡值 ?? \'\' 随迁）', async () => {
    const w = factory()
    await open(w, { bindingConfig: '' })
    const input = w.find('textarea[data-testid="chn-placecfg-input"]')
    expect((input.element as HTMLInputElement).value).toBe('')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })

  it('open 由 false → true 文本与错误从 props 重置：上次会话的输入与 saveError 不泄漏', async () => {
    const w = factory()
    await open(w, { bindingConfig: '{"a":1}' })
    await setBody(w, '{"edited":true}')
    await w.setProps({ saveError: 'placement rejected' })
    await flushPromises()
    expect(one(w, 'chn-placecfg-error').text()).toContain('placement rejected')
    await w.setProps({ open: false })
    await flushPromises()
    expect(one(w, 'chn-placecfg-dialog').exists()).toBe(false)
    // 换一张卡重开：文本 = 新卡的 bindingConfig，saveError 不复活
    await open(w, { bindingConfig: '{"b":2}' })
    expect((w.find('textarea[data-testid="chn-placecfg-input"]').element as HTMLInputElement).value).toBe('{"b":2}')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })
})

describe('PlacementConfigDialog — 输入即校验（第 2 条，S24-U3b 随迁）', () => {
  it('非法输入（数组 / 标量 / null / 坏串）立刻出错误位，不点保存也报', async () => {
    const w = factory()
    await open(w)
    for (const bad of ['[1,2]', '"str"', '42', 'null', '{broken']) {
      await setBody(w, bad)
      expect(one(w, 'chn-placecfg-error').exists(), `非法输入 ${bad} 应输入即报错`).toBe(true)
      expect(one(w, 'chn-placecfg-error').text()).toContain(t('v2.chain.placeCfgInvalid'))
    }
  })

  it('空文本 / 纯空白 = 合法（不报错）；改回合法即清除错误位', async () => {
    const w = factory()
    await open(w)
    await setBody(w, '   ')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
    await setBody(w, '{broken')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(true)
    await setBody(w, '{"rate":5}')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })
})

describe('PlacementConfigDialog — save 事件（第 3 条）', () => {
  it('合法对象点保存 → save 发出 trim 后原文一次；空文本 → 发 \'{}\'', async () => {
    const w = factory()
    await open(w)
    await setBody(w, '  {"rate":5}  ')
    await one(w, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(w.emitted('save')).toEqual([['{"rate":5}']])
    await setBody(w, '   ')
    await one(w, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(w.emitted('save')).toEqual([['{"rate":5}'], ['{}']])
  })

  it('非法输入点保存 → 不发 save（校验错误已由输入即校验展示，弹窗体保持）', async () => {
    const w = factory()
    await open(w)
    await setBody(w, '{broken')
    await one(w, 'chn-placecfg-save').trigger('click')
    await flushPromises()
    expect(w.emitted('save')).toBeUndefined()
    expect(one(w, 'chn-placecfg-error').text()).toContain(t('v2.chain.placeCfgInvalid'))
    expect(one(w, 'chn-placecfg-dialog').exists()).toBe(true)
  })

  it('取消 → update:open(false)、不发 save', async () => {
    const w = factory()
    await open(w)
    await one(w, 'chn-placecfg-cancel').trigger('click')
    await flushPromises()
    expect(w.emitted('update:open')).toEqual([[false]])
    expect(w.emitted('save')).toBeUndefined()
  })

  it('saving=true → 保存钮 loading 态（父组件在途标记随迁）', async () => {
    const w = factory()
    await open(w)
    await w.setProps({ saving: true })
    await flushPromises()
    expect(one(w, 'chn-placecfg-save').classes()).toContain('is-loading')
  })
})

describe('PlacementConfigDialog — saveError 粘性与清除（第 4 条）', () => {
  it('saveError 到达 → 错误位展示；文本变化（改合法）→ 清除；改非法 → 换校验错误', async () => {
    const w = factory()
    await open(w)
    await w.setProps({ saveError: 'placement rejected' })
    await flushPromises()
    expect(one(w, 'chn-placecfg-error').exists()).toBe(true)
    expect(one(w, 'chn-placecfg-error').text()).toContain('placement rejected')
    // 文本变化（合法）→ saveError 被覆盖清除
    await setBody(w, '{"rate":6}')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
    // 文本变化（非法）→ 校验错误接棒
    await setBody(w, '[1,2]')
    expect(one(w, 'chn-placecfg-error').text()).toContain(t('v2.chain.placeCfgInvalid'))
    expect(one(w, 'chn-placecfg-error').text()).not.toContain('placement rejected')
    // 改回合法 → 清除
    await setBody(w, '{"rate":7}')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })

  it('saveError 到达后父组件回读 bindingConfig（保存成功）→ 文本跟随新值、错误位清空（第 4 / 6 条合流）', async () => {
    const w = factory()
    await open(w, { bindingConfig: '{"rate":5}' })
    await setBody(w, '{"rate":6}')
    await w.setProps({ saveError: 'placement rejected' })
    await flushPromises()
    expect(one(w, 'chn-placecfg-error').text()).toContain('placement rejected')
    // 保存成功：saveError 清零 + bindingConfig 换成落库后的值
    await w.setProps({ saveError: '', bindingConfig: '{"rate":6}' })
    await flushPromises()
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
    expect((w.find('textarea[data-testid="chn-placecfg-input"]').element as HTMLInputElement).value).toBe('{"rate":6}')
  })
})

describe('PlacementConfigDialog — 文本跟随 bindingConfig 回读（第 6 条）', () => {
  it('open 期间父组件更新 bindingConfig → 文本换成新值', async () => {
    const w = factory()
    await open(w, { bindingConfig: '{"a":1}' })
    await setBody(w, '{"rate":5}')
    await w.setProps({ bindingConfig: '{"mode":"strict","rate":5}' })
    await flushPromises()
    expect((w.find('textarea[data-testid="chn-placecfg-input"]').element as HTMLInputElement).value)
      .toBe('{"mode":"strict","rate":5}')
    expect(one(w, 'chn-placecfg-error').exists()).toBe(false)
  })
})

describe('PlacementConfigDialog — testidPrefix（第 7 条，S25-F2b 侧栏复用）', () => {
  it('前缀跟随：testid 全部落到 {prefix}-placecfg-*，缺省 chn', async () => {
    const w = factory({ testidPrefix: 'pnl' })
    await open(w)
    for (const tid of ['pnl-placecfg-dialog', 'pnl-placecfg-input', 'pnl-placecfg-effective', 'pnl-placecfg-cancel', 'pnl-placecfg-save']) {
      expect(one(w, tid).exists(), `应渲染 ${tid}`).toBe(true)
    }
    expect(one(w, 'chn-placecfg-dialog').exists()).toBe(false)
    await w.find('textarea[data-testid="pnl-placecfg-input"]').setValue('{broken')
    await flushPromises()
    expect(one(w, 'pnl-placecfg-error').exists()).toBe(true)
    // id/for 配对随前缀（可访问性随迁）
    expect(w.find('label.placecfg-label').attributes('for')).toBe('pnl-placecfg-input')
  })
})

describe('PlacementConfigDialog — JSON Schema Editor + JSON Editor 双模式', () => {
  it('有内置 JSON Schema 时默认渲染表单模式，可切换至 JSON 编辑器并保留配置', async () => {
    getBuiltinSchemaMock.mockResolvedValue({
      config_schema: {
        type: 'object',
        properties: {
          qps: { type: 'integer', title: '每秒请求数', default: 100 }
        }
      }
    })
    const w = factory({ pluginTypeId: 'rate-limit', bindingConfig: '{"qps":50}' })
    await open(w, { pluginTypeId: 'rate-limit', bindingConfig: '{"qps":50}' })
    expect(one(w, 'chn-placecfg-mode-form').exists()).toBe(true)
    expect(one(w, 'chn-placecfg-mode-json').exists()).toBe(true)
    expect(one(w, 'chn-placecfg-form').exists()).toBe(true)

    await one(w, 'chn-placecfg-mode-json').trigger('click')
    await flushPromises()
    expect(one(w, 'chn-placecfg-form').exists()).toBe(false)
    const ta = w.find('textarea[data-testid="chn-placecfg-input"]')
    expect(ta.exists()).toBe(true)
    expect((ta.element as HTMLTextAreaElement).value).toContain('"qps": 50')

    await one(w, 'chn-placecfg-mode-form').trigger('click')
    await flushPromises()
    expect(one(w, 'chn-placecfg-form').exists()).toBe(true)
  })
})
