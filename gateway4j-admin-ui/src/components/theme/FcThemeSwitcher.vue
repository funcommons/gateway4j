<script setup lang="ts">
/**
 * FcThemeSwitcher - 主题/品牌切换 UI (SDK).
 *
 * 替代业务侧 AppearanceDrawer.vue. 提供 brand swatch grid + theme swatch row,
 * 双向绑定 v-model:brand / v-model:theme.
 *
 * 三种 variant:
 *  - inline  : 直接展开 UI (适合放 settings 面板内)
 *  - popover : 弹出气泡 (适合顶栏按钮触发, 默认)
 *  - drawer  : 弹出抽屉 (移动端友好)
 *
 * 内置 zh/en i18n, 业务侧可通过 :t prop 覆盖文案.
 *
 * 用法:
 *   <FcThemeSwitcher v-model:brand="brand" v-model:theme="theme" />
 *   <FcThemeSwitcher v-model:brand="brand" v-model:theme="theme" variant="drawer" />
 *   <FcThemeSwitcher v-model:brand="brand" v-model:theme="theme" variant="inline" />
 */
defineOptions({ name: 'FcThemeSwitcher' })
import { computed, inject, ref, type Component, type Ref } from 'vue'
import { useI18n } from 'vue-i18n'
import FcButton from '../form/FcButton.vue'
import FcPopover from '../overlay/FcPopover.vue'
import FcDrawer from '../overlay/FcDrawer.vue'
import { BRANDS, THEMES, type ThemeMode } from './brands'

interface ThemeContext {
  brand: import('vue').Ref<string>
  theme: import('vue').Ref<ThemeMode>
  setBrand: (b: string) => void
  setTheme: (t: ThemeMode) => void
}

export interface FcThemeSwitcherProps {
  brand?: string
  theme?: ThemeMode
  variant?: 'inline' | 'popover' | 'drawer'
  /** 触发按钮文案 (popover/drawer 模式). */
  triggerText?: string
  /** 触发按钮图标 (EP icon). */
  triggerIcon?: Component | string
  /** 是否显示 reset 按钮. */
  showReset?: boolean
  /** i18n 函数 (不传用内置 en/zh). */
  t?: (key: string, params?: Record<string, unknown>) => string
  /** popover/drawer 弹层标题. */
  title?: string
}

const props = withDefaults(defineProps<FcThemeSwitcherProps>(), {
  variant: 'popover',
  triggerText: '',
  showReset: false,
  title: '',
})

const emit = defineEmits<{
  'update:brand': [brand: string]
  'update:theme': [theme: ThemeMode]
  reset: []
}>()

// === 内置 i18n (en/zh) ===
const messages: Record<string, Record<string, string>> = {
  'zh-CN': {
    'theme.title': '主题',
    'theme.section.theme': '主题配色',
    'theme.section.brand': '品牌',
    'theme.section.locale': '语言',
    'theme.light': '浅色',
    'theme.dark': '深色',
    'theme.reset': '恢复默认',
    'theme.reset-desc': '重置主题和品牌到默认配置',
    'theme.trigger': '外观',
    // S21-F2：品牌描述原直读 brands.ts 的 zh-only desc 字段 → 收编内部 i18n（zh 值与原字段逐字一致）
    'theme.brand.ldx2.desc': 'Apple-inspired 大圆角 + 橙色主调',
    'theme.brand.apple.desc': 'Apple HIG 风格, 系统蓝色',
    'theme.brand.google.desc': 'Material Design 紫色',
    'theme.brand.mchuan.desc': 'B 端工程化蓝色',
    'theme.brand.manyun.desc': '海洋青绿, KPI 三档色',
    'theme.brand.acme.desc': 'Acme Blue 工程化基调',
    'theme.brand.microsoft.desc': 'Fluent Design 微软蓝',
    'theme.brand.vonnex.desc': 'Vonnex 绿色, glass 效果',
  },
  'en-US': {
    'theme.title': 'Theme',
    'theme.section.theme': 'Color Scheme',
    'theme.section.brand': 'Brand',
    'theme.section.locale': 'Language',
    'theme.light': 'Light',
    'theme.dark': 'Dark',
    'theme.reset': 'Reset',
    'theme.reset-desc': 'Reset theme and brand to defaults',
    'theme.trigger': 'Appearance',
    // S21-F2: brand descriptions (formerly read from brands.ts zh-only desc field)
    'theme.brand.ldx2.desc': 'Apple-inspired large radii with orange accent',
    'theme.brand.apple.desc': 'Apple HIG style, system blue',
    'theme.brand.google.desc': 'Material Design purple',
    'theme.brand.mchuan.desc': 'B-end engineering blue',
    'theme.brand.manyun.desc': 'Ocean teal, KPI tri-tone colors',
    'theme.brand.acme.desc': 'Acme Blue engineering baseline',
    'theme.brand.microsoft.desc': 'Fluent Design Microsoft blue',
    'theme.brand.vonnex.desc': 'Vonnex green, glass effect',
  },
}

// S21-F8 R5-1: 文案语言跟随 vue-i18n locale（computed，运行行切换即翻）。
// 旧实现读 document.documentElement.lang，而 index.html 硬编码 lang="zh-CN"、全仓无
// 写入点 → 切 en 后 trigger/弹层整板中文。vue-i18n 未注入（SDK 裸挂场景）时回落
// html lang（boot 期由 src/i18n.ts 的 locale watcher 同步，见下）；文案映射本身不重写。
const i18nLocale: Ref<string> | null = (() => {
  try {
    return useI18n().locale
  } catch {
    return null // vue-i18n 未安装
  }
})()

const locale = computed(() => {
  const lang = i18nLocale?.value
    ?? ((typeof document !== 'undefined' && document.documentElement.lang) || 'zh-CN')
  return messages[lang] ?? messages['zh-CN']
})

function tt(key: string): string {
  if (props.t) return props.t(key)
  return locale.value?.[key] ?? key
}

// === 内部状态 ===
// 优先用 inject 的 FcThemeProvider context (跟 Provider 同源, 切换会触发 Provider 的 watch -> applyToRoot + 持久化)
// 没注入 context 时, 退到 props.brand/theme + emit (兼容独立使用模式)
const themeContext = inject<ThemeContext | null>('fc-theme', null)

const innerBrand = computed<string>(() => themeContext?.brand.value ?? props.brand ?? 'ldx2')
const innerTheme = computed<ThemeMode>(() => themeContext?.theme.value ?? props.theme ?? 'light')

// drawer 模式 open 状态 (内部管理)
const drawerOpen = ref(false)

function pickBrand(id: string) {
  if (themeContext) {
    themeContext.setBrand(id)  // 触发 Provider 内部 watch -> applyToRoot + 持久化
  } else {
    emit('update:brand', id)   // 独立模式: 让外部 v-model 同步
  }
}

function pickTheme(id: ThemeMode) {
  if (themeContext) {
    themeContext.setTheme(id)
  } else {
    emit('update:theme', id)
  }
}

function reset() {
  emit('reset')
}

// === UI 内容 (inline/popover/drawer 共享) ===
// 用 functional 方式渲染, 避免重复
</script>

<template>
  <!-- inline: 直接渲染 -->
  <div v-if="variant === 'inline'" class="fc-theme-switcher fc-theme-switcher--inline">
    <section class="fc-ts-section">
      <h4 class="fc-ts-section__title">{{ tt('theme.section.theme') }}</h4>
      <div class="fc-ts-swatch-row">
        <button
          v-for="th in THEMES"
          :key="th.id"
          type="button"
          class="fc-ts-swatch"
          :class="{ active: innerTheme === th.id }"
          :style="{ background: th.bg, color: th.fg }"
          @click="pickTheme(th.id)"
        >
          <span class="fc-ts-swatch__label">{{ th.id === 'light' ? tt('theme.light') : tt('theme.dark') }}</span>
          <span v-if="innerTheme === th.id" class="fc-ts-swatch__check">
            <i class="ri-check-line" />
          </span>
        </button>
      </div>
    </section>

    <section class="fc-ts-section">
      <h4 class="fc-ts-section__title">{{ tt('theme.section.brand') }}</h4>
      <div class="fc-ts-brand-grid">
        <button
          v-for="b in BRANDS"
          :key="b.id"
          type="button"
          class="fc-ts-brand-card"
          :class="{ active: innerBrand === b.id }"
          @click="pickBrand(b.id)"
        >
          <span class="fc-ts-brand-card__swatch" :style="{ background: b.accent }"></span>
          <span class="fc-ts-brand-card__name">{{ b.label }}</span>
          <span class="fc-ts-brand-card__desc">{{ tt('theme.brand.' + b.id + '.desc') }}</span>
          <i v-if="innerBrand === b.id" class="ri-check-line fc-ts-brand-card__check" />
        </button>
      </div>
    </section>

    <section v-if="showReset" class="fc-ts-section fc-ts-section--reset">
      <FcButton variant="danger" block @click="reset">{{ tt('theme.reset') }}</FcButton>
    </section>
  </div>

  <!-- popover: 弹出气泡 -->
  <!-- D1: 根元素补 fc-theme-switcher class —— 弹层内容懒渲染, 未展开时 DOM 上
       也要有可断言的主题切换器出口（ldx2 快照版丢了该包装, e2e 01-11/09-09 红）。-->
  <div v-else-if="variant === 'popover'" class="fc-theme-switcher fc-theme-switcher--trigger">
    <FcPopover
      :width="320"
      placement="bottom-end"
      trigger="click"
      :show-arrow="false"
    >
    <template #trigger>
      <FcButton variant="secondary" :icon="triggerIcon">
        {{ triggerText || tt('theme.trigger') }}
      </FcButton>
    </template>
    <div class="fc-theme-switcher fc-theme-switcher--popover">
      <section class="fc-ts-section">
        <h4 class="fc-ts-section__title">{{ tt('theme.section.theme') }}</h4>
        <div class="fc-ts-swatch-row">
          <button
            v-for="th in THEMES"
            :key="th.id"
            type="button"
            class="fc-ts-swatch"
            :class="{ active: innerTheme === th.id }"
            :style="{ background: th.bg, color: th.fg }"
            @click="pickTheme(th.id)"
          >
            <span class="fc-ts-swatch__label">{{ th.id === 'light' ? tt('theme.light') : tt('theme.dark') }}</span>
            <span v-if="innerTheme === th.id" class="fc-ts-swatch__check">
              <i class="ri-check-line" />
            </span>
          </button>
        </div>
      </section>
      <section class="fc-ts-section">
        <h4 class="fc-ts-section__title">{{ tt('theme.section.brand') }}</h4>
        <div class="fc-ts-brand-grid">
          <button
            v-for="b in BRANDS"
            :key="b.id"
            type="button"
            class="fc-ts-brand-card"
            :class="{ active: innerBrand === b.id }"
            @click="pickBrand(b.id)"
          >
            <span class="fc-ts-brand-card__swatch" :style="{ background: b.accent }"></span>
            <span class="fc-ts-brand-card__name">{{ b.label }}</span>
            <span class="fc-ts-brand-card__desc">{{ tt('theme.brand.' + b.id + '.desc') }}</span>
            <i v-if="innerBrand === b.id" class="ri-check-line fc-ts-brand-card__check" />
          </button>
        </div>
      </section>
      <section v-if="showReset" class="fc-ts-section">
        <FcButton variant="danger" block size="sm" @click="reset">{{ tt('theme.reset') }}</FcButton>
      </section>
    </div>
    </FcPopover>
  </div>

  <!-- drawer: 弹出抽屉 -->
  <template v-else>
    <FcButton variant="secondary" :icon="triggerIcon" @click="drawerOpen = true">
      {{ triggerText || tt('theme.trigger') }}
    </FcButton>
    <FcDrawer
      v-model:open="drawerOpen"
      :title="title || tt('theme.title')"
      direction="rtl"
      :size="380"
    >
      <div class="fc-theme-switcher fc-theme-switcher--drawer">
        <section class="fc-ts-section">
          <h4 class="fc-ts-section__title">{{ tt('theme.section.theme') }}</h4>
          <div class="fc-ts-swatch-row">
            <button
              v-for="th in THEMES"
              :key="th.id"
              type="button"
              class="fc-ts-swatch"
              :class="{ active: innerTheme === th.id }"
              :style="{ background: th.bg, color: th.fg }"
              @click="pickTheme(th.id)"
            >
              <span class="fc-ts-swatch__label">{{ th.id === 'light' ? tt('theme.light') : tt('theme.dark') }}</span>
              <span v-if="innerTheme === th.id" class="fc-ts-swatch__check">
                <i class="ri-check-line" />
              </span>
            </button>
          </div>
        </section>
        <section class="fc-ts-section">
          <h4 class="fc-ts-section__title">{{ tt('theme.section.brand') }}</h4>
          <div class="fc-ts-brand-grid">
            <button
              v-for="b in BRANDS"
              :key="b.id"
              type="button"
              class="fc-ts-brand-card"
              :class="{ active: innerBrand === b.id }"
              @click="pickBrand(b.id)"
            >
              <span class="fc-ts-brand-card__swatch" :style="{ background: b.accent }"></span>
              <span class="fc-ts-brand-card__name">{{ b.label }}</span>
              <span class="fc-ts-brand-card__desc">{{ tt('theme.brand.' + b.id + '.desc') }}</span>
              <i v-if="innerBrand === b.id" class="ri-check-line fc-ts-brand-card__check" />
            </button>
          </div>
        </section>
        <section v-if="showReset" class="fc-ts-section">
          <FcButton variant="danger" block @click="reset">{{ tt('theme.reset') }}</FcButton>
        </section>
      </div>
    </FcDrawer>
  </template>
</template>

<style scoped lang="scss">
.fc-theme-switcher {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 12px;
}

.fc-ts-section {
  display: flex;
  flex-direction: column;
  gap: 8px;

  &--reset {
    margin-top: 8px;
  }
}

.fc-ts-section__title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  margin: 0;
  overflow-wrap: break-word;
  min-width: 0;
}

.fc-ts-swatch-row {
  display: flex;
  gap: 8px;
}

.fc-ts-swatch {
  flex: 1;
  position: relative;
  height: 56px;
  border: 2px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  cursor: pointer;
  overflow: hidden;
  transition: border-color 0.15s ease, transform 0.1s ease;

  &:hover { border-color: var(--app-accent-text); }
  &.active { border-color: var(--app-accent-text); box-shadow: 0 0 0 2px color-mix(in srgb, var(--app-primary) 25%, transparent); }
  &:active:not(:disabled) { transform: scale(0.97); }

  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }

  &:disabled {
    cursor: not-allowed;
    opacity: 0.6;
  }
}

.fc-ts-swatch__label {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
}

.fc-ts-swatch__check {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 18px;
  height: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--app-primary);
  color: var(--app-on-primary);
  font-size: 12px;
}

.fc-ts-brand-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
}

.fc-ts-brand-card {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  padding: 12px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  cursor: pointer;
  position: relative;
  transition: border-color 0.15s ease, transform 0.1s ease;

  &:hover { border-color: var(--app-accent-text); }
  &.active { border-color: var(--app-accent-text); box-shadow: 0 0 0 2px color-mix(in srgb, var(--app-primary) 25%, transparent); }
  &:active:not(:disabled) { transform: scale(0.97); }

  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }

  &:disabled {
    cursor: not-allowed;
    opacity: 0.6;
  }
}

.fc-ts-brand-card__swatch {
  width: 100%;
  height: 24px;
  border-radius: var(--app-radius-sm);
  margin-bottom: 2px;
}

.fc-ts-brand-card__name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  white-space: nowrap;
}

.fc-ts-brand-card__desc {
  font-size: 11px;
  color: var(--app-text-secondary);
  line-height: 1.3;
}

.fc-ts-brand-card__check {
  position: absolute;
  top: 6px;
  right: 6px;
  width: 18px;
  height: 18px;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  background: var(--app-primary);
  color: var(--app-on-primary);
  font-size: 12px;
}

@media (prefers-reduced-motion: reduce) {
  .fc-ts-swatch,
  .fc-ts-brand-card {
    transition: none;
  }

  .fc-ts-swatch:active:not(:disabled),
  .fc-ts-brand-card:active:not(:disabled) {
    transform: none;
  }
}
</style>
