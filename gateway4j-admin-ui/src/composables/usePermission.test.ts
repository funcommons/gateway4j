import { describe, it, expect, beforeEach } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { useAuthStore } from '@/store/auth'
import { usePermission } from './usePermission'

describe('usePermission (single admin mode)', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
  })

  it('grants permissions when admin is logged in', () => {
    const auth = useAuthStore()
    auth.token = 'valid-token'
    const { hasPermission, hasAnyPermission, canEdit } = usePermission()

    expect(hasPermission('route:read')).toBe(true)
    expect(hasAnyPermission('route:edit', 'plugin:edit')).toBe(true)
    expect(canEdit('route')).toBe(true)
    expect(canEdit('plugin')).toBe(true)
  })

  it('denies permissions when logged out', () => {
    const { hasPermission, hasAnyPermission, canEdit } = usePermission()

    expect(hasPermission('route:read')).toBe(false)
    expect(hasAnyPermission('route:edit')).toBe(false)
    expect(canEdit('route')).toBe(false)
  })
})
