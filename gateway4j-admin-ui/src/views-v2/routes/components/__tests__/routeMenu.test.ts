import { describe, it, expect } from 'vitest'
import { buildRouteMenu, clampMenuPos } from '../routeMenu'
import type { RouteNode } from '@/api/routes'

const makeRoute = (status: RouteNode['status'], type: RouteNode['route_type'] = 'BACKEND'): RouteNode => ({
  id: '1',
  route_name: 'demo',
  route_type: type,
  status,
  sort_order: 1,
  config_version: '1',
  created_at: 0,
  updated_at: 0,
  plugins: [],
  children: []
})

describe('buildRouteMenu (minimalist 5 actions)', () => {
  it('shows edit, quickPublish, copy, delete for DRAFT route', () => {
    const visible = buildRouteMenu(makeRoute('DRAFT'), { canEdit: true })
      .filter((i) => i.visible)
      .map((i) => i.key)
    expect(visible).toEqual(['edit', 'quickPublish', 'copy', 'delete'])
  })

  it('shows offline and copy for PUBLISHED route', () => {
    const visible = buildRouteMenu(makeRoute('PUBLISHED'), { canEdit: true })
      .filter((i) => i.visible)
      .map((i) => i.key)
    expect(visible).toEqual(['offline', 'copy'])
  })

  it('hides all write actions when canEdit is false', () => {
    const visible = buildRouteMenu(makeRoute('DRAFT'), { canEdit: false }).filter((i) => i.visible)
    expect(visible).toHaveLength(0)
  })

  it('clamps menu coordinates within viewport', () => {
    expect(clampMenuPos(990, 790, 1000, 800, 120, 100)).toEqual({ x: 872, y: 692 })
  })
})
