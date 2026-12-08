/**
 * S13-U6-T：「试一试」——调试台只预测模式（契约 docs/ui-v2/实施契约.md §11 票拆 S13-U6 行）。
 *
 * 票面 A 件验收（先红是预期：C 步落 Debug.vue + src/api/debug.ts#routeSimulate + src/config/gateway.ts）：
 * - 模式切换 dbg-mode-sim（只预测）/ dbg-mode-replay（真实回放）。S17-U2 D-8 改约：缺省 = 只预测
 *   （首屏随手发送不再触达上游）；?mode=sim / ?mode=replay 显式指定都照办；切回放需一次性确认
 *   （dbg-replay-confirm），不记忆选择。
 * - 只预测模式：dbg-warning 副作用横幅不渲染，换成 dbg-sim-note「只预测，不向网关发送请求」；
 *   发送钮文案 predictSend（预测命中）；发送调 POST /v1/monitor/route-simulate（裸 Map），
 *   【绝不】调 debugReplay；dbg-result/dbg-timeline（真实响应面）不渲染。
 * - 命中预测卡升级（两模式共用）：赢家摘要（名/类型/path/上游，DISPATCH 显 resolved_target，
 *   候选带「候选」徽标）+ 逐路由真值表 dbg-truth（行 dbg-truth-{route_id|candidate}，谓词 ✓/✗、
 *   INVALID 灰标 + note、registered=false 显 note、matched 高亮；缺省展开赢家与候选，
 *   其余行经 dbg-truth-toggle-{id} 展开）+ 转发预览 dbg-forward（target_url / applied /
 *   skipped / terminated 三态；null → dbg-forward-none 一句原因）。
 * - 预填：route.query 的 mode/path/method/route_id/candidate（JSON）/headers（JSON 对象）；
 *   候选解析成功 → dbg-candidate 胶囊 + dbg-candidate-clear 清除；失败 → dbg-candidate-error、不带入请求。
 * - dbg-remote-address（可选 → remote_address）。
 * - 复制 cURL 目标 = 网关地址（9300，src/config/gateway.ts 常量；与 DebugReplayService 的
 *   gateway4j.debug.gateway-base-url 缺省 http://127.0.0.1:9300 同口径，前端取 localhost 同义名）。
 * - 模拟预测【不进】调试历史（历史语义 = 真实回放记录；预测无真实 status 可显）。
 *
 * mock 面：@/api/debug 全量导出 debugReplay + routeSimulate（本票新增成员）；其余与
 * Debug.load-failure.test.ts 同基座（usePermission / listRoutes / toast / clipboard）。
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { GATEWAY_BASE_URL } from '@/config/gateway'

const mocks = vi.hoisted(() => ({
  debugReplay: vi.fn(),
  routeSimulate: vi.fn(),
  listRoutes: vi.fn(),
  clipboardWrite: vi.fn(),
  toastSuccess: vi.fn(),
  toastError: vi.fn(),
  fcConfirm: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/debug', () => ({
  debugReplay: mocks.debugReplay,
  routeSimulate: mocks.routeSimulate
}))
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  publishRoute: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  getRouteSyncStatus: vi.fn()
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/components', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/components')>()
  return { ...actual, toast: { success: mocks.toastSuccess, error: mocks.toastError } }
})

import Debug from '@/views-v2/debug/Debug.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeNode(id: string, over: Record<string, unknown> = {}) {
  return {
    id, route_name: `${id}_svc`, route_type: 'BACKEND', path: `/api/${id}/**`,
    upstream_url: 'http://10.0.0.11:9001', status: 'PUBLISHED', sort_order: 0,
    config_version: '1', created_at: 0, updated_at: 0, plugins: [], children: [], ...over
  }
}

/** S13-B4 直连 simulate 响应（POST /v1/monitor/route-simulate 裸 Map 原形状，snake_case） */
function makeFullSimulate(over: Record<string, unknown> = {}) {
  return {
    matched: true,
    route: { id: '5002', route_name: '订单服务', route_type: 'BACKEND', path: '/api/o/**', upstream_url: 'http://10.0.0.12:9002' },
    evaluated: [
      {
        route_id: '5002', route_name: '订单服务', route_type: 'BACKEND',
        registered: true, matched: true, path_matched: true,
        reason: 'path 匹配且排序最前（命中）',
        predicates: [
          { definition: 'Path=/api/o/**', matched: true, status: 'OK' },
          { definition: 'Method=GET', matched: true, status: 'OK' }
        ],
        filters: ['StripPrefix=1']
      },
      {
        route_id: '5003', route_name: '商品服务', route_type: 'BACKEND',
        registered: true, matched: false, path_matched: false,
        reason: 'path 不匹配：路由 /api/p/** vs 请求 /api/o/1',
        predicates: [
          { definition: 'Path=/api/p/**', matched: false, status: 'OK' },
          { definition: 'Weigh=a, b', matched: false, status: 'INVALID', note: '未知名 Weigh（最接近：Weight）；引擎跳过（fail-open）：不参与 AND，其余谓词照常生效' }
        ],
        filters: []
      },
      {
        route_id: '5004', route_name: '坏上游', route_type: 'BACKEND',
        registered: false, matched: false, path_matched: true,
        note: 'BACKEND 路由缺上游 upstream_url（engine 不注册该路由）',
        reason: 'BACKEND 路由缺上游 upstream_url（engine 不注册该路由）',
        predicates: [{ definition: 'Path=/api/b/**', matched: true, status: 'OK' }],
        filters: []
      }
    ],
    dispatch: undefined,
    // S23-U3：plugins = 单链有序列表（外→内；前端原序直用）
    plugins: [{ id: '81', plugin_id: 'sign', plugin_name: '签名校验' }],
    forward_preview: {
      target_url: 'http://10.0.0.12:9002/api/o/1',
      applied_filters: ['StripPrefix=1'],
      skipped_filters: []
    },
    skipped_filters: [],
    request: { path: '/api/o/1', method: 'GET' },
    ...over
  }
}

function makeReplay(over: { simulate?: Record<string, unknown> } & Record<string, unknown> = {}) {
  const { simulate, ...rest } = over
  return {
    simulate: simulate ?? {
      matched: true,
      route: { id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**', upstream_url: '' },
      evaluated: [
        { route_id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', matched: true, path_matched: true, reason: 'path 匹配且排序最前（命中）' }
      ],
      plugins: [],
      request: { path: '/api/u/1', method: 'GET' }
    },
    status: 200,
    latency_ms: 37,
    headers: { 'Content-Type': 'application/json' },
    body: '{"ok":true}',
    ...rest
  }
}

async function factory(initial = '/v2/debug'): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/debug', component: Debug as any },
      { path: '/v2/routes', component: stub }
    ]
  })
  await router.push(initial)
  await router.isReady()
  const wrapper = mount(Debug, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
const send = async (w: VueWrapper<any>) => {
  await one(w, 'dbg-send').trigger('click')
  await flushPromises()
}

/** 候选草稿查询串（encodeURIComponent 后拼 URL，票面口径） */
function candidateQuery(candidate: unknown): string {
  return `?mode=sim&candidate=${encodeURIComponent(JSON.stringify(candidate))}`
}

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.debugReplay.mockReset().mockResolvedValue(makeReplay())
  mocks.routeSimulate.mockReset().mockResolvedValue(makeFullSimulate())
  mocks.listRoutes.mockReset().mockResolvedValue([
    makeNode('5001', { route_name: '用户服务分发', route_type: 'DISPATCH' }),
    makeNode('5002', { route_name: '订单服务', path: '/api/o/**' }),
    makeNode('5003', { route_name: '商品服务', path: '/api/p/**' })
  ])
  mocks.clipboardWrite.mockReset().mockResolvedValue(undefined)
  mocks.toastSuccess.mockReset()
  mocks.toastError.mockReset()
  // S17-U2 D-8：切回放需确认——缺省拒确认（用例各自 mockResolvedValueOnce 放行）
  mocks.fcConfirm.mockReset().mockResolvedValue(false)
  mocks.canEdit.mockReturnValue(true)
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: mocks.clipboardWrite } })
})

// ── i18n ──────────────────────────────────────────────────────────────────
const U6_KEYS = [
  'modeLabel', 'modeSim', 'modeReplay', 'simNote',
  'predictSend', 'predicting',
  'remoteAddress', 'remoteAddressPlaceholder',
  'candidateTag', 'candidateClear', 'candidateInvalid', 'candidateBadge',
  'truthTitle', 'truthPredicates', 'truthNotRegistered', 'truthReason',
  'forwardTitle', 'forwardTarget', 'forwardApplied', 'forwardSkipped',
  'forwardTerminated',
  'forwardNoneUnmatched', 'forwardNoneDispatch', 'forwardNoneUnregistered',
  'dispatchTarget'
].map((k) => `v2.debug.${k}`)

describe('S13-U6 — i18n key 双语存在（铁律 6）', () => {
  it.each(U6_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── 模式切换 ─────────────────────────────────────────────────────────────
describe('S13-U6-A — 只预测 / 真实回放 模式切换（S17-U2 D-8：缺省只预测 + 回放确认）', () => {
  it('S17-U2 D-8：缺省（无 query）= 只预测——dbg-mode-sim 选中、dbg-sim-note 渲染、警示横幅不渲染、发送钮 = predictSend', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'dbg-warning').exists(), '缺省只预测不得渲染副作用横幅').toBe(false)
    expect(one(wrapper, 'dbg-sim-note').exists()).toBe(true)
    expect(one(wrapper, 'dbg-mode-sim').exists()).toBe(true)
    expect(one(wrapper, 'dbg-mode-replay').exists()).toBe(true)
    expect(one(wrapper, 'dbg-mode-sim').attributes('aria-pressed')).toBe('true')
    expect(one(wrapper, 'dbg-mode-replay').attributes('aria-pressed')).toBe('false')
    expect(one(wrapper, 'dbg-send').text()).toContain(t('v2.debug.predictSend'))
  })

  it('显式 ?mode=replay 进入 = 真实回放：dbg-warning 常驻、dbg-sim-note 不渲染、发送钮 = send 文案', async () => {
    const { wrapper } = await factory('/v2/debug?mode=replay')
    expect(one(wrapper, 'dbg-warning').exists(), '回放模式副作用横幅必须常驻').toBe(true)
    expect(one(wrapper, 'dbg-sim-note').exists()).toBe(false)
    expect(one(wrapper, 'dbg-mode-replay').attributes('aria-pressed')).toBe('true')
    expect(one(wrapper, 'dbg-send').text()).toContain(t('v2.debug.send'))
  })

  it('?mode=sim 进入 = 只预测：dbg-warning 退场、dbg-sim-note「只预测」说明、发送钮 = predictSend', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    expect(one(wrapper, 'dbg-warning').exists(), '只预测模式不得渲染副作用横幅').toBe(false)
    const note = one(wrapper, 'dbg-sim-note')
    expect(note.exists()).toBe(true)
    expect(note.text()).toContain(t('v2.debug.simNote'))
    expect(t('v2.debug.simNote')).toMatch(/不.*发送|不发送/)
    expect(one(wrapper, 'dbg-mode-sim').attributes('aria-pressed')).toBe('true')
    expect(one(wrapper, 'dbg-send').text()).toContain(t('v2.debug.predictSend'))
  })

  it('S17-U2 D-8：切回放先确认（dbg-replay-confirm）——确认后进回放、横幅换、query.mode=replay 同步', async () => {
    const { wrapper, router } = await factory()
    mocks.fcConfirm.mockResolvedValueOnce(true)
    await one(wrapper, 'dbg-mode-replay').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      title: t('v2.debug.replayConfirmTitle'),
      content: t('v2.debug.replayConfirmText'),
      testid: 'dbg-replay-confirm'
    }))
    expect(one(wrapper, 'dbg-warning').exists()).toBe(true)
    expect(one(wrapper, 'dbg-sim-note').exists()).toBe(false)
    expect(one(wrapper, 'dbg-mode-replay').attributes('aria-pressed')).toBe('true')
    expect(router.currentRoute.value.query.mode).toBe('replay')
    // 切回只预测无确认、横幅随之退场（URL 同步回 sim）
    mocks.fcConfirm.mockResolvedValueOnce(true)
    await one(wrapper, 'dbg-mode-sim').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'dbg-warning').exists()).toBe(false)
    expect(one(wrapper, 'dbg-sim-note').exists()).toBe(true)
    expect(router.currentRoute.value.query.mode).toBe('sim')
  })

  it('S17-U2 D-8：确认取消 → 留在只预测（横幅不出、query.mode 不写 replay、再点发送仍走 routeSimulate）', async () => {
    const { wrapper, router } = await factory()
    mocks.fcConfirm.mockResolvedValueOnce(false)
    await one(wrapper, 'dbg-mode-replay').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(one(wrapper, 'dbg-warning').exists()).toBe(false)
    expect(one(wrapper, 'dbg-sim-note').exists()).toBe(true)
    expect(one(wrapper, 'dbg-mode-sim').attributes('aria-pressed')).toBe('true')
    expect(router.currentRoute.value.query.mode).toBeUndefined()
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
    expect(mocks.debugReplay).not.toHaveBeenCalled()
  })

  it('S17-U2 D-8：不记忆选择——确认进回放后 query.mode 写入 URL（分享/刷新=显式意图），无本地持久化键', async () => {
    const { wrapper } = await factory('/v2/debug?mode=replay')
    expect(one(wrapper, 'dbg-mode-replay').attributes('aria-pressed')).toBe('true')
    // 重开一局（无 query）：回到缺省只预测——选择不粘住
    const { wrapper: w2 } = await factory()
    expect(one(w2, 'dbg-mode-sim').attributes('aria-pressed')).toBe('true')
  })
})

// ── 只预测发送 ───────────────────────────────────────────────────────────
describe('S13-U6-A — 只预测发送（route-simulate 直连，绝不触网）', () => {
  it('sim 模式发送：恰调 routeSimulate 一次、零调 debugReplay；响应渲染进预测卡；dbg-result/dbg-timeline 不渲染', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
    expect(mocks.debugReplay).not.toHaveBeenCalled()
    expect(mocks.routeSimulate).toHaveBeenCalledWith(
      expect.objectContaining({ path: '/api/o/1', method: 'GET' })
    )
    expect(one(wrapper, 'dbg-simulate').exists()).toBe(true)
    expect(one(wrapper, 'dbg-sim-route-name').text()).toContain('订单服务')
    expect(one(wrapper, 'dbg-result').exists(), '只预测没有真实响应查看器').toBe(false)
    expect(one(wrapper, 'dbg-timeline').exists()).toBe(false)
    // 发送钮文案回 predictSend
    expect(one(wrapper, 'dbg-send').text()).toContain(t('v2.debug.predictSend'))
  })

  it('sim 模式发送 payload 携带 remote_address（dbg-remote-address 可选输入）与 headers/query', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await one(wrapper, 'dbg-remote-address').setValue('10.0.0.9')
    await one(wrapper, 'dbg-header-key-0').setValue('X-Debug')
    await one(wrapper, 'dbg-header-value-0').setValue('1')
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledWith({
      path: '/api/o/1',
      method: 'GET',
      headers: { 'X-Debug': '1' },
      query: {},
      remote_address: '10.0.0.9'
    })
  })

  it('remote_address 留空 → payload 不带该键（可选项不凑数）', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledWith({
      path: '/api/o/1', method: 'GET', headers: {}, query: {}
    })
  })

  it('sim 发送失败 → dbg-error + 重试走 routeSimulate（同实参）；回放重试面不被复用', async () => {
    mocks.routeSimulate.mockRejectedValue(new Error('simulate down'))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(one(wrapper, 'dbg-error').exists()).toBe(true)
    mocks.routeSimulate.mockReset().mockResolvedValue(makeFullSimulate())
    await one(wrapper, 'dbg-retry').trigger('click')
    await flushPromises()
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ path: '/api/o/1' }))
    expect(mocks.debugReplay).not.toHaveBeenCalled()
    expect(one(wrapper, 'dbg-error').exists()).toBe(false)
  })

  it('sim 发送成功不进调试历史（历史 = 真实回放记录；预测无真实 status）', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(one(wrapper, 'dbg-history-empty').exists(), '预测记录不得混入调试历史').toBe(true)
    expect(wrapper.findAll('[data-testid^="dbg-history-item-"]').length).toBe(0)
  })

  it('回放模式发送仍走 debugReplay（S17-U2 D-9：显式 ?mode=replay + 选中路由），且 routeSimulate 零调用', async () => {
    const { wrapper } = await factory('/v2/debug?mode=replay')
    await one(wrapper, 'dbg-route-opt-5001').trigger('click')
    await flushPromises()
    await one(wrapper, 'dbg-path').setValue('/api/u/1')
    await send(wrapper)
    expect(mocks.debugReplay).toHaveBeenCalledTimes(1)
    expect(mocks.debugReplay).toHaveBeenCalledWith('5001', expect.objectContaining({ path: '/api/u/1' }))
    expect(mocks.routeSimulate).not.toHaveBeenCalled()
    expect(one(wrapper, 'dbg-result').exists()).toBe(true)
  })

  it('sim 模式发送钮 in-flight 禁用 + predicting 文案（防重复，对齐 replay 口径）', async () => {
    let resolveSim!: (v: unknown) => void
    mocks.routeSimulate.mockImplementation(() => new Promise((res) => { resolveSim = res }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await one(wrapper, 'dbg-send').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'dbg-send').attributes('disabled')).toBeDefined()
    expect(one(wrapper, 'dbg-send').text()).toContain(t('v2.debug.predicting'))
    resolveSim(makeFullSimulate())
    await flushPromises()
    expect(one(wrapper, 'dbg-send').attributes('disabled')).toBeUndefined()
  })
})

// ── 真值表 ───────────────────────────────────────────────────────────────
describe('S13-U6-A2 — 逐路由真值表 dbg-truth（两模式共用）', () => {
  it('按引擎顺序逐行：行 testid dbg-truth-{route_id}；赢家 + registered=false 的 note 各自如实', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const truth = one(wrapper, 'dbg-truth')
    expect(truth.exists()).toBe(true)
    const ids = wrapper.findAll('[data-testid^="dbg-truth-"]:not([data-testid^="dbg-truth-toggle"])')
      .map((r) => r.attributes('data-testid'))
    expect(ids.filter((id) => /^dbg-truth-\d+$/.test(id ?? '') || id === 'dbg-truth-candidate'))
      .toEqual(['dbg-truth-5002', 'dbg-truth-5003', 'dbg-truth-5004'])
    const win = one(wrapper, 'dbg-truth-5002')
    expect(win.text()).toContain('订单服务')
    expect(win.text()).toContain('BACKEND')
    expect(win.attributes('data-matched')).toBe('true')
    const unregistered = one(wrapper, 'dbg-truth-5004')
    expect(unregistered.text()).toContain(t('v2.debug.truthNotRegistered'))
    // registered=false 的 note 在展开态显示（收起态只有「未注册」徽标）
    await one(wrapper, 'dbg-truth-toggle-5004').trigger('click')
    expect(one(wrapper, 'dbg-truth-5004').text()).toContain('engine 不注册该路由')
  })

  it('逐谓词 ✓/✗：命中谓词 ✓、未命中 ✗（收起态紧凑真值可见）、INVALID 灰标 + note 原文（展开态）', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const win = one(wrapper, 'dbg-truth-5002')
    expect(win.text()).toContain('Path=/api/o/**')
    expect(win.text()).toContain('✓')
    const loser = one(wrapper, 'dbg-truth-5003')
    // 收起态：紧凑真值 marks（每谓词一枚 ✓/✗）即可见
    expect(loser.text()).toContain('✗')
    // 展开态：定义串原文 + INVALID note
    await one(wrapper, 'dbg-truth-toggle-5003').trigger('click')
    const loserOpen = one(wrapper, 'dbg-truth-5003')
    expect(loserOpen.text()).toContain('Path=/api/p/**')
    expect(loserOpen.text()).toContain('Weigh=a, b')
    expect(loserOpen.text()).toContain('fail-open')
  })

  it('缺省只展开赢家与候选；其余行收起，经 dbg-truth-toggle-{id} 点开', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    // 赢家缺省展开：谓词明细可见
    expect(one(wrapper, 'dbg-truth-5002').text()).toContain('Path=/api/o/**')
    // 非赢家缺省收起：谓词明细不可见（行本身在）
    expect(one(wrapper, 'dbg-truth-5003').exists()).toBe(true)
    expect(one(wrapper, 'dbg-truth-5003').text()).not.toContain('Path=/api/p/**')
    await one(wrapper, 'dbg-truth-toggle-5003').trigger('click')
    expect(one(wrapper, 'dbg-truth-5003').text()).toContain('Path=/api/p/**')
    // 再点收起
    await one(wrapper, 'dbg-truth-toggle-5003').trigger('click')
    expect(one(wrapper, 'dbg-truth-5003').text()).not.toContain('Path=/api/p/**')
  })

  it('候选草稿行：route_id=null → dbg-truth-candidate，缺省展开且 matched 高亮', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      route: { id: null, route_name: '草稿路由', route_type: 'BACKEND', path: '/api/d/**', upstream_url: 'http://10.0.0.9:9', candidate: true },
      evaluated: [
        {
          route_id: null, route_name: '草稿路由', route_type: 'BACKEND', candidate: true,
          registered: true, matched: true, path_matched: true,
          reason: 'path 匹配且排序最前（命中）',
          predicates: [{ definition: 'Path=/api/d/**', matched: true, status: 'OK' }],
          filters: []
        }
      ],
      forward_preview: { target_url: 'http://10.0.0.9:9/api/o/1', applied_filters: [], skipped_filters: [] }
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const row = one(wrapper, 'dbg-truth-candidate')
    expect(row.exists()).toBe(true)
    expect(row.text()).toContain('草稿路由')
    expect(row.attributes('data-matched')).toBe('true')
    expect(row.text()).toContain(t('v2.debug.candidateBadge'))
  })

  it('回放模式共用真值表：replay 内嵌 simulate（S13-B4 后同形状）也渲染真值表', async () => {
    mocks.debugReplay.mockResolvedValue(makeReplay({ simulate: makeFullSimulate() }))
    const { wrapper } = await factory('/v2/debug?mode=replay')
    await one(wrapper, 'dbg-route-opt-5001').trigger('click')
    await flushPromises()
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    expect(one(wrapper, 'dbg-truth').exists()).toBe(true)
    expect(one(wrapper, 'dbg-truth-5002').exists()).toBe(true)
  })
})

// ── 转发预览 ─────────────────────────────────────────────────────────────
describe('S13-U6-A2 — 转发预览 dbg-forward（三态）', () => {
  it('态一 BACKEND 命中：target_url（等宽）+ applied/skipped 过滤器', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const fwd = one(wrapper, 'dbg-forward')
    expect(fwd.exists()).toBe(true)
    expect(one(wrapper, 'dbg-forward-target').text()).toContain('http://10.0.0.12:9002/api/o/1')
    expect(fwd.text()).toContain(t('v2.debug.forwardApplied'))
    expect(fwd.text()).toContain('StripPrefix=1')
  })

  it('态二 终止（RedirectTo）：terminated_by + status + location，target_url 为空显占位', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      forward_preview: {
        target_url: null, terminated_by: 'RedirectTo=302, https://e.example.com',
        status: 302, location: 'https://e.example.com',
        applied_filters: ['RedirectTo=302, https://e.example.com'], skipped_filters: ['StripPrefix=1']
      }
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const term = one(wrapper, 'dbg-forward-terminated')
    expect(term.exists()).toBe(true)
    expect(term.text()).toContain('RedirectTo=302, https://e.example.com')
    expect(term.text()).toContain('302')
    expect(term.text()).toContain('https://e.example.com')
  })

  it('态三 forward_preview=null（无命中）：dbg-forward-none 一句原因', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: false, route: null,
      evaluated: [{
        route_id: '5003', route_name: '商品服务', route_type: 'BACKEND',
        registered: true, matched: false, path_matched: false,
        reason: 'path 不匹配：路由 /api/p/** vs 请求 /api/o/1',
        predicates: [{ definition: 'Path=/api/p/**', matched: false, status: 'OK' }], filters: []
      }],
      forward_preview: null, skipped_filters: []
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const none = one(wrapper, 'dbg-forward-none')
    expect(none.exists()).toBe(true)
    expect(none.text()).not.toBe('')
  })

  // S17-U2 S-5 改写（原「DISPATCH 命中 → 预览不适用」按新契约升级为分支落点预览）：
  // DISPATCH 命中且 dispatch 段存在 → dbg-forward-preview「命中 {条件} 分支 → {目标}」
  it('S17-U2 S-5：DISPATCH 命中分支可解析 → dbg-forward-preview「命中 PATH 分支 → 订单服务」（不染警示）', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: true,
      route: { id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**', upstream_url: '' },
      evaluated: [{
        route_id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH',
        registered: true, matched: true, path_matched: true,
        reason: 'path 匹配且排序最前（命中）',
        predicates: [{ definition: 'Path=/api/u/**', matched: true, status: 'OK' }], filters: []
      }],
      dispatch: {
        conditions: [{ condition_type: 'PATH', condition_value: '/api/pay', matched: true, reason: '前缀命中', target_route_name: '订单服务', target_resolvable: true }],
        weight_candidates: [],
        resolved_target: { id: '5002', route_name: '订单服务', route_type: 'BACKEND', path: '/api/o/**', upstream_url: 'http://10.0.0.12:9002' }
      },
      forward_preview: null, skipped_filters: []
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/u/1')
    await send(wrapper)
    const preview = one(wrapper, 'dbg-forward-preview')
    expect(preview.exists()).toBe(true)
    expect(preview.text()).toContain('命中 /api/pay 分支 → 订单服务')
    expect(preview.classes()).not.toContain('is-warn')
    expect(one(wrapper, 'dbg-forward-none').exists()).toBe(false)
    // 赢家上游位仍显 resolved_target（既有口径不变）
    const target = one(wrapper, 'dbg-dispatch-target')
    expect(target.exists()).toBe(true)
    expect(target.text()).toContain('订单服务')
  })

  it('S17-U2 S-5：命中分支但 target_resolvable=false → 「（目标未注册，实际会 502）」+ 警示色（与 S17-B2 同口径）', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: true,
      route: { id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**', upstream_url: '' },
      evaluated: [{
        route_id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH',
        registered: true, matched: true, path_matched: true,
        reason: 'path 匹配且排序最前（命中）',
        predicates: [{ definition: 'Path=/api/u/**', matched: true, status: 'OK' }], filters: []
      }],
      dispatch: {
        conditions: [{ condition_type: 'HEADER', condition_key: 'mode', condition_value: 'pay', operator: 'EQ', matched: true, reason: '头相等', target_route_name: 'payment_service', target_resolvable: false }],
        weight_candidates: [],
        resolved_target: null
      },
      forward_preview: null, skipped_filters: []
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/u/1')
    await send(wrapper)
    const preview = one(wrapper, 'dbg-forward-preview')
    expect(preview.exists()).toBe(true)
    expect(preview.text()).toContain('命中 pay 分支 → payment_service（目标未注册，实际会 502）')
    expect(preview.classes()).toContain('is-warn')
    // 无可解析目标 → dbg-dispatch-target 不渲染（resolved_target=null）
    expect(one(wrapper, 'dbg-dispatch-target').exists()).toBe(false)
  })

  it('S17-U2 S-5：DISPATCH 命中但无分支命中 → 「无匹配分支，实际会 404」（与 S17-B2 同口径）', async () => {
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: true,
      route: { id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**', upstream_url: '' },
      evaluated: [{
        route_id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH',
        registered: true, matched: true, path_matched: true,
        reason: 'path 匹配且排序最前（命中）',
        predicates: [{ definition: 'Path=/api/u/**', matched: true, status: 'OK' }], filters: []
      }],
      dispatch: {
        conditions: [
          { condition_type: 'HEADER', condition_key: 'mode', condition_value: 'pay', matched: false, target_route_name: 'payment_service', target_resolvable: false },
          { condition_type: 'QUERY', condition_key: 'v', condition_value: '2', matched: false, target_route_name: '订单服务', target_resolvable: true }
        ],
        weight_candidates: [],
        resolved_target: null
      },
      forward_preview: null, skipped_filters: []
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/u/9')
    await send(wrapper)
    const preview = one(wrapper, 'dbg-forward-preview')
    expect(preview.exists()).toBe(true)
    expect(preview.text()).toContain(t('v2.debug.forwardPreviewNoBranch'))
    expect(preview.classes()).toContain('is-warn')
  })

  it('S17-U2 S-5 边界：候选壳 / 无 dispatch 段（旧后端）→ 不出分支预览，回退 forwardNoneDispatch 通用说明', async () => {
    // 候选分发壳：后端走 emptyDispatch，分支真值不可知 → 不造数
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: true,
      route: { id: null, route_name: '草稿分发', route_type: 'DISPATCH', path: '/api/d/**', upstream_url: '', candidate: true },
      evaluated: [{ route_id: null, route_name: '草稿分发', route_type: 'DISPATCH', candidate: true, registered: true, matched: true, path_matched: true, reason: '候选壳', predicates: [], filters: [] }],
      dispatch: { conditions: [], weight_candidates: [], resolved_target: null },
      forward_preview: null, skipped_filters: []
    }))
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/d/1')
    await send(wrapper)
    expect(one(wrapper, 'dbg-forward-preview').exists()).toBe(false)
    expect(one(wrapper, 'dbg-forward-none').text()).toContain(t('v2.debug.forwardNoneDispatch'))
    // 旧后端无 dispatch 段：同样回退通用说明
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate({
      matched: true,
      route: { id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**', upstream_url: '' },
      evaluated: [{ route_id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', registered: true, matched: true, path_matched: true, reason: '命中', predicates: [], filters: [] }],
      dispatch: undefined,
      forward_preview: null, skipped_filters: []
    }))
    const w2 = await factory('/v2/debug?mode=sim')
    await one(w2.wrapper, 'dbg-path').setValue('/api/u/1')
    await send(w2.wrapper)
    expect(one(w2.wrapper, 'dbg-forward-preview').exists()).toBe(false)
    expect(one(w2.wrapper, 'dbg-forward-none').text()).toContain(t('v2.debug.forwardNoneDispatch'))
  })
})

// ── 候选草稿 ─────────────────────────────────────────────────────────────
describe('S13-U6-A3 — 候选草稿（query.candidate 预填）', () => {
  const candidate = {
    route_name: 'vip_route', route_type: 'BACKEND', path: '/api/u/vip/**',
    predicates: ['Method=GET'], filters: ['AddRequestHeader=X-Vip, 1'], order: -5,
    upstream_url: 'http://10.0.0.30:9003'
  }

  it('合法 JSON → dbg-candidate 胶囊（候选草稿：{route_name}）+ 清除钮；预测请求自动带 candidate', async () => {
    const { wrapper } = await factory(`/v2/debug${candidateQuery(candidate)}`)
    const cap = one(wrapper, 'dbg-candidate')
    expect(cap.exists()).toBe(true)
    expect(cap.text()).toContain(t('v2.debug.candidateTag'))
    expect(cap.text()).toContain('vip_route')
    await one(wrapper, 'dbg-path').setValue('/api/u/vip/1')
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledWith(expect.objectContaining({ candidate }))
  })

  it('点击 dbg-candidate-clear：胶囊退场、后续预测请求不带 candidate', async () => {
    const { wrapper } = await factory(`/v2/debug${candidateQuery(candidate)}`)
    await one(wrapper, 'dbg-candidate-clear').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'dbg-candidate').exists()).toBe(false)
    await one(wrapper, 'dbg-path').setValue('/api/u/vip/1')
    await send(wrapper)
    const payload = mocks.routeSimulate.mock.calls[0][0] as Record<string, unknown>
    expect('candidate' in payload).toBe(false)
  })

  it('坏 JSON → dbg-candidate-error 行内提示、不渲染胶囊、预测请求不带 candidate', async () => {
    const { wrapper } = await factory(`/v2/debug?mode=sim&candidate=${encodeURIComponent('{oops')}`)
    expect(one(wrapper, 'dbg-candidate').exists()).toBe(false)
    const err = one(wrapper, 'dbg-candidate-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.debug.candidateInvalid'))
    await one(wrapper, 'dbg-path').setValue('/x')
    await send(wrapper)
    const payload = mocks.routeSimulate.mock.calls[0][0] as Record<string, unknown>
    expect('candidate' in payload).toBe(false)
  })
})

// ── query 预填 ───────────────────────────────────────────────────────────
describe('S13-U6-A3 — query 预填（mode/path/method/route_id/headers，URL 可分享）', () => {
  it('path/method 直接回填表单；headers JSON 对象展开成 KV 行', async () => {
    const headers = encodeURIComponent(JSON.stringify({ 'X-Debug': '1', 'X-Req-Id': 'abc' }))
    const { wrapper } = await factory(`/v2/debug?mode=sim&path=%2Fapi%2Fo%2F1&method=POST&headers=${headers}`)
    expect((one(wrapper, 'dbg-path').element as HTMLInputElement).value).toBe('/api/o/1')
    expect((one(wrapper, 'dbg-method').element as HTMLSelectElement).value).toBe('POST')
    expect((one(wrapper, 'dbg-header-key-0').element as HTMLInputElement).value).toBe('X-Debug')
    expect((one(wrapper, 'dbg-header-value-0').element as HTMLInputElement).value).toBe('1')
    expect((one(wrapper, 'dbg-header-key-1').element as HTMLInputElement).value).toBe('X-Req-Id')
    // 预填不丢：URL query 仍在（可分享）
    const { router } = await factory('/v2/debug?mode=sim&path=%2Fx')
    expect(router.currentRoute.value.query.path).toBe('/x')
  })

  it('route_id → 选中路由选择器；无 path query 时用该路由 path 回填（剥尾 glob）', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim&route_id=5002')
    expect(one(wrapper, 'dbg-route-opt-5002').attributes('data-selected')).toBe('true')
    expect((one(wrapper, 'dbg-path').element as HTMLInputElement).value).toBe('/api/o/')
  })

  it('route_id + path 同给：path 以 query 为准，不被路由回填覆盖', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim&route_id=5002&path=%2Fapi%2Fo%2F9')
    expect((one(wrapper, 'dbg-path').element as HTMLInputElement).value).toBe('/api/o/9')
    expect(one(wrapper, 'dbg-route-opt-5002').attributes('data-selected')).toBe('true')
  })

  it('method 不在四值白名单 → 保持缺省 GET（不崩）', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim&method=PATCH')
    expect((one(wrapper, 'dbg-method').element as HTMLSelectElement).value).toBe('GET')
  })
})

// ── 复制 cURL 目标 ───────────────────────────────────────────────────────
describe('S13-U6-A5 — 复制 cURL 目标 = 网关地址（不是管理端）', () => {
  it('writeText 串打网关 base（src/config/gateway 常量 = 9300 口径，与后端 GATEWAY4J_GATEWAY_URL 缺省同义）', async () => {
    expect(GATEWAY_BASE_URL).toMatch(/^http:\/\/(localhost|127\.0\.0\.1):9300$/)
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await one(wrapper, 'dbg-copy-curl').trigger('click')
    await flushPromises()
    expect(mocks.clipboardWrite).toHaveBeenCalledTimes(1)
    const curl = String(mocks.clipboardWrite.mock.calls[0][0])
    expect(curl.startsWith(`curl -X GET '${GATEWAY_BASE_URL}/api/o/1'`)).toBe(true)
    expect(curl).not.toContain(':9301')
    expect(curl).not.toContain(':9302')
  })
})

// ═══════════════ S17-U2 D-9：回放模式目标路由必选 ═══════════════
// 缺陷（第四轮巡检 D-9）：界面说「未选择路由：按路径走网关正常决策」，真实回放却不选路由
// 直接发 → 红条后端原话「缺少必要参数: [route_id]」。裁决 A：回放路由必选——未选时发送钮
// disabled + 内联提示 dbg-route-required「真实回放需先选择目标路由」，不发请求；「按路径
// 走网关正常决策」说明改为只预测模式专属（dbg-route-empty）。
describe('S17-U2 D-9 — 回放目标路由必选（未选拦下、只预测不受影响）', () => {
  it('回放 + 未选路由 → dbg-send disabled + dbg-route-required 提示；点击零请求、无后端原话错误条', async () => {
    const { wrapper } = await factory('/v2/debug?mode=replay')
    await one(wrapper, 'dbg-path').setValue('/api/o/7')
    const hint = one(wrapper, 'dbg-route-required')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.debug.routeRequired'))
    expect(hint.attributes('role')).toBe('alert')
    // 只预测专属说明不得在回放态出现
    expect(one(wrapper, 'dbg-route-empty').exists()).toBe(false)
    expect(one(wrapper, 'dbg-send').attributes('disabled')).toBeDefined()
    await send(wrapper)
    expect(mocks.debugReplay).not.toHaveBeenCalled()
    expect(one(wrapper, 'dbg-error').exists(), '不发请求、不出后端原话').toBe(false)
  })

  it('回放 + 选中路由 → 发送钮恢复可点，发送走 debugReplay(选中路由)', async () => {
    const { wrapper } = await factory('/v2/debug?mode=replay')
    await one(wrapper, 'dbg-route-opt-5001').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'dbg-route-required').exists()).toBe(false)
    expect(one(wrapper, 'dbg-send').attributes('disabled')).toBeUndefined()
    // 选中路由回填 /api/u/ 后手改路径再发（回填不锁输入，既有口径）
    await one(wrapper, 'dbg-path').setValue('/api/o/7')
    await send(wrapper)
    expect(mocks.debugReplay).toHaveBeenCalledTimes(1)
    expect(mocks.debugReplay).toHaveBeenCalledWith('5001', expect.objectContaining({ path: '/api/o/7' }))
  })

  it('只预测 + 未选路由不受影响：dbg-route-empty「按路径走网关正常决策」说明、发送可点照发', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/7')
    expect(one(wrapper, 'dbg-route-empty').text()).toContain(t('v2.debug.routeSelectEmpty'))
    expect(one(wrapper, 'dbg-route-required').exists()).toBe(false)
    expect(one(wrapper, 'dbg-send').attributes('disabled')).toBeUndefined()
    await send(wrapper)
    expect(mocks.routeSimulate).toHaveBeenCalledTimes(1)
    expect(mocks.debugReplay).not.toHaveBeenCalled()
  })

  it('FcConfirm testid 通道：confirm({ testid }) → FcConfirm 内容根带 data-testid（dbg-replay-confirm 契约落点）', async () => {
    const FcConfirm = (await import('@/components/overlay/FcConfirm.vue')).default
    const { createApp, h } = await import('vue')
    const app = createApp({ render: () => h(FcConfirm, { open: true, title: 'x', content: 'y', testid: 'dbg-replay-confirm' }) })
    app.use(i18n)
    const host = document.createElement('div')
    document.body.appendChild(host)
    app.mount(host)
    await new Promise((r) => setTimeout(r, 0))
    expect(document.querySelector('[data-testid="dbg-replay-confirm"]')).toBeTruthy()
    app.unmount()
    host.remove()
  })
})

// ═══════════════ S24-U3（契约 §16.7）：模拟链路项配置 + 顶层 overridden ═══════════════
// 每项可展开看 binding_config / effective_config（dbg-sim-item-cfg-{plugin_id}）；
// 顶层 overridden 非空 → 链下「被本路由覆盖：A、B」一行（dbg-sim-overridden）。

/** S24-U3 fixture：共享段项（binding_id/binding_config/effective_config）+ 路由段项（另有
 *  bound_route_id/bound_route_name）+ 顶层 overridden；顺序 = 后端数组原序（共享段在前） */
function s24Simulate(over: Record<string, unknown> = {}) {
  return makeFullSimulate({
    plugins: [
      { id: '81', plugin_id: 'g1', plugin_name: '共享跟踪', plugin_type: 'BUILTIN', stages: ['PRE'], sort_order: 1, binding_id: '90', binding_config: '{}', effective_config: '{"sample":1}' },
      { plugin_id: '82', plugin_name: '路由JWT校验', plugin_type: 'BUILTIN', stages: ['PRE'], plugin_status: 'ENABLED', sort_order: 1, binding_config: '{"mode":"strict"}', effective_config: '{"mode":"strict","limit":9}', bound_route_id: '5002', bound_route_name: '订单服务' }
    ],
    overridden: [
      { plugin_id: 'g9', plugin_name: '共享审计', binding_id: '97' }
    ],
    ...over
  })
}

describe('S24-U3 — 模拟链路：项内配置（dbg-sim-item-cfg-{plugin_id}）+ 顶层 overridden（dbg-sim-overridden）', () => {
  it('i18n：simOverridden / simItemBinding / simItemEffective 双语存在', () => {
    for (const key of ['simOverridden', 'simItemBinding', 'simItemEffective']) {
      expect(dig(zhCN, `v2.debug.${key}`), `zh-CN 缺少 v2.debug.${key}`).toBeDefined()
      expect(dig(enUS, `v2.debug.${key}`), `en-US 缺少 v2.debug.${key}`).toBeDefined()
    }
  })

  it('项可展开：点击项 → dbg-sim-item-cfg-{plugin_id} 显示 binding_config 与 effective_config（后端顺序不变：共享段在前、路由段在后）', async () => {
    mocks.routeSimulate.mockReset().mockResolvedValue(s24Simulate())
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const items = wrapper.findAll('[data-testid^="dbg-sim-chain-item-"]')
    expect(items).toHaveLength(2)
    expect(items[0].text()).toContain('共享跟踪')
    expect(items[1].text()).toContain('路由JWT校验')

    await one(wrapper, 'dbg-sim-chain-toggle-0').trigger('click')
    await flushPromises()
    const cfg = one(wrapper, 'dbg-sim-item-cfg-g1')
    expect(cfg.exists(), '共享段项展开后需出 dbg-sim-item-cfg-g1').toBe(true)
    expect(cfg.text()).toContain(t('v2.debug.simItemBinding'))
    expect(cfg.text()).toContain('{}')
    expect(cfg.text()).toContain(t('v2.debug.simItemEffective'))
    expect(cfg.text()).toContain('{"sample":1}')

    await one(wrapper, 'dbg-sim-chain-toggle-1').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'dbg-sim-item-cfg-82').text()).toContain('{"mode":"strict","limit":9}')
  })

  it('顶层 overridden 非空 → dbg-sim-overridden「被本路由覆盖：共享审计」；空/缺省 → 不渲染', async () => {
    mocks.routeSimulate.mockReset().mockResolvedValue(s24Simulate())
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const line = one(wrapper, 'dbg-sim-overridden')
    expect(line.exists(), 'overridden 非空需出一行').toBe(true)
    expect(line.text()).toContain(t('v2.debug.simOverridden').replace('{names}', ''))
    expect(line.text()).toContain('共享审计')
    expect(one(wrapper, 'dbg-sim-chain').text()).not.toContain('共享审计')

    // 缺省 fixture（无 overridden 键）→ 不渲染（同测试内显式还原缺省 mock——beforeEach 不重跑）
    mocks.routeSimulate.mockResolvedValue(makeFullSimulate())
    const w2 = await factory('/v2/debug?mode=sim')
    await one(w2.wrapper, 'dbg-path').setValue('/api/o/1')
    await send(w2.wrapper)
    expect(one(w2.wrapper, 'dbg-sim-overridden').exists()).toBe(false)
  })

  it('旧形状项（无 binding_config / effective_config）→ 展开落 {} 与 —（缺口不造数），testid 用 plugin_id', async () => {
    const { wrapper } = await factory('/v2/debug?mode=sim')
    await one(wrapper, 'dbg-path').setValue('/api/o/1')
    await send(wrapper)
    const items = wrapper.findAll('[data-testid^="dbg-sim-chain-item-"]')
    expect(items.length).toBeGreaterThan(0)
    await one(wrapper, 'dbg-sim-chain-toggle-0').trigger('click')
    await flushPromises()
    const cfg = one(wrapper, 'dbg-sim-item-cfg-sign')
    expect(cfg.exists()).toBe(true)
    expect(cfg.text()).toContain('{}')
    expect(cfg.text()).toContain('—')
  })
})
