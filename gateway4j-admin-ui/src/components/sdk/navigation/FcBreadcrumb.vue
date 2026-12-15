<script setup lang="ts">
defineOptions({ name: 'FcBreadcrumb' })
/**
 * FcBreadcrumb — 轻量面包屑导航 (SDK).
 *
 * 适合多级详情页、层级目录等场景，支持图标、路由跳转与点击事件。
 */
export interface BreadcrumbItem {
  label: string
  to?: string
  icon?: string
}

export interface FcBreadcrumbProps {
  items: BreadcrumbItem[]
  /** 分隔符字符，默认 '/' */
  separator?: string
}

withDefaults(defineProps<FcBreadcrumbProps>(), {
  separator: '/',
})

const emit = defineEmits<{
  navigate: [item: BreadcrumbItem, index: number]
}>()
</script>

<template>
  <nav class="fc-breadcrumb" aria-label="Breadcrumb">
    <ol class="fc-breadcrumb__list">
      <li
        v-for="(item, idx) in items"
        :key="`${item.label}-${idx}`"
        class="fc-breadcrumb__item"
        :class="{ 'is-current': idx === items.length - 1 }"
      >
        <button
          v-if="idx < items.length - 1 && item.to"
          type="button"
          class="fc-breadcrumb__link"
          @click="emit('navigate', item, idx)"
        >
          <i v-if="item.icon" :class="item.icon" />
          <span>{{ item.label }}</span>
        </button>
        <span
          v-else
          class="fc-breadcrumb__text"
          :aria-current="idx === items.length - 1 ? 'page' : undefined"
        >
          <i v-if="item.icon" :class="item.icon" />
          <span>{{ item.label }}</span>
        </span>
        <span v-if="idx < items.length - 1" class="fc-breadcrumb__sep" aria-hidden="true">
          {{ separator }}
        </span>
      </li>
    </ol>
  </nav>
</template>

<style scoped lang="scss">
.fc-breadcrumb__list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
  padding: 0;
  list-style: none;
  font-size: 13px;
}

.fc-breadcrumb__item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--app-text-secondary);

  &.is-current {
    color: var(--app-text-primary);
    font-weight: 500;
  }
}

.fc-breadcrumb__link {
  appearance: none;
  border: none;
  background: transparent;
  padding: 2px 4px;
  margin: -2px -4px;
  border-radius: var(--app-radius-sm, 6px);
  font: inherit;
  color: inherit;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
  transition: color 0.15s, background-color 0.15s;

  &:hover {
    color: var(--app-primary);
    background: color-mix(in srgb, var(--app-primary) 8%, transparent);
  }
}

.fc-breadcrumb__text {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.fc-breadcrumb__sep {
  color: var(--app-text-tertiary);
  user-select: none;
}
</style>
