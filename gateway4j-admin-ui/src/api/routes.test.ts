import { describe, it, expect, vi, beforeEach } from 'vitest'

// vi.mock is hoisted above imports, so any top-level variables it references
// must be declared with vi.hoisted to also be available at the top.
const mocks = vi.hoisted(() => {
  const get = vi.fn()
  const post = vi.fn()
  const put = vi.fn()
  const patch = vi.fn()
  const del = vi.fn()
  return { get, post, put, patch, del }
})

vi.mock('@/api/http', () => ({
  http: {
    get: mocks.get,
    post: mocks.post,
    put: mocks.put,
    patch: mocks.patch,
    delete: mocks.del
  },
  // 信封桩：真实语义复刻（同 create-route-envelope.test.ts）——code≠0 抛错、code=0 解包
  // data、无信封载荷透传。此前恒等透传，无法钉住「命令端点失败信封必须 reject」的根修契约。
  envelope: async <T = unknown>(p: Promise<unknown>): Promise<T> => {
    const r = (await p) as { code?: number; data?: T; message?: string }
    if (r && typeof r === 'object' && 'code' in r) {
      if ((r.code ?? 0) !== 0) throw new Error(r.message ?? '业务失败')
      return r.data as T
    }
    return r as T
  }
}))

// Import after mocking so the SUT picks up the stub.
import * as api from '@/api/routes'

beforeEach(() => {
  mocks.get.mockReset().mockResolvedValue('GET_RESULT')
  mocks.post.mockReset().mockResolvedValue('POST_RESULT')
  mocks.put.mockReset().mockResolvedValue('PUT_RESULT')
  mocks.patch.mockReset().mockResolvedValue('PATCH_RESULT')
  mocks.del.mockReset().mockResolvedValue('DELETE_RESULT')
})

describe('routes api — list/get/create/update', () => {
  it('listRoutes -> GET /v1/routes', async () => {
    await api.listRoutes()
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes')
  })

  it('getRoute(id) -> GET /v1/routes/:id', async () => {
    await api.getRoute('42')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/42')
  })

  it('createRoute(payload) -> POST /v1/routes with payload', async () => {
    const payload = { route_name: 'r', route_type: 'BACKEND', path: '/api/x' }
    await api.createRoute(payload)
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes', payload)
  })

  it('updateRoute(id, payload) -> PATCH /v1/routes/:id', async () => {
    const payload = { route_name: 'r2' }
    await api.updateRoute('7', payload)
    expect(mocks.patch).toHaveBeenCalledWith('/v1/routes/7', payload)
  })

  it('deleteRoute(id) -> DELETE /v1/routes/:id', async () => {
    await api.deleteRoute('99')
    expect(mocks.del).toHaveBeenCalledWith('/v1/routes/99')
  })
})

describe('routes api — lifecycle', () => {
  it('publishRoute -> POST /v1/routes/:id/publish', async () => {
    await api.publishRoute('5')
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/5/publish')
  })

  it('offlineRoute -> POST /v1/routes/:id/offline', async () => {
    await api.offlineRoute('5')
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/5/offline')
  })

  // 根修回归钉（信封语义）：命令端点后端拒绝 = HTTP 200 + 失败信封（code≠0），
  // 必须 reject（BusinessError/Error）而非 resolve 假成功；成功裸实体原样透传。
  it('offlineRoute 失败信封（仅 PUBLISHED 可下线）-> reject 不假成功', async () => {
    mocks.post.mockResolvedValueOnce({ code: 10402, message: '仅 PUBLISHED 状态可下线' })
    await expect(api.offlineRoute('5')).rejects.toThrow('仅 PUBLISHED 状态可下线')
  })

  it('publishRoute 失败信封（change_description 校验）-> reject 不假成功', async () => {
    mocks.post.mockResolvedValueOnce({ code: 10100, message: '变更说明必填' })
    await expect(api.publishRoute('5', 'desc')).rejects.toThrow('变更说明必填')
  })

  it('deleteRoute 失败信封（已发布不可删除）-> reject；成功裸实体透传', async () => {
    mocks.del.mockResolvedValueOnce({ code: 10402, message: '已发布路由不可删除，请先下线' })
    await expect(api.deleteRoute('r4')).rejects.toThrow('已发布路由不可删除，请先下线')
    mocks.del.mockResolvedValueOnce(undefined)
    await expect(api.deleteRoute('r4')).resolves.toBeUndefined()
  })

  it('validateRoute -> POST /v1/routes/validate', async () => {
    await api.validateRoute({ conditions: [] })
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/validate', { conditions: [] })
  })

  it('listRouteChildren -> GET /v1/routes/:id/children', async () => {
    await api.listRouteChildren('p')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/p/children')
  })

  it('sortRoutes -> PUT /v1/routes/sort with route_ids', async () => {
    await api.sortRoutes(['a', 'b', 'c'])
    expect(mocks.put).toHaveBeenCalledWith('/v1/routes/sort', { route_ids: ['a', 'b', 'c'] })
  })
})

describe('routes api — canvas', () => {
  it('getCanvas -> GET /v1/routes/:id/canvas', async () => {
    await api.getCanvas('r1')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/r1/canvas')
  })

  it('saveCanvas -> PUT /v1/routes/:id/canvas with canvas_data', async () => {
    const data = { nodes: [{ id: 'a' }] }
    await api.saveCanvas('r1', data)
    expect(mocks.put).toHaveBeenCalledWith('/v1/routes/r1/canvas', { canvas_data: data })
  })
})

describe('routes api — conditions', () => {
  it('addCondition -> POST /v1/routes/:id/conditions', async () => {
    await api.addCondition('r1', { condition_type: 'HEADER', operator: 'EQ' })
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/r1/conditions', {
      condition_type: 'HEADER',
      operator: 'EQ'
    })
  })

  it('updateCondition -> PUT /v1/routes/:id/conditions/:condId', async () => {
    await api.updateCondition('r1', 'c1', { condition_type: 'QUERY', operator: 'NE' })
    expect(mocks.put).toHaveBeenCalledWith('/v1/routes/r1/conditions/c1', {
      condition_type: 'QUERY',
      operator: 'NE'
    })
  })

  it('deleteCondition -> DELETE /v1/routes/:id/conditions/:condId', async () => {
    await api.deleteCondition('r1', 'c1')
    expect(mocks.del).toHaveBeenCalledWith('/v1/routes/r1/conditions/c1')
  })
})

describe('routes api — plugin bindings', () => {
  it('listBindings -> GET /v1/routes/:id/plugins', async () => {
    await api.listBindings('r1')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/r1/plugins')
  })

  it('bindPlugin -> POST /v1/routes/:id/plugins', async () => {
    await api.bindPlugin('r1', { plugin_id: 'p1', binding_config: '{}' })
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/r1/plugins', {
      plugin_id: 'p1',
      binding_config: '{}'
    })
  })

  it('updateBinding -> PUT /v1/routes/:id/plugins/:bindingId', async () => {
    await api.updateBinding('r1', 'b1', { binding_config: '{"k":"v"}', sort_order: 2 })
    expect(mocks.put).toHaveBeenCalledWith('/v1/routes/r1/plugins/b1', {
      binding_config: '{"k":"v"}',
      sort_order: 2
    })
  })

  it('unbindPlugin -> DELETE /v1/routes/:id/plugins/:bindingId', async () => {
    await api.unbindPlugin('r1', 'b1')
    expect(mocks.del).toHaveBeenCalledWith('/v1/routes/r1/plugins/b1')
  })

  // S23-U1（契约 §16.6 线上契约表）：单链化后绑定排序 body 恰为 { binding_ids }
  it('sortRoutePlugins -> PUT /v1/routes/:id/plugins/sort with { binding_ids }（body 键集恰为 binding_ids）', async () => {
    await api.sortRoutePlugins('r1', ['b1', 'b2'])
    expect(mocks.put).toHaveBeenCalledTimes(1)
    expect(mocks.put).toHaveBeenCalledWith('/v1/routes/r1/plugins/sort', {
      binding_ids: ['b1', 'b2']
    })
    const body = mocks.put.mock.calls[0][1] as Record<string, unknown>
    expect(Object.keys(body)).toEqual(['binding_ids'])
  })

  it('getPluginChain -> GET /v1/routes/:id/plugin-chain（S23-U2 契约形状：route_id/route_name/chain 单列表，chain 元素五键）', async () => {
    mocks.get.mockResolvedValueOnce({
      route_id: 'r1',
      route_name: 'user_service',
      chain: [
        { plugin_id: 'p1', plugin_name: 'rate-limit', scope: 'GLOBAL', sort_order: 1, binding_config: '{}' }
      ]
    })
    const res = await api.getPluginChain('r1')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/r1/plugin-chain')
    // 单列表形状（外→内执行序）；不再有 pre/post 双链
    expect(res.route_id).toBe('r1')
    expect(res.route_name).toBe('user_service')
    expect(Array.isArray(res.chain)).toBe(true)
    expect(Object.keys(res.chain[0]).sort())
      .toEqual(['binding_config', 'plugin_id', 'plugin_name', 'scope', 'sort_order'])
  })
})

describe('routes api — import/export', () => {
  it('exportRoutes with ids passes them as snake_case route_ids params', async () => {
    await api.exportRoutes(['a', 'b'], 'PUBLISHED')
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/export', {
      params: { route_ids: ['a', 'b'], status: 'PUBLISHED' }
    })
  })

  it('exportRoutes without filters passes empty params object', async () => {
    await api.exportRoutes()
    expect(mocks.get).toHaveBeenCalledWith('/v1/routes/export', {
      params: {}
    })
  })

  it('validateImport -> POST /v1/routes/import/validate with package', async () => {
    const pkg = { version: '1', exported_at: 0, routes: [] }
    await api.validateImport(pkg as any)
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import/validate', pkg)
  })

  it('importRoutes -> POST /v1/routes/import with { data, strategy }', async () => {
    const pkg = { version: '1', exported_at: 0, routes: [] }
    await api.importRoutes(pkg as any, 'OVERWRITE')
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import', {
      data: pkg,
      strategy: 'OVERWRITE'
    })
  })
})

// ── S18-U1：导入快照与回滚（RouteController :550-572，ImportSnapshotService）──
// 后端事实：snapshot/rollback 两端点返回裸对象（无 ApiResponse 信封）；
// dry_run=true = 只读预览（与真回滚共用端点与 2/min/IP 额度）；
// 真回滚必须 confirm_snapshot_id 等于 snapshot_id（不等 → 10100）；
// 快照不存在 → 10601；超额 → 10500「请求过于频繁，请 60 秒后重试」。
describe('routes api — S18-U1 import snapshot & rollback', () => {
  it('createImportSnapshot -> POST /v1/routes/import/snapshot with {} body', async () => {
    await api.createImportSnapshot()
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import/snapshot', {})
  })

  it('rollbackPreview(id) -> POST /v1/routes/import/rollback body 恰为 { snapshot_id, dry_run: true }', async () => {
    await api.rollbackPreview('42')
    expect(mocks.post).toHaveBeenCalledTimes(1)
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import/rollback', {
      snapshot_id: '42',
      dry_run: true
    })
  })

  it('rollbackImport(id) -> POST body 恰为 { snapshot_id, confirm_snapshot_id } 且绝不携带 dry_run:true', async () => {
    await api.rollbackImport('42')
    expect(mocks.post).toHaveBeenCalledTimes(1)
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import/rollback', {
      snapshot_id: '42',
      confirm_snapshot_id: '42'
    })
    const body = mocks.post.mock.calls[0][1] as Record<string, unknown>
    expect(body['dry_run'], '真回滚不得携带 dry_run（否则后端只做只读预览）').toBeUndefined()
  })

  it('回滚端点返回裸对象（无信封）→ envelope() 原样透传不拆包、不改键', async () => {
    const bare = {
      snapshot: { snapshot_id: '42', route_count: 5, created_at: '2026-12-01T10:00:00Z' },
      current_counts: { routes: '12', conditions: '30', bindings: '8', canvases: '4', scg_definitions: '9' },
      will_delete: { routes: '12' },
      will_restore: { routes: 5 },
      diff: { to_add_count: 3, to_add: ['a'], unchanged_count: 2, unchanged: ['b'], to_delete_count: 10, to_delete: [] }
    }
    mocks.post.mockResolvedValueOnce(bare)
    await expect(api.rollbackPreview('42')).resolves.toBe(bare)
  })

  it('失败信封 10601（快照不存在）-> reject 不假成功', async () => {
    mocks.post.mockResolvedValueOnce({ code: 10601, message: '快照不存在: 42' })
    await expect(api.rollbackPreview('42')).rejects.toThrow('快照不存在: 42')
  })

  it('失败信封 10500（预览/执行共用 2/min/IP 额度）-> reject', async () => {
    mocks.post.mockResolvedValueOnce({ code: 10500, message: '请求过于频繁，请 60 秒后重试' })
    await expect(api.rollbackImport('42')).rejects.toThrow('请求过于频繁')
  })

  it('rollbackImport 数字形态 snapshotId（Long 页面态恒字符串，防御性 String() 归一）', async () => {
    await api.rollbackImport('7' as unknown as string)
    expect(mocks.post).toHaveBeenCalledWith('/v1/routes/import/rollback', {
      snapshot_id: '7',
      confirm_snapshot_id: '7'
    })
  })
})