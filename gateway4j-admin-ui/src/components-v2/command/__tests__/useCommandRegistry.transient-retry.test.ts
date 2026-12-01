import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { defineComponent, h } from 'vue'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { BusinessError } from '@/api/http'
import type { RouteNode } from '@/api/routes'

/**
 * S14-U3-T：⌘K 搜索的瞬时故障退避重试（契约 docs/ui-v2/实施契约.md §11 S14-U3）。
 *
 * 基线（P3-a⑤ 既有）：搜索失败 → searchError（「搜索失败，请重试」）+ 成功一侧结果保留 +
 * 下次输入自然重查，绝不登出 —— CommandPalette.polish.test.ts 以普通 Error 钉过。
 * 本文件补 S14-U3 口径：瞬时失败（信封 10001 = HTTP 500+信封 / HTTP 200+信封 两形态汇合后的
 * 共同产物；裸 5xx / 网络错误同理）先退避重试至多 2 次（800/1600ms），耗尽才落 searchError；
 * 非瞬时失败（普通 Error / 鉴权类业务码）不重试，首次失败即错误态（既有用例零改动的前提）。
 * 组件层 DOM（cmd-error）由 CommandPalette* 契约文件覆盖，本文件直驱 useCommandRegistry。
 */

const mocks = vi.hoisted(() => ({
  listRoutes: vi.fn(),
  listPlugins: vi.fn()
}))

vi.mock('@/api/routes', () => ({ listRoutes: mocks.listRoutes }))
vi.mock('@/api/plugins', () => ({ listPlugins: mocks.listPlugins }))

import { useCommandRegistry } from '@/components-v2/command/useCommandRegistry'

function makeRoute(id: string, routeName: string, routePath: string): RouteNode {
  return {
    id,
    route_name: routeName,
    route_type: 'BACKEND',
    path: routePath,
    upstream_url: 'http://10.0.0.11:9001',
    status: 'PUBLISHED',
    sort_order: 0,
    config_version: '1',
    created_at: 0,
    updated_at: 0,
    plugins: [],
    children: []
  }
}
const ROUTES = [makeRoute('r1', 'user_service', '/api/user/**'), makeRoute('r2', 'order_service', '/api/order/**')]
const PLUGINS_PAGE = { records: [{ id: 'p1', plugin_id: 'user-auth', plugin_name: 'user_auth', plugin_type: 'BUILTIN', plugin_phase: 'PRE', scope: 'GLOBAL', status: 'ENABLED', sort_order: 0, config: '{}' }], total: 1, size: 20, current: 1, pages: 1 }

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

const Harness = defineComponent({
  name: 'CmdRegistryHarness',
  setup(_, { expose }) {
    const reg = useCommandRegistry({ toggleTheme: () => {} })
    expose({ reg })
    return () => h('div')
  }
})

async function factory() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:pathMatch(.*)*', name: 'any', component: Harness as never }]
  })
  await router.push('/v2/overview')
  await router.isReady()
  const pinia = createPinia()
  setActivePinia(pinia)
  const wrapper = mount(Harness, { global: { plugins: [pinia, i18n, router] } })
  return { wrapper, reg: (wrapper.vm as unknown as { reg: ReturnType<typeof useCommandRegistry> }).reg }
}

/** 输入 query 并推进 200ms 防抖到点（useDebounce 到点 → flush:'sync' watcher 同步发起首查） */
async function typeQuery(reg: ReturnType<typeof useCommandRegistry>, q: string) {
  reg.query.value = q
  await vi.advanceTimersByTimeAsync(200)
}

beforeEach(() => {
  vi.useFakeTimers()
  mocks.listRoutes.mockReset().mockResolvedValue(ROUTES)
  mocks.listPlugins.mockReset().mockResolvedValue(PLUGINS_PAGE)
  localStorage.setItem('gw4j_token', 't1')
  sessionStorage.removeItem('gw4j_kicked')
  window.history.replaceState({}, '', '/v2/overview')
})

afterEach(() => {
  vi.useRealTimers()
})

describe('useCommandRegistry — 搜索瞬时故障退避重试（S14-U3）', () => {
  it('listRoutes 10001 失败 2 次 → 自动重试第 3 次成功：routeHits 回填、searchError 全程不出现', async () => {
    const { wrapper, reg } = await factory()
    mocks.listRoutes
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockRejectedValueOnce(new BusinessError(10001, '系统繁忙'))
      .mockResolvedValueOnce(ROUTES)
    await typeQuery(reg, 'user')
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
    expect(reg.searchError.value, '仍在退避窗口内不得先报错误态').toBe(false)
    await vi.advanceTimersByTimeAsync(800)
    expect(mocks.listRoutes).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1600)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试').toHaveBeenCalledTimes(3)
    expect(reg.searchError.value).toBe(false)
    expect(reg.flatOptions.value.map((o) => o.id), '重试成功后结果回填（route 组选项出现）').toContain('cmd-item-route-r1')
    expect(reg.loading.value).toBe(false)
    expect(wrapper.exists()).toBe(true)
  })

  it('listRoutes 10001 耗尽（连续 3 次）→ searchError 落地；不登出（kicked 零置位、token 保留）', async () => {
    const { reg } = await factory()
    mocks.listRoutes.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    await typeQuery(reg, 'user')
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.listRoutes, '1 首发 + 2 重试，耗尽即止').toHaveBeenCalledTimes(3)
    expect(reg.searchError.value, '耗尽后落既有搜索失败态').toBe(true)
    expect(reg.flatOptions.value.map((o) => o.id).filter((id) => id.startsWith('cmd-item-route-'))).toEqual([])
    expect(sessionStorage.getItem('gw4j_kicked'), '绝不登出').toBeNull()
    expect(localStorage.getItem('gw4j_token'), 'token 不得被清').toBe('t1')
  })

  it('listPlugins 10001 耗尽 → searchError；成功一侧 routes 结果保留不吞（P3-a⑤ 契约随迁）', async () => {
    const { reg } = await factory()
    mocks.listPlugins.mockRejectedValue(new BusinessError(10001, '系统繁忙'))
    await typeQuery(reg, 'user')
    await vi.advanceTimersByTimeAsync(800 + 1600 + 50)
    await flushPromises()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(3)
    expect(reg.searchError.value).toBe(true)
    expect(reg.flatOptions.value.map((o) => o.id), '失败侧不得吞掉成功侧').toContain('cmd-item-route-r1')
  })

  it('非瞬时失败（普通 Error / 鉴权 10200）→ 不重试，首次失败即 searchError（既有语义零改动）', async () => {
    const { reg } = await factory()
    mocks.listRoutes.mockRejectedValue(new Error('db down'))
    await typeQuery(reg, 'user')
    await flushPromises()
    expect(mocks.listRoutes, '普通 Error 不进退避').toHaveBeenCalledTimes(1)
    expect(reg.searchError.value).toBe(true)

    mocks.listRoutes.mockReset().mockRejectedValue(new BusinessError(10200, '未登录'))
    await typeQuery(reg, 'order')
    await flushPromises()
    expect(mocks.listRoutes, '鉴权类业务码不进退避').toHaveBeenCalledTimes(1)
    expect(reg.searchError.value).toBe(true)
  })
})
