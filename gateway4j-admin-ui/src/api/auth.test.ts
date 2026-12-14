import { describe, it, expect, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  post: vi.fn()
}))

vi.mock('@/api/http', () => ({
  http: { post: mocks.post },
  envelope: <T>(p: Promise<T>) => p
}))

import * as api from '@/api/auth'

beforeEach(() => {
  mocks.post.mockReset().mockResolvedValue('POST_RESULT')
})

describe('auth api', () => {
  it('login -> POST /v1/auth/login with { username, password }', async () => {
    await api.login('alice', 's3cret')
    expect(mocks.post).toHaveBeenCalledWith('/v1/auth/login', {
      username: 'alice',
      password: 's3cret'
    })
  })

  it('refreshToken -> POST /v1/auth/refresh with refresh_token field', async () => {
    await api.refreshToken('rt-abc')
    expect(mocks.post).toHaveBeenCalledWith('/v1/auth/refresh', {
      refresh_token: 'rt-abc'
    })
  })
})
