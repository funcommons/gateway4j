<script setup lang="ts">
defineOptions({ name: 'FcKeyValue' })
/**
 * FcKeyValue — 去线框化键值详情列表 (SDK).
 *
 * 遵循「FcSection 内部去线框化，用细分隔线区分层级」规范，适合订单详情、账户资料、系统规格等场景。
 */
export interface KeyValueItem {
  key?: string
  label: string
  value?: string | number | null
  /** 设为 true 时占据整行（多列模式下生效） */
  spanFull?: boolean
}

export interface FcKeyValueProps {
  items: KeyValueItem[]
  /** 列数，默认 1（移动端自动退化为 1 列） */
  columns?: 1 | 2 | 3
  /** 标签固定宽度（如 '120px'） */
  labelWidth?: string
  /** 空值占位符，默认 '—' */
  emptyText?: string
  /** 是否显示行间细分隔线，默认 true */
  divided?: boolean
}

withDefaults(defineProps<FcKeyValueProps>(), {
  columns: 1,
  labelWidth: '120px',
  emptyText: '—',
  divided: true,
})
</script>

<template>
  <dl
    class="fc-kv"
    :class="[`cols-${columns}`, { 'is-divided': divided }]"
    :style="{ '--fc-kv-label-width': labelWidth }"
  >
    <div
      v-for="(item, idx) in items"
      :key="item.key ?? `${item.label}-${idx}`"
      class="fc-kv__row"
      :class="{ 'is-full': item.spanFull }"
    >
      <dt class="fc-kv__label">{{ item.label }}</dt>
      <dd class="fc-kv__value">
        <slot :name="item.key ? `item-${item.key}` : undefined" :item="item">
          {{ item.value !== undefined && item.value !== null && item.value !== '' ? item.value : emptyText }}
        </slot>
      </dd>
    </div>
  </dl>
</template>

<style scoped lang="scss">
.fc-kv {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  margin: 0;
  padding: 0;

  &.cols-2 {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: 24px;
  }

  &.cols-3 {
    grid-template-columns: repeat(3, minmax(0, 1fr));
    column-gap: 24px;
  }

  @media (max-width: 768px) {
    &.cols-2,
    &.cols-3 {
      grid-template-columns: minmax(0, 1fr);
    }
  }
}

.fc-kv__row {
  display: flex;
  align-items: baseline;
  gap: 12px;
  padding: 10px 0;
  min-width: 0;

  .fc-kv.is-divided & {
    border-bottom: 1px solid var(--el-border-color-extra-light, var(--app-separator));
  }

  .fc-kv.cols-1.is-divided &:last-child {
    border-bottom: none;
  }

  &.is-full {
    grid-column: 1 / -1;
  }
}

.fc-kv__label {
  flex-shrink: 0;
  width: var(--fc-kv-label-width, 120px);
  margin: 0;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.fc-kv__value {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 13px;
  color: var(--app-text-primary);
  word-break: break-word;
}
</style>
