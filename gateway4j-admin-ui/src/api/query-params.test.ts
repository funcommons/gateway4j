import { describe, it, expect, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn()
}))

vi.mock('@/api/http', () => ({
  http: { get: mocks.get, post: mocks.post },
  envelope: <T>(p: Promise<T>) => p
}))

import * as pluginsApi from '@/api/plugins'

beforeEach(() => {
  mocks.get.mockReset().mockResolvedValue('GET_RESULT')
  mocks.post.mockReset().mockResolvedValue('POST_RESULT')
})

describe('api/plugins.listPlugins — query params must be snake_case (API contract)', () => {
  it('sends page_size (not pageSize) per API contract', async () => {
    await pluginsApi.listPlugins({ page: 1, pageSize: 20 })
    const [, opts] = mocks.get.mock.calls[0]
    expect(opts.params).toEqual({ page: 1, page_size: 20 })
    expect(opts.params).not.toHaveProperty('pageSize')
  })

  it('sends plugin_type and placement filter properly', async () => {
    await pluginsApi.listPlugins({
      page: 1,
      pageSize: 20,
      pluginType: 'GROOVY',
      placement: 'ROUTE',
      status: 'ENABLED'
    })
    const [, opts] = mocks.get.mock.calls[0]
    expect(opts.params).toEqual({
      page: 1,
      page_size: 20,
      plugin_type: 'GROOVY',
      placement: 'ROUTE',
      status: 'ENABLED'
    })
    expect(opts.params).not.toHaveProperty('pluginType')
  })
})
