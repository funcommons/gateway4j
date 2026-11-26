<script setup lang="ts">
/**
 * S13-U1：行内「加载失败 + 重试」共享条（views-v2 各页首屏主数据失败态统一收口）。
 *
 * 二选一裁决：组件而非 composable —— 全站 10+ 处失败条共用同一段 markup（图标 + 文案 +
 * 重试钮），组件集中收口 testid 规则（`${testid}` / `${testid}-retry`）与 role=alert；
 * 而「加载失败」旗标本身每页各不相同（各自 try/catch 的布尔位），抽 composable 只是把
 * 同样三行布尔搬个地方，无复用增量。样式沿用各页 .hint-banner 的 token 配方（danger 淡底）。
 */
defineOptions({ name: 'LoadErrorBar' })

import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon } from '@/components'

const { t } = useI18n()

withDefaults(defineProps<{
  /** i18n key：渲染 t(messageKey)（随语言切换联动） */
  messageKey?: string
  /** 纯文本兜底：调用方自组文案（如「加载失败: {e.message}」）时优先于 messageKey */
  message?: string
  /** 根元素 testid（依赖方既有断言的锚点，替换横幅时保持原名即可） */
  testid: string
  /** 是否带重试钮；默认带（本票绝大多数调用方都有分区级重拉函数） */
  retryable?: boolean
  /** 重试钮 testid，缺省 `${testid}-retry` */
  retryTestid?: string
}>(), {
  messageKey: '',
  message: '',
  retryable: true,
  retryTestid: ''
})

const emit = defineEmits<{ retry: [] }>()
</script>

<template>
  <div class="lerr-bar" :data-testid="testid" role="alert">
    <FcIcon name="ri-error-warning-line" :size="14" />
    <span class="lerr-msg">{{ message || (messageKey ? t(messageKey) : '') }}</span>
    <FcButton
      v-if="retryable"
      class="lerr-retry"
      variant="secondary"
      size="sm"
      :data-testid="retryTestid || `${testid}-retry`"
      @click="emit('retry')"
    >
      <FcIcon name="ri-refresh-line" :size="13" />
      <span>{{ t('common.retry') }}</span>
    </FcButton>
  </div>
</template>

<style scoped lang="scss">
/* 配方同各页 .hint-banner is-error（Overview/List/Monitor 先例），颜色/圆角/边框全走 token */
.lerr-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  border-radius: var(--app-radius-md);
}
.lerr-msg {
  min-width: 0;
}
.lerr-retry {
  margin-left: auto;
  flex: none;
}
</style>
