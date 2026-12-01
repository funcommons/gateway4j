import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：发布页 — pub-error 补「重试」钮 + diff 懒加载失败要显式（契约 §11 S13-U1）。
 * 现状：版本加载失败有 pub-error 但无重试入口；viewDiffAt 失败静默 diff=null，
 * 点「查看 diff」无任何反馈。裁决：pub-error 带重试；diff 失败出 pub-diff-error + 重试。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  publishRoute: vi.fn(),
  getRouteVersions: vi.fn(),
  getRouteVersionDiff: vi.fn(),
  fetchTrafficSummary: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true),
  start: vi.fn(),
  stop: vi.fn(),
  retry: vi.fn()
}))

vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  publishRoute: mocks.publishRoute,
  getRouteVersions: mocks.getRouteVersions,
  getRouteVersionDiff: mocks.getRouteVersionDiff
}))
vi.mock('@/api/v2', () => ({ fetchTrafficSummary: mocks.fetchTrafficSummary }))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Publish from '@/views-v2/publish/Publish.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeVersion(v: string) {
  return {
    id: `ver-${v}`, route_id: 'r1', config_version: v,
    change_type: v === 'v1' ? 'CREATE' : 'PUBLISH',
    snapshot_data: {}, change_description: null,
    actor: 'admin', published_at: 1793750400000
  }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/publish/:id', component: Publish as any },
      { path: '/v2/routes', component: stub },
      { path: '/v2/routes/:id/detail', component: stub },
      { path: '/v2/routes/tree/:id', component: stub }
    ]
  })
  await router.push('/v2/publish/r1')
  await router.isReady()
  const wrapper = mount(Publish, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const byTestid = (w: VueWrapper<any>, sel: string) => w.find(`[data-testid="${sel}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([])
  mocks.publishRoute.mockReset().mockResolvedValue({})
  mocks.getRouteVersions.mockReset().mockResolvedValue([makeVersion('v2'), makeVersion('v1')])
  mocks.getRouteVersionDiff.mockReset().mockResolvedValue([{ field: 'timeout', from: '3s', to: '5s' }])
  mocks.fetchTrafficSummary.mockReset().mockResolvedValue([])
})

describe('v2 publish — pub-error（版本加载失败）补重试钮', () => {
  it('getRouteVersions reject → pub-error 带重试钮；点击重试成功后错误条退场、时间线恢复', async () => {
    mocks.getRouteVersions.mockRejectedValueOnce(new Error('versions down'))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-error').exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-error-retry').exists(), 'pub-error 应带重试按钮').toBe(true)
    expect(mocks.getRouteVersions).toHaveBeenCalledTimes(1)
    await byTestid(wrapper, 'pub-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.getRouteVersions).toHaveBeenCalledTimes(2)
    expect(byTestid(wrapper, 'pub-error').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-version-row-v2').exists()).toBe(true)
  })
})

describe('v2 publish — diff 懒加载失败要显式（不再静默 diff=null）', () => {
  it('getRouteVersionDiff reject → pub-diff-error + 重试钮；点击重拉成功后出 diff 卡', async () => {
    mocks.getRouteVersionDiff.mockRejectedValueOnce(new Error('diff down'))
    const { wrapper } = await factory()
    await byTestid(wrapper, 'pub-diff-btn-v2').trigger('click')
    await flushPromises()
    const err = byTestid(wrapper, 'pub-diff-error')
    expect(err.exists(), 'diff 拉取失败应有 pub-diff-error').toBe(true)
    expect(err.text()).toContain(t('v2.publish.errorDiff'))
    expect(err.attributes('role')).toBe('alert')
    expect(byTestid(wrapper, 'pub-diff-error-retry').exists(), 'diff 错误条应带重试按钮').toBe(true)
    expect(byTestid(wrapper, 'pub-diff-card').exists()).toBe(false)
    expect(mocks.getRouteVersionDiff).toHaveBeenCalledTimes(1)
    await byTestid(wrapper, 'pub-diff-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.getRouteVersionDiff).toHaveBeenCalledTimes(2)
    expect(byTestid(wrapper, 'pub-diff-error').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-diff-card').exists()).toBe(true)
  })

  it('i18n key v2.publish.errorDiff 双语存在', () => {
    expect(dig(zhCN, 'v2.publish.errorDiff'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.publish.errorDiff'), 'en-US 缺 key').toBeDefined()
  })
})

describe('v2 publish — S15-U4-4 影响面取数失败显式（不再静默「—」）', () => {
  it('fetchTrafficSummary reject → pub-impact-error（文案含「影响面数据加载失败」）+ pub-impact-retry；precheck 四项不受影响', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('traffic down'))
    const { wrapper } = await factory()
    const err = byTestid(wrapper, 'pub-impact-error')
    expect(err.exists(), '影响面取数失败应出显式失败条').toBe(true)
    expect(err.text()).toContain(t('v2.publish.errorImpact'))
    expect(err.text()).toContain('影响面数据加载失败')
    expect(err.attributes('role')).toBe('alert')
    expect(byTestid(wrapper, 'pub-impact-retry').exists(), '失败条带重试钮 pub-impact-retry').toBe(true)
    // U4-4 边界：失败条只属于影响面卡，不得改变 pub-precheck 四项的 state
    // （上游可达性行「行缺失/降级 → skipped」语义由 U3 票处理，本票不碰）
    expect(byTestid(wrapper, 'pub-precheck').exists()).toBe(true)
    expect(byTestid(wrapper, 'pub-precheck-upstream').exists()).toBe(true)
  })

  it('点 pub-impact-retry → 重新请求 traffic-summary；成功后错误条退场', async () => {
    mocks.fetchTrafficSummary.mockRejectedValueOnce(new Error('traffic down'))
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-impact-error').exists()).toBe(true)
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(1)
    await byTestid(wrapper, 'pub-impact-retry').trigger('click')
    await flushPromises()
    expect(mocks.fetchTrafficSummary).toHaveBeenCalledTimes(2)
    expect(byTestid(wrapper, 'pub-impact-error').exists(), '重试成功后失败条退场').toBe(false)
  })

  it('成功且 0 流量仍显示 0（0 ≠ 失败，不出错误条）', async () => {
    mocks.fetchTrafficSummary.mockResolvedValue([{ route_id: 'r1', hits_24h: 0 }] as any)
    const { wrapper } = await factory()
    expect(byTestid(wrapper, 'pub-impact-error').exists()).toBe(false)
    expect(byTestid(wrapper, 'pub-impact-hits').text())
      .toContain(String(dig(zhCN, 'v2.publish.impactHits')).replace('{n}', '0'))
  })

  it('i18n key v2.publish.errorImpact 双语存在', () => {
    expect(dig(zhCN, 'v2.publish.errorImpact'), 'zh-CN 缺 key').toBeDefined()
    expect(dig(enUS, 'v2.publish.errorImpact'), 'en-US 缺 key').toBeDefined()
  })
})
