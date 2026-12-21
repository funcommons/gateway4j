import { http, envelope } from './http'

/** Single rule evaluation detail returned by POST /v1/monitor/test-bypass */
export interface BypassTestRuleResult {
  index?: number
  rule_index?: number
  name?: string | null
  rule_name?: string | null
  matched: boolean
  enabled?: boolean
  reason?: string | null
}

export interface TestBypassPayload {
  rules: unknown[]
  url: string
  method?: string
  host?: string
  headers?: Record<string, string>
  client_ip?: string
}

export interface TestBypassResponse {
  matched?: boolean
  bypassed?: boolean
  matched_rule?: string | null
  matched_rule_name?: string | null
  matched_rule_index?: number | null
  results?: BypassTestRuleResult[]
  rule_results?: BypassTestRuleResult[]
  details?: BypassTestRuleResult[]
}

/** Dry-run bypass rules against a synthetic request */
export function testBypassRules(payload: TestBypassPayload) {
  return envelope<TestBypassResponse>(http.post('/v1/monitor/test-bypass', payload))
}

export interface UpstreamProbePayload {
  upstream_url?: string
  route_id?: string
}

export interface MonitorUpstreamProbeResult {
  url?: string
  upstream_url?: string
  reachable: boolean
  status_code?: number | null
  latency_ms?: number | string | null
  method?: string
  checked_at?: string | number | null
  error?: string | null
}

/** On-demand upstream reachability probe by URL or route ID */
export function probeUpstream(payload: UpstreamProbePayload) {
  return envelope<MonitorUpstreamProbeResult>(http.post('/v1/monitor/upstream-probe', payload))
}
