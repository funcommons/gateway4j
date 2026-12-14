import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useAuthStore } from '@/store/auth'

const localStorageMock = (() => {
  const m = new Map<string, string>()
  return {
    getItem: vi.fn((k: string) => m.get(k) ?? null),
    setItem: vi.fn((k: string, v: string) => m.set(k, v)),
    removeItem: vi.fn((k: string) => m.delete(k)),
    _data: m,
    clear: () => m.clear()
  }
})()

beforeEach(() => {
  Object.defineProperty(globalThis, 'localStorage', { value: localStorageMock, configurable: true })
  localStorageMock.clear()
  vi.mocked(localStorageMock.getItem).mockClear()
  vi.mocked(localStorageMock.setItem).mockClear()
  vi.mocked(localStorageMock.removeItem).mockClear()
  setActivePinia(createPinia())
})

afterEach(() => {
  setActivePinia(null as any)
})

describe('auth store logout', () => {
  it('removes both gw4j_token AND gw4j_refresh from localStorage', () => {
    localStorageMock._data.set('gw4j_token', 'TOKEN')
    localStorageMock._data.set('gw4j_refresh', 'REFRESH')
    const auth = useAuthStore()
    auth.logout()
    expect(localStorageMock.removeItem).toHaveBeenCalledWith('gw4j_token')
    expect(localStorageMock.removeItem).toHaveBeenCalledWith('gw4j_refresh')
    expect(localStorageMock._data.has('gw4j_token')).toBe(false)
    expect(localStorageMock._data.has('gw4j_refresh')).toBe(false)
  })

  it('clears in-memory token + user', () => {
    const auth = useAuthStore()
    auth.token = 'T'
    auth.user = { id: '1', username: 'u', roles: ['R'] }
    auth.logout()
    expect(auth.token).toBe('')
    expect(auth.user).toBeNull()
    expect(auth.isLogin).toBe(false)
  })
})
