import { describe, it, expect, vi, beforeEach } from 'vitest'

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
  envelope: <T>(p: Promise<T>) => p
}))

import * as api from '@/api/plugins'

beforeEach(() => {
  mocks.get.mockReset().mockResolvedValue('GET_RESULT')
  mocks.post.mockReset().mockResolvedValue('POST_RESULT')
  mocks.put.mockReset().mockResolvedValue('PUT_RESULT')
  mocks.patch.mockReset().mockResolvedValue('PATCH_RESULT')
  mocks.del.mockReset().mockResolvedValue('DELETE_RESULT')
})

describe('plugins api — list', () => {
  it('listPlugins -> GET /v1/plugins with snake_case params', async () => {
    await api.listPlugins({ page: 1, pageSize: 20, pluginType: 'BUILTIN' })
    expect(mocks.get).toHaveBeenCalledWith('/v1/plugins', {
      params: { page: 1, page_size: 20, plugin_type: 'BUILTIN' }
    })
  })

  // P4f C2：listGlobalPlugins 用例随 api/plugins.ts 同步拆除（旧树 Global.vue 摘除）
  // S23-U1（契约 §16.6 线上契约表）：单链化后全局排序 body 恰为 { plugin_ids }
  // S24-U2a 起该端点降级为 Deprecated 别名（按行主键找共享段位置重排），Chain.vue
  // 过渡仍用 —— 导出保留，用例保留；U2 换 sortGlobalChain 后随导出一并拆除。
  it('sortGlobalPlugins -> PUT /v1/plugins/global/sort with { plugin_ids }（body 键集恰为 plugin_ids；Deprecated 别名）', async () => {
    await api.sortGlobalPlugins(['a', 'b'])
    expect(mocks.put).toHaveBeenCalledTimes(1)
    expect(mocks.put).toHaveBeenCalledWith('/v1/plugins/global/sort', {
      plugin_ids: ['a', 'b']
    })
    const body = mocks.put.mock.calls[0][1] as Record<string, unknown>
    expect(Object.keys(body)).toEqual(['plugin_ids'])
  })

  // S24-U1（契约 §16.7 线上契约表）：作用域筛选退场，placement 位置筛选上位
  // （SHARED=在共享段 / ROUTE=有路由段位置 / NONE=未放置）；scope 参数废弃不发
  it('S24-U1: listPlugins placement 筛选按原样透传（scope 参数不存在于签名）', async () => {
    await api.listPlugins({
      page: 1,
      pageSize: 20,
      pluginType: 'GROOVY',
      placement: 'SHARED',
      status: 'ENABLED'
    })
    const [, opts] = mocks.get.mock.calls[0]
    // toEqual 忽略 undefined 值键：多出的「已定义」键（含废弃 scope）即红
    expect(opts.params).toEqual({ page: 1, page_size: 20, plugin_type: 'GROOVY', placement: 'SHARED', status: 'ENABLED' })
  })
})

// ══ S24-U1（契约 §16.7）：共享段（global-chain）五端点客户端 ═══════════════════
// GET 列表 / POST 放置（body 恰 {plugin_id, binding_config?}）/ PUT 位置（binding_id
// 路径参数）/ DELETE 位置 / PUT 排序（body 键集恰为 binding_ids）
describe('plugins api — S24-U1 共享段 global-chain 五端点', () => {
  it('listGlobalChain -> GET /v1/plugins/global-chain', async () => {
    await api.listGlobalChain()
    expect(mocks.get).toHaveBeenCalledWith('/v1/plugins/global-chain')
  })

  it('placeGlobal -> POST /v1/plugins/global-chain with { plugin_id, binding_config }（带配置形态）', async () => {
    await api.placeGlobal('7001', '{"limit":10}')
    expect(mocks.post).toHaveBeenCalledTimes(1)
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins/global-chain', {
      plugin_id: '7001',
      binding_config: '{"limit":10}'
    })
  })

  it('placeGlobal -> POST /v1/plugins/global-chain body 键集恰为 { plugin_id }（缺省配置不携带 undefined 键）', async () => {
    await api.placeGlobal('7001')
    const body = mocks.post.mock.calls[0][1] as Record<string, unknown>
    expect(Object.keys(body)).toEqual(['plugin_id'])
  })

  it('updateGlobalPlacement -> PUT /v1/plugins/global-chain/:bindingId with { binding_config, sort_order }', async () => {
    await api.updateGlobalPlacement('b12', { binding_config: '{"k":"v"}', sort_order: 2 })
    expect(mocks.put).toHaveBeenCalledTimes(1)
    expect(mocks.put).toHaveBeenCalledWith('/v1/plugins/global-chain/b12', {
      binding_config: '{"k":"v"}',
      sort_order: 2
    })
  })

  it('removeGlobalPlacement -> DELETE /v1/plugins/global-chain/:bindingId', async () => {
    await api.removeGlobalPlacement('b12')
    expect(mocks.del).toHaveBeenCalledTimes(1)
    expect(mocks.del).toHaveBeenCalledWith('/v1/plugins/global-chain/b12')
  })

  it('sortGlobalChain -> PUT /v1/plugins/global-chain/sort with { binding_ids }（body 键集恰为 binding_ids）', async () => {
    await api.sortGlobalChain(['b2', 'b1'])
    expect(mocks.put).toHaveBeenCalledTimes(1)
    expect(mocks.put).toHaveBeenCalledWith('/v1/plugins/global-chain/sort', {
      binding_ids: ['b2', 'b1']
    })
    const body = mocks.put.mock.calls[0][1] as Record<string, unknown>
    expect(Object.keys(body)).toEqual(['binding_ids'])
  })
})

describe('plugins api — CRUD', () => {
  it('createPlugin -> POST /v1/plugins with payload', async () => {
    const payload = { plugin_name: 'p', plugin_id: 'p1', plugin_type: 'BUILTIN' as const }
    await api.createPlugin(payload)
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins', payload)
  })

  it('updatePlugin -> PATCH /v1/plugins/:id with payload', async () => {
    const payload = { plugin_name: 'p2' }
    await api.updatePlugin('11', payload)
    expect(mocks.patch).toHaveBeenCalledWith('/v1/plugins/11', payload)
  })

  it('deletePlugin -> DELETE /v1/plugins/:id', async () => {
    await api.deletePlugin('11')
    expect(mocks.del).toHaveBeenCalledWith('/v1/plugins/11')
  })

  it('enablePlugin -> POST /v1/plugins/:id/enable', async () => {
    await api.enablePlugin('11')
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins/11/enable')
  })

  it('disablePlugin -> POST /v1/plugins/:id/disable', async () => {
    await api.disablePlugin('11')
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins/11/disable')
  })
})

describe('plugins api — builtin + validation', () => {
  it('listBuiltinTypes -> GET /v1/plugins/builtin-types', async () => {
    await api.listBuiltinTypes()
    expect(mocks.get).toHaveBeenCalledWith('/v1/plugins/builtin-types')
  })

  it('getBuiltinSchema -> GET /v1/plugins/builtin-types/:id/schema', async () => {
    await api.getBuiltinSchema('rate-limit')
    expect(mocks.get).toHaveBeenCalledWith('/v1/plugins/builtin-types/rate-limit/schema')
  })

  it('validateConfig -> POST /v1/plugins/validate-config with { plugin_id, config }', async () => {
    await api.validateConfig('rate-limit', '{"limit":100}')
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins/validate-config', {
      plugin_id: 'rate-limit',
      config: '{"limit":100}'
    })
  })

  it('validateGroovy -> POST /v1/plugins/validate-groovy with script_content', async () => {
    await api.validateGroovy('println "hi"')
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins/validate-groovy', {
      script_content: 'println "hi"'
    })
  })
})

// ═══ P4a-1-T 追加：六桥接函数契约补全（getPlugin + create/update 的 FormData 形态）═══
// 契约：docs/ui-v2/实施契约.md §4 P4 表 P4a 行裁决③ —— v2 编辑器页/市场区依赖的桥接面。
// getPlugin / validateConfig / validateGroovy / getBuiltinSchema / updatePlugin(JSON) /
// deletePlugin 端点既有用例已覆盖；本段补：getPlugin 端点 + JSON 之外的 FormData 分支
// （JAR 上传走 multipart：create=POST、update=PATCH，Content-Type 显式 multipart/form-data）。
describe('plugins api — P4a-1 桥接补全（getPlugin + FormData 形态）', () => {
  it('getPlugin -> GET /v1/plugins/:id（行主键）', async () => {
    await api.getPlugin('7001')
    expect(mocks.get).toHaveBeenCalledWith('/v1/plugins/7001')
  })

  it('createPlugin(FormData) -> POST /v1/plugins with multipart/form-data header', async () => {
    const fd = new FormData()
    fd.append('plugin_id', 'my-plugin')
    fd.append('jar_file', new File([new Uint8Array(4)], 'a.jar'))
    await api.createPlugin(fd)
    expect(mocks.post).toHaveBeenCalledTimes(1)
    expect(mocks.post).toHaveBeenCalledWith('/v1/plugins', fd, {
      headers: { 'Content-Type': 'multipart/form-data' }
    })
  })

  it('updatePlugin(id, FormData) -> PATCH /v1/plugins/:id with multipart/form-data header', async () => {
    const fd = new FormData()
    fd.append('jar_file', new File([new Uint8Array(4)], 'b.jar'))
    await api.updatePlugin('7001', fd)
    expect(mocks.patch).toHaveBeenCalledTimes(1)
    expect(mocks.patch).toHaveBeenCalledWith('/v1/plugins/7001', fd, {
      headers: { 'Content-Type': 'multipart/form-data' }
    })
  })

  it('updatePlugin(id, payload) -> PATCH /v1/plugins/:id 无 multipart 头（JSON 分支不受 FormData 分支影响）', async () => {
    await api.updatePlugin('7001', { config: '{}' })
    expect(mocks.patch).toHaveBeenCalledWith('/v1/plugins/7001', { config: '{}' })
    const call = mocks.patch.mock.calls[0]
    expect(call[2]).toBeUndefined()
  })
})