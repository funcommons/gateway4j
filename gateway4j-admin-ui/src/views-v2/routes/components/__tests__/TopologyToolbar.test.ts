/**
 * S27-F3a【T/RED】→ S27-X1【改】：路由拓扑页工具条组件 TopologyToolbar——「谁会接这个 URL」/
 * 新建入口。S27-X1（用户裁决「工具条任何状态下单行」）：配置同步 chip 挪出工具条 →
 * 地图卡卡头 SyncStatusChip（组件 + 用例一并迁出，行为零变化，testid 不变 rt-sync-chip /
 * rt-sync-retry），工具条只留「谁会接」组 + 新建组。
 * 场景自 List.enhance.test.ts（who / 新建入口）移植；不做筛选、不做批量、无指标 / 健康数据
 * （S27 批既定约束）。
 *
 * ── 组件契约（S27-X1 后）─────────────────────────────────────────────────
 * props: { canEdit: boolean }（接线票传 canEdit('route')）
 * emits: create / createDispatch（无参，导航归页面）/
 *        whoResolved({ routeId, viaDispatch, noTarget })——预测成功必发；预测失败与
 *        结果被输入变化废弃时发 routeId=null（页面据此摘除节点高亮）。
 * expose: 无（S27-X1 起 restartSync 归卡头 SyncStatusChip，页面经它重启同步轮询）
 * 内部：routeSimulate 走动态 import（List.vue S13-U8-E 同款，测试零 mock 负担）。
 *
 * ── testid 全表（S27-X1 后）──────────────────────────────────────────────
 * rt-toolbar / rt-who-method / rt-who-input / rt-who-go / rt-who-error / rt-who-retry
 * rt-who-result / rt-who-name / rt-who-via / rt-who-no-target / rt-who-none / rt-who-debug
 * rt-create / rt-create-dispatch
 * （rt-sync-chip / rt-sync-retry 归 SyncStatusChip，见其测试）
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  routeSimulate: vi.fn(),
  // 真实信封形态端到端用（V 实播修复① 同款）：只桩 axios 实例，真 routeSimulate 链路照常
  httpPost: vi.fn(),
  httpGet: vi.fn()
}))

vi.mock('@/api/debug', () => ({ routeSimulate: mocks.routeSimulate }))
vi.mock('@/api/http', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/http')>()
  return {
    ...actual,
    // 只桩 post/get（route-simulate 仅用 post）；envelope/normalize/BusinessError 全保真
    http: { ...actual.http, post: mocks.httpPost, get: mocks.httpGet } as unknown as typeof actual.http
  }
})

import TopologyToolbar from '@/views-v2/routes/components/TopologyToolbar.vue'
import type { RouteSimulateResult } from '@/api/debug'
import { envelope as realEnvelope } from '@/api/http'

const stub = { template: '<div />' }

// dig: 按点路径取 locale 值；undefined = key 缺失（List.test.ts 同款）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const emittedWho = (w: VueWrapper<any>) => w.emitted('whoResolved') ?? []

async function factory(canEdit = true): Promise<VueWrapper<any>> {
  // i18n 实例每 mount 一份（共用实例会重复安装全局组件，刷「already registered」警告）
  const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/routes', component: stub },
      { path: '/v2/debug', component: stub }
    ]
  })
  await router.push('/v2/routes')
  await router.isReady()
  return mount(TopologyToolbar, { props: { canEdit }, global: { plugins: [ElementPlus, i18n, router] } })
}

/** 只预测返回形状（RouteSimulateResult 最小面；List.enhance.test.ts 同款夹具） */
function simResult(over: Record<string, unknown> = {}): RouteSimulateResult {
  return {
    matched: false,
    route: null,
    evaluated: [],
    plugins: [],
    request: { path: '/api/user/1', method: 'GET' },
    ...over
  } as RouteSimulateResult
}

beforeEach(() => {
  mocks.routeSimulate.mockReset()
  mocks.httpPost.mockReset()
  mocks.httpGet.mockReset()
})

// ── i18n（v2.routeToolbar 块，双语铁律；S27-X1 起本组件不再用 sync* 四 key，
//    但 syncRetry 仍被 who 错误条的重试钮复用，故保留在其列表里）──────────────

const KEYS = ['syncRetry', 'whoTitle', 'whoMethod',
  'whoPlaceholder', 'whoGo', 'whoError', 'whoNone', 'whoDebug', 'whoViaDispatch',
  'whoDispatchNoTarget', 'create', 'createDispatch'].map((k) => `v2.routeToolbar.${k}`)

describe('S27-F3a — i18n key 双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 左：配置同步 chip——S27-X1 已迁出至 SyncStatusChip.test.ts（组件挪去地图卡卡头，
//    工具条任何状态下单行）；此处钉「工具条不再含 chip」，防回流 ──────────────

describe('S27-X1 — 工具条不再含同步 chip（已迁至卡头 SyncStatusChip）', () => {
  it('canEdit=true 与 false 两个形态都不出 rt-sync-chip；who 工具条不受迁移影响', async () => {
    const wrapper = await factory(true)
    expect(one(wrapper, 'rt-sync-chip').exists(), '工具条不得再挂同步 chip（S27-X1 迁出）').toBe(false)
    expect(one(wrapper, 'rt-sync-retry').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-go').exists()).toBe(true)
    await wrapper.unmount()
    const w2 = await factory(false)
    expect(one(w2, 'rt-sync-chip').exists()).toBe(false)
    expect(one(w2, 'rt-who-go').exists()).toBe(true)
  })
})

// ── 中：「谁会接这个 URL」（场景自 List.enhance.test.ts 移植）────────────

describe('S27-F3a 谁会接这个 URL — 空路径 / Enter / 进行中', () => {
  it('路径为空：rt-who-go disabled，点击不发请求（不静默无响应）', async () => {
    const wrapper = await factory()
    const go = one(wrapper, 'rt-who-go')
    expect(go.attributes('disabled')).toBeDefined()
    await go.trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).not.toHaveBeenCalled()
    expect(one(wrapper, 'rt-who-result').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-error').exists()).toBe(false)
    expect(emittedWho(wrapper), '空路径不得发 whoResolved').toHaveLength(0)
  })

  it('输入框 Enter 触发预测', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' }
    }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-input').trigger('keydown.enter')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'rt-who-result').exists()).toBe(true)
  })

  it('进行中：rt-who-go disabled，再点击不重复发请求（jsdom 派发 click 时 runWho 早退兜底）', async () => {
    mocks.routeSimulate.mockImplementation(() => new Promise(() => {}))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    const go = one(wrapper, 'rt-who-go')
    expect(go.attributes('disabled')).toBeUndefined()
    await go.trigger('click')
    await flushPromises()
    expect(go.attributes('disabled'), '进行中应禁用').toBeDefined()
    await go.trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
  })
})

describe('S27-F3a 谁会接这个 URL — 命中归纳与 whoResolved 载荷', () => {
  it('BACKEND 命中：点名赢家 + 调试台链接参数 + whoResolved 载荷', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ path: '/api/user/1', method: 'GET' }))
    const res = one(wrapper, 'rt-who-result')
    expect(res.exists()).toBe(true)
    expect(res.text()).toContain('GET /api/user/1')
    expect(one(wrapper, 'rt-who-name').text()).toBe('ok_service')
    expect(one(wrapper, 'rt-who-none').exists()).toBe(false)
    const dbg = one(wrapper, 'rt-who-debug')
    expect(dbg.exists()).toBe(true)
    expect(dbg.attributes('href')).toContain('/v2/debug')
    expect(dbg.attributes('href')).toContain('mode=sim')
    expect(dbg.attributes('href')).toContain('path=')
    expect(dbg.attributes('href')).toContain('method=GET')
    expect(emittedWho(wrapper)).toEqual([[{ routeId: 'r_ok', viaDispatch: false, noTarget: false }]])
  })

  it('DISPATCH 命中（有解析目标）：点名目标 + 「经分发路由」+ 载荷 viaDispatch=true / routeId=分发 id', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' } },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    const res = one(wrapper, 'rt-who-result')
    expect(res.exists()).toBe(true)
    expect(one(wrapper, 'rt-who-name').text()).toBe('ok_service')
    expect(one(wrapper, 'rt-who-via').text())
      .toContain(t('v2.routeToolbar.whoViaDispatch').replace('{name}', 'api_gateway'))
    expect(emittedWho(wrapper)).toEqual([[{ routeId: 'r_disp', viaDispatch: true, noTarget: false }]])
  })

  it('DISPATCH 命中但 resolved_target=null：点名分发路由自身 + 显式无目标文案 + 载荷 noTarget=true（不渲染空白名）', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_disp', route_name: 'api_gateway', route_type: 'DISPATCH', path: '/api/**' },
      dispatch: { resolved_target: null, conditions: [] },
      request: { path: '/api/user/1', method: 'GET' }
    }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-result').exists()).toBe(true)
    expect(one(wrapper, 'rt-who-name').text()).toBe('api_gateway')
    expect(one(wrapper, 'rt-who-no-target').text()).toContain(t('v2.routeToolbar.whoDispatchNoTarget'))
    expect(emittedWho(wrapper)).toEqual([[{ routeId: 'r_disp', viaDispatch: false, noTarget: true }]])
  })

  it('未命中：rt-who-none + 载荷 routeId=null + 调试台链接带当前 method/path', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult())
    const wrapper = await factory()
    await one(wrapper, 'rt-who-method').setValue('POST')
    await one(wrapper, 'rt-who-input').setValue('/nothing/here')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-result').exists()).toBe(true)
    expect(one(wrapper, 'rt-who-none').text()).toContain(t('v2.routeToolbar.whoNone'))
    expect(one(wrapper, 'rt-who-debug').exists()).toBe(true)
    expect(one(wrapper, 'rt-who-debug').attributes('href')).toContain('mode=sim')
    expect(one(wrapper, 'rt-who-debug').attributes('href')).toContain('method=POST')
    expect(one(wrapper, 'rt-who-debug').attributes('href')).toContain('path=')
    expect(emittedWho(wrapper)).toEqual([[{ routeId: null, viaDispatch: false, noTarget: false }]])
  })

  it('真实信封形态端到端：真 routeSimulate 链路（真 envelope + 桩 http.post）裸 Map → matched=false 渲染 rt-who-none、不误报错误', async () => {
    // 后端真身（RouteSimulateService.simulate，裸 Map 无信封）——List.enhance.test.ts 同款 2026-11-27 实拍形状
    mocks.httpPost.mockResolvedValue({
      matched: false,
      route: null,
      evaluated: [
        {
          route_id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', registered: true,
          matched: false, path_matched: false,
          predicates: [{ definition: 'Path=/api/r_ok/**', matched: false }], filters: ['StripPrefix=2']
        }
      ],
      plugins: [],
      request: { path: '/nothing/here', method: 'POST' }
    })
    mocks.routeSimulate.mockImplementation((payload) =>
      realEnvelope(mocks.httpPost('/v1/monitor/route-simulate', payload))
    )
    const wrapper = await factory()
    await one(wrapper, 'rt-who-method').setValue('POST')
    await one(wrapper, 'rt-who-input').setValue('/nothing/here')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ path: '/nothing/here', method: 'POST' }))
    expect(mocks.httpPost).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'rt-who-error').exists(), '无信封裸 Map 不得误入错误分支').toBe(false)
    expect(one(wrapper, 'rt-who-none').text()).toContain(t('v2.routeToolbar.whoNone'))
    expect(emittedWho(wrapper)).toEqual([[{ routeId: null, viaDispatch: false, noTarget: false }]])
  })
})

describe('S27-F3a 谁会接这个 URL — 失败显式与结果废弃', () => {
  it('接口失败：rt-who-error 显式出现（失败 ≠ 空态）；点 rt-who-retry 成功出结果', async () => {
    mocks.routeSimulate
      .mockRejectedValueOnce(new Error('网络抖动'))
      .mockResolvedValueOnce(simResult({
        matched: true,
        route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' }
      }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-error').exists(), '失败要显式').toBe(true)
    expect(one(wrapper, 'rt-who-result').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-none').exists()).toBe(false)
    await one(wrapper, 'rt-who-retry').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-error').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-result').text()).toContain('ok_service')
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(2)
    expect(emittedWho(wrapper).at(-1)).toEqual([{ routeId: 'r_ok', viaDispatch: false, noTarget: false }])
  })

  it('载荷异常（resolve 出 undefined）：落 rt-who-error，不伪造「没有路由会接住」', async () => {
    mocks.routeSimulate.mockResolvedValue(undefined)
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-error').exists()).toBe(true)
    expect(one(wrapper, 'rt-who-result').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-none').exists()).toBe(false)
    expect(emittedWho(wrapper).at(-1), '失败也通知页面摘高亮').toEqual([{ routeId: null, viaDispatch: false, noTarget: false }])
  })

  it('输入变化即清结果，并补发 whoResolved(routeId=null) 让页面摘除节点高亮；无结果时打字不发噪音事件', async () => {
    mocks.routeSimulate.mockResolvedValue(simResult({
      matched: true,
      route: { id: 'r_ok', route_name: 'ok_service', route_type: 'BACKEND', path: '/api/r_ok/**' }
    }))
    const wrapper = await factory()
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-result').exists()).toBe(true)
    const before = emittedWho(wrapper).length
    await one(wrapper, 'rt-who-input').setValue('/other')
    expect(one(wrapper, 'rt-who-result').exists(), '输入变化清结果').toBe(false)
    expect(emittedWho(wrapper)).toHaveLength(before + 1)
    expect(emittedWho(wrapper).at(-1)).toEqual([{ routeId: null, viaDispatch: false, noTarget: false }])
    // 无上一轮结果时打字不发噪音事件
    const quiet = emittedWho(wrapper).length
    await one(wrapper, 'rt-who-input').setValue('/another')
    expect(emittedWho(wrapper)).toHaveLength(quiet)
    // 方法变化同样清结果（有结果时）
    mocks.routeSimulate.mockResolvedValue(simResult())
    await one(wrapper, 'rt-who-input').setValue('/api/user/1')
    await one(wrapper, 'rt-who-go').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'rt-who-result').exists()).toBe(true)
    await one(wrapper, 'rt-who-method').setValue('HEAD')
    expect(one(wrapper, 'rt-who-result').exists(), '方法变化清结果').toBe(false)
  })
})

// ── 右：新建入口 ─────────────────────────────────────────────────────────

describe('S27-F3a 新建入口', () => {
  it('canEdit=true：两钮都在；点击各自 emit（导航归页面）', async () => {
    const wrapper = await factory(true)
    expect(one(wrapper, 'rt-create').exists()).toBe(true)
    expect(one(wrapper, 'rt-create-dispatch').exists()).toBe(true)
    expect(one(wrapper, 'rt-create').text()).toContain(t('v2.routeToolbar.create'))
    expect(one(wrapper, 'rt-create-dispatch').text()).toContain(t('v2.routeToolbar.createDispatch'))
    await one(wrapper, 'rt-create').trigger('click')
    await one(wrapper, 'rt-create-dispatch').trigger('click')
    expect(wrapper.emitted('create')).toEqual([[]])
    expect(wrapper.emitted('createDispatch')).toEqual([[]])
  })

  it('canEdit=false：两钮都不渲染；who 工具条不受影响（S27-X1 后无同步 chip 可断言）', async () => {
    const wrapper = await factory(false)
    expect(one(wrapper, 'rt-create').exists()).toBe(false)
    expect(one(wrapper, 'rt-create-dispatch').exists()).toBe(false)
    expect(one(wrapper, 'rt-who-go').exists()).toBe(true)
    expect(one(wrapper, 'rt-who-input').exists()).toBe(true)
  })
})
