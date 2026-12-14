import { createRouter, createWebHistory, RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/store/auth'

const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'Login', component: () => import('@/views-v2/auth/Login.vue') },
  { path: '/', redirect: '/v2/routes/topology' },
  {
    path: '/v2',
    component: () => import('@/layouts/LayoutV2.vue'),
    meta: { requireAuth: true },
    children: [
      { path: '', redirect: '/v2/routes/topology' },
      { path: 'routes/topology', name: 'V2RouteTopology', component: () => import('@/views-v2/routes/Topology.vue'), meta: { title: 'v2.page.routeTopology' } },
      { path: 'routes', name: 'V2Routes', component: () => import('@/views-v2/routes/List.vue'), meta: { title: 'v2.page.routes' } },
      { path: 'plugins', name: 'V2PluginList', component: () => import('@/views-v2/plugins/List.vue'), meta: { title: 'v2.page.pluginList' } },
      { path: 'plugins/editor/:id?', name: 'V2PluginEditor', component: () => import('@/views-v2/plugins/Editor.vue'), meta: { title: 'v2.page.pluginEditor' } },
      { path: 'monitor', name: 'V2Monitor', component: () => import('@/views-v2/monitor/Monitor.vue'), meta: { title: 'v2.page.monitor' } },
      { path: '/:pathMatch(.*)*', name: 'NotFound', component: () => import('@/views-v2/error/NotFound.vue') }
    ]
  }
]

export const router = createRouter({
  history: createWebHistory(),
  routes
})

let authInitialized = false

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!authInitialized) {
    authInitialized = true
    await auth.init()
  }
  if (to.meta.requireAuth && !auth.isLogin) {
    return { name: 'Login', query: { redirect: to.fullPath } }
  }
})
