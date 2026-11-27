/**
 * S13-U3 返工-T（2026-11-27）：PluginDynamicForm v-model 回环修复（真实父组件挂载，不 mock
 * 掉回环）。返工前：父 `v-model`（= 把子 emit 出的对象原样赋回）+ schema 有 properties +
 * 行 config 缺省 key → 组件装载 schema 后回填缺省值并 emit → 父换引用 → props deep watch
 * 重拷新对象 → 再 emit → …… 直到 Vue「Maximum recursive updates exceeded」熔断（探针实测
 * 102 次 emit 后崩；Chain 配置弹窗 v-model="cfgModel" 正是此形态，线上打开任一缺 key 的
 * 内置插件配置即触发，unhandled error）。
 * 修法（组件本体双闸，见 PluginDynamicForm.vue 头注）：a) props 观察器 v === model.value
 * 直接 return（父回灌的就是我们 emit 出去的本尊）；b) 内容快照 syncedJson 双向维护，内容
 * 相同不重拷不重发。真实外部变更（内容与快照不同）仍同步进 model。
 *
 * 本文件断言三类父用法都稳：
 *  ① v-model 身份回灌（Chain 形态）——曾必炸；
 *  ② {...v} 拷贝回灌（另一种常见写法）——曾必炸；
 *  ③ 父不回灌（单向流入，如 S13-U3 Editor 表单模式）——本就稳，回归钉住。
 * 判据：无「Maximum recursive updates」（console.warn/error + unhandledrejection 双通道监听）、
 * emit 次数有界（≤ 属性数 + 2）、用户改字段后父侧拿到新值。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import { defineComponent, h, ref } from 'vue'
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

/** schema：2 个属性；行 config 只有 limit（缺 mode）→ 装载后触发缺省回填 emit */
const SCHEMA = {
  plugin_id: 'p1',
  config_schema: {
    properties: {
      limit: { type: 'integer', title: 'Limit', default: 10 },
      mode: { type: 'string', title: 'Mode' }
    }
  }
}

/** 回环哨兵：监听 console.warn/error 与 unhandledrejection，出现「Maximum recursive」即红 */
function attachRecursionSentinel() {
  const hits: string[] = []
  const scan = (where: string) => (...args: unknown[]) => {
    const text = args.map((a) => String(a)).join(' ')
    if (text.includes('Maximum recursive')) hits.push(`${where}: ${text.slice(0, 120)}`)
  }
  const warn = vi.spyOn(console, 'warn').mockImplementation(scan('warn'))
  const error = vi.spyOn(console, 'error').mockImplementation(scan('error'))
  const onRejection = (e: PromiseRejectionEvent) => {
    if (String((e as unknown as { reason?: unknown })?.reason ?? '').includes('Maximum recursive')) {
      hits.push('unhandledrejection')
    }
  }
  window.addEventListener('unhandledrejection', onRejection)
  return {
    hits,
    detach() {
      warn.mockRestore()
      error.mockRestore()
      window.removeEventListener('unhandledrejection', onRejection)
    }
  }
}

beforeEach(() => {
  mocked.mockReset().mockResolvedValue(JSON.parse(JSON.stringify(SCHEMA)))
})

/** 真实父组件 harness：mode = 'identity'（v-model 本尊回灌，Chain 形态）| 'copy'（{...v}）| 'none' */
function mountWithParent(mode: 'identity' | 'copy' | 'none', initial: Record<string, unknown>) {
  const emitted: unknown[] = []
  let latest: Record<string, unknown> = { ...initial }
  const mv = ref<Record<string, unknown>>({ ...initial })
  const Parent = defineComponent({
    setup() {
      return () =>
        h(PluginDynamicForm, {
          pluginId: 'p1',
          modelValue: mv.value,
          'onUpdate:modelValue': (v: Record<string, unknown>) => {
            emitted.push(JSON.parse(JSON.stringify(v)))
            latest = JSON.parse(JSON.stringify(v))
            if (mode === 'identity') mv.value = v
            else if (mode === 'copy') mv.value = { ...v }
            // 'none'：父不回灌（Editor 表单模式形态），保持初始引用
          }
        })
    }
  })
  return {
    wrapper: mount(Parent, { global: { plugins: [i18n, ElementPlus] } }),
    emitted,
    parentState: () => latest,
    /** 外部真实变更：父侧换成新内容（新对象） */
    setModel(next: Record<string, unknown>) {
      mv.value = { ...next }
    }
  }
}

describe('PluginDynamicForm — v-model 回环修复（真实父组件）', () => {
  it.each(['identity', 'copy', 'none'] as const)('%s 回灌：装载缺省回填不进入递归更新熔断，emit 有界', async (mode) => {
    const sentinel = attachRecursionSentinel()
    try {
      const { emitted } = mountWithParent(mode, { limit: 1 })
      await flushPromises()
      await flushPromises()
      // 缺省回填发生（mode 缺省 key 被补成 ''）
      expect(emitted.length, 'emit 次数有界（≤ 属性数 + 2 = 4）').toBeLessThanOrEqual(4)
      expect(emitted.length, '缺省回填确实 emit 过').toBeGreaterThanOrEqual(1)
      expect(emitted.at(-1)).toEqual({ limit: 1, mode: '' })
      expect(sentinel.hits, `不出现 Maximum recursive updates（实际：${sentinel.hits.join(' ; ')}）`).toEqual([])
    } finally {
      sentinel.detach()
    }
  })

  it('用户改字段后父侧拿到新值（修复不吞真实编辑）', async () => {
    const sentinel = attachRecursionSentinel()
    try {
      const { wrapper, emitted, parentState } = mountWithParent('identity', { limit: 1 })
      await flushPromises()
      const before = emitted.length
      // limit = 表单里第一个 input（FcInputNumber 内原生输入）
      const input = wrapper.find('input')
      expect(input.exists()).toBe(true)
      await input.setValue(9)
      await flushPromises()
      expect(emitted.length).toBeGreaterThan(before)
      expect(emitted.at(-1)).toEqual(expect.objectContaining({ limit: 9 }))
      expect(parentState()).toEqual(expect.objectContaining({ limit: 9 }))
      expect(sentinel.hits).toEqual([])
    } finally {
      sentinel.detach()
    }
  })

  it('父换成不同内容（外部真实变更）仍同步进 model', async () => {
    const sentinel = attachRecursionSentinel()
    try {
      const { wrapper, setModel } = mountWithParent('identity', { limit: 1 })
      await flushPromises()
      const form = wrapper.findComponent(PluginDynamicForm)
      setModel({ limit: 5, mode: 'strict' })
      await flushPromises()
      const vm = form.vm as any
      expect(vm.model).toEqual({ limit: 5, mode: 'strict' })
      expect(sentinel.hits).toEqual([])
    } finally {
      sentinel.detach()
    }
  })
})
