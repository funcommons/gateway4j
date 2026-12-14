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

describe('auth store — initial state', () => {
  it('starts logged-out when no token in storage', () => {
    const s = useAuthStore()
    expect(s.token).toBe('')
    expect(s.user).toBeNull()
    expect(s.isLogin).toBe(false)
  })

  it('hydrates token from getToken on first access', () => {
    localStorageMock.setItem('gw4j_token', 'STORED')
    const s = useAuthStore()
    expect(s.token).toBe('STORED')
  })
})

describe('auth store — doLogin', () => {
  it('stores token, user, and persists token to storage', async () => {
    vi.mocked(authApi.login).mockResolvedValue({
      user_id: '1', username: 'admin', real_name: 'admin',
      roles: ['ROLE_ADMIN'], access_token: 'TOKEN', refresh_token: 'RT', expires_in: 7200
    } as any)
    const s = useAuthStore()
    await s.doLogin('admin', 'pw')
    expect(s.isLogin).toBe(true)
    expect(s.user?.username).toBe('admin')
    expect(localStorageMock.getItem('gw4j_token')).toBe('TOKEN')
    expect(localStorageMock.getItem('gw4j_refresh')).toBe('RT')
    expect(s.hasRole('ROLE_ADMIN')).toBe(true)
    expect(s.hasRole('ROLE_GUEST')).toBe(false)
  })
})

describe('auth store — logout & getters', () => {
  it('clears state and storage', () => {
    localStorageMock.setItem('gw4j_token', 'TOK')
    localStorageMock.setItem('gw4j_refresh', 'RT')
    const s = useAuthStore()
    s.user = { id: '1', username: 'u', roles: ['R'] }
    s.logout()
    expect(s.token).toBe('')
    expect(s.user).toBeNull()
    expect(localStorageMock.getItem('gw4j_token')).toBeNull()
    expect(localStorageMock.getItem('gw4j_refresh')).toBeNull()
  })

  it('hasRole checks membership in user.roles', () => {
    const s = useAuthStore()
    expect(s.hasRole('ADMIN')).toBe(false)
    s.user = { id: '1', username: 'u', roles: ['A', 'B'] }
    expect(s.hasRole('A')).toBe(true)
    expect(s.hasRole('B')).toBe(true)
    expect(s.hasRole('C')).toBe(false)
  })
})
