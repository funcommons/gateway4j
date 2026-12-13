/**
 * S28-U4b-T：挂到父分发独立模块（routeAttach）契约测试 —— 先红为预期（模块不存在）。
 * 口径与 Wizard.vue 的内联实现一致（向导改用本模块归后续票，本票不动 Wizard）：
 * - P = 新路由路径去掉末尾一段通配（/** 或 /*），无通配用路径本身；去完为空回退原路径；
 * - priority = 父路由现有条件最大 priority + 1；读不到现有条件就不挂（抛带原因的错误）；
 * - 幂等：父路由已有指向新路由的条件 = 已挂上，不再 POST。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  fetchDecisionTree: vi.fn(),
  addCondition: vi.fn()
}))

vi.mock('@/api/v2', () => ({
  fetchDecisionTree: mocks.fetchDecisionTree
}))
vi.mock('@/api/routes', () => ({
  addCondition: mocks.addCondition
}))

import { deriveAttachPrefix, attachRouteToParent } from '@/views-v2/routes/composables/routeAttach'

const branch = (target: string, priority: number) => ({
  target_route_id: target,
  priority,
  children: []
})

describe('routeAttach — deriveAttachPrefix（挂载条件值 P 推导）', () => {
  it.each([
    ['/api/order/**', '/api/order'],
    ['/api/order/*', '/api/order'],
    ['/api/health', '/api/health'],
    ['/**', '/**'],
    ['/*', '/*'],
    ['/a/**/b/**', '/a/**/b'],
    ['  /api/x/**  ', '/api/x'],
    ['', '']
  ])('%s → %s', (raw, want) => {
    expect(deriveAttachPrefix(raw)).toBe(want)
  })
})

describe('routeAttach — attachRouteToParent', () => {
  const READ_FAIL_MSG = '无法读取父路由现有条件'

  beforeEach(() => {
    mocks.fetchDecisionTree.mockReset()
    mocks.addCondition.mockReset().mockResolvedValue({ code: 0, data: null })
  })

  it('现有分支最大 priority=3 → addCondition priority=4，PATH CONTAINS key=value=P', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [branch('b1', 1), branch('b2', 3)] })
    await attachRouteToParent('d1', 'new-9', '/api/order', { readFailedMessage: READ_FAIL_MSG })
    expect(mocks.addCondition).toHaveBeenCalledTimes(1)
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', {
      condition_type: 'PATH',
      operator: 'CONTAINS',
      condition_key: '/api/order',
      condition_value: '/api/order',
      target_route_id: 'new-9',
      priority: 4
    })
  })

  it('无分支（children 空 / 缺失）→ priority = 1（0 + 1）', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [] })
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: READ_FAIL_MSG })
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ priority: 1 }))
    mocks.addCondition.mockClear()
    mocks.fetchDecisionTree.mockResolvedValue({})
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: READ_FAIL_MSG })
    expect(mocks.addCondition).toHaveBeenCalledWith('d1', expect.objectContaining({ priority: 1 }))
  })

  it('幂等闸：已有指向新路由的条件 → 不发 POST 直接成功', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [branch('new-9', 2)] })
    await attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: READ_FAIL_MSG })
    expect(mocks.addCondition).not.toHaveBeenCalled()
  })

  it('读现有条件失败 → 抛带原因的错误（不挂载、不发 POST）', async () => {
    mocks.fetchDecisionTree.mockRejectedValue(new Error('boom'))
    await expect(
      attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: READ_FAIL_MSG })
    ).rejects.toThrow(READ_FAIL_MSG)
    expect(mocks.addCondition).not.toHaveBeenCalled()
  })

  it('addCondition 失败原样上抛（调用方按挂载失败处理）', async () => {
    mocks.fetchDecisionTree.mockResolvedValue({ children: [] })
    mocks.addCondition.mockRejectedValue(new Error('10605'))
    await expect(
      attachRouteToParent('d1', 'new-9', '/p', { readFailedMessage: READ_FAIL_MSG })
    ).rejects.toThrow('10605')
  })
})
