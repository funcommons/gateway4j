import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：调试台路由清单加载失败补「重试」钮（契约 §11 S13-U1）。
 * 现状：listRoutes 失败 → dbg-rp-note 只出一句 routeLoadFailed 文案，无重试入口，
 * 路由选择器空转。裁决：失败文案升级为错误条 + 重试，点击重拉；失败时
 * dbg-route-empty「未选路由」指引不得同显（避免误读成「没有可选路由」）。
 */

const mocks = vi.hoisted(() => ({
  debugReplay: vi.fn(),
  listRoutes: vi.fn(),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/debug', () => ({ debugReplay: mocks.debugReplay }))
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

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/debug', component: Debug as any },
      { path: '/v2/routes', component: stub }
    ]
  })
  await router.push('/v2/debug')
  await router.isReady()
  const wrapper = mount(Debug, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listRoutes.mockReset().mockResolvedValue([makeNode('5001', { route_name: '用户服务分发' })])
})

describe('v2 debug — 路由清单加载失败补重试（S13-U1）', () => {
  it('listRoutes reject → dbg-routes-error 错误条 + 重试钮；dbg-route-empty 指引不得同显', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('db down'))
    const { wrapper } = await factory()
    const err = one(wrapper, 'dbg-routes-error')
    expect(err.exists(), '路由清单失败应有 dbg-routes-error').toBe(true)
    expect(err.text()).toContain(t('v2.debug.routeLoadFailed'))
    expect(err.attributes('role')).toBe('alert')
    expect(one(wrapper, 'dbg-routes-error-retry').exists(), '应有重试按钮').toBe(true)
    expect(one(wrapper, 'dbg-route-empty').exists(), '失败时不得渲染「未选路由」指引').toBe(false)
  })

  it('点击 dbg-routes-retry 重新拉取：成功后错误条退场、选项行恢复', async () => {
    mocks.listRoutes.mockRejectedValueOnce(new Error('db down'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'dbg-routes-error').exists()).toBe(true)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    await one(wrapper, 'dbg-routes-error-retry').trigger('click')
    await flushPromises()
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'dbg-routes-error').exists()).toBe(false)
    expect(one(wrapper, 'dbg-route-opt-5001').exists()).toBe(true)
  })
})
