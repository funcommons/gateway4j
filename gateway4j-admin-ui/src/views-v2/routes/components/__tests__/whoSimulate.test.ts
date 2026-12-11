/**
 * S27-F3a【T/RED】：whoSimulate 纯函数——把 routeSimulate（POST /v1/monitor/route-simulate，
 * 裸 Map 无信封）返回归纳成「命中谁 / 经分发 / 无目标 / 未命中」。
 * 语义自 List.vue summarizeWho 随迁一字不改（仅 winnerRouteId → routeId 改名，对齐
 * whoResolved 事件载荷）；先红是预期（模块尚不存在），由 C 步实现后转绿。
 */
import { describe, it, expect } from 'vitest'
import { summarizeWho, WHO_METHODS } from '../whoSimulate'
import type { RouteSimulateResult } from '@/api/debug'

/** 只预测返回形状（RouteSimulateResult 最小面；plugins/request 恒在——List.enhance 同款夹具） */
function sim(over: Record<string, unknown> = {}): RouteSimulateResult {
  return {
    matched: false,
    route: null,
    evaluated: [],
    plugins: [],
    request: { path: '/api/user/1', method: 'GET' },
    ...over
  } as RouteSimulateResult
}

describe('S27-F3a whoSimulate — 未命中', () => {
  it('matched=false → matched:false / routeId:null / noTarget:false / debugTo 带 mode=sim 与原样入参', () => {
    const out = summarizeWho('/nope/1', 'POST', sim())
    expect(out.matched).toBe(false)
    expect(out.primary).toBe('')
    expect(out.routeId).toBeNull()
    expect(out.viaName).toBeNull()
    expect(out.noTarget).toBe(false)
    expect(out.method).toBe('POST')
    expect(out.path).toBe('/nope/1')
    expect(out.debugTo).toEqual({ path: '/v2/debug', query: { mode: 'sim', path: '/nope/1', method: 'POST' } })
  })

  it('matched=true 但 route=null（防御）→ 同未命中，不点名空白', () => {
    const out = summarizeWho('/x', 'GET', sim({ matched: true, route: null }))
    expect(out.matched).toBe(false)
    expect(out.primary).toBe('')
    expect(out.routeId).toBeNull()
  })
})

describe('S27-F3a whoSimulate — BACKEND 命中', () => {
  it('点名赢家 + routeId；无 viaName、noTarget=false', () => {
    const out = summarizeWho('/api/user/1', 'GET', sim({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' }
    }))
    expect(out.matched).toBe(true)
    expect(out.primary).toBe('ok_service')
    expect(out.routeId).toBe('r_ok')
    expect(out.viaName).toBeNull()
    expect(out.noTarget).toBe(false)
  })

  it('route.id 缺失（旧后端 / 候选草稿）→ routeId:null（页面不高亮），名字照常点名', () => {
    const out = summarizeWho('/api/x', 'GET', sim({
      matched: true,
      route: { id: null, route_name: 'no_id', route_type: 'BACKEND' }
    }))
    expect(out.routeId).toBeNull()
    expect(out.primary).toBe('no_id')
  })
})

describe('S27-F3a whoSimulate — DISPATCH 命中', () => {
  it('有解析目标：primary=目标名 / viaName=分发路由名 / noTarget=false / routeId=分发路由 id', () => {
    const out = summarizeWho('/api/user/1', 'GET', sim({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' } }
    }))
    expect(out.primary).toBe('ok_service')
    expect(out.viaName).toBe('api_gateway')
    expect(out.noTarget).toBe(false)
    expect(out.routeId).toBe('r_disp')
  })

  it('resolved_target=null：primary=分发路由自身名 / viaName=null / noTarget=true（绝不渲染空白名）', () => {
    const out = summarizeWho('/api/user/1', 'GET', sim({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: null, conditions: [] }
    }))
    expect(out.primary).toBe('api_gateway')
    expect(out.viaName).toBeNull()
    expect(out.noTarget).toBe(true)
    expect(out.routeId).toBe('r_disp')
  })
})

describe('S27-F3a whoSimulate — WHO_METHODS', () => {
  it('七方法集合与顺序与列表页 WHO_METHODS 一致', () => {
    expect([...WHO_METHODS]).toEqual(['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'HEAD', 'OPTIONS'])
  })
})
