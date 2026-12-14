<template>
  <div class="v2-shell">
    <header class="v2-top">
      <a class="v2-brand" href="/v2/routes/topology" @click.prevent="go('/v2/routes/topology')">
        <span class="v2-logo-mark" aria-hidden="true"></span>
        <b class="v2-brand-name">{{ t('app.shortTitle') }}</b>
      </a>

      <nav class="v2-nav" :aria-label="t('app.shortTitle')">
        <a
          v-for="item in NAV_ITEMS"
          :key="item.name"
          class="v2-nav-item"
          :class="{ 'is-active': isActive(item) }"
          :href="item.path"
          :data-testid="`v2-nav-${item.name}`"
          :aria-current="isActive(item) ? 'page' : undefined"
          @click.prevent="go(item.path)"
        >
          <FcIcon :name="item.icon" :size="15" />
          <span>{{ t(item.labelKey) }}</span>
        </a>
      </nav>

      <div class="v2-top-actions">
        <span class="v2-top-theme" data-testid="v2-theme-switch"><FcThemeSwitcher /></span>
        <FcButton variant="text" size="sm" :aria-label="t('v2.topbar.lang')" data-testid="v2-lang-switch" @click="toggleLocale">
          <FcIcon name="ri-translate-2" :size="15" />
        </FcButton>
        <FcButton variant="text" size="sm" data-testid="v2-logout" @click="onLogout">
          {{ t('v2.topbar.logout') }}
        </FcButton>
      </div>
    </header>

    <main class="v2-page">
      <router-view />
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed, inject, provide, ref, type Ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcThemeSwitcher, isValidBrand, type ThemeMode } from '@/components'
import { useAuthStore } from '@/store/auth'

const { t, locale } = useI18n()
const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()

interface NavItem {
  name: string
  path: string
  labelKey: string
  icon: string
}

const NAV_ITEMS: NavItem[] = [
  { name: 'V2RouteTopology', path: '/v2/routes/topology', labelKey: 'v2.nav.routeTopology', icon: 'ri-node-tree' },
  { name: 'V2Routes', path: '/v2/routes', labelKey: 'v2.nav.routes', icon: 'ri-git-branch-line' },
  { name: 'V2PluginList', path: '/v2/plugins', labelKey: 'v2.nav.pluginList', icon: 'ri-list-check' },
  { name: 'V2Monitor', path: '/v2/monitor', labelKey: 'v2.nav.monitor', icon: 'ri-pulse-line' }
]

const ACTIVE_FALLBACK: Record<string, string> = {
  V2PluginEditor: 'V2PluginList'
}

const activeName = computed(() => {
  const name = String(route.name ?? '')
  return ACTIVE_FALLBACK[name] ?? name
})

function isActive(item: NavItem): boolean {
  return activeName.value === item.name
}

async function go(path: string) {
  await router.push(path)
}

function toggleLocale() {
  const next = locale.value === 'zh-CN' ? 'en-US' : 'zh-CN'
  locale.value = next
  localStorage.setItem('gw4j_lang', next)
}

async function onLogout() {
  authStore.logout()
  await router.push('/login')
}

interface FcThemeContext {
  brand: Ref<string>
  theme: Ref<ThemeMode>
  setBrand: (b: string) => void
  setTheme: (t: ThemeMode) => void
}

const THEME_PERSIST_KEY = 'fc-theme-provider'

function readThemePersisted(): { brand?: string; theme?: ThemeMode } {
  try {
    const raw = localStorage.getItem(THEME_PERSIST_KEY)
    if (!raw) return {}
    const parsed = JSON.parse(raw) as { v?: number; brand?: string; theme?: ThemeMode }
    if (parsed.v !== 1) return {}
    return parsed
  } catch {
    return {}
  }
}

function applyThemeToRoot(brand: string, theme: ThemeMode) {
  const html = document.documentElement
  html.setAttribute('data-brand', brand)
  html.setAttribute('data-theme', theme)
  html.classList.toggle('dark', theme !== 'light')
}

if (inject<FcThemeContext | null>('fc-theme', null) == null) {
  const stored = readThemePersisted()
  const storedBrand = stored.brand
  const brand = ref<string>(storedBrand != null && isValidBrand(storedBrand) ? storedBrand : 'ldx2')
  const theme = ref<ThemeMode>(stored.theme === 'dark' ? 'dark' : 'light')
  const saveTheme = () => {
    try {
      localStorage.setItem(THEME_PERSIST_KEY, JSON.stringify({ v: 1, brand: brand.value, theme: theme.value }))
    } catch { /* ignore */ }
  }
  provide('fc-theme', {
    brand,
    theme,
    setBrand(b: string) {
      if (!isValidBrand(b)) return
      brand.value = b
      applyThemeToRoot(brand.value, theme.value)
      saveTheme()
    },
    setTheme(mode: ThemeMode) {
      theme.value = mode
      applyThemeToRoot(brand.value, theme.value)
      saveTheme()
    }
  } satisfies FcThemeContext)
}
</script>

<style scoped>
.v2-shell {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  background: var(--app-bg-page);
  color: var(--app-text);
}

.v2-top {
  display: flex;
  align-items: center;
  gap: 20px;
  height: 52px;
  padding: 0 20px;
  position: sticky;
  top: 0;
  z-index: 20;
  background: var(--app-bg-card);
  border-bottom: 1px solid var(--app-separator);
}

.v2-brand {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  text-decoration: none;
  flex: 0 0 auto;
}

.v2-logo-mark {
  width: 24px;
  height: 24px;
  border-radius: var(--app-radius-sm);
  background: var(--app-primary-fill);
}

.v2-brand-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.v2-nav {
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  scrollbar-width: none;
}

.v2-nav::-webkit-scrollbar {
  display: none;
}

.v2-nav-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: var(--app-radius-sm);
  font-size: 13px;
  color: var(--app-text-secondary);
  text-decoration: none;
  white-space: nowrap;
  transition: background-color 0.15s, color 0.15s;
}

.v2-nav-item:hover {
  background: var(--app-bg-muted);
  color: var(--app-text-primary);
}

.v2-nav-item:focus-visible {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.v2-nav-item.is-active {
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  color: var(--app-accent-text);
  font-weight: 600;
}

.v2-top-actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  flex: 0 0 auto;
}

.v2-page {
  flex: 1;
  padding: 16px 20px;
  min-width: 0;
}

@media (max-width: 640px) {
  .v2-top {
    gap: 10px;
    padding: 0 12px;
  }
  .v2-brand-name {
    display: none;
  }
  .v2-nav-item {
    padding: 5px 8px;
    font-size: 12.5px;
  }
  .v2-top-actions :deep(.el-button + .el-button) {
    margin-left: 0;
  }
  .v2-top-theme :deep(.fc-theme-switcher) {
    padding: 0;
  }
}
</style>
