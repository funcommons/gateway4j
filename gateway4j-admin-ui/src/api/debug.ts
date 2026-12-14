import { http, envelope } from './http'

export interface RouteSimulatePayload {
  path: string
  method: string
  headers?: Record<string, string>
  query?: Record<string, string>
  body?: string
}

export interface RouteSimulateResult {
  matched: boolean
  route?: {
    id: string
    route_name: string
    route_type: string
    path?: string
    upstream_url?: string
  } | null
  dispatch?: {
    resolved_target?: {
      id: string
      route_name: string
      upstream_url?: string
    } | null
  } | null
}

export function routeSimulate(payload: RouteSimulatePayload) {
  return envelope<RouteSimulateResult>(http.post('/v1/monitor/route-simulate', payload))
}
