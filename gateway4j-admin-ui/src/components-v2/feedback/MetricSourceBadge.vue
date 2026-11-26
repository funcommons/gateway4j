<script setup lang="ts">
/**
 * S13-U1：「指标源：未接入」紧凑状态点（原 4 页全宽黄色横幅收编）。
 * 落点：总览 KPI 行上方 / 路由详情四联图区 / 决策树页头 / 监控大盘 stream 条 ——
 * 由各页以既有 testid（overview-source-hint / dtl-snapshot-hint / tree-source-hint /
 * mon-source-hint）挂载，替换原 hint-banner is-warn 全宽横幅；显示条件（source=snapshot
 * 的宽松口径）不变，只换形态。
 *
 * 展开层：FcPopover（SDK 气泡组件，trigger=click 桌面/触屏通用）承载一句说明 + 接入指引。
 * 仓库无可链接的 Prometheus 文档锚点（仅 TECHNICAL_DESIGN 架构图与 API_CONTRACT 可选 env
 * 提及），指引只给文字、不造链接。
 */
defineOptions({ name: 'MetricSourceBadge' })

import { useI18n } from 'vue-i18n'
import { FcPopover } from '@/components'

const { t } = useI18n()

withDefaults(defineProps<{
  /** 触发器 testid（沿用各页既有 source-hint testid，依赖方断言不换锚） */
  testid?: string
}>(), {
  testid: 'metric-source-badge'
})
</script>

<template>
  <FcPopover trigger="click" placement="bottom-start" :width="320" :show-arrow="true">
    <template #trigger="{ toggle }">
      <span
        class="msrc"
        :data-testid="testid"
        role="button"
        tabindex="0"
        :aria-label="t('v2.metrics.sourceTitle')"
        @keydown.enter="toggle"
        @keydown.space.prevent="toggle"
      >
        <span class="msrc-dot" aria-hidden="true"></span>
        <span class="msrc-label">{{ t('v2.metrics.sourceBadge') }}</span>
      </span>
    </template>
    <div class="msrc-pop" :data-testid="`${testid}-detail`">
      <p class="msrc-title">
        <span class="msrc-dot" aria-hidden="true"></span>
        {{ t('v2.metrics.sourceTitle') }}
      </p>
      <p class="msrc-desc">{{ t('v2.metrics.sourceDesc') }}</p>
      <p class="msrc-guide">{{ t('v2.metrics.sourceGuide') }}</p>
    </div>
  </FcPopover>
</template>

<style scoped lang="scss">
/* 紧凑状态点：warning 暖色系小标签（原横幅同色相，token only；布局类仅 flex/字号/间距） */
.msrc {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 10px;
  font-size: 12px;
  color: var(--app-color-warning-text-on-tint);
  background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  border-radius: var(--app-radius-full);
  cursor: pointer;
  white-space: nowrap;

  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }
}
.msrc-dot {
  flex: none;
  width: 7px;
  height: 7px;
  background: var(--app-color-warning);
  border-radius: 50%;
}
.msrc-pop {
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12px;
  line-height: 1.6;
}
.msrc-title {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-weight: 600;
  color: var(--app-text);
}
.msrc-desc,
.msrc-guide {
  margin: 0;
  color: var(--app-text-secondary);
}
</style>
