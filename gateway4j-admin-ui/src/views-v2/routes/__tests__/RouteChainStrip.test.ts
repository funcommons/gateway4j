/**
 * S13-U2-T：RouteChainStrip 组件测试（先红，RED 留原文）。
 *
 * 抽取来源：Detail.vue 顶部「请求链路」条（纯展示，S8 V4 契约原样保留）：
 *   - DOM 序 = 链路序；节点 = chip（icon+label+sub）+ meta 行（dur 占位 + extra）
 *   - tone 透传 chip class（is-client/is-match/is-plugin/is-forward/is-upstream/is-response，
 *     组件自身不解释 tone 语义，只透传 + 为 is-warning 提供警示染色档）
 *   - testid 契约（前缀 prop 驱动，Detail 用 dtl-chain，新建页用 scg-chain-<ri>）：
 *     根 = `<prefix>-flow`；节点 = `<prefix>-node-<key>`；耗时位 = `<prefix>-dur-<key>`
 *
 * ══ 组件接口（本票固化，U7 复用不动外界）══
 * props:
 *   nodes: RouteChainNode[]（required）
 *     - key: string            节点唯一键（进 testid 与 v-for :key）
 *     - label: string          chip 主文案
 *     - sub?: string           chip 内小胶囊副文案（空/缺省不渲染）
 *     - icon?: string          remix icon 名（缺省不渲染 icon 位）
 *     - tone?: string          chip 染色 class（透传；'is-warning' 为组件内置警示档）
 *     - dur?: string           耗时位文本；缺省 '—'（占位，绝不造数——Detail V4 契约）
 *     - extra?: string         节点附加信息（如响应节点 P95）；空/缺省不渲染
 *     - lines?: string[]       节点下方小字逐条列表（S13-U2 新建页：谓词/响应方向过滤器）
 *   testidPrefix: string（required）
 *   showDur?: boolean（缺省 true；Detail 契约原样，新建页紧凑条传 false）
 */
import { describe, it, expect } from 'vitest'
import { mount, type VueWrapper } from '@vue/test-utils'

// —— 变量路径动态导入（组件缺失 → 运行时模块解析失败 = 合法 RED，文件收集不炸；
//     与 ScgRoutesForm.test.ts 同法）——
const STRIP_PATH = '@/views-v2/routes/RouteChainStrip.vue'
async function loadStrip(): Promise<any> {
  try {
    const mod = await import(STRIP_PATH)
    return mod.default
  } catch {
    return null
  }
}

interface StripNode {
  key: string
  label: string
  sub?: string
  icon?: string
  tone?: string
  dur?: string
  extra?: string
  lines?: string[]
}

const BASE_NODES: StripNode[] = [
  { key: 'client', label: '客户端', sub: '', icon: 'ri-global-line', tone: 'is-client' },
  { key: 'match', label: '匹配', sub: '/api/**', icon: 'ri-filter-3-line', tone: 'is-match' },
  { key: 'forward', label: '转发', sub: '', icon: 'ri-arrow-right-up-line', tone: 'is-forward' }
]

async function mountStrip(nodes: StripNode[], extraProps: Record<string, unknown> = {}) {
  const Strip = await loadStrip()
  expect(Strip, 'RouteChainStrip.vue 组件缺失（RED 预期）').toBeTruthy()
  return mount(Strip, {
    props: { nodes, testidPrefix: 'scg-chain-0', ...extraProps }
  }) as VueWrapper<any>
}

describe('S13-U2 — RouteChainStrip：节点顺序与 testid 契约（前缀 prop 驱动）', () => {
  it('根 testid = <prefix>-flow；节点按 DOM 序渲染 <prefix>-node-<key>；相邻节点间有箭头', async () => {
    const wrapper = await mountStrip(BASE_NODES)
    const root = wrapper.find('[data-testid="scg-chain-0-flow"]')
    expect(root.exists(), '链路条根必须带 <prefix>-flow testid').toBe(true)

    const nodes = wrapper.findAll('[data-testid^="scg-chain-0-node-"]')
    expect(nodes.map((n) => n.attributes('data-testid'))).toEqual([
      'scg-chain-0-node-client',
      'scg-chain-0-node-match',
      'scg-chain-0-node-forward'
    ])
    // 箭头数 = 节点数 - 1（首节点前无箭头）
    const arrows = wrapper.findAll('.dtl-chain-arrow')
    expect(arrows.length).toBe(2)
    expect(arrows[0].attributes('aria-hidden')).toBe('true')
  })

  it('label 渲染进 chip；sub 非空渲染 .dtl-chain-sub，空/缺省不渲染该元素', async () => {
    const wrapper = await mountStrip(BASE_NODES)
    const match = wrapper.find('[data-testid="scg-chain-0-node-match"]')
    expect(match.find('.dtl-chain-label').text()).toBe('匹配')
    expect(match.find('.dtl-chain-sub').text()).toBe('/api/**')

    const client = wrapper.find('[data-testid="scg-chain-0-node-client"]')
    expect(client.find('.dtl-chain-label').text()).toBe('客户端')
    expect(client.find('.dtl-chain-sub').exists()).toBe(false)
  })

  it('tone 原样透传为 chip class（is-match / is-forward；组件不解释语义）', async () => {
    const wrapper = await mountStrip(BASE_NODES)
    expect(wrapper.find('[data-testid="scg-chain-0-node-match"] .dtl-chain-chip').classes())
      .toContain('is-match')
    expect(wrapper.find('[data-testid="scg-chain-0-node-forward"] .dtl-chain-chip').classes())
      .toContain('is-forward')
    expect(wrapper.find('[data-testid="scg-chain-0-node-client"] .dtl-chain-chip').classes())
      .toContain('is-client')
  })

  it('tone 透传 is-warning → chip 警示染色档（新建页：无匹配条件 / uri 不合法）', async () => {
    const wrapper = await mountStrip([
      { key: 'match', label: '匹配', sub: '', icon: 'ri-filter-3-line', tone: 'is-warning' }
    ])
    expect(wrapper.find('[data-testid="scg-chain-0-node-match"] .dtl-chain-chip').classes())
      .toContain('is-warning')
  })
})

describe('S13-U2 — RouteChainStrip：耗时占位与附加信息（Detail 契约原样）', () => {
  it('dur 位缺省渲染 —（占位，绝不造数），testid = <prefix>-dur-<key>；node.dur 可覆盖', async () => {
    const wrapper = await mountStrip([
      ...BASE_NODES,
      { key: 'response', label: '响应', sub: '', icon: 'ri-check-line', tone: 'is-response', dur: '12 ms' }
    ])
    const durs = wrapper.findAll('[data-testid^="scg-chain-0-dur-"]')
    expect(durs.length).toBe(4)
    expect(wrapper.find('[data-testid="scg-chain-0-dur-client"]').text()).toBe('—')
    expect(wrapper.find('[data-testid="scg-chain-0-dur-response"]').text()).toBe('12 ms')
    for (const dur of durs) {
      expect(dur.classes()).toContain('dtl-chain-dur')
    }
  })

  it('showDur=false → 不渲染任何 dur 位（新建页紧凑链路条）', async () => {
    const wrapper = await mountStrip(BASE_NODES, { showDur: false })
    expect(wrapper.findAll('[data-testid^="scg-chain-0-dur-"]').length).toBe(0)
    expect(wrapper.findAll('.dtl-chain-dur').length).toBe(0)
  })

  it('extra 非空渲染 .dtl-chain-extra（如响应节点 P95）；空/缺省不渲染', async () => {
    const wrapper = await mountStrip([
      { key: 'response', label: '响应', sub: '', icon: 'ri-check-line', tone: 'is-response', extra: 'P95 31 ms' },
      { key: 'client', label: '客户端', sub: '', icon: 'ri-global-line', tone: 'is-client' }
    ])
    const response = wrapper.find('[data-testid="scg-chain-0-node-response"]')
    expect(response.find('.dtl-chain-extra').text()).toBe('P95 31 ms')
    expect(wrapper.find('[data-testid="scg-chain-0-node-client"] .dtl-chain-extra').exists()).toBe(false)
  })

  it('lines 非空 → 节点下方 .dtl-chain-line 逐条小字（按数组序）；缺省不渲染', async () => {
    const wrapper = await mountStrip([
      { key: 'match', label: '匹配', sub: '', icon: 'ri-filter-3-line', tone: 'is-match', lines: ['Host=api.example.com', 'Method=GET'] },
      { key: 'client', label: '客户端', sub: '', icon: 'ri-global-line', tone: 'is-client' }
    ])
    const lines = wrapper.find('[data-testid="scg-chain-0-node-match"]').findAll('.dtl-chain-line')
    expect(lines.map((l) => l.text())).toEqual(['Host=api.example.com', 'Method=GET'])
    // ellipsis 截断时悬停可见全文（title = 行原文）
    expect(lines.map((l) => l.attributes('title'))).toEqual(['Host=api.example.com', 'Method=GET'])
    expect(wrapper.find('[data-testid="scg-chain-0-node-client"] .dtl-chain-line').exists()).toBe(false)
  })
})
