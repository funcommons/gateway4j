import { describe, it, expect } from 'vitest'
import { router } from './index'

describe('minimalist v2 router', () => {
  it('registers the 3 core navigation routes plus plugin editor, login, and 404', () => {
    const names = router.getRoutes().map((r) => String(r.name ?? '')).filter(Boolean)
    expect(names).toEqual(
      expect.arrayContaining([
        'Login',
        'V2RouteTopology',
        'V2PluginList',
        'V2PluginEditor',
        'V2Monitor',
        'NotFound'
      ])
    )
    expect(names).not.toContain('V2Routes')
    expect(names).not.toContain('V2Users')
    expect(names).not.toContain('V2Roles')
    expect(names).not.toContain('V2Settings')
    expect(names).not.toContain('V2Canvas')
    expect(names).not.toContain('V2RouteWizard')
    expect(names).not.toContain('V2Publish')
  })

  it('redirects / to /v2/routes/topology', () => {
    const root = router.getRoutes().find((r) => r.path === '/')
    expect(root?.redirect).toBe('/v2/routes/topology')
  })
})
