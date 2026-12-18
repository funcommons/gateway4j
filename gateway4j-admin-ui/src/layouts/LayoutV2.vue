<template>
  <div class="app-shell">
    <FcHeader @toggle-sidebar="mobileDrawerOpen = !mobileDrawerOpen">
      <template #brand>
        <div
          class="app-logo"
          role="button"
          tabindex="0"
          :aria-label="t('app.shortTitle')"
          @click="router.push('/v2/routes/topology')"
          @keydown.enter="router.push('/v2/routes/topology')"
          @keydown.space.prevent="router.push('/v2/routes/topology')"
        >
          <span class="app-logo__mark" aria-hidden="true">
            <FcIcon name="ri-route-line" :size="15" />
          </span>
          <div class="app-logo__text">
            <strong>{{ t('app.shortTitle') }}</strong>
          </div>
        </div>
      </template>

      <template #actions>
        <span data-testid="v2-theme-switch"><FcThemeSwitcher /></span>
        <FcButton
          variant="text"
          size="sm"
          :aria-label="t('v2.topbar.lang')"
          data-testid="v2-lang-switch"
          @click="toggleLocale"
        >
          <FcIcon name="ri-translate-2" :size="15" />
        </FcButton>
      </template>

      <template #user>
        <FcButton variant="text" size="sm" data-testid="v2-logout" @click="onLogout">
          {{ t('v2.topbar.logout') }}
        </FcButton>
      </template>
    </FcHeader>

    <div class="app-body">
      <FcSidebar
        v-if="!isMobile"
        v-model:collapsed="sidebarCollapsed"
        :width="sidebarWidth"
        @update:width="(v: number) => (sidebarWidth = v)"
        @select="onNavSelect"
      >
        <FcSidebarNav
          :items="navItems"
          :active-path="activePath"
          :collapse="sidebarCollapsed"
          :default-openeds="sidebarCollapsed ? [] : ['sub-developer']"
          @select="onNavSelect"
        />
      </FcSidebar>

      <FcDrawer
        v-else
        v-model:open="mobileDrawerOpen"
        direction="ltr"
        :with-header="false"
        size="240px"
        padding="none"
        drawer-class="fc-sidebar-drawer-modal"
      >
        <FcSidebar
          :force-collapsed="false"
          :collapsed="false"
          :width="240"
          :enable-drag="false"
          @update:collapsed="() => {}"
          @select="onMobileNavSelect"
        >
          <FcSidebarNav
            :items="navItems"
            :active-path="activePath"
            :collapse="false"
            :default-openeds="['sub-developer']"
            @select="onMobileNavSelect"
          />
        </FcSidebar>
      </FcDrawer>

      <FcMain :keep-alive="false">
        <div class="app-page" :class="{ 'app-page--bleed': Boolean(route.meta.fullBleed) }">
          <router-view />
        </div>
      </FcMain>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { Connection, DataLine, Document, Grid, MagicStick, Monitor } from '@element-plus/icons-vue'
import {
  FcButton,
  FcDrawer,
  FcHeader,
  FcIcon,
  FcMain,
  FcSidebar,
  FcSidebarNav,
  FcThemeSwitcher,
  useResponsive,
  type NavItem
} from '@/components/sdk'
import { useAuthStore } from '@/store/auth'

const { t, locale } = useI18n()
const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const { isMobile } = useResponsive()

const sidebarCollapsed = ref(false)
const sidebarWidth = ref(240)
const mobileDrawerOpen = ref(false)

const navItems = computed<NavItem[]>(() => [
  {
    index: '/v2/routes/topology',
    label: t('v2.nav.routeTopology'),
    icon: Connection
  },
  {
    index: '/v2/plugins',
    label: t('v2.nav.pluginList'),
    icon: Grid
  },
  {
    index: '/v2/monitor',
    label: t('v2.nav.monitor'),
    icon: DataLine
  },
  {
    type: 'group',
    index: 'sub-developer',
    label: t('v2.nav.developer'),
    icon: Monitor,
    children: [
      {
        index: '/v2/developer/api-docs',
        label: t('v2.nav.developerApiDocs'),
        icon: Document
      },
      {
        index: '/v2/developer/skill',
        label: t('v2.nav.developerSkill'),
        icon: MagicStick
      }
    ]
  }
])

const activePath = computed(() => {
  if (route.path.startsWith('/v2/plugins/editor')) return '/v2/plugins'
  return route.path
})

async function onNavSelect(path: string) {
  if (route.path === path) return
  await router.push(path)
}

async function onMobileNavSelect(path: string) {
  mobileDrawerOpen.value = false
  if (route.path === path) return
  await router.push(path)
}

function toggleLocale() {
  const next = locale.value === 'zh-CN' ? 'en-US' : 'zh-CN'
  locale.value = next
  localStorage.setItem('gw4j_lang', next)
  const titleKey = typeof route.meta?.title === 'string' ? route.meta.title : ''
  const appTitle = t('app.shortTitle')
  document.title = titleKey ? `${t(titleKey)} · ${appTitle}` : appTitle
}

async function onLogout() {
  authStore.logout()
  await router.push('/login')
}
</script>

<style scoped>
.app-shell {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
}

.app-body {
  display: flex;
  flex: 1;
  min-width: 0;
  min-height: 0;
}

.app-logo {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
}

.app-logo__mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: var(--app-radius-sm, 8px);
  background: var(--app-primary);
  color: var(--app-on-primary, #fff);
}

.app-page {
  flex: 1;
  padding: var(--app-block-pad, 16px);
  min-width: 0;
}

.app-page--bleed {
  padding: 0;
  display: flex;
  flex-direction: column;
}
</style>
