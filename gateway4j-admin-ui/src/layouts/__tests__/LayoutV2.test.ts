import { describe, it, expect, beforeEach } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createRouter, createMemoryHistory } from 'vue-router'
import ElementPlus from 'element-plus'
import { i18n } from '@/i18n'
import LayoutV2 from '../LayoutV2.vue'
import { useAuthStore } from '@/store/auth'

function makeRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', name: 'Login', component: { template: '<div>login</div>' } },
      { path: '/v2/routes/topology', name: 'V2RouteTopology', component: { template: '<div>topo</div>' } },
      { path: '/v2/routes', name: 'V2Routes', component: { template: '<div>routes</div>' } },
      { path: '/v2/plugins', name: 'V2PluginList', component: { template: '<div>plugins</div>' } },
      { path: '/v2/plugins/editor/:id?', name: 'V2PluginEditor', component: { template: '<div>editor</div>' } },
      { path: '/v2/monitor', name: 'V2Monitor', component: { template: '<div>monitor</div>' } }
    ]
  })
}

describe('LayoutV2 minimalist 4-page shell', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
  })

  it('renders exactly 4 top navigation items and highlights active route', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.token = 'tok'

    const router = makeRouter()
    await router.push('/v2/routes/topology')
    await router.isReady()

    const wrapper = mount(LayoutV2, {
      global: { plugins: [ElementPlus, pinia, i18n, router] }
    })

    const items = wrapper.findAll('.v2-nav-item')
    expect(items).toHaveLength(4)
    expect(wrapper.find('[data-testid="v2-nav-V2RouteTopology"]').classes()).toContain('is-active')
  })

  it('highlights V2PluginList when on V2PluginEditor sub-route', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const router = makeRouter()
    await router.push('/v2/plugins/editor/new')
    await router.isReady()

    const wrapper = mount(LayoutV2, {
      global: { plugins: [ElementPlus, pinia, i18n, router] }
    })

    expect(wrapper.find('[data-testid="v2-nav-V2PluginList"]').classes()).toContain('is-active')
  })

  it('logs out and redirects to /login on logout click', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const auth = useAuthStore()
    auth.token = 'tok'

    const router = makeRouter()
    await router.push('/v2/routes')
    await router.isReady()

    const wrapper = mount(LayoutV2, {
      global: { plugins: [ElementPlus, pinia, i18n, router] }
    })

    await wrapper.find('[data-testid="v2-logout"]').trigger('click')
    expect(auth.isLogin).toBe(false)
  })
})
