import { createRouter, createWebHistory, RouteRecordRaw } from 'vue-router'
import { useAuthStore } from '@/store/auth'
import { i18n } from '@/i18n'

const routes: RouteRecordRaw[] = [
  { path: '/login', name: 'Login', component: () => import('@/views-v2/auth/Login.vue') },
  { path: '/', redirect: '/v2/routes/topology' },
  {
    path: '/v2',
    component: () => import('@/layouts/LayoutV2.vue'),
    meta: { requireAuth: true },
    children: [
      { path: '', redirect: '/v2/routes/topology' },
      { path: 'routes/topology', name: 'V2RouteTopology', component: () => import('@/views-v2/routes/Topology.vue'), meta: { title: 'v2.page.routeTopology', fullBleed: true } },
      { path: 'routes', redirect: '/v2/routes/topology' },
      { path: 'plugins', name: 'V2PluginList', component: () => import('@/views-v2/plugins/List.vue'), meta: { title: 'v2.page.pluginList' } },
      { path: 'plugins/editor/:id?', name: 'V2PluginEditor', component: () => import('@/views-v2/plugins/Editor.vue'), meta: { title: 'v2.page.pluginEditor' } },
      { path: 'monitor', name: 'V2Monitor', component: () => import('@/views-v2/monitor/Monitor.vue'), meta: { title: 'v2.page.monitor' } },
      { path: 'developer', redirect: '/v2/developer/api-docs' },
      { path: 'developer/api-docs', name: 'V2DeveloperApiDocs', component: () => import('@/views-v2/developer/ApiDocs.vue'), meta: { title: 'v2.page.developerApiDocs' } },
      { path: 'developer/skill', name: 'V2DeveloperSkill', component: () => import('@/views-v2/developer/SkillDocs.vue'), meta: { title: 'v2.page.developerSkill' } },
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
  if ((to.name === 'Login' || to.path === '/login') && auth.isLogin) {
    const rawRedirect = typeof to.query.redirect === 'string' ? to.query.redirect : ''
    const isSafeRedirect =
      rawRedirect.startsWith('/') &&
      !rawRedirect.startsWith('//') &&
      rawRedirect !== '/login' &&
      !rawRedirect.startsWith('/login?') &&
      !rawRedirect.startsWith('/login/')
    return isSafeRedirect ? rawRedirect : '/v2/routes/topology'
  }
  if (to.meta.requireAuth && !auth.isLogin) {
    return { name: 'Login', query: { redirect: to.fullPath } }
  }
})

router.afterEach((to) => {
  const titleKey = typeof to.meta?.title === 'string' ? to.meta.title : ''
  const appTitle = String(i18n.global.t('app.shortTitle'))
  document.title = titleKey ? `${String(i18n.global.t(titleKey))} · ${appTitle}` : appTitle
})
