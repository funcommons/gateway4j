import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import * as authApi from '@/api/auth'

vi.mock('@/api/auth', () => ({
  login: vi.fn(),
  refreshToken: vi.fn()
}))

import { useAuthStore } from '@/store/auth'

const localStorageMock = (() => {
  const m = new Map<string, string>()
  return {
    getItem: (k: string) => m.get(k) ?? null,
    setItem: (k: string, v: string) => m.set(k, v),
    removeItem: (k: string) => m.delete(k),
    clear: () => m.clear()
  }
})()

beforeEach(() => {
  Object.defineProperty(globalThis, 'localStorage', { value: localStorageMock, configurable: true })
  localStorageMock.clear()
  setActivePinia(createPinia())
  vi.mocked(authApi.login).mockReset()
  vi.mocked(authApi.refreshToken).mockReset()
})

describe('auth store — init (rehydration)', () => {
  it('does nothing when no token exists', async () => {
    const s = useAuthStore()
    await s.init()
    expect(authApi.refreshToken).not.toHaveBeenCalled()
  })

  it('rehydrates user when token exists', async () => {
    localStorageMock.setItem('gw4j_refresh', 'RT')
    vi.mocked(authApi.refreshToken).mockResolvedValue({
      user_id: '1', username: 'admin', real_name: 'admin',
      roles: ['ROLE_ADMIN'], access_token: 'NEW_T', refresh_token: 'NEW_RT', expires_in: 7200
    } as any)

    const s = useAuthStore()
    s.token = 'OLD_T'
    await s.init()

    expect(authApi.refreshToken).toHaveBeenCalledWith('RT')
    expect(s.user?.username).toBe('admin')
    expect(s.user?.roles).toEqual(['ROLE_ADMIN'])
  })

  it('clears token and logs out on deterministic 401 failure', async () => {
    localStorageMock.setItem('gw4j_refresh', 'BAD_RT')
    vi.mocked(authApi.refreshToken).mockRejectedValue(Object.assign(new Error('401'), { status: 401 }))

    const s = useAuthStore()
    s.token = 'EXPIRED_T'
    await s.init()

    expect(s.token).toBe('')
    expect(s.user).toBeNull()
    expect(s.isLogin).toBe(false)
  })
})
