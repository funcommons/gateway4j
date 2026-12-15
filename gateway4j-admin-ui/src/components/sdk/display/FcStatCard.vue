<script setup lang="ts">
defineOptions({ name: 'FcStatCard' })
/**
 * FcStatCard — 统一 KPI 指标卡 (SDK).
 *
 * 适合工作台概览、统计报表、账单汇总等指标展示场景，内置趋势涨跌徽标与图标槽位。
 */
import FcSectionCard from './FcSectionCard.vue'

export type StatTrendTone = 'up' | 'down' | 'neutral'

export interface FcStatCardProps {
  /** 指标名称 */
  label: string
  /** 指标主值（数字或格式化字符串） */
  value: string | number
  /** 可选趋势文案，如 '+12.5%' / '-3.1%' */
  trend?: string
  /** 趋势色调: up=绿, down=红, neutral=灰 */
  trendTone?: StatTrendTone
  /** 底部补充说明 */
  hint?: string
  /** RemixIcon 类名，如 'ri-line-chart-line' */
  icon?: string
  /** 是否可点击（开启卡片 hover 浮起与手型光标） */
  clickable?: boolean
}

withDefaults(defineProps<FcStatCardProps>(), {
  trend: '',
  trendTone: 'neutral',
  hint: '',
  icon: '',
  clickable: false,
})

const emit = defineEmits<{ click: [] }>()
</script>

<template>
  <FcSectionCard
    padding="md"
    shadow="sm"
    :hover="clickable"
    class="fc-stat-card"
    :class="{ 'is-clickable': clickable }"
    @click="clickable && emit('click')"
  >
    <div class="fc-stat-card__top">
      <span class="fc-stat-card__label">{{ label }}</span>
      <span v-if="icon || $slots.icon" class="fc-stat-card__icon">
        <slot name="icon"><i :class="icon" /></slot>
      </span>
    </div>
    <div class="fc-stat-card__main">
      <strong class="fc-stat-card__value">
        <slot name="value">{{ value }}</slot>
      </strong>
      <span v-if="trend" class="fc-stat-card__trend" :class="`tone-${trendTone}`">
        <i
          v-if="trendTone !== 'neutral'"
          :class="trendTone === 'up' ? 'ri-arrow-up-s-fill' : 'ri-arrow-down-s-fill'"
        />
        {{ trend }}
      </span>
    </div>
    <p v-if="hint || $slots.footer" class="fc-stat-card__hint">
      <slot name="footer">{{ hint }}</slot>
    </p>
  </FcSectionCard>
</template>

<style scoped lang="scss">
.fc-stat-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;

  &.is-clickable {
    cursor: pointer;
  }
}

.fc-stat-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.fc-stat-card__label {
  font-size: 13px;
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fc-stat-card__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 30px;
  height: 30px;
  border-radius: var(--app-radius-sm, 8px);
  background: color-mix(in srgb, var(--app-primary) 10%, transparent);
  color: var(--app-primary);
  font-size: 16px;
  flex-shrink: 0;
}

.fc-stat-card__main {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 8px;
}

.fc-stat-card__value {
  font-size: 24px;
  line-height: 1.2;
  font-weight: 700;
  color: var(--app-text-primary);
  font-variant-numeric: tabular-nums;
}

.fc-stat-card__trend {
  display: inline-flex;
  align-items: center;
  gap: 1px;
  padding: 2px 7px;
  border-radius: var(--app-radius-chip, 999px);
  font-size: 12px;
  font-weight: 600;

  &.tone-up {
    color: var(--app-color-success, #22c55e);
    background: color-mix(in srgb, var(--app-color-success, #22c55e) 12%, transparent);
  }
  &.tone-down {
    color: var(--app-color-danger, #ef4444);
    background: color-mix(in srgb, var(--app-color-danger, #ef4444) 12%, transparent);
  }
  &.tone-neutral {
    color: var(--app-text-secondary);
    background: var(--app-bg-muted);
  }
}

.fc-stat-card__hint {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}
</style>
