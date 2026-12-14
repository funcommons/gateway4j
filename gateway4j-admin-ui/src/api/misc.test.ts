import { describe, it, expect, vi, beforeEach } from 'vitest'

const mocks = vi.hoisted(() => ({
  get: vi.fn()
}))

vi.mock('@/api/http', () => ({
  http: { get: mocks.get },
  envelope: <T>(p: Promise<T>) => p
}))

import * as api from '@/api/misc'

beforeEach(() => {
  mocks.get.mockReset().mockResolvedValue('GET_RESULT')
})

describe('misc api — monitor & sync', () => {
  it('listRouteStatus() -> GET /v1/monitor/routes/status with no route_id when omitted', async () => {
    await api.listRouteStatus()
    expect(mocks.get).toHaveBeenCalledWith('/v1/monitor/routes/status', { params: {} })
  })

  it('listRouteStatus(id) -> GET /v1/monitor/routes/status with snake_case route_id param', async () => {
    await api.listRouteStatus('r1')
    expect(mocks.get).toHaveBeenCalledWith('/v1/monitor/routes/status', { params: { route_id: 'r1' } })
  })

  it('getRouteMetrics uses defaults 1h / 1m', async () => {
    await api.getRouteMetrics('r1')
    expect(mocks.get).toHaveBeenCalledWith('/v1/monitor/routes/r1/metrics', {
      params: { time_range: '1h', granularity: '1m' }
    })
  })

  it('getRouteMetrics honors timeRange + granularity overrides', async () => {
    await api.getRouteMetrics('r1', '24h', '1h')
    expect(mocks.get).toHaveBeenCalledWith('/v1/monitor/routes/r1/metrics', {
      params: { time_range: '24h', granularity: '1h' }
    })
  })

  it('getTopology -> GET /v1/monitor/topology', async () => {
    await api.getTopology()
    expect(mocks.get).toHaveBeenCalledWith('/v1/monitor/topology')
  })

  it('getSyncStatus -> GET /v1/config/sync-status', async () => {
    await api.getSyncStatus()
    expect(mocks.get).toHaveBeenCalledWith('/v1/config/sync-status')
  })
})
