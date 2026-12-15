import { http, envelope } from './http'

export interface RouteStatusItem {
  route_id: string
  route_name: string
  status: 'HEALTHY' | 'ERROR' | 'CIRCUIT_OPEN'
  total_requests: number
  error_count: number
  error_rate: number
  upstream?: { reachable: boolean; latency_ms?: number | string; checked_at?: string | number } | null
  active_connections?: number | string
}

export function listRouteStatus(routeId?: string) {
  return envelope<RouteStatusItem[]>(http.get('/v1/monitor/routes/status', { params: routeId ? { route_id: routeId } : {} }))
}

export interface RouteMetricsPoint {
  timestamp: string
  total_requests: number
  error_count: number
  error_rate: number
  avg_latency_ms?: number
  p50_latency_ms?: number
  p95_latency_ms?: number
  p99_latency_ms?: number
}

export interface TopologyNode {
  id: string
  name: string
  type: string
  status: string
  route_status?: string
  host?: string | null
  upstream_url?: string | null
  node_role?: 'DOMAIN' | 'RULE' | 'SERVICE' | string | null
  route_plugins?: string[] | null
}

export interface TopologyEdge {
  id?: string
  source_id: string
  target_id: string
  condition: string
  condition_type?: string
  operator?: string
  condition_key?: string | null
  condition_value?: string | null
  priority?: number
}

export function getRouteMetrics(id: string, timeRange = '1h', granularity = '1m') {
  return envelope<{ route_id: string; data_points: RouteMetricsPoint[] }>(
    http.get(`/v1/monitor/routes/${id}/metrics`, { params: { time_range: timeRange, granularity } })
  )
}

export function getTopology() {
  return envelope<{
    nodes: TopologyNode[]
    edges: TopologyEdge[]
    global_chain?: string[] | null
    plugins_degraded?: boolean
  }>(http.get('/v1/monitor/topology'))
}

export interface TimeseriesPoint {
  timestamp: string
  total_requests: number
  error_count: number
  error_rate: number
  avg_latency_ms?: number
  p50_latency_ms?: number
  p95_latency_ms?: number
  p99_latency_ms?: number
}

export interface TimeseriesResponse {
  source: 'prometheus' | 'snapshot'
  data_points: TimeseriesPoint[]
}

export function getRouteTimeseries(routeId: string, timeRange = '1h', granularity = '1m') {
  return envelope<TimeseriesResponse>(
    http.get('/v1/monitor/timeseries', { params: { routeId, timeRange, granularity } })
  )
}

export interface GatewaySyncInfo {
  version: number
  fingerprint: string
  updated_at: number
  instance: string
}

export interface SyncStatusResponse {
  available: boolean
  gateway: GatewaySyncInfo | null
  db_version: number
  in_sync: boolean
}

export function getSyncStatus() {
  return envelope<SyncStatusResponse>(http.get('/v1/config/sync-status'))
}
