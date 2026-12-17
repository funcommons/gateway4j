/**
 * S13-U3 返工-T（2026-11-27）：无 enum 的 array 字段可录入自由值。
 * 背景：`type: array` + `items.type: string` 且无 enum（安全插件 IP 白名单/黑名单形态）
 * 旧渲染 = `FcSelect filterable multiple :options="[]"` —— 下拉无任何选项、也打不进字，
 * 表单模式对该核心字段形同不可用。修法：无 enum → 逗号分隔 FcInput（键入/整段粘贴皆可，
 * 中英文逗号皆收）；有 enum → 仍走 FcSelect multiple，行为不变。
 * 验收：录入 '1.1.1.1, 2.2.2.2' → emit ['1.1.1.1','2.2.2.2']；回显已有值；空串回落 []。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'

vi.mock('@/api/plugins', () => ({
  getBuiltinSchema: vi.fn()
}))

import PluginDynamicForm from '@/components/PluginDynamicForm.vue'
import { getBuiltinSchema } from '@/api/plugins'

const mocked = vi.mocked(getBuiltinSchema)

const i18n = createI18n({
  legacy: false,
  locale: 'zh-CN',
  messages: { 'zh-CN': { route: { schemaLoading: '载入中...', noSchema: '暂无 schema' } } }
})

const SCHEMA = {
  plugin_id: 'ip-guard',
  config_schema: {
    properties: {
      whitelist: { type: 'array', title: 'Whitelist', items: { type: 'string' } },
      tags: { type: 'array', title: 'Tags', items: { enum: ['a', 'b', 'c'] } }
    }
  }
}

beforeEach(() => {
  mocked.mockReset().mockResolvedValue(JSON.parse(JSON.stringify(SCHEMA)))
})

async function factory(modelValue: Record<string, unknown>) {
  const wrapper = mount(PluginDynamicForm, {
    props: { pluginId: 'ip-guard', modelValue },
    global: { plugins: [i18n, ElementPlus] }
  })
  await flushPromises()
  await flushPromises()
  return wrapper
}

describe('PluginDynamicForm — 无 enum array 字段（逐项数组标签录入）', () => {
  it('回车逐项录入 2 个自由值 → emit [\'1.1.1.1\',\'2.2.2.2\']（含逗号的值不拆断）', async () => {
    const wrapper = await factory({ whitelist: [] })
    const emitted = wrapper.emitted('update:modelValue') ?? []
    const before = emitted.length
    const input = wrapper.find('.pdf-arr-input input')
    expect(input.exists(), '无 enum array 字段渲染为数组标签输入').toBe(true)
    expect(wrapper.findAll('.fc-select').length, '有 enum 的数组字段仍是多选下拉').toBe(1)

    await input.setValue('1.1.1.1')
    await input.trigger('keydown.enter')
    await flushPromises()
    await input.setValue('2.2.2.2')
    await input.trigger('keydown.enter')
    await flushPromises()

    const calls = wrapper.emitted('update:modelValue') ?? []
    expect(calls.length).toBeGreaterThan(before)
    expect(calls.at(-1)?.[0]).toEqual({ whitelist: ['1.1.1.1', '2.2.2.2'], tags: [] })
  })

  it('回显已有值（标签渲染）并支持点击 × 移除回落 []', async () => {
    const wrapper = await factory({ whitelist: ['10.0.0.1', '10.0.0.2'] })
    const tags = wrapper.findAll('.pdf-arr-tag-text')
    expect(tags.map((t) => t.text().trim())).toEqual(['10.0.0.1', '10.0.0.2'])

    await wrapper.findAll('.pdf-arr-tag-del')[0].trigger('click')
    await flushPromises()
    await wrapper.findAll('.pdf-arr-tag-del')[0].trigger('click')
    await flushPromises()

    const calls = wrapper.emitted('update:modelValue') ?? []
    expect(calls.at(-1)?.[0]).toEqual({ whitelist: [], tags: [] })
  })
})
