import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mount, flushPromises } from '@vue/test-utils'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

/**
 * S13-U1-T：被登出后的可见提示（契约 §11 S13-U1）。
 * http.ts 登出前不在 /login 时置 sessionStorage 'gw4j_kicked'（http.ts KICKED_KEY）；
 * Login 页挂载时消费该旗标 → 行内可见提示（auth-kicked，role=alert，i18n 双语），用后即清。
 */

const storageMock = () => {
  const store = new Map<string, string>()
  return {
    getItem: (k: string) => store.get(k) ?? null,
    setItem: (k: string, v: string) => void store.set(k, String(v)),
    removeItem: (k: string) => void store.delete(k),
    clear: () => void store.clear(),
  }
}
const sessionStorageMock = storageMock()
Object.defineProperty(globalThis, 'sessionStorage', { value: sessionStorageMock, configurable: true })

const mocks = vi.hoisted(() => ({ doLogin: vi.fn() }))
vi.mock('@/store/auth', () => ({ useAuthStore: () => ({ doLogin: mocks.doLogin }) }))
vi.mock('@/components/display/FcSectionCard.vue', () => ({
  default: { name: 'FcSectionCard', props: ['width'], template: '<div class="section-card-stub"><slot /></div>' }
}))

import Login from '@/views-v2/auth/Login.vue'

const i18n = createI18n({
  legacy: false,
  locale: 'zh-CN',
  fallbackLocale: 'en-US',
  messages: { 'zh-CN': zhCN, 'en-US': enUS }
})

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: { template: '<div />' } },
      { path: '/login', name: 'Login', component: { template: '<div />' } },
      { path: '/v2/overview', component: { template: '<div />' } }
    ]
  })
}

beforeEach(() => {
  setActivePinia(createPinia())
  sessionStorageMock.clear()
})

async function factory() {
  const router = makeRouter()
  await router.push('/login')
  await router.isReady()
  const wrapper = mount(Login, {
    global: {
      plugins: [i18n, router],
      stubs: {
        'el-form': { template: '<form><slot /></form>' },
        'el-form-item': { template: '<div><slot /></div>' },
        'el-icon': { template: '<span><slot /></span>' },
        EpIconUser: { template: '<i />' },
        EpIconLock: { template: '<i />' }
      }
    }
  })
  await flushPromises()
  return wrapper
}

describe('Login — 被登出提示（S13-U1 kicked 旗标消费）', () => {
  it('i18n key auth.sessionExpired 双语存在', () => {
    expect(dig(zhCN, 'auth.sessionExpired'), 'zh-CN 缺 auth.sessionExpired').toBeDefined()
    expect(dig(enUS, 'auth.sessionExpired'), 'en-US 缺 auth.sessionExpired').toBeDefined()
  })

  it('旗标置位 → auth-kicked 可见提示（sessionExpired 文案），且旗标用后即清', async () => {
    sessionStorage.setItem('gw4j_kicked', '1')
    const wrapper = await factory()
    const tip = wrapper.find('[data-testid="auth-kicked"]')
    expect(tip.exists(), '缺 auth-kicked 提示').toBe(true)
    expect(tip.text()).toContain(t('auth.sessionExpired'))
    expect(tip.attributes('role')).toBe('alert')
    expect(sessionStorage.getItem('gw4j_kicked'), '旗标应被消费清除').toBeNull()
  })

  it('无旗标 → 不出现提示', async () => {
    const wrapper = await factory()
    expect(wrapper.find('[data-testid="auth-kicked"]').exists()).toBe(false)
  })
})
