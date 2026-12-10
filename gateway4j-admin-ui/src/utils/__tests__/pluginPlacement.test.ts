/**
 * S25-F2a：utils/pluginPlacement 纯函数测试。
 * parsePlacementConfig（位置覆盖配置校验）自 Chain.vue 抽出为共用纯函数（组件与页共用），
 * 语义随迁一字不改（原 Chain.vue 注释：空文本 = {}（全用定义配置）；其余必须 JSON.parse
 * 出普通对象（数组/标量/null 不行））。placementSummaryText 已由列表 / 编辑器页钉住，此处不重复。
 */
import { describe, it, expect } from 'vitest'
import { parsePlacementConfig } from '@/utils/pluginPlacement'

describe('pluginPlacement — parsePlacementConfig（S25-F2a 自 Chain.vue 随迁）', () => {
  it('空 / 纯空白文本 = 合法且归一为 \'{}\'（全用定义配置）', () => {
    expect(parsePlacementConfig('')).toEqual({ ok: true, value: '{}' })
    expect(parsePlacementConfig('   ')).toEqual({ ok: true, value: '{}' })
    expect(parsePlacementConfig('\n\t ')).toEqual({ ok: true, value: '{}' })
  })

  it('合法 JSON 对象 = ok，value 为 trim 后原文（不重排不压缩）', () => {
    expect(parsePlacementConfig('{}')).toEqual({ ok: true, value: '{}' })
    expect(parsePlacementConfig('{"rate":5}')).toEqual({ ok: true, value: '{"rate":5}' })
    expect(parsePlacementConfig('  {"rate": 5, "mode":"strict"}  ')).toEqual({
      ok: true,
      value: '{"rate": 5, "mode":"strict"}'
    })
    expect(parsePlacementConfig('{"a":{"b":[1,2]}}')).toEqual({ ok: true, value: '{"a":{"b":[1,2]}}' })
  })

  it('数组 / 标量 / null / true 等非普通对象 = 非法（S24-U3b 语义随迁）', () => {
    for (const bad of ['[1,2]', '[]', '"str"', '42', 'null', 'true', 'false']) {
      expect(parsePlacementConfig(bad).ok, `输入 ${bad} 应非法`).toBe(false)
    }
  })

  it('坏 JSON 串 = 非法', () => {
    for (const bad of ['{broken', '{"a":', 'nope', '{a:1}']) {
      expect(parsePlacementConfig(bad).ok, `输入 ${bad} 应非法`).toBe(false)
    }
  })
})
