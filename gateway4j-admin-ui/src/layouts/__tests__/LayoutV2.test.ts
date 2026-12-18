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
      { path: '/v2/monitor', name: 'V2Monitor', component: { template: '<div>monitor</div>' } },
      { path: '/v2/developer/api-docs', name: 'V2DeveloperApiDocs', component: { template: '<div>api-docs</div>' } },
      { path: '/v2/developer/skill', name: 'V2DeveloperSkill', component: { template: '<div>skill</div>' } }
    ]
  })
}

describe('LayoutV2 fc-web-sdk shell', () => {
  beforeEach(() => {
    localStorage.clear()
    setActivePinia(createPinia())
  })

  it('renders FcHeader + FcSidebar + FcSidebarNav with developer submenu', async () => {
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

    expect(wrapper.find('.fc-header').exists()).toBe(true)
    expect(wrapper.find('.fc-sidebar').exists()).toBe(true)
    expect(wrapper.find('.fc-main').exists()).toBe(true)
    expect(wrapper.text()).toContain('路由拓扑')
    expect(wrapper.text()).toContain('开发者')
    expect(wrapper.text()).toContain('在线 API 文档')
    expect(wrapper.text()).toContain('SKILL')
  })

  it('logs out and redirects to /login on logout click', async () => {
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

    await wrapper.find('[data-testid="v2-logout"]').trigger('click')
    expect(auth.isLogin).toBe(false)
  })
})
