/**
 * S28-FV：独立评审方测试（另起文件）——routeAttach 优先级取值的边界补充。
 * 实现者已钉：正常 max+1 / 空列表=1 / 幂等闸 / 读失败不挂。本文件补：
 * - 现有 priority 为负数 → max 下限 0 → 新 priority = 1（不随负值下探）；
 * - priority 非数字（字符串乱码 / undefined）→ 按 0 计 → 新 priority = 1；
 * - 幂等闸在「分支 priority 缺失」的行上也生效（target 命中即不 POST，不看 priority）。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  fetchDecisionTree: vi.fn(),
  addCondition: vi.fn()
}))
vi.mock('@/api/v2', () => ({ fetchDecisionTree: mocks.fetchDecisionTree }))
vi.mock('@/api/routes', () => ({ addCondition: mocks.addCondition }))

import { attachRouteToParent } from '@/views-v2/routes/composables/routeAttach'

const MSG = '读失败'

beforeEach(() => {
  mocks.fetchDecisionTree.mockReset()
  mocks.addCondition.mockReset().mockResolvedValue({ code: 0, data: null })
})

describe('S28-FV — attachRouteToParent priority 取值边界', () => {
  it('现有 priority 全为负数（-5/-2）→ 新 priority = 1（不随负值下探，仍排在所有负值之后）', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [{ target_route_id: 'a', priority: -5, children: [] }, { target_route_id: 'b', priority: -2, children: [] }] })
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: MSG })
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ priority: 1 }))
  })

  it('priority 非数字（N/A 字符串 / undefined 混杂数字 7）→ 乱值按 0，新 priority = 8', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [{ target_route_id: 'a', priority: 'N/A', children: [] }, { target_route_id: 'b', priority: undefined, children: [] }, { target_route_id: 'c', priority: 7, children: [] }] })
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: MSG })
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ priority: 8 }))
  })

  it('幂等闸不看 priority：分支 priority 缺失但 target 命中新路由 → 不 POST', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [{ target_route_id: 'new-9', children: [] }] })
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: MSG })
    expect(mocks.addCondition).not.toHaveBeenCalled()
  })
})
