/**
 * S13-U2-T：ScgDefinitionRows 组件测试（先红，RED 留原文）。
 *
 * 「定义串行编辑」小组件（从 ScgRoutesForm.vue 抽出，谓词区/过滤器区共用）：
 * 行数组 + 前缀 testid + 增删上下移。S13-U4 将替换其内部实现（类型化谓词/过滤器行）
 * 而不动外界接口，故本文件固化的是接口契约而非裸文本行细节。
 *
 * ══ 组件接口（本票固化）══
 * v-model:rows: string[]        —— 行数组（与父层共享同一 reactive 数组，就地改；
 *                                  行操作（增删上下移）由组件直接改 model —— 票面裁决
 *                                  的「最不易出错」方案：避免事件往返与索引漂移）
 * testid 前缀五件套（与既有 ScgRoutesForm DOM 契约逐字对齐）：
 *   inputTestidPrefix            输入   `${p}-<i>`   （scg-pred-0 → scg-pred-0-1）
 *   rowTestidPrefix              行根   `${p}-<i>`   （scg-pred-row-0 → scg-pred-row-0-1）
 *   upTestidPrefix               上移钮 `${p}-<i>`   （scg-pred-up-0 → scg-pred-up-0-1）
 *   downTestidPrefix             下移钮 `${p}-<i>`   （scg-pred-down-0 → …）
 *   removeTestidPrefix           删除钮 `${p}-<i>`   （scg-rm-pred-0 → scg-rm-pred-0-1）
 * addTestid: string             —— 添加按钮 testid（scg-add-pred-0）
 * title / addLabel / placeholder / ariaLabel / removeTitle: string（文案全走 props，
 *                                  组件不做 i18n —— 文案决策留在父层）
 * sectionHint?: string          —— 区标题旁说明（S13-U2 票面第 4 条）
 * hint?: string                 —— 行前提示（沿用 predOrderHint「仅行存在时显示」行为）
 *
 * DOM 契约（与 ScgRoutesForm 现状逐字对齐）：
 *   .scg-rows-head（title + sectionHint + add 按钮）/ .scg-hint / .scg-row（.scg-row-no +
 *   FcInput.is-grow + .scg-row-ops 三个 .scg-icon-btn：up/down/rm）
 *
 * ══ S13-U4 改动说明（逐条，其余用例零改动）══
 * - 挂载壳：组件新增必填 props `kind`（pred|filter，新增 testid 的 kind 段）与
 *   `catalog`（类型目录，S13-U4 票面 B 条「目录通过 props 传入」）→ 壳补传这两项；
 *   可选 props capabilities/validate-map/validate-pending/validate-off 不传 =
 *   「无 capabilities、无校验」的纯行编辑形态，恰好覆盖本文件固化契约的取态。
 * - 「行按数组序渲染」：类型化行内多了类型下拉/参数控件/状态点，但本用例断言的
 *   行根/定义串输入 testid、行号 .scg-row-no、行操作钮 .scg-icon-btn×3 均不动
 *   （fix 按钮不用 .scg-icon-btn 类，计数不受影响），断言原文保留。
 * - 其余用例（增删上下移 / v-model:rows 就地写 / hint 仅行存在时渲染）语义零变化。
 */
import { describe, it, expect } from 'vitest'
import { createI18n } from 'vue-i18n'
import { mount, type VueWrapper } from '@vue/test-utils'
import { defineComponent } from 'vue'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { SCG_PREDICATE_CATALOG } from '../scgCatalog'

const ROWS_PATH = '@/views-v2/routes/ScgDefinitionRows.vue'
async function loadRows(): Promise<any> {
  try {
    const mod = await import(ROWS_PATH)
    return mod.default
  } catch {
    return null
  }
}

const i18n = createI18n({
  legacy: false,
  locale: 'zh-CN',
  fallbackLocale: 'en-US',
  messages: { 'zh-CN': zhCN, 'en-US': enUS }
})

/** 挂载壳：持有真实行数组（v-model:rows 共享引用契约的直接验证面） */
async function mountRows(rows: string[]): Promise<{ wrapper: VueWrapper<any>; vm: any }> {
  const Comp = await loadRows()
  expect(Comp, 'ScgDefinitionRows.vue 组件缺失（RED 预期）').toBeTruthy()
  const Host = defineComponent({
    components: { RowsComp: Comp },
    data: () => ({ rows: [...rows] }),
    template: `<RowsComp
      v-model:rows="rows"
      kind="pred"
      :catalog="catalogRef"
      input-testid-prefix="scg-pred-0"
      row-testid-prefix="scg-pred-row-0"
      up-testid-prefix="scg-pred-up-0"
      down-testid-prefix="scg-pred-down-0"
      remove-testid-prefix="scg-rm-pred-0"
      add-testid="scg-add-pred-0"
      title="谓词（predicates）"
      add-label="添加谓词"
      placeholder="谓词（predicates）"
      aria-label="谓词（predicates）"
      remove-title="删除谓词"
      move-up-title="上移"
      move-down-title="下移"
      hint="行顺序即提交顺序"
      section-hint="决定哪些请求进入这条路由，全部满足才命中"
    />`,
    computed: {
      catalogRef() {
        return SCG_PREDICATE_CATALOG
      }
    }
  })
  const wrapper = mount(Host, { global: { plugins: [i18n, ElementPlus] } })
  return { wrapper, vm: wrapper.vm }
}

const tid = (w: VueWrapper<any>, id: string) => w.find(`[data-testid="${id}"]`)
const inputEl = (w: VueWrapper<any>, id: string) => w.find(`input[data-testid="${id}"]`)

describe('S13-U2 — ScgDefinitionRows：行渲染与 testid（前缀契约）', () => {
  it('行按数组序渲染：行根 ${rowPrefix}-${i}、输入 ${prefix}-${i}、行号 1..n、值回填', async () => {
    const { wrapper } = await mountRows(['Path=/api/**', 'Host=api.example.com'])
    const rowIds = wrapper.findAll('[data-testid^="scg-pred-row-0-"]').map((r) => r.attributes('data-testid'))
    expect(rowIds).toEqual(['scg-pred-row-0-0', 'scg-pred-row-0-1'])
    expect(inputEl(wrapper, 'scg-pred-0-0').element as HTMLInputElement).toBeTruthy()
    expect((inputEl(wrapper, 'scg-pred-0-0').element as HTMLInputElement).value).toBe('Path=/api/**')
    expect((inputEl(wrapper, 'scg-pred-0-1').element as HTMLInputElement).value).toBe('Host=api.example.com')
    expect(wrapper.findAll('.scg-row-no').map((n) => n.text())).toEqual(['1', '2'])
    expect(wrapper.findAll('[data-testid^="scg-pred-row-0-"]')[0].findAll('.scg-icon-btn').length).toBe(3)
  })

  it('空数组不渲染行；title / addLabel 渲染在区头，添加按钮带 addTestid', async () => {
    const { wrapper } = await mountRows([])
    expect(wrapper.findAll('[data-testid^="scg-pred-row-0-"]').length).toBe(0)
    expect(wrapper.find('.scg-rows-head').text()).toContain('谓词（predicates）')
    expect(wrapper.find('.scg-rows-head').text()).toContain('添加谓词')
    expect(tid(wrapper, 'scg-add-pred-0').exists()).toBe(true)
  })

  it('sectionHint 渲染在区头（标题旁说明，S13-U2 票面第 4 条）', async () => {
    const { wrapper } = await mountRows([])
    expect(wrapper.find('.scg-rows-head').text())
      .toContain('决定哪些请求进入这条路由，全部满足才命中')
  })

  it('hint 仅在行存在时渲染（沿用 predOrderHint 既有行为）', async () => {
    const empty = await mountRows([])
    expect(empty.wrapper.find('.scg-hint').exists()).toBe(false)
    const filled = await mountRows(['Path=/api/**'])
    expect(filled.wrapper.find('.scg-hint').text()).toBe('行顺序即提交顺序')
  })
})

describe('S13-U2 — ScgDefinitionRows：增删上下移（组件直接改共享行数组）', () => {
  it('添加 → 末尾追加空行', async () => {
    const { wrapper, vm } = await mountRows(['Path=/api/**'])
    await tid(wrapper, 'scg-add-pred-0').trigger('click')
    expect(vm.rows).toEqual(['Path=/api/**', ''])
    expect(inputEl(wrapper, 'scg-pred-0-1').exists()).toBe(true)
    expect((inputEl(wrapper, 'scg-pred-0-1').element as HTMLInputElement).value).toBe('')
  })

  it('删除 → 对应行移除，剩余行号收紧', async () => {
    const { wrapper, vm } = await mountRows(['Path=/api/**', 'Host=a.com', 'Method=GET'])
    await tid(wrapper, 'scg-rm-pred-0-1').trigger('click')
    expect(vm.rows).toEqual(['Path=/api/**', 'Method=GET'])
    expect(inputEl(wrapper, 'scg-pred-0-1').exists()).toBe(true)
    expect((inputEl(wrapper, 'scg-pred-0-1').element as HTMLInputElement).value).toBe('Method=GET')
    expect(inputEl(wrapper, 'scg-pred-0-2').exists()).toBe(false)
  })

  it('上移/下移就地换位；首行禁上移、末行禁下移（disabled）', async () => {
    const { wrapper, vm } = await mountRows(['Path=/api/**', 'Host=a.com', 'Method=GET'])
    expect((tid(wrapper, 'scg-pred-up-0-0').element as HTMLButtonElement).disabled).toBe(true)
    expect((tid(wrapper, 'scg-pred-down-0-2').element as HTMLButtonElement).disabled).toBe(true)

    await tid(wrapper, 'scg-pred-down-0-0').trigger('click')
    expect(vm.rows).toEqual(['Host=a.com', 'Path=/api/**', 'Method=GET'])

    await tid(wrapper, 'scg-pred-down-0-1').trigger('click')
    expect(vm.rows).toEqual(['Host=a.com', 'Method=GET', 'Path=/api/**'])

    await tid(wrapper, 'scg-pred-up-0-2').trigger('click')
    expect(vm.rows).toEqual(['Host=a.com', 'Path=/api/**', 'Method=GET'])
    expect((tid(wrapper, 'scg-pred-up-0-2').element as HTMLButtonElement).disabled).toBe(false)
  })

  it('行输入编辑 → 共享数组对应位就地更新（v-model:rows 双向）', async () => {
    const { wrapper, vm } = await mountRows(['Path=/api/**'])
    await inputEl(wrapper, 'scg-pred-0-0').setValue('Path=/other/**')
    expect(vm.rows).toEqual(['Path=/other/**'])
  })
})
